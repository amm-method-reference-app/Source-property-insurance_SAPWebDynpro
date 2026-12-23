package com.pi;

import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.services.Ctx;
import com.pi.services.WorkflowService;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

public class WorkflowServiceTest {

    private Ctx ctx;
    private WorkflowService wf;
    private String sup;
    private String uw;
    private String adj;
    private String agent;

    @Before
    public void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        wf = new WorkflowService(ctx);
        sup = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD).token;
        uw = ctx.auth.login("uw1", TestSupport.TEST_PASSWORD).token;
        adj = ctx.auth.login("adj1", TestSupport.TEST_PASSWORD).token;
        agent = ctx.auth.login("agent1", TestSupport.TEST_PASSWORD).token;
    }

    private static void expect(PiException.Code code, Runnable r) {
        try {
            r.run();
            Assert.fail("expected " + code);
        } catch (PiException e) {
            Assert.assertEquals(code, e.getCode());
        }
    }

    @Test
    public void taskVisibleToAssignedRoleAndCompletedByRoleHolder() {
        long id = wf.createTask(sup, "Review referral", "UNDERWRITER", null, "2026-03-10", "POLICY", Long.valueOf(7));
        List<Row> mine = wf.openTasks(uw);
        Assert.assertEquals(1, mine.size());
        Assert.assertEquals(id, mine.get(0).lng("id"));
        Assert.assertTrue(wf.openTasks(adj).isEmpty());
        wf.completeTask(uw, id);
        Assert.assertTrue(wf.openTasks(uw).isEmpty());
        Row done = ctx.db.queryOne("SELECT status, completed_at FROM task WHERE id = ?", Long.valueOf(id));
        Assert.assertEquals("DONE", done.str("status"));
        Assert.assertNotNull(done.get("completed_at"));
    }

    @Test
    public void completionWithoutRoleIsDeniedAndAudited() {
        final long id = wf.createTask(sup, "Review referral", "UNDERWRITER", null, "2026-03-10", null, null);
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                wf.completeTask(adj, id);
            }
        });
        Assert.assertEquals("OPEN", ctx.db.queryOne("SELECT status FROM task WHERE id = ?", Long.valueOf(id)).str("status"));
        Assert.assertFalse(ctx.audit.search("adj1", "task", "DENIED", 10).isEmpty());
    }

    @Test
    public void namedAssigneeOnlyAndCompletedTaskIsStateError() {
        final long id = wf.createTask(sup, "Call customer", "UNDERWRITER", "uw1", "2026-03-10", null, null);
        // a user with the role is the named assignee; the task also reached them as a notification
        Assert.assertEquals(1, wf.notificationsForMe(uw).size());
        wf.completeTask(uw, id);
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                wf.completeTask(uw, id);
            }
        });
    }

    @Test
    public void createTaskValidation() {
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                wf.createTask(sup, " ", "UNDERWRITER", null, "2026-03-10", null, null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                wf.createTask(sup, "x", "NO_ROLE", null, "2026-03-10", null, null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                wf.createTask(sup, "x", "UNDERWRITER", "adj1", "2026-03-10", null, null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                wf.createTask(sup, "x", "UNDERWRITER", null, "10/03/2026", null, null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                wf.createTask(sup, "x", "UNDERWRITER", null, "2026-03-10", "POLICY", null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                wf.createTask(sup, "x", "UNDERWRITER", null, "2026-03-10", "BOGUS", Long.valueOf(1));
            }
        });
    }

    @Test
    public void agentWithoutWorkflowPermissionDenied() {
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                wf.openTasks(agent);
            }
        });
    }

    @Test
    public void markReadByOtherUserDeniedAndAudited() {
        long note = ctx.db.insert("INSERT INTO notification (username, message, read_flag, created_at) VALUES ('uw1', 'hello', 'N', ?)",
                ctx.clock.now());
        final long id = note;
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                wf.markRead(adj, id);
            }
        });
        Assert.assertEquals("N", ctx.db.queryOne("SELECT read_flag FROM notification WHERE id = ?", Long.valueOf(id)).str("read_flag"));
        List<Row> denied = ctx.audit.search("adj1", "notification", "DENIED", 10);
        Assert.assertEquals(1, denied.size());
        Assert.assertEquals("NOTIFICATION_READ", denied.get(0).str("action_code"));
        wf.markRead(uw, id);
        Assert.assertEquals("Y", ctx.db.queryOne("SELECT read_flag FROM notification WHERE id = ?", Long.valueOf(id)).str("read_flag"));
    }

    @Test
    public void notificationsBoundedAndOwnOnly() {
        ctx.db.update("UPDATE config_setting SET setting_value = '3' WHERE setting_key = 'search.max_rows'");
        for (int i = 0; i < 8; i++) {
            ctx.db.update("INSERT INTO notification (username, message, read_flag, created_at) VALUES ('uw1', ?, 'N', ?)",
                    "note " + i, ctx.clock.now());
        }
        ctx.db.update("INSERT INTO notification (username, message, read_flag, created_at) VALUES ('adj1', 'other', 'N', ?)",
                ctx.clock.now());
        List<Row> mine = wf.notificationsForMe(uw);
        Assert.assertEquals(3, mine.size());
        Assert.assertEquals("note 7", mine.get(0).str("message"));
        for (Row r : wf.notificationsForMe(adj)) {
            Assert.assertEquals("other", r.str("message"));
        }
    }
}

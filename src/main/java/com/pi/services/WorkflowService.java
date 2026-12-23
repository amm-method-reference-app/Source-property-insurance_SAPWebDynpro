package com.pi.services;

import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.sql.Date;
import java.util.List;

/**
 * Tasks assigned to a role or a named user, and per-user notifications.
 */
public final class WorkflowService {

    private final Ctx ctx;

    public WorkflowService(Ctx ctx) {
        this.ctx = ctx;
    }

    /**
     * Creates an OPEN task for a role, optionally for one active user holding that role. The assignee (when named)
     * receives a notification. Returns the task id.
     */
    public long createTask(String token, final String title, final String assignedRole, final String assignedUser,
                           final String dueDate, final String refType, final Long refId) {
        final Principal p = ctx.require(token, Perm.WORKFLOW_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    String t = Shared.required(title, "Title", 160);
                    String role = Shared.required(assignedRole, "Assigned role", 20);
                    if (d.queryOne("SELECT role_code FROM role_def WHERE role_code = ?", role) == null) {
                        throw PiException.validation("Assigned role does not exist");
                    }
                    String user = Shared.optional(assignedUser, "Assigned user", 40);
                    if (user != null) {
                        Row u = d.queryOne("SELECT role_code FROM app_user WHERE username = ? AND active = 'Y'", user);
                        if (u == null || !role.equals(u.str("role_code"))) {
                            throw PiException.validation("Assigned user must be an active user holding the assigned role");
                        }
                    }
                    Date due = Shared.date(dueDate);
                    String rt = Shared.optional(refType, "Reference type", 10);
                    if (rt != null) {
                        checkRefType(rt);
                        if (refId == null) {
                            throw PiException.validation("Reference id is required when a reference type is given");
                        }
                    } else if (refId != null) {
                        throw PiException.validation("Reference type is required when a reference id is given");
                    }
                    long id = d.insert("INSERT INTO task (title, assigned_role, assigned_user, status, due_date, ref_type, "
                            + "ref_id, created_by, created_at) VALUES (?, ?, ?, 'OPEN', ?, ?, ?, ?, ?)",
                            t, role, user, due, rt, refId, p.getUsername(), ctx.clock.now());
                    if (user != null) {
                        Shared.notifyUser(ctx, user, "New task: " + t);
                    }
                    ctx.audit.record(p, "TASK_CREATE", "task", Long.valueOf(id), "SUCCESS", role + " " + due.toString());
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "TASK_CREATE", "task", null, e);
            throw e;
        }
    }

    /**
     * Completes an OPEN task. The caller must be the named assignee or hold the assigned role. The authorisation
     * check runs before the write transaction so that the DENIED audit row is committed on its own.
     */
    public void completeTask(String token, final long taskId) {
        final Principal p = ctx.require(token, Perm.WORKFLOW_WRITE);
        Row t = ctx.db.queryOne("SELECT assigned_role, assigned_user FROM task WHERE id = ?", Long.valueOf(taskId));
        if (t == null) {
            throw PiException.notFound("Task not found");
        }
        String assignee = t.str("assigned_user");
        boolean isAssignee = assignee != null && assignee.equals(p.getUsername());
        if (!isAssignee && !t.str("assigned_role").equals(p.getRole())) {
            ctx.audit.recordOutside(p, "TASK_COMPLETE", "task", Long.valueOf(taskId), "DENIED", "not the assignee or role");
            throw PiException.denied("You are not assigned to this task");
        }
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row cur = d.queryOne("SELECT status FROM task WHERE id = ?", Long.valueOf(taskId));
                    if (cur == null) {
                        throw PiException.notFound("Task not found");
                    }
                    if (!"OPEN".equals(cur.str("status"))) {
                        throw PiException.state("Task is not open");
                    }
                    int n = d.update("UPDATE task SET status = 'DONE', completed_at = ? WHERE id = ? AND status = 'OPEN'",
                            ctx.clock.now(), Long.valueOf(taskId));
                    if (n != 1) {
                        throw PiException.state("Task is not open");
                    }
                    ctx.audit.record(p, "TASK_COMPLETE", "task", Long.valueOf(taskId), "SUCCESS", null);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "TASK_COMPLETE", "task", Long.valueOf(taskId), e);
            throw e;
        }
    }

    /** Open tasks visible to the caller (assigned to them or to their role), earliest due date first, bounded. */
    public List<Row> openTasks(String token) {
        Principal p = ctx.require(token, Perm.WORKFLOW_WRITE);
        return ctx.db.query("SELECT id, title, assigned_role, assigned_user, due_date, ref_type, ref_id, created_by, created_at "
                + "FROM task WHERE status = 'OPEN' AND (assigned_user = ? OR assigned_role = ?) "
                + "ORDER BY due_date, id FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY",
                p.getUsername(), p.getRole());
    }

    /** The caller's own notifications, newest first, bounded. */
    public List<Row> notificationsForMe(String token) {
        Principal p = ctx.require(token, Perm.WORKFLOW_WRITE);
        return ctx.db.query("SELECT id, message, read_flag, created_at FROM notification WHERE username = ? "
                + "ORDER BY created_at DESC, id DESC FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY",
                p.getUsername());
    }

    /** Marks one of the caller's own notifications as read. Other users are denied and the attempt is audited. */
    public void markRead(String token, final long notificationId) {
        final Principal p = ctx.require(token, Perm.WORKFLOW_WRITE);
        Row n = ctx.db.queryOne("SELECT username FROM notification WHERE id = ?", Long.valueOf(notificationId));
        if (n == null) {
            throw PiException.notFound("Notification not found");
        }
        if (!p.getUsername().equals(n.str("username"))) {
            ctx.audit.recordOutside(p, "NOTIFICATION_READ", "notification", Long.valueOf(notificationId), "DENIED", "not owner");
            throw PiException.denied("You can only mark your own notifications as read");
        }
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    int changed = d.update("UPDATE notification SET read_flag = 'Y' WHERE id = ? AND username = ?",
                            Long.valueOf(notificationId), p.getUsername());
                    if (changed != 1) {
                        throw PiException.notFound("Notification not found");
                    }
                    ctx.audit.record(p, "NOTIFICATION_READ", "notification", Long.valueOf(notificationId), "SUCCESS", null);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "NOTIFICATION_READ", "notification", Long.valueOf(notificationId), e);
            throw e;
        }
    }

    private static void checkRefType(String refType) {
        if ("CUSTOMER".equals(refType) || "POLICY".equals(refType) || "CLAIM".equals(refType)
                || "INVOICE".equals(refType)) {
            return;
        }
        throw PiException.validation("Reference type must be CUSTOMER, POLICY, CLAIM or INVOICE");
    }
}

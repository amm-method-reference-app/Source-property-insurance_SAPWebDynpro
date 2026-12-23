package com.pi;

import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.security.AuthService;
import com.pi.security.PasswordHasher;
import com.pi.services.AdminService;
import com.pi.services.Ctx;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.Map;

public class AdminServiceTest {

    private Ctx ctx;
    private AdminService admin;
    private String adm;

    @Before
    public void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        admin = new AdminService(ctx);
        adm = ctx.auth.login("admin1", TestSupport.TEST_PASSWORD).token;
    }

    private static void expect(PiException.Code code, Runnable r) {
        try {
            r.run();
            Assert.fail("expected " + code);
        } catch (PiException e) {
            Assert.assertEquals(code, e.getCode());
        }
    }

    private Row userRow(String username) {
        for (Row r : admin.listUsers(adm)) {
            if (username.equals(r.str("username"))) {
                return r;
            }
        }
        return null;
    }

    @Test
    public void createUserReturnsWorkingTemporaryPassword() {
        AdminService.NewUser nu = admin.createUser(adm, "new.user_1", "New User", "ADJUSTER");
        Assert.assertTrue(nu.id > 0);
        Assert.assertEquals("new.user_1", nu.username);
        Assert.assertTrue(nu.temporaryPassword.length() >= 10);
        PasswordHasher.checkStrength(nu.temporaryPassword);
        AuthService.LoginResult lr = ctx.auth.login("new.user_1", nu.temporaryPassword);
        Assert.assertTrue(lr.mustChangePassword);
        Assert.assertEquals("ADJUSTER", lr.role);
        Assert.assertEquals("Y", userRow("new.user_1").str("must_change_password"));
        // the password never reaches the audit log
        for (Row a : ctx.audit.search(null, null, null, 1000)) {
            String detail = a.str("detail");
            Assert.assertTrue(detail == null || !detail.contains(nu.temporaryPassword));
        }
        int userCreates = 0;
        for (Row a : ctx.audit.search("admin1", "user", "SUCCESS", 100)) {
            if ("USER_CREATE".equals(a.str("action_code"))) {
                userCreates++;
                Assert.assertEquals("username=new.user_1 role=ADJUSTER", a.str("detail"));
            }
        }
        Assert.assertEquals(1, userCreates);
    }

    @Test
    public void createUserValidation() {
        admin.createUser(adm, "dup.user", "Dup", "AGENT");
        expect(PiException.Code.CONFLICT, new Runnable() {
            public void run() {
                admin.createUser(adm, "dup.user", "Dup Again", "AGENT");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.createUser(adm, "someone", "Someone", "NO_SUCH_ROLE");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.createUser(adm, "Upper", "Bad", "AGENT");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.createUser(adm, "ab", "Short", "AGENT");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.createUser(adm, "has space", "Bad", "AGENT");
            }
        });
        Assert.assertNull(userRow("someone"));
    }

    @Test
    public void billingCannotCreateUsers() {
        final String bill = ctx.auth.login("bill1", TestSupport.TEST_PASSWORD).token;
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                admin.createUser(bill, "sneaky", "Sneaky", "ADMIN");
            }
        });
        Assert.assertNull(userRow("sneaky"));
        Assert.assertFalse(ctx.audit.search("bill1", "permission", "DENIED", 10).isEmpty());
    }

    @Test
    public void adminCannotDeactivateSelfAndDeactivatedUserCannotLogin() {
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.setActive(adm, "admin1", false);
            }
        });
        admin.setActive(adm, "adj1", false);
        Assert.assertEquals("N", userRow("adj1").str("active"));
        try {
            ctx.auth.login("adj1", TestSupport.TEST_PASSWORD);
            Assert.fail("deactivated user must not log in");
        } catch (PiException e) {
            Assert.assertEquals(PiException.Code.AUTH, e.getCode());
        }
        admin.setActive(adm, "adj1", true);
        Assert.assertNotNull(ctx.auth.login("adj1", TestSupport.TEST_PASSWORD).token);
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                admin.setActive(adm, "ghost", true);
            }
        });
    }

    @Test
    public void resetPasswordReplacesOldPassword() {
        String fresh = admin.resetPassword(adm, "agent1");
        Assert.assertTrue(fresh.length() >= 10);
        PasswordHasher.checkStrength(fresh);
        Assert.assertTrue(ctx.auth.login("agent1", fresh).mustChangePassword);
        try {
            ctx.auth.login("agent1", TestSupport.TEST_PASSWORD);
            Assert.fail("old password must no longer work");
        } catch (PiException e) {
            Assert.assertEquals(PiException.Code.AUTH, e.getCode());
        }
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                admin.resetPassword(adm, "ghost");
            }
        });
    }

    @Test
    public void listUsersNeverExposesPasswordColumns() {
        List<Row> users = admin.listUsers(adm);
        Assert.assertEquals(7, users.size());
        for (Row r : users) {
            Assert.assertFalse(r.columnNames().contains("password_hash"));
            Assert.assertFalse(r.columnNames().contains("password_salt"));
            Assert.assertTrue(r.columnNames().contains("must_change_password"));
            Assert.assertTrue(r.columnNames().contains("locked_until"));
        }
        Assert.assertEquals(7, admin.listRoles(adm).size());
        Assert.assertTrue(admin.listRoles(adm).get(0).lng("permission_count") > 0);
    }

    @Test
    public void systemInfoHasNoSecretsAndIncludesDbRole() {
        Map<String, String> info = admin.systemInfo(adm);
        Assert.assertEquals("PI-LOCAL-SYNTHETIC-DEMO", info.get("dbRole"));
        Assert.assertEquals("0.1.0", info.get("appVersion"));
        Assert.assertEquals("1", info.get("activeSessions"));
        Assert.assertEquals("0", info.get("policyCount"));
        Assert.assertNotNull(info.get("dbDirectory"));
        for (Map.Entry<String, String> e : info.entrySet()) {
            String all = (e.getKey() + "=" + e.getValue()).toLowerCase();
            Assert.assertFalse(all.contains(TestSupport.TEST_PASSWORD.toLowerCase()));
            Assert.assertFalse(all.contains("password"));
        }
    }

    @Test
    public void auditSearchReturnsLoginRowsAndErrorLogFailures() {
        List<Row> logins = admin.auditSearch(adm, "admin1", null, null);
        boolean sawLogin = false;
        for (Row r : logins) {
            if ("LOGIN".equals(r.str("action_code"))) {
                sawLogin = true;
            }
        }
        Assert.assertTrue(sawLogin);
        try {
            admin.createUser(adm, "x", "Bad", "AGENT");
        } catch (PiException expected) {
            Assert.assertEquals(PiException.Code.VALIDATION, expected.getCode());
        }
        List<Row> errors = admin.errorLog(adm);
        Assert.assertFalse(errors.isEmpty());
        for (Row r : errors) {
            Assert.assertEquals("FAILURE", r.str("outcome"));
        }
        Assert.assertTrue(admin.jobHistory(adm, 10).isEmpty());
    }

    @Test
    public void settingsAndRatingFactors() {
        admin.updateSetting(adm, "search.max_rows", "150");
        Assert.assertEquals(150, ctx.config.searchLimit());
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.updateSetting(adm, "search.max_rows", "abc");
            }
        });
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                admin.updateSetting(adm, "no.such.key", "1");
            }
        });
        Assert.assertEquals(12, admin.ratingFactors(adm).size());
        admin.setBaseRate(adm, "NORTH", "MASONRY", 45);
        Assert.assertEquals(45L, ctx.db.queryLong("SELECT base_rate_bp FROM rating_factor WHERE territory_code = 'NORTH' "
                + "AND construction_code = 'MASONRY'"));
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                admin.setBaseRate(adm, "NORTH", "MASONRY", 10001);
            }
        });
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                admin.setBaseRate(adm, "MARS", "MASONRY", 50);
            }
        });
        final String aud = ctx.auth.login("aud1", TestSupport.TEST_PASSWORD).token;
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                admin.updateSetting(aud, "search.max_rows", "10");
            }
        });
        Assert.assertEquals("PI-LOCAL-SYNTHETIC-DEMO", admin.systemInfo(aud).get("dbRole"));
    }
}

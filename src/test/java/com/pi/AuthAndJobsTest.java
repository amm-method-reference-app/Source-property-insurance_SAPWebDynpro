package com.pi;

import com.pi.core.Clock;
import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.jobs.JobService;
import com.pi.security.AuthService;
import com.pi.security.PasswordHasher;
import com.pi.security.Principal;
import com.pi.services.BillingService;
import com.pi.services.ClaimService;
import com.pi.services.CustomerService;
import com.pi.services.Ctx;
import com.pi.services.PolicyService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Login, lockout, session expiry, password rules, and the batch job runner. Each test has its own database. */
public class AuthAndJobsTest {

    private Clock.Fixed clock;
    private Ctx ctx;

    @Before
    public void setUp() {
        clock = TestSupport.fixedClock("2026-03-01");
        ctx = TestSupport.newCtx(clock);
    }

    @After
    public void tearDown() {
        ctx.db.close();
    }

    // ---------------------------------------------------------------- login and lockout

    @Test
    public void correctPasswordReturnsASessionWithTheRoleOfTheUser() {
        AuthService.LoginResult r = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD);
        assertNotNull(r.token);
        assertEquals("SUPERVISOR", r.role);
        assertEquals("sup1", r.username);
        assertFalse(r.mustChangePassword);
        assertEquals(1, ctx.auth.activeSessionCount());
    }

    @Test
    public void wrongPasswordAndUnknownUserGiveTheSameGenericMessage() {
        String wrong = messageOf(new Runnable() {
            public void run() {
                ctx.auth.login("sup1", "Not-The-Password-1");
            }
        });
        String unknown = messageOf(new Runnable() {
            public void run() {
                ctx.auth.login("nobody-here", "Not-The-Password-1");
            }
        });
        assertEquals(wrong, unknown);
        assertEquals("Invalid username or password", wrong);
    }

    @Test
    public void blankUsernameOrPasswordIsRejectedBeforeAnyLookup() {
        assertAuthFailure(null, TestSupport.TEST_PASSWORD);
        assertAuthFailure("   ", TestSupport.TEST_PASSWORD);
        assertAuthFailure("sup1", "");
    }

    @Test
    public void failedAttemptsAccumulateThenLockTheAccount() {
        int max = ctx.config.getInt("auth.max_failed_logins");
        for (int i = 0; i < max - 1; i++) {
            assertAuthFailure("uw1", "wrong-password-" + i);
        }
        Row before = ctx.db.queryOne("SELECT failed_attempts, locked_until FROM app_user WHERE username = 'uw1'");
        assertEquals(max - 1, before.integer("failed_attempts"));
        assertTrue(before.isNull("locked_until"));

        assertAuthFailure("uw1", "wrong-password-final");
        Row locked = ctx.db.queryOne("SELECT failed_attempts, locked_until FROM app_user WHERE username = 'uw1'");
        assertEquals(0, locked.integer("failed_attempts"));
        assertFalse(locked.isNull("locked_until"));
    }

    @Test
    public void lockedAccountRejectsTheCorrectPasswordUntilTheLockExpires() {
        int max = ctx.config.getInt("auth.max_failed_logins");
        for (int i = 0; i < max; i++) {
            assertAuthFailure("adj1", "wrong-password-" + i);
        }
        assertAuthFailure("adj1", TestSupport.TEST_PASSWORD);

        long lockMinutes = ctx.config.getLong("auth.lockout_minutes");
        clock.advanceMinutes((int) lockMinutes + 1);
        AuthService.LoginResult r = ctx.auth.login("adj1", TestSupport.TEST_PASSWORD);
        assertEquals("ADJUSTER", r.role);
    }

    @Test
    public void successfulLoginClearsTheFailureCounter() {
        assertAuthFailure("bill1", "wrong-password-1");
        assertAuthFailure("bill1", "wrong-password-2");
        ctx.auth.login("bill1", TestSupport.TEST_PASSWORD);
        Row r = ctx.db.queryOne("SELECT failed_attempts FROM app_user WHERE username = 'bill1'");
        assertEquals(0, r.integer("failed_attempts"));
    }

    @Test
    public void inactiveAccountCannotLogIn() {
        ctx.db.update("UPDATE app_user SET active = 'N' WHERE username = 'aud1'");
        assertAuthFailure("aud1", TestSupport.TEST_PASSWORD);
    }

    @Test
    public void passwordsAreStoredAsSaltedHashesNeverPlainText() {
        Row r = ctx.db.queryOne("SELECT password_salt, password_hash FROM app_user WHERE username = 'agent1'");
        assertFalse(r.str("password_hash").contains(TestSupport.TEST_PASSWORD));
        assertTrue(PasswordHasher.verify(TestSupport.TEST_PASSWORD, r.str("password_salt"), r.str("password_hash")));
        assertFalse(PasswordHasher.verify(TestSupport.TEST_PASSWORD, PasswordHasher.newSalt(), r.str("password_hash")));
    }

    @Test
    public void logoutEndsTheSession() {
        final String token = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD).token;
        ctx.auth.logout(token);
        assertEquals(0, ctx.auth.activeSessionCount());
        expectCode(PiException.Code.AUTH, new Runnable() {
            public void run() {
                ctx.auth.resolve(token);
            }
        });
    }

    @Test
    public void idleSessionExpiresAfterTheConfiguredTimeout() {
        final String token = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD).token;
        ctx.auth.resolve(token);
        long timeout = ctx.config.getLong("auth.session_timeout_minutes");
        clock.advanceMinutes((int) timeout - 1);
        ctx.auth.resolve(token);
        clock.advanceMinutes((int) timeout + 1);
        expectCode(PiException.Code.AUTH, new Runnable() {
            public void run() {
                ctx.auth.resolve(token);
            }
        });
    }

    @Test
    public void activityKeepsTheSessionAlive() {
        final String token = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD).token;
        long timeout = ctx.config.getLong("auth.session_timeout_minutes");
        for (int i = 0; i < 5; i++) {
            clock.advanceMinutes((int) timeout - 5);
            ctx.auth.resolve(token);
        }
        assertEquals("sup1", ctx.auth.resolve(token).getUsername());
    }

    @Test
    public void resolveLoadsPermissionsFromTheRoleNotTheClient() {
        Principal p = ctx.auth.resolve(ctx.auth.login("agent1", TestSupport.TEST_PASSWORD).token);
        assertTrue(p.has("POLICY_WRITE"));
        assertFalse(p.has("POLICY_BIND"));
        assertFalse(p.has("ADMIN_USERS"));
    }

    @Test
    public void deactivatingAUserEndsTheirExistingSession() {
        final String token = ctx.auth.login("uw1", TestSupport.TEST_PASSWORD).token;
        ctx.db.update("UPDATE app_user SET active = 'N' WHERE username = 'uw1'");
        expectCode(PiException.Code.AUTH, new Runnable() {
            public void run() {
                ctx.auth.resolve(token);
            }
        });
    }

    // ---------------------------------------------------------------- password change and reset

    @Test
    public void changePasswordRequiresTheCurrentPasswordAndAPolicyCompliantNewOne() {
        final String token = ctx.auth.login("uw1", TestSupport.TEST_PASSWORD).token;
        expectCode(PiException.Code.AUTH, new Runnable() {
            public void run() {
                ctx.auth.changePassword(token, "wrong-current-1", "Fresh-Password-2");
            }
        });
        expectCode(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ctx.auth.changePassword(token, TestSupport.TEST_PASSWORD, "short1");
            }
        });
        expectCode(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ctx.auth.changePassword(token, TestSupport.TEST_PASSWORD, TestSupport.TEST_PASSWORD);
            }
        });
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'PASSWORD_CHANGE' "
                + "AND outcome = 'DENIED' AND actor = 'uw1'"));
    }

    @Test
    public void changePasswordReplacesTheStoredHash() {
        final String token = ctx.auth.login("uw1", TestSupport.TEST_PASSWORD).token;
        ctx.auth.changePassword(token, TestSupport.TEST_PASSWORD, "Fresh-Password-2");
        assertAuthFailure("uw1", TestSupport.TEST_PASSWORD);
        ctx.auth.login("uw1", "Fresh-Password-2");
    }

    @Test
    public void adminResetSetsTemporaryPasswordAndForcesAChange() {
        Principal admin = ctx.auth.resolve(ctx.auth.login("admin1", TestSupport.TEST_PASSWORD).token);
        ctx.auth.adminResetPassword(admin, "bill1", "Temp-Password-7");
        AuthService.LoginResult r = ctx.auth.login("bill1", "Temp-Password-7");
        assertTrue(r.mustChangePassword);
        assertAuthFailure("bill1", TestSupport.TEST_PASSWORD);
    }

    @Test
    public void adminResetOfUnknownUserIsNotFound() {
        final Principal admin = adminPrincipal();
        expectCode(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                ctx.auth.adminResetPassword(admin, "no-such-user", "Temp-Password-7");
            }
        });
    }

    // ---------------------------------------------------------------- batch jobs

    @Test
    public void unknownJobNameIsRejected() {
        final JobService jobs = newJobs();
        final String token = adminToken();
        expectCode(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                jobs.run(token, "NOT_A_JOB");
            }
        });
    }

    @Test
    public void jobsRequireTheJobRunPermissionAndTheDenialIsAudited() {
        final String token = ctx.auth.login("agent1", TestSupport.TEST_PASSWORD).token;
        final JobService jobs = newJobs();
        expectCode(PiException.Code.DENIED, new Runnable() {
            public void run() {
                jobs.run(token, JobService.EXPIRATION);
            }
        });
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM job_run"));
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE outcome = 'DENIED' AND actor = 'agent1'") >= 1L);
    }

    @Test
    public void everyJobRunIsRecordedWithStatusAndCount() {
        JobService.Result r = newJobs().run(adminToken(), JobService.EXPIRATION);
        assertEquals("SUCCEEDED", r.status);
        Row row = ctx.db.queryOne("SELECT job_name, status, processed_count FROM job_run WHERE id = ?", Long.valueOf(r.runId));
        assertEquals(JobService.EXPIRATION, row.str("job_name"));
        assertEquals("SUCCEEDED", row.str("status"));
        assertEquals(r.processed, row.integer("processed_count"));
    }

    @Test
    public void expirationJobIsIdempotentForTheSameDate() {
        seedExpiredPolicy();
        JobService jobs = newJobs();
        JobService.Result first = jobs.run(adminToken(), JobService.EXPIRATION);
        JobService.Result second = jobs.run(adminToken(), JobService.EXPIRATION);
        assertTrue(first.processed >= 1);
        assertEquals(0, second.processed);
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM policy WHERE status = 'ACTIVE' AND expiry_date < ?",
                Dates.parse("2026-03-01")));
    }

    @Test
    public void runSequenceRunsJobsInOrderAndStopsAtAnUnknownName() {
        String[] names = {JobService.PAYMENT, JobService.RESERVE};
        List<JobService.Result> results = newJobs().runSequence(adminToken(), names);
        assertEquals(2, results.size());
        assertEquals(JobService.PAYMENT, results.get(0).jobName);
        assertEquals(JobService.RESERVE, results.get(1).jobName);
        assertEquals(2L, ctx.db.queryLong("SELECT COUNT(*) FROM job_run"));

        final JobService jobs = newJobs();
        final String token = adminToken();
        final String[] bad = {JobService.PAYMENT, "BOGUS", JobService.RESERVE};
        expectCode(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                jobs.runSequence(token, bad);
            }
        });
        assertEquals(3L, ctx.db.queryLong("SELECT COUNT(*) FROM job_run"));
    }

    @Test
    public void jobNamesAreTheFiveBatchJobs() {
        assertEquals(5, JobService.jobNames().size());
        assertTrue(JobService.jobNames().contains(JobService.FRAUD));
    }

    // ---------------------------------------------------------------- helpers

    private JobService newJobs() {
        return new JobService(ctx, new PolicyService(ctx), new ClaimService(ctx), new BillingService(ctx));
    }

    private String adminToken() {
        return ctx.auth.login("admin1", TestSupport.TEST_PASSWORD).token;
    }

    private Principal adminPrincipal() {
        return ctx.auth.resolve(adminToken());
    }

    /** Binds a 1-month policy that started in January, then moves the clock past its expiry. */
    private void seedExpiredPolicy() {
        String admin = adminToken();
        CustomerService cs = new CustomerService(ctx);
        PolicyService ps = new PolicyService(ctx);
        clock.set("2026-01-01");
        long cid = cs.createCustomer(admin, "Expiry Probe", "expiry.probe@example.test", null);
        long pid = cs.addProperty(admin, cid, "9 Probe Road", "PR1 1AA", "NORTH", "MASONRY", 1990, 20000000L, false);
        long qid = ps.quote(admin, pid, 5000000L, 50000L, "2026-01-01", 1);
        ps.bind(admin, qid);
        clock.set("2026-03-01");
    }

    private void assertAuthFailure(String user, String password) {
        try {
            ctx.auth.login(user, password);
            fail("login should fail for " + user);
        } catch (PiException e) {
            assertEquals(PiException.Code.AUTH, e.getCode());
        }
    }

    private static void expectCode(PiException.Code code, Runnable r) {
        try {
            r.run();
            fail("expected " + code);
        } catch (PiException e) {
            assertEquals(code, e.getCode());
        }
    }

    private static String messageOf(Runnable r) {
        try {
            r.run();
            fail("expected a failure");
            return null;
        } catch (PiException e) {
            return e.getMessage();
        }
    }
}

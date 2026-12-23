package com.pi;

import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.security.Principal;
import com.pi.services.ClaimService;
import com.pi.services.Ctx;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ClaimServiceTest {

    private static Ctx ctx;
    private static ClaimService claims;
    private static int seq;

    @BeforeClass
    public static void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        claims = new ClaimService(ctx);
    }

    @AfterClass
    public static void tearDown() {
        ctx.db.close();
    }

    private static String login(String user) {
        return ctx.auth.login(user, TestSupport.TEST_PASSWORD).token;
    }

    /** Inserts customer -> property -> ACTIVE policy directly; returns the policy id. */
    static long activePolicy(Ctx c, String effective, String expiry, long limitCents, long premiumCents) {
        seq++;
        String tag = "CT" + seq + "-" + System.nanoTime() % 100000;
        long cust = c.db.insert("INSERT INTO customer (customer_no, full_name, status, created_by) VALUES (?, ?, 'ACTIVE', 'test')",
                "C-" + tag, "Synthetic Customer " + seq);
        long prop = c.db.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, construction_code, "
                + "year_built, replacement_cost_cents, flood_zone) VALUES (?, '1 Test Street', 'TE1 1ST', 'NORTH', 'MASONRY', 1990, ?, 'N')",
                Long.valueOf(cust), Long.valueOf(limitCents));
        return c.db.insert("INSERT INTO policy (policy_no, customer_id, property_id, status, coverage_limit_cents, deductible_cents, "
                + "annual_premium_cents, effective_date, expiry_date, term_months, created_by) "
                + "VALUES (?, ?, ?, 'ACTIVE', ?, 0, ?, ?, ?, 12, 'test')",
                "P-" + tag, Long.valueOf(cust), Long.valueOf(prop), Long.valueOf(limitCents), Long.valueOf(premiumCents),
                Dates.parse(effective), Dates.parse(expiry));
    }

    private static long standardPolicy(long limit) {
        return activePolicy(ctx, "2025-06-01", "2026-06-01", limit, 120000L);
    }

    private static void expect(PiException.Code code, Runnable r) {
        try {
            r.run();
            fail("Expected " + code);
        } catch (PiException e) {
            assertEquals(e.getMessage(), code, e.getCode());
        }
    }

    @Test
    public void fullLifecycle() {
        String adj = login("adj1");
        String sup = login("sup1");
        long pol = standardPolicy(10000000L);
        long id = claims.fileClaim(adj, pol, "2026-02-10", "FIRE", "Kitchen fire");
        Row c = claims.getClaim(adj, id);
        assertEquals("OPEN", c.str("status"));
        assertEquals("CLM-" + String.format("%06d", Long.valueOf(id)), c.str("claim_no"));
        assertEquals("adj1", c.str("created_by"));

        claims.assign(adj, id, "adj1");
        claims.addActivity(adj, id, "Site visit booked");
        claims.setReserve(adj, id, 300000L);
        long payId = claims.requestPayment(adj, id, "Builder Ltd", 120000L);
        boolean pending = false;
        for (Row r : claims.pendingPayments(sup)) {
            if (r.lng("id") == payId) {
                pending = true;
            }
        }
        assertTrue(pending);
        claims.approvePayment(sup, payId);

        c = claims.getClaim(adj, id);
        assertEquals(120000L, c.lng("paid_cents"));
        List<Row> pays = claims.payments(adj, id);
        assertEquals(1, pays.size());
        assertEquals("PAID", pays.get(0).str("status"));
        assertEquals("sup1", pays.get(0).str("approved_by"));

        claims.settle(adj, id);
        c = claims.getClaim(adj, id);
        assertEquals("SETTLED", c.str("status"));
        assertEquals(0L, c.lng("reserve_cents"));
        claims.close(adj, id);
        c = claims.getClaim(adj, id);
        assertEquals("CLOSED", c.str("status"));
        assertTrue(!c.isNull("closed_at"));

        List<Row> acts = claims.activities(adj, id);
        assertEquals("FILED", acts.get(0).str("activity_type"));
        boolean sawPayment = false;
        for (Row a : acts) {
            if ("PAYMENT".equals(a.str("activity_type"))) {
                sawPayment = true;
            }
        }
        assertTrue(sawPayment);
        assertTrue(claims.searchClaims(adj, "CLOSED", "kitchen").size() >= 1);
        assertEquals(1, claims.claimsForPolicy(adj, pol).size());
    }

    @Test
    public void fileValidation() {
        final String adj = login("adj1");
        final long pol = standardPolicy(1000000L);
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.fileClaim(adj, pol, "2027-01-01", "FIRE", "Out of period");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.fileClaim(adj, pol, "2026-02-01", "ALIENS", "Bad cause");
            }
        });
        ctx.db.update("UPDATE policy SET status = 'CANCELLED' WHERE id = ?", Long.valueOf(pol));
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                claims.fileClaim(adj, pol, "2026-02-01", "FIRE", "Cancelled policy");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.searchClaims(adj, "NOPE", null);
            }
        });
    }

    @Test
    public void requesterCannotApproveOwnPayment() {
        final String sup = login("sup1");
        long pol = standardPolicy(1000000L);
        long id = claims.fileClaim(sup, pol, "2026-02-10", "WATER", "Burst pipe");
        claims.setReserve(sup, id, 50000L);
        final long payId = claims.requestPayment(sup, id, "Plumber", 10000L);
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.approvePayment(sup, payId);
            }
        });
        assertEquals("REQUESTED", claims.payments(sup, id).get(0).str("status"));
    }

    @Test
    public void overReservePaymentRejected() {
        final String adj = login("adj1");
        final String adjTok = adj;
        final long pol = standardPolicy(1000000L);
        final long id = claims.fileClaim(adj, pol, "2026-02-10", "THEFT", "Bike stolen");
        claims.setReserve(adj, id, 50000L);
        try {
            claims.requestPayment(adj, id, "Insured", 50001L);
            fail("expected validation");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
            assertTrue(e.getMessage().contains("exceeds the outstanding reserve"));
        }
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.setReserve(adj, id, 2000000L);
            }
        });
    }

    @Test
    public void thresholdRequiresAdmin() {
        String adj = login("adj1");
        final String sup = login("sup1");
        String admin = login("admin1");
        long pol = standardPolicy(5000000L);
        long id = claims.fileClaim(adj, pol, "2026-02-10", "STORM", "Roof damage");
        claims.setReserve(adj, id, 700000L);
        final long payId = claims.requestPayment(adj, id, "Roofer", 600000L);
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                claims.approvePayment(sup, payId);
            }
        });
        assertEquals(0L, claims.getClaim(adj, id).lng("paid_cents"));
        claims.approvePayment(admin, payId);
        assertEquals(600000L, claims.getClaim(adj, id).lng("paid_cents"));
        assertEquals("PAID", claims.payments(adj, id).get(0).str("status"));
    }

    @Test
    public void coverageLimitBreachRollsBack() {
        String adj = login("adj1");
        final String sup = login("sup1");
        long pol = standardPolicy(400000L);
        long id = claims.fileClaim(adj, pol, "2026-02-10", "FLOOD", "Ground floor flooded");
        claims.setReserve(adj, id, 300000L);
        final long payId = claims.requestPayment(adj, id, "Restorer", 300000L);
        // Limit reduced after reserving (e.g. by an endorsement): approval must now fail atomically.
        ctx.db.update("UPDATE policy SET coverage_limit_cents = 200000 WHERE id = ?", Long.valueOf(pol));
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.approvePayment(sup, payId);
            }
        });
        assertEquals(0L, claims.getClaim(adj, id).lng("paid_cents"));
        Row pay = claims.payments(adj, id).get(0);
        assertEquals("REQUESTED", pay.str("status"));
        assertTrue(pay.isNull("approved_by"));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'CLAIM_PAYMENT_APPROVE' "
                + "AND entity_id = ? AND outcome = 'SUCCESS'", String.valueOf(payId)));
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'CLAIM_PAYMENT_APPROVE' "
                + "AND entity_id = ? AND outcome = 'FAILURE'", String.valueOf(payId)) >= 1);
    }

    @Test
    public void fraudReviewBlocksApproval() {
        String adj = login("adj1");
        final String sup = login("sup1");
        long pol = standardPolicy(1000000L);
        long id = claims.fileClaim(adj, pol, "2026-02-10", "OTHER", "Unusual loss");
        claims.setReserve(adj, id, 100000L);
        final long payId = claims.requestPayment(adj, id, "Insured", 10000L);
        claims.flagFraud(sup, id, "Inconsistent statements");
        assertEquals("FRAUD_REVIEW", claims.getClaim(adj, id).str("status"));
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                claims.approvePayment(sup, payId);
            }
        });
        assertEquals("REQUESTED", claims.payments(adj, id).get(0).str("status"));
        claims.clearFraud(sup, id, "Statements verified");
        assertEquals("OPEN", claims.getClaim(adj, id).str("status"));
        claims.approvePayment(sup, payId);
        assertEquals(10000L, claims.getClaim(adj, id).lng("paid_cents"));
    }

    @Test
    public void screenForFraudFlagsEarlyLoss() {
        String adj = login("adj1");
        Principal job = ctx.auth.resolve(login("admin1"));
        long pol = activePolicy(ctx, "2026-02-15", "2027-02-15", 1000000L, 90000L);
        long id = claims.fileClaim(adj, pol, "2026-02-20", "FIRE", "Fire five days after inception");
        int flagged = claims.screenForFraud(job, Dates.parse("2026-03-01"));
        assertTrue(flagged >= 1);
        Row c = claims.getClaim(adj, id);
        assertEquals("FRAUD_REVIEW", c.str("status"));
        assertTrue(c.str("fraud_note").startsWith("AUTO: "));
        assertEquals(0, claims.screenForFraud(job, Dates.parse("2026-03-01")));
    }

    @Test
    public void reviewReservesCreatesTaskOnce() {
        String adj = login("adj1");
        String sup = login("sup1");
        Principal job = ctx.auth.resolve(login("admin1"));
        long pol = standardPolicy(1000000L);
        long id = claims.fileClaim(adj, pol, "2026-02-10", "WATER", "Leak");
        claims.setReserve(adj, id, 100000L);
        long payId = claims.requestPayment(adj, id, "Plumber", 80000L);
        claims.approvePayment(sup, payId);
        int created = claims.reviewReserves(job, Dates.parse("2026-03-01"));
        assertTrue(created >= 1);
        String claimNo = claims.getClaim(adj, id).str("claim_no");
        Row task = ctx.db.queryOne("SELECT assigned_role, due_date, ref_type FROM task WHERE title = ? AND ref_id = ?",
                "Review reserve for " + claimNo, Long.valueOf(id));
        assertEquals("ADJUSTER", task.str("assigned_role"));
        assertEquals("2026-03-08", Dates.format(task.date("due_date")));
        assertEquals("CLAIM", task.str("ref_type"));
        assertEquals(0, claims.reviewReserves(job, Dates.parse("2026-03-01")));
    }

    @Test
    public void auditorCannotFileClaims() {
        final String aud = login("aud1");
        final long pol = standardPolicy(1000000L);
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                claims.fileClaim(aud, pol, "2026-02-10", "FIRE", "Should not be filed");
            }
        });
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE actor = 'aud1' AND outcome = 'DENIED'") >= 1);
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM claim WHERE policy_id = ?", Long.valueOf(pol)));
        assertEquals(0, claims.claimsForPolicy(aud, pol).size());
    }

    @Test
    public void recoveryCannotExceedPaid() {
        final String adj = login("adj1");
        String sup = login("sup1");
        long pol = standardPolicy(1000000L);
        final long id = claims.fileClaim(adj, pol, "2026-02-10", "THEFT", "Burglary");
        claims.setReserve(adj, id, 200000L);
        claims.approvePayment(sup, claims.requestPayment(adj, id, "Insured", 100000L));
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.recordRecovery(adj, id, "Third party insurer", 100001L);
            }
        });
        claims.recordRecovery(adj, id, "Third party insurer", 60000L);
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                claims.recordRecovery(adj, id, "Salvage", 40001L);
            }
        });
        claims.recordRecovery(adj, id, "Salvage", 40000L);
        assertEquals(100000L, claims.getClaim(adj, id).lng("recovery_cents"));
    }
}

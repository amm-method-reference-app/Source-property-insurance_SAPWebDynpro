package com.pi;

import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.services.CustomerService;
import com.pi.services.Ctx;
import com.pi.services.PolicyService;
import com.pi.services.UnderwritingService;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class UnderwritingServiceTest {

    private static final long BIG = 60000000L;     // above the 50,000,000 referral limit

    private static Ctx ctx;
    private static CustomerService cs;
    private static PolicyService ps;
    private static UnderwritingService uw;
    private static String admin;
    private static String uw1;
    private static String sup1;
    private static long propertyId;
    private static int seq;

    @BeforeClass
    public static void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        cs = new CustomerService(ctx);
        ps = new PolicyService(ctx);
        uw = new UnderwritingService(ctx);
        admin = ctx.auth.login("admin1", TestSupport.TEST_PASSWORD).token;
        uw1 = ctx.auth.login("uw1", TestSupport.TEST_PASSWORD).token;
        sup1 = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD).token;
        long cid = cs.createCustomer(admin, "Underwriting Customer", "uwc@example.test", null);
        propertyId = cs.addProperty(admin, cid, "1 Risk Lane", "RK1 1AA", "COASTAL", "FRAME", 1975, 90000000L, true);
    }

    @AfterClass
    public static void tearDown() {
        ctx.db.close();
    }

    private static long referral(long policyId) {
        return ctx.db.queryOne("SELECT id FROM underwriting_referral WHERE policy_id = ?", Long.valueOf(policyId)).lng("id");
    }

    @Test
    public void sameUnderwriterCannotDecideOwnReferral() {
        long policyId = ps.quote(uw1, propertyId, BIG, 100000L, "2026-03-01", 12);
        long ref = referral(policyId);
        assertEquals(1, countOpen(ref));
        try {
            uw.decideReferral(uw1, ref, true, "self approve");
            fail("self-approval accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
            assertTrue(e.getMessage().indexOf("different underwriter") >= 0);
        }
        assertEquals("OPEN", ctx.db.queryOne("SELECT status FROM underwriting_referral WHERE id = ?", Long.valueOf(ref)).str("status"));
        assertEquals("REFERRED", ps.getPolicy(admin, policyId).str("status"));
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'DECIDE_REFERRAL' "
                + "AND outcome = 'FAILURE' AND entity_id = ?", String.valueOf(ref)));
    }

    private static int countOpen(long referralId) {
        return (int) ctx.db.queryLong("SELECT COUNT(*) FROM underwriting_referral WHERE id = ? AND status = 'OPEN'",
                Long.valueOf(referralId));
    }

    @Test
    public void differentUnderwriterApprovesAndPolicyCanBeBound() {
        long policyId = ps.quote(uw1, propertyId, BIG, 100000L, "2026-03-01", 12);
        long ref = referral(policyId);
        boolean listed = false;
        List<Row> open = uw.openReferrals(sup1);
        for (Row r : open) {
            if (r.lng("id") == ref) {
                listed = true;
            }
        }
        assertTrue(listed);
        uw.decideReferral(sup1, ref, true, "Approved after survey");
        Row r = ctx.db.queryOne("SELECT status, decided_by, decided_at, decision_note FROM underwriting_referral WHERE id = ?",
                Long.valueOf(ref));
        assertEquals("APPROVED", r.str("status"));
        assertEquals("sup1", r.str("decided_by"));
        assertEquals("Approved after survey", r.str("decision_note"));
        assertTrue(r.get("decided_at") != null);
        assertEquals("QUOTED", ps.getPolicy(admin, policyId).str("status"));
        assertEquals(BIG, ps.getPolicy(admin, policyId).lng("coverage_limit_cents"));
        ps.bind(admin, policyId);
        assertEquals("ACTIVE", ps.getPolicy(admin, policyId).str("status"));
        try {
            uw.decideReferral(sup1, ref, false, null);
            fail("decided twice");
        } catch (PiException e) {
            assertEquals(PiException.Code.STATE, e.getCode());
        }
    }

    @Test
    public void declineSetsPolicyDeclined() {
        long policyId = ps.quote(uw1, propertyId, BIG, 100000L, "2026-03-01", 12);
        long ref = referral(policyId);
        uw.decideReferral(admin, ref, false, "Too risky");
        assertEquals("DECLINED", ps.getPolicy(admin, policyId).str("status"));
        assertEquals("DECLINED", ctx.db.queryOne("SELECT status FROM underwriting_referral WHERE id = ?", Long.valueOf(ref)).str("status"));
        for (Row r : uw.openReferrals(admin)) {
            assertTrue(r.lng("id") != ref);
        }
    }

    @Test
    public void decisionNoteLengthAndMissingReferral() {
        long policyId = ps.quote(uw1, propertyId, BIG, 100000L, "2026-03-01", 12);
        long ref = referral(policyId);
        StringBuilder note = new StringBuilder();
        for (int i = 0; i < 201; i++) {
            note.append('n');
        }
        try {
            uw.decideReferral(sup1, ref, true, note.toString());
            fail("201-char note accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        try {
            uw.decideReferral(sup1, 999999L, true, null);
            fail("missing referral decided");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
    }

    @Test
    public void moratoriumValidationAndListing() {
        long id = uw.createMoratorium(uw1, "north", "2030-01-01", "2030-01-31", "Synthetic wildfire hold");
        boolean found = false;
        for (Row r : uw.listMoratoria(uw1)) {
            if (r.lng("id") == id) {
                found = true;
                assertEquals("NORTH", r.str("territory_code"));
            }
        }
        assertTrue(found);
        try {
            uw.createMoratorium(uw1, "NORTH", "2030-02-01", "2030-01-01", "Backwards");
            fail("end before start accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        try {
            uw.createMoratorium(uw1, "MARS", "2030-01-01", "2030-01-31", "No such place");
            fail("unknown territory accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        try {
            uw.createMoratorium(uw1, "NORTH", "2030-01-01", "2030-01-31", "  ");
            fail("blank reason accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        // a one-day moratorium (end == start) is valid
        uw.createMoratorium(uw1, "CENTRAL", "2030-05-05", "2030-05-05", "One day freeze");
    }

    @Test
    public void billingCannotCreateMoratoriumOrDecide() {
        String bill = ctx.auth.login("bill1", TestSupport.TEST_PASSWORD).token;
        try {
            uw.createMoratorium(bill, "NORTH", "2031-01-01", "2031-01-31", "Not allowed");
            fail("billing created a moratorium");
        } catch (PiException e) {
            assertEquals(PiException.Code.DENIED, e.getCode());
        }
        try {
            uw.openReferrals(bill);
            fail("billing listed referrals");
        } catch (PiException e) {
            assertEquals(PiException.Code.DENIED, e.getCode());
        }
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE actor = 'bill1' AND outcome = 'DENIED'") >= 2);
        assertTrue(uw.listMoratoria(bill) != null);        // POLICY_READ is enough to list
    }

    @Test
    public void evaluateRiskReportsFactorsAndRecentClaims() {
        long policyId = ps.quote(uw1, propertyId, 10000000L, 100000L, "2026-03-01", 12);
        ps.bind(admin, policyId);
        insertClaim(policyId, "CLM-UW-1", "2025-06-01");     // within 5 years
        insertClaim(policyId, "CLM-UW-2", "2019-01-01");     // older than 5 years
        Row r = uw.evaluateRisk(uw1, propertyId);
        assertEquals("FRAME", r.str("construction_code"));
        assertEquals(1975, r.integer("year_built"));
        assertEquals("Y", r.str("flood_zone"));
        assertEquals(94L, r.lng("base_rate_bp"));
        assertEquals(1L, r.lng("claims_5y"));
        try {
            uw.evaluateRisk(uw1, 999999L);
            fail("missing property evaluated");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
    }

    private static void insertClaim(long policyId, String no, String lossDate) {
        seq++;
        ctx.db.update("INSERT INTO claim (claim_no, policy_id, loss_date, cause_code, description, status, reserve_cents, paid_cents, "
                + "recovery_cents, created_by, created_at) VALUES (?, ?, ?, 'FIRE', 'Synthetic loss', 'OPEN', 0, 0, 0, 'adj1', ?)",
                no, Long.valueOf(policyId), java.sql.Date.valueOf(lossDate), ctx.clock.now());
    }

    @Test
    public void worksheetShowsBreakdownAndReferralFlag() {
        long small = ps.quote(uw1, propertyId, 10000000L, 100000L, "2026-03-01", 12);
        Row w = uw.worksheet(uw1, small);
        assertEquals(94L, w.lng("base_rate_bp"));
        assertEquals(94000L, w.lng("base_premium_cents"));            // 10,000,000 x 94 bp
        assertEquals(235L, w.lng("flood_surcharge_cents"));           // 94,000 x 25 bp
        assertEquals(94235L, w.lng("quoted_premium_cents"));
        assertEquals(w.lng("stored_premium_cents"), w.lng("quoted_premium_cents"));
        assertEquals("N", w.str("requires_referral"));
        assertEquals("N", w.str("minimum_applied"));
        assertEquals(50000000L, w.lng("referral_limit_cents"));
        long big = ps.quote(uw1, propertyId, BIG, 100000L, "2026-03-01", 12);
        assertEquals("Y", uw.worksheet(uw1, big).str("requires_referral"));
        try {
            uw.worksheet(uw1, 999999L);
            fail("missing policy worksheet");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
    }
}

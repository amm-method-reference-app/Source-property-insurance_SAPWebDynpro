package com.pi;

import com.pi.core.Clock;
import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.security.Principal;
import com.pi.services.CustomerService;
import com.pi.services.Ctx;
import com.pi.services.PolicyService;
import com.pi.services.Rating;
import com.pi.services.UnderwritingService;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PolicyServiceTest {

    private static final long LIMIT = 10000000L;          // 100,000.00 -> NORTH/MASONRY 42 bp = 42,000 cents
    private static final long PREMIUM = 42000L;

    private static Clock.Fixed clock;
    private static Ctx ctx;
    private static CustomerService cs;
    private static PolicyService ps;
    private static UnderwritingService uw;
    private static String admin;
    private static int seq;

    @BeforeClass
    public static void setUp() {
        clock = TestSupport.fixedClock("2026-03-01");
        ctx = TestSupport.newCtx(clock);
        cs = new CustomerService(ctx);
        ps = new PolicyService(ctx);
        uw = new UnderwritingService(ctx);
        admin = login("admin1");
        ctx.db.update("INSERT INTO treaty (treaty_code, name, capacity_cents, ceded_cents, cession_bp, effective_from, effective_to, active) "
                + "VALUES (?, ?, ?, 0, ?, ?, ?, 'Y')", "TRT-TEST", "Synthetic Treaty", Long.valueOf(1000000000000L),
                Integer.valueOf(5000), java.sql.Date.valueOf("2026-01-01"), java.sql.Date.valueOf("2030-01-01"));
    }

    @AfterClass
    public static void tearDown() {
        ctx.db.close();
    }

    private static String login(String user) {
        return ctx.auth.login(user, TestSupport.TEST_PASSWORD).token;
    }

    private static long newProperty(String territory, String construction, boolean flood) {
        seq++;
        long cid = cs.createCustomer(admin, "Policy Tester " + seq, "pt" + seq + "@example.test", null);
        return cs.addProperty(admin, cid, seq + " Test Street", "TS1 1AA", territory, construction, 2000, 50000000L, flood);
    }

    private static long boundPolicy() {
        long id = ps.quote(admin, newProperty("NORTH", "MASONRY", false), LIMIT, 100000L, "2026-03-01", 12);
        ps.bind(admin, id);
        return id;
    }

    private static void addReceipt(long policyId, long cents) {
        seq++;
        ctx.db.update("INSERT INTO payment_txn (txn_ref, policy_id, invoice_id, txn_type, amount_cents, status, entered_by, "
                + "approved_by, received_date, created_at) VALUES (?, ?, NULL, 'RECEIPT', ?, 'POSTED', 'bill1', NULL, ?, ?)",
                "RCT-T" + seq, Long.valueOf(policyId), Long.valueOf(cents), clock.today(), clock.now());
    }

    private static String status(long policyId) {
        return ctx.db.queryOne("SELECT status FROM policy WHERE id = ?", Long.valueOf(policyId)).str("status");
    }

    private static void expect(PiException.Code code, Runnable r) {
        try {
            r.run();
            fail("expected " + code);
        } catch (PiException e) {
            assertEquals(code, e.getCode());
        }
    }

    // ------------------------------------------------------------------ pricing

    @Test
    public void ratingBaseFloodMinimumAndRounding() {
        Rating.Quote plain = Rating.price(ctx.db, ctx.config, LIMIT, "NORTH", "MASONRY", false);
        assertEquals(42L, plain.baseRateBp);
        assertEquals(PREMIUM, plain.basePremiumCents);
        assertEquals(0L, plain.floodSurchargeCents);
        assertEquals(PREMIUM, plain.premiumCents);
        assertEquals(false, plain.minimumApplied);

        Rating.Quote flood = Rating.price(ctx.db, ctx.config, LIMIT, "NORTH", "MASONRY", true);
        assertEquals(105L, flood.floodSurchargeCents);          // 42,000 x 25 bp = 105
        assertEquals(PREMIUM + 105L, flood.premiumCents);

        Rating.Quote min = Rating.price(ctx.db, ctx.config, 100000L, "NORTH", "MASONRY", false);
        assertEquals(420L, min.basePremiumCents);
        assertEquals(5000L, min.premiumCents);
        assertTrue(min.minimumApplied);

        assertEquals(1L, Money.mulBp(125L, 40L));                // 0.5 rounds up
        assertEquals(0L, Money.mulBp(124L, 40L));                // 0.496 rounds down
        Rating.Quote half = Rating.price(ctx.db, ctx.config, 12500000L + 125L, "NORTH", "STEEL", false);
        assertEquals(45000L, half.basePremiumCents);             // 12,500,125 x 36 bp = 45,000.45 rounds down
    }

    @Test
    public void ratingRejectsUnknownFactor() {
        try {
            Rating.price(ctx.db, ctx.config, LIMIT, "MARS", "MASONRY", false);
            fail("unknown territory priced");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    // ------------------------------------------------------------------ quote

    @Test
    public void quoteBelowReferralLimitIsQuoted() {
        long prop = newProperty("NORTH", "MASONRY", true);
        long id = ps.quote(admin, prop, LIMIT, 100000L, "2026-03-01", 12);
        Row r = ps.getPolicy(admin, id);
        assertEquals("QUOTED", r.str("status"));
        assertEquals("POL-" + String.format("%06d", Long.valueOf(id)), r.str("policy_no"));
        assertEquals(PREMIUM + 105L, r.lng("annual_premium_cents"));
        assertEquals("2027-03-01", r.date("expiry_date").toString());
        assertEquals("admin1", r.str("created_by"));
        assertNull(r.str("referral_reason"));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM underwriting_referral WHERE policy_id = ?", Long.valueOf(id)));
        assertEquals(id, ps.findPolicyByNo(admin, r.str("policy_no")).lng("id"));
    }

    @Test
    public void quoteAboveReferralLimitIsReferredWithOpenReferral() {
        long id = ps.quote(admin, newProperty("CENTRAL", "FRAME", false), 60000000L, 100000L, "2026-03-01", 6);
        Row r = ps.getPolicy(admin, id);
        assertEquals("REFERRED", r.str("status"));
        assertNotNull(r.str("referral_reason"));
        Row ref = ctx.db.queryOne("SELECT status, reason FROM underwriting_referral WHERE policy_id = ?", Long.valueOf(id));
        assertEquals("OPEN", ref.str("status"));
        try {
            ps.bind(admin, id);
            fail("referred policy bound");
        } catch (PiException e) {
            assertEquals(PiException.Code.STATE, e.getCode());
        }
    }

    @Test
    public void quoteValidation() {
        final long prop = newProperty("NORTH", "MASONRY", false);
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, LIMIT, "2026-03-01", 12);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, LIMIT + 1, "2026-03-01", 12);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, 0L, "2026-03-01", 13);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, 0L, "2026-03-01", 0);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, 0L, 0L, "2026-03-01", 12);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, -1L, "2026-03-01", 12);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, 0L, "2026-02-28", 12);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.quote(admin, prop, LIMIT, 0L, "not-a-date", 12);
            }
        });
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                ps.quote(admin, 999999L, LIMIT, 0L, "2026-03-01", 12);
            }
        });
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM policy WHERE property_id = ?", Long.valueOf(prop)));
    }

    @Test
    public void quoteBlockedByMoratorium() {
        final long prop = newProperty("COASTAL", "STEEL", false);
        uw.createMoratorium(admin, "COASTAL", "2028-06-01", "2028-06-30", "Synthetic storm season hold");
        try {
            ps.quote(admin, prop, LIMIT, 0L, "2028-06-15", 12);
            fail("quote inside moratorium accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
            assertTrue(e.getMessage().toLowerCase().indexOf("moratorium") >= 0);
        }
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM policy WHERE property_id = ?", Long.valueOf(prop)));
        long ok = ps.quote(admin, prop, LIMIT, 0L, "2028-07-01", 12);
        assertEquals("QUOTED", status(ok));
    }

    // ------------------------------------------------------------------ bind

    @Test
    public void bindActivatesAndCreatesInvoiceCommissionAndCession() {
        long id = ps.quote(admin, newProperty("NORTH", "MASONRY", false), LIMIT, 100000L, "2026-03-01", 12);
        long invoiceId = ps.bind(admin, id);
        assertEquals("ACTIVE", status(id));
        Row inv = ctx.db.queryOne("SELECT policy_id, amount_cents, paid_cents, status, due_date FROM invoice WHERE id = ?",
                Long.valueOf(invoiceId));
        assertEquals(id, inv.lng("policy_id"));
        assertEquals(PREMIUM, inv.lng("amount_cents"));
        assertEquals("OPEN", inv.str("status"));
        assertEquals("2026-03-31", inv.date("due_date").toString());
        Row com = ctx.db.queryOne("SELECT agent_username, amount_cents FROM commission WHERE policy_id = ?", Long.valueOf(id));
        assertEquals("admin1", com.str("agent_username"));
        assertEquals(Money.mulBp(PREMIUM, 1000L), com.lng("amount_cents"));
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(id)));
        try {
            ps.bind(admin, id);
            fail("bound twice");
        } catch (PiException e) {
            assertEquals(PiException.Code.STATE, e.getCode());
        }
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ?", Long.valueOf(id)));
    }

    @Test
    public void billingCannotQuoteOrBindAndAgentCannotBind() {
        long prop = newProperty("NORTH", "MASONRY", false);
        long id = ps.quote(admin, prop, LIMIT, 0L, "2026-03-01", 12);
        String bill = login("bill1");
        String agent = login("agent1");
        long before = ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE outcome = 'DENIED' AND actor = 'bill1'");
        try {
            ps.quote(bill, prop, LIMIT, 0L, "2026-03-01", 12);
            fail("billing quoted");
        } catch (PiException e) {
            assertEquals(PiException.Code.DENIED, e.getCode());
        }
        try {
            ps.bind(bill, id);
            fail("billing bound");
        } catch (PiException e) {
            assertEquals(PiException.Code.DENIED, e.getCode());
        }
        assertEquals(before + 2, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE outcome = 'DENIED' AND actor = 'bill1'"));
        long agentBefore = ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE outcome = 'DENIED' AND actor = 'agent1'");
        try {
            ps.bind(agent, id);
            fail("agent bound");
        } catch (PiException e) {
            assertEquals(PiException.Code.DENIED, e.getCode());
        }
        assertEquals(agentBefore + 1, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE outcome = 'DENIED' AND actor = 'agent1'"));
        assertEquals("QUOTED", status(id));
        // an agent may quote
        long agentQuote = ps.quote(agent, prop, LIMIT, 0L, "2026-03-01", 12);
        assertEquals("agent1", ps.getPolicy(admin, agentQuote).str("created_by"));
    }

    // ------------------------------------------------------------------ search

    @Test
    public void searchFiltersAndIsBounded() {
        long id = boundPolicy();
        String no = ps.getPolicy(admin, id).str("policy_no");
        List<Row> byNo = ps.searchPolicies(admin, "ACTIVE", no);
        assertEquals(1, byNo.size());
        assertEquals(id, byNo.get(0).lng("id"));
        String name = ps.getPolicy(admin, id).str("customer_name");
        assertTrue(ps.searchPolicies(admin, null, name).size() >= 1);
        assertEquals(0, ps.searchPolicies(admin, "EXPIRED", no).size());
        assertEquals(1, ps.policiesForCustomer(admin, ps.getPolicy(admin, id).lng("customer_id")).size());
        try {
            ps.searchPolicies(admin, "BOGUS", null);
            fail("bad status accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        ctx.config.set("search.max_rows", "2");
        try {
            assertTrue(ps.searchPolicies(admin, null, "").size() <= 2);
        } finally {
            ctx.config.set("search.max_rows", "200");
        }
        try {
            ps.getPolicy(admin, 999999L);
            fail("missing policy returned");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
    }

    // ------------------------------------------------------------------ endorse

    @Test
    public void endorseChangesPremiumAndInvoicesIncreases() {
        long id = boundPolicy();
        long change = ps.endorse(admin, id, "Increase limit", 20000000L);
        assertEquals(PREMIUM, change);
        Row r = ps.getPolicy(admin, id);
        assertEquals(20000000L, r.lng("coverage_limit_cents"));
        assertEquals(2 * PREMIUM, r.lng("annual_premium_cents"));
        assertEquals(2L, ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ?", Long.valueOf(id)));
        long down = ps.endorse(admin, id, "Decrease limit", 5000000L);
        assertEquals(21000L - 2 * PREMIUM, down);
        assertTrue(down < 0);
        assertEquals(2L, ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ?", Long.valueOf(id)));
        List<Row> ends = ctx.db.query("SELECT seq, premium_change_cents, new_limit_cents FROM endorsement WHERE policy_id = ? ORDER BY seq",
                Long.valueOf(id));
        assertEquals(2, ends.size());
        assertEquals(1, ends.get(0).integer("seq"));
        assertEquals(2, ends.get(1).integer("seq"));
        assertEquals(down, ends.get(1).lng("premium_change_cents"));
    }

    @Test
    public void endorseRejections() {
        final long id = boundPolicy();
        try {
            ps.endorse(admin, id, "Too big", 60000000L);
            fail("over referral limit accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
            assertTrue(e.getMessage().indexOf("requires underwriting referral") >= 0);
        }
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.endorse(admin, id, "  ", 5000000L);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.endorse(admin, id, "Zero", 0L);
            }
        });
        final long quoted = ps.quote(admin, newProperty("NORTH", "MASONRY", false), LIMIT, 0L, "2026-03-01", 12);
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                ps.endorse(admin, quoted, "Not active", 5000000L);
            }
        });
        assertEquals(LIMIT, ps.getPolicy(admin, id).lng("coverage_limit_cents"));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM endorsement WHERE policy_id = ?", Long.valueOf(id)));
    }

    // ------------------------------------------------------------------ cancel / reinstate

    @Test
    public void cancelMidTermRefundsNetPaidMinusEarned() {
        long id = boundPolicy();
        addReceipt(id, PREMIUM);
        long termDays = Dates.daysBetween(Dates.parse("2026-03-01"), Dates.parse("2027-03-01"));
        long elapsed = Dates.daysBetween(Dates.parse("2026-03-01"), Dates.parse("2026-09-01"));
        long earned = PREMIUM * elapsed / termDays;
        assertEquals(365L, termDays);
        assertEquals(184L, elapsed);
        long refund = ps.cancel(admin, id, "2026-09-01");
        assertEquals(PREMIUM - earned, refund);
        assertEquals(20828L, refund);
        Row r = ps.getPolicy(admin, id);
        assertEquals("CANCELLED", r.str("status"));
        assertEquals("2026-09-01", r.date("cancelled_at").toString());
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(id)));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ? AND status = 'OPEN'", Long.valueOf(id)));
        Row ref = ctx.db.queryOne("SELECT txn_ref, amount_cents FROM payment_txn WHERE policy_id = ? AND txn_type = 'REFUND'",
                Long.valueOf(id));
        assertEquals("REF-" + id + "-1", ref.str("txn_ref"));
        assertEquals(refund, ref.lng("amount_cents"));
    }

    @Test
    public void cancelWithNothingPaidRefundsZero() {
        long id = boundPolicy();
        assertEquals(0L, ps.cancel(admin, id, "2026-09-01"));
        assertEquals("CANCELLED", status(id));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM payment_txn WHERE policy_id = ?", Long.valueOf(id)));
    }

    @Test
    public void cancelRejectsBadDatesAndStates() {
        final long id = boundPolicy();
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.cancel(admin, id, "2026-02-28");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                ps.cancel(admin, id, "2027-03-02");
            }
        });
        assertEquals("ACTIVE", status(id));
        ps.cancel(admin, id, "2026-03-01");
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                ps.cancel(admin, id, "2026-03-01");
            }
        });
    }

    @Test
    public void reinstateWithinThirtyDaysAndRejectedAfter() {
        String token = admin;
        long okId = boundPolicy();
        long lateId = boundPolicy();
        ps.cancel(token, okId, "2026-03-01");
        ps.cancel(token, lateId, "2026-03-01");
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(okId)));
        try {
            clock.set("2026-03-31");                       // exactly 30 days later: allowed
            token = login("admin1");
            ps.reinstate(token, okId);
            assertEquals("ACTIVE", status(okId));
            assertNull(ctx.db.queryOne("SELECT cancelled_at FROM policy WHERE id = ?", Long.valueOf(okId)).get("cancelled_at"));
            assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(okId)));
            clock.set("2026-04-01");                       // 31 days: rejected
            token = login("admin1");
            try {
                ps.reinstate(token, lateId);
                fail("late reinstatement accepted");
            } catch (PiException e) {
                assertEquals(PiException.Code.STATE, e.getCode());
            }
            assertEquals("CANCELLED", status(lateId));
            try {
                ps.reinstate(token, okId);
                fail("reinstated an active policy");
            } catch (PiException e) {
                assertEquals(PiException.Code.STATE, e.getCode());
            }
        } finally {
            clock.set("2026-03-01");
            admin = login("admin1");
        }
    }

    // ------------------------------------------------------------------ renew / expire

    @Test
    public void renewCreatesLinkedPolicyWhenInsideWindow() {
        long id = boundPolicy();
        try {
            ps.renew(admin, id);
            fail("renewed outside the window");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        assertEquals("ACTIVE", status(id));
        try {
            clock.set("2027-02-15");
            admin = login("admin1");
            ctx.db.update("UPDATE rating_factor SET base_rate_bp = 50 WHERE territory_code = 'NORTH' AND construction_code = 'MASONRY'");
            long newId = ps.renew(admin, id);
            assertEquals("RENEWED", status(id));
            Row n = ps.getPolicy(admin, newId);
            assertEquals("ACTIVE", n.str("status"));
            assertEquals(id, n.lng("renewed_from_id"));
            assertEquals("2027-03-01", n.date("effective_date").toString());
            assertEquals("2028-03-01", n.date("expiry_date").toString());
            assertEquals(50000L, n.lng("annual_premium_cents"));      // re-priced with the current rating table
            assertEquals(12, n.integer("term_months"));
            assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ?", Long.valueOf(newId)));
            assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(newId)));
            assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(id)));
            try {
                ps.renew(admin, id);
                fail("renewed twice");
            } catch (PiException e) {
                assertEquals(PiException.Code.STATE, e.getCode());
            }
        } finally {
            ctx.db.update("UPDATE rating_factor SET base_rate_bp = 42 WHERE territory_code = 'NORTH' AND construction_code = 'MASONRY'");
            clock.set("2026-03-01");
            admin = login("admin1");
        }
    }

    @Test
    public void renewPolicyAcceptsJobPrincipalWithoutToken() {
        long id = boundPolicy();
        try {
            clock.set("2027-02-15");
            admin = login("admin1");
            Principal job = ctx.auth.resolve(login("sup1"));
            long newId = ps.renewPolicy(job, id);
            assertEquals("RENEWED", status(id));
            assertEquals(id, ps.getPolicy(admin, newId).lng("renewed_from_id"));
            assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'RENEW' AND actor = 'sup1' "
                    + "AND outcome = 'SUCCESS'"));
        } finally {
            clock.set("2026-03-01");
            admin = login("admin1");
        }
    }

    @Test
    public void expireOverdueMarksPastExpiryPolicies() {
        long shortId = ps.quote(admin, newProperty("NORTH", "MASONRY", false), LIMIT, 0L, "2026-03-01", 1);
        ps.bind(admin, shortId);
        long longId = boundPolicy();
        Principal job = ctx.auth.resolve(login("sup1"));
        int n = ps.expireOverdue(job, Dates.parse("2026-05-01"));
        assertTrue(n >= 1);
        assertEquals("EXPIRED", status(shortId));
        assertEquals("ACTIVE", status(longId));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(shortId)));
        assertEquals(0, ps.expireOverdue(job, Dates.parse("2026-05-01")));
    }

    // ------------------------------------------------------------------ rollback

    @Test
    public void renewRollsBackAllWritesWhenRatingFails() {
        long prop = newProperty("COASTAL", "MIXED", false);
        long id = ps.quote(admin, prop, LIMIT, 0L, "2026-03-01", 12);
        ps.bind(admin, id);
        long policies = ctx.db.queryLong("SELECT COUNT(*) FROM policy");
        long invoices = ctx.db.queryLong("SELECT COUNT(*) FROM invoice");
        long cessions = ctx.db.queryLong("SELECT COUNT(*) FROM cession");
        long renewSuccess = ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'RENEW' AND outcome = 'SUCCESS'");
        try {
            clock.set("2027-02-15");
            admin = login("admin1");
            ctx.db.update("DELETE FROM rating_factor WHERE territory_code = 'COASTAL' AND construction_code = 'MIXED'");
            try {
                ps.renew(admin, id);
                fail("renewal succeeded without a rating factor");
            } catch (PiException e) {
                assertEquals(PiException.Code.VALIDATION, e.getCode());
            }
            assertEquals("ACTIVE", status(id));
            assertEquals(policies, ctx.db.queryLong("SELECT COUNT(*) FROM policy"));
            assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM policy WHERE renewed_from_id = ?", Long.valueOf(id)));
            assertEquals(invoices, ctx.db.queryLong("SELECT COUNT(*) FROM invoice"));
            assertEquals(cessions, ctx.db.queryLong("SELECT COUNT(*) FROM cession"));
            assertEquals(renewSuccess, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'RENEW' AND outcome = 'SUCCESS'"));
            assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'RENEW' AND outcome = 'FAILURE' "
                    + "AND entity_id = ?", String.valueOf(id)));
        } finally {
            ctx.db.update("INSERT INTO rating_factor (territory_code, construction_code, base_rate_bp) VALUES ('COASTAL', 'MIXED', 81)");
            clock.set("2026-03-01");
            admin = login("admin1");
        }
    }

    @Test
    public void endorseRollsBackWhenInvoiceCannotBeIssued() {
        long id = boundPolicy();
        // The billing helper rejects an invoice number clash: occupy the next invoice number first.
        String policyNo = ps.getPolicy(admin, id).str("policy_no");
        ctx.db.update("INSERT INTO invoice (invoice_no, policy_id, amount_cents, paid_cents, due_date, status, created_at) "
                + "VALUES (?, ?, 1, 0, ?, 'CANCELLED', ?)", "INV-" + policyNo + "-3", Long.valueOf(id), clock.today(), clock.now());
        // invoice count is now 2, so the endorsement invoice would be number 3 and clash with the unique invoice_no
        try {
            ps.endorse(admin, id, "Increase", 20000000L);
            fail("endorsement succeeded despite invoice clash");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
        }
        Row r = ps.getPolicy(admin, id);
        assertEquals(LIMIT, r.lng("coverage_limit_cents"));
        assertEquals(PREMIUM, r.lng("annual_premium_cents"));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM endorsement WHERE policy_id = ?", Long.valueOf(id)));
    }
}

package com.pi;

import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.services.Ctx;
import com.pi.services.ReinsuranceService;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class ReinsuranceServiceTest {

    private static Ctx ctx;
    private static ReinsuranceService re;

    @BeforeClass
    public static void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        re = new ReinsuranceService(ctx);
    }

    @AfterClass
    public static void tearDown() {
        ctx.db.close();
    }

    private static String login(String user) {
        return ctx.auth.login(user, TestSupport.TEST_PASSWORD).token;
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
    public void createTreatyValidation() {
        final String admin = login("admin1");
        long id = re.createTreaty(admin, "QS-2026", "Quota share 2026", 100000000L, 3000, "2026-01-01", "2027-01-01");
        assertTrue(id > 0);
        Row u = re.utilisation(admin, id);
        assertEquals(100000000L, u.lng("remaining_cents"));
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                re.createTreaty(admin, "qs bad", "Bad code", 1000L, 1000, "2026-01-01", "2027-01-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                re.createTreaty(admin, "TOOLONG-TREATY-CODE-XYZ", "Long code", 1000L, 1000, "2026-01-01", "2027-01-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                re.createTreaty(admin, "BP-ZERO", "Zero bp", 1000L, 0, "2026-01-01", "2027-01-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                re.createTreaty(admin, "BP-HIGH", "High bp", 1000L, 10001, "2026-01-01", "2027-01-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                re.createTreaty(admin, "NO-CAP", "No capacity", 0L, 1000, "2026-01-01", "2027-01-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                re.createTreaty(admin, "BAD-DATES", "Dates", 1000L, 1000, "2027-01-01", "2026-01-01");
            }
        });
        expect(PiException.Code.CONFLICT, new Runnable() {
            public void run() {
                re.createTreaty(admin, "QS-2026", "Duplicate", 1000L, 1000, "2026-01-01", "2027-01-01");
            }
        });
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM treaty WHERE treaty_code IN ('qs bad', 'BP-ZERO', 'BAD-DATES')"));
    }

    @Test
    public void utilisationAfterCession() {
        String admin = login("admin1");
        long treaty = re.createTreaty(admin, "XL-UTIL", "Excess of loss", 50000000L, 2500, "2026-01-01", "2027-01-01");
        long policy = policy();
        ctx.db.insert("INSERT INTO cession (treaty_id, policy_id, ceded_cents, created_at) VALUES (?, ?, ?, ?)",
                Long.valueOf(treaty), Long.valueOf(policy), Long.valueOf(12500000L), ctx.clock.now());
        ctx.db.update("UPDATE treaty SET ceded_cents = ? WHERE id = ?", Long.valueOf(12500000L), Long.valueOf(treaty));
        Row u = re.utilisation(admin, treaty);
        assertEquals(50000000L, u.lng("capacity_cents"));
        assertEquals(12500000L, u.lng("ceded_cents"));
        assertEquals(37500000L, u.lng("remaining_cents"));
        List<Row> cessions = re.cessionsForTreaty(admin, treaty);
        assertEquals(1, cessions.size());
        assertTrue(cessions.get(0).str("policy_no").startsWith("P-RE"));
        boolean found = false;
        for (Row t : re.listTreaties(admin)) {
            if ("XL-UTIL".equals(t.str("treaty_code"))) {
                found = true;
                assertEquals(2500L, t.lng("utilisation_bp"));
            }
        }
        assertTrue(found);
    }

    @Test
    public void deactivationBlockedWhileCeded() {
        final String admin = login("admin1");
        final long treaty = re.createTreaty(admin, "XL-DEACT", "Deactivation", 50000000L, 2500, "2026-01-01", "2027-01-01");
        re.setTreatyActive(admin, treaty, false);
        assertEquals("N", ctx.db.queryOne("SELECT active FROM treaty WHERE id = ?", Long.valueOf(treaty)).str("active"));
        re.setTreatyActive(admin, treaty, true);
        ctx.db.update("UPDATE treaty SET ceded_cents = 1000 WHERE id = ?", Long.valueOf(treaty));
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                re.setTreatyActive(admin, treaty, false);
            }
        });
        assertEquals("Y", ctx.db.queryOne("SELECT active FROM treaty WHERE id = ?", Long.valueOf(treaty)).str("active"));
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                re.utilisation(admin, 999999L);
            }
        });
    }

    @Test
    public void billingCannotWriteTreaties() {
        final String bill = login("bill1");
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                re.createTreaty(bill, "BILL-TRY", "Not allowed", 1000L, 1000, "2026-01-01", "2027-01-01");
            }
        });
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM treaty WHERE treaty_code = 'BILL-TRY'"));
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE actor = 'bill1' AND outcome = 'DENIED'") >= 1);
        // BILLING does hold REPORT_READ, so listing is allowed.
        assertTrue(re.listTreaties(bill) != null);
    }

    private static int seq;

    private static long policy() {
        seq++;
        String tag = "RE" + seq + "-" + System.nanoTime() % 100000;
        long cust = ctx.db.insert("INSERT INTO customer (customer_no, full_name, status, created_by) VALUES (?, 'Synthetic Cedant', 'ACTIVE', 'test')",
                "C-" + tag);
        long prop = ctx.db.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, construction_code, "
                + "year_built, replacement_cost_cents, flood_zone) VALUES (?, '3 Test Street', 'TE3 3ST', 'NORTH', 'MASONRY', 1990, 50000000, 'N')",
                Long.valueOf(cust));
        return ctx.db.insert("INSERT INTO policy (policy_no, customer_id, property_id, status, coverage_limit_cents, deductible_cents, "
                + "annual_premium_cents, effective_date, expiry_date, term_months, created_by) "
                + "VALUES (?, ?, ?, 'ACTIVE', 50000000, 0, 200000, ?, ?, 12, 'test')",
                "P-" + tag, Long.valueOf(cust), Long.valueOf(prop), Dates.parse("2026-01-01"), Dates.parse("2027-01-01"));
    }
}

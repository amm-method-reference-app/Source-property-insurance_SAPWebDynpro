package com.pi;

import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.reports.Csv;
import com.pi.reports.ReportService;
import com.pi.services.Ctx;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public class ReportServiceTest {

    private Ctx ctx;
    private ReportService reports;
    private String sup;
    private long customerId;
    private long propertyId;

    @Before
    public void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        reports = new ReportService(ctx);
        sup = ctx.auth.login("sup1", TestSupport.TEST_PASSWORD).token;
        customerId = ctx.db.insert("INSERT INTO customer (customer_no, full_name, status, created_by) "
                + "VALUES ('C-1', 'Bob, \"The Builder\"', 'ACTIVE', 'sup1')");
        propertyId = ctx.db.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, "
                + "construction_code, year_built, replacement_cost_cents, flood_zone) VALUES (?, '1 Test Road', 'AB1 2CD', "
                + "'NORTH', 'MASONRY', 1990, 30000000, 'N')", Long.valueOf(customerId));
    }

    private long policy(String no, String status, String effective, String expiry, long premium) {
        return ctx.db.insert("INSERT INTO policy (policy_no, customer_id, property_id, status, coverage_limit_cents, "
                + "deductible_cents, annual_premium_cents, effective_date, expiry_date, term_months, created_by) "
                + "VALUES (?, ?, ?, ?, 25000000, 50000, ?, ?, ?, 12, 'sup1')", no, Long.valueOf(customerId),
                Long.valueOf(propertyId), status, Long.valueOf(premium), Dates.parse(effective), Dates.parse(expiry));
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
    public void csvEscaping() {
        Assert.assertEquals("plain", Csv.escape("plain"));
        Assert.assertEquals("", Csv.escape(null));
        Assert.assertEquals("\"a,b\"", Csv.escape("a,b"));
        Assert.assertEquals("\"say \"\"hi\"\"\"", Csv.escape("say \"hi\""));
        Assert.assertEquals("\"line1\nline2\"", Csv.escape("line1\nline2"));
        Assert.assertEquals("'=SUM(A1)", Csv.escape("=SUM(A1)"));
        Assert.assertEquals("'+1", Csv.escape("+1"));
        Assert.assertEquals("'-1", Csv.escape("-1"));
        Assert.assertEquals("'@cmd", Csv.escape("@cmd"));
        Assert.assertEquals("'\tx", Csv.escape("\tx"));
        Assert.assertEquals("\"'=1,2\"", Csv.escape("=1,2"));
    }

    @Test
    public void csvHeaderOnlyWhenEmpty() {
        String csv = Csv.toCsv(Arrays.asList("a", "b"), new ArrayList<List<Object>>());
        Assert.assertEquals("a,b\r\n", csv);
        List<List<Object>> rows = new ArrayList<List<Object>>();
        rows.add(Arrays.<Object>asList("x,y", null, Long.valueOf(5)));
        Assert.assertEquals("a,b\r\n\"x,y\",,5\r\n", Csv.toCsv(Arrays.asList("a", "b"), rows));
    }

    @Test
    public void policyReportRespectsDateRangeAndStatus() {
        policy("POL-1", "ACTIVE", "2026-01-01", "2027-01-01", 100000);
        policy("POL-2", "ACTIVE", "2026-02-15", "2027-02-15", 200000);
        policy("POL-3", "CANCELLED", "2026-03-20", "2027-03-20", 300000);
        List<Row> all = reports.policyReport(sup, null, null, null);
        Assert.assertEquals(3, all.size());
        Assert.assertEquals("POL-1", all.get(0).str("policy_no"));
        Assert.assertEquals("Bob, \"The Builder\"", all.get(0).str("customer_name"));
        List<Row> ranged = reports.policyReport(sup, null, "2026-02-01", "2026-03-01");
        Assert.assertEquals(1, ranged.size());
        Assert.assertEquals("POL-2", ranged.get(0).str("policy_no"));
        Assert.assertEquals(2, reports.policyReport(sup, "ACTIVE", null, null).size());
        Assert.assertEquals(1, reports.policyReport(sup, "CANCELLED", "2026-03-01", null).size());
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                reports.policyReport(sup, null, "2026-03-01", "2026-02-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                reports.policyReport(sup, "BOGUS", null, null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                reports.policyReport(sup, null, "not-a-date", null);
            }
        });
    }

    @Test
    public void claimsReportAndCsvExport() {
        long pol = policy("POL-1", "ACTIVE", "2026-01-01", "2027-01-01", 100000);
        ctx.db.insert("INSERT INTO claim (claim_no, policy_id, loss_date, cause_code, description, status, reserve_cents, "
                + "paid_cents, recovery_cents, created_by) VALUES ('CLM-1', ?, ?, 'FIRE', 'kitchen fire', 'OPEN', 150000, 5000, 0, 'sup1')",
                Long.valueOf(pol), Dates.parse("2026-02-10"));
        ctx.db.insert("INSERT INTO claim (claim_no, policy_id, loss_date, cause_code, description, status, created_by) "
                + "VALUES ('CLM-2', ?, ?, 'WATER', 'leak', 'CLOSED', 'sup1')", Long.valueOf(pol), Dates.parse("2025-12-10"));
        Assert.assertEquals(2, reports.claimsReport(sup, null, null, null).size());
        List<Row> open = reports.claimsReport(sup, "OPEN", "2026-01-01", "2026-12-31");
        Assert.assertEquals(1, open.size());
        Assert.assertEquals(150000L, open.get(0).lng("reserve"));
        String csv = reports.exportCsv(sup, "CLAIMS", "OPEN", null, null);
        String[] lines = csv.split("\r\n");
        Assert.assertEquals(2, lines.length);
        Assert.assertEquals("claim_no,policy_no,loss_date,cause,status,reserve,paid,recovery", lines[0]);
        Assert.assertEquals("CLM-1,POL-1,2026-02-10,FIRE,OPEN,1500.00,50.00,0.00", lines[1]);
    }

    @Test
    public void exportCsvPoliciesEscapesAndEmptyIsHeaderOnly() {
        String empty = reports.exportCsv(sup, "POLICIES", null, null, null);
        Assert.assertEquals("policy_no,customer_name,status,coverage_limit,premium,effective_date,expiry_date\r\n", empty);
        policy("POL-1", "ACTIVE", "2026-01-01", "2027-01-01", 123456);
        String csv = reports.exportCsv(sup, "POLICIES", null, null, null);
        Assert.assertTrue(csv.contains("\"Bob, \"\"The Builder\"\"\""));
        Assert.assertTrue(csv.contains("250000.00,1234.56,2026-01-01,2027-01-01"));
    }

    @Test
    public void exportCsvRejectsUnknownReportName() {
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                reports.exportCsv(sup, "SECRETS", null, null, null);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                reports.exportCsv(sup, null, null, null, null);
            }
        });
    }

    @Test
    public void agentIsDenied() {
        final String agent = ctx.auth.login("agent1", TestSupport.TEST_PASSWORD).token;
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                reports.policyReport(agent, null, null, null);
            }
        });
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                reports.exportCsv(agent, "POLICIES", null, null, null);
            }
        });
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                reports.agingReport(agent);
            }
        });
        Assert.assertFalse(ctx.audit.search("agent1", "permission", "DENIED", 10).isEmpty());
    }

    @Test
    public void agingBucketsRelativeToClock() {
        long pol = policy("POL-1", "ACTIVE", "2026-01-01", "2027-01-01", 100000);
        invoice("I-1", pol, 1000, 0, "2026-03-05", "OPEN");   // not yet due
        invoice("I-2", pol, 2000, 500, "2026-03-01", "OPEN"); // due today: still current
        invoice("I-3", pol, 3000, 0, "2026-02-15", "OPEN");   // 14 days
        invoice("I-4", pol, 4000, 0, "2026-01-15", "OPEN");   // 45 days
        invoice("I-5", pol, 5000, 0, "2025-11-01", "OPEN");   // 120 days
        invoice("I-6", pol, 6000, 6000, "2025-11-01", "PAID"); // ignored
        List<Map<String, Object>> aging = reports.agingReport(sup);
        Assert.assertEquals(4, aging.size());
        Assert.assertEquals("CURRENT", aging.get(0).get("bucket"));
        Assert.assertEquals(2L, ((Long) aging.get(0).get("invoice_count")).longValue());
        Assert.assertEquals(2500L, ((Long) aging.get(0).get("outstanding_cents")).longValue());
        Assert.assertEquals("1-30", aging.get(1).get("bucket"));
        Assert.assertEquals(3000L, ((Long) aging.get(1).get("outstanding_cents")).longValue());
        Assert.assertEquals(4000L, ((Long) aging.get(2).get("outstanding_cents")).longValue());
        Assert.assertEquals("61+", aging.get(3).get("bucket"));
        Assert.assertEquals(5000L, ((Long) aging.get(3).get("outstanding_cents")).longValue());
        Assert.assertTrue(reports.exportCsv(sup, "AGING", null, null, null).contains("CURRENT,2,25.00"));
    }

    private void invoice(String no, long policyId, long amount, long paid, String due, String status) {
        ctx.db.insert("INSERT INTO invoice (invoice_no, policy_id, amount_cents, paid_cents, due_date, status) "
                + "VALUES (?, ?, ?, ?, ?, ?)", no, Long.valueOf(policyId), Long.valueOf(amount), Long.valueOf(paid),
                Dates.parse(due), status);
    }

    @Test
    public void commissionReportGroupsByAgent() {
        long p1 = policy("POL-1", "ACTIVE", "2026-01-01", "2027-01-01", 100000);
        long p2 = policy("POL-2", "ACTIVE", "2026-01-02", "2027-01-02", 200000);
        long p3 = policy("POL-3", "ACTIVE", "2026-01-03", "2027-01-03", 300000);
        commission(p1, "agent1", 1000, 10000);
        commission(p2, "agent1", 1000, 20000);
        commission(p3, "agent2", 500, 15000);
        List<Map<String, Object>> rows = reports.commissionReport(sup);
        Assert.assertEquals(2, rows.size());
        Assert.assertEquals("agent1", rows.get(0).get("agent_username"));
        Assert.assertEquals(2L, ((Long) rows.get(0).get("policy_count")).longValue());
        Assert.assertEquals(30000L, ((Long) rows.get(0).get("commission_cents")).longValue());
        Assert.assertEquals(1000, ((Integer) rows.get(0).get("rate_bp")).intValue());
        Assert.assertEquals("agent2", rows.get(1).get("agent_username"));
        Assert.assertEquals(15000L, ((Long) rows.get(1).get("commission_cents")).longValue());
        String csv = reports.exportCsv(sup, "COMMISSIONS", null, null, null);
        Assert.assertTrue(csv.contains("agent1,2,300.00,1000"));
    }

    private void commission(long policyId, String agent, int bp, long amount) {
        ctx.db.insert("INSERT INTO commission (policy_id, agent_username, rate_bp, amount_cents) VALUES (?, ?, ?, ?)",
                Long.valueOf(policyId), agent, Integer.valueOf(bp), Long.valueOf(amount));
    }
}

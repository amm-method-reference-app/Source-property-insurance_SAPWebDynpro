package com.pi;

import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.security.Principal;
import com.pi.services.BillingService;
import com.pi.services.Ctx;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class BillingServiceTest {

    private static Ctx ctx;
    private static BillingService billing;
    private static int seq;

    @BeforeClass
    public static void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        billing = new BillingService(ctx);
    }

    @AfterClass
    public static void tearDown() {
        ctx.db.close();
    }

    private static String login(String user) {
        return ctx.auth.login(user, TestSupport.TEST_PASSWORD).token;
    }

    private static long policy(String effective, String expiry, long premiumCents) {
        seq++;
        String tag = "BT" + seq + "-" + System.nanoTime() % 100000;
        long cust = ctx.db.insert("INSERT INTO customer (customer_no, full_name, status, created_by) VALUES (?, ?, 'ACTIVE', 'test')",
                "C-" + tag, "Synthetic Payer " + seq);
        long prop = ctx.db.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, construction_code, "
                + "year_built, replacement_cost_cents, flood_zone) VALUES (?, '2 Test Street', 'TE2 2ST', 'NORTH', 'MASONRY', 1990, 5000000, 'N')",
                Long.valueOf(cust));
        return ctx.db.insert("INSERT INTO policy (policy_no, customer_id, property_id, status, coverage_limit_cents, deductible_cents, "
                + "annual_premium_cents, effective_date, expiry_date, term_months, created_by) "
                + "VALUES (?, ?, ?, 'ACTIVE', 5000000, 0, ?, ?, ?, 12, 'test')",
                "P-" + tag, Long.valueOf(cust), Long.valueOf(prop), Long.valueOf(premiumCents),
                Dates.parse(effective), Dates.parse(expiry));
    }

    private static long invoice(long policyId, long amount, String due) {
        return ctx.db.insert("INSERT INTO invoice (invoice_no, policy_id, amount_cents, paid_cents, due_date, status) "
                + "VALUES (?, ?, ?, 0, ?, 'OPEN')", "INV-T-" + System.nanoTime(), Long.valueOf(policyId), Long.valueOf(amount),
                Dates.parse(due));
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
    public void receiptUpdatesInvoiceAndMarksPaid() {
        String bill = login("bill1");
        long pol = policy("2026-01-01", "2027-01-01", 100000L);
        long inv = invoice(pol, 100000L, "2026-04-01");
        long t1 = billing.receipt(bill, inv, 40000L, "2026-03-01");
        Row i = ctx.db.queryOne("SELECT paid_cents, status FROM invoice WHERE id = ?", Long.valueOf(inv));
        assertEquals(40000L, i.lng("paid_cents"));
        assertEquals("OPEN", i.str("status"));
        Row t = ctx.db.queryOne("SELECT txn_ref, txn_type, status, entered_by, invoice_id FROM payment_txn WHERE id = ?", Long.valueOf(t1));
        assertEquals("RCP-" + inv + "-1", t.str("txn_ref"));
        assertEquals("RECEIPT", t.str("txn_type"));
        assertEquals("POSTED", t.str("status"));
        assertEquals("bill1", t.str("entered_by"));
        billing.receipt(bill, inv, 60000L, "2026-03-01");
        i = ctx.db.queryOne("SELECT paid_cents, status FROM invoice WHERE id = ?", Long.valueOf(inv));
        assertEquals(100000L, i.lng("paid_cents"));
        assertEquals("PAID", i.str("status"));
        assertEquals(2, billing.transactions(bill, pol).size());
    }

    @Test
    public void overPaymentRejected() {
        final String bill = login("bill1");
        long pol = policy("2026-01-01", "2027-01-01", 50000L);
        final long inv = invoice(pol, 50000L, "2026-04-01");
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                billing.receipt(bill, inv, 50001L, "2026-03-01");
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                billing.receipt(bill, inv, 0L, "2026-03-01");
            }
        });
        assertEquals(0L, ctx.db.queryLong("SELECT paid_cents FROM invoice WHERE id = ?", Long.valueOf(inv)));
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM payment_txn WHERE invoice_id = ?", Long.valueOf(inv)));
    }

    @Test
    public void refundApprovalFlow() {
        final String bill = login("bill1");
        final String admin = login("admin1");
        long pol = policy("2026-01-01", "2027-01-01", 100000L);
        long inv = invoice(pol, 100000L, "2026-04-01");
        billing.receipt(bill, inv, 100000L, "2026-03-01");
        final long refundId = billing.refund(bill, pol, 30000L);
        Row r = ctx.db.queryOne("SELECT status, txn_ref, entered_by FROM payment_txn WHERE id = ?", Long.valueOf(refundId));
        assertEquals("PENDING_APPROVAL", r.str("status"));
        assertEquals("REF-" + pol + "-1", r.str("txn_ref"));
        // BILLING lacks REFUND_APPROVE.
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                billing.approveRefund(bill, refundId);
            }
        });
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE actor = 'bill1' AND outcome = 'DENIED' "
                + "AND detail LIKE '%REFUND_APPROVE%'") >= 1);
        billing.approveRefund(admin, refundId);
        r = ctx.db.queryOne("SELECT status, approved_by FROM payment_txn WHERE id = ?", Long.valueOf(refundId));
        assertEquals("POSTED", r.str("status"));
        assertEquals("admin1", r.str("approved_by"));
        // Already posted: cannot approve again.
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                billing.approveRefund(admin, refundId);
            }
        });
    }

    @Test
    public void enteringUserCannotApproveOwnRefund() {
        final String admin = login("admin1");
        String sup = login("sup1");
        String bill = login("bill1");
        long pol = policy("2026-01-01", "2027-01-01", 100000L);
        long inv = invoice(pol, 100000L, "2026-04-01");
        billing.receipt(bill, inv, 100000L, "2026-03-01");
        final long refundId = billing.refund(admin, pol, 10000L);
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                billing.approveRefund(admin, refundId);
            }
        });
        assertEquals("PENDING_APPROVAL", ctx.db.queryOne("SELECT status FROM payment_txn WHERE id = ?", Long.valueOf(refundId)).str("status"));
        billing.rejectRefund(sup, refundId);
        assertEquals("REJECTED", ctx.db.queryOne("SELECT status FROM payment_txn WHERE id = ?", Long.valueOf(refundId)).str("status"));
        // A rejected refund no longer counts against net paid.
        assertEquals(100000L, com.pi.services.Shared.netPaidCents(ctx.db, pol));
    }

    @Test
    public void refundLargerThanNetPaidRejected() {
        final String bill = login("bill1");
        final long pol = policy("2026-01-01", "2027-01-01", 100000L);
        long inv = invoice(pol, 100000L, "2026-04-01");
        billing.receipt(bill, inv, 20000L, "2026-03-01");
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                billing.refund(bill, pol, 20001L);
            }
        });
        billing.refund(bill, pol, 15000L);
        // 5000 left after the pending refund; another 5001 must fail.
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                billing.refund(bill, pol, 5001L);
            }
        });
    }

    @Test
    public void paymentPlanSplitsExactly() {
        String bill = login("bill1");
        final long pol = policy("2026-01-01", "2027-01-01", 100003L);
        long planId = billing.createPaymentPlan(bill, pol, 4);
        assertTrue(planId > 0);
        List<Row> invs = ctx.db.query("SELECT amount_cents, due_date FROM invoice WHERE policy_id = ? ORDER BY due_date", Long.valueOf(pol));
        assertEquals(4, invs.size());
        long sum = 0;
        for (Row r : invs) {
            sum += r.lng("amount_cents");
        }
        assertEquals(100003L, sum);
        assertEquals(25001L, invs.get(0).lng("amount_cents"));
        assertEquals(25001L, invs.get(1).lng("amount_cents"));
        assertEquals(25001L, invs.get(2).lng("amount_cents"));
        assertEquals(25000L, invs.get(3).lng("amount_cents"));
        assertEquals("2026-01-01", Dates.format(invs.get(0).date("due_date")));
        assertEquals("2026-04-01", Dates.format(invs.get(3).date("due_date")));
        final String billTok = bill;
        expect(PiException.Code.CONFLICT, new Runnable() {
            public void run() {
                billing.createPaymentPlan(billTok, pol, 3);
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                billing.createPaymentPlan(billTok, policy("2026-01-01", "2027-01-01", 90000L), 13);
            }
        });
    }

    @Test
    public void balanceIsConsistent() {
        String bill = login("bill1");
        long pol = policy("2026-01-01", "2027-01-01", 100000L);
        long inv1 = invoice(pol, 60000L, "2026-04-01");
        invoice(pol, 40000L, "2026-05-01");
        billing.receipt(bill, inv1, 60000L, "2026-03-01");
        billing.receipt(bill, ctx.db.queryLong("SELECT MAX(id) FROM invoice WHERE policy_id = ?", Long.valueOf(pol)), 10000L, "2026-03-01");
        billing.refund(bill, pol, 20000L);
        Row b = billing.balance(bill, pol);
        assertEquals(100000L, b.lng("invoiced"));
        assertEquals(70000L, b.lng("paid"));
        assertEquals(b.lng("invoiced") - b.lng("paid"), b.lng("outstanding"));
        assertEquals(30000L, b.lng("outstanding"));
        assertEquals(0L, b.lng("refunds"));
        assertEquals(50000L, b.lng("net_paid"));
        assertTrue(billing.openInvoices(bill).size() >= 1);
    }

    @Test
    public void paymentRemindersCountOverdue() {
        String bill = login("bill1");
        Principal job = ctx.auth.resolve(login("admin1"));
        long pol = policy("2025-06-01", "2026-06-01", 100000L);
        billing.createPaymentPlan(bill, pol, 4);
        invoice(pol, 1000L, "2026-12-01");
        Row overdue = ctx.db.queryOne("SELECT COUNT(*) AS n FROM invoice WHERE status = 'OPEN' AND due_date < ?", Dates.parse("2026-03-01"));
        int expected = (int) overdue.lng("n");
        assertTrue(expected >= 4);
        int n = billing.paymentReminders(job, Dates.parse("2026-03-01"));
        assertEquals(expected, n);
        long tasks = ctx.db.queryLong("SELECT COUNT(*) FROM task WHERE ref_type = 'INVOICE' AND status = 'OPEN'");
        assertEquals(expected, tasks);
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM notification WHERE username = 'bill1' AND message LIKE '%overdue%'"));
        // Second run: same overdue count but no duplicate tasks.
        assertEquals(expected, billing.paymentReminders(job, Dates.parse("2026-03-01")));
        assertEquals(expected, ctx.db.queryLong("SELECT COUNT(*) FROM task WHERE ref_type = 'INVOICE' AND status = 'OPEN'"));
    }

    @Test
    public void auditorCannotEnterReceipts() {
        final String aud = login("aud1");
        long pol = policy("2026-01-01", "2027-01-01", 10000L);
        final long inv = invoice(pol, 10000L, "2026-04-01");
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                billing.receipt(aud, inv, 100L, "2026-03-01");
            }
        });
        assertEquals(0, billing.transactions(aud, pol).size());
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE actor = 'aud1' AND outcome = 'DENIED'") >= 1);
    }

    @Test
    public void planCancelsUnpaidAnnualInvoice() {
        String bill = login("bill1");
        long pol = policy("2026-01-01", "2027-01-01", 90000L);
        long annual = invoice(pol, 90000L, "2026-01-01");
        billing.createPaymentPlan(bill, pol, 3);
        assertEquals("CANCELLED", ctx.db.queryOne("SELECT status FROM invoice WHERE id = ?", Long.valueOf(annual)).str("status"));
        List<Row> open = ctx.db.query("SELECT amount_cents FROM invoice WHERE policy_id = ? AND status = 'OPEN'", Long.valueOf(pol));
        assertEquals(3, open.size());
        long sum = 0;
        for (Row r : open) {
            sum += r.lng("amount_cents");
        }
        assertEquals(90000L, sum);
        Row b = billing.balance(bill, pol);
        assertEquals(90000L, b.lng("invoiced"));
        assertEquals(90000L, b.lng("outstanding"));
    }

    @Test
    public void planRejectedAfterPartPayment() {
        final String bill = login("bill1");
        final long pol = policy("2026-01-01", "2027-01-01", 90000L);
        long annual = invoice(pol, 90000L, "2026-01-01");
        billing.receipt(bill, annual, 10000L, "2026-01-05");
        expect(PiException.Code.STATE, new Runnable() {
            public void run() {
                billing.createPaymentPlan(bill, pol, 3);
            }
        });
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM payment_plan WHERE policy_id = ?", Long.valueOf(pol)));
        assertEquals("OPEN", ctx.db.queryOne("SELECT status FROM invoice WHERE id = ?", Long.valueOf(annual)).str("status"));
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ?", Long.valueOf(pol)));
    }
}

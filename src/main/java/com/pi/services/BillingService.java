package com.pi.services;

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.util.List;

/** Billing: receipts, refunds with approval, payment plans, balances and overdue reminders. */
public final class BillingService {

    private final Ctx ctx;

    public BillingService(Ctx ctx) {
        this.ctx = ctx;
    }

    public long receipt(String token, final long invoiceId, final long amountCents, final String receivedDate) {
        final Principal p = ctx.require(token, Perm.BILLING_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row inv = d.queryOne("SELECT id, invoice_no, policy_id, amount_cents, paid_cents, status FROM invoice WHERE id = ?",
                            Long.valueOf(invoiceId));
                    if (inv == null) {
                        throw PiException.notFound("Invoice not found");
                    }
                    if (!"OPEN".equals(inv.str("status"))) {
                        throw PiException.state("Receipts can only be applied to an OPEN invoice");
                    }
                    if (amountCents <= 0) {
                        throw PiException.validation("Receipt amount must be greater than zero");
                    }
                    java.sql.Date received = Shared.date(receivedDate);
                    long outstanding = inv.lng("amount_cents") - inv.lng("paid_cents");
                    if (amountCents > outstanding) {
                        throw PiException.validation("Receipt exceeds the outstanding invoice balance of " + Money.format(outstanding));
                    }
                    long n = d.queryLong("SELECT COUNT(*) FROM payment_txn WHERE invoice_id = ?", Long.valueOf(invoiceId)) + 1;
                    String ref = "RCP-" + invoiceId + "-" + n;
                    long id = d.insert("INSERT INTO payment_txn (txn_ref, policy_id, invoice_id, txn_type, amount_cents, status, "
                            + "entered_by, approved_by, received_date, created_at) VALUES (?, ?, ?, 'RECEIPT', ?, 'POSTED', ?, NULL, ?, ?)",
                            ref, Long.valueOf(inv.lng("policy_id")), Long.valueOf(invoiceId), Long.valueOf(amountCents),
                            p.getUsername(), received, ctx.clock.now());
                    long newPaid = inv.lng("paid_cents") + amountCents;
                    if (newPaid == inv.lng("amount_cents")) {
                        d.update("UPDATE invoice SET paid_cents = ?, status = 'PAID' WHERE id = ?",
                                Long.valueOf(newPaid), Long.valueOf(invoiceId));
                    } else {
                        d.update("UPDATE invoice SET paid_cents = ? WHERE id = ?", Long.valueOf(newPaid), Long.valueOf(invoiceId));
                    }
                    ctx.audit.record(p, "RECEIPT", "payment_txn", Long.valueOf(id), "SUCCESS",
                            ref + " " + Money.format(amountCents) + " on " + inv.str("invoice_no"));
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "RECEIPT", "invoice", Long.valueOf(invoiceId), e);
            throw e;
        }
    }

    public long refund(String token, final long policyId, final long amountCents) {
        final Principal p = ctx.require(token, Perm.BILLING_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row pol = d.queryOne("SELECT id FROM policy WHERE id = ?", Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (amountCents <= 0) {
                        throw PiException.validation("Refund amount must be greater than zero");
                    }
                    long net = Shared.netPaidCents(d, policyId);
                    if (amountCents > net) {
                        throw PiException.validation("Refund exceeds the net amount paid on the policy (" + Money.format(net) + ")");
                    }
                    long seq = d.queryLong("SELECT COUNT(*) FROM payment_txn WHERE policy_id = ? AND txn_type = 'REFUND'",
                            Long.valueOf(policyId)) + 1;
                    String ref = "REF-" + policyId + "-" + seq;
                    return Long.valueOf(Shared.insertRefund(ctx, p, ref, policyId, amountCents));
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "REFUND_REQUEST", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    public void approveRefund(String token, final long txnId) {
        final Principal p = ctx.require(token, Perm.REFUND_APPROVE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row t = loadRefund(d, txnId);
                    if (!"PENDING_APPROVAL".equals(t.str("status"))) {
                        throw PiException.state("Only a refund pending approval can be approved");
                    }
                    if (p.getUsername().equals(t.str("entered_by"))) {
                        throw PiException.validation("A refund cannot be approved by the user who entered it");
                    }
                    d.update("UPDATE payment_txn SET status = 'POSTED', approved_by = ? WHERE id = ?",
                            p.getUsername(), Long.valueOf(txnId));
                    ctx.audit.record(p, "REFUND_APPROVE", "payment_txn", Long.valueOf(txnId), "SUCCESS",
                            t.str("txn_ref") + " " + Money.format(t.lng("amount_cents")));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "REFUND_APPROVE", "payment_txn", Long.valueOf(txnId), e);
            throw e;
        }
    }

    public void rejectRefund(String token, final long txnId) {
        final Principal p = ctx.require(token, Perm.REFUND_APPROVE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row t = loadRefund(d, txnId);
                    if (!"PENDING_APPROVAL".equals(t.str("status"))) {
                        throw PiException.state("Only a refund pending approval can be rejected");
                    }
                    d.update("UPDATE payment_txn SET status = 'REJECTED', approved_by = ? WHERE id = ?",
                            p.getUsername(), Long.valueOf(txnId));
                    ctx.audit.record(p, "REFUND_REJECT", "payment_txn", Long.valueOf(txnId), "SUCCESS", t.str("txn_ref"));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "REFUND_REJECT", "payment_txn", Long.valueOf(txnId), e);
            throw e;
        }
    }

    public long createPaymentPlan(String token, final long policyId, final int installments) {
        final Principal p = ctx.require(token, Perm.BILLING_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row pol = d.queryOne("SELECT id, status, annual_premium_cents, effective_date FROM policy WHERE id = ?",
                            Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (installments < 1 || installments > 12) {
                        throw PiException.validation("Installments must be between 1 and 12");
                    }
                    if (!"ACTIVE".equals(pol.str("status"))) {
                        throw PiException.state("Payment plans can only be created for an ACTIVE policy");
                    }
                    long total = pol.lng("annual_premium_cents");
                    if (total < installments) {
                        throw PiException.validation("Premium is too small to split into " + installments + " installments");
                    }
                    if (d.queryLong("SELECT COUNT(*) FROM payment_plan WHERE policy_id = ?", Long.valueOf(policyId)) > 0) {
                        throw PiException.conflict("The policy already has a payment plan");
                    }
                    if (d.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ? AND status = 'OPEN' AND paid_cents > 0",
                            Long.valueOf(policyId)) > 0) {
                        throw PiException.state("A payment plan cannot be created after a part-payment");
                    }
                    // The plan replaces any unpaid annual invoice, otherwise the premium would be billed twice.
                    List<Row> unpaid = d.query("SELECT id, invoice_no FROM invoice WHERE policy_id = ? AND status = 'OPEN' "
                            + "AND paid_cents = 0 ORDER BY id", Long.valueOf(policyId));
                    for (Row u : unpaid) {
                        d.update("UPDATE invoice SET status = 'CANCELLED' WHERE id = ?", Long.valueOf(u.lng("id")));
                        ctx.audit.record(p, "INVOICE_CANCEL", "invoice", Long.valueOf(u.lng("id")), "SUCCESS",
                                u.str("invoice_no") + " replaced by payment plan");
                    }
                    java.sql.Date start = pol.date("effective_date");
                    long planId = d.insert("INSERT INTO payment_plan (policy_id, installments, total_cents, start_date, created_by, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?)", Long.valueOf(policyId), Integer.valueOf(installments),
                            Long.valueOf(total), start, p.getUsername(), ctx.clock.now());
                    long[] parts = Money.split(total, installments);
                    for (int i = 0; i < parts.length; i++) {
                        Shared.issueInvoice(ctx, p, policyId, parts[i], Dates.addMonths(start, i));
                    }
                    ctx.audit.record(p, "PAYMENT_PLAN", "payment_plan", Long.valueOf(planId), "SUCCESS",
                            installments + " installments totalling " + Money.format(total));
                    return Long.valueOf(planId);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "PAYMENT_PLAN", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    public Row balance(String token, long policyId) {
        ctx.require(token, Perm.BILLING_READ);
        Long id = Long.valueOf(policyId);
        if (ctx.db.queryLong("SELECT COUNT(*) FROM policy WHERE id = ?", id) == 0) {
            throw PiException.notFound("Policy not found");
        }
        Row r = ctx.db.queryOne("SELECT "
                + "(SELECT COALESCE(SUM(amount_cents), 0) FROM invoice WHERE policy_id = ? AND status IN ('OPEN', 'PAID')) AS invoiced, "
                + "(SELECT COALESCE(SUM(paid_cents), 0) FROM invoice WHERE policy_id = ? AND status IN ('OPEN', 'PAID')) AS paid, "
                + "(SELECT COALESCE(SUM(amount_cents), 0) FROM payment_txn WHERE policy_id = ? AND txn_type = 'REFUND' AND status = 'POSTED') AS refunds, "
                + "(SELECT COALESCE(SUM(amount_cents), 0) FROM invoice WHERE policy_id = ? AND status IN ('OPEN', 'PAID')) "
                + "- (SELECT COALESCE(SUM(paid_cents), 0) FROM invoice WHERE policy_id = ? AND status IN ('OPEN', 'PAID')) AS outstanding, "
                + "(SELECT COALESCE(SUM(amount_cents), 0) FROM payment_txn WHERE policy_id = ? AND txn_type = 'RECEIPT' AND status = 'POSTED') "
                + "- (SELECT COALESCE(SUM(amount_cents), 0) FROM payment_txn WHERE policy_id = ? AND txn_type = 'REFUND' "
                + "AND status IN ('POSTED', 'PENDING_APPROVAL')) AS net_paid "
                + "FROM policy WHERE id = ?", id, id, id, id, id, id, id, id);
        return r;
    }

    public List<Row> openInvoices(String token) {
        ctx.require(token, Perm.BILLING_READ);
        return ctx.db.query("SELECT i.id, i.invoice_no, i.policy_id, p.policy_no, i.amount_cents, i.paid_cents, i.due_date, i.status "
                + "FROM invoice i JOIN policy p ON p.id = i.policy_id WHERE i.status = 'OPEN' "
                + "ORDER BY i.due_date, i.id FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY");
    }

    public List<Row> transactions(String token, long policyId) {
        ctx.require(token, Perm.BILLING_READ);
        return ctx.db.query("SELECT id, txn_ref, policy_id, invoice_id, txn_type, amount_cents, status, entered_by, approved_by, "
                + "received_date, created_at FROM payment_txn WHERE policy_id = ? ORDER BY id FETCH FIRST "
                + ctx.config.searchLimit() + " ROWS ONLY", Long.valueOf(policyId));
    }

    /** Batch entry point (caller checked JOB_RUN). Returns the number of overdue OPEN invoices. */
    public int paymentReminders(final Principal p, final java.sql.Date asOf) {
        if (asOf == null) {
            throw PiException.validation("As-of date is required");
        }
        try {
            return ctx.db.inTransaction(new Database.Work<Integer>() {
                public Integer run(Database d) {
                    List<Row> overdue = d.query("SELECT id, invoice_no FROM invoice WHERE status = 'OPEN' AND due_date < ? ORDER BY id", asOf);
                    int newTasks = 0;
                    for (Row r : overdue) {
                        long t = Shared.createTaskOnce(ctx, p, "Overdue premium " + r.str("invoice_no"), "BILLING", null, asOf,
                                "INVOICE", Long.valueOf(r.lng("id")));
                        if (t > 0) {
                            newTasks++;
                        }
                    }
                    if (!overdue.isEmpty()) {
                        Shared.notifyRole(ctx, "BILLING", overdue.size() + " overdue premium invoice(s) as of " + Dates.format(asOf));
                    }
                    ctx.audit.record(p, "PAYMENT_REMINDERS", "invoice", "batch", "SUCCESS",
                            overdue.size() + " overdue, " + newTasks + " new tasks");
                    return Integer.valueOf(overdue.size());
                }
            }).intValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "PAYMENT_REMINDERS", "invoice", "batch", e);
            throw e;
        }
    }

    private static Row loadRefund(Database d, long txnId) {
        Row t = d.queryOne("SELECT id, txn_ref, amount_cents, status, entered_by FROM payment_txn WHERE id = ? AND txn_type = 'REFUND'",
                Long.valueOf(txnId));
        if (t == null) {
            throw PiException.notFound("Refund not found");
        }
        return t;
    }
}

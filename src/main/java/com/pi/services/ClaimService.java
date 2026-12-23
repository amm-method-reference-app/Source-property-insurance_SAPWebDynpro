package com.pi.services;

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.util.ArrayList;
import java.util.List;

/**
 * Claims: first notice of loss, assignment, reserves, payments with segregation of duties and an approval
 * threshold, fraud review, recoveries, settlement and closure. Every public call is permission-checked.
 */
public final class ClaimService {

    private static final String[] CAUSES = {"FIRE", "WATER", "THEFT", "STORM", "FLOOD", "OTHER"};
    private static final String[] STATUSES = {"OPEN", "FRAUD_REVIEW", "SETTLED", "CLOSED"};

    private final Ctx ctx;

    public ClaimService(Ctx ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------ mutations

    public long fileClaim(String token, final long policyId, final String lossDate, final String causeCode,
                          final String description) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row pol = d.queryOne("SELECT id, policy_no, status, effective_date, expiry_date FROM policy WHERE id = ?",
                            Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (!"ACTIVE".equals(pol.str("status"))) {
                        throw PiException.state("Claims can only be filed against an ACTIVE policy");
                    }
                    java.sql.Date loss = Shared.date(lossDate);
                    if (Dates.isBefore(loss, pol.date("effective_date")) || Dates.isAfter(loss, pol.date("expiry_date"))) {
                        throw PiException.validation("Loss date must fall within the policy period");
                    }
                    String cause = Shared.required(causeCode, "Cause", 20).toUpperCase();
                    if (!contains(CAUSES, cause)) {
                        throw PiException.validation("Cause must be one of FIRE, WATER, THEFT, STORM, FLOOD, OTHER");
                    }
                    String desc = Shared.required(description, "Description", 200);
                    String tmp = "T" + Long.toString(System.nanoTime(), 36);
                    long id = d.insert("INSERT INTO claim (claim_no, policy_id, loss_date, cause_code, description, status, "
                            + "reserve_cents, paid_cents, recovery_cents, created_by, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, 'OPEN', 0, 0, 0, ?, ?)",
                            tmp, Long.valueOf(policyId), loss, cause, desc, p.getUsername(), ctx.clock.now());
                    String claimNo = "CLM-" + String.format("%06d", Long.valueOf(id));
                    d.update("UPDATE claim SET claim_no = ? WHERE id = ?", claimNo, Long.valueOf(id));
                    activity(d, id, "FILED", "Claim filed: " + cause + " on " + Dates.format(loss), p);
                    ctx.audit.record(p, "CLAIM_FILE", "claim", Long.valueOf(id), "SUCCESS",
                            claimNo + " policy " + pol.str("policy_no") + " " + cause);
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_FILE", "claim", "new", e);
            throw e;
        }
    }

    public void assign(String token, final long claimId, final String username) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if ("CLOSED".equals(c.str("status"))) {
                        throw PiException.state("A closed claim cannot be reassigned");
                    }
                    String target = Shared.required(username, "Assignee", 40);
                    Row u = d.queryOne("SELECT username, role_code FROM app_user WHERE username = ? AND active = 'Y'", target);
                    if (u == null || !("ADJUSTER".equals(u.str("role_code")) || "SUPERVISOR".equals(u.str("role_code")))) {
                        throw PiException.validation("Assignee must be an active adjuster or supervisor");
                    }
                    d.update("UPDATE claim SET assigned_to = ? WHERE id = ?", target, Long.valueOf(claimId));
                    activity(d, claimId, "ASSIGNED", "Assigned to " + target, p);
                    ctx.audit.record(p, "CLAIM_ASSIGN", "claim", Long.valueOf(claimId), "SUCCESS", "assigned to " + target);
                    Shared.notifyUser(ctx, target, "Claim " + c.str("claim_no") + " has been assigned to you");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_ASSIGN", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void addActivity(String token, final long claimId, final String note) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if ("CLOSED".equals(c.str("status"))) {
                        throw PiException.state("Notes cannot be added to a closed claim");
                    }
                    String n = Shared.required(note, "Note", 300);
                    activity(d, claimId, "NOTE", n, p);
                    ctx.audit.record(p, "CLAIM_NOTE", "claim", Long.valueOf(claimId), "SUCCESS", "note added");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_NOTE", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void setReserve(String token, final long claimId, final long reserveCents) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if (!"OPEN".equals(c.str("status"))) {
                        throw PiException.state("The reserve can only be changed on an OPEN claim");
                    }
                    if (reserveCents < 0) {
                        throw PiException.validation("Reserve must not be negative");
                    }
                    if (reserveCents < c.lng("paid_cents")) {
                        throw PiException.validation("Reserve must not be less than the amount already paid");
                    }
                    if (reserveCents > c.lng("coverage_limit_cents")) {
                        throw PiException.validation("Reserve must not exceed the policy coverage limit");
                    }
                    d.update("UPDATE claim SET reserve_cents = ? WHERE id = ?", Long.valueOf(reserveCents), Long.valueOf(claimId));
                    activity(d, claimId, "RESERVE", "Reserve set from " + Money.format(c.lng("reserve_cents"))
                            + " to " + Money.format(reserveCents), p);
                    ctx.audit.record(p, "CLAIM_RESERVE", "claim", Long.valueOf(claimId), "SUCCESS",
                            Money.format(c.lng("reserve_cents")) + " -> " + Money.format(reserveCents));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_RESERVE", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public long requestPayment(String token, final long claimId, final String payee, final long amountCents) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if (!"OPEN".equals(c.str("status"))) {
                        throw PiException.state("Payments can only be requested on an OPEN claim");
                    }
                    String who = Shared.required(payee, "Payee", 120);
                    if (amountCents <= 0) {
                        throw PiException.validation("Payment amount must be greater than zero");
                    }
                    long outstanding = c.lng("reserve_cents") - c.lng("paid_cents");
                    if (amountCents > outstanding) {
                        throw PiException.validation("Payment amount exceeds the outstanding reserve");
                    }
                    long id = d.insert("INSERT INTO claim_payment (claim_id, payee, amount_cents, status, requested_by, created_at) "
                            + "VALUES (?, ?, ?, 'REQUESTED', ?, ?)",
                            Long.valueOf(claimId), who, Long.valueOf(amountCents), p.getUsername(), ctx.clock.now());
                    activity(d, claimId, "PAYMENT_REQUEST", "Payment of " + Money.format(amountCents) + " requested for " + who, p);
                    ctx.audit.record(p, "CLAIM_PAYMENT_REQUEST", "claim_payment", Long.valueOf(id), "SUCCESS",
                            c.str("claim_no") + " " + Money.format(amountCents));
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_PAYMENT_REQUEST", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void approvePayment(String token, final long paymentId) {
        final Principal p = ctx.require(token, Perm.CLAIM_PAY_APPROVE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row pay = loadPayment(d, paymentId);
                    if (p.getUsername().equals(pay.str("requested_by"))) {
                        throw PiException.validation("A payment cannot be approved by the user who requested it");
                    }
                    if (!"REQUESTED".equals(pay.str("status"))) {
                        throw PiException.state("Only REQUESTED payments can be approved");
                    }
                    long claimId = pay.lng("claim_id");
                    Row c = loadClaim(d, claimId);
                    if ("FRAUD_REVIEW".equals(c.str("status"))) {
                        throw PiException.state("The claim is under fraud review; payments cannot be approved");
                    }
                    if (!"OPEN".equals(c.str("status"))) {
                        throw PiException.state("Payments can only be approved on an OPEN claim");
                    }
                    long amount = pay.lng("amount_cents");
                    long threshold = ctx.config.getLong("claim.payment.approval_threshold_cents");
                    if (amount > threshold && !"ADMIN".equals(p.getRole())) {
                        throw PiException.denied("Payments above " + Money.format(threshold) + " require an administrator");
                    }
                    java.sql.Timestamp now = ctx.clock.now();
                    d.update("UPDATE claim_payment SET status = 'APPROVED', approved_by = ?, decided_at = ? WHERE id = ?",
                            p.getUsername(), now, Long.valueOf(paymentId));
                    d.update("UPDATE claim_payment SET status = 'PAID', paid_at = ? WHERE id = ?", now, Long.valueOf(paymentId));
                    d.update("UPDATE claim SET paid_cents = paid_cents + ? WHERE id = ?", Long.valueOf(amount), Long.valueOf(claimId));
                    long newPaid = d.queryLong("SELECT paid_cents FROM claim WHERE id = ?", Long.valueOf(claimId));
                    if (newPaid > c.lng("coverage_limit_cents")) {
                        throw PiException.validation("Total paid would exceed the policy coverage limit");
                    }
                    activity(d, claimId, "PAYMENT", "Paid " + Money.format(amount) + " to " + pay.str("payee"), p);
                    ctx.audit.record(p, "CLAIM_PAYMENT_APPROVE", "claim_payment", Long.valueOf(paymentId), "SUCCESS",
                            c.str("claim_no") + " " + Money.format(amount) + " paid");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            auditError(p, "CLAIM_PAYMENT_APPROVE", "claim_payment", Long.valueOf(paymentId), e);
            throw e;
        }
    }

    public void rejectPayment(String token, final long paymentId, final String reason) {
        final Principal p = ctx.require(token, Perm.CLAIM_PAY_APPROVE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row pay = loadPayment(d, paymentId);
                    if (!"REQUESTED".equals(pay.str("status"))) {
                        throw PiException.state("Only REQUESTED payments can be rejected");
                    }
                    String r = Shared.required(reason, "Reason", 200);
                    d.update("UPDATE claim_payment SET status = 'REJECTED', approved_by = ?, decided_at = ? WHERE id = ?",
                            p.getUsername(), ctx.clock.now(), Long.valueOf(paymentId));
                    activity(d, pay.lng("claim_id"), "PAYMENT_REJECTED",
                            "Payment of " + Money.format(pay.lng("amount_cents")) + " rejected: " + r, p);
                    ctx.audit.record(p, "CLAIM_PAYMENT_REJECT", "claim_payment", Long.valueOf(paymentId), "SUCCESS", r);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_PAYMENT_REJECT", "claim_payment", Long.valueOf(paymentId), e);
            throw e;
        }
    }

    public void flagFraud(String token, final long claimId, final String note) {
        final Principal p = ctx.require(token, Perm.CLAIM_FRAUD);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if (!"OPEN".equals(c.str("status"))) {
                        throw PiException.state("Only an OPEN claim can be placed in fraud review");
                    }
                    String n = Shared.required(note, "Fraud note", 200);
                    toFraudReview(d, p, c, n);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_FRAUD_FLAG", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void clearFraud(String token, final long claimId, final String note) {
        final Principal p = ctx.require(token, Perm.CLAIM_FRAUD);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if (!"FRAUD_REVIEW".equals(c.str("status"))) {
                        throw PiException.state("The claim is not under fraud review");
                    }
                    String n = Shared.required(note, "Note", 200);
                    d.update("UPDATE claim SET status = 'OPEN' WHERE id = ?", Long.valueOf(claimId));
                    activity(d, claimId, "FRAUD_CLEARED", n, p);
                    ctx.audit.record(p, "CLAIM_FRAUD_CLEAR", "claim", Long.valueOf(claimId), "SUCCESS", "FRAUD_REVIEW -> OPEN");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_FRAUD_CLEAR", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void recordRecovery(String token, final long claimId, final String source, final long amountCents) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if ("FRAUD_REVIEW".equals(c.str("status"))) {
                        throw PiException.state("Recoveries cannot be recorded while the claim is under fraud review");
                    }
                    String src = Shared.required(source, "Source", 80);
                    if (amountCents <= 0) {
                        throw PiException.validation("Recovery amount must be greater than zero");
                    }
                    long total = Money.add(c.lng("recovery_cents"), amountCents);
                    if (total > c.lng("paid_cents")) {
                        throw PiException.validation("Total recoveries must not exceed the amount paid on the claim");
                    }
                    d.insert("INSERT INTO claim_recovery (claim_id, source, amount_cents, recorded_by, created_at) VALUES (?, ?, ?, ?, ?)",
                            Long.valueOf(claimId), src, Long.valueOf(amountCents), p.getUsername(), ctx.clock.now());
                    d.update("UPDATE claim SET recovery_cents = ? WHERE id = ?", Long.valueOf(total), Long.valueOf(claimId));
                    activity(d, claimId, "RECOVERY", "Recovered " + Money.format(amountCents) + " from " + src, p);
                    ctx.audit.record(p, "CLAIM_RECOVERY", "claim", Long.valueOf(claimId), "SUCCESS", Money.format(amountCents));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_RECOVERY", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void settle(String token, final long claimId) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if (!"OPEN".equals(c.str("status"))) {
                        throw PiException.state("Only an OPEN claim can be settled");
                    }
                    long pending = d.queryLong("SELECT COUNT(*) FROM claim_payment WHERE claim_id = ? AND status = 'REQUESTED'",
                            Long.valueOf(claimId));
                    if (pending > 0) {
                        throw PiException.validation("The claim still has payments awaiting approval");
                    }
                    d.update("UPDATE claim SET status = 'SETTLED', reserve_cents = 0 WHERE id = ?", Long.valueOf(claimId));
                    activity(d, claimId, "SETTLED", "Claim settled; reserve of " + Money.format(c.lng("reserve_cents"))
                            + " released", p);
                    ctx.audit.record(p, "CLAIM_SETTLE", "claim", Long.valueOf(claimId), "SUCCESS",
                            "paid " + Money.format(c.lng("paid_cents")));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_SETTLE", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    public void close(String token, final long claimId) {
        final Principal p = ctx.require(token, Perm.CLAIM_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row c = loadClaim(d, claimId);
                    if (!"SETTLED".equals(c.str("status"))) {
                        throw PiException.state("Only a SETTLED claim can be closed");
                    }
                    d.update("UPDATE claim SET status = 'CLOSED', closed_at = ? WHERE id = ?", ctx.clock.now(), Long.valueOf(claimId));
                    activity(d, claimId, "CLOSED", "Claim closed", p);
                    ctx.audit.record(p, "CLAIM_CLOSE", "claim", Long.valueOf(claimId), "SUCCESS", "SETTLED -> CLOSED");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CLAIM_CLOSE", "claim", Long.valueOf(claimId), e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ queries

    public Row getClaim(String token, long claimId) {
        ctx.require(token, Perm.CLAIM_READ);
        Row r = ctx.db.queryOne("SELECT c.*, p.policy_no, p.coverage_limit_cents FROM claim c JOIN policy p ON p.id = c.policy_id "
                + "WHERE c.id = ?", Long.valueOf(claimId));
        if (r == null) {
            throw PiException.notFound("Claim not found");
        }
        return r;
    }

    public List<Row> searchClaims(String token, String status, String text) {
        ctx.require(token, Perm.CLAIM_READ);
        StringBuilder sql = new StringBuilder("SELECT c.id, c.claim_no, c.policy_id, p.policy_no, c.loss_date, c.cause_code, "
                + "c.description, c.status, c.reserve_cents, c.paid_cents, c.recovery_cents, c.assigned_to, c.created_at "
                + "FROM claim c JOIN policy p ON p.id = c.policy_id WHERE 1 = 1");
        List<Object> params = new ArrayList<Object>();
        String st = Shared.optional(status, "Status", 16);
        if (st != null) {
            st = st.toUpperCase();
            if (!contains(STATUSES, st)) {
                throw PiException.validation("Status must be one of OPEN, FRAUD_REVIEW, SETTLED, CLOSED");
            }
            sql.append(" AND c.status = ?");
            params.add(st);
        }
        String t = Shared.optional(text, "Search text", 100);
        if (t != null) {
            String like = "%" + t.toLowerCase() + "%";
            sql.append(" AND (LOWER(c.claim_no) LIKE ? OR LOWER(c.cause_code) LIKE ? OR LOWER(c.description) LIKE ?)");
            params.add(like);
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY c.id DESC").append(limit());
        return ctx.db.query(sql.toString(), params.toArray());
    }

    public List<Row> claimsForPolicy(String token, long policyId) {
        ctx.require(token, Perm.CLAIM_READ);
        return ctx.db.query("SELECT id, claim_no, loss_date, cause_code, description, status, reserve_cents, paid_cents, "
                + "recovery_cents, assigned_to, created_at FROM claim WHERE policy_id = ? ORDER BY id DESC" + limit(),
                Long.valueOf(policyId));
    }

    public List<Row> activities(String token, long claimId) {
        ctx.require(token, Perm.CLAIM_READ);
        return ctx.db.query("SELECT id, claim_id, activity_type, note, actor, created_at FROM claim_activity "
                + "WHERE claim_id = ? ORDER BY id" + limit(), Long.valueOf(claimId));
    }

    public List<Row> payments(String token, long claimId) {
        ctx.require(token, Perm.CLAIM_READ);
        return ctx.db.query("SELECT id, claim_id, payee, amount_cents, status, requested_by, approved_by, created_at, "
                + "decided_at, paid_at FROM claim_payment WHERE claim_id = ? ORDER BY id" + limit(), Long.valueOf(claimId));
    }

    public List<Row> pendingPayments(String token) {
        ctx.require(token, Perm.CLAIM_PAY_APPROVE);
        return ctx.db.query("SELECT cp.id, cp.claim_id, c.claim_no, cp.payee, cp.amount_cents, cp.requested_by, cp.created_at, "
                + "c.status AS claim_status FROM claim_payment cp JOIN claim c ON c.id = cp.claim_id "
                + "WHERE cp.status = 'REQUESTED' ORDER BY cp.id" + limit());
    }

    // ------------------------------------------------------------------ batch (caller checked JOB_RUN)

    public int screenForFraud(final Principal p, final java.sql.Date asOf) {
        if (asOf == null) {
            throw PiException.validation("As-of date is required");
        }
        final int maxClaims = ctx.config.getInt("fraud.frequency_claims_per_year");
        final int earlyDays = ctx.config.getInt("fraud.early_loss_days");
        final java.sql.Timestamp from = new java.sql.Timestamp(Dates.addDays(asOf, -365).getTime());
        final java.sql.Timestamp to = new java.sql.Timestamp(Dates.addDays(asOf, 1).getTime());
        List<Row> open = ctx.db.query("SELECT c.id FROM claim c WHERE c.status = 'OPEN' ORDER BY c.id");
        int flagged = 0;
        for (Row o : open) {
            final long claimId = o.lng("id");
            try {
                Boolean done = ctx.db.inTransaction(new Database.Work<Boolean>() {
                    public Boolean run(Database d) {
                        Row c = loadClaim(d, claimId);
                        if (!"OPEN".equals(c.str("status"))) {
                            return Boolean.FALSE;
                        }
                        long count = d.queryLong("SELECT COUNT(*) FROM claim WHERE policy_id = ? AND created_at >= ? AND created_at < ?",
                                Long.valueOf(c.lng("policy_id")), from, to);
                        int days = Dates.daysBetween(c.date("effective_date"), c.date("loss_date"));
                        String reason = null;
                        if (maxClaims > 0 && count >= maxClaims) {
                            reason = "AUTO: " + count + " claims on the policy in 365 days";
                        } else if (days >= 0 && days <= earlyDays) {
                            reason = "AUTO: loss " + days + " days after policy inception";
                        }
                        if (reason == null) {
                            return Boolean.FALSE;
                        }
                        toFraudReview(d, p, c, reason);
                        return Boolean.TRUE;
                    }
                });
                if (done.booleanValue()) {
                    flagged++;
                }
            } catch (RuntimeException e) {
                ctx.auditFailure(p, "CLAIM_FRAUD_FLAG", "claim", Long.valueOf(claimId), e);
                throw e;
            }
        }
        return flagged;
    }

    public int reviewReserves(final Principal p, final java.sql.Date asOf) {
        if (asOf == null) {
            throw PiException.validation("As-of date is required");
        }
        List<Row> rows = ctx.db.query("SELECT id, claim_no FROM claim WHERE status = 'OPEN' AND reserve_cents > 0 "
                + "AND paid_cents * 5 >= reserve_cents * 4 ORDER BY id");
        int created = 0;
        for (Row r : rows) {
            final long claimId = r.lng("id");
            final String claimNo = r.str("claim_no");
            try {
                Long id = ctx.db.inTransaction(new Database.Work<Long>() {
                    public Long run(Database d) {
                        long taskId = Shared.createTaskOnce(ctx, p, "Review reserve for " + claimNo, "ADJUSTER", null,
                                Dates.addDays(asOf, 7), "CLAIM", Long.valueOf(claimId));
                        if (taskId > 0) {
                            ctx.audit.record(p, "RESERVE_REVIEW_TASK", "claim", Long.valueOf(claimId), "SUCCESS",
                                    "task " + taskId);
                        }
                        return Long.valueOf(taskId);
                    }
                });
                if (id.longValue() > 0) {
                    created++;
                }
            } catch (RuntimeException e) {
                ctx.auditFailure(p, "RESERVE_REVIEW_TASK", "claim", Long.valueOf(claimId), e);
                throw e;
            }
        }
        return created;
    }

    // ------------------------------------------------------------------ helpers

    private void toFraudReview(Database d, Principal p, Row c, String note) {
        long claimId = c.lng("id");
        String n = Shared.clip(note, 200);
        d.update("UPDATE claim SET status = 'FRAUD_REVIEW', fraud_note = ? WHERE id = ?", n, Long.valueOf(claimId));
        activity(d, claimId, "FRAUD_FLAG", n, p);
        ctx.audit.record(p, "CLAIM_FRAUD_FLAG", "claim", Long.valueOf(claimId), "SUCCESS", "OPEN -> FRAUD_REVIEW");
    }

    private Row loadClaim(Database d, long claimId) {
        Row c = d.queryOne("SELECT c.id, c.claim_no, c.policy_id, c.loss_date, c.status, c.reserve_cents, c.paid_cents, "
                + "c.recovery_cents, p.coverage_limit_cents, p.effective_date FROM claim c JOIN policy p ON p.id = c.policy_id "
                + "WHERE c.id = ?", Long.valueOf(claimId));
        if (c == null) {
            throw PiException.notFound("Claim not found");
        }
        return c;
    }

    private static Row loadPayment(Database d, long paymentId) {
        Row r = d.queryOne("SELECT id, claim_id, payee, amount_cents, status, requested_by FROM claim_payment WHERE id = ?",
                Long.valueOf(paymentId));
        if (r == null) {
            throw PiException.notFound("Payment not found");
        }
        return r;
    }

    private void activity(Database d, long claimId, String type, String note, Principal p) {
        d.insert("INSERT INTO claim_activity (claim_id, activity_type, note, actor, created_at) VALUES (?, ?, ?, ?, ?)",
                Long.valueOf(claimId), type, Shared.clip(note, 300), p.getUsername(), ctx.clock.now());
    }

    /** Denials raised by business rules (approval threshold) are audited as DENIED, everything else as FAILURE. */
    private void auditError(Principal p, String action, String entity, Object id, RuntimeException e) {
        if (e instanceof PiException && ((PiException) e).getCode() == PiException.Code.DENIED) {
            ctx.audit.recordOutside(p, action, entity, id, "DENIED", Ctx.safeMessage(e));
        } else {
            ctx.auditFailure(p, action, entity, id, e);
        }
    }

    private String limit() {
        return " FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY";
    }

    private static boolean contains(String[] values, String v) {
        for (String s : values) {
            if (s.equals(v)) {
                return true;
            }
        }
        return false;
    }
}

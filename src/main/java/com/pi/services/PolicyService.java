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

/** Policy lifecycle: quote, bind, endorse, cancel, reinstate, renew, expire. */
public final class PolicyService {

    public static final int REINSTATE_WINDOW_DAYS = 30;

    private static final String[] STATUSES = {"QUOTED", "REFERRED", "DECLINED", "ACTIVE", "CANCELLED", "EXPIRED", "RENEWED"};

    private static final String POLICY_SELECT = "SELECT po.id, po.policy_no, po.customer_id, po.property_id, po.status, "
            + "po.coverage_limit_cents, po.deductible_cents, po.annual_premium_cents, po.effective_date, po.expiry_date, "
            + "po.term_months, po.renewed_from_id, po.referral_reason, po.cancelled_at, po.created_by, po.created_at, "
            + "c.full_name AS customer_name, c.customer_no AS customer_no, pr.address_line AS address_line, "
            + "pr.territory_code AS territory_code, pr.construction_code AS construction_code, pr.flood_zone AS flood_zone "
            + "FROM policy po JOIN customer c ON c.id = po.customer_id JOIN property pr ON pr.id = po.property_id ";

    private final Ctx ctx;

    public PolicyService(Ctx ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------ quote

    public long quote(String token, final long propertyId, final long coverageLimitCents, final long deductibleCents,
                      String effectiveDate, final int termMonths) {
        final Principal p = ctx.require(token, Perm.POLICY_WRITE);
        try {
            if (coverageLimitCents <= 0 || coverageLimitCents > Money.MAX_CENTS) {
                throw PiException.validation("Coverage limit must be greater than zero and within the allowed maximum");
            }
            if (deductibleCents < 0 || deductibleCents >= coverageLimitCents) {
                throw PiException.validation("Deductible must be zero or more and less than the coverage limit");
            }
            if (termMonths < 1 || termMonths > 12) {
                throw PiException.validation("Term must be between 1 and 12 months");
            }
            final java.sql.Date effective = Shared.date(effectiveDate);
            if (Dates.isBefore(effective, ctx.clock.today())) {
                throw PiException.validation("Effective date must not be in the past");
            }
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row prop = d.queryOne("SELECT id, customer_id, territory_code, construction_code, flood_zone "
                            + "FROM property WHERE id = ?", Long.valueOf(propertyId));
                    if (prop == null) {
                        throw PiException.notFound("Property not found");
                    }
                    long blocking = d.queryLong("SELECT COUNT(*) FROM moratorium WHERE territory_code = ? "
                            + "AND start_date <= ? AND end_date >= ?", prop.str("territory_code"), effective, effective);
                    if (blocking > 0) {
                        throw PiException.validation("A moratorium is in force for territory " + prop.str("territory_code")
                                + " on the effective date; new business cannot be quoted");
                    }
                    Rating.Quote q = Rating.price(d, ctx.config, coverageLimitCents, prop.str("territory_code"),
                            prop.str("construction_code"), prop.flag("flood_zone"));
                    long referralLimit = ctx.config.getLong("policy.referral_limit_cents");
                    boolean referred = coverageLimitCents > referralLimit;
                    String reason = referred ? "Coverage limit " + Money.format(coverageLimitCents)
                            + " exceeds the referral limit " + Money.format(referralLimit) : null;
                    long id = insertPolicy(d, prop.lng("customer_id"), propertyId, referred ? "REFERRED" : "QUOTED",
                            coverageLimitCents, deductibleCents, q.premiumCents, effective,
                            Dates.addMonths(effective, termMonths), termMonths, null, reason, p.getUsername());
                    if (referred) {
                        d.insert("INSERT INTO underwriting_referral (policy_id, reason, status, created_at) VALUES (?, ?, 'OPEN', ?)",
                                Long.valueOf(id), reason, ctx.clock.now());
                    }
                    ctx.audit.record(p, "QUOTE", "policy", Long.valueOf(id), "SUCCESS",
                            (referred ? "REFERRED " : "QUOTED ") + "limit " + Money.format(coverageLimitCents)
                            + " premium " + Money.format(q.premiumCents));
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "QUOTE", "policy", null, e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ reads

    public Row getPolicy(String token, long id) {
        ctx.require(token, Perm.POLICY_READ);
        Row r = ctx.db.queryOne(POLICY_SELECT + "WHERE po.id = ?", Long.valueOf(id));
        if (r == null) {
            throw PiException.notFound("Policy not found");
        }
        return r;
    }

    public Row findPolicyByNo(String token, String policyNo) {
        ctx.require(token, Perm.POLICY_READ);
        String no = Shared.required(policyNo, "Policy number", 20);
        Row r = ctx.db.queryOne(POLICY_SELECT + "WHERE po.policy_no = ?", no);
        if (r == null) {
            throw PiException.notFound("Policy not found");
        }
        return r;
    }

    public List<Row> searchPolicies(String token, String status, String text) {
        ctx.require(token, Perm.POLICY_READ);
        StringBuilder sql = new StringBuilder(POLICY_SELECT).append("WHERE 1 = 1");
        List<Object> params = new ArrayList<Object>();
        String st = status == null ? "" : status.trim();
        if (st.length() > 0) {
            boolean valid = false;
            for (int i = 0; i < STATUSES.length; i++) {
                if (STATUSES[i].equals(st)) {
                    valid = true;
                }
            }
            if (!valid) {
                throw PiException.validation("Unknown policy status");
            }
            sql.append(" AND po.status = ?");
            params.add(st);
        }
        String t = text == null ? "" : text.trim();
        if (t.length() > 0) {
            String like = "%" + escapeLike(t.toLowerCase()) + "%";
            sql.append(" AND (LOWER(po.policy_no) LIKE ? ESCAPE '\\' OR LOWER(c.full_name) LIKE ? ESCAPE '\\')");
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY po.id FETCH FIRST ").append(ctx.config.searchLimit()).append(" ROWS ONLY");
        return ctx.db.query(sql.toString(), params.toArray());
    }

    public List<Row> policiesForCustomer(String token, long customerId) {
        ctx.require(token, Perm.POLICY_READ);
        return ctx.db.query(POLICY_SELECT + "WHERE po.customer_id = ? ORDER BY po.id FETCH FIRST "
                + ctx.config.searchLimit() + " ROWS ONLY", Long.valueOf(customerId));
    }

    // ------------------------------------------------------------------ bind

    /** Binds a QUOTED policy and returns the id of the annual premium invoice. */
    public long bind(String token, final long policyId) {
        final Principal p = ctx.require(token, Perm.POLICY_BIND);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row pol = d.queryOne("SELECT id, status, annual_premium_cents, effective_date, created_by "
                            + "FROM policy WHERE id = ?", Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (!"QUOTED".equals(pol.str("status"))) {
                        throw PiException.state("Only a QUOTED policy can be bound (current status "
                                + pol.str("status") + ")");
                    }
                    long invoiceId = activate(d, p, pol);
                    ctx.audit.record(p, "BIND", "policy", Long.valueOf(policyId), "SUCCESS",
                            "premium " + Money.format(pol.lng("annual_premium_cents")));
                    return Long.valueOf(invoiceId);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "BIND", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ endorse

    /** Changes the coverage limit of an ACTIVE policy. Returns the premium change in cents (may be negative). */
    public long endorse(String token, final long policyId, String description, final long newLimitCents) {
        final Principal p = ctx.require(token, Perm.POLICY_WRITE);
        try {
            final String desc = Shared.required(description, "Description", 200);
            if (newLimitCents <= 0 || newLimitCents > Money.MAX_CENTS) {
                throw PiException.validation("New coverage limit must be greater than zero and within the allowed maximum");
            }
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row pol = d.queryOne(POLICY_SELECT + "WHERE po.id = ?", Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (!"ACTIVE".equals(pol.str("status"))) {
                        throw PiException.state("Only an ACTIVE policy can be endorsed (current status "
                                + pol.str("status") + ")");
                    }
                    if (newLimitCents > ctx.config.getLong("policy.referral_limit_cents")) {
                        throw PiException.validation("New limit requires underwriting referral");
                    }
                    if (pol.lng("deductible_cents") >= newLimitCents) {
                        throw PiException.validation("Deductible must be less than the new coverage limit");
                    }
                    Rating.Quote q = Rating.price(d, ctx.config, newLimitCents, pol.str("territory_code"),
                            pol.str("construction_code"), pol.flag("flood_zone"));
                    long change = q.premiumCents - pol.lng("annual_premium_cents");
                    int seq = (int) d.queryLong("SELECT COUNT(*) FROM endorsement WHERE policy_id = ?", Long.valueOf(policyId)) + 1;
                    d.update("UPDATE policy SET coverage_limit_cents = ?, annual_premium_cents = ? WHERE id = ?",
                            Long.valueOf(newLimitCents), Long.valueOf(q.premiumCents), Long.valueOf(policyId));
                    d.insert("INSERT INTO endorsement (policy_id, seq, description, premium_change_cents, new_limit_cents, "
                            + "created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)", Long.valueOf(policyId),
                            Integer.valueOf(seq), desc, Long.valueOf(change), Long.valueOf(newLimitCents),
                            p.getUsername(), ctx.clock.now());
                    if (change > 0) {
                        Shared.issueInvoice(ctx, p, policyId, change, Dates.addDays(ctx.clock.today(), 30));
                    }
                    ctx.audit.record(p, "ENDORSE", "policy", Long.valueOf(policyId), "SUCCESS",
                            "endorsement " + seq + " new limit " + Money.format(newLimitCents)
                            + " premium change " + Money.format(change));
                    return Long.valueOf(change);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "ENDORSE", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ cancel / reinstate

    /** Cancels an ACTIVE policy pro rata at cancelDate. Returns the refund requested in cents (0 when none). */
    public long cancel(String token, final long policyId, String cancelDate) {
        final Principal p = ctx.require(token, Perm.POLICY_WRITE);
        try {
            final java.sql.Date when = Shared.date(cancelDate);
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row pol = d.queryOne("SELECT id, status, annual_premium_cents, effective_date, expiry_date "
                            + "FROM policy WHERE id = ?", Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (!"ACTIVE".equals(pol.str("status"))) {
                        throw PiException.state("Only an ACTIVE policy can be cancelled (current status "
                                + pol.str("status") + ")");
                    }
                    if (Dates.isBefore(when, pol.date("effective_date")) || Dates.isAfter(when, pol.date("expiry_date"))) {
                        throw PiException.validation("Cancellation date must be between the effective and expiry dates");
                    }
                    long termDays = Dates.daysBetween(pol.date("effective_date"), pol.date("expiry_date"));
                    long elapsed = Dates.daysBetween(pol.date("effective_date"), when);
                    long earned = pol.lng("annual_premium_cents") * elapsed / termDays;
                    long netPaid = Shared.netPaidCents(d, policyId);
                    long refund = Math.max(0L, netPaid - earned);
                    d.update("UPDATE policy SET status = 'CANCELLED', cancelled_at = ? WHERE id = ?", when, Long.valueOf(policyId));
                    Shared.releaseCession(ctx, p, policyId);
                    d.update("UPDATE invoice SET status = 'CANCELLED' WHERE policy_id = ? AND status = 'OPEN'", Long.valueOf(policyId));
                    if (refund > 0) {
                        long n = d.queryLong("SELECT COUNT(*) FROM payment_txn WHERE policy_id = ? AND txn_type = 'REFUND'",
                                Long.valueOf(policyId)) + 1;
                        Shared.insertRefund(ctx, p, "REF-" + policyId + "-" + n, policyId, refund);
                    }
                    ctx.audit.record(p, "CANCEL", "policy", Long.valueOf(policyId), "SUCCESS",
                            "effective " + when + " earned " + Money.format(earned) + " refund " + Money.format(refund));
                    return Long.valueOf(refund);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CANCEL", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    public void reinstate(String token, final long policyId) {
        final Principal p = ctx.require(token, Perm.POLICY_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row pol = d.queryOne("SELECT id, status, cancelled_at FROM policy WHERE id = ?", Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (!"CANCELLED".equals(pol.str("status")) || pol.date("cancelled_at") == null) {
                        throw PiException.state("Only a CANCELLED policy can be reinstated (current status "
                                + pol.str("status") + ")");
                    }
                    if (Dates.daysBetween(pol.date("cancelled_at"), ctx.clock.today()) > REINSTATE_WINDOW_DAYS) {
                        throw PiException.state("Reinstatement is only allowed within " + REINSTATE_WINDOW_DAYS
                                + " days of cancellation");
                    }
                    d.update("UPDATE policy SET status = 'ACTIVE', cancelled_at = NULL WHERE id = ?", Long.valueOf(policyId));
                    Shared.cedeToTreaty(ctx, p, policyId);
                    ctx.audit.record(p, "REINSTATE", "policy", Long.valueOf(policyId), "SUCCESS", "reinstated");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "REINSTATE", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ renew / expire

    public long renew(String token, long policyId) {
        Principal p = ctx.require(token, Perm.POLICY_BIND);
        return renewPolicy(p, policyId);
    }

    /** Renewal used by the user action and by the renewal job; the caller has already checked permission. */
    public long renewPolicy(final Principal p, final long policyId) {
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    Row old = d.queryOne(POLICY_SELECT + "WHERE po.id = ?", Long.valueOf(policyId));
                    if (old == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (!"ACTIVE".equals(old.str("status"))) {
                        throw PiException.state("Only an ACTIVE policy can be renewed (current status "
                                + old.str("status") + ")");
                    }
                    java.sql.Date limit = Dates.addDays(ctx.clock.today(), ctx.config.getInt("renewal.window_days"));
                    if (Dates.isAfter(old.date("expiry_date"), limit)) {
                        throw PiException.validation("Policy is not yet inside the renewal window");
                    }
                    d.update("UPDATE policy SET status = 'RENEWED' WHERE id = ?", Long.valueOf(policyId));
                    Rating.Quote q = Rating.price(d, ctx.config, old.lng("coverage_limit_cents"), old.str("territory_code"),
                            old.str("construction_code"), old.flag("flood_zone"));
                    java.sql.Date effective = old.date("expiry_date");
                    int term = old.integer("term_months");
                    long newId = insertPolicy(d, old.lng("customer_id"), old.lng("property_id"), "QUOTED",
                            old.lng("coverage_limit_cents"), old.lng("deductible_cents"), q.premiumCents, effective,
                            Dates.addMonths(effective, term), term, Long.valueOf(policyId), null, old.str("created_by"));
                    Row fresh = d.queryOne("SELECT id, status, annual_premium_cents, effective_date, created_by "
                            + "FROM policy WHERE id = ?", Long.valueOf(newId));
                    Shared.releaseCession(ctx, p, policyId);
                    activate(d, p, fresh);
                    ctx.audit.record(p, "RENEW", "policy", Long.valueOf(policyId), "SUCCESS",
                            "renewed as policy id " + newId + " premium " + Money.format(q.premiumCents));
                    return Long.valueOf(newId);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "RENEW", "policy", Long.valueOf(policyId), e);
            throw e;
        }
    }

    /** Marks every ACTIVE policy that expired before asOf as EXPIRED. Returns how many. */
    public int expireOverdue(final Principal p, final java.sql.Date asOf) {
        try {
            return ctx.db.inTransaction(new Database.Work<Integer>() {
                public Integer run(Database d) {
                    List<Row> due = d.query("SELECT id FROM policy WHERE status = 'ACTIVE' AND expiry_date < ? ORDER BY id", asOf);
                    for (Row r : due) {
                        long id = r.lng("id");
                        d.update("UPDATE policy SET status = 'EXPIRED' WHERE id = ?", Long.valueOf(id));
                        Shared.releaseCession(ctx, p, id);
                        ctx.audit.record(p, "EXPIRE", "policy", Long.valueOf(id), "SUCCESS", "expired as of " + asOf);
                    }
                    return Integer.valueOf(due.size());
                }
            }).intValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "EXPIRE", "policy", null, e);
            throw e;
        }
    }

    // ------------------------------------------------------------------ helpers (run inside a transaction)

    /** Sets ACTIVE, issues the annual premium invoice, accrues commission and cedes to a treaty. Returns the invoice id. */
    private long activate(Database d, Principal p, Row pol) {
        long id = pol.lng("id");
        d.update("UPDATE policy SET status = 'ACTIVE' WHERE id = ?", Long.valueOf(id));
        long invoiceId = Shared.issueInvoice(ctx, p, id, pol.lng("annual_premium_cents"),
                Dates.addDays(pol.date("effective_date"), 30));
        Shared.accrueCommission(ctx, p, id, pol.str("created_by"));
        Shared.cedeToTreaty(ctx, p, id);
        return invoiceId;
    }

    private long insertPolicy(Database d, long customerId, long propertyId, String status, long limit, long deductible,
                              long premium, java.sql.Date effective, java.sql.Date expiry, int term, Long renewedFrom,
                              String referralReason, String createdBy) {
        long id = d.insert("INSERT INTO policy (policy_no, customer_id, property_id, status, coverage_limit_cents, deductible_cents, "
                + "annual_premium_cents, effective_date, expiry_date, term_months, renewed_from_id, referral_reason, created_by, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "TMP-" + Long.toString(Math.abs(System.nanoTime() % 1000000000000L)), Long.valueOf(customerId),
                Long.valueOf(propertyId), status, Long.valueOf(limit), Long.valueOf(deductible), Long.valueOf(premium),
                effective, expiry, Integer.valueOf(term), renewedFrom, referralReason, createdBy, ctx.clock.now());
        d.update("UPDATE policy SET policy_no = ? WHERE id = ?", "POL-" + String.format("%06d", Long.valueOf(id)), Long.valueOf(id));
        return id;
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}

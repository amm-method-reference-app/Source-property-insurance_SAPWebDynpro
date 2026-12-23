package com.pi.services;

import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.util.List;

/** Underwriting referrals, territory moratoria and read-only risk views. */
public final class UnderwritingService {

    private final Ctx ctx;

    public UnderwritingService(Ctx ctx) {
        this.ctx = ctx;
    }

    public List<Row> openReferrals(String token) {
        ctx.require(token, Perm.UNDERWRITE);
        return ctx.db.query("SELECT r.id, r.policy_id, po.policy_no, po.created_by, po.coverage_limit_cents, r.reason, "
                + "r.status, r.created_at FROM underwriting_referral r JOIN policy po ON po.id = r.policy_id "
                + "WHERE r.status = 'OPEN' ORDER BY r.id FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY");
    }

    public void decideReferral(String token, final long referralId, final boolean approve, String note) {
        final Principal p = ctx.require(token, Perm.UNDERWRITE);
        try {
            final String text = Shared.optional(note, "Decision note", 200);
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row ref = d.queryOne("SELECT id, policy_id, status FROM underwriting_referral WHERE id = ?",
                            Long.valueOf(referralId));
                    if (ref == null) {
                        throw PiException.notFound("Referral not found");
                    }
                    if (!"OPEN".equals(ref.str("status"))) {
                        throw PiException.state("Referral has already been decided");
                    }
                    Row pol = d.queryOne("SELECT id, status, created_by FROM policy WHERE id = ?", Long.valueOf(ref.lng("policy_id")));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    if (p.getUsername().equals(pol.str("created_by"))) {
                        throw PiException.validation("Referral must be decided by a different underwriter than the one who quoted it");
                    }
                    if (!"REFERRED".equals(pol.str("status"))) {
                        throw PiException.state("Policy is not awaiting referral (current status " + pol.str("status") + ")");
                    }
                    d.update("UPDATE underwriting_referral SET status = ?, decided_by = ?, decided_at = ?, decision_note = ? WHERE id = ?",
                            approve ? "APPROVED" : "DECLINED", p.getUsername(), ctx.clock.now(), text, Long.valueOf(referralId));
                    d.update("UPDATE policy SET status = ? WHERE id = ?", approve ? "QUOTED" : "DECLINED", Long.valueOf(pol.lng("id")));
                    ctx.audit.record(p, "DECIDE_REFERRAL", "underwriting_referral", Long.valueOf(referralId), "SUCCESS",
                            (approve ? "approved" : "declined") + " policy id " + pol.lng("id"));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "DECIDE_REFERRAL", "underwriting_referral", Long.valueOf(referralId), e);
            throw e;
        }
    }

    public long createMoratorium(String token, String territoryCode, String startDate, String endDate, String reason) {
        final Principal p = ctx.require(token, Perm.UNDERWRITE);
        try {
            final String terr = Shared.required(territoryCode, "Territory", 8).toUpperCase();
            final java.sql.Date start = Shared.date(startDate);
            final java.sql.Date end = Shared.date(endDate);
            final String why = Shared.required(reason, "Reason", 200);
            if (Dates.isBefore(end, start)) {
                throw PiException.validation("End date must not be before the start date");
            }
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    if (d.queryLong("SELECT COUNT(*) FROM rating_factor WHERE territory_code = ?", terr) == 0) {
                        throw PiException.validation("Unknown territory " + terr);
                    }
                    long id = d.insert("INSERT INTO moratorium (territory_code, start_date, end_date, reason, created_by) "
                            + "VALUES (?, ?, ?, ?, ?)", terr, start, end, why, p.getUsername());
                    ctx.audit.record(p, "CREATE_MORATORIUM", "moratorium", Long.valueOf(id), "SUCCESS",
                            terr + " " + start + " to " + end);
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CREATE_MORATORIUM", "moratorium", null, e);
            throw e;
        }
    }

    public List<Row> listMoratoria(String token) {
        ctx.require(token, Perm.POLICY_READ);
        return ctx.db.query("SELECT id, territory_code, start_date, end_date, reason, created_by FROM moratorium "
                + "ORDER BY id FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY");
    }

    /** Construction, year built, flood zone, base rate and claims filed in the last five years for the property. */
    public Row evaluateRisk(String token, long propertyId) {
        ctx.require(token, Perm.POLICY_READ);
        java.sql.Date since = Dates.addMonths(ctx.clock.today(), -60);
        Row r = ctx.db.queryOne("SELECT pr.id AS property_id, pr.territory_code, pr.construction_code, pr.year_built, "
                + "pr.flood_zone, rf.base_rate_bp, "
                + "(SELECT COUNT(*) FROM claim cl JOIN policy po ON po.id = cl.policy_id "
                + "WHERE po.property_id = pr.id AND cl.loss_date >= ?) AS claims_5y "
                + "FROM property pr JOIN rating_factor rf ON rf.territory_code = pr.territory_code "
                + "AND rf.construction_code = pr.construction_code WHERE pr.id = ?", since, Long.valueOf(propertyId));
        if (r == null) {
            throw PiException.notFound("Property not found");
        }
        return r;
    }

    /**
     * Quote breakdown for the stored limit of a policy. The figures come from Rating.price and are returned by a
     * SELECT that echoes them (nothing is stored), together with the referral limit and the referral flag.
     */
    public Row worksheet(String token, long policyId) {
        ctx.require(token, Perm.POLICY_READ);
        Row pol = ctx.db.queryOne("SELECT po.id, po.policy_no, po.status, po.coverage_limit_cents, po.annual_premium_cents, "
                + "pr.territory_code, pr.construction_code, pr.flood_zone FROM policy po "
                + "JOIN property pr ON pr.id = po.property_id WHERE po.id = ?", Long.valueOf(policyId));
        if (pol == null) {
            throw PiException.notFound("Policy not found");
        }
        Rating.Quote q = Rating.price(ctx.db, ctx.config, pol.lng("coverage_limit_cents"), pol.str("territory_code"),
                pol.str("construction_code"), pol.flag("flood_zone"));
        long referralLimit = ctx.config.getLong("policy.referral_limit_cents");
        return ctx.db.queryOne("SELECT po.id AS policy_id, po.policy_no, po.status, po.coverage_limit_cents, "
                + "po.annual_premium_cents AS stored_premium_cents, "
                + "CAST(? AS BIGINT) AS base_rate_bp, CAST(? AS BIGINT) AS base_premium_cents, "
                + "CAST(? AS BIGINT) AS flood_surcharge_cents, CAST(? AS BIGINT) AS quoted_premium_cents, "
                + "CAST(? AS VARCHAR(1)) AS minimum_applied, CAST(? AS BIGINT) AS referral_limit_cents, "
                + "CASE WHEN po.coverage_limit_cents > CAST(? AS BIGINT) THEN 'Y' ELSE 'N' END AS requires_referral "
                + "FROM policy po WHERE po.id = ?",
                Long.valueOf(q.baseRateBp), Long.valueOf(q.basePremiumCents), Long.valueOf(q.floodSurchargeCents),
                Long.valueOf(q.premiumCents), q.minimumApplied ? "Y" : "N", Long.valueOf(referralLimit),
                Long.valueOf(referralLimit), Long.valueOf(policyId));
    }
}

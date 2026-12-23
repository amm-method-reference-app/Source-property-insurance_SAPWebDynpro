package com.pi.services;

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.util.List;

/** Reinsurance treaties and cession reporting. */
public final class ReinsuranceService {

    private final Ctx ctx;

    public ReinsuranceService(Ctx ctx) {
        this.ctx = ctx;
    }

    public long createTreaty(String token, final String treatyCode, final String name, final long capacityCents,
                             final int cessionBp, final String effectiveFrom, final String effectiveTo) {
        final Principal p = ctx.require(token, Perm.REINSURANCE_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    String code = Shared.required(treatyCode, "Treaty code", 20);
                    if (!code.matches("[A-Z0-9-]+")) {
                        throw PiException.validation("Treaty code may contain only uppercase letters, digits and hyphens");
                    }
                    String nm = Shared.required(name, "Name", 100);
                    if (capacityCents <= 0) {
                        throw PiException.validation("Capacity must be greater than zero");
                    }
                    if (capacityCents > Money.MAX_CENTS) {
                        throw PiException.validation("Capacity is too large");
                    }
                    if (cessionBp < 1 || cessionBp > 10000) {
                        throw PiException.validation("Cession must be between 1 and 10000 basis points");
                    }
                    java.sql.Date from = Shared.date(effectiveFrom);
                    java.sql.Date to = Shared.date(effectiveTo);
                    if (!Dates.isAfter(to, from)) {
                        throw PiException.validation("Effective-to date must be after the effective-from date");
                    }
                    if (d.queryLong("SELECT COUNT(*) FROM treaty WHERE treaty_code = ?", code) > 0) {
                        throw PiException.conflict("A treaty with this code already exists");
                    }
                    long id = d.insert("INSERT INTO treaty (treaty_code, name, capacity_cents, ceded_cents, cession_bp, "
                            + "effective_from, effective_to, active) VALUES (?, ?, ?, 0, ?, ?, ?, 'Y')",
                            code, nm, Long.valueOf(capacityCents), Integer.valueOf(cessionBp), from, to);
                    ctx.audit.record(p, "TREATY_CREATE", "treaty", Long.valueOf(id), "SUCCESS",
                            code + " capacity " + Money.format(capacityCents) + " cession " + cessionBp + "bp");
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "TREATY_CREATE", "treaty", "new", e);
            throw e;
        }
    }

    public void setTreatyActive(String token, final long treatyId, final boolean active) {
        final Principal p = ctx.require(token, Perm.REINSURANCE_WRITE);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    Row t = d.queryOne("SELECT id, treaty_code, ceded_cents FROM treaty WHERE id = ?", Long.valueOf(treatyId));
                    if (t == null) {
                        throw PiException.notFound("Treaty not found");
                    }
                    if (!active && t.lng("ceded_cents") > 0) {
                        throw PiException.state("A treaty with ceded exposure cannot be deactivated");
                    }
                    d.update("UPDATE treaty SET active = ? WHERE id = ?", active ? "Y" : "N", Long.valueOf(treatyId));
                    ctx.audit.record(p, "TREATY_ACTIVE", "treaty", Long.valueOf(treatyId), "SUCCESS",
                            t.str("treaty_code") + " active=" + (active ? "Y" : "N"));
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "TREATY_ACTIVE", "treaty", Long.valueOf(treatyId), e);
            throw e;
        }
    }

    public List<Row> listTreaties(String token) {
        ctx.require(token, Perm.REPORT_READ);
        return ctx.db.query("SELECT id, treaty_code, name, capacity_cents, ceded_cents, capacity_cents - ceded_cents AS remaining_cents, "
                + "(ceded_cents * 10000) / capacity_cents AS utilisation_bp, cession_bp, effective_from, effective_to, active "
                + "FROM treaty ORDER BY treaty_code FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY");
    }

    public List<Row> cessionsForTreaty(String token, long treatyId) {
        ctx.require(token, Perm.REPORT_READ);
        return ctx.db.query("SELECT c.id, c.treaty_id, c.policy_id, p.policy_no, c.ceded_cents, c.created_at "
                + "FROM cession c JOIN policy p ON p.id = c.policy_id WHERE c.treaty_id = ? ORDER BY c.id FETCH FIRST "
                + ctx.config.searchLimit() + " ROWS ONLY", Long.valueOf(treatyId));
    }

    public Row utilisation(String token, long treatyId) {
        ctx.require(token, Perm.REPORT_READ);
        Row r = ctx.db.queryOne("SELECT id, treaty_code, capacity_cents, ceded_cents, capacity_cents - ceded_cents AS remaining_cents, "
                + "(ceded_cents * 10000) / capacity_cents AS utilisation_bp "
                + "FROM treaty WHERE id = ?", Long.valueOf(treatyId));
        if (r == null) {
            throw PiException.notFound("Treaty not found");
        }
        return r;
    }
}

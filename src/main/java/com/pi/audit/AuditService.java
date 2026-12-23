package com.pi.audit;

import com.pi.core.Clock;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Principal;

import java.util.ArrayList;
import java.util.List;

/**
 * Audit trail. record(...) writes inside the caller's transaction, so a rolled-back change leaves no success entry.
 * recordOutside(...) writes in its own transaction and is used for DENIED and FAILURE outcomes that must survive
 * a rollback. Details never contain passwords, hashes or salts.
 */
public final class AuditService {

    private final Database db;
    private final Clock clock;

    public AuditService(Database db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** Writes in the current transaction (call from inside Database.inTransaction). */
    public void record(Principal p, String action, String entity, Object entityId, String outcome, String detail) {
        write(p.getUsername(), p.getCorrelationId(), action, entity, entityId, outcome, detail);
    }

    /** Writes in its own transaction; never throws for audit failures that would mask the original error. */
    public void recordOutside(final String actor, final String correlation, final String action,
                              final String entity, final Object entityId, final String outcome, final String detail) {
        try {
            db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    write(actor, correlation, action, entity, entityId, outcome, detail);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            System.err.println("audit write failed: " + e.getMessage());
        }
    }

    public void recordOutside(Principal p, String action, String entity, Object entityId, String outcome, String detail) {
        recordOutside(p.getUsername(), p.getCorrelationId(), action, entity, entityId, outcome, detail);
    }

    private void write(String actor, String correlation, String action, String entity, Object entityId,
                       String outcome, String detail) {
        if (!"SUCCESS".equals(outcome) && !"DENIED".equals(outcome) && !"FAILURE".equals(outcome)) {
            throw PiException.internal("Bad audit outcome " + outcome, null);
        }
        db.update("INSERT INTO audit_log (occurred_at, actor, action_code, entity, entity_id, outcome, detail, correlation_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                clock.now(), clip(actor, 40), clip(action, 40), clip(entity, 40),
                entityId == null ? null : clip(String.valueOf(entityId), 40), outcome, clip(detail, 500),
                clip(correlation, 40));
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /**
     * Bounded audit search; any filter may be null/empty. The caller (a service) must already have checked AUDIT_READ.
     */
    public List<Row> search(String actor, String entity, String outcome, int maxRows) {
        StringBuilder sql = new StringBuilder("SELECT id, occurred_at, actor, action_code, entity, entity_id, outcome, detail, correlation_id "
                + "FROM audit_log WHERE 1 = 1");
        List<Object> params = new ArrayList<Object>();
        if (actor != null && actor.trim().length() > 0) {
            sql.append(" AND actor = ?");
            params.add(actor.trim());
        }
        if (entity != null && entity.trim().length() > 0) {
            sql.append(" AND entity = ?");
            params.add(entity.trim());
        }
        if (outcome != null && outcome.trim().length() > 0) {
            sql.append(" AND outcome = ?");
            params.add(outcome.trim());
        }
        sql.append(" ORDER BY id DESC FETCH FIRST ").append(Math.max(1, Math.min(maxRows, 1000))).append(" ROWS ONLY");
        return db.query(sql.toString(), params.toArray());
    }
}

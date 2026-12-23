package com.pi.services;

import com.pi.audit.AuditService;
import com.pi.core.Clock;
import com.pi.db.Database;
import com.pi.security.AuthService;
import com.pi.security.Principal;

/**
 * Service container and the trusted boundary. Every public service method takes a session token as its first
 * argument and calls {@link #require(String, String)} before doing anything. A denied call is written to the
 * audit log in its own transaction (so it survives) and rejected with PiException.DENIED. The Web Dynpro layer
 * never decides authorization itself; it only hides menu entries as a convenience.
 */
public final class Ctx {

    public final Database db;
    public final Clock clock;
    public final ConfigService config;
    public final AuditService audit;
    public final AuthService auth;

    public Ctx(Database db, Clock clock) {
        this.db = db;
        this.clock = clock;
        this.config = new ConfigService(db);
        this.audit = new AuditService(db, clock);
        this.auth = new AuthService(db, clock, config, audit);
    }

    /** Resolves the session (expiry is enforced) and checks one permission. */
    public Principal require(String token, String permission) {
        Principal p = auth.resolve(token);
        if (!p.has(permission)) {
            audit.recordOutside(p, "ACCESS", "permission", permission, "DENIED", "Missing permission " + permission);
            throw com.pi.core.PiException.denied("You do not have permission for this operation");
        }
        return p;
    }

    /** Resolves the session without a permission check (for self-service calls such as change password). */
    public Principal authenticated(String token) {
        return auth.resolve(token);
    }

    /** Records a failed business operation outside the rolled-back transaction. */
    public void auditFailure(Principal p, String action, String entity, Object id, RuntimeException e) {
        audit.recordOutside(p, action, entity, id, "FAILURE", safeMessage(e));
    }

    public static String safeMessage(RuntimeException e) {
        String m = e.getMessage();
        if (m == null) {
            return e.getClass().getSimpleName();
        }
        return m.length() > 300 ? m.substring(0, 300) : m;
    }
}

package com.pi.security;

import com.pi.audit.AuditService;
import com.pi.core.Clock;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.services.ConfigService;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Login, sessions, lockout, logout, password change and admin reset. Sessions are server-side in memory (the
 * Web Dynpro layer holds only the opaque token in its component controller). Failed-login counters and lock
 * times persist in app_user. Passwords are never logged or audited.
 */
public final class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Database db;
    private final Clock clock;
    private final ConfigService config;
    private final AuditService audit;
    private final Map<String, Session> sessions = new HashMap<String, Session>();

    private static final class Session {
        final long userId;
        final String username;
        final String role;
        Timestamp lastSeen;

        Session(long userId, String username, String role, Timestamp lastSeen) {
            this.userId = userId;
            this.username = username;
            this.role = role;
            this.lastSeen = lastSeen;
        }
    }

    public AuthService(Database db, Clock clock, ConfigService config, AuditService audit) {
        this.db = db;
        this.clock = clock;
        this.config = config;
        this.audit = audit;
    }

    /** Result of a successful login. */
    public static final class LoginResult {
        public final String token;
        public final String username;
        public final String role;
        public final boolean mustChangePassword;

        LoginResult(String token, String username, String role, boolean mustChangePassword) {
            this.token = token;
            this.username = username;
            this.role = role;
            this.mustChangePassword = mustChangePassword;
        }
    }

    /**
     * Verifies the password against the stored salt and hash. Unknown user, bad password and locked account all
     * return the same generic message to the caller; the audit log records the real reason.
     */
    public LoginResult login(final String username, final String password) {
        final String corr = newCorrelation();
        if (username == null || password == null || username.trim().length() == 0 || password.length() == 0) {
            throw PiException.auth("Invalid username or password");
        }
        final String name = username.trim();
        final PiException[] failure = new PiException[1];
        LoginResult result = db.inTransaction(new Database.Work<LoginResult>() {
            public LoginResult run(Database d) {
                Row u = d.queryOne("SELECT u.id, u.username, u.role_code, u.password_salt, u.password_hash, u.active, "
                        + "u.failed_attempts, u.locked_until, u.must_change_password FROM app_user u WHERE u.username = ?", name);
                Timestamp now = clock.now();
                if (u == null) {
                    audit.recordOutside(name, corr, "LOGIN", "user", name, "DENIED", "unknown user");
                    failure[0] = PiException.auth("Invalid username or password");
                    return null;
                }
                if (!u.flag("active")) {
                    audit.recordOutside(name, corr, "LOGIN", "user", name, "DENIED", "inactive account");
                    failure[0] = PiException.auth("Invalid username or password");
                    return null;
                }
                Timestamp lockedUntil = u.timestamp("locked_until");
                if (lockedUntil != null && lockedUntil.after(now)) {
                    audit.recordOutside(name, corr, "LOGIN", "user", name, "DENIED", "account locked");
                    failure[0] = PiException.auth("Invalid username or password");
                    return null;
                }
                if (!PasswordHasher.verify(password, u.str("password_salt"), u.str("password_hash"))) {
                    int attempts = u.integer("failed_attempts") + 1;
                    int max = config.getInt("auth.max_failed_logins");
                    if (attempts >= max) {
                        long lockMs = config.getLong("auth.lockout_minutes") * 60000L;
                        d.update("UPDATE app_user SET failed_attempts = 0, locked_until = ? WHERE id = ?",
                                new Timestamp(now.getTime() + lockMs), Long.valueOf(u.lng("id")));
                        audit.record(system(name, corr), "LOGIN", "user", name, "DENIED", "bad password; account locked");
                    } else {
                        d.update("UPDATE app_user SET failed_attempts = ? WHERE id = ?",
                                Integer.valueOf(attempts), Long.valueOf(u.lng("id")));
                        audit.record(system(name, corr), "LOGIN", "user", name, "DENIED", "bad password");
                    }
                    failure[0] = PiException.auth("Invalid username or password");
                    return null;
                }
                d.update("UPDATE app_user SET failed_attempts = 0, locked_until = NULL WHERE id = ?", Long.valueOf(u.lng("id")));
                String token = newToken();
                synchronized (sessions) {
                    sessions.put(token, new Session(u.lng("id"), name, u.str("role_code"), now));
                }
                audit.record(system(name, corr), "LOGIN", "user", name, "SUCCESS", null);
                return new LoginResult(token, name, u.str("role_code"), u.flag("must_change_password"));
            }
        });
        // Failure paths committed their counters above; throw only after the transaction finished.
        if (failure[0] != null) {
            throw failure[0];
        }
        return result;
    }

    private static Principal system(String name, String corr) {
        return new Principal(0L, name, "-", new HashSet<String>(), corr);
    }

    /** Validates the token, enforces the idle timeout, loads current permissions and slides the expiry. */
    public Principal resolve(String token) {
        if (token == null) {
            throw PiException.auth("Not signed in");
        }
        Session s;
        synchronized (sessions) {
            s = sessions.get(token);
        }
        if (s == null) {
            throw PiException.auth("Session is not valid; please sign in again");
        }
        Timestamp now = clock.now();
        long idleMs = config.getLong("auth.session_timeout_minutes") * 60000L;
        if (now.getTime() - s.lastSeen.getTime() > idleMs) {
            synchronized (sessions) {
                sessions.remove(token);
            }
            audit.recordOutside(s.username, newCorrelation(), "SESSION", "user", s.username, "DENIED", "session expired");
            throw PiException.auth("Session expired; please sign in again");
        }
        Row u = db.queryOne("SELECT active, role_code FROM app_user WHERE id = ?", Long.valueOf(s.userId));
        if (u == null || !u.flag("active")) {
            synchronized (sessions) {
                sessions.remove(token);
            }
            throw PiException.auth("Account is no longer active");
        }
        s.lastSeen = now;
        Set<String> perms = new HashSet<String>();
        for (Row r : db.query("SELECT permission_code FROM role_permission WHERE role_code = ?", u.str("role_code"))) {
            perms.add(r.str("permission_code"));
        }
        return new Principal(s.userId, s.username, u.str("role_code"), perms, newCorrelation());
    }

    public void logout(String token) {
        Session s;
        synchronized (sessions) {
            s = sessions.remove(token);
        }
        if (s != null) {
            audit.recordOutside(s.username, newCorrelation(), "LOGOUT", "user", s.username, "SUCCESS", null);
        }
    }

    public int activeSessionCount() {
        synchronized (sessions) {
            return sessions.size();
        }
    }

    /** Self-service change; the old password must verify and the new one must meet the policy. */
    public void changePassword(String token, final String oldPassword, final String newPassword) {
        final Principal p = resolve(token);
        PasswordHasher.checkStrength(newPassword);
        if (newPassword.equals(oldPassword)) {
            throw PiException.validation("New password must differ from the old password");
        }
        // Verify before opening the write transaction so the DENIED audit row is committed on its own.
        Row current = db.queryOne("SELECT password_salt, password_hash FROM app_user WHERE id = ?", Long.valueOf(p.getUserId()));
        if (current == null || !PasswordHasher.verify(oldPassword, current.str("password_salt"), current.str("password_hash"))) {
            audit.recordOutside(p, "PASSWORD_CHANGE", "user", p.getUsername(), "DENIED", "old password mismatch");
            throw PiException.auth("Current password is incorrect");
        }
        db.inTransaction(new Database.Work<Object>() {
            public Object run(Database d) {
                String salt = PasswordHasher.newSalt();
                d.update("UPDATE app_user SET password_salt = ?, password_hash = ?, must_change_password = 'N' WHERE id = ?",
                        salt, PasswordHasher.hash(newPassword, salt), Long.valueOf(p.getUserId()));
                audit.record(p, "PASSWORD_CHANGE", "user", p.getUsername(), "SUCCESS", null);
                return null;
            }
        });
    }

    /** Administrative reset; returns nothing, the caller supplies the new temporary password. */
    public void adminResetPassword(final Principal admin, final String targetUsername, final String temporaryPassword) {
        PasswordHasher.checkStrength(temporaryPassword);
        db.inTransaction(new Database.Work<Object>() {
            public Object run(Database d) {
                String salt = PasswordHasher.newSalt();
                int n = d.update("UPDATE app_user SET password_salt = ?, password_hash = ?, must_change_password = 'Y', "
                        + "failed_attempts = 0, locked_until = NULL WHERE username = ?",
                        salt, PasswordHasher.hash(temporaryPassword, salt), targetUsername);
                if (n == 0) {
                    throw PiException.notFound("User not found");
                }
                audit.record(admin, "PASSWORD_RESET", "user", targetUsername, "SUCCESS", null);
                return null;
            }
        });
    }

    private static String newToken() {
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        return PasswordHasher.toHex(b);
    }

    private static String newCorrelation() {
        byte[] b = new byte[6];
        RANDOM.nextBytes(b);
        return "c-" + PasswordHasher.toHex(b);
    }
}

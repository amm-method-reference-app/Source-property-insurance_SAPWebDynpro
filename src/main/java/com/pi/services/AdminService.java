package com.pi.services;

import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.PasswordHasher;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * User, configuration and rating administration plus system information and audit views.
 */
public final class AdminService {

    public static final String APP_VERSION = "0.1.0";

    private final Ctx ctx;

    public AdminService(Ctx ctx) {
        this.ctx = ctx;
    }

    /** A newly created user. temporaryPassword is the only place the generated password ever appears. */
    public static final class NewUser {
        public final long id;
        public final String username;
        public final String temporaryPassword;

        NewUser(long id, String username, String temporaryPassword) {
            this.id = id;
            this.username = username;
            this.temporaryPassword = temporaryPassword;
        }
    }

    /** Creates an active user with a generated temporary password and must_change_password = 'Y'. */
    public NewUser createUser(String token, final String username, final String displayName, final String roleCode) {
        final Principal p = ctx.require(token, Perm.ADMIN_USERS);
        try {
            return ctx.db.inTransaction(new Database.Work<NewUser>() {
                public NewUser run(Database d) {
                    String name = checkUsername(username);
                    String display = Shared.required(displayName, "Display name", 100);
                    String role = Shared.required(roleCode, "Role", 20);
                    if (d.queryOne("SELECT role_code FROM role_def WHERE role_code = ?", role) == null) {
                        throw PiException.validation("Role does not exist");
                    }
                    if (d.queryOne("SELECT id FROM app_user WHERE username = ?", name) != null) {
                        throw PiException.conflict("Username is already in use");
                    }
                    String password = PasswordHasher.generatePassword();
                    String salt = PasswordHasher.newSalt();
                    long id = d.insert("INSERT INTO app_user (username, display_name, role_code, password_salt, password_hash, "
                            + "active, failed_attempts, must_change_password, created_at) VALUES (?, ?, ?, ?, ?, 'Y', 0, 'Y', ?)",
                            name, display, role, salt, PasswordHasher.hash(password, salt), ctx.clock.now());
                    ctx.audit.record(p, "USER_CREATE", "user", name, "SUCCESS", "username=" + name + " role=" + role);
                    return new NewUser(id, name, password);
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "USER_CREATE", "user", username, e);
            throw e;
        }
    }

    /** Activates or deactivates an account. Administrators cannot deactivate themselves. */
    public void setActive(String token, final String username, final boolean active) {
        final Principal p = ctx.require(token, Perm.ADMIN_USERS);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    String name = Shared.required(username, "Username", 40);
                    if (!active && name.equals(p.getUsername())) {
                        throw PiException.validation("You cannot deactivate your own account");
                    }
                    int n = d.update("UPDATE app_user SET active = ? WHERE username = ?", active ? "Y" : "N", name);
                    if (n == 0) {
                        throw PiException.notFound("User not found");
                    }
                    ctx.audit.record(p, "USER_STATUS", "user", name, "SUCCESS", active ? "activated" : "deactivated");
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "USER_STATUS", "user", username, e);
            throw e;
        }
    }

    /** Resets the password to a generated temporary one (change forced at next login) and returns it once. */
    public String resetPassword(String token, String username) {
        Principal p = ctx.require(token, Perm.ADMIN_USERS);
        try {
            String name = Shared.required(username, "Username", 40);
            String temp = PasswordHasher.generatePassword();
            ctx.auth.adminResetPassword(p, name, temp);
            return temp;
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "PASSWORD_RESET", "user", username, e);
            throw e;
        }
    }

    /** Users without any password column, ordered by username, bounded. */
    public List<Row> listUsers(String token) {
        Principal p = ctx.require(token, Perm.ADMIN_USERS);
        return ctx.db.query("SELECT username, display_name, role_code, active, failed_attempts, must_change_password, "
                + "locked_until FROM app_user ORDER BY username FETCH FIRST " + ctx.config.searchLimit() + " ROWS ONLY");
    }

    /** Each role with the number of permissions it holds. */
    public List<Row> listRoles(String token) {
        Principal p = ctx.require(token, Perm.ADMIN_USERS);
        return ctx.db.query("SELECT r.role_code, r.description, COUNT(rp.permission_code) AS permission_count "
                + "FROM role_def r LEFT JOIN role_permission rp ON rp.role_code = r.role_code "
                + "GROUP BY r.role_code, r.description ORDER BY r.role_code");
    }

    /** Changes one configuration value (validated by ConfigService). Configuration values are not secrets. */
    public void updateSetting(String token, final String key, final String value) {
        final Principal p = ctx.require(token, Perm.ADMIN_CONFIG);
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    String k = Shared.required(key, "Setting key", 60);
                    ctx.config.set(k, value);
                    ctx.audit.record(p, "CONFIG_CHANGE", "config", k, "SUCCESS", k + "=" + value.trim());
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CONFIG_CHANGE", "config", key, e);
            throw e;
        }
    }

    public List<Row> ratingFactors(String token) {
        Principal p = ctx.require(token, Perm.ADMIN_CONFIG);
        return ctx.db.query("SELECT territory_code, construction_code, base_rate_bp FROM rating_factor "
                + "ORDER BY territory_code, construction_code");
    }

    /** Sets the base rate (basis points, 1..10000) of an existing territory and construction pair. */
    public void setBaseRate(String token, final String territoryCode, final String constructionCode, final int rateBp) {
        final Principal p = ctx.require(token, Perm.ADMIN_CONFIG);
        final String entityId = territoryCode + "/" + constructionCode;
        try {
            ctx.db.inTransaction(new Database.Work<Object>() {
                public Object run(Database d) {
                    String territory = Shared.required(territoryCode, "Territory", 8);
                    String construction = Shared.required(constructionCode, "Construction", 12);
                    if (rateBp < 1 || rateBp > 10000) {
                        throw PiException.validation("Rate must be between 1 and 10000 basis points");
                    }
                    int n = d.update("UPDATE rating_factor SET base_rate_bp = ? WHERE territory_code = ? AND construction_code = ?",
                            Integer.valueOf(rateBp), territory, construction);
                    if (n == 0) {
                        throw PiException.notFound("Rating factor not found");
                    }
                    ctx.audit.record(p, "RATING_CHANGE", "rating_factor", territory + "/" + construction, "SUCCESS",
                            "base_rate_bp=" + rateBp);
                    return null;
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "RATING_CHANGE", "rating_factor", entityId, e);
            throw e;
        }
    }

    /**
     * System information as ordered key/value text pairs (Row has no public constructor, so a Map is returned).
     * Keys: appVersion, javaVersion, osName, dbDirectory, dbRole, activeSessions, policyCount, claimCount.
     */
    public Map<String, String> systemInfo(String token) {
        Principal p = ctx.require(token, Perm.SYSTEM_INFO);
        Map<String, String> info = new LinkedHashMap<String, String>();
        String marker = ctx.db.demoMarker();
        info.put("appVersion", APP_VERSION);
        info.put("javaVersion", System.getProperty("java.version"));
        info.put("osName", System.getProperty("os.name"));
        info.put("dbDirectory", ctx.db.getDirectory().getPath());
        info.put("dbRole", marker == null ? "UNKNOWN" : marker);
        info.put("activeSessions", String.valueOf(ctx.auth.activeSessionCount()));
        info.put("policyCount", String.valueOf(ctx.db.queryLong("SELECT COUNT(*) FROM policy")));
        info.put("claimCount", String.valueOf(ctx.db.queryLong("SELECT COUNT(*) FROM claim")));
        return info;
    }

    /** Batch job runs, newest first, bounded by the smaller of maxRows and the search limit. */
    public List<Row> jobHistory(String token, int maxRows) {
        Principal p = ctx.require(token, Perm.AUDIT_READ);
        int limit = Math.max(1, Math.min(maxRows, ctx.config.searchLimit()));
        return ctx.db.query("SELECT id, job_name, as_of_date, status, processed_count, message, started_at, finished_at "
                + "FROM job_run ORDER BY id DESC FETCH FIRST " + limit + " ROWS ONLY");
    }

    public List<Row> auditSearch(String token, String actor, String entity, String outcome) {
        Principal p = ctx.require(token, Perm.AUDIT_READ);
        return ctx.audit.search(actor, entity, outcome, ctx.config.searchLimit());
    }

    /** Audit rows with outcome FAILURE, newest first, bounded. */
    public List<Row> errorLog(String token) {
        Principal p = ctx.require(token, Perm.AUDIT_READ);
        return ctx.audit.search(null, null, "FAILURE", ctx.config.searchLimit());
    }

    /** Lower-case letters, digits, dot and underscore; 3 to 40 characters. */
    private static String checkUsername(String raw) {
        String name = Shared.required(raw, "Username", 40);
        if (name.length() < 3) {
            throw PiException.validation("Username must be at least 3 characters");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '.' || c == '_';
            if (!ok) {
                throw PiException.validation("Username may contain only lower-case letters, digits, dot and underscore");
            }
        }
        return name;
    }
}

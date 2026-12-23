package com.pi.services;

import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;

import java.util.List;

/** Reads typed configuration from config_setting (database-held, editable by ADMIN_CONFIG holders). */
public final class ConfigService {

    private final Database db;

    public ConfigService(Database db) {
        this.db = db;
    }

    public String get(String key) {
        Row r = db.queryOne("SELECT setting_value FROM config_setting WHERE setting_key = ?", key);
        if (r == null) {
            throw PiException.internal("Missing configuration key " + key, null);
        }
        return r.str("setting_value");
    }

    public long getLong(String key) {
        String v = get(key);
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw PiException.internal("Configuration " + key + " is not a whole number", e);
        }
    }

    public int getInt(String key) {
        return (int) getLong(key);
    }

    /** Validates and stores a new numeric-or-text value. Numeric keys must stay non-negative whole numbers. */
    public void set(String key, String value) {
        if (value == null || value.trim().length() == 0 || value.length() > 200) {
            throw PiException.validation("Setting value is required (max 200 characters)");
        }
        Row existing = db.queryOne("SELECT setting_value FROM config_setting WHERE setting_key = ?", key);
        if (existing == null) {
            throw PiException.notFound("Unknown setting " + key);
        }
        if (!"locale".equals(key)) {
            try {
                if (Long.parseLong(value.trim()) < 0) {
                    throw PiException.validation("Setting must not be negative");
                }
            } catch (NumberFormatException e) {
                throw PiException.validation("Setting must be a whole number");
            }
        }
        if (("auth.max_failed_logins".equals(key) || "auth.session_timeout_minutes".equals(key)
                || "search.max_rows".equals(key)) && Long.parseLong(value.trim()) < 1) {
            throw PiException.validation("Setting must be at least 1");
        }
        db.update("UPDATE config_setting SET setting_value = ? WHERE setting_key = ?", value.trim(), key);
    }

    public List<Row> all() {
        return db.query("SELECT setting_key, setting_value FROM config_setting ORDER BY setting_key");
    }

    /** Upper bound applied to every search; never above 1000 whatever the configuration says. */
    public int searchLimit() {
        return Math.min(Math.max(getInt("search.max_rows"), 1), 1000);
    }
}

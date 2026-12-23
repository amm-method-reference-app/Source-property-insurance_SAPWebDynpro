package com.pi.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Deployment configuration read from config/pi.properties (copied from config/pi.properties.template).
 * Holds only paths and schedule settings: the embedded Derby database has no network listener and no
 * database credentials. Business settings (limits, thresholds, lockout) live in the config_setting table.
 */
public final class AppConfig {

    private final Properties props;
    private final File baseDir;

    private AppConfig(Properties props, File baseDir) {
        this.props = props;
        this.baseDir = baseDir;
    }

    /** Loads the file when present; falls back to the template so a fresh checkout still has defaults. */
    public static AppConfig load(File projectRoot) {
        Properties p = new Properties();
        File file = new File(projectRoot, "config" + File.separator + "pi.properties");
        if (!file.isFile()) {
            file = new File(projectRoot, "config" + File.separator + "pi.properties.template");
        }
        if (file.isFile()) {
            InputStream in = null;
            try {
                in = new FileInputStream(file);
                p.load(in);
            } catch (IOException e) {
                throw PiException.internal("Cannot read configuration " + file.getPath(), e);
            } finally {
                closeQuietly(in);
            }
        }
        return new AppConfig(p, projectRoot);
    }

    public static AppConfig of(Properties p, File projectRoot) {
        return new AppConfig(p, projectRoot);
    }

    public String get(String key, String defaultValue) {
        String v = props.getProperty(key);
        return v == null || v.trim().length() == 0 ? defaultValue : v.trim();
    }

    /** Resolves a path setting relative to the project root unless it is absolute. */
    public File path(String key, String defaultValue) {
        File f = new File(get(key, defaultValue));
        return f.isAbsolute() ? f : new File(baseDir, f.getPath());
    }

    public File databaseDirectory() {
        return path("db.directory", "data" + File.separator + "pidb");
    }

    public File logDirectory() {
        return path("log.directory", "logs");
    }

    public File credentialsFile() {
        return path("seed.credentials_file", "local" + File.separator + "demo-credentials.txt");
    }

    public File schemaFile() {
        return path("db.schema_file", "db" + File.separator + "schema.sql");
    }

    /** Comma-separated job order used by "jobs ALL". */
    public String[] jobSequence() {
        String[] parts = get("jobs.sequence", "EXPIRATION,RENEWAL,PAYMENT,FRAUD,RESERVE").split(",");
        for (int i = 0; i < parts.length; i++) {
            parts[i] = parts[i].trim().toUpperCase();
        }
        return parts;
    }

    public File getBaseDir() {
        return baseDir;
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
                // nothing useful to do on close failure of a read-only stream
            }
        }
    }
}

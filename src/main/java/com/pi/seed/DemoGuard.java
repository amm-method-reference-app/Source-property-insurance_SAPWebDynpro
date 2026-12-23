package com.pi.seed;

import com.pi.core.PiException;
import com.pi.db.Database;

/**
 * Safety checks shared by the seed and reset tools. A datastore is touched only when it carries the synthetic
 * demo marker, and seeding refuses any database that already holds users or business rows.
 */
public final class DemoGuard {

    public static final String RESET_PHRASE = "DELETE SYNTHETIC DEMO DATA";

    private DemoGuard() {
    }

    public static void requireDemoDatabase(Database db) {
        if (!Database.DEMO_MARKER_VALUE.equals(db.demoMarker())) {
            throw PiException.state("Refusing: the database is not the labelled synthetic demo database");
        }
    }

    public static void requireEmpty(Database db) {
        long users = db.queryLong("SELECT COUNT(*) FROM app_user");
        long policies = db.queryLong("SELECT COUNT(*) FROM policy");
        long customers = db.queryLong("SELECT COUNT(*) FROM customer");
        if (users > 0 || policies > 0 || customers > 0) {
            throw PiException.conflict("Refusing to seed: the database already holds users or business data");
        }
    }
}

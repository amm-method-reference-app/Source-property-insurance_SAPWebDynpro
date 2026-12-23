package com.pi;

import com.pi.core.Clock;
import com.pi.db.Database;
import com.pi.security.PasswordHasher;
import com.pi.services.Ctx;

import java.io.File;
import java.util.UUID;

/**
 * Test fixture: a fresh file-based Derby database per test class, the real schema, and synthetic test users.
 * TEST_PASSWORD is a fixture for automated tests only; it is not a demo credential and appears in no document.
 */
public final class TestSupport {

    public static final String TEST_PASSWORD = "Synthetic-Test-1";
    public static final String[] USERS = {"admin1", "sup1", "uw1", "adj1", "bill1", "aud1", "agent1"};
    public static final String[] ROLES = {"ADMIN", "SUPERVISOR", "UNDERWRITER", "ADJUSTER", "BILLING", "AUDITOR", "AGENT"};

    private TestSupport() {
    }

    /** Project root: the working directory when tests run from the project folder. */
    public static File projectRoot() {
        return new File(System.getProperty("pi.root", System.getProperty("user.dir")));
    }

    /** New empty database under build/testdb with the real schema and the test users. */
    public static Ctx newCtx(Clock clock) {
        File parent = new File(projectRoot(), "build" + File.separator + "testdb");
        parent.mkdirs();
        Database db = Database.openTemp(parent, "t-" + UUID.randomUUID().toString().substring(0, 8));
        db.initSchema(new File(projectRoot(), "db" + File.separator + "schema.sql"));
        for (int i = 0; i < USERS.length; i++) {
            String salt = PasswordHasher.newSalt();
            db.update("INSERT INTO app_user (username, display_name, role_code, password_salt, password_hash, active, "
                    + "failed_attempts, must_change_password) VALUES (?, ?, ?, ?, ?, 'Y', 0, 'N')",
                    USERS[i], "Test " + USERS[i], ROLES[i], salt, PasswordHasher.hash(TEST_PASSWORD, salt));
        }
        return new Ctx(db, clock);
    }

    public static Clock.Fixed fixedClock(String isoDate) {
        return new Clock.Fixed(isoDate);
    }
}

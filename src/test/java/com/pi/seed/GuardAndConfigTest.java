package com.pi.seed;

import com.pi.TestSupport;
import com.pi.core.AppConfig;
import com.pi.core.Clock;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.services.Ctx;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.Properties;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The demo-only safety checks used by seed and reset, and the deployment configuration loader. */
public class GuardAndConfigTest {

    private Ctx ctx;

    @Before
    public void setUp() {
        ctx = TestSupport.newCtx(new Clock.Fixed("2026-04-01"));
    }

    @After
    public void tearDown() {
        ctx.db.close();
    }

    // ---------------------------------------------------------------- DemoGuard

    @Test
    public void resetPhraseIsTheDocumentedOne() {
        assertEquals("DELETE SYNTHETIC DEMO DATA", DemoGuard.RESET_PHRASE);
    }

    @Test
    public void labelledDemoDatabaseIsAccepted() {
        DemoGuard.requireDemoDatabase(ctx.db);
    }

    @Test
    public void databaseWithoutTheDemoMarkerIsRefused() {
        ctx.db.update("UPDATE system_marker SET marker_value = 'SOMETHING-ELSE' WHERE marker_key = 'DATABASE_ROLE'");
        try {
            DemoGuard.requireDemoDatabase(ctx.db);
            fail("a database without the demo marker must be refused");
        } catch (PiException e) {
            assertEquals(PiException.Code.STATE, e.getCode());
        }
    }

    @Test
    public void databaseWithMissingMarkerRowIsRefused() {
        ctx.db.update("DELETE FROM system_marker WHERE marker_key = 'DATABASE_ROLE'");
        try {
            DemoGuard.requireDemoDatabase(ctx.db);
            fail("a database with no marker row must be refused");
        } catch (PiException e) {
            assertEquals(PiException.Code.STATE, e.getCode());
        }
    }

    @Test
    public void databaseHoldingUsersIsNotEmpty() {
        try {
            DemoGuard.requireEmpty(ctx.db);
            fail("the fixture database holds test users, so seeding must be refused");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
        }
    }

    @Test
    public void freshSchemaWithNoUsersCustomersOrPoliciesIsEmpty() {
        ctx.db.update("DELETE FROM app_user");
        DemoGuard.requireEmpty(ctx.db);
    }

    @Test
    public void aSingleCustomerMakesTheDatabaseNonEmpty() {
        ctx.db.update("DELETE FROM app_user");
        ctx.db.update("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by) "
                + "VALUES ('CUS-GUARD', 'Guard Probe', 'guard@example.test', NULL, 'ACTIVE', 'test')");
        try {
            DemoGuard.requireEmpty(ctx.db);
            fail("a database holding a customer must be refused");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
        }
    }

    @Test
    public void seederRefusesANonDemoDatabaseBeforeWritingAnything() {
        ctx.db.update("UPDATE system_marker SET marker_value = 'PRODUCTION-LIKE' WHERE marker_key = 'DATABASE_ROLE'");
        long before = ctx.db.queryLong("SELECT COUNT(*) FROM app_user");
        Properties p = new Properties();
        p.setProperty("seed.credentials_file", new File(TestSupport.projectRoot(), "build/guard-never-written.txt").getPath());
        try {
            DemoSeeder.seed(ctx.db, AppConfig.of(p, TestSupport.projectRoot()), "2026-04-01");
            fail("seeding a non-demo database must be refused");
        } catch (PiException e) {
            assertEquals(PiException.Code.STATE, e.getCode());
        }
        assertEquals(before, ctx.db.queryLong("SELECT COUNT(*) FROM app_user"));
        assertTrue(!new File(TestSupport.projectRoot(), "build/guard-never-written.txt").exists());
    }

    @Test
    public void initSchemaRefusesToRunTwiceOnTheSameDatabase() {
        try {
            ctx.db.initSchema(new File(TestSupport.projectRoot(), "db/schema.sql"));
            fail("a populated database must not be re-initialised");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
        }
    }

    // ---------------------------------------------------------------- AppConfig

    @Test
    public void defaultsApplyWhenNothingIsConfigured() {
        File root = new File("project-root");
        AppConfig cfg = AppConfig.of(new Properties(), root);
        assertEquals(new File(root, "data" + File.separator + "pidb"), cfg.databaseDirectory());
        assertEquals(new File(root, "logs"), cfg.logDirectory());
        assertEquals(new File(root, "local" + File.separator + "demo-credentials.txt"), cfg.credentialsFile());
        assertEquals(new File(root, "db" + File.separator + "schema.sql"), cfg.schemaFile());
        assertArrayEquals(new String[] {"EXPIRATION", "RENEWAL", "PAYMENT", "FRAUD", "RESERVE"}, cfg.jobSequence());
        assertEquals(root, cfg.getBaseDir());
    }

    @Test
    public void configuredRelativePathsResolveAgainstTheProjectRoot() {
        File root = new File("project-root");
        Properties p = new Properties();
        p.setProperty("db.directory", "elsewhere/db");
        AppConfig cfg = AppConfig.of(p, root);
        assertEquals(new File(root, "elsewhere" + File.separator + "db"), cfg.databaseDirectory());
    }

    @Test
    public void configuredAbsolutePathsAreKeptAsGiven() {
        File abs = new File(TestSupport.projectRoot(), "build" + File.separator + "abs-db").getAbsoluteFile();
        Properties p = new Properties();
        p.setProperty("db.directory", abs.getPath());
        AppConfig cfg = AppConfig.of(p, new File("ignored-root"));
        assertEquals(abs, cfg.databaseDirectory());
    }

    @Test
    public void blankValuesFallBackToTheDefault() {
        Properties p = new Properties();
        p.setProperty("log.directory", "   ");
        AppConfig cfg = AppConfig.of(p, new File("r"));
        assertEquals(new File(new File("r"), "logs"), cfg.logDirectory());
        assertEquals("fallback", cfg.get("no.such.key", "fallback"));
    }

    @Test
    public void jobSequenceIsTrimmedAndUpperCased() {
        Properties p = new Properties();
        p.setProperty("jobs.sequence", " payment , fraud,reserve ");
        assertArrayEquals(new String[] {"PAYMENT", "FRAUD", "RESERVE"}, AppConfig.of(p, new File("r")).jobSequence());
    }

    @Test
    public void shippedTemplateParsesAndPointsAtTheDocumentedFolders() {
        AppConfig cfg = AppConfig.load(TestSupport.projectRoot());
        assertEquals("pidb", cfg.databaseDirectory().getName());
        assertEquals("demo-credentials.txt", cfg.credentialsFile().getName());
        assertEquals("schema.sql", cfg.schemaFile().getName());
        assertEquals(5, cfg.jobSequence().length);
    }

    @Test
    public void demoMarkerConstantMatchesTheSchemaRow() {
        assertEquals(Database.DEMO_MARKER_VALUE, ctx.db.queryOne(
                "SELECT marker_value FROM system_marker WHERE marker_key = 'DATABASE_ROLE'").str("marker_value"));
    }
}

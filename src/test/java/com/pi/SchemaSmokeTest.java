package com.pi;

import com.pi.core.Clock;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.services.Ctx;
import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/** Applies db/schema.sql to a fresh Derby database and checks the reference data and demo marker. */
public class SchemaSmokeTest {

    private Ctx ctx;

    @After
    public void tearDown() {
        if (ctx != null) {
            ctx.db.close();
        }
    }

    @Test
    public void schemaAppliesAndReferenceDataIsPresent() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        Database db = ctx.db;
        Assert.assertTrue("schema initialised", db.isInitialised());
        Assert.assertEquals("demo marker", Database.DEMO_MARKER_VALUE, db.demoMarker());
        Assert.assertEquals("roles", 7L, db.queryLong("SELECT COUNT(*) FROM role_def"));
        Assert.assertEquals("rating factors", 12L, db.queryLong("SELECT COUNT(*) FROM rating_factor"));
        Assert.assertEquals("templates", 3L, db.queryLong("SELECT COUNT(*) FROM correspondence_template"));
        Assert.assertEquals("test users", (long) TestSupport.USERS.length,
                db.queryLong("SELECT COUNT(*) FROM app_user"));
    }

    @Test
    public void adminHoldsEveryPermission() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        long perms = ctx.db.queryLong("SELECT COUNT(*) FROM permission_def");
        long granted = ctx.db.queryLong(
                "SELECT COUNT(*) FROM role_permission WHERE role_code = 'ADMIN'");
        Assert.assertEquals(perms, granted);
        List<Row> none = ctx.db.query(
                "SELECT rp.permission_code FROM role_permission rp "
                        + "WHERE rp.role_code = 'AGENT' AND rp.permission_code = 'REPORT_READ'");
        Assert.assertTrue("agent has no REPORT_READ", none.isEmpty());
    }

    @Test
    public void initSchemaRefusesPopulatedDatabase() {
        ctx = TestSupport.newCtx(new Clock.Fixed("2026-03-01"));
        try {
            ctx.db.initSchema(new java.io.File(TestSupport.projectRoot(), "db/schema.sql"));
            Assert.fail("second initialisation must be refused");
        } catch (RuntimeException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}

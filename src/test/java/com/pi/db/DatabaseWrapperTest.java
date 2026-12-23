package com.pi.db;

import com.pi.TestSupport;
import com.pi.core.Clock;
import com.pi.core.PiException;
import com.pi.services.Ctx;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Exercises the Database wrapper on real Derby: transactions, bound parameters, error translation, row accessors. */
public class DatabaseWrapperTest {

    private Ctx ctx;
    private Database db;

    @Before
    public void setUp() {
        ctx = TestSupport.newCtx(new Clock.Fixed("2026-05-01"));
        db = ctx.db;
    }

    @After
    public void tearDown() {
        db.close();
    }

    @Test
    public void failedUnitOfWorkLeavesNoPartialRows() {
        final String code = "RB-" + UUID.randomUUID().toString().substring(0, 6);
        try {
            db.inTransaction(new Database.Work<Void>() {
                public Void run(Database d) {
                    d.update("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by) VALUES (?, ?, ?, ?, 'ACTIVE', 'test')",
                            code, "Rollback Probe", code + "@example.test", "000");
                    throw PiException.validation("forced failure after the first write");
                }
            });
            fail("the work must throw");
        } catch (PiException expected) {
            assertEquals(PiException.Code.VALIDATION, expected.getCode());
        }
        assertEquals(0L, db.queryLong("SELECT COUNT(*) FROM customer WHERE customer_no = ?", code));
    }

    @Test
    public void nestedUnitOfWorkJoinsTheOuterOne() {
        final String code = "NJ-" + UUID.randomUUID().toString().substring(0, 6);
        try {
            db.inTransaction(new Database.Work<Void>() {
                public Void run(final Database outer) {
                    outer.inTransaction(new Database.Work<Void>() {
                        public Void run(Database inner) {
                            inner.update("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by) "
                                    + "VALUES (?, ?, ?, ?, 'ACTIVE', 'test')", code, "Nested", code + "@example.test", "000");
                            return null;
                        }
                    });
                    throw PiException.state("outer fails after the inner unit returned");
                }
            });
            fail("the outer work must throw");
        } catch (PiException expected) {
            assertEquals(PiException.Code.STATE, expected.getCode());
        }
        assertEquals(0L, db.queryLong("SELECT COUNT(*) FROM customer WHERE customer_no = ?", code));
    }

    @Test
    public void successfulUnitOfWorkCommits() {
        final String code = "OK-" + UUID.randomUUID().toString().substring(0, 6);
        long id = db.inTransaction(new Database.Work<Long>() {
            public Long run(Database d) {
                return d.insert("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by) "
                        + "VALUES (?, ?, ?, ?, 'ACTIVE', 'test')", code, "Committed", code + "@example.test", "000");
            }
        });
        assertTrue(id > 0L);
        Row r = db.queryOne("SELECT full_name FROM customer WHERE customer_no = ?", code);
        assertNotNull(r);
        assertEquals("Committed", r.str("full_name"));
    }

    @Test
    public void boundNullsAreStoredAsSqlNull() {
        final String code = "NL-" + UUID.randomUUID().toString().substring(0, 6);
        db.inTransaction(new Database.Work<Void>() {
            public Void run(Database d) {
                d.update("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by) VALUES (?, ?, ?, ?, 'ACTIVE', 'test')",
                        code, "Null Phone", code + "@example.test", null);
                return null;
            }
        });
        Row r = db.queryOne("SELECT phone FROM customer WHERE customer_no = ?", code);
        assertTrue(r.isNull("phone"));
        assertNull(r.str("phone"));
    }

    @Test
    public void duplicateUniqueValueIsReportedAsConflict() {
        final String code = "DU-" + UUID.randomUUID().toString().substring(0, 6);
        insertCustomer(code, "First");
        try {
            insertCustomer(code, "Second");
            fail("duplicate customer_no must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
            assertFalse(e.getMessage().contains("customer_no"));
        }
    }

    @Test
    public void missingForeignKeyIsReportedAsValidation() {
        try {
            db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    return d.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, "
                            + "construction_code, year_built, replacement_cost_cents, flood_zone) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", 9999999L, "1 Nowhere St", "AA1 1AA", "NORTH",
                            "MASONRY", 1990, 100000L, "N");
                }
            });
            fail("an unknown customer must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void queryLongTreatsNullAggregateAsZero() {
        assertEquals(0L, db.queryLong("SELECT SUM(replacement_cost_cents) FROM property WHERE 1 = 0"));
    }

    @Test
    public void rowAccessorsReadTypedColumns() {
        Row r = db.queryOne("SELECT 42 AS n, 'hello' AS s, CAST(NULL AS VARCHAR(5)) AS z FROM role_def FETCH FIRST 1 ROWS ONLY");
        assertNotNull(r);
        assertEquals(42L, r.lng("n"));
        assertEquals(42, r.integer("n"));
        assertEquals("hello", r.str("s"));
        assertTrue(r.isNull("z"));
        assertTrue(r.columnNames().contains("n"));
    }

    @Test
    public void flagColumnsAreYesNo() {
        Row r = db.queryOne("SELECT CAST('Y' AS CHAR(1)) AS y, CAST('N' AS CHAR(1)) AS n FROM role_def FETCH FIRST 1 ROWS ONLY");
        assertTrue(r.flag("y"));
        assertFalse(r.flag("n"));
    }

    @Test
    public void reserveAndReferenceDataAreSeeded() {
        List<Row> roles = db.query("SELECT role_code FROM role_def ORDER BY role_code");
        assertEquals(7, roles.size());
        assertEquals(12L, db.queryLong("SELECT COUNT(*) FROM rating_factor"));
        assertEquals(3L, db.queryLong("SELECT COUNT(*) FROM correspondence_template"));
        assertEquals(15L, db.queryLong("SELECT COUNT(*) FROM config_setting"));
    }

    @Test
    public void demoMarkerIsReadBack() {
        assertEquals(Database.DEMO_MARKER_VALUE, db.demoMarker());
    }

    @Test
    public void openTempDatabaseIsInitialisedInItsOwnFolder() {
        File parent = new File(TestSupport.projectRoot(), "build" + File.separator + "testdb");
        Database fresh = Database.openTemp(parent, "wrap-" + UUID.randomUUID().toString().substring(0, 8));
        try {
            assertEquals(parent.getAbsolutePath(), fresh.getDirectory().getParentFile().getAbsolutePath());
            assertFalse(fresh.isInitialised());
        } finally {
            fresh.close();
        }
    }

    private void insertCustomer(final String code, final String name) {
        db.inTransaction(new Database.Work<Long>() {
            public Long run(Database d) {
                return d.insert("INSERT INTO customer (customer_no, full_name, email, phone, status, created_by) VALUES (?, ?, ?, ?, 'ACTIVE', 'test')",
                        code, name, code + "@example.test", "000");
            }
        });
    }
}

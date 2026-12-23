package com.pi;

import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.services.CustomerService;
import com.pi.services.Ctx;
import com.pi.services.PolicyService;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CustomerServiceTest {

    private static Ctx ctx;
    private static CustomerService cs;
    private static String admin;
    private static String auditor;

    @BeforeClass
    public static void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        cs = new CustomerService(ctx);
        admin = ctx.auth.login("admin1", TestSupport.TEST_PASSWORD).token;
        auditor = ctx.auth.login("aud1", TestSupport.TEST_PASSWORD).token;
    }

    @AfterClass
    public static void tearDown() {
        ctx.db.close();
    }

    @Test
    public void createAssignsCustomerNumberAndActiveStatus() {
        long id = cs.createCustomer(admin, "  Alice Numbered  ", "alice.numbered@example.test", "0100");
        Row r = cs.getCustomer(admin, id);
        assertEquals("CUS-" + String.format("%06d", Long.valueOf(id)), r.str("customer_no"));
        assertEquals("Alice Numbered", r.str("full_name"));
        assertEquals("ACTIVE", r.str("status"));
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE action_code = 'CREATE_CUSTOMER' "
                + "AND entity_id = ? AND outcome = 'SUCCESS'", String.valueOf(id)));
    }

    @Test
    public void duplicateRejectedByEmailIgnoringCase() {
        cs.createCustomer(admin, "Bob Email", "bob.dup@example.test", null);
        try {
            cs.createCustomer(admin, "Robert Other", "BOB.DUP@Example.Test", null);
            fail("duplicate email accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
        }
    }

    @Test
    public void duplicateRejectedByNameIgnoringCase() {
        cs.createCustomer(admin, "Carol Samename", null, null);
        try {
            cs.createCustomer(admin, "CAROL SAMENAME", "carol.other@example.test", null);
            fail("duplicate name accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.CONFLICT, e.getCode());
        }
        assertEquals(1L, ctx.db.queryLong("SELECT COUNT(*) FROM customer WHERE LOWER(full_name) = 'carol samename'"));
    }

    @Test
    public void fullNameRequiredAndLengthChecked() {
        try {
            cs.createCustomer(admin, "   ", null, null);
            fail("blank name accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        StringBuilder longName = new StringBuilder();
        for (int i = 0; i < 121; i++) {
            longName.append('x');
        }
        try {
            cs.createCustomer(admin, longName.toString(), null, null);
            fail("121-char name accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void updateValidatesStatusAndMissingCustomer() {
        long id = cs.createCustomer(admin, "Dan Update", "dan@example.test", null);
        cs.updateCustomer(admin, id, "Dan Updated", "dan@example.test", "555", "INACTIVE");
        Row r = cs.getCustomer(admin, id);
        assertEquals("Dan Updated", r.str("full_name"));
        assertEquals("INACTIVE", r.str("status"));
        try {
            cs.updateCustomer(admin, id, "Dan Updated", null, null, "CLOSED");
            fail("bad status accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        try {
            cs.updateCustomer(admin, 999999L, "Nobody", null, null, "ACTIVE");
            fail("missing customer updated");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
        try {
            cs.getCustomer(admin, 999999L);
            fail("missing customer returned");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
    }

    @Test
    public void searchIsBoundedByConfiguredLimit() {
        cs.createCustomer(admin, "Boundedsearch One", null, null);
        cs.createCustomer(admin, "Boundedsearch Two", null, null);
        cs.createCustomer(admin, "Boundedsearch Three", null, null);
        assertEquals(3, cs.searchCustomers(admin, "boundedsearch").size());
        ctx.config.set("search.max_rows", "2");
        try {
            List<Row> rows = cs.searchCustomers(admin, "Boundedsearch");
            assertTrue(rows.size() <= 2);
            assertEquals(2, rows.size());
        } finally {
            ctx.config.set("search.max_rows", "200");
        }
    }

    @Test
    public void searchMatchesEmailAndNumberAndNeedsTwoChars() {
        long id = cs.createCustomer(admin, "Erin Findme", "erin.unique@example.test", null);
        assertEquals(1, cs.searchCustomers(admin, "erin.unique").size());
        String no = cs.getCustomer(admin, id).str("customer_no");
        assertEquals(1, cs.searchCustomers(admin, no).size());
        assertEquals(0, cs.searchCustomers(admin, "%%").size());
        try {
            cs.searchCustomers(admin, "e");
            fail("1-char search accepted");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void addPropertyValidatesInputs() {
        long cid = cs.createCustomer(admin, "Fay Property", null, null);
        long pid = cs.addProperty(admin, cid, "1 High St", "AB1 2CD", "north", "masonry", 1990, 25000000L, true);
        List<Row> props = cs.listProperties(admin, cid);
        assertEquals(1, props.size());
        assertEquals(pid, props.get(0).lng("id"));
        assertEquals("NORTH", props.get(0).str("territory_code"));
        assertEquals("Y", props.get(0).str("flood_zone"));
        expectValidation(cid, "MARS", "MASONRY", 1990, 100L);
        expectValidation(cid, "NORTH", "STRAW", 1990, 100L);
        expectValidation(cid, "NORTH", "MASONRY", 1799, 100L);
        expectValidation(cid, "NORTH", "MASONRY", 2101, 100L);
        expectValidation(cid, "NORTH", "MASONRY", 1990, 0L);
        expectValidation(cid, "NORTH", "MASONRY", 1990, Money.MAX_CENTS + 1);
        try {
            cs.addProperty(admin, 999999L, "x", "y", "NORTH", "MASONRY", 1990, 100L, false);
            fail("property for missing customer");
        } catch (PiException e) {
            assertEquals(PiException.Code.NOT_FOUND, e.getCode());
        }
        assertEquals(1, cs.listProperties(admin, cid).size());
    }

    private void expectValidation(long cid, String terr, String cons, int year, long cost) {
        try {
            cs.addProperty(admin, cid, "2 Low St", "ZZ1", terr, cons, year, cost, false);
            fail("invalid property accepted: " + terr + "/" + cons + "/" + year + "/" + cost);
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void historyListsPoliciesWithAddress() {
        long cid = cs.createCustomer(admin, "Gus History", null, null);
        long pid = cs.addProperty(admin, cid, "9 Elm Road", "EL9", "CENTRAL", "FRAME", 2001, 30000000L, false);
        PolicyService ps = new PolicyService(ctx);
        long pol1 = ps.quote(admin, pid, 10000000L, 50000L, "2026-03-01", 12);
        long pol2 = ps.quote(admin, pid, 20000000L, 50000L, "2026-04-01", 6);
        List<Row> h = cs.customerHistory(admin, cid);
        assertEquals(2, h.size());
        assertEquals(pol1, h.get(0).lng("id"));
        assertEquals(pol2, h.get(1).lng("id"));
        assertEquals("9 Elm Road", h.get(0).str("address_line"));
    }

    @Test
    public void auditorCannotWriteAndDenialIsAudited() {
        try {
            cs.createCustomer(auditor, "Hal Denied", null, null);
            fail("auditor created a customer");
        } catch (PiException e) {
            assertEquals(PiException.Code.DENIED, e.getCode());
        }
        assertTrue(ctx.db.queryLong("SELECT COUNT(*) FROM audit_log WHERE actor = 'aud1' AND outcome = 'DENIED'") >= 1);
        assertEquals(0L, ctx.db.queryLong("SELECT COUNT(*) FROM customer WHERE full_name = 'Hal Denied'"));
        assertTrue(cs.searchCustomers(auditor, "zz-nothing").isEmpty());
    }
}

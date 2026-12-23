package com.pi;

import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.services.Ctx;
import com.pi.services.DocumentService;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;

import java.security.MessageDigest;
import java.util.List;

public class DocumentServiceTest {

    private Ctx ctx;
    private DocumentService docs;
    private String uw;
    private long customerId;
    private long policyId;

    @Before
    public void setUp() {
        ctx = TestSupport.newCtx(TestSupport.fixedClock("2026-03-01"));
        docs = new DocumentService(ctx);
        uw = ctx.auth.login("uw1", TestSupport.TEST_PASSWORD).token;
        customerId = ctx.db.insert("INSERT INTO customer (customer_no, full_name, email, status, created_by) "
                + "VALUES ('C-1', 'Alice Example', 'alice@example.test', 'ACTIVE', 'uw1')");
        long propertyId = ctx.db.insert("INSERT INTO property (customer_id, address_line, postcode, territory_code, "
                + "construction_code, year_built, replacement_cost_cents, flood_zone) VALUES (?, '1 Test Road', 'AB1 2CD', "
                + "'NORTH', 'MASONRY', 1990, 30000000, 'N')", Long.valueOf(customerId));
        policyId = ctx.db.insert("INSERT INTO policy (policy_no, customer_id, property_id, status, coverage_limit_cents, "
                + "deductible_cents, annual_premium_cents, effective_date, expiry_date, term_months, created_by) "
                + "VALUES ('POL-1001', ?, ?, 'ACTIVE', 25000000, 50000, 123456, ?, ?, 12, 'uw1')",
                Long.valueOf(customerId), Long.valueOf(propertyId), Dates.parse("2026-01-01"), Dates.parse("2027-01-01"));
    }

    private static byte[] pdf() {
        return "%PDF-1.4 synthetic".getBytes();
    }

    private static byte[] png() {
        return new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    }

    private static String sha(byte[] b) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(b);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i++) {
            sb.append(String.format("%02x", Integer.valueOf(d[i] & 0xff)));
        }
        return sb.toString();
    }

    private static void expect(PiException.Code code, Runnable r) {
        try {
            r.run();
            Assert.fail("expected " + code);
        } catch (PiException e) {
            Assert.assertEquals(code, e.getCode());
        }
    }

    @Test
    public void uploadRoundTripForAllTypes() throws Exception {
        byte[][] contents = {pdf(), png(), "plain text \u00e9".getBytes("UTF-8")};
        String[] types = {"application/pdf", "image/png", "text/plain"};
        for (int i = 0; i < contents.length; i++) {
            long id = docs.upload(uw, "POLICY", policyId, "file" + i + ".bin", types[i], contents[i]);
            Assert.assertArrayEquals(contents[i], docs.download(uw, id));
            Row meta = docs.metadata(uw, id);
            Assert.assertEquals(sha(contents[i]), meta.str("sha256"));
            Assert.assertEquals(contents[i].length, meta.integer("size_bytes"));
            Assert.assertFalse(meta.columnNames().contains("content"));
        }
        List<Row> list = docs.listForOwner(uw, "POLICY", policyId);
        Assert.assertEquals(3, list.size());
        Assert.assertTrue(ctx.audit.search("uw1", "document", "SUCCESS", 50).size() >= 6);
    }

    @Test
    public void wrongMagicRejected() {
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                docs.upload(uw, "POLICY", policyId, "a.pdf", "application/pdf", "not a pdf".getBytes());
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                docs.upload(uw, "POLICY", policyId, "a.png", "image/png", pdf());
            }
        });
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                docs.upload(uw, "POLICY", policyId, "a.txt", "text/plain", new byte[] {(byte) 0xC3, (byte) 0x28});
            }
        });
    }

    @Test
    public void disallowedContentTypeRejected() {
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                docs.upload(uw, "POLICY", policyId, "a.html", "text/html", "<html>".getBytes());
            }
        });
    }

    @Test
    public void missingOwnerRejected() {
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                docs.upload(uw, "CLAIM", 999999L, "a.pdf", "application/pdf", pdf());
            }
        });
    }

    @Test
    public void oversizeRejected() {
        ctx.db.update("UPDATE config_setting SET setting_value = '10' WHERE setting_key = 'document.max_bytes'");
        expect(PiException.Code.VALIDATION, new Runnable() {
            public void run() {
                docs.upload(uw, "CUSTOMER", customerId, "big.txt", "text/plain", "12345678901".getBytes());
            }
        });
        long ok = docs.upload(uw, "CUSTOMER", customerId, "ok.txt", "text/plain", "1234567890".getBytes());
        Assert.assertTrue(ok > 0);
    }

    @Test
    public void fileNameSanitised() {
        long id = docs.upload(uw, "CUSTOMER", customerId, "../../evil name.pdf", "application/pdf", pdf());
        String name = docs.metadata(uw, id).str("file_name");
        Assert.assertFalse(name.contains("/"));
        Assert.assertFalse(name.contains("\\"));
        Assert.assertFalse(name.contains(" "));
        Assert.assertFalse(name.startsWith("."));
        Assert.assertTrue(name.endsWith("evil_name.pdf"));
    }

    @Test
    public void auditorCanDownloadButNotUpload() {
        final long id = docs.upload(uw, "POLICY", policyId, "a.pdf", "application/pdf", pdf());
        final String aud = ctx.auth.login("aud1", TestSupport.TEST_PASSWORD).token;
        // AUDITOR has no DOCUMENT_READ in the schema either; grant it here so that the read path can be exercised.
        ctx.db.update("INSERT INTO role_permission (role_code, permission_code) VALUES ('AUDITOR', 'DOCUMENT_READ')");
        Assert.assertArrayEquals(pdf(), docs.download(aud, id));
        expect(PiException.Code.DENIED, new Runnable() {
            public void run() {
                docs.upload(aud, "POLICY", policyId, "b.pdf", "application/pdf", pdf());
            }
        });
        Assert.assertFalse(ctx.audit.search("aud1", "permission", "DENIED", 10).isEmpty());
    }

    @Test
    public void correspondenceRendersAllPlaceholders() {
        long id = docs.generateCorrespondence(uw, "RENEWAL_NOTICE", policyId);
        List<Row> rows = docs.correspondenceForPolicy(uw, policyId);
        Assert.assertEquals(1, rows.size());
        Row r = rows.get(0);
        Assert.assertEquals(id, r.lng("id"));
        String body = r.str("rendered_body");
        Assert.assertFalse(body.contains("{{"));
        Assert.assertFalse(r.str("subject").contains("{{"));
        Assert.assertTrue(body.contains("POL-1001"));
        Assert.assertTrue(body.contains("Alice Example"));
        Assert.assertTrue(body.contains("1,234.56"));
        Assert.assertTrue(body.contains("2027-01-01"));
        expect(PiException.Code.NOT_FOUND, new Runnable() {
            public void run() {
                docs.generateCorrespondence(uw, "NO_SUCH_TEMPLATE", policyId);
            }
        });
    }
}

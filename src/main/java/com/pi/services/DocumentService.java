package com.pi.services;

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Document storage (BLOB content with SHA-256 checksum) and template-based correspondence for policies.
 */
public final class DocumentService {

    /** Ceiling regardless of configuration (the document column is BLOB(2M)). */
    static final long HARD_MAX_BYTES = 2000000L;

    static final String PDF = "application/pdf";
    static final String TEXT = "text/plain";
    static final String PNG = "image/png";

    private static final String HEX = "0123456789abcdef";
    private static final String METADATA_SQL = "SELECT id, owner_type, owner_id, file_name, content_type, size_bytes, "
            + "sha256, uploaded_by, created_at FROM document";

    private final Ctx ctx;

    public DocumentService(Ctx ctx) {
        this.ctx = ctx;
    }

    /** Stores a document for a CUSTOMER, POLICY or CLAIM. Returns the document id. */
    public long upload(String token, final String ownerType, final long ownerId, final String fileName,
                       final String contentType, final byte[] content) {
        final Principal p = ctx.require(token, Perm.DOCUMENT_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    String owner = checkOwnerType(ownerType);
                    if (d.queryOne("SELECT id FROM " + ownerTable(owner) + " WHERE id = ?", Long.valueOf(ownerId)) == null) {
                        throw PiException.notFound("Owner record not found");
                    }
                    String type = checkContentType(contentType);
                    checkContent(type, content);
                    String name = sanitiseFileName(fileName);
                    String sha = sha256Hex(content);
                    long id = d.insert("INSERT INTO document (owner_type, owner_id, file_name, content_type, size_bytes, "
                            + "sha256, content, uploaded_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                            owner, Long.valueOf(ownerId), name, type, Integer.valueOf(content.length), sha, content,
                            p.getUsername(), ctx.clock.now());
                    ctx.audit.record(p, "DOCUMENT_UPLOAD", "document", Long.valueOf(id), "SUCCESS",
                            owner + " " + ownerId + " " + name + " " + sha);
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "DOCUMENT_UPLOAD", "document", null, e);
            throw e;
        }
    }

    /** Document metadata without the content. */
    public Row metadata(String token, long documentId) {
        Principal p = ctx.require(token, Perm.DOCUMENT_READ);
        Row r = ctx.db.queryOne(METADATA_SQL + " WHERE id = ?", Long.valueOf(documentId));
        if (r == null) {
            throw PiException.notFound("Document not found");
        }
        return r;
    }

    /** Metadata only for one owner, newest first, bounded by the configured search limit. */
    public List<Row> listForOwner(String token, String ownerType, long ownerId) {
        Principal p = ctx.require(token, Perm.DOCUMENT_READ);
        String owner = checkOwnerType(ownerType);
        return ctx.db.query(METADATA_SQL + " WHERE owner_type = ? AND owner_id = ? ORDER BY id DESC FETCH FIRST "
                + ctx.config.searchLimit() + " ROWS ONLY", owner, Long.valueOf(ownerId));
    }

    /** Returns the stored bytes and audits the download. */
    public byte[] download(String token, final long documentId) {
        final Principal p = ctx.require(token, Perm.DOCUMENT_READ);
        try {
            return ctx.db.inTransaction(new Database.Work<byte[]>() {
                public byte[] run(Database d) {
                    Row r = d.queryOne("SELECT file_name, content FROM document WHERE id = ?", Long.valueOf(documentId));
                    if (r == null) {
                        throw PiException.notFound("Document not found");
                    }
                    ctx.audit.record(p, "DOCUMENT_DOWNLOAD", "document", Long.valueOf(documentId), "SUCCESS", r.str("file_name"));
                    return r.bytes("content");
                }
            });
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "DOCUMENT_DOWNLOAD", "document", Long.valueOf(documentId), e);
            throw e;
        }
    }

    /**
     * Renders a correspondence template for a policy and stores the result. Placeholders: {{policy_no}},
     * {{customer_name}}, {{premium}} (annual premium), {{expiry}} (yyyy-MM-dd).
     */
    public long generateCorrespondence(String token, final String templateCode, final long policyId) {
        final Principal p = ctx.require(token, Perm.DOCUMENT_WRITE);
        try {
            return ctx.db.inTransaction(new Database.Work<Long>() {
                public Long run(Database d) {
                    String code = Shared.required(templateCode, "Template code", 30);
                    Row t = d.queryOne("SELECT subject, body FROM correspondence_template WHERE template_code = ?", code);
                    if (t == null) {
                        throw PiException.notFound("Correspondence template not found");
                    }
                    Row pol = d.queryOne("SELECT p.policy_no, p.annual_premium_cents, p.expiry_date, c.full_name "
                            + "FROM policy p JOIN customer c ON c.id = p.customer_id WHERE p.id = ?", Long.valueOf(policyId));
                    if (pol == null) {
                        throw PiException.notFound("Policy not found");
                    }
                    Map<String, String> values = new HashMap<String, String>();
                    values.put("policy_no", pol.str("policy_no"));
                    values.put("customer_name", pol.str("full_name"));
                    values.put("premium", Money.format(pol.lng("annual_premium_cents")));
                    values.put("expiry", Dates.format(pol.date("expiry_date")));
                    String subject = Shared.clip(render(t.str("subject"), values), 120);
                    String body = Shared.clip(render(t.str("body"), values), 2000);
                    long id = d.insert("INSERT INTO correspondence (template_code, policy_id, subject, rendered_body, created_by, "
                            + "created_at) VALUES (?, ?, ?, ?, ?, ?)", code, Long.valueOf(policyId), subject, body,
                            p.getUsername(), ctx.clock.now());
                    ctx.audit.record(p, "CORRESPONDENCE_CREATE", "correspondence", Long.valueOf(id), "SUCCESS",
                            code + " " + pol.str("policy_no"));
                    return Long.valueOf(id);
                }
            }).longValue();
        } catch (RuntimeException e) {
            ctx.auditFailure(p, "CORRESPONDENCE_CREATE", "correspondence", null, e);
            throw e;
        }
    }

    /** Correspondence rows for one policy, newest first, bounded. */
    public List<Row> correspondenceForPolicy(String token, long policyId) {
        Principal p = ctx.require(token, Perm.DOCUMENT_READ);
        return ctx.db.query("SELECT id, template_code, policy_id, subject, rendered_body, created_by, created_at "
                + "FROM correspondence WHERE policy_id = ? ORDER BY id DESC FETCH FIRST " + ctx.config.searchLimit()
                + " ROWS ONLY", Long.valueOf(policyId));
    }

    // ------------------------------------------------------------------ validation helpers

    private static String checkOwnerType(String ownerType) {
        if ("CUSTOMER".equals(ownerType) || "POLICY".equals(ownerType) || "CLAIM".equals(ownerType)) {
            return ownerType;
        }
        throw PiException.validation("Owner type must be CUSTOMER, POLICY or CLAIM");
    }

    private static String ownerTable(String ownerType) {
        if ("CUSTOMER".equals(ownerType)) {
            return "customer";
        }
        if ("POLICY".equals(ownerType)) {
            return "policy";
        }
        return "claim";
    }

    private static String checkContentType(String contentType) {
        String t = contentType == null ? null : contentType.trim();
        if (PDF.equals(t) || TEXT.equals(t) || PNG.equals(t)) {
            return t;
        }
        throw PiException.validation("Content type must be application/pdf, text/plain or image/png");
    }

    /** Size and magic-number checks. Oversize is checked against the configured maximum, capped at the column size. */
    private void checkContent(String type, byte[] content) {
        if (content == null || content.length == 0) {
            throw PiException.validation("Document content is empty");
        }
        long limit = Math.min(ctx.config.getLong("document.max_bytes"), HARD_MAX_BYTES);
        if (content.length > limit) {
            throw PiException.validation("Document is larger than the maximum of " + limit + " bytes");
        }
        if (PDF.equals(type) && !hasPrefix(content, 0x25, 0x50, 0x44, 0x46)) {
            throw PiException.validation("File content does not match the PDF format");
        }
        if (PNG.equals(type) && !hasPrefix(content, 0x89, 0x50, 0x4E, 0x47)) {
            throw PiException.validation("File content does not match the PNG format");
        }
        if (TEXT.equals(type)) {
            try {
                Charset.forName("UTF-8").newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(content));
            } catch (CharacterCodingException e) {
                throw PiException.validation("Text file is not valid UTF-8");
            }
        }
    }

    private static boolean hasPrefix(byte[] data, int... expected) {
        if (data.length < expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((data[i] & 0xff) != expected[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Keeps [A-Za-z0-9._-], replaces everything else with an underscore, strips leading dots and caps the length
     * at 200. A name that is empty after sanitising is rejected.
     */
    static String sanitiseFileName(String raw) {
        if (raw == null) {
            throw PiException.validation("File name is required");
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            sb.append(ok ? c : '_');
        }
        int start = 0;
        while (start < sb.length() && sb.charAt(start) == '.') {
            start++;
        }
        String s = sb.substring(start);
        if (s.length() > 200) {
            s = s.substring(0, 200);
        }
        if (s.length() == 0) {
            throw PiException.validation("File name has no usable characters");
        }
        return s;
    }

    static String sha256Hex(byte[] data) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (int i = 0; i < digest.length; i++) {
                sb.append(HEX.charAt((digest[i] >> 4) & 0x0f)).append(HEX.charAt(digest[i] & 0x0f));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw PiException.internal("SHA-256 is not available", e);
        }
    }

    /** Single-pass substitution so that substituted values are never rescanned for placeholders. */
    static String render(String template, Map<String, String> values) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < template.length()) {
            int start = template.indexOf("{{", i);
            int end = start < 0 ? -1 : template.indexOf("}}", start + 2);
            if (start < 0 || end < 0) {
                out.append(template.substring(i));
                break;
            }
            out.append(template, i, start);
            String value = values.get(template.substring(start + 2, end));
            if (value == null) {
                out.append(template, start, end + 2);
            } else {
                out.append(value);
            }
            i = end + 2;
        }
        return out.toString();
    }
}

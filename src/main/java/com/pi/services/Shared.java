package com.pi.services;

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Principal;

import java.util.List;

/**
 * Cross-service helpers used INSIDE an already-open transaction. None of them check permissions: the calling
 * service has done that. They exist so that services do not depend on each other.
 */
public final class Shared {

    private Shared() {
    }

    /** Creates an OPEN invoice (INV-<policyNo>-<n>) and returns its id. */
    public static long issueInvoice(Ctx ctx, Principal p, long policyId, long amountCents, java.sql.Date due) {
        if (amountCents <= 0) {
            throw PiException.validation("Invoice amount must be greater than zero");
        }
        Row pol = ctx.db.queryOne("SELECT policy_no FROM policy WHERE id = ?", Long.valueOf(policyId));
        if (pol == null) {
            throw PiException.notFound("Policy not found");
        }
        long n = ctx.db.queryLong("SELECT COUNT(*) FROM invoice WHERE policy_id = ?", Long.valueOf(policyId)) + 1;
        String no = "INV-" + pol.str("policy_no") + "-" + n;
        long id = ctx.db.insert("INSERT INTO invoice (invoice_no, policy_id, amount_cents, paid_cents, due_date, status, created_at) "
                + "VALUES (?, ?, ?, 0, ?, 'OPEN', ?)", no, Long.valueOf(policyId), Long.valueOf(amountCents), due, ctx.clock.now());
        ctx.audit.record(p, "INVOICE_ISSUE", "invoice", Long.valueOf(id), "SUCCESS", no + " " + Money.format(amountCents));
        return id;
    }

    /** Accrues the producing agent's commission on the policy's annual premium (once per policy). */
    public static void accrueCommission(Ctx ctx, Principal p, long policyId, String agentUsername) {
        Row pol = ctx.db.queryOne("SELECT annual_premium_cents FROM policy WHERE id = ?", Long.valueOf(policyId));
        if (pol == null) {
            throw PiException.notFound("Policy not found");
        }
        if (ctx.db.queryLong("SELECT COUNT(*) FROM commission WHERE policy_id = ?", Long.valueOf(policyId)) > 0) {
            return;
        }
        int bp = ctx.config.getInt("commission.rate_bp");
        long amount = Money.mulBp(pol.lng("annual_premium_cents"), bp);
        ctx.db.insert("INSERT INTO commission (policy_id, agent_username, rate_bp, amount_cents, created_at) VALUES (?, ?, ?, ?, ?)",
                Long.valueOf(policyId), agentUsername, Integer.valueOf(bp), Long.valueOf(amount), ctx.clock.now());
    }

    /**
     * Cedes the policy to the first active treaty that covers its effective date and still has capacity.
     * Ceded amount = coverage limit x treaty cession_bp. Returns the cession id or -1 when nothing applies.
     */
    public static long cedeToTreaty(Ctx ctx, Principal p, long policyId) {
        Row pol = ctx.db.queryOne("SELECT coverage_limit_cents, effective_date FROM policy WHERE id = ?", Long.valueOf(policyId));
        if (pol == null) {
            throw PiException.notFound("Policy not found");
        }
        if (ctx.db.queryLong("SELECT COUNT(*) FROM cession WHERE policy_id = ?", Long.valueOf(policyId)) > 0) {
            return -1L;
        }
        List<Row> treaties = ctx.db.query("SELECT id, capacity_cents, ceded_cents, cession_bp FROM treaty "
                + "WHERE active = 'Y' AND effective_from <= ? AND effective_to > ? ORDER BY id",
                pol.date("effective_date"), pol.date("effective_date"));
        for (Row t : treaties) {
            long ceded = Money.mulBp(pol.lng("coverage_limit_cents"), t.integer("cession_bp"));
            if (ceded > 0 && t.lng("ceded_cents") + ceded <= t.lng("capacity_cents")) {
                long id = ctx.db.insert("INSERT INTO cession (treaty_id, policy_id, ceded_cents, created_at) VALUES (?, ?, ?, ?)",
                        Long.valueOf(t.lng("id")), Long.valueOf(policyId), Long.valueOf(ceded), ctx.clock.now());
                ctx.db.update("UPDATE treaty SET ceded_cents = ceded_cents + ? WHERE id = ?",
                        Long.valueOf(ceded), Long.valueOf(t.lng("id")));
                ctx.audit.record(p, "CESSION", "policy", Long.valueOf(policyId), "SUCCESS", "ceded " + Money.format(ceded));
                return id;
            }
        }
        return -1L;
    }

    /** Releases the policy's cession (cancellation or expiry), returning the capacity to the treaty. */
    public static void releaseCession(Ctx ctx, Principal p, long policyId) {
        List<Row> rows = ctx.db.query("SELECT id, treaty_id, ceded_cents FROM cession WHERE policy_id = ?", Long.valueOf(policyId));
        for (Row c : rows) {
            ctx.db.update("UPDATE treaty SET ceded_cents = ceded_cents - ? WHERE id = ?",
                    Long.valueOf(c.lng("ceded_cents")), Long.valueOf(c.lng("treaty_id")));
            ctx.db.update("DELETE FROM cession WHERE id = ?", Long.valueOf(c.lng("id")));
            ctx.audit.record(p, "CESSION_RELEASE", "policy", Long.valueOf(policyId), "SUCCESS", "released " + Money.format(c.lng("ceded_cents")));
        }
    }

    /** Receipts posted minus refunds posted or pending, for one policy. */
    public static long netPaidCents(Database db, long policyId) {
        long receipts = db.queryLong("SELECT COALESCE(SUM(amount_cents), 0) FROM payment_txn WHERE policy_id = ? "
                + "AND txn_type = 'RECEIPT' AND status = 'POSTED'", Long.valueOf(policyId));
        long refunds = db.queryLong("SELECT COALESCE(SUM(amount_cents), 0) FROM payment_txn WHERE policy_id = ? "
                + "AND txn_type = 'REFUND' AND status IN ('POSTED', 'PENDING_APPROVAL')", Long.valueOf(policyId));
        return receipts - refunds;
    }

    /** Inserts a refund request row. Status is PENDING_APPROVAL when amount exceeds the configured threshold, else POSTED. */
    public static long insertRefund(Ctx ctx, Principal p, String txnRef, long policyId, long amountCents) {
        if (amountCents <= 0) {
            throw PiException.validation("Refund amount must be greater than zero");
        }
        long threshold = ctx.config.getLong("billing.refund.approval_threshold_cents");
        String status = amountCents > threshold ? "PENDING_APPROVAL" : "POSTED";
        long id = ctx.db.insert("INSERT INTO payment_txn (txn_ref, policy_id, invoice_id, txn_type, amount_cents, status, entered_by, "
                + "approved_by, received_date, created_at) VALUES (?, ?, NULL, 'REFUND', ?, ?, ?, NULL, ?, ?)",
                txnRef, Long.valueOf(policyId), Long.valueOf(amountCents), status, p.getUsername(),
                ctx.clock.today(), ctx.clock.now());
        ctx.audit.record(p, "REFUND_REQUEST", "payment_txn", Long.valueOf(id), "SUCCESS", Money.format(amountCents) + " " + status);
        return id;
    }

    /** Notification for one active user; ignored when the user does not exist or is inactive. */
    public static void notifyUser(Ctx ctx, String username, String message) {
        Row u = ctx.db.queryOne("SELECT username FROM app_user WHERE username = ? AND active = 'Y'", username);
        if (u != null) {
            ctx.db.update("INSERT INTO notification (username, message, read_flag, created_at) VALUES (?, ?, 'N', ?)",
                    username, clip(message, 300), ctx.clock.now());
        }
    }

    /** Notification for every active user holding the role. Returns the number notified. */
    public static int notifyRole(Ctx ctx, String roleCode, String message) {
        List<Row> users = ctx.db.query("SELECT username FROM app_user WHERE role_code = ? AND active = 'Y'", roleCode);
        for (Row u : users) {
            ctx.db.update("INSERT INTO notification (username, message, read_flag, created_at) VALUES (?, ?, 'N', ?)",
                    u.str("username"), clip(message, 300), ctx.clock.now());
        }
        return users.size();
    }

    /** Creates an OPEN task unless an OPEN task with the same title, ref type and ref id already exists. Returns id or -1. */
    public static long createTaskOnce(Ctx ctx, Principal p, String title, String roleCode, String assignedUser,
                                      java.sql.Date due, String refType, Long refId) {
        long dup = ctx.db.queryLong("SELECT COUNT(*) FROM task WHERE status = 'OPEN' AND title = ? AND ref_type = ? AND ref_id = ?",
                clip(title, 160), refType, refId);
        if (dup > 0) {
            return -1L;
        }
        return ctx.db.insert("INSERT INTO task (title, assigned_role, assigned_user, status, due_date, ref_type, ref_id, created_by, created_at) "
                + "VALUES (?, ?, ?, 'OPEN', ?, ?, ?, ?, ?)", clip(title, 160), roleCode, assignedUser, due, refType, refId,
                p.getUsername(), ctx.clock.now());
    }

    /** Unconditional escape-free clip helper for text columns. */
    public static String clip(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** Parses and validates an ISO date supplied by a caller; null/blank is rejected. */
    public static java.sql.Date date(String iso) {
        return Dates.parse(iso);
    }

    /** Trims; rejects null or empty or longer than max with a field-named message. */
    public static String required(String value, String field, int max) {
        if (value == null || value.trim().length() == 0) {
            throw PiException.validation(field + " is required");
        }
        String v = value.trim();
        if (v.length() > max) {
            throw PiException.validation(field + " must be at most " + max + " characters");
        }
        return v;
    }

    /** Optional text: null when blank, else trimmed and length-checked. */
    public static String optional(String value, String field, int max) {
        if (value == null || value.trim().length() == 0) {
            return null;
        }
        return required(value, field, max);
    }
}

package com.pi.reports;

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;
import com.pi.services.Ctx;
import com.pi.services.Shared;

import java.sql.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Read-only reports. Every method checks REPORT_READ. Row-returning reports are bounded by REPORT_ROW_LIMIT. The
 * aging and commission reports aggregate in Java, so they refuse (rather than truncate) when the source exceeds the
 * limit, because a partial total would be misleading.
 */
public final class ReportService {

    public static final int REPORT_ROW_LIMIT = 5000;

    private static final String[] POLICY_STATUSES = {"QUOTED", "REFERRED", "DECLINED", "ACTIVE", "CANCELLED", "EXPIRED", "RENEWED"};
    private static final String[] CLAIM_STATUSES = {"OPEN", "FRAUD_REVIEW", "SETTLED", "CLOSED"};

    private final Ctx ctx;

    public ReportService(Ctx ctx) {
        this.ctx = ctx;
    }

    /** Policies whose effective date lies in the optional range, ordered by policy number. */
    public List<Row> policyReport(String token, String status, String fromDate, String toDate) {
        Principal p = ctx.require(token, Perm.REPORT_READ);
        String st = optionalOneOf(status, POLICY_STATUSES, "Policy status");
        Date from = optionalDate(fromDate);
        Date to = optionalDate(toDate);
        checkRange(from, to);
        StringBuilder sql = new StringBuilder("SELECT p.policy_no, c.full_name AS customer_name, p.status, "
                + "p.coverage_limit_cents, p.annual_premium_cents, p.effective_date, p.expiry_date "
                + "FROM policy p JOIN customer c ON c.id = p.customer_id WHERE 1 = 1");
        List<Object> params = new ArrayList<Object>();
        if (st != null) {
            sql.append(" AND p.status = ?");
            params.add(st);
        }
        if (from != null) {
            sql.append(" AND p.effective_date >= ?");
            params.add(from);
        }
        if (to != null) {
            sql.append(" AND p.effective_date <= ?");
            params.add(to);
        }
        sql.append(" ORDER BY p.policy_no FETCH FIRST ").append(REPORT_ROW_LIMIT).append(" ROWS ONLY");
        return ctx.db.query(sql.toString(), params.toArray());
    }

    /** Claims whose loss date lies in the optional range, ordered by loss date then claim number. */
    public List<Row> claimsReport(String token, String status, String fromDate, String toDate) {
        Principal p = ctx.require(token, Perm.REPORT_READ);
        String st = optionalOneOf(status, CLAIM_STATUSES, "Claim status");
        Date from = optionalDate(fromDate);
        Date to = optionalDate(toDate);
        checkRange(from, to);
        StringBuilder sql = new StringBuilder("SELECT c.claim_no, p.policy_no, c.loss_date, c.cause_code AS cause, c.status, "
                + "c.reserve_cents AS reserve, c.paid_cents AS paid, c.recovery_cents AS recovery "
                + "FROM claim c JOIN policy p ON p.id = c.policy_id WHERE 1 = 1");
        List<Object> params = new ArrayList<Object>();
        if (st != null) {
            sql.append(" AND c.status = ?");
            params.add(st);
        }
        if (from != null) {
            sql.append(" AND c.loss_date >= ?");
            params.add(from);
        }
        if (to != null) {
            sql.append(" AND c.loss_date <= ?");
            params.add(to);
        }
        sql.append(" ORDER BY c.loss_date, c.claim_no FETCH FIRST ").append(REPORT_ROW_LIMIT).append(" ROWS ONLY");
        return ctx.db.query(sql.toString(), params.toArray());
    }

    /**
     * Open invoices grouped by days past due (relative to the clock's today). Always returns four buckets in order:
     * CURRENT (not yet due), 1-30, 31-60, 61+. Each has invoice_count and outstanding_cents (amount minus paid).
     */
    public List<Map<String, Object>> agingReport(String token) {
        Principal p = ctx.require(token, Perm.REPORT_READ);
        List<Row> invoices = ctx.db.query("SELECT amount_cents, paid_cents, due_date FROM invoice WHERE status = 'OPEN' "
                + "ORDER BY id FETCH FIRST " + (REPORT_ROW_LIMIT + 1) + " ROWS ONLY");
        checkAggregationSize(invoices.size(), "open invoices");
        String[] labels = {"CURRENT", "1-30", "31-60", "61+"};
        long[] counts = new long[labels.length];
        long[] amounts = new long[labels.length];
        Date today = ctx.clock.today();
        for (Row inv : invoices) {
            int daysPastDue = Dates.daysBetween(inv.date("due_date"), today);
            int bucket;
            if (daysPastDue <= 0) {
                bucket = 0;
            } else if (daysPastDue <= 30) {
                bucket = 1;
            } else if (daysPastDue <= 60) {
                bucket = 2;
            } else {
                bucket = 3;
            }
            counts[bucket]++;
            amounts[bucket] += inv.lng("amount_cents") - inv.lng("paid_cents");
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < labels.length; i++) {
            Map<String, Object> row = new HashMap<String, Object>();
            row.put("bucket", labels[i]);
            row.put("invoice_count", Long.valueOf(counts[i]));
            row.put("outstanding_cents", Long.valueOf(amounts[i]));
            out.add(row);
        }
        return out;
    }

    /**
     * Commission per producing agent, ordered by username: policy_count, commission_cents and rate_bp (the rate on
     * the agent's most recent commission row).
     */
    public List<Map<String, Object>> commissionReport(String token) {
        Principal p = ctx.require(token, Perm.REPORT_READ);
        List<Row> rows = ctx.db.query("SELECT agent_username, rate_bp, amount_cents FROM commission ORDER BY id "
                + "FETCH FIRST " + (REPORT_ROW_LIMIT + 1) + " ROWS ONLY");
        checkAggregationSize(rows.size(), "commission rows");
        TreeMap<String, long[]> totals = new TreeMap<String, long[]>();
        Map<String, Integer> rates = new HashMap<String, Integer>();
        for (Row r : rows) {
            String agent = r.str("agent_username");
            long[] t = totals.get(agent);
            if (t == null) {
                t = new long[2];
                totals.put(agent, t);
            }
            t[0]++;
            t[1] += r.lng("amount_cents");
            rates.put(agent, Integer.valueOf(r.integer("rate_bp")));
        }
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        for (Map.Entry<String, long[]> e : totals.entrySet()) {
            Map<String, Object> row = new HashMap<String, Object>();
            row.put("agent_username", e.getKey());
            row.put("policy_count", Long.valueOf(e.getValue()[0]));
            row.put("commission_cents", Long.valueOf(e.getValue()[1]));
            row.put("rate_bp", rates.get(e.getKey()));
            out.add(row);
        }
        return out;
    }

    /**
     * CSV text for POLICIES, CLAIMS, AGING or COMMISSIONS. Status and dates apply to POLICIES and CLAIMS only.
     * Money columns are plain cents-to-decimal text.
     */
    public String exportCsv(String token, String reportName, String status, String fromDate, String toDate) {
        Principal p = ctx.require(token, Perm.REPORT_READ);
        String name = reportName == null ? null : reportName.trim();
        if ("POLICIES".equals(name)) {
            List<String> headers = list("policy_no", "customer_name", "status", "coverage_limit", "premium",
                    "effective_date", "expiry_date");
            List<List<Object>> out = new ArrayList<List<Object>>();
            for (Row r : policyReport(token, status, fromDate, toDate)) {
                out.add(list(r.get("policy_no"), r.get("customer_name"), r.get("status"),
                        Money.plain(r.lng("coverage_limit_cents")), Money.plain(r.lng("annual_premium_cents")),
                        r.get("effective_date"), r.get("expiry_date")));
            }
            return Csv.toCsv(headers, out);
        }
        if ("CLAIMS".equals(name)) {
            List<String> headers = list("claim_no", "policy_no", "loss_date", "cause", "status", "reserve", "paid", "recovery");
            List<List<Object>> out = new ArrayList<List<Object>>();
            for (Row r : claimsReport(token, status, fromDate, toDate)) {
                out.add(list(r.get("claim_no"), r.get("policy_no"), r.get("loss_date"), r.get("cause"), r.get("status"),
                        Money.plain(r.lng("reserve")), Money.plain(r.lng("paid")), Money.plain(r.lng("recovery"))));
            }
            return Csv.toCsv(headers, out);
        }
        if ("AGING".equals(name)) {
            List<String> headers = list("bucket", "invoice_count", "outstanding");
            List<List<Object>> out = new ArrayList<List<Object>>();
            for (Map<String, Object> r : agingReport(token)) {
                out.add(list(r.get("bucket"), r.get("invoice_count"),
                        Money.plain(((Long) r.get("outstanding_cents")).longValue())));
            }
            return Csv.toCsv(headers, out);
        }
        if ("COMMISSIONS".equals(name)) {
            List<String> headers = list("agent_username", "policy_count", "commission", "rate_bp");
            List<List<Object>> out = new ArrayList<List<Object>>();
            for (Map<String, Object> r : commissionReport(token)) {
                out.add(list(r.get("agent_username"), r.get("policy_count"),
                        Money.plain(((Long) r.get("commission_cents")).longValue()), r.get("rate_bp")));
            }
            return Csv.toCsv(headers, out);
        }
        throw PiException.validation("Report name must be POLICIES, CLAIMS, AGING or COMMISSIONS");
    }

    // ------------------------------------------------------------------ helpers

    private static void checkAggregationSize(int fetched, String what) {
        if (fetched > REPORT_ROW_LIMIT) {
            throw PiException.state("Too many " + what + " for one report (limit " + REPORT_ROW_LIMIT + ")");
        }
    }

    private static String optionalOneOf(String value, String[] allowed, String field) {
        String v = Shared.optional(value, field, 20);
        if (v == null) {
            return null;
        }
        for (String a : allowed) {
            if (a.equals(v)) {
                return v;
            }
        }
        throw PiException.validation(field + " is not recognised");
    }

    private static Date optionalDate(String value) {
        String v = Shared.optional(value, "Date", 10);
        return v == null ? null : Shared.date(v);
    }

    private static void checkRange(Date from, Date to) {
        if (from != null && to != null && Dates.isBefore(to, from)) {
            throw PiException.validation("To date must not be before from date");
        }
    }

    private static List<String> list(String... values) {
        List<String> out = new ArrayList<String>();
        for (String v : values) {
            out.add(v);
        }
        return out;
    }

    private static List<Object> list(Object... values) {
        List<Object> out = new ArrayList<Object>();
        for (Object v : values) {
            out.add(v);
        }
        return out;
    }
}

package com.pi.jobs;

import com.pi.core.AppLog;
import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.Perm;
import com.pi.security.Principal;
import com.pi.services.ClaimService;
import com.pi.services.BillingService;
import com.pi.services.Ctx;
import com.pi.services.PolicyService;

import java.sql.Date;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Repeatable batch jobs: EXPIRATION, RENEWAL, PAYMENT, FRAUD, RESERVE. Each run writes a job_run row (RUNNING in
 * its own committed transaction, then SUCCEEDED or FAILED). Work is done per item in its own transaction so one
 * bad policy does not roll back the others; failed items are counted and named in the run message. Every job is
 * idempotent: running it twice for the same date changes nothing the second time.
 * The as-of date is the application clock's date; the CLI sets a fixed clock for historical runs.
 */
public final class JobService {

    public static final String EXPIRATION = "EXPIRATION";
    public static final String RENEWAL = "RENEWAL";
    public static final String PAYMENT = "PAYMENT";
    public static final String FRAUD = "FRAUD";
    public static final String RESERVE = "RESERVE";

    private static final List<String> NAMES = Arrays.asList(EXPIRATION, RENEWAL, PAYMENT, FRAUD, RESERVE);
    private static final long STALE_RUNNING_MS = 60L * 60L * 1000L;

    private final Ctx ctx;
    private final PolicyService policies;
    private final ClaimService claims;
    private final BillingService billing;

    public JobService(Ctx ctx, PolicyService policies, ClaimService claims, BillingService billing) {
        this.ctx = ctx;
        this.policies = policies;
        this.claims = claims;
        this.billing = billing;
    }

    /** Outcome of one run. */
    public static final class Result {
        public final long runId;
        public final String jobName;
        public final String status;
        public final int processed;
        public final int failedItems;
        public final String message;

        Result(long runId, String jobName, String status, int processed, int failedItems, String message) {
            this.runId = runId;
            this.jobName = jobName;
            this.status = status;
            this.processed = processed;
            this.failedItems = failedItems;
            this.message = message;
        }
    }

    public static List<String> jobNames() {
        return new ArrayList<String>(NAMES);
    }

    /** Runs one job as the signed-in user. Requires JOB_RUN. */
    public Result run(String token, String jobName) {
        Principal p = ctx.require(token, Perm.JOB_RUN);
        final String name = jobName == null ? "" : jobName.trim().toUpperCase();
        if (!NAMES.contains(name)) {
            throw PiException.validation("Unknown job; use one of " + NAMES);
        }
        final Date asOf = ctx.clock.today();
        final long runId = startRun(name, asOf);
        int processed = 0;
        int failed = 0;
        String message;
        String status = "SUCCEEDED";
        try {
            int[] counts = execute(p, name, asOf);
            processed = counts[0];
            failed = counts[1];
            message = describe(name, processed, failed);
            if (failed > 0) {
                status = "FAILED";
            }
        } catch (RuntimeException e) {
            status = "FAILED";
            message = Ctx.safeMessage(e);
            AppLog.error("job " + name + " run " + runId, e);
        }
        finishRun(runId, status, processed, message);
        ctx.audit.recordOutside(p, "JOB_RUN", "job", name, "FAILED".equals(status) ? "FAILURE" : "SUCCESS",
                "run " + runId + " as of " + Dates.format(asOf) + ": " + message);
        AppLog.info("job " + name, "run=" + runId + " status=" + status + " processed=" + processed + " failedItems=" + failed);
        return new Result(runId, name, status, processed, failed, message);
    }

    /**
     * Runs the given jobs in order. A job that runs and fails is recorded as FAILED and the sequence continues.
     * An unknown job name is a validation error, raised before that name's run starts, so the names after it are not run.
     */
    public List<Result> runSequence(String token, String[] names) {
        List<Result> out = new ArrayList<Result>();
        for (int i = 0; i < names.length; i++) {
            out.add(run(token, names[i]));
        }
        return out;
    }

    private int[] execute(Principal p, String name, Date asOf) {
        if (EXPIRATION.equals(name)) {
            return new int[] {policies.expireOverdue(p, asOf), 0};
        }
        if (RENEWAL.equals(name)) {
            return renewals(p, asOf);
        }
        if (PAYMENT.equals(name)) {
            return new int[] {billing.paymentReminders(p, asOf), 0};
        }
        if (FRAUD.equals(name)) {
            return new int[] {claims.screenForFraud(p, asOf), 0};
        }
        return new int[] {claims.reviewReserves(p, asOf), 0};
    }

    /** Renews every ACTIVE policy inside the renewal window, one transaction per policy. */
    private int[] renewals(Principal p, Date asOf) {
        int window = ctx.config.getInt("renewal.window_days");
        Date limit = Dates.addDays(asOf, window);
        List<Row> due = ctx.db.query("SELECT id, policy_no FROM policy WHERE status = 'ACTIVE' AND expiry_date <= ? "
                + "AND expiry_date >= ? ORDER BY id", limit, asOf);
        int done = 0;
        int failed = 0;
        for (Row r : due) {
            try {
                policies.renewPolicy(p, r.lng("id"));
                done++;
            } catch (RuntimeException e) {
                failed++;
                AppLog.warn("renewal failed", r.str("policy_no") + " " + Ctx.safeMessage(e));
            }
        }
        return new int[] {done, failed};
    }

    private static String describe(String name, int processed, int failed) {
        String what;
        if (EXPIRATION.equals(name)) {
            what = "policies expired";
        } else if (RENEWAL.equals(name)) {
            what = "policies renewed";
        } else if (PAYMENT.equals(name)) {
            what = "overdue invoices found";
        } else if (FRAUD.equals(name)) {
            what = "claims flagged for fraud review";
        } else {
            what = "reserve review tasks created";
        }
        return processed + " " + what + (failed > 0 ? "; " + failed + " item(s) failed (see log)" : "");
    }

    private long startRun(final String name, final Date asOf) {
        return ctx.db.inTransaction(new Database.Work<Long>() {
            public Long run(Database d) {
                long cutoff = ctx.clock.now().getTime() - STALE_RUNNING_MS;
                long running = d.queryLong("SELECT COUNT(*) FROM job_run WHERE job_name = ? AND status = 'RUNNING' "
                        + "AND started_at > ?", name, new java.sql.Timestamp(cutoff));
                if (running > 0) {
                    throw PiException.conflict("Job " + name + " is already running");
                }
                return Long.valueOf(d.insert("INSERT INTO job_run (job_name, as_of_date, status, processed_count, message, started_at) "
                        + "VALUES (?, ?, 'RUNNING', 0, NULL, ?)", name, asOf, ctx.clock.now()));
            }
        }).longValue();
    }

    private void finishRun(final long runId, final String status, final int processed, final String message) {
        ctx.db.inTransaction(new Database.Work<Object>() {
            public Object run(Database d) {
                d.update("UPDATE job_run SET status = ?, processed_count = ?, message = ?, finished_at = ? WHERE id = ?",
                        status, Integer.valueOf(processed), com.pi.services.Shared.clip(message, 500), ctx.clock.now(),
                        Long.valueOf(runId));
                return null;
            }
        });
    }
}

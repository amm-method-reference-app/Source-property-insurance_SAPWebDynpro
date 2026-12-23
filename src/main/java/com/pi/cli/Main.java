package com.pi.cli;

import com.pi.core.AppConfig;
import com.pi.core.AppLog;
import com.pi.core.Clock;
import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.jobs.JobService;
import com.pi.security.AuthService;
import com.pi.seed.DemoGuard;
import com.pi.seed.DemoSeeder;
import com.pi.services.AdminService;
import com.pi.services.BillingService;
import com.pi.services.ClaimService;
import com.pi.services.Ctx;
import com.pi.services.PolicyService;
import com.pi.reports.ReportService;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.List;
import java.util.Map;

/**
 * Command-line entry point for the local demo. Commands:
 * <pre>
 *   init                         create the demo database and schema (refuses an existing schema)
 *   seed  --as-of DATE           seed the empty demo database; history ends on DATE
 *   reset                        delete the demo database after typing the confirmation phrase on stdin
 *   jobs  NAME|ALL --as-of DATE  run batch jobs as admin1 (credentials read from the git-ignored file)
 *   report NAME --out FILE       export a CSV report (POLICIES, CLAIMS, AGING, COMMISSIONS)
 *   info                         system information and table counts
 * </pre>
 * Passwords are read from local/demo-credentials.txt and are never printed. Exit codes: 0 ok, 1 failure, 2 usage.
 */
public final class Main {

    private static final String RUN_AS = "admin1";

    private Main() {
    }

    public static void main(String[] args) {
        int code;
        try {
            code = run(args);
        } catch (PiException e) {
            System.err.println("FAILED [" + e.getCode() + "]: " + e.getMessage());
            code = 1;
        } catch (RuntimeException e) {
            System.err.println("FAILED: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            code = 1;
        }
        AppLog.close();
        System.exit(code);
    }

    static int run(String[] args) {
        if (args.length == 0) {
            usage();
            return 2;
        }
        File root = new File(System.getProperty("pi.root", "."));
        AppConfig cfg = AppConfig.load(root);
        AppLog.toDirectory(cfg.logDirectory());
        String cmd = args[0].toLowerCase();
        String asOf = option(args, "--as-of");
        if ("init".equals(cmd)) {
            return init(cfg);
        }
        if ("seed".equals(cmd)) {
            return seed(cfg, requireOption(args, "--as-of"));
        }
        if ("reset".equals(cmd)) {
            return reset(cfg);
        }
        if ("jobs".equals(cmd)) {
            if (args.length < 2) {
                usage();
                return 2;
            }
            return jobs(cfg, args[1], asOf);
        }
        if ("report".equals(cmd)) {
            if (args.length < 2) {
                usage();
                return 2;
            }
            return report(cfg, args[1], option(args, "--out"), option(args, "--status"), option(args, "--from"), option(args, "--to"));
        }
        if ("info".equals(cmd)) {
            return info(cfg);
        }
        usage();
        return 2;
    }

    // ------------------------------------------------------------------ commands

    private static int init(AppConfig cfg) {
        File dir = cfg.databaseDirectory();
        if (dir.exists()) {
            throw PiException.conflict("Database folder already exists; reset it first if you want a fresh demo: " + dir.getPath());
        }
        Database db = Database.open(dir, true);
        try {
            db.initSchema(cfg.schemaFile());
            System.out.println("Schema initialised at " + dir.getPath());
            System.out.println("Demo marker: " + db.demoMarker());
        } finally {
            db.close();
        }
        return 0;
    }

    private static int seed(AppConfig cfg, String asOf) {
        Database db = openExisting(cfg);
        try {
            DemoSeeder.Summary s = DemoSeeder.seed(db, cfg, asOf);
            System.out.println("Seed complete. Credentials written to: " + s.credentialsFile + " (not printed)");
            System.out.println("Accounts created: " + s.userCount);
            System.out.println("Expected rejections demonstrated: " + s.expectedRejections);
            System.out.println("Steps that were refused by the business rules and skipped: " + s.skipped.size());
            for (Map.Entry<String, Long> e : s.counts.entrySet()) {
                System.out.println(String.format("  %-70s %d", e.getKey(), e.getValue()));
            }
            return 0;
        } finally {
            db.close();
        }
    }

    private static int reset(AppConfig cfg) {
        File dir = cfg.databaseDirectory();
        if (!dir.isDirectory()) {
            System.out.println("Nothing to reset: " + dir.getPath() + " does not exist.");
            return 0;
        }
        Database db = Database.open(dir, false);
        try {
            DemoGuard.requireDemoDatabase(db);
        } finally {
            db.close();
        }
        System.out.println("Type the phrase exactly to delete the synthetic demo database at " + dir.getPath() + ":");
        System.out.println("  " + DemoGuard.RESET_PHRASE);
        String typed = readLine();
        if (!DemoGuard.RESET_PHRASE.equals(typed)) {
            throw PiException.validation("Confirmation phrase did not match; nothing was deleted");
        }
        deleteRecursive(dir);
        File creds = cfg.credentialsFile();
        if (creds.isFile() && !creds.delete()) {
            throw PiException.internal("Database deleted but the credentials file could not be removed: " + creds.getPath(), null);
        }
        System.out.println("Deleted the synthetic demo database and its credentials file.");
        return 0;
    }

    private static int jobs(AppConfig cfg, String name, String asOf) {
        if (asOf != null) {
            Dates.parse(asOf);
        }
        Database db = openExisting(cfg);
        try {
            Clock clock = asOf == null ? new Clock.Wall() : new Clock.Fixed(asOf);
            Ctx ctx = new Ctx(db, clock);
            String token = login(ctx, cfg);
            PolicyService policies = new PolicyService(ctx);
            ClaimService claims = new ClaimService(ctx);
            BillingService billing = new BillingService(ctx);
            JobService jobs = new JobService(ctx, policies, claims, billing);
            List<JobService.Result> results;
            if ("ALL".equalsIgnoreCase(name)) {
                results = jobs.runSequence(token, cfg.jobSequence());
            } else {
                results = java.util.Collections.singletonList(jobs.run(token, name));
            }
            int failed = 0;
            for (JobService.Result r : results) {
                System.out.println(r.jobName + " run=" + r.runId + " status=" + r.status + " processed=" + r.processed
                        + " failedItems=" + r.failedItems + " :: " + r.message);
                if ("FAILED".equals(r.status)) {
                    failed++;
                }
            }
            ctx.auth.logout(token);
            return failed == 0 ? 0 : 1;
        } finally {
            db.close();
        }
    }

    private static int report(AppConfig cfg, String name, String out, String status, String from, String to) {
        if (out == null) {
            throw PiException.validation("Give an output file with --out");
        }
        Database db = openExisting(cfg);
        try {
            Ctx ctx = new Ctx(db, new Clock.Wall());
            String token = login(ctx, cfg);
            String csv = new ReportService(ctx).exportCsv(token, name, status, from, to);
            writeText(new File(out), csv);
            int lines = csv.split("\r\n").length - 1;
            System.out.println("Wrote " + name.toUpperCase() + " report to " + out + " (" + lines + " data rows)");
            ctx.auth.logout(token);
            return 0;
        } finally {
            db.close();
        }
    }

    private static int info(AppConfig cfg) {
        Database db = openExisting(cfg);
        try {
            Ctx ctx = new Ctx(db, new Clock.Wall());
            String token = login(ctx, cfg);
            Map<String, String> sys = new AdminService(ctx).systemInfo(token);
            for (Map.Entry<String, String> e : sys.entrySet()) {
                System.out.println(e.getKey() + ": " + e.getValue());
            }
            String[] tables = {"app_user", "customer", "property", "policy", "claim", "invoice", "payment_txn", "task",
                "document", "audit_log", "job_run"};
            for (int i = 0; i < tables.length; i++) {
                System.out.println(String.format("  %-14s %d", tables[i], db.queryLong("SELECT COUNT(*) FROM " + tables[i])));
            }
            ctx.auth.logout(token);
            return 0;
        } finally {
            db.close();
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Database openExisting(AppConfig cfg) {
        File dir = cfg.databaseDirectory();
        if (!dir.isDirectory()) {
            throw PiException.state("No demo database at " + dir.getPath() + "; run init first");
        }
        return Database.open(dir, false);
    }

    /** Logs in as admin1 using the stored demo credential. The password is never echoed. */
    private static String login(Ctx ctx, AppConfig cfg) {
        String password = credentialFor(cfg, RUN_AS);
        AuthService.LoginResult r = ctx.auth.login(RUN_AS, password);
        return r.token;
    }

    private static String credentialFor(AppConfig cfg, String user) {
        File f = cfg.credentialsFile();
        if (!f.isFile()) {
            throw PiException.state("No credentials file; seed the demo database first");
        }
        BufferedReader in = null;
        try {
            in = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split("\t");
                if (parts.length >= 2 && parts[0].equals(user)) {
                    return parts[1];
                }
            }
        } catch (IOException e) {
            throw PiException.internal("Cannot read the credentials file", e);
        } finally {
            closeQuietly(in);
        }
        throw PiException.state("No credential for " + user + " in the credentials file");
    }

    private static String option(String[] args, String name) {
        for (int i = 0; i < args.length - 1; i++) {
            if (name.equals(args[i])) {
                return args[i + 1];
            }
        }
        return null;
    }

    private static String requireOption(String[] args, String name) {
        String v = option(args, name);
        if (v == null) {
            throw PiException.validation("Missing option " + name + " YYYY-MM-DD");
        }
        return v;
    }

    private static String readLine() {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in));
        try {
            String line = in.readLine();
            return line == null ? "" : line.trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (int i = 0; i < kids.length; i++) {
                deleteRecursive(kids[i]);
            }
        }
        if (!f.delete()) {
            throw PiException.internal("Could not delete " + f.getPath() + " (is another process using the database?)", null);
        }
    }

    private static void writeText(File f, String text) {
        Writer w = null;
        try {
            File parent = f.getAbsoluteFile().getParentFile();
            if (parent != null && !parent.isDirectory()) {
                parent.mkdirs();
            }
            w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            w.write(text);
        } catch (IOException e) {
            throw PiException.internal("Cannot write " + f.getPath(), e);
        } finally {
            closeQuietly(w);
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
                // nothing further to do for a read or write that has already finished
            }
        }
    }

    private static void usage() {
        System.err.println("Usage: init | seed --as-of YYYY-MM-DD | reset | jobs NAME|ALL [--as-of YYYY-MM-DD]"
                + " | report NAME --out FILE [--status S] [--from D] [--to D] | info");
    }
}

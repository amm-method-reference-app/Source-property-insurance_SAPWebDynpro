package com.pi.seed;

import com.pi.core.AppConfig;
import com.pi.core.Clock;
import com.pi.core.Dates;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.security.AuthService;
import com.pi.security.PasswordHasher;
import com.pi.services.AdminService;
import com.pi.services.BillingService;
import com.pi.services.ClaimService;
import com.pi.services.Ctx;
import com.pi.services.CustomerService;
import com.pi.services.DocumentService;
import com.pi.services.PolicyService;
import com.pi.services.ReinsuranceService;
import com.pi.services.UnderwritingService;
import com.pi.services.WorkflowService;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.sql.Date;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Builds the synthetic demo data set by driving the real services through the trusted boundary, so every row
 * carries the audit trail, invoices, commissions and cessions a live user would have produced. The clock is moved
 * forward in ten monthly-ish batches so policies, claims and payments have a believable history ending today.
 * Temporary passwords are generated, never printed, and written only to the git-ignored credentials file.
 * The seed refuses a database that lacks the demo marker or already holds data.
 */
public final class DemoSeeder {

    private static final String[] FIRST = {"Alder", "Briar", "Cedar", "Dahlia", "Elm", "Fern", "Gorse", "Hazel", "Iris", "Juniper",
        "Kestrel", "Laurel", "Maple", "Nettle", "Oriel", "Poppy", "Quince", "Rowan", "Sorrel", "Thistle"};
    private static final String[] LAST = {"Ashdown", "Bramley", "Croft", "Dunmore", "Eastwick", "Fairlie", "Grayling", "Holloway",
        "Ironside", "Kingsley", "Lindqvist", "Marlowe", "Northcott", "Oakhurst", "Pemberton"};
    private static final String[] TERR = {"NORTH", "CENTRAL", "COASTAL"};
    private static final String[] CONS = {"MASONRY", "FRAME", "STEEL", "MIXED"};
    private static final String[] CAUSES = {"FIRE", "WATER", "THEFT", "STORM", "FLOOD", "OTHER"};
    private static final String[][] STAFF = {
        {"sup1", "Synthetic Supervisor One", "SUPERVISOR"}, {"sup2", "Synthetic Supervisor Two", "SUPERVISOR"},
        {"uw1", "Synthetic Underwriter One", "UNDERWRITER"}, {"uw2", "Synthetic Underwriter Two", "UNDERWRITER"},
        {"adj1", "Synthetic Adjuster One", "ADJUSTER"}, {"adj2", "Synthetic Adjuster Two", "ADJUSTER"},
        {"adj3", "Synthetic Adjuster Three", "ADJUSTER"}, {"bill1", "Synthetic Billing One", "BILLING"},
        {"bill2", "Synthetic Billing Two", "BILLING"}, {"aud1", "Synthetic Auditor One", "AUDITOR"},
        {"agent1", "Synthetic Agent One", "AGENT"}, {"agent2", "Synthetic Agent Two", "AGENT"}};
    private static final String[] QUOTERS = {"uw1", "agent1", "uw2", "agent2"};
    private static final String[] BINDERS = {"uw1", "uw2", "sup2"};
    private static final String[] ADJUSTERS = {"adj1", "adj2", "adj3"};
    private static final String[] BILLERS = {"bill1", "bill2"};

    private static final int BATCHES = 10;
    private static final int CUSTOMERS_PER_BATCH = 12;
    private static final int DOUBLE_PROPERTY_CUSTOMERS = 5;
    private static final int SPAN_DAYS = 340;
    private static final int BATCH_DAYS = 34;

    private final Database db;
    private final AppConfig cfg;
    private final Clock.Fixed clock;
    private final Ctx ctx;
    private final CustomerService customers;
    private final PolicyService policies;
    private final UnderwritingService underwriting;
    private final ClaimService claims;
    private final BillingService billing;
    private final ReinsuranceService reinsurance;
    private final DocumentService documents;
    private final WorkflowService workflow;
    private final AdminService admin;
    private final Random rnd = new Random(20260101L);
    private final Map<String, String> passwords = new LinkedHashMap<String, String>();
    private final Map<String, String> tokens = new HashMap<String, String>();
    private final List<Pol> bound = new ArrayList<Pol>();
    private final List<String> skipMessages = new ArrayList<String>();
    private final List<Long> claimIds = new ArrayList<Long>();
    private int expectedRejections;
    private int customerSeq;
    private int policySeq;
    private int claimSeq;
    private Pol tripleTarget;

    /** In-memory handle on a bound policy while the seed runs. */
    private static final class Pol {
        final long id;
        final long customerId;
        long limit;
        final Date eff;
        final Date exp;
        boolean active = true;
        boolean hasClaim;

        Pol(long id, long customerId, long limit, Date eff, Date exp) {
            this.id = id;
            this.customerId = customerId;
            this.limit = limit;
            this.eff = eff;
            this.exp = exp;
        }
    }

    /** What the run produced; counts come from the database after the last step. */
    public static final class Summary {
        public final Map<String, Long> counts = new LinkedHashMap<String, Long>();
        public int expectedRejections;
        public final List<String> skipped = new ArrayList<String>();
        public int userCount;
        public String credentialsFile;
    }

    private DemoSeeder(Database db, AppConfig cfg, String asOfIso) {
        this.db = db;
        this.cfg = cfg;
        Date asOf = Dates.parse(asOfIso);
        this.clock = new Clock.Fixed(Dates.format(Dates.addDays(asOf, -SPAN_DAYS)));
        this.ctx = new Ctx(db, clock);
        this.customers = new CustomerService(ctx);
        this.policies = new PolicyService(ctx);
        this.underwriting = new UnderwritingService(ctx);
        this.claims = new ClaimService(ctx);
        this.billing = new BillingService(ctx);
        this.reinsurance = new ReinsuranceService(ctx);
        this.documents = new DocumentService(ctx);
        this.workflow = new WorkflowService(ctx);
        this.admin = new AdminService(ctx);
    }

    /** Entry point: seeds an empty labelled demo database whose history ends on asOfIso. */
    public static Summary seed(Database db, AppConfig cfg, String asOfIso) {
        DemoGuard.requireDemoDatabase(db);
        DemoGuard.requireEmpty(db);
        File creds = cfg.credentialsFile();
        if (creds.exists()) {
            throw PiException.conflict("Credentials file already exists; move it away before seeding: " + creds.getPath());
        }
        DemoSeeder s = new DemoSeeder(db, cfg, asOfIso);
        return s.run(Dates.parse(asOfIso));
    }

    private Summary run(Date asOf) {
        Date start = Dates.addDays(asOf, -SPAN_DAYS);
        String adminName = "admin1";
        String adminPassword = PasswordHasher.generatePassword();
        String salt = PasswordHasher.newSalt();
        db.insert("INSERT INTO app_user (username, display_name, role_code, password_salt, password_hash, active, "
                + "failed_attempts, must_change_password, created_at) VALUES (?, ?, 'ADMIN', ?, ?, 'Y', 0, 'Y', ?)",
                adminName, "Synthetic Administrator", salt, PasswordHasher.hash(adminPassword, salt), clock.now());
        passwords.put(adminName, adminPassword);
        tokens.put(adminName, ctx.auth.login(adminName, adminPassword).token);
        for (int i = 0; i < STAFF.length; i++) {
            AdminService.NewUser u = admin.createUser(tokens.get(adminName), STAFF[i][0], STAFF[i][1], STAFF[i][2]);
            passwords.put(u.username, u.temporaryPassword);
        }
        writeCredentials();
        relogin();
        createTreaties(start);
        for (int b = 0; b < BATCHES; b++) {
            Date day = Dates.addDays(start, b * BATCH_DAYS);
            setDay(day);
            runBatch(b, day);
        }
        setDay(asOf);
        finishUp(asOf);
        Summary sum = new Summary();
        sum.expectedRejections = expectedRejections;
        sum.skipped.addAll(skipMessages);
        sum.userCount = passwords.size();
        sum.credentialsFile = cfg.credentialsFile().getPath();
        countTables(sum);
        return sum;
    }

    // ------------------------------------------------------------------ plumbing

    private String tok(String user) {
        return tokens.get(user);
    }

    private void setDay(Date day) {
        clock.set(Dates.format(day));
        relogin();
    }

    private void relogin() {
        for (Map.Entry<String, String> e : passwords.entrySet()) {
            AuthService.LoginResult r = ctx.auth.login(e.getKey(), e.getValue());
            tokens.put(e.getKey(), r.token);
        }
    }

    private void skip(String what, RuntimeException e) {
        skipMessages.add(what + ": " + Ctx.safeMessage(e));
    }

    private void writeCredentials() {
        File f = cfg.credentialsFile();
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw PiException.state("Cannot create the folder for the credentials file");
        }
        Writer w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            w.write("# Synthetic demo accounts. Temporary passwords; every account must change its password at first login.\n");
            w.write("# This file is git-ignored. Do not copy it into documents or logs.\n");
            w.write("username\tpassword\trole\n");
            w.write("admin1\t" + passwords.get("admin1") + "\tADMIN\n");
            for (int i = 0; i < STAFF.length; i++) {
                w.write(STAFF[i][0] + "\t" + passwords.get(STAFF[i][0]) + "\t" + STAFF[i][2] + "\n");
            }
        } catch (IOException e) {
            throw PiException.internal("Cannot write the credentials file", e);
        } finally {
            if (w != null) {
                try {
                    w.close();
                } catch (IOException ignored) {
                    // the data was already flushed or the write failed above
                }
            }
        }
    }

    private static long round(long cents, long unit) {
        return (cents / unit) * unit;
    }

    // ------------------------------------------------------------------ reference data

    private void createTreaties(Date start) {
        String t = tok("admin1");
        String from = Dates.format(Dates.addDays(start, -30));
        reinsurance.createTreaty(t, "QS-A", "Synthetic Quota Share A", 800000000L, 3000, from,
                Dates.format(Dates.addDays(start, 900)));
        reinsurance.createTreaty(t, "QS-B", "Synthetic Quota Share B", 2500000000L, 2500, from,
                Dates.format(Dates.addDays(start, 900)));
        long old = reinsurance.createTreaty(t, "XL-OLD", "Synthetic Expired Excess of Loss", 500000000L, 5000,
                Dates.format(Dates.addDays(start, -800)), Dates.format(Dates.addDays(start, -100)));
        reinsurance.setTreatyActive(t, old, false);
    }

    // ------------------------------------------------------------------ one batch

    private void runBatch(int b, Date day) {
        List<long[]> props = createCustomers(b);
        List<Pol> fresh = quoteAndBind(b, day, props);
        bill(fresh, day);
        paperwork(fresh);
        if (b >= 2) {
            endorse(day);
        }
        if (b >= 1) {
            fileClaims(b, day);
        }
        if (b >= 3) {
            cancellations(b, day);
        }
        tasks(b, day);
        if (b == 4) {
            blockedQuoteDemo(day);
        }
    }

    private List<long[]> createCustomers(int b) {
        List<long[]> props = new ArrayList<long[]>();
        String[] creators = {"agent1", "agent2", "uw1"};
        for (int n = 0; n < CUSTOMERS_PER_BATCH; n++) {
            int c = customerSeq++;
            String first = FIRST[c % FIRST.length];
            String last = LAST[(c / FIRST.length + (c % FIRST.length) * 3) % LAST.length];
            String t = tok(creators[c % creators.length]);
            long cid = customers.createCustomer(t, first + " " + last,
                    (first + "." + last + "." + c).toLowerCase() + "@example.test", "555-01" + String.format("%02d", Integer.valueOf(c % 100)));
            int count = n < DOUBLE_PROPERTY_CUSTOMERS ? 2 : 1;
            for (int k = 0; k < count; k++) {
                String terr = TERR[(c + k) % TERR.length];
                String cons = CONS[(c / 3 + k) % CONS.length];
                long rc = 5000000L + 100000L * ((c * 7 + k) % 400);
                long pid = customers.addProperty(t, cid, (10 + c) + " Synthetic Row " + LAST[(c + k) % LAST.length],
                        "SY" + (1 + c % 9) + " " + (c % 9) + "AB", terr, cons, 1950 + (c * 7 + k * 13) % 70, rc,
                        "COASTAL".equals(terr) && c % 2 == 0);
                props.add(new long[] {pid, cid});
            }
        }
        return props;
    }

    private List<Pol> quoteAndBind(int b, Date day, List<long[]> props) {
        List<Pol> out = new ArrayList<Pol>();
        for (int i = 0; i < props.size(); i++) {
            int g = policySeq++;
            boolean referred = g % 25 == 7;
            // Non-referred limits stay at or below the 50,000,000-cent referral limit; every 25th quote is referred.
            long limit = referred ? 50000000L + 5000000L * (1 + g % 25) : 2000000L + 1500000L * (g % 30);
            long deductible = 50000L + (g % 5) * 25000L;
            int term = g % 7 == 0 ? 6 : (g % 23 == 0 ? 3 : 12);
            String quoter = QUOTERS[g % QUOTERS.length];
            long policyId;
            try {
                policyId = policies.quote(tok(quoter), props.get(i)[0], limit, deductible, Dates.format(day), term);
            } catch (RuntimeException e) {
                skip("quote property " + props.get(i)[0], e);
                continue;
            }
            if (referred) {
                if (!decideReferral(policyId, g)) {
                    continue;
                }
            }
            if (b == BATCHES - 1 && g % 4 == 0) {
                continue; // left QUOTED so the demo has open quotes
            }
            String binder = BINDERS[g % BINDERS.length];
            try {
                policies.bind(tok(binder), policyId);
            } catch (RuntimeException e) {
                skip("bind policy " + policyId, e);
                continue;
            }
            Pol p = new Pol(policyId, props.get(i)[1], limit, day, Dates.addMonths(day, term));
            out.add(p);
            bound.add(p);
        }
        return out;
    }

    private boolean decideReferral(long policyId, int g) {
        List<Row> open = underwriting.openReferrals(tok("sup1"));
        for (int i = 0; i < open.size(); i++) {
            if (open.get(i).lng("policy_id") == policyId) {
                boolean approve = g % 4 != 3;
                underwriting.decideReferral(tok("sup1"), open.get(i).lng("id"), approve,
                        approve ? "Approved within synthetic appetite" : "Declined: synthetic accumulation concern");
                return approve;
            }
        }
        skipMessages.add("referral not found for policy " + policyId);
        return false;
    }

    // ------------------------------------------------------------------ billing

    private void bill(List<Pol> fresh, Date day) {
        String today = Dates.format(day);
        for (int i = 0; i < fresh.size(); i++) {
            Pol p = fresh.get(i);
            String biller = tok(BILLERS[i % BILLERS.length]);
            int mode = i % 10;
            try {
                if (mode == 8) {
                    billing.createPaymentPlan(biller, p.id, 4);
                    List<Row> inv = db.query("SELECT id, amount_cents FROM invoice WHERE policy_id = ? AND status = 'OPEN' ORDER BY id",
                            Long.valueOf(p.id));
                    if (!inv.isEmpty()) {
                        billing.receipt(biller, inv.get(0).lng("id"), inv.get(0).lng("amount_cents"), today);
                    }
                    continue;
                }
                if (mode == 9) {
                    continue; // unpaid: shows up in aging and the payment reminder job
                }
                List<Row> inv = db.query("SELECT id, amount_cents, paid_cents FROM invoice WHERE policy_id = ? AND status = 'OPEN' ORDER BY id",
                        Long.valueOf(p.id));
                if (inv.isEmpty()) {
                    continue;
                }
                long amount = inv.get(0).lng("amount_cents");
                long pay = mode >= 6 ? Math.max(100L, amount / 2) : amount;
                billing.receipt(biller, inv.get(0).lng("id"), pay, today);
            } catch (RuntimeException e) {
                skip("billing policy " + p.id, e);
            }
        }
    }

    private void endorse(Date day) {
        int done = 0;
        for (int i = bound.size() - 1; i >= 0 && done < 3; i--) {
            Pol p = bound.get(i);
            if (!p.active || p.limit > 45000000L || Dates.isAfter(day, p.exp)) {
                continue;
            }
            long newLimit = round(p.limit * 11 / 10, 10000L);
            try {
                policies.endorse(tok("uw1"), p.id, "Synthetic limit increase after re-valuation", newLimit);
                p.limit = newLimit;
                done++;
            } catch (RuntimeException e) {
                skip("endorse policy " + p.id, e);
            }
        }
    }

    // ------------------------------------------------------------------ documents and correspondence

    private void paperwork(List<Pol> fresh) {
        byte[] pdf = ("%PDF-1.4\n% synthetic placeholder document\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< >>\n%%EOF\n").getBytes();
        for (int i = 0; i < fresh.size(); i++) {
            Pol p = fresh.get(i);
            try {
                if (i % 3 == 0) {
                    byte[] text = ("Synthetic declarations page for policy id " + p.id + "\nCoverage limit cents: " + p.limit + "\n").getBytes();
                    documents.upload(tok("uw1"), "POLICY", p.id, "declarations-" + p.id + ".txt", "text/plain", text);
                }
                if (i % 7 == 0) {
                    documents.upload(tok("uw2"), "POLICY", p.id, "survey-" + p.id + ".pdf", "application/pdf", pdf);
                }
                if (i % 9 == 0) {
                    documents.upload(tok("uw1"), "CUSTOMER", p.customerId, "id-check-" + p.customerId + ".txt", "text/plain",
                            ("Synthetic identity check note for customer " + p.customerId + "\n").getBytes());
                }
                if (i % 5 == 0) {
                    documents.generateCorrespondence(tok("uw1"), i % 10 == 0 ? "PAYMENT_REMINDER" : "RENEWAL_NOTICE", p.id);
                }
            } catch (RuntimeException e) {
                skip("paperwork policy " + p.id, e);
            }
        }
    }

    // ------------------------------------------------------------------ claims

    private void fileClaims(int b, Date day) {
        if (b == 5) {
            // A twelve-month policy with room for three claims, so the FRAUD job's frequency rule has a real hit.
            tripleTarget = pickEligible(Dates.addDays(day, 80));
        }
        for (int n = 0; n < 7; n++) {
            Pol p = pickEligible(day);
            if (p == null) {
                break;
            }
            claim(p, day, n);
        }
        if (tripleTarget != null && b >= 5 && b <= 7 && tripleTarget.active) {
            claim(tripleTarget, day, 2);
        }
    }

    /** A random active, unexpired policy that has started by day (excluding the fraud-frequency target). */
    private Pol pickEligible(Date day) {
        List<Pol> pool = new ArrayList<Pol>();
        for (int i = 0; i < bound.size(); i++) {
            Pol p = bound.get(i);
            if (p.active && !Dates.isAfter(p.eff, day) && !Dates.isBefore(p.exp, day) && p != tripleTarget) {
                pool.add(p);
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        return pool.get(rnd.nextInt(pool.size()));
    }

    private void claim(Pol p, Date day, int n) {
        int k = claimSeq++;
        String adj = ADJUSTERS[k % ADJUSTERS.length];
        String tAdj = tok(adj);
        int span = Math.max(0, Dates.daysBetween(p.eff, day));
        Date loss = n == 1 ? Dates.addDays(p.eff, Math.min(10, span)) : Dates.addDays(p.eff, span == 0 ? 0 : rnd.nextInt(span + 1));
        try {
            long id = claims.fileClaim(tAdj, p.id, Dates.format(loss), CAUSES[k % CAUSES.length],
                    "Synthetic " + CAUSES[k % CAUSES.length].toLowerCase() + " loss reported by policyholder");
            p.hasClaim = true;
            claimIds.add(Long.valueOf(id));
            claims.assign(tok("sup1"), id, adj);
            claims.addActivity(tAdj, id, "Initial contact made with the policyholder (synthetic note)");
            long reserve = round(p.limit * (2 + k % 9) / 100, 100L);
            claims.setReserve(tAdj, id, reserve);
            if (k % 3 == 0) {
                documents.upload(tAdj, "CLAIM", id, "photos-" + id + ".txt", "text/plain", ("Synthetic photo log for claim " + id + "\n").getBytes());
            }
            claimStage(k, id, adj, reserve);
        } catch (RuntimeException e) {
            skip("claim on policy " + p.id, e);
        }
    }

    private void claimStage(int k, long id, String adj, long reserve) {
        String tAdj = tok(adj);
        int stage = k % 10;
        if (stage <= 2) {
            return;
        }
        long first = round(reserve * 40 / 100, 100L);
        String approver = first > 500000L ? "admin1" : (k % 2 == 0 ? "sup1" : "sup2");
        long paymentId = claims.requestPayment(tAdj, id, "Synthetic Repairs Ltd " + (k % 12), first);
        if (stage <= 4) {
            return; // payment stays REQUESTED
        }
        if (stage == 9) {
            if (k % 20 == 9) {
                claims.rejectPayment(tok("sup1"), paymentId, "Rejected: payee could not be verified (synthetic)");
                claims.flagFraud(tok("sup1"), id, "Referred to special investigation (synthetic scenario)");
                if (k % 40 == 29) {
                    claims.clearFraud(tok("sup1"), id, "Investigation closed, no fraud found (synthetic)");
                }
            } else {
                claims.rejectPayment(tok("sup2"), paymentId, "Rejected: invoice does not match the loss (synthetic)");
            }
            return;
        }
        claims.approvePayment(tok(approver), paymentId);
        if (stage == 7) {
            claims.recordRecovery(tAdj, id, "Synthetic third-party insurer", round(first / 4, 100L) + 100L);
        }
        if (stage >= 7) {
            claims.settle(tAdj, id);
        }
        if (stage == 8) {
            claims.close(tAdj, id);
        }
    }

    // ------------------------------------------------------------------ cancellations

    private void cancellations(int b, Date day) {
        int done = 0;
        for (int i = 0; i < bound.size() && done < 2; i++) {
            Pol p = bound.get(i);
            if (!p.active || p.hasClaim || p == tripleTarget || Dates.daysBetween(p.eff, day) < 20 || Dates.isAfter(day, p.exp)) {
                continue;
            }
            if ((p.id + b) % 3 != 0) {
                continue;
            }
            try {
                long refund = policies.cancel(tok("uw2"), p.id, Dates.format(day));
                done++;
                boolean reinstate = (b == 6 || b == 8) && done == 1;
                if (refund > 0) {
                    List<Row> r = db.query("SELECT id FROM payment_txn WHERE policy_id = ? AND txn_type = 'REFUND' "
                            + "AND status = 'PENDING_APPROVAL' ORDER BY id", Long.valueOf(p.id));
                    if (!r.isEmpty()) {
                        long txn = r.get(r.size() - 1).lng("id");
                        if (reinstate || b == 5) {
                            billing.rejectRefund(tok("sup1"), txn);
                        } else if (done == 2 || b % 2 == 1) {
                            billing.approveRefund(tok("sup1"), txn);
                        }
                    }
                }
                if (reinstate) {
                    policies.reinstate(tok("uw2"), p.id);
                } else {
                    p.active = false;
                    documents.generateCorrespondence(tok("uw2"), "CANCELLATION_NOTICE", p.id);
                }
            } catch (RuntimeException e) {
                skip("cancel policy " + p.id, e);
            }
        }
    }

    // ------------------------------------------------------------------ tasks

    private void tasks(int b, Date day) {
        String due = Dates.format(Dates.addDays(day, 14));
        for (int n = 0; n < 4; n++) {
            int idx = claimIds.size() - 1 - n * 3;
            if (idx < 0) {
                break;
            }
            long claimId = claimIds.get(idx).longValue();
            String adj = ADJUSTERS[(b + n) % ADJUSTERS.length];
            try {
                long task = workflow.createTask(tok("sup1"), "Follow up with policyholder on claim " + claimId, "ADJUSTER", adj, due,
                        "CLAIM", Long.valueOf(claimId));
                if (n % 2 == 0) {
                    workflow.completeTask(tok(adj), task);
                }
            } catch (RuntimeException e) {
                skip("claim task " + claimId, e);
            }
        }
        for (int n = 0; n < 4 && n < bound.size(); n++) {
            Pol p = bound.get(bound.size() - 1 - n);
            try {
                long task = workflow.createTask(tok("sup2"), "Review premium collection for policy id " + p.id, "BILLING", null, due,
                        "POLICY", Long.valueOf(p.id));
                if (n == 0) {
                    workflow.completeTask(tok("bill1"), task);
                }
            } catch (RuntimeException e) {
                skip("billing task " + p.id, e);
            }
        }
    }

    // ------------------------------------------------------------------ deliberate rejections

    /** Creates a short moratorium, then shows that a quote into it is refused. Counted as an expected rejection. */
    private void blockedQuoteDemo(Date day) {
        underwriting.createMoratorium(tok("uw1"), "COASTAL", Dates.format(day), Dates.format(Dates.addDays(day, 10)),
                "Synthetic windstorm accumulation hold");
        List<Row> coastal = db.query("SELECT id FROM property WHERE territory_code = 'COASTAL' ORDER BY id FETCH FIRST 1 ROWS ONLY");
        if (!coastal.isEmpty()) {
            try {
                policies.quote(tok("uw1"), coastal.get(0).lng("id"), 20000000L, 50000L, Dates.format(day), 12);
                skipMessages.add("blocked quote was unexpectedly accepted");
            } catch (PiException e) {
                expectedRejections++;
            }
        }
    }

    private void finishUp(Date asOf) {
        // Separation of duties: a supervisor cannot approve a payment that the same supervisor requested.
        Row open = db.queryOne("SELECT id, reserve_cents, paid_cents FROM claim WHERE status = 'OPEN' AND reserve_cents - paid_cents > 20000 "
                + "ORDER BY id FETCH FIRST 1 ROWS ONLY");
        if (open != null) {
            try {
                long pay = claims.requestPayment(tok("sup1"), open.lng("id"), "Synthetic Separation Demo", 10000L);
                try {
                    claims.approvePayment(tok("sup1"), pay);
                    skipMessages.add("self-approval was unexpectedly accepted");
                } catch (PiException e) {
                    expectedRejections++;
                }
                claims.rejectPayment(tok("sup2"), pay, "Withdrawn after separation-of-duties demonstration");
            } catch (RuntimeException e) {
                skip("separation demo", e);
            }
        }
        // Authorisation at the boundary: an agent cannot bind.
        Row quoted = db.queryOne("SELECT id FROM policy WHERE status = 'QUOTED' ORDER BY id FETCH FIRST 1 ROWS ONLY");
        if (quoted != null) {
            try {
                policies.bind(tok("agent1"), quoted.lng("id"));
                skipMessages.add("agent bind was unexpectedly accepted");
            } catch (PiException e) {
                expectedRejections++;
            }
        }
        underwriting.createMoratorium(tok("uw2"), "COASTAL", Dates.format(Dates.addDays(asOf, 5)), Dates.format(Dates.addDays(asOf, 35)),
                "Synthetic upcoming windstorm season hold");
        for (int i = 0; i < ADJUSTERS.length; i++) {
            try {
                List<Row> notes = workflow.notificationsForMe(tok(ADJUSTERS[i]));
                for (int n = 0; n < notes.size(); n += 2) {
                    workflow.markRead(tok(ADJUSTERS[i]), notes.get(n).lng("id"));
                }
            } catch (RuntimeException e) {
                skip("notifications " + ADJUSTERS[i], e);
            }
        }
    }

    private static final String[] COUNTED = {"app_user", "customer", "property", "policy", "endorsement", "underwriting_referral",
        "moratorium", "claim", "claim_activity", "claim_payment", "claim_recovery", "invoice", "payment_txn", "payment_plan",
        "commission", "treaty", "cession", "document", "correspondence", "task", "notification", "audit_log"};

    private void countTables(Summary sum) {
        for (int i = 0; i < COUNTED.length; i++) {
            sum.counts.put(COUNTED[i], Long.valueOf(db.queryLong("SELECT COUNT(*) FROM " + COUNTED[i])));
        }
        long ops = 0;
        String[] opTables = {"endorsement", "underwriting_referral", "claim", "claim_activity", "claim_payment", "claim_recovery",
            "invoice", "payment_txn", "commission", "cession", "document", "correspondence", "task", "notification"};
        for (int i = 0; i < opTables.length; i++) {
            ops += sum.counts.get(opTables[i]).longValue();
        }
        sum.counts.put("operational_records (sum of related business tables, excludes audit_log)", Long.valueOf(ops));
    }
}

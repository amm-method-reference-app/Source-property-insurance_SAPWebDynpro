package com.pi.web;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without access to SAP NetWeaver, NWDS or a SAP JDK. Nothing in this file has been compiled or executed.
 * Java 6 syntax only. Contains no Web Dynpro imports, so it compiles against the back end alone.
 */

import com.pi.core.AppConfig;
import com.pi.core.AppLog;
import com.pi.core.Clock;
import com.pi.core.Money;
import com.pi.core.PiException;
import com.pi.db.Database;
import com.pi.db.Row;
import com.pi.jobs.JobService;
import com.pi.reports.ReportService;
import com.pi.security.AuthService;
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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Application gateway for the Web Dynpro layer. It owns one Ctx (database, clock, config, audit, auth) and every
 * service instance. Each public method takes the UiSession returned by login and forwards the session token to the
 * service, which performs the permission check itself. The gateway makes no authorization decisions. The menu
 * permission helper is a display convenience only.
 *
 * Errors: every service call is wrapped. A PiException becomes a UiException whose message is PiException.getMessage()
 * (the back end guarantees those are safe for end users). Any other RuntimeException becomes a generic message, so no
 * stack trace or SQL text reaches the UI.
 *
 * Deployment: the embedded Derby database location comes from db.directory in config/pi.properties under the project
 * root (AppConfig.databaseDirectory). On NetWeaver, set the project root with the JVM property pi.home (see
 * resolveProjectRoot). One gateway per server node is shared by all users, because AuthService keeps sessions in
 * memory and a second instance would not recognise existing tokens.
 */
public final class AppGateway {

    /** UI pre-check only. The back end enforces document.max_bytes (capped at the 2,000,000-byte BLOB column). */
    public static final int MAX_UPLOAD_BYTES = 2000000;

    private static AppGateway instance;

    private final Ctx ctx;
    private final AppConfig config;
    private final CustomerService customers;
    private final PolicyService policies;
    private final UnderwritingService underwriting;
    private final ClaimService claims;
    private final BillingService billing;
    private final ReinsuranceService reinsurance;
    private final DocumentService documents;
    private final WorkflowService workflow;
    private final AdminService admin;
    private final ReportService reports;
    private final JobService jobs;

    private AppGateway(Ctx ctx, AppConfig config) {
        this.ctx = ctx;
        this.config = config;
        this.customers = new CustomerService(ctx);
        this.policies = new PolicyService(ctx);
        this.underwriting = new UnderwritingService(ctx);
        this.claims = new ClaimService(ctx);
        this.billing = new BillingService(ctx);
        this.reinsurance = new ReinsuranceService(ctx);
        this.documents = new DocumentService(ctx);
        this.workflow = new WorkflowService(ctx);
        this.admin = new AdminService(ctx);
        this.reports = new ReportService(ctx);
        this.jobs = new JobService(ctx, policies, claims, billing);
    }

    /**
     * Opens the Derby database read-write-existing (create = false) at the location in config/pi.properties
     * (falls back to config/pi.properties.template) and builds the service container. Fails with PiException if the
     * database is missing; callers at startup should show that message.
     */
    public static AppGateway open(File projectRoot) {
        AppConfig config = AppConfig.load(projectRoot);
        Database db = Database.open(config.databaseDirectory(), false);
        return new AppGateway(new Ctx(db, new Clock.Wall()), config);
    }

    /** Application-wide gateway, opened on first use from resolveProjectRoot(). */
    public static synchronized AppGateway shared() {
        if (instance == null) {
            instance = open(resolveProjectRoot());
        }
        return instance;
    }

    /** Project root from the JVM property pi.home (set on the NetWeaver server node); current directory otherwise. */
    public static File resolveProjectRoot() {
        String home = System.getProperty("pi.home");
        return home == null || home.trim().length() == 0 ? new File(".") : new File(home.trim());
    }

    public void close() {
        ctx.db.close();
    }

    // ------------------------------------------------------------------ session value and errors

    /**
     * Result of login. Holds the opaque token and display data only. It never holds a password, and it is immutable.
     * Views keep it through WdSupport.loadSession and saveSession.
     */
    public static final class UiSession {
        private final String token;
        private final String username;
        private final String role;
        private final boolean mustChangePassword;

        private UiSession(String token, String username, String role, boolean mustChangePassword) {
            this.token = token;
            this.username = username;
            this.role = role;
            this.mustChangePassword = mustChangePassword;
        }

        public String getUsername() {
            return username;
        }

        public String getRole() {
            return role;
        }

        public boolean isMustChangePassword() {
            return mustChangePassword;
        }

        /** Copy after a successful self-service password change (the forced-change flag is cleared). */
        public UiSession passwordChanged() {
            return new UiSession(token, username, role, false);
        }
    }

    /** User-facing failure. The message is always safe to display; no stack trace is carried. */
    public static final class UiException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public UiException(String message) {
            super(message);
        }
    }

    private static UiException failure(RuntimeException e) {
        if (e instanceof UiException) {
            return (UiException) e;
        }
        if (e instanceof PiException) {
            return new UiException(e.getMessage());
        }
        AppLog.error("gateway", e);
        return new UiException("The operation could not be completed. Try again; if it persists, check the error log.");
    }

    private static String tok(UiSession s) {
        if (s == null) {
            throw new UiException("Please sign in first");
        }
        return s.token;
    }

    public static long toLong(String text, String label) {
        String t = text == null ? "" : text.trim();
        try {
            return Long.parseLong(t);
        } catch (NumberFormatException e) {
            throw new UiException(label + " must be a whole number");
        }
    }

    public static int toInt(String text, String label) {
        long v = toLong(text, label);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new UiException(label + " is out of range");
        }
        return (int) v;
    }

    public static Long optionalLong(String text, String label) {
        if (text == null || text.trim().length() == 0) {
            return null;
        }
        return Long.valueOf(toLong(text, label));
    }

    // ------------------------------------------------------------------ login, logout, self-service

    public UiSession login(String username, String password) {
        try {
            AuthService.LoginResult r = ctx.auth.login(username, password);
            return new UiSession(r.token, r.username, r.role, r.mustChangePassword);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    public void logout(UiSession s) {
        if (s == null) {
            return;
        }
        try {
            ctx.auth.logout(s.token);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    /** True when the token still resolves to an active, unexpired session. Sliding expiry is applied. */
    public boolean isSignedIn(UiSession s) {
        if (s == null) {
            return false;
        }
        try {
            ctx.authenticated(s.token);
            return true;
        } catch (PiException e) {
            return false;
        }
    }

    /** Connection indicator for the status bar. Reads no business data: it only checks that the database answers. */
    public boolean isDatabaseUp() {
        try {
            ctx.config.all();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Permission codes of the caller, for hiding menu entries only. Not an authorization decision: every service
     * call checks its own permission again.
     */
    public Set<String> menuPermissions(UiSession s) {
        try {
            return ctx.authenticated(tok(s)).getPermissions();
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    public void changePassword(UiSession s, String oldPassword, String newPassword) {
        try {
            ctx.auth.changePassword(tok(s), oldPassword, newPassword);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    // ------------------------------------------------------------------ customers

    public long createCustomer(UiSession s, String fullName, String email, String phone) {
        try { return customers.createCustomer(tok(s), fullName, email, phone); } catch (RuntimeException e) { throw failure(e); }
    }

    public void updateCustomer(UiSession s, long id, String fullName, String email, String phone, String status) {
        try { customers.updateCustomer(tok(s), id, fullName, email, phone, status); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> searchCustomers(UiSession s, String text) {
        try { return customers.searchCustomers(tok(s), text); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row getCustomer(UiSession s, long id) {
        try { return customers.getCustomer(tok(s), id); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> listProperties(UiSession s, long customerId) {
        try { return customers.listProperties(tok(s), customerId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long addProperty(UiSession s, long customerId, String addressLine, String postcode, String territoryCode,
                            String constructionCode, String yearBuiltText, String replacementCostText, boolean floodZone) {
        try {
            return customers.addProperty(tok(s), customerId, addressLine, postcode, territoryCode, constructionCode,
                    toInt(yearBuiltText, "Year built"), Money.parsePositive(replacementCostText), floodZone);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    public List<Row> customerHistory(UiSession s, long customerId) {
        try { return customers.customerHistory(tok(s), customerId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ policies

    public List<Row> searchPolicies(UiSession s, String status, String text) {
        try { return policies.searchPolicies(tok(s), status, text); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row findPolicyByNo(UiSession s, String policyNo) {
        try { return policies.findPolicyByNo(tok(s), policyNo); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row getPolicy(UiSession s, long id) {
        try { return policies.getPolicy(tok(s), id); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> policiesForCustomer(UiSession s, long customerId) {
        try { return policies.policiesForCustomer(tok(s), customerId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long quote(UiSession s, long propertyId, String limitText, String deductibleText, String effectiveDate,
                      String termMonthsText) {
        try {
            return policies.quote(tok(s), propertyId, Money.parsePositive(limitText), Money.parse(deductibleText),
                    effectiveDate, toInt(termMonthsText, "Term in months"));
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    public long bindPolicy(UiSession s, long policyId) {
        try { return policies.bind(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long endorse(UiSession s, long policyId, String description, String newLimitText) {
        try { return policies.endorse(tok(s), policyId, description, Money.parsePositive(newLimitText)); } catch (RuntimeException e) { throw failure(e); }
    }

    public long cancelPolicy(UiSession s, long policyId, String cancelDate) {
        try { return policies.cancel(tok(s), policyId, cancelDate); } catch (RuntimeException e) { throw failure(e); }
    }

    public void reinstatePolicy(UiSession s, long policyId) {
        try { policies.reinstate(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long renewPolicy(UiSession s, long policyId) {
        try { return policies.renew(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ underwriting

    public List<Row> openReferrals(UiSession s) {
        try { return underwriting.openReferrals(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void decideReferral(UiSession s, long referralId, boolean approve, String note) {
        try { underwriting.decideReferral(tok(s), referralId, approve, note); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> listMoratoria(UiSession s) {
        try { return underwriting.listMoratoria(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public long createMoratorium(UiSession s, String territoryCode, String startDate, String endDate, String reason) {
        try { return underwriting.createMoratorium(tok(s), territoryCode, startDate, endDate, reason); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row evaluateRisk(UiSession s, long propertyId) {
        try { return underwriting.evaluateRisk(tok(s), propertyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row worksheet(UiSession s, long policyId) {
        try { return underwriting.worksheet(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ claims

    public List<Row> searchClaims(UiSession s, String status, String text) {
        try { return claims.searchClaims(tok(s), status, text); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row getClaim(UiSession s, long claimId) {
        try { return claims.getClaim(tok(s), claimId); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> claimsForPolicy(UiSession s, long policyId) {
        try { return claims.claimsForPolicy(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long fileClaim(UiSession s, long policyId, String lossDate, String causeCode, String description) {
        try { return claims.fileClaim(tok(s), policyId, lossDate, causeCode, description); } catch (RuntimeException e) { throw failure(e); }
    }

    public void assignClaim(UiSession s, long claimId, String username) {
        try { claims.assign(tok(s), claimId, username); } catch (RuntimeException e) { throw failure(e); }
    }

    public void addClaimActivity(UiSession s, long claimId, String note) {
        try { claims.addActivity(tok(s), claimId, note); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> claimActivities(UiSession s, long claimId) {
        try { return claims.activities(tok(s), claimId); } catch (RuntimeException e) { throw failure(e); }
    }

    public void setReserve(UiSession s, long claimId, String reserveText) {
        try { claims.setReserve(tok(s), claimId, Money.parse(reserveText)); } catch (RuntimeException e) { throw failure(e); }
    }

    public long requestPayment(UiSession s, long claimId, String payee, String amountText) {
        try { return claims.requestPayment(tok(s), claimId, payee, Money.parsePositive(amountText)); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> claimPayments(UiSession s, long claimId) {
        try { return claims.payments(tok(s), claimId); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> pendingPayments(UiSession s) {
        try { return claims.pendingPayments(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void approvePayment(UiSession s, long paymentId) {
        try { claims.approvePayment(tok(s), paymentId); } catch (RuntimeException e) { throw failure(e); }
    }

    public void rejectPayment(UiSession s, long paymentId, String reason) {
        try { claims.rejectPayment(tok(s), paymentId, reason); } catch (RuntimeException e) { throw failure(e); }
    }

    public void flagFraud(UiSession s, long claimId, String note) {
        try { claims.flagFraud(tok(s), claimId, note); } catch (RuntimeException e) { throw failure(e); }
    }

    public void clearFraud(UiSession s, long claimId, String note) {
        try { claims.clearFraud(tok(s), claimId, note); } catch (RuntimeException e) { throw failure(e); }
    }

    public void recordRecovery(UiSession s, long claimId, String source, String amountText) {
        try { claims.recordRecovery(tok(s), claimId, source, Money.parsePositive(amountText)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void settleClaim(UiSession s, long claimId) {
        try { claims.settle(tok(s), claimId); } catch (RuntimeException e) { throw failure(e); }
    }

    public void closeClaim(UiSession s, long claimId) {
        try { claims.close(tok(s), claimId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ billing

    public long recordReceipt(UiSession s, long invoiceId, String amountText, String receivedDate) {
        try { return billing.receipt(tok(s), invoiceId, Money.parsePositive(amountText), receivedDate); } catch (RuntimeException e) { throw failure(e); }
    }

    public long requestRefund(UiSession s, long policyId, String amountText) {
        try { return billing.refund(tok(s), policyId, Money.parsePositive(amountText)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void approveRefund(UiSession s, long txnId) {
        try { billing.approveRefund(tok(s), txnId); } catch (RuntimeException e) { throw failure(e); }
    }

    public void rejectRefund(UiSession s, long txnId) {
        try { billing.rejectRefund(tok(s), txnId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long createPaymentPlan(UiSession s, long policyId, String installmentsText) {
        try { return billing.createPaymentPlan(tok(s), policyId, toInt(installmentsText, "Installments")); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row balance(UiSession s, long policyId) {
        try { return billing.balance(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> openInvoices(UiSession s) {
        try { return billing.openInvoices(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> transactions(UiSession s, long policyId) {
        try { return billing.transactions(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ reinsurance

    public List<Row> listTreaties(UiSession s) {
        try { return reinsurance.listTreaties(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public long createTreaty(UiSession s, String treatyCode, String name, String capacityText, String cessionBpText,
                             String effectiveFrom, String effectiveTo) {
        try {
            return reinsurance.createTreaty(tok(s), treatyCode, name, Money.parsePositive(capacityText),
                    toInt(cessionBpText, "Cession (basis points)"), effectiveFrom, effectiveTo);
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    public void setTreatyActive(UiSession s, long treatyId, boolean active) {
        try { reinsurance.setTreatyActive(tok(s), treatyId, active); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> cessionsForTreaty(UiSession s, long treatyId) {
        try { return reinsurance.cessionsForTreaty(tok(s), treatyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row treatyUtilisation(UiSession s, long treatyId) {
        try { return reinsurance.utilisation(tok(s), treatyId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ documents

    /** Pre-checks the size for a friendly message; the back end checks type, magic number and configured maximum. */
    public long uploadDocument(UiSession s, String ownerType, long ownerId, String fileName, String contentType, byte[] content) {
        if (content == null || content.length == 0) {
            throw new UiException("Choose a file to upload");
        }
        if (content.length > MAX_UPLOAD_BYTES) {
            throw new UiException("File is larger than the 2,000,000 byte limit");
        }
        try { return documents.upload(tok(s), ownerType, ownerId, fileName, contentType, content); } catch (RuntimeException e) { throw failure(e); }
    }

    public Row documentMetadata(UiSession s, long documentId) {
        try { return documents.metadata(tok(s), documentId); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> documentsForOwner(UiSession s, String ownerType, long ownerId) {
        try { return documents.listForOwner(tok(s), ownerType, ownerId); } catch (RuntimeException e) { throw failure(e); }
    }

    public byte[] downloadDocument(UiSession s, long documentId) {
        try { return documents.download(tok(s), documentId); } catch (RuntimeException e) { throw failure(e); }
    }

    public long generateCorrespondence(UiSession s, String templateCode, long policyId) {
        try { return documents.generateCorrespondence(tok(s), templateCode, policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> correspondenceForPolicy(UiSession s, long policyId) {
        try { return documents.correspondenceForPolicy(tok(s), policyId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ workflow

    public long createTask(UiSession s, String title, String assignedRole, String assignedUser, String dueDate,
                           String refType, String refIdText) {
        try {
            return workflow.createTask(tok(s), title, assignedRole, assignedUser, dueDate, refType,
                    optionalLong(refIdText, "Reference id"));
        } catch (RuntimeException e) {
            throw failure(e);
        }
    }

    public void completeTask(UiSession s, long taskId) {
        try { workflow.completeTask(tok(s), taskId); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> openTasks(UiSession s) {
        try { return workflow.openTasks(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> notificationsForMe(UiSession s) {
        try { return workflow.notificationsForMe(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void markNotificationRead(UiSession s, long notificationId) {
        try { workflow.markRead(tok(s), notificationId); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ reports

    public List<Row> policyReport(UiSession s, String status, String fromDate, String toDate) {
        try { return reports.policyReport(tok(s), status, fromDate, toDate); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> claimsReport(UiSession s, String status, String fromDate, String toDate) {
        try { return reports.claimsReport(tok(s), status, fromDate, toDate); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Map<String, Object>> agingReport(UiSession s) {
        try { return reports.agingReport(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Map<String, Object>> commissionReport(UiSession s) {
        try { return reports.commissionReport(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public String exportCsv(UiSession s, String reportName, String status, String fromDate, String toDate) {
        try { return reports.exportCsv(tok(s), reportName, status, fromDate, toDate); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ administration

    /** The returned temporaryPassword is shown to the administrator once by the view and is never stored or logged. */
    public AdminService.NewUser createUser(UiSession s, String username, String displayName, String roleCode) {
        try { return admin.createUser(tok(s), username, displayName, roleCode); } catch (RuntimeException e) { throw failure(e); }
    }

    public void setUserActive(UiSession s, String username, boolean active) {
        try { admin.setActive(tok(s), username, active); } catch (RuntimeException e) { throw failure(e); }
    }

    /** Returns the generated temporary password. The view shows it once and does not keep it. */
    public String resetPassword(UiSession s, String username) {
        try { return admin.resetPassword(tok(s), username); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> listUsers(UiSession s) {
        try { return admin.listUsers(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> listRoles(UiSession s) {
        try { return admin.listRoles(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void updateSetting(UiSession s, String key, String value) {
        try { admin.updateSetting(tok(s), key, value); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> ratingFactors(UiSession s) {
        try { return admin.ratingFactors(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public void setBaseRate(UiSession s, String territoryCode, String constructionCode, String rateBpText) {
        try { admin.setBaseRate(tok(s), territoryCode, constructionCode, toInt(rateBpText, "Base rate (basis points)")); } catch (RuntimeException e) { throw failure(e); }
    }

    public Map<String, String> systemInfo(UiSession s) {
        try { return admin.systemInfo(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> jobHistory(UiSession s, String maxRowsText) {
        try { return admin.jobHistory(tok(s), toInt(maxRowsText, "Rows")); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> auditSearch(UiSession s, String actor, String entity, String outcome) {
        try { return admin.auditSearch(tok(s), actor, entity, outcome); } catch (RuntimeException e) { throw failure(e); }
    }

    public List<Row> errorLog(UiSession s) {
        try { return admin.errorLog(tok(s)); } catch (RuntimeException e) { throw failure(e); }
    }

    // ------------------------------------------------------------------ operations (batch jobs)

    public static List<String> jobNames() {
        return JobService.jobNames();
    }

    public JobService.Result runJob(UiSession s, String jobName) {
        try { return jobs.run(tok(s), jobName); } catch (RuntimeException e) { throw failure(e); }
    }

    /** Runs the configured jobs.sequence order (pi.properties, default EXPIRATION,RENEWAL,PAYMENT,FRAUD,RESERVE). */
    public List<JobService.Result> runJobSequence(UiSession s) {
        try { return jobs.runSequence(tok(s), config.jobSequence()); } catch (RuntimeException e) { throw failure(e); }
    }
}

package com.pi.security;

/** Permission codes; they match permission_def rows in db/schema.sql. */
public final class Perm {

    public static final String CUSTOMER_READ = "CUSTOMER_READ";
    public static final String CUSTOMER_WRITE = "CUSTOMER_WRITE";
    public static final String POLICY_READ = "POLICY_READ";
    public static final String POLICY_WRITE = "POLICY_WRITE";
    public static final String POLICY_BIND = "POLICY_BIND";
    public static final String UNDERWRITE = "UNDERWRITE";
    public static final String CLAIM_READ = "CLAIM_READ";
    public static final String CLAIM_WRITE = "CLAIM_WRITE";
    public static final String CLAIM_PAY_APPROVE = "CLAIM_PAY_APPROVE";
    public static final String CLAIM_FRAUD = "CLAIM_FRAUD";
    public static final String BILLING_READ = "BILLING_READ";
    public static final String BILLING_WRITE = "BILLING_WRITE";
    public static final String REFUND_APPROVE = "REFUND_APPROVE";
    public static final String REINSURANCE_WRITE = "REINSURANCE_WRITE";
    public static final String DOCUMENT_READ = "DOCUMENT_READ";
    public static final String DOCUMENT_WRITE = "DOCUMENT_WRITE";
    public static final String WORKFLOW_WRITE = "WORKFLOW_WRITE";
    public static final String REPORT_READ = "REPORT_READ";
    public static final String AUDIT_READ = "AUDIT_READ";
    public static final String ADMIN_USERS = "ADMIN_USERS";
    public static final String ADMIN_CONFIG = "ADMIN_CONFIG";
    public static final String JOB_RUN = "JOB_RUN";
    public static final String SYSTEM_INFO = "SYSTEM_INFO";

    private Perm() {
    }
}

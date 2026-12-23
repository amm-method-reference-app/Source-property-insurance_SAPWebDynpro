package com.pi.wd.billing;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateBillingView, wdGetBillingController and the IWDCustomEvent action signature: UNVERIFIED WD4J API: confirm in NWDS.
 *
 * Billing: receipts, refunds with approval, payment plans, balances, open invoices, transactions. The back end checks
 * BILLING_READ, BILLING_WRITE and REFUND_APPROVE on each call. A refund requested by a user cannot be approved by the
 * same user; that rule is enforced by the back end, not here.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class BillingView {

    private static final String RECEIPT = "Receipt";
    private static final String REFUND = "Refund";
    private static final String PLAN = "PaymentPlan";
    private static final String POLICY = "Policy";
    private static final String BALANCE = "Balance";
    private static final String INVOICES = "OpenInvoices";
    private static final String TXNS = "Transactions";
    private static final String REFUND_TXN = "RefundTxn";

    private static final String[] INVOICE_COLS = {"id", "invoice_no", "policy_no", "amount_cents", "paid_cents",
            "due_date", "status"};
    private static final String[] TXN_COLS = {"id", "txn_ref", "txn_type", "amount_cents", "status", "entered_by",
            "approved_by", "received_date", "created_at"};

    private final IPrivateBillingView wdThis;
    private ViewSupport ui;

    public BillingView(IPrivateBillingView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetBillingController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    public void onActionLoadOpenInvoices(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().openInvoices(s);
                ui.rows(INVOICES, rows, INVOICE_COLS);
                ui.info(rows.size() + " open invoice(s)");
            }
        });
    }

    /** Receipt against the selected invoice. Date yyyy-MM-dd. */
    public void onActionReceipt(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long invoiceId = ui.selectedId(INVOICES, "id", "invoice");
                long txnId = ui.gw().recordReceipt(s, invoiceId, ui.text(RECEIPT, "Amount"), ui.text(RECEIPT, "ReceivedDate"));
                ui.clearInputs(RECEIPT, new String[] {"Amount", "ReceivedDate"});
                ui.info("Receipt " + txnId + " posted");
            }
        });
    }

    /** Loads balance and transactions for the policy in Policy.Id. */
    public void onActionLoadBalance(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long policyId = ui.id(POLICY, "Id", "Policy");
                loadPolicyFinance(s, policyId);
            }
        });
    }

    /** Requests a refund. It stays PENDING_APPROVAL until a second user approves it. */
    public void onActionRequestRefund(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long policyId = ui.id(POLICY, "Id", "Policy");
                long txnId = ui.gw().requestRefund(s, policyId, ui.text(REFUND, "Amount"));
                ui.clearInputs(REFUND, new String[] {"Amount"});
                loadPolicyFinance(s, policyId);
                ui.info("Refund " + txnId + " requested; it needs approval");
            }
        });
    }

    public void onActionApproveRefund(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long txn = ui.selectedId(TXNS, "id", "transaction");
                ui.gw().approveRefund(s, txn);
                loadPolicyFinance(s, ui.id(POLICY, "Id", "Policy"));
                ui.info("Refund approved");
            }
        });
    }

    public void onActionRejectRefund(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long txn = ui.selectedId(TXNS, "id", "transaction");
                ui.gw().rejectRefund(s, txn);
                loadPolicyFinance(s, ui.id(POLICY, "Id", "Policy"));
                ui.info("Refund rejected");
            }
        });
    }

    /** Installments between 2 and 12. The back end rejects a plan when invoices are already part paid. */
    public void onActionCreatePlan(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long policyId = ui.id(POLICY, "Id", "Policy");
                long planId = ui.gw().createPaymentPlan(s, policyId, ui.text(PLAN, "Installments"));
                loadPolicyFinance(s, policyId);
                ui.info("Payment plan " + planId + " created");
            }
        });
    }

    private void loadPolicyFinance(AppGateway.UiSession s, long policyId) {
        ui.pairs(BALANCE, ui.gw().balance(s, policyId));
        ui.rows(TXNS, ui.gw().transactions(s, policyId), TXN_COLS);
    }
}

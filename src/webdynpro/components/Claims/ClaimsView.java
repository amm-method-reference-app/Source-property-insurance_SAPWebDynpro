package com.pi.wd.claims;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateClaimsView, wdGetClaimsController and the IWDCustomEvent action signature: UNVERIFIED WD4J API: confirm in NWDS.
 *
 * Claims: search, file FNOL, assign, activity, reserve, payment request and approval, fraud flag and clear, recovery,
 * settle, close, and the pending payments list. The back end checks CLAIM_READ, CLAIM_WRITE, CLAIM_PAY_APPROVE and
 * CLAIM_FRAUD on each call. Menu visibility in the Shell is a convenience only.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class ClaimsView {

    private static final String SEARCH = "Search";
    private static final String CLAIMS = "Claims";
    private static final String FNOL = "Fnol";
    private static final String ASSIGN = "Assign";
    private static final String ACTIVITY_NOTE = "ActivityNote";
    private static final String ACTIVITIES = "Activities";
    private static final String RESERVE = "Reserve";
    private static final String PAYMENT = "PaymentRequest";
    private static final String PAYMENTS = "Payments";
    private static final String PENDING = "PendingPayments";
    private static final String FRAUD_NOTE = "FraudNote";
    private static final String RECOVERY = "Recovery";
    private static final String DETAIL = "Detail";

    private static final String[] CLAIM_COLS = {"id", "claim_no", "policy_no", "loss_date", "cause_code", "status",
            "reserve_cents", "paid_cents", "recovery_cents", "assigned_to"};
    private static final String[] ACTIVITY_COLS = {"id", "activity_type", "note", "actor", "created_at"};
    private static final String[] PAYMENT_COLS = {"id", "payee", "amount_cents", "status", "requested_by",
            "approved_by", "created_at", "paid_at"};
    private static final String[] PENDING_COLS = {"id", "claim_no", "payee", "amount_cents", "requested_by", "created_at"};

    private final IPrivateClaimsView wdThis;
    private ViewSupport ui;

    public ClaimsView(IPrivateClaimsView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetClaimsController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    /** Status (blank for all) and text (claim number, policy number, description). */
    public void onActionSearch(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().searchClaims(s, ui.text(SEARCH, "Status"), ui.text(SEARCH, "Text"));
                ui.rows(CLAIMS, rows, CLAIM_COLS);
                ui.info(rows.size() + " claim(s) found");
            }
        });
    }

    /** Selected claim: detail, activity log and payments. */
    public void onActionOpen(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                loadClaim(s, ui.selectedId(CLAIMS, "id", "claim"));
            }
        });
    }

    /** First notice of loss against a policy. Date is yyyy-MM-dd. */
    public void onActionFileFnol(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long claimId = ui.gw().fileClaim(s, ui.id(FNOL, "PolicyId", "Policy"), ui.text(FNOL, "LossDate"),
                        ui.text(FNOL, "CauseCode"), ui.text(FNOL, "Description"));
                ui.clearInputs(FNOL, new String[] {"PolicyId", "LossDate", "CauseCode", "Description"});
                loadClaim(s, claimId);
                ui.info("Claim " + claimId + " filed");
            }
        });
    }

    public void onActionAssign(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().assignClaim(s, id, ui.text(ASSIGN, "Username"));
                loadClaim(s, id);
                ui.info("Claim assigned");
            }
        });
    }

    public void onActionAddActivity(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().addClaimActivity(s, id, ui.text(ACTIVITY_NOTE, "Note"));
                ui.clearInputs(ACTIVITY_NOTE, new String[] {"Note"});
                ui.rows(ACTIVITIES, ui.gw().claimActivities(s, id), ACTIVITY_COLS);
                ui.info("Activity recorded");
            }
        });
    }

    /** Sets the outstanding reserve. Amount in currency units such as 1234.56. */
    public void onActionSetReserve(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().setReserve(s, id, ui.text(RESERVE, "Amount"));
                loadClaim(s, id);
                ui.info("Reserve updated");
            }
        });
    }

    public void onActionRequestPayment(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                long paymentId = ui.gw().requestPayment(s, id, ui.text(PAYMENT, "Payee"), ui.text(PAYMENT, "Amount"));
                ui.clearInputs(PAYMENT, new String[] {"Payee", "Amount"});
                loadClaim(s, id);
                ui.info("Payment request " + paymentId + " created; a second user must approve it");
            }
        });
    }

    /** Approves the payment selected in the Payments table (not the pending list). */
    public void onActionApprovePayment(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long paymentId = ui.selectedId(PAYMENTS, "id", "payment");
                ui.gw().approvePayment(s, paymentId);
                refreshPending(s);
                ui.info("Payment approved");
            }
        });
    }

    public void onActionRejectPayment(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long paymentId = ui.selectedId(PAYMENTS, "id", "payment");
                ui.gw().rejectPayment(s, paymentId, ui.text(PAYMENT, "Reason"));
                refreshPending(s);
                ui.info("Payment rejected");
            }
        });
    }

    /** Pending payments across all claims (approver view). */
    public void onActionPendingPayments(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                refreshPending(s);
            }
        });
    }

    public void onActionFlagFraud(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().flagFraud(s, id, ui.text(FRAUD_NOTE, "Note"));
                loadClaim(s, id);
                ui.info("Claim flagged for fraud review");
            }
        });
    }

    public void onActionClearFraud(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().clearFraud(s, id, ui.text(FRAUD_NOTE, "Note"));
                loadClaim(s, id);
                ui.info("Fraud flag cleared");
            }
        });
    }

    public void onActionRecovery(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().recordRecovery(s, id, ui.text(RECOVERY, "Source"), ui.text(RECOVERY, "Amount"));
                ui.clearInputs(RECOVERY, new String[] {"Source", "Amount"});
                loadClaim(s, id);
                ui.info("Recovery recorded");
            }
        });
    }

    public void onActionSettle(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().settleClaim(s, id);
                loadClaim(s, id);
                ui.info("Claim settled");
            }
        });
    }

    public void onActionClose(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(CLAIMS, "id", "claim");
                ui.gw().closeClaim(s, id);
                loadClaim(s, id);
                ui.info("Claim closed");
            }
        });
    }

    private void loadClaim(AppGateway.UiSession s, long claimId) {
        ui.pairs(DETAIL, ui.gw().getClaim(s, claimId));
        ui.rows(ACTIVITIES, ui.gw().claimActivities(s, claimId), ACTIVITY_COLS);
        ui.rows(PAYMENTS, ui.gw().claimPayments(s, claimId), PAYMENT_COLS);
    }

    private void refreshPending(AppGateway.UiSession s) {
        ui.rows(PENDING, ui.gw().pendingPayments(s), PENDING_COLS);
    }
}

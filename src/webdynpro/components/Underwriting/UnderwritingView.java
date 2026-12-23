package com.pi.wd.underwriting;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateUnderwritingView, wdGetUnderwritingController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Underwriting: open referrals with approve and decline, moratoria list and create, risk evaluation and worksheet.
 * The back end checks UNDERWRITE (referrals and moratoria) and POLICY_READ (evaluation, worksheet, moratoria list).
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class UnderwritingView {

    private static final String REFERRALS = "Referrals";
    private static final String DECISION = "Decision";
    private static final String MORATORIUM_LIST = "Moratoria";
    private static final String NEW_MORATORIUM = "NewMoratorium";
    private static final String RISK = "Risk";
    private static final String WORKSHEET = "Worksheet";

    private static final String[] REFERRAL_COLS = {"id", "policy_no", "coverage_limit_cents", "reason", "status", "created_at"};
    private static final String[] MORATORIUM_COLS = {"id", "territory_code", "start_date", "end_date", "reason", "created_by"};
    private static final String[] NEW_MORATORIUM_FIELDS = {"Territory", "StartDate", "EndDate", "Reason"};

    private final IPrivateUnderwritingView wdThis;
    private ViewSupport ui;

    public UnderwritingView(IPrivateUnderwritingView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetUnderwritingController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    public void onActionLoadReferrals(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().openReferrals(s);
                ui.rows(REFERRALS, rows, REFERRAL_COLS);
                ui.info(rows.size() + " open referral(s)");
            }
        });
    }

    /** Approve or decline the selected referral. The note is required by the reviewer (kept in the audit trail). */
    public void onActionApprove(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                decide(s, true);
            }
        });
    }

    public void onActionDecline(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                decide(s, false);
            }
        });
    }

    private void decide(AppGateway.UiSession s, boolean approve) {
        long id = ui.selectedId(REFERRALS, "id", "referral");
        ui.gw().decideReferral(s, id, approve, ui.text(DECISION, "Note"));
        ui.clearInputs(DECISION, new String[] {"Note"});
        ui.rows(REFERRALS, ui.gw().openReferrals(s), REFERRAL_COLS);
        ui.info(approve ? "Referral approved" : "Referral declined");
    }

    public void onActionLoadMoratoria(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.rows(MORATORIUM_LIST, ui.gw().listMoratoria(s), MORATORIUM_COLS);
            }
        });
    }

    /** Dates are yyyy-MM-dd. A moratorium blocks new business in the territory for the period. */
    public void onActionCreateMoratorium(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.gw().createMoratorium(s, ui.text(NEW_MORATORIUM, "Territory"), ui.text(NEW_MORATORIUM, "StartDate"),
                        ui.text(NEW_MORATORIUM, "EndDate"), ui.text(NEW_MORATORIUM, "Reason"));
                ui.clearInputs(NEW_MORATORIUM, NEW_MORATORIUM_FIELDS);
                ui.rows(MORATORIUM_LIST, ui.gw().listMoratoria(s), MORATORIUM_COLS);
                ui.info("Moratorium " + id + " created");
            }
        });
    }

    /** Risk evaluation of a property: rate factors and the claims count of the last five years (read only). */
    public void onActionEvaluateRisk(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.pairs(RISK, ui.gw().evaluateRisk(s, ui.id(RISK, "PropertyId", "Property")));
            }
        });
    }

    /** Worksheet for a policy: stored premium next to the re-rated premium, with the referral limit check. */
    public void onActionWorksheet(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.pairs(WORKSHEET, ui.gw().worksheet(s, ui.id(WORKSHEET, "PolicyId", "Policy")));
            }
        });
    }
}

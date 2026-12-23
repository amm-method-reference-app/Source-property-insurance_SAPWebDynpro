package com.pi.wd.policies;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivatePoliciesView, wdGetPoliciesController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Policies: search, quote, bind, endorse, cancel, reinstate, renew and policy detail. The back end checks POLICY_READ,
 * POLICY_WRITE and POLICY_BIND on each call. Menu entries in the Shell are a convenience only.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.pi.web.WdAdapter;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class PoliciesView {

    private static final String SEARCH = "Search";
    private static final String LIST = "Policies";
    private static final String QUOTE = "Quote";
    private static final String ENDORSE = "Endorse";
    private static final String CANCEL = "Cancel";
    private static final String DETAIL = "Detail";

    private static final String[] LIST_COLS = {"id", "policy_no", "customer_name", "status", "coverage_limit_cents",
            "annual_premium_cents", "effective_date", "expiry_date"};

    private final IPrivatePoliciesView wdThis;
    private ViewSupport ui;

    public PoliciesView(IPrivatePoliciesView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetPoliciesController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    /** Status is optional (blank for all); text matches policy number and customer name. */
    public void onActionSearch(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().searchPolicies(s, ui.text(SEARCH, "Status"), ui.text(SEARCH, "Text"));
                ui.rows(LIST, rows, LIST_COLS);
                ui.info(rows.size() + " policy(ies) found");
            }
        });
    }

    /** Loads the lead-selected policy's detail. Pairs view: Name and Value. */
    public void onActionDetail(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "policy");
                ui.pairs(DETAIL, ui.gw().getPolicy(s, id));
            }
        });
    }

    /** Quote on a property: limit, deductible, effective date and term. The back end prices it and stores a QUOTED policy. */
    public void onActionQuote(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long quoteId = ui.gw().quote(s, ui.id(QUOTE, "PropertyId", "Property"), ui.text(QUOTE, "Limit"),
                        ui.text(QUOTE, "Deductible"), ui.text(QUOTE, "EffectiveDate"), ui.text(QUOTE, "TermMonths"));
                ui.pairs(DETAIL, ui.gw().getPolicy(s, quoteId));
                ui.info("Quote created as policy " + quoteId + "; review it before binding");
            }
        });
    }

    /** Binds the selected quote. The back end checks the referral limit and the moratoria; a referral is raised if needed. */
    public void onActionBind(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "policy");
                ui.gw().bindPolicy(s, id);
                ui.pairs(DETAIL, ui.gw().getPolicy(s, id));
                ui.info("Policy bind request processed");
            }
        });
    }

    public void onActionEndorse(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "policy");
                long endorsementId = ui.gw().endorse(s, id, ui.text(ENDORSE, "Description"), ui.text(ENDORSE, "NewLimit"));
                ui.clearInputs(ENDORSE, new String[] {"Description", "NewLimit"});
                ui.info("Endorsement " + endorsementId + " recorded");
            }
        });
    }

    /** Cancellation date is optional; the back end applies the default when blank. */
    public void onActionCancel(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "policy");
                ui.gw().cancelPolicy(s, id, ui.text(CANCEL, "CancelDate"));
                ui.pairs(DETAIL, ui.gw().getPolicy(s, id));
                ui.info("Policy cancelled");
            }
        });
    }

    public void onActionReinstate(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "policy");
                ui.gw().reinstatePolicy(s, id);
                ui.pairs(DETAIL, ui.gw().getPolicy(s, id));
                ui.info("Policy reinstated");
            }
        });
    }

    /** Renews a policy inside the renewal window; the back end creates the renewal policy. */
    public void onActionRenew(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.selectedId(LIST, "id", "policy");
                long renewalId = ui.gw().renewPolicy(s, id);
                ui.pairs(DETAIL, ui.gw().getPolicy(s, renewalId));
                ui.info("Renewal created as policy " + renewalId);
            }
        });
    }
}

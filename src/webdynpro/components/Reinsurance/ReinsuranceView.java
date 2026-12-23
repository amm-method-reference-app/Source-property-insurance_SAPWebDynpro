package com.pi.wd.reinsurance;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateReinsuranceView, wdGetReinsuranceController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Reinsurance: treaties list, create, activate and deactivate, cessions, utilisation. The back end checks
 * REPORT_READ for reads and REINSURANCE_WRITE for changes.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class ReinsuranceView {

    private static final String TREATIES = "Treaties";
    private static final String NEW_TREATY = "NewTreaty";
    private static final String CESSIONS = "Cessions";
    private static final String UTILISATION = "Utilisation";

    private static final String[] TREATY_COLS = {"id", "treaty_code", "name", "capacity_cents", "ceded_cents",
            "remaining_cents", "utilisation_bp", "cession_bp", "effective_from", "effective_to", "active"};
    private static final String[] CESSION_COLS = {"id", "policy_no", "ceded_cents", "created_at"};
    private static final String[] NEW_TREATY_FIELDS = {"Code", "Name", "Capacity", "CessionBp", "EffectiveFrom", "EffectiveTo"};

    private final IPrivateReinsuranceView wdThis;
    private ViewSupport ui;

    public ReinsuranceView(IPrivateReinsuranceView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetReinsuranceController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    public void onActionLoadTreaties(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                refresh(s);
            }
        });
    }

    /** Capacity in currency units. CessionBp is the cession share in basis points. Dates are yyyy-MM-dd. */
    public void onActionCreateTreaty(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.gw().createTreaty(s, ui.text(NEW_TREATY, "Code"), ui.text(NEW_TREATY, "Name"),
                        ui.text(NEW_TREATY, "Capacity"), ui.text(NEW_TREATY, "CessionBp"),
                        ui.text(NEW_TREATY, "EffectiveFrom"), ui.text(NEW_TREATY, "EffectiveTo"));
                ui.clearInputs(NEW_TREATY, NEW_TREATY_FIELDS);
                refresh(s);
                ui.info("Treaty " + id + " created");
            }
        });
    }

    public void onActionActivate(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.gw().setTreatyActive(s, ui.selectedId(TREATIES, "id", "treaty"), true);
                refresh(s);
                ui.info("Treaty activated");
            }
        });
    }

    public void onActionDeactivate(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.gw().setTreatyActive(s, ui.selectedId(TREATIES, "id", "treaty"), false);
                refresh(s);
                ui.info("Treaty deactivated");
            }
        });
    }

    /** Cessions and utilisation of the selected treaty. */
    public void onActionShowCessions(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long treatyId = ui.selectedId(TREATIES, "id", "treaty");
                ui.rows(CESSIONS, ui.gw().cessionsForTreaty(s, treatyId), CESSION_COLS);
                ui.pairs(UTILISATION, ui.gw().treatyUtilisation(s, treatyId));
            }
        });
    }

    private void refresh(AppGateway.UiSession s) {
        List<Row> rows = ui.gw().listTreaties(s);
        ui.rows(TREATIES, rows, TREATY_COLS);
        ui.info(rows.size() + " treaty(ies)");
    }
}

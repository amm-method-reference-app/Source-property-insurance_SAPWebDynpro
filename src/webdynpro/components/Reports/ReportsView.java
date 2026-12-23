package com.pi.wd.reports;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateReportsView, wdGetReportsController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Reports: filter form, report list, result tables and CSV export. The back end checks REPORT_READ. Blank filters are
 * optional; the back end validates status values and dates (yyyy-MM-dd).
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;
import java.util.Map;

public class ReportsView {

    private static final String FILTER = "Filter";
    private static final String REPORT_LIST = "ReportList";
    private static final String POLICIES = "PolicyRows";
    private static final String CLAIMS = "ClaimRows";
    private static final String AGING = "AgingRows";
    private static final String COMMISSION = "CommissionRows";
    private static final String CSV = "Csv";

    /** Names are the same as those accepted by ReportService.exportCsv. */
    private static final String[][] REPORTS = {
            {"POLICIES", "Policy register (status and dates filter)"},
            {"CLAIMS", "Claims register (status and dates filter)"},
            {"AGING", "Outstanding invoices by age bucket"},
            {"COMMISSIONS", "Commission by agent"}
    };
    private static final String[] REPORT_COLS = {"Name", "Description"};
    private static final String[] POLICY_COLS = {"policy_no", "customer_name", "status", "coverage_limit_cents",
            "annual_premium_cents", "effective_date", "expiry_date"};
    private static final String[] CLAIM_COLS = {"claim_no", "policy_no", "loss_date", "cause", "status", "reserve",
            "paid", "recovery"};
    private static final String[] AGING_COLS = {"bucket", "invoice_count", "outstanding_cents"};
    private static final String[] COMMISSION_COLS = {"agent_username", "policy_count", "commission_cents", "rate_bp"};

    private final IPrivateReportsView wdThis;
    private ViewSupport ui;

    public ReportsView(IPrivateReportsView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetReportsController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
        ui.clear(REPORT_LIST);
        for (int i = 0; i < REPORTS.length; i++) {
            ui.append(REPORT_LIST, REPORT_COLS, REPORTS[i]);
        }
    }

    /** Runs the report selected in ReportList; the filter applies to the policy and claims registers. */
    public void onActionRunSelected(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String name = ui.selectedText(REPORT_LIST, "Name");
                if (name.length() == 0) {
                    throw new AppGateway.UiException("Select a report first");
                }
                String status = ui.text(FILTER, "Status");
                String from = ui.text(FILTER, "FromDate");
                String to = ui.text(FILTER, "ToDate");
                if ("POLICIES".equals(name)) {
                    List<Row> rows = ui.gw().policyReport(s, status, from, to);
                    ui.rows(POLICIES, rows, POLICY_COLS);
                    ui.info(rows.size() + " policy row(s)");
                } else if ("CLAIMS".equals(name)) {
                    List<Row> rows = ui.gw().claimsReport(s, status, from, to);
                    ui.rows(CLAIMS, rows, CLAIM_COLS);
                    ui.info(rows.size() + " claim row(s)");
                } else if ("AGING".equals(name)) {
                    List<Map<String, Object>> rows = ui.gw().agingReport(s);
                    ui.maps(AGING, rows, AGING_COLS);
                    ui.info(rows.size() + " bucket(s)");
                } else if ("COMMISSIONS".equals(name)) {
                    List<Map<String, Object>> rows = ui.gw().commissionReport(s);
                    ui.maps(COMMISSION, rows, COMMISSION_COLS);
                    ui.info(rows.size() + " agent row(s)");
                } else {
                    throw new AppGateway.UiException("Unknown report");
                }
            }
        });
    }

    /** CSV text of the selected report, shown in the text area so the user can copy it. */
    public void onActionExportCsv(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String name = ui.selectedText(REPORT_LIST, "Name");
                if (name.length() == 0) {
                    throw new AppGateway.UiException("Select a report first");
                }
                String csv = ui.gw().exportCsv(s, name, ui.text(FILTER, "Status"), ui.text(FILTER, "FromDate"),
                        ui.text(FILTER, "ToDate"));
                ui.put(CSV, "Text", csv);
                ui.info("CSV ready. Copy the text from the box below.");
            }
        });
    }
}

package com.pi.wd.operations;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateOperationsView, wdGetOperationsController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Operations: run one batch job, or the whole batch sequence in the order configured by AppConfig.jobSequence(), and
 * show the results. The back end checks JOB_RUN. Jobs run synchronously in the request; the busy guard in ViewSupport
 * prevents a second run from starting while one is in progress.
 */

import com.pi.jobs.JobService;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class OperationsView {

    private static final String JOBS = "Jobs";
    private static final String RESULTS = "JobResults";
    private static final String[] JOB_COLS = {"Name"};
    private static final String[] RESULT_COLS = {"runId", "jobName", "status", "processed", "failedItems", "message"};

    private final IPrivateOperationsView wdThis;
    private ViewSupport ui;

    public OperationsView(IPrivateOperationsView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetOperationsController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    /** Fills the Jobs table from the fixed job names (EXPIRATION, RENEWAL, PAYMENT, FRAUD, RESERVE). */
    public void onActionLoadJobs(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.clear(JOBS);
                List<String> names = AppGateway.jobNames();
                for (int i = 0; i < names.size(); i++) {
                    ui.append(JOBS, JOB_COLS, new String[] {names.get(i)});
                }
                ui.clear(RESULTS);
            }
        });
    }

    public void onActionRunSelected(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String name = ui.selectedText(JOBS, "Name");
                if (name.length() == 0) {
                    throw new AppGateway.UiException("Select a job first");
                }
                ui.clear(RESULTS);
                JobService.Result r = ui.gw().runJob(s, name);
                appendResult(r);
                ui.info("Job " + name + " finished: " + r.status);
            }
        });
    }

    public void onActionRunSequence(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.clear(RESULTS);
                List<JobService.Result> results = ui.gw().runJobSequence(s);
                for (int i = 0; i < results.size(); i++) {
                    appendResult(results.get(i));
                }
                ui.info("Batch sequence finished: " + results.size() + " job(s)");
            }
        });
    }

    private void appendResult(JobService.Result r) {
        ui.append(RESULTS, RESULT_COLS, new String[] {
                String.valueOf(r.runId), r.jobName, r.status, String.valueOf(r.processed),
                String.valueOf(r.failedItems), r.message});
    }
}

package com.pi.wd.workflow;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateWorkflowView, wdGetWorkflowController and the IWDCustomEvent action signature: UNVERIFIED WD4J API:
 * confirm in NWDS.
 *
 * Workflow: open tasks, create task, complete task, notifications, mark read. The back end checks WORKFLOW_WRITE and
 * returns only the tasks and notifications addressed to the signed-in user or role.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;

public class WorkflowView {

    private static final String TASKS = "Tasks";
    private static final String NEW_TASK = "NewTask";
    private static final String NOTES = "Notifications";

    private static final String[] TASK_COLS = {"id", "title", "assigned_role", "assigned_user", "due_date", "ref_type",
            "ref_id", "created_by", "created_at"};
    private static final String[] NOTE_COLS = {"id", "message", "read_flag", "created_at"};
    private static final String[] NEW_TASK_FIELDS = {"Title", "AssignedRole", "AssignedUser", "DueDate", "RefType", "RefId"};

    private final IPrivateWorkflowView wdThis;
    private ViewSupport ui;

    public WorkflowView(IPrivateWorkflowView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetWorkflowController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    public void onActionLoadTasks(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                refreshTasks(s);
            }
        });
    }

    /** DueDate is yyyy-MM-dd. RefId is optional and only used together with RefType. */
    public void onActionCreateTask(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                long id = ui.gw().createTask(s, ui.text(NEW_TASK, "Title"), ui.text(NEW_TASK, "AssignedRole"),
                        ui.text(NEW_TASK, "AssignedUser"), ui.text(NEW_TASK, "DueDate"), ui.text(NEW_TASK, "RefType"),
                        ui.text(NEW_TASK, "RefId"));
                ui.clearInputs(NEW_TASK, NEW_TASK_FIELDS);
                refreshTasks(s);
                ui.info("Task " + id + " created");
            }
        });
    }

    public void onActionCompleteTask(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.gw().completeTask(s, ui.selectedId(TASKS, "id", "task"));
                refreshTasks(s);
                ui.info("Task completed");
            }
        });
    }

    public void onActionLoadNotifications(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                refreshNotifications(s);
            }
        });
    }

    public void onActionMarkRead(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.gw().markNotificationRead(s, ui.selectedId(NOTES, "id", "notification"));
                refreshNotifications(s);
            }
        });
    }

    private void refreshTasks(AppGateway.UiSession s) {
        List<Row> rows = ui.gw().openTasks(s);
        ui.rows(TASKS, rows, TASK_COLS);
        ui.info(rows.size() + " open task(s)");
    }

    private void refreshNotifications(AppGateway.UiSession s) {
        ui.rows(NOTES, ui.gw().notificationsForMe(s), NOTE_COLS);
    }
}

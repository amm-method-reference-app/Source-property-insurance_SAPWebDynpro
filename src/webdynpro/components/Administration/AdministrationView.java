package com.pi.wd.administration;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateAdministrationView, wdGetAdministrationController and the IWDCustomEvent action signature: UNVERIFIED WD4J
 * API: confirm in NWDS.
 *
 * Administration: users, roles, settings, rating factors, system information, audit search, job history and error log.
 * The back end checks each permission (ADMIN_USERS, ADMIN_CONFIG, SYSTEM_INFO, AUDIT_READ). The Shell hides this area
 * from users who have none of them, as a convenience only.
 *
 * TEMPORARY PASSWORDS: createUser and resetPassword return a temporary password. It is shown ONCE in the user message
 * of the action that produced it. It is never logged, never kept in a context attribute and never written to a file.
 */

import com.pi.db.Row;
import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.pi.web.WdAdapter;
import com.pi.services.AdminService;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.List;
import java.util.Map;

public class AdministrationView {

    private static final String USERS = "Users";
    private static final String ROLES = "Roles";
    private static final String NEW_USER = "NewUser";
    private static final String SETTING = "Setting";
    private static final String RATE = "Rate";
    private static final String RATINGS = "RatingFactors";
    private static final String SYSINFO = "SystemInfo";
    private static final String AUDIT_FILTER = "AuditFilter";
    private static final String AUDIT_ROWS = "AuditRows";
    private static final String ERROR_ROWS = "ErrorRows";
    private static final String JOB_MAX = "JobHistoryFilter";
    private static final String JOB_ROWS = "JobRuns";

    private static final String[] USER_COLS = {"username", "display_name", "role_code", "active", "failed_attempts",
            "must_change_password", "locked_until"};
    private static final String[] ROLE_COLS = {"role_code", "description", "permission_count"};
    private static final String[] NEW_USER_FIELDS = {"Username", "DisplayName", "RoleCode"};
    private static final String[] RATING_COLS = {"territory_code", "construction_code", "base_rate_bp"};
    private static final String[] AUDIT_COLS = {"id", "occurred_at", "actor", "action_code", "entity", "entity_id",
            "outcome", "detail", "correlation_id"};
    private static final String[] JOB_COLS = {"id", "job_name", "as_of_date", "status", "processed_count", "message",
            "started_at", "finished_at"};

    private final IPrivateAdministrationView wdThis;
    private ViewSupport ui;

    public AdministrationView(IPrivateAdministrationView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetAdministrationController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(sessions.current() != null);
    }

    // ------------------------------------------------------------------ users and roles

    public void onActionLoadUsers(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> users = ui.gw().listUsers(s);
                ui.rows(USERS, users, USER_COLS);
                ui.rows(ROLES, ui.gw().listRoles(s), ROLE_COLS);
                ui.info(users.size() + " user(s)");
            }
        });
    }

    /**
     * Creates a user. The temporary password is returned by the back end and shown ONCE in this message. It is not
     * stored in any context attribute, not logged, and the field is not read again.
     */
    public void onActionCreateUser(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                AdminService.NewUser created = ui.gw().createUser(s, ui.text(NEW_USER, "Username"),
                        ui.text(NEW_USER, "DisplayName"), ui.text(NEW_USER, "RoleCode"));
                ui.clearInputs(NEW_USER, NEW_USER_FIELDS);
                ui.info("User " + created.username + " created. Temporary password (shown once, copy it now): "
                        + created.temporaryPassword);
                ui.rows(USERS, ui.gw().listUsers(s), USER_COLS);
            }
        });
    }

    public void onActionActivate(IWDCustomEvent wdEvent) {
        setActive(true);
    }

    public void onActionDeactivate(IWDCustomEvent wdEvent) {
        setActive(false);
    }

    private void setActive(final boolean active) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String username = ui.selectedText(USERS, "username");
                if (username.length() == 0) {
                    throw new AppGateway.UiException("Select a user first");
                }
                ui.gw().setUserActive(s, username, active);
                ui.rows(USERS, ui.gw().listUsers(s), USER_COLS);
                ui.info(active ? "User activated" : "User deactivated");
            }
        });
    }

    /** Same one-time display rule as createUser: the returned temporary password appears only in this message. */
    public void onActionResetPassword(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String username = ui.selectedText(USERS, "username");
                if (username.length() == 0) {
                    throw new AppGateway.UiException("Select a user first");
                }
                String temporary = ui.gw().resetPassword(s, username);
                ui.info("Password reset for " + username + ". Temporary password (shown once, copy it now): "
                        + temporary);
            }
        });
    }

    // ------------------------------------------------------------------ settings and rating

    public void onActionUpdateSetting(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.gw().updateSetting(s, ui.text(SETTING, "Key"), ui.text(SETTING, "Value"));
                ui.info("Setting saved");
            }
        });
    }

    public void onActionLoadRatings(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.rows(RATINGS, ui.gw().ratingFactors(s), RATING_COLS);
            }
        });
    }

    /** RateBp is the base rate in basis points for the territory and construction pair. */
    public void onActionSetBaseRate(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.gw().setBaseRate(s, ui.text(RATE, "TerritoryCode"), ui.text(RATE, "ConstructionCode"),
                        ui.text(RATE, "RateBp"));
                ui.rows(RATINGS, ui.gw().ratingFactors(s), RATING_COLS);
                ui.info("Base rate saved");
            }
        });
    }

    // ------------------------------------------------------------------ system information

    public void onActionSystemInfo(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                Map<String, String> info = ui.gw().systemInfo(s);
                WdAdapter.fillTextPairs(ui.root(), SYSINFO, info);
            }
        });
    }

    // ------------------------------------------------------------------ audit, job history, error log

    public void onActionAuditSearch(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().auditSearch(s, ui.text(AUDIT_FILTER, "Actor"),
                        ui.text(AUDIT_FILTER, "Entity"), ui.text(AUDIT_FILTER, "Outcome"));
                ui.rows(AUDIT_ROWS, rows, AUDIT_COLS);
                ui.info(rows.size() + " audit row(s)");
            }
        });
    }

    public void onActionJobHistory(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                ui.rows(JOB_ROWS, ui.gw().jobHistory(s, ui.text(JOB_MAX, "MaxRows")), JOB_COLS);
            }
        });
    }

    public void onActionErrorLog(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                List<Row> rows = ui.gw().errorLog(s);
                ui.rows(ERROR_ROWS, rows, AUDIT_COLS);
                ui.info(rows.size() + " failed action(s)");
            }
        });
    }
}

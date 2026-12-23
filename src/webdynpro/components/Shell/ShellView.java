package com.pi.wd.shell;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * IPrivateShellView, wdGetShellController and the IWDCustomEvent action signature: UNVERIFIED WD4J API: confirm in
 * NWDS.
 *
 * Shell view: navigation entries by role, status bar (connection and user) and the message area. The menu is built
 * from AppGateway.menuPermissions() and is a convenience only. Hiding an entry never grants or denies anything: every
 * back-end call checks the permission again. While the user must change the password only the Login area is offered.
 */

import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

import java.util.HashSet;
import java.util.Set;

public class ShellView {

    private static final String MENU = "Menu";
    private static final String STATUS = "Status";
    private static final String[] MENU_COLS = {"Area", "Label"};
    private static final String[] STATUS_COLS = {"Connection", "User", "Role"};

    /** Area name, label, and the permission codes of which at least one shows the entry. An empty list means always. */
    private static final String[][] AREAS = {
            {"Customers", "Customers", "CUSTOMER_READ"},
            {"Policies", "Policies", "POLICY_READ"},
            {"Underwriting", "Underwriting", "UNDERWRITE", "POLICY_READ"},
            {"Claims", "Claims", "CLAIM_READ"},
            {"Billing", "Billing", "BILLING_READ"},
            {"Reinsurance", "Reinsurance", "REPORT_READ"},
            {"Documents", "Documents", "DOCUMENT_READ"},
            {"Workflow", "Workflow", "WORKFLOW_WRITE"},
            {"Reports", "Reports", "REPORT_READ"},
            {"Administration", "Administration", "ADMIN_USERS", "ADMIN_CONFIG", "AUDIT_READ", "SYSTEM_INFO"},
            {"Operations", "Operations", "JOB_RUN"}
    };

    private final IPrivateShellView wdThis;
    private ViewSupport ui;

    public ShellView(IPrivateShellView wdThis) {
        this.wdThis = wdThis;
    }

    public void wdDoInit() {
        ViewSupport.SessionSource sessions = new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                return wdThis.wdGetShellController().getSession();
            }
        };
        ui = ViewSupport.create(wdThis.wdGetContext(), wdThis.wdGetAPI(), sessions);
        ui.initUi(false);
        refresh();
    }

    /** Re-reads the session and rebuilds menu and status bar. Bound to a timer or to the Login "session changed" event. */
    public void onActionRefresh(IWDCustomEvent wdEvent) {
        refresh();
    }

    /** Menu click: the selected area name goes to the Shell window for navigation (plug wiring is in the window). */
    public void onActionOpenArea(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String area = ui.selectedText(MENU, "Area");
                if (area.length() == 0) {
                    throw new AppGateway.UiException("Choose an area");
                }
                ui.put("Navigation", "Target", area);
            }
        });
    }

    private void refresh() {
        final AppGateway.UiSession s = ui.session();
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession ignored) {
                boolean signedIn = ui.gw().isSignedIn(s);
                ui.initUi(signedIn);
                ui.clear(MENU);
                ui.clear(STATUS);
                String connection = ui.gw().isDatabaseUp() ? "Connected" : "Database not available";
                if (!signedIn) {
                    ui.append(STATUS, STATUS_COLS, new String[] {connection, "not signed in", ""});
                    ui.put("Navigation", "Target", "Login");
                    return;
                }
                ui.append(STATUS, STATUS_COLS, new String[] {connection, s.getUsername(), s.getRole()});
                if (s.isMustChangePassword()) {
                    ui.put("Navigation", "Target", "Login");
                    ui.warn("Change your password to continue");
                    return;
                }
                Set<String> perms = new HashSet<String>(ui.gw().menuPermissions(s));
                for (int i = 0; i < AREAS.length; i++) {
                    if (visible(AREAS[i], perms)) {
                        ui.append(MENU, MENU_COLS, new String[] {AREAS[i][0], AREAS[i][1]});
                    }
                }
            }
        });
    }

    private static boolean visible(String[] entry, Set<String> perms) {
        for (int i = 2; i < entry.length; i++) {
            if (perms.contains(entry[i])) {
                return true;
            }
        }
        return entry.length <= 2;
    }
}

package com.pi.wd.login;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 *
 * Login form, change password and logout. Passwords are read from context attributes, passed straight to the
 * gateway and cleared from the context immediately afterwards, on success and on failure. They are never logged,
 * never put in a message and never stored anywhere else. The gateway and the back end decide everything.
 */

import com.pi.web.AppGateway;
import com.pi.web.ViewSupport;
import com.pi.web.WdAdapter;
import com.sap.tc.webdynpro.progmodel.api.IWDCustomEvent;

public class LoginView {

    private static final String FORM = "Form";
    private static final String[] PASSWORD_FIELDS = {"Password", "OldPassword", "NewPassword", "ConfirmPassword"};

    // UNVERIFIED WD4J API: confirm in NWDS - generated IPrivateLoginView, its IContextNode, wdGetContext()
    private final IPrivateLoginView wdThis;
    private final IPrivateLoginView.IContextNode wdContext;
    private ViewSupport ui;

    public LoginView(IPrivateLoginView wdThis) {
        this.wdThis = wdThis;
        this.wdContext = wdThis.wdGetContext();
    }

    public void wdDoInit() {
        ui = ViewSupport.create(wdContext, wdThis.wdGetAPI(), new ViewSupport.SessionSource() {
            public AppGateway.UiSession current() {
                // UNVERIFIED WD4J API: confirm in NWDS - generated wdThis.wdGetLoginController()
                return wdThis.wdGetLoginController().getSession();
            }
        });
        ui.initUi(false);
    }

    /** Node Form: Username, Password (masked input), OldPassword, NewPassword, ConfirmPassword. */
    public void onActionLogin(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession ignored) {
                String user = ui.text(FORM, "Username");
                // Not trimmed: read raw so a password with spaces is preserved.
                String pw = WdAdapter.getText(ui.root(), FORM, "Password");
                try {
                    AppGateway.UiSession s = ui.gw().login(user, pw);
                    wdThis.wdGetLoginController().publish(s);
                    ui.initUi(true);
                    if (s.isMustChangePassword()) {
                        ui.warn("You must change your password before you continue");
                    } else {
                        ui.info("Signed in as " + s.getUsername());
                    }
                } finally {
                    clearPasswords();
                }
            }
        });
    }

    /** Self-service change. New and confirmation must match; the back end checks strength and the old password. */
    public void onActionChangePassword(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                String oldPw = WdAdapter.getText(ui.root(), FORM, "OldPassword");
                String newPw = WdAdapter.getText(ui.root(), FORM, "NewPassword");
                String again = WdAdapter.getText(ui.root(), FORM, "ConfirmPassword");
                try {
                    if (!newPw.equals(again)) {
                        throw new AppGateway.UiException("New password and confirmation do not match");
                    }
                    ui.gw().changePassword(s, oldPw, newPw);
                    wdThis.wdGetLoginController().publish(s.passwordChanged());
                    ui.info("Password changed");
                } finally {
                    clearPasswords();
                }
            }
        });
    }

    public void onActionLogout(IWDCustomEvent wdEvent) {
        ui.run(new ViewSupport.Op() {
            public void run(AppGateway.UiSession s) {
                try {
                    ui.gw().logout(s);
                } finally {
                    // The local session is dropped even when the back end could not be told.
                    wdThis.wdGetLoginController().publish(null);
                    ui.initUi(false);
                    clearPasswords();
                    ui.put(FORM, "Username", "");
                }
                ui.info("Signed out");
            }
        });
    }

    private void clearPasswords() {
        ui.clearInputs(FORM, PASSWORD_FIELDS);
    }
}

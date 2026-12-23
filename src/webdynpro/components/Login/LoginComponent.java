package com.pi.wd.login;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 *
 * Component controller of the Login component. Holds the opaque session (token only, never a password) and the
 * listener registered by the Shell. The Shell embeds this component and receives sessionChanged callbacks.
 */

import com.pi.web.AppGateway;
import com.pi.web.SessionAware;
import com.pi.web.SessionListener;

public class LoginComponent implements SessionAware {

    private AppGateway.UiSession session;
    private SessionListener listener;

    public void wdDoInit() {
        session = null;
    }

    public void wdDoExit() {
        session = null;
        listener = null;
    }

    public void setSession(AppGateway.UiSession s) {
        this.session = s;
    }

    public AppGateway.UiSession getSession() {
        return session;
    }

    /** Called by the Shell through the component's public interface. */
    public void setListener(SessionListener l) {
        this.listener = l;
    }

    /** Called by LoginView after the gateway accepted or ended a session. */
    public void publish(AppGateway.UiSession s) {
        this.session = s;
        if (listener != null) {
            listener.sessionChanged(s);
        }
    }
}

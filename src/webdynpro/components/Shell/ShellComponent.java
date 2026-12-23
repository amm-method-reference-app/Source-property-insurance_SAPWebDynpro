package com.pi.wd.shell;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * Lifecycle hooks wdDoInit and wdDoExit, and the way the Shell reaches the used components (the generated
 * wdThis.wdGet<Area>Interface() accessors in a real project): UNVERIFIED WD4J API: confirm in NWDS.
 *
 * The Shell is the root component. It embeds Login and the eleven area components. It is the only place where the
 * session is distributed: when Login reports a change, sessionChanged() pushes the opaque UiSession (or null after
 * logout) to every registered SessionAware component. It makes no authorization decision. The menu list it computes is
 * a display convenience; each back-end call checks its own permission again.
 */

import com.pi.web.AppGateway;
import com.pi.web.SessionAware;
import com.pi.web.SessionListener;

import java.util.ArrayList;
import java.util.List;

public class ShellComponent implements SessionAware, SessionListener {

    private AppGateway.UiSession session;
    private final List<SessionAware> areas = new ArrayList<SessionAware>();

    public void wdDoInit() {
        session = null;
    }

    public void wdDoExit() {
        session = null;
        areas.clear();
    }

    /**
     * Registers an area component (Customers, Policies, ...). The Shell view calls this once per used component, with
     * the component's public interface object. UNVERIFIED WD4J API: confirm in NWDS - in a real project the object
     * comes from the generated used-component interface and must implement SessionAware (or be wrapped by an adapter).
     */
    public void register(SessionAware area) {
        if (area != null && !areas.contains(area)) {
            areas.add(area);
            area.setSession(session);
        }
    }

    /** Called by Login through SessionListener after a login, forced password change or logout. */
    public void sessionChanged(AppGateway.UiSession s) {
        setSession(s);
    }

    public void setSession(AppGateway.UiSession s) {
        this.session = s;
        for (int i = 0; i < areas.size(); i++) {
            areas.get(i).setSession(s);
        }
    }

    public AppGateway.UiSession getSession() {
        return session;
    }
}

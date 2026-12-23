package com.pi.wd.documents;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 * Lifecycle hooks wdDoInit and wdDoExit: UNVERIFIED WD4J API: confirm in NWDS.
 *
 * Component controller of the Documents component. Holds the opaque session pushed by the Shell. No business data
 * and no document content.
 */

import com.pi.web.AppGateway;
import com.pi.web.SessionAware;

public class DocumentsComponent implements SessionAware {

    private AppGateway.UiSession session;

    public void wdDoInit() {
        session = null;
    }

    public void wdDoExit() {
        session = null;
    }

    public void setSession(AppGateway.UiSession s) {
        this.session = s;
    }

    public AppGateway.UiSession getSession() {
        return session;
    }
}

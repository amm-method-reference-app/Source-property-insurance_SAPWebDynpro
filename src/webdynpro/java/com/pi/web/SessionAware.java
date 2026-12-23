package com.pi.web;

/*
 * SOURCE-COMPLETE, NOT RUN. Never compiled. Java 6 syntax only.
 *
 * Implemented by the component controller of every area component. The Shell component pushes the signed-in
 * session (or null after logout) to each area through this interface. The session holds an opaque token only.
 */
public interface SessionAware {

    void setSession(AppGateway.UiSession session);

    AppGateway.UiSession getSession();
}

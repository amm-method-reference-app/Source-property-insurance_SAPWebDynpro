package com.pi.web;

/*
 * SOURCE-COMPLETE, NOT RUN. Never compiled. Java 6 syntax only.
 *
 * Implemented by the Shell component. The Login component calls it after a successful login, a forced password
 * change or a logout. session is null after logout.
 */
public interface SessionListener {

    void sessionChanged(AppGateway.UiSession session);
}

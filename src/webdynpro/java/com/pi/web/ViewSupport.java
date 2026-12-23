package com.pi.web;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 *
 * ViewSupport keeps every view controller thin. A view creates one instance in wdDoInit, then each action handler is
 * "ui.run(new Op() { ... })". run() takes care of the common duties: duplicate-submit guard, calling the gateway,
 * turning every failure into a user message, and re-enabling the submit buttons.
 *
 * Duplicate submission: run() refuses re-entry (busy flag) and sets the context attribute Ui.SubmitEnabled to false
 * while the call runs. Buttons bind their "enabled" property to Ui.SubmitEnabled. Web Dynpro queues events per
 * session and renders after the action returns, so the disabled state is not visible within the same roundtrip. The
 * real protection against a second click is therefore (1) the busy guard, (2) create handlers clearing their input
 * fields after success so a repeated event fails validation, and (3) the back end rejecting duplicates itself.
 */

import com.pi.core.PiException;
import com.pi.db.Row;
import com.sap.tc.webdynpro.progmodel.api.IWDContextNode;
import com.sap.tc.webdynpro.progmodel.api.IWDMessageManager;
import com.sap.tc.webdynpro.progmodel.api.IWDViewController;

import java.util.List;
import java.util.Map;

public final class ViewSupport {

    /** Context node every view declares: attributes SubmitEnabled (boolean) and SignedIn (boolean). */
    public static final String UI = "Ui";

    /** One user action. The session may be null before login; the gateway then answers "Please sign in first". */
    public interface Op {
        void run(AppGateway.UiSession session);
    }

    /** Supplies the current session from the component controller. */
    public interface SessionSource {
        AppGateway.UiSession current();
    }

    private final IWDContextNode root;
    private final IWDMessageManager messages;
    private final SessionSource sessions;
    private boolean busy;

    public ViewSupport(IWDContextNode root, IWDMessageManager messages, SessionSource sessions) {
        this.root = root;
        this.messages = messages;
        this.sessions = sessions;
    }

    public IWDContextNode root() {
        return root;
    }

    public AppGateway gw() {
        return AppGateway.shared();
    }

    public AppGateway.UiSession session() {
        return sessions.current();
    }

    // ------------------------------------------------------------------ run with guard and messages

    /** Executes the operation once. Returns true when it finished without error. */
    public boolean run(Op op) {
        if (busy) {
            warn("A request is already in progress");
            return false;
        }
        busy = true;
        WdAdapter.setFlag(root, UI, "SubmitEnabled", false);
        try {
            op.run(sessions.current());
            return true;
        } catch (AppGateway.UiException e) {
            error(e.getMessage());
        } catch (PiException e) {
            error(e.getMessage());
        } catch (RuntimeException e) {
            com.pi.core.AppLog.error("view", e);
            error("The operation could not be completed. Try again; if it persists, check the error log.");
        } finally {
            busy = false;
            WdAdapter.setFlag(root, UI, "SubmitEnabled", true);
        }
        return false;
    }

    // ------------------------------------------------------------------ messages

    public void info(String text) {
        // UNVERIFIED WD4J API: confirm in NWDS - IWDMessageManager.reportSuccess(String)
        messages.reportSuccess(text);
    }

    public void warn(String text) {
        // UNVERIFIED WD4J API: confirm in NWDS - IWDMessageManager.reportWarning(String)
        messages.reportWarning(text);
    }

    public void error(String text) {
        // UNVERIFIED WD4J API: confirm in NWDS - IWDMessageManager.reportError(String). Some 7.0x releases only
        // offer reportException(String, boolean). Only this method needs changing if the name differs.
        messages.reportError(text);
    }

    /**
     * Builds the helper from the generated view members.
     * UNVERIFIED WD4J API: confirm in NWDS - the generated context root (wdContext) is assumed to be usable as
     * IWDContextNode, wdThis.wdGetAPI() is assumed to be an IWDViewController, and
     * IWDViewController.getComponent().getMessageManager() is assumed to return the IWDMessageManager.
     */
    public static ViewSupport create(Object wdContext, Object viewApi, SessionSource sessions) {
        IWDContextNode root = (IWDContextNode) wdContext;
        IWDViewController vc = (IWDViewController) viewApi;
        IWDMessageManager mm = vc.getComponent().getMessageManager();
        return new ViewSupport(root, mm, sessions);
    }

    /** Appends one row of text values to a table node (used for results that are not database Rows). */
    public void append(String tableNode, String[] columns, String[] values) {
        WdAdapter.appendRow(root, tableNode, columns, values);
    }

    public void clear(String tableNode) {
        WdAdapter.clearRows(root, tableNode);
    }

    // ------------------------------------------------------------------ context access

    public String text(String node, String attribute) {
        return WdAdapter.getText(root, node, attribute).trim();
    }

    public void put(String node, String attribute, String value) {
        WdAdapter.setText(root, node, attribute, value);
    }

    /** Numeric id typed into an input attribute. */
    public long id(String node, String attribute, String label) {
        return AppGateway.toLong(text(node, attribute), label);
    }

    /** Numeric id of the lead-selected table row, e.g. selectedId("Customers", "id", "Customer"). */
    public long selectedId(String tableNode, String attribute, String label) {
        String v = WdAdapter.selected(root, tableNode, attribute);
        if (v.length() == 0) {
            throw new AppGateway.UiException("Select a " + label + " row first");
        }
        return AppGateway.toLong(v, label);
    }

    public String selectedText(String tableNode, String attribute) {
        return WdAdapter.selected(root, tableNode, attribute);
    }

    public void clearInputs(String node, String[] attributes) {
        for (int i = 0; i < attributes.length; i++) {
            WdAdapter.setText(root, node, attributes[i], "");
        }
    }

    public void rows(String tableNode, List<Row> rows, String[] columns) {
        WdAdapter.fillRows(root, tableNode, rows, columns);
    }

    public void maps(String tableNode, List<Map<String, Object>> rows, String[] columns) {
        WdAdapter.fillMaps(root, tableNode, rows, columns);
    }

    public void pairs(String tableNode, Row row) {
        WdAdapter.fillPairs(root, tableNode, row);
    }

    public void initUi(boolean signedIn) {
        WdAdapter.setFlag(root, UI, "SubmitEnabled", true);
        WdAdapter.setFlag(root, UI, "SignedIn", signedIn);
    }
}

package com.pi.web;

/*
 * SOURCE-COMPLETE, NOT RUN.
 * Written without SAP NetWeaver, NWDS or a SAP JDK. Never compiled or executed. Java 6 syntax only.
 *
 * WdAdapter is the only place that touches the Web Dynpro context API directly. Every other class in this layer
 * goes through it, so a wrong signature is fixed in one file.
 *
 * UNVERIFIED WD4J API: confirm in NWDS - the imports below. The type names IWDContextNode and IWDContextElement are
 * used as named in the task; some 7.0x releases name them IWDNode and IWDNodeElement in
 * com.sap.tc.webdynpro.progmodel.api. Adjust the two imports and the type names in this file only.
 */

import com.pi.core.Dates;
import com.pi.core.Money;
import com.pi.db.Row;
import com.sap.tc.webdynpro.progmodel.api.IWDContextElement;
import com.sap.tc.webdynpro.progmodel.api.IWDContextNode;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class WdAdapter {

    /** Columns holding cents that do not end in _cents (report and balance aliases). Shown as money text. */
    private static final Set<String> MONEY_COLUMNS = new HashSet<String>(Arrays.asList(
            "reserve", "paid", "recovery", "invoiced", "refunds", "outstanding", "net_paid"));

    private WdAdapter() {
    }

    /** Converts a database value to display text. All table attributes in the design are of type String. */
    public static String display(String column, Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof Number && (column.endsWith("_cents") || MONEY_COLUMNS.contains(column))) {
            return Money.format(((Number) v).longValue());
        }
        if (v instanceof java.sql.Timestamp) {
            return v.toString();
        }
        if (v instanceof java.util.Date) {
            return Dates.format((java.util.Date) v);
        }
        if (v instanceof byte[]) {
            return "[binary]";
        }
        return v.toString();
    }

    /** Lead-selected element of a child node of the view context root; created for a singleton input node if absent. */
    private static IWDContextElement element(IWDContextNode root, String nodeName) {
        // UNVERIFIED WD4J API: confirm in NWDS - getChildNode(String,int), LEAD_SELECTION, getCurrentElement,
        // createElement, bindElement
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        IWDContextElement e = node.getCurrentElement();
        if (e == null) {
            e = node.createElement();
            node.bindElement(e);
        }
        return e;
    }

    /** Reads a String context attribute; null becomes the empty string. */
    public static String getText(IWDContextNode root, String node, String attribute) {
        // UNVERIFIED WD4J API: confirm in NWDS - getAttributeValue(String)
        Object v = element(root, node).getAttributeValue(attribute);
        return v == null ? "" : v.toString();
    }

    public static void setText(IWDContextNode root, String node, String attribute, String value) {
        // UNVERIFIED WD4J API: confirm in NWDS - setAttributeValue(String,Object)
        element(root, node).setAttributeValue(attribute, value == null ? "" : value);
    }

    public static boolean getFlag(IWDContextNode root, String node, String attribute) {
        Object v = element(root, node).getAttributeValue(attribute);
        return v instanceof Boolean && ((Boolean) v).booleanValue();
    }

    public static void setFlag(IWDContextNode root, String node, String attribute, boolean value) {
        element(root, node).setAttributeValue(attribute, Boolean.valueOf(value));
    }

    /** Binary context attribute (file upload data, download data). */
    public static byte[] getBytes(IWDContextNode root, String node, String attribute) {
        Object v = element(root, node).getAttributeValue(attribute);
        return v instanceof byte[] ? (byte[]) v : null;
    }

    public static void setBytes(IWDContextNode root, String node, String attribute, byte[] value) {
        element(root, node).setAttributeValue(attribute, value);
    }

    /** Replaces every element of a table node by one element per row; attribute names equal column names. */
    public static void fillRows(IWDContextNode root, String nodeName, List<Row> rows, String[] columns) {
        // UNVERIFIED WD4J API: confirm in NWDS - removeAllElements, createElement, addElement, setLeadSelection
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        node.removeAllElements();
        for (Row r : rows) {
            IWDContextElement e = node.createElement();
            for (int i = 0; i < columns.length; i++) {
                e.setAttributeValue(columns[i], display(columns[i], r.get(columns[i])));
            }
            node.addElement(e);
        }
        if (node.size() > 0) {
            node.setLeadSelection(0);
        }
    }

    /** Same as fillRows for reports that return maps (aging, commission). */
    public static void fillMaps(IWDContextNode root, String nodeName, List<Map<String, Object>> rows, String[] columns) {
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        node.removeAllElements();
        for (Map<String, Object> r : rows) {
            IWDContextElement e = node.createElement();
            for (int i = 0; i < columns.length; i++) {
                e.setAttributeValue(columns[i], display(columns[i], r.get(columns[i])));
            }
            node.addElement(e);
        }
        if (node.size() > 0) {
            node.setLeadSelection(0);
        }
    }

    /** Shows one Row as Name/Value pairs in a two-attribute table node (used for detail panes). */
    public static void fillPairs(IWDContextNode root, String nodeName, Row row) {
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        node.removeAllElements();
        if (row == null) {
            return;
        }
        for (String name : row.columnNames()) {
            IWDContextElement e = node.createElement();
            e.setAttributeValue("Name", name);
            e.setAttributeValue("Value", display(name, row.get(name)));
            node.addElement(e);
        }
    }

    /** Name/Value pairs from an ordered map (system information). */
    public static void fillTextPairs(IWDContextNode root, String nodeName, Map<String, String> values) {
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        node.removeAllElements();
        for (Map.Entry<String, String> en : values.entrySet()) {
            IWDContextElement e = node.createElement();
            e.setAttributeValue("Name", en.getKey());
            e.setAttributeValue("Value", en.getValue());
            node.addElement(e);
        }
    }

    /** Attribute of the lead-selected row of a table node, or empty text when nothing is selected. */
    public static String selected(IWDContextNode root, String nodeName, String attribute) {
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        IWDContextElement e = node.getCurrentElement();
        if (e == null) {
            return "";
        }
        Object v = e.getAttributeValue(attribute);
        return v == null ? "" : v.toString();
    }

    public static void appendRow(IWDContextNode root, String nodeName, String[] columns, String[] values) {
        IWDContextNode node = root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION);
        IWDContextElement e = node.createElement();
        for (int i = 0; i < columns.length; i++) {
            e.setAttributeValue(columns[i], values[i]);
        }
        node.addElement(e);
    }

    public static void clearRows(IWDContextNode root, String nodeName) {
        root.getChildNode(nodeName, IWDContextNode.LEAD_SELECTION).removeAllElements();
    }
}

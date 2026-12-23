package com.pi.reports;

import java.util.List;

/**
 * RFC 4180 CSV text with spreadsheet formula-injection protection. Lines end with CRLF.
 */
public final class Csv {

    private static final String CRLF = "\r\n";

    private Csv() {
    }

    /**
     * Escapes one value. A null value becomes an empty string. A value starting with = + - @ TAB or CR gets a single
     * quote prefix (so spreadsheets do not evaluate it as a formula). Values containing comma, double quote, CR or LF
     * are wrapped in double quotes, with embedded double quotes doubled.
     */
    public static String escape(String value) {
        if (value == null) {
            return "";
        }
        String v = value;
        if (v.length() > 0) {
            char first = v.charAt(0);
            if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t' || first == '\r') {
                v = "'" + v;
            }
        }
        boolean quote = v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0;
        if (!quote) {
            return v;
        }
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    /**
     * Builds CSV text: a header line, then one line per row. Each cell is converted with String.valueOf after null
     * handling. An empty row list yields only the header line.
     */
    public static String toCsv(List<String> headers, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder();
        appendLine(sb, headers);
        for (List<Object> row : rows) {
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) {
                    line.append(',');
                }
                Object cell = row.get(i);
                line.append(escape(cell == null ? null : String.valueOf(cell)));
            }
            sb.append(line).append(CRLF);
        }
        return sb.toString();
    }

    private static void appendLine(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(escape(cells.get(i)));
        }
        sb.append(CRLF);
    }
}

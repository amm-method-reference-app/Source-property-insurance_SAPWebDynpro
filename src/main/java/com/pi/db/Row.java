package com.pi.db;

import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One result row, columns addressed by lower-case name or by 0-based position. */
public final class Row {

    private final Map<String, Object> values = new LinkedHashMap<String, Object>();
    private final List<String> names = new ArrayList<String>();

    static List<Row> readAll(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int n = md.getColumnCount();
        List<Row> rows = new ArrayList<Row>();
        while (rs.next()) {
            Row r = new Row();
            for (int i = 1; i <= n; i++) {
                String name = md.getColumnLabel(i).toLowerCase();
                Object v;
                int type = md.getColumnType(i);
                if (type == java.sql.Types.BLOB || type == java.sql.Types.LONGVARBINARY || type == java.sql.Types.VARBINARY) {
                    v = rs.getBytes(i);
                } else {
                    v = rs.getObject(i);
                }
                r.names.add(name);
                r.values.put(name, v);
            }
            rows.add(r);
        }
        return rows;
    }

    public Object get(int index) {
        return values.get(names.get(index));
    }

    public Object get(String column) {
        return values.get(column.toLowerCase());
    }

    public String str(String column) {
        Object v = get(column);
        return v == null ? null : v.toString();
    }

    public long lng(String column) {
        Object v = get(column);
        return v == null ? 0L : ((Number) v).longValue();
    }

    public int integer(String column) {
        Object v = get(column);
        return v == null ? 0 : ((Number) v).intValue();
    }

    public java.sql.Date date(String column) {
        Object v = get(column);
        return (java.sql.Date) v;
    }

    public java.sql.Timestamp timestamp(String column) {
        return (java.sql.Timestamp) get(column);
    }

    public boolean flag(String column) {
        return "Y".equals(str(column));
    }

    public byte[] bytes(String column) {
        return (byte[]) get(column);
    }

    public boolean isNull(String column) {
        return get(column) == null;
    }

    public List<String> columnNames() {
        return names;
    }
}

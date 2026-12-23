package com.pi.db;

import com.pi.core.PiException;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Embedded Apache Derby access. One shared connection per Database instance, guarded by a lock so that
 * each unit of work (see {@link Work}) is serialised and atomic: auto-commit is off, a unit either commits
 * or rolls back as a whole. All SQL in the application uses bound parameters.
 */
public final class Database {

    public static final String DEMO_MARKER_VALUE = "PI-LOCAL-SYNTHETIC-DEMO";
    private static final String DRIVER = "org.apache.derby.jdbc.EmbeddedDriver";

    private final String url;
    private final File directory;
    private Connection connection;
    private final Object lock = new Object();
    private int depth;

    private Database(String url, File directory) {
        this.url = url;
        this.directory = directory;
    }

    /** Opens (and creates when missing) a file-based Derby database in the given directory. */
    public static Database open(File dir, boolean create) {
        try {
            Class.forName(DRIVER).newInstance();
        } catch (Exception e) {
            throw PiException.internal("Derby driver not on the class path", e);
        }
        File abs = dir.getAbsoluteFile();
        String url = "jdbc:derby:" + abs.getPath().replace('\\', '/') + (create ? ";create=true" : "");
        Database db = new Database(url, abs);
        db.connect();
        return db;
    }

    /** Throw-away in-process database under a temp folder name, for tests only. */
    public static Database openTemp(File parent, String name) {
        File dir = new File(parent, name);
        if (dir.exists()) {
            throw PiException.state("Test database folder already exists: " + dir.getPath());
        }
        return open(dir, true);
    }

    private void connect() {
        try {
            connection = DriverManager.getConnection(url);
            connection.setAutoCommit(false);
        } catch (SQLException e) {
            throw PiException.internal("Cannot open database at " + directory.getPath() + ": " + e.getMessage(), e);
        }
    }

    public File getDirectory() {
        return directory;
    }

    /** True when the schema has been created (the marker table exists). */
    public boolean isInitialised() {
        synchronized (lock) {
            ResultSet rs = null;
            try {
                rs = connection.getMetaData().getTables(null, null, "SYSTEM_MARKER", null);
                boolean found = rs.next();
                connection.commit();
                return found;
            } catch (SQLException e) {
                throw PiException.internal("Cannot inspect database", e);
            } finally {
                close(rs);
            }
        }
    }

    /** Runs the schema script from the class path resource or the given file. Refuses a populated database. */
    public void initSchema(File schemaFile) {
        if (isInitialised()) {
            throw PiException.conflict("Database already has a schema; refusing to re-initialise");
        }
        String script = readFile(schemaFile);
        for (String stmt : splitStatements(script)) {
            execute(stmt);
        }
    }

    public String demoMarker() {
        if (!isInitialised()) {
            return null;
        }
        Row r = queryOne("SELECT marker_value FROM system_marker WHERE marker_key = 'DATABASE_ROLE'");
        return r == null ? null : r.str("marker_value");
    }

    /** Executes a no-parameter DDL or DML statement in its own transaction. */
    public void execute(final String sql) {
        inTransaction(new Work<Object>() {
            public Object run(Database db) {
                db.update(sql);
                return null;
            }
        });
    }

    // ------------------------------------------------------------------ transactions

    /** A unit of work executed atomically. */
    public interface Work<T> {
        T run(Database db);
    }

    /**
     * Runs work in one transaction. Nested calls join the outer transaction. Any RuntimeException rolls back the
     * whole unit and is rethrown unchanged, so callers see the original PiException.
     */
    public <T> T inTransaction(Work<T> work) {
        synchronized (lock) {
            boolean outer = depth == 0;
            depth++;
            try {
                T result = work.run(this);
                if (outer) {
                    connection.commit();
                }
                return result;
            } catch (RuntimeException e) {
                if (outer) {
                    rollbackQuietly();
                }
                throw e;
            } catch (SQLException e) {
                if (outer) {
                    rollbackQuietly();
                }
                throw PiException.internal("Database error", e);
            } finally {
                depth--;
            }
        }
    }

    private void rollbackQuietly() {
        try {
            connection.rollback();
        } catch (SQLException ignored) {
            // nothing more can be done; the original failure is reported by the caller
        }
    }

    // ------------------------------------------------------------------ statements (call inside inTransaction)

    /** Executes INSERT/UPDATE/DELETE/DDL with bound parameters; returns the affected row count. */
    public int update(String sql, Object... params) {
        synchronized (lock) {
            PreparedStatement ps = null;
            try {
                ps = connection.prepareStatement(sql);
                bind(ps, params);
                int n = ps.executeUpdate();
                if (depth == 0) {
                    connection.commit();
                }
                return n;
            } catch (SQLException e) {
                if (depth == 0) {
                    rollbackQuietly();
                }
                throw translate(e);
            } finally {
                close(ps);
            }
        }
    }

    /** Executes an INSERT and returns the generated identity value. */
    public long insert(String sql, Object... params) {
        synchronized (lock) {
            PreparedStatement ps = null;
            ResultSet keys = null;
            try {
                ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                bind(ps, params);
                ps.executeUpdate();
                keys = ps.getGeneratedKeys();
                long id = keys.next() ? keys.getLong(1) : -1L;
                if (depth == 0) {
                    connection.commit();
                }
                return id;
            } catch (SQLException e) {
                if (depth == 0) {
                    rollbackQuietly();
                }
                throw translate(e);
            } finally {
                close(keys);
                close(ps);
            }
        }
    }

    /** Runs a query and returns all rows (callers bound the result with FETCH FIRST). */
    public List<Row> query(String sql, Object... params) {
        synchronized (lock) {
            PreparedStatement ps = null;
            ResultSet rs = null;
            try {
                ps = connection.prepareStatement(sql);
                bind(ps, params);
                rs = ps.executeQuery();
                List<Row> rows = Row.readAll(rs);
                if (depth == 0) {
                    connection.commit();
                }
                return rows;
            } catch (SQLException e) {
                if (depth == 0) {
                    rollbackQuietly();
                }
                throw translate(e);
            } finally {
                close(rs);
                close(ps);
            }
        }
    }

    public Row queryOne(String sql, Object... params) {
        List<Row> rows = query(sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Single numeric value (COUNT, SUM); NULL becomes 0. */
    public long queryLong(String sql, Object... params) {
        Row r = queryOne(sql, params);
        if (r == null) {
            return 0L;
        }
        Object v = r.get(0);
        return v == null ? 0L : ((Number) v).longValue();
    }

    private static void bind(PreparedStatement ps, Object[] params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            int idx = i + 1;
            if (p == null) {
                // Derby 10.8 rejects Types.NULL; use the parameter's declared type instead.
                ps.setNull(idx, ps.getParameterMetaData().getParameterType(idx));
            } else if (p instanceof String) {
                ps.setString(idx, (String) p);
            } else if (p instanceof Long) {
                ps.setLong(idx, ((Long) p).longValue());
            } else if (p instanceof Integer) {
                ps.setInt(idx, ((Integer) p).intValue());
            } else if (p instanceof java.sql.Timestamp) {
                ps.setTimestamp(idx, (java.sql.Timestamp) p);
            } else if (p instanceof java.sql.Date) {
                ps.setDate(idx, (java.sql.Date) p);
            } else if (p instanceof byte[]) {
                byte[] b = (byte[]) p;
                ps.setBinaryStream(idx, new java.io.ByteArrayInputStream(b), b.length);
            } else if (p instanceof Boolean) {
                ps.setString(idx, ((Boolean) p).booleanValue() ? "Y" : "N");
            } else {
                throw new SQLException("Unsupported parameter type " + p.getClass().getName());
            }
        }
    }

    /** Turns driver errors into safe messages; constraint violations become CONFLICT/VALIDATION. */
    private static PiException translate(SQLException e) {
        String state = e.getSQLState();
        if ("23505".equals(state)) {
            return PiException.conflict("A record with the same unique value already exists");
        }
        if ("23503".equals(state)) {
            return PiException.validation("A referenced record does not exist or is still in use");
        }
        if ("23513".equals(state) || "23502".equals(state)) {
            return PiException.validation("Value rejected by a database constraint");
        }
        if ("40001".equals(state) || "40XL1".equals(state)) {
            return PiException.conflict("The record is busy, please retry");
        }
        return PiException.internal("Database error (" + state + ")", e);
    }

    /** Closes the connection and shuts the embedded engine for this database down cleanly. */
    public void close() {
        synchronized (lock) {
            try {
                if (connection != null) {
                    connection.close();
                    connection = null;
                }
            } catch (SQLException ignored) {
                connection = null;
            }
            try {
                DriverManager.getConnection(url.replace(";create=true", "") + ";shutdown=true");
            } catch (SQLException expected) {
                // Derby signals a successful database shutdown with SQLState 08006
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String readFile(File f) {
        BufferedReader r = null;
        try {
            InputStream in = new java.io.FileInputStream(f);
            r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (IOException e) {
            throw PiException.internal("Cannot read " + f.getPath(), e);
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (IOException ignored) {
                    // ignore
                }
            }
        }
    }

    /** Splits a script on ';' at line ends, dropping '--' comment lines. */
    static List<String> splitStatements(String script) {
        List<String> out = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        String[] lines = script.split("\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.length() == 0 || line.startsWith("--")) {
                continue;
            }
            cur.append(line).append(' ');
            if (line.endsWith(";")) {
                String s = cur.toString().trim();
                out.add(s.substring(0, s.length() - 1).trim());
                cur.setLength(0);
            }
        }
        if (cur.toString().trim().length() > 0) {
            out.add(cur.toString().trim());
        }
        return out;
    }

    private static void close(ResultSet rs) {
        if (rs != null) {
            try {
                rs.close();
            } catch (SQLException ignored) {
                // ignore
            }
        }
    }

    private static void close(Statement st) {
        if (st != null) {
            try {
                st.close();
            } catch (SQLException ignored) {
                // ignore
            }
        }
    }
}

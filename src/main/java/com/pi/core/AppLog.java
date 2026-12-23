package com.pi.core;

import java.io.File;
import java.io.IOException;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Operational log (java.util.logging, one line per event) for lifecycle, job status and failures.
 * Never pass passwords, hashes, tokens or document content to this logger.
 */
public final class AppLog {

    private static final Logger LOG = Logger.getLogger("com.pi");
    private static Handler fileHandler;

    private AppLog() {
    }

    /** Adds a rotating file handler under the log directory (pi-0.log .. pi-4.log, 1 MB each). */
    public static synchronized void toDirectory(File dir) {
        if (fileHandler != null) {
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw PiException.internal("Cannot create log directory " + dir.getPath(), null);
        }
        try {
            FileHandler h = new FileHandler(new File(dir, "pi-%g.log").getPath(), 1024 * 1024, 5, true);
            h.setFormatter(new LineFormatter());
            LOG.addHandler(h);
            fileHandler = h;
        } catch (IOException e) {
            throw PiException.internal("Cannot open log file in " + dir.getPath(), e);
        }
    }

    public static synchronized void close() {
        if (fileHandler != null) {
            LOG.removeHandler(fileHandler);
            fileHandler.close();
            fileHandler = null;
        }
    }

    public static void info(String event, String detail) {
        LOG.log(Level.INFO, event + (detail == null ? "" : " " + detail));
    }

    public static void warn(String event, String detail) {
        LOG.log(Level.WARNING, event + (detail == null ? "" : " " + detail));
    }

    /** Logs the failure class and message only; stack traces go to the log at FINE level. */
    public static void error(String event, Throwable t) {
        LOG.log(Level.SEVERE, event + " " + t.getClass().getSimpleName() + ": " + t.getMessage());
        LOG.log(Level.FINE, event, t);
    }

    static final class LineFormatter extends Formatter {
        public String format(LogRecord r) {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS");
            return f.format(new java.util.Date(r.getMillis())) + " " + r.getLevel().getName() + " "
                    + r.getMessage() + System.getProperty("line.separator");
        }
    }
}

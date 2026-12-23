package com.pi.core;

import java.util.Calendar;

/** Date helpers over java.sql.Date (SQL DATE columns). All text is ISO yyyy-MM-dd. */
public final class Dates {

    private Dates() {
    }

    public static java.sql.Date parse(String text) {
        if (text == null || text.trim().length() == 0) {
            throw PiException.validation("Date is required (yyyy-MM-dd)");
        }
        String s = text.trim();
        if (s.length() != 10 || s.charAt(4) != '-' || s.charAt(7) != '-') {
            throw PiException.validation("Date must be yyyy-MM-dd");
        }
        int y;
        int m;
        int d;
        try {
            y = Integer.parseInt(s.substring(0, 4));
            m = Integer.parseInt(s.substring(5, 7));
            d = Integer.parseInt(s.substring(8, 10));
        } catch (NumberFormatException e) {
            throw PiException.validation("Date must be yyyy-MM-dd");
        }
        Calendar c = Calendar.getInstance();
        c.clear();
        c.setLenient(false);
        try {
            c.set(y, m - 1, d);
            c.getTimeInMillis();
        } catch (IllegalArgumentException e) {
            throw PiException.validation("Not a valid calendar date");
        }
        return new java.sql.Date(c.getTimeInMillis());
    }

    /** Midnight of the given instant in the default time zone, as java.sql.Date. */
    public static java.sql.Date truncate(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        c.set(Calendar.HOUR_OF_DAY, 0);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        return new java.sql.Date(c.getTimeInMillis());
    }

    public static String format(java.util.Date d) {
        if (d == null) {
            return "";
        }
        return new java.sql.Date(d.getTime()).toString();
    }

    public static java.sql.Date addDays(java.sql.Date d, int days) {
        Calendar c = Calendar.getInstance();
        c.setTime(d);
        c.add(Calendar.DAY_OF_MONTH, days);
        return new java.sql.Date(c.getTimeInMillis());
    }

    public static java.sql.Date addMonths(java.sql.Date d, int months) {
        Calendar c = Calendar.getInstance();
        c.setTime(d);
        c.add(Calendar.MONTH, months);
        return new java.sql.Date(c.getTimeInMillis());
    }

    /** Whole days from a to b (b - a); negative if b is before a. Uses calendar days, immune to DST. */
    public static int daysBetween(java.sql.Date a, java.sql.Date b) {
        Calendar ca = Calendar.getInstance();
        ca.setTime(a);
        Calendar cb = Calendar.getInstance();
        cb.setTime(b);
        long da = toEpochDay(ca);
        long db = toEpochDay(cb);
        return (int) (db - da);
    }

    private static long toEpochDay(Calendar c) {
        int y = c.get(Calendar.YEAR);
        int m = c.get(Calendar.MONTH) + 1;
        int d = c.get(Calendar.DAY_OF_MONTH);
        // Days from civil (proleptic Gregorian), Howard Hinnant algorithm.
        int yy = m <= 2 ? y - 1 : y;
        long era = (yy >= 0 ? yy : yy - 399) / 400;
        long yoe = yy - era * 400;
        long doy = (153L * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    public static boolean isBefore(java.sql.Date a, java.sql.Date b) {
        return daysBetween(b, a) < 0;
    }

    public static boolean isAfter(java.sql.Date a, java.sql.Date b) {
        return daysBetween(b, a) > 0;
    }
}

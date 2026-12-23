package com.pi.core;

import java.util.Calendar;

/** Time source, replaceable in tests and batch runs. */
public interface Clock {

    java.sql.Timestamp now();

    java.sql.Date today();

    /** Wall clock. */
    final class Wall implements Clock {
        public java.sql.Timestamp now() {
            return new java.sql.Timestamp(System.currentTimeMillis());
        }

        public java.sql.Date today() {
            return Dates.truncate(System.currentTimeMillis());
        }
    }

    /** Settable clock for tests and as-of runs. */
    final class Fixed implements Clock {
        private long millis;

        public Fixed(String isoDate) {
            set(isoDate);
        }

        public synchronized void set(String isoDate) {
            Calendar c = Calendar.getInstance();
            c.setTime(Dates.parse(isoDate));
            c.set(Calendar.HOUR_OF_DAY, 10);
            this.millis = c.getTimeInMillis();
        }

        public synchronized void advanceMinutes(int minutes) {
            this.millis += minutes * 60000L;
        }

        public synchronized java.sql.Timestamp now() {
            return new java.sql.Timestamp(millis);
        }

        public synchronized java.sql.Date today() {
            return Dates.truncate(millis);
        }
    }
}

package com.pi.core;

/** Integer-cents money helpers. No floating point is used anywhere. */
public final class Money {

    /** Largest amount accepted anywhere (about 90 trillion cents) so that bp multiplication cannot overflow. */
    public static final long MAX_CENTS = 90000000000000L;

    private Money() {
    }

    /** Parses "1234", "1,234.5" or "1234.56" into cents. At most two decimals; no sign. */
    public static long parse(String text) {
        if (text == null) {
            throw PiException.validation("Amount is required");
        }
        String s = text.trim().replace(",", "");
        if (s.length() == 0) {
            throw PiException.validation("Amount is required");
        }
        int dot = s.indexOf('.');
        String whole = dot < 0 ? s : s.substring(0, dot);
        String frac = dot < 0 ? "" : s.substring(dot + 1);
        if (whole.length() == 0 && frac.length() == 0) {
            throw PiException.validation("Amount is not a number");
        }
        if (!isDigits(whole) || !isDigits(frac) || frac.length() > 2 || whole.length() > 13) {
            throw PiException.validation("Amount must be a number with at most two decimals");
        }
        while (frac.length() < 2) {
            frac = frac + "0";
        }
        long cents = (whole.length() == 0 ? 0L : Long.parseLong(whole)) * 100L + Long.parseLong(frac);
        if (cents > MAX_CENTS) {
            throw PiException.validation("Amount is too large");
        }
        return cents;
    }

    private static boolean isDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /** Parses and requires a strictly positive amount. */
    public static long parsePositive(String text) {
        long c = parse(text);
        if (c <= 0) {
            throw PiException.validation("Amount must be greater than zero");
        }
        return c;
    }

    /** Formats cents as "1,234.56" (negative values with a leading minus). */
    public static String format(long cents) {
        boolean neg = cents < 0;
        long abs = neg ? -cents : cents;
        String whole = Long.toString(abs / 100L);
        StringBuilder sb = new StringBuilder();
        int lead = whole.length() % 3;
        if (lead > 0) {
            sb.append(whole.substring(0, lead));
        }
        for (int i = lead; i < whole.length(); i += 3) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(whole.substring(i, i + 3));
        }
        long frac = abs % 100L;
        return (neg ? "-" : "") + sb + "." + (frac < 10 ? "0" : "") + frac;
    }

    /** Plain machine format "1234.56" without grouping, used for CSV. */
    public static String plain(long cents) {
        return format(cents).replace(",", "");
    }

    /** Multiplies cents by basis points (1 bp = 0.01%) and rounds half up. Both inputs must be non-negative. */
    public static long mulBp(long cents, long bp) {
        if (cents < 0 || bp < 0) {
            throw PiException.validation("Negative values are not allowed here");
        }
        if (cents > MAX_CENTS || bp > 1000000L) {
            throw PiException.validation("Amount is too large");
        }
        return (cents * bp + 5000L) / 10000L;
    }

    public static long add(long a, long b) {
        long r = a + b;
        if (((a ^ r) & (b ^ r)) < 0) {
            throw PiException.validation("Amount overflow");
        }
        return r;
    }

    public static long subtract(long a, long b) {
        long r = a - b;
        if (((a ^ b) & (a ^ r)) < 0) {
            throw PiException.validation("Amount overflow");
        }
        return r;
    }

    /** Splits total into n parts; the remainder cents go to the first parts so the sum is exact. */
    public static long[] split(long total, int parts) {
        if (parts < 1 || total < 0) {
            throw PiException.validation("Cannot split amount");
        }
        long[] out = new long[parts];
        long base = total / parts;
        long rem = total % parts;
        for (int i = 0; i < parts; i++) {
            out[i] = base + (i < rem ? 1 : 0);
        }
        return out;
    }
}

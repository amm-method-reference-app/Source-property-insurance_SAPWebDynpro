package com.pi.core;

import org.junit.Test;

import java.sql.Date;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Pure-function tests for money, dates, the fixed clock and the exception factories. No database is used. */
public class CoreHelpersTest {

    // ---------------------------------------------------------------- Money

    @Test
    public void parseAcceptsWholeAndDecimalAmounts() {
        assertEquals(1234L, Money.parse("12.34"));
        assertEquals(120000L, Money.parse("1200"));
        assertEquals(123456789L, Money.parse("1,234,567.89"));
        assertEquals(50L, Money.parse(".5"));
        assertEquals(5L, Money.parse("0.05"));
        assertEquals(0L, Money.parse("0"));
        assertEquals(1000L, Money.parse("  10  "));
    }

    @Test
    public void parseRejectsBadAmounts() {
        String[] bad = {null, "", "   ", ".", "1.234", "-5", "12a", "1.2.3", "1e3", "+4", "12345678901234"};
        for (int i = 0; i < bad.length; i++) {
            assertRejected(bad[i]);
        }
    }

    @Test
    public void parseRejectsAmountsAboveTheCeiling() {
        assertRejected("900000000000.01");
        assertEquals(Money.MAX_CENTS, Money.parse("900000000000"));
    }

    @Test
    public void parsePositiveRequiresAboveZero() {
        assertEquals(1L, Money.parsePositive("0.01"));
        try {
            Money.parsePositive("0.00");
            fail("zero must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void formatGroupsThousandsAndKeepsTwoDecimals() {
        assertEquals("0.00", Money.format(0L));
        assertEquals("0.05", Money.format(5L));
        assertEquals("999.99", Money.format(99999L));
        assertEquals("1,000.00", Money.format(100000L));
        assertEquals("1,234,567.89", Money.format(123456789L));
        assertEquals("-2,500.10", Money.format(-250010L));
    }

    @Test
    public void plainFormatHasNoGrouping() {
        assertEquals("1234567.89", Money.plain(123456789L));
        assertEquals("-0.50", Money.plain(-50L));
    }

    @Test
    public void mulBpRoundsHalfUpAndNeverUsesFloatingPoint() {
        assertEquals(100L, Money.mulBp(10000L, 100L));
        assertEquals(1L, Money.mulBp(1L, 5000L));
        assertEquals(0L, Money.mulBp(1L, 4999L));
        assertEquals(2L, Money.mulBp(3L, 6667L));
        assertEquals(0L, Money.mulBp(0L, 1000L));
        assertEquals(9000000000000L, Money.mulBp(Money.MAX_CENTS, 1000L));
    }

    @Test
    public void mulBpRejectsNegativeAndOversizedInputs() {
        assertBpRejected(-1L, 100L);
        assertBpRejected(100L, -1L);
        assertBpRejected(Money.MAX_CENTS + 1, 100L);
        assertBpRejected(100L, 1000001L);
    }

    @Test
    public void addAndSubtractDetectOverflow() {
        assertEquals(7L, Money.add(3L, 4L));
        assertEquals(-1L, Money.subtract(3L, 4L));
        try {
            Money.add(Long.MAX_VALUE, 1L);
            fail("overflow must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        try {
            Money.subtract(Long.MIN_VALUE, 1L);
            fail("underflow must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void splitDistributesRemainderToTheFirstParts() {
        assertArrayEquals(new long[] {34L, 33L, 33L}, Money.split(100L, 3));
        assertArrayEquals(new long[] {5L}, Money.split(5L, 1));
        assertArrayEquals(new long[] {0L, 0L}, Money.split(0L, 2));
        long[] parts = Money.split(987654321L, 7);
        long sum = 0;
        for (int i = 0; i < parts.length; i++) {
            sum += parts[i];
        }
        assertEquals(987654321L, sum);
        assertTrue(parts[0] - parts[6] <= 1L);
    }

    @Test
    public void splitRejectsInvalidInput() {
        try {
            Money.split(10L, 0);
            fail("zero parts must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
        try {
            Money.split(-1L, 2);
            fail("negative total must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    // ---------------------------------------------------------------- Dates

    @Test
    public void parseReadsIsoDates() {
        assertEquals("2026-02-28", Dates.format(Dates.parse("2026-02-28")));
        assertEquals("2028-02-29", Dates.format(Dates.parse("2028-02-29")));
    }

    @Test
    public void parseRejectsMalformedAndImpossibleDates() {
        String[] bad = {null, "", "2026-1-01", "26-01-01", "2026/01/01", "2026-13-01", "2026-02-30", "2026-aa-01", "2026-01-32"};
        for (int i = 0; i < bad.length; i++) {
            try {
                Dates.parse(bad[i]);
                fail("expected rejection of " + bad[i]);
            } catch (PiException e) {
                assertEquals(PiException.Code.VALIDATION, e.getCode());
            }
        }
    }

    @Test
    public void addDaysAndAddMonthsCrossBoundaries() {
        assertEquals("2027-01-01", Dates.format(Dates.addDays(Dates.parse("2026-12-31"), 1)));
        assertEquals("2026-02-28", Dates.format(Dates.addDays(Dates.parse("2026-03-01"), -1)));
        assertEquals("2027-02-28", Dates.format(Dates.addMonths(Dates.parse("2026-02-28"), 12)));
        assertEquals("2026-11-30", Dates.format(Dates.addMonths(Dates.parse("2026-08-30"), 3)));
    }

    @Test
    public void daysBetweenIsSignedAndIgnoresDaylightSaving() {
        Date a = Dates.parse("2026-03-01");
        Date b = Dates.parse("2026-04-01");
        assertEquals(31, Dates.daysBetween(a, b));
        assertEquals(-31, Dates.daysBetween(b, a));
        assertEquals(365, Dates.daysBetween(Dates.parse("2026-01-01"), Dates.parse("2027-01-01")));
        assertEquals(366, Dates.daysBetween(Dates.parse("2028-01-01"), Dates.parse("2029-01-01")));
        assertEquals(0, Dates.daysBetween(a, a));
    }

    @Test
    public void comparisonsFollowCalendarOrder() {
        Date early = Dates.parse("2026-01-09");
        Date late = Dates.parse("2026-01-10");
        assertTrue(Dates.isBefore(early, late));
        assertTrue(Dates.isAfter(late, early));
        assertFalse(Dates.isBefore(early, early));
        assertFalse(Dates.isAfter(early, early));
    }

    @Test
    public void formatOfNullIsEmpty() {
        assertEquals("", Dates.format(null));
    }

    // ---------------------------------------------------------------- Clock

    @Test
    public void fixedClockSitsAtTenInTheMorningOnTheGivenDay() {
        Clock.Fixed c = new Clock.Fixed("2026-06-15");
        assertEquals("2026-06-15", c.today().toString());
        assertEquals(10, new java.util.Date(c.now().getTime()).getHours());
        c.advanceMinutes(90);
        assertEquals(11, new java.util.Date(c.now().getTime()).getHours());
        assertEquals(30, new java.util.Date(c.now().getTime()).getMinutes());
        assertEquals("2026-06-15", c.today().toString());
    }

    @Test
    public void fixedClockCanBeMovedForwardAndBack() {
        Clock.Fixed c = new Clock.Fixed("2026-01-01");
        c.set("2027-03-04");
        assertEquals("2027-03-04", c.today().toString());
        c.set("2025-12-31");
        assertEquals("2025-12-31", c.today().toString());
    }

    @Test
    public void wallClockReturnsADateNotLaterThanTomorrow() {
        Clock.Wall w = new Clock.Wall();
        assertTrue(!w.today().after(Dates.addDays(new Date(System.currentTimeMillis()), 1)));
        assertTrue(w.now().getTime() > 0L);
    }

    // ---------------------------------------------------------------- PiException

    @Test
    public void factoriesCarryTheirCodes() {
        assertEquals(PiException.Code.VALIDATION, PiException.validation("x").getCode());
        assertEquals(PiException.Code.DENIED, PiException.denied("x").getCode());
        assertEquals(PiException.Code.AUTH, PiException.auth("x").getCode());
        assertEquals(PiException.Code.NOT_FOUND, PiException.notFound("x").getCode());
        assertEquals(PiException.Code.CONFLICT, PiException.conflict("x").getCode());
        assertEquals(PiException.Code.STATE, PiException.state("x").getCode());
        assertEquals(PiException.Code.INTERNAL, PiException.internal("x", new RuntimeException()).getCode());
    }

    @Test
    public void internalKeepsTheCause() {
        RuntimeException cause = new IllegalStateException("boom");
        PiException e = PiException.internal("wrapped", cause);
        assertEquals("wrapped", e.getMessage());
        assertTrue(e.getCause() == cause);
    }

    @Test
    public void codeEnumListsEveryKind() {
        assertEquals(Arrays.asList("VALIDATION", "DENIED", "AUTH", "NOT_FOUND", "CONFLICT", "STATE", "INTERNAL"),
                enumNames(PiException.Code.values()));
    }

    private static void assertRejected(String text) {
        try {
            Money.parse(text);
            fail("expected rejection of " + text);
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    private static void assertBpRejected(long cents, long bp) {
        try {
            Money.mulBp(cents, bp);
            fail("expected rejection of mulBp(" + cents + ", " + bp + ")");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    private static java.util.List<String> enumNames(Enum<?>[] values) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < values.length; i++) {
            out.add(values[i].name());
        }
        return out;
    }
}

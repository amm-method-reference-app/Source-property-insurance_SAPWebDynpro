package com.pi.reports;

import com.pi.core.PiException;
import com.pi.security.PasswordHasher;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** CSV escaping (including formula-injection defence) and password hashing rules. */
public class CsvAndHashTest {

    @Test
    public void plainValuesPassThroughUnchanged() {
        assertEquals("POL-000001", Csv.escape("POL-000001"));
        assertEquals("", Csv.escape(""));
        assertEquals("", Csv.escape(null));
    }

    @Test
    public void commasQuotesAndLineBreaksAreQuoted() {
        assertEquals("\"Smith, John\"", Csv.escape("Smith, John"));
        assertEquals("\"say \"\"hi\"\"\"", Csv.escape("say \"hi\""));
        assertEquals("\"line1\nline2\"", Csv.escape("line1\nline2"));
        assertEquals("\"a\rb\"", Csv.escape("a\rb"));
    }

    @Test
    public void formulaLeadingCharactersAreNeutralised() {
        assertEquals("'=SUM(A1)", Csv.escape("=SUM(A1)"));
        assertEquals("'+44 20 7946 0000", Csv.escape("+44 20 7946 0000"));
        assertEquals("'-10", Csv.escape("-10"));
        assertEquals("'@cmd", Csv.escape("@cmd"));
        assertEquals("'\tTAB", Csv.escape("\tTAB"));
    }

    @Test
    public void formulaNeutralisedValueIsAlsoQuotedWhenItHasAComma() {
        assertEquals("\"'=1,2\"", Csv.escape("=1,2"));
    }

    @Test
    public void interiorMinusSignsAreNotTreatedAsFormulas() {
        assertEquals("A-B", Csv.escape("A-B"));
        assertEquals("12-34", Csv.escape("12-34"));
    }

    @Test
    public void toCsvWritesHeaderThenRowsWithCrLf() {
        List<String> headers = Arrays.asList("No", "Name", "Premium");
        List<List<Object>> rows = new ArrayList<List<Object>>();
        rows.add(Arrays.<Object>asList("POL-000001", "Smith, J", 1234.5));
        rows.add(Arrays.<Object>asList("POL-000002", null, "=evil"));
        String csv = Csv.toCsv(headers, rows);
        assertEquals("No,Name,Premium\r\nPOL-000001,\"Smith, J\",1234.5\r\nPOL-000002,,'=evil\r\n", csv);
    }

    @Test
    public void emptyRowListYieldsOnlyTheHeader() {
        String csv = Csv.toCsv(Arrays.asList("A", "B"), new ArrayList<List<Object>>());
        assertEquals("A,B\r\n", csv);
    }

    @Test
    public void everyRowHasTheSameFieldCountWhenValuesContainCommas() {
        List<List<Object>> rows = new ArrayList<List<Object>>();
        rows.add(Arrays.<Object>asList("a,b", "c,d", "e"));
        String csv = Csv.toCsv(Arrays.asList("x", "y", "z"), rows);
        String[] lines = csv.split("\r\n");
        assertEquals("x,y,z", lines[0]);
        assertEquals("\"a,b\",\"c,d\",e", lines[1]);
    }

    // ---------------------------------------------------------------- hashing

    @Test
    public void hashIsDeterministicForTheSameSalt() {
        String salt = PasswordHasher.newSalt();
        String a = PasswordHasher.hash("Synthetic-Pass-1", salt);
        String b = PasswordHasher.hash("Synthetic-Pass-1", salt);
        assertEquals(a, b);
        assertEquals(64, a.length());
    }

    @Test
    public void saltsDifferBetweenUsers() {
        String s1 = PasswordHasher.newSalt();
        String s2 = PasswordHasher.newSalt();
        assertEquals(32, s1.length());
        assertNotEquals(s1, s2);
        assertNotEquals(PasswordHasher.hash("Synthetic-Pass-1", s1), PasswordHasher.hash("Synthetic-Pass-1", s2));
    }

    @Test
    public void verifyAcceptsOnlyTheRightPassword() {
        String salt = PasswordHasher.newSalt();
        String stored = PasswordHasher.hash("Right-Password-9", salt);
        assertTrue(PasswordHasher.verify("Right-Password-9", salt, stored));
        assertFalse(PasswordHasher.verify("Right-Password-8", salt, stored));
        assertFalse(PasswordHasher.verify("", salt, stored));
    }

    @Test
    public void verifyRejectsMissingOrTruncatedValues() {
        String salt = PasswordHasher.newSalt();
        String stored = PasswordHasher.hash("Right-Password-9", salt);
        assertFalse(PasswordHasher.verify(null, salt, stored));
        assertFalse(PasswordHasher.verify("Right-Password-9", null, stored));
        assertFalse(PasswordHasher.verify("Right-Password-9", salt, null));
        assertFalse(PasswordHasher.verify("Right-Password-9", salt, stored.substring(0, 10)));
    }

    @Test
    public void strengthRuleNeedsLengthLetterAndDigit() {
        PasswordHasher.checkStrength("abcdefgh12");
        assertWeak("short1");
        assertWeak("onlyletterssss");
        assertWeak("1234567890123");
        assertWeak(null);
    }

    @Test
    public void generatedPasswordsAlwaysPassTheStrengthRule() {
        for (int i = 0; i < 50; i++) {
            String p = PasswordHasher.generatePassword();
            assertEquals(12, p.length());
            PasswordHasher.checkStrength(p);
        }
    }

    @Test
    public void hashOfNullPasswordIsRejected() {
        try {
            PasswordHasher.hash(null, PasswordHasher.newSalt());
            fail("null password must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    @Test
    public void malformedSaltIsRejected() {
        try {
            PasswordHasher.hash("Right-Password-9", "xyz");
            fail("odd-length salt must be rejected");
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }

    private static void assertWeak(String password) {
        try {
            PasswordHasher.checkStrength(password);
            fail("expected weak: " + password);
        } catch (PiException e) {
            assertEquals(PiException.Code.VALIDATION, e.getCode());
        }
    }
}

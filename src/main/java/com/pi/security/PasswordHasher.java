package com.pi.security;

import com.pi.core.PiException;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;

/**
 * Per-user salted PBKDF2 (HMAC-SHA1, the PBKDF2 variant available in the Java 5/6 JCE of the NetWeaver 7.0 era).
 * Salt and hash are stored hex-encoded; verification recomputes the hash from the stored salt.
 */
public final class PasswordHasher {

    public static final int ITERATIONS = 20000;
    public static final int KEY_BITS = 256;
    public static final int SALT_BYTES = 16;
    public static final int MIN_LENGTH = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordHasher() {
    }

    public static String newSalt() {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        return toHex(salt);
    }

    public static String hash(String password, String saltHex) {
        if (password == null) {
            throw PiException.validation("Password is required");
        }
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), fromHex(saltHex), ITERATIONS, KEY_BITS);
            try {
                SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1");
                return toHex(f.generateSecret(spec).getEncoded());
            } finally {
                spec.clearPassword();
            }
        } catch (NoSuchAlgorithmException e) {
            throw PiException.internal("PBKDF2 not available", e);
        } catch (InvalidKeySpecException e) {
            throw PiException.internal("Cannot derive password hash", e);
        }
    }

    /** Constant-time comparison of the recomputed hash with the stored one. */
    public static boolean verify(String password, String saltHex, String expectedHashHex) {
        if (password == null || saltHex == null || expectedHashHex == null) {
            return false;
        }
        String actual = hash(password, saltHex);
        if (actual.length() != expectedHashHex.length()) {
            return false;
        }
        int diff = 0;
        for (int i = 0; i < actual.length(); i++) {
            diff |= actual.charAt(i) ^ expectedHashHex.charAt(i);
        }
        return diff == 0;
    }

    /** Policy: at least 10 characters with a letter and a digit. */
    public static void checkStrength(String password) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw PiException.validation("Password must be at least " + MIN_LENGTH + " characters");
        }
        boolean letter = false;
        boolean digit = false;
        for (int i = 0; i < password.length(); i++) {
            char c = password.charAt(i);
            if (Character.isLetter(c)) {
                letter = true;
            } else if (Character.isDigit(c)) {
                digit = true;
            }
        }
        if (!letter || !digit) {
            throw PiException.validation("Password must contain a letter and a digit");
        }
    }

    /** Random password for provisioning, drawn from an unambiguous alphabet, always passes checkStrength. */
    public static String generatePassword() {
        String letters = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
        String digits = "23456789";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i++) {
            String set = (i % 4 == 3) ? digits : letters;
            sb.append(set.charAt(RANDOM.nextInt(set.length())));
        }
        return sb.toString();
    }

    static String toHex(byte[] b) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[b.length * 2];
        for (int i = 0; i < b.length; i++) {
            int v = b[i] & 0xff;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0f];
        }
        return new String(out);
    }

    static byte[] fromHex(String s) {
        if (s == null || s.length() % 2 != 0) {
            throw PiException.validation("Malformed salt");
        }
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(s.charAt(i * 2), 16);
            int lo = Character.digit(s.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                throw PiException.validation("Malformed salt");
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }
}

package com.pi.core;

/**
 * Unchecked business or boundary error. The message is always safe to show to an end user
 * (it never contains SQL text, stack traces or secrets).
 */
public class PiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Machine-readable error category. */
    public enum Code {
        VALIDATION, DENIED, AUTH, NOT_FOUND, CONFLICT, STATE, INTERNAL
    }

    private final Code code;

    public PiException(Code code, String message) {
        super(message);
        this.code = code;
    }

    public PiException(Code code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public Code getCode() {
        return code;
    }

    public static PiException validation(String message) {
        return new PiException(Code.VALIDATION, message);
    }

    public static PiException denied(String message) {
        return new PiException(Code.DENIED, message);
    }

    public static PiException auth(String message) {
        return new PiException(Code.AUTH, message);
    }

    public static PiException notFound(String message) {
        return new PiException(Code.NOT_FOUND, message);
    }

    public static PiException conflict(String message) {
        return new PiException(Code.CONFLICT, message);
    }

    public static PiException state(String message) {
        return new PiException(Code.STATE, message);
    }

    public static PiException internal(String message, Throwable cause) {
        return new PiException(Code.INTERNAL, message, cause);
    }
}

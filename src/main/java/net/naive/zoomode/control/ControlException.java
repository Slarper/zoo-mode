package net.naive.zoomode.control;

/**
 * A controlled, machine-readable failure from {@link GameControl}.
 *
 * <p>The HTTP layer maps {@link #code()} to an HTTP status. Codes beginning with
 * {@code INVALID_} are request errors (400); {@link #NOT_READY} and
 * {@link #BUSY} are conflicts (409/429); {@link #SHUTTING_DOWN} is 503; other
 * codes are server errors (500).
 */
public final class ControlException extends RuntimeException {
    public static final String NOT_READY = "NOT_READY";
    public static final String BUSY = "BUSY";
    public static final String SHUTTING_DOWN = "SHUTTING_DOWN";
    public static final String INVALID_COMMAND = "INVALID_COMMAND";
    public static final String INVALID_FIELD = "INVALID_FIELD";
    public static final String SCREENSHOT_FAILED = "SCREENSHOT_FAILED";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    private final String code;

    public ControlException(String code, String message) {
        this(code, message, null);
    }

    public ControlException(String code, String message, Throwable cause) {
        super(message, cause);
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("code must not be blank");
        }
        this.code = code;
    }

    public String code() {
        return code;
    }
}

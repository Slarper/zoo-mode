package net.naive.zoomode.control;

import java.util.regex.Pattern;

/**
 * Validation and normalization shared by the HTTP layer and the Minecraft
 * implementation. Kept free of Minecraft and JSON types.
 */
public final class ControlRequests {
    public static final int MAX_COMMAND_LENGTH = 2048;
    public static final String DEFAULT_SCREENSHOT_NAME = "zoo-control.png";

    private static final Pattern SCREENSHOT_BASE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");

    private ControlRequests() {
    }

    /**
     * Normalizes a command for Minecraft's command dispatcher: trims surrounding
     * whitespace, removes one optional leading slash, and rejects empty or
     * multi-line input.
     */
    public static String normalizeCommand(String raw) {
        if (raw == null) {
            throw invalidCommand("command must be a string");
        }
        String command = raw.strip();
        if (command.startsWith("/")) {
            command = command.substring(1).stripLeading();
        }
        if (command.isEmpty()) {
            throw invalidCommand("command must not be empty");
        }
        if (command.length() > MAX_COMMAND_LENGTH) {
            throw invalidCommand("command is longer than " + MAX_COMMAND_LENGTH + " characters");
        }
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c < 0x20 || c == 0x7f || c == 0x00a7) {
                throw invalidCommand("command must not contain control characters, newlines, or section signs");
            }
        }
        return command;
    }

    /**
     * Normalizes a screenshot name to a plain PNG file name. The name is restricted
     * to ASCII letters, digits, dot, underscore and hyphen, so it can never escape
     * the {@code screenshots/} directory. A missing {@code .png} suffix is added;
     * the suffix is normalized to lower case.
     */
    public static String normalizeScreenshotName(String raw) {
        if (raw == null) {
            return DEFAULT_SCREENSHOT_NAME;
        }
        String name = raw.strip();
        if (name.isEmpty()) {
            throw invalidField("name must not be empty");
        }
        String base = name;
        if (base.length() >= 4 && base.regionMatches(true, base.length() - 4, ".png", 0, 4)) {
            base = base.substring(0, base.length() - 4);
        }
        if (!SCREENSHOT_BASE.matcher(base).matches()) {
            throw invalidField("name must match [A-Za-z0-9][A-Za-z0-9._-]{0,79} and must not contain path separators");
        }
        return base + ".png";
    }

    public static ControlException invalidCommand(String message) {
        return new ControlException(ControlException.INVALID_COMMAND, message);
    }

    public static ControlException invalidField(String message) {
        return new ControlException(ControlException.INVALID_FIELD, message);
    }
}

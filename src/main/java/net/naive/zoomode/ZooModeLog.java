package net.naive.zoomode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Logging helper so every Zoo Mode message is prefixed with {@code [zoomode]}.
 */
public final class ZooModeLog {
    public static final Logger LOG = LoggerFactory.getLogger(ZooModeMod.MODID);

    private ZooModeLog() {
    }

    public static void info(String format, Object... args) {
        LOG.info("[zoomode] " + format, args);
    }

    public static void warn(String format, Object... args) {
        LOG.warn("[zoomode] " + format, args);
    }

    public static void error(String format, Object... args) {
        LOG.error("[zoomode] " + format, args);
    }

    public static void debug(String format, Object... args) {
        LOG.debug("[zoomode] " + format, args);
    }
}

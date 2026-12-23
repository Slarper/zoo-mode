package net.naive.zoomode.config;

/**
 * Runtime configuration for Zoo Mode v0, read from JVM system properties.
 *
 * <p>There is no config file yet. The ModDevGradle client run sets the mode property from the
 * Gradle property {@code zooMode} (default {@code true} for this project's dev client) and
 * forwards {@code zooPort} to {@code zoomode.http.port}. The mod itself stays inert unless
 * {@code zoomode.enabled} is exactly {@code true} (case-insensitive).</p>
 *
 * <p>The port may be {@code 0} to request an ephemeral port; the actual port is published in the
 * discovery file at {@code <gameDir>/zoo-mode/control.json}.</p>
 *
 * @param enabled  whether the control plane and mode lifecycle may start
 * @param httpPort preferred loopback port, or 0 for an ephemeral port
 */
public record ZooModeConfig(boolean enabled, int httpPort) {
    public static final String ENABLED_PROPERTY = "zoomode.enabled";
    public static final String HTTP_PORT_PROPERTY = "zoomode.http.port";
    public static final int DEFAULT_HTTP_PORT = 25567;

    public ZooModeConfig {
        if (httpPort < 0 || httpPort > 65535) {
            throw new IllegalArgumentException("httpPort must be between 0 and 65535, got " + httpPort);
        }
    }

    /**
     * Reads the v0 properties. Invalid values fail loudly so a misconfigured launch cannot
     * silently bind the wrong port; the lifecycle catches the failure, logs it, and stays off.
     */
    public static ZooModeConfig fromSystemProperties() {
        String enabledValue = System.getProperty(ENABLED_PROPERTY, "false").trim();
        boolean enabled = enabledValue.equalsIgnoreCase("true");

        int port = DEFAULT_HTTP_PORT;
        String portValue = System.getProperty(HTTP_PORT_PROPERTY, "").trim();
        if (!portValue.isEmpty()) {
            try {
                port = Integer.parseInt(portValue);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(
                        HTTP_PORT_PROPERTY + " must be an integer TCP port, got '" + portValue + "'", e);
            }
        }
        return new ZooModeConfig(enabled, port);
    }
}

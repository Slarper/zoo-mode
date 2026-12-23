package net.naive.zoomode.control.http;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Immutable configuration for the local HTTP control plane.
 *
 * @param port          preferred TCP port; 0 asks the OS for an ephemeral port
 * @param token         per-run bearer token (at least 16 characters)
 * @param gameDirectory Minecraft game directory (used for discovery metadata)
 * @param discoveryFile where the AI reads the port and token from
 */
public record ControlServerConfig(int port, String token, Path gameDirectory, Path discoveryFile) {
    public static final int DEFAULT_PORT = 25567;
    public static final String DISCOVERY_RELATIVE_PATH = "zoo-mode/control.json";

    public ControlServerConfig {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("port must be between 0 and 65535");
        }
        Objects.requireNonNull(token, "token");
        token = token.strip();
        if (token.length() < 16) {
            throw new IllegalArgumentException("token must contain at least 16 characters");
        }
        gameDirectory = Objects.requireNonNull(gameDirectory, "gameDirectory").toAbsolutePath().normalize();
        discoveryFile = Objects.requireNonNull(discoveryFile, "discoveryFile").toAbsolutePath().normalize();
    }

    public static Path defaultDiscoveryFile(Path gameDirectory) {
        return gameDirectory.toAbsolutePath().normalize().resolve(DISCOVERY_RELATIVE_PATH);
    }

    public static ControlServerConfig forGameDirectory(Path gameDirectory, int port, String token) {
        return new ControlServerConfig(port, token, gameDirectory, defaultDiscoveryFile(gameDirectory));
    }
}

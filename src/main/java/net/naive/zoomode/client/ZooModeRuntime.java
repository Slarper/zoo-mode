package net.naive.zoomode.client;

import net.minecraft.client.Minecraft;
import net.naive.zoomode.ZooModeLog;
import net.naive.zoomode.config.ZooModeConfig;
import net.naive.zoomode.control.ControlObservability;
import net.naive.zoomode.control.ControlTokens;
import net.naive.zoomode.control.GameControl;
import net.naive.zoomode.control.http.ControlHttpServer;
import net.naive.zoomode.control.http.ControlServerConfig;
import net.naive.zoomode.control.minecraft.MinecraftGameControl;
import net.naive.zoomode.input.MinecraftInputLock;

/**
 * Mode-enable lifecycle owner for the standalone Zoo Mode client mod.
 *
 * <p>Lifecycle:
 * <ol>
 *   <li>{@code ClientStartedEvent}: if {@code zoomode.enabled=true}, install the local-input
 *       lock, construct the Minecraft {@link GameControl}, start the loopback HTTP control
 *       server, and publish the discovery file. All of this happens before the first world tick,
 *       so discovery and health exist before world entry.</li>
 *   <li>{@code ClientPlayerNetworkEvent.LoggingIn}: remember that a new world session began. The
 *       lock is not engaged yet because the level loading screen is still up.</li>
 *   <li>first {@code ClientTickEvent.Post} with a local player, a level, and no active screen:
 *       engage the input lock. Waiting for the loading screen to disappear avoids replacing
 *       vanilla loading/transition screens.</li>
 *   <li>{@code ClientPlayerNetworkEvent.LoggingOut}: release the input lock; the client may return
 *       to the title screen. The control server stays up so status remains readable, but it cannot
 *       issue player commands until a world exists again.</li>
 *   <li>{@code ClientStoppingEvent} / {@code GameShuttingDownEvent}: close the HTTP server, release
 *       the input lock, and clear the observability source. This is mandatory: the JDK HttpServer
 *       dispatcher thread is non-daemon and would otherwise keep the JVM alive after the client
 *       loop exits. {@code ControlHttpServer.close()} also removes the discovery file and shuts
 *       down its executor.</li>
 * </ol>
 *
 * <p>The mode gate is the JVM property {@code zoomode.enabled}. The dev run configuration
 * sets it from Gradle property {@code zooMode} (default true for this project). Running the
 * mod anywhere else without the property leaves it inert.
 *
 * <p>The input lock and the game adapter publish their own status through
 * {@link ControlObservability}; this class only flips the mode-enabled bit on start/stop so status
 * snapshots carry it.
 */
public final class ZooModeRuntime {
    private static final Object LOCK = new Object();

    private static boolean active;
    private static boolean lockAttempted;
    private static ControlHttpServer httpServer;
    private static MinecraftInputLock inputLock;

    private ZooModeRuntime() {
    }

    /**
     * Called on the client thread from {@code ClientStartedEvent}. Idempotent; if the mode is
     * disabled or startup fails the client keeps running normally.
     */
    public static void start() {
        synchronized (LOCK) {
            if (active || httpServer != null || inputLock != null) {
                return;
            }
            ZooModeConfig config;
            try {
                config = ZooModeConfig.fromSystemProperties();
            } catch (Throwable failure) {
                ZooModeLog.error("Invalid Zoo Mode configuration; mode stays off", failure);
                return;
            }
            if (!config.enabled()) {
                ZooModeLog.info("Mode disabled (set -Dzoomode.enabled=true to enable)");
                return;
            }

            Minecraft minecraft = Minecraft.getInstance();
            // Minecraft.getInstance() is never null after its static initialisation, but guard
            // against an unusual early/shutdown call path so startup cannot crash the client.
            if (minecraft == null) {
                ZooModeLog.error("Client instance is not available yet; mode not started");
                return;
            }

            MinecraftInputLock lock = null;
            ControlHttpServer server = null;
            try {
                // Installing the lock registers its event guards but does not lock input yet.
                // Actual locking happens once a world and local player exist (LoggingIn).
                lock = MinecraftInputLock.install(minecraft);

                GameControl gameControl = new MinecraftGameControl();
                String token = ControlTokens.newToken();
                ControlServerConfig serverConfig = ControlServerConfig.forGameDirectory(
                        minecraft.gameDirectory.toPath(),
                        config.httpPort(),
                        token
                );
                server = ControlHttpServer.start(gameControl, serverConfig, ZooModeLog::info);
            } catch (Throwable failure) {
                ZooModeLog.error("Could not start Zoo Mode; mode stays off", failure);
                closeQuietly(server);
                closeQuietly(lock);
                return;
            }

            httpServer = server;
            inputLock = lock;
            active = true;
            ControlObservability.setModeEnabled(true);
            ZooModeLog.info("Mode enabled; control API {}; discovery {}", server.baseUrl(), server.discoveryFile());

            // A world normally does not exist yet at ClientStartedEvent. If one already does,
            // the tick listener will lock as soon as the loading screen is gone.
        }
    }

    /**
     * Called on the client thread when the local player joins a world/server. The world is
     * still loading here (the loading/transition screen is up), so the actual lock is deferred
     * until {@link #onClientTick()} sees the loading screen gone.
     */
    public static void onPlayerLoggedIn() {
        synchronized (LOCK) {
            lockAttempted = false;
        }
    }

    /**
     * Called on the client thread once per client tick. Engages the input lock as soon as the
     * world is actually playable: local player and level present, and no loading/transition
     * screen left. This is deliberately not done in {@code LoggingIn}, which fires before the
     * loading screen finishes; the input lock refuses to replace system loading screens.
     */
    public static void onClientTick() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        synchronized (LOCK) {
            if (!active || lockAttempted) {
                return;
            }
            MinecraftInputLock lock = inputLock;
            if (lock == null || lock.isLocked()) {
                return;
            }
            if (minecraft.player == null || minecraft.level == null) {
                return;
            }
            if (minecraft.gui.screen() != null) {
                // Loading, transition, or title screen. Wait for normal in-world play.
                return;
            }
            lockAttempted = true;
            lock.lock("world loaded").whenComplete((status, failure) -> {
                if (failure != null) {
                    ZooModeLog.warn("Could not engage the local input lock: {}", failure.getMessage());
                }
            });
        }
    }

    /**
     * Called on the client thread when the local player leaves a world/server.
     */
    public static void onPlayerLoggedOut() {
        synchronized (LOCK) {
            lockAttempted = false;
            MinecraftInputLock lock = inputLock;
            if (!active || lock == null) {
                return;
            }
            if (!lock.isLocked()) {
                return;
            }
            lock.unlock("player left world").whenComplete((status, failure) -> {
                if (failure != null) {
                    ZooModeLog.warn("Could not release input lock after logout", failure);
                }
            });
        }
    }

    /**
     * Tears down the mode. Idempotent; safe from any shutdown event and from repeated events.
     */
    public static void stop() {
        synchronized (LOCK) {
            ControlHttpServer server = httpServer;
            MinecraftInputLock lock = inputLock;
            httpServer = null;
            inputLock = null;
            active = false;
            lockAttempted = false;

            closeQuietly(server);
            closeQuietly(lock);
            ControlObservability.setModeEnabled(false);
        }
    }

    public static boolean isActive() {
        synchronized (LOCK) {
            return active;
        }
    }

    private static void closeQuietly(ControlHttpServer server) {
        if (server == null) {
            return;
        }
        try {
            server.close();
        } catch (Throwable failure) {
            ZooModeLog.warn("Error closing the control HTTP server", failure);
        }
    }

    private static void closeQuietly(MinecraftInputLock lock) {
        if (lock == null) {
            return;
        }
        try {
            lock.close();
        } catch (Throwable failure) {
            ZooModeLog.warn("Error closing the local-input lock", failure);
        }
    }
}

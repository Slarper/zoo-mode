package net.naive.zoomode.control.minecraft;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.util.Util;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.LevelResource;
import net.naive.zoomode.control.CommandReceipt;
import net.naive.zoomode.control.ControlException;
import net.naive.zoomode.control.ControlObservability;
import net.naive.zoomode.control.ControlRequests;
import net.naive.zoomode.control.GameControl;
import net.naive.zoomode.control.GameStatus;
import net.naive.zoomode.control.QuitReceipt;
import net.naive.zoomode.control.ScreenshotReceipt;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Minecraft implementation of {@link GameControl}.
 *
 * <p>Every lambda that touches Minecraft state is submitted through
 * {@link Minecraft#execute(Runnable)}, so it runs on the client main thread. The
 * transport threads only resolve the singleton and enqueue work; they never read or
 * write player/world/render state themselves.
 */
public final class MinecraftGameControl implements GameControl {
    /**
     * Grace period between reporting "shutdown scheduled" and calling
     * {@link Minecraft#stop()}. This gives the HTTP handler time to flush its JSON
     * response before the event loop exits. The delay is measured on a daemon
     * scheduler; the actual {@code stop()} call still runs through Minecraft's
     * executor on the client main thread.
     */
    private static final long QUIT_GRACE_MILLIS = 750L;

    private static final ScheduledExecutorService QUIT_SCHEDULER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "zoo-control-quit");
                thread.setDaemon(true);
                return thread;
            });

    private static volatile GameStatus cachedStatus = GameStatus.starting(
            false, GameStatus.InputLockInfo.ZERO, GameStatus.Telemetry.ZERO);

    @Override
    public CompletableFuture<GameStatus> status() {
        CompletableFuture<GameStatus> future = new CompletableFuture<>();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            future.complete(GameStatus.starting(
                    ControlObservability.modeEnabled(),
                    GameStatus.InputLockInfo.ZERO,
                    telemetry()));
            return future;
        }
        try {
            minecraft.execute(() -> {
                try {
                    GameStatus status = snapshot(minecraft);
                    cachedStatus = status;
                    future.complete(status);
                } catch (Throwable failure) {
                    future.completeExceptionally(internal("Could not capture client status", failure));
                }
            });
        } catch (Throwable failure) {
            future.completeExceptionally(internal("Could not schedule status on the client thread", failure));
        }
        return future;
    }

    @Override
    public GameStatus lastKnownStatus() {
        return cachedStatus;
    }

    /**
     * Refreshes the cached snapshot. Must only be called on the client main thread;
     * the telemetry tick listener uses it.
     */
    public static void updateCachedStatus() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        try {
            cachedStatus = snapshot(minecraft);
        } catch (Throwable ignored) {
            // Keep the last good snapshot; status() will surface the failure.
        }
    }

    @Override
    public CompletableFuture<CommandReceipt> executeCommand(String rawCommand) {
        CompletableFuture<CommandReceipt> future = new CompletableFuture<>();
        final String command;
        try {
            command = ControlRequests.normalizeCommand(rawCommand);
        } catch (ControlException invalid) {
            future.completeExceptionally(invalid);
            return future;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            future.completeExceptionally(new ControlException(
                    ControlException.NOT_READY, "Minecraft is not initialized; no command was sent."));
            return future;
        }
        try {
            minecraft.execute(() -> {
                try {
                    ClientPacketListener connection = minecraft.getConnection();
                    if (connection == null) {
                        future.completeExceptionally(new ControlException(
                                ControlException.NOT_READY,
                                "The client is not in a world (title screen or disconnecting); no command was sent."));
                        return;
                    }
                    // The same path as typing the command into chat: client-side commands are
                    // handled locally by NeoForge, everything else is sent to the server.
                    connection.sendCommand(command);
                    future.complete(new CommandReceipt(command, Instant.now()));
                } catch (Throwable failure) {
                    future.completeExceptionally(internal("Could not submit command", failure));
                }
            });
        } catch (Throwable failure) {
            future.completeExceptionally(internal("Could not schedule command on the client thread", failure));
        }
        return future;
    }

    @Override
    public CompletableFuture<ScreenshotReceipt> takeScreenshot(String rawFileName) {
        CompletableFuture<ScreenshotReceipt> future = new CompletableFuture<>();
        final String fileName;
        try {
            fileName = ControlRequests.normalizeScreenshotName(rawFileName);
        } catch (ControlException invalid) {
            future.completeExceptionally(invalid);
            return future;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            future.completeExceptionally(new ControlException(
                    ControlException.NOT_READY, "Minecraft is not initialized; no screenshot was taken."));
            return future;
        }
        try {
            minecraft.execute(() -> {
                try {
                    RenderTarget target = minecraft.gameRenderer.mainRenderTarget();
                    if (target == null) {
                        future.completeExceptionally(new ControlException(
                                ControlException.SCREENSHOT_FAILED,
                                "Minecraft has no main render target yet."));
                        return;
                    }
                    // Minecraft's own framebuffer capture. The callback runs on the render
                    // thread once the GPU copy has completed. Writing the PNG happens on the
                    // I/O pool, matching vanilla Screenshot.grab().
                    Screenshot.takeScreenshot(target, 1, image -> {
                        try {
                            Util.ioPool().execute(() -> writeScreenshot(minecraft, fileName, image, future));
                        } catch (Throwable failure) {
                            image.close();
                            future.completeExceptionally(internal("Could not schedule screenshot write", failure));
                        }
                    });
                } catch (Throwable failure) {
                    future.completeExceptionally(new ControlException(
                            ControlException.SCREENSHOT_FAILED,
                            "Minecraft screenshot capture failed: " + messageOf(failure), failure));
                }
            });
        } catch (Throwable failure) {
            future.completeExceptionally(internal("Could not schedule screenshot on the client thread", failure));
        }
        return future;
    }

    @Override
    public CompletableFuture<QuitReceipt> quit() {
        CompletableFuture<QuitReceipt> future = new CompletableFuture<>();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            future.completeExceptionally(new ControlException(
                    ControlException.NOT_READY, "Minecraft is not initialized; nothing to quit."));
            return future;
        }
        try {
            minecraft.execute(() -> {
                try {
                    if (!minecraft.isRunning()) {
                        future.complete(new QuitReceipt(Instant.now()));
                        return;
                    }
                    QUIT_SCHEDULER.schedule(() -> {
                        try {
                            minecraft.execute(() -> {
                                if (minecraft.isRunning()) {
                                    minecraft.stop();
                                }
                            });
                        } catch (Throwable ignored) {
                            // The client is already tearing down.
                        }
                    }, QUIT_GRACE_MILLIS, TimeUnit.MILLISECONDS);
                    future.complete(new QuitReceipt(Instant.now()));
                } catch (Throwable failure) {
                    future.completeExceptionally(new ControlException(
                            ControlException.INTERNAL_ERROR,
                            "Could not schedule client shutdown: " + messageOf(failure), failure));
                }
            });
        } catch (Throwable failure) {
            future.completeExceptionally(internal("Could not schedule quit on the client thread", failure));
        }
        return future;
    }

    private static GameStatus snapshot(Minecraft minecraft) {
        String version = SharedConstants.getCurrentVersion().name();
        boolean singleplayer = minecraft.hasSingleplayerServer();
        int fps = minecraft.getFps();
        boolean modeEnabled = ControlObservability.modeEnabled();
        GameStatus.InputLockInfo inputLock = inputLockInfo();
        GameStatus.Telemetry telemetry = telemetry();
        GameStatus.WorldInfo world = worldInfo(minecraft);
        LocalPlayer player = minecraft.player;
        if (player == null) {
            // World identity and counters are only exposed for an in-game player. The
            // verification contract requires worldId to be null outside in_game.
            return GameStatus.menu(modeEnabled, inputLock, version, singleplayer, null, telemetry, fps);
        }
        GameType gameMode = player.gameMode();
        GameStatus.PlayerInfo info = new GameStatus.PlayerInfo(
                player.getName().getString(),
                player.getUUID().toString(),
                player.level().dimension().identifier().toString(),
                new GameStatus.Position(player.getX(), player.getY(), player.getZ()),
                new GameStatus.Rotation(player.getYRot(), player.getXRot()),
                player.onGround(),
                player.getHealth(),
                gameMode == null ? null : gameMode.getSerializedName(),
                player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)
        );
        return GameStatus.inGame(modeEnabled, inputLock, version, singleplayer, world, info, telemetry, fps);
    }

    private static GameStatus.InputLockInfo inputLockInfo() {
        ControlObservability.InputLockSnapshot snapshot = ControlObservability.inputLockSnapshot();
        return new GameStatus.InputLockInfo(
                snapshot.locked(),
                snapshot.lockTransitions(),
                snapshot.unlockTransitions(),
                snapshot.suppressedKeyPresses(),
                snapshot.suppressedKeyReleases(),
                snapshot.suppressedCharacterInputs(),
                snapshot.suppressedMouseButtons(),
                snapshot.suppressedMouseMoves(),
                snapshot.suppressedMouseScrolls(),
                snapshot.suppressedFileDrops(),
                snapshot.suppressedScreenOpenings(),
                snapshot.suppressedPauseTransitions()
        );
    }

    private static GameStatus.Telemetry telemetry() {
        return new GameStatus.Telemetry(
                ControlObservability.clientTicks(),
                ControlObservability.renderedFrames());
    }

    private static GameStatus.WorldInfo worldInfo(Minecraft minecraft) {
        String worldId = null;
        String worldName = null;
        Long serverTicks = null;
        MinecraftServer integratedServer = minecraft.getSingleplayerServer();
        if (integratedServer != null) {
            try {
                worldName = integratedServer.getWorldData().getLevelName();
                Path levelData = integratedServer.getWorldPath(LevelResource.LEVEL_DATA_FILE);
                Path saveDirectory = levelData.getParent();
                if (saveDirectory != null && saveDirectory.getFileName() != null) {
                    worldId = saveDirectory.getFileName().toString();
                }
                serverTicks = (long) integratedServer.getTickCount();
            } catch (RuntimeException ignored) {
                // World is mid-transition; report what is safely available.
            }
        }
        if (worldId == null) {
            ServerData currentServer = minecraft.getCurrentServer();
            if (currentServer != null) {
                worldId = currentServer.ip;
                if (worldName == null) {
                    worldName = currentServer.name;
                }
            }
        }
        Long worldTime = null;
        if (minecraft.level != null) {
            try {
                worldTime = minecraft.level.getGameTime();
            } catch (RuntimeException ignored) {
                // Level is mid-transition.
            }
        }
        if (worldId == null && worldName == null && serverTicks == null && worldTime == null) {
            return null;
        }
        return new GameStatus.WorldInfo(worldId, worldName, serverTicks, worldTime);
    }

    private static void writeScreenshot(
            Minecraft minecraft,
            String fileName,
            NativeImage image,
            CompletableFuture<ScreenshotReceipt> future
    ) {
        Path temporary = null;
        try {
            Path gameDirectory = minecraft.gameDirectory.toPath().toAbsolutePath().normalize();
            Path screenshotDirectory = gameDirectory.resolve("screenshots");
            Files.createDirectories(screenshotDirectory);
            Path target = screenshotDirectory.resolve(fileName).normalize();
            if (!target.startsWith(screenshotDirectory)) {
                throw new IOException("Screenshot path escaped the screenshots directory");
            }
            temporary = screenshotDirectory.resolve("." + fileName + "." + UUID.randomUUID() + ".tmp");
            try (NativeImage capture = image) {
                capture.writeToFile(temporary.toFile());
                int width = capture.getWidth();
                int height = capture.getHeight();
                long bytes = Files.size(temporary);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                temporary = null;
                future.complete(new ScreenshotReceipt(
                        fileName,
                        "screenshots/" + fileName,
                        target,
                        width,
                        height,
                        bytes,
                        Instant.now()
                ));
            }
        } catch (Throwable failure) {
            future.completeExceptionally(new ControlException(
                    ControlException.SCREENSHOT_FAILED,
                    "Could not write screenshot: " + messageOf(failure), failure));
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException ignored) {
                    // Best-effort cleanup of a partial PNG.
                }
            }
        }
    }

    private static ControlException internal(String message, Throwable failure) {
        return new ControlException(ControlException.INTERNAL_ERROR, message + ": " + messageOf(failure), failure);
    }

    private static String messageOf(Throwable failure) {
        if (failure == null) {
            return "unknown failure";
        }
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getName() : message;
    }
}

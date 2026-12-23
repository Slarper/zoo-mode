package net.naive.zoomode.control;

import java.util.concurrent.CompletableFuture;

/**
 * The single seam between the HTTP transport and the Minecraft client.
 *
 * <p>Implementations MUST schedule every access to Minecraft state on the client
 * main thread (for example through {@code Minecraft#execute}). The HTTP layer calls
 * these methods from transport threads and never touches Minecraft itself.
 *
 * <p>All methods are asynchronous. An implementation may complete a future
 * exceptionally with a {@link ControlException} to report a controlled failure
 * (for example {@link ControlException#NOT_READY} when no player is in a world).
 */
public interface GameControl {
    /**
     * Captures a fresh status snapshot on the client main thread.
     */
    CompletableFuture<GameStatus> status();

    /**
     * @return the most recent snapshot computed on the client main thread. This is
     *         non-blocking and may lag by one client tick; it lets the liveness
     *         endpoint answer while the client thread is busy loading a world.
     */
    GameStatus lastKnownStatus();

    /**
     * Submits a vanilla command on the client main thread. The command has already
     * been validated and must not include the leading slash.
     *
     * <p>This follows the normal client command path: client-side commands are
     * dispatched locally, everything else is sent to the server. Completion only
     * means the command was handed to Minecraft, not that the server accepted or
     * executed it.
     */
    CompletableFuture<CommandReceipt> executeCommand(String command);

    /**
     * Captures the current render target with Minecraft's own screenshot API and
     * writes it as a PNG to {@code <gameDir>/screenshots/<fileName>} on a background
     * I/O worker. The file name has already been validated by the transport.
     */
    CompletableFuture<ScreenshotReceipt> takeScreenshot(String fileName);

    /**
     * Schedules a clean client shutdown through Minecraft's own executor. The
     * returned future completes once shutdown has been scheduled; the process exits
     * shortly afterwards.
     */
    CompletableFuture<QuitReceipt> quit();
}

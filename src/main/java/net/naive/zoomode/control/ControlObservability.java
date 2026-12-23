package net.naive.zoomode.control;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Process-wide observability hooks feeding {@link GameStatus}.
 *
 * <p>This class is Minecraft-free so the HTTP transport can depend on it. The
 * owner of each subsystem installs a source or bumps the counters; the status
 * snapshot reads them on the client main thread. With no owner installed, the
 * input-lock values are false/zero and the loop counters are zero.
 *
 * <p>Input lock: call {@link #setInputLockSource(InputLockSource)} once with a
 * supplier over the applied lock state. The supplier will be invoked on the client
 * main thread.
 */
public final class ControlObservability {
    /**
     * Minimal input-lock observation supplied by the input owner. Field names mirror
     * the control API so no translation layer is needed.
     */
    public record InputLockSnapshot(
            boolean locked,
            long lockTransitions,
            long unlockTransitions,
            long suppressedKeyPresses,
            long suppressedKeyReleases,
            long suppressedCharacterInputs,
            long suppressedMouseButtons,
            long suppressedMouseMoves,
            long suppressedMouseScrolls,
            long suppressedFileDrops,
            long suppressedScreenOpenings,
            long suppressedPauseTransitions
    ) {
        public static final InputLockSnapshot NONE = new InputLockSnapshot(
                false, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
    }

    /**
     * Supplies the applied local-input-lock state. Must be safe to call from the
     * client main thread and must not block.
     */
    @FunctionalInterface
    public interface InputLockSource {
        InputLockSnapshot snapshot();
    }

    private static final InputLockSource NO_INPUT_LOCK = () -> InputLockSnapshot.NONE;
    private static final AtomicReference<InputLockSource> INPUT_LOCK_SOURCE =
            new AtomicReference<>(NO_INPUT_LOCK);
    private static final AtomicBoolean MODE_ENABLED = new AtomicBoolean(false);
    private static final AtomicLong CLIENT_TICKS = new AtomicLong();
    private static final AtomicLong RENDERED_FRAMES = new AtomicLong();

    private ControlObservability() {
    }

    /**
     * Installs (or clears, with {@code null}) the input-lock status source.
     */
    public static void setInputLockSource(InputLockSource source) {
        INPUT_LOCK_SOURCE.set(source == null ? NO_INPUT_LOCK : source);
    }

    /**
     * @return the current input-lock snapshot, or an all-zero snapshot if the
     * source throws or has not been installed
     */
    public static InputLockSnapshot inputLockSnapshot() {
        try {
            InputLockSnapshot snapshot = INPUT_LOCK_SOURCE.get().snapshot();
            return snapshot == null ? InputLockSnapshot.NONE : snapshot;
        } catch (RuntimeException failure) {
            return InputLockSnapshot.NONE;
        }
    }

    /**
     * Set by the runtime owner once the explicit Zoo Mode/dev-control gate has
     * been evaluated.
     */
    public static void setModeEnabled(boolean enabled) {
        MODE_ENABLED.set(enabled);
    }

    public static boolean modeEnabled() {
        return MODE_ENABLED.get();
    }

    /**
     * Called by the single client-tick listener. Monotonic for the process lifetime.
     */
    public static void onClientTick() {
        CLIENT_TICKS.incrementAndGet();
    }

    /**
     * Called by the single render-frame listener. Monotonic for the process lifetime.
     */
    public static void onRenderedFrame() {
        RENDERED_FRAMES.incrementAndGet();
    }

    public static long clientTicks() {
        return CLIENT_TICKS.get();
    }

    public static long renderedFrames() {
        return RENDERED_FRAMES.get();
    }
}

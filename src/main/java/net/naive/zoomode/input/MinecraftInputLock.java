package net.naive.zoomode.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.logging.LogUtils;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.naive.zoomode.control.ControlObservability;
import net.neoforged.neoforge.common.NeoForge;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Minecraft implementation of {@link LocalInputLock}.
 *
 * <p>Lifecycle: construct (or call {@link #install(Minecraft)}) on the client
 * side once a {@link Minecraft} instance exists. The object registers its own
 * NeoForge event guards and must be closed when the runtime is torn down. The
 * object does not start an HTTP server and does not implement the command,
 * screenshot or quit adapter; those stay on the existing {@code GameControl}
 * seam.
 *
 * <p>What is locked:
 * <ul>
 *   <li>The active screen is replaced by {@link InputLockScreen}, which consumes
 *       all key/char/IME/mouse input and never pauses.</li>
 *   <li>Screen input and mouse-button events are cancelled (defence in depth).</li>
 *   <li>The cursor is released, so local mouse motion cannot turn the player.</li>
 *   <li>The pre-screen global mappings (fullscreen, screenshot, friends, debug
 *       crash/modifier), the narrator hotkey option, and focus-loss auto-pausing
 *       are temporarily disabled; they are restored on unlock and on orderly
 *       client stop.</li>
 *   <li>All key mappings are released when the lock is applied.</li>
 * </ul>
 *
 * <p>What is not handled here: controller/gamepad mods that bypass Minecraft's
 * screen/handler paths, OS-level input injection, and window management. See the
 * module's documentation.
 *
 * <p>Request futures complete after the transition runs on the client thread.
 * Minecraft state is only mutated from that thread.
 */
public final class MinecraftInputLock implements LocalInputLock, AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicReference<MinecraftInputLock> ACTIVE = new AtomicReference<>();

    private final Minecraft minecraft;
    private final InputLockEvents events;

    private volatile boolean locked;
    private volatile String reason = "";
    private volatile String previousScreenClass = "";
    private volatile boolean closed;

    private final AtomicLong lockTransitions = new AtomicLong();
    private final AtomicLong unlockTransitions = new AtomicLong();
    private final AtomicLong suppressedKeyPresses = new AtomicLong();
    private final AtomicLong suppressedKeyReleases = new AtomicLong();
    private final AtomicLong suppressedCharacterInputs = new AtomicLong();
    private final AtomicLong suppressedMouseButtons = new AtomicLong();
    private final AtomicLong suppressedMouseMoves = new AtomicLong();
    private final AtomicLong suppressedMouseScrolls = new AtomicLong();
    private final AtomicLong suppressedFileDrops = new AtomicLong();
    private final AtomicLong suppressedScreenOpenings = new AtomicLong();
    private final AtomicLong suppressedPauseTransitions = new AtomicLong();

    /** Global mappings handled before the active screen, saved while locked. */
    private @Nullable Map<KeyMapping, InputConstants.Key> suppressedGlobalMappings;
    private boolean narratorHotkeySuppressed;
    private boolean narratorHotkeyWasEnabled;
    private boolean pauseOnLostFocusSuppressed;
    private boolean pauseOnLostFocusWasEnabled;

    /**
     * Creates the lock and registers its event guards.
     *
     * @param minecraft client instance, must be created on the client side
     */
    public MinecraftInputLock(Minecraft minecraft) {
        this.minecraft = Objects.requireNonNull(minecraft, "minecraft");
        this.events = new InputLockEvents(this);
        NeoForge.EVENT_BUS.register(this.events);
        ACTIVE.set(this);
        // Single observability adapter: the status snapshot (state + all counters)
        // is read by the control plane through ControlObservability.
        ControlObservability.setInputLockSource(this::observabilitySnapshot);
    }

    /**
     * Convenience factory matching the runtime's client-lifecycle wiring.
     */
    public static MinecraftInputLock install(Minecraft minecraft) {
        return new MinecraftInputLock(minecraft);
    }

    @Override
    public CompletableFuture<InputLockStatus> lock(String reason) {
        return submit(() -> this.applyLock(reason));
    }

    @Override
    public CompletableFuture<InputLockStatus> unlock(String reason) {
        return submit(() -> this.applyUnlock(reason));
    }

    @Override
    public InputLockStatus status() {
        return new InputLockStatus(
                this.locked,
                this.reason,
                this.previousScreenClass,
                new InputLockCounters(
                        this.lockTransitions.get(),
                        this.unlockTransitions.get(),
                        this.suppressedKeyPresses.get(),
                        this.suppressedKeyReleases.get(),
                        this.suppressedCharacterInputs.get(),
                        this.suppressedMouseButtons.get(),
                        this.suppressedMouseMoves.get(),
                        this.suppressedMouseScrolls.get(),
                        this.suppressedFileDrops.get(),
                        this.suppressedScreenOpenings.get(),
                        this.suppressedPauseTransitions.get()
                )
        );
    }

    /**
     * Adapter for {@link ControlObservability}. Keeps the detailed counters in this
     * module and projects them into the control plane's Minecraft-free snapshot.
     */
    private ControlObservability.InputLockSnapshot observabilitySnapshot() {
        InputLockStatus current = status();
        InputLockCounters counters = current.counters();
        return new ControlObservability.InputLockSnapshot(
                current.locked(),
                counters.lockTransitions(),
                counters.unlockTransitions(),
                counters.suppressedKeyPresses(),
                counters.suppressedKeyReleases(),
                counters.suppressedCharacterInputs(),
                counters.suppressedMouseButtons(),
                counters.suppressedMouseMoves(),
                counters.suppressedMouseScrolls(),
                counters.suppressedFileDrops(),
                counters.suppressedScreenOpenings(),
                counters.suppressedPauseTransitions()
        );
    }

    @Override
    public boolean isLocked() {
        return this.locked;
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        try {
            this.minecraft.execute(() -> {
                try {
                    if (this.locked) {
                        this.applyUnlock("input lock closed");
                    }
                } finally {
                    NeoForge.EVENT_BUS.unregister(this.events);
                    if (ACTIVE.compareAndSet(this, null)) {
                        ControlObservability.setInputLockSource(null);
                    }
                }
            });
        } catch (Throwable failure) {
            LOGGER.warn("Could not schedule input-lock teardown", failure);
        }
    }

    private CompletableFuture<InputLockStatus> submit(Transition transition) {
        CompletableFuture<InputLockStatus> future = new CompletableFuture<>();
        if (this.closed) {
            future.completeExceptionally(new IllegalStateException("The input lock has been closed"));
            return future;
        }
        try {
            if (this.minecraft.isSameThread()) {
                // Already on the client thread: apply now instead of queueing behind the
                // current client task. This closes the startup/login race window where a
                // LoggingIn handler calls lock() and the world keeps ticking for a few more
                // tasks before the queued transition runs.
                try {
                    future.complete(transition.apply());
                } catch (Throwable failure) {
                    future.completeExceptionally(failure);
                }
            } else {
                this.minecraft.execute(() -> {
                    try {
                        future.complete(transition.apply());
                    } catch (Throwable failure) {
                        future.completeExceptionally(failure);
                    }
                });
            }
        } catch (Throwable failure) {
            future.completeExceptionally(failure);
        }
        return future;
    }

    private InputLockStatus applyLock(@Nullable String requestedReason) {
        String normalizedReason = normalizeReason(requestedReason);
        if (this.locked) {
            if (!normalizedReason.isEmpty()) {
                this.reason = normalizedReason;
            }
            return status();
        }

        // Refusing to lock during startup/world-loading keeps loading screens and
        // connection screens usable. The runtime must engage the lock once a world
        // is actually present.
        if (this.minecraft.level == null || this.minecraft.player == null) {
            throw new IllegalStateException(
                    "Cannot lock local input before a world and local player are loaded");
        }

        Screen previous = this.minecraft.gui.screen();
        String previousClass = previous == null ? "" : previous.getClass().getName();

        this.statementsBeforeScreenChange();
        this.previousScreenClass = previousClass;
        this.reason = normalizedReason;
        this.locked = true;

        InputLockScreen lockScreen = new InputLockScreen(this);
        try {
            this.minecraft.gui.setScreen(lockScreen);
            if (this.minecraft.gui.screen() != lockScreen) {
                throw new IllegalStateException(
                        "The input-lock screen was not installed (another screen listener vetoed it)");
            }
        } catch (RuntimeException | Error failure) {
            this.locked = false;
            this.restoreGlobalMappings();
            throw failure;
        }

        this.lockTransitions.incrementAndGet();
        LOGGER.info("Local input locked (previous screen: {})", previousClass.isEmpty() ? "none" : previousClass);
        return status();
    }

    private InputLockStatus applyUnlock(@Nullable String requestedReason) {
        if (!this.locked) {
            return status();
        }

        String normalizedReason = normalizeReason(requestedReason);
        this.locked = false;
        this.reason = normalizedReason;
        this.restoreGlobalMappings();

        // A normal unlock returns to gameplay. The previous screen is deliberately
        // not restored: it could be a stale chat/inventory/menu from before the lock.
        if (this.minecraft.gui.screen() instanceof InputLockScreen) {
            this.minecraft.gui.setScreen(null);
        }

        this.unlockTransitions.incrementAndGet();
        LOGGER.info("Local input released");
        return status();
    }

    /**
     * Releases stuck key state and mouse capture before the screen replacement.
     * {@code Gui.setScreen} does this too when it installs the lock screen; doing it
     * first also covers a failed screen swap and makes the transition deterministic.
     */
    private void statementsBeforeScreenChange() {
        if (this.minecraft.mouseHandler.isMouseGrabbed()) {
            this.minecraft.mouseHandler.releaseMouse();
        }
        KeyMapping.releaseAll();
        this.suppressGlobalMappings();
    }

    /**
     * Disables the mappings Minecraft processes before handing a key event to the
     * active screen. Without this a lock screen can still allow F11, the screenshot
     * key, the friends screen, or the F3+C debug-crash chord.
     */
    private void suppressGlobalMappings() {
        if (this.suppressedGlobalMappings != null) {
            return;
        }

        Map<KeyMapping, InputConstants.Key> saved = new LinkedHashMap<>();
        saveAndUnbind(saved, this.minecraft.options.keyFullscreen);
        saveAndUnbind(saved, this.minecraft.options.keyScreenshot);
        saveAndUnbind(saved, this.minecraft.options.keyFriends);
        saveAndUnbind(saved, this.minecraft.options.keyDebugModifier);
        saveAndUnbind(saved, this.minecraft.options.keyDebugCrash);
        this.suppressedGlobalMappings = saved;

        // Ctrl+B is hard-coded in KeyboardHandler rather than a KeyMapping. Disable
        // the option so the narrator-hotkey toggle is not handled before the screen.
        this.narratorHotkeyWasEnabled = this.minecraft.options.narratorHotkey().get();
        this.minecraft.options.narratorHotkey().set(false);
        this.narratorHotkeySuppressed = true;

        // Defeat the singleplayer pause-on-focus-loss path at its source. The lock
        // screen already makes Gui.setPauseScreen a no-op and the pause-change event
        // veto catches lockout/pause overlays, but disabling this option while locked
        // means Minecraft.pauseIfInactive does not even call pauseGame() when the
        // window is unfocused, and the user's preference is restored on unlock.
        this.pauseOnLostFocusWasEnabled = this.minecraft.options.pauseOnLostFocus;
        this.minecraft.options.pauseOnLostFocus = false;
        this.pauseOnLostFocusSuppressed = true;
    }

    private static void saveAndUnbind(Map<KeyMapping, InputConstants.Key> saved, KeyMapping mapping) {
        saved.put(mapping, mapping.getKey());
        mapping.setKey(InputConstants.UNKNOWN);
    }

    private void restoreGlobalMappings() {
        Map<KeyMapping, InputConstants.Key> saved = this.suppressedGlobalMappings;
        this.suppressedGlobalMappings = null;
        if (saved != null) {
            for (Map.Entry<KeyMapping, InputConstants.Key> entry : saved.entrySet()) {
                entry.getKey().setKey(entry.getValue());
            }
        }
        if (this.narratorHotkeySuppressed) {
            this.narratorHotkeySuppressed = false;
            this.minecraft.options.narratorHotkey().set(this.narratorHotkeyWasEnabled);
        }
        if (this.pauseOnLostFocusSuppressed) {
            this.pauseOnLostFocusSuppressed = false;
            this.minecraft.options.pauseOnLostFocus = this.pauseOnLostFocusWasEnabled;
        }
    }

    /**
     * Called from the NeoForge client-stop event. Restores in-memory option
     * mutations even if the control channel never got to unlock.
     */
    void onClientStopping() {
        this.locked = false;
        this.restoreGlobalMappings();
    }

    private static String normalizeReason(@Nullable String requestedReason) {
        if (requestedReason == null) {
            return "";
        }
        return requestedReason.strip();
    }

    void recordSuppressedKeyPress() {
        this.suppressedKeyPresses.incrementAndGet();
    }

    void recordSuppressedKeyRelease() {
        this.suppressedKeyReleases.incrementAndGet();
    }

    void recordSuppressedCharacterInput() {
        this.suppressedCharacterInputs.incrementAndGet();
    }

    void recordSuppressedMouseButton() {
        this.suppressedMouseButtons.incrementAndGet();
    }

    void recordSuppressedMouseMove() {
        this.suppressedMouseMoves.incrementAndGet();
    }

    void recordSuppressedMouseScroll() {
        this.suppressedMouseScrolls.incrementAndGet();
    }

    void recordSuppressedFileDrop() {
        this.suppressedFileDrops.incrementAndGet();
    }

    void recordSuppressedScreenOpening() {
        this.suppressedScreenOpenings.incrementAndGet();
    }

    void recordSuppressedPauseTransition() {
        this.suppressedPauseTransitions.incrementAndGet();
    }

    @FunctionalInterface
    private interface Transition {
        InputLockStatus apply();
    }
}

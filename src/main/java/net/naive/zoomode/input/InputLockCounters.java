package net.naive.zoomode.input;

/**
 * Immutable snapshot of the local-input lock's counters.
 *
 * <p>Counters are diagnostic only. They let the control plane prove that key/mouse
 * input was seen and swallowed while the lock was active. They are not a security
 * boundary by themselves; the lock screen and the cancelling event handlers are.
 */
public record InputLockCounters(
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
    public static final InputLockCounters ZERO =
            new InputLockCounters(0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
}

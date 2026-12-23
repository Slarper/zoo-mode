package net.naive.zoomode.input;

/**
 * Immutable status of the local-input lock.
 *
 * <p>{@code locked} is the applied state, not a pending request. A caller that
 * needs to wait for a transition should wait for the future returned by
 * {@link LocalInputLock#lock(String)} or {@link LocalInputLock#unlock(String)}.
 *
 * @param locked                whether local mouse/keyboard input is currently locked
 * @param reason                the reason supplied for the most recent transition
 * @param previousScreenClass   class name of the screen that was active when the lock was applied,
 *                              or an empty string if there was none
 * @param counters              diagnostic counters at the time this snapshot was taken
 */
public record InputLockStatus(
        boolean locked,
        String reason,
        String previousScreenClass,
        InputLockCounters counters
) {
    public static InputLockStatus normal() {
        return new InputLockStatus(false, "", "", InputLockCounters.ZERO);
    }
}

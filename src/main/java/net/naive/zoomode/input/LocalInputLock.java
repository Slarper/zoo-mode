package net.naive.zoomode.input;

import java.util.concurrent.CompletableFuture;

/**
 * Narrow, transport-independent API for the local-input lock.
 *
 * <p>This interface knows nothing about HTTP, JSON, commands, screenshots or the
 * network. The control plane can depend on it to lock/unlock local input and to
 * read the applied state for status reporting.
 *
 * <p>All methods are safe to call from any thread. {@link #lock(String)} and
 * {@link #unlock(String)} only schedule the transition; the returned future
 * completes after the transition has been applied on the Minecraft client thread
 * (or completes exceptionally if it cannot be applied). Use the future rather
 * than immediately re-reading {@link #status()} to wait for a request.
 *
 * <p>Locking requires a loaded world and a local player. Locking before the world
 * is ready is rejected because the client still has to open loading/connection
 * screens, and this lock deliberately refuses to replace those system screens.
 */
public interface LocalInputLock {
    /**
     * Applies the local-input lock. Calling this while already locked is
     * idempotent and updates the informational reason.
     *
     * @param reason short human-readable reason, may be {@code null}
     * @return a future completed with the status after the lock is applied
     */
    CompletableFuture<InputLockStatus> lock(String reason);

    /**
     * Releases the local-input lock and restores the key mappings it suppressed.
     * Calling this while normal is idempotent.
     *
     * @param reason short human-readable reason, may be {@code null}
     * @return a future completed with the status after the lock is released
     */
    CompletableFuture<InputLockStatus> unlock(String reason);

    /**
     * @return an immutable snapshot of the currently applied state and counters
     */
    InputLockStatus status();

    /**
     * @return whether the lock is currently applied
     */
    default boolean isLocked() {
        return this.status().locked();
    }
}

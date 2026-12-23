package net.naive.zoomode.control;

import java.time.Instant;

/**
 * Confirmation that a clean client shutdown has been scheduled.
 */
public record QuitReceipt(Instant acceptedAt) {
}

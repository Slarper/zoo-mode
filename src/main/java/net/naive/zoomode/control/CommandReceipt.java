package net.naive.zoomode.control;

import java.time.Instant;

/**
 * Confirmation that a command was handed to Minecraft on the client main thread.
 * It does not confirm that the server accepted or executed the command.
 */
public record CommandReceipt(String command, Instant acceptedAt) {
}

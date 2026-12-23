package net.naive.zoomode.control;

import java.nio.file.Path;
import java.time.Instant;

/**
 * Result of a completed screenshot write.
 *
 * @param fileName      final PNG file name inside {@code screenshots/}
 * @param relativePath  forward-slash path relative to the Minecraft game directory
 * @param absolutePath  absolute path on the host running the client
 * @param width         image width in pixels
 * @param height        image height in pixels
 * @param bytes         file size in bytes
 * @param capturedAt    time at which the PNG had been written
 */
public record ScreenshotReceipt(
        String fileName,
        String relativePath,
        Path absolutePath,
        int width,
        int height,
        long bytes,
        Instant capturedAt
) {
}

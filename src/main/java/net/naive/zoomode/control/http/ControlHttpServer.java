package net.naive.zoomode.control.http;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.naive.zoomode.control.CommandReceipt;
import net.naive.zoomode.control.ControlException;
import net.naive.zoomode.control.ControlRequests;
import net.naive.zoomode.control.GameControl;
import net.naive.zoomode.control.GameStatus;
import net.naive.zoomode.control.QuitReceipt;
import net.naive.zoomode.control.ScreenshotReceipt;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Versioned loopback-only HTTP API for the single local AI client.
 *
 * <p>Endpoints (all require {@code Authorization: Bearer <token>}):
 * <ul>
 *   <li>{@code GET  /v1/health}</li>
 *   <li>{@code GET  /v1/status}</li>
 *   <li>{@code POST /v1/command}</li>
 *   <li>{@code POST /v1/screenshot}</li>
 *   <li>{@code POST /v1/quit}</li>
 * </ul>
 *
 * <p>This class contains no Minecraft types. Every Minecraft operation goes
 * through {@link GameControl}, whose implementation is responsible for hopping to
 * the client main thread. Transport worker threads only read JSON and wait on
 * futures.
 *
 * <p>The server always binds to 127.0.0.1. The JDK HttpServer's dispatcher thread
 * is not a daemon, so the owner MUST call {@link #close()} during client shutdown
 * or the JVM can stay alive after Minecraft exits.
 */
public final class ControlHttpServer implements AutoCloseable {
    public static final String API_NAME = "zoo-mode-control";
    public static final String API_VERSION = "1";
    public static final String HOST = "127.0.0.1";
    public static final String DISCOVERY_KIND = "zoo-mode-control";
    public static final String DISCOVERY_SCHEMA = "1";
    public static final int MAX_BODY_BYTES = 16 * 1024;

    private static final long STATUS_TIMEOUT_MS = 5_000;
    private static final long COMMAND_TIMEOUT_MS = 5_000;
    private static final long SCREENSHOT_TIMEOUT_MS = 20_000;
    private static final long QUIT_TIMEOUT_MS = 5_000;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final AtomicInteger SERVER_COUNTER = new AtomicInteger();
    private static final byte[] LOOPBACK_ADDRESS = {127, 0, 0, 1};

    private final HttpServer server;
    private final GameControl control;
    private final String token;
    private final Path gameDirectory;
    private final Path discoveryFile;
    private final ExecutorService executor;
    private final Consumer<String> log;
    private final Instant startedAt;
    private final long pid;
    private final int port;
    private final String baseUrl;
    private final Thread shutdownHook;
    private final AtomicBoolean accepting = new AtomicBoolean(true);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private volatile boolean discoveryWritten;
    private volatile boolean shutdownHookRegistered;

    private ControlHttpServer(
            HttpServer server,
            GameControl control,
            ControlServerConfig config,
            Consumer<String> log
    ) {
        this.server = server;
        this.control = control;
        this.token = config.token();
        this.gameDirectory = config.gameDirectory();
        this.discoveryFile = config.discoveryFile();
        this.log = Objects.requireNonNullElse(log, ignored -> {
        });
        this.startedAt = Instant.now();
        this.pid = ProcessHandle.current().pid();
        this.port = server.getAddress().getPort();
        this.baseUrl = "http://" + HOST + ":" + port;
        int threadNumber = SERVER_COUNTER.incrementAndGet();
        this.executor = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "zoo-control-http-" + threadNumber);
            thread.setDaemon(true);
            return thread;
        });
        this.shutdownHook = new Thread(this::close, "zoo-control-shutdown-hook");
    }

    /**
     * Starts the server, binds {@code 127.0.0.1:<port>}, and publishes the
     * discovery file. On any failure no server is left running.
     */
    public static ControlHttpServer start(
            GameControl control,
            ControlServerConfig config,
            Consumer<String> log
    ) throws IOException {
        Objects.requireNonNull(control, "control");
        Objects.requireNonNull(config, "config");
        InetSocketAddress address = new InetSocketAddress(
                InetAddress.getByAddress(LOOPBACK_ADDRESS),
                config.port()
        );
        HttpServer httpServer = HttpServer.create(address, 0);
        ControlHttpServer instance = new ControlHttpServer(httpServer, control, config, log);
        try {
            httpServer.createContext("/", instance::handle);
            httpServer.setExecutor(instance.executor);
            httpServer.start();
            instance.publishDiscovery();
        } catch (IOException | RuntimeException e) {
            instance.close();
            throw e;
        }
        instance.registerShutdownHook();
        instance.info("Zoo control API listening on " + instance.baseUrl
                + " (API v" + API_VERSION + "); discovery file: " + instance.discoveryFile);
        return instance;
    }

    public int port() {
        return port;
    }

    public String baseUrl() {
        return baseUrl;
    }

    public Path discoveryFile() {
        return discoveryFile;
    }

    private void registerShutdownHook() {
        try {
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            shutdownHookRegistered = true;
        } catch (IllegalStateException ignored) {
            // JVM is already shutting down; the owner's lifecycle hook still applies.
        }
    }

    // ------------------------------------------------------------------ routing

    private void handle(HttpExchange exchange) throws IOException {
        String requestId = UUID.randomUUID().toString();
        try {
            String hostProblem = hostProblem(exchange);
            if (hostProblem != null) {
                throw new ApiFailure(403, "FORBIDDEN_HOST", hostProblem);
            }
            if (!isAuthorized(exchange)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer realm=\"" + API_NAME + "\"");
                throw new ApiFailure(401, "UNAUTHORIZED",
                        "Missing or invalid bearer token. Read the token from the control discovery file.");
            }
            if (!accepting.get()) {
                throw new ApiFailure(503, ControlException.SHUTTING_DOWN,
                        "The control API is shutting down or already quit.");
            }

            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            switch (path) {
                case "/v1/health" -> {
                    requireMethod(exchange, method, "GET", path);
                    sendJson(exchange, 200, withData(requestId, healthData()));
                }
                case "/v1/status" -> {
                    requireMethod(exchange, method, "GET", path);
                    GameStatus status = await(control.status(), STATUS_TIMEOUT_MS, "status");
                    sendJson(exchange, 200, withData(requestId, statusData(status)));
                }
                case "/v1/command" -> {
                    requireMethod(exchange, method, "POST", path);
                    JsonObject body = readJsonObject(exchange, false);
                    String rawCommand = requiredString(body, "command");
                    String command = ControlRequests.normalizeCommand(rawCommand);
                    CommandReceipt receipt = await(
                            control.executeCommand(command), COMMAND_TIMEOUT_MS, "command");
                    JsonObject data = new JsonObject();
                    data.addProperty("accepted", true);
                    data.addProperty("command", receipt.command());
                    data.addProperty("acceptedAt", receipt.acceptedAt().toString());
                    sendJson(exchange, 202, withData(requestId, data));
                }
                case "/v1/screenshot" -> {
                    requireMethod(exchange, method, "POST", path);
                    JsonObject body = readJsonObject(exchange, true);
                    JsonElement nameElement = body.get("name");
                    String rawName = null;
                    if (nameElement != null && !nameElement.isJsonNull()) {
                        if (!nameElement.isJsonPrimitive() || !nameElement.getAsJsonPrimitive().isString()) {
                            throw new ApiFailure(400, ControlException.INVALID_FIELD,
                                    "Field 'name' must be a string when present.");
                        }
                        rawName = nameElement.getAsString();
                    }
                    String fileName = ControlRequests.normalizeScreenshotName(rawName);
                    ScreenshotReceipt receipt = await(
                            control.takeScreenshot(fileName), SCREENSHOT_TIMEOUT_MS, "screenshot");
                    sendJson(exchange, 200, withData(requestId, screenshotData(receipt)));
                }
                case "/v1/quit" -> {
                    requireMethod(exchange, method, "POST", path);
                    readJsonObject(exchange, true);
                    handleQuit(exchange, requestId);
                }
                default -> throw new ApiFailure(404, "NOT_FOUND",
                        "Unknown endpoint. Use GET /v1/health, GET /v1/status, POST /v1/command, "
                                + "POST /v1/screenshot, or POST /v1/quit.");
            }
        } catch (ApiFailure failure) {
            sendError(exchange, requestId, failure);
        } catch (ControlException failure) {
            sendError(exchange, requestId, mapControlFailure(failure));
        } catch (Throwable unexpected) {
            this.error("Zoo control API request " + requestId + " failed unexpectedly", unexpected);
            try {
                sendError(exchange, requestId, new ApiFailure(500, ControlException.INTERNAL_ERROR,
                        "Internal control API error: " + messageOf(unexpected)));
            } catch (IOException ignored) {
                // Response already started, or the client disconnected.
            }
        } finally {
            exchange.close();
        }
    }

    private void handleQuit(HttpExchange exchange, String requestId) throws IOException, ApiFailure {
        if (!accepting.compareAndSet(true, false)) {
            throw new ApiFailure(503, ControlException.SHUTTING_DOWN,
                    "A quit request has already been accepted.");
        }
        boolean scheduled = false;
        try {
            QuitReceipt receipt = await(control.quit(), QUIT_TIMEOUT_MS, "quit");
            scheduled = true;
            JsonObject data = new JsonObject();
            data.addProperty("accepted", true);
            data.addProperty("acceptedAt", receipt.acceptedAt().toString());
            data.addProperty("message",
                    "Clean client shutdown is scheduled. The control server and discovery file disappear "
                            + "as the client exits.");
            sendJson(exchange, 200, withData(requestId, data));
        } catch (ApiFailure failure) {
            if (!scheduled) {
                accepting.set(true);
            }
            throw failure;
        } catch (RuntimeException unexpected) {
            if (!scheduled) {
                accepting.set(true);
            }
            throw unexpected;
        }
    }

    private void requireMethod(HttpExchange exchange, String actual, String expected, String path)
            throws ApiFailure {
        if (!expected.equals(actual)) {
            exchange.getResponseHeaders().set("Allow", expected);
            throw new ApiFailure(405, "METHOD_NOT_ALLOWED",
                    "Method " + actual + " is not allowed for " + path + "; use " + expected + ".");
        }
    }

    // ------------------------------------------------------------- HTTP details

    private String hostProblem(HttpExchange exchange) {
        String raw = exchange.getRequestHeaders().getFirst("Host");
        if (raw == null || raw.isBlank()) {
            return "Missing Host header. Use http://127.0.0.1:<port>/v1/....";
        }
        String host = raw.strip();
        String portPart = null;
        if (!host.startsWith("[")) {
            int firstColon = host.indexOf(':');
            int lastColon = host.lastIndexOf(':');
            if (firstColon >= 0 && firstColon == lastColon) {
                portPart = host.substring(lastColon + 1);
                host = host.substring(0, lastColon);
            }
        }
        if (!host.equals(HOST) && !host.equals("localhost")) {
            return "Host header must name 127.0.0.1 or localhost.";
        }
        if (portPart != null && !portPart.isEmpty()) {
            try {
                if (Integer.parseInt(portPart) != port) {
                    return "Host header port does not match this control server.";
                }
            } catch (NumberFormatException e) {
                return "Host header contains an invalid port.";
            }
        }
        return null;
    }

    private boolean isAuthorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || header.length() < 7
                || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String supplied = header.substring(7).strip();
        byte[] suppliedBytes = supplied.getBytes(StandardCharsets.UTF_8);
        byte[] expectedBytes = token.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(suppliedBytes, expectedBytes);
    }

    private byte[] readBody(HttpExchange exchange) throws IOException, ApiFailure {
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length");
        if (contentLength != null) {
            try {
                if (Long.parseLong(contentLength) > MAX_BODY_BYTES) {
                    throw new ApiFailure(413, "BODY_TOO_LARGE",
                            "Request body exceeds " + MAX_BODY_BYTES + " bytes.");
                }
            } catch (NumberFormatException ignored) {
                // Let the actual read determine the size; malformed framing is handled by HttpServer.
            }
        }
        byte[] body;
        try (InputStream input = exchange.getRequestBody()) {
            body = input.readNBytes(MAX_BODY_BYTES + 1);
        }
        if (body.length > MAX_BODY_BYTES) {
            throw new ApiFailure(413, "BODY_TOO_LARGE",
                    "Request body exceeds " + MAX_BODY_BYTES + " bytes.");
        }
        return body;
    }

    private JsonObject readJsonObject(HttpExchange exchange, boolean allowEmpty)
            throws IOException, ApiFailure {
        byte[] body = readBody(exchange);
        if (body.length == 0) {
            if (allowEmpty) {
                return new JsonObject();
            }
            throw new ApiFailure(400, "INVALID_JSON", "Request body must be a JSON object.");
        }
        JsonObject object;
        try {
            JsonElement parsed = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new ApiFailure(400, "INVALID_JSON", "Request body must be a JSON object.");
            }
            object = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new ApiFailure(400, "INVALID_JSON", "Request body is not valid JSON.");
        }
        return object;
    }

    private String requiredString(JsonObject body, String field) throws ApiFailure {
        JsonElement element = body.get(field);
        if (element == null || element.isJsonNull()) {
            throw new ApiFailure(400, ControlException.INVALID_FIELD,
                    "Missing required string field '" + field + "'.");
        }
        if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw new ApiFailure(400, ControlException.INVALID_FIELD,
                    "Field '" + field + "' must be a string.");
        }
        return element.getAsString();
    }

    private void sendError(HttpExchange exchange, String requestId, ApiFailure failure) throws IOException {
        JsonObject body = envelope(false, requestId);
        JsonObject error = new JsonObject();
        error.addProperty("code", failure.code);
        error.addProperty("message", failure.message);
        body.add("error", error);
        sendJson(exchange, failure.status, body);
    }

    private static JsonObject envelope(boolean ok, String requestId) {
        JsonObject body = new JsonObject();
        body.addProperty("ok", ok);
        body.addProperty("api", API_NAME);
        body.addProperty("apiVersion", API_VERSION);
        body.addProperty("requestId", requestId);
        return body;
    }

    private static JsonObject withData(String requestId, JsonObject data) {
        JsonObject body = envelope(true, requestId);
        body.add("data", data);
        return body;
    }

    private static void sendJson(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    // --------------------------------------------------------------- JSON views

    private JsonObject healthData() {
        GameStatus status = control.lastKnownStatus();
        JsonObject data = new JsonObject();
        data.addProperty("status", "ok");
        data.addProperty("ready", status.ready());
        data.addProperty("state", status.state());
        data.addProperty("modeEnabled", status.modeEnabled());
        data.addProperty("inputLocked", status.inputLock().locked());
        data.addProperty("minecraftVersion", status.minecraftVersion());
        data.addProperty("worldId", status.world() == null ? null : status.world().id());
        data.addProperty("clientTicks", status.telemetry().clientTicks());
        data.addProperty("renderedFrames", status.telemetry().renderedFrames());
        data.addProperty("pid", pid);
        data.addProperty("uptimeMs", Duration.between(startedAt, Instant.now()).toMillis());
        return data;
    }

    private static JsonObject statusData(GameStatus status) {
        JsonObject data = new JsonObject();
        data.addProperty("ready", status.ready());
        data.addProperty("state", status.state());
        data.addProperty("modeEnabled", status.modeEnabled());

        GameStatus.InputLockInfo inputLock = status.inputLock();
        data.addProperty("inputLocked", inputLock.locked());
        data.addProperty("lockTransitions", inputLock.lockTransitions());
        data.addProperty("unlockTransitions", inputLock.unlockTransitions());
        data.addProperty("suppressedKeyPresses", inputLock.suppressedKeyPresses());
        data.addProperty("suppressedKeyReleases", inputLock.suppressedKeyReleases());
        data.addProperty("suppressedCharacterInputs", inputLock.suppressedCharacterInputs());
        data.addProperty("suppressedMouseButtons", inputLock.suppressedMouseButtons());
        data.addProperty("suppressedMouseMoves", inputLock.suppressedMouseMoves());
        data.addProperty("suppressedMouseScrolls", inputLock.suppressedMouseScrolls());
        data.addProperty("suppressedFileDrops", inputLock.suppressedFileDrops());
        data.addProperty("suppressedScreenOpenings", inputLock.suppressedScreenOpenings());
        data.addProperty("suppressedPauseTransitions", inputLock.suppressedPauseTransitions());

        if (status.minecraftVersion() == null) {
            data.add("minecraftVersion", JsonNull.INSTANCE);
        } else {
            data.addProperty("minecraftVersion", status.minecraftVersion());
        }
        data.addProperty("singleplayer", status.singleplayer());

        GameStatus.WorldInfo world = status.world();
        if (world == null) {
            data.add("worldId", JsonNull.INSTANCE);
            data.add("worldName", JsonNull.INSTANCE);
            data.add("serverTicks", JsonNull.INSTANCE);
            data.add("worldTime", JsonNull.INSTANCE);
        } else {
            data.addProperty("worldId", world.id());
            data.addProperty("worldName", world.name());
            if (world.serverTicks() == null) {
                data.add("serverTicks", JsonNull.INSTANCE);
            } else {
                data.addProperty("serverTicks", world.serverTicks());
            }
            if (world.worldTime() == null) {
                data.add("worldTime", JsonNull.INSTANCE);
            } else {
                data.addProperty("worldTime", world.worldTime());
            }
        }

        GameStatus.Telemetry telemetry = status.telemetry();
        data.addProperty("clientTicks", telemetry.clientTicks());
        data.addProperty("renderedFrames", telemetry.renderedFrames());

        if (status.player() == null) {
            data.add("player", JsonNull.INSTANCE);
        } else {
            GameStatus.PlayerInfo player = status.player();
            JsonObject playerJson = new JsonObject();
            playerJson.addProperty("name", player.name());
            playerJson.addProperty("uuid", player.uuid());
            playerJson.addProperty("dimension", player.dimension());
            JsonObject position = new JsonObject();
            position.addProperty("x", player.position().x());
            position.addProperty("y", player.position().y());
            position.addProperty("z", player.position().z());
            playerJson.add("position", position);
            JsonObject rotation = new JsonObject();
            rotation.addProperty("yaw", player.rotation().yaw());
            rotation.addProperty("pitch", player.rotation().pitch());
            playerJson.add("rotation", rotation);
            playerJson.addProperty("onGround", player.onGround());
            playerJson.addProperty("health", player.health());
            playerJson.addProperty("gameMode", player.gameMode());
            playerJson.addProperty("canUseCommands", player.canUseCommands());
            data.add("player", playerJson);
        }
        data.addProperty("fps", status.fps());
        return data;
    }

    private static JsonObject screenshotData(ScreenshotReceipt receipt) {
        JsonObject data = new JsonObject();
        data.addProperty("fileName", receipt.fileName());
        data.addProperty("relativePath", receipt.relativePath());
        data.addProperty("path", receipt.absolutePath().toString());
        data.addProperty("width", receipt.width());
        data.addProperty("height", receipt.height());
        data.addProperty("bytes", receipt.bytes());
        data.addProperty("capturedAt", receipt.capturedAt().toString());
        return data;
    }

    // ------------------------------------------------------------- async bridge

    private <T> T await(CompletableFuture<T> future, long timeoutMs, String action) throws ApiFailure {
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new ApiFailure(504, "TIMEOUT",
                    "Minecraft did not run the " + action + " task on the client thread within "
                            + timeoutMs + " ms.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiFailure(500, "INTERRUPTED", "The control request thread was interrupted.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof ControlException controlException) {
                throw mapControlFailure(controlException);
            }
            throw new ApiFailure(500, ControlException.INTERNAL_ERROR,
                    "The " + action + " task failed: " + messageOf(cause));
        }
    }

    private static ApiFailure mapControlFailure(ControlException failure) {
        int status = switch (failure.code()) {
            case ControlException.INVALID_COMMAND, ControlException.INVALID_FIELD -> 400;
            case ControlException.NOT_READY -> 409;
            case ControlException.BUSY -> 429;
            case ControlException.SHUTTING_DOWN -> 503;
            case ControlException.SCREENSHOT_FAILED, ControlException.INTERNAL_ERROR -> 500;
            default -> 500;
        };
        return new ApiFailure(status, failure.code(), messageOf(failure));
    }

    private static String messageOf(Throwable throwable) {
        if (throwable == null) {
            return "Unknown failure";
        }
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getName() : message;
    }

    // -------------------------------------------------------------- discovery

    private void publishDiscovery() throws IOException {
        Path parent = discoveryFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        JsonObject discovery = new JsonObject();
        discovery.addProperty("schema", DISCOVERY_SCHEMA);
        discovery.addProperty("kind", DISCOVERY_KIND);
        discovery.addProperty("apiVersion", API_VERSION);
        discovery.addProperty("baseUrl", baseUrl);
        discovery.addProperty("host", HOST);
        discovery.addProperty("port", port);
        discovery.addProperty("token", token);
        discovery.addProperty("pid", pid);
        discovery.addProperty("startedAt", startedAt.toString());
        discovery.addProperty("gameDirectory", gameDirectory.toString());
        discovery.addProperty("discoveryFile", discoveryFile.toString());

        Path temporary = discoveryFile.resolveSibling(discoveryFile.getFileName() + ".tmp-" + pid);
        Files.writeString(temporary, GSON.toJson(discovery), StandardCharsets.UTF_8);
        restrictPermissions(temporary);
        try {
            Files.move(temporary, discoveryFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Files.deleteIfExists(temporary);
            throw e;
        }
        discoveryWritten = true;
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows or a file system without POSIX permissions; the user profile ACL applies.
        }
    }

    private void deleteDiscoveryIfOwned() {
        if (!discoveryWritten) {
            return;
        }
        try {
            if (!Files.isRegularFile(discoveryFile)) {
                return;
            }
            JsonObject current = JsonParser.parseString(
                    Files.readString(discoveryFile, StandardCharsets.UTF_8)).getAsJsonObject();
            String currentToken = current.has("token") ? current.get("token").getAsString() : "";
            long currentPid = current.has("pid") ? current.get("pid").getAsLong() : -1L;
            if (currentPid == pid && token.equals(currentToken)) {
                Files.deleteIfExists(discoveryFile);
            }
        } catch (IOException | JsonParseException | IllegalStateException ignored) {
            // Another process owns/replaced the file, or it is already gone.
        }
    }

    // --------------------------------------------------------------- lifecycle

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        accepting.set(false);
        deleteDiscoveryIfOwned();
        if (shutdownHookRegistered) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // close() is running from the shutdown hook itself.
            }
        }
        try {
            server.stop(0);
        } catch (RuntimeException ignored) {
            // Already stopped.
        }
        executor.shutdownNow();
        info("Zoo control API stopped.");
    }

    private void info(String message) {
        try {
            log.accept(message);
        } catch (RuntimeException ignored) {
            // Logging must never break the control plane.
        }
    }

    private void error(String message, Throwable failure) {
        try {
            log.accept(message + ": " + messageOf(failure));
        } catch (RuntimeException ignored) {
            // Logging must never break the control plane.
        }
    }

    /**
     * A transport-level failure that maps directly to one JSON error response.
     */
    private static final class ApiFailure extends Exception {
        final int status;
        final String code;
        final String message;

        ApiFailure(int status, String code, String message) {
            super(message, null, false, false);
            this.status = status;
            this.code = code;
            this.message = message;
        }
    }
}

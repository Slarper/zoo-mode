package net.naive.zoomode.control.http;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.naive.zoomode.control.CommandReceipt;
import net.naive.zoomode.control.GameControl;
import net.naive.zoomode.control.GameStatus;
import net.naive.zoomode.control.QuitReceipt;
import net.naive.zoomode.control.ScreenshotReceipt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Transport-only tests: no Minecraft classes are loaded. The fake
 * {@link GameControl} stands in for the client main thread.
 */
class ControlHttpServerTest {
    private static final String TOKEN = "test-token-0123456789abcdef0123456789";

    @TempDir
    Path gameDirectory;

    private FakeGameControl control;
    private ControlHttpServer server;
    private HttpClient client;

    @BeforeEach
    void setUp() throws IOException {
        control = new FakeGameControl(gameDirectory);
        server = ControlHttpServer.start(
                control,
                ControlServerConfig.forGameDirectory(gameDirectory, 0, TOKEN),
                message -> {
                });
        client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void publishesDiscoveryFileForTheAi() throws IOException {
        JsonObject discovery = JsonParser.parseString(
                Files.readString(server.discoveryFile(), StandardCharsets.UTF_8)).getAsJsonObject();

        assertEquals("zoo-mode-control", discovery.get("kind").getAsString());
        assertEquals("1", discovery.get("apiVersion").getAsString());
        assertEquals("127.0.0.1", discovery.get("host").getAsString());
        assertEquals(server.port(), discovery.get("port").getAsInt());
        assertEquals(server.baseUrl(), discovery.get("baseUrl").getAsString());
        assertEquals(TOKEN, discovery.get("token").getAsString());
        assertEquals("zoo-mode/control.json",
                gameDirectory.relativize(server.discoveryFile()).toString().replace('\\', '/'));
        assertTrue(discovery.get("pid").getAsLong() > 0);
    }

    @Test
    void requiresBearerTokenOnEveryEndpoint() throws Exception {
        for (String path : List.of("/v1/health", "/v1/status")) {
            HttpResponse<String> unauthorized = send(HttpRequest.newBuilder(uri(path)).GET());
            assertEquals(401, unauthorized.statusCode());
            JsonObject body = json(unauthorized);
            assertFalse(body.get("ok").getAsBoolean());
            assertEquals("UNAUTHORIZED", body.getAsJsonObject("error").get("code").getAsString());
            assertTrue(unauthorized.headers().firstValue("WWW-Authenticate").isPresent());
        }

        HttpResponse<String> authorized = send(HttpRequest.newBuilder(uri("/v1/health"))
                .header("Authorization", "Bearer " + TOKEN)
                .GET());
        assertEquals(200, authorized.statusCode());
        assertTrue(json(authorized).get("ok").getAsBoolean());
    }

    @Test
    void healthAndStatusReportReadinessAndObservability() throws Exception {
        HttpResponse<String> health = authorizedGet("/v1/health");
        assertEquals(200, health.statusCode());
        JsonObject healthData = json(health).getAsJsonObject("data");
        assertTrue(healthData.get("ready").getAsBoolean());
        assertEquals("in_game", healthData.get("state").getAsString());
        assertTrue(healthData.get("modeEnabled").getAsBoolean());
        assertTrue(healthData.get("inputLocked").getAsBoolean());

        HttpResponse<String> status = authorizedGet("/v1/status");
        assertEquals(200, status.statusCode());
        JsonObject data = json(status).getAsJsonObject("data");
        assertTrue(data.get("ready").getAsBoolean());
        assertEquals("in_game", data.get("state").getAsString());
        assertTrue(data.get("modeEnabled").getAsBoolean());
        assertTrue(data.get("inputLocked").getAsBoolean());
        assertEquals(2L, data.get("lockTransitions").getAsLong());
        assertEquals(6L, data.get("suppressedKeyPresses").getAsLong());
        assertEquals(2L, data.get("suppressedMouseMoves").getAsLong());
        assertEquals("26.4", data.get("minecraftVersion").getAsString());
        assertEquals("zoo_smoke", data.get("worldId").getAsString());
        assertEquals(123L, data.get("serverTicks").getAsLong());
        assertEquals(456L, data.get("worldTime").getAsLong());
        assertEquals(789L, data.get("clientTicks").getAsLong());
        assertEquals(1000L, data.get("renderedFrames").getAsLong());
        assertEquals("Zed", data.getAsJsonObject("player").get("name").getAsString());
        assertEquals("minecraft:overworld",
                data.getAsJsonObject("player").get("dimension").getAsString());
    }

    @Test
    void commandIsNormalizedAndSubmittedThroughGameControl() throws Exception {
        HttpResponse<String> response = authorizedPost("/v1/command",
                "{\"command\":\" /tp @s ~ ~ ~ facing entity @e[type=minecraft:warden,sort=nearest,limit=1] feet \"}");
        assertEquals(202, response.statusCode());
        JsonObject body = json(response);
        assertTrue(body.get("ok").getAsBoolean());
        JsonObject data = body.getAsJsonObject("data");
        assertTrue(data.get("accepted").getAsBoolean());
        assertEquals("tp @s ~ ~ ~ facing entity @e[type=minecraft:warden,sort=nearest,limit=1] feet",
                data.get("command").getAsString());
        assertEquals(List.of(
                "tp @s ~ ~ ~ facing entity @e[type=minecraft:warden,sort=nearest,limit=1] feet"),
                control.commands);
    }

    @Test
    void commandValidationAndMethodErrorsAreMachineReadable() throws Exception {
        assertEquals(405, authorizedGet("/v1/command").statusCode());
        assertEquals(400, authorizedPost("/v1/command", "{\"command\":\"\"}").statusCode());
        assertEquals(400, authorizedPost("/v1/command", "{\"nope\":1}").statusCode());
        assertEquals(400, authorizedPost("/v1/command", "not json").statusCode());

        HttpResponse<String> tooLong = authorizedPost("/v1/command",
                "{\"command\":\"" + "x".repeat(ControlHttpServer.MAX_BODY_BYTES) + "\"}");
        assertEquals(413, tooLong.statusCode());
        assertTrue(control.commands.isEmpty());
    }

    @Test
    void screenshotNameIsRestrictedAndReceiptIsReturned() throws Exception {
        HttpResponse<String> response = authorizedPost("/v1/screenshot", "{\"name\":\"Shot-01\"}");
        assertEquals(200, response.statusCode());
        JsonObject data = json(response).getAsJsonObject("data");
        assertEquals("Shot-01.png", data.get("fileName").getAsString());
        assertEquals("screenshots/Shot-01.png", data.get("relativePath").getAsString());
        assertEquals(640, data.get("width").getAsInt());
        assertEquals(360, data.get("height").getAsInt());
        assertEquals("Shot-01.png", control.screenshots.get(0));

        assertEquals(400, authorizedPost("/v1/screenshot", "{\"name\":\"../escape\"}").statusCode());
        assertEquals(400, authorizedPost("/v1/screenshot", "{\"name\":\"a/b\"}").statusCode());

        HttpResponse<String> defaultName = authorizedPost("/v1/screenshot", "{}");
        assertEquals(200, defaultName.statusCode());
        assertEquals("zoo-control.png",
                json(defaultName).getAsJsonObject("data").get("fileName").getAsString());
    }

    @Test
    void quitIsAcceptedOnceAndStopsFurtherRequests() throws Exception {
        HttpResponse<String> quit = authorizedPost("/v1/quit", "{}");
        assertEquals(200, quit.statusCode());
        assertTrue(json(quit).getAsJsonObject("data").get("accepted").getAsBoolean());
        assertEquals(1, control.quitCount.get());

        HttpResponse<String> health = authorizedGet("/v1/health");
        assertEquals(503, health.statusCode());
        assertEquals("SHUTTING_DOWN",
                json(health).getAsJsonObject("error").get("code").getAsString());

        assertEquals(503, authorizedPost("/v1/quit", "{}").statusCode());
        assertEquals(1, control.quitCount.get());
    }

    @Test
    void unknownPathsAndBadHostsAreRejected() throws Exception {
        HttpResponse<String> notFound = authorizedGet("/v1/nope");
        assertEquals(404, notFound.statusCode());
        assertEquals("NOT_FOUND", json(notFound).getAsJsonObject("error").get("code").getAsString());

        HttpResponse<String> trailing = authorizedGet("/v1/health/");
        assertEquals(404, trailing.statusCode());
    }

    private URI uri(String path) {
        return URI.create(server.baseUrl() + path);
    }

    private HttpRequest.Builder authorizedBuilder(String path) {
        return HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + TOKEN);
    }

    private HttpResponse<String> authorizedGet(String path) throws Exception {
        return send(authorizedBuilder(path).GET());
    }

    private HttpResponse<String> authorizedPost(String path, String body) throws Exception {
        return send(authorizedBuilder(path)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)));
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static JsonObject json(HttpResponse<String> response) {
        assertNotNull(response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private static final class FakeGameControl implements GameControl {
        private final Path gameDirectory;
        private final List<String> commands = new CopyOnWriteArrayList<>();
        private final List<String> screenshots = new CopyOnWriteArrayList<>();
        private final AtomicInteger quitCount = new AtomicInteger();

        private FakeGameControl(Path gameDirectory) {
            this.gameDirectory = gameDirectory;
        }

        @Override
        public CompletableFuture<GameStatus> status() {
            return CompletableFuture.completedFuture(snapshot());
        }

        @Override
        public GameStatus lastKnownStatus() {
            return snapshot();
        }

        @Override
        public CompletableFuture<CommandReceipt> executeCommand(String command) {
            commands.add(command);
            return CompletableFuture.completedFuture(
                    new CommandReceipt(command, Instant.parse("2026-12-22T04:00:00Z")));
        }

        @Override
        public CompletableFuture<ScreenshotReceipt> takeScreenshot(String fileName) {
            screenshots.add(fileName);
            Path path = gameDirectory.resolve("screenshots").resolve(fileName);
            return CompletableFuture.completedFuture(new ScreenshotReceipt(
                    fileName,
                    "screenshots/" + fileName,
                    path,
                    640,
                    360,
                    1234L,
                    Instant.parse("2026-12-22T04:00:01Z")));
        }

        @Override
        public CompletableFuture<QuitReceipt> quit() {
            quitCount.incrementAndGet();
            return CompletableFuture.completedFuture(new QuitReceipt(Instant.parse("2026-12-22T04:00:02Z")));
        }

        private GameStatus snapshot() {
            GameStatus.InputLockInfo inputLock = new GameStatus.InputLockInfo(
                    true, 2L, 1L, 6L, 3L, 1L, 4L, 2L, 1L, 0L, 0L, 0L);
            GameStatus.WorldInfo world = new GameStatus.WorldInfo("zoo_smoke", "Zoo Test", 123L, 456L);
            GameStatus.PlayerInfo player = new GameStatus.PlayerInfo(
                    "Zed",
                    "00000000-0000-0000-0000-000000000001",
                    "minecraft:overworld",
                    new GameStatus.Position(1.5, 64.0, -2.5),
                    new GameStatus.Rotation(90.0F, 0.0F),
                    true,
                    20.0F,
                    "creative",
                    true);
            return GameStatus.inGame(
                    true, inputLock, "26.4", true, world, player,
                    new GameStatus.Telemetry(789L, 1000L), 60);
        }
    }
}

package dev.aurelia.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrainBridgeServerTest {

    private static final String API_KEY = "test-secret-key-123";

    private HttpClient client;
    private EventQueue eventQueue;
    private BridgeState state;
    private AtomicInteger executorCalls;
    private List<String> broadcastedChat;
    private BrainBridgeServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        client = HttpClient.newHttpClient();
        eventQueue = new EventQueue();
        state = new BridgeState("0.1.0", BridgeState.AutonomyMode.PARTNER, eventQueue);
        executorCalls = new AtomicInteger(0);
        broadcastedChat = new ArrayList<>();

        ServerExecutor fakeExecutor = new ServerExecutor() {
            @Override
            public <T> CompletableFuture<T> submit(java.util.function.Supplier<T> task) {
                executorCalls.incrementAndGet();
                return CompletableFuture.completedFuture(task.get());
            }

            @Override
            public long timeoutMs() {
                return 2000L;
            }
        };

        BridgeState.WorldOperations fakeWorld = new BridgeState.WorldOperations() {
            @Override
            public BridgeState.WorldSnapshot readWorldState() {
                return new BridgeState.WorldSnapshot(
                        List.of("minecraft:overworld", "minecraft:the_nether"),
                        6000L,
                        12345L,
                        "clear",
                        List.of("Alice")
                );
            }

            @Override
            public void broadcastChat(String sender, String message) {
                broadcastedChat.add("<" + sender + "> " + message);
            }
        };

        server = new BrainBridgeServer("127.0.0.1", 0, API_KEY, state, fakeExecutor, fakeWorld);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.boundPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void healthIsUnauthenticated() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, response.statusCode());
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals("ok", json.get("status").getAsString());
        assertEquals("0.1.0", json.get("mod_version").getAsString());
        assertTrue(json.get("server_running").getAsBoolean());
    }

    @Test
    void protectedRoutesRejectMissingOrWrongApiKey() throws Exception {
        HttpResponse<String> missing = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/state")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, missing.statusCode());
        assertEquals("unauthorized", JsonParser.parseString(missing.body()).getAsJsonObject().get("code").getAsString());

        HttpResponse<String> wrong = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/openapi.yaml"))
                        .header(BrainBridgeServer.API_KEY_HEADER, "wrong-key")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, wrong.statusCode());
    }

    @Test
    void openApiSchemaIsServedWhenAuthenticated() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/openapi.yaml"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("openapi: 3.0.3"));
        assertTrue(response.body().contains("/events/wait:"));
    }

    @Test
    void worldStateDispatchesViaServerExecutor() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/state"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, response.statusCode());
        assertEquals(1, executorCalls.get());
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        assertFalse(json.get("companion_online").getAsBoolean());
        assertEquals("partner", json.get("autonomy_mode").getAsString());
        assertEquals("clear", json.get("weather").getAsString());
        assertEquals(2, json.getAsJsonArray("dimensions").size());
        assertEquals("Alice", json.getAsJsonArray("online_players").get(0).getAsString());
    }

    @Test
    void chatSendBroadcastsAndValidatesInput() throws Exception {
        HttpResponse<String> bad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/chat/send"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"   \"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, bad.statusCode());

        HttpResponse<String> ok = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/chat/send"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"Hello world\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, ok.statusCode());
        assertEquals(1, executorCalls.get());
        assertEquals(List.of("<Aurelia> Hello world"), broadcastedChat);
    }

    @Test
    void autonomyUpdatesModeAndRejectsInvalidValues() throws Exception {
        HttpResponse<String> bad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/autonomy"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"mode\":\"chaos\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, bad.statusCode());

        HttpResponse<String> ok = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/autonomy"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"mode\":\"assist\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, ok.statusCode());
        JsonObject json = JsonParser.parseString(ok.body()).getAsJsonObject();
        assertEquals("assist", json.get("mode").getAsString());
        assertEquals("partner", json.get("previous_mode").getAsString());
        assertEquals(BridgeState.AutonomyMode.ASSIST, state.autonomyMode());
    }

    @Test
    void eventsWaitSupportsTimeoutAndImmediateWakeUp() throws Exception {
        HttpResponse<String> timedOut = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=0&timeout=1"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, timedOut.statusCode());
        assertTrue(JsonParser.parseString(timedOut.body()).getAsJsonObject().get("timed_out").getAsBoolean());

        CompletableFuture<HttpResponse<String>> pending = client.sendAsync(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=0&timeout=5"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );

        Thread.sleep(100);
        eventQueue.publish("player_chat", Map.of("player", "Bob", "message", "hi"));

        HttpResponse<String> woken = pending.get(2, TimeUnit.SECONDS);
        assertEquals(200, woken.statusCode());
        JsonObject wokenJson = JsonParser.parseString(woken.body()).getAsJsonObject();
        assertFalse(wokenJson.get("timed_out").getAsBoolean());
        assertEquals(1, wokenJson.getAsJsonArray("events").size());
        assertEquals(1L, wokenJson.get("last_id").getAsLong());
    }

    @Test
    void handlesNotFoundAndMethodNotAllowed() throws Exception {
        HttpResponse<String> notFound = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/does/not/exist"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(404, notFound.statusCode());
        assertEquals("not_found", JsonParser.parseString(notFound.body()).getAsJsonObject().get("code").getAsString());

        HttpResponse<String> methodNotAllowed = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/health"))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(405, methodNotAllowed.statusCode());
        assertEquals("method_not_allowed", JsonParser.parseString(methodNotAllowed.body()).getAsJsonObject().get("code").getAsString());
    }
}

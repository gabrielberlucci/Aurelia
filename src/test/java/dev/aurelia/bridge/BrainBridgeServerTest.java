package dev.aurelia.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.player.IdentityValidator;
import dev.aurelia.player.WorldStateSerializer;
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
    private static final String TEST_UUID = "11111111-2222-3333-4444-555555555555";

    private HttpClient client;
    private EventQueue eventQueue;
    private BridgeState state;
    private AtomicInteger executorCalls;
    private List<String> broadcastedChat;
    private String currentUsername;
    private String currentSkinSource;
    private String currentSkinModel;
    private AdapterRegistry adapterRegistry;
    private BrainBridgeServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws Exception {
        client = HttpClient.newHttpClient();
        eventQueue = new EventQueue();
        state = new BridgeState("0.1.0", BridgeState.AutonomyMode.PARTNER, eventQueue);
        executorCalls = new AtomicInteger(0);
        broadcastedChat = new ArrayList<>();
        currentUsername = "Muse";
        currentSkinSource = "none";
        currentSkinModel = "slim";
        adapterRegistry = new AdapterRegistry(modId -> false);
        adapterRegistry.register(
                "ftbteams",
                "ftbteams",
                List.of("party_auto_create", "party_auto_invite", "party_auto_join"),
                () -> {
                    throw new AssertionError("Should not instantiate unloaded mod adapter");
                }
        );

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
            public BridgeState.SessionJoinResult joinCompanion() {
                boolean already = state.isCompanionOnline();
                state.setCompanionOnline(true);
                long eventId = already
                        ? eventQueue.latestEventId()
                        : eventQueue.publish("companion_joined", Map.of("uuid", TEST_UUID, "username", "Muse")).id();
                return new BridgeState.SessionJoinResult(
                        true,
                        already,
                        TEST_UUID,
                        "Muse",
                        "minecraft:overworld",
                        10.5,
                        64.0,
                        -4.5,
                        false,
                        eventId
                );
            }

            @Override
            public BridgeState.SessionLeaveResult leaveCompanion() {
                boolean alreadyOffline = !state.isCompanionOnline();
                state.setCompanionOnline(false);
                long eventId = alreadyOffline
                        ? eventQueue.latestEventId()
                        : eventQueue.publish("companion_left", Map.of("uuid", TEST_UUID, "username", "Muse")).id();
                return new BridgeState.SessionLeaveResult(
                        false,
                        alreadyOffline,
                        TEST_UUID,
                        "Muse",
                        eventId
                );
            }

            @Override
            public BridgeState.IdentityUpdateResult updateIdentity(IdentityValidator.ValidatedPatch patch) {
                currentUsername = patch.username().orElse(currentUsername);
                currentSkinSource = patch.skinSource().orElse(currentSkinSource);
                currentSkinModel = patch.model().orElse(currentSkinModel);
                boolean hasValue = !IdentityValidator.SOURCE_NONE.equals(currentSkinSource);
                long eventId = eventQueue.publish("identity_updated", Map.of(
                        "uuid", TEST_UUID,
                        "username", currentUsername
                )).id();
                return new BridgeState.IdentityUpdateResult(
                        TEST_UUID,
                        currentUsername,
                        currentSkinSource,
                        currentSkinModel,
                        hasValue,
                        state.isCompanionOnline(),
                        eventId
                );
            }

            @Override
            public Map<String, Object> listAdapters() {
                return adapterRegistry.toResponseMap();
            }

            @Override
            public WorldStateSerializer.WorldStateData readWorldState() {
                WorldStateSerializer.CompanionStateData companion = state.isCompanionOnline()
                        ? new WorldStateSerializer.CompanionStateData(
                                TEST_UUID,
                                currentUsername,
                                "minecraft:overworld",
                                new WorldStateSerializer.Vec3Data(10.5, 64.0, -4.5),
                                new WorldStateSerializer.RotationData(0.0, 0.0),
                                20.0,
                                20.0,
                                20,
                                5.0,
                                0,
                                true,
                                false,
                                "survival",
                                new WorldStateSerializer.HeldItemsData(null, null),
                                new WorldStateSerializer.InventorySummaryData(0, 36, 36, List.of()),
                                List.of(),
                                List.of()
                        )
                        : null;
                List<String> players = state.isCompanionOnline() ? List.of("Alice", currentUsername) : List.of("Alice");
                return new WorldStateSerializer.WorldStateData(
                        state.isCompanionOnline(),
                        state.isWorldPaused(),
                        state.autonomyMode().wireName(),
                        List.of("minecraft:overworld", "minecraft:the_nether"),
                        6000L,
                        12345L,
                        "clear",
                        players,
                        eventQueue.latestEventId(),
                        companion
                );
            }

            @Override
            public String broadcastChat(String requestedSender, String message, String optionalStatus) {
                String sender = (requestedSender != null && !requestedSender.isBlank())
                        ? requestedSender
                        : (state.isCompanionOnline() ? currentUsername : "Aurelia");
                broadcastedChat.add("<" + sender + "> " + message);
                return sender;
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
        assertFalse(json.get("companion_online").getAsBoolean());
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
        assertTrue(response.body().contains("/session/join:"));
        assertTrue(response.body().contains("/session/leave:"));
        assertTrue(response.body().contains("/events/wait:"));
        assertTrue(response.body().contains("/identity:"));
        assertTrue(response.body().contains("/adapters/list:"));
    }

    @Test
    void identityPatchValidatesAndPersistsWithoutChangingUuid() throws Exception {
        HttpResponse<String> badName = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/identity"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"username\":\"ab\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badName.statusCode());

        HttpResponse<String> ok = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/identity"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .method("PATCH", HttpRequest.BodyPublishers.ofString(
                                "{\"username\":\"MusePrime\",\"mojang_username\":\"Notch\",\"model\":\"classic\"}"
                        ))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, ok.statusCode());
        JsonObject json = JsonParser.parseString(ok.body()).getAsJsonObject();
        assertTrue(json.get("ok").getAsBoolean());
        assertEquals(TEST_UUID, json.get("uuid").getAsString());
        assertEquals("MusePrime", json.get("username").getAsString());
        assertEquals("mojang_username", json.getAsJsonObject("skin").get("source").getAsString());
        assertEquals("classic", json.getAsJsonObject("skin").get("model").getAsString());
    }

    @Test
    void adaptersListAndWorldPausedReportingWorkOverHttp() throws Exception {
        HttpResponse<String> adaptersResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/adapters/list"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, adaptersResp.statusCode());
        JsonObject adaptersJson = JsonParser.parseString(adaptersResp.body()).getAsJsonObject();
        assertEquals(0, adaptersJson.get("active_count").getAsInt());
        assertEquals(1, adaptersJson.get("total_count").getAsInt());
        assertEquals("ftbteams", adaptersJson.getAsJsonArray("adapters").get(0).getAsJsonObject().get("mod_id").getAsString());
        assertFalse(adaptersJson.getAsJsonArray("adapters").get(0).getAsJsonObject().get("mod_loaded").getAsBoolean());

        state.setWorldPaused(true);
        HttpResponse<String> pausedState = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/state"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, pausedState.statusCode());
        assertTrue(JsonParser.parseString(pausedState.body()).getAsJsonObject().get("world_paused").getAsBoolean());

        HttpResponse<String> pausedWait = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=0&timeout=1"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, pausedWait.statusCode());
        assertTrue(JsonParser.parseString(pausedWait.body()).getAsJsonObject().get("world_paused").getAsBoolean());
    }

    @Test
    void sessionJoinAndLeaveAreIdempotentAndUpdateWorldStateAndChatSender() throws Exception {
        HttpResponse<String> join1 = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/session/join"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, join1.statusCode());
        JsonObject join1Json = JsonParser.parseString(join1.body()).getAsJsonObject();
        assertTrue(join1Json.get("companion_online").getAsBoolean());
        assertFalse(join1Json.get("already_online").getAsBoolean());
        assertEquals("Muse", join1Json.get("username").getAsString());

        HttpResponse<String> join2 = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/session/join"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, join2.statusCode());
        assertTrue(JsonParser.parseString(join2.body()).getAsJsonObject().get("already_online").getAsBoolean());

        HttpResponse<String> worldOnline = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/state"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, worldOnline.statusCode());
        JsonObject worldJson = JsonParser.parseString(worldOnline.body()).getAsJsonObject();
        assertTrue(worldJson.get("companion_online").getAsBoolean());
        assertEquals("Muse", worldJson.getAsJsonObject("companion").get("username").getAsString());

        HttpResponse<String> chat = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/chat/send"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"message\":\"Hi from Muse!\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, chat.statusCode());
        assertEquals("Muse", JsonParser.parseString(chat.body()).getAsJsonObject().get("sender").getAsString());
        assertEquals(List.of("<Muse> Hi from Muse!"), broadcastedChat);

        HttpResponse<String> leave1 = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/session/leave"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, leave1.statusCode());
        JsonObject leave1Json = JsonParser.parseString(leave1.body()).getAsJsonObject();
        assertFalse(leave1Json.get("companion_online").getAsBoolean());
        assertFalse(leave1Json.get("already_offline").getAsBoolean());

        HttpResponse<String> leave2 = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/session/leave"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, leave2.statusCode());
        assertTrue(JsonParser.parseString(leave2.body()).getAsJsonObject().get("already_offline").getAsBoolean());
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
        assertTrue(json.get("companion").isJsonNull());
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

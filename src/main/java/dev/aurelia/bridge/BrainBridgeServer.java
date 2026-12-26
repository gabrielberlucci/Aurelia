package dev.aurelia.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.aurelia.player.IdentityValidator;
import dev.aurelia.player.WorldStateSerializer;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Embedded zero-dependency HTTP/OpenAPI server using JDK 21's {@link HttpServer}
 * and virtual threads.
 */
public final class BrainBridgeServer implements AutoCloseable {

    public static final String API_KEY_HEADER = "X-Muse-Api-Key";
    public static final int DEFAULT_WAIT_TIMEOUT_SECONDS = 25;
    public static final int MIN_WAIT_TIMEOUT_SECONDS = 1;
    public static final int MAX_WAIT_TIMEOUT_SECONDS = 25;
    public static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final String OPENAPI_RESOURCE = "/openapi/aurelia-phase1.yaml";

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private final String host;
    private final int port;
    private final byte[] apiKeyBytes;
    private final BridgeState state;
    private final ServerExecutor serverExecutor;
    private final BridgeState.WorldOperations worldOperations;
    private final byte[] openApiSchemaBytes;

    private HttpServer httpServer;
    private ExecutorService virtualThreadExecutor;

    public BrainBridgeServer(
            String host,
            int port,
            String apiKey,
            BridgeState state,
            ServerExecutor serverExecutor,
            BridgeState.WorldOperations worldOperations
    ) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("BrainBridge API key must not be blank");
        }
        this.host = host;
        this.port = port;
        this.apiKeyBytes = apiKey.getBytes(StandardCharsets.UTF_8);
        this.state = state;
        this.serverExecutor = serverExecutor;
        this.worldOperations = worldOperations;
        this.openApiSchemaBytes = loadOpenApiSchema();
    }

    public synchronized void start() throws IOException {
        if (httpServer != null) {
            return;
        }
        HttpServer server = HttpServer.create(new InetSocketAddress(host, port), 0);
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/", this::handleRequest);
        server.start();

        this.httpServer = server;
        this.virtualThreadExecutor = executor;
        int boundPort = server.getAddress().getPort();
        state.setServerRunning(true);
        state.setBindAddress(host + ":" + boundPort);
    }

    public synchronized int boundPort() {
        return httpServer != null ? httpServer.getAddress().getPort() : -1;
    }

    public synchronized boolean isRunning() {
        return httpServer != null;
    }

    @Override
    public synchronized void close() {
        state.setServerRunning(false);
        state.setBindAddress("stopped");
        if (httpServer != null) {
            httpServer.stop(0);
            httpServer = null;
        }
        if (virtualThreadExecutor != null) {
            virtualThreadExecutor.shutdownNow();
            virtualThreadExecutor = null;
        }
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();

            if ("/health".equals(path)) {
                if (!"GET".equals(method)) {
                    sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                    return;
                }
                handleHealth(exchange);
                return;
            }

            if (!isAuthorized(exchange)) {
                sendError(exchange, 401, "Missing or invalid X-Muse-Api-Key header", "unauthorized");
                return;
            }

            switch (path) {
                case "/openapi.yaml" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    sendBytes(exchange, 200, "application/yaml; charset=utf-8", openApiSchemaBytes);
                }
                case "/session/join" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSessionJoin(exchange);
                }
                case "/session/leave" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSessionLeave(exchange);
                }
                case "/events/wait" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleEventsWait(exchange);
                }
                case "/chat/send" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleChatSend(exchange);
                }
                case "/identity" -> {
                    if (!"PATCH".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleIdentityPatch(exchange);
                }
                case "/adapters/list" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleAdaptersList(exchange);
                }
                case "/autonomy" -> {
                    if (!"PATCH".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleAutonomy(exchange);
                }
                case "/world/state" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleWorldState(exchange);
                }
                default -> sendError(exchange, 404, "Endpoint not found: " + path, "not_found");
            }
        } catch (BadRequestException e) {
            sendError(exchange, 400, e.getMessage(), "bad_request");
        } catch (ServiceUnavailableException e) {
            sendError(exchange, 503, e.getMessage(), "service_unavailable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 503, "Request interrupted", "interrupted");
        } catch (Exception e) {
            sendError(exchange, 500, "Internal bridge error", "internal_error");
        } finally {
            exchange.close();
        }
    }

    private void handleHealth(HttpExchange exchange) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "ok");
        body.put("mod_version", state.modVersion());
        body.put("server_running", state.isServerRunning());
        body.put("companion_online", state.isCompanionOnline());
        body.put("last_event_id", state.eventQueue().latestEventId());
        sendJson(exchange, 200, body);
    }

    private void handleSessionJoin(HttpExchange exchange) throws IOException {
        BridgeState.SessionJoinResult result = executeOnServer(worldOperations::joinCompanion);

        Map<String, Object> position = new LinkedHashMap<>();
        position.put("x", result.x());
        position.put("y", result.y());
        position.put("z", result.z());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("companion_online", result.companionOnline());
        body.put("already_online", result.alreadyOnline());
        body.put("uuid", result.uuid());
        body.put("username", result.username());
        body.put("dimension", result.dimension());
        body.put("position", position);
        body.put("restored_from_save", result.restoredFromSave());
        body.put("event_id", result.eventId());
        sendJson(exchange, 200, body);
    }

    private void handleSessionLeave(HttpExchange exchange) throws IOException {
        BridgeState.SessionLeaveResult result = executeOnServer(worldOperations::leaveCompanion);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("companion_online", result.companionOnline());
        body.put("already_offline", result.alreadyOffline());
        body.put("uuid", result.uuid());
        body.put("username", result.username());
        body.put("event_id", result.eventId());
        sendJson(exchange, 200, body);
    }

    private void handleEventsWait(HttpExchange exchange) throws IOException, InterruptedException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        long sinceId = parseLongParam(query.get("since_id"), 0L, "since_id");
        if (sinceId < 0L) {
            throw new BadRequestException("since_id must be >= 0");
        }
        int timeoutSeconds = parseIntParam(
                query.get("timeout"),
                DEFAULT_WAIT_TIMEOUT_SECONDS,
                "timeout"
        );
        if (timeoutSeconds < MIN_WAIT_TIMEOUT_SECONDS || timeoutSeconds > MAX_WAIT_TIMEOUT_SECONDS) {
            throw new BadRequestException("timeout must be between 1 and 25 seconds");
        }

        EventQueue.WaitResult result = state.eventQueue().waitForEvents(sinceId, Duration.ofSeconds(timeoutSeconds));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("events", result.events());
        body.put("last_id", result.lastId());
        body.put("timed_out", result.timedOut());
        body.put("world_paused", state.isWorldPaused());
        sendJson(exchange, 200, body);
    }

    private void handleChatSend(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String message = getOptionalString(json, "message").map(String::trim).orElse("");
        if (message.isEmpty()) {
            throw new BadRequestException("message must be a non-empty string");
        }
        String requestedSender = getOptionalString(json, "sender")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String optionalStatus = getOptionalString(json, "status")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if (optionalStatus != null && optionalStatus.length() > 64) {
            throw new BadRequestException("status must be at most 64 characters");
        }

        String resolvedSender = executeOnServer(() -> worldOperations.broadcastChat(requestedSender, message, optionalStatus));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sender", resolvedSender);
        payload.put("message", message);
        EventQueue.BridgeEvent event = state.eventQueue().publish("companion_chat", payload);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("sender", resolvedSender);
        body.put("message", message);
        body.put("event_id", event.id());
        sendJson(exchange, 200, body);
    }

    private void handleIdentityPatch(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String rawUsername = getOptionalString(json, "username").orElse(null);
        String rawModel = getOptionalString(json, "model")
                .or(() -> getOptionalString(json, "skin_model"))
                .orElse(null);
        String rawPngBase64 = getOptionalString(json, "png_base64").orElse(null);
        String rawUrl = getOptionalString(json, "url").orElse(null);
        String rawMojangUsername = getOptionalString(json, "mojang_username").orElse(null);
        boolean clearSkin = getOptionalBoolean(json, "clear_skin").orElse(false);

        if (json.has("skin") && !json.get("skin").isJsonNull()) {
            if (!json.get("skin").isJsonObject()) {
                throw new BadRequestException("skin must be a JSON object");
            }
            JsonObject skinObj = json.getAsJsonObject("skin");
            if (rawModel == null) {
                rawModel = getOptionalString(skinObj, "model").orElse(null);
            }
            if (rawPngBase64 == null) {
                rawPngBase64 = getOptionalString(skinObj, "png_base64").orElse(null);
            }
            if (rawUrl == null) {
                rawUrl = getOptionalString(skinObj, "url").orElse(null);
            }
            if (rawMojangUsername == null) {
                rawMojangUsername = getOptionalString(skinObj, "mojang_username").orElse(null);
            }
            if (!clearSkin) {
                clearSkin = getOptionalBoolean(skinObj, "clear").orElse(false);
            }
        }

        IdentityValidator.ValidatedPatch patch;
        try {
            patch = IdentityValidator.validatePatch(
                    rawUsername,
                    rawModel,
                    rawPngBase64,
                    rawUrl,
                    rawMojangUsername,
                    clearSkin
            );
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }

        BridgeState.IdentityUpdateResult result = executeOnServer(() -> worldOperations.updateIdentity(patch));

        Map<String, Object> skinMap = new LinkedHashMap<>();
        skinMap.put("source", result.skinSource());
        skinMap.put("model", result.skinModel());
        skinMap.put("has_value", result.hasSkinValue());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("uuid", result.uuid());
        body.put("username", result.username());
        body.put("skin", skinMap);
        body.put("companion_online", result.companionOnline());
        body.put("event_id", result.eventId());
        sendJson(exchange, 200, body);
    }

    private void handleAdaptersList(HttpExchange exchange) throws IOException {
        Map<String, Object> adapters = executeOnServer(worldOperations::listAdapters);
        sendJson(exchange, 200, adapters);
    }

    private void handleAutonomy(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String rawMode = getOptionalString(json, "mode").orElse("");
        BridgeState.AutonomyMode mode = BridgeState.AutonomyMode.fromWire(rawMode)
                .orElseThrow(() -> new BadRequestException("mode must be one of: off, assist, partner"));

        BridgeState.AutonomyChange change = state.setAutonomyMode(mode, "api");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("mode", change.newMode().wireName());
        body.put("previous_mode", change.previousMode().wireName());
        body.put("event_id", change.eventId());
        sendJson(exchange, 200, body);
    }

    private void handleWorldState(HttpExchange exchange) throws IOException {
        WorldStateSerializer.WorldStateData snapshot = executeOnServer(worldOperations::readWorldState);
        sendJson(exchange, 200, WorldStateSerializer.toResponseMap(snapshot));
    }

    private <T> T executeOnServer(Supplier<T> task) {
        if (!state.isServerRunning() || worldOperations == null) {
            throw new ServiceUnavailableException("Minecraft server is not running");
        }
        try {
            return serverExecutor.submit(task)
                    .get(serverExecutor.timeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new ServiceUnavailableException("Minecraft server thread timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceUnavailableException("Interrupted waiting for Minecraft server thread");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            throw new RuntimeException("Server task failed", cause);
        }
    }

    private boolean isAuthorized(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst(API_KEY_HEADER);
        if (header == null) {
            return false;
        }
        byte[] providedBytes = header.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(apiKeyBytes, providedBytes);
    }

    private static JsonObject readJsonObject(HttpExchange exchange) throws IOException {
        byte[] raw = readBodyBounded(exchange.getRequestBody());
        if (raw.length == 0) {
            throw new BadRequestException("Request body must be a JSON object");
        }
        String text = new String(raw, StandardCharsets.UTF_8);
        try {
            var element = JsonParser.parseString(text);
            if (!element.isJsonObject()) {
                throw new BadRequestException("Request body must be a JSON object");
            }
            return element.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new BadRequestException("Invalid JSON body");
        }
    }

    private static byte[] readBodyBounded(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new BadRequestException("Request body exceeds maximum allowed size");
        }
        return bytes;
    }

    private static Optional<String> getOptionalString(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return Optional.empty();
        }
        if (!json.get(key).isJsonPrimitive() || !json.get(key).getAsJsonPrimitive().isString()) {
            throw new BadRequestException(key + " must be a string");
        }
        return Optional.of(json.get(key).getAsString());
    }

    private static Optional<Boolean> getOptionalBoolean(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return Optional.empty();
        }
        if (!json.get(key).isJsonPrimitive() || !json.get(key).getAsJsonPrimitive().isBoolean()) {
            throw new BadRequestException(key + " must be a boolean");
        }
        return Optional.of(json.get(key).getAsBoolean());
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> params = new HashMap<>();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int idx = pair.indexOf('=');
            if (idx < 0) {
                params.put(decode(pair), "");
            } else {
                params.put(decode(pair.substring(0, idx)), decode(pair.substring(idx + 1)));
            }
        }
        return params;
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private static long parseLongParam(String raw, long defaultValue, String name) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(name + " must be an integer");
        }
    }

    private static int parseIntParam(String raw, int defaultValue, String name) {
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(name + " must be an integer");
        }
    }

    private static void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        sendBytes(exchange, status, "application/json; charset=utf-8", bytes);
    }

    private static void sendError(HttpExchange exchange, int status, String message, String code) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        body.put("code", code);
        sendJson(exchange, status, body);
    }

    private static void sendBytes(HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static byte[] loadOpenApiSchema() {
        try (InputStream in = BrainBridgeServer.class.getResourceAsStream(OPENAPI_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled OpenAPI schema resource: " + OPENAPI_RESOURCE);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read bundled OpenAPI schema", e);
        }
    }

    private static final class BadRequestException extends RuntimeException {
        BadRequestException(String message) {
            super(message);
        }
    }

    private static final class ServiceUnavailableException extends RuntimeException {
        ServiceUnavailableException(String message) {
            super(message);
        }
    }
}

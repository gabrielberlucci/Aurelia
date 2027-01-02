package dev.aurelia.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.aurelia.action.InputPulseSpec;
import dev.aurelia.action.DropBallistics;
import dev.aurelia.action.InteractHitMath;
import dev.aurelia.action.UseItemTracker;
import dev.aurelia.knowledge.BlockPaletteIndex;
import dev.aurelia.knowledge.BookIndex;
import dev.aurelia.knowledge.RecipeIndex;
import dev.aurelia.knowledge.RecipeTreeResolver;
import dev.aurelia.knowledge.TextureColorExtractor;
import dev.aurelia.locomotion.FlightMode;
import dev.aurelia.player.IdentityValidator;
import dev.aurelia.player.WorldStateSerializer;
import dev.aurelia.safety.RescuePolicy;
import dev.aurelia.skills.SkillHostApiCatalog;
import dev.aurelia.storage.BlockInspectionSupport;
import dev.aurelia.vision.VisionCaptureSpec;
import java.util.logging.Level;
import java.util.logging.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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

    private static final Logger LOGGER = Logger.getLogger("aurelia-bridge");

    public static final String API_KEY_HEADER = "X-Muse-Api-Key";
    public static final int DEFAULT_WAIT_TIMEOUT_SECONDS = 55;
    public static final int MIN_WAIT_TIMEOUT_SECONDS = 0;
    public static final int MAX_WAIT_TIMEOUT_SECONDS = 90;
    public static final int MAX_BODY_BYTES = 1024 * 1024;
    public static final int MAX_SCHEMATIC_UPLOAD_BODY_BYTES = 4 * 1024 * 1024;
    private static final String OPENAPI_RESOURCE = "/openapi/aurelia-openapi.yaml";
    private static final Set<String> VALID_VEHICLE_TYPES = Set.of("boat", "minecart", "mount", "any");
    private static final Set<String> VALID_FACES = Set.of("up", "down", "north", "south", "east", "west");
    private static final Set<String> VALID_HANDS = Set.of("main", "off");
    private static final Set<String> VALID_EQUIP_PRESETS = Set.of("best_weapon", "best_ranged", "best_armor", "shield", "offhand");
    private static final Set<String> VALID_UNEQUIP_SLOTS = Set.of(
            "mainhand", "main_hand", "main",
            "offhand", "off_hand", "off",
            "head", "helmet",
            "chest", "chestplate",
            "legs", "leggings",
            "feet", "boots",
            "armor", "all_armor", "all"
    );
    private static final Set<String> VALID_PLACE_NEAR = Set.of("self", "player");
    private static final Set<String> VALID_ATTACK_MODES = Set.of("kill", "hit");
    private static final Set<String> VALID_CRAFT_STATIONS = Set.of("crafting", "smelting", "enchanting", "anvil");
    private static final Set<String> VALID_TRADE_MODES = Set.of("list", "buy");
    private static final Set<String> VALID_SPELL_MODES = Set.of("cast", "list");
    private static final Set<String> VALID_TELEPORT_MODES = Set.of("list", "teleport");
    private static final Set<String> VALID_MEMORY_SECTIONS = Set.of(
            "all", "base_center", "waypoints", "chests", "death_history", "notes", "skill_state", "storage_terminals"
    );
    private static final Set<String> VALID_MEMORY_ACTIONS = Set.of(
            "set_base_center", "clear_base_center",
            "upsert_waypoint", "delete_waypoint",
            "upsert_note", "delete_note",
            "prune_chests", "delete_chest", "reload",
            "set_skill_state", "delete_skill_state", "clear_skill_state"
    );
    private static final Set<String> VALID_TRANSFER_DIRECTIONS = Set.of("deposit", "withdraw", "install_upgrade");
    private static final Set<String> VALID_STORAGE_TIERS = Set.of("inventory", "backpack", "network", "base_chest_map");
    private static final Set<String> VALID_QUEST_STATUSES = Set.of("all", "open", "in_progress", "completed", "unclaimed");

    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    private final String host;
    private final int port;
    private final byte[] apiKeyBytes;
    private final BridgeState state;
    private final ServerExecutor serverExecutor;
    private final BridgeState.WorldOperations worldOperations;
    private final byte[] openApiSchemaBytes;
    private final String openApiSchemaVersion;
    private final String openApiSchemaHash;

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
        this.openApiSchemaVersion = extractOpenApiVersion(this.openApiSchemaBytes);
        this.openApiSchemaHash = computeSha256Hex(this.openApiSchemaBytes);
    }

    public String openApiSchemaVersion() {
        return openApiSchemaVersion;
    }

    public String openApiSchemaHash() {
        return openApiSchemaHash;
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

            state.brainActivityTracker().onHttpActivity(path);

            switch (path) {
                case "/openapi.yaml" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    exchange.getResponseHeaders().set("ETag", "\"" + openApiSchemaHash + "\"");
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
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
                case "/status" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleStatus(exchange);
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
                case "/adapters/call" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleAdaptersCall(exchange);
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
                case "/world/scan" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleWorldScan(exchange);
                }
                case "/world/spatial_summary" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleWorldSpatialSummary(exchange);
                }
                case "/world/inspect_block" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleWorldInspectBlock(exchange);
                }
                case "/world/inspect_block_api" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleWorldInspectBlockApi(exchange);
                }
                case "/world/invoke_block_api" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleWorldInvokeBlockApi(exchange);
                }
                case "/mod_api/approvals" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleModApiApprovals(exchange);
                }
                case "/vision/capture_player_view" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleVisionCapturePlayerView(exchange);
                }
                case "/safety/request_confirmation" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSafetyConfirmation(exchange);
                }
                case "/action/move" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionMove(exchange);
                }
                case "/action/follow" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionFollow(exchange);
                }
                case "/action/board_vehicle" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionBoardVehicle(exchange);
                }
                case "/action/mine" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionMine(exchange);
                }
                case "/action/place" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionPlace(exchange);
                }
                case "/action/attack" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionAttack(exchange);
                }
                case "/action/drop" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionDrop(exchange);
                }
                case "/action/eat" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionEat(exchange);
                }
                case "/action/interact" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionInteract(exchange);
                }
                case "/action/equip" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionEquip(exchange);
                }
                case "/action/unequip" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionUnequip(exchange);
                }
                case "/action/look" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionLook(exchange);
                }
                case "/action/use_item" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionUseItem(exchange);
                }
                case "/action/hotbar" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionHotbar(exchange);
                }
                case "/action/sleep" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionSleep(exchange);
                }
                case "/action/respawn" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionRespawn(exchange);
                }
                case "/action/rescue" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionRescue(exchange);
                }
                case "/action/input" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionInput(exchange);
                }
                case "/action/cast_spell" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionCastSpell(exchange);
                }
                case "/action/teleport" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionTeleport(exchange);
                }
                case "/action/command" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionCommand(exchange);
                }
                case "/action/commands" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleListCommands(exchange);
                }
                case "/action/craft" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionCraft(exchange);
                }
                case "/action/trade" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionTrade(exchange);
                }
                case "/action/stop" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleActionStop(exchange);
                }
                case "/memory/world" -> {
                    if ("GET".equals(method)) {
                        handleMemoryWorldGet(exchange);
                    } else if ("POST".equals(method)) {
                        handleMemoryWorldPost(exchange);
                    } else {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                    }
                }
                case "/storage/search" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleStorageSearch(exchange);
                }
                case "/container/inspect" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleContainerInspect(exchange);
                }
                case "/container/click_button" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleContainerClickButton(exchange);
                }
                case "/container/transfer" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleContainerTransfer(exchange);
                }
                case "/knowledge/recipes/search" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleKnowledgeRecipesSearch(exchange);
                }
                case "/knowledge/recipes/tree" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleKnowledgeRecipesTree(exchange);
                }
                case "/knowledge/books/search" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleKnowledgeBooksSearch(exchange);
                }
                case "/knowledge/blocks/palette" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleKnowledgeBlocksPalette(exchange);
                }
                case "/quests/chapters" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleQuestsChapters(exchange);
                }
                case "/quests/progress" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleQuestsProgress(exchange);
                }
                case "/quests/claim" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleQuestsClaim(exchange);
                }
                case "/skills/save" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSkillsSave(exchange);
                }
                case "/skills/list" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSkillsList(exchange);
                }
                case "/skills/run" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSkillsRun(exchange);
                }
                case "/skills/host_api" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleSkillsHostApi(exchange);
                }
                case "/build/blueprint/create" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildBlueprintCreate(exchange);
                }
                case "/build/schematic/upload" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildSchematicUpload(exchange);
                }
                case "/build/schematic/list" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildSchematicList(exchange);
                }
                case "/build/bom" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildBom(exchange);
                }
                case "/build/preview" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildPreview(exchange);
                }
                case "/build/execute" -> {
                    if (!"POST".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildExecute(exchange);
                }
                case "/build/checkpoint" -> {
                    if (!"GET".equals(method)) {
                        sendError(exchange, 405, "Method not allowed", "method_not_allowed");
                        return;
                    }
                    handleBuildCheckpoint(exchange);
                }
                default -> sendError(exchange, 404, "Endpoint not found: " + path, "not_found");
            }
        } catch (BadRequestException e) {
            sendError(exchange, 400, e.getMessage(), "bad_request");
        } catch (ConflictException e) {
            sendError(exchange, 409, e.getMessage(), e.code());
        } catch (ServiceUnavailableException e) {
            sendError(exchange, 503, e.getMessage(), "service_unavailable");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sendError(exchange, 503, "Request interrupted", "interrupted");
        } catch (Exception e) {
            LOGGER.log(
                    Level.SEVERE,
                    "Unhandled bridge error on " + exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath(),
                    e
            );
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
        body.put("schema_version", openApiSchemaVersion);
        body.put("schema_hash", openApiSchemaHash);
        body.put("openapi_path", "/openapi.yaml");
        body.put("server_instructions", BridgeInstructions.SERVER_INSTRUCTIONS);
        sendJson(exchange, 200, body);
    }

    private void handleSessionJoin(HttpExchange exchange) throws IOException {
        BridgeState.SessionJoinResult result = executeOnServer(worldOperations::joinCompanion);
        if (!result.alreadyOnline()) {
            state.brainActivityTracker().onSessionJoin();
        }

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
        body.put("schema_version", openApiSchemaVersion);
        body.put("schema_hash", openApiSchemaHash);
        body.put("openapi_path", "/openapi.yaml");
        body.put("server_instructions", BridgeInstructions.SERVER_INSTRUCTIONS);
        sendJson(exchange, 200, body);
    }

    private void handleSessionLeave(HttpExchange exchange) throws IOException {
        BridgeState.SessionLeaveResult result = executeOnServer(worldOperations::leaveCompanion);
        if (!result.alreadyOffline()) {
            state.brainActivityTracker().onSessionLeave();
        }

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
            throw new BadRequestException("timeout must be between 0 and 90 seconds");
        }
        EventQueue.WaitMode mode;
        try {
            mode = EventQueue.WaitMode.parse(query.get("mode"));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        boolean includeTelemetry = "true".equalsIgnoreCase(query.get("include_telemetry"));
        boolean includeSnapshot = "true".equalsIgnoreCase(query.get("include_snapshot"));

        BrainActivityTracker tracker = state.brainActivityTracker();
        tracker.onWaitEntered();
        boolean hadWork = false;
        try {
            EventQueue.WaitResult result = state.eventQueue().waitForEvents(
                    sinceId,
                    Duration.ofSeconds(timeoutSeconds),
                    mode,
                    includeTelemetry
            );

            Map<String, Object> snapshotMap = null;
            if (mode != EventQueue.WaitMode.CHAT
                    && state.autonomyMode() == BridgeState.AutonomyMode.PARTNER
                    && state.isCompanionOnline()) {
                boolean sawSnapshotEvent = result.events().stream().anyMatch(e -> "opportunity_snapshot".equals(e.type()));
                if (includeSnapshot && state.isServerRunning() && worldOperations != null) {
                    snapshotMap = executeOnServer(worldOperations::buildOpportunitySnapshot);
                } else if (sawSnapshotEvent || state.hasUnreadOpportunitySnapshot()) {
                    var consumed = state.consumeUnreadOpportunitySnapshot();
                    if (consumed != null) {
                        snapshotMap = consumed.toResponseMap();
                    } else {
                        var peeked = state.peekOpportunitySnapshot();
                        if (peeked != null) {
                            snapshotMap = peeked.toResponseMap();
                        }
                    }
                } else if (includeSnapshot) {
                    var peeked = state.peekOpportunitySnapshot();
                    if (peeked != null) {
                        snapshotMap = peeked.toResponseMap();
                    }
                }
            }

            hadWork = !result.events().isEmpty() || snapshotMap != null;

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("events", result.events());
            body.put("chat_events", result.chatEvents());
            body.put("last_id", result.lastId());
            body.put("last_chat_id", result.lastChatId());
            body.put("suppressed_telemetry_count", result.suppressedTelemetryCount());
            body.put("timed_out", result.timedOut());
            body.put("world_paused", state.isWorldPaused());
            body.put("opportunity_snapshot", snapshotMap);
            sendJson(exchange, 200, body);
        } finally {
            tracker.onWaitExited(hadWork);
        }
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
        if (optionalStatus != null) {
            BrainActivityTracker tracker = state.brainActivityTracker();
            if ("idle".equalsIgnoreCase(optionalStatus)) {
                tracker.clearExplicitStatus();
            } else {
                tracker.setExplicitStatus(optionalStatus, 60, true);
            }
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

    private void handleStatus(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        boolean clear = getOptionalBoolean(json, "clear").orElse(false);
        String rawStatus = getOptionalString(json, "status")
                .map(String::trim)
                .orElse(null);
        if (rawStatus != null && rawStatus.isEmpty()) {
            rawStatus = null;
        }
        if (rawStatus != null && rawStatus.length() > 64) {
            throw new BadRequestException("status must be at most 64 characters");
        }
        if (!clear && rawStatus == null) {
            throw new BadRequestException("status is required unless clear is true");
        }
        int ttlSeconds = Math.clamp(getOptionalInt(json, "ttl_seconds").orElse(60), 1, 120);
        boolean clearOnWait = getOptionalBoolean(json, "clear_on_wait").orElse(true);
        if (!state.isCompanionOnline()) {
            throw new ConflictException("companion_offline", "Companion is offline");
        }
        BrainActivityTracker tracker = state.brainActivityTracker();
        boolean shouldClear = clear || (rawStatus != null && "idle".equalsIgnoreCase(rawStatus));
        if (shouldClear) {
            tracker.clearExplicitStatus();
        } else {
            tracker.setExplicitStatus(rawStatus, ttlSeconds, clearOnWait);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("status", tracker.effectiveStatus());
        body.put("explicit_status", tracker.explicitStatus());
        body.put("ttl_seconds", ttlSeconds);
        body.put("clear_on_wait", clearOnWait);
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

    private void handleQuestsChapters(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        boolean includeQuests = "true".equalsIgnoreCase(query.get("include_quests"));
        String group = query.get("group");
        int limit = parseIntParam(query.get("limit"), 30, "limit");
        if (limit < 1 || limit > 100) {
            throw new BadRequestException("limit must be between 1 and 100");
        }
        Map<String, Object> result = executeOnServer(() -> worldOperations.listQuestChapters(includeQuests, group, limit));
        sendJson(exchange, 200, result);
    }

    private void handleQuestsProgress(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String chapterId = query.get("chapter_id");
        String questId = query.get("quest_id");
        String rawStatus = query.get("status");
        String status = (rawStatus == null || rawStatus.isBlank())
                ? "all"
                : rawStatus.trim().toLowerCase(Locale.ROOT);
        if (!VALID_QUEST_STATUSES.contains(status)) {
            throw new BadRequestException("status must be one of: all, open, in_progress, completed, unclaimed");
        }
        int limit = parseIntParam(query.get("limit"), 30, "limit");
        if (limit < 1 || limit > 100) {
            throw new BadRequestException("limit must be between 1 and 100");
        }
        Map<String, Object> result = executeOnServer(() -> worldOperations.readQuestProgress(chapterId, questId, status, limit));
        sendJson(exchange, 200, result);
    }

    private void handleQuestsClaim(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String questId = getOptionalString(json, "quest_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String rewardId = getOptionalString(json, "reward_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        boolean claimAll = getOptionalBoolean(json, "claim_all").orElse(false);
        if (questId == null && rewardId == null && !claimAll) {
            throw new BadRequestException("Provide quest_id, reward_id, or claim_all: true");
        }
        BridgeState.QuestClaimRequest req = new BridgeState.QuestClaimRequest(questId, rewardId, claimAll);
        Map<String, Object> result = executeOnServer(() -> worldOperations.claimQuestRewards(req));
        sendJson(exchange, 200, result);
    }

    private void handleAdaptersList(HttpExchange exchange) throws IOException {
        Map<String, Object> adapters = executeOnServer(worldOperations::listAdapters);
        sendJson(exchange, 200, adapters);
    }

    private void handleAdaptersCall(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String adapterId = getOptionalString(json, "adapter_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse("");
        if (adapterId.isEmpty()) {
            throw new BadRequestException("adapter_id must be a non-empty string");
        }
        String action = getOptionalString(json, "action")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse("");
        if (action.isEmpty()) {
            throw new BadRequestException("action must be a non-empty string");
        }
        Map<String, Object> params = new LinkedHashMap<>();
        if (json.has("params") && !json.get("params").isJsonNull()) {
            if (!json.get("params").isJsonObject()) {
                throw new BadRequestException("params must be a JSON object");
            }
            for (var entry : json.getAsJsonObject("params").entrySet()) {
                params.put(entry.getKey(), jsonToJava(entry.getValue()));
            }
        }
        BridgeState.AdapterCallRequest req = new BridgeState.AdapterCallRequest(adapterId, action, params);
        Map<String, Object> result = executeOnServer(() -> worldOperations.callAdapter(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionTeleport(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String mode = getOptionalString(json, "mode")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("list");
        if (!VALID_TELEPORT_MODES.contains(mode)) {
            throw new BadRequestException("mode must be one of: list, teleport");
        }
        String destinationId = getOptionalString(json, "destination_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String name = getOptionalString(json, "name")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String provider = getOptionalString(json, "provider")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String itemId = getOptionalString(json, "item_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String confirmationId = getOptionalString(json, "confirmation_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        BridgeState.Vec3Input target = null;
        if (json.has("target") && !json.get("target").isJsonNull()) {
            target = parseVec3Object(json, "target");
        }
        if ("teleport".equals(mode) && destinationId == null && name == null && itemId == null && target == null) {
            throw new BadRequestException("Provide destination_id, name, item_id, or target when mode=teleport");
        }
        BridgeState.TeleportActionRequest req = new BridgeState.TeleportActionRequest(
                mode, destinationId, name, provider, target, itemId, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.teleportAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionCommand(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String rawCommand = getOptionalString(json, "command")
                .map(String::trim)
                .orElse("");
        if (rawCommand.startsWith("/")) {
            rawCommand = rawCommand.substring(1).trim();
        }
        if (rawCommand.isEmpty()) {
            throw new BadRequestException("command must be a non-empty string");
        }
        if (rawCommand.length() > 256) {
            throw new BadRequestException("command exceeds maximum length of 256 characters");
        }
        if (rawCommand.indexOf('\n') >= 0 || rawCommand.indexOf('\r') >= 0) {
            throw new BadRequestException("command must be a single line");
        }
        BridgeState.CommandActionRequest req = new BridgeState.CommandActionRequest(rawCommand);
        Map<String, Object> result = executeOnServer(() -> worldOperations.commandAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleListCommands(HttpExchange exchange) throws IOException {
        Map<String, Object> result = executeOnServer(worldOperations::listCommands);
        sendJson(exchange, 200, result);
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

    private void handleWorldScan(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        BridgeState.Vec3Input center = json.has("center") && !json.get("center").isJsonNull()
                ? parseVec3Object(json, "center")
                : null;
        int radius = getOptionalInt(json, "radius").orElse(16);
        if (radius < 1) {
            throw new BadRequestException("radius must be >= 1");
        }
        List<String> blockFilters = getOptionalStringList(json, "block_filters");
        boolean includeEntities = getOptionalBoolean(json, "include_entities").orElse(true);
        boolean includeMultiblocks = getOptionalBoolean(json, "include_multiblocks").orElse(false);
        if (!includeMultiblocks) {
            for (String filter : blockFilters) {
                if (filter != null && "multiblocks".equalsIgnoreCase(filter.trim())) {
                    includeMultiblocks = true;
                    break;
                }
            }
        }

        BridgeState.WorldScanRequest req = new BridgeState.WorldScanRequest(
                center, radius, blockFilters, includeEntities, includeMultiblocks
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.scanWorld(req));
        sendJson(exchange, 200, result);
    }

    private void handleWorldSpatialSummary(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        BridgeState.Vec3Input center = json.has("center") && !json.get("center").isJsonNull()
                ? parseVec3Object(json, "center")
                : null;
        int radius = getOptionalInt(json, "radius").orElse(8);
        boolean includeMultiblocks = getOptionalBoolean(json, "include_multiblocks").orElse(true);
        BridgeState.SpatialSummaryRequest req = new BridgeState.SpatialSummaryRequest(
                center, radius, includeMultiblocks
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.spatialSummary(req));
        sendJson(exchange, 200, result);
    }

    private void handleWorldInspectBlock(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.BlockPosInput pos = parseBlockPosFlexible(json);
        String dimension = getOptionalString(json, "dimension")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        boolean includeNbt = getOptionalBoolean(json, "include_nbt").orElse(false);
        boolean includeContainerData = getOptionalBoolean(json, "include_container_data").orElse(true);

        BridgeState.BlockInspectRequest req = new BridgeState.BlockInspectRequest(
                pos, dimension, includeNbt, includeContainerData
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.inspectBlock(req));
        sendJson(exchange, 200, result);
    }

    private void handleWorldInspectBlockApi(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.BlockPosInput pos = parseBlockPosFlexible(json);
        String dimension = getOptionalString(json, "dimension")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        boolean includeMenu = getOptionalBoolean(json, "include_menu").orElse(false);

        BridgeState.BlockApiInspectRequest req = new BridgeState.BlockApiInspectRequest(
                pos, dimension, includeMenu
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.inspectBlockApi(req));
        sendJson(exchange, 200, result);
    }

    private void handleWorldInvokeBlockApi(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.BlockPosInput pos = parseBlockPosFlexible(json);
        String dimension = getOptionalString(json, "dimension")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String method = getOptionalString(json, "method").map(String::trim).orElse("");
        if (method.isEmpty()) {
            throw new BadRequestException("method must be a non-empty string");
        }
        String hopPath = getOptionalString(json, "hop_path")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String target = getOptionalString(json, "target")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse("block_entity");
        if (!"block_entity".equals(target) && !"menu".equals(target)) {
            throw new BadRequestException("target must be 'block_entity' or 'menu'");
        }
        List<Object> args = new ArrayList<>();
        if (json.has("args") && !json.get("args").isJsonNull()) {
            if (!json.get("args").isJsonArray()) {
                throw new BadRequestException("args must be a JSON array");
            }
            for (JsonElement elem : json.getAsJsonArray("args")) {
                args.add(jsonToJava(elem));
            }
        }
        List<String> paramTypes = getOptionalStringList(json, "param_types");
        String approvalId = getOptionalString(json, "approval_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String confirmationId = getOptionalString(json, "confirmation_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);

        BridgeState.BlockApiInvokeRequest req = new BridgeState.BlockApiInvokeRequest(
                pos, dimension, hopPath, method, args, paramTypes, target, approvalId, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.invokeBlockApi(req));
        sendJson(exchange, 200, result);
    }

    private void handleModApiApprovals(HttpExchange exchange) throws IOException {
        Map<String, Object> result = executeOnServer(worldOperations::listModApiApprovals);
        sendJson(exchange, 200, result);
    }

    private void handleSafetyConfirmation(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String action = getOptionalString(json, "action").map(String::trim).orElse("");
        if (action.isEmpty()) {
            throw new BadRequestException("action must be a non-empty string");
        }
        String summary = getOptionalString(json, "summary")
                .or(() -> getOptionalString(json, "prompt"))
                .map(String::trim)
                .orElse("");
        if (summary.isEmpty()) {
            throw new BadRequestException("summary must be a non-empty string");
        }
        String scope = getOptionalString(json, "scope").map(String::trim).orElse("");
        Integer timeoutSeconds = getOptionalInt(json, "timeout_seconds").orElse(null);
        if (timeoutSeconds != null && (timeoutSeconds < 10 || timeoutSeconds > 600)) {
            throw new BadRequestException("timeout_seconds must be between 10 and 600");
        }
        Map<String, Object> details = new LinkedHashMap<>();
        if (json.has("details") && !json.get("details").isJsonNull()) {
            if (!json.get("details").isJsonObject()) {
                throw new BadRequestException("details must be a JSON object");
            }
            for (var entry : json.getAsJsonObject("details").entrySet()) {
                details.put(entry.getKey(), entry.getValue().isJsonPrimitive()
                        ? entry.getValue().getAsString()
                        : entry.getValue().toString());
            }
        }

        BridgeState.ConfirmationRequestInput req = new BridgeState.ConfirmationRequestInput(
                action, summary, scope, details, timeoutSeconds
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.requestConfirmation(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionMove(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.Vec3Input target = json.has("target") && !json.get("target").isJsonNull()
                ? parseVec3Object(json, "target")
                : parseInlineVec3(json);
        double tolerance = getOptionalDouble(json, "tolerance").orElse(1.5);
        if (tolerance < 0.25 || tolerance > 16.0) {
            throw new BadRequestException("tolerance must be between 0.25 and 16.0");
        }
        Boolean destructive = getOptionalBoolean(json, "destructive").orElse(null);
        Optional<Boolean> allowFlightOpt = getOptionalBoolean(json, "allow_flight");
        Optional<String> rawFlightModeOpt = getOptionalString(json, "flight_mode")
                .map(String::trim)
                .filter(s -> !s.isEmpty());
        FlightMode flightMode = resolveRequestedFlightMode(rawFlightModeOpt, allowFlightOpt);
        boolean allowFlight = flightMode.allowsFlight();
        boolean sprint = getOptionalBoolean(json, "sprint").orElse(true);
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.MoveActionRequest req = new BridgeState.MoveActionRequest(
                target, tolerance, destructive, allowFlight, sprint, confirmationId, flightMode.wireName()
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startMoveAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionFollow(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String player = getOptionalString(json, "player").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        if (player == null && entityId == null) {
            throw new BadRequestException("Either player or entity_id must be provided");
        }
        double minDistance = getOptionalDouble(json, "min_distance").orElse(2.5);
        double maxDistance = getOptionalDouble(json, "max_distance").orElse(6.0);
        if (minDistance < 1.0 || maxDistance < minDistance) {
            throw new BadRequestException("min_distance must be >= 1.0 and max_distance must be >= min_distance");
        }
        Boolean destructive = getOptionalBoolean(json, "destructive").orElse(null);
        Optional<Boolean> allowFlightOpt = getOptionalBoolean(json, "allow_flight");
        Optional<String> rawFlightModeOpt = getOptionalString(json, "flight_mode")
                .map(String::trim)
                .filter(s -> !s.isEmpty());
        FlightMode flightMode = resolveRequestedFlightMode(rawFlightModeOpt, allowFlightOpt);
        boolean allowFlight = flightMode.allowsFlight();

        BridgeState.FollowActionRequest req = new BridgeState.FollowActionRequest(
                player, entityId, minDistance, maxDistance, destructive, allowFlight, flightMode.wireName()
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startFollowAction(req));
        sendJson(exchange, 200, result);
    }

    private static FlightMode resolveRequestedFlightMode(
            Optional<String> rawFlightModeOpt,
            Optional<Boolean> allowFlightOpt
    ) {
        if (rawFlightModeOpt.isPresent()) {
            FlightMode parsed = FlightMode.fromWire(rawFlightModeOpt.get())
                    .orElseThrow(() -> new BadRequestException(
                            "flight_mode must be one of: auto, prefer_flight, ground_only"));
            if (allowFlightOpt.isPresent() && !allowFlightOpt.get()) {
                return FlightMode.GROUND_ONLY;
            }
            return parsed;
        }
        boolean allowFlight = allowFlightOpt.orElse(true);
        return allowFlight ? FlightMode.AUTO : FlightMode.GROUND_ONLY;
    }

    private void handleActionBoardVehicle(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        boolean dismount = getOptionalBoolean(json, "dismount").orElse(false);
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        String type = getOptionalString(json, "type")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("any");
        if (!VALID_VEHICLE_TYPES.contains(type)) {
            throw new BadRequestException("type must be one of: boat, minecart, mount, any");
        }
        double radius = getOptionalDouble(json, "radius").orElse(16.0);
        if (radius < 1.0 || radius > 48.0) {
            throw new BadRequestException("radius must be between 1.0 and 48.0");
        }

        BridgeState.BoardVehicleRequest req = new BridgeState.BoardVehicleRequest(dismount, entityId, type, radius);
        Map<String, Object> result = executeOnServer(() -> worldOperations.startBoardVehicleAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionMine(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        List<BridgeState.BlockPosInput> targets = new ArrayList<>();
        if (json.has("targets") && !json.get("targets").isJsonNull()) {
            if (!json.get("targets").isJsonArray()) {
                throw new BadRequestException("targets must be a JSON array");
            }
            JsonArray arr = json.getAsJsonArray("targets");
            if (arr.isEmpty() || arr.size() > 16) {
                throw new BadRequestException("targets must contain between 1 and 16 positions");
            }
            for (JsonElement elem : arr) {
                if (!elem.isJsonObject()) {
                    throw new BadRequestException("Each entry in targets must be an object with x, y, z");
                }
                targets.add(parseBlockPos(elem.getAsJsonObject()));
            }
        } else if (json.has("target") && !json.get("target").isJsonNull()) {
            if (!json.get("target").isJsonObject()) {
                throw new BadRequestException("target must be a JSON object with x, y, z");
            }
            targets.add(parseBlockPos(json.getAsJsonObject("target")));
        } else {
            targets.add(parseBlockPos(json));
        }

        boolean requireTool = getOptionalBoolean(json, "require_tool").orElse(false);
        boolean collectDrops = getOptionalBoolean(json, "collect_drops").orElse(true);
        boolean ultimine = getOptionalBoolean(json, "ultimine").orElse(false);
        String ultimineShape = getOptionalString(json, "ultimine_shape")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(ultimine ? "shapeless" : null);
        String direction = getOptionalString(json, "direction")
                .or(() -> getOptionalString(json, "face"))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if (direction != null && !VALID_FACES.contains(direction)) {
            throw new BadRequestException("direction must be one of: up, down, north, south, east, west");
        }
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.MineActionRequest req = new BridgeState.MineActionRequest(
                List.copyOf(targets), requireTool, confirmationId, collectDrops, ultimine, ultimineShape, direction
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startMineAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionPlace(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String itemId = getOptionalString(json, "item_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElseThrow(() -> new BadRequestException("item_id must be a non-empty string"));

        BridgeState.BlockPosInput pos = null;
        if (json.has("pos") && !json.get("pos").isJsonNull()) {
            if (!json.get("pos").isJsonObject()) {
                throw new BadRequestException("pos must be a JSON object with x, y, z");
            }
            pos = parseBlockPos(json.getAsJsonObject("pos"));
        }

        String near = getOptionalString(json, "near")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("self");
        if (!VALID_PLACE_NEAR.contains(near)) {
            throw new BadRequestException("near must be one of: self, player");
        }
        String playerName = getOptionalString(json, "player_name")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String face = getOptionalString(json, "face")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if (face != null && !VALID_FACES.contains(face)) {
            throw new BadRequestException("face must be one of: up, down, north, south, east, west");
        }
        boolean pullFromStorage = getOptionalBoolean(json, "pull_from_storage").orElse(true);
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.PlaceActionRequest req = new BridgeState.PlaceActionRequest(
                itemId, pos, near, playerName, face, pullFromStorage, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startPlaceAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionAttack(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        String entityType = getOptionalString(json, "entity_type")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if (entityId == null && entityType == null) {
            throw new BadRequestException("At least one of entity_id or entity_type must be provided");
        }
        double radius = getOptionalDouble(json, "radius").orElse(16.0);
        if (Double.isNaN(radius) || radius < 1.0 || radius > 32.0) {
            radius = Math.max(1.0, Math.min(32.0, Double.isNaN(radius) ? 16.0 : radius));
        }
        String mode = getOptionalString(json, "mode")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("kill");
        if (!VALID_ATTACK_MODES.contains(mode)) {
            throw new BadRequestException("mode must be one of: kill, hit");
        }
        boolean collectDrops = getOptionalBoolean(json, "collect_drops").orElse(true);
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.AttackActionRequest req = new BridgeState.AttackActionRequest(
                entityId, entityType, radius, mode, collectDrops, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startAttackAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionDrop(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String itemId = getOptionalString(json, "item_id")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        Integer inventorySlot = getOptionalInt(json, "inventory_slot").orElse(null);
        if (itemId == null && inventorySlot == null) {
            throw new BadRequestException("One of item_id or inventory_slot must be provided");
        }
        if (inventorySlot != null && (inventorySlot < 0 || inventorySlot > 35)) {
            throw new BadRequestException("inventory_slot must be between 0 and 35");
        }
        Integer count = getOptionalInt(json, "count").orElse(null);
        if (count != null && count <= 0) {
            throw new BadRequestException("count must be >= 1");
        }
        boolean dropAll = getOptionalBoolean(json, "drop_all").orElse(false);
        String towardPlayer = getOptionalString(json, "toward_player")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);
        BridgeState.Vec3Input target = null;
        if (json.has("target") && !json.get("target").isJsonNull()) {
            target = parseVec3Object(json, "target");
        }
        BridgeState.BlockPosInput block = null;
        if (json.has("block") && !json.get("block").isJsonNull()) {
            if (!json.get("block").isJsonObject()) {
                throw new BadRequestException("block must be a JSON object with x, y, z");
            }
            block = parseBlockPos(json.getAsJsonObject("block"));
        }
        Integer pickupDelayTicks = getOptionalInt(json, "pickup_delay_ticks").orElse(null);
        if (pickupDelayTicks != null
                && (pickupDelayTicks < DropBallistics.MIN_PICKUP_DELAY_TICKS
                || pickupDelayTicks > DropBallistics.MAX_PICKUP_DELAY_TICKS)) {
            throw new BadRequestException("pickup_delay_ticks must be between "
                    + DropBallistics.MIN_PICKUP_DELAY_TICKS + " and " + DropBallistics.MAX_PICKUP_DELAY_TICKS);
        }

        BridgeState.DropActionRequest req = new BridgeState.DropActionRequest(
                itemId, inventorySlot, count, dropAll, towardPlayer, confirmationId, target, block, pickupDelayTicks
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.dropItem(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionEat(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String itemId = getOptionalString(json, "item_id")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        Integer inventorySlot = getOptionalInt(json, "inventory_slot").orElse(null);
        if (inventorySlot != null && (inventorySlot < 0 || inventorySlot > 35)) {
            throw new BadRequestException("inventory_slot must be between 0 and 35");
        }

        BridgeState.EatActionRequest req = new BridgeState.EatActionRequest(itemId, inventorySlot);
        Map<String, Object> result = executeOnServer(() -> worldOperations.startEatAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionInteract(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        BridgeState.BlockPosInput block = null;
        if (json.has("target") && !json.get("target").isJsonNull()) {
            if (!json.get("target").isJsonObject()) {
                throw new BadRequestException("target must be a JSON object with x, y, z");
            }
            block = parseBlockPos(json.getAsJsonObject("target"));
        } else if (json.has("block") && !json.get("block").isJsonNull()) {
            if (!json.get("block").isJsonObject()) {
                throw new BadRequestException("block must be a JSON object with x, y, z");
            }
            block = parseBlockPos(json.getAsJsonObject("block"));
        } else if (entityId == null && json.has("x") && json.has("y") && json.has("z")) {
            block = parseBlockPos(json);
        }

        if (block == null && entityId == null) {
            throw new BadRequestException("Either target block {x, y, z} or entity_id must be provided");
        }

        String face = getOptionalString(json, "face")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("up");
        if (!VALID_FACES.contains(face)) {
            throw new BadRequestException("face must be one of: up, down, north, south, east, west");
        }
        String hand = getOptionalString(json, "hand")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("main");
        if (!VALID_HANDS.contains(hand)) {
            throw new BadRequestException("hand must be one of: main, off");
        }
        boolean sneak = getOptionalBoolean(json, "sneak").orElse(false);
        boolean ultimine = getOptionalBoolean(json, "ultimine").orElse(false);
        String ultimineShape = getOptionalString(json, "ultimine_shape")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(ultimine ? "shapeless" : null);
        boolean collectDrops = getOptionalBoolean(json, "collect_drops").orElse(ultimine);
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);
        BridgeState.Vec3Input hitOffset = null;
        if (json.has("hit_offset") && !json.get("hit_offset").isJsonNull()) {
            hitOffset = parseVec3Object(json, "hit_offset");
            try {
                InteractHitMath.validateHitOffset(hitOffset.x(), hitOffset.y(), hitOffset.z());
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(e.getMessage());
            }
        }

        BridgeState.InteractActionRequest req = new BridgeState.InteractActionRequest(
                block, face, entityId, hand, sneak, confirmationId, ultimine, ultimineShape, collectDrops, hitOffset
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startInteractAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionEquip(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String preset = getOptionalString(json, "preset")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String itemId = getOptionalString(json, "item_id")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        Integer inventorySlot = getOptionalInt(json, "inventory_slot").orElse(null);
        Integer hotbarSlot = getOptionalInt(json, "hotbar_slot").orElse(null);
        String targetSlot = getOptionalString(json, "slot")
                .or(() -> getOptionalString(json, "target_slot"))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);

        if (preset == null && itemId == null && inventorySlot == null && hotbarSlot == null) {
            throw new BadRequestException("One of preset, item_id, inventory_slot, or hotbar_slot must be provided");
        }
        if (preset != null && !VALID_EQUIP_PRESETS.contains(preset)) {
            throw new BadRequestException("preset must be one of: best_weapon, best_ranged, best_armor, shield, offhand");
        }
        if (inventorySlot != null && (inventorySlot < 0 || inventorySlot > 35)) {
            throw new BadRequestException("inventory_slot must be between 0 and 35");
        }
        if (hotbarSlot != null && (hotbarSlot < 0 || hotbarSlot > 8)) {
            throw new BadRequestException("hotbar_slot must be between 0 and 8");
        }

        BridgeState.EquipActionRequest req = new BridgeState.EquipActionRequest(
                preset, itemId, inventorySlot, targetSlot, hotbarSlot
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.equipAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionUnequip(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String slot = getOptionalString(json, "slot")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if (slot == null) {
            throw new BadRequestException("slot must be provided");
        }
        boolean isCurio = slot.startsWith("curio:") && slot.length() > "curio:".length();
        if (!VALID_UNEQUIP_SLOTS.contains(slot) && !isCurio) {
            throw new BadRequestException(
                    "slot must be one of: mainhand, offhand, head, chest, legs, feet, armor, or curio:<slot_id>");
        }
        Integer slotIndex = getOptionalInt(json, "slot_index").orElse(null);
        if (slotIndex != null && slotIndex < 0) {
            throw new BadRequestException("slot_index must be >= 0");
        }
        boolean drop = getOptionalBoolean(json, "drop").orElse(false);
        String confirmationId = getOptionalString(json, "confirmation_id")
                .map(s -> s.trim())
                .filter(s -> !s.isEmpty())
                .orElse(null);

        BridgeState.UnequipActionRequest req = new BridgeState.UnequipActionRequest(
                slot, slotIndex, drop, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.unequipAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionLook(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.Vec3Input target = json.has("target") && !json.get("target").isJsonNull()
                ? parseVec3Object(json, "target")
                : null;
        BridgeState.BlockPosInput block = parseOptionalBlockPos(json, "block");
        String face = getOptionalString(json, "face")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if (face != null && !VALID_FACES.contains(face)) {
            throw new BadRequestException("face must be one of: up, down, north, south, east, west");
        }
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        String player = getOptionalString(json, "player").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        Double yaw = getOptionalDouble(json, "yaw").orElse(null);
        Double pitch = getOptionalDouble(json, "pitch").orElse(null);

        if (target == null && block == null && entityId == null && player == null && yaw == null && pitch == null) {
            throw new BadRequestException("Provide one of: target, block, entity_id, player, yaw, or pitch");
        }

        BridgeState.LookActionRequest req = new BridgeState.LookActionRequest(
                target, block, face, entityId, player, yaw, pitch
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.lookAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionUseItem(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String rawHand = getOptionalString(json, "hand").orElse("main");
        String hand;
        try {
            hand = UseItemTracker.normalizeHand(rawHand);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        int holdTicks = getOptionalInt(json, "hold_ticks").orElse(0);
        try {
            UseItemTracker.validateHoldTicks(holdTicks);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        boolean releaseOnComplete = getOptionalBoolean(json, "release_on_complete").orElse(true);
        BridgeState.Vec3Input lookAt = json.has("look_at") && !json.get("look_at").isJsonNull()
                ? parseVec3Object(json, "look_at")
                : null;
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        String confirmationId = getOptionalString(json, "confirmation_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);

        BridgeState.UseItemActionRequest req = new BridgeState.UseItemActionRequest(
                hand, holdTicks, releaseOnComplete, lookAt, entityId, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startUseItemAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionHotbar(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        int slot = requireInt(json, "slot");
        if (slot < 0 || slot > 8) {
            throw new BadRequestException("slot must be between 0 and 8");
        }
        BridgeState.HotbarActionRequest req = new BridgeState.HotbarActionRequest(slot);
        Map<String, Object> result = executeOnServer(() -> worldOperations.selectHotbarSlot(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionSleep(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        BridgeState.BlockPosInput bed = parseOptionalBlockPos(json, "bed");
        Integer radius = getOptionalInt(json, "radius").orElse(null);
        if (radius != null && (radius < 2 || radius > 64)) {
            throw new BadRequestException("radius must be between 2 and 64");
        }
        boolean wake = getOptionalBoolean(json, "wake").orElse(false);
        boolean waitUntilAwake = getOptionalBoolean(json, "wait_until_awake").orElse(false);
        String confirmationId = getOptionalString(json, "confirmation_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);

        BridgeState.SleepActionRequest req = new BridgeState.SleepActionRequest(
                bed, radius, wake, waitUntilAwake, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startSleepAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionRespawn(HttpExchange exchange) throws IOException {
        readOptionalJsonObject(exchange);
        Map<String, Object> result = executeOnServer(worldOperations::respawnAction);
        sendJson(exchange, 200, result);
    }

    private void handleActionRescue(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String reason = RescuePolicy.normalizeReason(getOptionalString(json, "reason").orElse(""));
        if (!RescuePolicy.VALID_REASONS.contains(reason)) {
            throw new BadRequestException("reason must be one of: stuck, owner_request");
        }
        String mode = RescuePolicy.normalizeMode(getOptionalString(json, "mode").orElse(RescuePolicy.MODE_SPAWN));
        if (!RescuePolicy.VALID_MODES.contains(mode)) {
            throw new BadRequestException("mode must be one of: spawn, unstuck");
        }
        String confirmationId = getOptionalString(json, "confirmation_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String notes = getOptionalString(json, "notes").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);

        BridgeState.RescueActionRequest req = new BridgeState.RescueActionRequest(reason, mode, confirmationId, notes);
        Map<String, Object> result = executeOnServer(() -> worldOperations.rescueAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionInput(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        boolean jump = getOptionalBoolean(json, "jump").orElse(false);
        boolean sneak = getOptionalBoolean(json, "sneak").orElse(false);
        boolean sprint = getOptionalBoolean(json, "sprint").orElse(false);
        double forward = getOptionalDouble(json, "forward").orElse(0.0);
        double strafe = getOptionalDouble(json, "strafe").orElse(0.0);
        Integer durationTicks = getOptionalInt(json, "duration_ticks").orElse(null);
        InputPulseSpec validated;
        try {
            validated = InputPulseSpec.validate(jump, sneak, sprint, forward, strafe, durationTicks);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        BridgeState.InputPulseActionRequest req = new BridgeState.InputPulseActionRequest(
                validated.jump(),
                validated.sneak(),
                validated.sprint(),
                validated.forward(),
                validated.strafe(),
                validated.durationTicks()
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startInputPulseAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionCastSpell(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String mode = getOptionalString(json, "mode")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("cast");
        if (!VALID_SPELL_MODES.contains(mode)) {
            throw new BadRequestException("mode must be one of: cast, list");
        }
        String spellId = getOptionalString(json, "spell_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        if ("cast".equals(mode) && spellId == null) {
            throw new BadRequestException("spell_id must be provided when mode=cast");
        }
        Integer targetEntityId = getOptionalInt(json, "target_entity_id").orElse(null);
        String provider = getOptionalString(json, "provider")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);

        BridgeState.CastSpellRequest req = new BridgeState.CastSpellRequest(mode, spellId, targetEntityId, provider);
        Map<String, Object> result = executeOnServer(() -> worldOperations.castSpell(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionCraft(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String station = getOptionalString(json, "station")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("crafting");
        if (!VALID_CRAFT_STATIONS.contains(station)) {
            throw new BadRequestException("station must be one of: crafting, smelting, enchanting, anvil");
        }
        String mode = getOptionalString(json, "mode")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String recipeId = getOptionalString(json, "recipe_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String itemId = getOptionalString(json, "item_id")
                .or(() -> getOptionalString(json, "input_item"))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String fuelItem = getOptionalString(json, "fuel_item")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        int count = getOptionalInt(json, "count").orElse(1);
        if (count < 1 || count > 64) {
            throw new BadRequestException("count must be between 1 and 64");
        }
        boolean collect = getOptionalBoolean(json, "collect").orElse(false);
        BridgeState.BlockPosInput stationPos = null;
        if (json.has("station_pos") && !json.get("station_pos").isJsonNull()) {
            if (!json.get("station_pos").isJsonObject()) {
                throw new BadRequestException("station_pos must be a JSON object with x, y, z");
            }
            stationPos = parseBlockPos(json.getAsJsonObject("station_pos"));
        }
        Integer inventorySlot = getOptionalInt(json, "inventory_slot").orElse(null);
        Integer optionIndex = getOptionalInt(json, "option_index").orElse(null);
        if (optionIndex != null && (optionIndex < 0 || optionIndex > 2)) {
            throw new BadRequestException("option_index must be between 0 and 2");
        }
        Integer leftSlot = getOptionalInt(json, "left_slot").orElse(null);
        Integer rightSlot = getOptionalInt(json, "right_slot").orElse(null);
        if (leftSlot != null && (leftSlot < 0 || leftSlot > 35)) {
            throw new BadRequestException("left_slot must be between 0 and 35");
        }
        if (rightSlot != null && (rightSlot < 0 || rightSlot > 35)) {
            throw new BadRequestException("right_slot must be between 0 and 35");
        }
        String renameText = getOptionalString(json, "rename_text").orElse(null);
        if (renameText != null && renameText.length() > 50) {
            throw new BadRequestException("rename_text must be at most 50 characters");
        }
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);
        boolean pullFromStorage = getOptionalBoolean(json, "pull_from_storage").orElse(false);

        if ("crafting".equals(station) && recipeId == null && itemId == null) {
            throw new BadRequestException("Either recipe_id or item_id is required for station=crafting");
        }
        if ("enchanting".equals(station) && inventorySlot == null && itemId == null) {
            throw new BadRequestException("Either inventory_slot or item_id is required for station=enchanting");
        }
        if ("anvil".equals(station) && leftSlot == null && itemId == null) {
            throw new BadRequestException("Either left_slot or item_id is required for station=anvil");
        }

        BridgeState.CraftActionRequest req = new BridgeState.CraftActionRequest(
                station, mode, recipeId, itemId, fuelItem, count, collect, stationPos,
                inventorySlot, optionIndex, leftSlot, rightSlot, renameText, confirmationId, pullFromStorage
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startCraftAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionTrade(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String mode = getOptionalString(json, "mode")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("list");
        if (!VALID_TRADE_MODES.contains(mode)) {
            throw new BadRequestException("mode must be one of: list, buy");
        }
        Integer entityId = getOptionalInt(json, "entity_id").orElse(null);
        String profession = getOptionalString(json, "profession")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        String itemId = getOptionalString(json, "item_id")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse(null);
        double radius = getOptionalDouble(json, "radius").orElse(16.0);
        if (radius < 1.0 || radius > 48.0) {
            throw new BadRequestException("radius must be between 1.0 and 48.0");
        }
        Integer offerIndex = getOptionalInt(json, "offer_index").orElse(null);
        if ("buy".equals(mode) && (offerIndex == null || offerIndex < 0)) {
            throw new BadRequestException("offer_index >= 0 is required when mode=buy");
        }
        int count = getOptionalInt(json, "count").orElse(1);
        if (count < 1 || count > 64) {
            throw new BadRequestException("count must be between 1 and 64");
        }
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.TradeActionRequest req = new BridgeState.TradeActionRequest(
                mode, entityId, profession, itemId, radius, offerIndex, count, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.startTradeAction(req));
        sendJson(exchange, 200, result);
    }

    private void handleActionStop(HttpExchange exchange) throws IOException {
        Map<String, Object> result = executeOnServer(worldOperations::stopAction);
        sendJson(exchange, 200, result);
    }

    private void handleMemoryWorldGet(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String section = Optional.ofNullable(query.get("section"))
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty())
                .orElse("all");
        if (!VALID_MEMORY_SECTIONS.contains(section)) {
            throw new BadRequestException("section must be one of: all, base_center, waypoints, chests, death_history, notes");
        }
        String dimension = Optional.ofNullable(query.get("dimension"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        Map<String, Object> result = executeOnServer(() -> worldOperations.readWorldMemory(section, dimension));
        sendJson(exchange, 200, result);
    }

    private void handleMemoryWorldPost(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String section = getOptionalString(json, "section")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse(null);
        String action = getOptionalString(json, "action")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("");

        if ("skill_state".equals(section) && action.isEmpty()) {
            String op = getOptionalString(json, "op")
                    .map(s -> s.trim().toLowerCase(Locale.ROOT))
                    .orElse("");
            action = switch (op) {
                case "set" -> "set_skill_state";
                case "delete" -> "delete_skill_state";
                case "clear" -> "clear_skill_state";
                default -> throw new BadRequestException("For section=skill_state, op must be one of: set, delete, clear");
            };
        }

        if (!VALID_MEMORY_ACTIONS.contains(action)) {
            throw new BadRequestException(
                    "action must be one of: set_base_center, clear_base_center, upsert_waypoint, delete_waypoint, upsert_note, delete_note, prune_chests, delete_chest, reload, set_skill_state, delete_skill_state, clear_skill_state (or section=skill_state with op=set|delete|clear)"
            );
        }
        String dimension = getOptionalString(json, "dimension").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        Double x = getOptionalDouble(json, "x").orElse(null);
        Double y = getOptionalDouble(json, "y").orElse(null);
        Double z = getOptionalDouble(json, "z").orElse(null);
        String name = getOptionalString(json, "name").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String category = getOptionalString(json, "category").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String note = getOptionalString(json, "note").orElse(null);
        String key = getOptionalString(json, "key").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String skillId = getOptionalString(json, "skill_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        JsonElement jsonValue = json.has("value") ? json.get("value") : null;
        String value = ("set_skill_state".equals(action) || "delete_skill_state".equals(action) || "clear_skill_state".equals(action))
                ? null
                : getOptionalString(json, "value").orElse(null);

        switch (action) {
            case "set_base_center", "delete_chest" -> {
                if (x == null || y == null || z == null) {
                    throw new BadRequestException("x, y, and z are required for action=" + action);
                }
            }
            case "upsert_waypoint" -> {
                if (name == null) {
                    throw new BadRequestException("name is required for action=upsert_waypoint");
                }
                if (x == null || y == null || z == null) {
                    throw new BadRequestException("x, y, and z are required for action=upsert_waypoint");
                }
            }
            case "delete_waypoint" -> {
                if (name == null) {
                    throw new BadRequestException("name is required for action=delete_waypoint");
                }
            }
            case "upsert_note" -> {
                if (key == null || value == null) {
                    throw new BadRequestException("key and value are required for action=upsert_note");
                }
            }
            case "delete_note" -> {
                if (key == null) {
                    throw new BadRequestException("key is required for action=delete_note");
                }
            }
            case "set_skill_state" -> {
                if (skillId == null || key == null) {
                    throw new BadRequestException("skill_id and key are required for skill_state set");
                }
            }
            case "delete_skill_state" -> {
                if (skillId == null || key == null) {
                    throw new BadRequestException("skill_id and key are required for skill_state delete");
                }
            }
            default -> {
            }
        }

        BridgeState.WorldMemoryMutationRequest req = new BridgeState.WorldMemoryMutationRequest(
                action, dimension, x, y, z, name, category, note, key, value, skillId, jsonValue
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.mutateWorldMemory(req));
        sendJson(exchange, 200, result);
    }

    private void handleSkillsSave(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String skillId = getOptionalString(json, "skill_id").map(String::trim).orElse("");
        if (skillId.isEmpty()) {
            throw new BadRequestException("skill_id must be a non-empty string");
        }
        String source = getOptionalString(json, "source").orElse("");
        if (source.isBlank()) {
            throw new BadRequestException("source must be a non-empty Lua string");
        }
        String modId = getOptionalString(json, "mod_id").map(String::trim).filter(s -> !s.isEmpty()).orElse("vanilla");
        String modVersion = getOptionalString(json, "mod_version").map(String::trim).filter(s -> !s.isEmpty()).orElse("*");
        String title = getOptionalString(json, "title").orElse(null);
        String description = getOptionalString(json, "description").orElse(null);
        List<String> tags = getOptionalStringList(json, "tags");
        JsonObject paramsSchema = null;
        if (json.has("params_schema") && !json.get("params_schema").isJsonNull()) {
            if (!json.get("params_schema").isJsonObject()) {
                throw new BadRequestException("params_schema must be a JSON object");
            }
            paramsSchema = json.getAsJsonObject("params_schema");
        }

        BridgeState.SkillSaveRequest req = new BridgeState.SkillSaveRequest(
                skillId, modId, modVersion, title, description, source, tags, paramsSchema
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.saveSkill(req));
        int status = Boolean.FALSE.equals(result.get("ok")) && "validation_failed".equals(result.get("code"))
                ? 400
                : 200;
        sendJson(exchange, status, result);
    }

    private void handleSkillsList(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String modId = trimToNull(query.get("mod_id"));
        String modVersion = trimToNull(query.get("mod_version"));
        String tag = trimToNull(query.get("tag"));
        String skillId = trimToNull(query.get("skill_id"));
        boolean compatibleOnly = Boolean.TRUE.equals(parseOptionalBoolParam(query.get("compatible_only"), "compatible_only"));
        boolean includeSource = Boolean.TRUE.equals(parseOptionalBoolParam(query.get("include_source"), "include_source"));

        BridgeState.SkillListRequest req = new BridgeState.SkillListRequest(
                modId, modVersion, tag, compatibleOnly, includeSource, skillId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.listSkills(req));
        sendJson(exchange, 200, result);
    }

    private void handleSkillsRun(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String skillId = getOptionalString(json, "skill_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String source = getOptionalString(json, "source").filter(s -> !s.isBlank()).orElse(null);
        if (skillId == null && source == null) {
            throw new BadRequestException("Either skill_id or source is required");
        }
        JsonObject params = new JsonObject();
        if (json.has("params") && !json.get("params").isJsonNull()) {
            if (!json.get("params").isJsonObject()) {
                throw new BadRequestException("params must be a JSON object");
            }
            params = json.getAsJsonObject("params");
        }
        Integer maxTicks = getOptionalInt(json, "max_ticks").orElse(null);
        if (maxTicks != null && (maxTicks < 20 || maxTicks > 72000)) {
            throw new BadRequestException("max_ticks must be between 20 and 72000");
        }
        boolean dryValidateOnly = getOptionalBoolean(json, "dry_validate_only").orElse(false);

        BridgeState.SkillRunRequest req = new BridgeState.SkillRunRequest(
                skillId, source, params, maxTicks, dryValidateOnly
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.runSkill(req));
        int status = !dryValidateOnly && Boolean.FALSE.equals(result.get("ok")) && "validation_failed".equals(result.get("code"))
                ? 400
                : 200;
        sendJson(exchange, status, result);
    }

    private void handleSkillsHostApi(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String category = trimToNull(query.get("category"));
        if (category != null && !SkillHostApiCatalog.isValidCategory(category)) {
            throw new BadRequestException("category must be one of: " + String.join(", ", SkillHostApiCatalog.CATEGORIES));
        }
        String method = trimToNull(query.get("method"));
        sendJson(exchange, 200, SkillHostApiCatalog.response(category, method));
    }

    private void handleBuildBlueprintCreate(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        boolean overwrite = getOptionalBoolean(json, "overwrite").orElse(true);
        BridgeState.BuildBlueprintCreateRequest req = new BridgeState.BuildBlueprintCreateRequest(json, overwrite);
        Map<String, Object> result = executeOnServer(() -> worldOperations.createBlueprint(req));
        int status = Boolean.FALSE.equals(result.get("ok")) && "invalid_blueprint".equals(result.get("code")) ? 400 : 200;
        sendJson(exchange, status, result);
    }

    private void handleBuildSchematicUpload(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange, MAX_SCHEMATIC_UPLOAD_BODY_BYTES);
        String filename = getOptionalString(json, "filename")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElseThrow(() -> new BadRequestException("filename must be a non-empty string"));
        String format = getOptionalString(json, "format").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String contentBase64 = getOptionalString(json, "content_base64")
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> new BadRequestException("content_base64 must be a non-empty base64 string"));
        boolean overwrite = getOptionalBoolean(json, "overwrite").orElse(false);

        BridgeState.BuildSchematicUploadRequest req = new BridgeState.BuildSchematicUploadRequest(
                filename, format, contentBase64, overwrite
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.uploadSchematic(req));
        int status = Boolean.FALSE.equals(result.get("ok"))
                && ("invalid_base64".equals(result.get("code")) || "invalid_schematic".equals(result.get("code")) || "parse_error".equals(result.get("code")))
                ? 400
                : 200;
        sendJson(exchange, status, result);
    }

    private void handleBuildSchematicList(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String format = trimToNull(query.get("format"));
        String q = trimToNull(query.get("query"));
        if (q == null) {
            q = trimToNull(query.get("q"));
        }
        String finalQuery = q;
        boolean includePalette = Optional.ofNullable(parseOptionalBoolParam(query.get("include_palette"), "include_palette")).orElse(false);
        Map<String, Object> result = executeOnServer(() -> worldOperations.listSchematics(format, finalQuery, includePalette));
        int status = Boolean.FALSE.equals(result.get("ok")) && "invalid_filter".equals(result.get("code")) ? 400 : 200;
        sendJson(exchange, status, result);
    }

    private void handleBuildBom(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String blueprintId = getOptionalString(json, "blueprint_id")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElseThrow(() -> new BadRequestException("blueprint_id must be a non-empty string"));
        BridgeState.BlockPosInput origin = parseOptionalBlockPos(json, "origin");
        String dimension = getOptionalString(json, "dimension").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        int rotation = getOptionalInt(json, "rotation").orElse(0);
        String mirror = getOptionalString(json, "mirror").map(String::trim).filter(s -> !s.isEmpty()).orElse("none");
        Map<String, String> remap = getOptionalStringMap(json, "palette_remap");
        boolean suggestRemaps = getOptionalBoolean(json, "suggest_remaps").orElse(true);

        BridgeState.BuildBomRequest req = new BridgeState.BuildBomRequest(
                blueprintId, origin, dimension, rotation, mirror, remap, suggestRemaps
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.calculateBom(req));
        int status = Boolean.FALSE.equals(result.get("ok")) && "blueprint_not_found".equals(result.get("code")) ? 404 : 200;
        sendJson(exchange, status, result);
    }

    private void handleBuildPreview(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String action = getOptionalString(json, "action").map(s -> s.trim().toLowerCase(Locale.ROOT)).orElse("show");
        if (!"show".equals(action) && !"clear".equals(action)) {
            throw new BadRequestException("action must be 'show' or 'clear'");
        }
        String blueprintId = getOptionalString(json, "blueprint_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        BridgeState.BlockPosInput origin = parseOptionalBlockPos(json, "origin");
        String dimension = getOptionalString(json, "dimension").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        int rotation = getOptionalInt(json, "rotation").orElse(0);
        String mirror = getOptionalString(json, "mirror").map(String::trim).filter(s -> !s.isEmpty()).orElse("none");
        Map<String, String> remap = getOptionalStringMap(json, "palette_remap");

        if ("show".equals(action)) {
            if (blueprintId == null) {
                throw new BadRequestException("blueprint_id is required when action is 'show'");
            }
            if (origin == null) {
                throw new BadRequestException("origin {x, y, z} is required when action is 'show'");
            }
        }

        BridgeState.BuildPreviewRequest req = new BridgeState.BuildPreviewRequest(
                action, blueprintId, origin, dimension, rotation, mirror, remap
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.previewBuild(req));
        int status = 200;
        if (Boolean.FALSE.equals(result.get("ok"))) {
            String code = String.valueOf(result.get("code"));
            if ("foreign_claim".equals(code)) status = 403;
            else if ("blueprint_not_found".equals(code)) status = 404;
            else if ("invalid_request".equals(code)) status = 400;
        }
        sendJson(exchange, status, result);
    }

    private void handleBuildExecute(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String blueprintId = getOptionalString(json, "blueprint_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String resumeBuildId = getOptionalString(json, "resume_build_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        if (blueprintId == null && resumeBuildId == null) {
            throw new BadRequestException("Either blueprint_id or resume_build_id is required");
        }
        BridgeState.BlockPosInput origin = parseOptionalBlockPos(json, "origin");
        if (resumeBuildId == null && origin == null) {
            throw new BadRequestException("origin {x, y, z} is required when starting a new build");
        }
        String dimension = getOptionalString(json, "dimension").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        int rotation = getOptionalInt(json, "rotation").orElse(0);
        String mirror = getOptionalString(json, "mirror").map(String::trim).filter(s -> !s.isEmpty()).orElse("none");
        Map<String, String> remap = getOptionalStringMap(json, "palette_remap");
        boolean clearObstructions = getOptionalBoolean(json, "clear_obstructions").orElse(false);
        String confirmationId = getOptionalString(json, "confirmation_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);

        BridgeState.BuildExecuteRequest req = new BridgeState.BuildExecuteRequest(
                blueprintId, resumeBuildId, origin, dimension, rotation, mirror, remap, clearObstructions, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.executeBuild(req));
        int status = 200;
        if (Boolean.FALSE.equals(result.get("ok"))) {
            String code = String.valueOf(result.get("code"));
            if ("foreign_claim".equals(code)) status = 403;
            else if ("confirmation_required".equals(code)) status = 409;
            else if ("blueprint_not_found".equals(code) || "checkpoint_not_found".equals(code)) status = 404;
            else if ("unloaded_blocks".equals(code) || "invalid_request".equals(code)) status = 400;
        }
        sendJson(exchange, status, result);
    }

    private void handleBuildCheckpoint(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String buildId = trimToNull(query.get("build_id"));
        Map<String, Object> result = executeOnServer(() -> worldOperations.getBuildCheckpoint(buildId));
        int status = Boolean.FALSE.equals(result.get("ok")) && "checkpoint_not_found".equals(result.get("code")) ? 404 : 200;
        sendJson(exchange, status, result);
    }

    private static BridgeState.BlockPosInput parseOptionalBlockPos(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return null;
        }
        if (!json.get(key).isJsonObject()) {
            throw new BadRequestException(key + " must be a JSON object with x, y, z");
        }
        return parseBlockPos(json.getAsJsonObject(key));
    }

    private static Map<String, String> getOptionalStringMap(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return Map.of();
        }
        if (!json.get(key).isJsonObject()) {
            throw new BadRequestException(key + " must be a JSON object mapping strings to strings");
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : json.getAsJsonObject(key).entrySet()) {
            if (!e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isString()) {
                throw new BadRequestException(key + "." + e.getKey() + " must be a string");
            }
            map.put(e.getKey(), e.getValue().getAsString());
        }
        return map;
    }

    private void handleStorageSearch(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String q = Optional.ofNullable(query.get("query")).orElse("");
        String dimension = Optional.ofNullable(query.get("dimension"))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        Double maxDistance = null;
        String rawMaxDist = query.get("max_distance");
        if (rawMaxDist != null && !rawMaxDist.isBlank()) {
            try {
                maxDistance = Double.parseDouble(rawMaxDist.trim());
            } catch (NumberFormatException e) {
                throw new BadRequestException("max_distance must be a finite positive number");
            }
            if (!Double.isFinite(maxDistance) || maxDistance <= 0.0) {
                throw new BadRequestException("max_distance must be a finite positive number");
            }
        }
        List<String> tiers = new ArrayList<>();
        String rawTiers = query.get("tiers");
        if (rawTiers != null && !rawTiers.isBlank()) {
            for (String part : rawTiers.split(",")) {
                String t = part.trim().toLowerCase(Locale.ROOT);
                if (t.isEmpty()) {
                    continue;
                }
                if (!VALID_STORAGE_TIERS.contains(t)) {
                    throw new BadRequestException("tiers entries must be in: inventory, backpack, network, base_chest_map");
                }
                if (!tiers.contains(t)) {
                    tiers.add(t);
                }
            }
        }
        int limit = parseIntParam(query.get("limit"), 50, "limit");
        if (limit < 1 || limit > 200) {
            throw new BadRequestException("limit must be between 1 and 200");
        }

        BridgeState.StorageSearchRequest req = new BridgeState.StorageSearchRequest(
                q, dimension, maxDistance, tiers.isEmpty() ? List.of() : List.copyOf(tiers), limit
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.searchStorage(req));
        sendJson(exchange, 200, result);
    }

    private void handleContainerInspect(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.BlockPosInput pos = parseBlockPosFlexible(json);
        String dimension = getOptionalString(json, "dimension").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String probeItem = getOptionalString(json, "probe_item").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        Integer probeSlot = getOptionalInt(json, "probe_inventory_slot").orElse(null);
        if (probeSlot != null && (probeSlot < 0 || probeSlot > 35)) {
            throw new BadRequestException("probe_inventory_slot must be between 0 and 35");
        }
        boolean moveIfNeeded = getOptionalBoolean(json, "move_if_needed").orElse(true);
        boolean readOnly = getOptionalBoolean(json, "read_only").orElse(false);
        String side = getOptionalString(json, "side").map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).orElse(null);
        if (side != null && !VALID_FACES.contains(side)) {
            throw new BadRequestException("side must be one of: up, down, north, south, east, west");
        }
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.ContainerInspectRequest req = new BridgeState.ContainerInspectRequest(
                pos, dimension, probeItem, probeSlot, moveIfNeeded, readOnly, side, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.inspectContainer(req));
        sendJson(exchange, 200, result);
    }

    private void handleContainerClickButton(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.BlockPosInput pos = parseBlockPosFlexible(json);
        String dimension = getOptionalString(json, "dimension")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElse(null);
        int buttonId = requireInt(json, "button_id");
        try {
            BlockInspectionSupport.validateButtonId(buttonId);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException(e.getMessage());
        }
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.ContainerClickButtonRequest req = new BridgeState.ContainerClickButtonRequest(
                pos, dimension, buttonId, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.clickContainerButton(req));
        sendJson(exchange, 200, result);
    }

    private void handleContainerTransfer(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        BridgeState.BlockPosInput pos = parseBlockPosFlexible(json);
        String dimension = getOptionalString(json, "dimension").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        String direction = getOptionalString(json, "direction")
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .orElse("");
        if (!VALID_TRANSFER_DIRECTIONS.contains(direction)) {
            throw new BadRequestException("direction must be one of: deposit, withdraw, install_upgrade");
        }
        String itemId = getOptionalString(json, "item_id").map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        Integer sourceSlot = getOptionalInt(json, "source_slot").orElse(null);
        Integer targetSlot = getOptionalInt(json, "target_slot").orElse(null);
        if (itemId == null && sourceSlot == null) {
            throw new BadRequestException("Either item_id or source_slot is required");
        }
        if (sourceSlot != null && sourceSlot < 0) {
            throw new BadRequestException("source_slot must be >= 0");
        }
        if (("deposit".equals(direction) || "install_upgrade".equals(direction)) && sourceSlot != null && sourceSlot > 35) {
            throw new BadRequestException("source_slot must be between 0 and 35 for deposit/install_upgrade");
        }
        if (targetSlot != null && targetSlot < 0) {
            throw new BadRequestException("target_slot must be >= 0");
        }
        if ("withdraw".equals(direction) && targetSlot != null && targetSlot > 35) {
            throw new BadRequestException("target_slot must be between 0 and 35 for withdraw");
        }
        Integer count = getOptionalInt(json, "count").orElse(null);
        if (count != null && (count < 1 || count > 2304)) {
            throw new BadRequestException("count must be between 1 and 2304");
        }
        String side = getOptionalString(json, "side").map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).orElse(null);
        if (side != null && !VALID_FACES.contains(side)) {
            throw new BadRequestException("side must be one of: up, down, north, south, east, west");
        }
        String confirmationId = getOptionalString(json, "confirmation_id").orElse(null);

        BridgeState.ContainerTransferRequest req = new BridgeState.ContainerTransferRequest(
                pos, dimension, direction, itemId, sourceSlot, targetSlot, count, side, confirmationId
        );
        Map<String, Object> result = executeOnServer(() -> worldOperations.transferContainer(req));
        sendJson(exchange, 200, result);
    }

    private void handleKnowledgeRecipesSearch(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String q = trimToNull(query.get("q"));
        String output = trimToNull(query.get("output"));
        String input = trimToNull(query.get("input"));
        String type = trimToNull(query.get("type"));
        String mod = trimToNull(query.get("mod"));
        int limit = parseIntParam(query.get("limit"), RecipeIndex.DEFAULT_LIMIT, "limit");
        if (limit < 1 || limit > RecipeIndex.MAX_LIMIT) {
            throw new BadRequestException("limit must be between 1 and " + RecipeIndex.MAX_LIMIT);
        }

        requireServerRunning();
        BridgeState.RecipeSearchRequest req = new BridgeState.RecipeSearchRequest(q, output, input, type, mod, limit);
        sendJson(exchange, 200, worldOperations.searchKnowledgeRecipes(req));
    }

    private void handleKnowledgeRecipesTree(HttpExchange exchange) throws IOException {
        JsonObject json = readJsonObject(exchange);
        String item = getOptionalString(json, "item")
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .orElseThrow(() -> new BadRequestException("item must be a non-empty string"));
        int count = getOptionalInt(json, "count").orElse(1);
        if (count < 1 || count > RecipeTreeResolver.MAX_COUNT) {
            throw new BadRequestException("count must be between 1 and " + RecipeTreeResolver.MAX_COUNT);
        }
        int maxDepth = getOptionalInt(json, "max_depth").orElse(RecipeTreeResolver.DEFAULT_DEPTH);
        if (maxDepth < 1 || maxDepth > RecipeTreeResolver.MAX_ABSOLUTE_DEPTH) {
            throw new BadRequestException("max_depth must be between 1 and " + RecipeTreeResolver.MAX_ABSOLUTE_DEPTH);
        }
        boolean includeStorage = getOptionalBoolean(json, "include_storage").orElse(true);
        List<String> preferredTypes = getOptionalStringList(json, "preferred_types");

        BridgeState.RecipeTreeRequest req = new BridgeState.RecipeTreeRequest(
                item, count, maxDepth, includeStorage, preferredTypes
        );
        Map<String, Object> result = includeStorage
                ? executeOnServer(() -> worldOperations.buildKnowledgeRecipeTree(req))
                : invokeLockFree(() -> worldOperations.buildKnowledgeRecipeTree(req));
        sendJson(exchange, 200, result);
    }

    private void handleKnowledgeBooksSearch(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String q = trimToNull(query.get("q"));
        String mod = trimToNull(query.get("mod"));
        String book = trimToNull(query.get("book"));
        String source = trimToNull(query.get("source"));
        if (source != null) {
            source = source.toLowerCase(Locale.ROOT);
            if (!BookIndex.VALID_SOURCES.contains(source)) {
                throw new BadRequestException("source must be one of: patchouli, guideme, modonomicon");
            }
        }
        int limit = parseIntParam(query.get("limit"), BookIndex.DEFAULT_LIMIT, "limit");
        if (limit < 1 || limit > BookIndex.MAX_LIMIT) {
            throw new BadRequestException("limit must be between 1 and " + BookIndex.MAX_LIMIT);
        }

        requireServerRunning();
        BridgeState.BookSearchRequest req = new BridgeState.BookSearchRequest(q, mod, book, source, limit);
        sendJson(exchange, 200, worldOperations.searchKnowledgeBooks(req));
    }

    private void handleKnowledgeBlocksPalette(HttpExchange exchange) throws IOException {
        Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
        String color = trimToNull(query.get("color"));
        if (color != null) {
            try {
                TextureColorExtractor.parseHex(color);
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(e.getMessage());
            }
        }
        Double maxDistance = parseOptionalDoubleParam(query.get("max_distance"), "max_distance", 0.0, 100.0);
        Double hueMin = parseOptionalDoubleParam(query.get("hue_min"), "hue_min", 0.0, 360.0);
        Double hueMax = parseOptionalDoubleParam(query.get("hue_max"), "hue_max", 0.0, 360.0);
        Double satMin = parseOptionalDoubleParam(query.get("sat_min"), "sat_min", 0.0, 100.0);
        Double satMax = parseOptionalDoubleParam(query.get("sat_max"), "sat_max", 0.0, 100.0);
        Double lightMin = parseOptionalDoubleParam(query.get("light_min"), "light_min", 0.0, 100.0);
        Double lightMax = parseOptionalDoubleParam(query.get("light_max"), "light_max", 0.0, 100.0);
        if (satMin != null && satMax != null && satMin > satMax) {
            throw new BadRequestException("sat_min must be <= sat_max");
        }
        if (lightMin != null && lightMax != null && lightMin > lightMax) {
            throw new BadRequestException("light_min must be <= light_max");
        }
        String shape = trimToNull(query.get("shape"));
        if (shape != null) {
            shape = shape.toLowerCase(Locale.ROOT);
            if (!BlockPaletteIndex.VALID_SHAPES.contains(shape)) {
                throw new BadRequestException("shape must be one of: " + String.join(", ", BlockPaletteIndex.VALID_SHAPES));
            }
        }
        String tag = trimToNull(query.get("tag"));
        String mod = trimToNull(query.get("mod"));
        Boolean solid = parseOptionalBoolParam(query.get("solid"), "solid");
        String q = trimToNull(query.get("q"));
        int limit = parseIntParam(query.get("limit"), BlockPaletteIndex.DEFAULT_LIMIT, "limit");
        if (limit < 1 || limit > BlockPaletteIndex.MAX_LIMIT) {
            throw new BadRequestException("limit must be between 1 and " + BlockPaletteIndex.MAX_LIMIT);
        }

        requireServerRunning();
        BridgeState.BlockPaletteRequest req = new BridgeState.BlockPaletteRequest(
                color, maxDistance, hueMin, hueMax, satMin, satMax, lightMin, lightMax,
                shape, tag, mod, solid, q, limit
        );
        sendJson(exchange, 200, worldOperations.queryKnowledgeBlockPalette(req));
    }

    private void requireServerRunning() {
        if (!state.isServerRunning() || worldOperations == null) {
            throw new ServiceUnavailableException("Minecraft server is not running");
        }
    }

    private <T> T invokeLockFree(Supplier<T> task) {
        requireServerRunning();
        return task.get();
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.trim();
        return t.isEmpty() ? null : t;
    }

    private static Double parseOptionalDoubleParam(String raw, String name, double min, double max) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        double val;
        try {
            val = Double.parseDouble(raw.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException(name + " must be a finite number");
        }
        if (!Double.isFinite(val) || val < min || val > max) {
            throw new BadRequestException(name + " must be between " + min + " and " + max);
        }
        return val;
    }

    private static Boolean parseOptionalBoolParam(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT);
        if ("true".equals(norm)) {
            return Boolean.TRUE;
        }
        if ("false".equals(norm)) {
            return Boolean.FALSE;
        }
        throw new BadRequestException(name + " must be true or false");
    }

    private static BridgeState.BlockPosInput parseBlockPosFlexible(JsonObject json) {
        if (json.has("pos") && !json.get("pos").isJsonNull()) {
            if (!json.get("pos").isJsonObject()) {
                throw new BadRequestException("pos must be a JSON object with x, y, z");
            }
            return parseBlockPos(json.getAsJsonObject("pos"));
        }
        if (json.has("target") && !json.get("target").isJsonNull()) {
            if (!json.get("target").isJsonObject()) {
                throw new BadRequestException("target must be a JSON object with x, y, z");
            }
            return parseBlockPos(json.getAsJsonObject("target"));
        }
        return parseBlockPos(json);
    }

    private void handleVisionCapturePlayerView(HttpExchange exchange) throws IOException {
        JsonObject json = readOptionalJsonObject(exchange);
        String player = getOptionalString(json, "player").orElse(null);
        Integer maxWidth = getOptionalInt(json, "max_width").orElse(null);
        Integer maxHeight = getOptionalInt(json, "max_height").orElse(null);
        String rawFormat = getOptionalString(json, "format").orElse(null);
        String normalizedFormat = null;
        if (rawFormat != null && !rawFormat.isBlank()) {
            try {
                normalizedFormat = VisionCaptureSpec.normalizeFormat(rawFormat);
            } catch (IllegalArgumentException e) {
                throw new BadRequestException(e.getMessage());
            }
        }
        Float quality = null;
        if (json.has("quality") && !json.get("quality").isJsonNull()) {
            if (!json.get("quality").isJsonPrimitive() || !json.get("quality").getAsJsonPrimitive().isNumber()) {
                throw new BadRequestException("quality must be a number");
            }
            quality = (float) json.get("quality").getAsDouble();
            if (!Float.isFinite(quality)) {
                throw new BadRequestException("quality must be a finite number");
            }
        }
        Integer timeoutMs = getOptionalInt(json, "timeout_ms").orElse(null);
        String reason = getOptionalString(json, "reason").orElse(null);
        String captureId = getOptionalString(json, "capture_id").orElse(null);
        boolean useLatestShared = getOptionalBoolean(json, "use_latest_shared").orElse(false);

        BridgeState.VisionCaptureRequest request = new BridgeState.VisionCaptureRequest(
                player,
                maxWidth,
                maxHeight,
                normalizedFormat,
                quality,
                timeoutMs,
                reason,
                captureId,
                useLatestShared
        );

        int waitTimeoutMs = timeoutMs != null
                ? Math.clamp(timeoutMs, VisionCaptureSpec.MIN_TIMEOUT_MS, VisionCaptureSpec.MAX_TIMEOUT_MS)
                : VisionCaptureSpec.DEFAULT_TIMEOUT_MS;

        // Dispatch non-blockingly on server thread, then await the future on this HTTP virtual thread.
        CompletableFuture<Map<String, Object>> future = executeOnServer(
                () -> worldOperations.requestPlayerViewCapture(request)
        );
        if (future == null) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("ok", false);
            error.put("available", false);
            error.put("captured", false);
            error.put("code", "vision_unavailable");
            error.put("message", "Vision capture handler returned no future");
            sendJson(exchange, 200, error);
            return;
        }

        try {
            Map<String, Object> result = future.get(waitTimeoutMs + 500L, TimeUnit.MILLISECONDS);
            sendJson(exchange, 200, result);
        } catch (TimeoutException e) {
            Map<String, Object> timeoutBody = new LinkedHashMap<>();
            timeoutBody.put("ok", false);
            timeoutBody.put("available", true);
            timeoutBody.put("captured", false);
            timeoutBody.put("code", "capture_timeout");
            timeoutBody.put("message", "Timed out waiting for client vision capture response");
            sendJson(exchange, 200, timeoutBody);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Map<String, Object> interruptedBody = new LinkedHashMap<>();
            interruptedBody.put("ok", false);
            interruptedBody.put("available", true);
            interruptedBody.put("captured", false);
            interruptedBody.put("code", "capture_timeout");
            interruptedBody.put("message", "Interrupted while waiting for vision capture");
            sendJson(exchange, 200, interruptedBody);
        } catch (ExecutionException e) {
            Map<String, Object> errBody = new LinkedHashMap<>();
            errBody.put("ok", false);
            errBody.put("available", false);
            errBody.put("captured", false);
            errBody.put("code", "capture_failed");
            errBody.put("message", "Vision capture failed: " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage()));
            sendJson(exchange, 200, errBody);
        }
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
            if (cause instanceof IllegalStateException ise && ise.getMessage() != null) {
                if (ise.getMessage().startsWith("companion_offline:")) {
                    throw new ConflictException(
                            "companion_offline",
                            ise.getMessage().substring("companion_offline:".length()).trim()
                    );
                }
                if (ise.getMessage().startsWith("companion_dead:")) {
                    throw new ConflictException(
                            "companion_dead",
                            ise.getMessage().substring("companion_dead:".length()).trim()
                    );
                }
            }
            if (cause instanceof IllegalArgumentException iae) {
                throw new BadRequestException(iae.getMessage());
            }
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
        return readJsonObject(exchange, MAX_BODY_BYTES);
    }

    private static JsonObject readJsonObject(HttpExchange exchange, int maxBytes) throws IOException {
        byte[] raw = readBodyBounded(exchange.getRequestBody(), maxBytes);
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
        return readBodyBounded(input, MAX_BODY_BYTES);
    }

    private static byte[] readBodyBounded(InputStream input, int maxBytes) throws IOException {
        byte[] bytes = input.readNBytes(maxBytes + 1);
        if (bytes.length > maxBytes) {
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

    private static JsonObject readOptionalJsonObject(HttpExchange exchange) throws IOException {
        byte[] raw = readBodyBounded(exchange.getRequestBody());
        if (raw.length == 0) {
            return new JsonObject();
        }
        String text = new String(raw, StandardCharsets.UTF_8).trim();
        if (text.isEmpty()) {
            return new JsonObject();
        }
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

    private static BridgeState.Vec3Input parseVec3Object(JsonObject parent, String key) {
        if (!parent.get(key).isJsonObject()) {
            throw new BadRequestException(key + " must be a JSON object with x, y, z");
        }
        return parseInlineVec3(parent.getAsJsonObject(key));
    }

    private static BridgeState.Vec3Input parseInlineVec3(JsonObject obj) {
        double x = requireDouble(obj, "x");
        double y = requireDouble(obj, "y");
        double z = requireDouble(obj, "z");
        return new BridgeState.Vec3Input(x, y, z);
    }

    private static BridgeState.BlockPosInput parseBlockPos(JsonObject obj) {
        int x = requireInt(obj, "x");
        int y = requireInt(obj, "y");
        int z = requireInt(obj, "z");
        return new BridgeState.BlockPosInput(x, y, z);
    }

    private static double requireDouble(JsonObject json, String key) {
        return getOptionalDouble(json, key)
                .orElseThrow(() -> new BadRequestException(key + " must be a finite number"));
    }

    private static int requireInt(JsonObject json, String key) {
        return getOptionalInt(json, key)
                .orElseThrow(() -> new BadRequestException(key + " must be an integer"));
    }

    private static Optional<Double> getOptionalDouble(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return Optional.empty();
        }
        if (!json.get(key).isJsonPrimitive() || !json.get(key).getAsJsonPrimitive().isNumber()) {
            throw new BadRequestException(key + " must be a number");
        }
        double value = json.get(key).getAsDouble();
        if (!Double.isFinite(value)) {
            throw new BadRequestException(key + " must be a finite number");
        }
        return Optional.of(value);
    }

    private static Optional<Integer> getOptionalInt(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return Optional.empty();
        }
        if (!json.get(key).isJsonPrimitive() || !json.get(key).getAsJsonPrimitive().isNumber()) {
            throw new BadRequestException(key + " must be an integer");
        }
        double raw = json.get(key).getAsDouble();
        if (!Double.isFinite(raw) || Math.floor(raw) != raw || raw < Integer.MIN_VALUE || raw > Integer.MAX_VALUE) {
            throw new BadRequestException(key + " must be an integer");
        }
        return Optional.of((int) raw);
    }

    private static Object jsonToJava(JsonElement elem) {
        if (elem == null || elem.isJsonNull()) {
            return null;
        }
        if (elem.isJsonPrimitive()) {
            var p = elem.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                double d = p.getAsDouble();
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return (int) d;
                }
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
                    return p.getAsLong();
                }
                return d;
            }
            return p.getAsString();
        }
        if (elem.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement child : elem.getAsJsonArray()) {
                list.add(jsonToJava(child));
            }
            return list;
        }
        if (elem.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (var entry : elem.getAsJsonObject().entrySet()) {
                map.put(entry.getKey(), jsonToJava(entry.getValue()));
            }
            return map;
        }
        return elem.toString();
    }

    private static List<String> getOptionalStringList(JsonObject json, String key) {
        if (!json.has(key) || json.get(key).isJsonNull()) {
            return List.of();
        }
        if (!json.get(key).isJsonArray()) {
            throw new BadRequestException(key + " must be an array of strings");
        }
        JsonArray arr = json.getAsJsonArray(key);
        List<String> out = new ArrayList<>(arr.size());
        for (JsonElement elem : arr) {
            if (!elem.isJsonPrimitive() || !elem.getAsJsonPrimitive().isString()) {
                throw new BadRequestException(key + " must contain only strings");
            }
            out.add(elem.getAsString());
        }
        return List.copyOf(out);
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
        Object hinted = payload;
        if (payload instanceof Map<?, ?> rawMap) {
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) rawMap;
            hinted = ErrorHintPolicy.withHint(map);
        }
        byte[] bytes = GSON.toJson(hinted).getBytes(StandardCharsets.UTF_8);
        sendBytes(exchange, status, "application/json; charset=utf-8", bytes);
    }

    private static void sendError(HttpExchange exchange, int status, String message, String code) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        body.put("code", code);
        body.put("hint", ErrorHintPolicy.hintFor(code));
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

    static String computeSha256Hex(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(bytes);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    static String extractOpenApiVersion(byte[] yamlBytes) {
        String text = new String(yamlBytes, StandardCharsets.UTF_8);
        boolean inInfo = false;
        for (String rawLine : text.split("\\r?\\n")) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int indent = 0;
            while (indent < rawLine.length() && rawLine.charAt(indent) == ' ') {
                indent++;
            }
            if (indent == 0) {
                inInfo = "info:".equals(trimmed);
                continue;
            }
            if (inInfo && trimmed.startsWith("version:")) {
                String value = trimmed.substring("version:".length()).trim();
                if ((value.startsWith("\"") && value.endsWith("\""))
                        || (value.startsWith("'") && value.endsWith("'"))) {
                    value = value.substring(1, value.length() - 1).trim();
                }
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return "unknown";
    }

    private static final class BadRequestException extends RuntimeException {
        BadRequestException(String message) {
            super(message);
        }
    }

    private static final class ConflictException extends RuntimeException {
        private final String code;

        ConflictException(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private static final class ServiceUnavailableException extends RuntimeException {
        ServiceUnavailableException(String message) {
            super(message);
        }
    }
}

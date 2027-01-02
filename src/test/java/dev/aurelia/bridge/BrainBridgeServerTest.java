package dev.aurelia.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.autonomy.OpportunityItem;
import dev.aurelia.autonomy.OpportunityPolicy;
import dev.aurelia.player.IdentityValidator;
import dev.aurelia.player.WorldStateSerializer;
import dev.aurelia.skills.LuaStaticValidator;
import dev.aurelia.skills.SkillRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrainBridgeServerTest {

    private static final String API_KEY = "test-secret-key-123";
    private static final String TEST_UUID = "11111111-2222-3333-4444-555555555555";
    private static final String EXPECTED_VERSION = readProjectModVersion();

    private static String readProjectModVersion() {
        Path propsPath = Path.of("gradle.properties");
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(propsPath)) {
            props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read gradle.properties", e);
        }
        String version = props.getProperty("mod_version");
        if (version == null || version.isBlank()) {
            throw new IllegalStateException("mod_version missing in gradle.properties");
        }
        return version.trim();
    }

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
        state = new BridgeState("1.0.0", BridgeState.AutonomyMode.PARTNER, eventQueue);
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
                try {
                    return CompletableFuture.completedFuture(task.get());
                } catch (Throwable t) {
                    return CompletableFuture.failedFuture(t);
                }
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
            public Map<String, Object> callAdapter(BridgeState.AdapterCallRequest request) {
                return adapterRegistry.callOffline(
                        request.adapterId(),
                        request.action(),
                        request.params()
                ).toResponseMap();
            }

            @Override
            public Map<String, Object> teleportAction(BridgeState.TeleportActionRequest request) {
                if ("list".equals(request.mode())) {
                    return Map.of(
                            "ok", true,
                            "mode", "list",
                            "providers", List.of("native"),
                            "count", 1,
                            "destinations", List.of(Map.of("id", "native:ender_pearl", "name", "Ender Pearl"))
                    );
                }
                return Map.of(
                        "ok", true,
                        "mode", "teleport",
                        "code", "teleported",
                        "provider_id", request.provider() != null ? request.provider() : "native",
                        "destination_id", request.destinationId() != null ? request.destinationId() : "native:ender_pearl"
                );
            }

            @Override
            public Map<String, Object> commandAction(BridgeState.CommandActionRequest request) {
                return Map.of(
                        "ok", true,
                        "command", "/" + request.command(),
                        "permission_level", 0,
                        "output", List.of("Teleported to spawn"),
                        "dimension", "minecraft:overworld",
                        "x", 0.0,
                        "y", 64.0,
                        "z", 0.0
                );
            }

            @Override
            public Map<String, Object> listCommands() {
                return Map.of(
                        "ok", true,
                        "permission_level", 0,
                        "count", 2,
                        "commands", List.of(
                                Map.of("name", "/help", "usage", List.of("[<command>]")),
                                Map.of("name", "/spawn", "usage", List.of())
                        )
                );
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

            @Override
            public Map<String, Object> scanWorld(BridgeState.WorldScanRequest request) {
                Map<String, Object> out = new java.util.LinkedHashMap<>();
                out.put("ok", true);
                out.put("dimension", "minecraft:overworld");
                out.put("radius", request.radius());
                out.put("blocks", List.of());
                out.put("entities", List.of());
                out.put("include_multiblocks", request.includeMultiblocks());
                out.put("block_filters", request.blockFilters());
                if (request.includeMultiblocks()) {
                    out.put("multiblocks", List.of(Map.of(
                            "family", "sps",
                            "mod_id", "mekanism",
                            "block_count", 218,
                            "companion_inside", true
                    )));
                }
                return out;
            }

            @Override
            public Map<String, Object> spatialSummary(BridgeState.SpatialSummaryRequest request) {
                Map<String, Object> out = new java.util.LinkedHashMap<>();
                out.put("ok", true);
                out.put("dimension", "minecraft:overworld");
                out.put("radius", Math.clamp(request.radius(), 3, 16));
                out.put("include_multiblocks", request.includeMultiblocks());
                out.put("enclosed", true);
                out.put("enclosure_bounds", null);
                out.put("exits", List.of());
                out.put("directions", Map.of());
                out.put("clearance", Map.of("can_walk_out", false, "can_hover_out", true, "standing_space", true));
                out.put("obstacles_summary", Map.of());
                out.put("multiblocks", List.of());
                return out;
            }

            @Override
            public Map<String, Object> requestConfirmation(BridgeState.ConfirmationRequestInput request) {
                return Map.of(
                        "ok", true,
                        "confirmation_id", "c1",
                        "action", request.action(),
                        "summary", request.summary(),
                        "status", "pending"
                );
            }

            @Override
            public Map<String, Object> startMoveAction(BridgeState.MoveActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-1",
                        "type", "move",
                        "status", "moving",
                        "target_x", request.target().x(),
                        "flight_mode", request.flightMode(),
                        "allow_flight", request.allowFlight()
                );
            }

            @Override
            public Map<String, Object> startFollowAction(BridgeState.FollowActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-2",
                        "type", "follow",
                        "status", "following",
                        "player", request.player() != null ? request.player() : "",
                        "flight_mode", request.flightMode(),
                        "allow_flight", request.allowFlight()
                );
            }

            @Override
            public Map<String, Object> startBoardVehicleAction(BridgeState.BoardVehicleRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-3",
                        "type", "board_vehicle",
                        "status", request.dismount() ? "dismounting" : "boarding"
                );
            }

            @Override
            public Map<String, Object> startMineAction(BridgeState.MineActionRequest request) {
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                map.put("ok", true);
                map.put("action_id", "act-4");
                map.put("type", "mine");
                map.put("status", "mining");
                map.put("target_count", request.targets().size());
                map.put("collect_drops", request.collectDrops());
                map.put("ultimine", request.ultimine());
                map.put("ultimine_shape", request.ultimineShape());
                map.put("direction", request.direction());
                return map;
            }

            @Override
            public Map<String, Object> startPlaceAction(BridgeState.PlaceActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-place-1",
                        "type", "place",
                        "status", "placing",
                        "item_id", request.itemId(),
                        "near", request.near(),
                        "pull_from_storage", request.pullFromStorage()
                );
            }

            @Override
            public Map<String, Object> startAttackAction(BridgeState.AttackActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-attack-1",
                        "type", "attack",
                        "status", "attacking",
                        "mode", request.mode(),
                        "collect_drops", request.collectDrops(),
                        "radius", request.radius()
                );
            }

            @Override
            public Map<String, Object> dropItem(BridgeState.DropActionRequest request) {
                Map<String, Object> res = new java.util.LinkedHashMap<>();
                res.put("ok", true);
                res.put("status", "dropped");
                res.put("item_id", request.itemId() != null ? request.itemId() : "minecraft:cobblestone");
                res.put("dropped_count", request.count() != null ? request.count() : 64);
                res.put("stacks_dropped", 1);
                if (request.target() != null) {
                    res.put("target", Map.of("x", request.target().x(), "y", request.target().y(), "z", request.target().z()));
                }
                if (request.block() != null) {
                    res.put("block", Map.of("x", request.block().x(), "y", request.block().y(), "z", request.block().z()));
                }
                boolean targeted = request.target() != null || request.block() != null;
                res.put("pickup_delay_ticks", dev.aurelia.action.DropBallistics.resolvePickupDelayTicks(
                        request.pickupDelayTicks(), targeted));
                if (targeted) {
                    res.put("deterministic", true);
                    res.put("safe_standoff_distance", dev.aurelia.action.DropBallistics.SAFE_STANDOFF_DISTANCE);
                }
                res.put("message", "dropped");
                return res;
            }

            @Override
            public Map<String, Object> startEatAction(BridgeState.EatActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-eat-1",
                        "type", "eat",
                        "status", "eating"
                );
            }

            @Override
            public Map<String, Object> startInteractAction(BridgeState.InteractActionRequest request) {
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                map.put("ok", true);
                map.put("action_id", "act-5");
                map.put("type", "interact");
                map.put("status", "interacting");
                map.put("face", request.face());
                map.put("ultimine", request.ultimine());
                map.put("ultimine_shape", request.ultimineShape());
                map.put("collect_drops", request.collectDrops());
                if (request.hitOffset() != null) {
                    map.put("hit_offset", Map.of(
                            "x", request.hitOffset().x(),
                            "y", request.hitOffset().y(),
                            "z", request.hitOffset().z()
                    ));
                }
                return map;
            }

            @Override
            public Map<String, Object> equipAction(BridgeState.EquipActionRequest request) {
                if (request.hotbarSlot() != null) {
                    return Map.of(
                            "ok", true,
                            "status", "hotbar_selected",
                            "preset", "",
                            "hotbar_slot", request.hotbarSlot(),
                            "equipped", List.of(),
                            "message", "Selected hotbar slot " + request.hotbarSlot()
                    );
                }
                return Map.of(
                        "ok", true,
                        "status", "equipped",
                        "preset", request.preset() != null ? request.preset() : "",
                        "equipped", List.of(),
                        "message", "equipped"
                );
            }

            @Override
            public Map<String, Object> unequipAction(BridgeState.UnequipActionRequest request) {
                return Map.of(
                        "ok", true,
                        "status", "unequipped",
                        "slot", request.slot(),
                        "unequipped", List.of(),
                        "message", "unequipped"
                );
            }

            @Override
            public Map<String, Object> lookAction(BridgeState.LookActionRequest request) {
                if ("dead-check".equals(request.player())) {
                    throw new IllegalStateException("companion_dead: Companion is dead or awaiting respawn.");
                }
                String kind = request.target() != null ? "coordinates"
                        : request.block() != null ? "block"
                        : request.entityId() != null ? "entity"
                        : request.player() != null ? "player"
                        : "angles";
                return Map.of(
                        "ok", true,
                        "target_kind", kind,
                        "yaw", request.yaw() != null ? request.yaw() : 0.0,
                        "pitch", request.pitch() != null ? request.pitch() : 0.0,
                        "distance", 5.0
                );
            }

            @Override
            public Map<String, Object> startUseItemAction(BridgeState.UseItemActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-use-1",
                        "type", "use_item",
                        "status", "using item",
                        "hand", request.hand(),
                        "hold_ticks", request.holdTicks(),
                        "release_on_complete", request.releaseOnComplete()
                );
            }

            @Override
            public Map<String, Object> selectHotbarSlot(BridgeState.HotbarActionRequest request) {
                return Map.of(
                        "ok", true,
                        "slot", request.slot(),
                        "previous_slot", 0,
                        "empty", request.slot() == 8
                );
            }

            @Override
            public Map<String, Object> startSleepAction(BridgeState.SleepActionRequest request) {
                if (request.wake()) {
                    return Map.of("ok", true, "status", "awake", "sleeping", false);
                }
                return Map.of(
                        "ok", true,
                        "action_id", "act-sleep-1",
                        "type", "sleep",
                        "status", "finding bed",
                        "wait_until_awake", request.waitUntilAwake()
                );
            }

            @Override
            public Map<String, Object> respawnAction() {
                return Map.of(
                        "ok", false,
                        "respawned", false,
                        "code", "not_dead",
                        "message", "Companion is alive; use POST /action/rescue for stuck recovery instead of respawn."
                );
            }

            @Override
            public Map<String, Object> rescueAction(BridgeState.RescueActionRequest request) {
                return Map.of(
                        "ok", true,
                        "rescued", true,
                        "reason", request.reason(),
                        "mode", request.mode(),
                        "cooldown_seconds", 120
                );
            }

            @Override
            public Map<String, Object> startInputPulseAction(BridgeState.InputPulseActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-input-1",
                        "type", "input",
                        "status", "controlling",
                        "jump", request.jump(),
                        "sneak", request.sneak(),
                        "sprint", request.sprint(),
                        "duration_ticks", request.durationTicks()
                );
            }

            @Override
            public Map<String, Object> castSpell(BridgeState.CastSpellRequest request) {
                return Map.of(
                        "ok", false,
                        "code", "no_spell_provider",
                        "message", "No spell provider loaded",
                        "provider_id", "",
                        "spell_id", request.spellId() != null ? request.spellId() : ""
                );
            }

            @Override
            public Map<String, Object> startCraftAction(BridgeState.CraftActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-6",
                        "type", "craft",
                        "status", request.station(),
                        "station", request.station(),
                        "pull_from_storage", request.pullFromStorage()
                );
            }

            @Override
            public Map<String, Object> startTradeAction(BridgeState.TradeActionRequest request) {
                return Map.of(
                        "ok", true,
                        "action_id", "act-7",
                        "type", "trade",
                        "status", "trading",
                        "mode", request.mode()
                );
            }

            @Override
            public Map<String, Object> stopAction() {
                return Map.of(
                        "ok", true,
                        "stopped", true,
                        "action_id", "act-5",
                        "type", "interact"
                );
            }

            @Override
            public Map<String, Object> readWorldMemory(String section, String dimension) {
                return Map.of(
                        "ok", true,
                        "section", section,
                        "dimension", dimension != null ? dimension : ""
                );
            }

            @Override
            public Map<String, Object> mutateWorldMemory(BridgeState.WorldMemoryMutationRequest request) {
                return Map.of(
                        "ok", true,
                        "action", request.action()
                );
            }

            @Override
            public Map<String, Object> searchStorage(BridgeState.StorageSearchRequest request) {
                return Map.of(
                        "ok", true,
                        "query", request.query(),
                        "limit", request.limit(),
                        "tiers", request.tiers(),
                        "matches", List.of()
                );
            }

            @Override
            public Map<String, Object> inspectBlock(BridgeState.BlockInspectRequest request) {
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                map.put("ok", true);
                map.put("block_id", "minecraft:furnace");
                map.put("pos", Map.of("x", request.pos().x(), "y", request.pos().y(), "z", request.pos().z()));
                map.put("include_nbt", request.includeNbt());
                map.put("include_container_data", request.includeContainerData());
                return map;
            }

            @Override
            public Map<String, Object> inspectBlockApi(BridgeState.BlockApiInspectRequest request) {
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                map.put("ok", true);
                map.put("pos", Map.of("x", request.pos().x(), "y", request.pos().y(), "z", request.pos().z()));
                map.put("include_menu", request.includeMenu());
                map.put("method_count", 0);
                map.put("methods", List.of());
                return map;
            }

            @Override
            public Map<String, Object> invokeBlockApi(BridgeState.BlockApiInvokeRequest request) {
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                if (request.approvalId() == null) {
                    map.put("ok", false);
                    map.put("error", "approval_required");
                    map.put("requires_approval", true);
                    map.put("approval_id", "ma1");
                    return map;
                }
                map.put("ok", true);
                map.put("method", request.method());
                map.put("approval_id", request.approvalId());
                map.put("synced", true);
                return map;
            }

            @Override
            public Map<String, Object> listModApiApprovals() {
                return Map.of("ok", true, "approved_count", 0, "pending_count", 0, "approved", List.of(), "pending", List.of());
            }

            @Override
            public Map<String, Object> clickContainerButton(BridgeState.ContainerClickButtonRequest request) {
                Map<String, Object> map = new java.util.LinkedHashMap<>();
                map.put("ok", true);
                map.put("handled", true);
                map.put("button_id", request.buttonId());
                map.put("pos", Map.of("x", request.pos().x(), "y", request.pos().y(), "z", request.pos().z()));
                return map;
            }

            @Override
            public Map<String, Object> inspectContainer(BridgeState.ContainerInspectRequest request) {
                return Map.of(
                        "ok", true,
                        "probe_item", request.probeItem() != null ? request.probeItem() : "",
                        "read_only", request.readOnly(),
                        "x", request.pos().x()
                );
            }

            @Override
            public Map<String, Object> transferContainer(BridgeState.ContainerTransferRequest request) {
                return Map.of(
                        "ok", true,
                        "direction", request.direction(),
                        "item_id", request.itemId() != null ? request.itemId() : "",
                        "transferred_count", 4
                );
            }

            @Override
            public Map<String, Object> searchKnowledgeRecipes(BridgeState.RecipeSearchRequest request) {
                return Map.of(
                        "ok", true,
                        "index_status", "ready",
                        "output", request.output() != null ? request.output() : "",
                        "limit", request.limit(),
                        "recipes", List.of()
                );
            }

            @Override
            public Map<String, Object> buildKnowledgeRecipeTree(BridgeState.RecipeTreeRequest request) {
                return Map.of(
                        "ok", true,
                        "index_status", "ready",
                        "item", request.item(),
                        "count", request.count(),
                        "max_depth", request.maxDepth(),
                        "storage_checked", request.includeStorage()
                );
            }

            @Override
            public Map<String, Object> searchKnowledgeBooks(BridgeState.BookSearchRequest request) {
                return Map.of(
                        "ok", true,
                        "index_status", "ready",
                        "source", request.source() != null ? request.source() : "",
                        "limit", request.limit(),
                        "entries", List.of()
                );
            }

            @Override
            public Map<String, Object> queryKnowledgeBlockPalette(BridgeState.BlockPaletteRequest request) {
                return Map.of(
                        "ok", true,
                        "index_status", "ready",
                        "color", request.color() != null ? request.color() : "",
                        "shape", request.shape() != null ? request.shape() : "",
                        "limit", request.limit(),
                        "blocks", List.of()
                );
            }

            @Override
            public Map<String, Object> listQuestChapters(boolean includeQuests, String groupFilter, int limit) {
                return Map.of(
                        "available", false,
                        "reason", "ftbquests_not_loaded",
                        "team_name", "",
                        "chapters", List.of(),
                        "include_quests", includeQuests,
                        "limit", limit
                );
            }

            @Override
            public Map<String, Object> readQuestProgress(String chapterId, String questId, String statusFilter, int limit) {
                return Map.of(
                        "available", false,
                        "reason", "ftbquests_not_loaded",
                        "status_filter", statusFilter,
                        "limit", limit,
                        "quests", List.of()
                );
            }

            @Override
            public Map<String, Object> claimQuestRewards(BridgeState.QuestClaimRequest request) {
                return Map.of(
                        "ok", false,
                        "available", false,
                        "reason", "ftbquests_not_loaded",
                        "claimed_count", 0,
                        "claimed", List.of()
                );
            }

            @Override
            public Map<String, Object> buildOpportunitySnapshot() {
                OpportunityItem low = OpportunityPolicy.create(
                        "quest:unclaimed:1", "quest", OpportunityPolicy.IMPACT_PERSONAL_LOW,
                        state.isTrustedMode(), "high", "Claim quest", "Ready", "POST /quests/claim", Map.of()
                );
                OpportunityItem expensive = OpportunityPolicy.create(
                        "reforge:mythic", "gear", OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                        state.isTrustedMode(), "medium", "Mythic reforge", "Uses base mats", "POST /adapters/call", Map.of()
                );
                OpportunityItem.OpportunitySnapshot snap = new OpportunityItem.OpportunitySnapshot(
                        500L, "2026-12-26T00:00:00Z", state.autonomyMode().wireName(),
                        state.isTrustedMode(), 95, List.of(low, expensive),
                        OpportunityPolicy.computeSummaryCounts(List.of(low, expensive))
                );
                state.setLatestOpportunitySnapshot(snap);
                return snap.toResponseMap();
            }

            @Override
            public Map<String, Object> saveSkill(BridgeState.SkillSaveRequest request) {
                SkillRecord.ValidationResult val = LuaStaticValidator.validate(request.source(), request.skillId());
                if (!val.ok()) {
                    Map<String, Object> err = new java.util.LinkedHashMap<>();
                    err.put("ok", false);
                    err.put("code", "validation_failed");
                    err.put("error", "Lua skill failed static validation");
                    err.putAll(val.toResponseMap());
                    err.put("ok", false);
                    return err;
                }
                return Map.of(
                        "ok", true,
                        "skill", Map.of("skill_id", request.skillId(), "mod_id", request.modId(), "mod_version", request.modVersion()),
                        "warnings", val.toResponseMap().get("warnings")
                );
            }

            @Override
            public Map<String, Object> listSkills(BridgeState.SkillListRequest request) {
                return Map.of(
                        "ok", true,
                        "enabled", true,
                        "count", 1,
                        "total_saved", 1,
                        "skills", List.of(Map.of("skill_id", "demo_skill", "mod_id", "vanilla", "mod_version", "*", "compatible", true)),
                        "include_source", request.includeSource(),
                        "compatible_only", request.compatibleOnly()
                );
            }

            @Override
            public Map<String, Object> runSkill(BridgeState.SkillRunRequest request) {
                if (request.source() != null) {
                    SkillRecord.ValidationResult val = LuaStaticValidator.validate(request.source());
                    if (request.dryValidateOnly()) {
                        Map<String, Object> out = new java.util.LinkedHashMap<>(val.toResponseMap());
                        out.put("dry_validate_only", true);
                        return out;
                    }
                    if (!val.ok()) {
                        Map<String, Object> err = new java.util.LinkedHashMap<>();
                        err.put("ok", false);
                        err.put("code", "validation_failed");
                        err.put("error", "Lua skill failed static validation");
                        err.putAll(val.toResponseMap());
                        err.put("ok", false);
                        return err;
                    }
                }
                return Map.of(
                        "ok", true,
                        "run_id", "skill-1",
                        "action_id", "act-10",
                        "skill_id", request.skillId() != null ? request.skillId() : "inline",
                        "type", "skill_run",
                        "status", "skill:demo"
                );
            }

            @Override
            public Map<String, Object> createBlueprint(BridgeState.BuildBlueprintCreateRequest request) {
                return Map.of("ok", true, "blueprint_id", "demo_bp", "block_count", 12);
            }

            @Override
            public Map<String, Object> uploadSchematic(BridgeState.BuildSchematicUploadRequest request) {
                return Map.of("ok", true, "blueprint_id", "uploaded_schem", "format", "schem", "unloaded_blocks", List.of());
            }

            @Override
            public Map<String, Object> listSchematics(String format, String query, boolean includePalette) {
                return Map.of("ok", true, "count", 2, "schematics", List.of(
                        Map.of("blueprint_id", "demo_bp", "format", "blueprint"),
                        Map.of("blueprint_id", "uploaded_schem", "format", "schem")
                ));
            }

            @Override
            public Map<String, Object> calculateBom(BridgeState.BuildBomRequest request) {
                return Map.of("ok", true, "blueprint_id", request.blueprintId(), "has_all_materials", true, "items", List.of());
            }

            @Override
            public Map<String, Object> previewBuild(BridgeState.BuildPreviewRequest request) {
                if ("clear".equals(request.action())) {
                    return Map.of("ok", true, "action", "clear", "clients_notified", 0);
                }
                return Map.of("ok", true, "action", "show", "preview_id", "prv-1", "requires_confirmation", true, "confirmation_id", "c9");
            }

            @Override
            public Map<String, Object> executeBuild(BridgeState.BuildExecuteRequest request) {
                if (request.resumeBuildId() == null && request.confirmationId() == null) {
                    return Map.of("ok", false, "code", "confirmation_required", "error", "confirm first");
                }
                return Map.of("ok", true, "build_id", "bld-1", "action_id", "act-11", "resumed", request.resumeBuildId() != null);
            }

            @Override
            public Map<String, Object> getBuildCheckpoint(String buildId) {
                if ("missing".equals(buildId)) {
                    return Map.of("ok", false, "code", "checkpoint_not_found", "error", "not found");
                }
                return Map.of("ok", true, "count", 1, "checkpoints", List.of(Map.of("build_id", "bld-1", "status", "paused")));
            }

            @Override
            public CompletableFuture<Map<String, Object>> requestPlayerViewCapture(BridgeState.VisionCaptureRequest request) {
                if ("Alice".equals(request.player())) {
                    Map<String, Object> okMap = new java.util.LinkedHashMap<>();
                    okMap.put("ok", true);
                    okMap.put("available", true);
                    okMap.put("captured", true);
                    okMap.put("request_id", "vis-1");
                    okMap.put("capture_id", "cap-1");
                    okMap.put("source", "api");
                    okMap.put("player", "Alice");
                    okMap.put("width", 320);
                    okMap.put("height", 180);
                    okMap.put("format", request.format() != null ? request.format() : "jpeg");
                    okMap.put("mime_type", "png".equals(request.format()) ? "image/png" : "image/jpeg");
                    okMap.put("bytes", 4);
                    okMap.put("image_base64", "AQIDBA==");
                    return CompletableFuture.completedFuture(okMap);
                }
                if ("timeout_player".equals(request.player())) {
                    return new CompletableFuture<>();
                }
                return CompletableFuture.completedFuture(Map.of(
                        "ok", false,
                        "available", false,
                        "captured", false,
                        "code", "no_vision_capable_client",
                        "message", "No online player with an Aurelia vision-capable client is connected"
                ));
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
        assertEquals("1.0.0", json.get("mod_version").getAsString());
        assertTrue(json.get("server_running").getAsBoolean());
        assertFalse(json.get("companion_online").getAsBoolean());
        assertEquals(EXPECTED_VERSION, json.get("schema_version").getAsString());
        assertEquals(server.openApiSchemaHash(), json.get("schema_hash").getAsString());
        assertEquals("/openapi.yaml", json.get("openapi_path").getAsString());
        assertEquals(64, json.get("schema_hash").getAsString().length());
        assertEquals(BridgeInstructions.SERVER_INSTRUCTIONS, json.get("server_instructions").getAsString());
    }

    @Test
    void protectedRoutesRejectMissingOrWrongApiKey() throws Exception {
        HttpResponse<String> missing = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/state")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, missing.statusCode());
        JsonObject missingJson = JsonParser.parseString(missing.body()).getAsJsonObject();
        assertEquals("unauthorized", missingJson.get("code").getAsString());
        assertTrue(missingJson.get("hint").getAsString().contains("X-Muse-Api-Key"));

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
        assertEquals("\"" + server.openApiSchemaHash() + "\"", response.headers().firstValue("ETag").orElse(null));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(null));
        assertTrue(response.body().contains("openapi: 3.1.0"));
        assertTrue(response.body().contains("version: " + EXPECTED_VERSION));
        assertTrue(response.body().contains("CurrentActionState:"));
        assertTrue(response.body().contains("ActionStuckEventPayload:"));
        assertTrue(response.body().contains("ContainerTransferResponse:"));
        assertTrue(response.body().contains("action_stuck"));
        assertTrue(response.body().contains("/session/join:"));
        assertTrue(response.body().contains("/session/leave:"));
        assertTrue(response.body().contains("/events/wait:"));
        assertTrue(response.body().contains("/identity:"));
        assertTrue(response.body().contains("/adapters/list:"));
        assertTrue(response.body().contains("/world/scan:"));
        assertTrue(response.body().contains("/world/spatial_summary:"));
        assertTrue(response.body().contains("/skills/host_api:"));
        assertTrue(response.body().contains("SpatialSummaryResponse:"));
        assertTrue(response.body().contains("MultiblockRecord:"));
        assertTrue(response.body().contains("SkillHostApiResponse:"));
        assertTrue(response.body().contains("/safety/request_confirmation:"));
        assertTrue(response.body().contains("/action/move:"));
        assertTrue(response.body().contains("/action/follow:"));
        assertTrue(response.body().contains("/action/board_vehicle:"));
        assertTrue(response.body().contains("/action/mine:"));
        assertTrue(response.body().contains("/action/interact:"));
        assertTrue(response.body().contains("/action/equip:"));
        assertTrue(response.body().contains("/action/cast_spell:"));
        assertTrue(response.body().contains("/action/craft:"));
        assertTrue(response.body().contains("/action/trade:"));
        assertTrue(response.body().contains("/action/stop:"));
        assertTrue(response.body().contains("/memory/world:"));
        assertTrue(response.body().contains("/storage/search:"));
        assertTrue(response.body().contains("/container/inspect:"));
        assertTrue(response.body().contains("/container/transfer:"));
        assertTrue(response.body().contains("/knowledge/recipes/search:"));
        assertTrue(response.body().contains("/knowledge/recipes/tree:"));
        assertTrue(response.body().contains("/knowledge/books/search:"));
        assertTrue(response.body().contains("/knowledge/blocks/palette:"));
    }

    @Test
    void validatesAndRoutesM08KnowledgeEndpoints() throws Exception {
        // GET /knowledge/recipes/search
        HttpResponse<String> badRecipeLimit = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/recipes/search?limit=500"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badRecipeLimit.statusCode());

        HttpResponse<String> okRecipes = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/recipes/search?output=minecraft:piston&limit=15"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okRecipes.statusCode());
        JsonObject recipesJson = JsonParser.parseString(okRecipes.body()).getAsJsonObject();
        assertEquals("minecraft:piston", recipesJson.get("output").getAsString());
        assertEquals(15, recipesJson.get("limit").getAsInt());

        // POST /knowledge/recipes/tree
        HttpResponse<String> missingItem = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/recipes/tree"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"count\":2}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, missingItem.statusCode());

        HttpResponse<String> badDepth = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/recipes/tree"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item\":\"minecraft:piston\",\"max_depth\":12}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badDepth.statusCode());

        HttpResponse<String> okTree = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/recipes/tree"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item\":\"minecraft:piston\",\"count\":2,\"max_depth\":4,\"include_storage\":false}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okTree.statusCode());
        JsonObject treeJson = JsonParser.parseString(okTree.body()).getAsJsonObject();
        assertEquals("minecraft:piston", treeJson.get("item").getAsString());
        assertEquals(2, treeJson.get("count").getAsInt());
        assertFalse(treeJson.get("storage_checked").getAsBoolean());

        // GET /knowledge/books/search
        HttpResponse<String> badSource = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/books/search?source=wiki"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badSource.statusCode());

        HttpResponse<String> okBooks = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/books/search?q=mana&source=patchouli&limit=5"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okBooks.statusCode());
        assertEquals("patchouli", JsonParser.parseString(okBooks.body()).getAsJsonObject().get("source").getAsString());

        // GET /knowledge/blocks/palette
        HttpResponse<String> badColor = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/blocks/palette?color=nothex"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badColor.statusCode());

        HttpResponse<String> badShape = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/blocks/palette?shape=pyramid"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badShape.statusCode());

        HttpResponse<String> badSat = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/blocks/palette?sat_min=80&sat_max=20"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badSat.statusCode());

        HttpResponse<String> okPalette = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/knowledge/blocks/palette?color=%238b5a2b&shape=full_cube&limit=10"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okPalette.statusCode());
        JsonObject paletteJson = JsonParser.parseString(okPalette.body()).getAsJsonObject();
        assertEquals("#8b5a2b", paletteJson.get("color").getAsString());
        assertEquals("full_cube", paletteJson.get("shape").getAsString());
        assertEquals(10, paletteJson.get("limit").getAsInt());
    }

    @Test
    void validatesAndRoutesM06MemoryStorageContainerAndPullFromStorage() throws Exception {
        // GET /memory/world
        HttpResponse<String> badSection = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/memory/world?section=invalid"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badSection.statusCode());

        HttpResponse<String> okMemGet = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/memory/world?section=waypoints&dimension=minecraft:overworld"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okMemGet.statusCode());
        assertEquals("waypoints", JsonParser.parseString(okMemGet.body()).getAsJsonObject().get("section").getAsString());

        // POST /memory/world
        HttpResponse<String> badMemPost = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/memory/world"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"upsert_waypoint\",\"x\":1,\"y\":64,\"z\":2}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badMemPost.statusCode());

        HttpResponse<String> okMemPost = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/memory/world"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"upsert_waypoint\",\"name\":\"Base\",\"x\":1,\"y\":64,\"z\":2}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okMemPost.statusCode());
        assertEquals("upsert_waypoint", JsonParser.parseString(okMemPost.body()).getAsJsonObject().get("action").getAsString());

        // GET /storage/search
        HttpResponse<String> badTier = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/storage/search?tiers=ender_void"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badTier.statusCode());

        HttpResponse<String> okSearch = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/storage/search?query=iron&tiers=inventory,base_chest_map&limit=25&max_distance=32"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okSearch.statusCode());
        JsonObject searchJson = JsonParser.parseString(okSearch.body()).getAsJsonObject();
        assertEquals("iron", searchJson.get("query").getAsString());
        assertEquals(25, searchJson.get("limit").getAsInt());

        // POST /container/inspect
        HttpResponse<String> badInspect = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/inspect"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"x\":1,\"y\":64,\"z\":2,\"probe_inventory_slot\":40}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badInspect.statusCode());

        HttpResponse<String> okInspect = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/inspect"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"x\":5,\"y\":64,\"z\":2,\"probe_item\":\"minecraft:coal\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okInspect.statusCode());
        assertEquals("minecraft:coal", JsonParser.parseString(okInspect.body()).getAsJsonObject().get("probe_item").getAsString());

        // POST /container/transfer
        HttpResponse<String> badTransfer = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/transfer"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"x\":5,\"y\":64,\"z\":2,\"direction\":\"teleport\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badTransfer.statusCode());

        HttpResponse<String> missingSource = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/transfer"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"x\":5,\"y\":64,\"z\":2,\"direction\":\"deposit\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, missingSource.statusCode());

        HttpResponse<String> okTransfer = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/transfer"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"x\":5,\"y\":64,\"z\":2,\"direction\":\"deposit\",\"item_id\":\"minecraft:iron_ingot\",\"count\":4}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okTransfer.statusCode());
        assertEquals(4, JsonParser.parseString(okTransfer.body()).getAsJsonObject().get("transferred_count").getAsInt());

        // POST /action/craft with pull_from_storage: true
        HttpResponse<String> craftPull = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/craft"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"station\":\"crafting\",\"item_id\":\"minecraft:stick\",\"count\":4,\"pull_from_storage\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, craftPull.statusCode());
        assertTrue(JsonParser.parseString(craftPull.body()).getAsJsonObject().get("pull_from_storage").getAsBoolean());
    }

    @Test
    void validatesAndRoutesM07AdaptersCallAndTeleportEndpoints() throws Exception {
        // POST /adapters/call validation
        HttpResponse<String> badCall = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/adapters/call"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"adapter_id\":\"curios\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badCall.statusCode());

        HttpResponse<String> badParams = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/adapters/call"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"adapter_id\":\"curios\",\"action\":\"list_slots\",\"params\":[]}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badParams.statusCode());

        HttpResponse<String> inactiveCall = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/adapters/call"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"adapter_id\":\"ftbteams\",\"action\":\"ping\",\"params\":{}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, inactiveCall.statusCode());
        JsonObject inactiveJson = JsonParser.parseString(inactiveCall.body()).getAsJsonObject();
        assertFalse(inactiveJson.get("ok").getAsBoolean());
        assertEquals("adapter_inactive", inactiveJson.get("code").getAsString());

        HttpResponse<String> notFoundCall = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/adapters/call"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"adapter_id\":\"missing\",\"action\":\"ping\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, notFoundCall.statusCode());
        assertEquals("adapter_not_found", JsonParser.parseString(notFoundCall.body()).getAsJsonObject().get("code").getAsString());

        // POST /action/teleport validation & routing
        HttpResponse<String> badMode = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/teleport"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"blink\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badMode.statusCode());

        HttpResponse<String> missingTarget = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/teleport"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"teleport\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, missingTarget.statusCode());

        HttpResponse<String> listTeleport = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/teleport"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"list\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, listTeleport.statusCode());
        JsonObject listJson = JsonParser.parseString(listTeleport.body()).getAsJsonObject();
        assertTrue(listJson.get("ok").getAsBoolean());
        assertEquals("list", listJson.get("mode").getAsString());
        assertEquals(1, listJson.get("count").getAsInt());

        HttpResponse<String> execTeleport = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/teleport"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"teleport\",\"destination_id\":\"native:ender_pearl\",\"target\":{\"x\":12,\"y\":64,\"z\":-4}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, execTeleport.statusCode());
        JsonObject execJson = JsonParser.parseString(execTeleport.body()).getAsJsonObject();
        assertTrue(execJson.get("ok").getAsBoolean());
        assertEquals("teleported", execJson.get("code").getAsString());
        assertEquals("native:ender_pearl", execJson.get("destination_id").getAsString());
    }

    @Test
    void validatesAndRoutesM05EquipSpellCraftAndTradeEndpoints() throws Exception {
        // /action/equip
        HttpResponse<String> badEquip = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/equip"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"preset\":\"invalid\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badEquip.statusCode());

        HttpResponse<String> okEquip = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/equip"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"preset\":\"best_weapon\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okEquip.statusCode());
        assertEquals("best_weapon", JsonParser.parseString(okEquip.body()).getAsJsonObject().get("preset").getAsString());

        // /action/unequip
        HttpResponse<String> badUnequip = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/unequip"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"slot\":\"bogus\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badUnequip.statusCode());

        HttpResponse<String> okUnequip = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/unequip"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"slot\":\"chest\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okUnequip.statusCode());
        JsonObject unequipJson = JsonParser.parseString(okUnequip.body()).getAsJsonObject();
        assertEquals("chest", unequipJson.get("slot").getAsString());
        assertEquals("unequipped", unequipJson.get("status").getAsString());

        // /action/cast_spell
        HttpResponse<String> badSpell = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/cast_spell"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badSpell.statusCode());

        HttpResponse<String> okSpell = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/cast_spell"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"spell_id\":\"firebolt\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okSpell.statusCode());
        JsonObject spellJson = JsonParser.parseString(okSpell.body()).getAsJsonObject();
        assertFalse(spellJson.get("ok").getAsBoolean());
        assertEquals("no_spell_provider", spellJson.get("code").getAsString());

        // /action/craft
        HttpResponse<String> badCraft = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/craft"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"station\":\"cauldron\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badCraft.statusCode());

        HttpResponse<String> badCraftMissing = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/craft"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"station\":\"crafting\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badCraftMissing.statusCode());

        HttpResponse<String> okCraft = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/craft"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"station\":\"enchanting\",\"mode\":\"list\",\"inventory_slot\":0}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okCraft.statusCode());
        assertEquals("enchanting", JsonParser.parseString(okCraft.body()).getAsJsonObject().get("station").getAsString());

        HttpResponse<String> okAnvil = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/craft"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"station\":\"anvil\",\"mode\":\"preview\",\"left_slot\":0,\"rename_text\":\"Blade\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okAnvil.statusCode());
        assertEquals("anvil", JsonParser.parseString(okAnvil.body()).getAsJsonObject().get("station").getAsString());

        // /action/trade
        HttpResponse<String> badTrade = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/trade"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"buy\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badTrade.statusCode());

        HttpResponse<String> okTrade = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/trade"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"mode\":\"list\",\"radius\":12}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okTrade.statusCode());
        assertEquals("list", JsonParser.parseString(okTrade.body()).getAsJsonObject().get("mode").getAsString());
    }

    @Test
    void validatesAndRoutesM04ScanSafetyAndActionEndpoints() throws Exception {
        // /world/scan valid & invalid
        HttpResponse<String> badScan = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/scan"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"radius\":0}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badScan.statusCode());

        HttpResponse<String> okScan = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/scan"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"radius\":20,\"block_filters\":[\"ores\"]}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okScan.statusCode());
        assertEquals(20, JsonParser.parseString(okScan.body()).getAsJsonObject().get("radius").getAsInt());

        // /safety/request_confirmation valid & invalid
        HttpResponse<String> badConfirm = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/safety/request_confirmation"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"mine\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badConfirm.statusCode());

        HttpResponse<String> okConfirm = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/safety/request_confirmation"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"mine\",\"summary\":\"Break planks?\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okConfirm.statusCode());
        assertEquals("c1", JsonParser.parseString(okConfirm.body()).getAsJsonObject().get("confirmation_id").getAsString());

        // /action/move + flight_mode
        HttpResponse<String> okMove = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/move"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":12.5,\"y\":64,\"z\":-3.0},\"destructive\":true,\"flight_mode\":\"prefer_flight\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okMove.statusCode());
        var okMoveJson = JsonParser.parseString(okMove.body()).getAsJsonObject();
        assertEquals("move", okMoveJson.get("type").getAsString());
        assertEquals("prefer_flight", okMoveJson.get("flight_mode").getAsString());
        assertTrue(okMoveJson.get("allow_flight").getAsBoolean());

        HttpResponse<String> legacyGroundMove = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/move"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":12.5,\"y\":64,\"z\":-3.0},\"allow_flight\":false}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, legacyGroundMove.statusCode());
        assertEquals("ground_only", JsonParser.parseString(legacyGroundMove.body()).getAsJsonObject().get("flight_mode").getAsString());

        HttpResponse<String> badFlightMode = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/move"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":1,\"y\":64,\"z\":1},\"flight_mode\":\"warp\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badFlightMode.statusCode());

        // /action/follow validation
        HttpResponse<String> badFollow = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/follow"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"min_distance\":2.5}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badFollow.statusCode());

        HttpResponse<String> okFollow = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/follow"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"player\":\"Alice\",\"min_distance\":2.0,\"max_distance\":5.0,\"flight_mode\":\"ground_only\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okFollow.statusCode());
        var okFollowJson = JsonParser.parseString(okFollow.body()).getAsJsonObject();
        assertEquals("follow", okFollowJson.get("type").getAsString());
        assertEquals("ground_only", okFollowJson.get("flight_mode").getAsString());
        assertFalse(okFollowJson.get("allow_flight").getAsBoolean());

        // /action/board_vehicle
        HttpResponse<String> badBoard = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/board_vehicle"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"spaceship\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badBoard.statusCode());

        HttpResponse<String> okBoard = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/board_vehicle"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"type\":\"boat\",\"radius\":12}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okBoard.statusCode());
        assertEquals("board_vehicle", JsonParser.parseString(okBoard.body()).getAsJsonObject().get("type").getAsString());

        // /action/mine (single target & >16 validation)
        HttpResponse<String> okMine = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/mine"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"targets\":[{\"x\":1,\"y\":64,\"z\":2},{\"x\":1,\"y\":65,\"z\":2}]}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okMine.statusCode());
        assertEquals(2, JsonParser.parseString(okMine.body()).getAsJsonObject().get("target_count").getAsInt());

        // /action/interact
        HttpResponse<String> badInteract = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/interact"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"face\":\"up\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badInteract.statusCode());

        HttpResponse<String> okInteract = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/interact"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":4,\"y\":64,\"z\":4},\"face\":\"north\",\"sneak\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okInteract.statusCode());
        assertEquals("north", JsonParser.parseString(okInteract.body()).getAsJsonObject().get("face").getAsString());

        // /action/stop
        HttpResponse<String> okStop = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/stop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, okStop.statusCode());
        assertTrue(JsonParser.parseString(okStop.body()).getAsJsonObject().get("stopped").getAsBoolean());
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
        assertEquals(1, wokenJson.getAsJsonArray("chat_events").size());
        assertEquals(1L, wokenJson.get("last_id").getAsLong());
        assertEquals(1L, wokenJson.get("last_chat_id").getAsLong());
        assertEquals(0, wokenJson.get("suppressed_telemetry_count").getAsInt());

        // Validate timeout bounds: 0..90 accepted, >90 or <0 rejected with 400 + hint.
        assertEquals(0, BrainBridgeServer.MIN_WAIT_TIMEOUT_SECONDS);
        assertEquals(55, BrainBridgeServer.DEFAULT_WAIT_TIMEOUT_SECONDS);
        assertEquals(90, BrainBridgeServer.MAX_WAIT_TIMEOUT_SECONDS);

        HttpResponse<String> instantEmpty = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=1&timeout=0"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, instantEmpty.statusCode());
        assertTrue(JsonParser.parseString(instantEmpty.body()).getAsJsonObject().get("timed_out").getAsBoolean());

        HttpResponse<String> badTimeout = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?timeout=91"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badTimeout.statusCode());
        JsonObject badTimeoutJson = JsonParser.parseString(badTimeout.body()).getAsJsonObject();
        assertEquals("bad_request", badTimeoutJson.get("code").getAsString());
        assertTrue(badTimeoutJson.get("hint").getAsString().contains("openapi.yaml"));

        HttpResponse<String> badMode = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?mode=bogus&timeout=0"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badMode.statusCode());
        assertEquals("bad_request", JsonParser.parseString(badMode.body()).getAsJsonObject().get("code").getAsString());

        // Telemetry suppression & include_telemetry & mode=chat cursor preservation
        eventQueue.publish("action_started", Map.of("action_id", "act-10")); // id 2 (telemetry)
        HttpResponse<String> suppressedResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=1&timeout=0"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, suppressedResp.statusCode());
        JsonObject suppressedJson = JsonParser.parseString(suppressedResp.body()).getAsJsonObject();
        assertTrue(suppressedJson.get("timed_out").getAsBoolean());
        assertEquals(0, suppressedJson.getAsJsonArray("events").size());
        assertEquals(2L, suppressedJson.get("last_id").getAsLong());
        assertEquals(1, suppressedJson.get("suppressed_telemetry_count").getAsInt());

        HttpResponse<String> withTelemetryResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=1&timeout=0&include_telemetry=true"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, withTelemetryResp.statusCode());
        JsonObject withTelemetryJson = JsonParser.parseString(withTelemetryResp.body()).getAsJsonObject();
        assertFalse(withTelemetryJson.get("timed_out").getAsBoolean());
        assertEquals(1, withTelemetryJson.getAsJsonArray("events").size());
        assertEquals("telemetry", withTelemetryJson.getAsJsonArray("events").get(0).getAsJsonObject().get("priority").getAsString());

        eventQueue.publish("action_completed", Map.of("action_id", "act-10")); // id 3 (normal)
        eventQueue.publish("player_chat", Map.of("player", "Bob", "message", "yo")); // id 4 (chat)
        HttpResponse<String> chatModeResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=2&timeout=0&mode=chat"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, chatModeResp.statusCode());
        JsonObject chatModeJson = JsonParser.parseString(chatModeResp.body()).getAsJsonObject();
        assertEquals(1, chatModeJson.getAsJsonArray("events").size());
        assertEquals(1, chatModeJson.getAsJsonArray("chat_events").size());
        assertEquals(2L, chatModeJson.get("last_id").getAsLong());
        assertEquals(4L, chatModeJson.get("last_chat_id").getAsLong());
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

    @Test
    void validatesAndRoutesQuestEndpoints() throws Exception {
        HttpResponse<String> chapters = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/quests/chapters?include_quests=true&limit=15"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, chapters.statusCode());
        JsonObject chaptersJson = JsonParser.parseString(chapters.body()).getAsJsonObject();
        assertFalse(chaptersJson.get("available").getAsBoolean());
        assertEquals("ftbquests_not_loaded", chaptersJson.get("reason").getAsString());
        assertEquals(15, chaptersJson.get("limit").getAsInt());

        HttpResponse<String> badLimit = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/quests/chapters?limit=150"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badLimit.statusCode());

        HttpResponse<String> badStatus = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/quests/progress?status=unknown"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badStatus.statusCode());

        HttpResponse<String> progress = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/quests/progress?status=unclaimed&limit=10"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, progress.statusCode());
        assertEquals("unclaimed", JsonParser.parseString(progress.body()).getAsJsonObject().get("status_filter").getAsString());

        HttpResponse<String> badClaim = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/quests/claim"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badClaim.statusCode());

        HttpResponse<String> claim = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/quests/claim"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"claim_all\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, claim.statusCode());
        assertFalse(JsonParser.parseString(claim.body()).getAsJsonObject().get("available").getAsBoolean());
    }

    @Test
    void eventsWaitIncludesOpportunitySnapshotOnlyInPartnerModeAndRespectsTrust() throws Exception {
        state.setCompanionOnline(true);
        state.setAutonomyMode(BridgeState.AutonomyMode.PARTNER, "test");

        HttpResponse<String> untrustedResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=99&timeout=1&include_snapshot=true"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, untrustedResp.statusCode());
        JsonObject snap = JsonParser.parseString(untrustedResp.body()).getAsJsonObject().getAsJsonObject("opportunity_snapshot");
        assertEquals("partner", snap.get("autonomy_mode").getAsString());
        assertFalse(snap.get("trusted_mode").getAsBoolean());
        assertEquals("propose_in_chat", snap.getAsJsonArray("opportunities").get(1).getAsJsonObject().get("action_policy").getAsString());

        state.setTrustedMode(true, "test");
        HttpResponse<String> trustedResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=99&timeout=1&include_snapshot=true"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, trustedResp.statusCode());
        JsonObject trustedSnap = JsonParser.parseString(trustedResp.body()).getAsJsonObject().getAsJsonObject("opportunity_snapshot");
        assertTrue(trustedSnap.get("trusted_mode").getAsBoolean());
        assertEquals("execute_and_report", trustedSnap.getAsJsonArray("opportunities").get(1).getAsJsonObject().get("action_policy").getAsString());

        state.setAutonomyMode(BridgeState.AutonomyMode.ASSIST, "test");
        HttpResponse<String> assistResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=99&timeout=1&include_snapshot=true"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, assistResp.statusCode());
        assertTrue(JsonParser.parseString(assistResp.body()).getAsJsonObject().get("opportunity_snapshot").isJsonNull());

        state.setAutonomyMode(BridgeState.AutonomyMode.OFF, "test");
        HttpResponse<String> offResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=99&timeout=1&include_snapshot=true"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, offResp.statusCode());
        assertTrue(JsonParser.parseString(offResp.body()).getAsJsonObject().get("opportunity_snapshot").isJsonNull());
    }

    @Test
    void skillsEndpointsValidateSaveListRunAndSupportSkillStateMemory() throws Exception {
        // OpenAPI serves 0.9.5 with /skills/*, /build/*, and Wave 2 metadata
        HttpResponse<String> openApi = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/openapi.yaml"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, openApi.statusCode());
        assertTrue(openApi.body().contains("version: " + EXPECTED_VERSION));
        assertTrue(openApi.body().contains("ironjetpacks"));
        assertTrue(openApi.body().contains("mekanism"));
        assertTrue(openApi.body().contains("relics"));
        assertTrue(openApi.body().contains("draconicevolution"));
        assertTrue(openApi.body().contains("mana_by_provider:"));
        assertTrue(openApi.body().contains("storage_terminals:"));
        assertTrue(openApi.body().contains("/skills/save:"));
        assertTrue(openApi.body().contains("/skills/list:"));
        assertTrue(openApi.body().contains("/skills/run:"));

        // Invalid forbidden Lua source rejected with HTTP 400 + validation_errors
        String badSaveBody = "{\"skill_id\":\"bad_skill\",\"source\":\"function run(p)\\n  os.execute('x')\\n  return { ok = true }\\nend\"}";
        HttpResponse<String> badSave = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/save"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(badSaveBody))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badSave.statusCode());
        JsonObject badSaveJson = JsonParser.parseString(badSave.body()).getAsJsonObject();
        assertEquals("validation_failed", badSaveJson.get("code").getAsString());
        assertTrue(badSaveJson.getAsJsonArray("validation_errors").size() >= 1);

        // Valid save succeeds with HTTP 200
        String goodSaveBody = "{\"skill_id\":\"demo_skill\",\"mod_id\":\"vanilla\",\"mod_version\":\"*\",\"source\":\"function run(p)\\n  return { ok = true, summary = 'hi' }\\nend\"}";
        HttpResponse<String> goodSave = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/save"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(goodSaveBody))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, goodSave.statusCode());
        assertTrue(JsonParser.parseString(goodSave.body()).getAsJsonObject().get("ok").getAsBoolean());

        // GET /skills/list
        HttpResponse<String> listResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/list?compatible_only=true&include_source=false"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, listResp.statusCode());
        assertEquals(1, JsonParser.parseString(listResp.body()).getAsJsonObject().get("count").getAsInt());

        // POST /skills/run dry_validate_only + valid run + invalid run
        HttpResponse<String> dryResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/run"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"source\":\"function run(p) return { ok = true } end\",\"dry_validate_only\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, dryResp.statusCode());
        assertTrue(JsonParser.parseString(dryResp.body()).getAsJsonObject().get("dry_validate_only").getAsBoolean());

        HttpResponse<String> badRun = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/run"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"source\":\"function run(p) host.fake_method() end\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badRun.statusCode());

        HttpResponse<String> goodRun = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/run"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"skill_id\":\"demo_skill\",\"params\":{\"n\":1}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, goodRun.statusCode());
        assertEquals("skill-1", JsonParser.parseString(goodRun.body()).getAsJsonObject().get("run_id").getAsString());

        // GET/POST /memory/world with section=skill_state
        HttpResponse<String> getSkillState = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/memory/world?section=skill_state"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, getSkillState.statusCode());
        assertEquals("skill_state", JsonParser.parseString(getSkillState.body()).getAsJsonObject().get("section").getAsString());

        HttpResponse<String> postSkillState = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/memory/world"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"section\":\"skill_state\",\"op\":\"set\",\"skill_id\":\"demo_skill\",\"key\":\"cursor\",\"value\":{\"idx\":2}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, postSkillState.statusCode());
        assertEquals("set_skill_state", JsonParser.parseString(postSkillState.body()).getAsJsonObject().get("action").getAsString());
    }

    @Test
    void buildEndpointsCreateUploadListBomPreviewExecuteAndCheckpoint() throws Exception {
        HttpResponse<String> openApi = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/openapi.yaml"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, openApi.statusCode());
        assertTrue(openApi.body().contains("/build/blueprint/create:"));
        assertTrue(openApi.body().contains("/build/schematic/upload:"));
        assertTrue(openApi.body().contains("/build/schematic/list:"));
        assertTrue(openApi.body().contains("/build/bom:"));
        assertTrue(openApi.body().contains("/build/preview:"));
        assertTrue(openApi.body().contains("/build/execute:"));
        assertTrue(openApi.body().contains("/build/checkpoint:"));

        HttpResponse<String> createResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/blueprint/create"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"blueprint_id\":\"demo_bp\",\"primitives\":[]}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, createResp.statusCode());
        assertEquals("demo_bp", JsonParser.parseString(createResp.body()).getAsJsonObject().get("blueprint_id").getAsString());

        HttpResponse<String> uploadResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/schematic/upload"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"filename\":\"test.schem\",\"content_base64\":\"AAAA\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, uploadResp.statusCode());

        HttpResponse<String> listResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/schematic/list"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, listResp.statusCode());
        assertEquals(2, JsonParser.parseString(listResp.body()).getAsJsonObject().get("count").getAsInt());

        HttpResponse<String> bomResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/bom"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"blueprint_id\":\"demo_bp\",\"rotation\":90,\"mirror\":\"none\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, bomResp.statusCode());
        assertTrue(JsonParser.parseString(bomResp.body()).getAsJsonObject().get("has_all_materials").getAsBoolean());

        HttpResponse<String> previewResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/preview"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"blueprint_id\":\"demo_bp\",\"origin\":{\"x\":0,\"y\":64,\"z\":0}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, previewResp.statusCode());
        assertEquals("prv-1", JsonParser.parseString(previewResp.body()).getAsJsonObject().get("preview_id").getAsString());

        // Without confirmation -> HTTP 409 confirmation_required
        HttpResponse<String> unconfirmed = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/execute"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"blueprint_id\":\"demo_bp\",\"origin\":{\"x\":0,\"y\":64,\"z\":0}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, unconfirmed.statusCode());

        // With confirmation -> HTTP 200
        HttpResponse<String> confirmed = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/execute"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"blueprint_id\":\"demo_bp\",\"origin\":{\"x\":0,\"y\":64,\"z\":0},\"confirmation_id\":\"c9\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, confirmed.statusCode());
        assertEquals("bld-1", JsonParser.parseString(confirmed.body()).getAsJsonObject().get("build_id").getAsString());

        HttpResponse<String> cpResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/checkpoint"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, cpResp.statusCode());
        assertEquals(1, JsonParser.parseString(cpResp.body()).getAsJsonObject().get("count").getAsInt());

        HttpResponse<String> cpMissing = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/checkpoint?build_id=missing"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(404, cpMissing.statusCode());

        // Body validation checks
        HttpResponse<String> badPreview = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/build/preview"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"show\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badPreview.statusCode());
    }

    @Test
    void visionEndpointCapturesDegradesTimesOutAndCompletes46RouteParity() throws Exception {
        // Structured degradation (HTTP 200) when no vision client is connected
        HttpResponse<String> degraded = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/vision/capture_player_view"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, degraded.statusCode());
        JsonObject degradedJson = JsonParser.parseString(degraded.body()).getAsJsonObject();
        assertFalse(degradedJson.get("ok").getAsBoolean());
        assertFalse(degradedJson.get("captured").getAsBoolean());
        assertEquals("no_vision_capable_client", degradedJson.get("code").getAsString());

        // Successful capture
        HttpResponse<String> ok = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/vision/capture_player_view"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"player\":\"Alice\",\"format\":\"png\",\"reason\":\"inspect\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, ok.statusCode());
        JsonObject okJson = JsonParser.parseString(ok.body()).getAsJsonObject();
        assertTrue(okJson.get("ok").getAsBoolean());
        assertTrue(okJson.get("captured").getAsBoolean());
        assertEquals("png", okJson.get("format").getAsString());
        assertEquals("AQIDBA==", okJson.get("image_base64").getAsString());

        // Invalid format rejected with HTTP 400
        HttpResponse<String> badFormat = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/vision/capture_player_view"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"format\":\"webp\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badFormat.statusCode());

        // Timeout degrades cleanly to HTTP 200 capture_timeout
        HttpResponse<String> timedOut = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/vision/capture_player_view"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"player\":\"timeout_player\",\"timeout_ms\":1000}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, timedOut.statusCode());
        assertEquals("capture_timeout", JsonParser.parseString(timedOut.body()).getAsJsonObject().get("code").getAsString());

        // Full 46-route OpenAPI 1.0.0 parity check
        HttpResponse<String> openApi = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/openapi.yaml"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, openApi.statusCode());
        String yaml = openApi.body();
        assertTrue(yaml.contains("version: " + EXPECTED_VERSION));
        assertTrue(yaml.contains("player_view_shared"));

        List<String> expectedRoutes = List.of(
                "/health", "/openapi.yaml",
                "/session/join", "/session/leave", "/identity", "/autonomy",
                "/events/wait", "/chat/send", "/safety/request_confirmation",
                "/world/state", "/world/scan", "/world/spatial_summary", "/vision/capture_player_view",
                "/storage/search", "/container/inspect", "/container/transfer",
                "/action/move", "/action/follow", "/action/board_vehicle", "/action/teleport",
                "/action/mine", "/action/place", "/action/attack", "/action/drop", "/action/eat",
                "/action/craft", "/action/equip", "/action/unequip", "/action/interact",
                "/action/trade", "/action/cast_spell", "/action/stop",
                "/knowledge/recipes/search", "/knowledge/recipes/tree",
                "/knowledge/books/search", "/knowledge/blocks/palette",
                "/quests/chapters", "/quests/progress", "/quests/claim",
                "/build/blueprint/create", "/build/schematic/upload", "/build/schematic/list",
                "/build/bom", "/build/preview", "/build/execute", "/build/checkpoint",
                "/skills/save", "/skills/run", "/skills/list", "/skills/host_api", "/memory/world",
                "/adapters/list", "/adapters/call"
        );
        assertEquals(53, expectedRoutes.size());
        for (String route : expectedRoutes) {
            assertTrue(yaml.contains("  " + route + ":"), "Missing OpenAPI route: " + route);
        }
    }

    @Test
    void directActionEndpointsValidateAndRoutePlaceAttackDropEatAndMineCollectDrops() throws Exception {
        // /action/place validation + routing
        HttpResponse<String> placeBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/place"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, placeBad.statusCode());

        HttpResponse<String> placeOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/place"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:crafting_table\",\"near\":\"player\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, placeOk.statusCode());
        JsonObject placeJson = JsonParser.parseString(placeOk.body()).getAsJsonObject();
        assertEquals("place", placeJson.get("type").getAsString());
        assertEquals("player", placeJson.get("near").getAsString());
        assertTrue(placeJson.get("pull_from_storage").getAsBoolean());

        // /action/attack validation + routing
        HttpResponse<String> attackBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/attack"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, attackBad.statusCode());

        HttpResponse<String> attackBadMode = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/attack"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"entity_type\":\"minecraft:cow\",\"mode\":\"invalid\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, attackBadMode.statusCode());

        HttpResponse<String> attackOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/attack"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"entity_type\":\"minecraft:cow\",\"mode\":\"hit\",\"radius\":50.0}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, attackOk.statusCode());
        JsonObject attackJson = JsonParser.parseString(attackOk.body()).getAsJsonObject();
        assertEquals("attack", attackJson.get("type").getAsString());
        assertEquals("hit", attackJson.get("mode").getAsString());
        assertEquals(32.0, attackJson.get("radius").getAsDouble());

        // /action/drop validation + routing
        HttpResponse<String> dropBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, dropBad.statusCode());

        HttpResponse<String> dropOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:oak_planks\",\"count\":8,\"toward_player\":\"nearest\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, dropOk.statusCode());
        JsonObject dropJson = JsonParser.parseString(dropOk.body()).getAsJsonObject();
        assertEquals("dropped", dropJson.get("status").getAsString());
        assertEquals(8, dropJson.get("dropped_count").getAsInt());
        assertEquals(40, dropJson.get("pickup_delay_ticks").getAsInt());

        // /action/drop count <= 0 and pickup_delay_ticks bounds validation
        HttpResponse<String> dropCountZero = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:oak_planks\",\"count\":0}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, dropCountZero.statusCode());

        HttpResponse<String> dropCountNeg = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:oak_planks\",\"count\":-3}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, dropCountNeg.statusCode());

        HttpResponse<String> dropDelayLow = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:oak_planks\",\"pickup_delay_ticks\":-1}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, dropDelayLow.statusCode());

        HttpResponse<String> dropDelayHigh = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:oak_planks\",\"pickup_delay_ticks\":1201}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, dropDelayHigh.statusCode());

        // /action/drop targeted block + default/explicit pickup_delay_ticks forwarding
        HttpResponse<String> dropBlockDefault = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"ae2:certus_quartz_crystal\",\"count\":1,\"block\":{\"x\":10,\"y\":63,\"z\":-4}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, dropBlockDefault.statusCode());
        JsonObject dropBlockJson = JsonParser.parseString(dropBlockDefault.body()).getAsJsonObject();
        assertEquals(160, dropBlockJson.get("pickup_delay_ticks").getAsInt());
        assertTrue(dropBlockJson.get("deterministic").getAsBoolean());
        assertEquals(2.5, dropBlockJson.get("safe_standoff_distance").getAsDouble());
        assertEquals(10, dropBlockJson.getAsJsonObject("block").get("x").getAsInt());

        HttpResponse<String> dropTargetCustomDelay = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/drop"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"item_id\":\"minecraft:redstone\",\"count\":2,\"target\":{\"x\":1.5,\"y\":64.2,\"z\":2.5},\"pickup_delay_ticks\":200}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, dropTargetCustomDelay.statusCode());
        JsonObject dropTargetJson = JsonParser.parseString(dropTargetCustomDelay.body()).getAsJsonObject();
        assertEquals(200, dropTargetJson.get("pickup_delay_ticks").getAsInt());
        assertEquals(1.5, dropTargetJson.getAsJsonObject("target").get("x").getAsDouble());
        assertEquals(64.2, dropTargetJson.getAsJsonObject("target").get("y").getAsDouble());
        assertEquals(2.5, dropTargetJson.getAsJsonObject("target").get("z").getAsDouble());

        // /action/eat allows empty body (FoodSelector auto-pick) and validates slot range
        HttpResponse<String> eatBadSlot = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/eat"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"inventory_slot\":40}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, eatBadSlot.statusCode());

        HttpResponse<String> eatOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/eat"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, eatOk.statusCode());
        assertEquals("eat", JsonParser.parseString(eatOk.body()).getAsJsonObject().get("type").getAsString());

        // /action/mine defaults collect_drops=true and honors explicit false
        HttpResponse<String> mineDefault = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/mine"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":1,\"y\":64,\"z\":1}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, mineDefault.statusCode());
        assertTrue(JsonParser.parseString(mineDefault.body()).getAsJsonObject().get("collect_drops").getAsBoolean());

        HttpResponse<String> mineNoCollect = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/mine"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":1,\"y\":64,\"z\":1},\"collect_drops\":false}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, mineNoCollect.statusCode());
        assertFalse(JsonParser.parseString(mineNoCollect.body()).getAsJsonObject().get("collect_drops").getAsBoolean());

        // /action/mine ultimine fields and direction validation
        HttpResponse<String> mineUltimine = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/mine"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"target\":{\"x\":1,\"y\":64,\"z\":1},\"ultimine\":true,\"ultimine_shape\":\"small_tunnel\",\"face\":\"north\"}"
                        ))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, mineUltimine.statusCode());
        JsonObject mineUltJson = JsonParser.parseString(mineUltimine.body()).getAsJsonObject();
        assertTrue(mineUltJson.get("ultimine").getAsBoolean());
        assertEquals("small_tunnel", mineUltJson.get("ultimine_shape").getAsString());
        assertEquals("north", mineUltJson.get("direction").getAsString());

        HttpResponse<String> mineBadDir = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/mine"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"target\":{\"x\":1,\"y\":64,\"z\":1},\"ultimine\":true,\"direction\":\"diagonal\"}"
                        ))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, mineBadDir.statusCode());

        // /action/interact ultimine defaults collect_drops=true and ultimine_shape="shapeless"
        HttpResponse<String> interactUltimine = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/interact"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":2,\"y\":64,\"z\":2},\"ultimine\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, interactUltimine.statusCode());
        JsonObject interactUltJson = JsonParser.parseString(interactUltimine.body()).getAsJsonObject();
        assertTrue(interactUltJson.get("ultimine").getAsBoolean());
        assertEquals("shapeless", interactUltJson.get("ultimine_shape").getAsString());
        assertTrue(interactUltJson.get("collect_drops").getAsBoolean());

        // /action/interact non-ultimine defaults collect_drops=false
        HttpResponse<String> interactPlain = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/interact"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":2,\"y\":64,\"z\":2}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, interactPlain.statusCode());
        JsonObject interactPlainJson = JsonParser.parseString(interactPlain.body()).getAsJsonObject();
        assertFalse(interactPlainJson.get("ultimine").getAsBoolean());
        assertFalse(interactPlainJson.get("collect_drops").getAsBoolean());
    }

    @Test
    void sessionJoinIncludesSchemaFreshnessMetadata() throws Exception {
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/session/join"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, response.statusCode());
        JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();
        assertTrue(json.get("ok").getAsBoolean());
        assertEquals(server.openApiSchemaVersion(), json.get("schema_version").getAsString());
        assertEquals(EXPECTED_VERSION, json.get("schema_version").getAsString());
        assertEquals(server.openApiSchemaHash(), json.get("schema_hash").getAsString());
        assertEquals("/openapi.yaml", json.get("openapi_path").getAsString());
        assertEquals(BridgeInstructions.SERVER_INSTRUCTIONS, json.get("server_instructions").getAsString());
    }

    @Test
    void fineGrainedControlVerbsAndRescueRoutesValidateAndMapDead409() throws Exception {
        // /action/look valid + invalid + companion_dead -> 409
        HttpResponse<String> lookOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/look"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"target\":{\"x\":1,\"y\":64,\"z\":2}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, lookOk.statusCode());
        assertEquals("coordinates", JsonParser.parseString(lookOk.body()).getAsJsonObject().get("target_kind").getAsString());

        HttpResponse<String> lookEmpty = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/look"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, lookEmpty.statusCode());

        HttpResponse<String> lookDead = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/look"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"player\":\"dead-check\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, lookDead.statusCode());
        assertEquals("companion_dead", JsonParser.parseString(lookDead.body()).getAsJsonObject().get("code").getAsString());

        // /action/use_item valid + out-of-range hold_ticks
        HttpResponse<String> useOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/use_item"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"hand\":\"off\",\"hold_ticks\":20,\"release_on_complete\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, useOk.statusCode());
        assertEquals(20, JsonParser.parseString(useOk.body()).getAsJsonObject().get("hold_ticks").getAsInt());

        HttpResponse<String> useBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/use_item"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"hold_ticks\":250}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, useBad.statusCode());

        // /action/hotbar + /action/equip hotbar_slot
        HttpResponse<String> hotbarOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/hotbar"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"slot\":8}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, hotbarOk.statusCode());
        assertTrue(JsonParser.parseString(hotbarOk.body()).getAsJsonObject().get("empty").getAsBoolean());

        HttpResponse<String> hotbarBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/hotbar"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"slot\":9}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, hotbarBad.statusCode());

        HttpResponse<String> equipHotbar = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/equip"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"hotbar_slot\":3}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, equipHotbar.statusCode());
        assertEquals("hotbar_selected", JsonParser.parseString(equipHotbar.body()).getAsJsonObject().get("status").getAsString());

        // /action/sleep wake + start + bad radius
        HttpResponse<String> sleepWake = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/sleep"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"wake\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, sleepWake.statusCode());
        assertEquals("awake", JsonParser.parseString(sleepWake.body()).getAsJsonObject().get("status").getAsString());

        HttpResponse<String> sleepBadRadius = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/sleep"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"radius\":1}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, sleepBadRadius.statusCode());

        // /action/respawn rejects living companion with not_dead
        HttpResponse<String> respawnAlive = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/respawn"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, respawnAlive.statusCode());
        assertEquals("not_dead", JsonParser.parseString(respawnAlive.body()).getAsJsonObject().get("code").getAsString());

        // /action/rescue valid + invalid reason
        HttpResponse<String> rescueOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/rescue"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"reason\":\"stuck\",\"mode\":\"unstuck\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, rescueOk.statusCode());
        assertTrue(JsonParser.parseString(rescueOk.body()).getAsJsonObject().get("rescued").getAsBoolean());

        HttpResponse<String> rescueBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/rescue"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"reason\":\"lazy\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, rescueBad.statusCode());

        // /action/input jump + sneak/sprint precedence + empty rejection
        HttpResponse<String> inputJump = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/input"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"jump\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, inputJump.statusCode());
        assertEquals(1, JsonParser.parseString(inputJump.body()).getAsJsonObject().get("duration_ticks").getAsInt());

        HttpResponse<String> inputEmpty = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/input"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"jump\":false,\"sneak\":false}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, inputEmpty.statusCode());
    }

    @Test
    void m29ScanMultiblocksSpatialSummaryAndHostApiRoutesWork() throws Exception {
        // POST /world/scan with explicit include_multiblocks
        HttpResponse<String> scan = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/scan"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"radius\":12,\"block_filters\":[\"machines\",\"pipes_cables\",\"multiblocks\"],\"include_multiblocks\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, scan.statusCode());
        JsonObject scanJson = JsonParser.parseString(scan.body()).getAsJsonObject();
        assertTrue(scanJson.get("include_multiblocks").getAsBoolean());
        assertEquals(1, scanJson.getAsJsonArray("multiblocks").size());
        assertEquals("sps", scanJson.getAsJsonArray("multiblocks").get(0).getAsJsonObject().get("family").getAsString());

        // POST /world/scan auto-enables grouping when multiblocks filter is present
        HttpResponse<String> autoScan = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/scan"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"block_filters\":[\"multiblocks\"]}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, autoScan.statusCode());
        assertTrue(JsonParser.parseString(autoScan.body()).getAsJsonObject()
                .get("include_multiblocks").getAsBoolean());

        // POST /world/spatial_summary clamps radius and defaults include_multiblocks=true
        HttpResponse<String> spatial = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/spatial_summary"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"center\":{\"x\":10.5,\"y\":64.0,\"z\":-4.5},\"radius\":99}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, spatial.statusCode());
        JsonObject spatialJson = JsonParser.parseString(spatial.body()).getAsJsonObject();
        assertTrue(spatialJson.get("ok").getAsBoolean());
        assertEquals(16, spatialJson.get("radius").getAsInt());
        assertTrue(spatialJson.get("include_multiblocks").getAsBoolean());
        assertTrue(spatialJson.get("enclosed").getAsBoolean());

        HttpResponse<String> spatialNoMultiblocks = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/spatial_summary"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"include_multiblocks\":false}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, spatialNoMultiblocks.statusCode());
        assertFalse(JsonParser.parseString(spatialNoMultiblocks.body()).getAsJsonObject()
                .get("include_multiblocks").getAsBoolean());

        // GET /skills/host_api full catalog and filters
        HttpResponse<String> hostApi = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/host_api"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, hostApi.statusCode());
        JsonObject hostApiJson = JsonParser.parseString(hostApi.body()).getAsJsonObject();
        assertEquals("2.0", hostApiJson.get("api_version").getAsString());
        assertEquals(30, hostApiJson.get("method_count").getAsInt());
        assertEquals(30, hostApiJson.getAsJsonArray("methods").size());

        HttpResponse<String> filtered = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/host_api?category=world&method=spatial_summary"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, filtered.statusCode());
        JsonObject filteredJson = JsonParser.parseString(filtered.body()).getAsJsonObject();
        assertEquals(1, filteredJson.get("method_count").getAsInt());
        assertEquals("host.spatial_summary",
                filteredJson.getAsJsonArray("methods").get(0).getAsJsonObject().get("name").getAsString());

        HttpResponse<String> badCategory = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/skills/host_api?category=bogus"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, badCategory.statusCode());
    }

    @Test
    void everyBrainBridgeRouteIsDocumentedInOpenApiSchema() throws Exception {
        String source = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/dev/aurelia/bridge/BrainBridgeServer.java"),
                java.nio.charset.StandardCharsets.UTF_8
        );
        String openApi = java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/resources/openapi/aurelia-openapi.yaml"),
                java.nio.charset.StandardCharsets.UTF_8
        );
        String apiContract = java.nio.file.Files.readString(
                java.nio.file.Path.of("_shared/api-contract.md"),
                java.nio.charset.StandardCharsets.UTF_8
        );
        String gradleProps = java.nio.file.Files.readString(
                java.nio.file.Path.of("gradle.properties"),
                java.nio.charset.StandardCharsets.UTF_8
        );

        // 1. OpenAPI info.version must match gradle.properties mod_version
        java.util.regex.Matcher verMatcher = java.util.regex.Pattern.compile("(?m)^mod_version=(.+)$").matcher(gradleProps);
        assertTrue(verMatcher.find(), "Missing mod_version in gradle.properties");
        String modVersion = verMatcher.group(1).trim();
        assertEquals(modVersion, server.openApiSchemaVersion(),
                "aurelia-openapi.yaml info.version must match gradle.properties mod_version");

        // 2. Every BrainBridgeServer path must be documented in both aurelia-openapi.yaml and _shared/api-contract.md
        java.util.Set<String> routes = new java.util.TreeSet<>();
        routes.add("/health");
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("case\\s+\"(/[^\\\"]+)\"\\s*->").matcher(source);
        while (matcher.find()) {
            routes.add(matcher.group(1));
        }

        assertTrue(routes.size() >= 60, "Expected BrainBridgeServer to expose >= 60 paths, found " + routes.size());
        List<String> missingOpenApi = new ArrayList<>();
        List<String> missingContract = new ArrayList<>();
        for (String route : routes) {
            if (!openApi.contains("\n  " + route + ":") && !openApi.contains("\r\n  " + route + ":")) {
                missingOpenApi.add(route);
            }
            if (!apiContract.contains(" " + route)) {
                missingContract.add(route);
            }
        }
        assertTrue(missingOpenApi.isEmpty(), "Routes missing from aurelia-openapi.yaml: " + missingOpenApi);
        assertTrue(missingContract.isEmpty(), "Routes missing from _shared/api-contract.md: " + missingContract);

        // 3. Every operation in aurelia-openapi.yaml paths must declare an operationId
        int pathsStart = openApi.indexOf("\npaths:");
        int componentsStart = openApi.indexOf("\ncomponents:");
        assertTrue(pathsStart >= 0 && componentsStart > pathsStart, "Missing paths/components sections in aurelia-openapi.yaml");
        String pathsSection = openApi.substring(pathsStart, componentsStart);
        List<String> missingOpId = new ArrayList<>();
        String currentPath = null;
        String currentMethod = null;
        boolean hasOpId = true;
        for (String line : pathsSection.split("\\r?\\n")) {
            if (line.matches("^  /[^:]+:$")) {
                if (currentMethod != null && !hasOpId) {
                    missingOpId.add(currentMethod + " " + currentPath);
                }
                currentPath = line.trim().replace(":", "");
                currentMethod = null;
                hasOpId = true;
            } else if (line.matches("^    (get|post|patch|put|delete):$")) {
                if (currentMethod != null && !hasOpId) {
                    missingOpId.add(currentMethod + " " + currentPath);
                }
                currentMethod = line.trim().replace(":", "").toUpperCase(java.util.Locale.ROOT);
                hasOpId = false;
            } else if (line.matches("^      operationId:\\s+\\S+.*$")) {
                hasOpId = true;
            }
        }
        if (currentMethod != null && !hasOpId) {
            missingOpId.add(currentMethod + " " + currentPath);
        }
        assertTrue(missingOpId.isEmpty(), "OpenAPI operations missing operationId: " + missingOpId);
    }

    @Test
    void playerCommandRoutesValidateAndReturnStructuredPayloads() throws Exception {
        HttpResponse<String> cmdOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/command"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"command\":\"/spawn\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, cmdOk.statusCode());
        JsonObject cmdJson = JsonParser.parseString(cmdOk.body()).getAsJsonObject();
        assertTrue(cmdJson.get("ok").getAsBoolean());
        assertEquals("/spawn", cmdJson.get("command").getAsString());
        assertEquals(0, cmdJson.get("permission_level").getAsInt());

        HttpResponse<String> cmdEmpty = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/command"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"command\":\"/\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, cmdEmpty.statusCode());

        HttpResponse<String> cmdMultiline = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/command"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"command\":\"spawn\\nhelp\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, cmdMultiline.statusCode());

        HttpResponse<String> listOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/commands"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, listOk.statusCode());
        JsonObject listJson = JsonParser.parseString(listOk.body()).getAsJsonObject();
        assertTrue(listJson.get("ok").getAsBoolean());
        assertEquals(2, listJson.get("count").getAsInt());
    }

    @Test
    void m23InspectBlockClickButtonAndInteractHitOffsetRoutesWork() throws Exception {
        // POST /world/inspect_block defaults: include_nbt=false, include_container_data=true
        HttpResponse<String> inspectDefault = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/inspect_block"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":1,\"y\":64,\"z\":2}}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, inspectDefault.statusCode());
        JsonObject inspectJson = JsonParser.parseString(inspectDefault.body()).getAsJsonObject();
        assertTrue(inspectJson.get("ok").getAsBoolean());
        assertFalse(inspectJson.get("include_nbt").getAsBoolean());
        assertTrue(inspectJson.get("include_container_data").getAsBoolean());

        // POST /world/inspect_block with include_nbt=true
        HttpResponse<String> inspectNbt = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/inspect_block"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"x\":1,\"y\":64,\"z\":2,\"include_nbt\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, inspectNbt.statusCode());
        assertTrue(JsonParser.parseString(inspectNbt.body()).getAsJsonObject().get("include_nbt").getAsBoolean());

        // POST /world/inspect_block missing coordinates -> 400
        HttpResponse<String> inspectBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/inspect_block"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, inspectBad.statusCode());

        // POST /container/click_button valid & out-of-range
        HttpResponse<String> clickOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/click_button"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":3,\"y\":64,\"z\":4},\"button_id\":2}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, clickOk.statusCode());
        assertEquals(2, JsonParser.parseString(clickOk.body()).getAsJsonObject().get("button_id").getAsInt());

        HttpResponse<String> clickNeg = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/click_button"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":3,\"y\":64,\"z\":4},\"button_id\":-1}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, clickNeg.statusCode());

        HttpResponse<String> clickTooHigh = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/container/click_button"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":3,\"y\":64,\"z\":4},\"button_id\":1025}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, clickTooHigh.statusCode());

        // POST /action/interact with valid & invalid hit_offset
        HttpResponse<String> interactOffsetOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/interact"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"target\":{\"x\":4,\"y\":64,\"z\":4},\"face\":\"north\",\"hit_offset\":{\"x\":0.5,\"y\":0.5,\"z\":0.1}}"
                        ))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, interactOffsetOk.statusCode());
        JsonObject offsetObj = JsonParser.parseString(interactOffsetOk.body()).getAsJsonObject().getAsJsonObject("hit_offset");
        assertEquals(0.1, offsetObj.get("z").getAsDouble(), 1e-9);

        HttpResponse<String> interactOffsetBad = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/action/interact"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"target\":{\"x\":4,\"y\":64,\"z\":4},\"face\":\"north\",\"hit_offset\":{\"x\":1.5,\"y\":0.5,\"z\":0.5}}"
                        ))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, interactOffsetBad.statusCode());
    }

    @Test
    void m26DynamicModApiBridgeRoutesValidateAndWork() throws Exception {
        HttpResponse<String> inspectOk = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/inspect_block_api"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":1,\"y\":64,\"z\":2},\"include_menu\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, inspectOk.statusCode());
        JsonObject inspectJson = JsonParser.parseString(inspectOk.body()).getAsJsonObject();
        assertTrue(inspectJson.get("ok").getAsBoolean());
        assertTrue(inspectJson.get("include_menu").getAsBoolean());

        HttpResponse<String> invokeBadMethod = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/invoke_block_api"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":1,\"y\":64,\"z\":2},\"method\":\"  \"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, invokeBadMethod.statusCode());

        HttpResponse<String> invokeBadTarget = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/invoke_block_api"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":1,\"y\":64,\"z\":2},\"method\":\"setActive\",\"target\":\"entity\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, invokeBadTarget.statusCode());

        HttpResponse<String> invokePrompt = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/invoke_block_api"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":1,\"y\":64,\"z\":2},\"method\":\"setActive\",\"args\":[true]}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, invokePrompt.statusCode());
        JsonObject promptJson = JsonParser.parseString(invokePrompt.body()).getAsJsonObject();
        assertFalse(promptJson.get("ok").getAsBoolean());
        assertEquals("approval_required", promptJson.get("error").getAsString());
        assertEquals("ma1", promptJson.get("approval_id").getAsString());

        HttpResponse<String> invokeApproved = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/invoke_block_api"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"pos\":{\"x\":1,\"y\":64,\"z\":2},\"method\":\"setActive\",\"args\":[true],\"approval_id\":\"ma1\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, invokeApproved.statusCode());
        assertTrue(JsonParser.parseString(invokeApproved.body()).getAsJsonObject().get("ok").getAsBoolean());

        HttpResponse<String> approvals = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/mod_api/approvals"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, approvals.statusCode());
        assertTrue(JsonParser.parseString(approvals.body()).getAsJsonObject().get("ok").getAsBoolean());
    }

    @Test
    void m31StatusEndpointAndActivityTransitionsWork() throws Exception {
        HttpResponse<String> unauthorized = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"building\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, unauthorized.statusCode());

        HttpResponse<String> missingStatus = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, missingStatus.statusCode());

        String tooLong = "x".repeat(65);
        HttpResponse<String> tooLongResp = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"" + tooLong + "\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(400, tooLongResp.statusCode());

        HttpResponse<String> offline = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"building\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(409, offline.statusCode());
        assertEquals("companion_offline", JsonParser.parseString(offline.body()).getAsJsonObject().get("code").getAsString());

        state.setCompanionOnline(true);

        HttpResponse<String> set = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"building\",\"ttl_seconds\":999,\"clear_on_wait\":false}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, set.statusCode());
        JsonObject setJson = JsonParser.parseString(set.body()).getAsJsonObject();
        assertTrue(setJson.get("ok").getAsBoolean());
        assertEquals("building", setJson.get("status").getAsString());
        assertEquals("building", setJson.get("explicit_status").getAsString());
        assertEquals(120, setJson.get("ttl_seconds").getAsInt());
        assertFalse(setJson.get("clear_on_wait").getAsBoolean());

        HttpResponse<String> emptyWait = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=0&timeout=1"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, emptyWait.statusCode());
        assertEquals("building", state.brainActivityTracker().explicitStatus());

        HttpResponse<String> scan = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/world/scan"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"radius\":8}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, scan.statusCode());
        assertEquals("scanning...", state.brainActivityTracker().snapshot().inferredStatus());

        HttpResponse<String> clear = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"clear\":true}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, clear.statusCode());
        JsonObject clearJson = JsonParser.parseString(clear.body()).getAsJsonObject();
        assertTrue(clearJson.get("explicit_status").isJsonNull());
        assertEquals("scanning...", clearJson.get("status").getAsString());

        HttpResponse<String> idleClear = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/status"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .POST(HttpRequest.BodyPublishers.ofString("{\"status\":\"idle\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, idleClear.statusCode());
        assertTrue(JsonParser.parseString(idleClear.body()).getAsJsonObject().get("explicit_status").isJsonNull());

        eventQueue.publish("player_chat", Map.of("player", "Alice", "message", "hi"));
        HttpResponse<String> wakeWait = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=0&timeout=1"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, wakeWait.statusCode());
        assertEquals("thinking...", state.brainActivityTracker().snapshot().inferredStatus());

        HttpResponse<String> parkedWait = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/events/wait?since_id=999999&timeout=1"))
                        .header(BrainBridgeServer.API_KEY_HEADER, API_KEY)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, parkedWait.statusCode());
        assertNull(state.brainActivityTracker().snapshot().inferredStatus());

        String openApi = Files.readString(Path.of("src/main/resources/openapi/aurelia-openapi.yaml"));
        assertTrue(openApi.contains("operationId: updateCompanionStatus"));
        assertTrue(openApi.contains("StatusUpdateResponse:"));
        assertTrue(openApi.contains("player_item_transfer"));
        assertTrue(openApi.contains("enum: [UPGRADE, AUGMENT, FUEL, EXTRA, ENERGY, OUTPUT, INPUT, ARMOR, GENERAL]"));
        assertTrue(openApi.contains("slot_semantic:"));
        assertTrue(openApi.contains("inner_slot_class:"));
        assertTrue(openApi.contains("`install_upgrade`, `remove_upgrade`"));
        // Lean OpenAPI info.description replaces multi-milestone changelog wall
        assertTrue(openApi.contains("Operational brief:"));
        assertFalse(openApi.contains("Phase 1 session/identity/co-op"));
        assertTrue(openApi.contains("server_instructions:"));
        assertTrue(openApi.contains("chat_events:"));
        assertTrue(openApi.contains("suppressed_telemetry_count:"));
    }
}

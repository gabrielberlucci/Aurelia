package dev.aurelia.skills;

import com.google.gson.JsonElement;
import dev.aurelia.action.ActionRunner;
import dev.aurelia.action.CompanionAction;
import dev.aurelia.action.ContainerTransferAction;
import dev.aurelia.action.CraftAction;
import dev.aurelia.action.DropAction;
import dev.aurelia.action.EquipAction;
import dev.aurelia.action.InteractAction;
import dev.aurelia.action.MineAction;
import dev.aurelia.action.MoveAction;
import dev.aurelia.action.PlaceBlockAction;
import dev.aurelia.action.UnequipAction;
import dev.aurelia.action.UseItemAction;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.builder.BlueprintManager;
import dev.aurelia.knowledge.ModpackKnowledgeService;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.WorldScanner;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.modapi.ModApiBridge;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.BlockInspector;
import dev.aurelia.storage.ContainerInspector;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Live NeoForge 1.21.1 server-side implementation of {@link SkillHostBridge}, routing every
 * {@code host.*} call through Aurelia's existing services and enforcing {@link SafetyGuard}
 * (FTB Chunks claims, player-block container protection, and rare-item confirmation locks).
 */
public final class MinecraftSkillHostBridge implements SkillHostBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-skill-host");
    private static final int MAX_PROBE_ITEMS = 8;

    private final SyntheticPlayer companion;
    private final MinecraftServer server;
    private final SafetyGuard safetyGuard;
    private final LocomotionController locomotion;
    private final FlightHierarchy flightHierarchy;
    private final WorldMemoryStore worldMemoryStore;
    private final UnifiedStorageService unifiedStorageService;
    private final UpgradeUiProvider.Registry upgradeUiRegistry;
    private final AdapterRegistry adapterRegistry;
    private final ActionRunner actionRunner;
    private final EventQueue eventQueue;
    private final IntSupplier maxScanRadiusSupplier;
    private final BooleanSupplier destructiveDefaultSupplier;
    private final Consumer<String> chatSender;
    @Nullable
    private final BlueprintManager blueprintManager;
    @Nullable
    private final Supplier<ModpackKnowledgeService> knowledgeServiceSupplier;
    private final IntSupplier directBlueprintMaxBlocksSupplier;
    private final BooleanSupplier trustedModeSupplier;
    @Nullable
    private final ModApiBridge modApiBridge;

    public MinecraftSkillHostBridge(
            SyntheticPlayer companion,
            MinecraftServer server,
            SafetyGuard safetyGuard,
            LocomotionController locomotion,
            FlightHierarchy flightHierarchy,
            WorldMemoryStore worldMemoryStore,
            UnifiedStorageService unifiedStorageService,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            AdapterRegistry adapterRegistry,
            ActionRunner actionRunner,
            EventQueue eventQueue,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            Consumer<String> chatSender
    ) {
        this(
                companion, server, safetyGuard, locomotion, flightHierarchy,
                worldMemoryStore, unifiedStorageService, upgradeUiRegistry,
                adapterRegistry, actionRunner, eventQueue,
                maxScanRadiusSupplier, destructiveDefaultSupplier, chatSender,
                null, null, () -> 64, () -> false
        );
    }

    public MinecraftSkillHostBridge(
            SyntheticPlayer companion,
            MinecraftServer server,
            SafetyGuard safetyGuard,
            LocomotionController locomotion,
            FlightHierarchy flightHierarchy,
            WorldMemoryStore worldMemoryStore,
            UnifiedStorageService unifiedStorageService,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            AdapterRegistry adapterRegistry,
            ActionRunner actionRunner,
            EventQueue eventQueue,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            Consumer<String> chatSender,
            @Nullable BlueprintManager blueprintManager,
            @Nullable Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            @Nullable IntSupplier directBlueprintMaxBlocksSupplier,
            @Nullable BooleanSupplier trustedModeSupplier
    ) {
        this(
                companion, server, safetyGuard, locomotion, flightHierarchy,
                worldMemoryStore, unifiedStorageService, upgradeUiRegistry,
                adapterRegistry, actionRunner, eventQueue,
                maxScanRadiusSupplier, destructiveDefaultSupplier, chatSender,
                blueprintManager, knowledgeServiceSupplier,
                directBlueprintMaxBlocksSupplier, trustedModeSupplier, null
        );
    }

    public MinecraftSkillHostBridge(
            SyntheticPlayer companion,
            MinecraftServer server,
            SafetyGuard safetyGuard,
            LocomotionController locomotion,
            FlightHierarchy flightHierarchy,
            WorldMemoryStore worldMemoryStore,
            UnifiedStorageService unifiedStorageService,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            AdapterRegistry adapterRegistry,
            ActionRunner actionRunner,
            EventQueue eventQueue,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            Consumer<String> chatSender,
            @Nullable BlueprintManager blueprintManager,
            @Nullable Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            @Nullable IntSupplier directBlueprintMaxBlocksSupplier,
            @Nullable BooleanSupplier trustedModeSupplier,
            @Nullable ModApiBridge modApiBridge
    ) {
        this.companion = Objects.requireNonNull(companion, "companion");
        this.server = Objects.requireNonNull(server, "server");
        this.safetyGuard = Objects.requireNonNull(safetyGuard, "safetyGuard");
        this.locomotion = Objects.requireNonNull(locomotion, "locomotion");
        this.flightHierarchy = Objects.requireNonNull(flightHierarchy, "flightHierarchy");
        this.worldMemoryStore = Objects.requireNonNull(worldMemoryStore, "worldMemoryStore");
        this.unifiedStorageService = Objects.requireNonNull(unifiedStorageService, "unifiedStorageService");
        this.upgradeUiRegistry = Objects.requireNonNull(upgradeUiRegistry, "upgradeUiRegistry");
        this.adapterRegistry = Objects.requireNonNull(adapterRegistry, "adapterRegistry");
        this.actionRunner = Objects.requireNonNull(actionRunner, "actionRunner");
        this.eventQueue = Objects.requireNonNull(eventQueue, "eventQueue");
        this.maxScanRadiusSupplier = Objects.requireNonNull(maxScanRadiusSupplier, "maxScanRadiusSupplier");
        this.destructiveDefaultSupplier = Objects.requireNonNull(destructiveDefaultSupplier, "destructiveDefaultSupplier");
        this.chatSender = Objects.requireNonNull(chatSender, "chatSender");
        this.blueprintManager = blueprintManager;
        this.knowledgeServiceSupplier = knowledgeServiceSupplier;
        this.directBlueprintMaxBlocksSupplier = directBlueprintMaxBlocksSupplier != null ? directBlueprintMaxBlocksSupplier : () -> 64;
        this.trustedModeSupplier = trustedModeSupplier != null ? trustedModeSupplier : () -> false;
        this.modApiBridge = modApiBridge;
    }

    @Override
    public void log(String level, String message) {
        switch (level == null ? "info" : level.toLowerCase(Locale.ROOT)) {
            case "warn", "warning" -> LOGGER.warn("[Skill] {}", message);
            case "error" -> LOGGER.error("[Skill] {}", message);
            case "debug" -> LOGGER.debug("[Skill] {}", message);
            default -> LOGGER.info("[Skill] {}", message);
        }
    }

    @Override
    public boolean chat(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        chatSender.accept(message);
        return true;
    }

    @Override
    public int inventoryCount(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return 0;
        }
        String norm = normalizeItemId(itemId);
        int total = 0;
        for (int i = 0; i < companion.getInventory().items.size(); i++) {
            ItemStack stack = companion.getInventory().items.get(i);
            if (!stack.isEmpty() && BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().equals(norm)) {
                total += stack.getCount();
            }
        }
        ItemStack offhand = companion.getOffhandItem();
        if (!offhand.isEmpty() && BuiltInRegistries.ITEM.getKey(offhand.getItem()).toString().equals(norm)) {
            total += offhand.getCount();
        }
        // Include integrated backpacks via UnifiedStorageService
        UnifiedStorageService.SearchResponse bp = unifiedStorageService.search(
                companion,
                new UnifiedStorageService.SearchRequest(norm, null, null, List.of(UnifiedStorageService.TIER_BACKPACK), 50)
        );
        for (UnifiedStorageService.SearchMatchEntry m : bp.matches()) {
            if (norm.equals(m.itemId())) {
                total += m.count();
            }
        }
        return total;
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> storageSearch(String query) {
        UnifiedStorageService.SearchResponse response = unifiedStorageService.search(
                companion,
                new UnifiedStorageService.SearchRequest(query == null ? "" : query, null, null, List.of(), 50)
        );
        Map<String, Object> mapped = UnifiedStorageService.toResponseMap(response);
        if (mapped.get("matches") instanceof List<?> matches) {
            List<Map<String, Object>> out = new ArrayList<>(matches.size());
            for (Object item : matches) {
                if (item instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
            return out;
        }
        return List.of();
    }

    @Override
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> findBlocks(String blockId, int radius) {
        int effectiveRadius = Math.clamp(radius, 1, Math.min(LuaSandboxEngine.MAX_FIND_BLOCKS_RADIUS, maxScanRadiusSupplier.getAsInt()));
        List<String> filters = (blockId == null || blockId.isBlank()) ? List.of() : List.of(blockId);
        Map<String, Object> scanned = WorldScanner.scan(
                companion, null, effectiveRadius, effectiveRadius, filters, false, worldMemoryStore
        );
        List<Map<String, Object>> out = new ArrayList<>();
        if (scanned.get("blocks") instanceof List<?> blocks) {
            for (Object obj : blocks) {
                if (obj instanceof Map<?, ?> m) {
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("x", m.get("x"));
                    entry.put("y", m.get("y"));
                    entry.put("z", m.get("z"));
                    Object idVal = m.containsKey("id") ? m.get("id") : m.get("block_id");
                    entry.put("id", idVal);
                    out.add(entry);
                }
            }
        }
        return out;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> containerInspect(int x, int y, int z, List<String> probeItems) {
        String dim = companion.serverLevel().dimension().location().toString();
        List<String> probes = probeItems != null && !probeItems.isEmpty()
                ? probeItems.subList(0, Math.min(probeItems.size(), MAX_PROBE_ITEMS))
                : List.of();

        String firstProbe = probes.isEmpty() ? null : probes.get(0);
        BridgeState.ContainerInspectRequest req = new BridgeState.ContainerInspectRequest(
                new BridgeState.BlockPosInput(x, y, z),
                dim,
                firstProbe,
                null,
                false, // never hijack ActionRunner from inside a skill
                false,
                null,
                null
        );
        Map<String, Object> base = ContainerInspector.inspect(
                companion, req, safetyGuard, worldMemoryStore, upgradeUiRegistry, actionRunner
        );
        if (!Boolean.TRUE.equals(base.get("ok"))) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("ok", false);
            err.put("container_type", "unknown");
            err.put("pos", Map.of("x", x, "y", y, "z", z));
            err.put("slots", List.of());
            err.put("error", base.getOrDefault("code", "inspect_failed"));
            err.put("reason", base.getOrDefault("message", "Container inspection failed"));
            return err;
        }

        // Accumulate multi-item probe results per container slot index
        Map<Integer, Set<String>> acceptedBySlot = new LinkedHashMap<>();
        if (firstProbe != null) {
            collectProbeAcceptance(base, firstProbe, acceptedBySlot);
            for (int p = 1; p < probes.size(); p++) {
                String probeId = probes.get(p);
                BridgeState.ContainerInspectRequest extraReq = new BridgeState.ContainerInspectRequest(
                        new BridgeState.BlockPosInput(x, y, z),
                        dim, probeId, null, false, false, null, null
                );
                Map<String, Object> extraRes = ContainerInspector.inspect(
                        companion, extraReq, safetyGuard, worldMemoryStore, upgradeUiRegistry, actionRunner
                );
                if (Boolean.TRUE.equals(extraRes.get("ok"))) {
                    collectProbeAcceptance(extraRes, probeId, acceptedBySlot);
                }
            }
        }

        List<Map<String, Object>> luaSlots = new ArrayList<>();
        if (base.get("slots") instanceof List<?> rawSlots) {
            for (Object obj : rawSlots) {
                if (!(obj instanceof Map<?, ?> m)) {
                    continue;
                }
                if (Boolean.TRUE.equals(m.get("is_player_inventory"))) {
                    continue;
                }
                int idx = m.get("index") instanceof Number n ? n.intValue() : luaSlots.size();
                String role = m.get("role") instanceof String r ? r.toLowerCase(Locale.ROOT) : "general";
                int maxStack = m.get("max_stack_size") instanceof Number n ? Math.max(1, n.intValue()) : 64;

                String itemId = null;
                String displayName = null;
                int count = 0;
                Map<?, ?> itemComponents = null;
                if (m.get("item") instanceof Map<?, ?> itemMap) {
                    if (itemMap.get("id") instanceof String id && !id.isBlank()) {
                        itemId = id;
                    }
                    if (itemMap.get("display_name") instanceof String dn && !dn.isBlank()) {
                        displayName = dn;
                    }
                    if (itemMap.get("count") instanceof Number c) {
                        count = Math.max(0, c.intValue());
                    }
                    if (itemMap.get("components") instanceof Map<?, ?> comps && !comps.isEmpty()) {
                        itemComponents = comps;
                    }
                }
                boolean empty = itemId == null || count <= 0;

                String mayPlaceMode;
                List<String> mayPlace;
                if ("output".equals(role)) {
                    mayPlaceMode = "read_only";
                    mayPlace = List.of();
                } else if (!probes.isEmpty()) {
                    Set<String> accepted = acceptedBySlot.getOrDefault(idx, Set.of());
                    if (accepted.isEmpty()) {
                        mayPlaceMode = "read_only";
                        mayPlace = List.of();
                    } else {
                        mayPlaceMode = "allow_list";
                        mayPlace = List.copyOf(accepted);
                    }
                } else if ("fuel".equals(role)) {
                    mayPlaceMode = "allow_list";
                    mayPlace = List.of("#minecraft:coals", "minecraft:coal", "minecraft:charcoal", "minecraft:blaze_rod", "minecraft:lava_bucket");
                } else if ("upgrade".equals(role) || "augment".equals(role)) {
                    mayPlaceMode = "allow_list";
                    mayPlace = List.of("upgrade");
                } else {
                    mayPlaceMode = "unrestricted";
                    mayPlace = List.of("*");
                }

                Map<String, Object> slotOut = new LinkedHashMap<>();
                slotOut.put("index", idx);
                slotOut.put("empty", empty);
                slotOut.put("item_id", empty ? null : itemId);
                slotOut.put("display_name", empty ? null : displayName);
                slotOut.put("count", empty ? 0 : count);
                slotOut.put("max_stack", maxStack);
                slotOut.put("role", role);
                if (itemComponents != null) {
                    slotOut.put("components", itemComponents);
                }
                if (m.get("slot_semantic") instanceof String sem && !sem.isBlank()) {
                    slotOut.put("slot_semantic", sem);
                }
                if (m.get("inner_slot_class") instanceof String inner && !inner.isBlank()) {
                    slotOut.put("inner_slot_class", inner);
                }
                slotOut.put("may_place_mode", mayPlaceMode);
                slotOut.put("may_place", mayPlace);
                luaSlots.add(slotOut);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("container_type", base.getOrDefault("block_id", "unknown"));
        out.put("pos", Map.of("x", x, "y", y, "z", z));
        out.put("slots", luaSlots);
        return out;
    }

    @Override
    public Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params) {
        return adapterRegistry.callAdapter(adapterId, action, params, companion, server).toResponseMap();
    }

    @Override
    public JsonElement stateGet(String skillId, String key) {
        return worldMemoryStore.getSkillState(skillId, key).orElse(null);
    }

    @Override
    public void stateSet(String skillId, String key, JsonElement value) {
        worldMemoryStore.setSkillState(skillId, key, value);
    }

    @Override
    public PendingHostOperation startMoveTo(double x, double y, double z) {
        MoveAction move = new MoveAction(
                "skill-move",
                new Vec3(x, y, z),
                2.5,
                destructiveDefaultSupplier.getAsBoolean(),
                true,
                true,
                null
        );
        return new ActionBackedOperation(move, false);
    }

    @Override
    public PendingHostOperation startContainerTransfer(TransferSpec spec) {
        String dim = companion.serverLevel().dimension().location().toString();
        if (spec.fromPos().isInventory() && !spec.toPos().isInventory()) {
            // Deposit: inventory -> container
            BridgeState.ContainerTransferRequest req = new BridgeState.ContainerTransferRequest(
                    new BridgeState.BlockPosInput(spec.toPos().x(), spec.toPos().y(), spec.toPos().z()),
                    dim,
                    "deposit",
                    spec.itemId(),
                    spec.fromSlot(),
                    spec.toSlot(),
                    spec.maxCount(),
                    null,
                    null
            );
            return new SingleTransferOperation(req, false);
        }

        if (!spec.fromPos().isInventory() && spec.toPos().isInventory()) {
            // Withdraw: container -> inventory (enforce player-placed container protection when trust is off)
            SafetyGuard.SafetyDecision guardDecision = checkProtectedContainerWithdraw(spec.fromPos(), dim);
            if (!guardDecision.allowed()) {
                return immediateError(guardDecision.code(), guardDecision.reason(), spec.maxCount());
            }
            BridgeState.ContainerTransferRequest req = new BridgeState.ContainerTransferRequest(
                    new BridgeState.BlockPosInput(spec.fromPos().x(), spec.fromPos().y(), spec.fromPos().z()),
                    dim,
                    "withdraw",
                    spec.itemId(),
                    spec.fromSlot(),
                    spec.toSlot(),
                    spec.maxCount(),
                    null,
                    null
            );
            return new SingleTransferOperation(req, true);
        }

        // Container -> Container (2-phase withdraw then deposit)
        SafetyGuard.SafetyDecision guardDecision = checkProtectedContainerWithdraw(spec.fromPos(), dim);
        if (!guardDecision.allowed()) {
            return immediateError(guardDecision.code(), guardDecision.reason(), spec.maxCount());
        }
        return new TwoPhaseContainerTransferOperation(spec, dim);
    }

    @Override
    public PendingHostOperation startCraft(String itemId, int count) {
        BridgeState.CraftActionRequest req = new BridgeState.CraftActionRequest(
                "crafting",
                null,
                null,
                itemId,
                null,
                Math.max(1, count),
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                true
        );
        CraftAction craft = new CraftAction("skill-craft", req, unifiedStorageService);
        return new ActionBackedOperation(craft, true);
    }

    @Override
    public Map<String, Object> collectEnvironmentDiagnostics(@Nullable Map<String, Object> lastInspectedContainer) {
        return SkillDiagnosticCollector.collect(companion, lastInspectedContainer);
    }

    // --- Host API v2 synchronous methods ---

    @Override
    public Map<String, Object> inspectBlock(
            int x,
            int y,
            int z,
            @Nullable String dimension,
            boolean includeNbt,
            boolean includeContainerData
    ) {
        BridgeState.BlockInspectRequest req = new BridgeState.BlockInspectRequest(
                new BridgeState.BlockPosInput(x, y, z),
                dimension,
                includeNbt,
                includeContainerData
        );
        Map<String, Object> raw = BlockInspector.inspect(companion, req);
        return normalizeErrorKey(raw, "code", "inspect_block_failed");
    }

    @Override
    public Map<String, Object> clickMenuButton(
            int x,
            int y,
            int z,
            @Nullable String dimension,
            int buttonId,
            @Nullable String confirmationId
    ) {
        BridgeState.ContainerClickButtonRequest req = new BridgeState.ContainerClickButtonRequest(
                new BridgeState.BlockPosInput(x, y, z),
                dimension,
                buttonId,
                confirmationId
        );
        Map<String, Object> raw = ContainerInspector.clickMenuButton(companion, req, safetyGuard);
        return normalizeErrorKey(raw, "code", "click_menu_button_failed");
    }

    @Override
    public Map<String, Object> selectSlot(int slot) {
        try {
            return EquipAction.selectHotbarSlot(companion, slot);
        } catch (IllegalArgumentException e) {
            return Map.of("ok", false, "error", "invalid_slot", "reason", e.getMessage());
        }
    }

    @Override
    public Map<String, Object> dropItem(DropSpec spec) {
        try {
            BridgeState.DropActionRequest req = new BridgeState.DropActionRequest(
                    spec.itemId(),
                    spec.inventorySlot(),
                    spec.count(),
                    spec.dropAll(),
                    spec.towardPlayer(),
                    spec.confirmationId(),
                    spec.target() != null ? new BridgeState.Vec3Input(spec.target().x(), spec.target().y(), spec.target().z()) : null,
                    spec.block() != null ? new BridgeState.BlockPosInput(spec.block().x(), spec.block().y(), spec.block().z()) : null,
                    spec.pickupDelayTicks()
            );
            Map<String, Object> raw = DropAction.execute(companion, req, safetyGuard);
            return normalizeErrorKey(raw, "status", "drop_item_failed");
        } catch (IllegalArgumentException e) {
            return Map.of("ok", false, "error", "invalid_argument", "reason", e.getMessage());
        }
    }

    @Override
    public Map<String, Object> equip(EquipSpec spec) {
        try {
            BridgeState.EquipActionRequest req = new BridgeState.EquipActionRequest(
                    spec.preset(),
                    spec.itemId(),
                    spec.inventorySlot(),
                    spec.targetSlot(),
                    spec.hotbarSlot()
            );
            Map<String, Object> raw = EquipAction.execute(companion, req, adapterRegistry);
            return normalizeErrorKey(raw, "status", "equip_failed");
        } catch (IllegalArgumentException e) {
            return Map.of("ok", false, "error", "invalid_argument", "reason", e.getMessage());
        }
    }

    @Override
    public Map<String, Object> unequip(UnequipSpec spec) {
        try {
            BridgeState.UnequipActionRequest req = new BridgeState.UnequipActionRequest(
                    spec.slot(),
                    spec.slotIndex(),
                    spec.drop(),
                    spec.confirmationId()
            );
            Map<String, Object> raw = UnequipAction.execute(companion, req, adapterRegistry, safetyGuard);
            return normalizeErrorKey(raw, "status", "unequip_failed");
        } catch (IllegalArgumentException e) {
            return Map.of("ok", false, "error", "invalid_argument", "reason", e.getMessage());
        }
    }

    @Override
    public Map<String, Object> knowledgeRecipe(String itemId, @Nullable String recipeType, int limit) {
        ModpackKnowledgeService ks = knowledgeServiceSupplier != null ? knowledgeServiceSupplier.get() : null;
        if (ks == null) {
            return Map.of(
                    "ok", false,
                    "indexed", false,
                    "count", 0,
                    "recipes", List.of(),
                    "error", "knowledge_unavailable"
            );
        }
        int clampedLimit = Math.clamp(limit, LuaSandboxEngine.MIN_RECIPE_LIMIT, LuaSandboxEngine.MAX_RECIPE_LIMIT);
        Map<String, Object> raw = ks.searchRecipesForSkill(itemId.trim().toLowerCase(Locale.ROOT), recipeType, clampedLimit);
        Object status = raw.getOrDefault("index_status", raw.get("status"));
        boolean indexed = "ready".equals(status);
        List<?> recipes = raw.get("recipes") instanceof List<?> l ? l : List.of();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("indexed", indexed);
        out.put("status", status != null ? status : "unknown");
        out.put("count", recipes.size());
        out.put("total_matches", raw.getOrDefault("total_matches", recipes.size()));
        out.put("truncated", raw.getOrDefault("truncated", false));
        out.put("match_mode", raw.getOrDefault("match_mode", "output"));
        out.put("recipes", recipes);
        return out;
    }

    @Override
    public Map<String, Object> inspectBlockApi(
            int x,
            int y,
            int z,
            @Nullable String dimension,
            boolean includeMenu
    ) {
        if (modApiBridge == null) {
            return Map.of("ok", false, "error", "inspect_block_api_unavailable");
        }
        return modApiBridge.inspectBlockApi(
                companion,
                new BridgeState.BlockApiInspectRequest(new BridgeState.BlockPosInput(x, y, z), dimension, includeMenu)
        );
    }

    @Override
    public Map<String, Object> invokeBlockApi(
            int x,
            int y,
            int z,
            String method,
            List<Object> args,
            @Nullable String hopPath,
            List<String> paramTypes,
            @Nullable String target,
            @Nullable String dimension,
            @Nullable String approvalId,
            @Nullable String confirmationId
    ) {
        if (modApiBridge == null) {
            return Map.of("ok", false, "error", "invoke_block_api_unavailable");
        }
        return modApiBridge.invokeBlockApi(
                companion,
                new BridgeState.BlockApiInvokeRequest(
                        new BridgeState.BlockPosInput(x, y, z),
                        dimension,
                        hopPath,
                        method,
                        args != null ? args : List.of(),
                        paramTypes != null ? paramTypes : List.of(),
                        target,
                        approvalId,
                        confirmationId
                )
        );
    }

    // --- Host API v2 yielding multi-tick operations ---

    @Override
    public PendingHostOperation startPlaceBlock(PlaceSpec spec) {
        BlockPos explicitPos = spec.pos() != null
                ? new BlockPos(spec.pos().x(), spec.pos().y(), spec.pos().z())
                : null;
        PlaceBlockAction action = new PlaceBlockAction(
                "skill-place",
                spec.itemId(),
                explicitPos,
                spec.near(),
                spec.player(),
                spec.face(),
                spec.pullFromStorage(),
                spec.confirmationId(),
                unifiedStorageService
        );
        return new ActionBackedOperation(action, false);
    }

    @Override
    public PendingHostOperation startMineBlock(MineSpec spec) {
        List<BlockPos> positions = new ArrayList<>(spec.targets().size());
        for (BlockPos3 p : spec.targets()) {
            positions.add(new BlockPos(p.x(), p.y(), p.z()));
        }
        Direction direction = spec.direction() != null ? Direction.byName(spec.direction().toLowerCase(Locale.ROOT)) : null;
        MineAction action = new MineAction(
                "skill-mine",
                positions,
                spec.requireTool(),
                spec.collectDrops(),
                spec.confirmationId(),
                spec.ultimine(),
                spec.ultimineShape(),
                direction,
                adapterRegistry
        );
        return new ActionBackedOperation(action, false);
    }

    @Override
    public PendingHostOperation startInteractBlock(InteractSpec spec) {
        BlockPos blockPos = spec.block() != null
                ? new BlockPos(spec.block().x(), spec.block().y(), spec.block().z())
                : null;
        Direction face = spec.face() != null ? Direction.byName(spec.face().toLowerCase(Locale.ROOT)) : Direction.UP;
        if (face == null) {
            face = Direction.UP;
        }
        InteractionHand hand = "off".equalsIgnoreCase(spec.hand()) ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        BridgeState.Vec3Input hitOffset = spec.hitOffset() != null
                ? new BridgeState.Vec3Input(spec.hitOffset().x(), spec.hitOffset().y(), spec.hitOffset().z())
                : null;
        InteractAction action = new InteractAction(
                "skill-interact",
                blockPos,
                face,
                spec.entityId(),
                hand,
                spec.sneak(),
                spec.confirmationId(),
                spec.ultimine(),
                spec.ultimineShape(),
                spec.collectDrops(),
                adapterRegistry,
                hitOffset
        );
        return new ActionBackedOperation(action, false);
    }

    @Override
    public PendingHostOperation startUseItem(UseItemSpec spec) {
        BridgeState.Vec3Input lookAt = spec.lookAt() != null
                ? new BridgeState.Vec3Input(spec.lookAt().x(), spec.lookAt().y(), spec.lookAt().z())
                : null;
        UseItemAction action = new UseItemAction(
                "skill-use-item",
                spec.hand(),
                spec.holdTicks(),
                spec.releaseOnComplete(),
                lookAt,
                spec.entityId(),
                spec.confirmationId()
        );
        return new ActionBackedOperation(action, false);
    }

    @Override
    public Map<String, Object> spatialSummary(
            @Nullable Vec3d center,
            int radius,
            boolean includeMultiblocks
    ) {
        Vec3 requested = center != null ? new Vec3(center.x(), center.y(), center.z()) : null;
        return WorldScanner.spatialSummary(companion, requested, radius, includeMultiblocks);
    }

    @Override
    public PendingHostOperation startBuildBlueprint(BuildBlueprintSpec spec) {
        if (blueprintManager == null) {
            return immediateResultOperation(Map.of(
                    "ok", false,
                    "error", "builder_unavailable",
                    "reason", "BlueprintManager is not available"
            ));
        }
        BlueprintManager.SkillBuildPrepResult prep = blueprintManager.prepareSkillBuild(
                companion,
                spec,
                directBlueprintMaxBlocksSupplier.getAsInt(),
                trustedModeSupplier.getAsBoolean()
        );
        if (prep.immediateResult() != null) {
            return immediateResultOperation(prep.immediateResult());
        }
        return new ActionBackedOperation(prep.action(), false);
    }

    private static PendingHostOperation immediateResultOperation(Map<String, Object> res) {
        return new PendingHostOperation() {
            @Override
            public Map<String, Object> tryCompleteImmediately() {
                return res;
            }

            @Override
            public OperationTickResult tick() {
                return OperationTickResult.completed(res);
            }
        };
    }

    private static Map<String, Object> normalizeErrorKey(@Nullable Map<String, Object> raw, String fallbackKey, String defaultCode) {
        if (raw == null) {
            return Map.of("ok", false, "error", defaultCode);
        }
        if (!Boolean.TRUE.equals(raw.get("ok")) && !raw.containsKey("error")) {
            Map<String, Object> copy = new LinkedHashMap<>(raw);
            Object fallback = raw.get(fallbackKey);
            copy.put("error", fallback != null ? String.valueOf(fallback) : defaultCode);
            return copy;
        }
        return raw;
    }

    private CompanionAction.ActionContext actionContext() {
        return new CompanionAction.ActionContext(companion, server, safetyGuard, locomotion, flightHierarchy);
    }

    private SafetyGuard.SafetyDecision checkProtectedContainerWithdraw(TransferEndpoint pos, String dim) {
        ServerLevel level = companion.serverLevel();
        BlockPos bp = new BlockPos(pos.x(), pos.y(), pos.z());
        if (!level.isLoaded(bp)) {
            return SafetyGuard.SafetyDecision.allow("allowed", "unloaded");
        }
        BlockState state = level.getBlockState(bp);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        // BlockOperation.PLACE enforces foreign FTB Chunks claims AND player-placed block protection
        // without blocking world-generated or command-placed containers.
        return safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.PLACE,
                dim,
                pos.x(),
                pos.y(),
                pos.z(),
                blockId,
                level.getBlockEntity(bp) != null,
                null
        );
    }

    private static PendingHostOperation immediateError(String code, String reason, int requested) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", false);
        res.put("moved", 0);
        res.put("requested", Math.max(1, requested));
        res.put("partial", false);
        res.put("error", code);
        res.put("reason", reason);
        return new PendingHostOperation() {
            @Override
            public Map<String, Object> tryCompleteImmediately() {
                return res;
            }

            @Override
            public OperationTickResult tick() {
                return OperationTickResult.completed(res);
            }
        };
    }

    private static void collectProbeAcceptance(
            Map<String, Object> inspectRes,
            String probeItem,
            Map<Integer, Set<String>> acceptedBySlot
    ) {
        if (!(inspectRes.get("slots") instanceof List<?> slots)) {
            return;
        }
        for (Object obj : slots) {
            if (!(obj instanceof Map<?, ?> m)) {
                continue;
            }
            if (Boolean.TRUE.equals(m.get("is_player_inventory"))) {
                continue;
            }
            if (Boolean.TRUE.equals(m.get("may_place")) && m.get("index") instanceof Number idx) {
                acceptedBySlot.computeIfAbsent(idx.intValue(), k -> new LinkedHashSet<>()).add(probeItem);
            }
        }
    }

    private static String normalizeItemId(String raw) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    // --- Sub-action wrappers that tick directly without replacing SkillRunAction in ActionRunner ---

    private final class ActionBackedOperation implements PendingHostOperation {
        private final CompanionAction action;
        private final boolean craftResultFormat;

        ActionBackedOperation(CompanionAction action, boolean craftResultFormat) {
            this.action = action;
            this.craftResultFormat = craftResultFormat;
        }

        @Override
        public OperationTickResult tick() {
            CompanionAction.ActionTickResult res = action.tick(actionContext());
            return switch (res.state()) {
                case RUNNING -> OperationTickResult.running();
                case COMPLETED -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("ok", true);
                    if (res.details() != null) {
                        out.putAll(res.details());
                    }
                    if (craftResultFormat && !out.containsKey("crafted")) {
                        out.put("crafted", out.getOrDefault("crafted_count", 1));
                    }
                    yield OperationTickResult.completed(out);
                }
                case FAILED -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    if (res.details() != null) {
                        out.putAll(res.details());
                    }
                    Object detailError = out.get("error");
                    Object detailReason = out.get("reason");
                    out.put("ok", false);
                    out.put("error", res.errorCode() != null
                            ? res.errorCode()
                            : (detailError != null ? String.valueOf(detailError) : "action_failed"));
                    out.put("reason", res.message() != null
                            ? res.message()
                            : (detailReason != null ? String.valueOf(detailReason) : "Action failed"));
                    if (craftResultFormat && !out.containsKey("crafted")) {
                        out.put("crafted", 0);
                    }
                    yield OperationTickResult.completed(out);
                }
            };
        }

        @Override
        public void cancel() {
            action.onCancel(actionContext());
        }
    }

    private final class SingleTransferOperation implements PendingHostOperation {
        private final BridgeState.ContainerTransferRequest request;
        private final boolean checkProtectedWithdraw;
        private ContainerTransferAction asyncAction;

        SingleTransferOperation(BridgeState.ContainerTransferRequest request, boolean checkProtectedWithdraw) {
            this.request = request;
            this.checkProtectedWithdraw = checkProtectedWithdraw;
        }

        @Override
        public Map<String, Object> tryCompleteImmediately() {
            Map<String, Object> immediate = ContainerTransferAction.tryExecuteImmediate(
                    companion, request, safetyGuard, worldMemoryStore, eventQueue
            );
            return immediate != null ? toLuaTransferMap(immediate) : null;
        }

        @Override
        public OperationTickResult tick() {
            if (checkProtectedWithdraw) {
                SafetyGuard.SafetyDecision guard = checkProtectedContainerWithdraw(
                        TransferEndpoint.block(request.pos().x(), request.pos().y(), request.pos().z()),
                        request.dimension()
                );
                if (!guard.allowed()) {
                    return OperationTickResult.completed(Map.of(
                            "ok", false, "moved", 0, "error", guard.code(), "reason", guard.reason()
                    ));
                }
            }
            if (asyncAction == null) {
                asyncAction = new ContainerTransferAction("skill-transfer", request, worldMemoryStore);
            }
            CompanionAction.ActionTickResult res = asyncAction.tick(actionContext());
            return switch (res.state()) {
                case RUNNING -> OperationTickResult.running();
                case COMPLETED -> OperationTickResult.completed(toLuaTransferMap(res.details()));
                case FAILED -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("ok", false);
                    out.put("moved", 0);
                    out.put("error", res.errorCode() != null ? res.errorCode() : "transfer_failed");
                    out.put("reason", res.message() != null ? res.message() : "Container transfer failed");
                    yield OperationTickResult.completed(out);
                }
            };
        }

        @Override
        public void cancel() {
            if (asyncAction != null) {
                asyncAction.onCancel(actionContext());
            }
        }
    }

    private final class TwoPhaseContainerTransferOperation implements PendingHostOperation {
        private final TransferSpec spec;
        private final String dim;
        private SingleTransferOperation withdrawOp;
        private SingleTransferOperation depositOp;
        private int withdrawnCount = 0;

        TwoPhaseContainerTransferOperation(TransferSpec spec, String dim) {
            this.spec = spec;
            this.dim = dim;
            BridgeState.ContainerTransferRequest withdrawReq = new BridgeState.ContainerTransferRequest(
                    new BridgeState.BlockPosInput(spec.fromPos().x(), spec.fromPos().y(), spec.fromPos().z()),
                    dim,
                    "withdraw",
                    spec.itemId(),
                    spec.fromSlot(),
                    null,
                    spec.maxCount(),
                    null,
                    null
            );
            this.withdrawOp = new SingleTransferOperation(withdrawReq, true);
        }

        @Override
        public OperationTickResult tick() {
            if (depositOp == null) {
                OperationTickResult wRes = withdrawOp.tick();
                if (!wRes.done()) {
                    return OperationTickResult.running();
                }
                Map<String, Object> wMap = wRes.result();
                int moved = wMap.get("moved") instanceof Number n ? n.intValue() : 0;
                if (moved <= 0) {
                    return OperationTickResult.completed(wMap);
                }
                withdrawnCount = moved;
                String resolvedItem = wMap.get("item_id") instanceof String s && !s.isBlank()
                        ? s
                        : spec.itemId();
                BridgeState.ContainerTransferRequest depositReq = new BridgeState.ContainerTransferRequest(
                        new BridgeState.BlockPosInput(spec.toPos().x(), spec.toPos().y(), spec.toPos().z()),
                        dim,
                        "deposit",
                        resolvedItem,
                        null,
                        spec.toSlot(),
                        withdrawnCount,
                        null,
                        null
                );
                depositOp = new SingleTransferOperation(depositReq, false);
                Map<String, Object> immediateDeposit = depositOp.tryCompleteImmediately();
                if (immediateDeposit != null) {
                    return OperationTickResult.completed(immediateDeposit);
                }
                return OperationTickResult.running();
            }

            return depositOp.tick();
        }

        @Override
        public void cancel() {
            if (depositOp != null) {
                depositOp.cancel();
            } else if (withdrawOp != null) {
                withdrawOp.cancel();
            }
        }
    }

    private static Map<String, Object> toLuaTransferMap(@Nullable Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (raw == null) {
            out.put("ok", false);
            out.put("moved", 0);
            out.put("error", "transfer_failed");
            return out;
        }
        int moved = 0;
        if (raw.get("transferred_count") instanceof Number n) {
            moved = Math.max(0, n.intValue());
        } else if (raw.get("moved") instanceof Number n) {
            moved = Math.max(0, n.intValue());
        }
        boolean ok = Boolean.TRUE.equals(raw.get("ok")) && moved > 0;
        out.put("ok", ok);
        out.put("moved", moved);
        if (raw.get("item_id") != null) {
            out.put("item_id", raw.get("item_id"));
        }
        if (!ok) {
            out.put("error", raw.getOrDefault("code", raw.getOrDefault("error", "transfer_failed")));
            if (raw.get("message") != null || raw.get("reason") != null) {
                out.put("reason", raw.getOrDefault("message", raw.get("reason")));
            }
        }
        return out;
    }
}

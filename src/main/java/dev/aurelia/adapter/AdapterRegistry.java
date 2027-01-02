package dev.aurelia.adapter;

import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Discovers, loads, and dispatches optional {@link MuseModAdapter} instances guarded strictly by
 * {@code ModList.get().isLoaded(modId)}. Every factory call, lifecycle hook, provider bind, and
 * RPC invocation is isolated so a missing, broken, or updated mod never crashes Aurelia.
 *
 * <p>Uses {@link System.Logger} so pure-Java offline unit tests run without SLF4J on the classpath.
 */
public final class AdapterRegistry {

    public static final String FTB_TEAMS_ADAPTER_CLASS = "dev.aurelia.adapter.ftb.FtbTeamsAdapter";
    public static final String FTB_CHUNKS_ADAPTER_CLASS = "dev.aurelia.adapter.ftb.FtbChunksAdapter";
    public static final String CURIOS_ADAPTER_CLASS = "dev.aurelia.adapter.curios.CuriosAdapter";
    public static final String SOPHISTICATED_BACKPACKS_ADAPTER_CLASS = "dev.aurelia.adapter.backpack.BackpacksAdapter";
    public static final String TRAVELERS_BACKPACK_ADAPTER_CLASS = "dev.aurelia.adapter.backpack.TravelersBackpackAdapter";
    public static final String TOMBSTONE_ADAPTER_CLASS = "dev.aurelia.adapter.grave.GraveAdapter";
    public static final String CORPSE_ADAPTER_CLASS = "dev.aurelia.adapter.grave.CorpseAdapter";
    public static final String WAYSTONES_ADAPTER_CLASS = "dev.aurelia.adapter.waystones.WaystonesAdapter";
    public static final String FTB_QUESTS_ADAPTER_CLASS = "dev.aurelia.adapter.ftb.FtbQuestsAdapter";
    public static final String FTB_ULTIMINE_ADAPTER_CLASS = "dev.aurelia.adapter.ftb.FtbUltimineAdapter";
    public static final String APOTHEOSIS_ADAPTER_CLASS = "dev.aurelia.adapter.apotheosis.ApotheosisAdapter";
    public static final String AE2_STORAGE_ADAPTER_CLASS = "dev.aurelia.adapter.storage.Ae2StorageAdapter";
    public static final String REFINED_STORAGE_ADAPTER_CLASS = "dev.aurelia.adapter.storage.RefinedStorageAdapter";
    public static final String TOMS_STORAGE_ADAPTER_CLASS = "dev.aurelia.adapter.storage.TomsStorageAdapter";
    public static final String INTEGRATED_DYNAMICS_STORAGE_ADAPTER_CLASS = "dev.aurelia.adapter.storage.IntegratedDynamicsStorageAdapter";
    public static final String IRONS_SPELLS_ADAPTER_CLASS = "dev.aurelia.adapter.magic.IronsSpellsAdapter";
    public static final String ARS_NOUVEAU_ADAPTER_CLASS = "dev.aurelia.adapter.magic.ArsNouveauAdapter";
    public static final String IRON_JETPACKS_ADAPTER_CLASS = "dev.aurelia.adapter.flight.JetpackAdapter";
    public static final String MEKANISM_ADAPTER_CLASS = "dev.aurelia.adapter.tech.MekanismAdapter";
    public static final String RELICS_ADAPTER_CLASS = "dev.aurelia.adapter.tech.RelicsAdapter";
    public static final String DRACONIC_EVOLUTION_ADAPTER_CLASS = "dev.aurelia.adapter.tech.DraconicEvolutionAdapter";
    public static final String CHIPPED_ADAPTER_CLASS = "dev.aurelia.adapter.decorative.ChippedAdapter";
    public static final String RECHISELED_ADAPTER_CLASS = "dev.aurelia.adapter.decorative.RechiseledAdapter";
    public static final String CHISEL_ADAPTER_CLASS = "dev.aurelia.adapter.decorative.ChiselAdapter";

    private static final System.Logger LOGGER = System.getLogger("aurelia-adapters");

    private final Predicate<String> modLoadedPredicate;
    private final Map<String, RegisteredAdapter> adapters = new LinkedHashMap<>();

    public AdapterRegistry() {
        this(modId -> ModList.get() != null && ModList.get().isLoaded(modId));
    }

    /**
     * Testable constructor accepting a custom mod-loaded predicate so unit tests run offline
     * without initializing FML {@link ModList}.
     */
    public AdapterRegistry(Predicate<String> modLoadedPredicate) {
        this.modLoadedPredicate = Objects.requireNonNull(modLoadedPredicate, "modLoadedPredicate");
    }

    /**
     * Registers all built-in optional mod adapters using reflective class loading so
     * optional mod API classes are never resolved by the JVM when the target mod is absent.
     */
    public void registerBuiltins() {
        register(
                "ftbteams",
                "ftbteams",
                List.of("party_auto_create", "party_auto_invite", "party_auto_join"),
                () -> instantiateReflectively(FTB_TEAMS_ADAPTER_CLASS)
        );
        register(
                "ftbchunks",
                "ftbchunks",
                List.of("chunk_claim_check", "ally_permission_check", "interaction_protection"),
                () -> instantiateReflectively(FTB_CHUNKS_ADAPTER_CLASS)
        );
        register(
                "curios",
                "curios",
                List.of("curios_list_slots", "curios_equip", "curios_unequip", "curios_world_state", "curios_backpack_discovery"),
                () -> instantiateReflectively(CURIOS_ADAPTER_CLASS)
        );
        register(
                "sophisticatedbackpacks",
                "sophisticatedbackpacks",
                List.of("backpack_storage", "backpack_overflow_pickup", "backpack_upgrade_ui"),
                () -> instantiateReflectively(SOPHISTICATED_BACKPACKS_ADAPTER_CLASS)
        );
        register(
                "travelersbackpack",
                "travelersbackpack",
                List.of("backpack_storage", "backpack_overflow_pickup"),
                () -> instantiateReflectively(TRAVELERS_BACKPACK_ADAPTER_CLASS)
        );
        register(
                "tombstone",
                "tombstone",
                List.of("grave_recovery", "enchanted_grave_key", "knowledge_of_death_perks"),
                () -> instantiateReflectively(TOMBSTONE_ADAPTER_CLASS)
        );
        register(
                "corpse",
                "corpse",
                List.of("grave_recovery", "corpse_transfer"),
                () -> instantiateReflectively(CORPSE_ADAPTER_CLASS)
        );
        register(
                "waystones",
                "waystones",
                List.of("teleport_provider", "waystone_list", "waystone_teleport"),
                () -> instantiateReflectively(WAYSTONES_ADAPTER_CLASS)
        );
        register(
                "ftbquests",
                "ftbquests",
                List.of("quest_chapters", "quest_progress", "quest_claim", "quest_opportunity_summary"),
                () -> instantiateReflectively(FTB_QUESTS_ADAPTER_CLASS)
        );
        register(
                "ftbultimine",
                "ftbultimine",
                List.of("ultimine_mine", "ultimine_right_click", "ultimine_shapes", "ultimine_preview"),
                () -> instantiateReflectively(FTB_ULTIMINE_ADAPTER_CLASS)
        );
        register(
                "apotheosis",
                "apotheosis",
                List.of("world_tier_sync", "gear_affix_inspect", "gear_socket_inspect", "reforging_table"),
                () -> instantiateReflectively(APOTHEOSIS_ADAPTER_CLASS)
        );
        register(
                "ae2",
                "ae2",
                List.of("storage_network", "network_search", "network_extract", "network_insert", "wireless_terminal"),
                () -> instantiateReflectively(AE2_STORAGE_ADAPTER_CLASS)
        );
        register(
                "refinedstorage",
                "refinedstorage",
                List.of("storage_network", "network_search", "network_extract", "network_insert", "wireless_grid"),
                () -> instantiateReflectively(REFINED_STORAGE_ADAPTER_CLASS)
        );
        register(
                "toms_storage",
                "toms_storage",
                List.of("storage_network", "network_search", "network_extract", "network_insert", "wireless_terminal"),
                () -> instantiateReflectively(TOMS_STORAGE_ADAPTER_CLASS)
        );
        register(
                "integrateddynamics",
                "integrateddynamics",
                List.of("storage_network", "network_search", "network_extract", "network_insert"),
                () -> instantiateReflectively(INTEGRATED_DYNAMICS_STORAGE_ADAPTER_CLASS)
        );
        register(
                "irons_spellbooks",
                "irons_spellbooks",
                List.of("spell_provider", "spellbook_slots", "scroll_inscribe", "mana_status", "combat_spells"),
                () -> instantiateReflectively(IRONS_SPELLS_ADAPTER_CLASS)
        );
        register(
                "ars_nouveau",
                "ars_nouveau",
                List.of("spell_provider", "spellbook_slots", "glyph_list", "glyph_recipe", "mana_status", "combat_spells"),
                () -> instantiateReflectively(ARS_NOUVEAU_ADAPTER_CLASS)
        );
        register(
                "ironjetpacks",
                "ironjetpacks",
                List.of("flight_provider", "jetpack_hover", "fe_tracking", "landing_reserve"),
                () -> instantiateReflectively(IRON_JETPACKS_ADAPTER_CLASS)
        );
        register(
                "mekanism",
                "mekanism",
                List.of("upgrade_ui_provider", "flight_provider", "side_config", "machine_modes", "mekasuit_modules", "mekanism_jetpack"),
                () -> instantiateReflectively(MEKANISM_ADAPTER_CLASS)
        );
        register(
                "relics",
                "relics",
                List.of("skill_tree_provider", "relic_abilities", "relic_upgrades", "relic_actives"),
                () -> instantiateReflectively(RELICS_ADAPTER_CLASS)
        );
        register(
                "draconicevolution",
                "draconicevolution",
                List.of("upgrade_ui_provider", "teleport_provider", "modular_grid", "dislocator_teleport"),
                () -> instantiateReflectively(DRACONIC_EVOLUTION_ADAPTER_CLASS)
        );
        register(
                "chipped",
                "chipped",
                List.of("chipped_benches", "chipped_variants", "chipped_convert"),
                () -> instantiateReflectively(CHIPPED_ADAPTER_CLASS)
        );
        register(
                "rechiseled",
                "rechiseled",
                List.of("rechiseled_variants", "rechiseled_inventory", "rechiseled_world", "rechiseled_addons"),
                () -> instantiateReflectively(RECHISELED_ADAPTER_CLASS)
        );
        register(
                "chisel",
                "chisel",
                List.of("chisel_variants", "chisel_inventory", "chisel_world"),
                () -> instantiateReflectively(CHISEL_ADAPTER_CLASS)
        );
    }

    /**
     * Registers an adapter descriptor and immediately attempts initialization if and only if
     * {@code modLoadedPredicate.test(modId)} returns {@code true}.
     */
    public synchronized AdapterStatus register(
            String id,
            String modId,
            List<String> declaredCapabilities,
            Supplier<MuseModAdapter> factory
    ) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(factory, "factory");

        List<String> safeCapabilities = declaredCapabilities == null
                ? List.of()
                : List.copyOf(declaredCapabilities);

        boolean modLoaded;
        try {
            modLoaded = modLoadedPredicate.test(modId);
        } catch (Throwable t) {
            LOGGER.log(System.Logger.Level.WARNING, "Failed checking mod presence for " + modId, t);
            RegisteredAdapter failed = new RegisteredAdapter(
                    id, modId, false, false, safeCapabilities, null, null, null, "mod_check_failed: " + t.getMessage()
            );
            adapters.put(id, failed);
            return failed.toStatus();
        }

        if (!modLoaded) {
            RegisteredAdapter unloaded = new RegisteredAdapter(
                    id, modId, false, false, safeCapabilities, null, null, null, null
            );
            adapters.put(id, unloaded);
            LOGGER.log(System.Logger.Level.INFO,
                    "Adapter {0} (mod={1}) skipped because target mod is not loaded", id, modId);
            return unloaded.toStatus();
        }

        try {
            MuseModAdapter instance = factory.get();
            if (instance == null) {
                throw new IllegalStateException("Adapter factory returned null");
            }
            List<String> caps = instance.capabilities() != null
                    ? List.copyOf(instance.capabilities())
                    : safeCapabilities;
            LifecycleHooks hooks = new LifecycleHooks(
                    (c, s) -> instance.onCompanionJoin((SyntheticPlayer) c, (MinecraftServer) s),
                    (c, s) -> instance.onCompanionLeave((SyntheticPlayer) c, (MinecraftServer) s),
                    (p, c, s) -> instance.onRealPlayerJoin((ServerPlayer) p, (SyntheticPlayer) c, (MinecraftServer) s)
            );
            CallHandler callHandler = (action, params, companion, server) ->
                    instance.call(action, params, (SyntheticPlayer) companion, (MinecraftServer) server);
            RegisteredAdapter active = new RegisteredAdapter(
                    instance.id(), instance.modId(), true, true, caps, hooks, callHandler, instance, null
            );
            adapters.put(active.id, active);
            LOGGER.log(System.Logger.Level.INFO,
                    "Loaded adapter {0} (mod={1}, capabilities={2})", active.id, active.modId, caps);
            return active.toStatus();
        } catch (Throwable t) {
            LOGGER.log(System.Logger.Level.ERROR,
                    "Failed to initialize adapter " + id + " for mod " + modId + "; isolating failure", t);
            RegisteredAdapter broken = new RegisteredAdapter(
                    id, modId, true, false, safeCapabilities, null, null, null,
                    t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "initialization failed" : t.getMessage())
            );
            adapters.put(id, broken);
            return broken.toStatus();
        }
    }

    /**
     * Binds all active {@link MuseModAdapter.ProviderAware} adapters to the current world's
     * registries and services with per-adapter error isolation.
     */
    public void bindProviders(MuseModAdapter.ProviderContext context) {
        Objects.requireNonNull(context, "context");
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.ProviderAware aware)) {
                continue;
            }
            try {
                aware.registerProviders(context);
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "Adapter " + entry.id + " threw in registerProviders; isolating failure", t);
            }
        }
    }

    /**
     * Dispatches a structured RPC call ({@code POST /adapters/call}) to the named adapter with
     * mod-gating, active-state checks, and {@link Throwable} isolation.
     */
    public CallResult callAdapter(
            String adapterId,
            String action,
            @Nullable Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            @Nullable MinecraftServer server
    ) {
        return invokeCall(adapterId, action, params, companion, server);
    }

    private CallResult invokeCall(
            String adapterId,
            String action,
            @Nullable Map<String, Object> params,
            @Nullable Object companion,
            @Nullable Object server
    ) {
        if (adapterId == null || adapterId.isBlank()) {
            return CallResult.failure("adapter_not_found", "adapter_id must not be blank.", adapterId, action);
        }
        if (action == null || action.isBlank()) {
            return CallResult.failure("unsupported_action", "action must not be blank.", adapterId, action);
        }

        RegisteredAdapter entry;
        synchronized (this) {
            entry = adapters.get(adapterId);
        }
        if (entry == null) {
            return CallResult.failure(
                    "adapter_not_found",
                    "Adapter '" + adapterId + "' is not registered.",
                    adapterId,
                    action
            );
        }
        if (!entry.active || entry.callHandler == null) {
            String detail = entry.error != null ? ", error=" + entry.error : "";
            return CallResult.failure(
                    "adapter_inactive",
                    "Adapter '" + adapterId + "' is not active (mod_loaded=" + entry.modLoaded + detail + ").",
                    adapterId,
                    action
            );
        }

        Map<String, Object> safeParams = params == null ? Map.of() : Map.copyOf(params);
        try {
            CallResult result = entry.callHandler.call(action, safeParams, companion, server);
            if (result == null) {
                return CallResult.failure(
                        "adapter_error",
                        "Adapter '" + adapterId + "' returned no result for action '" + action + "'.",
                        adapterId,
                        action
                );
            }
            return result;
        } catch (Throwable t) {
            LOGGER.log(System.Logger.Level.ERROR,
                    "Adapter " + adapterId + " threw during call('" + action + "'); isolating failure", t);
            return CallResult.failure(
                    "adapter_error",
                    "Adapter '" + adapterId + "' failed: " + t.getClass().getSimpleName()
                            + (t.getMessage() != null ? ": " + t.getMessage() : ""),
                    adapterId,
                    action
            );
        }
    }

    /**
     * Pure-Java registration hook used by offline unit tests so lifecycle isolation and mod gating
     * can be exercised without Minecraft classes on the test compile classpath.
     */
    synchronized AdapterStatus registerOfflineHooks(
            String id,
            String modId,
            List<String> declaredCapabilities,
            Supplier<OfflineHooks> factory
    ) {
        return registerOfflineAdapter(id, modId, declaredCapabilities, factory, null);
    }

    /**
     * Pure-Java registration hook supporting RPC dispatch testing without Minecraft classes.
     */
    synchronized AdapterStatus registerOfflineCallHandlerForTest(
            String id,
            String modId,
            List<String> declaredCapabilities,
            OfflineCallHandler callHandler
    ) {
        return registerOfflineAdapter(id, modId, declaredCapabilities, OfflineHooks::noop, callHandler);
    }

    private synchronized AdapterStatus registerOfflineAdapter(
            String id,
            String modId,
            List<String> declaredCapabilities,
            Supplier<OfflineHooks> factory,
            @Nullable OfflineCallHandler offlineCall
    ) {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(factory, "factory");

        List<String> safeCapabilities = declaredCapabilities == null
                ? List.of()
                : List.copyOf(declaredCapabilities);

        boolean modLoaded;
        try {
            modLoaded = modLoadedPredicate.test(modId);
        } catch (Throwable t) {
            RegisteredAdapter failed = new RegisteredAdapter(
                    id, modId, false, false, safeCapabilities, null, null, null, "mod_check_failed: " + t.getMessage()
            );
            adapters.put(id, failed);
            return failed.toStatus();
        }

        if (!modLoaded) {
            RegisteredAdapter unloaded = new RegisteredAdapter(
                    id, modId, false, false, safeCapabilities, null, null, null, null
            );
            adapters.put(id, unloaded);
            return unloaded.toStatus();
        }

        try {
            OfflineHooks offline = factory.get();
            if (offline == null) {
                throw new IllegalStateException("Adapter factory returned null");
            }
            LifecycleHooks hooks = new LifecycleHooks(
                    (c, s) -> offline.onJoin().run(),
                    (c, s) -> offline.onLeave().run(),
                    (p, c, s) -> offline.onRealPlayerJoin().run()
            );
            CallHandler callHandler = offlineCall != null
                    ? (action, params, c, s) -> offlineCall.call(action, params)
                    : (action, params, c, s) -> CallResult.unsupported(id, action);
            RegisteredAdapter active = new RegisteredAdapter(
                    id, modId, true, true, safeCapabilities, hooks, callHandler, null, null
            );
            adapters.put(id, active);
            return active.toStatus();
        } catch (Throwable t) {
            RegisteredAdapter broken = new RegisteredAdapter(
                    id, modId, true, false, safeCapabilities, null, null, null,
                    t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "initialization failed" : t.getMessage())
            );
            adapters.put(id, broken);
            return broken.toStatus();
        }
    }

    /**
     * Dispatches {@link MuseModAdapter#onCompanionJoin} to all active adapters with per-adapter error isolation.
     */
    public void dispatchCompanionJoin(SyntheticPlayer companion, MinecraftServer server) {
        for (RegisteredAdapter entry : snapshotActive()) {
            try {
                entry.hooks.onJoin().accept(companion, server);
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "Adapter " + entry.id + " threw in onCompanionJoin; continuing safely", t);
            }
        }
    }

    /**
     * Dispatches {@link MuseModAdapter#onCompanionLeave} to all active adapters with per-adapter error isolation.
     */
    public void dispatchCompanionLeave(SyntheticPlayer companion, MinecraftServer server) {
        for (RegisteredAdapter entry : snapshotActive()) {
            try {
                entry.hooks.onLeave().accept(companion, server);
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "Adapter " + entry.id + " threw in onCompanionLeave; continuing safely", t);
            }
        }
    }

    /**
     * Dispatches {@link MuseModAdapter#onRealPlayerJoin} to all active adapters with per-adapter error isolation.
     */
    public void dispatchRealPlayerJoin(ServerPlayer realPlayer, SyntheticPlayer companion, MinecraftServer server) {
        for (RegisteredAdapter entry : snapshotActive()) {
            try {
                entry.hooks.onRealPlayerJoin().accept(realPlayer, companion, server);
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "Adapter " + entry.id + " threw in onRealPlayerJoin; continuing safely", t);
            }
        }
    }

    /**
     * Queries all active {@link MuseModAdapter.ChunkClaimProvider} adapters (such as FTB Chunks)
     * with per-adapter error isolation. Returns unclaimed/allowed when no claim adapter is active.
     */
    public SafetyGuard.ClaimDecision checkChunkClaim(
            ServerPlayer actor,
            ServerLevel level,
            BlockPos pos,
            boolean interactOnly
    ) {
        SafetyGuard.ClaimDecision latest = SafetyGuard.ClaimDecision.unclaimed();
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.ChunkClaimProvider provider)) {
                continue;
            }
            try {
                SafetyGuard.ClaimDecision decision = provider.checkBlockPermission(actor, level, pos, interactOnly);
                if (decision != null) {
                    if (!decision.allowed()) {
                        return decision;
                    }
                    if (decision.claimed()) {
                        latest = decision;
                    }
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "ChunkClaimProvider adapter " + entry.id + " threw during claim check; isolating failure", t);
            }
        }
        return latest;
    }

    /**
     * Returns whether any active adapter implements {@link MuseModAdapter.CuriosAccessProvider}.
     */
    public boolean hasCuriosAccess() {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (entry.instance instanceof MuseModAdapter.CuriosAccessProvider) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lists Curios accessory slots across any active {@link MuseModAdapter.CuriosAccessProvider}.
     */
    public List<MuseModAdapter.CurioSlotEntry> listCurioSlots(ServerPlayer player) {
        if (player == null) {
            return List.of();
        }
        List<MuseModAdapter.CurioSlotEntry> result = new ArrayList<>();
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.CuriosAccessProvider provider)) {
                continue;
            }
            try {
                List<MuseModAdapter.CurioSlotEntry> slots = provider.listCurioSlots(player);
                if (slots != null) {
                    result.addAll(slots);
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "CuriosAccessProvider adapter " + entry.id + " threw during listCurioSlots; isolating failure", t);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Equips an inventory item into a Curios slot via an active {@link MuseModAdapter.CuriosAccessProvider}.
     */
    public Optional<MuseModAdapter.CurioEquipResult> equipCurio(
            ServerPlayer player,
            int inventorySlot,
            @Nullable String targetSlotType
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.CuriosAccessProvider provider)) {
                continue;
            }
            try {
                Optional<MuseModAdapter.CurioEquipResult> res = provider.equipCurio(player, inventorySlot, targetSlotType);
                if (res != null && res.isPresent()) {
                    return res;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "CuriosAccessProvider adapter " + entry.id + " threw during equipCurio; isolating failure", t);
                return Optional.of(new MuseModAdapter.CurioEquipResult(
                        false, "adapter_error", targetSlotType != null ? targetSlotType : "", -1, null,
                        "Curios adapter failed: " + t.getClass().getSimpleName()
                ));
            }
        }
        return Optional.empty();
    }

    /**
     * Unequips an item from a Curios slot via an active {@link MuseModAdapter.CuriosAccessProvider}.
     */
    public Optional<MuseModAdapter.CurioEquipResult> unequipCurio(
            ServerPlayer player,
            String slotType,
            int slotIndex
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.CuriosAccessProvider provider)) {
                continue;
            }
            try {
                Optional<MuseModAdapter.CurioEquipResult> res = provider.unequipCurio(player, slotType, slotIndex);
                if (res != null && res.isPresent()) {
                    return res;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "CuriosAccessProvider adapter " + entry.id + " threw during unequipCurio; isolating failure", t);
                return Optional.of(new MuseModAdapter.CurioEquipResult(
                        false, "adapter_error", slotType, slotIndex, null,
                        "Curios adapter failed: " + t.getClass().getSimpleName()
                ));
            }
        }
        return Optional.empty();
    }

    /**
     * Returns whether any active adapter implements {@link MuseModAdapter.QuestAccessProvider}.
     */
    public boolean hasQuestAccess() {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (entry.instance instanceof MuseModAdapter.QuestAccessProvider) {
                return true;
            }
        }
        return false;
    }

    /**
     * Lists quest chapters via an active {@link MuseModAdapter.QuestAccessProvider} (such as FTB Quests),
     * degrading cleanly to {@code available: false} when absent or isolated on error.
     */
    public Map<String, Object> listQuestChapters(
            @Nullable ServerPlayer companion,
            boolean includeQuests,
            @Nullable String groupFilter,
            int limit
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.QuestAccessProvider provider)) {
                continue;
            }
            if (companion == null) {
                return unavailableQuestResponse("companion_offline", "chapters");
            }
            try {
                Map<String, Object> res = provider.listChapters(companion, includeQuests, groupFilter, limit);
                if (res != null) {
                    return res;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "QuestAccessProvider adapter " + entry.id + " threw during listChapters; isolating failure", t);
                return unavailableQuestResponse("adapter_error", "chapters");
            }
        }
        return unavailableQuestResponse("ftbquests_not_loaded", "chapters");
    }

    /**
     * Reads quest progress via an active {@link MuseModAdapter.QuestAccessProvider}.
     */
    public Map<String, Object> readQuestProgress(
            @Nullable ServerPlayer companion,
            @Nullable String chapterId,
            @Nullable String questId,
            String statusFilter,
            int limit
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.QuestAccessProvider provider)) {
                continue;
            }
            if (companion == null) {
                return unavailableQuestResponse("companion_offline", "quests");
            }
            try {
                Map<String, Object> res = provider.readProgress(companion, chapterId, questId, statusFilter, limit);
                if (res != null) {
                    return res;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "QuestAccessProvider adapter " + entry.id + " threw during readProgress; isolating failure", t);
                return unavailableQuestResponse("adapter_error", "quests");
            }
        }
        return unavailableQuestResponse("ftbquests_not_loaded", "quests");
    }

    /**
     * Claims completed quest rewards via an active {@link MuseModAdapter.QuestAccessProvider}.
     */
    public Map<String, Object> claimQuestRewards(
            @Nullable ServerPlayer companion,
            @Nullable String questId,
            @Nullable String rewardId,
            boolean claimAll
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.QuestAccessProvider provider)) {
                continue;
            }
            if (companion == null) {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ok", false);
                body.put("available", true);
                body.put("reason", "companion_offline");
                body.put("claimed_count", 0);
                body.put("claimed", List.of());
                ErrorHintPolicy.attachHint(body, "companion_offline");
                return body;
            }
            try {
                Map<String, Object> res = provider.claimRewards(companion, questId, rewardId, claimAll);
                if (res != null) {
                    return res;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "QuestAccessProvider adapter " + entry.id + " threw during claimRewards; isolating failure", t);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ok", false);
                body.put("available", true);
                body.put("reason", "adapter_error");
                body.put("error", t.getClass().getSimpleName());
                body.put("claimed_count", 0);
                body.put("claimed", List.of());
                ErrorHintPolicy.attachHint(body, "adapter_error");
                return body;
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("available", false);
        body.put("reason", "ftbquests_not_loaded");
        body.put("claimed_count", 0);
        body.put("claimed", List.of());
        ErrorHintPolicy.attachHint(body, "ftbquests_not_loaded");
        return body;
    }

    /**
     * Returns a compact summary of open quests and unclaimed rewards for {@code OpportunitySnapshot}.
     */
    @Nullable
    public MuseModAdapter.QuestOpportunitySummary summarizeOpenQuests(
            @Nullable ServerPlayer companion,
            int maxQuests
    ) {
        if (companion == null) {
            return null;
        }
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.QuestAccessProvider provider)) {
                continue;
            }
            try {
                MuseModAdapter.QuestOpportunitySummary summary = provider.summarizeOpenQuests(companion, maxQuests);
                if (summary != null) {
                    return summary;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "QuestAccessProvider adapter " + entry.id + " threw during summarizeOpenQuests; isolating failure", t);
            }
        }
        return null;
    }

    /**
     * Returns whether any active adapter implements {@link MuseModAdapter.GearMetadataProvider}.
     */
    public boolean hasGearMetadata() {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (entry.instance instanceof MuseModAdapter.GearMetadataProvider) {
                return true;
            }
        }
        return false;
    }

    /**
     * Inspects optional RPG loot metadata (e.g., Apotheosis rarity/affixes/gems) for an {@code ItemStack}.
     */
    @Nullable
    public MuseModAdapter.GearMetadata inspectGearMetadata(net.minecraft.world.item.ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.GearMetadataProvider provider)) {
                continue;
            }
            try {
                MuseModAdapter.GearMetadata meta = provider.inspectGear(stack);
                if (meta != null) {
                    return meta;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "GearMetadataProvider adapter " + entry.id + " threw during inspectGear; isolating failure", t);
            }
        }
        return null;
    }

    /**
     * Returns whether any active adapter implements {@link MuseModAdapter.UltimineProvider}.
     */
    public boolean hasUltimineAccess() {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (entry.instance instanceof MuseModAdapter.UltimineProvider) {
                return true;
            }
        }
        return false;
    }

    /**
     * Pre-validates an FTB Ultimine break selection without modifying world state.
     */
    public MuseModAdapter.UltimineExecutionResult previewUltimineBreak(
            SyntheticPlayer companion,
            BlockPos pos,
            @Nullable String shape,
            @Nullable Direction direction,
            @Nullable String confirmationId
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.UltimineProvider provider)) {
                continue;
            }
            try {
                MuseModAdapter.UltimineExecutionResult result =
                        provider.previewUltimineBreak(companion, pos, shape, direction, confirmationId);
                if (result != null) {
                    return result;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "UltimineProvider adapter " + entry.id + " threw during previewUltimineBreak; isolating failure", t);
                return MuseModAdapter.UltimineExecutionResult.failure(
                        "adapter_error",
                        "Ultimine adapter failed: " + t.getClass().getSimpleName(),
                        shape,
                        Map.of()
                );
            }
        }
        return MuseModAdapter.UltimineExecutionResult.failure(
                "ultimine_not_loaded",
                "FTB Ultimine adapter is not active (mod ftbultimine is not loaded).",
                shape,
                Map.of()
        );
    }

    /**
     * Executes an FTB Ultimine break burst with exception isolation.
     */
    public MuseModAdapter.UltimineExecutionResult executeUltimineBreak(
            SyntheticPlayer companion,
            BlockPos pos,
            @Nullable String shape,
            @Nullable Direction direction,
            @Nullable String confirmationId
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.UltimineProvider provider)) {
                continue;
            }
            try {
                MuseModAdapter.UltimineExecutionResult result =
                        provider.executeUltimineBreak(companion, pos, shape, direction, confirmationId);
                if (result != null) {
                    return result;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "UltimineProvider adapter " + entry.id + " threw during executeUltimineBreak; isolating failure", t);
                return MuseModAdapter.UltimineExecutionResult.failure(
                        "adapter_error",
                        "Ultimine adapter failed: " + t.getClass().getSimpleName(),
                        shape,
                        Map.of()
                );
            }
        }
        return MuseModAdapter.UltimineExecutionResult.failure(
                "ultimine_not_loaded",
                "FTB Ultimine adapter is not active (mod ftbultimine is not loaded).",
                shape,
                Map.of()
        );
    }

    /**
     * Executes an FTB Ultimine area right-click burst with exception isolation.
     */
    public MuseModAdapter.UltimineExecutionResult executeUltimineRightClick(
            SyntheticPlayer companion,
            BlockPos pos,
            InteractionHand hand,
            @Nullable String shape,
            @Nullable Direction face,
            @Nullable String confirmationId
    ) {
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.UltimineProvider provider)) {
                continue;
            }
            try {
                MuseModAdapter.UltimineExecutionResult result =
                        provider.executeUltimineRightClick(companion, pos, hand, shape, face, confirmationId);
                if (result != null) {
                    return result;
                }
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "UltimineProvider adapter " + entry.id + " threw during executeUltimineRightClick; isolating failure", t);
                return MuseModAdapter.UltimineExecutionResult.failure(
                        "adapter_error",
                        "Ultimine adapter failed: " + t.getClass().getSimpleName(),
                        shape,
                        Map.of()
                );
            }
        }
        return MuseModAdapter.UltimineExecutionResult.failure(
                "ultimine_not_loaded",
                "FTB Ultimine adapter is not active (mod ftbultimine is not loaded).",
                shape,
                Map.of()
        );
    }

    /**
     * Defensively clears any pressed/cached Ultimine state on the companion.
     */
    public void clearUltimineState(@Nullable SyntheticPlayer companion) {
        if (companion == null) {
            return;
        }
        for (RegisteredAdapter entry : snapshotActive()) {
            if (!(entry.instance instanceof MuseModAdapter.UltimineProvider provider)) {
                continue;
            }
            try {
                provider.clearUltimineState(companion);
            } catch (Throwable t) {
                LOGGER.log(System.Logger.Level.ERROR,
                        "UltimineProvider adapter " + entry.id + " threw during clearUltimineState; isolating failure", t);
            }
        }
    }

    private static Map<String, Object> unavailableQuestResponse(String reason, String listKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("available", false);
        body.put("reason", reason);
        body.put("team_name", null);
        body.put(listKey, List.of());
        ErrorHintPolicy.attachHint(body, reason);
        return body;
    }

    void dispatchOfflineJoinForTest() {
        dispatchCompanionJoin(null, null);
    }

    void dispatchOfflineRealPlayerJoinForTest() {
        dispatchRealPlayerJoin(null, null, null);
    }

    void dispatchOfflineLeaveForTest() {
        dispatchCompanionLeave(null, null);
    }

    CallResult callAdapterOfflineForTest(String adapterId, String action, @Nullable Map<String, Object> params) {
        return invokeCall(adapterId, action, params, null, null);
    }

    Map<String, Object> listQuestChaptersOfflineForTest(boolean includeQuests, @Nullable String groupFilter, int limit) {
        return listQuestChapters(null, includeQuests, groupFilter, limit);
    }

    Map<String, Object> readQuestProgressOfflineForTest(
            @Nullable String chapterId,
            @Nullable String questId,
            String statusFilter,
            int limit
    ) {
        return readQuestProgress(null, chapterId, questId, statusFilter, limit);
    }

    Map<String, Object> claimQuestRewardsOfflineForTest(
            @Nullable String questId,
            @Nullable String rewardId,
            boolean claimAll
    ) {
        return claimQuestRewards(null, questId, rewardId, claimAll);
    }

    /**
     * Pure-Java RPC entry point with no Minecraft parameter types, used by offline tests and bridges
     * when no {@code MinecraftServer} or {@code SyntheticPlayer} instance exists.
     */
    public CallResult callOffline(String adapterId, String action, @Nullable Map<String, Object> params) {
        return invokeCall(adapterId, action, params, null, null);
    }

    /**
     * Returns immutable status metadata for every registered adapter, suitable for {@code GET /adapters/list}.
     */
    public synchronized List<AdapterStatus> listAdapters() {
        List<AdapterStatus> result = new ArrayList<>(adapters.size());
        for (RegisteredAdapter entry : adapters.values()) {
            result.add(entry.toStatus());
        }
        return List.copyOf(result);
    }

    /**
     * Converts the current adapter status list into the wire-contract JSON map for {@code GET /adapters/list}.
     */
    public Map<String, Object> toResponseMap() {
        List<AdapterStatus> list = listAdapters();
        int activeCount = 0;
        List<Map<String, Object>> serialized = new ArrayList<>(list.size());
        for (AdapterStatus status : list) {
            if (status.active()) {
                activeCount++;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", status.id());
            item.put("mod_id", status.modId());
            item.put("mod_loaded", status.modLoaded());
            item.put("active", status.active());
            item.put("capabilities", status.capabilities());
            item.put("error", status.error());
            serialized.add(item);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("adapters", serialized);
        root.put("active_count", activeCount);
        root.put("total_count", list.size());
        return root;
    }

    private synchronized List<RegisteredAdapter> snapshotActive() {
        List<RegisteredAdapter> active = new ArrayList<>();
        for (RegisteredAdapter entry : adapters.values()) {
            if (entry.active && entry.hooks != null) {
                active.add(entry);
            }
        }
        return active;
    }

    private static MuseModAdapter instantiateReflectively(String className) {
        try {
            Class<?> clazz = Class.forName(className);
            Object instance = clazz.getDeclaredConstructor().newInstance();
            return (MuseModAdapter) instance;
        } catch (ReflectiveOperationException | LinkageError e) {
            throw new IllegalStateException("Could not instantiate adapter class " + className, e);
        }
    }

    public record AdapterStatus(
            String id,
            String modId,
            boolean modLoaded,
            boolean active,
            List<String> capabilities,
            String error
    ) {
    }

    public record CallResult(
            boolean ok,
            String code,
            String adapterId,
            String action,
            String message,
            Map<String, Object> data
    ) {
        public CallResult {
            data = data == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(data));
        }

        public static CallResult success(String adapterId, String action, String message, Map<String, Object> data) {
            return new CallResult(true, "ok", adapterId, action, message == null ? "OK" : message, data);
        }

        public static CallResult failure(String code, String message, String adapterId, String action) {
            return new CallResult(false, code == null ? "adapter_error" : code, adapterId, action,
                    message == null ? "Adapter call failed" : message, Map.of());
        }

        public static CallResult unsupported(String adapterId, String action) {
            return failure("unsupported_action",
                    "Adapter '" + adapterId + "' does not support action '" + action + "'.",
                    adapterId, action);
        }

        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("ok", ok);
            map.put("code", code);
            map.put("adapter_id", adapterId);
            map.put("action", action);
            map.put("message", message);
            map.put("data", data);
            if (!ok) {
                ErrorHintPolicy.attachHint(map, code);
            }
            return map;
        }
    }

    @FunctionalInterface
    private interface RealPlayerJoinConsumer {
        void accept(Object realPlayer, Object companion, Object server);
    }

    @FunctionalInterface
    private interface CallHandler {
        CallResult call(String action, Map<String, Object> params, @Nullable Object companion, @Nullable Object server);
    }

    @FunctionalInterface
    interface OfflineCallHandler {
        CallResult call(String action, Map<String, Object> params);
    }

    private record LifecycleHooks(
            BiConsumer<Object, Object> onJoin,
            BiConsumer<Object, Object> onLeave,
            RealPlayerJoinConsumer onRealPlayerJoin
    ) {
    }

    record OfflineHooks(Runnable onJoin, Runnable onLeave, Runnable onRealPlayerJoin) {
        static OfflineHooks noop() {
            return new OfflineHooks(() -> {}, () -> {}, () -> {});
        }
    }

    private record RegisteredAdapter(
            String id,
            String modId,
            boolean modLoaded,
            boolean active,
            List<String> capabilities,
            LifecycleHooks hooks,
            CallHandler callHandler,
            Object instance,
            String error
    ) {
        AdapterStatus toStatus() {
            return new AdapterStatus(id, modId, modLoaded, active, capabilities, error);
        }
    }
}

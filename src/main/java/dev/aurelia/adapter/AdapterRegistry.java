package dev.aurelia.adapter;

import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Discovers, loads, and dispatches optional {@link MuseModAdapter} instances guarded strictly by
 * {@code ModList.get().isLoaded(modId)}. Every factory call and lifecycle hook is isolated so a
 * missing, broken, or updated mod never crashes Aurelia.
 */
public final class AdapterRegistry {

    public static final String FTB_TEAMS_ADAPTER_CLASS = "dev.aurelia.adapter.ftb.FtbTeamsAdapter";
    public static final String FTB_CHUNKS_ADAPTER_CLASS = "dev.aurelia.adapter.ftb.FtbChunksAdapter";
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
                    id, modId, false, false, safeCapabilities, null, null, "mod_check_failed: " + t.getMessage()
            );
            adapters.put(id, failed);
            return failed.toStatus();
        }

        if (!modLoaded) {
            RegisteredAdapter unloaded = new RegisteredAdapter(
                    id, modId, false, false, safeCapabilities, null, null, null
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
            RegisteredAdapter active = new RegisteredAdapter(
                    instance.id(), instance.modId(), true, true, caps, hooks, instance, null
            );
            adapters.put(active.id, active);
            LOGGER.log(System.Logger.Level.INFO,
                    "Loaded adapter {0} (mod={1}, capabilities={2})", active.id, active.modId, caps);
            return active.toStatus();
        } catch (Throwable t) {
            LOGGER.log(System.Logger.Level.ERROR,
                    "Failed to initialize adapter " + id + " for mod " + modId + "; isolating failure", t);
            RegisteredAdapter broken = new RegisteredAdapter(
                    id, modId, true, false, safeCapabilities, null, null,
                    t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "initialization failed" : t.getMessage())
            );
            adapters.put(id, broken);
            return broken.toStatus();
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
                    id, modId, false, false, safeCapabilities, null, null, "mod_check_failed: " + t.getMessage()
            );
            adapters.put(id, failed);
            return failed.toStatus();
        }

        if (!modLoaded) {
            RegisteredAdapter unloaded = new RegisteredAdapter(
                    id, modId, false, false, safeCapabilities, null, null, null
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
            RegisteredAdapter active = new RegisteredAdapter(
                    id, modId, true, true, safeCapabilities, hooks, null, null
            );
            adapters.put(id, active);
            return active.toStatus();
        } catch (Throwable t) {
            RegisteredAdapter broken = new RegisteredAdapter(
                    id, modId, true, false, safeCapabilities, null, null,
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

    void dispatchOfflineJoinForTest() {
        dispatchCompanionJoin(null, null);
    }

    void dispatchOfflineRealPlayerJoinForTest() {
        dispatchRealPlayerJoin(null, null, null);
    }

    void dispatchOfflineLeaveForTest() {
        dispatchCompanionLeave(null, null);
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

    @FunctionalInterface
    private interface RealPlayerJoinConsumer {
        void accept(Object realPlayer, Object companion, Object server);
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
            Object instance,
            String error
    ) {
        AdapterStatus toStatus() {
            return new AdapterStatus(id, modId, modLoaded, active, capabilities, error);
        }
    }
}

package dev.aurelia.adapter;

import dev.aurelia.action.ActionRunner;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.TeleportRegistry;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Pluggable integration contract for optional third-party mod adapters.
 * Every implementation is loaded strictly under {@code ModList.get().isLoaded(modId())}
 * and invoked with exception isolation by {@link AdapterRegistry}.
 */
public interface MuseModAdapter {

    /**
     * Unique stable adapter identifier exposed by {@code GET /adapters/list}.
     */
    String id();

    /**
     * Target NeoForge mod ID guarded via {@code ModList.get().isLoaded(modId())}.
     */
    String modId();

    /**
     * Short capability tags advertised by this adapter (e.g., {@code party_auto_join}).
     */
    List<String> capabilities();

    /**
     * Called on the server thread after Muse joins the world.
     */
    default void onCompanionJoin(SyntheticPlayer companion, MinecraftServer server) {
    }

    /**
     * Called on the server thread just before Muse leaves the world.
     */
    default void onCompanionLeave(SyntheticPlayer companion, MinecraftServer server) {
    }

    /**
     * Called on the server thread when a real player logs in while Muse is already online.
     */
    default void onRealPlayerJoin(ServerPlayer realPlayer, SyntheticPlayer companion, MinecraftServer server) {
    }

    /**
     * Optional generic RPC handler powering {@code POST /adapters/call}.
     * Always invoked on the server thread with exception isolation by {@link AdapterRegistry}.
     */
    default AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        return AdapterRegistry.CallResult.unsupported(id(), action);
    }

    /**
     * Optional capability implemented by chunk-claim protection adapters (such as FTB Chunks).
     */
    interface ChunkClaimProvider {
        SafetyGuard.ClaimDecision checkBlockPermission(
                ServerPlayer actor,
                ServerLevel level,
                BlockPos pos,
                boolean interactOnly
        );
    }

    /**
     * Optional capability implemented by accessory-slot adapters (such as Curios).
     */
    interface CuriosAccessProvider {
        List<CurioSlotEntry> listCurioSlots(ServerPlayer player);

        Optional<CurioEquipResult> equipCurio(ServerPlayer player, int inventorySlot, @Nullable String targetSlotType);

        Optional<CurioEquipResult> unequipCurio(ServerPlayer player, String slotType, int slotIndex);
    }

    record CurioSlotEntry(
            String slotType,
            int slotIndex,
            ItemStack stack,
            boolean cosmetic
    ) {
    }

    record CurioEquipResult(
            boolean ok,
            String code,
            String slotType,
            int slotIndex,
            @Nullable String itemId,
            String message
    ) {
    }

    /**
     * Optional lifecycle hook implemented by adapters that register category providers
     * ({@code StorageProvider}, {@code UpgradeUiProvider}, {@code TeleportProvider}) or bind to
     * per-world services ({@link WorldMemoryStore}, {@link ActionRunner}, {@link AdapterRegistry}).
     */
    interface ProviderAware {
        void registerProviders(ProviderContext context);
    }

    record ProviderContext(
            AdapterRegistry adapterRegistry,
            UnifiedStorageService storageService,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            TeleportRegistry teleportRegistry,
            WorldMemoryStore worldMemoryStore,
            ActionRunner actionRunner,
            SafetyGuard safetyGuard
    ) {
    }
}

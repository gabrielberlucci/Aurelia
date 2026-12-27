package dev.aurelia.adapter;

import dev.aurelia.action.ActionRunner;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.provider.SkillTreeRegistry;
import dev.aurelia.provider.SpellRegistry;
import dev.aurelia.provider.TeleportRegistry;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;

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
     * Optional capability implemented by quest progression adapters (such as FTB Quests).
     */
    interface QuestAccessProvider {
        Map<String, Object> listChapters(
                ServerPlayer companion,
                boolean includeQuests,
                @Nullable String groupFilter,
                int limit
        );

        Map<String, Object> readProgress(
                ServerPlayer companion,
                @Nullable String chapterId,
                @Nullable String questId,
                String statusFilter,
                int limit
        );

        Map<String, Object> claimRewards(
                ServerPlayer companion,
                @Nullable String questId,
                @Nullable String rewardId,
                boolean claimAll
        );

        QuestOpportunitySummary summarizeOpenQuests(ServerPlayer companion, int maxQuests);
    }

    record QuestOpportunitySummary(
            String teamName,
            int unclaimedRewardCount,
            int openQuestCount,
            List<Map<String, Object>> unclaimedRewards,
            List<Map<String, Object>> openQuests
    ) {
    }

    /**
     * Optional capability implemented by RPG loot/affix adapters (such as Apotheosis) so
     * {@code OpportunitySnapshot} and {@code WorldStateSerializer} can inspect rarity, affixes,
     * and gem sockets without hard mod dependencies.
     */
    interface GearMetadataProvider {
        @Nullable
        GearMetadata inspectGear(ItemStack stack);
    }

    record GearMetadata(
            String source,
            @Nullable String rarityId,
            int rarityRank,
            int affixCount,
            int socketCount,
            int emptySocketCount,
            List<Map<String, Object>> affixes,
            List<Map<String, Object>> gems
    ) {
        public Map<String, Object> toResponseMap() {
            java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("source", source);
            map.put("rarity_id", rarityId);
            map.put("rarity_rank", rarityRank);
            map.put("affix_count", affixCount);
            map.put("socket_count", socketCount);
            map.put("empty_socket_count", emptySocketCount);
            map.put("affixes", affixes == null ? List.of() : affixes);
            map.put("gems", gems == null ? List.of() : gems);
            return map;
        }
    }

    /**
     * Optional capability implemented by vein/area-mining and area right-click adapters
     * (such as FTB Ultimine).
     */
    interface UltimineProvider {
        UltimineExecutionResult previewUltimineBreak(
                SyntheticPlayer companion,
                BlockPos pos,
                @Nullable String shape,
                @Nullable Direction direction,
                @Nullable String confirmationId
        );

        UltimineExecutionResult executeUltimineBreak(
                SyntheticPlayer companion,
                BlockPos pos,
                @Nullable String shape,
                @Nullable Direction direction,
                @Nullable String confirmationId
        );

        UltimineExecutionResult executeUltimineRightClick(
                SyntheticPlayer companion,
                BlockPos pos,
                InteractionHand hand,
                @Nullable String shape,
                @Nullable Direction face,
                @Nullable String confirmationId
        );

        void clearUltimineState(SyntheticPlayer companion);
    }

    record UltimineBlockEntry(
            BlockPos pos,
            String blockId
    ) {
    }

    record UltimineExecutionResult(
            boolean ok,
            String code,
            String message,
            String shape,
            List<UltimineBlockEntry> affectedBlocks,
            Map<String, Object> details
    ) {
        public UltimineExecutionResult {
            affectedBlocks = affectedBlocks == null ? List.of() : List.copyOf(affectedBlocks);
            details = details == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(details));
        }

        public static UltimineExecutionResult success(
                String shape,
                List<UltimineBlockEntry> affectedBlocks,
                Map<String, Object> details
        ) {
            return new UltimineExecutionResult(true, "ok", "OK", shape, affectedBlocks, details);
        }

        public static UltimineExecutionResult failure(
                String code,
                String message,
                @Nullable String shape,
                Map<String, Object> details
        ) {
            return new UltimineExecutionResult(
                    false,
                    code == null ? "ultimine_restricted" : code,
                    message == null ? "FTB Ultimine operation failed" : message,
                    shape == null ? "shapeless" : shape,
                    List.of(),
                    details
            );
        }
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
            SpellRegistry spellRegistry,
            FlightHierarchy flightHierarchy,
            SkillTreeRegistry skillTreeRegistry,
            WorldMemoryStore worldMemoryStore,
            ActionRunner actionRunner,
            SafetyGuard safetyGuard,
            IntSupplier storageNetworkScanRadius,
            DoubleSupplier combatSpellMinManaRatio,
            DoubleSupplier jetpackLandingReserveRatio,
            BooleanSupplier requireConfirmationForEndgameUpgrades
    ) {
    }
}

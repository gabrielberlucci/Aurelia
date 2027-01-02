package dev.aurelia.player;

import com.mojang.authlib.GameProfile;
import dev.aurelia.action.ActionRunner;
import dev.aurelia.action.AttackAction;
import dev.aurelia.action.BoardVehicleAction;
import dev.aurelia.action.ContainerTransferAction;
import dev.aurelia.action.CraftAction;
import dev.aurelia.action.DropAction;
import dev.aurelia.action.EatAction;
import dev.aurelia.action.EquipAction;
import dev.aurelia.action.FollowAction;
import dev.aurelia.action.InputPulseAction;
import dev.aurelia.action.InputPulseSpec;
import dev.aurelia.action.InteractAction;
import dev.aurelia.action.LookAction;
import dev.aurelia.action.MineAction;
import dev.aurelia.action.MoveAction;
import dev.aurelia.action.PlaceBlockAction;
import dev.aurelia.action.SleepAction;
import dev.aurelia.action.TeleportAction;
import dev.aurelia.action.TradeAction;
import dev.aurelia.action.UnequipAction;
import dev.aurelia.action.UseItemAction;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.autonomy.AutonomyIdleTracker;
import dev.aurelia.autonomy.OpportunityItem;
import dev.aurelia.autonomy.OpportunitySnapshotBuilder;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.builder.BlueprintManager;
import dev.aurelia.builder.BuildBlueprintAction;
import dev.aurelia.builder.BuildCheckpointStore;
import dev.aurelia.combat.CombatController;
import dev.aurelia.knowledge.ModpackKnowledgeService;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.WorldScanner;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.modapi.ModApiApprovalStore;
import dev.aurelia.modapi.ModApiBridge;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.network.IdentitySyncPayload;
import dev.aurelia.network.VisionCaptureRequestPayload;
import dev.aurelia.network.VisionCaptureResponsePayload;
import dev.aurelia.vision.VisionCaptureCoordinator;
import dev.aurelia.vision.VisionCaptureSpec;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.provider.NativeTeleportProvider;
import dev.aurelia.provider.SkillTreeRegistry;
import dev.aurelia.provider.SpellProvider;
import dev.aurelia.provider.SpellRegistry;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.provider.TeleportRegistry;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.ConfirmationManager;
import dev.aurelia.safety.PlayerBlockTracker;
import dev.aurelia.safety.RescuePolicy;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.skills.LuaSandboxEngine;
import dev.aurelia.skills.LuaStaticValidator;
import dev.aurelia.skills.MinecraftSkillHostBridge;
import dev.aurelia.skills.SkillRecord;
import dev.aurelia.skills.SkillRunAction;
import dev.aurelia.skills.SkillStore;
import dev.aurelia.storage.BaseChestIndexer;
import dev.aurelia.storage.BlockInspectionSupport;
import dev.aurelia.storage.BlockInspector;
import dev.aurelia.storage.ContainerInspector;
import dev.aurelia.storage.ItemComponentSupport;
import dev.aurelia.storage.UnifiedStorageService;
import dev.aurelia.survival.SurvivalReflexController;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Manages the single Muse synthetic companion lifecycle on a running {@link MinecraftServer}:
 * join/leave with vanilla {@code .dat} persistence, tick driving, damage/death alerts, safe respawn,
 * teleportation, world-state capture, and {@code /aurelia unstuck} safe-spot relocation.
 */
public final class CompanionSessionManager {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-session");
    private static final int UNSTUCK_HORIZONTAL_RADIUS = 8;
    private static final int UNSTUCK_MIN_DY = -2;
    private static final int UNSTUCK_MAX_DY = 8;
    private static final int SPAWN_NEAR_HORIZONTAL_RADIUS = 4;
    private static final int SPAWN_NEAR_MIN_DY = -2;
    private static final int SPAWN_NEAR_MAX_DY = 4;

    private final MinecraftServer server;
    private final IdentityStore identityStore;
    private final BridgeState bridgeState;
    private final AdapterRegistry adapterRegistry;
    private final CompanionCoopHandler coopHandler;
    private final ConfirmationManager confirmationManager;
    private final SafetyGuard safetyGuard;
    private final FlightHierarchy flightHierarchy;
    private final SkillTreeRegistry skillTreeRegistry;
    private final SpellRegistry spellRegistry;
    private final TeleportRegistry teleportRegistry;
    private final LocomotionController locomotionController;
    private final ActionRunner actionRunner;
    private final SurvivalReflexController survivalReflexController;
    private final CombatController combatController;
    private final WorldMemoryStore worldMemoryStore;
    private final UnifiedStorageService unifiedStorageService;
    private final UpgradeUiProvider.Registry upgradeUiRegistry;
    private final IntSupplier maxChunkRadiusSupplier;
    private final IntSupplier nearbyScanRadiusSupplier;
    private final BooleanSupplier destructiveDefaultSupplier;
    private final IntSupplier maxScanRadiusSupplier;
    private final BooleanSupplier preferNewFoodsSupplier;
    private final AutonomyIdleTracker autonomyIdleTracker;
    private final OpportunitySnapshotBuilder opportunitySnapshotBuilder;
    private final SkillStore skillStore;
    private final BooleanSupplier skillsEnabledSupplier;
    private final IntSupplier skillsInstructionsPerTickSupplier;
    private final LongSupplier skillsMaxTotalInstructionsSupplier;
    private final IntSupplier skillsDefaultMaxTicksSupplier;
    private final IntSupplier skillsMaxTraceStepsSupplier;
    private final IntSupplier skillsMaxChatMessagesSupplier;
    private final Supplier<ModpackKnowledgeService> knowledgeServiceSupplier;
    private volatile IntSupplier skillsDirectBlueprintMaxBlocksSupplier = () -> 64;
    @Nullable
    private volatile ModApiApprovalStore modApiApprovalStore;
    @Nullable
    private volatile ModApiBridge modApiBridge;
    private final AtomicInteger nextSkillRunId = new AtomicInteger(0);
    private final BlueprintManager blueprintManager;
    private final IntSupplier storageNetworkScanRadiusSupplier;
    private final DoubleSupplier combatSpellMinManaRatioSupplier;
    private final DoubleSupplier jetpackLandingReserveRatioSupplier;
    private final BooleanSupplier requireConfirmationForEndgameUpgradesSupplier;
    private final VisionCaptureCoordinator visionCaptureCoordinator = new VisionCaptureCoordinator();
    private final BooleanSupplier visionEnabledSupplier;
    private final IntSupplier visionDefaultMaxWidthSupplier;
    private final IntSupplier visionDefaultMaxHeightSupplier;
    private final IntSupplier visionMaxEncodedBytesSupplier;
    private final IntSupplier visionCaptureTimeoutMsSupplier;
    private final IntSupplier visionMinCooldownMsSupplier;
    private final BooleanSupplier autoRespawnSupplier;
    private final IntSupplier rescueCooldownSecondsSupplier;
    private final IntSupplier rescueCombatLockSecondsSupplier;
    @Nullable
    private volatile Boolean visionRuntimeOverride;
    private volatile long lastDamageAtMs = 0L;
    private volatile long lastStuckEventAtMs = 0L;
    private volatile long lastRescueAtMs = 0L;

    @Nullable
    private SyntheticPlayer activePlayer;
    @Nullable
    private SyntheticConnection activeConnection;
    @Nullable
    private volatile WorldStateSerializer.LastDeathData lastDeath;
    @Nullable
    private volatile SkillRecord.LastRunSummary lastSkillRun;

    public CompanionSessionManager(
            MinecraftServer server,
            IdentityStore identityStore,
            BridgeState bridgeState,
            AdapterRegistry adapterRegistry,
            Path skillsDirectory,
            IntSupplier maxChunkRadiusSupplier,
            IntSupplier nearbyScanRadiusSupplier,
            IntSupplier bedSearchRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            IntSupplier confirmationTimeoutSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            IntSupplier maxPathNodesSupplier,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            DoubleSupplier combatRadiusSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            BooleanSupplier skillsEnabledSupplier,
            IntSupplier skillsInstructionsPerTickSupplier,
            LongSupplier skillsMaxTotalInstructionsSupplier,
            IntSupplier skillsDefaultMaxTicksSupplier,
            IntSupplier skillsMaxTraceStepsSupplier,
            IntSupplier skillsMaxChatMessagesSupplier
    ) {
        this(
                server, identityStore, bridgeState, adapterRegistry, skillsDirectory,
                skillsDirectory.resolveSibling("schematics"), () -> null,
                maxChunkRadiusSupplier, nearbyScanRadiusSupplier, bedSearchRadiusSupplier,
                destructiveDefaultSupplier, confirmationTimeoutSupplier, rareItemsSupplier,
                maxPathNodesSupplier, maxScanRadiusSupplier, survivalEnabledSupplier,
                autoCombatSupplier, eatHungerThresholdSupplier, retreatHealthRatioSupplier,
                combatRadiusSupplier, preferNewFoodsSupplier, idleSnapshotSecondsSupplier,
                snapshotCooldownSecondsSupplier, maxOpportunitiesSupplier,
                skillsEnabledSupplier, skillsInstructionsPerTickSupplier,
                skillsMaxTotalInstructionsSupplier, skillsDefaultMaxTicksSupplier,
                skillsMaxTraceStepsSupplier, skillsMaxChatMessagesSupplier,
                () -> true, () -> 65536, () -> 4, () -> 16, () -> true, () -> 48.0
        );
    }

    public CompanionSessionManager(
            MinecraftServer server,
            IdentityStore identityStore,
            BridgeState bridgeState,
            AdapterRegistry adapterRegistry,
            Path skillsDirectory,
            Path schematicsDirectory,
            Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            IntSupplier maxChunkRadiusSupplier,
            IntSupplier nearbyScanRadiusSupplier,
            IntSupplier bedSearchRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            IntSupplier confirmationTimeoutSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            IntSupplier maxPathNodesSupplier,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            DoubleSupplier combatRadiusSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            BooleanSupplier skillsEnabledSupplier,
            IntSupplier skillsInstructionsPerTickSupplier,
            LongSupplier skillsMaxTotalInstructionsSupplier,
            IntSupplier skillsDefaultMaxTicksSupplier,
            IntSupplier skillsMaxTraceStepsSupplier,
            IntSupplier skillsMaxChatMessagesSupplier,
            BooleanSupplier builderEnabledSupplier,
            IntSupplier builderMaxBlocksSupplier,
            IntSupplier builderPlaceCooldownTicksSupplier,
            IntSupplier builderCheckpointEveryBlocksSupplier,
            BooleanSupplier builderRequirePreviewConfirmationSupplier,
            DoubleSupplier builderRestockMaxDistanceSupplier
    ) {
        this(
                server, identityStore, bridgeState, adapterRegistry, skillsDirectory,
                schematicsDirectory, knowledgeServiceSupplier,
                maxChunkRadiusSupplier, nearbyScanRadiusSupplier, bedSearchRadiusSupplier,
                destructiveDefaultSupplier, confirmationTimeoutSupplier, rareItemsSupplier,
                maxPathNodesSupplier, maxScanRadiusSupplier, survivalEnabledSupplier,
                autoCombatSupplier, eatHungerThresholdSupplier, retreatHealthRatioSupplier,
                combatRadiusSupplier, preferNewFoodsSupplier, idleSnapshotSecondsSupplier,
                snapshotCooldownSecondsSupplier, maxOpportunitiesSupplier,
                skillsEnabledSupplier, skillsInstructionsPerTickSupplier,
                skillsMaxTotalInstructionsSupplier, skillsDefaultMaxTicksSupplier,
                skillsMaxTraceStepsSupplier, skillsMaxChatMessagesSupplier,
                builderEnabledSupplier, builderMaxBlocksSupplier,
                builderPlaceCooldownTicksSupplier, builderCheckpointEveryBlocksSupplier,
                builderRequirePreviewConfirmationSupplier, builderRestockMaxDistanceSupplier,
                () -> 24, () -> 0.20
        );
    }

    public CompanionSessionManager(
            MinecraftServer server,
            IdentityStore identityStore,
            BridgeState bridgeState,
            AdapterRegistry adapterRegistry,
            Path skillsDirectory,
            Path schematicsDirectory,
            Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            IntSupplier maxChunkRadiusSupplier,
            IntSupplier nearbyScanRadiusSupplier,
            IntSupplier bedSearchRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            IntSupplier confirmationTimeoutSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            IntSupplier maxPathNodesSupplier,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            DoubleSupplier combatRadiusSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            BooleanSupplier skillsEnabledSupplier,
            IntSupplier skillsInstructionsPerTickSupplier,
            LongSupplier skillsMaxTotalInstructionsSupplier,
            IntSupplier skillsDefaultMaxTicksSupplier,
            IntSupplier skillsMaxTraceStepsSupplier,
            IntSupplier skillsMaxChatMessagesSupplier,
            BooleanSupplier builderEnabledSupplier,
            IntSupplier builderMaxBlocksSupplier,
            IntSupplier builderPlaceCooldownTicksSupplier,
            IntSupplier builderCheckpointEveryBlocksSupplier,
            BooleanSupplier builderRequirePreviewConfirmationSupplier,
            DoubleSupplier builderRestockMaxDistanceSupplier,
            IntSupplier storageNetworkScanRadiusSupplier,
            DoubleSupplier combatSpellMinManaRatioSupplier
    ) {
        this(
                server, identityStore, bridgeState, adapterRegistry, skillsDirectory,
                schematicsDirectory, knowledgeServiceSupplier,
                maxChunkRadiusSupplier, nearbyScanRadiusSupplier, bedSearchRadiusSupplier,
                destructiveDefaultSupplier, confirmationTimeoutSupplier, rareItemsSupplier,
                maxPathNodesSupplier, maxScanRadiusSupplier, survivalEnabledSupplier,
                autoCombatSupplier, eatHungerThresholdSupplier, retreatHealthRatioSupplier,
                combatRadiusSupplier, preferNewFoodsSupplier, idleSnapshotSecondsSupplier,
                snapshotCooldownSecondsSupplier, maxOpportunitiesSupplier,
                skillsEnabledSupplier, skillsInstructionsPerTickSupplier,
                skillsMaxTotalInstructionsSupplier, skillsDefaultMaxTicksSupplier,
                skillsMaxTraceStepsSupplier, skillsMaxChatMessagesSupplier,
                builderEnabledSupplier, builderMaxBlocksSupplier,
                builderPlaceCooldownTicksSupplier, builderCheckpointEveryBlocksSupplier,
                builderRequirePreviewConfirmationSupplier, builderRestockMaxDistanceSupplier,
                storageNetworkScanRadiusSupplier, combatSpellMinManaRatioSupplier,
                () -> 0.15, () -> true
        );
    }

    public CompanionSessionManager(
            MinecraftServer server,
            IdentityStore identityStore,
            BridgeState bridgeState,
            AdapterRegistry adapterRegistry,
            Path skillsDirectory,
            Path schematicsDirectory,
            Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            IntSupplier maxChunkRadiusSupplier,
            IntSupplier nearbyScanRadiusSupplier,
            IntSupplier bedSearchRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            IntSupplier confirmationTimeoutSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            IntSupplier maxPathNodesSupplier,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            DoubleSupplier combatRadiusSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            BooleanSupplier skillsEnabledSupplier,
            IntSupplier skillsInstructionsPerTickSupplier,
            LongSupplier skillsMaxTotalInstructionsSupplier,
            IntSupplier skillsDefaultMaxTicksSupplier,
            IntSupplier skillsMaxTraceStepsSupplier,
            IntSupplier skillsMaxChatMessagesSupplier,
            BooleanSupplier builderEnabledSupplier,
            IntSupplier builderMaxBlocksSupplier,
            IntSupplier builderPlaceCooldownTicksSupplier,
            IntSupplier builderCheckpointEveryBlocksSupplier,
            BooleanSupplier builderRequirePreviewConfirmationSupplier,
            DoubleSupplier builderRestockMaxDistanceSupplier,
            IntSupplier storageNetworkScanRadiusSupplier,
            DoubleSupplier combatSpellMinManaRatioSupplier,
            DoubleSupplier jetpackLandingReserveRatioSupplier,
            BooleanSupplier requireConfirmationForEndgameUpgradesSupplier
    ) {
        this(
                server, identityStore, bridgeState, adapterRegistry, skillsDirectory,
                schematicsDirectory, knowledgeServiceSupplier,
                maxChunkRadiusSupplier, nearbyScanRadiusSupplier, bedSearchRadiusSupplier,
                destructiveDefaultSupplier, confirmationTimeoutSupplier, rareItemsSupplier,
                maxPathNodesSupplier, maxScanRadiusSupplier, survivalEnabledSupplier,
                autoCombatSupplier, eatHungerThresholdSupplier, retreatHealthRatioSupplier,
                combatRadiusSupplier, preferNewFoodsSupplier, idleSnapshotSecondsSupplier,
                snapshotCooldownSecondsSupplier, maxOpportunitiesSupplier,
                skillsEnabledSupplier, skillsInstructionsPerTickSupplier,
                skillsMaxTotalInstructionsSupplier, skillsDefaultMaxTicksSupplier,
                skillsMaxTraceStepsSupplier, skillsMaxChatMessagesSupplier,
                builderEnabledSupplier, builderMaxBlocksSupplier,
                builderPlaceCooldownTicksSupplier, builderCheckpointEveryBlocksSupplier,
                builderRequirePreviewConfirmationSupplier, builderRestockMaxDistanceSupplier,
                storageNetworkScanRadiusSupplier, combatSpellMinManaRatioSupplier,
                jetpackLandingReserveRatioSupplier, requireConfirmationForEndgameUpgradesSupplier,
                () -> true, () -> 640, () -> 360, () -> 524288, () -> 5000, () -> 1000
        );
    }

    public CompanionSessionManager(
            MinecraftServer server,
            IdentityStore identityStore,
            BridgeState bridgeState,
            AdapterRegistry adapterRegistry,
            Path skillsDirectory,
            Path schematicsDirectory,
            Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            IntSupplier maxChunkRadiusSupplier,
            IntSupplier nearbyScanRadiusSupplier,
            IntSupplier bedSearchRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            IntSupplier confirmationTimeoutSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            IntSupplier maxPathNodesSupplier,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            DoubleSupplier combatRadiusSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            BooleanSupplier skillsEnabledSupplier,
            IntSupplier skillsInstructionsPerTickSupplier,
            LongSupplier skillsMaxTotalInstructionsSupplier,
            IntSupplier skillsDefaultMaxTicksSupplier,
            IntSupplier skillsMaxTraceStepsSupplier,
            IntSupplier skillsMaxChatMessagesSupplier,
            BooleanSupplier builderEnabledSupplier,
            IntSupplier builderMaxBlocksSupplier,
            IntSupplier builderPlaceCooldownTicksSupplier,
            IntSupplier builderCheckpointEveryBlocksSupplier,
            BooleanSupplier builderRequirePreviewConfirmationSupplier,
            DoubleSupplier builderRestockMaxDistanceSupplier,
            IntSupplier storageNetworkScanRadiusSupplier,
            DoubleSupplier combatSpellMinManaRatioSupplier,
            DoubleSupplier jetpackLandingReserveRatioSupplier,
            BooleanSupplier requireConfirmationForEndgameUpgradesSupplier,
            BooleanSupplier visionEnabledSupplier,
            IntSupplier visionDefaultMaxWidthSupplier,
            IntSupplier visionDefaultMaxHeightSupplier,
            IntSupplier visionMaxEncodedBytesSupplier,
            IntSupplier visionCaptureTimeoutMsSupplier,
            IntSupplier visionMinCooldownMsSupplier
    ) {
        this(
                server, identityStore, bridgeState, adapterRegistry, skillsDirectory,
                schematicsDirectory, knowledgeServiceSupplier,
                maxChunkRadiusSupplier, nearbyScanRadiusSupplier, bedSearchRadiusSupplier,
                destructiveDefaultSupplier, confirmationTimeoutSupplier, rareItemsSupplier,
                maxPathNodesSupplier, maxScanRadiusSupplier, survivalEnabledSupplier,
                autoCombatSupplier, eatHungerThresholdSupplier, retreatHealthRatioSupplier,
                combatRadiusSupplier, preferNewFoodsSupplier, idleSnapshotSecondsSupplier,
                snapshotCooldownSecondsSupplier, maxOpportunitiesSupplier,
                skillsEnabledSupplier, skillsInstructionsPerTickSupplier,
                skillsMaxTotalInstructionsSupplier, skillsDefaultMaxTicksSupplier,
                skillsMaxTraceStepsSupplier, skillsMaxChatMessagesSupplier,
                builderEnabledSupplier, builderMaxBlocksSupplier,
                builderPlaceCooldownTicksSupplier, builderCheckpointEveryBlocksSupplier,
                builderRequirePreviewConfirmationSupplier, builderRestockMaxDistanceSupplier,
                storageNetworkScanRadiusSupplier, combatSpellMinManaRatioSupplier,
                jetpackLandingReserveRatioSupplier, requireConfirmationForEndgameUpgradesSupplier,
                visionEnabledSupplier, visionDefaultMaxWidthSupplier, visionDefaultMaxHeightSupplier,
                visionMaxEncodedBytesSupplier, visionCaptureTimeoutMsSupplier, visionMinCooldownMsSupplier,
                () -> false, () -> 120, () -> 10
        );
    }

    public CompanionSessionManager(
            MinecraftServer server,
            IdentityStore identityStore,
            BridgeState bridgeState,
            AdapterRegistry adapterRegistry,
            Path skillsDirectory,
            Path schematicsDirectory,
            Supplier<ModpackKnowledgeService> knowledgeServiceSupplier,
            IntSupplier maxChunkRadiusSupplier,
            IntSupplier nearbyScanRadiusSupplier,
            IntSupplier bedSearchRadiusSupplier,
            BooleanSupplier destructiveDefaultSupplier,
            IntSupplier confirmationTimeoutSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            IntSupplier maxPathNodesSupplier,
            IntSupplier maxScanRadiusSupplier,
            BooleanSupplier survivalEnabledSupplier,
            BooleanSupplier autoCombatSupplier,
            IntSupplier eatHungerThresholdSupplier,
            DoubleSupplier retreatHealthRatioSupplier,
            DoubleSupplier combatRadiusSupplier,
            BooleanSupplier preferNewFoodsSupplier,
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier,
            IntSupplier maxOpportunitiesSupplier,
            BooleanSupplier skillsEnabledSupplier,
            IntSupplier skillsInstructionsPerTickSupplier,
            LongSupplier skillsMaxTotalInstructionsSupplier,
            IntSupplier skillsDefaultMaxTicksSupplier,
            IntSupplier skillsMaxTraceStepsSupplier,
            IntSupplier skillsMaxChatMessagesSupplier,
            BooleanSupplier builderEnabledSupplier,
            IntSupplier builderMaxBlocksSupplier,
            IntSupplier builderPlaceCooldownTicksSupplier,
            IntSupplier builderCheckpointEveryBlocksSupplier,
            BooleanSupplier builderRequirePreviewConfirmationSupplier,
            DoubleSupplier builderRestockMaxDistanceSupplier,
            IntSupplier storageNetworkScanRadiusSupplier,
            DoubleSupplier combatSpellMinManaRatioSupplier,
            DoubleSupplier jetpackLandingReserveRatioSupplier,
            BooleanSupplier requireConfirmationForEndgameUpgradesSupplier,
            BooleanSupplier visionEnabledSupplier,
            IntSupplier visionDefaultMaxWidthSupplier,
            IntSupplier visionDefaultMaxHeightSupplier,
            IntSupplier visionMaxEncodedBytesSupplier,
            IntSupplier visionCaptureTimeoutMsSupplier,
            IntSupplier visionMinCooldownMsSupplier,
            BooleanSupplier autoRespawnSupplier,
            IntSupplier rescueCooldownSecondsSupplier,
            IntSupplier rescueCombatLockSecondsSupplier
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.identityStore = Objects.requireNonNull(identityStore, "identityStore");
        this.bridgeState = Objects.requireNonNull(bridgeState, "bridgeState");
        this.adapterRegistry = Objects.requireNonNull(adapterRegistry, "adapterRegistry");
        this.maxChunkRadiusSupplier = Objects.requireNonNull(maxChunkRadiusSupplier, "maxChunkRadiusSupplier");
        this.nearbyScanRadiusSupplier = Objects.requireNonNull(nearbyScanRadiusSupplier, "nearbyScanRadiusSupplier");
        this.destructiveDefaultSupplier = Objects.requireNonNull(destructiveDefaultSupplier, "destructiveDefaultSupplier");
        this.maxScanRadiusSupplier = Objects.requireNonNull(maxScanRadiusSupplier, "maxScanRadiusSupplier");
        this.preferNewFoodsSupplier = Objects.requireNonNull(preferNewFoodsSupplier, "preferNewFoodsSupplier");
        this.storageNetworkScanRadiusSupplier = Objects.requireNonNull(storageNetworkScanRadiusSupplier, "storageNetworkScanRadiusSupplier");
        this.combatSpellMinManaRatioSupplier = Objects.requireNonNull(combatSpellMinManaRatioSupplier, "combatSpellMinManaRatioSupplier");
        this.jetpackLandingReserveRatioSupplier = Objects.requireNonNull(jetpackLandingReserveRatioSupplier, "jetpackLandingReserveRatioSupplier");
        this.requireConfirmationForEndgameUpgradesSupplier = Objects.requireNonNull(
                requireConfirmationForEndgameUpgradesSupplier, "requireConfirmationForEndgameUpgradesSupplier");
        this.visionEnabledSupplier = Objects.requireNonNull(visionEnabledSupplier, "visionEnabledSupplier");
        this.visionDefaultMaxWidthSupplier = Objects.requireNonNull(visionDefaultMaxWidthSupplier, "visionDefaultMaxWidthSupplier");
        this.visionDefaultMaxHeightSupplier = Objects.requireNonNull(visionDefaultMaxHeightSupplier, "visionDefaultMaxHeightSupplier");
        this.visionMaxEncodedBytesSupplier = Objects.requireNonNull(visionMaxEncodedBytesSupplier, "visionMaxEncodedBytesSupplier");
        this.visionCaptureTimeoutMsSupplier = Objects.requireNonNull(visionCaptureTimeoutMsSupplier, "visionCaptureTimeoutMsSupplier");
        this.visionMinCooldownMsSupplier = Objects.requireNonNull(visionMinCooldownMsSupplier, "visionMinCooldownMsSupplier");
        this.autoRespawnSupplier = Objects.requireNonNull(autoRespawnSupplier, "autoRespawnSupplier");
        this.rescueCooldownSecondsSupplier = Objects.requireNonNull(rescueCooldownSecondsSupplier, "rescueCooldownSecondsSupplier");
        this.rescueCombatLockSecondsSupplier = Objects.requireNonNull(rescueCombatLockSecondsSupplier, "rescueCombatLockSecondsSupplier");
        this.coopHandler = new CompanionCoopHandler(server, Objects.requireNonNull(bedSearchRadiusSupplier, "bedSearchRadiusSupplier"));
        this.coopHandler.setBrainActivityTracker(bridgeState.brainActivityTracker());
        this.coopHandler.setEventQueue(bridgeState.eventQueue());
        this.confirmationManager = new ConfirmationManager(
                bridgeState.eventQueue(),
                Objects.requireNonNull(confirmationTimeoutSupplier, "confirmationTimeoutSupplier")
        );
        this.safetyGuard = new SafetyGuard(
                bridgeState::isTrustedMode,
                Objects.requireNonNull(rareItemsSupplier, "rareItemsSupplier"),
                this.confirmationManager,
                this::checkChunkClaim,
                this::isPlayerPlacedBlock
        );
        this.flightHierarchy = FlightHierarchy.createDefault(this.safetyGuard);
        this.skillTreeRegistry = new SkillTreeRegistry();
        this.spellRegistry = new SpellRegistry();
        this.teleportRegistry = new TeleportRegistry();
        this.teleportRegistry.register(new NativeTeleportProvider(this.safetyGuard));
        this.locomotionController = new LocomotionController(
                this.safetyGuard,
                this.flightHierarchy,
                Objects.requireNonNull(maxPathNodesSupplier, "maxPathNodesSupplier")
        );
        this.actionRunner = new ActionRunner(
                server,
                bridgeState,
                this.safetyGuard,
                this.locomotionController,
                this.flightHierarchy,
                this.coopHandler
        );
        this.actionRunner.setStuckListener(() -> this.lastStuckEventAtMs = System.currentTimeMillis());
        this.survivalReflexController = new SurvivalReflexController(
                bridgeState,
                Objects.requireNonNull(survivalEnabledSupplier, "survivalEnabledSupplier"),
                Objects.requireNonNull(eatHungerThresholdSupplier, "eatHungerThresholdSupplier"),
                Objects.requireNonNull(retreatHealthRatioSupplier, "retreatHealthRatioSupplier"),
                Objects.requireNonNull(preferNewFoodsSupplier, "preferNewFoodsSupplier")
        );
        this.combatController = new CombatController(
                bridgeState,
                this.spellRegistry,
                survivalEnabledSupplier,
                Objects.requireNonNull(autoCombatSupplier, "autoCombatSupplier"),
                Objects.requireNonNull(combatRadiusSupplier, "combatRadiusSupplier"),
                retreatHealthRatioSupplier
        );
        Path memoryPath = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(WorldMemoryStore.FILE_NAME);
        this.worldMemoryStore = new WorldMemoryStore(memoryPath);
        this.worldMemoryStore.load();
        this.worldMemoryStore.latestDeath().ifPresent(entry ->
                this.lastDeath = new WorldStateSerializer.LastDeathData(
                        entry.dimension(), entry.x(), entry.y(), entry.z(), entry.cause(), entry.timestamp()
                )
        );
        this.unifiedStorageService = new UnifiedStorageService(this.worldMemoryStore);
        this.coopHandler.setUnifiedStorageService(this.unifiedStorageService);
        this.coopHandler.setAdapterRegistry(this.adapterRegistry);
        this.upgradeUiRegistry = new UpgradeUiProvider.Registry();
        this.autonomyIdleTracker = new AutonomyIdleTracker(
                Objects.requireNonNull(idleSnapshotSecondsSupplier, "idleSnapshotSecondsSupplier"),
                Objects.requireNonNull(snapshotCooldownSecondsSupplier, "snapshotCooldownSecondsSupplier")
        );
        this.coopHandler.setAutonomyIdleTracker(this.autonomyIdleTracker);
        this.opportunitySnapshotBuilder = new OpportunitySnapshotBuilder(
                this.adapterRegistry,
                this.unifiedStorageService,
                this.worldMemoryStore,
                this.confirmationManager,
                this.survivalReflexController.foodSelector(),
                rareItemsSupplier,
                preferNewFoodsSupplier,
                Objects.requireNonNull(maxOpportunitiesSupplier, "maxOpportunitiesSupplier"),
                this.skillTreeRegistry
        );
        this.skillStore = new SkillStore(Objects.requireNonNull(skillsDirectory, "skillsDirectory"));
        this.skillStore.load();
        this.skillsEnabledSupplier = Objects.requireNonNull(skillsEnabledSupplier, "skillsEnabledSupplier");
        this.skillsInstructionsPerTickSupplier = Objects.requireNonNull(skillsInstructionsPerTickSupplier, "skillsInstructionsPerTickSupplier");
        this.skillsMaxTotalInstructionsSupplier = Objects.requireNonNull(skillsMaxTotalInstructionsSupplier, "skillsMaxTotalInstructionsSupplier");
        this.skillsDefaultMaxTicksSupplier = Objects.requireNonNull(skillsDefaultMaxTicksSupplier, "skillsDefaultMaxTicksSupplier");
        this.skillsMaxTraceStepsSupplier = Objects.requireNonNull(skillsMaxTraceStepsSupplier, "skillsMaxTraceStepsSupplier");
        this.skillsMaxChatMessagesSupplier = Objects.requireNonNull(skillsMaxChatMessagesSupplier, "skillsMaxChatMessagesSupplier");
        this.knowledgeServiceSupplier = Objects.requireNonNull(knowledgeServiceSupplier, "knowledgeServiceSupplier");
        Path checkpointsPath = server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(BuildCheckpointStore.FILE_NAME);
        this.blueprintManager = new BlueprintManager(
                server,
                Objects.requireNonNull(schematicsDirectory, "schematicsDirectory"),
                checkpointsPath,
                bridgeState,
                this.safetyGuard,
                this.confirmationManager,
                this.actionRunner,
                this.unifiedStorageService,
                this.worldMemoryStore,
                Objects.requireNonNull(knowledgeServiceSupplier, "knowledgeServiceSupplier"),
                Objects.requireNonNull(builderEnabledSupplier, "builderEnabledSupplier"),
                Objects.requireNonNull(builderMaxBlocksSupplier, "builderMaxBlocksSupplier"),
                Objects.requireNonNull(builderPlaceCooldownTicksSupplier, "builderPlaceCooldownTicksSupplier"),
                Objects.requireNonNull(builderCheckpointEveryBlocksSupplier, "builderCheckpointEveryBlocksSupplier"),
                Objects.requireNonNull(builderRequirePreviewConfirmationSupplier, "builderRequirePreviewConfirmationSupplier"),
                Objects.requireNonNull(builderRestockMaxDistanceSupplier, "builderRestockMaxDistanceSupplier")
        );
    }

    public TeleportRegistry teleportRegistry() {
        return teleportRegistry;
    }

    public void setSkillsDirectBlueprintMaxBlocksSupplier(@Nullable IntSupplier supplier) {
        this.skillsDirectBlueprintMaxBlocksSupplier = supplier != null ? supplier : () -> 64;
    }

    public void configureModApi(
            Path approvalsFile,
            BooleanSupplier enabledSupplier,
            BooleanSupplier requireApprovalSupplier,
            BooleanSupplier allowReadOnlyGettersSupplier,
            BooleanSupplier blockSuspectedCheatMethodsSupplier,
            IntSupplier maxDiscoverMethodsSupplier
    ) {
        ModApiApprovalStore store = new ModApiApprovalStore(approvalsFile);
        store.load();
        this.modApiApprovalStore = store;
        this.modApiBridge = new ModApiBridge(
                this.server,
                store,
                this.safetyGuard,
                this.bridgeState.eventQueue(),
                enabledSupplier,
                requireApprovalSupplier,
                allowReadOnlyGettersSupplier,
                blockSuspectedCheatMethodsSupplier,
                maxDiscoverMethodsSupplier
        );
    }

    public Map<String, Object> inspectBlockApi(BridgeState.BlockApiInspectRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        ModApiBridge bridge = this.modApiBridge;
        if (bridge == null) {
            return ErrorHintPolicy.withHint(Map.of(
                    "ok", false, "error", "mod_api_unavailable", "message", "Mod API Bridge is not initialized"));
        }
        return bridge.inspectBlockApi(companion, request);
    }

    public Map<String, Object> invokeBlockApi(BridgeState.BlockApiInvokeRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        ModApiBridge bridge = this.modApiBridge;
        if (bridge == null) {
            return ErrorHintPolicy.withHint(Map.of(
                    "ok", false, "error", "mod_api_unavailable", "message", "Mod API Bridge is not initialized"));
        }
        return bridge.invokeBlockApi(companion, request);
    }

    public Map<String, Object> listModApiApprovals() {
        ModApiApprovalStore store = this.modApiApprovalStore;
        if (store == null) {
            return Map.of("ok", true, "approved_count", 0, "pending_count", 0, "approved", List.of(), "pending", List.of());
        }
        return store.snapshotPublicMap();
    }

    public Map<String, Object> approveModApiOnce(String id, String actor) {
        return resolveModApi(id, actor, "once");
    }

    public Map<String, Object> approveModApiAlways(String id, String actor) {
        return resolveModApi(id, actor, "always");
    }

    public Map<String, Object> denyModApi(String id, String actor) {
        return resolveModApi(id, actor, "deny");
    }

    private Map<String, Object> resolveModApi(String id, String actor, String mode) {
        ModApiApprovalStore store = this.modApiApprovalStore;
        ModApiBridge bridge = this.modApiBridge;
        if (store == null || bridge == null) {
            return ErrorHintPolicy.withHint(Map.of("ok", false, "error", "mod_api_unavailable"));
        }
        ModApiApprovalStore.ResolutionResult res = switch (mode) {
            case "once" -> store.approveOnce(id, actor);
            case "always" -> store.approveAlways(id, actor);
            default -> store.deny(id, actor);
        };
        if (!res.ok()) {
            return ErrorHintPolicy.withHint(Map.of("ok", false, "error", res.errorCode()));
        }
        bridge.publishApprovalResolved(
                res.request().id(),
                res.request().signature(),
                res.status(),
                res.approved(),
                res.permanent(),
                res.resolvedBy()
        );
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("approval_id", res.request().id());
        body.put("signature", res.request().signature());
        body.put("method", res.request().method());
        body.put("status", res.status());
        body.put("approved", res.approved());
        body.put("permanent", res.permanent());
        return body;
    }

    public boolean revokeModApi(String signature) {
        ModApiApprovalStore store = this.modApiApprovalStore;
        return store != null && store.revoke(signature);
    }

    public int clearModApiApprovals() {
        ModApiApprovalStore store = this.modApiApprovalStore;
        return store != null ? store.clearAll() : 0;
    }

    public SkillTreeRegistry skillTreeRegistry() {
        return skillTreeRegistry;
    }

    public MuseModAdapter.ProviderContext providerContext() {
        return new MuseModAdapter.ProviderContext(
                this.adapterRegistry,
                this.unifiedStorageService,
                this.upgradeUiRegistry,
                this.teleportRegistry,
                this.spellRegistry,
                this.flightHierarchy,
                this.skillTreeRegistry,
                this.worldMemoryStore,
                this.actionRunner,
                this.safetyGuard,
                this.storageNetworkScanRadiusSupplier,
                this.combatSpellMinManaRatioSupplier,
                this.jetpackLandingReserveRatioSupplier,
                this.requireConfirmationForEndgameUpgradesSupplier
        );
    }

    public boolean isOnline() {
        return activePlayer != null && !activePlayer.isRemoved() && !activePlayer.hasDisconnected();
    }

    @Nullable
    public SyntheticPlayer activePlayer() {
        return isOnline() ? activePlayer : null;
    }

    public IdentityStore identityStore() {
        return identityStore;
    }

    public String activeUsername() {
        SyntheticPlayer player = activePlayer();
        if (player != null) {
            return player.companionUsername();
        }
        return identityStore.current().username();
    }

    /**
     * Spawns Muse into the world if offline, loading her persisted {@code .dat} file if present,
     * or spawning her near the host player on first join. Idempotent if already online.
     */
    public BridgeState.SessionJoinResult join(String reason) {
        SyntheticPlayer existing = activePlayer();
        if (existing != null) {
            return new BridgeState.SessionJoinResult(
                    true,
                    true,
                    existing.getUUID().toString(),
                    existing.companionUsername(),
                    existing.serverLevel().dimension().location().toString(),
                    round2(existing.getX()),
                    round2(existing.getY()),
                    round2(existing.getZ()),
                    false,
                    bridgeState.eventQueue().latestEventId()
            );
        }

        IdentityStore.IdentityProfile profile = identityStore.loadOrCreate();
        boolean hasSavedData = hasExistingPlayerData(profile.uuid());

        SyntheticPlayer spawned = spawnIntoServer(profile);

        if (!hasSavedData) {
            relocateFirstJoin(spawned);
        }

        bridgeState.setCompanionOnline(true);

        // Sync identity/skin, expressions, HUD status, and optional mod adapters (e.g., FTB Teams)
        AureliaPayloads.broadcastToRealPlayers(server, IdentitySyncPayload.fromProfile(profile));
        bridgeState.brainActivityTracker().onSessionJoin();
        coopHandler.onCompanionJoined(spawned);
        adapterRegistry.dispatchCompanionJoin(spawned, server);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", profile.uuid().toString());
        payload.put("username", profile.username());
        payload.put("dimension", spawned.serverLevel().dimension().location().toString());
        payload.put("x", round2(spawned.getX()));
        payload.put("y", round2(spawned.getY()));
        payload.put("z", round2(spawned.getZ()));
        payload.put("restored_from_save", hasSavedData);
        payload.put("reason", reason == null ? "unknown" : reason);
        EventQueue.BridgeEvent event = bridgeState.eventQueue().publish("companion_joined", payload);

        LOGGER.info(
                "Companion {} ({}) joined in {} at ({}, {}, {}) restoredFromSave={}",
                profile.username(),
                profile.uuid(),
                spawned.serverLevel().dimension().location(),
                round2(spawned.getX()),
                round2(spawned.getY()),
                round2(spawned.getZ()),
                hasSavedData
        );

        return new BridgeState.SessionJoinResult(
                true,
                false,
                profile.uuid().toString(),
                profile.username(),
                spawned.serverLevel().dimension().location().toString(),
                round2(spawned.getX()),
                round2(spawned.getY()),
                round2(spawned.getZ()),
                hasSavedData,
                event.id()
        );
    }

    /**
     * Cleanly saves Muse's vanilla {@code .dat} data and disconnects her from the server.
     * Idempotent if already offline.
     */
    public BridgeState.SessionLeaveResult leave(String reason) {
        SyntheticPlayer player = activePlayer;
        SyntheticConnection connection = activeConnection;
        IdentityStore.IdentityProfile profile = identityStore.current();

        if (player == null) {
            if ("server_stopping".equals(reason)) {
                visionCaptureCoordinator.cancelAll("server_stopping", "Server is stopping");
            }
            bridgeState.setCompanionOnline(false);
            return new BridgeState.SessionLeaveResult(
                    false,
                    true,
                    profile.uuid().toString(),
                    profile.username(),
                    bridgeState.eventQueue().latestEventId()
            );
        }

        String dimension = player.serverLevel().dimension().location().toString();
        double x = round2(player.getX());
        double y = round2(player.getY());
        double z = round2(player.getZ());

        activePlayer = null;
        activeConnection = null;
        bridgeState.setCompanionOnline(false);
        autonomyIdleTracker.resetAll();
        bridgeState.setLatestOpportunitySnapshot(null);

        if ("server_stopping".equals(reason)) {
            visionCaptureCoordinator.cancelAll("server_stopping", "Server is stopping");
        }
        survivalReflexController.reset(player);
        combatController.reset(player);
        blueprintManager.flushOnShutdown(player);
        actionRunner.stop(player, "companion_left");
        worldMemoryStore.flushIfDirty();
        adapterRegistry.dispatchCompanionLeave(player, server);
        coopHandler.onCompanionLeft(profile.uuid());
        bridgeState.brainActivityTracker().onSessionLeave();

        try {
            server.getPlayerList().remove(player);
        } catch (Throwable t) {
            LOGGER.error("Error removing synthetic player {} during leave", profile.username(), t);
        } finally {
            if (connection != null) {
                connection.closeSynthetic();
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", profile.uuid().toString());
        payload.put("username", profile.username());
        payload.put("dimension", dimension);
        payload.put("x", x);
        payload.put("y", y);
        payload.put("z", z);
        payload.put("reason", reason == null ? "unknown" : reason);
        EventQueue.BridgeEvent event = bridgeState.eventQueue().publish("companion_left", payload);

        LOGGER.info(
                "Companion {} ({}) left from {} at ({}, {}, {}) reason={}",
                profile.username(),
                profile.uuid(),
                dimension,
                x,
                y,
                z,
                reason
        );

        return new BridgeState.SessionLeaveResult(
                false,
                false,
                profile.uuid().toString(),
                profile.username(),
                event.id()
        );
    }

    /**
     * Drives safety confirmation expiry, 20 TPS action execution, synthetic server ticking,
     * co-op handlers, and safe death respawn on each server tick.
     */
    public void onServerTick() {
        confirmationManager.tickExpiry();
        if (server.getTickCount() % 20 == 0) {
            visionCaptureCoordinator.pruneExpired();
            ModApiApprovalStore store = this.modApiApprovalStore;
            ModApiBridge bridge = this.modApiBridge;
            if (store != null && bridge != null) {
                for (ModApiApprovalStore.PendingApprovalRecord expired : store.tickExpiry()) {
                    bridge.publishApprovalResolved(expired.id(), expired.signature(), "expired", false, false, "timeout");
                }
            }
        }
        SyntheticPlayer player = activePlayer;
        if (player == null) {
            return;
        }
        if (player.isDeadOrDying() || player.isAwaitingRespawn()) {
            if (autoRespawnSupplier.getAsBoolean() && player.isAwaitingRespawn()) {
                respawnCompanion(player, "auto_respawn");
            } else if (player.isDeadOrDying()) {
                player.tickSyntheticServer();
            }
            return;
        }
        if (player.isRemoved() || player.hasDisconnected()) {
            return;
        }
        CombatController.ThreatScan threats = combatController.scanThreats(player);
        SurvivalReflexController.ReflexTickResult reflex = survivalReflexController.tick(
                player,
                actionRunner,
                locomotionController,
                safetyGuard,
                coopHandler,
                combatController.isCombatActive(),
                threats.hasRetreatThreat(),
                threats.imminentCreeper(),
                threats.nearestThreatPos()
        );
        CombatController.CombatTickResult combat = combatController.tick(
                player,
                actionRunner,
                locomotionController,
                coopHandler,
                reflex,
                threats
        );
        if (!reflex.tookMovementControl() && !combat.active()) {
            actionRunner.tick(player);
        }
        player.tickSyntheticServer();
        coopHandler.tick(player);

        boolean hasActiveAction = bridgeState.activeActionSummary() != null;
        boolean survivalEmergency = reflex.tookMovementControl()
                || survivalReflexController.isRetreating()
                || player.isInLava()
                || player.isOnFire();
        boolean isPartnerMode = bridgeState.autonomyMode() == BridgeState.AutonomyMode.PARTNER;
        if (autonomyIdleTracker.tick(
                true,
                bridgeState.isWorldPaused(),
                isPartnerMode,
                hasActiveAction,
                combat.active(),
                survivalEmergency
        )) {
            emitOpportunitySnapshot("idle_timer");
        }
    }

    /**
     * Synchronizes identity/skin and HUD status to a newly logged-in real player and notifies
     * optional adapters (such as {@code FtbTeamsAdapter}) if Muse is already online.
     */
    public void onRealPlayerLoggedIn(ServerPlayer realPlayer) {
        if (realPlayer == null || realPlayer instanceof SyntheticPlayer) {
            return;
        }
        IdentityStore.IdentityProfile profile = identityStore.current();
        AureliaPayloads.sendToRealPlayer(realPlayer, IdentitySyncPayload.fromProfile(profile));
        SyntheticPlayer companion = activePlayer();
        coopHandler.syncStatusToPlayer(realPlayer, profile.uuid(), companion != null);
        if (companion != null) {
            adapterRegistry.dispatchRealPlayerJoin(realPlayer, companion, server);
        }
    }

    public void onRealPlayerLoggedOut(ServerPlayer realPlayer) {
        if (realPlayer == null || realPlayer instanceof SyntheticPlayer) {
            return;
        }
        visionCaptureCoordinator.cancelForPlayer(realPlayer.getUUID());
        coopHandler.onRealPlayerLoggedOut(realPlayer);
    }

    public boolean isVisionEnabled() {
        Boolean override = visionRuntimeOverride;
        return override != null ? override : visionEnabledSupplier.getAsBoolean();
    }

    public void setVisionEnabled(boolean enabled) {
        visionRuntimeOverride = enabled;
        if (!enabled) {
            visionCaptureCoordinator.cancelAll("vision_disabled_on_server", "Vision capture was disabled on server");
        }
    }

    public Map<String, Object> visionStatusSummary() {
        int visionCapableClients = 0;
        if (server.getPlayerList() != null) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (AureliaPayloads.hasVisionChannel(player)) {
                    visionCapableClients++;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", isVisionEnabled());
        out.put("vision_capable_clients", visionCapableClients);
        out.put("pending_captures", visionCaptureCoordinator.pendingCount());
        out.put("cached_hotkey_shares", visionCaptureCoordinator.cachedHotkeyCount());
        return out;
    }

    public CompletableFuture<Map<String, Object>> requestPlayerViewCapture(BridgeState.VisionCaptureRequest request) {
        if (!isVisionEnabled()) {
            return CompletableFuture.completedFuture(
                    VisionCaptureCoordinator.VisionCaptureOutcome.error(
                            false,
                            "vision_disabled_on_server",
                            "Player vision capture is disabled on this server ([vision].enabled = false or /aurelia vision disable)"
                    ).toResponseMap()
            );
        }

        VisionCaptureSpec spec;
        try {
            spec = VisionCaptureSpec.normalize(
                    request.player(),
                    request.maxWidth(),
                    request.maxHeight(),
                    request.format(),
                    request.quality(),
                    request.timeoutMs(),
                    request.reason(),
                    request.captureId(),
                    request.useLatestShared(),
                    visionDefaultMaxWidthSupplier.getAsInt(),
                    visionDefaultMaxHeightSupplier.getAsInt(),
                    visionCaptureTimeoutMsSupplier.getAsInt()
            );
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(
                    VisionCaptureCoordinator.VisionCaptureOutcome.error(
                            true,
                            "invalid_request",
                            e.getMessage()
                    ).toResponseMap()
            );
        }

        if (spec.captureId() != null || spec.useLatestShared()) {
            return CompletableFuture.completedFuture(
                    visionCaptureCoordinator.lookupHotkeyCapture(spec.captureId(), spec.useLatestShared()).toResponseMap()
            );
        }

        ServerPlayer target = selectVisionTargetPlayer(spec.player());
        if (target == null) {
            if (spec.player() != null) {
                boolean existsWithoutChannel = findOnlineRealPlayer(spec.player()) != null;
                if (existsWithoutChannel) {
                    return CompletableFuture.completedFuture(
                            VisionCaptureCoordinator.VisionCaptureOutcome.error(
                                    false,
                                    "no_vision_capable_client",
                                    "Player '" + spec.player() + "' does not have the optional Aurelia client vision channel"
                            ).toResponseMap()
                    );
                }
                return CompletableFuture.completedFuture(
                        VisionCaptureCoordinator.VisionCaptureOutcome.error(
                                true,
                                "player_not_found",
                                "Online player '" + spec.player() + "' was not found"
                        ).toResponseMap()
                );
            }
            return CompletableFuture.completedFuture(
                    VisionCaptureCoordinator.VisionCaptureOutcome.error(
                            false,
                            "no_vision_capable_client",
                            "No online player with an Aurelia vision-capable client is connected"
                    ).toResponseMap()
            );
        }

        int maxBytes = Math.clamp(visionMaxEncodedBytesSupplier.getAsInt(), 65536, 1048576);
        long minCooldownMs = Math.clamp(visionMinCooldownMsSupplier.getAsInt(), 250, 30000);
        VisionCaptureCoordinator.BeginResult begin = visionCaptureCoordinator.beginCapture(
                target.getUUID(),
                target.getGameProfile().getName(),
                spec,
                maxBytes,
                minCooldownMs
        );
        if (!begin.started()) {
            return CompletableFuture.completedFuture(begin.immediateError().toResponseMap());
        }

        VisionCaptureRequestPayload payload = new VisionCaptureRequestPayload(
                begin.requestId(),
                spec.maxWidth(),
                spec.maxHeight(),
                spec.format(),
                spec.quality(),
                maxBytes,
                spec.reason() == null ? "" : spec.reason()
        );
        AureliaPayloads.sendToRealPlayer(target, payload);
        return begin.future().thenApply(VisionCaptureCoordinator.VisionCaptureOutcome::toResponseMap);
    }

    public void onVisionResponsePayload(ServerPlayer player, VisionCaptureResponsePayload payload) {
        if (player == null || player instanceof SyntheticPlayer || payload == null) {
            return;
        }
        int maxBytes = Math.clamp(visionMaxEncodedBytesSupplier.getAsInt(), 65536, 1048576);
        Optional<VisionCaptureCoordinator.CompletedHotkeyCapture> shared = visionCaptureCoordinator.acceptResponseChunk(
                player.getUUID(),
                player.getGameProfile().getName(),
                payload.requestId(),
                payload.source(),
                payload.chunkIndex(),
                payload.totalChunks(),
                payload.width(),
                payload.height(),
                payload.originalWidth(),
                payload.originalHeight(),
                payload.format(),
                payload.errorCode(),
                payload.errorMessage(),
                payload.dataChunk(),
                maxBytes
        );
        shared.ifPresent(capture -> bridgeState.eventQueue().publish("player_view_shared", capture.toEventPayload()));
    }

    @Nullable
    private ServerPlayer findOnlineRealPlayer(String selector) {
        if (server.getPlayerList() == null || selector == null || selector.isBlank()) {
            return null;
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player instanceof SyntheticPlayer) {
                continue;
            }
            if (player.getGameProfile().getName().equalsIgnoreCase(selector)
                    || player.getUUID().toString().equalsIgnoreCase(selector)) {
                return player;
            }
        }
        return null;
    }

    @Nullable
    private ServerPlayer selectVisionTargetPlayer(@Nullable String selector) {
        if (server.getPlayerList() == null) {
            return null;
        }
        if (selector != null && !selector.isBlank()) {
            ServerPlayer named = findOnlineRealPlayer(selector);
            return (named != null && AureliaPayloads.hasVisionChannel(named)) ? named : null;
        }

        SyntheticPlayer companion = activePlayer();
        ServerPlayer best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!AureliaPayloads.hasVisionChannel(player)) {
                continue;
            }
            if (companion == null) {
                return player;
            }
            double distSq = companion.level() == player.level()
                    ? companion.distanceToSqr(player)
                    : Double.MAX_VALUE - 1.0;
            if (best == null || distSq < bestDistSq) {
                best = player;
                bestDistSq = distSq;
            }
        }
        return best;
    }

    /**
     * Reacts to a real player's chat message: resolves single-prompt {@code yes}/{@code no}
     * confirmations, turns Muse's head toward the speaker when idle, and pulses {@code thinking...}
     * without interrupting active actions.
     */
    public void onRealPlayerChat(ServerPlayer speaker, String rawMessage) {
        if (speaker == null || speaker instanceof SyntheticPlayer) {
            return;
        }
        confirmationManager.tryHandleChatReply(speaker.getGameProfile().getName(), rawMessage)
                .filter(ConfirmationManager.ResolutionResult::ok)
                .ifPresent(res -> {
                    String verb = res.request().status() == ConfirmationManager.Status.APPROVED ? "Approved" : "Denied";
                    server.getPlayerList().broadcastSystemMessage(
                            Component.literal("[Aurelia] " + verb + " confirmation " + res.request().id()
                                    + " (" + res.request().summary() + ")."),
                            false
                    );
                });

        SyntheticPlayer companion = activePlayer();
        if (companion != null) {
            autonomyIdleTracker.resetIdle();
            actionRunner.onRealPlayerChat(companion, speaker);
            coopHandler.onRealPlayerChat(companion, speaker, actionRunner.activeAction() == null);
        }
    }

    public ConfirmationManager.ResolutionResult resolveConfirmation(
            @Nullable String id,
            boolean approved,
            String resolvedBy,
            String source
    ) {
        return confirmationManager.resolve(id, approved, resolvedBy, source);
    }

    public SafetyGuard safetyGuard() {
        return safetyGuard;
    }

    public FlightHierarchy flightHierarchy() {
        return flightHierarchy;
    }

    public SpellRegistry spellRegistry() {
        return spellRegistry;
    }

    public SurvivalReflexController survivalReflexController() {
        return survivalReflexController;
    }

    public CombatController combatController() {
        return combatController;
    }

    @Nullable
    public WorldStateSerializer.LastDeathData lastDeath() {
        return lastDeath;
    }

    public ActionRunner actionRunner() {
        return actionRunner;
    }

    public WorldMemoryStore worldMemoryStore() {
        return worldMemoryStore;
    }

    public UnifiedStorageService unifiedStorageService() {
        return unifiedStorageService;
    }

    public UpgradeUiProvider.Registry upgradeUiRegistry() {
        return upgradeUiRegistry;
    }

    public AutonomyIdleTracker autonomyIdleTracker() {
        return autonomyIdleTracker;
    }

    /**
     * Executes {@code GET /quests/chapters} via {@link AdapterRegistry} (FTB Quests when loaded).
     */
    public Map<String, Object> listQuestChapters(boolean includeQuests, @Nullable String groupFilter, int limit) {
        return adapterRegistry.listQuestChapters(activePlayer(), includeQuests, groupFilter, limit);
    }

    /**
     * Executes {@code GET /quests/progress} via {@link AdapterRegistry} (FTB Quests when loaded).
     */
    public Map<String, Object> readQuestProgress(
            @Nullable String chapterId,
            @Nullable String questId,
            String statusFilter,
            int limit
    ) {
        return adapterRegistry.readQuestProgress(activePlayer(), chapterId, questId, statusFilter, limit);
    }

    /**
     * Executes {@code POST /quests/claim} via {@link AdapterRegistry} and emits {@code quest_reward_claimed}.
     */
    public Map<String, Object> claimQuestRewards(BridgeState.QuestClaimRequest request) {
        autonomyIdleTracker.resetIdle();
        Map<String, Object> result = adapterRegistry.claimQuestRewards(
                activePlayer(),
                request.questId(),
                request.rewardId(),
                request.claimAll()
        );
        int claimedCount = result.get("claimed_count") instanceof Number n ? n.intValue() : 0;
        if (claimedCount > 0) {
            Map<String, Object> eventPayload = new LinkedHashMap<>();
            eventPayload.put("claimed_count", claimedCount);
            eventPayload.put("team_name", result.get("team_name"));
            eventPayload.put("quest_id", request.questId());
            eventPayload.put("reward_id", request.rewardId());
            eventPayload.put("claim_all", request.claimAll());
            bridgeState.eventQueue().publish("quest_reward_claimed", eventPayload);
        }
        return result;
    }

    /**
     * Builds and caches an on-demand {@code OpportunitySnapshot} for {@code GET /events/wait?include_snapshot=true}
     * or {@code /aurelia autonomy snapshot}.
     */
    @Nullable
    public OpportunityItem.OpportunitySnapshot buildOpportunitySnapshotObject() {
        SyntheticPlayer companion = activePlayer();
        if (companion == null) {
            return null;
        }
        OpportunityItem.OpportunitySnapshot snapshot = opportunitySnapshotBuilder.build(
                companion,
                server,
                bridgeState.autonomyMode().wireName(),
                bridgeState.isTrustedMode(),
                autonomyIdleTracker.idleSeconds()
        );
        bridgeState.setLatestOpportunitySnapshot(snapshot);
        return snapshot;
    }

    public Map<String, Object> buildOpportunitySnapshot() {
        OpportunityItem.OpportunitySnapshot snapshot = buildOpportunitySnapshotObject();
        if (snapshot == null) {
            return Map.of();
        }
        return snapshot.toResponseMap();
    }

    private void emitOpportunitySnapshot(String trigger) {
        OpportunityItem.OpportunitySnapshot snapshot = buildOpportunitySnapshotObject();
        if (snapshot == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("trigger", trigger);
        payload.put("idle_seconds", snapshot.idleSeconds());
        payload.put("trusted_mode", snapshot.trustedMode());
        payload.put("summary_counts", snapshot.summaryCounts());
        payload.put("opportunity_count", snapshot.opportunities().size());
        bridgeState.eventQueue().publish("opportunity_snapshot", payload);
        LOGGER.debug("Emitted partner OpportunitySnapshot ({} item(s), idle={}s)",
                snapshot.opportunities().size(), snapshot.idleSeconds());
    }

    /**
     * Executes {@code POST /world/scan} around Muse (or a requested center), auto-indexing
     * discovered {@code Capabilities.ItemHandler} containers into {@link WorldMemoryStore}.
     */
    public Map<String, Object> scanWorld(BridgeState.WorldScanRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        Vec3 center = request.center() != null
                ? new Vec3(request.center().x(), request.center().y(), request.center().z())
                : null;
        return WorldScanner.scan(
                companion,
                center,
                request.radius(),
                maxScanRadiusSupplier.getAsInt(),
                request.blockFilters(),
                request.includeEntities(),
                worldMemoryStore,
                request.includeMultiblocks()
        );
    }

    /**
     * Executes {@code POST /world/spatial_summary}: bounded, token-efficient on-demand
     * surroundings summary (enclosure, exits, 6-direction clearance, clutter, multiblocks).
     */
    public Map<String, Object> spatialSummary(BridgeState.SpatialSummaryRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        Vec3 center = request.center() != null
                ? new Vec3(request.center().x(), request.center().y(), request.center().z())
                : null;
        return WorldScanner.spatialSummary(
                companion,
                center,
                request.radius(),
                request.includeMultiblocks()
        );
    }

    /**
     * Executes {@code POST /safety/request_confirmation}, broadcasting a clear prompt in chat.
     */
    public Map<String, Object> requestConfirmation(BridgeState.ConfirmationRequestInput request) {
        ConfirmationManager.ConfirmationRequest created = confirmationManager.createRequest(
                request.action(),
                request.summary(),
                request.scopeKey(),
                request.details(),
                request.timeoutSeconds()
        );
        String prompt = String.format(
                "[Aurelia Confirm %s] %s — Reply 'yes'/'no' or run /aurelia confirm %s | /aurelia deny %s",
                created.id(),
                created.summary(),
                created.id(),
                created.id()
        );
        server.getPlayerList().broadcastSystemMessage(Component.literal(prompt), false);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("confirmation_id", created.id());
        body.put("action", created.action());
        body.put("summary", created.summary());
        body.put("scope", created.scopeKey());
        body.put("status", created.status().wireName());
        body.put("expires_at", created.expiresAt().toString());
        body.put("event_id", bridgeState.eventQueue().latestEventId());
        return body;
    }

    /**
     * Executes {@code POST /action/move}.
     */
    public Map<String, Object> startMoveAction(BridgeState.MoveActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        boolean destructive = request.destructive() != null
                ? request.destructive()
                : destructiveDefaultSupplier.getAsBoolean();
        MoveAction action = new MoveAction(
                actionRunner.allocateActionId(),
                new Vec3(request.target().x(), request.target().y(), request.target().z()),
                request.tolerance(),
                destructive,
                dev.aurelia.locomotion.FlightMode.resolve(request.flightMode(), request.allowFlight()),
                request.sprint(),
                request.confirmationId()
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/follow}.
     */
    public Map<String, Object> startFollowAction(BridgeState.FollowActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        boolean destructive = request.destructive() != null
                ? request.destructive()
                : destructiveDefaultSupplier.getAsBoolean();
        FollowAction action = new FollowAction(
                actionRunner.allocateActionId(),
                request.player(),
                request.entityId(),
                request.minDistance(),
                request.maxDistance(),
                destructive,
                dev.aurelia.locomotion.FlightMode.resolve(request.flightMode(), request.allowFlight())
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/board_vehicle}.
     */
    public Map<String, Object> startBoardVehicleAction(BridgeState.BoardVehicleRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        BoardVehicleAction action = new BoardVehicleAction(
                actionRunner.allocateActionId(),
                request.dismount(),
                request.entityId(),
                request.type(),
                request.radius()
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/mine}.
     */
    public Map<String, Object> startMineAction(BridgeState.MineActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        List<BlockPos> positions = new ArrayList<>(request.targets().size());
        for (BridgeState.BlockPosInput pos : request.targets()) {
            positions.add(new BlockPos(pos.x(), pos.y(), pos.z()));
        }
        Direction direction = request.direction() != null && !request.direction().isBlank()
                ? parseDirection(request.direction())
                : null;
        MineAction action = new MineAction(
                actionRunner.allocateActionId(),
                positions,
                request.requireTool(),
                request.collectDrops(),
                request.confirmationId(),
                request.ultimine(),
                request.ultimineShape(),
                direction,
                adapterRegistry
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/place}.
     */
    public Map<String, Object> startPlaceAction(BridgeState.PlaceActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        BlockPos explicitPos = request.pos() != null
                ? new BlockPos(request.pos().x(), request.pos().y(), request.pos().z())
                : null;
        PlaceBlockAction action = new PlaceBlockAction(
                actionRunner.allocateActionId(),
                request.itemId(),
                explicitPos,
                request.near(),
                request.playerName(),
                request.face(),
                request.pullFromStorage(),
                request.confirmationId(),
                unifiedStorageService
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/attack}.
     */
    public Map<String, Object> startAttackAction(BridgeState.AttackActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        AttackAction action = new AttackAction(
                actionRunner.allocateActionId(),
                request.entityId(),
                request.entityType(),
                request.radius(),
                request.mode(),
                request.collectDrops(),
                request.confirmationId()
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/drop} synchronously on the server thread.
     */
    public Map<String, Object> dropItem(BridgeState.DropActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        autonomyIdleTracker.resetIdle();
        return DropAction.execute(companion, request, safetyGuard);
    }

    /**
     * Executes {@code POST /action/eat}.
     */
    public Map<String, Object> startEatAction(BridgeState.EatActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        EatAction action = new EatAction(
                actionRunner.allocateActionId(),
                request.itemId(),
                request.inventorySlot(),
                survivalReflexController.foodSelector(),
                preferNewFoodsSupplier.getAsBoolean()
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/interact}.
     */
    public Map<String, Object> startInteractAction(BridgeState.InteractActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        BlockPos blockPos = request.block() != null
                ? new BlockPos(request.block().x(), request.block().y(), request.block().z())
                : null;
        Direction face = parseDirection(request.face());
        InteractionHand hand = "off".equalsIgnoreCase(request.hand())
                ? InteractionHand.OFF_HAND
                : InteractionHand.MAIN_HAND;
        InteractAction action = new InteractAction(
                actionRunner.allocateActionId(),
                blockPos,
                face,
                request.entityId(),
                hand,
                request.sneak(),
                request.confirmationId(),
                request.ultimine(),
                request.ultimineShape(),
                request.collectDrops(),
                adapterRegistry,
                request.hitOffset()
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/equip}.
     */
    public Map<String, Object> equipAction(BridgeState.EquipActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        autonomyIdleTracker.resetIdle();
        return EquipAction.execute(companion, request, adapterRegistry);
    }

    /**
     * Executes {@code POST /action/unequip}.
     */
    public Map<String, Object> unequipAction(BridgeState.UnequipActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        autonomyIdleTracker.resetIdle();
        return UnequipAction.execute(companion, request, adapterRegistry, safetyGuard);
    }

    /**
     * Executes synchronous {@code POST /action/look} without cancelling the active runner action.
     */
    public Map<String, Object> lookAction(BridgeState.LookActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        autonomyIdleTracker.resetIdle();
        return LookAction.execute(companion, server, request);
    }

    /**
     * Executes {@code POST /action/use_item} (instant or timed hold-and-release).
     */
    public Map<String, Object> startUseItemAction(BridgeState.UseItemActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        UseItemAction action = new UseItemAction(
                actionRunner.allocateActionId(),
                request.hand(),
                request.holdTicks(),
                request.releaseOnComplete(),
                request.lookAt(),
                request.entityId(),
                request.confirmationId()
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes synchronous {@code POST /action/hotbar} (free slot selection {@code 0..8}, including empty slots).
     */
    public Map<String, Object> selectHotbarSlot(BridgeState.HotbarActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        autonomyIdleTracker.resetIdle();
        return EquipAction.selectHotbarSlot(companion, request.slot());
    }

    /**
     * Executes {@code POST /action/sleep} (or wakes immediately when {@code wake = true}).
     */
    public Map<String, Object> startSleepAction(BridgeState.SleepActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        if (request.wake()) {
            autonomyIdleTracker.resetIdle();
            if (actionRunner.activeAction() instanceof SleepAction) {
                actionRunner.stop(companion, "wake_requested");
            }
            if (companion.isSleeping()) {
                companion.stopSleepInBed(true, true);
            }
            coopHandler.markExplicitSleep(false);
            coopHandler.clearActionStatus();
            Map<String, Object> wakeBody = new LinkedHashMap<>();
            wakeBody.put("ok", true);
            wakeBody.put("status", "awake");
            wakeBody.put("sleeping", false);
            return wakeBody;
        }
        BlockPos bedPos = request.bed() != null
                ? new BlockPos(request.bed().x(), request.bed().y(), request.bed().z())
                : null;
        int radius = request.radius() != null ? request.radius() : aureliaBedSearchRadiusFallback();
        SleepAction action = new SleepAction(
                actionRunner.allocateActionId(),
                bedPos,
                radius,
                request.waitUntilAwake(),
                request.confirmationId(),
                coopHandler
        );
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/respawn}. Strictly rejects living companions with {@code code: "not_dead"}.
     */
    public Map<String, Object> respawnAction() {
        SyntheticPlayer player = activePlayer;
        if (player == null || player.isRemoved() || player.hasDisconnected()) {
            throw new IllegalStateException("companion_offline: Companion is offline. Call POST /session/join first.");
        }
        if (!player.isDeadOrDying() && !player.isAwaitingRespawn()) {
            Map<String, Object> rejected = new LinkedHashMap<>();
            rejected.put("ok", false);
            rejected.put("respawned", false);
            rejected.put("code", "not_dead");
            rejected.put("message", "Companion is alive; use POST /action/rescue for stuck recovery instead of respawn.");
            ErrorHintPolicy.attachHint(rejected, "not_dead");
            return rejected;
        }
        autonomyIdleTracker.resetIdle();
        long eventId = respawnCompanion(player, "api_respawn");
        Map<String, Object> pos = new LinkedHashMap<>();
        pos.put("x", round2(player.getX()));
        pos.put("y", round2(player.getY()));
        pos.put("z", round2(player.getZ()));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("respawned", true);
        body.put("dimension", player.serverLevel().dimension().location().toString());
        body.put("position", pos);
        body.put("last_death", lastDeathMap());
        body.put("event_id", eventId);
        return body;
    }

    /**
     * Executes guarded {@code POST /action/rescue} (return to spawn/bed or local safe unstuck spot).
     * Never kills or respawns Muse, blocks combat escape, enforces cooldown, and emits {@code companion_rescued}.
     */
    public Map<String, Object> rescueAction(BridgeState.RescueActionRequest request) {
        SyntheticPlayer player = activePlayer;
        if (player == null || player.isRemoved() || player.hasDisconnected()) {
            throw new IllegalStateException("companion_offline: Companion is offline. Call POST /session/join first.");
        }
        long nowMs = System.currentTimeMillis();
        boolean alive = player.isAlive() && !player.isDeadOrDying();
        boolean awaitingRespawn = player.isAwaitingRespawn();
        boolean confirmationApproved = confirmationManager.isApproved(request.confirmationId(), RescuePolicy.CONFIRMATION_SCOPE);
        boolean physicallyTrapped = alive && !awaitingRespawn && isPhysicallyTrapped(player);
        int cooldownSec = rescueCooldownSecondsSupplier.getAsInt();
        int combatLockSec = rescueCombatLockSecondsSupplier.getAsInt();

        RescuePolicy.RescueDecision decision = RescuePolicy.evaluate(new RescuePolicy.RescueInput(
                request.reason(),
                request.mode(),
                alive,
                awaitingRespawn,
                combatController.isCombatActive(),
                survivalReflexController.isRetreating(),
                lastDamageAtMs,
                lastRescueAtMs,
                lastStuckEventAtMs,
                physicallyTrapped,
                bridgeState.isTrustedMode(),
                confirmationApproved,
                cooldownSec,
                combatLockSec,
                nowMs
        ));

        if (!decision.allowed()) {
            Map<String, Object> denied = new LinkedHashMap<>();
            denied.put("ok", false);
            denied.put("rescued", false);
            denied.put("code", decision.code());
            denied.put("message", decision.message());
            if (decision.retryAfterSeconds() > 0) {
                denied.put("retry_after_seconds", decision.retryAfterSeconds());
            }
            if (decision.requiresConfirmation()) {
                denied.put("requires_confirmation", true);
                denied.put("scope", decision.scope());
            }
            ErrorHintPolicy.attachHint(denied, decision.code());
            return denied;
        }

        String mode = RescuePolicy.normalizeMode(request.mode());
        String reason = RescuePolicy.normalizeReason(request.reason());
        Map<String, Object> fromPos = new LinkedHashMap<>();
        fromPos.put("dimension", player.serverLevel().dimension().location().toString());
        fromPos.put("x", round2(player.getX()));
        fromPos.put("y", round2(player.getY()));
        fromPos.put("z", round2(player.getZ()));

        autonomyIdleTracker.resetIdle();
        actionRunner.stop(player, "rescued");
        if (player.isSleeping()) {
            player.stopSleepInBed(true, true);
        }
        coopHandler.markExplicitSleep(false);

        Optional<TeleportResult> moved;
        if (RescuePolicy.MODE_UNSTUCK.equals(mode)) {
            moved = unstuck();
        } else {
            moved = rescueToRespawnPoint(player);
        }

        if (moved.isEmpty()) {
            Map<String, Object> fail = new LinkedHashMap<>();
            fail.put("ok", false);
            fail.put("rescued", false);
            fail.put("code", "rescue_destination_unavailable");
            fail.put("message", "Could not find a safe rescue destination.");
            ErrorHintPolicy.attachHint(fail, "rescue_destination_unavailable");
            return fail;
        }

        this.lastRescueAtMs = nowMs;
        TeleportResult dest = moved.get();
        Map<String, Object> toPos = new LinkedHashMap<>();
        toPos.put("dimension", dest.dimension());
        toPos.put("x", dest.x());
        toPos.put("y", dest.y());
        toPos.put("z", dest.z());

        Map<String, Object> eventPayload = new LinkedHashMap<>();
        eventPayload.put("uuid", player.getUUID().toString());
        eventPayload.put("username", player.companionUsername());
        eventPayload.put("reason", reason);
        eventPayload.put("mode", mode);
        eventPayload.put("from", fromPos);
        eventPayload.put("to", toPos);
        eventPayload.put("verified_stuck", decision.verifiedStuck());
        eventPayload.put("confirmation_id", request.confirmationId());
        eventPayload.put("cooldown_seconds", cooldownSec);
        if (request.notes() != null && !request.notes().isBlank()) {
            eventPayload.put("notes", request.notes().trim());
        }
        EventQueue.BridgeEvent event = bridgeState.eventQueue().publish("companion_rescued", eventPayload);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("rescued", true);
        body.put("mode", mode);
        body.put("reason", reason);
        body.put("from", fromPos);
        body.put("to", toPos);
        body.put("cooldown_seconds", cooldownSec);
        body.put("event_id", event.id());
        return body;
    }

    /**
     * Executes bounded 20 TPS {@code POST /action/input} motor pulses.
     */
    public Map<String, Object> startInputPulseAction(BridgeState.InputPulseActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        InputPulseSpec spec = InputPulseSpec.validate(
                request.jump(),
                request.sneak(),
                request.sprint(),
                request.forward(),
                request.strafe(),
                request.durationTicks()
        );
        InputPulseAction action = new InputPulseAction(actionRunner.allocateActionId(), spec);
        return formatActionStart(actionRunner.start(action, companion));
    }

    private int aureliaBedSearchRadiusFallback() {
        return dev.aurelia.config.AureliaConfig.resolvedBedSearchRadius();
    }

    private Optional<TeleportResult> rescueToRespawnPoint(SyntheticPlayer player) {
        DimensionTransition transition = player.findRespawnPositionAndUseSpawnBlock(false, DimensionTransition.DO_NOTHING);
        ServerLevel targetLevel = transition.newLevel() != null ? transition.newLevel() : server.overworld();
        Vec3 pos = transition.pos();
        return teleportTo(targetLevel, pos.x, pos.y, pos.z, transition.yRot(), transition.xRot());
    }

    private static boolean isPhysicallyTrapped(SyntheticPlayer player) {
        ServerLevel level = player.serverLevel();
        BlockPos feet = player.blockPosition();
        if (player.getY() < level.getMinBuildHeight() + 1) {
            return true;
        }
        if (player.isInLava() || player.isInWall()) {
            return true;
        }
        BlockState feetState = level.getBlockState(feet);
        BlockState headState = level.getBlockState(feet.above());
        if (feetState.is(Blocks.COBWEB) || headState.is(Blocks.COBWEB)
                || feetState.is(Blocks.LAVA) || headState.is(Blocks.LAVA)
                || !feetState.getCollisionShape(level, feet).isEmpty()
                || !headState.getCollisionShape(level, feet.above()).isEmpty()) {
            return true;
        }
        // Enclosed pit with no horizontal exit at feet+head level
        int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] d : dirs) {
            int nx = feet.getX() + d[0];
            int nz = feet.getZ() + d[1];
            if (isPassableClearSpace(level, nx, feet.getY(), nz)
                    && isPassableClearSpace(level, nx, feet.getY() + 1, nz)) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    private Map<String, Object> lastDeathMap() {
        WorldStateSerializer.LastDeathData d = this.lastDeath;
        if (d == null) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dimension", d.dimension());
        map.put("x", d.x());
        map.put("y", d.y());
        map.put("z", d.z());
        map.put("cause", d.cause());
        map.put("timestamp", d.timestamp());
        return map;
    }

    /**
     * Executes {@code POST /adapters/call}.
     */
    public Map<String, Object> callAdapter(BridgeState.AdapterCallRequest request) {
        return adapterRegistry.callAdapter(
                request.adapterId(),
                request.action(),
                request.params(),
                activePlayer(),
                server
        ).toResponseMap();
    }

    /**
     * Executes {@code POST /action/teleport}.
     */
    public Map<String, Object> teleportAction(BridgeState.TeleportActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        autonomyIdleTracker.resetIdle();
        return TeleportAction.execute(companion, request, teleportRegistry, bridgeState.eventQueue());
    }

    /**
     * Executes {@code POST /action/cast_spell} via {@link SpellRegistry}.
     */
    public Map<String, Object> castSpell(BridgeState.CastSpellRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        String mode = request.mode() == null || request.mode().isBlank()
                ? "cast"
                : request.mode().trim().toLowerCase(Locale.ROOT);
        if ("list".equals(mode)) {
            List<Map<String, Object>> spells = new ArrayList<>();
            for (SpellProvider.SpellInfo info : spellRegistry.listAllSpells(companion, request.provider())) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", info.id());
                item.put("name", info.name());
                item.put("category", info.category());
                item.put("mana_cost", info.manaCost());
                item.put("cooldown_seconds", info.cooldownSeconds());
                item.put("ready", info.ready());
                item.put("provider_id", info.providerId());
                spells.add(item);
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", !spellRegistry.isEmpty());
            body.put("mode", "list");
            body.put("code", spellRegistry.isEmpty() ? "no_spell_provider" : "ok");
            body.put("providers", spellRegistry.providerIds());
            body.put("mana_by_provider", spellRegistry.manaRatios(companion, request.provider()));
            body.put("spells", spells);
            return body;
        }

        Entity target = request.targetEntityId() != null
                ? companion.serverLevel().getEntity(request.targetEntityId())
                : null;
        SpellProvider.SpellCastResult res = spellRegistry.castSpell(companion, request.spellId(), target, request.provider());
        if (res.ok()) {
            Map<String, Object> eventPayload = new LinkedHashMap<>();
            eventPayload.put("provider_id", res.providerId());
            eventPayload.put("spell_id", res.spellId());
            if (target != null) {
                eventPayload.put("target_id", target.getId());
            }
            eventPayload.put("message", res.message());
            bridgeState.eventQueue().publish("spell_cast", eventPayload);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", res.ok());
        body.put("code", res.code());
        body.put("message", res.message());
        body.put("provider_id", res.providerId());
        body.put("spell_id", res.spellId());
        body.put("details", res.details());
        return body;
    }

    /**
     * Executes {@code POST /action/craft} (2x2/3x3 crafting, smelting, enchanting, anvil).
     */
    public Map<String, Object> startCraftAction(BridgeState.CraftActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        CraftAction action = new CraftAction(actionRunner.allocateActionId(), request, unifiedStorageService, adapterRegistry);
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code GET /memory/world}.
     */
    public Map<String, Object> readWorldMemory(String section, @Nullable String dimension) {
        return worldMemoryStore.toResponseMap(section, dimension);
    }

    /**
     * Executes {@code POST /memory/world}.
     */
    public Map<String, Object> mutateWorldMemory(BridgeState.WorldMemoryMutationRequest request) {
        String action = request.action().trim().toLowerCase(Locale.ROOT);
        String defaultDim = activePlayer() != null
                ? activePlayer().serverLevel().dimension().location().toString()
                : "minecraft:overworld";
        String dimension = request.dimension() != null && !request.dimension().isBlank()
                ? request.dimension().trim().toLowerCase(Locale.ROOT)
                : defaultDim;
        if (!dimension.contains(":")) {
            dimension = "minecraft:" + dimension;
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("action", action);

        switch (action) {
            case "set_base_center" -> {
                WorldMemoryStore.BaseCenter bc = worldMemoryStore.setBaseCenter(dimension, request.x(), request.y(), request.z());
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("dimension", bc.dimension());
                data.put("x", bc.x());
                data.put("y", bc.y());
                data.put("z", bc.z());
                data.put("updated_at", bc.updatedAt());
                body.put("base_center", data);
            }
            case "clear_base_center" -> body.put("cleared", worldMemoryStore.clearBaseCenter());
            case "upsert_waypoint" -> {
                WorldMemoryStore.Waypoint wp = worldMemoryStore.upsertWaypoint(
                        request.name(), dimension, request.x(), request.y(), request.z(), request.category(), request.note()
                );
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("name", wp.name());
                data.put("dimension", wp.dimension());
                data.put("x", wp.x());
                data.put("y", wp.y());
                data.put("z", wp.z());
                data.put("category", wp.category());
                data.put("note", wp.note());
                data.put("updated_at", wp.updatedAt());
                body.put("waypoint", data);
            }
            case "delete_waypoint" -> body.put("deleted", worldMemoryStore.deleteWaypoint(request.name()));
            case "upsert_note" -> {
                String value = worldMemoryStore.upsertNote(request.key(), request.value());
                body.put("key", request.key());
                body.put("value", value);
            }
            case "delete_note" -> body.put("deleted", worldMemoryStore.deleteNote(request.key()));
            case "delete_chest" -> body.put("deleted", worldMemoryStore.removeChest(
                    dimension, request.x().intValue(), request.y().intValue(), request.z().intValue()
            ));
            case "prune_chests" -> {
                String dimFilter = request.dimension() != null && !request.dimension().isBlank() ? dimension : null;
                int pruned = BaseChestIndexer.pruneLoadedChests(server, dimFilter, worldMemoryStore);
                body.put("pruned_count", pruned);
            }
            case "reload" -> {
                worldMemoryStore.reload();
                worldMemoryStore.latestDeath().ifPresent(entry ->
                        this.lastDeath = new WorldStateSerializer.LastDeathData(
                                entry.dimension(), entry.x(), entry.y(), entry.z(), entry.cause(), entry.timestamp()
                        )
                );
                body.put("reloaded", true);
            }
            case "set_skill_state" -> {
                worldMemoryStore.setSkillState(request.skillId(), request.key(), request.jsonValue());
                body.put("section", "skill_state");
                body.put("op", "set");
                body.put("skill_id", request.skillId());
                body.put("key", request.key());
            }
            case "delete_skill_state" -> {
                boolean deleted = worldMemoryStore.clearSkillState(request.skillId(), request.key());
                body.put("section", "skill_state");
                body.put("op", "delete");
                body.put("skill_id", request.skillId());
                body.put("key", request.key());
                body.put("deleted", deleted);
            }
            case "clear_skill_state" -> {
                boolean cleared = worldMemoryStore.clearSkillState(request.skillId(), null);
                body.put("section", "skill_state");
                body.put("op", "clear");
                body.put("skill_id", request.skillId());
                body.put("cleared", cleared);
            }
            default -> throw new IllegalArgumentException("Unsupported memory action: " + action);
        }
        return body;
    }

    /**
     * Executes {@code GET /storage/search} across {@code inventory -> backpack -> network -> base_chest_map}.
     */
    public Map<String, Object> searchStorage(BridgeState.StorageSearchRequest request) {
        SyntheticPlayer companion = activePlayer();
        UnifiedStorageService.SearchResponse response = unifiedStorageService.search(
                companion,
                new UnifiedStorageService.SearchRequest(
                        request.query(),
                        request.dimension(),
                        request.maxDistance(),
                        request.tiers(),
                        request.limit()
                )
        );
        return UnifiedStorageService.toResponseMap(response);
    }

    /**
     * Executes {@code POST /world/inspect_block}.
     */
    public Map<String, Object> inspectBlock(BridgeState.BlockInspectRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        return BlockInspector.inspect(companion, request);
    }

    /**
     * Executes {@code POST /container/click_button}.
     */
    public Map<String, Object> clickContainerButton(BridgeState.ContainerClickButtonRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        return ContainerInspector.clickMenuButton(companion, request, safetyGuard);
    }

    /**
     * Executes {@code POST /container/inspect}.
     */
    public Map<String, Object> inspectContainer(BridgeState.ContainerInspectRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        return ContainerInspector.inspect(
                companion,
                request,
                safetyGuard,
                worldMemoryStore,
                upgradeUiRegistry,
                actionRunner,
                bridgeState.eventQueue()
        );
    }

    /**
     * Executes {@code POST /container/transfer} immediately when in reach, or starts an interruptible
     * {@link ContainerTransferAction} when Muse must walk within survival reach first.
     */
    public Map<String, Object> transferContainer(BridgeState.ContainerTransferRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        Map<String, Object> immediate = ContainerTransferAction.tryExecuteImmediate(
                companion,
                request,
                safetyGuard,
                worldMemoryStore,
                bridgeState.eventQueue()
        );
        if (immediate != null) {
            return immediate;
        }
        ContainerTransferAction action = new ContainerTransferAction(
                actionRunner.allocateActionId(),
                request,
                worldMemoryStore
        );
        Map<String, Object> started = formatActionStart(actionRunner.start(action, companion));
        started.put("navigating", true);
        started.put("message", "Moving within reach of container to complete transfer.");
        return started;
    }

    /**
     * Executes {@code POST /action/trade} (Villager / Wandering Trader {@code MerchantMenu}).
     */
    public Map<String, Object> startTradeAction(BridgeState.TradeActionRequest request) {
        SyntheticPlayer companion = requireAliveCompanion();
        TradeAction action = new TradeAction(actionRunner.allocateActionId(), request);
        return formatActionStart(actionRunner.start(action, companion));
    }

    /**
     * Executes {@code POST /action/stop}.
     */
    public Map<String, Object> stopAction() {
        autonomyIdleTracker.resetIdle();
        SyntheticPlayer player = activePlayer();
        ActionRunner.StopResult result = actionRunner.stop(player, "api_stop");
        if (player != null && coopHandler.isExplicitSleepActive()) {
            if (player.isSleeping()) {
                player.stopSleepInBed(true, true);
            }
            coopHandler.markExplicitSleep(false);
            coopHandler.clearActionStatus();
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("stopped", result.stopped());
        body.put("action_id", result.actionId());
        body.put("type", result.type());
        body.put("event_id", result.eventId());
        return body;
    }

    // --- Sandboxed Lua/Cobalt Skill Runtime ---

    /**
     * Executes {@code POST /skills/save}.
     */
    public Map<String, Object> saveSkill(BridgeState.SkillSaveRequest request) {
        if (!skillsEnabledSupplier.getAsBoolean()) {
            Map<String, Object> disabled = new LinkedHashMap<>();
            disabled.put("ok", false);
            disabled.put("code", "skills_disabled");
            disabled.put("error", "Lua skill runtime is disabled in aurelia-common.toml ([skills].enabled = false)");
            ErrorHintPolicy.attachHint(disabled, "skills_disabled");
            return disabled;
        }
        SkillRecord.ValidationResult validation = LuaStaticValidator.validate(request.source(), request.skillId());
        if (!validation.ok()) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("ok", false);
            err.put("code", "validation_failed");
            err.put("error", "Lua skill failed static validation");
            err.putAll(validation.toResponseMap());
            err.put("ok", false);
            ErrorHintPolicy.attachHint(err, "validation_failed");
            return err;
        }

        SkillRecord.StoredSkill saved = skillStore.save(new SkillRecord.SkillSaveInput(
                request.skillId(),
                request.modId(),
                request.modVersion(),
                request.title(),
                request.description(),
                request.source(),
                request.tags(),
                request.paramsSchema()
        ));
        Map<String, String> loadedMods = loadedModsMap();
        boolean compatible = SkillStore.isCompatible(saved.modId(), saved.modVersion(), loadedMods);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("skill", saved.toResponseMap(false, compatible));
        body.put("warnings", validation.toResponseMap().get("warnings"));
        body.put("source_bytes", validation.sourceBytes());
        body.put("line_count", validation.lineCount());
        return body;
    }

    /**
     * Executes {@code GET /skills/list}.
     */
    public Map<String, Object> listSkills(BridgeState.SkillListRequest request) {
        Map<String, String> loadedMods = loadedModsMap();
        List<SkillRecord.StoredSkill> matched = skillStore.list(
                request.modId(),
                request.modVersion(),
                request.tag(),
                request.compatibleOnly(),
                loadedMods,
                request.skillId()
        );
        List<Map<String, Object>> skillMaps = new ArrayList<>(matched.size());
        for (SkillRecord.StoredSkill s : matched) {
            boolean compat = SkillStore.isCompatible(s.modId(), s.modVersion(), loadedMods);
            skillMaps.add(s.toResponseMap(request.includeSource(), compat));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("enabled", skillsEnabledSupplier.getAsBoolean());
        body.put("count", skillMaps.size());
        body.put("total_saved", skillStore.size());
        body.put("skills", skillMaps);
        body.put("active_run", activeSkillRunSummary());
        body.put("last_run", lastSkillRunSummary());
        return body;
    }

    /**
     * Executes {@code POST /skills/run}.
     */
    public Map<String, Object> runSkill(BridgeState.SkillRunRequest request) {
        if (!skillsEnabledSupplier.getAsBoolean()) {
            Map<String, Object> disabled = new LinkedHashMap<>();
            disabled.put("ok", false);
            disabled.put("code", "skills_disabled");
            disabled.put("error", "Lua skill runtime is disabled in aurelia-common.toml ([skills].enabled = false)");
            ErrorHintPolicy.attachHint(disabled, "skills_disabled");
            return disabled;
        }

        String resolvedSkillId = request.skillId();
        String resolvedSource = request.source();
        if (resolvedSource == null || resolvedSource.isBlank()) {
            if (resolvedSkillId == null || resolvedSkillId.isBlank()) {
                throw new IllegalArgumentException("Either skill_id or source is required");
            }
            String requestedId = resolvedSkillId;
            SkillRecord.StoredSkill stored = skillStore.get(requestedId)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown skill_id: " + requestedId));
            resolvedSkillId = stored.skillId();
            resolvedSource = stored.source();
        } else if (resolvedSkillId == null || resolvedSkillId.isBlank()) {
            resolvedSkillId = "inline";
        } else {
            resolvedSkillId = SkillStore.normalizeSkillId(resolvedSkillId);
        }

        SkillRecord.ValidationResult validation = LuaStaticValidator.validate(resolvedSource);
        if (request.dryValidateOnly()) {
            Map<String, Object> body = new LinkedHashMap<>(validation.toResponseMap());
            body.put("dry_validate_only", true);
            body.put("skill_id", resolvedSkillId);
            return body;
        }
        if (!validation.ok()) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("ok", false);
            err.put("code", "validation_failed");
            err.put("error", "Lua skill failed static validation");
            err.put("skill_id", resolvedSkillId);
            err.putAll(validation.toResponseMap());
            err.put("ok", false);
            ErrorHintPolicy.attachHint(err, "validation_failed");
            return err;
        }

        SyntheticPlayer companion = requireOnlineCompanion();
        String runId = "skill-" + nextSkillRunId.incrementAndGet();
        SkillRecord.SkillRunConfig runConfig = new SkillRecord.SkillRunConfig(
                skillsInstructionsPerTickSupplier.getAsInt(),
                skillsMaxTotalInstructionsSupplier.getAsLong(),
                skillsDefaultMaxTicksSupplier.getAsInt(),
                skillsMaxTraceStepsSupplier.getAsInt(),
                skillsMaxChatMessagesSupplier.getAsInt()
        ).clamped();

        MinecraftSkillHostBridge hostBridge = new MinecraftSkillHostBridge(
                companion,
                server,
                safetyGuard,
                locomotionController,
                flightHierarchy,
                worldMemoryStore,
                unifiedStorageService,
                upgradeUiRegistry,
                adapterRegistry,
                actionRunner,
                bridgeState.eventQueue(),
                maxScanRadiusSupplier,
                destructiveDefaultSupplier,
                msg -> broadcastChat(null, msg, null),
                blueprintManager,
                knowledgeServiceSupplier,
                skillsDirectBlueprintMaxBlocksSupplier,
                bridgeState::isTrustedMode,
                modApiBridge
        );

        LuaSandboxEngine.SkillExecutionSession session;
        try {
            session = LuaSandboxEngine.createSession(
                    runId,
                    resolvedSkillId,
                    resolvedSource,
                    request.params(),
                    hostBridge,
                    runConfig,
                    request.maxTicks()
            );
        } catch (Exception e) {
            throw new IllegalArgumentException("Failed to compile skill: " + e.getMessage());
        }

        SkillRunAction action = new SkillRunAction(
                actionRunner.allocateActionId(),
                session,
                bridgeState.eventQueue(),
                skillStore,
                summary -> this.lastSkillRun = summary
        );
        ActionRunner.StartResult started = actionRunner.start(action, companion);
        action.publishStartedEvent();

        Map<String, Object> body = formatActionStart(started);
        body.put("run_id", runId);
        body.put("skill_id", resolvedSkillId);
        body.put("warnings", validation.toResponseMap().get("warnings"));
        return body;
    }

    public List<String> listSavedSkillIds() {
        List<SkillRecord.StoredSkill> all = skillStore.list(null, null, null, false, Map.of(), null);
        List<String> ids = new ArrayList<>(all.size());
        for (SkillRecord.StoredSkill s : all) {
            ids.add(s.skillId() + "(" + s.modId() + "@" + s.modVersion() + ")");
        }
        return ids;
    }

    @Nullable
    public Map<String, Object> activeSkillRunSummary() {
        if (actionRunner.activeAction() instanceof SkillRunAction skillAction) {
            return skillAction.summary();
        }
        return null;
    }

    @Nullable
    public Map<String, Object> lastSkillRunSummary() {
        SkillRecord.LastRunSummary lr = this.lastSkillRun;
        return lr != null ? lr.toResponseMap() : null;
    }

    public Map<String, Object> stopActiveSkill() {
        if (actionRunner.activeAction() instanceof SkillRunAction skillAction) {
            String skillId = skillAction.session().skillId();
            ActionRunner.StopResult stop = actionRunner.stop(activePlayer(), "command_skills_stop");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("stopped", stop.stopped());
            out.put("skill_id", skillId);
            out.put("action_id", stop.actionId());
            return out;
        }
        return Map.of("ok", true, "stopped", false);
    }

    public BlueprintManager blueprintManager() {
        return blueprintManager;
    }

    public Map<String, Object> createBlueprint(BridgeState.BuildBlueprintCreateRequest request) {
        return blueprintManager.createBlueprint(request);
    }

    public Map<String, Object> uploadSchematic(BridgeState.BuildSchematicUploadRequest request) {
        return blueprintManager.uploadSchematic(request);
    }

    public Map<String, Object> listSchematics(String format, String query, boolean includePalette) {
        return blueprintManager.listSchematics(format, query, includePalette);
    }

    public Map<String, Object> calculateBom(BridgeState.BuildBomRequest request) {
        return blueprintManager.calculateBom(activePlayer(), request);
    }

    public Map<String, Object> previewBuild(BridgeState.BuildPreviewRequest request) {
        return blueprintManager.previewBuild(activePlayer(), request);
    }

    public Map<String, Object> executeBuild(BridgeState.BuildExecuteRequest request) {
        SyntheticPlayer companion = requireOnlineCompanion();
        return blueprintManager.executeBuild(companion, request);
    }

    public Map<String, Object> getBuildCheckpoint(@Nullable String buildId) {
        return blueprintManager.getCheckpoint(buildId);
    }

    @Nullable
    public Map<String, Object> activeBuildSummary() {
        BuildBlueprintAction active = blueprintManager.activeBuildAction();
        return active != null ? active.summary() : null;
    }

    public int clearBuildPreview() {
        return blueprintManager.clearActivePreview();
    }

    public Map<String, Object> sendBuildPreviewViewOptions(
            @Nullable ServerPlayer player,
            @Nullable String layerMode,
            @Nullable Integer layerY,
            @Nullable Integer layerDelta,
            @Nullable String renderMode
    ) {
        return blueprintManager.sendPreviewViewOptions(player, layerMode, layerY, layerDelta, renderMode);
    }

    public Map<String, Object> pauseActiveBuild() {
        return blueprintManager.pauseActiveBuild(activePlayer());
    }

    public Map<String, Object> cancelActiveBuild() {
        return blueprintManager.cancelActiveBuild(activePlayer());
    }

    @Nullable
    public String latestResumableBuildId() {
        return blueprintManager.checkpointStore().latestActive()
                .map(BuildCheckpointStore.BuildCheckpoint::buildId)
                .orElse(null);
    }

    private static Map<String, String> loadedModsMap() {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            ModList modList = ModList.get();
            if (modList != null) {
                for (IModInfo info : modList.getMods()) {
                    if (info != null && info.getModId() != null) {
                        map.put(info.getModId().toLowerCase(Locale.ROOT), info.getVersion().toString());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return map;
    }

    private SyntheticPlayer requireOnlineCompanion() {
        SyntheticPlayer companion = activePlayer();
        if (companion == null) {
            throw new IllegalStateException("companion_offline: Companion is offline. Call POST /session/join first.");
        }
        return companion;
    }

    private SyntheticPlayer requireAliveCompanion() {
        SyntheticPlayer companion = requireOnlineCompanion();
        if (companion.isDeadOrDying() || companion.isAwaitingRespawn()) {
            throw new IllegalStateException("companion_dead: Companion is dead or awaiting respawn. Call POST /action/respawn first.");
        }
        return companion;
    }

    private Map<String, Object> formatActionStart(ActionRunner.StartResult start) {
        autonomyIdleTracker.resetIdle();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("action_id", start.actionId());
        body.put("type", start.type());
        body.put("status", start.statusLabel());
        body.put("replaced_action_id", start.replacedActionId());
        body.put("event_id", start.eventId());
        return body;
    }

    private static Direction parseDirection(@Nullable String rawFace) {
        if (rawFace == null || rawFace.isBlank()) {
            return Direction.UP;
        }
        Direction parsed = Direction.byName(rawFace.trim().toLowerCase(Locale.ROOT));
        return parsed != null ? parsed : Direction.UP;
    }

    private SafetyGuard.ClaimDecision checkChunkClaim(String dimension, int x, int y, int z, boolean interactOnly) {
        SyntheticPlayer companion = activePlayer();
        ServerLevel level = resolveLevelByName(dimension);
        if (companion == null || level == null) {
            return SafetyGuard.ClaimDecision.unclaimed();
        }
        return adapterRegistry.checkChunkClaim(companion, level, new BlockPos(x, y, z), interactOnly);
    }

    private boolean isPlayerPlacedBlock(String dimension, int x, int y, int z) {
        ServerLevel level = resolveLevelByName(dimension);
        if (level == null) {
            return false;
        }
        return PlayerBlockTracker.get(level).isPlayerPlaced(x, y, z);
    }

    @Nullable
    private ServerLevel resolveLevelByName(@Nullable String dimension) {
        if (dimension == null || dimension.isBlank()) {
            return server.overworld();
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    /**
     * Opens Muse's server-backed handoff inventory UI when a real player right-clicks her.
     */
    public void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        coopHandler.onEntityInteract(event, activePlayer());
    }

    public void onItemPickupPost(ItemEntityPickupEvent.Post event) {
        coopHandler.onItemPickupPost(event, activePlayer());
    }

    /**
     * Applies a validated {@code PATCH /identity} update, persists it to {@code config/muse_identity.json}
     * without changing Muse's fixed UUID, refreshes display names live, and syncs connected clients.
     */
    public BridgeState.IdentityUpdateResult updateIdentity(IdentityValidator.ValidatedPatch patch) {
        IdentityStore.IdentityProfile current = identityStore.current();
        String nextUsername = patch.username().orElse(current.username());
        String nextSource = patch.skinSource().orElse(current.skin().source());
        String nextValue = patch.skinValue().orElse(current.skin().value());
        String nextModel = patch.model().orElse(current.skin().model());

        IdentityStore.IdentityProfile updated = identityStore.updateProfile(
                nextUsername,
                new IdentityStore.SkinProfile(nextSource, nextValue, nextModel)
        );

        SyntheticPlayer companion = activePlayer();
        if (companion != null && !companion.companionUsername().equals(updated.username())) {
            companion.updateDisplayUsername(updated.username());
        }

        AureliaPayloads.broadcastToRealPlayers(server, IdentitySyncPayload.fromProfile(updated));

        boolean hasSkinValue = !IdentityValidator.SOURCE_NONE.equals(updated.skin().source())
                && !updated.skin().value().isBlank();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", updated.uuid().toString());
        payload.put("username", updated.username());
        payload.put("skin_source", updated.skin().source());
        payload.put("skin_model", updated.skin().model());
        payload.put("has_skin_value", hasSkinValue);
        payload.put("companion_online", companion != null);
        EventQueue.BridgeEvent event = bridgeState.eventQueue().publish("identity_updated", payload);

        LOGGER.info(
                "Updated companion identity uuid={} username={} skinSource={} model={}",
                updated.uuid(),
                updated.username(),
                updated.skin().source(),
                updated.skin().model()
        );

        return new BridgeState.IdentityUpdateResult(
                updated.uuid().toString(),
                updated.username(),
                updated.skin().source(),
                updated.skin().model(),
                hasSkinValue,
                companion != null,
                event.id()
        );
    }

    public void onLivingDamage(LivingDamageEvent.Post event) {
        SyntheticPlayer player = activePlayer();
        if (player == null || event.getEntity() != player) {
            return;
        }
        float damage = event.getNewDamage();
        if (damage <= 0.0f) {
            return;
        }
        this.lastDamageAtMs = System.currentTimeMillis();
        coopHandler.markExplicitSleep(false);
        if (event.getSource().getEntity() != null) {
            combatController.recordAttacker(event.getSource().getEntity());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", player.getUUID().toString());
        payload.put("username", player.companionUsername());
        payload.put("amount", round2(damage));
        payload.put("health", round2(player.getHealth()));
        payload.put("max_health", round2(player.getMaxHealth()));
        payload.put("damage_source", event.getSource().getMsgId());
        if (event.getSource().getEntity() != null) {
            payload.put("attacker", event.getSource().getEntity().getName().getString());
        }
        payload.put("dimension", player.serverLevel().dimension().location().toString());
        payload.put("x", round2(player.getX()));
        payload.put("y", round2(player.getY()));
        payload.put("z", round2(player.getZ()));
        bridgeState.eventQueue().publish("companion_damaged", payload);
    }

    /**
     * Executes a single-line player command (e.g. {@code /rtp}, {@code /tpa}, {@code /spawn}, {@code /back},
     * {@code /sethome}) as the companion with permission level {@code 0} (normal player, never operator).
     * Captures command feedback messages so the LLM sees the server's response immediately.
     */
    public Map<String, Object> commandAction(BridgeState.CommandActionRequest request) {
        SyntheticPlayer companion = activePlayer();
        if (companion == null) {
            throw new IllegalStateException("companion_offline: Companion is not active.");
        }
        String raw = request == null || request.command() == null ? "" : request.command().trim();
        if (raw.startsWith("/")) {
            raw = raw.substring(1).trim();
        }
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("command must be a non-empty string");
        }
        if (raw.length() > 256) {
            throw new IllegalArgumentException("command exceeds maximum length of 256 characters");
        }
        if (raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("command must be a single line");
        }

        List<String> output = new ArrayList<>();
        CommandSource captureSource = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                if (message != null) {
                    String text = message.getString();
                    if (!text.isBlank()) {
                        output.add(text);
                    }
                }
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };

        CommandSourceStack source = companion.createCommandSourceStack()
                .withPermission(0)
                .withSource(captureSource);

        server.getCommands().performPrefixedCommand(source, raw);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("command", "/" + raw);
        body.put("permission_level", 0);
        body.put("output", output);
        body.put("dimension", companion.serverLevel().dimension().location().toString());
        body.put("x", round2(companion.getX()));
        body.put("y", round2(companion.getY()));
        body.put("z", round2(companion.getZ()));
        return body;
    }

    /**
     * Dynamically lists all commands available to the companion at permission level {@code 0}
     * (normal player) directly from the live Brigadier dispatcher, with no hardcoded mod lists.
     */
    public Map<String, Object> listCommands() {
        SyntheticPlayer companion = activePlayer();
        if (companion == null) {
            throw new IllegalStateException("companion_offline: Companion is not active.");
        }

        CommandSourceStack source = companion.createCommandSourceStack().withPermission(0);
        var dispatcher = server.getCommands().getDispatcher();
        var root = dispatcher.getRoot();

        List<Map<String, Object>> commands = new ArrayList<>();
        for (var node : root.getChildren()) {
            if (!node.canUse(source)) {
                continue;
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", "/" + node.getName());
            var smartUsage = dispatcher.getSmartUsage(node, source);
            if (smartUsage != null && !smartUsage.isEmpty()) {
                List<String> usages = new ArrayList<>(smartUsage.values());
                entry.put("usage", usages);
            } else {
                entry.put("usage", List.of());
            }
            commands.add(entry);
        }
        commands.sort((a, b) -> String.valueOf(a.get("name")).compareTo(String.valueOf(b.get("name"))));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("permission_level", 0);
        body.put("count", commands.size());
        body.put("commands", commands);
        return body;
    }

    public void onLivingDeath(LivingDeathEvent event) {
        SyntheticPlayer player = activePlayer;
        if (player == null || event.getEntity() != player) {
            return;
        }
        String dim = player.serverLevel().dimension().location().toString();
        double x = round2(player.getX());
        double y = round2(player.getY());
        double z = round2(player.getZ());
        String cause = event.getSource().getMsgId();
        String timestamp = Instant.now().toString();

        this.lastDeath = new WorldStateSerializer.LastDeathData(dim, x, y, z, cause, timestamp);
        worldMemoryStore.recordDeath(dim, x, y, z, cause, timestamp);
        actionRunner.stop(player, "companion_died");
        coopHandler.markExplicitSleep(false);
        survivalReflexController.reset(player);
        combatController.reset(player);

        boolean autoRespawn = autoRespawnSupplier.getAsBoolean();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", player.getUUID().toString());
        payload.put("username", player.companionUsername());
        payload.put("damage_source", cause);
        payload.put("message", player.getCombatTracker().getDeathMessage().getString());
        payload.put("dimension", dim);
        payload.put("x", x);
        payload.put("y", y);
        payload.put("z", z);
        payload.put("auto_respawn", autoRespawn);
        payload.put("awaiting_respawn", !autoRespawn);
        payload.put("grave_recovery_locked", true);
        payload.put("guidance",
                "Grave and corpse recovery is locked while dead; call POST /action/respawn and wait for "
                        + "companion_respawned before calling recover_grave.");
        payload.put("timestamp", timestamp);
        bridgeState.eventQueue().publish("companion_died", payload);
    }

    /**
     * Teleports Muse safely to the given level and coordinates (supporting cross-dimension teleport).
     */
    public Optional<TeleportResult> teleportTo(ServerLevel targetLevel, double x, double y, double z, float yRot, float xRot) {
        SyntheticPlayer player = activePlayer();
        if (player == null) {
            return Optional.empty();
        }
        BlockPos requested = BlockPos.containing(x, y, z);
        Vec3 targetPos = isSafeStandingSpot(targetLevel, requested.getX(), requested.getY(), requested.getZ())
                ? new Vec3(x, y, z)
                : findSafeStandingPos(targetLevel, requested, SPAWN_NEAR_HORIZONTAL_RADIUS, SPAWN_NEAR_MIN_DY, SPAWN_NEAR_MAX_DY, false)
                        .map(pos -> new Vec3(pos.x() + 0.5, pos.y(), pos.z() + 0.5))
                        .orElse(new Vec3(x, y, z));

        player.teleportSafely(targetLevel, targetPos.x, targetPos.y, targetPos.z, yRot, xRot);
        return Optional.of(new TeleportResult(
                targetLevel.dimension().location().toString(),
                round2(targetPos.x),
                round2(targetPos.y),
                round2(targetPos.z)
        ));
    }

    /**
     * Relocates Muse out of tight spaces, holes, or hazards to a nearby open safe standing block.
     */
    public Optional<TeleportResult> unstuck() {
        SyntheticPlayer player = activePlayer();
        if (player == null) {
            return Optional.empty();
        }
        ServerLevel level = player.serverLevel();
        BlockPos origin = player.blockPosition();

        Optional<SafeSpotFinder.BlockPos3> safe = findSafeStandingPos(
                level,
                origin,
                UNSTUCK_HORIZONTAL_RADIUS,
                UNSTUCK_MIN_DY,
                UNSTUCK_MAX_DY,
                true
        );

        if (safe.isEmpty()) {
            int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, origin.getX(), origin.getZ());
            if (surfaceY > origin.getY() && isSafeStandingSpot(level, origin.getX(), surfaceY, origin.getZ())) {
                safe = Optional.of(new SafeSpotFinder.BlockPos3(origin.getX(), surfaceY, origin.getZ()));
            }
        }

        if (safe.isEmpty()) {
            return Optional.empty();
        }

        SafeSpotFinder.BlockPos3 dest = safe.get();
        double tx = dest.x() + 0.5;
        double ty = dest.y();
        double tz = dest.z() + 0.5;
        player.teleportSafely(level, tx, ty, tz, player.getYRot(), player.getXRot());
        return Optional.of(new TeleportResult(
                level.dimension().location().toString(),
                round2(tx),
                round2(ty),
                round2(tz)
        ));
    }

    /**
     * Captures the full {@code GET /world/state} snapshot on the server thread.
     */
    public WorldStateSerializer.WorldStateData captureWorldState() {
        List<String> dimensions = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            dimensions.add(level.dimension().location().toString());
        }

        ServerLevel overworld = server.overworld();
        long dayTime = overworld.getDayTime();
        long gameTime = overworld.getGameTime();
        String weather = overworld.isThundering()
                ? "thunder"
                : overworld.isRaining() ? "rain" : "clear";

        List<String> onlinePlayers = server.getPlayerList().getPlayers().stream()
                .map(player -> player instanceof SyntheticPlayer sp
                        ? sp.companionUsername()
                        : player.getGameProfile().getName())
                .toList();

        SyntheticPlayer companion = activePlayer();
        WorldStateSerializer.CompanionStateData companionData = companion != null
                ? captureCompanionState(
                        companion,
                        nearbyScanRadiusSupplier.getAsInt(),
                        survivalReflexController,
                        combatController,
                        spellRegistry,
                        lastDeath,
                        adapterRegistry,
                        unifiedStorageService,
                        bridgeState.activeActionSummary()
                )
                : null;

        return new WorldStateSerializer.WorldStateData(
                companionData != null,
                bridgeState.isWorldPaused(),
                bridgeState.autonomyMode().wireName(),
                dimensions,
                dayTime,
                gameTime,
                weather,
                onlinePlayers,
                bridgeState.eventQueue().latestEventId(),
                companionData
        );
    }

    /**
     * Broadcasts an in-game chat message attributed to Muse (or the specified sender) and updates
     * her HUD/overhead status label.
     */
    public String broadcastChat(@Nullable String requestedSender, String message, @Nullable String optionalStatus) {
        String sender = (requestedSender != null && !requestedSender.isBlank())
                ? requestedSender.trim()
                : (isOnline() ? activeUsername() : "Aurelia");
        Component component = Component.literal("<" + sender + "> " + message);
        server.getPlayerList().broadcastSystemMessage(component, false);
        actionRunner.onCompanionChatSent();
        autonomyIdleTracker.resetIdle();
        coopHandler.onCompanionChatSent(activePlayer(), optionalStatus);
        return sender;
    }

    private static WorldStateSerializer.CompanionStateData captureCompanionState(
            SyntheticPlayer companion,
            int nearbyScanRadius,
            SurvivalReflexController survivalController,
            CombatController combatController,
            SpellRegistry spellRegistry,
            @Nullable WorldStateSerializer.LastDeathData lastDeath,
            AdapterRegistry adapterRegistry,
            UnifiedStorageService unifiedStorageService,
            @Nullable Map<String, Object> currentAction
    ) {
        ServerLevel level = companion.serverLevel();
        String dimension = level.dimension().location().toString();
        WorldStateSerializer.Vec3Data position = new WorldStateSerializer.Vec3Data(
                round2(companion.getX()),
                round2(companion.getY()),
                round2(companion.getZ())
        );
        WorldStateSerializer.RotationData rotation = new WorldStateSerializer.RotationData(
                round2(companion.getYRot()),
                round2(companion.getXRot())
        );

        WorldStateSerializer.HeldItemsData heldItems = new WorldStateSerializer.HeldItemsData(
                toItemStackData(companion.getMainHandItem(), level.registryAccess()),
                toItemStackData(companion.getOffhandItem(), level.registryAccess())
        );
        WorldStateSerializer.InventorySummaryData inventorySummary = summarizeInventory(
                companion.getInventory(), level.registryAccess()
        );

        double radius = Math.max(1.0, nearbyScanRadius);
        double radiusSq = radius * radius;
        AABB searchBox = companion.getBoundingBox().inflate(radius);

        List<WorldStateSerializer.NearbyPlayerData> nearbyPlayers = new ArrayList<>();
        for (ServerPlayer other : level.players()) {
            if (other == companion || other.isSpectator()) {
                continue;
            }
            double distSq = companion.distanceToSqr(other);
            if (distSq <= radiusSq) {
                nearbyPlayers.add(new WorldStateSerializer.NearbyPlayerData(
                        other.getUUID().toString(),
                        other.getGameProfile().getName(),
                        round2(Math.sqrt(distSq)),
                        new WorldStateSerializer.Vec3Data(
                                round2(other.getX()),
                                round2(other.getY()),
                                round2(other.getZ())
                        )
                ));
            }
        }
        nearbyPlayers.sort(Comparator.comparingDouble(WorldStateSerializer.NearbyPlayerData::distance));
        if (nearbyPlayers.size() > WorldStateSerializer.MAX_NEARBY_PLAYERS) {
            nearbyPlayers = new ArrayList<>(nearbyPlayers.subList(0, WorldStateSerializer.MAX_NEARBY_PLAYERS));
        }

        List<WorldStateSerializer.NearbyEntityData> nearbyEntities = new ArrayList<>();
        for (Entity entity : level.getEntities(companion, searchBox, e -> !(e instanceof ServerPlayer) && !e.isSpectator())) {
            double distSq = companion.distanceToSqr(entity);
            if (distSq <= radiusSq) {
                ResourceLocation typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                EntityVariantExtractor.VariantInfo variantInfo = EntityVariantExtractor.extract(entity);
                nearbyEntities.add(new WorldStateSerializer.NearbyEntityData(
                        entity.getId(),
                        typeKey.toString(),
                        entity.getName().getString(),
                        entity.getType().getCategory().getName().toLowerCase(Locale.ROOT),
                        round2(Math.sqrt(distSq)),
                        new WorldStateSerializer.Vec3Data(
                                round2(entity.getX()),
                                round2(entity.getY()),
                                round2(entity.getZ())
                        ),
                        variantInfo.variant(),
                        variantInfo.color()
                ));
            }
        }
        nearbyEntities.sort(Comparator.comparingDouble(WorldStateSerializer.NearbyEntityData::distance));
        if (nearbyEntities.size() > WorldStateSerializer.MAX_NEARBY_ENTITIES) {
            nearbyEntities = new ArrayList<>(nearbyEntities.subList(0, WorldStateSerializer.MAX_NEARBY_ENTITIES));
        }

        WorldStateSerializer.SurvivalStatusData survivalStatus = new WorldStateSerializer.SurvivalStatusData(
                survivalController.activeReflexType(),
                survivalController.isRetreating(),
                survivalController.isEating(),
                survivalController.isDrinkingPotion(),
                combatController.isCombatActive(),
                combatController.isCombatActive() ? combatController.currentTargetId() : null,
                combatController.currentTargetName(),
                companion.isInLava(),
                companion.isOnFire(),
                companion.getAirSupply(),
                companion.getMaxAirSupply(),
                survivalController.foodSelector().eatenCount(),
                spellRegistry.providerIds()
        );

        List<WorldStateSerializer.CurioSlotData> curiosData = null;
        if (adapterRegistry.hasCuriosAccess()) {
            List<MuseModAdapter.CurioSlotEntry> slots = adapterRegistry.listCurioSlots(companion);
            curiosData = new ArrayList<>(slots.size());
            for (MuseModAdapter.CurioSlotEntry entry : slots) {
                curiosData.add(new WorldStateSerializer.CurioSlotData(
                        entry.slotType(),
                        entry.slotIndex(),
                        entry.cosmetic(),
                        toItemStackData(entry.stack(), level.registryAccess())
                ));
            }
        }

        WorldStateSerializer.BackpackSummaryData backpackData = null;
        StorageProvider.BackpackStats bpStats = unifiedStorageService.summarizeBackpacks(companion);
        if (bpStats != null) {
            backpackData = new WorldStateSerializer.BackpackSummaryData(
                    bpStats.count(),
                    bpStats.usedSlots(),
                    bpStats.totalSlots(),
                    bpStats.sources()
            );
        }

        List<WorldStateSerializer.StatusEffectData> effects = new ArrayList<>();
        for (MobEffectInstance instance : companion.getActiveEffects()) {
            var effect = instance.getEffect().value();
            ResourceLocation effectKey = BuiltInRegistries.MOB_EFFECT.getKey(effect);
            effects.add(new WorldStateSerializer.StatusEffectData(
                    effectKey != null ? effectKey.toString() : "unknown",
                    effect.getDisplayName().getString(),
                    instance.getAmplifier(),
                    instance.getDuration(),
                    instance.isInfiniteDuration(),
                    instance.isAmbient(),
                    instance.isVisible(),
                    instance.showIcon()
            ));
        }
        effects.sort(Comparator.comparing(WorldStateSerializer.StatusEffectData::id));

        return new WorldStateSerializer.CompanionStateData(
                companion.getUUID().toString(),
                companion.companionUsername(),
                dimension,
                position,
                rotation,
                round2(companion.getHealth()),
                round2(companion.getMaxHealth()),
                companion.getFoodData().getFoodLevel(),
                round2(companion.getFoodData().getSaturationLevel()),
                companion.experienceLevel,
                companion.onGround(),
                companion.isInWater(),
                companion.gameMode.getGameModeForPlayer().getName(),
                heldItems,
                inventorySummary,
                nearbyPlayers,
                nearbyEntities,
                survivalStatus,
                lastDeath,
                curiosData,
                backpackData,
                currentAction,
                companion.getInventory().selected,
                companion.isAlive() && !companion.isAwaitingRespawn(),
                companion.isAwaitingRespawn(),
                companion.isSleeping(),
                effects
        );
    }

    private static WorldStateSerializer.InventorySummaryData summarizeInventory(
            Inventory inventory,
            RegistryAccess registryAccess
    ) {
        int totalSlots = inventory.items.size();
        int usedSlots = 0;
        Map<ItemAggregateKey, ItemAggregate> aggregated = new LinkedHashMap<>();

        for (int i = 0; i < totalSlots; i++) {
            ItemStack stack = inventory.items.get(i);
            if (stack.isEmpty()) {
                continue;
            }
            usedSlots++;
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            String displayName = stack.getHoverName().getString();
            Map<String, Object> components = ItemComponentSupport.nonDefaultComponents(stack, registryAccess);
            ItemAggregateKey key = new ItemAggregateKey(id, components);
            aggregated.compute(key, (k, existing) -> existing == null
                    ? new ItemAggregate(id, stack.getCount(), displayName, components)
                    : new ItemAggregate(id, existing.count + stack.getCount(), existing.displayName, existing.components));
        }

        List<WorldStateSerializer.ItemStackData> items = new ArrayList<>(aggregated.size());
        for (ItemAggregate agg : aggregated.values()) {
            items.add(new WorldStateSerializer.ItemStackData(agg.id, agg.count, agg.displayName, agg.components));
        }

        return new WorldStateSerializer.InventorySummaryData(usedSlots, totalSlots - usedSlots, totalSlots, items);
    }

    @Nullable
    private static WorldStateSerializer.ItemStackData toItemStackData(ItemStack stack, RegistryAccess registryAccess) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        Map<String, Object> components = ItemComponentSupport.nonDefaultComponents(stack, registryAccess);
        return new WorldStateSerializer.ItemStackData(
                id, stack.getCount(), stack.getHoverName().getString(), components
        );
    }

    private SyntheticPlayer spawnIntoServer(IdentityStore.IdentityProfile profile) {
        int chunkRadius = Mth.clamp(
                maxChunkRadiusSupplier.getAsInt(),
                SyntheticPlayer.MIN_CHUNK_RADIUS,
                SyntheticPlayer.MAX_CHUNK_RADIUS
        );
        GameProfile gameProfile = new GameProfile(profile.uuid(), profile.username());
        ClientInformation clientInfo = new ClientInformation(
                "en_us",
                chunkRadius,
                ChatVisiblity.FULL,
                true,
                0x7F,
                HumanoidArm.RIGHT,
                false,
                true
        );
        CommonListenerCookie cookie = new CommonListenerCookie(
                gameProfile,
                0,
                clientInfo,
                false,
                ConnectionType.NEOFORGE
        );

        SyntheticConnection connection = new SyntheticConnection();
        SyntheticPlayer player = new SyntheticPlayer(
                server,
                server.overworld(),
                gameProfile,
                clientInfo,
                maxChunkRadiusSupplier
        );

        server.getPlayerList().placeNewPlayer(connection, player, cookie);

        SyntheticPacketListener listener = new SyntheticPacketListener(server, connection, player, cookie);
        connection.setSyntheticListener(listener);
        listener.resetPosition();

        this.activeConnection = connection;
        this.activePlayer = player;
        return player;
    }

    private long respawnCompanion(SyntheticPlayer deadPlayer, String source) {
        IdentityStore.IdentityProfile profile = identityStore.current();
        ServerLevel oldLevel = deadPlayer.serverLevel();
        oldLevel.removePlayerImmediately(deadPlayer, Entity.RemovalReason.KILLED);

        DimensionTransition transition = deadPlayer.findRespawnPositionAndUseSpawnBlock(false, DimensionTransition.DO_NOTHING);
        var respawnPosEvent = EventHooks.firePlayerRespawnPositionEvent(deadPlayer, transition, false);
        transition = respawnPosEvent.getDimensionTransition();

        ServerLevel respawnLevel = transition.newLevel();
        Vec3 respawnPos = transition.pos();
        float respawnYaw = transition.yRot();
        float respawnPitch = transition.xRot();

        boolean keepInventory = server.getGameRules().getBoolean(GameRules.RULE_KEEPINVENTORY);
        if (!keepInventory) {
            deadPlayer.getInventory().clearContent();
            deadPlayer.experienceLevel = 0;
            deadPlayer.experienceProgress = 0.0F;
            deadPlayer.totalExperience = 0;
        }

        deadPlayer.revive();
        deadPlayer.resetAfterDeath();
        coopHandler.markExplicitSleep(false);
        survivalReflexController.reset(deadPlayer);
        combatController.reset(deadPlayer);
        deadPlayer.setServerLevel(respawnLevel);

        ChunkPos respawnChunk = new ChunkPos(BlockPos.containing(respawnPos.x, respawnPos.y, respawnPos.z));
        respawnLevel.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, respawnChunk, 1, deadPlayer.getId());

        deadPlayer.moveTo(respawnPos.x, respawnPos.y, respawnPos.z, respawnYaw, respawnPitch);
        deadPlayer.setYHeadRot(respawnYaw);
        deadPlayer.setYBodyRot(respawnYaw);
        if (deadPlayer.connection != null) {
            deadPlayer.connection.resetPosition();
        }

        respawnLevel.addRespawnedPlayer(deadPlayer);
        deadPlayer.initInventoryMenu();
        EventHooks.firePlayerRespawnEvent(deadPlayer, false);

        Map<String, Object> pos = new LinkedHashMap<>();
        pos.put("x", round2(respawnPos.x));
        pos.put("y", round2(respawnPos.y));
        pos.put("z", round2(respawnPos.z));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("uuid", profile.uuid().toString());
        payload.put("username", profile.username());
        payload.put("source", source == null ? "unknown" : source);
        payload.put("dimension", respawnLevel.dimension().location().toString());
        payload.put("position", pos);
        payload.put("last_death", lastDeathMap());
        payload.put("grave_recovery_unlocked", true);
        EventQueue.BridgeEvent event = bridgeState.eventQueue().publish("companion_respawned", payload);

        LOGGER.info(
                "Respawned companion {} ({}) in {} at ({}, {}, {})",
                profile.username(),
                source,
                respawnLevel.dimension().location(),
                round2(respawnPos.x),
                round2(respawnPos.y),
                round2(respawnPos.z)
        );
        return event.id();
    }

    private void relocateFirstJoin(SyntheticPlayer spawned) {
        ServerPlayer host = findHostPlayer(spawned);
        if (host != null) {
            ServerLevel hostLevel = host.serverLevel();
            BlockPos hostPos = host.blockPosition();
            Optional<SafeSpotFinder.BlockPos3> nearSpot = findSafeStandingPos(
                    hostLevel,
                    hostPos,
                    SPAWN_NEAR_HORIZONTAL_RADIUS,
                    SPAWN_NEAR_MIN_DY,
                    SPAWN_NEAR_MAX_DY,
                    true
            );
            if (nearSpot.isPresent()) {
                SafeSpotFinder.BlockPos3 p = nearSpot.get();
                spawned.teleportSafely(hostLevel, p.x() + 0.5, p.y(), p.z() + 0.5, host.getYRot(), 0.0F);
            } else {
                spawned.teleportSafely(hostLevel, host.getX(), host.getY(), host.getZ(), host.getYRot(), 0.0F);
            }
            return;
        }

        ServerLevel level = spawned.serverLevel();
        BlockPos current = spawned.blockPosition();
        if (!isSafeStandingSpot(level, current.getX(), current.getY(), current.getZ())) {
            findSafeStandingPos(level, current, SPAWN_NEAR_HORIZONTAL_RADIUS, SPAWN_NEAR_MIN_DY, SPAWN_NEAR_MAX_DY, false)
                    .ifPresent(p -> spawned.teleportSafely(level, p.x() + 0.5, p.y(), p.z() + 0.5, spawned.getYRot(), 0.0F));
        }
    }

    @Nullable
    private ServerPlayer findHostPlayer(SyntheticPlayer self) {
        for (ServerPlayer candidate : server.getPlayerList().getPlayers()) {
            if (candidate != self && !(candidate instanceof SyntheticPlayer)) {
                return candidate;
            }
        }
        return null;
    }

    private boolean hasExistingPlayerData(UUID uuid) {
        Path playerDataDir = server.getWorldPath(LevelResource.PLAYER_DATA_DIR);
        return Files.exists(playerDataDir.resolve(uuid + ".dat"));
    }

    private static Optional<SafeSpotFinder.BlockPos3> findSafeStandingPos(
            ServerLevel level,
            BlockPos origin,
            int horizontalRadius,
            int minDy,
            int maxDy,
            boolean preferEscapeFromOrigin
    ) {
        return SafeSpotFinder.findSafeStandingSpot(
                new SafeSpotFinder.BlockPos3(origin.getX(), origin.getY(), origin.getZ()),
                horizontalRadius,
                minDy,
                maxDy,
                preferEscapeFromOrigin,
                (x, y, z) -> isSafeStandingSpot(level, x, y, z),
                (x, y, z) -> isPassableClearSpace(level, x, y, z)
        );
    }

    private static boolean isSafeStandingSpot(ServerLevel level, int x, int y, int z) {
        if (y <= level.getMinBuildHeight() || y + 1 >= level.getMaxBuildHeight()) {
            return false;
        }
        BlockPos floorPos = new BlockPos(x, y - 1, z);
        BlockState floorState = level.getBlockState(floorPos);
        if (floorState.getCollisionShape(level, floorPos).isEmpty() || isHazardousBlock(floorState)) {
            return false;
        }
        return isPassableClearSpace(level, x, y, z) && isPassableClearSpace(level, x, y + 1, z);
    }

    private static boolean isPassableClearSpace(ServerLevel level, int x, int y, int z) {
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        BlockState state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty() || isHazardousBlock(state)) {
            return false;
        }
        return state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean isHazardousBlock(BlockState state) {
        return state.is(Blocks.LAVA)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.SWEET_BERRY_BUSH)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.WITHER_ROSE)
                || state.is(Blocks.NETHER_PORTAL)
                || state.is(Blocks.END_PORTAL);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record ItemAggregateKey(String id, @Nullable Map<String, Object> components) {
    }

    private record ItemAggregate(
            String id,
            int count,
            String displayName,
            @Nullable Map<String, Object> components
    ) {
    }

    public record TeleportResult(
            String dimension,
            double x,
            double y,
            double z
    ) {
    }

    /**
     * Pure Java safe-spot selection helper compiled as an independent class so it can be unit-tested offline.
     */
    public static final class SafeSpotFinder {

        private SafeSpotFinder() {
        }

        /**
         * Searches around {@code origin} for a safe standing block.
         *
         * <p>When {@code preferEscapeFromOrigin} is {@code true}, the exact origin cell is excluded and
         * open spots (those with at least one passable horizontal exit at feet+head level) are preferred
         * over enclosed 1x2 pits.
         */
        public static Optional<BlockPos3> findSafeStandingSpot(
                BlockPos3 origin,
                int horizontalRadius,
                int minDy,
                int maxDy,
                boolean preferEscapeFromOrigin,
                SpotPredicate safeSpotCheck,
                SpotPredicate passableCheck
        ) {
            List<BlockPos3> candidates = new ArrayList<>();
            for (int dx = -horizontalRadius; dx <= horizontalRadius; dx++) {
                for (int dz = -horizontalRadius; dz <= horizontalRadius; dz++) {
                    if (dx * dx + dz * dz > horizontalRadius * horizontalRadius) {
                        continue;
                    }
                    for (int dy = minDy; dy <= maxDy; dy++) {
                        if (preferEscapeFromOrigin && dx == 0 && dy == 0 && dz == 0) {
                            continue;
                        }
                        candidates.add(new BlockPos3(origin.x() + dx, origin.y() + dy, origin.z() + dz));
                    }
                }
            }

            candidates.sort(Comparator.comparingInt(pos -> scoreCandidate(origin, pos)));

            BlockPos3 fallbackSafe = null;
            for (BlockPos3 candidate : candidates) {
                if (!safeSpotCheck.test(candidate.x(), candidate.y(), candidate.z())) {
                    continue;
                }
                if (!preferEscapeFromOrigin || hasHorizontalExit(candidate, passableCheck)) {
                    return Optional.of(candidate);
                }
                if (fallbackSafe == null) {
                    fallbackSafe = candidate;
                }
            }
            return Optional.ofNullable(fallbackSafe);
        }

        private static int scoreCandidate(BlockPos3 origin, BlockPos3 pos) {
            int dx = pos.x() - origin.x();
            int dy = pos.y() - origin.y();
            int dz = pos.z() - origin.z();
            return (dx * dx + dz * dz) * 4 + Math.abs(dy) * 3 + (dy < 0 ? 2 : 0);
        }

        private static boolean hasHorizontalExit(BlockPos3 pos, SpotPredicate passableCheck) {
            int[][] dirs = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : dirs) {
                int nx = pos.x() + d[0];
                int nz = pos.z() + d[1];
                if (passableCheck.test(nx, pos.y(), nz) && passableCheck.test(nx, pos.y() + 1, nz)) {
                    return true;
                }
            }
            return false;
        }

        @FunctionalInterface
        public interface SpotPredicate {
            boolean test(int x, int y, int z);
        }

        public record BlockPos3(int x, int y, int z) {
        }
    }
}

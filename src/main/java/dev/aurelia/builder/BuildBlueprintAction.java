package dev.aurelia.builder;

import dev.aurelia.action.CompanionAction;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.SpatialBlockageSummary;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.network.GhostPreviewPayload;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.ContainerInspector;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Interruptible 20 TPS Survival blueprint placement action executed inside {@code ActionRunner}.
 *
 * <p>Enforces:
 * <ul>
 *   <li>Survival reach ({@code <= 4.5} blocks) with {@link FlightHierarchy} / auto-cleaned scaffolding</li>
 *   <li>{@link SafetyGuard} foreign-claim hard denials, player-block rules, and rare-item locks</li>
 *   <li>Real item consumption + automatic restocking from backpacks and indexed {@code base_chest_map} chests</li>
 *   <li>Exact {@link BlockState} placement (stairs/slabs/doors/beds/logs/orientation)</li>
 *   <li>Atomic anti-crash checkpoints flushed every {@code checkpointEveryBlocks}, on pause/cancel/shutdown</li>
 * </ul>
 */
public final class BuildBlueprintAction implements CompanionAction {

    private static final double SURVIVAL_REACH = 4.5;
    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia");
    private static final int MAX_RESTOCK_ATTEMPTS_PER_ITEM = 2;
    private static final int MAX_BREAK_TICKS_DEFAULT = 200;
    private static final int PREVIEW_FLUSH_INTERVAL = 8;

    private static final List<Item> SCAFFOLD_CANDIDATES = List.of(
            Items.SCAFFOLDING, Items.DIRT, Items.COBBLESTONE, Items.NETHERRACK, Items.OAK_PLANKS
    );

    private final String actionId;
    private final String buildId;
    private final Blueprint blueprint;
    private final List<BuildPlanOrderer.OrderedBlock> orderedBlocks;
    private final String dimension;
    private final BlockPos origin;
    private final int rotation;
    private final String mirror;
    private final boolean clearObstructions;
    private final Map<String, String> paletteRemap;
    private final String previewId;
    @Nullable
    private final String confirmationId;

    private final BuildCheckpointStore checkpointStore;
    private final UnifiedStorageService storageService;
    private final WorldMemoryStore memoryStore;
    private final EventQueue eventQueue;
    private final int placeCooldownTicks;
    private final int checkpointEveryBlocks;
    private final double restockMaxDistance;
    private final String createdAt;

    private final byte[] placedBitmask;
    private int cursor = 0;
    private int placedCount;
    private int skippedCount;
    private int currentLayerY;
    private int placedSinceCheckpoint = 0;
    private int cooldownTicks = 0;
    private boolean startedEventEmitted = false;
    private boolean terminalCheckpointWritten = false;
    private String lastStatusLabel = "building";

    // Restocking state
    @Nullable
    private RestockTask restockTask;
    private final Map<String, Integer> restockAttempts = new LinkedHashMap<>();

    // Obstruction clearing state
    @Nullable
    private BlockPos breakingPos;
    private float breakProgress = 0.0f;
    private int breakTicks = 0;

    // Temporary scaffolding tracking (auto-cleaned after build)
    private final LinkedHashSet<BlockPos> placedScaffolding = new LinkedHashSet<>();
    private final List<BlockPos> scaffoldingCleanupQueue = new ArrayList<>();
    private boolean cleaningUpScaffolding = false;
    private final List<GhostPreviewPayload.BlockEntry> pendingPreviewUpdates = new ArrayList<>();
    @Nullable
    private BlockPos activeMoveTargetPos;
    private boolean approachingUnloaded;
    private @Nullable Vec3 rejectedPlacementStance;
    @Nullable
    private BlockPos centerNudgeTarget;

    // Spatial planner, dynamic scheduler, clear phase, batch restock, anti-trap state
    private final BlueprintSpatialPlanner spatialPlanner;
    private final BlueprintWorkScheduler scheduler;
    private final Map<BlockPos, Integer> originalIndexByWorldPos = new HashMap<>();
    private final Set<BlockPos> placedByThisBuild = new LinkedHashSet<>();
    private final Set<BlockPos> protectedClearPositions = new HashSet<>();
    @Nullable
    private List<BlueprintSpatialPlanner.ClearTarget> clearPlan;
    private int clearIndex = 0;
    private boolean clearPhaseCompleted = false;
    @Nullable
    private BlockPos clearDisplacementPos;
    private boolean batchRestockRan = false;
    private boolean sidestepping = false;
    private int sidestepTicks = 0;
    @Nullable
    private BlueprintWorkScheduler.ScheduledBlock currentScheduled;
    @Nullable
    private BlockPos evacuationGoal;
    @Nullable
    private BlockPos evacuationFillCell;
    private boolean evacuationFlying = false;
    private int evacuationTicks = 0;
    private boolean trapEscapeActive = false;
    private int trapEscapePhase = 0;
    private int trapEscapeTicks = 0;
    private int trapEscapeTargetIndex = -1;
    @Nullable
    private BlockPos trapEscapeEvacGoal;

    public BuildBlueprintAction(
            String actionId,
            String buildId,
            Blueprint blueprint,
            String dimension,
            BlockPos origin,
            int rotation,
            String mirror,
            boolean clearObstructions,
            Map<String, String> paletteRemap,
            String previewId,
            @Nullable String confirmationId,
            BuildCheckpointStore checkpointStore,
            UnifiedStorageService storageService,
            WorldMemoryStore memoryStore,
            EventQueue eventQueue,
            int placeCooldownTicks,
            int checkpointEveryBlocks,
            double restockMaxDistance,
            @Nullable BuildCheckpointStore.BuildCheckpoint resumedFrom
    ) {
        this.actionId = Objects.requireNonNull(actionId, "actionId");
        this.buildId = Objects.requireNonNull(buildId, "buildId");
        this.blueprint = Objects.requireNonNull(blueprint, "blueprint");
        this.orderedBlocks = BuildPlanOrderer.order(blueprint);
        this.dimension = Objects.requireNonNull(dimension, "dimension");
        this.origin = Objects.requireNonNull(origin, "origin");
        this.rotation = rotation;
        this.mirror = mirror == null ? "none" : mirror;
        this.clearObstructions = clearObstructions;
        this.paletteRemap = paletteRemap == null ? Map.of() : Map.copyOf(paletteRemap);
        this.previewId = previewId == null ? "" : previewId;
        this.confirmationId = confirmationId;
        this.checkpointStore = Objects.requireNonNull(checkpointStore, "checkpointStore");
        this.storageService = Objects.requireNonNull(storageService, "storageService");
        this.memoryStore = Objects.requireNonNull(memoryStore, "memoryStore");
        this.eventQueue = Objects.requireNonNull(eventQueue, "eventQueue");
        this.placeCooldownTicks = Math.max(1, placeCooldownTicks);
        this.checkpointEveryBlocks = Math.max(1, checkpointEveryBlocks);
        this.restockMaxDistance = Math.max(4.0, restockMaxDistance);

        if (resumedFrom != null) {
            this.createdAt = resumedFrom.createdAt();
            this.placedBitmask = BuildCheckpointStore.decodeBitmask(resumedFrom.placedBitmaskBase64(), blueprint.blockCount());
            this.placedCount = resumedFrom.placedCount();
            this.skippedCount = resumedFrom.skippedCount();
            this.currentLayerY = resumedFrom.currentLayerY();
        } else {
            this.createdAt = Instant.now().toString();
            this.placedBitmask = BuildCheckpointStore.newBitmask(blueprint.blockCount());
            this.placedCount = 0;
            this.skippedCount = 0;
            this.currentLayerY = origin.getY();
        }
        this.spatialPlanner = BlueprintSpatialPlanner.analyze(blueprint);
        this.scheduler = new BlueprintWorkScheduler(blueprint, placedBitmask, spatialPlanner);
        for (BuildPlanOrderer.OrderedBlock ob : orderedBlocks) {
            BlockPos worldPos = origin.offset(ob.x(), ob.y(), ob.z());
            originalIndexByWorldPos.put(worldPos, ob.originalIndex());
        }
    }

    public String buildId() {
        return buildId;
    }

    public String blueprintId() {
        return blueprint.blueprintId();
    }

    public String previewId() {
        return previewId;
    }

    @Override
    public String id() {
        return actionId;
    }

    @Override
    public String type() {
        return "build_blueprint";
    }

    @Override
    public String statusLabel() {
        return lastStatusLabel;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("build_id", buildId);
        map.put("blueprint_id", blueprint.blueprintId());
        map.put("dimension", dimension);
        map.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
        map.put("placed_count", placedCount);
        map.put("skipped_count", skippedCount);
        map.put("total_blocks", blueprint.blockCount());
        map.put("current_layer_y", currentLayerY);
        return map;
    }

    /**
     * Persists a paused checkpoint cleanly (used by {@code /aurelia build pause} and server shutdown).
     */
    public BuildCheckpointStore.BuildCheckpoint pauseAndFlush(MinecraftServer server, String reason) {
        return pauseAndFlush(server, null, reason);
    }

    public BuildCheckpointStore.BuildCheckpoint pauseAndFlush(MinecraftServer server, @Nullable SyntheticPlayer companion, String reason) {
        if (!terminalCheckpointWritten) {
            terminalCheckpointWritten = true;
            cleanupScaffoldingImmediate(server, companion);
            BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_PAUSED, reason);
            flushPreviewUpdates(server);
            Map<String, Object> payload = new LinkedHashMap<>(cp.toPublicMap());
            payload.put("reason", reason == null ? "paused" : reason);
            eventQueue.publish("build_paused", payload);
            return cp;
        }
        return checkpointStore.get(buildId).orElse(null);
    }

    /**
     * Persists a cancelled checkpoint and clears the Ghost Preview (used by {@code /aurelia build cancel}).
     */
    public void cancelAndFlush(MinecraftServer server, String reason) {
        cancelAndFlush(server, null, reason);
    }

    public void cancelAndFlush(MinecraftServer server, @Nullable SyntheticPlayer companion, String reason) {
        if (!terminalCheckpointWritten) {
            terminalCheckpointWritten = true;
            cleanupScaffoldingImmediate(server, companion);
            BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_CANCELLED, reason);
            broadcastClearPreview(server);
            Map<String, Object> payload = new LinkedHashMap<>(cp.toPublicMap());
            payload.put("reason", reason == null ? "cancelled" : reason);
            eventQueue.publish("build_cancelled", payload);
        }
    }

    @Override
    public void onCancel(ActionContext ctx) {
        ctx.locomotion().stop(ctx.companion());
        clearBreakCrack(ctx.companion());
        if (!terminalCheckpointWritten) {
            // Treat external replacement/stop/leave as a resumable pause checkpoint
            pauseAndFlush(ctx.server(), ctx.companion(), "interrupted");
        }
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = resolveLevel(ctx.server(), dimension);
        if (level == null) {
            return failWithCheckpoint(ctx.server(), "unknown_dimension", "Target dimension '" + dimension + "' is not loaded");
        }
        if (!companion.serverLevel().dimension().location().toString().equals(dimension)) {
            return failWithCheckpoint(ctx.server(), "wrong_dimension",
                    "Companion is in " + companion.serverLevel().dimension().location() + " but build target is in " + dimension);
        }

        if (!startedEventEmitted) {
            startedEventEmitted = true;
            saveCheckpoint(BuildCheckpointStore.STATUS_IN_PROGRESS, null);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("build_id", buildId);
            payload.put("blueprint_id", blueprint.blueprintId());
            payload.put("dimension", dimension);
            payload.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
            payload.put("total_blocks", blueprint.blockCount());
            payload.put("resumed", (placedCount + skippedCount) > 0);
            eventQueue.publish("build_started", payload);
        }

        if (cleaningUpScaffolding) {
            return tickScaffoldingCleanup(ctx, level);
        }

        // Handle active chest restocking trip
        if (restockTask != null) {
            return tickRestock(ctx, level);
        }

        if (evacuationGoal != null) {
            return tickEvacuation(ctx, level);
        }
        if (trapEscapeActive) {
            return tickTrappedEscape(ctx, level);
        }

        if (cooldownTicks > 0) {
            cooldownTicks--;
            return ActionTickResult.running();
        }

        if (clearObstructions && !clearPhaseCompleted) {
            return tickClearPhase(ctx, level);
        }
        if (!batchRestockRan) {
            batchRestockRan = true;
            attemptBatchProviderPull(ctx, companion, level);
        }

        // Select the next dynamic scheduler block, auto-marking already matching world blocks.
        BuildPlanOrderer.OrderedBlock next = null;
        BlockState nextTargetState = null;
        while (true) {
            Optional<BlueprintWorkScheduler.ScheduledBlock> opt = scheduler.next(
                    companion.getBlockX(), companion.getBlockY(), companion.getBlockZ());
            if (opt.isEmpty()) {
                break;
            }
            BlueprintWorkScheduler.ScheduledBlock sb = opt.get();
            BlockPos worldPos = origin.offset(sb.x(), sb.y(), sb.z());
            if (!level.isLoaded(worldPos)) {
                lastStatusLabel = "moving";
                if (!worldPos.equals(activeMoveTargetPos) || !approachingUnloaded) {
                    activeMoveTargetPos = worldPos;
                    approachingUnloaded = true;
                    ctx.locomotion().setTarget(Vec3.atCenterOf(worldPos), 3.0, false, true, true, confirmationId);
                }
                var outcome = ctx.locomotion().tick(companion);
                if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED
                        || outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED && !level.isLoaded(worldPos)) {
                    ctx.locomotion().stop(companion);
                    activeMoveTargetPos = null;
                    approachingUnloaded = false;
                    scheduler.deferForRetry(sb.originalIndex(), BlueprintWorkScheduler.FailureKind.UNREACHABLE,
                            "Placement chunk is not loaded", null);
                }
                return ActionTickResult.running();
            }

            BlockState targetState = resolveMinecraftBlockState(sb.state());
            if (targetState == null) {
                return failWithCheckpoint(ctx.server(), "unloaded_block",
                        "Block '" + sb.state() + "' is not registered in the current modpack");
            }

            BlockState currentState = level.getBlockState(worldPos);
            if (statesMatch(currentState, targetState, sb.state())) {
                BuildCheckpointStore.setBit(placedBitmask, sb.originalIndex());
                skippedCount++;
                scheduler.markPlaced(sb.originalIndex());
                currentLayerY = worldPos.getY();
                pendingPreviewUpdates.add(new GhostPreviewPayload.BlockEntry(
                        sb.x(), sb.y(), sb.z(), GhostPreviewPayload.BlockEntry.FLAG_PLACED
                ));
                placedSinceCheckpoint++;
                maybeFlushCheckpointAndPreview(ctx.server());
                continue;
            }
            next = new BuildPlanOrderer.OrderedBlock(sb.originalIndex(), sb.x(), sb.y(), sb.z(), sb.state(), false);
            nextTargetState = targetState;
            currentScheduled = sb;
            break;
        }

        // All eligible blocks done: either max-progress deferred remainder or complete build.
        if (next == null) {
            ctx.locomotion().stop(companion);
            if (scheduler.hasRemainingWork()) {
                scheduler.forceTerminalizeRetries();
                return pauseForDeferredWork(ctx.server(), companion,
                        "placement_unreachable", "No more eligible blocks can make progress");
            }
            if (!placedScaffolding.isEmpty()) {
                scaffoldingCleanupQueue.clear();
                scaffoldingCleanupQueue.addAll(placedScaffolding);
                scaffoldingCleanupQueue.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
                cleaningUpScaffolding = true;
                lastStatusLabel = "cleanup";
                return ActionTickResult.running();
            }
            return completeBuild(ctx.server());
        }

        int originalIndex = next.originalIndex();
        BlockPos targetPos = origin.offset(next.x(), next.y(), next.z());
        BlockState targetState = nextTargetState;
        if (targetState == null) {
            targetState = resolveMinecraftBlockState(next.state());
            if (targetState == null) {
                return failWithCheckpoint(ctx.server(), "unloaded_block",
                        "Block '" + next.state() + "' is not registered in the current modpack");
            }
        }

        // Clean up our own tracked scaffolding occupying the target cell even when clear_obstructions=false
        if (placedScaffolding.contains(targetPos)) {
            removeTrackedScaffold(level, companion, targetPos);
        }

        // SafetyGuard hard-deny foreign claims check
        String targetBlockId = BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString();
        SafetyGuard.SafetyDecision placeSafety = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.PLACE, dimension,
                targetPos.getX(), targetPos.getY(), targetPos.getZ(),
                targetBlockId, false, confirmationId
        );
        if (placeSafety.hardDenied()) {
            scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                    placeSafety.code() + ": " + placeSafety.reason(), null);
            return ActionTickResult.running();
        }

        // Never place a block overlapping the companion's own live hitbox
        if (companion.getBoundingBox().intersects(new AABB(targetPos))) {
            return beginOrTickSidestep(ctx, level, targetPos, originalIndex);
        }
        if (sidestepping) {
            ctx.locomotion().stop(companion);
            sidestepping = false;
            sidestepTicks = 0;
        }

        // Before sealing an enclosed cavity, clean interior scaffolding and evacuate the companion
        ActionTickResult presealHold = tickPreSeal(ctx, level, currentScheduled);
        if (presealHold != null) {
            return presealHold;
        }

        // Reach the placement before transferring or consuming its materials.
        if (!canReachPlacement(companion, companion.position(), targetPos)) {
            return tickPlacementApproach(ctx, targetPos, originalIndex);
        }
        if (activeMoveTargetPos != null) {
            ctx.locomotion().stop(companion);
            activeMoveTargetPos = null;
            approachingUnloaded = false;
            rejectedPlacementStance = null;
        }

        // Check survival item requirements before placement
        BlockState existing = level.getBlockState(targetPos);
        int neededItems = computeRequiredItemCount(next.state(), existing, targetState);
        Item requiredItem = targetState.getBlock().asItem();
        if (neededItems > 0 && requiredItem != Items.AIR) {
            String itemId = BuiltInRegistries.ITEM.getKey(requiredItem).toString();
            // SafetyGuard rare-item check
            SafetyGuard.SafetyDecision rare = ctx.safetyGuard().evaluateRareItem(itemId, null, confirmationId);
            if (!rare.allowed()) {
                scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                        rare.code() + ": " + rare.reason(), null);
                return ActionTickResult.running();
            }

            int have = countItemInInventory(companion.getInventory(), requiredItem);
            if (have < neededItems) {
                // Tier 2/3: try pulling directly from backpack/network storage providers
                storageService.pullFromProviders(companion, itemId, Math.max(neededItems, Math.min(64, remainingCountForItem(itemId))), ctx.safetyGuard(), confirmationId);
                have = countItemInInventory(companion.getInventory(), requiredItem);
            }
            if (have < neededItems) {
                // Tier 4: check indexed base_chest_map chests within restockMaxDistance
                int attempts = restockAttempts.getOrDefault(itemId, 0);
                int want = Math.max(neededItems, Math.min(64, remainingCountForItem(itemId)));
                if (attempts < MAX_RESTOCK_ATTEMPTS_PER_ITEM
                        && tryStartBatchChestRestock(ctx, companion, level, itemId, want)) {
                    restockAttempts.put(itemId, attempts + 1);
                    return ActionTickResult.running();
                }
                int missingUnits = Math.max(1, neededItems - have);
                String reason = "Out of " + itemId + " (need " + neededItems + ", have " + have + ") for block at ("
                        + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + ")";
                scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.MISSING_MATERIAL,
                        reason, itemId);
                if (missingUnits > 1) {
                    scheduler.recordMissingMaterial(itemId, missingUnits - 1);
                }
                return ActionTickResult.running();
            }
            restockAttempts.remove(itemId);
        }

        // If an obstructing non-replaceable block occupies targetPos, handle it safely
        if (!canReplace(existing, targetState)) {
            if (!clearObstructions) {
                BuildCheckpointStore.setBit(placedBitmask, next.originalIndex());
                skippedCount++;
                scheduler.markPlaced(originalIndex);
                placedSinceCheckpoint++;
                maybeFlushCheckpointAndPreview(ctx.server());
                return ActionTickResult.running();
            }
            return tickClearObstruction(ctx, level, targetPos, existing, originalIndex);
        }

        clearBreakCrack(companion);

        // Capture a 1-count copy (preserving DataComponents) before consuming real survival item(s)
        ItemStack placedStack = ItemStack.EMPTY;
        if (neededItems > 0 && requiredItem != Items.AIR) {
            placedStack = findMatchingStackCopy(companion.getInventory(), requiredItem);
            if (!consumeItems(companion.getInventory(), requiredItem, neededItems)) {
                String itemId = BuiltInRegistries.ITEM.getKey(requiredItem).toString();
                scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.MISSING_MATERIAL,
                        "Failed to consume " + neededItems + "x " + itemId, itemId);
                return ActionTickResult.running();
            }
        }

        // Face target block, place exact BlockState, swing hand, play authentic sound
        companion.lookAt(EntityAnchorArgument.Anchor.EYES, Vec3.atCenterOf(targetPos));
        companion.setYBodyRot(companion.getYHeadRot());
        companion.swing(InteractionHand.MAIN_HAND, true);

        placeExactState(level, companion, targetPos, targetState, next.state(), placedStack);

        SoundType sound = targetState.getSoundType(level, targetPos, companion);
        level.playSound(null, targetPos, sound.getPlaceSound(), SoundSource.BLOCKS,
                (sound.getVolume() + 1.0F) * 0.5F, sound.getPitch() * 0.8F);

        BuildCheckpointStore.setBit(placedBitmask, originalIndex);
        scheduler.markPlaced(originalIndex);
        placedByThisBuild.add(targetPos.immutable());
        placedCount++;
        currentLayerY = targetPos.getY();
        placedSinceCheckpoint++;
        cooldownTicks = placeCooldownTicks;
        lastStatusLabel = "building";

        pendingPreviewUpdates.add(new GhostPreviewPayload.BlockEntry(
                next.x(), next.y(), next.z(), GhostPreviewPayload.BlockEntry.FLAG_PLACED
        ));

        maybeFlushCheckpointAndPreview(ctx.server());
        return ActionTickResult.running();
    }

    private ActionTickResult tickClearObstruction(ActionContext ctx, ServerLevel level, BlockPos pos, BlockState state,
                                                  int originalIndex) {
        SyntheticPlayer companion = ctx.companion();
        String existingId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        boolean hasBe = level.getBlockEntity(pos) != null;
        SafetyGuard.SafetyDecision breakSafety = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.BREAK, dimension,
                pos.getX(), pos.getY(), pos.getZ(),
                existingId, hasBe, confirmationId
        );
        if (!breakSafety.allowed()) {
            scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                    breakSafety.code() + ": " + breakSafety.reason(), null);
            return ActionTickResult.running();
        }

        if (!pos.equals(breakingPos)) {
            clearBreakCrack(companion);
            breakingPos = pos;
            breakProgress = 0.0f;
            breakTicks = 0;
        }
        breakTicks++;
        float destroySpeed = state.getDestroySpeed(level, pos);
        if (destroySpeed < 0.0f) {
            scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                    "Cannot break unbreakable block " + existingId + " at (" + pos.toShortString() + ")", null);
            clearBreakCrack(companion);
            return ActionTickResult.running();
        }
        LocomotionController.selectBestToolForBlock(companion, state);
        float step = Math.max(0.05f, state.getDestroyProgress(companion, level, pos));
        breakProgress += step;
        companion.swing(InteractionHand.MAIN_HAND, true);
        int stage = Math.min(9, (int) (breakProgress * 10.0f));
        level.destroyBlockProgress(companion.getId(), pos, stage);

        if (breakProgress >= 1.0f || breakTicks >= MAX_BREAK_TICKS_DEFAULT) {
            breakBlockWithDrops(companion, level, pos);
            clearBreakCrack(companion);
        }
        return ActionTickResult.running();
    }

    private ActionTickResult tickRestock(ActionContext ctx, ServerLevel level) {
        SyntheticPlayer companion = ctx.companion();
        RestockTask task = this.restockTask;
        Vec3 chestCenter = Vec3.atCenterOf(task.chestPos);
        if (companion.getEyePosition().distanceTo(chestCenter) > SURVIVAL_REACH) {
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.MOVING) {
                return ActionTickResult.running();
            }
            if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED
                    || companion.getEyePosition().distanceTo(chestCenter) > SURVIVAL_REACH + 1.0) {
                this.restockTask = null;
                this.activeMoveTargetPos = null;
                String missingId = task.items.keySet().stream().findFirst().orElse(null);
                scheduler.deferTerminal(currentScheduled != null ? currentScheduled.originalIndex() : -1,
                        BlueprintWorkScheduler.FailureKind.MISSING_MATERIAL,
                        "Could not reach restock chest at (" + task.chestPos.toShortString() + ")", missingId);
                return ActionTickResult.running();
            }
        }

        ctx.locomotion().stop(companion);
        for (Map.Entry<String, Integer> entry : task.items.entrySet()) {
            BridgeState.ContainerTransferRequest req = new BridgeState.ContainerTransferRequest(
                    new BridgeState.BlockPosInput(task.chestPos.getX(), task.chestPos.getY(), task.chestPos.getZ()),
                    dimension,
                    "withdraw",
                    entry.getKey(),
                    null,
                    null,
                    entry.getValue(),
                    null,
                    confirmationId
            );
            ContainerInspector.transfer(companion, req, ctx.safetyGuard(), memoryStore);
        }
        this.restockTask = null;
        this.lastStatusLabel = "building";
        return ActionTickResult.running();
    }

    private ActionTickResult tickScaffoldingCleanup(ActionContext ctx, ServerLevel level) {
        SyntheticPlayer companion = ctx.companion();
        if (scaffoldingCleanupQueue.isEmpty()) {
            placedScaffolding.clear();
            cleanupScaffoldingImmediate(ctx.server(), companion);
            cleaningUpScaffolding = false;
            return completeBuild(ctx.server());
        }
        BlockPos pos = scaffoldingCleanupQueue.remove(0);
        placedScaffolding.remove(pos);
        if (level.isLoaded(pos)) {
            BlockState state = level.getBlockState(pos);
            if (!state.isAir()) {
                Item drop = state.getBlock().asItem();
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                if (drop != Items.AIR) {
                    ItemStack stack = new ItemStack(drop, 1);
                    if (!companion.getInventory().add(stack)) {
                        companion.drop(stack, false);
                    }
                }
            }
        }
        return ActionTickResult.running();
    }

    private void cleanupScaffoldingImmediate(MinecraftServer server, @Nullable SyntheticPlayer companion) {
        ServerLevel level = resolveLevel(server, dimension);
        if (level == null || placedScaffolding.isEmpty()) {
            return;
        }
        List<BlockPos> toClean = new ArrayList<>(placedScaffolding);
        toClean.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
        placedScaffolding.clear();
        for (BlockPos pos : toClean) {
            if (level.isLoaded(pos)) {
                BlockState state = level.getBlockState(pos);
                if (!state.isAir()) {
                    Item drop = state.getBlock().asItem();
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    if (companion != null && drop != Items.AIR) {
                        giveItem(companion, new ItemStack(drop, 1));
                    }
                }
            }
        }
        // Safety sweep: remove any untracked vanilla scaffolding left inside an enclosed cavity
        sweepCavityScaffolding(level, companion);
    }

    private void sweepCavityScaffolding(ServerLevel level, @Nullable SyntheticPlayer companion) {
        if (!spatialPlanner.hasEnclosedCavity()) {
            return;
        }
        BlueprintSpatialPlanner.Bounds bounds = spatialPlanner.cavityBounds();
        for (int y = bounds.maxY(); y >= bounds.minY(); y--) {
            for (int z = bounds.minZ(); z <= bounds.maxZ(); z++) {
                for (int x = bounds.minX(); x <= bounds.maxX(); x++) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (placedByThisBuild.contains(pos) || !level.isLoaded(pos)) {
                        continue;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.is(Blocks.SCAFFOLDING)) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                        if (companion != null) {
                            giveItem(companion, new ItemStack(Items.SCAFFOLDING, 1));
                        }
                    }
                }
            }
        }
    }

    private static final List<Item> CLEAR_SCAFFOLD_ITEMS = List.of(
            Items.SCAFFOLDING, Items.DIRT, Items.COBBLESTONE, Items.COBBLED_DEEPSLATE,
            Items.NETHERRACK, Items.TUFF, Items.SANDSTONE, Items.STONE,
            Items.ANDESITE, Items.DIORITE, Items.GRANITE,
            Items.OAK_PLANKS, Items.SPRUCE_PLANKS, Items.BIRCH_PLANKS, Items.JUNGLE_PLANKS,
            Items.ACACIA_PLANKS, Items.DARK_OAK_PLANKS, Items.MANGROVE_PLANKS, Items.CHERRY_PLANKS,
            Items.BAMBOO_PLANKS, Items.CRIMSON_PLANKS, Items.WARPED_PLANKS
    );

    private void removeTrackedScaffold(ServerLevel level, SyntheticPlayer companion, BlockPos pos) {
        placedScaffolding.remove(pos);
        if (!level.isLoaded(pos)) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return;
        }
        Item drop = state.getBlock().asItem();
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        if (drop != Items.AIR) {
            giveItem(companion, new ItemStack(drop, 1));
        }
    }

    private void breakBlockWithDrops(SyntheticPlayer companion, ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return;
        }
        List<ItemStack> drops = new ArrayList<>();
        try {
            drops.addAll(Block.getDrops(state, level, pos, level.getBlockEntity(pos),
                    companion, companion.getMainHandItem()));
        } catch (Throwable t) {
            Item drop = state.getBlock().asItem();
            if (drop != Items.AIR) {
                drops.add(new ItemStack(drop, 1));
            }
        }
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        for (ItemStack drop : drops) {
            if (drop != null && !drop.isEmpty()) {
                giveItem(companion, drop);
            }
        }
    }

    private static void giveItem(@Nullable SyntheticPlayer companion, ItemStack stack) {
        if (companion == null || stack == null || stack.isEmpty()) {
            return;
        }
        if (!companion.getInventory().add(stack)) {
            companion.drop(stack, false);
        }
    }

    private Map<String, Integer> computeReservedBomCounts() {
        return BatchRestockPlanner.remainingBom(blueprint, placedBitmask);
    }

    private void attemptBatchProviderPull(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        Inventory inv = companion.getInventory();
        Map<String, Integer> counts = new LinkedHashMap<>();
        int freeSlots = 0;
        for (ItemStack stack : inv.items) {
            if (stack == null || stack.isEmpty()) {
                freeSlots++;
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        boolean hoverAvailable = ctx.locomotion().flightMode().allowsFlight()
                && ctx.flightHierarchy().selectBest(companion, true).isPresent();
        BatchRestockPlanner.BatchPlan plan = BatchRestockPlanner.plan(
                blueprint, placedBitmask, counts, freeSlots, hoverAvailable
        );
        for (BatchRestockPlanner.ShoppingItem item : plan.items()) {
            try {
                storageService.pullFromProviders(companion, item.itemId(), Math.min(64, item.count()),
                        ctx.safetyGuard(), confirmationId);
            } catch (Throwable t) {
                LOGGER.warn("Batch restock pull failed for {}: {}", item.itemId(), t.getMessage());
            }
        }
    }

    private boolean tryStartBatchChestRestock(ActionContext ctx, SyntheticPlayer companion, ServerLevel level,
                                              String missingItemId, int missingWant) {
        Inventory inv = companion.getInventory();
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, Integer> freeSlotsNotNeeded = new HashMap<>();
        for (ItemStack stack : inv.items) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            counts.merge(id, stack.getCount(), Integer::sum);
        }
        Map<String, Integer> bom = BatchRestockPlanner.remainingBom(blueprint, placedBitmask);
        Map<String, Integer> wants = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : bom.entrySet()) {
            int missing = entry.getValue() - counts.getOrDefault(entry.getKey(), 0);
            if (missing > 0) {
                wants.put(entry.getKey(), Math.min(64, missing));
            }
        }
        wants.merge(missingItemId, missingWant, (a, b) -> Math.min(64, Math.max(a, b)));
        if (wants.isEmpty()) {
            return false;
        }
        UnifiedStorageService.ChestSourceCandidate chest = storageService.findNearestBaseChestWithItem(
                companion, level, wants.keySet(), restockMaxDistance, ctx.safetyGuard(), confirmationId
        );
        if (chest == null) {
            return false;
        }
        Map<String, Integer> chestWants = new LinkedHashMap<>();
        for (WorldMemoryStore.ChestEntry entry : memoryStore.listChests(dimension)) {
            if (entry.x() != chest.pos().getX() || entry.y() != chest.pos().getY()
                    || entry.z() != chest.pos().getZ()) {
                continue;
            }
            for (WorldMemoryStore.StoredItem stored : entry.items()) {
                String id = stored.id().toLowerCase(Locale.ROOT);
                Integer want = wants.get(id);
                if (want != null && stored.count() > 0) {
                    chestWants.put(id, Math.min(want, stored.count()));
                }
            }
            break;
        }
        if (chestWants.isEmpty()) {
            chestWants.put(missingItemId, missingWant);
        }
        restockTask = new RestockTask(chest.pos(), Map.copyOf(chestWants));
        ctx.locomotion().setTarget(Vec3.atCenterOf(chest.pos()), 3.0, false, true, true, confirmationId);
        lastStatusLabel = "restocking";
        return true;
    }

    private ActionTickResult completeBuild(MinecraftServer server) {
        terminalCheckpointWritten = true;
        flushPreviewUpdates(server);
        broadcastClearPreview(server);
        BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_COMPLETED, null);
        Map<String, Object> details = new LinkedHashMap<>(cp.toPublicMap());
        eventQueue.publish("build_completed", details);
        return ActionTickResult.completed(details);
    }

    private ActionTickResult pauseWithReason(
            MinecraftServer server,
            SyntheticPlayer companion,
            String code,
            String reason,
            @Nullable String missingItemId
    ) {
        return pauseWithReason(server, companion, code, reason, missingItemId, null);
    }

    private ActionTickResult pauseWithReason(
            MinecraftServer server,
            SyntheticPlayer companion,
            String code,
            String reason,
            @Nullable String missingItemId,
            @Nullable SpatialBlockageSummary blockage
    ) {
        terminalCheckpointWritten = true;
        cleanupScaffoldingImmediate(server, companion);
        flushPreviewUpdates(server);
        BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_PAUSED, code + ": " + reason);
        Map<String, Object> details = new LinkedHashMap<>(cp.toPublicMap());
        details.put("code", code);
        details.put("reason", reason);
        if (blockage != null) {
            details.put("blockage", blockage.toMap());
        }
        if (missingItemId != null) {
            details.put("missing_item", missingItemId);
            companion.sendSystemMessage(Component.literal(
                    "[Muse] Build '" + blueprint.blueprintId() + "' paused (" + code + "): " + reason
                            + ". Resume with /aurelia build resume " + buildId
            ));
        }
        eventQueue.publish("build_paused", details);
        // Complete cleanly on ActionRunner so pause isn't reported as an unexpected crash
        return ActionTickResult.completed(details);
    }

    private ActionTickResult pauseForDeferredWork(MinecraftServer server, SyntheticPlayer companion,
                                                  String fallbackCode, String fallbackReason) {
        scheduler.forceTerminalizeRetries();
        BlueprintWorkScheduler.ProgressSummary summary = scheduler.summary(placedCount, blueprint.blockCount());
        String code = !summary.missingMaterials().isEmpty() ? "missing_materials" : fallbackCode;
        String reason = summary.missingMaterials().isEmpty()
                ? fallbackReason + " (" + summary.remainingCount() + " block(s) remaining)"
                : "Missing materials: " + summary.missingMaterials();
        terminalCheckpointWritten = true;
        cleanupScaffoldingImmediate(server, companion);
        flushPreviewUpdates(server);
        BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_PAUSED, code + ": " + reason);
        Map<String, Object> details = new LinkedHashMap<>(cp.toPublicMap());
        details.put("code", code);
        details.put("reason", reason);
        details.put("placed_count", summary.placedCount());
        details.put("remaining_count", summary.remainingCount());
        details.put("missing_materials", summary.missingMaterials());
        details.put("blocked_positions", summary.toMap().get("blocked_positions"));
        if (!summary.missingMaterials().isEmpty()) {
            details.put("missing_item", summary.missingMaterials().keySet().iterator().next());
        }
        if (!summary.blockedPositions().isEmpty() && summary.missingMaterials().isEmpty()) {
            BlueprintWorkScheduler.BlockedPosition first = summary.blockedPositions().get(0);
            details.put("code", first.code());
            details.put("reason", first.reason());
        }
        companion.sendSystemMessage(Component.literal(
                "[Muse] Build '" + blueprint.blueprintId() + "' paused (" + details.get("code") + "): "
                        + summary.remainingCount() + " block(s) remaining, placed " + summary.placedCount()
                        + ", missing " + summary.missingMaterials() + ", blocked "
                        + summary.blockedPositions().size()
                        + ". Resume with /aurelia build resume " + buildId
        ));
        eventQueue.publish("build_paused", details);
        return ActionTickResult.completed(details);
    }

    private ActionTickResult failWithCheckpoint(MinecraftServer server, String code, String reason) {
        terminalCheckpointWritten = true;
        cleanupScaffoldingImmediate(server, null);
        flushPreviewUpdates(server);
        BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_FAILED, code + ": " + reason);
        Map<String, Object> details = new LinkedHashMap<>(cp.toPublicMap());
        details.put("code", code);
        details.put("reason", reason);
        eventQueue.publish("build_failed", details);
        return ActionTickResult.failed(code, reason, details);
    }

    private void maybeFlushCheckpointAndPreview(MinecraftServer server) {
        if (pendingPreviewUpdates.size() >= PREVIEW_FLUSH_INTERVAL) {
            flushPreviewUpdates(server);
        }
        if (placedSinceCheckpoint >= checkpointEveryBlocks) {
            placedSinceCheckpoint = 0;
            BuildCheckpointStore.BuildCheckpoint cp = saveCheckpoint(BuildCheckpointStore.STATUS_IN_PROGRESS, null);
            eventQueue.publish("build_checkpoint_saved", Map.of(
                    "build_id", buildId,
                    "blueprint_id", blueprint.blueprintId(),
                    "placed_count", cp.placedCount(),
                    "skipped_count", cp.skippedCount(),
                    "total_blocks", cp.totalBlocks(),
                    "current_layer_y", cp.currentLayerY()
            ));
        }
    }

    private BuildCheckpointStore.BuildCheckpoint saveCheckpoint(String status, @Nullable String lastError) {
        BuildCheckpointStore.BuildCheckpoint cp = new BuildCheckpointStore.BuildCheckpoint(
                buildId,
                blueprint.blueprintId(),
                blueprint.contentHash(),
                dimension,
                origin.getX(),
                origin.getY(),
                origin.getZ(),
                rotation,
                mirror,
                clearObstructions,
                paletteRemap,
                status,
                blueprint.blockCount(),
                placedCount,
                skippedCount,
                currentLayerY,
                BuildCheckpointStore.encodeBitmask(placedBitmask),
                createdAt,
                Instant.now().toString(),
                lastError
        );
        checkpointStore.upsertAndSave(cp);
        return cp;
    }

    private void flushPreviewUpdates(MinecraftServer server) {
        if (pendingPreviewUpdates.isEmpty() || previewId.isEmpty()) {
            return;
        }
        GhostPreviewPayload payload = GhostPreviewPayload.updatePlacedPayload(
                previewId, dimension,
                origin.getX(), origin.getY(), origin.getZ(),
                blueprint.sizeX(), blueprint.sizeY(), blueprint.sizeZ(),
                List.copyOf(pendingPreviewUpdates)
        );
        pendingPreviewUpdates.clear();
        AureliaPayloads.broadcastToRealPlayers(server, payload);
    }

    private void broadcastClearPreview(MinecraftServer server) {
        if (!previewId.isEmpty()) {
            AureliaPayloads.broadcastToRealPlayers(server, GhostPreviewPayload.clearPayload(previewId));
        }
    }

    private void clearBreakCrack(SyntheticPlayer companion) {
        if (breakingPos != null) {
            companion.serverLevel().destroyBlockProgress(companion.getId(), breakingPos, -1);
            breakingPos = null;
            breakProgress = 0.0f;
            breakTicks = 0;
        }
    }

    private ActionTickResult tickPlacementApproach(ActionContext ctx, BlockPos target, int originalIndex) {
        SyntheticPlayer companion = ctx.companion();
        boolean newTarget = !target.equals(activeMoveTargetPos) || approachingUnloaded;
        if (newTarget) {
            if (!target.equals(activeMoveTargetPos)) {
                centerNudgeTarget = null;
            }
            activeMoveTargetPos = target;
            approachingUnloaded = false;
            rejectedPlacementStance = null;
        }
        lastStatusLabel = "moving";
        boolean hoverFlight = ctx.locomotion().flightMode().allowsFlight()
                && ctx.flightHierarchy().selectBest(companion, true).isPresent();
        if (newTarget || rejectedPlacementStance != null) {
            Vec3 anchor = Vec3.atCenterOf(target).subtract(0, companion.getEyeHeight(), 0);
            Vec3 rejected = rejectedPlacementStance;
            Predicate<Vec3> access = feet -> (rejected == null || feet.distanceToSqr(rejected) > 0.25)
                    && canReachPlacement(companion, feet, target);
            if (hoverFlight) {
                ctx.locomotion().setReachTarget(anchor, SURVIVAL_REACH + 0.25, access, confirmationId, newTarget);
            } else {
                ctx.locomotion().setBuildReachTarget(anchor, SURVIVAL_REACH + 0.25, access, confirmationId, newTarget,
                        pos -> placedScaffolding.add(pos.immutable()),
                        computeReservedBomCounts(),
                        node -> spatialPlanner.scaffoldingPenalty(
                                node.x() - origin.getX(), node.y() - origin.getY(), node.z() - origin.getZ()));
            }
            rejectedPlacementStance = null;
        }
        var outcome = ctx.locomotion().tick(companion);
        // Immediate multi-face live arrival check: stop and place as soon as any valid reach stance is entered.
        if (canReachPlacement(companion, companion.position(), target)) {
            ctx.locomotion().stop(companion);
            activeMoveTargetPos = null;
            rejectedPlacementStance = null;
            return ActionTickResult.running();
        }
        boolean reached = outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED
                && canReachPlacement(companion, companion.position(), target);
        if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED && !reached
                && outcome.message() != null && outcome.message().contains("No valid arrival position")
                && !target.equals(centerNudgeTarget)) {
            centerNudgeTarget = target;
            ctx.locomotion().stop(companion);
            Vec3 cellCenter = new Vec3(
                    Math.floor(companion.getX()) + 0.5,
                    companion.getY(),
                    Math.floor(companion.getZ()) + 0.5
            );
            ctx.locomotion().setTarget(cellCenter, 0.05, false, false, false, confirmationId);
            return ActionTickResult.running();
        }
        String reason = (outcome.message() != null ? outcome.message() : "Could not reach blueprint placement")
                + " at (" + target.toShortString() + ")";
        PlacementNavigation.Decision decision = PlacementNavigation.nextWithContext(
                outcome.status(), reached, outcome.errorCode(), true);
        switch (decision) {
            case ESCAPE -> {
                startTrappedEscape(originalIndex);
                return tickTrappedEscape(ctx, companion.serverLevel());
            }
            case DEFER -> {
                ctx.locomotion().stop(companion);
                activeMoveTargetPos = null;
                scheduler.deferForRetry(originalIndex, BlueprintWorkScheduler.FailureKind.UNREACHABLE, reason, null);
            }
            case PAUSE -> {
                ctx.locomotion().stop(companion);
                activeMoveTargetPos = null;
                scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED, reason, null);
            }
            case RETRY -> {
                if (!ctx.locomotion().reserveRecovery()) {
                    ctx.locomotion().stop(companion);
                    activeMoveTargetPos = null;
                    scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.UNREACHABLE,
                            "Arrived outside placement reach at (" + target.toShortString() + ")", null);
                } else {
                    rejectedPlacementStance = companion.position();
                }
            }
            case CONTINUE -> {
                // The next build tick rechecks reach before touching inventory or placement state.
            }
        }
        return ActionTickResult.running();
    }

    private ActionTickResult beginOrTickSidestep(ActionContext ctx, ServerLevel level, BlockPos targetPos,
                                                 int originalIndex) {
        SyntheticPlayer companion = ctx.companion();
        if (!sidestepping) {
            BlockPos goal = chooseClearSidestep(companion, level, targetPos);
            if (goal == null) {
                ctx.locomotion().stop(companion);
                return pauseForDeferredWork(ctx.server(), companion,
                        "blocked_by_entity", "No clear local sidestep from target block hitbox");
            }
            sidestepping = true;
            sidestepTicks = 0;
            ctx.locomotion().setTarget(Vec3.atBottomCenterOf(goal), 0.4, false, false, false, confirmationId);
            lastStatusLabel = "sidestepping";
        }
        sidestepTicks++;
        LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
        boolean clear = !companion.getBoundingBox().intersects(new AABB(targetPos));
        if (clear || outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED
                || outcome.status() == LocomotionController.TickOutcome.Status.FAILED || sidestepTicks > 50) {
            ctx.locomotion().stop(companion);
            sidestepping = false;
            sidestepTicks = 0;
            if (!clear) {
                scheduler.deferForRetry(originalIndex, BlueprintWorkScheduler.FailureKind.UNREACHABLE,
                        "Could not sidestep target block hitbox", null);
            }
        }
        return ActionTickResult.running();
    }

    @Nullable
    private static BlockPos chooseClearSidestep(SyntheticPlayer companion, ServerLevel level, BlockPos targetPos) {
        BlockPos originPos = companion.blockPosition();
        Direction[] dirs = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        for (Direction d : dirs) {
            BlockPos cand = originPos.relative(d);
            if (cand.equals(targetPos) || !level.isLoaded(cand)) {
                continue;
            }
            BlockState feet = level.getBlockState(cand);
            BlockState head = level.getBlockState(cand.above());
            BlockState ground = level.getBlockState(cand.below());
            if (!feet.blocksMotion() && !head.blocksMotion() && ground.blocksMotion()
                    && feet.getFluidState().isEmpty() && head.getFluidState().isEmpty()) {
                return cand;
            }
        }
        return null;
    }

    @Nullable
    private ActionTickResult tickPreSeal(ActionContext ctx, ServerLevel level,
                                         @Nullable BlueprintWorkScheduler.ScheduledBlock sb) {
        if (sb == null || !spatialPlanner.isCavityRoofSeal(sb.x(), sb.y(), sb.z())) {
            return null;
        }
        SyntheticPlayer companion = ctx.companion();
        List<BlockPos> inside = new ArrayList<>();
        for (BlockPos pos : placedScaffolding) {
            int rx = pos.getX() - origin.getX();
            int ry = pos.getY() - origin.getY();
            int rz = pos.getZ() - origin.getZ();
            if (spatialPlanner.isWithinCavityBounds(rx, ry, rz) || spatialPlanner.isEnclosedCavity(rx, ry, rz)) {
                inside.add(pos);
            }
        }
        if (!inside.isEmpty()) {
            inside.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
            for (BlockPos pos : inside) {
                removeTrackedScaffold(level, companion, pos);
            }
            return ActionTickResult.running();
        }
        sweepCavityScaffolding(level, companion);
        if (isCompanionInsideCavity(companion)) {
            beginEvacuation(ctx, companion, level);
            return ActionTickResult.running();
        }
        return null;
    }

    private boolean isCompanionInsideCavity(SyntheticPlayer companion) {
        int rx = companion.getBlockX() - origin.getX();
        int ry = companion.getBlockY() - origin.getY();
        int rz = companion.getBlockZ() - origin.getZ();
        return isInsideCavityZone(rx, ry, rz);
    }

    private boolean isInsideCavityZone(int rx, int ry, int rz) {
        return spatialPlanner.isWithinCavityBounds(rx, ry, rz)
                || spatialPlanner.isCavitySealing(rx, ry, rz);
    }

    private BlockPos findExteriorStance(SyntheticPlayer companion) {
        BlockPos top = origin.offset(blueprint.sizeX() / 2, blueprint.sizeY() + 2, blueprint.sizeZ() / 2);
        return top;
    }

    private void beginEvacuation(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        evacuationGoal = findExteriorStance(companion);
        evacuationFillCell = null;
        evacuationTicks = 0;
        boolean hover = ctx.locomotion().flightMode().allowsFlight()
                && ctx.flightHierarchy().selectBest(companion, true).isPresent();
        evacuationFlying = hover;
        if (hover) {
            Vec3 goalVec = Vec3.atCenterOf(evacuationGoal);
            Predicate<Vec3> outsideAccess = feet -> {
                int rx = (int) Math.floor(feet.x) - origin.getX();
                int ry = (int) Math.floor(feet.y) - origin.getY();
                int rz = (int) Math.floor(feet.z) - origin.getZ();
                return !isInsideCavityZone(rx, ry, rz);
            };
            ctx.locomotion().setReachTarget(goalVec, 1.0, outsideAccess, confirmationId, true);
        } else {
            ctx.locomotion().stop(companion);
        }
    }

    private ActionTickResult tickEvacuation(ActionContext ctx, ServerLevel level) {
        SyntheticPlayer companion = ctx.companion();
        if (evacuationGoal == null) {
            return ActionTickResult.running();
        }
        if (!isCompanionInsideCavity(companion) && (companion.onGround() || evacuationFlying)) {
            ctx.locomotion().stop(companion);
            evacuationGoal = null;
            evacuationFillCell = null;
            evacuationFlying = false;
            evacuationTicks = 0;
            lastStatusLabel = "building";
            return ActionTickResult.running();
        }
        evacuationTicks++;
        if (evacuationTicks > 600) {
            ctx.locomotion().stop(companion);
            evacuationGoal = null;
            evacuationFillCell = null;
            evacuationFlying = false;
            evacuationTicks = 0;
            return ActionTickResult.running();
        }
        if (evacuationFlying) {
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED
                    || outcome.status() == LocomotionController.TickOutcome.Status.FAILED
                    || !isCompanionInsideCavity(companion)) {
                ctx.locomotion().stop(companion);
                evacuationGoal = null;
                evacuationFillCell = null;
                evacuationFlying = false;
                evacuationTicks = 0;
                lastStatusLabel = "building";
            }
            return ActionTickResult.running();
        }
        if (evacuationFillCell == null) {
            if (!companion.onGround()) {
                return ActionTickResult.running();
            }
            int cellY = (int) Math.floor(companion.getY());
            BlockPos fill = new BlockPos(companion.getBlockX(), cellY, companion.getBlockZ());
            if (!level.getBlockState(fill).canBeReplaced()) {
                fill = fill.above();
            }
            evacuationFillCell = fill;
        }
        BlockPos targetPos = evacuationFillCell;
        boolean clear = companion.getY() >= targetPos.getY() + 0.85
                || !companion.getBoundingBox().intersects(new AABB(targetPos));
        if (!clear) {
            if (companion.onGround()) {
                companion.setDeltaMovement(0.0, 0.42, 0.0);
                companion.setJumping(true);
            }
            return ActionTickResult.running();
        }
        FlightHierarchy.ScaffoldingFlightProvider provider = new FlightHierarchy.ScaffoldingFlightProvider(
                ctx.safetyGuard(), computeReservedBomCounts(),
                pos -> placedScaffolding.add(pos.immutable()));
        if (provider.tryPlaceDisposableBlock(companion, targetPos, confirmationId, false)) {
            companion.setJumping(false);
            evacuationFillCell = null;
            lastStatusLabel = "evacuating";
        }
        return ActionTickResult.running();
    }

    private void startTrappedEscape(int originalIndex) {
        trapEscapeActive = true;
        trapEscapePhase = 0;
        trapEscapeTicks = 0;
        trapEscapeTargetIndex = originalIndex;
        trapEscapeEvacGoal = null;
    }

    private void resetTrappedEscape() {
        trapEscapeActive = false;
        trapEscapePhase = 0;
        trapEscapeTicks = 0;
        trapEscapeTargetIndex = -1;
        trapEscapeEvacGoal = null;
    }

    private void setTrapEscapeGoal(ActionContext ctx, SyntheticPlayer companion) {
        BlockPos goalPos = findExteriorStance(companion);
        trapEscapeEvacGoal = goalPos;
        Vec3 goalVec = Vec3.atCenterOf(goalPos);
        Predicate<Vec3> outsideAccess = feet -> {
            int rx = (int) Math.floor(feet.x) - origin.getX();
            int ry = (int) Math.floor(feet.y) - origin.getY();
            int rz = (int) Math.floor(feet.z) - origin.getZ();
            return !isInsideCavityZone(rx, ry, rz);
        };
        boolean hover = ctx.locomotion().flightMode().allowsFlight()
                && ctx.flightHierarchy().selectBest(companion, true).isPresent();
        if (hover) {
            ctx.locomotion().setReachTarget(goalVec, 1.0, outsideAccess, confirmationId, true);
        } else {
            ctx.locomotion().setBuildReachTarget(goalVec, 1.0, outsideAccess, confirmationId, true,
                    pos -> placedScaffolding.add(pos.immutable()),
                    computeReservedBomCounts(),
                    node -> spatialPlanner.scaffoldingPenalty(
                            node.x() - origin.getX(), node.y() - origin.getY(), node.z() - origin.getZ()));
        }
    }

    private ActionTickResult tickTrappedEscape(ActionContext ctx, ServerLevel level) {
        SyntheticPlayer companion = ctx.companion();
        trapEscapeTicks++;
        if (trapEscapeTicks > 240) {
            scheduler.deferTerminal(trapEscapeTargetIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                    "trapped_in_enclosure escape timed out", null);
            resetTrappedEscape();
            return ActionTickResult.running();
        }
        if (trapEscapePhase == 0) {
            List<BlockPos> near = new ArrayList<>();
            BlockPos compPos = companion.blockPosition();
            for (BlockPos pos : placedScaffolding) {
                if (pos.distSqr(compPos) <= 9.0) {
                    near.add(pos);
                }
            }
            if (!near.isEmpty()) {
                near.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
                for (BlockPos pos : near) {
                    removeTrackedScaffold(level, companion, pos);
                }
                trapEscapePhase = 1;
                trapEscapeTicks = 0;
                return ActionTickResult.running();
            }
            trapEscapePhase = 1;
            trapEscapeTicks = 0;
        }
        if (trapEscapePhase == 1) {
            if (trapEscapeEvacGoal == null) {
                setTrapEscapeGoal(ctx, companion);
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (!isCompanionInsideCavity(companion)
                    || outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                ctx.locomotion().stop(companion);
                resetTrappedEscape();
                return ActionTickResult.running();
            }
            if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED || trapEscapeTicks > 90) {
                ctx.locomotion().stop(companion);
                trapEscapeEvacGoal = null;
                trapEscapePhase = 2;
                trapEscapeTicks = 0;
            }
            return ActionTickResult.running();
        }
        if (trapEscapePhase == 2) {
            List<BuildEscapePolicy.Candidate> candidates = collectTrappedBreachCandidates(ctx, level, companion);
            boolean silkTouch = hasSilkTouch(companion.getMainHandItem());
            List<BuildEscapePolicy.Candidate> chosen = BuildEscapePolicy.selectBreachCandidates(candidates, silkTouch, 2);
            if (chosen.isEmpty()) {
                scheduler.deferTerminal(trapEscapeTargetIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                        "trapped_in_enclosure with no safe self-placed breach blocks", null);
                resetTrappedEscape();
                return ActionTickResult.running();
            }
            boolean brokeAny = false;
            for (BuildEscapePolicy.Candidate candidate : chosen) {
                BlockPos pos = new BlockPos(candidate.x(), candidate.y(), candidate.z());
                BlockState state = level.getBlockState(pos);
                if (state.isAir()) {
                    continue;
                }
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                SafetyGuard.SafetyDecision br = ctx.safetyGuard().evaluateBlock(
                        SafetyGuard.BlockOperation.BREAK, dimension,
                        pos.getX(), pos.getY(), pos.getZ(), id,
                        level.getBlockEntity(pos) != null, confirmationId
                );
                if (!br.allowed()) {
                    continue;
                }
                breakBlockWithDrops(companion, level, pos);
                placedByThisBuild.remove(pos);
                Integer orig = originalIndexByWorldPos.get(pos);
                if (orig != null) {
                    BuildCheckpointStore.clearBit(placedBitmask, orig);
                    placedCount = Math.max(0, placedCount - 1);
                    scheduler.requeue(orig);
                }
                brokeAny = true;
            }
            if (brokeAny) {
                trapEscapePhase = 3;
                trapEscapeTicks = 0;
                trapEscapeEvacGoal = null;
                setTrapEscapeGoal(ctx, companion);
            } else {
                scheduler.deferTerminal(trapEscapeTargetIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                        "trapped_in_enclosure breach blocks were rejected by SafetyGuard", null);
                resetTrappedEscape();
            }
            return ActionTickResult.running();
        }
        // Phase 3: navigate out through the temporary breach to an exterior stance
        if (trapEscapeEvacGoal == null) {
            setTrapEscapeGoal(ctx, companion);
        }
        LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
        if (!isCompanionInsideCavity(companion)
                || outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED
                || outcome.status() == LocomotionController.TickOutcome.Status.FAILED
                || trapEscapeTicks > 120) {
            ctx.locomotion().stop(companion);
            resetTrappedEscape();
        }
        return ActionTickResult.running();
    }

    private List<BuildEscapePolicy.Candidate> collectTrappedBreachCandidates(ActionContext ctx, ServerLevel level,
                                                                            SyntheticPlayer companion) {
        List<BuildEscapePolicy.Candidate> candidates = new ArrayList<>();
        BlockPos feet = companion.blockPosition();
        Direction[] dirs = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        for (Direction dir : dirs) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos pos = feet.relative(dir).above(dy);
                if (!placedByThisBuild.contains(pos)) {
                    continue;
                }
                BlockState state = level.getBlockState(pos);
                if (state.isAir()) {
                    continue;
                }
                String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                boolean hasBe = level.getBlockEntity(pos) != null;
                boolean safetyAllowed = ctx.safetyGuard().evaluateBlock(
                        SafetyGuard.BlockOperation.BREAK, dimension,
                        pos.getX(), pos.getY(), pos.getZ(), id, hasBe, confirmationId
                ).allowed();
                candidates.add(new BuildEscapePolicy.Candidate(
                        pos.getX(), pos.getY(), pos.getZ(), id, true, hasBe, safetyAllowed
                ));
            }
        }
        return candidates;
    }

    private static boolean hasSilkTouch(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        ItemEnchantments enchants = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        for (var holder : enchants.keySet()) {
            if (holder.is(Enchantments.SILK_TOUCH)) {
                return true;
            }
        }
        return false;
    }

    private ActionTickResult tickClearPhase(ActionContext ctx, ServerLevel level) {
        SyntheticPlayer companion = ctx.companion();
        if (clearPlan == null) {
            clearPlan = spatialPlanner.buildClearPlan(blueprint, new BlueprintSpatialPlanner.ClearProbe() {
                @Override
                public boolean isBlueprintObstruction(int x, int y, int z, String expectedState) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (!level.isLoaded(pos)) {
                        return false;
                    }
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir() || state.canBeReplaced()) {
                        return false;
                    }
                    BlockState desired = resolveMinecraftBlockState(expectedState);
                    if (desired == null) {
                        return true;
                    }
                    return !statesMatch(state, desired, expectedState);
                }

                @Override
                public boolean isIntrusiveBlock(int x, int y, int z) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (!level.isLoaded(pos)) {
                        return false;
                    }
                    BlockState state = level.getBlockState(pos);
                    return !state.isAir() && !state.canBeReplaced();
                }

                @Override
                public boolean isFluidSource(int x, int y, int z) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (!level.isLoaded(pos)) {
                        return false;
                    }
                    BlockState state = level.getBlockState(pos);
                    return !state.getFluidState().isEmpty() && state.getFluidState().isSource();
                }

                @Override
                public String blockIdAt(int x, int y, int z) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (!level.isLoaded(pos)) {
                        return "";
                    }
                    return BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
                }
            });
            clearIndex = 0;
            clearDisplacementPos = null;
        }
        while (clearIndex < clearPlan.size()) {
            BlueprintSpatialPlanner.ClearTarget target = clearPlan.get(clearIndex);
            BlockPos pos = origin.offset(target.x(), target.y(), target.z());
            if (!level.isLoaded(pos)) {
                lastStatusLabel = "moving";
                if (!pos.equals(activeMoveTargetPos)) {
                    activeMoveTargetPos = pos;
                    ctx.locomotion().setTarget(Vec3.atCenterOf(pos), 3.0, false, true, true, confirmationId);
                }
                ctx.locomotion().tick(companion);
                return ActionTickResult.running();
            }
            if (clearDisplacementPos != null && clearDisplacementPos.equals(pos)) {
                BlockState displaced = level.getBlockState(pos);
                if (!displaced.isAir()) {
                    Item drop = displaced.getBlock().asItem();
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    if (drop != Items.AIR) {
                        giveItem(companion, new ItemStack(drop, 1));
                    }
                }
                clearDisplacementPos = null;
                clearIndex++;
                continue;
            }
            BlockState state = level.getBlockState(pos);
            if (target.kind() == BlueprintSpatialPlanner.ClearKind.OBSTRUCTION) {
                BlockState desired = resolveMinecraftBlockState(target.expectedState());
                if (state.isAir() || state.canBeReplaced()
                        || (desired != null && statesMatch(state, desired, target.expectedState()))) {
                    clearIndex++;
                    continue;
                }
                return tickClearSolid(ctx, level, pos, target, originalIndexByWorldPos.getOrDefault(pos, -1));
            }
            if (target.kind() == BlueprintSpatialPlanner.ClearKind.INTRUSIVE_BLOCK) {
                if (state.isAir() || state.canBeReplaced()) {
                    clearIndex++;
                    continue;
                }
                return tickClearSolid(ctx, level, pos, target, -1);
            }
            // FLUID_SOURCE inside an enclosed cavity: displace with a tracked disposable block then clear
            if (state.getFluidState().isEmpty() || !state.getFluidState().isSource()) {
                clearIndex++;
                continue;
            }
            String existingId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            SafetyGuard.SafetyDecision placeDecision = ctx.safetyGuard().evaluateBlock(
                    SafetyGuard.BlockOperation.PLACE, dimension,
                    pos.getX(), pos.getY(), pos.getZ(), existingId, false, confirmationId
            );
            if (!placeDecision.allowed()) {
                protectedClearPositions.add(pos);
                clearIndex++;
                continue;
            }
            Item disposable = findDisposableForBuild(companion);
            if (disposable == null) {
                scheduler.recordMissingMaterial("minecraft:scaffolding", 1);
                clearIndex++;
                continue;
            }
            Block block = Block.byItem(disposable);
            if (block == Blocks.AIR || !consumeItems(companion.getInventory(), disposable, 1)) {
                clearIndex++;
                continue;
            }
            level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_ALL);
            clearDisplacementPos = pos;
            return ActionTickResult.running();
        }
        clearPlan = null;
        clearPhaseCompleted = true;
        clearIndex = 0;
        lastStatusLabel = "building";
        return ActionTickResult.running();
    }

    private ActionTickResult tickClearSolid(ActionContext ctx, ServerLevel level, BlockPos pos,
                                            BlueprintSpatialPlanner.ClearTarget target, int originalIndex) {
        SyntheticPlayer companion = ctx.companion();
        BlockState state = level.getBlockState(pos);
        String existingId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        boolean hasBe = level.getBlockEntity(pos) != null;
        SafetyGuard.SafetyDecision breakSafety = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.BREAK, dimension,
                pos.getX(), pos.getY(), pos.getZ(), existingId, hasBe, confirmationId
        );
        float destroySpeed = state.getDestroySpeed(level, pos);
        if (!breakSafety.allowed() || destroySpeed < 0.0f) {
            if (originalIndex >= 0) {
                scheduler.deferTerminal(originalIndex, BlueprintWorkScheduler.FailureKind.SAFETY_BLOCKED,
                        breakSafety.allowed() ? "Unbreakable clear target " + existingId
                                : breakSafety.code() + ": " + breakSafety.reason(), null);
            } else {
                protectedClearPositions.add(pos);
            }
            clearIndex++;
            return ActionTickResult.running();
        }
        if (!pos.equals(breakingPos)) {
            clearBreakCrack(companion);
            breakingPos = pos;
            breakProgress = 0.0f;
            breakTicks = 0;
        }
        breakTicks++;
        LocomotionController.selectBestToolForBlock(companion, state);
        float step = Math.max(0.05f, state.getDestroyProgress(companion, level, pos));
        breakProgress += step;
        companion.swing(InteractionHand.MAIN_HAND, true);
        int stage = Math.min(9, (int) (breakProgress * 10.0f));
        level.destroyBlockProgress(companion.getId(), pos, stage);
        if (breakProgress >= 1.0f || breakTicks >= MAX_BREAK_TICKS_DEFAULT) {
            breakBlockWithDrops(companion, level, pos);
            clearBreakCrack(companion);
            clearIndex++;
        }
        return ActionTickResult.running();
    }

    @Nullable
    private Item findDisposableForBuild(SyntheticPlayer companion) {
        Map<String, Integer> reserved = computeReservedBomCounts();
        for (Item candidate : CLEAR_SCAFFOLD_ITEMS) {
            String id = BuiltInRegistries.ITEM.getKey(candidate).toString();
            if (!FlightHierarchy.ScaffoldingFlightProvider.DISPOSABLE_BLOCK_IDS.contains(id)) {
                continue;
            }
            int have = countItemInInventory(companion.getInventory(), candidate);
            int reservedCount = reserved.getOrDefault(id, 0);
            if (have > reservedCount) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean canReachPlacement(SyntheticPlayer companion, Vec3 feet, BlockPos target) {
        Vec3 eye = feet.add(0, companion.getEyeHeight(), 0);
        Vec3 center = Vec3.atCenterOf(target);
        if (eye.distanceTo(center) <= SURVIVAL_REACH
                && LocomotionController.hasInteractionAccess(companion, eye, center, target, null)) {
            return true;
        }
        // Multi-face fallback: accept any exposed face of the target cell within 4.5-block eye-to-hit reach.
        for (Direction dir : Direction.values()) {
            Vec3 faceHit = center.add(dir.getStepX() * 0.48, dir.getStepY() * 0.48, dir.getStepZ() * 0.48);
            if (eye.distanceTo(faceHit) <= SURVIVAL_REACH
                    && LocomotionController.hasInteractionAccess(companion, eye, faceHit, target, null)) {
                return true;
            }
        }
        return false;
    }

    private ActionTickResult pausePlacement(ActionContext ctx, BlockPos target, LocomotionController.TickOutcome outcome,
                                            String fallbackReason) {
        ctx.locomotion().stop(ctx.companion());
        activeMoveTargetPos = null;
        String code = outcome.errorCode() != null ? outcome.errorCode() : "placement_unreachable";
        String reason = (outcome.message() != null ? outcome.message() : fallbackReason)
                + " at (" + target.toShortString() + ")";
        SpatialBlockageSummary blockage = outcome.blockage() != null
                ? outcome.blockage()
                : LocomotionController.summarizeTargetBlockage(
                        ctx.companion(), target, ctx.safetyGuard(), confirmationId, reason);
        return pauseWithReason(ctx.server(), ctx.companion(), code, reason, null, blockage);
    }

    private int remainingCountForItem(String targetItemId) {
        int sum = 0;
        for (int i = cursor; i < orderedBlocks.size(); i++) {
            BuildPlanOrderer.OrderedBlock ob = orderedBlocks.get(i);
            if (BuildCheckpointStore.isBitSet(placedBitmask, ob.originalIndex())) {
                continue;
            }
            BlockState st = resolveMinecraftBlockState(ob.state());
            if (st != null && st.getBlock().asItem() != Items.AIR) {
                String id = BuiltInRegistries.ITEM.getKey(st.getBlock().asItem()).toString();
                if (id.equals(targetItemId)) {
                    sum += Math.max(1, BomCalculator.requiredCountForProperties(
                            BlockStateTransform.extractBlockId(ob.state()),
                            BlockStateTransform.parse(ob.state()).properties()
                    ));
                }
            }
        }
        return Math.max(1, sum);
    }

    private static void placeExactState(
            ServerLevel level,
            SyntheticPlayer companion,
            BlockPos pos,
            BlockState targetState,
            String canonicalState,
            ItemStack placedStack
    ) {
        boolean isMultiPart = targetState.getBlock() instanceof DoorBlock
                || targetState.getBlock() instanceof BedBlock
                || targetState.getBlock() instanceof DoublePlantBlock;

        if (isMultiPart) {
            // Place paired multi-part halves together without dropping the first half mid-update
            level.setBlock(pos, targetState, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);

            if (targetState.getBlock() instanceof DoorBlock && targetState.hasProperty(DoorBlock.HALF)
                    && targetState.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) {
                BlockPos above = pos.above();
                if (level.getBlockState(above).canBeReplaced()) {
                    level.setBlock(above, targetState.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER),
                            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }

            if (targetState.getBlock() instanceof BedBlock && targetState.hasProperty(BedBlock.PART)
                    && targetState.getValue(BedBlock.PART) == BedPart.FOOT) {
                Direction facing = targetState.getValue(BedBlock.FACING);
                BlockPos headPos = pos.relative(facing);
                if (level.getBlockState(headPos).canBeReplaced()) {
                    level.setBlock(headPos, targetState.setValue(BedBlock.PART, BedPart.HEAD),
                            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }

            if (targetState.getBlock() instanceof DoublePlantBlock && targetState.hasProperty(DoublePlantBlock.HALF)
                    && targetState.getValue(DoublePlantBlock.HALF) == DoubleBlockHalf.LOWER) {
                BlockPos above = pos.above();
                if (level.getBlockState(above).canBeReplaced()) {
                    level.setBlock(above, targetState.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER),
                            Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
            return;
        }

        BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(canonicalState);
        boolean hasExplicitShapeOrConn = parsed.properties().containsKey("north")
                || parsed.properties().containsKey("south")
                || parsed.properties().containsKey("east")
                || parsed.properties().containsKey("west")
                || parsed.properties().containsKey("shape");

        BlockState stateToPlace = targetState;
        if (!hasExplicitShapeOrConn) {
            // Allow panes, fences, walls, iron bars, and stairs to connect naturally to neighbors
            stateToPlace = Block.updateFromNeighbourShapes(targetState, level, pos);
        }
        level.setBlock(pos, stateToPlace, Block.UPDATE_ALL);

        if (!placedStack.isEmpty() && placedStack.getItem() instanceof BlockItem) {
            try {
                BlockItem.updateCustomBlockEntityTag(level, companion, pos, placedStack);
            } catch (Throwable t) {
                LOGGER.warn("Failed to apply custom BlockEntity tag at {}: {}", pos, t.getMessage());
            }
        }
        try {
            stateToPlace.getBlock().setPlacedBy(level, pos, stateToPlace, companion, placedStack);
        } catch (Throwable t) {
            LOGGER.warn("setPlacedBy threw for {} at {}: {}",
                    BuiltInRegistries.BLOCK.getKey(stateToPlace.getBlock()), pos, t.getMessage());
        }
        if (stateToPlace.hasBlockEntity()) {
            level.blockUpdated(pos, stateToPlace.getBlock());
        }
    }

    private static int computeRequiredItemCount(String canonicalState, BlockState existing, BlockState target) {
        BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(canonicalState);
        int baseCount = BomCalculator.requiredCountForProperties(parsed.blockId(), parsed.properties());
        if (baseCount == 2 && existing.is(target.getBlock())
                && existing.hasProperty(SlabBlock.TYPE)
                && existing.getValue(SlabBlock.TYPE) != SlabType.DOUBLE) {
            return 1;
        }
        return baseCount;
    }

    public static boolean statesMatch(BlockState world, BlockState target) {
        return statesMatch(world, target, null);
    }

    /**
     * Compares a live world {@link BlockState} against the target blueprint state.
     * When {@code canonicalState} is supplied, only properties explicitly specified in the
     * blueprint are enforced so neighbor-connected blocks (panes, fences, walls, bars, stair corners)
     * do not cause false obstructions in BOM or resume checks.
     */
    public static boolean statesMatch(BlockState world, BlockState target, @Nullable String canonicalState) {
        if (world.getBlock() != target.getBlock()) {
            return false;
        }
        if (canonicalState == null) {
            return world.equals(target);
        }
        BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(canonicalState);
        if (parsed.properties().isEmpty()) {
            return true;
        }
        Block block = target.getBlock();
        for (Map.Entry<String, String> entry : parsed.properties().entrySet()) {
            Property<?> prop = block.getStateDefinition().getProperty(entry.getKey());
            if (prop != null && !Objects.equals(world.getValue(prop), target.getValue(prop))) {
                return false;
            }
        }
        return true;
    }

    private static boolean canReplace(BlockState existing, BlockState target) {
        if (existing.isAir() || existing.canBeReplaced()) {
            return true;
        }
        // Completing a single slab into a double slab
        if (existing.is(target.getBlock())
                && existing.hasProperty(SlabBlock.TYPE)
                && target.hasProperty(SlabBlock.TYPE)
                && existing.getValue(SlabBlock.TYPE) != SlabType.DOUBLE
                && target.getValue(SlabBlock.TYPE) == SlabType.DOUBLE) {
            return true;
        }
        return false;
    }

    @Nullable
    public static BlockState resolveMinecraftBlockState(String canonicalState) {
        return BlockStateResolver.resolve(canonicalState);
    }

    private static ItemStack findMatchingStackCopy(Inventory inv, Item item) {
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty() && stack.is(item)) {
                return stack.copyWithCount(1);
            }
        }
        return ItemStack.EMPTY;
    }

    private static int countItemInInventory(Inventory inv, Item item) {
        int total = 0;
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty() && stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static boolean consumeItems(Inventory inv, Item item, int amount) {
        if (countItemInInventory(inv, item) < amount) {
            return false;
        }
        int remaining = amount;
        for (int i = 0; i < inv.items.size() && remaining > 0; i++) {
            ItemStack stack = inv.items.get(i);
            if (!stack.isEmpty() && stack.is(item)) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
        }
        inv.setChanged();
        return remaining == 0;
    }

    @Nullable
    private static ServerLevel resolveLevel(MinecraftServer server, String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private record RestockTask(BlockPos chestPos, Map<String, Integer> items) {
    }
}

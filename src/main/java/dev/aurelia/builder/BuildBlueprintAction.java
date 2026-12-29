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
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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

        if (cooldownTicks > 0) {
            cooldownTicks--;
            return ActionTickResult.running();
        }

        // Advance cursor past already-completed blocks (including resumed bitmask and world-matching blocks)
        while (cursor < orderedBlocks.size()) {
            BuildPlanOrderer.OrderedBlock ob = orderedBlocks.get(cursor);
            if (BuildCheckpointStore.isBitSet(placedBitmask, ob.originalIndex())) {
                cursor++;
                continue;
            }
            BlockPos worldPos = origin.offset(ob.x(), ob.y(), ob.z());
            if (!level.isLoaded(worldPos)) {
                // Move closer so the chunk loads naturally around Muse
                lastStatusLabel = "moving";
                if (!worldPos.equals(activeMoveTargetPos) || !approachingUnloaded) {
                    activeMoveTargetPos = worldPos;
                    approachingUnloaded = true;
                    ctx.locomotion().setTarget(Vec3.atCenterOf(worldPos), 3.0, false, true, true, confirmationId);
                }
                var outcome = ctx.locomotion().tick(companion);
                if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED
                        || outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED && !level.isLoaded(worldPos)) {
                    return pausePlacement(ctx, worldPos, outcome, "Placement chunk is not loaded");
                }
                return ActionTickResult.running();
            }

            BlockState targetState = resolveMinecraftBlockState(ob.state());
            if (targetState == null) {
                return failWithCheckpoint(ctx.server(), "unloaded_block",
                        "Block '" + ob.state() + "' is not registered in the current modpack");
            }

            BlockState currentState = level.getBlockState(worldPos);
            if (statesMatch(currentState, targetState, ob.state())) {
                BuildCheckpointStore.setBit(placedBitmask, ob.originalIndex());
                skippedCount++;
                currentLayerY = worldPos.getY();
                pendingPreviewUpdates.add(new GhostPreviewPayload.BlockEntry(
                        ob.x(), ob.y(), ob.z(), GhostPreviewPayload.BlockEntry.FLAG_PLACED
                ));
                placedSinceCheckpoint++;
                maybeFlushCheckpointAndPreview(ctx.server());
                cursor++;
                continue;
            }
            break;
        }

        // All blocks placed -> clean up temporary scaffolding and finish!
        if (cursor >= orderedBlocks.size()) {
            if (!placedScaffolding.isEmpty()) {
                scaffoldingCleanupQueue.clear();
                scaffoldingCleanupQueue.addAll(placedScaffolding);
                java.util.Collections.reverse(scaffoldingCleanupQueue);
                cleaningUpScaffolding = true;
                lastStatusLabel = "cleanup";
                return ActionTickResult.running();
            }
            return completeBuild(ctx.server());
        }

        BuildPlanOrderer.OrderedBlock next = orderedBlocks.get(cursor);
        BlockPos targetPos = origin.offset(next.x(), next.y(), next.z());
        BlockState targetState = resolveMinecraftBlockState(next.state());
        if (targetState == null) {
            return failWithCheckpoint(ctx.server(), "unloaded_block",
                    "Block '" + next.state() + "' is not registered in the current modpack");
        }

        // SafetyGuard hard-deny foreign claims check
        String targetBlockId = BuiltInRegistries.BLOCK.getKey(targetState.getBlock()).toString();
        SafetyGuard.SafetyDecision placeSafety = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.PLACE, dimension,
                targetPos.getX(), targetPos.getY(), targetPos.getZ(),
                targetBlockId, false, confirmationId
        );
        if (placeSafety.hardDenied()) {
            return failWithCheckpoint(ctx.server(), placeSafety.code(), placeSafety.reason());
        }

        // Reach the placement before transferring or consuming its materials.
        if (!canReachPlacement(companion, companion.position(), targetPos)) {
            return tickPlacementApproach(ctx, targetPos);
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
                return pauseWithReason(ctx.server(), companion, "rare_item_protected", rare.reason(), itemId);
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
                if (attempts < MAX_RESTOCK_ATTEMPTS_PER_ITEM) {
                    UnifiedStorageService.ChestSourceCandidate chest = storageService.findNearestBaseChestWithItem(
                            companion, level, Set.of(itemId), restockMaxDistance, ctx.safetyGuard(), confirmationId
                    );
                    if (chest != null) {
                        restockAttempts.put(itemId, attempts + 1);
                        int want = Math.max(neededItems, Math.min(64, remainingCountForItem(itemId)));
                        restockTask = new RestockTask(chest.pos(), itemId, want);
                        ctx.locomotion().setTarget(Vec3.atCenterOf(chest.pos()), 3.0, false, true, true, confirmationId);
                        lastStatusLabel = "restocking";
                        return ActionTickResult.running();
                    }
                }
                return pauseWithReason(
                        ctx.server(), companion, "missing_materials",
                        "Out of " + itemId + " (need " + neededItems + ", have " + have + ") for block at ("
                                + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + ")",
                        itemId
                );
            }
            restockAttempts.remove(itemId);
        }

        // If an obstructing non-replaceable block occupies targetPos, handle it safely
        if (!canReplace(existing, targetState)) {
            if (!clearObstructions) {
                BuildCheckpointStore.setBit(placedBitmask, next.originalIndex());
                skippedCount++;
                cursor++;
                placedSinceCheckpoint++;
                maybeFlushCheckpointAndPreview(ctx.server());
                return ActionTickResult.running();
            }
            return tickClearObstruction(ctx, level, targetPos, existing);
        }

        clearBreakCrack(companion);

        // Capture a 1-count copy (preserving DataComponents) before consuming real survival item(s)
        ItemStack placedStack = ItemStack.EMPTY;
        if (neededItems > 0 && requiredItem != Items.AIR) {
            placedStack = findMatchingStackCopy(companion.getInventory(), requiredItem);
            if (!consumeItems(companion.getInventory(), requiredItem, neededItems)) {
                return pauseWithReason(ctx.server(), companion, "missing_materials",
                        "Failed to consume " + neededItems + "x " + BuiltInRegistries.ITEM.getKey(requiredItem),
                        BuiltInRegistries.ITEM.getKey(requiredItem).toString());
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

        BuildCheckpointStore.setBit(placedBitmask, next.originalIndex());
        placedCount++;
        currentLayerY = targetPos.getY();
        placedSinceCheckpoint++;
        cooldownTicks = placeCooldownTicks;
        lastStatusLabel = "building";

        pendingPreviewUpdates.add(new GhostPreviewPayload.BlockEntry(
                next.x(), next.y(), next.z(), GhostPreviewPayload.BlockEntry.FLAG_PLACED
        ));
        cursor++;

        maybeFlushCheckpointAndPreview(ctx.server());
        return ActionTickResult.running();
    }

    private ActionTickResult tickClearObstruction(ActionContext ctx, ServerLevel level, BlockPos pos, BlockState state) {
        SyntheticPlayer companion = ctx.companion();
        String existingId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        boolean hasBe = level.getBlockEntity(pos) != null;
        SafetyGuard.SafetyDecision breakSafety = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.BREAK, dimension,
                pos.getX(), pos.getY(), pos.getZ(),
                existingId, hasBe, confirmationId
        );
        if (!breakSafety.allowed()) {
            return pauseWithReason(ctx.server(), companion, breakSafety.code(), breakSafety.reason(), null);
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
            return failWithCheckpoint(ctx.server(), "unbreakable_obstruction",
                    "Cannot break unbreakable block " + existingId + " at (" + pos.toShortString() + ")");
        }
        float step = Math.max(0.05f, state.getDestroyProgress(companion, level, pos));
        breakProgress += step;
        companion.swing(InteractionHand.MAIN_HAND, true);
        int stage = Math.min(9, (int) (breakProgress * 10.0f));
        level.destroyBlockProgress(companion.getId(), pos, stage);

        if (breakProgress >= 1.0f || breakTicks >= MAX_BREAK_TICKS_DEFAULT) {
            companion.gameMode.destroyBlock(pos);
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
                return pauseWithReason(ctx.server(), companion, "restock_unreachable",
                        "Could not reach chest at (" + task.chestPos.toShortString() + ") for " + task.itemId,
                        task.itemId);
            }
        }

        ctx.locomotion().stop(companion);
        BridgeState.ContainerTransferRequest req = new BridgeState.ContainerTransferRequest(
                new BridgeState.BlockPosInput(task.chestPos.getX(), task.chestPos.getY(), task.chestPos.getZ()),
                dimension,
                "withdraw",
                task.itemId,
                null,
                null,
                task.wantCount,
                null,
                confirmationId
        );
        ContainerInspector.transfer(companion, req, ctx.safetyGuard(), memoryStore);
        this.restockTask = null;
        this.lastStatusLabel = "building";
        return ActionTickResult.running();
    }

    private ActionTickResult tickScaffoldingCleanup(ActionContext ctx, ServerLevel level) {
        SyntheticPlayer companion = ctx.companion();
        if (scaffoldingCleanupQueue.isEmpty()) {
            placedScaffolding.clear();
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
        placedScaffolding.clear();
        for (BlockPos pos : toClean) {
            if (level.isLoaded(pos)) {
                BlockState state = level.getBlockState(pos);
                if (!state.isAir()) {
                    Item drop = state.getBlock().asItem();
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
                    if (companion != null && drop != Items.AIR) {
                        ItemStack stack = new ItemStack(drop, 1);
                        if (!companion.getInventory().add(stack)) {
                            companion.drop(stack, false);
                        }
                    }
                }
            }
        }
    }

    private void placeTemporaryScaffolding(
            SyntheticPlayer companion,
            ServerLevel level,
            SafetyGuard safetyGuard
    ) {
        BlockPos below = companion.blockPosition();
        if (!level.isLoaded(below) || !level.getBlockState(below).canBeReplaced()) {
            return;
        }
        for (Item candidate : SCAFFOLD_CANDIDATES) {
            if (countItemInInventory(companion.getInventory(), candidate) <= 0) {
                continue;
            }
            Block block = Block.byItem(candidate);
            if (block == Blocks.AIR) {
                continue;
            }
            String blockId = BuiltInRegistries.BLOCK.getKey(block).toString();
            if (!safetyGuard.evaluateBlock(SafetyGuard.BlockOperation.PLACE, dimension,
                    below.getX(), below.getY(), below.getZ(), blockId, false, confirmationId).allowed()) {
                continue;
            }
            if (consumeItems(companion.getInventory(), candidate, 1)) {
                level.setBlock(below, block.defaultBlockState(), Block.UPDATE_ALL);
                placedScaffolding.add(below);
                companion.setPos(companion.getX(), below.getY() + 1.0, companion.getZ());
                return;
            }
        }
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

    private ActionTickResult tickPlacementApproach(ActionContext ctx, BlockPos target) {
        SyntheticPlayer companion = ctx.companion();
        boolean newTarget = !target.equals(activeMoveTargetPos) || approachingUnloaded;
        if (newTarget) {
            activeMoveTargetPos = target;
            approachingUnloaded = false;
            rejectedPlacementStance = null;
        }
        lastStatusLabel = "moving";
        if (newTarget || rejectedPlacementStance != null) {
            if (newTarget && target.getY() > companion.getBlockY() + 2
                    && ctx.flightHierarchy().selectBest(companion, true).isEmpty()
                    && LocomotionController.canLiftOneBlock(companion, ctx.safetyGuard(), confirmationId)) {
                placeTemporaryScaffolding(companion, companion.serverLevel(), ctx.safetyGuard());
            }
            Vec3 anchor = Vec3.atCenterOf(target).subtract(0, companion.getEyeHeight(), 0);
            Vec3 rejected = rejectedPlacementStance;
            ctx.locomotion().setReachTarget(anchor, SURVIVAL_REACH + 0.25,
                    feet -> (rejected == null || feet.distanceToSqr(rejected) > 0.25)
                            && canReachPlacement(companion, feet, target),
                    confirmationId, newTarget);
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
        switch (PlacementNavigation.next(outcome.status(), reached)) {
            case PAUSE -> {
                return pausePlacement(ctx, target, outcome, "Could not reach blueprint placement");
            }
            case RETRY -> {
                if (!ctx.locomotion().reserveRecovery()) {
                    return pausePlacement(ctx, target, outcome, "Arrived outside placement reach");
                }
                rejectedPlacementStance = companion.position();
            }
            case CONTINUE -> {
                // The next build tick rechecks reach before touching inventory or placement state.
            }
        }
        return ActionTickResult.running();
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

    private record RestockTask(BlockPos chestPos, String itemId, int wantCount) {
    }
}

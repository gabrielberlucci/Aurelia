package dev.aurelia.action;

import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.ContainerInspector;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Executes {@code POST /action/place}: ensures the block item is in {@code MAIN_HAND}
 * (optionally pulling from storage), resolves an explicit or auto-selected valid spot via
 * {@link BlockPlacementSelector}, enforces {@link SafetyGuard} protections, sidesteps if
 * the companion overlaps the target hitbox, sneaks when clicking interactive support blocks,
 * and verifies that {@code level.getBlockState(targetPos)} actually changed post-placement.
 */
public final class PlaceBlockAction implements CompanionAction {

    private static final double SURVIVAL_REACH = 4.5;
    private static final int MAX_SIDESTEP_TICKS = 40;
    private static final int MAX_PULL_ATTEMPTS = 2;

    private final String id;
    private final String itemId;
    @Nullable
    private final BlockPos explicitPos;
    private final String near;
    @Nullable
    private final String playerName;
    @Nullable
    private final BlockPlacementSelector.Face preferredFace;
    private final boolean pullFromStorage;
    @Nullable
    private final String confirmationId;
    @Nullable
    private final UnifiedStorageService unifiedStorage;

    @Nullable
    private BlockPlacementSelector.PlacementCandidate resolvedCandidate;
    private boolean autoSelected;
    private boolean navigating;
    private boolean sidestepping;
    private int sidestepTicks;
    private int pullAttempts;
    private boolean pulledFromStorage;
    @Nullable
    private BlockPos pendingPullChestPos;
    private int pendingPullCount;

    public PlaceBlockAction(
            String id,
            String itemId,
            @Nullable BlockPos explicitPos,
            @Nullable String near,
            @Nullable String playerName,
            @Nullable String faceHint,
            boolean pullFromStorage,
            @Nullable String confirmationId,
            @Nullable UnifiedStorageService unifiedStorage
    ) {
        this.id = id;
        this.itemId = normalizeItemId(itemId);
        this.explicitPos = explicitPos;
        this.near = (near == null || near.isBlank()) ? "self" : near.trim().toLowerCase(Locale.ROOT);
        this.playerName = playerName;
        this.preferredFace = BlockPlacementSelector.parseFace(faceHint).orElse(null);
        this.pullFromStorage = pullFromStorage;
        this.confirmationId = confirmationId;
        this.unifiedStorage = unifiedStorage;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "place";
    }

    @Override
    public String statusLabel() {
        return "placing";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        // 1. Validate item exists and is a BlockItem
        ResourceLocation itemKey = ResourceLocation.tryParse(itemId);
        if (itemKey == null || !BuiltInRegistries.ITEM.containsKey(itemKey)) {
            return ActionTickResult.failed("item_not_found", "Unknown item ID: " + itemId, summary());
        }
        Item item = BuiltInRegistries.ITEM.get(itemKey);
        if (!(item instanceof BlockItem blockItem)) {
            return ActionTickResult.failed("not_a_block_item", "Item " + itemId + " cannot be placed as a block", summary());
        }

        // 2. Finish any pending base-chest storage pull first
        if (pendingPullChestPos != null) {
            return continueBaseChestPull(ctx, companion, level);
        }

        // 3. Ensure item is present in inventory (optionally pull from storage)
        int invSlot = findItemSlot(companion.getInventory(), itemId);
        if (invSlot < 0) {
            if (pullFromStorage && unifiedStorage != null && pullAttempts < MAX_PULL_ATTEMPTS) {
                ActionTickResult pullStep = attemptStoragePull(ctx, companion, level);
                if (pullStep != null) {
                    return pullStep;
                }
            }
            return ActionTickResult.failed("item_not_found", "Item " + itemId + " not found in inventory", summary());
        }

        ItemStack stack = companion.getInventory().items.get(invSlot);
        SafetyGuard.SafetyDecision rareDecision = ctx.safetyGuard().evaluateRareItem(
                itemId, stack.getRarity().name(), confirmationId
        );
        if (!rareDecision.allowed()) {
            return ActionTickResult.failed(rareDecision.code(), rareDecision.reason(), Map.of(
                    "item_id", itemId,
                    "requires_confirmation", true,
                    "scope", SafetyGuard.itemScopeKey(itemId)
            ));
        }

        // 4. Resolve placement target and support face
        if (resolvedCandidate == null) {
            ActionTickResult resolveErr = resolveCandidate(ctx, companion, level, blockItem);
            if (resolveErr != null) {
                return resolveErr;
            }
        }

        BlockPlacementSelector.PlacementCandidate candidate = resolvedCandidate;
        BlockPos targetPos = new BlockPos(candidate.x(), candidate.y(), candidate.z());
        BlockPos supportPos = new BlockPos(candidate.supportX(), candidate.supportY(), candidate.supportZ());
        Direction clickFace = toDirection(candidate.face());

        if (!level.isLoaded(targetPos) || !level.isLoaded(supportPos)) {
            return ActionTickResult.failed("chunk_unloaded", "Placement target is in an unloaded chunk", summary());
        }

        // Re-check SafetyGuard PLACE permission
        String dim = level.dimension().location().toString();
        BlockState beforeState = level.getBlockState(targetPos);
        String existingBlockId = BuiltInRegistries.BLOCK.getKey(beforeState.getBlock()).toString();
        SafetyGuard.SafetyDecision placeDecision = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.PLACE,
                dim,
                targetPos.getX(),
                targetPos.getY(),
                targetPos.getZ(),
                existingBlockId,
                level.getBlockEntity(targetPos) != null,
                confirmationId
        );
        if (!placeDecision.allowed()) {
            return ActionTickResult.failed(placeDecision.code(), placeDecision.reason(), Map.of(
                    "hard_denied", placeDecision.hardDenied(),
                    "requires_confirmation", placeDecision.requiresConfirmation(),
                    "scope", SafetyGuard.blockScopeKey(dim, targetPos.getX(), targetPos.getY(), targetPos.getZ())
            ));
        }

        // 5. Navigate within survival reach of support click point
        Vec3 hitVec = Vec3.atCenterOf(supportPos).add(
                clickFace.getStepX() * 0.5,
                clickFace.getStepY() * 0.5,
                clickFace.getStepZ() * 0.5
        );
        if (!sidestepping && companion.getEyePosition().distanceTo(hitVec) > SURVIVAL_REACH) {
            if (!navigating) {
                ctx.locomotion().setTarget(Vec3.atCenterOf(targetPos), 3.0, false, true, true, confirmationId);
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(hitVec) > SURVIVAL_REACH) {
                    return ActionTickResult.failed(
                            outcome.errorCode() != null ? outcome.errorCode() : "target_unreachable",
                            outcome.message() != null ? outcome.message() : "Could not reach placement position",
                            posDetails(targetPos, supportPos, clickFace)
                    );
                }
            }
            return ActionTickResult.running();
        }

        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }

        // 6. Sidestep if companion AABB overlaps the target block hitbox
        AABB targetBox = new AABB(targetPos);
        if (companion.getBoundingBox().intersects(targetBox)) {
            if (sidestepTicks >= MAX_SIDESTEP_TICKS) {
                ctx.locomotion().stop(companion);
                return ActionTickResult.failed(
                        "blocked_by_entity",
                        "Companion could not move clear of target block hitbox",
                        posDetails(targetPos, supportPos, clickFace)
                );
            }
            if (!sidestepping) {
                Vec3 sidestepGoal = chooseSidestepGoal(companion, level, targetPos);
                if (sidestepGoal == null) {
                    return ActionTickResult.failed(
                            "blocked_by_entity",
                            "No clear adjacent spot to sidestep out of target block",
                            posDetails(targetPos, supportPos, clickFace)
                    );
                }
                ctx.locomotion().setTarget(sidestepGoal, 0.4, false, false, false, confirmationId);
                sidestepping = true;
            }
            sidestepTicks++;
            LocomotionController.TickOutcome stepOutcome = ctx.locomotion().tick(companion);
            if (stepOutcome.status() == LocomotionController.TickOutcome.Status.ARRIVED
                    || stepOutcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                sidestepping = false;
                ctx.locomotion().stop(companion);
            }
            return ActionTickResult.running();
        }
        if (sidestepping) {
            ctx.locomotion().stop(companion);
            sidestepping = false;
        }

        // Reject if any nearby player overlaps target block
        for (ServerPlayer player : level.players()) {
            if (player.getId() != companion.getId() && player.getBoundingBox().intersects(targetBox)) {
                return ActionTickResult.failed(
                        "blocked_by_entity",
                        "Player " + player.getGameProfile().getName() + " is standing inside target block",
                        posDetails(targetPos, supportPos, clickFace)
                );
            }
        }

        // Reject fluids/lava/fire appearing right before placement
        if (isFluidOrHazard(level, targetPos) || !beforeState.canBeReplaced()) {
            return ActionTickResult.failed(
                    "placement_blocked",
                    "Target position is occupied or hazardous",
                    posDetails(targetPos, supportPos, clickFace)
            );
        }

        // 7. Move block item to MAIN_HAND
        int currentSlot = findItemSlot(companion.getInventory(), itemId);
        if (currentSlot < 0) {
            return ActionTickResult.failed("item_not_found", "Item " + itemId + " disappeared from inventory", summary());
        }
        swapToMainHand(companion.getInventory(), currentSlot);
        ItemStack held = companion.getMainHandItem();

        // 8. Sneak when clicking interactive support blocks so useItemOn places instead of opening GUI
        BlockState supportState = level.getBlockState(supportPos);
        String supportBlockId = BuiltInRegistries.BLOCK.getKey(supportState.getBlock()).toString();
        boolean supportInteractive = level.getBlockEntity(supportPos) != null
                || SafetyGuard.isFunctionalBlockId(supportBlockId);

        LocomotionController.facePoint(companion, hitVec);
        boolean prevSneak = companion.isShiftKeyDown();
        companion.setShiftKeyDown(supportInteractive);
        InteractionResult result;
        try {
            BlockHitResult hit = new BlockHitResult(hitVec, clickFace, supportPos, false);
            result = companion.gameMode.useItemOn(companion, level, held, InteractionHand.MAIN_HAND, hit);
            companion.swing(InteractionHand.MAIN_HAND);
        } finally {
            companion.setShiftKeyDown(prevSneak);
        }

        // 9. Verify the block state at targetPos actually changed
        BlockState afterState = level.getBlockState(targetPos);
        if (afterState.equals(beforeState) || afterState.isAir()) {
            return ActionTickResult.failed(
                    "placement_rejected",
                    "Server rejected placing " + itemId + " at (" + targetPos.getX() + ", " + targetPos.getY() + ", " + targetPos.getZ() + ")",
                    posDetails(targetPos, supportPos, clickFace)
            );
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("item_id", itemId);
        details.put("block_id", BuiltInRegistries.BLOCK.getKey(afterState.getBlock()).toString());
        details.put("x", targetPos.getX());
        details.put("y", targetPos.getY());
        details.put("z", targetPos.getZ());
        details.put("support_pos", Map.of("x", supportPos.getX(), "y", supportPos.getY(), "z", supportPos.getZ()));
        details.put("face", clickFace.getName());
        details.put("auto_selected", autoSelected);
        details.put("sneak_used", supportInteractive);
        details.put("pulled_from_storage", pulledFromStorage);
        details.put("result", result.name().toLowerCase(Locale.ROOT));
        return ActionTickResult.completed(details);
    }

    @Override
    public void onCancel(ActionContext ctx) {
        ctx.locomotion().stop(ctx.companion());
    }

    @Nullable
    private ActionTickResult resolveCandidate(
            ActionContext ctx,
            SyntheticPlayer companion,
            ServerLevel level,
            BlockItem blockItem
    ) {
        boolean wallAttachable = BlockPlacementSelector.isWallAttachableItemId(itemId);
        String dim = level.dimension().location().toString();

        if (explicitPos != null) {
            autoSelected = false;
            if (!level.isLoaded(explicitPos)) {
                return ActionTickResult.failed("chunk_unloaded", "Target block is in an unloaded chunk", summary());
            }
            BlockState existing = level.getBlockState(explicitPos);
            String existingId = BuiltInRegistries.BLOCK.getKey(existing.getBlock()).toString();
            SafetyGuard.SafetyDecision safety = ctx.safetyGuard().evaluateBlock(
                    SafetyGuard.BlockOperation.PLACE,
                    dim,
                    explicitPos.getX(),
                    explicitPos.getY(),
                    explicitPos.getZ(),
                    existingId,
                    level.getBlockEntity(explicitPos) != null,
                    confirmationId
            );
            if (!safety.allowed()) {
                return ActionTickResult.failed(safety.code(), safety.reason(), Map.of(
                        "hard_denied", safety.hardDenied(),
                        "requires_confirmation", safety.requiresConfirmation(),
                        "scope", SafetyGuard.blockScopeKey(dim, explicitPos.getX(), explicitPos.getY(), explicitPos.getZ())
                ));
            }
            if (isFluidOrHazard(level, explicitPos)) {
                return ActionTickResult.failed("hazardous_position", "Cannot place block inside fluid, lava, or fire", summary());
            }
            if (!existing.canBeReplaced()) {
                return ActionTickResult.failed("position_occupied", "Target position is already occupied by " + existingId, summary());
            }
            // For explicit pos, allow companion to overlap temporarily so step 6 can sidestep!
            BlockPlacementSelector.WorldView view = createWorldView(level, ctx.safetyGuard(), dim, List.of());
            Optional<BlockPlacementSelector.PlacementCandidate> opt = BlockPlacementSelector.resolveSupportForExplicitPos(
                    explicitPos.getX(), explicitPos.getY(), explicitPos.getZ(), wallAttachable, preferredFace, view
            );
            if (opt.isEmpty()) {
                return ActionTickResult.failed(
                        "no_support_face",
                        "No solid adjacent support face found at (" + explicitPos.getX() + ", " + explicitPos.getY() + ", " + explicitPos.getZ() + ")",
                        summary()
                );
            }
            resolvedCandidate = opt.get();
            return null;
        }

        // Auto-placement around self or target player
        autoSelected = true;
        BlockPos anchorPos;
        if ("player".equals(near)) {
            ServerPlayer targetPlayer = findTargetPlayer(level, companion, playerName);
            if (targetPlayer == null) {
                return ActionTickResult.failed("player_not_found", "No target player found for near='player' placement", summary());
            }
            anchorPos = targetPlayer.blockPosition();
        } else {
            anchorPos = companion.blockPosition();
        }

        List<BlockPlacementSelector.Aabb> entityBoxes = collectEntityAabbs(level, companion, anchorPos);
        BlockPlacementSelector.WorldView view = createWorldView(level, ctx.safetyGuard(), dim, entityBoxes);
        Optional<BlockPlacementSelector.PlacementCandidate> opt = BlockPlacementSelector.selectBest(
                anchorPos.getX(), anchorPos.getY(), anchorPos.getZ(), wallAttachable, preferredFace, view
        );
        if (opt.isEmpty()) {
            return ActionTickResult.failed(
                    "no_valid_placement_spot",
                    "No valid safe spot found within radius 1-4 to place " + itemId,
                    summary()
            );
        }
        resolvedCandidate = opt.get();
        return null;
    }

    private BlockPlacementSelector.WorldView createWorldView(
            ServerLevel level,
            SafetyGuard safetyGuard,
            String dim,
            List<BlockPlacementSelector.Aabb> entityBoxes
    ) {
        return new BlockPlacementSelector.WorldView() {
            @Override
            public boolean isLoaded(int x, int y, int z) {
                return level.isLoaded(new BlockPos(x, y, z));
            }

            @Override
            public boolean isReplaceable(int x, int y, int z) {
                BlockState s = level.getBlockState(new BlockPos(x, y, z));
                return s.isAir() || s.canBeReplaced();
            }

            @Override
            public boolean isFluidOrHazard(int x, int y, int z) {
                return PlaceBlockAction.isFluidOrHazard(level, new BlockPos(x, y, z));
            }

            @Override
            public boolean isSolidSupport(int x, int y, int z) {
                BlockPos p = new BlockPos(x, y, z);
                BlockState s = level.getBlockState(p);
                return !s.isAir() && s.getFluidState().isEmpty() && !s.canBeReplaced() && s.blocksMotion();
            }

            @Override
            public boolean isSafetyAllowed(int x, int y, int z) {
                BlockPos p = new BlockPos(x, y, z);
                BlockState s = level.getBlockState(p);
                String blockId = BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString();
                return safetyGuard.evaluateBlock(
                        SafetyGuard.BlockOperation.PLACE,
                        dim, x, y, z, blockId,
                        level.getBlockEntity(p) != null,
                        confirmationId
                ).allowed();
            }

            @Override
            public List<BlockPlacementSelector.Aabb> entityAabbs() {
                return entityBoxes;
            }
        };
    }

    private static List<BlockPlacementSelector.Aabb> collectEntityAabbs(
            ServerLevel level,
            SyntheticPlayer companion,
            BlockPos anchorPos
    ) {
        List<BlockPlacementSelector.Aabb> boxes = new ArrayList<>();
        AABB compBox = companion.getBoundingBox();
        boxes.add(new BlockPlacementSelector.Aabb(compBox.minX, compBox.minY, compBox.minZ, compBox.maxX, compBox.maxY, compBox.maxZ));
        for (ServerPlayer player : level.players()) {
            if (player.getId() == companion.getId()) {
                continue;
            }
            if (player.blockPosition().distManhattan(anchorPos) <= 8) {
                AABB b = player.getBoundingBox();
                boxes.add(new BlockPlacementSelector.Aabb(b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ));
            }
        }
        return boxes;
    }

    @Nullable
    private static Vec3 chooseSidestepGoal(SyntheticPlayer companion, ServerLevel level, BlockPos targetPos) {
        BlockPos compPos = companion.blockPosition();
        Direction[] dirs = {Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST};
        for (Direction d : dirs) {
            BlockPos cand = compPos.relative(d);
            if (cand.equals(targetPos)) {
                continue;
            }
            if (!level.isLoaded(cand)) {
                continue;
            }
            BlockState feet = level.getBlockState(cand);
            BlockState head = level.getBlockState(cand.above());
            BlockState ground = level.getBlockState(cand.below());
            if (!feet.blocksMotion() && !head.blocksMotion()
                    && !isFluidOrHazard(level, cand) && !isFluidOrHazard(level, cand.above())
                    && ground.blocksMotion()) {
                return Vec3.atBottomCenterOf(cand);
            }
        }
        // Fallback: step directly opposite targetPos horizontally
        double dx = companion.getX() - (targetPos.getX() + 0.5);
        double dz = companion.getZ() - (targetPos.getZ() + 0.5);
        double len = Math.hypot(dx, dz);
        if (len < 0.01) {
            return new Vec3(companion.getX() + 1.2, companion.getY(), companion.getZ());
        }
        return new Vec3(
                targetPos.getX() + 0.5 + (dx / len) * 1.4,
                companion.getY(),
                targetPos.getZ() + 0.5 + (dz / len) * 1.4
        );
    }

    @Nullable
    private ActionTickResult attemptStoragePull(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        pullAttempts++;
        UnifiedStorageService.ProviderPullResult pulled = unifiedStorage.pullFromProviders(
                companion, itemId, 1, ctx.safetyGuard(), confirmationId
        );
        if (pulled.pulledCount() > 0) {
            pulledFromStorage = true;
            return ActionTickResult.running();
        }
        UnifiedStorageService.ChestSourceCandidate chest = unifiedStorage.findNearestBaseChestWithItem(
                companion, level, Set.of(itemId),
                UnifiedStorageService.DEFAULT_PULL_MAX_DISTANCE,
                ctx.safetyGuard(), confirmationId
        );
        if (chest == null) {
            return null;
        }
        this.pendingPullChestPos = chest.pos();
        this.pendingPullCount = 1;
        return continueBaseChestPull(ctx, companion, level);
    }

    private ActionTickResult continueBaseChestPull(ActionContext ctx, SyntheticPlayer companion, ServerLevel level) {
        BlockPos chestPos = pendingPullChestPos;
        if (chestPos == null || unifiedStorage == null || !level.isLoaded(chestPos)) {
            pendingPullChestPos = null;
            return ActionTickResult.running();
        }
        Vec3 center = Vec3.atCenterOf(chestPos);
        if (companion.getEyePosition().distanceTo(center) > SURVIVAL_REACH) {
            if (!navigating) {
                ctx.locomotion().setTarget(center, 3.0, false, true, true, confirmationId);
                navigating = true;
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                navigating = false;
            } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                navigating = false;
                if (companion.getEyePosition().distanceTo(center) > SURVIVAL_REACH) {
                    pendingPullChestPos = null;
                    return ActionTickResult.running();
                }
            }
            return ActionTickResult.running();
        }
        if (navigating) {
            ctx.locomotion().stop(companion);
            navigating = false;
        }
        int withdrawn = ContainerInspector.withdrawForCrafting(
                companion, chestPos, itemId, pendingPullCount,
                ctx.safetyGuard(), confirmationId, unifiedStorage.memoryStore()
        );
        if (withdrawn > 0) {
            pulledFromStorage = true;
        }
        pendingPullChestPos = null;
        return ActionTickResult.running();
    }

    static boolean isFluidOrHazard(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty()) {
            return true;
        }
        if (state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE) || state.is(Blocks.LAVA)
                || state.is(Blocks.MAGMA_BLOCK) || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE) || state.is(Blocks.CACTUS)) {
            return true;
        }
        return state.getFluidState().is(FluidTags.LAVA) || state.getFluidState().is(FluidTags.WATER);
    }

    @Nullable
    private static ServerPlayer findTargetPlayer(ServerLevel level, SyntheticPlayer companion, @Nullable String name) {
        ServerPlayer nearest = null;
        double bestDist = Double.MAX_VALUE;
        for (ServerPlayer player : level.players()) {
            if (player.getId() == companion.getId()) {
                continue;
            }
            if (name != null && !name.isBlank()) {
                if (player.getGameProfile().getName().equalsIgnoreCase(name.trim())) {
                    return player;
                }
                continue;
            }
            double dist = player.distanceToSqr(companion);
            if (dist < bestDist) {
                bestDist = dist;
                nearest = player;
            }
        }
        return nearest;
    }

    private static int findItemSlot(Inventory inv, String normalizedId) {
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(normalizedId)) {
                return i;
            }
        }
        return -1;
    }

    private static void swapToMainHand(Inventory inv, int invSlot) {
        if (invSlot >= 0 && invSlot < 9) {
            inv.selected = invSlot;
            return;
        }
        int target = inv.selected;
        ItemStack previous = inv.items.get(target);
        inv.items.set(target, inv.items.get(invSlot));
        inv.items.set(invSlot, previous);
    }

    private static Direction toDirection(BlockPlacementSelector.Face face) {
        return switch (face) {
            case UP -> Direction.UP;
            case DOWN -> Direction.DOWN;
            case NORTH -> Direction.NORTH;
            case SOUTH -> Direction.SOUTH;
            case EAST -> Direction.EAST;
            case WEST -> Direction.WEST;
        };
    }

    private static String normalizeItemId(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.contains(":") ? lower : "minecraft:" + lower;
    }

    private static Map<String, Object> posDetails(BlockPos targetPos, BlockPos supportPos, Direction face) {
        return Map.of(
                "x", targetPos.getX(),
                "y", targetPos.getY(),
                "z", targetPos.getZ(),
                "support_pos", Map.of("x", supportPos.getX(), "y", supportPos.getY(), "z", supportPos.getZ()),
                "face", face.getName()
        );
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("item_id", itemId);
        if (explicitPos != null) {
            map.put("pos", Map.of("x", explicitPos.getX(), "y", explicitPos.getY(), "z", explicitPos.getZ()));
        } else {
            map.put("near", near);
        }
        if (playerName != null && !playerName.isBlank()) {
            map.put("player_name", playerName);
        }
        map.put("pull_from_storage", pullFromStorage);
        return map;
    }
}

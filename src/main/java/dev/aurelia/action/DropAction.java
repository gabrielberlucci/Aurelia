package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executes {@code POST /action/drop} synchronously on the server thread (matching
 * {@link EquipAction}). Enforces {@link SafetyGuard#evaluateRareItem}, optionally aims at
 * an exact {@code target} coordinate, {@code block} (for water pools / anvil disenchanting),
 * or a real player ({@code toward_player}), and calls {@code companion.drop(stack, false, true)}
 * for authentic throw hooks and pickup delay.
 *
 * <p>When {@code target} or {@code block} is provided, applies deterministic
 * {@link DropBallistics} velocity with zero random spread and defaults {@code pickup_delay_ticks}
 * to {@link DropBallistics#DEFAULT_TARGETED_PICKUP_DELAY_TICKS} (160 ticks / 8s) so in-world
 * transformations finish before the companion can vacuum her own ingredients back up.
 */
public final class DropAction {

    private static final String STANDOFF_HINT =
            "You are inside your auto-pickup zone (~1.9 blocks). Step back at least 2.5 blocks and stay clear until the in-world transformation completes.";

    private DropAction() {
    }

    public static Map<String, Object> execute(
            SyntheticPlayer companion,
            BridgeState.DropActionRequest request,
            SafetyGuard safetyGuard
    ) {
        if (request.inventorySlot() == null && (request.itemId() == null || request.itemId().isBlank())) {
            throw new IllegalArgumentException("One of item_id or inventory_slot must be provided");
        }

        // Resolve optional deterministic target coordinate / block (takes precedence over toward_player)
        Vec3 dropTarget = null;
        String facedPlayer = null;
        if (request.target() != null) {
            dropTarget = new Vec3(request.target().x(), request.target().y(), request.target().z());
        } else if (request.block() != null) {
            ServerLevel level = companion.serverLevel();
            BlockPos pos = new BlockPos(request.block().x(), request.block().y(), request.block().z());
            if (!level.isLoaded(pos)) {
                return response(false, "chunk_unloaded", null, 0, 0, null, null, null, false, null, null, null,
                        "Target drop block (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ") is in an unloaded chunk");
            }
            BlockState state = level.getBlockState(pos);
            boolean solidTarget = !state.isAir() && state.getFluidState().isEmpty() && !state.getCollisionShape(level, pos).isEmpty();
            BlockPos abovePos = pos.above();
            boolean openAbove = level.isLoaded(abovePos) && level.getBlockState(abovePos).getCollisionShape(level, abovePos).isEmpty();
            double[] aim = DropBallistics.resolveBlockAimPoint(pos.getX(), pos.getY(), pos.getZ(), solidTarget, openAbove);
            dropTarget = new Vec3(aim[0], aim[1], aim[2]);
        }

        int effectivePickupDelay = DropBallistics.resolvePickupDelayTicks(request.pickupDelayTicks(), dropTarget != null);

        Map<String, Object> aimAnglesMap = null;
        boolean deterministic = false;
        Double distance = null;
        Boolean inPickupRange = null;
        if (dropTarget != null) {
            Vec3 origin = new Vec3(companion.getX(), companion.getEyeY() - 0.3, companion.getZ());
            double dist = origin.distanceTo(dropTarget);
            if (!DropBallistics.isWithinReach(dist)) {
                Map<String, Object> body = response(
                        false, "out_of_reach", null, 0, 0, null, dropTarget, null, false,
                        null, round2(dist), null,
                        String.format(Locale.ROOT,
                                "Target drop position is %.2f blocks away (max throw reach %.1f). Move closer first.",
                                dist, DropBallistics.MAX_TARGETED_DROP_DISTANCE)
                );
                body.put("max_reach", DropBallistics.MAX_TARGETED_DROP_DISTANCE);
                return body;
            }
            distance = round2(dist);
            inPickupRange = DropBallistics.isInPickupZone(
                    companion.getX(), companion.getY(), companion.getZ(),
                    dropTarget.x, dropTarget.y, dropTarget.z
            );
            Vec3 eye = companion.getEyePosition();
            LookMath.LookAngles angles = LookMath.computeAngles(
                    eye.x, eye.y, eye.z, dropTarget.x, dropTarget.y, dropTarget.z
            );
            LookAction.applyRotation(companion, angles.yaw(), angles.pitch());
            aimAnglesMap = Map.of("yaw", round2(angles.yaw()), "pitch", round2(angles.pitch()));
            deterministic = true;
        } else if (request.towardPlayer() != null && !request.towardPlayer().isBlank()) {
            ServerPlayer target = findTargetPlayer(companion.serverLevel(), companion, request.towardPlayer().trim());
            if (target == null) {
                return response(false, "player_not_found", null, 0, 0, null, null, null, false, null, null, null,
                        "Target player '" + request.towardPlayer() + "' not found in current dimension");
            }
            LocomotionController.facePoint(companion, target.getEyePosition());
            facedPlayer = target.getGameProfile().getName();
        }

        Inventory inv = companion.getInventory();
        if (request.inventorySlot() != null) {
            return dropFromSlot(companion, inv, request.inventorySlot(), request.count(),
                    request.confirmationId(), safetyGuard, facedPlayer, dropTarget, aimAnglesMap,
                    deterministic, effectivePickupDelay, distance, inPickupRange);
        }

        String normItemId = normalizeItemId(request.itemId());
        return dropByItemId(companion, inv, normItemId, request.count(), request.dropAll(),
                request.confirmationId(), safetyGuard, facedPlayer, dropTarget, aimAnglesMap,
                deterministic, effectivePickupDelay, distance, inPickupRange);
    }

    private static Map<String, Object> dropFromSlot(
            SyntheticPlayer companion,
            Inventory inv,
            int slot,
            @Nullable Integer count,
            @Nullable String confirmationId,
            SafetyGuard safetyGuard,
            @Nullable String facedPlayer,
            @Nullable Vec3 dropTarget,
            @Nullable Map<String, Object> aimAngles,
            boolean deterministic,
            int pickupDelayTicks,
            @Nullable Double distance,
            @Nullable Boolean inPickupRange
    ) {
        if (slot < 0 || slot >= inv.items.size()) {
            throw new IllegalArgumentException("inventory_slot must be between 0 and " + (inv.items.size() - 1));
        }
        ItemStack stack = inv.items.get(slot);
        if (stack.isEmpty()) {
            return response(false, "empty_slot", null, 0, 0, facedPlayer, dropTarget, aimAngles, deterministic,
                    null, distance, inPickupRange, "Inventory slot " + slot + " is empty");
        }
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        SafetyGuard.SafetyDecision safety = safetyGuard.evaluateRareItem(itemId, stack.getRarity().name(), confirmationId);
        if (!safety.allowed()) {
            return rareDeniedResponse(itemId, safety);
        }

        int toDropCount = (count == null || count <= 0) ? stack.getCount() : Math.min(count, stack.getCount());
        ItemStack droppedStack = stack.split(toDropCount);
        if (stack.isEmpty()) {
            inv.items.set(slot, ItemStack.EMPTY);
        }
        spawnDroppedStack(companion, droppedStack, dropTarget, pickupDelayTicks);
        return response(true, "dropped", itemId, toDropCount, 1, facedPlayer, dropTarget, aimAngles, deterministic,
                pickupDelayTicks, distance, inPickupRange,
                "Dropped " + toDropCount + "x " + itemId + " from slot " + slot
                        + (dropTarget != null ? " toward (" + round2(dropTarget.x) + ", " + round2(dropTarget.y) + ", " + round2(dropTarget.z) + ")" : ""));
    }

    private static Map<String, Object> dropByItemId(
            SyntheticPlayer companion,
            Inventory inv,
            String itemId,
            @Nullable Integer count,
            boolean dropAll,
            @Nullable String confirmationId,
            SafetyGuard safetyGuard,
            @Nullable String facedPlayer,
            @Nullable Vec3 dropTarget,
            @Nullable Map<String, Object> aimAngles,
            boolean deterministic,
            int pickupDelayTicks,
            @Nullable Double distance,
            @Nullable Boolean inPickupRange
    ) {
        List<Integer> matchingSlots = new ArrayList<>();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(itemId)) {
                matchingSlots.add(i);
            }
        }
        if (matchingSlots.isEmpty()) {
            return response(false, "item_not_found", itemId, 0, 0, facedPlayer, dropTarget, aimAngles, deterministic,
                    null, distance, inPickupRange, "Item " + itemId + " not found in inventory");
        }

        // Check rare-item lock on every matching stack before dropping anything
        for (int slot : matchingSlots) {
            ItemStack s = inv.items.get(slot);
            SafetyGuard.SafetyDecision safety = safetyGuard.evaluateRareItem(itemId, s.getRarity().name(), confirmationId);
            if (!safety.allowed()) {
                return rareDeniedResponse(itemId, safety);
            }
        }

        int droppedTotal = 0;
        int stacksDropped = 0;
        if (dropAll) {
            for (int slot : matchingSlots) {
                ItemStack s = inv.items.get(slot);
                int amount = s.getCount();
                ItemStack droppedStack = s.copy();
                inv.items.set(slot, ItemStack.EMPTY);
                spawnDroppedStack(companion, droppedStack, dropTarget, pickupDelayTicks);
                droppedTotal += amount;
                stacksDropped++;
            }
        } else if (count == null || count <= 0) {
            // Default: drop one full stack (the first matching slot)
            int slot = matchingSlots.get(0);
            ItemStack s = inv.items.get(slot);
            droppedTotal = s.getCount();
            ItemStack droppedStack = s.copy();
            inv.items.set(slot, ItemStack.EMPTY);
            spawnDroppedStack(companion, droppedStack, dropTarget, pickupDelayTicks);
            stacksDropped = 1;
        } else {
            int remaining = count;
            for (int slot : matchingSlots) {
                if (remaining <= 0) {
                    break;
                }
                ItemStack s = inv.items.get(slot);
                int take = Math.min(remaining, s.getCount());
                ItemStack droppedStack = s.split(take);
                if (s.isEmpty()) {
                    inv.items.set(slot, ItemStack.EMPTY);
                }
                spawnDroppedStack(companion, droppedStack, dropTarget, pickupDelayTicks);
                droppedTotal += take;
                remaining -= take;
                stacksDropped++;
            }
        }

        return response(true, "dropped", itemId, droppedTotal, stacksDropped, facedPlayer, dropTarget, aimAngles, deterministic,
                pickupDelayTicks, distance, inPickupRange,
                "Dropped " + droppedTotal + "x " + itemId + " (" + stacksDropped + " stack(s))"
                        + (dropTarget != null ? " toward (" + round2(dropTarget.x) + ", " + round2(dropTarget.y) + ", " + round2(dropTarget.z) + ")" : ""));
    }

    private static void spawnDroppedStack(
            SyntheticPlayer companion,
            ItemStack droppedStack,
            @Nullable Vec3 dropTarget,
            int pickupDelayTicks
    ) {
        ItemEntity entity = companion.drop(droppedStack, false, true);
        if (entity != null) {
            entity.setPickUpDelay(pickupDelayTicks);
            if (dropTarget != null) {
                DropBallistics.LaunchSolution solution = DropBallistics.computeVelocity(
                        entity.getX(), entity.getY(), entity.getZ(),
                        dropTarget.x, dropTarget.y, dropTarget.z
                );
                entity.setDeltaMovement(solution.vx(), solution.vy(), solution.vz());
                entity.hasImpulse = true;
            }
        }
    }

    @Nullable
    private static ServerPlayer findTargetPlayer(ServerLevel level, SyntheticPlayer companion, String selector) {
        boolean nearestMode = "nearest".equalsIgnoreCase(selector);
        ServerPlayer nearest = null;
        double bestDist = Double.MAX_VALUE;
        for (ServerPlayer player : level.players()) {
            if (player.getId() == companion.getId()) {
                continue;
            }
            if (!nearestMode) {
                if (player.getGameProfile().getName().equalsIgnoreCase(selector)) {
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

    private static String normalizeItemId(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return lower.contains(":") ? lower : "minecraft:" + lower;
    }

    private static Map<String, Object> rareDeniedResponse(String itemId, SafetyGuard.SafetyDecision safety) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("status", safety.code());
        body.put("item_id", itemId);
        body.put("dropped_count", 0);
        body.put("stacks_dropped", 0);
        body.put("requires_confirmation", safety.requiresConfirmation());
        body.put("scope", SafetyGuard.itemScopeKey(itemId));
        body.put("message", safety.reason());
        return body;
    }

    private static Map<String, Object> response(
            boolean ok,
            String status,
            @Nullable String itemId,
            int droppedCount,
            int stacksDropped,
            @Nullable String towardPlayer,
            @Nullable Vec3 dropTarget,
            @Nullable Map<String, Object> aimAngles,
            boolean deterministic,
            @Nullable Integer pickupDelayTicks,
            @Nullable Double distance,
            @Nullable Boolean inPickupRange,
            String message
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", ok);
        body.put("status", status);
        body.put("item_id", itemId);
        body.put("dropped_count", droppedCount);
        body.put("stacks_dropped", stacksDropped);
        body.put("toward_player", towardPlayer);
        if (dropTarget != null) {
            body.put("target", Map.of("x", round2(dropTarget.x), "y", round2(dropTarget.y), "z", round2(dropTarget.z)));
            body.put("safe_standoff_distance", DropBallistics.SAFE_STANDOFF_DISTANCE);
        }
        if (aimAngles != null) {
            body.put("aim_angles", aimAngles);
        }
        if (deterministic) {
            body.put("deterministic", true);
        }
        if (pickupDelayTicks != null) {
            body.put("pickup_delay_ticks", pickupDelayTicks);
        }
        if (distance != null) {
            body.put("distance", distance);
        }
        if (inPickupRange != null) {
            body.put("in_pickup_range", inPickupRange);
            if (Boolean.TRUE.equals(inPickupRange)) {
                body.put("hint", STANDOFF_HINT);
            }
        }
        body.put("message", message);
        return body;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}

package dev.aurelia.action;

import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.CompanionCoopHandler;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 20 TPS {@code POST /action/sleep} action that navigates to a specified or nearby free bed,
 * pre-checks dimension explosion safety, normalizes FOOT/HEAD halves, starts sleeping without
 * {@link CompanionCoopHandler} immediately waking her, and maps every vanilla
 * {@code BedSleepingProblem} to clear machine-readable codes.
 */
public final class SleepAction implements CompanionAction {

    private static final double BED_REACH_DIST_SQ = 6.25; // <= 2.5 blocks
    private static final int MAX_WAIT_AWAKE_TICKS = 2400;

    private final String id;
    @Nullable
    private final BlockPos requestedBed;
    private final int searchRadius;
    private final boolean waitUntilAwake;
    @Nullable
    private final String confirmationId;
    private final CompanionCoopHandler coopHandler;

    @Nullable
    private BlockPos resolvedBedHead;
    private boolean navigating = false;
    private boolean waitingAwake = false;
    private int ticksSlept = 0;
    private boolean spawnPointUpdated = false;

    public SleepAction(
            String id,
            @Nullable BlockPos requestedBed,
            int searchRadius,
            boolean waitUntilAwake,
            @Nullable String confirmationId,
            CompanionCoopHandler coopHandler
    ) {
        this.id = id;
        this.requestedBed = requestedBed;
        this.searchRadius = Math.clamp(searchRadius, 2, 64);
        this.waitUntilAwake = waitUntilAwake;
        this.confirmationId = confirmationId;
        this.coopHandler = coopHandler;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "sleep";
    }

    @Override
    public String statusLabel() {
        return waitingAwake ? CompanionCoopHandler.STATUS_SLEEPING : "finding bed";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        ServerLevel level = companion.serverLevel();

        if (waitingAwake) {
            ticksSlept++;
            if (!companion.isSleeping()) {
                coopHandler.markExplicitSleep(false);
                coopHandler.setStatus(companion.getUUID(), CompanionCoopHandler.STATUS_IDLE, 0);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("status", "awake");
                details.put("sleeping", false);
                details.put("ticks_slept", ticksSlept);
                details.put("spawn_point_updated", spawnPointUpdated);
                if (resolvedBedHead != null) {
                    details.put("bed_pos", posMap(resolvedBedHead));
                }
                return ActionTickResult.completed(details);
            }
            if (ticksSlept >= MAX_WAIT_AWAKE_TICKS) {
                return ActionTickResult.failed(
                        SleepOutcomeMapper.CODE_SLEEP_BLOCKED,
                        "Timed out waiting to wake up after " + MAX_WAIT_AWAKE_TICKS + " ticks.",
                        Map.of("sleeping", true, "ticks_slept", ticksSlept)
                );
            }
            return ActionTickResult.running();
        }

        // Pre-check before interacting so beds never explode in Nether/End
        if (!BedBlock.canSetSpawn(level)) {
            SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.bedExplodesDimension();
            return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of());
        }

        if (resolvedBedHead == null) {
            if (requestedBed != null) {
                BlockState state = level.getBlockState(requestedBed);
                if (!(state.getBlock() instanceof BedBlock)) {
                    SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.notABed();
                    return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(requestedBed)));
                }
                BlockPos headPos = normalizeToBedHead(requestedBed, state);
                BlockState headState = level.getBlockState(headPos);
                if (!(headState.getBlock() instanceof BedBlock)) {
                    SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.notABed();
                    return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(headPos)));
                }
                if (headState.getValue(BedBlock.OCCUPIED)) {
                    SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.bedOccupied();
                    return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(headPos)));
                }
                resolvedBedHead = headPos;
            } else {
                BlockPos found = CompanionCoopHandler.findNearestFreeBedHead(
                        level, companion.blockPosition(), null, searchRadius
                );
                if (found == null) {
                    SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.noBedFound(searchRadius);
                    return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("radius", searchRadius));
                }
                resolvedBedHead = found;
            }
        }

        BlockState headState = level.getBlockState(resolvedBedHead);
        if (!(headState.getBlock() instanceof BedBlock)) {
            SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.notABed();
            return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(resolvedBedHead)));
        }
        if (headState.getValue(BedBlock.OCCUPIED)) {
            SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.bedOccupied();
            return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(resolvedBedHead)));
        }

        String dim = level.dimension().location().toString();
        String blockId = BuiltInRegistries.BLOCK.getKey(headState.getBlock()).toString();
        boolean hasBlockEntity = level.getBlockEntity(resolvedBedHead) != null;
        SafetyGuard.SafetyDecision safety = ctx.safetyGuard().evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                dim,
                resolvedBedHead.getX(),
                resolvedBedHead.getY(),
                resolvedBedHead.getZ(),
                blockId,
                hasBlockEntity,
                confirmationId
        );
        if (!safety.allowed()) {
            return ActionTickResult.failed(
                    safety.code(),
                    safety.reason(),
                    Map.of("bed_pos", posMap(resolvedBedHead), "requires_confirmation", safety.requiresConfirmation())
            );
        }

        if (companion.isPassenger()) {
            companion.stopRiding();
        }

        double distSq = companion.blockPosition().distSqr(resolvedBedHead);
        if (distSq > BED_REACH_DIST_SQ) {
            if (!navigating) {
                navigating = true;
                Direction facing = headState.getValue(BedBlock.FACING);
                Optional<Vec3> standSpot = BedBlock.findStandUpPosition(
                        EntityType.PLAYER, level, resolvedBedHead, facing, companion.getYRot()
                );
                Vec3 dest = standSpot.orElseGet(() -> Vec3.atBottomCenterOf(resolvedBedHead));
                ctx.locomotion().setTarget(dest, 2.0, false, true, true, confirmationId);
            }
            LocomotionController.TickOutcome move = ctx.locomotion().tick(companion);
            if (move.status() == LocomotionController.TickOutcome.Status.FAILED) {
                SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.bedUnreachable(move.message());
                return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(resolvedBedHead)));
            }
            if (companion.blockPosition().distSqr(resolvedBedHead) > BED_REACH_DIST_SQ) {
                if (move.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                    SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.bedUnreachable(
                            "Arrived near bed but still outside sleep interaction reach."
                    );
                    return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(resolvedBedHead)));
                }
                return ActionTickResult.running();
            }
            ctx.locomotion().stop(companion);
            navigating = false;
        }

        // Final safety re-check right before entering bed
        if (!BedBlock.canSetSpawn(level)) {
            SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.bedExplodesDimension();
            return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of());
        }

        var result = companion.startSleepInBed(resolvedBedHead);
        if (result.left().isPresent()) {
            SleepOutcomeMapper.SleepOutcome outcome = SleepOutcomeMapper.fromBedProblemName(result.left().get().name());
            return ActionTickResult.failed(outcome.code(), outcome.message(), Map.of("bed_pos", posMap(resolvedBedHead)));
        }

        coopHandler.markExplicitSleep(true);
        coopHandler.setStatus(companion.getUUID(), CompanionCoopHandler.STATUS_SLEEPING, 0);
        this.spawnPointUpdated = resolvedBedHead.equals(companion.getRespawnPosition())
                && companion.getRespawnDimension().equals(level.dimension());

        if (waitUntilAwake) {
            this.waitingAwake = true;
            this.ticksSlept = 0;
            return ActionTickResult.running();
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("status", "sleeping");
        details.put("sleeping", true);
        details.put("bed_pos", posMap(resolvedBedHead));
        details.put("spawn_point_updated", spawnPointUpdated);
        return ActionTickResult.completed(details);
    }

    @Override
    public void onCancel(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        if (companion.isSleeping()) {
            companion.stopSleepInBed(true, true);
        }
        coopHandler.markExplicitSleep(false);
        ctx.locomotion().stop(companion);
    }

    @Override
    public void onCombatPause(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        if (companion.isSleeping()) {
            companion.stopSleepInBed(true, true);
        }
        coopHandler.markExplicitSleep(false);
        ctx.locomotion().stop(companion);
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("search_radius", searchRadius);
        out.put("wait_until_awake", waitUntilAwake);
        if (resolvedBedHead != null) {
            out.put("bed_pos", posMap(resolvedBedHead));
        } else if (requestedBed != null) {
            out.put("bed_pos", posMap(requestedBed));
        }
        return out;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sleeping", ctx.companion().isSleeping());
        out.put("waiting_awake", waitingAwake);
        out.put("ticks_slept", ticksSlept);
        return out;
    }

    /**
     * Normalizes either half of a bed to its {@link BedPart#HEAD} position.
     */
    public static BlockPos normalizeToBedHead(BlockPos pos, BlockState state) {
        if (state.getValue(BedBlock.PART) == BedPart.HEAD) {
            return pos.immutable();
        }
        Direction facing = state.getValue(BedBlock.FACING);
        return pos.relative(facing).immutable();
    }

    private static Map<String, Object> posMap(BlockPos pos) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("x", pos.getX());
        out.put("y", pos.getY());
        out.put("z", pos.getZ());
        return out;
    }
}

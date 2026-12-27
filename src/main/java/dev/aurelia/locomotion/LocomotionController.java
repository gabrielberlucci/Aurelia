package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.PathOptions;
import dev.aurelia.locomotion.AStarPathfinder.PathResult;
import dev.aurelia.locomotion.AStarPathfinder.PathStep;
import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.PathGrid.SafetyPredicate;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.provider.FlightProvider;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.IntSupplier;

/**
 * 20 TPS real-time locomotion controller driving {@link SyntheticPlayer} along 3D A* paths,
 * across water, up ladders, through portals, inside boats/mounts/minecarts, or via {@link FlightHierarchy}.
 */
public final class LocomotionController {

    private static final int STUCK_CHECK_INTERVAL_TICKS = 20;
    private static final double STUCK_MIN_PROGRESS = 0.25;
    private static final int MAX_REPLANS = 5;
    private static final int MAX_STEP_TICKS = 80;
    private static final double FAILED_STEP_FIRST_PENALTY = 25.0;
    private static final double DOOR_INTERACT_REACH = 3.5;
    private static final int MAX_DOOR_OPEN_ATTEMPTS = 2;
    private static final int DOOR_OPEN_COOLDOWN_TICKS = 6;
    private static final double WATER_EXIT_COLLISION_VY = 0.36;
    private static final double WATER_EXIT_VY = 0.22;
    static final double REPLAN_RESET_DISTANCE_SQ = 2.5 * 2.5;
    static final int FLIGHT_STUCK_CHECK_TICKS = 40;
    static final double FLIGHT_PROGRESS_MIN_MOVE = 1.5;
    static final double FLIGHT_PROGRESS_MIN_GOAL_GAIN = 0.25;

    private final SafetyGuard safetyGuard;
    private final FlightHierarchy flightHierarchy;
    private final IntSupplier maxPathNodesSupplier;

    private Vec3 goal;
    private double tolerance = 1.5;
    private boolean destructive = false;
    private boolean allowFlight = true;
    private boolean sprint = true;
    @Nullable
    private String confirmationId;

    @Nullable
    private List<PathStep> currentPath;
    private int stepIndex = 0;
    private boolean currentPathPartial = false;
    private int replans = 0;
    private int ticksOnCurrentStep = 0;

    @Nullable
    private FlightProvider activeFlightProvider;
    @Nullable
    private FlightProvider pendingFlightStop;
    @Nullable
    private String lastUsedFlightProviderId;
    private final FlightProgressTracker flightProgress = new FlightProgressTracker();

    @Nullable
    private BlockPos breakingPos;
    private float breakProgress = 0.0f;

    private final GroundProgressTracker groundProgress = new GroundProgressTracker();
    private final PartialPathGuard partialPathGuard = new PartialPathGuard();
    private final Map<NodePos, Double> failedStepPenalties = new HashMap<>();
    private final Map<NodePos, Integer> failedStepCounts = new HashMap<>();
    private final Map<NodePos, Integer> doorOpenAttempts = new HashMap<>();
    private int doorOpenCooldownTicks = 0;
    private boolean rescueNudgeActive = false;

    @Nullable
    private ReplanEvent pendingReplanEvent;
    @Nullable
    private String lastReplanCode;
    @Nullable
    private String lastReplanMessage;

    public LocomotionController(
            SafetyGuard safetyGuard,
            FlightHierarchy flightHierarchy,
            IntSupplier maxPathNodesSupplier
    ) {
        this.safetyGuard = Objects.requireNonNull(safetyGuard, "safetyGuard");
        this.flightHierarchy = Objects.requireNonNull(flightHierarchy, "flightHierarchy");
        this.maxPathNodesSupplier = Objects.requireNonNull(maxPathNodesSupplier, "maxPathNodesSupplier");
    }

    /**
     * Configures a new locomotion goal and resets pathing state.
     */
    public void setTarget(
            Vec3 goal,
            double tolerance,
            boolean destructive,
            boolean allowFlight,
            boolean sprint,
            @Nullable String confirmationId
    ) {
        this.goal = Objects.requireNonNull(goal, "goal");
        this.tolerance = Math.max(0.5, tolerance);
        this.destructive = destructive;
        this.allowFlight = allowFlight;
        this.sprint = sprint;
        this.confirmationId = confirmationId;
        this.currentPath = null;
        this.stepIndex = 0;
        this.currentPathPartial = false;
        this.replans = 0;
        this.ticksOnCurrentStep = 0;
        this.breakingPos = null;
        this.breakProgress = 0.0f;
        this.groundProgress.reset();
        this.partialPathGuard.reset();
        this.failedStepPenalties.clear();
        this.failedStepCounts.clear();
        this.doorOpenAttempts.clear();
        this.doorOpenCooldownTicks = 0;
        this.rescueNudgeActive = false;
        this.pendingReplanEvent = null;
        this.lastReplanCode = null;
        this.lastReplanMessage = null;
        if (this.activeFlightProvider != null) {
            this.pendingFlightStop = this.activeFlightProvider;
            this.activeFlightProvider = null;
        }
        this.flightProgress.reset();
        this.lastUsedFlightProviderId = null;
    }

    /**
     * Updates the goal position dynamically (e.g., for {@code follow}) without losing flight state.
     * Only resets the {@code replans} counter when the new goal moves materially ({@code > 2.5} blocks).
     */
    public void updateGoal(Vec3 newGoal) {
        if (this.goal == null) {
            this.goal = newGoal;
            this.currentPath = null;
            this.stepIndex = 0;
            this.replans = 0;
            return;
        }
        double distSq = this.goal.distanceToSqr(newGoal);
        if (distSq > 1.0) {
            this.goal = newGoal;
            this.currentPath = null;
            this.stepIndex = 0;
            if (distSq > REPLAN_RESET_DISTANCE_SQ) {
                this.replans = 0;
                this.groundProgress.reset();
                this.partialPathGuard.reset();
                this.failedStepPenalties.clear();
                this.failedStepCounts.clear();
                this.doorOpenAttempts.clear();
                this.doorOpenCooldownTicks = 0;
                this.rescueNudgeActive = false;
            }
        }
    }

    public int stepIndex() {
        return stepIndex;
    }

    public int pathLength() {
        return currentPath != null ? currentPath.size() : 0;
    }

    public int replans() {
        return replans;
    }

    public int maxReplans() {
        return MAX_REPLANS;
    }

    @Nullable
    public String lastReplanCode() {
        return lastReplanCode;
    }

    @Nullable
    public String lastReplanMessage() {
        return lastReplanMessage;
    }

    @Nullable
    public ReplanEvent consumeReplanEvent() {
        ReplanEvent event = this.pendingReplanEvent;
        this.pendingReplanEvent = null;
        return event;
    }

    public double distanceToGoal(@Nullable SyntheticPlayer player) {
        if (player == null || goal == null) {
            return -1.0;
        }
        return player.position().distanceTo(goal);
    }

    /**
     * Returns {@code true} only when an actual airborne flight provider is active (excluding
     * {@link FlightHierarchy.ScaffoldingFlightProvider}, which pillars/bridges with blocks).
     */
    public boolean isFlying() {
        return activeFlightProvider != null && FlightHierarchy.isFlyingProviderId(activeFlightProvider.id());
    }

    private void activateFlightProvider(FlightProvider provider, SyntheticPlayer player) {
        activeFlightProvider = provider;
        lastUsedFlightProviderId = provider.id();
        flightProgress.reset(player.getX(), player.getY(), player.getZ(), player.position().distanceTo(goal));
    }

    private void clearActiveFlight(@Nullable SyntheticPlayer player) {
        if (pendingFlightStop != null) {
            pendingFlightStop.stop(player);
            pendingFlightStop = null;
        }
        if (activeFlightProvider != null) {
            activeFlightProvider.stop(player);
            activeFlightProvider = null;
        }
        flightProgress.reset();
    }

    @Nullable
    public String activeFlightProviderId() {
        return activeFlightProvider != null ? activeFlightProvider.id() : lastUsedFlightProviderId;
    }

    /**
     * Stops all movement inputs, clears active block-breaking animations, and stops any flight provider.
     */
    public void stop(SyntheticPlayer player) {
        clearBreakProgress(player);
        clearActiveFlight(player);
        if (player != null) {
            player.zza = 0.0f;
            player.xxa = 0.0f;
            player.setJumping(false);
            player.setSprinting(false);
            player.setShiftKeyDown(false);
            if (player.getVehicle() instanceof Boat boat) {
                boat.setPaddleState(false, false);
            }
        }
        currentPath = null;
        stepIndex = 0;
    }

    /**
     * Advances locomotion by one 20 TPS server tick.
     */
    public TickOutcome tick(SyntheticPlayer player) {
        if (player == null || goal == null) {
            return TickOutcome.failed("invalid_state", "Locomotion target is not set");
        }

        if (pendingFlightStop != null) {
            pendingFlightStop.stop(player);
            pendingFlightStop = null;
        }

        // Check arrival
        double distToGoal = player.position().distanceTo(goal);
        if (distToGoal <= tolerance) {
            stop(player);
            return TickOutcome.arrived();
        }

        // 1. Vehicle steering (boat, mount, minecart)
        if (player.isPassenger() && player.getVehicle() != null) {
            clearActiveFlight(player);
            return tickVehicleSteering(player, player.getVehicle());
        }

        // 2. Active flight or hover-capable flight preference
        if (allowFlight) {
            if (activeFlightProvider != null) {
                if (activeFlightProvider.isAvailable(player)) {
                    String providerId = activeFlightProvider.id();
                    lastUsedFlightProviderId = providerId;
                    boolean flew = activeFlightProvider.tickToward(player, goal);
                    if (flew) {
                        boolean flightStuck = flightProgress.recordTick(
                                player.getX(), player.getY(), player.getZ(), distToGoal
                        );
                        if (flightStuck) {
                            clearActiveFlight(player);
                            return TickOutcome.failed(
                                    "flight_stuck",
                                    "Companion became stuck while using " + providerId
                            );
                        }
                        return TickOutcome.moving();
                    }
                }
                clearActiveFlight(player);
            } else if (shouldPreferHoverFlight(player, goal)) {
                Optional<FlightProvider> hover = flightHierarchy.selectBest(player, true);
                if (hover.isPresent()) {
                    activateFlightProvider(hover.get(), player);
                    if (activeFlightProvider.tickToward(player, goal)) {
                        return TickOutcome.moving();
                    }
                    clearActiveFlight(player);
                }
            }
        } else if (activeFlightProvider != null) {
            clearActiveFlight(player);
        }

        // 3. Plan path if needed
        if (currentPath == null || stepIndex >= currentPath.size()) {
            if (currentPathPartial && currentPath != null && stepIndex >= currentPath.size()) {
                // Reached end of a partial path segment; continue planning toward final goal
                currentPath = null;
                currentPathPartial = false;
            }
            PathResult plan = planPath(player);
            if (!plan.found() && (!plan.partial() || plan.steps().isEmpty())) {
                // Fallback to any available flight provider (Creative / Jetpack / Elytra / Scaffolding)
                if (allowFlight) {
                    Optional<FlightProvider> flight = flightHierarchy.selectBest(player, false);
                    if (flight.isPresent()) {
                        activateFlightProvider(flight.get(), player);
                        if (activeFlightProvider.tickToward(player, goal)) {
                            return TickOutcome.moving();
                        }
                        clearActiveFlight(player);
                    }
                }
                stop(player);
                String reason = plan.failureReason() != null ? plan.failureReason() : "no_path_found";
                return TickOutcome.failed("path_unreachable", "Could not find safe path to target (" + reason + ")");
            }
            if (plan.found()) {
                partialPathGuard.reset();
            } else if (plan.partial() && !plan.steps().isEmpty()) {
                PathStep last = plan.steps().get(plan.steps().size() - 1);
                double dx = (last.pos().x() + 0.5) - goal.x;
                double dy = last.pos().y() - goal.y;
                double dz = (last.pos().z() + 0.5) - goal.z;
                double endGoalDist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                PartialPathGuard.PartialDecision partialCheck = partialPathGuard.recordPartialSegment(
                        last.pos().x() + 0.5, last.pos().y(), last.pos().z() + 0.5, endGoalDist
                );
                if (!partialCheck.allowed()) {
                    stop(player);
                    return TickOutcome.failed(partialCheck.reasonCode(), partialCheck.message());
                }
            }
            currentPath = plan.steps();
            currentPathPartial = plan.partial();
            stepIndex = 0;
            ticksOnCurrentStep = 0;
            if (currentPath.isEmpty()) {
                // Within path tolerance; walk directly to exact goal
                steerDirectly(player, goal, false, false);
                return TickOutcome.moving();
            }
        }

        // 4. Execute current path step
        PathStep step = currentPath.get(stepIndex);
        ticksOnCurrentStep++;

        // Handle closed door / fence gate interaction before entering step
        if (step.action() == StepAction.OPEN_DOOR || step.doorToOpen() != null) {
            TickOutcome doorOutcome = tickOpenDoor(player, step);
            if (doorOutcome != null) {
                return doorOutcome;
            }
        }

        // Handle destructive block breaks required before entering step
        if (!step.blocksToBreak().isEmpty()) {
            TickOutcome breakOutcome = tickStepBlockBreaks(player, step);
            if (breakOutcome != null) {
                return breakOutcome;
            }
        }

        // Handle bridge/pillar block placement required for step
        if (step.blockToPlace() != null) {
            BlockPos placePos = new BlockPos(step.blockToPlace().x(), step.blockToPlace().y(), step.blockToPlace().z());
            ServerLevel level = player.serverLevel();
            if (level.getBlockState(placePos).canBeReplaced()) {
                if (step.action() == StepAction.PILLAR_UP && player.onGround()) {
                    player.setDeltaMovement(0.0, 0.42, 0.0);
                    player.setJumping(true);
                    return TickOutcome.moving();
                }
                var scaff = new FlightHierarchy.ScaffoldingFlightProvider(safetyGuard);
                boolean placed = scaff.tryPlaceDisposableBlock(player, placePos, confirmationId);
                if (!placed) {
                    return handleReplanOrFail(player, "bridge_place_failed", "Failed to place bridge/pillar block safely", step.pos());
                }
            }
        }

        Vec3 waypoint = new Vec3(step.pos().x() + 0.5, step.pos().y(), step.pos().z() + 0.5);
        double horizDist = Math.hypot(waypoint.x - player.getX(), waypoint.z - player.getZ());
        double dy = waypoint.y - player.getY();
        boolean tightArrival = step.action() == StepAction.DROP
                || step.action() == StepAction.JUMP_UP
                || isPartialStepAt(player.serverLevel(), step.pos());
        double arriveHoriz = tightArrival ? 0.45 : 0.55;
        double arriveDy = tightArrival ? 0.55 : 0.85;

        if (horizDist <= arriveHoriz && Math.abs(dy) <= arriveDy) {
            stepIndex++;
            ticksOnCurrentStep = 0;
            rescueNudgeActive = false;
            if (stepIndex >= currentPath.size() && !currentPathPartial) {
                if (player.position().distanceTo(goal) <= tolerance) {
                    stop(player);
                    return TickOutcome.arrived();
                }
            }
            return TickOutcome.moving();
        }

        boolean wantJump = step.action() == StepAction.JUMP_UP
                || step.action() == StepAction.PILLAR_UP
                || (step.action() == StepAction.SWIM && dy > 0.15)
                || (player.horizontalCollision && player.onGround());
        boolean isClimb = step.action() == StepAction.CLIMB;

        steerDirectly(player, waypoint, wantJump, isClimb);

        // 5. Goal-progress stuck detection and varied automatic replanning
        boolean busyWithBlock = breakingPos != null || doorOpenCooldownTicks > 0;
        boolean groundStuck = groundProgress.recordTick(
                player.getX(), player.getZ(), distToGoal, busyWithBlock
        );
        if (groundStuck || ticksOnCurrentStep > MAX_STEP_TICKS) {
            groundProgress.reset(player.getX(), player.getZ(), distToGoal);
            return handleReplanOrFail(
                    player,
                    "stuck",
                    "Companion became stuck while moving toward target",
                    step.pos()
            );
        }

        return TickOutcome.moving();
    }

    private TickOutcome handleReplanOrFail(
            SyntheticPlayer player,
            String code,
            String message,
            @Nullable NodePos failedNode
    ) {
        replans++;
        lastReplanCode = code;
        lastReplanMessage = message;
        clearBreakProgress(player);
        if (replans <= MAX_REPLANS) {
            pendingReplanEvent = new ReplanEvent(code, message, replans, MAX_REPLANS);

            // First stuck attempt on a ledge/partial block or water edge: bounded rescue nudge before penalizing
            if ("stuck".equals(code)
                    && replans == 1
                    && !rescueNudgeActive
                    && currentPath != null
                    && stepIndex < currentPath.size()
                    && tryLedgeOrWaterRescueNudge(player, currentPath.get(stepIndex))) {
                rescueNudgeActive = true;
                ticksOnCurrentStep = 0;
                groundProgress.reset(player.getX(), player.getZ(), player.position().distanceTo(goal));
                return TickOutcome.moving();
            }

            rescueNudgeActive = false;
            if (failedNode != null) {
                int fails = failedStepCounts.merge(failedNode, 1, Integer::sum);
                double penalty = fails >= 2 ? Double.POSITIVE_INFINITY : FAILED_STEP_FIRST_PENALTY;
                failedStepPenalties.put(failedNode, penalty);
            }

            currentPath = null;
            stepIndex = 0;
            ticksOnCurrentStep = 0;
            groundProgress.reset();
            // Small jump nudge on first stuck attempt to clear lips/carpets
            if (player.onGround()) {
                player.setJumping(true);
            }
            return TickOutcome.moving();
        }
        if (allowFlight) {
            Optional<FlightProvider> flight = flightHierarchy.selectBest(player, false);
            if (flight.isPresent()) {
                activateFlightProvider(flight.get(), player);
                if (activeFlightProvider.tickToward(player, goal)) {
                    return TickOutcome.moving();
                }
                clearActiveFlight(player);
            }
        }
        stop(player);
        return TickOutcome.failed(code, message);
    }

    private boolean tryLedgeOrWaterRescueNudge(SyntheticPlayer player, PathStep activeStep) {
        ServerLevel level = player.serverLevel();
        boolean nearWater = player.isInWater();
        boolean onPartial = isPartialStepAt(level, new NodePos(
                player.blockPosition().getX(), player.blockPosition().getY(), player.blockPosition().getZ()
        ));
        boolean ledgeStep = activeStep.action() == StepAction.JUMP_UP
                || activeStep.action() == StepAction.DROP
                || isPartialStepAt(level, activeStep.pos());
        if (!nearWater && !onPartial && !ledgeStep) {
            return false;
        }
        double targetX = activeStep.pos().x() + 0.5;
        double targetZ = activeStep.pos().z() + 0.5;
        double dx = targetX - player.getX();
        double dz = targetZ - player.getZ();
        double horiz = Math.max(1.0e-3, Math.hypot(dx, dz));
        double vx = Mth.clamp((dx / horiz) * 0.22, -0.22, 0.22);
        double vz = Mth.clamp((dz / horiz) * 0.22, -0.22, 0.22);
        double vy = nearWater ? WATER_EXIT_COLLISION_VY : 0.42;
        player.setDeltaMovement(vx, vy, vz);
        player.setJumping(true);
        player.hasImpulse = true;
        return true;
    }

    @Nullable
    private TickOutcome tickOpenDoor(SyntheticPlayer player, PathStep step) {
        NodePos targetNode = step.doorToOpen() != null ? step.doorToOpen() : step.pos();
        ServerLevel level = player.serverLevel();
        BlockPos doorPos = new BlockPos(targetNode.x(), targetNode.y(), targetNode.z());
        BlockState state = level.getBlockState(doorPos);
        if (state.getBlock() instanceof DoorBlock && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            doorPos = doorPos.below();
            state = level.getBlockState(doorPos);
        }

        boolean isClosedDoor = state.getBlock() instanceof DoorBlock door
                && door.type().canOpenByHand()
                && !state.getValue(DoorBlock.OPEN);
        boolean isClosedGate = state.getBlock() instanceof FenceGateBlock
                && !state.getValue(FenceGateBlock.OPEN);
        if (!isClosedDoor && !isClosedGate) {
            doorOpenAttempts.remove(targetNode);
            doorOpenCooldownTicks = 0;
            return null;
        }

        if (player.getEyePosition().distanceTo(Vec3.atCenterOf(doorPos)) > DOOR_INTERACT_REACH) {
            // Walk closer until within interaction reach
            return null;
        }

        player.zza = 0.0f;
        player.xxa = 0.0f;
        player.setJumping(false);
        facePoint(player, Vec3.atCenterOf(doorPos));

        if (doorOpenCooldownTicks > 0) {
            doorOpenCooldownTicks--;
            return TickOutcome.moving();
        }

        String dim = level.dimension().location().toString();
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        SafetyGuard.SafetyDecision decision = safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                dim,
                doorPos.getX(),
                doorPos.getY(),
                doorPos.getZ(),
                blockId,
                level.getBlockEntity(doorPos) != null,
                confirmationId
        );
        if (!decision.allowed()) {
            doorOpenAttempts.remove(targetNode);
            failedStepPenalties.put(step.pos(), Double.POSITIVE_INFINITY);
            return handleReplanOrFail(player, "door_open_failed", decision.reason(), step.pos());
        }

        BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(doorPos), Direction.UP, doorPos, false);
        state.useWithoutItem(level, player, hit);
        player.swing(InteractionHand.MAIN_HAND);

        BlockState after = level.getBlockState(doorPos);
        boolean stillClosed = (after.getBlock() instanceof DoorBlock && !after.getValue(DoorBlock.OPEN))
                || (after.getBlock() instanceof FenceGateBlock && !after.getValue(FenceGateBlock.OPEN));
        if (stillClosed) {
            int attempts = doorOpenAttempts.merge(targetNode, 1, Integer::sum);
            if (attempts >= MAX_DOOR_OPEN_ATTEMPTS) {
                doorOpenAttempts.remove(targetNode);
                return handleReplanOrFail(
                        player,
                        "door_open_failed",
                        "Could not open door/gate at " + doorPos.toShortString(),
                        step.pos()
                );
            }
            doorOpenCooldownTicks = DOOR_OPEN_COOLDOWN_TICKS;
            return TickOutcome.moving();
        }

        doorOpenAttempts.remove(targetNode);
        return null;
    }

    private boolean isPartialStepAt(ServerLevel level, NodePos pos) {
        BlockPos bp = new BlockPos(pos.x(), pos.y(), pos.z());
        if (!level.isLoaded(bp)) {
            return false;
        }
        return MinecraftPathGrid.classifyState(level, bp, level.getBlockState(bp)) == CellType.PARTIAL_STEP;
    }

    @Nullable
    private TickOutcome tickStepBlockBreaks(SyntheticPlayer player, PathStep step) {
        ServerLevel level = player.serverLevel();
        String dim = level.dimension().location().toString();
        for (NodePos node : step.blocksToBreak()) {
            BlockPos pos = new BlockPos(node.x(), node.y(), node.z());
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.getCollisionShape(level, pos).isEmpty()) {
                continue;
            }

            String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            SafetyGuard.SafetyDecision decision = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.BREAK,
                    dim,
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    blockId,
                    level.getBlockEntity(pos) != null,
                    confirmationId
            );
            if (!decision.allowed()) {
                stop(player);
                return TickOutcome.failed(decision.code(), decision.reason());
            }

            player.zza = 0.0f;
            player.xxa = 0.0f;
            player.setJumping(false);
            facePoint(player, Vec3.atCenterOf(pos));
            selectBestToolForBlock(player, state);

            if (!pos.equals(breakingPos)) {
                clearBreakProgress(player);
                breakingPos = pos;
                breakProgress = 0.0f;
            }

            float delta = Math.max(0.02f, state.getDestroyProgress(player, level, pos));
            breakProgress += delta;
            player.swing(InteractionHand.MAIN_HAND);
            int stage = Math.min(9, (int) (breakProgress * 10.0f));
            level.destroyBlockProgress(player.getId(), pos, stage);

            if (breakProgress >= 1.0f) {
                boolean destroyed = player.gameMode.destroyBlock(pos);
                clearBreakProgress(player);
                if (!destroyed) {
                    return handleReplanOrFail(player, "block_break_failed", "Could not break obstructing block at " + pos.toShortString(), step.pos());
                }
            }
            return TickOutcome.moving();
        }
        clearBreakProgress(player);
        return null;
    }

    private void clearBreakProgress(@Nullable SyntheticPlayer player) {
        if (breakingPos != null && player != null) {
            player.serverLevel().destroyBlockProgress(player.getId(), breakingPos, -1);
        }
        breakingPos = null;
        breakProgress = 0.0f;
    }

    private TickOutcome tickVehicleSteering(SyntheticPlayer player, Entity vehicle) {
        Vec3 current = vehicle.position();
        double dx = goal.x - current.x;
        double dz = goal.z - current.z;
        double horizDist = Math.hypot(dx, dz);

        if (horizDist <= Math.max(tolerance, 1.8)) {
            if (vehicle instanceof Boat boat) {
                boat.setPaddleState(false, false);
            }
            vehicle.setDeltaMovement(Vec3.ZERO);
            stop(player);
            return TickOutcome.arrived();
        }

        float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setYBodyRot(yaw);

        double nx = dx / horizDist;
        double nz = dz / horizDist;

        if (vehicle instanceof Boat boat) {
            boat.setYRot(yaw);
            boat.setPaddleState(true, true);
            boolean inWater = boat.isInWater() || boat.level().getFluidState(boat.blockPosition()).is(Fluids.WATER);
            double speed = inWater ? 0.34 : 0.14;
            double vy = boat.isUnderWater() ? 0.06 : (inWater ? 0.0 : -0.04);
            Vec3 vel = new Vec3(nx * speed, vy, nz * speed);
            boat.setDeltaMovement(vel);
            boat.move(MoverType.SELF, vel);
            boat.hasImpulse = true;
            return TickOutcome.moving();
        }

        if (vehicle instanceof AbstractMinecart cart) {
            double speed = 0.32;
            Vec3 vel = new Vec3(nx * speed, cart.getDeltaMovement().y, nz * speed);
            cart.setDeltaMovement(vel);
            cart.hasImpulse = true;
            return TickOutcome.moving();
        }

        if (vehicle instanceof LivingEntity mount) {
            mount.setYRot(yaw);
            mount.setYHeadRot(yaw);
            mount.setYBodyRot(yaw);
            double speed = 0.30;
            double vy = mount.getDeltaMovement().y;
            if (mount.horizontalCollision && mount.onGround()) {
                vy = 0.52;
            } else if (!mount.onGround()) {
                vy = Math.max(-0.5, vy - 0.08);
            }
            Vec3 vel = new Vec3(nx * speed, vy, nz * speed);
            mount.setDeltaMovement(vel);
            mount.move(MoverType.SELF, vel);
            mount.hasImpulse = true;
            return TickOutcome.moving();
        }

        // Generic modded vehicle fallback
        vehicle.setYRot(yaw);
        Vec3 vel = new Vec3(nx * 0.28, vehicle.getDeltaMovement().y, nz * 0.28);
        vehicle.setDeltaMovement(vel);
        vehicle.move(MoverType.SELF, vel);
        vehicle.hasImpulse = true;
        return TickOutcome.moving();
    }

    private void steerDirectly(SyntheticPlayer player, Vec3 waypoint, boolean wantJump, boolean isClimb) {
        facePoint(player, new Vec3(waypoint.x, waypoint.y + player.getEyeHeight() * 0.75, waypoint.z));

        boolean canSprint = sprint
                && !player.isInWater()
                && !isClimb
                && !player.isShiftKeyDown()
                && player.getFoodData().getFoodLevel() > 6;
        player.setSprinting(canSprint);
        player.setShiftKeyDown(false);
        player.zza = 1.0f;
        player.xxa = 0.0f;

        if (player.isInWater()) {
            double dy = waypoint.y - player.getY();
            boolean exitingBank = dy > 0.15;
            player.setJumping(dy > -0.2);
            Vec3 currentVel = player.getDeltaMovement();
            double vx = Mth.clamp((waypoint.x - player.getX()) * 0.20, -0.20, 0.20);
            double vz = Mth.clamp((waypoint.z - player.getZ()) * 0.20, -0.20, 0.20);
            double vy;
            if (exitingBank) {
                vy = player.horizontalCollision ? WATER_EXIT_COLLISION_VY : WATER_EXIT_VY;
            } else {
                vy = dy < -0.5 ? -0.10 : 0.04;
            }
            player.setDeltaMovement(currentVel.x * 0.45 + vx, vy, currentVel.z * 0.45 + vz);
        } else if (isClimb && player.onClimbable()) {
            double dy = waypoint.y - player.getY();
            player.setJumping(dy > 0.0);
            double vy = dy > 0.1 ? 0.2 : (dy < -0.1 ? -0.15 : 0.0);
            player.setDeltaMovement(player.getDeltaMovement().x * 0.5, vy, player.getDeltaMovement().z * 0.5);
        } else {
            player.setJumping(wantJump);
        }
    }

    private PathResult planPath(SyntheticPlayer player) {
        ServerLevel level = player.serverLevel();
        String dim = level.dimension().location().toString();
        boolean hasDisposable = FlightHierarchy.ScaffoldingFlightProvider.countDisposableBlocks(player) > 0;
        PathOptions options = new PathOptions(
                maxPathNodesSupplier.getAsInt(),
                Math.max(1.0, tolerance),
                destructive,
                destructive && hasDisposable,
                3,
                failedStepPenalties
        );
        MinecraftPathGrid grid = new MinecraftPathGrid(level, safetyGuard, dim, confirmationId);
        SafetyPredicate safetyPredicate = (x, y, z, isBreak) -> {
            BlockPos pos = new BlockPos(x, y, z);
            BlockState state = level.getBlockState(pos);
            String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            SafetyGuard.BlockOperation op = isBreak ? SafetyGuard.BlockOperation.BREAK : SafetyGuard.BlockOperation.PLACE;
            return safetyGuard.evaluateBlock(
                    op,
                    dim,
                    x,
                    y,
                    z,
                    blockId,
                    level.getBlockEntity(pos) != null,
                    confirmationId
            ).allowed();
        };

        BlockPos startBp = player.blockPosition();
        BlockPos goalBp = BlockPos.containing(goal.x, goal.y, goal.z);
        return AStarPathfinder.findPath(
                grid,
                new NodePos(startBp.getX(), startBp.getY(), startBp.getZ()),
                new NodePos(goalBp.getX(), goalBp.getY(), goalBp.getZ()),
                options,
                safetyPredicate
        );
    }

    private boolean shouldPreferHoverFlight(SyntheticPlayer player, Vec3 target) {
        if (player.getAbilities().flying) {
            return true;
        }
        double dy = target.y - player.getY();
        if (Math.abs(dy) >= 2.5) {
            return true;
        }
        // Prefer hover flight if target block has air beneath it (airborne waypoint)
        BlockPos belowGoal = BlockPos.containing(target.x, target.y - 1.0, target.z);
        return player.serverLevel().getBlockState(belowGoal).getCollisionShape(player.serverLevel(), belowGoal).isEmpty();
    }

    /**
     * Selects the fastest appropriate tool in hotbar or main inventory for {@code targetState},
     * swapping into the active hotbar slot if found in storage slots.
     */
    public static boolean selectBestToolForBlock(SyntheticPlayer player, BlockState targetState) {
        Inventory inv = player.getInventory();
        int bestSlot = inv.selected;
        float bestSpeed = scoreTool(inv.items.get(bestSlot), targetState);
        boolean foundCorrectTool = inv.items.get(bestSlot).isCorrectToolForDrops(targetState);

        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack stack = inv.items.get(i);
            if (stack.isEmpty()) {
                continue;
            }
            float speed = scoreTool(stack, targetState);
            boolean correct = stack.isCorrectToolForDrops(targetState);
            if ((correct && !foundCorrectTool) || (correct == foundCorrectTool && speed > bestSpeed + 0.01f)) {
                bestSlot = i;
                bestSpeed = speed;
                foundCorrectTool = correct;
            }
        }

        if (bestSlot < 9) {
            inv.selected = bestSlot;
        } else {
            int hotbarSlot = inv.selected;
            ItemStack previous = inv.items.get(hotbarSlot);
            inv.items.set(hotbarSlot, inv.items.get(bestSlot));
            inv.items.set(bestSlot, previous);
        }
        return !targetState.requiresCorrectToolForDrops() || player.getMainHandItem().isCorrectToolForDrops(targetState);
    }

    private static float scoreTool(ItemStack stack, BlockState state) {
        if (stack == null || stack.isEmpty()) {
            return 1.0f;
        }
        float speed = stack.getDestroySpeed(state);
        if (stack.isCorrectToolForDrops(state)) {
            speed += 10.0f;
        }
        return speed;
    }

    public static void facePoint(SyntheticPlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.hypot(dx, dz);
        float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
        float pitch = (float) (-(Mth.atan2(dy, Math.max(1.0e-4, horiz)) * (180.0 / Math.PI)));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setYBodyRot(yaw);
        player.setXRot(Mth.clamp(pitch, -89.0F, 89.0F));
    }

    /**
     * Exposes a {@link PathGrid} backed by a loaded {@link ServerLevel} so other subsystems
     * (such as {@code ContainerAccessResolver}) reuse {@code m20}'s exact block-geometry classification.
     */
    public static PathGrid createPathGrid(
            ServerLevel level,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId
    ) {
        String dim = level.dimension().location().toString();
        return new MinecraftPathGrid(level, safetyGuard, dim, confirmationId);
    }

    /**
     * Live {@link PathGrid} adapter backed by a loaded {@link ServerLevel} without forcing chunk loads.
     */
    private static final class MinecraftPathGrid implements PathGrid {

        private final ServerLevel level;
        private final SafetyGuard safetyGuard;
        private final String dimension;
        @Nullable
        private final String confirmationId;
        private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();

        MinecraftPathGrid(ServerLevel level, SafetyGuard safetyGuard, String dimension, @Nullable String confirmationId) {
            this.level = level;
            this.safetyGuard = safetyGuard;
            this.dimension = dimension;
            this.confirmationId = confirmationId;
        }

        @Override
        public CellType cellAt(int x, int y, int z) {
            if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
                return CellType.SOLID;
            }
            cursor.set(x, y, z);
            if (!level.isLoaded(cursor)) {
                return CellType.SOLID;
            }
            return classifyState(level, cursor, level.getBlockState(cursor));
        }

        static CellType classifyState(ServerLevel level, BlockPos pos, BlockState state) {
            boolean isPortal = state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL);
            boolean hazard = isHazard(state);
            boolean climbable = state.is(BlockTags.CLIMBABLE);
            boolean isFluid = !state.getFluidState().isEmpty();
            boolean isLava = isFluid
                    && (state.getFluidState().is(Fluids.LAVA) || state.getFluidState().is(Fluids.FLOWING_LAVA));
            Block block = state.getBlock();
            boolean isDoor = block instanceof DoorBlock;
            boolean doorOpen = isDoor && state.getValue(DoorBlock.OPEN);
            boolean doorHandOpenable = isDoor && ((DoorBlock) block).type().canOpenByHand();
            boolean isFenceGate = block instanceof FenceGateBlock;
            boolean gateOpen = isFenceGate && state.getValue(FenceGateBlock.OPEN);

            double collisionMaxY;
            if (block instanceof StairBlock && state.getValue(StairBlock.HALF) == Half.BOTTOM) {
                collisionMaxY = 0.5;
            } else {
                VoxelShape shape = state.getCollisionShape(level, pos);
                collisionMaxY = shape.isEmpty() ? 0.0 : shape.max(Direction.Axis.Y);
            }

            return BlockGeometryClassifier.classify(
                    isPortal,
                    hazard,
                    climbable,
                    isFluid,
                    isLava,
                    isDoor,
                    doorOpen,
                    doorHandOpenable,
                    isFenceGate,
                    gateOpen,
                    collisionMaxY
            );
        }

        @Override
        public boolean canInteractDoor(int x, int y, int z) {
            if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
                return false;
            }
            cursor.set(x, y, z);
            if (!level.isLoaded(cursor)) {
                return false;
            }
            BlockState state = level.getBlockState(cursor);
            String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            return safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.INTERACT,
                    dimension,
                    x,
                    y,
                    z,
                    blockId,
                    level.getBlockEntity(cursor) != null,
                    confirmationId
            ).allowed();
        }

        @Override
        public boolean isBreakable(int x, int y, int z) {
            cursor.set(x, y, z);
            if (!level.isLoaded(cursor)) {
                return false;
            }
            BlockState state = level.getBlockState(cursor);
            if (state.isAir() || !state.getFluidState().isEmpty()) {
                return false;
            }
            float destroySpeed = state.getDestroySpeed(level, cursor);
            return destroySpeed >= 0.0f && destroySpeed <= 25.0f;
        }

        @Override
        public double breakCost(int x, int y, int z) {
            cursor.set(x, y, z);
            if (!level.isLoaded(cursor)) {
                return 50.0;
            }
            float hardness = Math.max(0.1f, level.getBlockState(cursor).getDestroySpeed(level, cursor));
            return 3.5 + hardness * 1.5;
        }

        @Override
        public boolean canPlaceBridgeAt(int x, int y, int z) {
            if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) {
                return false;
            }
            cursor.set(x, y, z);
            return level.isLoaded(cursor) && level.getBlockState(cursor).canBeReplaced();
        }

        private static boolean isHazard(BlockState state) {
            return state.is(Blocks.LAVA)
                    || state.is(Blocks.FIRE)
                    || state.is(Blocks.SOUL_FIRE)
                    || state.is(Blocks.MAGMA_BLOCK)
                    || state.is(Blocks.CACTUS)
                    || state.is(Blocks.SWEET_BERRY_BUSH)
                    || state.is(Blocks.POWDER_SNOW)
                    || state.is(Blocks.CAMPFIRE)
                    || state.is(Blocks.SOUL_CAMPFIRE)
                    || state.is(Blocks.WITHER_ROSE);
        }
    }

    /**
     * Pure-Java progress tracker that detects stuck flight/pillaring without being fooled by
     * single-jump vertical oscillation or a target circling directly overhead.
     */
    static final class FlightProgressTracker {

        private final int stuckTicks;
        private final double minAnchorMove;
        private final double minGoalGain;

        private boolean anchored = false;
        private double anchorX;
        private double anchorY;
        private double anchorZ;
        private double bestDistToGoal = Double.POSITIVE_INFINITY;
        private int ticksWithoutProgress = 0;

        FlightProgressTracker() {
            this(FLIGHT_STUCK_CHECK_TICKS, FLIGHT_PROGRESS_MIN_MOVE, FLIGHT_PROGRESS_MIN_GOAL_GAIN);
        }

        FlightProgressTracker(int stuckTicks, double minAnchorMove, double minGoalGain) {
            this.stuckTicks = stuckTicks;
            this.minAnchorMove = minAnchorMove;
            this.minGoalGain = minGoalGain;
        }

        void reset() {
            this.anchored = false;
            this.bestDistToGoal = Double.POSITIVE_INFINITY;
            this.ticksWithoutProgress = 0;
        }

        void reset(double x, double y, double z, double distToGoal) {
            this.anchored = true;
            this.anchorX = x;
            this.anchorY = y;
            this.anchorZ = z;
            this.bestDistToGoal = distToGoal;
            this.ticksWithoutProgress = 0;
        }

        boolean recordTick(double x, double y, double z, double distToGoal) {
            if (!anchored) {
                reset(x, y, z, distToGoal);
                return false;
            }
            double dx = x - anchorX;
            double dy = y - anchorY;
            double dz = z - anchorZ;
            double movedSq = dx * dx + dy * dy + dz * dz;
            boolean movedFromAnchor = movedSq >= (minAnchorMove * minAnchorMove);
            boolean closedGoal = distToGoal < bestDistToGoal - minGoalGain;
            if (movedFromAnchor || closedGoal) {
                anchorX = x;
                anchorY = y;
                anchorZ = z;
                bestDistToGoal = Math.min(bestDistToGoal, distToGoal);
                ticksWithoutProgress = 0;
                return false;
            }
            ticksWithoutProgress++;
            return ticksWithoutProgress >= stuckTicks;
        }
    }

    public record ReplanEvent(String code, String message, int replans, int maxReplans) {
    }

    public record TickOutcome(Status status, @Nullable String errorCode, @Nullable String message) {
        public static TickOutcome moving() {
            return new TickOutcome(Status.MOVING, null, null);
        }

        public static TickOutcome arrived() {
            return new TickOutcome(Status.ARRIVED, null, null);
        }

        public static TickOutcome failed(String code, String message) {
            return new TickOutcome(Status.FAILED, code, message);
        }

        public enum Status {
            MOVING,
            ARRIVED,
            FAILED
        }
    }
}

package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.PathOptions;
import dev.aurelia.locomotion.AStarPathfinder.PathResult;
import dev.aurelia.locomotion.AStarPathfinder.PathStep;
import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.PathGrid.SafetyPredicate;
import dev.aurelia.locomotion.TraversalGeometry.Box;
import dev.aurelia.locomotion.TraversalGeometry.Point;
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
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * 20 TPS real-time locomotion controller driving {@link SyntheticPlayer} along 3D A* paths,
 * across water, up ladders, through portals, inside boats/mounts/minecarts, or via {@link FlightHierarchy}.
 */
public final class LocomotionController {

    private static final int MAX_REPLANS = 3;
    static final int EXPANSIONS_PER_TICK = 256;
    static final long PLANNING_NANOS_PER_TICK = 2_000_000;
    private static final boolean TRACE_NAVIGATION = Boolean.getBoolean("aurelia.navigation.trace");
    private static final java.util.logging.Logger NAVIGATION_LOG = java.util.logging.Logger.getLogger("aurelia-navigation");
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
    private static final double DIRECT_HOVER_MAX_DISTANCE = 64.0;
    private static final double DIRECT_HOVER_CHAIN_SEGMENT = 56.0;

    private final SafetyGuard safetyGuard;
    private final FlightHierarchy flightHierarchy;
    private final IntSupplier maxPathNodesSupplier;

    private Vec3 goal;
    private Vec3 plannedGoal;
    private Predicate<Vec3> goalAccess = feet -> true;
    private AStarPathfinder.Search pendingSearch;
    private @Nullable EnclosureEscapeSolver.Search pendingEscapeSearch;
    private boolean triedEscape;
    private int pursuitSearchTicks;
    private int pursuitWaitTicks;
    private boolean directWalk;
    private MinecraftPathGrid searchGrid;
    private ServerLevel movementLevel;
    private Box movementBody;
    private boolean hoverRoute;
    private boolean triedRouteSearch;
    private boolean preferWalk;
    private int landingTicks;
    private long lastGoalRefresh;
    private int budgetTick = Integer.MIN_VALUE;
    private int tickExpansions;
    private long tickPlanningNanos;
    private @Nullable PathStep smoothingStep;
    private int smoothingEnd;
    private double tolerance = 1.5;
    private boolean destructive = false;
    private boolean allowPlace = false;
    @Nullable
    private Consumer<BlockPos> onScaffoldPlaced;
    private Map<String, Integer> reservedBomCounts = Map.of();
    @Nullable
    private ToDoubleFunction<NodePos> placementCost;
    private FlightMode flightMode = FlightMode.AUTO;
    private boolean sprint = true;
    @Nullable
    private String confirmationId;

    @Nullable
    private List<PathStep> currentPath;
    private int stepIndex = 0;
    private boolean needsContinuation;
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
    private PartialPathGuard partialPathGuard = new PartialPathGuard();
    private final Map<NodePos, Double> failedStepPenalties = new HashMap<>();
    private final Map<NodePos, Integer> failedStepCounts = new HashMap<>();
    private final Map<NodePos, Integer> doorOpenAttempts = new HashMap<>();
    private int doorOpenCooldownTicks = 0;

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
        setTarget(goal, tolerance, destructive,
                allowFlight ? FlightMode.AUTO : FlightMode.GROUND_ONLY, sprint, confirmationId);
    }

    public void setTarget(
            Vec3 goal,
            double tolerance,
            boolean destructive,
            FlightMode flightMode,
            boolean sprint,
            @Nullable String confirmationId
    ) {
        this.allowPlace = false;
        this.onScaffoldPlaced = null;
        this.reservedBomCounts = Map.of();
        this.placementCost = null;
        beginTarget(goal, tolerance, destructive, flightMode != null ? flightMode : FlightMode.AUTO,
                sprint, confirmationId, feet -> true, true);
    }

    public void retryPursuit(Vec3 goal, double tolerance, boolean destructive, boolean allowFlight) {
        retryPursuit(goal, tolerance, destructive, allowFlight ? FlightMode.AUTO : FlightMode.GROUND_ONLY);
    }

    public void retryPursuit(Vec3 goal, double tolerance, boolean destructive, FlightMode flightMode) {
        this.allowPlace = false;
        this.onScaffoldPlaced = null;
        this.reservedBomCounts = Map.of();
        this.placementCost = null;
        beginTarget(goal, tolerance, destructive, flightMode != null ? flightMode : FlightMode.AUTO,
                true, null, feet -> true, false);
    }

    public void setReachTarget(Vec3 goal, double tolerance, Predicate<Vec3> access,
                               @Nullable String confirmationId, boolean newDestination) {
        this.allowPlace = false;
        this.onScaffoldPlaced = null;
        this.reservedBomCounts = Map.of();
        this.placementCost = null;
        beginTarget(goal, tolerance, false, FlightMode.AUTO, true, confirmationId, access, newDestination);
    }

    /**
     * Build-reach variant enabling non-destructive {@code allowPlace} scaffolding
     * ({@code PILLAR_UP}/{@code BRIDGE_AND_WALK}), scaffold placement tracking, and BOM reservation.
     */
    public void setBuildReachTarget(Vec3 goal, double tolerance, Predicate<Vec3> access,
                                    @Nullable String confirmationId, boolean newDestination,
                                    @Nullable Consumer<BlockPos> onScaffoldPlaced,
                                    @Nullable Map<String, Integer> reservedBomCounts,
                                    @Nullable ToDoubleFunction<NodePos> placementCost) {
        beginTarget(goal, tolerance, false, FlightMode.AUTO, true, confirmationId, access, newDestination);
        this.allowPlace = true;
        this.onScaffoldPlaced = onScaffoldPlaced;
        this.reservedBomCounts = reservedBomCounts == null ? Map.of() : Map.copyOf(reservedBomCounts);
        this.placementCost = placementCost;
    }

    public void setFlightMode(FlightMode newMode) {
        FlightMode resolved = newMode != null ? newMode : FlightMode.AUTO;
        if (resolved == this.flightMode) {
            return;
        }
        FlightMode previous = this.flightMode;
        this.flightMode = resolved;
        if (resolved == FlightMode.GROUND_ONLY) {
            if (activeFlightProvider != null) {
                pendingFlightStop = activeFlightProvider;
                activeFlightProvider = null;
            }
            discardRoute();
        } else if (resolved == FlightMode.PREFER_FLIGHT && previous != FlightMode.PREFER_FLIGHT && !isFlying()) {
            preferWalk = false;
            discardRoute();
        }
    }

    public FlightMode flightMode() {
        return flightMode;
    }

    private void beginTarget(Vec3 goal, double tolerance, boolean destructive, FlightMode flightMode, boolean sprint,
                             @Nullable String confirmationId, Predicate<Vec3> access, boolean newDestination) {
        this.goal = Objects.requireNonNull(goal, "goal");
        this.goalAccess = Objects.requireNonNull(access, "access");
        this.plannedGoal = goal;
        this.pendingSearch = null;
        this.pendingEscapeSearch = null;
        this.triedEscape = false;
        this.pursuitWaitTicks = 0;
        this.directWalk = false;
        this.searchGrid = null;
        this.movementLevel = null;
        this.movementBody = null;
        this.lastGoalRefresh = Long.MIN_VALUE / 2;
        this.preferWalk = false;
        this.landingTicks = 0;
        resetModes();
        this.smoothingStep = null;
        this.tolerance = Math.max(0.25, tolerance);
        this.destructive = destructive;
        if (!allowPlace) {
            this.onScaffoldPlaced = null;
            this.reservedBomCounts = Map.of();
            this.placementCost = null;
        }
        this.flightMode = flightMode != null ? flightMode : FlightMode.AUTO;
        this.sprint = sprint;
        this.confirmationId = confirmationId;
        this.currentPath = null;
        this.stepIndex = 0;
        this.needsContinuation = false;
        this.ticksOnCurrentStep = 0;
        this.breakingPos = null;
        this.breakProgress = 0.0f;
        this.groundProgress.reset();
        if (newDestination) {
            this.replans = 0;
            this.partialPathGuard = new PartialPathGuard(
                    32,
                    PartialPathGuard.MAX_STAGNANT_PARTIAL_SEGMENTS,
                    PartialPathGuard.MIN_PARTIAL_PROGRESS,
                    PartialPathGuard.LOOP_RADIUS
            );
        }
        this.failedStepPenalties.clear();
        this.failedStepCounts.clear();
        this.doorOpenAttempts.clear();
        this.doorOpenCooldownTicks = 0;
        this.pendingReplanEvent = null;
        this.lastReplanCode = null;
        this.lastReplanMessage = null;
        if (this.activeFlightProvider != null && !this.flightMode.allowsFlight()) {
            this.pendingFlightStop = this.activeFlightProvider;
            this.activeFlightProvider = null;
        }
        this.flightProgress.reset();
        this.lastUsedFlightProviderId = null;
    }

    /** Updates live arrival immediately and lets the next tick refresh ordinary pursuit routes. */
    public void updateGoal(Vec3 newGoal) {
        this.goal = Objects.requireNonNull(newGoal, "newGoal");
    }

    private void refreshMovingGoal(SyntheticPlayer player) {
        if (plannedGoal == null) {
            plannedGoal = goal;
            return;
        }
        double shift = plannedGoal.distanceToSqr(goal);
        long tick = player.serverLevel().getGameTime();
        // A moving target can otherwise starve every search lasting more than five ticks.
        if (!PursuitPolicy.shouldRefresh(shift, tick, lastGoalRefresh, pendingSearch != null || pendingEscapeSearch != null)) {
            return;
        }
        if (shift > REPLAN_RESET_DISTANCE_SQ) {
            replans = 0;
            triedEscape = false;
            partialPathGuard.reset();
            failedStepPenalties.clear();
            failedStepCounts.clear();
        }
        lastGoalRefresh = tick;
        plannedGoal = goal;
        needsContinuation = true;
        // Keep the validated route while the owner continues forward or strafes sideways.
        // Only discard an active A* route on a sharp reversal (> ~95 degrees); direct walk/hover
        // routes update their target continuously without discarding.
        if (directWalk || directHoverTarget != null) {
            return;
        }
        if (currentPath != null && stepIndex < currentPath.size()) {
            Vec3 endpoint = vec(Point.center(currentPath.getLast().pos()));
            Vec3 route = endpoint.subtract(player.position());
            Vec3 pursuit = goal.subtract(player.position());
            if (route.dot(pursuit) < -0.10 * route.length() * pursuit.length()) {
                discardRoute();
            }
        } else {
            discardRoute();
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

    public boolean reserveRecovery() {
        if (replans >= MAX_REPLANS) {
            return false;
        }
        replans++;
        return true;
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
        discardRoute();
        landingTicks = 0;
        plannedGoal = goal;
        if (player != null) {
            brake(player);
        }
    }

    /**
     * Maintains steady midair jetpack hover when settled near a flying follow target so the
     * companion does not plummet under gravity while paused in midair.
     */
    public void holdAirborneHover(SyntheticPlayer player) {
        if (player == null || player.onGround() || player.isInWater() || player.isPassenger()
                || player.getAbilities().flying || !flightMode.allowsFlight()) {
            return;
        }
        FlightProvider provider = activeFlightProvider;
        if (provider == null || !provider.canHover() || !provider.isAvailable(player)) {
            provider = flightHierarchy.selectBest(player, true).orElse(null);
        }
        if (provider != null && provider.canHover()) {
            provider.tickToward(player, player.position());
        }
    }

    /**
     * Advances locomotion by one 20 TPS server tick.
     */
    public TickOutcome tick(SyntheticPlayer player) {
        return tick(player, false);
    }

    public TickOutcome tickPursuit(SyntheticPlayer player) {
        return tick(player, true);
    }

    private TickOutcome tick(SyntheticPlayer player, boolean pursuit) {
        if (player == null || goal == null) {
            return TickOutcome.failed("invalid_state", "Locomotion target is not set");
        }

        int serverTick = player.serverLevel().getServer().getTickCount();
        if (budgetTick != serverTick) {
            budgetTick = serverTick;
            tickExpansions = 0;
            tickPlanningNanos = 0;
        }
        TickOutcome outcome = tickRoute(player, pursuit);
        if (pursuit && outcome.status() == TickOutcome.Status.MOVING && currentPath == null
                && !player.isPassenger() && landingTicks == 0
                && (activeFlightProvider == null || pendingSearch != null)) {
            if (++pursuitWaitTicks >= 80) {
                int expanded = pendingSearch == null ? 0 : pendingSearch.expanded();
                stop(player);
                return TickOutcome.failed("path_unreachable", "Follow produced no route in 80 ticks (" + expanded + " nodes)");
            }
        } else {
            pursuitWaitTicks = 0;
        }
        if (TRACE_NAVIGATION) {
            NAVIGATION_LOG.info(() -> "tick=" + serverTick + " expanded=" + tickExpansions
                    + " planning_ns=" + tickPlanningNanos + " status=" + outcome.status()
                    + " cause=" + outcome.errorCode() + " replans=" + replans
                    + " step=" + stepIndex + "/" + pathLength() + " hover=" + hoverRoute
                    + " feet=" + player.position() + " goal=" + goal);
        }
        return outcome;
    }

    private TickOutcome tickRoute(SyntheticPlayer player, boolean pursuit) {
        if (pendingFlightStop != null) {
            pendingFlightStop.stop(player);
            pendingFlightStop = null;
        }

        ServerLevel level = player.serverLevel();
        Box body = bodyOf(player);
        if (movementLevel != level || !body.equals(movementBody)) {
            clearActiveFlight(player);
            discardRoute();
            plannedGoal = goal;
            movementLevel = level;
            movementBody = body;
        }
        MinecraftPathGrid live = new MinecraftPathGrid(level, safetyGuard, level.dimension().location().toString(),
                confirmationId, player, body);
        refreshMovingGoal(player);
        // Swimming/climbing is not airborne flight: release any active hover provider so the
        // controller plans a grounded/swim route instead of hovering over water.
        if (activeFlightProvider != null && activeFlightProvider.canHover()
                && (player.isInWater() || player.onClimbable())) {
            clearActiveFlight(player);
            landingTicks = 0;
        }

        // Enforce explicit ground_only / allow_flight: false immediately — disable flight and descend safely.
        if (!flightMode.allowsFlight()) {
            boolean wasAirborneFlight = isFlying() || player.getAbilities().flying;
            clearActiveFlight(player);
            FlightHierarchy.CreativeFlightProvider.forceDisableCreativeFlight(player);
            if (!player.onGround() && !player.isInWater() && !player.onClimbable()) {
                Vec3 vel = player.getDeltaMovement();
                player.setDeltaMovement(vel.x * 0.6, Math.max(-0.35, Math.min(vel.y, -0.18)), vel.z * 0.6);
                player.hasImpulse = true;
                player.resetFallDistance();
                if (wasAirborneFlight || landingTicks == 0) {
                    landingTicks = Math.max(1, landingTicks);
                }
                return TickOutcome.moving();
            }
        }

        boolean goalGrounded = isGroundedTarget(level, goal);
        boolean needsGroundTouchdown = goalGrounded
                && !flightMode.prefersFlight()
                && (isFlying() || player.getAbilities().flying)
                && !player.onGround()
                && player.getY() > goal.y + 0.35;

        if (!needsGroundTouchdown && accepts(player.position())
                && live.clear(point(player.position()), point(player.position()))) {
            if (goalGrounded && !flightMode.prefersFlight()) {
                FlightHierarchy.CreativeFlightProvider.forceDisableCreativeFlight(player);
            }
            stop(player);
            return TickOutcome.arrived();
        }

        if (player.isPassenger() && player.getVehicle() != null) {
            clearActiveFlight(player);
            return tickVehicleSteering(player, player.getVehicle());
        }

        if (activeFlightProvider != null && !activeFlightProvider.canHover()) {
            return tickFallbackFlight(player);
        }
        if (activeFlightProvider != null && !activeFlightProvider.isAvailable(player)) {
            clearActiveFlight(player);
            discardRoute();
            preferWalk = true;
            landingTicks = 1;
        }
        if (landingTicks > 0) {
            if (player.onGround() || player.isInWater() || player.onClimbable()) {
                landingTicks = 0;
            } else if (landingTicks++ <= MAX_STEP_TICKS) {
                Vec3 vel = player.getDeltaMovement();
                player.setDeltaMovement(0.0, Math.max(-0.35, vel.y), 0.0);
                player.resetFallDistance();
                return TickOutcome.moving();
            } else {
                stop(player);
                return TickOutcome.failed("flight_stuck", "Companion could not land after losing flight");
            }
        }

        if (pursuit && player.onGround() && !player.isInWater() && activeFlightProvider == null
                && !flightMode.prefersFlight()
                && pendingSearch == null && pendingEscapeSearch == null && !triedRouteSearch && replans == 0
                && (currentPath == null || directWalk)) {
            tryDirectPursuit(player, live);
        }
        if (currentPath == null || stepIndex >= currentPath.size()) {
            if (currentPath != null) {
                if (!needsContinuation && plannedGoal.equals(goal)) {
                    return handleReplanOrFail(player, "path_unreachable", "Route ended outside the usable goal", null);
                }
                discardRoute();
                plannedGoal = goal;
            }
            TickOutcome pending = planRoute(player, live, pursuit);
            if (pending != null) {
                return pending;
            }
        }

        // Dispatch per-step so unified ground<->hover routes seamlessly take off and land within one path.
        PathStep currentStep = currentPath.get(stepIndex);
        if (currentStep.action() == StepAction.HOVER || hoverRoute && directHoverTarget != null) {
            if (activeFlightProvider == null) {
                Optional<FlightProvider> hover = flightMode.allowsFlight()
                        ? flightHierarchy.selectBest(player, true) : Optional.empty();
                if (hover.isEmpty()) {
                    return handleReplanOrFail(player, "flight_stuck", "Hover flight provider became unavailable", currentStep.pos());
                }
                activateFlightProvider(hover.get(), player);
            }
            hoverRoute = true;
            return tickHoverRoute(player, live);
        }
        hoverRoute = false;
        if (activeFlightProvider != null && activeFlightProvider.canHover()) {
            if (player.onGround() || player.isInWater() || player.onClimbable()) {
                clearActiveFlight(player);
            } else {
                // Smooth controlled landing onto the grounded step waypoint before switching to walk
                Point landTarget = live.destination(currentStep);
                if (player.position().y > landTarget.y() + 0.30) {
                    activeFlightProvider.tickToward(player, vec(landTarget));
                    return TickOutcome.moving();
                }
                clearActiveFlight(player);
            }
        }

        // 4. Execute current ground path step
        PathStep step = nextGroundStep(player, live);
        int nextIndex = smoothingStep != null ? smoothingEnd + 1 : stepIndex + 1;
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
            if (!level.isLoaded(placePos)) {
                return handleReplanOrFail(player, "bridge_place_failed", "Placement chunk is not loaded", step.pos());
            }
            if (level.getBlockState(placePos).canBeReplaced()) {
                if (step.action() == StepAction.PILLAR_UP) {
                    boolean feetClear = player.getY() >= placePos.getY() + 1.0
                            || !player.getBoundingBox().intersects(new AABB(placePos));
                    if (!feetClear) {
                        if (player.onGround()) {
                            triggerVerticalPillarJump(player);
                        }
                        return TickOutcome.moving();
                    }
                }
                var scaff = new FlightHierarchy.ScaffoldingFlightProvider(
                        safetyGuard, reservedBomCounts, onScaffoldPlaced);
                boolean placed = scaff.tryPlaceDisposableBlock(player, placePos, confirmationId);
                if (!placed) {
                    return handleReplanOrFail(player, "bridge_place_failed", "Failed to place bridge/pillar block safely", step.pos());
                }
                if (step.action() == StepAction.PILLAR_UP) {
                    // Let the companion land on the newly placed pillar block before validating
                    // the next vertical transition; avoids transient step failures mid-jump.
                    live.invalidateShapes();
                    return TickOutcome.moving();
                }
            }
        }

        if (step.doorToOpen() != null || step.blockToPlace() != null || !step.blocksToBreak().isEmpty()) {
            live.invalidateShapes();
        }
        Point destination = live.destination(step);
        if (!live.transition(point(player.position()), destination, step.action())) {
            return handleReplanOrFail(player, "stuck", "Next route segment is obstructed", step.pos());
        }
        Vec3 waypoint = vec(destination);
        double horizDist = Math.hypot(waypoint.x - player.getX(), waypoint.z - player.getZ());
        double dy = waypoint.y - player.getY();
        boolean hasNextWalkStep = nextIndex < currentPath.size() && currentPath.get(nextIndex).plainWalk();
        boolean continuousFlow = (step.plainWalk() && hasNextWalkStep) || (directWalk && pursuit);
        double passRadius = continuousFlow ? 0.45 : 0.24;
        if (live.walkingStepReady(step, destination, horizDist, dy, passRadius, player)) {
            Vec3 prevDir = waypoint.subtract(player.position());
            stepIndex = nextIndex;
            smoothingStep = null;
            ticksOnCurrentStep = 0;
            groundProgress.reset();
            if (stepIndex < currentPath.size()) {
                PathStep upcoming = currentPath.get(stepIndex);
                if (upcoming.plainWalk()) {
                    Point nextDest = live.destination(upcoming);
                    Vec3 nextWp = vec(nextDest);
                    if (TraversalGeometry.shouldFlowThroughWaypoint(
                            prevDir.x, prevDir.z, nextWp.x - player.getX(), nextWp.z - player.getZ())) {
                        // Flow continuously into the next waypoint without zeroing horizontal momentum.
                        steerDirectly(player, nextWp, false, false, true, false);
                        return TickOutcome.moving();
                    }
                } else if (upcoming.action() == StepAction.HOVER) {
                    return TickOutcome.moving();
                }
            } else if (needsContinuation && pursuit) {
                // Keep momentum flowing into the next pursuit segment instead of braking dead.
                return TickOutcome.moving();
            }
            brake(player);
            return TickOutcome.moving();
        }

        boolean wantJump = TraversalGeometry.shouldJump(
                step.action(), dy, horizDist, player.onGround(), player.isInWater(), player.onClimbable());
        boolean isClimb = step.action() == StepAction.CLIMB;
        steerDirectly(player, waypoint, wantJump, isClimb, continuousFlow, step.action() == StepAction.SWIM);

        // Progress toward the current segment also counts while detouring away from the goal.
        double segmentDistance = player.position().distanceTo(waypoint);
        boolean groundStuck = !isClimb && step.action() != StepAction.SWIM && groundProgress.recordTick(
                player.getX(), player.getZ(), segmentDistance, false
        );
        if (groundStuck || ticksOnCurrentStep > MAX_STEP_TICKS) {
            groundProgress.reset();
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
        boolean mayRecover = reserveRecovery();
        lastReplanCode = code;
        lastReplanMessage = message;
        clearBreakProgress(player);
        if (mayRecover) {
            pendingReplanEvent = new ReplanEvent(code, message, replans, MAX_REPLANS);

            if (failedNode != null) {
                int fails = failedStepCounts.merge(failedNode, 1, Integer::sum);
                double penalty = fails >= 2 ? Double.POSITIVE_INFINITY : FAILED_STEP_FIRST_PENALTY;
                failedStepPenalties.put(failedNode, penalty);
            }

            boolean failedHover = hoverRoute;
            discardRoute();
            if (failedHover) {
                if (player.onGround()) {
                    clearActiveFlight(player);
                    preferWalk = true;
                }
            }
            brake(player);
            return TickOutcome.moving();
        }
        stop(player);
        return TickOutcome.failed(code, message);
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

    private void steerDirectly(SyntheticPlayer player, Vec3 waypoint, boolean wantJump, boolean isClimb,
                               boolean continuousFlow, boolean swimStep) {
        facePoint(player, new Vec3(waypoint.x, waypoint.y + player.getEyeHeight(), waypoint.z));

        boolean canSprint = sprint
                && !player.isInWater()
                && !isClimb
                && !player.isShiftKeyDown()
                && player.getFoodData().getFoodLevel() > 6;
        player.setShiftKeyDown(false);
        double remaining = Math.hypot(waypoint.x - player.getX(), waypoint.z - player.getZ());
        double distToGoal = goal != null ? player.position().distanceTo(goal) : remaining;
        double sprintDist = tolerance + 2.2;
        player.setSprinting(canSprint && (continuousFlow ? distToGoal > sprintDist : remaining > 1.6));
        if (!player.isInWater() && !isClimb && player.onGround()) {
            Vec3 velocity = player.getDeltaMovement();
            double dx = waypoint.x - player.getX();
            double dz = waypoint.z - player.getZ();
            if (TraversalGeometry.shouldBrakeOnTurn(velocity.x, velocity.z, dx, dz)) {
                player.setDeltaMovement(0, velocity.y, 0);
            }
        }
        // Smooth pace matching when close to a follow goal instead of sprinting into a hard brake.
        if (continuousFlow) {
            double margin = distToGoal - tolerance;
            player.zza = margin < 1.2 ? (float) Mth.clamp(0.55 + margin * 0.35, 0.55, 1.0) : 1.0f;
        } else {
            player.zza = (float) Mth.clamp(remaining * 1.5, 0.45, 1.0);
        }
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
        } else if (swimStep && waypoint.y > player.getY() + 0.02
                && waypoint.y - player.getY() <= 1.35
                && !player.onGround()) {
            // Water-exit follow-through: after popping above the water surface, keep upward and
            // horizontal momentum until the shoreline/air waypoint is reached instead of dropping
            // back into the water immediately.
            player.setJumping(false);
            Vec3 currentVel = player.getDeltaMovement();
            double vx = Mth.clamp((waypoint.x - player.getX()) * 0.25, -0.22, 0.22);
            double vz = Mth.clamp((waypoint.z - player.getZ()) * 0.25, -0.22, 0.22);
            double vy = Math.max(currentVel.y, 0.24);
            player.setDeltaMovement(currentVel.x * 0.35 + vx, vy, currentVel.z * 0.35 + vz);
        } else if (isClimb && player.onClimbable()) {
            double dy = waypoint.y - player.getY();
            player.setJumping(dy > 0.0);
            double vy = dy > 0.1 ? 0.2 : (dy < -0.1 ? -0.15 : 0.0);
            player.setDeltaMovement(player.getDeltaMovement().x * 0.5, vy, player.getDeltaMovement().z * 0.5);
        } else {
            player.setJumping(wantJump);
        }
    }

    private void resetModes() {
        triedRouteSearch = false;
        hoverRoute = false;
    }

    private void discardRoute() {
        directWalk = false;
        currentPath = null;
        directHoverTarget = null;
        needsContinuation = false;
        pendingSearch = null;
        pendingEscapeSearch = null;
        searchGrid = null;
        smoothingStep = null;
        stepIndex = 0;
        ticksOnCurrentStep = 0;
        groundProgress.reset();
        resetModes();
    }

    private boolean accepts(Vec3 feet) {
        return feet.distanceTo(goal) <= tolerance && goalAccess.test(feet);
    }

    private void tryDirectPursuit(SyntheticPlayer player, MinecraftPathGrid live) {
        Point from = point(player.position());
        long start = System.nanoTime();
        try {
            Point next = PursuitPolicy.lookAhead(from, point(goal));
            if (next == null || !live.flatWalk(from, next)) {
                if (directWalk) {
                    discardRoute();
                }
                return;
            }
            if (!directWalk) {
                ticksOnCurrentStep = 0;
                groundProgress.reset();
            }
            currentPath = List.of(new PathStep(node(vec(next)), StepAction.WALK, List.of(), null, null, next));
            plannedGoal = goal;
            stepIndex = 0;
            directWalk = true;
            needsContinuation = true;
        } finally {
            tickPlanningNanos += System.nanoTime() - start;
        }
    }

    private @Nullable TickOutcome planRoute(SyntheticPlayer player, MinecraftPathGrid live, boolean pursuit) {
        long start = System.nanoTime();
        long deadline = start + Math.max(0, PLANNING_NANOS_PER_TICK - tickPlanningNanos);
        try {
            if (start - deadline >= 0 || tickExpansions >= EXPANSIONS_PER_TICK) {
                holdForPlanning(player);
                return TickOutcome.moving();
            }

            // 1. Continue an active non-destructive enclosure escape flood-fill if running.
            if (pendingEscapeSearch != null) {
                searchGrid.refreshContext(player);
                int before = pendingEscapeSearch.expanded();
                EnclosureEscapeSolver.EscapeResult escape = pendingEscapeSearch.advance(
                        EXPANSIONS_PER_TICK - tickExpansions, deadline, System::nanoTime);
                tickExpansions += pendingEscapeSearch.expanded() - before;
                if (escape == null) {
                    holdForPlanning(player);
                    return TickOutcome.moving();
                }
                pendingEscapeSearch = null;
                searchGrid = null;
                if (escape.status() == EnclosureEscapeSolver.Status.ESCAPED && !escape.steps().isEmpty()) {
                    currentPath = escape.steps();
                    needsContinuation = true;
                    stepIndex = 0;
                    ticksOnCurrentStep = 0;
                    hoverRoute = currentPath.getFirst().action() == StepAction.HOVER;
                    return null;
                }
                if (escape.status() == EnclosureEscapeSolver.Status.TRAPPED) {
                    SpatialBlockageSummary summary = escape.blockage();
                    String msg = summary != null
                            ? summary.reason()
                            : "Companion is trapped inside a sealed enclosure with no non-destructive exit";
                    stop(player);
                    return TickOutcome.failed("trapped_in_enclosure", msg, summary);
                }
                return startFallbackOrFail(player);
            }

            if (pendingSearch == null) {
                Optional<FlightProvider> hover = flightMode.allowsFlight()
                        ? flightHierarchy.selectBest(player, true) : Optional.empty();
                boolean canHover = hover.isPresent();
                boolean wantPreferFlight = canHover
                        && (flightMode.prefersFlight() || (!preferWalk && shouldPreferHoverFlight(player, plannedGoal)));
                boolean airborneForHover = FlightMode.isAirborneForHoverRouting(
                        canHover,
                        activeFlightProvider != null,
                        player.getAbilities().flying,
                        player.onGround(),
                        player.isInWater(),
                        player.onClimbable()
                );

                if (triedRouteSearch) {
                    return startEscapeOrFail(player, live, canHover);
                }
                triedRouteSearch = true;

                // Fast long-range clear-air direct hover corridor (removes old 8-block cap)
                if (canHover && (wantPreferFlight || airborneForHover)) {
                    Vec3 fromVec = player.position();
                    Vec3 target = plannedGoal;
                    double dist = fromVec.distanceTo(target);
                    if (dist <= DIRECT_HOVER_MAX_DISTANCE && accepts(target)
                            && live.hoverCorridorClear(point(fromVec), point(target))) {
                        activateFlightProvider(hover.orElseThrow(), player);
                        currentPath = List.of(new PathStep(node(target), StepAction.HOVER, List.of(), null, null, point(target)));
                        directHoverTarget = target;
                        hoverRoute = true;
                        needsContinuation = false;
                        return null;
                    }
                    if (dist > DIRECT_HOVER_MAX_DISTANCE) {
                        Vec3 subGoal = fromVec.add(target.subtract(fromVec).normalize().scale(DIRECT_HOVER_CHAIN_SEGMENT));
                        if (live.hoverCorridorClear(point(fromVec), point(subGoal))) {
                            activateFlightProvider(hover.orElseThrow(), player);
                            currentPath = List.of(new PathStep(node(subGoal), StepAction.HOVER, List.of(), null, null, point(subGoal)));
                            directHoverTarget = subGoal;
                            hoverRoute = true;
                            needsContinuation = true;
                            return null;
                        }
                    }
                }

                if (!canHover) {
                    clearActiveFlight(player);
                }
                directHoverTarget = null;
                boolean startAirborne = airborneForHover;
                hoverRoute = wantPreferFlight || startAirborne;
                searchGrid = live;
                pendingSearch = startSearch(player, searchGrid, startAirborne, canHover, wantPreferFlight);
                pursuitSearchTicks = 0;
            }

            searchGrid.refreshContext(player);
            int before = pendingSearch.expanded();
            PathResult plan = pursuit && ++pursuitSearchTicks > 6 && System.nanoTime() < deadline
                    ? pendingSearch.pursuitPrefix() : null;
            if (plan == null) {
                plan = pendingSearch.advance(EXPANSIONS_PER_TICK - tickExpansions, deadline, System::nanoTime);
            }
            tickExpansions += pendingSearch.expanded() - before;
            if (plan == null) {
                holdForPlanning(player);
                return TickOutcome.moving();
            }
            pendingSearch = null;
            searchGrid = null;

            if (!plan.found() && !plan.partial()) {
                boolean canHover = flightMode.allowsFlight() && flightHierarchy.selectBest(player, true).isPresent();
                return startEscapeOrFail(player, live, canHover);
            }

            if (plan.partial()) {
                PathStep last = plan.steps().getLast();
                Point end = live.destination(last);
                double remaining = end.distance(point(goal));
                PartialPathGuard.PartialDecision check = partialPathGuard.recordAdvancingSegment(
                        end.x(), end.y(), end.z(), remaining);
                if (!check.allowed()) {
                    if (!triedEscape) {
                        boolean canHover = flightMode.allowsFlight() && flightHierarchy.selectBest(player, true).isPresent();
                        return startEscapeOrFail(player, live, canHover);
                    }
                    stop(player);
                    return TickOutcome.failed(check.reasonCode(), check.message());
                }
            }

            currentPath = plan.steps();
            needsContinuation = plan.partial();
            stepIndex = 0;
            ticksOnCurrentStep = 0;
            if (currentPath.isEmpty()) {
                Point center = live.feet(node(player.position()), hoverRoute);
                if (center.distance(point(player.position())) <= 0.2) {
                    return handleReplanOrFail(player, "path_unreachable", "No valid arrival position", null);
                }
                currentPath = List.of(new PathStep(node(player.position()),
                        hoverRoute ? StepAction.HOVER : StepAction.WALK, List.of(), null));
            }
            hoverRoute = currentPath.getFirst().action() == StepAction.HOVER;
            if (hoverRoute && activeFlightProvider == null) {
                Optional<FlightProvider> hover = flightMode.allowsFlight()
                        ? flightHierarchy.selectBest(player, true) : Optional.empty();
                if (hover.isEmpty()) {
                    discardRoute();
                    preferWalk = true;
                    brake(player);
                    return TickOutcome.moving();
                }
                activateFlightProvider(hover.get(), player);
            }
            return null;
        } finally {
            tickPlanningNanos += System.nanoTime() - start;
        }
    }

    private TickOutcome startEscapeOrFail(SyntheticPlayer player, MinecraftPathGrid live, boolean allowHover) {
        if (!triedEscape) {
            triedEscape = true;
            searchGrid = live;
            pendingEscapeSearch = new EnclosureEscapeSolver.Search(
                    live,
                    node(player.position()),
                    allowHover,
                    EnclosureEscapeSolver.DEFAULT_MAX_CELLS,
                    EnclosureEscapeSolver.DEFAULT_ESCAPE_HORIZONTAL_RADIUS,
                    EnclosureEscapeSolver.DEFAULT_ESCAPE_VERTICAL_RADIUS,
                    live.blockInfo()
            );
            holdForPlanning(player);
            return TickOutcome.moving();
        }
        return startFallbackOrFail(player);
    }

    private @Nullable Vec3 directHoverTarget;

    private TickOutcome startFallbackOrFail(SyntheticPlayer player) {
        Optional<FlightProvider> flight = flightMode.allowsFlight()
                ? flightHierarchy.selectBest(player, false) : Optional.empty();
        if (flight.isPresent() && !flight.get().canHover()
                && (destructive || allowPlace || !FlightHierarchy.SCAFFOLDING_PROVIDER_ID.equals(flight.get().id()))) {
            FlightProvider fallback = flight.get();
            if (FlightHierarchy.SCAFFOLDING_PROVIDER_ID.equals(fallback.id())) {
                fallback = new FlightHierarchy.ScaffoldingFlightProvider(
                        safetyGuard, reservedBomCounts, onScaffoldPlaced);
            }
            activateFlightProvider(fallback, player);
            return tickFallbackFlight(player);
        }
        stop(player);
        return TickOutcome.failed("path_unreachable", "Could not find safe path to target (no_path_found)");
    }

    private TickOutcome tickFallbackFlight(SyntheticPlayer player) {
        FlightProvider flight = activeFlightProvider;
        if (flight.isAvailable(player) && flight.tickToward(player, goal)
                && !flightProgress.recordTick(player.getX(), player.getY(), player.getZ(), distanceToGoal(player))) {
            return TickOutcome.moving();
        }
        stop(player);
        return TickOutcome.failed("flight_stuck", "Companion became stuck while using " + flight.id());
    }

    private TickOutcome tickHoverRoute(SyntheticPlayer player, MinecraftPathGrid live) {
        PathStep step = currentPath.get(stepIndex);
        Point from = point(player.position());
        // Keep direct hover tracking a moving target smoothly without 5-tick stop/discard jitter.
        if (directHoverTarget != null && goal != null && goal.distanceToSqr(directHoverTarget) > 0.04) {
            double distToLive = player.position().distanceTo(goal);
            Vec3 liveTarget = distToLive <= DIRECT_HOVER_MAX_DISTANCE
                    ? goal
                    : player.position().add(goal.subtract(player.position()).normalize().scale(DIRECT_HOVER_CHAIN_SEGMENT));
            if (live.hoverCorridorClear(from, point(liveTarget))) {
                directHoverTarget = liveTarget;
                plannedGoal = goal;
            }
        }
        Point target = directHoverTarget != null ? point(directHoverTarget) : live.destination(step);
        int end = smoothingStep != null ? smoothingEnd : stepIndex;
        if (smoothingStep != null) {
            target = live.destination(smoothingStep);
        }
        long start = System.nanoTime();
        while (smoothingStep == null && directHoverTarget == null
                && end + 1 < currentPath.size()
                && currentPath.get(end + 1).action() == StepAction.HOVER
                && end - stepIndex < 6
                && System.nanoTime() - start + tickPlanningNanos < PLANNING_NANOS_PER_TICK) {
            Point candidate = live.destination(currentPath.get(end + 1));
            if (!live.hoverCorridorClear(from, candidate)) {
                break;
            }
            end++;
            target = candidate;
        }
        tickPlanningNanos += System.nanoTime() - start;
        if (end > stepIndex && smoothingStep == null) {
            smoothingStep = currentPath.get(end);
            smoothingEnd = end;
        }
        if (!live.hoverCorridorClear(from, target)) {
            return handleReplanOrFail(player, "flight_stuck", "Next hover segment is obstructed", step.pos());
        }
        double remaining = from.distance(target);
        boolean hasMoreHover = end + 1 < currentPath.size() && currentPath.get(end + 1).action() == StepAction.HOVER;
        double arriveDist = hasMoreHover ? 0.65 : 0.35;
        double arriveDy = hasMoreHover ? 0.45 : 0.30;
        if (remaining < arriveDist && Math.abs(from.y() - target.y()) < arriveDy) {
            stepIndex = end + 1;
            smoothingStep = null;
            flightProgress.reset();
            if (stepIndex < currentPath.size() && currentPath.get(stepIndex).action() == StepAction.HOVER) {
                // Keep flying smoothly into the next hover waypoint without stalling in midair.
                Point nextTarget = live.destination(currentPath.get(stepIndex));
                activeFlightProvider.tickToward(player, vec(nextTarget));
            }
            return TickOutcome.moving();
        }
        if (!activeFlightProvider.tickToward(player, vec(target))
                || flightProgress.recordTick(from.x(), from.y(), from.z(), remaining)) {
            return handleReplanOrFail(player, "flight_stuck", "Companion could not advance along hover route", step.pos());
        }
        return TickOutcome.moving();
    }

    private PathStep nextGroundStep(SyntheticPlayer player, MinecraftPathGrid live) {
        PathStep first = currentPath.get(stepIndex);
        if (!first.plainWalk()) {
            return first;
        }
        Point from = point(player.position());
        int base = smoothingStep == null ? stepIndex : smoothingEnd;
        if (smoothingStep != null && from.distance(live.destination(smoothingStep)) > 1.6) {
            return smoothingStep;
        }
        long start = System.nanoTime();
        for (int i = base + 1; i < Math.min(base + 4, currentPath.size())
                && System.nanoTime() - start + tickPlanningNanos < PLANNING_NANOS_PER_TICK; i++) {
            PathStep candidate = currentPath.get(i);
            if (!candidate.plainWalk() || !live.flatWalk(from, live.destination(candidate))) {
                break;
            }
            if (stepIndex < base) {
                stepIndex = base;
                ticksOnCurrentStep = 0;
                groundProgress.reset();
            }
            smoothingStep = candidate;
            smoothingEnd = i;
        }
        tickPlanningNanos += System.nanoTime() - start;
        return smoothingStep != null ? smoothingStep : first;
    }

    private AStarPathfinder.Search startSearch(
            SyntheticPlayer player,
            MinecraftPathGrid grid,
            boolean startAirborne,
            boolean allowHybridHover,
            boolean preferHover
    ) {
        ServerLevel level = player.serverLevel();
        boolean hasDisposable = FlightHierarchy.ScaffoldingFlightProvider
                .countDisposableBlocks(player, reservedBomCounts) > 0;
        boolean canPlace = (destructive || allowPlace) && hasDisposable;
        PathOptions options = new PathOptions(maxPathNodesSupplier.getAsInt(), tolerance,
                destructive, canPlace, 3, failedStepPenalties, canPlace, placementCost);
        SafetyPredicate safety = (x, y, z, isBreak) -> {
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.isLoaded(pos)) {
                return false;
            }
            BlockState state = level.getBlockState(pos);
            return safetyGuard.evaluateBlock(isBreak ? SafetyGuard.BlockOperation.BREAK : SafetyGuard.BlockOperation.PLACE,
                    grid.dimension, x, y, z, BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(),
                    level.getBlockEntity(pos) != null, confirmationId).allowed();
        };
        Point anchor = point(plannedGoal);
        NavigationGoal region = new NavigationGoal(anchor, tolerance,
                candidate -> goalAccess.test(vec(candidate)),
                candidate -> goalAccess.test(vec(anchor)) && (allowHybridHover && grid.hoverClear(candidate, anchor)
                        || grid.transition(candidate, anchor, StepAction.WALK)));
        return new AStarPathfinder.Search(grid, node(player.position()), node(plannedGoal), region, options, safety,
                startAirborne, allowHybridHover, preferHover);
    }

    private void holdForPlanning(SyntheticPlayer player) {
        brake(player);
        if (activeFlightProvider != null && activeFlightProvider.canHover()) {
            activeFlightProvider.tickToward(player, player.position());
        }
    }

    private static void brake(SyntheticPlayer player) {
        player.zza = 0;
        player.xxa = 0;
        player.setSprinting(false);
        player.setJumping(false);
        Vec3 velocity = player.getDeltaMovement();
        player.setDeltaMovement(0, velocity.y, 0);
    }

    private static Box bodyOf(SyntheticPlayer player) {
        AABB box = player.getBoundingBox().move(-player.getX(), -player.getY(), -player.getZ());
        return new Box(rounded(box.minX), rounded(box.minY), rounded(box.minZ),
                rounded(box.maxX), rounded(box.maxY), rounded(box.maxZ));
    }

    private static double rounded(double offset) {
        return Math.rint(offset * 1e9) / 1e9;
    }

    private static Point point(Vec3 pos) {
        return new Point(pos.x, pos.y, pos.z);
    }

    private static Vec3 vec(Point point) {
        return new Vec3(point.x(), point.y(), point.z());
    }

    private static NodePos node(Vec3 pos) {
        return new NodePos(Mth.floor(pos.x), Mth.floor(pos.y), Mth.floor(pos.z));
    }

    private boolean isGroundedTarget(ServerLevel level, Vec3 target) {
        BlockPos below = BlockPos.containing(target.x, target.y - 0.5, target.z);
        if (!level.isLoaded(below)) {
            return false;
        }
        if (!level.getBlockState(below).getCollisionShape(level, below).isEmpty()) {
            return true;
        }
        BlockPos below1 = BlockPos.containing(target.x, target.y - 1.0, target.z);
        return level.isLoaded(below1) && !level.getBlockState(below1).getCollisionShape(level, below1).isEmpty();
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
        return player.serverLevel().isLoaded(belowGoal) && player.serverLevel().getBlockState(belowGoal).getCollisionShape(player.serverLevel(), belowGoal).isEmpty();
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

    public static void triggerVerticalPillarJump(SyntheticPlayer player) {
        player.zza = 0.0f;
        player.xxa = 0.0f;
        player.setSprinting(false);
        player.setDeltaMovement(0.0, player.getDeltaMovement().y, 0.0);
        player.jumpFromGround();
        player.setJumping(false);
    }

    public static void facePoint(SyntheticPlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        dev.aurelia.action.LookMath.LookAngles angles = dev.aurelia.action.LookMath.computeAngles(
                eye.x, eye.y, eye.z, target.x, target.y, target.z
        );
        double horiz = Math.hypot(target.x - eye.x, target.z - eye.z);
        if (horiz > 0.05) {
            player.setYRot(angles.yaw());
            player.setYHeadRot(angles.yaw());
            player.setYBodyRot(angles.yaw());
        }
        player.setXRot(angles.pitch());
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
        return new MinecraftPathGrid(level, safetyGuard, dim, confirmationId, null,
                new Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3));
    }

    public static PathGrid createPathGrid(SyntheticPlayer player, SafetyGuard safetyGuard, @Nullable String confirmationId) {
        ServerLevel level = player.serverLevel();
        return new MinecraftPathGrid(level, safetyGuard, level.dimension().location().toString(),
                confirmationId, player, bodyOf(player));
    }

    /**
     * Builds a compact {@link SpatialBlockageSummary} around a target block (used on terminal
     * container inspect or blueprint placement failures).
     */
    public static SpatialBlockageSummary summarizeTargetBlockage(
            SyntheticPlayer player,
            BlockPos target,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId,
            String reason
    ) {
        ServerLevel level = player.serverLevel();
        MinecraftPathGrid grid = new MinecraftPathGrid(level, safetyGuard, level.dimension().location().toString(),
                confirmationId, player, bodyOf(player));
        return EnclosureEscapeSolver.summarizeTargetBlockage(
                grid,
                new NodePos(target.getX(), target.getY(), target.getZ()),
                grid.blockInfo(),
                reason
        );
    }

    public static boolean canLiftOneBlock(SyntheticPlayer player, SafetyGuard safetyGuard, @Nullable String confirmationId) {
        ServerLevel level = player.serverLevel();
        MinecraftPathGrid grid = new MinecraftPathGrid(level, safetyGuard, level.dimension().location().toString(),
                confirmationId, player, bodyOf(player));
        Point from = point(player.position());
        return grid.clear(from, from.atHeight(player.getBlockY() + 1.0));
    }

    /** Checks a short interaction ray without loading a chunk. The terminal block may intercept it. */
    public static boolean hasInteractionAccess(SyntheticPlayer player, Vec3 eye, Vec3 hit,
                                               BlockPos primary, @Nullable BlockPos secondary) {
        ServerLevel level = player.serverLevel();
        int minX = Mth.floor(Math.min(eye.x, hit.x)) >> 4;
        int maxX = Mth.floor(Math.max(eye.x, hit.x)) >> 4;
        int minZ = Mth.floor(Math.min(eye.z, hit.z)) >> 4;
        int maxZ = Mth.floor(Math.max(eye.z, hit.z)) >> 4;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) {
                    return false;
                }
            }
        }
        BlockHitResult result = level.clip(new ClipContext(eye, hit, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, player));
        return result.getType() == net.minecraft.world.phys.HitResult.Type.MISS
                || result.getBlockPos().equals(primary) || result.getBlockPos().equals(secondary);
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

        private final Box body;
        private final @Nullable SyntheticPlayer player;
        private final Map<NodePos, List<Box>> blockBoxes = new HashMap<>();
        private final Map<NodePos, CellType> cells = new HashMap<>();
        private final Map<NodePos, Point> standingFeet = new HashMap<>();
        private final Map<NodePos, Point> hoverFeet = new HashMap<>();
        private CollisionContext context;
        private long contextTick = Long.MIN_VALUE;

        MinecraftPathGrid(ServerLevel level, SafetyGuard safetyGuard, String dimension,
                          @Nullable String confirmationId, @Nullable SyntheticPlayer player, Box body) {
            this.level = level;
            this.safetyGuard = safetyGuard;
            this.dimension = dimension;
            this.confirmationId = confirmationId;
            this.body = body;
            this.player = player;
            this.context = player == null ? CollisionContext.empty() : CollisionContext.of(player);
            this.contextTick = level.getGameTime();
        }

        void refreshContext(SyntheticPlayer player) {
            long tick = level.getGameTime();
            if (contextTick != tick) {
                contextTick = tick;
                context = CollisionContext.of(player);
                blockBoxes.clear();
                cells.clear();
                standingFeet.clear();
                hoverFeet.clear();
            }
        }

        void invalidateShapes() {
            blockBoxes.clear();
            cells.clear();
            standingFeet.clear();
            hoverFeet.clear();
        }

        @Override
        public Point feet(NodePos node, boolean hover) {
            if (hover) {
                return hoverFeet.computeIfAbsent(node, n -> {
                    Point p = TraversalGeometry.findHoverPoint(this::collisionBoxes, body, n);
                    return p != null ? p : Point.center(n).atHeight(n.y() + 0.1);
                });
            }
            return standingFeet.computeIfAbsent(node, n -> {
                Point p = TraversalGeometry.findStandingPoint(this::collisionBoxes, body, n);
                if (p != null) {
                    return p;
                }
                // Allow standing on top of a low cable/pipe in (x, y-1, z) during an explicit JUMP_UP.
                if (cellAt(n.x(), n.y() - 1, n.z()) == CellType.SOLID) {
                    Point cableTop = TraversalGeometry.findLowObstacleTopPoint(this::collisionBoxes, body, n);
                    if (cableTop != null) {
                        return cableTop;
                    }
                }
                return Point.center(n);
            });
        }

        @Override
        public Boolean isStandingPosition(NodePos node) {
            if (player == null) {
                return null;
            }
            Point feet = feet(node, false);
            return supported(feet) && clear(feet, feet) && avoidsHazards(feet, feet, false);
        }

        @Override
        public Boolean isHoverPosition(NodePos node) {
            if (player == null) {
                return null;
            }
            Point hoverPoint = TraversalGeometry.findHoverPoint(this::collisionBoxes, body, node);
            return hoverPoint != null && avoidsHazards(hoverPoint, hoverPoint, true);
        }

        EnclosureEscapeSolver.BlockInfo blockInfo() {
            return new EnclosureEscapeSolver.BlockInfo() {
                @Override
                public String blockId(int x, int y, int z, CellType cellType) {
                    cursor.set(x, y, z);
                    if (!level.isLoaded(cursor)) {
                        return "unloaded";
                    }
                    return BuiltInRegistries.BLOCK.getKey(level.getBlockState(cursor).getBlock()).toString();
                }

                @Override
                public boolean requiresConfirmationToBreak(int x, int y, int z) {
                    cursor.set(x, y, z);
                    if (!level.isLoaded(cursor)) {
                        return true;
                    }
                    BlockState state = level.getBlockState(cursor);
                    String id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                    return !safetyGuard.evaluateBlock(
                            SafetyGuard.BlockOperation.BREAK,
                            dimension,
                            x, y, z,
                            id,
                            level.getBlockEntity(cursor) != null,
                            confirmationId
                    ).allowed();
                }
            };
        }

        @Override
        public Boolean interactionRay(double fromX, double fromY, double fromZ, double toX, double toY, double toZ,
                                      NodePos primary, NodePos secondary) {
            if (player == null) {
                return null;
            }
            return hasInteractionAccess(player, new Vec3(fromX, fromY, fromZ), new Vec3(toX, toY, toZ),
                    blockPos(primary), secondary == null ? null : blockPos(secondary));
        }

        private static BlockPos blockPos(NodePos node) {
            return new BlockPos(node.x(), node.y(), node.z());
        }

        Point destination(PathStep step) {
            return step.waypoint() != null ? step.waypoint() : feet(step.pos(), step.action() == StepAction.HOVER);
        }

        @Override
        public boolean canTraverse(NodePos from, PathStep step) {
            Point origin = feet(from, false);
            Point target = destination(step);
            if (step.doorToOpen() != null || !step.blocksToBreak().isEmpty()) {
                Map<NodePos, List<Box>> replacements = new HashMap<>();
                for (NodePos removed : step.blocksToBreak()) {
                    replacements.put(removed, List.of());
                }
                if (step.doorToOpen() != null) {
                    addDoorProjection(step.doorToOpen(), replacements);
                }
                return TraversalGeometry.step(bounds -> collisionBoxes(bounds, replacements), body, origin, target);
            }
            if (step.blockToPlace() != null) {
                // A bridge or pillar is placed below the destination body by the executor.
                return TraversalGeometry.step(this::collisionBoxes, body, origin, target);
            }
            return transition(origin, target, step.action());
        }

        private void addDoorProjection(NodePos door, Map<NodePos, List<Box>> replacements) {
            BlockPos pos = blockPos(door);
            if (!level.isLoaded(pos)) {
                return;
            }
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof DoorBlock) {
                replacements.put(door, boxesAt(door, state.setValue(DoorBlock.OPEN, true)));
                int offset = state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER ? 1 : -1;
                NodePos other = door.offset(0, offset, 0);
                BlockState otherState = level.getBlockState(blockPos(other));
                if (otherState.is(state.getBlock())) {
                    replacements.put(other, boxesAt(other, otherState.setValue(DoorBlock.OPEN, true)));
                }
            } else if (state.getBlock() instanceof FenceGateBlock) {
                replacements.put(door, boxesAt(door, state.setValue(FenceGateBlock.OPEN, true)));
            }
        }

        boolean transition(Point from, Point to, StepAction action) {
            double height = to.y() - from.y();
            return switch (action) {
                case WALK, OPEN_DOOR, BRIDGE_AND_WALK -> walkTransition(from, to, height);
                case BREAK_AND_WALK -> walkTransition(from, to, height)
                        || height > TraversalGeometry.STEP_HEIGHT && jumpTransition(from, to, height)
                        || height < 0 && typeAt(to) == CellType.WATER && clear(from, to);
                case JUMP_UP -> jumpTransition(from, to, height);
                case DROP -> (supported(to) || typeAt(to) == CellType.WATER)
                        && TraversalGeometry.step(this::collisionBoxes, body, from, to);
                case SWIM -> clear(from, to) || TraversalGeometry.step(this::collisionBoxes, body, from, to);
                case CLIMB, ENTER_PORTAL, PILLAR_UP -> clear(from, to);
                case HOVER -> hoverClear(from, to);
            };
        }

        private boolean walkTransition(Point from, Point to, double height) {
            if (Math.abs(height) < 1e-6) {
                return flatWalk(from, to) || typeAt(to) == CellType.CLIMBABLE && clear(from, to);
            }
            return height <= TraversalGeometry.STEP_HEIGHT + 1e-6 && height >= -1.25 && supported(to)
                    && avoidsHazards(from, to, false)
                    && TraversalGeometry.step(this::collisionBoxes, body, from, to);
        }

        private boolean jumpTransition(Point from, Point to, double height) {
            double horiz = Math.hypot(to.x() - from.x(), to.z() - from.z());
            if (horiz > 1.55) {
                return height <= 1.0 && height >= -0.75
                        && (supported(to) || typeAt(to) == CellType.WATER)
                        && avoidsHazards(from, to, false)
                        && TraversalGeometry.jumpOverClear(this::collisionBoxes, body, from, to);
            }
            return height <= 1.25 && (supported(to) || typeAt(to) == CellType.CLIMBABLE || typeAt(to) == CellType.WATER)
                    && avoidsHazards(from, to, false) && TraversalGeometry.step(this::collisionBoxes, body, from, to);
        }

        @Override
        public boolean canJumpOver(NodePos from, NodePos obstacle, NodePos to) {
            Point start = feet(from, false);
            Point land = feet(to, false);
            return supported(land)
                    && avoidsHazards(start, land, false)
                    && TraversalGeometry.jumpOverClear(this::collisionBoxes, body, start, land);
        }

        private CellType typeAt(Point position) {
            return cellAt(Mth.floor(position.x()), Mth.floor(position.y()), Mth.floor(position.z()));
        }

        private boolean supported(Point feet) {
            return TraversalGeometry.supportedRun(this::collisionBoxes, body, feet, feet);
        }

        boolean flatWalk(Point from, Point to) {
            return clear(from, to) && avoidsHazards(from, to, false)
                    && TraversalGeometry.supportedRun(this::collisionBoxes, body, from, to);
        }

        boolean clear(Point from, Point to) {
            return TraversalGeometry.clear(this::collisionBoxes, body, from, to);
        }

        @Override
        public boolean canWalkAroundShape(NodePos from, NodePos to) {
            CellType feet = cellAt(to.x(), to.y(), to.z());
            CellType head = cellAt(to.x(), to.y() + 1, to.z());
            return (feet == CellType.SOLID || head == CellType.SOLID || feet == CellType.TALL_SOLID)
                    && feet != CellType.DOOR_CLOSED && head != CellType.DOOR_CLOSED
                    && avoidsHazards(feet(from, false), feet(to, false), false)
                    && transition(feet(from, false), feet(to, false), StepAction.WALK);
        }

        @Override
        public boolean canHover(NodePos from, NodePos to) {
            return hoverClear(feet(from, true), feet(to, true));
        }

        boolean hoverClear(Point from, Point to) {
            return clear(from, to) && avoidsHazards(from, to, true);
        }

        boolean hoverCorridorClear(Point from, Point to) {
            return TraversalGeometry.clearCorridor(this::collisionBoxes, body, from, to,
                    TraversalGeometry.DEFAULT_CORRIDOR_SEGMENT)
                    && avoidsHazardsCorridor(from, to, true);
        }

        private boolean avoidsHazardsCorridor(Point from, Point to, boolean hover) {
            double dist = from.distance(to);
            if (dist <= TraversalGeometry.DEFAULT_CORRIDOR_SEGMENT) {
                return avoidsHazards(from, to, hover);
            }
            int segments = (int) Math.ceil(dist / TraversalGeometry.DEFAULT_CORRIDOR_SEGMENT);
            Point prev = from;
            for (int i = 1; i <= segments; i++) {
                double t = (double) i / segments;
                Point next = i == segments
                        ? to
                        : new Point(
                                from.x() + (to.x() - from.x()) * t,
                                from.y() + (to.y() - from.y()) * t,
                                from.z() + (to.z() - from.z()) * t
                        );
                if (!avoidsHazards(prev, next, hover)) {
                    return false;
                }
                prev = next;
            }
            return true;
        }

        private boolean avoidsHazards(Point from, Point to, boolean hover) {
            return TraversalGeometry.clear(bounds -> {
                List<Box> hazards = new ArrayList<>();
                for (int x = Mth.floor(bounds.minX()); x < Mth.ceil(bounds.maxX()); x++) {
                    for (int y = Mth.floor(bounds.minY()) - (hover ? 0 : 1); y < Mth.ceil(bounds.maxY()); y++) {
                        for (int z = Mth.floor(bounds.minZ()); z < Mth.ceil(bounds.maxZ()); z++) {
                            CellType type = cellAt(x, y, z);
                            if (type == CellType.HAZARD || type == CellType.PORTAL || hover && type == CellType.WATER) {
                                hazards.add(new Box(x, y, z, x + 1, y + (hover ? 1 : 1.01), z + 1));
                            }
                        }
                    }
                }
                return hazards;
            }, body, from, to);
        }

        private boolean walkingStepReady(
                PathStep step,
                Point waypoint,
                double horizDist,
                double dy,
                double passRadius,
                SyntheticPlayer player
        ) {
            if (horizDist > passRadius || Math.abs(dy) > 0.28) {
                return false;
            }
            // A SWIM step ending outside water (air above the surface or a dry bank) must not
            // advance while the companion's feet still touch water; otherwise the next HOVER step
            // or shoreline move starts submerged and fails validation. Intermediate underwater
            // SWIM waypoints remain fluid cells and advance normally.
            if (TraversalGeometry.requiresLeavingWaterBeforeAdvance(
                    step.action(), player.isInWater(), hasFluidAt(waypoint))) {
                return false;
            }
            return true;
        }

        boolean hasFluidAt(Point p) {
            BlockPos pos = BlockPos.containing(p.x(), p.y(), p.z());
            return level.isLoaded(pos) && !level.getFluidState(pos).isEmpty();
        }

        private @Nullable List<Box> collisionBoxes(Box bounds) {
            return collisionBoxes(bounds, Map.of());
        }

        private @Nullable List<Box> collisionBoxes(Box bounds, Map<NodePos, List<Box>> replacements) {
            if (bounds.minY() < level.getMinBuildHeight() - 1e-6 || bounds.maxY() > level.getMaxBuildHeight()) {
                return null;
            }
            List<Box> boxes = new ArrayList<>();
            // Read one cell beyond the swept footprint to include protruding neighbor shapes.
            for (int x = Mth.floor(bounds.minX()) - 1; x <= Mth.ceil(bounds.maxX()); x++) {
                for (int z = Mth.floor(bounds.minZ()) - 1; z <= Mth.ceil(bounds.maxZ()); z++) {
                    cursor.set(x, Mth.floor(bounds.minY()), z);
                    if (!level.isLoaded(cursor)) {
                        if (x + 1 > bounds.minX() && x < bounds.maxX()
                                && z + 1 > bounds.minZ() && z < bounds.maxZ()) {
                            return null;
                        }
                        boxes.add(new Box(x - 1, bounds.minY() - 1, z - 1,
                                x + 2, bounds.maxY() + 1, z + 2));
                        continue;
                    }
                    int minY = Math.max(level.getMinBuildHeight(), Mth.floor(bounds.minY()) - 1);
                    int maxY = Math.min(level.getMaxBuildHeight() - 1, Mth.ceil(bounds.maxY()));
                    for (int y = minY; y <= maxY; y++) {
                        NodePos node = new NodePos(x, y, z);
                        List<Box> cell = replacements.get(node);
                        boxes.addAll(cell == null ? blockBoxes.computeIfAbsent(node, this::readBoxes) : cell);
                    }
                }
            }
            return boxes;
        }

        private List<Box> readBoxes(NodePos node) {
            cursor.set(node.x(), node.y(), node.z());
            return boxesAt(node, level.getBlockState(cursor));
        }

        private List<Box> boxesAt(NodePos node, BlockState state) {
            return state.getCollisionShape(level, blockPos(node), context).toAabbs().stream()
                    .map(box -> new Box(box.minX + node.x(), box.minY + node.y(), box.minZ + node.z(),
                            box.maxX + node.x(), box.maxY + node.y(), box.maxZ + node.z()))
                    .toList();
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
            return cells.computeIfAbsent(new NodePos(x, y, z), node ->
                    classifyState(level, cursor, level.getBlockState(cursor), context));
        }

        static CellType classifyState(ServerLevel level, BlockPos pos, BlockState state, CollisionContext context) {
            boolean isPortal = state.is(Blocks.NETHER_PORTAL) || state.is(Blocks.END_PORTAL);
            boolean hazard = isHazard(state);
            boolean climbable = state.is(BlockTags.CLIMBABLE);
            boolean hasFluid = !state.getFluidState().isEmpty();
            boolean isLava = hasFluid
                    && (state.getFluidState().is(Fluids.LAVA) || state.getFluidState().is(Fluids.FLOWING_LAVA));
            Block block = state.getBlock();
            boolean isDoor = block instanceof DoorBlock;
            boolean doorOpen = isDoor && state.getValue(DoorBlock.OPEN);
            boolean doorHandOpenable = isDoor && ((DoorBlock) block).type().canOpenByHand();
            boolean isFenceGate = block instanceof FenceGateBlock;
            boolean gateOpen = isFenceGate && state.getValue(FenceGateBlock.OPEN);

            var shape = state.getCollisionShape(level, pos, context);
            // Waterlogged solid blocks (slabs, stairs, fences, trapdoors...) contain water but
            // still collide; classify them by their real shape instead of treating them as water.
            boolean isFluid = hasFluid && shape.isEmpty();
            double collisionMaxY = shape.isEmpty() ? 0 : shape.max(Direction.Axis.Y);
            if (!shape.isEmpty() && shape.min(Direction.Axis.Y) > 1e-7 && collisionMaxY <= 0.6) {
                // Suspended thin cable/pipe: allow jumping up onto/over it instead of breaking it.
                collisionMaxY = 1.0;
            } else if (block instanceof net.minecraft.world.level.block.StairBlock
                    && state.getValue(net.minecraft.world.level.block.StairBlock.HALF)
                    == net.minecraft.world.level.block.state.properties.Half.BOTTOM) {
                collisionMaxY = 0.5;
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
            // Never casually break functional machines/cables/pipes with BlockEntities unless explicitly confirmed
            if (confirmationId == null && level.getBlockEntity(cursor) != null) {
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

    public record TickOutcome(
            Status status,
            @Nullable String errorCode,
            @Nullable String message,
            @Nullable SpatialBlockageSummary blockage
    ) {
        public TickOutcome(Status status, @Nullable String errorCode, @Nullable String message) {
            this(status, errorCode, message, null);
        }

        public static TickOutcome moving() {
            return new TickOutcome(Status.MOVING, null, null, null);
        }

        public static TickOutcome arrived() {
            return new TickOutcome(Status.ARRIVED, null, null, null);
        }

        public static TickOutcome failed(String code, String message) {
            return new TickOutcome(Status.FAILED, code, message, null);
        }

        public static TickOutcome failed(String code, String message, @Nullable SpatialBlockageSummary blockage) {
            return new TickOutcome(Status.FAILED, code, message, blockage);
        }

        public enum Status {
            MOVING,
            ARRIVED,
            FAILED
        }
    }
}

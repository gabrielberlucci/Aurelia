package dev.aurelia.action;

import dev.aurelia.locomotion.FlightMode;
import dev.aurelia.locomotion.LocomotionController;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Executes {@code POST /action/move} using {@link LocomotionController}, supporting walking,
 * sprinting, swimming, climbing, vehicle steering, destructive pathfinding, and flight.
 */
public final class MoveAction implements CompanionAction {

    private final String id;
    private final Vec3 target;
    private final double tolerance;
    private final boolean destructive;
    private final FlightMode flightMode;
    private final boolean sprint;
    @Nullable
    private final String confirmationId;

    private boolean initialized = false;
    private String currentStatus = "moving";
    private boolean stuck = false;
    @Nullable
    private String lastErrorCode;
    @Nullable
    private String lastErrorReason;

    public MoveAction(
            String id,
            Vec3 target,
            double tolerance,
            boolean destructive,
            boolean allowFlight,
            boolean sprint,
            @Nullable String confirmationId
    ) {
        this(id, target, tolerance, destructive,
                allowFlight ? FlightMode.AUTO : FlightMode.GROUND_ONLY, sprint, confirmationId);
    }

    public MoveAction(
            String id,
            Vec3 target,
            double tolerance,
            boolean destructive,
            FlightMode flightMode,
            boolean sprint,
            @Nullable String confirmationId
    ) {
        this.id = id;
        this.target = target;
        this.tolerance = Math.max(0.5, tolerance);
        this.destructive = destructive;
        this.flightMode = flightMode != null ? flightMode : FlightMode.AUTO;
        this.sprint = sprint;
        this.confirmationId = confirmationId;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "move";
    }

    @Override
    public String statusLabel() {
        return currentStatus;
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        if (!initialized) {
            ctx.locomotion().setTarget(target, tolerance, destructive, flightMode, sprint, confirmationId);
            initialized = true;
        }

        LocomotionController.TickOutcome outcome = ctx.locomotion().tick(ctx.companion());
        if (ctx.locomotion().isFlying()) {
            currentStatus = "flying";
        } else if (ctx.companion().isPassenger()) {
            currentStatus = "riding";
        } else {
            currentStatus = "moving";
        }

        double distRemaining = round2(ctx.locomotion().distanceToGoal(ctx.companion()));
        // Routine internal replans remain silent; live replan counters are exposed via progress(ctx).
        ctx.locomotion().consumeReplanEvent();

        return switch (outcome.status()) {
            case MOVING -> ActionTickResult.running();
            case ARRIVED -> {
                stuck = false;
                lastErrorCode = null;
                lastErrorReason = null;
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
                details.put("flight_provider", ctx.locomotion().activeFlightProviderId());
                details.put("flight_mode", flightMode.wireName());
                details.put("riding_vehicle", ctx.companion().isPassenger());
                yield ActionTickResult.completed(details);
            }
            case FAILED -> {
                stuck = true;
                String code = outcome.errorCode() != null ? outcome.errorCode() : "move_failed";
                String reason = outcome.message() != null ? outcome.message() : "Failed to move to target";
                lastErrorCode = code;
                lastErrorReason = reason;
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
                if (distRemaining >= 0.0) {
                    details.put("distance_remaining", distRemaining);
                }
                details.put("replans", ctx.locomotion().replans());
                details.put("flight_provider", ctx.locomotion().activeFlightProviderId());
                details.put("flight_mode", flightMode.wireName());
                details.put("will_retry", false);
                if ("player_placed_block".equals(code) || "functional_block".equals(code)) {
                    details.put("requires_confirmation", true);
                }
                if (outcome.blockage() != null) {
                    details.put("blockage", outcome.blockage().toMap());
                }
                ctx.emitStuck(code, reason, details);
                yield ActionTickResult.failed(code, reason, details);
            }
        };
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> map = new LinkedHashMap<>();
        double distRemaining = ctx.locomotion().distanceToGoal(ctx.companion());
        if (distRemaining >= 0.0) {
            map.put("distance_remaining", round2(distRemaining));
        }
        map.put("step_index", ctx.locomotion().stepIndex());
        map.put("path_length", ctx.locomotion().pathLength());
        map.put("replans", ctx.locomotion().replans());
        map.put("stuck", stuck);
        map.put("flight_mode", flightMode.wireName());
        if (ctx.locomotion().activeFlightProviderId() != null) {
            map.put("flight_provider", ctx.locomotion().activeFlightProviderId());
        }
        if (ctx.locomotion().lastReplanCode() != null) {
            map.put("last_replan_code", ctx.locomotion().lastReplanCode());
        }
        if (stuck && lastErrorCode != null) {
            map.put("last_error_code", lastErrorCode);
        }
        if (stuck && lastErrorReason != null) {
            map.put("last_error_reason", lastErrorReason);
        }
        return map;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
        map.put("tolerance", tolerance);
        map.put("destructive", destructive);
        map.put("allow_flight", flightMode.allowsFlight());
        map.put("flight_mode", flightMode.wireName());
        map.put("sprint", sprint);
        return map;
    }
}

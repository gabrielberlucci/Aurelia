package dev.aurelia.action;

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
    private final boolean allowFlight;
    private final boolean sprint;
    @Nullable
    private final String confirmationId;

    private boolean initialized = false;
    private String currentStatus = "moving";

    public MoveAction(
            String id,
            Vec3 target,
            double tolerance,
            boolean destructive,
            boolean allowFlight,
            boolean sprint,
            @Nullable String confirmationId
    ) {
        this.id = id;
        this.target = target;
        this.tolerance = Math.max(0.5, tolerance);
        this.destructive = destructive;
        this.allowFlight = allowFlight;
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
            ctx.locomotion().setTarget(target, tolerance, destructive, allowFlight, sprint, confirmationId);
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

        return switch (outcome.status()) {
            case MOVING -> ActionTickResult.running();
            case ARRIVED -> {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
                details.put("flight_provider", ctx.locomotion().activeFlightProviderId());
                details.put("riding_vehicle", ctx.companion().isPassenger());
                yield ActionTickResult.completed(details);
            }
            case FAILED -> {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
                if ("player_placed_block".equals(outcome.errorCode()) || "functional_block".equals(outcome.errorCode())) {
                    details.put("requires_confirmation", true);
                }
                yield ActionTickResult.failed(
                        outcome.errorCode() != null ? outcome.errorCode() : "move_failed",
                        outcome.message() != null ? outcome.message() : "Failed to move to target",
                        details
                );
            }
        };
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("target", Map.of("x", target.x, "y", target.y, "z", target.z));
        map.put("tolerance", tolerance);
        map.put("destructive", destructive);
        map.put("allow_flight", allowFlight);
        map.put("sprint", sprint);
        return map;
    }
}

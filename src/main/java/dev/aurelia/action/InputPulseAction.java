package dev.aurelia.action;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 20 TPS {@code POST /action/input} bounded motor pulse action (jump, sneak/crouch, sprint,
 * and optional bounded forward/strafe stride). Fires real server-side {@code jumpFromGround()}
 * so modded blocks such as Elevators and Travel Anchors react via {@code LivingJumpEvent},
 * and unconditionally resets all input flags on completion, cancel, and combat pause.
 */
public final class InputPulseAction implements CompanionAction {

    private final String id;
    private final InputPulseSpec spec;
    private int ticksExecuted = 0;
    @Nullable
    private Vec3 startPos;

    public InputPulseAction(String id, InputPulseSpec spec) {
        this.id = id;
        this.spec = spec;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "input";
    }

    @Override
    public String statusLabel() {
        return "controlling";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();
        if (startPos == null) {
            startPos = companion.position();
        }

        if (spec.sneak()) {
            companion.setShiftKeyDown(true);
            companion.setPose(Pose.CROUCHING);
        } else {
            companion.setShiftKeyDown(false);
        }

        companion.setSprinting(spec.sprint());

        if (spec.jump()) {
            companion.setJumping(true);
            if (companion.onGround()) {
                companion.jumpFromGround();
            } else if (companion.isInWater()) {
                Vec3 vel = companion.getDeltaMovement();
                companion.setDeltaMovement(vel.x, Math.max(vel.y, 0.08), vel.z);
                companion.hasImpulse = true;
            }
        } else {
            companion.setJumping(false);
        }

        if (spec.hasHorizontalMotion()) {
            InputPulseSpec.MotionXZ mv = InputPulseSpec.horizontalVelocity(
                    companion.getYRot(),
                    spec.forward(),
                    spec.strafe(),
                    spec.sneak(),
                    spec.sprint()
            );
            Vec3 current = companion.getDeltaMovement();
            companion.setDeltaMovement(mv.x(), current.y, mv.z());
            companion.hasImpulse = true;
        }

        ticksExecuted++;
        if (ticksExecuted < spec.durationTicks()) {
            return ActionTickResult.running();
        }

        resetInputs(companion);

        Vec3 endPos = companion.position();
        double deltaY = endPos.y - startPos.y;
        double movedDistance = endPos.distanceTo(startPos);
        boolean teleported = InputPulseSpec.isTeleported(movedDistance, deltaY);

        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("jump", spec.jump());
        inputs.put("sneak", spec.sneak());
        inputs.put("sprint", spec.sprint());
        inputs.put("forward", spec.forward());
        inputs.put("strafe", spec.strafe());

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ticks_executed", ticksExecuted);
        details.put("inputs", inputs);
        details.put("start_position", vecMap(startPos));
        details.put("end_position", vecMap(endPos));
        details.put("delta_y", round2(deltaY));
        details.put("moved_distance", round2(movedDistance));
        details.put("teleported", teleported);
        return ActionTickResult.completed(details);
    }

    @Override
    public void onCancel(ActionContext ctx) {
        resetInputs(ctx.companion());
        ctx.locomotion().stop(ctx.companion());
    }

    @Override
    public void onCombatPause(ActionContext ctx) {
        resetInputs(ctx.companion());
        ctx.locomotion().stop(ctx.companion());
    }

    private static void resetInputs(SyntheticPlayer companion) {
        companion.setJumping(false);
        companion.setShiftKeyDown(false);
        companion.setSprinting(false);
        companion.zza = 0.0F;
        companion.xxa = 0.0F;
        if (companion.getPose() == Pose.CROUCHING) {
            companion.setPose(Pose.STANDING);
        }
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jump", spec.jump());
        out.put("sneak", spec.sneak());
        out.put("sprint", spec.sprint());
        out.put("forward", spec.forward());
        out.put("strafe", spec.strafe());
        out.put("duration_ticks", spec.durationTicks());
        return out;
    }

    @Override
    public Map<String, Object> progress(ActionContext ctx) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ticks_executed", ticksExecuted);
        out.put("duration_ticks", spec.durationTicks());
        return out;
    }

    private static Map<String, Object> vecMap(Vec3 vec) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("x", round2(vec.x));
        out.put("y", round2(vec.y));
        out.put("z", round2(vec.z));
        return out;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}

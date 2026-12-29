package dev.aurelia.mixin.compat;

import dev.aurelia.client.GhostPreviewRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Optional Jade compatibility mixin (only applied when Jade is loaded).
 *
 * <p>Jade's {@code RayTracing.rayTrace} returns {@code null} when its world raycast misses,
 * and {@code WailaTickHandler} returns before invoking any {@code addRayTraceCallback} hooks
 * when the target is {@code null}. That made {@code AureliaJadePlugin} inject the ghost block
 * tooltip only when a real world block happened to sit behind the ghost (e.g. the floor layer
 * resting on terrain), while ghost blocks floating in air got no Jade tooltip at all.
 *
 * <p>When Jade has no world target and the crosshair is on an active ghost block, synthesize a
 * block hit at the ghost position so Jade runs its normal accessor/tooltip pipeline and our
 * {@code rayTraceCallback} can swap in the ghost {@code BlockAccessor}.
 */
@Mixin(targets = "snownee.jade.overlay.RayTracing")
public abstract class JadeRayTracingMixin {

    @Inject(method = "rayTrace", at = @At("RETURN"), cancellable = true)
    private void aurelia$injectGhostPreviewTarget(
            Entity entity,
            double blockReach,
            double entityReach,
            CallbackInfoReturnable<HitResult> cir
    ) {
        if (cir.getReturnValue() != null) {
            return;
        }
        if (!GhostPreviewRenderer.shouldExposeJadeGhostTarget()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null) {
            return;
        }
        GhostPreviewRenderer.InspectedGhostBlock hit = GhostPreviewRenderer.raycastTarget(
                mc, GhostPreviewRenderer.resolveInspectorMaxDistance()
        );
        if (hit == null || hit.resolvedState() == null) {
            return;
        }
        Vec3 eye = mc.player.getEyePosition();
        Vec3 center = Vec3.atCenterOf(hit.worldPos());
        Direction side = Direction.getNearest(eye.x - center.x, eye.y - center.y, eye.z - center.z);
        cir.setReturnValue(new BlockHitResult(center, side, hit.worldPos(), false));
    }
}

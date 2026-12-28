package dev.aurelia.client.compat;

import dev.aurelia.AureliaMod;
import dev.aurelia.builder.GhostPreviewSupport;
import dev.aurelia.client.GhostPreviewRenderer;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.GhostPreviewPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import snownee.jade.api.Accessor;
import snownee.jade.api.BlockAccessor;
import snownee.jade.api.IWailaClientRegistration;
import snownee.jade.api.IWailaPlugin;
import snownee.jade.api.WailaPlugin;
import snownee.jade.api.ui.IBoxElement;

/**
 * Strictly isolated optional Jade (1.21.1 NeoForge) client plugin for Aurelia's Ghost Preview.
 *
 * <p>Auto-discovered by Jade via {@link WailaPlugin} only when Jade is installed. Never reference
 * this class or any {@code snownee.jade.*} type from non-compat classes so vanilla clients and
 * dedicated servers without Jade never hit {@link NoClassDefFoundError}.
 *
 * <p>Client-only types ({@link Minecraft}, {@link GhostPreviewRenderer}) are accessed strictly
 * inside {@link #registerClient(IWailaClientRegistration)} callbacks so instantiation on a
 * dedicated server with Jade installed stays safe.
 */
@WailaPlugin
public final class AureliaJadePlugin implements IWailaPlugin {

    private static final int MAX_PROPS_CHARS = 48;
    private static final ResourceLocation LINE_PROPS = ResourceLocation.fromNamespaceAndPath(
            AureliaMod.MOD_ID, "blueprint_props"
    );
    private static final ResourceLocation LINE_STATUS = ResourceLocation.fromNamespaceAndPath(
            AureliaMod.MOD_ID, "blueprint_status"
    );

    private static volatile Object lastInjectedHit;

    @Override
    public void registerClient(IWailaClientRegistration registration) {
        registration.addRayTraceCallback((hitResult, accessor, originalAccessor) -> {
            try {
                lastInjectedHit = null;
                if (!GhostPreviewRenderer.isPreviewActive()) {
                    return accessor;
                }
                if (!shouldInject()) {
                    return accessor;
                }
                Minecraft mc = Minecraft.getInstance();
                if (mc == null || mc.level == null || mc.player == null) {
                    return accessor;
                }
                GhostPreviewRenderer.InspectedGhostBlock hit = GhostPreviewRenderer.raycastTarget(
                        mc, resolveMaxDistance()
                );
                if (hit == null || hit.resolvedState() == null) {
                    return accessor;
                }
                BlockPos pos = hit.worldPos();
                Vec3 eye = mc.player.getEyePosition();
                Vec3 center = Vec3.atCenterOf(pos);
                Direction side = Direction.getNearest(eye.x - center.x, eye.y - center.y, eye.z - center.z);
                BlockHitResult syntheticHit = new BlockHitResult(center, side, pos, false);

                BlockAccessor synthetic = registration.blockAccessor()
                        .level(mc.level)
                        .player(mc.player)
                        .serverConnected(false)
                        .showDetails(accessor != null && accessor.showDetails())
                        .hit(syntheticHit)
                        .blockState(hit.resolvedState())
                        .build();

                lastInjectedHit = hit;
                return synthetic;
            } catch (Throwable ignored) {
                lastInjectedHit = null;
                return accessor;
            }
        });

        registration.addTooltipCollectedCallback((IBoxElement box, Accessor<?> accessor) -> {
            try {
                if (box == null || !(accessor instanceof BlockAccessor blockAccessor)) {
                    return;
                }
                Object rawHit = lastInjectedHit;
                if (!(rawHit instanceof GhostPreviewRenderer.InspectedGhostBlock hit)) {
                    return;
                }
                if (!GhostPreviewRenderer.isPreviewActive() || !shouldInject()) {
                    return;
                }
                if (!blockAccessor.getPosition().equals(hit.worldPos())) {
                    return;
                }
                if (hit.resolvedState() != null && !blockAccessor.getBlockState().equals(hit.resolvedState())) {
                    return;
                }

                GhostPreviewSupport.FormattedBlockInfo info = GhostPreviewSupport.formatCanonicalState(
                        hit.canonicalState(), MAX_PROPS_CHARS
                );
                if (!info.propertiesSummary().isEmpty()) {
                    box.getTooltip().add(
                            Component.literal(info.propertiesSummary()).withStyle(ChatFormatting.GRAY),
                            LINE_PROPS
                    );
                }

                boolean isObstruction = hit.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION;
                String relSuffix = "  Rel (" + hit.relX() + ", " + hit.relY() + ", " + hit.relZ() + ")";
                Component statusLine;
                if (isObstruction) {
                    Minecraft mc = Minecraft.getInstance();
                    String foundName = (mc != null && mc.level != null)
                            ? mc.level.getBlockState(hit.worldPos()).getBlock().getName().getString()
                            : "unknown";
                    statusLine = Component.literal("Blueprint: Obstruction (found: " + foundName + ")" + relSuffix)
                            .withStyle(ChatFormatting.GOLD);
                } else {
                    statusLine = Component.literal("Blueprint: Pending" + relSuffix)
                            .withStyle(ChatFormatting.AQUA);
                }
                box.getTooltip().add(statusLine, LINE_STATUS);
            } catch (Throwable ignored) {
                // Keep Jade tooltip rendering safe if any modded block/state misbehaves
            }
        });
    }

    private static boolean shouldInject() {
        return GhostPreviewSupport.shouldInjectJadeTooltip(
                isInspectorEnabled(),
                resolveInspectorMode(),
                true
        );
    }

    private static boolean isInspectorEnabled() {
        try {
            return Boolean.TRUE.equals(AureliaClientConfig.SHOW_GHOST_PREVIEW_INSPECTOR.get());
        } catch (IllegalStateException e) {
            return true;
        }
    }

    private static GhostPreviewSupport.InspectorMode resolveInspectorMode() {
        try {
            return GhostPreviewSupport.InspectorMode.parse(AureliaClientConfig.GHOST_PREVIEW_INSPECTOR_MODE.get());
        } catch (IllegalStateException e) {
            return GhostPreviewSupport.InspectorMode.AUTO;
        }
    }

    private static double resolveMaxDistance() {
        try {
            return Math.clamp(AureliaClientConfig.GHOST_PREVIEW_INSPECTOR_MAX_DISTANCE.get(), 4.0, 64.0);
        } catch (IllegalStateException e) {
            return 24.0;
        }
    }
}

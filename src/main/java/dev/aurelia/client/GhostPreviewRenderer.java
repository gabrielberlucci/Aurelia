package dev.aurelia.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.GhostPreviewPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Strictly {@code Dist.CLIENT} 3D Ghost Preview renderer listening to {@link RenderLevelStageEvent}.
 * Renders a bounding-box outline plus translucent tinted boxes (cyan/blue for pending placement,
 * amber/red for obstructing mismatches) while skipping already-placed blocks.
 */
public final class GhostPreviewRenderer {

    private static final double MAX_RENDER_DISTANCE = 64.0;
    private static final double MAX_RENDER_DISTANCE_SQ = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;

    private static volatile ActivePreview activePreview;

    private GhostPreviewRenderer() {
    }

    public static void handlePayload(GhostPreviewPayload payload) {
        if (payload == null) {
            return;
        }
        String action = payload.action();
        if (GhostPreviewPayload.ACTION_CLEAR.equals(action)) {
            ActivePreview current = activePreview;
            if (current == null || payload.previewId().isEmpty() || current.previewId.equals(payload.previewId())) {
                activePreview = null;
            }
            return;
        }

        List<GhostPreviewPayload.BlockEntry> entries = GhostPreviewPayload.decompressEntries(payload.gzippedBlocksJson());

        if (GhostPreviewPayload.ACTION_SHOW.equals(action)) {
            ActivePreview current = activePreview;
            if (payload.chunkIndex() == 0 || current == null || !current.previewId.equals(payload.previewId())) {
                current = new ActivePreview(
                        payload.previewId(),
                        payload.dimension(),
                        payload.originX(),
                        payload.originY(),
                        payload.originZ(),
                        payload.sizeX(),
                        payload.sizeY(),
                        payload.sizeZ()
                );
                activePreview = current;
            }
            for (GhostPreviewPayload.BlockEntry entry : entries) {
                if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                    current.blocks.remove(packRel(entry.relX(), entry.relY(), entry.relZ()));
                } else {
                    current.blocks.put(packRel(entry.relX(), entry.relY(), entry.relZ()), entry);
                }
            }
        } else if (GhostPreviewPayload.ACTION_UPDATE_PLACED.equals(action)) {
            ActivePreview current = activePreview;
            if (current != null && (payload.previewId().isEmpty() || current.previewId.equals(payload.previewId()))) {
                for (GhostPreviewPayload.BlockEntry entry : entries) {
                    long key = packRel(entry.relX(), entry.relY(), entry.relZ());
                    if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                        current.blocks.remove(key);
                    } else {
                        current.blocks.put(key, entry);
                    }
                }
            }
        }
    }

    public static void clear() {
        activePreview = null;
    }

    public static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        if (!isEnabled()) {
            return;
        }
        ActivePreview preview = activePreview;
        if (preview == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null) {
            return;
        }
        String playerDim = mc.level.dimension().location().toString();
        if (!preview.dimension.isEmpty() && !preview.dimension.equals(playerDim)) {
            return;
        }

        Vec3 cam = event.getCamera().getPosition();
        double centerX = preview.originX + preview.sizeX * 0.5;
        double centerY = preview.originY + preview.sizeY * 0.5;
        double centerZ = preview.originZ + preview.sizeZ * 0.5;
        double boundRadius = Math.max(preview.sizeX, Math.max(preview.sizeY, preview.sizeZ)) * 0.5 + MAX_RENDER_DISTANCE;
        if (cam.distanceToSqr(centerX, centerY, centerZ) > boundRadius * boundRadius) {
            return;
        }

        float opacity = resolveOpacity();
        int maxBlocks = resolveMaxBlocks();

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);

        // 1. Translucent filled ghost cubes
        VertexConsumer fillConsumer = bufferSource.getBuffer(RenderType.debugFilledBox());
        int rendered = 0;
        for (GhostPreviewPayload.BlockEntry entry : preview.blocks.values()) {
            if (rendered >= maxBlocks) {
                break;
            }
            if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                continue;
            }
            double bx = preview.originX + entry.relX();
            double by = preview.originY + entry.relY();
            double bz = preview.originZ + entry.relZ();
            if (cam.distanceToSqr(bx + 0.5, by + 0.5, bz + 0.5) > MAX_RENDER_DISTANCE_SQ) {
                continue;
            }
            if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                // Amber/red tint for obstructing mismatched blocks
                LevelRenderer.addChainedFilledBoxVertices(
                        poseStack, fillConsumer,
                        bx + 0.02, by + 0.02, bz + 0.02,
                        bx + 0.98, by + 0.98, bz + 0.98,
                        0.95f, 0.30f, 0.15f, Math.min(0.85f, opacity * 1.15f)
                );
            } else {
                // Cyan/blue tint for pending placement blocks
                LevelRenderer.addChainedFilledBoxVertices(
                        poseStack, fillConsumer,
                        bx + 0.02, by + 0.02, bz + 0.02,
                        bx + 0.98, by + 0.98, bz + 0.98,
                        0.20f, 0.78f, 0.98f, opacity
                );
            }
            rendered++;
        }

        // 2. Bounding box outline + subtle wireframe outlines on close blocks
        VertexConsumer lineConsumer = bufferSource.getBuffer(RenderType.lines());
        if (preview.sizeX > 0 && preview.sizeY > 0 && preview.sizeZ > 0) {
            LevelRenderer.renderLineBox(
                    poseStack, lineConsumer,
                    preview.originX, preview.originY, preview.originZ,
                    preview.originX + preview.sizeX, preview.originY + preview.sizeY, preview.originZ + preview.sizeZ,
                    0.35f, 0.90f, 1.0f, 0.85f
            );
        }

        int outlined = 0;
        for (GhostPreviewPayload.BlockEntry entry : preview.blocks.values()) {
            if (outlined >= Math.min(maxBlocks, 400)) {
                break;
            }
            if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                continue;
            }
            double bx = preview.originX + entry.relX();
            double by = preview.originY + entry.relY();
            double bz = preview.originZ + entry.relZ();
            if (cam.distanceToSqr(bx + 0.5, by + 0.5, bz + 0.5) > 28.0 * 28.0) {
                continue;
            }
            if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                LevelRenderer.renderLineBox(
                        poseStack, lineConsumer,
                        bx + 0.01, by + 0.01, bz + 0.01,
                        bx + 0.99, by + 0.99, bz + 0.99,
                        1.0f, 0.45f, 0.15f, 0.9f
                );
            } else {
                LevelRenderer.renderLineBox(
                        poseStack, lineConsumer,
                        bx + 0.01, by + 0.01, bz + 0.01,
                        bx + 0.99, by + 0.99, bz + 0.99,
                        0.30f, 0.85f, 1.0f, 0.55f
                );
            }
            outlined++;
        }

        poseStack.popPose();
        bufferSource.endBatch(RenderType.debugFilledBox());
        bufferSource.endBatch(RenderType.lines());
    }

    private static long packRel(int x, int y, int z) {
        return (((long) x & 0x1FFFFF) << 42) | (((long) y & 0x1FFFFF) << 21) | ((long) z & 0x1FFFFF);
    }

    private static boolean isEnabled() {
        try {
            return Boolean.TRUE.equals(AureliaClientConfig.SHOW_GHOST_PREVIEW.get());
        } catch (IllegalStateException e) {
            return true;
        }
    }

    private static float resolveOpacity() {
        try {
            return (float) Math.clamp(AureliaClientConfig.GHOST_PREVIEW_OPACITY.get(), 0.1, 0.9);
        } catch (IllegalStateException e) {
            return 0.35f;
        }
    }

    private static int resolveMaxBlocks() {
        try {
            return Math.clamp(AureliaClientConfig.GHOST_PREVIEW_MAX_RENDER_BLOCKS.get(), 100, 8000);
        } catch (IllegalStateException e) {
            return 1500;
        }
    }

    private static final class ActivePreview {
        final String previewId;
        final String dimension;
        final int originX;
        final int originY;
        final int originZ;
        final int sizeX;
        final int sizeY;
        final int sizeZ;
        final Map<Long, GhostPreviewPayload.BlockEntry> blocks = new ConcurrentHashMap<>();

        ActivePreview(String previewId, String dimension, int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ) {
            this.previewId = previewId;
            this.dimension = dimension;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
        }
    }
}

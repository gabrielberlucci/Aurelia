package dev.aurelia.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.aurelia.builder.BlockStateResolver;
import dev.aurelia.builder.BlockStateTransform;
import dev.aurelia.builder.GhostPreviewSupport;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.GhostPreviewPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FastColor;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Strictly {@code Dist.CLIENT} 3D Ghost Preview renderer listening to {@link RenderLevelStageEvent}.
 * Renders real semi-transparent vanilla/modded block models via {@link ModelBlockRenderer} and
 * {@link GhostPreviewVirtualLevel} (with face culling and full-bright lighting), falling back
 * cleanly to tinted boxes + wireframes for non-MODEL shapes, unloaded blocks, or failing models.
 */
public final class GhostPreviewRenderer {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-ghost-preview");
    private static final double MAX_RENDER_DISTANCE = 64.0;
    private static final double MAX_RENDER_DISTANCE_SQ = MAX_RENDER_DISTANCE * MAX_RENDER_DISTANCE;
    private static final float BLOCK_INSET_SCALE = 0.998f;
    private static final int MAX_OUTLINED_FALLBACK_BLOCKS = 400;
    private static final int MAX_OUTLINED_OBSTRUCTIONS = 400;
    private static final int MAX_FAILING_MODEL_TRACK = 256;

    private static volatile ActivePreview activePreview;
    private static volatile GhostPreviewSupport.LayerFilter layerFilter = GhostPreviewSupport.LayerFilter.ALL;
    private static volatile GhostPreviewSupport.RenderMode activeRenderMode = GhostPreviewSupport.RenderMode.MODELS;
    private static volatile InspectedGhostBlock lastInspectedTarget;
    private static final Set<String> failingModelBlockIds = ConcurrentHashMap.newKeySet();

    private GhostPreviewRenderer() {
    }

    public record InspectedGhostBlock(
            int relX,
            int relY,
            int relZ,
            BlockPos worldPos,
            int stateFlags,
            String canonicalState,
            @Nullable BlockState resolvedState
    ) {
    }

    public static void handlePayload(GhostPreviewPayload payload) {
        if (payload == null) {
            return;
        }
        String action = payload.action();
        if (GhostPreviewPayload.ACTION_CLEAR.equals(action)) {
            ActivePreview current = activePreview;
            if (current == null || payload.previewId().isEmpty() || current.previewId.equals(payload.previewId())) {
                clear();
            }
            return;
        }

        if (GhostPreviewPayload.ACTION_VIEW_OPTIONS.equals(action)) {
            handleViewOptions(GhostPreviewPayload.decompressViewOptions(payload.gzippedBlocksJson()));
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
                layerFilter = GhostPreviewSupport.LayerFilter.ALL;
                activeRenderMode = resolveConfiguredRenderMode();
                lastInspectedTarget = null;
            }
            for (GhostPreviewPayload.BlockEntry entry : entries) {
                long key = packRel(entry.relX(), entry.relY(), entry.relZ());
                if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                    current.blocks.remove(key);
                } else {
                    String canonical = entry.canonicalState() == null ? "" : entry.canonicalState();
                    BlockState resolved = canonical.isEmpty() ? null : BlockStateResolver.resolve(canonical);
                    current.blocks.put(key, new ResolvedEntry(entry, resolved, canonical));
                }
            }
            current.visibleMapDirty = true;
        } else if (GhostPreviewPayload.ACTION_UPDATE_PLACED.equals(action)) {
            ActivePreview current = activePreview;
            if (current != null && (payload.previewId().isEmpty() || current.previewId.equals(payload.previewId()))) {
                for (GhostPreviewPayload.BlockEntry entry : entries) {
                    long key = packRel(entry.relX(), entry.relY(), entry.relZ());
                    if (entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                        current.blocks.remove(key);
                    } else {
                        ResolvedEntry existing = current.blocks.get(key);
                        String incoming = entry.canonicalState();
                        if (existing != null && (incoming == null || incoming.isBlank())) {
                            // Preserve resolved BlockState when UPDATE_PLACED sends legacy 4-tuple rows
                            GhostPreviewPayload.BlockEntry merged = new GhostPreviewPayload.BlockEntry(
                                    entry.relX(), entry.relY(), entry.relZ(), entry.stateFlags(), existing.canonicalState
                            );
                            current.blocks.put(key, new ResolvedEntry(merged, existing.resolvedState, existing.canonicalState));
                        } else {
                            String canonical = incoming == null ? "" : incoming;
                            BlockState resolved = canonical.isEmpty() ? null : BlockStateResolver.resolve(canonical);
                            current.blocks.put(key, new ResolvedEntry(entry, resolved, canonical));
                        }
                    }
                }
                current.visibleMapDirty = true;
            }
        }
    }

    private static void handleViewOptions(GhostPreviewSupport.ViewOptions opts) {
        ActivePreview preview = activePreview;
        if (preview == null || opts == null) {
            return;
        }
        int sizeY = preview.sizeY;
        boolean layerChanged = false;
        boolean modeChanged = false;

        if (opts.layerMode() != null) {
            GhostPreviewSupport.LayerMode newMode = GhostPreviewSupport.LayerMode.parse(opts.layerMode());
            layerFilter = layerFilter.withMode(newMode, opts.layerY(), sizeY);
            layerChanged = true;
        } else if (opts.layerDelta() != null && opts.layerDelta() != 0) {
            layerFilter = opts.layerDelta() > 0 ? layerFilter.stepUp(sizeY) : layerFilter.stepDown(sizeY);
            layerChanged = true;
        } else if (opts.layerY() != null) {
            GhostPreviewSupport.LayerMode mode = layerFilter.mode() == GhostPreviewSupport.LayerMode.ALL
                    ? GhostPreviewSupport.LayerMode.SINGLE
                    : layerFilter.mode();
            layerFilter = layerFilter.withMode(mode, opts.layerY(), sizeY);
            layerChanged = true;
        }

        if (opts.renderMode() != null) {
            activeRenderMode = GhostPreviewSupport.RenderMode.parse(opts.renderMode());
            modeChanged = true;
        }

        if (layerChanged) {
            preview.visibleMapDirty = true;
            lastInspectedTarget = null;
            sendActionBar(Component.translatable("aurelia.ghost.layer_changed", layerFilter.formatLabel(sizeY)));
        }
        if (modeChanged) {
            sendActionBar(Component.translatable("aurelia.ghost.mode_changed", activeRenderMode.wireName()));
        }
    }

    public static void clear() {
        activePreview = null;
        layerFilter = GhostPreviewSupport.LayerFilter.ALL;
        lastInspectedTarget = null;
        failingModelBlockIds.clear();
    }

    public static boolean isPreviewActive() {
        return activePreview != null && isEnabled();
    }

    public static GhostPreviewSupport.LayerFilter currentLayerFilter() {
        return layerFilter;
    }

    public static GhostPreviewSupport.RenderMode currentRenderMode() {
        return activeRenderMode;
    }

    public static int activeSizeY() {
        ActivePreview preview = activePreview;
        return preview == null ? 0 : preview.sizeY;
    }

    public static void cycleLayerMode() {
        ActivePreview preview = activePreview;
        if (preview == null) {
            sendActionBar(Component.translatable("aurelia.ghost.no_preview"));
            return;
        }
        GhostPreviewSupport.LayerMode next = layerFilter.mode().next();
        layerFilter = layerFilter.withMode(next, null, preview.sizeY);
        preview.visibleMapDirty = true;
        lastInspectedTarget = null;
        sendActionBar(Component.translatable("aurelia.ghost.layer_changed", layerFilter.formatLabel(preview.sizeY)));
    }

    public static void stepLayerUp() {
        ActivePreview preview = activePreview;
        if (preview == null) {
            sendActionBar(Component.translatable("aurelia.ghost.no_preview"));
            return;
        }
        layerFilter = layerFilter.stepUp(preview.sizeY);
        preview.visibleMapDirty = true;
        lastInspectedTarget = null;
        sendActionBar(Component.translatable("aurelia.ghost.layer_changed", layerFilter.formatLabel(preview.sizeY)));
    }

    public static void stepLayerDown() {
        ActivePreview preview = activePreview;
        if (preview == null) {
            sendActionBar(Component.translatable("aurelia.ghost.no_preview"));
            return;
        }
        layerFilter = layerFilter.stepDown(preview.sizeY);
        preview.visibleMapDirty = true;
        lastInspectedTarget = null;
        sendActionBar(Component.translatable("aurelia.ghost.layer_changed", layerFilter.formatLabel(preview.sizeY)));
    }

    public static void toggleRenderMode() {
        ActivePreview preview = activePreview;
        if (preview == null) {
            sendActionBar(Component.translatable("aurelia.ghost.no_preview"));
            return;
        }
        activeRenderMode = activeRenderMode.toggle();
        sendActionBar(Component.translatable("aurelia.ghost.mode_changed", activeRenderMode.wireName()));
    }

    @Nullable
    public static InspectedGhostBlock raycastTarget(Minecraft mc, double maxDistance) {
        ActivePreview preview = activePreview;
        if (preview == null || mc == null || mc.level == null || mc.player == null || !isEnabled()) {
            lastInspectedTarget = null;
            return null;
        }
        String playerDim = mc.level.dimension().location().toString();
        if (!preview.dimension.isEmpty() && !preview.dimension.equals(playerDim)) {
            lastInspectedTarget = null;
            return null;
        }

        Vec3 eye = mc.player.getEyePosition();
        Vec3 look = mc.player.getLookAngle();
        double limit = Math.clamp(maxDistance, 1.0, MAX_RENDER_DISTANCE);

        // Clip against real solid blocks so unrelated walls occlude ghost blocks behind them,
        // while leaving a small +0.05 margin so obstructed ghost cells remain inspectable.
        Vec3 end = eye.add(look.scale(limit));
        BlockHitResult worldHit = mc.level.clip(new ClipContext(
                eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player
        ));
        if (worldHit.getType() == HitResult.Type.BLOCK) {
            double worldDist = eye.distanceTo(worldHit.getLocation());
            limit = Math.min(limit, worldDist + 0.05);
        }

        GhostPreviewSupport.LayerFilter filter = layerFilter;
        GhostPreviewSupport.RaycastHit hit = GhostPreviewSupport.raycast(
                eye.x, eye.y, eye.z,
                look.x, look.y, look.z,
                limit,
                preview.originX, preview.originY, preview.originZ,
                preview.sizeX, preview.sizeY, preview.sizeZ,
                (relX, relY, relZ) -> {
                    if (!filter.matches(relY)) {
                        return false;
                    }
                    ResolvedEntry entry = preview.blocks.get(packRel(relX, relY, relZ));
                    return entry != null && entry.entry.stateFlags() != GhostPreviewPayload.BlockEntry.FLAG_PLACED;
                }
        );

        if (hit == null) {
            lastInspectedTarget = null;
            return null;
        }
        ResolvedEntry resolved = preview.blocks.get(packRel(hit.relX(), hit.relY(), hit.relZ()));
        if (resolved == null) {
            lastInspectedTarget = null;
            return null;
        }
        BlockPos worldPos = new BlockPos(
                preview.originX + hit.relX(),
                preview.originY + hit.relY(),
                preview.originZ + hit.relZ()
        );
        InspectedGhostBlock result = new InspectedGhostBlock(
                hit.relX(), hit.relY(), hit.relZ(),
                worldPos,
                resolved.entry.stateFlags(),
                resolved.canonicalState,
                resolved.resolvedState
        );
        lastInspectedTarget = result;
        return result;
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
        GhostPreviewSupport.LayerFilter filter = layerFilter;
        GhostPreviewSupport.RenderMode renderMode = activeRenderMode;

        PoseStack poseStack = event.getPoseStack();
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();

        poseStack.pushPose();
        poseStack.translate(-cam.x, -cam.y, -cam.z);

        List<ResolvedEntry> fallbackBoxes = new ArrayList<>();
        List<ResolvedEntry> obstructionOutlines = new ArrayList<>();

        if (renderMode == GhostPreviewSupport.RenderMode.MODELS) {
            Map<Long, BlockState> visibleStates = preview.getOrBuildVisibleStates(filter);
            GhostPreviewVirtualLevel virtualLevel = new GhostPreviewVirtualLevel(
                    mc.level,
                    visibleStates,
                    preview.originX, preview.originY, preview.originZ,
                    preview.sizeX, preview.sizeY, preview.sizeZ
            );

            BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
            ModelBlockRenderer modelRenderer = dispatcher.getModelRenderer();
            RandomSource random = RandomSource.create();
            RenderType sheetType = Sheets.translucentCullBlockSheet();
            VertexConsumer sheetConsumer = bufferSource.getBuffer(sheetType);
            AlphaTintVertexConsumer alphaConsumer = new AlphaTintVertexConsumer(sheetConsumer);
            BlockPos.MutableBlockPos worldPos = new BlockPos.MutableBlockPos();

            int rendered = 0;
            for (ResolvedEntry re : preview.blocks.values()) {
                if (rendered >= maxBlocks) {
                    break;
                }
                int flags = re.entry.stateFlags();
                if (flags == GhostPreviewPayload.BlockEntry.FLAG_PLACED || !filter.matches(re.entry.relY())) {
                    continue;
                }
                double bx = preview.originX + re.entry.relX();
                double by = preview.originY + re.entry.relY();
                double bz = preview.originZ + re.entry.relZ();
                if (cam.distanceToSqr(bx + 0.5, by + 0.5, bz + 0.5) > MAX_RENDER_DISTANCE_SQ) {
                    continue;
                }
                if (flags == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                    obstructionOutlines.add(re);
                }

                boolean useFallback = true;
                BlockState state = re.resolvedState;
                if (state != null && state.getRenderShape() == RenderShape.MODEL) {
                    String blockId = BlockStateTransform.extractBlockId(re.canonicalState);
                    if (!failingModelBlockIds.contains(blockId)) {
                        worldPos.set(preview.originX + re.entry.relX(), preview.originY + re.entry.relY(), preview.originZ + re.entry.relZ());
                        if (flags == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                            alphaConsumer.configure(1.0f, 0.42f, 0.22f, Math.min(0.85f, opacity * 1.15f));
                        } else {
                            alphaConsumer.configure(0.92f, 0.98f, 1.0f, opacity);
                        }
                        poseStack.pushPose();
                        poseStack.translate(bx + 0.5, by + 0.5, bz + 0.5);
                        poseStack.scale(BLOCK_INSET_SCALE, BLOCK_INSET_SCALE, BLOCK_INSET_SCALE);
                        poseStack.translate(-0.5, -0.5, -0.5);
                        try {
                            BakedModel model = dispatcher.getBlockModel(state);
                            modelRenderer.tesselateBlock(
                                    virtualLevel,
                                    model,
                                    state,
                                    worldPos,
                                    poseStack,
                                    alphaConsumer,
                                    true,
                                    random,
                                    state.getSeed(worldPos),
                                    OverlayTexture.NO_OVERLAY,
                                    ModelData.EMPTY,
                                    null
                            );
                            if (alphaConsumer.wroteVertex()) {
                                useFallback = false;
                            }
                        } catch (Throwable t) {
                            if (failingModelBlockIds.size() < MAX_FAILING_MODEL_TRACK) {
                                failingModelBlockIds.add(blockId);
                            }
                            LOGGER.debug("Falling back to box preview for model '{}': {}", blockId, t.getMessage());
                        } finally {
                            poseStack.popPose();
                        }
                    }
                }
                if (useFallback) {
                    fallbackBoxes.add(re);
                }
                rendered++;
            }
            bufferSource.endBatch(sheetType);
        } else {
            int rendered = 0;
            for (ResolvedEntry re : preview.blocks.values()) {
                if (rendered >= maxBlocks) {
                    break;
                }
                int flags = re.entry.stateFlags();
                if (flags == GhostPreviewPayload.BlockEntry.FLAG_PLACED || !filter.matches(re.entry.relY())) {
                    continue;
                }
                double bx = preview.originX + re.entry.relX();
                double by = preview.originY + re.entry.relY();
                double bz = preview.originZ + re.entry.relZ();
                if (cam.distanceToSqr(bx + 0.5, by + 0.5, bz + 0.5) > MAX_RENDER_DISTANCE_SQ) {
                    continue;
                }
                fallbackBoxes.add(re);
                if (flags == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                    obstructionOutlines.add(re);
                }
                rendered++;
            }
        }

        // 1. Tinted box fallback (and legacy BOXES mode)
        if (!fallbackBoxes.isEmpty()) {
            VertexConsumer fillConsumer = bufferSource.getBuffer(RenderType.debugFilledBox());
            for (ResolvedEntry re : fallbackBoxes) {
                double bx = preview.originX + re.entry.relX();
                double by = preview.originY + re.entry.relY();
                double bz = preview.originZ + re.entry.relZ();
                if (re.entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                    LevelRenderer.addChainedFilledBoxVertices(
                            poseStack, fillConsumer,
                            bx + 0.02, by + 0.02, bz + 0.02,
                            bx + 0.98, by + 0.98, bz + 0.98,
                            0.95f, 0.30f, 0.15f, Math.min(0.85f, opacity * 1.15f)
                    );
                } else {
                    LevelRenderer.addChainedFilledBoxVertices(
                            poseStack, fillConsumer,
                            bx + 0.02, by + 0.02, bz + 0.02,
                            bx + 0.98, by + 0.98, bz + 0.98,
                            0.20f, 0.78f, 0.98f, opacity
                    );
                }
            }
            bufferSource.endBatch(RenderType.debugFilledBox());
        }

        // 2. Bounding box outline, obstruction wireframes, fallback wireframes, and crosshair highlight
        VertexConsumer lineConsumer = bufferSource.getBuffer(RenderType.lines());
        if (preview.sizeX > 0 && preview.sizeY > 0 && preview.sizeZ > 0) {
            LevelRenderer.renderLineBox(
                    poseStack, lineConsumer,
                    preview.originX, preview.originY, preview.originZ,
                    preview.originX + preview.sizeX, preview.originY + preview.sizeY, preview.originZ + preview.sizeZ,
                    0.35f, 0.90f, 1.0f, 0.65f
            );
        }

        int outlinedObstructions = 0;
        for (ResolvedEntry re : obstructionOutlines) {
            if (outlinedObstructions >= MAX_OUTLINED_OBSTRUCTIONS) {
                break;
            }
            double bx = preview.originX + re.entry.relX();
            double by = preview.originY + re.entry.relY();
            double bz = preview.originZ + re.entry.relZ();
            LevelRenderer.renderLineBox(
                    poseStack, lineConsumer,
                    bx + 0.01, by + 0.01, bz + 0.01,
                    bx + 0.99, by + 0.99, bz + 0.99,
                    1.0f, 0.45f, 0.15f, 0.9f
            );
            outlinedObstructions++;
        }

        int outlinedFallback = 0;
        for (ResolvedEntry re : fallbackBoxes) {
            if (outlinedFallback >= MAX_OUTLINED_FALLBACK_BLOCKS) {
                break;
            }
            if (re.entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                continue;
            }
            double bx = preview.originX + re.entry.relX();
            double by = preview.originY + re.entry.relY();
            double bz = preview.originZ + re.entry.relZ();
            if (cam.distanceToSqr(bx + 0.5, by + 0.5, bz + 0.5) > 28.0 * 28.0) {
                continue;
            }
            LevelRenderer.renderLineBox(
                    poseStack, lineConsumer,
                    bx + 0.01, by + 0.01, bz + 0.01,
                    bx + 0.99, by + 0.99, bz + 0.99,
                    0.30f, 0.85f, 1.0f, 0.55f
            );
            outlinedFallback++;
        }

        InspectedGhostBlock inspected = raycastTarget(mc, resolveInspectorMaxDistance());
        if (inspected != null && filter.matches(inspected.relY())) {
            double bx = inspected.worldPos.getX();
            double by = inspected.worldPos.getY();
            double bz = inspected.worldPos.getZ();
            if (inspected.stateFlags == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION) {
                LevelRenderer.renderLineBox(
                        poseStack, lineConsumer,
                        bx - 0.004, by - 0.004, bz - 0.004,
                        bx + 1.004, by + 1.004, bz + 1.004,
                        1.0f, 0.85f, 0.30f, 0.95f
                );
            } else {
                LevelRenderer.renderLineBox(
                        poseStack, lineConsumer,
                        bx - 0.004, by - 0.004, bz - 0.004,
                        bx + 1.004, by + 1.004, bz + 1.004,
                        1.0f, 1.0f, 1.0f, 0.85f
                );
            }
        }

        poseStack.popPose();
        bufferSource.endBatch(RenderType.lines());
    }

    private static void sendActionBar(Component message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            mc.player.displayClientMessage(message, true);
        }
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

    private static GhostPreviewSupport.RenderMode resolveConfiguredRenderMode() {
        try {
            return GhostPreviewSupport.RenderMode.parse(AureliaClientConfig.GHOST_PREVIEW_RENDER_MODE.get());
        } catch (IllegalStateException e) {
            return GhostPreviewSupport.RenderMode.MODELS;
        }
    }

    /**
     * True when the ghost preview is active and the configured inspector policy wants Jade
     * (AUTO + inspector enabled) to own the crosshair tooltip. Used by the optional Jade mixin
     * to synthesize a raycast target when Jade's own world raycast misses (air).
     */
    public static boolean shouldExposeJadeGhostTarget() {
        return isPreviewActive() && GhostPreviewSupport.shouldInjectJadeTooltip(
                resolveInspectorEnabled(),
                resolveConfiguredInspectorMode(),
                true
        );
    }

    public static double resolveInspectorMaxDistance() {
        try {
            return Math.clamp(AureliaClientConfig.GHOST_PREVIEW_INSPECTOR_MAX_DISTANCE.get(), 4.0, 64.0);
        } catch (IllegalStateException e) {
            return 24.0;
        }
    }

    private static boolean resolveInspectorEnabled() {
        try {
            return Boolean.TRUE.equals(AureliaClientConfig.SHOW_GHOST_PREVIEW_INSPECTOR.get());
        } catch (IllegalStateException e) {
            return true;
        }
    }

    private static GhostPreviewSupport.InspectorMode resolveConfiguredInspectorMode() {
        try {
            return GhostPreviewSupport.InspectorMode.parse(AureliaClientConfig.GHOST_PREVIEW_INSPECTOR_MODE.get());
        } catch (IllegalStateException e) {
            return GhostPreviewSupport.InspectorMode.AUTO;
        }
    }

    private record ResolvedEntry(
            GhostPreviewPayload.BlockEntry entry,
            @Nullable BlockState resolvedState,
            String canonicalState
    ) {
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
        final Map<Long, ResolvedEntry> blocks = new ConcurrentHashMap<>();

        volatile boolean visibleMapDirty = true;
        private GhostPreviewSupport.LayerFilter cachedFilter = GhostPreviewSupport.LayerFilter.ALL;
        private Map<Long, BlockState> cachedVisibleStates = Map.of();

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

        Map<Long, BlockState> getOrBuildVisibleStates(GhostPreviewSupport.LayerFilter filter) {
            if (!visibleMapDirty && cachedFilter.equals(filter)) {
                return cachedVisibleStates;
            }
            Map<Long, BlockState> built = new HashMap<>(blocks.size());
            for (ResolvedEntry re : blocks.values()) {
                if (re.entry.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_PLACED) {
                    continue;
                }
                if (!filter.matches(re.entry.relY())) {
                    continue;
                }
                BlockState state = re.resolvedState;
                if (state != null && state.getRenderShape() == RenderShape.MODEL) {
                    long worldKey = BlockPos.asLong(
                            originX + re.entry.relX(),
                            originY + re.entry.relY(),
                            originZ + re.entry.relZ()
                    );
                    built.put(worldKey, state);
                }
            }
            cachedVisibleStates = built;
            cachedFilter = filter;
            visibleMapDirty = false;
            return built;
        }
    }

    /**
     * Wraps a block {@link VertexConsumer} (typically {@link Sheets#translucentCullBlockSheet()})
     * to apply an RGB tint, alpha multiplier, and full-bright lightmap coordinates.
     */
    private static final class AlphaTintVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private float tintR = 1.0f;
        private float tintG = 1.0f;
        private float tintB = 1.0f;
        private float alphaMul = 0.35f;
        private boolean wroteVertex = false;

        AlphaTintVertexConsumer(VertexConsumer delegate) {
            this.delegate = delegate;
        }

        void configure(float r, float g, float b, float alpha) {
            this.tintR = r;
            this.tintG = g;
            this.tintB = b;
            this.alphaMul = alpha;
            this.wroteVertex = false;
        }

        boolean wroteVertex() {
            return wroteVertex;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            wroteVertex = true;
            delegate.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            int r = Math.clamp(Math.round(red * tintR), 0, 255);
            int g = Math.clamp(Math.round(green * tintG), 0, 255);
            int b = Math.clamp(Math.round(blue * tintB), 0, 255);
            int a = Math.clamp(Math.round(alpha * alphaMul), 0, 255);
            delegate.setColor(r, g, b, a);
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            return setColor(
                    FastColor.ARGB32.red(color),
                    FastColor.ARGB32.green(color),
                    FastColor.ARGB32.blue(color),
                    FastColor.ARGB32.alpha(color)
            );
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            // Full-bright lighting for ghost preview readability regardless of cave/night darkness
            delegate.setUv2(240, 240);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float normalX, float normalY, float normalZ) {
            delegate.setNormal(normalX, normalY, normalZ);
            return this;
        }
    }
}

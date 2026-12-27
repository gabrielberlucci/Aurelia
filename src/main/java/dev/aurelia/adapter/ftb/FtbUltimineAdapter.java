package dev.aurelia.adapter.ftb;

import dev.architectury.event.EventResult;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.config.AureliaConfig;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import dev.ftb.mods.ftbultimine.CooldownTracker;
import dev.ftb.mods.ftbultimine.FTBUltimine;
import dev.ftb.mods.ftbultimine.FTBUltiminePlayerData;
import dev.ftb.mods.ftbultimine.api.shape.Shape;
import dev.ftb.mods.ftbultimine.api.util.CanUltimineResult;
import dev.ftb.mods.ftbultimine.config.FTBUltimineServerConfig;
import dev.ftb.mods.ftbultimine.crops.CropLikeRegistry;
import dev.ftb.mods.ftbultimine.shape.ShapeRegistry;
import dev.ftb.mods.ftbultimine.utils.XPUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Optional FTB Ultimine adapter loaded strictly when {@code ModList.get().isLoaded("ftbultimine")}.
 * Exposes {@code status}, {@code list_shapes}, and {@code preview} RPC actions plus explicit
 * {@link MuseModAdapter.UltimineProvider} execution for {@code POST /action/mine} and
 * {@code POST /action/interact}.
 */
public final class FtbUltimineAdapter implements
        MuseModAdapter,
        MuseModAdapter.ProviderAware,
        MuseModAdapter.UltimineProvider {

    public static final String ADAPTER_ID = "ftbultimine";
    public static final String TARGET_MOD_ID = "ftbultimine";

    @Nullable
    private SafetyGuard safetyGuard;

    @Override
    public String id() {
        return ADAPTER_ID;
    }

    @Override
    public String modId() {
        return TARGET_MOD_ID;
    }

    @Override
    public List<String> capabilities() {
        return List.of("ultimine_mine", "ultimine_right_click", "ultimine_shapes", "ultimine_preview");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.safetyGuard = context.safetyGuard();
    }

    @Override
    public void onCompanionLeave(SyntheticPlayer companion, MinecraftServer server) {
        clearUltimineState(companion);
    }

    @Override
    public void clearUltimineState(SyntheticPlayer companion) {
        if (companion == null) {
            return;
        }
        FTBUltimine instance = FTBUltimine.getInstance();
        if (instance == null) {
            return;
        }
        FTBUltiminePlayerData data = instance.getOrCreatePlayerData(companion);
        if (data != null) {
            data.setPressed(false);
            data.clearCache();
        }
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        return switch (action.trim().toLowerCase(Locale.ROOT)) {
            case "status" -> handleStatus(companion);
            case "list_shapes" -> handleListShapes();
            case "preview" -> handlePreview(params, companion);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleStatus(@Nullable SyntheticPlayer companion) {
        List<FtbUltimineSupport.ShapeInfo> shapes = listRegisteredShapes();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("loaded", true);
        data.put("enabled", AureliaConfig.resolvedUltimineEnabled());
        data.put("min_tool_durability", AureliaConfig.resolvedUltimineMinToolDurability());
        data.put("min_food_level", AureliaConfig.resolvedUltimineMinFoodLevel());

        Map<String, Object> configMap = new LinkedHashMap<>();
        configMap.put("max_blocks", companion != null
                ? FTBUltimineServerConfig.getMaxBlocks(companion)
                : FTBUltimineServerConfig.MAX_BLOCKS.get());
        configMap.put("exhaustion_per_block", companion != null
                ? FTBUltimineServerConfig.getExhaustionPerBlock(companion)
                : FTBUltimineServerConfig.EXHAUSTION_PER_BLOCK.get());
        configMap.put("experience_per_block", companion != null
                ? FTBUltimineServerConfig.getExperiencePerBlock(companion)
                : FTBUltimineServerConfig.EXPERIENCE_PER_BLOCK.get());
        configMap.put("require_tool", FTBUltimineServerConfig.REQUIRE_TOOL.get());
        configMap.put("require_valid_tool_for_block", FTBUltimineServerConfig.REQUIRE_VALID_TOOL_FOR_BLOCK.get());
        configMap.put("prevent_tool_break", FTBUltimineServerConfig.PREVENT_TOOL_BREAK.get());
        configMap.put("cooldown_ms", companion != null
                ? FTBUltimineServerConfig.getUltimineCooldown(companion)
                : FTBUltimineServerConfig.ULTIMINE_COOLDOWN.get());
        configMap.put("right_click_harvesting", FTBUltimineServerConfig.RIGHT_CLICK_HARVESTING.get());
        configMap.put("right_click_axe", FTBUltimineServerConfig.RIGHT_CLICK_AXE.get());
        configMap.put("right_click_hoe", FTBUltimineServerConfig.RIGHT_CLICK_HOE.get());
        configMap.put("right_click_shovel", FTBUltimineServerConfig.RIGHT_CLICK_SHOVEL.get());
        configMap.put("right_click_crystals", FTBUltimineServerConfig.RIGHT_CLICK_CRYSTALS.get());
        data.put("server_config", configMap);

        if (companion != null) {
            boolean onCooldown = CooldownTracker.isOnCooldown(companion);
            long cooldownMs = FTBUltimineServerConfig.getUltimineCooldown(companion);
            float remainingRatio = CooldownTracker.getCooldownRemaining(companion);
            data.put("on_cooldown", onCooldown);
            data.put("cooldown_remaining_ms", onCooldown ? Math.round(cooldownMs * Math.max(0.0f, remainingRatio)) : 0L);
            data.put("companion_online", true);
        } else {
            data.put("on_cooldown", false);
            data.put("cooldown_remaining_ms", 0L);
            data.put("companion_online", false);
        }

        List<Map<String, Object>> shapeMaps = new ArrayList<>(shapes.size());
        for (FtbUltimineSupport.ShapeInfo shape : shapes) {
            shapeMaps.add(shape.toResponseMap());
        }
        data.put("shapes", shapeMaps);
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "status", "FTB Ultimine status retrieved", data);
    }

    private AdapterRegistry.CallResult handleListShapes() {
        List<FtbUltimineSupport.ShapeInfo> shapes = listRegisteredShapes();
        List<Map<String, Object>> shapeMaps = new ArrayList<>(shapes.size());
        for (FtbUltimineSupport.ShapeInfo shape : shapes) {
            shapeMaps.add(shape.toResponseMap());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("count", shapeMaps.size());
        data.put("shapes", shapeMaps);
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "list_shapes", "Registered FTB Ultimine shapes", data);
    }

    private AdapterRegistry.CallResult handlePreview(Map<String, Object> params, @Nullable SyntheticPlayer companion) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure(
                    "companion_offline",
                    "Companion must be online to preview an FTB Ultimine selection.",
                    ADAPTER_ID,
                    "preview"
            );
        }
        Integer x = getIntParam(params, "x");
        Integer y = getIntParam(params, "y");
        Integer z = getIntParam(params, "z");
        if (x == null || y == null || z == null) {
            return AdapterRegistry.CallResult.failure(
                    "bad_request",
                    "preview requires integer x, y, z parameters.",
                    ADAPTER_ID,
                    "preview"
            );
        }
        String shape = getStringParam(params, "shape");
        String dirStr = getStringParam(params, "direction");
        if (dirStr == null) {
            dirStr = getStringParam(params, "face");
        }
        Direction dir = parseDirection(dirStr);
        String modeStr = getStringParam(params, "mode");
        boolean interactMode = modeStr != null && "interact".equalsIgnoreCase(modeStr.trim());
        String confirmationId = getStringParam(params, "confirmation_id");

        BlockPos pos = new BlockPos(x, y, z);
        UltimineExecutionResult result = interactMode
                ? previewSelection(companion, pos, InteractionHand.MAIN_HAND, shape, dir, true, confirmationId)
                : previewSelection(companion, pos, InteractionHand.MAIN_HAND, shape, dir, false, confirmationId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("allowed", result.ok());
        data.put("code", result.code());
        data.put("message", result.message());
        data.put("shape", result.shape());
        data.put("mode", interactMode ? "interact" : "mine");
        data.put("candidate_count", result.affectedBlocks().size());
        data.put("candidates", serializeEntries(result.affectedBlocks()));
        if (!result.details().isEmpty()) {
            data.put("details", result.details());
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "preview", result.message(), data);
    }

    @Override
    public UltimineExecutionResult previewUltimineBreak(
            SyntheticPlayer companion,
            BlockPos pos,
            @Nullable String shape,
            @Nullable Direction direction,
            @Nullable String confirmationId
    ) {
        return previewSelection(companion, pos, InteractionHand.MAIN_HAND, shape, direction, false, confirmationId);
    }

    @Override
    public UltimineExecutionResult executeUltimineBreak(
            SyntheticPlayer companion,
            BlockPos pos,
            @Nullable String shape,
            @Nullable Direction direction,
            @Nullable String confirmationId
    ) {
        FTBUltimine instance = FTBUltimine.getInstance();
        if (instance == null) {
            return UltimineExecutionResult.failure(
                    FtbUltimineSupport.CODE_NOT_LOADED,
                    "FTB Ultimine runtime instance is not initialized.",
                    shape,
                    Map.of()
            );
        }

        ServerLevel level = companion.serverLevel();
        if (!level.isLoaded(pos)) {
            return UltimineExecutionResult.failure("chunk_unloaded", "Target block is in an unloaded chunk.", shape, blockDetails(pos, null));
        }

        SelectionCheck check = prepareSelection(
                instance, companion, level, pos, InteractionHand.MAIN_HAND, shape, direction, false, confirmationId
        );
        if (!check.ok()) {
            return UltimineExecutionResult.failure(check.code(), check.message(), check.shapeName(), check.details());
        }

        FTBUltiminePlayerData data = instance.getOrCreatePlayerData(companion);
        Direction resolvedFace = check.resolvedFace();
        ensureRayTraceHitsTarget(companion, pos, resolvedFace);

        try {
            data.setShapeIndex(check.shapeIndex());
            data.setPressed(true);
            // Verified bytecode detail: FTBUltimine.blockBroken returns EventResult.interruptFalse(),
            // so ServerPlayerGameMode.destroyBlock(pos) returns false even when Ultimine succeeds.
            companion.gameMode.destroyBlock(pos);
        } finally {
            data.setPressed(false);
            data.clearCache();
        }

        List<UltimineBlockEntry> broken = diffChangedBlocks(level, check.snapshot());
        if (broken.isEmpty()) {
            return UltimineExecutionResult.failure(
                    "destroy_failed",
                    "FTB Ultimine did not break any blocks at (" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + ").",
                    check.shapeName(),
                    blockDetails(pos, check.anchorBlockId())
            );
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ultimine_shape", check.shapeName());
        details.put("broken_count", broken.size());
        return UltimineExecutionResult.success(check.shapeName(), broken, details);
    }

    @Override
    public UltimineExecutionResult executeUltimineRightClick(
            SyntheticPlayer companion,
            BlockPos pos,
            InteractionHand hand,
            @Nullable String shape,
            @Nullable Direction face,
            @Nullable String confirmationId
    ) {
        FTBUltimine instance = FTBUltimine.getInstance();
        if (instance == null) {
            return UltimineExecutionResult.failure(
                    FtbUltimineSupport.CODE_NOT_LOADED,
                    "FTB Ultimine runtime instance is not initialized.",
                    shape,
                    Map.of()
            );
        }

        ServerLevel level = companion.serverLevel();
        if (!level.isLoaded(pos)) {
            return UltimineExecutionResult.failure("chunk_unloaded", "Target block is in an unloaded chunk.", shape, blockDetails(pos, null));
        }

        SelectionCheck check = prepareSelection(
                instance, companion, level, pos, hand, shape, face, true, confirmationId
        );
        if (!check.ok()) {
            return UltimineExecutionResult.failure(check.code(), check.message(), check.shapeName(), check.details());
        }

        FTBUltiminePlayerData data = instance.getOrCreatePlayerData(companion);
        Direction resolvedFace = check.resolvedFace();
        ensureRayTraceHitsTarget(companion, pos, resolvedFace);

        EventResult result;
        try {
            data.setShapeIndex(check.shapeIndex());
            data.setPressed(true);
            // Verified bytecode detail: ServerPlayerGameMode.useItemOn does NOT fire Architectury's
            // InteractionEvent.RIGHT_CLICK_BLOCK; invoke FTBUltimine.blockRightClick directly.
            result = instance.blockRightClick(companion, hand, pos, resolvedFace);
            companion.swing(hand);
        } finally {
            data.setPressed(false);
            data.clearCache();
        }

        List<UltimineBlockEntry> affected = diffChangedBlocks(level, check.snapshot());
        boolean interrupted = result != null && result.interruptsFurtherEvaluation();
        if (affected.isEmpty() && !interrupted) {
            return UltimineExecutionResult.failure(
                    FtbUltimineSupport.CODE_RIGHT_CLICK_NO_EFFECT,
                    "FTB Ultimine right-click had no effect on " + check.anchorBlockId() + ".",
                    check.shapeName(),
                    blockDetails(pos, check.anchorBlockId())
            );
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ultimine_shape", check.shapeName());
        details.put("selection_mode", check.selectionMode().wireName());
        details.put("interrupted", interrupted);
        details.put("affected_count", affected.size());
        return UltimineExecutionResult.success(check.shapeName(), affected, details);
    }

    private UltimineExecutionResult previewSelection(
            SyntheticPlayer companion,
            BlockPos pos,
            InteractionHand hand,
            @Nullable String shape,
            @Nullable Direction direction,
            boolean interactMode,
            @Nullable String confirmationId
    ) {
        FTBUltimine instance = FTBUltimine.getInstance();
        if (instance == null) {
            return UltimineExecutionResult.failure(
                    FtbUltimineSupport.CODE_NOT_LOADED,
                    "FTB Ultimine runtime instance is not initialized.",
                    shape,
                    Map.of()
            );
        }
        ServerLevel level = companion.serverLevel();
        if (!level.isLoaded(pos)) {
            return UltimineExecutionResult.failure("chunk_unloaded", "Target block is in an unloaded chunk.", shape, blockDetails(pos, null));
        }

        SelectionCheck check = prepareSelection(
                instance, companion, level, pos, hand, shape, direction, interactMode, confirmationId
        );
        if (!check.ok()) {
            return UltimineExecutionResult.failure(check.code(), check.message(), check.shapeName(), check.details());
        }

        List<UltimineBlockEntry> entries = new ArrayList<>(check.snapshot().size());
        for (BlockSnapshot snap : check.snapshot()) {
            entries.add(new UltimineBlockEntry(snap.pos(), snap.blockId()));
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("selection_mode", check.selectionMode().wireName());
        details.put("candidate_count", entries.size());
        return UltimineExecutionResult.success(check.shapeName(), entries, details);
    }

    private SelectionCheck prepareSelection(
            FTBUltimine instance,
            SyntheticPlayer companion,
            ServerLevel level,
            BlockPos pos,
            InteractionHand hand,
            @Nullable String requestedShape,
            @Nullable Direction requestedFace,
            boolean interactMode,
            @Nullable String confirmationId
    ) {
        List<FtbUltimineSupport.ShapeInfo> shapes = listRegisteredShapes();
        Optional<FtbUltimineSupport.ShapeInfo> resolvedShapeOpt = FtbUltimineSupport.resolveShape(requestedShape, shapes);
        if (resolvedShapeOpt.isEmpty()) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("requested_shape", requestedShape);
            details.put("available_shapes", shapes.stream().map(FtbUltimineSupport.ShapeInfo::shortName).toList());
            return SelectionCheck.fail(
                    FtbUltimineSupport.CODE_UNKNOWN_SHAPE,
                    "Unknown FTB Ultimine shape: " + requestedShape,
                    FtbUltimineSupport.normalizeShapeQuery(requestedShape),
                    details
            );
        }
        FtbUltimineSupport.ShapeInfo shapeInfo = resolvedShapeOpt.get();

        FtbUltimineSupport.GuardResult preCheck = FtbUltimineSupport.evaluatePreCheck(
                AureliaConfig.resolvedUltimineEnabled(),
                companion.isCreative(),
                companion.getFoodData().getFoodLevel(),
                AureliaConfig.resolvedUltimineMinFoodLevel()
        );
        if (!preCheck.allowed()) {
            return SelectionCheck.fail(preCheck.code(), preCheck.message(), shapeInfo.shortName(), preCheck.details());
        }

        BlockState anchorState = level.getBlockState(pos);
        String anchorBlockId = BuiltInRegistries.BLOCK.getKey(anchorState.getBlock()).toString();
        if (anchorState.isAir()) {
            return SelectionCheck.fail(
                    FtbUltimineSupport.CODE_EMPTY_SELECTION,
                    "Target block is air.",
                    shapeInfo.shortName(),
                    blockDetails(pos, anchorBlockId)
            );
        }

        if (interactMode) {
            if (CooldownTracker.isOnCooldown(companion)) {
                long cooldownMs = FTBUltimineServerConfig.getUltimineCooldown(companion);
                long remainingMs = Math.round(cooldownMs * Math.max(0.0f, CooldownTracker.getCooldownRemaining(companion)));
                return SelectionCheck.fail(
                        FtbUltimineSupport.CODE_ON_COOLDOWN,
                        "FTB Ultimine is on cooldown (" + remainingMs + "ms remaining).",
                        shapeInfo.shortName(),
                        Map.of("cooldown_remaining_ms", remainingMs)
                );
            }
        } else {
            CanUltimineResult can = instance.canUltimine(companion, pos, anchorState);
            if (!can.isAllowed()) {
                String code = mapCanUltimine(can);
                return SelectionCheck.fail(
                        code,
                        "FTB Ultimine rejected activation: " + can.getTranslationKey(),
                        shapeInfo.shortName(),
                        blockDetails(pos, anchorBlockId)
                );
            }
        }

        Direction resolvedFace = ensureRayTraceHitsTarget(companion, pos, requestedFace);
        int maxBlocks = FTBUltimineServerConfig.getMaxBlocks(companion);

        FTBUltiminePlayerData data = instance.getOrCreatePlayerData(companion);
        List<BlockPos> rawPositions;
        int prevShapeIdx = data.getCurrentShapeIndex();
        try {
            data.setShapeIndex(shapeInfo.index());
            data.updateBlocks(companion, pos, resolvedFace, false, maxBlocks);
            Collection<BlockPos> cached = data.cachedPositions();
            rawPositions = cached == null ? List.of() : new ArrayList<>(cached);
        } finally {
            data.setShapeIndex(prevShapeIdx);
            data.clearCache();
        }

        if (rawPositions.isEmpty()) {
            return SelectionCheck.fail(
                    FtbUltimineSupport.CODE_EMPTY_SELECTION,
                    "FTB Ultimine selection contains no eligible blocks.",
                    shapeInfo.shortName(),
                    blockDetails(pos, anchorBlockId)
            );
        }

        List<BlockSnapshot> snapshot = new ArrayList<>(rawPositions.size());
        List<FtbUltimineSupport.CandidateBlock> candidates = new ArrayList<>(rawPositions.size());
        for (BlockPos p : rawPositions) {
            BlockPos imm = p.immutable();
            BlockState st = level.getBlockState(imm);
            String id = BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString();
            snapshot.add(new BlockSnapshot(imm, st, id));
            candidates.add(new FtbUltimineSupport.CandidateBlock(
                    imm.getX(), imm.getY(), imm.getZ(), id, level.getBlockEntity(imm) != null
            ));
        }

        ItemStack heldItem = companion.getItemInHand(hand);
        boolean damageable = heldItem.isDamageableItem();
        int remainingDurability = damageable ? Math.max(0, heldItem.getMaxDamage() - heldItem.getDamageValue()) : 0;
        long playerXp = XPUtils.getPlayerXP(companion);
        double xpPerBlock = FTBUltimineServerConfig.getExperiencePerBlock(companion);
        int requiredXpPerBlock = xpPerBlock > 0.0 ? (int) Math.ceil(xpPerBlock) : 0;
        int clampedXp = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, playerXp));

        FtbUltimineSupport.GuardResult resourceGuard = FtbUltimineSupport.evaluateResourceGuards(
                AureliaConfig.resolvedUltimineEnabled(),
                companion.isCreative(),
                companion.getFoodData().getFoodLevel(),
                AureliaConfig.resolvedUltimineMinFoodLevel(),
                clampedXp,
                requiredXpPerBlock,
                candidates.size(),
                damageable,
                remainingDurability,
                AureliaConfig.resolvedUltimineMinToolDurability(),
                FTBUltimineServerConfig.PREVENT_TOOL_BREAK.get()
        );
        if (!resourceGuard.allowed()) {
            return SelectionCheck.fail(
                    resourceGuard.code(),
                    resourceGuard.message(),
                    shapeInfo.shortName(),
                    resourceGuard.details()
            );
        }

        FtbUltimineSupport.SelectionMode mode = FtbUltimineSupport.SelectionMode.STRICT_MUTATION;
        if (interactMode
                && FTBUltimineServerConfig.RIGHT_CLICK_HARVESTING.get()
                && CropLikeRegistry.INSTANCE.getHandlerFor(level, pos, anchorState).isPresent()) {
            mode = FtbUltimineSupport.SelectionMode.CROP_HARVEST;
        }

        SafetyGuard guard = this.safetyGuard;
        if (guard != null) {
            String dim = level.dimension().location().toString();
            FtbUltimineSupport.GuardResult safetyResult = FtbUltimineSupport.evaluateSelectionSafety(
                    guard, dim, candidates, mode, confirmationId
            );
            if (!safetyResult.allowed()) {
                return SelectionCheck.fail(
                        safetyResult.code(),
                        safetyResult.message(),
                        shapeInfo.shortName(),
                        safetyResult.details()
                );
            }
        }

        return SelectionCheck.ok(shapeInfo.index(), shapeInfo.shortName(), resolvedFace, anchorBlockId, mode, snapshot);
    }

    private static Direction ensureRayTraceHitsTarget(
            SyntheticPlayer companion,
            BlockPos pos,
            @Nullable Direction preferredFace
    ) {
        Direction face = preferredFace != null ? preferredFace : chooseVisibleFace(companion, pos);
        Vec3 center = Vec3.atCenterOf(pos);
        Vec3 facePoint = center.add(
                face.getStepX() * 0.45,
                face.getStepY() * 0.45,
                face.getStepZ() * 0.45
        );
        LocomotionController.facePoint(companion, facePoint);

        HitResult hit = FTBUltiminePlayerData.rayTrace(companion);
        if (hit instanceof BlockHitResult bhr && bhr.getBlockPos().equals(pos)) {
            return preferredFace != null ? preferredFace : bhr.getDirection();
        }
        // Fallback: aim at block center if edge-offset missed
        LocomotionController.facePoint(companion, center);
        HitResult retry = FTBUltiminePlayerData.rayTrace(companion);
        if (retry instanceof BlockHitResult bhr && bhr.getBlockPos().equals(pos)) {
            return preferredFace != null ? preferredFace : bhr.getDirection();
        }
        return face;
    }

    private static Direction chooseVisibleFace(SyntheticPlayer companion, BlockPos pos) {
        Vec3 eye = companion.getEyePosition();
        Vec3 center = Vec3.atCenterOf(pos);
        double dx = eye.x - center.x;
        double dy = eye.y - center.y;
        double dz = eye.z - center.z;
        return Direction.getNearest(dx, dy, dz);
    }

    private static List<UltimineBlockEntry> diffChangedBlocks(ServerLevel level, List<BlockSnapshot> snapshots) {
        List<UltimineBlockEntry> changed = new ArrayList<>();
        for (BlockSnapshot snap : snapshots) {
            BlockState now = level.getBlockState(snap.pos());
            if (!now.equals(snap.state())) {
                changed.add(new UltimineBlockEntry(snap.pos(), snap.blockId()));
            }
        }
        return changed;
    }

    private static List<FtbUltimineSupport.ShapeInfo> listRegisteredShapes() {
        int count = ShapeRegistry.INSTANCE.shapeCount();
        List<FtbUltimineSupport.ShapeInfo> shapes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Shape shape = ShapeRegistry.INSTANCE.getShape(i);
            if (shape == null) {
                continue;
            }
            String fullId = shape.getName().toString();
            String shortName = FtbUltimineSupport.extractShortName(fullId);
            shapes.add(new FtbUltimineSupport.ShapeInfo(
                    i,
                    fullId,
                    shortName,
                    shape.isDefault(),
                    shape.isIndeterminateShape()
            ));
        }
        return shapes;
    }

    private static String mapCanUltimine(CanUltimineResult result) {
        if (result == CanUltimineResult.NO_FOOD) {
            return FtbUltimineSupport.mapCanUltimineResult("NO_FOOD");
        }
        if (result == CanUltimineResult.NO_TOOL) {
            return FtbUltimineSupport.mapCanUltimineResult("NO_TOOL");
        }
        if (result == CanUltimineResult.BLOCKED_TOOL) {
            return FtbUltimineSupport.mapCanUltimineResult("BLOCKED_TOOL");
        }
        if (result == CanUltimineResult.ON_COOLDOWN) {
            return FtbUltimineSupport.mapCanUltimineResult("ON_COOLDOWN");
        }
        if (result == CanUltimineResult.NO_PERMISSION) {
            return FtbUltimineSupport.mapCanUltimineResult("NO_PERMISSION");
        }
        if (result == CanUltimineResult.NO_BLOCK_TARGETED) {
            return FtbUltimineSupport.mapCanUltimineResult("NO_BLOCK_TARGETED");
        }
        return FtbUltimineSupport.mapCanUltimineResult("OTHER_RESTRICTION");
    }

    private static List<Map<String, Object>> serializeEntries(List<UltimineBlockEntry> entries) {
        List<Map<String, Object>> out = new ArrayList<>(entries.size());
        for (UltimineBlockEntry entry : entries) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("x", entry.pos().getX());
            map.put("y", entry.pos().getY());
            map.put("z", entry.pos().getZ());
            map.put("block_id", entry.blockId());
            out.add(map);
        }
        return out;
    }

    private static Map<String, Object> blockDetails(BlockPos pos, @Nullable String blockId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", pos.getX());
        map.put("y", pos.getY());
        map.put("z", pos.getZ());
        if (blockId != null) {
            map.put("block_id", blockId);
        }
        return map;
    }

    @Nullable
    private static Integer getIntParam(Map<String, Object> params, String key) {
        Object raw = params.get(key);
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    @Nullable
    private static String getStringParam(Map<String, Object> params, String key) {
        Object raw = params.get(key);
        if (raw instanceof String s && !s.isBlank()) {
            return s.trim();
        }
        return null;
    }

    @Nullable
    private static Direction parseDirection(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Direction.byName(raw.trim().toLowerCase(Locale.ROOT));
    }

    private record BlockSnapshot(BlockPos pos, BlockState state, String blockId) {
    }

    private record SelectionCheck(
            boolean ok,
            String code,
            String message,
            int shapeIndex,
            String shapeName,
            @Nullable Direction resolvedFace,
            @Nullable String anchorBlockId,
            FtbUltimineSupport.SelectionMode selectionMode,
            List<BlockSnapshot> snapshot,
            Map<String, Object> details
    ) {
        static SelectionCheck ok(
                int shapeIndex,
                String shapeName,
                Direction resolvedFace,
                String anchorBlockId,
                FtbUltimineSupport.SelectionMode mode,
                List<BlockSnapshot> snapshot
        ) {
            return new SelectionCheck(true, "ok", "OK", shapeIndex, shapeName, resolvedFace, anchorBlockId, mode, snapshot, Map.of());
        }

        static SelectionCheck fail(String code, String message, String shapeName, Map<String, Object> details) {
            return new SelectionCheck(
                    false, code, message, -1, shapeName, null, null,
                    FtbUltimineSupport.SelectionMode.STRICT_MUTATION, List.of(), details
            );
        }
    }
}

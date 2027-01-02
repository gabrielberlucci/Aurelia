package dev.aurelia.builder;

import com.google.gson.JsonObject;
import dev.aurelia.action.ActionRunner;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.knowledge.ModpackKnowledgeService;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.network.GhostPreviewPayload;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.ConfirmationManager;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.skills.SkillHostBridge;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Server-side coordinator for Aurelia's Building &amp; Schematics Engine:
 * manages {@link BlueprintStore}, {@link BuildCheckpointStore}, {@link BomCalculator},
 * {@link GhostPreviewPayload} broadcasts, {@link ConfirmationManager} preview gates,
 * and {@link BuildBlueprintAction} execution.
 */
public final class BlueprintManager {

    private static final String CONFIRM_OPERATION = "build_blueprint";

    private final MinecraftServer server;
    private final BlueprintStore store;
    private final BuildCheckpointStore checkpointStore;
    private final BridgeState bridgeState;
    private final SafetyGuard safetyGuard;
    private final ConfirmationManager confirmationManager;
    private final ActionRunner actionRunner;
    private final UnifiedStorageService storageService;
    private final WorldMemoryStore memoryStore;
    private final Supplier<ModpackKnowledgeService> knowledgeSupplier;

    private final BooleanSupplier enabledSupplier;
    private final IntSupplier maxBlocksSupplier;
    private final IntSupplier placeCooldownTicksSupplier;
    private final IntSupplier checkpointEveryBlocksSupplier;
    private final BooleanSupplier requirePreviewConfirmationSupplier;
    private final DoubleSupplier restockMaxDistanceSupplier;

    private final AtomicInteger nextPreviewSeq = new AtomicInteger(0);
    private final AtomicInteger nextBuildSeq = new AtomicInteger(0);

    @Nullable
    private volatile String activePreviewId;

    public BlueprintManager(
            MinecraftServer server,
            Path schematicsDir,
            Path checkpointsPath,
            BridgeState bridgeState,
            SafetyGuard safetyGuard,
            ConfirmationManager confirmationManager,
            ActionRunner actionRunner,
            UnifiedStorageService storageService,
            WorldMemoryStore memoryStore,
            Supplier<ModpackKnowledgeService> knowledgeSupplier,
            BooleanSupplier enabledSupplier,
            IntSupplier maxBlocksSupplier,
            IntSupplier placeCooldownTicksSupplier,
            IntSupplier checkpointEveryBlocksSupplier,
            BooleanSupplier requirePreviewConfirmationSupplier,
            DoubleSupplier restockMaxDistanceSupplier
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.store = new BlueprintStore(Objects.requireNonNull(schematicsDir, "schematicsDir"));
        this.checkpointStore = new BuildCheckpointStore(Objects.requireNonNull(checkpointsPath, "checkpointsPath"));
        this.checkpointStore.load();
        this.bridgeState = Objects.requireNonNull(bridgeState, "bridgeState");
        this.safetyGuard = Objects.requireNonNull(safetyGuard, "safetyGuard");
        this.confirmationManager = Objects.requireNonNull(confirmationManager, "confirmationManager");
        this.actionRunner = Objects.requireNonNull(actionRunner, "actionRunner");
        this.storageService = Objects.requireNonNull(storageService, "storageService");
        this.memoryStore = Objects.requireNonNull(memoryStore, "memoryStore");
        this.knowledgeSupplier = Objects.requireNonNull(knowledgeSupplier, "knowledgeSupplier");
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.maxBlocksSupplier = Objects.requireNonNull(maxBlocksSupplier, "maxBlocksSupplier");
        this.placeCooldownTicksSupplier = Objects.requireNonNull(placeCooldownTicksSupplier, "placeCooldownTicksSupplier");
        this.checkpointEveryBlocksSupplier = Objects.requireNonNull(checkpointEveryBlocksSupplier, "checkpointEveryBlocksSupplier");
        this.requirePreviewConfirmationSupplier = Objects.requireNonNull(requirePreviewConfirmationSupplier, "requirePreviewConfirmationSupplier");
        this.restockMaxDistanceSupplier = Objects.requireNonNull(restockMaxDistanceSupplier, "restockMaxDistanceSupplier");
    }

    public BlueprintStore store() {
        return store;
    }

    public BuildCheckpointStore checkpointStore() {
        return checkpointStore;
    }

    @Nullable
    public BuildBlueprintAction activeBuildAction() {
        return actionRunner.activeAction() instanceof BuildBlueprintAction b ? b : null;
    }

    public void flushOnShutdown() {
        flushOnShutdown(null);
    }

    public void flushOnShutdown(@Nullable SyntheticPlayer companion) {
        BuildBlueprintAction active = activeBuildAction();
        if (active != null) {
            active.pauseAndFlush(server, companion, "server_stopping");
        }
        checkpointStore.save();
    }

    public Map<String, Object> createBlueprint(BridgeState.BuildBlueprintCreateRequest request) {
        if (!enabledSupplier.getAsBoolean()) {
            return errorMap("builder_disabled", "Builder engine is disabled by config ([builder].enabled = false)");
        }
        try {
            JsonObject spec = request.spec();
            int maxBlocks = maxBlocksSupplier.getAsInt();
            Blueprint compiled = BlueprintPrimitiveCompiler.compile(spec, paletteResolver(), maxBlocks);
            store.saveBlueprint(compiled, request.overwrite());

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.putAll(compiled.metadata().toMap());
            out.put("filename", compiled.blueprintId() + ".blueprint.json");
            return out;
        } catch (IllegalArgumentException e) {
            return errorMap("invalid_blueprint", e.getMessage());
        } catch (IOException e) {
            return errorMap("io_error", "Failed to save blueprint: " + e.getMessage());
        }
    }

    public Map<String, Object> uploadSchematic(BridgeState.BuildSchematicUploadRequest request) {
        if (!enabledSupplier.getAsBoolean()) {
            return errorMap("builder_disabled", "Builder engine is disabled by config");
        }
        try {
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(request.contentBase64().trim());
            } catch (IllegalArgumentException e) {
                return errorMap("invalid_base64", "content_base64 is not valid Base64");
            }
            int maxBlocks = maxBlocksSupplier.getAsInt();
            Blueprint parsed = store.saveUploadedSchematic(
                    request.filename(), request.format(), decoded, request.overwrite(), maxBlocks
            );

            List<String> unloaded = findUnloadedBlocks(parsed);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.putAll(parsed.metadata().toMap());
            out.put("unloaded_blocks", unloaded);
            return out;
        } catch (IllegalArgumentException e) {
            return errorMap("invalid_schematic", e.getMessage());
        } catch (IOException e) {
            return errorMap("parse_error", "Failed to parse schematic: " + e.getMessage());
        }
    }

    public Map<String, Object> listSchematics(String format, String query, boolean includePalette) {
        try {
            List<BlueprintStore.BlueprintSummary> list = store.list(format, query, includePalette, maxBlocksSupplier.getAsInt());
            List<Map<String, Object>> serialized = new ArrayList<>(list.size());
            for (BlueprintStore.BlueprintSummary s : list) {
                serialized.add(s.toMap());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("count", serialized.size());
            out.put("schematics", serialized);
            return out;
        } catch (IllegalArgumentException e) {
            return errorMap("invalid_filter", e.getMessage());
        } catch (IOException e) {
            return errorMap("io_error", "Failed to list schematics: " + e.getMessage());
        }
    }

    public Map<String, Object> calculateBom(@Nullable SyntheticPlayer companion, BridgeState.BuildBomRequest request) {
        try {
            Optional<Blueprint> loaded = store.load(request.blueprintId(), maxBlocksSupplier.getAsInt());
            if (loaded.isEmpty()) {
                return errorMap("blueprint_not_found", "Unknown blueprint_id: " + request.blueprintId());
            }
            Blueprint transformed = loaded.get().transformed(request.rotation(), request.mirror(), request.paletteRemap());
            String dim = resolveDimension(request.dimension(), companion);
            ServerLevel level = resolveLevel(dim);
            BomCalculator.WorldStateDiff diff = (request.origin() != null && level != null)
                    ? buildWorldDiff(level, new BlockPos(request.origin().x(), request.origin().y(), request.origin().z()))
                    : null;

            BomCalculator.BomReport report = BomCalculator.calculate(
                    transformed,
                    this::resolveBlockItem,
                    itemId -> lookupStorageStock(companion, itemId, dim),
                    itemId -> safetyGuard.isRareItem(itemId, null),
                    request.suggestRemaps() ? (itemId -> suggestRemaps(companion, itemId, dim)) : null,
                    diff
            );
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.putAll(report.toMap());
            return out;
        } catch (IllegalArgumentException e) {
            return errorMap("invalid_request", e.getMessage());
        } catch (IOException e) {
            return errorMap("io_error", "Failed to load blueprint: " + e.getMessage());
        }
    }

    public Map<String, Object> previewBuild(@Nullable SyntheticPlayer companion, BridgeState.BuildPreviewRequest request) {
        if ("clear".equalsIgnoreCase(request.action())) {
            int notified = clearActivePreview();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("action", "clear");
            out.put("clients_notified", notified);
            return out;
        }

        if (!enabledSupplier.getAsBoolean()) {
            return errorMap("builder_disabled", "Builder engine is disabled by config");
        }
        if (request.blueprintId() == null || request.blueprintId().isBlank()) {
            return errorMap("missing_blueprint_id", "blueprint_id is required when action is 'show'");
        }
        if (request.origin() == null) {
            return errorMap("missing_origin", "origin {x, y, z} is required when action is 'show'");
        }

        try {
            Optional<Blueprint> loaded = store.load(request.blueprintId(), maxBlocksSupplier.getAsInt());
            if (loaded.isEmpty()) {
                return errorMap("blueprint_not_found", "Unknown blueprint_id: " + request.blueprintId());
            }
            Blueprint transformed = loaded.get().transformed(request.rotation(), request.mirror(), request.paletteRemap());
            String dim = resolveDimension(request.dimension(), companion);
            ServerLevel level = resolveLevel(dim);
            if (level == null) {
                return errorMap("unknown_dimension", "Dimension '" + dim + "' is not loaded");
            }
            BlockPos origin = new BlockPos(request.origin().x(), request.origin().y(), request.origin().z());

            // SafetyGuard foreign FTB Chunks claim check across the entire blueprint footprint
            SafetyGuard.SafetyDecision claimCheck = checkClaimsForBlueprint(transformed, dim, origin);
            if (!claimCheck.allowed()) {
                Map<String, Object> err = errorMap(claimCheck.code(), claimCheck.reason());
                err.put("hard_denied", claimCheck.hardDenied());
                return err;
            }

            BomCalculator.WorldStateDiff diff = buildWorldDiff(level, origin);
            BomCalculator.BomReport bom = BomCalculator.calculate(
                    transformed,
                    this::resolveBlockItem,
                    itemId -> lookupStorageStock(companion, itemId, dim),
                    itemId -> safetyGuard.isRareItem(itemId, null),
                    null,
                    diff
            );

            String previewId = "prv-" + nextPreviewSeq.incrementAndGet();
            this.activePreviewId = previewId;

            boolean requiresConfirmation = requirePreviewConfirmationSupplier.getAsBoolean() && !bridgeState.isTrustedMode();
            String confirmationId = "";
            if (requiresConfirmation) {
                String scopeKey = buildScopeKey(transformed.blueprintId(), dim, origin, transformed.contentHash());
                String summary = String.format(
                        "Build '%s' (%dx%dx%d, %d blocks) at (%d, %d, %d) in %s",
                        transformed.blueprintId(), transformed.sizeX(), transformed.sizeY(), transformed.sizeZ(),
                        transformed.blockCount(), origin.getX(), origin.getY(), origin.getZ(), dim
                );
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("blueprint_id", transformed.blueprintId());
                details.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
                details.put("dimension", dim);
                details.put("preview_id", previewId);
                ConfirmationManager.ConfirmationRequest req = confirmationManager.createRequest(
                        CONFIRM_OPERATION, summary, scopeKey, details, null
                );
                confirmationId = req.id();
                broadcastChatSummary(summary, confirmationId, bom);
            }

            List<GhostPreviewPayload.BlockEntry> entries = new ArrayList<>(transformed.blockCount());
            for (Blueprint.BlueprintBlock block : transformed.blocks()) {
                BomCalculator.CellDiff d = diff.inspect(block.x(), block.y(), block.z(), transformed.stateAt(block));
                int flag = switch (d) {
                    case ALREADY_MATCHING -> GhostPreviewPayload.BlockEntry.FLAG_PLACED;
                    case OBSTRUCTION -> GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION;
                    case AIR_OR_REPLACEABLE -> GhostPreviewPayload.BlockEntry.FLAG_PENDING;
                };
                entries.add(new GhostPreviewPayload.BlockEntry(
                        block.x(), block.y(), block.z(), flag, transformed.stateAt(block)
                ));
            }

            List<GhostPreviewPayload> chunks = GhostPreviewPayload.chunkShowPayloads(
                    previewId, dim,
                    origin.getX(), origin.getY(), origin.getZ(),
                    transformed.sizeX(), transformed.sizeY(), transformed.sizeZ(),
                    confirmationId, entries
            );
            int notified = countRealPlayersWithChannel();
            for (GhostPreviewPayload chunk : chunks) {
                AureliaPayloads.broadcastToRealPlayers(server, chunk);
            }

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("action", "show");
            out.put("preview_id", previewId);
            out.put("blueprint_id", transformed.blueprintId());
            out.put("dimension", dim);
            out.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
            out.put("dimensions", Map.of("x", transformed.sizeX(), "y", transformed.sizeY(), "z", transformed.sizeZ()));
            out.put("requires_confirmation", requiresConfirmation);
            out.put("confirmation_id", confirmationId.isEmpty() ? null : confirmationId);
            out.put("clients_notified", notified);
            out.put("chunks_sent", chunks.size());
            out.put("bom_summary", bom.toSummaryMap());
            return out;
        } catch (IllegalArgumentException e) {
            return errorMap("invalid_request", e.getMessage());
        } catch (IOException e) {
            return errorMap("io_error", "Failed to load blueprint: " + e.getMessage());
        }
    }

    public Map<String, Object> executeBuild(SyntheticPlayer companion, BridgeState.BuildExecuteRequest request) {
        if (!enabledSupplier.getAsBoolean()) {
            return errorMap("builder_disabled", "Builder engine is disabled by config");
        }
        try {
            BuildCheckpointStore.BuildCheckpoint resumed = null;
            String blueprintId;
            String dim;
            BlockPos origin;
            int rotation;
            String mirror;
            boolean clearObstructions;
            Map<String, String> remap;
            String buildId;

            if (request.resumeBuildId() != null && !request.resumeBuildId().isBlank()) {
                Optional<BuildCheckpointStore.BuildCheckpoint> opt = checkpointStore.get(request.resumeBuildId());
                if (opt.isEmpty()) {
                    return errorMap("checkpoint_not_found", "Unknown build_id: " + request.resumeBuildId());
                }
                resumed = opt.get();
                if (BuildCheckpointStore.STATUS_COMPLETED.equals(resumed.status())) {
                    return errorMap("already_completed", "Build '" + resumed.buildId() + "' is already completed");
                }
                buildId = resumed.buildId();
                blueprintId = resumed.blueprintId();
                dim = resumed.dimension();
                origin = new BlockPos(resumed.originX(), resumed.originY(), resumed.originZ());
                rotation = resumed.rotation();
                mirror = resumed.mirror();
                clearObstructions = resumed.clearObstructions();
                remap = resumed.paletteRemap();
            } else {
                if (request.blueprintId() == null || request.blueprintId().isBlank()) {
                    return errorMap("missing_blueprint_id", "Provide either blueprint_id or resume_build_id");
                }
                if (request.origin() == null) {
                    return errorMap("missing_origin", "origin {x, y, z} is required to start a new build");
                }
                buildId = "bld-" + System.currentTimeMillis() % 1_000_000L + "-" + nextBuildSeq.incrementAndGet();
                blueprintId = request.blueprintId();
                dim = resolveDimension(request.dimension(), companion);
                origin = new BlockPos(request.origin().x(), request.origin().y(), request.origin().z());
                rotation = request.rotation();
                mirror = request.mirror();
                clearObstructions = request.clearObstructions();
                remap = request.paletteRemap();
            }

            Optional<Blueprint> loaded = store.load(blueprintId, maxBlocksSupplier.getAsInt());
            if (loaded.isEmpty()) {
                return errorMap("blueprint_not_found", "Unknown blueprint_id: " + blueprintId);
            }
            Blueprint transformed = loaded.get().transformed(rotation, mirror, remap);

            ServerLevel level = resolveLevel(dim);
            if (level == null) {
                return errorMap("unknown_dimension", "Dimension '" + dim + "' is not loaded");
            }

            // Hard-deny foreign FTB Chunks claims
            SafetyGuard.SafetyDecision claimCheck = checkClaimsForBlueprint(transformed, dim, origin);
            if (!claimCheck.allowed()) {
                Map<String, Object> err = errorMap(claimCheck.code(), claimCheck.reason());
                err.put("hard_denied", claimCheck.hardDenied());
                return err;
            }

            // Reject if any unmapped unloaded blocks remain
            List<String> unloaded = findUnloadedBlocks(transformed);
            if (!unloaded.isEmpty()) {
                Map<String, Object> err = errorMap("unloaded_blocks",
                        "Blueprint contains blocks not present in the current modpack; apply palette_remap first.");
                err.put("unloaded_blocks", unloaded);
                return err;
            }

            // Confirmation gate (skipped on resume if already started, or when trust is on / gate disabled)
            if (resumed == null && requirePreviewConfirmationSupplier.getAsBoolean() && !bridgeState.isTrustedMode()) {
                String scopeKey = buildScopeKey(transformed.blueprintId(), dim, origin, transformed.contentHash());
                if (!confirmationManager.isApproved(request.confirmationId(), scopeKey)) {
                    Map<String, Object> err = errorMap("confirmation_required",
                            "Preview confirmation required before building. Call POST /build/preview and have the player confirm, or enable /aurelia trust on.");
                    err.put("requires_confirmation", true);
                    return err;
                }
            }

            BuildBlueprintAction action = new BuildBlueprintAction(
                    actionRunner.allocateActionId(),
                    buildId,
                    transformed,
                    dim,
                    origin,
                    rotation,
                    mirror,
                    clearObstructions,
                    remap,
                    activePreviewId != null ? activePreviewId : "",
                    request.confirmationId(),
                    checkpointStore,
                    storageService,
                    memoryStore,
                    bridgeState.eventQueue(),
                    placeCooldownTicksSupplier.getAsInt(),
                    checkpointEveryBlocksSupplier.getAsInt(),
                    restockMaxDistanceSupplier.getAsDouble(),
                    resumed
            );
            ActionRunner.StartResult started = actionRunner.start(action, companion);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("build_id", buildId);
            out.put("action_id", started.actionId());
            out.put("blueprint_id", transformed.blueprintId());
            out.put("resumed", resumed != null);
            out.put("dimension", dim);
            out.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
            out.put("total_blocks", transformed.blockCount());
            out.put("event_id", started.eventId());
            return out;
        } catch (IllegalArgumentException e) {
            return errorMap("invalid_request", e.getMessage());
        } catch (IOException e) {
            return errorMap("io_error", "Failed to load blueprint: " + e.getMessage());
        }
    }

    /**
     * Result of preparing a skill-initiated blueprint build without replacing {@code SkillRunAction}
     * in {@link ActionRunner}. Either {@code immediateResult} is non-null (error or
     * {@code confirmation_required}) or {@code action} is ready to tick inside {@code ActionBackedOperation}.
     */
    public record SkillBuildPrepResult(
            @Nullable BuildBlueprintAction action,
            @Nullable Map<String, Object> immediateResult
    ) {
    }

    /**
     * Prepares a {@link BuildBlueprintAction} for execution inside a Lua skill coroutine without
     * calling {@code actionRunner.start(...)}. Enforces FTB Chunks claim hard-denials, unloaded-block
     * checks, and the configurable {@code [skills].directBlueprintMaxBlocks} confirmation threshold.
     */
    public SkillBuildPrepResult prepareSkillBuild(
            SyntheticPlayer companion,
            SkillHostBridge.BuildBlueprintSpec spec,
            int directBlueprintMaxBlocks,
            boolean trustedMode
    ) {
        if (!enabledSupplier.getAsBoolean()) {
            return new SkillBuildPrepResult(null, skillErrorMap(
                    "builder_disabled", "Builder engine is disabled by config ([builder].enabled = false)"
            ));
        }
        try {
            int maxBlocks = maxBlocksSupplier.getAsInt();
            Blueprint base;
            if (spec.inlineBlueprint() != null) {
                base = BlueprintPrimitiveCompiler.compile(spec.inlineBlueprint(), paletteResolver(), maxBlocks);
            } else if (spec.blueprintId() != null && !spec.blueprintId().isBlank()) {
                Optional<Blueprint> loaded = store.load(spec.blueprintId(), maxBlocks);
                if (loaded.isEmpty()) {
                    return new SkillBuildPrepResult(null, skillErrorMap(
                            "blueprint_not_found", "Unknown blueprint_id: " + spec.blueprintId()
                    ));
                }
                base = loaded.get();
            } else {
                return new SkillBuildPrepResult(null, skillErrorMap(
                        "missing_blueprint", "Provide either blueprint_id or inline_blueprint"
                ));
            }

            Blueprint transformed = base.transformed(spec.rotation(), spec.mirror(), spec.paletteRemap());
            String dim = resolveDimension(spec.dimension(), companion);
            ServerLevel level = resolveLevel(dim);
            if (level == null) {
                return new SkillBuildPrepResult(null, skillErrorMap(
                        "unknown_dimension", "Dimension '" + dim + "' is not loaded"
                ));
            }
            BlockPos origin = new BlockPos(spec.origin().x(), spec.origin().y(), spec.origin().z());

            // Hard-deny foreign FTB Chunks claims
            SafetyGuard.SafetyDecision claimCheck = checkClaimsForBlueprint(transformed, dim, origin);
            if (!claimCheck.allowed()) {
                Map<String, Object> err = skillErrorMap(claimCheck.code(), claimCheck.reason());
                err.put("hard_denied", claimCheck.hardDenied());
                return new SkillBuildPrepResult(null, err);
            }

            // Reject if any unmapped unloaded blocks remain
            List<String> unloaded = findUnloadedBlocks(transformed);
            if (!unloaded.isEmpty()) {
                Map<String, Object> err = skillErrorMap(
                        "unloaded_blocks",
                        "Blueprint contains blocks not present in the current modpack; apply palette_remap first."
                );
                err.put("unloaded_blocks", unloaded);
                return new SkillBuildPrepResult(null, err);
            }

            String scopeKey = buildScopeKey(transformed.blueprintId(), dim, origin, transformed.contentHash());
            boolean confirmationApproved = confirmationManager.isApproved(spec.confirmationId(), scopeKey);
            boolean requireConfirm = requirePreviewConfirmationSupplier.getAsBoolean();
            boolean allowDirect = SkillHostBridge.allowDirectBlueprint(
                    transformed.blockCount(),
                    directBlueprintMaxBlocks,
                    trustedMode,
                    requireConfirm,
                    confirmationApproved
            );

            if (!allowDirect) {
                BomCalculator.WorldStateDiff diff = buildWorldDiff(level, origin);
                BomCalculator.BomReport bom = BomCalculator.calculate(
                        transformed,
                        this::resolveBlockItem,
                        itemId -> lookupStorageStock(companion, itemId, dim),
                        itemId -> safetyGuard.isRareItem(itemId, null),
                        null,
                        diff
                );
                String previewId = "prv-" + nextPreviewSeq.incrementAndGet();
                this.activePreviewId = previewId;
                String summary = String.format(
                        "Skill build '%s' (%dx%dx%d, %d blocks) at (%d, %d, %d) in %s",
                        transformed.blueprintId(), transformed.sizeX(), transformed.sizeY(), transformed.sizeZ(),
                        transformed.blockCount(), origin.getX(), origin.getY(), origin.getZ(), dim
                );
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("blueprint_id", transformed.blueprintId());
                details.put("origin", Map.of("x", origin.getX(), "y", origin.getY(), "z", origin.getZ()));
                details.put("dimension", dim);
                details.put("preview_id", previewId);
                details.put("total_blocks", transformed.blockCount());
                details.put("direct_limit", directBlueprintMaxBlocks);
                ConfirmationManager.ConfirmationRequest req = confirmationManager.createRequest(
                        CONFIRM_OPERATION, summary, scopeKey, details, null
                );
                String confirmationId = req.id();
                broadcastChatSummary(summary, confirmationId, bom);

                List<GhostPreviewPayload.BlockEntry> entries = new ArrayList<>(transformed.blockCount());
                for (Blueprint.BlueprintBlock block : transformed.blocks()) {
                    BomCalculator.CellDiff d = diff.inspect(block.x(), block.y(), block.z(), transformed.stateAt(block));
                    int flag = switch (d) {
                        case ALREADY_MATCHING -> GhostPreviewPayload.BlockEntry.FLAG_PLACED;
                        case OBSTRUCTION -> GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION;
                        case AIR_OR_REPLACEABLE -> GhostPreviewPayload.BlockEntry.FLAG_PENDING;
                    };
                    entries.add(new GhostPreviewPayload.BlockEntry(
                        block.x(), block.y(), block.z(), flag, transformed.stateAt(block)
                ));
                }
                List<GhostPreviewPayload> chunks = GhostPreviewPayload.chunkShowPayloads(
                        previewId, dim,
                        origin.getX(), origin.getY(), origin.getZ(),
                        transformed.sizeX(), transformed.sizeY(), transformed.sizeZ(),
                        confirmationId, entries
                );
                for (GhostPreviewPayload chunk : chunks) {
                    AureliaPayloads.broadcastToRealPlayers(server, chunk);
                }

                Map<String, Object> confirmRes = new LinkedHashMap<>();
                confirmRes.put("ok", false);
                confirmRes.put("error", "confirmation_required");
                confirmRes.put("reason", "Blueprint has " + transformed.blockCount()
                        + " blocks (direct skill limit is " + directBlueprintMaxBlocks
                        + "). Ghost Preview sent; approve confirmation or enable /aurelia trust on.");
                confirmRes.put("requires_confirmation", true);
                confirmRes.put("preview_id", previewId);
                confirmRes.put("confirmation_id", confirmationId);
                confirmRes.put("total_blocks", transformed.blockCount());
                confirmRes.put("direct_limit", directBlueprintMaxBlocks);
                ErrorHintPolicy.attachHint(confirmRes, "confirmation_required");
                return new SkillBuildPrepResult(null, confirmRes);
            }

            String buildId = "skill-bld-" + System.currentTimeMillis() % 1_000_000L + "-" + nextBuildSeq.incrementAndGet();
            BuildBlueprintAction action = new BuildBlueprintAction(
                    "skill-build",
                    buildId,
                    transformed,
                    dim,
                    origin,
                    spec.rotation(),
                    spec.mirror(),
                    spec.clearObstructions(),
                    spec.paletteRemap(),
                    activePreviewId != null ? activePreviewId : "",
                    spec.confirmationId(),
                    checkpointStore,
                    storageService,
                    memoryStore,
                    bridgeState.eventQueue(),
                    placeCooldownTicksSupplier.getAsInt(),
                    checkpointEveryBlocksSupplier.getAsInt(),
                    restockMaxDistanceSupplier.getAsDouble(),
                    null
            );
            return new SkillBuildPrepResult(action, null);
        } catch (IllegalArgumentException e) {
            return new SkillBuildPrepResult(null, skillErrorMap("invalid_request", e.getMessage()));
        } catch (IOException e) {
            return new SkillBuildPrepResult(null, skillErrorMap("io_error", "Failed to load blueprint: " + e.getMessage()));
        }
    }

    private static Map<String, Object> skillErrorMap(String errorCode, String reason) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("error", errorCode);
        map.put("reason", reason != null ? reason : errorCode);
        ErrorHintPolicy.attachHint(map, errorCode);
        return map;
    }

    public Map<String, Object> getCheckpoint(@Nullable String buildId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        if (buildId != null && !buildId.isBlank()) {
            Optional<BuildCheckpointStore.BuildCheckpoint> cp = checkpointStore.get(buildId);
            if (cp.isEmpty()) {
                return errorMap("checkpoint_not_found", "Unknown build_id: " + buildId);
            }
            out.put("checkpoint", cp.get().toPublicMap());
            return out;
        }
        BuildBlueprintAction active = activeBuildAction();
        out.put("active_build_id", active != null ? active.buildId() : null);
        List<Map<String, Object>> list = new ArrayList<>();
        for (BuildCheckpointStore.BuildCheckpoint cp : checkpointStore.listAll()) {
            list.add(cp.toPublicMap());
        }
        out.put("count", list.size());
        out.put("checkpoints", list);
        return out;
    }

    public int clearActivePreview() {
        String prev = this.activePreviewId;
        this.activePreviewId = null;
        int notified = countRealPlayersWithChannel();
        AureliaPayloads.broadcastToRealPlayers(server, GhostPreviewPayload.clearPayload(prev));
        return notified;
    }

    public Map<String, Object> sendPreviewViewOptions(
            @Nullable ServerPlayer player,
            @Nullable String layerMode,
            @Nullable Integer layerY,
            @Nullable Integer layerDelta,
            @Nullable String renderMode
    ) {
        if (player == null) {
            return errorMap("player_required", "Ghost preview view commands must be run by an in-game player.");
        }
        String previewId = this.activePreviewId;
        if (previewId == null || previewId.isBlank()) {
            return errorMap("no_active_preview", "No active ghost preview to adjust.");
        }
        boolean hasChannel = false;
        if (player.connection != null) {
            try {
                hasChannel = player.connection.hasChannel(GhostPreviewPayload.TYPE);
            } catch (Throwable ignored) {
            }
        }
        if (!hasChannel) {
            return errorMap("client_channel_missing", "Your client does not have the optional Aurelia ghost preview channel.");
        }
        GhostPreviewPayload payload = GhostPreviewPayload.viewOptionsPayload(layerMode, layerY, layerDelta, renderMode);
        AureliaPayloads.sendToRealPlayer(player, payload);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("preview_id", previewId);
        return out;
    }

    public Map<String, Object> pauseActiveBuild() {
        return pauseActiveBuild(null);
    }

    public Map<String, Object> pauseActiveBuild(@Nullable SyntheticPlayer companion) {
        BuildBlueprintAction active = activeBuildAction();
        if (active == null) {
            return errorMap("no_active_build", "No build is currently running.");
        }
        BuildCheckpointStore.BuildCheckpoint cp = active.pauseAndFlush(server, companion, "command_pause");
        actionRunner.stop(companion, "build_paused");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("checkpoint", cp != null ? cp.toPublicMap() : null);
        return out;
    }

    public Map<String, Object> cancelActiveBuild() {
        return cancelActiveBuild(null);
    }

    public Map<String, Object> cancelActiveBuild(@Nullable SyntheticPlayer companion) {
        BuildBlueprintAction active = activeBuildAction();
        if (active == null) {
            return errorMap("no_active_build", "No build is currently running.");
        }
        String id = active.buildId();
        active.cancelAndFlush(server, companion, "command_cancel");
        actionRunner.stop(companion, "build_cancelled");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("build_id", id);
        out.put("status", BuildCheckpointStore.STATUS_CANCELLED);
        return out;
    }

    private SafetyGuard.SafetyDecision checkClaimsForBlueprint(Blueprint bp, String dim, BlockPos origin) {
        // Sample full bounding corners and every placed block for zero foreign-claim overlap
        for (Blueprint.BlueprintBlock block : bp.blocks()) {
            int wx = origin.getX() + block.x();
            int wy = origin.getY() + block.y();
            int wz = origin.getZ() + block.z();
            String blockId = BlockStateTransform.extractBlockId(bp.stateAt(block));
            SafetyGuard.SafetyDecision decision = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.PLACE, dim, wx, wy, wz, blockId, false, null
            );
            if (decision.hardDenied()) {
                return decision;
            }
        }
        return SafetyGuard.SafetyDecision.allow("allowed", "No foreign claim overlap");
    }

    private List<String> findUnloadedBlocks(Blueprint bp) {
        List<String> unloaded = new ArrayList<>();
        for (String entry : bp.palette()) {
            if (Blueprint.isAirOrVoid(entry)) {
                continue;
            }
            String blockId = BlockStateTransform.extractBlockId(entry);
            ResourceLocation rl = ResourceLocation.tryParse(blockId);
            if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
                if (!unloaded.contains(blockId)) {
                    unloaded.add(blockId);
                }
            }
        }
        return unloaded;
    }

    private BomCalculator.ResolvedItem resolveBlockItem(String canonicalState) {
        BlockStateTransform.ParsedState parsed = BlockStateTransform.parse(canonicalState);
        ResourceLocation rl = ResourceLocation.tryParse(parsed.blockId());
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
            return new BomCalculator.ResolvedItem(false, parsed.blockId(), 0);
        }
        Block block = BuiltInRegistries.BLOCK.get(rl);
        Item item = block.asItem();
        if (item == Items.AIR) {
            return new BomCalculator.ResolvedItem(true, "minecraft:air", 0);
        }
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        int count = BomCalculator.requiredCountForProperties(parsed.blockId(), parsed.properties());
        return new BomCalculator.ResolvedItem(true, itemId, count);
    }

    private BomCalculator.StockSnapshot lookupStorageStock(@Nullable SyntheticPlayer companion, String itemId, String dimension) {
        UnifiedStorageService.SearchResponse res = storageService.search(
                companion,
                new UnifiedStorageService.SearchRequest(itemId, dimension, null, UnifiedStorageService.CANONICAL_TIERS, 200)
        );
        int exactTotal = 0;
        Map<String, Integer> byTier = new LinkedHashMap<>();
        for (UnifiedStorageService.SearchMatchEntry m : res.matches()) {
            if (m.itemId().equalsIgnoreCase(itemId)) {
                exactTotal += m.count();
                byTier.merge(m.tier(), m.count(), Integer::sum);
            }
        }
        return new BomCalculator.StockSnapshot(exactTotal, byTier);
    }

    @SuppressWarnings("unchecked")
    private List<String> suggestRemaps(@Nullable SyntheticPlayer companion, String itemId, String dimension) {
        ModpackKnowledgeService ks = knowledgeSupplier.get();
        if (ks == null) {
            return List.of();
        }
        Map<String, Object> lookup = ks.queryBlockPalette(new BridgeState.BlockPaletteRequest(
                null, null, null, null, null, null, null, null, null, null, null, null, itemId, 1
        ));
        List<Map<String, Object>> blocks = (List<Map<String, Object>>) lookup.get("blocks");
        if (blocks == null || blocks.isEmpty()) {
            return List.of();
        }
        Map<String, Object> target = blocks.get(0);
        String hex = (String) target.get("hex");
        String shape = (String) target.get("shape_class");
        if (hex == null || hex.isBlank()) {
            return List.of();
        }
        Map<String, Object> similar = ks.queryBlockPalette(new BridgeState.BlockPaletteRequest(
                hex, 40.0, null, null, null, null, null, null, shape, null, null, true, null, 8
        ));
        List<Map<String, Object>> candidates = (List<Map<String, Object>>) similar.get("blocks");
        if (candidates == null) {
            return List.of();
        }
        List<String> inStock = new ArrayList<>();
        List<String> others = new ArrayList<>();
        for (Map<String, Object> c : candidates) {
            String cid = (String) c.get("block_id");
            if (cid == null || cid.equalsIgnoreCase(itemId)) {
                continue;
            }
            BomCalculator.StockSnapshot s = lookupStorageStock(companion, cid, dimension);
            if (s.total() > 0) {
                inStock.add(cid);
            } else {
                others.add(cid);
            }
        }
        List<String> out = new ArrayList<>(inStock);
        out.addAll(others);
        return out.size() > 3 ? List.copyOf(out.subList(0, 3)) : List.copyOf(out);
    }

    private BlueprintPrimitiveCompiler.PaletteResolver paletteResolver() {
        return lookup -> {
            ModpackKnowledgeService ks = knowledgeSupplier.get();
            if (ks != null && (lookup.colorHex() != null || lookup.hueMin() != null || lookup.shape() != null)) {
                try {
                    Map<String, Object> res = ks.queryBlockPalette(new BridgeState.BlockPaletteRequest(
                            lookup.colorHex(), 50.0,
                            lookup.hueMin(), lookup.hueMax(),
                            null, null, null, null,
                            lookup.shape(), null, lookup.modId(), true, null, 1
                    ));
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> blocks = (List<Map<String, Object>>) res.get("blocks");
                    if (blocks != null && !blocks.isEmpty()) {
                        String picked = (String) blocks.get(0).get("block_id");
                        if (picked != null && !picked.isBlank()) {
                            return BlockStateTransform.canonicalize(picked);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            return (lookup.fallback() != null && !lookup.fallback().isBlank())
                    ? BlockStateTransform.canonicalize(lookup.fallback())
                    : "minecraft:stone";
        };
    }

    private BomCalculator.WorldStateDiff buildWorldDiff(ServerLevel level, BlockPos origin) {
        return (relX, relY, relZ, expectedState) -> {
            BlockPos pos = origin.offset(relX, relY, relZ);
            if (!level.isLoaded(pos)) {
                return BomCalculator.CellDiff.AIR_OR_REPLACEABLE;
            }
            BlockState target = BuildBlueprintAction.resolveMinecraftBlockState(expectedState);
            BlockState world = level.getBlockState(pos);
            if (target != null && BuildBlueprintAction.statesMatch(world, target, expectedState)) {
                return BomCalculator.CellDiff.ALREADY_MATCHING;
            }
            if (world.isAir() || world.canBeReplaced()) {
                return BomCalculator.CellDiff.AIR_OR_REPLACEABLE;
            }
            return BomCalculator.CellDiff.OBSTRUCTION;
        };
    }

    private void broadcastChatSummary(String summary, String confirmationId, BomCalculator.BomReport bom) {
        String msg = String.format(
                "[Muse] Preview ready: %s | remaining=%d, missing_types=%d. Reply 'yes' or run /aurelia confirm %s",
                summary,
                bom.remainingBlocks(),
                bom.toSummaryMap().get("missing_item_types"),
                confirmationId
        );
        for (var player : server.getPlayerList().getPlayers()) {
            player.sendSystemMessage(Component.literal(msg));
        }
    }

    private int countRealPlayersWithChannel() {
        int count = 0;
        for (var player : server.getPlayerList().getPlayers()) {
            if (!(player instanceof SyntheticPlayer) && player.connection != null) {
                try {
                    if (player.connection.hasChannel(GhostPreviewPayload.TYPE)) {
                        count++;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return count;
    }

    private static String buildScopeKey(String blueprintId, String dimension, BlockPos origin, String hash) {
        String shortHash = (hash != null && hash.length() >= 12) ? hash.substring(0, 12) : (hash == null ? "" : hash);
        return "build:" + blueprintId + ":" + dimension + ":" + origin.getX() + "," + origin.getY() + "," + origin.getZ() + ":" + shortHash;
    }

    private String resolveDimension(@Nullable String requested, @Nullable SyntheticPlayer companion) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim().toLowerCase(Locale.ROOT);
        }
        if (companion != null) {
            return companion.serverLevel().dimension().location().toString();
        }
        return server.overworld().dimension().location().toString();
    }

    @Nullable
    private ServerLevel resolveLevel(String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static Map<String, Object> errorMap(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("code", code);
        map.put("error", message);
        ErrorHintPolicy.attachHint(map, code);
        return map;
    }
}

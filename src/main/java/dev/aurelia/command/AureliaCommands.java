package dev.aurelia.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.aurelia.autonomy.OpportunityItem;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.knowledge.ModpackKnowledgeService;
import dev.aurelia.player.CompanionSessionManager;
import dev.aurelia.safety.ConfirmationManager;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Registers the {@code /aurelia} Brigadier command tree.
 */
public final class AureliaCommands {

    private static final SuggestionProvider<CommandSourceStack> AUTONOMY_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(
                    List.of("off", "assist", "partner"),
                    builder
            );

    private static final SuggestionProvider<CommandSourceStack> TRUST_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(
                    List.of("on", "off", "status"),
                    builder
            );

    private static final SuggestionProvider<CommandSourceStack> PREVIEW_MODE_SUGGESTIONS =
            (context, builder) -> SharedSuggestionProvider.suggest(
                    List.of("models", "boxes"),
                    builder
            );

    private AureliaCommands() {
    }

    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            Supplier<BridgeState> stateSupplier,
            Supplier<CompanionSessionManager> sessionSupplier
    ) {
        register(dispatcher, stateSupplier, sessionSupplier, () -> null);
    }

    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            Supplier<BridgeState> stateSupplier,
            Supplier<CompanionSessionManager> sessionSupplier,
            Supplier<ModpackKnowledgeService> knowledgeSupplier
    ) {
        dispatcher.register(
                Commands.literal("aurelia")
                        .then(Commands.literal("status")
                                .executes(context -> executeStatus(context.getSource(), stateSupplier.get(), sessionSupplier.get())))
                        .then(Commands.literal("vision")
                                .executes(context -> executeVisionStatus(context.getSource(), sessionSupplier.get()))
                                .then(Commands.literal("status")
                                        .executes(context -> executeVisionStatus(context.getSource(), sessionSupplier.get())))
                                .then(Commands.literal("enable")
                                        .requires(src -> src.hasPermission(2))
                                        .executes(context -> executeVisionToggle(context.getSource(), sessionSupplier.get(), true)))
                                .then(Commands.literal("disable")
                                        .requires(src -> src.hasPermission(2))
                                        .executes(context -> executeVisionToggle(context.getSource(), sessionSupplier.get(), false))))
                        .then(Commands.literal("knowledge")
                                .executes(context -> executeKnowledgeStatus(context.getSource(), knowledgeSupplier.get()))
                                .then(Commands.literal("status")
                                        .executes(context -> executeKnowledgeStatus(context.getSource(), knowledgeSupplier.get())))
                                .then(Commands.literal("rebuild")
                                        .requires(src -> src.hasPermission(2))
                                        .executes(context -> executeKnowledgeRebuild(context.getSource(), knowledgeSupplier.get()))))
                        .then(Commands.literal("skills")
                                .executes(context -> executeSkillsStatus(context.getSource(), sessionSupplier.get()))
                                .then(Commands.literal("list")
                                        .executes(context -> executeSkillsList(context.getSource(), sessionSupplier.get())))
                                .then(Commands.literal("status")
                                        .executes(context -> executeSkillsStatus(context.getSource(), sessionSupplier.get())))
                                .then(Commands.literal("stop")
                                        .executes(context -> executeSkillsStop(context.getSource(), sessionSupplier.get()))))
                        .then(Commands.literal("build")
                                .executes(context -> executeBuildStatus(context.getSource(), sessionSupplier.get()))
                                .then(Commands.literal("status")
                                        .executes(context -> executeBuildStatus(context.getSource(), sessionSupplier.get())))
                                .then(Commands.literal("preview")
                                        .then(Commands.literal("clear")
                                                .executes(context -> executeBuildPreviewClear(context.getSource(), sessionSupplier.get())))
                                        .then(Commands.literal("layer")
                                                .then(Commands.literal("all")
                                                        .executes(context -> executeBuildPreviewLayer(context.getSource(), sessionSupplier.get(), "all", null, null)))
                                                .then(Commands.literal("up")
                                                        .executes(context -> executeBuildPreviewLayer(context.getSource(), sessionSupplier.get(), null, null, 1)))
                                                .then(Commands.literal("down")
                                                        .executes(context -> executeBuildPreviewLayer(context.getSource(), sessionSupplier.get(), null, null, -1)))
                                                .then(Commands.literal("single")
                                                        .executes(context -> executeBuildPreviewLayer(context.getSource(), sessionSupplier.get(), "single", null, null))
                                                        .then(Commands.argument("y", IntegerArgumentType.integer(0, 256))
                                                                .executes(context -> executeBuildPreviewLayer(
                                                                        context.getSource(),
                                                                        sessionSupplier.get(),
                                                                        "single",
                                                                        IntegerArgumentType.getInteger(context, "y"),
                                                                        null
                                                                ))))
                                                .then(Commands.literal("upto")
                                                        .executes(context -> executeBuildPreviewLayer(context.getSource(), sessionSupplier.get(), "upto", null, null))
                                                        .then(Commands.argument("y", IntegerArgumentType.integer(0, 256))
                                                                .executes(context -> executeBuildPreviewLayer(
                                                                        context.getSource(),
                                                                        sessionSupplier.get(),
                                                                        "upto",
                                                                        IntegerArgumentType.getInteger(context, "y"),
                                                                        null
                                                                )))))
                                        .then(Commands.literal("mode")
                                                .then(Commands.argument("render_mode", StringArgumentType.word())
                                                        .suggests(PREVIEW_MODE_SUGGESTIONS)
                                                        .executes(context -> executeBuildPreviewMode(
                                                                context.getSource(),
                                                                sessionSupplier.get(),
                                                                StringArgumentType.getString(context, "render_mode")
                                                        )))))
                                .then(Commands.literal("pause")
                                        .executes(context -> executeBuildPause(context.getSource(), sessionSupplier.get())))
                                .then(Commands.literal("resume")
                                        .executes(context -> executeBuildResume(context.getSource(), sessionSupplier.get(), null))
                                        .then(Commands.argument("build_id", StringArgumentType.word())
                                                .executes(context -> executeBuildResume(
                                                        context.getSource(),
                                                        sessionSupplier.get(),
                                                        StringArgumentType.getString(context, "build_id")
                                                ))))
                                .then(Commands.literal("cancel")
                                        .executes(context -> executeBuildCancel(context.getSource(), sessionSupplier.get()))))
                        .then(Commands.literal("autonomy")
                                .then(Commands.literal("snapshot")
                                        .executes(context -> executeAutonomySnapshot(
                                                context.getSource(),
                                                stateSupplier.get(),
                                                sessionSupplier.get()
                                        )))
                                .then(Commands.argument("mode", StringArgumentType.word())
                                        .suggests(AUTONOMY_SUGGESTIONS)
                                        .executes(context -> executeAutonomy(
                                                context.getSource(),
                                                stateSupplier.get(),
                                                StringArgumentType.getString(context, "mode")
                                        ))))
                        .then(Commands.literal("trust")
                                .executes(context -> executeTrust(context.getSource(), stateSupplier.get(), "status"))
                                .then(Commands.argument("state", StringArgumentType.word())
                                        .suggests(TRUST_SUGGESTIONS)
                                        .executes(context -> executeTrust(
                                                context.getSource(),
                                                stateSupplier.get(),
                                                StringArgumentType.getString(context, "state")
                                        ))))
                        .then(Commands.literal("confirm")
                                .executes(context -> executeResolveConfirmation(context.getSource(), sessionSupplier.get(), null, true))
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(context -> executeResolveConfirmation(
                                                context.getSource(),
                                                sessionSupplier.get(),
                                                StringArgumentType.getString(context, "id"),
                                                true
                                        ))))
                        .then(Commands.literal("deny")
                                .executes(context -> executeResolveConfirmation(context.getSource(), sessionSupplier.get(), null, false))
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(context -> executeResolveConfirmation(
                                                context.getSource(),
                                                sessionSupplier.get(),
                                                StringArgumentType.getString(context, "id"),
                                                false
                                        ))))
                        .then(Commands.literal("modapi")
                                .executes(context -> executeModApiList(context.getSource(), sessionSupplier.get()))
                                .then(Commands.literal("list")
                                        .executes(context -> executeModApiList(context.getSource(), sessionSupplier.get())))
                                .then(Commands.literal("approve")
                                        .then(Commands.argument("id", StringArgumentType.word())
                                                .executes(context -> executeModApiResolve(
                                                        context.getSource(),
                                                        sessionSupplier.get(),
                                                        StringArgumentType.getString(context, "id"),
                                                        "once"
                                                ))))
                                .then(Commands.literal("approve-always")
                                        .then(Commands.argument("id", StringArgumentType.word())
                                                .executes(context -> executeModApiResolve(
                                                        context.getSource(),
                                                        sessionSupplier.get(),
                                                        StringArgumentType.getString(context, "id"),
                                                        "always"
                                                ))))
                                .then(Commands.literal("deny")
                                        .then(Commands.argument("id", StringArgumentType.word())
                                                .executes(context -> executeModApiResolve(
                                                        context.getSource(),
                                                        sessionSupplier.get(),
                                                        StringArgumentType.getString(context, "id"),
                                                        "deny"
                                                ))))
                                .then(Commands.literal("revoke")
                                        .then(Commands.argument("signature", StringArgumentType.greedyString())
                                                .executes(context -> executeModApiRevoke(
                                                        context.getSource(),
                                                        sessionSupplier.get(),
                                                        StringArgumentType.getString(context, "signature")
                                                ))))
                                .then(Commands.literal("clear")
                                        .executes(context -> executeModApiClear(context.getSource(), sessionSupplier.get()))))
                        .then(Commands.literal("join")
                                .executes(context -> executeJoin(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("leave")
                                .executes(context -> executeLeave(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("tp")
                                .executes(context -> executeTp(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("unstuck")
                                .executes(context -> executeUnstuck(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("respawn")
                                .executes(context -> executeRespawn(context.getSource(), sessionSupplier.get())))
        );
    }

    private static int executeStatus(CommandSourceStack source, BridgeState state, CompanionSessionManager session) {
        boolean bridgeOnline = state.isServerRunning();
        boolean companionOnline = state.isCompanionOnline();
        boolean trusted = state.isTrustedMode();
        Map<String, Object> activeAction = state.activeActionSummary();

        MutableComponent visionLine = Component.literal("unknown").withStyle(ChatFormatting.DARK_GRAY);
        if (session != null) {
            Map<String, Object> vs = session.visionStatusSummary();
            boolean visionOn = Boolean.TRUE.equals(vs.get("enabled"));
            visionLine = Component.literal(visionOn ? "on" : "off")
                    .withStyle(visionOn ? ChatFormatting.GREEN : ChatFormatting.RED)
                    .append(Component.literal(" (" + vs.get("vision_capable_clients") + " clients)").withStyle(ChatFormatting.GRAY));
        }

        MutableComponent actionLine = activeAction == null
                ? Component.literal("idle").withStyle(ChatFormatting.GRAY)
                : Component.literal(String.valueOf(activeAction.get("type"))).withStyle(ChatFormatting.AQUA)
                        .append(Component.literal(" (" + activeAction.get("id") + ": " + activeAction.get("status") + ")").withStyle(ChatFormatting.GRAY));

        MutableComponent msg = prefix()
                .append(Component.literal("Status").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
                .append(Component.literal("\n  Bridge: ").withStyle(ChatFormatting.GRAY))
                .append(onOff(bridgeOnline, "online", "offline"))
                .append(Component.literal(" (" + state.bindAddress() + ")").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("\n  Companion: ").withStyle(ChatFormatting.GRAY))
                .append(onOff(companionOnline, "online", "offline"))
                .append(Component.literal(" | ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("Autonomy: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(state.autonomyMode().wireName()).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" | ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("Trust: ").withStyle(ChatFormatting.GRAY))
                .append(onOff(trusted, "on", "off"))
                .append(Component.literal("\n  Vision: ").withStyle(ChatFormatting.GRAY))
                .append(visionLine)
                .append(Component.literal(" | ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal("Events: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.valueOf(state.eventQueue().latestEventId())).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("\n  Action: ").withStyle(ChatFormatting.GRAY))
                .append(actionLine);

        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeVisionStatus(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> vs = session.visionStatusSummary();
        boolean enabled = Boolean.TRUE.equals(vs.get("enabled"));
        MutableComponent msg = prefix()
                .append(Component.literal("Vision: ").withStyle(ChatFormatting.GRAY))
                .append(onOff(enabled, "enabled", "disabled"))
                .append(kv(" | clients=", vs.get("vision_capable_clients")))
                .append(kv(" | pending=", vs.get("pending_captures")))
                .append(kv(" | cached_shares=", vs.get("cached_hotkey_shares")));
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeVisionToggle(CommandSourceStack source, CompanionSessionManager session, boolean enable) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        session.setVisionEnabled(enable);
        MutableComponent msg = prefix()
                .append(Component.literal("Player vision capture ").withStyle(ChatFormatting.GRAY))
                .append(onOff(enable, "enabled", "disabled"))
                .append(Component.literal(" on server.").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeKnowledgeStatus(CommandSourceStack source, ModpackKnowledgeService service) {
        if (service == null) {
            fail(source, "Knowledge indexer is not initialized yet.");
            return 0;
        }
        Map<String, Object> s = service.statusSummary();
        MutableComponent msg = prefix()
                .append(Component.literal("Knowledge").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
                .append(kv(" ", s.get("status")))
                .append(Component.literal("\n  Recipes: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.valueOf(s.get("recipe_count"))).withStyle(ChatFormatting.WHITE))
                .append(kv(" | Books: ", s.get("book_entry_count")))
                .append(kv(" | Blocks: ", s.get("block_count")))
                .append(Component.literal("\n  Sig: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.valueOf(s.get("signature_short"))).withStyle(ChatFormatting.AQUA))
                .append(kv(" | Cache hit: ", s.get("cache_hit")))
                .append(kv(" | Client enriched: ", s.get("client_enriched")))
                .append(kv(" | Elapsed: ", s.get("elapsed_ms") + "ms"));
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeKnowledgeRebuild(CommandSourceStack source, ModpackKnowledgeService service) {
        if (service == null) {
            fail(source, "Knowledge indexer is not initialized yet.");
            return 0;
        }
        service.startAsync(true);
        source.sendSuccess(
                () -> prefix().append(Component.literal("Started asynchronous modpack knowledge rebuild.").withStyle(ChatFormatting.GREEN)),
                true
        );
        return 1;
    }

    private static int executeSkillsList(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        List<String> ids = session.listSavedSkillIds();
        if (ids.isEmpty()) {
            source.sendSuccess(
                    () -> prefix().append(Component.literal("Global skills: 0 saved.").withStyle(ChatFormatting.GRAY)),
                    false
            );
            return 1;
        }
        MutableComponent msg = prefix()
                .append(Component.literal("Global skills (" + ids.size() + "): ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.join(", ", ids)).withStyle(ChatFormatting.AQUA));
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeSkillsStatus(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> active = session.activeSkillRunSummary();
        if (active != null) {
            MutableComponent msg = prefix()
                    .append(Component.literal("Active skill: ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(String.valueOf(active.get("skill_id"))).withStyle(ChatFormatting.AQUA))
                    .append(kv(" | run=", active.get("run_id")))
                    .append(kv(" | status=", active.get("status")))
                    .append(kv(" | ticks=", active.get("ticks")))
                    .append(kv(" | instructions=", active.get("instructions")))
                    .append(kv(" | steps=", active.get("steps")));
            source.sendSuccess(() -> msg, false);
            return 1;
        }
        Map<String, Object> last = session.lastSkillRunSummary();
        if (last != null) {
            MutableComponent msg = prefix()
                    .append(Component.literal("No active skill. Last run: ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(String.valueOf(last.get("run_id"))).withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" (" + last.get("status") + ", ticks=" + last.get("ticks")
                            + ", instructions=" + last.get("instructions") + ")").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(" — " + last.get("summary_or_error")).withStyle(ChatFormatting.WHITE));
            source.sendSuccess(() -> msg, false);
            return 1;
        }
        source.sendSuccess(
                () -> prefix().append(Component.literal("No active skill and no previous skill runs this session.").withStyle(ChatFormatting.GRAY)),
                false
        );
        return 1;
    }

    private static int executeSkillsStop(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> res = session.stopActiveSkill();
        if (Boolean.TRUE.equals(res.get("stopped"))) {
            MutableComponent msg = prefix()
                    .append(Component.literal("Stopped active skill ").withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal(String.valueOf(res.get("skill_id"))).withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" (action=" + res.get("action_id") + ").").withStyle(ChatFormatting.GRAY));
            source.sendSuccess(() -> msg, true);
            return 1;
        }
        source.sendSuccess(
                () -> prefix().append(Component.literal("No active skill is currently running.").withStyle(ChatFormatting.GRAY)),
                false
        );
        return 1;
    }

    private static int executeBuildStatus(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> active = session.activeBuildSummary();
        if (active != null) {
            MutableComponent msg = prefix()
                    .append(Component.literal("Active build: ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(String.valueOf(active.get("build_id"))).withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" (" + active.get("blueprint_id") + ")").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal(" | ").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal(active.get("placed_count") + "/" + active.get("total_blocks")).withStyle(ChatFormatting.GREEN))
                    .append(Component.literal(" placed").withStyle(ChatFormatting.GRAY))
                    .append(kv(" | skipped=", active.get("skipped_count")))
                    .append(kv(" | layerY=", active.get("current_layer_y")));
            source.sendSuccess(() -> msg, false);
            return 1;
        }
        Map<String, Object> cp = session.getBuildCheckpoint(null);
        Object count = cp.getOrDefault("count", 0);
        MutableComponent msg = prefix()
                .append(Component.literal("No active build. Saved checkpoints: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.valueOf(count)).withStyle(ChatFormatting.WHITE));
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeBuildPreviewClear(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        int notified = session.clearBuildPreview();
        MutableComponent msg = prefix()
                .append(Component.literal("Cleared ghost preview ").withStyle(ChatFormatting.GREEN))
                .append(Component.literal("(clients notified: " + notified + ").").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeBuildPreviewLayer(
            CommandSourceStack source,
            CompanionSessionManager session,
            String layerMode,
            Integer layerY,
            Integer layerDelta
    ) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        ServerPlayer player = source.getPlayer();
        Map<String, Object> res = session.sendBuildPreviewViewOptions(player, layerMode, layerY, layerDelta, null);
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            fail(source, String.valueOf(res.getOrDefault("error", "Failed to update preview layer.")));
            return 0;
        }
        String desc;
        if (layerDelta != null) {
            desc = layerDelta > 0 ? "stepped up (+1)" : "stepped down (-1)";
        } else if (layerY != null) {
            desc = layerMode + " (Y=" + layerY + ")";
        } else {
            desc = layerMode;
        }
        MutableComponent msg = prefix()
                .append(Component.literal("Ghost preview layer: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(desc).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(".").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeBuildPreviewMode(
            CommandSourceStack source,
            CompanionSessionManager session,
            String rawMode
    ) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        String normalized = rawMode == null ? "" : rawMode.trim().toLowerCase(Locale.ROOT);
        if (!"models".equals(normalized) && !"boxes".equals(normalized)) {
            fail(source, "Invalid preview render mode. Use: models or boxes.");
            return 0;
        }
        ServerPlayer player = source.getPlayer();
        Map<String, Object> res = session.sendBuildPreviewViewOptions(player, null, null, null, normalized);
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            fail(source, String.valueOf(res.getOrDefault("error", "Failed to update preview mode.")));
            return 0;
        }
        MutableComponent msg = prefix()
                .append(Component.literal("Ghost preview render mode: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(normalized).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(".").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeBuildPause(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> res = session.pauseActiveBuild();
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            fail(source, String.valueOf(res.getOrDefault("error", "No active build to pause.")));
            return 0;
        }
        source.sendSuccess(
                () -> prefix().append(Component.literal("Active build paused and checkpoint saved.").withStyle(ChatFormatting.YELLOW)),
                true
        );
        return 1;
    }

    private static int executeBuildResume(CommandSourceStack source, CompanionSessionManager session, String buildId) {
        if (session == null || !session.isOnline()) {
            fail(source, "Companion is offline. Run /aurelia join first.");
            return 0;
        }
        String targetId = buildId;
        if (targetId == null || targetId.isBlank()) {
            targetId = session.latestResumableBuildId();
        }
        if (targetId == null || targetId.isBlank()) {
            fail(source, "No paused or in-progress build checkpoint found.");
            return 0;
        }
        Map<String, Object> res = session.executeBuild(new BridgeState.BuildExecuteRequest(
                null, targetId, null, null, 0, "none", Map.of(), false, null
        ));
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            fail(source, "Failed to resume build: " + res.getOrDefault("error", res.get("code")));
            return 0;
        }
        String finalId = targetId;
        MutableComponent msg = prefix()
                .append(Component.literal("Resumed build ").withStyle(ChatFormatting.GREEN))
                .append(Component.literal("'" + finalId + "'").withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" (action=" + res.get("action_id") + ").").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeBuildCancel(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> res = session.cancelActiveBuild();
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            fail(source, String.valueOf(res.getOrDefault("error", "No active build to cancel.")));
            return 0;
        }
        MutableComponent msg = prefix()
                .append(Component.literal("Cancelled build ").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal("'" + res.get("build_id") + "'").withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" and cleared preview.").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeTrust(CommandSourceStack source, BridgeState state, String rawState) {
        String normalized = rawState == null ? "status" : rawState.trim().toLowerCase(Locale.ROOT);
        switch (normalized) {
            case "status" -> {
                boolean trusted = state.isTrustedMode();
                MutableComponent msg = prefix()
                        .append(Component.literal("Trust mode: ").withStyle(ChatFormatting.GRAY))
                        .append(onOff(trusted, "on", "off"));
                source.sendSuccess(() -> msg, false);
                return 1;
            }
            case "on", "true", "enable" -> {
                BridgeState.TrustChange change = state.setTrustedMode(true, "command");
                MutableComponent msg = prefix()
                        .append(Component.literal("Trust mode ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal("enabled").withStyle(ChatFormatting.GREEN))
                        .append(Component.literal(" (event #" + change.eventId() + "). Foreign FTB Chunks claims remain protected.").withStyle(ChatFormatting.GRAY));
                source.sendSuccess(() -> msg, true);
                return 1;
            }
            case "off", "false", "disable" -> {
                BridgeState.TrustChange change = state.setTrustedMode(false, "command");
                MutableComponent msg = prefix()
                        .append(Component.literal("Trust mode ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal("disabled").withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal(" (event #" + change.eventId() + "). Player blocks and rare items require confirmation.").withStyle(ChatFormatting.GRAY));
                source.sendSuccess(() -> msg, true);
                return 1;
            }
            default -> {
                fail(source, "Invalid trust option. Use: on, off, or status.");
                return 0;
            }
        }
    }

    private static int executeResolveConfirmation(
            CommandSourceStack source,
            CompanionSessionManager session,
            String id,
            boolean approved
    ) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        String actor = source.getTextName();
        ConfirmationManager.ResolutionResult result = session.resolveConfirmation(id, approved, actor, "command");
        if (!result.ok()) {
            if ("no_pending_confirmation".equals(result.errorCode())) {
                fail(source, "There are no pending safety confirmations.");
            } else if ("ambiguous_confirmation".equals(result.errorCode())) {
                fail(source, "Multiple confirmations are pending (" + String.join(", ", result.pendingIds())
                        + "). Specify an ID: /aurelia " + (approved ? "confirm" : "deny") + " <id>");
            } else {
                fail(source, "Unknown or expired confirmation ID: " + id);
            }
            return 0;
        }
        String verb = approved ? "Approved" : "Denied";
        MutableComponent msg = prefix()
                .append(Component.literal(verb + " ").withStyle(approved ? ChatFormatting.GREEN : ChatFormatting.YELLOW))
                .append(Component.literal("confirmation ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(result.request().id()).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" (" + result.request().summary() + ") ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal("[event #" + result.eventId() + "]").withStyle(ChatFormatting.DARK_GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeAutonomySnapshot(
            CommandSourceStack source,
            BridgeState state,
            CompanionSessionManager session
    ) {
        if (session == null || !session.isOnline()) {
            fail(source, "Companion is offline. Run /aurelia join first.");
            return 0;
        }
        OpportunityItem.OpportunitySnapshot snap = session.buildOpportunitySnapshotObject();
        if (snap == null) {
            fail(source, "Could not build OpportunitySnapshot.");
            return 0;
        }
        Map<String, Integer> counts = snap.summaryCounts();
        MutableComponent header = prefix()
                .append(Component.literal("Opportunities").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
                .append(kv(" mode=", state.autonomyMode().wireName()))
                .append(Component.literal(" | trust=").withStyle(ChatFormatting.GRAY))
                .append(onOff(snap.trustedMode(), "on", "off"))
                .append(kv(" | idle=", snap.idleSeconds() + "s"))
                .append(kv(" | cooldown=", session.autonomyIdleTracker().cooldownSeconds() + "s"))
                .append(kv(" | total=", counts.getOrDefault("total", 0)));
        source.sendSuccess(() -> header, false);
        for (OpportunityItem item : snap.opportunities()) {
            MutableComponent line = Component.literal("  • ").withStyle(ChatFormatting.DARK_GRAY)
                    .append(Component.literal("[" + item.category() + "] ").withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(item.impact() + " → " + item.actionPolicy() + " ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(item.title()).withStyle(ChatFormatting.WHITE));
            source.sendSuccess(() -> line, false);
        }
        return 1;
    }

    private static int executeAutonomy(CommandSourceStack source, BridgeState state, String rawMode) {
        var parsed = BridgeState.AutonomyMode.fromWire(rawMode);
        if (parsed.isEmpty()) {
            fail(source, "Invalid autonomy mode. Use: off, assist, or partner.");
            return 0;
        }
        BridgeState.AutonomyChange change = state.setAutonomyMode(parsed.get(), "command");
        MutableComponent msg = prefix()
                .append(Component.literal("Autonomy mode: ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(change.previousMode().wireName()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" → ").withStyle(ChatFormatting.DARK_GRAY))
                .append(Component.literal(change.newMode().wireName()).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" (event #" + change.eventId() + ")").withStyle(ChatFormatting.DARK_GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeJoin(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        BridgeState.SessionJoinResult result = session.join("command");
        if (result.alreadyOnline()) {
            MutableComponent msg = prefix()
                    .append(Component.literal(result.username()).withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" is already online in ").withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(result.dimension()).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(String.format(" at (%.1f, %.1f, %.1f).", result.x(), result.y(), result.z()))
                            .withStyle(ChatFormatting.GRAY));
            source.sendSuccess(() -> msg, false);
            return 1;
        }
        MutableComponent msg = prefix()
                .append(Component.literal(result.username()).withStyle(ChatFormatting.GREEN))
                .append(Component.literal(" joined in ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(result.dimension()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(String.format(" at (%.1f, %.1f, %.1f)", result.x(), result.y(), result.z()))
                        .withStyle(ChatFormatting.GRAY))
                .append(Component.literal(" [restored=" + result.restoredFromSave() + "]").withStyle(ChatFormatting.DARK_GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeLeave(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        BridgeState.SessionLeaveResult result = session.leave("command");
        if (result.alreadyOffline()) {
            MutableComponent msg = prefix()
                    .append(Component.literal(result.username()).withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" is already offline.").withStyle(ChatFormatting.GRAY));
            source.sendSuccess(() -> msg, false);
            return 1;
        }
        MutableComponent msg = prefix()
                .append(Component.literal(result.username()).withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(" saved and left the world.").withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeTp(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null || !session.isOnline()) {
            fail(source, "Companion is offline. Run /aurelia join first.");
            return 0;
        }
        Vec3 pos = source.getPosition();
        Vec2 rot = source.getRotation();
        Optional<CompanionSessionManager.TeleportResult> moved = session.teleportTo(
                source.getLevel(),
                pos.x,
                pos.y,
                pos.z,
                rot.y,
                rot.x
        );
        if (moved.isEmpty()) {
            fail(source, "Failed to teleport companion.");
            return 0;
        }
        CompanionSessionManager.TeleportResult dest = moved.get();
        MutableComponent msg = prefix()
                .append(Component.literal("Teleported ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(session.activeUsername()).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" to ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(dest.dimension()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(String.format(" (%.1f, %.1f, %.1f).", dest.x(), dest.y(), dest.z()))
                        .withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeUnstuck(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null || !session.isOnline()) {
            fail(source, "Companion is offline. Run /aurelia join first.");
            return 0;
        }
        Optional<CompanionSessionManager.TeleportResult> moved = session.unstuck();
        if (moved.isEmpty()) {
            fail(source, "Could not find a safe nearby standing spot.");
            return 0;
        }
        CompanionSessionManager.TeleportResult dest = moved.get();
        MutableComponent msg = prefix()
                .append(Component.literal("Relocated ").withStyle(ChatFormatting.GREEN))
                .append(Component.literal(session.activeUsername()).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" to safe spot in ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(dest.dimension()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(String.format(" (%.1f, %.1f, %.1f).", dest.x(), dest.y(), dest.z()))
                        .withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeRespawn(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null || !session.isOnline()) {
            fail(source, "Companion is offline. Run /aurelia join first.");
            return 0;
        }
        Map<String, Object> result = session.respawnAction();
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            fail(source, String.valueOf(result.getOrDefault("message", "Companion is not dead.")));
            return 0;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> pos = (Map<String, Object>) result.get("position");
        MutableComponent msg = prefix()
                .append(Component.literal("Respawned ").withStyle(ChatFormatting.GREEN))
                .append(Component.literal(session.activeUsername()).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" in ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(String.valueOf(result.get("dimension"))).withStyle(ChatFormatting.WHITE))
                .append(pos != null
                        ? Component.literal(String.format(" (%.1f, %.1f, %.1f).",
                                ((Number) pos.get("x")).doubleValue(),
                                ((Number) pos.get("y")).doubleValue(),
                                ((Number) pos.get("z")).doubleValue())).withStyle(ChatFormatting.GRAY)
                        : Component.literal("."));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeModApiList(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        Map<String, Object> snap = session.listModApiApprovals();
        int approvedCount = snap.get("approved_count") instanceof Number n ? n.intValue() : 0;
        int pendingCount = snap.get("pending_count") instanceof Number n ? n.intValue() : 0;
        MutableComponent msg = prefix()
                .append(Component.literal("Mod API Approvals").withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
                .append(kv(" | approved=", approvedCount))
                .append(kv(" | pending=", pendingCount));
        if (snap.get("approved") instanceof List<?> approved && !approved.isEmpty()) {
            for (Object obj : approved) {
                if (obj instanceof Map<?, ?> m) {
                    msg.append(Component.literal("\n  [approved] ").withStyle(ChatFormatting.GREEN))
                            .append(Component.literal(String.valueOf(m.get("signature"))).withStyle(ChatFormatting.GRAY));
                }
            }
        }
        if (snap.get("pending") instanceof List<?> pending && !pending.isEmpty()) {
            for (Object obj : pending) {
                if (obj instanceof Map<?, ?> m) {
                    boolean cheat = Boolean.TRUE.equals(m.get("cheat_warning"));
                    msg.append(Component.literal("\n  [pending " + m.get("approval_id") + "] ").withStyle(cheat ? ChatFormatting.RED : ChatFormatting.YELLOW))
                            .append(Component.literal(String.valueOf(m.get("method"))).withStyle(ChatFormatting.WHITE))
                            .append(Component.literal(" (" + m.get("block_id") + ")").withStyle(ChatFormatting.DARK_GRAY));
                }
            }
        }
        source.sendSuccess(() -> msg, false);
        return 1;
    }

    private static int executeModApiResolve(CommandSourceStack source, CompanionSessionManager session, String id, String mode) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        String actor = source.getTextName();
        Map<String, Object> res = switch (mode) {
            case "once" -> session.approveModApiOnce(id, actor);
            case "always" -> session.approveModApiAlways(id, actor);
            default -> session.denyModApi(id, actor);
        };
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            fail(source, "Mod API request '" + id + "' not found or already expired.");
            return 0;
        }
        String status = String.valueOf(res.get("status"));
        ChatFormatting color = "denied".equals(status) ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        MutableComponent msg = prefix()
                .append(Component.literal("Mod API ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(id).withStyle(ChatFormatting.AQUA))
                .append(Component.literal(" -> ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(status).withStyle(color))
                .append(Component.literal(" (" + res.get("method") + ")").withStyle(ChatFormatting.DARK_GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeModApiRevoke(CommandSourceStack source, CompanionSessionManager session, String signature) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        boolean removed = session.revokeModApi(signature);
        if (!removed) {
            fail(source, "No approved mod API signature matched: " + signature);
            return 0;
        }
        MutableComponent msg = prefix()
                .append(Component.literal("Revoked mod API approval: ").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(signature).withStyle(ChatFormatting.GRAY));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static int executeModApiClear(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            fail(source, "Companion session manager is not ready.");
            return 0;
        }
        int count = session.clearModApiApprovals();
        MutableComponent msg = prefix()
                .append(Component.literal("Cleared " + count + " permanent mod API approval(s).").withStyle(ChatFormatting.YELLOW));
        source.sendSuccess(() -> msg, true);
        return 1;
    }

    private static MutableComponent prefix() {
        return Component.literal("[Aurelia] ").withStyle(ChatFormatting.GOLD);
    }

    private static void fail(CommandSourceStack source, String message) {
        source.sendFailure(prefix().append(Component.literal(message).withStyle(ChatFormatting.RED)));
    }

    private static MutableComponent onOff(boolean value, String onLabel, String offLabel) {
        return Component.literal(value ? onLabel : offLabel)
                .withStyle(value ? ChatFormatting.GREEN : ChatFormatting.RED);
    }

    private static MutableComponent kv(String label, Object value) {
        return Component.literal(label).withStyle(ChatFormatting.GRAY)
                .append(Component.literal(String.valueOf(value)).withStyle(ChatFormatting.WHITE));
    }
}

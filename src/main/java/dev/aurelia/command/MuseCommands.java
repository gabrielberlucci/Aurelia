package dev.aurelia.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.aurelia.autonomy.OpportunityItem;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.knowledge.ModpackKnowledgeService;
import dev.aurelia.player.CompanionSessionManager;
import dev.aurelia.safety.ConfirmationManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Registers the {@code /muse} Brigadier command tree.
 */
public final class MuseCommands {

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

    private MuseCommands() {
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
                Commands.literal("muse")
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
                                                .executes(context -> executeBuildPreviewClear(context.getSource(), sessionSupplier.get()))))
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
                        .then(Commands.literal("join")
                                .executes(context -> executeJoin(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("leave")
                                .executes(context -> executeLeave(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("tp")
                                .executes(context -> executeTp(context.getSource(), sessionSupplier.get())))
                        .then(Commands.literal("unstuck")
                                .executes(context -> executeUnstuck(context.getSource(), sessionSupplier.get())))
        );
    }

    private static int executeStatus(CommandSourceStack source, BridgeState state, CompanionSessionManager session) {
        String bridgeStatus = state.isServerRunning() ? "online" : "offline";
        String companionStatus = state.isCompanionOnline() ? "online" : "offline";
        String trustStatus = state.isTrustedMode() ? "on" : "off";
        Map<String, Object> activeAction = state.activeActionSummary();
        String actionText = activeAction == null
                ? "idle"
                : activeAction.get("type") + "(" + activeAction.get("id") + ":" + activeAction.get("status") + ")";

        String visionText = "unknown";
        if (session != null) {
            Map<String, Object> vs = session.visionStatusSummary();
            visionText = (Boolean.TRUE.equals(vs.get("enabled")) ? "on" : "off")
                    + "(" + vs.get("vision_capable_clients") + " clients)";
        }

        String message = String.format(
                "[Aurelia] bridge=%s (%s) | autonomy=%s | trust=%s | companion=%s | vision=%s | action=%s | events=%d",
                bridgeStatus,
                state.bindAddress(),
                state.autonomyMode().wireName(),
                trustStatus,
                companionStatus,
                visionText,
                actionText,
                state.eventQueue().latestEventId()
        );
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private static int executeVisionStatus(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        Map<String, Object> vs = session.visionStatusSummary();
        String message = String.format(
                "[Aurelia] vision=%s | capable_clients=%s | pending=%s | cached_hotkey_shares=%s",
                Boolean.TRUE.equals(vs.get("enabled")) ? "enabled" : "disabled",
                vs.get("vision_capable_clients"),
                vs.get("pending_captures"),
                vs.get("cached_hotkey_shares")
        );
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private static int executeVisionToggle(CommandSourceStack source, CompanionSessionManager session, boolean enable) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        session.setVisionEnabled(enable);
        source.sendSuccess(
                () -> Component.literal("[Aurelia] Player vision capture " + (enable ? "enabled" : "disabled") + " on server."),
                true
        );
        return 1;
    }

    private static int executeKnowledgeStatus(CommandSourceStack source, ModpackKnowledgeService service) {
        if (service == null) {
            source.sendFailure(Component.literal("[Aurelia] Knowledge indexer is not initialized yet."));
            return 0;
        }
        Map<String, Object> s = service.statusSummary();
        String message = String.format(
                "[Aurelia] knowledge status=%s | sig=%s | cache_hit=%s | recipes=%s | books=%s | blocks=%s | client_enriched=%s | elapsed=%sms",
                s.get("status"),
                s.get("signature_short"),
                s.get("cache_hit"),
                s.get("recipe_count"),
                s.get("book_entry_count"),
                s.get("block_count"),
                s.get("client_enriched"),
                s.get("elapsed_ms")
        );
        source.sendSuccess(() -> Component.literal(message), false);
        return 1;
    }

    private static int executeKnowledgeRebuild(CommandSourceStack source, ModpackKnowledgeService service) {
        if (service == null) {
            source.sendFailure(Component.literal("[Aurelia] Knowledge indexer is not initialized yet."));
            return 0;
        }
        service.startAsync(true);
        source.sendSuccess(() -> Component.literal("[Aurelia] Started asynchronous modpack knowledge rebuild."), true);
        return 1;
    }

    private static int executeSkillsList(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        List<String> ids = session.listSavedSkillIds();
        if (ids.isEmpty()) {
            source.sendSuccess(() -> Component.literal("[Aurelia] Global skills: 0 saved."), false);
            return 1;
        }
        source.sendSuccess(
                () -> Component.literal("[Aurelia] Global skills (" + ids.size() + "): " + String.join(", ", ids)),
                false
        );
        return 1;
    }

    private static int executeSkillsStatus(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        Map<String, Object> active = session.activeSkillRunSummary();
        if (active != null) {
            String msg = String.format(
                    "[Aurelia] Active skill: %s (run=%s, status=%s, ticks=%s, instructions=%s, steps=%s)",
                    active.get("skill_id"),
                    active.get("run_id"),
                    active.get("status"),
                    active.get("ticks"),
                    active.get("instructions"),
                    active.get("steps")
            );
            source.sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }
        Map<String, Object> last = session.lastSkillRunSummary();
        if (last != null) {
            String msg = String.format(
                    "[Aurelia] No active skill. Last run: %s (%s, ticks=%s, instructions=%s) — %s",
                    last.get("run_id"),
                    last.get("status"),
                    last.get("ticks"),
                    last.get("instructions"),
                    last.get("summary_or_error")
            );
            source.sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }
        source.sendSuccess(() -> Component.literal("[Aurelia] No active skill and no previous skill runs this session."), false);
        return 1;
    }

    private static int executeSkillsStop(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        Map<String, Object> res = session.stopActiveSkill();
        if (Boolean.TRUE.equals(res.get("stopped"))) {
            source.sendSuccess(
                    () -> Component.literal("[Aurelia] Stopped active skill " + res.get("skill_id") + " (action=" + res.get("action_id") + ")."),
                    true
            );
            return 1;
        }
        source.sendSuccess(() -> Component.literal("[Aurelia] No active skill is currently running."), false);
        return 1;
    }

    private static int executeBuildStatus(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        Map<String, Object> active = session.activeBuildSummary();
        if (active != null) {
            String msg = String.format(
                    "[Aurelia] Active build: %s (%s) | %s/%s placed (skipped=%s, layerY=%s)",
                    active.get("build_id"),
                    active.get("blueprint_id"),
                    active.get("placed_count"),
                    active.get("total_blocks"),
                    active.get("skipped_count"),
                    active.get("current_layer_y")
            );
            source.sendSuccess(() -> Component.literal(msg), false);
            return 1;
        }
        Map<String, Object> cp = session.getBuildCheckpoint(null);
        Object count = cp.getOrDefault("count", 0);
        source.sendSuccess(() -> Component.literal("[Aurelia] No active build. Saved checkpoints: " + count + "."), false);
        return 1;
    }

    private static int executeBuildPreviewClear(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        int notified = session.clearBuildPreview();
        source.sendSuccess(() -> Component.literal("[Aurelia] Cleared ghost preview (clients notified: " + notified + ")."), true);
        return 1;
    }

    private static int executeBuildPause(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        Map<String, Object> res = session.pauseActiveBuild();
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            source.sendFailure(Component.literal("[Aurelia] " + res.getOrDefault("error", "No active build to pause.")));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("[Aurelia] Active build paused and checkpoint saved."), true);
        return 1;
    }

    private static int executeBuildResume(CommandSourceStack source, CompanionSessionManager session, String buildId) {
        if (session == null || !session.isOnline()) {
            source.sendFailure(Component.literal("[Aurelia] Companion is offline. Run /muse join first."));
            return 0;
        }
        String targetId = buildId;
        if (targetId == null || targetId.isBlank()) {
            targetId = session.latestResumableBuildId();
        }
        if (targetId == null || targetId.isBlank()) {
            source.sendFailure(Component.literal("[Aurelia] No paused or in-progress build checkpoint found."));
            return 0;
        }
        Map<String, Object> res = session.executeBuild(new BridgeState.BuildExecuteRequest(
                null, targetId, null, null, 0, "none", Map.of(), false, null
        ));
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            source.sendFailure(Component.literal("[Aurelia] Failed to resume build: " + res.getOrDefault("error", res.get("code"))));
            return 0;
        }
        String finalId = targetId;
        source.sendSuccess(() -> Component.literal("[Aurelia] Resumed build '" + finalId + "' (action=" + res.get("action_id") + ")."), true);
        return 1;
    }

    private static int executeBuildCancel(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        Map<String, Object> res = session.cancelActiveBuild();
        if (!Boolean.TRUE.equals(res.get("ok"))) {
            source.sendFailure(Component.literal("[Aurelia] " + res.getOrDefault("error", "No active build to cancel.")));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("[Aurelia] Cancelled build '" + res.get("build_id") + "' and cleared preview."), true);
        return 1;
    }

    private static int executeTrust(CommandSourceStack source, BridgeState state, String rawState) {
        String normalized = rawState == null ? "status" : rawState.trim().toLowerCase(Locale.ROOT);
        switch (normalized) {
            case "status" -> {
                String current = state.isTrustedMode() ? "on" : "off";
                source.sendSuccess(() -> Component.literal("[Aurelia] Trust mode is currently: " + current + "."), false);
                return 1;
            }
            case "on", "true", "enable" -> {
                BridgeState.TrustChange change = state.setTrustedMode(true, "command");
                source.sendSuccess(
                        () -> Component.literal("[Aurelia] Trust mode enabled (event #" + change.eventId() + "). Foreign FTB Chunks claims remain protected."),
                        true
                );
                return 1;
            }
            case "off", "false", "disable" -> {
                BridgeState.TrustChange change = state.setTrustedMode(false, "command");
                source.sendSuccess(
                        () -> Component.literal("[Aurelia] Trust mode disabled (event #" + change.eventId() + "). Player blocks and rare items require confirmation."),
                        true
                );
                return 1;
            }
            default -> {
                source.sendFailure(Component.literal("[Aurelia] Invalid trust option. Use: on, off, or status."));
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
                source.sendFailure(Component.literal("[Aurelia] There are no pending safety confirmations."));
            } else if ("ambiguous_confirmation".equals(result.errorCode())) {
                source.sendFailure(Component.literal(
                        "[Aurelia] Multiple confirmations are pending (" + String.join(", ", result.pendingIds())
                                + "). Specify an ID: /muse " + (approved ? "confirm" : "deny") + " <id>"
                ));
            } else {
                source.sendFailure(Component.literal("[Aurelia] Unknown or expired confirmation ID: " + id));
            }
            return 0;
        }
        String verb = approved ? "Approved" : "Denied";
        source.sendSuccess(
                () -> Component.literal(String.format(
                        "[Aurelia] %s confirmation %s (%s) [event #%d].",
                        verb,
                        result.request().id(),
                        result.request().summary(),
                        result.eventId()
                )),
                true
        );
        return 1;
    }

    private static int executeAutonomySnapshot(
            CommandSourceStack source,
            BridgeState state,
            CompanionSessionManager session
    ) {
        if (session == null || !session.isOnline()) {
            source.sendFailure(Component.literal("[Aurelia] Companion is offline. Run /muse join first."));
            return 0;
        }
        OpportunityItem.OpportunitySnapshot snap = session.buildOpportunitySnapshotObject();
        if (snap == null) {
            source.sendFailure(Component.literal("[Aurelia] Could not build OpportunitySnapshot."));
            return 0;
        }
        Map<String, Integer> counts = snap.summaryCounts();
        String header = String.format(
                "[Aurelia] OpportunitySnapshot mode=%s trust=%s idle=%ds cooldown=%ds | total=%d (low=%d, expensive=%d, exec=%d, propose=%d)",
                state.autonomyMode().wireName(),
                snap.trustedMode() ? "on" : "off",
                snap.idleSeconds(),
                session.autonomyIdleTracker().cooldownSeconds(),
                counts.getOrDefault("total", 0),
                counts.getOrDefault("personal_low_impact", 0),
                counts.getOrDefault("base_expensive", 0),
                counts.getOrDefault("execute_and_report", 0),
                counts.getOrDefault("propose_in_chat", 0)
        );
        source.sendSuccess(() -> Component.literal(header), false);
        for (OpportunityItem item : snap.opportunities()) {
            String line = String.format("  - [%s | %s -> %s] %s",
                    item.category(), item.impact(), item.actionPolicy(), item.title());
            source.sendSuccess(() -> Component.literal(line), false);
        }
        return 1;
    }

    private static int executeAutonomy(CommandSourceStack source, BridgeState state, String rawMode) {
        var parsed = BridgeState.AutonomyMode.fromWire(rawMode);
        if (parsed.isEmpty()) {
            source.sendFailure(Component.literal("[Aurelia] Invalid autonomy mode. Use: off, assist, or partner."));
            return 0;
        }
        BridgeState.AutonomyChange change = state.setAutonomyMode(parsed.get(), "command");
        String message = String.format(
                "[Aurelia] Autonomy mode changed: %s -> %s (event #%d)",
                change.previousMode().wireName(),
                change.newMode().wireName(),
                change.eventId()
        );
        source.sendSuccess(() -> Component.literal(message), true);
        return 1;
    }

    private static int executeJoin(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        BridgeState.SessionJoinResult result = session.join("command");
        if (result.alreadyOnline()) {
            String message = String.format(
                    "[Aurelia] %s is already online in %s at (%.2f, %.2f, %.2f).",
                    result.username(),
                    result.dimension(),
                    result.x(),
                    result.y(),
                    result.z()
            );
            source.sendSuccess(() -> Component.literal(message), false);
            return 1;
        }
        String message = String.format(
                "[Aurelia] %s joined in %s at (%.2f, %.2f, %.2f) [uuid=%s, restored=%s].",
                result.username(),
                result.dimension(),
                result.x(),
                result.y(),
                result.z(),
                result.uuid(),
                result.restoredFromSave()
        );
        source.sendSuccess(() -> Component.literal(message), true);
        return 1;
    }

    private static int executeLeave(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null) {
            source.sendFailure(Component.literal("[Aurelia] Companion session manager is not ready."));
            return 0;
        }
        BridgeState.SessionLeaveResult result = session.leave("command");
        if (result.alreadyOffline()) {
            source.sendSuccess(() -> Component.literal("[Aurelia] " + result.username() + " is already offline."), false);
            return 1;
        }
        source.sendSuccess(
                () -> Component.literal("[Aurelia] " + result.username() + " saved and left the world."),
                true
        );
        return 1;
    }

    private static int executeTp(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null || !session.isOnline()) {
            source.sendFailure(Component.literal("[Aurelia] Companion is offline. Run /muse join first."));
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
            source.sendFailure(Component.literal("[Aurelia] Failed to teleport companion."));
            return 0;
        }
        CompanionSessionManager.TeleportResult dest = moved.get();
        String message = String.format(
                "[Aurelia] Teleported %s to %s (%.2f, %.2f, %.2f).",
                session.activeUsername(),
                dest.dimension(),
                dest.x(),
                dest.y(),
                dest.z()
        );
        source.sendSuccess(() -> Component.literal(message), true);
        return 1;
    }

    private static int executeUnstuck(CommandSourceStack source, CompanionSessionManager session) {
        if (session == null || !session.isOnline()) {
            source.sendFailure(Component.literal("[Aurelia] Companion is offline. Run /muse join first."));
            return 0;
        }
        Optional<CompanionSessionManager.TeleportResult> moved = session.unstuck();
        if (moved.isEmpty()) {
            source.sendFailure(Component.literal("[Aurelia] Could not find a safe nearby standing spot."));
            return 0;
        }
        CompanionSessionManager.TeleportResult dest = moved.get();
        String message = String.format(
                "[Aurelia] Relocated %s to safe spot in %s (%.2f, %.2f, %.2f).",
                session.activeUsername(),
                dest.dimension(),
                dest.x(),
                dest.y(),
                dest.z()
        );
        source.sendSuccess(() -> Component.literal(message), true);
        return 1;
    }
}

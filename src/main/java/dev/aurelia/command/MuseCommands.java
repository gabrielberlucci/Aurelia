package dev.aurelia.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.player.CompanionSessionManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

import java.util.List;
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

    private MuseCommands() {
    }

    public static void register(
            CommandDispatcher<CommandSourceStack> dispatcher,
            Supplier<BridgeState> stateSupplier,
            Supplier<CompanionSessionManager> sessionSupplier
    ) {
        dispatcher.register(
                Commands.literal("muse")
                        .then(Commands.literal("status")
                                .executes(context -> executeStatus(context.getSource(), stateSupplier.get())))
                        .then(Commands.literal("autonomy")
                                .then(Commands.argument("mode", StringArgumentType.word())
                                        .suggests(AUTONOMY_SUGGESTIONS)
                                        .executes(context -> executeAutonomy(
                                                context.getSource(),
                                                stateSupplier.get(),
                                                StringArgumentType.getString(context, "mode")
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

    private static int executeStatus(CommandSourceStack source, BridgeState state) {
        String bridgeStatus = state.isServerRunning() ? "online" : "offline";
        String companionStatus = state.isCompanionOnline() ? "online" : "offline";
        String message = String.format(
                "[Aurelia] bridge=%s (%s) | autonomy=%s | companion=%s | events=%d",
                bridgeStatus,
                state.bindAddress(),
                state.autonomyMode().wireName(),
                companionStatus,
                state.eventQueue().latestEventId()
        );
        source.sendSuccess(() -> Component.literal(message), false);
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

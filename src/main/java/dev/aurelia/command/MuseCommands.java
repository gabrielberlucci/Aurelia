package dev.aurelia.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import dev.aurelia.bridge.BridgeState;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

import java.util.List;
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

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, Supplier<BridgeState> stateSupplier) {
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
}

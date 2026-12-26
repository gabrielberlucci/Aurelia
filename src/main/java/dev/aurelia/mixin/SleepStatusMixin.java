package dev.aurelia.mixin;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.ArrayList;
import java.util.List;

/**
 * Common/server-safe mixin ensuring a non-sleeping {@link SyntheticPlayer} never blocks
 * real players from skipping the night. If Muse IS sleeping in a nearby bed, she still counts normally.
 */
@Mixin(SleepStatus.class)
public abstract class SleepStatusMixin {

    @ModifyVariable(method = "update", at = @At("HEAD"), argsOnly = true)
    private List<ServerPlayer> aurelia$excludeAwakeSyntheticPlayers(List<ServerPlayer> players) {
        boolean hasAwakeSynthetic = false;
        for (ServerPlayer player : players) {
            if (player instanceof SyntheticPlayer && !player.isSleeping()) {
                hasAwakeSynthetic = true;
                break;
            }
        }
        if (!hasAwakeSynthetic) {
            return players;
        }
        List<ServerPlayer> filtered = new ArrayList<>(players.size());
        for (ServerPlayer player : players) {
            if (player instanceof SyntheticPlayer && !player.isSleeping()) {
                continue;
            }
            filtered.add(player);
        }
        return filtered;
    }
}

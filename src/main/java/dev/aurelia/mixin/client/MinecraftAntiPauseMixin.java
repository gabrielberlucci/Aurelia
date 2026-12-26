package dev.aurelia.mixin.client;

import dev.aurelia.client.AntiPauseHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Client-only mixin preventing ESC / window-focus pause screens from freezing the Singleplayer
 * integrated server while Muse is connected and {@code client.antiPause} is enabled.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftAntiPauseMixin {

    @Redirect(
            method = "runTick",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/server/IntegratedServer;isPublished()Z"
            )
    )
    private boolean aurelia$treatSingleplayerAsLiveWhenAntiPauseActive(IntegratedServer server) {
        if (AntiPauseHandler.shouldPreventPause()) {
            return true;
        }
        return server.isPublished();
    }
}

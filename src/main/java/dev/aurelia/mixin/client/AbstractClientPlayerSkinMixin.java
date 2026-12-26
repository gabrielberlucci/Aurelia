package dev.aurelia.mixin.client;

import dev.aurelia.client.CompanionSkinCache;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.PlayerSkin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-only mixin applying Muse's synced custom {@link PlayerSkin} (texture + {@code slim}/{@code classic} model)
 * directly to her rendered {@link AbstractClientPlayer} entity.
 */
@Mixin(AbstractClientPlayer.class)
public abstract class AbstractClientPlayerSkinMixin {

    @Inject(method = "getSkin", at = @At("HEAD"), cancellable = true)
    private void aurelia$overrideCompanionSkin(CallbackInfoReturnable<PlayerSkin> cir) {
        AbstractClientPlayer self = (AbstractClientPlayer) (Object) this;
        PlayerSkin override = CompanionSkinCache.getSkinOverride(self.getUUID());
        if (override != null) {
            cir.setReturnValue(override);
        }
    }
}

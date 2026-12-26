package dev.aurelia.mixin.client;

import com.mojang.authlib.GameProfile;
import dev.aurelia.client.CompanionSkinCache;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.PlayerSkin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-only mixin applying Muse's synced custom {@link PlayerSkin} to her tab-list {@link PlayerInfo} entry.
 */
@Mixin(PlayerInfo.class)
public abstract class PlayerInfoSkinMixin {

    @Shadow
    @Final
    private GameProfile profile;

    @Inject(method = "getSkin", at = @At("HEAD"), cancellable = true)
    private void aurelia$overrideTabSkin(CallbackInfoReturnable<PlayerSkin> cir) {
        PlayerSkin override = CompanionSkinCache.getSkinOverride(this.profile.getId());
        if (override != null) {
            cir.setReturnValue(override);
        }
    }
}

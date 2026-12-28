package dev.aurelia.client;

import dev.aurelia.AureliaMod;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.player.AureliaMenus;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dist-isolated optional client entrypoint for Aurelia.
 * Wires client config, custom skin caching, Singleplayer anti-pause, and subtle overhead/HUD status overlays.
 */
@Mod(value = AureliaMod.MOD_ID, dist = Dist.CLIENT)
public final class AureliaClientMod {

    private static final Logger LOGGER = LoggerFactory.getLogger(AureliaMod.MOD_ID + "-client");

    public AureliaClientMod(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.CLIENT, AureliaClientConfig.SPEC);

        AureliaPayloads.registerClientHandlers(
                CompanionSkinCache::applyIdentitySync,
                payload -> {
                    AntiPauseHandler.onStatusSync(payload);
                    CompanionHudOverlay.onStatusSync(payload);
                }
        );
        AureliaPayloads.registerGhostPreviewClientHandler(GhostPreviewRenderer::handlePayload);
        AureliaPayloads.registerVisionClientHandler(ClientVisionCapture::handleRequest);

        modEventBus.addListener(CompanionHudOverlay::onRegisterGuiLayers);
        modEventBus.addListener(GhostPreviewHudOverlay::onRegisterGuiLayers);
        modEventBus.addListener(ClientVisionCapture::onRegisterKeyMappings);
        modEventBus.addListener(GhostPreviewHudOverlay::onRegisterKeyMappings);
        modEventBus.addListener(this::onRegisterMenuScreens);

        NeoForge.EVENT_BUS.addListener(AntiPauseHandler::onClientPauseChangePost);
        NeoForge.EVENT_BUS.addListener(CompanionHudOverlay::onRenderNameTag);
        NeoForge.EVENT_BUS.addListener(ClientKnowledgeBridge::onClientLoggingIn);
        NeoForge.EVENT_BUS.addListener(GhostPreviewRenderer::onRenderLevelStage);
        NeoForge.EVENT_BUS.addListener(ClientVisionCapture::onClientTickPost);
        NeoForge.EVENT_BUS.addListener(GhostPreviewHudOverlay::onClientTickPost);
        NeoForge.EVENT_BUS.addListener(this::onClientLoggingOut);

        LOGGER.info("Aurelia {} client module initialized (anti-pause, skin cache, status HUD, knowledge bridge, ghost preview, player vision)", AureliaMod.modVersion());
    }

    private void onRegisterMenuScreens(RegisterMenuScreensEvent event) {
        event.register(AureliaMenus.COMPANION_INVENTORY.get(), CompanionInventoryScreen::new);
    }

    private void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        AntiPauseHandler.onLoggingOut(event);
        ClientKnowledgeBridge.onClientLoggingOut(event);
        GhostPreviewRenderer.clear();
        GhostPreviewHudOverlay.clear();
        ClientVisionCapture.clear();
        CompanionSkinCache.clear();
        CompanionHudOverlay.clear();
    }
}

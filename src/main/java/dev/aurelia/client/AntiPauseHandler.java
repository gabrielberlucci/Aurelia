package dev.aurelia.client;

import dev.aurelia.AureliaMod;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.StatusSyncPayload;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.ClientPauseChangeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

/**
 * Client-side Singleplayer anti-pause coordinator and pause-state reporter.
 * When {@code client.antiPause} is enabled and Muse is connected, keeps the integrated server ticking
 * through ESC / Alt+Tab. When disabled, reports genuine pause transitions to {@link AureliaMod} so
 * {@code GET /world/state} and {@code GET /events/wait} accurately expose {@code world_paused: true}.
 */
public final class AntiPauseHandler {

    private static volatile boolean companionOnline = false;

    private AntiPauseHandler() {
    }

    public static void onStatusSync(StatusSyncPayload payload) {
        companionOnline = payload.companionOnline();
        if (!companionOnline) {
            AureliaMod.onClientPauseStateChanged(false);
        }
    }

    public static boolean isCompanionOnline() {
        return companionOnline;
    }

    /**
     * Returns {@code true} when the Singleplayer pause check should be suppressed so the
     * integrated server keeps ticking while Muse is online.
     */
    public static boolean shouldPreventPause() {
        if (!companionOnline) {
            return false;
        }
        try {
            return AureliaClientConfig.ANTI_PAUSE.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    public static void onClientPauseChangePost(ClientPauseChangeEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.hasSingleplayerServer()) {
            AureliaMod.onClientPauseStateChanged(event.isPaused());
        }
    }

    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        companionOnline = false;
        AureliaMod.onClientPauseStateChanged(false);
    }
}

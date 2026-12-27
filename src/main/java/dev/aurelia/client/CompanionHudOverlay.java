package dev.aurelia.client;

import dev.aurelia.AureliaMod;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.StatusSyncPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderNameTagEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.UUID;

/**
 * Renders Muse's live display name + subtle overhead status tag (via {@link RenderNameTagEvent})
 * and a compact corner HUD status badge (via {@link RegisterGuiLayersEvent}).
 */
public final class CompanionHudOverlay {

    public static final ResourceLocation HUD_LAYER_ID = ResourceLocation.fromNamespaceAndPath(
            AureliaMod.MOD_ID,
            "companion_status"
    );

    private static final long VISION_INDICATOR_DURATION_MS = 2500L;
    private static final long VISION_INDICATOR_FADE_MS = 600L;

    @Nullable
    private static volatile UUID companionUuid;
    private static volatile boolean companionOnline = false;
    private static volatile String currentStatus = "";
    private static volatile long visionIndicatorUntilMs = 0L;
    private static volatile String visionIndicatorText = "";

    private CompanionHudOverlay() {
    }

    public static void onStatusSync(StatusSyncPayload payload) {
        companionUuid = payload.companionUuid();
        companionOnline = payload.companionOnline();
        currentStatus = payload.statusText();
    }

    public static void notifyVisionCapture(String source, @Nullable String reason) {
        if (!isVisionIndicatorEnabled()) {
            return;
        }
        String text;
        if ("hotkey".equalsIgnoreCase(source)) {
            text = "Shared view with Muse";
        } else if (reason != null && !reason.isBlank()) {
            String trimmed = reason.trim();
            if (trimmed.length() > 36) {
                trimmed = trimmed.substring(0, 36) + "...";
            }
            text = "Muse viewed: " + trimmed;
        } else {
            text = "Muse viewed your screen";
        }
        visionIndicatorText = text;
        visionIndicatorUntilMs = System.currentTimeMillis() + VISION_INDICATOR_DURATION_MS;
    }

    public static void clear() {
        companionUuid = null;
        companionOnline = false;
        currentStatus = "";
        visionIndicatorUntilMs = 0L;
        visionIndicatorText = "";
    }

    public static void onRenderNameTag(RenderNameTagEvent event) {
        UUID targetUuid = companionUuid != null ? companionUuid : CompanionSkinCache.companionUuid();
        if (targetUuid == null || !targetUuid.equals(event.getEntity().getUUID())) {
            return;
        }

        String syncedName = CompanionSkinCache.displayName();
        MutableComponent label = (syncedName != null && !syncedName.isBlank())
                ? Component.literal(syncedName)
                : event.getContent().copy();

        if (isOverheadEnabled() && companionOnline && currentStatus != null && !currentStatus.isBlank()) {
            label.append(Component.literal(" [" + currentStatus + "]")
                    .withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
        }

        event.setContent(label);
    }

    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAboveAll(HUD_LAYER_ID, CompanionHudOverlay::renderHudBadge);
    }

    private static void renderHudBadge(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null || minecraft.options.hideGui) {
            return;
        }

        Font font = minecraft.font;
        int x = 8;
        int y = 8;
        int dotSize = 5;
        int padX = 6;
        int padY = 4;

        if (companionOnline && isHudEnabled()) {
            String name = CompanionSkinCache.displayName();
            if (name == null || name.isBlank()) {
                name = "Muse";
            }
            String status = (currentStatus == null || currentStatus.isBlank()) ? "idle" : currentStatus;
            String text = name + " \u00B7 " + status;

            int textWidth = font.width(text);
            int boxWidth = padX + dotSize + 5 + textWidth + padX;
            int boxHeight = font.lineHeight + padY * 2;

            // Subtle translucent dark pill + thin border
            graphics.fill(x, y, x + boxWidth, y + boxHeight, 0x8810141C);
            graphics.fill(x, y, x + boxWidth, y + 1, 0x55FFFFFF);

            int dotColor = pickAccentColor(status);
            int dotX = x + padX;
            int dotY = y + (boxHeight - dotSize) / 2;
            graphics.fill(dotX, dotY, dotX + dotSize, dotY + dotSize, dotColor);

            graphics.drawString(font, text, dotX + dotSize + 5, y + padY, 0xFFE6ECF5, true);
            y += boxHeight + 4;
        }

        long remainingMs = visionIndicatorUntilMs - System.currentTimeMillis();
        if (remainingMs > 0 && isVisionIndicatorEnabled() && !visionIndicatorText.isEmpty()) {
            float alpha = remainingMs < VISION_INDICATOR_FADE_MS
                    ? Math.max(0f, remainingMs / (float) VISION_INDICATOR_FADE_MS)
                    : 1f;
            int bgAlpha = Math.round(0x99 * alpha);
            int borderAlpha = Math.round(0x77 * alpha);
            int textAlpha = Math.max(0x10, Math.round(0xFF * alpha));

            String label = visionIndicatorText;
            int textWidth = font.width(label);
            int boxWidth = padX + dotSize + 5 + textWidth + padX;
            int boxHeight = font.lineHeight + padY * 2;

            graphics.fill(x, y, x + boxWidth, y + boxHeight, (bgAlpha << 24) | 0x101824);
            graphics.fill(x, y, x + boxWidth, y + 1, (borderAlpha << 24) | 0x56CCF2);

            int dotX = x + padX;
            int dotY = y + (boxHeight - dotSize) / 2;
            graphics.fill(dotX, dotY, dotX + dotSize, dotY + dotSize, (textAlpha << 24) | 0x56CCF2);
            graphics.drawString(font, label, dotX + dotSize + 5, y + padY, (textAlpha << 24) | 0xE6ECF5, true);
        }
    }

    private static int pickAccentColor(String status) {
        String lower = status.toLowerCase(Locale.ROOT);
        if (lower.contains("think") || lower.contains("read") || lower.contains("search")) {
            return 0xFFF5B942; // warm amber
        }
        if (lower.contains("chat") || lower.contains("talk")) {
            return 0xFF56CCF2; // soft sky blue
        }
        if (lower.contains("sleep")) {
            return 0xFFB39DDB; // calm lavender
        }
        return 0xFF4CD964; // soft emerald for idle/online
    }

    private static boolean isOverheadEnabled() {
        try {
            return AureliaClientConfig.SHOW_OVERHEAD_STATUS.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    private static boolean isHudEnabled() {
        try {
            return AureliaClientConfig.SHOW_HUD_STATUS.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    private static boolean isVisionIndicatorEnabled() {
        try {
            return AureliaClientConfig.SHOW_VISION_INDICATOR.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }
}

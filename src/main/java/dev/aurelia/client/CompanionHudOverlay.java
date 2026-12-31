package dev.aurelia.client;

import dev.aurelia.AureliaMod;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.StatusSyncPayload;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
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

    private static final ResourceLocation HEART_SPRITE = ResourceLocation.withDefaultNamespace("hud/heart/full");
    private static final ResourceLocation HEART_CONTAINER_SPRITE = ResourceLocation.withDefaultNamespace("hud/heart/container");
    private static final ResourceLocation ARMOR_SPRITE = ResourceLocation.withDefaultNamespace("hud/armor_full");
    private static final ResourceLocation FOOD_SPRITE = ResourceLocation.withDefaultNamespace("hud/food_full");
    private static final ResourceLocation FOOD_EMPTY_SPRITE = ResourceLocation.withDefaultNamespace("hud/food_empty");

    private static final long VISION_INDICATOR_DURATION_MS = 2500L;
    private static final long VISION_INDICATOR_FADE_MS = 600L;

    @Nullable
    private static volatile UUID companionUuid;
    private static volatile boolean companionOnline = false;
    private static volatile String currentStatus = "";
    private static volatile float companionHealth = 20f;
    private static volatile float companionMaxHealth = 20f;
    private static volatile int companionArmor = 0;
    private static volatile int companionFoodLevel = 20;
    private static volatile int companionExperienceLevel = 0;
    private static volatile long visionIndicatorUntilMs = 0L;
    private static volatile String visionIndicatorText = "";

    private CompanionHudOverlay() {
    }

    public static void onStatusSync(StatusSyncPayload payload) {
        companionUuid = payload.companionUuid();
        companionOnline = payload.companionOnline();
        currentStatus = payload.statusText();
        companionHealth = payload.health();
        companionMaxHealth = payload.maxHealth();
        companionArmor = payload.armor();
        companionFoodLevel = payload.foodLevel();
        companionExperienceLevel = payload.experienceLevel();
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
        companionHealth = 20f;
        companionMaxHealth = 20f;
        companionArmor = 0;
        companionFoodLevel = 20;
        companionExperienceLevel = 0;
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
            long nowMs = System.currentTimeMillis();
            String animated = animateStatus(currentStatus, nowMs);
            int accent = pickAccentColor(currentStatus);
            label.append(Component.literal(" [" + animated + "]")
                    .withStyle(Style.EMPTY.withColor(accent & 0xFFFFFF).withItalic(true)));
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
            long nowMs = System.currentTimeMillis();
            String animatedStatus = animateStatus(status, nowMs);
            String text = name + " \u00B7 " + animatedStatus;

            int hp = Math.round(companionHealth);
            int maxHp = Math.max(1, Math.round(companionMaxHealth));
            String hpText = hp + "/" + maxHp;
            String armorText = String.valueOf(companionArmor);
            String foodText = companionFoodLevel + "/20";
            String xpText = "Lv." + companionExperienceLevel;
            int iconSize = 9;
            int iconGap = 2;
            int itemGap = 7;
            int vitalsWidth = (iconSize + iconGap + font.width(hpText)) + itemGap
                    + (iconSize + iconGap + font.width(armorText)) + itemGap
                    + (iconSize + iconGap + font.width(foodText)) + itemGap
                    + (7 + iconGap + font.width(xpText));

            int textWidth = font.width(text);
            int row1Width = padX + dotSize + 5 + textWidth + padX;
            int row2Width = padX + vitalsWidth + padX;
            int boxWidth = Math.max(row1Width, row2Width);
            int boxHeight = padY + font.lineHeight + 3 + Math.max(font.lineHeight, iconSize) + padY;

            // Subtle translucent dark pill + thin border
            graphics.fill(x, y, x + boxWidth, y + boxHeight, 0x8810141C);
            graphics.fill(x, y, x + boxWidth, y + 1, 0x55FFFFFF);

            int dotColor = pickAccentColor(status);
            if (isActiveBrainState(status)) {
                int alpha = pulseAlpha(nowMs);
                dotColor = (alpha << 24) | (dotColor & 0x00FFFFFF);
            }
            int dotX = x + padX;
            int dotY = y + padY + (font.lineHeight - dotSize) / 2;
            graphics.fill(dotX, dotY, dotX + dotSize, dotY + dotSize, dotColor);

            graphics.drawString(font, text, dotX + dotSize + 5, y + padY, pickTextColor(status), true);

            int vitalsX = x + padX;
            int row2Height = Math.max(font.lineHeight, iconSize);
            int vitalsTextY = y + padY + font.lineHeight + 3 + (row2Height - font.lineHeight) / 2;
            int vitalsIconY = y + padY + font.lineHeight + 3 + (row2Height - iconSize) / 2;

            // Health icon + value
            graphics.blitSprite(HEART_CONTAINER_SPRITE, vitalsX, vitalsIconY, iconSize, iconSize);
            graphics.blitSprite(HEART_SPRITE, vitalsX, vitalsIconY, iconSize, iconSize);
            vitalsX += iconSize + iconGap;
            graphics.drawString(font, hpText, vitalsX, vitalsTextY, 0xFFFF6B6B, true);
            vitalsX += font.width(hpText) + itemGap;

            // Armor icon + value
            graphics.blitSprite(ARMOR_SPRITE, vitalsX, vitalsIconY, iconSize, iconSize);
            vitalsX += iconSize + iconGap;
            graphics.drawString(font, armorText, vitalsX, vitalsTextY, 0xFF9EB4CC, true);
            vitalsX += font.width(armorText) + itemGap;

            // Food icon + value
            graphics.blitSprite(FOOD_EMPTY_SPRITE, vitalsX, vitalsIconY, iconSize, iconSize);
            graphics.blitSprite(FOOD_SPRITE, vitalsX, vitalsIconY, iconSize, iconSize);
            vitalsX += iconSize + iconGap;
            graphics.drawString(font, foodText, vitalsX, vitalsTextY, 0xFFF2B857, true);
            vitalsX += font.width(foodText) + itemGap;

            // XP orb icon (pixel-art 7x7) + level
            int orbY = y + padY + font.lineHeight + 3 + (row2Height - 7) / 2;
            drawXpOrb(graphics, vitalsX, orbY);
            vitalsX += 7 + iconGap;
            graphics.drawString(font, xpText, vitalsX, vitalsTextY, 0xFF80FF20, true);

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

    private static void drawXpOrb(GuiGraphics graphics, int x, int y) {
        graphics.fill(x + 2, y, x + 5, y + 7, 0xFF2E7D11);
        graphics.fill(x, y + 2, x + 7, y + 5, 0xFF2E7D11);
        graphics.fill(x + 1, y + 1, x + 6, y + 6, 0xFF55CC18);
        graphics.fill(x + 2, y + 2, x + 5, y + 5, 0xFF9BFF38);
        graphics.fill(x + 2, y + 1, x + 4, y + 3, 0xFFE8FF99);
    }

    private static int pickAccentColor(String status) {
        String lower = status == null ? "" : status.toLowerCase(Locale.ROOT);
        if (containsAny(lower, "fight", "retreat", "lava", "drown", "suffocat", "snow", "heal", "eat", "totem", "flee")) {
            return 0xFFFF5C5C; // coral red/orange for combat and survival danger
        }
        if (isActiveBrainState(lower)) {
            return 0xFFF5B942; // warm amber for active brain work
        }
        if (containsAny(lower, "min", "build", "mov", "follow", "craft", "trad", "enchant", "anvil", "clear", "restock", "skill", "teleport", "collect", "chat")) {
            return 0xFF56CCF2; // sky cyan for physical actions and chatting
        }
        if (lower.contains("sleep")) {
            return 0xFFB39DDB; // calm lavender for sleeping
        }
        if (lower.contains("brain paused")) {
            return 0xFF8B949E; // muted slate gray for a paused brain link
        }
        return 0xFF4CD964; // soft emerald for idle/ready
    }

    private static int pickTextColor(String status) {
        String lower = status == null ? "" : status.toLowerCase(Locale.ROOT);
        if (lower.contains("brain paused")) {
            return 0xFFA0AABB;
        }
        return 0xFFE6ECF5;
    }

    private static boolean isActiveBrainState(String status) {
        String lower = status == null ? "" : status.toLowerCase(Locale.ROOT);
        return containsAny(lower, "think", "scan", "inspect", "research", "checking", "planning", "looking", "writing");
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static String animateStatus(String status, long nowMs) {
        if (status == null) {
            return "";
        }
        if (!status.endsWith("...")) {
            return status;
        }
        String base = status.substring(0, status.length() - 3);
        int dots = (int) ((nowMs / 450L) % 3L) + 1;
        return base + ".".repeat(dots);
    }

    private static int pulseAlpha(long nowMs) {
        double phase = (nowMs % 1200L) / 1200.0 * Math.PI * 2.0;
        double factor = 0.65 + 0.35 * (0.5 + 0.5 * Math.sin(phase));
        return (int) Math.round(255.0 * factor);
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

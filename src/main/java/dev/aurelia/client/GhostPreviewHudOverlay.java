package dev.aurelia.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.aurelia.AureliaMod;
import dev.aurelia.builder.GhostPreviewSupport;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.GhostPreviewPayload;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;

/**
 * Strictly {@code Dist.CLIENT} top-right Crosshair Ghost Block Inspector HUD, active slice/mode
 * pill, and 4 optional unbound keybinds for Y-layer slicing and render-mode toggling.
 */
public final class GhostPreviewHudOverlay {

    public static final ResourceLocation HUD_LAYER_ID = ResourceLocation.fromNamespaceAndPath(
            AureliaMod.MOD_ID,
            "ghost_preview_inspector"
    );

    public static final KeyMapping KEY_LAYER_MODE = new KeyMapping(
            "key.aurelia.ghost_layer_mode",
            InputConstants.UNKNOWN.getValue(),
            "key.categories.aurelia"
    );

    public static final KeyMapping KEY_LAYER_UP = new KeyMapping(
            "key.aurelia.ghost_layer_up",
            InputConstants.UNKNOWN.getValue(),
            "key.categories.aurelia"
    );

    public static final KeyMapping KEY_LAYER_DOWN = new KeyMapping(
            "key.aurelia.ghost_layer_down",
            InputConstants.UNKNOWN.getValue(),
            "key.categories.aurelia"
    );

    public static final KeyMapping KEY_RENDER_MODE = new KeyMapping(
            "key.aurelia.ghost_render_mode",
            InputConstants.UNKNOWN.getValue(),
            "key.categories.aurelia"
    );

    private static final int MAX_PROPS_CHARS = 48;
    private static volatile ExternalHudMods externalHudMods;

    private record ExternalHudMods(boolean jade, boolean wthit, boolean top) {
    }

    private GhostPreviewHudOverlay() {
    }

    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(KEY_LAYER_MODE);
        event.register(KEY_LAYER_UP);
        event.register(KEY_LAYER_DOWN);
        event.register(KEY_RENDER_MODE);
    }

    public static void onClientTickPost(ClientTickEvent.Post event) {
        while (KEY_LAYER_MODE.consumeClick()) {
            GhostPreviewRenderer.cycleLayerMode();
        }
        while (KEY_LAYER_UP.consumeClick()) {
            GhostPreviewRenderer.stepLayerUp();
        }
        while (KEY_LAYER_DOWN.consumeClick()) {
            GhostPreviewRenderer.stepLayerDown();
        }
        while (KEY_RENDER_MODE.consumeClick()) {
            GhostPreviewRenderer.toggleRenderMode();
        }
    }

    public static void onRegisterGuiLayers(RegisterGuiLayersEvent event) {
        event.registerAboveAll(HUD_LAYER_ID, GhostPreviewHudOverlay::renderHud);
    }

    public static void clear() {
        // Transient state is owned by GhostPreviewRenderer
    }

    private static void renderHud(GuiGraphics graphics, DeltaTracker deltaTracker) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || mc.player == null || mc.options.hideGui) {
            return;
        }
        if (!GhostPreviewRenderer.isPreviewActive()) {
            return;
        }

        Font font = mc.font;
        int rightEdge = graphics.guiWidth() - 8;
        int y = 8;
        int padX = 6;
        int padY = 4;

        GhostPreviewSupport.LayerFilter filter = GhostPreviewRenderer.currentLayerFilter();
        GhostPreviewSupport.RenderMode mode = GhostPreviewRenderer.currentRenderMode();
        int sizeY = GhostPreviewRenderer.activeSizeY();

        // Compact active layer/mode badge when non-default
        if (filter.mode() != GhostPreviewSupport.LayerMode.ALL || mode == GhostPreviewSupport.RenderMode.BOXES) {
            StringBuilder badge = new StringBuilder("Blueprint Layer: ").append(filter.formatLabel(sizeY));
            if (mode == GhostPreviewSupport.RenderMode.BOXES) {
                badge.append(" [Boxes]");
            }
            String text = badge.toString();
            int pillW = padX + font.width(text) + padX;
            int pillH = padY + font.lineHeight + padY;
            int pillX = rightEdge - pillW;

            graphics.fill(pillX, y, rightEdge, y + pillH, 0x8810141C);
            graphics.fill(pillX, y, rightEdge, y + 1, 0x7756CCF2);
            graphics.drawString(font, text, pillX + padX, y + padY, 0xFFE6ECF5, true);
            y += pillH + 4;
        }

        ExternalHudMods mods = externalHudMods();
        if (!GhostPreviewSupport.shouldRenderBuiltInInspector(
                isInspectorEnabled(),
                resolveInspectorMode(),
                mods.jade(),
                mods.wthit(),
                mods.top()
        )) {
            return;
        }

        GhostPreviewRenderer.InspectedGhostBlock hit = GhostPreviewRenderer.raycastTarget(mc, resolveMaxDistance());
        if (hit == null) {
            return;
        }

        GhostPreviewSupport.FormattedBlockInfo info = GhostPreviewSupport.formatCanonicalState(
                hit.canonicalState(), MAX_PROPS_CHARS
        );
        BlockState resolved = hit.resolvedState();
        String displayName = (resolved != null)
                ? resolved.getBlock().getName().getString()
                : info.blockId();
        Item iconItem = (resolved != null) ? resolved.getBlock().asItem() : Items.AIR;
        boolean hasIcon = iconItem != Items.AIR;

        String idLine = info.blockId();
        String propsLine = info.propertiesSummary();
        boolean isObstruction = hit.stateFlags() == GhostPreviewPayload.BlockEntry.FLAG_OBSTRUCTION;
        String statusText;
        int statusColor;
        int accentColor;
        if (isObstruction) {
            String foundName = mc.level.getBlockState(hit.worldPos()).getBlock().getName().getString();
            statusText = "Obstruction (found: " + foundName + ")";
            statusColor = 0xFFFF8C42;
            accentColor = 0xAAFF6B35;
        } else {
            statusText = "Pending";
            statusColor = 0xFF56CCF2;
            accentColor = 0x8856CCF2;
        }
        String relLine = statusText + "  Rel (" + hit.relX() + ", " + hit.relY() + ", " + hit.relZ() + ")";

        int textOffset = hasIcon ? 22 : 0;
        int maxTextW = Math.max(font.width(displayName), font.width(idLine));
        if (!propsLine.isEmpty()) {
            maxTextW = Math.max(maxTextW, font.width(propsLine));
        }
        maxTextW = Math.max(maxTextW, font.width(relLine));

        int cardW = padX + textOffset + maxTextW + padX;
        int lines = propsLine.isEmpty() ? 3 : 4;
        int cardH = padY + (lines * (font.lineHeight + 2)) - 2 + padY;
        if (hasIcon) {
            cardH = Math.max(cardH, padY + 16 + padY);
        }
        int cardX = rightEdge - cardW;

        graphics.fill(cardX, y, rightEdge, y + cardH, 0x9910141C);
        graphics.fill(cardX, y, rightEdge, y + 1, accentColor);

        if (hasIcon) {
            int iconX = cardX + padX;
            int iconY = y + padY + Math.max(0, (cardH - padY * 2 - 16) / 2);
            graphics.renderItem(new ItemStack(iconItem), iconX, iconY);
        }

        int tx = cardX + padX + textOffset;
        int ty = y + padY;
        graphics.drawString(font, displayName, tx, ty, 0xFFFFFFFF, true);
        ty += font.lineHeight + 2;
        graphics.drawString(font, idLine, tx, ty, 0xFF9EB4CC, true);
        ty += font.lineHeight + 2;
        if (!propsLine.isEmpty()) {
            graphics.drawString(font, propsLine, tx, ty, 0xFFCBD5E1, true);
            ty += font.lineHeight + 2;
        }
        graphics.drawString(font, relLine, tx, ty, statusColor, true);
    }

    private static boolean isInspectorEnabled() {
        try {
            return Boolean.TRUE.equals(AureliaClientConfig.SHOW_GHOST_PREVIEW_INSPECTOR.get());
        } catch (IllegalStateException e) {
            return true;
        }
    }

    private static GhostPreviewSupport.InspectorMode resolveInspectorMode() {
        try {
            return GhostPreviewSupport.InspectorMode.parse(AureliaClientConfig.GHOST_PREVIEW_INSPECTOR_MODE.get());
        } catch (IllegalStateException e) {
            return GhostPreviewSupport.InspectorMode.AUTO;
        }
    }

    private static ExternalHudMods externalHudMods() {
        ExternalHudMods cached = externalHudMods;
        if (cached != null) {
            return cached;
        }
        try {
            ModList modList = ModList.get();
            if (modList != null) {
                cached = new ExternalHudMods(
                        modList.isLoaded("jade"),
                        modList.isLoaded("wthit"),
                        modList.isLoaded("theoneprobe")
                );
                externalHudMods = cached;
                return cached;
            }
        } catch (Throwable ignored) {
            // Leave uncached until ModList is initialized
        }
        return new ExternalHudMods(false, false, false);
    }

    private static double resolveMaxDistance() {
        try {
            return Math.clamp(AureliaClientConfig.GHOST_PREVIEW_INSPECTOR_MAX_DISTANCE.get(), 4.0, 64.0);
        } catch (IllegalStateException e) {
            return 24.0;
        }
    }
}

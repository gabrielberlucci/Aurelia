package dev.aurelia.client;

import dev.aurelia.player.CompanionInventoryMenu;
import dev.aurelia.player.CompanionInventoryMenu.CompanionTab;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * Custom client screen for {@link CompanionInventoryMenu}.
 * Renders explicit section labels (Inventory, Hotbar, Offhand, Armor, Backpack, dynamic Curios slot names)
 * and compact icon side-tab buttons (using mod item icons when installed, with vanilla fallbacks).
 */
public final class CompanionInventoryScreen extends AbstractContainerScreen<CompanionInventoryMenu> {

    private static final int BG_COLOR = 0xFFC6C6C6;
    private static final int BORDER_DARK = 0xFF373737;
    private static final int BORDER_LIGHT = 0xFFFFFFFF;
    private static final int SLOT_BG = 0xFF8B8B8B;
    private static final int SLOT_HIGHLIGHT = 0xFFFFFFFF;
    private static final int SLOT_SHADOW = 0xFF373737;
    private static final int LABEL_COLOR = 0xFF404040;
    private static final int SUB_LABEL_COLOR = 0xFF303030;
    private static final int TAB_ACTIVE_BG = 0xFFE0E0E0;
    private static final int TAB_INACTIVE_BG = 0xFF9E9E9E;
    private static final int TAB_DISABLED_BG = 0xFF6B6B6B;

    private static double savedCursorX = Double.NaN;
    private static double savedCursorY = Double.NaN;

    private ItemStack invIcon = ItemStack.EMPTY;
    private ItemStack armorIcon = ItemStack.EMPTY;
    private ItemStack backpackIcon = ItemStack.EMPTY;
    private ItemStack curiosIcon = ItemStack.EMPTY;

    public CompanionInventoryScreen(CompanionInventoryMenu menu, Inventory playerInventory, Component title) {
        super(menu, playerInventory, title);
        this.imageWidth = CompanionInventoryMenu.GUI_WIDTH;
        this.imageHeight = CompanionInventoryMenu.GUI_HEIGHT;
        this.titleLabelX = 8;
        this.titleLabelY = 6;
        this.inventoryLabelX = 8;
        this.inventoryLabelY = 129;
    }

    @Override
    protected void init() {
        super.init();
        this.invIcon = new ItemStack(Items.CHEST);
        this.armorIcon = new ItemStack(Items.DIAMOND_CHESTPLATE);
        this.backpackIcon = resolveFirstItem(
                Items.BUNDLE,
                "sophisticatedbackpacks:backpack",
                "travelersbackpack:standard"
        );
        this.curiosIcon = resolveFirstItem(
                Items.AMETHYST_SHARD,
                "curios:ring",
                "curios:amulet",
                "curios:bracelet"
        );

        int btnSize = 24;
        int btnX = this.leftPos - btnSize - 4;
        int startY = this.topPos + 12;

        addIconTabButton(btnX, startY, btnSize, "Inventory", CompanionTab.INVENTORY, true, this.invIcon);
        addIconTabButton(btnX, startY + 28, btnSize, "Armor", CompanionTab.ARMOR, true, this.armorIcon);
        addIconTabButton(btnX, startY + 56, btnSize, "Backpack", CompanionTab.BACKPACK, this.menu.hasBackpack(), this.backpackIcon);
        addIconTabButton(btnX, startY + 84, btnSize, "Curios", CompanionTab.CURIOS, true, this.curiosIcon);

        if (!Double.isNaN(savedCursorX) && !Double.isNaN(savedCursorY) && this.minecraft != null) {
            GLFW.glfwSetCursorPos(this.minecraft.getWindow().getWindow(), savedCursorX, savedCursorY);
            savedCursorX = Double.NaN;
            savedCursorY = Double.NaN;
        }

        if (this.menu.totalPages() > 1) {
            int pageY = startY + 116;
            PageButton prev = new PageButton(
                    btnX, pageY, btnSize, 18,
                    Component.literal("<"),
                    b -> sendButton(CompanionInventoryMenu.BUTTON_PREV_PAGE)
            );
            prev.active = this.menu.page() > 0;
            prev.setTooltip(Tooltip.create(Component.literal("Previous page")));
            this.addRenderableWidget(prev);

            PageButton next = new PageButton(
                    btnX, pageY + 20, btnSize, 18,
                    Component.literal(">"),
                    b -> sendButton(CompanionInventoryMenu.BUTTON_NEXT_PAGE)
            );
            next.active = this.menu.page() + 1 < this.menu.totalPages();
            next.setTooltip(Tooltip.create(Component.literal("Next page")));
            this.addRenderableWidget(next);
        }
    }

    private void addIconTabButton(
            int x,
            int y,
            int size,
            String label,
            CompanionTab tab,
            boolean enabled,
            ItemStack icon
    ) {
        boolean active = this.menu.tab() == tab;
        IconTabButton button = new IconTabButton(
                x, y, size, size,
                Component.literal(label),
                b -> sendButton(tab.buttonId()),
                icon,
                active,
                enabled
        );
        button.active = enabled && !active;
        String tip = enabled ? label : label + " (none equipped)";
        button.setTooltip(Tooltip.create(Component.literal(tip)));
        this.addRenderableWidget(button);
    }

    private static ItemStack resolveFirstItem(Item fallback, String... ids) {
        for (String raw : ids) {
            ResourceLocation rl = ResourceLocation.tryParse(raw);
            if (rl != null && BuiltInRegistries.ITEM.containsKey(rl)) {
                Item item = BuiltInRegistries.ITEM.get(rl);
                if (item != Items.AIR) {
                    return new ItemStack(item);
                }
            }
        }
        return new ItemStack(fallback);
    }

    private void sendButton(int buttonId) {
        if (this.minecraft != null && this.minecraft.gameMode != null) {
            double[] cx = new double[1];
            double[] cy = new double[1];
            GLFW.glfwGetCursorPos(this.minecraft.getWindow().getWindow(), cx, cy);
            savedCursorX = cx[0];
            savedCursorY = cy[0];
            this.minecraft.gameMode.handleInventoryButtonClick(this.menu.containerId, buttonId);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        this.renderTooltip(graphics, mouseX, mouseY);
        if (this.menu.tab() == CompanionTab.CURIOS && this.hoveredSlot != null && !this.hoveredSlot.hasItem()) {
            int idx = this.hoveredSlot.getSlotIndex();
            List<String> labels = this.menu.curioSlotLabels();
            if (idx >= 0 && idx < labels.size()) {
                graphics.renderTooltip(this.font, Component.literal(labels.get(idx)), mouseX, mouseY);
            }
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        int x = this.leftPos;
        int y = this.topPos;
        int w = this.imageWidth;
        int h = this.imageHeight;

        // Vanilla-style beveled panel
        graphics.fill(x - 1, y - 1, x + w + 1, y + h + 1, BORDER_DARK);
        graphics.fill(x, y, x + w, y + h, BG_COLOR);
        graphics.fill(x, y, x + w - 1, y + 1, BORDER_LIGHT);
        graphics.fill(x, y, x + 1, y + h - 1, BORDER_LIGHT);

        // Optional horizontal bar for backpack upgrade slots below the window
        if (this.menu.tab() == CompanionTab.BACKPACK && this.menu.backpackUpgradeSlotCount() > 0) {
            int upCount = this.menu.backpackUpgradeSlotCount();
            int pw = 8 + upCount * 18;
            int ph = 26;
            int px = x + (w - pw) / 2;
            int py = y + h + 2;
            graphics.fill(px - 1, py - 1, px + pw + 1, py + ph + 1, BORDER_DARK);
            graphics.fill(px, py, px + pw, py + ph, BG_COLOR);
            graphics.fill(px, py, px + pw - 1, py + 1, BORDER_LIGHT);
            graphics.fill(px, py, px + 1, py + ph - 1, BORDER_LIGHT);
        }

        // Draw slot boxes for every active slot (plus empty-slot silhouette icons)
        for (int i = 0; i < this.menu.slots.size(); i++) {
            Slot slot = this.menu.slots.get(i);
            int sx = x + slot.x;
            int sy = y + slot.y;
            drawSlotBox(graphics, sx - 1, sy - 1);
            if (!slot.hasItem()) {
                drawEmptySlotIcon(graphics, slot, sx, sy);
            }
        }

        // Visual divider above Hotbar on Inventory tab
        if (this.menu.tab() == CompanionTab.INVENTORY) {
            graphics.fill(x + 7, y + 84, x + w - 7, y + 85, 0xFF707070);
        }
    }

    private void drawSlotBox(GuiGraphics graphics, int sx, int sy) {
        graphics.fill(sx, sy, sx + 18, sy + 18, SLOT_SHADOW);
        graphics.fill(sx + 1, sy + 1, sx + 18, sy + 18, SLOT_HIGHLIGHT);
        graphics.fill(sx + 1, sy + 1, sx + 17, sy + 17, SLOT_BG);
    }

    private void drawEmptySlotIcon(GuiGraphics graphics, Slot slot, int sx, int sy) {
        if (this.minecraft == null) {
            return;
        }
        ResourceLocation spriteLoc = null;
        int idx = slot.getSlotIndex();
        switch (this.menu.tab()) {
            case INVENTORY -> {
                if (idx == CompanionInventoryMenu.INVENTORY_MAIN_SLOTS + CompanionInventoryMenu.HOTBAR_SLOTS) {
                    spriteLoc = InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD;
                }
            }
            case ARMOR -> {
                spriteLoc = switch (idx) {
                    case 0 -> InventoryMenu.EMPTY_ARMOR_SLOT_HELMET;
                    case 1 -> InventoryMenu.EMPTY_ARMOR_SLOT_CHESTPLATE;
                    case 2 -> InventoryMenu.EMPTY_ARMOR_SLOT_LEGGINGS;
                    case 3 -> InventoryMenu.EMPTY_ARMOR_SLOT_BOOTS;
                    case 4 -> InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD;
                    default -> null;
                };
            }
            case BACKPACK -> {
                if (slot.y >= CompanionInventoryMenu.GUI_HEIGHT) {
                    drawDashedUpgradeSlotIcon(graphics, sx, sy);
                    return;
                }
            }
            case CURIOS -> {
                List<String> labels = this.menu.curioSlotLabels();
                if (slot.container != this.minecraft.player.getInventory() && idx >= 0 && idx < labels.size()) {
                    String raw = labels.get(idx);
                    int bracket = raw.indexOf('[');
                    String slotType = bracket >= 0 ? raw.substring(0, bracket) : raw;
                    spriteLoc = resolveCurioSprite(slotType);
                }
            }
            default -> {
            }
        }
        if (spriteLoc == null) {
            return;
        }
        TextureAtlasSprite sprite = this.minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(spriteLoc);
        if (sprite != null && !MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name())) {
            graphics.blit(sx, sy, 0, 16, 16, sprite);
        }
    }

    private ResourceLocation resolveCurioSprite(String slotType) {
        if (this.minecraft != null && this.minecraft.level != null) {
            try {
                Class<?> api = Class.forName("top.theillusivec4.curios.api.CuriosApi");
                java.lang.reflect.Method getSlot = api.getMethod("getSlot", String.class, net.minecraft.world.level.Level.class);
                Object opt = getSlot.invoke(null, slotType, this.minecraft.level);
                if (opt instanceof java.util.Optional<?> optional && optional.isPresent()) {
                    Object slotInfo = optional.get();
                    java.lang.reflect.Method getIcon = slotInfo.getClass().getMethod("getIcon");
                    Object iconObj = getIcon.invoke(slotInfo);
                    if (iconObj instanceof ResourceLocation iconLoc) {
                        TextureAtlasSprite sprite = this.minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(iconLoc);
                        if (sprite != null && !MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name())) {
                            return iconLoc;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Curios not installed or API signature changed; fall back below.
            }
        }
        ResourceLocation direct = ResourceLocation.fromNamespaceAndPath("curios", "slot/empty_" + slotType + "_slot");
        if (this.minecraft != null) {
            TextureAtlasSprite sprite = this.minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(direct);
            if (sprite != null && !MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name())) {
                return direct;
            }
        }
        return switch (slotType) {
            case "head" -> InventoryMenu.EMPTY_ARMOR_SLOT_HELMET;
            case "body", "chest" -> InventoryMenu.EMPTY_ARMOR_SLOT_CHESTPLATE;
            case "legs" -> InventoryMenu.EMPTY_ARMOR_SLOT_LEGGINGS;
            case "feet" -> InventoryMenu.EMPTY_ARMOR_SLOT_BOOTS;
            default -> ResourceLocation.fromNamespaceAndPath("curios", "slot/empty_curio_slot");
        };
    }

    private void drawDashedUpgradeSlotIcon(GuiGraphics graphics, int sx, int sy) {
        if (this.minecraft != null) {
            ResourceLocation nativeSprite = ResourceLocation.tryParse("sophisticatedcore:slot/empty_upgrade_slot");
            if (nativeSprite != null) {
                TextureAtlasSprite sprite = this.minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(nativeSprite);
                if (sprite != null && !MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name())) {
                    graphics.blit(sx, sy, 0, 16, 16, sprite);
                    return;
                }
            }
        }
        int c = 0xFF282828;
        // Corners (2x2 L-shape)
        graphics.fill(sx + 1, sy + 1, sx + 3, sy + 2, c);
        graphics.fill(sx + 1, sy + 1, sx + 2, sy + 3, c);
        graphics.fill(sx + 13, sy + 1, sx + 15, sy + 2, c);
        graphics.fill(sx + 14, sy + 1, sx + 15, sy + 3, c);
        graphics.fill(sx + 1, sy + 14, sx + 3, sy + 15, c);
        graphics.fill(sx + 1, sy + 13, sx + 2, sy + 15, c);
        graphics.fill(sx + 13, sy + 14, sx + 15, sy + 15, c);
        graphics.fill(sx + 14, sy + 13, sx + 15, sy + 15, c);
        // Top & bottom dashes
        for (int dx : new int[]{4, 7, 10}) {
            graphics.fill(sx + dx, sy + 1, sx + dx + 2, sy + 2, c);
            graphics.fill(sx + dx, sy + 14, sx + dx + 2, sy + 15, c);
        }
        // Left & right dashes
        for (int dy : new int[]{4, 7, 10}) {
            graphics.fill(sx + 1, sy + dy, sx + 2, sy + dy + 2, c);
            graphics.fill(sx + 14, sy + dy, sx + 15, sy + dy + 2, c);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.drawString(this.font, this.title, this.titleLabelX, this.titleLabelY, LABEL_COLOR, false);
        graphics.drawString(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY, LABEL_COLOR, false);

        switch (this.menu.tab()) {
            case INVENTORY -> {
                graphics.drawString(this.font, "Inventory", 8, 18, SUB_LABEL_COLOR, false);
                graphics.drawString(this.font, "Hotbar", 8, 86, SUB_LABEL_COLOR, false);
                graphics.drawString(this.font, "Offhand:", 108, 121, SUB_LABEL_COLOR, false);
            }
            case ARMOR -> {
                drawCenteredSlotLabel(graphics, "Head", 12, 40);
                drawCenteredSlotLabel(graphics, "Chest", 44, 40);
                drawCenteredSlotLabel(graphics, "Legs", 76, 40);
                drawCenteredSlotLabel(graphics, "Feet", 108, 40);
                drawCenteredSlotLabel(graphics, "Off", 148, 40);
            }
            case BACKPACK -> {
                if (this.menu.totalPages() > 1) {
                    String info = "Page " + (this.menu.page() + 1) + "/" + this.menu.totalPages();
                    graphics.drawString(this.font, info, this.imageWidth - 8 - this.font.width(info), 6, SUB_LABEL_COLOR, false);
                }
            }
            case CURIOS -> {
                if (this.menu.totalPages() > 1) {
                    String info = "Page " + (this.menu.page() + 1) + "/" + this.menu.totalPages();
                    graphics.drawString(this.font, info, this.imageWidth - 8 - this.font.width(info), 6, SUB_LABEL_COLOR, false);
                }
                List<String> labels = this.menu.curioSlotLabels();
                if (labels.isEmpty()) {
                    graphics.drawString(this.font, "No Curios slots found", 8, 48, SUB_LABEL_COLOR, false);
                }
                for (int i = 0; i < labels.size(); i++) {
                    int row = i / CompanionInventoryMenu.CURIOS_COLS;
                    int col = i % CompanionInventoryMenu.CURIOS_COLS;
                    int centerX = 14 + col * 26 + 8;
                    int sy = 24 + row * 32 + 19;
                    String nice = formatCurioLabel(labels.get(i));
                    float scale = 0.65f;
                    int textW = Math.round(this.font.width(nice) * scale);
                    graphics.pose().pushPose();
                    graphics.pose().translate(centerX - textW / 2.0f, sy, 0);
                    graphics.pose().scale(scale, scale, 1.0f);
                    graphics.drawString(this.font, nice, 0, 0, SUB_LABEL_COLOR, false);
                    graphics.pose().popPose();
                }
            }
        }
    }

    private static String formatCurioLabel(String raw) {
        int bracket = raw.indexOf('[');
        String base = bracket >= 0 ? raw.substring(0, bracket) : raw;
        if (base.isEmpty()) {
            return raw;
        }
        String cap = Character.toUpperCase(base.charAt(0)) + base.substring(1);
        return cap.length() > 7 ? cap.substring(0, 7) : cap;
    }

    private void drawCenteredSlotLabel(GuiGraphics graphics, String text, int slotX, int y) {
        int centerX = slotX + 8;
        int w = this.font.width(text);
        graphics.drawString(this.font, text, centerX - w / 2, y, SUB_LABEL_COLOR, false);
    }

    private static final class IconTabButton extends Button {
        private final ItemStack icon;
        private final boolean selected;
        private final boolean enabledTab;

        private IconTabButton(
                int x, int y, int width, int height,
                Component message,
                OnPress onPress,
                ItemStack icon,
                boolean selected,
                boolean enabledTab
        ) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.icon = icon;
            this.selected = selected;
            this.enabledTab = enabledTab;
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int x = this.getX();
            int y = this.getY();
            int w = this.getWidth();
            int h = this.getHeight();

            int bg = !enabledTab ? TAB_DISABLED_BG : (selected ? TAB_ACTIVE_BG : (this.isHovered() ? 0xFFB8B8B8 : TAB_INACTIVE_BG));
            graphics.fill(x - 1, y - 1, x + w + 1, y + h + 1, selected ? BORDER_LIGHT : BORDER_DARK);
            graphics.fill(x, y, x + w, y + h, bg);

            if (!icon.isEmpty()) {
                graphics.renderItem(icon, x + (w - 16) / 2, y + (h - 16) / 2);
            }
        }
    }

    private final class PageButton extends Button {
        private PageButton(int x, int y, int width, int height, Component message, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        }

        @Override
        protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            int x = this.getX();
            int y = this.getY();
            int w = this.getWidth();
            int h = this.getHeight();

            int bg = !this.active ? TAB_DISABLED_BG : (this.isHovered() ? 0xFFB8B8B8 : TAB_INACTIVE_BG);
            graphics.fill(x - 1, y - 1, x + w + 1, y + h + 1, BORDER_DARK);
            graphics.fill(x, y, x + w, y + h, bg);

            int textColor = this.active ? 0xFF202020 : 0xFFA0A0A0;
            int textX = x + (w - CompanionInventoryScreen.this.font.width(this.getMessage())) / 2;
            int textY = y + (h - CompanionInventoryScreen.this.font.lineHeight) / 2 + 1;
            graphics.drawString(CompanionInventoryScreen.this.font, this.getMessage(), textX, textY, textColor, false);
        }
    }
}

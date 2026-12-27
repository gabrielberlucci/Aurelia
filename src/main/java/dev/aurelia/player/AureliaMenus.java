package dev.aurelia.player;

import dev.aurelia.AureliaMod;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Registers Aurelia's custom {@link MenuType} entries.
 */
public final class AureliaMenus {

    public static final DeferredRegister<MenuType<?>> MENUS =
            DeferredRegister.create(Registries.MENU, AureliaMod.MOD_ID);

    public static final DeferredHolder<MenuType<?>, MenuType<CompanionInventoryMenu>> COMPANION_INVENTORY =
            MENUS.register("companion_inventory", () -> IMenuTypeExtension.create(CompanionInventoryMenu::fromNetwork));

    private AureliaMenus() {
    }
}

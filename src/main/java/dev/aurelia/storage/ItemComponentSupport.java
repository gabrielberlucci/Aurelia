package dev.aurelia.storage;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Serializes an {@link ItemStack}'s non-default 1.21 data components (the NBT-equivalent of
 * pre-1.21 item NBT: custom data, potion contents, damage, enchantments, modded charge/storage
 * components, ...) into a bounded plain-Java map suitable for JSON responses.
 */
public final class ItemComponentSupport {

    private ItemComponentSupport() {
    }

    /**
     * Returns the item's non-default components as a bounded plain-Java map, or {@code null} when
     * the stack has no non-default components (plain items), is empty, or encoding fails.
     */
    @Nullable
    public static Map<String, Object> nonDefaultComponents(
            @Nullable ItemStack stack,
            @Nullable RegistryAccess registryAccess
    ) {
        if (stack == null || stack.isEmpty() || registryAccess == null) {
            return null;
        }
        try {
            DataComponentPatch patch = stack.getComponentsPatch();
            if (patch == null || patch.isEmpty()) {
                return null;
            }
            Tag saved = stack.save(registryAccess);
            if (!(saved instanceof CompoundTag compound)) {
                return null;
            }
            Tag componentsTag = compound.get("components");
            if (componentsTag == null) {
                return null;
            }
            BlockInspectionSupport.SanitizedResult sanitized = NbtTagSupport.bounded(componentsTag);
            if (!(sanitized.value() instanceof Map<?, ?> rawMap) || rawMap.isEmpty()) {
                return null;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : rawMap.entrySet()) {
                out.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }
}

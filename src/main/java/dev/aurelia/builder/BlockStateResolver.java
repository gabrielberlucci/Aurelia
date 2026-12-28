package dev.aurelia.builder;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;

/**
 * Dist-safe canonical {@code mod:block[k=v,...]} to Minecraft {@link BlockState} resolver.
 * Shared by server placement ({@link BuildBlueprintAction}) and client rendering ({@code GhostPreviewRenderer}).
 */
public final class BlockStateResolver {

    private BlockStateResolver() {
    }

    @Nullable
    public static BlockState resolve(@Nullable String canonicalState) {
        if (canonicalState == null || canonicalState.isBlank()) {
            return null;
        }
        BlockStateTransform.ParsedState parsed;
        try {
            parsed = BlockStateTransform.parse(canonicalState);
        } catch (IllegalArgumentException e) {
            return null;
        }
        ResourceLocation rl = ResourceLocation.tryParse(parsed.blockId());
        if (rl == null || !BuiltInRegistries.BLOCK.containsKey(rl)) {
            return null;
        }
        Block block = BuiltInRegistries.BLOCK.get(rl);
        BlockState state = block.defaultBlockState();
        for (Map.Entry<String, String> entry : parsed.properties().entrySet()) {
            Property<?> prop = block.getStateDefinition().getProperty(entry.getKey());
            if (prop != null) {
                state = applyProperty(state, prop, entry.getValue());
            }
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState applyProperty(BlockState state, Property<T> prop, String rawValue) {
        Optional<T> parsed = prop.getValue(rawValue);
        return parsed.map(v -> state.setValue(prop, v)).orElse(state);
    }
}

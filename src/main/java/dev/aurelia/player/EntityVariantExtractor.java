package dev.aurelia.player;

import net.minecraft.core.Holder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.entity.animal.Fox;
import net.minecraft.world.entity.animal.MushroomCow;
import net.minecraft.world.entity.animal.Panda;
import net.minecraft.world.entity.animal.Parrot;
import net.minecraft.world.entity.animal.Rabbit;
import net.minecraft.world.entity.animal.Sheep;
import net.minecraft.world.entity.animal.TropicalFish;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.frog.Frog;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.animal.horse.Llama;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.DyeColor;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Extracts color and variant metadata for {@code nearby_entities} entries in
 * {@code GET /world/state}. Returns a {@code null} field for entities without that dimension.
 */
public final class EntityVariantExtractor {

    public record VariantInfo(@Nullable String variant, @Nullable String color) {
        public static final VariantInfo NONE = new VariantInfo(null, null);
    }

    private EntityVariantExtractor() {
    }

    public static VariantInfo extract(@Nullable Entity entity) {
        if (entity == null) {
            return VariantInfo.NONE;
        }
        if (entity instanceof Sheep sheep) {
            return new VariantInfo(null, dyeColor(sheep.getColor()));
        }
        if (entity instanceof Shulker shulker) {
            return new VariantInfo(null, shulker.getVariant().map(EntityVariantExtractor::dyeColor).orElse(null));
        }
        if (entity instanceof Wolf wolf) {
            return new VariantInfo(holderId(wolf.getVariant()), dyeColor(wolf.getCollarColor()));
        }
        if (entity instanceof Cat cat) {
            return new VariantInfo(holderId(cat.getVariant()), dyeColor(cat.getCollarColor()));
        }
        if (entity instanceof Frog frog) {
            return new VariantInfo(holderId(frog.getVariant()), null);
        }
        if (entity instanceof Horse horse) {
            return new VariantInfo(enumToken(horse.getVariant()), null);
        }
        if (entity instanceof Llama llama) {
            return new VariantInfo(enumToken(llama.getVariant()), null);
        }
        if (entity instanceof Parrot parrot) {
            return new VariantInfo(enumToken(parrot.getVariant()), null);
        }
        if (entity instanceof Rabbit rabbit) {
            return new VariantInfo(enumToken(rabbit.getVariant()), null);
        }
        if (entity instanceof Axolotl axolotl) {
            return new VariantInfo(enumToken(axolotl.getVariant()), null);
        }
        if (entity instanceof Panda panda) {
            return new VariantInfo(enumToken(panda.getVariant()), null);
        }
        if (entity instanceof Fox fox) {
            return new VariantInfo(enumToken(fox.getVariant()), null);
        }
        if (entity instanceof MushroomCow mooshroom) {
            return new VariantInfo(enumToken(mooshroom.getVariant()), null);
        }
        if (entity instanceof TropicalFish fish) {
            return new VariantInfo(enumToken(fish.getVariant()), dyeColor(fish.getBaseColor()));
        }
        if (entity instanceof Boat boat) {
            return new VariantInfo(enumToken(boat.getVariant()), null);
        }
        return VariantInfo.NONE;
    }

    @Nullable
    private static String holderId(@Nullable Holder<?> holder) {
        if (holder == null) {
            return null;
        }
        return holder.unwrapKey().map(key -> key.location().toString()).orElse(null);
    }

    @Nullable
    private static String dyeColor(@Nullable DyeColor color) {
        return color == null ? null : color.getSerializedName().toLowerCase(Locale.ROOT);
    }

    @Nullable
    private static String enumToken(@Nullable Enum<?> value) {
        return value == null ? null : value.name().toLowerCase(Locale.ROOT);
    }
}

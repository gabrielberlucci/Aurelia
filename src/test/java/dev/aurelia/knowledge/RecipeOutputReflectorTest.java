package dev.aurelia.knowledge;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeOutputReflectorTest {

    private static final class FakeStack {
        final String itemId;

        FakeStack(String itemId) {
            this.itemId = itemId;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof FakeStack stack && stack.itemId.equals(itemId);
        }

        @Override
        public int hashCode() {
            return itemId.hashCode();
        }
    }

    private static final class FakeRegistry {
    }

    private static final class FakeOutputStack {
        private final FakeStack stack;

        FakeOutputStack(FakeStack stack) {
            this.stack = stack;
        }

        public FakeStack itemStack() {
            return stack;
        }
    }

    private static final class FakeOptionalHolder {
        private final FakeStack stack;

        FakeOptionalHolder(FakeStack stack) {
            this.stack = stack;
        }

        public Optional<FakeStack> value() {
            return Optional.ofNullable(stack);
        }
    }

    private static final class SlicingLikeRecipe {
        public List<FakeOutputStack> getResultStacks(FakeRegistry registry) {
            return List.of(new FakeOutputStack(new FakeStack("enderio:zombie_electrode")));
        }
    }

    private static final class OutputAccessorRecipe {
        public FakeStack output() {
            return new FakeStack("enderio:alloy_ingot");
        }

        public FakeStack unrelatedGetter() {
            return new FakeStack("should:not_be_picked");
        }
    }

    private static final class OptionalWrapperRecipe {
        public List<FakeOptionalHolder> outputs() {
            return List.of(new FakeOptionalHolder(new FakeStack("ae2:fluix_crystal")));
        }
    }

    private static final class ThrowingRecipe {
        public List<FakeStack> getResultStacks(FakeRegistry registry) {
            throw new IllegalStateException("boom");
        }

        public FakeStack result() {
            return new FakeStack("ae2:speed_card");
        }
    }

    private static final class WrongRegistryRecipe {
        public List<FakeStack> getResultStacks(String registry) {
            return List.of(new FakeStack("should:not_be_picked"));
        }
    }

    private static final class MekanismLikeRecipe {
        public List<FakeStack> getMainOutputDefinition() {
            return List.of(new FakeStack("mekanism:ingot_steel"));
        }

        public Optional<FakeStack> getMainOutputRaw() {
            return Optional.of(new FakeStack("mekanism:ingot_steel"));
        }

        public Optional<FakeStack> getSecondaryOutputRaw() {
            return Optional.of(new FakeStack("mekanism:dust_steel"));
        }
    }

    private static final class MapOutputRecipe {
        public Map<FakeStack, String> getRecipeOutputs() {
            Map<FakeStack, String> map = new LinkedHashMap<>();
            map.put(new FakeStack("productivebees:honeycomb_iron"), "10%");
            return map;
        }
    }

    private static final class UpgradeTransformRecipe {
        private final FakeStack upgradeInput = new FakeStack("ae2:cell_component_1k");

        public FakeStack getUpgradeItem() {
            return upgradeInput;
        }

        public FakeBlock getUpgradedBlock() {
            return new FakeBlock("ae2:1k_crafting_storage");
        }
    }

    private static final class FakeBlock {
        final String itemId;

        FakeBlock(String itemId) {
            this.itemId = itemId;
        }
    }

    private static final class DisassemblyRecipe {
        public List<FakeStack> getCellDisassemblyItems() {
            return List.of(
                    new FakeStack("ae2:item_cell_housing"),
                    new FakeStack("ae2:cell_component_4k")
            );
        }
    }

    private static final class FieldBackedRecipe {
        @SuppressWarnings("unused")
        private final List<FakeStack> outputs = List.of(new FakeStack("mod:field_output"));
    }

    private static List<String> collectIds(Object recipe, Object registry) {
        return RecipeOutputReflector.collect(recipe, registry, value -> value instanceof FakeStack)
                .stream()
                .map(value -> ((FakeStack) value).itemId)
                .toList();
    }

    @Test
    void collectsStacksFromRegistryResultStacksWrappers() {
        assertEquals(List.of("enderio:zombie_electrode"),
                collectIds(new SlicingLikeRecipe(), new FakeRegistry()));
    }

    @Test
    void collectsFromNoArgOutputAccessorAndIgnoresUnrelatedGetters() {
        assertEquals(List.of("enderio:alloy_ingot"),
                collectIds(new OutputAccessorRecipe(), new FakeRegistry()));
    }

    @Test
    void unwrapsOptionalAndNestedWrappers() {
        assertEquals(List.of("ae2:fluix_crystal"),
                collectIds(new OptionalWrapperRecipe(), new FakeRegistry()));
    }

    @Test
    void fallsBackToNextAccessorWhenOneThrows() {
        assertEquals(List.of("ae2:speed_card"),
                collectIds(new ThrowingRecipe(), new FakeRegistry()));
    }

    @Test
    void skipsMethodsWhoseParameterDoesNotMatchRegistryAccess() {
        List<Object> collected = RecipeOutputReflector.collect(
                new WrongRegistryRecipe(),
                new FakeRegistry(),
                value -> value instanceof FakeStack
        );
        assertTrue(collected.isEmpty());
    }

    @Test
    void collectsMainAndSecondaryMekanismStyleOutputs() {
        assertEquals(List.of("mekanism:ingot_steel", "mekanism:dust_steel"),
                collectIds(new MekanismLikeRecipe(), new FakeRegistry()));
    }

    @Test
    void collectsMapKeysFromRecipeOutputs() {
        assertEquals(List.of("productivebees:honeycomb_iron"),
                collectIds(new MapOutputRecipe(), new FakeRegistry()));
    }

    @Test
    void collectsDisassemblyItemsList() {
        assertEquals(List.of("ae2:item_cell_housing", "ae2:cell_component_4k"),
                collectIds(new DisassemblyRecipe(), new FakeRegistry()));
    }

    @Test
    void upgradedBlockWinsOverUpgradeInputItem() {
        List<Object> collected = RecipeOutputReflector.collect(
                new UpgradeTransformRecipe(),
                new FakeRegistry(),
                value -> value instanceof FakeStack || value instanceof FakeBlock
        );
        List<String> ids = collected.stream()
                .map(value -> value instanceof FakeBlock block
                        ? block.itemId
                        : ((FakeStack) value).itemId)
                .toList();
        assertEquals(List.of("ae2:1k_crafting_storage"), ids);
    }

    @Test
    void fallsBackToDeclaredResultFieldsWhenNoAccessorExists() {
        List<Object> collected = RecipeOutputReflector.collect(
                new FieldBackedRecipe(),
                new FakeRegistry(),
                value -> value instanceof FakeStack
        );
        assertEquals(1, collected.size());
        assertEquals("mod:field_output", ((FakeStack) collected.get(0)).itemId);
    }
}

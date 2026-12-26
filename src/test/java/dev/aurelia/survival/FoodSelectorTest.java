package dev.aurelia.survival;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FoodSelectorTest {

    @Test
    void prioritizesUneatenFoodWhenPreferNewFoodsIsEnabled() {
        FoodSelector selector = new FoodSelector();
        selector.markEaten("minecraft:cooked_beef");

        List<FoodSelector.FoodCandidate> foods = List.of(
                new FoodSelector.FoodCandidate(0, "minecraft:cooked_beef", 8, 12.8f, false, 16, false),
                new FoodSelector.FoodCandidate(1, "minecraft:carrot", 3, 3.6f, false, 8, false)
        );

        Optional<FoodSelector.FoodScore> choice = selector.selectBestFood(foods, 10, 1.0f, true);
        assertTrue(choice.isPresent());
        assertEquals("minecraft:carrot", choice.get().itemId());
        assertFalse(choice.get().alreadyEaten());
    }

    @Test
    void respectsExternalSpiceOfLifeEatenSet() {
        FoodSelector selector = new FoodSelector();
        List<FoodSelector.FoodCandidate> foods = List.of(
                new FoodSelector.FoodCandidate(0, "minecraft:cooked_beef", 8, 12.8f, false, 8, false),
                new FoodSelector.FoodCandidate(1, "minecraft:bread", 5, 6.0f, false, 8, false),
                new FoodSelector.FoodCandidate(2, "minecraft:apple", 4, 2.4f, false, 8, false)
        );

        Optional<FoodSelector.FoodScore> choice = selector.selectBestFood(
                foods, 12, 1.0f, true, Set.of("minecraft:cooked_beef", "minecraft:bread"), false
        );
        assertTrue(choice.isPresent());
        assertEquals("minecraft:apple", choice.get().itemId());
        assertFalse(choice.get().alreadyEaten());
    }

    @Test
    void fallsBackToHighestNutritionAndSaturationWhenAllEatenOrPreferenceOff() {
        FoodSelector selector = new FoodSelector();
        selector.markEaten("minecraft:cooked_beef");
        selector.markEaten("minecraft:carrot");

        List<FoodSelector.FoodCandidate> foods = List.of(
                new FoodSelector.FoodCandidate(0, "minecraft:carrot", 3, 3.6f, false, 10, false),
                new FoodSelector.FoodCandidate(1, "minecraft:cooked_beef", 8, 12.8f, false, 10, false)
        );

        Optional<FoodSelector.FoodScore> allEatenChoice = selector.selectBestFood(foods, 10, 0.6f, true);
        assertTrue(allEatenChoice.isPresent());
        assertEquals("minecraft:cooked_beef", allEatenChoice.get().itemId());
        assertTrue(allEatenChoice.get().alreadyEaten());

        FoodSelector fresh = new FoodSelector();
        Optional<FoodSelector.FoodScore> noPrefChoice = fresh.selectBestFood(foods, 10, 1.0f, false);
        assertTrue(noPrefChoice.isPresent());
        assertEquals("minecraft:cooked_beef", noPrefChoice.get().itemId());
    }

    @Test
    void skipsRareFoodsUnlessAllowedAndHonorsFullHunger() {
        FoodSelector selector = new FoodSelector();
        List<FoodSelector.FoodCandidate> foods = List.of(
                new FoodSelector.FoodCandidate(0, "minecraft:enchanted_golden_apple", 4, 9.6f, true, 1, true),
                new FoodSelector.FoodCandidate(1, "minecraft:bread", 5, 6.0f, false, 4, false)
        );

        Optional<FoodSelector.FoodScore> safe = selector.selectBestFood(foods, 10, 0.5f, true, Set.of(), false);
        assertTrue(safe.isPresent());
        assertEquals("minecraft:bread", safe.get().itemId());

        Optional<FoodSelector.FoodScore> allowedRare = selector.selectBestFood(foods, 20, 0.5f, true, Set.of(), true);
        assertTrue(allowedRare.isPresent());
        assertEquals("minecraft:enchanted_golden_apple", allowedRare.get().itemId());

        Optional<FoodSelector.FoodScore> fullNoAlwaysEat = selector.selectBestFood(
                List.of(new FoodSelector.FoodCandidate(0, "minecraft:bread", 5, 6.0f, false, 4, false)),
                20, 1.0f, true
        );
        assertTrue(fullNoAlwaysEat.isEmpty());
    }
}

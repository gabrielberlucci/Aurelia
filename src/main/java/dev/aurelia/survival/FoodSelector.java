package dev.aurelia.survival;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java food scoring engine supporting nutrition/saturation ranking and Spice of Life
 * uneaten-food prioritization. Contains zero Minecraft class references so it can be unit-tested offline.
 */
public final class FoodSelector {

    private static final double UNEVEN_FOOD_VARIETY_BONUS = 100.0;
    private static final double NUTRITION_WEIGHT = 2.0;
    private static final double SATURATION_WEIGHT = 1.5;
    private static final double URGENT_HEAL_SATURATION_BONUS = 1.2;
    private static final double OVERSHOOT_PENALTY_PER_POINT = 0.25;
    private static final double LOW_HEALTH_THRESHOLD = 0.75;

    private final Set<String> eatenFoods = new LinkedHashSet<>();

    /**
     * Records a food item ID as eaten in Aurelia's internal variety tracker.
     */
    public synchronized void markEaten(String itemId) {
        String normalized = normalizeId(itemId);
        if (!normalized.isEmpty()) {
            eatenFoods.add(normalized);
        }
    }

    /**
     * Returns whether the given food item ID has been eaten according to Aurelia's internal tracker.
     */
    public synchronized boolean hasEaten(String itemId) {
        return eatenFoods.contains(normalizeId(itemId));
    }

    /**
     * Returns an immutable snapshot of internally tracked eaten food item IDs.
     */
    public synchronized Set<String> eatenFoods() {
        return Set.copyOf(eatenFoods);
    }

    /**
     * Returns the count of distinct food item IDs tracked internally.
     */
    public synchronized int eatenCount() {
        return eatenFoods.size();
    }

    /**
     * Clears Aurelia's internal eaten-food tracker.
     */
    public synchronized void clearEaten() {
        eatenFoods.clear();
    }

    /**
     * Selects the highest-scoring edible candidate from {@code candidates}.
     *
     * <p>When {@code preferNewFoods} is {@code true}, any candidate absent from both the internal
     * tracker and {@code externalEatenFoods} (e.g., Spice of Life data read via optional reflection)
     * receives a large variety bonus so previously uneaten foods are consumed first.
     */
    public Optional<FoodScore> selectBestFood(
            List<FoodCandidate> candidates,
            int foodLevel,
            float healthRatio,
            boolean preferNewFoods,
            Set<String> externalEatenFoods,
            boolean allowRareItems
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }
        Set<String> internalSnapshot = eatenFoods();
        Set<String> externalNormalized = normalizeSet(externalEatenFoods);
        int hungerMissing = Math.max(0, 20 - foodLevel);
        boolean urgentHeal = healthRatio < LOW_HEALTH_THRESHOLD;

        return candidates.stream()
                .filter(Objects::nonNull)
                .filter(c -> c.count() > 0)
                .filter(c -> allowRareItems || !c.isRare())
                .filter(c -> c.nutrition() > 0 || c.canAlwaysEat())
                .filter(c -> foodLevel < 20 || c.canAlwaysEat())
                .map(c -> scoreCandidate(c, hungerMissing, urgentHeal, preferNewFoods, internalSnapshot, externalNormalized))
                .max(Comparator
                        .comparingDouble(FoodScore::score)
                        .thenComparingInt(FoodScore::nutrition)
                        .thenComparingDouble(FoodScore::saturation)
                        .thenComparing(Comparator.comparingInt(FoodScore::slot).reversed()));
    }

    /**
     * Convenience overload without external Spice of Life history or rare-item allowance.
     */
    public Optional<FoodScore> selectBestFood(
            List<FoodCandidate> candidates,
            int foodLevel,
            float healthRatio,
            boolean preferNewFoods
    ) {
        return selectBestFood(candidates, foodLevel, healthRatio, preferNewFoods, Set.of(), false);
    }

    private static FoodScore scoreCandidate(
            FoodCandidate candidate,
            int hungerMissing,
            boolean urgentHeal,
            boolean preferNewFoods,
            Set<String> internalEaten,
            Set<String> externalEaten
    ) {
        String id = normalizeId(candidate.itemId());
        boolean alreadyEaten = internalEaten.contains(id) || externalEaten.contains(id);

        float saturationGain = Math.max(0.0f, candidate.saturation());
        double score = candidate.nutrition() * NUTRITION_WEIGHT + saturationGain * SATURATION_WEIGHT;

        if (urgentHeal) {
            score += saturationGain * URGENT_HEAL_SATURATION_BONUS;
            if ("minecraft:enchanted_golden_apple".equals(id)) {
                score += 150.0;
            } else if ("minecraft:golden_apple".equals(id)) {
                score += 120.0;
            }
        }
        if (hungerMissing > 0 && candidate.nutrition() > hungerMissing) {
            score -= (candidate.nutrition() - hungerMissing) * OVERSHOOT_PENALTY_PER_POINT;
        }
        if (preferNewFoods && !alreadyEaten && candidate.nutrition() > 0) {
            score += UNEVEN_FOOD_VARIETY_BONUS;
        }

        return new FoodScore(candidate.slot(), id, score, alreadyEaten, candidate.nutrition(), saturationGain);
    }

    private static Set<String> normalizeSet(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>(raw.size());
        for (String item : raw) {
            String normalized = normalizeId(item);
            if (!normalized.isEmpty()) {
                out.add(normalized);
            }
        }
        return out;
    }

    private static String normalizeId(String itemId) {
        return itemId == null ? "" : itemId.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * @param saturation Minecraft 1.21.1 {@code FoodProperties#saturation()} effective saturation gain
     */
    public record FoodCandidate(
            int slot,
            String itemId,
            int nutrition,
            float saturation,
            boolean canAlwaysEat,
            int count,
            boolean isRare
    ) {
    }

    public record FoodScore(
            int slot,
            String itemId,
            double score,
            boolean alreadyEaten,
            int nutrition,
            float saturation
    ) {
    }
}

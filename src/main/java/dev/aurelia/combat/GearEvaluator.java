package dev.aurelia.combat;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure-Java combat gear evaluator ranking weapons, ranged gear, shields, and armor strictly from
 * real attribute modifiers ({@code ItemAttributeModifiers} + modded/Apothic attributes) and
 * enchantments — never hardcoded to vanilla item tiers.
 */
public final class GearEvaluator {

    public static final double BASE_ATTACK_DAMAGE = 1.0;
    public static final double BASE_ATTACK_SPEED = 4.0;
    private static final double DEFAULT_CRIT_DAMAGE_MULTIPLIER = 1.5;

    private GearEvaluator() {
    }

    /**
     * Computes an effective attribute value matching Minecraft's modifier pipeline:
     * {@code (base + sum(ADD_VALUE)) * (1 + sum(ADD_MULTIPLIED_BASE)) * prod(1 + ADD_MULTIPLIED_TOTAL)}.
     */
    public static double computeEffectiveAttribute(
            double baseValue,
            List<ModifierEntry> modifiers,
            String attributeSuffix
    ) {
        double addValue = 0.0;
        double addMultBase = 0.0;
        double multTotal = 1.0;

        if (modifiers != null) {
            String suffix = normalizeSuffix(attributeSuffix);
            for (ModifierEntry mod : modifiers) {
                if (mod == null || !matchesAttribute(mod.attributeId(), suffix)) {
                    continue;
                }
                switch (mod.operation()) {
                    case ADD_VALUE -> addValue += mod.amount();
                    case ADD_MULTIPLIED_BASE -> addMultBase += mod.amount();
                    case ADD_MULTIPLIED_TOTAL -> multTotal *= (1.0 + mod.amount());
                }
            }
        }
        return (baseValue + addValue) * (1.0 + addMultBase) * multTotal;
    }

    /**
     * Scores a melee weapon candidate using real attack damage, attack speed (DPS),
     * modded/Apothic combat attributes, and combat enchantments.
     */
    public static double scoreMeleeWeapon(ItemGearProfile item, TargetType target) {
        if (item == null || item.isBroken()) {
            return -1.0;
        }
        List<ModifierEntry> mods = item.modifiers() != null ? item.modifiers() : List.of();
        double damage = Math.max(0.5, computeEffectiveAttribute(BASE_ATTACK_DAMAGE, mods, "attack_damage"));
        double attackSpeed = Math.max(0.2, computeEffectiveAttribute(BASE_ATTACK_SPEED, mods, "attack_speed"));

        // Flat enchantment damage bonuses matching vanilla 1.21.1 formulas
        double bonusFlat = 0.0;
        int sharpness = enchantLevel(item, "sharpness");
        if (sharpness > 0) {
            bonusFlat += 0.5 * sharpness + 0.5;
        }
        int smite = enchantLevel(item, "smite");
        if (smite > 0) {
            bonusFlat += (target == TargetType.UNDEAD) ? 2.5 * smite : 0.4 * smite;
        }
        int bane = enchantLevel(item, "bane_of_arthropods");
        if (bane > 0) {
            bonusFlat += (target == TargetType.ARTHROPOD) ? 2.5 * bane : 0.3 * bane;
        }

        double dps = (damage + bonusFlat) * attackSpeed;

        // Modded / Apothic Attributes bonuses (crit, armor pierce, life steal, current HP damage, reach)
        double critChance = clamp(computeEffectiveAttribute(0.0, mods, "crit_chance"), 0.0, 1.0);
        double critDamage = Math.max(1.0, computeEffectiveAttribute(DEFAULT_CRIT_DAMAGE_MULTIPLIER, mods, "crit_damage"));
        if (critChance > 0.0) {
            dps *= (1.0 + critChance * (critDamage - 1.0));
        }

        double armorPierce = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "armor_pierce"));
        double armorShred = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "armor_shred"));
        double currentHpDmg = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "current_hp_damage"));
        double lifeSteal = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "life_steal"));
        double overheal = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "overheal"));
        double fireDmg = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "fire_damage"));
        double coldDmg = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "cold_damage"));
        double magicDmg = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "magic_damage"));
        double reachBonus = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "attack_range")
                + computeEffectiveAttribute(0.0, mods, "entity_interaction_range"));

        double utility = armorPierce * 0.35
                + armorShred * 3.0
                + currentHpDmg * 25.0
                + lifeSteal * 15.0
                + overheal * 10.0
                + (fireDmg + coldDmg + magicDmg) * 0.8
                + reachBonus * 1.5;

        // Secondary melee enchantments
        utility += enchantLevel(item, "fire_aspect") * 1.5;
        utility += enchantLevel(item, "knockback") * 0.6;
        utility += enchantLevel(item, "sweeping_edge") * 0.8;
        utility += enchantLevel(item, "unbreaking") * 0.15;
        utility += enchantLevel(item, "mending") > 0 ? 0.4 : 0.0;

        // Prefer dedicated melee tools/weapons slightly when DPS ties with a bare item
        if (item.isMeleeCandidate()) {
            utility += 0.25;
        }
        return dps + utility;
    }

    /**
     * Scores a ranged weapon candidate (bow, crossbow, or modded ranged weapon with real modifiers).
     */
    public static double scoreRangedWeapon(ItemGearProfile item) {
        if (item == null || item.isBroken() || !item.isRangedCandidate()) {
            return -1.0;
        }
        List<ModifierEntry> mods = item.modifiers() != null ? item.modifiers() : List.of();
        double score = 6.0;
        score += enchantLevel(item, "power") * 1.8;
        score += enchantLevel(item, "flame") > 0 ? 2.5 : 0.0;
        score += enchantLevel(item, "punch") * 0.8;
        score += enchantLevel(item, "quick_charge") * 2.0;
        score += enchantLevel(item, "piercing") * 1.2;
        score += enchantLevel(item, "multishot") > 0 ? 3.5 : 0.0;
        score += enchantLevel(item, "infinity") > 0 ? 2.5 : 0.0;
        score += enchantLevel(item, "unbreaking") * 0.15;
        score += enchantLevel(item, "mending") > 0 ? 0.4 : 0.0;

        // Modded / Apothic ranged attributes
        double arrowDamage = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "arrow_damage"));
        double arrowVelocity = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "arrow_velocity"));
        double drawSpeed = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "draw_speed"));
        double critChance = clamp(computeEffectiveAttribute(0.0, mods, "crit_chance"), 0.0, 1.0);
        double critDamage = Math.max(1.0, computeEffectiveAttribute(DEFAULT_CRIT_DAMAGE_MULTIPLIER, mods, "crit_damage"));

        score += arrowDamage * 10.0 + arrowVelocity * 6.0 + drawSpeed * 8.0;
        if (critChance > 0.0) {
            score *= (1.0 + critChance * (critDamage - 1.0));
        }
        return score;
    }

    /**
     * Scores an armor piece for a given equipment slot using real armor, toughness, knockback
     * resistance, modded/Apothic survival attributes, and defensive enchantments.
     */
    public static double scoreArmor(ItemGearProfile item, GearSlot targetSlot) {
        if (item == null || item.isBroken()) {
            return -1.0;
        }
        if (targetSlot != GearSlot.ANY && item.preferredSlot() != targetSlot) {
            return -1.0;
        }
        List<ModifierEntry> mods = item.modifiers() != null ? item.modifiers() : List.of();
        double armor = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "armor"));
        double toughness = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "armor_toughness"));
        double knockbackRes = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "knockback_resistance"));
        double maxHealth = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "max_health"));
        double dodgeChance = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "dodge_chance"));
        double moveSpeed = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "movement_speed"));
        double healingReceived = Math.max(0.0, computeEffectiveAttribute(0.0, mods, "healing_received"));

        double score = armor * 4.0
                + toughness * 3.0
                + knockbackRes * 12.0
                + maxHealth * 2.0
                + dodgeChance * 18.0
                + moveSpeed * 10.0
                + healingReceived * 8.0;

        // Defensive enchantments
        score += enchantLevel(item, "protection") * 3.0;
        score += enchantLevel(item, "fire_protection") * 1.2;
        score += enchantLevel(item, "blast_protection") * 1.2;
        score += enchantLevel(item, "projectile_protection") * 1.2;
        score += enchantLevel(item, "thorns") * 0.9;
        score += enchantLevel(item, "unbreaking") * 0.2;
        score += enchantLevel(item, "mending") > 0 ? 0.5 : 0.0;
        if (targetSlot == GearSlot.FEET || item.preferredSlot() == GearSlot.FEET) {
            score += enchantLevel(item, "feather_falling") * 0.8;
            score += enchantLevel(item, "depth_strider") * 0.3;
            score += enchantLevel(item, "soul_speed") * 0.3;
        }
        if (targetSlot == GearSlot.HEAD || item.preferredSlot() == GearSlot.HEAD) {
            score += enchantLevel(item, "respiration") * 0.4;
        }
        if (targetSlot == GearSlot.LEGS || item.preferredSlot() == GearSlot.LEGS) {
            score += enchantLevel(item, "swift_sneak") * 0.3;
        }
        return score;
    }

    /**
     * Scores a shield candidate for offhand blocking.
     */
    public static double scoreShield(ItemGearProfile item) {
        if (item == null || item.isBroken() || !item.isShield()) {
            return -1.0;
        }
        double score = 10.0;
        score += enchantLevel(item, "unbreaking") * 1.0;
        score += enchantLevel(item, "mending") > 0 ? 2.0 : 0.0;
        if (item.remainingDurability() > 0) {
            score += Math.min(5.0, item.remainingDurability() / 100.0);
        }
        return score;
    }

    public static Optional<GearChoice> selectBestMelee(List<ItemGearProfile> items, TargetType target) {
        if (items == null || items.isEmpty()) {
            return Optional.empty();
        }
        return items.stream()
                .filter(Objects::nonNull)
                .filter(i -> !i.isBroken() && (i.isMeleeCandidate() || hasPositiveAttackModifier(i)))
                .map(i -> new GearChoice(i, scoreMeleeWeapon(i, target)))
                .filter(c -> c.score() > 0.0)
                .max(Comparator
                        .comparingDouble(GearChoice::score)
                        .thenComparingInt(c -> c.item().remainingDurability())
                        .thenComparing(Comparator.comparingInt((GearChoice c) -> c.item().inventorySlot()).reversed()));
    }

    public static Optional<GearChoice> selectBestRanged(List<ItemGearProfile> items) {
        if (items == null || items.isEmpty()) {
            return Optional.empty();
        }
        return items.stream()
                .filter(Objects::nonNull)
                .filter(i -> !i.isBroken() && i.isRangedCandidate())
                .map(i -> new GearChoice(i, scoreRangedWeapon(i)))
                .filter(c -> c.score() > 0.0)
                .max(Comparator
                        .comparingDouble(GearChoice::score)
                        .thenComparingInt(c -> c.item().remainingDurability())
                        .thenComparing(Comparator.comparingInt((GearChoice c) -> c.item().inventorySlot()).reversed()));
    }

    public static Optional<GearChoice> selectBestArmor(List<ItemGearProfile> items, GearSlot slot) {
        if (items == null || items.isEmpty()) {
            return Optional.empty();
        }
        return items.stream()
                .filter(Objects::nonNull)
                .filter(i -> !i.isBroken() && i.preferredSlot() == slot)
                .map(i -> new GearChoice(i, scoreArmor(i, slot)))
                .filter(c -> c.score() > 0.0)
                .max(Comparator
                        .comparingDouble(GearChoice::score)
                        .thenComparingInt(c -> c.item().remainingDurability())
                        .thenComparing(Comparator.comparingInt((GearChoice c) -> c.item().inventorySlot()).reversed()));
    }

    public static Optional<GearChoice> selectBestShield(List<ItemGearProfile> items) {
        if (items == null || items.isEmpty()) {
            return Optional.empty();
        }
        return items.stream()
                .filter(Objects::nonNull)
                .filter(i -> !i.isBroken() && i.isShield())
                .map(i -> new GearChoice(i, scoreShield(i)))
                .filter(c -> c.score() > 0.0)
                .max(Comparator
                        .comparingDouble(GearChoice::score)
                        .thenComparingInt(c -> c.item().remainingDurability()));
    }

    private static boolean hasPositiveAttackModifier(ItemGearProfile item) {
        if (item.modifiers() == null) {
            return false;
        }
        for (ModifierEntry mod : item.modifiers()) {
            if (mod != null && matchesAttribute(mod.attributeId(), "attack_damage") && mod.amount() > 0.0) {
                return true;
            }
        }
        return false;
    }

    private static int enchantLevel(ItemGearProfile item, String suffix) {
        Map<String, Integer> enchants = item.enchantments();
        if (enchants == null || enchants.isEmpty()) {
            return 0;
        }
        String target = normalizeSuffix(suffix);
        int best = 0;
        for (var entry : enchants.entrySet()) {
            if (matchesAttribute(entry.getKey(), target) && entry.getValue() != null) {
                best = Math.max(best, entry.getValue());
            }
        }
        return best;
    }

    private static boolean matchesAttribute(String fullId, String suffix) {
        if (fullId == null || fullId.isBlank()) {
            return false;
        }
        String lower = fullId.trim().toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        String path = colon >= 0 ? lower.substring(colon + 1) : lower;
        if (path.startsWith("generic.")) {
            path = path.substring("generic.".length());
        } else if (path.startsWith("player.")) {
            path = path.substring("player.".length());
        }
        return path.equals(suffix) || path.endsWith("." + suffix);
    }

    private static String normalizeSuffix(String id) {
        String lower = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        String path = colon >= 0 ? lower.substring(colon + 1) : lower;
        if (path.startsWith("generic.")) {
            path = path.substring("generic.".length());
        } else if (path.startsWith("player.")) {
            path = path.substring("player.".length());
        }
        return path;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    public enum Operation {
        ADD_VALUE,
        ADD_MULTIPLIED_BASE,
        ADD_MULTIPLIED_TOTAL
    }

    public enum GearSlot {
        MAINHAND,
        OFFHAND,
        HEAD,
        CHEST,
        LEGS,
        FEET,
        BODY,
        ANY
    }

    public enum TargetType {
        GENERIC,
        UNDEAD,
        ARTHROPOD
    }

    public record ModifierEntry(String attributeId, double amount, Operation operation) {
    }

    public record ItemGearProfile(
            int inventorySlot,
            String itemId,
            String rarity,
            GearSlot preferredSlot,
            boolean isMeleeCandidate,
            boolean isRangedCandidate,
            boolean isShield,
            boolean isTotem,
            boolean isBroken,
            int remainingDurability,
            int maxDurability,
            List<ModifierEntry> modifiers,
            Map<String, Integer> enchantments
    ) {
    }

    public record GearChoice(ItemGearProfile item, double score) {
    }
}

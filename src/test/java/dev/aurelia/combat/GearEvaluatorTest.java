package dev.aurelia.combat;

import dev.aurelia.combat.GearEvaluator.GearSlot;
import dev.aurelia.combat.GearEvaluator.ItemGearProfile;
import dev.aurelia.combat.GearEvaluator.ModifierEntry;
import dev.aurelia.combat.GearEvaluator.Operation;
import dev.aurelia.combat.GearEvaluator.TargetType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GearEvaluatorTest {

    @Test
    void selectsHigherDpsWeaponFromRealAttributesNotItemName() {
        // Pretend wooden sword has modded high-damage attribute modifiers
        ItemGearProfile mythicWoodenSword = new ItemGearProfile(
                0, "minecraft:wooden_sword", "epic", GearSlot.MAINHAND,
                true, false, false, false, false, 59, 59,
                List.of(
                        new ModifierEntry("minecraft:generic.attack_damage", 11.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.attack_speed", -2.2, Operation.ADD_VALUE)
                ),
                Map.of()
        );
        ItemGearProfile plainDiamondSword = new ItemGearProfile(
                1, "minecraft:diamond_sword", "common", GearSlot.MAINHAND,
                true, false, false, false, false, 1561, 1561,
                List.of(
                        new ModifierEntry("minecraft:generic.attack_damage", 6.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.attack_speed", -2.4, Operation.ADD_VALUE)
                ),
                Map.of()
        );

        Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestMelee(
                List.of(plainDiamondSword, mythicWoodenSword), TargetType.GENERIC
        );
        assertTrue(best.isPresent());
        assertEquals(0, best.get().item().inventorySlot());
    }

    @Test
    void scoresApothicAttributesAndUndeadEnchantments() {
        ItemGearProfile plainBlade = new ItemGearProfile(
                0, "mod:blade_a", "rare", GearSlot.MAINHAND,
                true, false, false, false, false, 500, 500,
                List.of(
                        new ModifierEntry("minecraft:generic.attack_damage", 6.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.attack_speed", -2.4, Operation.ADD_VALUE)
                ),
                Map.of()
        );
        ItemGearProfile apothicBlade = new ItemGearProfile(
                1, "mod:blade_b", "epic", GearSlot.MAINHAND,
                true, false, false, false, false, 500, 500,
                List.of(
                        new ModifierEntry("minecraft:generic.attack_damage", 6.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.attack_speed", -2.4, Operation.ADD_VALUE),
                        new ModifierEntry("apothic_attributes:crit_chance", 0.5, Operation.ADD_VALUE),
                        new ModifierEntry("apothic_attributes:crit_damage", 0.75, Operation.ADD_VALUE),
                        new ModifierEntry("apothic_attributes:armor_pierce", 4.0, Operation.ADD_VALUE),
                        new ModifierEntry("apothic_attributes:life_steal", 0.15, Operation.ADD_VALUE)
                ),
                Map.of("minecraft:smite", 5)
        );

        double baseScore = GearEvaluator.scoreMeleeWeapon(plainBlade, TargetType.UNDEAD);
        double apothicScore = GearEvaluator.scoreMeleeWeapon(apothicBlade, TargetType.UNDEAD);
        assertTrue(apothicScore > baseScore + 20.0,
                "Expected Apothic + Smite blade score (" + apothicScore + ") to vastly exceed plain blade (" + baseScore + ")");
    }

    @Test
    void scoresArmorFromProtectionToughnessAndModdedStats() {
        ItemGearProfile ironChest = new ItemGearProfile(
                0, "minecraft:iron_chestplate", "common", GearSlot.CHEST,
                false, false, false, false, false, 240, 240,
                List.of(new ModifierEntry("minecraft:generic.armor", 6.0, Operation.ADD_VALUE)),
                Map.of("minecraft:protection", 4)
        );
        ItemGearProfile plainDiamondChest = new ItemGearProfile(
                1, "minecraft:diamond_chestplate", "common", GearSlot.CHEST,
                false, false, false, false, false, 528, 528,
                List.of(
                        new ModifierEntry("minecraft:generic.armor", 8.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.armor_toughness", 2.0, Operation.ADD_VALUE)
                ),
                Map.of()
        );
        ItemGearProfile brokenNetherite = new ItemGearProfile(
                2, "minecraft:netherite_chestplate", "epic", GearSlot.CHEST,
                false, false, false, false, true, 0, 592,
                List.of(
                        new ModifierEntry("minecraft:generic.armor", 8.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.armor_toughness", 3.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.knockback_resistance", 0.1, Operation.ADD_VALUE)
                ),
                Map.of("minecraft:protection", 4)
        );

        // Prot IV iron (6*4 + 4*3 = 36) beats unenchanted diamond (8*4 + 2*3 = 38? Wait: 38 > 36!)
        // Check exact math and also verify broken items are skipped
        Optional<GearEvaluator.GearChoice> best = GearEvaluator.selectBestArmor(
                List.of(ironChest, plainDiamondChest, brokenNetherite), GearSlot.CHEST
        );
        assertTrue(best.isPresent());
        assertEquals("minecraft:diamond_chestplate", best.get().item().itemId());
        assertTrue(GearEvaluator.scoreArmor(brokenNetherite, GearSlot.CHEST) < 0.0);
    }

    @Test
    void computesAttributePipelineOperationsCorrectly() {
        double value = GearEvaluator.computeEffectiveAttribute(
                10.0,
                List.of(
                        new ModifierEntry("minecraft:generic.attack_damage", 5.0, Operation.ADD_VALUE),
                        new ModifierEntry("minecraft:generic.attack_damage", 0.2, Operation.ADD_MULTIPLIED_BASE),
                        new ModifierEntry("minecraft:generic.attack_damage", 0.5, Operation.ADD_MULTIPLIED_TOTAL)
                ),
                "attack_damage"
        );
        // (10 + 5) * (1 + 0.2) * (1 + 0.5) = 15 * 1.2 * 1.5 = 27.0
        assertEquals(27.0, value, 1e-9);
    }
}

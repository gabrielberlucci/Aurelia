package dev.aurelia.adapter.magic;

import dev.aurelia.provider.SpellProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MagicAdapterSupportTest {

    private static List<SpellProvider.SpellInfo> sampleSpells() {
        return List.of(
                new SpellProvider.SpellInfo("irons_spellbooks:heal", "Heal", "heal", 30, 0, true, "irons_spellbooks"),
                new SpellProvider.SpellInfo("irons_spellbooks:oakskin", "Oakskin", "buff", 25, 0, true, "irons_spellbooks"),
                new SpellProvider.SpellInfo("irons_spellbooks:fire_nova", "Fire Nova", "aoe", 40, 0, true, "irons_spellbooks"),
                new SpellProvider.SpellInfo("irons_spellbooks:icicle", "Icicle", "ranged", 15, 0, true, "irons_spellbooks"),
                new SpellProvider.SpellInfo("irons_spellbooks:sunbeam", "Sunbeam", "ranged", 35, 0, true, "irons_spellbooks"),
                new SpellProvider.SpellInfo("irons_spellbooks:flaming_strike", "Flaming Strike", "melee", 20, 0, true, "irons_spellbooks")
        );
    }

    @Test
    void classifiesSpellCategoriesFromIdsAndGlyphs() {
        assertEquals("heal", MagicAdapterSupport.classifySpellCategory("irons_spellbooks:greater_heal", null, null));
        assertEquals("buff", MagicAdapterSupport.classifySpellCategory("irons_spellbooks:oakskin", null, null));
        assertEquals("aoe", MagicAdapterSupport.classifySpellCategory("ars_nouveau:slot_1", null, List.of("ars_nouveau:glyph_explosion")));
        assertEquals("melee", MagicAdapterSupport.classifySpellCategory("irons_spellbooks:blood_slash", null, null));
        assertEquals("ranged", MagicAdapterSupport.classifySpellCategory("irons_spellbooks:fireball", null, null));
        assertEquals("utility", MagicAdapterSupport.classifySpellCategory("ars_nouveau:light_craft", null, List.of("ars_nouveau:glyph_light")));
    }

    @Test
    void selectsCombatSpellByPriorityThresholdDistanceAndUndeadAffinity() {
        List<SpellProvider.SpellInfo> spells = sampleSpells();

        // 1. Emergency heal ignores minManaRatio
        SpellProvider.CombatSpellContext critical = new SpellProvider.CombatSpellContext(0.30f, 1.0f, 6.0, false, 1, "minecraft:zombie");
        assertEquals(Optional.of("irons_spellbooks:heal"), MagicAdapterSupport.selectCombatSpell(spells, 0.05, 0.25, critical));

        // 2. Non-emergency blocked when below minManaRatio
        SpellProvider.CombatSpellContext healthy = new SpellProvider.CombatSpellContext(1.0f, 1.0f, 10.0, false, 1, "minecraft:skeleton");
        assertTrue(MagicAdapterSupport.selectCombatSpell(spells, 0.10, 0.20, healthy).isEmpty());

        // 3. Buff when health <= 0.65 and mana >= minManaRatio
        SpellProvider.CombatSpellContext hurt = new SpellProvider.CombatSpellContext(0.60f, 1.0f, 8.0, false, 1, "minecraft:zombie");
        assertEquals(Optional.of("irons_spellbooks:oakskin"), MagicAdapterSupport.selectCombatSpell(spells, 0.50, 0.20, hurt));

        // 4. AoE when multiple hostiles within 12 blocks
        SpellProvider.CombatSpellContext crowd = new SpellProvider.CombatSpellContext(0.95f, 1.0f, 7.0, false, 3, "minecraft:zombie");
        assertEquals(Optional.of("irons_spellbooks:fire_nova"), MagicAdapterSupport.selectCombatSpell(spells, 0.80, 0.20, crowd));

        // 5. Melee when close (<= 4.5 blocks)
        SpellProvider.CombatSpellContext close = new SpellProvider.CombatSpellContext(0.95f, 1.0f, 3.0, false, 1, "minecraft:creeper");
        assertEquals(Optional.of("irons_spellbooks:flaming_strike"), MagicAdapterSupport.selectCombatSpell(spells, 0.80, 0.20, close));

        // 6. Ranged with holy tie-breaking against undead
        SpellProvider.CombatSpellContext undead = new SpellProvider.CombatSpellContext(0.95f, 1.0f, 10.0, true, 1, "minecraft:zombie");
        assertEquals(Optional.of("irons_spellbooks:sunbeam"), MagicAdapterSupport.selectCombatSpell(spells, 0.80, 0.20, undead));
    }

    @Test
    void validatesArsNouveauGlyphRecipesStrictly() {
        Map<String, MagicAdapterSupport.GlyphMeta> catalog = Map.of(
                "ars_nouveau:glyph_projectile", new MagicAdapterSupport.GlyphMeta("ars_nouveau:glyph_projectile", "form", 1),
                "ars_nouveau:glyph_harm", new MagicAdapterSupport.GlyphMeta("ars_nouveau:glyph_harm", "effect", 1),
                "ars_nouveau:glyph_flare", new MagicAdapterSupport.GlyphMeta("ars_nouveau:glyph_flare", "effect", 2),
                "ars_nouveau:glyph_amplify", new MagicAdapterSupport.GlyphMeta("ars_nouveau:glyph_amplify", "augment", 1)
        );
        Set<String> unlocked = Set.of(
                "ars_nouveau:glyph_projectile",
                "ars_nouveau:glyph_harm",
                "ars_nouveau:glyph_flare"
        );

        MagicAdapterSupport.RecipeValidationResult ok = MagicAdapterSupport.validateGlyphRecipe(
                List.of("glyph_projectile", "glyph_harm"), unlocked, catalog, 1, 10
        );
        assertTrue(ok.valid());
        assertEquals(List.of("ars_nouveau:glyph_projectile", "ars_nouveau:glyph_harm"), ok.normalizedGlyphs());

        assertEquals("empty_recipe",
                MagicAdapterSupport.validateGlyphRecipe(List.of(), unlocked, catalog, 1, 10).code());
        assertEquals("missing_form",
                MagicAdapterSupport.validateGlyphRecipe(List.of("glyph_harm"), unlocked, catalog, 1, 10).code());
        assertEquals("glyph_locked",
                MagicAdapterSupport.validateGlyphRecipe(List.of("glyph_projectile", "glyph_amplify"), unlocked, catalog, 1, 10).code());
        assertEquals("glyph_tier_too_high",
                MagicAdapterSupport.validateGlyphRecipe(List.of("glyph_projectile", "glyph_flare"), unlocked, catalog, 1, 10).code());
        assertFalse(MagicAdapterSupport.validateGlyphRecipe(List.of("glyph_projectile", "unknown"), unlocked, catalog, 3, 10).valid());
    }
}

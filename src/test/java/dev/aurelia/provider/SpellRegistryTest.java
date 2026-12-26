package dev.aurelia.provider;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpellRegistryTest {

    @Test
    void returnsNoSpellProviderWhenEmpty() {
        SpellRegistry registry = new SpellRegistry();
        assertTrue(registry.isEmpty());
        assertTrue(registry.listAllSpellsOfflineForTest(null).isEmpty());
        assertTrue(registry.tryCastCombatSpellOfflineForTest(
                new SpellProvider.CombatSpellContext(1.0f, 1.0f, 4.0, false, 1, "minecraft:zombie")
        ).isEmpty());

        SpellProvider.SpellCastResult res = registry.castSpellOfflineForTest("firebolt", null);
        assertFalse(res.ok());
        assertEquals("no_spell_provider", res.code());
    }

    @Test
    void ordersByDescendingPriorityAndIsolatesProviderExceptions() {
        SpellRegistry registry = new SpellRegistry();
        registry.registerOfflineForTest(
                "broken_mod",
                100,
                1.0,
                () -> { throw new RuntimeException("boom list"); },
                id -> { throw new RuntimeException("boom cast"); },
                () -> { throw new RuntimeException("boom combat"); }
        );
        registry.registerOfflineForTest(
                "irons_spellbooks",
                50,
                0.8,
                () -> List.of(new SpellProvider.SpellInfo("firebolt", "Firebolt", "damage", 10.0, 1.0, true, "irons_spellbooks")),
                id -> SpellProvider.SpellCastResult.success("irons_spellbooks", id, "Cast " + id, Map.of()),
                () -> Optional.of("firebolt")
        );

        assertEquals(List.of("broken_mod", "irons_spellbooks"), registry.providerIds());

        // Listing skips throwing provider cleanly
        var spells = registry.listAllSpellsOfflineForTest(null);
        assertEquals(1, spells.size());
        assertEquals("firebolt", spells.get(0).id());

        // Combat cast falls through from throwing provider to healthy provider
        var combatCast = registry.tryCastCombatSpellOfflineForTest(
                new SpellProvider.CombatSpellContext(0.9f, 1.0f, 6.0, false, 1, "minecraft:zombie")
        );
        assertTrue(combatCast.isPresent());
        assertTrue(combatCast.get().ok());
        assertEquals("irons_spellbooks", combatCast.get().providerId());

        // Explicit cast falls through cleanly
        var direct = registry.castSpellOfflineForTest("firebolt", null);
        assertTrue(direct.ok());
        assertEquals("irons_spellbooks", direct.providerId());

        // Explicit request for broken provider returns provider_error instead of throwing
        var brokenExplicit = registry.castSpellOfflineForTest("firebolt", "broken_mod");
        assertFalse(brokenExplicit.ok());
        assertEquals("provider_error", brokenExplicit.code());

        // Explicit request for absent provider returns no_spell_provider
        var missingExplicit = registry.castSpellOfflineForTest("firebolt", "ars_nouveau");
        assertFalse(missingExplicit.ok());
        assertEquals("no_spell_provider", missingExplicit.code());
    }
}

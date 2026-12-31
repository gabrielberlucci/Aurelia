package dev.aurelia.builder;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildEscapePolicyTest {

    @Test
    void allowsSafeSelfPlacedCasingAndStoneWithoutBlockEntity() {
        assertTrue(BuildEscapePolicy.canBreach("mekanism:sps_casing", true, false, true, false));
        assertTrue(BuildEscapePolicy.canBreach("minecraft:stone", true, false, true, false));
        assertTrue(BuildEscapePolicy.canBreach("minecraft:cobblestone", true, false, true, false));
    }

    @Test
    void rejectsGlassPanesIceGlowstoneBlockEntitiesForeignAndSafetyDenied() {
        assertFalse(BuildEscapePolicy.canBreach("minecraft:glass", true, false, true, false));
        assertFalse(BuildEscapePolicy.canBreach("minecraft:glass_pane", true, false, true, false));
        assertFalse(BuildEscapePolicy.canBreach("minecraft:ice", true, false, true, false));
        assertFalse(BuildEscapePolicy.canBreach("minecraft:glowstone", true, false, true, false));
        assertFalse(BuildEscapePolicy.canBreach("mekanism:sps_casing", true, true, true, false),
                "BlockEntity blocks must never be breached");
        assertFalse(BuildEscapePolicy.canBreach("mekanism:sps_casing", false, false, true, false),
                "Non-self-placed blocks must never be breached");
        assertFalse(BuildEscapePolicy.canBreach("mekanism:sps_casing", true, false, false, false),
                "SafetyGuard BREAK denial must always block breach");
    }

    @Test
    void silkTouchAllowsFragileGlassButSelectionPrefersSolidCasing() {
        assertTrue(BuildEscapePolicy.canBreach("minecraft:glass", true, false, true, true));

        List<BuildEscapePolicy.Candidate> candidates = List.of(
                new BuildEscapePolicy.Candidate(1, 2, 0, "minecraft:glass", true, false, true),
                new BuildEscapePolicy.Candidate(1, 3, 0, "mekanism:sps_casing", true, false, true),
                new BuildEscapePolicy.Candidate(1, 4, 0, "mekanism:sps_casing", false, false, true),
                new BuildEscapePolicy.Candidate(1, 5, 0, "mekanism:sps_casing", true, true, true)
        );
        List<BuildEscapePolicy.Candidate> withoutSilk = BuildEscapePolicy.selectBreachCandidates(candidates, false, 2);
        assertTrue(withoutSilk.size() == 1);
        assertTrue("mekanism:sps_casing".equals(withoutSilk.get(0).blockId()));

        List<BuildEscapePolicy.Candidate> withSilk = BuildEscapePolicy.selectBreachCandidates(candidates, true, 2);
        assertTrue(withSilk.size() == 2);
        assertTrue("mekanism:sps_casing".equals(withSilk.get(0).blockId()),
                "Solid casing should be preferred over fragile glass");
        assertTrue("minecraft:glass".equals(withSilk.get(1).blockId()));
    }
}

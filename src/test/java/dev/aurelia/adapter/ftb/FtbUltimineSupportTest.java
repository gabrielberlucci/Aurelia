package dev.aurelia.adapter.ftb;

import dev.aurelia.safety.ConfirmationManager;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.bridge.EventQueue;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FtbUltimineSupportTest {

    private static final List<FtbUltimineSupport.ShapeInfo> SHAPES = List.of(
            new FtbUltimineSupport.ShapeInfo(0, "ftbultimine:shapeless", "shapeless", true, false),
            new FtbUltimineSupport.ShapeInfo(1, "ftbultimine:small_tunnel", "small_tunnel", false, false),
            new FtbUltimineSupport.ShapeInfo(2, "ftbultimine:large_tunnel", "large_tunnel", false, false),
            new FtbUltimineSupport.ShapeInfo(3, "ftbultimine:mining_tunnel", "mining_tunnel", false, false),
            new FtbUltimineSupport.ShapeInfo(4, "ftbultimine:escape_tunnel", "escape_tunnel", false, false),
            new FtbUltimineSupport.ShapeInfo(5, "ftbultimine:small_square", "small_square", false, false)
    );

    private static SafetyGuard createGuard(
            boolean trusted,
            Set<String> foreignClaims,
            Set<String> playerPlaced
    ) {
        return new SafetyGuard(
                () -> trusted,
                Set::of,
                new ConfirmationManager(new EventQueue(), () -> 60),
                (dim, x, y, z, interactOnly) -> {
                    String key = x + "," + y + "," + z;
                    if (foreignClaims.contains(key)) {
                        return SafetyGuard.ClaimDecision.deniedClaim("other_team", "foreign_claim");
                    }
                    return SafetyGuard.ClaimDecision.unclaimed();
                },
                (dim, x, y, z) -> playerPlaced.contains(x + "," + y + "," + z)
        );
    }

    @Test
    void resolvesShapesByShortNameFullIdAndDefaultCaseInsensitively() {
        assertEquals(0, FtbUltimineSupport.resolveShape(null, SHAPES).orElseThrow().index());
        assertEquals(0, FtbUltimineSupport.resolveShape("  ", SHAPES).orElseThrow().index());
        assertEquals(1, FtbUltimineSupport.resolveShape("small_tunnel", SHAPES).orElseThrow().index());
        assertEquals(1, FtbUltimineSupport.resolveShape("FTBULTIMINE:SMALL_TUNNEL", SHAPES).orElseThrow().index());
        assertEquals(5, FtbUltimineSupport.resolveShape("Small_Square", SHAPES).orElseThrow().index());
        assertTrue(FtbUltimineSupport.resolveShape("nonexistent_shape", SHAPES).isEmpty());
    }

    @Test
    void mapsNativeCanUltimineResultEnumsToStructuredCodes() {
        assertEquals("ultimine_insufficient_food", FtbUltimineSupport.mapCanUltimineResult("NO_FOOD"));
        assertEquals("ultimine_invalid_tool", FtbUltimineSupport.mapCanUltimineResult("NO_TOOL"));
        assertEquals("ultimine_blocked_tool", FtbUltimineSupport.mapCanUltimineResult("BLOCKED_TOOL"));
        assertEquals("ultimine_on_cooldown", FtbUltimineSupport.mapCanUltimineResult("ON_COOLDOWN"));
        assertEquals("ultimine_no_permission", FtbUltimineSupport.mapCanUltimineResult("NO_PERMISSION"));
        assertEquals("ultimine_empty_selection", FtbUltimineSupport.mapCanUltimineResult("NO_BLOCK_TARGETED"));
        assertEquals("ultimine_restricted", FtbUltimineSupport.mapCanUltimineResult("OTHER_RESTRICTION"));
        assertEquals("ultimine_restricted", FtbUltimineSupport.mapCanUltimineResult("UNKNOWN_FUTURE"));
    }

    @Test
    void enforcesDisabledFoodXpAndDurabilityGuardsInSurvival() {
        assertEquals("ultimine_disabled",
                FtbUltimineSupport.evaluateResourceGuards(
                        false, false, 20, 4, 100, 0, 4, true, 100, 5, 0
                ).code());

        assertEquals("ultimine_empty_selection",
                FtbUltimineSupport.evaluateResourceGuards(
                        true, false, 20, 4, 100, 0, 0, true, 100, 5, 0
                ).code());

        assertEquals("ultimine_insufficient_food",
                FtbUltimineSupport.evaluateResourceGuards(
                        true, false, 3, 4, 100, 0, 4, true, 100, 5, 0
                ).code());

        assertEquals("ultimine_insufficient_xp",
                FtbUltimineSupport.evaluateResourceGuards(
                        true, false, 20, 4, 15, 4, 4, true, 100, 5, 0
                ).code());

        // Uses max(aureliaMinToolDurability=5, nativePreventToolBreak=10) -> needs 4 + 10 = 14
        FtbUltimineSupport.GuardResult lowDur = FtbUltimineSupport.evaluateResourceGuards(
                true, false, 20, 4, 100, 0, 4, true, 13, 5, 10
        );
        assertFalse(lowDur.allowed());
        assertEquals("ultimine_low_tool_durability", lowDur.code());
        assertEquals(14, lowDur.details().get("required_durability"));

        assertTrue(FtbUltimineSupport.evaluateResourceGuards(
                true, false, 20, 4, 16, 4, 4, true, 14, 5, 10
        ).allowed());

        // Non-damageable tool bypasses durability reserve
        assertTrue(FtbUltimineSupport.evaluateResourceGuards(
                true, false, 20, 4, 0, 0, 4, false, 0, 5, 10
        ).allowed());

        // Creative bypasses food, XP, and durability
        assertTrue(FtbUltimineSupport.evaluateResourceGuards(
                true, true, 0, 4, 0, 10, 64, true, 1, 5, 10
        ).allowed());
    }

    @Test
    void strictMutationDeniesSecondaryForeignClaimPlayerPlacedAndFunctionalBlocks() {
        List<FtbUltimineSupport.CandidateBlock> oreVein = List.of(
                new FtbUltimineSupport.CandidateBlock(10, 64, 10, "minecraft:iron_ore", false),
                new FtbUltimineSupport.CandidateBlock(11, 64, 10, "minecraft:iron_ore", false)
        );

        // Secondary block in foreign claim -> hard denied even under trust
        SafetyGuard claimGuard = createGuard(true, Set.of("11,64,10"), Set.of());
        FtbUltimineSupport.GuardResult claimRes = FtbUltimineSupport.evaluateSelectionSafety(
                claimGuard, "minecraft:overworld", oreVein, FtbUltimineSupport.SelectionMode.STRICT_MUTATION, null
        );
        assertFalse(claimRes.allowed());
        assertEquals("foreign_claim", claimRes.code());
        assertEquals(true, claimRes.details().get("hard_denied"));
        assertEquals(11, claimRes.details().get("x"));
        assertEquals("block:minecraft:overworld:11,64,10", claimRes.details().get("scope"));

        // Secondary block player-placed without trust -> requires confirmation
        SafetyGuard placedGuard = createGuard(false, Set.of(), Set.of("11,64,10"));
        FtbUltimineSupport.GuardResult placedRes = FtbUltimineSupport.evaluateSelectionSafety(
                placedGuard, "minecraft:overworld", oreVein, FtbUltimineSupport.SelectionMode.STRICT_MUTATION, null
        );
        assertFalse(placedRes.allowed());
        assertEquals("player_placed_block", placedRes.code());
        assertEquals(true, placedRes.details().get("requires_confirmation"));
        assertEquals(11, placedRes.details().get("x"));

        // Functional block in selection without trust -> requires confirmation
        List<FtbUltimineSupport.CandidateBlock> withChest = List.of(
                new FtbUltimineSupport.CandidateBlock(10, 64, 10, "minecraft:oak_log", false),
                new FtbUltimineSupport.CandidateBlock(11, 64, 10, "minecraft:chest", true)
        );
        SafetyGuard functionalGuard = createGuard(false, Set.of(), Set.of());
        FtbUltimineSupport.GuardResult funcRes = FtbUltimineSupport.evaluateSelectionSafety(
                functionalGuard, "minecraft:overworld", withChest, FtbUltimineSupport.SelectionMode.STRICT_MUTATION, null
        );
        assertFalse(funcRes.allowed());
        assertEquals("functional_block", funcRes.code());
        assertEquals("minecraft:chest", funcRes.details().get("block_id"));
    }

    @Test
    void cropHarvestAllowsPlayerPlacedCropsWhileForeignClaimStillHardDenies() {
        List<FtbUltimineSupport.CandidateBlock> crops = List.of(
                new FtbUltimineSupport.CandidateBlock(0, 64, 0, "minecraft:wheat", false),
                new FtbUltimineSupport.CandidateBlock(1, 64, 0, "minecraft:wheat", false)
        );

        // Unclaimed player-placed crops -> allowed without trust
        SafetyGuard placedCropsGuard = createGuard(false, Set.of(), new HashSet<>(Set.of("0,64,0", "1,64,0")));
        assertTrue(FtbUltimineSupport.evaluateSelectionSafety(
                placedCropsGuard, "minecraft:overworld", crops, FtbUltimineSupport.SelectionMode.CROP_HARVEST, null
        ).allowed());

        // Same player-placed blocks under STRICT_MUTATION (e.g. axe stripping / hoe tilling) -> blocked
        FtbUltimineSupport.GuardResult strictRes = FtbUltimineSupport.evaluateSelectionSafety(
                placedCropsGuard, "minecraft:overworld", crops, FtbUltimineSupport.SelectionMode.STRICT_MUTATION, null
        );
        assertFalse(strictRes.allowed());
        assertEquals("player_placed_block", strictRes.code());

        // Foreign claim on secondary crop -> still hard-denied in CROP_HARVEST mode
        SafetyGuard claimedCropGuard = createGuard(true, Set.of("1,64,0"), Set.of("0,64,0"));
        FtbUltimineSupport.GuardResult claimedRes = FtbUltimineSupport.evaluateSelectionSafety(
                claimedCropGuard, "minecraft:overworld", crops, FtbUltimineSupport.SelectionMode.CROP_HARVEST, null
        );
        assertFalse(claimedRes.allowed());
        assertEquals("foreign_claim", claimedRes.code());
        assertEquals(true, claimedRes.details().get("hard_denied"));
    }

    @Test
    void scalesDropCollectionTickCapModestlyAboveEightAnchors() {
        assertEquals(120, FtbUltimineSupport.scaledMaxTotalDropTicks(1, 120));
        assertEquals(120, FtbUltimineSupport.scaledMaxTotalDropTicks(8, 120));
        assertEquals(140, FtbUltimineSupport.scaledMaxTotalDropTicks(10, 120));
        assertEquals(240, FtbUltimineSupport.scaledMaxTotalDropTicks(64, 120));
    }
}

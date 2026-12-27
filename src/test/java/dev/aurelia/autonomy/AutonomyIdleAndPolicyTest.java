package dev.aurelia.autonomy;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutonomyIdleAndPolicyTest {

    @Test
    void triggersSnapshotOnlyAfterIdleThresholdAndRespectsCooldown() {
        AutonomyIdleTracker tracker = new AutonomyIdleTracker(() -> 10, () -> 15);

        // 199 ticks -> not yet triggered (10s = 200 ticks)
        for (int i = 0; i < 199; i++) {
            assertFalse(tracker.tick(true, false, true, false, false, false));
        }
        assertEquals(9, tracker.idleSeconds());

        // 200th tick -> fires and arms 15s (300 tick) cooldown
        assertTrue(tracker.tick(true, false, true, false, false, false));
        assertEquals(10, tracker.idleSeconds());
        assertEquals(15, tracker.cooldownSeconds());

        // During cooldown -> stays suppressed even while continuously idle
        for (int i = 0; i < 299; i++) {
            assertFalse(tracker.tick(true, false, true, false, false, false));
        }
        // After cooldown expires -> fires again
        assertTrue(tracker.tick(true, false, true, false, false, false));
    }

    @Test
    void suppressesAndResetsIdleWhenOfflinePausedNonPartnerBusyOrEmergency() {
        AutonomyIdleTracker tracker = new AutonomyIdleTracker(() -> 10, () -> 15);

        // Build up 100 idle ticks
        for (int i = 0; i < 100; i++) {
            assertFalse(tracker.tick(true, false, true, false, false, false));
        }
        assertEquals(5, tracker.idleSeconds());

        // World paused preserves idleTicks without advancing
        assertFalse(tracker.tick(true, true, true, false, false, false));
        assertEquals(100, tracker.idleTicks());

        // Switching to assist/off resets idleTicks
        assertFalse(tracker.tick(true, false, false, false, false, false));
        assertEquals(0, tracker.idleTicks());

        // Active action, combat, survival emergency, or offline keep idle at 0
        assertFalse(tracker.tick(true, false, true, true, false, false));
        assertFalse(tracker.tick(true, false, true, false, true, false));
        assertFalse(tracker.tick(true, false, true, false, false, true));
        assertFalse(tracker.tick(false, false, true, false, false, false));
        assertEquals(0, tracker.idleTicks());

        // Manual reset clears accumulated idle
        for (int i = 0; i < 50; i++) {
            tracker.tick(true, false, true, false, false, false);
        }
        assertEquals(50, tracker.idleTicks());
        tracker.resetIdle();
        assertEquals(0, tracker.idleTicks());
    }

    @Test
    void classifiesImpactAndPromotesBaseExpensivePolicyUnderTrustMode() {
        Set<String> rareItems = Set.of("minecraft:netherite_ingot", "minecraft:beacon");

        assertEquals(OpportunityPolicy.IMPACT_PERSONAL_LOW,
                OpportunityPolicy.classifyItemUse("minecraft:iron_sword", rareItems));
        assertEquals(OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                OpportunityPolicy.classifyItemUse("minecraft:netherite_ingot", rareItems));
        assertEquals(OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                OpportunityPolicy.classifyItemUse("beacon", rareItems));

        assertEquals(OpportunityPolicy.IMPACT_PERSONAL_LOW,
                OpportunityPolicy.classifyGearUpgrade(false, "minecraft:netherite_ingot", rareItems));
        assertEquals(OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                OpportunityPolicy.classifyGearUpgrade(true, "minecraft:netherite_ingot", rareItems));

        assertEquals(OpportunityPolicy.IMPACT_PERSONAL_LOW,
                OpportunityPolicy.classifyReforge("apotheosis:uncommon", false));
        assertEquals(OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                OpportunityPolicy.classifyReforge("apotheosis:mythic", false));
        assertEquals(OpportunityPolicy.IMPACT_BASE_EXPENSIVE,
                OpportunityPolicy.classifyReforge("apotheosis:common", true));

        assertEquals(OpportunityPolicy.POLICY_EXECUTE_AND_REPORT,
                OpportunityPolicy.resolveActionPolicy(OpportunityPolicy.IMPACT_PERSONAL_LOW, false));
        assertEquals(OpportunityPolicy.POLICY_PROPOSE_IN_CHAT,
                OpportunityPolicy.resolveActionPolicy(OpportunityPolicy.IMPACT_BASE_EXPENSIVE, false));
        assertEquals(OpportunityPolicy.POLICY_EXECUTE_AND_REPORT,
                OpportunityPolicy.resolveActionPolicy(OpportunityPolicy.IMPACT_BASE_EXPENSIVE, true));
    }

    @Test
    void reapplyTrustPolicyUpdatesActionPolicyAndSummaryCountsLive() {
        OpportunityItem low = OpportunityPolicy.create(
                "quest:1", "quest", OpportunityPolicy.IMPACT_PERSONAL_LOW, false, "high",
                "Claim quest", "Reward ready", "POST /quests/claim", Map.of()
        );
        OpportunityItem expensive = OpportunityPolicy.create(
                "reforge:mythic", "gear", OpportunityPolicy.IMPACT_BASE_EXPENSIVE, false, "medium",
                "Mythic reforge", "Uses base sigils", "POST /adapters/call", Map.of()
        );

        OpportunityItem.OpportunitySnapshot untrusted = new OpportunityItem.OpportunitySnapshot(
                1000L, "2026-12-26T00:00:00Z", "partner", false, 90,
                List.of(low, expensive),
                OpportunityPolicy.computeSummaryCounts(List.of(low, expensive))
        );
        assertEquals(1, untrusted.summaryCounts().get(OpportunityPolicy.POLICY_EXECUTE_AND_REPORT));
        assertEquals(1, untrusted.summaryCounts().get(OpportunityPolicy.POLICY_PROPOSE_IN_CHAT));
        assertEquals(OpportunityPolicy.POLICY_PROPOSE_IN_CHAT, untrusted.opportunities().get(1).actionPolicy());

        OpportunityItem.OpportunitySnapshot trusted = OpportunityPolicy.reapplyTrustPolicy(untrusted, true);
        assertTrue(trusted.trustedMode());
        assertEquals(2, trusted.summaryCounts().get(OpportunityPolicy.POLICY_EXECUTE_AND_REPORT));
        assertEquals(0, trusted.summaryCounts().get(OpportunityPolicy.POLICY_PROPOSE_IN_CHAT));
        assertEquals(OpportunityPolicy.POLICY_EXECUTE_AND_REPORT, trusted.opportunities().get(1).actionPolicy());
    }
}

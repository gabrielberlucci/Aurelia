package dev.aurelia.provider;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillTreeRegistryTest {

    @Test
    void returnsStructuredFailureWhenNoProvidersAreRegistered() {
        SkillTreeRegistry registry = new SkillTreeRegistry();
        assertTrue(registry.isEmpty());
        assertTrue(registry.listAllNodesOfflineForTest(null).isEmpty());
        assertTrue(registry.summarizeAllUnspentOfflineForTest().isEmpty());

        SkillTreeProvider.SkillActionResult upgrade = registry.upgradeNodeOfflineForTest(null, "relics:ring", "leap", 1);
        assertFalse(upgrade.ok());
        assertEquals("no_skill_provider", upgrade.code());

        SkillTreeProvider.SkillActionResult active = registry.triggerActiveOfflineForTest("relics", "relics:ring", "leap", Map.of());
        assertFalse(active.ok());
        assertEquals("no_skill_provider", active.code());
    }

    @Test
    void ordersByDescendingPriorityAndIsolatesProviderExceptions() {
        SkillTreeRegistry registry = new SkillTreeRegistry();
        SkillTreeProvider.SkillNode node = new SkillTreeProvider.SkillNode(
                "relics", "relics:bastion_ring", "shield", "Shield", 1, 5, 1, true, true, 0.0, Map.of()
        );

        registry.registerOfflineForTest(
                "broken_tree",
                90,
                () -> {
                    throw new IllegalStateException("listNodes boom");
                },
                () -> {
                    throw new IllegalStateException("summarize boom");
                },
                (n, lvl) -> {
                    throw new RuntimeException("upgrade boom");
                },
                (n, params) -> {
                    throw new RuntimeException("trigger boom");
                }
        );

        registry.registerOfflineForTest(
                "relics",
                80,
                () -> List.of(node),
                () -> new SkillTreeProvider.UnspentPerkSummary("relics", 3, 1, List.of(node.toResponseMap())),
                (n, lvl) -> SkillTreeProvider.SkillActionResult.success("relics", "relics:bastion_ring", n, "Upgraded", Map.of("levels", lvl)),
                (n, params) -> SkillTreeProvider.SkillActionResult.success("relics", "relics:bastion_ring", n, "Triggered", params)
        );

        assertEquals(List.of("broken_tree", "relics"), registry.providerIds());

        // Broken provider is isolated; healthy provider still returns nodes & summaries
        List<SkillTreeProvider.SkillNode> nodes = registry.listAllNodesOfflineForTest(null);
        assertEquals(1, nodes.size());
        assertEquals("shield", nodes.getFirst().nodeId());

        List<SkillTreeProvider.UnspentPerkSummary> summaries = registry.summarizeAllUnspentOfflineForTest();
        assertEquals(1, summaries.size());
        assertEquals(3, summaries.getFirst().availablePoints());
        assertEquals(1, summaries.getFirst().upgradeableCount());

        // Explicit broken provider returns provider_error
        SkillTreeProvider.SkillActionResult brokenRes = registry.upgradeNodeOfflineForTest("broken_tree", "t", "n", 1);
        assertFalse(brokenRes.ok());
        assertEquals("provider_error", brokenRes.code());

        // Unqualified dispatch skips failing provider and succeeds on healthy one
        SkillTreeProvider.SkillActionResult okUpgrade = registry.upgradeNodeOfflineForTest(null, "relics:bastion_ring", "shield", 2);
        assertTrue(okUpgrade.ok());
        assertEquals("relics", okUpgrade.providerId());
        assertEquals(2, okUpgrade.details().get("levels"));

        SkillTreeProvider.SkillActionResult okTrigger = registry.triggerActiveOfflineForTest(null, "relics:bastion_ring", "shield", Map.of("power", 5));
        assertTrue(okTrigger.ok());
        assertEquals("relics", okTrigger.providerId());
        assertEquals(5, okTrigger.details().get("power"));
    }
}

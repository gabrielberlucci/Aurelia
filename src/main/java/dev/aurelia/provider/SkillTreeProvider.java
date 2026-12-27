package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Sixth category provider interface unifying modded skill/perk trees, ability upgrades, and
 * active ability triggers (e.g., Relics). Registered into {@link SkillTreeRegistry} by
 * {@code ModList}-guarded adapters.
 */
public interface SkillTreeProvider {

    /**
     * Unique stable provider identifier (e.g., {@code relics}).
     */
    String id();

    /**
     * Higher priority providers are queried first when multiple skill-tree adapters are active.
     */
    int priority();

    /**
     * Lists all discovered skill/perk/ability nodes available to {@code player}.
     */
    List<SkillNode> listNodes(SyntheticPlayer player);

    /**
     * Summarizes unspent perk/ability points and upgradeable nodes for {@code OpportunitySnapshot}.
     */
    UnspentPerkSummary summarizeUnspent(SyntheticPlayer player);

    /**
     * Spends points/XP to upgrade the specified node by {@code levels}.
     */
    SkillActionResult upgradeNode(SyntheticPlayer player, String treeId, String nodeId, int levels);

    /**
     * Triggers an active ability node server-side, respecting cooldowns and costs.
     */
    SkillActionResult triggerActive(
            SyntheticPlayer player,
            String treeId,
            String nodeId,
            Map<String, Object> params
    );

    record SkillNode(
            String providerId,
            String treeId,
            String nodeId,
            String name,
            int level,
            int maxLevel,
            int upgradeCost,
            boolean upgradeable,
            boolean active,
            double cooldownSeconds,
            Map<String, Object> metadata
    ) {
        public SkillNode {
            metadata = copyNullableMap(metadata);
        }

        public Map<String, Object> toResponseMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("provider_id", providerId);
            map.put("tree_id", treeId);
            map.put("node_id", nodeId);
            map.put("name", name);
            map.put("level", level);
            map.put("max_level", maxLevel);
            map.put("upgrade_cost", upgradeCost);
            map.put("upgradeable", upgradeable);
            map.put("active", active);
            map.put("cooldown_seconds", cooldownSeconds);
            map.put("metadata", metadata);
            return map;
        }
    }

    record UnspentPerkSummary(
            String providerId,
            int availablePoints,
            int upgradeableCount,
            List<Map<String, Object>> highlights
    ) {
        public UnspentPerkSummary {
            highlights = highlights == null ? List.of() : List.copyOf(highlights);
        }
    }

    record SkillActionResult(
            boolean ok,
            String code,
            String message,
            @Nullable String providerId,
            @Nullable String treeId,
            @Nullable String nodeId,
            Map<String, Object> details
    ) {
        public SkillActionResult {
            details = copyNullableMap(details);
        }

        public static SkillActionResult success(
                String providerId,
                @Nullable String treeId,
                @Nullable String nodeId,
                String message,
                Map<String, Object> details
        ) {
            return new SkillActionResult(
                    true,
                    "ok",
                    message == null ? "Skill action completed" : message,
                    providerId,
                    treeId,
                    nodeId,
                    details
            );
        }

        public static SkillActionResult failure(
                String code,
                String message,
                @Nullable String providerId,
                @Nullable String treeId,
                @Nullable String nodeId
        ) {
            return new SkillActionResult(
                    false,
                    code == null ? "skill_action_failed" : code,
                    message == null ? "Skill action failed" : message,
                    providerId,
                    treeId,
                    nodeId,
                    Map.of()
            );
        }
    }

    private static Map<String, Object> copyNullableMap(@Nullable Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(input));
    }
}

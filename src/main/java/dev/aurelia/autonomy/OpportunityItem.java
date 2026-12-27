package dev.aurelia.autonomy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java immutable DTOs representing proactive partner-mode opportunities and the compact
 * {@code OpportunitySnapshot} surfaced via {@code GET /events/wait}.
 */
public record OpportunityItem(
        String id,
        String category,
        String impact,
        String actionPolicy,
        String priority,
        String title,
        String summary,
        String suggestedAction,
        Map<String, Object> metadata
) {
    public OpportunityItem {
        id = id == null ? "" : id;
        category = category == null ? "general" : category;
        impact = impact == null ? OpportunityPolicy.IMPACT_PERSONAL_LOW : impact;
        actionPolicy = actionPolicy == null ? OpportunityPolicy.POLICY_PROPOSE_IN_CHAT : actionPolicy;
        priority = priority == null ? "medium" : priority;
        title = title == null ? "" : title;
        summary = summary == null ? "" : summary;
        suggestedAction = suggestedAction == null ? "" : suggestedAction;
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public OpportunityItem withActionPolicy(String nextPolicy) {
        return new OpportunityItem(id, category, impact, nextPolicy, priority, title, summary, suggestedAction, metadata);
    }

    public Map<String, Object> toResponseMap() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("category", category);
        map.put("impact", impact);
        map.put("action_policy", actionPolicy);
        map.put("priority", priority);
        map.put("title", title);
        map.put("summary", summary);
        map.put("suggested_action", suggestedAction);
        map.put("metadata", metadata);
        return map;
    }

    /**
     * Bounded snapshot of actionable opportunities emitted in {@code partner} autonomy mode.
     */
    public record OpportunitySnapshot(
            long generatedAtTick,
            String generatedAt,
            String autonomyMode,
            boolean trustedMode,
            int idleSeconds,
            List<OpportunityItem> opportunities,
            Map<String, Integer> summaryCounts
    ) {
        public OpportunitySnapshot {
            generatedAt = generatedAt == null ? "" : generatedAt;
            autonomyMode = autonomyMode == null ? "partner" : autonomyMode;
            opportunities = opportunities == null ? List.of() : List.copyOf(opportunities);
            summaryCounts = summaryCounts == null ? Map.of() : Map.copyOf(summaryCounts);
        }

        public Map<String, Object> toResponseMap() {
            List<Map<String, Object>> serializedItems = new ArrayList<>(opportunities.size());
            for (OpportunityItem item : opportunities) {
                serializedItems.add(item.toResponseMap());
            }
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("generated_at_tick", generatedAtTick);
            map.put("generated_at", generatedAt);
            map.put("autonomy_mode", autonomyMode);
            map.put("trusted_mode", trustedMode);
            map.put("idle_seconds", idleSeconds);
            map.put("opportunities", serializedItems);
            map.put("summary_counts", summaryCounts);
            return map;
        }
    }
}

package dev.aurelia.autonomy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java decision-rule classifier mapping companion opportunities into:
 * <ul>
 *   <li>{@code impact}: {@code personal_low_impact} vs {@code base_expensive}</li>
 *   <li>{@code action_policy}: {@code execute_and_report} vs {@code propose_in_chat}
 *       (promoted to {@code execute_and_report} when {@code /aurelia trust} is active).</li>
 * </ul>
 */
public final class OpportunityPolicy {

    public static final String IMPACT_PERSONAL_LOW = "personal_low_impact";
    public static final String IMPACT_BASE_EXPENSIVE = "base_expensive";

    public static final String POLICY_EXECUTE_AND_REPORT = "execute_and_report";
    public static final String POLICY_PROPOSE_IN_CHAT = "propose_in_chat";

    private static final Set<String> EXPENSIVE_RARITIES = Set.of(
            "rare", "epic", "mythic", "ancient"
    );

    private OpportunityPolicy() {
    }

    /**
     * Resolves the effective {@code action_policy} for a given {@code impact} and trust state.
     */
    public static String resolveActionPolicy(String impact, boolean trustedMode) {
        if (IMPACT_PERSONAL_LOW.equals(impact) || trustedMode) {
            return POLICY_EXECUTE_AND_REPORT;
        }
        return POLICY_PROPOSE_IN_CHAT;
    }

    /**
     * Classifies whether using/consuming an item is {@code base_expensive} (present in rare-item
     * safety list) or {@code personal_low_impact}.
     */
    public static String classifyItemUse(String itemId, Set<String> rareItems) {
        if (isRareItem(itemId, rareItems)) {
            return IMPACT_BASE_EXPENSIVE;
        }
        return IMPACT_PERSONAL_LOW;
    }

    /**
     * Classifies a gear upgrade opportunity. Upgrades already in personal inventory/backpack are
     * {@code personal_low_impact}; pulling a protected rare item from base storage is
     * {@code base_expensive}.
     */
    public static String classifyGearUpgrade(boolean fromBaseStorage, String itemId, Set<String> rareItems) {
        if (fromBaseStorage && isRareItem(itemId, rareItems)) {
            return IMPACT_BASE_EXPENSIVE;
        }
        return IMPACT_PERSONAL_LOW;
    }

    /**
     * Classifies an Apotheosis reforging opportunity based on target rarity and material source.
     */
    public static String classifyReforge(String rarityId, boolean usesBaseMaterials) {
        String normalized = normalizeRarity(rarityId);
        if (usesBaseMaterials || EXPENSIVE_RARITIES.contains(normalized)) {
            return IMPACT_BASE_EXPENSIVE;
        }
        return IMPACT_PERSONAL_LOW;
    }

    /**
     * General classifier for structural, rare-item, or base-resource opportunities.
     */
    public static String classify(boolean touchesRareItems, boolean usesBaseResources, boolean structuralOrExpensive) {
        if (touchesRareItems || usesBaseResources || structuralOrExpensive) {
            return IMPACT_BASE_EXPENSIVE;
        }
        return IMPACT_PERSONAL_LOW;
    }

    /**
     * Creates an {@link OpportunityItem} with its {@code action_policy} automatically computed from
     * {@code impact} and {@code trustedMode}.
     */
    public static OpportunityItem create(
            String id,
            String category,
            String impact,
            boolean trustedMode,
            String priority,
            String title,
            String summary,
            String suggestedAction,
            Map<String, Object> metadata
    ) {
        String safeImpact = IMPACT_BASE_EXPENSIVE.equals(impact) ? IMPACT_BASE_EXPENSIVE : IMPACT_PERSONAL_LOW;
        String policy = resolveActionPolicy(safeImpact, trustedMode);
        return new OpportunityItem(id, category, safeImpact, policy, priority, title, summary, suggestedAction, metadata);
    }

    /**
     * Re-evaluates {@code action_policy} across an existing snapshot for a live {@code trustedMode}
     * change (e.g., {@code /aurelia trust on} flipping {@code base_expensive} items to
     * {@code execute_and_report} immediately).
     */
    public static OpportunityItem.OpportunitySnapshot reapplyTrustPolicy(
            OpportunityItem.OpportunitySnapshot snapshot,
            boolean trustedMode
    ) {
        if (snapshot == null) {
            return null;
        }
        if (snapshot.trustedMode() == trustedMode) {
            return snapshot;
        }
        List<OpportunityItem> updated = new ArrayList<>(snapshot.opportunities().size());
        for (OpportunityItem item : snapshot.opportunities()) {
            updated.add(item.withActionPolicy(resolveActionPolicy(item.impact(), trustedMode)));
        }
        return new OpportunityItem.OpportunitySnapshot(
                snapshot.generatedAtTick(),
                snapshot.generatedAt(),
                snapshot.autonomyMode(),
                trustedMode,
                snapshot.idleSeconds(),
                updated,
                computeSummaryCounts(updated)
        );
    }

    /**
     * Computes compact per-impact, per-policy, and per-category counts for a snapshot.
     */
    public static Map<String, Integer> computeSummaryCounts(List<OpportunityItem> items) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        int lowImpact = 0;
        int expensive = 0;
        int executeNow = 0;
        int proposeChat = 0;
        Map<String, Integer> byCategory = new LinkedHashMap<>();
        if (items != null) {
            for (OpportunityItem item : items) {
                if (IMPACT_BASE_EXPENSIVE.equals(item.impact())) {
                    expensive++;
                } else {
                    lowImpact++;
                }
                if (POLICY_EXECUTE_AND_REPORT.equals(item.actionPolicy())) {
                    executeNow++;
                } else {
                    proposeChat++;
                }
                byCategory.merge(item.category(), 1, Integer::sum);
            }
        }
        counts.put("total", items == null ? 0 : items.size());
        counts.put(IMPACT_PERSONAL_LOW, lowImpact);
        counts.put(IMPACT_BASE_EXPENSIVE, expensive);
        counts.put(POLICY_EXECUTE_AND_REPORT, executeNow);
        counts.put(POLICY_PROPOSE_IN_CHAT, proposeChat);
        for (Map.Entry<String, Integer> entry : byCategory.entrySet()) {
            counts.put("category_" + entry.getKey(), entry.getValue());
        }
        return counts;
    }

    public static boolean isRareItem(String itemId, Set<String> rareItems) {
        if (itemId == null || itemId.isBlank() || rareItems == null || rareItems.isEmpty()) {
            return false;
        }
        String normalized = itemId.trim().toLowerCase(Locale.ROOT);
        if (rareItems.contains(normalized)) {
            return true;
        }
        if (!normalized.contains(":")) {
            return rareItems.contains("minecraft:" + normalized);
        }
        return false;
    }

    private static String normalizeRarity(String rarityId) {
        if (rarityId == null || rarityId.isBlank()) {
            return "";
        }
        String lower = rarityId.trim().toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        return colon >= 0 ? lower.substring(colon + 1) : lower;
    }
}

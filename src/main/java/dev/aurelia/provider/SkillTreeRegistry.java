package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Priority-sorted, exception-isolated registry and dispatcher for {@link SkillTreeProvider}
 * implementations. Uses {@link Logger} so offline JUnit 5 tests run without Minecraft or SLF4J.
 */
public final class SkillTreeRegistry {

    private static final Logger LOGGER = Logger.getLogger("aurelia-skill-trees");

    private final CopyOnWriteArrayList<SkillTreeProvider> providers = new CopyOnWriteArrayList<>();

    public SkillTreeRegistry() {
    }

    /**
     * Registers or replaces a {@link SkillTreeProvider} by {@link SkillTreeProvider#id()}, sorted
     * by descending priority then ascending ID.
     */
    public synchronized void register(SkillTreeProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.removeIf(existing -> existing.id().equals(provider.id()));
        List<SkillTreeProvider> sorted = new ArrayList<>(providers);
        sorted.add(provider);
        sorted.sort(Comparator.comparingInt(SkillTreeProvider::priority).reversed()
                .thenComparing(SkillTreeProvider::id));
        providers.clear();
        providers.addAll(sorted);
    }

    public boolean isEmpty() {
        return providers.isEmpty();
    }

    public List<SkillTreeProvider> providers() {
        return List.copyOf(providers);
    }

    public List<String> providerIds() {
        List<String> ids = new ArrayList<>(providers.size());
        for (SkillTreeProvider provider : providers) {
            ids.add(provider.id());
        }
        return List.copyOf(ids);
    }

    public List<SkillTreeProvider.SkillNode> listAllNodes(SyntheticPlayer player) {
        return listAllNodes(player, null);
    }

    /**
     * Collects nodes from all registered providers (or a single requested provider ID), isolating
     * any provider exceptions.
     */
    public List<SkillTreeProvider.SkillNode> listAllNodes(SyntheticPlayer player, @Nullable String providerId) {
        if (providers.isEmpty()) {
            return List.of();
        }
        String filter = (providerId == null || providerId.isBlank()) ? null : providerId.trim();
        List<SkillTreeProvider.SkillNode> result = new ArrayList<>();
        for (SkillTreeProvider provider : providers) {
            if (filter != null && !provider.id().equals(filter)) {
                continue;
            }
            try {
                List<SkillTreeProvider.SkillNode> nodes = provider.listNodes(player);
                if (nodes != null) {
                    result.addAll(nodes);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "SkillTreeProvider '" + provider.id() + "' threw during listNodes; isolating failure", t);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Collects unspent perk summaries across all registered providers, isolating failures.
     */
    public List<SkillTreeProvider.UnspentPerkSummary> summarizeAllUnspent(SyntheticPlayer player) {
        if (providers.isEmpty()) {
            return List.of();
        }
        List<SkillTreeProvider.UnspentPerkSummary> summaries = new ArrayList<>();
        for (SkillTreeProvider provider : providers) {
            try {
                SkillTreeProvider.UnspentPerkSummary summary = provider.summarizeUnspent(player);
                if (summary != null) {
                    summaries.add(summary);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "SkillTreeProvider '" + provider.id() + "' threw during summarizeUnspent; isolating failure", t);
            }
        }
        return List.copyOf(summaries);
    }

    /**
     * Upgrades a skill/ability node via the matching provider (or first succeeding provider when
     * {@code requestedProviderId} is null/blank).
     */
    public SkillTreeProvider.SkillActionResult upgradeNode(
            SyntheticPlayer player,
            @Nullable String requestedProviderId,
            String treeId,
            String nodeId,
            int levels
    ) {
        if (providers.isEmpty()) {
            return SkillTreeProvider.SkillActionResult.failure(
                    "no_skill_provider",
                    "No skill-tree provider mod adapter is currently loaded.",
                    null,
                    treeId,
                    nodeId
            );
        }

        if (requestedProviderId != null && !requestedProviderId.isBlank()) {
            SkillTreeProvider match = findProvider(requestedProviderId.trim());
            if (match == null) {
                return SkillTreeProvider.SkillActionResult.failure(
                        "no_skill_provider",
                        "Requested skill-tree provider '" + requestedProviderId + "' is not loaded.",
                        requestedProviderId,
                        treeId,
                        nodeId
                );
            }
            return invokeUpgradeSafely(match, player, treeId, nodeId, levels);
        }

        SkillTreeProvider.SkillActionResult lastFailure = null;
        for (SkillTreeProvider provider : providers) {
            SkillTreeProvider.SkillActionResult res = invokeUpgradeSafely(provider, player, treeId, nodeId, levels);
            if (res.ok()) {
                return res;
            }
            lastFailure = res;
        }
        return lastFailure != null
                ? lastFailure
                : SkillTreeProvider.SkillActionResult.failure(
                        "no_skill_provider",
                        "No active skill-tree provider could upgrade node '" + nodeId + "'.",
                        null,
                        treeId,
                        nodeId
                );
    }

    /**
     * Triggers an active skill/ability node via the matching provider (or first succeeding provider
     * when {@code requestedProviderId} is null/blank).
     */
    public SkillTreeProvider.SkillActionResult triggerActive(
            SyntheticPlayer player,
            @Nullable String requestedProviderId,
            String treeId,
            String nodeId,
            @Nullable Map<String, Object> params
    ) {
        if (providers.isEmpty()) {
            return SkillTreeProvider.SkillActionResult.failure(
                    "no_skill_provider",
                    "No skill-tree provider mod adapter is currently loaded.",
                    null,
                    treeId,
                    nodeId
            );
        }

        Map<String, Object> safeParams = params == null ? Map.of() : params;
        if (requestedProviderId != null && !requestedProviderId.isBlank()) {
            SkillTreeProvider match = findProvider(requestedProviderId.trim());
            if (match == null) {
                return SkillTreeProvider.SkillActionResult.failure(
                        "no_skill_provider",
                        "Requested skill-tree provider '" + requestedProviderId + "' is not loaded.",
                        requestedProviderId,
                        treeId,
                        nodeId
                );
            }
            return invokeTriggerSafely(match, player, treeId, nodeId, safeParams);
        }

        SkillTreeProvider.SkillActionResult lastFailure = null;
        for (SkillTreeProvider provider : providers) {
            SkillTreeProvider.SkillActionResult res = invokeTriggerSafely(provider, player, treeId, nodeId, safeParams);
            if (res.ok()) {
                return res;
            }
            lastFailure = res;
        }
        return lastFailure != null
                ? lastFailure
                : SkillTreeProvider.SkillActionResult.failure(
                        "no_skill_provider",
                        "No active skill-tree provider could trigger node '" + nodeId + "'.",
                        null,
                        treeId,
                        nodeId
                );
    }

    @Nullable
    private SkillTreeProvider findProvider(String id) {
        for (SkillTreeProvider provider : providers) {
            if (provider.id().equals(id)) {
                return provider;
            }
        }
        return null;
    }

    private static SkillTreeProvider.SkillActionResult invokeUpgradeSafely(
            SkillTreeProvider provider,
            SyntheticPlayer player,
            String treeId,
            String nodeId,
            int levels
    ) {
        try {
            SkillTreeProvider.SkillActionResult res = provider.upgradeNode(player, treeId, nodeId, levels);
            if (res == null) {
                return SkillTreeProvider.SkillActionResult.failure(
                        "provider_error",
                        "Skill-tree provider '" + provider.id() + "' returned no result.",
                        provider.id(),
                        treeId,
                        nodeId
                );
            }
            return res;
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING,
                    "SkillTreeProvider '" + provider.id() + "' threw during upgradeNode('" + nodeId + "')", t);
            return SkillTreeProvider.SkillActionResult.failure(
                    "provider_error",
                    "Skill-tree provider '" + provider.id() + "' failed: " + t.getClass().getSimpleName(),
                    provider.id(),
                    treeId,
                    nodeId
            );
        }
    }

    private static SkillTreeProvider.SkillActionResult invokeTriggerSafely(
            SkillTreeProvider provider,
            SyntheticPlayer player,
            String treeId,
            String nodeId,
            Map<String, Object> params
    ) {
        try {
            SkillTreeProvider.SkillActionResult res = provider.triggerActive(player, treeId, nodeId, params);
            if (res == null) {
                return SkillTreeProvider.SkillActionResult.failure(
                        "provider_error",
                        "Skill-tree provider '" + provider.id() + "' returned no result.",
                        provider.id(),
                        treeId,
                        nodeId
                );
            }
            return res;
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING,
                    "SkillTreeProvider '" + provider.id() + "' threw during triggerActive('" + nodeId + "')", t);
            return SkillTreeProvider.SkillActionResult.failure(
                    "provider_error",
                    "Skill-tree provider '" + provider.id() + "' failed: " + t.getClass().getSimpleName(),
                    provider.id(),
                    treeId,
                    nodeId
            );
        }
    }

    /**
     * Pure-Java offline registration hook for unit tests without loading Minecraft classes.
     */
    synchronized void registerOfflineForTest(
            String id,
            int priority,
            Supplier<List<SkillTreeProvider.SkillNode>> listNodesFn,
            Supplier<SkillTreeProvider.UnspentPerkSummary> summarizeFn,
            BiFunction<String, Integer, SkillTreeProvider.SkillActionResult> upgradeFn,
            BiFunction<String, Map<String, Object>, SkillTreeProvider.SkillActionResult> triggerFn
    ) {
        register(new SkillTreeProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public List<SkillNode> listNodes(SyntheticPlayer player) {
                return listNodesFn.get();
            }

            @Override
            public UnspentPerkSummary summarizeUnspent(SyntheticPlayer player) {
                return summarizeFn.get();
            }

            @Override
            public SkillActionResult upgradeNode(SyntheticPlayer player, String treeId, String nodeId, int levels) {
                return upgradeFn.apply(nodeId, levels);
            }

            @Override
            public SkillActionResult triggerActive(
                    SyntheticPlayer player,
                    String treeId,
                    String nodeId,
                    Map<String, Object> params
            ) {
                return triggerFn.apply(nodeId, params);
            }
        });
    }

    List<SkillTreeProvider.SkillNode> listAllNodesOfflineForTest(@Nullable String providerId) {
        return listAllNodes(null, providerId);
    }

    List<SkillTreeProvider.UnspentPerkSummary> summarizeAllUnspentOfflineForTest() {
        return summarizeAllUnspent(null);
    }

    SkillTreeProvider.SkillActionResult upgradeNodeOfflineForTest(
            @Nullable String requestedProviderId,
            String treeId,
            String nodeId,
            int levels
    ) {
        return upgradeNode(null, requestedProviderId, treeId, nodeId, levels);
    }

    SkillTreeProvider.SkillActionResult triggerActiveOfflineForTest(
            @Nullable String requestedProviderId,
            String treeId,
            String nodeId,
            @Nullable Map<String, Object> params
    ) {
        return triggerActive(null, requestedProviderId, treeId, nodeId, params);
    }
}

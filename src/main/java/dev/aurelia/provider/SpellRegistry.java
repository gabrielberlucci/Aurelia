package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Registry and exception-isolated dispatcher for {@link SpellProvider} implementations.
 * Returns structured {@code no_spell_provider} results when no Wave 2 magic adapter is loaded.
 */
public final class SpellRegistry {

    private static final Logger LOGGER = Logger.getLogger("aurelia-spells");

    private final CopyOnWriteArrayList<SpellProvider> providers = new CopyOnWriteArrayList<>();

    public SpellRegistry() {
    }

    /**
     * Registers or replaces a {@link SpellProvider} by {@link SpellProvider#id()}, sorted by
     * descending priority then ascending ID.
     */
    public synchronized void register(SpellProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.removeIf(existing -> existing.id().equals(provider.id()));
        List<SpellProvider> sorted = new ArrayList<>(providers);
        sorted.add(provider);
        sorted.sort(Comparator.comparingInt(SpellProvider::priority).reversed()
                .thenComparing(SpellProvider::id));
        providers.clear();
        providers.addAll(sorted);
    }

    public boolean isEmpty() {
        return providers.isEmpty();
    }

    public List<SpellProvider> providers() {
        return List.copyOf(providers);
    }

    public List<String> providerIds() {
        List<String> ids = new ArrayList<>(providers.size());
        for (SpellProvider provider : providers) {
            ids.add(provider.id());
        }
        return List.copyOf(ids);
    }

    /**
     * Collects known spells from all registered providers (or a single requested provider),
     * isolating any provider exceptions.
     */
    public List<SpellProvider.SpellInfo> listAllSpells(SyntheticPlayer player, @Nullable String providerId) {
        if (providers.isEmpty()) {
            return List.of();
        }
        List<SpellProvider.SpellInfo> result = new ArrayList<>();
        for (SpellProvider provider : providers) {
            if (providerId != null && !providerId.isBlank() && !provider.id().equals(providerId)) {
                continue;
            }
            try {
                List<SpellProvider.SpellInfo> list = provider.listSpells(player);
                if (list != null) {
                    result.addAll(list);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "SpellProvider '" + provider.id() + "' threw during listSpells; isolating failure", t);
            }
        }
        return List.copyOf(result);
    }

    /**
     * Reads current mana ratio {@code [0.0, 1.0]} from all registered providers (or a single
     * requested provider), isolating any provider exceptions.
     */
    public Map<String, Double> manaRatios(SyntheticPlayer player, @Nullable String providerId) {
        if (providers.isEmpty()) {
            return Map.of();
        }
        Map<String, Double> result = new LinkedHashMap<>();
        for (SpellProvider provider : providers) {
            if (providerId != null && !providerId.isBlank() && !provider.id().equals(providerId.trim())) {
                continue;
            }
            try {
                double ratio = provider.manaRatio(player);
                if (Double.isFinite(ratio)) {
                    double clamped = Math.clamp(ratio, 0.0, 1.0);
                    result.put(provider.id(), Math.round(clamped * 100.0) / 100.0);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "SpellProvider '" + provider.id() + "' threw during manaRatio; isolating failure", t);
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Selects and casts an optimal combat spell across registered providers in priority order.
     */
    public Optional<SpellProvider.SpellCastResult> tryCastCombatSpell(
            SyntheticPlayer player,
            SpellProvider.CombatSpellContext context,
            @Nullable Entity target
    ) {
        if (providers.isEmpty()) {
            return Optional.empty();
        }
        for (SpellProvider provider : providers) {
            Optional<String> selected;
            try {
                selected = provider.selectCombatSpell(player, context);
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "SpellProvider '" + provider.id() + "' threw during selectCombatSpell; skipping", t);
                continue;
            }
            if (selected == null || selected.isEmpty()) {
                continue;
            }
            try {
                SpellProvider.SpellCastResult result = provider.castSpell(player, selected.get(), target);
                if (result != null && result.ok()) {
                    return Optional.of(result);
                }
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "SpellProvider '" + provider.id() + "' threw during castSpell('" + selected.get() + "'); isolating failure", t);
            }
        }
        return Optional.empty();
    }

    /**
     * Dispatches an explicit {@code POST /action/cast_spell} request through registered providers.
     * Never throws when no provider is installed or when a provider fails internally.
     */
    public SpellProvider.SpellCastResult castSpell(
            SyntheticPlayer player,
            String spellId,
            @Nullable Entity target,
            @Nullable String requestedProviderId
    ) {
        if (providers.isEmpty()) {
            return SpellProvider.SpellCastResult.failure(
                    "no_spell_provider",
                    "No spell provider mod adapter is currently loaded.",
                    null,
                    spellId
            );
        }

        if (requestedProviderId != null && !requestedProviderId.isBlank()) {
            SpellProvider match = null;
            for (SpellProvider provider : providers) {
                if (provider.id().equals(requestedProviderId.trim())) {
                    match = provider;
                    break;
                }
            }
            if (match == null) {
                return SpellProvider.SpellCastResult.failure(
                        "no_spell_provider",
                        "Requested spell provider '" + requestedProviderId + "' is not loaded.",
                        requestedProviderId,
                        spellId
                );
            }
            return invokeSafely(match, player, spellId, target);
        }

        SpellProvider.SpellCastResult lastFailure = null;
        for (SpellProvider provider : providers) {
            SpellProvider.SpellCastResult res = invokeSafely(provider, player, spellId, target);
            if (res.ok()) {
                return res;
            }
            lastFailure = res;
        }
        return lastFailure != null
                ? lastFailure
                : SpellProvider.SpellCastResult.failure(
                        "spell_unavailable",
                        "Spell '" + spellId + "' is unavailable across loaded providers.",
                        null,
                        spellId
                );
    }

    private static SpellProvider.SpellCastResult invokeSafely(
            SpellProvider provider,
            SyntheticPlayer player,
            String spellId,
            @Nullable Entity target
    ) {
        try {
            SpellProvider.SpellCastResult result = provider.castSpell(player, spellId, target);
            if (result == null) {
                return SpellProvider.SpellCastResult.failure(
                        "spell_unavailable",
                        "Spell provider '" + provider.id() + "' returned no result.",
                        provider.id(),
                        spellId
                );
            }
            return result;
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "SpellProvider '" + provider.id() + "' threw during castSpell('" + spellId + "')", t);
            return SpellProvider.SpellCastResult.failure(
                    "provider_error",
                    "Spell provider '" + provider.id() + "' failed: " + t.getClass().getSimpleName(),
                    provider.id(),
                    spellId
            );
        }
    }

    /**
     * Pure-Java offline registration hook for unit tests without loading Minecraft classes.
     */
    synchronized void registerOfflineForTest(
            String id,
            int priority,
            double manaRatio,
            Supplier<List<SpellProvider.SpellInfo>> listSupplier,
            Function<String, SpellProvider.SpellCastResult> castFn,
            Supplier<Optional<String>> combatSelectFn
    ) {
        register(new SpellProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public List<SpellInfo> listSpells(SyntheticPlayer player) {
                return listSupplier.get();
            }

            @Override
            public double manaRatio(SyntheticPlayer player) {
                return manaRatio;
            }

            @Override
            public Optional<String> selectCombatSpell(SyntheticPlayer player, CombatSpellContext ctx) {
                return combatSelectFn.get();
            }

            @Override
            public SpellCastResult castSpell(SyntheticPlayer player, String spellId, @Nullable Entity target) {
                return castFn.apply(spellId);
            }
        });
    }

    List<SpellProvider.SpellInfo> listAllSpellsOfflineForTest(@Nullable String providerId) {
        return listAllSpells(null, providerId);
    }

    Optional<SpellProvider.SpellCastResult> tryCastCombatSpellOfflineForTest(SpellProvider.CombatSpellContext context) {
        return tryCastCombatSpell(null, context, null);
    }

    SpellProvider.SpellCastResult castSpellOfflineForTest(String spellId, @Nullable String requestedProviderId) {
        return castSpell(null, spellId, null, requestedProviderId);
    }
}

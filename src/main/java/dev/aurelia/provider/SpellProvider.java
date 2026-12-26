package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Category provider interface for real-time magic casting (e.g., Iron's Spells, Ars Nouveau).
 * Implementations are registered in {@link SpellRegistry} by Wave 2 mod adapters loaded conditionally.
 */
public interface SpellProvider {

    /**
     * Unique provider identifier (e.g., {@code irons_spellbooks}, {@code ars_nouveau}).
     */
    String id();

    /**
     * Higher priority providers are queried first when no explicit provider ID is requested.
     */
    int priority();

    /**
     * Lists spells currently known or equipped by the companion.
     */
    List<SpellInfo> listSpells(SyntheticPlayer player);

    /**
     * Returns current mana ratio in range {@code [0.0, 1.0]}.
     */
    double manaRatio(SyntheticPlayer player);

    /**
     * Selects an optimal ready spell for the current 20 TPS combat context, if any.
     */
    Optional<String> selectCombatSpell(SyntheticPlayer player, CombatSpellContext ctx);

    /**
     * Casts {@code spellId} using the provider's authentic server-side API.
     */
    SpellCastResult castSpell(SyntheticPlayer player, String spellId, @Nullable Entity target);

    record SpellInfo(
            String id,
            String name,
            String category,
            double manaCost,
            double cooldownSeconds,
            boolean ready,
            String providerId
    ) {
    }

    record CombatSpellContext(
            float healthRatio,
            float targetHealthRatio,
            double targetDistance,
            boolean targetIsUndead,
            int nearbyHostileCount,
            String targetEntityType
    ) {
    }

    record SpellCastResult(
            boolean ok,
            String code,
            String message,
            String providerId,
            String spellId,
            Map<String, Object> details
    ) {
        public static SpellCastResult success(String providerId, String spellId, String message, Map<String, Object> details) {
            return new SpellCastResult(true, "cast", message, providerId, spellId, details == null ? Map.of() : details);
        }

        public static SpellCastResult failure(String code, String message, String providerId, String spellId) {
            return new SpellCastResult(false, code, message, providerId, spellId, Map.of());
        }
    }
}

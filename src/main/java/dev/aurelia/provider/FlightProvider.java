package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Category provider interface for locomotion flight capabilities.
 * Higher {@link #priority()} values are preferred by {@link FlightHierarchy}:
 * Creative Flight (100) -&gt; Jetpack adapters (75) -&gt; Elytra (50) -&gt; Scaffolding/Pillaring (10).
 */
public interface FlightProvider {

    /**
     * Stable unique identifier for this flight provider (e.g., {@code creative_flight}, {@code elytra}).
     */
    String id();

    /**
     * Selection priority; higher values take precedence when available.
     */
    int priority();

    /**
     * Returns {@code true} if the companion can currently use this flight method.
     */
    boolean isAvailable(SyntheticPlayer player);

    /**
     * Returns {@code true} if this flight method supports hovering stationary in midair.
     */
    boolean canHover();

    /**
     * Returns remaining fuel/resource ratio in {@code [0.0, 1.0]} ({@code 1.0} for unlimited flight).
     */
    double fuelRatio(SyntheticPlayer player);

    /**
     * Drives one server tick of flight toward {@code target}.
     *
     * @return {@code true} if flight control was actively applied on this tick
     */
    boolean tickToward(SyntheticPlayer player, Vec3 target);

    /**
     * Called when switching away from this flight provider or when the locomotion action finishes.
     */
    default void stop(SyntheticPlayer player) {
    }
}

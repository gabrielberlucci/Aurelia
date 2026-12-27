package dev.aurelia.autonomy;

import java.util.Objects;
import java.util.function.IntSupplier;

/**
 * Pure-Java 20 TPS idle/cooldown tracker governing automatic {@code OpportunitySnapshot} emission
 * in {@code partner} autonomy mode.
 */
public final class AutonomyIdleTracker {

    public static final int TICKS_PER_SECOND = 20;
    public static final int MIN_IDLE_SECONDS = 10;
    public static final int MAX_IDLE_SECONDS = 1800;
    public static final int MIN_COOLDOWN_SECONDS = 15;
    public static final int MAX_COOLDOWN_SECONDS = 3600;

    private final IntSupplier idleSnapshotSecondsSupplier;
    private final IntSupplier snapshotCooldownSecondsSupplier;

    private int idleTicks = 0;
    private int cooldownTicks = 0;

    public AutonomyIdleTracker(
            IntSupplier idleSnapshotSecondsSupplier,
            IntSupplier snapshotCooldownSecondsSupplier
    ) {
        this.idleSnapshotSecondsSupplier = Objects.requireNonNull(idleSnapshotSecondsSupplier, "idleSnapshotSecondsSupplier");
        this.snapshotCooldownSecondsSupplier = Objects.requireNonNull(snapshotCooldownSecondsSupplier, "snapshotCooldownSecondsSupplier");
    }

    /**
     * Advances the idle/cooldown state machine by one server tick (20 TPS).
     *
     * @return {@code true} when an automatic {@code OpportunitySnapshot} should be built and emitted.
     */
    public synchronized boolean tick(
            boolean companionOnline,
            boolean worldPaused,
            boolean isPartnerMode,
            boolean hasActiveAction,
            boolean combatActive,
            boolean survivalEmergency
    ) {
        if (worldPaused) {
            return false;
        }
        if (cooldownTicks > 0) {
            cooldownTicks--;
        }
        if (!companionOnline || !isPartnerMode || hasActiveAction || combatActive || survivalEmergency) {
            idleTicks = 0;
            return false;
        }

        idleTicks++;
        int idleThresholdTicks = clampSeconds(idleSnapshotSecondsSupplier.getAsInt(), MIN_IDLE_SECONDS, MAX_IDLE_SECONDS) * TICKS_PER_SECOND;
        if (idleTicks >= idleThresholdTicks && cooldownTicks <= 0) {
            cooldownTicks = clampSeconds(snapshotCooldownSecondsSupplier.getAsInt(), MIN_COOLDOWN_SECONDS, MAX_COOLDOWN_SECONDS) * TICKS_PER_SECOND;
            return true;
        }
        return false;
    }

    /**
     * Resets the continuous idle counter (called on action start/completion, chat, combat, or mutations).
     */
    public synchronized void resetIdle() {
        idleTicks = 0;
    }

    /**
     * Resets both idle counter and cooldown (e.g., on companion leave or full mode reset).
     */
    public synchronized void resetAll() {
        idleTicks = 0;
        cooldownTicks = 0;
    }

    public synchronized int idleTicks() {
        return idleTicks;
    }

    public synchronized int idleSeconds() {
        return idleTicks / TICKS_PER_SECOND;
    }

    public synchronized int cooldownSeconds() {
        return (cooldownTicks + TICKS_PER_SECOND - 1) / TICKS_PER_SECOND;
    }

    private static int clampSeconds(int raw, int min, int max) {
        return Math.max(min, Math.min(max, raw));
    }
}

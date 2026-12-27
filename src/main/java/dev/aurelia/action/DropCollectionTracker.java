package dev.aurelia.action;

import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure-Java state machine backing {@code MineAction.BoundedDropCollector}. Tracks per-drop
 * timeouts, locomotion failures, and repeated {@code ARRIVED} outcomes outside pickup range so
 * any single unreachable item entity is skipped individually without aborting remaining pickups.
 */
public final class DropCollectionTracker {

    public static final int DEFAULT_MAX_ARRIVED_OUTSIDE_PICKUP = 2;

    private final int maxTicksPerDrop;
    private final int maxTotalTicks;
    private final int maxArrivedOutsidePickup;

    private final Set<Integer> skippedDropIds = new HashSet<>();
    private int totalTicks = 0;
    private int ticksOnCurrentDrop = 0;
    private int arrivedWithoutPickupCount = 0;
    @Nullable
    private Integer currentDropEntityId;

    public DropCollectionTracker(int maxTicksPerDrop, int maxTotalTicks) {
        this(maxTicksPerDrop, maxTotalTicks, DEFAULT_MAX_ARRIVED_OUTSIDE_PICKUP);
    }

    public DropCollectionTracker(int maxTicksPerDrop, int maxTotalTicks, int maxArrivedOutsidePickup) {
        this.maxTicksPerDrop = Math.max(1, maxTicksPerDrop);
        this.maxTotalTicks = Math.max(1, maxTotalTicks);
        this.maxArrivedOutsidePickup = Math.max(1, maxArrivedOutsidePickup);
    }

    public int totalTicks() {
        return totalTicks;
    }

    public int skippedDropsCount() {
        return skippedDropIds.size();
    }

    public boolean isSkipped(int entityId) {
        return skippedDropIds.contains(entityId);
    }

    public Set<Integer> skippedDropIds() {
        return Collections.unmodifiableSet(skippedDropIds);
    }

    @Nullable
    public Integer currentDropEntityId() {
        return currentDropEntityId;
    }

    public int ticksOnCurrentDrop() {
        return ticksOnCurrentDrop;
    }

    public int arrivedWithoutPickupCount() {
        return arrivedWithoutPickupCount;
    }

    /**
     * Checks whether the total drop-collection tick budget has been exhausted.
     */
    public boolean isTotalBudgetExhausted() {
        return totalTicks >= maxTotalTicks;
    }

    /**
     * Advances the total tick counter by one and returns {@code true} if the budget is still
     * available to process this tick.
     */
    public boolean beginTick() {
        if (totalTicks >= maxTotalTicks) {
            return false;
        }
        totalTicks++;
        return true;
    }

    /**
     * Selects {@code entityId} as the active drop for this tick. Resets per-drop counters if
     * switching to a new drop; otherwise increments {@code ticksOnCurrentDrop}.
     *
     * @return {@code true} if the current drop just exceeded {@code maxTicksPerDrop} and was skipped
     */
    public boolean recordTarget(int entityId) {
        if (currentDropEntityId == null || currentDropEntityId != entityId) {
            currentDropEntityId = entityId;
            ticksOnCurrentDrop = 0;
            arrivedWithoutPickupCount = 0;
            return false;
        }
        ticksOnCurrentDrop++;
        if (ticksOnCurrentDrop >= maxTicksPerDrop) {
            skipCurrentDrop();
            return true;
        }
        return false;
    }

    /**
     * Records a locomotion {@code FAILED} outcome for the current drop and skips it individually.
     */
    public void recordNavigationFailed() {
        skipCurrentDrop();
    }

    /**
     * Records a locomotion {@code ARRIVED} outcome while the drop is still outside pickup range.
     *
     * @return {@code true} if the drop reached {@code maxArrivedOutsidePickup} and was skipped
     */
    public boolean recordArrivedOutsidePickup() {
        arrivedWithoutPickupCount++;
        if (arrivedWithoutPickupCount >= maxArrivedOutsidePickup) {
            skipCurrentDrop();
            return true;
        }
        return false;
    }

    /**
     * Marks the active drop (if any) as skipped and clears per-drop tracking counters.
     */
    public void skipCurrentDrop() {
        if (currentDropEntityId != null) {
            skippedDropIds.add(currentDropEntityId);
        }
        currentDropEntityId = null;
        ticksOnCurrentDrop = 0;
        arrivedWithoutPickupCount = 0;
    }
}

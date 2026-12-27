package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DropCollectionTrackerTest {

    @Test
    void navigationFailureSkipsOnlyFailedDropAndAllowsContinuing() {
        DropCollectionTracker tracker = new DropCollectionTracker(60, 120);

        assertTrue(tracker.beginTick());
        assertFalse(tracker.recordTarget(101));
        tracker.recordNavigationFailed();

        assertTrue(tracker.isSkipped(101));
        assertEquals(1, tracker.skippedDropsCount());
        assertNull(tracker.currentDropEntityId());

        // Next reachable drop (102) can still be targeted and collected.
        assertTrue(tracker.beginTick());
        assertFalse(tracker.isSkipped(102));
        assertFalse(tracker.recordTarget(102));
        assertEquals(102, tracker.currentDropEntityId());
        assertEquals(2, tracker.totalTicks());
    }

    @Test
    void perDropTimeoutSkipsStuckDropWithoutExhaustingTotalBudget() {
        DropCollectionTracker tracker = new DropCollectionTracker(3, 20);

        // First tick selects drop 201 (ticksOnCurrentDrop = 0).
        assertTrue(tracker.beginTick());
        assertFalse(tracker.recordTarget(201));
        // Ticks 1 and 2 still within budget.
        assertTrue(tracker.beginTick());
        assertFalse(tracker.recordTarget(201));
        assertTrue(tracker.beginTick());
        assertFalse(tracker.recordTarget(201));
        // Next tick reaches maxTicksPerDrop (3) and skips drop 201.
        assertTrue(tracker.beginTick());
        assertTrue(tracker.recordTarget(201));

        assertTrue(tracker.isSkipped(201));
        assertEquals(1, tracker.skippedDropsCount());
        assertFalse(tracker.isTotalBudgetExhausted());

        // Drop 202 is immediately eligible on the next tick.
        assertTrue(tracker.beginTick());
        assertFalse(tracker.recordTarget(202));
        assertEquals(202, tracker.currentDropEntityId());
    }

    @Test
    void arrivedOutsidePickupSkipsAfterTwoAttempts() {
        DropCollectionTracker tracker = new DropCollectionTracker(60, 120);

        assertTrue(tracker.beginTick());
        assertFalse(tracker.recordTarget(301));
        // First ARRIVED outside pickup range gives locomotion one retry.
        assertFalse(tracker.recordArrivedOutsidePickup());
        assertFalse(tracker.isSkipped(301));

        // Second ARRIVED outside pickup range skips drop 301.
        assertTrue(tracker.recordArrivedOutsidePickup());
        assertTrue(tracker.isSkipped(301));
        assertEquals(1, tracker.skippedDropsCount());
        assertNull(tracker.currentDropEntityId());
    }

    @Test
    void totalBudgetStopsCollectionEvenIfDropsRemain() {
        DropCollectionTracker tracker = new DropCollectionTracker(10, 2);

        assertTrue(tracker.beginTick());
        assertTrue(tracker.beginTick());
        assertFalse(tracker.beginTick());
        assertTrue(tracker.isTotalBudgetExhausted());
    }
}

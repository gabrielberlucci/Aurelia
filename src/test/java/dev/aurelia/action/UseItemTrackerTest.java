package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UseItemTrackerTest {

    @Test
    void validatesHoldTicksAndHand() {
        assertEquals(0, UseItemTracker.validateHoldTicks(0));
        assertEquals(200, UseItemTracker.validateHoldTicks(200));
        assertThrows(IllegalArgumentException.class, () -> UseItemTracker.validateHoldTicks(-1));
        assertThrows(IllegalArgumentException.class, () -> UseItemTracker.validateHoldTicks(201));

        assertEquals("main", UseItemTracker.normalizeHand(null));
        assertEquals("main", UseItemTracker.normalizeHand("MAIN_HAND"));
        assertEquals("off", UseItemTracker.normalizeHand("offhand"));
        assertThrows(IllegalArgumentException.class, () -> UseItemTracker.normalizeHand("feet"));
    }

    @Test
    void instantUseCompletesImmediately() {
        UseItemTracker tracker = new UseItemTracker(0, true);
        assertTrue(tracker.isInstant());
        UseItemTracker.StepResult step = tracker.advance(false);
        assertEquals(UseItemTracker.State.COMPLETED, step.state());
        assertFalse(step.completedEarly());
        assertFalse(step.shouldRelease());
        assertFalse(step.shouldStop());
    }

    @Test
    void holdUseReleasesOnTargetTick() {
        UseItemTracker tracker = new UseItemTracker(3, true);
        assertEquals(UseItemTracker.State.RUNNING, tracker.advance(true).state());
        assertEquals(UseItemTracker.State.RUNNING, tracker.advance(true).state());
        UseItemTracker.StepResult done = tracker.advance(true);
        assertEquals(UseItemTracker.State.COMPLETED, done.state());
        assertFalse(done.completedEarly());
        assertTrue(done.shouldRelease());
        assertFalse(done.shouldStop());
        assertEquals(3, done.elapsedTicks());
    }

    @Test
    void holdUseStopsWhenReleaseOnCompleteIsFalse() {
        UseItemTracker tracker = new UseItemTracker(2, false);
        assertEquals(UseItemTracker.State.RUNNING, tracker.advance(true).state());
        UseItemTracker.StepResult done = tracker.advance(true);
        assertEquals(UseItemTracker.State.COMPLETED, done.state());
        assertFalse(done.shouldRelease());
        assertTrue(done.shouldStop());
    }

    @Test
    void detectsEarlyNaturalCompletionAndCancel() {
        UseItemTracker tracker = new UseItemTracker(20, true);
        assertEquals(UseItemTracker.State.RUNNING, tracker.advance(true).state());
        UseItemTracker.StepResult early = tracker.advance(false);
        assertEquals(UseItemTracker.State.COMPLETED, early.state());
        assertTrue(early.completedEarly());
        assertFalse(early.shouldRelease());
        assertFalse(early.shouldStop());
        assertEquals(2, early.elapsedTicks());

        UseItemTracker cancelled = new UseItemTracker(10, true);
        cancelled.cancel();
        assertTrue(cancelled.isFinished());
    }
}

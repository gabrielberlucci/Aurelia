package dev.aurelia.locomotion;

import dev.aurelia.locomotion.PathGrid.CellType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocomotionGuardTest {

    @Test
    void classifiesGeometryThresholdsAndSpecialBlocks() {
        // Priority flags
        assertEquals(CellType.PORTAL, BlockGeometryClassifier.classify(
                true, true, true, true, true, true, false, true, true, false, 1.5));
        assertEquals(CellType.HAZARD, BlockGeometryClassifier.classify(
                false, true, true, true, false, true, false, true, false, false, 0.5));
        assertEquals(CellType.CLIMBABLE, BlockGeometryClassifier.classify(
                false, false, true, false, false, false, false, false, false, false, 1.0));
        assertEquals(CellType.WATER, BlockGeometryClassifier.classify(
                false, false, false, true, false, false, false, false, false, false, 0.0));
        assertEquals(CellType.HAZARD, BlockGeometryClassifier.classify(
                false, false, false, true, true, false, false, false, false, false, 0.0));

        // Doors & fence gates
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, true, true, true, false, false, 1.0));
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, true, true, false, false, false, 1.0));
        assertEquals(CellType.DOOR_CLOSED, BlockGeometryClassifier.classify(
                false, false, false, false, false, true, false, true, false, false, 1.0));
        assertEquals(CellType.SOLID, BlockGeometryClassifier.classify(
                false, false, false, false, false, true, false, false, false, false, 1.0));
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, true, true, 1.5));
        assertEquals(CellType.DOOR_CLOSED, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, true, false, 1.5));

        // Collision maxY bands
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, Double.NEGATIVE_INFINITY));
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, Double.NaN));
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 0.0625)); // carpet
        assertEquals(CellType.OPEN, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 0.15)); // threshold
        assertEquals(CellType.PARTIAL_STEP, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 0.5)); // bottom slab
        assertEquals(CellType.PARTIAL_STEP, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 0.60)); // threshold
        assertEquals(CellType.SOLID, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 1.0));
        assertEquals(CellType.SOLID, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 1.05));
        assertEquals(CellType.TALL_SOLID, BlockGeometryClassifier.classify(
                false, false, false, false, false, false, false, false, false, false, 1.5)); // fence/wall
    }

    @Test
    void hoverRoutingNeverTreatsSwimmingOrClimbingAsAirborne() {
        // Swimming in water with a hover-capable jetpack: onGround() is false, but water must
        // use grounded/swim routing (hover treats water as a hazard and fails planning).
        assertFalse(FlightMode.isAirborneForHoverRouting(
                true, false, false, false, true, false));
        assertFalse(FlightMode.isAirborneForHoverRouting(
                true, true, false, false, true, false));
        // Climbing a ladder with a jetpack equipped must also stay on grounded routing.
        assertFalse(FlightMode.isAirborneForHoverRouting(
                true, false, false, false, false, true));
        // Explicit hover ability in water is still not treated as airborne routing.
        assertFalse(FlightMode.isAirborneForHoverRouting(
                true, false, true, false, true, false));
        // Genuinely airborne (jumping/falling/flying) still uses hover routing when available.
        assertTrue(FlightMode.isAirborneForHoverRouting(
                true, false, false, false, false, false));
        assertTrue(FlightMode.isAirborneForHoverRouting(
                true, false, true, true, false, false));
        assertTrue(FlightMode.isAirborneForHoverRouting(
                true, true, false, true, false, false));
        // No hover provider or standing on ground stays grounded.
        assertFalse(FlightMode.isAirborneForHoverRouting(
                false, false, false, false, false, false));
        assertFalse(FlightMode.isAirborneForHoverRouting(
                true, false, false, true, false, false));
    }

    @Test
    void groundProgressTrackerDetectsBouncingCirclingAndJumpingInPlace() {
        // Jumping in place (same X/Z) triggers horizontal stuck within 20 ticks
        GroundProgressTracker jumpTracker = new GroundProgressTracker();
        jumpTracker.reset(0.0, 0.0, 10.0);
        boolean jumpStuck = false;
        for (int i = 0; i < 25; i++) {
            double dist = (i % 6 < 3) ? 9.8 : 10.0;
            if (jumpTracker.recordTick(0.0, 0.0, dist, false)) {
                jumpStuck = true;
                break;
            }
        }
        assertTrue(jumpStuck);

        // Bouncing back and forth (moves > 0.25 horizontally each check, but no goal progress)
        GroundProgressTracker bounceTracker = new GroundProgressTracker();
        bounceTracker.reset(0.0, 0.0, 10.0);
        boolean bounceStuck = false;
        for (int i = 1; i <= 45; i++) {
            double x = (i % 10 < 5) ? 1.0 : 0.0;
            double dist = 10.0 - x;
            if (bounceTracker.recordTick(x, 0.0, dist, false)) {
                bounceStuck = true;
                break;
            }
        }
        assertTrue(bounceStuck);

        // Circling around a fixed-radius pillar fails goal progress
        GroundProgressTracker circleTracker = new GroundProgressTracker();
        circleTracker.reset(2.0, 0.0, 8.0);
        boolean circleStuck = false;
        for (int i = 1; i <= 45; i++) {
            double angle = i * 0.4;
            double x = 2.0 * Math.cos(angle);
            double z = 2.0 * Math.sin(angle);
            double dist = Math.hypot(10.0 - x, 0.0 - z);
            if (circleTracker.recordTick(x, z, dist, false)) {
                circleStuck = true;
                break;
            }
        }
        assertTrue(circleStuck);
    }

    @Test
    void groundProgressTrackerAllowsRealProgressAndBusyBlockWork() {
        GroundProgressTracker tracker = new GroundProgressTracker();
        tracker.reset(0.0, 0.0, 20.0);

        // Breaking/opening blocks pauses stuck detection
        for (int i = 0; i < 60; i++) {
            assertFalse(tracker.recordTick(0.0, 0.0, 20.0, true));
        }

        // Steady forward walk toward goal never triggers stuck
        double x = 0.0;
        for (int i = 1; i <= 60; i++) {
            x += 0.2;
            assertFalse(tracker.recordTick(x, 0.0, Math.max(0.0, 20.0 - x), false));
        }
    }

    @Test
    void partialPathGuardEnforcesSegmentCapStagnationAndLoopDetection() {
        // Segment cap (8 allowed, 9th rejected)
        PartialPathGuard capGuard = new PartialPathGuard();
        for (int i = 1; i <= PartialPathGuard.MAX_PARTIAL_SEGMENTS; i++) {
            assertTrue(capGuard.recordPartialSegment(i * 5.0, 64.0, 0.0, 100.0 - i * 5.0).allowed());
        }
        var overCap = capGuard.recordPartialSegment(45.0, 64.0, 0.0, 55.0);
        assertFalse(overCap.allowed());
        assertEquals("partial_path_limit", overCap.reasonCode());

        // Stagnation after 2 consecutive non-progress segments
        PartialPathGuard stagGuard = new PartialPathGuard();
        assertTrue(stagGuard.recordPartialSegment(5.0, 64.0, 0.0, 20.0).allowed());
        assertTrue(stagGuard.recordPartialSegment(8.0, 64.0, 5.0, 19.2).allowed()); // stagnant #1
        var stagnant = stagGuard.recordPartialSegment(12.0, 64.0, 8.0, 19.0); // stagnant #2
        assertFalse(stagnant.allowed());
        assertEquals("partial_path_no_progress", stagnant.reasonCode());

        // Slow cumulative improvement across 2 segments resets stagnation
        PartialPathGuard slowGuard = new PartialPathGuard();
        assertTrue(slowGuard.recordPartialSegment(5.0, 64.0, 0.0, 20.0).allowed());
        assertTrue(slowGuard.recordPartialSegment(6.0, 64.0, 2.0, 19.2).allowed()); // -0.8 (stagnant #1)
        assertTrue(slowGuard.recordPartialSegment(7.0, 64.0, 0.0, 18.4).allowed()); // -1.6 from best (resets!)
        assertEquals(0, slowGuard.stagnantSegments());

        // Endpoint loop detection
        PartialPathGuard loopGuard = new PartialPathGuard();
        assertTrue(loopGuard.recordPartialSegment(5.0, 64.0, 0.0, 20.0).allowed());
        assertTrue(loopGuard.recordPartialSegment(10.0, 64.0, 4.0, 19.5).allowed());
        var looped = loopGuard.recordPartialSegment(5.4, 64.0, 0.3, 19.8);
        assertFalse(looped.allowed());
        assertEquals("partial_path_loop", looped.reasonCode());
    }
}

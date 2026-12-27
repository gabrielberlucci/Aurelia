package dev.aurelia.adapter.flight;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JetpackFlightSupportTest {

    @Test
    void computesClampedFuelRatios() {
        assertEquals(0.0, JetpackFlightSupport.computeFuelRatio(0, 1000));
        assertEquals(0.0, JetpackFlightSupport.computeFuelRatio(500, 0));
        assertEquals(0.5, JetpackFlightSupport.computeFuelRatio(500, 1000));
        assertEquals(1.0, JetpackFlightSupport.computeFuelRatio(1500, 1000));
    }

    @Test
    void enforcesLandingReserveRatioPolicy() {
        assertTrue(JetpackFlightSupport.canTakeOffOrAscend(0.50, 0.15));
        assertFalse(JetpackFlightSupport.requiresControlledDescent(0.50, 0.15));

        assertFalse(JetpackFlightSupport.canTakeOffOrAscend(0.15, 0.15));
        assertTrue(JetpackFlightSupport.requiresControlledDescent(0.15, 0.15));

        // Reserve ratio is clamped to [0.05, 0.50]
        assertTrue(JetpackFlightSupport.canTakeOffOrAscend(0.60, 0.90));
        assertFalse(JetpackFlightSupport.canTakeOffOrAscend(0.04, 0.01));
    }

    @Test
    void computesNormalHoverAndControlledLandingDescentVectors() {
        // Above reserve, ascending toward target
        JetpackFlightSupport.ThrustResult climb = JetpackFlightSupport.computeThrustVector(
                4.0, 3.0, 0.0, false, true, 0.80, 0.15, 0.42, 0.40
        );
        assertTrue(climb.vy() > 0.0);
        assertTrue(climb.vx() > 0.0);
        assertTrue(climb.consumingFuel());
        assertFalse(climb.landingDescent());

        // Above reserve, hovering at target height
        JetpackFlightSupport.ThrustResult hover = JetpackFlightSupport.computeThrustVector(
                0.0, 0.0, 0.0, false, true, 0.80, 0.15, 0.42, 0.40
        );
        assertEquals(0.0, hover.vy(), 1.0e-6);
        assertTrue(hover.consumingFuel());
        assertFalse(hover.landingDescent());

        // Below reserve while airborne -> controlled descent
        JetpackFlightSupport.ThrustResult descent = JetpackFlightSupport.computeThrustVector(
                2.0, 5.0, 0.0, false, true, 0.10, 0.15, 0.42, 0.40
        );
        assertEquals(JetpackFlightSupport.CONTROLLED_DESCENT_VY, descent.vy(), 1.0e-6);
        assertTrue(descent.consumingFuel());
        assertTrue(descent.landingDescent());

        // Below reserve on ground -> refuses takeoff
        JetpackFlightSupport.ThrustResult grounded = JetpackFlightSupport.computeThrustVector(
                0.0, 4.0, 0.0, true, true, 0.10, 0.15, 0.42, 0.40
        );
        assertEquals(0.0, grounded.vy(), 1.0e-6);
        assertFalse(grounded.consumingFuel());
        assertFalse(grounded.landingDescent());

        // Completely empty while airborne -> emergency descent without consuming fuel
        JetpackFlightSupport.ThrustResult empty = JetpackFlightSupport.computeThrustVector(
                2.0, 4.0, 0.0, false, true, 0.0, 0.15, 0.42, 0.40
        );
        assertEquals(JetpackFlightSupport.EMERGENCY_DESCENT_VY, empty.vy(), 1.0e-6);
        assertFalse(empty.consumingFuel());
        assertTrue(empty.landingDescent());
    }
}

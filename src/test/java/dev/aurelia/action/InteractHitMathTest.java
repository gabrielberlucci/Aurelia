package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class InteractHitMathTest {

    @Test
    void returnsFaceCenterWhenHitOffsetOmitted() {
        InteractHitMath.HitPoint up = InteractHitMath.computeHitLocation(10, 64, -5, "up", null, null, null);
        assertEquals(10.5, up.x(), 1e-9);
        assertEquals(65.0, up.y(), 1e-9);
        assertEquals(-4.5, up.z(), 1e-9);

        InteractHitMath.HitPoint north = InteractHitMath.computeHitLocation(10, 64, -5, "north", null, null, null);
        assertEquals(10.5, north.x(), 1e-9);
        assertEquals(64.5, north.y(), 1e-9);
        assertEquals(-5.0, north.z(), 1e-9);

        InteractHitMath.HitPoint east = InteractHitMath.computeHitLocation(10, 64, -5, "east", null, null, null);
        assertEquals(11.0, east.x(), 1e-9);
        assertEquals(64.5, east.y(), 1e-9);
        assertEquals(-4.5, east.z(), 1e-9);

        InteractHitMath.HitPoint down = InteractHitMath.computeHitLocation(10, 64, -5, "down", null, null, null);
        assertEquals(10.5, down.x(), 1e-9);
        assertEquals(64.0, down.y(), 1e-9);
        assertEquals(-4.5, down.z(), 1e-9);
    }

    @Test
    void computesExactSubBlockCoordinatesWhenHitOffsetProvided() {
        InteractHitMath.HitPoint pt = InteractHitMath.computeHitLocation(10, 64, -5, "north", 0.5, 0.5, 0.1);
        assertEquals(10.5, pt.x(), 1e-9);
        assertEquals(64.5, pt.y(), 1e-9);
        assertEquals(-4.9, pt.z(), 1e-9);

        InteractHitMath.HitPoint minCorner = InteractHitMath.computeHitLocation(0, 0, 0, "up", 0.0, 0.0, 0.0);
        assertEquals(0.0, minCorner.x(), 1e-9);
        assertEquals(0.0, minCorner.y(), 1e-9);
        assertEquals(0.0, minCorner.z(), 1e-9);

        InteractHitMath.HitPoint maxCorner = InteractHitMath.computeHitLocation(1, 2, 3, "up", 1.0, 1.0, 1.0);
        assertEquals(2.0, maxCorner.x(), 1e-9);
        assertEquals(3.0, maxCorner.y(), 1e-9);
        assertEquals(4.0, maxCorner.z(), 1e-9);
    }

    @Test
    void rejectsOutOfRangeAndNonFiniteOffsets() {
        assertThrows(IllegalArgumentException.class, () -> InteractHitMath.validateHitOffset(1.5, 0.5, 0.5));
        assertThrows(IllegalArgumentException.class, () -> InteractHitMath.validateHitOffset(-0.01, 0.5, 0.5));
        assertThrows(IllegalArgumentException.class, () -> InteractHitMath.validateHitOffset(0.5, Double.NaN, 0.5));
        assertThrows(IllegalArgumentException.class, () -> InteractHitMath.validateHitOffset(0.5, 0.5, Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> InteractHitMath.computeHitLocation(0, 0, 0, "up", 0.5, null, 0.5));
    }
}

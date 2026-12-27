package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LookMathTest {

    @Test
    void normalizeYawWrapsToMinecraftRange() {
        assertEquals(0.0F, LookMath.normalizeYaw(0.0), 1e-4);
        assertEquals(0.0F, LookMath.normalizeYaw(360.0), 1e-4);
        assertEquals(-180.0F, LookMath.normalizeYaw(180.0), 1e-4);
        assertEquals(-180.0F, LookMath.normalizeYaw(-180.0), 1e-4);
        assertEquals(-90.0F, LookMath.normalizeYaw(270.0), 1e-4);
        assertEquals(90.0F, LookMath.normalizeYaw(-270.0), 1e-4);
        assertEquals(0.0F, LookMath.normalizeYaw(Double.NaN), 1e-4);
    }

    @Test
    void clampPitchRespectsVerticalBounds() {
        assertEquals(90.0F, LookMath.clampPitch(120.0), 1e-4);
        assertEquals(-90.0F, LookMath.clampPitch(-120.0), 1e-4);
        assertEquals(22.5F, LookMath.clampPitch(22.5), 1e-4);
        assertEquals(0.0F, LookMath.clampPitch(Double.POSITIVE_INFINITY), 1e-4);
    }

    @Test
    void computeAnglesMatchesCardinalDirections() {
        // South (+Z) -> yaw 0
        LookMath.LookAngles south = LookMath.computeAngles(0, 64, 0, 0, 64, 10);
        assertEquals(0.0F, south.yaw(), 1e-3);
        assertEquals(0.0F, south.pitch(), 1e-3);
        assertEquals(10.0, south.distance(), 1e-4);

        // West (-X) -> yaw +90
        LookMath.LookAngles west = LookMath.computeAngles(0, 64, 0, -5, 64, 0);
        assertEquals(90.0F, west.yaw(), 1e-3);
        assertEquals(0.0F, west.pitch(), 1e-3);

        // East (+X) -> yaw -90
        LookMath.LookAngles east = LookMath.computeAngles(0, 64, 0, 5, 64, 0);
        assertEquals(-90.0F, east.yaw(), 1e-3);
        assertEquals(0.0F, east.pitch(), 1e-3);

        // North (-Z) -> yaw -180
        LookMath.LookAngles north = LookMath.computeAngles(0, 64, 0, 0, 64, -5);
        assertEquals(-180.0F, north.yaw(), 1e-3);
        assertEquals(0.0F, north.pitch(), 1e-3);

        // Straight up (+Y) -> pitch -90; straight down (-Y) -> pitch +90
        assertEquals(-90.0F, LookMath.computeAngles(0, 64, 0, 0, 74, 0).pitch(), 1e-3);
        assertEquals(90.0F, LookMath.computeAngles(0, 64, 0, 0, 54, 0).pitch(), 1e-3);
    }

    @Test
    void computeAnglesHandlesZeroDistance() {
        LookMath.LookAngles zero = LookMath.computeAngles(1, 2, 3, 1, 2, 3);
        assertEquals(0.0, zero.distance(), 1e-6);
        assertTrue(Float.isFinite(zero.yaw()));
        assertTrue(Float.isFinite(zero.pitch()));
    }

    @Test
    void blockAimPointAppliesFaceOffset() {
        LookMath.Vec3Point up = LookMath.blockAimPoint(10, 64, 20, "up");
        assertEquals(10.5, up.x(), 1e-6);
        assertEquals(65.0, up.y(), 1e-6);
        assertEquals(20.5, up.z(), 1e-6);

        LookMath.Vec3Point north = LookMath.blockAimPoint(10, 64, 20, "north");
        assertEquals(20.0, north.z(), 1e-6);

        LookMath.Vec3Point center = LookMath.blockAimPoint(10, 64, 20, null);
        assertEquals(64.5, center.y(), 1e-6);
    }
}

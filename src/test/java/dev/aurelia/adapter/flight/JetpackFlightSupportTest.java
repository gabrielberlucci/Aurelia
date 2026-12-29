package dev.aurelia.adapter.flight;

import dev.aurelia.locomotion.FlightMode;
import dev.aurelia.provider.FlightHierarchy;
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
    void computesGravityCompensatedHoverAndControlledLandingDescentVectors() {
        // Above reserve, ascending toward target
        JetpackFlightSupport.ThrustResult climb = JetpackFlightSupport.computeThrustVector(
                4.0, 3.0, 0.0, false, true, 0.80, 0.15, 0.48, 0.52
        );
        assertTrue(climb.vy() > JetpackFlightSupport.MINECRAFT_GRAVITY);
        assertTrue(climb.vx() > 0.0);
        assertTrue(climb.consumingFuel());
        assertFalse(climb.landingDescent());
        assertTrue(climb.holdingAscendKey());

        // Above reserve, hovering at exact target height compensates -0.08/tick gravity
        JetpackFlightSupport.ThrustResult hover = JetpackFlightSupport.computeThrustVector(
                0.0, 0.0, 0.0, false, true, 0.80, 0.15, 0.48, 0.52
        );
        assertEquals(JetpackFlightSupport.MINECRAFT_GRAVITY, hover.vy(), 1.0e-6);
        assertTrue(hover.consumingFuel());
        assertFalse(hover.landingDescent());
        assertTrue(hover.holdingAscendKey());

        // Below reserve while airborne -> controlled descent
        JetpackFlightSupport.ThrustResult descent = JetpackFlightSupport.computeThrustVector(
                2.0, 5.0, 0.0, false, true, 0.10, 0.15, 0.48, 0.52
        );
        assertEquals(JetpackFlightSupport.CONTROLLED_DESCENT_VY, descent.vy(), 1.0e-6);
        assertTrue(descent.consumingFuel());
        assertTrue(descent.landingDescent());
        assertFalse(descent.holdingAscendKey());

        // Below reserve on ground -> refuses takeoff
        JetpackFlightSupport.ThrustResult grounded = JetpackFlightSupport.computeThrustVector(
                0.0, 4.0, 0.0, true, true, 0.10, 0.15, 0.48, 0.52
        );
        assertEquals(0.0, grounded.vy(), 1.0e-6);
        assertFalse(grounded.consumingFuel());
        assertFalse(grounded.landingDescent());

        // Completely empty while airborne -> emergency descent without consuming fuel
        JetpackFlightSupport.ThrustResult empty = JetpackFlightSupport.computeThrustVector(
                2.0, 4.0, 0.0, false, true, 0.0, 0.15, 0.48, 0.52
        );
        assertEquals(JetpackFlightSupport.EMERGENCY_DESCENT_VY, empty.vy(), 1.0e-6);
        assertFalse(empty.consumingFuel());
        assertTrue(empty.landingDescent());
    }

    @Test
    void ironAndMekanismJetpackOvercomeGravityAndHoverSmoothlyOver60Ticks() {
        // Test BOTH gravity-before-move and vanilla move-then-gravity simulation orders
        for (boolean gravityBeforeMove : new boolean[]{true, false}) {
            double x = 0.0;
            double y = 64.0;
            double z = 0.0;
            double targetX = 18.0;
            double targetY = 69.0;
            double targetZ = 0.0;
            double fuel = 1.0;

            boolean leftGround = false;
            int groundBouncesAfterLift = 0;

            for (int tick = 0; tick < 60; tick++) {
                boolean onGround = y <= 64.0 + 1e-6;
                if (leftGround && onGround) {
                    groundBouncesAfterLift++;
                }
                JetpackFlightSupport.ThrustResult thrust = JetpackFlightSupport.computeThrustVector(
                        targetX - x, targetY - y, targetZ - z,
                        onGround, true, fuel, 0.15, 0.48, 0.52
                );
                double vx = thrust.vx();
                double vy = thrust.vy();
                double vz = thrust.vz();
                if (gravityBeforeMove) {
                    vy = (vy - JetpackFlightSupport.MINECRAFT_GRAVITY) * JetpackFlightSupport.VERTICAL_DRAG;
                    vx *= JetpackFlightSupport.HORIZONTAL_AIR_DRAG;
                    vz *= JetpackFlightSupport.HORIZONTAL_AIR_DRAG;
                }
                x += vx;
                y = Math.max(64.0, y + vy);
                z += vz;
                if (y > 64.2) {
                    leftGround = true;
                }
                if (thrust.consumingFuel()) {
                    fuel = Math.max(0.0, fuel - 0.002);
                }
            }

            assertTrue(leftGround, "Jetpack must cleanly lift off ground");
            assertEquals(0, groundBouncesAfterLift, "Jetpack must not single-hop bounce back onto ground");
            assertTrue(Math.abs(targetX - x) < 0.6, "Jetpack horizontal cruise should reach target X: x=" + x);
            assertTrue(Math.abs(targetY - y) < 0.35, "Jetpack should stabilize smoothly at target Y: y=" + y);
        }
    }

    @Test
    void mekanismHydrogenChemicalHandlerReflectiveReadAndDrainWorks() {
        MockChemicalHandler tank = new MockChemicalHandler(24_000L, 12_000L);
        JetpackFlightSupport.ChemicalFuelSnapshot before = JetpackFlightSupport.inspectChemicalHandler(tank);
        assertTrue(before.present());
        assertEquals(12_000L, before.stored());
        assertEquals(24_000L, before.capacity());
        assertEquals(0.5, before.ratio(), 1.0e-6);

        long drained = JetpackFlightSupport.extractChemicalFuel(tank, 50L);
        assertEquals(50L, drained);

        JetpackFlightSupport.ChemicalFuelSnapshot after = JetpackFlightSupport.inspectChemicalHandler(tank);
        assertEquals(11_950L, after.stored());
        assertTrue(after.ratio() < before.ratio());
    }

    @Test
    void reflectsPackagePrivateMekanismChemicalAndStrictEnergyHandlersSafely() {
        PublicChemicalHandlerApi privateChem = new PrivateChemicalHandlerImpl(24_000L, 18_000L);
        JetpackFlightSupport.ChemicalFuelSnapshot chemSnap = JetpackFlightSupport.inspectChemicalHandler(privateChem);
        assertTrue(chemSnap.present());
        assertEquals(0.75, chemSnap.ratio(), 1.0e-6);
        assertEquals(10L, JetpackFlightSupport.extractChemicalFuel(privateChem, 10L));
        assertEquals(17_990L, JetpackFlightSupport.inspectChemicalHandler(privateChem).stored());

        PublicStrictEnergyApi privateEnergy = new PrivateStrictEnergyImpl(1_000_000L, 500_000L);
        JetpackFlightSupport.ChemicalFuelSnapshot energySnap = JetpackFlightSupport.inspectStrictEnergyHandler(privateEnergy);
        assertTrue(energySnap.present());
        assertEquals(0.5, energySnap.ratio(), 1.0e-6);
        assertEquals(60L, JetpackFlightSupport.extractStrictEnergy(privateEnergy, 60L));
        assertEquals(499_940L, JetpackFlightSupport.inspectStrictEnergyHandler(privateEnergy).stored());
    }

    @Test
    void creativeFlightKeepsPaceWithHighSpeedFlyingOwner() {
        double companionX = 0.0;
        double companionY = 70.0;
        double ownerX = 14.0;
        double ownerY = 74.0;
        double initialGap = Math.hypot(ownerX - companionX, ownerY - companionY);

        // Simulate owner flying continuously at 0.85 blocks/tick for 50 ticks
        for (int tick = 0; tick < 50; tick++) {
            ownerX += 0.85;
            double[] vel = FlightHierarchy.CreativeFlightProvider.computeVelocity(
                    ownerX - companionX, ownerY - companionY, 0.0);
            companionX += vel[0];
            companionY += vel[1] * 0.6; // emulate Player.travel() vertical damping
        }

        double finalGap = Math.hypot(ownerX - companionX, ownerY - companionY);
        assertTrue(finalGap < initialGap,
                "Creative flight must close distance on a fast-flying owner (initial=" + initialGap + ", final=" + finalGap + ")");
        assertTrue(finalGap < 10.0, "Creative flight should stay closely behind flying owner: finalGap=" + finalGap);
    }

    @Test
    void flightModeResolvesLegacyAllowFlightAndFollowMirroring() {
        assertEquals(FlightMode.GROUND_ONLY, FlightMode.resolve(null, false));
        assertEquals(FlightMode.GROUND_ONLY, FlightMode.resolve("prefer_flight", false));
        assertEquals(FlightMode.AUTO, FlightMode.resolve(null, true));
        assertEquals(FlightMode.PREFER_FLIGHT, FlightMode.resolve("prefer_flight", true));
        assertEquals(FlightMode.GROUND_ONLY, FlightMode.resolve("ground_only", true));

        // Follow mirroring under AUTO
        assertEquals(FlightMode.PREFER_FLIGHT, FlightMode.effectiveForFollow(FlightMode.AUTO, true, 4.0, 0.0));
        assertEquals(FlightMode.PREFER_FLIGHT, FlightMode.effectiveForFollow(FlightMode.AUTO, false, 14.0, 0.0));
        assertEquals(FlightMode.PREFER_FLIGHT, FlightMode.effectiveForFollow(FlightMode.AUTO, false, 5.0, 4.5));
        assertEquals(FlightMode.AUTO, FlightMode.effectiveForFollow(FlightMode.AUTO, false, 5.0, 0.5));

        // Explicit modes are strictly honored
        assertEquals(FlightMode.GROUND_ONLY, FlightMode.effectiveForFollow(FlightMode.GROUND_ONLY, true, 25.0, 10.0));
        assertEquals(FlightMode.PREFER_FLIGHT, FlightMode.effectiveForFollow(FlightMode.PREFER_FLIGHT, false, 3.0, 0.0));
    }

    public enum MockMekanismAction {
        EXECUTE,
        SIMULATE
    }

    public static final class MockChemicalStack {
        private final long amount;

        public MockChemicalStack(long amount) {
            this.amount = amount;
        }

        public long getAmount() {
            return amount;
        }
    }

    public static final class MockChemicalHandler {
        private final long capacity;
        private long stored;

        public MockChemicalHandler(long capacity, long stored) {
            this.capacity = capacity;
            this.stored = stored;
        }

        public int getChemicalTanks() {
            return 1;
        }

        public long getChemicalTankCapacity(int tank) {
            return capacity;
        }

        public MockChemicalStack getChemicalInTank(int tank) {
            return new MockChemicalStack(stored);
        }

        public MockChemicalStack extractChemical(long amount, MockMekanismAction action) {
            long taken = Math.min(amount, stored);
            if (action == MockMekanismAction.EXECUTE) {
                stored -= taken;
            }
            return new MockChemicalStack(taken);
        }
    }

    public interface PublicChemicalHandlerApi {
        int getChemicalTanks();
        long getChemicalTankCapacity(int tank);
        MockChemicalStack getChemicalInTank(int tank);
        MockChemicalStack extractChemical(long amount, MockMekanismAction action);
    }

    private static final class PrivateChemicalHandlerImpl implements PublicChemicalHandlerApi {
        private final long capacity;
        private long stored;

        private PrivateChemicalHandlerImpl(long capacity, long stored) {
            this.capacity = capacity;
            this.stored = stored;
        }

        @Override
        public int getChemicalTanks() {
            return 1;
        }

        @Override
        public long getChemicalTankCapacity(int tank) {
            return capacity;
        }

        @Override
        public MockChemicalStack getChemicalInTank(int tank) {
            return new MockChemicalStack(stored);
        }

        @Override
        public MockChemicalStack extractChemical(long amount, MockMekanismAction action) {
            long taken = Math.min(amount, stored);
            if (action == MockMekanismAction.EXECUTE) {
                stored -= taken;
            }
            return new MockChemicalStack(taken);
        }
    }

    public interface PublicStrictEnergyApi {
        int getEnergyContainerCount();
        long getMaxEnergy(int container);
        long getEnergy(int container);
        long extractEnergy(long amount, MockMekanismAction action);
    }

    private static final class PrivateStrictEnergyImpl implements PublicStrictEnergyApi {
        private final long capacity;
        private long stored;

        private PrivateStrictEnergyImpl(long capacity, long stored) {
            this.capacity = capacity;
            this.stored = stored;
        }

        @Override
        public int getEnergyContainerCount() {
            return 1;
        }

        @Override
        public long getMaxEnergy(int container) {
            return capacity;
        }

        @Override
        public long getEnergy(int container) {
            return stored;
        }

        @Override
        public long extractEnergy(long amount, MockMekanismAction action) {
            long taken = Math.min(amount, stored);
            if (action == MockMekanismAction.EXECUTE) {
                stored -= taken;
            }
            return taken;
        }
    }
}

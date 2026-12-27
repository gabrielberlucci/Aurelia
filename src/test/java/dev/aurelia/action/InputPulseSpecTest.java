package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InputPulseSpecTest {

    @Test
    void validatesBoundsAndEmptyInputs() {
        assertThrows(IllegalArgumentException.class,
                () -> InputPulseSpec.validate(false, false, false, 0.0, 0.0, 5));
        assertThrows(IllegalArgumentException.class,
                () -> InputPulseSpec.validate(true, false, false, 0.0, 0.0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> InputPulseSpec.validate(true, false, false, 0.0, 0.0, 101));
        assertThrows(IllegalArgumentException.class,
                () -> InputPulseSpec.validate(false, false, false, 1.5, 0.0, 5));
        assertThrows(IllegalArgumentException.class,
                () -> InputPulseSpec.validate(false, false, false, 0.0, -1.5, 5));
    }

    @Test
    void defaultsDurationAndSuppressesSprintWhileSneaking() {
        InputPulseSpec pureJump = InputPulseSpec.validate(true, false, false, 0.0, 0.0, null);
        assertEquals(1, pureJump.durationTicks());
        assertTrue(pureJump.jump());

        InputPulseSpec sneakSprint = InputPulseSpec.validate(false, true, true, 0.0, 0.0, null);
        assertEquals(5, sneakSprint.durationTicks());
        assertTrue(sneakSprint.sneak());
        assertFalse(sneakSprint.sprint());
    }

    @Test
    void computesDirectionalVelocityAndCapsDiagonalSpeed() {
        // Yaw 0 = south (+Z)
        InputPulseSpec.MotionXZ south = InputPulseSpec.horizontalVelocity(0.0F, 1.0, 0.0, false, false);
        assertEquals(0.0, south.x(), 1e-5);
        assertEquals(InputPulseSpec.WALK_SPEED, south.z(), 1e-5);

        // Diagonal speed capped to SNEAK_SPEED
        InputPulseSpec.MotionXZ diag = InputPulseSpec.horizontalVelocity(0.0F, 1.0, 1.0, true, true);
        assertEquals(InputPulseSpec.SNEAK_SPEED, Math.hypot(diag.x(), diag.z()), 1e-5);

        // Sprint speed faster than walk
        InputPulseSpec.MotionXZ sprint = InputPulseSpec.horizontalVelocity(-90.0F, 1.0, 0.0, false, true);
        assertEquals(InputPulseSpec.SPRINT_SPEED, sprint.x(), 1e-5);
        assertEquals(0.0, sprint.z(), 1e-5);
    }

    @Test
    void detectsElevatorOrTravelAnchorTeleports() {
        assertFalse(InputPulseSpec.isTeleported(1.2, 1.25));
        assertTrue(InputPulseSpec.isTeleported(2.0, 0.0));
        assertTrue(InputPulseSpec.isTeleported(0.0, 4.0));
        assertTrue(InputPulseSpec.isTeleported(0.0, -3.5));
    }
}

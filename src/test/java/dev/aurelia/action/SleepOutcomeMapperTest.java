package dev.aurelia.action;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SleepOutcomeMapperTest {

    @Test
    void mapsEveryVanillaBedSleepingProblem() {
        assertEquals(SleepOutcomeMapper.CODE_BED_EXPLODES_DIMENSION,
                SleepOutcomeMapper.fromBedProblemName("NOT_POSSIBLE_HERE").code());
        assertEquals(SleepOutcomeMapper.CODE_NOT_NIGHT_OR_STORM,
                SleepOutcomeMapper.fromBedProblemName("NOT_POSSIBLE_NOW").code());
        assertEquals(SleepOutcomeMapper.CODE_BED_UNREACHABLE,
                SleepOutcomeMapper.fromBedProblemName("TOO_FAR_AWAY").code());
        assertEquals(SleepOutcomeMapper.CODE_BED_OBSTRUCTED,
                SleepOutcomeMapper.fromBedProblemName("OBSTRUCTED").code());
        assertEquals(SleepOutcomeMapper.CODE_MONSTERS_NEARBY,
                SleepOutcomeMapper.fromBedProblemName("NOT_SAFE").code());
        assertEquals(SleepOutcomeMapper.CODE_SLEEP_BLOCKED,
                SleepOutcomeMapper.fromBedProblemName("OTHER_PROBLEM").code());
        assertEquals(SleepOutcomeMapper.CODE_SLEEP_BLOCKED,
                SleepOutcomeMapper.fromBedProblemName("UNKNOWN_MODDED").code());
        assertEquals(SleepOutcomeMapper.CODE_SLEEP_BLOCKED,
                SleepOutcomeMapper.fromBedProblemName(null).code());
    }

    @Test
    void preCheckHelpersReturnClearCodesAndMessages() {
        assertEquals(SleepOutcomeMapper.CODE_BED_OCCUPIED, SleepOutcomeMapper.bedOccupied().code());
        assertEquals(SleepOutcomeMapper.CODE_BED_EXPLODES_DIMENSION, SleepOutcomeMapper.bedExplodesDimension().code());
        assertEquals(SleepOutcomeMapper.CODE_NO_BED_FOUND, SleepOutcomeMapper.noBedFound(16).code());
        assertFalse(SleepOutcomeMapper.noBedFound(16).message().isBlank());
        assertEquals(SleepOutcomeMapper.CODE_NOT_A_BED, SleepOutcomeMapper.notABed().code());
        assertEquals(SleepOutcomeMapper.CODE_BED_UNREACHABLE, SleepOutcomeMapper.bedUnreachable("").code());
    }
}

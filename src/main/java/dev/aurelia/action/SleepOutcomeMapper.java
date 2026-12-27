package dev.aurelia.action;

import java.util.Locale;

/**
 * Pure-Java mapper converting vanilla {@code Player.BedSleepingProblem} enum names and
 * bed pre-check conditions into stable, machine-readable API error codes and messages.
 */
public final class SleepOutcomeMapper {

    public static final String CODE_NOT_NIGHT_OR_STORM = "not_night_or_storm";
    public static final String CODE_MONSTERS_NEARBY = "monsters_nearby";
    public static final String CODE_BED_OBSTRUCTED = "bed_obstructed";
    public static final String CODE_BED_OCCUPIED = "bed_occupied";
    public static final String CODE_BED_EXPLODES_DIMENSION = "bed_explodes_dimension";
    public static final String CODE_BED_UNREACHABLE = "bed_unreachable";
    public static final String CODE_NO_BED_FOUND = "no_bed_found";
    public static final String CODE_NOT_A_BED = "not_a_bed";
    public static final String CODE_SLEEP_BLOCKED = "sleep_blocked";

    private SleepOutcomeMapper() {
    }

    /**
     * Maps a {@code Player.BedSleepingProblem#name()} value to a wire-contract outcome.
     */
    public static SleepOutcome fromBedProblemName(String enumName) {
        if (enumName == null || enumName.isBlank()) {
            return new SleepOutcome(CODE_SLEEP_BLOCKED, "Cannot sleep in this bed right now.");
        }
        return switch (enumName.trim().toUpperCase(Locale.ROOT)) {
            case "NOT_POSSIBLE_HERE" -> bedExplodesDimension();
            case "NOT_POSSIBLE_NOW" -> new SleepOutcome(
                    CODE_NOT_NIGHT_OR_STORM,
                    "You can only sleep at night or during thunderstorms."
            );
            case "TOO_FAR_AWAY" -> bedUnreachable("Bed is too far away to sleep in.");
            case "OBSTRUCTED" -> new SleepOutcome(
                    CODE_BED_OBSTRUCTED,
                    "This bed is obstructed."
            );
            case "NOT_SAFE" -> new SleepOutcome(
                    CODE_MONSTERS_NEARBY,
                    "You may not rest now; there are monsters nearby."
            );
            case "OTHER_PROBLEM" -> new SleepOutcome(
                    CODE_SLEEP_BLOCKED,
                    "Cannot sleep right now."
            );
            default -> new SleepOutcome(
                    CODE_SLEEP_BLOCKED,
                    "Cannot sleep right now (" + enumName.trim() + ")."
            );
        };
    }

    public static SleepOutcome bedExplodesDimension() {
        return new SleepOutcome(
                CODE_BED_EXPLODES_DIMENSION,
                "Beds cannot be used to sleep in this dimension and would explode."
        );
    }

    public static SleepOutcome bedOccupied() {
        return new SleepOutcome(CODE_BED_OCCUPIED, "This bed is already occupied.");
    }

    public static SleepOutcome noBedFound(int radius) {
        return new SleepOutcome(CODE_NO_BED_FOUND, "No free bed found within " + radius + " blocks.");
    }

    public static SleepOutcome notABed() {
        return new SleepOutcome(CODE_NOT_A_BED, "Target block is not a bed.");
    }

    public static SleepOutcome bedUnreachable(String detail) {
        return new SleepOutcome(
                CODE_BED_UNREACHABLE,
                (detail == null || detail.isBlank()) ? "Could not reach the bed." : detail
        );
    }

    public record SleepOutcome(String code, String message) {
    }
}

package dev.aurelia.action;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java reach failure diagnostics shared by placement/mining/interaction actions so offline
 * fixtures and the live Minecraft actions emit the same structured contract.
 */
public final class ReachDiagnostics {

    public static final double SURVIVAL_REACH = 4.5;
    public static final int MAX_REACH_RETRIES = 4;
    public static final double REACH_TOLERANCE = 0.35;

    private ReachDiagnostics() {
    }

    public static String mapNavigationFailureCode(@Nullable String outcomeCode) {
        if (outcomeCode == null || outcomeCode.isBlank()) {
            return "target_unreachable";
        }
        if ("trapped_in_enclosure".equals(outcomeCode) || "out_of_reach".equals(outcomeCode)) {
            return outcomeCode;
        }
        return "target_unreachable";
    }

    public static boolean shouldStopReachRetries(int retries) {
        return retries >= MAX_REACH_RETRIES;
    }

    public static Map<String, Object> diagnosticPayload(
            String code,
            String reason,
            double distance,
            double maxReach,
            @Nullable Map<String, Object> targetPos,
            @Nullable Map<String, Object> blockage
    ) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("ok", false);
        details.put("error", code);
        details.put("reason", reason);
        details.put("distance", round2(distance));
        details.put("max_reach", maxReach);
        details.put("target_pos", targetPos);
        details.put("blockage", blockage);
        return details;
    }

    public static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}

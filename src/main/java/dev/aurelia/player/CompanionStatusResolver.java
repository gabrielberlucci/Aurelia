package dev.aurelia.player;

/**
 * Pure-Java layered status resolver for Muse's HUD/overhead status label.
 *
 * <p>Strict priority order (highest first):
 * <ol>
 *   <li>Survival emergency</li>
 *   <li>Active combat</li>
 *   <li>Active physical action / explicit sleep</li>
 *   <li>Explicit brain status ({@code POST /status} / {@code POST /chat/send} {@code status})</li>
 *   <li>Inferred brain activity ({@code BrainActivityTracker})</li>
 *   <li>Social pulses ({@code chatting}, co-op {@code sleeping})</li>
 *   <li>Baseline ({@code idle} when the brain link is active, otherwise {@code brain paused})</li>
 * </ol>
 */
public final class CompanionStatusResolver {

    public static final String STATUS_IDLE = "idle";
    public static final String STATUS_BRAIN_PAUSED = "brain paused";

    private CompanionStatusResolver() {
    }

    /**
     * Resolves the single authoritative status label from explicit layered inputs.
     * Blank or {@code null} inputs are treated as absent.
     */
    public static String resolve(
            String survivalStatus,
            String combatStatus,
            String actionStatus,
            String explicitBrainStatus,
            String inferredBrainStatus,
            String socialStatus,
            boolean brainLinkActive
    ) {
        String resolved = normalize(survivalStatus);
        if (resolved != null) {
            return resolved;
        }
        resolved = normalize(combatStatus);
        if (resolved != null) {
            return resolved;
        }
        resolved = normalize(actionStatus);
        if (resolved != null) {
            return resolved;
        }
        resolved = normalize(explicitBrainStatus);
        if (resolved != null) {
            return resolved;
        }
        resolved = normalize(inferredBrainStatus);
        if (resolved != null) {
            return resolved;
        }
        resolved = normalize(socialStatus);
        if (resolved != null) {
            return resolved;
        }
        return brainLinkActive ? STATUS_IDLE : STATUS_BRAIN_PAUSED;
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

package dev.aurelia.safety;

import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java safeguard evaluator for {@code POST /action/rescue}.
 * Ensures rescue is never disguised as respawn, cannot be abused to escape combat,
 * obeys cooldowns, and requires either a verified stuck state or owner confirmation/trust.
 */
public final class RescuePolicy {

    public static final String REASON_STUCK = "stuck";
    public static final String REASON_OWNER_REQUEST = "owner_request";
    public static final String MODE_SPAWN = "spawn";
    public static final String MODE_UNSTUCK = "unstuck";
    public static final String CONFIRMATION_SCOPE = "rescue";

    public static final long STUCK_EVENT_FRESHNESS_MS = 60_000L;

    public static final Set<String> VALID_REASONS = Set.of(REASON_STUCK, REASON_OWNER_REQUEST);
    public static final Set<String> VALID_MODES = Set.of(MODE_SPAWN, MODE_UNSTUCK);

    public static final String CODE_ALLOWED = "allowed";
    public static final String CODE_COMPANION_DEAD = "companion_dead";
    public static final String CODE_INVALID_REASON = "invalid_reason";
    public static final String CODE_INVALID_MODE = "invalid_mode";
    public static final String CODE_IN_COMBAT = "in_combat";
    public static final String CODE_RESCUE_COOLDOWN = "rescue_cooldown";
    public static final String CODE_NOT_STUCK = "not_stuck";
    public static final String CODE_OWNER_CONFIRMATION_REQUIRED = "owner_confirmation_required";

    private RescuePolicy() {
    }

    public static String normalizeReason(String rawReason) {
        if (rawReason == null || rawReason.isBlank()) {
            return "";
        }
        return rawReason.trim().toLowerCase(Locale.ROOT);
    }

    public static String normalizeMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return MODE_SPAWN;
        }
        return rawMode.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Evaluates whether a rescue request is permitted under all safety invariants.
     */
    public static RescueDecision evaluate(RescueInput input) {
        if (!input.alive() || input.awaitingRespawn()) {
            return RescueDecision.deny(
                    CODE_COMPANION_DEAD,
                    "Companion is dead or awaiting respawn; use POST /action/respawn instead of rescue.",
                    0,
                    false,
                    false
            );
        }

        String reason = normalizeReason(input.reason());
        if (!VALID_REASONS.contains(reason)) {
            return RescueDecision.deny(
                    CODE_INVALID_REASON,
                    "reason must be one of: stuck, owner_request",
                    0,
                    false,
                    false
            );
        }

        String mode = normalizeMode(input.mode());
        if (!VALID_MODES.contains(mode)) {
            return RescueDecision.deny(
                    CODE_INVALID_MODE,
                    "mode must be one of: spawn, unstuck",
                    0,
                    false,
                    false
            );
        }

        int combatLockSec = Math.max(0, input.rescueCombatLockSeconds());
        if (input.combatActive() || input.retreating()) {
            return RescueDecision.deny(
                    CODE_IN_COMBAT,
                    "Rescue is blocked while combat or retreat is active.",
                    Math.max(1, combatLockSec),
                    false,
                    false
            );
        }
        if (combatLockSec > 0 && input.lastDamageAtMs() > 0L) {
            long elapsedMs = input.nowMs() - input.lastDamageAtMs();
            long lockMs = combatLockSec * 1000L;
            if (elapsedMs >= 0L && elapsedMs < lockMs) {
                int retryAfter = ceilSeconds(lockMs - elapsedMs);
                return RescueDecision.deny(
                        CODE_IN_COMBAT,
                        "Rescue is locked after taking recent damage. Retry in " + retryAfter + "s.",
                        retryAfter,
                        false,
                        false
                );
            }
        }

        int cooldownSec = Math.max(0, input.rescueCooldownSeconds());
        if (cooldownSec > 0 && input.lastRescueAtMs() > 0L) {
            long elapsedMs = input.nowMs() - input.lastRescueAtMs();
            long cooldownMs = cooldownSec * 1000L;
            if (elapsedMs >= 0L && elapsedMs < cooldownMs) {
                int retryAfter = ceilSeconds(cooldownMs - elapsedMs);
                return RescueDecision.deny(
                        CODE_RESCUE_COOLDOWN,
                        "Rescue is on cooldown. Retry in " + retryAfter + "s.",
                        retryAfter,
                        false,
                        false
                );
            }
        }

        boolean recentStuckEvent = input.lastStuckEventAtMs() > 0L
                && input.nowMs() >= input.lastStuckEventAtMs()
                && (input.nowMs() - input.lastStuckEventAtMs()) <= STUCK_EVENT_FRESHNESS_MS;
        boolean verifiedStuck = recentStuckEvent || input.physicallyTrapped();

        if (REASON_STUCK.equals(reason)) {
            if (!verifiedStuck) {
                return RescueDecision.deny(
                        CODE_NOT_STUCK,
                        "Companion is not verified stuck (no recent stuck event and not physically trapped).",
                        0,
                        false,
                        false
                );
            }
            return RescueDecision.allow("Verified stuck state; rescue permitted.", true);
        }

        // reason == "owner_request"
        if (!input.trustedMode() && !input.confirmationApproved()) {
            return RescueDecision.deny(
                    CODE_OWNER_CONFIRMATION_REQUIRED,
                    "Owner confirmation or /aurelia trust is required for reason=owner_request.",
                    0,
                    true,
                    verifiedStuck
            );
        }

        return RescueDecision.allow("Owner-approved rescue permitted.", verifiedStuck);
    }

    private static int ceilSeconds(long remainingMs) {
        if (remainingMs <= 0L) {
            return 0;
        }
        return (int) Math.max(1L, (remainingMs + 999L) / 1000L);
    }

    public record RescueInput(
            String reason,
            String mode,
            boolean alive,
            boolean awaitingRespawn,
            boolean combatActive,
            boolean retreating,
            long lastDamageAtMs,
            long lastRescueAtMs,
            long lastStuckEventAtMs,
            boolean physicallyTrapped,
            boolean trustedMode,
            boolean confirmationApproved,
            int rescueCooldownSeconds,
            int rescueCombatLockSeconds,
            long nowMs
    ) {
    }

    public record RescueDecision(
            boolean allowed,
            String code,
            String message,
            int retryAfterSeconds,
            boolean requiresConfirmation,
            String scope,
            boolean verifiedStuck
    ) {
        public static RescueDecision allow(String message, boolean verifiedStuck) {
            return new RescueDecision(true, CODE_ALLOWED, message, 0, false, CONFIRMATION_SCOPE, verifiedStuck);
        }

        public static RescueDecision deny(
                String code,
                String message,
                int retryAfterSeconds,
                boolean requiresConfirmation,
                boolean verifiedStuck
        ) {
            return new RescueDecision(
                    false,
                    code,
                    message,
                    Math.max(0, retryAfterSeconds),
                    requiresConfirmation,
                    CONFIRMATION_SCOPE,
                    verifiedStuck
            );
        }
    }
}

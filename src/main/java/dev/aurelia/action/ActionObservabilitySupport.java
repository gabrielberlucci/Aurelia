package dev.aurelia.action;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java observability helpers for {@link ActionRunner} so {@code current_action} snapshots,
 * {@code action_stuck} payloads, and stuck-event throttling can be unit-tested offline without
 * SLF4J or Minecraft bootstrap dependencies.
 */
final class ActionObservabilitySupport {

    static final String ACTION_FAILURE_LUA_HINT =
            "If this native action cannot complete the task, reuse or author a Lua skill: "
                    + "GET /skills/host_api lists all host.* bindings, GET /skills/list finds saved skills, "
                    + "POST /skills/save stores a reusable skill, and POST /skills/run runs a saved "
                    + "skill_id or inline Lua source (use dry_validate_only to validate first). "
                    + "Prefer native actions or Lua host.* bindings; a dedicated mod adapter is only needed "
                    + "when no host.* binding can reach the mod.";

    private ActionObservabilitySupport() {
    }

    static Map<String, Object> buildActionSummary(
            String id,
            String type,
            String statusLabel,
            int elapsedTicks,
            boolean socialPaused,
            boolean suspended,
            @Nullable String suspendedReason,
            @Nullable Map<String, Object> details,
            @Nullable Map<String, Object> progress
    ) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", id);
        map.put("type", type);
        map.put("status", suspended ? "suspended" : statusLabel);
        map.put("elapsed_ticks", Math.max(0, elapsedTicks));
        map.put("social_paused", socialPaused);
        map.put("suspended", suspended);
        map.put("suspended_reason", suspended ? suspendedReason : null);
        map.put("details", details != null ? new LinkedHashMap<>(details) : Map.of());
        map.put("progress", progress != null ? new LinkedHashMap<>(progress) : Map.of());
        return map;
    }

    static Map<String, Object> buildActionStuckPayload(
            String actionId,
            String type,
            String code,
            String reason,
            @Nullable String dimension,
            Map<String, Object> position,
            @Nullable Map<String, Object> details
    ) {
        Map<String, Object> safeDetails = details != null ? new LinkedHashMap<>(details) : new LinkedHashMap<>();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action_id", actionId);
        payload.put("type", type);
        payload.put("code", code);
        payload.put("reason", reason);
        payload.put("hint", ACTION_FAILURE_LUA_HINT);
        if (dimension != null) {
            payload.put("dimension", dimension);
        }
        payload.put("position", position);
        for (String key : new String[]{"consecutive_failures", "target_distance", "target_position", "will_retry"}) {
            if (safeDetails.containsKey(key)) {
                payload.put(key, safeDetails.get(key));
            }
        }
        payload.put("details", safeDetails);
        return payload;
    }

    static final class StuckEventThrottle {
        private final int cooldownTicks;
        @Nullable
        private String lastActionId;
        @Nullable
        private String lastCode;
        private int lastEmitTick = Integer.MIN_VALUE;

        StuckEventThrottle(int cooldownTicks) {
            this.cooldownTicks = Math.max(0, cooldownTicks);
        }

        void reset() {
            lastActionId = null;
            lastCode = null;
            lastEmitTick = Integer.MIN_VALUE;
        }

        boolean shouldEmit(String actionId, String code, int tick, boolean willRetry) {
            if (!willRetry
                    || !actionId.equals(lastActionId)
                    || !code.equals(lastCode)
                    || lastEmitTick == Integer.MIN_VALUE
                    || (tick - lastEmitTick) >= cooldownTicks) {
                lastActionId = actionId;
                lastCode = code;
                lastEmitTick = tick;
                return true;
            }
            return false;
        }
    }
}

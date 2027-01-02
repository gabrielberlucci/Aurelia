package dev.aurelia.adapter.grave;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.player.SyntheticPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shared respawn gate for death-recovery adapters. Grave and corpse recovery must only run after
 * the companion has respawned, otherwise items would be restored into a dead inventory that
 * vanilla clears on respawn (and the LLM would act on a stale death state).
 */
public final class GraveRecoveryGuard {

    private GraveRecoveryGuard() {
    }

    /**
     * Returns {@code true} while the companion is dead or still waiting to respawn.
     */
    public static boolean deferRecovery(@Nullable SyntheticPlayer companion) {
        return companion != null && deferRecovery(companion.isDeadOrDying(), companion.isAwaitingRespawn());
    }

    /**
     * Pure-Java form of {@link #deferRecovery(SyntheticPlayer)} for offline tests.
     */
    public static boolean deferRecovery(boolean deadOrDying, boolean awaitingRespawn) {
        return deadOrDying || awaitingRespawn;
    }

    /**
     * Standard locked response returned for recovery actions attempted while dead.
     */
    public static AdapterRegistry.CallResult deferredResult(String adapterId, String action) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recovery_locked", true);
        data.put("await_respawn", true);
        data.put("grave_intact", true);
        data.put("next_step", "Call POST /action/respawn, wait for companion_respawned, then retry " + action + ".");
        return new AdapterRegistry.CallResult(
                false,
                "companion_dead",
                adapterId,
                action,
                "Companion is dead or awaiting respawn; grave/corpse recovery stays locked until respawn. "
                        + "The grave remains intact: call POST /action/respawn first, then retry " + action + ".",
                data
        );
    }
}

package dev.aurelia.skills;

import com.google.gson.JsonElement;

import java.util.List;
import java.util.Map;

/**
 * Pure-Java host bridge contract decoupling {@link LuaSandboxEngine} from Minecraft classes
 * so the Cobalt engine, tick-slicing, and Phase 0 benchmark skills run cleanly in offline JUnit tests.
 */
public interface SkillHostBridge {

    void log(String level, String message);

    boolean chat(String message);

    int inventoryCount(String itemId);

    List<Map<String, Object>> storageSearch(String query);

    List<Map<String, Object>> findBlocks(String blockId, int radius);

    /**
     * Inspects the container at {@code (x, y, z)} with optional probe items, returning
     * {@code { ok, container_type, pos, slots, error? }}.
     */
    Map<String, Object> containerInspect(int x, int y, int z, List<String> probeItems);

    Map<String, Object> adapterCall(String adapterId, String action, Map<String, Object> params);

    JsonElement stateGet(String skillId, String key);

    void stateSet(String skillId, String key, JsonElement value);

    PendingHostOperation startMoveTo(double x, double y, double z);

    PendingHostOperation startContainerTransfer(TransferSpec spec);

    PendingHostOperation startCraft(String itemId, int count);

    /**
     * Captures live world/capability/inventory diagnostics on skill failure.
     */
    Map<String, Object> collectEnvironmentDiagnostics(Map<String, Object> lastInspectedContainer);

    /**
     * Endpoint descriptor for {@code host.container_transfer}: either {@code "inventory"}
     * or an integer block coordinate {@code (x, y, z)}.
     */
    record TransferEndpoint(boolean isInventory, int x, int y, int z) {
        public static TransferEndpoint inventory() {
            return new TransferEndpoint(true, 0, 0, 0);
        }

        public static TransferEndpoint block(int x, int y, int z) {
            return new TransferEndpoint(false, x, y, z);
        }

        public Object toCompactObject() {
            if (isInventory) {
                return "inventory";
            }
            return Map.of("x", x, "y", y, "z", z);
        }
    }

    /**
     * Normalized container transfer specification resolving Phase 0 ambiguities #1, #2, and #5.
     */
    record TransferSpec(
            TransferEndpoint fromPos,
            TransferEndpoint toPos,
            String itemId,
            Integer fromSlot,
            Integer toSlot,
            int maxCount
    ) {
    }

    /**
     * Multi-tick host operation driven at 20 TPS while the Lua coroutine is yielded.
     */
    interface PendingHostOperation {
        /**
         * Optional fast-path: returns a non-null result immediately if no server ticks/navigation are needed.
         */
        default Map<String, Object> tryCompleteImmediately() {
            return null;
        }

        /**
         * Advances the operation by one server tick.
         */
        OperationTickResult tick();

        /**
         * Cancels any underlying movement or sub-action cleanly when the skill stops or times out.
         */
        default void cancel() {
        }
    }

    record OperationTickResult(boolean done, Map<String, Object> result) {
        public static OperationTickResult running() {
            return new OperationTickResult(false, Map.of());
        }

        public static OperationTickResult completed(Map<String, Object> result) {
            return new OperationTickResult(true, result != null ? result : Map.of("ok", true));
        }
    }
}

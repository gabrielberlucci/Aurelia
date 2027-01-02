package dev.aurelia.skills;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;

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

    // --- Host API v2 synchronous methods (safe defaults preserve v1 test doubles) ---

    default Map<String, Object> inspectBlock(
            int x,
            int y,
            int z,
            String dimension,
            boolean includeNbt,
            boolean includeContainerData
    ) {
        return Map.of("ok", false, "error", "inspect_block_unavailable");
    }

    default Map<String, Object> clickMenuButton(
            int x,
            int y,
            int z,
            String dimension,
            int buttonId,
            String confirmationId
    ) {
        return Map.of("ok", false, "error", "click_menu_button_unavailable");
    }

    default Map<String, Object> selectSlot(int slot) {
        return Map.of("ok", false, "error", "select_slot_unavailable");
    }

    default Map<String, Object> dropItem(DropSpec spec) {
        return Map.of("ok", false, "error", "drop_item_unavailable");
    }

    default Map<String, Object> equip(EquipSpec spec) {
        return Map.of("ok", false, "error", "equip_unavailable");
    }

    default Map<String, Object> unequip(UnequipSpec spec) {
        return Map.of("ok", false, "error", "unequip_unavailable");
    }

    default Map<String, Object> knowledgeRecipe(String itemId, String recipeType, int limit) {
        return Map.of(
                "ok", false,
                "indexed", false,
                "count", 0,
                "recipes", List.of(),
                "error", "knowledge_unavailable"
        );
    }

    // --- Dynamic Mod API Bridge synchronous methods (m26) ---

    default Map<String, Object> inspectBlockApi(
            int x,
            int y,
            int z,
            String dimension,
            boolean includeMenu
    ) {
        return Map.of("ok", false, "error", "inspect_block_api_unavailable");
    }

    default Map<String, Object> invokeBlockApi(
            int x,
            int y,
            int z,
            String method,
            List<Object> args,
            String hopPath,
            List<String> paramTypes,
            String target,
            String dimension,
            String approvalId,
            String confirmationId
    ) {
        return Map.of("ok", false, "error", "invoke_block_api_unavailable");
    }

    // --- Host API v2 yielding multi-tick operations ---

    default PendingHostOperation startPlaceBlock(PlaceSpec spec) {
        return unavailableOperation("place_block_unavailable");
    }

    // --- On-demand spatial surroundings (m29) ---

    default Map<String, Object> spatialSummary(
            @Nullable Vec3d center,
            int radius,
            boolean includeMultiblocks
    ) {
        return Map.of("ok", false, "error", "spatial_summary_unavailable");
    }

    default PendingHostOperation startMineBlock(MineSpec spec) {
        return unavailableOperation("mine_block_unavailable");
    }

    default PendingHostOperation startInteractBlock(InteractSpec spec) {
        return unavailableOperation("interact_block_unavailable");
    }

    default PendingHostOperation startUseItem(UseItemSpec spec) {
        return unavailableOperation("use_item_unavailable");
    }

    default PendingHostOperation startBuildBlueprint(BuildBlueprintSpec spec) {
        return unavailableOperation("build_blueprint_unavailable");
    }

    /**
     * Pure-Java policy deciding whether a skill-initiated blueprint build may run directly
     * without Ghost Preview confirmation.
     */
    static boolean allowDirectBlueprint(
            int blockCount,
            int directLimit,
            boolean trustedMode,
            boolean requirePreviewConfirmation,
            boolean confirmationApproved
    ) {
        if (!requirePreviewConfirmation || trustedMode || confirmationApproved) {
            return true;
        }
        return directLimit > 0 && blockCount <= directLimit;
    }

    private static PendingHostOperation unavailableOperation(String errorCode) {
        Map<String, Object> res = Map.of("ok", false, "error", errorCode);
        return new PendingHostOperation() {
            @Override
            public Map<String, Object> tryCompleteImmediately() {
                return res;
            }

            @Override
            public OperationTickResult tick() {
                return OperationTickResult.completed(res);
            }
        };
    }

    /**
     * Pure-Java integer block coordinate triple.
     */
    record BlockPos3(int x, int y, int z) {
        public Map<String, Object> toMap() {
            return Map.of("x", x, "y", y, "z", z);
        }
    }

    /**
     * Pure-Java double precision coordinate triple (used for {@code look_at}).
     */
    record Vec3d(double x, double y, double z) {
        public Map<String, Object> toMap() {
            return Map.of("x", x, "y", y, "z", z);
        }
    }

    /**
     * Pure-Java sub-block hit offset inside {@code [0.0, 1.0]}.
     */
    record HitOffset(double x, double y, double z) {
        public Map<String, Object> toMap() {
            return Map.of("x", x, "y", y, "z", z);
        }
    }

    record DropSpec(
            String itemId,
            Integer inventorySlot,
            Integer count,
            boolean dropAll,
            String towardPlayer,
            String confirmationId,
            Vec3d target,
            BlockPos3 block,
            Integer pickupDelayTicks
    ) {
        public DropSpec(
                String itemId,
                Integer inventorySlot,
                Integer count,
                boolean dropAll,
                String towardPlayer,
                String confirmationId
        ) {
            this(itemId, inventorySlot, count, dropAll, towardPlayer, confirmationId, null, null, null);
        }

        public DropSpec(
                String itemId,
                Integer inventorySlot,
                Integer count,
                boolean dropAll,
                String towardPlayer,
                String confirmationId,
                Vec3d target,
                BlockPos3 block
        ) {
            this(itemId, inventorySlot, count, dropAll, towardPlayer, confirmationId, target, block, null);
        }
    }

    record EquipSpec(
            String preset,
            String itemId,
            Integer inventorySlot,
            String targetSlot,
            Integer hotbarSlot
    ) {
    }

    record UnequipSpec(
            String slot,
            Integer slotIndex,
            boolean drop,
            String confirmationId
    ) {
    }

    record PlaceSpec(
            String itemId,
            BlockPos3 pos,
            String near,
            String player,
            String face,
            boolean pullFromStorage,
            String confirmationId
    ) {
    }

    record MineSpec(
            List<BlockPos3> targets,
            boolean requireTool,
            boolean collectDrops,
            boolean ultimine,
            String ultimineShape,
            String direction,
            String confirmationId
    ) {
    }

    record InteractSpec(
            BlockPos3 block,
            Integer entityId,
            String face,
            String hand,
            boolean sneak,
            HitOffset hitOffset,
            boolean ultimine,
            String ultimineShape,
            boolean collectDrops,
            String confirmationId
    ) {
    }

    record UseItemSpec(
            String hand,
            int holdTicks,
            boolean releaseOnComplete,
            Vec3d lookAt,
            Integer entityId,
            String confirmationId
    ) {
    }

    record BuildBlueprintSpec(
            String blueprintId,
            JsonObject inlineBlueprint,
            BlockPos3 origin,
            String dimension,
            int rotation,
            String mirror,
            boolean clearObstructions,
            Map<String, String> paletteRemap,
            String confirmationId
    ) {
    }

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

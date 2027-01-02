package dev.aurelia.storage;

import dev.aurelia.bridge.ErrorHintPolicy;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntUnaryOperator;

/**
 * Pure-Java contract helpers for {@code POST /container/transfer} enforcing non-null integer
 * transfer counts, explicit partial/full semantics, unambiguous error codes, and lossless
 * overflow recovery ordering.
 */
public final class ContainerTransferContract {

    public static final String PARTIAL_INVENTORY_FULL = "inventory_full";
    public static final String PARTIAL_CONTAINER_FULL = "container_full";
    public static final String PARTIAL_RARE_ITEM_LOCKED = "rare_item_locked";
    public static final String PARTIAL_INSUFFICIENT_ITEMS = "insufficient_items";
    public static final String PARTIAL_SLOT_LIMIT = "slot_limit";

    public static final String ERROR_INVENTORY_FULL = "inventory_full";
    public static final String ERROR_PICKUP_BLOCKED = "pickup_blocked";
    public static final String ERROR_CONTAINER_FULL = "container_full";
    public static final String ERROR_SLOT_INCOMPATIBLE = "slot_incompatible";
    public static final String ERROR_NO_COMPATIBLE_UPGRADE_SLOT = "no_compatible_upgrade_slot";

    private ContainerTransferContract() {
    }

    /**
     * Resolves the effective requested count reported to callers: preserves the explicit caller
     * count when provided, otherwise reports total matched/available items.
     */
    public static int effectiveRequestedCount(boolean explicitCount, int callerCount, int matchedAvailableCount) {
        return Math.max(0, explicitCount ? callerCount : matchedAvailableCount);
    }

    /**
     * Populates canonical integer transfer counts and partial flags on a response map.
     * Guarantees {@code transferred_count >= 0}, {@code requested_count >= 0},
     * {@code remaining_count >= 0}, and boolean {@code partial} are never {@code null}.
     */
    public static void applyOutcomeFields(
            Map<String, Object> body,
            int transferredCount,
            int requestedCount,
            @Nullable String partialReason,
            int droppedOverflowCount
    ) {
        int safeTransferred = Math.max(0, transferredCount);
        int safeRequested = Math.max(0, requestedCount);
        int remaining = Math.max(0, safeRequested - safeTransferred);
        boolean partial = safeTransferred > 0 && remaining > 0;

        body.put("transferred_count", safeTransferred);
        body.put("requested_count", safeRequested);
        body.put("remaining_count", remaining);
        body.put("partial", partial);
        body.put("partial_reason", partial
                ? (partialReason != null && !partialReason.isBlank() ? partialReason : PARTIAL_INSUFFICIENT_ITEMS)
                : null);
        if (droppedOverflowCount > 0) {
            body.put("dropped_overflow_count", droppedOverflowCount);
        }
    }

    /**
     * Builds a standardized zero-transfer failure response map with explicit non-null integer counts.
     */
    public static Map<String, Object> errorResponse(String code, String message, int requestedCount) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("code", code);
        map.put("message", message);
        applyOutcomeFields(map, 0, Math.max(0, requestedCount), null, 0);
        ErrorHintPolicy.attachHint(map, code);
        return map;
    }

    /**
     * Picks an explicit error code when a withdraw transfers zero items.
     */
    public static String resolveWithdrawZeroErrorCode(
            boolean sawInventoryFull,
            boolean sawBlockedPickup,
            boolean sawExtractableItem
    ) {
        if (sawInventoryFull) {
            return ERROR_INVENTORY_FULL;
        }
        if (sawBlockedPickup) {
            return ERROR_PICKUP_BLOCKED;
        }
        return sawExtractableItem ? ERROR_INVENTORY_FULL : ERROR_PICKUP_BLOCKED;
    }

    /**
     * Picks an explicit error code when a deposit/upgrade transfers zero items.
     */
    public static String resolveDepositZeroErrorCode(
            boolean sawCompatibleSlot,
            boolean sawFullCompatibleSlot,
            boolean upgradeOnly
    ) {
        if (upgradeOnly && !sawCompatibleSlot) {
            return ERROR_NO_COMPATIBLE_UPGRADE_SLOT;
        }
        if (sawFullCompatibleSlot) {
            return ERROR_CONTAINER_FULL;
        }
        if (!sawCompatibleSlot) {
            return ERROR_SLOT_INCOMPATIBLE;
        }
        return ERROR_CONTAINER_FULL;
    }

    /**
     * Determines {@code partial_reason} for a partial deposit outcome.
     */
    public static String resolveDepositPartialReason(
            boolean rareBlocked,
            boolean containerFull,
            boolean slotLimitHit
    ) {
        if (rareBlocked) {
            return PARTIAL_RARE_ITEM_LOCKED;
        }
        if (containerFull) {
            return PARTIAL_CONTAINER_FULL;
        }
        if (slotLimitHit) {
            return PARTIAL_SLOT_LIMIT;
        }
        return PARTIAL_INSUFFICIENT_ITEMS;
    }

    /**
     * Determines {@code partial_reason} for a partial withdraw outcome.
     */
    public static String resolveWithdrawPartialReason(boolean inventoryFull) {
        return inventoryFull ? PARTIAL_INVENTORY_FULL : PARTIAL_INSUFFICIENT_ITEMS;
    }

    /**
     * Attempts to re-insert leftover extracted items into {@code srcSlot} first and then every other
     * slot in {@code 0..totalSlots-1}. {@code insertIntoSlot} receives a slot index and returns
     * the number of items accepted into that slot (or remaining unplaced count via the wrapper).
     */
    public static OverflowResult recoverOverflow(
            int leftoverCount,
            int srcSlot,
            int totalSlots,
            SlotReinserter reinserter
    ) {
        int remaining = Math.max(0, leftoverCount);
        int reinsertedToSource = 0;
        int reinsertedOther = 0;

        if (remaining > 0 && srcSlot >= 0 && srcSlot < totalSlots) {
            int accepted = Math.min(remaining, Math.max(0, reinserter.tryInsert(srcSlot, remaining)));
            reinsertedToSource += accepted;
            remaining -= accepted;
        }
        for (int i = 0; i < totalSlots && remaining > 0; i++) {
            if (i == srcSlot) {
                continue;
            }
            int accepted = Math.min(remaining, Math.max(0, reinserter.tryInsert(i, remaining)));
            reinsertedOther += accepted;
            remaining -= accepted;
        }
        return new OverflowResult(reinsertedToSource, reinsertedOther, remaining);
    }

    @FunctionalInterface
    public interface SlotReinserter {
        int tryInsert(int slotIndex, int amount);
    }

    public record OverflowResult(int reinsertedToSource, int reinsertedOther, int droppedCount) {
    }
}

package dev.aurelia.storage;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerTransferContractTest {

    @Test
    void errorResponseAlwaysIncludesNonNullZeroTransferredCount() {
        Map<String, Object> err = ContainerTransferContract.errorResponse("inventory_full", "Inventory is full", 16);

        assertEquals(false, err.get("ok"));
        assertEquals("inventory_full", err.get("code"));
        assertEquals(0, err.get("transferred_count"));
        assertEquals(16, err.get("requested_count"));
        assertEquals(16, err.get("remaining_count"));
        assertEquals(false, err.get("partial"));
        assertNull(err.get("partial_reason"));
    }

    @Test
    void applyOutcomeFieldsHandlesFullPartialAndClampsNegatives() {
        Map<String, Object> full = new LinkedHashMap<>();
        ContainerTransferContract.applyOutcomeFields(full, 12, 12, ContainerTransferContract.PARTIAL_INVENTORY_FULL, 0);
        assertEquals(12, full.get("transferred_count"));
        assertEquals(12, full.get("requested_count"));
        assertEquals(0, full.get("remaining_count"));
        assertEquals(false, full.get("partial"));
        assertNull(full.get("partial_reason"));
        assertFalse(full.containsKey("dropped_overflow_count"));

        Map<String, Object> partial = new LinkedHashMap<>();
        ContainerTransferContract.applyOutcomeFields(partial, 10, 64, ContainerTransferContract.PARTIAL_INVENTORY_FULL, 3);
        assertEquals(10, partial.get("transferred_count"));
        assertEquals(64, partial.get("requested_count"));
        assertEquals(54, partial.get("remaining_count"));
        assertEquals(true, partial.get("partial"));
        assertEquals("inventory_full", partial.get("partial_reason"));
        assertEquals(3, partial.get("dropped_overflow_count"));

        Map<String, Object> clamped = new LinkedHashMap<>();
        ContainerTransferContract.applyOutcomeFields(clamped, -5, -2, null, 0);
        assertNotNull(clamped.get("transferred_count"));
        assertEquals(0, clamped.get("transferred_count"));
        assertEquals(0, clamped.get("requested_count"));
        assertEquals(0, clamped.get("remaining_count"));
        assertEquals(false, clamped.get("partial"));
    }

    @Test
    void effectiveRequestedCountPrefersExplicitCountOtherwiseMatchedAvailable() {
        assertEquals(8, ContainerTransferContract.effectiveRequestedCount(true, 8, 64));
        assertEquals(64, ContainerTransferContract.effectiveRequestedCount(false, 2304, 64));
        assertEquals(0, ContainerTransferContract.effectiveRequestedCount(false, 2304, -3));
    }

    @Test
    void distinguishesFullVersusBlockedAndIncompatibleErrorCodes() {
        assertEquals("inventory_full", ContainerTransferContract.resolveWithdrawZeroErrorCode(true, true, true));
        assertEquals("pickup_blocked", ContainerTransferContract.resolveWithdrawZeroErrorCode(false, true, false));
        assertEquals("inventory_full", ContainerTransferContract.resolveWithdrawZeroErrorCode(false, false, true));

        assertEquals("no_compatible_upgrade_slot", ContainerTransferContract.resolveDepositZeroErrorCode(false, false, true));
        assertEquals("slot_incompatible", ContainerTransferContract.resolveDepositZeroErrorCode(false, false, false));
        assertEquals("container_full", ContainerTransferContract.resolveDepositZeroErrorCode(true, true, false));
        assertEquals("container_full", ContainerTransferContract.resolveDepositZeroErrorCode(true, true, true));
    }

    @Test
    void resolvesPartialReasonsByPriority() {
        assertEquals("rare_item_locked", ContainerTransferContract.resolveDepositPartialReason(true, true, true));
        assertEquals("container_full", ContainerTransferContract.resolveDepositPartialReason(false, true, true));
        assertEquals("slot_limit", ContainerTransferContract.resolveDepositPartialReason(false, false, true));
        assertEquals("insufficient_items", ContainerTransferContract.resolveDepositPartialReason(false, false, false));

        assertEquals("inventory_full", ContainerTransferContract.resolveWithdrawPartialReason(true));
        assertEquals("insufficient_items", ContainerTransferContract.resolveWithdrawPartialReason(false));
    }

    @Test
    void overflowRecoveryReinsertsToSourceThenOtherSlotsThenDropsRemainder() {
        int[] capacities = new int[]{4, 0, 5};
        int[] calls = new int[]{0, 0, 0};

        ContainerTransferContract.OverflowResult result = ContainerTransferContract.recoverOverflow(
                12,
                0,
                capacities.length,
                (slot, amount) -> {
                    calls[slot]++;
                    int accepted = Math.min(capacities[slot], amount);
                    capacities[slot] -= accepted;
                    return accepted;
                }
        );

        assertEquals(4, result.reinsertedToSource());
        assertEquals(5, result.reinsertedOther());
        assertEquals(3, result.droppedCount());
        assertEquals(1, calls[0]);
        assertEquals(1, calls[1]);
        assertEquals(1, calls[2]);
        assertTrue(result.reinsertedToSource() + result.reinsertedOther() + result.droppedCount() == 12);
    }

    @Test
    void overflowRecoveryNeverDropsWhenSourceAbsorbsAll() {
        ContainerTransferContract.OverflowResult result = ContainerTransferContract.recoverOverflow(
                7,
                1,
                4,
                (slot, amount) -> slot == 1 ? amount : 0
        );

        assertEquals(7, result.reinsertedToSource());
        assertEquals(0, result.reinsertedOther());
        assertEquals(0, result.droppedCount());
    }
}

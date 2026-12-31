package dev.aurelia.builder;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlueprintWorkSchedulerTest {

    private static Blueprint blueprintOf(Map<Blueprint.BlockPos3, String> placements) {
        return Blueprint.fromPlacements("sched", "Scheduler Fixture", Blueprint.FORMAT_BLUEPRINT,
                placements, List.of(), "muse", "2026-01-01T00:00:00Z", 1000);
    }

    @Test
    void selectsNearestBlockInLocalClusterAndSkipsBitmaskPlaced() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        placements.put(new Blueprint.BlockPos3(0, 0, 0), "minecraft:stone");
        placements.put(new Blueprint.BlockPos3(5, 0, 0), "minecraft:stone");
        placements.put(new Blueprint.BlockPos3(0, 0, 5), "minecraft:stone");
        placements.put(new Blueprint.BlockPos3(5, 0, 5), "minecraft:stone");
        Blueprint blueprint = blueprintOf(placements);
        byte[] bitmask = BuildCheckpointStore.newBitmask(blueprint.blockCount());
        BlueprintWorkScheduler scheduler = new BlueprintWorkScheduler(blueprint, bitmask);

        var first = scheduler.next(0, 0, 0).orElseThrow();
        assertEquals(0, first.x());
        assertEquals(0, first.z());
        scheduler.markPlaced(first.originalIndex());

        var second = scheduler.next(5, 0, 0).orElseThrow();
        assertEquals(5, second.x());
        assertEquals(0, second.z());
        scheduler.markPlaced(second.originalIndex());

        // Pre-set bitmask entries are treated as already completed on resume
        Blueprint resumed = blueprintOf(placements);
        byte[] resumedMask = BuildCheckpointStore.newBitmask(resumed.blockCount());
        BuildCheckpointStore.setBit(resumedMask, 0);
        BlueprintWorkScheduler resumedScheduler = new BlueprintWorkScheduler(resumed, resumedMask);
        assertFalse(resumedScheduler.next(0, 0, 0).orElseThrow().originalIndex() == 0);
    }

    @Test
    void deferRetryRecoversAfterOtherProgressIsMade() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        placements.put(new Blueprint.BlockPos3(0, 0, 0), "minecraft:stone");
        placements.put(new Blueprint.BlockPos3(1, 0, 0), "minecraft:stone");
        Blueprint blueprint = blueprintOf(placements);
        BlueprintWorkScheduler scheduler = new BlueprintWorkScheduler(blueprint, BuildCheckpointStore.newBitmask(blueprint.blockCount()));

        var first = scheduler.next(0, 0, 0).orElseThrow();
        scheduler.deferForRetry(first.originalIndex(), BlueprintWorkScheduler.FailureKind.UNREACHABLE,
                "temporarily unreachable", null);
        assertEquals(1, scheduler.retryCount(first.originalIndex()));

        var second = scheduler.next(0, 0, 0).orElseThrow();
        assertTrue(second.originalIndex() != first.originalIndex(),
                "Deferred block must yield to other eligible blocks");
        scheduler.markPlaced(second.originalIndex());

        var retried = scheduler.next(0, 0, 0).orElseThrow();
        assertEquals(first.originalIndex(), retried.originalIndex(),
                "Deferred block must retry after progress is made");
    }

    @Test
    void cascadesDeferralToAttachedTorchAndReportsMaxProgressSummary() {
        Map<Blueprint.BlockPos3, String> placements = new LinkedHashMap<>();
        placements.put(new Blueprint.BlockPos3(0, 0, 0), "minecraft:stone");
        placements.put(new Blueprint.BlockPos3(0, 1, 0), "minecraft:torch");
        placements.put(new Blueprint.BlockPos3(2, 0, 0), "minecraft:stone");
        Blueprint blueprint = blueprintOf(placements);
        BlueprintWorkScheduler scheduler = new BlueprintWorkScheduler(blueprint, BuildCheckpointStore.newBitmask(blueprint.blockCount()));

        int supportIndex = scheduler.blocks().stream()
                .filter(b -> b.y() == 0 && b.x() == 0).findFirst().orElseThrow().originalIndex();
        int torchIndex = scheduler.blocks().stream()
                .filter(b -> b.state().contains("torch")).findFirst().orElseThrow().originalIndex();
        int otherIndex = scheduler.blocks().stream()
                .filter(b -> b.x() == 2).findFirst().orElseThrow().originalIndex();

        scheduler.deferTerminal(supportIndex, BlueprintWorkScheduler.FailureKind.MISSING_MATERIAL,
                "Out of minecraft:stone", "minecraft:stone");
        scheduler.recordMissingMaterial("minecraft:stone", 2);

        assertTrue(scheduler.isTerminalDeferred(supportIndex));
        assertTrue(scheduler.isTerminalDeferred(torchIndex),
                "Attached torch must cascade-defer when its support is deferred");

        var remaining = scheduler.next(0, 0, 0).orElseThrow();
        assertEquals(otherIndex, remaining.originalIndex());
        scheduler.markPlaced(otherIndex);

        assertFalse(scheduler.hasEligibleWork());
        assertTrue(scheduler.hasRemainingWork());
        BlueprintWorkScheduler.ProgressSummary summary = scheduler.summary(1, blueprint.blockCount());
        assertEquals(1, summary.placedCount());
        assertEquals(2, summary.remainingCount());
        assertEquals(3, summary.missingMaterials().get("minecraft:stone"));
        assertEquals(2, summary.blockedPositions().size());
        assertTrue(summary.blockedPositions().stream().anyMatch(bp ->
                bp.originalIndex() == torchIndex && "support_deferred".equals(bp.code())));
        Map<String, Object> map = summary.toMap();
        assertTrue(map.containsKey("missing_materials"));
        assertTrue(map.containsKey("blocked_positions"));
        assertTrue(map.containsKey("remaining_count"));
    }
}

package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.storage.ContainerAccessResolver.AccessTarget;
import dev.aurelia.storage.ContainerAccessResolver.Face;
import dev.aurelia.storage.ContainerAccessResolver.Point3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContainerInspectIdempotencyTest {

    private static ContainerInspectState makeState(
            String id,
            String dim,
            NodePos primary,
            NodePos secondary,
            BridgeState.ContainerInspectRequest req
    ) {
        AccessTarget target = new AccessTarget(
                primary,
                Face.NORTH,
                new Point3(primary.x() + 0.5, primary.y() + 0.5, primary.z()),
                new NodePos(primary.x(), primary.y(), primary.z() - 1),
                true,
                true,
                2.0,
                1.0
        );
        return new ContainerInspectState(
                id,
                dim,
                primary,
                secondary,
                "minecraft:chest",
                req,
                target
        );
    }

    private static BridgeState.ContainerInspectRequest makeRequest(NodePos pos, String dim, String probeItem, Integer probeSlot) {
        return new BridgeState.ContainerInspectRequest(
                new BridgeState.BlockPosInput(pos.x(), pos.y(), pos.z()),
                dim,
                probeItem,
                probeSlot,
                true,
                false,
                null,
                null
        );
    }

    @Test
    void matchesSameCanonicalContainerAcrossDimensionNormalization() {
        NodePos primary = new NodePos(10, 64, -5);
        ContainerInspectState state = makeState(
                "act-7",
                "minecraft:overworld",
                primary,
                null,
                makeRequest(primary, "overworld", null, null)
        );

        assertTrue(state.matchesCanonicalTarget("overworld", new NodePos(10, 64, -5)));
        assertTrue(state.matchesCanonicalTarget("minecraft:overworld", new NodePos(10, 64, -5)));
        assertTrue(state.matchesCanonicalTarget(null, new NodePos(10, 64, -5)));
        assertFalse(state.matchesCanonicalTarget("minecraft:the_nether", new NodePos(10, 64, -5)));
        assertFalse(state.matchesCanonicalTarget("minecraft:overworld", new NodePos(11, 64, -5)));
        assertFalse(state.matchesCanonicalTarget("minecraft:overworld", null));
    }

    @Test
    void matchesDoubleChestByCanonicalPrimaryPos() {
        NodePos primary = new NodePos(10, 64, 20);
        NodePos secondary = new NodePos(11, 64, 20);
        ContainerInspectState state = makeState(
                "act-9",
                "minecraft:overworld",
                primary,
                secondary,
                makeRequest(secondary, "minecraft:overworld", null, null)
        );

        assertTrue(state.matchesCanonicalTarget("minecraft:overworld", primary));
        assertEquals(primary, state.primaryPos());
        assertEquals(secondary, state.secondaryPos());
    }

    @Test
    void refreshRequestUpdatesProbeFieldsWithoutChangingActionId() {
        NodePos primary = new NodePos(4, 65, 8);
        BridgeState.ContainerInspectRequest initial = makeRequest(primary, "minecraft:overworld", null, null);
        ContainerInspectState state = makeState("act-12", "minecraft:overworld", primary, null, initial);

        BridgeState.ContainerInspectRequest updated = makeRequest(primary, "minecraft:overworld", "minecraft:diamond", 3);
        state.refreshRequest(updated);

        assertEquals("act-12", state.actionId());
        assertEquals("minecraft:diamond", state.latestRequest().probeItem());
        assertEquals(3, state.latestRequest().probeInventorySlot());
        assertEquals("minecraft:diamond", state.summary().get("probe_item"));
        assertEquals(Face.NORTH.wireName(), state.summary().get("target_face"));
    }
}

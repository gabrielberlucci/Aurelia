package dev.aurelia.action;

import dev.aurelia.action.BlockPlacementSelector.Aabb;
import dev.aurelia.action.BlockPlacementSelector.Face;
import dev.aurelia.action.BlockPlacementSelector.PlacementCandidate;
import dev.aurelia.action.BlockPlacementSelector.WorldView;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockPlacementSelectorTest {

    @Test
    void selectsFloorSupportedSpotAtPreferredDistanceAndFootLevel() {
        FakeWorld world = new FakeWorld();
        // Flat floor at y=63 around (0,64,0)
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                world.solid.add(key(x, 63, z));
            }
        }
        // Anchor entity standing at (0, 64, 0)
        world.entities = List.of(new Aabb(0.2, 64.0, 0.2, 0.8, 65.8, 0.8));

        Optional<PlacementCandidate> result = BlockPlacementSelector.selectBest(0, 64, 0, false, null, world);
        assertTrue(result.isPresent());
        PlacementCandidate c = result.get();
        assertEquals(64, c.y(), "Should prefer foot-level (dy=0)");
        assertEquals(Face.UP, c.face(), "Should prefer floor support (UP)");
        double horizDist = Math.hypot(c.x(), c.z());
        assertTrue(horizDist >= 1.0 && horizDist <= 2.25, "Should prefer distance 1..2, got " + horizDist);
        assertEquals(c.x(), c.supportX());
        assertEquals(63, c.supportY());
        assertEquals(c.z(), c.supportZ());
    }

    @Test
    void rejectsEntityHitboxOverlapHazardsAndSafetyDenials() {
        FakeWorld world = new FakeWorld();
        world.solid.add(key(1, 63, 0));
        world.solid.add(key(-1, 63, 0));
        world.solid.add(key(0, 63, 1));
        world.solid.add(key(0, 63, -1));

        // Block (1, 64, 0) occupied by a player AABB
        world.entities = List.of(new Aabb(1.2, 64.0, 0.2, 1.8, 65.8, 0.8));
        // Block (-1, 64, 0) is inside lava/fire
        world.hazards.add(key(-1, 64, 0));
        // Block (0, 64, 1) denied by SafetyGuard
        world.safetyDenied.add(key(0, 64, 1));
        // Only (0, 64, -1) remains valid

        Optional<PlacementCandidate> result = BlockPlacementSelector.selectBest(0, 64, 0, false, null, world);
        assertTrue(result.isPresent());
        PlacementCandidate c = result.get();
        assertEquals(0, c.x());
        assertEquals(64, c.y());
        assertEquals(-1, c.z());
    }

    @Test
    void allowsWallSupportForWallAttachableItemsWhenNoFloorExists() {
        FakeWorld world = new FakeWorld();
        // Vertical wall at x=2, z=0 with no floor directly under (1,64,0)
        for (int y = 63; y <= 66; y++) {
            world.solid.add(key(2, y, 0));
        }

        assertTrue(BlockPlacementSelector.isWallAttachableItemId("minecraft:torch"));
        assertTrue(BlockPlacementSelector.isWallAttachableItemId("minecraft:oak_wall_sign"));
        assertTrue(BlockPlacementSelector.isWallAttachableItemId("minecraft:stone_button"));
        assertFalse(BlockPlacementSelector.isWallAttachableItemId("minecraft:crafting_table"));

        Optional<PlacementCandidate> result = BlockPlacementSelector.selectBest(0, 64, 0, true, null, world);
        assertTrue(result.isPresent());
        PlacementCandidate c = result.get();
        assertEquals(1, c.x());
        assertEquals(64, c.y());
        assertEquals(0, c.z());
        assertEquals(2, c.supportX());
        assertEquals(Face.WEST, c.face());
    }

    @Test
    void explicitPosHonorsPreferredFaceAndRejectsHazards() {
        FakeWorld world = new FakeWorld();
        world.solid.add(key(0, 63, 0));
        world.solid.add(key(1, 64, 0));

        Optional<PlacementCandidate> withPref = BlockPlacementSelector.resolveSupportForExplicitPos(
                0, 64, 0, true, Face.WEST, world
        );
        assertTrue(withPref.isPresent());
        assertEquals(Face.WEST, withPref.get().face());
        assertEquals(1, withPref.get().supportX());

        world.hazards.add(key(0, 64, 0));
        assertTrue(BlockPlacementSelector.resolveSupportForExplicitPos(0, 64, 0, false, null, world).isEmpty());
    }

    @Test
    void returnsEmptyWhenNoSupportExists() {
        FakeWorld world = new FakeWorld();
        assertTrue(BlockPlacementSelector.selectBest(0, 64, 0, false, null, world).isEmpty());
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    private static final class FakeWorld implements WorldView {
        final Set<String> solid = new HashSet<>();
        final Set<String> hazards = new HashSet<>();
        final Set<String> safetyDenied = new HashSet<>();
        List<Aabb> entities = List.of();

        @Override
        public boolean isLoaded(int x, int y, int z) {
            return true;
        }

        @Override
        public boolean isReplaceable(int x, int y, int z) {
            return !solid.contains(key(x, y, z));
        }

        @Override
        public boolean isFluidOrHazard(int x, int y, int z) {
            return hazards.contains(key(x, y, z));
        }

        @Override
        public boolean isSolidSupport(int x, int y, int z) {
            return solid.contains(key(x, y, z));
        }

        @Override
        public boolean isSafetyAllowed(int x, int y, int z) {
            return !safetyDenied.contains(key(x, y, z));
        }

        @Override
        public List<Aabb> entityAabbs() {
            return entities;
        }
    }
}

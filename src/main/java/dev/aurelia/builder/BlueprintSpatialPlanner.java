package dev.aurelia.builder;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java 3D exterior flood-fill analyzer for blueprints.
 *
 * <p>Pads the blueprint bounding box by one voxel on every side and floods non-solid space from
 * the padded shell. Any non-solid voxel inside the blueprint that the exterior flood cannot reach
 * is an enclosed interior cavity (e.g., a hollow 7x7x7 Mekanism SPS, reactor, turbine, or closed
 * room). The planner also classifies cavity-sealing shell blocks and interior-contained fixtures
 * (such as Supercharged Coils), exposes exterior-preferred scaffolding penalties, and builds a
 * deterministic top-down clear plan. Zero Minecraft, NeoForge, or SLF4J references.
 */
public final class BlueprintSpatialPlanner {

    private BlueprintSpatialPlanner() {
        throw new AssertionError("no instances");
    }

    public enum ClearKind {
        OBSTRUCTION,
        INTRUSIVE_BLOCK,
        FLUID_SOURCE
    }

    public record ClearTarget(
            int x,
            int y,
            int z,
            ClearKind kind,
            String blockId,
            String expectedState
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("x", x);
            map.put("y", y);
            map.put("z", z);
            map.put("kind", kind.name().toLowerCase(java.util.Locale.ROOT));
            map.put("block_id", blockId == null ? "" : blockId);
            if (expectedState != null) {
                map.put("expected_state", expectedState);
            }
            return map;
        }
    }

    /**
     * Pure-Java world probe used to build the top-down clear list without touching Minecraft.
     */
    public interface ClearProbe {
        boolean isBlueprintObstruction(int x, int y, int z, String expectedState);

        default boolean isIntrusiveBlock(int x, int y, int z) {
            return false;
        }

        default boolean isFluidSource(int x, int y, int z) {
            return false;
        }

        default String blockIdAt(int x, int y, int z) {
            return "";
        }
    }

    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public int volume() {
            return (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
        }

        public boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
    }

    private record Coord(int x, int y, int z) {
        Coord offset(int dx, int dy, int dz) {
            return new Coord(x + dx, y + dy, z + dz);
        }
    }

    private static final int[][] SIX_WAY = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final Map<Coord, String> blueprintBlocks;
    private final Set<Coord> exteriorReachable;
    private final Set<Coord> enclosedAir;
    private final Set<Coord> interiorContained;
    private final Set<Coord> cavitySealing;
    private final Bounds cavityBounds;

    private BlueprintSpatialPlanner(
            int sizeX,
            int sizeY,
            int sizeZ,
            Map<Coord, String> blueprintBlocks,
            Set<Coord> exteriorReachable,
            Set<Coord> enclosedAir,
            Set<Coord> interiorContained,
            Set<Coord> cavitySealing,
            Bounds cavityBounds
    ) {
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.blueprintBlocks = blueprintBlocks;
        this.exteriorReachable = exteriorReachable;
        this.enclosedAir = enclosedAir;
        this.interiorContained = interiorContained;
        this.cavitySealing = cavitySealing;
        this.cavityBounds = cavityBounds;
    }

    public static BlueprintSpatialPlanner analyze(Blueprint blueprint) {
        Objects.requireNonNull(blueprint, "blueprint");
        int sx = blueprint.sizeX();
        int sy = blueprint.sizeY();
        int sz = blueprint.sizeZ();

        Map<Coord, String> blocks = new HashMap<>();
        for (Blueprint.BlueprintBlock b : blueprint.blocks()) {
            String state = blueprint.stateAt(b);
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            blocks.put(new Coord(b.x(), b.y(), b.z()), state);
        }

        Set<Coord> outside = new HashSet<>();
        ArrayDeque<Coord> queue = new ArrayDeque<>();
        for (int x = -1; x <= sx; x++) {
            for (int y = -1; y <= sy; y++) {
                for (int z = -1; z <= sz; z++) {
                    boolean boundary = x == -1 || x == sx || y == -1 || y == sy || z == -1 || z == sz;
                    if (!boundary) {
                        continue;
                    }
                    Coord c = new Coord(x, y, z);
                    if (blocks.containsKey(c)) {
                        continue;
                    }
                    if (outside.add(c)) {
                        queue.add(c);
                    }
                }
            }
        }
        while (!queue.isEmpty()) {
            Coord c = queue.removeFirst();
            for (int[] d : SIX_WAY) {
                Coord n = c.offset(d[0], d[1], d[2]);
                if (n.x < -1 || n.x > sx || n.y < -1 || n.y > sy || n.z < -1 || n.z > sz) {
                    continue;
                }
                if (blocks.containsKey(n)) {
                    continue;
                }
                if (outside.add(n)) {
                    queue.add(n);
                }
            }
        }

        Set<Coord> enclosedAir = new HashSet<>();
        for (int x = 0; x < sx; x++) {
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    Coord c = new Coord(x, y, z);
                    if (!blocks.containsKey(c) && !outside.contains(c)) {
                        enclosedAir.add(c);
                    }
                }
            }
        }

        Bounds cavity = null;
        if (!enclosedAir.isEmpty()) {
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (Coord c : enclosedAir) {
                minX = Math.min(minX, c.x);
                minY = Math.min(minY, c.y);
                minZ = Math.min(minZ, c.z);
                maxX = Math.max(maxX, c.x);
                maxY = Math.max(maxY, c.y);
                maxZ = Math.max(maxZ, c.z);
            }
            cavity = new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
        }

        Set<Coord> interiorContained = new HashSet<>();
        Set<Coord> cavitySealing = new HashSet<>();
        for (Map.Entry<Coord, String> entry : blocks.entrySet()) {
            Coord c = entry.getKey();
            boolean touchesCavity = false;
            boolean touchesExterior = false;
            for (int[] d : SIX_WAY) {
                Coord n = c.offset(d[0], d[1], d[2]);
                if (enclosedAir.contains(n)) {
                    touchesCavity = true;
                }
                if (outside.contains(n)) {
                    touchesExterior = true;
                }
            }
            if (touchesCavity && !touchesExterior && cavity != null && cavity.contains(c.x, c.y, c.z)) {
                interiorContained.add(c);
            }
        }
        if (cavity != null) {
            for (Coord c : blocks.keySet()) {
                if (interiorContained.contains(c)) {
                    continue;
                }
                boolean inCavityShell = c.x >= cavity.minX() - 1 && c.x <= cavity.maxX() + 1
                        && c.y >= cavity.minY() - 1 && c.y <= cavity.maxY() + 1
                        && c.z >= cavity.minZ() - 1 && c.z <= cavity.maxZ() + 1;
                if (inCavityShell && c.y >= cavity.minY()) {
                    cavitySealing.add(c);
                }
            }
        }

        return new BlueprintSpatialPlanner(sx, sy, sz, blocks, outside, enclosedAir,
                interiorContained, cavitySealing, cavity);
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public boolean hasEnclosedCavity() {
        return cavityBounds != null;
    }

    public Bounds cavityBounds() {
        return cavityBounds;
    }

    public int enclosedCavityVolume() {
        return cavityBounds == null ? 0 : cavityBounds.volume();
    }

    public int enclosedAirCount() {
        return enclosedAir.size();
    }

    public int interiorContainedCount() {
        return interiorContained.size();
    }

    public int cavitySealingCount() {
        return cavitySealing.size();
    }

    /**
     * Returns {@code true} for any voxel inside the enclosed cavity (air cells plus interior
     * fixtures such as Supercharged Coils).
     */
    public boolean isEnclosedCavity(int x, int y, int z) {
        if (cavityBounds == null || !cavityBounds.contains(x, y, z)) {
            return false;
        }
        return !cavitySealing.contains(new Coord(x, y, z));
    }

    public boolean isWithinCavityBounds(int x, int y, int z) {
        return cavityBounds != null && cavityBounds.contains(x, y, z);
    }

    public boolean isInteriorContained(int x, int y, int z) {
        return interiorContained.contains(new Coord(x, y, z));
    }

    public boolean isCavitySealing(int x, int y, int z) {
        return cavitySealing.contains(new Coord(x, y, z));
    }

    /**
     * Returns {@code true} only for the final roof/cap blocks above the enclosed cavity that
     * require pre-seal interior scaffolding cleanup and companion evacuation.
     */
    public boolean isCavityRoofSeal(int x, int y, int z) {
        return cavityBounds != null && y > cavityBounds.maxY() && cavitySealing.contains(new Coord(x, y, z));
    }

    public boolean isBlueprintBlock(int x, int y, int z) {
        return blueprintBlocks.containsKey(new Coord(x, y, z));
    }

    public boolean isInsideBlueprintBounds(int x, int y, int z) {
        return x >= 0 && x < sizeX && y >= 0 && y < sizeY && z >= 0 && z < sizeZ;
    }

    /**
     * Returns {@code true} when a temporary scaffolding block at these relative coordinates is in
     * exterior space (outside the blueprint volume or in exterior-reachable air), not a blueprint
     * cell or an enclosed cavity.
     */
    public boolean isExteriorScaffoldCell(int x, int y, int z) {
        Coord c = new Coord(x, y, z);
        if (cavityBounds != null && cavityBounds.contains(x, y, z)) {
            return false;
        }
        if (blueprintBlocks.containsKey(c)) {
            return false;
        }
        if (isInsideBlueprintBounds(x, y, z)) {
            return exteriorReachable.contains(c);
        }
        return true;
    }

    /**
     * Placement penalty used by {@code LocomotionController} / {@code AStarPathfinder} so temporary
     * scaffolding prefers exterior cells over future blueprint cells and enclosed cavities.
     */
    public double scaffoldingPenalty(int x, int y, int z) {
        if (cavityBounds != null && cavityBounds.contains(x, y, z)) {
            return 30.0;
        }
        if (isInsideBlueprintBounds(x, y, z)) {
            return blueprintBlocks.containsKey(new Coord(x, y, z)) ? 12.0 : 8.0;
        }
        return 0.0;
    }

    public List<Integer> interiorContainedIndices(Blueprint blueprint) {
        List<Integer> out = new ArrayList<>();
        List<Blueprint.BlueprintBlock> blocks = blueprint.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            Blueprint.BlueprintBlock b = blocks.get(i);
            if (interiorContained.contains(new Coord(b.x(), b.y(), b.z()))) {
                out.add(i);
            }
        }
        return List.copyOf(out);
    }

    public List<Integer> cavitySealingIndices(Blueprint blueprint) {
        List<Integer> out = new ArrayList<>();
        List<Blueprint.BlueprintBlock> blocks = blueprint.blocks();
        for (int i = 0; i < blocks.size(); i++) {
            Blueprint.BlueprintBlock b = blocks.get(i);
            if (cavitySealing.contains(new Coord(b.x(), b.y(), b.z()))) {
                out.add(i);
            }
        }
        return List.copyOf(out);
    }

    /**
     * Builds a deterministic top-down clear list covering blueprint obstructions, intrusive solid
     * blocks inside enclosed cavities, and fluid sources inside enclosed cavities.
     */
    public List<ClearTarget> buildClearPlan(Blueprint blueprint, ClearProbe probe) {
        Objects.requireNonNull(blueprint, "blueprint");
        Objects.requireNonNull(probe, "probe");
        Map<Coord, ClearTarget> targets = new LinkedHashMap<>();

        List<Blueprint.BlueprintBlock> blocks = blueprint.blocks();
        for (Blueprint.BlueprintBlock b : blocks) {
            String state = blueprint.stateAt(b);
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            if (probe.isBlueprintObstruction(b.x(), b.y(), b.z(), state)) {
                Coord c = new Coord(b.x(), b.y(), b.z());
                targets.put(c, new ClearTarget(b.x(), b.y(), b.z(), ClearKind.OBSTRUCTION,
                        probe.blockIdAt(b.x(), b.y(), b.z()), state));
            }
        }

        if (cavityBounds != null) {
            for (int y = cavityBounds.minY(); y <= cavityBounds.maxY(); y++) {
                for (int z = cavityBounds.minZ(); z <= cavityBounds.maxZ(); z++) {
                    for (int x = cavityBounds.minX(); x <= cavityBounds.maxX(); x++) {
                        Coord c = new Coord(x, y, z);
                        if (blueprintBlocks.containsKey(c)) {
                            continue;
                        }
                        if (probe.isFluidSource(x, y, z)) {
                            targets.put(c, new ClearTarget(x, y, z, ClearKind.FLUID_SOURCE,
                                    probe.blockIdAt(x, y, z), null));
                        } else if (probe.isIntrusiveBlock(x, y, z)) {
                            targets.put(c, new ClearTarget(x, y, z, ClearKind.INTRUSIVE_BLOCK,
                                    probe.blockIdAt(x, y, z), null));
                        }
                    }
                }
            }
        }

        List<ClearTarget> sorted = new ArrayList<>(targets.values());
        sorted.sort(Comparator.comparingInt(ClearTarget::y).reversed()
                .thenComparingInt(ClearTarget::z)
                .thenComparingInt(ClearTarget::x));
        return List.copyOf(sorted);
    }
}

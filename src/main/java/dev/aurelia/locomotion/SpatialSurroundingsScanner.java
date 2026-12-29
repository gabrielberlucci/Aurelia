package dev.aurelia.locomotion;

import dev.aurelia.locomotion.AStarPathfinder.StepAction;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.locomotion.TraversalGeometry.Box;
import dev.aurelia.locomotion.TraversalGeometry.Point;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

/**
 * Bounded, on-demand spatial surroundings summary built on {@link TraversalGeometry} swept-body
 * checks and {@link EnclosureEscapeSolver} enclosure/escape primitives.
 *
 * <p>The scanner only reads chunks for which {@link World#isLoaded(int, int, int)} returns
 * {@code true} and never force-loads chunks. It is pure Java so deterministic room/corridor
 * fixtures run offline in JUnit.
 */
public final class SpatialSurroundingsScanner {

    public static final int DEFAULT_RADIUS = 8;
    public static final int MIN_RADIUS = 3;
    public static final int MAX_RADIUS = 16;
    public static final int MAX_EXITS = 12;
    public static final int MAX_MULTIBLOCKS = 16;
    public static final int MAX_SCAN_BLOCKS = 24_000;

    private static final int MAX_REACH_CELLS = 512;
    private static final int MAX_ESCAPE_CELLS = 512;
    private static final TraversalGeometry.Box PLAYER_BODY =
            new TraversalGeometry.Box(-0.3, 0, -0.3, 0.3, 1.8, 0.3);

    private static final int[][] CARDINALS = {
            {0, 0, -1}, {0, 0, 1}, {1, 0, 0}, {-1, 0, 0}
    };
    private static final int[][] SIX_DIRS = {
            {0, 0, -1}, {0, 0, 1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}
    };
    private static final String[] SIX_DIR_NAMES = {
            "north", "south", "east", "west", "up", "down"
    };

    private static final Set<String> PIPE_CABLE_TOKENS = Set.of(
            "pipe", "pipes", "cable", "cables", "conduit", "conduits", "tube", "tubes",
            "transporter", "transporters", "duct", "ducts", "wire", "wires", "bus"
    );

    private static final Set<String> MACHINE_TOKENS = Set.of(
            "machine", "controller", "reactor", "turbine", "generator", "interface",
            "terminal", "separator", "infuser", "purifier", "crusher", "press",
            "smelter", "energizer", "centrifuge", "electrolyzer", "compressor",
            "assembler", "fabricator", "processor", "enricher", "chamber"
    );

    private static final Set<String> HAZARD_TOKENS = Set.of(
            "lava", "fire", "magma", "cactus", "sweet_berry_bush", "powder_snow", "wither_rose"
    );

    private static final Set<String> DOOR_TOKENS = Set.of("door", "gate", "trapdoor");

    private SpatialSurroundingsScanner() {
    }

    public enum BlockKind {
        OPEN,
        WALL,
        CABLE,
        MACHINE,
        MULTIBLOCK,
        HAZARD,
        DOOR
    }

    public interface World extends PathGrid {
        boolean isLoaded(int x, int y, int z);

        String blockIdAt(int x, int y, int z);

        default String dimension() {
            return "minecraft:overworld";
        }

        default BlockKind kindAt(int x, int y, int z) {
            if (!isLoaded(x, y, z)) {
                return BlockKind.OPEN;
            }
            String id = blockIdAt(x, y, z);
            return classifyBlockKind(id, cellAt(x, y, z));
        }
    }

    public static Map<String, Object> scan(
            World world,
            double centerX,
            double centerY,
            double centerZ,
            int requestedRadius,
            boolean includeMultiblocks,
            boolean allowHover,
            @Nullable MultiblockGrouper.Pos companionPos,
            @Nullable MultiblockGrouper.FormedProbe formedProbe
    ) {
        int radius = Math.clamp(requestedRadius > 0 ? requestedRadius : DEFAULT_RADIUS, MIN_RADIUS, MAX_RADIUS);
        NodePos start = new NodePos(
                (int) Math.floor(centerX),
                (int) Math.floor(centerY),
                (int) Math.floor(centerZ)
        );
        int horizEscape = Math.min(radius, EnclosureEscapeSolver.DEFAULT_ESCAPE_HORIZONTAL_RADIUS);
        int vertEscape = Math.min(radius, EnclosureEscapeSolver.DEFAULT_ESCAPE_VERTICAL_RADIUS);
        boolean startLoaded = world.isLoaded(start.x(), start.y(), start.z());

        EnclosureEscapeSolver.BlockInfo blockInfo = new EnclosureEscapeSolver.BlockInfo() {
            @Override
            public String blockId(int x, int y, int z, CellType cellType) {
                if (!world.isLoaded(x, y, z)) {
                    return "unloaded";
                }
                return world.blockIdAt(x, y, z);
            }

            @Override
            public boolean requiresConfirmationToBreak(int x, int y, int z) {
                return false;
            }
        };

        EnclosureEscapeSolver.EscapeResult groundEscape = startLoaded
                ? EnclosureEscapeSolver.findEscape(
                        world, start, false, MAX_ESCAPE_CELLS, horizEscape, vertEscape, blockInfo)
                : EnclosureEscapeSolver.EscapeResult.inconclusive(0);
        EnclosureEscapeSolver.EscapeResult hoverEscape = startLoaded && allowHover
                ? EnclosureEscapeSolver.findEscape(
                        world, start, true, MAX_ESCAPE_CELLS, horizEscape, vertEscape, blockInfo)
                : null;

        boolean enclosed = startLoaded && groundEscape.status() == EnclosureEscapeSolver.Status.TRAPPED;
        boolean hoverCanEscape = allowHover && hoverEscape != null
                && hoverEscape.status() == EnclosureEscapeSolver.Status.ESCAPED;

        List<ExitCandidate> exitCandidates = new ArrayList<>();
        Set<NodePos> groundReachable = startLoaded
                ? collectGroundReachable(world, start, horizEscape, vertEscape, exitCandidates)
                : Set.of();
        Set<NodePos> hoverReachable = startLoaded && allowHover
                ? collectHoverReachable(world, start, horizEscape, vertEscape)
                : Set.of();

        if (!enclosed && groundEscape.status() == EnclosureEscapeSolver.Status.ESCAPED) {
            for (NodePos p : groundReachable) {
                int maxHoriz = Math.max(Math.abs(p.x() - start.x()), Math.abs(p.z() - start.z()));
                if (maxHoriz >= horizEscape - 1
                        && world.isLoaded(p.x(), p.y(), p.z())
                        && isPassableBody(world, p.x(), p.y(), p.z())) {
                    addExit(exitCandidates, p, "gap", "walk", start);
                }
            }
        }
        if (enclosed || !groundReachable.isEmpty()) {
            for (NodePos p : groundReachable) {
                int maxHoriz = Math.max(Math.abs(p.x() - start.x()), Math.abs(p.z() - start.z()));
                if (maxHoriz >= horizEscape - 1
                        && world.isLoaded(p.x(), p.y(), p.z())
                        && isPassableBody(world, p.x(), p.y(), p.z())) {
                    addExit(exitCandidates, p, "gap", "walk", start);
                }
            }
        }

        // Door exits discovered during the reachable interior BFS are already recorded in exitCandidates.
        collectVerticalExits(world, start, horizEscape, vertEscape, enclosed, allowHover,
                groundReachable, hoverReachable, exitCandidates);

        List<Map<String, Object>> exits = buildExitPayload(exitCandidates, start);
        Map<String, Object> enclosureBounds = null;
        if (enclosed) {
            SpatialBlockageSummary blockage = groundEscape.blockage();
            if (blockage != null) {
                Map<String, Object> min = new LinkedHashMap<>();
                min.put("x", blockage.minX());
                min.put("y", blockage.minY());
                min.put("z", blockage.minZ());
                Map<String, Object> max = new LinkedHashMap<>();
                max.put("x", blockage.maxX());
                max.put("y", blockage.maxY());
                max.put("z", blockage.maxZ());
                Map<String, Object> size = new LinkedHashMap<>();
                size.put("x", blockage.maxX() - blockage.minX() + 1);
                size.put("y", blockage.maxY() - blockage.minY() + 1);
                size.put("z", blockage.maxZ() - blockage.minZ() + 1);
                enclosureBounds = new LinkedHashMap<>();
                enclosureBounds.put("min", min);
                enclosureBounds.put("max", max);
                enclosureBounds.put("size", size);
            } else if (!groundReachable.isEmpty()) {
                enclosureBounds = boundsMap(groundReachable);
            }
        }

        Map<String, Object> directions = new LinkedHashMap<>();
        for (int i = 0; i < SIX_DIRS.length; i++) {
            directions.put(SIX_DIR_NAMES[i], directionReport(world, start, SIX_DIRS[i], radius));
        }

        Map<String, Object> clearance = new LinkedHashMap<>();
        clearance.put("can_walk_out", startLoaded
                && groundEscape.status() == EnclosureEscapeSolver.Status.ESCAPED);
        clearance.put("can_hover_out", hoverCanEscape);
        clearance.put("standing_space", hasStandingSpace(world, start));

        Map<String, Object> obstacles = scanObstacles(world, centerX, centerY, centerZ, radius);
        List<Map<String, Object>> multiblocks = includeMultiblocks
                ? scanMultiblocks(world, centerX, centerY, centerZ, radius, companionPos, formedProbe)
                : List.of();

        Map<String, Object> center = new LinkedHashMap<>();
        center.put("x", round2(centerX));
        center.put("y", round2(centerY));
        center.put("z", round2(centerZ));

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("ok", true);
        root.put("dimension", world.dimension());
        root.put("center", center);
        root.put("radius", radius);
        root.put("loaded", startLoaded);
        root.put("enclosed", enclosed);
        root.put("enclosure_bounds", enclosureBounds);
        root.put("exits", exits);
        root.put("hover_clearance_available", hoverCanEscape || allowHover);
        root.put("directions", directions);
        root.put("clearance", clearance);
        root.put("obstacles_summary", obstacles);
        root.put("multiblocks", multiblocks);
        return root;
    }

    public static boolean isPipeOrCableId(@Nullable String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String path = blockPath(blockId);
        List<String> tokens = tokens(path);
        for (String token : tokens) {
            if (PIPE_CABLE_TOKENS.contains(token)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isMachineId(@Nullable String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String path = blockPath(blockId);
        if (MultiblockGrouper.isStructuralBlock(blockId)) {
            return false;
        }
        if (isPipeOrCableId(blockId)) {
            return false;
        }
        List<String> tokens = tokens(path);
        for (String token : tokens) {
            if (MACHINE_TOKENS.contains(token)) {
                return true;
            }
        }
        for (String token : MACHINE_TOKENS) {
            if (path.endsWith(token) || path.contains("_" + token) || path.contains(token + "_")) {
                return true;
            }
        }
        return false;
    }

    public static BlockKind classifyBlockKind(@Nullable String blockId, CellType cellType) {
        if (cellType == CellType.HAZARD) {
            return BlockKind.HAZARD;
        }
        if (cellType == CellType.DOOR_CLOSED) {
            return BlockKind.DOOR;
        }
        if (blockId == null || blockId.isBlank()) {
            return cellType == CellType.OPEN ? BlockKind.OPEN : BlockKind.WALL;
        }
        String lower = blockId.toLowerCase(Locale.ROOT);
        String path = blockPath(lower);
        List<String> tokens = tokens(path);
        if (path.endsWith(":air") || path.equals("air") || path.endsWith("_air")) {
            return BlockKind.OPEN;
        }
        if (lower.contains("lava") || lower.contains("fire") || lower.contains("magma")
                || lower.contains("cactus") || lower.contains("powder_snow")
                || lower.contains("sweet_berry_bush") || lower.contains("wither_rose")) {
            return BlockKind.HAZARD;
        }
        for (String token : tokens) {
            if (DOOR_TOKENS.contains(token)) {
                return BlockKind.DOOR;
            }
        }
        if (isPipeOrCableId(lower)) {
            return BlockKind.CABLE;
        }
        if (MultiblockGrouper.isStructuralBlock(lower)) {
            return BlockKind.MULTIBLOCK;
        }
        if (isMachineId(lower)) {
            return BlockKind.MACHINE;
        }
        if (cellType == CellType.SOLID || cellType == CellType.TALL_SOLID || cellType == CellType.PORTAL) {
            return BlockKind.WALL;
        }
        return BlockKind.OPEN;
    }

    private static String blockPath(String blockId) {
        String normalized = blockId.trim().toLowerCase(Locale.ROOT);
        int colon = normalized.indexOf(':');
        return colon >= 0 ? normalized.substring(colon + 1) : normalized;
    }

    private static List<String> tokens(String path) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= path.length(); i++) {
            boolean boundary = i == path.length() || !Character.isLetterOrDigit(path.charAt(i));
            if (boundary) {
                if (i > start) {
                    out.add(path.substring(start, i));
                }
                start = i + 1;
            }
        }
        return out;
    }

    private record ExitCandidate(NodePos pos, String kind, String clearance, double distance) {
    }

    private static void addExit(
            List<ExitCandidate> exits,
            NodePos pos,
            String kind,
            String clearance,
            NodePos start
    ) {
        double dist = Math.sqrt(pos.distanceTo(start) * pos.distanceTo(start));
        for (ExitCandidate existing : exits) {
            if (existing.pos().equals(pos) && existing.kind().equals(kind) && existing.clearance().equals(clearance)) {
                return;
            }
        }
        exits.add(new ExitCandidate(pos, kind, clearance, dist));
    }

    private static List<Map<String, Object>> buildExitPayload(List<ExitCandidate> candidates, NodePos start) {
        Map<String, ExitCandidate> deduped = new LinkedHashMap<>();
        for (ExitCandidate candidate : candidates) {
            String key = candidate.kind() + "|" + candidate.clearance() + "|" + candidate.pos().x()
                    + "," + candidate.pos().y() + "," + candidate.pos().z();
            ExitCandidate existing = deduped.get(key);
            if (existing == null || candidate.distance() < existing.distance()) {
                deduped.put(key, candidate);
            }
        }
        List<ExitCandidate> sorted = new ArrayList<>(deduped.values());
        sorted.sort(Comparator.comparingDouble(ExitCandidate::distance)
                .thenComparing(e -> e.kind())
                .thenComparing(e -> e.pos().y())
                .thenComparing(e -> e.pos().x())
                .thenComparing(e -> e.pos().z()));
        int limit = Math.min(MAX_EXITS, sorted.size());
        List<Map<String, Object>> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            ExitCandidate e = sorted.get(i);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("pos", new MultiblockGrouper.Pos(e.pos().x(), e.pos().y(), e.pos().z()).toMap());
            entry.put("kind", e.kind());
            entry.put("clearance", e.clearance());
            entry.put("distance", round2(e.distance()));
            out.add(entry);
        }
        return out;
    }

    private static Set<NodePos> collectGroundReachable(
            World world,
            NodePos start,
            int horizRadius,
            int vertRadius,
            List<ExitCandidate> exitCandidates
    ) {
        Set<NodePos> visited = new LinkedHashSet<>();
        Queue<NodePos> queue = new ArrayDeque<>();
        if (!world.isLoaded(start.x(), start.y(), start.z()) || !isPassableBody(world, start.x(), start.y(), start.z())) {
            return visited;
        }
        visited.add(start);
        queue.add(start);

        while (!queue.isEmpty() && visited.size() < MAX_REACH_CELLS) {
            NodePos current = queue.poll();
            int x = current.x();
            int y = current.y();
            int z = current.z();
            CellType feet = world.cellAt(x, y, z);
            boolean inWater = feet == CellType.WATER;
            boolean onClimbable = feet == CellType.CLIMBABLE
                    || world.cellAt(x, y + 1, z) == CellType.CLIMBABLE;

            for (int[] d : CARDINALS) {
                int nx = x + d[0];
                int nz = z + d[2];
                NodePos flat = new NodePos(nx, y, nz);
                if (!withinBounds(flat, start, horizRadius, vertRadius) || !world.isLoaded(nx, y, nz)) {
                    continue;
                }
                if (isPassableBody(world, nx, y, nz)) {
                    if (hasSupportOrWater(world, nx, y, nz)) {
                        enqueue(visited, queue, flat);
                    } else {
                        for (int drop = 1; drop <= 3; drop++) {
                            int ny = y - drop;
                            if (!withinBounds(new NodePos(nx, ny, nz), start, horizRadius, vertRadius)
                                    || !world.isLoaded(nx, ny, nz)) {
                                break;
                            }
                            CellType cell = world.cellAt(nx, ny, nz);
                            if (cell == CellType.HAZARD || cell == CellType.SOLID
                                    || cell == CellType.TALL_SOLID || cell == CellType.DOOR_CLOSED) {
                                break;
                            }
                            if (!isPassableBody(world, nx, ny, nz)) {
                                break;
                            }
                            if (cell == CellType.WATER || hasSupportOrWater(world, nx, ny, nz)) {
                                enqueue(visited, queue, new NodePos(nx, ny, nz));
                                break;
                            }
                        }
                    }
                } else {
                    CellType neighborFeet = world.cellAt(nx, y, nz);
                    CellType neighborHead = world.cellAt(nx, y + 1, nz);
                    boolean door = neighborFeet == CellType.DOOR_CLOSED || neighborHead == CellType.DOOR_CLOSED;
                    if (door && canOpenDoor(world, nx, y, nz)) {
                        NodePos doorPos = neighborFeet == CellType.DOOR_CLOSED
                                ? flat : new NodePos(nx, y + 1, nz);
                        NodePos beyond = new NodePos(nx + d[0], y, nz + d[2]);
                        if (world.isLoaded(beyond.x(), beyond.y(), beyond.z())
                                && isPassableBody(world, beyond.x(), beyond.y(), beyond.z())) {
                            addExit(exitCandidates, doorPos, "door", "walk", start);
                            if (withinBounds(beyond, start, horizRadius, vertRadius)) {
                                enqueue(visited, queue, beyond);
                            }
                        }
                    }
                }

                // Jump up one block.
                boolean onPartial = feet == CellType.PARTIAL_STEP;
                boolean headroom = isPassableSingle(world, x, y + 2, z);
                NodePos up = new NodePos(nx, y + 1, nz);
                if (headroom && withinBounds(up, start, horizRadius, vertRadius)
                        && (isSolidSupport(world.cellAt(x, y - 1, z)) || onPartial || inWater || onClimbable)
                        && isPassableBody(world, nx, y + 1, nz)
                        && hasSupportOrWater(world, nx, y + 1, nz)) {
                    enqueue(visited, queue, up);
                }
            }

            if (onClimbable) {
                for (int dy : new int[]{1, -1}) {
                    NodePos vertical = new NodePos(x, y + dy, z);
                    if (withinBounds(vertical, start, horizRadius, vertRadius)
                            && isPassableBody(world, x, y + dy, z)) {
                        enqueue(visited, queue, vertical);
                    }
                }
            }
            if (inWater) {
                NodePos up = new NodePos(x, y + 1, z);
                if (withinBounds(up, start, horizRadius, vertRadius) && isPassableBody(world, x, y + 1, z)) {
                    enqueue(visited, queue, up);
                }
            }
        }
        return visited;
    }

    private static Set<NodePos> collectHoverReachable(
            World world,
            NodePos start,
            int horizRadius,
            int vertRadius
    ) {
        Set<NodePos> visited = new LinkedHashSet<>();
        Queue<NodePos> queue = new ArrayDeque<>();
        if (!world.isLoaded(start.x(), start.y(), start.z()) || !isPassableBody(world, start.x(), start.y(), start.z())) {
            return visited;
        }
        visited.add(start);
        queue.add(start);
        while (!queue.isEmpty() && visited.size() < MAX_REACH_CELLS) {
            NodePos current = queue.poll();
            for (int[] d : SIX_DIRS) {
                NodePos next = current.offset(d[0], d[1], d[2]);
                if (!withinBounds(next, start, horizRadius + 1, vertRadius + 1)
                        || !world.isLoaded(next.x(), next.y(), next.z())
                        || visited.contains(next)) {
                    continue;
                }
                if (world.canHover(current, next) && isPassableBody(world, next.x(), next.y(), next.z())) {
                    visited.add(next);
                    queue.add(next);
                }
            }
        }
        return visited;
    }

    private static void collectVerticalExits(
            World world,
            NodePos start,
            int horizRadius,
            int vertRadius,
            boolean enclosed,
            boolean allowHover,
            Set<NodePos> groundReachable,
            Set<NodePos> hoverReachable,
            List<ExitCandidate> exitCandidates
    ) {
        // Vertical column directly above the companion / ceiling opening search.
        Integer roofHoleY = null;
        boolean columnClearToTop = true;
        int topY = start.y() + vertRadius;
        for (int y = start.y() + 1; y <= topY; y++) {
            if (!world.isLoaded(start.x(), y, start.z())
                    || !isPassableSingle(world, start.x(), y, start.z())
                    || !isPassableSingle(world, start.x(), y + 1, start.z())) {
                columnClearToTop = false;
                break;
            }
            if (y > start.y() + 1 && roofHoleY == null) {
                int blockedSides = 0;
                for (int[] d : CARDINALS) {
                    if (!world.isLoaded(start.x() + d[0], y, start.z() + d[2])
                            || isBlockingCell(world.cellAt(start.x() + d[0], y, start.z() + d[2]))) {
                        blockedSides++;
                    }
                }
                if (blockedSides >= 2) {
                    roofHoleY = y;
                }
            }
        }
        if (columnClearToTop) {
            if (roofHoleY != null) {
                addExit(exitCandidates, new NodePos(start.x(), roofHoleY, start.z()),
                        "ceiling_opening", "hover", start);
            } else if (allowHover || !enclosed) {
                addExit(exitCandidates, new NodePos(start.x(), topY, start.z()),
                        "open_sky", "hover", start);
            }
        }

        if (!allowHover) {
            return;
        }
        // Detect holes in ceilings reachable by hover, not only the column directly above start.
        Set<NodePos> hoverCandidates = new LinkedHashSet<>(hoverReachable);
        if (hoverCandidates.isEmpty() && enclosed) {
            hoverCandidates.addAll(groundReachable);
        }
        for (NodePos p : hoverCandidates) {
            // Only a column that actually reaches open sky above the roof counts as a ceiling exit.
            int columnTop = start.y() + vertRadius;
            boolean columnOpen = true;
            for (int y = p.y() + 1; y <= columnTop + 1; y++) {
                if (!world.isLoaded(p.x(), y, p.z()) || !isPassableSingle(world, p.x(), y, p.z())) {
                    columnOpen = false;
                    break;
                }
            }
            if (!columnOpen) {
                continue;
            }
            for (int y = p.y() + 1; y <= columnTop; y++) {
                boolean loadedSides = true;
                int blockedSides = 0;
                for (int[] d : CARDINALS) {
                    int nx = p.x() + d[0];
                    int nz = p.z() + d[2];
                    if (!world.isLoaded(nx, y, nz)) {
                        loadedSides = false;
                        break;
                    }
                    if (isBlockingCell(world.cellAt(nx, y, nz))) {
                        blockedSides++;
                    }
                }
                if (loadedSides && blockedSides >= 2) {
                    addExit(exitCandidates, new NodePos(p.x(), y, p.z()),
                            "ceiling_opening", "hover", start);
                    break;
                }
            }
        }
    }

    private static Map<String, Object> boundsMap(Set<NodePos> cells) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (NodePos p : cells) {
            if (p.x() < minX) minX = p.x();
            if (p.y() < minY) minY = p.y();
            if (p.z() < minZ) minZ = p.z();
            if (p.x() > maxX) maxX = p.x();
            if (p.y() > maxY) maxY = p.y();
            if (p.z() > maxZ) maxZ = p.z();
        }
        Map<String, Object> min = new LinkedHashMap<>();
        min.put("x", minX);
        min.put("y", minY);
        min.put("z", minZ);
        Map<String, Object> max = new LinkedHashMap<>();
        max.put("x", maxX);
        max.put("y", maxY);
        max.put("z", maxZ);
        Map<String, Object> size = new LinkedHashMap<>();
        size.put("x", maxX - minX + 1);
        size.put("y", maxY - minY + 1);
        size.put("z", maxZ - minZ + 1);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("min", min);
        out.put("max", max);
        out.put("size", size);
        return out;
    }

    private static Map<String, Object> directionReport(World world, NodePos start, int[] dir, int radius) {
        int clearDistance = 0;
        String blockId = null;
        String obstruction = "open";
        boolean vertical = dir[1] != 0;
        for (int step = 1; step <= radius; step++) {
            int y = vertical
                    ? (dir[1] > 0 ? start.y() + 1 + step : start.y() - step)
                    : start.y();
            int x = start.x() + dir[0] * step;
            int z = start.z() + dir[2] * step;
            if (!world.isLoaded(x, y, z)) {
                break;
            }
            if (!vertical) {
                if (!world.isLoaded(x, y + 1, z)) {
                    break;
                }
                String feetKind = obstructionAt(world, x, y, z);
                if (!"open".equals(feetKind)) {
                    blockId = world.blockIdAt(x, y, z);
                    obstruction = feetKind;
                    break;
                }
                String headKind = obstructionAt(world, x, y + 1, z);
                if (!"open".equals(headKind)) {
                    blockId = world.blockIdAt(x, y + 1, z);
                    obstruction = headKind;
                    break;
                }
            } else {
                String kind = obstructionAt(world, x, y, z);
                if (!"open".equals(kind)) {
                    blockId = world.blockIdAt(x, y, z);
                    obstruction = kind;
                    break;
                }
            }
            clearDistance++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("clear_distance", clearDistance);
        out.put("obstructed", !"open".equals(obstruction));
        out.put("block_id", blockId);
        out.put("obstruction", obstruction);
        return out;
    }

    private static String obstructionAt(World world, int x, int y, int z) {
        CellType type = world.cellAt(x, y, z);
        BlockKind kind = world.kindAt(x, y, z);
        return switch (kind) {
            case CABLE -> "cable";
            case MACHINE -> "machine";
            case MULTIBLOCK -> "multiblock";
            case HAZARD -> "hazard";
            case DOOR -> "door";
            case WALL -> "wall";
            case OPEN -> switch (type) {
                case SOLID, TALL_SOLID, PORTAL -> "wall";
                case HAZARD -> "hazard";
                case DOOR_CLOSED -> "door";
                default -> "open";
            };
        };
    }

    private static boolean canWalkOut(World world, NodePos start) {
        for (int[] d : CARDINALS) {
            int nx = start.x() + d[0];
            int nz = start.z() + d[2];
            if (!world.isLoaded(nx, start.y(), nz)) {
                continue;
            }
            if (isPassableBody(world, nx, start.y(), nz)
                    && (hasSupportOrWater(world, nx, start.y(), nz) || world.cellAt(nx, start.y(), nz) == CellType.PARTIAL_STEP)) {
                return true;
            }
            if (canOpenDoor(world, nx, start.y(), nz)) {
                return true;
            }
        }
        return false;
    }

    private static boolean canHoverOut(World world, NodePos start) {
        for (int[] d : SIX_DIRS) {
            NodePos next = start.offset(d[0], d[1], d[2]);
            if (!world.isLoaded(next.x(), next.y(), next.z())) {
                continue;
            }
            if (world.canHover(start, next) && isPassableBody(world, next.x(), next.y(), next.z())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasStandingSpace(World world, NodePos start) {
        if (!world.isLoaded(start.x(), start.y(), start.z())) {
            return false;
        }
        if (isPassableBody(world, start.x(), start.y(), start.z())
                && (isSolidSupport(world.cellAt(start.x(), start.y() - 1, start.z()))
                || world.cellAt(start.x(), start.y(), start.z()) == CellType.WATER
                || world.cellAt(start.x(), start.y(), start.z()) == CellType.CLIMBABLE)) {
            // Reuse TraversalGeometry swept-body validation against nearby blocking cells.
            TraversalGeometry.Shapes shapes = bounds -> {
                List<Box> boxes = new ArrayList<>();
                int minX = (int) Math.floor(bounds.minX()) - 1;
                int maxX = (int) Math.ceil(bounds.maxX()) + 1;
                int minY = (int) Math.floor(bounds.minY()) - 1;
                int maxY = (int) Math.ceil(bounds.maxY()) + 1;
                int minZ = (int) Math.floor(bounds.minZ()) - 1;
                int maxZ = (int) Math.ceil(bounds.maxZ()) + 1;
                for (int x = minX; x <= maxX; x++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        for (int y = minY; y <= maxY; y++) {
                            if (!world.isLoaded(x, y, z)) {
                                return null;
                            }
                            CellType cell = world.cellAt(x, y, z);
                            if (cell == CellType.SOLID || cell == CellType.TALL_SOLID
                                    || cell == CellType.HAZARD || cell == CellType.DOOR_CLOSED) {
                                boxes.add(new Box(x, y, z, x + 1, y + 1, z + 1));
                            } else if (cell == CellType.PARTIAL_STEP) {
                                boxes.add(new Box(x, y, z, x + 1, y + 0.6, z + 1));
                            }
                        }
                    }
                }
                return boxes;
            };
            Point center = Point.center(start);
            boolean grounded = TraversalGeometry.grounded(shapes, PLAYER_BODY, start) != null;
            boolean clear = TraversalGeometry.clear(shapes, PLAYER_BODY, center, center);
            return grounded && clear;
        }
        return false;
    }

    private static Map<String, Object> scanObstacles(
            World world,
            double cx, double cy, double cz,
            int radius
    ) {
        int[] cable = new int[]{0};
        int[] machine = new int[]{0};
        int[] hazard = new int[]{0};
        Map<String, Object> nearestCable = new LinkedHashMap<>();
        Map<String, Object> nearestMachine = new LinkedHashMap<>();
        Map<String, Object> nearestHazard = new LinkedHashMap<>();
        double[] bestCable = new double[]{Double.MAX_VALUE};
        double[] bestMachine = new double[]{Double.MAX_VALUE};
        double[] bestHazard = new double[]{Double.MAX_VALUE};

        int centerX = (int) Math.floor(cx);
        int centerY = (int) Math.floor(cy);
        int centerZ = (int) Math.floor(cz);
        int minY = centerY - radius;
        int maxY = centerY + radius;
        double radiusSq = (double) radius * radius;
        int scanned = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int horizSq = dx * dx + dz * dz;
                if (horizSq > radius * radius) {
                    continue;
                }
                int bx = centerX + dx;
                int bz = centerZ + dz;
                for (int by = minY; by <= maxY; by++) {
                    int dy = by - centerY;
                    double distSq = (double) horizSq + (double) dy * dy;
                    if (distSq > radiusSq) {
                        continue;
                    }
                    if (++scanned > MAX_SCAN_BLOCKS) {
                        break;
                    }
                    if (!world.isLoaded(bx, by, bz)) {
                        continue;
                    }
                    String id = world.blockIdAt(bx, by, bz);
                    if (id == null || id.endsWith(":air") || id.equals("minecraft:air")
                            || id.endsWith("_air")) {
                        continue;
                    }
                    CellType cell = world.cellAt(bx, by, bz);
                    BlockKind kind = world.kindAt(bx, by, bz);
                    if (kind == BlockKind.OPEN && cell == CellType.OPEN && !isPipeOrCableId(id)
                            && !isMachineId(id)) {
                        continue;
                    }
                    double dist = Math.sqrt((bx + 0.5 - cx) * (bx + 0.5 - cx)
                            + (by + 0.5 - cy) * (by + 0.5 - cy)
                            + (bz + 0.5 - cz) * (bz + 0.5 - cz));
                    if (kind == BlockKind.CABLE) {
                        cable[0]++;
                        if (dist < bestCable[0]) {
                            bestCable[0] = dist;
                            nearestCable.clear();
                            nearestCable.put("pos", new MultiblockGrouper.Pos(bx, by, bz).toMap());
                            nearestCable.put("block_id", id);
                            nearestCable.put("distance", round2(dist));
                        }
                    } else if (kind == BlockKind.MACHINE) {
                        machine[0]++;
                        if (dist < bestMachine[0]) {
                            bestMachine[0] = dist;
                            nearestMachine.clear();
                            nearestMachine.put("pos", new MultiblockGrouper.Pos(bx, by, bz).toMap());
                            nearestMachine.put("block_id", id);
                            nearestMachine.put("distance", round2(dist));
                        }
                    } else if (kind == BlockKind.HAZARD) {
                        hazard[0]++;
                        if (dist < bestHazard[0]) {
                            bestHazard[0] = dist;
                            nearestHazard.clear();
                            nearestHazard.put("pos", new MultiblockGrouper.Pos(bx, by, bz).toMap());
                            nearestHazard.put("block_id", id);
                            nearestHazard.put("distance", round2(dist));
                        }
                    }
                }
                if (scanned > MAX_SCAN_BLOCKS) {
                    break;
                }
            }
            if (scanned > MAX_SCAN_BLOCKS) {
                break;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pipes_cables", categorySummary(cable[0], nearestCable));
        out.put("machines", categorySummary(machine[0], nearestMachine));
        out.put("hazards", categorySummary(hazard[0], nearestHazard));
        return out;
    }

    private static Map<String, Object> categorySummary(int count, Map<String, Object> nearest) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", count);
        out.put("nearest", nearest.isEmpty() ? null : nearest);
        return out;
    }

    private static List<Map<String, Object>> scanMultiblocks(
            World world,
            double cx, double cy, double cz,
            int radius,
            @Nullable MultiblockGrouper.Pos companionPos,
            @Nullable MultiblockGrouper.FormedProbe formedProbe
    ) {
        MultiblockGrouper.WorldView view = new MultiblockGrouper.WorldView() {
            @Override
            public boolean isLoaded(int x, int y, int z) {
                return world.isLoaded(x, y, z);
            }

            @Override
            public String blockId(int x, int y, int z) {
                return world.isLoaded(x, y, z) ? world.blockIdAt(x, y, z) : null;
            }
        };
        Set<MultiblockGrouper.Pos> seeds = new LinkedHashSet<>();
        int centerX = (int) Math.floor(cx);
        int centerY = (int) Math.floor(cy);
        int centerZ = (int) Math.floor(cz);
        int seedRadius = radius + 1;
        double radiusSq = (double) seedRadius * seedRadius;
        for (int dx = -seedRadius; dx <= seedRadius; dx++) {
            for (int dz = -seedRadius; dz <= seedRadius; dz++) {
                int horizSq = dx * dx + dz * dz;
                if (horizSq > seedRadius * seedRadius) {
                    continue;
                }
                int bx = centerX + dx;
                int bz = centerZ + dz;
                for (int by = centerY - seedRadius; by <= centerY + seedRadius; by++) {
                    int dy = by - centerY;
                    if ((double) horizSq + (double) dy * dy > radiusSq) {
                        continue;
                    }
                    if (!world.isLoaded(bx, by, bz)) {
                        continue;
                    }
                    String id = world.blockIdAt(bx, by, bz);
                    if (MultiblockGrouper.isStructuralBlock(id)) {
                        seeds.add(new MultiblockGrouper.Pos(bx, by, bz));
                    }
                }
            }
        }
        if (seeds.isEmpty()) {
            return List.of();
        }
        MultiblockGrouper.GroupingResult grouped = MultiblockGrouper.group(
                view, seeds, companionPos, formedProbe, MultiblockGrouper.DEFAULT_MAX_VISITED
        );
        List<MultiblockGrouper.Multiblock> intersecting = new ArrayList<>();
        for (MultiblockGrouper.Multiblock mb : grouped.multiblocks()) {
            if (mb.bounds().distanceTo(cx, cy, cz) <= radius + 1.0) {
                intersecting.add(mb);
            }
        }
        intersecting.sort(Comparator.comparingDouble(mb -> mb.bounds().distanceTo(cx, cy, cz)));
        int limit = Math.min(MAX_MULTIBLOCKS, intersecting.size());
        List<Map<String, Object>> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            out.add(intersecting.get(i).toMap());
        }
        return out;
    }

    private static boolean enqueue(Set<NodePos> visited, Queue<NodePos> queue, NodePos pos) {
        if (visited.add(pos)) {
            queue.add(pos);
            return true;
        }
        return false;
    }

    private static boolean withinBounds(NodePos pos, NodePos start, int horiz, int vert) {
        return Math.abs(pos.x() - start.x()) <= horiz + 1
                && Math.abs(pos.z() - start.z()) <= horiz + 1
                && pos.y() - start.y() <= vert + 1
                && start.y() - pos.y() <= vert + 1;
    }

    private static boolean isPassableBody(World world, int x, int y, int z) {
        return isPassableSingle(world, x, y, z) && isPassableSingle(world, x, y + 1, z);
    }

    private static boolean isPassableSingle(World world, int x, int y, int z) {
        if (!world.isLoaded(x, y, z)) {
            return false;
        }
        CellType type = world.cellAt(x, y, z);
        return type == CellType.OPEN
                || type == CellType.WATER
                || type == CellType.CLIMBABLE
                || type == CellType.PARTIAL_STEP;
    }

    private static boolean hasSupportOrWater(World world, int x, int y, int z) {
        CellType feet = world.cellAt(x, y, z);
        if (feet == CellType.WATER || feet == CellType.CLIMBABLE || feet == CellType.PARTIAL_STEP) {
            return true;
        }
        return isSolidSupport(world.cellAt(x, y - 1, z));
    }

    private static boolean isSolidSupport(CellType type) {
        return type == CellType.SOLID || type == CellType.CLIMBABLE;
    }

    private static boolean isBlockingCell(CellType cell) {
        return cell == CellType.SOLID
                || cell == CellType.TALL_SOLID
                || cell == CellType.HAZARD
                || cell == CellType.DOOR_CLOSED;
    }

    private static boolean canOpenDoor(World world, int x, int y, int z) {
        boolean feetDoor = world.cellAt(x, y, z) == CellType.DOOR_CLOSED;
        boolean headDoor = world.cellAt(x, y + 1, z) == CellType.DOOR_CLOSED;
        if (!feetDoor && !headDoor) {
            return false;
        }
        if (feetDoor && !world.canInteractDoor(x, y, z)) {
            return false;
        }
        if (headDoor && !world.canInteractDoor(x, y + 1, z)) {
            return false;
        }
        return true;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}

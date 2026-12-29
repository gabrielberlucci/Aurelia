package dev.aurelia.locomotion;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

/**
 * Pure-Java connected-component multiblock clustering and casing deduplication.
 *
 * <p>Structural blocks are clustered by 6-way connectivity when they share a namespace and a
 * compatible structural family. Specific families (SPS, reactor, turbine, boiler, etc.) dominate
 * generic structural components (casing, glass, frame, port, valve, controller, hatch, vent,
 * coil, cell), while genuinely different specific families stay separate. Clustering is bounded
 * by a visited-node budget and never touches unloaded chunks (callers gate reads with
 * {@link WorldView#isLoaded(int, int, int)}).
 */
public final class MultiblockGrouper {

    public static final int DEFAULT_MAX_VISITED = 4096;
    public static final int MAX_AXIS_SPAN = 64;
    public static final int MAX_BLOCK_TYPES = 8;
    public static final int MAX_PORTS = 64;

    private static final Set<String> STRUCTURAL_TOKENS = Set.of(
            "casing", "frame", "glass", "port", "valve", "controller", "hatch", "vent",
            "coil", "cell", "reactor", "turbine", "boiler", "matrix", "sps", "evaporation",
            "smeltery", "foundry", "assembler", "multiblock", "structure", "structural",
            "shell", "core", "chamber", "tower"
    );

    private static final Set<String> PORT_CONTROLLER_TOKENS = Set.of(
            "port", "valve", "controller", "hatch", "vent", "interface", "terminal",
            "connector", "input", "output", "import", "export"
    );

    private static final List<String> SPECIFIC_FAMILY_HINTS = List.of(
            "sps", "fusion", "fission", "reactor", "turbine", "boiler", "matrix",
            "evaporation", "smeltery", "foundry", "assembler", "accelerator", "cyclotron",
            "distillation", "spallation"
    );

    private static final int[][] NEIGHBORS = {
            {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
    };

    private static final int[][] SIX_DIRS = {
            {0, 0, -1}, {0, 0, 1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}
    };
    private static final String[] SIX_DIR_NAMES = {
            "north", "south", "east", "west", "up", "down"
    };

    private MultiblockGrouper() {
    }

    public record Pos(int x, int y, int z) {
        public Pos offset(int dx, int dy, int dz) {
            return new Pos(x + dx, y + dy, z + dz);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("x", x);
            out.put("y", y);
            out.put("z", z);
            return out;
        }
    }

    public record Bounds(
            int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ
    ) {
        public int sizeX() {
            return maxX - minX + 1;
        }

        public int sizeY() {
            return maxY - minY + 1;
        }

        public int sizeZ() {
            return maxZ - minZ + 1;
        }

        public boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        public boolean contains(double x, double y, double z) {
            return x >= minX && x <= maxX + 1.0
                    && y >= minY && y <= maxY + 1.0
                    && z >= minZ && z <= maxZ + 1.0;
        }

        public double distanceTo(double x, double y, double z) {
            double dx = x < minX ? minX - x : (x > maxX + 1.0 ? x - (maxX + 1.0) : 0.0);
            double dy = y < minY ? minY - y : (y > maxY + 1.0 ? y - (maxY + 1.0) : 0.0);
            double dz = z < minZ ? minZ - z : (z > maxZ + 1.0 ? z - (maxZ + 1.0) : 0.0);
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> min = new LinkedHashMap<>();
            min.put("x", minX);
            min.put("y", minY);
            min.put("z", minZ);
            Map<String, Object> max = new LinkedHashMap<>();
            max.put("x", maxX);
            max.put("y", maxY);
            max.put("z", maxZ);
            Map<String, Object> size = new LinkedHashMap<>();
            size.put("x", sizeX());
            size.put("y", sizeY());
            size.put("z", sizeZ());
            Map<String, Object> bounds = new LinkedHashMap<>();
            bounds.put("min", min);
            bounds.put("max", max);
            bounds.put("size", size);
            return bounds;
        }
    }

    public record Classification(
            String modId,
            @Nullable String specificFamily,
            @Nullable String structuralFamily,
            boolean portOrController
    ) {
        public String family() {
            return specificFamily != null ? specificFamily : (structuralFamily != null ? structuralFamily : "generic");
        }
    }

    public interface WorldView {
        default boolean isLoaded(int x, int y, int z) {
            return true;
        }

        @Nullable
        String blockId(int x, int y, int z);
    }

    public record FormedInfo(
            @Nullable Boolean formed,
            @Nullable Bounds bounds
    ) {
    }

    @FunctionalInterface
    public interface FormedProbe {
        @Nullable
        FormedInfo probe(int x, int y, int z, String blockId);
    }

    public record Port(
            String blockId,
            Pos pos,
            List<String> exposedFaces
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("block_id", blockId);
            out.put("pos", pos.toMap());
            out.put("exposed_faces", exposedFaces);
            return out;
        }
    }

    public record Multiblock(
            String family,
            String modId,
            @Nullable Boolean formed,
            int blockCount,
            Bounds bounds,
            boolean companionInside,
            List<Map<String, Object>> blockTypes,
            List<Port> portsAndControllers,
            List<Pos> blocks
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("family", family);
            out.put("mod_id", modId);
            out.put("formed", formed);
            out.put("block_count", blockCount);
            out.put("bounds", bounds.toMap());
            out.put("companion_inside", companionInside);
            out.put("block_types", blockTypes);
            List<Map<String, Object>> ports = new ArrayList<>(portsAndControllers.size());
            for (Port port : portsAndControllers) {
                ports.add(port.toMap());
            }
            out.put("ports_and_controllers", ports);
            return out;
        }

        public boolean contains(Pos pos) {
            return blocks.contains(pos);
        }
    }

    public record GroupingResult(
            List<Multiblock> multiblocks,
            Set<Pos> groupedPositions
    ) {
        public boolean isGrouped(Pos pos) {
            return groupedPositions.contains(pos);
        }
    }

    public static boolean isStructuralBlock(@Nullable String blockId) {
        return classify(blockId) != null;
    }

    @Nullable
    public static Classification classify(@Nullable String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return null;
        }
        String normalized = blockId.trim().toLowerCase(Locale.ROOT);
        int colon = normalized.indexOf(':');
        String modId = colon > 0 ? normalized.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? normalized.substring(colon + 1) : normalized;
        if (path.isEmpty()) {
            return null;
        }
        List<String> tokens = tokenize(path);

        String specific = null;
        for (String hint : SPECIFIC_FAMILY_HINTS) {
            if (containsTokenOrPart(tokens, path, hint)) {
                specific = hint;
                break;
            }
        }

        String structural = null;
        for (String token : tokens) {
            if (STRUCTURAL_TOKENS.contains(token)) {
                structural = token;
                break;
            }
        }
        if (structural == null && specific != null) {
            for (String token : STRUCTURAL_TOKENS) {
                if (path.endsWith(token) || path.contains(token + "_") || path.contains("_" + token)) {
                    structural = token;
                    break;
                }
            }
        }
        if (structural == null) {
            return null;
        }

        boolean portOrController = false;
        for (String token : tokens) {
            if (PORT_CONTROLLER_TOKENS.contains(token)) {
                portOrController = true;
                break;
            }
        }
        if (!portOrController) {
            for (String token : PORT_CONTROLLER_TOKENS) {
                if (path.endsWith(token) || path.contains(token + "_") || path.contains("_" + token)
                        || path.endsWith(token + "casing") || path.contains(token + "casing")) {
                    portOrController = true;
                    break;
                }
            }
        }
        return new Classification(modId, specific, structural, portOrController);
    }

    private static boolean containsTokenOrPart(List<String> tokens, String path, String hint) {
        if (tokens.contains(hint)) {
            return true;
        }
        // Compound mod names such as reinforced_reactorcasing or sps_casing.
        return path.contains(hint);
    }

    private static List<String> tokenize(String path) {
        List<String> tokens = new ArrayList<>();
        int start = 0;
        for (int i = 0; i <= path.length(); i++) {
            boolean boundary = i == path.length() || !Character.isLetterOrDigit(path.charAt(i));
            if (boundary) {
                if (i > start) {
                    tokens.add(path.substring(start, i));
                }
                start = i + 1;
            }
        }
        return tokens;
    }

    private static boolean compatible(Classification a, Classification b) {
        if (!a.modId().equals(b.modId())) {
            return false;
        }
        if (a.specificFamily() != null && b.specificFamily() != null
                && !a.specificFamily().equals(b.specificFamily())) {
            return false;
        }
        return true;
    }

    public static GroupingResult group(
            WorldView view,
            Collection<Pos> seeds,
            @Nullable Pos companionPos,
            @Nullable FormedProbe formedProbe,
            int maxVisited
    ) {
        Objects.requireNonNull(view, "view");
        int budget = Math.max(32, maxVisited);
        Set<Pos> visited = new HashSet<>();
        Set<Pos> groupedPositions = new LinkedHashSet<>();
        List<Multiblock> groups = new ArrayList<>();
        Map<Pos, Classification> classCache = new HashMap<>();

        if (seeds != null) {
            for (Pos seed : seeds) {
                if (seed == null || visited.contains(seed) || visited.size() >= budget) {
                    continue;
                }
                if (!view.isLoaded(seed.x(), seed.y(), seed.z())) {
                    continue;
                }
                String seedId = view.blockId(seed.x(), seed.y(), seed.z());
                Classification seedClass = classify(seedId);
                if (seedClass == null) {
                    continue;
                }
                List<Pos> cluster = new ArrayList<>();
                Queue<Pos> queue = new ArrayDeque<>();
                queue.add(seed);
                visited.add(seed);
                classCache.put(seed, seedClass);
                Map<Pos, String> idByPos = new LinkedHashMap<>();
                idByPos.put(seed, seedId);

                while (!queue.isEmpty() && cluster.size() < budget && visited.size() <= budget + 64) {
                    Pos current = queue.poll();
                    cluster.add(current);
                    Classification currentClass = classCache.get(current);
                    String currentId = idByPos.get(current);
                    if (Math.abs(current.x() - seed.x()) > MAX_AXIS_SPAN
                            || Math.abs(current.y() - seed.y()) > MAX_AXIS_SPAN
                            || Math.abs(current.z() - seed.z()) > MAX_AXIS_SPAN) {
                        continue;
                    }
                    for (int[] d : NEIGHBORS) {
                        if (visited.size() >= budget + 64) {
                            break;
                        }
                        Pos next = current.offset(d[0], d[1], d[2]);
                        if (visited.contains(next) || !view.isLoaded(next.x(), next.y(), next.z())) {
                            continue;
                        }
                        Classification nextClass = classCache.get(next);
                        String nextId;
                        if (nextClass == null) {
                            nextId = view.blockId(next.x(), next.y(), next.z());
                            nextClass = classify(nextId);
                            if (nextClass == null || !compatible(currentClass, nextClass)) {
                                continue;
                            }
                            classCache.put(next, nextClass);
                            idByPos.put(next, nextId);
                        }
                        if (!compatible(currentClass, nextClass)) {
                            continue;
                        }
                        visited.add(next);
                        queue.add(next);
                    }
                }

                if (cluster.size() < 2) {
                    // A lone structural block is not emitted as a whole multiblock.
                    continue;
                }

                Map<String, Integer> typeCounts = new LinkedHashMap<>();
                Map<String, Integer> specificCounts = new HashMap<>();
                Map<String, Integer> structuralCounts = new HashMap<>();
                for (Pos p : cluster) {
                    String id = idByPos.get(p);
                    typeCounts.merge(id, 1, Integer::sum);
                    Classification c = classCache.get(p);
                    if (c != null) {
                        if (c.specificFamily() != null) {
                            specificCounts.merge(c.specificFamily(), 1, Integer::sum);
                        } else if (c.structuralFamily() != null) {
                            structuralCounts.merge(c.structuralFamily(), 1, Integer::sum);
                        }
                    }
                }
                String family = dominantFamily(specificCounts);
                if (family == null) {
                    family = dominantFamily(structuralCounts);
                }
                if (family == null) {
                    family = "generic";
                }

                Bounds bounds = computeBounds(cluster);
                Boolean formed = null;
                if (formedProbe != null) {
                    List<Pos> probeOrder = new ArrayList<>();
                    for (Pos p : cluster) {
                        Classification c = classCache.get(p);
                        if (c != null && c.portOrController()) {
                            probeOrder.add(p);
                        }
                    }
                    probeOrder.add(seed);
                    int probes = Math.min(probeOrder.size(), 6);
                    for (int i = 0; i < probes; i++) {
                        Pos p = probeOrder.get(i);
                        try {
                            FormedInfo info = formedProbe.probe(p.x(), p.y(), p.z(), idByPos.get(p));
                            if (info != null) {
                                if (formed == null && info.formed() != null) {
                                    formed = info.formed();
                                }
                                if (info.bounds() != null) {
                                    bounds = info.bounds();
                                }
                                if (formed != null && info.bounds() != null) {
                                    break;
                                }
                            }
                        } catch (Throwable ignored) {
                            // Read-only reflection enrichment is strictly best-effort.
                        }
                    }
                }

                boolean companionInside = companionPos != null
                        && bounds.contains(companionPos.x(), companionPos.y(), companionPos.z());
                List<Map<String, Object>> blockTypes = topBlockTypes(typeCounts);
                Set<Pos> clusterSet = new HashSet<>(cluster);
                List<Port> ports = collectPorts(cluster, classCache, idByPos, clusterSet);
                List<Pos> blocks = List.copyOf(cluster);
                String modId = seedClass.modId();

                groups.add(new Multiblock(
                        family,
                        modId,
                        formed,
                        cluster.size(),
                        bounds,
                        companionInside,
                        blockTypes,
                        ports,
                        blocks
                ));
                groupedPositions.addAll(cluster);
            }
        }
        return new GroupingResult(List.copyOf(groups), Set.copyOf(groupedPositions));
    }

    private static String dominantFamily(Map<String, Integer> counts) {
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(null);
    }

    private static Bounds computeBounds(List<Pos> cluster) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Pos p : cluster) {
            if (p.x() < minX) minX = p.x();
            if (p.y() < minY) minY = p.y();
            if (p.z() < minZ) minZ = p.z();
            if (p.x() > maxX) maxX = p.x();
            if (p.y() > maxY) maxY = p.y();
            if (p.z() > maxZ) maxZ = p.z();
        }
        return new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static List<Map<String, Object>> topBlockTypes(Map<String, Integer> counts) {
        List<Map.Entry<String, Integer>> sorted = new ArrayList<>(counts.entrySet());
        sorted.sort(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                .thenComparing(Map.Entry.comparingByKey()));
        List<Map<String, Object>> out = new ArrayList<>(Math.min(MAX_BLOCK_TYPES, sorted.size()));
        for (int i = 0; i < sorted.size() && i < MAX_BLOCK_TYPES; i++) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", sorted.get(i).getKey());
            entry.put("count", sorted.get(i).getValue());
            out.add(entry);
        }
        return List.copyOf(out);
    }

    private static List<Port> collectPorts(
            List<Pos> cluster,
            Map<Pos, Classification> classCache,
            Map<Pos, String> idByPos,
            Set<Pos> clusterSet
    ) {
        List<Pos> portPositions = new ArrayList<>();
        for (Pos p : cluster) {
            Classification c = classCache.get(p);
            if (c != null && c.portOrController()) {
                portPositions.add(p);
            }
        }
        if (portPositions.size() > MAX_PORTS) {
            portPositions = new ArrayList<>(portPositions.subList(0, MAX_PORTS));
        }
        List<Port> ports = new ArrayList<>(portPositions.size());
        for (Pos p : portPositions) {
            List<String> exposed = new ArrayList<>();
            for (int i = 0; i < SIX_DIRS.length; i++) {
                Pos neighbor = p.offset(SIX_DIRS[i][0], SIX_DIRS[i][1], SIX_DIRS[i][2]);
                if (!clusterSet.contains(neighbor)) {
                    exposed.add(SIX_DIR_NAMES[i]);
                }
            }
            ports.add(new Port(idByPos.get(p), p, List.copyOf(exposed)));
        }
        return List.copyOf(ports);
    }
}

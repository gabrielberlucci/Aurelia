package dev.aurelia.action;

import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure-Java candidate spot and support-face scorer for direct block placement
 * ({@code POST /action/place}). Contains no Minecraft class references so placement
 * heuristics, hitbox rejection, hazard filtering, and support-face rules are
 * unit-tested offline.
 */
public final class BlockPlacementSelector {

    public static final int DEFAULT_MIN_RADIUS = 1;
    public static final int DEFAULT_MAX_RADIUS = 4;

    private static final int MIN_DY = -2;
    private static final int MAX_DY = 3;

    private static final Face[] HORIZONTAL_FACES = {Face.NORTH, Face.SOUTH, Face.EAST, Face.WEST};
    private static final Face[] STANDARD_FACE_ORDER = {Face.UP, Face.NORTH, Face.SOUTH, Face.EAST, Face.WEST, Face.DOWN};

    private BlockPlacementSelector() {
    }

    /**
     * Searches candidate air/replaceable blocks around {@code (anchorX, anchorY, anchorZ)}
     * within horizontal radius 1..4 and vertical offset -2..3, rejecting positions overlapping
     * any entity AABB, inside fluids/lava/fire, or disallowed by {@link WorldView#isSafetyAllowed}.
     */
    public static Optional<PlacementCandidate> selectBest(
            int anchorX,
            int anchorY,
            int anchorZ,
            boolean wallAttachable,
            @Nullable Face preferredFace,
            WorldView view
    ) {
        List<Aabb> entityBoxes = view.entityAabbs();
        PlacementCandidate best = null;

        for (int dx = -DEFAULT_MAX_RADIUS; dx <= DEFAULT_MAX_RADIUS; dx++) {
            for (int dz = -DEFAULT_MAX_RADIUS; dz <= DEFAULT_MAX_RADIUS; dz++) {
                double horizDist = Math.hypot(dx, dz);
                if (horizDist < 0.5 || horizDist > DEFAULT_MAX_RADIUS + 0.001) {
                    continue;
                }
                for (int dy = MIN_DY; dy <= MAX_DY; dy++) {
                    int x = anchorX + dx;
                    int y = anchorY + dy;
                    int z = anchorZ + dz;

                    if (!isPlaceableSpot(x, y, z, entityBoxes, view)) {
                        continue;
                    }

                    Optional<SupportChoice> supportOpt = selectSupportFace(x, y, z, wallAttachable, preferredFace, view);
                    if (supportOpt.isEmpty()) {
                        continue;
                    }
                    SupportChoice support = supportOpt.get();
                    double score = scoreCandidate(horizDist, dy, support.face(), wallAttachable, preferredFace);
                    PlacementCandidate candidate = new PlacementCandidate(
                            x, y, z,
                            support.supportX(), support.supportY(), support.supportZ(),
                            support.face(),
                            score
                    );
                    if (best == null || compareCandidates(candidate, best, anchorX, anchorY, anchorZ) < 0) {
                        best = candidate;
                    }
                }
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * Resolves a valid adjacent solid support block and click face for an explicit target position.
     * Rejects unloaded, non-replaceable, fluid/hazard, or safety-denied positions, as well as any
     * position overlapping an entity bounding box in {@link WorldView#entityAabbs()}.
     */
    public static Optional<PlacementCandidate> resolveSupportForExplicitPos(
            int x,
            int y,
            int z,
            boolean wallAttachable,
            @Nullable Face preferredFace,
            WorldView view
    ) {
        if (!isPlaceableSpot(x, y, z, view.entityAabbs(), view)) {
            return Optional.empty();
        }
        return selectSupportFace(x, y, z, wallAttachable, preferredFace, view)
                .map(s -> new PlacementCandidate(
                        x, y, z,
                        s.supportX(), s.supportY(), s.supportZ(),
                        s.face(),
                        scoreFace(s.face(), wallAttachable, preferredFace)
                ));
    }

    /**
     * Checks whether a block at {@code (x, y, z)} is loaded, replaceable, free of fluids/hazards,
     * allowed by safety rules, and does not intersect any of {@code entityBoxes}.
     */
    public static boolean isPlaceableSpot(int x, int y, int z, List<Aabb> entityBoxes, WorldView view) {
        if (!view.isLoaded(x, y, z)) {
            return false;
        }
        if (view.isFluidOrHazard(x, y, z)) {
            return false;
        }
        if (!view.isReplaceable(x, y, z)) {
            return false;
        }
        if (!view.isSafetyAllowed(x, y, z)) {
            return false;
        }
        if (entityBoxes != null && !entityBoxes.isEmpty()) {
            Aabb targetBox = Aabb.block(x, y, z);
            for (Aabb box : entityBoxes) {
                if (box != null && targetBox.intersects(box)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Returns {@code true} for common wall-attachable item registry IDs such as torches, signs,
     * buttons, levers, ladders, banners, and tripwire hooks.
     */
    public static boolean isWallAttachableItemId(@Nullable String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        String lower = itemId.trim().toLowerCase(Locale.ROOT);
        int colon = lower.indexOf(':');
        String path = colon >= 0 ? lower.substring(colon + 1) : lower;
        return path.equals("torch")
                || path.equals("soul_torch")
                || path.equals("redstone_torch")
                || path.endsWith("_torch")
                || path.equals("lever")
                || path.equals("ladder")
                || path.equals("tripwire_hook")
                || path.endsWith("_sign")
                || path.endsWith("_hanging_sign")
                || path.endsWith("_button")
                || path.endsWith("_banner")
                || path.startsWith("wall_");
    }

    private static Optional<SupportChoice> selectSupportFace(
            int x,
            int y,
            int z,
            boolean wallAttachable,
            @Nullable Face preferredFace,
            WorldView view
    ) {
        if (preferredFace != null) {
            int sx = x - preferredFace.dx();
            int sy = y - preferredFace.dy();
            int sz = z - preferredFace.dz();
            if (view.isLoaded(sx, sy, sz) && view.isSolidSupport(sx, sy, sz)) {
                return Optional.of(new SupportChoice(sx, sy, sz, preferredFace));
            }
        }

        // Standard blocks strongly prefer floor (UP) support; wall-attachable items prefer UP
        // first if floor fits, then horizontal side faces, and finally DOWN.
        SupportChoice best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (Face face : STANDARD_FACE_ORDER) {
            if (face == preferredFace) {
                continue;
            }
            int sx = x - face.dx();
            int sy = y - face.dy();
            int sz = z - face.dz();
            if (!view.isLoaded(sx, sy, sz) || !view.isSolidSupport(sx, sy, sz)) {
                continue;
            }
            double score = scoreFace(face, wallAttachable, preferredFace);
            if (best == null || score > bestScore) {
                best = new SupportChoice(sx, sy, sz, face);
                bestScore = score;
            }
        }
        return Optional.ofNullable(best);
    }

    private static double scoreCandidate(
            double horizDist,
            int dy,
            Face face,
            boolean wallAttachable,
            @Nullable Face preferredFace
    ) {
        double score = 0.0;

        // Strongly prefer distance 1..2 from anchor
        if (horizDist >= 0.99 && horizDist <= 2.25) {
            score += 12.0 - Math.abs(horizDist - 1.5) * 1.5;
        } else {
            score += Math.max(0.0, 6.0 - (horizDist - 2.25) * 2.5);
        }

        // Prefer foot level (dy=0) and eye level (dy=1)
        if (dy == 0) {
            score += 6.0;
        } else if (dy == 1) {
            score += 4.5;
        } else if (dy == -1) {
            score += 1.0;
        } else {
            score -= Math.abs(dy) * 2.5;
        }

        score += scoreFace(face, wallAttachable, preferredFace);
        return score;
    }

    private static double scoreFace(Face face, boolean wallAttachable, @Nullable Face preferredFace) {
        double score;
        if (face == Face.UP) {
            score = 20.0;
        } else if (face.isHorizontal()) {
            score = wallAttachable ? 14.0 : 5.0;
        } else {
            score = 1.0;
        }
        if (preferredFace != null && face == preferredFace) {
            score += 25.0;
        }
        return score;
    }

    private static int compareCandidates(PlacementCandidate a, PlacementCandidate b, int anchorX, int anchorY, int anchorZ) {
        int byScore = Double.compare(b.score(), a.score());
        if (byScore != 0) {
            return byScore;
        }
        int byDy = Integer.compare(Math.abs(a.y() - anchorY), Math.abs(b.y() - anchorY));
        if (byDy != 0) {
            return byDy;
        }
        double distA = Math.hypot(a.x() - anchorX, a.z() - anchorZ);
        double distB = Math.hypot(b.x() - anchorX, b.z() - anchorZ);
        int byDist = Double.compare(distA, distB);
        if (byDist != 0) {
            return byDist;
        }
        return Comparator.comparingInt(PlacementCandidate::x)
                .thenComparingInt(PlacementCandidate::y)
                .thenComparingInt(PlacementCandidate::z)
                .compare(a, b);
    }

    public static Optional<Face> parseFace(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "up" -> Optional.of(Face.UP);
            case "down" -> Optional.of(Face.DOWN);
            case "north" -> Optional.of(Face.NORTH);
            case "south" -> Optional.of(Face.SOUTH);
            case "east" -> Optional.of(Face.EAST);
            case "west" -> Optional.of(Face.WEST);
            default -> Optional.empty();
        };
    }

    public static Face[] horizontalFaces() {
        return HORIZONTAL_FACES.clone();
    }

    public enum Face {
        UP(0, 1, 0, "up"),
        DOWN(0, -1, 0, "down"),
        NORTH(0, 0, -1, "north"),
        SOUTH(0, 0, 1, "south"),
        EAST(1, 0, 0, "east"),
        WEST(-1, 0, 0, "west");

        private final int dx;
        private final int dy;
        private final int dz;
        private final String wireName;

        Face(int dx, int dy, int dz, String wireName) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.wireName = wireName;
        }

        public int dx() {
            return dx;
        }

        public int dy() {
            return dy;
        }

        public int dz() {
            return dz;
        }

        public String wireName() {
            return wireName;
        }

        public boolean isHorizontal() {
            return dy == 0;
        }
    }

    public record Aabb(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        public static Aabb block(int x, int y, int z) {
            return new Aabb(x, y, z, x + 1.0, y + 1.0, z + 1.0);
        }

        public boolean intersects(Aabb other) {
            return this.minX < other.maxX && this.maxX > other.minX
                    && this.minY < other.maxY && this.maxY > other.minY
                    && this.minZ < other.maxZ && this.maxZ > other.minZ;
        }
    }

    public record PlacementCandidate(
            int x,
            int y,
            int z,
            int supportX,
            int supportY,
            int supportZ,
            Face face,
            double score
    ) {
    }

    private record SupportChoice(int supportX, int supportY, int supportZ, Face face) {
    }

    public interface WorldView {
        boolean isLoaded(int x, int y, int z);

        boolean isReplaceable(int x, int y, int z);

        boolean isFluidOrHazard(int x, int y, int z);

        boolean isSolidSupport(int x, int y, int z);

        boolean isSafetyAllowed(int x, int y, int z);

        List<Aabb> entityAabbs();
    }
}

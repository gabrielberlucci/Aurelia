package dev.aurelia.storage;

import dev.aurelia.locomotion.PathGrid;
import dev.aurelia.locomotion.PathGrid.CellType;
import dev.aurelia.locomotion.PathGrid.NodePos;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java resolver that selects an accessible, exposed container face and a nearby standable
 * position with unobstructed eye-to-face line-of-sight using {@code m20}'s {@link PathGrid}.
 * Handles single containers, double chests (evaluating both halves and skipping their internal
 * shared face), recessed/wall-occluded chests, and slabs/stairs/doors without Minecraft classes.
 */
public final class ContainerAccessResolver {

    public static final double SURVIVAL_REACH = 4.5;
    public static final double EYE_HEIGHT = 1.62;
    private static final double FACE_SURFACE_OFFSET = 0.5;
    private static final double PREFERRED_FACE_BONUS = 1.2;
    private static final double BLOCK_FACING_BONUS = 0.8;
    private static final double HORIZONTAL_FACE_BONUS = 0.4;
    private static final int SEARCH_HORIZ_RADIUS = 3;
    private static final int SEARCH_VERT_RADIUS = 2;
    private static final double RAY_STEP = 0.1;

    private ContainerAccessResolver() {
    }

    /**
     * Pure-Java cardinal direction matching Minecraft's {@code Direction} axis steps and wire names.
     */
    public enum Face {
        NORTH(0, 0, -1, true, "north"),
        SOUTH(0, 0, 1, true, "south"),
        EAST(1, 0, 0, true, "east"),
        WEST(-1, 0, 0, true, "west"),
        UP(0, 1, 0, false, "up"),
        DOWN(0, -1, 0, false, "down");

        private final int dx;
        private final int dy;
        private final int dz;
        private final boolean horizontal;
        private final String wireName;

        Face(int dx, int dy, int dz, boolean horizontal, String wireName) {
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
            this.horizontal = horizontal;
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

        public boolean isHorizontal() {
            return horizontal;
        }

        public String wireName() {
            return wireName;
        }

        @Nullable
        public static Face fromName(@Nullable String name) {
            if (name == null || name.isBlank()) {
                return null;
            }
            String lower = name.trim().toLowerCase(Locale.ROOT);
            for (Face f : values()) {
                if (f.wireName.equals(lower)) {
                    return f;
                }
            }
            return null;
        }
    }

    public record Point3(double x, double y, double z) {
        public double distanceTo(Point3 other) {
            double dx = other.x - x;
            double dy = other.y - y;
            double dz = other.z - z;
            return Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
    }

    /**
     * Resolved interaction target on a container block face plus the best standable position.
     */
    public record AccessTarget(
            NodePos targetPos,
            Face face,
            Point3 hitPoint,
            NodePos standPos,
            boolean exposed,
            boolean clearLineOfSight,
            double eyeToFaceDistance,
            double standDistance,
            boolean hoverStance
    ) {
        public AccessTarget(
                NodePos targetPos,
                Face face,
                Point3 hitPoint,
                NodePos standPos,
                boolean exposed,
                boolean clearLineOfSight,
                double eyeToFaceDistance,
                double standDistance
        ) {
            this(targetPos, face, hitPoint, standPos, exposed, clearLineOfSight, eyeToFaceDistance, standDistance, false);
        }

        public Point3 standCenterPoint() {
            return new Point3(standPos.x() + 0.5, standPos.y(), standPos.z() + 0.5);
        }

        public Point3 standEyePoint() {
            return new Point3(standPos.x() + 0.5, standPos.y() + EYE_HEIGHT, standPos.z() + 0.5);
        }

        public String faceName() {
            return face.wireName();
        }
    }

    /**
     * Evaluates whether the companion's current eye position can directly reach an exposed,
     * unobstructed face of the container (single or double) within {@code maxReach}.
     */
    @Nullable
    public static AccessTarget findDirectAccessFromEye(
            PathGrid grid,
            NodePos primaryPos,
            @Nullable NodePos secondaryPos,
            Point3 eye,
            @Nullable Face preferredFace,
            @Nullable Face blockFacing,
            double maxReach
    ) {
        return findDirectAccessFromEye(grid, primaryPos, secondaryPos, eye, preferredFace, blockFacing, maxReach, false);
    }

    @Nullable
    public static AccessTarget findDirectAccessFromEye(
            PathGrid grid, NodePos primaryPos, @Nullable NodePos secondaryPos, Point3 eye,
            @Nullable Face preferredFace, @Nullable Face blockFacing, double maxReach, boolean requireFace
    ) {
        List<NodePos> blocks = containerBlocks(primaryPos, secondaryPos);
        AccessTarget best = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (NodePos pos : blocks) {
            for (Face face : Face.values()) {
                if (requireFace && preferredFace != null && face != preferredFace) {
                    continue;
                }
                NodePos neighbor = pos.offset(face.dx(), face.dy(), face.dz());
                if (isSameContainerBlock(neighbor, primaryPos, secondaryPos)) {
                    continue;
                }
                if (!isFaceExposed(grid.cellAt(neighbor.x(), neighbor.y(), neighbor.z()))) {
                    continue;
                }
                Point3 hit = faceHitPoint(pos, face);
                if (requireFace && !onFaceSide(eye, hit, face)) {
                    continue;
                }
                double dist = eye.distanceTo(hit);
                if (dist > maxReach) {
                    continue;
                }
                if (!hasLineOfSight(grid, eye, hit, primaryPos, secondaryPos)) {
                    continue;
                }
                double score = dist - facePreferenceBonus(face, preferredFace, blockFacing);
                if (best == null || score < bestScore - 1e-6) {
                    bestScore = score;
                    NodePos standPos = new NodePos(
                            (int) Math.floor(eye.x()),
                            (int) Math.floor(eye.y() - EYE_HEIGHT + 0.05),
                            (int) Math.floor(eye.z())
                    );
                    best = new AccessTarget(pos, face, hit, standPos, true, true, dist, 0.0);
                }
            }
        }
        return best;
    }

    /**
     * Resolves the best accessible exposed face and nearby standable spot for reaching a container.
     * Falls back gracefully to the face nearest to {@code companionEye} when all faces are enclosed.
     */
    public static AccessTarget resolve(
            PathGrid grid,
            NodePos primaryPos,
            @Nullable NodePos secondaryPos,
            Point3 companionEye,
            Point3 companionFeet,
            @Nullable Face preferredFace,
            @Nullable Face blockFacing,
            double maxReach
    ) {
        return resolve(grid, primaryPos, secondaryPos, companionEye, companionFeet,
                preferredFace, blockFacing, maxReach, false);
    }

    /**
     * Resolves the best accessible exposed face and nearby grounded (or hover, when permitted)
     * stance for reaching a container.
     */
    public static AccessTarget resolve(
            PathGrid grid,
            NodePos primaryPos,
            @Nullable NodePos secondaryPos,
            Point3 companionEye,
            Point3 companionFeet,
            @Nullable Face preferredFace,
            @Nullable Face blockFacing,
            double maxReach,
            boolean allowHover
    ) {
        List<Candidate> exposedStandable = new ArrayList<>();
        List<Candidate> exposedHoverable = new ArrayList<>();
        List<Candidate> exposedAny = new ArrayList<>();
        collectCandidates(grid, primaryPos, secondaryPos, companionEye, companionFeet, preferredFace, blockFacing,
                maxReach, EYE_HEIGHT, null, allowHover, exposedStandable, exposedHoverable, exposedAny);
        if (!exposedStandable.isEmpty()) {
            return pickBest(exposedStandable);
        }
        if (allowHover && !exposedHoverable.isEmpty()) {
            return pickBest(exposedHoverable);
        }
        if (!exposedAny.isEmpty()) {
            return pickBest(exposedAny);
        }
        List<NodePos> blocks = containerBlocks(primaryPos, secondaryPos);

        // Graceful fallback when completely enclosed: pick the face nearest to the companion's eye (never hardcoded UP).
        Face nearestFace = Face.NORTH;
        NodePos nearestBlock = primaryPos;
        double nearestEyeDist = Double.POSITIVE_INFINITY;
        for (NodePos pos : blocks) {
            for (Face face : Face.values()) {
                NodePos neighbor = pos.offset(face.dx(), face.dy(), face.dz());
                if (isSameContainerBlock(neighbor, primaryPos, secondaryPos)) {
                    continue;
                }
                Point3 hit = faceHitPoint(pos, face);
                double d = companionEye.distanceTo(hit);
                if (d < nearestEyeDist - 1e-6) {
                    nearestEyeDist = d;
                    nearestFace = face;
                    nearestBlock = pos;
                }
            }
        }
        Point3 fallbackHit = faceHitPoint(nearestBlock, nearestFace);
        NodePos fallbackStand = nearestBlock.offset(nearestFace.dx(), nearestFace.dy(), nearestFace.dz());
        double standDist = companionFeet.distanceTo(new Point3(fallbackStand.x() + 0.5, fallbackStand.y(), fallbackStand.z() + 0.5));
        return new AccessTarget(nearestBlock, nearestFace, fallbackHit, fallbackStand, false, false, nearestEyeDist, standDist);
    }

    public static List<AccessTarget> candidateStances(PathGrid grid, NodePos primary, @Nullable NodePos secondary,
                                                      Point3 feet, @Nullable Face requiredFace,
                                                      @Nullable Face blockFacing, double maxReach, double eyeHeight) {
        return candidateStances(grid, primary, secondary, feet, requiredFace, blockFacing, maxReach, eyeHeight, false);
    }

    /** Orders possible grounded (and optionally hover) stances without per-candidate ray queries. */
    public static List<AccessTarget> candidateStances(PathGrid grid, NodePos primary, @Nullable NodePos secondary,
                                                      Point3 feet, @Nullable Face requiredFace,
                                                      @Nullable Face blockFacing, double maxReach, double eyeHeight,
                                                      boolean allowHover) {
        List<Candidate> candidates = new ArrayList<>();
        for (NodePos target : containerBlocks(primary, secondary)) {
            for (Face face : Face.values()) {
                if (requiredFace != null && face != requiredFace) {
                    continue;
                }
                NodePos outside = target.offset(face.dx(), face.dy(), face.dz());
                if (isSameContainerBlock(outside, primary, secondary)
                        || !isFaceExposed(grid.cellAt(outside.x(), outside.y(), outside.z()))) {
                    continue;
                }
                Point3 hit = faceHitPoint(target, face);
                double bonus = facePreferenceBonus(face, requiredFace, blockFacing);
                int minDy = allowHover ? -SEARCH_VERT_RADIUS - 1 : -SEARCH_VERT_RADIUS;
                int maxDy = allowHover ? SEARCH_VERT_RADIUS + 1 : SEARCH_VERT_RADIUS;
                for (int y = minDy; y <= maxDy; y++) {
                    for (int x = -SEARCH_HORIZ_RADIUS; x <= SEARCH_HORIZ_RADIUS; x++) {
                        for (int z = -SEARCH_HORIZ_RADIUS; z <= SEARCH_HORIZ_RADIUS; z++) {
                            NodePos stance = outside.offset(x, y, z);
                            if (isSameContainerBlock(stance, primary, secondary)) {
                                continue;
                            }
                            boolean standable = isStandable(grid, stance);
                            boolean hoverable = !standable && allowHover && isHoverable(grid, stance);
                            if (!standable && !hoverable) {
                                continue;
                            }
                            var posFeet = grid.feet(stance, hoverable);
                            Point3 center = new Point3(posFeet.x(), posFeet.y(), posFeet.z());
                            Point3 eye = new Point3(center.x(), center.y() + eyeHeight, center.z());
                            double eyeToHit = eye.distanceTo(hit);
                            if (!onFaceSide(eye, hit, face) || eyeToHit > maxReach + 0.25) {
                                continue;
                            }
                            double distance = feet.distanceTo(center);
                            int tier = hoverable ? 1 : 0;
                            candidates.add(new Candidate(new AccessTarget(target, face, hit, stance, true, false,
                                    eyeToHit, distance, hoverable), tier, distance - bonus, eyeToHit));
                        }
                    }
                }
            }
        }
        candidates.sort(CANDIDATE_ORDER);
        return candidates.stream().map(Candidate::target).toList();
    }

    private static void collectCandidates(PathGrid grid, NodePos primaryPos, @Nullable NodePos secondaryPos,
                                          Point3 companionEye, Point3 companionFeet, @Nullable Face preferredFace,
                                          @Nullable Face blockFacing, double maxReach, double eyeHeight,
                                          @Nullable Face requiredFace, boolean allowHover,
                                          List<Candidate> exposedStandable,
                                          List<Candidate> exposedHoverable,
                                          List<Candidate> exposedAny) {
        List<NodePos> blocks = containerBlocks(primaryPos, secondaryPos);

        for (NodePos pos : blocks) {
            for (Face face : Face.values()) {
                if (requiredFace != null && face != requiredFace) {
                    continue;
                }
                NodePos neighbor = pos.offset(face.dx(), face.dy(), face.dz());
                if (isSameContainerBlock(neighbor, primaryPos, secondaryPos)) {
                    continue;
                }
                if (!isFaceExposed(grid.cellAt(neighbor.x(), neighbor.y(), neighbor.z()))) {
                    continue;
                }
                Point3 hit = faceHitPoint(pos, face);
                double bonus = facePreferenceBonus(face, preferredFace, blockFacing);
                double currentEyeDist = companionEye.distanceTo(hit);

                // Also evaluate companion's current position if in range and unobstructed
                NodePos currentFeetNode = new NodePos(
                        (int) Math.floor(companionFeet.x()),
                        (int) Math.floor(companionFeet.y()),
                        (int) Math.floor(companionFeet.z())
                );
                if (currentEyeDist <= maxReach
                        && hasLineOfSight(grid, companionEye, hit, primaryPos, secondaryPos)) {
                    exposedStandable.add(new Candidate(
                            new AccessTarget(pos, face, hit, currentFeetNode, true, true, currentEyeDist, 0.0, false),
                            0,
                            0.0 - bonus,
                            currentEyeDist
                    ));
                }

                // Search grounded (and optionally hover) cells around the exposed face neighbor
                int minDy = allowHover ? -SEARCH_VERT_RADIUS - 1 : -SEARCH_VERT_RADIUS;
                int maxDy = allowHover ? SEARCH_VERT_RADIUS + 1 : SEARCH_VERT_RADIUS;
                for (int dy = minDy; dy <= maxDy; dy++) {
                    for (int dx = -SEARCH_HORIZ_RADIUS; dx <= SEARCH_HORIZ_RADIUS; dx++) {
                        for (int dz = -SEARCH_HORIZ_RADIUS; dz <= SEARCH_HORIZ_RADIUS; dz++) {
                            NodePos stand = neighbor.offset(dx, dy, dz);
                            if (isSameContainerBlock(stand, primaryPos, secondaryPos)) {
                                continue;
                            }
                            boolean standable = isStandable(grid, stand);
                            boolean hoverable = !standable && allowHover && isHoverable(grid, stand);
                            if (!standable && !hoverable) {
                                continue;
                            }
                            var feet = grid.feet(stand, hoverable);
                            Point3 standEye = new Point3(feet.x(), feet.y() + eyeHeight, feet.z());
                            double eyeToFace = standEye.distanceTo(hit);
                            if (eyeToFace > maxReach) {
                                continue;
                            }
                            if (!hasLineOfSight(grid, standEye, hit, primaryPos, secondaryPos)) {
                                continue;
                            }
                            Point3 standCenter = new Point3(feet.x(), feet.y(), feet.z());
                            double standDist = companionFeet.distanceTo(standCenter);
                            if (standable) {
                                exposedStandable.add(new Candidate(
                                        new AccessTarget(pos, face, hit, stand, true, true, eyeToFace, standDist, false),
                                        0,
                                        standDist - bonus,
                                        eyeToFace
                                ));
                            } else {
                                exposedHoverable.add(new Candidate(
                                        new AccessTarget(pos, face, hit, stand, true, true, eyeToFace, standDist, true),
                                        1,
                                        standDist - bonus,
                                        eyeToFace
                                ));
                            }
                        }
                    }
                }

                // Keep fallback in case face is exposed (e.g. floating chest over void) with no standable cell
                double fallbackDist = companionFeet.distanceTo(new Point3(neighbor.x() + 0.5, neighbor.y(), neighbor.z() + 0.5));
                exposedAny.add(new Candidate(
                        new AccessTarget(pos, face, hit, neighbor, true, false, currentEyeDist, fallbackDist, false),
                        2,
                        fallbackDist - bonus,
                        currentEyeDist
                ));
            }
        }
    }

    /**
     * Checks whether the ray between {@code from} and {@code to} is free of {@link CellType#SOLID}
     * and {@link CellType#TALL_SOLID} occluders (ignoring the container blocks themselves).
     */
    public static boolean hasLineOfSight(
            PathGrid grid,
            Point3 from,
            Point3 to,
            NodePos primaryPos,
            @Nullable NodePos secondaryPos
    ) {
        Boolean exact = grid.interactionRay(from.x(), from.y(), from.z(), to.x(), to.y(), to.z(), primaryPos, secondaryPos);
        if (exact != null) {
            return exact;
        }
        double dx = to.x() - from.x();
        double dy = to.y() - from.y();
        double dz = to.z() - from.z();
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-4) {
            return true;
        }
        int steps = Math.max(1, (int) Math.ceil(len / RAY_STEP));
        int lastX = Integer.MIN_VALUE;
        int lastY = Integer.MIN_VALUE;
        int lastZ = Integer.MIN_VALUE;

        // Stop slightly before the exact face hit point so the face plane itself does not self-occlude.
        for (int i = 0; i < steps; i++) {
            double t = (i + 0.5) / steps;
            if (t >= 0.999) {
                break;
            }
            int bx = (int) Math.floor(from.x() + dx * t);
            int by = (int) Math.floor(from.y() + dy * t);
            int bz = (int) Math.floor(from.z() + dz * t);
            if (bx == lastX && by == lastY && bz == lastZ) {
                continue;
            }
            lastX = bx;
            lastY = by;
            lastZ = bz;
            NodePos cur = new NodePos(bx, by, bz);
            if (isSameContainerBlock(cur, primaryPos, secondaryPos)) {
                continue;
            }
            CellType cell = grid.cellAt(bx, by, bz);
            if (cell == CellType.SOLID || cell == CellType.TALL_SOLID) {
                return false;
            }
        }
        return true;
    }

    public static boolean onFaceSide(Point3 eye, Point3 hit, Face face) {
        return (eye.x() - hit.x()) * face.dx() + (eye.y() - hit.y()) * face.dy()
                + (eye.z() - hit.z()) * face.dz() >= -1e-6;
    }

    public static Point3 faceHitPoint(NodePos pos, Face face) {
        return new Point3(
                pos.x() + 0.5 + face.dx() * FACE_SURFACE_OFFSET,
                pos.y() + 0.5 + face.dy() * FACE_SURFACE_OFFSET,
                pos.z() + 0.5 + face.dz() * FACE_SURFACE_OFFSET
        );
    }

    static boolean isFaceExposed(CellType neighborCell) {
        return neighborCell != CellType.SOLID
                && neighborCell != CellType.TALL_SOLID
                && neighborCell != CellType.HAZARD
                && neighborCell != CellType.PORTAL;
    }

    static boolean isHoverable(PathGrid grid, NodePos pos) {
        Boolean exact = grid.isHoverPosition(pos);
        if (exact != null) {
            return exact;
        }
        CellType feet = grid.cellAt(pos.x(), pos.y(), pos.z());
        CellType head = grid.cellAt(pos.x(), pos.y() + 1, pos.z());
        return (feet == CellType.OPEN || feet == CellType.CLIMBABLE)
                && (head == CellType.OPEN || head == CellType.CLIMBABLE);
    }

    static boolean isStandable(PathGrid grid, NodePos stand) {
        Boolean exact = grid.isStandingPosition(stand);
        if (exact != null) {
            return exact;
        }
        CellType feet = grid.cellAt(stand.x(), stand.y(), stand.z());
        if (feet != CellType.OPEN
                && feet != CellType.PARTIAL_STEP
                && feet != CellType.WATER
                && feet != CellType.CLIMBABLE
                && feet != CellType.DOOR_CLOSED) {
            return false;
        }
        CellType head = grid.cellAt(stand.x(), stand.y() + 1, stand.z());
        if (head != CellType.OPEN
                && head != CellType.WATER
                && head != CellType.CLIMBABLE
                && head != CellType.DOOR_CLOSED) {
            return false;
        }
        CellType floor = grid.cellAt(stand.x(), stand.y() - 1, stand.z());
        return floor == CellType.SOLID
                || floor == CellType.TALL_SOLID
                || floor == CellType.PARTIAL_STEP
                || floor == CellType.CLIMBABLE
                || floor == CellType.WATER;
    }

    private static double facePreferenceBonus(
            Face face,
            @Nullable Face preferredFace,
            @Nullable Face blockFacing
    ) {
        double bonus = 0.0;
        if (preferredFace != null && face == preferredFace) {
            bonus += PREFERRED_FACE_BONUS;
        }
        if (blockFacing != null && face == blockFacing) {
            bonus += BLOCK_FACING_BONUS;
        }
        if (face.isHorizontal()) {
            bonus += HORIZONTAL_FACE_BONUS;
        }
        return bonus;
    }

    private static List<NodePos> containerBlocks(NodePos primaryPos, @Nullable NodePos secondaryPos) {
        if (secondaryPos == null || secondaryPos.equals(primaryPos)) {
            return List.of(primaryPos);
        }
        return List.of(primaryPos, secondaryPos);
    }

    private static boolean isSameContainerBlock(NodePos candidate, NodePos primaryPos, @Nullable NodePos secondaryPos) {
        return candidate.equals(primaryPos) || (secondaryPos != null && candidate.equals(secondaryPos));
    }

    private static final Comparator<Candidate> CANDIDATE_ORDER = Comparator
            .comparingInt(Candidate::tier)
            .thenComparingDouble(Candidate::score)
            .thenComparingDouble(Candidate::eyeToFaceDistance)
            .thenComparingInt(candidate -> candidate.target().face().ordinal());

    private static AccessTarget pickBest(List<Candidate> candidates) {
        candidates.sort(CANDIDATE_ORDER);
        return candidates.getFirst().target();
    }

    private record Candidate(AccessTarget target, int tier, double score, double eyeToFaceDistance) {
    }
}

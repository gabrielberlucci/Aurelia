package dev.aurelia.builder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java dynamic build scheduler backed by the existing {@code placedBitmask} (100%
 * {@code BuildCheckpointStore} compatible). Respects bottom-up layer progression while
 * prioritizing interior-contained blocks ahead of cavity-sealing shells, chooses the nearest
 * eligible block from the local spatial cluster, supports bounded defer/retry queues, and
 * cascades deferrals to structurally dependent attached blocks.
 */
public final class BlueprintWorkScheduler {

    public static final int DEFAULT_MAX_RETRIES = 5;
    public static final int MAX_BLOCKED_POSITIONS = 32;

    public enum FailureKind {
        MISSING_MATERIAL,
        SAFETY_BLOCKED,
        UNREACHABLE,
        SUPPORT_DEFERRED
    }

    @FunctionalInterface
    public interface ReachabilityPredicate {
        boolean reachable(int x, int y, int z);
    }

    public record ScheduledBlock(
            int originalIndex,
            int x,
            int y,
            int z,
            String state,
            boolean attached,
            boolean interiorContained,
            boolean cavitySealing
    ) {
    }

    public record BlockedPosition(
            int originalIndex,
            int x,
            int y,
            int z,
            String code,
            String reason
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("original_index", originalIndex);
            map.put("x", x);
            map.put("y", y);
            map.put("z", z);
            map.put("code", code);
            map.put("reason", reason);
            return map;
        }
    }

    public record ProgressSummary(
            int placedCount,
            int remainingCount,
            Map<String, Integer> missingMaterials,
            List<BlockedPosition> blockedPositions
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("placed_count", placedCount);
            map.put("remaining_count", remainingCount);
            map.put("missing_materials", missingMaterials);
            List<Map<String, Object>> blocked = new ArrayList<>(blockedPositions.size());
            for (BlockedPosition bp : blockedPositions) {
                blocked.add(bp.toMap());
            }
            map.put("blocked_positions", blocked);
            return map;
        }
    }

    private static final class Node {
        final ScheduledBlock block;
        boolean placed;
        boolean terminal;
        int retries;
        int nextRetryProgress;
        FailureKind failureKind;
        String failureReason;
        String failureItemId;
        int supportOriginalIndex = -1;

        Node(ScheduledBlock block) {
            this.block = block;
        }
    }

    private final Blueprint blueprint;
    private final BlueprintSpatialPlanner planner;
    private final List<Node> nodes = new ArrayList<>();
    private final Map<Integer, Node> byIndex = new HashMap<>();
    private final Map<Integer, List<Integer>> dependents = new HashMap<>();
    private final Map<String, Integer> missingMaterials = new LinkedHashMap<>();
    private final int maxRetries;
    private int progressCounter = 0;

    public BlueprintWorkScheduler(Blueprint blueprint, byte[] placedBitmask) {
        this(blueprint, placedBitmask, BlueprintSpatialPlanner.analyze(blueprint), DEFAULT_MAX_RETRIES);
    }

    public BlueprintWorkScheduler(Blueprint blueprint, byte[] placedBitmask, BlueprintSpatialPlanner planner) {
        this(blueprint, placedBitmask, planner, DEFAULT_MAX_RETRIES);
    }

    public BlueprintWorkScheduler(Blueprint blueprint, byte[] placedBitmask, BlueprintSpatialPlanner planner,
                                  int maxRetries) {
        this.blueprint = blueprint;
        this.planner = planner != null ? planner : BlueprintSpatialPlanner.analyze(blueprint);
        this.maxRetries = Math.max(0, maxRetries);

        Map<Integer, ScheduledBlock> ordered = new LinkedHashMap<>();
        for (BuildPlanOrderer.OrderedBlock ob : BuildPlanOrderer.order(blueprint)) {
            boolean interior = this.planner.isInteriorContained(ob.x(), ob.y(), ob.z());
            boolean sealing = this.planner.isCavitySealing(ob.x(), ob.y(), ob.z());
            ScheduledBlock sb = new ScheduledBlock(ob.originalIndex(), ob.x(), ob.y(), ob.z(),
                    ob.state(), ob.attached(), interior, sealing);
            ordered.put(ob.originalIndex(), sb);
        }
        Map<String, Integer> coordToIndex = new HashMap<>();
        for (Map.Entry<Integer, ScheduledBlock> entry : ordered.entrySet()) {
            ScheduledBlock sb = entry.getValue();
            Node node = new Node(sb);
            node.placed = BuildCheckpointStore.isBitSet(placedBitmask, sb.originalIndex());
            nodes.add(node);
            byIndex.put(sb.originalIndex(), node);
            coordToIndex.put(key(sb.x(), sb.y(), sb.z()), sb.originalIndex());
        }
        // Stable order by original index for deterministic summaries / scans
        nodes.sort(Comparator.comparingInt(n -> n.block.originalIndex()));

        int[][] supportOrder = {
                {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {0, 1, 0}
        };
        for (Node node : nodes) {
            if (!node.block.attached()) {
                continue;
            }
            Integer fallback = null;
            Integer nonAttached = null;
            for (int[] offset : supportOrder) {
                Integer candidate = coordToIndex.get(key(node.block.x() + offset[0],
                        node.block.y() + offset[1], node.block.z() + offset[2]));
                if (candidate == null || candidate == node.block.originalIndex()) {
                    continue;
                }
                if (fallback == null) {
                    fallback = candidate;
                }
                Node candidateNode = byIndex.get(candidate);
                if (candidateNode != null && !candidateNode.block.attached()) {
                    nonAttached = candidate;
                    break;
                }
            }
            Integer support = nonAttached != null ? nonAttached : fallback;
            if (support != null) {
                node.supportOriginalIndex = support;
                dependents.computeIfAbsent(support, k -> new ArrayList<>()).add(node.block.originalIndex());
            }
        }
    }

    private static String key(int x, int y, int z) {
        return x + "," + y + "," + z;
    }

    public List<ScheduledBlock> blocks() {
        List<ScheduledBlock> out = new ArrayList<>(nodes.size());
        for (Node n : nodes) {
            out.add(n.block);
        }
        return List.copyOf(out);
    }

    public BlueprintSpatialPlanner planner() {
        return planner;
    }

    public Optional<ScheduledBlock> next(int stanceX, int stanceY, int stanceZ) {
        return next(stanceX, stanceY, stanceZ, null);
    }

    public Optional<ScheduledBlock> next(int stanceX, int stanceY, int stanceZ,
                                         ReachabilityPredicate reachability) {
        Node best = null;
        int bestLayer = Integer.MAX_VALUE;
        int bestPriority = Integer.MAX_VALUE;
        int bestAttached = Integer.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        for (Node node : nodes) {
            if (!isEligible(node)) {
                continue;
            }
            if (reachability != null && !reachability.reachable(node.block.x(), node.block.y(), node.block.z())) {
                continue;
            }
            int layer = node.block.y() + (node.block.cavitySealing() ? 1000 : 0);
            int priority = node.block.interiorContained() ? 0 : (node.block.cavitySealing() ? 2 : 1);
            int attached = node.block.attached() ? 1 : 0;
            double dx = node.block.x() + 0.5 - stanceX;
            double dy = node.block.y() + 0.5 - stanceY;
            double dz = node.block.z() + 0.5 - stanceZ;
            double distance = dx * dx + dy * dy + dz * dz;
            if (best == null
                    || layer < bestLayer
                    || (layer == bestLayer && priority < bestPriority)
                    || (layer == bestLayer && priority == bestPriority && attached < bestAttached)
                    || (layer == bestLayer && priority == bestPriority && attached == bestAttached
                    && distance < bestDistance)
                    || (layer == bestLayer && priority == bestPriority && attached == bestAttached
                    && distance == bestDistance
                    && node.block.originalIndex() < best.block.originalIndex())) {
                best = node;
                bestLayer = layer;
                bestPriority = priority;
                bestAttached = attached;
                bestDistance = distance;
            }
        }
        return best == null ? Optional.empty() : Optional.of(best.block);
    }

    private boolean isEligible(Node node) {
        if (node.placed || node.terminal) {
            return false;
        }
        if (node.retries > 0 && progressCounter < node.nextRetryProgress) {
            return false;
        }
        if (node.supportOriginalIndex >= 0) {
            Node support = byIndex.get(node.supportOriginalIndex);
            if (support != null && (!support.placed || support.terminal)) {
                return false;
            }
        }
        return true;
    }

    public void markPlaced(int originalIndex) {
        Node node = byIndex.get(originalIndex);
        if (node == null || node.placed) {
            return;
        }
        node.placed = true;
        node.terminal = false;
        node.retries = 0;
        progressCounter++;
    }

    public void requeue(int originalIndex) {
        Node node = byIndex.get(originalIndex);
        if (node == null) {
            return;
        }
        node.placed = false;
        node.terminal = false;
        node.retries = 0;
        node.nextRetryProgress = 0;
        node.failureKind = null;
        node.failureReason = null;
        node.failureItemId = null;
    }

    public void deferForRetry(int originalIndex, FailureKind kind, String reason, String itemId) {
        Node node = byIndex.get(originalIndex);
        if (node == null || node.placed) {
            return;
        }
        if (node.retries >= maxRetries) {
            deferTerminal(originalIndex, kind, reason, itemId);
            return;
        }
        deferNode(node, kind, reason, itemId, false, new HashSet<>());
    }

    private void deferNode(Node node, FailureKind kind, String reason, String itemId, boolean cascade,
                           Set<Integer> visited) {
        if (node == null || node.placed || node.terminal) {
            return;
        }
        if (!visited.add(node.block.originalIndex())) {
            return;
        }
        node.retries++;
        node.failureKind = kind;
        node.failureReason = reason;
        node.failureItemId = itemId;
        node.nextRetryProgress = progressCounter + 1;
        if (cascade) {
            // Support cascades should still wait on progress but retain lightweight retry semantics
            node.terminal = false;
        }
        for (Integer depIndex : dependents.getOrDefault(node.block.originalIndex(), List.of())) {
            Node dep = byIndex.get(depIndex);
            if (dep == null || dep.placed || dep.terminal) {
                continue;
            }
            if (kind == FailureKind.SUPPORT_DEFERRED) {
                deferNode(dep, kind, "support_deferred: " + reason, null, true, visited);
            } else {
                deferNode(dep, FailureKind.SUPPORT_DEFERRED,
                        "support_deferred: support at (" + node.block.x() + ", " + node.block.y() + ", "
                                + node.block.z() + ") deferred (" + reason + ")",
                        null, true, visited);
            }
        }
    }

    public void deferTerminal(int originalIndex, FailureKind kind, String reason, String itemId) {
        Node node = byIndex.get(originalIndex);
        if (node == null || node.placed || node.terminal) {
            return;
        }
        node.terminal = true;
        node.failureKind = kind;
        node.failureReason = reason;
        node.failureItemId = itemId;
        if (kind == FailureKind.MISSING_MATERIAL && itemId != null && !itemId.isBlank()) {
            missingMaterials.merge(itemId, 1, Integer::sum);
        }
        for (Integer depIndex : dependents.getOrDefault(originalIndex, List.of())) {
            Node dep = byIndex.get(depIndex);
            if (dep == null || dep.placed || dep.terminal) {
                continue;
            }
            dep.terminal = true;
            dep.failureKind = FailureKind.SUPPORT_DEFERRED;
            dep.failureReason = "Support block at (" + node.block.x() + ", " + node.block.y() + ", "
                    + node.block.z() + ") deferred (" + reason + ")";
            dep.failureItemId = null;
        }
    }

    public void recordMissingMaterial(String itemId, int count) {
        if (itemId == null || itemId.isBlank() || count <= 0) {
            return;
        }
        missingMaterials.merge(itemId, count, Integer::sum);
    }

    public int retryCount(int originalIndex) {
        Node node = byIndex.get(originalIndex);
        return node == null ? 0 : node.retries;
    }

    public boolean isTerminalDeferred(int originalIndex) {
        Node node = byIndex.get(originalIndex);
        return node != null && node.terminal;
    }

    public boolean hasEligibleWork() {
        for (Node node : nodes) {
            if (isEligible(node)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasRemainingWork() {
        for (Node node : nodes) {
            if (!node.placed) {
                return true;
            }
        }
        return false;
    }

    public int remainingCount() {
        int remaining = 0;
        for (Node node : nodes) {
            if (!node.placed) {
                remaining++;
            }
        }
        return remaining;
    }

    public void forceTerminalizeRetries() {
        for (Node node : nodes) {
            if (node.placed || node.terminal || node.retries <= 0) {
                continue;
            }
            String reason = node.failureReason != null ? node.failureReason : "retry budget exhausted";
            FailureKind kind = node.failureKind != null ? node.failureKind : FailureKind.UNREACHABLE;
            while (node.retries < maxRetries) {
                node.retries++;
            }
            deferTerminal(node.block.originalIndex(), kind, reason, node.failureItemId);
        }
    }

    public ProgressSummary summary(int placedCount, int totalBlocks) {
        Map<String, Integer> missing = new LinkedHashMap<>(missingMaterials);
        List<BlockedPosition> blocked = new ArrayList<>();
        for (Node node : nodes) {
            if (node.terminal && blocked.size() < MAX_BLOCKED_POSITIONS) {
                String code = node.failureKind == null
                        ? FailureKind.UNREACHABLE.name().toLowerCase(java.util.Locale.ROOT)
                        : node.failureKind.name().toLowerCase(java.util.Locale.ROOT);
                blocked.add(new BlockedPosition(
                        node.block.originalIndex(),
                        node.block.x(), node.block.y(), node.block.z(),
                        code,
                        node.failureReason == null ? "deferred" : node.failureReason
                ));
            }
        }
        int remaining = Math.max(remainingCount(), 0);
        if (totalBlocks > 0 && placedCount > totalBlocks) {
            remaining = 0;
        }
        return new ProgressSummary(placedCount, remaining, Map.copyOf(missing), List.copyOf(blocked));
    }
}

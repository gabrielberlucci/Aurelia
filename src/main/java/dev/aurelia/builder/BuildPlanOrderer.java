package dev.aurelia.builder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-Java deterministic block ordering for survival building:
 * bottom-up layer by layer ({@code y} ascending), solid structural blocks before
 * attached/fragile blocks within the same layer, and serpentine {@code (x, z)} traversal
 * to minimize walking distance.
 */
public final class BuildPlanOrderer {

    private BuildPlanOrderer() {
    }

    public record OrderedBlock(int originalIndex, int x, int y, int z, String state, boolean attached) {
    }

    public static List<OrderedBlock> order(Blueprint blueprint) {
        Map<Integer, List<OrderedBlock>> byLayer = new TreeMap<>();
        List<Blueprint.BlueprintBlock> blocks = blueprint.blocks();

        for (int i = 0; i < blocks.size(); i++) {
            Blueprint.BlueprintBlock b = blocks.get(i);
            String state = blueprint.stateAt(b);
            if (Blueprint.isAirOrVoid(state)) {
                continue;
            }
            boolean attached = isAttachedOrFragile(state);
            byLayer.computeIfAbsent(b.y(), k -> new ArrayList<>())
                    .add(new OrderedBlock(i, b.x(), b.y(), b.z(), state, attached));
        }

        List<OrderedBlock> result = new ArrayList<>(blocks.size());
        for (Map.Entry<Integer, List<OrderedBlock>> layerEntry : byLayer.entrySet()) {
            List<OrderedBlock> layerBlocks = layerEntry.getValue();
            List<OrderedBlock> solids = new ArrayList<>();
            List<OrderedBlock> attached = new ArrayList<>();
            for (OrderedBlock ob : layerBlocks) {
                if (ob.attached()) {
                    attached.add(ob);
                } else {
                    solids.add(ob);
                }
            }
            sortSerpentine(solids);
            sortSerpentine(attached);
            result.addAll(solids);
            result.addAll(attached);
        }
        return List.copyOf(result);
    }

    private static void sortSerpentine(List<OrderedBlock> list) {
        if (list.size() <= 1) {
            return;
        }
        list.sort(Comparator.comparingInt(OrderedBlock::z).thenComparingInt(OrderedBlock::x));
        // Reverse X order on odd Z rows for smooth serpentine walk path
        int start = 0;
        int rowIdx = 0;
        while (start < list.size()) {
            int z = list.get(start).z();
            int end = start + 1;
            while (end < list.size() && list.get(end).z() == z) {
                end++;
            }
            if ((rowIdx & 1) == 1 && end - start > 1) {
                int left = start;
                int right = end - 1;
                while (left < right) {
                    OrderedBlock tmp = list.get(left);
                    list.set(left, list.get(right));
                    list.set(right, tmp);
                    left++;
                    right--;
                }
            }
            start = end;
            rowIdx++;
        }
    }

    public static boolean isAttachedOrFragile(String canonicalState) {
        String id = BlockStateTransform.extractBlockId(canonicalState).toLowerCase(Locale.ROOT);
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;

        return path.contains("torch")
                || path.contains("lantern")
                || path.contains("redstone")
                || path.contains("repeater")
                || path.contains("comparator")
                || path.contains("button")
                || path.contains("lever")
                || path.contains("pressure_plate")
                || path.contains("carpet")
                || path.contains("rail")
                || path.contains("sign")
                || path.contains("banner")
                || path.contains("door")
                || path.contains("trapdoor")
                || path.contains("_bed")
                || path.contains("ladder")
                || path.contains("vine")
                || path.contains("painting")
                || path.contains("flower")
                || path.contains("sapling")
                || path.contains("candle")
                || path.contains("pane")
                || path.contains("iron_bars")
                || path.contains("chain");
    }
}

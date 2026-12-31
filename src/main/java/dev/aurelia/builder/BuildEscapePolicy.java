package dev.aurelia.builder;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java safety filter for emergency self-escape breaches during a Survival build.
 * Only allows breaking 1-2 blocks that were placed by this build, pass SafetyGuard BREAK,
 * have no BlockEntity, and drop themselves intact with the current tool (fragile/glass-like
 * blocks require Silk Touch).
 */
public final class BuildEscapePolicy {

    public record Candidate(
            int x,
            int y,
            int z,
            String blockId,
            boolean placedByThisBuild,
            boolean hasBlockEntity,
            boolean safetyAllowed
    ) {
    }

    private BuildEscapePolicy() {
    }

    public static boolean isFragileBlock(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return true;
        }
        String id = blockId.toLowerCase(Locale.ROOT);
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        return path.contains("glass")
                || path.contains("pane")
                || path.contains("ice")
                || path.contains("glowstone")
                || path.contains("spawner")
                || path.contains("torch")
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
                || path.contains("chain");
    }

    public static boolean dropsIntact(String blockId, boolean hasSilkTouch) {
        return !isFragileBlock(blockId) || hasSilkTouch;
    }

    public static boolean canBreach(String blockId, boolean placedByThisBuild, boolean hasBlockEntity,
                                    boolean safetyAllowed, boolean hasSilkTouch) {
        if (!placedByThisBuild || !safetyAllowed || hasBlockEntity) {
            return false;
        }
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String id = blockId.toLowerCase(Locale.ROOT);
        if (id.endsWith(":air") || id.endsWith(":cave_air") || id.endsWith(":void_air")) {
            return false;
        }
        return dropsIntact(blockId, hasSilkTouch);
    }

    public static List<Candidate> selectBreachCandidates(List<Candidate> candidates, boolean hasSilkTouch,
                                                         int maxCount) {
        if (candidates == null || candidates.isEmpty() || maxCount <= 0) {
            return List.of();
        }
        List<Candidate> safe = new ArrayList<>();
        for (Candidate c : candidates) {
            if (c != null && canBreach(c.blockId(), c.placedByThisBuild(), c.hasBlockEntity(),
                    c.safetyAllowed(), hasSilkTouch)) {
                safe.add(c);
            }
        }
        safe.sort(Comparator.comparingInt((Candidate c) -> isFragileBlock(c.blockId()) ? 1 : 0)
                .thenComparing(Candidate::blockId)
                .thenComparingInt(Candidate::y)
                .thenComparingInt(Candidate::x)
                .thenComparingInt(Candidate::z));
        if (safe.size() > maxCount) {
            return List.copyOf(safe.subList(0, maxCount));
        }
        return List.copyOf(safe);
    }
}

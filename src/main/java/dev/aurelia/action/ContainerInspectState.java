package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.locomotion.PathGrid.NodePos;
import dev.aurelia.storage.ContainerAccessResolver.AccessTarget;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java canonical target matching and mutable request state for {@link ContainerInspectAction},
 * kept free of Minecraft class references so idempotency rules are unit-testable offline.
 */
public final class ContainerInspectState {

    private final String actionId;
    private final String dimension;
    private final NodePos primaryPos;
    @Nullable
    private final NodePos secondaryPos;
    private final String blockId;

    private volatile BridgeState.ContainerInspectRequest latestRequest;
    private volatile AccessTarget accessTarget;

    public ContainerInspectState(
            String actionId,
            @Nullable String dimension,
            NodePos primaryPos,
            @Nullable NodePos secondaryPos,
            @Nullable String blockId,
            BridgeState.ContainerInspectRequest initialRequest,
            AccessTarget accessTarget
    ) {
        this.actionId = Objects.requireNonNull(actionId, "actionId");
        this.dimension = normalizeDimension(dimension);
        this.primaryPos = Objects.requireNonNull(primaryPos, "primaryPos");
        this.secondaryPos = secondaryPos;
        this.blockId = blockId != null ? blockId : "";
        this.latestRequest = Objects.requireNonNull(initialRequest, "initialRequest");
        this.accessTarget = Objects.requireNonNull(accessTarget, "accessTarget");
    }

    public String actionId() {
        return actionId;
    }

    public String dimension() {
        return dimension;
    }

    public NodePos primaryPos() {
        return primaryPos;
    }

    @Nullable
    public NodePos secondaryPos() {
        return secondaryPos;
    }

    public String blockId() {
        return blockId;
    }

    public BridgeState.ContainerInspectRequest latestRequest() {
        return latestRequest;
    }

    public AccessTarget accessTarget() {
        return accessTarget;
    }

    public void updateAccessTarget(AccessTarget updated) {
        if (updated != null) {
            this.accessTarget = updated;
        }
    }

    /**
     * Returns {@code true} when {@code targetDimension} and {@code canonicalPrimaryPos} refer to
     * the same canonical container (including either half of a double chest once canonicalized).
     */
    public boolean matchesCanonicalTarget(@Nullable String targetDimension, @Nullable NodePos canonicalPrimaryPos) {
        if (canonicalPrimaryPos == null) {
            return false;
        }
        return dimension.equals(normalizeDimension(targetDimension))
                && primaryPos.equals(canonicalPrimaryPos);
    }

    /**
     * Refreshes mutable request fields (e.g. {@code probe_item}, {@code probe_inventory_slot},
     * {@code side}, {@code confirmation_id}) without altering action identity or navigation.
     */
    public void refreshRequest(@Nullable BridgeState.ContainerInspectRequest updated) {
        if (updated != null) {
            this.latestRequest = updated;
        }
    }

    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dimension", dimension);
        map.put("x", primaryPos.x());
        map.put("y", primaryPos.y());
        map.put("z", primaryPos.z());
        if (!blockId.isEmpty()) {
            map.put("block_id", blockId);
        }
        map.put("target_face", accessTarget.faceName());
        if (latestRequest.probeItem() != null && !latestRequest.probeItem().isBlank()) {
            map.put("probe_item", latestRequest.probeItem());
        }
        return map;
    }

    public static String normalizeDimension(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "minecraft:overworld";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }
}

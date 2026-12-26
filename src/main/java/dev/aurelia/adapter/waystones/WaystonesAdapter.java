package dev.aurelia.adapter.waystones;

import com.mojang.datafixers.util.Either;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.TeleportProvider;
import net.blay09.mods.waystones.api.Waystone;
import net.blay09.mods.waystones.api.WaystoneTeleportContext;
import net.blay09.mods.waystones.api.WaystonesAPI;
import net.blay09.mods.waystones.api.error.WaystoneTeleportError;
import net.blay09.mods.waystones.api.requirement.WarpRequirement;
import net.blay09.mods.waystones.core.PlayerWaystoneManager;
import net.blay09.mods.waystones.item.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Optional Waystones adapter loaded strictly when {@code ModList.get().isLoaded("waystones")}.
 * Registers into {@link dev.aurelia.provider.TeleportRegistry} to discover/activate nearby
 * Waystones, list Muse's known Waystones, and warp via nearby Waystone blocks or Warp Stone /
 * Warp Scroll items respecting XP costs and cooldowns.
 */
public final class WaystonesAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, TeleportProvider {

    public static final String ADAPTER_ID = "waystones";
    public static final String TARGET_MOD_ID = "waystones";
    private static final int NEARBY_SCAN_RADIUS = 8;

    @Override
    public String id() {
        return ADAPTER_ID;
    }

    @Override
    public String modId() {
        return TARGET_MOD_ID;
    }

    @Override
    public List<String> capabilities() {
        return List.of("teleport_provider", "waystone_list", "waystone_teleport");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        context.teleportRegistry().register(this);
    }

    @Override
    public int priority() {
        return 50;
    }

    @Override
    public List<TeleportDestination> listDestinations(SyntheticPlayer player) {
        if (player == null) {
            return List.of();
        }
        Collection<Waystone> activated = WaystonesAPI.getActivatedWaystones(player);
        Waystone fromWaystone = findNearbyWaystone(player, NEARBY_SCAN_RADIUS).orElse(null);
        WarpItemSource warpItem = findWarpItem(player);
        boolean hasWarpSource = fromWaystone != null || warpItem != null;

        List<TeleportDestination> out = new ArrayList<>(activated.size());
        for (Waystone waystone : activated) {
            if (!waystone.isValid()) {
                continue;
            }
            boolean available = hasWarpSource;
            String reason = hasWarpSource ? null : "no_waystone_or_warp_item";
            double cooldownSec = 0.0;

            if (warpItem != null) {
                if (player.getCooldowns().isOnCooldown(warpItem.stack().getItem())) {
                    float pct = player.getCooldowns().getCooldownPercent(warpItem.stack().getItem(), 0.0f);
                    cooldownSec = Math.max(0.05, Math.round(pct * 100.0) / 100.0);
                    if (fromWaystone == null) {
                        available = false;
                        reason = "cooldown_active";
                    }
                }
            }

            // Check Waystones' own requirement resolver (XP cost, dimensional rules, etc.)
            if (available) {
                Either<WaystoneTeleportContext, WaystoneTeleportError> ctxRes =
                        buildTeleportContext(player, waystone, fromWaystone, warpItem);
                if (ctxRes.right().isPresent()) {
                    available = false;
                    reason = ctxRes.right().get().getComponent().getString();
                } else {
                    WaystoneTeleportContext ctx = ctxRes.left().orElseThrow();
                    WarpRequirement req = WaystonesAPI.resolveRequirements(ctx);
                    if (req != null && !req.canAfford(player)) {
                        available = false;
                        reason = "requirements_not_met";
                    }
                }
            }

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("waystone_uid", waystone.getWaystoneUid().toString());
            meta.put("waystone_type", waystone.getWaystoneType().toString());
            meta.put("from_nearby_waystone", fromWaystone != null);
            if (warpItem != null) {
                meta.put("warp_item", warpItem.kind());
            }

            BlockPos pos = waystone.getPos();
            out.add(new TeleportDestination(
                    "waystones:" + waystone.getWaystoneUid(),
                    waystone.getEffectiveName().getString(),
                    ADAPTER_ID,
                    waystone.getDimension().location().toString(),
                    (double) pos.getX(),
                    (double) pos.getY(),
                    (double) pos.getZ(),
                    null,
                    cooldownSec,
                    available,
                    reason,
                    meta
            ));
        }
        return List.copyOf(out);
    }

    @Override
    public TeleportCheck canTeleport(SyntheticPlayer player, TeleportRequest request) {
        if (player == null) {
            return TeleportCheck.denied("companion_offline", "Companion is offline.");
        }
        Waystone target = resolveTargetWaystone(player, request);
        if (target == null) {
            return TeleportCheck.denied("destination_not_found", "No activated Waystone matched the request.");
        }
        Waystone fromWaystone = findNearbyWaystone(player, NEARBY_SCAN_RADIUS).orElse(null);
        WarpItemSource warpItem = findWarpItem(player);
        if (fromWaystone == null && warpItem == null) {
            return TeleportCheck.denied("no_warp_source",
                    "Move near an activated Waystone or carry a Warp Stone / Warp Scroll.");
        }
        if (fromWaystone == null && warpItem != null && player.getCooldowns().isOnCooldown(warpItem.stack().getItem())) {
            return TeleportCheck.denied("cooldown_active", "Carried " + warpItem.kind() + " is on cooldown.");
        }
        // Check Waystones global cooldown map
        for (Map.Entry<net.minecraft.resources.ResourceLocation, Long> cd : PlayerWaystoneManager.getCooldowns(player).entrySet()) {
            long msLeft = PlayerWaystoneManager.getCooldownMillisLeft(player, cd.getKey());
            if (msLeft > 0L) {
                return TeleportCheck.denied("cooldown_active",
                        "Waystone cooldown active (" + Math.ceil(msLeft / 1000.0) + "s remaining).");
            }
        }
        Either<WaystoneTeleportContext, WaystoneTeleportError> ctxRes =
                buildTeleportContext(player, target, fromWaystone, warpItem);
        if (ctxRes.right().isPresent()) {
            return TeleportCheck.denied("waystone_error", ctxRes.right().get().getComponent().getString());
        }
        WarpRequirement req = WaystonesAPI.resolveRequirements(ctxRes.left().orElseThrow());
        if (req != null && !req.canAfford(player)) {
            return TeleportCheck.denied("insufficient_xp_or_requirements",
                    "Companion cannot afford the XP cost or warp requirements for this Waystone.");
        }
        return TeleportCheck.ok();
    }

    @Override
    public TeleportResult executeTeleport(SyntheticPlayer player, TeleportRequest request) {
        Waystone target = resolveTargetWaystone(player, request);
        if (target == null) {
            return TeleportResult.failure("destination_not_found",
                    "No activated Waystone matched the request.", ADAPTER_ID, request.destinationId());
        }
        Waystone fromWaystone = findNearbyWaystone(player, NEARBY_SCAN_RADIUS).orElse(null);
        WarpItemSource warpItem = findWarpItem(player);
        if (fromWaystone == null && warpItem == null) {
            return TeleportResult.failure("no_warp_source",
                    "Move near an activated Waystone or carry a Warp Stone / Warp Scroll.",
                    ADAPTER_ID, "waystones:" + target.getWaystoneUid());
        }

        Either<WaystoneTeleportContext, WaystoneTeleportError> ctxRes =
                buildTeleportContext(player, target, fromWaystone, warpItem);
        if (ctxRes.right().isPresent()) {
            return TeleportResult.failure("waystone_error",
                    ctxRes.right().get().getComponent().getString(),
                    ADAPTER_ID, "waystones:" + target.getWaystoneUid());
        }
        WaystoneTeleportContext ctx = ctxRes.left().orElseThrow();
        Either<List<Entity>, WaystoneTeleportError> teleportRes = WaystonesAPI.tryTeleport(ctx);
        if (teleportRes.right().isPresent()) {
            return TeleportResult.failure("waystone_teleport_failed",
                    teleportRes.right().get().getComponent().getString(),
                    ADAPTER_ID, "waystones:" + target.getWaystoneUid());
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("waystone_uid", target.getWaystoneUid().toString());
        details.put("waystone_name", target.getEffectiveName().getString());
        details.put("used_source", fromWaystone != null ? "waystone_block" : warpItem.kind());
        return TeleportResult.success(
                ADAPTER_ID,
                "waystones:" + target.getWaystoneUid(),
                player.serverLevel().dimension().location().toString(),
                new Vec3Target(round2(player.getX()), round2(player.getY()), round2(player.getZ())),
                "Warped to Waystone '" + target.getEffectiveName().getString() + "'.",
                details
        );
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline",
                    "Companion is offline. Call POST /session/join first.", ADAPTER_ID, action);
        }
        String normalizedAction = action.trim().toLowerCase(Locale.ROOT);
        return switch (normalizedAction) {
            case "list_waystones" -> {
                List<TeleportDestination> list = listDestinations(companion);
                List<Map<String, Object>> rows = new ArrayList<>(list.size());
                for (TeleportDestination d : list) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", d.id());
                    row.put("name", d.name());
                    row.put("dimension", d.dimension());
                    row.put("x", d.x());
                    row.put("y", d.y());
                    row.put("z", d.z());
                    row.put("available", d.available());
                    row.put("reason", d.reason());
                    row.put("cooldown_seconds", d.cooldownSeconds());
                    rows.add(row);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                        "Listed " + rows.size() + " activated Waystones.", Map.of("waystones", rows));
            }
            case "nearby_waystones" -> {
                int radius = params.get("radius") instanceof Number n ? Math.clamp(n.intValue(), 1, 32) : NEARBY_SCAN_RADIUS;
                List<Map<String, Object>> rows = new ArrayList<>();
                for (Waystone ws : scanNearbyWaystones(companion.serverLevel(), companion.blockPosition(), radius)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", "waystones:" + ws.getWaystoneUid());
                    row.put("name", ws.getEffectiveName().getString());
                    row.put("dimension", ws.getDimension().location().toString());
                    row.put("x", ws.getPos().getX());
                    row.put("y", ws.getPos().getY());
                    row.put("z", ws.getPos().getZ());
                    row.put("activated", WaystonesAPI.isWaystoneActivated(companion, ws));
                    rows.add(row);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                        "Found " + rows.size() + " nearby Waystones.", Map.of("waystones", rows));
            }
            case "activate_nearby" -> {
                int radius = params.get("radius") instanceof Number n ? Math.clamp(n.intValue(), 1, 16) : NEARBY_SCAN_RADIUS;
                List<Waystone> nearby = scanNearbyWaystones(companion.serverLevel(), companion.blockPosition(), radius);
                int activatedCount = 0;
                List<String> activatedNames = new ArrayList<>();
                for (Waystone ws : nearby) {
                    if (!WaystonesAPI.isWaystoneActivated(companion, ws)) {
                        WaystonesAPI.activateWaystone(companion, ws);
                        activatedCount++;
                        activatedNames.add(ws.getEffectiveName().getString());
                    }
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, normalizedAction,
                        "Activated " + activatedCount + " nearby Waystones.",
                        Map.of("activated_count", activatedCount, "activated_names", activatedNames));
            }
            case "teleport" -> {
                String destId = params.get("destination_id") instanceof String s ? s.trim() : null;
                String name = params.get("name") instanceof String s ? s.trim() : null;
                TeleportResult res = executeTeleport(companion, new TeleportRequest(destId, name, ADAPTER_ID, null, null, null));
                Map<String, Object> data = new LinkedHashMap<>(res.details());
                data.put("destination_id", res.destinationId());
                data.put("dimension", res.dimension());
                yield new AdapterRegistry.CallResult(res.ok(), res.code(), ADAPTER_ID, normalizedAction, res.message(), data);
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private static Either<WaystoneTeleportContext, WaystoneTeleportError> buildTeleportContext(
            SyntheticPlayer player,
            Waystone target,
            @Nullable Waystone fromWaystone,
            @Nullable WarpItemSource warpItem
    ) {
        return WaystonesAPI.createDefaultTeleportContext(player, target, ctx -> {
            if (fromWaystone != null) {
                ctx.setFromWaystone(fromWaystone);
            } else if (warpItem != null) {
                ctx.setWarpItem(warpItem.stack());
                ctx.setWarpHand(warpItem.hand());
            }
        });
    }

    @Nullable
    private static Waystone resolveTargetWaystone(SyntheticPlayer player, TeleportRequest request) {
        String destId = request.destinationId() != null ? request.destinationId().trim() : "";
        String wantedName = request.name() != null ? request.name().trim() : "";

        if (!destId.isEmpty()) {
            String uidStr = destId.startsWith("waystones:") ? destId.substring("waystones:".length()) : destId;
            try {
                UUID uid = UUID.fromString(uidStr);
                Optional<Waystone> byUid = WaystonesAPI.getWaystone(player.serverLevel(), uid);
                if (byUid.isPresent() && WaystonesAPI.isWaystoneActivated(player, byUid.get())) {
                    return byUid.get();
                }
            } catch (IllegalArgumentException ignored) {
                // Fall through to name match
            }
            if (wantedName.isEmpty()) {
                wantedName = destId;
            }
        }

        if (wantedName.isEmpty()) {
            return null;
        }
        String lower = wantedName.toLowerCase(Locale.ROOT);
        for (Waystone ws : WaystonesAPI.getActivatedWaystones(player)) {
            if (ws.getEffectiveName().getString().equalsIgnoreCase(wantedName)) {
                return ws;
            }
        }
        for (Waystone ws : WaystonesAPI.getActivatedWaystones(player)) {
            if (ws.getEffectiveName().getString().toLowerCase(Locale.ROOT).contains(lower)) {
                return ws;
            }
        }
        return null;
    }

    private static Optional<Waystone> findNearbyWaystone(SyntheticPlayer player, int radius) {
        List<Waystone> found = scanNearbyWaystones(player.serverLevel(), player.blockPosition(), radius);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    private static List<Waystone> scanNearbyWaystones(ServerLevel level, BlockPos center, int radius) {
        List<Waystone> out = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int r2 = radius * radius;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > r2) {
                    continue;
                }
                for (int dy = -4; dy <= 4; dy++) {
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.isLoaded(cursor)) {
                        continue;
                    }
                    WaystonesAPI.getWaystoneAt(level, cursor).ifPresent(ws -> {
                        if (out.stream().noneMatch(e -> e.getWaystoneUid().equals(ws.getWaystoneUid()))) {
                            out.add(ws);
                        }
                    });
                }
            }
        }
        return out;
    }

    @Nullable
    private static WarpItemSource findWarpItem(SyntheticPlayer player) {
        Item warpStone = ModItems.warpStone;
        Item warpScroll = ModItems.warpScroll;
        Item returnScroll = ModItems.returnScroll;

        WarpItemSource offhandCheck = matchWarpItem(player.getOffhandItem(), InteractionHand.OFF_HAND, warpStone, warpScroll, returnScroll);
        if (offhandCheck != null) {
            return offhandCheck;
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            WarpItemSource s = matchWarpItem(inv.items.get(i), InteractionHand.MAIN_HAND, warpStone, warpScroll, returnScroll);
            if (s != null) {
                return s;
            }
        }
        return null;
    }

    @Nullable
    private static WarpItemSource matchWarpItem(
            ItemStack stack,
            InteractionHand hand,
            @Nullable Item warpStone,
            @Nullable Item warpScroll,
            @Nullable Item returnScroll
    ) {
        if (stack.isEmpty()) {
            return null;
        }
        if (warpStone != null && stack.is(warpStone)) {
            return new WarpItemSource("warp_stone", stack, hand);
        }
        if (warpScroll != null && stack.is(warpScroll)) {
            return new WarpItemSource("warp_scroll", stack, hand);
        }
        if (returnScroll != null && stack.is(returnScroll)) {
            return new WarpItemSource("return_scroll", stack, hand);
        }
        return null;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record WarpItemSource(String kind, ItemStack stack, InteractionHand hand) {
    }
}

package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Built-in {@link TeleportProvider} covering vanilla teleport items (Ender Pearl targeted throw,
 * Chorus Fruit emergency blink) and generic usable bound warp/recall items via authentic
 * {@link Item#use} / {@link Item#finishUsingItem} server-side execution.
 */
public final class NativeTeleportProvider implements TeleportProvider {

    public static final String PROVIDER_ID = "native";
    public static final String DEST_ENDER_PEARL = "native:ender_pearl";
    public static final String DEST_CHORUS_FRUIT = "native:chorus_fruit";
    public static final String DEST_ITEM_PREFIX = "native:item:";

    private static final double PEARL_SPEED = 1.5;
    private static final double PEARL_GRAVITY = 0.03;
    private static final List<String> WARP_ITEM_PATH_HINTS = List.of(
            "grave_key",
            "tablet_of_home",
            "tablet_of_recall",
            "bound_scroll",
            "return_scroll",
            "portal_scroll",
            "warp_scroll",
            "dislocator"
    );

    private final SafetyGuard safetyGuard;

    public NativeTeleportProvider(SafetyGuard safetyGuard) {
        this.safetyGuard = Objects.requireNonNull(safetyGuard, "safetyGuard");
    }

    @Override
    public String id() {
        return PROVIDER_ID;
    }

    @Override
    public int priority() {
        return 10;
    }

    @Override
    public List<TeleportDestination> listDestinations(SyntheticPlayer player) {
        if (player == null) {
            return List.of();
        }
        String dim = player.serverLevel().dimension().location().toString();
        List<TeleportDestination> out = new ArrayList<>();

        int pearlCount = countItem(player, Items.ENDER_PEARL);
        if (pearlCount > 0) {
            double cooldown = cooldownSeconds(player, Items.ENDER_PEARL);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("item_id", "minecraft:ender_pearl");
            meta.put("count", pearlCount);
            meta.put("requires_target", true);
            out.add(new TeleportDestination(
                    DEST_ENDER_PEARL,
                    "Ender Pearl",
                    PROVIDER_ID,
                    dim,
                    null,
                    null,
                    null,
                    0.0,
                    cooldown,
                    cooldown <= 0.0,
                    cooldown > 0.0 ? "cooldown_active" : null,
                    meta
            ));
        }

        int chorusCount = countItem(player, Items.CHORUS_FRUIT);
        if (chorusCount > 0) {
            double cooldown = cooldownSeconds(player, Items.CHORUS_FRUIT);
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("item_id", "minecraft:chorus_fruit");
            meta.put("count", chorusCount);
            meta.put("random_blink", true);
            out.add(new TeleportDestination(
                    DEST_CHORUS_FRUIT,
                    "Chorus Fruit",
                    PROVIDER_ID,
                    dim,
                    null,
                    null,
                    null,
                    0.0,
                    cooldown,
                    cooldown <= 0.0,
                    cooldown > 0.0 ? "cooldown_active" : null,
                    meta
            ));
        }

        // Discover generic usable bound warp scrolls, grave keys, or dislocators in inventory/offhand
        Map<String, Integer> warpItemCounts = new LinkedHashMap<>();
        Map<String, ItemStack> warpItemSamples = new LinkedHashMap<>();
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            collectIfWarpItem(inv.items.get(i), warpItemCounts, warpItemSamples);
        }
        collectIfWarpItem(player.getOffhandItem(), warpItemCounts, warpItemSamples);

        for (Map.Entry<String, Integer> entry : warpItemCounts.entrySet()) {
            String itemId = entry.getKey();
            ItemStack sample = warpItemSamples.get(itemId);
            double cooldown = cooldownSeconds(player, sample.getItem());
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("item_id", itemId);
            meta.put("count", entry.getValue());
            meta.put("usable_warp_item", true);
            out.add(new TeleportDestination(
                    DEST_ITEM_PREFIX + itemId,
                    sample.getHoverName().getString(),
                    PROVIDER_ID,
                    dim,
                    null,
                    null,
                    null,
                    0.0,
                    cooldown,
                    cooldown <= 0.0,
                    cooldown > 0.0 ? "cooldown_active" : null,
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
        String destKind = classifyRequest(request);
        if (destKind == null) {
            return TeleportCheck.denied("destination_not_found", "No matching native teleport item for request.");
        }
        if ("ender_pearl".equals(destKind)) {
            if (findItemHandOrSlot(player, "minecraft:ender_pearl") == null) {
                return TeleportCheck.denied("item_missing", "No Ender Pearl in inventory.");
            }
            if (player.getCooldowns().isOnCooldown(Items.ENDER_PEARL)) {
                return TeleportCheck.denied("cooldown_active", "Ender Pearl is on cooldown.");
            }
            if (request.target() == null) {
                return TeleportCheck.denied("missing_target", "target {x, y, z} is required for Ender Pearl throw.");
            }
            return TeleportCheck.ok();
        }
        if ("chorus_fruit".equals(destKind)) {
            if (findItemHandOrSlot(player, "minecraft:chorus_fruit") == null) {
                return TeleportCheck.denied("item_missing", "No Chorus Fruit in inventory.");
            }
            if (player.getCooldowns().isOnCooldown(Items.CHORUS_FRUIT)) {
                return TeleportCheck.denied("cooldown_active", "Chorus Fruit is on cooldown.");
            }
            return TeleportCheck.ok();
        }
        String itemId = destKind.startsWith("item:") ? destKind.substring(5) : destKind;
        ItemMatch match = findItemHandOrSlot(player, itemId);
        if (match == null) {
            return TeleportCheck.denied("item_missing", "Usable warp item '" + itemId + "' not found in inventory.");
        }
        if (player.getCooldowns().isOnCooldown(match.stack().getItem())) {
            return TeleportCheck.denied("cooldown_active", "Warp item '" + itemId + "' is on cooldown.");
        }
        SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(
                itemId, match.stack().getRarity().name(), request.confirmationId()
        );
        if (!rare.allowed()) {
            return TeleportCheck.denied(rare.code(), rare.reason());
        }
        return TeleportCheck.ok();
    }

    @Override
    public TeleportResult executeTeleport(SyntheticPlayer player, TeleportRequest request) {
        String destKind = classifyRequest(request);
        if (destKind == null) {
            return TeleportResult.failure("destination_not_found", "No matching native teleport item.", PROVIDER_ID, request.destinationId());
        }
        if ("ender_pearl".equals(destKind)) {
            return executeEnderPearlThrow(player, request.target());
        }
        if ("chorus_fruit".equals(destKind)) {
            return executeChorusFruit(player);
        }
        String itemId = destKind.startsWith("item:") ? destKind.substring(5) : destKind;
        return executeUsableWarpItem(player, itemId, request.confirmationId());
    }

    private TeleportResult executeEnderPearlThrow(SyntheticPlayer player, @Nullable Vec3Target target) {
        if (target == null) {
            return TeleportResult.failure("missing_target", "target {x, y, z} is required for Ender Pearl.", PROVIDER_ID, DEST_ENDER_PEARL);
        }
        ItemMatch match = findItemHandOrSlot(player, "minecraft:ender_pearl");
        if (match == null) {
            return TeleportResult.failure("item_missing", "No Ender Pearl in inventory.", PROVIDER_ID, DEST_ENDER_PEARL);
        }
        if (player.getCooldowns().isOnCooldown(Items.ENDER_PEARL)) {
            return TeleportResult.failure("cooldown_active", "Ender Pearl is on cooldown.", PROVIDER_ID, DEST_ENDER_PEARL);
        }

        InteractionHand hand = equipForUse(player, match);
        ItemStack held = player.getItemInHand(hand);
        ServerLevel level = player.serverLevel();

        // Aim with ballistic pitch compensation for vanilla ThrownEnderpearl speed (1.5) and gravity (0.03)
        AimAngles angles = computeBallisticAim(player.getEyePosition(), new Vec3(target.x(), target.y(), target.z()));
        player.setYRot(angles.yaw());
        player.setYHeadRot(angles.yaw());
        player.setYBodyRot(angles.yaw());
        player.setXRot(angles.pitch());

        int beforeCount = countItem(player, Items.ENDER_PEARL);
        InteractionResultHolder<ItemStack> result = player.gameMode.useItem(player, level, held, hand) == net.minecraft.world.InteractionResult.FAIL
                ? InteractionResultHolder.fail(held)
                : InteractionResultHolder.success(player.getItemInHand(hand));
        player.swing(hand);
        int afterCount = countItem(player, Items.ENDER_PEARL);

        boolean ok = result.getResult().consumesAction() || afterCount < beforeCount || player.getCooldowns().isOnCooldown(Items.ENDER_PEARL);
        if (!ok) {
            return TeleportResult.failure("throw_failed", "Failed to throw Ender Pearl.", PROVIDER_ID, DEST_ENDER_PEARL);
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("item_id", "minecraft:ender_pearl");
        details.put("thrown", true);
        details.put("target", Map.of("x", round2(target.x()), "y", round2(target.y()), "z", round2(target.z())));
        details.put("yaw", round2(angles.yaw()));
        details.put("pitch", round2(angles.pitch()));
        details.put("remaining_pearls", afterCount);
        return TeleportResult.success(
                PROVIDER_ID,
                DEST_ENDER_PEARL,
                level.dimension().location().toString(),
                new Vec3Target(round2(player.getX()), round2(player.getY()), round2(player.getZ())),
                "Threw Ender Pearl toward (" + round2(target.x()) + ", " + round2(target.y()) + ", " + round2(target.z()) + ").",
                details
        );
    }

    private TeleportResult executeChorusFruit(SyntheticPlayer player) {
        ItemMatch match = findItemHandOrSlot(player, "minecraft:chorus_fruit");
        if (match == null) {
            return TeleportResult.failure("item_missing", "No Chorus Fruit in inventory.", PROVIDER_ID, DEST_CHORUS_FRUIT);
        }
        if (player.getCooldowns().isOnCooldown(Items.CHORUS_FRUIT)) {
            return TeleportResult.failure("cooldown_active", "Chorus Fruit is on cooldown.", PROVIDER_ID, DEST_CHORUS_FRUIT);
        }
        InteractionHand hand = equipForUse(player, match);
        ItemStack stack = player.getItemInHand(hand);
        ServerLevel level = player.serverLevel();
        double beforeX = player.getX();
        double beforeY = player.getY();
        double beforeZ = player.getZ();

        ItemStack resultStack = stack.finishUsingItem(level, player);
        player.setItemInHand(hand, resultStack);

        double movedDist = Math.sqrt(
                Math.pow(player.getX() - beforeX, 2)
                        + Math.pow(player.getY() - beforeY, 2)
                        + Math.pow(player.getZ() - beforeZ, 2)
        );
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("item_id", "minecraft:chorus_fruit");
        details.put("distance_blinked", round2(movedDist));
        details.put("remaining_chorus", countItem(player, Items.CHORUS_FRUIT));
        return TeleportResult.success(
                PROVIDER_ID,
                DEST_CHORUS_FRUIT,
                player.serverLevel().dimension().location().toString(),
                new Vec3Target(round2(player.getX()), round2(player.getY()), round2(player.getZ())),
                "Consumed Chorus Fruit and blinked " + round2(movedDist) + " blocks.",
                details
        );
    }

    private TeleportResult executeUsableWarpItem(SyntheticPlayer player, String itemId, @Nullable String confirmationId) {
        ItemMatch match = findItemHandOrSlot(player, itemId);
        if (match == null) {
            return TeleportResult.failure("item_missing", "Warp item '" + itemId + "' not found in inventory.", PROVIDER_ID, DEST_ITEM_PREFIX + itemId);
        }
        SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(itemId, match.stack().getRarity().name(), confirmationId);
        if (!rare.allowed()) {
            return TeleportResult.failure(rare.code(), rare.reason(), PROVIDER_ID, DEST_ITEM_PREFIX + itemId);
        }
        InteractionHand hand = equipForUse(player, match);
        ItemStack stack = player.getItemInHand(hand);
        ServerLevel beforeLevel = player.serverLevel();
        double beforeX = player.getX();
        double beforeY = player.getY();
        double beforeZ = player.getZ();

        var useRes = player.gameMode.useItem(player, beforeLevel, stack, hand);
        if (player.isUsingItem() && stack.getUseDuration(player) > 0) {
            ItemStack finished = player.getUseItem().finishUsingItem(beforeLevel, player);
            player.stopUsingItem();
            player.setItemInHand(hand, finished);
        }
        player.swing(hand);

        boolean moved = beforeLevel != player.serverLevel()
                || Math.hypot(player.getX() - beforeX, player.getZ() - beforeZ) > 1.5
                || Math.abs(player.getY() - beforeY) > 1.5;

        if (!useRes.consumesAction() && !moved) {
            return TeleportResult.failure(
                    "item_use_failed",
                    "Using '" + itemId + "' did not trigger a teleport (it may be unbound or on cooldown).",
                    PROVIDER_ID,
                    DEST_ITEM_PREFIX + itemId
            );
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("item_id", itemId);
        details.put("result", useRes.name().toLowerCase(Locale.ROOT));
        details.put("moved", moved);
        return TeleportResult.success(
                PROVIDER_ID,
                DEST_ITEM_PREFIX + itemId,
                player.serverLevel().dimension().location().toString(),
                new Vec3Target(round2(player.getX()), round2(player.getY()), round2(player.getZ())),
                "Used warp item " + itemId + ".",
                details
        );
    }

    @Nullable
    private String classifyRequest(TeleportRequest request) {
        if (request.itemId() != null && !request.itemId().isBlank()) {
            String itemId = normalizeItemId(request.itemId());
            if ("minecraft:ender_pearl".equals(itemId)) {
                return "ender_pearl";
            }
            if ("minecraft:chorus_fruit".equals(itemId)) {
                return "chorus_fruit";
            }
            return "item:" + itemId;
        }
        String rawDest = request.destinationId() != null && !request.destinationId().isBlank()
                ? request.destinationId().trim().toLowerCase(Locale.ROOT)
                : (request.name() != null ? request.name().trim().toLowerCase(Locale.ROOT) : "");

        if (rawDest.isEmpty()) {
            return request.target() != null ? "ender_pearl" : null;
        }
        if (rawDest.equals(DEST_ENDER_PEARL) || rawDest.equals("ender_pearl")
                || rawDest.equals("minecraft:ender_pearl") || rawDest.equals("ender pearl")) {
            return "ender_pearl";
        }
        if (rawDest.equals(DEST_CHORUS_FRUIT) || rawDest.equals("chorus_fruit")
                || rawDest.equals("minecraft:chorus_fruit") || rawDest.equals("chorus fruit")) {
            return "chorus_fruit";
        }
        if (rawDest.startsWith(DEST_ITEM_PREFIX)) {
            return "item:" + rawDest.substring(DEST_ITEM_PREFIX.length());
        }
        if (rawDest.contains(":") && isWarpItemId(rawDest)) {
            return "item:" + rawDest;
        }
        return null;
    }

    private static void collectIfWarpItem(
            ItemStack stack,
            Map<String, Integer> counts,
            Map<String, ItemStack> samples
    ) {
        if (stack.isEmpty()) {
            return;
        }
        ResourceLocation key = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if ("waystones".equals(key.getNamespace())) {
            // Waystones items are exposed with full destination awareness by WaystonesAdapter
            return;
        }
        String fullId = key.toString();
        if (isWarpItemId(fullId)) {
            counts.merge(fullId, stack.getCount(), Integer::sum);
            samples.putIfAbsent(fullId, stack);
        }
    }

    private static boolean isWarpItemId(String itemId) {
        String lower = itemId.toLowerCase(Locale.ROOT);
        for (String hint : WARP_ITEM_PATH_HINTS) {
            if (lower.contains(hint)) {
                return true;
            }
        }
        return false;
    }

    private static InteractionHand equipForUse(SyntheticPlayer player, ItemMatch match) {
        if (match.hand() == InteractionHand.OFF_HAND) {
            return InteractionHand.OFF_HAND;
        }
        Inventory inv = player.getInventory();
        int slot = match.inventorySlot();
        if (slot >= 0 && slot < 9) {
            inv.selected = slot;
        } else if (slot >= 9) {
            int selected = inv.selected;
            ItemStack previous = inv.items.get(selected);
            inv.items.set(selected, inv.items.get(slot));
            inv.items.set(slot, previous);
        }
        return InteractionHand.MAIN_HAND;
    }

    @Nullable
    private static ItemMatch findItemHandOrSlot(SyntheticPlayer player, String normalizedItemId) {
        ItemStack offhand = player.getOffhandItem();
        if (!offhand.isEmpty() && BuiltInRegistries.ITEM.getKey(offhand.getItem()).toString().equals(normalizedItemId)) {
            return new ItemMatch(InteractionHand.OFF_HAND, -1, offhand);
        }
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(normalizedItemId)) {
                return new ItemMatch(InteractionHand.MAIN_HAND, i, s);
            }
        }
        return null;
    }

    private static int countItem(SyntheticPlayer player, Item item) {
        int count = 0;
        for (ItemStack s : player.getInventory().items) {
            if (!s.isEmpty() && s.is(item)) {
                count += s.getCount();
            }
        }
        if (player.getOffhandItem().is(item)) {
            count += player.getOffhandItem().getCount();
        }
        return count;
    }

    private static double cooldownSeconds(SyntheticPlayer player, Item item) {
        if (!player.getCooldowns().isOnCooldown(item)) {
            return 0.0;
        }
        float pct = player.getCooldowns().getCooldownPercent(item, 0.0f);
        return round2(Math.max(0.05, pct * 1.0));
    }

    private static AimAngles computeBallisticAim(Vec3 eye, Vec3 target) {
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);

        double v2 = PEARL_SPEED * PEARL_SPEED;
        double disc = v2 * v2 - PEARL_GRAVITY * (PEARL_GRAVITY * horizontal * horizontal + 2.0 * dy * v2);
        float pitch;
        if (disc >= 0.0 && horizontal > 0.01) {
            double tanTheta = (v2 - Math.sqrt(disc)) / (PEARL_GRAVITY * horizontal);
            pitch = (float) -Math.toDegrees(Math.atan(tanTheta));
        } else {
            pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.max(0.01, horizontal)));
        }
        pitch = Math.max(-85.0f, Math.min(85.0f, pitch));
        return new AimAngles(yaw, pitch);
    }

    private static String normalizeItemId(String raw) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record ItemMatch(InteractionHand hand, int inventorySlot, ItemStack stack) {
    }

    private record AimAngles(float yaw, float pitch) {
    }
}

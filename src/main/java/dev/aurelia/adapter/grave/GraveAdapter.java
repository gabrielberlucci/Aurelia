package dev.aurelia.adapter.grave;

import dev.aurelia.action.ActionRunner;
import dev.aurelia.action.CompanionAction;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import ovh.corail.tombstone.block.entity.BlockEntityPlayerGrave;
import ovh.corail.tombstone.capability.TBPlayerCapabilityHandler;
import ovh.corail.tombstone.helper.DeathHandler;
import ovh.corail.tombstone.helper.Location;
import ovh.corail.tombstone.item.ItemGraveKey;
import ovh.corail.tombstone.perk.Perk;
import ovh.corail.tombstone.perk.PerkRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Optional Corail Tombstone adapter loaded strictly when {@code ModList.get().isLoaded("tombstone")}.
 * Supports grave recovery (via Enchanted Grave's Key warp or navigating to grave coordinates from
 * {@link DeathHandler} / {@link WorldMemoryStore}) and Knowledge of Death perk inspection/upgrades.
 */
public final class GraveAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware {

    public static final String ADAPTER_ID = "tombstone";
    public static final String TARGET_MOD_ID = "tombstone";
    private static final double RECOVER_REACH = 6.0;

    @Nullable
    private volatile WorldMemoryStore memoryStore;
    @Nullable
    private volatile ActionRunner actionRunner;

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
        return List.of("grave_recovery", "enchanted_grave_key", "knowledge_of_death_perks");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.memoryStore = context.worldMemoryStore();
        this.actionRunner = context.actionRunner();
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
            case "list_graves" -> listGraves(companion);
            case "recover_grave" -> recoverGrave(companion, server, params);
            case "list_perks" -> listPerks(companion);
            case "upgrade_perk" -> upgradePerk(companion, params);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult listGraves(SyntheticPlayer companion) {
        List<Map<String, Object>> graves = new ArrayList<>();
        for (Location loc : DeathHandler.INSTANCE.getGraveList(companion)) {
            if (loc == null || loc.isOrigin()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("dimension", loc.getDimString());
            row.put("x", loc.getX());
            row.put("y", loc.getY());
            row.put("z", loc.getZ());
            row.put("source", "tombstone_death_handler");
            graves.add(row);
        }
        WorldMemoryStore store = this.memoryStore;
        if (store != null) {
            for (WorldMemoryStore.DeathEntry entry : store.listDeathHistory(null)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("dimension", entry.dimension());
                row.put("x", entry.x());
                row.put("y", entry.y());
                row.put("z", entry.z());
                row.put("cause", entry.cause());
                row.put("timestamp", entry.timestamp());
                row.put("source", "world_memory");
                graves.add(row);
            }
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "list_graves",
                "Listed " + graves.size() + " grave/death records.",
                listGravesData(companion, graves));
    }

    private static Map<String, Object> listGravesData(SyntheticPlayer companion, List<Map<String, Object>> graves) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("graves", graves);
        data.put("has_enchanted_key", findEnchantedGraveKeySlot(companion) >= 0);
        boolean locked = GraveRecoveryGuard.deferRecovery(companion);
        data.put("recovery_locked", locked);
        if (locked) {
            data.put("recovery_locked_reason", "companion_dead");
            data.put("recovery_locked_hint",
                    "Respawn first with POST /action/respawn; grave recovery unlocks after companion_respawned.");
        }
        return data;
    }

    private AdapterRegistry.CallResult recoverGrave(
            SyntheticPlayer companion,
            MinecraftServer server,
            Map<String, Object> params
    ) {
        if (GraveRecoveryGuard.deferRecovery(companion)) {
            return GraveRecoveryGuard.deferredResult(ADAPTER_ID, "recover_grave");
        }
        boolean useKey = !Boolean.FALSE.equals(asBoolean(params.get("use_key")));
        boolean navigate = !Boolean.FALSE.equals(asBoolean(params.get("navigate")));

        boolean usedKey = false;
        if (useKey) {
            int keySlot = findEnchantedGraveKeySlot(companion);
            if (keySlot >= 0) {
                Inventory inv = companion.getInventory();
                if (keySlot < 9) {
                    inv.selected = keySlot;
                } else {
                    int selected = inv.selected;
                    ItemStack prev = inv.items.get(selected);
                    inv.items.set(selected, inv.items.get(keySlot));
                    inv.items.set(keySlot, prev);
                }
                ItemStack keyStack = companion.getMainHandItem();
                ServerLevel beforeLevel = companion.serverLevel();
                companion.gameMode.useItem(companion, beforeLevel, keyStack, InteractionHand.MAIN_HAND);
                if (companion.isUsingItem() && keyStack.getUseDuration(companion) > 0) {
                    ItemStack finished = companion.getUseItem().finishUsingItem(beforeLevel, companion);
                    companion.stopUsingItem();
                    companion.setItemInHand(InteractionHand.MAIN_HAND, finished);
                }
                usedKey = true;
            }
        }

        GraveTarget target = resolveLatestGraveTarget(companion, server);
        if (target == null) {
            return AdapterRegistry.CallResult.failure("grave_not_found",
                    "No Corail Tombstone grave or death history coordinate found for companion.", ADAPTER_ID, "recover_grave");
        }

        ServerLevel targetLevel = resolveLevel(server, target.dimension());
        if (targetLevel == null) {
            return AdapterRegistry.CallResult.failure("dimension_not_found",
                    "Grave dimension '" + target.dimension() + "' is not loaded.", ADAPTER_ID, "recover_grave");
        }

        BlockEntityPlayerGrave grave = targetLevel.isLoaded(target.pos())
                ? findOwnedGraveNear(targetLevel, target.pos(), companion)
                : null;

        if (grave != null && companion.serverLevel() == targetLevel
                && companion.position().distanceTo(Vec3.atCenterOf(grave.getBlockPos())) <= RECOVER_REACH) {
            grave.giveInventory(companion);
            DeathHandler.INSTANCE.removeGrave(companion, new Location(grave.getBlockPos(), targetLevel));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("status", "recovered");
            data.put("used_enchanted_key", usedKey);
            data.put("dimension", target.dimension());
            data.put("position", Map.of("x", grave.getBlockPos().getX(), "y", grave.getBlockPos().getY(), "z", grave.getBlockPos().getZ()));
            return AdapterRegistry.CallResult.success(ADAPTER_ID, "recover_grave",
                    "Recovered Corail Tombstone grave at (" + grave.getBlockPos().getX() + ", "
                            + grave.getBlockPos().getY() + ", " + grave.getBlockPos().getZ() + ").", data);
        }

        if (navigate && companion.serverLevel() == targetLevel && actionRunner != null) {
            String actionId = actionRunner.allocateActionId();
            var started = actionRunner.start(new RecoverTombstoneAction(actionId, target), companion);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("status", "navigating");
            data.put("action_id", started.actionId());
            data.put("used_enchanted_key", usedKey);
            data.put("dimension", target.dimension());
            data.put("position", Map.of("x", target.pos().getX(), "y", target.pos().getY(), "z", target.pos().getZ()));
            return AdapterRegistry.CallResult.success(ADAPTER_ID, "recover_grave",
                    "Navigating to Corail Tombstone grave coordinates to recover items.", data);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("used_enchanted_key", usedKey);
        data.put("dimension", target.dimension());
        data.put("position", Map.of("x", target.pos().getX(), "y", target.pos().getY(), "z", target.pos().getZ()));
        return new AdapterRegistry.CallResult(false, "grave_out_of_reach", ADAPTER_ID, "recover_grave",
                usedKey ? "Used Enchanted Grave's Key; grave is not yet within reach."
                        : "Grave is outside survival reach or in another dimension.", data);
    }

    private AdapterRegistry.CallResult listPerks(SyntheticPlayer companion) {
        int knowledge = TBPlayerCapabilityHandler.getKnowledge(companion);
        int totalPoints = TBPlayerCapabilityHandler.getTotalPerkPoints(companion);
        int usedPoints = TBPlayerCapabilityHandler.getTotalUsedPerkPoints(companion);
        int alignmentValue = TBPlayerCapabilityHandler.getAlignmentValue(companion);
        int alignmentLevel = TBPlayerCapabilityHandler.getAlignmentLevel(companion);

        List<Map<String, Object>> perks = new ArrayList<>();
        PerkRegistry.values().forEach(perk -> {
            int level = TBPlayerCapabilityHandler.getPerkLevel(companion, perk);
            int levelWithBonus = TBPlayerCapabilityHandler.getPerkLevelWithBonus(companion, perk);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", PerkRegistry.getStringKey(perk));
            row.put("name", perk.getTranslation().getString());
            row.put("branch", perk.getBranch().getSerializedName());
            row.put("branch_tier", perk.getBranchTier());
            row.put("level", level);
            row.put("level_with_bonus", levelWithBonus);
            row.put("max_level", perk.getLevelMax());
            row.put("next_cost", level < perk.getLevelMax() ? perk.getCost(level + 1) : null);
            row.put("can_upgrade", TBPlayerCapabilityHandler.canUpgradePerk(companion, perk));
            row.put("disabled", perk.isDisabled(companion));
            perks.add(row);
        });

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("knowledge", knowledge);
        data.put("total_points", totalPoints);
        data.put("used_points", usedPoints);
        data.put("available_points", Math.max(0, totalPoints - usedPoints));
        data.put("alignment_value", alignmentValue);
        data.put("alignment_level", alignmentLevel);
        data.put("perks", perks);
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "list_perks",
                "Listed " + perks.size() + " Knowledge of Death perks.", data);
    }

    private AdapterRegistry.CallResult upgradePerk(SyntheticPlayer companion, Map<String, Object> params) {
        String perkId = asString(params.get("perk_id"));
        if (perkId == null || perkId.isBlank()) {
            return AdapterRegistry.CallResult.failure("invalid_params",
                    "perk_id is required for upgrade_perk.", ADAPTER_ID, "upgrade_perk");
        }
        String normalized = perkId.contains(":") ? perkId.toLowerCase(Locale.ROOT) : "tombstone:" + perkId.toLowerCase(Locale.ROOT);
        Perk perk = PerkRegistry.getValue(normalized);
        if (perk == null) {
            perk = PerkRegistry.getValue(perkId.toLowerCase(Locale.ROOT));
        }
        if (perk == null) {
            return AdapterRegistry.CallResult.failure("perk_not_found",
                    "Unknown Corail Tombstone perk '" + perkId + "'.", ADAPTER_ID, "upgrade_perk");
        }
        if (!TBPlayerCapabilityHandler.canUpgradePerk(companion, perk)) {
            return AdapterRegistry.CallResult.failure("cannot_upgrade_perk",
                    "Cannot upgrade perk '" + PerkRegistry.getStringKey(perk) + "' (insufficient points, max level, alignment, or disabled).",
                    ADAPTER_ID, "upgrade_perk");
        }
        int previousLevel = TBPlayerCapabilityHandler.getPerkLevel(companion, perk);
        int nextLevel = previousLevel + 1;
        TBPlayerCapabilityHandler.setPerk(companion, perk, nextLevel);
        int remainingPoints = Math.max(0, TBPlayerCapabilityHandler.getTotalPerkPoints(companion)
                - TBPlayerCapabilityHandler.getTotalUsedPerkPoints(companion));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("perk_id", PerkRegistry.getStringKey(perk));
        data.put("previous_level", previousLevel);
        data.put("new_level", nextLevel);
        data.put("available_points", remainingPoints);
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "upgrade_perk",
                "Upgraded perk " + PerkRegistry.getStringKey(perk) + " from " + previousLevel + " to " + nextLevel + ".", data);
    }

    @Nullable
    private GraveTarget resolveLatestGraveTarget(SyntheticPlayer companion, MinecraftServer server) {
        Location last = DeathHandler.INSTANCE.getLastGrave(server, companion);
        if (last != null && !last.isOrigin()) {
            return new GraveTarget(last.getDimString(), last.getPos());
        }
        WorldMemoryStore store = this.memoryStore;
        if (store != null) {
            Optional<WorldMemoryStore.DeathEntry> latest = store.latestDeath();
            if (latest.isPresent()) {
                WorldMemoryStore.DeathEntry entry = latest.get();
                return new GraveTarget(entry.dimension(), BlockPos.containing(entry.x(), entry.y(), entry.z()));
            }
        }
        return null;
    }

    private static int findEnchantedGraveKeySlot(SyntheticPlayer companion) {
        Inventory inv = companion.getInventory();
        for (int i = 0; i < inv.items.size(); i++) {
            ItemStack s = inv.items.get(i);
            if (!s.isEmpty() && s.getItem() instanceof ItemGraveKey key && key.isEnchanted(s)) {
                return i;
            }
        }
        return -1;
    }

    @Nullable
    private static BlockEntityPlayerGrave findOwnedGraveNear(ServerLevel level, BlockPos center, SyntheticPlayer companion) {
        BlockEntity direct = level.getBlockEntity(center);
        if (direct instanceof BlockEntityPlayerGrave g && g.isOwner(companion)) {
            return g;
        }
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.isLoaded(pos)) {
                        continue;
                    }
                    BlockEntity be = level.getBlockEntity(pos);
                    if (be instanceof BlockEntityPlayerGrave g && g.isOwner(companion)) {
                        return g;
                    }
                }
            }
        }
        return null;
    }

    @Nullable
    private static ServerLevel resolveLevel(MinecraftServer server, String dimension) {
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    @Nullable
    private static String asString(@Nullable Object raw) {
        return raw instanceof String s ? s.trim() : null;
    }

    @Nullable
    private static Boolean asBoolean(@Nullable Object raw) {
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw instanceof String s) {
            if ("true".equalsIgnoreCase(s.trim())) {
                return true;
            }
            if ("false".equalsIgnoreCase(s.trim())) {
                return false;
            }
        }
        return null;
    }

    private record GraveTarget(String dimension, BlockPos pos) {
    }

    private static final class RecoverTombstoneAction implements CompanionAction {

        private final String id;
        private final GraveTarget target;
        private boolean navigating = false;

        private RecoverTombstoneAction(String id, GraveTarget target) {
            this.id = id;
            this.target = target;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public String type() {
            return "recover_grave";
        }

        @Override
        public String statusLabel() {
            return "recovering grave";
        }

        @Override
        public ActionTickResult tick(ActionContext ctx) {
            SyntheticPlayer companion = ctx.companion();
            if (GraveRecoveryGuard.deferRecovery(companion)) {
                return ActionTickResult.failed("companion_dead",
                        "Companion died before recovering the grave; call POST /action/respawn, then retry recover_grave.",
                        summary());
            }
            ServerLevel level = resolveLevel(ctx.server(), target.dimension());
            if (level == null || companion.serverLevel() != level) {
                return ActionTickResult.failed("wrong_dimension",
                        "Companion is not in grave dimension '" + target.dimension() + "'.", summary());
            }
            Vec3 center = Vec3.atCenterOf(target.pos());
            if (companion.position().distanceTo(center) > RECOVER_REACH) {
                if (!navigating) {
                    ctx.locomotion().setTarget(center, 3.0, false, true, true, null);
                    navigating = true;
                }
                LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
                if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                    navigating = false;
                } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                    navigating = false;
                    if (companion.position().distanceTo(center) > RECOVER_REACH) {
                        return ActionTickResult.failed("target_unreachable",
                                "Could not reach Corail Tombstone grave.", summary());
                    }
                }
                return ActionTickResult.running();
            }

            if (navigating) {
                ctx.locomotion().stop(companion);
                navigating = false;
            }
            BlockEntityPlayerGrave grave = findOwnedGraveNear(level, target.pos(), companion);
            if (grave == null) {
                return ActionTickResult.failed("grave_not_found",
                        "No owned Corail Tombstone grave block found at recorded coordinates.", summary());
            }
            grave.giveInventory(companion);
            DeathHandler.INSTANCE.removeGrave(companion, new Location(grave.getBlockPos(), level));
            return ActionTickResult.completed(Map.of(
                    "adapter_id", ADAPTER_ID,
                    "dimension", target.dimension(),
                    "position", Map.of("x", grave.getBlockPos().getX(), "y", grave.getBlockPos().getY(), "z", grave.getBlockPos().getZ())
            ));
        }

        @Override
        public Map<String, Object> summary() {
            return Map.of(
                    "adapter_id", ADAPTER_ID,
                    "dimension", target.dimension(),
                    "x", target.pos().getX(),
                    "y", target.pos().getY(),
                    "z", target.pos().getZ()
            );
        }
    }
}

package dev.aurelia.adapter.grave;

import de.maxhenkel.corpse.corelib.death.Death;
import de.maxhenkel.corpse.corelib.death.DeathManager;
import de.maxhenkel.corpse.entities.CorpseEntity;
import dev.aurelia.action.ActionRunner;
import dev.aurelia.action.CompanionAction;
import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.NonNullList;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Optional Corpse adapter loaded strictly when {@code ModList.get().isLoaded("corpse")}.
 * Locates Muse's {@link CorpseEntity} using {@link DeathManager} and {@link WorldMemoryStore}
 * death coordinates, navigates to it when needed, and restores items into her inventory and
 * integrated backpacks.
 */
public final class CorpseAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware {

    public static final String ADAPTER_ID = "corpse";
    public static final String TARGET_MOD_ID = "corpse";
    private static final double RECOVER_REACH = 6.0;
    private static final double SEARCH_RADIUS = 16.0;

    @Nullable
    private volatile WorldMemoryStore memoryStore;
    @Nullable
    private volatile UnifiedStorageService storageService;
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
        return List.of("grave_recovery", "corpse_transfer");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.memoryStore = context.worldMemoryStore();
        this.storageService = context.storageService();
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
            case "list_graves" -> listGraves(companion, server);
            case "recover_grave" -> recoverCorpse(companion, server, params);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult listGraves(SyntheticPlayer companion, MinecraftServer server) {
        List<Map<String, Object>> graves = new ArrayList<>();
        List<Death> deaths = DeathManager.getDeaths(server.overworld(), companion.getUUID());
        for (Death d : deaths) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("death_id", d.getId().toString());
            row.put("dimension", d.getDimension());
            row.put("x", d.getPosX());
            row.put("y", d.getPosY());
            row.put("z", d.getPosZ());
            row.put("experience", d.getExperience());
            row.put("item_count", countNonEmpty(d.getMainInventory()) + countNonEmpty(d.getArmorInventory())
                    + countNonEmpty(d.getOffHandInventory()) + countNonEmpty(d.getAdditionalItems()));
            row.put("source", "corpse_death_manager");
            graves.add(row);
        }
        Map<String, Object> listData = new LinkedHashMap<>();
        listData.put("graves", graves);
        boolean locked = GraveRecoveryGuard.deferRecovery(companion);
        listData.put("recovery_locked", locked);
        if (locked) {
            listData.put("recovery_locked_reason", "companion_dead");
            listData.put("recovery_locked_hint",
                    "Respawn first with POST /action/respawn; corpse recovery unlocks after companion_respawned.");
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, "list_graves",
                "Listed " + graves.size() + " Corpse death records.", listData);
    }

    private AdapterRegistry.CallResult recoverCorpse(
            SyntheticPlayer companion,
            MinecraftServer server,
            Map<String, Object> params
    ) {
        if (GraveRecoveryGuard.deferRecovery(companion)) {
            return GraveRecoveryGuard.deferredResult(ADAPTER_ID, "recover_grave");
        }
        boolean navigate = !Boolean.FALSE.equals(asBoolean(params.get("navigate")));

        // 1. Check for a nearby live CorpseEntity matching Muse's UUID
        CorpseEntity nearby = findNearestOwnedCorpse(companion.serverLevel(), companion.position(), SEARCH_RADIUS, companion);
        if (nearby != null && companion.position().distanceTo(nearby.position()) <= RECOVER_REACH) {
            int moved = transferCorpseItems(companion, nearby, this.storageService);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("status", "recovered");
            data.put("recovered_items", moved);
            data.put("corpse_empty", nearby.isEmpty());
            data.put("dimension", companion.serverLevel().dimension().location().toString());
            data.put("position", Map.of("x", round2(nearby.getX()), "y", round2(nearby.getY()), "z", round2(nearby.getZ())));
            return AdapterRegistry.CallResult.success(ADAPTER_ID, "recover_grave",
                    "Recovered " + moved + " items from corpse.", data);
        }

        // 2. Resolve target coordinates from live corpse, DeathManager, or WorldMemoryStore
        CorpseTarget target = resolveCorpseTarget(companion, server, nearby);
        if (target == null) {
            return AdapterRegistry.CallResult.failure("corpse_not_found",
                    "No Corpse entity or recorded death location found for companion.", ADAPTER_ID, "recover_grave");
        }

        ServerLevel targetLevel = resolveLevel(server, target.dimension());
        if (targetLevel == null) {
            return AdapterRegistry.CallResult.failure("dimension_not_found",
                    "Corpse dimension '" + target.dimension() + "' is not loaded.", ADAPTER_ID, "recover_grave");
        }

        if (navigate && companion.serverLevel() == targetLevel && actionRunner != null) {
            String actionId = actionRunner.allocateActionId();
            var started = actionRunner.start(new RecoverCorpseAction(actionId, target, this.storageService), companion);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("status", "navigating");
            data.put("action_id", started.actionId());
            data.put("dimension", target.dimension());
            data.put("position", Map.of("x", round2(target.pos().x), "y", round2(target.pos().y), "z", round2(target.pos().z)));
            return AdapterRegistry.CallResult.success(ADAPTER_ID, "recover_grave",
                    "Navigating to Corpse coordinates to recover items.", data);
        }

        return new AdapterRegistry.CallResult(false, "corpse_out_of_reach", ADAPTER_ID, "recover_grave",
                "Corpse is outside survival reach or in another dimension.",
                Map.of("dimension", target.dimension(), "position", Map.of("x", round2(target.pos().x), "y", round2(target.pos().y), "z", round2(target.pos().z))));
    }

    private CorpseTarget resolveCorpseTarget(SyntheticPlayer companion, MinecraftServer server, @Nullable CorpseEntity nearby) {
        if (nearby != null) {
            return new CorpseTarget(companion.serverLevel().dimension().location().toString(), nearby.position());
        }
        List<Death> deaths = DeathManager.getDeaths(server.overworld(), companion.getUUID());
        if (!deaths.isEmpty()) {
            Death latest = deaths.stream().max(Comparator.comparingLong(Death::getTimestamp)).orElse(deaths.get(0));
            return new CorpseTarget(latest.getDimension(), new Vec3(latest.getPosX(), latest.getPosY(), latest.getPosZ()));
        }
        WorldMemoryStore store = this.memoryStore;
        if (store != null) {
            Optional<WorldMemoryStore.DeathEntry> latest = store.latestDeath();
            if (latest.isPresent()) {
                WorldMemoryStore.DeathEntry entry = latest.get();
                return new CorpseTarget(entry.dimension(), new Vec3(entry.x(), entry.y(), entry.z()));
            }
        }
        return null;
    }

    private static int transferCorpseItems(
            SyntheticPlayer companion,
            CorpseEntity corpse,
            @Nullable UnifiedStorageService storageService
    ) {
        Death death = corpse.getDeath();
        if (death == null) {
            return 0;
        }
        Inventory inv = companion.getInventory();
        int moved = 0;

        // Armor slots first (0: feet, 1: legs, 2: chest, 3: head in Death.getArmorInventory)
        NonNullList<ItemStack> armor = death.getArmorInventory();
        EquipmentSlot[] slots = {EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD};
        for (int i = 0; i < Math.min(armor.size(), slots.length); i++) {
            ItemStack s = armor.get(i);
            if (s.isEmpty()) {
                continue;
            }
            if (companion.getItemBySlot(slots[i]).isEmpty()) {
                moved += s.getCount();
                companion.setItemSlot(slots[i], s.copy());
                armor.set(i, ItemStack.EMPTY);
            } else {
                int transferred = storeWithOverflow(companion, s, storageService);
                moved += transferred;
                armor.set(i, transferred >= s.getCount() ? ItemStack.EMPTY : s.copyWithCount(s.getCount() - transferred));
            }
        }

        // Offhand
        NonNullList<ItemStack> offhand = death.getOffHandInventory();
        for (int i = 0; i < offhand.size(); i++) {
            ItemStack s = offhand.get(i);
            if (s.isEmpty()) {
                continue;
            }
            if (companion.getOffhandItem().isEmpty()) {
                moved += s.getCount();
                companion.setItemSlot(EquipmentSlot.OFFHAND, s.copy());
                offhand.set(i, ItemStack.EMPTY);
            } else {
                int transferred = storeWithOverflow(companion, s, storageService);
                moved += transferred;
                offhand.set(i, transferred >= s.getCount() ? ItemStack.EMPTY : s.copyWithCount(s.getCount() - transferred));
            }
        }

        // Main inventory & additional items (e.g., Curios/modded slots saved by Corpse)
        moved += transferList(companion, death.getMainInventory(), storageService);
        moved += transferList(companion, death.getAdditionalItems(), storageService);

        inv.setChanged();
        if (corpse.isEmpty()) {
            corpse.discard();
        }
        return moved;
    }

    private static int transferList(
            SyntheticPlayer companion,
            NonNullList<ItemStack> list,
            @Nullable UnifiedStorageService storageService
    ) {
        int moved = 0;
        for (int i = 0; i < list.size(); i++) {
            ItemStack s = list.get(i);
            if (s.isEmpty()) {
                continue;
            }
            int originalCount = s.getCount();
            int transferred = storeWithOverflow(companion, s, storageService);
            moved += transferred;
            if (transferred >= originalCount) {
                list.set(i, ItemStack.EMPTY);
            } else {
                list.set(i, s.copyWithCount(originalCount - transferred));
            }
        }
        return moved;
    }

    private static int storeWithOverflow(
            SyntheticPlayer companion,
            ItemStack stack,
            @Nullable UnifiedStorageService storageService
    ) {
        ItemStack working = stack.copy();
        int initial = working.getCount();
        companion.getInventory().add(working);
        if (!working.isEmpty() && storageService != null) {
            working = storageService.insertIntoBackpacks(companion, working).remainder();
        }
        return initial - working.getCount();
    }

    @Nullable
    private static CorpseEntity findNearestOwnedCorpse(
            ServerLevel level,
            Vec3 center,
            double radius,
            SyntheticPlayer companion
    ) {
        AABB box = new AABB(center, center).inflate(radius);
        List<CorpseEntity> corpses = level.getEntitiesOfClass(CorpseEntity.class, box, c -> {
            Death d = c.getDeath();
            return d != null && companion.getUUID().equals(d.getPlayerUUID()) && !c.isRemoved();
        });
        corpses.sort(Comparator.comparingDouble(c -> c.position().distanceToSqr(center)));
        return corpses.isEmpty() ? null : corpses.get(0);
    }

    private static int countNonEmpty(NonNullList<ItemStack> list) {
        int count = 0;
        for (ItemStack s : list) {
            if (!s.isEmpty()) {
                count++;
            }
        }
        return count;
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

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record CorpseTarget(String dimension, Vec3 pos) {
    }

    private static final class RecoverCorpseAction implements CompanionAction {

        private final String id;
        private final CorpseTarget target;
        @Nullable
        private final UnifiedStorageService storageService;
        private boolean navigating = false;

        private RecoverCorpseAction(String id, CorpseTarget target, @Nullable UnifiedStorageService storageService) {
            this.id = id;
            this.target = target;
            this.storageService = storageService;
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
            return "recovering corpse";
        }

        @Override
        public ActionTickResult tick(ActionContext ctx) {
            SyntheticPlayer companion = ctx.companion();
            if (GraveRecoveryGuard.deferRecovery(companion)) {
                return ActionTickResult.failed("companion_dead",
                        "Companion died before recovering the corpse; call POST /action/respawn, then retry recover_grave.",
                        summary());
            }
            ServerLevel level = resolveLevel(ctx.server(), target.dimension());
            if (level == null || companion.serverLevel() != level) {
                return ActionTickResult.failed("wrong_dimension",
                        "Companion is not in corpse dimension '" + target.dimension() + "'.", summary());
            }
            if (companion.position().distanceTo(target.pos()) > RECOVER_REACH) {
                if (!navigating) {
                    ctx.locomotion().setTarget(target.pos(), 3.0, false, true, true, null);
                    navigating = true;
                }
                LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
                if (outcome.status() == LocomotionController.TickOutcome.Status.ARRIVED) {
                    navigating = false;
                } else if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                    navigating = false;
                    if (companion.position().distanceTo(target.pos()) > RECOVER_REACH) {
                        return ActionTickResult.failed("target_unreachable",
                                "Could not reach Corpse entity.", summary());
                    }
                }
                return ActionTickResult.running();
            }

            if (navigating) {
                ctx.locomotion().stop(companion);
                navigating = false;
            }
            CorpseEntity corpse = findNearestOwnedCorpse(level, companion.position(), SEARCH_RADIUS, companion);
            if (corpse == null) {
                return ActionTickResult.failed("corpse_not_found",
                        "No owned Corpse entity found near recorded coordinates.", summary());
            }
            int moved = transferCorpseItems(companion, corpse, storageService);
            return ActionTickResult.completed(Map.of(
                    "adapter_id", ADAPTER_ID,
                    "recovered_items", moved,
                    "corpse_empty", corpse.isEmpty(),
                    "dimension", target.dimension(),
                    "position", Map.of("x", round2(corpse.getX()), "y", round2(corpse.getY()), "z", round2(corpse.getZ()))
            ));
        }

        @Override
        public Map<String, Object> summary() {
            return Map.of(
                    "adapter_id", ADAPTER_ID,
                    "dimension", target.dimension(),
                    "x", round2(target.pos().x),
                    "y", round2(target.pos().y),
                    "z", round2(target.pos().z)
            );
        }
    }
}

package dev.aurelia.adapter.tech;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.TeleportProvider;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Optional Draconic Evolution adapter loaded strictly when
 * {@code ModList.get().isLoaded("draconicevolution")}. Registers both:
 * <ul>
 *   <li>{@link UpgradeUiProvider} (priority {@code 90}) for 2D modular armor/tool/capacitor grids
 *       validated by {@link TechAdapterSupport#validateGridPlacement}</li>
 *   <li>{@link TeleportProvider} (priority {@code 70}) for bound Advanced Dislocator teleportation</li>
 * </ul>
 */
public final class DraconicEvolutionAdapter
        implements MuseModAdapter, MuseModAdapter.ProviderAware, UpgradeUiProvider {

    public static final String ADAPTER_ID = "draconicevolution";
    public static final String TARGET_MOD_ID = "draconicevolution";
    public static final int UPGRADE_UI_PRIORITY = 90;
    public static final int TELEPORT_PRIORITY = 70;

    @Nullable
    private AdapterRegistry adapterRegistry;
    @Nullable
    private SafetyGuard safetyGuard;
    private BooleanSupplier requireEndgameConfirmSupplier = () -> true;

    private final DislocatorTeleportProvider teleportProvider = new DislocatorTeleportProvider();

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
        return List.of(
                "upgrade_ui_provider",
                "teleport_provider",
                "modular_grid",
                "dislocator_teleport"
        );
    }

    @Override
    public int priority() {
        return UPGRADE_UI_PRIORITY;
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        this.safetyGuard = context.safetyGuard();
        this.requireEndgameConfirmSupplier = context.requireConfirmationForEndgameUpgrades();
        context.upgradeUiRegistry().register(this);
        context.teleportRegistry().register(teleportProvider);
    }

    @Override
    public boolean supportsItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("draconicevolution:")
                && (id.contains("wyvern") || id.contains("draconic") || id.contains("chaotic"));
    }

    @Override
    public boolean supportsBlockEntity(BlockEntity blockEntity) {
        return false;
    }

    @Override
    public UpgradeUiSnapshot inspectUi(SyntheticPlayer player, UpgradeUiTarget target) {
        if (target.itemStack() == null || target.itemStack().isEmpty()) {
            return new UpgradeUiSnapshot(false, ADAPTER_ID, "Draconic Modular Grid", Map.of(),
                    "No Draconic Evolution item provided.");
        }
        return new UpgradeUiSnapshot(true, ADAPTER_ID, "Draconic Modular Grid",
                inspectGridStack(target.itemStack()), "Inspected Draconic modular item.");
    }

    @Override
    public UpgradeUiActionResult applyUiAction(
            SyntheticPlayer player,
            UpgradeUiTarget target,
            String action,
            Map<String, Object> params
    ) {
        AdapterRegistry.CallResult res = call(action, params, player, player.getServer());
        return new UpgradeUiActionResult(res.ok(), res.code(), res.message(), res.data());
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline", "Companion must be online.", ADAPTER_ID, action);
        }
        String norm = action.trim().toLowerCase(Locale.ROOT);
        String confirmationId = TechAdapterSupport.stringParam(params, "confirmation_id");

        return switch (norm) {
            case "inspect_grid" -> handleInspectGrid(params, companion, norm);
            case "install_module" -> handleInstallModule(params, companion, confirmationId, norm);
            case "remove_module" -> handleRemoveModule(params, companion, confirmationId, norm);
            case "configure_module" -> handleConfigureModule(params, companion, norm);
            case "list_dislocator_targets" -> {
                List<TeleportProvider.TeleportDestination> destinations = teleportProvider.listDestinations(companion);
                List<Map<String, Object>> rows = new ArrayList<>();
                for (TeleportProvider.TeleportDestination d : destinations) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", d.id());
                    row.put("name", d.name());
                    row.put("dimension", d.dimension());
                    row.put("x", d.x());
                    row.put("y", d.y());
                    row.put("z", d.z());
                    row.put("available", d.available());
                    row.put("reason", d.reason());
                    rows.add(row);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Found " + rows.size() + " Advanced Dislocator target(s).",
                        Map.of("targets", rows));
            }
            case "teleport_dislocator" -> {
                String dest = TechAdapterSupport.stringParam(params, "destination");
                Integer idx = TechAdapterSupport.optionalIntParam(params, "index");
                TeleportProvider.TeleportRequest req = new TeleportProvider.TeleportRequest(
                        idx != null ? String.valueOf(idx) : dest,
                        dest,
                        ADAPTER_ID,
                        null,
                        null,
                        confirmationId
                );
                TeleportProvider.TeleportResult res = teleportProvider.executeTeleport(companion, req);
                yield new AdapterRegistry.CallResult(res.ok(), res.code(), ADAPTER_ID, norm, res.message(), res.details());
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleInspectGrid(
            Map<String, Object> params,
            SyntheticPlayer companion,
            String action
    ) {
        ItemStack stack = resolveModularStack(params, companion);
        if (stack.isEmpty() || !supportsItem(stack)) {
            return AdapterRegistry.CallResult.failure("item_not_supported",
                    "No Draconic Evolution modular item found in target slot.", ADAPTER_ID, action);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                "Inspected Draconic modular grid.", inspectGridStack(stack));
    }

    private AdapterRegistry.CallResult handleInstallModule(
            Map<String, Object> params,
            SyntheticPlayer companion,
            @Nullable String confirmationId,
            String action
    ) {
        if (requireEndgameConfirmSupplier.getAsBoolean() && safetyGuard != null) {
            SafetyGuard.SafetyDecision gate = safetyGuard.evaluateRareItem(
                    "draconicevolution:module", "epic", confirmationId);
            if (!gate.allowed()) {
                return AdapterRegistry.CallResult.failure(gate.code(), gate.reason(), ADAPTER_ID, action);
            }
        }
        ItemStack target = resolveModularStack(params, companion);
        if (target.isEmpty() || !supportsItem(target)) {
            return AdapterRegistry.CallResult.failure("item_not_supported",
                    "Target slot does not contain a Draconic Evolution modular item.", ADAPTER_ID, action);
        }
        int gridX = TechAdapterSupport.intParam(params, "grid_x", -1);
        int gridY = TechAdapterSupport.intParam(params, "grid_y", -1);
        int modW = Math.max(1, TechAdapterSupport.intParam(params, "module_width", 1));
        int modH = Math.max(1, TechAdapterSupport.intParam(params, "module_height", 1));
        int modTier = TechAdapterSupport.intParam(params, "module_tier", 1);
        int hostTier = inferTier(BuiltInRegistries.ITEM.getKey(target.getItem()).toString());
        int gridSize = inferGridSize(hostTier);

        TechAdapterSupport.GridValidationResult validation = TechAdapterSupport.validateGridPlacement(
                gridSize, gridSize, hostTier, List.of(), gridX, gridY, modW, modH, modTier
        );
        if (!validation.valid()) {
            return AdapterRegistry.CallResult.failure(validation.code(), validation.message(), ADAPTER_ID, action);
        }
        return new AdapterRegistry.CallResult(false, "module_api_unavailable", ADAPTER_ID, action,
                "Grid placement validated, but Draconic Evolution module host API was unavailable for mutation.",
                Map.of("grid_x", gridX, "grid_y", gridY, "host_tier", hostTier, "grid_size", gridSize));
    }

    private AdapterRegistry.CallResult handleRemoveModule(
            Map<String, Object> params,
            SyntheticPlayer companion,
            @Nullable String confirmationId,
            String action
    ) {
        if (requireEndgameConfirmSupplier.getAsBoolean() && safetyGuard != null) {
            SafetyGuard.SafetyDecision gate = safetyGuard.evaluateRareItem(
                    "draconicevolution:module", "epic", confirmationId);
            if (!gate.allowed()) {
                return AdapterRegistry.CallResult.failure(gate.code(), gate.reason(), ADAPTER_ID, action);
            }
        }
        ItemStack target = resolveModularStack(params, companion);
        if (target.isEmpty() || !supportsItem(target)) {
            return AdapterRegistry.CallResult.failure("item_not_supported",
                    "Target slot does not contain a Draconic Evolution modular item.", ADAPTER_ID, action);
        }
        int gridX = TechAdapterSupport.intParam(params, "grid_x", -1);
        int gridY = TechAdapterSupport.intParam(params, "grid_y", -1);
        if (gridX < 0 || gridY < 0) {
            return AdapterRegistry.CallResult.failure("invalid_param",
                    "grid_x and grid_y must be non-negative integers.", ADAPTER_ID, action);
        }
        return new AdapterRegistry.CallResult(false, "module_api_unavailable", ADAPTER_ID, action,
                "Draconic Evolution module host API was unavailable to remove module at (" + gridX + "," + gridY + ").",
                Map.of("grid_x", gridX, "grid_y", gridY));
    }

    private AdapterRegistry.CallResult handleConfigureModule(
            Map<String, Object> params,
            SyntheticPlayer companion,
            String action
    ) {
        String property = TechAdapterSupport.stringParam(params, "property");
        if (property == null) {
            return AdapterRegistry.CallResult.failure("missing_param", "property is required.", ADAPTER_ID, action);
        }
        ItemStack target = resolveModularStack(params, companion);
        if (target.isEmpty() || !supportsItem(target)) {
            return AdapterRegistry.CallResult.failure("item_not_supported",
                    "Target slot does not contain a Draconic Evolution modular item.", ADAPTER_ID, action);
        }
        return new AdapterRegistry.CallResult(false, "module_api_unavailable", ADAPTER_ID, action,
                "Draconic Evolution module property API was unavailable for '" + property + "'.",
                Map.of("property", property));
    }

    private ItemStack resolveModularStack(Map<String, Object> params, SyntheticPlayer companion) {
        String slotName = TechAdapterSupport.stringParam(params, "slot");
        if (slotName == null) {
            slotName = TechAdapterSupport.stringParam(params, "target_slot");
        }
        if (slotName != null) {
            return switch (slotName.trim().toLowerCase(Locale.ROOT)) {
                case "head", "helmet" -> companion.getItemBySlot(EquipmentSlot.HEAD);
                case "chest", "chestplate" -> companion.getItemBySlot(EquipmentSlot.CHEST);
                case "legs", "leggings" -> companion.getItemBySlot(EquipmentSlot.LEGS);
                case "feet", "boots" -> companion.getItemBySlot(EquipmentSlot.FEET);
                case "offhand" -> companion.getOffhandItem();
                default -> companion.getMainHandItem();
            };
        }
        return companion.getMainHandItem();
    }

    private static Map<String, Object> inspectGridStack(ItemStack stack) {
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        int tier = inferTier(itemId);
        int gridSize = inferGridSize(tier);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("item_id", itemId);
        data.put("host_tier", tier);
        data.put("grid_width", gridSize);
        data.put("grid_height", gridSize);
        IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null) {
            data.put("energy_stored", energy.getEnergyStored());
            data.put("energy_capacity", energy.getMaxEnergyStored());
        }
        data.put("modules", List.of());
        return data;
    }

    private static int inferTier(String itemId) {
        if (itemId.contains("chaotic")) {
            return 3;
        }
        if (itemId.contains("draconic")) {
            return 2;
        }
        return 1;
    }

    private static int inferGridSize(int tier) {
        return switch (tier) {
            case 3 -> 10;
            case 2 -> 8;
            default -> 6;
        };
    }

    private ItemStack findAdvancedDislocator(SyntheticPlayer player) {
        if (isDislocator(player.getMainHandItem())) {
            return player.getMainHandItem();
        }
        if (isDislocator(player.getOffhandItem())) {
            return player.getOffhandItem();
        }
        for (ItemStack s : player.getInventory().items) {
            if (isDislocator(s)) {
                return s;
            }
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (curio.stack() != null && isDislocator(curio.stack())) {
                    return curio.stack();
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isDislocator(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("draconicevolution:") && id.contains("dislocator");
    }

    private final class DislocatorTeleportProvider implements TeleportProvider {

        @Override
        public String id() {
            return ADAPTER_ID;
        }

        @Override
        public int priority() {
            return TELEPORT_PRIORITY;
        }

        @Override
        public List<TeleportDestination> listDestinations(SyntheticPlayer player) {
            if (player == null) {
                return List.of();
            }
            ItemStack dislocator = findAdvancedDislocator(player);
            if (dislocator.isEmpty()) {
                return List.of();
            }
            List<TeleportDestination> result = new ArrayList<>();
            try {
                Method m = dislocator.getItem().getClass().getMethod("getTargets", ItemStack.class);
                Object targets = m.invoke(dislocator.getItem(), dislocator);
                if (targets instanceof List<?> list) {
                    for (int i = 0; i < list.size(); i++) {
                        Object t = list.get(i);
                        result.add(new TeleportDestination(
                                String.valueOf(i),
                                String.valueOf(t),
                                ADAPTER_ID,
                                null,
                                null,
                                null,
                                null,
                                0.0,
                                0.0,
                                true,
                                null,
                                Map.of("index", i)
                        ));
                    }
                }
            } catch (Throwable ignored) {
            }
            return List.copyOf(result);
        }

        @Override
        public TeleportCheck canTeleport(SyntheticPlayer player, TeleportRequest request) {
            if (player == null) {
                return TeleportCheck.denied("companion_offline", "Companion must be online.");
            }
            ItemStack dislocator = findAdvancedDislocator(player);
            if (dislocator.isEmpty()) {
                return TeleportCheck.denied("dislocator_missing", "No Advanced Dislocator carried or equipped.");
            }
            return TeleportCheck.ok();
        }

        @Override
        public TeleportResult executeTeleport(SyntheticPlayer player, TeleportRequest request) {
            TeleportCheck check = canTeleport(player, request);
            if (!check.allowed()) {
                return TeleportResult.failure(check.code(), check.message(), ADAPTER_ID, request.destinationId());
            }
            return TeleportResult.failure(
                    "teleport_api_unavailable",
                    "Draconic Evolution Advanced Dislocator teleport API did not execute the requested warp.",
                    ADAPTER_ID,
                    request.destinationId()
            );
        }
    }
}

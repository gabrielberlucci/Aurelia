package dev.aurelia.adapter.tech;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.flight.JetpackFlightSupport;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightProvider;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import dev.aurelia.storage.ContainerInspector;
import mekanism.api.RelativeSide;
import mekanism.api.Upgrade;
import mekanism.api.chemical.ChemicalStack;
import mekanism.api.chemical.IChemicalTank;
import mekanism.api.chemical.IMekanismChemicalHandler;
import mekanism.api.energy.IStrictEnergyHandler;
import mekanism.api.gear.IModule;
import mekanism.api.gear.IModuleContainer;
import mekanism.api.gear.IModuleHelper;
import mekanism.api.security.IBlockSecurityUtils;
import mekanism.api.security.SecurityMode;
import mekanism.common.lib.transmitter.TransmissionType;
import mekanism.common.tile.component.TileComponentConfig;
import mekanism.common.tile.component.TileComponentUpgrade;
import mekanism.common.tile.component.config.ConfigInfo;
import mekanism.common.tile.component.config.DataType;
import mekanism.common.tile.factory.TileEntityFactory;
import mekanism.common.tile.interfaces.IRedstoneControl;
import mekanism.common.tile.interfaces.ISideConfiguration;
import mekanism.common.tile.interfaces.IUpgradeTile;
import mekanism.common.util.UpgradeUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * Optional Mekanism 10.7 adapter loaded strictly when {@code ModList.get().isLoaded("mekanism")}.
 * Compiled against Mekanism ({@code compileOnly}) with zero runtime dependency when absent.
 * Registers both an {@link UpgradeUiProvider} (priority {@code 80}) for machine Side Config,
 * chemical/infusion telemetry, machine upgrades, and MekaSuit modules, and a
 * {@link FlightProvider} ({@code mekanism_jetpack}, priority {@code 78}) for Hydrogen Jetpacks
 * and MekaSuit Bodyarmor flight.
 */
public final class MekanismAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, UpgradeUiProvider {

    public static final String ADAPTER_ID = "mekanism";
    public static final String TARGET_MOD_ID = "mekanism";
    public static final int UPGRADE_UI_PRIORITY = 80;
    public static final String FLIGHT_PROVIDER_ID = "mekanism_jetpack";
    public static final int FLIGHT_PRIORITY = 78;

    private static final String MEKANISM_CAPABILITIES_CLASS = "mekanism.common.capabilities.Capabilities";
    private static final String MEKANISM_MAIN_CLASS = "mekanism.common.Mekanism";
    private static final String MEKANISM_KEY_SYNC_CLASS = "mekanism.common.base.KeySync";

    @Nullable
    private AdapterRegistry adapterRegistry;
    @Nullable
    private SafetyGuard safetyGuard;
    private DoubleSupplier landingReserveRatioSupplier = () -> 0.15;
    private BooleanSupplier requireEndgameConfirmSupplier = () -> true;

    private final MekanismFlightProvider flightProvider = new MekanismFlightProvider();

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
                "flight_provider",
                "side_config",
                "machine_modes",
                "machine_upgrades",
                "chemical_telemetry",
                "mekasuit_modules",
                "mekanism_jetpack"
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
        this.landingReserveRatioSupplier = context.jetpackLandingReserveRatio();
        this.requireEndgameConfirmSupplier = context.requireConfirmationForEndgameUpgrades();
        context.upgradeUiRegistry().register(this);
        context.flightHierarchy().register(flightProvider);
    }

    @Override
    public boolean supportsItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("mekanism:") && (id.contains("mekasuit") || id.contains("meka_tool"));
    }

    @Override
    public boolean supportsBlockEntity(BlockEntity blockEntity) {
        if (blockEntity == null) {
            return false;
        }
        return blockEntity.getClass().getName().startsWith("mekanism.");
    }

    @Override
    public UpgradeUiSnapshot inspectUi(SyntheticPlayer player, UpgradeUiTarget target) {
        if (target.blockEntity() != null) {
            BlockEntity be = target.blockEntity();
            ServerLevel level = be.getLevel() instanceof ServerLevel sl ? sl : (player != null ? player.serverLevel() : null);
            Map<String, Object> controls = inspectMachineBlockEntity(player, level, be.getBlockPos(), be);
            return new UpgradeUiSnapshot(true, ADAPTER_ID, "Mekanism Machine Configuration", controls,
                    "Inspected Mekanism machine block entity.");
        }
        if (target.itemStack() != null && !target.itemStack().isEmpty()) {
            Map<String, Object> controls = inspectMekaSuitStack(target.itemStack());
            return new UpgradeUiSnapshot(true, ADAPTER_ID, "Mekanism MekaSuit Modules", controls,
                    "Inspected MekaSuit/Meka-Tool modules.");
        }
        return new UpgradeUiSnapshot(false, ADAPTER_ID, "Mekanism", Map.of(), "No Mekanism target provided.");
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
            case "inspect_machine" -> handleInspectMachine(params, companion, server, confirmationId, norm);
            case "set_side_config" -> handleSetSideConfig(params, companion, server, confirmationId, norm);
            case "set_machine_mode" -> handleSetMachineMode(params, companion, server, confirmationId, norm);
            case "install_upgrade" -> handleInstallUpgrade(params, companion, server, confirmationId, norm);
            case "remove_upgrade" -> handleRemoveUpgrade(params, companion, server, confirmationId, norm);
            case "inspect_mekasuit" -> handleInspectMekaSuit(params, companion, norm);
            case "configure_mekasuit_module" -> handleConfigureModule(params, companion, confirmationId, norm);
            case "install_module" -> handleModuleMutation(params, companion, server, confirmationId, norm, true);
            case "remove_module" -> handleModuleMutation(params, companion, server, confirmationId, norm, false);
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private AdapterRegistry.CallResult handleInspectMachine(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action
    ) {
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId, false, false);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        Map<String, Object> data = inspectMachineBlockEntity(companion, target.level, target.pos, target.blockEntity);
        data.put("dimension", target.dimension);
        data.put("x", target.pos.getX());
        data.put("y", target.pos.getY());
        data.put("z", target.pos.getZ());
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Inspected Mekanism machine.", data);
    }

    private AdapterRegistry.CallResult handleSetSideConfig(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action
    ) {
        Optional<String> transmission = TechAdapterSupport.normalizeTransmission(TechAdapterSupport.stringParam(params, "transmission"));
        Optional<String> side = TechAdapterSupport.normalizeRelativeSide(TechAdapterSupport.stringParam(params, "side"));
        Optional<String> mode = TechAdapterSupport.normalizeSideMode(TechAdapterSupport.stringParam(params, "mode"));
        if (transmission.isEmpty() || side.isEmpty() || mode.isEmpty()) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Valid transmission, side, and mode parameters are required.",
                    ADAPTER_ID,
                    action
            );
        }
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId, true, true);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        if (!(target.blockEntity instanceof ISideConfiguration sideCfg)) {
            return AdapterRegistry.CallResult.failure(
                    "config_unavailable",
                    "Target Mekanism block entity does not support Side Config.",
                    ADAPTER_ID,
                    action
            );
        }
        TileComponentConfig config = sideCfg.getConfig();
        TransmissionType tt = toTransmissionType(transmission.get());
        RelativeSide relSide = toRelativeSide(side.get());
        DataType dataType = toDataType(mode.get());
        if (config == null || tt == null || relSide == null || dataType == null) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Could not map transmission/side/mode to Mekanism enums.",
                    ADAPTER_ID,
                    action
            );
        }
        ConfigInfo info = config.getConfig(tt);
        if (info == null) {
            return AdapterRegistry.CallResult.failure(
                    "config_unavailable",
                    "Target machine does not support Side Config for transmission '" + transmission.get() + "'.",
                    ADAPTER_ID,
                    action
            );
        }
        if (!info.supports(dataType)) {
            List<String> supported = new ArrayList<>();
            for (DataType dt : info.getSupportedDataTypes()) {
                supported.add(dt.name().toLowerCase(Locale.ROOT));
            }
            Map<String, Object> errData = new LinkedHashMap<>();
            errData.put("transmission", transmission.get());
            errData.put("side", side.get());
            errData.put("requested_mode", mode.get());
            errData.put("supported_modes", supported);
            return new AdapterRegistry.CallResult(
                    false,
                    "unsupported_side_mode",
                    ADAPTER_ID,
                    action,
                    "Mode '" + mode.get() + "' is not supported for " + transmission.get() + " on this machine.",
                    errData
            );
        }

        Boolean autoEject = TechAdapterSupport.optionalBooleanParam(params, "auto_eject");
        info.setDataType(dataType, relSide);
        config.sideChanged(tt, relSide);
        if (autoEject != null && info.canEject()) {
            info.setEjecting(autoEject);
        }
        syncBlockEntity(target.level, target.pos, target.blockEntity);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applied", true);
        data.put("dimension", target.dimension);
        data.put("x", target.pos.getX());
        data.put("y", target.pos.getY());
        data.put("z", target.pos.getZ());
        data.put("transmission", tt.name().toLowerCase(Locale.ROOT));
        data.put("side", relSide.name().toLowerCase(Locale.ROOT));
        data.put("mode", info.getDataType(relSide).name().toLowerCase(Locale.ROOT));
        data.put("auto_eject", info.isEjecting());
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Updated Mekanism side config.", data);
    }

    private AdapterRegistry.CallResult handleSetMachineMode(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action
    ) {
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId, true, true);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        String rawRedstone = TechAdapterSupport.stringParam(params, "redstone_mode");
        Optional<String> redstone = rawRedstone != null ? TechAdapterSupport.normalizeRedstoneMode(rawRedstone) : Optional.empty();
        if (rawRedstone != null && redstone.isEmpty()) {
            return AdapterRegistry.CallResult.failure("invalid_param", "Invalid redstone_mode: " + rawRedstone, ADAPTER_ID, action);
        }
        Boolean autoSort = TechAdapterSupport.optionalBooleanParam(params, "auto_sort");
        String rawDumpMode = TechAdapterSupport.stringParam(params, "dump_mode");
        Optional<String> dumpMode = rawDumpMode != null ? TechAdapterSupport.normalizeDumpMode(rawDumpMode) : Optional.empty();
        if (rawDumpMode != null && dumpMode.isEmpty()) {
            return AdapterRegistry.CallResult.failure("invalid_param", "Invalid dump_mode: " + rawDumpMode, ADAPTER_ID, action);
        }
        Boolean dumpChemicalBool = TechAdapterSupport.optionalBooleanParam(params, "dump_chemical");
        String dumpChemicalStr = TechAdapterSupport.stringParam(params, "dump_chemical");
        boolean wantsDump = Boolean.TRUE.equals(dumpChemicalBool)
                || "all".equalsIgnoreCase(dumpChemicalStr)
                || (dumpMode.isPresent() && ("dump".equals(dumpMode.get()) || "all".equals(dumpMode.get())));

        List<String> appliedChanges = new ArrayList<>();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dimension", target.dimension);
        data.put("x", target.pos.getX());
        data.put("y", target.pos.getY());
        data.put("z", target.pos.getZ());

        if (redstone.isPresent() && target.blockEntity instanceof IRedstoneControl rc) {
            IRedstoneControl.RedstoneControl rcMode = toRedstoneControl(redstone.get());
            if (rcMode != null && rc.supportsMode(rcMode)) {
                rc.setControlType(rcMode);
                data.put("redstone_mode", rc.getControlType().name().toLowerCase(Locale.ROOT));
                appliedChanges.add("redstone_mode");
            }
        }

        if (autoSort != null && target.blockEntity instanceof TileEntityFactory<?> factory) {
            if (factory.isSorting() != autoSort) {
                factory.toggleSorting();
            }
            data.put("auto_sort", factory.isSorting());
            appliedChanges.add("auto_sort");
        }

        if (wantsDump && target.blockEntity instanceof IMekanismChemicalHandler chemHandler) {
            List<IChemicalTank> tanks = chemHandler.getChemicalTanks(null);
            if (tanks != null && !tanks.isEmpty()) {
                String tankParamStr = TechAdapterSupport.stringParam(params, "tank");
                Integer tankIndex = TechAdapterSupport.optionalIntParam(params, "tank");
                boolean dumpAll = "all".equalsIgnoreCase(tankParamStr)
                        || "all".equalsIgnoreCase(dumpChemicalStr)
                        || (dumpMode.isPresent() && "all".equals(dumpMode.get()));

                List<Map<String, Object>> dumped = new ArrayList<>();
                if (dumpAll) {
                    for (int i = 0; i < tanks.size(); i++) {
                        dumped.add(dumpTank(i, tanks.get(i)));
                    }
                } else {
                    int idx = tankIndex != null ? tankIndex : 0;
                    if (idx < 0 || idx >= tanks.size()) {
                        return AdapterRegistry.CallResult.failure(
                                "invalid_param",
                                "Chemical tank index " + idx + " out of range (0.." + (tanks.size() - 1) + ").",
                                ADAPTER_ID,
                                action
                        );
                    }
                    dumped.add(dumpTank(idx, tanks.get(idx)));
                }
                data.put("dumped_tanks", dumped);
                appliedChanges.add("dump_chemical");
            }
        }

        if (appliedChanges.isEmpty()) {
            return new AdapterRegistry.CallResult(
                    false,
                    "mode_unavailable",
                    ADAPTER_ID,
                    action,
                    "No requested machine mode mutation was supported or applied on this Mekanism block.",
                    data
            );
        }

        syncBlockEntity(target.level, target.pos, target.blockEntity);
        data.put("applied_changes", appliedChanges);
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Updated Mekanism machine mode.", data);
    }

    private AdapterRegistry.CallResult handleInstallUpgrade(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action
    ) {
        Optional<String> normUpgrade = TechAdapterSupport.normalizeMekanismUpgrade(TechAdapterSupport.stringParam(params, "upgrade"));
        if (normUpgrade.isEmpty()) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Valid 'upgrade' parameter is required (speed, energy, muffling, filter, gas, anchor, stone_generator).",
                    ADAPTER_ID,
                    action
            );
        }
        int requestedCount = Math.max(1, TechAdapterSupport.intParam(params, "count", 1));
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId, true, true);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        if (!(target.blockEntity instanceof IUpgradeTile upgradeTile) || !upgradeTile.supportsUpgrades()) {
            return AdapterRegistry.CallResult.failure(
                    "upgrades_unsupported",
                    "Target Mekanism block does not support machine upgrades.",
                    ADAPTER_ID,
                    action
            );
        }
        Upgrade mekUpgrade = toMekanismUpgrade(normUpgrade.get());
        TileComponentUpgrade component = upgradeTile.getComponent();
        if (mekUpgrade == null || component == null || !component.supports(mekUpgrade)) {
            return AdapterRegistry.CallResult.failure(
                    "upgrade_not_supported",
                    "Machine does not support '" + normUpgrade.get() + "' upgrades.",
                    ADAPTER_ID,
                    action
            );
        }

        Item upgradeItem = UpgradeUtils.getItem(mekUpgrade).value();
        String upgradeItemId = BuiltInRegistries.ITEM.getKey(upgradeItem).toString();
        if (safetyGuard != null) {
            SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(upgradeItemId, null, confirmationId);
            if (!rare.allowed()) {
                return AdapterRegistry.CallResult.failure(rare.code(), rare.reason(), ADAPTER_ID, action);
            }
        }

        int installedBefore = component.getUpgrades(mekUpgrade);
        int maxCount = mekUpgrade.getMax();
        int available = countInventoryItem(companion, upgradeItem);
        int toInstall = TechAdapterSupport.computeInstallCount(requestedCount, installedBefore, maxCount, available);
        if (toInstall <= 0) {
            String code = installedBefore >= maxCount ? "already_max_upgrades" : "upgrade_item_not_found";
            String msg = installedBefore >= maxCount
                    ? "Machine already has maximum '" + normUpgrade.get() + "' upgrades (" + installedBefore + "/" + maxCount + ")."
                    : "No '" + upgradeItemId + "' found in companion inventory.";
            return AdapterRegistry.CallResult.failure(code, msg, ADAPTER_ID, action);
        }

        int actuallyAdded = component.addUpgrades(mekUpgrade, toInstall);
        if (actuallyAdded <= 0) {
            return AdapterRegistry.CallResult.failure(
                    "install_failed",
                    "Machine rejected installing '" + normUpgrade.get() + "' upgrade.",
                    ADAPTER_ID,
                    action
            );
        }
        consumeInventoryItem(companion, upgradeItem, actuallyAdded);
        syncBlockEntity(target.level, target.pos, target.blockEntity);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dimension", target.dimension);
        data.put("x", target.pos.getX());
        data.put("y", target.pos.getY());
        data.put("z", target.pos.getZ());
        data.put("upgrade", normUpgrade.get());
        data.put("item_id", upgradeItemId);
        data.put("installed_delta", actuallyAdded);
        data.put("installed_count", component.getUpgrades(mekUpgrade));
        data.put("max_count", maxCount);
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID,
                action,
                "Installed " + actuallyAdded + "x " + normUpgrade.get() + " upgrade(s).",
                data
        );
    }

    private AdapterRegistry.CallResult handleRemoveUpgrade(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action
    ) {
        Optional<String> normUpgrade = TechAdapterSupport.normalizeMekanismUpgrade(TechAdapterSupport.stringParam(params, "upgrade"));
        if (normUpgrade.isEmpty()) {
            return AdapterRegistry.CallResult.failure(
                    "invalid_param",
                    "Valid 'upgrade' parameter is required (speed, energy, muffling, filter, gas, anchor, stone_generator).",
                    ADAPTER_ID,
                    action
            );
        }
        int requestedCount = Math.max(1, TechAdapterSupport.intParam(params, "count", 1));
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId, true, true);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        if (!(target.blockEntity instanceof IUpgradeTile upgradeTile) || !upgradeTile.supportsUpgrades()) {
            return AdapterRegistry.CallResult.failure(
                    "upgrades_unsupported",
                    "Target Mekanism block does not support machine upgrades.",
                    ADAPTER_ID,
                    action
            );
        }
        Upgrade mekUpgrade = toMekanismUpgrade(normUpgrade.get());
        TileComponentUpgrade component = upgradeTile.getComponent();
        if (mekUpgrade == null || component == null || !component.supports(mekUpgrade)) {
            return AdapterRegistry.CallResult.failure(
                    "upgrade_not_supported",
                    "Machine does not support '" + normUpgrade.get() + "' upgrades.",
                    ADAPTER_ID,
                    action
            );
        }

        int installedBefore = component.getUpgrades(mekUpgrade);
        int toRemove = TechAdapterSupport.computeRemoveCount(requestedCount, installedBefore);
        if (toRemove <= 0) {
            return AdapterRegistry.CallResult.failure(
                    "no_upgrades_installed",
                    "Machine has no '" + normUpgrade.get() + "' upgrades installed.",
                    ADAPTER_ID,
                    action
            );
        }

        for (int i = 0; i < toRemove; i++) {
            component.removeUpgrade(mekUpgrade, false);
        }
        int installedAfter = component.getUpgrades(mekUpgrade);
        int actualRemoved = Math.max(0, installedBefore - installedAfter);
        int droppedOverflow = 0;
        if (actualRemoved > 0) {
            ItemStack returned = UpgradeUtils.getStack(mekUpgrade, actualRemoved);
            if (!companion.getInventory().add(returned) && !returned.isEmpty()) {
                droppedOverflow = returned.getCount();
                companion.drop(returned, false);
            }
        }
        syncBlockEntity(target.level, target.pos, target.blockEntity);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dimension", target.dimension);
        data.put("x", target.pos.getX());
        data.put("y", target.pos.getY());
        data.put("z", target.pos.getZ());
        data.put("upgrade", normUpgrade.get());
        data.put("removed_count", actualRemoved);
        data.put("installed_count", installedAfter);
        data.put("max_count", mekUpgrade.getMax());
        if (droppedOverflow > 0) {
            data.put("dropped_overflow_count", droppedOverflow);
        }
        return AdapterRegistry.CallResult.success(
                ADAPTER_ID,
                action,
                "Removed " + actualRemoved + "x " + normUpgrade.get() + " upgrade(s).",
                data
        );
    }

    private AdapterRegistry.CallResult handleInspectMekaSuit(
            Map<String, Object> params,
            SyntheticPlayer companion,
            String action
    ) {
        String slotFilter = TechAdapterSupport.stringParam(params, "slot");
        List<Map<String, Object>> pieces = new ArrayList<>();
        for (EquipmentSlot slot : new EquipmentSlot[]{
                EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.MAINHAND}) {
            if (slotFilter != null && !slot.getName().equalsIgnoreCase(slotFilter)) {
                continue;
            }
            ItemStack stack = companion.getItemBySlot(slot);
            if (!supportsItem(stack)) {
                continue;
            }
            Map<String, Object> info = inspectMekaSuitStack(stack);
            info.put("slot", slot.getName());
            pieces.add(info);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                "Inspected " + pieces.size() + " MekaSuit/Meka-Tool item(s).",
                Map.of("items", pieces));
    }

    private AdapterRegistry.CallResult handleConfigureModule(
            Map<String, Object> params,
            SyntheticPlayer companion,
            @Nullable String confirmationId,
            String action
    ) {
        String moduleId = TechAdapterSupport.stringParam(params, "module_id");
        if (moduleId == null) {
            return AdapterRegistry.CallResult.failure("missing_param", "module_id is required.", ADAPTER_ID, action);
        }
        EquipmentSlot slot = parseEquipmentSlot(TechAdapterSupport.stringParam(params, "slot"));
        ItemStack stack = companion.getItemBySlot(slot);
        if (!supportsItem(stack)) {
            return AdapterRegistry.CallResult.failure("item_not_supported",
                    "No MekaSuit/Meka-Tool equipped in slot '" + slot.getName() + "'.", ADAPTER_ID, action);
        }
        Boolean enabled = TechAdapterSupport.optionalBooleanParam(params, "enabled");
        if (enabled == null) {
            return AdapterRegistry.CallResult.failure(
                    "module_api_unavailable",
                    "Only boolean 'enabled' toggling is supported for MekaSuit modules via server API.",
                    ADAPTER_ID,
                    action
            );
        }
        try {
            IModuleContainer container = IModuleHelper.INSTANCE.getModuleContainer(stack);
            if (container != null) {
                Collection<? extends IModule<?>> modules = IModuleHelper.INSTANCE.getAllModules(stack);
                String normTarget = moduleId.trim().toLowerCase(Locale.ROOT);
                for (IModule<?> mod : modules) {
                    String modKey = mod.getDataHolder().getRegisteredName().toLowerCase(Locale.ROOT);
                    if (modKey.equals(normTarget) || modKey.endsWith(":" + normTarget)) {
                        if (mod.isEnabled() != enabled) {
                            mod.toggleEnabled(container, stack, companion, null);
                        }
                        Map<String, Object> data = new LinkedHashMap<>();
                        data.put("slot", slot.getName());
                        data.put("module_id", modKey);
                        data.put("enabled", mod.isEnabled());
                        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Configured MekaSuit module.", data);
                    }
                }
            }
        } catch (Throwable ignored) {
            // Fall through to honest module_api_unavailable failure
        }
        return AdapterRegistry.CallResult.failure(
                "module_api_unavailable",
                "Module '" + moduleId + "' was not found or could not be toggled on '" + slot.getName() + "'.",
                ADAPTER_ID,
                action
        );
    }

    private AdapterRegistry.CallResult handleModuleMutation(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action,
            boolean install
    ) {
        String moduleId = TechAdapterSupport.stringParam(params, "module_id");
        if (moduleId == null) {
            return AdapterRegistry.CallResult.failure("missing_param", "module_id is required.", ADAPTER_ID, action);
        }
        if (requireEndgameConfirmSupplier.getAsBoolean() && safetyGuard != null) {
            SafetyGuard.SafetyDecision gate = safetyGuard.evaluateRareItem(moduleId, "epic", confirmationId);
            if (!gate.allowed()) {
                return AdapterRegistry.CallResult.failure(gate.code(), gate.reason(), ADAPTER_ID, action);
            }
        }
        if (params.containsKey("x") && params.containsKey("y") && params.containsKey("z")) {
            BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId, true, true);
            if (target.error != null) {
                return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
            }
        }
        EquipmentSlot slot = parseEquipmentSlot(TechAdapterSupport.stringParam(params, "slot"));
        ItemStack stack = companion.getItemBySlot(slot);
        if (!supportsItem(stack)) {
            return AdapterRegistry.CallResult.failure("item_not_supported",
                    "No MekaSuit/Meka-Tool equipped in slot '" + slot.getName() + "'.", ADAPTER_ID, action);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("slot", slot.getName());
        data.put("module_id", moduleId);
        data.put("operation", install ? "install" : "remove");
        return new AdapterRegistry.CallResult(false, "module_api_unavailable", ADAPTER_ID, action,
                "Mekanism Modification Station API did not complete module " + (install ? "install." : "removal."), data);
    }

    private BlockTarget resolveBlockTarget(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            boolean requireReach,
            boolean requireSecurityAccess
    ) {
        Integer x = TechAdapterSupport.optionalIntParam(params, "x");
        Integer y = TechAdapterSupport.optionalIntParam(params, "y");
        Integer z = TechAdapterSupport.optionalIntParam(params, "z");
        if (x == null || y == null || z == null) {
            return BlockTarget.error("missing_param", "x, y, and z block coordinates are required.");
        }
        String dimStr = TechAdapterSupport.stringParam(params, "dimension");
        ServerLevel level = companion.serverLevel();
        if (dimStr != null) {
            ResourceLocation loc = ResourceLocation.tryParse(dimStr);
            if (loc != null) {
                ServerLevel found = server.getLevel(ResourceKey.create(Registries.DIMENSION, loc));
                if (found != null) {
                    level = found;
                }
            }
        }
        BlockPos pos = new BlockPos(x, y, z);
        String dim = level.dimension().location().toString();
        if (!level.isLoaded(pos)) {
            return BlockTarget.error("chunk_not_loaded", "Block at (" + x + ", " + y + ", " + z + ") is not loaded.");
        }
        if (requireReach) {
            String companionDim = companion.serverLevel().dimension().location().toString();
            if (!dim.equals(companionDim)) {
                return BlockTarget.error("wrong_dimension", "Companion is in " + companionDim + " but target is in " + dim + ".");
            }
            double dist = companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
            if (dist > ContainerInspector.SURVIVAL_REACH) {
                return BlockTarget.error("out_of_reach",
                        "Mekanism machine is " + (Math.round(dist * 100.0) / 100.0)
                                + " blocks away (survival reach is " + ContainerInspector.SURVIVAL_REACH + ").");
            }
        }
        if (safetyGuard != null) {
            String blockId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toString();
            SafetyGuard.SafetyDecision check = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.INTERACT, dim, x, y, z, blockId, level.getBlockEntity(pos) != null, confirmationId);
            if (!check.allowed()) {
                return BlockTarget.error(check.code(), check.reason());
            }
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !supportsBlockEntity(be)) {
            return BlockTarget.error("not_mekanism_block", "No Mekanism machine block entity at (" + x + ", " + y + ", " + z + ").");
        }
        if (requireSecurityAccess) {
            try {
                if (!IBlockSecurityUtils.INSTANCE.canAccess(companion, level, pos, be)) {
                    SecurityMode mode = IBlockSecurityUtils.INSTANCE.getSecurityMode(level, pos, be);
                    return BlockTarget.error("access_denied_security",
                            "Mekanism machine is locked by security (" + mode.name().toLowerCase(Locale.ROOT) + ").");
                }
            } catch (Throwable ignored) {
                // Keep resilient if block entity doesn't participate in security
            }
        }
        return new BlockTarget(dim, level, pos, be, null, null);
    }

    private static Map<String, Object> inspectMachineBlockEntity(
            @Nullable SyntheticPlayer player,
            @Nullable ServerLevel level,
            BlockPos pos,
            BlockEntity be
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("block_entity_class", be.getClass().getSimpleName());
        data.put("block_id", BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()).toString());
        data.put("side_config_capable", be instanceof ISideConfiguration);

        if (be instanceof ISideConfiguration sideCfg && sideCfg.getConfig() != null) {
            TileComponentConfig config = sideCfg.getConfig();
            Map<String, Object> sideConfigMap = new LinkedHashMap<>();
            for (TransmissionType tt : config.getTransmissions()) {
                ConfigInfo info = config.getConfig(tt);
                if (info == null) {
                    continue;
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("auto_eject", info.isEjecting());
                entry.put("can_eject", info.canEject());
                Map<String, String> sides = new LinkedHashMap<>();
                for (RelativeSide rs : RelativeSide.values()) {
                    DataType dt = info.getDataType(rs);
                    if (dt != null) {
                        sides.put(rs.name().toLowerCase(Locale.ROOT), dt.name().toLowerCase(Locale.ROOT));
                    }
                }
                entry.put("sides", sides);
                List<String> supported = new ArrayList<>();
                for (DataType dt : info.getSupportedDataTypes()) {
                    supported.add(dt.name().toLowerCase(Locale.ROOT));
                }
                entry.put("supported_modes", supported);
                sideConfigMap.put(tt.name().toLowerCase(Locale.ROOT), entry);
            }
            data.put("side_config", sideConfigMap);
        }

        if (be instanceof IRedstoneControl rc) {
            data.put("redstone_mode", rc.getControlType().name().toLowerCase(Locale.ROOT));
        }

        if (be instanceof TileEntityFactory<?> factory) {
            data.put("auto_sort", factory.isSorting());
        }

        if (be instanceof IMekanismChemicalHandler chemHandler) {
            List<IChemicalTank> tanks = chemHandler.getChemicalTanks(null);
            List<Map<String, Object>> tankList = new ArrayList<>(tanks.size());
            for (int i = 0; i < tanks.size(); i++) {
                IChemicalTank tank = tanks.get(i);
                ChemicalStack stack = tank.getStack();
                Map<String, Object> tMap = new LinkedHashMap<>();
                tMap.put("tank", i);
                tMap.put("chemical_id", stack.isEmpty() ? "mekanism:empty" : stack.getChemicalHolder().getRegisteredName());
                tMap.put("amount_mb", stack.getAmount());
                tMap.put("capacity_mb", tank.getCapacity());
                tankList.add(tMap);
            }
            data.put("chemical_tanks", tankList);
        }

        Map<String, Object> energyMap = readMachineEnergy(level, pos, be);
        if (energyMap != null) {
            data.put("energy", energyMap);
        }

        if (be instanceof IUpgradeTile upgradeTile && upgradeTile.supportsUpgrades() && upgradeTile.getComponent() != null) {
            TileComponentUpgrade comp = upgradeTile.getComponent();
            List<String> supported = new ArrayList<>();
            Map<String, Integer> installed = new LinkedHashMap<>();
            Map<String, Integer> max = new LinkedHashMap<>();
            for (Upgrade u : comp.getSupportedTypes()) {
                String name = fromMekanismUpgrade(u);
                supported.add(name);
                installed.put(name, comp.getUpgrades(u));
                max.put(name, u.getMax());
            }
            Map<String, Object> upgradesMap = new LinkedHashMap<>();
            upgradesMap.put("supported", supported);
            upgradesMap.put("installed", installed);
            upgradesMap.put("max", max);
            data.put("upgrades", upgradesMap);
        }

        if (level != null) {
            try {
                SecurityMode secMode = IBlockSecurityUtils.INSTANCE.getSecurityMode(level, pos, be);
                UUID owner = IBlockSecurityUtils.INSTANCE.getOwnerUUID(level, pos, be);
                boolean accessible = player == null || IBlockSecurityUtils.INSTANCE.canAccess(player, level, pos, be);
                Map<String, Object> secMap = new LinkedHashMap<>();
                secMap.put("mode", secMode.name().toLowerCase(Locale.ROOT));
                secMap.put("owner_uuid", owner != null ? owner.toString() : null);
                secMap.put("accessible", accessible);
                data.put("security", secMap);
            } catch (Throwable ignored) {
                // Optional security metadata
            }
        }

        return data;
    }

    @Nullable
    private static Map<String, Object> readMachineEnergy(@Nullable ServerLevel level, BlockPos pos, BlockEntity be) {
        if (level != null) {
            try {
                IEnergyStorage fe = level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, null);
                if (fe != null) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("stored", fe.getEnergyStored());
                    map.put("capacity", fe.getMaxEnergyStored());
                    map.put("unit", "FE");
                    return map;
                }
            } catch (Throwable ignored) {
                // Fall back to strict energy handler
            }
        }
        if (be instanceof IStrictEnergyHandler strict && strict.getEnergyContainerCount() > 0) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("stored", strict.getEnergy(0));
            map.put("capacity", strict.getMaxEnergy(0));
            map.put("unit", "J");
            return map;
        }
        return null;
    }

    private static Map<String, Object> dumpTank(int index, IChemicalTank tank) {
        ChemicalStack before = tank.getStack();
        String prevId = before.isEmpty() ? "mekanism:empty" : before.getChemicalHolder().getRegisteredName();
        long prevAmount = before.getAmount();
        tank.setEmpty();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("tank", index);
        entry.put("previous_chemical_id", prevId);
        entry.put("previous_amount_mb", prevAmount);
        entry.put("emptied", true);
        return entry;
    }

    private static void syncBlockEntity(ServerLevel level, BlockPos pos, BlockEntity be) {
        be.setChanged();
        BlockState state = level.getBlockState(pos);
        level.sendBlockUpdated(pos, state, state, 3);
    }

    private static int countInventoryItem(SyntheticPlayer companion, Item targetItem) {
        int total = 0;
        for (int i = 0; i < companion.getInventory().items.size(); i++) {
            ItemStack s = companion.getInventory().items.get(i);
            if (!s.isEmpty() && s.is(targetItem)) {
                total += s.getCount();
            }
        }
        return total;
    }

    private static void consumeInventoryItem(SyntheticPlayer companion, Item targetItem, int count) {
        int remaining = count;
        for (int i = 0; i < companion.getInventory().items.size() && remaining > 0; i++) {
            ItemStack s = companion.getInventory().items.get(i);
            if (!s.isEmpty() && s.is(targetItem)) {
                int take = Math.min(remaining, s.getCount());
                s.shrink(take);
                if (s.isEmpty()) {
                    companion.getInventory().items.set(i, ItemStack.EMPTY);
                }
                remaining -= take;
            }
        }
    }

    @Nullable
    private static TransmissionType toTransmissionType(String normalized) {
        return switch (normalized) {
            case "item" -> TransmissionType.ITEM;
            case "fluid" -> TransmissionType.FLUID;
            case "chemical", "pigment", "slurry" -> TransmissionType.CHEMICAL;
            case "energy" -> TransmissionType.ENERGY;
            case "heat" -> TransmissionType.HEAT;
            default -> null;
        };
    }

    @Nullable
    private static RelativeSide toRelativeSide(String normalized) {
        return switch (normalized) {
            case "front" -> RelativeSide.FRONT;
            case "back" -> RelativeSide.BACK;
            case "left" -> RelativeSide.LEFT;
            case "right" -> RelativeSide.RIGHT;
            case "top" -> RelativeSide.TOP;
            case "bottom" -> RelativeSide.BOTTOM;
            default -> null;
        };
    }

    @Nullable
    private static DataType toDataType(String normalized) {
        return switch (normalized) {
            case "none" -> DataType.NONE;
            case "input" -> DataType.INPUT;
            case "input_1" -> DataType.INPUT_1;
            case "input_2" -> DataType.INPUT_2;
            case "output" -> DataType.OUTPUT;
            case "output_1" -> DataType.OUTPUT_1;
            case "output_2" -> DataType.OUTPUT_2;
            case "input_output" -> DataType.INPUT_OUTPUT;
            case "energy" -> DataType.ENERGY;
            case "extra" -> DataType.EXTRA;
            default -> null;
        };
    }

    @Nullable
    private static IRedstoneControl.RedstoneControl toRedstoneControl(String normalized) {
        return switch (normalized) {
            case "disabled" -> IRedstoneControl.RedstoneControl.DISABLED;
            case "high" -> IRedstoneControl.RedstoneControl.HIGH;
            case "low" -> IRedstoneControl.RedstoneControl.LOW;
            case "pulse" -> IRedstoneControl.RedstoneControl.PULSE;
            default -> null;
        };
    }

    @Nullable
    private static Upgrade toMekanismUpgrade(String normalized) {
        return switch (normalized) {
            case "speed" -> Upgrade.SPEED;
            case "energy" -> Upgrade.ENERGY;
            case "muffling" -> Upgrade.MUFFLING;
            case "filter" -> Upgrade.FILTER;
            case "gas" -> Upgrade.CHEMICAL;
            case "anchor" -> Upgrade.ANCHOR;
            case "stone_generator" -> Upgrade.STONE_GENERATOR;
            default -> null;
        };
    }

    private static String fromMekanismUpgrade(Upgrade upgrade) {
        return switch (upgrade) {
            case SPEED -> "speed";
            case ENERGY -> "energy";
            case MUFFLING -> "muffling";
            case FILTER -> "filter";
            case CHEMICAL -> "gas";
            case ANCHOR -> "anchor";
            case STONE_GENERATOR -> "stone_generator";
        };
    }

    private static Map<String, Object> inspectMekaSuitStack(ItemStack stack) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("item_id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null) {
            data.put("energy_stored", energy.getEnergyStored());
            data.put("energy_capacity", energy.getMaxEnergyStored());
        }
        data.put("modules", readInstalledModules(stack));
        return data;
    }

    private static List<String> readInstalledModules(ItemStack stack) {
        List<String> modules = new ArrayList<>();
        try {
            Collection<? extends IModule<?>> all = IModuleHelper.INSTANCE.getAllModules(stack);
            for (IModule<?> mod : all) {
                modules.add(mod.getDataHolder().getRegisteredName());
            }
        } catch (Throwable ignored) {
            // Keep resilient if item does not host modules
        }
        return List.copyOf(modules);
    }

    private static EquipmentSlot parseEquipmentSlot(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return EquipmentSlot.CHEST;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "head", "helmet" -> EquipmentSlot.HEAD;
            case "legs", "leggings" -> EquipmentSlot.LEGS;
            case "feet", "boots" -> EquipmentSlot.FEET;
            case "mainhand", "hand" -> EquipmentSlot.MAINHAND;
            default -> EquipmentSlot.CHEST;
        };
    }

    private record BlockTarget(
            @Nullable String dimension,
            @Nullable ServerLevel level,
            @Nullable BlockPos pos,
            @Nullable BlockEntity blockEntity,
            @Nullable String errorCode,
            @Nullable String error
    ) {
        static BlockTarget error(String code, String message) {
            return new BlockTarget(null, null, null, null, code, message);
        }
    }

    private final class MekanismFlightProvider implements FlightProvider {

        private static final double DEFAULT_VERTICAL_SPEED = 0.50;
        private static final double DEFAULT_HORIZONTAL_SPEED = 0.54;
        private static final int DEFAULT_FE_DRAIN_PER_TICK = 60;
        private static final long DEFAULT_CHEMICAL_DRAIN_PER_TICK = 1L;

        @Override
        public String id() {
            return FLIGHT_PROVIDER_ID;
        }

        @Override
        public int priority() {
            return FLIGHT_PRIORITY;
        }

        @Override
        public boolean canHover() {
            return true;
        }

        @Override
        public boolean isAvailable(SyntheticPlayer player) {
            if (player == null) {
                return false;
            }
            ItemStack chest = findEquippedFlightItem(player);
            if (chest.isEmpty()) {
                return false;
            }
            double ratio = readFuelRatio(chest);
            if (player.onGround()) {
                return JetpackFlightSupport.canTakeOffOrAscend(ratio, landingReserveRatioSupplier.getAsDouble());
            }
            return ratio > 0.0;
        }

        @Override
        public double fuelRatio(SyntheticPlayer player) {
            if (player == null) {
                return 0.0;
            }
            ItemStack chest = findEquippedFlightItem(player);
            return chest.isEmpty() ? 0.0 : readFuelRatio(chest);
        }

        @Override
        public boolean tickToward(SyntheticPlayer player, Vec3 target) {
            if (player == null || target == null) {
                return false;
            }
            ItemStack chest = findEquippedFlightItem(player);
            if (chest.isEmpty()) {
                return false;
            }

            player.zza = 0.0f;
            player.xxa = 0.0f;
            player.setSprinting(false);
            dev.aurelia.locomotion.LocomotionController.facePoint(player, target);

            Vec3 delta = target.subtract(player.position());
            JetpackFlightSupport.ThrustResult thrust = JetpackFlightSupport.computeThrustVector(
                    delta.x, delta.y, delta.z,
                    player.onGround(),
                    true,
                    readFuelRatio(chest),
                    landingReserveRatioSupplier.getAsDouble(),
                    DEFAULT_VERTICAL_SPEED,
                    DEFAULT_HORIZONTAL_SPEED
            );

            boolean holdSpace = thrust.holdingAscendKey();
            player.setJumping(holdSpace);
            tryUpdateMekanismAscendKey(player, holdSpace);

            Vec3 prev = player.getDeltaMovement();
            double vx = player.onGround() ? thrust.vx() : (prev.x * 0.30 + thrust.vx() * 0.70);
            double vz = player.onGround() ? thrust.vz() : (prev.z * 0.30 + thrust.vz() * 0.70);
            if (player.onGround() && thrust.vy() > 0.15) {
                player.setOnGround(false);
            }
            player.queueFlightMotion(new Vec3(vx, thrust.vy(), vz));
            if (thrust.consumingFuel()) {
                drainFuel(chest);
            }
            if (thrust.landingDescent() || thrust.consumingFuel()) {
                player.resetFallDistance();
            }
            return true;
        }

        @Override
        public void stop(SyntheticPlayer player) {
            if (player != null) {
                player.clearFlightMotion();
                tryUpdateMekanismAscendKey(player, false);
                player.zza = 0.0f;
                player.xxa = 0.0f;
                player.setJumping(false);
                player.setDeltaMovement(Vec3.ZERO);
                player.hasImpulse = true;
            }
        }

        private ItemStack findEquippedFlightItem(SyntheticPlayer player) {
            ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
            if (isMekanismFlightChest(chest)) {
                return chest;
            }
            if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
                for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                    if (!curio.cosmetic() && curio.stack() != null && isMekanismFlightChest(curio.stack())) {
                        return curio.stack();
                    }
                }
            }
            return ItemStack.EMPTY;
        }

        private static double readFuelRatio(ItemStack stack) {
            double best = 0.0;
            IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
            if (energy != null && energy.getMaxEnergyStored() > 0) {
                best = Math.max(best, JetpackFlightSupport.computeFuelRatio(energy.getEnergyStored(), energy.getMaxEnergyStored()));
            }
            Object strictEnergy = lookupMekanismItemCapability(stack, "STRICT_ENERGY", "ENERGY");
            JetpackFlightSupport.ChemicalFuelSnapshot strictSnap = JetpackFlightSupport.inspectStrictEnergyHandler(strictEnergy);
            if (strictSnap.present()) {
                best = Math.max(best, strictSnap.ratio());
            }
            Object chemHandler = lookupMekanismItemCapability(stack, "CHEMICAL", "GAS", "CHEMICAL_HANDLER", "GAS_HANDLER");
            JetpackFlightSupport.ChemicalFuelSnapshot chem = JetpackFlightSupport.inspectChemicalHandler(chemHandler);
            if (chem.present()) {
                best = Math.max(best, chem.ratio());
            }
            if (best <= 0.0 && hasMekanismJetpackFuelReflectively(stack)) {
                best = 0.5;
            }
            return best;
        }

        private static boolean hasMekanismJetpackFuelReflectively(ItemStack stack) {
            try {
                Method hasFuel = JetpackFlightSupport.findCallableMethod(
                        stack.getItem().getClass(), "hasJetpackFuel", ItemStack.class);
                if (hasFuel != null && Boolean.TRUE.equals(hasFuel.invoke(stack.getItem(), stack))) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            return false;
        }

        private static void tryUpdateMekanismAscendKey(SyntheticPlayer player, boolean pressed) {
            try {
                Class<?> mekClass = Class.forName(MEKANISM_MAIN_CLASS);
                Object keyMap = mekClass.getField("keyMap").get(null);
                if (keyMap == null) {
                    return;
                }
                Class<?> keySyncClass = Class.forName(MEKANISM_KEY_SYNC_CLASS);
                Object ascend = null;
                for (Object constant : keySyncClass.getEnumConstants()) {
                    if ("ASCEND".equals(String.valueOf(constant))) {
                        ascend = constant;
                        break;
                    }
                }
                if (ascend == null) {
                    return;
                }
                Method update = JetpackFlightSupport.findCallableMethod(
                        keyMap.getClass(), "update", UUID.class, int.class, boolean.class);
                if (update != null) {
                    int ordinal = ((Enum<?>) ascend).ordinal();
                    update.invoke(keyMap, player.getUUID(), ordinal, pressed);
                    return;
                }
                Method updateEnum = JetpackFlightSupport.findCallableMethod(
                        keyMap.getClass(), "update", UUID.class, keySyncClass, boolean.class);
                if (updateEnum != null) {
                    updateEnum.invoke(keyMap, player.getUUID(), ascend, pressed);
                }
            } catch (Throwable ignored) {
            }
        }

        private static void drainFuel(ItemStack stack) {
            Object chemHandler = lookupMekanismItemCapability(stack, "CHEMICAL", "GAS", "CHEMICAL_HANDLER", "GAS_HANDLER");
            JetpackFlightSupport.ChemicalFuelSnapshot chem = JetpackFlightSupport.inspectChemicalHandler(chemHandler);
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            boolean prefersChemical = id.contains("jetpack");
            if (prefersChemical && chem.present() && chem.stored() > 0L) {
                if (JetpackFlightSupport.extractChemicalFuel(chemHandler, DEFAULT_CHEMICAL_DRAIN_PER_TICK) > 0L) {
                    return;
                }
            }
            IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
            if (energy != null && energy.canExtract() && energy.getEnergyStored() > 0) {
                energy.extractEnergy(DEFAULT_FE_DRAIN_PER_TICK, false);
                return;
            }
            Object strictEnergy = lookupMekanismItemCapability(stack, "STRICT_ENERGY", "ENERGY");
            if (strictEnergy != null && JetpackFlightSupport.extractStrictEnergy(strictEnergy, DEFAULT_FE_DRAIN_PER_TICK) > 0L) {
                return;
            }
            if (chem.present() && chem.stored() > 0L) {
                JetpackFlightSupport.extractChemicalFuel(chemHandler, DEFAULT_CHEMICAL_DRAIN_PER_TICK);
            }
        }

        @Nullable
        @SuppressWarnings({"unchecked", "rawtypes"})
        private static Object lookupMekanismItemCapability(ItemStack stack, String... fieldNames) {
            try {
                Class<?> capsClass = Class.forName(MEKANISM_CAPABILITIES_CLASS);
                for (String fieldName : fieldNames) {
                    try {
                        Object fieldVal = capsClass.getField(fieldName).get(null);
                        if (fieldVal == null) {
                            continue;
                        }
                        if (fieldVal instanceof net.neoforged.neoforge.capabilities.ItemCapability cap) {
                            Object found = stack.getCapability(cap);
                            if (found != null) {
                                return found;
                            }
                            continue;
                        }
                        Method itemMethod = JetpackFlightSupport.findCallableMethod(fieldVal.getClass(), "item");
                        if (itemMethod != null) {
                            Object itemCap = itemMethod.invoke(fieldVal);
                            if (itemCap instanceof net.neoforged.neoforge.capabilities.ItemCapability cap) {
                                Object found = stack.getCapability(cap);
                                if (found != null) {
                                    return found;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        private static boolean isMekanismFlightChest(@Nullable ItemStack stack) {
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            return id.startsWith("mekanism:") && (id.contains("jetpack") || id.contains("mekasuit_bodyarmor"));
        }
    }
}

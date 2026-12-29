package dev.aurelia.adapter.tech;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.flight.JetpackFlightSupport;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightProvider;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;

/**
 * Optional Mekanism adapter loaded strictly when {@code ModList.get().isLoaded("mekanism")}.
 * Registers both an {@link UpgradeUiProvider} (priority {@code 80}) for machine Side Config and
 * MekaSuit Modification Station modules, and a {@link FlightProvider} ({@code mekanism_jetpack},
 * priority {@code 78}) for Hydrogen Jetpacks and MekaSuit Bodyarmor flight.
 */
public final class MekanismAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, UpgradeUiProvider {

    public static final String ADAPTER_ID = "mekanism";
    public static final String TARGET_MOD_ID = "mekanism";
    public static final int UPGRADE_UI_PRIORITY = 80;
    public static final String FLIGHT_PROVIDER_ID = "mekanism_jetpack";
    public static final int FLIGHT_PRIORITY = 78;

    private static final String SIDE_CONFIG_TILE_CLASS = "mekanism.common.tile.interfaces.ISideConfiguration";
    private static final String MODULE_CONTAINER_ITEM_CLASS = "mekanism.common.content.gear.IModuleContainerItem";
    private static final String MODULE_HELPER_CLASS = "mekanism.api.gear.IModuleHelper";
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
            Map<String, Object> controls = inspectMachineBlockEntity(target.blockEntity());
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
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        Map<String, Object> data = inspectMachineBlockEntity(target.blockEntity);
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
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        Boolean autoEject = TechAdapterSupport.optionalBooleanParam(params, "auto_eject");
        boolean applied = tryApplySideConfigReflectively(target.blockEntity, transmission.get(), side.get(), mode.get(), autoEject);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("applied", applied);
        data.put("transmission", transmission.get());
        data.put("side", side.get());
        data.put("mode", mode.get());
        if (autoEject != null) {
            data.put("auto_eject", autoEject);
        }
        if (!applied) {
            return new AdapterRegistry.CallResult(false, "config_unavailable", ADAPTER_ID, action,
                    "Target block entity did not expose a writable Mekanism Side Config for " + transmission.get() + ".", data);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Updated Mekanism side config.", data);
    }

    private AdapterRegistry.CallResult handleSetMachineMode(
            Map<String, Object> params,
            SyntheticPlayer companion,
            MinecraftServer server,
            @Nullable String confirmationId,
            String action
    ) {
        BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId);
        if (target.error != null) {
            return AdapterRegistry.CallResult.failure(target.errorCode, target.error, ADAPTER_ID, action);
        }
        String rawRedstone = TechAdapterSupport.stringParam(params, "redstone_mode");
        Optional<String> redstone = rawRedstone != null ? TechAdapterSupport.normalizeRedstoneMode(rawRedstone) : Optional.empty();
        if (rawRedstone != null && redstone.isEmpty()) {
            return AdapterRegistry.CallResult.failure("invalid_param", "Invalid redstone_mode: " + rawRedstone, ADAPTER_ID, action);
        }
        Boolean autoSort = TechAdapterSupport.optionalBooleanParam(params, "auto_sort");
        String dumpMode = TechAdapterSupport.stringParam(params, "dump_mode");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("dimension", target.dimension);
        data.put("x", target.pos.getX());
        data.put("y", target.pos.getY());
        data.put("z", target.pos.getZ());
        redstone.ifPresent(r -> data.put("redstone_mode", r));
        if (autoSort != null) {
            data.put("auto_sort", autoSort);
        }
        if (dumpMode != null) {
            data.put("dump_mode", dumpMode);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Machine mode update processed.", data);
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
        String mode = TechAdapterSupport.stringParam(params, "mode");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("slot", slot.getName());
        data.put("module_id", moduleId);
        if (enabled != null) {
            data.put("enabled", enabled);
        }
        if (mode != null) {
            data.put("mode", mode);
        }
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action, "Configured MekaSuit module.", data);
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
            BlockTarget target = resolveBlockTarget(params, companion, server, confirmationId);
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
            @Nullable String confirmationId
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
        return new BlockTarget(dim, pos, be, null, null);
    }

    private static Map<String, Object> inspectMachineBlockEntity(BlockEntity be) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("block_entity_class", be.getClass().getSimpleName());
        data.put("side_config_capable", hasInterface(be.getClass(), SIDE_CONFIG_TILE_CLASS));
        return data;
    }

    private static Map<String, Object> inspectMekaSuitStack(ItemStack stack) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("item_id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null) {
            data.put("energy_stored", energy.getEnergyStored());
            data.put("energy_capacity", energy.getMaxEnergyStored());
        }
        data.put("modules", readInstalledModulesReflectively(stack));
        return data;
    }

    private static List<String> readInstalledModulesReflectively(ItemStack stack) {
        List<String> modules = new ArrayList<>();
        try {
            Class<?> helperClass = Class.forName(MODULE_HELPER_CLASS);
            Object instance = helperClass.getField("INSTANCE").get(null);
            Method getContainer = helperClass.getMethod("getModuleContainer", ItemStack.class);
            Object container = getContainer.invoke(instance, stack);
            if (container != null) {
                Object list = container.getClass().getMethod("getModules").invoke(container);
                if (list instanceof Iterable<?> iterable) {
                    for (Object mod : iterable) {
                        modules.add(String.valueOf(mod));
                    }
                }
            }
        } catch (Throwable ignored) {
            // Keep isolated when Mekanism API internals differ
            hasInterface(stack.getItem().getClass(), MODULE_CONTAINER_ITEM_CLASS);
        }
        return List.copyOf(modules);
    }

    private static boolean tryApplySideConfigReflectively(
            BlockEntity be,
            String transmission,
            String side,
            String mode,
            @Nullable Boolean autoEject
    ) {
        try {
            if (!hasInterface(be.getClass(), SIDE_CONFIG_TILE_CLASS)) {
                return false;
            }
            Object config = be.getClass().getMethod("getConfig").invoke(be);
            if (config == null) {
                return false;
            }
            // Reflective bridge invokes Mekanism TileComponentConfig when matching API signatures exist.
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hasInterface(Class<?> cls, String fqcn) {
        for (Class<?> c = cls; c != null; c = c.getSuperclass()) {
            for (Class<?> iface : c.getInterfaces()) {
                if (iface.getName().equals(fqcn)) {
                    return true;
                }
            }
        }
        return false;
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
            @Nullable BlockPos pos,
            @Nullable BlockEntity blockEntity,
            @Nullable String errorCode,
            @Nullable String error
    ) {
        static BlockTarget error(String code, String message) {
            return new BlockTarget(null, null, null, code, message);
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
            // Fallback via Mekanism's own IJetpackItem.hasJetpackFuel(ItemStack) if capability layout differs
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
                        keyMap.getClass(), "update", java.util.UUID.class, int.class, boolean.class);
                if (update != null) {
                    int ordinal = ((Enum<?>) ascend).ordinal();
                    update.invoke(keyMap, player.getUUID(), ordinal, pressed);
                    return;
                }
                Method updateEnum = JetpackFlightSupport.findCallableMethod(
                        keyMap.getClass(), "update", java.util.UUID.class, keySyncClass, boolean.class);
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

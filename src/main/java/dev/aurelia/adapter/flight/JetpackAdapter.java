package dev.aurelia.adapter.flight;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.tech.TechAdapterSupport;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.FlightHierarchy;
import dev.aurelia.provider.FlightProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleSupplier;

/**
 * Optional Iron Jetpacks adapter loaded strictly when {@code ModList.get().isLoaded("ironjetpacks")}.
 * Uses {@link Capabilities.EnergyStorage#ITEM} plus isolated reflection for engine/hover toggles,
 * enforces {@code jetpackLandingReserveRatio} via {@link JetpackFlightSupport}, and registers into
 * {@link FlightHierarchy} at priority {@link FlightHierarchy#PRIORITY_JETPACK_SLOT}.
 */
public final class JetpackAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, FlightProvider {

    public static final String ADAPTER_ID = "ironjetpacks";
    public static final String TARGET_MOD_ID = "ironjetpacks";
    public static final int PRIORITY = FlightHierarchy.PRIORITY_JETPACK_SLOT;

    private static final String JETPACK_UTILS_CLASS = "com.blakebr0.ironjetpacks.util.JetpackUtils";
    private static final String INPUT_HANDLER_CLASS = "com.blakebr0.ironjetpacks.handler.InputHandler";
    private static final double DEFAULT_VERTICAL_SPEED = 0.48;
    private static final double DEFAULT_HORIZONTAL_SPEED = 0.52;
    private static final int DEFAULT_FE_DRAIN_PER_TICK = 40;

    @Nullable
    private AdapterRegistry adapterRegistry;
    private DoubleSupplier landingReserveRatioSupplier = () -> 0.15;
    private volatile boolean engineEnabled = true;
    private volatile boolean hoverEnabled = true;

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
        return List.of("flight_provider", "jetpack_hover", "fe_tracking", "landing_reserve");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        this.landingReserveRatioSupplier = context.jetpackLandingReserveRatio();
        context.flightHierarchy().register(this);
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public boolean canHover() {
        return true;
    }

    @Override
    public boolean isAvailable(SyntheticPlayer player) {
        if (player == null || !engineEnabled) {
            return false;
        }
        ItemStack stack = findEquippedJetpack(player);
        if (stack.isEmpty()) {
            return false;
        }
        double ratio = readFuelRatio(stack);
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
        ItemStack stack = findEquippedJetpack(player);
        return stack.isEmpty() ? 0.0 : readFuelRatio(stack);
    }

    @Override
    public boolean tickToward(SyntheticPlayer player, Vec3 target) {
        if (player == null || target == null) {
            return false;
        }
        ItemStack stack = findEquippedJetpack(player);
        if (stack.isEmpty() || !engineEnabled) {
            return false;
        }

        double ratio = readFuelRatio(stack);
        double reserve = landingReserveRatioSupplier.getAsDouble();
        Vec3 delta = target.subtract(player.position());

        ensureEngineEnabled(stack);

        player.zza = 0.0f;
        player.xxa = 0.0f;
        player.setSprinting(false);
        dev.aurelia.locomotion.LocomotionController.facePoint(player, target);

        JetpackFlightSupport.ThrustResult thrust = JetpackFlightSupport.computeThrustVector(
                delta.x,
                delta.y,
                delta.z,
                player.onGround(),
                hoverEnabled,
                ratio,
                reserve,
                DEFAULT_VERTICAL_SPEED,
                DEFAULT_HORIZONTAL_SPEED
        );

        boolean holdSpace = thrust.holdingAscendKey();
        boolean holdDown = thrust.landingDescent() || thrust.vy() < -0.05;
        boolean holdForward = Math.hypot(delta.x, delta.z) > 0.25;
        player.setJumping(holdSpace);
        tryUpdateIronJetpacksInput(player, holdSpace, holdDown, holdForward);

        Vec3 prev = player.getDeltaMovement();
        double vx = player.onGround() ? thrust.vx() : (prev.x * 0.30 + thrust.vx() * 0.70);
        double vz = player.onGround() ? thrust.vz() : (prev.z * 0.30 + thrust.vz() * 0.70);
        if (player.onGround() && thrust.vy() > 0.15) {
            player.setOnGround(false);
        }
        player.queueFlightMotion(new Vec3(vx, thrust.vy(), vz));
        if (thrust.consumingFuel()) {
            drainEnergy(stack, DEFAULT_FE_DRAIN_PER_TICK);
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
            tryUpdateIronJetpacksInput(player, false, false, false);
            player.zza = 0.0f;
            player.xxa = 0.0f;
            player.setJumping(false);
            player.setDeltaMovement(Vec3.ZERO);
            player.hasImpulse = true;
        }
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
        return switch (norm) {
            case "status" -> {
                ItemStack stack = findEquippedJetpack(companion);
                long stored = 0L;
                long capacity = 0L;
                IEnergyStorage energy = stack.isEmpty() ? null : stack.getCapability(Capabilities.EnergyStorage.ITEM);
                if (energy != null) {
                    stored = energy.getEnergyStored();
                    capacity = energy.getMaxEnergyStored();
                }
                double ratio = JetpackFlightSupport.computeFuelRatio(stored, capacity);
                double reserve = JetpackFlightSupport.clampReserveRatio(landingReserveRatioSupplier.getAsDouble());

                Map<String, Object> data = new LinkedHashMap<>();
                data.put("equipped", !stack.isEmpty());
                data.put("item_id", stack.isEmpty() ? null : BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                data.put("engine_enabled", engineEnabled);
                data.put("hover_enabled", hoverEnabled);
                data.put("energy_stored", stored);
                data.put("energy_capacity", capacity);
                data.put("fuel_ratio", Math.round(ratio * 1000.0) / 1000.0);
                data.put("landing_reserve_ratio", reserve);
                data.put("requires_controlled_descent", JetpackFlightSupport.requiresControlledDescent(ratio, reserve));
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read Iron Jetpacks status.", data);
            }
            case "set_engine" -> {
                Boolean enabled = TechAdapterSupport.optionalBooleanParam(params, "enabled");
                if (enabled == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param", "enabled (boolean) is required.", ADAPTER_ID, norm);
                }
                this.engineEnabled = enabled;
                ItemStack stack = findEquippedJetpack(companion);
                if (!stack.isEmpty()) {
                    tryInvokeToggle(stack, "toggleEngine", enabled);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Jetpack engine " + (enabled ? "enabled." : "disabled."),
                        Map.of("engine_enabled", enabled));
            }
            case "set_hover" -> {
                Boolean enabled = TechAdapterSupport.optionalBooleanParam(params, "enabled");
                if (enabled == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param", "enabled (boolean) is required.", ADAPTER_ID, norm);
                }
                this.hoverEnabled = enabled;
                ItemStack stack = findEquippedJetpack(companion);
                if (!stack.isEmpty()) {
                    tryInvokeToggle(stack, "toggleHover", enabled);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Jetpack hover " + (enabled ? "enabled." : "disabled."),
                        Map.of("hover_enabled", enabled));
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private ItemStack findEquippedJetpack(SyntheticPlayer player) {
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        if (isJetpackItem(chest)) {
            return chest;
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (!curio.cosmetic() && curio.stack() != null && isJetpackItem(curio.stack())) {
                    return curio.stack();
                }
            }
        }
        return ItemStack.EMPTY;
    }

    private static boolean isJetpackItem(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("ironjetpacks:") && id.contains("jetpack");
    }

    private static double readFuelRatio(ItemStack stack) {
        IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null && energy.getMaxEnergyStored() > 0) {
            return JetpackFlightSupport.computeFuelRatio(energy.getEnergyStored(), energy.getMaxEnergyStored());
        }
        // Creative / unlimited tier Iron Jetpacks expose no finite FE cap (or capacity == 0)
        if (isCreativeJetpack(stack)) {
            return 1.0;
        }
        return 0.0;
    }

    private static boolean isCreativeJetpack(ItemStack stack) {
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString().toLowerCase(Locale.ROOT);
        if (id.contains("creative")) {
            return true;
        }
        // Iron Jetpacks stores the tier ID (e.g. ironjetpacks:creative) in DataComponents
        String compStr = String.valueOf(stack.getComponents()).toLowerCase(Locale.ROOT);
        if (compStr.contains("creative")) {
            return true;
        }
        try {
            Class<?> utils = Class.forName(JETPACK_UTILS_CLASS);
            Method getJetpack = JetpackFlightSupport.findCallableMethod(utils, "getJetpack", ItemStack.class);
            if (getJetpack != null) {
                Object jetpack = getJetpack.invoke(null, stack);
                if (jetpack != null) {
                    Method creative = JetpackFlightSupport.findCallableMethod(jetpack.getClass(), "isCreative");
                    if (creative != null && Boolean.TRUE.equals(creative.invoke(jetpack))) {
                        return true;
                    }
                    try {
                        var field = jetpack.getClass().getField("creative");
                        if (Boolean.TRUE.equals(field.get(jetpack))) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                    Method usage = JetpackFlightSupport.findCallableMethod(jetpack.getClass(), "getUsage");
                    if (usage != null && usage.invoke(jetpack) instanceof Number n && n.intValue() == 0) {
                        return true;
                    }
                    try {
                        var usageField = jetpack.getClass().getField("usage");
                        if (usageField.get(jetpack) instanceof Number n && n.intValue() == 0) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void ensureEngineEnabled(ItemStack stack) {
        try {
            Class<?> utils = Class.forName(JETPACK_UTILS_CLASS);
            Method isEngineOn = JetpackFlightSupport.findCallableMethod(utils, "isEngineOn", ItemStack.class);
            if (isEngineOn != null && Boolean.FALSE.equals(isEngineOn.invoke(null, stack))) {
                tryInvokeToggle(stack, "toggleEngine", true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void tryUpdateIronJetpacksInput(
            SyntheticPlayer player,
            boolean up,
            boolean down,
            boolean forwards
    ) {
        try {
            Class<?> handler = Class.forName(INPUT_HANDLER_CLASS);
            for (Method m : handler.getMethods()) {
                if (!m.getName().equals("update")) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 7 && params[0].isAssignableFrom(SyntheticPlayer.class)) {
                    m.invoke(null, player, up, down, forwards, false, false, false);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void drainEnergy(ItemStack stack, int amount) {
        if (amount <= 0) {
            return;
        }
        IEnergyStorage energy = stack.getCapability(Capabilities.EnergyStorage.ITEM);
        if (energy != null && energy.canExtract()) {
            energy.extractEnergy(amount, false);
        }
    }

    private static void tryInvokeToggle(ItemStack stack, String methodName, boolean enabled) {
        try {
            Class<?> utils = Class.forName(JETPACK_UTILS_CLASS);
            for (Method m : utils.getMethods()) {
                if (m.getName().equals(methodName) && m.getParameterCount() == 1
                        && m.getParameterTypes()[0].isAssignableFrom(ItemStack.class)) {
                    m.invoke(null, stack);
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }
}

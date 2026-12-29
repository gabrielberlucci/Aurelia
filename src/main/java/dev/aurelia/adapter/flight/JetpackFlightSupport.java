package dev.aurelia.adapter.flight;

import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;

/**
 * Pure-Java flight physics math, gravity/drag compensation, landing-energy-reserve policy, and
 * reflection-guarded chemical/hydrogen fuel helpers shared by optional jetpack adapters
 * (Iron Jetpacks, Mekanism Jetpack / MekaSuit). Zero Minecraft, NeoForge, or SLF4J imports.
 */
public final class JetpackFlightSupport {

    public static final double MIN_RESERVE_RATIO = 0.05;
    public static final double MAX_RESERVE_RATIO = 0.50;
    public static final double MINECRAFT_GRAVITY = 0.08;
    public static final double VERTICAL_DRAG = 0.98;
    public static final double HORIZONTAL_AIR_DRAG = 0.91;
    public static final double CONTROLLED_DESCENT_VY = -0.18;
    public static final double EMERGENCY_DESCENT_VY = -0.32;
    public static final double HOVER_PROPORTIONAL_GAIN = 0.72;
    public static final double TAKEOFF_MIN_NET_VY = 0.24;

    private JetpackFlightSupport() {
    }

    /**
     * Computes remaining fuel/energy ratio clamped to {@code [0.0, 1.0]}.
     */
    public static double computeFuelRatio(long stored, long capacity) {
        if (capacity <= 0L || stored <= 0L) {
            return 0.0;
        }
        return Math.clamp((double) stored / (double) capacity, 0.0, 1.0);
    }

    /**
     * Clamps a configured landing reserve ratio into {@code [0.05, 0.50]}.
     */
    public static double clampReserveRatio(double reserveRatio) {
        if (!Double.isFinite(reserveRatio)) {
            return 0.15;
        }
        return Math.clamp(reserveRatio, MIN_RESERVE_RATIO, MAX_RESERVE_RATIO);
    }

    /**
     * Returns {@code true} when current fuel allows takeoff or powered ascent above reserve.
     */
    public static boolean canTakeOffOrAscend(double fuelRatio, double reserveRatio) {
        return Double.isFinite(fuelRatio) && fuelRatio > clampReserveRatio(reserveRatio);
    }

    /**
     * Returns {@code true} when fuel is at or below the safe landing reserve threshold.
     */
    public static boolean requiresControlledDescent(double fuelRatio, double reserveRatio) {
        return !canTakeOffOrAscend(fuelRatio, reserveRatio);
    }

    /**
     * Converts a desired net per-tick vertical displacement into a velocity command that
     * compensates Minecraft's {@code -0.08/tick} gravity and {@code 0.98} vertical drag.
     */
    public static double compensateGravityAndDrag(double desiredNetVy) {
        return (desiredNetVy / VERTICAL_DRAG) + MINECRAFT_GRAVITY;
    }

    /**
     * Deterministic 20 TPS gravity-compensated thrust vector calculation enforcing safe landing
     * energy reserve, clean ground lift-off, stable hover equilibrium, and brisk horizontal cruise.
     */
    public static ThrustResult computeThrustVector(
            double dx,
            double dy,
            double dz,
            boolean onGround,
            boolean hoverEnabled,
            double fuelRatio,
            double reserveRatio,
            double verticalSpeed,
            double horizontalSpeed
    ) {
        double safeFuel = Double.isFinite(fuelRatio) ? Math.clamp(fuelRatio, 0.0, 1.0) : 0.0;
        double reserve = clampReserveRatio(reserveRatio);
        double maxV = Math.max(0.10, Math.abs(verticalSpeed));
        double maxH = Math.max(0.10, Math.abs(horizontalSpeed));

        // Out of energy completely
        if (safeFuel <= 0.0) {
            return new ThrustResult(0.0, onGround ? 0.0 : EMERGENCY_DESCENT_VY, 0.0, false, !onGround);
        }

        // At or below landing reserve: disallow takeoff/ascent, apply gentle landing descent midair
        if (safeFuel <= reserve) {
            if (onGround) {
                return new ThrustResult(0.0, 0.0, 0.0, false, false);
            }
            double horizLen = Math.hypot(dx, dz);
            double vx = 0.0;
            double vz = 0.0;
            if (horizLen > 0.2) {
                double scale = Math.min(maxH * 0.45, horizLen) / horizLen;
                vx = dx * scale;
                vz = dz * scale;
            }
            return new ThrustResult(vx, CONTROLLED_DESCENT_VY, vz, true, true);
        }

        // Normal powered flight above landing reserve
        double horizLen = Math.hypot(dx, dz);
        double vx = 0.0;
        double vz = 0.0;
        if (horizLen > 0.05) {
            double hSpeed = horizLen < 1.5
                    ? Math.min(maxH, Math.max(0.10, horizLen * 0.55))
                    : maxH;
            double hScale = hSpeed / horizLen;
            vx = dx * hScale;
            vz = dz * hScale;
        }

        double desiredNetVy;
        boolean compensateGravity = true;
        boolean consumingFuel = true;
        if (onGround && (dy > 0.05 || (hoverEnabled && horizLen > 0.15))) {
            // Decisive lift-off so the player immediately clears the ground/cables without bouncing.
            desiredNetVy = Math.min(maxV, Math.max(TAKEOFF_MIN_NET_VY, dy * 0.55));
        } else if (dy > 0.12) {
            desiredNetVy = Math.min(maxV, Math.max(0.10, dy * 0.55));
        } else if (dy < -0.15) {
            desiredNetVy = Math.max(-maxV * 0.85, dy * 0.45);
        } else if (hoverEnabled) {
            desiredNetVy = Math.clamp(dy * HOVER_PROPORTIONAL_GAIN, -0.15, 0.15);
        } else {
            desiredNetVy = onGround ? 0.0 : -0.06;
            compensateGravity = false;
            consumingFuel = !onGround || horizLen > 0.15;
        }

        double vy = compensateGravity
                ? Math.clamp(compensateGravityAndDrag(desiredNetVy), -maxV, maxV + MINECRAFT_GRAVITY + 0.08)
                : desiredNetVy;

        return new ThrustResult(vx, vy, vz, consumingFuel, false);
    }

    /**
     * Reads aggregate chemical/gas fuel ratio from a Mekanism-style chemical handler via pure
     * reflection (resolving public interface methods first so package-private handler classes
     * never fail with {@link IllegalAccessException}).
     */
    public static ChemicalFuelSnapshot inspectChemicalHandler(@Nullable Object handler) {
        if (handler == null) {
            return ChemicalFuelSnapshot.EMPTY;
        }
        try {
            int tanks = invokeInt(handler, "getChemicalTanks", "getTanks");
            if (tanks <= 0) {
                return ChemicalFuelSnapshot.EMPTY;
            }
            long totalStored = 0L;
            long totalCapacity = 0L;
            for (int tank = 0; tank < tanks; tank++) {
                long cap = invokeLong(handler, tank, "getChemicalTankCapacity", "getTankCapacity");
                if (cap <= 0L) {
                    continue;
                }
                Object stack = invokeTankObject(handler, tank, "getChemicalInTank", "getStackInTank");
                long amount = readChemicalStackAmount(stack);
                totalStored += Math.max(0L, amount);
                totalCapacity += cap;
            }
            return new ChemicalFuelSnapshot(totalStored, totalCapacity, computeFuelRatio(totalStored, totalCapacity));
        } catch (Throwable ignored) {
            return ChemicalFuelSnapshot.EMPTY;
        }
    }

    /**
     * Reads aggregate energy ratio from a Mekanism {@code IStrictEnergyHandler} via public-interface
     * reflection (used by MekaSuit Bodyarmor when strict Joules are exposed alongside or instead of FE).
     */
    public static ChemicalFuelSnapshot inspectStrictEnergyHandler(@Nullable Object handler) {
        if (handler == null) {
            return ChemicalFuelSnapshot.EMPTY;
        }
        try {
            int containers = invokeInt(handler, "getEnergyContainerCount");
            if (containers <= 0) {
                return ChemicalFuelSnapshot.EMPTY;
            }
            long totalStored = 0L;
            long totalCapacity = 0L;
            for (int i = 0; i < containers; i++) {
                long cap = invokeLong(handler, i, "getMaxEnergy");
                if (cap <= 0L) {
                    continue;
                }
                long stored = invokeLong(handler, i, "getEnergy");
                totalStored += Math.max(0L, stored);
                totalCapacity += cap;
            }
            return new ChemicalFuelSnapshot(totalStored, totalCapacity, computeFuelRatio(totalStored, totalCapacity));
        } catch (Throwable ignored) {
            return ChemicalFuelSnapshot.EMPTY;
        }
    }

    /**
     * Extracts up to {@code amount} of energy from a Mekanism {@code IStrictEnergyHandler}.
     */
    public static long extractStrictEnergy(@Nullable Object handler, long amount) {
        if (handler == null || amount <= 0L) {
            return 0L;
        }
        try {
            for (Method m : collectPublicMethods(handler.getClass(), "extractEnergy")) {
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 2 && (params[0] == long.class || params[0] == int.class)) {
                    Object actionArg = resolveExecuteAction(params[1]);
                    if (actionArg != null) {
                        Object numArg = params[0] == int.class ? (int) Math.min(Integer.MAX_VALUE, amount) : amount;
                        return readChemicalStackAmount(invokeSafe(m, handler, numArg, actionArg));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    /**
     * Extracts up to {@code amount} mB of chemical/gas fuel from a Mekanism-style handler via
     * public-interface reflection using its {@code Action.EXECUTE} enum constant (or {@code boolean simulate=false}).
     */
    public static long extractChemicalFuel(@Nullable Object handler, long amount) {
        if (handler == null || amount <= 0L) {
            return 0L;
        }
        try {
            for (String name : new String[]{"extractChemical", "extractGas"}) {
                for (Method m : collectPublicMethods(handler.getClass(), name)) {
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length == 2
                            && (params[0] == long.class || params[0] == int.class)) {
                        Object actionArg = resolveExecuteAction(params[1]);
                        if (actionArg != null) {
                            Object numArg = params[0] == int.class ? (int) Math.min(Integer.MAX_VALUE, amount) : amount;
                            Object extracted = invokeSafe(m, handler, numArg, actionArg);
                            return readChemicalStackAmount(extracted);
                        }
                    }
                }
            }
            for (String name : new String[]{"extractChemical", "extractGas"}) {
                for (Method m : collectPublicMethods(handler.getClass(), name)) {
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length == 3
                            && params[0] == int.class
                            && (params[1] == long.class || params[1] == int.class)) {
                        Object actionArg = resolveExecuteAction(params[2]);
                        if (actionArg != null) {
                            Object numArg = params[1] == int.class ? (int) Math.min(Integer.MAX_VALUE, amount) : amount;
                            Object extracted = invokeSafe(m, handler, 0, numArg, actionArg);
                            return readChemicalStackAmount(extracted);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 0L;
    }

    /**
     * Finds a callable {@link Method} preferring public interface / public superclass declarations
     * so invoking methods on package-private mod capability implementations never throws
     * {@link IllegalAccessException}.
     */
    @Nullable
    public static Method findCallableMethod(Class<?> cls, String name, Class<?>... paramTypes) {
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            for (Class<?> iface : cur.getInterfaces()) {
                Method fromIface = findInterfaceMethod(iface, name, paramTypes);
                if (fromIface != null) {
                    return fromIface;
                }
            }
            if (java.lang.reflect.Modifier.isPublic(cur.getModifiers())) {
                try {
                    return cur.getMethod(name, paramTypes);
                } catch (NoSuchMethodException ignored) {
                }
            }
        }
        try {
            Method m = cls.getMethod(name, paramTypes);
            try {
                m.setAccessible(true);
            } catch (Throwable ignored) {
            }
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    @Nullable
    private static Method findInterfaceMethod(Class<?> iface, String name, Class<?>... paramTypes) {
        if (java.lang.reflect.Modifier.isPublic(iface.getModifiers())) {
            try {
                return iface.getMethod(name, paramTypes);
            } catch (NoSuchMethodException ignored) {
            }
        }
        for (Class<?> parent : iface.getInterfaces()) {
            Method found = findInterfaceMethod(parent, name, paramTypes);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static java.util.List<Method> collectPublicMethods(Class<?> cls, String name) {
        java.util.List<Method> out = new java.util.ArrayList<>();
        for (Class<?> cur = cls; cur != null; cur = cur.getSuperclass()) {
            for (Class<?> iface : cur.getInterfaces()) {
                collectInterfaceMethods(iface, name, out);
            }
            if (java.lang.reflect.Modifier.isPublic(cur.getModifiers())) {
                for (Method m : cur.getMethods()) {
                    if (m.getName().equals(name) && java.lang.reflect.Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
                        out.add(m);
                    }
                }
            }
        }
        if (out.isEmpty()) {
            for (Method m : cls.getMethods()) {
                if (m.getName().equals(name)) {
                    try {
                        m.setAccessible(true);
                    } catch (Throwable ignored) {
                    }
                    out.add(m);
                }
            }
        }
        return out;
    }

    private static void collectInterfaceMethods(Class<?> iface, String name, java.util.List<Method> out) {
        if (java.lang.reflect.Modifier.isPublic(iface.getModifiers())) {
            for (Method m : iface.getMethods()) {
                if (m.getName().equals(name)) {
                    out.add(m);
                }
            }
        }
        for (Class<?> parent : iface.getInterfaces()) {
            collectInterfaceMethods(parent, name, out);
        }
    }

    @Nullable
    private static Object invokeSafe(Method m, Object target, Object... args) throws Exception {
        if (!java.lang.reflect.Modifier.isPublic(m.getDeclaringClass().getModifiers())) {
            try {
                m.setAccessible(true);
            } catch (Throwable ignored) {
            }
        }
        return m.invoke(target, args);
    }

    private static int invokeInt(Object target, String... names) {
        for (String name : names) {
            try {
                Method m = findCallableMethod(target.getClass(), name);
                if (m == null) {
                    continue;
                }
                Object res = invokeSafe(m, target);
                if (res instanceof Number n) {
                    return n.intValue();
                }
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private static long invokeLong(Object target, int tank, String... names) {
        for (String name : names) {
            try {
                Method m = findCallableMethod(target.getClass(), name, int.class);
                if (m == null) {
                    continue;
                }
                Object res = invokeSafe(m, target, tank);
                if (res instanceof Number n) {
                    return n.longValue();
                }
                if (res != null) {
                    long parsed = readNumericValue(res);
                    if (parsed > 0L) {
                        return parsed;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return 0L;
    }

    @Nullable
    private static Object invokeTankObject(Object target, int tank, String... names) {
        for (String name : names) {
            try {
                Method m = findCallableMethod(target.getClass(), name, int.class);
                if (m == null) {
                    continue;
                }
                return invokeSafe(m, target, tank);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static long readChemicalStackAmount(@Nullable Object stack) {
        if (stack == null) {
            return 0L;
        }
        if (stack instanceof Number n) {
            return n.longValue();
        }
        for (String name : new String[]{"getAmount", "amount", "longValue", "intValue"}) {
            try {
                Method m = findCallableMethod(stack.getClass(), name);
                if (m == null) {
                    continue;
                }
                Object res = invokeSafe(m, stack);
                if (res instanceof Number n) {
                    return n.longValue();
                }
            } catch (Throwable ignored) {
            }
        }
        return 0L;
    }

    private static long readNumericValue(Object value) {
        for (String name : new String[]{"longValue", "intValue", "getValue"}) {
            try {
                Method m = findCallableMethod(value.getClass(), name);
                if (m == null) {
                    continue;
                }
                Object res = invokeSafe(m, value);
                if (res instanceof Number n) {
                    return n.longValue();
                }
            } catch (Throwable ignored) {
            }
        }
        return 0L;
    }

    @Nullable
    private static Object resolveExecuteAction(Class<?> paramType) {
        if (paramType == boolean.class || paramType == Boolean.class) {
            return Boolean.FALSE; // simulate = false
        }
        if (paramType.isEnum()) {
            Object[] constants = paramType.getEnumConstants();
            if (constants != null) {
                for (Object c : constants) {
                    if ("EXECUTE".equalsIgnoreCase(String.valueOf(c))) {
                        return c;
                    }
                }
            }
        }
        return null;
    }

    public record ChemicalFuelSnapshot(long stored, long capacity, double ratio) {
        public static final ChemicalFuelSnapshot EMPTY = new ChemicalFuelSnapshot(0L, 0L, 0.0);

        public boolean present() {
            return capacity > 0L;
        }
    }

    public record ThrustResult(
            double vx,
            double vy,
            double vz,
            boolean consumingFuel,
            boolean landingDescent
    ) {
        /**
         * Returns {@code true} when jetpack mod ascend/space keybind state should be held.
         */
        public boolean holdingAscendKey() {
            return consumingFuel && !landingDescent && vy > 0.0;
        }
    }
}

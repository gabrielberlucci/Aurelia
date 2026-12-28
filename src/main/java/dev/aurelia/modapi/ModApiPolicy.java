package dev.aurelia.modapi;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java anti-RCE policy, 1-hop {@link Optional}-unwrapping method discovery,
 * and safe value-only reflective invocation engine for modded {@code BlockEntity}
 * and controller APIs.
 *
 * <p>Contains zero {@code net.minecraft.*}, {@code net.neoforged.*}, or {@code org.slf4j.*}
 * imports so every security check and reflection edge case can be exhaustively unit-tested offline.
 */
public final class ModApiPolicy {

    public static final int DEFAULT_MAX_DISCOVER_METHODS = 64;
    public static final int MIN_DISCOVER_METHODS = 16;
    public static final int MAX_DISCOVER_METHODS = 256;

    private static final int MAX_SANITIZE_DEPTH = 4;
    private static final int MAX_SANITIZE_ELEMENTS = 32;
    private static final int MAX_SANITIZE_STRING_LENGTH = 512;

    /**
     * Hardcoded, non-configurable package prefixes that may NEVER be discovered or invoked.
     */
    public static final List<String> BLOCKED_PACKAGE_PREFIXES = List.of(
            "java.",
            "javax.",
            "sun.",
            "jdk.",
            "net.minecraft.",
            "net.neoforged.",
            "com.mojang.",
            "cpw.mods.",
            "org.lwjgl.",
            "io.netty.",
            "org.apache.",
            "org.slf4j.",
            "com.google.",
            "org.squiddev.",
            "dev.aurelia."
    );

    /**
     * Hardcoded dangerous FQCNs rejected everywhere (targets, declaring classes, parameters, returns).
     */
    public static final Set<String> BLOCKED_TYPE_NAMES = Set.of(
            "java.lang.Class",
            "java.lang.ClassLoader",
            "java.lang.reflect.Method",
            "java.lang.reflect.Field",
            "java.lang.reflect.Constructor",
            "java.lang.Runtime",
            "java.lang.Process",
            "java.lang.ProcessBuilder",
            "sun.misc.Unsafe",
            "jdk.internal.misc.Unsafe",
            "java.io.File",
            "java.nio.file.Path",
            "java.net.Socket",
            "java.net.ServerSocket",
            "java.net.URL",
            "java.net.URI",
            "java.lang.Object"
    );

    /**
     * Exact Minecraft value types permitted as method parameters/returns, matched strictly by FQCN
     * string so this class stays pure Java.
     */
    public static final String DIRECTION_FQCN = "net.minecraft.core.Direction";
    public static final String RESOURCE_LOCATION_FQCN = "net.minecraft.resources.ResourceLocation";
    public static final String BLOCK_POS_FQCN = "net.minecraft.core.BlockPos";

    private static final Set<String> DESTRUCTIVE_GETTER_TOKENS = Set.of(
            "getandset",
            "getandremove",
            "getandclear",
            "extract",
            "drain",
            "consume",
            "take",
            "pop"
    );

    private static final List<String> CHEAT_MUTATOR_TOKENS = List.of(
            "energy",
            "fuel",
            "fluid",
            "gas",
            "chemical",
            "item",
            "stack",
            "inventory",
            "slot",
            "progress",
            "burn",
            "cook",
            "amount",
            "stored",
            "capacity",
            "cheat",
            "debug",
            "creative",
            "kill",
            "destroy",
            "remove",
            "clear",
            "fill",
            "drain",
            "give",
            "spawn",
            "teleport",
            "nbt",
            "deserialize"
    );

    private ModApiPolicy() {
    }

    /**
     * Returns {@code true} if {@code cls} belongs to a non-blocked mod package and is not a
     * dangerous runtime, proxy, synthetic, array, primitive, or default-package type.
     */
    public static boolean isAllowedModClass(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        if (cls.isPrimitive() || cls.isArray() || cls.isSynthetic() || cls.isAnonymousClass() || cls.isLocalClass()) {
            return false;
        }
        if (Proxy.isProxyClass(cls)) {
            return false;
        }
        if (ClassLoader.class.isAssignableFrom(cls) || Throwable.class.isAssignableFrom(cls)) {
            return false;
        }
        String name = cls.getName();
        if (name == null || name.isBlank() || !name.contains(".")) {
            return false;
        }
        if (BLOCKED_TYPE_NAMES.contains(name)) {
            return false;
        }
        for (String prefix : BLOCKED_PACKAGE_PREFIXES) {
            if (name.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns {@code true} if {@code cls} is an allowed scalar/value parameter type:
     * Java primitives/wrappers, {@link String}, non-blocked {@link Enum}, or exact Minecraft
     * value types ({@code Direction}, {@code ResourceLocation}, {@code BlockPos}).
     */
    public static boolean isAllowedValueParamType(Class<?> cls) {
        if (cls == null || cls.isArray()) {
            return false;
        }
        if (cls == boolean.class || cls == Boolean.class
                || cls == byte.class || cls == Byte.class
                || cls == short.class || cls == Short.class
                || cls == int.class || cls == Integer.class
                || cls == long.class || cls == Long.class
                || cls == float.class || cls == Float.class
                || cls == double.class || cls == Double.class
                || cls == String.class) {
            return true;
        }
        String name = cls.getName();
        if (DIRECTION_FQCN.equals(name) || RESOURCE_LOCATION_FQCN.equals(name) || BLOCK_POS_FQCN.equals(name)) {
            return true;
        }
        if (BLOCKED_TYPE_NAMES.contains(name)) {
            return false;
        }
        if (cls.isEnum()) {
            return isAllowedModClass(cls);
        }
        return false;
    }

    /**
     * Returns {@code true} if a method return type is safe to expose (not a blocked reflective,
     * I/O, process, throwable, classloader, or raw {@link Object} type).
     */
    public static boolean isAllowedReturnType(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        if (cls == void.class || cls == Void.class) {
            return true;
        }
        if (isAllowedValueParamType(cls)) {
            return true;
        }
        String name = cls.getName();
        if (BLOCKED_TYPE_NAMES.contains(name)) {
            return false;
        }
        if (Throwable.class.isAssignableFrom(cls) || ClassLoader.class.isAssignableFrom(cls)) {
            return false;
        }
        if (cls == Optional.class) {
            return true;
        }
        return false;
    }

    /**
     * Returns {@code true} if the method name follows standard getter naming
     * ({@code getX}, {@code isX}, {@code hasX}, {@code canX}) and does not contain destructive tokens.
     */
    public static boolean isSafeGetterName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String token : DESTRUCTIVE_GETTER_TOKENS) {
            if (lower.startsWith(token) || lower.contains(token)) {
                return false;
            }
        }
        return hasGetterPrefix(name, "get")
                || hasGetterPrefix(name, "is")
                || hasGetterPrefix(name, "has")
                || hasGetterPrefix(name, "can");
    }

    private static boolean hasGetterPrefix(String name, String prefix) {
        if (!name.startsWith(prefix)) {
            return false;
        }
        if (name.length() == prefix.length()) {
            return false;
        }
        return Character.isUpperCase(name.charAt(prefix.length()));
    }

    /**
     * Returns {@code true} if {@code m} is a public, non-static, 0-arg, safe read-only getter
     * returning a value type (or {@link Optional} of a value type).
     */
    public static boolean isReadOnlyGetter(Method m) {
        if (m == null) {
            return false;
        }
        int mods = m.getModifiers();
        if (!Modifier.isPublic(mods) || Modifier.isStatic(mods) || m.isBridge() || m.isSynthetic()) {
            return false;
        }
        if (m.getParameterCount() != 0) {
            return false;
        }
        if (!isSafeGetterName(m.getName())) {
            return false;
        }
        Class<?> ret = m.getReturnType();
        if (ret == void.class || ret == Void.class) {
            return false;
        }
        if (isAllowedValueParamType(ret)) {
            return true;
        }
        if (ret == Optional.class) {
            Class<?> inner = extractOptionalTypeArg(m.getGenericReturnType());
            return inner != null && isAllowedValueParamType(inner);
        }
        return false;
    }

    /**
     * Returns {@code true} if {@code methodName} contains tokens typical of resource-cheating,
     * inventory-tampering, or destructive debug setters.
     */
    public static boolean isSuspectedCheatMutator(String methodName) {
        if (methodName == null || methodName.isBlank()) {
            return false;
        }
        String lower = methodName.toLowerCase(Locale.ROOT);
        for (String token : CHEAT_MUTATOR_TOKENS) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Formats the canonical approval signature key:
     * {@code mod_id|class|hop_path|method|param_types}.
     */
    public static String canonicalSignature(
            String modId,
            String targetClass,
            String hopPath,
            String methodName,
            List<String> paramTypeNames
    ) {
        String normMod = modId == null ? "" : modId.trim().toLowerCase(Locale.ROOT);
        String normClass = targetClass == null ? "" : targetClass.trim();
        String normHop = hopPath == null ? "" : hopPath.trim();
        String normMethod = methodName == null ? "" : methodName.trim();
        String normParams = (paramTypeNames == null || paramTypeNames.isEmpty())
                ? ""
                : String.join(",", paramTypeNames);
        return normMod + "|" + normClass + "|" + normHop + "|" + normMethod + "|" + normParams;
    }

    /**
     * Maps a Java parameter or return type to its logical wire type name.
     */
    public static String logicalTypeName(Class<?> cls) {
        if (cls == null) {
            return "unknown";
        }
        if (cls == void.class || cls == Void.class) {
            return "void";
        }
        if (cls == boolean.class || cls == Boolean.class) {
            return "boolean";
        }
        if (cls == byte.class || cls == Byte.class) {
            return "byte";
        }
        if (cls == short.class || cls == Short.class) {
            return "short";
        }
        if (cls == int.class || cls == Integer.class) {
            return "int";
        }
        if (cls == long.class || cls == Long.class) {
            return "long";
        }
        if (cls == float.class || cls == Float.class) {
            return "float";
        }
        if (cls == double.class || cls == Double.class) {
            return "double";
        }
        if (cls == String.class) {
            return "string";
        }
        String name = cls.getName();
        if (DIRECTION_FQCN.equals(name)) {
            return "direction";
        }
        if (RESOURCE_LOCATION_FQCN.equals(name)) {
            return "resource_location";
        }
        if (BLOCK_POS_FQCN.equals(name)) {
            return "block_pos";
        }
        if (cls.isEnum()) {
            return "enum:" + cls.getSimpleName();
        }
        if (cls == Optional.class) {
            return "optional";
        }
        return cls.getSimpleName();
    }

    /**
     * Discovers eligible public mod methods on {@code root} (hop 0) plus up to 1 hop of
     * sub-objects returned by safe 0-arg getters (automatically unwrapping {@link Optional}).
     */
    public static List<DiscoveredMethod> discoverOnObject(String modId, Object root, int maxMethods) {
        if (root == null) {
            return List.of();
        }
        int limit = Math.clamp(maxMethods, 1, MAX_DISCOVER_METHODS);
        Class<?> rootClass = root.getClass();
        if (!isAllowedModClass(rootClass)) {
            return List.of();
        }

        List<DiscoveredMethod> results = new ArrayList<>();
        Set<String> seenKeys = new HashSet<>();

        // Hop 0 methods
        collectMethodsOnTarget(modId, root, "", seenKeys, results, limit);

        // Hop 1: safe 0-arg getters returning Optional or an allowed mod class
        if (results.size() < limit) {
            List<Method> hopGetters = collectCandidateHopGetters(rootClass);
            for (Method getter : hopGetters) {
                if (results.size() >= limit) {
                    break;
                }
                Object sub = invokeHopGetterSafely(root, getter);
                if (sub == null || sub == root) {
                    continue;
                }
                if (!isAllowedModClass(sub.getClass())) {
                    continue;
                }
                collectMethodsOnTarget(modId, sub, getter.getName(), seenKeys, results, limit);
            }
        }

        return List.copyOf(results);
    }

    private static void collectMethodsOnTarget(
            String modId,
            Object target,
            String hopPath,
            Set<String> seenKeys,
            List<DiscoveredMethod> results,
            int limit
    ) {
        Class<?> targetClass = target.getClass();
        if (!isAllowedModClass(targetClass)) {
            return;
        }
        Method[] methods = targetClass.getMethods();
        List<Method> sorted = new ArrayList<>(methods.length);
        for (Method m : methods) {
            sorted.add(m);
        }
        sorted.sort(Comparator.comparing(Method::getName)
                .thenComparingInt(Method::getParameterCount)
                .thenComparing(m -> m.getDeclaringClass().getName()));

        for (Method m : sorted) {
            if (results.size() >= limit) {
                return;
            }
            if (!isEligibleCallableMethod(m)) {
                continue;
            }
            // Skip Optional<ModObject> or raw mod-object getters from direct listing; they are traversed as hops.
            if (m.getParameterCount() == 0 && m.getReturnType() == Optional.class) {
                Class<?> inner = extractOptionalTypeArg(m.getGenericReturnType());
                if (inner != null && !isAllowedValueParamType(inner)) {
                    continue;
                }
            }

            List<String> paramTypes = new ArrayList<>(m.getParameterCount());
            Map<String, List<String>> enumValues = new LinkedHashMap<>();
            Class<?>[] params = m.getParameterTypes();
            for (int i = 0; i < params.length; i++) {
                Class<?> p = params[i];
                paramTypes.add(logicalTypeName(p));
                if (p.isEnum()) {
                    enumValues.put(String.valueOf(i), enumConstantNames(p));
                } else if (DIRECTION_FQCN.equals(p.getName())) {
                    enumValues.put(String.valueOf(i), List.of("down", "up", "north", "south", "west", "east"));
                }
            }

            String dedupeKey = hopPath + "|" + m.getName() + "|" + String.join(",", paramTypes);
            if (!seenKeys.add(dedupeKey)) {
                continue;
            }

            boolean readOnly = isReadOnlyGetter(m);
            boolean cheatWarning = !readOnly && isSuspectedCheatMutator(m.getName());
            String returnTypeName = describeReturnType(m);
            String sig = canonicalSignature(modId, targetClass.getName(), hopPath, m.getName(), paramTypes);

            results.add(new DiscoveredMethod(
                    sig,
                    modId,
                    targetClass.getName(),
                    hopPath,
                    m.getName(),
                    hopPath.isEmpty() ? m.getName() : hopPath + "." + m.getName(),
                    List.copyOf(paramTypes),
                    Map.copyOf(enumValues),
                    returnTypeName,
                    readOnly,
                    cheatWarning
            ));
        }
    }

    private static List<Method> collectCandidateHopGetters(Class<?> rootClass) {
        List<Method> getters = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        Method[] methods = rootClass.getMethods();
        List<Method> sorted = new ArrayList<>(methods.length);
        for (Method m : methods) {
            sorted.add(m);
        }
        sorted.sort(Comparator.comparing(Method::getName));

        for (Method m : sorted) {
            int mods = m.getModifiers();
            if (!Modifier.isPublic(mods) || Modifier.isStatic(mods) || m.isBridge() || m.isSynthetic()) {
                continue;
            }
            if (m.getParameterCount() != 0) {
                continue;
            }
            if (!isAllowedModClass(m.getDeclaringClass())) {
                continue;
            }
            if (!isSafeGetterName(m.getName())) {
                continue;
            }
            Class<?> ret = m.getReturnType();
            boolean isOptional = ret == Optional.class;
            boolean isAllowedSub = isAllowedModClass(ret);
            if (!isOptional && !isAllowedSub) {
                continue;
            }
            if (isOptional) {
                Class<?> inner = extractOptionalTypeArg(m.getGenericReturnType());
                if (inner != null && isAllowedValueParamType(inner)) {
                    // Optional of a value type is not a hop sub-object
                    continue;
                }
            }
            if (seenNames.add(m.getName())) {
                getters.add(m);
            }
        }
        return getters;
    }

    private static Object invokeHopGetterSafely(Object root, Method getter) {
        try {
            Object raw = getter.invoke(root);
            if (raw instanceof Optional<?> opt) {
                return opt.orElse(null);
            }
            return raw;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isEligibleCallableMethod(Method m) {
        int mods = m.getModifiers();
        if (!Modifier.isPublic(mods) || Modifier.isStatic(mods) || m.isBridge() || m.isSynthetic()) {
            return false;
        }
        // Crucial anti-RCE check: declaring class must be an allowed mod class
        if (!isAllowedModClass(m.getDeclaringClass())) {
            return false;
        }
        for (Class<?> param : m.getParameterTypes()) {
            if (!isAllowedValueParamType(param)) {
                return false;
            }
        }
        if (!isAllowedReturnType(m.getReturnType())) {
            return false;
        }
        if (m.getReturnType() == Optional.class) {
            Class<?> inner = extractOptionalTypeArg(m.getGenericReturnType());
            if (inner != null && !isAllowedValueParamType(inner) && !isAllowedModClass(inner)) {
                return false;
            }
        }
        return true;
    }

    private static String describeReturnType(Method m) {
        Class<?> ret = m.getReturnType();
        if (ret == Optional.class) {
            Class<?> inner = extractOptionalTypeArg(m.getGenericReturnType());
            return inner != null ? "optional<" + logicalTypeName(inner) + ">" : "optional";
        }
        return logicalTypeName(ret);
    }

    private static Class<?> extractOptionalTypeArg(Type genericType) {
        if (genericType instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            if (args.length == 1 && args[0] instanceof Class<?> cls) {
                return cls;
            }
        }
        return null;
    }

    private static List<String> enumConstantNames(Class<?> enumClass) {
        Object[] constants = enumClass.getEnumConstants();
        if (constants == null || constants.length == 0) {
            return List.of();
        }
        List<String> names = new ArrayList<>(constants.length);
        for (Object c : constants) {
            if (c instanceof Enum<?> e) {
                names.add(e.name());
            }
        }
        return List.copyOf(names);
    }

    /**
     * Resolves a target object (hop 0 or hop 1) and eligible method strictly enforcing
     * {@link #isAllowedModClass(Class)} on root, sub-object, and method declaring class.
     */
    public static ResolveResult resolveMethod(
            String modId,
            Object root,
            String hopPath,
            String methodName,
            List<String> optionalParamTypes,
            List<Object> rawArgs
    ) {
        if (root == null) {
            return ResolveResult.fail("no_target", "Target object is null");
        }
        if (!isAllowedModClass(root.getClass())) {
            return ResolveResult.fail("blocked_class", "Class '" + root.getClass().getName() + "' is blocked by ModApiPolicy");
        }
        if (methodName == null || methodName.isBlank()) {
            return ResolveResult.fail("invalid_method", "method must not be blank");
        }

        String normHop = hopPath == null ? "" : hopPath.trim();
        String normMethod = methodName.trim();
        List<Object> args = rawArgs == null ? List.of() : rawArgs;

        Object target = root;
        if (!normHop.isEmpty()) {
            Method hopGetter = findHopGetter(root.getClass(), normHop);
            if (hopGetter == null) {
                return ResolveResult.fail("hop_getter_not_found", "Safe 0-arg hop getter '" + normHop + "' not found or blocked");
            }
            target = invokeHopGetterSafely(root, hopGetter);
            if (target == null) {
                return ResolveResult.fail("hop_target_null", "Hop getter '" + normHop + "' returned null or empty Optional");
            }
            if (!isAllowedModClass(target.getClass())) {
                return ResolveResult.fail("blocked_class", "Hop target class '" + target.getClass().getName() + "' is blocked by ModApiPolicy");
            }
        }

        List<Method> candidates = new ArrayList<>();
        Set<String> seenParamSigs = new HashSet<>();
        for (Method m : target.getClass().getMethods()) {
            if (!m.getName().equals(normMethod)) {
                continue;
            }
            if (!isEligibleCallableMethod(m)) {
                continue;
            }
            if (m.getParameterCount() != args.size()) {
                continue;
            }
            List<String> paramTypes = paramTypeNames(m);
            if (optionalParamTypes != null && !optionalParamTypes.isEmpty()) {
                if (!matchesParamTypes(paramTypes, optionalParamTypes)) {
                    continue;
                }
            }
            String key = String.join(",", paramTypes);
            if (seenParamSigs.add(key)) {
                candidates.add(m);
            }
        }

        if (candidates.isEmpty()) {
            return ResolveResult.fail(
                    "method_not_found",
                    "No eligible method '" + normMethod + "' with " + args.size() + " allowed value argument(s) on " + target.getClass().getName()
            );
        }

        Method chosen;
        if (candidates.size() == 1) {
            chosen = candidates.get(0);
        } else {
            chosen = pickBestOverload(candidates, args);
            if (chosen == null) {
                return ResolveResult.fail(
                        "ambiguous_overload",
                        "Multiple overloads match '" + normMethod + "' with " + args.size() + " argument(s); pass param_types to disambiguate"
                );
            }
        }

        List<String> paramTypes = paramTypeNames(chosen);
        boolean readOnly = isReadOnlyGetter(chosen);
        boolean cheatWarning = !readOnly && isSuspectedCheatMutator(chosen.getName());
        String sig = canonicalSignature(modId, target.getClass().getName(), normHop, chosen.getName(), paramTypes);

        return ResolveResult.ok(new ResolvedInvocation(
                sig,
                modId,
                target,
                target.getClass().getName(),
                normHop,
                chosen,
                List.copyOf(paramTypes),
                readOnly,
                cheatWarning
        ));
    }

    /**
     * Convenience wrapper combining {@link #resolveMethod} and {@link #invokeResolved}.
     */
    public static InvokeResult invokeOnObject(
            String modId,
            Object root,
            String hopPath,
            String methodName,
            List<String> optionalParamTypes,
            List<Object> rawArgs,
            ValueConverter converter
    ) {
        ResolveResult resolved = resolveMethod(modId, root, hopPath, methodName, optionalParamTypes, rawArgs);
        if (!resolved.ok()) {
            return InvokeResult.fail(resolved.errorCode(), resolved.message());
        }
        return invokeResolved(resolved.invocation(), rawArgs, converter);
    }

    /**
     * Converts value arguments and invokes a previously resolved and policy-checked method.
     */
    public static InvokeResult invokeResolved(
            ResolvedInvocation resolved,
            List<Object> rawArgs,
            ValueConverter converter
    ) {
        if (resolved == null) {
            return InvokeResult.fail("invalid_invocation", "Resolved invocation is null");
        }
        if (!isAllowedModClass(resolved.target().getClass()) || !isAllowedModClass(resolved.method().getDeclaringClass())) {
            return InvokeResult.fail("blocked_class", "Target or declaring class is blocked by ModApiPolicy");
        }
        List<Object> args = rawArgs == null ? List.of() : rawArgs;
        Class<?>[] paramTypes = resolved.method().getParameterTypes();
        if (args.size() != paramTypes.length) {
            return InvokeResult.fail("argument_count_mismatch", "Expected " + paramTypes.length + " argument(s), got " + args.size());
        }

        Object[] converted = new Object[paramTypes.length];
        ValueConverter effectiveConverter = converter != null ? converter : ValueConverter.NOOP;
        for (int i = 0; i < paramTypes.length; i++) {
            try {
                converted[i] = convertArg(args.get(i), paramTypes[i], effectiveConverter);
            } catch (IllegalArgumentException e) {
                return InvokeResult.fail("invalid_argument", "Argument #" + i + ": " + e.getMessage());
            }
        }

        try {
            Object rawReturn = resolved.method().invoke(resolved.target(), converted);
            Object sanitized = sanitizeReturnValue(rawReturn, 0);
            return InvokeResult.ok(resolved.signature(), resolved.readOnly(), resolved.cheatWarning(), sanitized);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            String msg = cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
            return InvokeResult.fail("invocation_failed", cause.getClass().getSimpleName() + ": " + msg);
        }
    }

    private static Method findHopGetter(Class<?> rootClass, String getterName) {
        for (Method m : collectCandidateHopGetters(rootClass)) {
            if (m.getName().equals(getterName)) {
                return m;
            }
        }
        return null;
    }

    private static List<String> paramTypeNames(Method m) {
        Class<?>[] params = m.getParameterTypes();
        List<String> names = new ArrayList<>(params.length);
        for (Class<?> p : params) {
            names.add(logicalTypeName(p));
        }
        return names;
    }

    private static boolean matchesParamTypes(List<String> actual, List<String> requested) {
        if (actual.size() != requested.size()) {
            return false;
        }
        for (int i = 0; i < actual.size(); i++) {
            String a = actual.get(i).toLowerCase(Locale.ROOT);
            String r = requested.get(i) == null ? "" : requested.get(i).trim().toLowerCase(Locale.ROOT);
            if (!a.equals(r) && !a.endsWith(":" + r)) {
                return false;
            }
        }
        return true;
    }

    private static Method pickBestOverload(List<Method> candidates, List<Object> args) {
        Method best = null;
        int bestScore = -1;
        boolean tied = false;

        for (Method m : candidates) {
            int score = scoreOverload(m.getParameterTypes(), args);
            if (score < 0) {
                continue;
            }
            if (score > bestScore) {
                best = m;
                bestScore = score;
                tied = false;
            } else if (score == bestScore) {
                tied = true;
            }
        }
        return tied ? null : best;
    }

    private static int scoreOverload(Class<?>[] paramTypes, List<Object> args) {
        int score = 0;
        for (int i = 0; i < paramTypes.length; i++) {
            Object arg = args.get(i);
            Class<?> target = paramTypes[i];
            if (arg == null) {
                if (target.isPrimitive()) {
                    return -1;
                }
                score += 1;
                continue;
            }
            if (target == boolean.class || target == Boolean.class) {
                if (arg instanceof Boolean) {
                    score += 4;
                } else {
                    return -1;
                }
            } else if (isNumericType(target)) {
                if (arg instanceof Number) {
                    if (isFloatingType(target) && (arg instanceof Double || arg instanceof Float)) {
                        score += 4;
                    } else if (!isFloatingType(target) && (arg instanceof Integer || arg instanceof Long || arg instanceof Short || arg instanceof Byte)) {
                        score += 4;
                    } else {
                        score += 2;
                    }
                } else {
                    return -1;
                }
            } else if (target == String.class) {
                if (arg instanceof String) {
                    score += 4;
                } else {
                    return -1;
                }
            } else if (target.isEnum()) {
                if (arg instanceof String s && findEnumConstant(target, s) != null) {
                    score += 4;
                } else {
                    return -1;
                }
            } else if (DIRECTION_FQCN.equals(target.getName()) || RESOURCE_LOCATION_FQCN.equals(target.getName())) {
                if (arg instanceof String) {
                    score += 3;
                } else {
                    return -1;
                }
            } else if (BLOCK_POS_FQCN.equals(target.getName())) {
                if (arg instanceof Map<?, ?>) {
                    score += 3;
                } else {
                    return -1;
                }
            } else {
                return -1;
            }
        }
        return score;
    }

    private static Object convertArg(Object raw, Class<?> target, ValueConverter converter) {
        if (raw == null) {
            if (target.isPrimitive()) {
                throw new IllegalArgumentException("null is not allowed for primitive type " + target.getSimpleName());
            }
            return null;
        }
        if (target == boolean.class || target == Boolean.class) {
            if (raw instanceof Boolean b) {
                return b;
            }
            if (raw instanceof String s) {
                if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
            }
            throw new IllegalArgumentException("expected boolean, got " + raw.getClass().getSimpleName());
        }
        if (isNumericType(target)) {
            if (!(raw instanceof Number num)) {
                throw new IllegalArgumentException("expected number for " + target.getSimpleName() + ", got " + raw.getClass().getSimpleName());
            }
            if (target == byte.class || target == Byte.class) return num.byteValue();
            if (target == short.class || target == Short.class) return num.shortValue();
            if (target == int.class || target == Integer.class) return num.intValue();
            if (target == long.class || target == Long.class) return num.longValue();
            if (target == float.class || target == Float.class) return num.floatValue();
            if (target == double.class || target == Double.class) return num.doubleValue();
        }
        if (target == String.class) {
            return String.valueOf(raw);
        }
        String targetName = target.getName();
        if (DIRECTION_FQCN.equals(targetName)) {
            Object dir = converter.toDirection(raw);
            if (dir == null) {
                throw new IllegalArgumentException("invalid Direction value: " + raw);
            }
            return dir;
        }
        if (RESOURCE_LOCATION_FQCN.equals(targetName)) {
            Object rl = converter.toResourceLocation(raw);
            if (rl == null) {
                throw new IllegalArgumentException("invalid ResourceLocation value: " + raw);
            }
            return rl;
        }
        if (BLOCK_POS_FQCN.equals(targetName)) {
            Object pos = converter.toBlockPos(raw);
            if (pos == null) {
                throw new IllegalArgumentException("invalid BlockPos value: " + raw + " (expected {x, y, z})");
            }
            return pos;
        }
        if (target.isEnum()) {
            if (raw.getClass() == target) {
                return raw;
            }
            if (raw instanceof String s) {
                Object constant = findEnumConstant(target, s);
                if (constant != null) {
                    return constant;
                }
                throw new IllegalArgumentException(
                        "unknown enum constant '" + s + "' for " + target.getSimpleName() + " (valid: " + enumConstantNames(target) + ")"
                );
            }
            throw new IllegalArgumentException("expected enum string for " + target.getSimpleName());
        }
        throw new IllegalArgumentException("unsupported parameter type " + targetName);
    }

    private static Object findEnumConstant(Class<?> enumClass, String name) {
        String trimmed = name.trim();
        Object[] constants = enumClass.getEnumConstants();
        if (constants == null) {
            return null;
        }
        for (Object c : constants) {
            if (c instanceof Enum<?> e && e.name().equalsIgnoreCase(trimmed)) {
                return e;
            }
        }
        return null;
    }

    private static boolean isNumericType(Class<?> cls) {
        return cls == byte.class || cls == Byte.class
                || cls == short.class || cls == Short.class
                || cls == int.class || cls == Integer.class
                || cls == long.class || cls == Long.class
                || cls == float.class || cls == Float.class
                || cls == double.class || cls == Double.class;
    }

    private static boolean isFloatingType(Class<?> cls) {
        return cls == float.class || cls == Float.class || cls == double.class || cls == Double.class;
    }

    /**
     * Converts an arbitrary return value into a bounded, JSON-safe value so raw JVM or mod
     * object instances never escape the bridge.
     */
    public static Object sanitizeReturnValue(Object value, int depth) {
        if (value == null) {
            return null;
        }
        if (depth >= MAX_SANITIZE_DEPTH) {
            return truncate(value.getClass().getSimpleName());
        }
        if (value instanceof Boolean || value instanceof Number) {
            return value;
        }
        if (value instanceof String s) {
            return truncate(s);
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        if (value instanceof Optional<?> opt) {
            return opt.map(v -> sanitizeReturnValue(v, depth + 1)).orElse(null);
        }
        String className = value.getClass().getName();
        if (DIRECTION_FQCN.equals(className) || RESOURCE_LOCATION_FQCN.equals(className) || BLOCK_POS_FQCN.equals(className)) {
            return truncate(value.toString());
        }
        if (value instanceof Collection<?> col) {
            List<Object> out = new ArrayList<>(Math.min(col.size(), MAX_SANITIZE_ELEMENTS));
            int count = 0;
            for (Object item : col) {
                if (count++ >= MAX_SANITIZE_ELEMENTS) {
                    break;
                }
                out.add(sanitizeReturnValue(item, depth + 1));
            }
            return out;
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            int count = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (count++ >= MAX_SANITIZE_ELEMENTS) {
                    break;
                }
                out.put(truncate(String.valueOf(entry.getKey())), sanitizeReturnValue(entry.getValue(), depth + 1));
            }
            return out;
        }
        return truncate("<" + value.getClass().getSimpleName() + ">");
    }

    private static String truncate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= MAX_SANITIZE_STRING_LENGTH ? s : s.substring(0, MAX_SANITIZE_STRING_LENGTH);
    }

    /**
     * Platform adapter for converting JSON values to Minecraft value types
     * ({@code Direction}, {@code ResourceLocation}, {@code BlockPos}) without pulling
     * Minecraft imports into {@link ModApiPolicy}.
     */
    public interface ValueConverter {
        ValueConverter NOOP = new ValueConverter() {
            @Override
            public Object toDirection(Object raw) {
                return null;
            }

            @Override
            public Object toResourceLocation(Object raw) {
                return null;
            }

            @Override
            public Object toBlockPos(Object raw) {
                return null;
            }
        };

        Object toDirection(Object raw);

        Object toResourceLocation(Object raw);

        Object toBlockPos(Object raw);
    }

    public record DiscoveredMethod(
            String signature,
            String modId,
            String targetClass,
            String hopPath,
            String methodName,
            String displayName,
            List<String> paramTypes,
            Map<String, List<String>> enumValues,
            String returnType,
            boolean readOnly,
            boolean cheatWarning
    ) {
        public Map<String, Object> toMap(boolean approved) {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("signature", signature);
            map.put("mod_id", modId);
            map.put("target_class", targetClass);
            map.put("hop_path", hopPath);
            map.put("method", methodName);
            map.put("display_name", displayName);
            map.put("param_types", paramTypes);
            if (!enumValues.isEmpty()) {
                map.put("enum_values", enumValues);
            }
            map.put("return_type", returnType);
            map.put("read_only", readOnly);
            map.put("approved", approved);
            map.put("cheat_warning", cheatWarning);
            return map;
        }
    }

    public record ResolvedInvocation(
            String signature,
            String modId,
            Object target,
            String targetClass,
            String hopPath,
            Method method,
            List<String> paramTypes,
            boolean readOnly,
            boolean cheatWarning
    ) {
        public String displayName() {
            return hopPath.isEmpty() ? method.getName() : hopPath + "." + method.getName();
        }
    }

    public record ResolveResult(boolean ok, String errorCode, String message, ResolvedInvocation invocation) {
        static ResolveResult ok(ResolvedInvocation invocation) {
            return new ResolveResult(true, null, null, invocation);
        }

        static ResolveResult fail(String errorCode, String message) {
            return new ResolveResult(false, errorCode, message, null);
        }
    }

    public record InvokeResult(
            boolean ok,
            String errorCode,
            String message,
            String signature,
            boolean readOnly,
            boolean cheatWarning,
            Object returnValue
    ) {
        static InvokeResult ok(String signature, boolean readOnly, boolean cheatWarning, Object returnValue) {
            return new InvokeResult(true, null, null, signature, readOnly, cheatWarning, returnValue);
        }

        static InvokeResult fail(String errorCode, String message) {
            return new InvokeResult(false, errorCode, message, null, false, false, null);
        }
    }
}

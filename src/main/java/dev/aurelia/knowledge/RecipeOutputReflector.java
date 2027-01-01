package dev.aurelia.knowledge;

import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Fallback reflective result extraction for modded recipes whose
 * {@code getResultItem(RegistryAccess)} returns an empty stack (for example EnderIO machine
 * recipes exposing {@code getResultStacks(RegistryAccess)} or {@code output()}, Mekanism machine
 * recipes exposing {@code getMainOutputDefinition()}, AE2 disassembly/upgrade recipes exposing
 * {@code getCellDisassemblyItems()} or {@code getResultCell()}, and Oritech recipes exposing
 * {@code getResults()}).
 * Pure Java with no Minecraft runtime dependencies.
 */
public final class RecipeOutputReflector {

    private static final int MAX_DEPTH = 4;
    private static final int MAX_RESULTS = 16;

    private static final Set<String> EXCLUDED_NAME_FRAGMENTS = Set.of(
            "remaining", "toast", "ingredient", "input"
    );

    private static final List<String> UNWRAP_NAME_FRAGMENTS = List.of(
            "itemstack", "stack", "result", "drops", "value", "left", "right"
    );

    private static final Map<Class<?>, List<Method>> ROOT_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, List<Field>> FIELD_CACHE = new ConcurrentHashMap<>();
    private static final Map<Class<?>, List<Method>> UNWRAP_CACHE = new ConcurrentHashMap<>();

    private RecipeOutputReflector() {
    }

    /**
     * Collects leaf result objects from {@code recipe} using alternative accessors when the
     * standard recipe result path yields nothing.
     */
    public static List<Object> collect(
            @Nullable Object recipe,
            @Nullable Object registryAccess,
            Predicate<Object> isLeaf
    ) {
        if (recipe == null || isLeaf == null) {
            return List.of();
        }
        List<Object> out = new ArrayList<>();
        for (Method method : candidateMethods(recipe.getClass())) {
            Object value;
            try {
                if (method.getParameterCount() == 0) {
                    value = method.invoke(recipe);
                } else {
                    if (registryAccess == null || !method.getParameterTypes()[0].isInstance(registryAccess)) {
                        continue;
                    }
                    value = method.invoke(recipe, registryAccess);
                }
            } catch (Throwable ignored) {
                continue;
            }
            collectValue(value, registryAccess, isLeaf, out, 0);
            if (out.size() >= MAX_RESULTS) {
                return dedupe(out);
            }
        }
        if (out.isEmpty()) {
            collectFromFields(recipe, registryAccess, isLeaf, out);
        }
        return dedupe(out);
    }

    private static List<Object> dedupe(List<Object> values) {
        List<Object> unique = new ArrayList<>(values.size());
        for (Object value : values) {
            boolean seen = false;
            for (Object existing : unique) {
                if (existing == value || existing.equals(value)) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                unique.add(value);
            }
        }
        return List.copyOf(unique);
    }

    private static void collectFromFields(
            Object recipe,
            @Nullable Object registryAccess,
            Predicate<Object> isLeaf,
            List<Object> out
    ) {
        for (Field field : candidateFields(recipe.getClass())) {
            try {
                field.setAccessible(true);
                collectValue(field.get(recipe), registryAccess, isLeaf, out, 0);
            } catch (Throwable ignored) {
            }
            if (out.size() >= MAX_RESULTS) {
                return;
            }
        }
    }

    private static void collectValue(
            @Nullable Object value,
            @Nullable Object registryAccess,
            Predicate<Object> isLeaf,
            List<Object> out,
            int depth
    ) {
        if (value == null || out.size() >= MAX_RESULTS || depth > MAX_DEPTH) {
            return;
        }
        if (isLeaf.test(value)) {
            out.add(value);
            return;
        }
        if (value instanceof Optional<?> optional) {
            optional.ifPresent(v -> collectValue(v, registryAccess, isLeaf, out, depth + 1));
            return;
        }
        if (value instanceof Map<?, ?> map) {
            int seen = 0;
            for (Object key : map.keySet()) {
                collectValue(key, registryAccess, isLeaf, out, depth + 1);
                if (++seen >= MAX_RESULTS || out.size() >= MAX_RESULTS) {
                    return;
                }
            }
            return;
        }
        if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                collectValue(item, registryAccess, isLeaf, out, depth + 1);
                if (out.size() >= MAX_RESULTS) {
                    return;
                }
            }
            return;
        }
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                collectValue(item, registryAccess, isLeaf, out, depth + 1);
                if (out.size() >= MAX_RESULTS) {
                    return;
                }
            }
            return;
        }
        if (value.getClass().isArray()) {
            int length = Math.min(Array.getLength(value), MAX_RESULTS);
            for (int i = 0; i < length; i++) {
                collectValue(Array.get(value, i), registryAccess, isLeaf, out, depth + 1);
            }
            return;
        }
        if (depth >= MAX_DEPTH) {
            return;
        }
        for (Method method : unwrapMethods(value.getClass())) {
            Object unwrapped;
            try {
                unwrapped = method.invoke(value);
            } catch (Throwable ignored) {
                continue;
            }
            if (unwrapped == null || unwrapped == value) {
                continue;
            }
            int before = out.size();
            collectValue(unwrapped, registryAccess, isLeaf, out, depth + 1);
            if (out.size() > before) {
                return;
            }
        }
    }

    private static boolean isResultAccessorName(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String excluded : EXCLUDED_NAME_FRAGMENTS) {
            if (lower.contains(excluded)) {
                return false;
            }
        }
        return lower.contains("result")
                || lower.contains("output")
                || lower.contains("drop")
                || lower.contains("product")
                || lower.contains("disassembly")
                || lower.contains("upgraded");
    }

    private static boolean isUnwrapName(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        for (String fragment : UNWRAP_NAME_FRAGMENTS) {
            if (lower.contains(fragment)) {
                return true;
            }
        }
        return lower.equals("item") || lower.equals("getitem") || lower.equals("copy");
    }

    private static boolean hasUsableReturnType(Method method) {
        Class<?> returnType = method.getReturnType();
        return returnType != Void.TYPE
                && returnType != Boolean.TYPE
                && returnType != Character.TYPE
                && !returnType.isPrimitive()
                && !CharSequence.class.isAssignableFrom(returnType);
    }

    private static int methodPriority(Method method) {
        int params = method.getParameterCount();
        String name = method.getName().toLowerCase(java.util.Locale.ROOT);
        int base = params == 0 ? 0 : 10;
        if (name.contains("result")) {
            return base + 0;
        }
        if (name.contains("output")) {
            return base + 1;
        }
        if (name.contains("drop")) {
            return base + 2;
        }
        if (name.contains("disassembly")) {
            return base + 3;
        }
        if (name.contains("upgraded")) {
            return base + 4;
        }
        return base + 5;
    }

    private static List<Method> candidateMethods(Class<?> recipeClass) {
        return ROOT_CACHE.computeIfAbsent(recipeClass, cls -> {
            List<Method> methods = new ArrayList<>();
            for (Method method : cls.getMethods()) {
                if (method.getDeclaringClass() == Object.class
                        || Modifier.isStatic(method.getModifiers())
                        || method.isSynthetic()
                        || method.isBridge()
                        || !hasUsableReturnType(method)) {
                    continue;
                }
                if (method.getParameterCount() > 1) {
                    continue;
                }
                if (!isResultAccessorName(method.getName())) {
                    continue;
                }
                makeAccessible(method);
                methods.add(method);
            }
            methods.sort(Comparator.comparingInt(RecipeOutputReflector::methodPriority)
                    .thenComparing(Method::getName));
            return List.copyOf(methods);
        });
    }

    private static List<Field> candidateFields(Class<?> recipeClass) {
        return FIELD_CACHE.computeIfAbsent(recipeClass, cls -> {
            List<Field> fields = new ArrayList<>();
            Class<?> current = cls;
            int levels = 0;
            while (current != null && current != Object.class && levels < 3) {
                for (Field field : current.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())
                            || field.isSynthetic()
                            || !isResultAccessorName(field.getName())) {
                        continue;
                    }
                    trySetAccessible(field);
                    fields.add(field);
                }
                current = current.getSuperclass();
                levels++;
            }
            return List.copyOf(fields);
        });
    }

    private static List<Method> unwrapMethods(Class<?> valueClass) {
        return UNWRAP_CACHE.computeIfAbsent(valueClass, cls -> {
            List<Method> methods = new ArrayList<>();
            for (Method method : cls.getMethods()) {
                if (method.getDeclaringClass() == Object.class
                        || Modifier.isStatic(method.getModifiers())
                        || method.isSynthetic()
                        || method.isBridge()
                        || method.getParameterCount() != 0
                        || !hasUsableReturnType(method)
                        || !isUnwrapName(method.getName())) {
                    continue;
                }
                makeAccessible(method);
                methods.add(method);
            }
            return List.copyOf(methods);
        });
    }

    private static void makeAccessible(Method method) {
        try {
            method.trySetAccessible();
        } catch (Throwable ignored) {
        }
    }

    private static void trySetAccessible(Field field) {
        try {
            field.trySetAccessible();
        } catch (Throwable ignored) {
        }
    }
}

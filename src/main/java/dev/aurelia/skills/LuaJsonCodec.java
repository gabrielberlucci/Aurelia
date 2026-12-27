package dev.aurelia.skills;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaInteger;
import org.squiddev.cobalt.LuaNumber;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;
import org.squiddev.cobalt.Varargs;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java bidirectional converter between Cobalt {@link LuaValue}s, Gson {@link JsonElement}s,
 * and plain Java {@link Map}/{@link List} structures.
 *
 * <p>Resolves Phase 0 ambiguity #6 by tagging empty JSON arrays via a protected metatable marker
 * ({@link #createEmptyArray(LuaState)}) and treating known list keys ({@code errors}, {@code missing},
 * {@code slots}, {@code items}, {@code blocks}) as JSON arrays even when empty.
 */
public final class LuaJsonCodec {

    public static final int MAX_DEPTH = 32;
    public static final Set<String> KNOWN_LIST_FIELDS = Set.of(
            "errors", "missing", "slots", "items", "blocks", "may_place", "warnings", "tags"
    );
    private static final String EMPTY_ARRAY_MARKER_KEY = "__aurelia_json_array";

    private LuaJsonCodec() {
    }

    /**
     * Creates an empty Lua table tagged so {@link #luaToJson(LuaState, LuaValue)} always encodes it
     * as a JSON array {@code []} without polluting {@code pairs()} or {@code #t}.
     */
    public static LuaTable createEmptyArray(LuaState state) {
        LuaTable table = new LuaTable();
        LuaTable mt = new LuaTable();
        mt.rawset(EMPTY_ARRAY_MARKER_KEY, Constants.TRUE);
        mt.rawset("__metatable", ValueFactory.valueOf("aurelia_array"));
        table.setMetatable(state, mt);
        return table;
    }

    public static boolean isTaggedEmptyArray(LuaState state, LuaTable table) {
        LuaTable mt = table.getMetatable(state);
        return mt != null && mt.rawget(EMPTY_ARRAY_MARKER_KEY).toBoolean();
    }

    /**
     * Converts a Gson {@link JsonElement} into a Cobalt {@link LuaValue}.
     */
    public static LuaValue jsonToLua(LuaState state, JsonElement element) {
        return jsonToLua(state, element, 0);
    }

    private static LuaValue jsonToLua(LuaState state, JsonElement element, int depth) {
        if (element == null || element.isJsonNull() || depth > MAX_DEPTH) {
            return Constants.NIL;
        }
        if (element.isJsonPrimitive()) {
            JsonPrimitive p = element.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return ValueFactory.valueOf(p.getAsBoolean());
            }
            if (p.isNumber()) {
                double d = p.getAsDouble();
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return ValueFactory.valueOf((int) d);
                }
                return ValueFactory.valueOf(d);
            }
            return ValueFactory.valueOf(p.getAsString());
        }
        if (element.isJsonArray()) {
            JsonArray arr = element.getAsJsonArray();
            if (arr.isEmpty()) {
                return createEmptyArray(state);
            }
            LuaTable table = new LuaTable(arr.size(), 0);
            for (int i = 0; i < arr.size(); i++) {
                table.rawset(i + 1, jsonToLua(state, arr.get(i), depth + 1));
            }
            return table;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            LuaTable table = new LuaTable(0, obj.size());
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                table.rawset(entry.getKey(), jsonToLua(state, entry.getValue(), depth + 1));
            }
            return table;
        }
        return Constants.NIL;
    }

    /**
     * Converts a plain Java object ({@link Map}, {@link List}, primitives, {@link JsonElement}) into
     * a Cobalt {@link LuaValue}.
     */
    public static LuaValue javaToLua(LuaState state, Object value) {
        return javaToLua(state, value, 0);
    }

    private static LuaValue javaToLua(LuaState state, Object value, int depth) {
        if (value == null || depth > MAX_DEPTH) {
            return Constants.NIL;
        }
        if (value instanceof LuaValue lv) {
            return lv;
        }
        if (value instanceof JsonElement je) {
            return jsonToLua(state, je, depth);
        }
        if (value instanceof Boolean b) {
            return ValueFactory.valueOf(b);
        }
        if (value instanceof Integer i) {
            return ValueFactory.valueOf(i);
        }
        if (value instanceof Long l) {
            if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
                return ValueFactory.valueOf(l.intValue());
            }
            return ValueFactory.valueOf(l.doubleValue());
        }
        if (value instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                return Constants.NIL;
            }
            if (Math.floor(d) == d && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                return ValueFactory.valueOf((int) d);
            }
            return ValueFactory.valueOf(d);
        }
        if (value instanceof String s) {
            return ValueFactory.valueOf(s);
        }
        if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                return createEmptyArray(state);
            }
            LuaTable table = new LuaTable(list.size(), 0);
            for (int i = 0; i < list.size(); i++) {
                table.rawset(i + 1, javaToLua(state, list.get(i), depth + 1));
            }
            return table;
        }
        if (value instanceof Map<?, ?> map) {
            LuaTable table = new LuaTable(0, map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                LuaValue converted = javaToLua(state, entry.getValue(), depth + 1);
                if (!converted.isNil()) {
                    table.rawset(String.valueOf(entry.getKey()), converted);
                }
            }
            return table;
        }
        return ValueFactory.valueOf(value.toString());
    }

    /**
     * Converts a Cobalt {@link LuaValue} into a Gson {@link JsonElement}.
     */
    public static JsonElement luaToJson(LuaState state, LuaValue value) throws LuaError {
        Set<LuaTable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        return luaToJson(state, value, null, 0, seen);
    }

    private static JsonElement luaToJson(
            LuaState state,
            LuaValue value,
            String fieldName,
            int depth,
            Set<LuaTable> seen
    ) throws LuaError {
        if (value == null || value.isNil()) {
            return JsonNull.INSTANCE;
        }
        if (depth > MAX_DEPTH) {
            return new JsonPrimitive("<max_depth>");
        }
        switch (value.type()) {
            case Constants.TBOOLEAN -> {
                return new JsonPrimitive(value.toBoolean());
            }
            case Constants.TINT -> {
                return new JsonPrimitive(value.toInteger());
            }
            case Constants.TNUMBER -> {
                if (value instanceof LuaInteger li) {
                    return new JsonPrimitive(li.toInteger());
                }
                double d = value.toDouble();
                if (!Double.isFinite(d)) {
                    return JsonNull.INSTANCE;
                }
                if (Math.floor(d) == d && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
                    return new JsonPrimitive((long) d);
                }
                return new JsonPrimitive(d);
            }
            case Constants.TSTRING -> {
                return new JsonPrimitive(value.toString());
            }
            case Constants.TTABLE -> {
                LuaTable table = value.checkTable();
                if (!seen.add(table)) {
                    return new JsonPrimitive("<circular>");
                }
                try {
                    return tableToJson(state, table, fieldName, depth, seen);
                } finally {
                    seen.remove(table);
                }
            }
            default -> {
                return new JsonPrimitive("<" + value.typeName() + ">");
            }
        }
    }

    private static JsonElement tableToJson(
            LuaState state,
            LuaTable table,
            String fieldName,
            int depth,
            Set<LuaTable> seen
    ) throws LuaError {
        List<Map.Entry<LuaValue, LuaValue>> entries = new ArrayList<>();
        LuaValue key = Constants.NIL;
        while (true) {
            Varargs next = table.next(key);
            key = next.first();
            if (key.isNil()) {
                break;
            }
            entries.add(Map.entry(key, next.arg(2)));
        }

        if (entries.isEmpty()) {
            if (isTaggedEmptyArray(state, table)
                    || (fieldName != null && KNOWN_LIST_FIELDS.contains(fieldName))) {
                return new JsonArray();
            }
            return new JsonObject();
        }

        // Determine whether table is a contiguous 1..N integer-keyed array.
        boolean allPositiveInts = true;
        int maxIdx = 0;
        for (Map.Entry<LuaValue, LuaValue> e : entries) {
            LuaValue k = e.getKey();
            if (k instanceof LuaNumber) {
                double d = k.toDouble();
                if (Double.isFinite(d) && Math.floor(d) == d && d >= 1 && d <= entries.size()) {
                    maxIdx = Math.max(maxIdx, (int) d);
                    continue;
                }
            }
            allPositiveInts = false;
            break;
        }

        if (allPositiveInts && maxIdx == entries.size()) {
            JsonArray arr = new JsonArray();
            for (int i = 1; i <= maxIdx; i++) {
                arr.add(luaToJson(state, table.rawget(i), null, depth + 1, seen));
            }
            return arr;
        }

        JsonObject obj = new JsonObject();
        for (Map.Entry<LuaValue, LuaValue> e : entries) {
            String keyStr = e.getKey().toString();
            obj.add(keyStr, luaToJson(state, e.getValue(), keyStr, depth + 1, seen));
        }
        return obj;
    }

    /**
     * Converts a Gson {@link JsonElement} into plain Java {@link Map}/{@link List}/primitives for
     * {@code BridgeState} and {@code EventQueue} payloads.
     */
    public static Object jsonElementToJava(JsonElement elem) {
        if (elem == null || elem.isJsonNull()) {
            return null;
        }
        if (elem.isJsonPrimitive()) {
            JsonPrimitive p = elem.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return p.getAsBoolean();
            }
            if (p.isNumber()) {
                double d = p.getAsDouble();
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return (int) d;
                }
                if (Double.isFinite(d) && Math.floor(d) == d && d >= Long.MIN_VALUE && d <= Long.MAX_VALUE) {
                    return p.getAsLong();
                }
                return d;
            }
            return p.getAsString();
        }
        if (elem.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            for (JsonElement child : elem.getAsJsonArray()) {
                list.add(jsonElementToJava(child));
            }
            return list;
        }
        if (elem.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : elem.getAsJsonObject().entrySet()) {
                map.put(entry.getKey(), jsonElementToJava(entry.getValue()));
            }
            return map;
        }
        return elem.toString();
    }

    public static Object luaToJava(LuaState state, LuaValue value) throws LuaError {
        return jsonElementToJava(luaToJson(state, value));
    }
}

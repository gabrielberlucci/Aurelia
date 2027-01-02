package dev.aurelia.skills;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Single pure-Java source of truth for every {@code host.*} binding exposed to Lua skills.
 * The catalog is served by {@code GET /skills/host_api} and enforced against
 * {@link LuaSandboxEngine}'s actual registered bindings by a 100% parity unit test.
 */
public final class SkillHostApiCatalog {

    public static final String API_VERSION = "2.0";

    public static final Set<String> CATEGORIES = Set.of(
            "utility", "world", "storage", "movement", "actions", "crafting",
            "knowledge", "mod_api", "state"
    );

    public record Param(
            String name,
            String type,
            boolean required,
            Object defaultValue,
            String constraints
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("type", type);
            map.put("required", required);
            map.put("default", defaultValue);
            map.put("constraints", constraints);
            return map;
        }
    }

    public record ReturnField(
            String name,
            String type,
            String description
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("type", type);
            map.put("description", description);
            return map;
        }
    }

    public record MethodSpec(
            String name,
            String category,
            boolean yielding,
            String signature,
            String summary,
            List<Param> params,
            List<ReturnField> returns,
            List<String> errors,
            String example
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("category", category);
            map.put("yielding", yielding);
            map.put("signature", signature);
            map.put("summary", summary);
            List<Map<String, Object>> paramMaps = new ArrayList<>(params.size());
            for (Param param : params) {
                paramMaps.add(param.toMap());
            }
            map.put("params", paramMaps);
            List<Map<String, Object>> returnMaps = new ArrayList<>(returns.size());
            for (ReturnField field : returns) {
                returnMaps.add(field.toMap());
            }
            map.put("returns", returnMaps);
            map.put("errors", errors);
            map.put("example", example);
            return map;
        }
    }

    private static final List<MethodSpec> METHODS = buildMethods();

    private SkillHostApiCatalog() {
    }

    public static List<MethodSpec> methods() {
        return METHODS;
    }

    /**
     * Full callable method names including the {@code host.} prefix.
     */
    public static Set<String> methodNames() {
        Set<String> out = new LinkedHashSet<>();
        for (MethodSpec method : METHODS) {
            out.add(method.name());
        }
        return Set.copyOf(out);
    }

    /**
     * Bare method names (without the {@code host.} prefix), used by static validation.
     */
    public static Set<String> shortMethodNames() {
        Set<String> out = new LinkedHashSet<>();
        for (MethodSpec method : METHODS) {
            out.add(method.name().startsWith("host.")
                    ? method.name().substring("host.".length())
                    : method.name());
        }
        return Set.copyOf(out);
    }

    public static boolean isValidCategory(String category) {
        return category != null && CATEGORIES.contains(category.trim().toLowerCase(Locale.ROOT));
    }

    public static Map<String, Object> response(String categoryFilter, String methodFilter) {
        String categoryNorm = categoryFilter != null && !categoryFilter.isBlank()
                ? categoryFilter.trim().toLowerCase(Locale.ROOT)
                : null;
        String methodNorm = normalizeMethodFilter(methodFilter);
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (MethodSpec spec : METHODS) {
            if (categoryNorm != null && !spec.category().equals(categoryNorm)) {
                continue;
            }
            if (methodNorm != null && !normalizeMethodFilter(spec.name()).equals(methodNorm)) {
                continue;
            }
            filtered.add(spec.toMap());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("api_version", API_VERSION);
        body.put("category", categoryNorm);
        body.put("method", methodFilter != null && !methodFilter.isBlank() ? methodFilter.trim() : null);
        body.put("method_count", filtered.size());
        body.put("methods", filtered);
        return body;
    }

    private static String normalizeMethodFilter(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("host.") ? normalized : "host." + normalized;
    }

    private static Param p(String name, String type, boolean required, Object defaultValue, String constraints) {
        return new Param(name, type, required, defaultValue, constraints);
    }

    private static Param noArgs() {
        return new Param("none", "void", false, null, "No arguments");
    }

    private static ReturnField r(String name, String type, String description) {
        return new ReturnField(name, type, description);
    }

    private static ReturnField nilReturn() {
        return new ReturnField("nil", "nil", "No return value (Lua nil)");
    }

    private static MethodSpec method(
            String shortName,
            String category,
            boolean yielding,
            String signature,
            String summary,
            List<Param> params,
            List<ReturnField> returns,
            List<String> errors,
            String example
    ) {
        return new MethodSpec(
                "host." + shortName,
                category,
                yielding,
                signature,
                summary,
                List.copyOf(params),
                List.copyOf(returns),
                List.copyOf(errors),
                example
        );
    }

    private static List<MethodSpec> buildMethods() {
        List<MethodSpec> list = new ArrayList<>();

        // --- Host API v1 (15) ---
        list.add(method("log", "utility", false,
                "host.log(level?, message)",
                "Write a structured diagnostic log line on the server.",
                List.of(
                        p("level", "string", false, "info", "One of debug, info, warn, error"),
                        p("message", "string", true, null, "Log message text")
                ),
                List.of(nilReturn()),
                List.of("invalid_argument"),
                "host.log(\"info\", \"searching for iron ore\")"));

        list.add(method("chat", "utility", false,
                "host.chat(message)",
                "Send a chat message as the companion to nearby players.",
                List.of(
                        p("message", "string", true, null, "Non-empty chat message; capped per run")
                ),
                List.of(r("sent", "boolean", "Whether the message was sent (false if chat cap or blank)")),
                List.of("chat_limit_exceeded", "chat_failed", "invalid_argument"),
                "local sent = host.chat(\"Found the SPS controller\")"));

        list.add(method("inventory_count", "storage", false,
                "host.inventory_count(item_id)",
                "Count an item across the companion's inventory, offhand, and integrated backpacks.",
                List.of(
                        p("item_id", "string", true, null, "Namespaced or vanilla item ID; defaults namespace to minecraft")
                ),
                List.of(r("count", "integer", "Total matching item count (>= 0)")),
                List.of("invalid_argument"),
                "local n = host.inventory_count(\"minecraft:cobblestone\")"));

        list.add(method("storage_search", "storage", false,
                "host.storage_search(query?)",
                "Search the unified storage tiers (inventory, backpack, network, base chest map).",
                List.of(
                        p("query", "string", false, "", "Item/name query string; empty returns broad matches")
                ),
                List.of(r("matches", "array", "Up to 50 match objects with item_id, count, tier, position")),
                List.of("invalid_argument", "storage_unavailable"),
                "local matches = host.storage_search(\"diamond\")"));

        list.add(method("find_blocks", "world", false,
                "host.find_blocks(block_id, radius?)",
                "Find loaded blocks matching an ID within a bounded radius without force-loading chunks.",
                List.of(
                        p("block_id", "string", true, null, "Block ID to match"),
                        p("radius", "integer", false, 16, "Clamped 1..24 and capped by maxScanRadius")
                ),
                List.of(r("positions", "array", "List of {x, y, z, id} objects sorted by distance")),
                List.of("invalid_argument"),
                "local ores = host.find_blocks(\"minecraft:iron_ore\", 12)"));

        list.add(method("move_to", "movement", true,
                "host.move_to(x, y, z)",
                "Navigate to coordinates using unified ground/hover 3D A* and enclosure escape.",
                List.of(
                        p("x", "number", true, null, "Target X coordinate"),
                        p("y", "number", true, null, "Target Y coordinate"),
                        p("z", "number", true, null, "Target Z coordinate")
                ),
                List.of(r("ok", "boolean", "True when locomotion arrives within tolerance")),
                List.of("path_unreachable", "flight_stuck", "trapped_in_enclosure", "invalid_state", "move_unavailable"),
                "local m = host.move_to(10, 64, -3)\nif not m.ok then return { ok = false, error = m.error } end"));

        list.add(method("container_inspect", "storage", false,
                "host.container_inspect(x, y, z, probe_items?)",
                "Inspect a container's slots, roles, and may_place acceptance without a mod adapter.",
                List.of(
                        p("x", "integer", true, null, "Block X coordinate"),
                        p("y", "integer", true, null, "Block Y coordinate"),
                        p("z", "integer", true, null, "Block Z coordinate"),
                        p("probe_items", "string|array", false, null, "Optional item ID or list of up to 8 probe item IDs")
                ),
                List.of(
                        r("ok", "boolean", "Inspection success flag"),
                        r("container_type", "string", "Block ID or unknown"),
                        r("pos", "object", "Inspected block coordinates"),
                        r("slots", "array", "Normalized slot objects with empty/item_id/display_name/count/role/may_place; non-empty slots also include bounded non-default item components when present"),
                        r("error", "string", "Present when ok=false")
                ),
                List.of("inspect_failed", "not_container", "chunk_unloaded", "invalid_argument"),
                "local c = host.container_inspect(12, 64, 8, { \"minecraft:iron_ingot\" })"));

        list.add(method("container_transfer", "storage", true,
                "host.container_transfer(from_pos, to_pos, filter?, max_count?)",
                "Move items between the inventory and containers or between two containers. "
                        + "Crafting table menus stay open across calls for manual 3x3 crafting: "
                        + "deposit ingredients into grid slots 1..9, then withdraw the result from slot 0.",
                List.of(
                        p("from_pos", "string|object", true, null, "'inventory' or {x,y,z} block coordinates"),
                        p("to_pos", "string|object", true, null, "'inventory' or {x,y,z} block coordinates; cannot equal from_pos"),
                        p("filter", "object", false, null, "Optional {item_id?, from_slot?, to_slot?} filter"),
                        p("max_count", "integer", false, 64, "Maximum items to move (>= 1)")
                ),
                List.of(
                        r("ok", "boolean", "True when at least one item moved"),
                        r("moved", "integer", "Number of items moved"),
                        r("requested", "integer", "Normalized requested count"),
                        r("partial", "boolean", "True when 0 < moved < requested"),
                        r("error", "string", "Present when ok=false"),
                        r("reason", "string", "Human-readable failure or partial reason")
                ),
                List.of("transfer_failed", "ambiguous_slot_index", "invalid_endpoints", "foreign_claim", "transfer_unavailable"),
                "local t = host.container_transfer(\"inventory\", { x = 4, y = 64, z = 2 }, { item_id = \"minecraft:coal\", to_slot = 1 }, 8)"));

        list.add(method("craft", "crafting", true,
                "host.craft(item_id, count?)",
                "Craft an item using inventory/backpacks and available storage providers.",
                List.of(
                        p("item_id", "string", true, null, "Item ID to craft"),
                        p("count", "integer", false, 1, "Requested craft count (>= 1)")
                ),
                List.of(
                        r("ok", "boolean", "Craft success flag"),
                        r("crafted", "integer", "Number of items crafted"),
                        r("missing", "array", "Optional list of missing ingredients")
                ),
                List.of("craft_failed", "missing_ingredients", "item_not_found", "craft_unavailable"),
                "local c = host.craft(\"minecraft:torch\", 4)"));

        list.add(method("adapter_call", "mod_api", false,
                "host.adapter_call(adapter_id, action, params?)",
                "Invoke a registered mod adapter action through the capability registry.",
                List.of(
                        p("adapter_id", "string", true, null, "Registered adapter ID (e.g. mekanism, ftbteams)"),
                        p("action", "string", true, null, "Adapter action name"),
                        p("params", "object", false, null, "Action-specific parameter table; defaults to {}")
                ),
                List.of(
                        r("ok", "boolean", "Adapter call success flag"),
                        r("data", "any", "Adapter-specific response payload"),
                        r("error", "string", "Error code when ok=false"),
                        r("reason", "string", "Human-readable failure detail")
                ),
                List.of("unknown_adapter", "unknown_action", "adapter_unavailable", "invalid_argument"),
                "local r = host.adapter_call(\"mekanism\", \"get_energy\", { x = 4, y = 64, z = 2 })"));

        list.add(method("sleep_ticks", "utility", true,
                "host.sleep_ticks(ticks)",
                "Yield the skill coroutine for a bounded number of server ticks (20 ticks = 1 second).",
                List.of(
                        p("ticks", "integer", true, null, "Ticks to wait, clamped 1..600")
                ),
                List.of(nilReturn()),
                List.of("invalid_argument"),
                "host.sleep_ticks(20)"));

        list.add(method("state_get", "state", false,
                "host.state_get(key)",
                "Read a persistent per-world, per-skill state value.",
                List.of(
                        p("key", "string", true, null, "State key scoped to this skill_id")
                ),
                List.of(r("value", "any|nil", "Previously stored JSON value or nil")),
                List.of("invalid_argument"),
                "local cursor = host.state_get(\"sorter_cursor\")"));

        list.add(method("state_set", "state", false,
                "host.state_set(key, value)",
                "Persist a JSON-serializable state value for this skill in the current world.",
                List.of(
                        p("key", "string", true, null, "State key scoped to this skill_id"),
                        p("value", "any", true, null, "JSON-serializable value (table, string, number, boolean, nil)")
                ),
                List.of(nilReturn()),
                List.of("invalid_argument"),
                "host.state_set(\"sorter_cursor\", { last_slot_index = 3 })"));

        list.add(method("empty_array", "utility", false,
                "host.empty_array()",
                "Return a Lua array marker that serializes as an empty JSON array instead of an object.",
                List.of(noArgs()),
                List.of(r("array", "array", "Empty JSON array marker")),
                List.of("invalid_argument"),
                "local missing = host.empty_array()"));

        list.add(method("abort", "utility", false,
                "host.abort(reason?)",
                "Abort the current skill run cleanly with an explicit reason.",
                List.of(
                        p("reason", "string", false, "Skill aborted", "Abort reason reported in skill_failed")
                ),
                List.of(nilReturn()),
                List.of("aborted"),
                "host.abort(\"missing required materials\")"));

        // --- Host API v2 synchronous (5) ---
        list.add(method("inspect_block", "world", false,
                "host.inspect_block(x, y, z, opts?)",
                "Inspect BlockState, capabilities, optional ContainerData, and optional bounded NBT.",
                List.of(
                        p("x", "integer", true, null, "Block X coordinate"),
                        p("y", "integer", true, null, "Block Y coordinate"),
                        p("z", "integer", true, null, "Block Z coordinate"),
                        p("opts", "object", false, null, "{dimension?, include_nbt=false, include_container_data=true}")
                ),
                List.of(
                        r("ok", "boolean", "Inspection success flag"),
                        r("block_state", "object", "Block ID and state properties"),
                        r("capabilities_by_face", "object", "Per-face energy/fluid/item capability flags"),
                        r("container_data", "array", "Optional ContainerData entries when requested"),
                        r("nbt", "object", "Optional bounded NBT when include_nbt=true")
                ),
                List.of("chunk_unloaded", "inspect_block_failed", "invalid_argument"),
                "local info = host.inspect_block(4, 64, 2, { include_nbt = false })"));

        list.add(method("click_menu_button", "actions", false,
                "host.click_menu_button(x, y, z, button_id, opts?)",
                "Click an AbstractContainerMenu data button on a loaded container within survival reach.",
                List.of(
                        p("x", "integer", true, null, "Block X coordinate"),
                        p("y", "integer", true, null, "Block Y coordinate"),
                        p("z", "integer", true, null, "Block Z coordinate"),
                        p("button_id", "integer", true, null, "Menu button ID in 0..1024"),
                        p("opts", "object", false, null, "{dimension?, confirmation_id?}")
                ),
                List.of(
                        r("ok", "boolean", "Click success flag"),
                        r("handled", "boolean", "Whether the menu reported the click handled"),
                        r("button_id", "integer", "Clicked button ID"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("invalid_button_id", "out_of_reach", "click_menu_button_failed", "invalid_argument"),
                "local r = host.click_menu_button(4, 64, 2, 1)"));

        list.add(method("select_slot", "actions", false,
                "host.select_slot(slot)",
                "Select a hotbar slot (0..8), allowing empty slots as well.",
                List.of(
                        p("slot", "integer", true, null, "Hotbar slot index 0..8")
                ),
                List.of(
                        r("ok", "boolean", "Selection success flag"),
                        r("slot", "integer", "Selected slot"),
                        r("previous_slot", "integer", "Previously selected slot"),
                        r("empty", "boolean", "Whether the selected slot is empty")
                ),
                List.of("invalid_slot"),
                "local s = host.select_slot(2)"));

        list.add(method("drop_item", "storage", false,
                "host.drop_item(opts)",
                "Drop a specified item stack or inventory slot toward a target coordinate/block (deterministic ballistic arc, default 160-tick pickup delay), a player, or forward. Because Muse auto-picks up items within ~1.9 blocks, stand >= 2.5 blocks away while waiting for in-world transformations (AE2 Fluix, Apotheosis anvil disenchanting, etc.).",
                List.of(
                        p("opts", "object", true, null, "{item_id? | inventory_slot?, count?, drop_all?, target?, block?, pickup_delay_ticks?, toward_player?, confirmation_id?}; requires item_id or inventory_slot; pickup_delay_ticks in 0..1200 (default 160 when targeted, 40 otherwise)")
                ),
                List.of(
                        r("ok", "boolean", "Drop success flag"),
                        r("status", "string", "Drop status string"),
                        r("dropped_count", "integer", "Number of items dropped"),
                        r("target", "object", "Resolved {x, y, z} aim point when target or block was supplied"),
                        r("aim_angles", "object", "Computed {yaw, pitch} when target or block was supplied"),
                        r("deterministic", "boolean", "True when tossed with zero-spread ballistic arc"),
                        r("pickup_delay_ticks", "integer", "Applied ItemEntity pickup delay in ticks"),
                        r("in_pickup_range", "boolean", "True when Muse is inside her ~1.9-block auto-pickup zone around the target"),
                        r("safe_standoff_distance", "number", "Recommended minimum standoff distance (2.5 blocks) during in-world transforms"),
                        r("hint", "string", "Standoff advice when in_pickup_range is true"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("invalid_argument", "item_not_found", "foreign_claim", "out_of_reach", "chunk_unloaded", "drop_item_unavailable"),
                "local d = host.drop_item({ item_id = \"ae2:certus_quartz_crystal\", count = 1, block = { x = 10, y = 63, z = -4 }, pickup_delay_ticks = 200 })"));

        list.add(method("equip", "actions", false,
                "host.equip(opts)",
                "Equip gear by GearEvaluator preset, item_id, inventory_slot, hotbar_slot, or into a Curios slot.",
                List.of(
                        p("opts", "object", true, null, "{preset? | item_id? | inventory_slot? | hotbar_slot?, slot?}; requires at least one source")
                ),
                List.of(
                        r("ok", "boolean", "Equip success flag"),
                        r("status", "string", "Equip status string (equipped, hotbar_selected, already_optimal, ...)"),
                        r("equipped", "array", "Equipped slot entries"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("invalid_argument", "no_matching_gear", "item_not_found", "adapter_inactive", "equip_unavailable"),
                "local e = host.equip({ preset = \"best_armor\" })"));

        list.add(method("unequip", "actions", false,
                "host.unequip(opts)",
                "Unequip armor (including chest-slot jetpacks), offhand, mainhand, or a Curios slot back to inventory.",
                List.of(
                        p("opts", "object", true, null, "{slot, slot_index?, drop?, confirmation_id?}; slot is head, chest, legs, feet, offhand, mainhand, armor, or curio:<slot_id>")
                ),
                List.of(
                        r("ok", "boolean", "Unequip success flag"),
                        r("status", "string", "Unequip status string (unequipped, already_empty, inventory_full, ...)"),
                        r("slot", "string", "Requested slot spec"),
                        r("unequipped", "array", "Removed slot entries with item_id and destination"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("invalid_argument", "inventory_full", "adapter_inactive", "rare_item_protected", "unequip_unavailable"),
                "local u = host.unequip({ slot = \"chest\", drop = true })"));

        list.add(method("knowledge_recipe", "knowledge", false,
                "host.knowledge_recipe(item_id, opts?)",
                "Query the async modpack recipe index for recipes producing an item. Accepts a namespaced item ID, a bare item path (e.g. `zombie_electrode`), or an English display name; falls back to free-text matching when no output matches.",
                List.of(
                        p("item_id", "string", true, null, "Non-empty output item ID, bare item path, or display name"),
                        p("opts", "object", false, null, "{recipe_type?, limit=10 clamped 1..25}")
                ),
                List.of(
                        r("ok", "boolean", "Query success flag"),
                        r("indexed", "boolean", "Whether the recipe index is ready"),
                        r("status", "string", "Index status string"),
                        r("count", "integer", "Returned recipe count"),
                        r("total_matches", "integer", "Total matches before limit"),
                        r("truncated", "boolean", "Whether results were truncated"),
                        r("match_mode", "string", "output, text, or none"),
                        r("recipes", "array", "Matching recipe objects")
                ),
                List.of("knowledge_unavailable", "invalid_argument"),
                "local rec = host.knowledge_recipe(\"minecraft:piston\", { limit = 5 })"));

        // --- Host API v2 yielding multi-tick (5) ---
        list.add(method("place_block", "actions", true,
                "host.place_block(opts)",
                "Place a block item, approaching via grounded+hover reach and returning structured failure diagnostics.",
                List.of(
                        p("opts", "object", true, null, "{item_id, pos? | x,y,z? | near? | player?, face?, pull_from_storage=true, confirmation_id?, strict?}"),
                        p("opts.item_id", "string", true, null, "Block item ID to place"),
                        p("opts.pos", "object", false, null, "{x,y,z} target block coordinates (or top-level x/y/z)")
                ),
                List.of(
                        r("ok", "boolean", "Placement success flag"),
                        r("block_id", "string", "Placed block ID when ok=true"),
                        r("x", "integer", "Placed block X"),
                        r("y", "integer", "Placed block Y"),
                        r("z", "integer", "Placed block Z"),
                        r("error", "string", "Distinct error code when ok=false"),
                        r("reason", "string", "Human-readable failure reason"),
                        r("distance", "number", "Eye-to-hit distance at failure"),
                        r("max_reach", "number", "Survival reach limit (4.5)"),
                        r("target_pos", "object", "Failure target block coordinates"),
                        r("blockage", "object", "Compact SpatialBlockageSummary on navigation/access failure")
                ),
                List.of("out_of_reach", "target_unreachable", "trapped_in_enclosure",
                        "placement_rejected", "blocked_by_entity", "position_occupied",
                        "item_not_found", "not_a_block_item", "chunk_unloaded"),
                "local p = host.place_block({ item_id = \"minecraft:torch\", pos = { x = 10, y = 64, z = 3 } })\nif not p.ok then host.log(\"warn\", p.error .. \": \" .. tostring(p.reason)) end"));

        list.add(method("mine_block", "actions", true,
                "host.mine_block(targets, opts?)",
                "Mine up to 64 block targets with authentic survival progress, reach navigation, and optional Ultimine.",
                List.of(
                        p("targets", "object|array", true, null, "{x,y,z} or array of up to 64 {x,y,z} tables"),
                        p("opts", "object", false, null, "{require_tool=false, collect_drops=true, ultimine=false, ultimine_shape?, direction?, confirmation_id?}")
                ),
                List.of(
                        r("ok", "boolean", "Mining success flag"),
                        r("mined_count", "integer", "Blocks mined"),
                        r("mined_blocks", "array", "Mined block coordinate/ID entries"),
                        r("collect_drops", "boolean", "Whether drops were collected"),
                        r("error", "string", "Error code when ok=false"),
                        r("reason", "string", "Failure reason"),
                        r("distance", "number", "Eye-to-target distance at failure"),
                        r("max_reach", "number", "Survival reach limit (4.5)"),
                        r("target_pos", "object", "Failure target coordinates"),
                        r("blockage", "object", "Compact SpatialBlockageSummary on navigation/access failure")
                ),
                List.of("target_unreachable", "out_of_reach", "trapped_in_enclosure",
                        "missing_required_tool", "unbreakable_block", "chunk_unloaded",
                        "ultimine_not_loaded", "mine_block_unavailable"),
                "local m = host.mine_block({ { x = 4, y = 64, z = 2 } }, { collect_drops = true })"));

        list.add(method("interact_block", "actions", true,
                "host.interact_block(opts)",
                "Right-click a block or entity within survival reach with optional sub-block hit_offset and Ultimine.",
                List.of(
                        p("opts", "object", true, null, "{block={x,y,z}|x,y,z|entity_id, face=\"up\", hand=\"main\", sneak=false, hit_offset={x,y,z} in [0,1], ultimine=false, ultimine_shape?, collect_drops=false, confirmation_id?}"),
                        p("opts.hit_offset", "object", false, null, "Sub-block hit offset components in [0.0, 1.0]")
                ),
                List.of(
                        r("ok", "boolean", "Interaction success flag"),
                        r("target_kind", "string", "block or entity"),
                        r("block_id", "string", "Target block ID"),
                        r("entity_id", "integer", "Target entity ID"),
                        r("result", "string", "Interaction result name"),
                        r("consumes_action", "boolean", "Whether the interaction consumed the action"),
                        r("error", "string", "Error code when ok=false"),
                        r("reason", "string", "Failure reason"),
                        r("distance", "number", "Eye-to-target distance at failure"),
                        r("max_reach", "number", "Survival reach limit (4.5)"),
                        r("target_pos", "object", "Failure target coordinates"),
                        r("blockage", "object", "Compact SpatialBlockageSummary on navigation/access failure")
                ),
                List.of("target_unreachable", "out_of_reach", "trapped_in_enclosure",
                        "entity_not_found", "chunk_unloaded", "invalid_target",
                        "interact_block_unavailable"),
                "local i = host.interact_block({ x = 4, y = 64, z = 2, face = \"north\", sneak = true })"));

        list.add(method("use_item", "actions", true,
                "host.use_item(opts?)",
                "Use the held item instantly or hold for a bounded number of ticks before releasing.",
                List.of(
                        p("opts", "object", false, null, "{hand=\"main\", hold_ticks=0 in 0..200, release_on_complete=true, look_at?, entity_id?, confirmation_id?}"),
                        p("opts.hold_ticks", "integer", false, 0, "Hold duration in ticks, 0..200")
                ),
                List.of(
                        r("ok", "boolean", "Use success flag"),
                        r("hand", "string", "Used hand (main/off)"),
                        r("elapsed_ticks", "integer", "Ticks held before completion"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("invalid_argument", "item_not_found", "rare_item_confirmation_required", "use_item_unavailable"),
                "local u = host.use_item({ hand = \"main\", hold_ticks = 2 })"));

        list.add(method("build_blueprint", "actions", true,
                "host.build_blueprint(opts)",
                "Build a saved or inline blueprint, gated by [skills].directBlueprintMaxBlocks and SafetyGuard.",
                List.of(
                        p("opts", "object", true, null, "{blueprint_id? | inline_blueprint?, origin={x,y,z}, dimension?, rotation=0, mirror=\"none\", clear_obstructions=false, palette_remap={}, confirmation_id?}"),
                        p("opts.origin", "object", true, null, "Required {x,y,z} origin")
                ),
                List.of(
                        r("ok", "boolean", "Build success flag"),
                        r("placed_count", "integer", "Placed block count"),
                        r("preview_id", "string", "Ghost preview ID when confirmation_required"),
                        r("confirmation_id", "string", "Confirmation request ID when confirmation_required"),
                        r("requires_confirmation", "boolean", "Whether human confirmation is required"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("confirmation_required", "blueprint_not_found", "invalid_request",
                        "unloaded_blocks", "foreign_claim", "builder_unavailable",
                        "build_blueprint_unavailable"),
                "local b = host.build_blueprint({ blueprint_id = \"mini_furnace\", origin = { x = 4, y = 64, z = 2 } })"));

        // --- Dynamic Mod API Bridge synchronous (2, m26) ---
        list.add(method("inspect_block_api", "mod_api", false,
                "host.inspect_block_api(x, y, z, opts?)",
                "Discover governed public methods on a loaded mod BlockEntity/controller via ModApiPolicy.",
                List.of(
                        p("x", "integer", true, null, "Block X coordinate"),
                        p("y", "integer", true, null, "Block Y coordinate"),
                        p("z", "integer", true, null, "Block Z coordinate"),
                        p("opts", "object", false, null, "{dimension?, include_menu=false}")
                ),
                List.of(
                        r("ok", "boolean", "Discovery success flag"),
                        r("pos", "object", "Inspected block coordinates"),
                        r("method_count", "integer", "Number of callable methods discovered"),
                        r("methods", "array", "Discovered method descriptors with signatures/types"),
                        r("include_menu", "boolean", "Whether menu methods were included")
                ),
                List.of("mod_api_unavailable", "inspect_block_api_failed", "chunk_unloaded", "invalid_argument"),
                "local api = host.inspect_block_api(4, 64, 2, { include_menu = true })"));

        list.add(method("invoke_block_api", "mod_api", false,
                "host.invoke_block_api(x, y, z, method, args?, opts?)",
                "Invoke a governed, approved mod BlockEntity/controller method with first-time human approval.",
                List.of(
                        p("x", "integer", true, null, "Block X coordinate"),
                        p("y", "integer", true, null, "Block Y coordinate"),
                        p("z", "integer", true, null, "Block Z coordinate"),
                        p("method", "string", true, null, "Non-empty method name"),
                        p("args", "array", false, null, "Value-only argument array; defaults to {}"),
                        p("opts", "object", false, null, "{hop_path?, param_types?, target=\"block_entity\"|\"menu\", dimension?, approval_id?, confirmation_id?}")
                ),
                List.of(
                        r("ok", "boolean", "Invocation success flag"),
                        r("method", "string", "Invoked method name"),
                        r("approval_id", "string", "Approval request ID when approval is required"),
                        r("requires_approval", "boolean", "Whether first-time chat approval is pending"),
                        r("synced", "boolean", "Whether block/client sync ran after mutation"),
                        r("return_value", "any", "Read-only getter result"),
                        r("error", "string", "Error code when ok=false")
                ),
                List.of("approval_required", "mod_api_unavailable", "method_not_allowed",
                        "invalid_argument", "out_of_reach", "invoke_block_api_failed"),
                "local res = host.invoke_block_api(4, 64, 2, \"getEnergy\", {}, { approval_id = \"ma1\" })"));

        // --- On-demand spatial surroundings (m29, 28th method) ---
        list.add(method("spatial_summary", "world", false,
                "host.spatial_summary(opts?)",
                "Summarize surroundings on demand: enclosure, exits, 6-direction clearance, clutter, and overlapping multiblocks.",
                List.of(
                        p("opts", "object", false, null, "{center?={x,y,z}, radius=8 clamped 3..16, include_multiblocks=true}"),
                        p("opts.radius", "integer", false, 8, "Clamped 3..16; never force-loads chunks")
                ),
                List.of(
                        r("ok", "boolean", "Summary success flag"),
                        r("dimension", "string", "Current dimension ID"),
                        r("center", "object", "Scan center coordinates"),
                        r("radius", "integer", "Clamped scan radius"),
                        r("loaded", "boolean", "Whether the center chunk is loaded"),
                        r("enclosed", "boolean", "Whether the companion is inside a bounded enclosure"),
                        r("enclosure_bounds", "object", "Nullable min/max/size bounds of the reachable interior"),
                        r("exits", "array", "Nearest physical exits: pos, kind, clearance (walk|hover), distance"),
                        r("directions", "object", "Six-direction clear_distance, block_id, obstruction"),
                        r("clearance", "object", "Immediate can_walk_out, can_hover_out, standing_space flags"),
                        r("obstacles_summary", "object", "Compact counts + nearest for pipes_cables, machines, hazards"),
                        r("multiblocks", "array", "Grouped multiblocks intersecting/adjacent to the scan sphere")
                ),
                List.of("invalid_argument", "spatial_summary_unavailable"),
                "local s = host.spatial_summary({ radius = 8, include_multiblocks = true })\nif s.enclosed and #s.exits == 0 then host.log(\"warn\", \"sealed\") end"));

        return List.copyOf(list);
    }
}

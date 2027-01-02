package dev.aurelia.bridge;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java policy that guarantees every error payload returned to Muse carries an actionable
 * {@code hint}. Hints prefer native actions and Lua {@code host.*} bindings first and only
 * recommend a dedicated mod adapter when no existing route can reach the mod.
 */
public final class ErrorHintPolicy {

    public static final String GENERIC_HINT =
            "Next step: check GET /skills/host_api for available host.* bindings, GET /skills/list for saved skills, "
                    + "and POST /skills/run to validate or run a Lua skill. Prefer native actions or Lua host.* bindings; "
                    + "a dedicated mod adapter is only needed when no native action or host.* binding can reach the mod.";

    public static final String CONTAINER_GAP_HINT =
            "No MenuProvider or IItemHandler is exposed on this block. Try host.inspect_block_api(x, y, z) or "
                    + "POST /world/inspect_block_api to reach modded BlockEntity/controller methods; if that exposes "
                    + "nothing usable, this block needs a dedicated mod adapter.";

    public static final String MOD_API_GAP_HINT =
            "Dynamic Mod API Bridge is unavailable or disabled ([mod_api].enabled). Use POST /world/inspect_block, "
                    + "POST /container/inspect, or Lua host.* bindings instead; a dedicated mod adapter is only needed "
                    + "when those routes cannot reach the mod.";

    private ErrorHintPolicy() {
    }

    /**
     * Returns the actionable hint for an error code, falling back to a generic Lua/adapters hint.
     */
    public static String hintFor(@Nullable String code) {
        String normalized = code == null ? "" : code.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "unauthorized" ->
                    "Missing or invalid X-Muse-Api-Key header; add the configured key header and retry.";
            case "method_not_allowed" ->
                    "Use the HTTP method documented for this path in GET /openapi.yaml and retry.";
            case "not_found" ->
                    "Verify the endpoint path in GET /openapi.yaml and bridge health with GET /health, then retry.";
            case "bad_request", "invalid_request", "invalid_argument", "invalid_filter",
                    "missing_blueprint_id", "missing_origin", "invalid_reason", "invalid_mode",
                    "invalid_direction", "invalid_endpoints", "invalid_slot", "invalid_source_slot",
                    "invalid_target_slot", "invalid_button_id", "invalid_base64", "invalid_blueprint",
                    "invalid_schematic", "invalid_method", "invalid_target", "parse_error", "missing_source" ->
                    "Fix the request fields (see GET /openapi.yaml for this endpoint) and retry.";
            case "internal_error" ->
                    "Unexpected bridge error; inspect the Minecraft server log for details and retry.";
            case "interrupted", "service_unavailable" ->
                    "Minecraft server is not ready or the request was interrupted; check GET /health and retry.";
            case "companion_offline" ->
                    "Companion is offline; call POST /session/join first, then retry.";
            case "companion_dead" ->
                    "Companion is dead or awaiting respawn; call POST /action/respawn (or wait for auto-respawn) "
                            + "and retry after companion_respawned. Grave/corpse recovery stays locked until respawn.";
            case "not_dead" ->
                    "Companion is alive; use POST /action/rescue with mode=unstuck for stuck recovery instead of respawn.";
            case "wrong_dimension", "unknown_dimension" ->
                    "Target dimension differs or is not loaded; check GET /world/state for the companion dimension "
                            + "and move or scan matching coordinates before retrying.";
            case "chunk_not_loaded" ->
                    "Target chunk is not loaded; move closer so the chunk loads (or ask the player to load it), then retry.";
            case "out_of_reach", "out_of_range", "container_unreachable" ->
                    "Move the companion within survival reach (4.5 blocks) of the target (POST /action/move or "
                            + "move_if_needed=true) and target an exposed face, then retry.";
            case "moving_into_reach" ->
                    "Navigation to the container is already running; wait for container_inspected or action_completed "
                            + "on GET /events/wait instead of issuing another inspect call.";
            case "container_blocked" ->
                    "The container did not open on interaction (it may be blocked or fully occluded); clear access, "
                            + "use /world/spatial_summary or move to an exposed face and retry.";
            case "requires_player_interaction" ->
                    "This container requires authentic player interaction; be within survival reach, omit side, "
                            + "set read_only=false and retry.";
            case "not_a_container", "no_menu_provider", "menu_button_error",
                    "menu_creation_failed", "menu_error" -> CONTAINER_GAP_HINT;
            case "no_block_entity" ->
                    "This block has no BlockEntity; inspect its state with POST /world/inspect_block and interact "
                            + "with /action/interact or Lua host.interact_block. Try host.inspect_block_api only if a "
                            + "modded controller exists; a dedicated mod adapter is the last resort.";
            case "mod_api_disabled", "mod_api_unavailable", "inspect_block_api_unavailable",
                    "invoke_block_api_unavailable", "inspect_block_api_failed", "invoke_block_api_failed" ->
                    MOD_API_GAP_HINT;
            case "approval_required" ->
                    "First-time approval is required for this mod API method; ask the player to click "
                            + "[Approve Once] or [Approve Always] in chat (or inspect GET /mod_api/approvals), "
                            + "then retry with the returned approval_id.";
            case "cheat_method_blocked" ->
                    "This mutator is blocked as a suspected cheat method; use a safe read-only getter or a Lua "
                            + "host.* binding instead, or ask the player to change [mod_api].blockSuspectedCheatMethods.";
            case "confirmation_required", "player_placed_block", "functional_block",
                    "protected_entity_requires_confirmation", "rare_item_protected", "rare_item_locked",
                    "owner_confirmation_required" ->
                    "SafetyGuard requires owner confirmation; call POST /safety/request_confirmation with the target "
                            + "scope, ask the player to approve, then retry with the returned confirmation_id (or enable /aurelia trust).";
            case "foreign_claim", "protected_player" ->
                    "SafetyGuard hard-denied this target (foreign claim or protected player); choose another target, "
                            + "this cannot be bypassed.";
            case "inventory_full" ->
                    "Companion inventory is full; withdraw fewer items, deposit into a container, or free slots "
                            + "(GET /storage/search, POST /container/transfer) and retry.";
            case "container_full" ->
                    "Target container has no room; withdraw or clear items first (POST /container/inspect) or choose another container.";
            case "pickup_blocked" ->
                    "Pickup or deposit was blocked; inspect the target container slots with POST /container/inspect "
                            + "and retry with an explicit compatible item_id or slot.";
            case "slot_incompatible", "no_compatible_upgrade_slot" ->
                    "The item does not fit the requested slot; inspect container slot roles and may_place with "
                            + "POST /container/inspect, then retry with a compatible item_id or target_slot.";
            case "item_not_found" ->
                    "Item not found in the source; verify inventory and storage with GET /storage/search or "
                            + "POST /container/inspect, then retry.";
            case "ambiguous_slot_index" ->
                    "Slot index is ambiguous or missing; inspect the container with POST /container/inspect "
                            + "(or host.container_inspect) and pass an explicit source_slot/target_slot.";
            case "skills_disabled" ->
                    "Lua skill runtime is disabled ([skills].enabled=false); use native HTTP actions/events first, "
                            + "and a dedicated mod adapter only if no native action covers the need.";
            case "validation_failed" ->
                    "Lua skill failed static validation; fix the reported validation_errors (GET /skills/host_api "
                            + "lists allowed host.* methods) and re-run with POST /skills/run dry_validate_only=true.";
            case "skill_failed", "lua_runtime_error", "missing_entry_point", "invalid_return",
                    "timeout", "instruction_budget_exceeded", "aborted", "cancelled", "host_call_failed" ->
                    "Inspect step_trace and source_snippet, fix the failing Lua call or budget, check GET /skills/host_api "
                            + "for valid host.* bindings, validate with dry_validate_only=true, then run again.";
            case "builder_disabled", "builder_unavailable" ->
                    "Builder engine is disabled ([builder].enabled=false); use direct /action/place or Lua "
                            + "host.place_block/host.build_blueprint where available, or ask the owner to enable the builder.";
            case "blueprint_not_found", "checkpoint_not_found", "no_active_build", "no_active_preview",
                    "already_completed" ->
                    "List available blueprints/schematics/checkpoints first (GET /build/schematic/list, "
                            + "GET /build/checkpoint), then retry with a valid id or start a new build.";
            case "unloaded_blocks" ->
                    "Some blueprint positions are in unloaded chunks; move closer to the build site or resume from "
                            + "a reachable checkpoint (GET /build/checkpoint).";
            case "io_error" ->
                    "Blueprint storage I/O failed; verify the blueprint/schematic id and retry, or check the server log.";
            case "player_required" ->
                    "This preview view command must be run by an in-game player; ask the player to run it or use the HTTP equivalents.";
            case "adapter_error", "adapter_null_response", "adapter_not_found", "adapter_inactive",
                    "ftbquests_not_loaded", "ultimine_not_loaded", "unsupported", "unsupported_action" ->
                    "Adapter call failed or is unavailable; verify adapter_id and available actions with GET /adapters/list. "
                            + "Prefer native actions or Lua host.* bindings; a new mod adapter is only warranted when no "
                            + "native action or host.* binding can reach this mod.";
            case "vision_unavailable", "capture_failed", "capture_timeout", "client_channel_missing" ->
                    "Player-view vision capture is unavailable or timed out; ensure the client is connected and "
                            + "retry POST /vision/capture_player_view, or fall back to GET /world/state and /world/scan.";
            case "in_combat" ->
                    "Rescue is locked while combat or recent damage is active; wait for the combat lock to expire and retry.";
            case "rescue_cooldown" ->
                    "Rescue is on cooldown; wait for retry_after_seconds and retry POST /action/rescue.";
            case "not_stuck" ->
                    "Rescue with reason=stuck needs verified stuck state; wait for a stuck event or use reason=owner_request with confirmation.";
            case "rescue_destination_unavailable" ->
                    "No safe rescue destination was found; use mode=unstuck, move to open space, or ask the player to set a bed/spawn.";
            case "trapped_in_enclosure", "target_unreachable", "blocked_by_entity", "placement_rejected",
                    "position_occupied", "move_unavailable", "move_failed", "target_not_found" ->
                    "Check surroundings with POST /world/spatial_summary or POST /world/scan, clear the obstruction, "
                            + "or use POST /action/rescue (mode=unstuck) or a Lua host.* movement/place binding to recover.";
            case "transfer_failed", "transfer_unavailable" ->
                    "Container transfer did not complete; inspect the container slots with POST /container/inspect, "
                            + "verify item_id/slots/counts, and retry or use a Lua host.container_transfer skill.";
            case "craft_failed", "craft_unavailable", "missing_ingredients", "recipe_not_found",
                    "missing_item_id" ->
                    "Crafting or item lookup failed; verify the recipe via GET /knowledge/recipes/search and the "
                            + "ingredients via GET /storage/search or POST /container/transfer, then retry.";
            case "station_not_found", "invalid_station" ->
                    "Required crafting station not found; locate one with POST /world/scan or move to it, then retry.";
            case "food_not_found", "not_edible", "eat_interrupted", "eat_timeout" ->
                    "Food could not be eaten; check the food item_id and inventory with GET /storage/search, then retry POST /action/eat.";
            case "item_not_edible" ->
                    "This item is not edible; choose a food item from GET /storage/search and retry POST /action/eat.";
            case "villager_busy", "villager_not_found", "invalid_offer_index", "missing_offer_index",
                    "out_of_stock", "option_unavailable" ->
                    "Villager trade not available; locate a villager or the listed offer index with POST /world/scan or "
                            + "GET /world/state, then retry POST /action/trade.";
            case "enchant_failed", "enchant_options", "insufficient_lapis", "insufficient_xp",
                    "invalid_option_index" ->
                    "Enchanting did not complete; verify lapis and XP levels, choose an available enchant option, "
                            + "or retry POST /action/craft with station=enchanting and the listed option_index.";
            case "invalid_anvil_operation" ->
                    "Anvil operation is invalid or lacks XP; verify the base/second item and XP level, then retry POST /action/craft with station=anvil.";
            case "furnace_busy", "furnace_full" ->
                    "Furnace is already busy or full; wait for or withdraw its output with POST /container/transfer, then retry.";
            case "unbreakable_block", "cannot_break", "destroy_failed", "unloaded_block",
                    "chunk_unloaded", "empty_slot", "already_full", "blocked_positions",
                    "insufficient_blocks", "missing_materials" ->
                    "The action could not modify the target; re-check the block or build state with POST /world/inspect_block "
                            + "or GET /build/checkpoint, then retry or author a Lua host.* skill for the remaining work.";
            case "entity_not_found", "entity_not_loaded" ->
                    "Entity not found; refresh nearby entities with GET /world/state or POST /world/scan, then retry.";
            case "inspect_failed", "inspect_block_failed", "inspect_block_unavailable" ->
                    "Inspection failed; retry POST /world/inspect_block or /container/inspect with valid coordinates "
                            + "and check GET /world/state. Use Lua host.inspect_block or host.container_inspect for scripts.";
            case "spatial_summary_failed", "spatial_summary_unavailable" ->
                    "Spatial summary is unavailable; fall back to POST /world/scan or GET /world/state and retry.";
            case "knowledge_unavailable" ->
                    "Modpack knowledge index is unavailable or still indexing; use GET /knowledge/recipes/search, "
                            + "POST /knowledge/recipes/tree, GET /knowledge/books/search or retry shortly.";
            case "no_spell_provider" ->
                    "No spell provider is loaded; use native combat actions or install/configure a supported spell mod adapter.";
            default -> GENERIC_HINT;
        };
    }

    /**
     * Returns {@code payload} unchanged for successes or already-hinted errors; otherwise returns a copy
     * carrying the derived {@code hint}.
     */
    public static Map<String, Object> withHint(@Nullable Map<String, Object> payload) {
        if (payload == null || payload.isEmpty() || !isErrorPayload(payload)) {
            return payload;
        }
        Object existing = payload.get("hint");
        if (existing instanceof String s && !s.isBlank()) {
            return payload;
        }
        Map<String, Object> copy = new LinkedHashMap<>(payload);
        copy.put("hint", hintFor(extractCode(payload)));
        return copy;
    }

    /**
     * Adds a hint in place when the map is an error payload without a hint (mutable builder maps only).
     */
    public static void attachHint(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty() || !isErrorPayload(payload)) {
            return;
        }
        Object existing = payload.get("hint");
        if (existing instanceof String s && !s.isBlank()) {
            return;
        }
        payload.put("hint", hintFor(extractCode(payload)));
    }

    /**
     * Adds an explicit-code hint in place (used by error-response builders that know the code).
     */
    public static void attachHint(Map<String, Object> payload, @Nullable String code) {
        if (payload == null) {
            return;
        }
        Object existing = payload.get("hint");
        if (existing instanceof String s && !s.isBlank()) {
            return;
        }
        payload.put("hint", hintFor(code));
    }

    /**
     * Event-aware attachment used by {@link EventQueue}: failure event types get a hint even when the
     * payload has no {@code ok} flag (for example {@code build_failed} or {@code skill_failed}).
     */
    public static Map<String, Object> withHintForEvent(@Nullable String eventType, Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            return payload;
        }
        if (!isErrorPayload(payload) && !isFailureEventType(eventType)) {
            return payload;
        }
        Object existing = payload.get("hint");
        if (existing instanceof String s && !s.isBlank()) {
            return payload;
        }
        Map<String, Object> copy = new LinkedHashMap<>(payload);
        copy.put("hint", hintFor(extractCode(payload)));
        return copy;
    }

    /**
     * Detects error payloads in both {@code ok/code/message} and {@code error/code} response formats.
     */
    public static boolean isErrorPayload(@Nullable Map<?, ?> payload) {
        if (payload == null || payload.isEmpty()) {
            return false;
        }
        if (payload.containsKey("ok")) {
            return Boolean.FALSE.equals(payload.get("ok"));
        }
        Object errorCode = payload.get("error_code");
        if (errorCode instanceof String ec && !ec.isBlank()) {
            return true;
        }
        Object error = payload.get("error");
        if (error instanceof String es && !es.isBlank()) {
            Object code = payload.get("code");
            if (code instanceof String cs && !cs.isBlank()) {
                return true;
            }
            return payload.containsKey("message");
        }
        return false;
    }

    /**
     * Extracts the canonical error code from a payload map.
     */
    @Nullable
    public static String extractCode(@Nullable Map<?, ?> payload) {
        if (payload == null) {
            return null;
        }
        for (String key : new String[]{"code", "error_code", "error", "status", "reason"}) {
            Object value = payload.get(key);
            if (value instanceof String s && !s.isBlank()) {
                return s;
            }
        }
        return null;
    }

    private static boolean isFailureEventType(@Nullable String eventType) {
        if (eventType == null || eventType.isBlank()) {
            return false;
        }
        String type = eventType.trim().toLowerCase(Locale.ROOT);
        return type.endsWith("_failed")
                || type.endsWith("_error")
                || type.endsWith("_stuck")
                || type.endsWith("_denied")
                || type.endsWith("_rejected")
                || type.endsWith("_blocked")
                || type.endsWith("_cancelled")
                || "action_failed".equals(type);
    }
}

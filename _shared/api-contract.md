---
type: reference
title: REST & OpenAPI Contract
description: Endpoint surface for the Muse <-> Minecraft BrainBridge over Tailscale Serve (or Funnel)
status: active
---

# REST & OpenAPI Contract - Muse ↔ Minecraft bridge surface

HTTP server embedded in the mod listening on `127.0.0.1:<port>`, exposed at a fixed HTTPS URL via **Tailscale Serve** (tailnet-only, or **Tailscale Funnel** if reaching from outside the tailnet) and authenticated with `X-Muse-Api-Key`. All world mutations dispatch onto `server.execute(...)` via `CompletableFuture`. Canonical OpenAPI 3.1.0 schema: `src/main/resources/openapi/aurelia-openapi.yaml` (version `1.14.0`, 67 HTTP paths / 68 routes).

See [decisions.md](decisions.md) for bridge constraints and [subsystems-core.md](subsystems-core.md) for event loop and autonomy rules.

## Endpoint Groups

* **Error Contract:** Every error response (HTTP errors, endpoint `ok: false` payloads, Lua `host.*` errors, and failure events) includes a `hint` with the next action. Hints prefer native actions and Lua `host.*` bindings; a dedicated mod adapter is recommended only when no existing route can reach the mod (for example `not_a_container` suggests `host.inspect_block_api` / `POST /world/inspect_block_api` before an adapter).
* **Health & Schema Discovery:**
  * `GET /health` (unauthenticated liveness + `schema_version`, `schema_hash`, `openapi_path`, `server_instructions`)
  * `GET /openapi.yaml` (authenticated OpenAPI 3.1.0 contract with `ETag` and `Cache-Control: no-store`)
* **Session & Identity:**
  * `POST /session/join` (returns `server_instructions` alongside schema freshness metadata)
  * `POST /session/leave`
  * `PATCH /identity` (username, PNG/URL/Mojang skin, `slim`/`classic`)
  * `PATCH /autonomy`
* **Events & Chat:**
  * `GET /events/wait` (long-polling, `0..90s` timeout default `55s` where `0` is an instant non-blocking check; `mode=important` default wakes on `high`/`normal` events, orders `player_chat` first, exposes `chat_events`/`last_chat_id`/`suppressed_telemetry_count`, and suppresses routine telemetry unless `include_telemetry=true` or `mode=all`; `mode=chat` returns only `player_chat` using `last_chat_id` without advancing `last_id`; includes `opportunity_snapshot` when idle in `partner` mode and `mode != chat`, and `player_item_transfer` events for real-player `drop` and `inventory_ui` item handoffs; failure events such as `action_failed`, `action_stuck`, `build_failed`, and `skill_failed` carry a `hint` pointing to the next native or Lua skill step)
  * `POST /chat/send` (optional `status` routes into the explicit status slot with 60s TTL and `clear_on_wait: true`)
  * `POST /status` (explicit HUD/overhead status label up to 64 chars with optional `ttl_seconds` 1..120 default 60 and `clear_on_wait` default true, or `clear: true` / `status: "idle"`; 409 `companion_offline` when offline)
  * `POST /safety/request_confirmation`
* **Perception & Vision:**
  * `GET /world/state` (remains lean: no spatial dumps or multiblock lists; `nearby_entities` include nullable `variant` and `color`; companion includes active potion/status `effects` and bounded non-default item `components` on held/inventory/curios items)
  * `POST /world/scan` (adds on-demand `machines`, `pipes_cables`, `multiblocks` categories, optional `include_multiblocks` default false and auto-enabled by a `multiblocks` filter; emits compact `multiblocks` records and deduplicates raw casing/glass blocks)
  * `POST /world/spatial_summary` (on-demand compact surroundings: enclosure/`enclosure_bounds`, nearest `exits` with `walk|hover` clearance, 6-direction obstruction reports, immediate clearance flags, nearby obstacle summary, and overlapping multiblocks; radius default 8 clamped 3..16; never force-loads chunks)
  * `POST /world/inspect_block` (adapter-free `BlockState`, per-face Energy/Fluid/Item capabilities, `ContainerData`, opt-in bounded read-only NBT)
  * `POST /world/inspect_block_api` (governed anti-RCE mod `BlockEntity`/controller method discovery, 1-hop `Optional` unwrapping, optional `include_menu`)
  * `POST /world/invoke_block_api` (governed mod method execution with safe 0-arg read-only getters, first-time clickable chat approval persisted in `approved_mod_methods.json`, cheat warnings, and automatic block/client sync)
  * `POST /vision/capture_player_view`
* **Storage & Containers:**
  * `GET /storage/search` (unified search: inventory + backpack + network + base chest map)
  * `POST /container/inspect` (opens authentic `MenuProvider` or interaction-opened modded `AbstractContainerMenu` before `IItemHandler` fallback, returns slots with mod-aware roles including `EXTRA`/`ENERGY`, optional `slot_semantic`/`inner_slot_class`, bounded non-default item `components` on non-empty slots, and `mayPlace`/UpgradeSlots, or starts an idempotent ground/hover multi-face approach; attaches compact `blockage` summary on terminal failure; crafting table menus stay open with `manual_crafting: true` + `menu_kept_open: true`)
  * `POST /container/click_button` (guarded `AbstractContainerMenu.clickMenuButton` with `button_id` in `0..1024`)
  * `POST /container/transfer` (crafting table `CraftingMenu` stays open and is reused at the same block for manual 3x3 crafting: deposit into grid slots 1..9, withdraw the result from `source_slot: 0`)
* **Vanilla Actions, Magic & Locomotion:**
  * `POST /action/move` (unified ground↔hover 3D A*, off-center micro-offsets, continuous steering, long-range swept hover corridors, optional `flight_mode`: `auto` | `prefer_flight` | `ground_only` with `allow_flight: false` mapped to `ground_only`, and non-destructive enclosure escape returning `trapped_in_enclosure` + compact `blockage` summary when sealed)
  * `POST /action/follow` (starts beyond `max_distance` and settles at `min_distance`; supports `flight_mode` with automatic owner-flight mirroring under `auto`, silent internal replans, and terminal `trapped_in_enclosure` + `blockage` reporting)
  * `POST /action/board_vehicle`
  * `POST /action/teleport` (via `TeleportProvider`)
  * `POST /action/mine` (structured `error`/`reason`/`target_pos`/`distance`/`max_reach`/`blockage` on reach/navigation failures)
  * `POST /action/place` (uses grounded+hover `setReachTarget` with live 4.5 eye reach + interaction ray, capped retries, and structured `error`/`reason`/`target_pos`/`distance`/`max_reach`/`blockage` failures including `out_of_reach`, `target_unreachable`, `trapped_in_enclosure`, `placement_rejected`, `blocked_by_entity`, `position_occupied`)
  * `POST /action/attack`
  * `POST /action/drop`
  * `POST /action/eat`
  * `POST /action/craft`
  * `POST /action/equip` (supports optional `hotbar_slot` 0..8 including empty slots)
  * `POST /action/unequip` (removes armor including chest-slot jetpacks, offhand, mainhand, or `curio:<slot_id>` back to inventory; `slot: "armor"` for the full set, optional `drop: true` fallback when full)
  * `POST /action/hotbar` (free hotbar slot selection 0..8, including empty slots)
  * `POST /action/look` (synchronous head/body aiming by coordinates, block/face, entity, player, or yaw/pitch)
  * `POST /action/use_item` (instant or timed hold-and-release 0..200 ticks with rare-item guard)
  * `POST /action/sleep` (navigate to bed, sleep safely with explicit-sleep isolation, `{ "wake": true }`)
  * `POST /action/respawn` (strictly dead/awaiting respawn only; paired with `[survival].autoRespawn`)
  * `POST /action/rescue` (guarded return-to-spawn/bed or unstuck; combat-lock, cooldown, stuck/owner confirmation)
  * `POST /action/input` (bounded 20 TPS motor pulses: jump/sneak/sprint/forward/strafe, 1..100 ticks)
  * `POST /action/interact` (supports optional `hit_offset: { x, y, z }` in `[0.0, 1.0]` for sub-block targeting)
  * `POST /action/trade`
  * `POST /action/cast_spell`
  * `POST /action/command` (execute a single-line Brigadier command as the companion at permission level 0, capturing output)
  * `GET /action/commands` (dynamically list commands and smart usage strings available at permission level 0)
  * `POST /action/stop`
* **Knowledge & Quests:**
  * `GET /knowledge/recipes/search`
  * `POST /knowledge/recipes/tree`
  * `GET /knowledge/books/search`
  * `GET /knowledge/blocks/palette`
  * `GET /quests/chapters`
  * `GET /quests/progress`
  * `POST /quests/claim`
* **Building & Schematics:**
  * `POST /build/blueprint/create`
  * `POST /build/schematic/upload`
  * `GET /build/schematic/list`
  * `POST /build/bom`
  * `POST /build/preview`
  * `POST /build/execute` (ground/hover multi-face reach; pauses an unreachable placement with coordinates, cause, and compact `blockage` summary in the checkpoint)
  * `GET /build/checkpoint`
* **Skills & Memory:**
  * `POST /skills/save`
  * `POST /skills/run` (completion payload and `step_trace` include bounded `host_failures` summaries even when Lua ignores a failed `host.*` call's `res.ok`; preferred fallback when a native `/action/*` fails or the task needs custom/multi-step logic)
  * `GET /skills/list`
  * `GET /skills/host_api` (single-source `SkillHostApiCatalog` metadata for all 30 `host.*` bindings with optional `?category=` and `?method=` filters; returns `api_version`, `method_count`, and `methods`)
  * Lua `host.spatial_summary(opts?)` shares the bounded `POST /world/spatial_summary` scanner; `host.place_block` returns exact structured failure fields/diagnostics; `host.equip(opts)` and `host.unequip(opts)` mirror `POST /action/equip` and `POST /action/unequip`
  * `GET/POST /memory/world`
* **Mod Adapters, Providers & Dynamic Mod API:**
  * `GET /adapters/list`
  * `POST /adapters/call` (typed `ae2` storage network queries/extractions/insertions + real `mekanism` machine controls: `inspect_machine`, `set_side_config`, `set_machine_mode`, `install_upgrade`, `remove_upgrade`, decorative chiseling adapters `chipped` / `rechiseled` (covering `rechiseledcreate` & `rechipped`) / `chisel`, plus Wave 1 & Wave 2 adapters; tombstone/corpse `recover_grave` is locked with `companion_dead` while the companion is dead or awaiting respawn and unlocks after `companion_respawned`)
  * `GET /mod_api/approvals` (lists permanently approved signatures and active pending `maN` requests)

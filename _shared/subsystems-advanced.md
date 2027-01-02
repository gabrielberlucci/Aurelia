---
type: reference
title: Advanced Subsystems
description: Heavy modpack knowledge indexer, sandboxed skill runtime, and blueprint/schematics builder
status: locked
---

# Advanced Subsystems - knowledge DB, skill runtime, and builder

Detailed design for subsystems 5–7. See [decisions.md](decisions.md) for constraints and [subsystems-core.md](subsystems-core.md) for storage and locomotion hooks.

## 1. Heavy Modpack Knowledge (Optimized for TNP Limitless 8)

* **100% Asynchronous in Background + On-Disk Cache keyed by Modpack Signature** (hash of `mod_id` + version + datapacks).
* **Sources:**
  * `RecipeManager` + **JEI/EMI** Bridge (client)
  * Guidebooks (**Patchouli**, **GuideME**, **Modonomicon**)
  * **FTB Quests** (`ServerQuestFile.INSTANCE` + `TeamData`)
  * **Decorative Block Visual Catalog** (tags + `VoxelShape` + `BlockState` + dominant RGB/HSL color extracted from textures)

## 2. Skill Runtime & Memory

* **Sandboxed script runtime** (**Lua 5.2 / Cobalt**, locked in Phase 0 `m00-bridge-poc`) with:
  * per-tick cycle budgets and hard total instruction/tick caps
  * static validation before execution (permanently blocking `os`, `io`, `package`, `require`, `dofile`, `loadfile`, `load`, `loadstring`, `debug`, `collectgarbage`, `luajava`, `setfenv`, `getfenv`, `coroutine`, and `string.dump`)
  * **Host API v2+ (30 `host.*` bindings):**
    * **Host API v1 (15):** `log`, `chat`, `inventory_count`, `storage_search`, `find_blocks`, `move_to`, `container_inspect`, `container_transfer`, `craft`, `adapter_call`, `sleep_ticks`, `state_get`, `state_set`, `empty_array`, `abort`
    * **Host API v2 synchronous (7):** `inspect_block` (defaults `include_nbt = false`, `include_container_data = true`), `click_menu_button` (`0..1024`), `select_slot` (`0..8`), `drop_item`, `equip` (presets/items/slots/Curios), `unequip` (armor including chest-slot jetpacks, offhand, mainhand, `armor`, or `curio:<slot_id>` with optional `drop` fallback), `knowledge_recipe` (limit clamped `1..25`)
    * **Host API v2 yielding multi-tick (5):** `place_block`, `mine_block` (max `64` targets), `interact_block` (`face`, `hand`, `sneak`, `hit_offset` in `[0.0, 1.0]`, `entity_id`, optional FTB Ultimine), `use_item` (`hold_ticks` `0..200`), and `build_blueprint` (saved `blueprint_id` or `inline_blueprint` compiled via `BlueprintPrimitiveCompiler`)
    * **Dynamic Mod API Bridge synchronous (2, m26):** `inspect_block_api(x, y, z, opts?)` and `invoke_block_api(x, y, z, method, args?, opts?)` routed through `ModApiBridge` with anti-RCE `ModApiPolicy`, safe 0-arg read-only getters, first-time human chat approval persisted in `config/aurelia/approved_mod_methods.json`, cheat-setter warnings, and automatic block sync
    * **On-demand spatial summary synchronous (1, m29):** `spatial_summary(opts?)` shares the bounded enclosure/exit/direction/clutter/multiblock scanner with `POST /world/spatial_summary` without force-loading chunks
  * **Host API catalog & failure surfacing (m29):** `SkillHostApiCatalog` is the single pure-Java source of truth for all 30 `host.*` signatures/params/returns/errors/examples, served read-only at `GET /skills/host_api` and enforced by a 100% parity test against `LuaSandboxEngine`'s registered bindings. `SkillStepTrace` and `SkillRunAction` record every failed `host.*` call into a bounded `host_failures` list (call, line, error, reason, key args/details) exposed on completion/failure payloads and `step_trace` even when a script ignores `res.ok`; `host.place_block`/world actions emit explicit `error`, `reason`, `distance`, `max_reach`, `target_pos`, and compact `blockage`.
  * **Direct blueprint threshold (`[skills].directBlueprintMaxBlocks`, default `64`, range `0..1024`):** skill-initiated builds with `blockCount <= directBlueprintMaxBlocks` run directly inside the skill when `SafetyGuard` permits (never replacing `SkillRunAction` in `ActionRunner`); larger blueprints require `/aurelia trust` or an approved `confirmation_id` and broadcast a Ghost Preview returning `confirmation_required`.
  * **step-trace with structured diagnostics** on error (error line + source snippet + recent `host.*` trace + state of surrounding blocks/capabilities/slots)
* **Scoping:**
  * **Global skills** stored keyed by `mod_id` + version (reusable across worlds)
  * **Spatial memory** (base, chests, waypoints, checkpoints) stored per world

## 3. Building & Schematics Engine (`Blueprint`)

* **Unified Blueprint format:** geometric primitives + palette (including modded decor queried by color/shape) + block-by-block point overrides.
* **Schematic formats:** supports **`.nbt`**, **`.litematic`**, and **`.schem`** (local folder or upload by Muse).
* **Bill of Materials (BOM) & Palette Remapping:** cross-referenced against Inventory + Backpack → Storage Network → Base Chest Map (see [subsystems-core.md](subsystems-core.md)).
* **Preview & Confirmation:** client **3D Block-Model Ghost Preview** (real translucent vanilla/modded `BakedModel` rendering with exact orientation or legacy `boxes` mode, Crosshair Ghost Block Inspector HUD with optional **Jade** integration via `ghostPreviewInspectorMode`, and per-player Y-layer slicing via `/aurelia build preview layer|mode` and unbound keybinds) + explicit player confirmation before placement.
* **Survival Placement (m30):** enforces reach, Flight Hierarchy/scaffolding, exact `BlockState` (plus `BlockItem.updateCustomBlockEntityTag`, isolated `setPlacedBy`, and neighbor notifications for modded `BlockEntity` blocks), and **anti-crash checkpoints** written to disk at each progress milestone.
  * **Non-destructive controlled scaffolding:** `AStarPathfinder.PathOptions` decouples `allowPlace` (`PILLAR_UP` / `BRIDGE_AND_WALK`) from `destructive` (`BREAK_AND_WALK` / dig-down) with pure-Java placement-cost penalties; `LocomotionController.setBuildReachTarget(...)` waits for jump clearance before pillar placement and forwards `onScaffoldPlaced`, BOM-reservation counts, and exterior/cavity preference to `FlightHierarchy.ScaffoldingFlightProvider` (expanded disposable set including `minecraft:scaffolding`, `tuff`, and all vanilla planks). Shared with `PlaceBlockAction` (`host.place_block` / `/action/place`) with automatic top-down cleanup.
  * **Pure-Java spatial planner & scheduler:** `BlueprintSpatialPlanner` (3D exterior flood-fill classifying enclosed interior cavities, cavity-sealing shells, interior-contained fixtures, exterior-preferred scaffolding cells, and top-down obstruction/intrusive/fluid clear plans), `BlueprintWorkScheduler` (bottom-up layer frontier with interior-before-seal priority, nearest-cluster selection, bounded defer/retry queues, attached-block dependency cascades, `placedBitmask`-compatible max-progress deferral), `BatchRestockPlanner` (lookahead BOM shopping + BOM-safe scaffolding reserve within free slots), and `BuildEscapePolicy` (self-placed non-`BlockEntity` intact-drop breach filter requiring Silk Touch for fragile/glass blocks).
  * **Trap-proof execution (`BuildBlueprintAction`):** flight-first hover with seamless scaffolding fallback, tracked scaffolding lifecycle (clean before real placement, clean+evacuate pre-seal, dismantle top-down on completion/pause/cancel), anti-hitbox sidestep, bounded emergency self-escape (flight/scaffold/dismantle then safe temporary breach and re-queue), optional top-down clear phase (interior fluids displaced then cleared), batch restock trips withdrawing all needed chest items in one visit, and max-progress pauses summarizing `placed_count`, `remaining_count`, `missing_materials`, and bounded `blocked_positions`.

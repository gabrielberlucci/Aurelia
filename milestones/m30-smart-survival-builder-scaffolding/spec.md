# Spec - m30-smart-survival-builder-scaffolding

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Make Survival building in Aurelia reliable, fluid, and trap-proof on real modded structures (especially hollow multiblocks like a 7x7x7 Mekanism SPS and multi-story buildings) by combining non-destructive A* scaffolding/pillaring, automatic hover-flight priority, 3D enclosed-cavity anti-entrapment planning, MineColonies-style top-down clearing and batch restocking, and max-progress scheduling.

- [ ] **Non-destructive controlled scaffolding in A* and `LocomotionController`:** `AStarPathfinder` decouples temporary block placement (`allowPlace` for `PILLAR_UP` and `BRIDGE_AND_WALK`) from `destructive` block breaking (`BREAK_AND_WALK`), fixes `PILLAR_UP` jump-peak timing so feet clear the cell before placing, tracks every placed scaffold block via callback, and is shared by both `BuildBlueprintAction` and `PlaceBlockAction` (including Lua `host.place_block` / `host.build_blueprint`).
- [ ] **Flight-first with seamless scaffolding fallback & BOM protection:** When hover flight is available (Creative Flight or Jetpack with safe fuel reserve) and `FlightMode` allows flight, building prefers hover flight without building unnecessary scaffolding; when flight is unavailable, fuel is low, or `ground_only` is active, it transparently falls back to temporary scaffolding (`minecraft:scaffolding` and common cheap blocks), auto-pulling scaffolding from backpacks/storage and **never** consuming items reserved for the active blueprint's remaining BOM.
- [ ] **Exterior-preferred scaffolding & safe pre-seal cleanup:** Scaffolding prefers exterior cells outside the blueprint volume; if placed inside a cavity or on a future blueprint cell, it is automatically removed before placing the real blueprint block and before sealing any enclosed cavity (preventing stray blocks inside hollow multiblocks like an SPS), dismantling top-down to prevent fall damage and returning items to inventory.
- [ ] **3D cavity-aware anti-entrapment & dynamic spatial scheduler:** A pure-Java 3D flood-fill pre-analysis (`BlueprintSpatialPlanner`) classifies enclosed interior cavities vs exterior space; the builder prioritizes exterior/top stances, completes floor and interior blocks (e.g., Supercharged Coils) before sealing walls/roofs, evacuates from enclosed cavities before placing sealing blocks, never places a block overlapping the companion's own hitbox (sidesteps or jumps onto it first), clusters reachable blocks from the current stance, and defers temporarily unreachable blocks into a retry queue instead of pausing immediately.
- [ ] **Survival-authentic self-escape when hermetically trapped:** If `trapped_in_enclosure` still occurs during a build (e.g., pre-existing walls or terrain pockets), the builder first attempts escape via hover flight, scaffolding/pillaring, or dismantling its own temporary scaffolding; if hermetically sealed, it opens a temporary 1–2 block exit strictly through safe non-`BlockEntity`, intact-dropping blocks placed by this build (never glass without Silk Touch, never foreign/player blocks), exits outside, and queues those blocks to be replaced from outside.
- [ ] **MineColonies-style top-down clear phase (including interior cavities & fluids):** When `clear_obstructions = true`, a dedicated top-down clear phase clears solid obstructions on blueprint cells **and** intrusive blocks plus water/lava source blocks (displaced with temporary disposable blocks and cleared) inside enclosed interior cavities before building, strictly gated by `SafetyGuard` and collecting drops.
- [ ] **Batch restocking & max-progress execution:** Before building and during restock trips, the builder pulls a batch of upcoming needed materials plus a scaffolding buffer from backpacks, storage networks, and `base_chest_map` chests fitting free inventory slots. Missing-material or persistently blocked blocks (along with structurally dependent attached blocks) are deferred so the builder finishes every other reachable block before pausing with a structured summary of remaining missing/blocked items/positions, fully resumable via `/aurelia build resume`.
- [ ] **Two-tier verification gate passes:** Automated deterministic unit/fixture tests pass (`.\gradlew.bat test build`) AND live in-game verification in the owner's ATM10 world (including building a hollow 7x7x7 Mekanism SPS without flight and with flight) passes before marking `m30` as `done`.

## 2. In Scope

### A. Decoupled Non-Destructive Scaffolding in Locomotion (`AStarPathfinder`, `LocomotionController`, `FlightHierarchy`)

- **Decouple `allowPlace` from `destructive` in `AStarPathfinder.PathOptions`:**
  - Keep `destructive` strictly for `BREAK_AND_WALK` / dig-down transitions.
  - Allow `allowPlace` (`PILLAR_UP` and `BRIDGE_AND_WALK`) independently of `destructive` so builders and `PlaceBlockAction` can pillar up and bridge across gaps without ever breaking nearby player blocks or base machinery.
  - Add an optional pure-Java placement-cost / preference hook in `PathOptions` (or `PathGrid`) so `BuildBlueprintAction` can penalize placing temporary scaffolding inside blueprint cells or enclosed cavities relative to exterior cells.
- **Fix `PILLAR_UP` execution & scaffold tracking in `LocomotionController` and `FlightHierarchy.ScaffoldingFlightProvider`:**
  - Wait until the companion's jump actually lifts her feet above the target cell (e.g., `player.getY() >= placePos.getY() + 0.90` or apex with clean AABB clearance) before placing the pillar block underneath, avoiding self-overlap rejections or sideways shoving.
  - Add a `setBuildReachTarget(...)` / reach-target option enabling non-destructive `allowPlace`, a `Consumer<BlockPos> onScaffoldPlaced` tracker, and an item-reservation filter (`Map<String, Integer> reservedBomCounts`) forwarded to `ScaffoldingFlightProvider`.
  - Expand `ScaffoldingFlightProvider.DISPOSABLE_BLOCK_IDS` to cover `minecraft:scaffolding`, `dirt`, `cobblestone`, `cobbled_deepslate`, `netherrack`, `tuff`, `stone`, `andesite`, `diorite`, `granite`, `sandstone`, and vanilla `*_planks` (`oak`, `spruce`, `birch`, `jungle`, `acacia`, `dark_oak`, `mangrove`, `cherry`, `bamboo`, `crimson`, `warped`), always preferring `minecraft:scaffolding` first and skipping any stack whose available count is reserved for the active blueprint's remaining BOM.
- **Shared scaffolding reach for `PlaceBlockAction`:**
  - Enable non-destructive `allowPlace` in `PlaceBlockAction` when approaching an elevated or gap-separated target without hover flight (auto-pulling disposable scaffolding if `pull_from_storage` is enabled or available in backpacks, and tracking/cleaning up temporary scaffolding placed for that `PlaceBlockAction` on completion/failure/cancel so `host.place_block` and `/action/place` never leave stray pillars behind).

### B. 3D Cavity Analysis & Dynamic Spatial Build Planner (`BlueprintSpatialPlanner` — pure Java)

- **3D exterior vs. enclosed-interior flood-fill:**
  - Given a `Blueprint`, pad its bounding box by 1 voxel on all 6 sides and run a bounded 3D BFS through non-solid blueprint cells starting from the padded exterior shell.
  - Every non-solid blueprint voxel not reached by the exterior BFS is classified as an **enclosed interior cavity** (handling hollow cubes like a 7x7x7 Mekanism SPS, reactors, turbines, and closed rooms generically with zero mod-specific hardcoding).
  - Identify **cavity-sealing blocks** (blueprint blocks adjacent to enclosed interior voxels that complete walls above floor height or the roof cap) and **interior-contained blocks** (blocks located inside or opening solely into an enclosed cavity, such as Supercharged Coils or interior fixtures).
- **Dynamic work scheduler & cluster selection:**
  - Replace the rigid single-index cursor walk with a pure-Java stateful scheduler (`BlueprintWorkScheduler`) backed by the existing `placedBitmask` (preserving 100% `BuildCheckpointStore` bitmask compatibility):
    - Respect bottom-up layer progression (`y` ascending, solids before attached/fragile blocks on the same layer) while prioritizing interior-contained blocks before cavity-sealing roof/cap blocks.
    - From the current eligible frontier, pick the **nearest immediately reachable block** (or nearest block in the local spatial cluster) to eliminate unnecessary back-and-forth walking.
    - Support **defer & retry queues** per block with bounded retry counts: temporarily unreachable blocks are deferred while other eligible blocks proceed; deferred blocks are revisited after progress is made (e.g., new wall/floor support or elevation achieved).
    - Track **structurally dependent attached blocks** (e.g., torches, buttons, levers, rails, ladders, doors, beds, redstone, carpets, signs, banners) so deferring a missing/blocked support block also cleanly defers blocks directly attached to it instead of attempting invalid mid-air placement.
- **Stance scoring (exterior/top preference + anti-hitbox):**
  - Score candidate stances around `targetPos` so `BuildBlueprintAction` prefers standing outside enclosed interior cavities (or on top of the current layer) whenever an exterior/top reach stance exists.
  - Before every placement, check `targetPos` against the companion's live AABB (`companion.getBoundingBox().intersects(new AABB(targetPos))`): if overlapping, execute a safe local sidestep (or jump-onto if placing directly underneath her feet while climbing) before placing.

### C. Flight Priority, Scaffolding Lifecycle & Emergency Escape (`BuildBlueprintAction`)

- **Flight-first, scaffolding-fallback policy:**
  - Check `flightHierarchy.selectBest(companion, true)` (respecting `locomotion.flightMode()`). When hover flight is available with safe fuel, let `LocomotionController` hover directly into exterior/top reach stances without placing scaffolding.
  - When no hover flight is available (or fuel drops below safe reserve / `ground_only`), automatically enable non-destructive `allowPlace` scaffolding in `LocomotionController` and keep a scaffolding reserve in inventory.
- **Safe scaffolding lifecycle:**
  - Record every temporary scaffold block placed by either `LocomotionController` or `BuildBlueprintAction` in `placedScaffolding` (and classify whether it lies inside an enclosed cavity or on a future blueprint cell).
  - If the next blueprint block targets a cell currently occupied by our own tracked scaffold block, cleanly remove that scaffold block and return its item **even when `clear_obstructions = false`**.
  - Before placing any cavity-sealing roof/final block:
    1. Clean all tracked temporary scaffolding inside that enclosed cavity (top-down, returning items).
    2. If the companion is currently inside the enclosed cavity, evacuate her to an exterior/top stance first.
  - Dismantle all remaining scaffolding **top-down (highest Y first)** at build completion, pause, or cancel so the companion descends safely without fall damage and recovers her blocks.
- **Bounded emergency escape on `trapped_in_enclosure`:**
  - If locomotion reports `trapped_in_enclosure` during a build:
    1. First attempt non-destructive escape via hover flight, scaffolding/pillaring upward, or removing tracked temporary scaffolding around the companion.
    2. If still hermetically sealed, inspect adjacent blocks at feet/head height placed **during this build** (`placedByThisBuild` set): select 1–2 safe breach blocks that pass `SafetyGuard` `BREAK`, have **no `BlockEntity`**, and drop themselves intact with the companion's current tool (pure-Java + server loot/Silk Touch check explicitly excluding glass, panes, ice, glowstone, spawners, and fragile blocks unless the companion holds Silk Touch).
    3. Break the 1–2 breach blocks, collect drops, navigate out to an exterior stance, clear their bits in `placedBitmask` (decrementing `placedCount` accurately), and re-queue them so the builder replaces them cleanly from outside.

### D. MineColonies-Style Clear Phase, Batch Restocking & Max-Progress Reporting (`BuildBlueprintAction`)

- **Dedicated top-down Clear Phase (`clear_obstructions = true`):**
  - Before starting placement (or on resume while clear tasks remain), compute a pure-Java top-down (`y` descending) clear list covering:
    1. Non-replaceable obstructing blocks on blueprint target positions that do not already match the desired `BlockState`.
    2. Intrusive solid blocks inside enclosed interior cavities (classified by `BlueprintSpatialPlanner`).
    3. Water and lava source blocks inside enclosed interior cavities (drained safely by placing a tracked disposable block to displace the source, then clearing the disposable block, respecting `SafetyGuard` and never stepping into lava).
  - Break each clear target using best tool selection, `SafetyGuard` checks, and drop collection before advancing to placement; if a clear target is protected by `SafetyGuard` or unbreakable, defer the affected blueprint block(s) rather than aborting unrelated blocks.
- **Batch Restocking (`BatchRestockPlanner` — pure Java + `BuildBlueprintAction`):**
  - Look ahead across upcoming unplaced blocks (respecting remaining inventory space) to build a prioritized batch shopping list of missing build materials **plus** a scaffolding reserve (e.g., up to 64 disposable blocks when hover flight is unavailable, excluding items needed for the BOM).
  - Pull all immediately available items in one pass from backpacks and storage networks (`UnifiedStorageService.pullFromProviders`).
  - When a `base_chest_map` trip is required, withdraw **all** needed batch items present in that chest during the same visit before returning to the build site, eliminating single-item ping-pong trips.
- **Max-Progress Pause & Structured Diagnostics:**
  - When a block cannot be placed due to `missing_materials` (after batch restock attempts), `SafetyGuard` protection, or persistent `placement_unreachable` (after retries and escape attempts), mark it in a terminal deferred list (along with any attached dependents) and continue placing all remaining eligible blocks.
  - Only pause once no more eligible blocks can make progress (or on fatal errors like wrong dimension / hard-denied claim across all remaining blocks), emitting a structured `build_paused` event and chat summary containing `placed_count`, `remaining_count`, `missing_materials` (grouped `{item_id: missing_count}`), and `blocked_positions` (bounded list with coordinates, code, and reason). Resuming via `/aurelia build resume` seamlessly picks up only the remaining unset bits in `placedBitmask`.

## 3. Out of Scope

- Creative placement shortcuts, teleporting the companion during normal building, or weakening `SafetyGuard` checks.
- Mod-specific multiblock validation or automatic machine port/GUI configuration.
- Adding `allowPlace` scaffolding to `MineAction` or `FollowAction`.
- Changing `BuildCheckpointStore` file format in a backwards-incompatible way (existing `placed_bitmask_base64` checkpoints remain valid and loadable).

## 4. Planned Files & Modules

Paths relative to `src/main/java/dev/aurelia/` unless indicated.

| Path | Action | Purpose |
|---|---|---|
| `locomotion/AStarPathfinder.java` | edit | Decouple `allowPlace` (`PILLAR_UP`/`BRIDGE_AND_WALK`) from `destructive` (`BREAK_AND_WALK`) in `PathOptions` and support placement preference penalties |
| `locomotion/LocomotionController.java` | edit | Add build-reach target supporting non-destructive `allowPlace`, fix `PILLAR_UP` jump-clearance timing, wire `onScaffoldPlaced` callback and BOM reservation filter |
| `provider/FlightHierarchy.java` | edit | Expand `ScaffoldingFlightProvider` disposable block set (adding `tuff` and all vanilla planks), accept BOM-reservation filter and placement callback |
| `builder/BlueprintSpatialPlanner.java` | create | Pure-Java 3D exterior flood-fill classifying enclosed interior cavities, cavity-sealing blocks, interior-contained blocks, and top-down clear targets |
| `builder/BlueprintWorkScheduler.java` | create | Pure-Java dynamic build scheduler (layer/interior-first frontier, nearest-cluster selection, defer/retry queues, attached-block dependency cascading, max-progress deferral tracking) |
| `builder/BatchRestockPlanner.java` | create | Pure-Java lookahead batch shopping list planner combining upcoming BOM materials with BOM-safe scaffolding reserve within free slot budgets |
| `builder/BuildEscapePolicy.java` | create | Pure-Java safety filter for emergency self-placed breach selection (intact-drop / Silk Touch / non-BlockEntity / non-fragile rules) |
| `builder/BuildBlueprintAction.java` | edit | Integrate top-down Clear Phase (including interior fluids), `BlueprintSpatialPlanner`, `BlueprintWorkScheduler`, anti-hitbox sidestep/jump-onto, flight-first + tracked scaffolding lifecycle, pre-seal evacuation/cleanup, batch restocking, emergency escape, and max-progress pause summaries |
| `builder/PlacementNavigation.java` | edit | Support defer/retry/escape decision transitions alongside pause |
| `action/PlaceBlockAction.java` | edit | Enable shared non-destructive `allowPlace` scaffolding reach and clean up temporary scaffolding placed for single-block builds |
| `_shared/subsystems-advanced.md`, `map/objects/engine/blueprint-builder.md`, `map/objects/engine/locomotion-and-scanner.md`, `map/objects/engine/action-runner-and-actions.md` | edit | Sync architecture docs and codebase map cards after delivery |
| `src/test/java/dev/aurelia/` (repo root) | create / edit | Deterministic JUnit 5 suites for decoupled A* `allowPlace`, `BlueprintSpatialPlanner` (7x7x7 SPS hollow cube + coils), `BlueprintWorkScheduler` (defer/retry + attached cascade + max-progress), `BatchRestockPlanner` (BOM reservation), `BuildEscapePolicy` (glass vs casing), and `PlacementNavigation` |

## 5. Architecture / Contract Impact

- **Locked decisions (`_shared/decisions.md`):** Preserved (100% Survival item consumption, `SafetyGuard` claim/player-block/rare-item protections, 20 TPS tick safety, anti-crash checkpoints).
- **REST / OpenAPI contract (`_shared/api-contract.md`, `aurelia-openapi.yaml`):** No breaking route or schema changes. `build_paused` event details gain optional additive summary fields (`missing_materials`, `blocked_positions`, `remaining_count`) for max-progress pauses while keeping existing `code`, `reason`, `missing_item`, and `blockage` fields intact.
- **Checkpoints (`BuildCheckpointStore`):** Fully backwards-compatible with existing `aurelia_build_checkpoints.json` bitmask records.

## 6. Verification Plan (for `02_deliver`)

### Tier 1 — Automated Deterministic Suite
1. Run `.\gradlew.bat test build` and verify zero failures across all existing and new tests.
2. **Decoupled A* scaffolding test (`AStarPathfinderTest`):** Assert that `destructive = false, allowPlace = true` finds valid `PILLAR_UP` and `BRIDGE_AND_WALK` routes up a 6-block vertical wall and across a 3-block gap while **never** emitting `BREAK_AND_WALK` through solid walls.
3. **3D cavity & SPS planning test (`BlueprintSpatialPlannerTest`):** Construct a 7x7x7 hollow Mekanism-style SPS blueprint (`sps_casing`, `structural_glass`, `sps_port`, plus 2 interior `supercharged_coil` blocks); assert the 5x5x5 interior is detected as an enclosed cavity, interior coils are scheduled before roof/sealing blocks, exterior voxels are preferred for scaffolding, and intrusive interior blocks/fluids appear in the top-down clear plan.
4. **Dynamic scheduler & max-progress test (`BlueprintWorkSchedulerTest`):** Assert local-cluster ordering, defer/retry recovery when a block is temporarily unreachable, cascading deferral of attached blocks (e.g., torches/buttons) when their support is deferred, and max-progress completion of all other blocks before pausing with grouped `missing_materials` / `blocked_positions`.
5. **Batch restock & BOM protection test (`BatchRestockPlannerTest`):** Assert multi-item batch shopping list generation within free inventory slots and verify disposable scaffolding selection never consumes units reserved for the remaining blueprint BOM (e.g., cobblestone required by the build).
6. **Emergency breach safety test (`BuildEscapePolicyTest`):** Assert that emergency self-escape allows safe self-placed casing/stone blocks without `BlockEntity`, while strictly rejecting glass/panes without Silk Touch, `BlockEntity` blocks, and non-self-placed blocks.

### Tier 2 — Mandatory Live ATM10 Verification Gate (Required Before `done`)
7. Build the mod JAR and verify live in the owner's **ATM10** world (recording pass/fail results in `check.md`):
   - **SPS build without flight (`ground_only` or no jetpack):** Build a 7x7x7 Mekanism SPS from a blueprint with dirt/cobble/scaffolding available — confirm the companion clears intrusive blocks/water (when `clear_obstructions = true`), builds using real pillars/bridges from outside/top, places interior coils before sealing, never traps herself inside, cleans all scaffolding top-down (zero blocks left inside the SPS), and the SPS multiblock forms cleanly.
   - **SPS build with flight (Jetpack / Creative Flight):** Confirm the companion hovers cleanly without placing unnecessary scaffolding and completes the build smoothly.
   - **Max-progress partial material test:** Start a build missing 1 specific item (e.g., 1 `sps_port`) — confirm the companion places all other blocks first, pauses at the end with the exact missing item summary, and finishes cleanly on `/aurelia build resume` after the item is supplied.
   - **Elevated `PlaceBlockAction` (`/action/place` / `host.place_block`):** Place a block 5+ blocks up without flight — confirm she pillars up, places the block without trapping herself, and cleans up her temporary pillar.
8. Run `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

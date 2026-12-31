# Delivery Summary - m30-smart-survival-builder-scaffolding

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Decoupled non-destructive A* placement scaffolding (`allowPlace` independent from `destructive`) with virtual support chaining for repeated `PILLAR_UP`/`BRIDGE_AND_WALK` and a pure-Java placement-cost preference hook.
- `LocomotionController.setBuildReachTarget(...)` with jump-clearance `PILLAR_UP` placement timing, `onScaffoldPlaced` tracking, BOM reservation forwarding, and `FlightHierarchy.ScaffoldingFlightProvider` expansion (`tuff` + all vanilla planks) that never spends BOM-reserved units.
- Pure-Java builder planning core: `BlueprintSpatialPlanner` (3D exterior flood-fill cavity/sealing/interior classification + top-down clear plan), `BlueprintWorkScheduler` (interior-first bottom-up frontier, nearest cluster, defer/retry queues, attached cascades, `placedBitmask` compatibility, max-progress diagnostics), `BatchRestockPlanner` (BOM-safe batch shopping + scaffolding reserve), and `BuildEscapePolicy` (safe self-placed intact-drop breach filter with Silk Touch rules).
- `BuildBlueprintAction` integration: clear phase (obstructions, intrusive cavity blocks, fluid-source displacement), flight-first hover with scaffolding fallback, tracked scaffolding cleanup before real placement and pre-seal cavity cleanup/evacuation, **direct controlled solid-block evacuation** out of enclosed cavities, top-down dismantling, anti-hitbox sidestep, bounded emergency trapped escape with temporary breach and re-queue, batch provider/chest restocking, and max-progress paused summary.
- `PlaceBlockAction` shared non-destructive scaffolding reach with optional backpack/storage pull and top-down cleanup on completion/failure/cancel.
- `PlacementNavigation` context-aware `DEFER`/`ESCAPE` outcomes alongside `CONTINUE`/`RETRY`/`PAUSE`.
- Architecture docs and codebase map cards synced for the builder, locomotion, and action subsystems.

## Files Created or Changed

- `src/main/java/dev/aurelia/locomotion/AStarPathfinder.java` — decoupled `allowPlace`, virtual support chaining, placement-cost penalties, backwards-compatible `PathOptions` constructors.
- `src/main/java/dev/aurelia/locomotion/LocomotionController.java` — build-reach target, `PILLAR_UP` jump clearance timing, scaffold callback/BOM reservation wiring, non-destructive fallback.
- `src/main/java/dev/aurelia/provider/FlightHierarchy.java` — expanded disposable block set, BOM reservation filtering, placement callback, sturdy-support-aware selection, verified placement, jump-clearance pillar placement.
- `src/main/java/dev/aurelia/builder/BlueprintSpatialPlanner.java` — created pure-Java 3D cavity analyzer and clear-plan builder (expanded shell sealing + roof-seal classification).
- `src/main/java/dev/aurelia/builder/BlueprintWorkScheduler.java` — created pure-Java dynamic scheduler with defer/retry/cascade/max-progress summaries.
- `src/main/java/dev/aurelia/builder/BatchRestockPlanner.java` — created pure-Java BOM-safe lookahead batch restock/scaffolding planner.
- `src/main/java/dev/aurelia/builder/BuildEscapePolicy.java` — created pure-Java emergency breach safety filter.
- `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` — integrated clear phase, scheduler, cavity cleanup/evacuation, scaffolding lifecycle, batch restock, anti-hitbox, escape, and max-progress pause summaries; live-tested direct controlled cavity evacuation and cleanup.
- `src/main/java/dev/aurelia/builder/BuildCheckpointStore.java` — added pure-Java `clearBit` helper for breached self-placed blocks while preserving bitmask format.
- `src/main/java/dev/aurelia/builder/PlacementNavigation.java` — added context-aware `DEFER`/`ESCAPE` decision mapping.
- `src/main/java/dev/aurelia/action/PlaceBlockAction.java` — shared non-destructive scaffolding reach, scaffolding pull, and temporary scaffold cleanup.
- `src/test/java/dev/aurelia/locomotion/AStarPathfinderTest.java` — decoupled A* scaffolding and placement-cost tests.
- `src/test/java/dev/aurelia/builder/BlueprintSpatialPlannerTest.java` — created SPS cavity/clear-plan tests.
- `src/test/java/dev/aurelia/builder/BlueprintWorkSchedulerTest.java` — created scheduler/defer/cascade/max-progress tests.
- `src/test/java/dev/aurelia/builder/BatchRestockPlannerTest.java` — created batch restock/BOM reservation tests.
- `src/test/java/dev/aurelia/builder/BuildEscapePolicyTest.java` — created breach safety tests.
- `src/test/java/dev/aurelia/builder/PlacementNavigationTest.java` — extended decision coverage.
- `_shared/subsystems-advanced.md`, `map/objects/engine/blueprint-builder.md`, `map/objects/engine/locomotion-and-scanner.md`, `map/objects/engine/action-runner-and-actions.md` — synced architecture docs/cards.
- `milestones/m30-smart-survival-builder-scaffolding/check.md`, `summary.md`, `CONTEXT.md` — delivery records and status.
- `run/mods/` — Mekanism 10.7.19 (+ Generators/Tools from ATM10 instance) added for local live run testing (run directory only, not repo source).

## Verification Results

- `check.md` verdict: `pass` (automated Tier 1 gate + live no-flight and flight SPS builds passed; owner signed off and marked `done` on 2026-12-31).
- `.\gradlew.bat test build --console=plain`: `BUILD SUCCESSFUL`, 351 tests, zero failures (all existing + new suites).
- Pure-Java audit: `BlueprintSpatialPlanner`, `BlueprintWorkScheduler`, `BatchRestockPlanner`, `BuildEscapePolicy` have zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports.
- Live headless NeoForge 1.21.1 server + Mekanism 10.7.19:
  - `sps7_live` (spec-style 220-block hollow SPS with glass patch) built `220/220`, `completed`, zero temporary blocks left, zero missing blueprint cells.
  - `sps7_valid` (7x7x7 `mekanism:sps_casing` shell + 2 `mekanism:sps_port` + 2 adjacent `mekanism:supercharged_coil`, 220 blocks) built in Survival with `clear_obstructions=true` and no flight: `220/220` completed in ~38s (test cooldown=1), `world/scan` reports `formed: true`, bounds 7x7x7, 216 casing + 2 ports + 2 coils, zero extra temporary blocks at/above build floor.
  - `sps7_valid` built again with Creative Flight (`neoforge:creative_flight` in Survival, no creative mode) at `(90,-60,10)`: `220/220` completed in ~30s, `formed: true`, zero scaffolding/dirt/cobble consumed and zero temporary blocks left; pre-seal evacuation hovered out cleanly.
  - Mekanism 10.7 SPS validator note: `mekanism:structural_glass` is rejected on SPS walls and each interior `supercharged_coil` must be adjacent to an `sps_port`; the first blueprint's `formed=false` was a blueprint layout constraint, not a builder defect (all cells placed exactly).

## Deviations & Follow-Ups

- Deviations from `spec.md`: none in scope. Existing uncommitted workspace metadata/version changes (`mod_version=1.12.2` and synced README/OpenAPI) were preserved untouched.
- Follow-ups for next milestones / owner:
  - Residual ATM10 owner acceptance items in `check.md` (max-progress partial material pause/resume, elevated `PlaceBlockAction`, BOM reservation spot-check) remain as optional follow-up verification at owner discretion; milestone is `done` per owner sign-off on 2026-12-31.
  - Consider clarifying in `spec.md`/future blueprints that real Mekanism 10.7 SPS structures require casing walls + port-adjacent coils (glass decorative blocks are not accepted by the SPS validator).
  - `run/AureliaSpsTest` contains the local headless test world used for the live verification; `run/server.properties` and `run/config/aurelia-common.toml` were restored after testing.
  - Review the code diff and `check.md`; no commit or push was performed.

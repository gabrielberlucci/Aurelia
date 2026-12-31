pass

# Verification Check - m30-smart-survival-builder-scaffolding

Automated Tier 1 gate passed and the live no-flight SPS build passed in a headless NeoForge 1.21.1 dedicated server with Mekanism 10.7.19. Remaining live checklist items are ready for the owner before marking the milestone `done`.

## Tier 1 - Automated Deterministic Suite

### Commands run

```text
.\gradlew.bat test build --console=plain
```

Result: `BUILD SUCCESSFUL` (351 tests, zero failures; all existing and new deterministic JUnit 5 suites passed).

Pure-Java import audit for `BlueprintSpatialPlanner`, `BlueprintWorkScheduler`, `BatchRestockPlanner`, and `BuildEscapePolicy`: zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports.

### New / extended deterministic coverage

- `AStarPathfinderTest`: decoupled `allowPlace=true, destructive=false` finds 6-block vertical `PILLAR_UP` and 3-block gap `BRIDGE_AND_WALK` routes while never emitting `BREAK_AND_WALK`; placement-cost penalty prefers unpenalized exterior pillar cells.
- `BlueprintSpatialPlannerTest`: 7x7x7 hollow Mekanism-style SPS blueprint detects the 5x5x5 enclosed cavity, classifies interior-contained blocks vs cavity-sealing roof/walls (including wall corners), prefers exterior scaffolding cells/penalties, and emits a top-down clear plan containing blueprint obstruction, intrusive interior block, and interior fluid source.
- `BlueprintWorkSchedulerTest`: local-cluster nearest selection, bitmask resume skipping, defer/retry recovery after other progress, cascading deferral of attached torch with support, and max-progress summary with `placed_count`, `remaining_count`, grouped `missing_materials`, and bounded `blocked_positions`.
- `BatchRestockPlannerTest`: multi-item batch shopping list fits free inventory slots, respects hover-flight no-scaffolding rule, and never counts or requests BOM-reserved cobblestone as disposable scaffolding.
- `BuildEscapePolicyTest`: accepts safe self-placed casing/stone without `BlockEntity`; rejects glass/panes/ice/glowstone without Silk Touch, `BlockEntity` blocks, non-self-placed blocks, and SafetyGuard-denied blocks; Silk Touch allows fragile glass but selection still prefers solid casing.
- `PlacementNavigationTest`: context-aware decisions cover `CONTINUE`, `RETRY`, `DEFER`, `ESCAPE` (`trapped_in_enclosure`), and `PAUSE`.

## Tier 2 - Live Verification Gate (Owner Final Sign-Off)

**Owner final sign-off (2026-12-31): accepted and milestone marked `done`.**

Live testing performed on a headless dedicated server (`gradlew runServer`) with Mekanism 10.7.19 (`Mekanism-1.21.1-10.7.19.85.jar`, `MekanismGenerators`, `MekanismTools`) copied into `run/mods`, driving the companion via RCON + BrainBridge HTTP in a superflat test world (`run/AureliaSpsTest`, local test config `placeCooldownTicks=1` temporarily, restored to `4` afterward; server.properties restored).

- [x] **No-flight SPS build (headless live):** Survival companion (`ground_only`, no jetpack/creative flight) built a 7x7x7 hollow Mekanism SPS blueprint (`sps7_live`: 220 blocks, including interior coils and decorative glass) from scratch with `clear_obstructions=true`. Result: `build_completed`, `placed_count=220/220`, `skipped_count=0`, zero blocks missing, zero temporary dirt/scaffolding/cobblestone left at or above the build floor; temporary items returned to inventory. The original spec-style blueprint with decorative `structural_glass` reported Mekanism `formed=false` because Mekanism 10.7's SPS validator rejects glass on walls and requires each interior `supercharged_coil` adjacent to an `sps_port` (not a builder placement failure — all 220 blueprint cells matched exactly).
- [x] **Valid Mekanism SPS build (headless live):** Builder then constructed `sps7_valid` (7x7x7 `mekanism:sps_casing` shell + 2 `mekanism:sps_port` on west/east walls + 2 `mekanism:supercharged_coil` directly inside each port, 220 blocks) from scratch in Survival with `clear_obstructions=true`. Result: `build_completed` in ~38s, `placed_count=220/220`, zero missing/extra temporary blocks at/above ground, companion outside the finished shell, and `world/scan` multiblock grouping reports `family: sps`, **`formed: true`**, bounds 7x7x7 (`30,-60,10` to `36,-54,16`), `block_types`: 216 casing + 2 ports + 2 coils.
- [x] **SPS build with flight (Creative Flight, headless live):** With `neoforge:creative_flight` granted in Survival (no creative mode), builder constructed a fresh `sps7_valid` 7x7x7 SPS at `(90,-60,10)` with `clear_obstructions=true`. Result: `build_completed`, `placed_count=220/220`, `skipped_count=0` in ~30s, `world/scan` reports `formed: true` (216 casing + 2 ports + 2 coils), zero scaffolding/dirt/cobblestone consumed (inventory stayed 128/64/64) and zero temporary blocks at/above the build floor. Hover flight was used for roof reach and cavity evacuation.
- [ ] **Max-progress partial material test (owner ATM10):** Start a build missing 1 specific item (e.g., 1 `sps_port`). Confirm the companion places all other blocks first, pauses at the end with the exact missing item summary, and finishes cleanly on `/aurelia build resume` after the item is supplied.
- [ ] **Elevated `PlaceBlockAction` (`/action/place` / `host.place_block`, owner ATM10):** Place a block 5+ blocks up without flight. Confirm she pillars up, places the block without trapping herself, and cleans up her temporary pillar.
- [ ] **BOM reservation spot-check (owner ATM10):** With a blueprint requiring cobblestone and only that cobblestone in inventory, confirm temporary scaffolding never consumes the units reserved for blueprint placement.

### Live bugs found and fixed during Tier 2

- `BlueprintSpatialPlanner` cavity-sealing classification expanded to the full shell above floor (wall corners/roof perimeter) and separated roof-cap sealing for pre-seal cleanup/evacuation.
- Roof pre-seal cleanup no longer removes evacuation support pillars on every tick; prefab/sealing cleanup is roof-only and keeps solid evacuation columns until the companion is grounded outside the cavity zone.
- `ScaffoldingFlightProvider` verifies actual block placement before returning success, prefers sturdy supports for scaffolding, falls back to solid disposable blocks (dirt/cobble) when vanilla scaffolding would be unstable (e.g., above partial-height coils), and updates scaffolding placement state on direct fallback placement.
- `LocomotionController` / `ScaffoldingFlightProvider` `PILLAR_UP` jump-clearance uses the documented `+0.90` threshold OR clear AABB, and lets the companion settle before validating the next vertical transition.
- Direct controlled cavity evacuation in `BuildBlueprintAction` (fixed per-jump fill cell, solid disposable pillar, escape only when grounded outside cavity/sealing zone) plus top-down cleanup sweep for cavity scaffolding; when hover flight is available, pre-seal evacuation uses a higher exterior hover stance to avoid boundary bobbing.

## Repository Sync Gates

- [x] `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py` — indexes refreshed; `195 files, 936 links and inputs checked, 0 broken`.

# Spec - m29-spatial-perception-multiblocks-lua

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Give Muse on-demand spatial and multiblock awareness without inflating routine `/world/state` payloads, eliminate silent out-of-reach failures in `host.place_block` (and Lua world actions), and publish a verified, machine-readable `host.*` API catalog.

- [ ] **Whole-multiblock, machine & cable perception on demand (`/world/scan`):** Scanning a modded base (e.g., Mekanism SPS, reactors, machine rooms, cable runs) recognizes `machines`, `pipes_cables`, and connected `multiblocks` as whole structures (bounding box, component counts, `companion_inside`, and exposed ports/valves/controllers) without crowding out results with hundreds of raw casing blocks. Routine `/world/state` stays unchanged and lean.
- [ ] **On-demand compact spatial surroundings (`POST /world/spatial_summary`):** Muse can request a bounded, token-efficient summary of her surroundings (enclosure status, physical exits/openings with walk vs hover clearance, 6-direction clearance/obstructions, nearby cable/machine clutter, and overlapping multiblocks) without force-loading chunks.
- [ ] **No silent out-of-reach failures in `PlaceBlockAction` / Lua `host.*`:** `POST /action/place` and Lua `host.place_block` use `m28`'s grounded+hover reach navigation (never looping on `3.0` tolerance while still outside `4.5` eye reach), return structured error fields (`ok`, `error`, `reason`, `distance`, `max_reach`, `target_pos`, and compact `blockage`), and surface any failed `host.*` calls explicitly in `SkillRunAction` completion/trace output (`host_failures`) even when a script omits an `ok` check.
- [ ] **Verified `host.*` signature discovery (`GET /skills/host_api` + OpenAPI):** Every registered `host.*` binding in `LuaSandboxEngine` is documented from a single pure-Java catalog (`SkillHostApiCatalog`) with exact parameters, types, defaults, return shapes, and error codes, served at `GET /skills/host_api` and enforced by an automated 100% parity test.
- [ ] **Two-tier verification gate passes:** Automated deterministic fixtures pass (`.\gradlew.bat test build`) AND the live ATM10 checklist passes before marking `m29` as `done`.

## 2. In Scope

### A. Upgraded On-Demand `POST /world/scan` (Machines, Cables/Pipes & Whole Multiblocks)

- **New scan categories:** Extend `WorldScanner` alongside existing categories (`ores`, `containers`, `hazards`, `stations`, `portals`, `beds`, `logs`) with:
  - `machines`: vanilla/modded `BlockEntity` blocks exposing Energy or Fluid capabilities (or machine/controller/reactor/turbine/generator/interface/terminal IDs) that are not plain storage containers.
  - `pipes_cables`: modded conduits, pipes, cables, tubes, transporters, ducts, and wires detected by block ID/tag heuristics and thin non-full-cube collision geometry.
  - `multiblocks`: opt-in connected multiblock structures.
- **On-demand multiblock grouping (`MultiblockGrouper`):**
  - Add optional `include_multiblocks: boolean` on `POST /world/scan` (defaults to `false`; automatically enabled when `"multiblocks"` is included in `block_filters`).
  - Cluster connected structural blocks sharing a namespace and multiblock family (generic structural-family clustering covering `casing`, `frame`, `glass`, `port`, `valve`, `controller`, `hatch`, `vent`, `coil`, `cell`, `reactor`, `turbine`, `boiler`, `matrix`, `sps`, `evaporation`, `smeltery`, `foundry`, `assembler`, etc.) plus optional read-only reflection probes for formed state / bounds on common multiblock BlockEntities (e.g., Mekanism, ZeroCore/Extreme Reactors) when loaded.
  - Emit each multiblock as one compact record in `multiblocks`: `family`, `mod_id`, `formed` (nullable boolean), `block_count`, `bounds: { min, max, size }`, `companion_inside`, `block_types` (top IDs + counts), and `ports_and_controllers` (coordinates, block ID, exposed faces).
  - Cap per-scan clustering work (bounded visited nodes, loaded chunks only) and summarize raw casing/glass blocks belonging to a grouped multiblock so `blocks` is not saturated by 200 identical casing entries.

### B. On-Demand Spatial Surroundings (`POST /world/spatial_summary` + Lua `host.spatial_summary`)

- **New endpoint `POST /world/spatial_summary`:** Accepts `{ center?: {x, y, z}, radius?: int (default 8, clamped 3..16), include_multiblocks?: boolean (default true) }`. Never force-loads chunks and never runs automatically per tick.
- **Compact spatial payload (`SpatialSurroundingsScanner`):** Reuses `m28`'s `TraversalGeometry` and `EnclosureEscapeSolver` primitives to report:
  - `enclosed` (`boolean`), `enclosure_bounds` (nullable), and `exits` (bounded list of nearest physical openings: `pos`, `kind` in `door | gap | ceiling_opening | open_sky`, `clearance` in `walk | hover`, `distance`).
  - `directions` (`north`, `south`, `east`, `west`, `up`, `down`): clear travel distance within `radius`, first obstructing block ID, and obstruction kind (`open | wall | cable | machine | multiblock | hazard | door`).
  - `clearance`: companion's immediate `can_walk_out`, `can_hover_out`, and `standing_space` flags.
  - `obstacles_summary`: compact counts + nearest coordinates for nearby `pipes_cables`, `machines`, and `hazards`.
  - `multiblocks`: grouped multiblocks intersecting or adjacent to the scan sphere (including `companion_inside`).
- **Lua host binding:** Add synchronous `host.spatial_summary(opts?)` so Lua skills can inspect surroundings/exits on demand using the exact same bounded scanner.

### C. Explicit Lua World Actions & Zero Silent `place_block` Failures

- **Fix `PlaceBlockAction` reach navigation:** Replace `setTarget(..., 3.0)` with `m28`'s `setReachTarget` using live eye-to-hit `SURVIVAL_REACH` (`4.5`) and unobstructed ray checks (supporting both grounded and hover stances when flight is available). Cap post-arrival reach retries so an unreachable elevated/blocked spot fails promptly instead of looping until skill tick exhaustion.
- **Structured failure contract across world actions (`PlaceBlockAction`, `MineAction`, `InteractAction`, `MinecraftSkillHostBridge`):**
  - Always return `ok: false`, `error` (distinct codes including `out_of_reach`, `target_unreachable`, `trapped_in_enclosure`, `placement_rejected`, `blocked_by_entity`, `position_occupied`), `reason`, `target_pos`, `distance`, `max_reach`, and compact `blockage` (via `SpatialBlockageSummary`) when navigation/access fails.
  - Ensure `host.place_block` also supports optional `strict` or preserves exact error propagation in `ActionBackedOperation` without dropping `code`/`message`/`distance`/`blockage`.
- **Eliminate silent failures in `SkillRunAction`:** Track every failed `host.*` operation recorded during a skill run and surface a bounded `host_failures` summary list (call name, line, error code, reason, key args such as target coordinates/distance) in the skill completion payload and `step_trace` so a script that ignores a failed `host.place_block` still alerts Muse visibly.

### D. Single-Source `host.*` Signature Catalog & `GET /skills/host_api`

- **Pure-Java `SkillHostApiCatalog`:** Define machine-readable metadata for every Lua `host.*` binding (all existing v1/v2/Mod API Bridge bindings + `host.spatial_summary`): `name`, `category` (`utility | world | storage | movement | actions | crafting | knowledge | mod_api | state`), `yielding` (`boolean`), `signature`, `summary`, `params` (name, type, required, default, constraints), `returns` (fields + types), `errors` (known error codes), and a short Lua `example`.
- **Queryable endpoint `GET /skills/host_api`:** Authenticated read-only endpoint supporting optional `?category=` and `?method=` query filters, returning `api_version`, `method_count`, and the structured `methods` list.
- **100% drift-proof parity test:** Unit test asserting that the exact set of method names registered on `host` in `LuaSandboxEngine` equals `SkillHostApiCatalog.methodNames()` (missing or undocumented bindings fail the build).

## 3. Out of Scope

- Adding spatial dumps, multiblock lists, or voxel grids into `GET /world/state` (must remain lean).
- Changes to `m28`'s core A* pathfinder, jetpack/creative flight physics, or survival/combat reflexes (only reuse `m28` helpers like `TraversalGeometry`, `EnclosureEscapeSolver`, `SpatialBlockageSummary`, and `setReachTarget`).
- Mod-specific multiblock construction recipes or auto-assembling multiblocks (only generic + optional read-only detection/grouping).
- Modifying `SafetyGuard` permissions or adding external mod dependencies.

## 4. Planned Files & Modules

Paths relative to `src/main/java/dev/aurelia/` unless indicated.

| Path | Action | Purpose |
|---|---|---|
| `locomotion/MultiblockGrouper.java` | create | Pure-Java connected-component multiblock clustering, casing deduplication, and optional read-only formed/bounds enrichment |
| `locomotion/SpatialSurroundingsScanner.java` | create | Bounded on-demand spatial surroundings summary (enclosure, exits, 6-direction clearance, cables/machines/multiblocks) |
| `locomotion/WorldScanner.java` | edit | Add `machines`, `pipes_cables`, `multiblocks` categories and opt-in `include_multiblocks` integration |
| `action/PlaceBlockAction.java` | edit | Use `m28` grounded+hover `setReachTarget`, prevent out-of-reach loops, return explicit `distance`/`max_reach`/`blockage` diagnostics |
| `skills/SkillHostApiCatalog.java` | create | Single-source machine-readable signature, param, return, error, and example catalog for all `host.*` bindings |
| `skills/SkillHostBridge.java`, `skills/MinecraftSkillHostBridge.java`, `skills/LuaSandboxEngine.java`, `skills/SkillRunAction.java` | edit | Add `host.spatial_summary`, propagate structured failure metadata, surface `host_failures` on skill completion, expose registered method names for parity test |
| `bridge/BridgeState.java`, `bridge/BrainBridgeServer.java`, `player/CompanionSessionManager.java` | edit | Wire `include_multiblocks` on `POST /world/scan`, add `POST /world/spatial_summary` and `GET /skills/host_api` |
| `src/main/resources/openapi/aurelia-openapi.yaml`, `_shared/api-contract.md`, `_shared/subsystems-advanced.md`, `README.md`, `map/objects/engine/locomotion-and-scanner.md`, `map/objects/engine/lua-skill-runtime.md` | edit | Sync OpenAPI schema, contract docs, `host.*` documentation, and codebase map |
| `src/test/java/dev/aurelia/` (repo root) | create / edit | Unit/fixture tests for `MultiblockGrouper`, `SpatialSurroundingsScanner`, `PlaceBlockAction` reach diagnostics, `SkillRunAction` `host_failures`, `SkillHostApiCatalog` 100% parity, and `BrainBridgeServerTest` OpenAPI sync |

## 5. Architecture / Contract Impact

- **Locked decisions (`_shared/decisions.md`):** Preserved (pure 2-layer architecture, 20 TPS tick safety, Cobalt Lua 5.2 sandbox, strict `SafetyGuard`, zero forced chunk loading).
- **REST / OpenAPI contract (`_shared/api-contract.md`, `aurelia-openapi.yaml`):**
  - Backwards-compatible addition of optional `include_multiblocks` + `machines`/`pipes_cables`/`multiblocks` filters and `multiblocks` response array on `POST /world/scan`.
  - New authenticated endpoints: `POST /world/spatial_summary` and `GET /skills/host_api`.
  - Enriched error payload fields (`distance`, `max_reach`, `target_pos`, `blockage`) on `POST /action/place` and `host_failures` summary on `POST /skills/run` completion.
- **Advanced subsystems (`_shared/subsystems-advanced.md`):** Update Host API binding count (`28`, adding `host.spatial_summary`), `GET /skills/host_api`, and `host_failures` surfacing.

## 6. Verification Plan (for `02_deliver`)

### Tier 1 — Automated Deterministic Suite
1. Run `.\gradlew.bat test build` and verify zero failures, including `BrainBridgeServerTest` OpenAPI parity (`operationId`, route coverage, schema version).
2. **`MultiblockGrouper` fixtures:** Model a 7×7×7 Mekanism-style SPS (`sps_casing`, `structural_glass`, `sps_port`) plus an adjacent unrelated chest/cable run; assert single grouped multiblock with accurate `bounds`, `block_count`, `ports_and_controllers`, `companion_inside` (`true` inside, `false` outside), and casing deduplication so `blocks` is not flooded.
3. **`SpatialSurroundingsScanner` fixtures:** Model (a) an enclosed room with a ceiling opening, (b) a hermetically sealed room, and (c) a corridor cluttered with thin cables and machines; assert accurate `enclosed`, `exits` (`walk` vs `hover`), 6-direction obstruction reports, and zero chunk loading outside loaded bounds.
4. **Lua `host.place_block` & `SkillRunAction` fixtures:** Test out-of-reach placement (reachable via approach vs blocked/unreachable); assert explicit `ok=false`, `error`, `distance`, `max_reach`, `blockage`, no infinite reach retry loop, and visible `host_failures` reported even when the Lua script does not assert `res.ok`.
5. **`SkillHostApiCatalog` parity test:** Assert exact 1:1 set equality between `LuaSandboxEngine`'s registered `host.*` bindings and `SkillHostApiCatalog.methodNames()`, plus non-empty `signature`, `params`, `returns`, and `errors` on every entry, and verify `GET /skills/host_api` filtering (`?category=`, `?method=`).

### Tier 2 — Mandatory Live ATM10 Verification Gate (Required Before `done`)
6. Build the mod JAR and verify live in the owner's real **ATM10** world (recording pass/fail results in `check.md`):
   - Call `POST /world/scan` with `include_multiblocks: true` near a real Mekanism SPS and modded machine/cable area — confirm the whole SPS appears as one multiblock with ports/valves, plus cables/machines detected cleanly.
   - Call `POST /world/spatial_summary` both inside and outside the SPS — confirm accurate `companion_inside`, exits, and direction clearance without lagging TPS or changing `/world/state`.
   - Run a Lua skill calling `host.place_block` on an out-of-reach reachable spot (auto-approaches and places) and on a blocked/unreachable spot (fails loudly with `error`, `distance`, `max_reach`, and `host_failures` visible even if script ignores `res.ok`).
   - Call `GET /skills/host_api` and verify Muse can inspect exact `host.*` signatures directly.
7. Run `python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

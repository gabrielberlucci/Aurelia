# Delivery Summary - m29-spatial-perception-multiblocks-lua

Brief: [CONTEXT.md](CONTEXT.md) - Spec: [spec.md](spec.md) - Check: [check.md](check.md)

## What Was Built

- **On-demand multiblock/machine/cable perception:** `POST /world/scan` now classifies `machines`, `pipes_cables`, and optional `multiblocks` (`include_multiblocks: false` by default, auto-enabled by a `multiblocks` filter). `MultiblockGrouper` clusters connected structural blocks by namespace/family with bounded visits, emits compact bounds/block-count/block-types/ports-and-controllers/`companion_inside`/nullable formed probe records, and deduplicates raw casing/glass blocks from `blocks`. `GET /world/state` was left untouched and lean.
- **On-demand compact spatial surroundings:** `POST /world/spatial_summary` and Lua `host.spatial_summary(opts?)` reuse `EnclosureEscapeSolver` + `TraversalGeometry` primitives to report `enclosed`, `enclosure_bounds`, nearest `exits` (`door|gap|ceiling_opening|open_sky`, `walk|hover`), 6-direction clearance/obstruction kinds, immediate clearance flags, compact obstacle counts + nearest coordinates, and overlapping grouped multiblocks. Radius defaults to 8 (clamped 3..16), never force-loads chunks, and never runs per tick.
- **Explicit `place_block`/world action failures:** `PlaceBlockAction` uses grounded+hover `LocomotionController.setReachTarget` with live eye-to-hit 4.5 reach + unobstructed interaction ray checks, caps post-arrival retries, and returns structured `ok=false`, `error`, `reason`, `distance`, `max_reach`, `target_pos`, and compact `blockage` fields. `MineAction`/`InteractAction` use the same reach/ray navigation + structured failure contract; `MinecraftSkillHostBridge.ActionBackedOperation` preserves structured failure fields. `SkillStepTrace`/`SkillRunAction` record every failed `host.*` call in a bounded `host_failures` list surfaced on completion/failure/cancel payloads and `step_trace` even when scripts ignore `res.ok`.
- **Single-source host API catalog and endpoint:** `SkillHostApiCatalog` documents all 28 `host.*` bindings (name, category, yielding, signature, params/types/defaults/constraints, returns, errors, Lua example) including `host.spatial_summary`; `GET /skills/host_api` supports `?category=`/`?method=`; static validation and a 100% runtime parity test enforce exact set equality with `LuaSandboxEngine` registrations.
- **Contract/docs sync:** OpenAPI (`info.version` 1.12.0, 66 paths/67 REST routes, new paths/schemas, operationIds), `_shared/api-contract.md`, `_shared/subsystems-advanced.md`, `README.md`, and both engine map cards updated.

## Files Created or Changed

- `src/main/java/dev/aurelia/locomotion/MultiblockGrouper.java` - pure-Java connected-component clustering, structural classification, port/face extraction, bounded BFS, optional formed/bounds enrichment.
- `src/main/java/dev/aurelia/locomotion/SpatialSurroundingsScanner.java` - pure-Java bounded surroundings summary reusing enclosure/traversal primitives with strict loaded-chunk guards.
- `src/main/java/dev/aurelia/locomotion/WorldScanner.java` - new scan categories, optional multiblock grouping/dedup, live spatial/multiblock/reflection adapters, `spatialSummary` entrypoint.
- `src/main/java/dev/aurelia/action/ReachDiagnostics.java` - pure-Java shared structured reach failure payload/retry policy helpers.
- `src/main/java/dev/aurelia/action/PlaceBlockAction.java` - live-reach `setReachTarget`, capped retries, structured diagnostics across placement failures; chest pull uses reach navigation.
- `src/main/java/dev/aurelia/action/MineAction.java`, `src/main/java/dev/aurelia/action/InteractAction.java` - live-reach/ray navigation with capped retries and structured `distance`/`max_reach`/`target_pos`/`blockage` failures.
- `src/main/java/dev/aurelia/skills/SkillHostApiCatalog.java` - single-source metadata catalog for all 28 `host.*` methods and filtered response builder.
- `src/main/java/dev/aurelia/skills/SkillHostBridge.java`, `MinecraftSkillHostBridge.java`, `LuaSandboxEngine.java`, `LuaStaticValidator.java`, `SkillStepTrace.java`, `SkillRunAction.java` - `host.spatial_summary`, registered binding exposure, catalog-driven validator allow-list, structured failure propagation, bounded `host_failures` + trace error/reason surfacing.
- `src/main/java/dev/aurelia/bridge/BridgeState.java`, `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java` - `include_multiblocks` scan wire, `POST /world/spatial_summary`, `GET /skills/host_api`, session wiring.
- `src/main/resources/openapi/aurelia-openapi.yaml` - 2 new paths, updated scan/run/place contracts, new multiblock/spatial/catalog schemas, operationIds.
- `_shared/api-contract.md`, `_shared/subsystems-advanced.md`, `README.md`, `map/objects/engine/locomotion-and-scanner.md`, `map/objects/engine/lua-skill-runtime.md` - contract, host API 28-method docs, failure surfacing, route counts, and map refresh.
- Tests: `src/test/java/dev/aurelia/locomotion/MultiblockGrouperTest.java`, `.../SpatialSurroundingsScannerTest.java`, `.../action/PlaceBlockActionReachDiagnosticsTest.java`, `.../skills/SkillHostApiCatalogParityTest.java`; updated `BrainBridgeServerTest`, `LuaHostApiV2Test`, `LuaStaticValidatorTest`.

## Verification Results

- `check.md` verdict: `pass` (Tier 1 automated gate green; Tier 2 live ATM10 owner test accepted).
- `.\gradlew.bat test build`: `BUILD SUCCESSFUL`, 334 tests / 70 suites, 0 failures, 0 errors, 0 skipped; JAR built at `build/libs/aurelia-1.12.0.jar` (2,413,034 bytes).
- Index/link check: `_shared` (7), `milestones` (30), map clusters (core 5, companion 6, engine 8, storage-memory 4, providers-adapters 7, processes 6); `191 files, 926 links and inputs checked, 0 broken`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: the implementation also touched `MineAction`/`InteractAction` to satisfy the spec's cross-action structured failure contract, and added `ReachDiagnostics.java` as a pure-Java helper so reach diagnostics are offline-testable without loading Minecraft classes.
- Follow-ups: owner live ATM10 testing accepted m29 (multiblock, water, and expanded perception verified). Deferred follow-up for a later milestone/change: building an SPS currently attempts placement from inside the shell; revisit blueprint/placement face-and-target selection to build from outside. No commit or push was performed.


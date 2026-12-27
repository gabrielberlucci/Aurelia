# Delivery Summary - m11-blueprint-schematics-builder

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Pure-Java Blueprint Engine & Transforms:** Immutable `Blueprint` model (`maxBlueprintBlocks = 65536`, `MAX_AXIS_LENGTH = 128`, SHA-256 `contentHash`), `BlockStateTransform` (canonical `mod:block[k=v,...]`, clockwise Y-rotations `0|90|180|270`, X/Z mirrors updating directional properties, palette remap preserving compatible properties), and `BlueprintPrimitiveCompiler` (11 primitives, symbolic palettes with `BlockPaletteIndex` lookup hook, and overrides).
- **Binary NBT & Schematic Parsers + Disk Store:** Zero-dependency bounded `PureNbtReader` (GZIP-aware, 32 MiB cap, depth 64), `SchematicParser` for vanilla `.nbt`, Litematica `.litematic` (negative region sizes + cross-64-bit-word tightly packed `BlockStates`), and Sponge `.schem` v2/v3 varint `BlockData`, plus path-traversal-safe `BlueprintStore` for `config/aurelia/schematics/`.
- **BOM, Palette Remapping & Storage Integration:** `BomCalculator` computes exact survival counts (double slabs = 2, upper doors/bed heads/tall plant uppers = 0), diffs world blocks at origin, cross-references `UnifiedStorageService` (`inventory -> backpack -> network -> base_chest_map`), flags rare items via `SafetyGuard`, detects unloaded mod blocks, and suggests visually similar substitutes via `BlockPaletteIndex`.
- **Optional Dist-Isolated 3D Ghost Preview & Confirmation Gate:** Common/dist-safe `GhostPreviewPayload` (optional S2C chunked gzipped channel on `AureliaPayloads`, `<= 240 KiB` per chunk) and strictly `Dist.CLIENT` `GhostPreviewRenderer` (`RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS`, translucent tinted boxes + outlines, distance culled `<= 64`, FPS capped). `POST /build/preview` hard-denies foreign FTB Chunks claims and issues `ConfirmationManager` prompts unless `/muse trust` is active or `requirePreviewConfirmation == false`.
- **Survival Placement Engine & Anti-Crash Checkpoints:** `BuildPlanOrderer` (bottom-up Y, solid before attached, serpentine `(x, z)`), `BuildCheckpointStore` (atomic `<world>/data/aurelia_build_checkpoints.json`, max 32, Base64 bitmask, corrupt-file backup), `BuildBlueprintAction` (reach `<= 4.5`, `FlightHierarchy` + auto-cleaned temporary scaffolding, backpack/`base_chest_map` restock, real item consumption, exact `BlockState` placement, incremental Ghost Preview updates), and `BlueprintManager`.
- **REST API, Config, Commands & OpenAPI (`0.8.0`):** All 7 `/build/*` routes (4 MiB body limit on `POST /build/schematic/upload`), `[builder]` common config, Ghost Preview client config, `/muse build <status|preview clear|pause|resume [build_id]|cancel>`, and `aurelia-openapi.yaml` bumped to `0.8.0`.

## Files Created or Changed

- `src/main/java/dev/aurelia/builder/Blueprint.java` — pure-Java immutable blueprint model, ID/slug validation, transforms, SHA-256 hash
- `src/main/java/dev/aurelia/builder/BlockStateTransform.java` — pure-Java blockstate parser/formatter, rotation/mirror/remap transforms
- `src/main/java/dev/aurelia/builder/BlueprintPrimitiveCompiler.java` — pure-Java 11-primitive + palette + override compiler
- `src/main/java/dev/aurelia/builder/PureNbtReader.java` — bounded GZIP-aware pure-Java binary NBT reader
- `src/main/java/dev/aurelia/builder/SchematicParser.java` — `.nbt`, `.litematic`, and `.schem` v2/v3 parsers
- `src/main/java/dev/aurelia/builder/BlueprintStore.java` — safe disk store & mtime/size cache for `config/aurelia/schematics/`
- `src/main/java/dev/aurelia/builder/BomCalculator.java` — BOM, world diff, storage stock, rare-item flags, remap suggestions
- `src/main/java/dev/aurelia/builder/BuildCheckpointStore.java` — atomic per-world checkpoint persistence with Base64 bitmasks
- `src/main/java/dev/aurelia/builder/BuildPlanOrderer.java` — bottom-up serpentine, solid-before-attached placement orderer
- `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` — 20 TPS Survival placement `CompanionAction`
- `src/main/java/dev/aurelia/builder/BlueprintManager.java` — server-side builder coordinator
- `src/main/java/dev/aurelia/network/GhostPreviewPayload.java` — dist-safe optional S2C gzipped chunked preview payload
- `src/main/java/dev/aurelia/network/AureliaPayloads.java` — register optional `GhostPreviewPayload` channel & client hook
- `src/main/java/dev/aurelia/client/GhostPreviewRenderer.java` — `Dist.CLIENT` 3D translucent/outline ghost renderer
- `src/main/java/dev/aurelia/client/AureliaClientMod.java` — wire `GhostPreviewRenderer`, render listener, and logout cleanup
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — `[builder]` section and clamped resolvers
- `src/main/java/dev/aurelia/config/AureliaClientConfig.java` — `showGhostPreview`, `ghostPreviewOpacity`, `ghostPreviewMaxRenderBlocks`
- `src/main/java/dev/aurelia/command/MuseCommands.java` — `/muse build <status|preview clear|pause|resume [build_id]|cancel>`
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — `/build/*` request DTOs and `WorldOperations` callbacks
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — 7 `/build/*` routes and 4 MiB body limit for `/build/schematic/upload`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — own `BlueprintManager`, shutdown flush, `/build/*` + command hooks
- `src/main/java/dev/aurelia/AureliaMod.java` — pass `[builder]` config suppliers and wire `WorldOperations`
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `0.8.0` documenting all 7 `/build/*` endpoints
- `src/test/java/dev/aurelia/builder/BlueprintPrimitiveAndTransformTest.java` — primitive, override, rotation, mirror, remap tests
- `src/test/java/dev/aurelia/builder/SchematicParserTest.java` — binary `.nbt`, `.litematic`, `.schem` v2/v3, and path-safety tests
- `src/test/java/dev/aurelia/builder/BomAndCheckpointTest.java` — BOM, ordering, checkpoint bitmask & corrupt backup tests
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — offline HTTP tests for all 7 `/build/*` routes & OpenAPI `0.8.0`
- `map/objects/engine/blueprint-builder.md` — new system-map card
- `map/objects/companion/client-module-and-mixins.md`, `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/core/config-and-commands.md`, `map/effects/CONTEXT.md` — updated map cards

## Verification Results

- `check.md` verdict: `pass`
- Isolation checks: `CLIENT_ISOLATION=OK (0 forbidden imports)`, `PURE_JAVA_SPLIT=OK (0 MC/SLF4J imports in pure core)`
- Offline build & tests: `./gradlew.bat test build --no-daemon` — `BUILD SUCCESSFUL` (`129 tests completed, 0 failed`)
- Live NeoForge 1.21.1 dedicated server: verified OpenAPI `0.8.0`, primitive creation, `.litematic` & `.schem` v3 uploads, list, BOM + `base_chest_map` stock + `palette_remap`, preview confirmation gate (`409 confirmation_required`), Survival item consumption + exact `BlockState` placement (`oak_stairs`, `oak_log`, `torch`), partial checkpoint pause (`4/9` `missing_materials`) & resume (`9/9` with `0` duplicates), `/muse build` commands, and `0` Aurelia log errors.

## Deviations & Follow-Ups

- Deviations from `spec.md`: Fixed a real bug discovered by unit tests where `roof_gable`'s ridge `axis` leaked onto stair blockstate properties (scoped primitive `axis` injection to exclude `roof_gable`).
- Post-SP manual test fixes (rebuilt & re-verified with `./gradlew.bat test build --no-daemon`, `129/129` passing):
  - Switched non-multipart placement in `BuildBlueprintAction.placeExactState` from `UPDATE_KNOWN_SHAPE` to `Block.UPDATE_ALL` + `Block.updateFromNeighbourShapes(...)` (when connection/shape properties are not explicitly locked) so glass panes, fences, walls, iron bars, and stair corners connect naturally.
  - Updated `BuildBlueprintAction.statesMatch` (and `BlueprintManager.buildWorldDiff`) to compare only properties explicitly specified in the blueprint string, preventing false obstructions on auto-connected blocks.
  - Updated `cleanupScaffoldingImmediate` (plus `BlueprintManager` / `CompanionSessionManager` pause/cancel/shutdown paths) to return removed temporary scaffolding items to Muse's inventory (or drop when full).
- Follow-ups for next milestones:
  - Phase 5: Wave 2 mod adapters (`StorageNetworkAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) and `capture_player_view()`.

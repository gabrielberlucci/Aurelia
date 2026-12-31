---
type: object
title: Blueprint & Schematics Builder Engine
description: Pure-Java blueprint/schematic parsers (.nbt/.litematic/.schem), BOM/remap, survival builder with anti-crash checkpoints, and optional 3D Ghost Preview
cluster: engine
universe: live
status: verified
verified: 2026-12-31 (commit f5ca053 on main)
entity: src/main/java/dev/aurelia/builder/BlueprintManager.java
---

# Blueprint & Schematics Builder Engine

Phase 4 Building & Schematics subsystem combining a pure-Java blueprint compiler and binary schematic parsers (`.nbt`, `.litematic`, `.schem`), Bill of Materials (BOM) & palette remapping cross-referenced with `UnifiedStorageService`, optional dist-isolated client **3D Ghost Preview** with confirmation gating, and a Survival 20 TPS `BuildBlueprintAction` with atomic anti-crash checkpoints.

## Why this shape

Splitting pure-Java classes (`Blueprint`, `BlockStateTransform`, `BlueprintPrimitiveCompiler`, `PureNbtReader`, `SchematicParser`, `BlueprintStore`, `BomCalculator`, `BuildCheckpointStore`, `BuildPlanOrderer`, `GhostPreviewSupport`, `BlueprintSpatialPlanner`, `BlueprintWorkScheduler`, `BatchRestockPlanner`, `BuildEscapePolicy`) and a dist-safe shared `BlockStateResolver` from Minecraft server/client wiring keeps parsing, rotation/mirroring, BOM math, palette-indexed preview encoding, layer slicing, 3D voxel DDA raycasting, cavity analysis, dynamic scheduling, batch restock planning, escape safety filtering, and checkpoint recovery fast and offline-testable in JUnit 5 with zero external dependencies, while keeping `GhostPreviewRenderer`, `GhostPreviewVirtualLevel`, and `GhostPreviewHudOverlay` strictly under `Dist.CLIENT` so vanilla clients and headless dedicated servers remain unaffected.

## Shape

- **Pure-Java core (`dev.aurelia.builder`):**
  - `Blueprint` & `BlockStateTransform`: immutable normalized model (`maxBlueprintBlocks = 65536`, `MAX_AXIS_LENGTH = 128`), SHA-256 `contentHash`, deterministic clockwise Y-rotations (`0|90|180|270`) and X/Z mirrors updating directional properties (`facing`, `axis`, `rotation`, `hinge`, `north/south/east/west`, `shape`).
  - `BlueprintPrimitiveCompiler`: compiles 11 primitives (`box`, `hollow_box`, `walls`, `floor`, `line`, `pillar`, `cylinder`, `dome`, `roof_gable`, `stairs_run`, `frame`), symbolic palettes (with `PaletteResolver` wired to `BlockPaletteIndex`), and overrides.
  - `PureNbtReader` + `SchematicParser`: bounded GZIP-aware NBT reader (32 MiB decompressed cap, depth 64) parsing vanilla `.nbt`, Litematica `.litematic` (negative region sizes + cross-64-bit-word packed `BlockStates`), and Sponge `.schem` v2/v3 varint `BlockData`.
  - `BlueprintStore`: manages `config/aurelia/schematics/` with strict path-traversal rejection, atomic writes, and mtime/size metadata cache.
  - `BomCalculator`, `BuildCheckpointStore`, `BuildPlanOrderer`: multi-part item counts (double slabs, doors, beds), world-origin diffing, storage tier cross-reference, rare-item flags, bottom-up serpentine/solid-before-attached ordering, and atomic `<world>/data/aurelia_build_checkpoints.json` persistence (`MAX_CHECKPOINTS = 32`, Base64 bitmask, corrupt-file backup).
  - `GhostPreviewSupport` (pure-Java) + `BlockStateResolver` (dist-safe common): render/layer modes (`models|boxes`, `all|single|upto`), inspector integration mode policy (`auto|always|never` deciding Jade vs built-in HUD vs WTHIT/TOP coexistence), immutable `LayerFilter` clamping/stepping, chunk-local palette-indexed JSON encoding/decoding (legacy 4-tuple backwards-compatible), `VIEW_OPTIONS` JSON, 3D Amanatides & Woo DDA voxel raycaster, inspector property formatter, and single-source-of-truth canonical string -> `BlockState` resolver shared by `BuildBlueprintAction` and `GhostPreviewRenderer`.
  - `BlueprintSpatialPlanner` (pure-Java): padded 3D exterior flood-fill classifying enclosed interior cavities, cavity-sealing shells, interior-contained fixtures, exterior-preferred scaffolding cells/penalties, and top-down clear plans (`OBSTRUCTION`, `INTRUSIVE_BLOCK`, `FLUID_SOURCE`).
  - `BlueprintWorkScheduler` (pure-Java): `placedBitmask`-compatible bottom-up frontier scheduler prioritizing interior-contained blocks before cavity-sealing shells, nearest-cluster selection, bounded defer/retry queues, attached-block dependency cascades, and max-progress diagnostics (`placed_count`, `remaining_count`, `missing_materials`, `blocked_positions`).
  - `BatchRestockPlanner` (pure-Java): lookahead BOM shopping list plus BOM-safe disposable scaffolding reserve fitting free inventory slots without consuming units reserved for remaining blueprint BOM.
  - `BuildEscapePolicy` (pure-Java): emergency self-placed breach filter allowing safe non-`BlockEntity` casing/stone intact drops and rejecting foreign/unsafe/BlockEntity blocks and fragile/glass blocks without Silk Touch.
- **Server builder & coordinator:** `BuildBlueprintAction` (`CompanionAction` in `ActionRunner`) now runs a top-down clear phase when `clear_obstructions = true` (including intrusive interior blocks and fluid-source displacement), uses `BlueprintSpatialPlanner`/`BlueprintWorkScheduler` for 3D cavity-aware scheduling, applies anti-hitbox sidestep, flight-first hover with seamless non-destructive scaffolding fallback (`LocomotionController.setBuildReachTarget`, BOM-reserved scaffolding, exterior-preferred placement costs), target-cell scaffold cleanup (even with `clear_obstructions = false`), pre-seal interior cleanup and direct controlled solid-block evacuation out of enclosed cavities (fixed fill cell, jump clearance, grounded-exit check), top-down scaffolding dismantling plus cavity safety sweep, bounded emergency escape (hover/scaffolding/dismantle then safe self-placed breach and re-queue), batch provider/`base_chest_map` restocking (one chest visit withdraws the whole needed batch), and max-progress pauses with structured `missing_materials`/`blocked_positions`/`remaining_count` summary while preserving existing `code`/`reason`/`missing_item`/`blockage` fields. It still enforces reach (`<= 4.5`), `SafetyGuard` claim/rare-item/player-block rules, real item consumption (capturing a 1-count `ItemStack` copy preserving `DataComponents`), exact `BlockState` placement (plus `BlockItem.updateCustomBlockEntityTag`, isolated `setPlacedBy`, and neighbor `blockUpdated` notifications for non-multipart `BlockEntity` blocks), incremental `GhostPreviewPayload.UPDATE_PLACED` updates, and `build_*` events. `BlueprintManager` wires store, BOM, checkpoints, palette-populated preview broadcasts (`previewBuild` and `prepareSkillBuild`), per-player `sendPreviewViewOptions` (`ACTION_VIEW_OPTIONS`), `ConfirmationManager` gating, and `prepareSkillBuild(...)` (used by Lua Host API v2 `host.build_blueprint` to enforce `[skills].directBlueprintMaxBlocks`, compile `inline_blueprint` or load saved `blueprint_id`, and return a `BuildBlueprintAction` or `confirmation_required` Ghost Preview without calling `actionRunner.start(...)`).

Citations: `src/main/java/dev/aurelia/builder/BlueprintManager.java:1-120`, `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java:1-160`, `src/main/java/dev/aurelia/builder/SchematicParser.java:1-120`, `src/main/java/dev/aurelia/builder/BuildCheckpointStore.java:1-90`, `src/main/java/dev/aurelia/builder/GhostPreviewSupport.java:1-120`, `src/main/java/dev/aurelia/builder/BlockStateResolver.java:1-50`

## Connected to

- **owns:** `BlueprintStore`, `BuildCheckpointStore`, `BuildBlueprintAction`, `Blueprint`, `BlockStateTransform`, `BlueprintPrimitiveCompiler`, `PureNbtReader`, `SchematicParser`, `BomCalculator`, `BuildPlanOrderer`, `GhostPreviewSupport`, `BlockStateResolver`, `BlueprintSpatialPlanner`, `BlueprintWorkScheduler`, `BatchRestockPlanner`, `BuildEscapePolicy`
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [ActionRunner and CompanionActions](action-runner-and-actions.md), [SafetyGuard](safety-guard.md), [Lua Skill Runtime](lua-skill-runtime.md) (`prepareSkillBuild`), [UnifiedStorageService](../storage-memory/unified-storage-service.md), [ModpackKnowledgeService](../core/modpack-knowledge.md), [Client Module, Payloads, and Mixins](../companion/client-module-and-mixins.md) (`GhostPreviewPayload`, `GhostPreviewRenderer`, `GhostPreviewHudOverlay`, `AureliaJadePlugin`), [BrainBridgeServer](../core/brain-bridge-server.md) (`/build/*`), [Config and Commands](../core/config-and-commands.md) (`[builder]`, `/aurelia build`)
- **looks-like-but-is-not:** Creative `/fill` or block-entity cloning (strictly Survival item consumption and authentic `BlockState` placement)

## If you change this

- **Hits:** Changing checkpoint schema requires updating `BuildCheckpointStore` serialization and `GET /build/checkpoint` OpenAPI schema; changing `GhostPreviewPayload` format must stay compatible with `GhostPreviewRenderer` and `AureliaPayloads.PROTOCOL_VERSION`. Keep all pure-Java builder classes free of `net.minecraft.*`, `org.slf4j.*`, and `net.neoforged.*` imports.
- **Does not hit:** Vanilla clients lacking Aurelia (`GhostPreviewPayload` is registered on `optional()`).

## Surfaces

| Surface | Role |
|---|---|
| `POST /build/blueprint/create`, `POST /build/schematic/upload`, `GET /build/schematic/list`, `POST /build/bom`, `POST /build/preview`, `POST /build/execute`, `GET /build/checkpoint` | 7 REST endpoints (4 MiB body cap on upload) |
| `/aurelia build <status\|preview <clear\|layer <all\|single\|upto\|up\|down> [y]\|mode <models\|boxes>>\|pause\|resume [build_id]\|cancel>` | operator status, per-player preview controls, and lifecycle controls |
| `config/aurelia/schematics/` & `<world>/data/aurelia_build_checkpoints.json` | disk persistence |

## See

- Manager: [BlueprintManager.java](../../../src/main/java/dev/aurelia/builder/BlueprintManager.java)
- Action: [BuildBlueprintAction.java](../../../src/main/java/dev/aurelia/builder/BuildBlueprintAction.java)
- Parsers: [SchematicParser.java](../../../src/main/java/dev/aurelia/builder/SchematicParser.java), [PureNbtReader.java](../../../src/main/java/dev/aurelia/builder/PureNbtReader.java)
- Tests: [BlueprintPrimitiveAndTransformTest.java](../../../src/test/java/dev/aurelia/builder/BlueprintPrimitiveAndTransformTest.java), [SchematicParserTest.java](../../../src/test/java/dev/aurelia/builder/SchematicParserTest.java), [BomAndCheckpointTest.java](../../../src/test/java/dev/aurelia/builder/BomAndCheckpointTest.java), [GhostPreviewSupportTest.java](../../../src/test/java/dev/aurelia/builder/GhostPreviewSupportTest.java), [BlueprintSpatialPlannerTest.java](../../../src/test/java/dev/aurelia/builder/BlueprintSpatialPlannerTest.java), [BlueprintWorkSchedulerTest.java](../../../src/test/java/dev/aurelia/builder/BlueprintWorkSchedulerTest.java), [BatchRestockPlannerTest.java](../../../src/test/java/dev/aurelia/builder/BatchRestockPlannerTest.java), [BuildEscapePolicyTest.java](../../../src/test/java/dev/aurelia/builder/BuildEscapePolicyTest.java)
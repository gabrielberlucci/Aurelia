# Spec - m11-blueprint-schematics-builder

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] **Unified Blueprint format & primitive compiler:** Pure-Java `Blueprint` model and `BlueprintPrimitiveCompiler` compile declarative geometric primitives (`box`, `hollow_box`, `walls`, `floor`, `line`, `pillar`, `cylinder`, `dome`, `roof_gable`, `stairs_run`, `frame`), symbolic palettes (explicit block states or `BlockPaletteIndex` color/shape lookups), block-by-block point overrides, and deterministic 90° Y-rotations / X-Z mirrors (updating directional block properties) into normalized blueprints persisted under `config/aurelia/schematics/`.
- [ ] **Schematic parsers (`.nbt`, `.litematic`, `.schem`):** Pure-Java `PureNbtReader` + `SchematicParser` load vanilla Structure `.nbt`, Litematica `.litematic` (including negative region sizes and cross-long bit-packed `BlockStates`), and Sponge Schematic `.schem` (v2 and v3 varint `BlockData`) from both the local `config/aurelia/schematics/` folder and base64 uploads via `POST /build/schematic/upload`.
- [ ] **BOM & Palette Remapping integrated with Unified Storage:** `BomCalculator` computes exact item requirements for any blueprint (with optional `palette_remap` and world-origin diffing to exclude already-placed matching blocks), cross-references availability across `UnifiedStorageService` (`inventory` -> `backpack` -> `network` -> `base_chest_map`), flags unloaded/missing blocks, flags rare items (`SafetyGuard`), and suggests in-stock/visually-similar substitutes via `BlockPaletteIndex`.
- [ ] **Optional Client 3D Ghost Preview & Confirmation Gate:** Dist-isolated `GhostPreviewPayload` (optional S2C channel on `AureliaPayloads`) + `GhostPreviewRenderer` (`Dist.CLIENT`, `RenderLevelStageEvent`) render translucent/outlined ghost blocks at the target origin for Aurelia clients while keeping vanilla clients and headless dedicated servers 100% unaffected. `POST /build/preview` validates `SafetyGuard` claims across the bounding box, broadcasts the preview, and issues a `ConfirmationManager` prompt before building (unless `/muse trust` is active or `requirePreviewConfirmation` is disabled).
- [ ] **Survival Placement Engine & Anti-Crash Checkpoints:** `BuildBlueprintAction` (`CompanionAction` in `ActionRunner`) places blocks bottom-up layer by layer in 100% Survival — enforcing reach (`<= 4.5`), `SafetyGuard` (foreign claims hard-denied, player-block/rare-item rules enforced), `FlightHierarchy` (`CREATIVE_FLIGHT` -> Elytra -> auto-cleaned temporary scaffolding), real item consumption (with automatic restocking from backpacks and indexed `base_chest_map` chests), exact `BlockState` placement (stairs/slabs/doors/logs/orientation), and atomic checkpoints persisted to `<world>/data/aurelia_build_checkpoints.json` that survive crashes/restarts and resume cleanly via `POST /build/execute` (`resume_build_id`) or `/muse build resume`.
- [ ] **REST Endpoints, Config, Commands, OpenAPI & Verification:** All 7 `/build/*` routes (`POST /build/blueprint/create`, `POST /build/schematic/upload`, `GET /build/schematic/list`, `POST /build/bom`, `POST /build/preview`, `POST /build/execute`, `GET /build/checkpoint`), `[builder]` common config, Ghost Preview client config, `/muse build <status|preview clear|pause|resume|cancel>`, and `aurelia-openapi.yaml` (`0.8.0`) are implemented, covered by offline JUnit 5 tests, and verified live on a NeoForge 1.21.1 dedicated server.

## 2. In Scope

### 2.1 Unified Blueprint Model, Transforms & Primitive Compiler (Pure Java)
- **`Blueprint` & `BlueprintBlock` (`dev.aurelia.builder.Blueprint`):**
  - Immutable normalized representation: `blueprintId` (`[a-z0-9_-]{1,64}`), `name`, `format` (`"blueprint"` | `"nbt"` | `"litematic"` | `"schem"`), `sizeX`, `sizeY`, `sizeZ`, `palette` (`List<String>` canonical blockstate strings e.g. `"minecraft:oak_stairs[facing=north,half=bottom]"`), `blocks` (sparse list of `{ x, y, z, paletteIndex }`), `tags`, `author`, `createdAt`, `contentHash` (SHA-256).
  - Enforces hard safety bounds (`maxBlueprintBlocks` default `65536`, max axis `128`) on create, parse, and upload.
- **`BlockStateTransform` (`dev.aurelia.builder.BlockStateTransform`, pure Java):**
  - Parses and formats canonical `mod:block[k=v,...]` strings without Minecraft classes.
  - Applies deterministic Y-axis rotation (`0 | 90 | 180 | 270` degrees clockwise) and mirroring (`none | x | z`) to both relative `(x, y, z)` coordinates (re-normalizing min corner to `(0, 0, 0)`) and directional blockstate properties (`facing`, `axis`, `rotation`, `hinge`, `north`/`south`/`east`/`west`).
- **`BlueprintPrimitiveCompiler` (`dev.aurelia.builder.BlueprintPrimitiveCompiler`, pure Java):**
  - Compiles JSON blueprints containing:
    - `palette`: map of symbolic key -> either a literal blockstate string OR a decor lookup descriptor `{ color_hex?, hue_range?, shape?, mod_id?, fallback }` resolved via an injected `PaletteResolver` (wired to `BlockPaletteIndex` in Minecraft).
    - `primitives`: ordered list of operations (`box`, `hollow_box`, `walls`, `floor`, `line`, `pillar`, `cylinder`, `dome`, `roof_gable`, `stairs_run`, `frame`), each with bounds/origin/size, symbolic `material` (or `"air"` to carve openings like doors/windows), and optional orientation (`axis`, `facing`, `hollow`).
    - `overrides`: ordered list of exact `{ x, y, z, material_or_block }` entries applied after primitives.

### 2.2 Binary NBT & Schematic Parsers + Disk Store (Pure Java)
- **`PureNbtReader` (`dev.aurelia.builder.PureNbtReader`, pure Java):**
  - Lightweight, bounded GZIP-aware binary NBT reader (`DataInputStream`, max decompressed stream limit `32 MiB`, max nesting depth `64`) supporting all standard NBT tag types (`BYTE`, `SHORT`, `INT`, `LONG`, `FLOAT`, `DOUBLE`, `BYTE_ARRAY`, `STRING`, `LIST`, `COMPOUND`, `INT_ARRAY`, `LONG_ARRAY`).
- **`SchematicParser` (`dev.aurelia.builder.SchematicParser`, pure Java):**
  - Parses three locked formats into normalized `Blueprint` instances (skipping `minecraft:air`, `minecraft:cave_air`, `minecraft:void_air`, and `minecraft:structure_void`):
    1. **Vanilla Structure `.nbt`:** reads `size`, `palette` (or `palettes[0]`), and `blocks` (`pos`, `state`).
    2. **Litematica `.litematic`:** reads `Metadata` and every entry in `Regions`, supporting positive and negative region sizes, bit-packed `BlockStates` `long[]` arrays spanning across 64-bit word boundaries (`bitsPerEntry = max(2, 32 - Integer.numberOfLeadingZeros(paletteSize - 1))`), and normalizing multi-region offsets to `(0, 0, 0)`.
    3. **Sponge Schematic `.schem` (v2 & v3):** handles both v2 root (`Width`/`Height`/`Length`/`Palette`/`BlockData`) and v3 `Schematic` wrapper (`Version == 3`, `Blocks.Palette`, `Blocks.Data`), decoding varint block indices in `x + z * Width + y * Width * Length` order.
- **`BlueprintStore` (`dev.aurelia.builder.BlueprintStore`, pure Java):**
  - Manages `config/aurelia/schematics/` (local folder scan + atomic writes for `.blueprint.json` and uploaded `.nbt`/`.litematic`/`.schem` files).
  - Enforces safe slug/filename sanitization (strictly blocks path traversal `..` or absolute paths), caches parsed metadata by file mtime/size, and supports listing by format/tag/query.

### 2.3 Bill of Materials (BOM) & Palette Remapping
- **`BomCalculator` (`dev.aurelia.builder.BomCalculator`, pure Java + `BlockItemResolver` interface):**
  - Applies optional `palette_remap` (`Map<String, String>` matching either exact blockstate string or base block ID while preserving compatible blockstate properties when remapping block IDs!).
  - Maps each blueprint block to its real survival placement item (via `MinecraftBlockItemResolver` using `BuiltInRegistries.BLOCK` + `Block#asItem()`, handling double-slabs = 2 items, upper door / head bed / upper tall-plant halves = 0 extra items, wall torches/signs/redstone/crops cleanly) and identifies any `unloaded_blocks` missing from the current modpack registry.
  - When `origin` + `dimension` are supplied, inspects loaded chunks at the target site to separate `already_placed` (exact matching blocks) from `remaining_blocks` and reports obstructing non-air blocks (`obstructions_count`).
  - Cross-references required items against `UnifiedStorageService` (`inventory`, `backpack`, `network`, `base_chest_map`), flags rare items via `SafetyGuard`, computes exact `missing` counts, and optionally attaches `suggested_remaps` using `BlockPaletteIndex` (nearest color + same `VoxelShape` class, preferring in-stock items).

### 2.4 Optional Client 3D Ghost Preview & Confirmation Gate
- **`GhostPreviewPayload` (`dev.aurelia.network.GhostPreviewPayload`, common/dist-safe):**
  - Registered on `AureliaPayloads` (`optional()`, `playToClient`) alongside `IdentitySyncPayload` and `StatusSyncPayload`, with dist-safe client handler registration in `AureliaClientMod`.
  - Encodes `previewId`, `action` (`SHOW`, `UPDATE_PLACED`, `CLEAR`), `dimension`, `originX/Y/Z`, `sizeX/Y/Z`, `confirmationId`, `chunkIndex`, `totalChunks`, and gzipped compact block entries (`palette` + relative `(x, y, z, paletteIndex)` + placed flag), capped cleanly under NeoForge payload size limits (`<= 240 KiB` compressed per chunk).
- **`GhostPreviewRenderer` (`dev.aurelia.client.GhostPreviewRenderer`, strictly `Dist.CLIENT`):**
  - Reassembles chunked `GhostPreviewPayload` updates into an active client preview state (cleared on logout or `CLEAR` action).
  - Listens to `RenderLevelStageEvent` (`Stage.AFTER_TRANSLUCENT_BLOCKS`) when `AureliaClientConfig.SHOW_GHOST_PREVIEW` is enabled and player is in the matching dimension.
  - Renders a clean bounding-box outline + translucent/tinted ghost blocks (distinguishing pending blocks in cyan/blue tint vs obstructing mismatched blocks in amber/red tint, skipping already-placed blocks), distance-culled (`<= 64` blocks from camera) and capped at `AureliaClientConfig.GHOST_PREVIEW_MAX_RENDER_BLOCKS` for smooth FPS.
- **`POST /build/preview` & Confirmation:**
  - Validates the blueprint (with rotation/mirror/remap) and verifies via `SafetyGuard` that **zero** blocks intersect a foreign FTB Chunks claim (hard-denying if any overlap exists).
  - Broadcasts `GhostPreviewPayload(SHOW)` to all connected Aurelia clients via `AureliaPayloads.broadcastToRealPlayers(...)`.
  - If `builder.requirePreviewConfirmation` is `true` and `/muse trust` is off, creates a pending confirmation in `ConfirmationManager` (operation `"build_blueprint"`, scope key bound to `blueprint_id + origin + content_hash`) and sends a chat summary with the confirmation ID (`/muse confirm <id>` or reply `yes`). Returns `preview_id`, `confirmation_id`, `requires_confirmation`, `bom_summary`, and `clients_notified`.
  - Supports `{ "action": "clear" }` to dismiss any active preview across clients.

### 2.5 Anti-Crash Checkpoints & Survival Placement Engine
- **`BuildCheckpointStore` (`dev.aurelia.builder.BuildCheckpointStore`, pure Java + Gson + `System.Logger`):**
  - Persists build checkpoints atomically under `<world>/data/aurelia_build_checkpoints.json` (temp file + `ATOMIC_MOVE` fallback + corrupt-file backup, matching `WorldMemoryStore`).
  - Stores up to `MAX_CHECKPOINTS = 32` records: `buildId`, `blueprintId`, `dimension`, `origin`, `rotation`, `mirror`, `paletteRemap`, `status` (`in_progress` | `paused` | `completed` | `failed` | `cancelled`), `totalBlocks`, `placedCount`, `skippedCount`, `currentLayerY`, `placedBitmaskBase64`, `createdAt`, `updatedAt`, `lastError`.
  - Flushes on every `builder.checkpointEveryBlocks` placed blocks, on pause/cancel/completion/failure, and on `ServerStoppingEvent`.
- **`BuildPlanOrderer` (pure Java):**
  - Orders remaining blueprint blocks bottom-up (`y` ascending), with nearest-neighbor / serpentine `(x, z)` ordering per layer, placing solid structural blocks before attached/fragile blocks (`torch`, `lantern`, `redstone`, `door`, `bed`, `button`, `lever`, `carpet`, `rail`, `sign`, `pane`) within the same layer so attachments have valid support.
- **`BuildBlueprintAction` (`dev.aurelia.builder.BuildBlueprintAction`, `CompanionAction` in `ActionRunner`):**
  - **Pre-start gate:** verifies `SafetyGuard` claim check, unloaded-block check (errors cleanly if any unmapped unloaded block remains), and preview confirmation check (requires approved `confirmation_id` unless `/muse trust` is active or `requirePreviewConfirmation == false`).
  - **Per-tick Survival loop (20 TPS, preemptible by survival reflexes/combat/social pause):**
    1. Skips already-matching blocks in the world and marks their bit in the checkpoint.
    2. **Material sourcing:** ensures the needed placement item is in Muse's inventory; if not, pulls from integrated backpack (`UnifiedStorageService` `BACKPACK` tier); if still missing and present in `base_chest_map` within `builder.restockMaxDistance`, navigates to the indexed chest, withdraws a working batch for upcoming layers (via `ContainerInspector` + `SafetyGuard`), and returns. If genuinely out of materials, flushes checkpoint (`status: "paused"`, `reason: "missing_materials"`), reports missing items in chat, emits `build_paused`, and finishes cleanly so Muse can restock and resume.
    3. **Positioning & vertical access:** enforces survival reach (`<= 4.5` blocks); navigates via `LocomotionController` and `FlightHierarchy` (`CREATIVE_FLIGHT` -> Elytra -> survival temporary scaffolding blocks tracked in a `placedScaffolding` set and reclaimed once upper layers complete).
    4. **Obstruction clearing & exact `BlockState` placement:** validates `SafetyGuard.evaluateBlock(...)` before clearing obstructing blocks (when `clear_obstructions: true`) or placing; consumes the real survival item from Muse's inventory, applies the exact parsed `BlockState` (facing/half/slab/axis/stairs/double-slab/door/bed), swings hand, plays placement sound, updates client Ghost Preview (`UPDATE_PLACED`), and saves checkpoint every `checkpointEveryBlocks`.
    5. Emits `build_started`, `build_checkpoint_saved`, `build_paused`, `build_completed`, `build_failed`, `build_cancelled` events on `EventQueue` and clears Ghost Preview on completion/cancellation.

### 2.6 BrainBridge REST Endpoints, Config, Commands & OpenAPI (`0.8.0`)
- **HTTP Endpoints in `BrainBridgeServer` / `BridgeState` / `AureliaMod`:**
  - Increase body size limit specifically for `POST /build/schematic/upload` to `4 MiB` (keeping `1 MiB` default on all other routes).
  - `POST /build/blueprint/create` — compiles primitives + palette + overrides, saves `.blueprint.json` in `config/aurelia/schematics/`, returns `blueprint_id`, `dimensions`, `block_count`, `palette_size`, `content_hash`.
  - `POST /build/schematic/upload` — accepts `{ filename, format?, content_base64, overwrite? }`, parses & validates `.nbt`/`.litematic`/`.schem`, saves to `config/aurelia/schematics/`, returns parsed summary + any `unloaded_blocks`.
  - `GET /build/schematic/list` — lists blueprints & schematics in `config/aurelia/schematics/` with optional filters (`format`, `query`, `include_palette`).
  - `POST /build/bom` — accepts `{ blueprint_id, origin?, dimension?, rotation?, mirror?, palette_remap?, suggest_remaps? }`, returns itemized BOM cross-referenced with `UnifiedStorageService` + missing/unloaded/rare flags.
  - `POST /build/preview` — accepts `{ action?: "show"|"clear", blueprint_id?, origin?, dimension?, rotation?, mirror?, palette_remap? }`, validates claims, broadcasts `GhostPreviewPayload`, issues `ConfirmationManager` prompt when required.
  - `POST /build/execute` — accepts `{ blueprint_id?, resume_build_id?, origin?, dimension?, rotation?, mirror?, palette_remap?, clear_obstructions?, confirmation_id? }`, validates gates, creates/resumes checkpoint, starts `BuildBlueprintAction` on `ActionRunner`.
  - `GET /build/checkpoint` — accepts optional `build_id` query param; returns active/specific checkpoint or list of recent world checkpoints with progress metrics.
- **Common Config (`[builder]` in `AureliaConfig`):** `enabled`, `maxBlueprintBlocks`, `placeCooldownTicks`, `checkpointEveryBlocks`, `requirePreviewConfirmation`, `restockMaxDistance`.
- **Client Config (`AureliaClientConfig`):** `showGhostPreview`, `ghostPreviewOpacity`, `ghostPreviewMaxRenderBlocks`.
- **Commands (`MuseCommands`):** `/muse build <status | preview clear | pause | resume [build_id] | cancel>`.
- **OpenAPI:** bump `src/main/resources/openapi/aurelia-openapi.yaml` to `0.8.0` documenting all 7 `/build/*` endpoints, request/response schemas, and `build_*` events.

## 3. Out of Scope

- Wave 2 mod adapters (`StorageNetworkAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) and `capture_player_view()` (Phase 5).
- Creative-mode block placement or arbitrary block-entity NBT copying (e.g., cloning pre-filled chest contents or spawners).
- Multi-dimension single blueprint builds (one build executes in one target dimension).
- In-game schematic editor GUI (Muse authors/remaps blueprints via REST; players review via 3D Ghost Preview + `/muse confirm`).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/builder/Blueprint.java` | create | Pure-Java immutable `Blueprint`, `BlueprintBlock`, `BlueprintMetadata` records |
| `src/main/java/dev/aurelia/builder/BlockStateTransform.java` | create | Pure-Java blockstate string parser/formatter + 90° Y-rotation and X/Z mirror transforms |
| `src/main/java/dev/aurelia/builder/BlueprintPrimitiveCompiler.java` | create | Pure-Java declarative primitive + palette + override compiler |
| `src/main/java/dev/aurelia/builder/PureNbtReader.java` | create | Pure-Java bounded GZIP binary NBT reader for offline-testable schematic parsing |
| `src/main/java/dev/aurelia/builder/SchematicParser.java` | create | Pure-Java parsers for `.nbt`, `.litematic` (bit-packed regions), and `.schem` (v2 & v3 varints) |
| `src/main/java/dev/aurelia/builder/BlueprintStore.java` | create | Pure-Java disk store & folder scanner for `config/aurelia/schematics/` |
| `src/main/java/dev/aurelia/builder/BomCalculator.java` | create | Pure-Java BOM & palette-remap engine with storage cross-reference and remap suggestions |
| `src/main/java/dev/aurelia/builder/BuildCheckpointStore.java` | create | Pure-Java atomic per-world build checkpoint store (`<world>/data/aurelia_build_checkpoints.json`) |
| `src/main/java/dev/aurelia/builder/BuildPlanOrderer.java` | create | Pure-Java bottom-up layer/serpentine/attachment-safe block placement orderer |
| `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` | create | Survival 20 TPS `CompanionAction` (reach, `SafetyGuard`, `FlightHierarchy`/scaffolding, restock, exact `BlockState`, checkpoints) |
| `src/main/java/dev/aurelia/builder/BlueprintManager.java` | create | Server-side coordinator wiring `BlueprintStore`, `BomCalculator`, `BuildCheckpointStore`, `GhostPreviewPayload`, `ConfirmationManager`, and `BuildBlueprintAction` |
| `src/main/java/dev/aurelia/network/GhostPreviewPayload.java` | create | Dist-safe optional S2C gzipped chunked payload for 3D Ghost Preview |
| `src/main/java/dev/aurelia/network/AureliaPayloads.java` | edit | Register optional `GhostPreviewPayload` channel and dist-safe client handler hook |
| `src/main/java/dev/aurelia/client/GhostPreviewRenderer.java` | create | `Dist.CLIENT` 3D translucent/outline ghost block renderer (`RenderLevelStageEvent`) |
| `src/main/java/dev/aurelia/client/AureliaClientMod.java` | edit | Wire `GhostPreviewRenderer` handler, render listener, and logout cleanup |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[builder]` config section and clamped resolvers |
| `src/main/java/dev/aurelia/config/AureliaClientConfig.java` | edit | Add Ghost Preview client config keys (`showGhostPreview`, `ghostPreviewOpacity`, `ghostPreviewMaxRenderBlocks`) |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse build <status\|preview clear\|pause\|resume\|cancel>` subcommands |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `/build/*` request DTOs and `WorldOperations` callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add all 7 `/build/*` routes and `4 MiB` body limit for `/build/schematic/upload` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Own `BlueprintManager`, flush checkpoints on shutdown, expose `/build/*` and `/muse build` hooks |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Pass `[builder]` config suppliers and wire `/build/*` `WorldOperations` callbacks |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `0.8.0`, document all 7 `/build/*` endpoints and `build_*` events |
| `src/test/java/dev/aurelia/builder/BlueprintPrimitiveAndTransformTest.java` | create | Unit tests for primitives, overrides, palette lookup, 90° rotations, and mirrors |
| `src/test/java/dev/aurelia/builder/SchematicParserTest.java` | create | Unit tests constructing and parsing real binary `.nbt`, `.litematic` (including negative size + cross-long bits), and `.schem` v2/v3 payloads |
| `src/test/java/dev/aurelia/builder/BomAndCheckpointTest.java` | create | Unit tests for BOM calculation, palette remapping, storage tier matching, layer/attachment ordering, and atomic checkpoint bitmask persistence/recovery |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add offline HTTP tests for all 7 `/build/*` routes and validation error cases |

## 5. Architecture / Contract Impact

- **Locked decisions affected:** none (implements the locked Phase 4 **Building & Schematics Engine** from `_shared/decisions.md` and `_shared/subsystems-advanced.md`, strictly keeping client Ghost Preview optional and dist-isolated).
- **API contract impact:** implements all 7 already-contracted `/build/*` endpoints from `_shared/api-contract.md`; bumps `aurelia-openapi.yaml` to `0.8.0`.
- **Network compatibility:** `GhostPreviewPayload` is registered on `AureliaPayloads`'s `.optional()` registrar so vanilla clients and headless dedicated servers remain 100% compatible.
- **No new external dependencies required:** `.nbt`, `.litematic`, and `.schem` parsing uses standard JDK `GZIPInputStream` + `PureNbtReader`, keeping modpack footprint minimal.

## 6. Verification Plan (for `02_deliver`)

1. **Offline unit tests & build:** `./gradlew.bat test build` — verify all existing and new test suites (`BlueprintPrimitiveAndTransformTest`, `SchematicParserTest`, `BomAndCheckpointTest`, `BrainBridgeServerTest`) pass with 0 failures and 0 client-only imports in server-safe packages (`dev.aurelia.builder`, `dev.aurelia.network`, `dev.aurelia.bridge`, etc.).
2. **Live NeoForge 1.21.1 dedicated server verification (`./gradlew.bat runServer`, 0 extra mods):**
   - Boot server with 0 Aurelia errors; verify `GET /openapi.yaml` serves `0.8.0` including all 7 `/build/*` endpoints.
   - Create a small cottage/pavilion blueprint via `POST /build/blueprint/create` (primitives: `floor`, `walls`, `roof_gable`, `overrides` with oriented stairs/torches), upload a real `.litematic` and `.schem` via `POST /build/schematic/upload`, and confirm `GET /build/schematic/list` returns all three.
   - Run `POST /build/bom` with and without `palette_remap`, confirming stock counts reflect Muse's inventory + indexed `base_chest_map` chests and missing/rare items report accurately.
   - Run `POST /build/preview` (with `/muse trust off`); verify `confirmation_id` is created and `POST /build/execute` without confirmation is cleanly gated (`confirmation_required`).
   - Confirm via `/muse confirm <id>`, run `POST /build/execute`, and verify Muse builds the structure block-by-block in Survival with exact `BlockState` orientations (e.g., stairs facing/half, logs axis) while consuming real items from inventory/chests.
   - Test **anti-crash checkpoint & resume:** start a second build, pause/cancel mid-build via `/muse build pause` (or stop & restart the server mid-build), verify `GET /build/checkpoint` reflects exact persisted progress in `<world>/data/aurelia_build_checkpoints.json`, then resume via `POST /build/execute` (`resume_build_id`) and verify it completes cleanly without duplicating already-placed blocks.
   - Test **missing-material pause:** start a build with insufficient items and verify clean `build_paused` (`missing_materials`) + checkpoint persistence.
   - Clean up any temporary schematics/test data under `run/` after verification.
3. **Workspace integrity:** run `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py`, and update impacted `map/` cards (plus add a new `map/objects/engine/blueprint-builder.md` card and update `map/objects/companion/client-module-and-mixins.md` and `map/effects/CONTEXT.md`).

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

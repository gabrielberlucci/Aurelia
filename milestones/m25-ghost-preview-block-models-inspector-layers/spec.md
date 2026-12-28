# Spec - m25-ghost-preview-block-models-inspector-layers

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `GhostPreviewPayload` carries chunk-local blockstate palettes (`"palette": ["mod:block[k=v,...]", ...]`) and per-block palette indices inside its existing gzipped JSON payload with **zero breaking changes** to `STREAM_CODEC` or `AureliaPayloads.PROTOCOL_VERSION`, remaining backwards-compatible with 4-element legacy entries (`ACTION_UPDATE_PLACED`).
- [ ] `BlueprintManager` populates canonical blockstates into `GhostPreviewPayload` for both `POST /build/preview` and `prepareSkillBuild(...)` confirmation previews.
- [ ] `GhostPreviewRenderer` (`Dist.CLIENT`) renders real semi-transparent 3D block models (`BlockRenderDispatcher` + `BakedModel` + `GhostPreviewVirtualLevel` + `AlphaTintVertexConsumer`) for all `RenderShape.MODEL` blocks (including modded reactor casings, glass, ports, fuel rods, cables, stairs, and slabs with exact `facing`/`axis`/`half`/etc. orientation), with:
  - Internal face culling against currently visible adjacent ghost blocks via `GhostPreviewVirtualLevel` (`BlockAndTintGetter`, full-bright lighting, `mc.level` block/biome tint delegation) so sliced layers reveal crisp top surfaces and solid walls avoid opaque overdraw soup.
  - Clear visual distinction between `FLAG_PENDING` (translucent real model at `ghostPreviewOpacity`) and `FLAG_OBSTRUCTION` (amber/red-tinted real model + obstruction wireframe outline).
  - Automatic exception-safe fallback to tinted boxes + wireframes for `RenderShape != MODEL` (e.g., `ENTITYBLOCK_ANIMATED` chests/banners, `INVISIBLE`), unloaded mod blocks, zero-quad models, or modded `BakedModel` exceptions — never crashing the client render loop.
  - Configurable render mode (`models` default, `boxes` legacy) in `AureliaClientConfig` (`aurelia-client.toml`).
- [ ] `GhostPreviewHudOverlay` (`Dist.CLIENT`) renders a clean top-right **Crosshair Inspector HUD** pill when aiming at a visible ghost block (respecting the active layer filter and real-world solid block occlusion), showing block item icon (when non-air), localized display name, canonical block ID, explicit `BlockState` properties, status (`Pending` / `Obstruction`, plus the obstructing world block name when obstructed), and relative blueprint coordinates `(x, y, z)`.
- [ ] Per-player **Y-layer slicing** supports three modes — `all`, `single` (`relY == layerY`), and `upto` (`relY <= layerY`), clamped to `[0, sizeY - 1]` — resets to `all` on new preview / clear, displays a compact active-layer badge on the HUD when `mode != all`, and is controllable via:
  - Server-routed per-player `/aurelia build preview layer <all|single|upto|up|down> [y]` and `/aurelia build preview mode <models|boxes>` commands (dispatched only to the invoking player via `GhostPreviewPayload.ACTION_VIEW_OPTIONS`).
  - Four optional client keybinds (unbound by default in `key.categories.aurelia`): cycle layer mode, layer up (`Y+1`), layer down (`Y-1`), and toggle render mode (`models`/`boxes`), with actionbar feedback.
- [ ] Pure-Java isolation (`GhostPreviewSupport` has zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports) and strict client isolation (zero `net.minecraft.client.*` or `dev.aurelia.client.*` imports in common/server packages) are verified.
- [ ] `./gradlew.bat test build --no-daemon` passes cleanly (all existing + new `GhostPreviewSupportTest` tests); live NeoForge 1.21.1 server/client smoke checks pass with `0` Aurelia errors; `gradle.properties` (`mod_version`) and `aurelia-openapi.yaml` (`info.version`) are bumped to `1.6.0`; impacted `map/` cards are synced.

## 2. In Scope

### 2.1 Pure-Java Preview Support (`dev.aurelia.builder.GhostPreviewSupport`)
- Zero Minecraft, NeoForge, or SLF4J imports so all codec, slicing, raycast, and formatting logic runs in fast offline JUnit 5 tests:
  - `RenderMode` enum (`MODELS`, `BOXES`) with case-insensitive `parse(String)` defaulting to `MODELS`.
  - `LayerMode` enum (`ALL`, `SINGLE`, `UPTO`) with `parse(String)` and `next()` cycling (`ALL -> SINGLE -> UPTO -> ALL`).
  - Immutable `LayerFilter(LayerMode mode, int layerY)` with `matches(int relY)`, `clamped(int sizeY)`, `stepUp(int sizeY)`, `stepDown(int sizeY)`, and `withMode(LayerMode, int sizeY)` (entering `SINGLE` or `UPTO` from `ALL` starts at `layerY = 0` clamped to valid bounds unless an explicit `y` is given).
  - Compact chunk-local palette builder / decoder helpers for `GhostPreviewPayload` gzipped JSON:
    - `SHOW` chunk JSON: `{"palette": ["mod:block[k=v]", ...], "blocks": [[relX, relY, relZ, flag, paletteIdx], ...]}`.
    - `UPDATE_PLACED` JSON: remains backwards-compatible with 4-element rows `[relX, relY, relZ, flag]` (`paletteIdx = -1` means keep existing blockstate on update or remove when `FLAG_PLACED`).
    - `VIEW_OPTIONS` JSON: `{"layer_mode": "all|single|upto", "layer_y": 2, "layer_delta": 1, "render_mode": "models|boxes"}` (all fields optional so layer and mode commands can update independently).
  - 3D voxel DDA raycaster (`raycast(double eyeX, double eyeY, double eyeZ, double dirX, double dirY, double dirZ, double maxDistance, int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ, VoxelPredicate isHit)`) returning the first hit `(relX, relY, relZ, distance)` inside the preview bounds, handling axis-aligned/zero-component rays and cameras standing inside the preview bounding box safely without NaN or infinite loops.
  - Inspector formatting helpers: parse canonical state into `(blockId, formattedProperties)` with deterministic sorted properties and safe truncation for long property lists.

### 2.2 Shared Dist-Safe BlockState Resolution (`BlockStateResolver`)
- Extract `BlockStateResolver.resolve(@Nullable String canonicalState)` in `dev.aurelia.builder` (using only common `net.minecraft.world.level.block.*`, `BuiltInRegistries.BLOCK`, `ResourceLocation`, and `BlockStateTransform` — zero `net.minecraft.server.*` or `net.minecraft.client.*` imports).
- Have `BuildBlueprintAction.resolveMinecraftBlockState(...)` delegate to `BlockStateResolver.resolve(...)` to maintain a single source of truth across server placement and client ghost rendering.

### 2.3 Backward-Compatible Payload & Server Wiring (`GhostPreviewPayload`, `BlueprintManager`, `CompanionSessionManager`, `AureliaCommands`)
- Extend `GhostPreviewPayload`:
  - Add `ACTION_VIEW_OPTIONS = "VIEW_OPTIONS"`.
  - Extend `BlockEntry` with optional `canonicalState` (`@Nullable String`, overloading the existing 4-arg constructor for full source compatibility with `BuildBlueprintAction` `UPDATE_PLACED` calls).
  - Encode chunk-local `"palette"` + 5th integer `paletteIdx` in `compressEntries(...)` when any entry carries a non-blank `canonicalState`, keeping `chunkShowPayloads(...)` safe under `MAX_CHUNK_BYTES` (`240 KiB`) via existing chunk splitting.
  - Add `viewOptionsPayload(@Nullable String layerMode, @Nullable Integer layerY, @Nullable Integer layerDelta, @Nullable String renderMode)` and `decompressViewOptions(byte[] gzipped)`.
- Update `BlueprintManager`:
  - Pass `transformed.stateAt(block)` into `GhostPreviewPayload.BlockEntry` in both `previewBuild(...)` and `prepareSkillBuild(...)`.
  - Add `sendPreviewViewOptions(ServerPlayer player, ...)` using `AureliaPayloads.sendToRealPlayer(player, payload)` so `/aurelia build preview layer|mode` only affects the invoking player (returning a clear error if no preview is active or the player's client lacks the optional channel).
- Update `CompanionSessionManager` to forward `sendPreviewViewOptions(...)` from commands.
- Extend `AureliaCommands` under `/aurelia build preview`:
  - Keep `/aurelia build preview clear`.
  - Add `/aurelia build preview layer <all|single|upto|up|down>` plus `/aurelia build preview layer single <y>` and `/aurelia build preview layer upto <y>` (with Brigadier tab suggestions).
  - Add `/aurelia build preview mode <models|boxes>` (with Brigadier tab suggestions).

### 2.4 Client 3D Block-Model Renderer (`GhostPreviewVirtualLevel`, `GhostPreviewRenderer`, `AureliaClientConfig`)
- Add client config keys under `[client]` in `AureliaClientConfig`:
  - `ghostPreviewRenderMode` (`String`, default `"models"`, valid: `"models"` | `"boxes"`).
  - `showGhostPreviewInspector` (`boolean`, default `true`).
  - `ghostPreviewInspectorMaxDistance` (`double`, default `24.0`, range `4.0..64.0`).
- Create `GhostPreviewVirtualLevel implements BlockAndTintGetter` (`Dist.CLIENT`):
  - Backed by the active preview's **currently visible** (unplaced and passing `LayerFilter`) `BlockPos -> BlockState` map.
  - Returns `Blocks.AIR.defaultBlockState()` for hidden layers, placed blocks, or out-of-bounds positions so `ModelBlockRenderer.tesselateBlock(..., checkSides = true, ...)` culls occluded interior faces while keeping sliced layer faces visible.
  - Delegates `getBlockTint(pos, colorResolver)` to `mc.level`, returns full brightness (`15`) from `getBrightness(...)` / `getRawBrightness(...)`, and delegates `getHeight()` / `getMinBuildHeight()` to `mc.level`.
- Upgrade `GhostPreviewRenderer` (`Dist.CLIENT`):
  - Resolve each incoming `canonicalState` via `BlockStateResolver.resolve(...)` once on payload ingestion and store `(BlockEntry, @Nullable BlockState, String canonicalState)` in `ActivePreview` (zero string parsing per frame).
  - Preserve resolved `BlockState` / `canonicalState` when `ACTION_UPDATE_PLACED` updates a cell's flags (and remove the entry on `FLAG_PLACED`).
  - Handle `ACTION_VIEW_OPTIONS` by updating the local client `LayerFilter` and/or runtime render mode override (initialized from `AureliaClientConfig.GHOST_PREVIEW_RENDER_MODE`), with actionbar feedback.
  - In `onRenderLevelStage(AFTER_TRANSLUCENT_BLOCKS)`:
    - Apply distance culling (`<= 64` blocks), `LayerFilter.matches(relY)`, and `ghostPreviewMaxRenderBlocks` cap.
    - When mode is `MODELS`, render `RenderShape.MODEL` blocks via `BlockRenderDispatcher.getModelRenderer().tesselateBlock(...)` into an `AlphaTintVertexConsumer` wrapping `bufferSource.getBuffer(Sheets.translucentCullBlockSheet())` (with a tiny inset scale `~0.998` centered on the block to prevent Z-fighting against adjacent world blocks; neutral/clean translucent tint for `FLAG_PENDING`, warm amber/red tint for `FLAG_OBSTRUCTION`).
    - Guard each block's `tesselateBlock` call with `try/catch (Throwable)` and track failing block IDs so any incompatible modded `BakedModel` falls back cleanly to the tinted box + wireframe renderer without log spam or frame crashes.
    - Render a subtle bounding-box outline for the blueprint footprint, obstruction wireframe outlines on all nearby obstructed cells, and a faint wireframe highlight around the currently aimed-at ghost block so the player knows exactly which block the Inspector HUD is describing.
  - Expose read-only snapshots (`currentInspectedBlock()`, `activeLayerSummary()`, `isPreviewActive()`) and client-side control mutators (`cycleLayerMode()`, `stepLayerUp()`, `stepLayerDown()`, `toggleRenderMode()`) for `GhostPreviewHudOverlay`.

### 2.5 Client Crosshair Inspector HUD & Optional Keybinds (`GhostPreviewHudOverlay`, `AureliaClientMod`, `en_us.json`)
- Create `GhostPreviewHudOverlay` (`Dist.CLIENT`):
  - Register HUD layer (`aurelia:ghost_preview_inspector`) via `RegisterGuiLayersEvent` positioned in the **top-right corner** (avoiding overlap with top-left `CompanionHudOverlay` and top-center Jade/WAILA/TheOneProbe).
  - When a preview is active and `showGhostPreview` is enabled:
    - If `LayerFilter.mode() != ALL` (or render mode is `BOXES`), render a compact header pill showing active slice/mode (e.g., `Blueprint Layer: Y=2 (Single)` or `Blueprint Layer: <= Y=4`).
    - If `showGhostPreviewInspector` is enabled, compute the looked-at ghost block using `GhostPreviewSupport.raycast(...)` from the player's eye position along the camera look vector, capped at `min(ghostPreviewInspectorMaxDistance, realWorldHitDistance + 0.05)` so unrelated solid walls occlude ghost blocks behind them while obstructed ghost cells remain inspectable.
    - Render the inspector card with:
      - Block item icon (`graphics.renderItem(stack, ...)` when `block.asItem() != Items.AIR`)
      - Localized display name (`block.getName()`) or raw block ID if unloaded
      - Canonical block ID (`mod:block`, dimmed)
      - Explicit non-default properties line (e.g., `facing=north, half=top`, omitted when empty)
      - Status line: `Pending` (cyan) or `Obstruction (found: <world block name>)` (amber/red) + `Rel (x, y, z)`.
  - Register 4 unbound-by-default `KeyMapping`s in `key.categories.aurelia`:
    - `key.aurelia.ghost_layer_mode` — Cycle Ghost Preview Layer Mode
    - `key.aurelia.ghost_layer_up` — Ghost Preview Layer Up
    - `key.aurelia.ghost_layer_down` — Ghost Preview Layer Down
    - `key.aurelia.ghost_render_mode` — Toggle Ghost Preview Render Mode
  - Handle clicks on `ClientTickEvent.Post` with subtle actionbar feedback (`player.displayClientMessage(..., true)`).
- Wire `GhostPreviewHudOverlay` in `AureliaClientMod` (GUI layer, key mappings, client tick listener, and `clear()` on logout).
- Add English translation keys in `src/main/resources/assets/aurelia/lang/en_us.json`.

### 2.6 Version Bump, OpenAPI & System Map Sync
- Bump `mod_version` (`gradle.properties`) and `info.version` (`src/main/resources/openapi/aurelia-openapi.yaml`) to `1.6.0` and note the 3D block-model preview, crosshair inspector HUD, and Y-layer slicing under `/build/preview` in `aurelia-openapi.yaml`.
- Update `map/objects/engine/blueprint-builder.md`, `map/objects/companion/client-module-and-mixins.md`, `map/objects/core/config-and-commands.md`, and `map/effects/CONTEXT.md`.

## 3. Out of Scope

- Rendering live `BlockEntityRenderer` animations (chests, signs, spinning turbine blades, laser beams) inside the ghost preview; those safely use the tinted box + wireframe fallback while still displaying full block info in the Inspector HUD.
- Connected-texture (CTM/Fusion/Athena) formed-multiblock states that require server-side multiblock structure validation.
- New HTTP REST endpoints or changes to `/build/preview` request/response JSON schema.
- Schematic export, editing, or player-initiated blueprint creation GUIs.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/builder/GhostPreviewSupport.java` | create | Pure-Java layer filter, render mode, palette-indexed payload JSON helpers, 3D DDA voxel raycaster, and property formatter |
| `src/main/java/dev/aurelia/builder/BlockStateResolver.java` | create | Dist-safe common canonical string -> `BlockState` resolver shared by server builder and client renderer |
| `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` | edit | Delegate `resolveMinecraftBlockState` to `BlockStateResolver` |
| `src/main/java/dev/aurelia/network/GhostPreviewPayload.java` | edit | Add chunk-local palette encoding/decoding, `ACTION_VIEW_OPTIONS`, and backwards-compatible `BlockEntry` |
| `src/main/java/dev/aurelia/builder/BlueprintManager.java` | edit | Populate canonical blockstates in `previewBuild` and `prepareSkillBuild`, plus per-player `sendPreviewViewOptions` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Expose `sendPreviewViewOptions` for `/aurelia build preview layer|mode` |
| `src/main/java/dev/aurelia/command/AureliaCommands.java` | edit | Add `/aurelia build preview layer <all\|single\|upto\|up\|down> [y]` and `/aurelia build preview mode <models\|boxes>` |
| `src/main/java/dev/aurelia/config/AureliaClientConfig.java` | edit | Add `ghostPreviewRenderMode`, `showGhostPreviewInspector`, and `ghostPreviewInspectorMaxDistance` |
| `src/main/java/dev/aurelia/client/GhostPreviewVirtualLevel.java` | create | `Dist.CLIENT` lightweight `BlockAndTintGetter` for face culling, full-bright lighting, and tint delegation |
| `src/main/java/dev/aurelia/client/GhostPreviewRenderer.java` | edit | `Dist.CLIENT` real 3D translucent `BakedModel` renderer, `AlphaTintVertexConsumer`, guarded fallback, layer slicing, and crosshair target lookup |
| `src/main/java/dev/aurelia/client/GhostPreviewHudOverlay.java` | create | `Dist.CLIENT` top-right Inspector HUD + active layer pill + 4 optional unbound keybinds |
| `src/main/java/dev/aurelia/client/AureliaClientMod.java` | edit | Register `GhostPreviewHudOverlay` GUI layer, keybinds, tick handler, and logout cleanup |
| `src/main/resources/assets/aurelia/lang/en_us.json` | edit | Add translation keys for ghost preview keybinds and actionbar feedback |
| `gradle.properties` | edit | Bump `mod_version` to `1.6.0` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump `info.version` to `1.6.0` and document 3D block-model preview capabilities |
| `src/test/java/dev/aurelia/builder/GhostPreviewSupportTest.java` | create | Offline JUnit 5 tests for palette codec, legacy compat, `LayerFilter`, `ACTION_VIEW_OPTIONS`, 3D DDA raycast, and property formatting |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Update OpenAPI version assertion to `1.6.0` |
| `map/objects/engine/blueprint-builder.md`, `companion/client-module-and-mixins.md`, `core/config-and-commands.md`, `map/effects/CONTEXT.md` | edit | Sync codebase system map |

## 5. Architecture / Contract Impact

- Locked decisions affected: none — preserves the optional `Dist.CLIENT` architecture, optional `AureliaPayloads` channel (`PROTOCOL_VERSION = "1"`), and headless dedicated-server compatibility in `_shared/decisions.md`.
- Contract updates:
  - `GhostPreviewPayload` gzipped JSON gains optional `"palette"` + 5th block tuple index and `ACTION_VIEW_OPTIONS`; `StreamCodec` fields remain unchanged and legacy 4-tuple rows remain valid.
  - OpenAPI `info.version` bumped to `1.6.0` (no breaking REST endpoint changes).

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java isolation check on `GhostPreviewSupport.java` (zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports) and dist isolation check across all non-client packages (zero `net.minecraft.client.*` or `dev.aurelia.client.*` imports).
2. `./gradlew.bat test build --no-daemon` — all existing tests plus `GhostPreviewSupportTest` pass with `0` failures.
3. Live NeoForge 1.21.1 dedicated server smoke test (`./gradlew.bat runServer --no-daemon`):
   - Verify `GET /openapi.yaml` reports `1.6.0`.
   - Create a multi-layer blueprint mixing directional/shaped blocks (e.g., `oak_stairs[facing=east]`, `glass`, `iron_block`, `chest[facing=north]`), call `POST /build/preview`, verify chunk payload includes palette and `0` server errors.
   - Verify `/aurelia build preview layer ...` and `/aurelia build preview mode ...` parse and validate cleanly without crashing headless server execution.
4. Manual Singleplayer client visual check (owner verification in-game):
   - Preview a vanilla + modded/reactor blueprint: verify real 3D translucent block models with correct orientations, obstruction tinting, chest/special-block fallback, top-right Crosshair Inspector HUD on look-at, and Y-layer slicing via `/aurelia build preview layer ...` and keybinds.
5. `python -I _tools/index.py _shared milestones && python -I _tools/links.py`.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

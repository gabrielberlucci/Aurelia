# Delivery Summary - m25-ghost-preview-block-models-inspector-layers

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Pure-Java preview support & dist-safe resolver:** Added `GhostPreviewSupport` (render/layer modes, immutable `LayerFilter` clamping/stepping, chunk-local palette-indexed JSON encoding/decoding with legacy 4-tuple compatibility, `VIEW_OPTIONS` JSON, 3D Amanatides & Woo DDA voxel raycaster, and sorted/truncated property formatter) and shared `BlockStateResolver` (used by both `BuildBlueprintAction` and `GhostPreviewRenderer`).
- **Backwards-compatible payload & server controls:** Extended `GhostPreviewPayload` (unchanged `STREAM_CODEC` and `PROTOCOL_VERSION = "1"`) with optional chunk-local `"palette"` + 5th index, `while`-loop chunk splitting under `240 KiB`, and `ACTION_VIEW_OPTIONS`. Updated `BlueprintManager` (`previewBuild` and `prepareSkillBuild`) to populate canonical blockstates and added per-player `sendPreviewViewOptions` via `AureliaPayloads.sendToRealPlayer`. Wired `/aurelia build preview layer <all|single|upto|up|down> [y]` and `/aurelia build preview mode <models|boxes>` through `CompanionSessionManager` and `AureliaCommands`.
- **3D block-model client renderer:** Added `GhostPreviewVirtualLevel` (`BlockAndTintGetter` returning `AIR` for hidden layers, placed cells, and out-of-bounds positions, with full-bright lighting and real-world biome/block tint delegation). Upgraded `GhostPreviewRenderer` to render real semi-transparent `BakedModel`s via `Sheets.translucentCullBlockSheet()` + `AlphaTintVertexConsumer`, inset scale (`0.998`), per-block `try/catch` fallback to box+wireframe, `ACTION_UPDATE_PLACED` state preservation, active `LayerFilter` slicing, crosshair target raycasting capped by real-world occlusion (`+0.05`), and highlight wireframes.
- **Top-right Crosshair Inspector HUD & optional keybinds:** Added `GhostPreviewHudOverlay` anchored top-right (item icon, localized name, canonical block ID, explicit properties, status + obstructing world block name, relative coordinates, and active layer/mode pill), plus 4 unbound-by-default `KeyMapping`s under `key.categories.aurelia` and English translations in `en_us.json`. Added `ghostPreviewRenderMode`, `showGhostPreviewInspector`, and `ghostPreviewInspectorMaxDistance` to `AureliaClientConfig`.
- **Version, OpenAPI & tests:** Bumped `gradle.properties` (`mod_version`) and `aurelia-openapi.yaml` (`info.version`) to `1.6.0`, updated `BrainBridgeServerTest` version assertions, added 6 offline JUnit 5 tests in `GhostPreviewSupportTest`, and synced impacted `map/` cards.

## Files Created or Changed

- `src/main/java/dev/aurelia/builder/GhostPreviewSupport.java` — created (pure-Java codec, slicing, raycast, and formatting)
- `src/main/java/dev/aurelia/builder/BlockStateResolver.java` — created (dist-safe canonical string -> `BlockState` resolver)
- `src/main/java/dev/aurelia/builder/BuildBlueprintAction.java` — edited (delegates `resolveMinecraftBlockState` to `BlockStateResolver`)
- `src/main/java/dev/aurelia/network/GhostPreviewPayload.java` — edited (chunk-local palette, `ACTION_VIEW_OPTIONS`, backwards-compatible `BlockEntry`, safe chunk splitting)
- `src/main/java/dev/aurelia/builder/BlueprintManager.java` — edited (canonical states in preview payloads + per-player `sendPreviewViewOptions`)
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — edited (forwarded `sendBuildPreviewViewOptions`)
- `src/main/java/dev/aurelia/command/AureliaCommands.java` — edited (added `/aurelia build preview layer|mode` subcommands)
- `src/main/java/dev/aurelia/config/AureliaClientConfig.java` — edited (added 3 ghost preview client config keys)
- `src/main/java/dev/aurelia/client/GhostPreviewVirtualLevel.java` — created (`Dist.CLIENT` lightweight `BlockAndTintGetter`)
- `src/main/java/dev/aurelia/client/GhostPreviewRenderer.java` — edited (real translucent 3D `BakedModel` renderer, fallback, slicing, raycast)
- `src/main/java/dev/aurelia/client/GhostPreviewHudOverlay.java` — created (`Dist.CLIENT` top-right Inspector HUD + 4 unbound keybinds)
- `src/main/java/dev/aurelia/client/AureliaClientMod.java` — edited (registered HUD layer, keybinds, tick handler, logout clear)
- `src/main/resources/assets/aurelia/lang/en_us.json` — edited (added ghost preview keybind and actionbar translation keys)
- `gradle.properties` — edited (`mod_version=1.6.0`)
- `src/main/resources/openapi/aurelia-openapi.yaml` — edited (`info.version: 1.6.0` + M25 notes)
- `src/test/java/dev/aurelia/builder/GhostPreviewSupportTest.java` — created (6 offline JUnit 5 tests)
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — edited (updated OpenAPI version assertions to `1.6.0`)
- `map/objects/engine/blueprint-builder.md`, `map/objects/companion/client-module-and-mixins.md`, `map/objects/core/config-and-commands.md`, `map/effects/CONTEXT.md` — edited (system map sync)

## Verification Results

- `check.md` verdict: `pass`
- Import isolation: `0` forbidden imports in `GhostPreviewSupport.java`, `BlockStateResolver.java`, and non-client packages.
- `.\gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 30s`, `275` tests run (`6` new in `GhostPreviewSupportTest`), `0` failures, `0` errors.
- Live `runServer` smoke test: `Aurelia 1.6.0` booted cleanly, `GET /openapi.yaml` returned `version: 1.6.0`, `POST /build/blueprint/create` + `POST /build/preview` (`show`/`clear`) succeeded with `chunks_sent=1` and `0` Aurelia log errors.
- Indexes & links: `170 files, 836 links and inputs checked, 0 broken`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none in implementation. Headless console execution of `/aurelia build preview layer|mode` was not exercised via `runServer` stdin because Gradle's forked server JVM did not receive `send_input` (and RCON is disabled in `run/server.properties`); Brigadier registration completed cleanly with `0` errors.
- Follow-ups for owner review / next milestones:
  - Perform the manual Singleplayer client visual check (`spec.md` Section 6.4): verify real 3D translucent block models & orientations, obstruction tinting, chest/non-`MODEL` box fallback, top-right Crosshair Inspector HUD, Y-layer slicing via `/aurelia build preview layer|mode`, and the 4 unbound keybinds.
  - Note: `AureliaMod.MOD_VERSION` is still hardcoded as `"1.0.0"` (observed in `GET /health` `mod_version`); consider aligning it with `gradle.properties` (`1.6.0`) in a separate small cleanup commit.

# Delivery Summary - m14-player-vision-and-oss-polish

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Pure-Java vision core (`dev.aurelia.vision.*`):** `VisionCaptureSpec` (normalization/clamping), `VisionImageEncoder` (ABGR-to-ARGB conversion, aspect-ratio downscaling without upscaling, JPEG/PNG encoding, `0.55f` JPEG fallback, hard byte cap), `VisionChunkAssembler` (`192 KiB` chunks, max `8`, sequence/duplicate/size checks), and `VisionCaptureCoordinator` (async `CompletableFuture` map, per-player cooldown, `<= 4` concurrent cap, timeout/disconnect/server-stop cleanup, 4-entry / 120s TTL hotkey cache).
- **Optional NeoForge payloads & configs:** `VisionCaptureRequestPayload` (S2C) and `VisionCaptureResponsePayload` (C2S) registered on `AureliaPayloads` `.optional()` channels; `[vision]` section in `AureliaConfig` (`aurelia-common.toml`); client privacy/HUD/hotkey keys in `AureliaClientConfig` (`aurelia-client.toml`).
- **Dist-isolated client vision, HUD indicator & hotkey:** `ClientVisionCapture` captures `Screenshot.takeScreenshot(mainRenderTarget)` on the render thread, converts ABGR -> ARGB, immediately closes `NativeImage` in `finally`, offloads encoding/chunking to daemon thread `aurelia-vision-encoder`, enforces `client.allowVisionCapture`, and registers optional unbound `key.aurelia.capture_view`. `CompanionHudOverlay` renders a subtle auto-fading (`2.5s`) capture pill gated by `client.showVisionIndicator`. Added `en_us.json` localization.
- **Server bridge & commands:** Added `POST /vision/capture_player_view` on `BrainBridgeServer` (awaiting `CompletableFuture` on the HTTP virtual thread so the Minecraft server thread never blocks, returning structured HTTP `200` degradation payloads), `VisionCaptureRequest` + async callback on `BridgeState.WorldOperations`, coordinator lifecycle + `player_view_shared` event emission on `CompanionSessionManager`, `PlayerLoggedOutEvent` cleanup in `AureliaMod`, and `/muse vision [status|enable|disable]` + vision summary in `/muse status`.
- **v1.0.0 release & OpenAPI parity:** Bumped `gradle.properties`, `AureliaMod.MOD_VERSION`, `aurelia-openapi.yaml`, and `BrainBridgeServerTest` to `1.0.0`, completing all 46 routes (100% of `_shared/api-contract.md` + `/health` + `/openapi.yaml`).
- **Open-source docs & system map:** Published MIT `LICENSE`, `README.md`, and `CONTRIBUTING.md`. Added `map/objects/companion/player-vision.md`, cleared all stale `ghost` entries in `map/CONTEXT.md` and `unified-storage-service.md`, and updated affected cards and `map/effects/CONTEXT.md`.

## Files Created or Changed

- `src/main/java/dev/aurelia/vision/VisionCaptureSpec.java` — pure-Java capture spec normalization
- `src/main/java/dev/aurelia/vision/VisionImageEncoder.java` — pure-Java ABGR->ARGB, downscale, JPEG/PNG encoder
- `src/main/java/dev/aurelia/vision/VisionChunkAssembler.java` — pure-Java chunk splitter & bounds-checked reassembler
- `src/main/java/dev/aurelia/vision/VisionCaptureCoordinator.java` — pure-Java async coordinator & hotkey cache
- `src/main/java/dev/aurelia/network/VisionCaptureRequestPayload.java` — optional S2C capture request payload
- `src/main/java/dev/aurelia/network/VisionCaptureResponsePayload.java` — optional C2S chunked response payload
- `src/main/java/dev/aurelia/network/AureliaPayloads.java` — register vision channels, dist-safe hooks, `hasVisionChannel`
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — `[vision]` config section & clamped resolvers
- `src/main/java/dev/aurelia/config/AureliaClientConfig.java` — client privacy toggle, HUD indicator, hotkey defaults
- `src/main/java/dev/aurelia/client/ClientVisionCapture.java` — dist-isolated framebuffer capture & unbound hotkey
- `src/main/java/dev/aurelia/client/CompanionHudOverlay.java` — subtle auto-fading vision capture HUD pill
- `src/main/java/dev/aurelia/client/AureliaClientMod.java` — wire client vision handler, keybind, tick, logout cleanup
- `src/main/resources/assets/aurelia/lang/en_us.json` — English localization strings
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — `VisionCaptureRequest` & async `requestPlayerViewCapture`
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — `POST /vision/capture_player_view` (46th route)
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — coordinator ownership, dispatch, `player_view_shared`, cleanup
- `src/main/java/dev/aurelia/command/MuseCommands.java` — `/muse vision [status|enable|disable]` & `/muse status` update
- `src/main/java/dev/aurelia/AureliaMod.java` — `MOD_VERSION = "1.0.0"`, vision wiring, logout listener
- `gradle.properties` — `mod_version=1.0.0`
- `src/main/resources/openapi/aurelia-openapi.yaml` — OpenAPI `1.0.0`, vision endpoint, schemas, `player_view_shared`
- `src/test/java/dev/aurelia/vision/VisionImageAndChunkTest.java` — offline image/chunk/spec tests
- `src/test/java/dev/aurelia/vision/VisionCaptureCoordinatorTest.java` — offline coordinator/cache tests
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — vision endpoint tests & 46-route OpenAPI `1.0.0` parity
- `LICENSE`, `README.md`, `CONTRIBUTING.md` — open-source v1.0.0 documentation
- `map/objects/companion/player-vision.md` — new system-map card
- `map/CONTEXT.md`, `map/effects/CONTEXT.md`, `map/objects/companion/client-module-and-mixins.md`, `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/core/config-and-commands.md`, `map/objects/storage-memory/unified-storage-service.md` — map updates & ghost cleanup

## Verification Results

- `check.md` verdict: `pass`
- Import isolation: `0` forbidden imports in `dev.aurelia.vision.*` and `0` forbidden client imports outside `client/` and client mixins.
- `./gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 21s`, produced `build/libs/aurelia-1.0.0.jar` (`1,764,372` bytes).
- Live headless `runServer`: `GET /health` returned `mod_version: "1.0.0"`, `GET /openapi.yaml` returned HTTP `200`, `POST /vision/capture_player_view` degraded cleanly with HTTP `200` `no_vision_capable_client`, `0` Aurelia errors in `run/logs/latest.log`.
- `python -I _tools/index.py` + `python -I _tools/links.py`: `126 files, 718 links and inputs checked, 0 broken`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none.
- Follow-ups for next milestones: none — Phase 0–5 and v1.0.0 release polish are complete. Optional in-game visual spot-check on a live client (`runClient`) can be performed during owner sign-off.

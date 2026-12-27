# Spec - m14-player-vision-and-oss-polish

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `POST /vision/capture_player_view` is implemented on `BrainBridgeServer` (completing 100% of `_shared/api-contract.md`), dispatching on-demand single-frame requests to an optional Aurelia client without ever blocking the Minecraft server thread.
- [ ] Optional NeoForge payloads (`VisionCaptureRequestPayload` S2C and `VisionCaptureResponsePayload` C2S) are registered on `.optional()` channels so vanilla clients and headless dedicated servers connect and run unaffected; requests without a vision-capable client or with vision disabled degrade cleanly (`ok: false`, structured `code`, zero exceptions).
- [ ] Dist-isolated client capture (`ClientVisionCapture` on `Dist.CLIENT`) captures the main framebuffer on the render thread, releases `NativeImage` immediately, downscales and encodes to JPEG or PNG on a background daemon thread, enforces the client privacy toggle (`client.allowVisionCapture`), displays a subtle HUD indicator (`CompanionHudOverlay`), and supports an optional manual share hotkey (`KeyMapping`, unbound by default) emitting `player_view_shared` via `EventQueue`.
- [ ] Pure-Java vision core (`VisionCaptureSpec`, `VisionImageEncoder`, `VisionChunkAssembler`, `VisionCaptureCoordinator`) contains zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports and is verified by offline JUnit 5 tests.
- [ ] OpenAPI schema is finalized at version `1.0.0` (matching `mod_version=1.0.0` in `gradle.properties` and `AureliaMod.MOD_VERSION`), with full parity across all 46 routes (`GET /health`, `GET /openapi.yaml`, and all 44 contract endpoints).
- [ ] Open-source v1.0 documentation (`README.md`, `CONTRIBUTING.md`, `LICENSE`) is published in English, and the codebase map (`map/`) has zero stale `ghost` entries and passes `_tools/index.py` + `_tools/links.py` cleanly.
- [ ] `./gradlew.bat test build --no-daemon` passes with `0` failures and a live headless `runServer` boot verifies `GET /health` (`1.0.0`), `GET /openapi.yaml` (`1.0.0`), clean dedicated-server degradation on `POST /vision/capture_player_view`, and `0` Aurelia errors in `run/logs/latest.log`.

## 2. In Scope

### 2.1 Pure-Java Vision Core (`dev.aurelia.vision`)

Zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports; fully testable offline via JUnit 5:

- **`VisionCaptureSpec` (`dev.aurelia.vision.VisionCaptureSpec`):**
  - Immutable normalized request record: `player` (optional username/UUID), `maxWidth` (`128..1280`, default `640`), `maxHeight` (`128..720`, default `360`), `format` (`"jpeg"` or `"png"`, default `"jpeg"`), `quality` (`0.30f..0.95f`, default `0.75f`), `timeoutMs` (`1000..15000`, default `5000`), `reason` (optional display string, truncated to `80` chars), `captureId` (optional hotkey-shared capture ID), `useLatestShared` (optional boolean).
- **`VisionImageEncoder` (`dev.aurelia.vision.VisionImageEncoder`):**
  - Uses standard JDK 21 `java.awt.image.BufferedImage` + `javax.imageio.ImageIO` (headless-safe).
  - `computeTargetDimensions(int srcWidth, int srcHeight, int maxWidth, int maxHeight)` preserving aspect ratio and never upscaling.
  - `encodeArgb(int[] argbPixels, int srcWidth, int srcHeight, String format, float jpegQuality, int maxWidth, int maxHeight, int maxBytes)` performing bilinear downscale, opaque RGB conversion for JPEG (configurable quality) or lossless PNG, and hard byte-cap enforcement (one automatic JPEG quality fallback to `0.55f` before returning `payload_too_large`).
- **`VisionChunkAssembler` (`dev.aurelia.vision.VisionChunkAssembler`):**
  - Splits encoded image bytes into chunks (`MAX_CHUNK_BYTES = 192 * 1024`, max `8` chunks) and reassembles incoming C2S chunks with strict sequence, bounds, `totalChunks`, and total-byte validation.
- **`VisionCaptureCoordinator` (`dev.aurelia.vision.VisionCaptureCoordinator`):**
  - Thread-safe coordinator tracking pending API capture `CompletableFuture<VisionCaptureOutcome>` entries keyed by `requestId`, per-player cooldown (`vision.minCooldownMs`), max concurrent captures (`<= 4`), and player disconnect / expiry cancellation.
  - Maintains a bounded ring/latest cache of manual hotkey captures (`source = "hotkey"`, TTL `120s`, max `4` cached entries) so `player_view_shared` events stay compact (metadata + `capture_id`, no raw base64 in `EventQueue`) and Muse can retrieve the exact shared image via `POST /vision/capture_player_view` with `capture_id` or `use_latest_shared: true`.

### 2.2 Optional Payloads, Server Wiring & Config

- **Optional NeoForge Custom Payloads (`dev.aurelia.network`):**
  - `VisionCaptureRequestPayload` (S2C, `aurelia:vision_capture_request`): `requestId`, `maxWidth`, `maxHeight`, `format`, `quality`, `maxBytes`, `reason`.
  - `VisionCaptureResponsePayload` (C2S, `aurelia:vision_capture_response`): `requestId`, `source` (`"api"` | `"hotkey"`), `chunkIndex`, `totalChunks`, `width`, `height`, `originalWidth`, `originalHeight`, `format`, `errorCode`, `errorMessage`, `dataChunk` (`<= 192 KiB`).
  - Registered inside `AureliaPayloads.onRegisterPayloadHandlers(...)` under the existing `.optional()` registrar, with dist-safe `registerVisionClientHandler(...)` and `registerVisionServerHandler(...)` hooks.
- **Server Wiring (`AureliaMod`, `CompanionSessionManager`, `BrainBridgeServer`, `BridgeState`, `MuseCommands`):**
  - `BridgeState.WorldOperations` adds `CompletableFuture<Map<String, Object>> requestPlayerViewCapture(BridgeState.VisionCaptureRequest request)` (returning a future immediately on `server.execute(...)` so the HTTP virtual thread awaits completion off the Minecraft server thread up to `timeoutMs`, preventing Singleplayer deadlocks and tick stalls).
  - Target selection selects a real online `ServerPlayer` (never `SyntheticPlayer`) whose `player.connection.hasChannel(VisionCaptureRequestPayload.TYPE)` is true — matching requested `player` (username/UUID) or defaulting to the nearest vision-capable real player.
  - Clean structured degradation (HTTP `200`, `{ok: false, available: <bool>, captured: false, code: "...", message: "..."}`) for: `vision_disabled_on_server`, `no_vision_capable_client` (including dedicated servers with no Aurelia clients or no online players), `player_not_found`, `vision_disabled_by_client`, `world_not_loaded`, `rate_limited`, `capture_timeout`, `capture_not_found`, `payload_too_large`, and `player_disconnected`.
  - Cancel pending requests cleanly on `PlayerEvent.PlayerLoggedOutEvent` and `ServerStoppingEvent`.
  - Add `/muse vision [status|enable|disable]` in `MuseCommands` (`enable`/`disable` gated by permission level 2 / Singleplayer owner) and include vision status in `/muse status`.
- **Common & Client Configuration (`AureliaConfig`, `AureliaClientConfig`):**
  - `AureliaConfig` (`[vision]`): `enabled` (`true`), `defaultMaxWidth` (`640`, `128..1280`), `defaultMaxHeight` (`360`, `128..720`), `maxEncodedBytes` (`524288`, `65536..1048576`), `captureTimeoutMs` (`5000`, `1000..15000`), `minCooldownMs` (`1000`, `250..30000`).
  - `AureliaClientConfig` (`[client]`): `allowVisionCapture` (`true`, client privacy toggle), `showVisionIndicator` (`true`, subtle HUD capture pill), `visionHotkeyFormat` (`"jpeg"`), `visionHotkeyMaxWidth` (`640`, `128..1280`), `visionHotkeyMaxHeight` (`360`, `128..720`).

### 2.3 Optional Client Framebuffer Capture, HUD Indicator & Hotkey (`dev.aurelia.client`)

- **`ClientVisionCapture` (`dev.aurelia.client.ClientVisionCapture`, strictly `Dist.CLIENT`):**
  - Registers `KeyMapping` (`key.aurelia.capture_view`, category `key.categories.aurelia`, default `InputConstants.UNKNOWN` to avoid keybind conflicts in heavy modpacks like TNP Limitless 8) via `RegisterKeyMappingsEvent`.
  - On incoming `VisionCaptureRequestPayload`:
    - If `!AureliaClientConfig.ALLOW_VISION_CAPTURE.get()`, immediately sends a single-chunk `VisionCaptureResponsePayload` with `errorCode = "vision_disabled_by_client"`.
    - If `minecraft.level == null || minecraft.player == null`, replies with `errorCode = "world_not_loaded"`.
    - Captures the main framebuffer on the render thread via `Screenshot.takeScreenshot(minecraft.getMainRenderTarget())`, copies pixels into a plain `int[]` ARGB array, immediately closes `NativeImage` in a `finally` block, and offloads downscaling/encoding/chunking to a single-thread daemon executor (`aurelia-vision-encoder`) so FPS never stalls.
    - Sends chunks C2S via `PacketDistributor.sendToServer(...)` on `minecraft.execute(...)` and triggers `CompanionHudOverlay.notifyVisionCapture(...)`.
  - On manual hotkey press (`ClientTickEvent.Post`): enforces client cooldown (`>= 1000ms`), checks `allowVisionCapture`, captures + uploads with `source = "hotkey"`, flashes the HUD indicator, and displays a subtle client action-bar confirmation (`displayClientMessage(..., true)`).
- **`CompanionHudOverlay` (`dev.aurelia.client.CompanionHudOverlay`):**
  - Adds a subtle, non-intrusive transient HUD pill (auto-fades after `2.5s`) beneath/beside the companion status badge whenever a frame is captured (`"Muse viewed your screen"` / `"Muse viewed: <reason>"` or `"Shared view with Muse"`), gated by `client.showVisionIndicator`.
- **Client Localization (`src/main/resources/assets/aurelia/lang/en_us.json`):**
  - English strings for keybind category, capture hotkey label, and subtle client status messages.

### 2.4 Open-Source v1.0 Polish, OpenAPI `1.0.0` & System Map Finalization

- **Version & OpenAPI `1.0.0`:**
  - Bump `mod_version=1.0.0` in `gradle.properties` and `AureliaMod.MOD_VERSION = "1.0.0"`.
  - Finalize `src/main/resources/openapi/aurelia-openapi.yaml` at `info.version: 1.0.0`: add `POST /vision/capture_player_view`, `VisionCaptureRequest`, `VisionCaptureResponse`, and `player_view_shared` event documentation; confirm every route in `_shared/api-contract.md` matches `BrainBridgeServer.java` and `aurelia-openapi.yaml`.
- **Open-Source Repository Docs (strictly English):**
  - `LICENSE` — MIT License matching `mod_license=MIT`.
  - `README.md` — Project overview, 2-layer architecture summary, feature matrix, NeoForge 1.21.1 build & install guide, `aurelia-common.toml` / `aurelia-client.toml` highlights, Tailscale Funnel + Muse Custom Connector setup (`/openapi.yaml`, `X-Muse-Api-Key`), `/muse` commands, privacy/safety overview, and links to `CONTRIBUTING.md` and `ARCHITECTURE.md`.
  - `CONTRIBUTING.md` — Dev environment setup (JDK 21, Gradle), workspace conventions (English-only, Conventional Commits, pure-Java core vs `Dist.CLIENT` isolation), guide to authoring a new `ModList`-guarded adapter/provider, testing (`./gradlew test build`, `runServer`/`runClient`), and ICM verification (`_tools/index.py`, `_tools/links.py`).
- **Full Codebase Map Audit (`map/`):**
  - Add `map/objects/companion/player-vision.md` documenting `dev.aurelia.vision.*`, vision payloads, and `ClientVisionCapture`.
  - Update `map/CONTEXT.md` (promote all remaining Phase 3–5 entries out of `ghost` so `live` reflects the complete v1.0 codebase), `map/objects/companion/client-module-and-mixins.md`, `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/core/config-and-commands.md`, `map/objects/storage-memory/unified-storage-service.md` (clear stale Wave 2 `ghost` note), and `map/effects/CONTEXT.md`.

## 3. Out of Scope

- Wave 2 mod adapters (completed in `m12` and `m13`)
- Continuous video streaming, WebRTC/MJPEG feeds, or server-side off-screen rendering (captures are strictly on-demand single frames from the optional client framebuffer)
- Publishing artifacts to CurseForge/Modrinth or pushing git tags (no unrequested remote pushes)

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/vision/VisionCaptureSpec.java` | create | Pure-Java capture request validation, clamping, and normalization |
| `src/main/java/dev/aurelia/vision/VisionImageEncoder.java` | create | Pure-Java headless-safe aspect-ratio downscaler and JPEG/PNG encoder with byte cap |
| `src/main/java/dev/aurelia/vision/VisionChunkAssembler.java` | create | Pure-Java payload chunk splitter and bounds-checked reassembler |
| `src/main/java/dev/aurelia/vision/VisionCaptureCoordinator.java` | create | Pure-Java async capture coordinator, cooldown/rate-limiter, timeout/disconnect cleanup, and hotkey capture cache |
| `src/main/java/dev/aurelia/network/VisionCaptureRequestPayload.java` | create | Optional S2C payload requesting a single downscaled player framebuffer capture |
| `src/main/java/dev/aurelia/network/VisionCaptureResponsePayload.java` | create | Optional C2S chunked payload returning encoded image bytes or structured client error |
| `src/main/java/dev/aurelia/network/AureliaPayloads.java` | edit | Register optional S2C/C2S vision channels and dist-safe client/server handler hooks |
| `src/main/java/dev/aurelia/client/ClientVisionCapture.java` | create | Dist-isolated client framebuffer capture, daemon encoder offload, privacy check, and optional manual hotkey |
| `src/main/java/dev/aurelia/client/CompanionHudOverlay.java` | edit | Add subtle auto-fading HUD indicator pill on vision capture / manual share |
| `src/main/java/dev/aurelia/client/AureliaClientMod.java` | edit | Wire `ClientVisionCapture` payload handler, `RegisterKeyMappingsEvent`, `ClientTickEvent.Post`, and logout cleanup |
| `src/main/java/dev/aurelia/config/AureliaClientConfig.java` | edit | Add client privacy toggle (`allowVisionCapture`), HUD indicator toggle, and hotkey defaults |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[vision]` server config section (`enabled`, dimensions, byte cap, timeout, cooldown) |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add `VisionCaptureRequest` record and async `requestPlayerViewCapture(...)` on `WorldOperations` |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Route `POST /vision/capture_player_view`, validate parameters, await capture future off server thread |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Own `VisionCaptureCoordinator`, wire S2C/C2S dispatch, `player_view_shared` event, player logout & server stop cleanup |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse vision [status\|enable\|disable]` and surface vision availability in `/muse status` |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Bump `MOD_VERSION` to `1.0.0`, wire vision config suppliers, `AureliaPayloads.registerVisionServerHandler`, and `PlayerLoggedOutEvent` |
| `gradle.properties` | edit | Bump `mod_version=1.0.0` |
| `src/main/resources/assets/aurelia/lang/en_us.json` | create | English localization strings for Aurelia keybind category, vision hotkey, and HUD/action-bar feedback |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Finalize OpenAPI `1.0.0` with `POST /vision/capture_player_view`, vision schemas, and `player_view_shared` event |
| `src/test/java/dev/aurelia/vision/VisionImageAndChunkTest.java` | create | Offline JUnit 5 tests for aspect-ratio scaling, JPEG/PNG encoding, byte-cap fallback, and chunk split/reassembly |
| `src/test/java/dev/aurelia/vision/VisionCaptureCoordinatorTest.java` | create | Offline JUnit 5 tests for async capture completion, client error/privacy decline, rate limits, timeouts, disconnect cancellation, and hotkey cache |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add `POST /vision/capture_player_view` route, validation, timeout/degradation tests, and OpenAPI `1.0.0` / full-route parity assertions |
| `LICENSE` | create | MIT License text |
| `README.md` | create | Open-source v1.0 user & operator documentation |
| `CONTRIBUTING.md` | create | Open-source contributor & adapter authoring guide |
| `map/objects/companion/player-vision.md` | create | System-map card for `dev.aurelia.vision.*`, vision payloads, and `ClientVisionCapture` |
| `map/CONTEXT.md` | edit | Promote all completed Phase 3–5 subsystems out of `ghost` to `live` |
| `map/objects/companion/client-module-and-mixins.md` | edit | Document `ClientVisionCapture`, `VisionCapture*Payload`, `KeyMapping`, and HUD capture indicator |
| `map/objects/core/brain-bridge-server.md` | edit | Update route inventory (46 endpoints, `POST /vision/capture_player_view`, OpenAPI `1.0.0`) |
| `map/objects/core/bridge-state-and-events.md` | edit | Document `VisionCaptureRequest`, async capture callback, and `player_view_shared` event |
| `map/objects/core/config-and-commands.md` | edit | Document `[vision]` common config, client vision privacy keys, and `/muse vision` commands |
| `map/objects/storage-memory/unified-storage-service.md` | edit | Remove stale Wave 2 `StorageNetworkAdapter` `ghost` note |
| `map/effects/CONTEXT.md` | edit | Add change-impact row for Player Framebuffer Vision & `/vision/capture_player_view` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**. Implements `POST /vision/capture_player_view` with optional client framebuffer capture, subtle HUD indicator, optional manual hotkey, privacy toggle, and dedicated-server degradation exactly as locked in `_shared/decisions.md`, `_shared/api-contract.md`, and `_shared/roadmap.md`.
- OpenAPI version graduates from `0.9.5` -> `1.0.0`, completing 100% of `_shared/api-contract.md`.

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java & dist-isolation checks:
   - Confirm `src/main/java/dev/aurelia/vision/*.java` have zero `net.minecraft.`, `net.neoforged.`, or `org.slf4j.` imports.
   - Confirm zero non-client files (`src/main/java/dev/aurelia/` outside `client/` and client mixins) import `dev.aurelia.client.*` or `net.minecraft.client.*`.
2. Offline build & full JUnit 5 suite:
   - `./gradlew.bat test build --no-daemon` (`0` failures, produces `build/libs/aurelia-1.0.0.jar`).
   - Verify OpenAPI `1.0.0` parity test confirms every endpoint in `_shared/api-contract.md` exists in both `BrainBridgeServer.java` and `aurelia-openapi.yaml`.
3. Live headless NeoForge 1.21.1 dedicated server verification (`./gradlew.bat runServer --no-daemon`):
   - `GET /health` returns `mod_version: "1.0.0"`.
   - `GET /openapi.yaml` reports `version: 1.0.0` and includes `/vision/capture_player_view`.
   - `POST /vision/capture_player_view` on a dedicated server with no vision-capable client returns HTTP `200` with `{ok: false, available: false, captured: false, code: "no_vision_capable_client"}` cleanly and instantaneously.
   - Verify `0` Aurelia errors in `run/logs/latest.log`.
4. Workspace index & link integrity:
   - `python -I _tools/index.py _shared milestones map/objects/companion map/objects/core map/objects/storage-memory`
   - `python -I _tools/links.py` (`0` broken links).

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

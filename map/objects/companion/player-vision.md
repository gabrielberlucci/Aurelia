---
type: object
title: Player Framebuffer Vision
description: Pure-Java vision core, optional S2C/C2S vision payloads, and Dist.CLIENT framebuffer capture with HUD indicator and hotkey
cluster: companion
universe: live
status: verified
verified: 2026-12-27 (m14-player-vision-and-oss-polish)
entity: src/main/java/dev/aurelia/vision/VisionCaptureCoordinator.java
---

# Player Framebuffer Vision

On-demand single-frame client framebuffer capture pipeline powering `POST /vision/capture_player_view`, optional manual hotkey sharing (`player_view_shared`), subtle HUD capture indicator, and clean dedicated-server degradation.

## Why this shape

Separating pure-Java image encoding, chunking, and async capture coordination (`dev.aurelia.vision.*`) from `Dist.CLIENT` framebuffer reading (`ClientVisionCapture`) keeps offline JUnit 5 tests fast and guarantees vanilla clients and headless dedicated servers stay unaffected via `.optional()` payload channels.

## Shape

- **Pure-Java core (`dev.aurelia.vision.*`):** Zero `net.minecraft.*`, `net.neoforged.*`, or `org.slf4j.*` imports.
  - `VisionCaptureSpec`: clamps `maxWidth` (`128..1280`), `maxHeight` (`128..720`), `quality` (`0.30..0.95`), `timeoutMs` (`1000..15000`), truncates `reason` (80 chars), normalizes `jpeg`/`png`.
  - `VisionImageEncoder`: JDK 21 `BufferedImage` + `ImageIO` aspect-ratio downscaler (never upscales), `abgrToArgb()` converter for MC 1.21.1 `NativeImage.getPixelRGBA`, JPEG `0.55f` fallback, and hard byte-cap enforcement.
  - `VisionChunkAssembler`: splits/reassembles chunks up to `MAX_CHUNK_BYTES = 192 KiB`, `MAX_CHUNKS = 8`, with strict sequence/duplicate/size bounds.
  - `VisionCaptureCoordinator`: thread-safe pending `CompletableFuture` map, per-player cooldown, `<= 4` concurrent cap, timeout/disconnect/server-stop cancellation, and 4-entry / 120s TTL hotkey capture cache.
- **Optional payloads (`dev.aurelia.network.*`):** `VisionCaptureRequestPayload` (S2C) and `VisionCaptureResponsePayload` (C2S) registered on `AureliaPayloads` `.optional()` registrar with dist-safe client/server handler hooks.
- **Client module (`ClientVisionCapture`, `Dist.CLIENT`):** Reads `Screenshot.takeScreenshot(mainRenderTarget)` on the render thread, converts ABGR -> ARGB, closes `NativeImage` immediately in `finally`, offloads encoding/chunking to daemon thread `aurelia-vision-encoder`, enforces `client.allowVisionCapture`, triggers `CompanionHudOverlay.notifyVisionCapture(...)`, and registers unbound manual share hotkey `key.aurelia.capture_view`.

Citations: `src/main/java/dev/aurelia/vision/VisionCaptureCoordinator.java`, `src/main/java/dev/aurelia/vision/VisionImageEncoder.java`, `src/main/java/dev/aurelia/client/ClientVisionCapture.java`, `src/main/java/dev/aurelia/network/VisionCaptureRequestPayload.java`, `src/main/java/dev/aurelia/network/VisionCaptureResponsePayload.java`

## Connected to

- **owns:** `VisionCaptureSpec`, `VisionImageEncoder`, `VisionChunkAssembler`, `VisionCaptureCoordinator`, `VisionCaptureRequestPayload`, `VisionCaptureResponsePayload`, `ClientVisionCapture`
- **owned-by:** [CompanionSessionManager](session-manager.md) (server coordinator) and [Client Module, Payloads, and Mixins](client-module-and-mixins.md) (client handler)
- **joins:** [BrainBridgeServer](../core/brain-bridge-server.md) (`POST /vision/capture_player_view`), [BridgeState and EventQueue](../core/bridge-state-and-events.md) (`player_view_shared`), [Config and Commands](../core/config-and-commands.md) (`[vision]`, `allowVisionCapture`, `/aurelia vision`)
- **looks-like-but-is-not:** `GhostPreviewPayload` (S2C 3D blueprint preview geometry, not framebuffer screenshots)

## If you change this

- **Hits:** `VisionCaptureRequestPayload` / `VisionCaptureResponsePayload` wire format, `AureliaPayloads`, `ClientVisionCapture`, `CompanionSessionManager`, `BrainBridgeServer`, `aurelia-openapi.yaml`, and `Vision*Test`.
- **Does not hit:** Dedicated-server tick loop (async `CompletableFuture` awaited on HTTP virtual thread).

## Surfaces

| Surface | Role |
|---|---|
| `POST /vision/capture_player_view` | requests live capture or retrieves cached hotkey share |
| `key.aurelia.capture_view` | optional unbound manual share hotkey emitting `player_view_shared` |
| `/aurelia vision [status\|enable\|disable]` | server-side inspection and OP-gated toggle |

## See

- Coordinator: [VisionCaptureCoordinator.java](../../../src/main/java/dev/aurelia/vision/VisionCaptureCoordinator.java)
- Encoder: [VisionImageEncoder.java](../../../src/main/java/dev/aurelia/vision/VisionImageEncoder.java)
- Client capture: [ClientVisionCapture.java](../../../src/main/java/dev/aurelia/client/ClientVisionCapture.java)
- Tests: [VisionImageAndChunkTest.java](../../../src/test/java/dev/aurelia/vision/VisionImageAndChunkTest.java), [VisionCaptureCoordinatorTest.java](../../../src/test/java/dev/aurelia/vision/VisionCaptureCoordinatorTest.java)

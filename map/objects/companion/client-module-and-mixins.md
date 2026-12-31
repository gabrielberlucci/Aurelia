---
type: object
title: Client Module, Payloads, and Mixins
description: Dist-isolated client entrypoint, optional S2C/C2S payloads, skin cache, animated category-colored HUD overlay, anti-pause, knowledge bridge, and 5 mixins (4 standard + 1 optional Jade compat)
cluster: companion
universe: live
status: verified
verified: 2026-12-31 (commit 4a01473 on main)
entity: src/main/java/dev/aurelia/client/AureliaClientMod.java
---

# Client Module, Payloads, and Mixins

Optional `Dist.CLIENT` module (`AureliaClientMod`), dist-safe optional S2C custom payloads (`AureliaPayloads`, `IdentitySyncPayload`, `StatusSyncPayload`), and 5 mixins (`SleepStatusMixin` common + 3 standard client mixins + 1 optional Jade compat mixin gated by a mixin config plugin).

## Why this shape

Registering optional S2C channels (`event.registrar("1").optional()`) and decoupling client handlers via `AureliaPayloads.registerClientHandlers(...)` lets vanilla clients connect to an Aurelia server safely while Aurelia clients get Singleplayer anti-pause, dynamic custom skins, and subtle HUD/overhead status.

## Shape

- `AureliaClientMod` registers `AureliaClientConfig.SPEC`, binds `CompanionInventoryScreen` to `AureliaMenus.COMPANION_INVENTORY`, installs `CompanionSkinCache`, `AntiPauseHandler`, `CompanionHudOverlay` (compact 2-line pill + overhead `[status]` tag with animated ellipsis, pulsing status dot, category-aware accent colors including `brain paused`, the transient vision capture pill, and vanilla HUD icons/XP level), `ClientKnowledgeBridge`, `GhostPreviewRenderer` (`RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS`, real translucent 3D `BakedModel` rendering via `GhostPreviewVirtualLevel` + `AlphaTintVertexConsumer` with guarded box+wireframe fallback, Y-layer slicing, and crosshair target lookup), `GhostPreviewHudOverlay` (top-right Crosshair Ghost Block Inspector HUD with `auto`/`always`/`never` policy delegating to Jade or hiding when WTHIT/TOP is loaded, always-visible active layer/mode pill, and 4 unbound `key.categories.aurelia` keybinds for layer/mode control), and `ClientVisionCapture` (`RegisterKeyMappingsEvent` + `ClientTickEvent.Post`) listeners, and clears client caches (including active ghost previews, inspector HUD, and vision cooldowns) on logout.
- `AureliaJadePlugin` (`client/compat/AureliaJadePlugin.java`, `@WailaPlugin`) is a strictly isolated optional Jade (`15.11.0+neoforge`, `compileOnly`) client plugin never referenced outside `client/compat/` and the optional Jade mixin; it injects a synthetic `BlockAccessor` for active ghost raycast hits via `addRayTraceCallback` and appends canonical block properties plus `Blueprint: Pending` / `Blueprint: Obstruction` + `Rel (x, y, z)` lines via `addTooltipCollectedCallback`. `JadeRayTracingMixin` (`mixin/compat/JadeRayTracingMixin.java`, only applied when `JadeCompatMixinPlugin` detects Jade) synthesizes a `BlockHitResult` when Jade's own `RayTracing.rayTrace` misses (air), so ghost blocks floating in air reach Jade's tooltip pipeline instead of only ghost blocks backed by a real world block.
- `AureliaPayloads` registers optional `playToClient` channels for `IdentitySyncPayload`, `StatusSyncPayload`, `GhostPreviewPayload` (chunked gzipped translucent ghost block previews with optional chunk-local blockstate `"palette"` + 5th index, legacy 4-tuple compatibility, and per-player `ACTION_VIEW_OPTIONS`), and `VisionCaptureRequestPayload` (on-demand framebuffer capture), plus optional `playToServer` channels `KnowledgeClientSyncPayload` (capped gzipped chunks for reflection-guarded EMI/JEI recipes and `BlockColors`/resource-pack tints) and `VisionCaptureResponsePayload` (chunked JPEG/PNG frames or structured errors), skipping `SyntheticPlayer` and clients lacking the channel.
- `aurelia.mixins.json` wires 1 common mixin (`SleepStatusMixin`: excludes awake `SyntheticPlayer` from blocking night skip, `SleepStatusMixin.java:17-41`) and 3 client mixins (`MinecraftAntiPauseMixin`, `AbstractClientPlayerSkinMixin`, `PlayerInfoSkinMixin`); `aurelia.jade.mixins.json` wires the optional `JadeRayTracingMixin` behind `JadeCompatMixinPlugin`.

Citations: `src/main/java/dev/aurelia/client/AureliaClientMod.java:22-70`, `src/main/java/dev/aurelia/client/compat/AureliaJadePlugin.java:1-172`, `src/main/java/dev/aurelia/network/AureliaPayloads.java:20-100`, `src/main/java/dev/aurelia/mixin/SleepStatusMixin.java:17-41`, `src/main/resources/aurelia.mixins.json:1-17`

## Connected to

- **owns:** `CompanionInventoryScreen`, `CompanionSkinCache`, `CompanionHudOverlay`, `AntiPauseHandler`, `ClientKnowledgeBridge`, `GhostPreviewRenderer`, `GhostPreviewVirtualLevel`, `GhostPreviewHudOverlay`, `AureliaJadePlugin`, `JadeRayTracingMixin`, `JadeCompatMixinPlugin`, `ClientVisionCapture`, `IdentitySyncPayload`, `StatusSyncPayload`, `GhostPreviewPayload`, `KnowledgeClientSyncPayload`, `VisionCaptureRequestPayload`, `VisionCaptureResponsePayload`, 5 mixins
- **owned-by:** NeoForge client mod loader (`@Mod(value = "aurelia", dist = Dist.CLIENT)`) and Mixin subsystem
- **joins:** [AureliaMod](../core/aurelia-mod.md) (`onRegisterPayloadHandlers`, `onClientPauseStateChanged`), [IdentityStore](identity-store.md), [Co-op Presence and Inventory UI](coop-and-inventory-ui.md)
- **looks-like-but-is-not:** Dedicated-server core (`AureliaMod` must never import any `dev.aurelia.client.*` class)

## If you change this

- **Hits:** Changing payload fields requires bumping or staying compatible with `AureliaPayloads.PROTOCOL_VERSION`; `StatusSyncPayload` stays wire-compatible (status text up to 64 chars, animations/colors are client-only in `CompanionHudOverlay`); changing mixin targets requires verifying `aurelia.mixins.json` / `aurelia.jade.mixins.json` and client-only isolation (the Jade mixin must stay gated by `JadeCompatMixinPlugin` so clients without Jade never resolve `snownee.jade.*`).
- **Does not hit:** Dedicated server headless execution or `BrainBridgeServer` HTTP routes (except `world_paused` flag via `AureliaMod.onClientPauseStateChanged`).

## Surfaces

| Surface | Role |
|---|---|
| Minecraft Client (Singleplayer / Multiplayer with mod) | renders custom skin, HUD/overhead status, suppresses SP auto-pause |
| Vanilla Client without Aurelia | unaffected (`optional()` channels skipped cleanly) |

## See

- Client Entry & Screen: [AureliaClientMod.java](../../../src/main/java/dev/aurelia/client/AureliaClientMod.java), [CompanionInventoryScreen.java](../../../src/main/java/dev/aurelia/client/CompanionInventoryScreen.java)
- Optional Jade Compat: [AureliaJadePlugin.java](../../../src/main/java/dev/aurelia/client/compat/AureliaJadePlugin.java)
- Payloads: [AureliaPayloads.java](../../../src/main/java/dev/aurelia/network/AureliaPayloads.java)
- Mixins: [aurelia.mixins.json](../../../src/main/resources/aurelia.mixins.json), [aurelia.jade.mixins.json](../../../src/main/resources/aurelia.jade.mixins.json), [SleepStatusMixin.java](../../../src/main/java/dev/aurelia/mixin/SleepStatusMixin.java), [JadeRayTracingMixin.java](../../../src/main/java/dev/aurelia/mixin/compat/JadeRayTracingMixin.java)

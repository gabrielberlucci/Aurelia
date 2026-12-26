# Delivery Summary - m03-coop-presence-ftb-teams

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Dynamic Identity & Live Custom Skin Sync (`PATCH /identity`):**
  - Added pure-Java `IdentityValidator` validating usernames (`3-16` `[A-Za-z0-9_]`), skin models (`slim`/`classic`), `64x64` PNG base64 payloads (`<= 64 KB`, PNG signature + IHDR check), HTTP/HTTPS URLs, and Mojang usernames.
  - Wired `PATCH /identity` in `BrainBridgeServer` and `CompanionSessionManager` to persist atomically to `config/muse_identity.json` while keeping Muse's fixed UUID strictly immutable, refreshing display names live across entity nameplates and tab lists (`SyntheticPlayer#updateDisplayUsername`), and syncing via optional NeoForge S2C `IdentitySyncPayload`.
  - Built dist-isolated `CompanionSkinCache` + client-only mixins (`AbstractClientPlayerSkinMixin`, `PlayerInfoSkinMixin`) decoding `64x64` PNG textures into `DynamicTexture` (or resolving URL/Mojang skins asynchronously) and applying `PlayerSkin` + `slim`/`classic` model live.
- **Singleplayer Anti-Pause & Clean Pause Reporting:**
  - Added client config `AureliaClientConfig` (`client.antiPause` default `true`, `client.showOverheadStatus`, `client.showHudStatus`), `AntiPauseHandler`, and client-only `MinecraftAntiPauseMixin` keeping the integrated server ticking through ESC / Alt+Tab while Muse is connected.
  - Added dist-safe pause reporting (`BridgeState#setWorldPaused`, `AureliaMod#onClientPauseStateChanged`) so `GET /world/state` and `GET /events/wait` cleanly expose `world_paused: true` whenever `client.antiPause` is disabled and Singleplayer is genuinely paused.
- **Smart Bed Sleeping:**
  - Added `CompanionCoopHandler` bed detection within `coop.bedSearchRadius` (default `16` blocks) so Muse joins a nearby free bed when a real player sleeps and wakes up when they do.
  - Added common/server-safe `SleepStatusMixin` excluding awake `SyntheticPlayer` instances from `SleepStatus#update` so Muse never blocks night skip when no free bed is available.
- **Co-op Item Exchange, Physical Expressions & Client Status HUD:**
  - Added automatic nearby `ItemEntity` pickup (`Q`) and right-click inventory handoff UI (`CompanionInventoryMenu` using `MenuType.GENERIC_9x5` exposing Muse's armor, offhand, main inventory, and hotbar slots with `mayPlace` armor checks and safe shift-click).
  - Added physical expressions (head/body look-at toward speaking/interacting players and brief double-crouch greeting on join) plus `StatusSyncPayload` driving `CompanionHudOverlay` (overhead nameplate status tag via `RenderNameTagEvent` and subtle corner HUD status pill via `RegisterGuiLayersEvent`, plus optional `status` field on `POST /chat/send`).
- **Pluggable Adapter Registry & Automatic `FtbTeamsAdapter`:**
  - Created `MuseModAdapter`, `AdapterRegistry` (strictly guarded by `ModList.get().isLoaded(modId)` with reflective class loading and per-adapter exception isolation), `GET /adapters/list`, and optional `FtbTeamsAdapter` (`compileOnly` in `build.gradle`, optional in `neoforge.mods.toml`) that automatically creates/invites/joins a shared FTB Teams party with the host player on companion join or player login.

## Files Created or Changed

- `build.gradle` — added FTB & Architectury Maven repos and optional `compileOnly` dependencies (`ftb-teams-neoforge:2101.1.12`, `ftb-library-neoforge:2101.1.41`, `architectury-neoforge:13.0.12`).
- `src/main/templates/META-INF/neoforge.mods.toml` — registered `aurelia.mixins.json` and optional `ftbteams` dependency metadata.
- `src/main/resources/aurelia.mixins.json` — registered common `SleepStatusMixin` and strictly client-only mixins.
- `src/main/java/dev/aurelia/network/IdentitySyncPayload.java` — S2C `CustomPacketPayload` for live identity/skin sync.
- `src/main/java/dev/aurelia/network/StatusSyncPayload.java` — S2C `CustomPacketPayload` for online state and HUD/overhead status labels.
- `src/main/java/dev/aurelia/network/AureliaPayloads.java` — optional NeoForge payload registration and dist-safe client/server dispatch helpers.
- `src/main/java/dev/aurelia/player/IdentityValidator.java` — pure-Java validator for `PATCH /identity` payloads.
- `src/main/java/dev/aurelia/player/CompanionInventoryMenu.java` — server-backed `AbstractContainerMenu` for right-click item exchange.
- `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` — smart bed sleeping, item pickup, right-click UI hook, chat/join expressions, and status lifecycle.
- `src/main/java/dev/aurelia/player/SyntheticPlayer.java` — live display username refresh across nameplates and tab list.
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — integrated identity patching, payload sync, co-op tick/events, and adapter lifecycle hooks.
- `src/main/java/dev/aurelia/player/WorldStateSerializer.java` — added `world_paused` field to `GET /world/state`.
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `coop.bedSearchRadius` config option.
- `src/main/java/dev/aurelia/config/AureliaClientConfig.java` — added client-only config (`client.antiPause`, `client.showOverheadStatus`, `client.showHudStatus`).
- `src/main/java/dev/aurelia/client/AureliaClientMod.java` — wired dist-isolated client config, payloads, anti-pause, skin cache, and HUD overlay.
- `src/main/java/dev/aurelia/client/CompanionSkinCache.java` — client-side `64x64` PNG/URL/Mojang skin `DynamicTexture` cache and tab-list name updater.
- `src/main/java/dev/aurelia/client/AntiPauseHandler.java` — Singleplayer anti-pause toggle and pause-state reporter.
- `src/main/java/dev/aurelia/client/CompanionHudOverlay.java` — overhead nameplate status tag and compact corner HUD status badge.
- `src/main/java/dev/aurelia/mixin/SleepStatusMixin.java` — common mixin excluding awake `SyntheticPlayer` from required sleep count.
- `src/main/java/dev/aurelia/mixin/client/MinecraftAntiPauseMixin.java` — client-only anti-pause mixin.
- `src/main/java/dev/aurelia/mixin/client/AbstractClientPlayerSkinMixin.java` — client-only entity skin/model override mixin.
- `src/main/java/dev/aurelia/mixin/client/PlayerInfoSkinMixin.java` — client-only tab-list player skin override mixin.
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — pluggable mod adapter interface.
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — `ModList`-guarded adapter loader, lifecycle dispatcher, and `/adapters/list` serializer.
- `src/main/java/dev/aurelia/adapter/ftb/FtbTeamsAdapter.java` — isolated automatic FTB Teams party create/invite/join adapter.
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added `worldPaused` tracking, `IdentityUpdateResult`, and `WorldOperations` hooks.
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added `PATCH /identity`, `GET /adapters/list`, optional `status` on `POST /chat/send`, and `world_paused` on `GET /events/wait`.
- `src/main/java/dev/aurelia/AureliaMod.java` — wired payload registration, `AdapterRegistry`, player login/interact/chat listeners, and dist-safe pause hook.
- `src/main/resources/openapi/aurelia-phase1.yaml` — documented `PATCH /identity`, `GET /adapters/list`, `status` on `/chat/send`, and `world_paused`.
- `src/test/java/dev/aurelia/player/IdentityValidationTest.java` — 5 JUnit 5 tests for `PATCH /identity` validation.
- `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` — 3 JUnit 5 tests for `ModList` gating, error isolation, and `/adapters/list` serialization.
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` & `src/test/java/dev/aurelia/player/WorldStateSerializerTest.java` — updated and expanded for new endpoints and `world_paused`.

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew test build`: `BUILD SUCCESSFUL`, **31/31** JUnit 5 tests passed (0 failures, 0 errors).
  - Dedicated Server (`./gradlew runServer`, vanilla): zero client-class/mixin errors; `ftbteams` reported unloaded (`active: false, error: null`); `PATCH /identity`, `GET /world/state`, `POST /chat/send`, `GET /events/wait`, and join/leave all verified live.
  - Singleplayer + FTB Teams (`./gradlew runClient` with FTB Teams `2101.1.12` + FTB Library `2101.1.41` + Architectury `13.0.12`): `FtbTeamsAdapter` automatically created `Dev_s_Party#15817082` and joined Muse; anti-pause advanced `game_time` by `+33` ticks over `1.2s` while unfocused; live `PATCH /identity` decoded `64x64` PNG into `DynamicTexture` (`aurelia:dynamic/companion_skin_1`, `SLIM`).
  - Singleplayer vanilla (`client.antiPause = false`): `GET /world/state` and `GET /events/wait` both cleanly reported `world_paused: true`, and `GET /adapters/list` reported `ftbteams` unloaded with zero errors.
  - `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: passed with zero broken links.

## Deviations & Follow-Ups

- Deviations from `spec.md`: none (added `IdentityValidator.java` and `AureliaClientConfig.java` as clean dedicated helpers alongside the planned files, and used vanilla `MenuType.GENERIC_9x5` for `CompanionInventoryMenu` so both modded and unmodded clients can open Muse's handoff inventory safely).
- Follow-ups for next milestones:
  - Interactive manual spot-check by the owner in Singleplayer (right-click inventory UI drag-and-drop, bed sleep with 1 vs 2 beds, dropped item pickup visual, overhead/HUD styling) before setting `status: done` and starting Phase 2 (`m04`).
  - Extend `CompanionInventoryMenu` with integrated backpack slots once `BackpacksAdapter` lands in Phase 2.

# Spec - m03-coop-presence-ftb-teams

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Complete **Phase 1 — Playable Foundation** on top of `m02-synthetic-player` (see [decisions.md](../../_shared/decisions.md), [subsystems-core.md](../../_shared/subsystems-core.md), and [adapters.md](../../_shared/adapters.md)):

- [ ] `PATCH /identity` updates Muse's username and skin (`64x64` PNG base64, image URL, or Mojang username + `slim`/`classic` model), persists to `config/muse_identity.json`, and syncs live to connected clients via NeoForge `CustomPacketPayload` without changing her fixed UUID or losing inventory/team state.
- [ ] In Singleplayer, while Muse is connected and `client.antiPause` is enabled, pressing ESC or Alt+Tab does not freeze the integrated server; when anti-pause is disabled, `GET /world/state` and `GET /events/wait` cleanly report `world_paused: true`.
- [ ] Smart bed sleeping works in co-op: if Muse is near a free bed when the player sleeps, she lies down in it; otherwise she is excluded from the required sleep count so the player can always skip the night.
- [ ] Players can exchange items with Muse by dropping items (`Q`, picked up automatically when nearby) or right-clicking her to open a handoff inventory UI (`AbstractContainerMenu`).
- [ ] Muse displays basic physical expressions (turns head toward the speaking player on chat, brief greeting crouch/shift on join) and connected clients render a subtle overhead/HUD status indicator (e.g., *"thinking..."*, *"idle"*).
- [ ] The `MuseModAdapter` registry loads adapters guarded by `ModList.get().isLoaded("<mod_id>")`, exposes `GET /adapters/list`, and `FtbTeamsAdapter` automatically creates/joins a shared FTB Teams party with the host player on `join_world` (safely no-oping when FTB Teams is absent).

## 2. In Scope

- **Dynamic Identity & Custom Skin Sync (`PATCH /identity`):**
  - Server-side `PATCH /identity` endpoint validating username (`3–16` valid characters), skin model (`slim` | `classic`), and skin payload (`mojang_username`, `url`, or `png_base64` validated as `64x64` PNG within safe size cap, e.g., `<= 64 KB`).
  - Live display-name refresh (tab list + entity nameplate) while preserving fixed UUID and `.dat` state.
  - NeoForge `CustomPacketPayload` (`IdentitySyncPayload`) broadcast on player login, companion join, and `PATCH /identity`.
  - Client-side `CompanionSkinCache` downloading/decoding validated `64x64` PNG textures into `DynamicTexture` (or resolving Mojang skin profile) and applying `PlayerSkin` + `slim`/`classic` model to Muse's client entity renderer.
- **Singleplayer Anti-Pause & Pause Reporting:**
  - Client-side mixin/hook (`client.antiPause`, default `true`) keeping the integrated server ticking when PauseScreen / window focus loss occurs while Muse is online.
  - Server/client sync reporting `world_paused` cleanly in `GET /world/state` and `GET /events/wait` whenever the integrated server is genuinely paused.
- **Smart Bed Sleeping:**
  - Detects when a real player enters a bed: searches within configurable radius (default `16` blocks) for an unoccupied bed and puts Muse to sleep there if reachable; otherwise excludes `SyntheticPlayer` from the sleeping-player percentage calculation (via NeoForge sleep/percentage hook or mixin) so she never blocks night skip.
- **Co-op Item Exchange, Physical Expressions & Client Status HUD:**
  - Item pickup: `SyntheticPlayer` picks up nearby dropped `ItemEntity` stacks on tick (respecting normal pickup delay and inventory space).
  - Right-click handoff UI: `PlayerInteractEvent.EntityInteract` on `SyntheticPlayer` opens a server-backed `SimpleMenuProvider` (`CompanionInventoryMenu`) exposing Muse's main inventory, hotbar, armor, and offhand slots for safe drag-and-drop exchange.
  - Physical expressions: on `player_chat`, Muse rotates head/body toward the speaker (`lookAt`); on `join_world` (or greeting), performs a brief double crouch/shift animation.
  - Subtle HUD/overhead status indicator: `StatusSyncPayload` syncing Muse's current activity label (e.g., `idle`, `thinking...`, `chatting`, automatically pulsing `thinking...` during active bridge interactions or optional status field on `/chat/send`) rendered above her nameplate / compact HUD corner on the client.
- **Pluggable Adapter Registry & `FtbTeamsAdapter` (`dev.aurelia.adapter`):**
  - Core `MuseModAdapter` interface (`id()`, `modId()`, `capabilities()`, `onCompanionJoin(SyntheticPlayer, MinecraftServer)`, `onCompanionLeave(SyntheticPlayer, MinecraftServer)`).
  - `AdapterRegistry` discovering and initializing adapters strictly under `ModList.get().isLoaded(modId)` with isolated exception catching so a broken/updated mod never crashes Aurelia.
  - `GET /adapters/list` endpoint returning registered adapters, target mod IDs, loaded state, and capabilities.
  - `FtbTeamsAdapter` (`modId = "ftbteams"`): optional compile-only dependency in `build.gradle` + optional entry in `neoforge.mods.toml`; on `onCompanionJoin`, finds the host/nearest real player's FTB Team (creating a party if they only have a personal team), invites Muse's fixed UUID, and accepts/joins the party automatically.
- **Automated Tests:**
  - Offline JUnit 5 tests for `PATCH /identity` validation (username rules, `64x64` PNG header/size check, model enum), `AdapterRegistry` isolation & `ModList` gating, and `GET /adapters/list` serialization.

## 3. Out of Scope

- Integrated backpack slots inside the right-click UI (Sophisticated/Traveler's `BackpacksAdapter` arrives in Phase 2).
- Other Wave 1 adapters (`FtbChunksAdapter`, `FtbQuestsAdapter`, `CuriosAdapter`, `ApotheosisAdapter`, `GraveAdapter`, `WaystonesAdapter`) — Phases 2–3.
- `POST /adapters/call` generic adapter RPC dispatch (Phase 2/3 once interactive adapters exist).
- Client 3D Ghost Preview, JEI/EMI bridge, and `capture_player_view()` framebuffer capture (Phases 3–5).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/network/IdentitySyncPayload.java` | create | S2C `CustomPacketPayload` syncing Muse UUID, display name, skin source/bytes, and model |
| `src/main/java/dev/aurelia/network/StatusSyncPayload.java` | create | S2C `CustomPacketPayload` syncing Muse's current HUD/overhead status text |
| `src/main/java/dev/aurelia/network/AureliaPayloads.java` | create | NeoForge `RegisterPayloadHandlersEvent` registration |
| `src/main/java/dev/aurelia/player/CompanionCoopHandler.java` | create | Smart bed sleeping, item pickup, right-click handoff menu, and chat/join expressions |
| `src/main/java/dev/aurelia/player/CompanionInventoryMenu.java` | create | `AbstractContainerMenu` for right-click item exchange with Muse |
| `src/main/java/dev/aurelia/client/CompanionSkinCache.java` | create | Client-side `64x64` PNG/URL/Mojang skin texture cache and renderer lookup |
| `src/main/java/dev/aurelia/client/CompanionHudOverlay.java` | create | Subtle overhead nameplate status tag and optional compact HUD indicator |
| `src/main/java/dev/aurelia/client/AntiPauseHandler.java` | create | Singleplayer anti-pause support while Muse is connected |
| `src/main/resources/aurelia.mixins.json` | create | Minimal targeted mixins (client anti-pause, custom skin lookup, sleep-count exclusion) |
| `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` | create | Pluggable mod adapter interface |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | create | Safe `ModList.get().isLoaded` adapter loader and lifecycle dispatcher |
| `src/main/java/dev/aurelia/adapter/ftb/FtbTeamsAdapter.java` | create | Isolated automatic FTB Teams party create/invite/join adapter |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `PATCH /identity`, `GET /adapters/list`, and status indicator updates |
| `src/main/resources/openapi/aurelia-phase1.yaml` | edit | Add `PATCH /identity` and `GET /adapters/list` schemas |
| `build.gradle` & `src/main/resources/META-INF/neoforge.mods.toml` | edit | Add optional `compileOnly` FTB Teams dependency and mixin config registration |
| `src/test/java/dev/aurelia/player/IdentityValidationTest.java` | create | JUnit 5 tests for username, model, and `64x64` PNG validation |
| `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` | create | JUnit 5 tests for `ModList` gating, error isolation, and `/adapters/list` |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**.
- Contract alignment: implements `PATCH /identity` and `GET /adapters/list` from [api-contract.md](../../_shared/api-contract.md) and `FtbTeamsAdapter` from [adapters.md](../../_shared/adapters.md).
- Dedicated server safety: all mixins under `client` in `aurelia.mixins.json` are strictly client-only; server startup with no client and no FTB Teams installed must remain 100% error-free.

## 6. Verification Plan (for `02_deliver`)

1. Run unit tests and full build:
   `./gradlew test build`
2. Launch `./gradlew runClient` (Singleplayer, vanilla without FTB Teams):
   - Verify `GET /adapters/list` reports `ftbteams` as unloaded with zero errors.
   - Call `PATCH /identity` with a new username + `64x64` PNG base64 (`slim`) -> confirm skin and nameplate update live while UUID and inventory remain intact.
   - Open ESC pause menu while Muse is connected -> confirm world keeps ticking and `GET /world/state` responds normally without freezing.
   - Sleep in a bed both with a 2nd nearby bed (Muse joins) and with no 2nd bed (night skips without blocking).
   - Drop an item (`Q`) -> Muse picks it up; right-click Muse -> move items in/out via handoff UI; send chat -> Muse looks at player and overhead status renders.
3. Launch `./gradlew runClient` with **FTB Teams** (and its required FTB Library / Architectury deps for 1.21.1) in `run/mods/`:
   - Call `POST /session/join` -> confirm `GET /adapters/list` reports `ftbteams` active and Muse automatically joins the player's FTB Teams party.
4. Launch `./gradlew runServer` (Dedicated Server) -> confirm zero client-class/mixin errors on startup and join/leave.
5. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

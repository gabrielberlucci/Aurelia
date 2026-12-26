# Delivery Summary - m02-synthetic-player

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Persistent Identity Store (`IdentityStore`):** reads/writes `config/muse_identity.json` with `{uuid, username, skin: {source, value, model}}` (default `"Muse"` / `"slim"`), guarantees strict fixed-UUID immutability across restarts and updates, includes corruption recovery with `.corrupt` backup, and exposes update hooks ready for `m03` (`PATCH /identity`).
- **Synthetic `ServerPlayer` Core (`SyntheticConnection`, `SyntheticPacketListener`, `SyntheticPlayer`, `CompanionSessionManager`):** Carpet-style `ServerPlayer` subclass registered through vanilla `PlayerList#placeNewPlayer` with `CommonListenerCookie` (`ConnectionType.NEOFORGE`), backed by a Netty `EmbeddedChannel` connection and safe packet listener that discard outbound S2C packets without throwing or timing out.
- **Persistence, Ticking, Respawn & Chunk Radius Cap:** explicit server-tick driving (`doTick()` + chunk tracker sync) on `ServerTickEvent.Post`, vanilla `.dat` save/load across `join`/`leave` and `ServerStoppingEvent`, safe automatic death respawn preserving the `SyntheticPlayer` subclass, critical `companion_damaged` and `companion_died` event publishing, and `requestedViewDistance()` capped by `player.maxChunkRadius` (`2..10`, default `4`).
- **Bridge, Commands, Config & OpenAPI:** wired idempotent `POST /session/join` and `POST /session/leave`, upgraded `POST /chat/send` to speak under Muse's active username when online, upgraded `GET /world/state` with structured companion perception snapshots bounded by `player.nearbyScanRadius`, added `/muse join`, `/muse leave`, `/muse tp` (cross-dimension safe), and `/muse unstuck` (escapes 1x2 holes/tight spaces), and updated `aurelia-phase1.yaml`.

## Files Created or Changed

- `src/main/java/dev/aurelia/player/IdentityStore.java` — persistent `config/muse_identity.json` store with fixed UUID immutability and corruption guards
- `src/main/java/dev/aurelia/player/SyntheticConnection.java` — fake in-memory `Connection` (`EmbeddedChannel`) safely discarding S2C packets
- `src/main/java/dev/aurelia/player/SyntheticPacketListener.java` — safe `ServerGamePacketListenerImpl` preventing keepalive/floating/packet crashes
- `src/main/java/dev/aurelia/player/SyntheticPlayer.java` — Carpet-style `ServerPlayer` subclass with tick driving, chunk radius cap, safe teleport, and respawn hook
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — single-companion lifecycle, `.dat` save/load, damage/death alerts, respawn, world-state capture, and `SafeSpotFinder`
- `src/main/java/dev/aurelia/player/WorldStateSerializer.java` — pure-Java data contract and JSON serializer for `GET /world/state`
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added companion online state setter and session result records on `WorldOperations`
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — wired `POST /session/join`, `POST /session/leave`, upgraded `POST /chat/send`, and full `GET /world/state`
- `src/main/java/dev/aurelia/command/MuseCommands.java` — added `/muse join`, `/muse leave`, `/muse tp`, and `/muse unstuck`
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `player.maxChunkRadius` (default `4`, `2..10`) and `player.nearbyScanRadius` (default `32`, `8..128`)
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `IdentityStore`, `CompanionSessionManager`, tick/damage/death listeners, and clean leave on `ServerStoppingEvent`
- `src/main/resources/openapi/aurelia-phase1.yaml` — documented live `/session/join`, `/session/leave`, upgraded `/chat/send`, and full `/world/state` schemas
- `src/test/java/dev/aurelia/player/IdentityStoreTest.java` — JUnit 5 tests for UUID creation, reload stability, immutability, and corruption recovery
- `src/test/java/dev/aurelia/player/WorldStateSerializerTest.java` — JUnit 5 tests for offline/online `/world/state` contract and `/muse unstuck` safe-spot selection
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — expanded HTTP tests for `/session/join`, `/session/leave`, active companion chat sender, and online `/world/state`

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `.\gradlew test build`: `BUILD SUCCESSFUL`, 21/21 JUnit 5 tests passed (0 failures, 0 errors).
  - `.\gradlew runServer` (Dedicated Server): booted with zero errors/exceptions; verified `config/muse_identity.json` creation, `POST /session/join` (idempotent), `GET /world/state` (offline + live online snapshot), `POST /chat/send` (`<Muse>`), `POST /session/leave` + `run/world/playerdata/<uuid>.dat` persistence (881 bytes), rejoin with `restored_from_save: true`, and `GET /events/wait`.
  - Singleplayer playtest (`build/libs/aurelia-0.1.0.jar` on NeoForge 1.21.1): owner verified join/leave, `.dat` persistence, same-dimension and cross-dimension `/muse tp` (Overworld <-> Nether), `/muse unstuck`, and clean in-place death respawn with zero join-message spam.
  - `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: clean pass (0 broken links).

## Deviations & Follow-Ups

- Deviations from `spec.md`: none. Pure-Java data records (`WorldStateSerializer`, `BridgeState.SessionJoinResult`/`SessionLeaveResult`, `CompanionSessionManager.SafeSpotFinder`) and `System.Logger` in `IdentityStore` were kept decoupled from Minecraft runtime classes so offline JUnit 5 tests execute cleanly without Minecraft on the test runtime classpath.
- Follow-ups for next milestones:
  - `m03-coop-presence-ftb-teams`: wire `PATCH /identity` to `IdentityStore` + client skin rendering payload, singleplayer anti-pause, smart bed sleeping, right-click inventory handoff UI, physical expressions/HUD status, and `FtbTeamsAdapter`.

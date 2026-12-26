# Spec - m02-synthetic-player

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Implement the core synthetic companion body inside the Minecraft 1.21.1 server JVM (see [decisions.md](../../_shared/decisions.md) and [subsystems-core.md](../../_shared/subsystems-core.md)):

- [ ] A fixed UUID and identity profile are persisted in `config/muse_identity.json` (generated once on first run and reused across restarts and worlds).
- [ ] `POST /session/join` (and `/muse join`) spawns a real `ServerPlayer` subclass (`SyntheticPlayer`) backed by a fake in-memory `Connection` that appears to other players, takes normal ticks/physics/gravity, and never crashes when mods or vanilla send S2C packets.
- [ ] `POST /session/leave` (and `/muse leave`, plus server shutdown) cleanly saves Muse's vanilla `.dat` player data (inventory, XP, health, hunger, position, dimension) and removes her from the world; rejoining restores her exact saved state.
- [ ] `POST /chat/send` speaks in-game as Muse (with her configured username), while real player chat pushes `player_chat` events that wake `GET /events/wait`.
- [ ] `GET /world/state` returns live companion state (position, dimension, rotation, health, food/saturation, held items, inventory summary, nearby players/entities, and world time/weather).
- [ ] `/muse tp` safely teleports Muse to the invoking player (including cross-dimension), `/muse unstuck` relocates her to a nearby safe standing block, and her chunk-loading radius is capped via config.

## 2. In Scope

- **Persistent Identity Store (`dev.aurelia.player.IdentityStore`):**
  - Reads/writes `config/muse_identity.json` containing `{uuid, username, skin: {source, value, model}}` (default username `"Muse"`, default model `"slim"`).
  - Guarantees fixed UUID stability across restarts; exposes clean update hooks for `m03` (`PATCH /identity`).
- **Synthetic Player Core (`dev.aurelia.player`):**
  - `SyntheticConnection`: subclass of `Connection` (`PacketFlow.SERVERBOUND`) with an in-memory/no-op channel that safely discards outbound S2C packets and never triggers socket disconnects or keepalive timeouts.
  - `SyntheticPacketListener`: subclass of `ServerGamePacketListenerImpl` overriding packet send/disconnect hooks so vanilla and modded S2C packets cannot throw `NullPointerException` or kick the companion.
  - `SyntheticPlayer`: subclass of `ServerPlayer` registered through `PlayerList#placeNewPlayer` (using `CommonListenerCookie`) so vanilla systems and mods (Lootr, Curios, Apotheosis, FTB Teams) recognize her as a real player, with explicit server-tick driving (`doTick()`) and safe death/respawn handling.
  - `CompanionSessionManager`: manages the single Muse companion lifecycle (`join`, `leave`, `isOnline`, auto-save & clean disconnect on `ServerStoppingEvent`), spawning near the host player on first join if no prior `.dat` exists.
- **Chunk Loading Radius Cap:**
  - Configurable `player.maxChunkRadius` (default `4`, clamped `2..10`) limiting the chunk tracking/loading radius maintained around `SyntheticPlayer` when separated from real players to protect TPS in heavy modpacks.
- **Bridge & Command Integration:**
  - Wire `POST /session/join` and `POST /session/leave` in `BrainBridgeServer` (idempotent responses + `companion_joined` / `companion_left` events).
  - Upgrade `POST /chat/send` to emit chat attributed to Muse's active username when online.
  - Upgrade `GET /world/state` to return full structured companion + world perception snapshot (bounded nearby entities/players within configurable radius, e.g. `32` blocks).
  - Add `/muse join`, `/muse leave`, `/muse tp`, and `/muse unstuck` to `MuseCommands`.
  - Emit `companion_damaged` and `companion_died` critical alerts into `EventQueue` when Muse takes damage or dies.
- **Automated Tests:**
  - Offline JUnit 5 tests for `IdentityStore` JSON persistence/UUID immutability, session state transitions, `world/state` payload serialization, and safe-spot selection logic for `/muse unstuck`.

## 3. Out of Scope

- Dynamic username/skin sync (`PATCH /identity`) and client custom skin rendering (see [m03-coop-presence-ftb-teams](../m03-coop-presence-ftb-teams/spec.md)).
- Singleplayer anti-pause, smart bed sleeping, right-click inventory UI, physical expressions/HUD status, and `FtbTeamsAdapter` (see [m03-coop-presence-ftb-teams](../m03-coop-presence-ftb-teams/spec.md)).
- Active survival reflexes (eating, lava escape, combat), pathfinding, and corpse/grave recovery (Phase 2).
- `POST /world/scan` (3D block grid scanning — Phase 2).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/player/IdentityStore.java` | create | Read/write `config/muse_identity.json` with fixed UUID persistence |
| `src/main/java/dev/aurelia/player/SyntheticConnection.java` | create | Fake in-memory `Connection` discarding S2C packets safely |
| `src/main/java/dev/aurelia/player/SyntheticPacketListener.java` | create | Safe `ServerGamePacketListenerImpl` preventing keepalive/packet crashes |
| `src/main/java/dev/aurelia/player/SyntheticPlayer.java` | create | Carpet-style `ServerPlayer` subclass with tick/respawn/chunk-cap hooks |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | create | Single-companion join/leave lifecycle, `.dat` save/load, and safe teleport/unstuck |
| `src/main/java/dev/aurelia/player/WorldStateSerializer.java` | create | Builds compact JSON snapshot for `GET /world/state` |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Wire `/session/join`, `/session/leave`, upgraded `/chat/send`, and `/world/state` |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse join`, `/muse leave`, `/muse tp`, and `/muse unstuck` |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `player.maxChunkRadius` and `player.nearbyScanRadius` options |
| `src/main/resources/openapi/aurelia-phase1.yaml` | edit | Document live `/session/join`, `/session/leave`, and full `/world/state` schemas |
| `src/test/java/dev/aurelia/player/IdentityStoreTest.java` | create | JUnit 5 tests for fixed UUID creation, reload, and corruption guards |
| `src/test/java/dev/aurelia/player/WorldStateSerializerTest.java` | create | JUnit 5 tests for `/world/state` JSON contract compliance |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**.
- Contract alignment: implements `POST /session/join`, `POST /session/leave`, and full `GET /world/state` per [api-contract.md](../../_shared/api-contract.md).

## 6. Verification Plan (for `02_deliver`)

1. Run unit tests and full build:
   `./gradlew test build`
2. Launch `./gradlew runClient` (Singleplayer) and test full lifecycle:
   - Call `POST /session/join` (or `/muse join`) -> confirm Muse spawns near the player, renders as a real player, and `config/muse_identity.json` persists a fixed UUID.
   - Give Muse an item (via `/give` or drop), move her with `/muse tp`, call `POST /session/leave`, restart the world, and call `POST /session/join` -> confirm inventory, health, and position persist from `.dat`.
   - Test `/muse unstuck` while placed inside a 1x2 hole / tight space -> confirm safe relocation.
   - Call `GET /world/state` and `POST /chat/send`, and verify player chat wakes `GET /events/wait`.
3. Launch `./gradlew runServer` (Dedicated Server) and verify `POST /session/join` + `POST /session/leave` succeed with zero client-class or packet exceptions in logs.
4. Validate workspace indexes and links:
   `python -I _tools/index.py _shared milestones && python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

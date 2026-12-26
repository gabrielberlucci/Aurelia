---
type: process
title: Companion Session Lifecycle
description: Joins, syncs identity/team/HUD, respawns, and cleanly disconnects Muse with vanilla .dat persistence
status: verified
verified: 2026-12-26 (commit e23f917 on main)
consumes: [../objects/companion/identity-store.md, ../objects/companion/synthetic-player-and-net.md]
produces: [../objects/companion/session-manager.md, ../objects/companion/client-module-and-mixins.md, ../objects/providers-adapters/ftb-adapters.md]
---

# companion-session-lifecycle

Spawns Muse as a vanilla-registered `SyntheticPlayer` using her fixed UUID, synchronizes team/identity/status to real clients and adapters, and cleanly saves and disconnects her on leave or server stop.

## Input -> Movement -> Output

A join trigger (`POST /session/join` or `/muse join`) enters `CompanionSessionManager.join(reason)` on the server thread. It reads the immutable UUID and profile from `IdentityStore`, creates `SyntheticConnection` + `SyntheticPlayer` + `SyntheticPacketListener`, places her via vanilla `PlayerList` (loading her `.dat`), broadcasts optional S2C payloads, and fires adapter join hooks (`FtbTeamsAdapter`). On leave or `ServerStoppingEvent`, active actions stop, `.dat` and `WorldMemoryStore` flush, `EmbeddedChannel` closes, and offline status broadcasts to clients and `EventQueue`.

## Why this shape

Going through vanilla `PlayerList` with a fixed UUID makes `.dat` inventory, Lootr loot, and FTB Teams persistence automatic without custom save formats, while explicit teardown in `leave()` prevents leaking Netty `EmbeddedChannel` instances or dangling fake players across restarts.

## Steps

1. `AureliaMod.onServerStarted` loads `config/muse_identity.json` via `IdentityStore.loadOrCreate()` and constructs `CompanionSessionManager` (`src/main/java/dev/aurelia/AureliaMod.java:103-139`).
2. `CompanionSessionManager.join(reason)` constructs `SyntheticConnection`, `SyntheticPlayer`, and `SyntheticPacketListener`, spawns near a safe spot (`SafeSpotFinder`), marks `BridgeState.setCompanionOnline(true)`, notifies `CompanionCoopHandler.onCompanionJoined`, broadcasts `IdentitySyncPayload` + `StatusSyncPayload`, and invokes `AdapterRegistry.dispatchCompanionJoin` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:263-335`).
3. When a real player logs in while Muse is online, `onRealPlayerLoggedIn` replays `IdentitySyncPayload` + `StatusSyncPayload` and triggers `FtbTeamsAdapter.onRealPlayerJoin` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:456-470`, `src/main/java/dev/aurelia/adapter/ftb/FtbTeamsAdapter.java:56-62`).
4. On death, `SyntheticPlayer.tickDeath()` flags `pendingRespawn`; `onServerTick` respawns via `resetAfterDeath()` without fake disconnect broadcasts (`src/main/java/dev/aurelia/player/SyntheticPlayer.java:108-147`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:418-420`).
5. `CompanionSessionManager.leave(reason)` stops actions, notifies adapters and `CompanionCoopHandler.onCompanionLeft`, flushes persistence, and calls `SyntheticConnection.closeSynthetic()` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:336-404`, `src/main/java/dev/aurelia/player/SyntheticConnection.java:136-147`).

## If you change this

- **Hits:** `CompanionSessionManager`, `SyntheticPlayer`, `SyntheticConnection`, `IdentityStore`, `AureliaPayloads`, `FtbTeamsAdapter`, `AureliaMod.onServerStopping`.
- **Does not hit:** `AStarPathfinder`, `ContainerInspector`, or `UnifiedStorageService` search logic.

## Surfaces

| Surface | Role |
|---|---|
| `POST /session/join`, `POST /session/leave`, `PATCH /identity` | remote lifecycle & identity triggers |
| `/muse join`, `/muse leave`, `ServerStoppingEvent` | local lifecycle triggers |

## See

- Objects: [CompanionSessionManager](../objects/companion/session-manager.md), [SyntheticPlayer and Fake Network](../objects/companion/synthetic-player-and-net.md), [IdentityStore](../objects/companion/identity-store.md), [Client Module and Mixins](../objects/companion/client-module-and-mixins.md)
- Source: [CompanionSessionManager.java](../../src/main/java/dev/aurelia/player/CompanionSessionManager.java), [SyntheticPlayer.java](../../src/main/java/dev/aurelia/player/SyntheticPlayer.java)

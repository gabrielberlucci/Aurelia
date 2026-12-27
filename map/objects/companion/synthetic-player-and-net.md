---
type: object
title: SyntheticPlayer and Fake Network
description: Carpet-style ServerPlayer with fake EmbeddedChannel connection and packet listener
cluster: companion
universe: live
status: verified
verified: 2026-12-27 (m22-fine-grained-control-verbs-and-rescue)
entity: src/main/java/dev/aurelia/player/SyntheticPlayer.java
---

# SyntheticPlayer and Fake Network

Carpet-style synthetic `ServerPlayer` ("Muse's body") backed by an in-memory Netty `EmbeddedChannel` (`SyntheticConnection`) and safe packet sink (`SyntheticPacketListener`).

## Why this shape

Registering a real `ServerPlayer` subclass through vanilla `PlayerList#placeNewPlayer` makes vanilla and ~925 mods treat Muse as a normal player (`.dat` persistence, Lootr, FTB Teams, attributes, inventories) without a second account or client, while discarding S2C packets safely prevents modded-packet crashes and keepalive kicks.

## Shape

- `SyntheticPlayer` extends `ServerPlayer`: caps `requestedViewDistance()` to `[2, 10]`, drives explicit physics/food/chunk tracking in `tickSyntheticServer()`, handles live display-name updates (`updateDisplayUsername`), tracks `awaitingRespawn` (`isAwaitingRespawn()` / `markAwaitingRespawn()`) separately from auto-respawn consumption so `[survival].autoRespawn` (default `false`) gates automatic respawn, performs safe death reset (`resetAfterDeath`), and applies queued server-sent motion (`queueServerMotion`) (`SyntheticPlayer.java:30-170`).
- `SyntheticConnection` extends `Connection` over `EmbeddedChannel`, runs `NetworkRegistry.configureMockConnection(this)`, discards S2C packets, and ignores stray disconnects until `closeSynthetic()` (`SyntheticConnection.java:21-147`).
- `SyntheticPacketListener` extends `ServerGamePacketListenerImpl`: suppresses keepalive/disconnects and intercepts self-targeted `ClientboundSetEntityMotionPacket` to forward knockback velocity to `SyntheticPlayer.queueServerMotion` (`SyntheticPacketListener.java:24-81`).

Citations: `src/main/java/dev/aurelia/player/SyntheticPlayer.java:30-165`, `src/main/java/dev/aurelia/player/SyntheticConnection.java:21-147`, `src/main/java/dev/aurelia/player/SyntheticPacketListener.java:24-81`

## Connected to

- **owns:** `displayUsername`, `pendingMotion`, `EmbeddedChannel`
- **owned-by:** [CompanionSessionManager](session-manager.md)
- **joins:** Vanilla `PlayerList`, [SleepStatusMixin](client-module-and-mixins.md) (checks `instanceof SyntheticPlayer`), [AureliaMod](../core/aurelia-mod.md) (filters `SyntheticPlayer` from real-player chat/block tracking)
- **looks-like-but-is-not:** Real `ServerPlayer` clients (never receives `AureliaPayloads` or real socket packets)

## If you change this

- **Hits:** `CompanionSessionManager` (join/leave/respawn/tick), `SleepStatusMixin`, `AureliaPayloads` (`instanceof SyntheticPlayer` guard), and all engine controllers reading player physics/knockback.
- **Does not hit:** `IdentityStore` JSON persistence or `BrainBridgeServer` HTTP schemas.

## Surfaces

| Surface | Role |
|---|---|
| Vanilla `ServerLevel` / `PlayerList` / Mods | interacts with Muse as a standard `ServerPlayer` |
| `CompanionSessionManager` | ticks, spawns, respawns, and tears down the player + channel |

## See

- Player: [SyntheticPlayer.java](../../../src/main/java/dev/aurelia/player/SyntheticPlayer.java)
- Connection: [SyntheticConnection.java](../../../src/main/java/dev/aurelia/player/SyntheticConnection.java)
- Listener: [SyntheticPacketListener.java](../../../src/main/java/dev/aurelia/player/SyntheticPacketListener.java)

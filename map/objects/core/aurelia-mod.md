---
type: object
title: AureliaMod
description: Server-safe NeoForge entrypoint wiring events, config, session manager, and BrainBridge
cluster: core
universe: live
status: verified
verified: 2026-12-31 (commit 4a01473 on main)
entity: src/main/java/dev/aurelia/AureliaMod.java
---

# AureliaMod

Server-safe `@Mod("aurelia")` entrypoint that boots the mod lifecycle, registers NeoForge event listeners, and bridges HTTP operations to `CompanionSessionManager`.

## Why this shape

Separating `AureliaMod` from `AureliaClientMod` guarantees dedicated servers never load client-only Minecraft classes while still letting Singleplayer pause state flow in via the static `onClientPauseStateChanged` hook.

## Shape

- Owns `BridgeState` and `AdapterRegistry` for the mod lifetime; registers `AureliaMenus.MENUS` (`COMPANION_INVENTORY`) and `AureliaPayloads::onRegisterPayloadHandlers` on the mod bus; creates `CompanionSessionManager` (wiring `AureliaWorldState` trusted-mode persistence, `config/aurelia/skills/`, `config/aurelia/schematics/`, and all `[bridge]`..`[vision]` config suppliers), binds `AdapterRegistry` providers + `AureliaPayloads.registerVisionServerHandler`, starts `ModpackKnowledgeService` (registering `AureliaPayloads.registerKnowledgeServerHandler` and starting async indexing), and boots `BrainBridgeServer` on `ServerStartedEvent`; tears all of them down cleanly on `ServerStoppingEvent`.
- Registers NeoForge bus listeners for commands, tick (`ServerTickEvent.Post`), chat, player login/logout, entity interact, item toss (`ItemTossEvent` marks the real-player thrower for handoff perception), damage/death, and block place/break (`PlayerBlockTracker`).
- Contains private `MinecraftWorldOperations`, the single concrete implementation of `BridgeState.WorldOperations` translating all HTTP bridge calls (including `/action/command`, `/action/commands`, `/world/inspect_block`, `/container/click_button`, `/skills/*`, `/build/*`, and async `/vision/capture_player_view`) to `CompanionSessionManager`, `AdapterRegistry`, and `ModpackKnowledgeService`.

Citations: `src/main/java/dev/aurelia/AureliaMod.java:53-260`, `src/main/java/dev/aurelia/AureliaMod.java:325-622`

## Connected to

- **owns:** [BridgeState and EventQueue](bridge-state-and-events.md), [BrainBridgeServer](brain-bridge-server.md), [ModpackKnowledgeService](modpack-knowledge.md), [CompanionSessionManager](../companion/session-manager.md), [AdapterRegistry](../providers-adapters/adapter-registry.md)
- **owned-by:** NeoForge mod loader (`src/main/templates/META-INF/neoforge.mods.toml`)
- **joins:** [Config and Commands](config-and-commands.md), [Client Module and Mixins](../companion/client-module-and-mixins.md) (via `AureliaPayloads` and `onClientPauseStateChanged`)
- **looks-like-but-is-not:** [AureliaClientMod](../companion/client-module-and-mixins.md) (dist-isolated client-only entrypoint)

## If you change this

- **Hits:** Every new HTTP endpoint needs a method in `BridgeState.WorldOperations` and its delegating override in `MinecraftWorldOperations` (`AureliaMod.java:325-622`); every new common config key passed to the engine must be wired in `onServerStarted` (`AureliaMod.java:113-225`); the `ItemTossEvent` listener must keep marking real-player throwers because NeoForge's `onPlayerTossEvent` passes `dropAround` as `traceItem` (plain `Q` drops never call `ItemEntity.setThrower`).
- **Does not hit:** Client-side rendering, skin caching, or client config (`AureliaClientMod` owns those independently).

## Surfaces

| Surface | Role |
|---|---|
| NeoForge Mod & Game Event Buses | invokes lifecycle and gameplay hooks |
| `AntiPauseHandler` (client) | calls `onClientPauseStateChanged(boolean)` |

## See

- Source: [AureliaMod.java](../../../src/main/java/dev/aurelia/AureliaMod.java)
- Metadata: [neoforge.mods.toml](../../../src/main/templates/META-INF/neoforge.mods.toml)

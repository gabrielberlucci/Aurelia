---
type: object
title: AureliaMod
description: Server-safe NeoForge entrypoint wiring events, config, session manager, and BrainBridge
cluster: core
universe: live
status: verified
verified: 2026-12-26 (commit 15f4b69 on main)
entity: src/main/java/dev/aurelia/AureliaMod.java
---

# AureliaMod

Server-safe `@Mod("aurelia")` entrypoint that boots the mod lifecycle, registers NeoForge event listeners, and bridges HTTP operations to `CompanionSessionManager`.

## Why this shape

Separating `AureliaMod` from `AureliaClientMod` guarantees dedicated servers never load client-only Minecraft classes while still letting Singleplayer pause state flow in via the static `onClientPauseStateChanged` hook.

## Shape

- Owns `BridgeState` and `AdapterRegistry` for the mod lifetime; creates `CompanionSessionManager`, `ModpackKnowledgeService` (registering `AureliaPayloads.registerKnowledgeServerHandler` and starting async indexing), and `BrainBridgeServer` on `ServerStartedEvent` and tears them down on `ServerStoppingEvent`.
- Registers NeoForge bus listeners for commands, tick (`ServerTickEvent.Post`), chat, player login, entity interact, damage/death, and block place/break (`PlayerBlockTracker`).
- Contains private `MinecraftWorldOperations`, the single concrete implementation of `BridgeState.WorldOperations` translating HTTP bridge calls to `CompanionSessionManager` (including `/skills/*`), `AdapterRegistry`, and `ModpackKnowledgeService`. Passes `config/aurelia/skills/` and `[skills]` config suppliers into `CompanionSessionManager`.

Citations: `src/main/java/dev/aurelia/AureliaMod.java:46-214`, `src/main/java/dev/aurelia/AureliaMod.java:216-366`

## Connected to

- **owns:** [BridgeState and EventQueue](bridge-state-and-events.md), [BrainBridgeServer](brain-bridge-server.md), [ModpackKnowledgeService](modpack-knowledge.md), [CompanionSessionManager](../companion/session-manager.md), [AdapterRegistry](../providers-adapters/adapter-registry.md)
- **owned-by:** NeoForge mod loader (`src/main/templates/META-INF/neoforge.mods.toml`)
- **joins:** [Config and Commands](config-and-commands.md), [Client Module and Mixins](../companion/client-module-and-mixins.md) (via `AureliaPayloads` and `onClientPauseStateChanged`)
- **looks-like-but-is-not:** [AureliaClientMod](../companion/client-module-and-mixins.md) (dist-isolated client-only entrypoint)

## If you change this

- **Hits:** Every new HTTP endpoint needs a method in `BridgeState.WorldOperations` and its delegating override in `MinecraftWorldOperations` (`AureliaMod.java:216-366`); every new common config key passed to the engine must be wired in `onServerStarted` (`AureliaMod.java:103-155`).
- **Does not hit:** Client-side rendering, skin caching, or client config (`AureliaClientMod` owns those independently).

## Surfaces

| Surface | Role |
|---|---|
| NeoForge Mod & Game Event Buses | invokes lifecycle and gameplay hooks |
| `AntiPauseHandler` (client) | calls `onClientPauseStateChanged(boolean)` |

## See

- Source: [AureliaMod.java](../../../src/main/java/dev/aurelia/AureliaMod.java)
- Metadata: [neoforge.mods.toml](../../../src/main/templates/META-INF/neoforge.mods.toml)

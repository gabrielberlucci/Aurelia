---
type: object
title: WorldMemoryStore
description: Per-world atomic JSON spatial memory (base center, waypoints, indexed chests, death history, notes, skill_state)
cluster: storage-memory
universe: live
status: verified
verified: 2026-12-26 (commit 15f4b69 on main)
entity: src/main/java/dev/aurelia/memory/WorldMemoryStore.java
---

# WorldMemoryStore

Per-world persistent spatial memory store backed atomically by `<world>/data/aurelia_world_memory.json`.

## Why this shape

Separating per-world memory from global identity (`config/muse_identity.json`) keeps base coordinates, waypoints, Base Chest Map entries, death coordinates, and notes isolated per save; using pure Java + Gson + `System.Logger` lets `WorldMemoryStoreTest` run offline without Minecraft or SLF4J.

## Shape

- Persists 6 sections (`SCHEMA_VERSION = 1`) with hard bounds: `base_center`, `waypoints` (`MAX_WAYPOINTS = 256`), `chests` (`MAX_CHESTS = 1024`), `death_history` (`MAX_DEATH_HISTORY = 20`), `notes` (`MAX_NOTES = 200`), and `skill_state` (`MAX_SKILL_STATE_ENTRIES = 256`, `MAX_SKILL_STATE_VALUE_BYTES = 16384`, scoped `skill_id -> key -> JSON value`).
- Recovers from empty/corrupt JSON by backing up the corrupt file and starting clean; batches writes via `dirty` flag + `flushIfDirty()` (`WorldMemoryStore.java:68-107`).
- Exposed via `GET /memory/world` and `POST /memory/world` (`CompanionSessionManager.java:790-870`).

Citations: `src/main/java/dev/aurelia/memory/WorldMemoryStore.java:34-109`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:202-211`

## Connected to

- **owns:** `<world>/data/aurelia_world_memory.json`, `BaseCenter`, `Waypoint`, `ChestEntry`, `DeathEntry`
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [UnifiedStorageService](unified-storage-service.md), [BaseChestIndexer](base-chest-indexer.md), [ContainerInspector](container-inspector.md), [Grave Adapters](../providers-adapters/graves-and-waystones.md) (read death coordinates via `ProviderContext`)
- **looks-like-but-is-not:** [IdentityStore](../companion/identity-store.md) (global across worlds) or [PlayerBlockTracker](../engine/safety-guard.md) (per-dimension NBT `SavedData`)

## If you change this

- **Hits:** `UnifiedStorageService` (tier `base_chest_map`), `BaseChestIndexer`, `ContainerInspector`, `CompanionSessionManager` (`readWorldMemory`, `mutateWorldMemory`, `onLivingDeath`), `GraveAdapter`/`CorpseAdapter`, and `WorldMemoryStoreTest`.
- **Does not hit:** `IdentityStore`, `AureliaClientMod`, or `AStarPathfinder`.

## Surfaces

| Surface | Role |
|---|---|
| `GET /memory/world` & `POST /memory/world` | reads/mutates sections |
| `BaseChestIndexer` / `ContainerInspector` / `onLivingDeath` | writes `chests` and `death_history` |
| `UnifiedStorageService` / `GraveAdapter` / `CorpseAdapter` | reads `chests` and `death_history` |

## See

- Source: [WorldMemoryStore.java](../../../src/main/java/dev/aurelia/memory/WorldMemoryStore.java)
- Tests: [WorldMemoryStoreTest.java](../../../src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java)

---
type: object
title: IdentityStore and Validator
description: Immutable-UUID profile persistence in config/muse_identity.json and PATCH /identity validation
cluster: companion
universe: live
status: verified
verified: 2026-12-26 (commit e23f917 on main)
entity: src/main/java/dev/aurelia/player/IdentityStore.java
---

# IdentityStore and Validator

Pure-Java identity persistence (`IdentityStore`, backed by `config/muse_identity.json`) and input sanitizer (`IdentityValidator`) guaranteeing Muse's UUID never changes across restarts, worlds, or live username/skin edits.

## Why this shape

Keeping UUID strictly immutable preserves vanilla `.dat` inventory, Lootr loot tables, and FTB Teams membership whenever Muse changes username or skin; keeping both classes pure Java enables offline JUnit testing without Minecraft.

## Shape

- `IdentityStore` loads or creates `IdentityProfile(uuid, username, SkinProfile)` atomically, backing up corrupt files and never mutating `uuid` in `updateUsername`, `updateSkin`, or `updateProfile` (`IdentityStore.java:24-126`).
- `IdentityValidator` validates `PATCH /identity` payloads (username regex `^[A-Za-z0-9_]{1,16}$`, skin source `none`/`mojang`/`url`/`file`, skin model `slim`/`classic`, URL/path safety) producing `ValidatedPatch`.

Citations: `src/main/java/dev/aurelia/player/IdentityStore.java:24-130`, `src/main/java/dev/aurelia/player/IdentityValidator.java:1-50`

## Connected to

- **owns:** `config/muse_identity.json`, `IdentityProfile`, `SkinProfile`, `ValidatedPatch`
- **owned-by:** [CompanionSessionManager](session-manager.md) (created in `AureliaMod.onServerStarted`)
- **joins:** [BrainBridgeServer](../core/brain-bridge-server.md) (`PATCH /identity`), [Client Module and Mixins](client-module-and-mixins.md) (`IdentitySyncPayload` -> `CompanionSkinCache`)
- **looks-like-but-is-not:** [AureliaConfig](../core/config-and-commands.md) (NeoForge TOML config; identity is standalone JSON in `config/muse_identity.json`)

## If you change this

- **Hits:** `CompanionSessionManager.updateIdentity`, `IdentitySyncPayload`, `CompanionSkinCache`, `IdentityStoreTest`, and `IdentityValidationTest`.
- **Does not hit:** World-scoped `WorldMemoryStore` (`data/aurelia_world_memory.json`) or vanilla `.dat` format (as long as UUID stays immutable).

## Surfaces

| Surface | Role |
|---|---|
| `PATCH /identity` | validates via `IdentityValidator` and persists via `IdentityStore` |
| `CompanionSessionManager` | reads on `join()` and broadcasts `IdentitySyncPayload` on player login/update |

## See

- Store: [IdentityStore.java](../../../src/main/java/dev/aurelia/player/IdentityStore.java)
- Validator: [IdentityValidator.java](../../../src/main/java/dev/aurelia/player/IdentityValidator.java)
- Tests: [IdentityStoreTest.java](../../../src/test/java/dev/aurelia/player/IdentityStoreTest.java), [IdentityValidationTest.java](../../../src/test/java/dev/aurelia/player/IdentityValidationTest.java)

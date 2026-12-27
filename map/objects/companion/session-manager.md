---
type: object
title: CompanionSessionManager
description: Central orchestrator owning the synthetic player lifecycle, 20 TPS tick loop, and subsystem wiring
cluster: companion
universe: live
status: verified
verified: 2026-12-26 (commit 6c3cf20 on main)
entity: src/main/java/dev/aurelia/player/CompanionSessionManager.java
---

# CompanionSessionManager

Central server-side orchestrator ("Session Manager") that owns the single `SyntheticPlayer` lifecycle (`join`/`leave`/respawn), instantiates and wires every gameplay subsystem, and drives the 20 TPS tick pipeline.

## Why this shape

Consolidating subsystem instantiation and tick ordering in one per-server coordinator guarantees a strict priority hierarchy every tick (safety expiry -> respawn -> threat scan -> survival reflexes -> combat -> user actions -> synthetic physics -> co-op) and exposes one `ProviderContext` to `AdapterRegistry`.

## Shape

- Constructs and owns `CompanionCoopHandler`, `ConfirmationManager`, `SafetyGuard`, `FlightHierarchy`, `SpellRegistry`, `TeleportRegistry` (with `NativeTeleportProvider`), `LocomotionController`, `ActionRunner`, `SurvivalReflexController`, `CombatController`, `WorldMemoryStore`, `UnifiedStorageService`, `UpgradeUiProvider.Registry`, `AutonomyIdleTracker`, `OpportunitySnapshotBuilder`, and `SkillStore` (`config/aurelia/skills/`).
- Exposes `providerContext()` for `AdapterRegistry.bindProviders(...)` (`CompanionSessionManager.java:226-236`).
- Drives lifecycle (`join`, `leave`, `onServerTick`, `onRealPlayerLoggedIn`, `onRealPlayerChat`, `onEntityInteract`, `onLivingDamage`, `onLivingDeath`), `/aurelia tp`/`unstuck` (`SafeSpotFinder`), `captureWorldState`, and all action/storage/memory/adapter/skill (`saveSkill`, `listSkills`, `runSkill`, `stopActiveSkill`) entrypoints.

Citations: `src/main/java/dev/aurelia/player/CompanionSessionManager.java:98-237`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:412-465`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:1660-1739`

## Connected to

- **owns:** [SyntheticPlayer and Net](synthetic-player-and-net.md), [Co-op and Inventory UI](coop-and-inventory-ui.md), [ActionRunner](../engine/action-runner-and-actions.md), [Locomotion](../engine/locomotion-and-scanner.md), [Combat](../engine/combat-and-gear.md), [Survival](../engine/survival-reflexes.md), [SafetyGuard](../engine/safety-guard.md), [WorldMemoryStore](../storage-memory/world-memory-store.md), [UnifiedStorageService](../storage-memory/unified-storage-service.md), [Providers](../providers-adapters/category-providers.md)
- **owned-by:** [AureliaMod](../core/aurelia-mod.md)
- **joins:** [IdentityStore](identity-store.md), [BridgeState and EventQueue](../core/bridge-state-and-events.md), [AdapterRegistry](../providers-adapters/adapter-registry.md), `WorldStateSerializer`
- **looks-like-but-is-not:** [AureliaMod](../core/aurelia-mod.md) (mod entrypoint that lives across server restarts; `CompanionSessionManager` is recreated per `ServerStartedEvent`)

## If you change this

- **Hits:** `AureliaMod` (constructor args and `MinecraftWorldOperations`), `AureliaCommands`, `AdapterRegistry` (`ProviderContext`), and the 20 TPS execution order in `onServerTick`.
- **Does not hit:** HTTP parsing/auth in `BrainBridgeServer` or client-only skin/HUD rendering directly (those go through `AureliaPayloads`).

## Surfaces

| Surface | Role |
|---|---|
| `AureliaMod` | forwards NeoForge events and `WorldOperations` calls |
| `AureliaCommands` | calls `join`, `leave`, `teleportTo`, `unstuck`, `resolveConfirmation` |

## See

- Source: [CompanionSessionManager.java](../../../src/main/java/dev/aurelia/player/CompanionSessionManager.java)
- Snapshot Serializer: [WorldStateSerializer.java](../../../src/main/java/dev/aurelia/player/WorldStateSerializer.java)
- Serializer Tests: [WorldStateSerializerTest.java](../../../src/test/java/dev/aurelia/player/WorldStateSerializerTest.java)

---
type: object
title: ActionRunner and CompanionActions
description: Single-slot 20 TPS action runner plus interruptible and synchronous gameplay actions
cluster: engine
universe: live
status: verified
verified: 2026-12-27 (m21-container-inspect-navigation-resilient-drops)
entity: src/main/java/dev/aurelia/action/ActionRunner.java
---

# ActionRunner and CompanionActions

Single-slot 20 TPS action executor (`ActionRunner`) and the `CompanionAction` implementations covering movement, mining, interaction, crafting/smelting/enchanting/anvil, trading, container transfers, equipping, and teleportation.

## Why this shape

Enforcing one active long-running action at a time prevents competing movement or inventory edits, emits uniform `action_started` / `action_completed` / `action_failed` / `action_cancelled` events, and pauses non-critical actions for 3 seconds (`SOCIAL_PAUSE_TICKS = 60`) when a real player chats.

## Shape

- `ActionRunner` holds one `activeAction`, syncs HUD status via `CompanionCoopHandler`, mirrors `activeActionSummary` to `BridgeState`, and only ticks when survival reflexes and combat do not hold control (`ActionRunner.java:28-140`, `CompanionSessionManager.java:445-447`).
- Tick-based `CompanionAction` implementations (`CompanionAction.java:16-90`): `MoveAction`, `FollowAction`, `BoardVehicleAction`, `MineAction`, `InteractAction`, `CraftAction` (1,417 lines: crafting, smelting, enchanting, anvil), `TradeAction`, `ContainerInspectAction` (`type = "container_inspect"`, idempotent auto-inspecting navigation backed by pure-Java `ContainerInspectState`), `ContainerTransferAction`, and `SkillRunAction` (`type = "skill_run"`, stepping Cobalt `LuaSandboxEngine` sessions at 20 TPS) plus ad-hoc recovery actions from `GraveAdapter` / `CorpseAdapter`.
- `MineAction.BoundedDropCollector` (shared by `MineAction`, `InteractAction`, and `AttackAction`) is backed by pure-Java `DropCollectionTracker`, skipping individual unreachable drops (`MAX_TICKS_PER_DROP`, locomotion `FAILED`, or 2x `ARRIVED` outside pickup range `> 1.2`) without aborting remaining pickups and surfacing `skipped_unreachable_drops` in completion details.
- Synchronous one-shot actions dispatched on the server thread without occupying the runner slot: `EquipAction` and `TeleportAction` (`TeleportAction.java:20-119`).

Citations: `src/main/java/dev/aurelia/action/ActionRunner.java:28-140`, `src/main/java/dev/aurelia/action/CompanionAction.java:16-90`, `src/main/java/dev/aurelia/action/TeleportAction.java:20-119`

## Connected to

- **owns:** active `CompanionAction` slot, monotonic `act-N` IDs, social pause state
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [Locomotion and Scanner](locomotion-and-scanner.md), [SafetyGuard](safety-guard.md), [Category Providers](../providers-adapters/category-providers.md) (`FlightHierarchy`, `TeleportRegistry`), [Co-op Presence and Inventory UI](../companion/coop-and-inventory-ui.md), [BridgeState and EventQueue](../core/bridge-state-and-events.md)
- **looks-like-but-is-not:** [Survival Reflexes](survival-reflexes.md) and [Combat Controller](combat-and-gear.md) (autonomous 20 TPS controllers that run *before* and can preempt `ActionRunner`)

## If you change this

- **Hits:** `CompanionSessionManager` (`start*Action`, `stopAction`), `BrainBridgeServer` `/action/*` handlers, `GraveAdapter`/`CorpseAdapter` (via `ProviderContext.actionRunner()`), and `ContainerInspector` (`move_if_needed`).
- **Does not hit:** `IdentityStore`, `AureliaClientMod`, or `AdapterRegistry` discovery.

## Surfaces

| Surface | Role |
|---|---|
| `POST /action/*` endpoints | start/stop actions or run `EquipAction`/`TeleportAction` |
| `CompanionSessionManager.onServerTick` | ticks `ActionRunner` after survival and combat |
| `GraveAdapter` / `CorpseAdapter` | submit navigation-to-grave recovery actions |

## See

- Runner: [ActionRunner.java](../../../src/main/java/dev/aurelia/action/ActionRunner.java)
- Contract: [CompanionAction.java](../../../src/main/java/dev/aurelia/action/CompanionAction.java)
- Actions: [ContainerInspectAction.java](../../../src/main/java/dev/aurelia/action/ContainerInspectAction.java), [ContainerInspectState.java](../../../src/main/java/dev/aurelia/action/ContainerInspectState.java), [DropCollectionTracker.java](../../../src/main/java/dev/aurelia/action/DropCollectionTracker.java), [CraftAction.java](../../../src/main/java/dev/aurelia/action/CraftAction.java), [TeleportAction.java](../../../src/main/java/dev/aurelia/action/TeleportAction.java), [EquipAction.java](../../../src/main/java/dev/aurelia/action/EquipAction.java)

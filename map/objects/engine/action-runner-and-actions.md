---
type: object
title: ActionRunner and CompanionActions
description: Single-slot 20 TPS action runner plus interruptible and synchronous gameplay actions
cluster: engine
universe: live
status: verified
verified: 2027-01-02 (commit 8d66e03 on main)
entity: src/main/java/dev/aurelia/action/ActionRunner.java
---

# ActionRunner and CompanionActions

Single-slot 20 TPS action executor (`ActionRunner`) and the `CompanionAction` implementations covering movement, mining, interaction, crafting/smelting/enchanting/anvil, trading, container transfers, equipping, and teleportation.

## Why this shape

Enforcing one active long-running action at a time prevents competing movement or inventory edits and emits uniform `action_started` / `action_completed` / `action_failed` / `action_cancelled` events. Real-player chat never pauses active actions or zeroes movement (`social_paused` remains `false` in `/world/state` for schema compatibility).

## Shape

- `ActionRunner` holds one `activeAction`, notifies an optional `stuckListener` whenever `action_stuck` is published (feeding `CompanionSessionManager`'s rescue stuck-freshness timestamp), syncs HUD status via `CompanionCoopHandler`, mirrors `activeActionSummary` (enriched with `ActionObservabilitySupport` progress fields) to `BridgeState`, and only ticks when survival reflexes and combat do not hold control (`ActionRunner.java:28-140`, `CompanionSessionManager.java:445-447`). `action_failed` and `action_stuck` payloads add `hint` (`ActionObservabilitySupport.ACTION_FAILURE_LUA_HINT`) pointing Muse to the Lua skill runtime (`GET /skills/host_api`, `GET /skills/list`, `POST /skills/run`) when a native action fails.
- Tick-based `CompanionAction` implementations (`CompanionAction.java:16-90`): `MoveAction`, `FollowAction`, `BoardVehicleAction`, `MineAction`, `PlaceBlockAction` (backed by pure-Java `BlockPlacementSelector`; uses non-destructive `allowPlace` scaffolding reach with BOM-reserved target item, optional backpack/storage pull of disposable blocks, and top-down temporary-scaffolding cleanup on completion/failure/cancel), `InteractAction` (with optional pure-Java `InteractHitMath` sub-block `hit_offset` targeting in `[0.0, 1.0]`), `EatAction`, `CraftAction` (crafting, portable 3x3 crafting via `PortableCraftingMatcher`, smelting, enchanting, anvil), `TradeAction`, `ContainerInspectAction` (`type = "container_inspect"`, idempotent auto-inspecting navigation backed by pure-Java `ContainerInspectState`), `ContainerTransferAction`, `UseItemAction` (`type = "use_item"`, instant or timed hold-and-release backed by pure-Java `UseItemTracker` with rare-item `SafetyGuard` checks and `stopUsingItem()` cleanup), `SleepAction` (`type = "sleep"`, bed navigation + `BedBlock.canSetSpawn` pre-check + explicit-sleep isolation + pure-Java `SleepOutcomeMapper`), `InputPulseAction` (`type = "input"`, bounded `1..100` tick jump/sneak/sprint/stride pulses firing `jumpFromGround()` and resetting all inputs on completion/cancel/pause, backed by pure-Java `InputPulseSpec`), and `SkillRunAction` (`type = "skill_run"`, stepping Cobalt `LuaSandboxEngine` sessions at 20 TPS) plus ad-hoc recovery actions from `GraveAdapter` / `CorpseAdapter`.
- `MineAction.BoundedDropCollector` (shared by `MineAction`, `InteractAction`, and `AttackAction`) is backed by pure-Java `DropCollectionTracker`, skipping individual unreachable drops (`MAX_TICKS_PER_DROP`, locomotion `FAILED`, or 2x `ARRIVED` outside pickup range `> 1.2`) without aborting remaining pickups and surfacing `skipped_unreachable_drops` in completion details.
- `FollowAction` and `MoveAction` support explicit `FlightMode` (`auto`, `prefer_flight`, `ground_only`), keep routine internal replans silent (retaining live counters in `/world/state` and emitting `action_stuck` only on genuine post-recovery or terminal failures), mirror owner flight automatically under `auto` (including modded jetpacks and separations `>= 12` blocks), and surface compact `SpatialBlockageSummary` details on terminal failures such as `trapped_in_enclosure`. `ContainerInspectAction` and `BuildBlueprintAction` accept any grounded or hover stance within `4.5`-block eye-to-hit reach across permitted exposed faces, complete immediately upon entering live reach, and attach compact blockage summaries on terminal failure/pause.
- Synchronous one-shot actions dispatched on the server thread without occupying the runner slot: `EquipAction` (including free `hotbar_slot` / `selectHotbarSlot` allowing empty slots `0..8`), `UnequipAction` (armor including chest-slot jetpacks, offhand, mainhand, `armor`, or `curio:<slot_id>` back to inventory with optional `drop` fallback), `DropAction`, `LookAction` (backed by pure-Java `LookMath`), and `TeleportAction` (`TeleportAction.java:20-119`).

Citations: `src/main/java/dev/aurelia/action/ActionRunner.java:28-140`, `src/main/java/dev/aurelia/action/CompanionAction.java:16-90`, `src/main/java/dev/aurelia/action/TeleportAction.java:20-119`

## Connected to

- **owns:** active `CompanionAction` slot, monotonic `act-N` IDs
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [Locomotion and Scanner](locomotion-and-scanner.md), [SafetyGuard](safety-guard.md), [Category Providers](../providers-adapters/category-providers.md) (`FlightHierarchy`, `TeleportRegistry`), [Co-op Presence and Inventory UI](../companion/coop-and-inventory-ui.md), [BridgeState and EventQueue](../core/bridge-state-and-events.md)
- **looks-like-but-is-not:** [Survival Reflexes](survival-reflexes.md) and [Combat Controller](combat-and-gear.md) (autonomous 20 TPS controllers that run *before* and can preempt `ActionRunner`)

## If you change this

- **Hits:** `CompanionSessionManager` (`start*Action`, `stopAction`), `BrainBridgeServer` `/action/*` handlers, `GraveAdapter`/`CorpseAdapter` (via `ProviderContext.actionRunner()`), and `ContainerInspector` (`move_if_needed`).
- **Does not hit:** `IdentityStore`, `AureliaClientMod`, or `AdapterRegistry` discovery.

## Surfaces

| Surface | Role |
|---|---|
| `POST /action/*` endpoints | start/stop actions or run `EquipAction`/`UnequipAction`/`TeleportAction` |
| `CompanionSessionManager.onServerTick` | ticks `ActionRunner` after survival and combat |
| `GraveAdapter` / `CorpseAdapter` | submit navigation-to-grave recovery actions |

## See

- Runner & Observability: [ActionRunner.java](../../../src/main/java/dev/aurelia/action/ActionRunner.java), [ActionObservabilitySupport.java](../../../src/main/java/dev/aurelia/action/ActionObservabilitySupport.java)
- Contract: [CompanionAction.java](../../../src/main/java/dev/aurelia/action/CompanionAction.java)
- Actions: [PlaceBlockAction.java](../../../src/main/java/dev/aurelia/action/PlaceBlockAction.java), [BlockPlacementSelector.java](../../../src/main/java/dev/aurelia/action/BlockPlacementSelector.java), [DropAction.java](../../../src/main/java/dev/aurelia/action/DropAction.java), [EatAction.java](../../../src/main/java/dev/aurelia/action/EatAction.java), [PortableCraftingMatcher.java](../../../src/main/java/dev/aurelia/action/PortableCraftingMatcher.java), [ContainerInspectAction.java](../../../src/main/java/dev/aurelia/action/ContainerInspectAction.java), [ContainerInspectState.java](../../../src/main/java/dev/aurelia/action/ContainerInspectState.java), [DropCollectionTracker.java](../../../src/main/java/dev/aurelia/action/DropCollectionTracker.java), [InteractHitMath.java](../../../src/main/java/dev/aurelia/action/InteractHitMath.java), [LookAction.java](../../../src/main/java/dev/aurelia/action/LookAction.java), [LookMath.java](../../../src/main/java/dev/aurelia/action/LookMath.java), [UseItemAction.java](../../../src/main/java/dev/aurelia/action/UseItemAction.java), [UseItemTracker.java](../../../src/main/java/dev/aurelia/action/UseItemTracker.java), [SleepAction.java](../../../src/main/java/dev/aurelia/action/SleepAction.java), [SleepOutcomeMapper.java](../../../src/main/java/dev/aurelia/action/SleepOutcomeMapper.java), [InputPulseAction.java](../../../src/main/java/dev/aurelia/action/InputPulseAction.java), [InputPulseSpec.java](../../../src/main/java/dev/aurelia/action/InputPulseSpec.java), [CraftAction.java](../../../src/main/java/dev/aurelia/action/CraftAction.java), [TeleportAction.java](../../../src/main/java/dev/aurelia/action/TeleportAction.java), [EquipAction.java](../../../src/main/java/dev/aurelia/action/EquipAction.java), [UnequipAction.java](../../../src/main/java/dev/aurelia/action/UnequipAction.java)

---
type: process
title: 20 TPS Tick Loop (Reflexes, Combat, Actions)
description: Strict per-tick execution priority from safety expiry and survival reflexes through combat, actions, physics, and co-op
status: verified
verified: 2026-12-26 (commit e23f917 on main)
consumes: [../objects/companion/session-manager.md, ../objects/engine/safety-guard.md, ../objects/engine/survival-reflexes.md, ../objects/engine/combat-and-gear.md, ../objects/engine/action-runner-and-actions.md]
produces: [../objects/companion/synthetic-player-and-net.md, ../objects/companion/coop-and-inventory-ui.md, ../objects/core/bridge-state-and-events.md]
---

# tick-loop-reflexes-actions

Advances Muse's entire real-time simulation once per Minecraft server tick (20 TPS) in strict priority order so survival and self-defense always preempt cloud-initiated actions.

## Input -> Movement -> Output

`ServerTickEvent.Post` invokes `CompanionSessionManager.onServerTick()`. Each tick expires safety confirmations, checks pending respawn, scans nearby threats, runs `SurvivalReflexController`, runs `CombatController`, runs `ActionRunner` only if neither survival nor combat claimed movement control, drives synthetic server physics, and ticks `CompanionCoopHandler`. Movement, attacks, eating, HUD status updates, and `EventQueue` notifications emit directly on the server thread.

## Why this shape

If `ActionRunner` ran before survival or combat, a long mining or walking task would march Muse straight into lava or ignore attackers; calling `player.tickSyntheticServer()` after all movement intents ensures velocity, knockback (`pendingMotion`), gravity, and food apply in the same tick.

## Steps

1. `AureliaMod.onServerTickPost` forwards `ServerTickEvent.Post` to `CompanionSessionManager.onServerTick()` (`src/main/java/dev/aurelia/AureliaMod.java:169-173`).
2. `confirmationManager.tickExpiry()` expires overdue safety prompts even while Muse is offline (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:413`).
3. If `activePlayer` has `consumePendingRespawn()`, respawn immediately and return (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:418-420`).
4. `combatController.scanThreats(player)` feeds `survivalReflexController.tick(...)` (highest movement/item priority: hazard escape, auto-eat, totem/potion, retreat) (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:424-435`).
5. `combatController.tick(...)` evaluates target engagement, melee/ranged/shield tactics, and `SpellRegistry.tryCastCombatSpell` (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:436-444`).
6. If `!reflex.tookMovementControl() && !combat.active()`, `actionRunner.tick(player)` advances the active `CompanionAction` (respecting 3s social chat pause unless `isCritical()`) (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:445-447`, `src/main/java/dev/aurelia/action/ActionRunner.java:128-140`).
7. `player.tickSyntheticServer()` applies physics/knockback/chunk tracking and `coopHandler.tick(player)` handles bed sleeping, pickup, greeting, and HUD status sync (`src/main/java/dev/aurelia/player/CompanionSessionManager.java:448-449`).

## If you change this

- **Hits:** `CompanionSessionManager.onServerTick`, `SurvivalReflexController`, `CombatController`, `ActionRunner`, `LocomotionController`, `SyntheticPlayer.tickSyntheticServer`, `CompanionCoopHandler`.
- **Does not hit:** `BrainBridgeServer` HTTP thread pool or `AdapterRegistry` mod discovery.

## Surfaces

| Surface | Role |
|---|---|
| NeoForge `ServerTickEvent.Post` | 20 Hz clock driver |
| `EventQueue` & `StatusSyncPayload` | receive emitted alerts, action lifecycle events, and HUD labels |

## See

- Objects: [CompanionSessionManager](../objects/companion/session-manager.md), [Survival Reflexes](../objects/engine/survival-reflexes.md), [Combat Controller](../objects/engine/combat-and-gear.md), [ActionRunner](../objects/engine/action-runner-and-actions.md), [Locomotion](../objects/engine/locomotion-and-scanner.md)
- Source: [CompanionSessionManager.java](../../src/main/java/dev/aurelia/player/CompanionSessionManager.java)

---
type: object
title: SurvivalReflexController and FoodSelector
description: Highest-priority 20 TPS survival reflexes (lava/drowning/suffocation/powder snow escape, auto-eat, totem/potions, retreat)
cluster: engine
universe: live
status: verified
verified: 2026-12-28 (commit 779eae4 on main)
entity: src/main/java/dev/aurelia/survival/SurvivalReflexController.java
---

# SurvivalReflexController and FoodSelector

Highest-priority 20 TPS survival reflex controller (`SurvivalReflexController`), pure-Java priority evaluator (`SurvivalReflexEvaluator`), and variety-aware food picker (`FoodSelector`).

## Why this shape

Running survival reflexes ahead of both `CombatController` and `ActionRunner` ensures lava/drowning/suffocation/powder snow escape, emergency totem/potion use, and low-HP retreat never wait on Muse cloud latency; isolating `SurvivalReflexEvaluator` and `FoodSelector` as pure Java allows deterministic offline tests.

## Shape

- `SurvivalReflexController` runs first in `CompanionSessionManager.onServerTick` (`CompanionSessionManager.java:918-931`), handling lava/fire/drowning (gated on real submersion so surface swimming does not spam alerts)/suffocation/powder snow escape (ranked below fire extinguish so burning players put out fire first, with `SafetyGuard`-gated powder snow block breaking as stuck fallback), auto-eating (with reflection-guarded Spice of Life lookup for `solcarrot`, `solvalheim`, `solapplepie`), emergency totem equip, healing/fire-resistance potions, and retreat (`SurvivalReflexController.java:53-160`).
- Suffocation escape (`ESCAPE_SUFFOCATION`) triggers only on real in-wall suffocation damage or sustained interior eye-center overlap (`>= 4` ticks with `0.05` interior margin) inside a full-obstruction suffocating block — never on brief `Entity.isInWall()` grazing against walls, cables, glass panes, or stairs. Wall-edge nudge velocity impulses are removed. Survival retreat consumes `CombatController.ThreatScan.hasRetreatThreat()`, which excludes collider-occluded mobs behind glass/walls/fences and neutral/passive `Enemy` entities not targeting the companion or owner. Movement preemption discards pending navigation and its route.
- Emits throttled survival alerts (`ALERT_THROTTLE_TICKS = 40`) to `BridgeState.eventQueue()` and reports `tookMovementControl()` so `ActionRunner` yields control cleanly.
- `SurvivalReflexEvaluator` and `FoodSelector` hold pure-Java reflex priority and new-food scoring logic.

Citations: `src/main/java/dev/aurelia/survival/SurvivalReflexController.java:53-160`, `src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java:1-50`, `src/main/java/dev/aurelia/survival/FoodSelector.java:1-50`

## Connected to

- **owns:** `FoodSelector`, eating/drinking/suffocation-mining tick state, powder snow stuck tracker, alert throttle map
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [Combat Controller](combat-and-gear.md) (receives `ThreatScan`, passes `ReflexTickResult`), [Locomotion](locomotion-and-scanner.md), [SafetyGuard](safety-guard.md) (gates suffocation block breaking), [BridgeState and EventQueue](../core/bridge-state-and-events.md)
- **looks-like-but-is-not:** [Grave Adapters](../providers-adapters/graves-and-waystones.md) (post-death recovery; survival reflexes act *before* death)

## If you change this

- **Hits:** `CompanionSessionManager.onServerTick`, `CombatController.tick` (which consumes `ReflexTickResult`), `WorldStateSerializer` (active reflex reporting), `FoodSelectorTest`, and `SurvivalReflexEvaluatorTest`.
- **Does not hit:** `BrainBridgeServer` routes, `UnifiedStorageService`, or `AdapterRegistry`.

## Surfaces

| Surface | Role |
|---|---|
| `CompanionSessionManager.onServerTick` | executes reflex tick every server tick |
| `AureliaConfig` (`survival.*`) | supplies enabled, hunger threshold, retreat HP ratio, preferNewFoods |

## See

- Controller: [SurvivalReflexController.java](../../../src/main/java/dev/aurelia/survival/SurvivalReflexController.java)
- Pure Logic: [SurvivalReflexEvaluator.java](../../../src/main/java/dev/aurelia/survival/SurvivalReflexEvaluator.java), [FoodSelector.java](../../../src/main/java/dev/aurelia/survival/FoodSelector.java)
- Tests: [SurvivalReflexEvaluatorTest.java](../../../src/test/java/dev/aurelia/survival/SurvivalReflexEvaluatorTest.java), [FoodSelectorTest.java](../../../src/test/java/dev/aurelia/survival/FoodSelectorTest.java)

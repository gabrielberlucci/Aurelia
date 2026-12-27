---
type: object
title: CombatController and GearEvaluator
description: 20 TPS real-attribute melee/ranged/shield/spell combat engine and pure-Java gear scorer
cluster: engine
universe: live
status: verified
verified: 2026-12-27 (commit 1dcffde on main)
entity: src/main/java/dev/aurelia/combat/CombatController.java
---

# CombatController and GearEvaluator

20 TPS combat controller (`CombatController`) and pure-Java equipment scorer (`GearEvaluator`) that select weapons/armor/shields from real attributes and invoke `SpellRegistry` in real time.

## Why this shape

Evaluating real item attributes and enchantments rather than hardcoded vanilla tiers lets Muse automatically equip modded/Apotheosis weapons and armor; separating `GearEvaluator` as pure Java allows offline unit testing (`GearEvaluatorTest`).

## Shape

- `CombatController` scans threats (`scanThreats` with line-of-sight filtering for passive targets), tracks `recentAttackers` (`RECENT_ATTACKER_TTL_TICKS = 200`), executes melee/bow/crossbow/shield/creeper-dodge/strafe tactics guided by pure-Java `CombatTactics` (ranged/melee dead-zone resolution, vertical jump-reach, projectile-immune Wither Phase 2 melee override, target-loss grace and re-engage cooldown hysteresis), and invokes `SpellRegistry.tryCastCombatSpell` on cooldown (`SPELL_CAST_COOLDOWN_TICKS = 15`) (`CombatController.java:63-120`, `CombatTactics.java:7-45`).
- Runs inside `CompanionSessionManager.onServerTick` after `SurvivalReflexController` and before `ActionRunner`, preempting non-combat actions when `combat.active()` is true and allowing interrupted `FollowAction`s to resume cleanly after combat (`CompanionSessionManager.java:436-447`).
- `GearEvaluator` scores melee DPS, ranged weapons, and armor pieces from attribute modifiers and enchantment bonuses (also reused by `EquipAction` presets).

Citations: `src/main/java/dev/aurelia/combat/CombatController.java:63-120`, `src/main/java/dev/aurelia/combat/CombatTactics.java:7-45`, `src/main/java/dev/aurelia/combat/GearEvaluator.java:1-50`, `src/main/java/dev/aurelia/player/CompanionSessionManager.java:423-447`

## Connected to

- **owns:** target lock, `recentAttackers`, shield/bow/spell cooldown state
- **owned-by:** [CompanionSessionManager](../companion/session-manager.md)
- **joins:** [Survival Reflexes](survival-reflexes.md) (consumes `ThreatScan` and `ReflexTickResult`), [Category Providers](../providers-adapters/category-providers.md) (`SpellRegistry`), [ActionRunner](action-runner-and-actions.md) (preempted while combat is active), [Locomotion](locomotion-and-scanner.md)
- **looks-like-but-is-not:** `EquipAction` (explicit API equip command; reuses `GearEvaluator` but runs on demand, not at 20 TPS)

## If you change this

- **Hits:** `CompanionSessionManager.onServerTick`, `SurvivalReflexController` (threat/creeper handoff), `EquipAction` (via `GearEvaluator`), `SpellRegistry` combat spell context, and `GearEvaluatorTest`.
- **Does not hit:** `SafetyGuard` block protection or `WorldMemoryStore`.

## Surfaces

| Surface | Role |
|---|---|
| `CompanionSessionManager.onServerTick` | calls `scanThreats` and `tick` |
| `AureliaMod.onLivingDamagePost` | feeds real attackers into `CombatController` via `CompanionSessionManager.onLivingDamage` |

## See

- Controller & Tactics: [CombatController.java](../../../src/main/java/dev/aurelia/combat/CombatController.java), [CombatTactics.java](../../../src/main/java/dev/aurelia/combat/CombatTactics.java)
- Evaluator: [GearEvaluator.java](../../../src/main/java/dev/aurelia/combat/GearEvaluator.java)
- Tests: [GearEvaluatorTest.java](../../../src/test/java/dev/aurelia/combat/GearEvaluatorTest.java)

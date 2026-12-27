# Delivery Summary - m15-combat-ranged-vertical-reach

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added pure-Java `CombatTactics` helper encapsulating ranged vs. melee mode selection, dead-zone fallback (`3.6`–`5.5` blocks), bow-charge hysteresis, projectile-immunity override, and melee vertical jump-reach.
- Updated `CombatController` to track `unreachableMeleeTicks` (reset on target change, `dist <= MELEE_REACH`, melee hit, `reset(...)`, and `endCombat(...)`), detect powered Wither Phase 2 (`WitherBoss.isPowered()`), delegate ranged/melee decisions to `CombatTactics`, and include vertical jump-reach alongside existing collision/water jump triggers.
- Added `CombatTacticsTest` covering ranged distance/LOS/ammo checks, dead-zone elevation and unreachable-tick fallback, bow-charge hysteresis, powered Wither melee override, and vertical jump-reach boundaries.

## Files Created or Changed

- `src/main/java/dev/aurelia/combat/CombatTactics.java` — pure-Java tactical decision helper (created)
- `src/main/java/dev/aurelia/combat/CombatController.java` — wired `CombatTactics`, `unreachableMeleeTicks`, `WitherBoss.isPowered()`, and jump-reach (edited)
- `src/test/java/dev/aurelia/combat/CombatTacticsTest.java` — JUnit 5 unit tests for `CombatTactics` (created)

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew test`: `BUILD SUCCESSFUL in 23s`
  - `./gradlew compileJava`: `BUILD SUCCESSFUL in 1s`

## Deviations & Follow-Ups

- Deviations from `spec.md`: none
- Follow-ups for next milestones: none

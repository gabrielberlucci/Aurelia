# Delivery Summary - m16-combat-los-hysteresis-follow-resume

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- Added pure-Java threat-qualification and target-retention hysteresis helpers (`shouldConsiderThreat`, `shouldKeepCurrentTarget`) and documented constants (`TARGET_LOST_GRACE_TICKS = 20`, `REENGAGE_COOLDOWN_TICKS = 20`, `DISENGAGE_RADIUS_MARGIN = 2.0`) to `CombatTactics`.
- Updated `CombatController.scanThreats` and `CombatController.tick` to require line of sight for passive `Enemy` and `targetingRealPlayer` auto-combat targets, retain the active target during temporary LOS loss (`< 20` ticks) within `combatRadius + 2.0`, apply a `20`-tick passive re-engage cooldown after `threats_cleared`, and bypass cooldown/LOS for `recentAttacker` and `targetingCompanion`.
- Added combat suspend/resume hooks to `CompanionAction` (`isResumableAfterCombat()`, `onCombatPause(ActionContext)`), implemented them in `FollowAction` to reset transient locomotion/replan state, and updated `ActionRunner` with `suspendForCombat` / `resumeAfterCombat` (emitting `action_resumed` on resume and clearing suspended actions on explicit `start`/`stop`).
- Added JUnit 5 unit tests in `CombatTacticsTest` covering LOS filtering, re-engage cooldown, self-defense bypass, LOS-loss grace, and disengage radius margin.

## Files Created or Changed

- `src/main/java/dev/aurelia/combat/CombatTactics.java` — pure-Java LOS threat filtering and hysteresis helpers + constants (edited)
- `src/main/java/dev/aurelia/combat/CombatController.java` — wired `CombatTactics` into `scanThreats`, tracked `targetLostLosTicks` and `reengageCooldownTicks`, and integrated `ActionRunner.suspendForCombat` / `resumeAfterCombat` (edited)
- `src/main/java/dev/aurelia/action/CompanionAction.java` — added default `isResumableAfterCombat()` and `onCombatPause(ActionContext)` hooks (edited)
- `src/main/java/dev/aurelia/action/FollowAction.java` — marked `follow` resumable after combat and reset transient locomotion/replan state in `onCombatPause` (edited)
- `src/main/java/dev/aurelia/action/ActionRunner.java` — added `suspendForCombat` / `resumeAfterCombat`, `action_resumed` event, and clean cancellation on explicit `start`/`stop` (edited)
- `src/test/java/dev/aurelia/combat/CombatTacticsTest.java` — added JUnit 5 tests for `shouldConsiderThreat` and `shouldKeepCurrentTarget` (edited)

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `.\gradlew.bat test`: `BUILD SUCCESSFUL in 26s`
  - `.\gradlew.bat compileJava`: `BUILD SUCCESSFUL in 1s`

## Deviations & Follow-Ups

- Deviations from `spec.md`: none
- Follow-ups for next milestones: none

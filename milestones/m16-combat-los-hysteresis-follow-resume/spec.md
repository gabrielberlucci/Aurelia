# Spec - m16-combat-los-hysteresis-follow-resume

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] Passive `Enemy` mobs (not `recentAttacker` and not `targetingCompanion`) require `companion.hasLineOfSight(entity)` to trigger `autoCombat` in `CombatController.scanThreats` (cave mobs behind stone are ignored and do not trigger combat or imminent-creeper retreat).
- [ ] Mobs actively targeting a real player (`targetingRealPlayer`) require line of sight under `autoCombat`, while `recentAttacker` and `targetingCompanion` continue to engage for self-defense.
- [ ] Hysteresis & anti-flicker:
  - While `combatActive`, the current target is retained for up to `TARGET_LOST_GRACE_TICKS` (`20` ticks / 1s) of temporary LOS loss within `combatRadius + DISENGAGE_RADIUS_MARGIN` (`radius + 2.0` blocks) so brief occlusion or boundary jitter does not flicker combat.
  - After `endCombat(..., "threats_cleared")`, a `REENGAGE_COOLDOWN_TICKS` (`20` ticks / 1s) cooldown suppresses passive `autoCombat` re-engagement; direct attackers (`recentAttacker`) and mobs targeting the companion (`targetingCompanion`) bypass the cooldown immediately.
- [ ] `FollowAction` auto-resumption:
  - `CompanionAction` defines `default boolean isResumableAfterCombat() { return false; }` and `default void onCombatPause(ActionContext ctx)`.
  - `FollowAction` returns `true` for `isResumableAfterCombat()` and resets transient locomotion/replan state (`moving`, `replanCooldownTicks`, `lastFailedTargetPos`, `portalTarget`, `currentStatus`) in `onCombatPause`.
  - `ActionRunner` supports `suspendForCombat(SyntheticPlayer)` (suspends resumable actions without emitting `action_cancelled`; cancels non-resumable non-critical actions with `"preempted_by_combat"`) and `resumeAfterCombat(SyntheticPlayer)` (restores the suspended action, HUD status, and active action summary, and emits `action_resumed`).
  - Explicit `ActionRunner.start(...)` or `ActionRunner.stop(...)` clears any suspended action cleanly (emitting `action_cancelled`).
  - `CombatController` calls `actionRunner.suspendForCombat(companion)` on `justEngaged` and `actionRunner.resumeAfterCombat(companion)` on `endCombat` when `reason` is `"threats_cleared"`.
- [ ] Pure-Java decision logic in `CombatTactics` (`shouldConsiderThreat`, `shouldKeepCurrentTarget`) is covered by JUnit 5 unit tests in `CombatTacticsTest`.

## 2. In Scope

- Extend `CombatTactics` with pure-Java threat-qualification and target-retention/hysteresis helpers + documented constants (`TARGET_LOST_GRACE_TICKS = 20`, `REENGAGE_COOLDOWN_TICKS = 20`, `DISENGAGE_RADIUS_MARGIN = 2.0`).
- Update `CombatController` to use `CombatTactics` in `scanThreats`, track `targetLostLosTicks` and `reengageCooldownTicks` (reset in `reset()`), and integrate `ActionRunner.suspendForCombat` / `resumeAfterCombat`.
- Update `CompanionAction`, `FollowAction`, and `ActionRunner` for combat suspend/resume of `follow`.
- Add unit tests in `CombatTacticsTest`.

## 3. Out of Scope

- General action queue or resuming non-`follow` actions (`mine`, `build`, `skill`, `move`, etc.).
- New HTTP endpoints, OpenAPI schema changes, or config options.

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/combat/CombatTactics.java` | edit | Add pure-Java threat LOS filtering and target-retention/hysteresis helpers and constants |
| `src/main/java/dev/aurelia/combat/CombatController.java` | edit | Wire `CombatTactics` in `scanThreats`, track `targetLostLosTicks` and `reengageCooldownTicks`, and call `ActionRunner.suspendForCombat` / `resumeAfterCombat` |
| `src/main/java/dev/aurelia/action/CompanionAction.java` | edit | Add default `isResumableAfterCombat()` and `onCombatPause(ActionContext)` hooks |
| `src/main/java/dev/aurelia/action/FollowAction.java` | edit | Mark `follow` resumable after combat and reset transient locomotion/replan state in `onCombatPause` |
| `src/main/java/dev/aurelia/action/ActionRunner.java` | edit | Implement `suspendForCombat` / `resumeAfterCombat`, emit `action_resumed`, and clear suspended state on explicit `start`/`stop` |
| `src/test/java/dev/aurelia/combat/CombatTacticsTest.java` | edit | Add JUnit 5 tests for `shouldConsiderThreat` and `shouldKeepCurrentTarget` |

## 5. Architecture / Contract Impact

- Locked decisions affected: none.
- API contract / OpenAPI impact: additive `action_resumed` event emitted on `EventQueue` when a combat-suspended `follow` resumes (no endpoint/schema breaking change).

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test`
2. `./gradlew compileJava`
3. `python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

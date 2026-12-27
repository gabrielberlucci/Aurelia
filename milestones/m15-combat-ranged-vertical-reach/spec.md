# Spec - m15-combat-ranged-vertical-reach

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] No combat dead zone between `MELEE_REACH` (`3.6`) and `RANGED_MIN_DISTANCE` (`5.5`): when a target stays out of melee reach (e.g., Wither hovering in a hole/cave), the companion either jumps into melee range or switches to bow/crossbow instead of standing idle and taking hits.
- [ ] Tactical jump-reach: in melee mode, the companion jumps on ground when the target is horizontally close (`horizDist <= 3.6`) and moderately elevated (`0.6 < deltaY <= 2.2`) so jump-attacks connect.
- [ ] Ranged fallback & charge hysteresis: if a target with line of sight is `> 3.6` blocks away and either strongly elevated (`deltaY > 1.8`) or unreachable by melee for `>= 15` ticks (~0.75s), switch to ranged (when a usable bow/crossbow + ammo exist); while `bowCharging`, do not abort the shot unless line of sight is lost, the target becomes projectile-immune, or the target closes into standing melee reach (`dist <= 3.6 && deltaY <= 1.5`).
- [ ] Projectile immunity check: never draw bow/crossbow against a powered Wither (`WitherBoss.isPowered()`, Phase 2); force melee engagement instead.
- [ ] Pure-Java decision logic (`CombatTactics`) is covered by JUnit 5 unit tests covering dead-zone fallback, jump-reach, bow-charge hysteresis, and Wither Phase 2 melee override.

## 2. In Scope

- Extract a pure-Java `CombatTactics` helper in `dev.aurelia.combat` for mode selection (`MELEE` vs `RANGED`), ranged-charge retention, and melee jump-reach decisions.
- Update `CombatController` to:
  - Track `unreachableMeleeTicks` (reset on melee hit, target change, `dist <= MELEE_REACH`, or combat end).
  - Detect projectile-immune targets (`target instanceof WitherBoss wither && wither.isPowered()`).
  - Delegate ranged/melee selection and melee jump decisions to `CombatTactics`.
- Add `CombatTacticsTest` under `src/test/java/dev/aurelia/combat/` verifying all decision boundaries.

## 3. Out of Scope

- Boss-specific strategies beyond projectile immunity (e.g., Ender Dragon crystals, Warden avoidance).
- Changes to `GearEvaluator`, `SurvivalReflexController`, `LocomotionController`, or HTTP/OpenAPI contracts.
- New mod configuration options (thresholds stay as documented constants in `CombatTactics`).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/combat/CombatTactics.java` | create | Pure-Java tactical decision helper (mode selection, dead-zone fallback, bow hysteresis, vertical jump-reach) |
| `src/main/java/dev/aurelia/combat/CombatController.java` | edit | Wire `CombatTactics`, track `unreachableMeleeTicks`, detect `WitherBoss.isPowered()`, and trigger melee jump-reach |
| `src/test/java/dev/aurelia/combat/CombatTacticsTest.java` | create | Unit tests for dead-zone transitions, jump-reach, bow-charge hysteresis, and projectile immunity |

## 5. Architecture / Contract Impact

- Locked decisions affected: none.
- API contract / OpenAPI impact: none.

## 6. Verification Plan (for `02_deliver`)

1. `./gradlew test` (specifically verifying `CombatTacticsTest` and existing `GearEvaluatorTest` pass)
2. `./gradlew compileJava`
3. `python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

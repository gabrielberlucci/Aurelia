---
type: milestone
title: "m16: Combat Line-of-Sight Filtering, Anti-Flicker Hysteresis & Follow Resume"
phase: "5"
description: "Require line of sight for passive auto-combat targets, add target-loss grace and re-engage cooldown hysteresis, and auto-resume follow actions after combat"
status: done
---

# m16-combat-los-hysteresis-follow-resume - Prevent phantom combat loops and resume follow

## Goal

Prevent `CombatController.scanThreats` from engaging unreachable passive `Enemy` mobs in caves/through walls, eliminate 1–2 tick `combat_engaged`/`combat_resolved` flicker via target-loss grace and re-engage cooldown hysteresis, and suspend/auto-resume `FollowAction` across combat interruptions instead of permanently cancelling it to `idle`.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/conventions.md`

## Out of Scope

- Multi-action queue or automatic resumption of stateful one-shot actions (`mine`, `build`, `skill`, `interact`, `craft`)
- New REST/OpenAPI endpoints or mod config keys
- Pathfinding or combat weapon/spell selection changes

## Next Step

Owner review of [spec.md](spec.md) before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).

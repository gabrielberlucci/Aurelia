---
type: milestone
title: "m15: Combat Dead-Zone, Vertical Jump-Reach & Wither Phase Handling"
phase: "5"
description: "Fix combat ranged/melee dead zone (3.6–5.5 blocks), add jump-reach for elevated targets, and force melee against projectile-immune Wither Phase 2"
status: done
---

# m15-combat-ranged-vertical-reach - Fix combat dead zone and elevated target engagement

## Goal

Eliminate the combat dead zone between `MELEE_REACH` (3.6) and `RANGED_MIN_DISTANCE` (5.5) so the companion smoothly jumps to strike elevated targets within jump-reach, falls back to bow/crossbow when a flying/elevated target remains out of melee reach, and forces melee when a target is immune to projectiles (such as Wither Phase 2).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/conventions.md`

## Out of Scope

- Full boss-specific AI choreography (Ender Dragon perch/crystal phases, Warden sonic boom dodging)
- New REST endpoints, config keys, or Lua skill APIs
- Bow ballistic prediction overhaul or critical-hit timing on flat ground

## Next Step

Owner review of [spec.md](spec.md) before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).

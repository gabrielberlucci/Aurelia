---
type: milestone
title: "m28: Baritone-Grade Navigation, Real Flight Physics, Non-Destructive Escape & Reflex Hygiene"
phase: "5"
description: "Overhaul server-side movement/steering, fix jetpack and creative flight physics with flight_mode and owner mirroring, add non-destructive 3D enclosure escape, calm follow/reflexes, and enable hover-capable multi-face inspect/build"
status: done
---

# m28-baritone-grade-navigation - reliable modded navigation, flight, and calm reflexes

## Goal

Rebuild the server-side navigation, flight, escape, follow, inspect/build approach, and survival reflex core so the companion moves smoothly around real ATM10 modded geometry (cables, machines, ledges, and enclosures like a Mekanism SPS), flies reliably with jetpacks and creative flight at owner-matching speed, exits enclosures non-destructively, and stops emitting false stuck alarms, random hops, or phantom fear.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/adapters.md`

## Out of Scope

- On-demand multiblock/machine/cable world scanning, full spatial map endpoints, Lua `host.place_block` silent-failure fixes, and `GET /skills/host_api` host signature discovery (deferred to [m29-spatial-perception-multiblocks-lua](../m29-spatial-perception-multiblocks-lua/CONTEXT.md)).
- External pathfinding dependencies (no Baritone dependency, no mandatory client module).
- Breaking multiblocks or player blocks without explicit `SafetyGuard` permission.

## Next Step

Owner review of [spec.md](spec.md). Once approved, execute [02_deliver](../../stages/02_deliver/CONTEXT.md) including the mandatory two-tier verification gate (automated ATM10-modeled fixtures + live ATM10 checklist).

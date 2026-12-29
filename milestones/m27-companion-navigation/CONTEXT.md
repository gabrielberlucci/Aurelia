---
type: milestone
title: "m27: Collision-Aware Ground and Flight Navigation"
phase: "5"
description: "Route the companion around modded geometry, stabilize follow and inspect, and surface blocked builds"
status: done
---

# m27-companion-navigation - navigate modded spaces safely

## Goal

Give the server-side companion a bounded route to a usable position on foot or in hover flight, with predictable recovery when the route closes.

## References to Load

- [Locked decisions](../../_shared/decisions.md)
- [Core subsystems, section 3](../../_shared/subsystems-core.md)
- [API contract](../../_shared/api-contract.md) (move, follow, inspect, build and action progress only)

## Out of Scope

- Spatial scan, multiblock recognition, and Lua host changes (m29), new dependencies, new flight providers and client automation.

## Next Step

Closed by owner decision as the shipped v1.10.0 baseline. Real ATM10 field gaps (jetpack gravity physics, continuous steering without per-step braking, non-destructive enclosure escape, owner-mirrored flight, silent replans, and hover-capable inspect/build) are carried forward into [m28-baritone-grade-navigation](../m28-baritone-grade-navigation/CONTEXT.md).

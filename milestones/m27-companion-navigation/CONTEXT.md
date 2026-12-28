---
type: milestone
title: "m27: Collision-Aware Ground and Flight Navigation"
phase: "5"
description: "Route the companion around modded geometry, stabilize follow and inspect, and surface blocked builds"
status: in-progress
---

# m27-companion-navigation - navigate modded spaces safely

## Goal

Give the server-side companion a bounded route to a usable position on foot or in hover flight, with predictable recovery when the route closes.

## References to Load

- [Locked decisions](../../_shared/decisions.md)
- [Core subsystems, section 3](../../_shared/subsystems-core.md)
- [API contract](../../_shared/api-contract.md) (move, follow, inspect, build and action progress only)

## Out of Scope

- Spatial scan and Lua host changes (m28), new dependencies, new flight providers and client automation.

## Next Step

The owner approved [spec.md](spec.md). See [check.md](check.md) for remaining live verification and [summary.md](summary.md) for the implementation and observed results.

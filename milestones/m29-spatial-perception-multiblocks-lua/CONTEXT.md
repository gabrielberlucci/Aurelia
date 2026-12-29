---
type: milestone
title: "m29: On-Demand Spatial & Multiblock Perception and Lua Host API Reliability"
phase: "5"
description: "Add on-demand multiblock/machine/cable grouping and compact spatial surroundings queries for Muse, eliminate silent Lua place_block failures, and expose documented host.* signatures"
status: planned
---

# m29-spatial-perception-multiblocks-lua - on-demand world awareness and explicit Lua host API

## Goal

Give Muse on-demand spatial and multiblock awareness without bloating routine `/world/state` payloads (expanding `/world/scan` to detect machines, pipes/cables, and connected multiblock structures as whole entities plus an on-demand compact spatial surroundings query), eliminate silent out-of-reach failures in Lua `host.place_block` and world actions, and publish complete machine-readable `host.*` signatures in OpenAPI and a queryable `GET /skills/host_api` endpoint.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`

## Out of Scope

- Core navigation, steering, flight physics, enclosure escape, follow, inspect/build approach, and survival reflex overhaul (handled in [m28-baritone-grade-navigation](../m28-baritone-grade-navigation/CONTEXT.md)).
- Always-on full voxel dumps inside `/world/state` (spatial and multiblock views remain strictly on-demand or compact terminal blockage context).

## Next Step

After [m28-baritone-grade-navigation](../m28-baritone-grade-navigation/CONTEXT.md) finishes, run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md` for owner light check.

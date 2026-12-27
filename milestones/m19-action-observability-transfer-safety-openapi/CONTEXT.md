---
type: milestone
title: "m19: Action Observability, Safe Transfers & OpenAPI Freshness"
phase: "5"
description: "Eliminate silent move/follow stalls, expose current_action progress in /world/state, make container transfers lossless with explicit partial/full semantics, and document portable crafting + schema freshness"
status: done
---

# m19-action-observability-transfer-safety-openapi - stop silent failures and harden transfer/OpenAPI contracts

## Goal

Ensure Muse never flies blind on active actions, locomotion stalls, container transfers, or stale OpenAPI schemas: emit explicit `action_stuck` / `action_failed` events for `follow` and `move`, expose live `current_action` progress inside `GET /world/state`, eliminate item loss and `null` transfer counts on full inventories/containers with explicit `partial` flags, document portable 3x3 crafting in OpenAPI, and expose schema version/hash metadata so clients always refresh stale schemas on join.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Codebase map: `../../map/objects/engine/action-runner-and-actions.md`
- Codebase map: `../../map/objects/storage-memory/container-inspector.md`
- Codebase map: `../../map/objects/core/brain-bridge-server.md`

## Out of Scope

- Real-world pathfinding geometry (doors, slabs, stairs, carpets, fences), partial-path loop caps, water-exit physics, and drowning submersion gating (deferred to `m20-real-world-pathfinding-drowning-fix`).
- Dedicated `ContainerInspectAction` navigation/auto-inspect, accessible container face targeting, and per-drop skip lists in `BoundedDropCollector` (deferred to `m21-container-inspect-navigation-resilient-drops`).
- Fine-grained control verbs (`/action/look`, `/action/use_item`, hotbar selection, `/action/sleep`, `/action/respawn`, `/action/rescue`, input pulses) (deferred to `m22-fine-grained-control-verbs-and-rescue`).

## Next Step

Done. Signed off by the owner on 2026-12-27; see [summary.md](summary.md) and [check.md](check.md).

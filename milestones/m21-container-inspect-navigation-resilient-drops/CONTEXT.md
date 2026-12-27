---
type: milestone
title: "m21: Auto-Inspect Container Navigation, Accessible Face Targeting & Resilient Drop Collection"
phase: "5"
description: "Turn out-of-reach /container/inspect into an idempotent navigating ContainerInspectAction that auto-inspects on arrival, target accessible container faces instead of solid centers, and skip individual unreachable drops without aborting remaining pickups"
status: done
---

# m21-container-inspect-navigation-resilient-drops - reliable container interaction and drop pickup

## Goal

Eliminate container navigation/self-cancellation friction and brittle drop collection: make out-of-reach `POST /container/inspect` (`move_if_needed=true`) launch an idempotent `ContainerInspectAction` (Option B) that walks to an accessible adjacent face and automatically performs the inspection upon arrival (emitting `container_inspected` / `action_completed` without cancelling itself if repeated for the same target), target open accessible faces instead of solid block centers in both inspect and transfer flows, and add per-drop skip lists in `BoundedDropCollector` so one unreachable item never aborts collection of other reachable drops.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Codebase map: `../../map/objects/storage-memory/container-inspector.md`
- Codebase map: `../../map/objects/engine/action-runner-and-actions.md`

## Out of Scope

- `PathGrid` geometry and replanning overhaul (`m20`).
- Fine-grained control verbs (`/action/look`, `/action/use_item`, hotbar, `/action/sleep`, `/action/respawn`, `/action/rescue`, input pulses) (`m22`).

## Next Step

Run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md` for owner light check after `m20` is delivered.

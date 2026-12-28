---
type: milestone
title: "m25: 3D Block-Model Ghost Preview, Crosshair Inspector HUD & Layer Slicing"
phase: "5"
description: "Upgrade the optional client 3D Ghost Preview to render real translucent vanilla/modded block models with exact orientation, add a crosshair Ghost Block Inspector HUD, and add Y-layer slicing via commands and keybinds"
status: done
---

# m25-ghost-preview-block-models-inspector-layers - real 3D block-model preview, inspector HUD, and Y-layer slicing

## Goal

Upgrade Aurelia's optional client 3D Ghost Preview (`GhostPreviewPayload` + `GhostPreviewRenderer`) from generic cyan boxes to real semi-transparent 3D `BlockState` models (supporting vanilla and modded blocks such as reactors, machines, glass, ports, stairs, and slabs with exact orientation), add a top-right Crosshair Ghost Block Inspector HUD, and add per-player Y-layer slicing (`all | single | upto`) controlled via `/aurelia build preview` commands and optional unbound client keybinds.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`

## Out of Scope

- Full `BlockEntityRenderer` animation emulation (e.g., spinning turbine blades or dynamic entity-rendered chest lids; non-`RenderShape.MODEL` blocks gracefully fall back to tinted boxes + wireframes while remaining inspectable on the HUD).
- Multi-block "formed" connected-texture (CTM) state synthesis that requires server-side `BlockEntity` multiblock validation.
- Client-side blueprint editing, schematic placement, or Creative `/fill` shortcuts.
- Adding new HTTP REST endpoints or breaking existing `GhostPreviewPayload` wire compatibility.

## Next Step

Owner light check on [spec.md](spec.md) before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).

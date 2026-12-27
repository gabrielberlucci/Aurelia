---
type: milestone
title: "m23: Generic Block/Machine Inspection, Sub-Hit Interaction, Menu Buttons & Mod-Safe Builder"
phase: "5"
description: Add POST /world/inspect_block (BlockState, per-face Energy/Fluid/Item capabilities, opt-in bounded NBT, ContainerData), hit_offset on /action/interact, POST /container/click_button, and setPlacedBy/DataComponent-aware BuildBlueprintAction
status: done
---

# m23-block-inspection-subhit-menu-builder - generic modded machine perception, precise interaction, and mod-safe building

## Goal

Close the core server-side generic gaps that prevent Muse from inspecting modded machines/multiblocks, wrenching exact cable arms, clicking standard menu buttons, and placing modded `BlockEntity`/multiblock parts safely via Blueprints — laying the foundation for Lua Host API v2 (`m24`).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`, `../../_shared/subsystems-advanced.md`, `../../_shared/api-contract.md`

## Out of Scope

- Exposing new `host.*` bindings inside the Cobalt Lua sandbox (deferred to `m24-lua-skill-host-api-v2`).
- Dynamic runtime reflection / human-approved `BlockEntity` method invocation for proprietary mod packets (deferred to a future opt-in milestone).
- Mod-specific adapters for Extreme Reactors, Thermal, Industrial Foregoing, or Pipez.
- Client-side GUI screen driving or raw NBT mutation.

## Next Step

Owner light check on [spec.md](spec.md) before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).

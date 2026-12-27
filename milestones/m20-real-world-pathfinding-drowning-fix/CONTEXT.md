---
type: milestone
title: "m20: Real-World Pathfinding, Water/Ledge Transitions & Drowning Submersion Guard"
phase: "5"
description: "Teach A* pathfinding about doors and partial blocks (slabs, stairs, carpets, fences), add goal-progress stuck detection with varied replanning and partial-path caps, harden water/ledge exits, and gate drowning alerts on real submersion"
status: done
---

# m20-real-world-pathfinding-drowning-fix - real-world terrain navigation and true drowning detection

## Goal

Make 3D locomotion reliable inside real modded Minecraft bases and terrain (such as TNP Limitless 8) by modeling doors, fence gates, slabs, stairs, carpets, and fences accurately in `PathGrid`, measuring stuck state by goal progress instead of raw displacement, penalizing failed cells/edges on replan, capping partial-path loops, making water exits and drops/ledges safe with short ledge rescue, and ensuring drowning reflexes/alerts fire only when genuinely submerged.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Codebase map: `../../map/objects/engine/locomotion-and-scanner.md`
- Codebase map: `../../map/objects/engine/survival-reflexes.md`

## Out of Scope

- Action observability / `current_action` / container transfer safety (`m19`).
- Dedicated `ContainerInspectAction`, accessible container face targeting, and per-drop skip lists (`m21`).
- Fine-grained control verbs (`/action/look`, `/action/use_item`, hotbar, `/action/sleep`, `/action/respawn`, `/action/rescue`, input pulses) (`m22`).

## Next Step

Run [01_spec](../../stages/01_spec/CONTEXT.md) to draft `spec.md` for owner light check after `m19` is delivered.

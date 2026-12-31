---
type: milestone
title: "m31: Live Brain Activity HUD & Automatic Item-Handoff Perception"
phase: "5"
description: "Add hybrid BrainBridge activity tracking, POST /status, animated category-colored HUD/overhead status, and automatic debounced player item-handoff perception (Q-drops and inventory UI)"
status: done
---

# m31-brain-activity-hud-item-perception - live brain activity status and automatic item-handoff perception

## Goal

Make Muse's live cognitive state accurately visible in Minecraft (eliminating false `idle` states while the LLM is reasoning or executing read/planning tool calls) and make real-player item handoffs (`Q` drops into her pickup radius and direct exchanges via her inventory UI) automatically wake `/events/wait` without requiring the player to type `"dropei"` in chat.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`

## Out of Scope

- Walking automatically toward distant floor drops outside Muse's short `1.6`-block pickup radius (deliberately omitted so she never vacuums up trash items discarded by players).
- Emitting item-transfer events for non-player pickups (mined blocks, mob loot, Muse's own drops, or automated container transfers).
- Redesigning the HUD into a multi-row expanded panel or adding breaking changes to `StatusSyncPayload`'s wire format.
- Adding unrelated passive world-event triggers (e.g., player block placement or container opening).

## Next Step

Completed - owner signed off on 2026-12-31. Delivery summary: [summary.md](summary.md); verification record: [check.md](check.md).

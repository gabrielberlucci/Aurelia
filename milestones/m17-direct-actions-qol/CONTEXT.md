---
type: milestone
title: "m17: Direct World Actions & Survival QoL"
phase: "5"
description: "Add /action/place, /action/attack, /action/drop, /action/eat, portable 3x3 crafting (Crafting Table on a Stick), and post-mining drop collection"
status: done
---

# m17-direct-actions-qol - Direct World Actions & Survival QoL

## Goal

Eliminate brittle multi-step workarounds for everyday companion tasks by adding four first-class action endpoints (`POST /action/place`, `POST /action/attack`, `POST /action/drop`, `POST /action/eat`), recognizing portable 3x3 crafting items (such as Crafting Table on a Stick) in `CraftAction`, and actively collecting dropped items after `MineAction`.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`

## Out of Scope

- FTB Ultimine integration (deferred to a dedicated milestone spec because it requires server-side mod internals research and multi-block `SafetyGuard` preview validation).
- Modifying autonomous hostile combat targeting or `CombatController` hysteresis rules from `m15`/`m16`.
- Multi-block schematic/blueprint building (already covered by `/build/*`).

## Next Step

Milestone complete and signed off by the owner. See [summary.md](summary.md) and [check.md](check.md).

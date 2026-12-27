---
type: milestone
title: "m18: FTB Ultimine Adapter (Vein/Shape Mining & Area Right-Click)"
phase: "5"
description: "Add optional ModList-guarded FtbUltimineAdapter supporting vein/shape mining on /action/mine, area right-click (harvest/till/strip/flatten) on /action/interact, full-selection SafetyGuard pre-validation, durability/hunger guards, and multi-anchor drop collection"
status: done
---

# m18-ftb-ultimine - FTB Ultimine adapter for area mining and right-click actions

## Goal

Enable the companion to safely use **FTB Ultimine** (`ftbultimine`) when installed — for both vein/shape mining (`POST /action/mine`) and area right-click operations such as crop harvesting, hoe tilling, axe stripping, and shovel flattening (`POST /action/interact`) — with strict `ModList`-guarded isolation, full-selection `SafetyGuard` pre-validation, configurable tool durability and hunger guards, explicit structured failure codes, and multi-anchor post-action drop collection.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`

## Out of Scope

- Automatic/heuristic Ultimine activation without explicit `ultimine: true` in the request.
- Partial/filtered execution when a secondary block in the Ultimine selection fails `SafetyGuard` (strict all-or-nothing pre-validation).
- Silent fallback to single-block breaking/interaction when `ultimine: true` cannot activate.
- Custom FTB Ultimine shape registration or modifying FTB Ultimine server config values at runtime.
- New Lua `host.mine` / `host.interact` primitives (Lua skills can already query `FtbUltimineAdapter` via `host.adapter_call("ftbultimine", ...)`).

## Next Step

Owner light check and approval of [spec.md](spec.md) before starting [02_deliver](../../stages/02_deliver/CONTEXT.md).

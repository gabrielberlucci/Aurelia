---
type: milestone
title: "m33: Decorative Chiseling Adapters (Chipped, Rechiseled, Rechiseled: Create, Rechipped & Chisel)"
phase: "5"
description: "Add ModList-guarded ChippedAdapter, RechiseledAdapter (covering Rechiseled, Rechiseled: Create, and Rechipped), and ChiselAdapter for survival-safe non-hitting decorative block conversion"
status: done
---

# m33-decorative-chiseling-adapters - decorative workbench and chisel adapters

## Goal

Enable Muse to discover and craft/chisel decorative block variants across **Chipped**, **Rechiseled**, **Rechiseled: Create**, **Rechipped**, and **Chisel** in 100% Survival mode via `POST /adapters/call` (and Lua `host.adapter_call`) — supporting both GUI-equivalent inventory conversion and non-breaking in-world block chiseling without hitting/breaking blocks or relying on fragile client-only GUI packets.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`

## Out of Scope

- Changing core `ContainerInspector` menu-session lifecycle for arbitrary stateless modded workbenches or item-opened GUIs.
- Adding vanilla Stonecutter support to `POST /action/craft` (can be handled independently in a core crafting milestone).
- Automating Create kinetic contraption construction/rotation for `rechiseledcreate:mechanical_chisel` (only inspection of existing Mechanical Chisels is included alongside full handheld Rechiseled: Create chiseling).

## Next Step

Completed - owner signed off on 2027-01-02 (live modpack test deferred by owner). Delivery summary: [summary.md](summary.md); verification record: [check.md](check.md).

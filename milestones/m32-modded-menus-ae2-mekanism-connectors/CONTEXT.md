---
type: milestone
title: "m32: Modded Menu Introspection, Typed AE2 Storage & Real Mekanism Machine Controls"
phase: "5"
description: "Fix interaction-opened modded menus and slot semantics (Mekanism Metallurgic Infuser, AE2 Inscriber upgrades), rewrite Ae2StorageAdapter on typed AE2 APIs, and replace MekanismAdapter machine stubs with real Side Config, chemical/infusion telemetry, dump, and machine upgrades"
status: done
---

# m32-modded-menus-ae2-mekanism-connectors - authentic modded menus, typed AE2 storage, and real Mekanism controls

## Goal

Eliminate the three Priority 1 connector failures blocking modded tech automation in Aurelia: (1) `ContainerInspector` skipping authentic `AbstractContainerMenu` opening and misclassifying modded slots on interaction-opened machines such as Mekanism's Metallurgic Infuser (missing menu and Extra/Infusion slot) and AE2's Inscriber (inaccessible upgrade slots), (2) `Ae2StorageAdapter` returning zeroed `search`/`stats` and crashing on `extract` due to broken reflective calls, and (3) `MekanismAdapter` machine operations being unimplemented or fake-success stubs.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`

## Out of Scope

- Expanding `ModApiBridge` / `ModApiPolicy` dynamic reflection (multi-hop traversal, method search filter, `CHEAT_MUTATOR_TOKENS` refinement, and interaction-opened menus in `/world/inspect_block_api` — deferred to Priority 2).
- Rewriting `RefinedStorageAdapter`, `TomsStorageAdapter`, `IntegratedDynamicsStorageAdapter`, `DraconicEvolutionAdapter`, or `RelicsAdapter` (deferred to follow-up adapter hardening).
- Adding AE2 autocrafting job scheduling (`ICraftingService`) or Mekanism multiblock/fission reactor controllers.
- Changing any locked architecture decisions in `_shared/decisions.md` or introducing mandatory runtime mod dependencies.

## Next Step

Completed - owner signed off on 2027-01-02. Delivery summary: [summary.md](summary.md); verification record: [check.md](check.md).

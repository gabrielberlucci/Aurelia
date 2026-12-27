---
type: milestone
title: "m10: Sandboxed Lua/Cobalt Skill Runtime, Static Validator & Global Skill Store"
phase: "4"
description: "Add Cobalt Lua 5.2 skill sandbox with per-tick cycle budgets, static validation, structured step-trace diagnostics, global mod+version skill store, per-world skill state, and /skills/* endpoints"
status: done
---

# m10-lua-skill-runtime - Sandboxed Lua/Cobalt skill runtime and global skill store

## Goal

Deliver Aurelia's Phase 4 **Skill Runtime & Memory** subsystem on **Lua 5.2 / Cobalt**: a tick-sliced, sandboxed execution engine with static pre-validation, structured error *step-trace* diagnostics (error line + surrounding world/capability/slot snapshot), a global disk-backed skill library keyed by `mod_id` + version, per-world persistent skill state in `WorldMemoryStore`, and the `/skills/*` REST endpoints.

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (milestone-specific): `../../_shared/subsystems-advanced.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/conventions.md`
- Historical benchmark context: `../../poc/results.md`

## Out of Scope

- Blueprint & Schematics engine (`.nbt`/`.litematic`/`.schem`), Bill of Materials (BOM), palette remapping, build checkpoints, and client 3D Ghost Preview (deferred to `m11-blueprint-schematics-builder`).
- Wave 2 mega-mod adapters (`StorageNetworkAdapter`, `MekanismAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) and `capture_player_view()` (Phase 5).
- Unsandboxed Java interop (`luajava`), dynamic `require`/`loadfile`/`os`/`io` access, or executing skills outside `SafetyGuard`.

## Next Step

Milestone complete and signed off by the owner. Proceed to the next milestone (`m11-blueprint-schematics-builder`).

---
type: reference
title: Advanced Subsystems
description: Heavy modpack knowledge indexer, sandboxed skill runtime, and blueprint/schematics builder
status: locked
---

# Advanced Subsystems - knowledge DB, skill runtime, and builder

Detailed design for subsystems 5–7. See [decisions.md](decisions.md) for constraints and [subsystems-core.md](subsystems-core.md) for storage and locomotion hooks.

## 1. Heavy Modpack Knowledge (Optimized for TNP Limitless 8)

* **100% Asynchronous in Background + On-Disk Cache keyed by Modpack Signature** (hash of `mod_id` + version + datapacks).
* **Sources:**
  * `RecipeManager` + **JEI/EMI** Bridge (client)
  * Guidebooks (**Patchouli**, **GuideME**, **Modonomicon**)
  * **FTB Quests** (`ServerQuestFile.INSTANCE` + `TeamData`)
  * **Decorative Block Visual Catalog** (tags + `VoxelShape` + `BlockState` + dominant RGB/HSL color extracted from textures)

## 2. Skill Runtime & Memory

* **Sandboxed script runtime** (Lua vs JS — exact language to be locked in during Phase 0 prototype, see [roadmap.md](roadmap.md)) with:
  * per-tick cycle budgets
  * static validation before execution
  * **step-trace with structured diagnostics** on error (error line + state of surrounding blocks/capabilities/slots)
* **Scoping:**
  * **Global skills** stored keyed by `mod_id` + version (reusable across worlds)
  * **Spatial memory** (base, chests, waypoints, checkpoints) stored per world

## 3. Building & Schematics Engine (`Blueprint`)

* **Unified Blueprint format:** geometric primitives + palette (including modded decor queried by color/shape) + block-by-block point overrides.
* **Schematic formats:** supports **`.nbt`**, **`.litematic`**, and **`.schem`** (local folder or upload by Muse).
* **Bill of Materials (BOM) & Palette Remapping:** cross-referenced against Inventory + Backpack → Storage Network → Base Chest Map (see [subsystems-core.md](subsystems-core.md)).
* **Preview & Confirmation:** client **3D Ghost Preview** + explicit player confirmation before placement.
* **Survival Placement:** enforces reach, Flight Hierarchy/scaffolding, exact `BlockState`, and **anti-crash checkpoints** written to disk at each progress milestone.

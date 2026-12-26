---
type: milestone
title: "m04: SafetyGuard, Action Engine, World Scan & Locomotion"
phase: "2"
description: Add SafetyGuard (FtbChunksAdapter, player-block protection, rare-item lock, /muse trust, confirmations), 20 TPS ActionRunner, /world/scan, 3D destructive A* locomotion, boats/mounts, FlightProvider (CREATIVE_FLIGHT/Elytra/scaffolding), and core world actions
status: done
---

# m04-safety-locomotion-actions - safety, perception, and 3D locomotion backbone

## Goal

Build the first milestone of **Phase 2 — Vanilla Engine, Survival & Base Storage**: deliver `SafetyGuard` (with optional `FtbChunksAdapter`, player-placed block protection, rare-item lock, `/muse trust`, and interactive chat confirmations), an interruptible 20 TPS action runner with social interruption, bounded 3D perception (`POST /world/scan`), 3D locomotion (destructive A* pathfinding, swimming, boats/minecarts/mounts, portals, and `FlightProvider` hierarchy with `CREATIVE_FLIGHT`, Elytra, and scaffolding), and core world actions (`move`, `follow`, `board_vehicle`, `mine`, `interact`, `stop`).

## References to Load

- Reference (every run): `../../_shared/decisions.md`
- Reference (every run): `../../_shared/conventions.md`
- Reference (milestone-specific): `../../_shared/subsystems-core.md`
- Reference (milestone-specific): `../../_shared/api-contract.md`
- Reference (milestone-specific): `../../_shared/adapters.md`
- Reference (milestone-specific): `../../_shared/roadmap.md`

## Out of Scope

- 20 TPS survival reflexes (lava/drowning escape, eating, Spice of Life), attribute-driven combat, `SpellProvider`, `POST /action/equip`, `POST /action/craft`, `POST /action/trade`, Enchanting Table, and Anvil (`m05`)
- Per-world spatial memory (`GET/POST /memory/world`), Base Chest Map, generic container/slot introspection (`mayPlace`), `StorageProvider`, `GET /storage/search`, and `UpgradeUiProvider` (`m06`)
- Remaining Wave 1 adapters (`CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`), `TeleportProvider`, `POST /action/teleport`, and `POST /adapters/call` (`m07`)
- Wave 2 `JetpackAdapter` (`Iron Jetpacks` / Mekanism) — Phase 5 (only the `FlightProvider` interface and built-in Creative Flight, Elytra, and Scaffolding providers land here)

## Next Step

Milestone signed off and complete. Proceed to `m05` (survival reflexes, combat, magic, crafting, and trading).

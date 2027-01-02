---
type: reference
title: Architecture Decisions & Risks
description: 2-layer split, locked-in decisions, high-level system diagram, and technical mitigations
status: locked
---

# Architecture Decisions & Risks - core constraints for Aurelia (Muse Companion Mod)

Consolidated architectural constraints for building an open-source **Minecraft 1.21.1 (NeoForge)** mod that lets you play with **Muse (`muse.ai` app)** as a real companion inside heavy modpacks (reference target: **TNP Limitless 8**, ~925 mods and ~2,245 quests).

## 1. Feasibility Summary

* **Is it feasible?** Yes, provided responsibility is strictly split across **2 layers**:
  1. **Local Java Engine (20 ticks/s):** handles all real-time work inside the Minecraft JVM (physics, survival, combat + combat spells, eating, swimming, boats, Elytra, modded flight, pathfinding, block-by-block building, backpack/chest management, and skill execution).
  2. **Muse Cloud App (`muse.ai`):** acts as the strategic brain, chat partner, mod researcher, building architect, autonomous progression decision-maker, and skill author/debugger.
* **Why inside the JVM instead of an external bot (Mineflayer)?** Modpacks like TNP Limitless 8 have hundreds of custom blocks, items, network packets, entities, and registries. Running a **synthetic `ServerPlayer`** inside the server JVM makes Minecraft and mods treat the companion as a real second player, with no need for a 2nd account or running two instances of the modpack on the same PC.
* **How does it scale to ~925 mods without writing 500 adapters?** By combining **Generic Container/Slot/Capability Introspection** (handles ~95% of machines, backpack/chest/furnace/armor upgrades, and usable items) + **Category Interfaces (Providers)** (`FlightProvider`, `StorageProvider`, `TeleportProvider`, `SpellProvider`, `UpgradeUiProvider`, `SkillTreeProvider`) where thin *Mod Adapters* only step in for the ~5% of proprietary GUIs/packets.

## 2. Locked-In Decisions

| Area | Decision |
| :--- | :--- |
| **Version & Loader** | Minecraft **1.21.1** + **NeoForge**, **open source** project, focused on **1 companion (Muse)** configurable via file/commands. |
| **Execution** | **Server-side core** (runs directly in local Singleplayer with no dedicated server cost; dedicated-server compatible) + **optional client module**. |
| **Brain** | **Official Muse app** (`muse.ai`), no intermediate local LLM (**pure 2-layer architecture**). |
| **Network Bridge** | Official Custom Connector via **REST + OpenAPI + API Key** exposed at a fixed HTTPS URL via **Tailscale Serve** (or **Tailscale Funnel**) + *long-polling* (`wait_for_events`) with fallback in the app/WhatsApp. |
| **Communication & Presence** | In-game **text chat** + physical expressions (look at player, greeting *crouch/shift*), quick item exchange (drop on ground or right-click her to open inventory/integrated backpack), and a subtle status indicator on the HUD/overhead (*"thinking..."*, *"reading wiki..."*). |
| **Body & Identity** | **Synthetic `ServerPlayer`** (Carpet Mod style) with a **fixed UUID**. Muse chooses and can change **username + skin** (64x64 PNG, URL, or Mojang username + `slim`/`classic`) without losing inventory, Lootr loot, or team. On-demand join/leave (`join_world`/`leave_world`). |
| **Singleplayer Resilience** | Disables auto-pause on ESC/Alt+Tab while connected (or reports a clean pause state), smart **bed sleeping** (sleeps alongside if nearby, otherwise doesn't block the player), **on-disk checkpoints** to resume builds/skills after crashes, and death recovery with **Corpse/Corail Tombstone**. |
| **Survival & Safety** | **100% Survival** by default with manual rescue commands (`/aurelia tp`, `/aurelia unstuck`). **Active protection** (respects FTB Chunks/claims, asks confirmation before modifying player blocks or spending rare items) + `/aurelia trust`. |
| **Autonomy** | Configurable policy (`/aurelia autonomy <off \| assist \| partner>`, default `partner`): low-impact personal improvements she executes on her own and reports; expensive/structural upgrades using base resources she proposes in chat (or executes directly under `/aurelia trust`). |
| **Reflexes, Combat & Magic** | Survival reflexes always active (including prioritizing new foods if Spice of Life is present). Combat using real attributes + `SpellProvider` hook to cast spells (Iron's Spells / Ars Nouveau) in real time. Configurable destructive pathfinding, swimming, boats/mounts, Elytra, and **Flight Hierarchy**. |
| **Storage & Upgrades** | Backpacks (Sophisticated/Traveler's) integrated as an inventory extension; **Base Chest Map** via `ItemHandler` for *early-game* before Tom's/Integrated Dynamics/AE2/RS; **Slot Introspection (`mayPlace`)** to apply upgrades to backpacks, chests, furnaces, and augment tables without a dedicated adapter. |
| **Perception & Vision** | Full structured 3D data + on-demand **`capture_player_view()`** from the player's internal Minecraft framebuffer (with a subtle HUD indicator + optional manual hotkey). |
| **Mod Knowledge** | **Asynchronous background** local indexer + **on-disk cache keyed by modpack hash**: `RecipeManager` + JEI/EMI bridge (client) + Patchouli/GuideME/Modonomicon + dominant color (RGB/HSL) and `VoxelShape` of decorative blocks + crafting tree + **FTB Quests reader**. |
| **Skills & Memory** | **Sandboxed Lua runtime on Cobalt** (validated in Phase 0 `m00-bridge-poc`: `47/55` vs JS `42/55`; coroutine/yield tick-slicing and lower footprint than GraalJS) with static validation and structured diagnostic *step-trace* on error. **Global skills** keyed by `mod_id` + version; **spatial memory** (base, chests, waypoints, checkpoints) per world. |
| **Building & Schematics** | Unified Blueprint: geometric primitives + palette (including modded decor) + block-by-block override; supports **`.nbt`**, **`.litematic`**, and **`.schem`** (local folder or upload by Muse); Bill of Materials (BOM) + palette remapping; client **Ghost Preview** + confirmation; Survival placement with reach/scaffolding/flight + exact `BlockState`. |
| **Progression & Adapters** | Team progression: **automatic FTB Teams** (creates party, invites, and joins automatically) + **Apotheosis World Tier** sync. Provider architecture + initial 2-wave Adapter pack targeting **TNP Limitless 8**. |

## 3. High-Level Architecture

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                      META CLOUD — MUSE APP (muse.ai)                    │
│   Personality • Memory • Web Browser • Autonomy • Skill Authoring       │
└────────────────────────────────────┬────────────────────────────────────┘
                                     │ HTTPS (REST + OpenAPI + API Key)
                                     │ Long-Polling (/events/wait) + Tools
                                     ▼
                       ┌───────────────────────────┐
                       │ Tailscale Serve / Funnel  │
                       └─────────────┬─────────────┘
                                     │ localhost:PORT
┌────────────────────────────────────▼────────────────────────────────────┐
│                MINECRAFT 1.21.1 — NEOFORGE (SINGLE JVM)                 │
│                                                                         │
│  ┌─────────────────── SERVER-SIDE CORE (Singleplayer/Dedicated) ──────┐ │
│  │                                                                    │ │
│  │  [1. Brain Bridge]       [2. Synthetic Player]   [3. Safety Guard] │ │
│  │  • HTTP/OpenAPI Server   • ServerPlayer + Fake   • FTB Chunks      │ │
│  │  • Event Queue           • In-memory Connection  • Player Blocks   │ │
│  │  • Long-Polling          • Fixed UUID / Skin     • Rare Item Lock  │ │
│  │  • Opportunity Snapshot  • Sleep / Corpse / Swap • Autonomy Policy │ │
│  │                                                                    │ │
│  │  [4. Reflex, Combat & Locomotion Engine (20 ticks/s)]              │ │
│  │  • Survival (hunger/SoL, lava, heal, flee, death recovery)         │ │
│  │  • Combat (weapons/Apothic attrs + real-time SpellProvider)        │ │
│  │  • Locomotion (destructive A*, swim, boats, Flight/Teleport Prov.) │ │
│  │  • Container Inspector (mayPlace/UpgradeSlots, Villagers, Ench.)   │ │
│  │                                                                    │ │
│  │  [5. Builder & Checkpoints]  [6. Skill Runtime]  [7. Knowledge DB] │ │
│  │  • Primitives + Palette      • Lua 5.2 / Cobalt  • Async Indexer   │ │
│  │  • .nbt/.litematic/.schem    • Static Validation • Disk Cache      │ │
│  │  • BOM + Palette Remap       • Rich Step-Trace   • Base Chest Map  │ │
│  │  • Anti-crash Checkpoints    • Host API v2 (25)  • Books + Quests  │ │
│  │                                                                    │ │
│  │  [8. Category Providers & Pluggable Mod Adapters Registry]         │ │
│  │  • FlightProvider • StorageProvider • TeleportProvider             │ │
│  │  • SpellProvider  • SkillTreeProvider • UpgradeUiProvider          │ │
│  │  • Wave 1 (Infra): FTB Teams/Chunks/Quests/Ultimine, Curios,       │ │
│  │    Apotheosis, Backpacks, Corail/Corpse, Waystones                 │ │
│  │  • Wave 2 (UI): Mekanism, AE2/RS/Tom's/ID, Relics, Iron's Spells,  │ │
│  │    Ars Nouveau, Iron Jetpacks, Draconic Evolution, +future         │ │
│  └────────────────────────────────────────────────────────────────────┘ │
│                                    ▲                                    │
│                                    │ NeoForge Custom Payloads           │
│  ┌─────────────────── CLIENT MODULE (Optional) ───────────────────────┐ │
│  │  • Singleplayer Anti-Pause while Muse is active                    │ │
│  │  • JEI/EMI Bridge + Texture Color Analyzer (RGB/HSL decor)         │ │
│  │  • Custom Skin + Tabbed Inventory/Curios UI + HUD/Overhead Status  │ │
│  │  • 3D Block-Model Ghost Preview + Inspector HUD (+ optional Jade)  │ │
│  │  • Framebuffer Capture (capture_player_view) + HUD Indicator       │ │
│  └────────────────────────────────────────────────────────────────────┘ │
└─────────────────────────────────────────────────────────────────────────┘
```

## 4. Real Technical Risks & Mitigations

1. **Muse (`muse.ai`) loop timeout / pause:** the local Java engine stays alive, protected, and finishing tasks/checkpoints on its own; `GET /events/wait` supports `0–90s` timeouts (default `55s`, `0` for non-blocking checks).
2. **RAM blowup / lag in TNP Limitless 8 (~925 mods):** asynchronous indexing on a low-priority thread + on-disk cache keyed by modpack hash + cap on Muse's chunk-loading radius.
3. **Mods assuming a real client on `ServerPlayer`:** the fake `Connection` safely discards unknown S2C packets; hook exceptions are caught with clean logging to be turned into *Adapters* if needed.
4. **Bugs in skills or destructive autonomous actions:** sandbox with cycle budgets + `SafetyGuard` (FTB Chunks + player blocks + rare item lock) + autonomy policy requiring chat approval for expensive upgrades + rich *step-trace*.

## Related References

- Core engine subsystems: [subsystems-core.md](subsystems-core.md)
- Knowledge, skills, and building: [subsystems-advanced.md](subsystems-advanced.md)
- Providers and mod adapters: [adapters.md](adapters.md)
- REST / OpenAPI contract: [api-contract.md](api-contract.md)
- Phased roadmap: [roadmap.md](roadmap.md)

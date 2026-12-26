# Architecture & Technical Feasibility — Muse Companion Mod (Minecraft 1.21.1 / NeoForge)

Consolidated document capturing all architectural decisions for building an open-source **Minecraft 1.21.1 (NeoForge)** mod that lets you play with **Muse (`muse.ai` app)** as a real companion inside heavy modpacks (reference target: **TNP Limitless 8**, ~925 mods and ~2,245 quests).

---

## 1. Feasibility Summary

* **Is it feasible?** Yes, provided responsibility is strictly split across **2 layers**:
  1. **Local Java Engine (20 ticks/s):** handles all real-time work inside the Minecraft JVM (physics, survival, combat + combat spells, eating, swimming, boats, Elytra, modded flight, pathfinding, block-by-block building, backpack/chest management, and skill execution).
  2. **Muse Cloud App (`muse.ai`):** acts as the strategic brain, chat partner, mod researcher, building architect, autonomous progression decision-maker, and skill author/debugger.
* **Why inside the JVM instead of an external bot (Mineflayer)?** Modpacks like TNP Limitless 8 have hundreds of custom blocks, items, network packets, entities, and registries. Running a **synthetic `ServerPlayer`** inside the server JVM makes Minecraft and mods treat the companion as a real second player, with no need for a 2nd account or running two instances of the modpack on the same PC.
* **How does it scale to ~925 mods without writing 500 adapters?** By combining **Generic Container/Slot/Capability Introspection** (handles ~95% of machines, backpack/chest/furnace/armor upgrades, and usable items) + **Category Interfaces (Providers)** (`FlightProvider`, `StorageProvider`, `TeleportProvider`, `SpellProvider`, `UpgradeUiProvider`, `SkillTreeProvider`) where thin *Mod Adapters* only step in for the ~5% of proprietary GUIs/packets.

---

## 2. Locked-In Decisions

| Area | Decision |
| :--- | :--- |
| **Version & Loader** | Minecraft **1.21.1** + **NeoForge**, **open source** project, focused on **1 companion (Muse)** configurable via file/commands. |
| **Execution** | **Server-side core** (runs directly in local Singleplayer with no dedicated server cost; dedicated-server compatible) + **optional client module**. |
| **Brain** | **Official Muse app** (`muse.ai`), no intermediate local LLM (**pure 2-layer architecture**). |
| **Network Bridge** | Official Custom Connector via **REST + OpenAPI + API Key** exposed at a fixed HTTPS URL via **Tailscale Funnel** + *long-polling* (`wait_for_events`) with fallback in the app/WhatsApp. |
| **Communication & Presence** | In-game **text chat** + physical expressions (look at player, greeting *crouch/shift*), quick item exchange (drop on ground or right-click her to open inventory/integrated backpack), and a subtle status indicator on the HUD/overhead (*"thinking..."*, *"reading wiki..."*). |
| **Body & Identity** | **Synthetic `ServerPlayer`** (Carpet Mod style) with a **fixed UUID**. Muse chooses and can change **username + skin** (64x64 PNG, URL, or Mojang username + `slim`/`classic`) without losing inventory, Lootr loot, or team. On-demand join/leave (`join_world`/`leave_world`). |
| **Singleplayer Resilience** | Disables auto-pause on ESC/Alt+Tab while connected (or reports a clean pause state), smart **bed sleeping** (sleeps alongside if nearby, otherwise doesn't block the player), **on-disk checkpoints** to resume builds/skills after crashes, and death recovery with **Corpse/Corail Tombstone**. |
| **Survival & Safety** | **100% Survival** by default with manual rescue commands (`/muse tp`, `/muse unstuck`). **Active protection** (respects FTB Chunks/claims, asks confirmation before modifying player blocks or spending rare items) + `/muse trust`. |
| **Autonomy** | Configurable policy (`/muse autonomy <off \| assist \| partner>`, default `partner`): low-impact personal improvements she executes on her own and reports; expensive/structural upgrades using base resources she proposes in chat (or executes directly under `/muse trust`). |
| **Reflexes, Combat & Magic** | Survival reflexes always active (including prioritizing new foods if Spice of Life is present). Combat using real attributes + `SpellProvider` hook to cast spells (Iron's Spells / Ars Nouveau) in real time. Configurable destructive pathfinding, swimming, boats/mounts, Elytra, and **Flight Hierarchy**. |
| **Storage & Upgrades** | Backpacks (Sophisticated/Traveler's) integrated as an inventory extension; **Base Chest Map** via `ItemHandler` for *early-game* before Tom's/Integrated Dynamics/AE2/RS; **Slot Introspection (`mayPlace`)** to apply upgrades to backpacks, chests, furnaces, and augment tables without a dedicated adapter. |
| **Perception & Vision** | Full structured 3D data + on-demand **`capture_player_view()`** from the player's internal Minecraft framebuffer (with a subtle HUD indicator + optional manual hotkey). |
| **Mod Knowledge** | **Asynchronous background** local indexer + **on-disk cache keyed by modpack hash**: `RecipeManager` + JEI/EMI bridge (client) + Patchouli/GuideME/Modonomicon + dominant color (RGB/HSL) and `VoxelShape` of decorative blocks + crafting tree + **FTB Quests reader**. |
| **Skills & Memory** | **Sandboxed script** runtime (exact language — Lua vs JS — to be validated in a quick Phase 0 prototype) with static validation and structured diagnostic *step-trace* on error. **Global skills** keyed by `mod_id` + version; **spatial memory** (base, chests, waypoints, checkpoints) per world. |
| **Building & Schematics** | Unified Blueprint: geometric primitives + palette (including modded decor) + block-by-block override; supports **`.nbt`**, **`.litematic`**, and **`.schem`** (local folder or upload by Muse); Bill of Materials (BOM) + palette remapping; client **Ghost Preview** + confirmation; Survival placement with reach/scaffolding/flight + exact `BlockState`. |
| **Progression & Adapters** | Team progression: **automatic FTB Teams** (creates party, invites, and joins automatically) + **Apotheosis World Tier** sync. Provider architecture + initial 2-wave Adapter pack targeting **TNP Limitless 8**. |

---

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
                       │  Tailscale Funnel (Fixed) │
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
│  │  • Primitives + Palette      • Lua/JS Sandbox    • Async Indexer   │ │
│  │  • .nbt/.litematic/.schem    • Static Validation • Disk Cache      │ │
│  │  • BOM + Palette Remap       • Rich Step-Trace   • Base Chest Map  │ │
│  │  • Anti-crash Checkpoints    • Global (mod+ver)  • Books + Quests  │ │
│  │                                                                    │ │
│  │  [8. Category Providers & Pluggable Mod Adapters Registry]         │ │
│  │  • FlightProvider • StorageProvider • TeleportProvider             │ │
│  │  • SpellProvider  • SkillTreeProvider • UpgradeUiProvider          │ │
│  │  • Wave 1 (Infra): FTB Teams/Chunks/Quests, Curios, Apotheosis,    │ │
│  │    Backpacks, Corail/Corpse, Waystones                             │ │
│  │  • Wave 2 (UI): Mekanism, AE2/RS/Tom's/ID, Relics, Iron's Spells,  │ │
│  │    Iron Jetpacks, Draconic Evolution, +future                      │ │
│  └────────────────────────────────────────────────────────────────────┘ │
│                                    ▲                                    │
│                                    │ NeoForge Custom Payloads           │
│  ┌─────────────────── CLIENT MODULE (Optional) ───────────────────────┐ │
│  │  • Singleplayer Anti-Pause while Muse is active                    │ │
│  │  • JEI/EMI Bridge + Texture Color Analyzer (RGB/HSL decor)         │ │
│  │  • Custom Skin + HUD/Overhead Status & Expression Indicator        │ │
│  │  • 3D Ghost Preview for builds/schematics                          │ │
│  │  • Framebuffer Capture (capture_player_view) + HUD Indicator       │ │
│  └────────────────────────────────────────────────────────────────────┘ │
└─────────────────────────────────────────────────────────────────────────┘
```

---

## 4. Subsystem Details

### 4.1. Synthetic Body (`SyntheticPlayer`), Identity & Singleplayer Resilience
* Subclass of `ServerPlayer` (Carpet Mod pattern) backed by a fake in-memory `Connection` (no real socket).
* **Why this matters in modpacks:** unlike `FakePlayer`, it passes real-player checks for **Lootr** (own loot), **Curios**, **Apotheosis** (affixes/attributes), **Artifacts/Relics**, **FTB Teams**, **Corail Tombstone**, and mounts (**boats**, minecarts, horses, and modded vehicles).
* **Fixed UUID + Free Username/Skin:** UUID persisted in `config/muse_identity.json`. Muse chooses and can change her username and skin (64x64 PNG base64, URL, or Mojang username + `slim`/`classic`), synced to the client via *Custom Payload*.
* **Singleplayer Resilience & Co-op QoL:**
  * **Anti-Pause:** the client module prevents ESC or Alt+Tab from freezing the integrated server while Muse is connected (or reports a `world_paused` state to the endpoint without timing out).
  * **Bed Sleeping:** if she is near a free bed when the player lies down, she lies down too; if she is far away or beds are occupied, the mod excludes her from the sleep count required to skip the night.
  * **Anti-Crash Checkpoints:** builds (`Blueprint`) and long-running skills write checkpoints to disk at each progress milestone for automatic recovery after a crash/restart.
  * **Death & Corpse/Tombstone:** records death location/dimension; can use the **Corail Tombstone Enchanted Key** (natively via `Item.use`) or walk/fly back and interact with corpses/graves to recover all items.
  * **Item Exchange & Expressiveness:** picks up items dropped by the player (`Q`), supports right-clicking her to open a handoff/inventory + integrated backpack UI, turns her head toward the player when chatting, does a greeting *crouch/shift*, and displays a subtle status indicator (*"thinking..."*, *"building..."*, *"researching mod..."*).
  * **Chunk Loading Control:** caps the radius of chunks kept active around her when far from the player to protect PC TPS in heavy modpacks.

### 4.2. Muse ↔ Minecraft Bridge (`BrainBridge`) & Autonomy
* Lightweight HTTP server embedded in the mod listening on `127.0.0.1:<port>`, exposed at a fixed URL via **Tailscale Funnel** + `X-Muse-Api-Key`.
* **Thread Safety:** all world mutations are dispatched to `server.execute(...)` via `CompletableFuture`.
* **Event Loop (`GET /events/wait?timeout=25`):** returns immediately on chat messages, task completion/error, critical alerts, or player confirmations.
* **Autonomy System (`/muse autonomy <off|assist|partner>`):**
  * In `partner` mode (co-op default), when there is no active task and an idle timeout fires, the mod sends a compact **Opportunity Snapshot** containing: open quests in the current chapter, bottlenecks in her gear/backpack/energy (e.g., *"backpack 90% full and materials available for Stack Upgrade"*, *"unspent perk points in Corail/Relics"*, *"better Mythic armor in chest"*), and base alerts.
  * **Decision rule:** low-impact personal improvements (equipping better loot, eating new food for Spice of Life, organizing backpack, spending her own perks, crafting torches/food from surplus) she does on her own and reports; expensive upgrades using base resources (Draconic, MekaSuit, machines) she **proposes in chat** (or executes directly under `/muse trust`).

### 4.3. Local Reflex, Combat, Magic & Locomotion Engine (20 ticks/s)
1. **Critical Survival:** escape lava/fire/drowning, totem/potion/food (prioritizing foods not yet eaten if **Spice of Life** is active), emergency retreat.
2. **Real-Time Combat & Magic:** evaluates threats, chooses weapon/armor by **real attributes (`ItemAttributeModifiers` + Apothic Attributes)**, uses bow/shield/dodging, and queries **`SpellProvider`** (Iron's Spells, Ars Nouveau) to cast heal/buff/damage spells locally at 20 TPS without depending on cloud latency.
3. **Social Interruption:** pauses non-critical tasks and turns to face the player when they speak in chat.
4. **Extended Vanilla:** native engine support for **Villager trading (`MerchantMenu`)**, **Enchanting Table**, **Anvil**, and **Generic Container Introspection**.
5. **Locomotion, Dimensions & Flight Hierarchy:**
   * 3D A* pathfinder (with configurable destructive mode respecting `SafetyGuard`), swimming, boarding and rowing **boats** (including alongside the player), minecarts, modded mounts, and dimensional portal traversal.
   * **Flight Hierarchy (`FlightProvider`):** Creative Flight (`NeoForgeMod.CREATIVE_FLIGHT`) → Jetpack (with energy margin reserved for landing) → Elytra → Scaffolding/Pillaring.
   * **Unified Teleportation (`TeleportProvider`):** abstracts native teleport items (Ender Pearl, bound Dislocator, Warp Scroll, Grave's Key) and teleport networks via adapters (Waystones, Draconic Advanced Dislocator, RFTools Matter Transmitter/Receiver).

### 4.4. Unified Storage, Backpacks & Upgrade Introspection (95/5 Rule)
Instead of writing an adapter for every chest, furnace, or armor mod, the core solves 4 universal patterns:
1. **Backpacks as Extended Inventory:** Sophisticated Backpacks / Traveler's Backpack (in inventory or Curios slot) are read and used automatically as an extension of her 36 slots when picking up, crafting, and building.
2. **Base Storage Graph (Pre-AE2 → Endgame):**
   * *Early-game:* whenever she opens or scans containers at the base (vanilla chests, barrels, Sophisticated Storage, Functional Storage drawers), the mod indexes position + dimension + items via `Capabilities.ItemHandler` in the world's spatial memory.
   * *Mid/Endgame:* when storage networks are detected via `StorageProvider` (**Tom's Simple Storage**, **Integrated Dynamics**, **Refined Storage**, **AE2**), it queries and extracts directly from the network.
   * Any crafting or building automatically searches in this order: **Inventory + Backpack → Storage Network → Base Chest Map**.
3. **Generic Upgrade Slot Introspection (`AbstractContainerMenu`):**
   * When opening any container (Sophisticated Backpack/Storage, Iron Furnaces, Mystical Agriculture Tinkering Table, Thermal/Mekanism machines), the mod inspects each `Slot` using `slot.mayPlace(itemStack)` and slot class metadata (`UpgradeSlot`, `AugmentSlot`, `FuelSlot`, `OutputSlot`).
   * This allows Muse to **install upgrades into backpacks, chests, furnaces, and augments into Mystical Agriculture armor without a specific adapter**.
4. **`UpgradeUiProvider` (Thin adapter only for proprietary grids/buttons):**
   * Reserved strictly for interfaces that don't use standard slots — such as configuring internal filters/toggles on Sophisticated upgrades, the **Draconic Evolution** modular grid, and the **MekaSuit Modification Table**.

### 4.5. Heavy Modpack Knowledge (Optimized for TNP Limitless 8)
* **100% Asynchronous in Background + On-Disk Cache keyed by Modpack Signature** (hash of `mod_id` + version + datapacks).
* **Sources:** `RecipeManager` + **JEI/EMI** Bridge (client) + Guidebooks (**Patchouli**, **GuideME**, **Modonomicon**) + **FTB Quests** (`ServerQuestFile.INSTANCE` + `TeamData`) + **Decorative Block Visual Catalog** (tags + `VoxelShape` + `BlockState` + dominant RGB/HSL color extracted from textures).

### 4.6. Skill Runtime & Building/Schematics Engine
* **Skills:** Lua/JS sandbox (to be validated in Phase 0) with per-tick cycle budgets, static validation, and **step-trace with structured diagnostics** (error line + state of surrounding blocks/capabilities/slots). Technical skills stored globally (`mod_id` + version); spatial memory and checkpoints stored per world.
* **Building (`Blueprint`):** geometric primitives + palette (including modded decor by color/shape) + point overrides; supports `.nbt`, `.litematic`, and `.schem` (local folder or upload by Muse); **BOM** cross-referenced with Backpack + Storage + Base Chest Map; palette remapping; client **3D Ghost Preview** + confirmation; Survival placement with reach, Flight Hierarchy/scaffolding, and exact `BlockState`.

### 4.7. Pluggable Category Providers & Mod Adapters System
To add support for any new mod (e.g., **Powah**, **RFTools**, etc.), simply add **1 isolated class** (`implements MuseModAdapter`) loaded under `ModList.get().isLoaded("<mod_id>")` — zero core modifications.

**Initial Pack (Targeting TNP Limitless 8):**
* **Wave 1 — Essential Infrastructure & Co-op:**
  * `FtbTeamsAdapter` (creates party for player, invites, and joins automatically on `join_world`).
  * `FtbChunksAdapter` (claims and permissions).
  * `FtbQuestsAdapter` (reads chapters, text, progress, and claims rewards).
  * `CuriosAdapter` (ring/amulet/backpack/spellbook/relic slots).
  * `ApotheosisAdapter` (World Tier sync + Affix/Gem reading + Reforging Table).
  * `BackpacksAdapter` (Sophisticated Backpacks/Storage — inventory integration + upgrade filter config).
  * `GraveAdapter` (Corail Tombstone — perks/Knowledge of Death + grave recovery; Corpse).
  * `WaystonesAdapter` (`TeleportProvider` for Waystones).
* **Wave 2 — Proprietary UI/System Mega-Mods:**
  * `StorageNetworkAdapter` (`StorageProvider` for AE2, Refined Storage, Tom's Simple Storage, and Integrated Dynamics).
  * `MekanismAdapter` (Side Config, machine modes, MekaSuit/Jetpack).
  * `IronsSpellsAdapter` (`SpellProvider` — swap spells in Spellbook, cast, read mana/cooldowns).
  * `ArsNouveauAdapter` (`SpellProvider` + glyph creation/selection in Spellbook).
  * `RelicsAdapter` (`SkillTreeProvider` — spend XP on abilities + trigger actives).
  * `DraconicEvolutionAdapter` (`UpgradeUiProvider` for the modular armor/tool grid + `TeleportProvider` for the Advanced Dislocator).
  * `JetpackAdapter` (`FlightProvider` for Iron Jetpacks / similar).

---

## 5. REST / OpenAPI Contract Sketch for Muse

* **Session & Identity:** `POST /session/join`, `POST /session/leave`, `PATCH /identity` (username, PNG/URL/Mojang skin, slim/classic), `PATCH /autonomy`.
* **Events & Chat:** `GET /events/wait` (includes `opportunity_snapshot` when idle in `partner` mode), `POST /chat/send`, `POST /safety/request_confirmation`.
* **Perception & Vision:** `GET /world/state`, `POST /world/scan`, `POST /vision/capture_player_view`.
* **Storage & Containers:** `GET /storage/search` (unified search: inventory + backpack + network + base chest map), `POST /container/inspect` (returns slots + `mayPlace`/UpgradeSlots), `POST /container/transfer`.
* **Vanilla Actions, Magic & Locomotion:** `POST /action/move`, `POST /action/follow`, `POST /action/board_vehicle`, `POST /action/teleport` (via `TeleportProvider`), `POST /action/mine`, `POST /action/craft`, `POST /action/equip`, `POST /action/interact`, `POST /action/trade`, `POST /action/cast_spell`, `POST /action/stop`.
* **Knowledge & Quests:** `GET /knowledge/recipes/search`, `POST /knowledge/recipes/tree`, `GET /knowledge/books/search`, `GET /knowledge/blocks/palette`, `GET /quests/chapters`, `GET /quests/progress`, `POST /quests/claim`.
* **Building & Schematics:** `POST /build/blueprint/create`, `POST /build/schematic/upload`, `GET /build/schematic/list`, `POST /build/bom`, `POST /build/preview`, `POST /build/execute`, `GET /build/checkpoint`.
* **Skills & Memory:** `POST /skills/save`, `POST /skills/run`, `GET /skills/list`, `GET/POST /memory/world`.
* **Mod Adapters & Providers:** `GET /adapters/list`, `POST /adapters/call`.

---

## 6. Real Technical Risks & Mitigations

1. **Muse (`muse.ai`) loop timeout / pause:** the local Java engine stays alive, protected, and finishing tasks/checkpoints on its own; `GET /events/wait` uses short timeouts (20–25s).
2. **RAM blowup / lag in TNP Limitless 8 (~925 mods):** asynchronous indexing on a low-priority thread + on-disk cache keyed by modpack hash + cap on Muse's chunk-loading radius.
3. **Mods assuming a real client on `ServerPlayer`:** the fake `Connection` safely discards unknown S2C packets; hook exceptions are caught with clean logging to be turned into *Adapters* if needed.
4. **Bugs in skills or destructive autonomous actions:** sandbox with cycle budgets + `SafetyGuard` (FTB Chunks + player blocks + rare item lock) + autonomy policy requiring chat approval for expensive upgrades + rich *step-trace*.

---

## 7. Implementation Roadmap

* **Phase 0 — Proof of Concept (1–2 days):**
  * Spin up a minimal HTTP mock behind Tailscale Funnel and connect it to the real Muse Custom Connector (`muse.ai`) to measure latency, `wait_for_events`, and Sentinel approval.
  * Test with Muse generating 2–3 skills in **Lua vs JS** to lock in the sandbox language.
* **Phase 1 — Playable Foundation:**
  * NeoForge 1.21.1 Gradle project (Core + Client).
  * Synthetic `ServerPlayer` (fixed UUID, custom username/skin, `.dat` persistence, anti-pause, bed sleeping, item exchange, expressions/HUD), HTTP/OpenAPI server, and automatic `FtbTeamsAdapter`.
* **Phase 2 — Vanilla Engine, Survival & Base Storage:**
  * Reflexes (including optional Spice of Life), combat by real attributes, destructive pathfinding + `SafetyGuard`, swimming, boats/mounts, Elytra, `FlightProvider` (`CREATIVE_FLIGHT`), **Base Chest Map** + **Slot Introspection (`mayPlace`)** + `CuriosAdapter`, `BackpacksAdapter`, `GraveAdapter`, `WaystonesAdapter`.
* **Phase 3 — Knowledge, Quests & Autonomy (TNP Limitless 8 Ready):**
  * Asynchronous indexer with disk cache (`RecipeManager`, JEI/EMI, books, RGB/HSL block catalog) + `FtbQuestsAdapter` + `ApotheosisAdapter` + `OpportunitySnapshot` (`partner` mode).
* **Phase 4 — Skills, Building & Checkpoints:**
  * Sandboxed runtime with static validation and *step-trace*.
  * Blueprint engine (primitives + `.nbt`/`.litematic`/`.schem`), BOM integrated with Unified Storage, palette remapping, anti-crash checkpoints, and client Ghost Preview.
* **Phase 5 — Wave 2 Adapters (Magic, Networks & Endgame) & Polish:**
  * `StorageNetworkAdapter` (AE2/RS/Tom's/ID), `IronsSpellsAdapter`, `ArsNouveauAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter` + `capture_player_view()` + open-source contributor docs.

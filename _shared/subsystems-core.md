---
type: reference
title: Core Subsystems
description: SyntheticPlayer, BrainBridge, autonomy, 20 TPS reflex/combat/locomotion engine, and unified storage
status: locked
---

# Core Subsystems - body, bridge, reflexes, locomotion, and storage

Detailed design for subsystems 1–4 of the server-side core. See [decisions.md](decisions.md) for overall constraints and [api-contract.md](api-contract.md) for REST endpoints.

## 1. Synthetic Body (`SyntheticPlayer`), Identity & Singleplayer Resilience

* Subclass of `ServerPlayer` (Carpet Mod pattern) backed by a fake in-memory `Connection` (no real socket).
* **Why this matters in modpacks:** unlike `FakePlayer`, it passes real-player checks for **Lootr** (own loot), **Curios**, **Apotheosis** (affixes/attributes), **Artifacts/Relics**, **FTB Teams**, **Corail Tombstone**, and mounts (**boats**, minecarts, horses, and modded vehicles).
* **Fixed UUID + Free Username/Skin:** UUID persisted in `config/muse_identity.json`. Muse chooses and can change her username and skin (64x64 PNG base64, URL, or Mojang username + `slim`/`classic`), synced to the client via *Custom Payload*.
* **Singleplayer Resilience & Co-op QoL:**
  * **Anti-Pause:** the client module prevents ESC or Alt+Tab from freezing the integrated server while Muse is connected (or reports a `world_paused` state to the endpoint without timing out).
  * **Bed Sleeping:** if she is near a free bed when the player lies down, she lies down too; if she is far away or beds are occupied, the mod excludes her from the sleep count required to skip the night.
  * **Anti-Crash Checkpoints:** builds (`Blueprint`) and long-running skills write checkpoints to disk at each progress milestone for automatic recovery after a crash/restart.
  * **Death & Corpse/Tombstone:** records death location/dimension; can use the **Corail Tombstone Enchanted Key** (natively via `Item.use`) or walk/fly back and interact with corpses/graves to recover all items.
  * **Item Exchange & Expressiveness:** picks up items dropped by the player (`Q`) within her `1.6`-block base pickup radius, plus deliberate handoffs from a real `ServerPlayer` looking at her within a `6`-block range (never auto-walking toward distant drops), automatically publishes a debounced `player_item_transfer` event when a real `ServerPlayer` throws items into her pickup range or exchanges items through her inventory UI, supports right-clicking her to open a tabbed companion inventory/armor/backpack-upgrades/Curios UI (`CompanionInventoryScreen`), turns her head toward the player when chatting, does a greeting *crouch/shift*, and displays a subtle status indicator (*"thinking..."*, *"building..."*, *"researching mod..."*) resolved through layered priority (`survival > combat > action > explicit > inferred > social > baseline`).
  * **Chunk Loading Control:** caps the radius of chunks kept active around her when far from the player to protect PC TPS in heavy modpacks.

## 2. Muse ↔ Minecraft Bridge (`BrainBridge`) & Autonomy

* Lightweight HTTP server embedded in the mod listening on `127.0.0.1:<port>`, exposed at a fixed URL via **Tailscale Serve** (or **Tailscale Funnel** if reaching from outside the tailnet) + `X-Muse-Api-Key`.
* **Thread Safety:** all world mutations are dispatched to `server.execute(...)` via `CompletableFuture`.
* **Player Command Execution:** permission-level-0 Brigadier execution (`POST /action/command`) and dynamic command discovery (`GET /action/commands`) let Muse use server/modpack player commands without hardcoded mod lists.
* **Event Loop (`GET /events/wait?timeout=55`):** supports `0..90s` timeouts (default `55s`, `0` = instant non-blocking check), chat-priority delivery (`mode=important` default suppresses routine telemetry; `mode=chat` checks only `player_chat` without advancing `last_id`), and returns immediately on matching chat messages, task completion/error, critical alerts, or player confirmations.
* **Autonomy System (`/aurelia autonomy <off|assist|partner>`):**
  * In `partner` mode (co-op default), when there is no active task and an idle timeout fires, the mod sends a compact **Opportunity Snapshot** containing: open quests in the current chapter, bottlenecks in her gear/backpack/energy (e.g., *"backpack 90% full and materials available for Stack Upgrade"*, *"unspent perk points in Corail/Relics"*, *"better Mythic armor in chest"*), and base alerts.
  * **Decision rule:** low-impact personal improvements (equipping better loot, eating new food for Spice of Life, organizing backpack, spending her own perks, crafting torches/food from surplus) she does on her own and reports; expensive upgrades using base resources (Draconic, MekaSuit, machines) she **proposes in chat** (or executes directly under `/aurelia trust`).
* **Live Brain Activity & Explicit Status:** `BrainActivityTracker` observes the `GET /events/wait` and authenticated HTTP tool-call lifecycle to infer `idle`, endpoint-aware labels (`scanning...`, `inspecting...`, `researching...`, `checking storage...`, `checking quests...`, `planning build...`, `looking at screen...`, `writing skill...`), `thinking...`, and `brain paused` after 90s of link silence. `POST /status` (and `POST /chat/send` `status`) publishes an explicit status label with TTL and `clear_on_wait`, resolved above inferred activity by `CompanionStatusResolver`.

## 3. Local Reflex, Combat, Magic & Locomotion Engine (20 ticks/s)

1. **Critical Survival:** escape lava/fire/drowning (gated on real submersion)/suffocation (triggered only on real in-wall suffocation damage or sustained interior eye-center overlap inside a full-obstruction suffocating block, never wall/cable/pane/stair grazing)/powder snow (with `SafetyGuard`-gated block-break fallback), totem/potion/food (prioritizing foods not yet eaten if **Spice of Life** is active), emergency retreat (strictly from physically unobstructed, active/reachable threats — never mobs behind glass/walls/fences or passive neutral `Enemy` entities), and configurable `[survival].autoRespawn` (`false` by default -> waits for `POST /action/respawn` or `/aurelia respawn`).
2. **Real-Time Combat & Magic:** evaluates physically unobstructed threats (collider-ray verified so glass/fences do not leak phantom threats), chooses weapon/armor by **real attributes (`ItemAttributeModifiers` + Apothic Attributes)**, uses bow/shield/dodging, and queries **`SpellProvider`** (Iron's Spells, Ars Nouveau) to cast heal/buff/damage spells locally at 20 TPS without depending on cloud latency.
3. **Non-Blocking Chat:** real-player chat never pauses active actions or zeroes companion movement; Muse turns to face the speaker only when idle (`actionRunner.activeAction() == null`) while always pulsing HUD/brain-activity indicators.
4. **Extended Vanilla:** native engine support for **Villager trading (`MerchantMenu`)**, **Enchanting Table**, **Anvil**, and **Generic Container Introspection**.
5. **Locomotion, Non-Destructive Escape, Dimensions & Flight Hierarchy:**
   * Unified ground↔hover 3D A* uses live collision shapes, swept player bounds, off-center micro-offsets around thin modded shapes (cables, pipes, panes, machine collars), continuous momentum-preserving steering (no per-waypoint braking or pre-jump wipes, strict jump gating), and long-route chaining with clear-air hover corridors up to 64 blocks. Search resumes on server ticks with a shared cap of 256 expansions per tick, a 2 ms planning slice at work boundaries, and a configurable per-search `maxPathNodes` cap (default 4,096). Destructive navigation respects `SafetyGuard`.
   * **Non-Destructive 3D Enclosure Escape (`EnclosureEscapeSolver`):** bounded, tick-budgeted unbiased 3D BFS (walk, jump, drop, doors/gates, climb, swim, and hover when available) exits enclosed structures (e.g., Mekanism SPS) without breaking blocks; hermetically sealed enclosures halt cleanly with terminal code `trapped_in_enclosure` and a compact `SpatialBlockageSummary` attached only to terminal error/pause payloads.
   * **Flight Hierarchy (`FlightProvider`) & `flight_mode`:** Creative Flight (`NeoForgeMod.CREATIVE_FLIGHT`, owner-competitive cruise/pursuit speed) → Jetpack (gravity/drag-compensated `-0.08/tick` thrust + `hasImpulse`, Iron Jetpacks FE + Mekanism FE/hydrogen chemical storage, landing energy reserve) → Elytra → Scaffolding/Pillaring. Supports `flight_mode` (`auto` | `prefer_flight` | `ground_only`) on `/action/move` and `/action/follow` (with `auto` mirroring owner flight including modded jetpacks).
   * **Unified Teleportation (`TeleportProvider`):** abstracts native teleport items (Ender Pearl, bound Dislocator, Warp Scroll, Grave's Key) and teleport networks via adapters (Waystones, Draconic Advanced Dislocator, RFTools Matter Transmitter/Receiver).

## 4. Unified Storage, Backpacks & Upgrade Introspection (95/5 Rule)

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
   * Reserved strictly for interfaces that don't use standard slots — such as configuring internal filters/toggles on Sophisticated upgrades, the **Draconic Evolution** modular grid, and the **MekaSuit Modification Table**. See [adapters.md](adapters.md).

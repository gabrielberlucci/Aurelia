# Aurelia â€” Muse Companion Mod for Minecraft 1.21.1 (NeoForge)

Open-source **Minecraft 1.21.1 (NeoForge)** companion mod that connects the in-JVM game engine to the **Muse app (`muse.ai`)** as a real co-op partner, designed to thrive inside heavy modpacks (reference target: **TNP Limitless 8**).

- **Version:** `1.14.0` (OpenAPI `3.1.0` / schema version `1.14.0`, 67 HTTP paths / 68 REST routes)
- **License:** [MIT](LICENSE)
- **Architecture:** [_shared/decisions.md](_shared/decisions.md) Â· [_shared/api-contract.md](_shared/api-contract.md) Â· [CONTRIBUTING.md](CONTRIBUTING.md)

## Architecture (2-Layer Split)

1. **Local Java Engine (20 ticks/s, inside the Minecraft JVM):** Runs a Carpet-style synthetic `ServerPlayer` with a fixed UUID, survival reflexes, attribute-aware combat + `SpellProvider`, real-world-geometry 3D A* pathfinding, unified 4-tier storage, adapter-free block/machine & `mayPlace` upgrade introspection, async modpack knowledge indexer, sandboxed **Lua/Cobalt** skill runtime (Host API v2), Blueprint/Schematic builder with anti-crash checkpoints, and pluggable category-provider adapters.
2. **Muse Cloud App (`muse.ai`):** Acts as the strategic brain, chat partner, researcher, architect, and skill author over an embedded zero-dependency **HTTP + OpenAPI + API Key** bridge (`BrainBridgeServer`) with long-polling (`GET /events/wait`).

No intermediate local LLM is required.

## Key Features

- **Synthetic `ServerPlayer` Body & Co-op QoL:** Fixed UUID (`config/muse_identity.json`), dynamic username/skin (`PATCH /identity`), Lootr/Curios/Apotheosis compatibility, smart bed sleeping, item drop pickup, right-click tabbed companion inventory/armor/backpack upgrades/Curios screen, and optional Singleplayer anti-pause.
- **Live Brain Activity HUD & Automatic Item-Handoff Perception:** `BrainActivityTracker` infers `idle`, endpoint-aware labels (`scanning...`, `researching...`, `checking storage...`), `thinking...`, and `brain paused` from the `/events/wait` and tool-call lifecycle; `POST /status` sets or clears an explicit status label; the client HUD/overhead tag animates ellipses, pulses the status dot, and colors statuses by category; real-player `Q` drops within `1.6` blocks (or within a `6`-block deliberate handoff range when the player is looking at Muse) and inventory-UI exchanges publish debounced `player_item_transfer` events that wake `/events/wait` automatically.
- **Safety & Autonomy:** `SafetyGuard` enforces FTB Chunks claims, player-placed block protection, rare-item locks, entity protections, and chat confirmations (`/aurelia confirm` / `/aurelia deny`). Autonomy modes (`off`, `assist`, `partner`) emit compact `OpportunitySnapshot` digests when idle.
- **20 TPS Survival, Combat & Locomotion:** Lava/fire/drowning (real-submersion gated)/suffocation/powder-snow escape, auto-eat (with food-variety awareness), totem/potion retreat, configurable `[survival].autoRespawn` (`false` by default) + `/action/respawn` & guarded `/action/rescue`, real-attribute gear scoring with line-of-sight hysteresis & follow-resume, real-time combat spells, real-world-geometry 3D A* (doors/slabs/stairs/fences), boats/mounts, Elytra, and `FlightHierarchy` (Creative -> Mekanism Jetpack -> Iron Jetpacks -> Elytra -> Scaffolding).
  Ground and hover routes use swept player collision. Set `[locomotion].maxPathNodes` in `config/aurelia-common.toml` to cap each search (default 4,096, range 128-16,384). The planner shares 256 expansions per companion per tick and yields at work boundaries after 2 ms. Set the JVM property `-Daurelia.navigation.trace=true` to log route progress and planning cost during verification.
- **Direct Actions, Fine-Grained Control & Player Commands:** Direct world verbs (`/action/place`, `/action/attack`, `/action/drop`, `/action/eat`, `/action/equip`, `/action/unequip`, portable 3x3 crafting), fine-grained controls (`/action/look`, `/action/use_item`, `/action/hotbar`, `/action/sleep`, `/action/input`), sub-block `hit_offset` targeting on `/action/interact`, permission-level-0 player command execution (`POST /action/command`) and dynamic Brigadier command listing (`GET /action/commands`), plus action observability (`current_action`, `action_stuck`) and OpenAPI freshness metadata (`ETag`, `schema_version`, `schema_hash`). `action_failed` and `action_stuck` payloads include a `hint` pointing Muse to the Lua skill runtime (`GET /skills/host_api`, `GET /skills/list`, `POST /skills/save`, `POST /skills/run`) when a native action fails, and every HTTP endpoint error, `ok: false` response, Lua `host.*` error, and failure event carries a `hint`; hints prefer native actions and `host.*` bindings and only recommend a dedicated mod adapter when no existing route can reach the mod.
- **On-Demand Spatial & Multiblock Perception:** Routine `GET /world/state` stays lean (including nullable `variant` and `color` on every `nearby_entities` entry, active potion/status `effects`, and bounded non-default item `components` for held/inventory/curios items) while `POST /world/scan` adds `machines`, `pipes_cables`, and opt-in `multiblocks` (`include_multiblocks` or a `multiblocks` filter) with generic connected-component clustering, bounds, block-type counts, ports/controllers, companion_inside, optional read-only reflection formed state, and casing deduplication. `POST /world/spatial_summary` (and Lua `host.spatial_summary`) returns a compact bounded surroundings summary (enclosure/bounds, nearest walk/hover exits, 6-direction clearance, obstacle counts, multiblocks) without force-loading chunks.
- **Unified Storage, Block Introspection & Knowledge:** 4-tier search (`inventory -> backpack -> network -> base_chest_map`), adapter-free block/machine inspection (`POST /world/inspect_block` with `BlockState`, per-face Energy/Fluid/Item capabilities, `ContainerData`, opt-in bounded NBT), auto-navigating `POST /container/inspect` (authentic `MenuProvider` + interaction-opened modded menus before `IItemHandler` fallback, mod-aware `EXTRA`/`ENERGY`/`UPGRADE` slot roles with optional `slot_semantic`/`inner_slot_class`) + `POST /container/click_button` + lossless `POST /container/transfer` (Crafting Table menus stay open between calls for manual 3x3 crafting: deposit ingredients into grid slots `1..9`, withdraw the result from slot `0`), async `RecipeManager`/book/decorative block RGB+HSL palette indexer, and on-disk modpack-signature caching.
- **Lua/Cobalt Skills (Host API v2, 30 bindings) & Blueprint Builder:** Sandboxed Lua 5.2 runtime on Cobalt with tick-slicing, static validation, structured step-trace failure diagnostics, explicit `host_failures` surfacing even when scripts ignore `res.ok`, 30 documented `host.*` bindings (served at `GET /skills/host_api` from `SkillHostApiCatalog`, including world actions with structured `out_of_reach`/`target_unreachable`/`blockage` diagnostics, `host.equip`/`host.unequip`, `host.spatial_summary`, block inspection, recipes, and safety-gated `build_blueprint`), global mod+version skill store, unified blueprint primitives + `.nbt`/`.litematic`/`.schem` support, BOM/palette remapping, mod-safe `setPlacedBy`/`DataComponent` placement, and crash-resumable checkpoints.
- **3D Block-Model Ghost Preview, Inspector HUD & Optional Jade Integration:** Optional client 3D Ghost Preview renders real translucent vanilla/modded block models with exact orientation (`models` or `boxes`), per-player Y-layer slicing (`/aurelia build preview layer|mode` + unbound client keybinds), a top-right Crosshair Ghost Block Inspector HUD, and optional **Jade** tooltip integration (`ghostPreviewInspectorMode = "auto" | "always" | "never"`).
- **Pluggable Mod Adapters (24 Built-In, Wave 1 + Wave 2 + Wave 3 Decorative):** `ModList`-guarded adapters for FTB Teams/Chunks/Quests/Ultimine, Curios, Apotheosis, Sophisticated Backpacks, Traveler's Backpack, Corpse, Corail Tombstone, Waystones, AE2, Refined Storage, Tom's Simple Storage, Integrated Dynamics, Iron's Spells 'n Spellbooks, Ars Nouveau, Iron Jetpacks, Mekanism, Relics, Draconic Evolution, Chipped, Rechiseled (including Rechiseled: Create & Rechipped), and Chisel.
- **Optional Player Framebuffer Vision (`POST /vision/capture_player_view`):** On-demand single-frame JPEG/PNG capture over optional NeoForge custom payloads with `NativeImage` immediate release, background daemon encoding, subtle auto-fading HUD indicator, optional unbound manual share hotkey, client privacy toggle (`allowVisionCapture`), and clean dedicated-server degradation.

## Build & Install

Requirements: **JDK 21**, **Minecraft 1.21.1**, **NeoForge 21.1.268+**.

```bash
./gradlew test build
```

Drop the built JAR (`build/libs/aurelia-1.14.0.jar`) into your server or Singleplayer `mods/` folder.

- **Server-side core** works on dedicated servers and Singleplayer without requiring clients to install the mod.
- **Optional client module** adds Singleplayer anti-pause, custom companion skins, tabbed companion inventory/Curios screen, overhead/HUD status, JEI/EMI + block tint enrichment, 3D block-model Ghost Preview + Inspector HUD (+ optional Jade integration), and player framebuffer vision.

## Configuration Highlights

Generated on first boot under `config/`:

- **`aurelia-common.toml`:**
  - `[bridge]`: `enabled`, `host` (`127.0.0.1`), `port` (`8765`), auto-generated `apiKey` (256-bit hex), `requestTimeoutMs`.
  - `[autonomy]`: `defaultMode` (`partner`), `idleSnapshotSeconds`, `snapshotCooldownSeconds`, `maxOpportunities`.
  - `[safety]`: `destructivePathfinding` (`true`, `SafetyGuard`-gated), `confirmationTimeoutSeconds`, `rescueCooldownSeconds`, `rescueCombatLockSeconds`, `rareItems`.
  - `[survival]`: `enabled`, `autoCombat`, `autoRespawn` (`false`), `eatHungerThreshold`, `retreatHealthRatio`, `combatRadius`, `preferNewFoods`.
  - `[locomotion]`, `[knowledge]`, `[skills]` (including `directBlueprintMaxBlocks = 64`), `[builder]`, `[adapters]` (including `ultimineEnabled`, `ultimineMinToolDurability`, `ultimineMinFoodLevel`).
  - `[vision]`: `enabled`, `defaultMaxWidth` (`640`), `defaultMaxHeight` (`360`), `maxEncodedBytes` (`524288`), `captureTimeoutMs` (`5000`), `minCooldownMs` (`1000`).
- **`aurelia-client.toml`:**
  - `antiPause`, `showOverheadStatus`, `showHudStatus`.
  - `showGhostPreview`, `ghostPreviewOpacity`, `ghostPreviewMaxRenderBlocks`, `ghostPreviewRenderMode` (`"models"` / `"boxes"`), `showGhostPreviewInspector`, `ghostPreviewInspectorMode` (`"auto"` / `"always"` / `"never"`), `ghostPreviewInspectorMaxDistance`.
  - `allowVisionCapture` (`true`), `showVisionIndicator` (`true`), `visionHotkeyFormat` (`"jpeg"`), `visionHotkeyMaxWidth`, `visionHotkeyMaxHeight`.

## Connecting Muse via Tailscale

1. Boot your world or dedicated server once so `aurelia-common.toml` generates your `apiKey`.
2. Expose the local loopback bridge privately on your tailnet via **Tailscale Serve** (persistent across reboots):
   ```bash
   tailscale serve --bg 8765
   ```
   *(If Muse connects from outside your tailnet over the public internet instead, use `tailscale funnel 8765`.)*
3. In the **Muse app (`muse.ai`)**, configure a Custom Connector:
   - **OpenAPI Schema:** `https://<your-tailnet-host>/openapi.yaml`
   - **Auth Header:** `X-Muse-Api-Key: <apiKey from config/aurelia-common.toml>`
4. Verify liveness with `GET https://<your-tailnet-host>/health` (returns the installed mod version in `schema_version`, plus `schema_hash` and `openapi_path: "/openapi.yaml"`).

## `/aurelia` Commands

| Command | Description |
|---|---|
| `/aurelia status` | Bridge bind state, autonomy, trust, companion, vision status, action, and event count |
| `/aurelia join` / `/aurelia leave` | Spawn or disconnect the synthetic companion |
| `/aurelia tp` / `/aurelia unstuck` / `/aurelia respawn` | Rescue teleport, relocate to a safe spot, or respawn a dead companion |
| `/aurelia autonomy <off\|assist\|partner\|snapshot>` | Switch autonomy mode or inspect an `OpportunitySnapshot` |
| `/aurelia trust [on\|off\|status]` | Toggle trusted mode (foreign claims stay protected) |
| `/aurelia confirm [id]` / `/aurelia deny [id]` | Resolve pending safety confirmations |
| `/aurelia vision [status\|enable\|disable]` | Inspect or toggle server-side vision capture (`enable`/`disable` require OP level 2) |
| `/aurelia knowledge [status\|rebuild]` | Check or rebuild the async modpack knowledge index |
| `/aurelia skills [list\|status\|stop]` | Inspect or stop sandboxed Lua skills |
| `/aurelia build <status\|preview <clear\|layer <all\|single\|upto\|up\|down> [y]\|mode <models\|boxes>>\|pause\|resume [id]\|cancel>` | Manage active blueprint builds, checkpoints, and per-player 3D ghost preview layers/modes |

## Privacy & Safety

- All REST endpoints except `GET /health` require `X-Muse-Api-Key`.
- Vision capture is strictly **on-demand single frames** (no video streaming), off-loaded off the render thread, bounded in size and rate, shown via a subtle HUD indicator, and controllable by both server operators (`/aurelia vision disable`) and individual clients (`allowVisionCapture = false`).
- Vanilla clients connect seamlessly because all custom payloads are registered on `.optional()` channels.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) for development setup, code isolation rules, adapter authoring guidelines, and verification commands.

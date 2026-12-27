# Spec - m09-quests-apotheosis-autonomy

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `FtbQuestsAdapter` (`mod_id = "ftbquests"`, strictly `compileOnly` + `ModList`-guarded) registers in `AdapterRegistry` and powers `GET /quests/chapters`, `GET /quests/progress`, and `POST /quests/claim` using `ServerQuestFile.INSTANCE` and the companion's FTB `TeamData` (degrading cleanly with `available: false` when FTB Quests is absent).
- [ ] `ApotheosisAdapter` (`mod_id = "apotheosis"`, strictly `compileOnly` + `ModList`-guarded) registers in `AdapterRegistry`, automatically synchronizes the companion's Apotheosis **World Tier** with the host player on join/login, exposes **Affix & Gem** inspection (`inspect_item`, `inspect_equipped`, plus `GearMetadataProvider` hook), and supports **Reforging Table** inspection and reforging (`inspect_reforging_table`, `reforge_item`) via `POST /adapters/call` while respecting `SafetyGuard`.
- [ ] Pure-Java `AutonomyIdleTracker`, `OpportunityPolicy`, and `OpportunitySnapshotBuilder` monitor companion idle state in `partner` mode (when online, unpaused, no active action, not in combat/survival emergency) and emit a compact `OpportunitySnapshot` once `autonomy.idleSnapshotSeconds` elapses (bounded by `autonomy.snapshotCooldownSeconds`).
- [ ] `OpportunitySnapshot` aggregates open/unclaimed FTB Quests, gear/backpack bottlenecks (full backpack + upgrade eligibility, better equipment in inventory/base storage including Apotheosis rarity/affixes, low food/torches/durability), unspent Corail Tombstone perk points, and base alerts (unrecovered graves/corpses, pending safety confirmations), classifying every opportunity with `impact` (`personal_low_impact` | `base_expensive`) and `action_policy` (`execute_and_report` | `propose_in_chat`, promoted to `execute_and_report` when `/muse trust` is active).
- [ ] `GET /events/wait` includes `opportunity_snapshot` when idle in `partner` mode (and wakes long-poll via an `opportunity_snapshot` event on trigger), while suppressing automatic snapshots in `off` and `assist` modes.
- [ ] All new endpoints (`GET /quests/chapters`, `GET /quests/progress`, `POST /quests/claim`), updated `GET /events/wait` schema, and Apotheosis RPC actions are documented in `aurelia-openapi.yaml`, covered by offline JUnit 5 unit tests, and verified live on both a vanilla dedicated server (0 extra mods, 0 errors) and a modded dedicated server (with FTB Teams + FTB Quests + Apotheosis loaded).

## 2. In Scope

### 2.1 `FtbQuestsAdapter` & `/quests/*` Endpoints
- **Optional build wiring:** Add `compileOnly` FTB Quests NeoForge 1.21.1 dependency from `https://maven.ftb.dev/releases` in `build.gradle` and declare `ftbquests` as `optional` in `neoforge.mods.toml`.
- **`MuseModAdapter.QuestAccessProvider` capability:** Add a clean optional capability interface on `MuseModAdapter` (matching `ChunkClaimProvider` / `CuriosAccessProvider`) with exception-isolated forwarding helpers on `AdapterRegistry`:
  - `listChapters(ServerPlayer companion, boolean includeQuests, @Nullable String groupFilter, int limit)`
  - `readProgress(ServerPlayer companion, @Nullable String chapterId, @Nullable String questId, String statusFilter, int limit)`
  - `claimRewards(ServerPlayer companion, @Nullable String questId, @Nullable String rewardId, boolean claimAll)`
  - `summarizeOpenQuests(ServerPlayer companion, int maxQuests)` (compact summary for `OpportunitySnapshot`)
- **`FtbQuestsAdapter` (`dev.aurelia.adapter.ftb.FtbQuestsAdapter`):**
  - Resolves `ServerQuestFile.INSTANCE` and team progress (`TeamData`) for Muse's `SyntheticPlayer` (inheriting the shared party created/joined by `FtbTeamsAdapter`).
  - Translates chapter/quest titles, subtitles, and description pages cleanly into plain strings (`Component#getString()`), skipping invisible/secret locked chapters unless started.
  - **`GET /quests/chapters`:** returns `available`, `team_name`, and chapter summaries (`id`, `title`, `subtitle`, `group`, `order`, `total_quests`, `completed_quests`, `can_start_quests`, `unclaimed_rewards`, optional compact `quests` list). When `ftbquests` is absent, returns HTTP `200` with `available: false`, `reason: "ftbquests_not_loaded"`, `chapters: []`.
  - **`GET /quests/progress`:** supports `chapter_id`, `quest_id`, `status` (`all` | `open` | `in_progress` | `completed` | `unclaimed`), and `limit` (`1..100`, default `30`). Returns team summary counts plus detailed quest rows (tasks with progress/max/completed and rewards with claimed/claimable flags).
  - **`POST /quests/claim`:** accepts `{ "quest_id": "...", "reward_id": "...", "claim_all": false }`; validates quest completion and unclaimed status, calls FTB Quests reward claiming for the companion (routing overflow items cleanly via backpack/drop safety), publishes a `quest_reward_claimed` event to `EventQueue`, and returns claimed reward records.
  - Also responds to `POST /adapters/call` (`adapter_id: "ftbquests"`) for `list_chapters`, `get_progress`, and `claim_reward`.

### 2.2 `ApotheosisAdapter` (World Tier, Affixes/Gems & Reforging Table)
- **Optional build wiring:** Add `compileOnly` Apotheosis NeoForge 1.21.1 dependencies (`apotheosis` + required compile-only libs such as `placebo` / `apothic_attributes` from Maven/Modrinth) in `build.gradle` and declare `apotheosis` as `optional` in `neoforge.mods.toml`.
- **`MuseModAdapter.GearMetadataProvider` capability:** Optional capability interface returning lightweight affix/rarity/socket metadata (`GearMetadata`) for any `ItemStack` so `OpportunitySnapshot` and `WorldStateSerializer` can surface Apotheosis rarities (`common`..`mythic`/`ancient`) without hard dependencies.
- **`ApotheosisAdapter` (`dev.aurelia.adapter.apotheosis.ApotheosisAdapter`):**
  - **World Tier Auto-Sync:** On `onCompanionJoin` and `onRealPlayerJoin`, inspects the host/nearest real player's active `WorldTier` and synchronizes Muse's `SyntheticPlayer` tier to match (unlocking/applying via Apotheosis's server-side World Tier API so co-op progression stays aligned).
  - **RPC Actions (`POST /adapters/call`, `adapter_id: "apotheosis"`):**
    - `get_world_tier`: returns companion tier, host tier, and unlocked tiers.
    - `sync_world_tier`: syncs companion tier to host player (or sets an explicitly requested unlocked tier).
    - `inspect_item`: inspects an inventory slot (`slot`) or held item (`hand: "main"|"off"`) and returns rarity, affixes (id, name, level, description), socket count, empty sockets, and socketed gems (id, rarity, purity, bonuses).
    - `inspect_equipped`: returns affix/gem summaries across armor, mainhand, offhand, and active Curios slots.
    - `inspect_reforging_table`: locates a Reforging Table at `pos` (or nearest within radius `<= 16`), verifies `SafetyGuard` interact permission, and returns table tier/type, inserted item, materials/sigils/XP levels available, and candidate rarity tiers.
    - `reforge_item`: reforges an item (`inventory_slot`) at a nearby Reforging Table (`pos` optional, within reach or navigated-to) at the requested `rarity` / `tier_index`, checking `SafetyGuard` rare-item / confirmation lock (unless `/muse trust` or valid `confirmation_id` is supplied), consuming real rarity materials/sigils/XP levels via Apotheosis server logic, and returning before/after rarity and affixes.

### 2.3 Autonomy Policy & `OpportunitySnapshot` Loop (`partner` Mode)
- **Common Config (`[autonomy]` in `AureliaConfig`):**
  - `idleSnapshotSeconds` (default `90`, range `10..1800`) — continuous idle seconds required before emitting an `OpportunitySnapshot` in `partner` mode.
  - `snapshotCooldownSeconds` (default `120`, range `15..3600`) — minimum cooldown between automatic `OpportunitySnapshot` emissions.
  - `maxOpportunities` (default `10`, range `3..25`) — cap on items included in a single compact snapshot to protect Muse token budgets.
- **`OpportunityPolicy` (pure Java):**
  - Classifies each candidate opportunity into:
    - `impact`: `personal_low_impact` (equipping better personal loot, eating new Spice of Life food, claiming completed personal quest rewards, organizing/upgrading personal backpack with surplus items, spending own Corail Tombstone perk points, crafting torches/food from surplus) vs `base_expensive` (consuming rare items from `AureliaConfig.SAFETY_RARE_ITEMS`, Apotheosis high-rarity reforging using base materials, structural/expensive upgrades).
    - `action_policy`: `execute_and_report` (for `personal_low_impact`, or for `base_expensive` when `/muse trust` is active) vs `propose_in_chat` (for `base_expensive` when `/muse trust` is off).
- **`AutonomyIdleTracker` (pure Java):**
  - Tracks continuous idle ticks while companion is online, `!worldPaused`, `autonomyMode == PARTNER`, no active `ActionRunner` task, `!combat.active()`, and `!survival.inEmergency()`.
  - Resets idle counter on any action start/completion, player chat, combat/reflex activation, or mutating API call.
  - Triggers snapshot generation once `idleTicks >= idleSnapshotSeconds * 20` and `cooldownTicks == 0`.
- **`OpportunitySnapshotBuilder`:**
  - Builds a compact, bounded JSON snapshot (`generated_at_tick`, `autonomy_mode`, `trusted_mode`, `idle_seconds`, `opportunities: [...]`, `summary_counts`) from live providers/adapters (all optional calls exception-isolated):
    1. **Open quests & unclaimed rewards:** via `AdapterRegistry.summarizeOpenQuests(...)` (`FtbQuestsAdapter`) — surfaces unclaimed rewards (`personal_low_impact`) and up to 3 actionable open quests in the current chapter.
    2. **Backpack & inventory bottlenecks:** checks backpack fill ratio (via `UnifiedStorageService.summarizeBackpacks`) and main inventory fill ratio (e.g., `>= 85%` full -> flags bottleneck and notes if upgrade materials are available in storage).
    3. **Gear upgrades:** compares equipped armor/weapon scores (`GearEvaluator` + optional `GearMetadataProvider` Apotheosis rarity) against inventory and `base_chest_map` items; surfaces strict upgrades (marking `personal_low_impact` if already in inventory/backpack, or checking rare-item policy if pulling from base storage).
    4. **Unspent personal perks:** queries `GraveAdapter` (via `AdapterRegistry.callAdapter("tombstone", "list_perks", ...)`) for unspent Knowledge of Death perk points (`personal_low_impact`).
    5. **Consumables & food variety:** flags low food count (`< 8`), low torch count (`< 8`), low tool/armor durability (`< 15%`), or uneaten food items carried when `preferNewFoods` is active (`personal_low_impact`).
    6. **Base & safety alerts:** unrecovered death locations/graves (`WorldMemoryStore` / `GraveAdapter` / `CorpseAdapter`), pending safety confirmations (`ConfirmationManager`).
- **`GET /events/wait` & `BridgeState` Integration:**
  - When `AutonomyIdleTracker` triggers in `partner` mode, `CompanionSessionManager` builds the snapshot, caches it in `BridgeState.setLatestOpportunitySnapshot(...)`, and publishes an `opportunity_snapshot` event to `EventQueue` (immediately waking any waiting `GET /events/wait` call).
  - `BrainBridgeServer.handleEventsWait` includes `"opportunity_snapshot"` on the response JSON whenever `state.autonomyMode() == PARTNER`, companion is online, and an unconsumed or current idle snapshot is available (otherwise `null`), plus supports optional query param `include_snapshot=true` for on-demand inspection when idle.
  - Also add `/muse autonomy snapshot` (operator command in `MuseCommands`) to print/trigger a diagnostic summary of the current `OpportunitySnapshot` in chat for easy testing.

### 2.4 BrainBridge REST Endpoints & OpenAPI Contract
- Add to `BrainBridgeServer`, `BridgeState`, `AureliaMod.MinecraftWorldOperations`, and `aurelia-openapi.yaml`:
  - `GET /quests/chapters`
  - `GET /quests/progress`
  - `POST /quests/claim`
  - Update `GET /events/wait` response schema with `opportunity_snapshot` (`OpportunitySnapshot` schema) and `include_snapshot` query param.
  - Document `ftbquests` and `apotheosis` RPC actions under `POST /adapters/call` descriptions/examples.

## 3. Out of Scope

- Sandboxed Lua/Cobalt skill runtime (`/skills/*`), static validation, and diagnostic step-trace (Phase 4)
- Blueprint & Schematics building engine (`.nbt`/`.litematic`/`.schem`), BOM, palette remapping, checkpoints, and 3D Ghost Preview (Phase 4)
- Wave 2 mega-mod adapters (`StorageNetworkAdapter`, `MekanismAdapter`, `IronsSpellsAdapter`, `ArsNouveauAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`, `JetpackAdapter`) and `capture_player_view()` (Phase 5)
- Unilateral autonomous execution of `base_expensive` builds/crafts inside Java (the 2-layer architecture keeps strategic decisions in Muse Cloud App using the policy-tagged `OpportunitySnapshot`)

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/adapter/ftb/FtbQuestsAdapter.java` | create | `ModList`-guarded FTB Quests adapter implementing `QuestAccessProvider` and RPC |
| `src/main/java/dev/aurelia/adapter/apotheosis/ApotheosisAdapter.java` | create | `ModList`-guarded Apotheosis adapter (World Tier sync, affixes/gems, Reforging Table, `GearMetadataProvider`) |
| `src/main/java/dev/aurelia/autonomy/OpportunityItem.java` | create | Pure-Java immutable opportunity record and snapshot DTO |
| `src/main/java/dev/aurelia/autonomy/OpportunityPolicy.java` | create | Pure-Java decision-rule classifier (`personal_low_impact` vs `base_expensive`, `/muse trust` promotion) |
| `src/main/java/dev/aurelia/autonomy/AutonomyIdleTracker.java` | create | Pure-Java 20 TPS idle/cooldown state machine for `partner`-mode snapshot emission |
| `src/main/java/dev/aurelia/autonomy/OpportunitySnapshotBuilder.java` | create | Aggregates quests, backpack/gear bottlenecks, perks, consumables, and base alerts into a bounded snapshot |
| `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` | edit | Add `QuestAccessProvider` and `GearMetadataProvider` optional capability sub-interfaces |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register `ftbquests` and `apotheosis` reflectively; add exception-isolated quest and gear-metadata helpers |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `idleSnapshotSeconds`, `snapshotCooldownSeconds`, and `maxOpportunities` under `[autonomy]` |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse autonomy snapshot` diagnostic subcommand and idle/snapshot status info |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Store latest `OpportunitySnapshot` state, add quest request DTOs and `WorldOperations` callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add `/quests/chapters`, `/quests/progress`, `/quests/claim`, and `opportunity_snapshot` on `GET /events/wait` |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Wire `AutonomyIdleTracker`, `OpportunitySnapshotBuilder`, quest handlers, and idle reset hooks |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Pass new `[autonomy]` config suppliers and wire quest/snapshot `WorldOperations` callbacks |
| `build.gradle` | edit | Add optional `compileOnly` dependencies for FTB Quests and Apotheosis (1.21.1 NeoForge) |
| `src/main/templates/META-INF/neoforge.mods.toml` | edit | Declare `ftbquests` and `apotheosis` as `optional` dependencies |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document `/quests/chapters`, `/quests/progress`, `/quests/claim`, and `OpportunitySnapshot` on `/events/wait` |
| `src/test/java/dev/aurelia/autonomy/AutonomyIdleAndPolicyTest.java` | create | Unit tests for idle/cooldown timing, mode gating (`off`/`assist`/`partner`), and policy classification |
| `src/test/java/dev/aurelia/adapter/AdapterCallDispatchTest.java` | edit | Add coverage for `ftbquests` / `apotheosis` mod-gating and quest/gear-metadata helper isolation |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add offline HTTP tests for `/quests/*` validation/routing and `/events/wait` `opportunity_snapshot` inclusion |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none** (implements the locked Phase 3 Wave 1 adapters `FtbQuestsAdapter`, `ApotheosisAdapter`, and `partner`-mode `OpportunitySnapshot` from `_shared/decisions.md`, `_shared/subsystems-core.md`, and `_shared/adapters.md`).
- API contract impact: implements the three already-contracted quest endpoints (`GET /quests/chapters`, `GET /quests/progress`, `POST /quests/claim`) and the contracted `opportunity_snapshot` payload on `GET /events/wait` from `_shared/api-contract.md`; documents concrete schemas in `aurelia-openapi.yaml`.
- Mod dependencies: `ftbquests` and `apotheosis` (plus compile-only transitives) remain strictly `compileOnly` and `ModList.get().isLoaded(...)`-guarded, preserving 100% vanilla compatibility.

## 6. Verification Plan (for `02_deliver`)

1. **Offline unit tests & build:** `./gradlew.bat test build` — verify all existing and new test suites (`AutonomyIdleAndPolicyTest`, `AdapterCallDispatchTest`, `BrainBridgeServerTest`) pass with 0 failures and 0 client-only imports in server-safe packages.
2. **Vanilla dedicated server verification (0 extra mods):**
   - Boot `./gradlew.bat runServer` with 0 optional mods; verify 0 errors and `GET /adapters/list` reports `ftbquests` and `apotheosis` with `mod_loaded: false, active: false, error: null`.
   - Call `GET /quests/chapters` (`available: false`), `GET /quests/progress` (`available: false`), `POST /quests/claim` (`available: false`), and `POST /adapters/call` for `apotheosis` (`adapter_inactive`).
   - Join Muse in `partner` mode with low-durability/upgradeable gear in inventory and short `idleSnapshotSeconds`; verify `GET /events/wait` wakes with an `opportunity_snapshot` event and populated `opportunity_snapshot` payload containing policy-classified items (`personal_low_impact` vs `base_expensive`), and verify switching to `assist`/`off` suppresses automatic snapshots.
   - Verify `/muse trust on` flips `base_expensive` items' `action_policy` from `propose_in_chat` to `execute_and_report`.
3. **Modded dedicated server verification (FTB Quests + Apotheosis):**
   - Temporarily install NeoForge 1.21.1 `ftb-library`, `ftb-teams`, `ftb-quests`, `architectury`, `placebo`, `apothic_attributes`, `apothic_enchanting`/`apothic_spawners` (as required), and `apotheosis` jars into `run/mods/` (plus a minimal test quest chapter or default quest file) and boot `runServer`.
   - Verify `GET /adapters/list` reports `ftbteams`, `ftbquests`, and `apotheosis` as `active: true, error: null`.
   - Verify `GET /quests/chapters`, `GET /quests/progress`, and `POST /quests/claim` (completing a simple item/checkmark quest task and claiming its reward into Muse's inventory).
   - Verify `ApotheosisAdapter`: `get_world_tier`, `sync_world_tier` (syncing companion tier to host/requested tier), `inspect_item` / `inspect_equipped` on an affixed/socketed item, and `inspect_reforging_table` + `reforge_item` on a placed Reforging Table (including `SafetyGuard` confirmation enforcement when `/muse trust` is off).
   - Verify `OpportunitySnapshot` surfaces open FTB Quests and Apotheosis gear upgrades in `partner` mode.
   - Remove temporary jars/test quest files from `run/mods/` and restore `run/server.properties` after verification.
4. **Workspace integrity:** `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py`, plus update impacted `map/` cards before closing.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

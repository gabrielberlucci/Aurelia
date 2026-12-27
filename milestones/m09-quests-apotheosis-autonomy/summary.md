# Delivery Summary - m09-quests-apotheosis-autonomy

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **`FtbQuestsAdapter` (`compileOnly`, `ModList`-guarded):** Registered reflectively under `ftbquests` via `AdapterRegistry` with `MuseModAdapter.QuestAccessProvider`. Powers `GET /quests/chapters`, `GET /quests/progress`, `POST /quests/claim`, `POST /adapters/call` (`list_chapters`, `get_progress`, `claim_reward`), and compact open-quest/unclaimed-reward summaries for `OpportunitySnapshot`, using server-safe `Quest.getRawSubtitle()` / `Quest.getRawDescription()` and emitting `quest_reward_claimed` events. Degrades cleanly to `available: false, reason: "ftbquests_not_loaded"` when absent.
- **`ApotheosisAdapter` (`compileOnly`, `ModList`-guarded):** Registered reflectively under `apotheosis` via `AdapterRegistry` with `MuseModAdapter.GearMetadataProvider` and `ProviderAware` (`SafetyGuard` binding). Auto-syncs Muse's Apotheosis `WorldTier` with the host player on join/login and exposes RPC actions `get_world_tier`, `sync_world_tier`, `inspect_item`, `inspect_equipped`, `inspect_reforging_table`, and `reforge_item` (consuming real rarity materials, `apotheosis:sigil_of_rebirth`, and XP levels while enforcing `SafetyGuard` confirmation on rare/epic/mythic/ancient reforging when `/muse trust` is off).
- **Partner-mode Autonomy Loop (`dev.aurelia.autonomy.*`):** Implemented pure-Java `OpportunityItem`, `OpportunityPolicy`, `AutonomyIdleTracker`, and server-thread `OpportunitySnapshotBuilder` covering safety confirmations, unrecovered deaths/graves, open/unclaimed FTB Quests, inventory/backpack bottlenecks, gear upgrades (with optional Apotheosis rarity/affix metadata), unspent Corail Tombstone perks, and low food/torches/durability. Integrated into `CompanionSessionManager` (`onServerTick` + idle resets), `BridgeState` (live `/muse trust` policy re-application and clearing when leaving `partner` mode), `GET /events/wait` (`opportunity_snapshot` payload, wake-up event, and `include_snapshot=true`), `[autonomy]` config keys, and `/muse autonomy snapshot`.
- **Null-safe RPC wire handling:** Updated `AdapterRegistry.CallResult` to use `Collections.unmodifiableMap(new LinkedHashMap<>(data))` instead of `Map.copyOf(data)` so explicit `null` values in adapter responses never throw `NullPointerException`.
- **OpenAPI & Map updates:** Updated `aurelia-openapi.yaml` (`0.6.0`) with `/quests/*`, `OpportunitySnapshot` / `OpportunityItem` schemas, `include_snapshot`, and `ftbquests`/`apotheosis` adapter RPC notes. Updated impacted cards under `map/`.

## Files Created or Changed

- `src/main/java/dev/aurelia/adapter/ftb/FtbQuestsAdapter.java` — created (`ModList`-guarded FTB Quests adapter + `QuestAccessProvider`)
- `src/main/java/dev/aurelia/adapter/apotheosis/ApotheosisAdapter.java` — created (`ModList`-guarded Apotheosis adapter + `GearMetadataProvider` + Reforging Table RPC)
- `src/main/java/dev/aurelia/autonomy/OpportunityItem.java` — created (immutable opportunity & snapshot DTOs)
- `src/main/java/dev/aurelia/autonomy/OpportunityPolicy.java` — created (pure-Java `personal_low_impact` vs `base_expensive` classifier & live trust promotion)
- `src/main/java/dev/aurelia/autonomy/AutonomyIdleTracker.java` — created (pure-Java 20 TPS idle/cooldown tracker)
- `src/main/java/dev/aurelia/autonomy/OpportunitySnapshotBuilder.java` — created (bounded snapshot aggregator with full error isolation)
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — edited (added `QuestAccessProvider`, `GearMetadataProvider`, DTO records)
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — edited (registered `ftbquests` and `apotheosis` reflectively, added quest/gear helpers, null-safe `CallResult`, offline test helpers)
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — edited (added `idleSnapshotSeconds`, `snapshotCooldownSeconds`, `maxOpportunities`)
- `src/main/java/dev/aurelia/command/MuseCommands.java` — edited (added `/muse autonomy snapshot`)
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — edited (cached snapshot state, live trust policy update, `QuestClaimRequest`, `WorldOperations` callbacks)
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — edited (added `/quests/chapters`, `/quests/progress`, `/quests/claim`, and `opportunity_snapshot` / `include_snapshot` on `GET /events/wait`)
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — edited (wired idle tracker, snapshot builder, quest methods, event emission, idle reset hooks)
- `src/main/java/dev/aurelia/AureliaMod.java` — edited (passed new `[autonomy]` config suppliers and wired new `WorldOperations` callbacks)
- `build.gradle` — edited (added `compileOnly` dependencies for FTB Quests, Placebo, Apothic Attributes, and Apotheosis)
- `src/main/templates/META-INF/neoforge.mods.toml` — edited (declared `ftbquests` and `apotheosis` as `optional`)
- `src/main/resources/openapi/aurelia-openapi.yaml` — edited (bumped to `0.6.0`, documented `/quests/*`, `OpportunitySnapshot`, and RPC actions)
- `src/test/java/dev/aurelia/autonomy/AutonomyIdleAndPolicyTest.java` — created (idle/cooldown timing, mode gating, policy classification, live trust promotion)
- `src/test/java/dev/aurelia/adapter/AdapterCallDispatchTest.java` — edited (added `ftbquests`/`apotheosis` degradation and null-safe `CallResult` tests)
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — edited (added `/quests/*` validation/routing and `/events/wait` snapshot tests)
- `map/objects/providers-adapters/adapter-registry.md`, `map/objects/providers-adapters/ftb-adapters.md`, `map/objects/core/brain-bridge-server.md`, `map/objects/core/bridge-state-and-events.md`, `map/objects/core/config-and-commands.md`, `map/effects/CONTEXT.md` — updated live codebase map cards

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - `./gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL` (101+ unit tests, `0` failures, `0` client-only imports in server-safe core).
  - Live vanilla dedicated server: `0` Aurelia errors; `ftbquests` and `apotheosis` skipped cleanly (`active_count=0`, `total_count=10`); `/quests/*` returned `available: false`; `OpportunitySnapshot` woke `/events/wait` in `partner` mode, flipped `base_expensive` from `propose_in_chat` to `execute_and_report` under `/muse trust on`, and returned `null` in `assist`/`off`.
  - Live modded dedicated server (FTB Library/Teams/Quests + Architectury + Placebo/Apothic Attributes/Apothic Enchanting/Apothic Spawners/Patchouli/Apotheosis): `0` Aurelia errors; `ftbteams`, `ftbquests`, and `apotheosis` all `active: true`; `/quests/chapters`, `/quests/progress`, and `/quests/claim` (delivered 3 emeralds) passed; `ApotheosisAdapter` World Tier sync, `inspect_reforging_table`, `reforge_item` (real material/sigil/XP consumption + `SafetyGuard` `confirmation_required` vs trust), `inspect_item`, and `OpportunitySnapshot` with real quests & rare affixed weapon all passed.
  - All temporary jars/config files cleaned from `run/mods/` and `run/config/`, and `run/server.properties` + `run/config/aurelia-common.toml` restored.

## Deviations & Follow-Ups

- Deviations from `spec.md`: Fixed two real runtime defects discovered during live modded testing (`Map.copyOf` rejecting `null` in `AdapterRegistry.CallResult` and FTB Quests' client-stripped `Quest.getSubtitle()` / `Quest.getDescription()` replaced by server-safe `getRawSubtitle()` / `getRawDescription()`).
- Follow-ups for next milestones:
  - Live co-op host+companion World Tier auto-sync with a real player client connected alongside Muse can be smoke-tested during Phase 3/4 playtesting (no real player client was logged in during headless dedicated-server verification; `sync_world_tier` explicit tier switching was verified live).
  - Phase 3 is ready to close upon owner sign-off of `m09-quests-apotheosis-autonomy`. Next phase: Phase 4 (Lua/Cobalt skill runtime, Blueprint/Schematics engine, 3D Ghost Preview).

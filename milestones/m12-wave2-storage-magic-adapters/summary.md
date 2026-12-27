# Delivery Summary - m12-wave2-storage-magic-adapters

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Core wiring & configuration:**
  - Extended `MuseModAdapter.ProviderContext` with `SpellRegistry`, `storageNetworkScanRadius`, and `combatSpellMinManaRatio`, wired from `CompanionSessionManager.providerContext()` and `AureliaMod.onServerStarted()`.
  - Added `[adapters]` config keys (`storageNetworkScanRadius`, default `24`, clamped `4..64`; `combatSpellMinManaRatio`, default `0.20`, clamped `0.0..1.0`) to `AureliaConfig`.
  - Added `SpellRegistry.manaRatios(...)` with per-provider `Throwable` isolation and exposed `mana_by_provider` in `POST /action/cast_spell` (`mode: "list"`).
  - Extended pure-Java `WorldMemoryStore` with backwards-compatible `storage_terminals` persistence (capped at `64` entries, deduplicated by `(networkType, dimension, x, y, z)`, distance-sorted lookup) and added `storage_terminals` to `BrainBridgeServer` `VALID_MEMORY_SECTIONS`.
- **Pure-Java support modules (zero Minecraft/NeoForge/SLF4J imports):**
  - `StorageNetworkSupport`: anchor deduplication/ranking (wireless first, then nearest distance), `filterAndSortItems`, `StorageMatch` conversion (`tier = "network"`), RPC parameter parsing, and standardized response builders.
  - `MagicAdapterSupport`: spell category classifier (`heal`, `buff`, `aoe`, `ranged`, `melee`, `utility`), deterministic 4-tier 20 TPS `selectCombatSpell(...)` scoring policy (emergency heal, buff, AoE, distance-matched ranged/melee with undead/holy affinity tie-breaking), and Ars Nouveau `validateGlyphRecipe(...)`.
- **Six `ModList`-guarded Wave 2 adapters registered in `AdapterRegistry.registerBuiltins()`:**
  - Storage networks (`StorageProvider` at `Tier.NETWORK`, isolated reflective bridges / `Capabilities.ItemHandler`, `SafetyGuard` enforced on block interaction and rare-item extraction, discovered anchors persisted in `WorldMemoryStore`): `Ae2StorageAdapter` (`ae2`, priority `90`), `RefinedStorageAdapter` (`refinedstorage`, priority `80`), `TomsStorageAdapter` (`toms_storage`, priority `70`), `IntegratedDynamicsStorageAdapter` (`integrateddynamics`, priority `60`).
  - Magic (`SpellProvider`, isolated reflective bridges, combat selection routed through `MagicAdapterSupport`): `IronsSpellsAdapter` (`irons_spellbooks`, priority `80`), `ArsNouveauAdapter` (`ars_nouveau`, priority `70`).
- **OpenAPI `0.9.0`, unit tests, and system map:**
  - Bumped `src/main/resources/openapi/aurelia-openapi.yaml` to `0.9.0`, documenting all 6 Wave 2 adapters, `mana_by_provider`, and `storage_terminals`.
  - Added `StorageNetworkSupportTest` and `MagicAdapterSupportTest`, and extended `WorldMemoryStoreTest`, `AdapterRegistryTest`, and `BrainBridgeServerTest`.
  - Created `map/objects/providers-adapters/wave2-storage-and-magic.md` and updated `adapter-registry.md`, `category-providers.md`, and `map/effects/CONTEXT.md`.

## Files Created or Changed

- `build.gradle` — added strictly `compileOnly` Modrinth NeoForge 1.21.1 coordinates for all 6 Wave 2 mods
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[adapters]` section and resolvers
- `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` — extended `ProviderContext`
- `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` — registered the 6 Wave 2 adapters in `registerBuiltins()`
- `src/main/java/dev/aurelia/provider/SpellRegistry.java` — added exception-isolated `manaRatios(...)`
- `src/main/java/dev/aurelia/player/CompanionSessionManager.java` — wired `spellRegistry` and `[adapters]` suppliers; added `mana_by_provider`
- `src/main/java/dev/aurelia/AureliaMod.java` — passed new config suppliers to `CompanionSessionManager`
- `src/main/java/dev/aurelia/memory/WorldMemoryStore.java` — added backwards-compatible `storage_terminals` CRUD and lookup
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added `storage_terminals` to `VALID_MEMORY_SECTIONS`
- `src/main/java/dev/aurelia/adapter/storage/StorageNetworkSupport.java` — new pure-Java storage network helpers
- `src/main/java/dev/aurelia/adapter/storage/Ae2StorageAdapter.java` — new AE2 adapter
- `src/main/java/dev/aurelia/adapter/storage/RefinedStorageAdapter.java` — new Refined Storage 2 adapter
- `src/main/java/dev/aurelia/adapter/storage/TomsStorageAdapter.java` — new Tom's Simple Storage adapter
- `src/main/java/dev/aurelia/adapter/storage/IntegratedDynamicsStorageAdapter.java` — new Integrated Dynamics adapter
- `src/main/java/dev/aurelia/adapter/magic/MagicAdapterSupport.java` — new pure-Java magic helpers
- `src/main/java/dev/aurelia/adapter/magic/IronsSpellsAdapter.java` — new Iron's Spells 'n Spellbooks adapter
- `src/main/java/dev/aurelia/adapter/magic/ArsNouveauAdapter.java` — new Ars Nouveau adapter
- `src/main/resources/openapi/aurelia-openapi.yaml` — bumped to `0.9.0` with Wave 2 contract updates
- `src/test/java/dev/aurelia/adapter/storage/StorageNetworkSupportTest.java` — new unit tests
- `src/test/java/dev/aurelia/adapter/magic/MagicAdapterSupportTest.java` — new unit tests
- `src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java` — added `storage_terminals` tests
- `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` — added Wave 2 mod-gating tests
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — updated OpenAPI check to `0.9.0`
- `map/objects/providers-adapters/wave2-storage-and-magic.md` — new system-map card
- `map/objects/providers-adapters/adapter-registry.md` — updated built-in adapter inventory
- `map/objects/providers-adapters/category-providers.md` — updated provider bindings
- `map/effects/CONTEXT.md` — added Wave 2 change-impact entry

## Verification Results

- `check.md` verdict: `pass`
- Key outputs / measurements:
  - Pure-Java & optional-mod import isolation: `0` violations
  - `./gradlew.bat test build --no-daemon`: `BUILD SUCCESSFUL in 24s`, `0` test failures
  - Live vanilla NeoForge 1.21.1 `runServer`: OpenAPI `0.9.0`, `16` total / `0` active adapters, all 6 Wave 2 adapters cleanly `mod_loaded: false, active: false, error: null`, `POST /adapters/call` -> `adapter_inactive`, `GET /storage/search` -> `ok: true`, `POST /action/cast_spell` (`mode: "list"`) -> `mana_by_provider: {}`, `GET /memory/world` -> `storage_terminals: []`, `0` Aurelia errors in `run/logs/latest.log`

## Deviations & Follow-Ups

- Deviations from `spec.md`: the 4 mod-specific adapters using proprietary third-party APIs (`ae2`, `refinedstorage`, `irons_spellbooks`, `ars_nouveau`) use isolated reflective bridges strictly inside each adapter class (as permitted by `spec.md` §2.5) so compilation never depends on unbundled transitive mod libraries (`CyclopsCore`, `GeckoLib`, `PlayerAnimator`, etc.). All 6 Modrinth NeoForge 1.21.1 coordinates are declared strictly as `compileOnly` in `build.gradle`.
- Follow-ups for next milestones:
  - Live end-to-end verification in a TNP Limitless 8 / modded test instance with the 6 target mods actually loaded (beyond vanilla `mod_loaded: false` smoke checks).
  - `m13-wave2-tech-endgame-adapters`: `SkillTreeProvider`, `JetpackAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter`.
  - `m14-player-vision-and-oss-polish`: `POST /vision/capture_player_view`, contributor docs, and OpenAPI `1.0.0`.

# Spec - m12-wave2-storage-magic-adapters

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] `MuseModAdapter.ProviderContext` carries `SpellRegistry`, and `CompanionSessionManager.providerContext()` passes the live `SpellRegistry` so magic adapters bind automatically on server start.
- [ ] `WorldMemoryStore` persists discovered storage network terminal anchors (`storage_terminals`, capped at `64`, backwards-compatible with existing `aurelia_world_memory.json` files) with CRUD and distance-sorted lookup helpers.
- [ ] Four `ModList`-guarded `StorageProvider` (`Tier.NETWORK`) adapters are registered in `AdapterRegistry.registerBuiltins()` under `dev.aurelia.adapter.storage.*`:
  - `ae2` (`Ae2StorageAdapter`, priority `90`) — Applied Energistics 2
  - `refinedstorage` (`RefinedStorageAdapter`, priority `80`) — Refined Storage (RS2 for 1.21.1)
  - `toms_storage` (`TomsStorageAdapter`, priority `70`) — Tom's Simple Storage
  - `integrateddynamics` (`IntegratedDynamicsStorageAdapter`, priority `60`) — Integrated Dynamics (and Integrated Terminals when present)
- [ ] Active storage network adapters plug seamlessly into `UnifiedStorageService` (`GET /storage/search`, crafting ingredient pull, and `BuildBlueprintAction` restock in canonical `inventory -> backpack -> network -> base_chest_map` order) while enforcing `SafetyGuard` (foreign FTB Chunks claims + rare-item lock) on extraction and insertion.
- [ ] Two `ModList`-guarded `SpellProvider` adapters are registered in `AdapterRegistry.registerBuiltins()` under `dev.aurelia.adapter.magic.*`:
  - `irons_spellbooks` (`IronsSpellsAdapter`, priority `80`) — Iron's Spells 'n Spellbooks
  - `ars_nouveau` (`ArsNouveauAdapter`, priority `70`) — Ars Nouveau
- [ ] Both magic adapters expose real mana, cooldowns, known/slotted spells, 20 TPS `selectCombatSpell(...)` integration with `CombatController`, authentic server-side `castSpell(...)` integration with `POST /action/cast_spell`, and structured `POST /adapters/call` RPCs (including spellbook slot switching, Iron's scroll inscription, and Ars Nouveau glyph listing + spell creation).
- [ ] Pure-Java logic (`StorageNetworkSupport`, `MagicAdapterSupport`, `WorldMemoryStore` terminal anchors) has zero Minecraft/NeoForge/SLF4J imports and is thoroughly verified by offline JUnit 5 unit tests.
- [ ] Vanilla / partial-modpack servers (where none or only a subset of the 6 target mods are installed) boot, pass `GET /adapters/list`, `GET /storage/search`, `POST /action/cast_spell`, and `POST /adapters/call` cleanly with zero `ClassNotFoundException` / `NoClassDefFoundError` and zero Aurelia log errors.

## 2. In Scope

### 2.1 Core Wiring & Spatial Memory

- **Extend `MuseModAdapter.ProviderContext`:** add `SpellRegistry spellRegistry` and wire it in `CompanionSessionManager.providerContext()`.
- **Extend `WorldMemoryStore`:** add `StorageTerminalEntry(String networkType, String dimension, int x, int y, int z, String blockId, String label, String updatedAt)` under optional JSON key `storage_terminals` (max `64` entries, deduplicated by `(networkType, dimension, x, y, z)`). Expose `upsertStorageTerminal(...)`, `removeStorageTerminal(...)`, `listStorageTerminals(@Nullable String networkType, @Nullable String dimension)`, and reflect counts in `GET /memory/world` (preserving full backwards compatibility with existing fields).
- **Config (`AureliaConfig`):** add `[adapters]` settings:
  - `storageNetworkScanRadius` (default `24`, clamped `4..64`) — loaded-chunk scan radius around companion and `base_center` when discovering network access blocks.
  - `combatSpellMinManaRatio` (default `0.20`, clamped `0.0..1.0`) — minimum mana ratio threshold for non-emergency autonomous combat spellcasting.
- **`POST /action/cast_spell` list enrichment:** when `action == "list"`, include `mana_by_provider` (`Map<String, Double>`) alongside existing `spells` and `providers` without breaking existing response fields.

### 2.2 Shared Pure-Java Support (`StorageNetworkSupport` & `MagicAdapterSupport`)

- **`StorageNetworkSupport` (`dev.aurelia.adapter.storage.StorageNetworkSupport`, pure Java):**
  - Immutable `NetworkAnchor` and `NetworkItemEntry` models.
  - Query matching (reusing `UnifiedStorageService.matchesQuery`), deterministic sorting (count desc, item ID asc), and match conversion to `StorageProvider.StorageMatch` (`tier = "network"`).
  - RPC parameter parsing (`query`, `item_id`, `count`, `x`/`y`/`z`, `dimension`, `limit`, `confirmation_id`) and standardized response builders for `list_terminals`, `search`, `extract`, `insert`, `stats`, and `register_terminal`.
- **`MagicAdapterSupport` (`dev.aurelia.adapter.magic.MagicAdapterSupport`, pure Java):**
  - Spell category classification (`heal`, `buff`, `aoe`, `ranged`, `melee`, `utility`) from tags/school/glyph IDs.
  - Deterministic 20 TPS `selectCombatSpell(List<SpellProvider.SpellInfo>, double manaRatio, double minManaRatio, SpellProvider.CombatSpellContext)` scoring policy:
    1. Emergency `heal` when `healthRatio <= 0.45` (ignores `minManaRatio` as long as spell is ready).
    2. `buff` when `healthRatio <= 0.65` and mana >= `minManaRatio`.
    3. `aoe` when `nearbyHostileCount >= 2` and `targetDistance <= 12.0` and mana >= `minManaRatio`.
    4. `ranged` / `melee` damage spell matching target distance when mana >= `minManaRatio` (with undead/holy affinity tie-breaking when `targetIsUndead` is true).
  - Ars Nouveau glyph recipe validator (`validateGlyphRecipe(List<String> glyphIds, Set<String> unlockedGlyphs, Map<String, GlyphMeta> catalog, int spellbookTier, int maxGlyphs)`): validates non-empty recipe, first glyph is a `form`, max glyph count (`<= 10`), every glyph is unlocked by companion, and every glyph tier `<= spellbookTier`.

### 2.3 Wave 2 Storage Network Adapters (`dev.aurelia.adapter.storage.*`)

Each adapter implements `MuseModAdapter`, `MuseModAdapter.ProviderAware`, and `StorageProvider` (`Tier.NETWORK`), registers itself in `context.storageService()` during `registerProviders`, and supports `POST /adapters/call` actions `list_terminals`, `search`, `extract`, `insert`, `stats`, and `register_terminal`. All block interactions verify `SafetyGuard.evaluateBlock(INTERACT, ...)` and all extractions verify `SafetyGuard.evaluateRareItem(...)`.

1. **`Ae2StorageAdapter` (`id = "ae2"`, `modId = "ae2"`, `priority = 90`):**
   - Discovers loaded AE2 grid hosts (`IActionHost` / `IGridNode`) near companion, near `base_center`, and at remembered `storage_terminals`, plus linked/powered AE2 wireless terminals carried in inventory or Curios (via `AdapterRegistry.listCurioSlots`).
   - Searches `MEStorage.getAvailableStacks()` (`AEItemKey`), extracts via `StorageHelper.poweredExtraction(...)` (`Actionable.MODULATE`), inserts via `StorageHelper.poweredInsert(...)`.
2. **`RefinedStorageAdapter` (`id = "refinedstorage"`, `modId = "refinedstorage"`, `priority = 80`):**
   - Discovers loaded RS2 network nodes (`NetworkNodeContainerProvider` / `StorageNetworkComponent`) near companion, near `base_center`, and at remembered `storage_terminals`, plus carried linked wireless grids.
   - Searches `ItemResource` entries from `StorageNetworkComponent`, extracts and inserts via RS2 `Action.EXECUTE` respecting grid energy.
3. **`TomsStorageAdapter` (`id = "toms_storage"`, `modId = "toms_storage"`, `priority = 70`):**
   - Discovers loaded Tom's Simple Storage terminals/connectors (`StorageTerminalBlockEntity`, `InventoryConnectorBlockEntity`) and carried Wireless Terminals (respecting wireless range).
   - Searches, extracts, and inserts via Tom's `IInventoryAccess` / `Capabilities.ItemHandler` view with deduplication across multi-block connectors.
4. **`IntegratedDynamicsStorageAdapter` (`id = "integrateddynamics"`, `modId = "integrateddynamics"`, `priority = 60`):**
   - Discovers loaded Integrated Dynamics `INetwork` / `IItemNetwork` block entities near companion, `base_center`, and remembered `storage_terminals` (also recognizing `integratedterminals` storage terminal parts when loaded).
   - Searches, extracts, and inserts through the `IItemNetwork` item channel (`IIngredientComponentStorage`).

### 2.4 Wave 2 Magic Adapters (`dev.aurelia.adapter.magic.*`)

Both adapters implement `MuseModAdapter`, `MuseModAdapter.ProviderAware`, and `SpellProvider`, register themselves in `context.spellRegistry()` during `registerProviders`, and route combat selection through `MagicAdapterSupport.selectCombatSpell(...)`.

1. **`IronsSpellsAdapter` (`id = "irons_spellbooks"`, `modId = "irons_spellbooks"`, `priority = 80`):**
   - Inspects equipped Spellbook (Curios `spellbook` slot via `AdapterRegistry.listCurioSlots`, falling back to mainhand/offhand/inventory) and carried scrolls/staves.
   - Reads live `MagicData` (current mana, max mana, spell cooldowns, casting state) and exposes `listSpells`, `manaRatio`, `selectCombatSpell`, and `castSpell` (aims toward target, checks mana/cooldown/cast state, executes authentic server-side cast).
   - `POST /adapters/call` actions: `status`, `list_spells`, `select_slot`, `inscribe_scroll`, `cast`.
2. **`ArsNouveauAdapter` (`id = "ars_nouveau"`, `modId = "ars_nouveau"`, `priority = 70`):**
   - Locates equipped/carried `SpellBook`, reads live mana via `CapabilityRegistry.getMana(player)` / `IManaCap` and unlocked glyphs via `IPlayerCap`.
   - Exposes `listSpells` (10 Spellbook slots with glyph IDs, names, categories, mana costs), `manaRatio`, `selectCombatSpell`, and `castSpell` (accepts `slot:<1-10>` or spell name, aims at target, casts via authentic `SpellResolver` / `SpellContext`).
   - `POST /adapters/call` actions: `status`, `list_glyphs`, `list_spells`, `select_slot`, `set_spell` (validates glyph recipe via `MagicAdapterSupport` and writes spell into Spellbook slot), `cast`.

### 2.5 Build Dependencies, OpenAPI & System Map

- **`build.gradle`:** add `compileOnly` dependencies (never bundled at runtime) for NeoForge 1.21.1 artifacts where available from official Maven/Modrinth repositories; for any mod whose 1.21.1 transitive graph conflicts with NeoForge Gradle resolution, use an isolated reflective bridge class strictly inside that adapter package so `./gradlew.bat test build` stays reproducible and fast.
- **OpenAPI (`aurelia-openapi.yaml`):** bump version to `0.9.0`, document `mana_by_provider` on `POST /action/cast_spell`, `storage_terminals` in `/memory/world`, and Wave 2 storage/magic RPC examples on `POST /adapters/call`.
- **Codebase map:** add/update cards in `map/objects/providers-adapters/` and `map/effects/CONTEXT.md`.

## 3. Out of Scope

- `SkillTreeProvider`, `JetpackAdapter`, `MekanismAdapter`, `RelicsAdapter`, `DraconicEvolutionAdapter` (`m13-wave2-tech-endgame-adapters`)
- `POST /vision/capture_player_view`, `README.md`, `CONTRIBUTING.md`, `LICENSE`, OpenAPI `1.0.0` (`m14-player-vision-and-oss-polish`)
- Submitting AE2/RS autocrafting CPU jobs (future enhancement)
- Client-side HUD mana bars or custom spell keybinds (server-side core handles casting autonomously)

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `build.gradle` | edit | Add strictly `compileOnly` repositories/artifacts for Wave 2 storage & magic mods (1.21.1 NeoForge) |
| `src/main/java/dev/aurelia/adapter/MuseModAdapter.java` | edit | Add `SpellRegistry` to `ProviderContext` |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register `ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`, `irons_spellbooks`, `ars_nouveau` in `registerBuiltins()` |
| `src/main/java/dev/aurelia/memory/WorldMemoryStore.java` | edit | Add backwards-compatible `storage_terminals` persistence & lookup helpers |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[adapters]` config (`storageNetworkScanRadius`, `combatSpellMinManaRatio`) |
| `src/main/java/dev/aurelia/player/CompanionSessionManager.java` | edit | Pass `spellRegistry` in `providerContext()`, expose `mana_by_provider` in `cast_spell` list mode, wire adapter config |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire new `[adapters]` config suppliers into `CompanionSessionManager` |
| `src/main/java/dev/aurelia/adapter/storage/StorageNetworkSupport.java` | create | Pure-Java anchor ranking, query filtering, and standardized network RPC helpers |
| `src/main/java/dev/aurelia/adapter/storage/Ae2StorageAdapter.java` | create | `ModList`-guarded AE2 `StorageProvider` (`Tier.NETWORK`) + RPC adapter |
| `src/main/java/dev/aurelia/adapter/storage/RefinedStorageAdapter.java` | create | `ModList`-guarded Refined Storage 2 `StorageProvider` (`Tier.NETWORK`) + RPC adapter |
| `src/main/java/dev/aurelia/adapter/storage/TomsStorageAdapter.java` | create | `ModList`-guarded Tom's Simple Storage `StorageProvider` (`Tier.NETWORK`) + RPC adapter |
| `src/main/java/dev/aurelia/adapter/storage/IntegratedDynamicsStorageAdapter.java` | create | `ModList`-guarded Integrated Dynamics `StorageProvider` (`Tier.NETWORK`) + RPC adapter |
| `src/main/java/dev/aurelia/adapter/magic/MagicAdapterSupport.java` | create | Pure-Java spell classifier, 20 TPS combat spell scorer, and Ars glyph recipe validator |
| `src/main/java/dev/aurelia/adapter/magic/IronsSpellsAdapter.java` | create | `ModList`-guarded Iron's Spells 'n Spellbooks `SpellProvider` + Spellbook RPC adapter |
| `src/main/java/dev/aurelia/adapter/magic/ArsNouveauAdapter.java` | create | `ModList`-guarded Ars Nouveau `SpellProvider` + Glyph/Spellbook RPC adapter |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Bump to `0.9.0`; document `mana_by_provider`, `storage_terminals`, and Wave 2 RPC actions |
| `src/test/java/dev/aurelia/adapter/storage/StorageNetworkSupportTest.java` | create | Offline JUnit 5 tests for anchor deduplication, query matching, sorting, and RPC parsing |
| `src/test/java/dev/aurelia/adapter/magic/MagicAdapterSupportTest.java` | create | Offline JUnit 5 tests for spell classification, combat spell scoring, and Ars glyph recipe validation |
| `src/test/java/dev/aurelia/memory/WorldMemoryStoreTest.java` | edit | Add persistence, cap, and backwards-compatibility tests for `storage_terminals` |
| `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` | edit | Verify Wave 2 storage & magic mod-gating, inactive RPC behavior, and exception isolation |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Verify OpenAPI `0.9.0` and `cast_spell` / `adapters/call` contract responses |
| `map/objects/providers-adapters/wave2-storage-and-magic.md` | create | System-map card for Wave 2 storage network & magic adapters |
| `map/objects/providers-adapters/adapter-registry.md` | edit | Update built-in adapter inventory |
| `map/objects/providers-adapters/category-providers.md` | edit | Update `StorageProvider` (`NETWORK`) & `SpellProvider` bindings |
| `map/effects/CONTEXT.md` | edit | Add change-impact entries for Wave 2 storage & magic adapters |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none**. Implements `StorageNetworkAdapter`, `IronsSpellsAdapter`, and `ArsNouveauAdapter` directly as specified in `_shared/adapters.md`, `_shared/subsystems-core.md`, and `_shared/roadmap.md`.
- Note on `StorageNetworkAdapter` modularity: following the established Wave 1 precedent (`BackpacksAdapter` + `TravelersBackpackAdapter`; `GraveAdapter` + `CorpseAdapter`), each storage network mod registers its own `ModList.get().isLoaded("<mod_id>")`-guarded adapter class under `dev.aurelia.adapter.storage.*` sharing `StorageNetworkSupport`, ensuring zero classloading leakage when only a subset of the 4 mods is installed.
- Additive-only REST/OpenAPI refinements (`0.8.0 -> 0.9.0`): optional `mana_by_provider` field on `POST /action/cast_spell` (`action="list"`) and optional `storage_terminals` array on `GET /memory/world`.

## 6. Verification Plan (for `02_deliver`)

1. Pure-Java isolation check: confirm `StorageNetworkSupport.java` and `MagicAdapterSupport.java` contain zero `net.minecraft.`, `net.neoforged.`, or `org.slf4j.` imports, and no non-adapter class imports optional mod packages.
2. Offline build & full JUnit 5 suite: `./gradlew.bat test build --no-daemon` (`0` failures, compiles cleanly with all 6 Wave 2 adapters included as optional `compileOnly` / isolated bridges).
3. Live NeoForge 1.21.1 dedicated server verification (`./gradlew.bat runServer --no-daemon` on vanilla NeoForge — zero optional mods installed):
   - Verify `GET /health` and `GET /openapi.yaml` report `0.9.0`.
   - Verify `GET /adapters/list` lists all 6 new Wave 2 adapters (`ae2`, `refinedstorage`, `toms_storage`, `integrateddynamics`, `irons_spellbooks`, `ars_nouveau`) with `mod_loaded: false`, `active: false`, `error: null`.
   - Verify `POST /adapters/call` for each returns structured `adapter_inactive` (`409` or `ok: false` per contract) without throwing.
   - Verify `GET /storage/search`, `POST /action/cast_spell` (`action: "list"` returns `mana_by_provider: {}`), and `GET /memory/world` (`storage_terminals: []`) succeed cleanly with `0` Aurelia errors in `run/logs/latest.log`.
4. Workspace index & link integrity:
   - `python -I _tools/index.py _shared milestones map/objects/providers-adapters`
   - `python -I _tools/links.py`

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

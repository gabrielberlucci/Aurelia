# Spec - m33-decorative-chiseling-adapters

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

Add three isolated, `ModList`-guarded optional decorative chiseling adapters (`chipped`, `rechiseled`, `chisel`) plus a shared pure-Java support module so Muse can inspect variants and convert blocks across **Chipped**, **Rechiseled**, **Rechiseled: Create**, **Rechipped**, and **Chisel** in 100% Survival mode via `POST /adapters/call` and Lua `host.adapter_call`:

- [ ] **`ChippedAdapter` (`adapter_id: "chipped"`, `mod_id: "chipped"`):**
  - Supports all 7 Chipped workbenches (`chipped:mason_table`, `chipped:botanist_workbench`, `chipped:carpenters_table`, `chipped:loom_table`, `chipped:glassblower`, `chipped:alchemy_bench`, `chipped:tinkering_table`) via live `ServerLevel#getRecipeManager()` lookup (no hardcoded variant lists).
  - `list_benches` lists the 7 bench types and scans nearby loaded Chipped benches within radius (default `16`, clamped `1..32`).
  - `list_variants` resolves all valid variants for a given `item_id` or `inventory_slot` (with optional `bench`, `query`, `limit`), reporting the required Chipped bench block ID.
  - `convert` (alias `craft`) converts `count` items in Muse's inventory into `target_item` strictly when:
    - A matching Chipped bench block is within survival reach (`<= 4.5` blocks, explicit `x, y, z` or auto-resolved nearest matching bench in reach); if the nearest matching bench is out of reach (`<= 16` blocks), returns structured `out_of_reach` with `nearest_bench` coordinates.
    - `SafetyGuard` permits `BlockOperation.INTERACT` on the bench and `evaluateRareItem` on the consumed source item.
    - Live Chipped recipe lookup confirms `source_item` and `target_item` belong to the exact same Chipped recipe/tag family for that bench (never allows arbitrary transmutation).
    - Consumes source items atomically and delivers split output stacks losslessly (dropping overflow at Muse's feet only if inventory fills mid-split).
- [ ] **`RechiseledAdapter` (`adapter_id: "rechiseled"`, `mod_id: "rechiseled"`) covering `rechiseled`, `rechiseledcreate`, and `rechipped`:**
  - Queries Rechiseled's live runtime chiseling recipe manager (`ChiselingRecipes` / `ChiselingRecipeManager`) so variants registered by **Rechiseled**, **Rechiseled: Create** (`rechiseledcreate`), **Rechipped** (`rechipped`), and any other Rechiseled datapack/addon work automatically with zero static hardcoding.
  - `status` reports loaded addons (`rechiseledcreate`, `rechipped`), loaded chiseling recipe count, detected `rechiseled:chisel` tool(s) in Muse's inventory/hands, and optional nearby `rechiseledcreate:mechanical_chisel` blocks.
  - `list_variants` resolves all valid regular and connecting (`connected_texture`) variants for an `item_id`, `inventory_slot`, or world block `(x, y, z)` (with optional `connecting`: `any | true | false`, `query`, `limit`).
  - `chisel_inventory` (alias `convert`) performs GUI-equivalent inventory conversion (no hitting/breaking blocks) using a carried `rechiseled:chisel` (mainhand, offhand, or inventory), verifying live recipe membership, `SafetyGuard` rare-item check, and durability if configured damageable. Works identically for vanilla/Rechiseled blocks, Create blocks (`rechiseledcreate`), and Chipped blocks (`rechipped`).
  - `chisel_block` chisels an already-placed block at `(x, y, z)` in-world (without breaking/hitting it) within survival reach (`<= 4.5` blocks) using a carried `rechiseled:chisel`, enforcing `SafetyGuard` (FTB Chunks claims + player-block protection), live recipe membership, and safe blockstate update.
  - `inspect_mechanical_chisel` (when `rechiseledcreate` is loaded) inspects a loaded `rechiseledcreate:mechanical_chisel` block at `(x, y, z)` (configured filter/target variant, item handler contents, and kinetic state when exposed).
- [ ] **`ChiselAdapter` (`adapter_id: "chisel"`, `mod_id: "chisel"`):**
  - Supports 1.21.1 NeoForge `chisel` distributions (Chisel Reborn / Chisel Modern, mod ID `chisel`) via an isolated runtime bridge that resolves carving groups from the mod's live carving/recipe registry and/or `chisel:*` item/block tag groups (no compile-time hard coupling to a single fork's private classes).
  - `status` reports detected chisel backend mode, carried `chisel:*` tools (slot, item ID, durability/unbreakable status), and discovered carving group count.
  - `list_variants` resolves all valid carving-group variants for an `item_id`, `inventory_slot`, or world block `(x, y, z)` (with optional `query`, `limit`).
  - `chisel_inventory` (alias `convert`) performs GUI-equivalent inventory conversion (never hitting/breaking blocks) using a carried `chisel:*` chisel tool (mainhand, offhand, or inventory), enforcing live same-group membership, `SafetyGuard` rare-item check, and chisel durability consumption/guard.
  - `chisel_block` converts an already-placed block at `(x, y, z)` in-world (without breaking/hitting it) within survival reach (`<= 4.5` blocks), enforcing `SafetyGuard` (claims + player-block protection), chisel ownership/durability, and live same-group membership.
- [ ] **Zero-dependency isolation, docs, and test parity:**
  - All 3 adapters are registered in `AdapterRegistry.registerBuiltins()` (21 -> 24 built-in adapters) strictly guarded by `ModList.get().isLoaded(...)` and reflective class loading so zero mod classes load when absent.
  - Offline pure-Java JUnit 5 suite covers `DecorativeChiselSupport` and updated `AdapterRegistryTest` (`24` built-in adapters).
  - OpenAPI (`src/main/resources/openapi/aurelia-openapi.yaml`), `_shared/adapters.md`, `_shared/api-contract.md`, `map/` cards, and `README.md` are updated in sync; `.\gradlew.bat test build` and `python -I _tools/links.py` pass cleanly.

## 2. In Scope

### A. Pure-Java Shared Module (`dev.aurelia.adapter.decorative.DecorativeChiselSupport`)

- Zero Minecraft runtime dependencies so full unit tests run offline under JUnit 5.
- **Chipped bench registry & normalization:**
  - Canonical map of all 7 benches: `mason_table`, `botanist_workbench`, `carpenters_table`, `loom_table`, `glassblower`, `alchemy_bench`, `tinkering_table` -> block IDs (`chipped:<bench>`) and recipe type IDs (`chipped:<bench>`).
  - Friendly alias normalization (e.g., `mason` -> `mason_table`, `carpenter` / `carpenters` -> `carpenters_table`, `botanist` -> `botanist_workbench`, `loom` -> `loom_table`, `glass` -> `glassblower`, `alchemy` -> `alchemy_bench`, `tinker` / `tinkering` -> `tinkering_table`, plus full `chipped:...` IDs).
- **Variant query & pagination:**
  - Case-insensitive substring/token filtering (`query`), `limit` clamping (`1..200`, default `50`), deterministic sorting, and `connecting` mode normalization (`any | true | false`) for Rechiseled variants.
- **Inventory conversion & durability math:**
  - Count clamping (`1..2304`, defaulting to requested count or available stack count when `count` is omitted).
  - Lossless stack splitting by `maxStackSize`.
  - Pure-Java durability guard (`canConsumeDurability(damage, maxDamage, damageable, requestedOps, allowBreak)`): computes safe convertible operations without breaking a damageable chisel unless explicitly allowed (`allow_break: true`), while treating unbreakable chisels (`!damageable` or `maxDamage <= 0`) as unlimited.
- **Consistent RPC response/error builders** across all 3 adapters (`list_variants`, `convert`/`chisel_inventory`, `chisel_block`, `out_of_reach`, `no_chisel_tool`, `variant_not_in_group`, `missing_source_item`, `chisel_durability_low`).

### B. `ChippedAdapter` (`dev.aurelia.adapter.decorative.ChippedAdapter`)

- Implements `MuseModAdapter` + `MuseModAdapter.ProviderAware` (binds `SafetyGuard`, `WorldMemoryStore`).
- **Recipe resolution (live `RecipeManager`):**
  - Queries `serverLevel.getRecipeManager().getRecipes()` for recipes whose `RecipeType` key is in the `chipped` namespace (matching the 7 bench recipe types).
  - Reads each recipe's variant set via safe typed/reflective access on `ChippedRecipe` (`tags()` / `getTags()` / `getResults(...)` / `HolderSet<Item>` expansion against `BuiltInRegistries.ITEM`), caching per server recipe-manager reload / lookup cheaply without mutating game state.
  - Because every Chipped recipe defines a tag/group of interchangeable variants for a specific bench, validates strictly that `source_item` and `target_item` appear in the **same** Chipped recipe group belonging to that bench.
- **RPC Actions (`POST /adapters/call`, `adapter_id: "chipped"`):**
  - `list_benches`: optional `radius` (default `16`, clamped `1..32`); returns supported bench definitions + nearby loaded bench positions sorted by distance.
  - `list_variants`: accepts `item_id` or `inventory_slot` (`0..35`), optional `bench`, optional `query`, optional `limit` (default `50`, max `200`). Returns matched `bench`, `bench_block_id`, `total_variants`, and paginated `variants` (`item_id`, `display_name`).
  - `convert` (alias `craft`): accepts `source_item` (or `inventory_slot`), `target_item`, optional `count` (default full available matching count up to 64 or explicit `1..2304`), optional `x`, `y`, `z`, `dimension` (if omitted, auto-selects the nearest matching Chipped bench within `4.5` blocks), optional `confirmation_id`.
    - Checks survival reach (`<= 4.5` blocks) and loaded chunk; if omitted coords have no bench in reach, scans within `16` blocks and includes `nearest_bench` in the `out_of_reach` / `station_not_found` response.
    - Checks `SafetyGuard.evaluateBlock(BlockOperation.INTERACT, ...)` on the bench and `SafetyGuard.evaluateRareItem(...)` on the source item.
    - Consumes exact source items across matching inventory slots (or the requested `inventory_slot`), inserts target stacks cleanly (overflow dropped at feet if inventory full), swings companion's arm, and returns structured counts + `bench` + `bench_pos`.

### C. `RechiseledAdapter` (`dev.aurelia.adapter.decorative.RechiseledAdapter`)

- Implements `MuseModAdapter` + `MuseModAdapter.ProviderAware` (binds `SafetyGuard`).
- **Live recipe discovery (covering `rechiseled`, `rechiseledcreate`, and `rechipped`):**
  - Isolates all Rechiseled API calls inside `RechiseledAdapter` (preferring `compileOnly` if cleanly resolvable without unbundled transitive jars, or strictly isolated reflective access to `com.supermartijn642.rechiseled.api.chiseling.ChiselingRecipeManager` / `ChiselingRecipes` + `ChiselingRecipe` + `ChiselingEntry`, matching the exact isolation pattern used for `JetpackAdapter`/`RelicsAdapter`/`DraconicEvolutionAdapter` when transitive core libs are required).
  - Reads `ChiselingRecipeManager.get(false)` (server-side manager) -> `getRecipe(ItemLike)` / `getAllRecipes()` and extracts each `ChiselingEntry`'s `regularItem` and `connectingItem` (preserving whether a variant has connected textures!).
  - Automatically detects `ModList.get().isLoaded("rechiseledcreate")` and `ModList.get().isLoaded("rechipped")` to report active addons in `status`.
- **Chisel tool verification:**
  - Checks mainhand, offhand, and companion inventory (`0..35`) for `rechiseled:chisel` (or any item whose class extends Rechiseled's `ChiselItem`).
  - Rejects conversion with `no_chisel_tool` if Muse does not carry a Rechiseled chisel (100% survival fidelity).
- **RPC Actions (`POST /adapters/call`, `adapter_id: "rechiseled"`):**
  - `status`: returns `addons_loaded` (`rechiseledcreate`, `rechipped`), `recipe_count`, `has_chisel`, `chisel_slot`, `chisel_item_id`, and optional nearby `mechanical_chisels` (when `rechiseledcreate` is loaded and `scan_radius` > 0).
  - `list_variants`: accepts `item_id` or `inventory_slot` or `(x, y, z, dimension?)`, plus optional `connecting` (`any | true | false`), `query`, `limit`. Returns the group's regular and connecting variants (`item_id`, `display_name`, `connecting`).
  - `chisel_inventory` (alias `convert`): accepts `source_item` (or `inventory_slot`), `target_item`, optional `count`, optional `connecting` preference (if target item ID itself isn't already explicitly regular/connecting), optional `allow_break` (default `false`), optional `confirmation_id`.
    - Validates chisel presence, durability guard, `SafetyGuard` rare-item check, and live `ChiselingRecipe` membership (source and target in the exact same recipe).
    - Converts in inventory cleanly with lossless stack splitting and optional durability damage if the chisel item is damageable.
  - `chisel_block`: accepts `x`, `y`, `z`, optional `dimension`, `target_item` (or `target_block`), optional `allow_break`, optional `confirmation_id`.
    - Enforces survival reach (`<= 4.5` blocks), loaded chunk, chisel presence, durability guard, `SafetyGuard` (`BlockOperation.PLACE` / player-block & FTB Chunks claim checks), and live `ChiselingRecipe` membership between the placed block's item and the target block's item.
    - Replaces the block state in-world cleanly (preserving matching properties like `AXIS`/`FACING` where present on the target block), swings hand, and notifies neighbors/clients (`level.setBlock(..., Block.UPDATE_ALL)`).
  - `inspect_mechanical_chisel`: when `rechiseledcreate` is loaded, inspects a loaded `rechiseledcreate:mechanical_chisel` at `(x, y, z)` (same dimension, within `64` blocks), reporting its item handler slots, configured target/filter item if readable, and kinetic state if exposed. Returns `addon_not_loaded` when `rechiseledcreate` is absent.

### D. `ChiselAdapter` (`dev.aurelia.adapter.decorative.ChiselAdapter`)

- Implements `MuseModAdapter` + `MuseModAdapter.ProviderAware` (binds `SafetyGuard`).
- **Multi-fork 1.21.1 `chisel` support (Chisel Reborn / Chisel Modern):**
  - Strictly isolated reflective + vanilla registry/tag bridge (no brittle hard dependency on a single fork's private classes, avoiding transitive deps like Cryonic Config / Architectury / CTM):
    1. Probes known 1.21.1 `chisel` carving registry/recipe classes (`com.leclowndu93150.chisel.*`, `com.matthewperiut.chisel.*`, `team.chisel.*`) and `RecipeManager` recipes under the `chisel` namespace.
    2. Resolves `chisel:*` carving item/block tags (`BuiltInRegistries.ITEM.getTags()` / `BuiltInRegistries.BLOCK.getTags()` where tag namespace is `chisel` and tag contains both source and target items) as a clean, authentic data-driven fallback (matching how Chisel Reborn 1.21.1 groups carving blocks via `chisel:` tags).
  - Detects carried chisel tools in mainhand, offhand, or inventory (`0..35`): any item in namespace `chisel` whose class name contains `Chisel` or item path contains `chisel` (e.g., `chisel:chisel`, `chisel:iron_chisel`, `chisel:diamond_chisel`, `chisel:hitech_chisel`, `chisel:ichisel`), preferring the highest-tier / unbreakable / highest-remaining-durability chisel.
- **RPC Actions (`POST /adapters/call`, `adapter_id: "chisel"`):**
  - `status`: returns `backend` (`registry | recipe | tag`), `group_count`, `has_chisel`, and carried chisel tool details (`slot`, `item_id`, `damage`, `max_damage`, `unbreakable`).
  - `list_variants`: accepts `item_id` or `inventory_slot` or `(x, y, z, dimension?)`, plus optional `query`, `limit`. Returns all carving-group variants (`item_id`, `display_name`, `group_id`).
  - `chisel_inventory` (alias `convert`): GUI-equivalent non-hitting inventory conversion. Accepts `source_item` (or `inventory_slot`), `target_item`, optional `count`, optional `allow_break` (default `false`), optional `confirmation_id`.
    - Validates chisel ownership, durability guard, `SafetyGuard` rare-item check, and live same-group membership.
    - Converts items atomically in inventory, applies authentic item damage (`hurtAndBreak` / durability increment respecting Unbreaking when damageable), and returns structured output + remaining durability.
  - `chisel_block`: non-breaking in-world conversion of a placed block at `(x, y, z)` within survival reach (`<= 4.5` blocks), enforcing `SafetyGuard` (claims + player-block protection), chisel ownership/durability, and live same-group membership, updating blockstate cleanly without hitting/breaking the block.

### E. Registry, OpenAPI & Documentation Wiring

- Register `chipped`, `rechiseled`, and `chisel` in `AdapterRegistry.registerBuiltins()` (bringing built-in adapters from `21` to `24`).
- Document all 3 adapters and their RPC actions in `src/main/resources/openapi/aurelia-openapi.yaml` (`/adapters/call` description), `_shared/adapters.md`, `_shared/api-contract.md`, `map/objects/providers-adapters/` (new card or updated adapter index), `map/processes/adapter-discovery-and-rpc.md`, and `README.md`.

## 3. Out of Scope

- Adding new top-level HTTP endpoints (all three adapters execute through existing `GET /adapters/list`, `POST /adapters/call`, and Lua `host.adapter_call`).
- Modifying `ContainerInspector` to keep arbitrary stateless modded menus open across calls or adding an item-opened menu session API.
- Vanilla Stonecutter support in `POST /action/craft`.
- Building or configuring Create rotational power networks for `rechiseledcreate:mechanical_chisel`.
- Adding `compileOnly` dependencies that pull broken/unbundled transitive libraries into the Gradle build (preferring strictly isolated reflection whenever transitive dependencies would destabilize offline/CI builds, matching `JetpackAdapter`/`RelicsAdapter`/`DraconicEvolutionAdapter`).

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/adapter/decorative/DecorativeChiselSupport.java` | create | Pure-Java bench aliases, variant filtering/pagination, stack-splitting, durability guard, and unified RPC response builders |
| `src/main/java/dev/aurelia/adapter/decorative/ChippedAdapter.java` | create | `ModList`-guarded `chipped` adapter supporting all 7 Chipped workbenches (`list_benches`, `list_variants`, `convert`/`craft`) |
| `src/main/java/dev/aurelia/adapter/decorative/RechiseledAdapter.java` | create | `ModList`-guarded `rechiseled` adapter covering `rechiseled`, `rechiseledcreate`, and `rechipped` (`status`, `list_variants`, `chisel_inventory`/`convert`, `chisel_block`, `inspect_mechanical_chisel`) |
| `src/main/java/dev/aurelia/adapter/decorative/ChiselAdapter.java` | create | `ModList`-guarded `chisel` adapter for Chisel Reborn / Chisel Modern (`status`, `list_variants`, `chisel_inventory`/`convert`, `chisel_block`) |
| `src/main/java/dev/aurelia/adapter/AdapterRegistry.java` | edit | Register `chipped`, `rechiseled`, and `chisel` in `registerBuiltins()` (24 total built-in adapters) |
| `src/test/java/dev/aurelia/adapter/decorative/DecorativeChiselSupportTest.java` | create | Offline JUnit 5 unit tests for bench normalization, variant search/pagination, connecting filter, stack splitting, and durability guard |
| `src/test/java/dev/aurelia/adapter/AdapterRegistryTest.java` | edit | Update built-in adapter count (`21` -> `24`) and assert `chipped`, `rechiseled`, and `chisel` register cleanly as inactive when absent |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document `chipped`, `rechiseled`, and `chisel` RPC actions under `/adapters/call` |
| `_shared/adapters.md` | edit | Add Wave 3 / Decorative Chiseling adapters section documenting `ChippedAdapter`, `RechiseledAdapter`, and `ChiselAdapter` |
| `_shared/api-contract.md` | edit | Mention decorative chiseling adapters under `POST /adapters/call` |
| `map/objects/providers-adapters/decorative-chiseling-adapters.md` | create | Codebase map card for the 3 decorative adapters and `DecorativeChiselSupport` |
| `map/processes/adapter-discovery-and-rpc.md` | edit | Update built-in adapter count (`21` -> `24`) and list the decorative adapters |
| `README.md` | edit | Update adapter count and list Chipped / Rechiseled (+ Create, Rechipped) / Chisel support |

## 5. Architecture / Contract Impact

- **Locked decisions affected:** None. Follows the locked `MuseModAdapter` + `ModList.get().isLoaded(...)` + `POST /adapters/call` architecture in [_shared/decisions.md](../../_shared/decisions.md) and [_shared/adapters.md](../../_shared/adapters.md), preserving 100% Survival rules (reach `<= 4.5`, tool/bench presence, `SafetyGuard` claim/player-block/rare-item checks, and zero arbitrary item transmutation).
- **HTTP/OpenAPI contract impact:** Additive documentation only on existing `POST /adapters/call` (no new HTTP routes, no breaking schema changes; `info.version` remains aligned with `gradle.properties` `mod_version`).

## 6. Verification Plan (for `02_deliver`)

1. Run full offline unit test suite and mod JAR build:
   `.\gradlew.bat test build`
2. Rebuild generated ICM indexes and verify all workspace markdown links:
   `python -I _tools/index.py _shared milestones map/objects/providers-adapters map/processes`
   `python -I _tools/links.py`
3. Live in-game verification in the user's modpack (Minecraft 1.21.1 NeoForge with Chipped, Rechiseled, Rechiseled: Create, Rechipped, and Chisel loaded):
   - Confirm `GET /adapters/list` shows `chipped`, `rechiseled`, and `chisel` as `active: true` with `error: null`.
   - **Chipped (`mason_table`):** call `list_benches`, `list_variants` for `minecraft:stone`, and `convert` standing near a placed `chipped:mason_table` (and verify `out_of_reach` when > 4.5 blocks away).
   - **Rechiseled + Rechiseled: Create + Rechipped:** call `status` (verifying `addons_loaded` includes `rechiseledcreate` and `rechipped`), `list_variants` for a vanilla block, a Create block, and a Chipped block, then execute `chisel_inventory` and `chisel_block` while carrying `rechiseled:chisel` (and verify `no_chisel_tool` when not carrying one).
   - **Chisel:** call `status`, `list_variants`, `chisel_inventory` (GUI-equivalent without hitting), and `chisel_block` while carrying a `chisel:*` tool, confirming durability and `SafetyGuard` checks behave authentically.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

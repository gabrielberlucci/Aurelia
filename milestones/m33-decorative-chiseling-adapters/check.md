pass

# Verification Log - m33-decorative-chiseling-adapters

## Commands Run

1. **Mod JAR API probing (`javap` against local ATM10 1.21.1 NeoForge mod JARs):**
   - Verified exact runtime signatures in:
     - `chipped-neoforge-1.21.1-4.0.2.jar` (`earth.terrarium.chipped.common.recipes.ChippedRecipe#getResults(ItemStack)`, `ingredients()`)
     - `rechiseled-1.3.0-neoforge-mc1.21.jar` (`com.supermartijn642.rechiseled.api.chiseling.ChiselingRecipeManager#get(boolean)`, `getAllRecipes()`, `getRecipeForItem(ItemLike)`, `ChiselingRecipe#entries()`, `contains(ItemLike)`, `getWorth(ItemLike)`, `ChiselingEntry`, `ChiselingBlockShape`, `ItemWithWorth`)
     - `rechiseledcreate-1.1.1-neoforge-mc1.21.jar` (`com.supermartijn642.rechiseled.create.mechanical_chisel.MechanicalChiselBlockEntity`)
     - `rechiseled_chipped-2.0-1.21.1.jar` (`META-INF/neoforge.mods.toml` confirming mod ID `rechiseled_chipped`, checked alongside `rechipped`)
     - `chisel-neoforge-2.0.1+mc1.21.1.jar` (`com.periut.chisel.block.ChiselGroupLookup#getGroupNameIterator()`, `getBlocksInGroup(Item)`, `getBlocksInGroup(String)`, `com.periut.chisel.item.ChiselItem#chiselSound(Level, BlockPos)`)

2. **Gradle offline unit tests and mod JAR build:**
   ```powershell
   .\gradlew.bat test build
   ```
   - Result: `BUILD SUCCESSFUL in 13s` (`:compileJava`, `:jar`, `:compileTestJava`, `:test`, `:check`, `:build`).
   - Passed offline JUnit 5 suites including `DecorativeChiselSupportTest` (Chipped bench aliases, variant query/connecting pagination, lossless stack splitting, durability budgeting, worth-ratio conversions, structured failure payloads), `AdapterRegistryTest` (`24` built-in adapters registered as inactive when absent), and `BrainBridgeServerTest` (OpenAPI `1.19.0` version/route/`operationId` parity).

3. **ICM index rebuild & workspace link validation:**
   ```powershell
   python -I _tools/index.py _shared milestones map/objects/core map/objects/companion map/objects/engine map/objects/storage-memory map/objects/providers-adapters map/processes && python -I _tools/links.py
   ```
   - Result: `206 files, 971 links and inputs checked, 0 broken`.

## Live Modpack Verification Checklist (Manual In-Game Follow-Up)

Automated offline tests and builds pass; the following live in-game checks remain for the owner's Minecraft 1.21.1 NeoForge modpack session (Chipped, Rechiseled, Rechiseled: Create, Rechipped, and Chisel loaded):
- Confirm `GET /adapters/list` reports `chipped`, `rechiseled`, and `chisel` as `active: true` with `error: null`.
- **Chipped:** invoke `list_benches`, `list_variants` for `minecraft:stone`, and `convert` within `<= 4.5` blocks of a placed `chipped:mason_table` (and verify `out_of_reach` with `nearest_bench` when `> 4.5` blocks away).
- **Rechiseled (+ Create & Rechipped):** invoke `status` (verifying `addons_loaded` detects `rechiseledcreate` and `rechipped`), `list_variants` for vanilla, Create, and Chipped blocks, `chisel_inventory`, `chisel_block`, and `inspect_mechanical_chisel` (and verify `no_chisel_tool` without `rechiseled:chisel`).
- **Chisel:** invoke `status`, `list_variants`, `chisel_inventory`, and `chisel_block` while carrying a `chisel:*` tool, confirming durability consumption and `SafetyGuard` checks.

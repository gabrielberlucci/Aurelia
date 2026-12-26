pass

# Verification Check - m08-modpack-knowledge-indexer

Date: 2026-12-26

## 1. Server-Safe Core Import Audit

Command:
```powershell
Get-ChildItem -Path src/main/java -Recurse -Filter *.java | Where-Object { $_.FullName -notmatch "\\dev\\aurelia\\client\\" } | Select-String -Pattern "import\s+(dev\.aurelia\.client|net\.minecraft\.client)\."
```

Result:
- Exit code `0`
- Only `src/main/java/dev/aurelia/mixin/client/*.java` matched (existing client mixins). Zero client imports in `dev.aurelia.knowledge.*`, `dev.aurelia.bridge.*`, `dev.aurelia.network.*`, `dev.aurelia.config.*`, `dev.aurelia.command.*`, or `AureliaMod.java`.

## 2. Offline Unit Tests & Gradle Build

Command: `./gradlew.bat test build`

Result:
- `BUILD SUCCESSFUL in 17s`
- `94` tests completed across `22` suites, `0` failures, `0` errors, `0` skipped:
  - `dev.aurelia.knowledge.BlockPaletteAndColorTest`: 3 passed
  - `dev.aurelia.knowledge.GuidebookParserAndSearchTest`: 2 passed
  - `dev.aurelia.knowledge.KnowledgeCacheAndSignatureTest`: 5 passed
  - `dev.aurelia.knowledge.RecipeIndexAndTreeTest`: 6 passed (includes reversible unpacking avoidance test)
  - `dev.aurelia.bridge.BrainBridgeServerTest`: 16 passed (includes validation and routing for all 4 `/knowledge/*` endpoints + OpenAPI presence)
  - Remaining 17 existing suites: 62 passed

## 3. Live Vanilla Dedicated Server Verification (Cache Miss -> Cache Hit)

### Run A: Cache Miss (`run/mods/` empty, `run/aurelia_cache/` cleared)
- Async indexing finished cleanly without blocking ticks:
  `Built modpack knowledge index 0aa3f83f10c5 in 3348ms (recipes=1279, books=0, blocks=1060, texture_colors=1057)`
- Disk cache created under `run/aurelia_cache/knowledge/0aa3f83f10c585d6ccde72646c6e8abdbb8ddc2be366e58f9b6e9d6da77a4485/`:
  - `meta.json` (295 bytes)
  - `recipes.json.gz` (27,131 bytes)
  - `books.json.gz` (22 bytes)
  - `blocks.json.gz` (40,239 bytes)
- REST checks returned `index_status: "ready"`, `cache_hit: false`:
  - `GET /knowledge/recipes/search?output=minecraft:piston` -> `total_matches=1` (`minecraft:piston`, tags `#minecraft:planks`, `#c:cobblestones/normal`, `#c:ingots/iron`)
  - `POST /knowledge/recipes/tree` (`minecraft:piston`, `include_storage: true`) -> resolved bottom-up against live `base_chest_map` (`cobblestone: 32`, `iron_ingot: 8`, `oak_planks: 14`). Caught reversible block-unpacking heuristic (`redstone_block -> 9 redstone`) and refined `RecipeTreeResolver.isReversibleUnpacking` before Run B.
  - `GET /knowledge/books/search?q=redstone` -> `total_matches=0`, `entries=[]`
  - `GET /knowledge/blocks/palette?color=%238b5a2b&shape=full_cube&limit=10` -> `total_matches=442`, top match `minecraft:brown_glazed_terracotta` (`#855533`, `src=texture`, `dist=2.4`), `minecraft:spruce_planks` (`#85633a`, `dist=4.1`), `minecraft:stripped_spruce_log` (`#775b36`, `dist=4.7`)

### Run B: Cache Hit Restart (same setup + temporary RCON to verify `/muse knowledge status`)
- Log:
  `Loaded modpack knowledge cache 0aa3f83f10c5 in 150ms (recipes=1279, books=0, blocks=1060, client_enriched=false)`
- RCON `/muse knowledge status`:
  `[Aurelia] knowledge status=ready | sig=0aa3f83f10c5 | cache_hit=true | recipes=1279 | books=0 | blocks=1060 | client_enriched=false | elapsed=150ms`
- REST checks all returned `cache_hit: true` with identical counts and palette ranking.
- `POST /knowledge/recipes/tree` (`minecraft:piston`, `include_storage: true`) now resolved cleanly with `cycle=False`, steps `[minecraft:redstone_from_smelting_deepslate_redstone_ore -> minecraft:piston]`.

## 4. Live Modded Dedicated Server Verification (All 3 Guidebook Formats)

Temporary 1.21.1 NeoForge jars placed in `run/mods/`:
- `Patchouli-1.21.1-93-NEOFORGE.jar` + `NaturesAura-41.10.jar`
- `guideme-21.1.22.jar` + `appliedenergistics2-19.2.20.jar`
- `modonomicon-1.21.1-neoforge-1.124.1.jar` + `geckolib-neoforge-1.21.1-4.9.6.jar` + `theurgy-1.21.1-neoforge-1.80.1.jar`

Results:
- Modpack signature changed automatically from `0aa3f83f10c5` to `68b76a73e0a1`.
- Async index log:
  `Built modpack knowledge index 68b76a73e0a1 in 3913ms (recipes=2898, books=303, blocks=1264, texture_colors=1253)`
- RCON `/muse knowledge status`:
  `[Aurelia] knowledge status=ready | sig=68b76a73e0a1 | cache_hit=false | recipes=2898 | books=303 | blocks=1264 | client_enriched=false | elapsed=3913ms`
- `GET /knowledge/books/search`:
  - `source=patchouli`: `89` entries (`naturesaura` *Book of Natural Aura*, clean markup, `referenced_items` extracted)
  - `source=guideme`: `125` entries (`ae2` *Ae2guide*, JSX stripped; `q=controller` returned 8 ranked hits led by `Controller`, `Channels`, `An Example "Main Network"`)
  - `source=modonomicon`: `89` entries (`theurgy` *The Hermetica*, `en_us` lang keys resolved, `referenced_items` extracted)
- `GET /knowledge/recipes/search`: `ae2` = 448, `naturesaura` = 169, `theurgy` = 1002
- `GET /knowledge/blocks/palette`: `ae2` = 102, `naturesaura` = 77 (`naturesaura:tainted_gold_block` = `#8a5622`, `src=texture`, `dist=2.1`), `theurgy` = 25
- `POST /knowledge/recipes/tree` (`ae2:crafting_unit`): resolved 18 bottom-up steps and 12 raw materials without error
- Zero Aurelia errors or indexing exceptions in `run/logs/latest.log`.
- Cleanup confirmed: `run/mods/` contains `0` jars, `run/server.properties` restored to `enable-rcon=false`, temporary modded cache directory removed.

## 5. Live Client Verification (`runClient` + EMI 1.1.24 + Resource Pack)

- Launched NeoForge 1.21.1 client with `emi-1.1.24+1.21.1+neoforge.jar`, temporary resource pack `aurelia_test_rp.zip` (white tintable `grass_block_top.png`), and `--quickPlaySingleplayer AureliaTest`.
- Initial run caught a real reflection bug: calling `.getMethod(...)` on EMI's concrete package-private classes returned `0` recipes. Fixed `ClientKnowledgeBridge.probeEmiRecipes` to resolve methods on the public API interfaces (`EmiRecipeManager`, `EmiRecipe`, `EmiRecipeCategory`, `EmiStack`, `EmiIngredient`).
- Re-run after fix (`./gradlew.bat test build` -> `BUILD SUCCESSFUL`, 94/94 passed):
  - `Sent optional client knowledge sync (2048 recipes, 20 block colors, 16 chunks)`
  - `Built modpack knowledge index 63df552ef67d in 5705ms (recipes=1279, books=0, blocks=1060, texture_colors=1057)`
  - `Applied client knowledge delta (+769 JEI/EMI recipes, 20 tinted block colors)` (queued cleanly while server index finished building!)
  - `client_delta.json.gz`: `41,480` bytes on disk.
  - `GET /knowledge/recipes/search?q=emi`: `764` EMI recipes indexed (`src=emi`, `type=emi:anvil_repairing`).
  - `GET /knowledge/blocks/palette?q=oak_leaves`: `minecraft:oak_leaves` = `#2a6c0e` (`hsl=102.1,77,23.9`, `color_source=client_texture`), `minecraft:dark_oak_leaves` = `#338311` (`color_source=client_texture`).
- Cleanup confirmed: `run/mods/` has `0` jars, `run/resourcepacks/aurelia_test_rp.zip` removed, `run/options.txt` restored.

## 6. Read-Only TNP Limitless 8 Scale Benchmark (934 Real JARs)

Ran `Ll8Benchmark` read-only directly against the local PrismLauncher instance `TNP Limitless 8 - LL8` (`934` JARs, `1,882.5 MB`, MC 1.21.1 / NeoForge 21.1.268):
- JAR scan: `2,280 ms` (`141,044` recipe JSON files discovered, `7,721` raw book/lang files = `24.1 MB` temporary before parse)
- Guidebook parse (`GuidebookParser.parseAll`): `864 ms` -> `3,670` entries (`1,703` Patchouli, `1,026` GuideME, `941` Modonomicon)
- Modded block texture RGB/HSL extraction (5,000-block sample): `5,527 ms` (`3,776` PNGs extracted)
- `RecipeIndex` build (`141,044` recipes, synthetic entries matching real LL8 count): `965 ms`
- Disk cache size: `1.93 MB` total (`recipes.json.gz = 1,153.2 KB`, `books.json.gz = 743.8 KB`, `blocks.json.gz = 74.3 KB`, `meta.json = 0.3 KB`)
- Cache save: `901 ms` | Cache reload (hit): `584 ms`
- Query latency: `books = 33 ms`, `palette = 11 ms`, `recipes = 2 ms` | Heap used: `370 MB`

## 7. Workspace Integrity

- `python -I _tools/index.py _shared milestones && python -I _tools/links.py`: passed cleanly (re-verified right after writing `check.md` and `summary.md`).

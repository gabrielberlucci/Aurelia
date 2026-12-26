# Delivery Summary - m08-modpack-knowledge-indexer

Brief: [CONTEXT.md](CONTEXT.md) · Spec: [spec.md](spec.md) · Check: [check.md](check.md)

## What Was Built

- **Deterministic modpack signature & atomic disk cache (`ModpackSignature`, `KnowledgeCacheStore`):** SHA-256 signature over schema version (`1`), sorted `mod_id=version`, and sorted enabled datapack IDs (plus `computeModsOnly` for cross-pack client delta matching). Persists gzipped JSON snapshots (`recipes.json.gz`, `books.json.gz`, `blocks.json.gz`, `meta.json` commit marker, optional `client_delta.json.gz`) atomically under `<gameDir>/aurelia_cache/knowledge/<signature>/` with corruption-safe fallback to rebuild.
- **Async background indexer (`ModpackKnowledgeService`):** Low-priority daemon thread (`aurelia-knowledge-indexer`) checks disk cache off-thread first (zero server-thread capture on cache hit), captures recipes and blocks in 500-entry batches on cache miss, publishes immutable `KnowledgeState` via `AtomicReference` for lock-free reads, and returns `index_status: "building"` with progress counters while indexing.
- **Recipes & crafting trees (`RecipeIndex`, `RecipeTreeResolver`):** Inverted search across `recipe_id`, output/input item IDs, `#tag` IDs, `type`, `mod`, and free text. Cycle-safe recursive crafting tree resolver with bottom-up steps, depth clamping (`1..config.maxTreeDepth`), reversible block-unpacking avoidance (`isReversibleUnpacking` only unpacks storage blocks when present in stock), and live `UnifiedStorageService` diffing.
- **Guidebook indexer (`GuidebookParser`, `BookIndex`):** Zero-dependency parsers for Patchouli, GuideME (`guides/` and `ae2guide/`), and Modonomicon directly from `data/*` and mod JAR `assets/*`, resolving `en_us` translation keys, stripping formatting/JSX markup, extracting referenced item IDs, and returning token-scored contextual snippets.
- **Decorative block visual palette (`TextureColorExtractor`, `BlockPaletteIndex`):** Headless `ImageIO` dominant RGB/HSL extractor following `blockstates -> models -> textures` chains with `defaultMapColor()` fallback, `VoxelShape` classification, tags/default `BlockState` summary, and perceptual redmean RGB distance / HSL / shape / tag / solid filtering.
- **Optional client enrichment (`KnowledgeClientSyncPayload`, `ClientKnowledgeBridge`):** Optional `playToServer` channel registered on `AureliaPayloads.PROTOCOL_VERSION = "1"` (`optional()`), carrying bounded gzipped chunks of reflection-guarded EMI/JEI recipes and `BlockColors`/resource-pack tints, strictly isolated inside `dev.aurelia.client.*`.
- **BrainBridge, config, commands & OpenAPI:** Added the 4 `/knowledge/*` endpoints (with lock-free execution for read-only queries), `[knowledge]` section in `AureliaConfig`, `/muse knowledge [status|rebuild]` command, and full OpenAPI 3.1.0 documentation (`info.version: 0.5.0`).

## Files Created or Changed

- `src/main/java/dev/aurelia/knowledge/ModpackSignature.java` — deterministic full and mods-only SHA-256 signatures
- `src/main/java/dev/aurelia/knowledge/KnowledgeCacheStore.java` — atomic gzipped JSON cache and bounded decompression helper
- `src/main/java/dev/aurelia/knowledge/RecipeIndex.java` — immutable recipe records, inverted search maps, and client delta merge
- `src/main/java/dev/aurelia/knowledge/RecipeTreeResolver.java` — cycle-safe recursive crafting tree, unpacking heuristic, and storage diffing
- `src/main/java/dev/aurelia/knowledge/GuidebookParser.java` — zero-dependency Patchouli, GuideME, and Modonomicon parsers + `en_us` resolver
- `src/main/java/dev/aurelia/knowledge/BookIndex.java` — full-text token-scored guidebook search and snippet builder
- `src/main/java/dev/aurelia/knowledge/TextureColorExtractor.java` — headless PNG dominant RGB/HSL extractor, model-chain resolver, and redmean distance
- `src/main/java/dev/aurelia/knowledge/BlockPaletteIndex.java` — visual block catalog, `VoxelShape` classifier, and palette query engine
- `src/main/java/dev/aurelia/knowledge/ModpackKnowledgeService.java` — async indexer lifecycle, batched capture, lock-free queries, and client delta handling
- `src/main/java/dev/aurelia/network/KnowledgeClientSyncPayload.java` — optional C2S chunked gzipped knowledge sync payload
- `src/main/java/dev/aurelia/client/ClientKnowledgeBridge.java` — `Dist.CLIENT` reflection-guarded EMI/JEI probe and `BlockColors`/texture sampler
- `src/main/java/dev/aurelia/network/AureliaPayloads.java` — registered optional `playToServer` `KnowledgeClientSyncPayload` handler
- `src/main/java/dev/aurelia/client/AureliaClientMod.java` — wired `ClientKnowledgeBridge` login/logout listeners
- `src/main/java/dev/aurelia/config/AureliaConfig.java` — added `[knowledge]` config section (`enabled`, `cacheEnabled`, `maxTreeDepth`, `clientSyncEnabled`)
- `src/main/java/dev/aurelia/command/MuseCommands.java` — added `/muse knowledge [status|rebuild]`
- `src/main/java/dev/aurelia/bridge/BridgeState.java` — added 4 knowledge DTO records and `WorldOperations` callbacks
- `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` — added validation and routing for all 4 `/knowledge/*` endpoints
- `src/main/java/dev/aurelia/AureliaMod.java` — wired `ModpackKnowledgeService`, C2S handler, commands, and `MinecraftWorldOperations`
- `src/main/resources/openapi/aurelia-openapi.yaml` — documented all 4 `/knowledge/*` routes and schemas (`0.5.0`)
- `src/test/java/dev/aurelia/knowledge/KnowledgeCacheAndSignatureTest.java` — 5 tests for signatures, atomic cache, deltas, corruption fallback, bounded gunzip
- `src/test/java/dev/aurelia/knowledge/RecipeIndexAndTreeTest.java` — 6 tests for recipe search, trees, cycle breaking, depth clamping, unpacking heuristic, client merges
- `src/test/java/dev/aurelia/knowledge/GuidebookParserAndSearchTest.java` — 2 tests for Patchouli, GuideME, Modonomicon parsing, lang resolution, and snippets
- `src/test/java/dev/aurelia/knowledge/BlockPaletteAndColorTest.java` — 3 tests for PNG RGB/HSL extraction, `VoxelShape` classification, and palette filtering
- `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` — added validation/routing tests for all 4 `/knowledge/*` endpoints (16 total)
- `map/objects/core/modpack-knowledge.md` — new system map card for `ModpackKnowledgeService`
- `map/objects/core/aurelia-mod.md`, `brain-bridge-server.md`, `bridge-state-and-events.md`, `config-and-commands.md`, `map/objects/companion/client-module-and-mixins.md`, `map/effects/CONTEXT.md` — updated map cards and impact index

## Verification Results

- `check.md` verdict: `pass`
- Offline tests & build: `./gradlew.bat test build` -> `BUILD SUCCESSFUL`, `94` tests passed across `22` suites (`0` failures, `0` errors).
- Server-safety audit: zero `dev.aurelia.client.*` or `net.minecraft.client.*` imports outside `dev.aurelia.client.*` and `mixin/client/*.java`.
- Live vanilla dedicated server:
  - Cache miss built in `3348ms` (`1279` recipes, `0` books, `1060` blocks, `1057` PNG texture colors; `~67 KB` gzipped cache).
  - Restart cache hit loaded in `150ms` (`cache_hit=true` verified via both RCON `/muse knowledge status` and all 4 REST endpoints; `minecraft:piston` tree resolved cleanly with `cycle=False` against live `base_chest_map`).
- Live modded dedicated server (`Patchouli` + `Nature's Aura`, `GuideME` + `AE2`, `Modonomicon` + `GeckoLib` + `Theurgy`):
  - Signature switched automatically (`0aa3f83f10c5` -> `68b76a73e0a1`).
  - Built in `3913ms` (`2898` recipes, `303` book entries: `89` Patchouli + `125` GuideME + `89` Modonomicon, `1264` blocks with `1253` PNG texture colors; `0` Aurelia errors).
  - Temporary jars removed from `run/mods/` and `run/server.properties` restored.
- Live client (`runClient` + EMI `1.1.24` + resource pack + QuickPlay `AureliaTest`):
  - Caught and fixed EMI reflection in `ClientKnowledgeBridge` (now resolves methods on public API interfaces instead of concrete package-private classes).
  - Client sent `2048` EMI recipes + `20` tinted `BlockColors` entries in `16` chunks; server queued during build and applied `+769` new EMI recipes + `20` tinted colors (`client_delta.json.gz = 41,480 bytes`, `minecraft:oak_leaves = #2a6c0e`, `color_source=client_texture`).
  - Temporary client jar, resource pack, and `run/options.txt` restored.
- Read-only TNP Limitless 8 scale benchmark (`934` real JARs, `1.88 GB`):
  - Scanned all `934` JARs in `2.28s`, parsed `3,670` real guidebooks in `864ms` (`1,703` Patchouli, `1,026` GuideME, `941` Modonomicon), sampled `5,000` real modded block textures (`3,776` PNGs) in `5.53s`.
  - Indexed `141,044` recipes (synthetic DTOs matching real LL8 count) in `965ms`; compressed disk cache `1.93 MB` (`save=901ms`, `reload=584ms`, `heapUsed=370MB`); queries `books=33ms`, `palette=11ms`, `recipes=2ms`.

## Deviations & Follow-Ups

- Deviations from `spec.md`: Added a targeted reversible-unpacking heuristic (`RecipeTreeResolver.isReversibleUnpacking`) discovered during live vanilla verification so crafting trees avoid unpacking storage blocks (e.g., `redstone_block -> 9 redstone`) unless the block is already in stock. Also switched EMI reflection in `ClientKnowledgeBridge` to public API interfaces after live `runClient` testing.
- Follow-ups for next milestones:
  - `m09-quests-apotheosis-autonomy`: `FtbQuestsAdapter` (`/quests/*`), `ApotheosisAdapter`, and `OpportunitySnapshot` / `partner` idle autonomy loop.
  - Pure vanilla client join smoke test against a running Aurelia server remains a quick optional manual check (`KnowledgeClientSyncPayload` is registered with `optional()`). Full in-JVM 934-mod TNP Limitless 8 server TPS boot was not executed to avoid modifying the user's PrismLauncher instance.

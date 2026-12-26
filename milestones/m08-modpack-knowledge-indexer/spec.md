# Spec - m08-modpack-knowledge-indexer

Brief: [CONTEXT.md](CONTEXT.md)

## 1. Goal & Acceptance Criteria

- [ ] On server startup, Aurelia computes a deterministic **Modpack Signature** (SHA-256 of schema version + sorted loaded `mod_id@version` pairs + enabled datapack IDs) and runs knowledge indexing **100% asynchronously** on a low-priority background daemon thread (`aurelia-knowledge-indexer`), never stalling server boot or 20 TPS ticking.
- [ ] Index snapshots persist to an on-disk gzipped cache under `<gameDir>/aurelia_cache/knowledge/<signature>/` (atomic temp-file write + rename) and reload from disk on subsequent boots with the same signature (`cache_hit: true`) without re-parsing all mods.
- [ ] `GET /knowledge/recipes/search` searches indexed `RecipeManager` recipes (plus optional client JEI/EMI extras) by free-text query `q`, `output`, `input`, `type`, or `mod` with bounded `limit`.
- [ ] `POST /knowledge/recipes/tree` resolves a cycle-safe recursive crafting dependency tree up to `max_depth` (clamped `1..8`), returning structured steps, flat `raw_materials`, and optional `available` / `missing` quantities cross-referenced against `UnifiedStorageService`.
- [ ] `GET /knowledge/books/search` indexes and full-text-searches **Patchouli**, **GuideME**, and **Modonomicon** guidebooks directly from server `ResourceManager` data and mod JAR assets (resolving `en_us` lang keys and stripping markup cleanly) with zero hard mod dependencies.
- [ ] `GET /knowledge/blocks/palette` indexes every registered block's tags, `VoxelShape` classification, default `BlockState` properties, luminance/occlusion flags, and dominant **RGB/HSL** color (from texture PNGs in mod JARs + `defaultMapColor()` fallback on headless servers, enriched by optional client-side tint/resource-pack sampling) and supports filtering by target hex color (`color` + `max_distance`), HSL ranges, `shape`, `tag`, `mod`, `solid`, and `q`.
- [ ] Optional `Dist.CLIENT` enrichment (`ClientKnowledgeBridge`) safely hooks JEI/EMI (reflection / `ModList`-guarded) and client block colors/textures, sending capped delta payloads over an optional C2S `CustomPacketPayload` without affecting vanilla clients or dedicated servers.
- [ ] All four `/knowledge/*` endpoints are documented in `aurelia-openapi.yaml`, covered by offline JUnit 5 unit tests, and verified on both a vanilla dedicated server (0 extra mods, cache miss -> cache hit across restart) and a modded pass (with Patchouli / GuideME / Modonomicon / JEI or EMI loaded).

## 2. In Scope

### 2.1 Modpack Signature, Async Indexer & On-Disk Cache
- **`ModpackSignature`**: SHA-256 over `schema_version` (`1`), sorted `mod_id=version` from `ModList`, and sorted enabled pack IDs from `MinecraftServer#getPackRepository()`.
- **`KnowledgeCacheStore`**: Pure-Java gzipped JSON persistence (`meta.json`, `recipes.json.gz`, `books.json.gz`, `blocks.json.gz`) under `<gameDir>/aurelia_cache/knowledge/<signature>/` with atomic writes (`Files.move` with `REPLACE_EXISTING`), corruption-safe fallback to rebuild, and optional client-enrichment overlay (`client_delta.json.gz`).
- **`ModpackKnowledgeService`**:
  - Lifecycle: starts async build/load on `ServerStartedEvent`, cancels cleanly on `ServerStoppingEvent`, and supports manual rebuild via `/muse knowledge rebuild` (plus `/muse knowledge status` to inspect signature, state `building|ready|error`, counts, and `cache_hit`).
  - Minimal server-thread capture: quickly snapshots lightweight immutable inputs (`RecipeHolder` metadata, block registry entries + `VoxelShape` bounds + `defaultMapColor`, `ResourceManager` book resources) before handing all parsing, text tokenization, texture RGB/HSL sampling, and cache compression to the low-priority daemon thread.
  - Lock-free reads: publishes an immutable `KnowledgeSnapshot` via `AtomicReference` so `GET /knowledge/*` endpoints read without blocking the 20 TPS tick thread. While `building`, endpoints return HTTP `200` with `index_status: "building"`, progress counters, and empty/partial results rather than timing out.
- **Common Config (`[knowledge]` in `AureliaConfig`)**:
  - `enabled` (default `true`)
  - `cacheEnabled` (default `true`)
  - `maxTreeDepth` (default `6`, range `1..8`)
  - `clientSyncEnabled` (default `true`)

### 2.2 Recipe Index & Crafting Tree (`RecipeManager` + Optional JEI/EMI)
- **`RecipeIndex`**:
  - Indexes all `RecipeHolder<?>` from `MinecraftServer#getRecipeManager()` (standard crafting, smelting, blasting, smoking, campfire, stonecutting, smithing, and modded serializers).
  - Extracts `recipe_id`, `type`, `mod_id`, `outputs` (`item_id`, `count`), `ingredients` (per-slot accepted item IDs + `#tag` IDs + count), and `source` (`recipe_manager` | `jei` | `emi`).
  - Safe extraction: guards each `RecipeHolder` with `try/catch (Throwable)` so broken/custom modded recipes are skipped cleanly with debug logging rather than aborting indexing.
  - Inverted maps by output item ID, input item/tag ID, and lowercase search tokens (item ID, display name, mod ID, tags).
- **`RecipeTreeResolver`** (`POST /knowledge/recipes/tree`):
  - Request: `{ "item": "<id>", "count": 1, "max_depth": 4, "include_storage": true, "preferred_types": [] }`.
  - Resolves a deterministic, cycle-safe dependency tree (`visited` path guard) with configurable `max_depth` (clamped `1..config.maxTreeDepth`), preferring non-cyclic crafting/smelting/user-preferred recipe types and preferring inputs already present in Unified Storage when `include_storage: true`.
  - Returns `root` tree node, flat `steps` list (bottom-up craft order), aggregated `raw_materials` (`item_id`, `required`, `available`, `missing`), and `storage_checked` flag.

### 2.3 Guidebook Indexer (Patchouli, GuideME, Modonomicon)
- **`GuidebookParser` & `BookIndex`** (`GET /knowledge/books/search`):
  - Discovers and parses guidebook content from both `server.getResourceManager()` (`data/*`) and mod JARs (`ModList.get().getModFiles()` -> `assets/*`) with zero required mod dependencies:
    - **Patchouli**: `patchouli_books/<book>/book.json`, `en_us/categories/*.json`, `en_us/entries/*.json` (strips Patchouli `$(...)` formatting codes, captures `recipes` / `item` references).
    - **GuideME**: Markdown pages under `assets/*/guides/**` and `assets/*/ae2guide/**` (parses YAML frontmatter title/item_ids, strips JSX/XML tags to clean prose, extracts referenced item IDs).
    - **Modonomicon**: `data/*/modonomicon/books/<book>/**` (parses book/category/entry JSONs and resolves `en_us` translation keys from `assets/*/lang/en_us.json`).
  - Token-scored search across `title`, `category`, `body`, and `referenced_items` with concise contextual snippets (capped per entry to protect Muse token budgets) and filters `q`, `mod`, `book`, `source`, and `limit` (`1..50`, default `10`).

### 2.4 Decorative Block Visual Catalog (`GET /knowledge/blocks/palette`)
- **`TextureColorExtractor` & `BlockPaletteIndex`**:
  - Indexes every block in `BuiltInRegistries.BLOCK`: `block_id`, `mod_id`, `display_name`, `shape_class` (`full_cube`, `slab`, `stairs`, `wall_or_fence`, `pane_or_bars`, `carpet_or_thin`, `non_solid`, `custom` derived from `VoxelShape` bounding boxes), `tags` (decorative/material block tags), `state_properties` (default `BlockState` property summary), `luminance`, `occludes`, `solid`.
  - **Dominant RGB / HSL extraction**:
    - Resolves `assets/<ns>/blockstates/<path>.json` -> `models/block/<model>.json` -> `textures/<tex>.png` from mod JARs / resource packs and samples opaque pixels via JDK `ImageIO` (ignoring near-transparent pixels and weighting chromatic pixels cleanly to avoid gray border bias).
    - Falls back cleanly to `Block#defaultMapColor()` RGB when texture assets are unavailable on headless dedicated servers (e.g., vanilla textures not bundled on server) or for custom-rendered blocks.
    - Stores `rgb` (`[r, g, b]`), `hex` (`#rrggbb`), `hsl` (`[h, s, l]`), and `color_source` (`texture` | `map_color` | `client_texture`).
  - Query parameters on `GET /knowledge/blocks/palette`: `color` (`#rrggbb` target sorted by perceptual weighted RGB/HSL distance), `max_distance` (`0..100`), `hue_min`/`hue_max`, `sat_min`/`sat_max`, `light_min`/`light_max`, `shape`, `tag`, `mod`, `solid`, `q`, `limit` (`1..100`, default `25`).

### 2.5 Optional Client Module Bridge (`Dist.CLIENT`)
- **`KnowledgeClientSyncPayload`** (optional `playToServer` channel in `AureliaPayloads`, keeping `PROTOCOL_VERSION` compatible and vanilla clients unaffected):
  - Compact chunked/capped payload allowing an Aurelia client to send:
    1. Extra recipes discovered via `ModList`-guarded reflection on **JEI** (`jei`) or **EMI** (`emi`) that are missing from `RecipeManager`.
    2. Client-sampled dominant block colors (including active resource packs and `BlockColors` biome/block tints for grass, foliage, water-tinted/modded blocks).
  - Triggered once per modpack signature per session (skipped if server cache already contains client enrichment for the same signature), guarded by `AureliaConfig.KNOWLEDGE_CLIENT_SYNC_ENABLED` and per-packet size caps.

### 2.6 BrainBridge REST Endpoints & OpenAPI Contract
- Add to `BrainBridgeServer`, `BridgeState`, `AureliaMod.MinecraftWorldOperations`, and `aurelia-openapi.yaml`:
  - `GET /knowledge/recipes/search`
  - `POST /knowledge/recipes/tree`
  - `GET /knowledge/books/search`
  - `GET /knowledge/blocks/palette`

## 3. Out of Scope

- `FtbQuestsAdapter` (`/quests/chapters`, `/quests/progress`, `/quests/claim`), `ApotheosisAdapter`, and `OpportunitySnapshot` / `partner` idle autonomy loop (`m09-quests-apotheosis-autonomy`)
- Skill runtime (Lua/Cobalt), Blueprint/Schematics building engine, and client 3D Ghost Preview (Phase 4)
- `capture_player_view()` framebuffer capture and Wave 2 adapters (Phase 5)
- Indexing non-English locales beyond `en_us` fallback (future enhancement)

## 4. Planned Files & Modules

| Path | Action | Purpose |
|---|---|---|
| `src/main/java/dev/aurelia/knowledge/ModpackSignature.java` | create | Deterministic SHA-256 signature from mods + datapacks + schema version |
| `src/main/java/dev/aurelia/knowledge/KnowledgeCacheStore.java` | create | Atomic gzipped JSON on-disk cache read/write per modpack signature |
| `src/main/java/dev/aurelia/knowledge/RecipeIndex.java` | create | Immutable recipe records, inverted search index, and `GET /knowledge/recipes/search` query logic |
| `src/main/java/dev/aurelia/knowledge/RecipeTreeResolver.java` | create | Cycle-safe recursive crafting tree + raw material aggregation with optional storage diff |
| `src/main/java/dev/aurelia/knowledge/GuidebookParser.java` | create | Zero-dependency parsers for Patchouli, GuideME, and Modonomicon (+ `en_us` lang resolver) |
| `src/main/java/dev/aurelia/knowledge/BookIndex.java` | create | Full-text token-scored search index and snippet generator for guidebooks |
| `src/main/java/dev/aurelia/knowledge/TextureColorExtractor.java` | create | Pure-Java PNG dominant RGB/HSL extractor + perceptual color distance calculator |
| `src/main/java/dev/aurelia/knowledge/BlockPaletteIndex.java` | create | Decorative block visual catalog (`VoxelShape`, tags, `BlockState`, RGB/HSL) and palette queries |
| `src/main/java/dev/aurelia/knowledge/ModpackKnowledgeService.java` | create | Async daemon lifecycle, server snapshot capture, cache hit/miss orchestration, client delta merge |
| `src/main/java/dev/aurelia/network/KnowledgeClientSyncPayload.java` | create | Optional C2S `CustomPacketPayload` for client JEI/EMI recipes & texture color deltas |
| `src/main/java/dev/aurelia/client/ClientKnowledgeBridge.java` | create | Dist-isolated client JEI/EMI (reflection-guarded) + client block texture/tint color enrichment |
| `src/main/java/dev/aurelia/network/AureliaPayloads.java` | edit | Register optional `playToServer` `KnowledgeClientSyncPayload` channel + server handler hook |
| `src/main/java/dev/aurelia/client/AureliaClientMod.java` | edit | Wire `ClientKnowledgeBridge` lifecycle listeners on `Dist.CLIENT` |
| `src/main/java/dev/aurelia/config/AureliaConfig.java` | edit | Add `[knowledge]` config section (`enabled`, `cacheEnabled`, `maxTreeDepth`, `clientSyncEnabled`) |
| `src/main/java/dev/aurelia/command/MuseCommands.java` | edit | Add `/muse knowledge [status\|rebuild]` operator subcommand |
| `src/main/java/dev/aurelia/bridge/BridgeState.java` | edit | Add knowledge request records and `WorldOperations` query callbacks |
| `src/main/java/dev/aurelia/bridge/BrainBridgeServer.java` | edit | Add validation & routing for the 4 `/knowledge/*` endpoints |
| `src/main/java/dev/aurelia/AureliaMod.java` | edit | Wire `ModpackKnowledgeService` startup/reload/shutdown, C2S handler, and `WorldOperations` |
| `src/main/resources/openapi/aurelia-openapi.yaml` | edit | Document all 4 `/knowledge/*` endpoints and response schemas |
| `src/test/java/dev/aurelia/knowledge/KnowledgeCacheAndSignatureTest.java` | create | Unit tests for deterministic signature hashing, gzipped atomic cache round-trip, corruption fallback |
| `src/test/java/dev/aurelia/knowledge/RecipeIndexAndTreeTest.java` | create | Unit tests for recipe search, cycle-safe tree resolution, depth clamping, and storage diffing |
| `src/test/java/dev/aurelia/knowledge/GuidebookParserAndSearchTest.java` | create | Unit tests for Patchouli, GuideME, and Modonomicon parsing, lang resolution, and ranked search |
| `src/test/java/dev/aurelia/knowledge/BlockPaletteAndColorTest.java` | create | Unit tests for PNG RGB/HSL extraction, shape classification, and color-distance palette filtering |
| `src/test/java/dev/aurelia/bridge/BrainBridgeServerTest.java` | edit | Add offline HTTP validation and routing tests for all 4 `/knowledge/*` endpoints |

## 5. Architecture / Contract Impact

- Locked decisions affected: **none** (implements the locked Phase 3 async knowledge indexer, on-disk modpack-hash cache, Patchouli/GuideME/Modonomicon + RGB/HSL decorative catalog, and optional client JEI/EMI bridge from `_shared/decisions.md` and `_shared/subsystems-advanced.md`).
- API contract impact: implements the four already-contracted endpoints in `_shared/api-contract.md` (`GET /knowledge/recipes/search`, `POST /knowledge/recipes/tree`, `GET /knowledge/books/search`, `GET /knowledge/blocks/palette`) and documents their concrete request/response schemas in `aurelia-openapi.yaml`.
- Mod dependencies: zero required runtime dependencies; JEI/EMI and guidebook discovery work via `ResourceManager`/mod JAR inspection and reflection-guarded `ModList.get().isLoaded(...)` hooks so vanilla and partial-modpack servers remain 100% error-free.

## 6. Verification Plan (for `02_deliver`)

1. **Offline unit tests & build:** `./gradlew.bat test build` — verify all new `dev.aurelia.knowledge.*` and `BrainBridgeServerTest` suites pass with 0 failures and 0 client-only imports in server-safe packages.
2. **Vanilla dedicated server verification (cache miss -> cache hit):**
   - Boot `./gradlew.bat runServer` with 0 extra mods; confirm async indexing finishes without blocking ticks, creates `run/aurelia_cache/knowledge/<signature>/`, and `/muse knowledge status` reports `ready` (`cache_hit: false`).
   - Query `GET /knowledge/recipes/search?output=minecraft:piston`, `POST /knowledge/recipes/tree` (with `item: "minecraft:piston"`, `include_storage: true`), `GET /knowledge/books/search?q=redstone` (empty cleanly), and `GET /knowledge/blocks/palette?color=#8b5a2b&shape=full_cube&limit=10`.
   - Restart the dedicated server with the same setup; verify `/muse knowledge status` reports `cache_hit: true` and serves identical results from disk cache in <1s.
3. **Modded verification pass (guidebooks + modded recipes/blocks):**
   - Temporarily install NeoForge 1.21.1 guidebook/mod jars (e.g., Patchouli + a Patchouli-using mod or AE2/GuideME + Modonomicon/Occultism, plus JEI or EMI if client-tested) into `run/mods/` and boot `runServer`; verify the modpack signature changes automatically, `GET /knowledge/books/search` returns ranked snippets with resolved text and referenced items, `GET /knowledge/recipes/search` indexes modded recipes, and `GET /knowledge/blocks/palette` extracts dominant texture RGB/HSL from modded block PNGs with 0 server errors.
   - Clean up temporary jars from `run/mods/` after verification.
4. **Workspace integrity:** `python -I _tools/index.py _shared milestones` and `python -I _tools/links.py`, plus update impacted `map/` cards before closing.

## Owner Check

Edit this file in place if anything should change. Reply to approve before `02_deliver` starts.

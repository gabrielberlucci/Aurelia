---
type: object
title: ModpackKnowledgeService
description: Async background modpack indexer with SHA-256 disk cache, recipes/trees, guidebooks, and RGB/HSL block palette
cluster: core
universe: live
status: verified
verified: 2026-12-26 (m08-modpack-knowledge-indexer)
entity: src/main/java/dev/aurelia/knowledge/ModpackKnowledgeService.java
---

# ModpackKnowledgeService

Asynchronous background modpack knowledge database built on a low-priority daemon thread (`aurelia-knowledge-indexer`), persisting gzipped snapshots per SHA-256 modpack signature under `<gameDir>/aurelia_cache/knowledge/<signature>/` and serving lock-free reads for `/knowledge/*`.

## Why this shape

Heavy modpacks (~925 mods) cannot be indexed synchronously during server boot or 20 TPS ticking. Splitting pure-Java index/parser/cache logic from batched Minecraft registry capture guarantees zero tick stalls, fast cache-hit reloads, offline JUnit 5 testability, and zero hard dependencies on Patchouli, GuideME, Modonomicon, JEI, or EMI.

## Shape

- `ModpackSignature` computes SHA-256 over schema version (`1`), sorted `mod_id=version`, and sorted enabled datapack IDs (`computeModsOnly` pairs optional client enrichment deltas across differing server datapacks).
- `KnowledgeCacheStore` atomically persists/reloads `recipes.json.gz`, `books.json.gz`, `blocks.json.gz`, `meta.json` (written last as commit marker), and optional `client_delta.json.gz`, falling back safely on corruption.
- `RecipeIndex` and `RecipeTreeResolver` provide inverted recipe search and cycle-safe recursive crafting trees (`isReversibleUnpacking` avoids unpacking blocks unless present in storage) cross-referenced against `UnifiedStorageService`.
- `GuidebookParser` and `BookIndex` parse Patchouli, GuideME (`guides/` and `ae2guide/`), and Modonomicon directly from `data/*` and mod JAR `assets/*`, resolving `en_us` lang keys, stripping markup, and extracting referenced item IDs.
- `TextureColorExtractor` and `BlockPaletteIndex` classify `VoxelShape` boxes and extract dominant RGB/HSL colors from PNG textures via headless `ImageIO` (with `defaultMapColor()` fallback and perceptual redmean distance sorting).
- `ModpackKnowledgeService` checks disk cache off-thread first (zero server-thread capture on cache hit), captures recipes/blocks in 500-entry batches on cache miss, publishes immutable `KnowledgeState` via `AtomicReference`, and merges capped optional C2S `KnowledgeClientSyncPayload` deltas.

Citations: `src/main/java/dev/aurelia/knowledge/ModpackKnowledgeService.java:68-150`, `src/main/java/dev/aurelia/knowledge/KnowledgeCacheStore.java:36-160`, `src/main/java/dev/aurelia/knowledge/RecipeTreeResolver.java:368-420`, `src/main/java/dev/aurelia/knowledge/GuidebookParser.java:49-135`, `src/main/java/dev/aurelia/knowledge/TextureColorExtractor.java:37-160`

## Connected to

- **owns:** `ModpackSignature`, `KnowledgeCacheStore`, `RecipeIndex`, `RecipeTreeResolver`, `GuidebookParser`, `BookIndex`, `TextureColorExtractor`, `BlockPaletteIndex`
- **owned-by:** [AureliaMod](aurelia-mod.md)
- **joins:** [BrainBridgeServer](brain-bridge-server.md) (`/knowledge/*`), [Config and Commands](config-and-commands.md) (`[knowledge]`, `/aurelia knowledge`), [UnifiedStorageService](../storage-memory/unified-storage-service.md) (tree stock diffs), [Client Module, Payloads, and Mixins](../companion/client-module-and-mixins.md) (`KnowledgeClientSyncPayload`, `ClientKnowledgeBridge`)
- **looks-like-but-is-not:** [WorldMemoryStore](../storage-memory/world-memory-store.md) (per-world spatial memory; knowledge cache is shared per modpack signature)

## If you change this

- **Hits:** Bump `ModpackSignature.SCHEMA_VERSION` when changing cached JSON shapes so stale caches rebuild cleanly; keep `dev.aurelia.knowledge.*` free of `net.minecraft.client.*` / `dev.aurelia.client.*` imports.
- **Does not hit:** Companion physics, survival reflexes, or vanilla clients lacking Aurelia (`KnowledgeClientSyncPayload` is registered on `optional()`).

## Surfaces

| Surface | Role |
|---|---|
| `GET /knowledge/recipes/search`, `POST /knowledge/recipes/tree`, `GET /knowledge/books/search`, `GET /knowledge/blocks/palette` | query endpoints (3 lock-free, tree optionally checks live storage) |
| `/aurelia knowledge [status\|rebuild]` | operator status and manual async rebuild |
| `<gameDir>/aurelia_cache/knowledge/<signature>/` | gzipped disk cache |

## See

- Service: [ModpackKnowledgeService.java](../../../src/main/java/dev/aurelia/knowledge/ModpackKnowledgeService.java)
- Cache: [KnowledgeCacheStore.java](../../../src/main/java/dev/aurelia/knowledge/KnowledgeCacheStore.java)
- Tests: [KnowledgeCacheAndSignatureTest.java](../../../src/test/java/dev/aurelia/knowledge/KnowledgeCacheAndSignatureTest.java), [RecipeIndexAndTreeTest.java](../../../src/test/java/dev/aurelia/knowledge/RecipeIndexAndTreeTest.java), [GuidebookParserAndSearchTest.java](../../../src/test/java/dev/aurelia/knowledge/GuidebookParserAndSearchTest.java), [BlockPaletteAndColorTest.java](../../../src/test/java/dev/aurelia/knowledge/BlockPaletteAndColorTest.java)

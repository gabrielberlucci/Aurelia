package dev.aurelia.knowledge;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.network.KnowledgeClientSyncPayload;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;

/**
 * Asynchronous background modpack knowledge indexer with modpack-signature on-disk caching,
 * lock-free snapshot queries for {@code /knowledge/*}, and optional client delta merging.
 */
public final class ModpackKnowledgeService {

    public static final String CACHE_DIR_RELATIVE = "aurelia_cache/knowledge";
    private static final int CAPTURE_BATCH_SIZE = 500;
    private static final int MAX_CLIENT_CHUNKS = 16;
    private static final int MAX_CHUNK_UNCOMPRESSED_BYTES = 2 * 1024 * 1024;
    private static final int MAX_CLIENT_RECIPES = 4096;
    private static final int MAX_CLIENT_BLOCK_COLORS = 8192;
    private static final int MAX_RESOURCE_FILE_BYTES = 512 * 1024;

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-knowledge");
    private static final Gson GSON = new Gson();
    private static final Type RECIPE_LIST_TYPE = new TypeToken<List<RecipeIndex.RecipeEntry>>() {}.getType();
    private static final Type COLOR_MAP_TYPE = new TypeToken<Map<String, int[]>>() {}.getType();

    private final MinecraftServer server;
    private final KnowledgeCacheStore cacheStore;
    private final BooleanSupplier enabledSupplier;
    private final BooleanSupplier cacheEnabledSupplier;
    private final IntSupplier maxTreeDepthSupplier;
    private final BooleanSupplier clientSyncEnabledSupplier;
    private final Supplier<UnifiedStorageService> storageSupplier;
    private final Supplier<SyntheticPlayer> companionSupplier;

    private final AtomicReference<KnowledgeState> stateRef = new AtomicReference<>(KnowledgeState.idle());
    private final AtomicReference<AtomicBoolean> activeCancelFlag = new AtomicReference<>(null);
    private final Map<UUID, PendingChunkBuffer> clientChunkBuffers = new ConcurrentHashMap<>();
    private final AtomicReference<KnowledgeCacheStore.ClientDelta> pendingClientDelta = new AtomicReference<>(null);

    public ModpackKnowledgeService(
            MinecraftServer server,
            Path gameDir,
            BooleanSupplier enabledSupplier,
            BooleanSupplier cacheEnabledSupplier,
            IntSupplier maxTreeDepthSupplier,
            BooleanSupplier clientSyncEnabledSupplier,
            Supplier<UnifiedStorageService> storageSupplier,
            Supplier<SyntheticPlayer> companionSupplier
    ) {
        this.server = server;
        this.cacheStore = new KnowledgeCacheStore(gameDir.resolve("aurelia_cache").resolve("knowledge"));
        this.enabledSupplier = enabledSupplier;
        this.cacheEnabledSupplier = cacheEnabledSupplier;
        this.maxTreeDepthSupplier = maxTreeDepthSupplier;
        this.clientSyncEnabledSupplier = clientSyncEnabledSupplier;
        this.storageSupplier = storageSupplier;
        this.companionSupplier = companionSupplier;
    }

    /**
     * Starts an asynchronous cache-load or rebuild on a low-priority daemon thread.
     */
    public void startAsync(boolean forceRebuild) {
        cancel();

        if (!enabledSupplier.getAsBoolean()) {
            stateRef.set(KnowledgeState.disabled());
            LOGGER.info("Modpack knowledge indexer is disabled by config");
            return;
        }

        List<String> modEntries = collectModEntries();
        List<String> packIds = collectEnabledPackIds();
        String signature = ModpackSignature.compute(ModpackSignature.SCHEMA_VERSION, modEntries, packIds);
        String modsSignature = ModpackSignature.computeModsOnly(ModpackSignature.SCHEMA_VERSION, modEntries);

        AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancelFlag.set(cancelFlag);

        stateRef.set(KnowledgeState.building(signature, modsSignature, "cache_load", 0, 0));

        Thread worker = new Thread(
                () -> runIndexJob(signature, modsSignature, modEntries.size(), packIds.size(), forceRebuild, cancelFlag),
                "aurelia-knowledge-indexer"
        );
        worker.setDaemon(true);
        worker.setPriority(Math.min(Thread.NORM_PRIORITY, Thread.MIN_PRIORITY + 1));
        worker.start();
    }

    /**
     * Signals any running background indexing job to abort cleanly.
     */
    public void cancel() {
        AtomicBoolean flag = activeCancelFlag.getAndSet(null);
        if (flag != null) {
            flag.set(true);
        }
        clientChunkBuffers.clear();
    }

    public KnowledgeState currentState() {
        return stateRef.get();
    }

    public Map<String, Object> statusSummary() {
        KnowledgeState st = stateRef.get();
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("status", st.status());
        map.put("signature", st.signature());
        map.put("signature_short", ModpackSignature.shortHash(st.signature()));
        map.put("mods_signature_short", ModpackSignature.shortHash(st.modsSignature()));
        map.put("cache_hit", st.cacheHit());
        map.put("built_at_epoch_ms", st.builtAtEpochMs());
        map.put("elapsed_ms", st.elapsedMs());
        map.put("recipe_count", st.recipes().size());
        map.put("book_entry_count", st.books().size());
        map.put("block_count", st.blocks().size());
        map.put("client_enriched", st.clientEnriched());
        map.put("client_recipe_count", st.clientRecipeCount());
        map.put("client_block_color_count", st.clientBlockColorCount());
        map.put("progress", progressMap(st));
        if (st.errorMessage() != null && !st.errorMessage().isBlank()) {
            map.put("error", st.errorMessage());
        }
        return map;
    }

    /**
     * Handles {@code GET /knowledge/recipes/search} without blocking the server tick thread.
     */
    public Map<String, Object> searchRecipes(BridgeState.RecipeSearchRequest request) {
        KnowledgeState st = stateRef.get();
        RecipeIndex.SearchResult result = st.recipes().search(new RecipeIndex.SearchQuery(
                request.q(), request.output(), request.input(), request.type(), request.mod(), request.limit()
        ));
        return recipeSearchBody(st, result);
    }

    /**
     * Skill-facing recipe lookup: accepts a namespaced ID, a bare item path, or an English display
     * name, falling back to free-text matching when no output item matches.
     */
    public Map<String, Object> searchRecipesForSkill(@Nullable String itemQuery, @Nullable String recipeType, int limit) {
        KnowledgeState st = stateRef.get();
        RecipeIndex.ItemLookupResult lookup = st.recipes().lookupItem(itemQuery, recipeType, limit);
        Map<String, Object> body = recipeSearchBody(st, lookup.result());
        body.put("match_mode", lookup.matchMode());
        return body;
    }

    private static Map<String, Object> recipeSearchBody(KnowledgeState st, RecipeIndex.SearchResult result) {
        List<Map<String, Object>> serialized = new ArrayList<>(result.recipes().size());
        for (RecipeIndex.RecipeEntry entry : result.recipes()) {
            serialized.add(RecipeIndex.toEntryMap(entry));
        }
        Map<String, Object> body = envelope(st);
        body.put("total_matches", result.totalMatches());
        body.put("match_count", serialized.size());
        body.put("truncated", result.truncated());
        body.put("recipes", serialized);
        return body;
    }

    /**
     * Handles {@code POST /knowledge/recipes/tree}, optionally querying live {@link UnifiedStorageService} stock.
     */
    public Map<String, Object> buildRecipeTree(BridgeState.RecipeTreeRequest request) {
        KnowledgeState st = stateRef.get();
        if (!"ready".equals(st.status())) {
            Map<String, Object> body = envelope(st);
            body.put("item", RecipeIndex.normalizeItemId(request.item()));
            body.put("count", Math.clamp(request.count() > 0 ? request.count() : 1, 1, RecipeTreeResolver.MAX_COUNT));
            body.put("max_depth", Math.clamp(request.maxDepth() > 0 ? request.maxDepth() : RecipeTreeResolver.DEFAULT_DEPTH,
                    1, maxTreeDepthSupplier.getAsInt()));
            body.put("storage_checked", false);
            body.put("cycle_detected", false);
            body.put("root_available", null);
            body.put("root_missing", Math.clamp(request.count() > 0 ? request.count() : 1, 1, RecipeTreeResolver.MAX_COUNT));
            body.put("root", null);
            body.put("steps", List.of());
            body.put("raw_materials", List.of());
            return body;
        }

        ToIntFunction<String> storageLookup = null;
        if (request.includeStorage()) {
            UnifiedStorageService storage = storageSupplier.get();
            SyntheticPlayer companion = companionSupplier.get();
            if (storage != null) {
                storageLookup = itemId -> {
                    UnifiedStorageService.SearchResponse res = storage.search(
                            companion,
                            new UnifiedStorageService.SearchRequest(itemId, null, null, List.of(), 200)
                    );
                    int exact = 0;
                    for (UnifiedStorageService.SearchMatchEntry m : res.matches()) {
                        if (m.itemId().equalsIgnoreCase(itemId)) {
                            exact += m.count();
                        }
                    }
                    return exact;
                };
            }
        }

        RecipeTreeResolver.TreeResult result = RecipeTreeResolver.resolve(
                st.recipes(),
                new RecipeTreeResolver.TreeRequest(
                        request.item(),
                        request.count(),
                        request.maxDepth(),
                        request.includeStorage(),
                        request.preferredTypes()
                ),
                maxTreeDepthSupplier.getAsInt(),
                storageLookup
        );

        Map<String, Object> body = envelope(st);
        body.putAll(RecipeTreeResolver.toResponseMap(result));
        return body;
    }

    /**
     * Handles {@code GET /knowledge/books/search} without blocking the server tick thread.
     */
    public Map<String, Object> searchBooks(BridgeState.BookSearchRequest request) {
        KnowledgeState st = stateRef.get();
        BookIndex.SearchResult result = st.books().search(new BookIndex.BookSearchQuery(
                request.q(), request.mod(), request.book(), request.source(), request.limit()
        ));
        List<Map<String, Object>> serialized = new ArrayList<>(result.entries().size());
        for (BookIndex.ScoredBook sb : result.entries()) {
            serialized.add(BookIndex.toResultMap(sb));
        }

        Map<String, Object> body = envelope(st);
        body.put("total_matches", result.totalMatches());
        body.put("match_count", serialized.size());
        body.put("truncated", result.truncated());
        body.put("entries", serialized);
        return body;
    }

    /**
     * Handles {@code GET /knowledge/blocks/palette} without blocking the server tick thread.
     */
    public Map<String, Object> queryBlockPalette(BridgeState.BlockPaletteRequest request) {
        KnowledgeState st = stateRef.get();
        BlockPaletteIndex.PaletteResult result = st.blocks().query(new BlockPaletteIndex.PaletteQuery(
                request.color(),
                request.maxDistance(),
                request.hueMin(),
                request.hueMax(),
                request.satMin(),
                request.satMax(),
                request.lightMin(),
                request.lightMax(),
                request.shape(),
                request.tag(),
                request.mod(),
                request.solid(),
                request.q(),
                request.limit()
        ));
        List<Map<String, Object>> serialized = new ArrayList<>(result.blocks().size());
        for (BlockPaletteIndex.ScoredBlock sb : result.blocks()) {
            serialized.add(BlockPaletteIndex.toBlockMap(sb.entry(), sb.distance()));
        }

        Map<String, Object> body = envelope(st);
        body.put("total_matches", result.totalMatches());
        body.put("match_count", serialized.size());
        body.put("truncated", result.truncated());
        body.put("blocks", serialized);
        return body;
    }

    /**
     * Accepts a bounded optional C2S {@link KnowledgeClientSyncPayload} chunk from a real player's
     * Aurelia client module, merging extra JEI/EMI recipes and client-tinted block colors.
     */
    public void acceptClientSyncChunk(ServerPlayer player, KnowledgeClientSyncPayload payload) {
        if (!enabledSupplier.getAsBoolean() || !clientSyncEnabledSupplier.getAsBoolean()) {
            return;
        }
        if (player == null || player instanceof SyntheticPlayer) {
            return;
        }
        if (payload.totalChunks() < 1 || payload.totalChunks() > MAX_CLIENT_CHUNKS
                || payload.chunkIndex() < 0 || payload.chunkIndex() >= payload.totalChunks()) {
            return;
        }

        KnowledgeState current = stateRef.get();
        String expectedModsSig = current.modsSignature();
        if (!expectedModsSig.isEmpty() && !expectedModsSig.equals(payload.clientModsSignature())) {
            LOGGER.debug("Ignoring client knowledge sync from {} due to mods signature mismatch",
                    player.getGameProfile().getName());
            return;
        }
        if (cacheEnabledSupplier.getAsBoolean()
                && !current.signature().isEmpty()
                && current.clientEnriched()
                && cacheStore.hasClientEnrichment(current.signature(), expectedModsSig)) {
            return;
        }

        try {
            byte[] jsonBytes = KnowledgeCacheStore.gunzipBounded(payload.gzippedJson(), MAX_CHUNK_UNCOMPRESSED_BYTES);
            String json = new String(jsonBytes, StandardCharsets.UTF_8);

            PendingChunkBuffer buf = clientChunkBuffers.computeIfAbsent(
                    player.getUUID(),
                    id -> new PendingChunkBuffer(payload.clientModsSignature())
            );
            if (!buf.modsSignature.equals(payload.clientModsSignature())) {
                buf = new PendingChunkBuffer(payload.clientModsSignature());
                clientChunkBuffers.put(player.getUUID(), buf);
            }

            switch (payload.payloadKind()) {
                case KnowledgeClientSyncPayload.KIND_RECIPES -> {
                    List<RecipeIndex.RecipeEntry> recipes = GSON.fromJson(json, RECIPE_LIST_TYPE);
                    if (recipes != null) {
                        for (RecipeIndex.RecipeEntry entry : recipes) {
                            if (buf.extraRecipes.size() >= MAX_CLIENT_RECIPES) {
                                break;
                            }
                            if (entry != null && entry.recipeId() != null && !entry.recipeId().isBlank()) {
                                buf.extraRecipes.add(entry.normalized());
                            }
                        }
                    }
                }
                case KnowledgeClientSyncPayload.KIND_BLOCK_COLORS -> {
                    Map<String, int[]> colors = GSON.fromJson(json, COLOR_MAP_TYPE);
                    if (colors != null) {
                        for (Map.Entry<String, int[]> e : colors.entrySet()) {
                            if (buf.blockColors.size() >= MAX_CLIENT_BLOCK_COLORS) {
                                break;
                            }
                            if (e.getKey() != null && e.getValue() != null && e.getValue().length == 3) {
                                buf.blockColors.put(RecipeIndex.normalizeItemId(e.getKey()), new int[]{
                                        Math.clamp(e.getValue()[0], 0, 255),
                                        Math.clamp(e.getValue()[1], 0, 255),
                                        Math.clamp(e.getValue()[2], 0, 255)
                                });
                            }
                        }
                    }
                }
                case KnowledgeClientSyncPayload.KIND_COMPLETE -> {
                    clientChunkBuffers.remove(player.getUUID());
                    KnowledgeCacheStore.ClientDelta delta = new KnowledgeCacheStore.ClientDelta(
                            ModpackSignature.SCHEMA_VERSION,
                            buf.modsSignature,
                            System.currentTimeMillis(),
                            List.copyOf(buf.extraRecipes),
                            Map.copyOf(buf.blockColors)
                    );
                    mergeOrQueueClientDelta(delta);
                }
                default -> LOGGER.debug("Ignoring unknown client sync chunk kind: {}", payload.payloadKind());
            }
        } catch (Throwable t) {
            LOGGER.debug("Ignoring malformed client knowledge sync chunk from {}: {}",
                    player.getGameProfile().getName(), t.getMessage());
            clientChunkBuffers.remove(player.getUUID());
        }
    }

    private void mergeOrQueueClientDelta(KnowledgeCacheStore.ClientDelta delta) {
        KnowledgeState current = stateRef.get();
        if (!"ready".equals(current.status())) {
            pendingClientDelta.set(delta);
            return;
        }
        int[] counts = new int[2];
        KnowledgeState updated = stateRef.updateAndGet(cur -> {
            if (!"ready".equals(cur.status())) {
                return cur;
            }
            RecipeIndex mergedRecipes = cur.recipes().mergeExtras(delta.extraRecipes());
            BlockPaletteIndex mergedBlocks = cur.blocks().mergeClientColors(delta.blockColors());
            counts[0] = Math.max(0, mergedRecipes.size() - cur.recipes().size());
            counts[1] = delta.blockColors() == null ? 0 : delta.blockColors().size();
            return cur.withClientEnrichment(mergedRecipes, mergedBlocks, counts[0], counts[1]);
        });
        if (!"ready".equals(updated.status())) {
            pendingClientDelta.set(delta);
            return;
        }
        int addedRecipes = counts[0];
        int appliedColors = counts[1];
        if (cacheEnabledSupplier.getAsBoolean() && !updated.signature().isEmpty()) {
            try {
                cacheStore.saveClientDelta(updated.signature(), delta);
            } catch (IOException e) {
                LOGGER.warn("Failed to persist client knowledge delta: {}", e.getMessage());
            }
        }
        LOGGER.info("Applied client knowledge delta (+{} JEI/EMI recipes, {} tinted block colors)",
                addedRecipes, appliedColors);
    }

    private void runIndexJob(
            String signature,
            String modsSignature,
            int modCount,
            int packCount,
            boolean forceRebuild,
            AtomicBoolean cancelFlag
    ) {
        long startMs = System.currentTimeMillis();
        try {
            // 1. Fast disk cache lookup off the server tick thread
            if (!forceRebuild && cacheEnabledSupplier.getAsBoolean()) {
                Optional<KnowledgeCacheStore.CachedSnapshot> cached = cacheStore.load(signature);
                if (cancelFlag.get()) {
                    return;
                }
                if (cached.isPresent()) {
                    KnowledgeCacheStore.CachedSnapshot snap = cached.get();
                    RecipeIndex recipeIndex = new RecipeIndex(snap.recipes());
                    BookIndex bookIndex = new BookIndex(snap.books());
                    BlockPaletteIndex blockIndex = new BlockPaletteIndex(snap.blocks());
                    boolean clientEnriched = false;
                    int clientRecipes = 0;
                    int clientColors = 0;
                    if (snap.clientDelta() != null
                            && modsSignature.equals(snap.clientDelta().clientModsSignature())) {
                        int before = recipeIndex.size();
                        recipeIndex = recipeIndex.mergeExtras(snap.clientDelta().extraRecipes());
                        blockIndex = blockIndex.mergeClientColors(snap.clientDelta().blockColors());
                        clientRecipes = Math.max(0, recipeIndex.size() - before);
                        clientColors = snap.clientDelta().blockColors() != null ? snap.clientDelta().blockColors().size() : 0;
                        clientEnriched = true;
                    }
                    long elapsed = System.currentTimeMillis() - startMs;
                    stateRef.set(new KnowledgeState(
                            "ready",
                            signature,
                            modsSignature,
                            true,
                            snap.meta().builtAtEpochMs(),
                            elapsed,
                            "done",
                            1,
                            1,
                            null,
                            clientEnriched,
                            clientRecipes,
                            clientColors,
                            recipeIndex,
                            bookIndex,
                            blockIndex
                    ));
                    LOGGER.info(
                            "Loaded modpack knowledge cache {} in {}ms (recipes={}, books={}, blocks={}, client_enriched={})",
                            ModpackSignature.shortHash(signature),
                            elapsed,
                            recipeIndex.size(),
                            bookIndex.size(),
                            blockIndex.size(),
                            clientEnriched
                    );
                    applyPendingDeltaIfAny();
                    return;
                }
            }

            // 2. Capture raw recipe & block snapshots in small batches on the server thread
            updateProgress(signature, modsSignature, "recipes", 0, 0);
            List<RecipeIndex.RecipeEntry> capturedRecipes = captureRecipesBatched(cancelFlag);
            if (cancelFlag.get()) {
                return;
            }
            RecipeIndex recipeIndex = new RecipeIndex(capturedRecipes);

            // 3. Capture guidebook resources from server ResourceManager (data/*) on server thread
            updateProgress(signature, modsSignature, "books", 0, 0);
            List<GuidebookParser.RawResource> bookResources = new ArrayList<>();
            captureServerDataBookResources(bookResources, cancelFlag);
            if (cancelFlag.get()) {
                return;
            }

            // 4. Single-pass scan of mod JAR assets/data for guidebooks, en_us langs, and block texture paths
            ModAssetScan assetScan = scanModAssets(cancelFlag);
            if (cancelFlag.get()) {
                return;
            }
            bookResources.addAll(assetScan.guideAndLangResources);
            List<BookIndex.BookEntry> bookEntries = GuidebookParser.parseAll(bookResources);
            BookIndex bookIndex = new BookIndex(bookEntries);
            bookResources.clear(); // Free raw bytes immediately before texture parsing

            // 5. Capture block registry metadata in small batches on the server thread
            updateProgress(signature, modsSignature, "blocks", 0, 0);
            List<RawBlockMeta> rawBlocks = captureBlocksBatched(cancelFlag);
            if (cancelFlag.get()) {
                return;
            }

            // 6. Pure-Java PNG dominant RGB/HSL extraction off the server thread
            List<BlockPaletteIndex.BlockEntry> blockEntries = new ArrayList<>(rawBlocks.size());
            int totalBlocks = rawBlocks.size();
            for (int i = 0; i < totalBlocks; i++) {
                if (cancelFlag.get()) {
                    return;
                }
                if (i % 200 == 0) {
                    updateProgress(signature, modsSignature, "blocks", i, totalBlocks);
                }
                RawBlockMeta raw = rawBlocks.get(i);
                int[] rgb = TextureColorExtractor.extractBlockTextureRgb(raw.blockId, assetScan::loadAssetBytes);
                String colorSource;
                if (rgb != null) {
                    colorSource = BlockPaletteIndex.COLOR_SOURCE_TEXTURE;
                } else {
                    rgb = TextureColorExtractor.unpackRgb(raw.mapColorRgb);
                    colorSource = BlockPaletteIndex.COLOR_SOURCE_MAP_COLOR;
                }
                double[] hsl = TextureColorExtractor.rgbToHsl(rgb[0], rgb[1], rgb[2]);
                String hex = TextureColorExtractor.rgbToHex(rgb[0], rgb[1], rgb[2]);
                blockEntries.add(new BlockPaletteIndex.BlockEntry(
                        raw.blockId,
                        raw.modId,
                        raw.displayName,
                        raw.shapeClass,
                        raw.tags,
                        raw.stateProperties,
                        raw.luminance,
                        raw.occludes,
                        raw.solid,
                        rgb,
                        hex,
                        hsl,
                        colorSource
                ));
            }
            BlockPaletteIndex blockIndex = new BlockPaletteIndex(blockEntries);

            // 7. Persist atomically to disk cache
            long builtAt = System.currentTimeMillis();
            if (cacheEnabledSupplier.getAsBoolean()) {
                updateProgress(signature, modsSignature, "saving", 1, 1);
                KnowledgeCacheStore.CacheMeta meta = new KnowledgeCacheStore.CacheMeta(
                        ModpackSignature.SCHEMA_VERSION,
                        signature,
                        modsSignature,
                        builtAt,
                        modCount,
                        packCount,
                        recipeIndex.size(),
                        bookIndex.size(),
                        blockIndex.size()
                );
                try {
                    cacheStore.save(meta, recipeIndex.entries(), bookIndex.entries(), blockIndex.entries());
                } catch (IOException e) {
                    LOGGER.warn("Failed to persist modpack knowledge cache {}: {}",
                            ModpackSignature.shortHash(signature), e.getMessage());
                }
            }

            long elapsed = System.currentTimeMillis() - startMs;
            stateRef.set(new KnowledgeState(
                    "ready",
                    signature,
                    modsSignature,
                    false,
                    builtAt,
                    elapsed,
                    "done",
                    totalBlocks,
                    totalBlocks,
                    null,
                    false,
                    0,
                    0,
                    recipeIndex,
                    bookIndex,
                    blockIndex
            ));
            LOGGER.info(
                    "Built modpack knowledge index {} in {}ms (recipes={}, books={}, blocks={}, texture_colors={})",
                    ModpackSignature.shortHash(signature),
                    elapsed,
                    recipeIndex.size(),
                    bookIndex.size(),
                    blockIndex.size(),
                    blockIndex.entries().stream().filter(b -> BlockPaletteIndex.COLOR_SOURCE_TEXTURE.equals(b.colorSource())).count()
            );
            applyPendingDeltaIfAny();
        } catch (Throwable t) {
            if (cancelFlag.get()) {
                return;
            }
            long elapsed = System.currentTimeMillis() - startMs;
            LOGGER.error("Modpack knowledge indexing failed for " + ModpackSignature.shortHash(signature), t);
            stateRef.set(KnowledgeState.error(signature, modsSignature, elapsed,
                    t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
    }

    private void applyPendingDeltaIfAny() {
        KnowledgeCacheStore.ClientDelta pending = pendingClientDelta.getAndSet(null);
        if (pending != null) {
            mergeOrQueueClientDelta(pending);
        }
    }

    private List<RecipeIndex.RecipeEntry> captureRecipesBatched(AtomicBoolean cancelFlag) throws Exception {
        List<RecipeHolder<?>> allHolders = runOnServer(() -> new ArrayList<>(server.getRecipeManager().getRecipes()));
        List<RecipeIndex.RecipeEntry> out = new ArrayList<>(allHolders.size());
        RegistryAccess registryAccess = server.registryAccess();

        for (int start = 0; start < allHolders.size(); start += CAPTURE_BATCH_SIZE) {
            if (cancelFlag.get() || !server.isRunning()) {
                return List.of();
            }
            int from = start;
            int to = Math.min(allHolders.size(), start + CAPTURE_BATCH_SIZE);
            List<RecipeIndex.RecipeEntry> batch = runOnServer(() -> {
                List<RecipeIndex.RecipeEntry> part = new ArrayList<>(to - from);
                for (int i = from; i < to; i++) {
                    RecipeIndex.RecipeEntry extracted = extractRecipeSafely(allHolders.get(i), registryAccess);
                    if (extracted != null) {
                        part.add(extracted);
                    }
                }
                return part;
            });
            out.addAll(batch);
            Thread.yield();
        }
        return out;
    }

    @Nullable
    private static RecipeIndex.RecipeEntry extractRecipeSafely(RecipeHolder<?> holder, RegistryAccess registryAccess) {
        try {
            Recipe<?> recipe = holder.value();
            List<ItemStack> results = extractResultStacks(recipe, registryAccess);
            if (results.isEmpty()) {
                return null;
            }
            ItemStack primary = results.get(0);
            ResourceLocation typeKey = BuiltInRegistries.RECIPE_TYPE.getKey(recipe.getType());
            String typeId = typeKey != null ? typeKey.toString() : "unknown";
            String recipeId = holder.id().toString();
            String modId = holder.id().getNamespace();
            String displayName = primary.getHoverName().getString();

            Map<String, MutableIngredient> collapsed = new LinkedHashMap<>();
            for (Ingredient ingredient : recipe.getIngredients()) {
                if (ingredient == null || ingredient.isEmpty()) {
                    continue;
                }
                List<String> tagIds = new ArrayList<>();
                try {
                    for (Ingredient.Value val : ingredient.getValues()) {
                        if (val instanceof Ingredient.TagValue tv) {
                            tagIds.add(tv.tag().location().toString());
                        }
                    }
                } catch (Throwable ignored) {
                }

                List<String> itemIds = new ArrayList<>();
                try {
                    ItemStack[] stacks = ingredient.getItems();
                    for (ItemStack st : stacks) {
                        if (st != null && !st.isEmpty()) {
                            ResourceLocation k = BuiltInRegistries.ITEM.getKey(st.getItem());
                            if (k != null) {
                                itemIds.add(k.toString());
                                if (itemIds.size() >= RecipeIndex.MAX_ITEMS_PER_INGREDIENT) {
                                    break;
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (itemIds.isEmpty() && tagIds.isEmpty()) {
                    continue;
                }
                String sigKey = String.join(",", tagIds) + "|" + String.join(",", itemIds);
                MutableIngredient agg = collapsed.computeIfAbsent(sigKey, k -> new MutableIngredient(itemIds, tagIds));
                agg.count++;
            }

            List<RecipeIndex.RecipeIngredient> ingredients = new ArrayList<>(collapsed.size());
            for (MutableIngredient mi : collapsed.values()) {
                ingredients.add(new RecipeIndex.RecipeIngredient(mi.items, mi.tags, mi.count));
            }

            Map<String, Integer> outputsByItem = new LinkedHashMap<>();
            for (ItemStack result : results) {
                ResourceLocation outKey = BuiltInRegistries.ITEM.getKey(result.getItem());
                if (outKey != null) {
                    outputsByItem.merge(outKey.toString(), Math.max(1, result.getCount()), Math::max);
                }
            }
            if (outputsByItem.isEmpty()) {
                return null;
            }
            List<RecipeIndex.RecipeOutput> outputs = new ArrayList<>(outputsByItem.size());
            for (Map.Entry<String, Integer> e : outputsByItem.entrySet()) {
                outputs.add(new RecipeIndex.RecipeOutput(e.getKey(), e.getValue()));
            }

            return new RecipeIndex.RecipeEntry(
                    recipeId,
                    typeId,
                    modId,
                    List.copyOf(outputs),
                    ingredients,
                    RecipeIndex.SOURCE_RECIPE_MANAGER,
                    displayName
            );
        } catch (Throwable t) {
            LOGGER.debug("Skipping recipe {} during indexing: {}", holder.id(), t.getMessage());
            return null;
        }
    }

    private static List<ItemStack> extractResultStacks(Recipe<?> recipe, RegistryAccess registryAccess) {
        try {
            ItemStack direct = recipe.getResultItem(registryAccess);
            if (direct != null && !direct.isEmpty()) {
                return List.of(direct.copy());
            }
        } catch (Throwable ignored) {
        }
        try {
            List<Object> reflected = RecipeOutputReflector.collect(
                    recipe,
                    registryAccess,
                    value -> value instanceof ItemStack || value instanceof Item || value instanceof Block
            );
            if (reflected.isEmpty()) {
                return List.of();
            }
            List<ItemStack> results = new ArrayList<>(reflected.size());
            for (Object value : reflected) {
                ItemStack stack;
                if (value instanceof ItemStack s) {
                    stack = s;
                } else if (value instanceof Item item) {
                    stack = new ItemStack(item);
                } else if (value instanceof Block block) {
                    stack = new ItemStack(block.asItem());
                } else {
                    continue;
                }
                if (!stack.isEmpty()) {
                    results.add(stack.copy());
                }
                if (results.size() >= 16) {
                    break;
                }
            }
            return List.copyOf(results);
        } catch (Throwable t) {
            LOGGER.debug("Reflective result extraction failed for recipe {}: {}", recipe, t.getMessage());
            return List.of();
        }
    }

    private void captureServerDataBookResources(List<GuidebookParser.RawResource> out, AtomicBoolean cancelFlag)
            throws Exception {
        List<GuidebookParser.RawResource> captured = runOnServer(() -> {
            List<GuidebookParser.RawResource> list = new ArrayList<>();
            ResourceManager rm = server.getResourceManager();
            collectFromResourceManager(rm, "patchouli_books", ".json", list);
            collectFromResourceManager(rm, "modonomicon", ".json", list);
            return list;
        });
        if (!cancelFlag.get()) {
            out.addAll(captured);
        }
    }

    private static void collectFromResourceManager(
            ResourceManager rm,
            String baseDir,
            String suffix,
            List<GuidebookParser.RawResource> out
    ) {
        try {
            Map<ResourceLocation, Resource> found = rm.listResources(baseDir, rl -> rl.getPath().endsWith(suffix));
            for (Map.Entry<ResourceLocation, Resource> e : found.entrySet()) {
                try (InputStream in = e.getValue().open()) {
                    byte[] bytes = readBounded(in, MAX_RESOURCE_FILE_BYTES);
                    if (bytes != null) {
                        out.add(new GuidebookParser.RawResource(
                                "data/" + e.getKey().getNamespace() + "/" + e.getKey().getPath(),
                                bytes
                        ));
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private ModAssetScan scanModAssets(AtomicBoolean cancelFlag) {
        Map<String, Path> assetIndex = new HashMap<>();
        List<GuidebookParser.RawResource> guideAndLang = new ArrayList<>();

        List<IModFileInfo> modFiles;
        try {
            modFiles = ModList.get().getModFiles();
        } catch (Throwable t) {
            return new ModAssetScan(assetIndex, guideAndLang);
        }

        for (IModFileInfo info : modFiles) {
            if (cancelFlag.get()) {
                break;
            }
            IModFile modFile = info.getFile();
            if (modFile == null) {
                continue;
            }
            walkRoot(modFile, "assets", true, assetIndex, guideAndLang, cancelFlag);
            walkRoot(modFile, "data", false, assetIndex, guideAndLang, cancelFlag);
        }
        return new ModAssetScan(assetIndex, guideAndLang);
    }

    private static void walkRoot(
            IModFile modFile,
            String topDir,
            boolean isAssets,
            Map<String, Path> assetIndex,
            List<GuidebookParser.RawResource> guideAndLang,
            AtomicBoolean cancelFlag
    ) {
        Path root;
        try {
            root = modFile.findResource(topDir);
        } catch (Throwable ignored) {
            return;
        }
        if (root == null || !Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile).forEach(file -> {
                if (cancelFlag.get()) {
                    return;
                }
                String rel = root.relativize(file).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                String fullPath = topDir + "/" + rel;
                if (isAssets) {
                    // Index blockstates, models, and block textures for RGB/HSL extraction
                    if (rel.contains("/blockstates/") && rel.endsWith(".json")
                            || rel.contains("/models/") && rel.endsWith(".json")
                            || rel.contains("/textures/") && rel.endsWith(".png")) {
                        assetIndex.putIfAbsent(fullPath, file);
                    }
                    // Capture en_us langs, Patchouli asset pages, and GuideME markdown guides
                    if (rel.endsWith("/lang/en_us.json")
                            || (rel.contains("/patchouli_books/") && rel.endsWith(".json"))
                            || ((rel.contains("/guides/") || rel.contains("/ae2guide/")) && rel.endsWith(".md"))) {
                        readIntoList(fullPath, file, guideAndLang);
                    }
                } else if ((rel.contains("/patchouli_books/") || rel.contains("/modonomicon/books/"))
                        && rel.endsWith(".json")) {
                    readIntoList(fullPath, file, guideAndLang);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void readIntoList(String logicalPath, Path file, List<GuidebookParser.RawResource> out) {
        try {
            long size = Files.size(file);
            if (size <= 0 || size > MAX_RESOURCE_FILE_BYTES) {
                return;
            }
            out.add(new GuidebookParser.RawResource(logicalPath, Files.readAllBytes(file)));
        } catch (Throwable ignored) {
        }
    }

    private List<RawBlockMeta> captureBlocksBatched(AtomicBoolean cancelFlag) throws Exception {
        List<Map.Entry<ResourceKey<Block>, Block>> allBlocks = runOnServer(
                () -> new ArrayList<>(BuiltInRegistries.BLOCK.entrySet())
        );
        List<RawBlockMeta> out = new ArrayList<>(allBlocks.size());

        for (int start = 0; start < allBlocks.size(); start += CAPTURE_BATCH_SIZE) {
            if (cancelFlag.get() || !server.isRunning()) {
                return List.of();
            }
            int from = start;
            int to = Math.min(allBlocks.size(), start + CAPTURE_BATCH_SIZE);
            List<RawBlockMeta> batch = runOnServer(() -> {
                List<RawBlockMeta> part = new ArrayList<>(to - from);
                for (int i = from; i < to; i++) {
                    Map.Entry<ResourceKey<Block>, Block> entry = allBlocks.get(i);
                    RawBlockMeta meta = extractBlockMetaSafely(entry.getKey().location(), entry.getValue());
                    if (meta != null) {
                        part.add(meta);
                    }
                }
                return part;
            });
            out.addAll(batch);
            Thread.yield();
        }
        return out;
    }

    @Nullable
    private static RawBlockMeta extractBlockMetaSafely(ResourceLocation key, Block block) {
        try {
            BlockState state = block.defaultBlockState();
            String blockId = key.toString();
            String modId = key.getNamespace();
            String displayName = block.getName().getString();

            TreeSet<String> tags = new TreeSet<>();
            state.getTags().forEach(t -> tags.add(t.location().toString()));

            Map<String, String> stateProps = new TreeMap<>();
            for (Property<?> prop : state.getProperties()) {
                stateProps.put(prop.getName(), formatPropertyValue(state, prop));
            }

            int luminance = 0;
            boolean occludes = false;
            boolean solid = false;
            int mapColorRgb = 0x808080;
            List<double[]> aabbs = List.of();
            boolean shapeEmpty = true;

            try {
                luminance = state.getLightEmission();
            } catch (Throwable ignored) {
            }
            try {
                occludes = state.canOcclude();
                solid = state.blocksMotion();
            } catch (Throwable ignored) {
            }
            try {
                mapColorRgb = block.defaultMapColor().col & 0xFFFFFF;
            } catch (Throwable ignored) {
            }
            try {
                VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                shapeEmpty = shape.isEmpty();
                if (!shapeEmpty) {
                    List<AABB> boxes = shape.toAabbs();
                    List<double[]> coords = new ArrayList<>(boxes.size());
                    for (AABB box : boxes) {
                        coords.add(new double[]{box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ});
                    }
                    aabbs = coords;
                }
            } catch (Throwable ignored) {
            }

            String shapeClass = BlockPaletteIndex.classifyShape(aabbs, solid, shapeEmpty);
            return new RawBlockMeta(
                    blockId,
                    modId,
                    displayName,
                    shapeClass,
                    List.copyOf(tags),
                    Map.copyOf(stateProps),
                    luminance,
                    occludes,
                    solid,
                    mapColorRgb
            );
        } catch (Throwable t) {
            LOGGER.debug("Skipping block {} during palette indexing: {}", key, t.getMessage());
            return null;
        }
    }

    private static <T extends Comparable<T>> String formatPropertyValue(BlockState state, Property<T> prop) {
        return prop.getName(state.getValue(prop));
    }

    private <T> T runOnServer(Supplier<T> task) throws Exception {
        if (server.isSameThread()) {
            return task.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        server.execute(() -> {
            try {
                future.complete(task.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        while (true) {
            if (!server.isRunning()) {
                throw new IllegalStateException("Server stopped during knowledge capture");
            }
            AtomicBoolean active = activeCancelFlag.get();
            if (active != null && active.get()) {
                throw new InterruptedException("Knowledge indexing cancelled");
            }
            try {
                return future.get(250, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
                // Poll cancellation cleanly without blocking shutdown
            }
        }
    }

    private void updateProgress(String signature, String modsSignature, String phase, int current, int total) {
        stateRef.set(KnowledgeState.building(signature, modsSignature, phase, current, total));
    }

    private static List<String> collectModEntries() {
        List<String> out = new ArrayList<>();
        try {
            for (IModInfo info : ModList.get().getMods()) {
                out.add(info.getModId() + "=" + info.getVersion().toString());
            }
        } catch (Throwable ignored) {
        }
        out.sort(String::compareTo);
        return out;
    }

    private List<String> collectEnabledPackIds() {
        List<String> out = new ArrayList<>();
        try {
            Collection<String> selected = server.getPackRepository().getSelectedIds();
            if (selected != null) {
                out.addAll(selected);
            }
        } catch (Throwable ignored) {
        }
        out.sort(String::compareTo);
        return out;
    }

    private static Map<String, Object> envelope(KnowledgeState st) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", true);
        map.put("index_status", st.status());
        map.put("signature", st.signature());
        map.put("cache_hit", st.cacheHit());
        map.put("progress", progressMap(st));
        return map;
    }

    private static Map<String, Object> progressMap(KnowledgeState st) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("phase", st.progressPhase());
        p.put("current", st.progressCurrent());
        p.put("total", st.progressTotal());
        return p;
    }

    @Nullable
    private static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        byte[] bytes = in.readNBytes(maxBytes + 1);
        return bytes.length > maxBytes ? null : bytes;
    }

    private static final class MutableIngredient {
        final List<String> items;
        final List<String> tags;
        int count = 0;

        MutableIngredient(List<String> items, List<String> tags) {
            this.items = items;
            this.tags = tags;
        }
    }

    private static final class ModAssetScan {
        final Map<String, Path> assetIndex;
        final List<GuidebookParser.RawResource> guideAndLangResources;

        ModAssetScan(Map<String, Path> assetIndex, List<GuidebookParser.RawResource> guideAndLangResources) {
            this.assetIndex = assetIndex;
            this.guideAndLangResources = guideAndLangResources;
        }

        @Nullable
        byte[] loadAssetBytes(String logicalPath) {
            Path p = assetIndex.get(logicalPath.toLowerCase(Locale.ROOT));
            if (p == null) {
                return null;
            }
            try {
                long size = Files.size(p);
                if (size <= 0 || size > MAX_RESOURCE_FILE_BYTES) {
                    return null;
                }
                return Files.readAllBytes(p);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static final class PendingChunkBuffer {
        final String modsSignature;
        final List<RecipeIndex.RecipeEntry> extraRecipes = new ArrayList<>();
        final Map<String, int[]> blockColors = new LinkedHashMap<>();

        PendingChunkBuffer(String modsSignature) {
            this.modsSignature = modsSignature;
        }
    }

    private record RawBlockMeta(
            String blockId,
            String modId,
            String displayName,
            String shapeClass,
            List<String> tags,
            Map<String, String> stateProperties,
            int luminance,
            boolean occludes,
            boolean solid,
            int mapColorRgb
    ) {
    }

    public record KnowledgeState(
            String status,
            String signature,
            String modsSignature,
            boolean cacheHit,
            long builtAtEpochMs,
            long elapsedMs,
            String progressPhase,
            int progressCurrent,
            int progressTotal,
            @Nullable String errorMessage,
            boolean clientEnriched,
            int clientRecipeCount,
            int clientBlockColorCount,
            RecipeIndex recipes,
            BookIndex books,
            BlockPaletteIndex blocks
    ) {
        static KnowledgeState idle() {
            return new KnowledgeState("idle", "", "", false, 0L, 0L, "idle", 0, 0, null,
                    false, 0, 0, RecipeIndex.empty(), BookIndex.empty(), BlockPaletteIndex.empty());
        }

        static KnowledgeState disabled() {
            return new KnowledgeState("disabled", "", "", false, 0L, 0L, "disabled", 0, 0, null,
                    false, 0, 0, RecipeIndex.empty(), BookIndex.empty(), BlockPaletteIndex.empty());
        }

        static KnowledgeState building(String signature, String modsSignature, String phase, int current, int total) {
            return new KnowledgeState("building", signature, modsSignature, false, 0L, 0L, phase, current, total, null,
                    false, 0, 0, RecipeIndex.empty(), BookIndex.empty(), BlockPaletteIndex.empty());
        }

        static KnowledgeState error(String signature, String modsSignature, long elapsedMs, String errorMessage) {
            return new KnowledgeState("error", signature, modsSignature, false, 0L, elapsedMs, "error", 0, 0, errorMessage,
                    false, 0, 0, RecipeIndex.empty(), BookIndex.empty(), BlockPaletteIndex.empty());
        }

        KnowledgeState withClientEnrichment(
                RecipeIndex mergedRecipes,
                BlockPaletteIndex mergedBlocks,
                int addedRecipes,
                int appliedColors
        ) {
            return new KnowledgeState(
                    status, signature, modsSignature, cacheHit, builtAtEpochMs, elapsedMs,
                    progressPhase, progressCurrent, progressTotal, errorMessage,
                    true, clientRecipeCount + addedRecipes, Math.max(clientBlockColorCount, appliedColors),
                    mergedRecipes, books, mergedBlocks
            );
        }
    }
}

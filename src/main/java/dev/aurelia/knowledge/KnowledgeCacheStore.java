package dev.aurelia.knowledge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Atomic gzipped JSON on-disk cache for modpack knowledge snapshots, stored under
 * {@code <cacheRoot>/<signature>/}. Falls back safely on any corruption or version mismatch.
 * Pure Java with no Minecraft runtime dependencies.
 */
public final class KnowledgeCacheStore {

    public static final String META_FILE = "meta.json";
    public static final String RECIPES_FILE = "recipes.json.gz";
    public static final String BOOKS_FILE = "books.json.gz";
    public static final String BLOCKS_FILE = "blocks.json.gz";
    public static final String CLIENT_DELTA_FILE = "client_delta.json.gz";

    private static final Logger LOGGER = Logger.getLogger("aurelia-knowledge-cache");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Type RECIPE_LIST_TYPE = new TypeToken<List<RecipeIndex.RecipeEntry>>() {}.getType();
    private static final Type BOOK_LIST_TYPE = new TypeToken<List<BookIndex.BookEntry>>() {}.getType();
    private static final Type BLOCK_LIST_TYPE = new TypeToken<List<BlockPaletteIndex.BlockEntry>>() {}.getType();

    private final Path cacheRoot;

    public KnowledgeCacheStore(Path cacheRoot) {
        this.cacheRoot = cacheRoot;
    }

    public Path signatureDir(String signature) {
        return cacheRoot.resolve(signature);
    }

    /**
     * Loads and validates a cached knowledge snapshot for {@code expectedSignature}.
     * Returns {@link Optional#empty()} on cache miss, schema mismatch, or any corruption.
     */
    public Optional<CachedSnapshot> load(String expectedSignature) {
        Path dir = signatureDir(expectedSignature);
        Path metaPath = dir.resolve(META_FILE);
        Path recipesPath = dir.resolve(RECIPES_FILE);
        Path booksPath = dir.resolve(BOOKS_FILE);
        Path blocksPath = dir.resolve(BLOCKS_FILE);

        if (!Files.isRegularFile(metaPath)
                || !Files.isRegularFile(recipesPath)
                || !Files.isRegularFile(booksPath)
                || !Files.isRegularFile(blocksPath)) {
            return Optional.empty();
        }

        try {
            String metaJson = Files.readString(metaPath, StandardCharsets.UTF_8);
            CacheMeta meta = GSON.fromJson(metaJson, CacheMeta.class);
            if (meta == null
                    || meta.schemaVersion != ModpackSignature.SCHEMA_VERSION
                    || !expectedSignature.equals(meta.signature)) {
                return Optional.empty();
            }

            List<RecipeIndex.RecipeEntry> recipes = readGzipJson(recipesPath, RECIPE_LIST_TYPE);
            List<BookIndex.BookEntry> books = readGzipJson(booksPath, BOOK_LIST_TYPE);
            List<BlockPaletteIndex.BlockEntry> blocks = readGzipJson(blocksPath, BLOCK_LIST_TYPE);
            if (recipes == null || books == null || blocks == null) {
                LOGGER.log(Level.WARNING, "Knowledge cache for {0} contained null sections; rebuilding",
                        ModpackSignature.shortHash(expectedSignature));
                return Optional.empty();
            }

            ClientDelta delta = loadClientDelta(expectedSignature).orElse(null);
            return Optional.of(new CachedSnapshot(meta, recipes, books, blocks, delta));
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Corrupted knowledge cache for " + ModpackSignature.shortHash(expectedSignature)
                    + "; falling back to rebuild", t);
            return Optional.empty();
        }
    }

    /**
     * Atomically persists the base knowledge index snapshot for {@code meta.signature}.
     */
    public void save(
            CacheMeta meta,
            List<RecipeIndex.RecipeEntry> recipes,
            List<BookIndex.BookEntry> books,
            List<BlockPaletteIndex.BlockEntry> blocks
    ) throws IOException {
        Path dir = signatureDir(meta.signature);
        Files.createDirectories(dir);

        writeGzipJsonAtomic(dir.resolve(RECIPES_FILE), recipes);
        writeGzipJsonAtomic(dir.resolve(BOOKS_FILE), books);
        writeGzipJsonAtomic(dir.resolve(BLOCKS_FILE), blocks);
        // Write meta.json last as the commit marker so partial writes never pass as valid cache hits
        writeTextAtomic(dir.resolve(META_FILE), GSON.toJson(meta));
    }

    /**
     * Loads the optional client enrichment delta overlay for {@code signature}.
     * Ignores corruption cleanly without discarding the base server cache.
     */
    public Optional<ClientDelta> loadClientDelta(String signature) {
        Path path = signatureDir(signature).resolve(CLIENT_DELTA_FILE);
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        try {
            ClientDelta delta = readGzipJson(path, ClientDelta.class);
            if (delta == null || delta.schemaVersion != ModpackSignature.SCHEMA_VERSION) {
                return Optional.empty();
            }
            return Optional.of(delta);
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Ignoring corrupted client delta cache for " + ModpackSignature.shortHash(signature), t);
            return Optional.empty();
        }
    }

    /**
     * Atomically saves the client enrichment delta overlay for {@code signature}.
     */
    public void saveClientDelta(String signature, ClientDelta delta) throws IOException {
        Path dir = signatureDir(signature);
        Files.createDirectories(dir);
        writeGzipJsonAtomic(dir.resolve(CLIENT_DELTA_FILE), delta);
    }

    public boolean hasClientEnrichment(String signature, String modsSignature) {
        return loadClientDelta(signature)
                .map(d -> modsSignature != null && modsSignature.equals(d.clientModsSignature))
                .orElse(false);
    }

    /**
     * Safely decompresses a bounded gzip payload (defending against zip-bomb packets).
     */
    public static byte[] gunzipBounded(byte[] compressed, int maxUncompressedBytes) throws IOException {
        if (compressed == null || compressed.length == 0) {
            return new byte[0];
        }
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int read;
            while ((read = in.read(buf)) >= 0) {
                total += read;
                if (total > maxUncompressedBytes) {
                    throw new IOException("Decompressed payload exceeds safety limit of " + maxUncompressedBytes + " bytes");
                }
                out.write(buf, 0, read);
            }
            return out.toByteArray();
        }
    }

    /**
     * Compresses UTF-8 bytes into gzip format.
     */
    public static byte[] gzipBytes(byte[] raw) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(raw);
        }
        return out.toByteArray();
    }

    private static <T> @Nullable T readGzipJson(Path path, Type type) throws IOException {
        try (InputStream raw = Files.newInputStream(path);
             GZIPInputStream gzip = new GZIPInputStream(raw);
             BufferedReader reader = new BufferedReader(new InputStreamReader(gzip, StandardCharsets.UTF_8))) {
            return GSON.fromJson(reader, type);
        }
    }

    private static void writeGzipJsonAtomic(Path target, Object value) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp." + UUID.randomUUID());
        try {
            try (BufferedWriter writer = new BufferedWriter(
                    new OutputStreamWriter(new GZIPOutputStream(Files.newOutputStream(tmp)), StandardCharsets.UTF_8))) {
                GSON.toJson(value, writer);
            }
            atomicMove(tmp, target);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    private static void writeTextAtomic(Path target, String content) throws IOException {
        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp." + UUID.randomUUID());
        try {
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            atomicMove(tmp, target);
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
            }
        }
    }

    private static void atomicMove(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public record CacheMeta(
            int schemaVersion,
            String signature,
            String modsSignature,
            long builtAtEpochMs,
            int modCount,
            int packCount,
            int recipeCount,
            int bookEntryCount,
            int blockCount
    ) {
    }

    public record ClientDelta(
            int schemaVersion,
            String clientModsSignature,
            long updatedAtEpochMs,
            List<RecipeIndex.RecipeEntry> extraRecipes,
            Map<String, int[]> blockColors
    ) {
    }

    public record CachedSnapshot(
            CacheMeta meta,
            List<RecipeIndex.RecipeEntry> recipes,
            List<BookIndex.BookEntry> books,
            List<BlockPaletteIndex.BlockEntry> blocks,
            @Nullable ClientDelta clientDelta
    ) {
    }
}

package dev.aurelia.client;

import com.google.gson.Gson;
import dev.aurelia.config.AureliaConfig;
import dev.aurelia.knowledge.KnowledgeCacheStore;
import dev.aurelia.knowledge.ModpackSignature;
import dev.aurelia.knowledge.RecipeIndex;
import dev.aurelia.knowledge.TextureColorExtractor;
import dev.aurelia.network.KnowledgeClientSyncPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dist-isolated optional client enrichment bridge for {@code m08-modpack-knowledge-indexer}.
 * Safely probes JEI/EMI via {@code ModList}-guarded reflection and samples client resource-pack
 * textures and {@link BlockColors} tints, transmitting capped gzipped deltas over the optional
 * C2S {@link KnowledgeClientSyncPayload} channel.
 */
public final class ClientKnowledgeBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-knowledge-client");
    private static final Gson GSON = new Gson();
    private static final int MAX_RECIPE_SYNC = 2048;
    private static final int MAX_BLOCK_COLOR_SYNC = 4096;
    private static final int RECIPES_PER_CHUNK = 150;
    private static final int COLORS_PER_CHUNK = 512;
    private static final int MAX_ASSET_BYTES = 256 * 1024;
    private static final long INITIAL_DELAY_MS = 3000L;

    private static volatile String lastAttemptedModsSignature = "";
    private static final AtomicBoolean syncInFlight = new AtomicBoolean(false);
    private static final AtomicBoolean cancelled = new AtomicBoolean(false);

    private ClientKnowledgeBridge() {
    }

    public static void onClientLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        if (!AureliaConfig.resolvedKnowledgeEnabled() || !AureliaConfig.resolvedKnowledgeClientSyncEnabled()) {
            return;
        }
        String modsSignature = computeClientModsSignature();
        if (modsSignature.equals(lastAttemptedModsSignature) || !syncInFlight.compareAndSet(false, true)) {
            return;
        }
        lastAttemptedModsSignature = modsSignature;
        cancelled.set(false);

        Thread worker = new Thread(() -> runSync(modsSignature), "aurelia-knowledge-client-sync");
        worker.setDaemon(true);
        worker.setPriority(Math.min(Thread.NORM_PRIORITY, Thread.MIN_PRIORITY + 1));
        worker.start();
    }

    public static void onClientLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        cancelled.set(true);
        lastAttemptedModsSignature = "";
    }

    private static void runSync(String modsSignature) {
        try {
            Thread.sleep(INITIAL_DELAY_MS);
            if (cancelled.get()) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }

            Boolean hasChannel = runOnClientThread(mc, () -> {
                ClientPacketListener listener = mc.getConnection();
                return listener != null && listener.hasChannel(KnowledgeClientSyncPayload.TYPE);
            });
            if (!Boolean.TRUE.equals(hasChannel) || cancelled.get()) {
                return;
            }

            // 1. Probe EMI / JEI via reflection with zero compileOnly dependencies
            List<RecipeIndex.RecipeEntry> extraRecipes = new ArrayList<>();
            probeEmiRecipes(extraRecipes);
            if (extraRecipes.size() < MAX_RECIPE_SYNC) {
                probeJeiRecipes(extraRecipes);
            }

            // 2. Sample client-tinted blocks and resource-pack textures
            Map<String, Integer> tintedBlocks = runOnClientThread(mc, () -> collectBlockTints(mc));
            Map<String, int[]> sampledColors = sampleClientBlockColors(mc.getResourceManager(), tintedBlocks);

            if (cancelled.get()) {
                return;
            }

            // 3. Build capped gzipped chunks
            List<PendingChunk> chunks = new ArrayList<>();
            for (int i = 0; i < extraRecipes.size(); i += RECIPES_PER_CHUNK) {
                int end = Math.min(extraRecipes.size(), i + RECIPES_PER_CHUNK);
                byte[] gz = KnowledgeCacheStore.gzipBytes(
                        GSON.toJson(extraRecipes.subList(i, end)).getBytes(StandardCharsets.UTF_8)
                );
                if (gz.length <= KnowledgeClientSyncPayload.MAX_CHUNK_BYTES) {
                    chunks.add(new PendingChunk(KnowledgeClientSyncPayload.KIND_RECIPES, gz));
                }
            }

            List<Map.Entry<String, int[]>> colorEntries = new ArrayList<>(sampledColors.entrySet());
            for (int i = 0; i < colorEntries.size(); i += COLORS_PER_CHUNK) {
                int end = Math.min(colorEntries.size(), i + COLORS_PER_CHUNK);
                Map<String, int[]> slice = new LinkedHashMap<>();
                for (int j = i; j < end; j++) {
                    slice.put(colorEntries.get(j).getKey(), colorEntries.get(j).getValue());
                }
                byte[] gz = KnowledgeCacheStore.gzipBytes(
                        GSON.toJson(slice).getBytes(StandardCharsets.UTF_8)
                );
                if (gz.length <= KnowledgeClientSyncPayload.MAX_CHUNK_BYTES) {
                    chunks.add(new PendingChunk(KnowledgeClientSyncPayload.KIND_BLOCK_COLORS, gz));
                }
            }

            if (chunks.isEmpty()) {
                return;
            }

            // Reserve final marker chunk (cap total chunks at 16 to match server validation)
            if (chunks.size() > 15) {
                chunks = new ArrayList<>(chunks.subList(0, 15));
            }
            chunks.add(new PendingChunk(
                    KnowledgeClientSyncPayload.KIND_COMPLETE,
                    KnowledgeCacheStore.gzipBytes("{}".getBytes(StandardCharsets.UTF_8))
            ));

            List<PendingChunk> finalChunks = chunks;
            int total = finalChunks.size();
            runOnClientThread(mc, () -> {
                ClientPacketListener listener = mc.getConnection();
                if (listener == null || !listener.hasChannel(KnowledgeClientSyncPayload.TYPE)) {
                    return false;
                }
                for (int i = 0; i < total; i++) {
                    PendingChunk c = finalChunks.get(i);
                    PacketDistributor.sendToServer(new KnowledgeClientSyncPayload(
                            modsSignature, i, total, c.kind, c.gzipped
                    ));
                }
                return true;
            });

            LOGGER.info("Sent optional client knowledge sync ({} recipes, {} block colors, {} chunks)",
                    extraRecipes.size(), sampledColors.size(), total);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            LOGGER.debug("Skipping optional client knowledge sync: {}", t.getMessage());
        } finally {
            syncInFlight.set(false);
        }
    }

    private static Map<String, Integer> collectBlockTints(Minecraft mc) {
        Map<String, Integer> tints = new LinkedHashMap<>();
        BlockColors blockColors = mc.getBlockColors();
        for (var entry : BuiltInRegistries.BLOCK.entrySet()) {
            if (tints.size() >= MAX_BLOCK_COLOR_SYNC) {
                break;
            }
            Block block = entry.getValue();
            BlockState state = block.defaultBlockState();
            int tint = -1;
            try {
                tint = blockColors.getColor(state, null, null, 0);
            } catch (Throwable ignored) {
            }
            if (tint != -1) {
                tints.put(entry.getKey().location().toString(), tint & 0xFFFFFF);
            }
        }
        return tints;
    }

    private static Map<String, int[]> sampleClientBlockColors(
            ResourceManager resourceManager,
            @org.jetbrains.annotations.Nullable Map<String, Integer> tintedBlocks
    ) {
        Map<String, int[]> out = new LinkedHashMap<>();
        if (tintedBlocks == null || tintedBlocks.isEmpty() || resourceManager == null) {
            return out;
        }
        for (Map.Entry<String, Integer> entry : tintedBlocks.entrySet()) {
            if (cancelled.get()) {
                break;
            }
            String blockId = entry.getKey();
            int tintRgb = entry.getValue();
            int[] baseRgb = TextureColorExtractor.extractBlockTextureRgb(
                    blockId,
                    path -> readResourceBytes(resourceManager, path)
            );
            int[] tint = TextureColorExtractor.unpackRgb(tintRgb);
            if (baseRgb != null) {
                out.put(blockId, new int[]{
                        Math.clamp((baseRgb[0] * tint[0]) / 255, 0, 255),
                        Math.clamp((baseRgb[1] * tint[1]) / 255, 0, 255),
                        Math.clamp((baseRgb[2] * tint[2]) / 255, 0, 255)
                });
            } else {
                out.put(blockId, tint);
            }
        }
        return out;
    }

    private static byte[] readResourceBytes(ResourceManager rm, String assetPath) {
        if (!assetPath.startsWith("assets/")) {
            return null;
        }
        String rest = assetPath.substring("assets/".length());
        int slash = rest.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        ResourceLocation rl = ResourceLocation.tryBuild(rest.substring(0, slash), rest.substring(slash + 1));
        if (rl == null) {
            return null;
        }
        try {
            Optional<Resource> res = rm.getResource(rl);
            if (res.isEmpty()) {
                return null;
            }
            try (InputStream in = res.get().open()) {
                byte[] bytes = in.readNBytes(MAX_ASSET_BYTES + 1);
                return bytes.length > MAX_ASSET_BYTES ? null : bytes;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void probeEmiRecipes(List<RecipeIndex.RecipeEntry> out) {
        if (!ModList.get().isLoaded("emi")) {
            return;
        }
        try {
            Class<?> emiApi = Class.forName("dev.emi.emi.api.EmiApi");
            Class<?> recipeManagerIface = Class.forName("dev.emi.emi.api.recipe.EmiRecipeManager");
            Class<?> recipeIface = Class.forName("dev.emi.emi.api.recipe.EmiRecipe");
            Class<?> categoryIface = Class.forName("dev.emi.emi.api.recipe.EmiRecipeCategory");
            Class<?> stackIface = Class.forName("dev.emi.emi.api.stack.EmiStack");
            Class<?> ingIface = Class.forName("dev.emi.emi.api.stack.EmiIngredient");

            Method mGetRecipes = recipeManagerIface.getMethod("getRecipes");
            Method mGetId = recipeIface.getMethod("getId");
            Method mGetCategory = recipeIface.getMethod("getCategory");
            Method mGetOutputs = recipeIface.getMethod("getOutputs");
            Method mGetInputs = recipeIface.getMethod("getInputs");
            Method mCatGetId = categoryIface.getMethod("getId");
            Method mStackGetId = stackIface.getMethod("getId");
            Method mStackGetAmount = stackIface.getMethod("getAmount");
            Method mIngGetStacks = ingIface.getMethod("getEmiStacks");
            Method mIngGetAmount = ingIface.getMethod("getAmount");

            Object manager = emiApi.getMethod("getRecipeManager").invoke(null);
            if (manager == null) {
                return;
            }
            Object rawRecipes = mGetRecipes.invoke(manager);
            if (!(rawRecipes instanceof Collection<?> recipes)) {
                return;
            }
            for (Object recipe : recipes) {
                if (out.size() >= MAX_RECIPE_SYNC || recipe == null) {
                    break;
                }
                try {
                    Object idObj = mGetId.invoke(recipe);
                    if (idObj == null) {
                        continue;
                    }
                    String recipeId = idObj.toString();
                    String modId = recipeId.contains(":") ? recipeId.substring(0, recipeId.indexOf(':')) : "emi";
                    String typeId = "emi:recipe";
                    Object cat = mGetCategory.invoke(recipe);
                    if (cat != null) {
                        Object catId = mCatGetId.invoke(cat);
                        if (catId != null) {
                            typeId = catId.toString();
                        }
                    }

                    List<RecipeIndex.RecipeOutput> outputs = new ArrayList<>();
                    Object outList = mGetOutputs.invoke(recipe);
                    if (outList instanceof Collection<?> outs) {
                        for (Object stack : outs) {
                            addEmiStackOutput(stack, mStackGetId, mStackGetAmount, outputs);
                        }
                    }
                    if (outputs.isEmpty()) {
                        continue;
                    }

                    List<RecipeIndex.RecipeIngredient> inputs = new ArrayList<>();
                    Object inList = mGetInputs.invoke(recipe);
                    if (inList instanceof Collection<?> ins) {
                        for (Object ing : ins) {
                            addEmiIngredient(ing, mIngGetStacks, mIngGetAmount, mStackGetId, inputs);
                        }
                    }
                    out.add(new RecipeIndex.RecipeEntry(
                            recipeId, typeId, modId, outputs, inputs, RecipeIndex.SOURCE_EMI, null
                    ));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("EMI reflection bridge unavailable: {}", t.getMessage());
        }
    }

    private static void addEmiStackOutput(
            Object emiStack,
            Method mStackGetId,
            Method mStackGetAmount,
            List<RecipeIndex.RecipeOutput> out
    ) {
        if (emiStack == null) {
            return;
        }
        try {
            Object id = mStackGetId.invoke(emiStack);
            if (id == null) {
                return;
            }
            long amount = 1L;
            try {
                Object amtObj = mStackGetAmount.invoke(emiStack);
                if (amtObj instanceof Number n) {
                    amount = Math.max(1L, n.longValue());
                }
            } catch (Throwable ignored) {
            }
            out.add(new RecipeIndex.RecipeOutput(id.toString(), (int) Math.min(Integer.MAX_VALUE, amount)));
        } catch (Throwable ignored) {
        }
    }

    private static void addEmiIngredient(
            Object emiIng,
            Method mIngGetStacks,
            Method mIngGetAmount,
            Method mStackGetId,
            List<RecipeIndex.RecipeIngredient> out
    ) {
        if (emiIng == null) {
            return;
        }
        try {
            Object stacksObj = mIngGetStacks.invoke(emiIng);
            if (!(stacksObj instanceof Collection<?> stacks) || stacks.isEmpty()) {
                return;
            }
            List<String> items = new ArrayList<>();
            long amount = 1L;
            try {
                Object amtObj = mIngGetAmount.invoke(emiIng);
                if (amtObj instanceof Number n) {
                    amount = Math.max(1L, n.longValue());
                }
            } catch (Throwable ignored) {
            }
            for (Object s : stacks) {
                if (s == null) {
                    continue;
                }
                Object id = mStackGetId.invoke(s);
                if (id != null) {
                    items.add(id.toString());
                    if (items.size() >= RecipeIndex.MAX_ITEMS_PER_INGREDIENT) {
                        break;
                    }
                }
            }
            if (!items.isEmpty()) {
                out.add(new RecipeIndex.RecipeIngredient(items, List.of(), (int) Math.min(Integer.MAX_VALUE, amount)));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void probeJeiRecipes(List<RecipeIndex.RecipeEntry> out) {
        if (!ModList.get().isLoaded("jei")) {
            return;
        }
        try {
            Class<?> internal = Class.forName("mezz.jei.common.Internal");
            Method getRuntime = internal.getMethod("getJeiRuntime");
            Object runtime = getRuntime.invoke(null);
            if (runtime == null) {
                return;
            }
            Object recipeManager = runtime.getClass().getMethod("getRecipeManager").invoke(runtime);
            if (recipeManager == null) {
                return;
            }
            // Only probe recipe category count cleanly when JEI internals expose runtime cleanly;
            // concrete JEI recipe DTOs vary heavily per category/mod, so keep reflection strictly safe.
            LOGGER.debug("JEI runtime detected ({}); server RecipeManager remains primary source",
                    recipeManager.getClass().getSimpleName());
        } catch (Throwable t) {
            LOGGER.debug("JEI reflection bridge unavailable: {}", t.getMessage());
        }
    }

    private static String computeClientModsSignature() {
        List<String> mods = new ArrayList<>();
        try {
            for (IModInfo info : ModList.get().getMods()) {
                mods.add(info.getModId() + "=" + info.getVersion().toString());
            }
        } catch (Throwable ignored) {
        }
        mods.sort(String::compareTo);
        return ModpackSignature.computeModsOnly(ModpackSignature.SCHEMA_VERSION, mods);
    }

    private static <T> T runOnClientThread(Minecraft mc, java.util.function.Supplier<T> task) throws Exception {
        if (mc.isSameThread()) {
            return task.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        mc.execute(() -> {
            try {
                future.complete(task.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        while (!cancelled.get()) {
            try {
                return future.get(250, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
            }
        }
        throw new InterruptedException("Client knowledge sync cancelled");
    }

    private record PendingChunk(String kind, byte[] gzipped) {
    }
}

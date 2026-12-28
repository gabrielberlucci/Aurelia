package dev.aurelia.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import dev.aurelia.AureliaMod;
import dev.aurelia.network.IdentitySyncPayload;
import dev.aurelia.player.IdentityValidator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Client-side cache decoding validated {@code 64x64} PNG skins (inline base64 bytes, remote URLs,
 * or Mojang usernames) into {@link DynamicTexture} instances and supplying live {@link PlayerSkin}
 * and display-name overrides for Muse.
 */
public final class CompanionSkinCache {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-skin-cache");
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private static final ExecutorService DOWNLOAD_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "aurelia-skin-loader");
        thread.setDaemon(true);
        return thread;
    });

    private static final AtomicLong REQUEST_GENERATION = new AtomicLong(0);
    private static final AtomicInteger TEXTURE_COUNTER = new AtomicInteger(0);

    @Nullable
    private static volatile UUID companionUuid;
    @Nullable
    private static volatile String displayName;
    @Nullable
    private static volatile PlayerSkin activeSkinOverride;
    @Nullable
    private static ResourceLocation activeTextureLocation;
    @Nullable
    private static DynamicTexture activeDynamicTexture;

    private CompanionSkinCache() {
    }

    @Nullable
    public static UUID companionUuid() {
        return companionUuid;
    }

    @Nullable
    public static String displayName() {
        return displayName;
    }

    @Nullable
    public static PlayerSkin getSkinOverride(@Nullable UUID uuid) {
        UUID current = companionUuid;
        if (uuid == null || current == null || !current.equals(uuid)) {
            return null;
        }
        return activeSkinOverride;
    }

    /**
     * Applies an {@link IdentitySyncPayload} on the client render thread.
     */
    public static void applyIdentitySync(IdentitySyncPayload payload) {
        long generation = REQUEST_GENERATION.incrementAndGet();
        companionUuid = payload.companionUuid();
        displayName = payload.displayName();
        updateTabListName(payload.companionUuid(), payload.displayName());

        PlayerSkin.Model model = toPlayerSkinModel(payload.skinModel());
        String source = payload.skinSource();

        if (IdentityValidator.SOURCE_PNG_BASE64.equals(source) && payload.skinPngBytes().length > 0) {
            uploadPngSkin(payload.companionUuid(), payload.skinPngBytes(), model, generation);
            return;
        }

        if (IdentityValidator.SOURCE_URL.equals(source) && !payload.skinValue().isBlank()) {
            applyDefaultModelFallback(payload.companionUuid(), model);
            String url = payload.skinValue();
            DOWNLOAD_EXECUTOR.submit(() -> fetchAndApplyUrlSkin(payload.companionUuid(), url, model, generation));
            return;
        }

        if (IdentityValidator.SOURCE_MOJANG_USERNAME.equals(source) && !payload.skinValue().isBlank()) {
            applyDefaultModelFallback(payload.companionUuid(), model);
            String mojangUsername = payload.skinValue();
            DOWNLOAD_EXECUTOR.submit(() -> fetchAndApplyMojangSkin(payload.companionUuid(), mojangUsername, model, generation));
            return;
        }

        // Source "none" or unrecognized: clear custom texture while preserving requested slim/classic model.
        releaseCurrentDynamicTexture();
        applyDefaultModelFallback(payload.companionUuid(), model);
    }

    /**
     * Releases cached GL textures and clears synced identity state when disconnecting from a world/server.
     */
    public static void clear() {
        REQUEST_GENERATION.incrementAndGet();
        companionUuid = null;
        displayName = null;
        activeSkinOverride = null;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.isSameThread()) {
            releaseCurrentDynamicTexture();
        } else if (minecraft != null) {
            minecraft.execute(CompanionSkinCache::releaseCurrentDynamicTexture);
        }
    }

    private static void fetchAndApplyUrlSkin(UUID uuid, String url, PlayerSkin.Model model, long generation) {
        try {
            byte[] pngBytes = downloadPngBytes(url);
            IdentityValidator.validatePngBytes(pngBytes);
            Minecraft.getInstance().execute(() -> uploadPngSkin(uuid, pngBytes, model, generation));
        } catch (Exception e) {
            LOGGER.warn("Failed to load companion skin from URL {}: {}", url, e.getMessage());
        }
    }

    private static void fetchAndApplyMojangSkin(UUID uuid, String mojangUsername, PlayerSkin.Model requestedModel, long generation) {
        try {
            String encodedName = URLEncoder.encode(mojangUsername, StandardCharsets.UTF_8);
            String profileBody = fetchUtf8("https://api.mojang.com/users/profiles/minecraft/" + encodedName);
            JsonObject profileJson = JsonParser.parseString(profileBody).getAsJsonObject();
            if (!profileJson.has("id")) {
                LOGGER.warn("Mojang profile lookup returned no id for {}", mojangUsername);
                return;
            }
            String rawMojangId = profileJson.get("id").getAsString();

            String sessionBody = fetchUtf8("https://sessionserver.mojang.com/session/minecraft/profile/" + rawMojangId);
            JsonObject sessionJson = JsonParser.parseString(sessionBody).getAsJsonObject();
            JsonArray properties = sessionJson.getAsJsonArray("properties");
            if (properties == null) {
                return;
            }

            String textureUrl = null;
            for (JsonElement element : properties) {
                JsonObject prop = element.getAsJsonObject();
                if ("textures".equals(prop.get("name").getAsString())) {
                    String decoded = new String(
                            Base64.getDecoder().decode(prop.get("value").getAsString()),
                            StandardCharsets.UTF_8
                    );
                    JsonObject texturesRoot = JsonParser.parseString(decoded).getAsJsonObject();
                    JsonObject textures = texturesRoot.getAsJsonObject("textures");
                    if (textures != null && textures.has("SKIN")) {
                        JsonObject skinObj = textures.getAsJsonObject("SKIN");
                        if (skinObj.has("url")) {
                            textureUrl = skinObj.get("url").getAsString();
                        }
                    }
                    break;
                }
            }

            if (textureUrl == null || textureUrl.isBlank()) {
                LOGGER.warn("Mojang profile {} does not expose a SKIN texture URL", mojangUsername);
                return;
            }

            byte[] pngBytes = downloadPngBytes(textureUrl);
            IdentityValidator.validatePngBytes(pngBytes);
            Minecraft.getInstance().execute(() -> uploadPngSkin(uuid, pngBytes, requestedModel, generation));
        } catch (Exception e) {
            LOGGER.warn("Failed to resolve Mojang skin for {}: {}", mojangUsername, e.getMessage());
        }
    }

    private static void uploadPngSkin(UUID uuid, byte[] pngBytes, PlayerSkin.Model model, long generation) {
        if (generation != REQUEST_GENERATION.get()) {
            return;
        }
        try (ByteArrayInputStream in = new ByteArrayInputStream(pngBytes)) {
            NativeImage image = NativeImage.read(in);
            if (image.getWidth() != IdentityValidator.REQUIRED_SKIN_WIDTH
                    || image.getHeight() != IdentityValidator.REQUIRED_SKIN_HEIGHT) {
                image.close();
                LOGGER.warn("Rejected non-64x64 companion skin texture ({}x{})", image.getWidth(), image.getHeight());
                return;
            }

            releaseCurrentDynamicTexture();

            DynamicTexture texture = new DynamicTexture(image);
            ResourceLocation location = ResourceLocation.fromNamespaceAndPath(
                    AureliaMod.MOD_ID,
                    "dynamic/companion_skin_" + TEXTURE_COUNTER.incrementAndGet()
            );
            Minecraft.getInstance().getTextureManager().register(location, texture);

            activeDynamicTexture = texture;
            activeTextureLocation = location;
            activeSkinOverride = new PlayerSkin(location, null, null, null, model, true);
            LOGGER.info("Applied custom companion skin {} (model={}) for {}", location, model, uuid);
        } catch (IOException e) {
            LOGGER.warn("Failed to decode companion PNG skin: {}", e.getMessage());
        }
    }

    private static void applyDefaultModelFallback(UUID uuid, PlayerSkin.Model model) {
        PlayerSkin fallback = DefaultPlayerSkin.get(uuid);
        activeSkinOverride = new PlayerSkin(
                fallback.texture(),
                fallback.textureUrl(),
                fallback.capeTexture(),
                fallback.elytraTexture(),
                model,
                fallback.secure()
        );
    }

    private static void releaseCurrentDynamicTexture() {
        if (activeTextureLocation != null) {
            try {
                Minecraft.getInstance().getTextureManager().release(activeTextureLocation);
            } catch (Throwable ignored) {
            }
            activeTextureLocation = null;
        }
        if (activeDynamicTexture != null) {
            try {
                activeDynamicTexture.close();
            } catch (Throwable ignored) {
            }
            activeDynamicTexture = null;
        }
    }

    private static void updateTabListName(UUID uuid, String newName) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || newName == null || newName.isBlank()) {
            return;
        }
        ClientPacketListener connection = minecraft.getConnection();
        if (connection == null) {
            return;
        }
        PlayerInfo info = connection.getPlayerInfo(uuid);
        if (info != null) {
            info.setTabListDisplayName(Component.literal(newName));
        }
    }

    private static PlayerSkin.Model toPlayerSkinModel(String model) {
        return "classic".equalsIgnoreCase(model) ? PlayerSkin.Model.WIDE : PlayerSkin.Model.SLIM;
    }

    private static String fetchUtf8(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(6))
                .header("User-Agent", "Aurelia-Mod/" + AureliaMod.modVersion())
                .GET()
                .build();
        HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " from " + url);
        }
        return response.body();
    }

    private static byte[] downloadPngBytes(String url) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8))
                .header("User-Agent", "Aurelia-Mod/" + AureliaMod.modVersion())
                .GET()
                .build();
        HttpResponse<InputStream> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode() + " downloading skin");
        }
        try (InputStream body = response.body()) {
            byte[] bytes = body.readNBytes(IdentityValidator.MAX_PNG_BYTES + 1);
            if (bytes.length > IdentityValidator.MAX_PNG_BYTES) {
                throw new IOException("Downloaded skin exceeds " + IdentityValidator.MAX_PNG_BYTES + " bytes");
            }
            return bytes;
        }
    }
}

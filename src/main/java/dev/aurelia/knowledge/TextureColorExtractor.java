package dev.aurelia.knowledge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Pure-Java dominant RGB/HSL extractor for block texture PNGs, blockstate/model JSON resolution,
 * and perceptual color distance calculation. Headless-safe via {@link ImageIO}.
 */
public final class TextureColorExtractor {

    private static final double MAX_REDMEAN_DISTANCE = 3.0 * 255.0; // 765.0
    private static final List<String> PREFERRED_TEXTURE_KEYS = List.of(
            "all", "side", "front", "end", "top", "wall", "planks", "log", "bark", "texture", "particle"
    );

    private TextureColorExtractor() {
    }

    /**
     * Extracts the dominant RGB color from raw PNG bytes, ignoring transparent pixels and lightly
     * boosting saturated pixels so borders do not pull wood/foliage/terracotta tones to gray.
     */
    @Nullable
    public static int[] extractDominantRgb(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length == 0) {
            return null;
        }
        try (InputStream in = new ByteArrayInputStream(pngBytes)) {
            BufferedImage image = ImageIO.read(in);
            return extractDominantRgb(image);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    public static int[] extractDominantRgb(@Nullable BufferedImage image) {
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return null;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        int stride = Math.max(1, Math.max(width, height) / 64);

        // 12-bit quantized buckets (4 bits per channel -> 4096 buckets)
        double[] bucketWeight = new double[4096];
        double[] bucketR = new double[4096];
        double[] bucketG = new double[4096];
        double[] bucketB = new double[4096];

        double totalWeight = 0.0;
        double sumR = 0.0;
        double sumG = 0.0;
        double sumB = 0.0;

        for (int y = 0; y < height; y += stride) {
            for (int x = 0; x < width; x += stride) {
                int argb = image.getRGB(x, y);
                int alpha = (argb >>> 24) & 0xFF;
                if (alpha < 128) {
                    continue;
                }
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;

                int maxC = Math.max(r, Math.max(g, b));
                int minC = Math.min(r, Math.min(g, b));
                double sat = maxC == 0 ? 0.0 : (maxC - minC) / (double) maxC;
                double w = (alpha / 255.0) * (1.0 + 0.35 * sat);

                totalWeight += w;
                sumR += r * w;
                sumG += g * w;
                sumB += b * w;

                int key = ((r >>> 4) << 8) | ((g >>> 4) << 4) | (b >>> 4);
                bucketWeight[key] += w;
                bucketR[key] += r * w;
                bucketG[key] += g * w;
                bucketB[key] += b * w;
            }
        }

        if (totalWeight <= 0.0) {
            return null;
        }

        int bestBucket = -1;
        double bestWeight = 0.0;
        for (int i = 0; i < bucketWeight.length; i++) {
            if (bucketWeight[i] > bestWeight) {
                bestWeight = bucketWeight[i];
                bestBucket = i;
            }
        }

        // Prefer the dominant cluster when it accounts for at least 15% of weighted pixels
        if (bestBucket >= 0 && bestWeight >= totalWeight * 0.15) {
            return new int[]{
                    clampByte((int) Math.round(bucketR[bestBucket] / bestWeight)),
                    clampByte((int) Math.round(bucketG[bestBucket] / bestWeight)),
                    clampByte((int) Math.round(bucketB[bestBucket] / bestWeight))
            };
        }

        return new int[]{
                clampByte((int) Math.round(sumR / totalWeight)),
                clampByte((int) Math.round(sumG / totalWeight)),
                clampByte((int) Math.round(sumB / totalWeight))
        };
    }

    /**
     * Resolves a block's primary texture PNG via {@code blockstates -> models/block -> textures}
     * using {@code assetLoader} (given paths like {@code assets/ns/blockstates/path.json}).
     */
    @Nullable
    public static int[] extractBlockTextureRgb(String blockId, Function<String, byte[]> assetLoader) {
        if (blockId == null || blockId.isBlank() || assetLoader == null) {
            return null;
        }
        String[] parts = splitResourceId(blockId, "minecraft");
        String ns = parts[0];
        String path = parts[1];

        String blockstatePath = "assets/" + ns + "/blockstates/" + path + ".json";
        byte[] blockstateBytes = assetLoader.apply(blockstatePath);
        if (blockstateBytes == null) {
            return null;
        }

        String modelRef = extractPrimaryModelRef(blockstateBytes);
        if (modelRef == null || modelRef.isBlank()) {
            return null;
        }

        Map<String, String> textures = new HashMap<>();
        collectModelTextures(modelRef, assetLoader, textures, 0);
        if (textures.isEmpty()) {
            return null;
        }

        String textureRef = pickBestTextureRef(textures);
        if (textureRef == null || textureRef.isBlank()) {
            return null;
        }

        String[] texParts = splitResourceId(textureRef, "minecraft");
        String texPath = texParts[1];
        if (texPath.endsWith(".png")) {
            texPath = texPath.substring(0, texPath.length() - 4);
        }
        String fullTexPath = "assets/" + texParts[0] + "/textures/" + texPath + ".png";
        byte[] pngBytes = assetLoader.apply(fullTexPath);
        return extractDominantRgb(pngBytes);
    }

    /**
     * Converts RGB ({@code 0..255}) into HSL ({@code hue: 0..360}, {@code sat: 0..100}, {@code light: 0..100}).
     */
    public static double[] rgbToHsl(int r, int g, int b) {
        double rf = clampByte(r) / 255.0;
        double gf = clampByte(g) / 255.0;
        double bf = clampByte(b) / 255.0;

        double max = Math.max(rf, Math.max(gf, bf));
        double min = Math.min(rf, Math.min(gf, bf));
        double delta = max - min;
        double l = (max + min) / 2.0;

        double h = 0.0;
        double s = 0.0;
        if (delta > 1e-6) {
            s = l > 0.5 ? delta / (2.0 - max - min) : delta / (max + min);
            if (max == rf) {
                h = ((gf - bf) / delta) + (gf < bf ? 6.0 : 0.0);
            } else if (max == gf) {
                h = ((bf - rf) / delta) + 2.0;
            } else {
                h = ((rf - gf) / delta) + 4.0;
            }
            h *= 60.0;
        }
        if (h >= 360.0) {
            h -= 360.0;
        }
        return new double[]{round1(h), round1(s * 100.0), round1(l * 100.0)};
    }

    public static int[] unpackRgb(int packedRgb) {
        return new int[]{
                (packedRgb >>> 16) & 0xFF,
                (packedRgb >>> 8) & 0xFF,
                packedRgb & 0xFF
        };
    }

    public static String rgbToHex(int r, int g, int b) {
        return String.format(Locale.ROOT, "#%02x%02x%02x", clampByte(r), clampByte(g), clampByte(b));
    }

    public static int[] parseHex(String rawHex) {
        if (rawHex == null) {
            throw new IllegalArgumentException("color must be a valid hex string like #8b5a2b");
        }
        String hex = rawHex.trim().toLowerCase(Locale.ROOT);
        if (hex.startsWith("#")) {
            hex = hex.substring(1);
        }
        if (hex.length() == 3) {
            hex = "" + hex.charAt(0) + hex.charAt(0)
                    + hex.charAt(1) + hex.charAt(1)
                    + hex.charAt(2) + hex.charAt(2);
        }
        if (hex.length() != 6) {
            throw new IllegalArgumentException("color must be #rrggbb or #rgb");
        }
        try {
            int val = Integer.parseInt(hex, 16);
            return unpackRgb(val);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("color must be valid hexadecimal (#rrggbb)");
        }
    }

    /**
     * Normalized perceptual redmean RGB distance in {@code [0, 100]}.
     */
    public static double perceptualDistance(int[] rgb1, int[] rgb2) {
        double rMean = (rgb1[0] + rgb2[0]) / 2.0;
        double dr = rgb1[0] - rgb2[0];
        double dg = rgb1[1] - rgb2[1];
        double db = rgb1[2] - rgb2[2];
        double dist = Math.sqrt((2.0 + rMean / 256.0) * dr * dr
                + 4.0 * dg * dg
                + (2.0 + (255.0 - rMean) / 256.0) * db * db);
        return round1((dist / MAX_REDMEAN_DISTANCE) * 100.0);
    }

    @Nullable
    private static String extractPrimaryModelRef(byte[] blockstateBytes) {
        try {
            JsonObject root = JsonParser.parseString(new String(blockstateBytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("variants") && root.get("variants").isJsonObject()) {
                JsonObject variants = root.getAsJsonObject("variants");
                if (variants.has("")) {
                    String model = readModelField(variants.get(""));
                    if (model != null) {
                        return model;
                    }
                }
                for (Map.Entry<String, JsonElement> e : variants.entrySet()) {
                    String model = readModelField(e.getValue());
                    if (model != null) {
                        return model;
                    }
                }
            }
            if (root.has("multipart") && root.get("multipart").isJsonArray()) {
                JsonArray mp = root.getAsJsonArray("multipart");
                for (JsonElement part : mp) {
                    if (part.isJsonObject() && part.getAsJsonObject().has("apply")) {
                        String model = readModelField(part.getAsJsonObject().get("apply"));
                        if (model != null) {
                            return model;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    @Nullable
    private static String readModelField(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            if (obj.has("model") && obj.get("model").isJsonPrimitive()) {
                return obj.get("model").getAsString();
            }
        } else if (element.isJsonArray() && !element.getAsJsonArray().isEmpty()) {
            return readModelField(element.getAsJsonArray().get(0));
        }
        return null;
    }

    private static void collectModelTextures(
            String modelRef,
            Function<String, byte[]> assetLoader,
            Map<String, String> outTextures,
            int depth
    ) {
        if (depth > 8 || modelRef == null || modelRef.isBlank()) {
            return;
        }
        String[] parts = splitResourceId(modelRef, "minecraft");
        String modelPath = parts[1];
        if (modelPath.endsWith(".json")) {
            modelPath = modelPath.substring(0, modelPath.length() - 5);
        }
        byte[] bytes = assetLoader.apply("assets/" + parts[0] + "/models/" + modelPath + ".json");
        if (bytes == null) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (root.has("textures") && root.get("textures").isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("textures").entrySet()) {
                    if (e.getValue().isJsonPrimitive()) {
                        // Child textures take precedence over parent textures
                        outTextures.putIfAbsent(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
            if (root.has("parent") && root.get("parent").isJsonPrimitive()) {
                collectModelTextures(root.get("parent").getAsString(), assetLoader, outTextures, depth + 1);
            }
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static String pickBestTextureRef(Map<String, String> textures) {
        for (String key : PREFERRED_TEXTURE_KEYS) {
            String resolved = resolveTextureVariable(textures.get(key), textures, 0);
            if (resolved != null) {
                return resolved;
            }
        }
        for (String raw : textures.values()) {
            String resolved = resolveTextureVariable(raw, textures, 0);
            if (resolved != null) {
                return resolved;
            }
        }
        return null;
    }

    @Nullable
    private static String resolveTextureVariable(@Nullable String raw, Map<String, String> textures, int depth) {
        if (raw == null || raw.isBlank() || depth > 8) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("#")) {
            return resolveTextureVariable(textures.get(trimmed.substring(1)), textures, depth + 1);
        }
        return trimmed;
    }

    private static String[] splitResourceId(String raw, String defaultNs) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        int idx = trimmed.indexOf(':');
        if (idx < 0) {
            return new String[]{defaultNs, trimmed};
        }
        return new String[]{trimmed.substring(0, idx), trimmed.substring(idx + 1)};
    }

    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}

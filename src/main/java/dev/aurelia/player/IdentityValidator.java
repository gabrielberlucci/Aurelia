package dev.aurelia.player;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Pure-Java validation helpers for {@code PATCH /identity} payloads.
 * Validates username format (3-16 valid characters), skin model ({@code slim} | {@code classic}),
 * URL schemes, Mojang usernames, and {@code 64x64} PNG binary headers within the safe size cap.
 */
public final class IdentityValidator {

    public static final int MIN_USERNAME_LENGTH = 3;
    public static final int MAX_USERNAME_LENGTH = 16;
    public static final int MAX_PNG_BYTES = 64 * 1024;
    public static final int REQUIRED_SKIN_WIDTH = 64;
    public static final int REQUIRED_SKIN_HEIGHT = 64;
    public static final int MAX_URL_LENGTH = 2048;

    public static final String SOURCE_NONE = "none";
    public static final String SOURCE_PNG_BASE64 = "png_base64";
    public static final String SOURCE_URL = "url";
    public static final String SOURCE_MOJANG_USERNAME = "mojang_username";

    private static final Pattern STRICT_USERNAME = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final byte[] PNG_SIGNATURE = new byte[]{
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private IdentityValidator() {
    }

    /**
     * Validates a companion username (3-16 alphanumeric/underscore characters).
     */
    public static String validateUsername(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("username must not be null");
        }
        String trimmed = raw.trim();
        if (!STRICT_USERNAME.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "username must be 3-16 characters matching [A-Za-z0-9_]"
            );
        }
        return trimmed;
    }

    /**
     * Validates a skin model ({@code slim} or {@code classic}).
     */
    public static String validateModel(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("model must be 'slim' or 'classic'");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!"slim".equals(normalized) && !"classic".equals(normalized)) {
            throw new IllegalArgumentException("model must be 'slim' or 'classic'");
        }
        return normalized;
    }

    /**
     * Validates a Mojang username for skin lookup (3-16 alphanumeric/underscore characters).
     */
    public static String validateMojangUsername(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("mojang_username must not be null");
        }
        String trimmed = raw.trim();
        if (!STRICT_USERNAME.matcher(trimmed).matches()) {
            throw new IllegalArgumentException(
                    "mojang_username must be 3-16 characters matching [A-Za-z0-9_]"
            );
        }
        return trimmed;
    }

    /**
     * Validates a skin image URL (strictly {@code http} or {@code https} with a non-blank host).
     */
    public static String validateSkinUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("url must be a non-empty http/https URL");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > MAX_URL_LENGTH) {
            throw new IllegalArgumentException("url exceeds maximum length of " + MAX_URL_LENGTH + " characters");
        }
        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("url is not a valid URI");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("url must use http or https scheme");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("url must include a valid host");
        }
        return trimmed;
    }

    /**
     * Decodes and validates a base64-encoded {@code 64x64} PNG skin payload within {@link #MAX_PNG_BYTES}.
     * Strips optional {@code data:image/png;base64,} data-URI prefix and whitespace.
     */
    public static ValidatedPng validatePngBase64(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("png_base64 must not be empty");
        }
        String cleaned = raw.trim();
        int commaIndex = cleaned.indexOf(',');
        if (cleaned.regionMatches(true, 0, "data:", 0, 5) && commaIndex >= 0) {
            cleaned = cleaned.substring(commaIndex + 1);
        }
        cleaned = cleaned.replaceAll("\\s+", "");
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("png_base64 must not be empty");
        }
        // Quick pre-check before allocating full decoded byte array
        int maxBase64Chars = ((MAX_PNG_BYTES + 2) / 3) * 4;
        if (cleaned.length() > maxBase64Chars) {
            throw new IllegalArgumentException("png_base64 exceeds maximum decoded size of " + MAX_PNG_BYTES + " bytes");
        }

        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(cleaned);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("png_base64 is not valid base64");
        }

        validatePngBytes(bytes);
        String canonicalBase64 = Base64.getEncoder().encodeToString(bytes);
        return new ValidatedPng(bytes, canonicalBase64);
    }

    /**
     * Validates raw PNG bytes for size cap ({@code <= 64 KB}), PNG file signature,
     * and {@code IHDR} dimensions strictly equal to {@code 64x64}.
     */
    public static void validatePngBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("PNG payload must not be empty");
        }
        if (bytes.length > MAX_PNG_BYTES) {
            throw new IllegalArgumentException("PNG payload exceeds maximum allowed size of " + MAX_PNG_BYTES + " bytes");
        }
        // Minimum valid PNG with signature (8) + IHDR length(4) + type(4) + data(13) + crc(4) = 33 bytes
        if (bytes.length < 33) {
            throw new IllegalArgumentException("PNG payload is truncated or invalid");
        }
        for (int i = 0; i < PNG_SIGNATURE.length; i++) {
            if (bytes[i] != PNG_SIGNATURE[i]) {
                throw new IllegalArgumentException("Payload is not a valid PNG file");
            }
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes);
        int ihdrLength = buf.getInt(8);
        if (ihdrLength != 13) {
            throw new IllegalArgumentException("PNG IHDR chunk has invalid length");
        }
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
            throw new IllegalArgumentException("PNG must begin with an IHDR chunk");
        }
        int width = buf.getInt(16);
        int height = buf.getInt(20);
        if (width != REQUIRED_SKIN_WIDTH || height != REQUIRED_SKIN_HEIGHT) {
            throw new IllegalArgumentException(
                    "PNG skin dimensions must be 64x64 (got " + width + "x" + height + ")"
            );
        }
    }

    /**
     * Validates and normalizes a {@code PATCH /identity} request.
     * At least one field ({@code username}, {@code model}, or a skin source) must be present,
     * and at most one skin source ({@code png_base64}, {@code url}, {@code mojang_username}, or {@code clearSkin})
     * may be specified in a single request.
     */
    public static ValidatedPatch validatePatch(
            String rawUsername,
            String rawModel,
            String rawPngBase64,
            String rawUrl,
            String rawMojangUsername,
            boolean clearSkin
    ) {
        Optional<String> username = rawUsername != null
                ? Optional.of(validateUsername(rawUsername))
                : Optional.empty();
        Optional<String> model = rawModel != null
                ? Optional.of(validateModel(rawModel))
                : Optional.empty();

        int sourceCount = 0;
        if (rawPngBase64 != null) sourceCount++;
        if (rawUrl != null) sourceCount++;
        if (rawMojangUsername != null) sourceCount++;
        if (clearSkin) sourceCount++;

        if (sourceCount > 1) {
            throw new IllegalArgumentException(
                    "Specify at most one skin source: png_base64, url, mojang_username, or clear_skin"
            );
        }

        Optional<String> skinSource = Optional.empty();
        Optional<String> skinValue = Optional.empty();
        byte[] pngBytes = new byte[0];

        if (rawPngBase64 != null) {
            ValidatedPng validatedPng = validatePngBase64(rawPngBase64);
            skinSource = Optional.of(SOURCE_PNG_BASE64);
            skinValue = Optional.of(validatedPng.canonicalBase64());
            pngBytes = validatedPng.bytes();
        } else if (rawUrl != null) {
            skinSource = Optional.of(SOURCE_URL);
            skinValue = Optional.of(validateSkinUrl(rawUrl));
        } else if (rawMojangUsername != null) {
            skinSource = Optional.of(SOURCE_MOJANG_USERNAME);
            skinValue = Optional.of(validateMojangUsername(rawMojangUsername));
        } else if (clearSkin) {
            skinSource = Optional.of(SOURCE_NONE);
            skinValue = Optional.of("");
        }

        if (username.isEmpty() && model.isEmpty() && skinSource.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one of username, model, png_base64, url, mojang_username, or clear_skin must be provided"
            );
        }

        return new ValidatedPatch(username, model, skinSource, skinValue, pngBytes);
    }

    public record ValidatedPng(byte[] bytes, String canonicalBase64) {
    }

    public record ValidatedPatch(
            Optional<String> username,
            Optional<String> model,
            Optional<String> skinSource,
            Optional<String> skinValue,
            byte[] pngBytes
    ) {
    }
}

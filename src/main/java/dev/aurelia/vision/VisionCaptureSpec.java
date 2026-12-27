package dev.aurelia.vision;

import java.util.Locale;

/**
 * Pure-Java validated and normalized specification for a player view capture request.
 * Zero Minecraft, NeoForge, or SLF4J dependencies.
 */
public record VisionCaptureSpec(
        String player,
        int maxWidth,
        int maxHeight,
        String format,
        float quality,
        int timeoutMs,
        String reason,
        String captureId,
        boolean useLatestShared
) {
    public static final int MIN_WIDTH = 128;
    public static final int MAX_WIDTH = 1280;
    public static final int DEFAULT_WIDTH = 640;

    public static final int MIN_HEIGHT = 128;
    public static final int MAX_HEIGHT = 720;
    public static final int DEFAULT_HEIGHT = 360;

    public static final float MIN_QUALITY = 0.30f;
    public static final float MAX_QUALITY = 0.95f;
    public static final float DEFAULT_QUALITY = 0.75f;

    public static final int MIN_TIMEOUT_MS = 1000;
    public static final int MAX_TIMEOUT_MS = 15000;
    public static final int DEFAULT_TIMEOUT_MS = 5000;

    public static final int MAX_REASON_LENGTH = 80;

    public static final String FORMAT_JPEG = "jpeg";
    public static final String FORMAT_PNG = "png";

    /**
     * Normalizes optional capture request parameters against configured defaults and hard bounds.
     *
     * @throws IllegalArgumentException if {@code format} is neither jpeg/jpg nor png
     */
    public static VisionCaptureSpec normalize(
            String player,
            Integer maxWidth,
            Integer maxHeight,
            String format,
            Float quality,
            Integer timeoutMs,
            String reason,
            String captureId,
            boolean useLatestShared,
            int defaultWidth,
            int defaultHeight,
            int defaultTimeoutMs
    ) {
        String normalizedPlayer = trimToNull(player);
        String normalizedCaptureId = trimToNull(captureId);
        int resolvedWidth = clampInt(maxWidth != null ? maxWidth : defaultWidth, MIN_WIDTH, MAX_WIDTH);
        int resolvedHeight = clampInt(maxHeight != null ? maxHeight : defaultHeight, MIN_HEIGHT, MAX_HEIGHT);
        String resolvedFormat = normalizeFormat(format);
        float resolvedQuality = clampFloat(quality != null ? quality : DEFAULT_QUALITY, MIN_QUALITY, MAX_QUALITY);
        int resolvedTimeoutMs = clampInt(timeoutMs != null ? timeoutMs : defaultTimeoutMs, MIN_TIMEOUT_MS, MAX_TIMEOUT_MS);
        String resolvedReason = truncateReason(reason);

        return new VisionCaptureSpec(
                normalizedPlayer,
                resolvedWidth,
                resolvedHeight,
                resolvedFormat,
                resolvedQuality,
                resolvedTimeoutMs,
                resolvedReason,
                normalizedCaptureId,
                useLatestShared
        );
    }

    public static String normalizeFormat(String rawFormat) {
        if (rawFormat == null || rawFormat.isBlank()) {
            return FORMAT_JPEG;
        }
        String lower = rawFormat.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "jpeg", "jpg" -> FORMAT_JPEG;
            case "png" -> FORMAT_PNG;
            default -> throw new IllegalArgumentException("format must be 'jpeg' or 'png'");
        };
    }

    public static String mimeTypeFor(String normalizedFormat) {
        return FORMAT_PNG.equals(normalizedFormat) ? "image/png" : "image/jpeg";
    }

    public static String truncateReason(String rawReason) {
        if (rawReason == null) {
            return null;
        }
        String cleaned = rawReason.trim().replaceAll("\\s+", " ");
        if (cleaned.isEmpty()) {
            return null;
        }
        return cleaned.length() <= MAX_REASON_LENGTH ? cleaned : cleaned.substring(0, MAX_REASON_LENGTH);
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static float clampFloat(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return DEFAULT_QUALITY;
        }
        return Math.max(min, Math.min(max, value));
    }
}

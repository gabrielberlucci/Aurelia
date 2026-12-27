package dev.aurelia.vision;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * Pure-Java aspect-ratio downscaler and JPEG/PNG encoder for captured framebuffer pixels.
 * Zero Minecraft, NeoForge, or SLF4J dependencies.
 */
public final class VisionImageEncoder {

    public static final float FALLBACK_JPEG_QUALITY = 0.55f;

    private VisionImageEncoder() {
    }

    public record Dimensions(int width, int height) {
    }

    public record EncodedImage(
            boolean ok,
            String errorCode,
            String errorMessage,
            byte[] bytes,
            int width,
            int height,
            int originalWidth,
            int originalHeight,
            String format,
            String mimeType,
            float usedQuality
    ) {
        public static EncodedImage error(String code, String message, int originalWidth, int originalHeight, String format) {
            return new EncodedImage(
                    false, code, message, new byte[0],
                    0, 0, originalWidth, originalHeight,
                    format, VisionCaptureSpec.mimeTypeFor(format), 0f
            );
        }
    }

    /**
     * Converts Minecraft 1.21.1 {@code NativeImage.getPixelRGBA(x, y)} packed ABGR ({@code 0xAABBGGRR})
     * into standard Java ARGB ({@code 0xAARRGGBB}).
     */
    public static int abgrToArgb(int abgr) {
        int a = (abgr >>> 24) & 0xFF;
        int b = (abgr >>> 16) & 0xFF;
        int g = (abgr >>> 8) & 0xFF;
        int r = abgr & 0xFF;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * Computes downscaled target dimensions preserving aspect ratio without ever upscaling.
     */
    public static Dimensions computeTargetDimensions(int srcWidth, int srcHeight, int maxWidth, int maxHeight) {
        if (srcWidth <= 0 || srcHeight <= 0) {
            throw new IllegalArgumentException("Source dimensions must be positive");
        }
        int boundW = Math.max(1, maxWidth);
        int boundH = Math.max(1, maxHeight);
        double scale = Math.min(1.0, Math.min((double) boundW / srcWidth, (double) boundH / srcHeight));
        int targetW = Math.max(1, (int) Math.round(srcWidth * scale));
        int targetH = Math.max(1, (int) Math.round(srcHeight * scale));
        return new Dimensions(targetW, targetH);
    }

    /**
     * Downscales and encodes an ARGB pixel buffer into JPEG or PNG, enforcing {@code maxBytes}.
     * For JPEG, performs one automatic quality fallback to {@link #FALLBACK_JPEG_QUALITY}
     * if the first encode exceeds {@code maxBytes} and the requested quality was higher.
     */
    public static EncodedImage encodeArgb(
            int[] argbPixels,
            int srcWidth,
            int srcHeight,
            String format,
            float jpegQuality,
            int maxWidth,
            int maxHeight,
            int maxBytes
    ) {
        String resolvedFormat;
        try {
            resolvedFormat = VisionCaptureSpec.normalizeFormat(format);
        } catch (IllegalArgumentException e) {
            return EncodedImage.error("invalid_format", e.getMessage(), srcWidth, srcHeight, VisionCaptureSpec.FORMAT_JPEG);
        }

        if (argbPixels == null || srcWidth <= 0 || srcHeight <= 0 || argbPixels.length < srcWidth * srcHeight) {
            return EncodedImage.error(
                    "invalid_image",
                    "Pixel buffer is empty or smaller than source dimensions",
                    srcWidth,
                    srcHeight,
                    resolvedFormat
            );
        }
        if (maxBytes <= 0) {
            return EncodedImage.error("invalid_limit", "maxBytes must be positive", srcWidth, srcHeight, resolvedFormat);
        }

        Dimensions target = computeTargetDimensions(srcWidth, srcHeight, maxWidth, maxHeight);
        boolean isPng = VisionCaptureSpec.FORMAT_PNG.equals(resolvedFormat);

        BufferedImage sourceImage = new BufferedImage(srcWidth, srcHeight, BufferedImage.TYPE_INT_ARGB);
        sourceImage.setRGB(0, 0, srcWidth, srcHeight, argbPixels, 0, srcWidth);

        BufferedImage targetImage = new BufferedImage(
                target.width(),
                target.height(),
                isPng ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB
        );
        Graphics2D g2d = targetImage.createGraphics();
        try {
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2d.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g2d.drawImage(sourceImage, 0, 0, target.width(), target.height(), null);
        } finally {
            g2d.dispose();
        }

        try {
            if (isPng) {
                byte[] encoded = encodePng(targetImage);
                if (encoded.length > maxBytes) {
                    return EncodedImage.error(
                            "payload_too_large",
                            "Encoded PNG (" + encoded.length + " bytes) exceeds maxBytes (" + maxBytes + ")",
                            srcWidth,
                            srcHeight,
                            resolvedFormat
                    );
                }
                return new EncodedImage(
                        true, null, null, encoded,
                        target.width(), target.height(),
                        srcWidth, srcHeight,
                        resolvedFormat, VisionCaptureSpec.mimeTypeFor(resolvedFormat), 1.0f
                );
            }

            float clampedQuality = Math.max(VisionCaptureSpec.MIN_QUALITY, Math.min(VisionCaptureSpec.MAX_QUALITY, jpegQuality));
            byte[] encoded = encodeJpeg(targetImage, clampedQuality);
            float usedQuality = clampedQuality;

            if (encoded.length > maxBytes && clampedQuality > FALLBACK_JPEG_QUALITY) {
                usedQuality = FALLBACK_JPEG_QUALITY;
                encoded = encodeJpeg(targetImage, usedQuality);
            }

            if (encoded.length > maxBytes) {
                return EncodedImage.error(
                        "payload_too_large",
                        "Encoded JPEG (" + encoded.length + " bytes) exceeds maxBytes (" + maxBytes + ")",
                        srcWidth,
                        srcHeight,
                        resolvedFormat
                );
            }

            return new EncodedImage(
                    true, null, null, encoded,
                    target.width(), target.height(),
                    srcWidth, srcHeight,
                    resolvedFormat, VisionCaptureSpec.mimeTypeFor(resolvedFormat), usedQuality
            );
        } catch (IOException e) {
            return EncodedImage.error(
                    "encode_failed",
                    "Failed to encode image: " + e.getMessage(),
                    srcWidth,
                    srcHeight,
                    resolvedFormat
            );
        }
    }

    private static byte[] encodePng(BufferedImage image) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", baos)) {
            throw new IOException("No PNG ImageIO writer available");
        }
        return baos.toByteArray();
    }

    private static byte[] encodeJpeg(BufferedImage image, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("No JPEG ImageIO writer available");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(baos)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(image, null, null), param);
            out.flush();
        } finally {
            writer.dispose();
        }
        return baos.toByteArray();
    }
}

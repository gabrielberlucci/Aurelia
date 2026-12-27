package dev.aurelia.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.aurelia.config.AureliaClientConfig;
import dev.aurelia.network.VisionCaptureRequestPayload;
import dev.aurelia.network.VisionCaptureResponsePayload;
import dev.aurelia.vision.VisionCaptureCoordinator;
import dev.aurelia.vision.VisionCaptureSpec;
import dev.aurelia.vision.VisionChunkAssembler;
import dev.aurelia.vision.VisionImageEncoder;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dist-isolated optional client framebuffer capture handler, daemon encoder offload,
 * privacy toggle enforcement, and optional manual share hotkey (unbound by default).
 */
public final class ClientVisionCapture {

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-client-vision");
    private static final long HOTKEY_COOLDOWN_MS = 1000L;
    private static final int HOTKEY_MAX_BYTES = 512 * 1024;

    public static final KeyMapping KEY_CAPTURE_VIEW = new KeyMapping(
            "key.aurelia.capture_view",
            InputConstants.UNKNOWN.getValue(),
            "key.categories.aurelia"
    );

    private static final ExecutorService ENCODER_EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "aurelia-vision-encoder");
        thread.setDaemon(true);
        return thread;
    });

    private static final AtomicLong hotkeySeq = new AtomicLong(0);
    private static volatile long lastHotkeyAtMs = 0L;

    private ClientVisionCapture() {
    }

    public static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(KEY_CAPTURE_VIEW);
    }

    public static void onClientTickPost(ClientTickEvent.Post event) {
        while (KEY_CAPTURE_VIEW.consumeClick()) {
            handleManualHotkey();
        }
    }

    public static void handleRequest(VisionCaptureRequestPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getConnection() == null) {
            return;
        }
        if (!isVisionAllowed()) {
            sendError(payload.requestId(), VisionCaptureCoordinator.SOURCE_API,
                    "vision_disabled_by_client", "Player disabled vision capture in aurelia-client.toml");
            return;
        }
        if (minecraft.level == null || minecraft.player == null) {
            sendError(payload.requestId(), VisionCaptureCoordinator.SOURCE_API,
                    "world_not_loaded", "No client world is currently loaded");
            return;
        }
        RenderTarget target = minecraft.getMainRenderTarget();
        if (target == null) {
            sendError(payload.requestId(), VisionCaptureCoordinator.SOURCE_API,
                    "capture_failed", "Main render target is unavailable");
            return;
        }

        final int srcWidth;
        final int srcHeight;
        final int[] argbPixels;
        NativeImage image = null;
        try {
            image = Screenshot.takeScreenshot(target);
            srcWidth = image.getWidth();
            srcHeight = image.getHeight();
            argbPixels = copyPixelsAsArgb(image, srcWidth, srcHeight);
        } catch (Throwable t) {
            LOGGER.debug("Failed to capture framebuffer for request {}: {}", payload.requestId(), t.getMessage());
            sendError(payload.requestId(), VisionCaptureCoordinator.SOURCE_API,
                    "capture_failed", "Failed to read client framebuffer");
            return;
        } finally {
            if (image != null) {
                image.close();
            }
        }

        CompanionHudOverlay.notifyVisionCapture(VisionCaptureCoordinator.SOURCE_API, payload.reason());
        offloadEncodeAndSend(
                payload.requestId(),
                VisionCaptureCoordinator.SOURCE_API,
                argbPixels,
                srcWidth,
                srcHeight,
                payload.format(),
                payload.quality(),
                payload.maxWidth(),
                payload.maxHeight(),
                Math.max(1024, Math.min(payload.maxBytes(), VisionChunkAssembler.MAX_TOTAL_BYTES)),
                false
        );
    }

    private static void handleManualHotkey() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null || minecraft.player == null || minecraft.getConnection() == null) {
            return;
        }
        if (!isVisionAllowed()) {
            minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.disabled"), true);
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastHotkeyAtMs < HOTKEY_COOLDOWN_MS) {
            minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.cooldown"), true);
            return;
        }
        lastHotkeyAtMs = now;

        RenderTarget target = minecraft.getMainRenderTarget();
        if (target == null) {
            minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.failed"), true);
            return;
        }

        final int srcWidth;
        final int srcHeight;
        final int[] argbPixels;
        NativeImage image = null;
        try {
            image = Screenshot.takeScreenshot(target);
            srcWidth = image.getWidth();
            srcHeight = image.getHeight();
            argbPixels = copyPixelsAsArgb(image, srcWidth, srcHeight);
        } catch (Throwable t) {
            LOGGER.debug("Failed to capture framebuffer for manual share hotkey: {}", t.getMessage());
            minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.failed"), true);
            return;
        } finally {
            if (image != null) {
                image.close();
            }
        }

        String requestId = "hkey-" + hotkeySeq.incrementAndGet();
        String format = safeHotkeyFormat();
        int maxWidth = safeHotkeyMaxWidth();
        int maxHeight = safeHotkeyMaxHeight();

        CompanionHudOverlay.notifyVisionCapture(VisionCaptureCoordinator.SOURCE_HOTKEY, null);
        offloadEncodeAndSend(
                requestId,
                VisionCaptureCoordinator.SOURCE_HOTKEY,
                argbPixels,
                srcWidth,
                srcHeight,
                format,
                VisionCaptureSpec.DEFAULT_QUALITY,
                maxWidth,
                maxHeight,
                HOTKEY_MAX_BYTES,
                true
        );
    }

    private static void offloadEncodeAndSend(
            String requestId,
            String source,
            int[] argbPixels,
            int srcWidth,
            int srcHeight,
            String format,
            float quality,
            int maxWidth,
            int maxHeight,
            int maxBytes,
            boolean showActionBarFeedback
    ) {
        ENCODER_EXECUTOR.submit(() -> {
            VisionImageEncoder.EncodedImage encoded = VisionImageEncoder.encodeArgb(
                    argbPixels, srcWidth, srcHeight, format, quality, maxWidth, maxHeight, maxBytes
            );
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null) {
                return;
            }
            if (!encoded.ok()) {
                minecraft.execute(() -> {
                    if (minecraft.getConnection() != null && VisionCaptureCoordinator.SOURCE_API.equals(source)) {
                        PacketDistributor.sendToServer(VisionCaptureResponsePayload.error(
                                requestId, source, encoded.errorCode(), encoded.errorMessage()
                        ));
                    } else if (showActionBarFeedback && minecraft.player != null) {
                        minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.failed"), true);
                    }
                });
                return;
            }

            List<byte[]> chunks;
            try {
                chunks = VisionChunkAssembler.split(encoded.bytes());
            } catch (IllegalArgumentException e) {
                minecraft.execute(() -> {
                    if (minecraft.getConnection() != null && VisionCaptureCoordinator.SOURCE_API.equals(source)) {
                        PacketDistributor.sendToServer(VisionCaptureResponsePayload.error(
                                requestId, source, "payload_too_large", e.getMessage()
                        ));
                    } else if (showActionBarFeedback && minecraft.player != null) {
                        minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.failed"), true);
                    }
                });
                return;
            }

            minecraft.execute(() -> {
                if (minecraft.getConnection() == null) {
                    return;
                }
                int total = chunks.size();
                for (int i = 0; i < total; i++) {
                    PacketDistributor.sendToServer(new VisionCaptureResponsePayload(
                            requestId,
                            source,
                            i,
                            total,
                            encoded.width(),
                            encoded.height(),
                            encoded.originalWidth(),
                            encoded.originalHeight(),
                            encoded.format(),
                            "",
                            "",
                            chunks.get(i)
                    ));
                }
                if (showActionBarFeedback && minecraft.player != null) {
                    minecraft.player.displayClientMessage(Component.translatable("aurelia.vision.shared"), true);
                }
            });
        });
    }

    private static int[] copyPixelsAsArgb(NativeImage image, int width, int height) {
        int[] argb = new int[width * height];
        for (int y = 0; y < height; y++) {
            int rowOffset = y * width;
            for (int x = 0; x < width; x++) {
                // Minecraft 1.21.1 NativeImage.getPixelRGBA returns 0xAABBGGRR (ABGR).
                argb[rowOffset + x] = VisionImageEncoder.abgrToArgb(image.getPixelRGBA(x, y));
            }
        }
        return argb;
    }

    private static void sendError(String requestId, String source, String errorCode, String errorMessage) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getConnection() == null) {
            return;
        }
        PacketDistributor.sendToServer(VisionCaptureResponsePayload.error(requestId, source, errorCode, errorMessage));
    }

    public static void clear() {
        lastHotkeyAtMs = 0L;
    }

    private static boolean isVisionAllowed() {
        try {
            return AureliaClientConfig.ALLOW_VISION_CAPTURE.get();
        } catch (IllegalStateException notLoadedYet) {
            return true;
        }
    }

    private static String safeHotkeyFormat() {
        try {
            return VisionCaptureSpec.normalizeFormat(AureliaClientConfig.VISION_HOTKEY_FORMAT.get());
        } catch (IllegalStateException | IllegalArgumentException ignored) {
            return VisionCaptureSpec.FORMAT_JPEG;
        }
    }

    private static int safeHotkeyMaxWidth() {
        try {
            return Math.clamp(AureliaClientConfig.VISION_HOTKEY_MAX_WIDTH.get(),
                    VisionCaptureSpec.MIN_WIDTH, VisionCaptureSpec.MAX_WIDTH);
        } catch (IllegalStateException ignored) {
            return VisionCaptureSpec.DEFAULT_WIDTH;
        }
    }

    private static int safeHotkeyMaxHeight() {
        try {
            return Math.clamp(AureliaClientConfig.VISION_HOTKEY_MAX_HEIGHT.get(),
                    VisionCaptureSpec.MIN_HEIGHT, VisionCaptureSpec.MAX_HEIGHT);
        } catch (IllegalStateException ignored) {
            return VisionCaptureSpec.DEFAULT_HEIGHT;
        }
    }
}

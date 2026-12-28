package dev.aurelia.config;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Client-only NeoForge configuration ({@code aurelia-client.toml}).
 * Registered strictly from {@code AureliaClientMod} on {@code Dist.CLIENT}.
 */
public final class AureliaClientConfig {

    public static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue ANTI_PAUSE;
    public static final ModConfigSpec.BooleanValue SHOW_OVERHEAD_STATUS;
    public static final ModConfigSpec.BooleanValue SHOW_HUD_STATUS;
    public static final ModConfigSpec.BooleanValue SHOW_GHOST_PREVIEW;
    public static final ModConfigSpec.DoubleValue GHOST_PREVIEW_OPACITY;
    public static final ModConfigSpec.IntValue GHOST_PREVIEW_MAX_RENDER_BLOCKS;
    public static final ModConfigSpec.ConfigValue<String> GHOST_PREVIEW_RENDER_MODE;
    public static final ModConfigSpec.BooleanValue SHOW_GHOST_PREVIEW_INSPECTOR;
    public static final ModConfigSpec.ConfigValue<String> GHOST_PREVIEW_INSPECTOR_MODE;
    public static final ModConfigSpec.DoubleValue GHOST_PREVIEW_INSPECTOR_MAX_DISTANCE;
    public static final ModConfigSpec.BooleanValue ALLOW_VISION_CAPTURE;
    public static final ModConfigSpec.BooleanValue SHOW_VISION_INDICATOR;
    public static final ModConfigSpec.ConfigValue<String> VISION_HOTKEY_FORMAT;
    public static final ModConfigSpec.IntValue VISION_HOTKEY_MAX_WIDTH;
    public static final ModConfigSpec.IntValue VISION_HOTKEY_MAX_HEIGHT;

    public static final ModConfigSpec SPEC;

    static {
        BUILDER.push("client");

        ANTI_PAUSE = BUILDER
                .comment("Keep the Singleplayer integrated server ticking when ESC or Alt+Tab opens a pause screen while Muse is connected.")
                .define("antiPause", true);

        SHOW_OVERHEAD_STATUS = BUILDER
                .comment("Render Muse's subtle activity status tag (e.g., thinking..., idle) on her overhead nameplate.")
                .define("showOverheadStatus", true);

        SHOW_HUD_STATUS = BUILDER
                .comment("Render a compact companion status badge in the top-left HUD corner while Muse is online.")
                .define("showHudStatus", true);

        SHOW_GHOST_PREVIEW = BUILDER
                .comment("Render the optional 3D translucent Ghost Preview when Muse proposes a blueprint build.")
                .define("showGhostPreview", true);

        GHOST_PREVIEW_OPACITY = BUILDER
                .comment("Opacity multiplier (0.1 to 0.9) for rendered ghost preview blocks.")
                .defineInRange("ghostPreviewOpacity", 0.35, 0.1, 0.9);

        GHOST_PREVIEW_MAX_RENDER_BLOCKS = BUILDER
                .comment("Maximum number of ghost preview blocks rendered per frame for smooth FPS.")
                .defineInRange("ghostPreviewMaxRenderBlocks", 1500, 100, 8000);

        GHOST_PREVIEW_RENDER_MODE = BUILDER
                .comment("Default 3D ghost preview render mode: 'models' (real translucent block models) or 'boxes' (legacy tinted cubes).")
                .define("ghostPreviewRenderMode", "models");

        SHOW_GHOST_PREVIEW_INSPECTOR = BUILDER
                .comment("Show the top-right Crosshair Ghost Block Inspector HUD card when aiming at a ghost preview block (if false, disables both built-in card and Jade integration).")
                .define("showGhostPreviewInspector", true);

        GHOST_PREVIEW_INSPECTOR_MODE = BUILDER
                .comment("Ghost Block Inspector integration mode: 'auto' (use Jade when installed, hide built-in card if WTHIT/TOP is present, else show built-in), 'always' (always show built-in card), or 'never' (disable both).")
                .define("ghostPreviewInspectorMode", "auto");

        GHOST_PREVIEW_INSPECTOR_MAX_DISTANCE = BUILDER
                .comment("Maximum raycast distance in blocks (4.0 to 64.0) for the Ghost Block Inspector HUD.")
                .defineInRange("ghostPreviewInspectorMaxDistance", 24.0, 4.0, 64.0);

        ALLOW_VISION_CAPTURE = BUILDER
                .comment("Privacy toggle: allow the server to request on-demand single frames from your Minecraft framebuffer via POST /vision/capture_player_view.")
                .define("allowVisionCapture", true);

        SHOW_VISION_INDICATOR = BUILDER
                .comment("Show a subtle transient HUD indicator whenever a frame is captured or shared with Muse.")
                .define("showVisionIndicator", true);

        VISION_HOTKEY_FORMAT = BUILDER
                .comment("Default image format for the optional manual share hotkey ('jpeg' or 'png').")
                .define("visionHotkeyFormat", "jpeg");

        VISION_HOTKEY_MAX_WIDTH = BUILDER
                .comment("Maximum capture width in pixels for the optional manual share hotkey (128 to 1280).")
                .defineInRange("visionHotkeyMaxWidth", 640, 128, 1280);

        VISION_HOTKEY_MAX_HEIGHT = BUILDER
                .comment("Maximum capture height in pixels for the optional manual share hotkey (128 to 720).")
                .defineInRange("visionHotkeyMaxHeight", 360, 128, 720);

        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    private AureliaClientConfig() {
    }
}

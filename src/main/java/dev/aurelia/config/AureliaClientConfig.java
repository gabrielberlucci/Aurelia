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

        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    private AureliaClientConfig() {
    }
}

package dev.aurelia.config;

import dev.aurelia.bridge.BridgeState;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.security.SecureRandom;
import java.util.HexFormat;

/**
 * NeoForge common configuration for the Aurelia companion mod and BrainBridge server.
 */
public final class AureliaConfig {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    public static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue BRIDGE_ENABLED;
    public static final ModConfigSpec.ConfigValue<String> BRIDGE_HOST;
    public static final ModConfigSpec.IntValue BRIDGE_PORT;
    public static final ModConfigSpec.ConfigValue<String> BRIDGE_API_KEY;
    public static final ModConfigSpec.LongValue BRIDGE_REQUEST_TIMEOUT_MS;
    public static final ModConfigSpec.ConfigValue<String> AUTONOMY_DEFAULT_MODE;
    public static final ModConfigSpec.IntValue PLAYER_MAX_CHUNK_RADIUS;
    public static final ModConfigSpec.IntValue PLAYER_NEARBY_SCAN_RADIUS;
    public static final ModConfigSpec.IntValue COOP_BED_SEARCH_RADIUS;

    public static final ModConfigSpec SPEC;

    static {
        BUILDER.push("bridge");

        BRIDGE_ENABLED = BUILDER
                .comment("Enable the embedded BrainBridge HTTP/OpenAPI server on server startup.")
                .define("enabled", true);

        BRIDGE_HOST = BUILDER
                .comment("Loopback bind address for BrainBridge (recommended: 127.0.0.1).")
                .define("host", "127.0.0.1");

        BRIDGE_PORT = BUILDER
                .comment("TCP port for BrainBridge HTTP server.")
                .defineInRange("port", 8765, 1, 65535);

        BRIDGE_API_KEY = BUILDER
                .comment("Secret token required in X-Muse-Api-Key. Auto-generated on first boot if blank.")
                .define("apiKey", "");

        BRIDGE_REQUEST_TIMEOUT_MS = BUILDER
                .comment("Timeout in milliseconds when marshaling HTTP work onto the Minecraft server thread.")
                .defineInRange("requestTimeoutMs", 5000L, 500L, 60000L);

        BUILDER.pop();

        BUILDER.push("autonomy");

        AUTONOMY_DEFAULT_MODE = BUILDER
                .comment("Default companion autonomy mode: off, assist, or partner.")
                .define("defaultMode", "partner");

        BUILDER.pop();

        BUILDER.push("player");

        PLAYER_MAX_CHUNK_RADIUS = BUILDER
                .comment("Maximum chunk tracking/loading radius maintained around the synthetic companion (2 to 10).")
                .defineInRange("maxChunkRadius", 4, 2, 10);

        PLAYER_NEARBY_SCAN_RADIUS = BUILDER
                .comment("Radius in blocks for nearby players and entities reported in GET /world/state snapshots.")
                .defineInRange("nearbyScanRadius", 32, 8, 128);

        BUILDER.pop();

        BUILDER.push("coop");

        COOP_BED_SEARCH_RADIUS = BUILDER
                .comment("Radius in blocks to search for a free bed when a real player sleeps while Muse is nearby.")
                .defineInRange("bedSearchRadius", 16, 2, 64);

        BUILDER.pop();

        SPEC = BUILDER.build();
    }

    private AureliaConfig() {
    }

    /**
     * Returns the configured API key, generating and saving a secure 256-bit hex token
     * on first boot if unset.
     */
    public static String ensureApiKey() {
        String current = BRIDGE_API_KEY.get();
        if (current != null && !current.isBlank()) {
            return current.trim();
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String generated = HEX.formatHex(bytes);
        BRIDGE_API_KEY.set(generated);
        SPEC.save();
        return generated;
    }

    public static BridgeState.AutonomyMode resolvedAutonomyMode() {
        return BridgeState.AutonomyMode.fromWire(AUTONOMY_DEFAULT_MODE.get())
                .orElse(BridgeState.AutonomyMode.PARTNER);
    }

    public static int resolvedMaxChunkRadius() {
        return Math.clamp(PLAYER_MAX_CHUNK_RADIUS.get(), 2, 10);
    }

    public static int resolvedNearbyScanRadius() {
        return Math.clamp(PLAYER_NEARBY_SCAN_RADIUS.get(), 8, 128);
    }

    public static int resolvedBedSearchRadius() {
        return Math.clamp(COOP_BED_SEARCH_RADIUS.get(), 2, 64);
    }
}

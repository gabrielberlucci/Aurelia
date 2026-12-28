package dev.aurelia.config;

import dev.aurelia.bridge.BridgeState;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * NeoForge common configuration for the Aurelia companion mod and BrainBridge server.
 */
public final class AureliaConfig {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    public static final List<String> DEFAULT_RARE_ITEMS = List.of(
            "minecraft:nether_star",
            "minecraft:beacon",
            "minecraft:elytra",
            "minecraft:dragon_egg",
            "minecraft:totem_of_undying",
            "minecraft:netherite_ingot",
            "minecraft:netherite_scrap",
            "minecraft:heavy_core",
            "minecraft:enchanted_golden_apple",
            "minecraft:heart_of_the_sea"
    );

    public static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue BRIDGE_ENABLED;
    public static final ModConfigSpec.ConfigValue<String> BRIDGE_HOST;
    public static final ModConfigSpec.IntValue BRIDGE_PORT;
    public static final ModConfigSpec.ConfigValue<String> BRIDGE_API_KEY;
    public static final ModConfigSpec.LongValue BRIDGE_REQUEST_TIMEOUT_MS;
    public static final ModConfigSpec.ConfigValue<String> AUTONOMY_DEFAULT_MODE;
    public static final ModConfigSpec.IntValue AUTONOMY_IDLE_SNAPSHOT_SECONDS;
    public static final ModConfigSpec.IntValue AUTONOMY_SNAPSHOT_COOLDOWN_SECONDS;
    public static final ModConfigSpec.IntValue AUTONOMY_MAX_OPPORTUNITIES;
    public static final ModConfigSpec.IntValue PLAYER_MAX_CHUNK_RADIUS;
    public static final ModConfigSpec.IntValue PLAYER_NEARBY_SCAN_RADIUS;
    public static final ModConfigSpec.IntValue COOP_BED_SEARCH_RADIUS;

    public static final ModConfigSpec.BooleanValue SAFETY_DESTRUCTIVE_PATHFINDING;
    public static final ModConfigSpec.IntValue SAFETY_CONFIRMATION_TIMEOUT_SECONDS;
    public static final ModConfigSpec.IntValue SAFETY_RESCUE_COOLDOWN_SECONDS;
    public static final ModConfigSpec.IntValue SAFETY_RESCUE_COMBAT_LOCK_SECONDS;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> SAFETY_RARE_ITEMS;

    public static final ModConfigSpec.IntValue LOCOMOTION_MAX_PATH_NODES;
    public static final ModConfigSpec.IntValue LOCOMOTION_MAX_SCAN_RADIUS;

    public static final ModConfigSpec.BooleanValue SURVIVAL_ENABLED;
    public static final ModConfigSpec.BooleanValue SURVIVAL_AUTO_COMBAT;
    public static final ModConfigSpec.BooleanValue SURVIVAL_AUTO_RESPAWN;
    public static final ModConfigSpec.IntValue SURVIVAL_EAT_HUNGER_THRESHOLD;
    public static final ModConfigSpec.DoubleValue SURVIVAL_RETREAT_HEALTH_RATIO;
    public static final ModConfigSpec.DoubleValue SURVIVAL_COMBAT_RADIUS;
    public static final ModConfigSpec.BooleanValue SURVIVAL_PREFER_NEW_FOODS;

    public static final ModConfigSpec.BooleanValue KNOWLEDGE_ENABLED;
    public static final ModConfigSpec.BooleanValue KNOWLEDGE_CACHE_ENABLED;
    public static final ModConfigSpec.IntValue KNOWLEDGE_MAX_TREE_DEPTH;
    public static final ModConfigSpec.BooleanValue KNOWLEDGE_CLIENT_SYNC_ENABLED;

    public static final ModConfigSpec.BooleanValue SKILLS_ENABLED;
    public static final ModConfigSpec.IntValue SKILLS_INSTRUCTIONS_PER_TICK;
    public static final ModConfigSpec.LongValue SKILLS_MAX_TOTAL_INSTRUCTIONS;
    public static final ModConfigSpec.IntValue SKILLS_DEFAULT_MAX_TICKS;
    public static final ModConfigSpec.IntValue SKILLS_MAX_TRACE_STEPS;
    public static final ModConfigSpec.IntValue SKILLS_MAX_CHAT_MESSAGES_PER_RUN;
    public static final ModConfigSpec.IntValue SKILLS_DIRECT_BLUEPRINT_MAX_BLOCKS;

    public static final ModConfigSpec.BooleanValue BUILDER_ENABLED;
    public static final ModConfigSpec.IntValue BUILDER_MAX_BLUEPRINT_BLOCKS;
    public static final ModConfigSpec.IntValue BUILDER_PLACE_COOLDOWN_TICKS;
    public static final ModConfigSpec.IntValue BUILDER_CHECKPOINT_EVERY_BLOCKS;
    public static final ModConfigSpec.BooleanValue BUILDER_REQUIRE_PREVIEW_CONFIRMATION;
    public static final ModConfigSpec.DoubleValue BUILDER_RESTOCK_MAX_DISTANCE;

    public static final ModConfigSpec.IntValue ADAPTERS_STORAGE_NETWORK_SCAN_RADIUS;
    public static final ModConfigSpec.DoubleValue ADAPTERS_COMBAT_SPELL_MIN_MANA_RATIO;
    public static final ModConfigSpec.DoubleValue ADAPTERS_JETPACK_LANDING_RESERVE_RATIO;
    public static final ModConfigSpec.BooleanValue ADAPTERS_REQUIRE_CONFIRMATION_FOR_ENDGAME_UPGRADES;
    public static final ModConfigSpec.BooleanValue ADAPTERS_ULTIMINE_ENABLED;
    public static final ModConfigSpec.IntValue ADAPTERS_ULTIMINE_MIN_TOOL_DURABILITY;
    public static final ModConfigSpec.IntValue ADAPTERS_ULTIMINE_MIN_FOOD_LEVEL;

    public static final ModConfigSpec.BooleanValue VISION_ENABLED;
    public static final ModConfigSpec.IntValue VISION_DEFAULT_MAX_WIDTH;
    public static final ModConfigSpec.IntValue VISION_DEFAULT_MAX_HEIGHT;
    public static final ModConfigSpec.IntValue VISION_MAX_ENCODED_BYTES;
    public static final ModConfigSpec.IntValue VISION_CAPTURE_TIMEOUT_MS;
    public static final ModConfigSpec.IntValue VISION_MIN_COOLDOWN_MS;

    public static final ModConfigSpec.BooleanValue MOD_API_ENABLED;
    public static final ModConfigSpec.BooleanValue MOD_API_REQUIRE_APPROVAL;
    public static final ModConfigSpec.BooleanValue MOD_API_ALLOW_READ_ONLY_GETTERS;
    public static final ModConfigSpec.BooleanValue MOD_API_BLOCK_SUSPECTED_CHEAT_METHODS;
    public static final ModConfigSpec.IntValue MOD_API_MAX_DISCOVER_METHODS;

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

        AUTONOMY_IDLE_SNAPSHOT_SECONDS = BUILDER
                .comment("Continuous idle seconds required before emitting an OpportunitySnapshot in partner mode.")
                .defineInRange("idleSnapshotSeconds", 90, 10, 1800);

        AUTONOMY_SNAPSHOT_COOLDOWN_SECONDS = BUILDER
                .comment("Minimum cooldown in seconds between automatic OpportunitySnapshot emissions.")
                .defineInRange("snapshotCooldownSeconds", 120, 15, 3600);

        AUTONOMY_MAX_OPPORTUNITIES = BUILDER
                .comment("Maximum number of opportunity items included in a single compact OpportunitySnapshot.")
                .defineInRange("maxOpportunities", 10, 3, 25);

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

        BUILDER.push("safety");

        SAFETY_DESTRUCTIVE_PATHFINDING = BUILDER
                .comment("Default setting for SafetyGuard-gated destructive pathfinding (breaking/bridging non-protected blocks) when omitted from move/follow requests.")
                .define("destructivePathfinding", true);

        SAFETY_CONFIRMATION_TIMEOUT_SECONDS = BUILDER
                .comment("Default expiration time in seconds for POST /safety/request_confirmation prompts.")
                .defineInRange("confirmationTimeoutSeconds", 60, 10, 600);

        SAFETY_RESCUE_COOLDOWN_SECONDS = BUILDER
                .comment("Cooldown in seconds between successful POST /action/rescue relocations (10 to 3600).")
                .defineInRange("rescueCooldownSeconds", 120, 10, 3600);

        SAFETY_RESCUE_COMBAT_LOCK_SECONDS = BUILDER
                .comment("Seconds after taking damage during which POST /action/rescue is blocked to prevent combat escape (0 to 120).")
                .defineInRange("rescueCombatLockSeconds", 10, 0, 120);

        SAFETY_RARE_ITEMS = BUILDER
                .comment("Item registry IDs protected by the rare-item lock unless /aurelia trust is enabled or confirmed.")
                .defineListAllowEmpty("rareItems", DEFAULT_RARE_ITEMS, () -> "minecraft:nether_star", obj -> obj instanceof String s && !s.isBlank());

        BUILDER.pop();

        BUILDER.push("locomotion");

        LOCOMOTION_MAX_PATH_NODES = BUILDER
                .comment("Maximum nodes expanded per ground or hover A* search. Searches resume across server ticks.")
                .defineInRange("maxPathNodes", 4096, 128, 16384);

        LOCOMOTION_MAX_SCAN_RADIUS = BUILDER
                .comment("Maximum allowed block scan radius for POST /world/scan (clamped 1..maxScanRadius).")
                .defineInRange("maxScanRadius", 48, 4, 48);

        BUILDER.pop();

        BUILDER.push("survival");

        SURVIVAL_ENABLED = BUILDER
                .comment("Enable 20 TPS survival reflexes (hazard escape, auto-eat, emergency totem/potions, retreat).")
                .define("enabled", true);

        SURVIVAL_AUTO_COMBAT = BUILDER
                .comment("Automatically engage nearby hostile mobs at 20 TPS. When false, Muse still defends herself against direct attackers.")
                .define("autoCombat", true);

        SURVIVAL_AUTO_RESPAWN = BUILDER
                .comment("Automatically respawn Muse after the death animation. When false (default), Muse waits in awaiting_respawn until POST /action/respawn or /aurelia respawn.")
                .define("autoRespawn", false);

        SURVIVAL_EAT_HUNGER_THRESHOLD = BUILDER
                .comment("Food level (0-20) at or below which Muse automatically eats food from inventory.")
                .defineInRange("eatHungerThreshold", 14, 1, 19);

        SURVIVAL_RETREAT_HEALTH_RATIO = BUILDER
                .comment("Health ratio (0.05-0.95) at or below which Muse equips a totem, drinks heal/regen potions, and retreats.")
                .defineInRange("retreatHealthRatio", 0.30, 0.05, 0.95);

        SURVIVAL_COMBAT_RADIUS = BUILDER
                .comment("Detection radius in blocks for nearby hostile mobs in 20 TPS combat.")
                .defineInRange("combatRadius", 16.0, 4.0, 48.0);

        SURVIVAL_PREFER_NEW_FOODS = BUILDER
                .comment("Prioritize previously uneaten foods (internal variety tracker + optional Spice of Life lookup).")
                .define("preferNewFoods", true);

        BUILDER.pop();

        BUILDER.push("knowledge");

        KNOWLEDGE_ENABLED = BUILDER
                .comment("Enable the asynchronous background modpack knowledge indexer and /knowledge/* endpoints.")
                .define("enabled", true);

        KNOWLEDGE_CACHE_ENABLED = BUILDER
                .comment("Persist and reload knowledge snapshots under <gameDir>/aurelia_cache/knowledge/<signature>/.")
                .define("cacheEnabled", true);

        KNOWLEDGE_MAX_TREE_DEPTH = BUILDER
                .comment("Maximum allowed crafting dependency tree depth for POST /knowledge/recipes/tree (1 to 8).")
                .defineInRange("maxTreeDepth", 6, 1, 8);

        KNOWLEDGE_CLIENT_SYNC_ENABLED = BUILDER
                .comment("Allow optional client modules to send capped JEI/EMI recipes and tinted block colors to the server.")
                .define("clientSyncEnabled", true);

        BUILDER.pop();

        BUILDER.push("skills");

        SKILLS_ENABLED = BUILDER
                .comment("Enable the sandboxed Lua/Cobalt skill runtime and /skills/* REST endpoints.")
                .define("enabled", true);

        SKILLS_INSTRUCTIONS_PER_TICK = BUILDER
                .comment("Maximum Cobalt Lua bytecode instructions executed per server tick before yielding cleanly.")
                .defineInRange("instructionsPerTick", 50000, 1000, 500000);

        SKILLS_MAX_TOTAL_INSTRUCTIONS = BUILDER
                .comment("Hard cap on total Lua bytecode instructions executed during a single skill run.")
                .defineInRange("maxTotalInstructions", 20000000L, 10000L, 500000000L);

        SKILLS_DEFAULT_MAX_TICKS = BUILDER
                .comment("Default wall-clock tick limit (at 20 TPS) for a single skill run.")
                .defineInRange("defaultMaxTicks", 6000, 20, 72000);

        SKILLS_MAX_TRACE_STEPS = BUILDER
                .comment("Maximum number of recent host.* step-trace entries retained for skill_failed diagnostics.")
                .defineInRange("maxTraceSteps", 50, 10, 200);

        SKILLS_MAX_CHAT_MESSAGES_PER_RUN = BUILDER
                .comment("Maximum number of host.chat() messages a single skill run may broadcast.")
                .defineInRange("maxChatMessagesPerRun", 10, 0, 50);

        SKILLS_DIRECT_BLUEPRINT_MAX_BLOCKS = BUILDER
                .comment("Maximum non-air blocks a Lua skill may place via host.build_blueprint() without preview confirmation when trust is off (0 always requires confirmation).")
                .defineInRange("directBlueprintMaxBlocks", 64, 0, 1024);

        BUILDER.pop();

        BUILDER.push("builder");

        BUILDER_ENABLED = BUILDER
                .comment("Enable the Blueprint & Schematics builder engine and /build/* endpoints.")
                .define("enabled", true);

        BUILDER_MAX_BLUEPRINT_BLOCKS = BUILDER
                .comment("Maximum non-air blocks allowed in any compiled blueprint or uploaded schematic.")
                .defineInRange("maxBlueprintBlocks", 65536, 16, 65536);

        BUILDER_PLACE_COOLDOWN_TICKS = BUILDER
                .comment("Minimum server ticks between consecutive survival block placements.")
                .defineInRange("placeCooldownTicks", 4, 1, 40);

        BUILDER_CHECKPOINT_EVERY_BLOCKS = BUILDER
                .comment("Flush atomic build checkpoints to disk after this many placed/skipped blocks.")
                .defineInRange("checkpointEveryBlocks", 16, 1, 256);

        BUILDER_REQUIRE_PREVIEW_CONFIRMATION = BUILDER
                .comment("Require player confirmation from POST /build/preview before executing builds unless /aurelia trust is active.")
                .define("requirePreviewConfirmation", true);

        BUILDER_RESTOCK_MAX_DISTANCE = BUILDER
                .comment("Maximum distance in blocks to walk to an indexed base_chest_map chest when restocking during a build.")
                .defineInRange("restockMaxDistance", 48.0, 8.0, 128.0);

        BUILDER.pop();

        BUILDER.push("adapters");

        ADAPTERS_STORAGE_NETWORK_SCAN_RADIUS = BUILDER
                .comment("Loaded-chunk scan radius around companion and base_center when discovering storage network access blocks.")
                .defineInRange("storageNetworkScanRadius", 24, 4, 64);

        ADAPTERS_COMBAT_SPELL_MIN_MANA_RATIO = BUILDER
                .comment("Minimum mana ratio threshold (0.0-1.0) for non-emergency autonomous combat spellcasting.")
                .defineInRange("combatSpellMinManaRatio", 0.20, 0.0, 1.0);

        ADAPTERS_JETPACK_LANDING_RESERVE_RATIO = BUILDER
                .comment("Minimum energy/fuel ratio (0.05-0.50) reserved for safe controlled jetpack landing descent.")
                .defineInRange("jetpackLandingReserveRatio", 0.15, 0.05, 0.50);

        ADAPTERS_REQUIRE_CONFIRMATION_FOR_ENDGAME_UPGRADES = BUILDER
                .comment("Require SafetyGuard confirmation for expensive MekaSuit/Draconic module installs and removals unless /aurelia trust is active.")
                .define("requireConfirmationForEndgameUpgrades", true);

        ADAPTERS_ULTIMINE_ENABLED = BUILDER
                .comment("Allow the companion to execute explicit ultimine=true requests via FTB Ultimine when installed.")
                .define("ultimineEnabled", true);

        ADAPTERS_ULTIMINE_MIN_TOOL_DURABILITY = BUILDER
                .comment("Minimum tool durability reserved after an FTB Ultimine burst (0 to 100).")
                .defineInRange("ultimineMinToolDurability", 5, 0, 100);

        ADAPTERS_ULTIMINE_MIN_FOOD_LEVEL = BUILDER
                .comment("Minimum companion food level (1 to 20) required to trigger FTB Ultimine in survival mode.")
                .defineInRange("ultimineMinFoodLevel", 4, 1, 20);

        BUILDER.pop();

        BUILDER.push("vision");

        VISION_ENABLED = BUILDER
                .comment("Enable on-demand single-frame client framebuffer captures via POST /vision/capture_player_view.")
                .define("enabled", true);

        VISION_DEFAULT_MAX_WIDTH = BUILDER
                .comment("Default maximum width in pixels for captured player views (128 to 1280).")
                .defineInRange("defaultMaxWidth", 640, 128, 1280);

        VISION_DEFAULT_MAX_HEIGHT = BUILDER
                .comment("Default maximum height in pixels for captured player views (128 to 720).")
                .defineInRange("defaultMaxHeight", 360, 128, 720);

        VISION_MAX_ENCODED_BYTES = BUILDER
                .comment("Maximum encoded image size in bytes accepted by the server (65536 to 1048576).")
                .defineInRange("maxEncodedBytes", 524288, 65536, 1048576);

        VISION_CAPTURE_TIMEOUT_MS = BUILDER
                .comment("Default timeout in milliseconds when awaiting a client vision capture response (1000 to 15000).")
                .defineInRange("captureTimeoutMs", 5000, 1000, 15000);

        VISION_MIN_COOLDOWN_MS = BUILDER
                .comment("Minimum cooldown in milliseconds between capture requests per player (250 to 30000).")
                .defineInRange("minCooldownMs", 1000, 250, 30000);

        BUILDER.pop();

        BUILDER.push("mod_api");

        MOD_API_ENABLED = BUILDER
                .comment("Enable the governed Dynamic Mod API Bridge (/world/inspect_block_api, /world/invoke_block_api, /mod_api/approvals).")
                .define("enabled", true);

        MOD_API_REQUIRE_APPROVAL = BUILDER
                .comment("Require first-time human chat approval before invoking modded mutator methods.")
                .define("requireApproval", true);

        MOD_API_ALLOW_READ_ONLY_GETTERS = BUILDER
                .comment("Allow safe 0-arg read-only mod getters (get*/is*/has*/can*) to execute without approval.")
                .define("allowReadOnlyGetters", true);

        MOD_API_BLOCK_SUSPECTED_CHEAT_METHODS = BUILDER
                .comment("Hard-deny mutator methods flagged as suspected resource/cheat setters instead of prompting for approval.")
                .define("blockSuspectedCheatMethods", false);

        MOD_API_MAX_DISCOVER_METHODS = BUILDER
                .comment("Maximum eligible methods returned by POST /world/inspect_block_api (16 to 256).")
                .defineInRange("maxDiscoverMethods", 64, 16, 256);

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

    public static int resolvedIdleSnapshotSeconds() {
        return Math.clamp(AUTONOMY_IDLE_SNAPSHOT_SECONDS.get(), 10, 1800);
    }

    public static int resolvedSnapshotCooldownSeconds() {
        return Math.clamp(AUTONOMY_SNAPSHOT_COOLDOWN_SECONDS.get(), 15, 3600);
    }

    public static int resolvedMaxOpportunities() {
        return Math.clamp(AUTONOMY_MAX_OPPORTUNITIES.get(), 3, 25);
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

    public static boolean resolvedDestructivePathfinding() {
        return Boolean.TRUE.equals(SAFETY_DESTRUCTIVE_PATHFINDING.get());
    }

    public static int resolvedConfirmationTimeoutSeconds() {
        return Math.clamp(SAFETY_CONFIRMATION_TIMEOUT_SECONDS.get(), 10, 600);
    }

    public static int resolvedRescueCooldownSeconds() {
        return Math.clamp(SAFETY_RESCUE_COOLDOWN_SECONDS.get(), 10, 3600);
    }

    public static int resolvedRescueCombatLockSeconds() {
        return Math.clamp(SAFETY_RESCUE_COMBAT_LOCK_SECONDS.get(), 0, 120);
    }

    public static Set<String> resolvedRareItems() {
        List<? extends String> raw = SAFETY_RARE_ITEMS.get();
        Set<String> result = new LinkedHashSet<>();
        if (raw != null) {
            for (String item : raw) {
                if (item != null && !item.isBlank()) {
                    result.add(item.trim().toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        return result;
    }

    public static int resolvedMaxPathNodes() {
        return Math.clamp(LOCOMOTION_MAX_PATH_NODES.get(), 128, 16384);
    }

    public static int resolvedMaxScanRadius() {
        return Math.clamp(LOCOMOTION_MAX_SCAN_RADIUS.get(), 4, 48);
    }

    public static boolean resolvedSurvivalEnabled() {
        return Boolean.TRUE.equals(SURVIVAL_ENABLED.get());
    }

    public static boolean resolvedSurvivalAutoCombat() {
        return Boolean.TRUE.equals(SURVIVAL_AUTO_COMBAT.get());
    }

    public static boolean resolvedSurvivalAutoRespawn() {
        return Boolean.TRUE.equals(SURVIVAL_AUTO_RESPAWN.get());
    }

    public static int resolvedEatHungerThreshold() {
        return Math.clamp(SURVIVAL_EAT_HUNGER_THRESHOLD.get(), 1, 19);
    }

    public static double resolvedRetreatHealthRatio() {
        return Math.clamp(SURVIVAL_RETREAT_HEALTH_RATIO.get(), 0.05, 0.95);
    }

    public static double resolvedCombatRadius() {
        return Math.clamp(SURVIVAL_COMBAT_RADIUS.get(), 4.0, 48.0);
    }

    public static boolean resolvedPreferNewFoods() {
        return Boolean.TRUE.equals(SURVIVAL_PREFER_NEW_FOODS.get());
    }

    public static boolean resolvedKnowledgeEnabled() {
        return Boolean.TRUE.equals(KNOWLEDGE_ENABLED.get());
    }

    public static boolean resolvedKnowledgeCacheEnabled() {
        return Boolean.TRUE.equals(KNOWLEDGE_CACHE_ENABLED.get());
    }

    public static int resolvedKnowledgeMaxTreeDepth() {
        return Math.clamp(KNOWLEDGE_MAX_TREE_DEPTH.get(), 1, 8);
    }

    public static boolean resolvedKnowledgeClientSyncEnabled() {
        return Boolean.TRUE.equals(KNOWLEDGE_CLIENT_SYNC_ENABLED.get());
    }

    public static boolean resolvedSkillsEnabled() {
        return Boolean.TRUE.equals(SKILLS_ENABLED.get());
    }

    public static int resolvedSkillsInstructionsPerTick() {
        return Math.clamp(SKILLS_INSTRUCTIONS_PER_TICK.get(), 1000, 500000);
    }

    public static long resolvedSkillsMaxTotalInstructions() {
        return Math.clamp(SKILLS_MAX_TOTAL_INSTRUCTIONS.get(), 10000L, 500000000L);
    }

    public static int resolvedSkillsDefaultMaxTicks() {
        return Math.clamp(SKILLS_DEFAULT_MAX_TICKS.get(), 20, 72000);
    }

    public static int resolvedSkillsMaxTraceSteps() {
        return Math.clamp(SKILLS_MAX_TRACE_STEPS.get(), 10, 200);
    }

    public static int resolvedSkillsMaxChatMessagesPerRun() {
        return Math.clamp(SKILLS_MAX_CHAT_MESSAGES_PER_RUN.get(), 0, 50);
    }

    public static int resolvedSkillsDirectBlueprintMaxBlocks() {
        return Math.clamp(SKILLS_DIRECT_BLUEPRINT_MAX_BLOCKS.get(), 0, 1024);
    }

    public static boolean resolvedBuilderEnabled() {
        return Boolean.TRUE.equals(BUILDER_ENABLED.get());
    }

    public static int resolvedBuilderMaxBlueprintBlocks() {
        return Math.clamp(BUILDER_MAX_BLUEPRINT_BLOCKS.get(), 16, 65536);
    }

    public static int resolvedBuilderPlaceCooldownTicks() {
        return Math.clamp(BUILDER_PLACE_COOLDOWN_TICKS.get(), 1, 40);
    }

    public static int resolvedBuilderCheckpointEveryBlocks() {
        return Math.clamp(BUILDER_CHECKPOINT_EVERY_BLOCKS.get(), 1, 256);
    }

    public static boolean resolvedBuilderRequirePreviewConfirmation() {
        return Boolean.TRUE.equals(BUILDER_REQUIRE_PREVIEW_CONFIRMATION.get());
    }

    public static double resolvedBuilderRestockMaxDistance() {
        return Math.clamp(BUILDER_RESTOCK_MAX_DISTANCE.get(), 8.0, 128.0);
    }

    public static int resolvedStorageNetworkScanRadius() {
        return Math.clamp(ADAPTERS_STORAGE_NETWORK_SCAN_RADIUS.get(), 4, 64);
    }

    public static double resolvedCombatSpellMinManaRatio() {
        return Math.clamp(ADAPTERS_COMBAT_SPELL_MIN_MANA_RATIO.get(), 0.0, 1.0);
    }

    public static double resolvedJetpackLandingReserveRatio() {
        return Math.clamp(ADAPTERS_JETPACK_LANDING_RESERVE_RATIO.get(), 0.05, 0.50);
    }

    public static boolean resolvedRequireConfirmationForEndgameUpgrades() {
        return Boolean.TRUE.equals(ADAPTERS_REQUIRE_CONFIRMATION_FOR_ENDGAME_UPGRADES.get());
    }

    public static boolean resolvedUltimineEnabled() {
        return Boolean.TRUE.equals(ADAPTERS_ULTIMINE_ENABLED.get());
    }

    public static int resolvedUltimineMinToolDurability() {
        return Math.clamp(ADAPTERS_ULTIMINE_MIN_TOOL_DURABILITY.get(), 0, 100);
    }

    public static int resolvedUltimineMinFoodLevel() {
        return Math.clamp(ADAPTERS_ULTIMINE_MIN_FOOD_LEVEL.get(), 1, 20);
    }

    public static boolean resolvedVisionEnabled() {
        return Boolean.TRUE.equals(VISION_ENABLED.get());
    }

    public static int resolvedVisionDefaultMaxWidth() {
        return Math.clamp(VISION_DEFAULT_MAX_WIDTH.get(), 128, 1280);
    }

    public static int resolvedVisionDefaultMaxHeight() {
        return Math.clamp(VISION_DEFAULT_MAX_HEIGHT.get(), 128, 720);
    }

    public static int resolvedVisionMaxEncodedBytes() {
        return Math.clamp(VISION_MAX_ENCODED_BYTES.get(), 65536, 1048576);
    }

    public static int resolvedVisionCaptureTimeoutMs() {
        return Math.clamp(VISION_CAPTURE_TIMEOUT_MS.get(), 1000, 15000);
    }

    public static int resolvedVisionMinCooldownMs() {
        return Math.clamp(VISION_MIN_COOLDOWN_MS.get(), 250, 30000);
    }

    public static boolean resolvedModApiEnabled() {
        return Boolean.TRUE.equals(MOD_API_ENABLED.get());
    }

    public static boolean resolvedModApiRequireApproval() {
        return Boolean.TRUE.equals(MOD_API_REQUIRE_APPROVAL.get());
    }

    public static boolean resolvedModApiAllowReadOnlyGetters() {
        return Boolean.TRUE.equals(MOD_API_ALLOW_READ_ONLY_GETTERS.get());
    }

    public static boolean resolvedModApiBlockSuspectedCheatMethods() {
        return Boolean.TRUE.equals(MOD_API_BLOCK_SUSPECTED_CHEAT_METHODS.get());
    }

    public static int resolvedModApiMaxDiscoverMethods() {
        return Math.clamp(MOD_API_MAX_DISCOVER_METHODS.get(), 16, 256);
    }
}

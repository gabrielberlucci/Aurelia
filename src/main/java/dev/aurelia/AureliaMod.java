package dev.aurelia;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.bridge.BrainBridgeServer;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.bridge.ServerExecutor;
import dev.aurelia.command.AureliaCommands;
import dev.aurelia.config.AureliaConfig;
import dev.aurelia.knowledge.ModpackKnowledgeService;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.player.AureliaMenus;
import dev.aurelia.player.CompanionSessionManager;
import dev.aurelia.player.IdentityStore;
import dev.aurelia.safety.AureliaWorldState;
import dev.aurelia.player.IdentityValidator;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.player.WorldStateSerializer;
import dev.aurelia.safety.PlayerBlockTracker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Core server-safe entrypoint for the Aurelia NeoForge 1.21.1 companion mod.
 * Contains no client-only class references.
 */
@Mod(AureliaMod.MOD_ID)
public final class AureliaMod {

    public static final String MOD_ID = "aurelia";
    public static final String IDENTITY_FILE_NAME = "muse_identity.json";
    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static volatile String modVersion = "unknown";
    private static volatile BridgeState activeBridgeState;

    private final BridgeState bridgeState;
    private final AdapterRegistry adapterRegistry = new AdapterRegistry();
    private BrainBridgeServer bridgeServer;
    private CompanionSessionManager sessionManager;
    private ModpackKnowledgeService knowledgeService;

    public AureliaMod(IEventBus modEventBus, ModContainer modContainer) {
        String resolvedVersion = modContainer.getModInfo().getVersion().toString();
        modVersion = (resolvedVersion == null || resolvedVersion.isBlank()) ? "unknown" : resolvedVersion;
        this.bridgeState = new BridgeState(
                modVersion,
                BridgeState.AutonomyMode.PARTNER,
                new EventQueue()
        );
        activeBridgeState = this.bridgeState;
        modContainer.registerConfig(ModConfig.Type.COMMON, AureliaConfig.SPEC);
        AureliaMenus.MENUS.register(modEventBus);
        modEventBus.addListener(AureliaPayloads::onRegisterPayloadHandlers);

        NeoForge.EVENT_BUS.addListener(this::onRegisterCommands);
        NeoForge.EVENT_BUS.addListener(this::onServerStarted);
        NeoForge.EVENT_BUS.addListener(this::onServerStopping);
        NeoForge.EVENT_BUS.addListener(this::onServerTickPost);
        NeoForge.EVENT_BUS.addListener(this::onServerChat);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(this::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(this::onEntityInteract);
        NeoForge.EVENT_BUS.addListener(this::onItemToss);
        NeoForge.EVENT_BUS.addListener(this::onItemPickupPost);
        NeoForge.EVENT_BUS.addListener(this::onLivingDamagePost);
        NeoForge.EVENT_BUS.addListener(this::onLivingDeath);
        NeoForge.EVENT_BUS.addListener(this::onBlockPlaced);
        NeoForge.EVENT_BUS.addListener(this::onBlockBroken);

        LOGGER.info("Aurelia {} initialized (server-safe core)", modVersion);
    }

    /**
     * Returns the runtime mod version loaded from NeoForge {@code ModContainer} metadata
     * (sourced from {@code gradle.properties} {@code mod_version}).
     */
    public static String modVersion() {
        return modVersion;
    }

    /**
     * Dist-safe hook invoked by the optional client module in Singleplayer whenever the integrated
     * server genuinely pauses or resumes (when {@code client.antiPause} is disabled).
     */
    public static void onClientPauseStateChanged(boolean paused) {
        BridgeState state = activeBridgeState;
        if (state != null) {
            state.setWorldPaused(paused);
        }
    }

    private void onRegisterCommands(RegisterCommandsEvent event) {
        AureliaCommands.register(
                event.getDispatcher(),
                () -> bridgeState,
                () -> sessionManager,
                () -> knowledgeService
        );
    }

    private void onServerStarted(ServerStartedEvent event) {
        MinecraftServer server = event.getServer();
        bridgeState.setWorldPaused(false);
        bridgeState.setAutonomyMode(AureliaConfig.resolvedAutonomyMode(), "config");
        AureliaWorldState worldState = AureliaWorldState.get(server.overworld());
        bridgeState.restoreTrustedMode(worldState.isTrustedMode());
        bridgeState.setTrustedModeListener(worldState::setTrustedMode);
        adapterRegistry.registerBuiltins();

        Path identityPath = FMLPaths.CONFIGDIR.get().resolve(IDENTITY_FILE_NAME);
        IdentityStore identityStore = new IdentityStore(identityPath);
        identityStore.loadOrCreate();

        Path skillsDir = FMLPaths.CONFIGDIR.get().resolve(MOD_ID).resolve("skills");
        Path schematicsDir = FMLPaths.CONFIGDIR.get().resolve(MOD_ID).resolve("schematics");

        sessionManager = new CompanionSessionManager(
                server,
                identityStore,
                bridgeState,
                adapterRegistry,
                skillsDir,
                schematicsDir,
                () -> knowledgeService,
                AureliaConfig::resolvedMaxChunkRadius,
                AureliaConfig::resolvedNearbyScanRadius,
                AureliaConfig::resolvedBedSearchRadius,
                AureliaConfig::resolvedDestructivePathfinding,
                AureliaConfig::resolvedConfirmationTimeoutSeconds,
                AureliaConfig::resolvedRareItems,
                AureliaConfig::resolvedMaxPathNodes,
                AureliaConfig::resolvedMaxScanRadius,
                AureliaConfig::resolvedSurvivalEnabled,
                AureliaConfig::resolvedSurvivalAutoCombat,
                AureliaConfig::resolvedEatHungerThreshold,
                AureliaConfig::resolvedRetreatHealthRatio,
                AureliaConfig::resolvedCombatRadius,
                AureliaConfig::resolvedPreferNewFoods,
                AureliaConfig::resolvedIdleSnapshotSeconds,
                AureliaConfig::resolvedSnapshotCooldownSeconds,
                AureliaConfig::resolvedMaxOpportunities,
                AureliaConfig::resolvedSkillsEnabled,
                AureliaConfig::resolvedSkillsInstructionsPerTick,
                AureliaConfig::resolvedSkillsMaxTotalInstructions,
                AureliaConfig::resolvedSkillsDefaultMaxTicks,
                AureliaConfig::resolvedSkillsMaxTraceSteps,
                AureliaConfig::resolvedSkillsMaxChatMessagesPerRun,
                AureliaConfig::resolvedBuilderEnabled,
                AureliaConfig::resolvedBuilderMaxBlueprintBlocks,
                AureliaConfig::resolvedBuilderPlaceCooldownTicks,
                AureliaConfig::resolvedBuilderCheckpointEveryBlocks,
                AureliaConfig::resolvedBuilderRequirePreviewConfirmation,
                AureliaConfig::resolvedBuilderRestockMaxDistance,
                AureliaConfig::resolvedStorageNetworkScanRadius,
                AureliaConfig::resolvedCombatSpellMinManaRatio,
                AureliaConfig::resolvedJetpackLandingReserveRatio,
                AureliaConfig::resolvedRequireConfirmationForEndgameUpgrades,
                AureliaConfig::resolvedVisionEnabled,
                AureliaConfig::resolvedVisionDefaultMaxWidth,
                AureliaConfig::resolvedVisionDefaultMaxHeight,
                AureliaConfig::resolvedVisionMaxEncodedBytes,
                AureliaConfig::resolvedVisionCaptureTimeoutMs,
                AureliaConfig::resolvedVisionMinCooldownMs,
                AureliaConfig::resolvedSurvivalAutoRespawn,
                AureliaConfig::resolvedRescueCooldownSeconds,
                AureliaConfig::resolvedRescueCombatLockSeconds
        );
        sessionManager.setSkillsDirectBlueprintMaxBlocksSupplier(AureliaConfig::resolvedSkillsDirectBlueprintMaxBlocks);
        Path modApiApprovalsPath = FMLPaths.CONFIGDIR.get().resolve(MOD_ID).resolve("approved_mod_methods.json");
        sessionManager.configureModApi(
                modApiApprovalsPath,
                AureliaConfig::resolvedModApiEnabled,
                AureliaConfig::resolvedModApiRequireApproval,
                AureliaConfig::resolvedModApiAllowReadOnlyGetters,
                AureliaConfig::resolvedModApiBlockSuspectedCheatMethods,
                AureliaConfig::resolvedModApiMaxDiscoverMethods
        );
        adapterRegistry.bindProviders(sessionManager.providerContext());
        AureliaPayloads.registerVisionServerHandler(sessionManager::onVisionResponsePayload);

        knowledgeService = new ModpackKnowledgeService(
                server,
                FMLPaths.GAMEDIR.get(),
                AureliaConfig::resolvedKnowledgeEnabled,
                AureliaConfig::resolvedKnowledgeCacheEnabled,
                AureliaConfig::resolvedKnowledgeMaxTreeDepth,
                AureliaConfig::resolvedKnowledgeClientSyncEnabled,
                () -> sessionManager != null ? sessionManager.unifiedStorageService() : null,
                () -> sessionManager != null ? sessionManager.activePlayer() : null
        );
        AureliaPayloads.registerKnowledgeServerHandler(knowledgeService::acceptClientSyncChunk);
        knowledgeService.startAsync(false);

        if (!AureliaConfig.BRIDGE_ENABLED.get()) {
            LOGGER.info("Aurelia BrainBridge is disabled by config");
            return;
        }

        String host = AureliaConfig.BRIDGE_HOST.get();
        int port = AureliaConfig.BRIDGE_PORT.get();
        long timeoutMs = AureliaConfig.BRIDGE_REQUEST_TIMEOUT_MS.get();
        String apiKey = AureliaConfig.ensureApiKey();

        ServerExecutor serverExecutor = ServerExecutor.of(server, timeoutMs);
        BridgeState.WorldOperations worldOperations = new MinecraftWorldOperations(
                sessionManager, adapterRegistry, knowledgeService
        );

        bridgeServer = new BrainBridgeServer(host, port, apiKey, bridgeState, serverExecutor, worldOperations);
        try {
            bridgeServer.start();
            LOGGER.info(
                    "Aurelia BrainBridge listening on http://{}:{} (X-Muse-Api-Key configured in aurelia-common.toml)",
                    host,
                    bridgeServer.boundPort()
            );
        } catch (IOException e) {
            bridgeServer = null;
            LOGGER.error("Failed to start Aurelia BrainBridge on {}:{}", host, port, e);
        }
    }

    private void onServerStopping(ServerStoppingEvent event) {
        bridgeState.setTrustedModeListener(null);
        bridgeState.restoreTrustedMode(false);
        bridgeState.setWorldPaused(false);
        AureliaPayloads.registerKnowledgeServerHandler(null);
        AureliaPayloads.registerVisionServerHandler(null);
        if (knowledgeService != null) {
            knowledgeService.cancel();
            knowledgeService = null;
        }
        if (sessionManager != null) {
            sessionManager.leave("server_stopping");
            sessionManager = null;
        }
        if (bridgeServer != null) {
            bridgeServer.close();
            bridgeServer = null;
            LOGGER.info("Aurelia BrainBridge stopped");
        }
    }

    private void onServerTickPost(ServerTickEvent.Post event) {
        if (sessionManager != null) {
            sessionManager.onServerTick();
        }
    }

    private void onServerChat(ServerChatEvent event) {
        if (event.getPlayer() instanceof SyntheticPlayer) {
            return;
        }
        if (sessionManager != null) {
            sessionManager.onRealPlayerChat(event.getPlayer(), event.getRawText());
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("player", event.getUsername());
        payload.put("uuid", event.getPlayer().getUUID().toString());
        payload.put("message", event.getRawText());
        bridgeState.eventQueue().publish("player_chat", payload);
    }

    private void onBlockPlaced(BlockEvent.EntityPlaceEvent event) {
        if (event.getLevel() instanceof ServerLevel level
                && event.getEntity() instanceof ServerPlayer player
                && !(player instanceof SyntheticPlayer)) {
            PlayerBlockTracker.get(level).markPlaced(event.getPos());
        }
    }

    private void onBlockBroken(BlockEvent.BreakEvent event) {
        if (event.getLevel() instanceof ServerLevel level) {
            PlayerBlockTracker.get(level).markBroken(event.getPos());
        }
    }

    private void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (sessionManager != null && event.getEntity() instanceof ServerPlayer serverPlayer) {
            sessionManager.onRealPlayerLoggedIn(serverPlayer);
        }
    }

    private void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (sessionManager != null && event.getEntity() instanceof ServerPlayer serverPlayer) {
            sessionManager.onRealPlayerLoggedOut(serverPlayer);
        }
    }

    private void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (sessionManager != null) {
            sessionManager.onEntityInteract(event);
        }
    }

    /**
     * Marks the real player thrower on tossed items so handoff perception still resolves the giver
     * when {@code Player#drop(ItemStack, boolean)} passes {@code dropAround=false} as {@code traceItem}.
     */
    private void onItemToss(ItemTossEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player && !(player instanceof SyntheticPlayer)) {
            event.getEntity().setThrower(player);
        }
    }

    private void onItemPickupPost(ItemEntityPickupEvent.Post event) {
        if (sessionManager != null) {
            sessionManager.onItemPickupPost(event);
        }
    }

    private void onLivingDamagePost(LivingDamageEvent.Post event) {
        if (sessionManager != null) {
            sessionManager.onLivingDamage(event);
        }
    }

    private void onLivingDeath(LivingDeathEvent event) {
        if (sessionManager != null) {
            sessionManager.onLivingDeath(event);
        }
    }

    private static final class MinecraftWorldOperations implements BridgeState.WorldOperations {

        private final CompanionSessionManager sessionManager;
        private final AdapterRegistry adapterRegistry;
        private final ModpackKnowledgeService knowledgeService;

        private MinecraftWorldOperations(
                CompanionSessionManager sessionManager,
                AdapterRegistry adapterRegistry,
                ModpackKnowledgeService knowledgeService
        ) {
            this.sessionManager = sessionManager;
            this.adapterRegistry = adapterRegistry;
            this.knowledgeService = knowledgeService;
        }

        @Override
        public BridgeState.SessionJoinResult joinCompanion() {
            return sessionManager.join("api");
        }

        @Override
        public BridgeState.SessionLeaveResult leaveCompanion() {
            return sessionManager.leave("api");
        }

        @Override
        public BridgeState.IdentityUpdateResult updateIdentity(IdentityValidator.ValidatedPatch patch) {
            return sessionManager.updateIdentity(patch);
        }

        @Override
        public Map<String, Object> listAdapters() {
            return adapterRegistry.toResponseMap();
        }

        @Override
        public Map<String, Object> callAdapter(BridgeState.AdapterCallRequest request) {
            return sessionManager.callAdapter(request);
        }

        @Override
        public Map<String, Object> teleportAction(BridgeState.TeleportActionRequest request) {
            return sessionManager.teleportAction(request);
        }

        @Override
        public Map<String, Object> commandAction(BridgeState.CommandActionRequest request) {
            return sessionManager.commandAction(request);
        }

        @Override
        public Map<String, Object> listCommands() {
            return sessionManager.listCommands();
        }

        @Override
        public WorldStateSerializer.WorldStateData readWorldState() {
            return sessionManager.captureWorldState();
        }

        @Override
        public String broadcastChat(String requestedSender, String message, String optionalStatus) {
            return sessionManager.broadcastChat(requestedSender, message, optionalStatus);
        }

        @Override
        public Map<String, Object> scanWorld(BridgeState.WorldScanRequest request) {
            return sessionManager.scanWorld(request);
        }

        @Override
        public Map<String, Object> spatialSummary(BridgeState.SpatialSummaryRequest request) {
            return sessionManager.spatialSummary(request);
        }

        @Override
        public Map<String, Object> inspectBlock(BridgeState.BlockInspectRequest request) {
            return sessionManager.inspectBlock(request);
        }

        @Override
        public Map<String, Object> inspectBlockApi(BridgeState.BlockApiInspectRequest request) {
            return sessionManager.inspectBlockApi(request);
        }

        @Override
        public Map<String, Object> invokeBlockApi(BridgeState.BlockApiInvokeRequest request) {
            return sessionManager.invokeBlockApi(request);
        }

        @Override
        public Map<String, Object> listModApiApprovals() {
            return sessionManager.listModApiApprovals();
        }

        @Override
        public Map<String, Object> requestConfirmation(BridgeState.ConfirmationRequestInput request) {
            return sessionManager.requestConfirmation(request);
        }

        @Override
        public Map<String, Object> startMoveAction(BridgeState.MoveActionRequest request) {
            return sessionManager.startMoveAction(request);
        }

        @Override
        public Map<String, Object> startFollowAction(BridgeState.FollowActionRequest request) {
            return sessionManager.startFollowAction(request);
        }

        @Override
        public Map<String, Object> startBoardVehicleAction(BridgeState.BoardVehicleRequest request) {
            return sessionManager.startBoardVehicleAction(request);
        }

        @Override
        public Map<String, Object> startMineAction(BridgeState.MineActionRequest request) {
            return sessionManager.startMineAction(request);
        }

        @Override
        public Map<String, Object> startPlaceAction(BridgeState.PlaceActionRequest request) {
            return sessionManager.startPlaceAction(request);
        }

        @Override
        public Map<String, Object> startAttackAction(BridgeState.AttackActionRequest request) {
            return sessionManager.startAttackAction(request);
        }

        @Override
        public Map<String, Object> dropItem(BridgeState.DropActionRequest request) {
            return sessionManager.dropItem(request);
        }

        @Override
        public Map<String, Object> startEatAction(BridgeState.EatActionRequest request) {
            return sessionManager.startEatAction(request);
        }

        @Override
        public Map<String, Object> startInteractAction(BridgeState.InteractActionRequest request) {
            return sessionManager.startInteractAction(request);
        }

        @Override
        public Map<String, Object> equipAction(BridgeState.EquipActionRequest request) {
            return sessionManager.equipAction(request);
        }

        @Override
        public Map<String, Object> unequipAction(BridgeState.UnequipActionRequest request) {
            return sessionManager.unequipAction(request);
        }

        @Override
        public Map<String, Object> lookAction(BridgeState.LookActionRequest request) {
            return sessionManager.lookAction(request);
        }

        @Override
        public Map<String, Object> startUseItemAction(BridgeState.UseItemActionRequest request) {
            return sessionManager.startUseItemAction(request);
        }

        @Override
        public Map<String, Object> selectHotbarSlot(BridgeState.HotbarActionRequest request) {
            return sessionManager.selectHotbarSlot(request);
        }

        @Override
        public Map<String, Object> startSleepAction(BridgeState.SleepActionRequest request) {
            return sessionManager.startSleepAction(request);
        }

        @Override
        public Map<String, Object> respawnAction() {
            return sessionManager.respawnAction();
        }

        @Override
        public Map<String, Object> rescueAction(BridgeState.RescueActionRequest request) {
            return sessionManager.rescueAction(request);
        }

        @Override
        public Map<String, Object> startInputPulseAction(BridgeState.InputPulseActionRequest request) {
            return sessionManager.startInputPulseAction(request);
        }

        @Override
        public Map<String, Object> castSpell(BridgeState.CastSpellRequest request) {
            return sessionManager.castSpell(request);
        }

        @Override
        public Map<String, Object> startCraftAction(BridgeState.CraftActionRequest request) {
            return sessionManager.startCraftAction(request);
        }

        @Override
        public Map<String, Object> startTradeAction(BridgeState.TradeActionRequest request) {
            return sessionManager.startTradeAction(request);
        }

        @Override
        public Map<String, Object> stopAction() {
            return sessionManager.stopAction();
        }

        @Override
        public Map<String, Object> readWorldMemory(String section, String dimension) {
            return sessionManager.readWorldMemory(section, dimension);
        }

        @Override
        public Map<String, Object> mutateWorldMemory(BridgeState.WorldMemoryMutationRequest request) {
            return sessionManager.mutateWorldMemory(request);
        }

        @Override
        public Map<String, Object> searchStorage(BridgeState.StorageSearchRequest request) {
            return sessionManager.searchStorage(request);
        }

        @Override
        public Map<String, Object> inspectContainer(BridgeState.ContainerInspectRequest request) {
            return sessionManager.inspectContainer(request);
        }

        @Override
        public Map<String, Object> clickContainerButton(BridgeState.ContainerClickButtonRequest request) {
            return sessionManager.clickContainerButton(request);
        }

        @Override
        public Map<String, Object> transferContainer(BridgeState.ContainerTransferRequest request) {
            return sessionManager.transferContainer(request);
        }

        @Override
        public Map<String, Object> searchKnowledgeRecipes(BridgeState.RecipeSearchRequest request) {
            return knowledgeService.searchRecipes(request);
        }

        @Override
        public Map<String, Object> buildKnowledgeRecipeTree(BridgeState.RecipeTreeRequest request) {
            return knowledgeService.buildRecipeTree(request);
        }

        @Override
        public Map<String, Object> searchKnowledgeBooks(BridgeState.BookSearchRequest request) {
            return knowledgeService.searchBooks(request);
        }

        @Override
        public Map<String, Object> queryKnowledgeBlockPalette(BridgeState.BlockPaletteRequest request) {
            return knowledgeService.queryBlockPalette(request);
        }

        @Override
        public Map<String, Object> listQuestChapters(boolean includeQuests, String groupFilter, int limit) {
            return sessionManager.listQuestChapters(includeQuests, groupFilter, limit);
        }

        @Override
        public Map<String, Object> readQuestProgress(String chapterId, String questId, String statusFilter, int limit) {
            return sessionManager.readQuestProgress(chapterId, questId, statusFilter, limit);
        }

        @Override
        public Map<String, Object> claimQuestRewards(BridgeState.QuestClaimRequest request) {
            return sessionManager.claimQuestRewards(request);
        }

        @Override
        public Map<String, Object> buildOpportunitySnapshot() {
            return sessionManager.buildOpportunitySnapshot();
        }

        @Override
        public Map<String, Object> saveSkill(BridgeState.SkillSaveRequest request) {
            return sessionManager.saveSkill(request);
        }

        @Override
        public Map<String, Object> listSkills(BridgeState.SkillListRequest request) {
            return sessionManager.listSkills(request);
        }

        @Override
        public Map<String, Object> runSkill(BridgeState.SkillRunRequest request) {
            return sessionManager.runSkill(request);
        }

        @Override
        public Map<String, Object> createBlueprint(BridgeState.BuildBlueprintCreateRequest request) {
            return sessionManager.createBlueprint(request);
        }

        @Override
        public Map<String, Object> uploadSchematic(BridgeState.BuildSchematicUploadRequest request) {
            return sessionManager.uploadSchematic(request);
        }

        @Override
        public Map<String, Object> listSchematics(String format, String query, boolean includePalette) {
            return sessionManager.listSchematics(format, query, includePalette);
        }

        @Override
        public Map<String, Object> calculateBom(BridgeState.BuildBomRequest request) {
            return sessionManager.calculateBom(request);
        }

        @Override
        public Map<String, Object> previewBuild(BridgeState.BuildPreviewRequest request) {
            return sessionManager.previewBuild(request);
        }

        @Override
        public Map<String, Object> executeBuild(BridgeState.BuildExecuteRequest request) {
            return sessionManager.executeBuild(request);
        }

        @Override
        public Map<String, Object> getBuildCheckpoint(String buildId) {
            return sessionManager.getBuildCheckpoint(buildId);
        }

        @Override
        public CompletableFuture<Map<String, Object>> requestPlayerViewCapture(BridgeState.VisionCaptureRequest request) {
            return sessionManager.requestPlayerViewCapture(request);
        }
    }
}

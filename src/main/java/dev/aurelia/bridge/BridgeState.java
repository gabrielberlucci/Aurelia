package dev.aurelia.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.aurelia.autonomy.OpportunityItem;
import dev.aurelia.autonomy.OpportunityPolicy;
import dev.aurelia.player.IdentityValidator;
import dev.aurelia.player.WorldStateSerializer;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Shared runtime state for the BrainBridge HTTP server and {@code /aurelia} commands.
 * Pure Java so offline bridge tests run without loading Minecraft classes.
 */
public final class BridgeState {

    private final String modVersion;
    private final EventQueue eventQueue;
    private final BrainActivityTracker brainActivityTracker = new BrainActivityTracker();
    private final AtomicReference<AutonomyMode> autonomyMode;
    private final AtomicBoolean serverRunning = new AtomicBoolean(false);
    private final AtomicBoolean companionOnline = new AtomicBoolean(false);
    private final AtomicBoolean worldPaused = new AtomicBoolean(false);
    private final AtomicBoolean trustedMode = new AtomicBoolean(false);
    private volatile Consumer<Boolean> trustedModeListener;
    private final AtomicReference<String> bindAddress = new AtomicReference<>("stopped");
    private final AtomicReference<Map<String, Object>> activeActionSummary = new AtomicReference<>(null);
    private final AtomicReference<OpportunityItem.OpportunitySnapshot> latestOpportunitySnapshot = new AtomicReference<>(null);
    private final AtomicBoolean snapshotUnread = new AtomicBoolean(false);

    public BridgeState(String modVersion, AutonomyMode initialAutonomy, EventQueue eventQueue) {
        this.modVersion = modVersion;
        this.autonomyMode = new AtomicReference<>(initialAutonomy != null ? initialAutonomy : AutonomyMode.PARTNER);
        this.eventQueue = eventQueue != null ? eventQueue : new EventQueue();
    }

    public String modVersion() {
        return modVersion;
    }

    public EventQueue eventQueue() {
        return eventQueue;
    }

    public BrainActivityTracker brainActivityTracker() {
        return brainActivityTracker;
    }

    public AutonomyMode autonomyMode() {
        return autonomyMode.get();
    }

    /**
     * Updates the active autonomy mode and emits an {@code autonomy_changed} event.
     */
    public AutonomyChange setAutonomyMode(AutonomyMode newMode, String source) {
        if (newMode == null) {
            throw new IllegalArgumentException("Autonomy mode must not be null");
        }
        AutonomyMode previous = autonomyMode.getAndSet(newMode);
        if (newMode != AutonomyMode.PARTNER) {
            snapshotUnread.set(false);
            latestOpportunitySnapshot.set(null);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("previous_mode", previous.wireName());
        payload.put("mode", newMode.wireName());
        payload.put("source", source == null ? "unknown" : source);
        EventQueue.BridgeEvent event = eventQueue.publish("autonomy_changed", payload);
        return new AutonomyChange(previous, newMode, event.id());
    }

    public boolean isServerRunning() {
        return serverRunning.get();
    }

    public void setServerRunning(boolean running) {
        serverRunning.set(running);
    }

    /**
     * Returns whether the synthetic companion player is currently connected.
     */
    public boolean isCompanionOnline() {
        return companionOnline.get();
    }

    public void setCompanionOnline(boolean online) {
        companionOnline.set(online);
    }

    /**
     * Returns whether the Singleplayer integrated server is currently paused
     * (only {@code true} when {@code client.antiPause} is disabled and a pause screen is active).
     */
    public boolean isWorldPaused() {
        return worldPaused.get();
    }

    /**
     * Updates the Singleplayer pause flag and emits a {@code world_pause_changed} event on transition.
     */
    public void setWorldPaused(boolean paused) {
        boolean previous = worldPaused.getAndSet(paused);
        if (previous != paused) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("world_paused", paused);
            eventQueue.publish("world_pause_changed", payload);
        }
    }

    public String bindAddress() {
        return bindAddress.get();
    }

    public void setBindAddress(String address) {
        bindAddress.set(address == null ? "stopped" : address);
    }

    /**
     * Returns whether {@code /aurelia trust} mode is currently enabled.
     */
    public boolean isTrustedMode() {
        return trustedMode.get();
    }

    /**
     * Registers an optional persistence callback invoked whenever {@link #setTrustedMode(boolean, String)} updates trust state.
     */
    public void setTrustedModeListener(Consumer<Boolean> listener) {
        this.trustedModeListener = listener;
    }

    /**
     * Restores persisted {@code /aurelia trust} state during world startup or resets it on shutdown
     * without invoking the persistence listener or publishing a synthetic event.
     */
    public void restoreTrustedMode(boolean enabled) {
        trustedMode.set(enabled);
        OpportunityItem.OpportunitySnapshot existing = latestOpportunitySnapshot.get();
        if (existing != null) {
            latestOpportunitySnapshot.set(OpportunityPolicy.reapplyTrustPolicy(existing, enabled));
        }
    }

    /**
     * Enables or disables {@code /aurelia trust} mode and publishes a {@code trust_mode_changed} event.
     */
    public TrustChange setTrustedMode(boolean enabled, String source) {
        boolean previous = trustedMode.getAndSet(enabled);
        Consumer<Boolean> listener = this.trustedModeListener;
        if (listener != null) {
            listener.accept(enabled);
        }
        OpportunityItem.OpportunitySnapshot existing = latestOpportunitySnapshot.get();
        if (existing != null) {
            latestOpportunitySnapshot.set(OpportunityPolicy.reapplyTrustPolicy(existing, enabled));
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("previous", previous);
        payload.put("trusted", enabled);
        payload.put("source", source == null ? "unknown" : source);
        EventQueue.BridgeEvent event = eventQueue.publish("trust_mode_changed", payload);
        return new TrustChange(previous, enabled, event.id());
    }

    public Map<String, Object> activeActionSummary() {
        return activeActionSummary.get();
    }

    public void setActiveActionSummary(Map<String, Object> summary) {
        activeActionSummary.set(summary == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(summary)));
    }

    /**
     * Caches the latest partner-mode {@code OpportunitySnapshot} and marks it unread for {@code GET /events/wait}.
     */
    public void setLatestOpportunitySnapshot(OpportunityItem.OpportunitySnapshot snapshot) {
        if (snapshot == null) {
            latestOpportunitySnapshot.set(null);
            snapshotUnread.set(false);
            return;
        }
        latestOpportunitySnapshot.set(OpportunityPolicy.reapplyTrustPolicy(snapshot, isTrustedMode()));
        snapshotUnread.set(true);
    }

    /**
     * Returns the latest {@code OpportunitySnapshot} with live trust policy applied, without clearing unread status.
     */
    public OpportunityItem.OpportunitySnapshot peekOpportunitySnapshot() {
        if (autonomyMode.get() != AutonomyMode.PARTNER) {
            return null;
        }
        OpportunityItem.OpportunitySnapshot snap = latestOpportunitySnapshot.get();
        return snap == null ? null : OpportunityPolicy.reapplyTrustPolicy(snap, isTrustedMode());
    }

    /**
     * Returns and marks consumed the latest unread {@code OpportunitySnapshot} when in {@code partner} mode.
     */
    public OpportunityItem.OpportunitySnapshot consumeUnreadOpportunitySnapshot() {
        if (autonomyMode.get() != AutonomyMode.PARTNER) {
            return null;
        }
        if (!snapshotUnread.getAndSet(false)) {
            return null;
        }
        OpportunityItem.OpportunitySnapshot snap = latestOpportunitySnapshot.get();
        return snap == null ? null : OpportunityPolicy.reapplyTrustPolicy(snap, isTrustedMode());
    }

    public boolean hasUnreadOpportunitySnapshot() {
        return autonomyMode.get() == AutonomyMode.PARTNER && snapshotUnread.get() && latestOpportunitySnapshot.get() != null;
    }

    public enum AutonomyMode {
        OFF("off"),
        ASSIST("assist"),
        PARTNER("partner");

        private final String wireName;

        AutonomyMode(String wireName) {
            this.wireName = wireName;
        }

        public String wireName() {
            return wireName;
        }

        public static Optional<AutonomyMode> fromWire(String value) {
            if (value == null) {
                return Optional.empty();
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (AutonomyMode mode : values()) {
                if (mode.wireName.equals(normalized)) {
                    return Optional.of(mode);
                }
            }
            return Optional.empty();
        }
    }

    public record AutonomyChange(AutonomyMode previousMode, AutonomyMode newMode, long eventId) {
    }

    public record TrustChange(boolean previousTrusted, boolean trusted, long eventId) {
    }

    public record Vec3Input(double x, double y, double z) {
    }

    public record BlockPosInput(int x, int y, int z) {
    }

    public record WorldScanRequest(
            Vec3Input center,
            int radius,
            List<String> blockFilters,
            boolean includeEntities,
            boolean includeMultiblocks
    ) {
        public WorldScanRequest(
                Vec3Input center,
                int radius,
                List<String> blockFilters,
                boolean includeEntities
        ) {
            this(center, radius, blockFilters, includeEntities, false);
        }
    }

    public record SpatialSummaryRequest(
            Vec3Input center,
            int radius,
            boolean includeMultiblocks
    ) {
    }

    public record ConfirmationRequestInput(
            String action,
            String summary,
            String scopeKey,
            Map<String, Object> details,
            Integer timeoutSeconds
    ) {
    }

    public record MoveActionRequest(
            Vec3Input target,
            double tolerance,
            Boolean destructive,
            boolean allowFlight,
            boolean sprint,
            String confirmationId,
            String flightMode
    ) {
        public MoveActionRequest(
                Vec3Input target,
                double tolerance,
                Boolean destructive,
                boolean allowFlight,
                boolean sprint,
                String confirmationId
        ) {
            this(target, tolerance, destructive, allowFlight, sprint, confirmationId,
                    allowFlight ? "auto" : "ground_only");
        }
    }

    public record FollowActionRequest(
            String player,
            Integer entityId,
            double minDistance,
            double maxDistance,
            Boolean destructive,
            boolean allowFlight,
            String flightMode
    ) {
        public FollowActionRequest(
                String player,
                Integer entityId,
                double minDistance,
                double maxDistance,
                Boolean destructive,
                boolean allowFlight
        ) {
            this(player, entityId, minDistance, maxDistance, destructive, allowFlight,
                    allowFlight ? "auto" : "ground_only");
        }
    }

    public record BoardVehicleRequest(
            boolean dismount,
            Integer entityId,
            String type,
            double radius
    ) {
    }

    public record MineActionRequest(
            List<BlockPosInput> targets,
            boolean requireTool,
            String confirmationId,
            boolean collectDrops,
            boolean ultimine,
            String ultimineShape,
            String direction
    ) {
        public MineActionRequest(
                List<BlockPosInput> targets,
                boolean requireTool,
                String confirmationId
        ) {
            this(targets, requireTool, confirmationId, true, false, null, null);
        }

        public MineActionRequest(
                List<BlockPosInput> targets,
                boolean requireTool,
                String confirmationId,
                boolean collectDrops
        ) {
            this(targets, requireTool, confirmationId, collectDrops, false, null, null);
        }
    }

    public record PlaceActionRequest(
            String itemId,
            BlockPosInput pos,
            String near,
            String playerName,
            String face,
            boolean pullFromStorage,
            String confirmationId
    ) {
    }

    public record AttackActionRequest(
            Integer entityId,
            String entityType,
            double radius,
            String mode,
            boolean collectDrops,
            String confirmationId
    ) {
    }

    public record DropActionRequest(
            String itemId,
            Integer inventorySlot,
            Integer count,
            boolean dropAll,
            String towardPlayer,
            String confirmationId,
            Vec3Input target,
            BlockPosInput block,
            Integer pickupDelayTicks
    ) {
        public DropActionRequest(
                String itemId,
                Integer inventorySlot,
                Integer count,
                boolean dropAll,
                String towardPlayer,
                String confirmationId
        ) {
            this(itemId, inventorySlot, count, dropAll, towardPlayer, confirmationId, null, null, null);
        }

        public DropActionRequest(
                String itemId,
                Integer inventorySlot,
                Integer count,
                boolean dropAll,
                String towardPlayer,
                String confirmationId,
                Vec3Input target,
                BlockPosInput block
        ) {
            this(itemId, inventorySlot, count, dropAll, towardPlayer, confirmationId, target, block, null);
        }
    }

    public record EatActionRequest(
            String itemId,
            Integer inventorySlot
    ) {
    }

    public record InteractActionRequest(
            BlockPosInput block,
            String face,
            Integer entityId,
            String hand,
            boolean sneak,
            String confirmationId,
            boolean ultimine,
            String ultimineShape,
            boolean collectDrops,
            Vec3Input hitOffset
    ) {
        public InteractActionRequest(
                BlockPosInput block,
                String face,
                Integer entityId,
                String hand,
                boolean sneak,
                String confirmationId
        ) {
            this(block, face, entityId, hand, sneak, confirmationId, false, null, false, null);
        }

        public InteractActionRequest(
                BlockPosInput block,
                String face,
                Integer entityId,
                String hand,
                boolean sneak,
                String confirmationId,
                boolean ultimine,
                String ultimineShape,
                boolean collectDrops
        ) {
            this(block, face, entityId, hand, sneak, confirmationId, ultimine, ultimineShape, collectDrops, null);
        }
    }

    public record EquipActionRequest(
            String preset,
            String itemId,
            Integer inventorySlot,
            String targetSlot,
            Integer hotbarSlot
    ) {
        public EquipActionRequest(
                String preset,
                String itemId,
                Integer inventorySlot,
                String targetSlot
        ) {
            this(preset, itemId, inventorySlot, targetSlot, null);
        }
    }

    public record UnequipActionRequest(
            String slot,
            Integer slotIndex,
            boolean drop,
            String confirmationId
    ) {
    }

    public record LookActionRequest(
            Vec3Input target,
            BlockPosInput block,
            String face,
            Integer entityId,
            String player,
            Double yaw,
            Double pitch
    ) {
    }

    public record UseItemActionRequest(
            String hand,
            int holdTicks,
            boolean releaseOnComplete,
            Vec3Input lookAt,
            Integer entityId,
            String confirmationId
    ) {
    }

    public record HotbarActionRequest(
            int slot
    ) {
    }

    public record SleepActionRequest(
            BlockPosInput bed,
            Integer radius,
            boolean wake,
            boolean waitUntilAwake,
            String confirmationId
    ) {
    }

    public record RescueActionRequest(
            String reason,
            String mode,
            String confirmationId,
            String notes
    ) {
    }

    public record InputPulseActionRequest(
            boolean jump,
            boolean sneak,
            boolean sprint,
            double forward,
            double strafe,
            Integer durationTicks
    ) {
    }

    public record CastSpellRequest(
            String mode,
            String spellId,
            Integer targetEntityId,
            String provider
    ) {
    }

    public record AdapterCallRequest(
            String adapterId,
            String action,
            Map<String, Object> params
    ) {
    }

    public record TeleportActionRequest(
            String mode,
            String destinationId,
            String name,
            String provider,
            Vec3Input target,
            String itemId,
            String confirmationId
    ) {
    }

    public record CommandActionRequest(
            String command
    ) {
    }

    public record CraftActionRequest(
            String station,
            String mode,
            String recipeId,
            String itemId,
            String fuelItem,
            int count,
            boolean collect,
            BlockPosInput stationPos,
            Integer inventorySlot,
            Integer optionIndex,
            Integer leftSlot,
            Integer rightSlot,
            String renameText,
            String confirmationId,
            boolean pullFromStorage
    ) {
        public CraftActionRequest(
                String station,
                String mode,
                String recipeId,
                String itemId,
                String fuelItem,
                int count,
                boolean collect,
                BlockPosInput stationPos,
                Integer inventorySlot,
                Integer optionIndex,
                Integer leftSlot,
                Integer rightSlot,
                String renameText,
                String confirmationId
        ) {
            this(station, mode, recipeId, itemId, fuelItem, count, collect, stationPos,
                    inventorySlot, optionIndex, leftSlot, rightSlot, renameText, confirmationId, false);
        }
    }

    public record WorldMemoryMutationRequest(
            String action,
            String dimension,
            Double x,
            Double y,
            Double z,
            String name,
            String category,
            String note,
            String key,
            String value,
            String skillId,
            JsonElement jsonValue
    ) {
        public WorldMemoryMutationRequest(
                String action,
                String dimension,
                Double x,
                Double y,
                Double z,
                String name,
                String category,
                String note,
                String key,
                String value
        ) {
            this(action, dimension, x, y, z, name, category, note, key, value, null, null);
        }
    }

    public record SkillSaveRequest(
            String skillId,
            String modId,
            String modVersion,
            String title,
            String description,
            String source,
            List<String> tags,
            JsonObject paramsSchema
    ) {
    }

    public record SkillListRequest(
            String modId,
            String modVersion,
            String tag,
            boolean compatibleOnly,
            boolean includeSource,
            String skillId
    ) {
    }

    public record SkillRunRequest(
            String skillId,
            String source,
            JsonObject params,
            Integer maxTicks,
            boolean dryValidateOnly
    ) {
    }

    public record BuildBlueprintCreateRequest(
            JsonObject spec,
            boolean overwrite
    ) {
    }

    public record BuildSchematicUploadRequest(
            String filename,
            String format,
            String contentBase64,
            boolean overwrite
    ) {
    }

    public record BuildBomRequest(
            String blueprintId,
            BlockPosInput origin,
            String dimension,
            int rotation,
            String mirror,
            Map<String, String> paletteRemap,
            boolean suggestRemaps
    ) {
    }

    public record BuildPreviewRequest(
            String action,
            String blueprintId,
            BlockPosInput origin,
            String dimension,
            int rotation,
            String mirror,
            Map<String, String> paletteRemap
    ) {
    }

    public record BuildExecuteRequest(
            String blueprintId,
            String resumeBuildId,
            BlockPosInput origin,
            String dimension,
            int rotation,
            String mirror,
            Map<String, String> paletteRemap,
            boolean clearObstructions,
            String confirmationId
    ) {
    }

    public record StorageSearchRequest(
            String query,
            String dimension,
            Double maxDistance,
            List<String> tiers,
            int limit
    ) {
    }

    public record BlockInspectRequest(
            BlockPosInput pos,
            String dimension,
            boolean includeNbt,
            boolean includeContainerData
    ) {
    }

    public record BlockApiInspectRequest(
            BlockPosInput pos,
            String dimension,
            boolean includeMenu
    ) {
    }

    public record BlockApiInvokeRequest(
            BlockPosInput pos,
            String dimension,
            String hopPath,
            String method,
            List<Object> args,
            List<String> paramTypes,
            String target,
            String approvalId,
            String confirmationId
    ) {
    }

    public record ContainerClickButtonRequest(
            BlockPosInput pos,
            String dimension,
            int buttonId,
            String confirmationId
    ) {
    }

    public record ContainerInspectRequest(
            BlockPosInput pos,
            String dimension,
            String probeItem,
            Integer probeInventorySlot,
            boolean moveIfNeeded,
            boolean readOnly,
            String side,
            String confirmationId
    ) {
    }

    public record ContainerTransferRequest(
            BlockPosInput pos,
            String dimension,
            String direction,
            String itemId,
            Integer sourceSlot,
            Integer targetSlot,
            Integer count,
            String side,
            String confirmationId
    ) {
    }

    public record TradeActionRequest(
            String mode,
            Integer entityId,
            String profession,
            String itemId,
            double radius,
            Integer offerIndex,
            int count,
            String confirmationId
    ) {
    }

    public record RecipeSearchRequest(
            String q,
            String output,
            String input,
            String type,
            String mod,
            int limit
    ) {
    }

    public record RecipeTreeRequest(
            String item,
            int count,
            int maxDepth,
            boolean includeStorage,
            List<String> preferredTypes
    ) {
    }

    public record BookSearchRequest(
            String q,
            String mod,
            String book,
            String source,
            int limit
    ) {
    }

    public record BlockPaletteRequest(
            String color,
            Double maxDistance,
            Double hueMin,
            Double hueMax,
            Double satMin,
            Double satMax,
            Double lightMin,
            Double lightMax,
            String shape,
            String tag,
            String mod,
            Boolean solid,
            String q,
            int limit
    ) {
    }

    public record QuestClaimRequest(
            String questId,
            String rewardId,
            boolean claimAll
    ) {
    }

    public record VisionCaptureRequest(
            String player,
            Integer maxWidth,
            Integer maxHeight,
            String format,
            Float quality,
            Integer timeoutMs,
            String reason,
            String captureId,
            boolean useLatestShared
    ) {
    }

    public record SessionJoinResult(
            boolean companionOnline,
            boolean alreadyOnline,
            String uuid,
            String username,
            String dimension,
            double x,
            double y,
            double z,
            boolean restoredFromSave,
            long eventId
    ) {
    }

    public record SessionLeaveResult(
            boolean companionOnline,
            boolean alreadyOffline,
            String uuid,
            String username,
            long eventId
    ) {
    }

    public record IdentityUpdateResult(
            String uuid,
            String username,
            String skinSource,
            String skinModel,
            boolean hasSkinValue,
            boolean companionOnline,
            long eventId
    ) {
    }

    /**
     * World-touching callbacks invoked via {@link ServerExecutor} on the Minecraft server thread.
     */
    public interface WorldOperations {
        SessionJoinResult joinCompanion();

        SessionLeaveResult leaveCompanion();

        IdentityUpdateResult updateIdentity(IdentityValidator.ValidatedPatch patch);

        Map<String, Object> listAdapters();

        Map<String, Object> callAdapter(AdapterCallRequest request);

        Map<String, Object> teleportAction(TeleportActionRequest request);

        default Map<String, Object> commandAction(CommandActionRequest request) {
            throw new IllegalStateException("companion_offline: Command execution is unavailable.");
        }

        default Map<String, Object> listCommands() {
            throw new IllegalStateException("companion_offline: Command listing is unavailable.");
        }

        WorldStateSerializer.WorldStateData readWorldState();

        String broadcastChat(String requestedSender, String message, String optionalStatus);

        Map<String, Object> scanWorld(WorldScanRequest request);

        default Map<String, Object> spatialSummary(SpatialSummaryRequest request) {
            return ErrorHintPolicy.withHint(Map.of("ok", false, "error", "spatial_summary_unavailable"));
        }

        Map<String, Object> inspectBlock(BlockInspectRequest request);

        default Map<String, Object> inspectBlockApi(BlockApiInspectRequest request) {
            throw new IllegalStateException("companion_offline: Mod API inspection is unavailable.");
        }

        default Map<String, Object> invokeBlockApi(BlockApiInvokeRequest request) {
            throw new IllegalStateException("companion_offline: Mod API invocation is unavailable.");
        }

        default Map<String, Object> listModApiApprovals() {
            return Map.of("ok", true, "approved_count", 0, "pending_count", 0, "approved", List.of(), "pending", List.of());
        }

        Map<String, Object> requestConfirmation(ConfirmationRequestInput request);

        Map<String, Object> startMoveAction(MoveActionRequest request);

        Map<String, Object> startFollowAction(FollowActionRequest request);

        Map<String, Object> startBoardVehicleAction(BoardVehicleRequest request);

        Map<String, Object> startMineAction(MineActionRequest request);

        Map<String, Object> startPlaceAction(PlaceActionRequest request);

        Map<String, Object> startAttackAction(AttackActionRequest request);

        Map<String, Object> dropItem(DropActionRequest request);

        Map<String, Object> startEatAction(EatActionRequest request);

        Map<String, Object> startInteractAction(InteractActionRequest request);

        Map<String, Object> equipAction(EquipActionRequest request);

        Map<String, Object> unequipAction(UnequipActionRequest request);

        Map<String, Object> lookAction(LookActionRequest request);

        Map<String, Object> startUseItemAction(UseItemActionRequest request);

        Map<String, Object> selectHotbarSlot(HotbarActionRequest request);

        Map<String, Object> startSleepAction(SleepActionRequest request);

        Map<String, Object> respawnAction();

        Map<String, Object> rescueAction(RescueActionRequest request);

        Map<String, Object> startInputPulseAction(InputPulseActionRequest request);

        Map<String, Object> castSpell(CastSpellRequest request);

        Map<String, Object> startCraftAction(CraftActionRequest request);

        Map<String, Object> startTradeAction(TradeActionRequest request);

        Map<String, Object> stopAction();

        Map<String, Object> readWorldMemory(String section, String dimension);

        Map<String, Object> mutateWorldMemory(WorldMemoryMutationRequest request);

        Map<String, Object> searchStorage(StorageSearchRequest request);

        Map<String, Object> inspectContainer(ContainerInspectRequest request);

        Map<String, Object> clickContainerButton(ContainerClickButtonRequest request);

        Map<String, Object> transferContainer(ContainerTransferRequest request);

        Map<String, Object> searchKnowledgeRecipes(RecipeSearchRequest request);

        Map<String, Object> buildKnowledgeRecipeTree(RecipeTreeRequest request);

        Map<String, Object> searchKnowledgeBooks(BookSearchRequest request);

        Map<String, Object> queryKnowledgeBlockPalette(BlockPaletteRequest request);

        Map<String, Object> listQuestChapters(boolean includeQuests, String groupFilter, int limit);

        Map<String, Object> readQuestProgress(String chapterId, String questId, String statusFilter, int limit);

        Map<String, Object> claimQuestRewards(QuestClaimRequest request);

        Map<String, Object> buildOpportunitySnapshot();

        Map<String, Object> saveSkill(SkillSaveRequest request);

        Map<String, Object> listSkills(SkillListRequest request);

        Map<String, Object> runSkill(SkillRunRequest request);

        Map<String, Object> createBlueprint(BuildBlueprintCreateRequest request);

        Map<String, Object> uploadSchematic(BuildSchematicUploadRequest request);

        Map<String, Object> listSchematics(String format, String query, boolean includePalette);

        Map<String, Object> calculateBom(BuildBomRequest request);

        Map<String, Object> previewBuild(BuildPreviewRequest request);

        Map<String, Object> executeBuild(BuildExecuteRequest request);

        Map<String, Object> getBuildCheckpoint(String buildId);

        CompletableFuture<Map<String, Object>> requestPlayerViewCapture(VisionCaptureRequest request);
    }
}

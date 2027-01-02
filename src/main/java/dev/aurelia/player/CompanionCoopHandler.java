package dev.aurelia.player;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.autonomy.AutonomyIdleTracker;
import dev.aurelia.bridge.BrainActivityTracker;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.network.StatusSyncPayload;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;

/**
 * Coordinates Phase 1 co-op presence behaviors for {@link SyntheticPlayer}:
 * <ul>
 *   <li>Smart bed sleeping (joins a nearby free bed when a real player sleeps; wakes up when they do)</li>
 *   <li>Automatic nearby dropped item pickup ({@code Q})</li>
 *   <li>Right-click inventory handoff UI ({@link CompanionInventoryMenu})</li>
 *   <li>Physical expressions (head look-at on chat/interact, double-crouch greeting on join)</li>
 *   <li>Subtle HUD/overhead activity status lifecycle ({@code idle}, {@code thinking...}, {@code chatting})</li>
 * </ul>
 */
public final class CompanionCoopHandler {

    public static final String STATUS_IDLE = "idle";
    public static final String STATUS_THINKING = "thinking...";
    public static final String STATUS_CHATTING = "chatting";
    public static final String STATUS_SLEEPING = "sleeping";

    private static final Logger LOGGER = LoggerFactory.getLogger("aurelia-coop");
    private static final double ITEM_PICKUP_INFLATE_XZ = 1.6;
    private static final double ITEM_PICKUP_INFLATE_Y = 0.75;
    private static final double ITEM_HANDOFF_MAX_DISTANCE = 6.0;
    private static final double ITEM_HANDOFF_MAX_DISTANCE_SQ = ITEM_HANDOFF_MAX_DISTANCE * ITEM_HANDOFF_MAX_DISTANCE;
    private static final double ITEM_HANDOFF_LOOK_DOT = 0.2;
    private static final double CHAT_LOOK_MAX_DIST_SQ = 64.0 * 64.0;
    private static final double ITEM_GIVER_LOOK_MAX_DIST_SQ = 16.0 * 16.0;
    private static final int ITEM_GIVER_LOOK_TICKS = 20;
    private static final int GREETING_TOTAL_TICKS = 22;
    private static final int SLEEP_SEARCH_COOLDOWN_TICKS = 20;
    private static final int CHATTING_PULSE_TICKS = 60;  // 3 seconds
    private static final int EXPLICIT_CHAT_STATUS_TTL_SECONDS = 60;

    private final MinecraftServer server;
    private final IntSupplier bedSearchRadiusSupplier;
    private final ItemTransferCoalescer itemTransferCoalescer = new ItemTransferCoalescer();
    private final Map<UUID, InventoryExchangeSession> inventorySessions = new HashMap<>();
    private final Set<Integer> loggedIgnoredItemIds = new HashSet<>();
    @Nullable
    private volatile UnifiedStorageService unifiedStorageService;
    @Nullable
    private volatile AdapterRegistry adapterRegistry;
    @Nullable
    private volatile BrainActivityTracker brainActivityTracker;
    @Nullable
    private volatile EventQueue eventQueue;
    @Nullable
    private volatile AutonomyIdleTracker autonomyIdleTracker;

    private int greetingTicksRemaining = 0;
    private int sleepRetryCooldown = 0;
    private boolean explicitSleepActive = false;
    private boolean coopInitiatedSleep = false;
    private String survivalStatus = "";
    private String combatStatus = "";
    private String actionStatus = "";
    private String explicitBrainStatus = "";
    private String inferredBrainStatus = "";
    private String socialStatus = "";
    private boolean brainLinkActive = true;
    private int socialStatusTicksRemaining = 0;
    private int legacyActionRevertTicksRemaining = 0;
    private String currentStatus = STATUS_IDLE;
    @Nullable
    private SyntheticPlayer activeCompanion;
    @Nullable
    private UUID activeCompanionUuid;
    private int itemGiverLookTicks = 0;
    @Nullable
    private ServerPlayer itemGiverLookTarget;
    private float currentHealth = 0f;
    private float currentMaxHealth = 20f;
    private int currentArmor = 0;
    private int currentFoodLevel = 20;
    private int currentExperienceLevel = 0;
    private boolean lastBroadcastOnline = false;
    private String lastBroadcastStatus = "";
    private int lastBroadcastHealthHalf = -1;
    private int lastBroadcastMaxHealth = -1;
    private int lastBroadcastArmor = -1;
    private int lastBroadcastFoodLevel = -1;
    private int lastBroadcastExperienceLevel = -1;

    public CompanionCoopHandler(MinecraftServer server, IntSupplier bedSearchRadiusSupplier) {
        this.server = server;
        this.bedSearchRadiusSupplier = bedSearchRadiusSupplier;
    }

    public void setUnifiedStorageService(@Nullable UnifiedStorageService unifiedStorageService) {
        this.unifiedStorageService = unifiedStorageService;
    }

    public void setAdapterRegistry(@Nullable AdapterRegistry adapterRegistry) {
        this.adapterRegistry = adapterRegistry;
    }

    public void setBrainActivityTracker(@Nullable BrainActivityTracker brainActivityTracker) {
        this.brainActivityTracker = brainActivityTracker;
    }

    public void setEventQueue(@Nullable EventQueue eventQueue) {
        this.eventQueue = eventQueue;
    }

    public void setAutonomyIdleTracker(@Nullable AutonomyIdleTracker autonomyIdleTracker) {
        this.autonomyIdleTracker = autonomyIdleTracker;
    }

    public String currentStatus() {
        return currentStatus;
    }

    public boolean isExplicitSleepActive() {
        return explicitSleepActive;
    }

    /**
     * Marks whether the companion's current sleep was initiated explicitly via {@code POST /action/sleep}.
     * Explicit sleepers are never auto-woken by {@link #tickSmartBedSleep(SyntheticPlayer)} when no real
     * player is sleeping.
     */
    public void markExplicitSleep(boolean active) {
        this.explicitSleepActive = active;
        if (active) {
            this.coopInitiatedSleep = false;
        }
    }

    /**
     * Called right after Muse joins the world: turns toward the nearest real player,
     * queues a greeting double-crouch animation, and broadcasts initial {@code idle} status.
     */
    public void onCompanionJoined(SyntheticPlayer companion) {
        this.greetingTicksRemaining = GREETING_TOTAL_TICKS;
        this.sleepRetryCooldown = 0;
        this.explicitSleepActive = false;
        this.coopInitiatedSleep = false;
        this.survivalStatus = "";
        this.combatStatus = "";
        this.actionStatus = "";
        this.explicitBrainStatus = "";
        this.inferredBrainStatus = "";
        this.socialStatus = "";
        this.socialStatusTicksRemaining = 0;
        this.legacyActionRevertTicksRemaining = 0;
        this.brainLinkActive = true;
        this.activeCompanion = companion;
        this.activeCompanionUuid = companion.getUUID();
        this.itemGiverLookTicks = 0;
        this.itemGiverLookTarget = null;

        ServerPlayer nearest = findNearestRealPlayer(companion, CHAT_LOOK_MAX_DIST_SQ);
        if (nearest != null) {
            faceEntity(companion, nearest);
        }

        refreshResolvedStatus(companion.getUUID(), true);
    }

    /**
     * Called when Muse leaves the world: resets timers and broadcasts offline status.
     */
    public void onCompanionLeft(UUID companionUuid) {
        SyntheticPlayer companion = this.activeCompanion;
        if (companion != null) {
            flushAllInventorySessions(companion);
            for (ItemTransferCoalescer.FlushedBatch batch : itemTransferCoalescer.flushAll()) {
                publishDropTransfer(batch);
            }
        }
        inventorySessions.clear();
        itemTransferCoalescer.clear();
        this.greetingTicksRemaining = 0;
        this.sleepRetryCooldown = 0;
        this.explicitSleepActive = false;
        this.coopInitiatedSleep = false;
        this.survivalStatus = "";
        this.combatStatus = "";
        this.actionStatus = "";
        this.explicitBrainStatus = "";
        this.inferredBrainStatus = "";
        this.socialStatus = "";
        this.socialStatusTicksRemaining = 0;
        this.legacyActionRevertTicksRemaining = 0;
        this.itemGiverLookTicks = 0;
        this.itemGiverLookTarget = null;
        this.activeCompanion = null;
        this.activeCompanionUuid = null;
        this.currentStatus = "";
        this.currentHealth = 0f;
        this.currentMaxHealth = 20f;
        this.currentArmor = 0;
        this.currentFoodLevel = 20;
        this.currentExperienceLevel = 0;
        broadcastStatus(companionUuid, false, "", true);
    }

    /**
     * Sends current status snapshot to a newly logged-in real player.
     */
    public void syncStatusToPlayer(ServerPlayer realPlayer, UUID companionUuid, boolean companionOnline) {
        AureliaPayloads.sendToRealPlayer(
                realPlayer,
                new StatusSyncPayload(
                        companionUuid,
                        companionOnline,
                        companionOnline ? currentStatus : "",
                        currentHealth,
                        currentMaxHealth,
                        currentArmor,
                        currentFoodLevel,
                        currentExperienceLevel
                )
        );
    }

    /**
     * Called when a real player speaks in chat: turns Muse's head toward the speaker when idle
     * and pulses {@code thinking...} while waiting for a reply.
     */
    public void onRealPlayerChat(SyntheticPlayer companion, ServerPlayer speaker) {
        onRealPlayerChat(companion, speaker, true);
    }

    /**
     * Called when a real player speaks in chat: turns Muse's head toward the speaker only when
     * {@code allowFaceSpeaker} is true (idle), and always pulses {@code thinking...} while waiting
     * for a reply.
     */
    public void onRealPlayerChat(SyntheticPlayer companion, ServerPlayer speaker, boolean allowFaceSpeaker) {
        if (companion == null || speaker == null || !companion.isAlive()) {
            return;
        }
        if (allowFaceSpeaker
                && companion.serverLevel() == speaker.serverLevel()
                && companion.distanceToSqr(speaker) <= CHAT_LOOK_MAX_DIST_SQ) {
            faceEntity(companion, speaker);
        }
        if (!companion.isSleeping()) {
            BrainActivityTracker tracker = this.brainActivityTracker;
            if (tracker != null) {
                tracker.onPlayerEventQueued();
            }
            tickBrainActivity(companion);
            refreshResolvedStatus(companion.getUUID(), false);
        }
    }

    /**
     * Called when Muse broadcasts a chat reply (with optional explicit status override).
     */
    public void onCompanionChatSent(SyntheticPlayer companion, @Nullable String explicitStatus) {
        if (companion == null) {
            return;
        }
        if (explicitStatus != null && !explicitStatus.isBlank()) {
            String trimmed = explicitStatus.trim();
            BrainActivityTracker tracker = this.brainActivityTracker;
            if (tracker != null) {
                if (STATUS_IDLE.equalsIgnoreCase(trimmed)) {
                    tracker.clearExplicitStatus();
                } else {
                    tracker.setExplicitStatus(trimmed, EXPLICIT_CHAT_STATUS_TTL_SECONDS, true);
                }
            }
            tickBrainActivity(companion);
            refreshResolvedStatus(companion.getUUID(), false);
        } else if (!companion.isSleeping()) {
            setSocialStatus(STATUS_CHATTING, CHATTING_PULSE_TICKS);
        }
    }

    /**
     * Updates Muse's displayed HUD/overhead status label explicitly.
     */
    public void setStatus(UUID companionUuid, String status, int revertToIdleAfterTicks) {
        String normalized = (status == null || status.isBlank()) ? "" : status.trim();
        if (normalized.isEmpty() || STATUS_IDLE.equalsIgnoreCase(normalized)) {
            this.actionStatus = "";
        } else {
            this.actionStatus = normalized;
        }
        this.legacyActionRevertTicksRemaining = Math.max(0, revertToIdleAfterTicks);
        if (companionUuid != null) {
            refreshResolvedStatus(companionUuid, false);
        }
    }

    public void setSurvivalStatus(String status) {
        this.survivalStatus = normalizeStatus(status);
        refreshResolvedStatusIfOnline();
    }

    public void clearSurvivalStatus() {
        this.survivalStatus = "";
        refreshResolvedStatusIfOnline();
    }

    public void setCombatStatus(String status) {
        this.combatStatus = normalizeStatus(status);
        refreshResolvedStatusIfOnline();
    }

    public void clearCombatStatus() {
        this.combatStatus = "";
        refreshResolvedStatusIfOnline();
    }

    public void setActionStatus(String status) {
        this.actionStatus = normalizeStatus(status);
        refreshResolvedStatusIfOnline();
    }

    public void clearActionStatus() {
        this.actionStatus = "";
        refreshResolvedStatusIfOnline();
    }

    public void setSocialStatus(String status, int ticks) {
        this.socialStatus = normalizeStatus(status);
        this.socialStatusTicksRemaining = Math.max(0, ticks);
        refreshResolvedStatusIfOnline();
    }

    public void clearSocialStatus() {
        this.socialStatus = "";
        this.socialStatusTicksRemaining = 0;
        refreshResolvedStatusIfOnline();
    }

    private static String normalizeStatus(@Nullable String status) {
        return status == null ? "" : status.trim();
    }

    /**
     * Handles right-clicking Muse to open her server-backed inventory exchange UI.
     */
    public void onEntityInteract(PlayerInteractEvent.EntityInteract event, @Nullable SyntheticPlayer companion) {
        if (companion == null || event.getLevel().isClientSide()) {
            return;
        }
        if (event.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        if (event.getTarget() != companion) {
            return;
        }
        if (!(event.getEntity() instanceof ServerPlayer realPlayer) || realPlayer == companion) {
            return;
        }
        if (!companion.isAlive() || companion.isRemoved()) {
            return;
        }

        if (!companion.isSleeping()) {
            faceEntity(companion, realPlayer);
        }

        openCompanionMenu(realPlayer, companion, CompanionInventoryMenu.CompanionTab.INVENTORY, 0);
        event.setCancellationResult(InteractionResult.SUCCESS);
        event.setCanceled(true);
    }

    public void openCompanionMenu(
            ServerPlayer realPlayer,
            SyntheticPlayer companion,
            CompanionInventoryMenu.CompanionTab tab,
            int page
    ) {
        trackInventoryExchangeSession(realPlayer, companion);

        UnifiedStorageService storage = this.unifiedStorageService;
        Container backpackView = storage != null ? storage.openPrimaryBackpackContainer(companion) : null;
        Container upgradeView = storage != null ? storage.openPrimaryBackpackUpgradeContainer(companion) : null;
        boolean hasBackpack = backpackView != null && backpackView.getContainerSize() > 0;
        int upgradeSlotCount = (tab == CompanionInventoryMenu.CompanionTab.BACKPACK && upgradeView != null)
                ? Math.min(upgradeView.getContainerSize(), 6)
                : 0;

        AdapterRegistry registry = this.adapterRegistry;
        List<MuseModAdapter.CurioSlotEntry> curioEntries = (registry != null && registry.hasCuriosAccess())
                ? registry.listCurioSlots(companion).stream().filter(e -> !e.cosmetic()).toList()
                : List.of();
        boolean hasCurios = !curioEntries.isEmpty();

        int totalPages = switch (tab) {
            case BACKPACK -> hasBackpack
                    ? Math.max(1, (backpackView.getContainerSize() + CompanionInventoryMenu.BACKPACK_PAGE_SIZE - 1)
                            / CompanionInventoryMenu.BACKPACK_PAGE_SIZE)
                    : 1;
            case CURIOS -> hasCurios
                    ? Math.max(1, (curioEntries.size() + CompanionInventoryMenu.CURIOS_PAGE_SIZE - 1)
                            / CompanionInventoryMenu.CURIOS_PAGE_SIZE)
                    : 1;
            default -> 1;
        };
        int safePage = Math.max(0, Math.min(page, totalPages - 1));

        int activeSlotCount = switch (tab) {
            case INVENTORY -> CompanionInventoryMenu.INVENTORY_MAIN_SLOTS
                    + CompanionInventoryMenu.HOTBAR_SLOTS
                    + CompanionInventoryMenu.OFFHAND_SLOT_COUNT;
            case ARMOR -> CompanionInventoryMenu.ARMOR_SLOT_COUNT + CompanionInventoryMenu.OFFHAND_SLOT_COUNT;
            case BACKPACK -> hasBackpack
                    ? Math.max(0, Math.min(CompanionInventoryMenu.BACKPACK_PAGE_SIZE,
                            backpackView.getContainerSize() - safePage * CompanionInventoryMenu.BACKPACK_PAGE_SIZE))
                    : 0;
            case CURIOS -> hasCurios
                    ? Math.max(0, Math.min(CompanionInventoryMenu.CURIOS_PAGE_SIZE,
                            curioEntries.size() - safePage * CompanionInventoryMenu.CURIOS_PAGE_SIZE))
                    : 0;
        };

        List<String> curioLabels = List.of();
        if (tab == CompanionInventoryMenu.CompanionTab.CURIOS && activeSlotCount > 0) {
            int start = safePage * CompanionInventoryMenu.CURIOS_PAGE_SIZE;
            curioLabels = curioEntries.subList(start, start + activeSlotCount).stream()
                    .map(e -> (e.cosmetic() ? "cos:" : "") + e.slotType() + "[" + e.slotIndex() + "]")
                    .toList();
        }

        String titleSuffix = switch (tab) {
            case INVENTORY -> "'s Inventory";
            case ARMOR -> "'s Armor";
            case BACKPACK -> "'s Backpack";
            case CURIOS -> "'s Curios";
        };
        Component title = Component.literal(companion.companionUsername() + titleSuffix);
        final List<String> finalCurioLabels = curioLabels;
        realPlayer.openMenu(
                new SimpleMenuProvider(
                        (containerId, viewerInventory, viewer) -> new CompanionInventoryMenu(
                                containerId,
                                viewerInventory,
                                companion,
                                tab,
                                safePage,
                                totalPages,
                                backpackView,
                                upgradeView,
                                curioEntries,
                                hasBackpack,
                                hasCurios,
                                (v, nextTab, nextPage) -> {
                                    if (v instanceof ServerPlayer sp) {
                                        openCompanionMenu(sp, companion, nextTab, nextPage);
                                    }
                                }
                        ),
                        title
                ),
                buf -> CompanionInventoryMenu.writeOpenData(
                        buf, tab, safePage, totalPages, hasBackpack, hasCurios, activeSlotCount, upgradeSlotCount, finalCurioLabels
                )
        );
    }

    /**
     * Runs once per server tick while Muse is online.
     */
    public void tick(SyntheticPlayer companion) {
        if (companion == null || !companion.isAlive() || companion.isRemoved()) {
            return;
        }

        tickGreetingAnimation(companion);
        tickItemPickup(companion);
        tickItemGiverLook(companion);
        tickSmartBedSleep(companion);
        tickBrainActivity(companion);
        tickSocialStatusDecay();
        tickInventoryExchangeSessions(companion);
        tickItemTransferCoalescer();
        tickVitalsSync(companion);
        refreshResolvedStatus(companion.getUUID(), false);
    }

    private void tickVitalsSync(SyntheticPlayer companion) {
        currentHealth = Math.max(0f, companion.getHealth());
        currentMaxHealth = Math.max(1f, companion.getMaxHealth());
        currentArmor = Math.max(0, companion.getArmorValue());
        currentFoodLevel = Math.max(0, companion.getFoodData().getFoodLevel());
        currentExperienceLevel = Math.max(0, companion.experienceLevel);
    }

    private void tickBrainActivity(SyntheticPlayer companion) {
        BrainActivityTracker tracker = this.brainActivityTracker;
        if (tracker == null) {
            return;
        }
        BrainActivityTracker.BrainActivitySnapshot snapshot = tracker.snapshot();
        this.explicitBrainStatus = snapshot.explicitStatus() == null ? "" : snapshot.explicitStatus();
        this.inferredBrainStatus = snapshot.inferredStatus() == null ? "" : snapshot.inferredStatus();
        this.brainLinkActive = snapshot.brainLinkActive();
    }

    private void refreshResolvedStatus(UUID companionUuid, boolean force) {
        String resolved = CompanionStatusResolver.resolve(
                survivalStatus,
                combatStatus,
                actionStatus,
                explicitBrainStatus,
                inferredBrainStatus,
                socialStatus,
                brainLinkActive
        );
        currentStatus = resolved;
        broadcastStatus(companionUuid, true, resolved, force);
    }

    private void refreshResolvedStatusIfOnline() {
        UUID uuid = activeCompanionUuid;
        if (uuid != null) {
            refreshResolvedStatus(uuid, false);
        }
    }

    private void tickGreetingAnimation(SyntheticPlayer companion) {
        if (greetingTicksRemaining <= 0) {
            return;
        }
        if (companion.isSleeping()) {
            greetingTicksRemaining = 0;
            companion.setShiftKeyDown(false);
            return;
        }
        // Double crouch pattern across 22 ticks:
        // ticks 22..17 crouch, 16..12 stand, 11..6 crouch, 5..1 stand
        boolean crouch = (greetingTicksRemaining >= 17)
                || (greetingTicksRemaining <= 11 && greetingTicksRemaining >= 6);
        companion.setShiftKeyDown(crouch);
        companion.setPose(crouch ? Pose.CROUCHING : Pose.STANDING);
        greetingTicksRemaining--;
        if (greetingTicksRemaining == 0) {
            companion.setShiftKeyDown(false);
            companion.setPose(Pose.STANDING);
        }
    }

    /**
     * Records real-player dropped items picked up into Muse's inventory from any pickup path
     * (including vanilla {@code Player#aiStep} during {@code tickSyntheticServer}, which runs before
     * {@link #tickItemPickup(SyntheticPlayer)}).
     */
    public void onItemPickupPost(ItemEntityPickupEvent.Post event, @Nullable SyntheticPlayer companion) {
        if (companion == null || event.getPlayer() != companion || companion.level().isClientSide()) {
            return;
        }
        ItemEntity item = event.getItemEntity();
        ServerPlayer giver = resolveRealPlayerThrower(item, companion);
        if (giver == null) {
            return;
        }
        ItemStack original = event.getOriginalStack();
        if (original.isEmpty()) {
            return;
        }
        int pickedInventory = Math.max(0, original.getCount() - event.getCurrentStack().getCount());
        if (pickedInventory <= 0) {
            return;
        }
        String itemId = BuiltInRegistries.ITEM.getKey(original.getItem()).toString();
        String displayName = original.getHoverName().getString();
        LOGGER.info(
                "Recorded drop handoff from {}: {} x{} (inventory)",
                giver.getGameProfile().getName(),
                displayName,
                pickedInventory
        );
        itemTransferCoalescer.recordDrop(
                server.getTickCount(),
                giver.getUUID(),
                giver.getGameProfile().getName(),
                itemId,
                displayName,
                pickedInventory,
                ItemTransferCoalescer.DESTINATION_INVENTORY
        );
        acknowledgeGiver(companion, giver);
    }

    private void tickItemPickup(SyntheticPlayer companion) {
        if (companion.isSpectator() || companion.isDeadOrDying()) {
            return;
        }
        if (loggedIgnoredItemIds.size() > 256) {
            loggedIgnoredItemIds.clear();
        }
        AABB basePickupBox = companion.getBoundingBox().inflate(ITEM_PICKUP_INFLATE_XZ, ITEM_PICKUP_INFLATE_Y, ITEM_PICKUP_INFLATE_XZ);
        AABB searchBox = companion.getBoundingBox().inflate(ITEM_HANDOFF_MAX_DISTANCE, ITEM_HANDOFF_MAX_DISTANCE, ITEM_HANDOFF_MAX_DISTANCE);
        List<ItemEntity> items = companion.serverLevel().getEntitiesOfClass(ItemEntity.class, searchBox);
        UnifiedStorageService storage = this.unifiedStorageService;
        long tick = server.getTickCount();
        for (ItemEntity item : items) {
            if (item.isRemoved() || item.getItem().isEmpty()) {
                continue;
            }
            UUID target = item.getTarget();
            if (target != null && !target.equals(companion.getUUID())) {
                continue;
            }
            ServerPlayer giver = resolveRealPlayerThrower(item, companion);
            boolean inBasePickupBox = basePickupBox.intersects(item.getBoundingBox());
            boolean alreadyReserved = companion.getUUID().equals(target);
            boolean handoff = giver != null && (alreadyReserved || isHandoffFrom(giver, companion));
            if (giver != null && (inBasePickupBox || handoff)) {
                if (target == null) {
                    LOGGER.info(
                            "Reserving handoff item {} from {} for Muse (dist={}, inBase={})",
                            item.getItem().getHoverName().getString(),
                            giver.getGameProfile().getName(),
                            Math.sqrt(giver.distanceToSqr(companion)),
                            inBasePickupBox
                    );
                }
                // Reserve the item for Muse so the giver cannot accidentally re-pick it up during the pickup delay.
                item.setTarget(companion.getUUID());
            } else if (!inBasePickupBox) {
                if (loggedIgnoredItemIds.add(item.getId())) {
                    if (giver != null) {
                        LOGGER.info(
                                "Ignoring item {} from {} (handoff=false, dist={}, yawDot={})",
                                item.getItem().getHoverName().getString(),
                                giver.getGameProfile().getName(),
                                Math.sqrt(giver.distanceToSqr(companion)),
                                handoffLookDot(giver, companion)
                        );
                    } else {
                        LOGGER.info(
                                "Ignoring item {} with no real-player thrower (owner={})",
                                item.getItem().getHoverName().getString(),
                                item.getOwner()
                        );
                    }
                }
                continue;
            }
            if (item.hasPickUpDelay()) {
                continue;
            }
            ItemStack beforeStack = item.getItem();
            String itemId = BuiltInRegistries.ITEM.getKey(beforeStack.getItem()).toString();
            String displayName = beforeStack.getHoverName().getString();

            // Inventory pickups are recorded authoritatively by onItemPickupPost(ItemEntityPickupEvent.Post).
            item.playerTouch(companion);

            int pickedBackpack = 0;
            // Route overflow items directly into Muse's carried/Curios backpacks when her 36 slots are full
            if (storage != null && !item.isRemoved() && !item.getItem().isEmpty() && storage.hasBackpackProvider()) {
                int beforeBackpack = item.getItem().getCount();
                ItemStack remaining = item.getItem();
                StorageProvider.InsertResult inserted = storage.insertIntoBackpacks(companion, remaining);
                if (inserted.insertedCount() > 0) {
                    companion.take(item, inserted.insertedCount());
                    if (inserted.remainder().isEmpty()) {
                        item.discard();
                    } else {
                        item.setItem(inserted.remainder());
                    }
                }
                int afterBackpackCount = item.isRemoved() ? 0 : item.getItem().getCount();
                pickedBackpack = Math.max(0, beforeBackpack - afterBackpackCount);
            }

            if (giver != null && pickedBackpack > 0) {
                LOGGER.info(
                        "Recorded drop handoff from {}: {} x{} (backpack)",
                        giver.getGameProfile().getName(),
                        displayName,
                        pickedBackpack
                );
                itemTransferCoalescer.recordDrop(
                        tick,
                        giver.getUUID(),
                        giver.getGameProfile().getName(),
                        itemId,
                        displayName,
                        pickedBackpack,
                        ItemTransferCoalescer.DESTINATION_BACKPACK
                );
                acknowledgeGiver(companion, giver);
            }
        }
    }

    @Nullable
    private static ServerPlayer resolveRealPlayerThrower(ItemEntity item, SyntheticPlayer companion) {
        Entity owner = item.getOwner();
        if (owner instanceof ServerPlayer sp && !(sp instanceof SyntheticPlayer) && sp != companion) {
            return sp;
        }
        return null;
    }

    private static boolean isHandoffFrom(ServerPlayer giver, SyntheticPlayer companion) {
        if (giver == null || companion == null) {
            return false;
        }
        if (giver.serverLevel() != companion.serverLevel()) {
            return false;
        }
        if (giver.distanceToSqr(companion) > ITEM_HANDOFF_MAX_DISTANCE_SQ) {
            return false;
        }
        return handoffLookDot(giver, companion) >= ITEM_HANDOFF_LOOK_DOT;
    }

    private static double handoffLookDot(ServerPlayer giver, SyntheticPlayer companion) {
        Vec3 toCompanion = companion.position().subtract(giver.position());
        double horizontalDistSq = toCompanion.x * toCompanion.x + toCompanion.z * toCompanion.z;
        if (horizontalDistSq < 1.0E-6) {
            return 1.0;
        }
        // Use horizontal yaw so looking down at the dropped item still counts as facing Muse.
        double yawRad = Math.toRadians(giver.getYRot());
        double lookX = -Math.sin(yawRad);
        double lookZ = Math.cos(yawRad);
        return (lookX * toCompanion.x + lookZ * toCompanion.z) / Math.sqrt(horizontalDistSq);
    }

    private void acknowledgeGiver(SyntheticPlayer companion, ServerPlayer giver) {
        if (companion.isSleeping() || !combatStatus.isEmpty() || !survivalStatus.isEmpty()) {
            return;
        }
        if (companion.serverLevel() != giver.serverLevel()) {
            return;
        }
        if (companion.distanceToSqr(giver) > ITEM_GIVER_LOOK_MAX_DIST_SQ) {
            return;
        }
        this.itemGiverLookTarget = giver;
        this.itemGiverLookTicks = ITEM_GIVER_LOOK_TICKS;
        faceEntity(companion, giver);
    }

    private void tickItemGiverLook(SyntheticPlayer companion) {
        if (itemGiverLookTicks <= 0) {
            itemGiverLookTarget = null;
            return;
        }
        ServerPlayer target = itemGiverLookTarget;
        if (target == null || target.isRemoved() || companion.isSleeping()
                || !combatStatus.isEmpty() || !survivalStatus.isEmpty()
                || companion.serverLevel() != target.serverLevel()) {
            itemGiverLookTicks = 0;
            itemGiverLookTarget = null;
            return;
        }
        faceEntity(companion, target);
        itemGiverLookTicks--;
        if (itemGiverLookTicks == 0) {
            itemGiverLookTarget = null;
        }
    }

    private void tickItemTransferCoalescer() {
        long tick = server.getTickCount();
        for (ItemTransferCoalescer.FlushedBatch batch : itemTransferCoalescer.tick(tick)) {
            publishDropTransfer(batch);
        }
    }

    private void publishDropTransfer(ItemTransferCoalescer.FlushedBatch batch) {
        EventQueue queue = this.eventQueue;
        if (queue == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("player", batch.playerName());
        payload.put("uuid", batch.playerUuid().toString());
        payload.put("source", "drop");
        List<Map<String, Object>> added = new ArrayList<>(batch.items().size());
        for (ItemTransferCoalescer.ItemTransferEntry entry : batch.items()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("item", entry.itemId());
            item.put("name", entry.displayName());
            item.put("count", entry.count());
            item.put("destination", entry.destination());
            added.add(item);
        }
        payload.put("items_added", added);
        payload.put("items_removed", List.of());
        queue.publish("player_item_transfer", payload);
        BrainActivityTracker tracker = this.brainActivityTracker;
        if (tracker != null) {
            tracker.onPlayerEventQueued();
        }
        resetAutonomyIdle();
    }

    private void trackInventoryExchangeSession(ServerPlayer realPlayer, SyntheticPlayer companion) {
        if (realPlayer == null || realPlayer instanceof SyntheticPlayer) {
            return;
        }
        UUID viewerId = realPlayer.getUUID();
        InventoryExchangeSession existing = inventorySessions.get(viewerId);
        if (existing != null && !(realPlayer.containerMenu instanceof CompanionInventoryMenu)) {
            flushInventorySession(existing, companion);
            inventorySessions.remove(viewerId);
            existing = null;
        }
        if (existing == null) {
            inventorySessions.put(viewerId, new InventoryExchangeSession(
                    viewerId,
                    realPlayer.getGameProfile().getName(),
                    captureInventorySnapshot(companion)
            ));
        }
    }

    private void tickInventoryExchangeSessions(SyntheticPlayer companion) {
        if (inventorySessions.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, InventoryExchangeSession>> iterator = inventorySessions.entrySet().iterator();
        while (iterator.hasNext()) {
            InventoryExchangeSession session = iterator.next().getValue();
            ServerPlayer viewer = server.getPlayerList() != null
                    ? server.getPlayerList().getPlayer(session.playerUuid())
                    : null;
            boolean stillOpen = viewer != null
                    && !(viewer instanceof SyntheticPlayer)
                    && viewer.containerMenu instanceof CompanionInventoryMenu;
            if (stillOpen) {
                continue;
            }
            iterator.remove();
            flushInventorySession(session, companion);
        }
    }

    private void flushAllInventorySessions(SyntheticPlayer companion) {
        if (inventorySessions.isEmpty()) {
            return;
        }
        List<InventoryExchangeSession> sessions = new ArrayList<>(inventorySessions.values());
        inventorySessions.clear();
        for (InventoryExchangeSession session : sessions) {
            flushInventorySession(session, companion);
        }
    }

    private void flushInventorySession(InventoryExchangeSession session, @Nullable SyntheticPlayer companion) {
        if (session == null || companion == null) {
            return;
        }
        Map<String, ItemTransferCoalescer.SnapshotEntry> after = captureInventorySnapshot(companion);
        ItemTransferCoalescer.InventoryDiff diff = ItemTransferCoalescer.computeDiff(session.baseline(), after);
        if (!diff.isEmpty()) {
            publishInventoryUiTransfer(session, diff);
        }
    }

    private void publishInventoryUiTransfer(
            InventoryExchangeSession session,
            ItemTransferCoalescer.InventoryDiff diff
    ) {
        EventQueue queue = this.eventQueue;
        if (queue == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("player", session.playerName());
        payload.put("uuid", session.playerUuid().toString());
        payload.put("source", "inventory_ui");
        payload.put("items_added", toItemCountMaps(diff.itemsAdded()));
        payload.put("items_removed", toItemCountMaps(diff.itemsRemoved()));
        queue.publish("player_item_transfer", payload);
        BrainActivityTracker tracker = this.brainActivityTracker;
        if (tracker != null) {
            tracker.onPlayerEventQueued();
        }
        resetAutonomyIdle();
    }

    private static List<Map<String, Object>> toItemCountMaps(List<ItemTransferCoalescer.ItemCount> items) {
        List<Map<String, Object>> out = new ArrayList<>(items.size());
        for (ItemTransferCoalescer.ItemCount item : items) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("item", item.itemId());
            entry.put("name", item.displayName());
            entry.put("count", item.count());
            out.add(entry);
        }
        return out;
    }

    private Map<String, ItemTransferCoalescer.SnapshotEntry> captureInventorySnapshot(SyntheticPlayer companion) {
        List<ItemTransferCoalescer.SnapshotEntry> entries = new ArrayList<>();
        Inventory inventory = companion.getInventory();
        for (ItemStack stack : inventory.items) {
            addSnapshotEntry(entries, stack);
        }
        for (ItemStack stack : inventory.armor) {
            addSnapshotEntry(entries, stack);
        }
        for (ItemStack stack : inventory.offhand) {
            addSnapshotEntry(entries, stack);
        }
        UnifiedStorageService storage = this.unifiedStorageService;
        Container backpackView = storage != null ? storage.openPrimaryBackpackContainer(companion) : null;
        if (backpackView != null) {
            for (int i = 0; i < backpackView.getContainerSize(); i++) {
                addSnapshotEntry(entries, backpackView.getItem(i));
            }
        }
        return ItemTransferCoalescer.snapshotOf(entries);
    }

    private static void addSnapshotEntry(List<ItemTransferCoalescer.SnapshotEntry> entries, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        String itemId = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        String displayName = stack.getHoverName().getString();
        entries.add(new ItemTransferCoalescer.SnapshotEntry(itemId, displayName, stack.getCount()));
    }

    private void resetAutonomyIdle() {
        AutonomyIdleTracker tracker = this.autonomyIdleTracker;
        if (tracker != null) {
            tracker.resetIdle();
        }
    }

    /**
     * Flushes a real player's inventory exchange session when they log out.
     */
    public void onRealPlayerLoggedOut(ServerPlayer realPlayer) {
        if (realPlayer == null || realPlayer instanceof SyntheticPlayer) {
            return;
        }
        InventoryExchangeSession session = inventorySessions.remove(realPlayer.getUUID());
        if (session != null) {
            flushInventorySession(session, activeCompanion);
        }
    }

    private void tickSmartBedSleep(SyntheticPlayer companion) {
        ServerLevel level = companion.serverLevel();
        if (!companion.isSleeping()) {
            explicitSleepActive = false;
            coopInitiatedSleep = false;
            if (STATUS_SLEEPING.equals(socialStatus)) {
                clearSocialStatus();
            }
        }

        ServerPlayer sleepingRealPlayer = findSleepingRealPlayer(level, companion);

        if (sleepingRealPlayer == null) {
            sleepRetryCooldown = 0;
            // Only auto-wake sleep initiated by co-op pairing; never wake explicit POST /action/sleep.
            if (companion.isSleeping() && coopInitiatedSleep && !explicitSleepActive) {
                companion.stopSleepInBed(true, true);
                coopInitiatedSleep = false;
                if (STATUS_SLEEPING.equals(socialStatus)) {
                    clearSocialStatus();
                }
            }
            return;
        }

        if (companion.isSleeping()) {
            if (!STATUS_SLEEPING.equals(socialStatus)) {
                setSocialStatus(STATUS_SLEEPING, 0);
            }
            return;
        }

        if (sleepRetryCooldown > 0) {
            sleepRetryCooldown--;
            return;
        }
        sleepRetryCooldown = SLEEP_SEARCH_COOLDOWN_TICKS;

        if (!BedBlock.canSetSpawn(level) || companion.isPassenger()) {
            return;
        }

        int searchRadius = Math.max(2, bedSearchRadiusSupplier.getAsInt());
        BlockPos freeBedHead = findNearestFreeBedHead(level, companion.blockPosition(), sleepingRealPlayer.blockPosition(), searchRadius);
        if (freeBedHead == null) {
            return;
        }

        trySleepInBed(companion, level, freeBedHead);
    }

    private void trySleepInBed(SyntheticPlayer companion, ServerLevel level, BlockPos bedHeadPos) {
        BlockState state = level.getBlockState(bedHeadPos);
        if (!(state.getBlock() instanceof BedBlock) || state.getValue(BedBlock.OCCUPIED)) {
            return;
        }
        Direction facing = state.getValue(BedBlock.FACING);

        // Move Muse right beside the bed if she is outside vanilla's 3-block bed reach
        if (companion.blockPosition().distSqr(bedHeadPos) > 6.25) {
            Optional<Vec3> standSpot = BedBlock.findStandUpPosition(
                    EntityType.PLAYER,
                    level,
                    bedHeadPos,
                    facing,
                    companion.getYRot()
            );
            Vec3 dest = standSpot.orElseGet(() -> Vec3.atBottomCenterOf(bedHeadPos.relative(facing.getOpposite())));
            companion.teleportSafely(level, dest.x, dest.y, dest.z, companion.getYRot(), companion.getXRot());
        }

        var result = companion.startSleepInBed(bedHeadPos);
        if (result.right().isPresent()) {
            this.coopInitiatedSleep = true;
            this.explicitSleepActive = false;
            LOGGER.info("Companion {} joined nearby free bed at {}", companion.companionUsername(), bedHeadPos);
            setSocialStatus(STATUS_SLEEPING, 0);
        } else if (result.left().isPresent()) {
            LOGGER.debug("Companion {} could not sleep at {}: {}", companion.companionUsername(), bedHeadPos, result.left().get());
        }
    }

    @Nullable
    public static BlockPos findNearestFreeBedHead(
            ServerLevel level,
            BlockPos companionPos,
            @Nullable BlockPos realPlayerPos,
            int radius
    ) {
        int radiusSq = radius * radius;
        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        int minY = Math.max(level.getMinBuildHeight(), companionPos.getY() - 4);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, companionPos.getY() + 4);

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx * dx + dz * dz > radiusSq) {
                    continue;
                }
                int x = companionPos.getX() + dx;
                int z = companionPos.getZ() + dz;
                for (int y = minY; y <= maxY; y++) {
                    cursor.set(x, y, z);
                    BlockState state = level.getBlockState(cursor);
                    if (!(state.getBlock() instanceof BedBlock)) {
                        continue;
                    }
                    if (state.getValue(BedBlock.PART) != BedPart.HEAD || state.getValue(BedBlock.OCCUPIED)) {
                        continue;
                    }
                    if (realPlayerPos != null && cursor.distSqr(realPlayerPos) < 1.5) {
                        continue;
                    }
                    double distSq = cursor.distSqr(companionPos);
                    if (distSq < bestDistSq) {
                        bestDistSq = distSq;
                        best = cursor.immutable();
                    }
                }
            }
        }
        return best;
    }

    private void tickSocialStatusDecay() {
        if (socialStatusTicksRemaining > 0) {
            socialStatusTicksRemaining--;
            if (socialStatusTicksRemaining == 0) {
                socialStatus = "";
            }
        }
        if (legacyActionRevertTicksRemaining > 0) {
            legacyActionRevertTicksRemaining--;
            if (legacyActionRevertTicksRemaining == 0) {
                actionStatus = "";
            }
        }
    }

    private void broadcastStatus(UUID companionUuid, boolean online, String status, boolean force) {
        String safeStatus = status == null ? "" : status;
        int healthHalf = Math.round(currentHealth * 2f);
        int maxHealthInt = Math.round(currentMaxHealth);
        if (!force
                && lastBroadcastOnline == online
                && safeStatus.equals(lastBroadcastStatus)
                && healthHalf == lastBroadcastHealthHalf
                && maxHealthInt == lastBroadcastMaxHealth
                && currentArmor == lastBroadcastArmor
                && currentFoodLevel == lastBroadcastFoodLevel
                && currentExperienceLevel == lastBroadcastExperienceLevel) {
            return;
        }
        lastBroadcastOnline = online;
        lastBroadcastStatus = safeStatus;
        lastBroadcastHealthHalf = healthHalf;
        lastBroadcastMaxHealth = maxHealthInt;
        lastBroadcastArmor = currentArmor;
        lastBroadcastFoodLevel = currentFoodLevel;
        lastBroadcastExperienceLevel = currentExperienceLevel;
        AureliaPayloads.broadcastToRealPlayers(server, new StatusSyncPayload(
                companionUuid,
                online,
                safeStatus,
                currentHealth,
                currentMaxHealth,
                currentArmor,
                currentFoodLevel,
                currentExperienceLevel
        ));
    }

    @Nullable
    private static ServerPlayer findSleepingRealPlayer(ServerLevel level, SyntheticPlayer companion) {
        for (ServerPlayer player : level.players()) {
            if (player != companion && !(player instanceof SyntheticPlayer) && player.isSleeping()) {
                return player;
            }
        }
        return null;
    }

    @Nullable
    private static ServerPlayer findNearestRealPlayer(SyntheticPlayer companion, double maxDistSq) {
        ServerPlayer nearest = null;
        double bestDistSq = maxDistSq;
        for (ServerPlayer player : companion.serverLevel().players()) {
            if (player == companion || player instanceof SyntheticPlayer || player.isSpectator()) {
                continue;
            }
            double distSq = companion.distanceToSqr(player);
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                nearest = player;
            }
        }
        return nearest;
    }

    private static void faceEntity(SyntheticPlayer companion, ServerPlayer target) {
        companion.lookAt(EntityAnchorArgument.Anchor.EYES, target.getEyePosition());
        companion.setYBodyRot(companion.getYHeadRot());
    }

    private record InventoryExchangeSession(
            UUID playerUuid,
            String playerName,
            Map<String, ItemTransferCoalescer.SnapshotEntry> baseline
    ) {
    }
}

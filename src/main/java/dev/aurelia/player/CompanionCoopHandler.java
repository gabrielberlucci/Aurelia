package dev.aurelia.player;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.network.AureliaPayloads;
import dev.aurelia.network.StatusSyncPayload;
import dev.aurelia.provider.StorageProvider;
import dev.aurelia.storage.UnifiedStorageService;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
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
    private static final double CHAT_LOOK_MAX_DIST_SQ = 64.0 * 64.0;
    private static final int GREETING_TOTAL_TICKS = 22;
    private static final int SLEEP_SEARCH_COOLDOWN_TICKS = 20;
    private static final int THINKING_PULSE_TICKS = 240; // 12 seconds
    private static final int CHATTING_PULSE_TICKS = 60;  // 3 seconds

    private final MinecraftServer server;
    private final IntSupplier bedSearchRadiusSupplier;
    @Nullable
    private volatile UnifiedStorageService unifiedStorageService;
    @Nullable
    private volatile AdapterRegistry adapterRegistry;

    private int greetingTicksRemaining = 0;
    private int sleepRetryCooldown = 0;
    private boolean explicitSleepActive = false;
    private boolean coopInitiatedSleep = false;
    private String currentStatus = STATUS_IDLE;
    private float currentHealth = 0f;
    private float currentMaxHealth = 20f;
    private int currentArmor = 0;
    private int currentFoodLevel = 20;
    private int currentExperienceLevel = 0;
    private int transientStatusTicksRemaining = 0;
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
        this.currentStatus = STATUS_IDLE;
        this.transientStatusTicksRemaining = 0;

        ServerPlayer nearest = findNearestRealPlayer(companion, CHAT_LOOK_MAX_DIST_SQ);
        if (nearest != null) {
            faceEntity(companion, nearest);
        }

        broadcastStatus(companion.getUUID(), true, currentStatus, true);
    }

    /**
     * Called when Muse leaves the world: resets timers and broadcasts offline status.
     */
    public void onCompanionLeft(UUID companionUuid) {
        this.greetingTicksRemaining = 0;
        this.sleepRetryCooldown = 0;
        this.explicitSleepActive = false;
        this.coopInitiatedSleep = false;
        this.transientStatusTicksRemaining = 0;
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
     * Called when a real player speaks in chat: Muse turns her head toward the speaker
     * and pulses {@code thinking...} while waiting for a reply.
     */
    public void onRealPlayerChat(SyntheticPlayer companion, ServerPlayer speaker) {
        if (companion == null || speaker == null || !companion.isAlive()) {
            return;
        }
        if (companion.serverLevel() == speaker.serverLevel()
                && companion.distanceToSqr(speaker) <= CHAT_LOOK_MAX_DIST_SQ) {
            faceEntity(companion, speaker);
        }
        if (!companion.isSleeping()) {
            setStatus(companion.getUUID(), STATUS_THINKING, THINKING_PULSE_TICKS);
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
            int duration = STATUS_IDLE.equalsIgnoreCase(trimmed) ? 0 : THINKING_PULSE_TICKS;
            setStatus(companion.getUUID(), trimmed, duration);
        } else if (!companion.isSleeping()) {
            setStatus(companion.getUUID(), STATUS_CHATTING, CHATTING_PULSE_TICKS);
        }
    }

    /**
     * Updates Muse's displayed HUD/overhead status label explicitly.
     */
    public void setStatus(UUID companionUuid, String status, int revertToIdleAfterTicks) {
        String normalized = (status == null || status.isBlank()) ? STATUS_IDLE : status.trim();
        this.currentStatus = normalized;
        this.transientStatusTicksRemaining = Math.max(0, revertToIdleAfterTicks);
        broadcastStatus(companionUuid, true, normalized, false);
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
        tickSmartBedSleep(companion);
        tickStatusDecay(companion);
        tickVitalsSync(companion);
    }

    private void tickVitalsSync(SyntheticPlayer companion) {
        float health = Math.max(0f, companion.getHealth());
        float maxHealth = Math.max(1f, companion.getMaxHealth());
        int armor = Math.max(0, companion.getArmorValue());
        int foodLevel = Math.max(0, companion.getFoodData().getFoodLevel());
        int experienceLevel = Math.max(0, companion.experienceLevel);
        if (Math.round(health * 2f) != Math.round(currentHealth * 2f)
                || Math.round(maxHealth) != Math.round(currentMaxHealth)
                || armor != currentArmor
                || foodLevel != currentFoodLevel
                || experienceLevel != currentExperienceLevel) {
            currentHealth = health;
            currentMaxHealth = maxHealth;
            currentArmor = armor;
            currentFoodLevel = foodLevel;
            currentExperienceLevel = experienceLevel;
            broadcastStatus(companion.getUUID(), true, currentStatus, false);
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

    private void tickItemPickup(SyntheticPlayer companion) {
        if (companion.isSpectator() || companion.isDeadOrDying()) {
            return;
        }
        AABB pickupBox = companion.getBoundingBox().inflate(ITEM_PICKUP_INFLATE_XZ, ITEM_PICKUP_INFLATE_Y, ITEM_PICKUP_INFLATE_XZ);
        List<ItemEntity> items = companion.serverLevel().getEntitiesOfClass(ItemEntity.class, pickupBox);
        UnifiedStorageService storage = this.unifiedStorageService;
        for (ItemEntity item : items) {
            if (item.isRemoved() || item.hasPickUpDelay() || item.getItem().isEmpty()) {
                continue;
            }
            UUID target = item.getTarget();
            if (target != null && !target.equals(companion.getUUID())) {
                continue;
            }
            item.playerTouch(companion);
            // Route overflow items directly into Muse's carried/Curios backpacks when her 36 slots are full
            if (storage != null && !item.isRemoved() && !item.getItem().isEmpty() && storage.hasBackpackProvider()) {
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
            }
        }
    }

    private void tickSmartBedSleep(SyntheticPlayer companion) {
        ServerLevel level = companion.serverLevel();
        if (!companion.isSleeping()) {
            explicitSleepActive = false;
            coopInitiatedSleep = false;
            if (STATUS_SLEEPING.equals(currentStatus)) {
                setStatus(companion.getUUID(), STATUS_IDLE, 0);
            }
        }

        ServerPlayer sleepingRealPlayer = findSleepingRealPlayer(level, companion);

        if (sleepingRealPlayer == null) {
            sleepRetryCooldown = 0;
            // Only auto-wake sleep initiated by co-op pairing; never wake explicit POST /action/sleep.
            if (companion.isSleeping() && coopInitiatedSleep && !explicitSleepActive) {
                companion.stopSleepInBed(true, true);
                coopInitiatedSleep = false;
                if (STATUS_SLEEPING.equals(currentStatus)) {
                    setStatus(companion.getUUID(), STATUS_IDLE, 0);
                }
            }
            return;
        }

        if (companion.isSleeping()) {
            if (!STATUS_SLEEPING.equals(currentStatus)) {
                setStatus(companion.getUUID(), STATUS_SLEEPING, 0);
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
            setStatus(companion.getUUID(), STATUS_SLEEPING, 0);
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

    private void tickStatusDecay(SyntheticPlayer companion) {
        if (transientStatusTicksRemaining <= 0) {
            return;
        }
        transientStatusTicksRemaining--;
        if (transientStatusTicksRemaining == 0 && !companion.isSleeping() && !STATUS_IDLE.equals(currentStatus)) {
            currentStatus = STATUS_IDLE;
            broadcastStatus(companion.getUUID(), true, STATUS_IDLE, false);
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
}

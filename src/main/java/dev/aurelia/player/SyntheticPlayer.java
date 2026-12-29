package dev.aurelia.player;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.portal.DimensionTransition;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.function.IntSupplier;

/**
 * Carpet-style synthetic {@link ServerPlayer} registered through vanilla {@code PlayerList#placeNewPlayer}.
 * Runs full server-side ticks, gravity, collisions, and food/health rules while capping its chunk-loading radius.
 */
public final class SyntheticPlayer extends ServerPlayer {

    public static final int MIN_CHUNK_RADIUS = 2;
    public static final int MAX_CHUNK_RADIUS = 10;

    private final IntSupplier maxChunkRadiusSupplier;
    private String displayUsername;
    private boolean awaitingRespawn = false;
    @Nullable
    private Vec3 pendingMotion = null;
    @Nullable
    private Vec3 pendingFlightMotion = null;

    public SyntheticPlayer(
            MinecraftServer server,
            ServerLevel level,
            GameProfile profile,
            ClientInformation clientInformation,
            IntSupplier maxChunkRadiusSupplier
    ) {
        super(server, level, profile, clientInformation);
        this.maxChunkRadiusSupplier = Objects.requireNonNull(maxChunkRadiusSupplier, "maxChunkRadiusSupplier");
        this.displayUsername = profile.getName();
        this.setInvulnerable(false);
    }

    /**
     * Returns Muse's current live display username (updated immediately on {@code PATCH /identity}
     * without changing her immutable UUID or forcing a reconnect).
     */
    public String companionUsername() {
        return displayUsername;
    }

    /**
     * Updates Muse's display name live across entity nameplates and connected clients' tab lists.
     */
    public void updateDisplayUsername(String newUsername) {
        if (newUsername == null || newUsername.isBlank()) {
            return;
        }
        this.displayUsername = newUsername.trim();
        this.refreshDisplayName();
        this.refreshTabListName();
        if (this.server != null && this.server.getPlayerList() != null) {
            ClientboundPlayerInfoUpdatePacket packet = new ClientboundPlayerInfoUpdatePacket(
                    EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME),
                    List.of(this)
            );
            for (ServerPlayer viewer : this.server.getPlayerList().getPlayers()) {
                if (!(viewer instanceof SyntheticPlayer) && viewer.connection != null) {
                    viewer.connection.send(packet);
                }
            }
        }
    }

    @Override
    public Component getName() {
        return Component.literal(this.displayUsername);
    }

    @Override
    public Component getTabListDisplayName() {
        return Component.literal(this.displayUsername);
    }

    @Override
    public int requestedViewDistance() {
        return Mth.clamp(maxChunkRadiusSupplier.getAsInt(), MIN_CHUNK_RADIUS, MAX_CHUNK_RADIUS);
    }

    @Override
    public String getIpAddress() {
        return "127.0.0.1";
    }

    @Override
    protected void tickDeath() {
        this.deathTime++;
        boolean immediate = this.level().getGameRules().getBoolean(GameRules.RULE_DO_IMMEDIATE_RESPAWN);
        if (immediate || this.deathTime >= 20) {
            this.awaitingRespawn = true;
        }
    }

    /**
     * Returns {@code true} once the companion has finished dying and is waiting for respawn
     * (either automatically when {@code [survival].autoRespawn = true} or via
     * {@code POST /action/respawn} / {@code /aurelia respawn}).
     */
    public boolean isAwaitingRespawn() {
        return awaitingRespawn;
    }

    /**
     * Explicitly marks the companion as awaiting respawn (e.g., if death screen state was entered).
     */
    public void markAwaitingRespawn() {
        this.awaitingRespawn = true;
    }

    /**
     * Resets protected death flags and vitals before re-adding this {@link SyntheticPlayer}
     * into the respawn dimension, avoiding fake leave/join broadcasts.
     */
    public void resetAfterDeath() {
        this.dead = false;
        this.deathTime = 0;
        this.hurtTime = 0;
        this.hurtDuration = 0;
        this.awaitingRespawn = false;
        this.setHealth(this.getMaxHealth());
        this.getFoodData().setFoodLevel(20);
        this.getFoodData().setSaturation(5.0F);
        this.removeAllEffects();
        this.clearFire();
        this.setTicksFrozen(0);
        this.setAirSupply(this.getMaxAirSupply());
        this.setDeltaMovement(Vec3.ZERO);
        this.pendingMotion = null;
        this.pendingFlightMotion = null;
        this.resetFallDistance();
        this.setPose(Pose.STANDING);
    }

    /**
     * Queues a server-to-client entity motion velocity (such as knockback sent via
     * {@code ClientboundSetEntityMotionPacket} before {@code Player#attack} restores
     * the pre-hit velocity on {@link ServerPlayer}) to be applied on the next synthetic tick.
     */
    public void queueServerMotion(double xa, double ya, double za) {
        this.pendingMotion = new Vec3(xa, ya, za);
    }

    /**
     * Queues a server-side flight velocity vector applied inside {@link #travel(Vec3)} right after
     * mod tick hooks ({@code PlayerTickEvent.Pre}, {@code Inventory.tick}, Curios ticks) and right
     * before {@code LivingEntity#travel} executes {@code move(MoverType.SELF, ...)}. Prevents
     * jetpack hover clamps from cancelling synthetic flight thrust.
     */
    public void queueFlightMotion(Vec3 motion) {
        this.pendingFlightMotion = motion;
        this.setDeltaMovement(motion);
        this.hasImpulse = true;
    }

    public void clearFlightMotion() {
        this.pendingFlightMotion = null;
    }

    @Override
    public void travel(Vec3 travelVector) {
        Vec3 flightMotion = this.pendingFlightMotion;
        if (flightMotion != null) {
            this.pendingFlightMotion = null;
            this.setDeltaMovement(flightMotion);
            this.hasImpulse = true;
            if (flightMotion.y > 0.05) {
                this.setOnGround(false);
            }
            super.travel(Vec3.ZERO);
            return;
        }
        super.travel(travelVector);
    }

    /**
     * Explicitly drives server-side entity physics, food, health, and chunk tracking once per server tick.
     * Mirrors the work {@code ServerGamePacketListenerImpl#tick} performs for real players without
     * snapping the entity back to client-reported coordinates.
     */
    public void tickSyntheticServer() {
        if (this.isRemoved() || this.hasDisconnected()) {
            return;
        }

        if (this.isDeadOrDying()) {
            this.tickDeath();
            return;
        }

        this.xo = this.getX();
        this.yo = this.getY();
        this.zo = this.getZ();

        Vec3 queuedMotion = this.pendingMotion;
        if (queuedMotion != null) {
            this.pendingMotion = null;
            this.setDeltaMovement(queuedMotion);
            this.hasImpulse = true;
        }

        this.doTick();

        if (this.isChangingDimension()) {
            this.hasChangedDimension();
        }

        if (this.connection != null) {
            this.connection.resetPosition();
        }
        if (this.serverLevel().players().contains(this)) {
            this.serverLevel().getChunkSource().move(this);
        }
    }

    @Override
    @Nullable
    public Entity changeDimension(DimensionTransition transition) {
        Entity result = super.changeDimension(transition);
        if (result == this) {
            this.hasChangedDimension();
            if (this.connection != null) {
                this.connection.resetPosition();
            }
            if (this.serverLevel().players().contains(this)) {
                this.serverLevel().getChunkSource().move(this);
            }
        }
        return result;
    }

    /**
     * Safely teleports the synthetic player within the same dimension or across dimensions,
     * resetting velocity, fall distance, and chunk tracking.
     */
    public void teleportSafely(ServerLevel targetLevel, double x, double y, double z, float yRot, float xRot) {
        this.setCamera(this);
        this.stopRiding();
        this.setDeltaMovement(Vec3.ZERO);
        this.pendingMotion = null;
        this.pendingFlightMotion = null;
        this.resetFallDistance();

        if (targetLevel == this.serverLevel()) {
            ChunkPos destChunk = new ChunkPos(BlockPos.containing(x, y, z));
            targetLevel.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, destChunk, 1, this.getId());
            this.absMoveTo(x, y, z, yRot, xRot);
            this.setYHeadRot(yRot);
            this.setYBodyRot(yRot);
            if (this.connection != null) {
                this.connection.resetPosition();
            }
            if (targetLevel.players().contains(this)) {
                targetLevel.getChunkSource().move(this);
            }
        } else {
            ChunkPos destChunk = new ChunkPos(BlockPos.containing(x, y, z));
            targetLevel.getChunkSource().addRegionTicket(TicketType.POST_TELEPORT, destChunk, 1, this.getId());
            this.changeDimension(new DimensionTransition(
                    targetLevel,
                    new Vec3(x, y, z),
                    Vec3.ZERO,
                    yRot,
                    xRot,
                    DimensionTransition.DO_NOTHING
            ));
            this.setYHeadRot(yRot);
            this.setYBodyRot(yRot);
        }
    }
}

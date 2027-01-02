package dev.aurelia.action;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Synchronous {@code POST /action/look} executor aiming Muse's head and body toward
 * coordinates, a block (with optional face), an entity, an online player, or explicit yaw/pitch.
 */
public final class LookAction {

    private LookAction() {
    }

    public static Map<String, Object> execute(
            SyntheticPlayer companion,
            MinecraftServer server,
            BridgeState.LookActionRequest request
    ) {
        Vec3 eye = companion.getEyePosition();
        String targetKind;
        float yaw;
        float pitch;
        double distance = 0.0;

        if (request.target() != null) {
            targetKind = "coordinates";
            LookMath.LookAngles angles = LookMath.computeAngles(
                    eye.x, eye.y, eye.z,
                    request.target().x(), request.target().y(), request.target().z()
            );
            yaw = angles.yaw();
            pitch = angles.pitch();
            distance = angles.distance();
        } else if (request.block() != null) {
            targetKind = "block";
            LookMath.Vec3Point aim = LookMath.blockAimPoint(
                    request.block().x(), request.block().y(), request.block().z(), request.face()
            );
            LookMath.LookAngles angles = LookMath.computeAngles(eye.x, eye.y, eye.z, aim.x(), aim.y(), aim.z());
            yaw = angles.yaw();
            pitch = angles.pitch();
            distance = angles.distance();
        } else if (request.entityId() != null) {
            targetKind = "entity";
            Entity entity = companion.serverLevel().getEntity(request.entityId());
            if (entity == null || entity.isRemoved()) {
                return error("entity_not_found", "Entity " + request.entityId() + " was not found in Muse's dimension.");
            }
            Vec3 entityEye = entity.getEyePosition();
            LookMath.LookAngles angles = LookMath.computeAngles(
                    eye.x, eye.y, eye.z, entityEye.x, entityEye.y, entityEye.z
            );
            yaw = angles.yaw();
            pitch = angles.pitch();
            distance = angles.distance();
        } else if (request.player() != null && !request.player().isBlank()) {
            targetKind = "player";
            ServerPlayer player = findOnlinePlayer(server, request.player());
            if (player == null) {
                return error("player_not_found", "Online player '" + request.player() + "' was not found.");
            }
            if (player.serverLevel() != companion.serverLevel()) {
                return error(
                        "wrong_dimension",
                        "Player '" + player.getGameProfile().getName() + "' is in "
                                + player.serverLevel().dimension().location() + ", not "
                                + companion.serverLevel().dimension().location() + "."
                );
            }
            Vec3 playerEye = player.getEyePosition();
            LookMath.LookAngles angles = LookMath.computeAngles(
                    eye.x, eye.y, eye.z, playerEye.x, playerEye.y, playerEye.z
            );
            yaw = angles.yaw();
            pitch = angles.pitch();
            distance = angles.distance();
        } else if (request.yaw() != null || request.pitch() != null) {
            targetKind = "angles";
            yaw = request.yaw() != null
                    ? LookMath.normalizeYaw(request.yaw())
                    : LookMath.normalizeYaw(companion.getYRot());
            pitch = request.pitch() != null
                    ? LookMath.clampPitch(request.pitch())
                    : LookMath.clampPitch(companion.getXRot());
        } else {
            throw new IllegalArgumentException("Provide one of: target, block, entity_id, player, yaw, or pitch");
        }

        applyRotation(companion, yaw, pitch);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("target_kind", targetKind);
        body.put("yaw", round2(yaw));
        body.put("pitch", round2(pitch));
        body.put("distance", round2(distance));
        return body;
    }

    public static void applyRotation(SyntheticPlayer companion, float yaw, float pitch) {
        float normYaw = LookMath.normalizeYaw(yaw);
        float normPitch = LookMath.clampPitch(pitch);
        companion.setYRot(normYaw);
        companion.setXRot(normPitch);
        companion.setYHeadRot(normYaw);
        companion.setYBodyRot(normYaw);
    }

    @Nullable
    private static ServerPlayer findOnlinePlayer(MinecraftServer server, String selector) {
        if (server.getPlayerList() == null || selector == null || selector.isBlank()) {
            return null;
        }
        String trimmed = selector.trim();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.getGameProfile().getName().equalsIgnoreCase(trimmed)
                    || player.getUUID().toString().equalsIgnoreCase(trimmed)) {
                return player;
            }
        }
        return null;
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("code", code);
        body.put("message", message);
        ErrorHintPolicy.attachHint(body, code);
        return body;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}

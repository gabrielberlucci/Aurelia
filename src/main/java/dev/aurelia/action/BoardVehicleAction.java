package dev.aurelia.action;

import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.WorldScanner;
import dev.aurelia.player.SyntheticPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Executes {@code POST /action/board_vehicle}: mounts boats, minecarts, horses/mounts, or modded
 * rideable vehicles within search radius, or dismounts when {@code dismount=true}.
 */
public final class BoardVehicleAction implements CompanionAction {

    private static final double BOARD_REACH_SQ = 4.2 * 4.2;

    private final String id;
    private final boolean dismount;
    @Nullable
    private final Integer entityId;
    private final String vehicleType;
    private final double radius;

    @Nullable
    private Integer resolvedTargetId;
    private boolean navigating = false;

    public BoardVehicleAction(
            String id,
            boolean dismount,
            @Nullable Integer entityId,
            @Nullable String vehicleType,
            double radius
    ) {
        this.id = id;
        this.dismount = dismount;
        this.entityId = entityId;
        this.vehicleType = (vehicleType == null || vehicleType.isBlank())
                ? "any"
                : vehicleType.trim().toLowerCase(Locale.ROOT);
        this.radius = Math.clamp(radius > 0 ? radius : 16.0, 2.0, 48.0);
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String type() {
        return "board_vehicle";
    }

    @Override
    public String statusLabel() {
        return dismount ? "dismounting" : "boarding";
    }

    @Override
    public ActionTickResult tick(ActionContext ctx) {
        SyntheticPlayer companion = ctx.companion();

        if (dismount) {
            Entity currentVehicle = companion.getVehicle();
            Map<String, Object> details = new LinkedHashMap<>();
            if (currentVehicle != null) {
                details.put("dismounted_entity_id", currentVehicle.getId());
                details.put("vehicle_type", BuiltInRegistries.ENTITY_TYPE.getKey(currentVehicle.getType()).toString());
                companion.stopRiding();
                details.put("was_riding", true);
            } else {
                details.put("was_riding", false);
            }
            return ActionTickResult.completed(details);
        }

        Entity vehicle = resolveVehicle(companion);
        if (vehicle == null || !vehicle.isAlive() || vehicle.isRemoved()) {
            return ActionTickResult.failed(
                    "vehicle_not_found",
                    "No matching rideable vehicle found within " + radius + " blocks",
                    summary()
            );
        }

        if (companion.getVehicle() == vehicle) {
            return ActionTickResult.completed(vehicleDetails(vehicle));
        }

        if (!WorldScanner.hasFreeSeat(vehicle)) {
            return ActionTickResult.failed(
                    "vehicle_full",
                    "Vehicle #" + vehicle.getId() + " has no free seats",
                    vehicleDetails(vehicle)
            );
        }

        if (companion.distanceToSqr(vehicle) > BOARD_REACH_SQ) {
            if (!navigating) {
                ctx.locomotion().setTarget(vehicle.position(), 2.5, false, true, true, null);
                navigating = true;
            } else {
                ctx.locomotion().updateGoal(vehicle.position());
            }
            LocomotionController.TickOutcome outcome = ctx.locomotion().tick(companion);
            if (outcome.status() == LocomotionController.TickOutcome.Status.FAILED) {
                return ActionTickResult.failed(
                        outcome.errorCode() != null ? outcome.errorCode() : "vehicle_unreachable",
                        outcome.message() != null ? outcome.message() : "Could not reach vehicle",
                        vehicleDetails(vehicle)
                );
            }
            return ActionTickResult.running();
        }

        ctx.locomotion().stop(companion);
        navigating = false;
        LocomotionController.facePoint(companion, vehicle.position());

        boolean boarded = companion.startRiding(vehicle, false);
        if (!boarded) {
            // Fallback to authentic entity right-click interaction (e.g., modded seats/mounts)
            companion.interactOn(vehicle, InteractionHand.MAIN_HAND);
            boarded = companion.getVehicle() == vehicle;
        }

        if (!boarded) {
            return ActionTickResult.failed(
                    "board_failed",
                    "Companion could not board vehicle #" + vehicle.getId(),
                    vehicleDetails(vehicle)
            );
        }
        return ActionTickResult.completed(vehicleDetails(vehicle));
    }

    @Nullable
    private Entity resolveVehicle(SyntheticPlayer companion) {
        if (entityId != null) {
            return companion.serverLevel().getEntity(entityId);
        }
        if (resolvedTargetId != null) {
            Entity existing = companion.serverLevel().getEntity(resolvedTargetId);
            if (existing != null && existing.isAlive() && WorldScanner.hasFreeSeat(existing)) {
                return existing;
            }
        }
        AABB box = companion.getBoundingBox().inflate(radius);
        List<Entity> candidates = companion.serverLevel().getEntities(
                companion,
                box,
                e -> e.isAlive() && matchesType(e) && WorldScanner.hasFreeSeat(e)
        );
        candidates.sort(Comparator.comparingDouble(companion::distanceToSqr));
        if (candidates.isEmpty()) {
            return null;
        }
        Entity best = candidates.get(0);
        resolvedTargetId = best.getId();
        return best;
    }

    private boolean matchesType(Entity entity) {
        return switch (vehicleType) {
            case "boat" -> entity instanceof Boat;
            case "minecart" -> entity instanceof AbstractMinecart;
            case "mount" -> entity instanceof AbstractHorse || entity instanceof Camel
                    || entity instanceof Pig || entity instanceof Strider;
            default -> WorldScanner.isVehicleOrMount(entity);
        };
    }

    private static Map<String, Object> vehicleDetails(Entity vehicle) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("entity_id", vehicle.getId());
        map.put("type", BuiltInRegistries.ENTITY_TYPE.getKey(vehicle.getType()).toString());
        map.put("name", vehicle.getName().getString());
        map.put("passenger_count", vehicle.getPassengers().size());
        return map;
    }

    @Override
    public Map<String, Object> summary() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("dismount", dismount);
        if (entityId != null) {
            map.put("entity_id", entityId);
        }
        map.put("type", vehicleType);
        map.put("radius", radius);
        return map;
    }
}

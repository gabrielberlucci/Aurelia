package dev.aurelia.provider;

import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ElytraItem;
import net.minecraft.world.item.FireworkRocketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForgeMod;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Registry and priority resolver for {@link FlightProvider} implementations:
 * {@code CreativeFlightProvider (100)} -&gt; plugin Jetpack slot (~75) -&gt; {@code ElytraFlightProvider (50)}
 * -&gt; {@code ScaffoldingFlightProvider (10)}.
 */
public final class FlightHierarchy {

    public static final String SCAFFOLDING_PROVIDER_ID = "scaffolding";
    public static final int PRIORITY_CREATIVE_FLIGHT = 100;
    public static final int PRIORITY_JETPACK_SLOT = 75;
    public static final int PRIORITY_ELYTRA = 50;
    public static final int PRIORITY_SCAFFOLDING = 10;

    private static final double MIN_SAFE_FUEL_RATIO = 0.05;
    private static final Logger LOGGER = Logger.getLogger("aurelia-flight");

    private final CopyOnWriteArrayList<FlightProvider> providers = new CopyOnWriteArrayList<>();

    public FlightHierarchy() {
    }

    /**
     * Creates a hierarchy populated with the built-in vanilla/NeoForge flight providers.
     */
    public static FlightHierarchy createDefault(SafetyGuard safetyGuard) {
        FlightHierarchy hierarchy = new FlightHierarchy();
        hierarchy.register(new CreativeFlightProvider());
        hierarchy.register(new ElytraFlightProvider());
        hierarchy.register(new ScaffoldingFlightProvider(safetyGuard));
        return hierarchy;
    }

    /**
     * Registers or replaces a {@link FlightProvider} by {@link FlightProvider#id()} and keeps
     * the list ordered by descending priority.
     */
    public synchronized void register(FlightProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.removeIf(existing -> existing.id().equals(provider.id()));
        List<FlightProvider> sorted = new ArrayList<>(providers);
        sorted.add(provider);
        sorted.sort(Comparator.comparingInt(FlightProvider::priority).reversed()
                .thenComparing(FlightProvider::id));
        providers.clear();
        providers.addAll(sorted);
    }

    /**
     * Returns an immutable snapshot of registered providers sorted by descending priority.
     */
    public List<FlightProvider> providers() {
        return List.copyOf(providers);
    }

    /**
     * Pure-Java offline registration hook for unit tests without Minecraft classes on the test classpath.
     */
    synchronized void registerOfflineForTest(
            String id,
            int priority,
            boolean available,
            boolean canHover,
            double fuelRatio
    ) {
        register(new FlightProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public boolean isAvailable(SyntheticPlayer player) {
                return available;
            }

            @Override
            public boolean canHover() {
                return canHover;
            }

            @Override
            public double fuelRatio(SyntheticPlayer player) {
                return fuelRatio;
            }

            @Override
            public boolean tickToward(SyntheticPlayer player, Vec3 target) {
                return available;
            }
        });
    }

    /**
     * Pure-Java offline registration hook for unit tests verifying exception isolation.
     */
    synchronized void registerThrowingOfflineForTest(String id, int priority) {
        register(new FlightProvider() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public boolean isAvailable(SyntheticPlayer player) {
                throw new IllegalStateException("Simulated flight provider failure");
            }

            @Override
            public boolean canHover() {
                throw new IllegalStateException("Simulated hover check failure");
            }

            @Override
            public double fuelRatio(SyntheticPlayer player) {
                throw new IllegalStateException("Simulated fuel check failure");
            }

            @Override
            public boolean tickToward(SyntheticPlayer player, Vec3 target) {
                throw new IllegalStateException("Simulated flight tick failure");
            }
        });
    }

    /**
     * Returns provider IDs ordered by descending priority (pure Java helper for offline tests).
     */
    public List<String> providerIds() {
        List<String> ids = new ArrayList<>(providers.size());
        for (FlightProvider provider : providers) {
            ids.add(provider.id());
        }
        return List.copyOf(ids);
    }

    /**
     * Selects the highest-priority available provider ID (pure Java helper for offline tests).
     */
    Optional<String> selectBestIdForTest(boolean requireHover) {
        return selectBest(null, requireHover).map(FlightProvider::id);
    }

    /**
     * Returns {@code true} only for actual airborne flight provider IDs, excluding ground-based
     * {@link #SCAFFOLDING_PROVIDER_ID} pillaring/bridging.
     */
    public static boolean isFlyingProviderId(String providerId) {
        return providerId != null && !SCAFFOLDING_PROVIDER_ID.equals(providerId);
    }

    /**
     * Selects the highest-priority available {@link FlightProvider} that satisfies the hover
     * constraint and maintains safe fuel reserve. Isolates per-provider {@link Throwable}
     * failures so faulty optional flight adapters never disrupt Elytra or Scaffolding fallbacks.
     */
    public Optional<FlightProvider> selectBest(SyntheticPlayer player, boolean requireHover) {
        for (FlightProvider provider : providers) {
            try {
                if (requireHover && !provider.canHover()) {
                    continue;
                }
                if (!provider.isAvailable(player)) {
                    continue;
                }
                if (provider.fuelRatio(player) < MIN_SAFE_FUEL_RATIO) {
                    continue;
                }
                return Optional.of(provider);
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING,
                        "FlightProvider '" + provider.id() + "' threw during selectBest; isolating failure", t);
            }
        }
        return Optional.empty();
    }

    /**
     * Activates when {@link NeoForgeMod#CREATIVE_FLIGHT} ({@code player.mayFly()}) is granted by
     * Creative mode or modded rings/armor/effects.
     */
    public static final class CreativeFlightProvider implements FlightProvider {

        public static final String ID = "creative_flight";
        public static final double CRUISE_SPEED = 0.92;
        public static final double PURSUIT_BOOST_SPEED = 1.12;
        public static final double PURSUIT_BOOST_DISTANCE = 10.0;
        public static final double ARRIVAL_SLOW_RADIUS = 3.0;

        /**
         * Pure-Java velocity calculation for Creative Flight cruise, pursuit boost, and smooth arrival
         * deceleration, testable offline without Minecraft classes.
         */
        public static double[] computeVelocity(double dx, double dy, double dz) {
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist < 0.035) {
                return new double[]{0.0, 0.0, 0.0};
            }
            double topSpeed = dist >= PURSUIT_BOOST_DISTANCE ? PURSUIT_BOOST_SPEED : CRUISE_SPEED;
            double speed = dist < ARRIVAL_SLOW_RADIUS
                    ? Math.min(dist, Math.max(0.10, topSpeed * (dist / ARRIVAL_SLOW_RADIUS)))
                    : topSpeed;
            double scale = speed / dist;
            double vx = dx * scale;
            double vz = dz * scale;
            // Compensate slightly for Player.travel()'s 0.6 vertical damping so climbing stays brisk
            double vy = Math.clamp(dy * scale * 1.45, -0.85, 0.90);
            return new double[]{vx, vy, vz};
        }

        @Override
        public String id() {
            return ID;
        }

        @Override
        public int priority() {
            return PRIORITY_CREATIVE_FLIGHT;
        }

        @Override
        public boolean isAvailable(SyntheticPlayer player) {
            if (player == null) {
                return false;
            }
            if (player.mayFly() || player.getAbilities().mayfly) {
                return true;
            }
            var attr = player.getAttribute(NeoForgeMod.CREATIVE_FLIGHT);
            return attr != null && attr.getValue() > 0.0;
        }

        @Override
        public boolean canHover() {
            return true;
        }

        @Override
        public double fuelRatio(SyntheticPlayer player) {
            return 1.0;
        }

        @Override
        public boolean tickToward(SyntheticPlayer player, Vec3 target) {
            if (!isAvailable(player) || target == null) {
                return false;
            }
            if (!player.getAbilities().flying) {
                player.getAbilities().flying = true;
                player.onUpdateAbilities();
            }

            Vec3 current = player.position();
            Vec3 delta = target.subtract(current);

            faceToward(player, target);
            player.zza = 0.0f;
            player.xxa = 0.0f;
            player.setJumping(false);

            double[] vel = computeVelocity(delta.x, delta.y, delta.z);
            Vec3 prev = player.getDeltaMovement();
            double dist = delta.length();
            double blend = dist < 4.0 ? 0.55 : 0.78;
            double vx = prev.x * (1.0 - blend) + vel[0] * blend;
            double vy = prev.y * (1.0 - blend) + vel[1] * blend;
            double vz = prev.z * (1.0 - blend) + vel[2] * blend;
            player.setDeltaMovement(vx, vy, vz);
            player.hasImpulse = true;
            player.resetFallDistance();
            return true;
        }

        @Override
        public void stop(SyntheticPlayer player) {
            if (player == null) {
                return;
            }
            player.setDeltaMovement(Vec3.ZERO);
            player.hasImpulse = true;
            if (player.onGround() && player.getAbilities().flying) {
                player.getAbilities().flying = false;
                player.onUpdateAbilities();
            }
        }

        /**
         * Explicitly turns off creative flight even while airborne (used when {@code ground_only} /
         * {@code allow_flight: false} is requested or when completing a landing onto solid ground).
         */
        public static void forceDisableCreativeFlight(SyntheticPlayer player) {
            if (player != null && player.getAbilities().flying) {
                player.getAbilities().flying = false;
                player.onUpdateAbilities();
            }
        }
    }

    /**
     * Activates when wearing an intact Elytra with vertical clearance, supporting optional Firework
     * Rocket boost and landing flare.
     */
    public static final class ElytraFlightProvider implements FlightProvider {

        public static final String ID = "elytra";
        private static final int FIREWORK_COOLDOWN_TICKS = 30;
        private int fireworkCooldown = 0;

        @Override
        public String id() {
            return ID;
        }

        @Override
        public int priority() {
            return PRIORITY_ELYTRA;
        }

        @Override
        public boolean isAvailable(SyntheticPlayer player) {
            if (player == null || player.isPassenger() || player.isInWater()) {
                return false;
            }
            ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
            if (!chest.is(Items.ELYTRA) || !ElytraItem.isFlyEnabled(chest)) {
                return false;
            }
            if (player.isFallFlying()) {
                return true;
            }
            // Require clear headroom above to take off or glide
            BlockPos pos = player.blockPosition();
            ServerLevel level = player.serverLevel();
            return level.isEmptyBlock(pos.above(2)) && level.isEmptyBlock(pos.above(3));
        }

        @Override
        public boolean canHover() {
            return false;
        }

        @Override
        public double fuelRatio(SyntheticPlayer player) {
            if (player == null) {
                return 0.0;
            }
            ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
            if (!chest.is(Items.ELYTRA) || !ElytraItem.isFlyEnabled(chest)) {
                return 0.0;
            }
            int maxDamage = Math.max(1, chest.getMaxDamage());
            return Math.max(0.0, 1.0 - ((double) chest.getDamageValue() / maxDamage));
        }

        @Override
        public boolean tickToward(SyntheticPlayer player, Vec3 target) {
            if (!isAvailable(player) || target == null) {
                return false;
            }
            if (fireworkCooldown > 0) {
                fireworkCooldown--;
            }

            Vec3 current = player.position();
            Vec3 delta = target.subtract(current);
            double horizDist = Math.hypot(delta.x, delta.z);

            if (player.onGround()) {
                player.setDeltaMovement(player.getDeltaMovement().x, 0.45, player.getDeltaMovement().z);
                player.setJumping(true);
                return true;
            }

            if (!player.isFallFlying() && player.getDeltaMovement().y < 0.15) {
                player.startFallFlying();
            }

            // Compute yaw and glide/flare pitch
            float yaw = (float) (Mth.atan2(delta.z, delta.x) * (180.0 / Math.PI)) - 90.0F;
            float pitch;
            if (horizDist < 5.0 && delta.y <= 1.0) {
                // Landing flare to bleed speed softly
                pitch = -20.0F;
            } else {
                pitch = (float) Mth.clamp(-Math.toDegrees(Math.atan2(delta.y, Math.max(1.0, horizDist))), -35.0, 35.0);
            }
            player.setYRot(yaw);
            player.setYHeadRot(yaw);
            player.setYBodyRot(yaw);
            player.setXRot(pitch);

            // Boost with a Firework Rocket if climbing or losing forward momentum
            boolean needsBoost = (delta.y > 2.0 || player.getDeltaMovement().lengthSqr() < 0.36) && horizDist > 6.0;
            if (needsBoost && fireworkCooldown == 0 && player.isFallFlying()) {
                if (tryUseFireworkRocket(player)) {
                    fireworkCooldown = FIREWORK_COOLDOWN_TICKS;
                }
            }

            return true;
        }

        @Override
        public void stop(SyntheticPlayer player) {
            if (player != null && player.isFallFlying()) {
                player.stopFallFlying();
            }
            fireworkCooldown = 0;
        }

        private static boolean tryUseFireworkRocket(SyntheticPlayer player) {
            Inventory inv = player.getInventory();
            for (int slot = 0; slot < inv.items.size(); slot++) {
                ItemStack stack = inv.items.get(slot);
                if (stack.getItem() instanceof FireworkRocketItem) {
                    int prevSelected = inv.selected;
                    if (slot < 9) {
                        inv.selected = slot;
                    } else {
                        ItemStack current = inv.items.get(prevSelected);
                        inv.items.set(prevSelected, stack);
                        inv.items.set(slot, current);
                    }
                    player.gameMode.useItem(player, player.serverLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND);
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Fallback vertical/gap traversal using scaffolding or cheap disposable blocks, strictly gated by
     * {@link SafetyGuard}.
     */
    public static final class ScaffoldingFlightProvider implements FlightProvider {

        public static final String ID = SCAFFOLDING_PROVIDER_ID;
        public static final Set<String> DISPOSABLE_BLOCK_IDS = Set.of(
                "minecraft:scaffolding",
                "minecraft:dirt",
                "minecraft:cobblestone",
                "minecraft:cobbled_deepslate",
                "minecraft:netherrack",
                "minecraft:tuff",
                "minecraft:sandstone",
                "minecraft:stone",
                "minecraft:andesite",
                "minecraft:diorite",
                "minecraft:granite",
                "minecraft:oak_planks",
                "minecraft:spruce_planks",
                "minecraft:birch_planks",
                "minecraft:jungle_planks",
                "minecraft:acacia_planks",
                "minecraft:dark_oak_planks",
                "minecraft:mangrove_planks",
                "minecraft:cherry_planks",
                "minecraft:bamboo_planks",
                "minecraft:crimson_planks",
                "minecraft:warped_planks"
        );

        private final SafetyGuard safetyGuard;
        private Map<String, Integer> reservedBomCounts = Map.of();
        @Nullable
        private Consumer<BlockPos> onScaffoldPlaced;
        private int placeCooldown = 0;

        public ScaffoldingFlightProvider(SafetyGuard safetyGuard) {
            this(safetyGuard, Map.of(), null);
        }

        public ScaffoldingFlightProvider(SafetyGuard safetyGuard, @Nullable Map<String, Integer> reservedBomCounts,
                                         @Nullable Consumer<BlockPos> onScaffoldPlaced) {
            this.safetyGuard = safetyGuard;
            this.reservedBomCounts = reservedBomCounts == null ? Map.of() : Map.copyOf(reservedBomCounts);
            this.onScaffoldPlaced = onScaffoldPlaced;
        }

        public ScaffoldingFlightProvider withReservation(@Nullable Map<String, Integer> reservedBomCounts,
                                                         @Nullable Consumer<BlockPos> onScaffoldPlaced) {
            this.reservedBomCounts = reservedBomCounts == null ? Map.of() : Map.copyOf(reservedBomCounts);
            this.onScaffoldPlaced = onScaffoldPlaced;
            return this;
        }

        @Override
        public String id() {
            return ID;
        }

        @Override
        public int priority() {
            return PRIORITY_SCAFFOLDING;
        }

        @Override
        public boolean isAvailable(SyntheticPlayer player) {
            if (player == null || player.isPassenger()) {
                return false;
            }
            return countDisposableBlocks(player, reservedBomCounts) > 0;
        }

        @Override
        public boolean canHover() {
            return false;
        }

        @Override
        public double fuelRatio(SyntheticPlayer player) {
            if (player == null) {
                return 0.0;
            }
            int count = countDisposableBlocks(player, reservedBomCounts);
            return Math.min(1.0, count / 64.0);
        }

        @Override
        public boolean tickToward(SyntheticPlayer player, Vec3 target) {
            if (!isAvailable(player) || target == null) {
                return false;
            }
            if (placeCooldown > 0) {
                placeCooldown--;
            }

            faceToward(player, target);
            Vec3 current = player.position();
            double dy = target.y - current.y;

            // Pillar upward when target is significantly higher
            if (dy > 1.2) {
                ServerLevel level = player.serverLevel();
                BlockPos headroom = player.blockPosition().above(2);
                if (!level.getBlockState(headroom).getCollisionShape(level, headroom).isEmpty()) {
                    return false;
                }
                if (player.onGround()) {
                    player.setDeltaMovement(0.0, 0.42, 0.0);
                    player.setJumping(true);
                } else if (placeCooldown == 0) {
                    // Place into the block directly beneath the player's feet once a full jump clears it
                    BlockPos belowPos = player.blockPosition().below();
                    boolean feetClear = player.getY() >= belowPos.getY() + 0.90
                            || !player.getBoundingBox().intersects(new net.minecraft.world.phys.AABB(belowPos));
                    if (feetClear && level.getBlockState(belowPos).canBeReplaced()
                            && tryPlaceDisposableBlock(player, belowPos, null)) {
                        placeCooldown = 4;
                    }
                }
                return true;
            }

            // Bridge horizontally across an air gap
            Vec3 horiz = new Vec3(target.x - current.x, 0.0, target.z - current.z);
            double horizLen = horiz.length();
            if (horizLen > 0.3) {
                Vec3 dir = horiz.scale(1.0 / horizLen);
                BlockPos aheadFeet = BlockPos.containing(current.x + dir.x * 0.85, current.y - 1.0, current.z + dir.z * 0.85);
                ServerLevel level = player.serverLevel();
                if (level.getBlockState(aheadFeet).canBeReplaced()) {
                    if (placeCooldown == 0 && tryPlaceDisposableBlock(player, aheadFeet, null)) {
                        placeCooldown = 4;
                    }
                    player.zza = 0.7f;
                    player.setShiftKeyDown(true);
                    return true;
                }
                // Solid ground ahead and no significant climb needed -> return to normal pathfinding
                return false;
            }
            return false;
        }

        @Override
        public void stop(SyntheticPlayer player) {
            if (player != null) {
                player.zza = 0.0f;
                player.setJumping(false);
                player.setShiftKeyDown(false);
            }
            placeCooldown = 0;
        }

        public boolean tryPlaceDisposableBlock(SyntheticPlayer player, BlockPos targetPos, String confirmationId) {
            boolean sturdyBelow = player.serverLevel().getBlockState(targetPos.below())
                    .isFaceSturdy(player.serverLevel(), targetPos.below(), Direction.UP);
            return tryPlaceDisposableBlock(player, targetPos, confirmationId, sturdyBelow);
        }

        public boolean tryPlaceDisposableBlock(SyntheticPlayer player, BlockPos targetPos, String confirmationId,
                                               boolean preferScaffolding) {
            ServerLevel level = player.serverLevel();
            BlockState existing = level.getBlockState(targetPos);
            if (!existing.canBeReplaced()) {
                return false;
            }

            String dim = level.dimension().location().toString();
            String existingId = BuiltInRegistries.BLOCK.getKey(existing.getBlock()).toString();
            if (safetyGuard != null) {
                SafetyGuard.SafetyDecision decision = safetyGuard.evaluateBlock(
                        SafetyGuard.BlockOperation.PLACE,
                        dim,
                        targetPos.getX(),
                        targetPos.getY(),
                        targetPos.getZ(),
                        existingId,
                        level.getBlockEntity(targetPos) != null,
                        confirmationId
                );
                if (!decision.allowed()) {
                    return false;
                }
            }

            int slot = findDisposableSlot(player, reservedBomCounts, preferScaffolding);
            if (slot < 0) {
                return false;
            }

            Inventory inv = player.getInventory();
            if (slot < 9) {
                inv.selected = slot;
            } else {
                int hotbarSlot = inv.selected;
                ItemStack prev = inv.items.get(hotbarSlot);
                inv.items.set(hotbarSlot, inv.items.get(slot));
                inv.items.set(slot, prev);
            }

            ItemStack stack = player.getMainHandItem();
            if (!(stack.getItem() instanceof BlockItem blockItem)) {
                return false;
            }

            // Use authentic BlockItem placement via useItemOn when a supporting neighbor exists
            for (Direction dir : Direction.values()) {
                BlockPos neighbor = targetPos.relative(dir);
                if (!level.getBlockState(neighbor).canBeReplaced()) {
                    BlockHitResult hit = new BlockHitResult(
                            Vec3.atCenterOf(neighbor).add(Vec3.atLowerCornerOf(dir.getOpposite().getNormal()).scale(0.5)),
                            dir.getOpposite(),
                            neighbor,
                            false
                    );
                    var result = player.gameMode.useItemOn(player, level, stack, InteractionHand.MAIN_HAND, hit);
                    if (result.consumesAction()) {
                        BlockState placedState = level.getBlockState(targetPos);
                        if (placedState.getBlock() == blockItem.getBlock()) {
                            player.swing(InteractionHand.MAIN_HAND);
                            if (onScaffoldPlaced != null) {
                                onScaffoldPlaced.accept(targetPos.immutable());
                            }
                            return true;
                        }
                    }
                }
            }

            // Fallback direct placement (only if still replaceable and safe)
            BlockState toPlace = blockItem.getBlock().defaultBlockState();
            if (toPlace.getBlock() instanceof net.minecraft.world.level.block.ScaffoldingBlock) {
                toPlace = Block.updateFromNeighbourShapes(toPlace, level, targetPos);
            }
            if (level.setBlock(targetPos, toPlace, 3)) {
                if (!player.getAbilities().instabuild) {
                    stack.shrink(1);
                }
                player.swing(InteractionHand.MAIN_HAND);
                if (onScaffoldPlaced != null) {
                    onScaffoldPlaced.accept(targetPos.immutable());
                }
                return true;
            }
            return false;
        }

        public static int countDisposableBlocks(SyntheticPlayer player) {
            return countDisposableBlocks(player, Map.of());
        }

        public static int countDisposableBlocks(SyntheticPlayer player, @Nullable Map<String, Integer> reservedBomCounts) {
            if (player == null) {
                return 0;
            }
            Map<String, Integer> totals = new HashMap<>();
            for (ItemStack stack : player.getInventory().items) {
                if (isDisposableStack(stack)) {
                    String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                    totals.merge(id, stack.getCount(), Integer::sum);
                }
            }
            int available = 0;
            for (Map.Entry<String, Integer> entry : totals.entrySet()) {
                int reserved = reservedBomCounts == null ? 0 : reservedBomCounts.getOrDefault(entry.getKey(), 0);
                available += Math.max(0, entry.getValue() - reserved);
            }
            return available;
        }

        public static int findDisposableSlot(SyntheticPlayer player) {
            return findDisposableSlot(player, Map.of(), true);
        }

        public static int findDisposableSlot(SyntheticPlayer player, @Nullable Map<String, Integer> reservedBomCounts) {
            return findDisposableSlot(player, reservedBomCounts, true);
        }

        public static int findDisposableSlot(SyntheticPlayer player, @Nullable Map<String, Integer> reservedBomCounts,
                                             boolean preferScaffolding) {
            Inventory inv = player.getInventory();
            Map<String, Integer> totals = new HashMap<>();
            for (ItemStack stack : inv.items) {
                if (isDisposableStack(stack)) {
                    String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                    totals.merge(id, stack.getCount(), Integer::sum);
                }
            }
            if (preferScaffolding) {
                for (int i = 0; i < inv.items.size(); i++) {
                    ItemStack stack = inv.items.get(i);
                    if (stack.is(Items.SCAFFOLDING) && hasSurplus(totals, reservedBomCounts, stack)) {
                        return i;
                    }
                }
            }
            for (int i = 0; i < inv.items.size(); i++) {
                ItemStack stack = inv.items.get(i);
                if (!preferScaffolding && stack.is(Items.SCAFFOLDING)) {
                    continue;
                }
                if (isDisposableStack(stack) && hasSurplus(totals, reservedBomCounts, stack)) {
                    return i;
                }
            }
            if (!preferScaffolding) {
                for (int i = 0; i < inv.items.size(); i++) {
                    ItemStack stack = inv.items.get(i);
                    if (stack.is(Items.SCAFFOLDING) && hasSurplus(totals, reservedBomCounts, stack)) {
                        return i;
                    }
                }
            }
            return -1;
        }

        private static boolean hasSurplus(Map<String, Integer> totals, @Nullable Map<String, Integer> reservedBomCounts,
                                          ItemStack stack) {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            int reserved = reservedBomCounts == null ? 0 : reservedBomCounts.getOrDefault(id, 0);
            return totals.getOrDefault(id, 0) > reserved;
        }

        private static boolean isDisposableStack(ItemStack stack) {
            if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof BlockItem)) {
                return false;
            }
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            return DISPOSABLE_BLOCK_IDS.contains(id);
        }
    }

    private static void faceToward(SyntheticPlayer player, Vec3 target) {
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        double horiz = Math.hypot(dx, dz);
        if (horiz > 0.35) {
            float yaw = (float) (Mth.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0F;
            player.setYRot(yaw);
            player.setYHeadRot(yaw);
            player.setYBodyRot(yaw);
        }
        float pitch = (float) (-(Mth.atan2(dy, Math.max(0.35, horiz)) * (180.0 / Math.PI)));
        player.setXRot(Mth.clamp(pitch, -89.0F, 89.0F));
    }
}

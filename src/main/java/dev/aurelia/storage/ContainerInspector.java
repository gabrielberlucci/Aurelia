package dev.aurelia.storage;

import dev.aurelia.action.ActionRunner;
import dev.aurelia.action.ContainerInspectAction;
import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.locomotion.LocomotionController;
import dev.aurelia.locomotion.PathGrid;
import dev.aurelia.memory.WorldMemoryStore;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.UpgradeUiProvider;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.DataSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.ChiseledBookShelfBlock;
import net.minecraft.world.level.block.CommandBlock;
import net.minecraft.world.level.block.ComparatorBlock;
import net.minecraft.world.level.block.DaylightDetectorBlock;
import net.minecraft.world.level.block.DecoratedPotBlock;
import net.minecraft.world.level.block.EndGatewayBlock;
import net.minecraft.world.level.block.EnderChestBlock;
import net.minecraft.world.level.block.JigsawBlock;
import net.minecraft.world.level.block.JukeboxBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.SculkCatalystBlock;
import net.minecraft.world.level.block.SculkSensorBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StructureBlock;
import net.minecraft.world.level.block.TrialSpawnerBlock;
import net.minecraft.world.level.block.VaultBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Generic container introspection and safe transfer engine built on authentic
 * {@link AbstractContainerMenu} instances (with safe {@link IItemHandler} fallback for menuless
 * containers or read-only inspection). Closes opened menus in a {@code finally} block, except
 * {@link CraftingMenu} instances which stay open and are reused by later calls at the same block
 * so manual 3x3 crafting keeps its grid contents, and refreshes {@link WorldMemoryStore} immediately.
 */
public final class ContainerInspector {

    public static final double SURVIVAL_REACH = 4.5;
    public static final double MAX_MOVE_IF_NEEDED_DISTANCE = 64.0;
    public static final int MAX_TRANSFER_COUNT = 2304;
    private static volatile @Nullable Field dataSlotsField;
    private static volatile boolean dataSlotsFieldResolved = false;

    private ContainerInspector() {
    }

    /**
     * Executes {@code POST /container/click_button} on an in-reach {@link MenuProvider} under
     * {@link SafetyGuard} ({@link SafetyGuard.BlockOperation#INTERACT}), invoking
     * {@link AbstractContainerMenu#clickMenuButton} and always closing the menu in {@code finally}.
     */
    public static Map<String, Object> clickMenuButton(
            SyntheticPlayer companion,
            BridgeState.ContainerClickButtonRequest request,
            SafetyGuard safetyGuard
    ) {
        if (companion == null || !companion.isAlive()) {
            return BlockInspectionSupport.errorResponse("companion_dead", "Companion is dead or offline");
        }
        try {
            BlockInspectionSupport.validateButtonId(request.buttonId());
        } catch (IllegalArgumentException e) {
            return BlockInspectionSupport.errorResponse("invalid_button_id", e.getMessage());
        }

        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = normalizeDimension(request.dimension(), companionDim);
        if (!targetDim.equals(companionDim)) {
            return BlockInspectionSupport.errorResponse(
                    "wrong_dimension",
                    "Companion is in " + companionDim + " but target block is in " + targetDim
            );
        }

        ServerLevel level = companion.serverLevel();
        BlockPos pos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(pos)) {
            return BlockInspectionSupport.errorResponse(
                    "chunk_not_loaded",
                    "Block at (" + pos.toShortString() + ") in " + targetDim + " is not loaded"
            );
        }

        double distance = companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
        if (distance > SURVIVAL_REACH) {
            Map<String, Object> err = BlockInspectionSupport.errorResponse(
                    "out_of_reach",
                    "Block is " + round2(distance) + " blocks away (survival reach is " + SURVIVAL_REACH + ")"
            );
            err.put("distance", round2(distance));
            return err;
        }

        BlockState state = level.getBlockState(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        BlockEntity be = level.getBlockEntity(pos);

        SafetyGuard.SafetyDecision claim = safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                targetDim,
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                blockId,
                be != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            Map<String, Object> err = BlockInspectionSupport.errorResponse(claim.code(), claim.reason());
            err.put("hard_denied", claim.hardDenied());
            return err;
        }

        AbstractContainerMenu menu = null;
        boolean openedViaInteraction = false;
        try {
            MenuProvider provider = null;
            try {
                provider = state.getMenuProvider(level, pos);
                if (provider == null && be instanceof MenuProvider mp) {
                    provider = mp;
                }
            } catch (Throwable t) {
                return BlockInspectionSupport.errorResponse(
                        "menu_button_error",
                        "Failed to resolve MenuProvider: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName())
                );
            }

            if (provider != null) {
                menu = provider.createMenu(1, companion.getInventory(), companion);
                if (menu != null) {
                    companion.containerMenu = menu;
                }
            }

            if (menu == null) {
                Map<String, Object> securityDenied = checkMekanismSecurityDenied(companion, level, pos, be);
                if (securityDenied != null) {
                    Map<String, Object> err = BlockInspectionSupport.errorResponse(
                            "access_denied_security",
                            "Mekanism machine at (" + pos.toShortString() + ") is locked by security ("
                                    + securityDenied.getOrDefault("mode", "private") + ")"
                    );
                    err.put("security_blocked", true);
                    err.put("security", securityDenied);
                    return err;
                }
                if (tryOpenMenuViaBlockInteraction(companion, level, pos, Direction.NORTH, Vec3.atCenterOf(pos))) {
                    menu = companion.containerMenu;
                    openedViaInteraction = true;
                }
            }

            if (menu == null) {
                return BlockInspectionSupport.errorResponse(
                        "no_menu_provider",
                        "Block " + blockId + " at (" + pos.toShortString() + ") does not expose an openable container menu"
                );
            }

            Inventory playerInv = companion.getInventory();
            List<Integer> dataBefore = readContainerDataSnapshot(menu);
            List<String> slotsBefore = snapshotContainerSlotFingerprints(menu, playerInv);

            boolean handled;
            try {
                handled = menu.clickMenuButton(companion, request.buttonId());
            } catch (Throwable t) {
                return BlockInspectionSupport.errorResponse(
                        "menu_button_error",
                        "clickMenuButton threw " + t.getClass().getSimpleName()
                                + (t.getMessage() != null ? ": " + t.getMessage() : "")
                );
            }

            try {
                menu.broadcastChanges();
            } catch (Throwable ignored) {
                // Keep result resilient against modded broadcast glitches
            }

            List<Integer> dataAfter = readContainerDataSnapshot(menu);
            List<String> slotsAfter = snapshotContainerSlotFingerprints(menu, playerInv);
            int slotsChanged = countChangedSlots(slotsBefore, slotsAfter);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("handled", handled);
            body.put("block_id", blockId);
            body.put("pos", BlockInspectionSupport.posMap(pos.getX(), pos.getY(), pos.getZ()));
            body.put("dimension", targetDim);
            body.put("button_id", request.buttonId());
            body.put("container_data_before", dataBefore);
            body.put("container_data_after", dataAfter);
            body.put("slots_changed", slotsChanged);
            return body;
        } catch (Throwable t) {
            return BlockInspectionSupport.errorResponse(
                    "menu_button_error",
                    "Menu interaction failed: " + t.getClass().getSimpleName()
                            + (t.getMessage() != null ? ": " + t.getMessage() : "")
            );
        } finally {
            if (openedViaInteraction) {
                if (companion.containerMenu != companion.inventoryMenu) {
                    try {
                        companion.closeContainer();
                    } catch (Throwable ignored) {
                        companion.containerMenu = companion.inventoryMenu;
                    }
                }
            } else {
                if (menu != null) {
                    try {
                        menu.removed(companion);
                    } catch (Throwable ignored) {
                        // Isolate modded menu close faults
                    }
                }
                companion.containerMenu = companion.inventoryMenu;
            }
        }
    }

    /**
     * Reads all {@link DataSlot} integer values from an open {@link AbstractContainerMenu}.
     * Returns an empty list if reflection fails or the menu exposes no data slots.
     */
    @SuppressWarnings("unchecked")
    public static List<Integer> readContainerDataSnapshot(AbstractContainerMenu menu) {
        try {
            Field field = resolveDataSlotsField();
            if (field == null) {
                return List.of();
            }
            Object raw = field.get(menu);
            if (!(raw instanceof List<?> list) || list.isEmpty()) {
                return List.of();
            }
            List<Integer> values = new ArrayList<>(list.size());
            for (Object entry : list) {
                if (entry instanceof DataSlot slot) {
                    values.add(slot.get());
                }
            }
            return values;
        } catch (Throwable ignored) {
            return List.of();
        }
    }

    @Nullable
    private static Field resolveDataSlotsField() {
        if (dataSlotsFieldResolved) {
            return dataSlotsField;
        }
        synchronized (ContainerInspector.class) {
            if (dataSlotsFieldResolved) {
                return dataSlotsField;
            }
            Field found = null;
            try {
                found = AbstractContainerMenu.class.getDeclaredField("dataSlots");
                found.setAccessible(true);
            } catch (Throwable ignored) {
                for (Field f : AbstractContainerMenu.class.getDeclaredFields()) {
                    if (List.class.isAssignableFrom(f.getType())) {
                        String name = f.getName().toLowerCase(Locale.ROOT);
                        if (name.contains("dataslot")) {
                            try {
                                f.setAccessible(true);
                                found = f;
                                break;
                            } catch (Throwable ignoredInner) {
                                // Continue scanning
                            }
                        }
                    }
                }
            }
            dataSlotsField = found;
            dataSlotsFieldResolved = true;
            return found;
        }
    }

    private static List<String> snapshotContainerSlotFingerprints(AbstractContainerMenu menu, Inventory playerInv) {
        List<String> out = new ArrayList<>(menu.slots.size());
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.slots.get(i);
            if (slot.container == playerInv) {
                continue;
            }
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) {
                out.add("empty");
            } else {
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                out.add(id + "x" + stack.getCount() + "#" + stack.getComponents().hashCode());
            }
        }
        return out;
    }

    private static int countChangedSlots(List<String> before, List<String> after) {
        int max = Math.max(before.size(), after.size());
        int changed = 0;
        for (int i = 0; i < max; i++) {
            String a = i < before.size() ? before.get(i) : "missing";
            String b = i < after.size() ? after.get(i) : "missing";
            if (!a.equals(b)) {
                changed++;
            }
        }
        return changed;
    }

    /**
     * Executes {@code POST /container/inspect} with real {@code slot.mayPlace(ItemStack)} probes
     * and {@link SlotClassifier} role inference (6-arg overload retained for callers without an
     * {@link EventQueue}).
     */
    public static Map<String, Object> inspect(
            SyntheticPlayer companion,
            BridgeState.ContainerInspectRequest request,
            SafetyGuard safetyGuard,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            ActionRunner actionRunner
    ) {
        return inspect(companion, request, safetyGuard, memoryStore, upgradeUiRegistry, actionRunner, null);
    }

    /**
     * Executes {@code POST /container/inspect} with real {@code slot.mayPlace(ItemStack)} probes
     * and {@link SlotClassifier} role inference. When out of reach with {@code move_if_needed=true},
     * launches or reuses an idempotent {@link ContainerInspectAction} that auto-inspects on arrival
     * and publishes {@code container_inspected} on {@code eventQueue}.
     */
    public static Map<String, Object> inspect(
            SyntheticPlayer companion,
            BridgeState.ContainerInspectRequest request,
            SafetyGuard safetyGuard,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            ActionRunner actionRunner,
            @Nullable EventQueue eventQueue
    ) {
        return inspectInternal(companion, request, safetyGuard, memoryStore, upgradeUiRegistry, actionRunner, eventQueue, null, true);
    }

    /**
     * Executes in-reach container inspection ({@code move_if_needed = false}) using an optional
     * pre-resolved {@link ContainerAccessResolver.AccessTarget}.
     */
    public static Map<String, Object> inspectInReach(
            SyntheticPlayer companion,
            BridgeState.ContainerInspectRequest request,
            SafetyGuard safetyGuard,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            @Nullable ContainerAccessResolver.AccessTarget preResolvedTarget
    ) {
        return inspectInternal(companion, request, safetyGuard, memoryStore, upgradeUiRegistry, null, null, preResolvedTarget, false);
    }

    private static Map<String, Object> inspectInternal(
            SyntheticPlayer companion,
            BridgeState.ContainerInspectRequest request,
            SafetyGuard safetyGuard,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            @Nullable ActionRunner actionRunner,
            @Nullable EventQueue eventQueue,
            @Nullable ContainerAccessResolver.AccessTarget preResolvedTarget,
            boolean allowNavigation
    ) {
        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = normalizeDimension(request.dimension(), companionDim);
        ServerLevel level = resolveLevel(companion.getServer(), targetDim);
        if (level == null) {
            return errorMap("unknown_dimension", "Dimension '" + targetDim + "' is not loaded");
        }

        BlockPos requestedPos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(requestedPos)) {
            return errorMap("chunk_not_loaded", "Block at (" + requestedPos.toShortString() + ") in " + targetDim + " is not loaded");
        }

        BlockState state = level.getBlockState(requestedPos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        BlockEntity be = level.getBlockEntity(requestedPos);

        // Hard-deny foreign FTB Chunks claims
        SafetyGuard.SafetyDecision claim = safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                targetDim,
                requestedPos.getX(),
                requestedPos.getY(),
                requestedPos.getZ(),
                blockId,
                be != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            Map<String, Object> err = errorMap(claim.code(), claim.reason());
            err.put("hard_denied", claim.hardDenied());
            return err;
        }

        // Resolve optional probe stack
        ProbeResolution probe = resolveProbeStack(companion, request.probeItem(), request.probeInventorySlot());
        if (!probe.ok()) {
            return errorMap(probe.errorCode(), probe.errorMessage());
        }
        ItemStack probeStack = probe.stack();
        String probeItemId = probeStack != null
                ? BuiltInRegistries.ITEM.getKey(probeStack.getItem()).toString()
                : null;

        BaseChestIndexer.CanonicalContainer canonical = BaseChestIndexer.resolveCanonical(level, requestedPos);
        BlockPos primaryPos = canonical.primaryPos();
        BlockState primaryState = level.getBlockState(primaryPos);
        BlockEntity primaryBe = level.getBlockEntity(primaryPos);
        boolean playerContextContainer = isLikelyPlayerContextContainer(primaryState, primaryBe, canonical.blockId());
        Direction side = parseSide(request.side());
        boolean sameDimension = targetDim.equals(companionDim);
        boolean readOnly = request.readOnly();
        boolean moveIfNeeded = allowNavigation && request.moveIfNeeded();
        boolean validateApproach = !readOnly && (moveIfNeeded || preResolvedTarget != null);

        ContainerAccessResolver.AccessTarget directAccess = null;
        ContainerAccessResolver.AccessTarget accessTarget = preResolvedTarget;
        double distance = -1.0;
        if (sameDimension) {
            PathGrid grid = validateApproach
                    ? LocomotionController.createPathGrid(companion, safetyGuard, request.confirmationId())
                    : LocomotionController.createPathGrid(level, safetyGuard, request.confirmationId());
            ContainerAccessResolver.Face preferredFace = ContainerAccessResolver.Face.fromName(request.side());
            ContainerAccessResolver.Face blockFacing = resolveBlockFacing(primaryState);
            Vec3 eyeVec = companion.getEyePosition();
            ContainerAccessResolver.Point3 eye = new ContainerAccessResolver.Point3(eyeVec.x, eyeVec.y, eyeVec.z);
            ContainerAccessResolver.Point3 feet = new ContainerAccessResolver.Point3(companion.getX(), companion.getY(), companion.getZ());
            PathGrid.NodePos primaryNode = toNodePos(primaryPos);
            PathGrid.NodePos secondaryNode = canonical.secondaryPos() != null ? toNodePos(canonical.secondaryPos()) : null;

            directAccess = ContainerAccessResolver.findDirectAccessFromEye(
                    grid, primaryNode, secondaryNode, eye, preferredFace, blockFacing, SURVIVAL_REACH, validateApproach
            );
            if (accessTarget == null) {
                accessTarget = directAccess != null
                        ? directAccess
                        : ContainerAccessResolver.resolve(LocomotionController.createPathGrid(level, safetyGuard,
                                request.confirmationId()), primaryNode, secondaryNode, eye, feet, preferredFace,
                                blockFacing, SURVIVAL_REACH);
            }
            distance = eye.distanceTo(accessTarget.hitPoint());
        }

        boolean inReach = sameDimension && (
                directAccess != null
                        || (!validateApproach && accessTarget != null && !accessTarget.exposed() && distance <= SURVIVAL_REACH)
        );

        // If out of reach (or occluded behind a wall) and caller asks to navigate for authentic
        // menu inspection, reuse or start an idempotent ContainerInspectAction.
        if (!readOnly && sameDimension && moveIfNeeded && actionRunner != null && distance <= MAX_MOVE_IF_NEEDED_DISTANCE) {
            if (actionRunner.activeAction() instanceof ContainerInspectAction existing
                    && existing.matchesCanonicalTarget(targetDim, primaryPos)) {
                existing.refreshRequest(request);
                ContainerAccessResolver.AccessTarget existingTarget = existing.accessTarget();
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("ok", false);
                body.put("code", "moving_into_reach");
                body.put("navigation_started", false);
                body.put("already_navigating", true);
                body.put("action_id", existing.id());
                body.put("distance", round2(distance));
                body.put("position", posMap(primaryPos));
                body.put("target_face", existingTarget.faceName());
                body.put("stand_pos", nodePosMap(existingTarget.standPos()));
                body.put("message", "Already navigating to container; inspection will complete automatically upon arrival.");
                ErrorHintPolicy.attachHint(body);
                return body;
            }
        }

        if (!readOnly && sameDimension && !inReach && moveIfNeeded && actionRunner != null && distance <= MAX_MOVE_IF_NEEDED_DISTANCE) {
            ContainerInspectAction inspectAction = new ContainerInspectAction(
                    actionRunner.allocateActionId(),
                    targetDim,
                    primaryPos,
                    canonical.secondaryPos(),
                    canonical.blockId(),
                    request,
                    accessTarget,
                    memoryStore,
                    upgradeUiRegistry,
                    eventQueue
            );
            ActionRunner.StartResult started = actionRunner.start(inspectAction, companion);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", false);
            body.put("code", "moving_into_reach");
            body.put("navigation_started", true);
            body.put("already_navigating", false);
            body.put("action_id", started.actionId());
            body.put("distance", round2(distance));
            body.put("position", posMap(primaryPos));
            body.put("target_face", accessTarget.faceName());
            body.put("stand_pos", nodePosMap(accessTarget.standPos()));
            body.put("message", "Moving within reach of container; inspection will run automatically upon arrival (listen for container_inspected or action_completed).");
            ErrorHintPolicy.attachHint(body);
            return body;
        }

        // Player-context instanced containers (e.g., Lootr chests/barrels/shulkers, vanilla Ender Chest)
        // must ALWAYS be opened via BlockState#useWithoutItem. Their backing BlockEntity often extends
        // a vanilla container (ChestBlockEntity/BarrelBlockEntity/ShulkerBoxBlockEntity) whose direct
        // MenuProvider / IItemHandler exposes an empty dummy inventory instead of per-player loot.
        if (playerContextContainer) {
            if (!readOnly && sameDimension && inReach && side == null) {
                Map<String, Object> interactionResult = inspectViaBlockInteraction(
                        companion, level, canonical, probeStack, probeItemId, memoryStore, upgradeUiRegistry, accessTarget
                );
                if (interactionResult != null) {
                    return interactionResult;
                }
                return errorMap("container_blocked",
                        "Container " + canonical.blockId() + " at (" + primaryPos.toShortString()
                                + ") did not open a menu on interaction (it may be blocked above or unable to open)");
            }
            if (sameDimension && !inReach) {
                Map<String, Object> err = errorMap("out_of_reach",
                        "Container " + canonical.blockId() + " is " + round2(distance)
                                + " blocks away (survival reach is " + SURVIVAL_REACH
                                + ") and requires player interaction; move closer or set move_if_needed=true");
                err.put("distance", round2(distance));
                return err;
            }
            return errorMap("requires_player_interaction",
                    "Container " + canonical.blockId() + " at (" + primaryPos.toShortString()
                            + ") requires authentic player interaction (set read_only=false, omit side, and be within survival reach)");
        }

        // Try authentic menu opening when in reach and not forced read-only / sided:
        // 1. Standard MenuProvider (preserving CraftingMenu reuse).
        // 2. Safe block interaction (useWithoutItem + empty-hand useItemOn) BEFORE IItemHandler fallback
        //    so interaction-opened modded machines (Mekanism Metallurgic Infuser, AE2 Inscriber) open their real menu.
        if (!readOnly && sameDimension && inReach && side == null) {
            MenuProvider provider = resolveMenuProvider(level, primaryPos);
            if (provider != null) {
                Map<String, Object> menuResult = inspectViaMenu(
                        companion, level, canonical, provider, probeStack, probeItemId, memoryStore, upgradeUiRegistry
                );
                if (menuResult != null) {
                    return menuResult;
                }
            }
            Map<String, Object> securityDenied = checkMekanismSecurityDenied(companion, level, primaryPos, primaryBe);
            if (securityDenied != null) {
                Map<String, Object> err = errorMap("access_denied_security",
                        "Container " + canonical.blockId() + " at (" + primaryPos.toShortString()
                                + ") is locked by Mekanism security (" + securityDenied.getOrDefault("mode", "private") + ")");
                err.put("security_blocked", true);
                err.put("security", securityDenied);
                return err;
            }
            Map<String, Object> interactionResult = inspectViaBlockInteraction(
                    companion, level, canonical, probeStack, probeItemId, memoryStore, upgradeUiRegistry, accessTarget
            );
            if (interactionResult != null) {
                return interactionResult;
            }
        }

        // Safe IItemHandler fallback (read-only, sided, blocked chest, or truly menuless container)
        String fallbackReason = readOnly ? "read_only"
                : side != null ? "sided_query"
                : !sameDimension ? "cross_dimension_readonly"
                : !inReach ? "out_of_reach_readonly_fallback"
                : "menuless_container_fallback";

        Map<String, Object> handlerResult = inspectViaItemHandler(
                level, canonical, side, probeStack, probeItemId, memoryStore, upgradeUiRegistry, fallbackReason
        );
        if (handlerResult != null) {
            return handlerResult;
        }

        // Auto-prune if tracked position no longer hosts an IItemHandler
        memoryStore.removeChestCoveringPosNoSave(targetDim, requestedPos.getX(), requestedPos.getY(), requestedPos.getZ());
        memoryStore.flushIfDirty();

        return errorMap("not_a_container",
                "Block " + blockId + " at (" + primaryPos.toShortString() + ") exposes neither a MenuProvider nor an IItemHandler");
    }

    /**
     * Executes an authentic container transfer ({@code deposit}, {@code withdraw}, or
     * {@code install_upgrade}) assuming the caller has already moved Muse within survival reach.
     */
    public static Map<String, Object> transfer(
            SyntheticPlayer companion,
            BridgeState.ContainerTransferRequest request,
            SafetyGuard safetyGuard,
            WorldMemoryStore memoryStore
    ) {
        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = normalizeDimension(request.dimension(), companionDim);
        boolean explicitCount = request.count() != null;
        int requestedCount = explicitCount
                ? Math.clamp(request.count(), 1, MAX_TRANSFER_COUNT)
                : MAX_TRANSFER_COUNT;
        int errReqCount = explicitCount ? requestedCount : 0;
        if (!targetDim.equals(companionDim)) {
            return transferErrorMap("wrong_dimension",
                    "Companion is in " + companionDim + " but target container is in " + targetDim,
                    errReqCount);
        }

        ServerLevel level = companion.serverLevel();
        BlockPos requestedPos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(requestedPos)) {
            return transferErrorMap("chunk_not_loaded",
                    "Block at (" + requestedPos.toShortString() + ") is not loaded",
                    errReqCount);
        }

        BlockState state = level.getBlockState(requestedPos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        BlockEntity be = level.getBlockEntity(requestedPos);

        SafetyGuard.SafetyDecision claim = safetyGuard.evaluateBlock(
                SafetyGuard.BlockOperation.INTERACT,
                targetDim,
                requestedPos.getX(),
                requestedPos.getY(),
                requestedPos.getZ(),
                blockId,
                be != null,
                request.confirmationId()
        );
        if (!claim.allowed()) {
            Map<String, Object> err = transferErrorMap(claim.code(), claim.reason(), errReqCount);
            err.put("hard_denied", claim.hardDenied());
            return err;
        }

        BaseChestIndexer.CanonicalContainer canonical = BaseChestIndexer.resolveCanonical(level, requestedPos);
        BlockPos primaryPos = canonical.primaryPos();
        BlockState primaryState = level.getBlockState(primaryPos);
        BlockEntity primaryBe = level.getBlockEntity(primaryPos);
        boolean playerContextContainer = isLikelyPlayerContextContainer(primaryState, primaryBe, canonical.blockId());
        Direction side = parseSide(request.side());
        ContainerAccessResolver.AccessTarget accessTarget = resolveAccessTarget(
                companion, level, canonical, safetyGuard, request.side(), request.confirmationId()
        );
        double distance = companion.getEyePosition().distanceTo(toVec3(accessTarget.hitPoint()));
        boolean inReach = accessTarget.clearLineOfSight()
                ? distance <= SURVIVAL_REACH
                : (!accessTarget.exposed() && distance <= SURVIVAL_REACH);
        if (!inReach) {
            Map<String, Object> err = transferErrorMap("out_of_reach",
                    "Container is " + round2(distance) + " blocks away (survival reach is " + SURVIVAL_REACH + ")",
                    errReqCount);
            err.put("distance", round2(distance));
            return err;
        }

        String direction = request.direction().trim().toLowerCase(Locale.ROOT);
        String normalizedItemId = normalizeOptionalItemId(request.itemId());

        // Pre-check rare-item lock on deposit / install_upgrade when item is known by slot or id
        if ("deposit".equals(direction) || "install_upgrade".equals(direction)) {
            SafetyGuard.SafetyDecision rare = checkOutgoingRareLock(
                    companion.getInventory(), request.sourceSlot(), normalizedItemId, safetyGuard, request.confirmationId()
            );
            if (!rare.allowed()) {
                Map<String, Object> err = transferErrorMap(rare.code(), rare.reason(), errReqCount);
                err.put("requires_confirmation", true);
                if (normalizedItemId != null) {
                    err.put("scope", SafetyGuard.itemScopeKey(normalizedItemId));
                }
                return err;
            }
        }

        // Player-context instanced containers (Lootr, vanilla Ender Chest) must open via useWithoutItem
        // so per-player loot tables are populated instead of touching an empty backing BlockEntity.
        if (playerContextContainer) {
            if (side != null) {
                return transferErrorMap("requires_player_interaction",
                        "Container " + canonical.blockId() + " at (" + primaryPos.toShortString()
                                + ") requires authentic player interaction (omit 'side')",
                        errReqCount);
            }
            Map<String, Object> interactionOutcome = transferViaBlockInteraction(
                    companion, level, canonical, direction,
                    normalizedItemId, request.sourceSlot(), request.targetSlot(), requestedCount, explicitCount,
                    safetyGuard, request.confirmationId(), memoryStore, accessTarget
            );
            if (interactionOutcome != null) {
                return interactionOutcome;
            }
            return transferErrorMap("container_blocked",
                    "Container " + canonical.blockId() + " at (" + primaryPos.toShortString()
                            + ") did not open a menu on interaction (it may be blocked above or unable to open)",
                    errReqCount);
        }

        // Prefer authentic AbstractContainerMenu (MenuProvider, then safe block interaction)
        // before falling back to Capabilities.ItemHandler.BLOCK when no explicit side is requested.
        if (side == null) {
            MenuProvider provider = resolveMenuProvider(level, primaryPos);
            if (provider != null) {
                Map<String, Object> menuOutcome = transferViaMenu(
                        companion, level, canonical, provider, direction,
                        normalizedItemId, request.sourceSlot(), request.targetSlot(), requestedCount, explicitCount,
                        safetyGuard, request.confirmationId(), memoryStore
                );
                if (menuOutcome != null) {
                    return menuOutcome;
                }
            }
            Map<String, Object> securityDenied = checkMekanismSecurityDenied(companion, level, primaryPos, primaryBe);
            if (securityDenied != null) {
                Map<String, Object> err = transferErrorMap("access_denied_security",
                        "Container " + canonical.blockId() + " at (" + primaryPos.toShortString()
                                + ") is locked by Mekanism security (" + securityDenied.getOrDefault("mode", "private") + ")",
                        errReqCount);
                err.put("security_blocked", true);
                err.put("security", securityDenied);
                return err;
            }
            Map<String, Object> interactionOutcome = transferViaBlockInteraction(
                    companion, level, canonical, direction,
                    normalizedItemId, request.sourceSlot(), request.targetSlot(), requestedCount, explicitCount,
                    safetyGuard, request.confirmationId(), memoryStore, accessTarget
            );
            if (interactionOutcome != null) {
                return interactionOutcome;
            }
        }

        // Fallback to Capabilities.ItemHandler.BLOCK
        Map<String, Object> handlerOutcome = transferViaItemHandler(
                companion, level, canonical, side, direction,
                normalizedItemId, request.sourceSlot(), request.targetSlot(), requestedCount, explicitCount,
                safetyGuard, request.confirmationId(), memoryStore
        );
        if (handlerOutcome != null) {
            return handlerOutcome;
        }

        memoryStore.removeChestCoveringPosNoSave(targetDim, requestedPos.getX(), requestedPos.getY(), requestedPos.getZ());
        memoryStore.flushIfDirty();
        return transferErrorMap("not_a_container",
                "Block " + blockId + " at (" + primaryPos.toShortString() + ") exposes neither a MenuProvider nor an IItemHandler",
                errReqCount);
    }

    /**
     * Convenience helper for {@code CraftAction} to withdraw up to {@code count} items matching
     * {@code itemId} from a Base Chest Map position once already within survival reach.
     */
    public static int withdrawForCrafting(
            SyntheticPlayer companion,
            BlockPos pos,
            String itemId,
            int count,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId,
            WorldMemoryStore memoryStore
    ) {
        BridgeState.ContainerTransferRequest req = new BridgeState.ContainerTransferRequest(
                new BridgeState.BlockPosInput(pos.getX(), pos.getY(), pos.getZ()),
                companion.serverLevel().dimension().location().toString(),
                "withdraw",
                itemId,
                null,
                null,
                count,
                null,
                confirmationId
        );
        Map<String, Object> res = transfer(companion, req, safetyGuard, memoryStore);
        if (Boolean.TRUE.equals(res.get("ok")) && res.get("transferred_count") instanceof Number n) {
            return n.intValue();
        }
        return 0;
    }

    // --- Menu-based introspection ---

    @Nullable
    private static Map<String, Object> inspectViaMenu(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            MenuProvider provider,
            @Nullable ItemStack probeStack,
            @Nullable String probeItemId,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry
    ) {
        if (openCraftingMenuAt(companion, canonical.primaryPos()) == null) {
            OptionalInt opened = companion.openMenu(provider);
            if (opened.isEmpty() || companion.containerMenu == companion.inventoryMenu) {
                return null;
            }
        }
        String title = provider.getDisplayName().getString();
        return inspectOpenedMenu(
                companion, level, canonical, title, probeStack, probeItemId, memoryStore, upgradeUiRegistry
        );
    }

    @Nullable
    private static Map<String, Object> inspectViaBlockInteraction(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            @Nullable ItemStack probeStack,
            @Nullable String probeItemId,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            @Nullable ContainerAccessResolver.AccessTarget accessTarget
    ) {
        BlockPos interactPos = accessTarget != null ? toBlockPos(accessTarget.targetPos()) : canonical.primaryPos();
        Direction face = accessTarget != null ? toDirection(accessTarget.face()) : Direction.NORTH;
        Vec3 hitPos = accessTarget != null ? toVec3(accessTarget.hitPoint()) : Vec3.atCenterOf(interactPos);
        if (!tryOpenMenuViaBlockInteraction(companion, level, interactPos, face, hitPos)) {
            return null;
        }
        String title = resolveTitle(level, canonical.primaryPos(), level.getBlockEntity(canonical.primaryPos()));
        return inspectOpenedMenu(
                companion, level, canonical, title, probeStack, probeItemId, memoryStore, upgradeUiRegistry
        );
    }

    private static Map<String, Object> inspectOpenedMenu(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            String title,
            @Nullable ItemStack probeStack,
            @Nullable String probeItemId,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry
    ) {
        AbstractContainerMenu menu = companion.containerMenu;
        try {
            String menuClassName = menu.getClass().getSimpleName();
            Inventory playerInv = companion.getInventory();

            List<Map<String, Object>> slotEntries = new ArrayList<>(menu.slots.size());
            List<ItemStack> containerStacks = new ArrayList<>();
            List<Integer> upgradeSlots = new ArrayList<>();
            List<Integer> matchingProbeSlots = new ArrayList<>();

            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                boolean isPlayerInv = (slot.container == playerInv);
                ItemStack stack = slot.getItem();
                String slotSemanticId = resolveSlotSemanticId(menu, slot);
                List<String> innerSlotHierarchy = resolveInnerSlotClassHierarchy(slot);
                SlotClassifier.SlotRole role = SlotClassifier.classify(
                        SlotClassifier.classHierarchyNames(slot.getClass()),
                        slotSemanticId,
                        innerSlotHierarchy,
                        i,
                        menuClassName,
                        isPlayerInv
                );
                Boolean mayPlace = probeStack != null ? safeMayPlace(slot, probeStack) : null;
                boolean mayPickup = safeMayPickup(slot, companion);

                if (!isPlayerInv) {
                    containerStacks.add(stack.copy());
                    if (role.isUpgradeOrAugment()) {
                        upgradeSlots.add(i);
                    }
                    if (Boolean.TRUE.equals(mayPlace)) {
                        matchingProbeSlots.add(i);
                    }
                }

                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("index", i);
                entry.put("is_player_inventory", isPlayerInv);
                entry.put("item", stackSummaryOrNull(stack, level.registryAccess()));
                entry.put("max_stack_size", probeStack != null ? slot.getMaxStackSize(probeStack) : slot.getMaxStackSize());
                entry.put("slot_class", slot.getClass().getSimpleName());
                if (slotSemanticId != null) {
                    entry.put("slot_semantic", slotSemanticId);
                }
                if (innerSlotHierarchy != null && !innerSlotHierarchy.isEmpty()) {
                    entry.put("inner_slot_class", innerSlotHierarchy.get(0));
                }
                entry.put("role", role.name());
                entry.put("may_place", mayPlace);
                entry.put("may_pickup", mayPickup);
                slotEntries.add(entry);
            }

            // Refresh Base Chest Map immediately
            BaseChestIndexer.indexFromStacks(level, canonical, title, containerStacks, memoryStore);

            BlockEntity be = level.getBlockEntity(canonical.primaryPos());
            List<String> upgradeUiIds = upgradeUiRegistry.matchingProviderIds(be);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", true);
            body.put("dimension", level.dimension().location().toString());
            body.put("position", posMap(canonical.primaryPos()));
            body.put("secondary_pos", canonical.secondaryPos() != null ? posMap(canonical.secondaryPos()) : null);
            body.put("block_id", canonical.blockId());
            body.put("container_title", title);
            body.put("menu_class", menuClassName);
            body.put("inspected_via", "menu");
            body.put("probe_item", probeItemId);
            body.put("container_slot_count", containerStacks.size());
            body.put("total_slot_count", slotEntries.size());
            body.put("upgrade_slots", upgradeSlots);
            body.put("matching_probe_slots", matchingProbeSlots);
            body.put("upgrade_ui_providers", upgradeUiIds);
            body.put("slots", slotEntries);
            if (menu instanceof CraftingMenu) {
                body.put("manual_crafting", true);
                body.put("menu_kept_open", true);
            }
            return body;
        } finally {
            if (companion.containerMenu != companion.inventoryMenu && !(menu instanceof CraftingMenu)) {
                companion.closeContainer();
            }
        }
    }

    // --- IItemHandler fallback introspection ---

    @Nullable
    private static Map<String, Object> inspectViaItemHandler(
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            @Nullable Direction side,
            @Nullable ItemStack probeStack,
            @Nullable String probeItemId,
            WorldMemoryStore memoryStore,
            UpgradeUiProvider.Registry upgradeUiRegistry,
            String fallbackReason
    ) {
        HandlerBundle bundle = resolveItemHandlers(level, canonical, side);
        if (bundle == null) {
            return null;
        }

        BlockEntity be = level.getBlockEntity(canonical.primaryPos());
        String title = resolveTitle(level, canonical.primaryPos(), be);
        String handlerClassName = bundle.primary().getClass().getSimpleName();

        List<Map<String, Object>> slotEntries = new ArrayList<>(bundle.totalSlots());
        List<ItemStack> containerStacks = new ArrayList<>(bundle.totalSlots());
        List<Integer> upgradeSlots = new ArrayList<>();
        List<Integer> matchingProbeSlots = new ArrayList<>();

        for (int i = 0; i < bundle.totalSlots(); i++) {
            ItemStack stack = bundle.getStackInSlot(i);
            containerStacks.add(stack.copy());
            SlotClassifier.SlotRole role = SlotClassifier.classify(List.of(), i, canonical.blockId(), false);
            Boolean mayPlace = probeStack != null ? bundle.isItemValid(i, probeStack) : null;

            if (role.isUpgradeOrAugment()) {
                upgradeSlots.add(i);
            }
            if (Boolean.TRUE.equals(mayPlace)) {
                matchingProbeSlots.add(i);
            }

            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("index", i);
            entry.put("is_player_inventory", false);
            entry.put("item", stackSummaryOrNull(stack, level.registryAccess()));
            entry.put("max_stack_size", bundle.getSlotLimit(i));
            entry.put("slot_class", handlerClassName);
            entry.put("role", role.name());
            entry.put("may_place", mayPlace);
            entry.put("may_pickup", true);
            slotEntries.add(entry);
        }

        BaseChestIndexer.indexFromStacks(level, canonical, title, containerStacks, memoryStore);
        List<String> upgradeUiIds = upgradeUiRegistry.matchingProviderIds(be);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("dimension", level.dimension().location().toString());
        body.put("position", posMap(canonical.primaryPos()));
        body.put("secondary_pos", canonical.secondaryPos() != null ? posMap(canonical.secondaryPos()) : null);
        body.put("block_id", canonical.blockId());
        body.put("container_title", title);
        body.put("menu_class", handlerClassName);
        body.put("inspected_via", "item_handler");
        body.put("fallback_reason", fallbackReason);
        body.put("probe_item", probeItemId);
        body.put("container_slot_count", containerStacks.size());
        body.put("total_slot_count", slotEntries.size());
        body.put("upgrade_slots", upgradeSlots);
        body.put("matching_probe_slots", matchingProbeSlots);
        body.put("upgrade_ui_providers", upgradeUiIds);
        body.put("slots", slotEntries);
        return body;
    }

    // --- Menu-based transfer ---

    @Nullable
    private static Map<String, Object> transferViaMenu(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            MenuProvider provider,
            String direction,
            @Nullable String itemId,
            @Nullable Integer sourceSlot,
            @Nullable Integer targetSlot,
            int requestedCount,
            boolean explicitCount,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId,
            WorldMemoryStore memoryStore
    ) {
        if (openCraftingMenuAt(companion, canonical.primaryPos()) == null) {
            OptionalInt opened = companion.openMenu(provider);
            if (opened.isEmpty() || companion.containerMenu == companion.inventoryMenu) {
                return null;
            }
        }
        String title = provider.getDisplayName().getString();
        return transferOpenedMenu(
                companion, level, canonical, title, direction,
                itemId, sourceSlot, targetSlot, requestedCount, explicitCount,
                safetyGuard, confirmationId, memoryStore
        );
    }

    @Nullable
    private static Map<String, Object> transferViaBlockInteraction(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            String direction,
            @Nullable String itemId,
            @Nullable Integer sourceSlot,
            @Nullable Integer targetSlot,
            int requestedCount,
            boolean explicitCount,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId,
            WorldMemoryStore memoryStore,
            @Nullable ContainerAccessResolver.AccessTarget accessTarget
    ) {
        BlockPos interactPos = accessTarget != null ? toBlockPos(accessTarget.targetPos()) : canonical.primaryPos();
        Direction face = accessTarget != null ? toDirection(accessTarget.face()) : Direction.NORTH;
        Vec3 hitPos = accessTarget != null ? toVec3(accessTarget.hitPoint()) : Vec3.atCenterOf(interactPos);
        if (!tryOpenMenuViaBlockInteraction(companion, level, interactPos, face, hitPos)) {
            return null;
        }
        String title = resolveTitle(level, canonical.primaryPos(), level.getBlockEntity(canonical.primaryPos()));
        return transferOpenedMenu(
                companion, level, canonical, title, direction,
                itemId, sourceSlot, targetSlot, requestedCount, explicitCount,
                safetyGuard, confirmationId, memoryStore
        );
    }

    private static Map<String, Object> transferOpenedMenu(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            String title,
            String direction,
            @Nullable String itemId,
            @Nullable Integer sourceSlot,
            @Nullable Integer targetSlot,
            int requestedCount,
            boolean explicitCount,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId,
            WorldMemoryStore memoryStore
    ) {
        AbstractContainerMenu menu = companion.containerMenu;
        try {
            String menuClassName = menu.getClass().getSimpleName();
            Inventory playerInv = companion.getInventory();

            List<Integer> containerSlotIndices = new ArrayList<>();
            Map<Integer, SlotClassifier.SlotRole> roles = new LinkedHashMap<>();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                if (slot.container != playerInv) {
                    containerSlotIndices.add(i);
                    String slotSemanticId = resolveSlotSemanticId(menu, slot);
                    List<String> innerSlotHierarchy = resolveInnerSlotClassHierarchy(slot);
                    roles.put(i, SlotClassifier.classify(
                            SlotClassifier.classHierarchyNames(slot.getClass()),
                            slotSemanticId,
                            innerSlotHierarchy,
                            i,
                            menuClassName,
                            false
                    ));
                }
            }

            TransferStats stats;
            if ("withdraw".equals(direction)) {
                stats = executeMenuWithdraw(
                        companion, menu, containerSlotIndices, itemId, sourceSlot, targetSlot, requestedCount, explicitCount
                );
            } else if ("deposit".equals(direction) || "install_upgrade".equals(direction)) {
                boolean upgradeOnly = "install_upgrade".equals(direction);
                stats = executeMenuDeposit(
                        companion, menu, containerSlotIndices, roles, upgradeOnly,
                        itemId, sourceSlot, targetSlot, requestedCount, explicitCount, safetyGuard, confirmationId
                );
            } else {
                return transferErrorMap("invalid_direction",
                        "Unknown direction '" + direction + "'. Use: deposit, withdraw, install_upgrade",
                        explicitCount ? requestedCount : 0);
            }

            if (stats.errorCode != null) {
                Map<String, Object> err = transferErrorMap(stats.errorCode, stats.errorMessage, stats.requestedCount);
                if (stats.droppedOverflowCount > 0) {
                    err.put("dropped_overflow_count", stats.droppedOverflowCount);
                }
                return err;
            }

            menu.broadcastChanges();

            List<ItemStack> updatedStacks = new ArrayList<>(containerSlotIndices.size());
            for (int idx : containerSlotIndices) {
                updatedStacks.add(menu.slots.get(idx).getItem().copy());
            }
            BaseChestIndexer.indexFromStacks(level, canonical, title, updatedStacks, memoryStore);

            Map<String, Object> response = buildTransferResponse(companion, level, canonical, direction, stats, "menu");
            if (menu instanceof CraftingMenu) {
                response.put("manual_crafting", true);
                response.put("menu_kept_open", true);
            }
            return response;
        } finally {
            if (companion.containerMenu != companion.inventoryMenu && !(menu instanceof CraftingMenu)) {
                companion.closeContainer();
            }
        }
    }

    private static TransferStats executeMenuDeposit(
            SyntheticPlayer companion,
            AbstractContainerMenu menu,
            List<Integer> containerSlotIndices,
            Map<Integer, SlotClassifier.SlotRole> roles,
            boolean upgradeOnly,
            @Nullable String wantedItemId,
            @Nullable Integer sourceInvSlot,
            @Nullable Integer targetMenuSlot,
            int requestedCount,
            boolean explicitCount,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId
    ) {
        int errReqCount = explicitCount ? requestedCount : 0;
        Inventory inv = companion.getInventory();
        if (targetMenuSlot != null && !containerSlotIndices.contains(targetMenuSlot)) {
            return TransferStats.error("invalid_target_slot",
                    "target_slot " + targetMenuSlot + " is not a container slot in this menu",
                    errReqCount);
        }

        List<Integer> candidateSourceSlots = new ArrayList<>();
        if (sourceInvSlot != null) {
            if (sourceInvSlot < 0 || sourceInvSlot >= inv.items.size()) {
                return TransferStats.error("invalid_source_slot", "source_slot out of range (0..35)", errReqCount);
            }
            if (inv.items.get(sourceInvSlot).isEmpty()) {
                return TransferStats.error("empty_source_slot", "Inventory slot " + sourceInvSlot + " is empty", errReqCount);
            }
            candidateSourceSlots.add(sourceInvSlot);
        } else if (wantedItemId != null) {
            for (int i = 0; i < inv.items.size(); i++) {
                ItemStack s = inv.items.get(i);
                if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(wantedItemId)) {
                    candidateSourceSlots.add(i);
                }
            }
            if (candidateSourceSlots.isEmpty()) {
                return TransferStats.error("item_not_found", "Item " + wantedItemId + " not found in inventory", errReqCount);
            }
        } else {
            return TransferStats.error("missing_source", "Either item_id or source_slot is required", errReqCount);
        }

        int availableCount = 0;
        for (int srcIdx : candidateSourceSlots) {
            availableCount += inv.items.get(srcIdx).getCount();
        }
        int effectiveRequested = ContainerTransferContract.effectiveRequestedCount(explicitCount, requestedCount, availableCount);

        // Verify upgrade target slot compatibility explicitly if caller specified target_slot
        ItemStack firstSource = inv.items.get(candidateSourceSlots.get(0));
        if (targetMenuSlot != null) {
            Slot dst = menu.slots.get(targetMenuSlot);
            if (!safeMayPlace(dst, firstSource)) {
                return TransferStats.error(ContainerTransferContract.ERROR_SLOT_INCOMPATIBLE,
                        "Container slot " + targetMenuSlot + " rejected item " + BuiltInRegistries.ITEM.getKey(firstSource.getItem()),
                        effectiveRequested);
            }
        }

        // Build ordered target list: explicit target_slot, else compatible partial stacks then empty slots
        boolean sawCompatibleSlot = targetMenuSlot != null;
        boolean sawFullCompatibleSlot = false;
        boolean rareBlocked = false;
        boolean slotLimitHit = false;
        List<Integer> orderedTargets = new ArrayList<>();
        if (targetMenuSlot != null) {
            orderedTargets.add(targetMenuSlot);
        } else {
            List<Integer> upgradeMatching = new ArrayList<>();
            List<Integer> generalPartial = new ArrayList<>();
            List<Integer> generalEmpty = new ArrayList<>();

            for (int idx : containerSlotIndices) {
                Slot dst = menu.slots.get(idx);
                SlotClassifier.SlotRole role = roles.getOrDefault(idx, SlotClassifier.SlotRole.GENERAL);
                if (upgradeOnly) {
                    if (role.isUpgradeOrAugment() && safeMayPlace(dst, firstSource)) {
                        sawCompatibleSlot = true;
                        upgradeMatching.add(idx);
                    }
                    continue;
                }
                if (role == SlotClassifier.SlotRole.OUTPUT) {
                    continue;
                }
                if (!safeMayPlace(dst, firstSource)) {
                    continue;
                }
                sawCompatibleSlot = true;
                ItemStack existing = dst.getItem();
                if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, firstSource)) {
                    generalPartial.add(idx);
                } else if (existing.isEmpty()) {
                    generalEmpty.add(idx);
                } else {
                    sawFullCompatibleSlot = true;
                }
            }
            if (upgradeOnly) {
                if (upgradeMatching.isEmpty()) {
                    return TransferStats.error(ContainerTransferContract.ERROR_NO_COMPATIBLE_UPGRADE_SLOT,
                            "No UPGRADE or AUGMENT slot accepts " + BuiltInRegistries.ITEM.getKey(firstSource.getItem()),
                            effectiveRequested);
                }
                orderedTargets.addAll(upgradeMatching);
            } else {
                orderedTargets.addAll(generalPartial);
                orderedTargets.addAll(generalEmpty);
            }
        }

        int remaining = requestedCount;
        int transferred = 0;
        String movedItemId = BuiltInRegistries.ITEM.getKey(firstSource.getItem()).toString();
        List<Map<String, Object>> movedDetails = new ArrayList<>();

        for (int srcIdx : candidateSourceSlots) {
            if (remaining <= 0) {
                break;
            }
            ItemStack src = inv.items.get(srcIdx);
            if (src.isEmpty()) {
                continue;
            }
            String srcId = BuiltInRegistries.ITEM.getKey(src.getItem()).toString();
            SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(srcId, src.getRarity().name(), confirmationId);
            if (!rare.allowed()) {
                if (transferred == 0) {
                    return TransferStats.error(rare.code(), rare.reason(), effectiveRequested);
                }
                rareBlocked = true;
                break;
            }

            for (int dstIdx : orderedTargets) {
                if (remaining <= 0 || src.isEmpty()) {
                    break;
                }
                Slot dst = menu.slots.get(dstIdx);
                if (!safeMayPlace(dst, src)) {
                    continue;
                }
                sawCompatibleSlot = true;
                ItemStack existing = dst.getItem();
                if (!existing.isEmpty() && !ItemStack.isSameItemSameComponents(existing, src)) {
                    sawFullCompatibleSlot = true;
                    continue;
                }
                int slotMax = dst.getMaxStackSize(src);
                int maxAllowed = Math.min(slotMax, src.getMaxStackSize());
                int space = existing.isEmpty() ? maxAllowed : maxAllowed - existing.getCount();
                if (space <= 0) {
                    if (slotMax < src.getMaxStackSize()) {
                        slotLimitHit = true;
                    } else {
                        sawFullCompatibleSlot = true;
                    }
                    continue;
                }
                int moveCount = Math.min(Math.min(remaining, src.getCount()), space);
                if (moveCount < Math.min(remaining, src.getCount()) && slotMax < src.getMaxStackSize()) {
                    slotLimitHit = true;
                }
                if (existing.isEmpty()) {
                    dst.set(src.copyWithCount(moveCount));
                } else {
                    existing.grow(moveCount);
                    dst.set(existing);
                }
                dst.setChanged();
                src.shrink(moveCount);
                if (src.isEmpty()) {
                    inv.items.set(srcIdx, ItemStack.EMPTY);
                }
                remaining -= moveCount;
                transferred += moveCount;
                movedItemId = srcId;
                movedDetails.add(Map.of("source_slot", srcIdx, "target_slot", dstIdx, "count", moveCount));
            }
        }

        if (transferred == 0) {
            String errCode = ContainerTransferContract.resolveDepositZeroErrorCode(
                    sawCompatibleSlot, sawFullCompatibleSlot, upgradeOnly
            );
            String errMsg = ContainerTransferContract.ERROR_SLOT_INCOMPATIBLE.equals(errCode)
                    ? "No container slot accepts this item"
                    : "Container has no remaining space for this item";
            return TransferStats.error(errCode, errMsg, effectiveRequested);
        }
        String partialReason = ContainerTransferContract.resolveDepositPartialReason(
                rareBlocked, sawFullCompatibleSlot || (availableCount >= effectiveRequested && transferred < effectiveRequested), slotLimitHit
        );
        return TransferStats.ok(movedItemId, transferred, effectiveRequested, partialReason, 0, movedDetails);
    }

    private static TransferStats executeMenuWithdraw(
            SyntheticPlayer companion,
            AbstractContainerMenu menu,
            List<Integer> containerSlotIndices,
            @Nullable String wantedItemId,
            @Nullable Integer sourceMenuSlot,
            @Nullable Integer targetInvSlot,
            int requestedCount,
            boolean explicitCount
    ) {
        int errReqCount = explicitCount ? requestedCount : 0;
        Inventory inv = companion.getInventory();
        if (targetInvSlot != null && (targetInvSlot < 0 || targetInvSlot >= inv.items.size())) {
            return TransferStats.error("invalid_target_slot", "target_slot out of range (0..35)", errReqCount);
        }

        List<Integer> candidateSlots = new ArrayList<>();
        if (sourceMenuSlot != null) {
            if (!containerSlotIndices.contains(sourceMenuSlot)) {
                return TransferStats.error("invalid_source_slot",
                        "source_slot " + sourceMenuSlot + " is not a container slot in this menu",
                        errReqCount);
            }
            if (menu.slots.get(sourceMenuSlot).getItem().isEmpty()) {
                return TransferStats.error("empty_source_slot", "Container slot " + sourceMenuSlot + " is empty", errReqCount);
            }
            candidateSlots.add(sourceMenuSlot);
        } else if (wantedItemId != null) {
            for (int idx : containerSlotIndices) {
                ItemStack s = menu.slots.get(idx).getItem();
                if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(wantedItemId)) {
                    candidateSlots.add(idx);
                }
            }
            if (candidateSlots.isEmpty()) {
                return TransferStats.error("item_not_found", "Item " + wantedItemId + " not found in container", errReqCount);
            }
        } else {
            return TransferStats.error("missing_source", "Either item_id or source_slot is required", errReqCount);
        }

        int availableCount = 0;
        for (int idx : candidateSlots) {
            availableCount += menu.slots.get(idx).getItem().getCount();
        }
        int effectiveRequested = ContainerTransferContract.effectiveRequestedCount(explicitCount, requestedCount, availableCount);

        int remaining = requestedCount;
        int transferred = 0;
        boolean sawExtractableItem = false;
        boolean sawBlockedPickup = false;
        boolean sawInventoryFull = false;
        String movedItemId = wantedItemId;
        List<Map<String, Object>> movedDetails = new ArrayList<>();

        for (int srcIdx : candidateSlots) {
            if (remaining <= 0) {
                break;
            }
            Slot srcSlot = menu.slots.get(srcIdx);
            if (!safeMayPickup(srcSlot, companion)) {
                sawBlockedPickup = true;
                continue;
            }
            ItemStack src = srcSlot.getItem();
            if (src.isEmpty()) {
                continue;
            }
            sawExtractableItem = true;
            String currentId = BuiltInRegistries.ITEM.getKey(src.getItem()).toString();
            int want = Math.min(remaining, src.getCount());
            int moved = insertIntoPlayerInventory(inv, src.copyWithCount(want), targetInvSlot);
            if (moved <= 0) {
                sawInventoryFull = true;
                break;
            }
            if (moved < want) {
                sawInventoryFull = true;
            }
            ItemStack taken = src.copyWithCount(moved);
            src.shrink(moved);
            if (src.isEmpty()) {
                srcSlot.set(ItemStack.EMPTY);
            } else {
                srcSlot.set(src);
            }
            srcSlot.setChanged();
            try {
                srcSlot.onTake(companion, taken);
            } catch (Throwable ignored) {
                // Some modded result slots assume client sync; item is already transferred safely.
            }
            remaining -= moved;
            transferred += moved;
            movedItemId = currentId;
            movedDetails.add(Map.of("source_slot", srcIdx, "count", moved));
        }

        if (transferred == 0) {
            String errCode = ContainerTransferContract.resolveWithdrawZeroErrorCode(
                    sawInventoryFull, sawBlockedPickup, sawExtractableItem
            );
            String errMsg = ContainerTransferContract.ERROR_INVENTORY_FULL.equals(errCode)
                    ? "Companion inventory is full; could not withdraw items"
                    : "Container slot blocked pickup of items";
            return TransferStats.error(errCode, errMsg, effectiveRequested);
        }
        String partialReason = ContainerTransferContract.resolveWithdrawPartialReason(sawInventoryFull);
        return TransferStats.ok(movedItemId, transferred, effectiveRequested, partialReason, 0, movedDetails);
    }

    // --- IItemHandler fallback transfer ---

    @Nullable
    private static Map<String, Object> transferViaItemHandler(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            @Nullable Direction side,
            String direction,
            @Nullable String wantedItemId,
            @Nullable Integer sourceSlot,
            @Nullable Integer targetSlot,
            int requestedCount,
            boolean explicitCount,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId,
            WorldMemoryStore memoryStore
    ) {
        HandlerBundle bundle = resolveItemHandlers(level, canonical, side);
        if (bundle == null) {
            return null;
        }
        int errReqCount = explicitCount ? requestedCount : 0;
        Inventory inv = companion.getInventory();
        TransferStats stats;

        if ("withdraw".equals(direction)) {
            List<Integer> candidates = new ArrayList<>();
            if (sourceSlot != null) {
                if (sourceSlot < 0 || sourceSlot >= bundle.totalSlots()) {
                    return transferErrorMap("invalid_source_slot",
                            "source_slot out of range (0.." + (bundle.totalSlots() - 1) + ")", errReqCount);
                }
                candidates.add(sourceSlot);
            } else if (wantedItemId != null) {
                for (int i = 0; i < bundle.totalSlots(); i++) {
                    ItemStack s = bundle.getStackInSlot(i);
                    if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(wantedItemId)) {
                        candidates.add(i);
                    }
                }
                if (candidates.isEmpty()) {
                    return transferErrorMap("item_not_found", "Item " + wantedItemId + " not found in container", errReqCount);
                }
            } else {
                return transferErrorMap("missing_source", "Either item_id or source_slot is required", errReqCount);
            }

            int availableCount = 0;
            for (int idx : candidates) {
                availableCount += bundle.getStackInSlot(idx).getCount();
            }
            int effectiveRequested = ContainerTransferContract.effectiveRequestedCount(explicitCount, requestedCount, availableCount);

            int remaining = requestedCount;
            int transferred = 0;
            int droppedOverflowCount = 0;
            boolean sawExtractableItem = false;
            boolean sawBlockedPickup = false;
            boolean sawInventoryFull = false;
            String movedItemId = wantedItemId;
            List<Map<String, Object>> details = new ArrayList<>();

            for (int srcIdx : candidates) {
                if (remaining <= 0) {
                    break;
                }
                ItemStack simulated = bundle.extractItem(srcIdx, remaining, true);
                if (simulated.isEmpty()) {
                    sawBlockedPickup = true;
                    continue;
                }
                sawExtractableItem = true;
                String currentId = BuiltInRegistries.ITEM.getKey(simulated.getItem()).toString();
                int space = computePlayerInventorySpace(inv, simulated, targetSlot);
                int toTake = Math.min(remaining, Math.min(simulated.getCount(), space));
                if (toTake <= 0) {
                    sawInventoryFull = true;
                    break;
                }
                ItemStack extracted = bundle.extractItem(srcIdx, toTake, false);
                if (extracted.isEmpty()) {
                    sawBlockedPickup = true;
                    continue;
                }
                int moved = insertIntoPlayerInventory(inv, extracted, targetSlot);
                int leftoverCount = extracted.getCount() - moved;
                if (leftoverCount > 0) {
                    // Lossless recovery: re-insert leftover into srcIdx first, then any accepting slot,
                    // and finally drop at companion's feet so extracted items can never vanish.
                    ContainerTransferContract.OverflowResult overflow = ContainerTransferContract.recoverOverflow(
                            leftoverCount,
                            srcIdx,
                            bundle.totalSlots(),
                            (slotIdx, amt) -> {
                                ItemStack chunk = extracted.copyWithCount(amt);
                                if (slotIdx != srcIdx && !bundle.isItemValid(slotIdx, chunk)) {
                                    return 0;
                                }
                                ItemStack rem = bundle.insertItem(slotIdx, chunk, false);
                                return amt - rem.getCount();
                            }
                    );
                    if (overflow.droppedCount() > 0) {
                        companion.drop(extracted.copyWithCount(overflow.droppedCount()), false);
                        droppedOverflowCount += overflow.droppedCount();
                    }
                    sawInventoryFull = true;
                }
                remaining -= moved;
                transferred += moved;
                movedItemId = currentId;
                details.add(Map.of("source_slot", srcIdx, "count", moved));
            }

            if (transferred > 0) {
                String partialReason = ContainerTransferContract.resolveWithdrawPartialReason(sawInventoryFull);
                stats = TransferStats.ok(movedItemId, transferred, effectiveRequested, partialReason, droppedOverflowCount, details);
            } else {
                String errCode = ContainerTransferContract.resolveWithdrawZeroErrorCode(
                        sawInventoryFull, sawBlockedPickup, sawExtractableItem
                );
                String errMsg = ContainerTransferContract.ERROR_INVENTORY_FULL.equals(errCode)
                        ? "Companion inventory is full; could not withdraw items via IItemHandler"
                        : "Container blocked extraction via IItemHandler";
                stats = TransferStats.error(errCode, errMsg, effectiveRequested, droppedOverflowCount);
            }
        } else if ("deposit".equals(direction) || "install_upgrade".equals(direction)) {
            boolean upgradeOnly = "install_upgrade".equals(direction);
            if (upgradeOnly && targetSlot == null) {
                return transferErrorMap(ContainerTransferContract.ERROR_NO_COMPATIBLE_UPGRADE_SLOT,
                        "Container has no openable AbstractContainerMenu; specify target_slot explicitly for install_upgrade",
                        errReqCount);
            }
            if (targetSlot != null && (targetSlot < 0 || targetSlot >= bundle.totalSlots())) {
                return transferErrorMap("invalid_target_slot",
                        "target_slot out of range (0.." + (bundle.totalSlots() - 1) + ")", errReqCount);
            }
            List<Integer> srcSlots = new ArrayList<>();
            if (sourceSlot != null) {
                if (sourceSlot < 0 || sourceSlot >= inv.items.size() || inv.items.get(sourceSlot).isEmpty()) {
                    return transferErrorMap("invalid_source_slot", "source_slot is invalid or empty", errReqCount);
                }
                srcSlots.add(sourceSlot);
            } else if (wantedItemId != null) {
                for (int i = 0; i < inv.items.size(); i++) {
                    ItemStack s = inv.items.get(i);
                    if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(wantedItemId)) {
                        srcSlots.add(i);
                    }
                }
                if (srcSlots.isEmpty()) {
                    return transferErrorMap("item_not_found", "Item " + wantedItemId + " not found in inventory", errReqCount);
                }
            } else {
                return transferErrorMap("missing_source", "Either item_id or source_slot is required", errReqCount);
            }

            int availableCount = 0;
            for (int idx : srcSlots) {
                availableCount += inv.items.get(idx).getCount();
            }
            int effectiveRequested = ContainerTransferContract.effectiveRequestedCount(explicitCount, requestedCount, availableCount);

            int remaining = requestedCount;
            int transferred = 0;
            boolean sawCompatibleSlot = false;
            boolean sawFullCompatibleSlot = false;
            boolean rareBlocked = false;
            boolean slotLimitHit = false;
            String movedItemId = wantedItemId;
            List<Map<String, Object>> details = new ArrayList<>();

            for (int srcIdx : srcSlots) {
                if (remaining <= 0) {
                    break;
                }
                ItemStack src = inv.items.get(srcIdx);
                if (src.isEmpty()) {
                    continue;
                }
                String srcId = BuiltInRegistries.ITEM.getKey(src.getItem()).toString();
                SafetyGuard.SafetyDecision rare = safetyGuard.evaluateRareItem(srcId, src.getRarity().name(), confirmationId);
                if (!rare.allowed()) {
                    if (transferred == 0) {
                        return transferErrorMap(rare.code(), rare.reason(), effectiveRequested);
                    }
                    rareBlocked = true;
                    break;
                }

                int start = targetSlot != null ? targetSlot : 0;
                int end = targetSlot != null ? targetSlot + 1 : bundle.totalSlots();
                for (int dstIdx = start; dstIdx < end && remaining > 0 && !src.isEmpty(); dstIdx++) {
                    int attempt = Math.min(remaining, src.getCount());
                    ItemStack candidate = src.copyWithCount(attempt);
                    if (!bundle.isItemValid(dstIdx, candidate)) {
                        continue;
                    }
                    sawCompatibleSlot = true;
                    ItemStack remainder = bundle.insertItem(dstIdx, candidate, false);
                    int moved = attempt - remainder.getCount();
                    if (moved > 0) {
                        src.shrink(moved);
                        if (src.isEmpty()) {
                            inv.items.set(srcIdx, ItemStack.EMPTY);
                        }
                        remaining -= moved;
                        transferred += moved;
                        movedItemId = srcId;
                        details.add(Map.of("source_slot", srcIdx, "target_slot", dstIdx, "count", moved));
                        if (moved < attempt) {
                            int slotLimit = bundle.getSlotLimit(dstIdx);
                            if (slotLimit < src.getMaxStackSize() && bundle.getStackInSlot(dstIdx).getCount() >= slotLimit) {
                                slotLimitHit = true;
                            } else {
                                sawFullCompatibleSlot = true;
                            }
                        }
                    } else {
                        sawFullCompatibleSlot = true;
                    }
                }
            }

            if (transferred > 0) {
                String partialReason = ContainerTransferContract.resolveDepositPartialReason(
                        rareBlocked, sawFullCompatibleSlot, slotLimitHit
                );
                stats = TransferStats.ok(movedItemId, transferred, effectiveRequested, partialReason, 0, details);
            } else {
                String errCode = ContainerTransferContract.resolveDepositZeroErrorCode(
                        sawCompatibleSlot, sawFullCompatibleSlot, upgradeOnly
                );
                String errMsg = ContainerTransferContract.ERROR_SLOT_INCOMPATIBLE.equals(errCode)
                        ? "No IItemHandler slot accepts this item"
                        : "Container has no remaining space via IItemHandler";
                stats = TransferStats.error(errCode, errMsg, effectiveRequested);
            }
        } else {
            return transferErrorMap("invalid_direction",
                    "Unknown direction '" + direction + "'. Use: deposit, withdraw, install_upgrade",
                    errReqCount);
        }

        if (stats.errorCode != null) {
            Map<String, Object> err = transferErrorMap(stats.errorCode, stats.errorMessage, stats.requestedCount);
            if (stats.droppedOverflowCount > 0) {
                err.put("dropped_overflow_count", stats.droppedOverflowCount);
            }
            return err;
        }

        List<ItemStack> updatedStacks = new ArrayList<>(bundle.totalSlots());
        for (int i = 0; i < bundle.totalSlots(); i++) {
            updatedStacks.add(bundle.getStackInSlot(i).copy());
        }
        BlockEntity be = level.getBlockEntity(canonical.primaryPos());
        BaseChestIndexer.indexFromStacks(level, canonical, resolveTitle(level, canonical.primaryPos(), be), updatedStacks, memoryStore);

        return buildTransferResponse(companion, level, canonical, direction, stats, "item_handler");
    }

    // --- Shared helpers ---

    private static Map<String, Object> buildTransferResponse(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            String direction,
            TransferStats stats,
            String via
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("direction", direction);
        body.put("dimension", level.dimension().location().toString());
        body.put("position", posMap(canonical.primaryPos()));
        body.put("secondary_pos", canonical.secondaryPos() != null ? posMap(canonical.secondaryPos()) : null);
        body.put("block_id", canonical.blockId());
        body.put("transferred_via", via);
        body.put("item_id", stats.itemId);
        ContainerTransferContract.applyOutcomeFields(
                body, stats.transferredCount, stats.requestedCount, stats.partialReason, stats.droppedOverflowCount
        );
        body.put("transferred_slots", stats.slotMoves);
        body.put("remaining_inventory", summarizeInventoryCompact(companion.getInventory()));
        return body;
    }

    private static Map<String, Object> summarizeInventoryCompact(Inventory inventory) {
        int total = inventory.items.size();
        int used = 0;
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < total; i++) {
            ItemStack s = inventory.items.get(i);
            if (s.isEmpty()) {
                continue;
            }
            used++;
            String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
            counts.merge(id, s.getCount(), Integer::sum);
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("used_slots", used);
        map.put("free_slots", total - used);
        map.put("total_slots", total);
        map.put("items", counts);
        return map;
    }

    private static SafetyGuard.SafetyDecision checkOutgoingRareLock(
            Inventory inv,
            @Nullable Integer sourceSlot,
            @Nullable String itemId,
            SafetyGuard safetyGuard,
            @Nullable String confirmationId
    ) {
        if (sourceSlot != null && sourceSlot >= 0 && sourceSlot < inv.items.size()) {
            ItemStack s = inv.items.get(sourceSlot);
            if (!s.isEmpty()) {
                String id = BuiltInRegistries.ITEM.getKey(s.getItem()).toString();
                return safetyGuard.evaluateRareItem(id, s.getRarity().name(), confirmationId);
            }
        }
        if (itemId != null && !itemId.isBlank()) {
            for (int i = 0; i < inv.items.size(); i++) {
                ItemStack s = inv.items.get(i);
                if (!s.isEmpty() && BuiltInRegistries.ITEM.getKey(s.getItem()).toString().equals(itemId)) {
                    return safetyGuard.evaluateRareItem(itemId, s.getRarity().name(), confirmationId);
                }
            }
            return safetyGuard.evaluateRareItem(itemId, null, confirmationId);
        }
        return SafetyGuard.SafetyDecision.allow("allowed", "No rare item detected");
    }

    private static int computePlayerInventorySpace(Inventory inv, ItemStack stack, @Nullable Integer targetSlot) {
        int space = 0;
        int start = targetSlot != null ? targetSlot : 0;
        int end = targetSlot != null ? targetSlot + 1 : inv.items.size();
        for (int i = start; i < end; i++) {
            ItemStack existing = inv.items.get(i);
            if (existing.isEmpty()) {
                space += stack.getMaxStackSize();
            } else if (ItemStack.isSameItemSameComponents(existing, stack)) {
                space += Math.max(0, existing.getMaxStackSize() - existing.getCount());
            }
        }
        return space;
    }

    private static int insertIntoPlayerInventory(Inventory inv, ItemStack incoming, @Nullable Integer targetSlot) {
        int initial = incoming.getCount();
        ItemStack remaining = incoming.copy();
        if (targetSlot != null) {
            ItemStack existing = inv.items.get(targetSlot);
            if (existing.isEmpty()) {
                int move = Math.min(remaining.getCount(), remaining.getMaxStackSize());
                inv.items.set(targetSlot, remaining.copyWithCount(move));
                remaining.shrink(move);
            } else if (ItemStack.isSameItemSameComponents(existing, remaining)) {
                int move = Math.min(remaining.getCount(), Math.max(0, existing.getMaxStackSize() - existing.getCount()));
                existing.grow(move);
                remaining.shrink(move);
            }
            return initial - remaining.getCount();
        }
        // Merge into existing matching stacks first, then empty slots (avoiding dropping items)
        for (int i = 0; i < inv.items.size() && !remaining.isEmpty(); i++) {
            ItemStack existing = inv.items.get(i);
            if (!existing.isEmpty() && ItemStack.isSameItemSameComponents(existing, remaining)) {
                int move = Math.min(remaining.getCount(), Math.max(0, existing.getMaxStackSize() - existing.getCount()));
                if (move > 0) {
                    existing.grow(move);
                    remaining.shrink(move);
                }
            }
        }
        for (int i = 0; i < inv.items.size() && !remaining.isEmpty(); i++) {
            if (inv.items.get(i).isEmpty()) {
                int move = Math.min(remaining.getCount(), remaining.getMaxStackSize());
                inv.items.set(i, remaining.copyWithCount(move));
                remaining.shrink(move);
            }
        }
        return initial - remaining.getCount();
    }

    @Nullable
    private static MenuProvider resolveMenuProvider(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        if (isLikelyPlayerContextContainer(state, be, blockId)) {
            return null;
        }
        MenuProvider provider = state.getMenuProvider(level, pos);
        if (provider != null) {
            return provider;
        }
        return be instanceof MenuProvider mp ? mp : null;
    }

    /**
     * Returns the companion's currently open {@link CraftingMenu} when it belongs to the block at
     * {@code targetPos} and is still valid, so manual crafting keeps its 3x3 grid between calls.
     */
    @Nullable
    private static CraftingMenu openCraftingMenuAt(SyntheticPlayer companion, BlockPos targetPos) {
        if (!(companion.containerMenu instanceof CraftingMenu menu)) {
            return null;
        }
        if (!menu.stillValid(companion)) {
            return null;
        }
        Optional<BlockPos> menuPos = craftingMenuPos(menu);
        return menuPos.isPresent() && menuPos.get().equals(targetPos) ? menu : null;
    }

    private static Optional<BlockPos> craftingMenuPos(CraftingMenu menu) {
        try {
            Field accessField = CraftingMenu.class.getDeclaredField("access");
            accessField.setAccessible(true);
            Object access = accessField.get(menu);
            if (access instanceof ContainerLevelAccess levelAccess) {
                return levelAccess.evaluate((level, pos) -> pos.immutable());
            }
        } catch (Throwable ignored) {
            // Treat an unreadable menu as unrelated so the caller opens a fresh menu.
        }
        return Optional.empty();
    }

    /**
     * Attempts to open a container menu by invoking {@link BlockState#useWithoutItem} (and, if no
     * menu opened, {@link BlockState#useItemOn} with {@link ItemStack#EMPTY}) on blocks that open
     * their authentic menu through block interaction (e.g., Mekanism machines, AE2 Inscriber,
     * Lootr instanced containers, or vanilla Ender Chests). Guards against known non-container
     * interactive block entities with unwanted side effects.
     */
    static boolean tryOpenMenuViaBlockInteraction(
            SyntheticPlayer companion,
            ServerLevel level,
            BlockPos pos,
            Direction face,
            Vec3 hitPos
    ) {
        BlockState state = level.getBlockState(pos);
        BlockEntity be = level.getBlockEntity(pos);
        if (!canTryBlockInteractionMenu(state, be)) {
            return false;
        }
        if (companion.containerMenu != companion.inventoryMenu) {
            companion.closeContainer();
        }
        BlockHitResult hit = new BlockHitResult(hitPos, face, pos, false);
        boolean prevSneak = companion.isShiftKeyDown();
        companion.setShiftKeyDown(false);
        try {
            state.useWithoutItem(level, companion, hit);
            if (companion.containerMenu == companion.inventoryMenu) {
                state.useItemOn(ItemStack.EMPTY, level, companion, InteractionHand.MAIN_HAND, hit);
            }
        } catch (Throwable ignored) {
            return false;
        } finally {
            companion.setShiftKeyDown(prevSneak);
        }
        return companion.containerMenu != companion.inventoryMenu;
    }

    @Nullable
    private static String resolveSlotSemanticId(AbstractContainerMenu menu, Slot slot) {
        if (!menu.getClass().getName().startsWith("appeng.")) {
            return null;
        }
        try {
            Object semantic = menu.getClass().getMethod("getSlotSemantic", Slot.class).invoke(menu, slot);
            if (semantic == null) {
                return null;
            }
            Object id = semantic.getClass().getMethod("id").invoke(semantic);
            return id instanceof String s && !s.isBlank() ? s : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private static List<String> resolveInnerSlotClassHierarchy(Slot slot) {
        if (!slot.getClass().getName().startsWith("mekanism.")) {
            return null;
        }
        try {
            Object inner = slot.getClass().getMethod("getInventorySlot").invoke(slot);
            if (inner == null) {
                return null;
            }
            List<String> hierarchy = SlotClassifier.classHierarchyNames(inner.getClass());
            return hierarchy.isEmpty() ? null : hierarchy;
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    static Map<String, Object> checkMekanismSecurityDenied(
            SyntheticPlayer companion,
            ServerLevel level,
            BlockPos pos,
            @Nullable BlockEntity be
    ) {
        if (be == null || !be.getClass().getName().startsWith("mekanism.")) {
            return null;
        }
        try {
            Class<?> secUtilsClass = Class.forName("mekanism.api.security.IBlockSecurityUtils");
            Object instance = secUtilsClass.getField("INSTANCE").get(null);
            Object canAccess = secUtilsClass.getMethod(
                    "canAccess",
                    net.minecraft.world.entity.player.Player.class,
                    net.minecraft.world.level.Level.class,
                    BlockPos.class,
                    BlockEntity.class
            ).invoke(instance, companion, level, pos, be);
            if (Boolean.FALSE.equals(canAccess)) {
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("accessible", false);
                try {
                    Object mode = secUtilsClass.getMethod(
                            "getSecurityMode",
                            net.minecraft.world.level.Level.class,
                            BlockPos.class,
                            BlockEntity.class
                    ).invoke(instance, level, pos, be);
                    if (mode != null) {
                        info.put("mode", mode.toString().toLowerCase(Locale.ROOT));
                    }
                } catch (Throwable ignored) {
                    info.put("mode", "private");
                }
                try {
                    Object ownerUuid = secUtilsClass.getMethod(
                            "getOwnerUUID",
                            net.minecraft.world.level.Level.class,
                            BlockPos.class,
                            BlockEntity.class
                    ).invoke(instance, level, pos, be);
                    if (ownerUuid != null) {
                        info.put("owner_uuid", ownerUuid.toString());
                    }
                } catch (Throwable ignored) {
                    // Optional owner UUID
                }
                return info;
            }
        } catch (Throwable ignored) {
            // Mekanism not present or security API unavailable
        }
        return null;
    }

    /**
     * Resolves the best accessible exposed face and standing spot for a container using
     * {@code m20}'s {@link PathGrid} geometry classifier.
     */
    public static ContainerAccessResolver.AccessTarget resolveAccessTarget(
            SyntheticPlayer companion,
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            SafetyGuard safetyGuard,
            @Nullable String side,
            @Nullable String confirmationId
    ) {
        PathGrid grid = LocomotionController.createPathGrid(level, safetyGuard, confirmationId);
        ContainerAccessResolver.Face preferredFace = ContainerAccessResolver.Face.fromName(side);
        ContainerAccessResolver.Face blockFacing = resolveBlockFacing(level.getBlockState(canonical.primaryPos()));
        Vec3 eyeVec = companion.getEyePosition();
        ContainerAccessResolver.Point3 eye = new ContainerAccessResolver.Point3(eyeVec.x, eyeVec.y, eyeVec.z);
        ContainerAccessResolver.Point3 feet = new ContainerAccessResolver.Point3(companion.getX(), companion.getY(), companion.getZ());
        PathGrid.NodePos primaryNode = toNodePos(canonical.primaryPos());
        PathGrid.NodePos secondaryNode = canonical.secondaryPos() != null ? toNodePos(canonical.secondaryPos()) : null;

        ContainerAccessResolver.AccessTarget direct = ContainerAccessResolver.findDirectAccessFromEye(
                grid, primaryNode, secondaryNode, eye, preferredFace, blockFacing, SURVIVAL_REACH
        );
        if (direct != null) {
            return direct;
        }
        return ContainerAccessResolver.resolve(grid, primaryNode, secondaryNode, eye, feet, preferredFace, blockFacing, SURVIVAL_REACH);
    }

    @Nullable
    public static ContainerAccessResolver.Face resolveBlockFacing(BlockState state) {
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            Direction d = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
            return ContainerAccessResolver.Face.fromName(d.getName());
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            Direction d = state.getValue(BlockStateProperties.FACING);
            return ContainerAccessResolver.Face.fromName(d.getName());
        }
        return null;
    }

    private static Direction toDirection(ContainerAccessResolver.Face face) {
        Direction d = Direction.byName(face.wireName());
        return d != null ? d : Direction.NORTH;
    }

    private static Vec3 toVec3(ContainerAccessResolver.Point3 point) {
        return new Vec3(point.x(), point.y(), point.z());
    }

    private static PathGrid.NodePos toNodePos(BlockPos pos) {
        return new PathGrid.NodePos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static BlockPos toBlockPos(PathGrid.NodePos pos) {
        return new BlockPos(pos.x(), pos.y(), pos.z());
    }

    private static Map<String, Object> nodePosMap(PathGrid.NodePos pos) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", pos.x());
        map.put("y", pos.y());
        map.put("z", pos.z());
        return map;
    }

    static boolean canTryBlockInteractionMenu(BlockState state, @Nullable BlockEntity be) {
        if (be == null) {
            return false;
        }
        Block block = state.getBlock();
        return !(block instanceof BedBlock)
                && !(block instanceof SignBlock)
                && !(block instanceof ComparatorBlock)
                && !(block instanceof DaylightDetectorBlock)
                && !(block instanceof JukeboxBlock)
                && !(block instanceof BellBlock)
                && !(block instanceof DecoratedPotBlock)
                && !(block instanceof CampfireBlock)
                && !(block instanceof LecternBlock)
                && !(block instanceof ChiseledBookShelfBlock)
                && !(block instanceof BrushableBlock)
                && !(block instanceof SculkSensorBlock)
                && !(block instanceof SculkCatalystBlock)
                && !(block instanceof TrialSpawnerBlock)
                && !(block instanceof VaultBlock)
                && !(block instanceof AbstractBannerBlock)
                && !(block instanceof AbstractSkullBlock)
                && !(block instanceof EndGatewayBlock)
                && !(block instanceof CommandBlock)
                && !(block instanceof StructureBlock)
                && !(block instanceof JigsawBlock);
    }

    static boolean isLikelyPlayerContextContainer(@Nullable BlockState state, @Nullable BlockEntity be, @Nullable String blockId) {
        if (state != null && state.getBlock() instanceof EnderChestBlock) {
            return true;
        }
        if (PlayerContextContainerClassifier.isPlayerContextBlockId(blockId)) {
            return true;
        }
        return be != null && PlayerContextContainerClassifier.isLootrClassHierarchy(be.getClass());
    }

    @Nullable
    private static HandlerBundle resolveItemHandlers(
            ServerLevel level,
            BaseChestIndexer.CanonicalContainer canonical,
            @Nullable Direction side
    ) {
        IItemHandler primary = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.primaryPos(), side);
        if (primary == null && side != null) {
            primary = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.primaryPos(), null);
        }
        if (primary == null) {
            return null;
        }
        IItemHandler secondary = null;
        if (canonical.secondaryPos() != null && primary.getSlots() < 54 && level.isLoaded(canonical.secondaryPos())) {
            IItemHandler candidate = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.secondaryPos(), side);
            if (candidate == null && side != null) {
                candidate = level.getCapability(Capabilities.ItemHandler.BLOCK, canonical.secondaryPos(), null);
            }
            if (candidate != null && candidate != primary && candidate.getSlots() < 54) {
                secondary = candidate;
            }
        }
        return new HandlerBundle(primary, secondary);
    }

    private static ProbeResolution resolveProbeStack(
            SyntheticPlayer companion,
            @Nullable String probeItem,
            @Nullable Integer probeInventorySlot
    ) {
        if (probeInventorySlot != null) {
            Inventory inv = companion.getInventory();
            if (probeInventorySlot < 0 || probeInventorySlot >= inv.items.size()) {
                return ProbeResolution.error("invalid_probe_slot", "probe_inventory_slot must be between 0 and 35");
            }
            ItemStack s = inv.items.get(probeInventorySlot);
            if (s.isEmpty()) {
                return ProbeResolution.error("probe_slot_empty", "Inventory slot " + probeInventorySlot + " is empty");
            }
            return ProbeResolution.ok(s.copyWithCount(1));
        }
        if (probeItem != null && !probeItem.isBlank()) {
            String normalized = normalizeOptionalItemId(probeItem);
            ResourceLocation loc = ResourceLocation.tryParse(normalized);
            if (loc == null) {
                return ProbeResolution.error("invalid_probe_item", "Invalid item resource location: " + probeItem);
            }
            Optional<Item> opt = BuiltInRegistries.ITEM.getOptional(loc);
            if (opt.isEmpty() || loc.toString().equals("minecraft:air")) {
                return ProbeResolution.error("unknown_item", "Unknown item ID: " + normalized);
            }
            return ProbeResolution.ok(new ItemStack(opt.get(), 1));
        }
        return ProbeResolution.ok(null);
    }

    private static boolean safeMayPlace(Slot slot, ItemStack stack) {
        try {
            return slot.mayPlace(stack);
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean safeMayPickup(Slot slot, SyntheticPlayer companion) {
        try {
            return slot.mayPickup(companion);
        } catch (Throwable t) {
            return true;
        }
    }

    private static String resolveTitle(ServerLevel level, BlockPos pos, @Nullable BlockEntity be) {
        if (be instanceof net.minecraft.world.Nameable nameable) {
            return nameable.getDisplayName().getString();
        }
        return level.getBlockState(pos).getBlock().getName().getString();
    }

    @Nullable
    private static ServerLevel resolveLevel(@Nullable MinecraftServer server, String dimension) {
        if (server == null) {
            return null;
        }
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().toString().equals(dimension)) {
                return level;
            }
        }
        return null;
    }

    private static String normalizeDimension(@Nullable String requested, String fallback) {
        if (requested == null || requested.isBlank()) {
            return fallback;
        }
        String trimmed = requested.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    @Nullable
    private static String normalizeOptionalItemId(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "minecraft:" + trimmed;
    }

    @Nullable
    private static Direction parseSide(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return Direction.byName(raw.trim().toLowerCase(Locale.ROOT));
    }

    @Nullable
    private static Map<String, Object> stackSummaryOrNull(ItemStack stack, net.minecraft.core.RegistryAccess registryAccess) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        map.put("count", stack.getCount());
        map.put("display_name", stack.getHoverName().getString());
        Map<String, Object> components = ItemComponentSupport.nonDefaultComponents(stack, registryAccess);
        if (components != null && !components.isEmpty()) {
            map.put("components", components);
        }
        return map;
    }

    private static Map<String, Object> posMap(BlockPos pos) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("x", pos.getX());
        map.put("y", pos.getY());
        map.put("z", pos.getZ());
        return map;
    }

    private static Map<String, Object> errorMap(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("code", code);
        map.put("message", message);
        ErrorHintPolicy.attachHint(map, code);
        return map;
    }

    private static Map<String, Object> transferErrorMap(String code, String message, int requestedCount) {
        return ContainerTransferContract.errorResponse(code, message, requestedCount);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record ProbeResolution(boolean ok, @Nullable ItemStack stack, @Nullable String errorCode, @Nullable String errorMessage) {
        static ProbeResolution ok(@Nullable ItemStack stack) {
            return new ProbeResolution(true, stack, null, null);
        }

        static ProbeResolution error(String code, String message) {
            return new ProbeResolution(false, null, code, message);
        }
    }

    private record TransferStats(
            @Nullable String errorCode,
            @Nullable String errorMessage,
            @Nullable String itemId,
            int transferredCount,
            int requestedCount,
            @Nullable String partialReason,
            int droppedOverflowCount,
            List<Map<String, Object>> slotMoves
    ) {
        static TransferStats ok(
                String itemId,
                int transferredCount,
                int requestedCount,
                @Nullable String partialReason,
                int droppedOverflowCount,
                List<Map<String, Object>> moves
        ) {
            return new TransferStats(null, null, itemId, transferredCount, requestedCount, partialReason, droppedOverflowCount, moves);
        }

        static TransferStats error(String code, String message, int requestedCount) {
            return new TransferStats(code, message, null, 0, requestedCount, null, 0, List.of());
        }

        static TransferStats error(String code, String message, int requestedCount, int droppedOverflowCount) {
            return new TransferStats(code, message, null, 0, requestedCount, null, droppedOverflowCount, List.of());
        }
    }

    private record HandlerBundle(IItemHandler primary, @Nullable IItemHandler secondary) {
        int totalSlots() {
            return primary.getSlots() + (secondary != null ? secondary.getSlots() : 0);
        }

        ItemStack getStackInSlot(int index) {
            int pSlots = primary.getSlots();
            return index < pSlots ? primary.getStackInSlot(index) : secondary.getStackInSlot(index - pSlots);
        }

        int getSlotLimit(int index) {
            int pSlots = primary.getSlots();
            return index < pSlots ? primary.getSlotLimit(index) : secondary.getSlotLimit(index - pSlots);
        }

        boolean isItemValid(int index, ItemStack stack) {
            int pSlots = primary.getSlots();
            return index < pSlots ? primary.isItemValid(index, stack) : secondary.isItemValid(index - pSlots, stack);
        }

        ItemStack insertItem(int index, ItemStack stack, boolean simulate) {
            int pSlots = primary.getSlots();
            return index < pSlots
                    ? primary.insertItem(index, stack, simulate)
                    : secondary.insertItem(index - pSlots, stack, simulate);
        }

        ItemStack extractItem(int index, int amount, boolean simulate) {
            int pSlots = primary.getSlots();
            return index < pSlots
                    ? primary.extractItem(index, amount, simulate)
                    : secondary.extractItem(index - pSlots, amount, simulate);
        }
    }
}

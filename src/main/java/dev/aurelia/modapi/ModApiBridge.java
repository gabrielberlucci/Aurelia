package dev.aurelia.modapi;

import dev.aurelia.bridge.BridgeState;
import dev.aurelia.bridge.ErrorHintPolicy;
import dev.aurelia.bridge.EventQueue;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.safety.SafetyGuard;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;

/**
 * Server-side bridge connecting {@link ModApiPolicy} and {@link ModApiApprovalStore} to live
 * Minecraft 1.21.1 {@link BlockEntity} and {@link AbstractContainerMenu} instances.
 */
public final class ModApiBridge {

    public static final double MAX_INSPECT_DISTANCE = 64.0;
    public static final double MAX_MUTATE_DISTANCE = 4.5;

    private static final ModApiPolicy.ValueConverter MINECRAFT_VALUE_CONVERTER = new ModApiPolicy.ValueConverter() {
        @Override
        public Object toDirection(Object raw) {
            if (raw == null) {
                return null;
            }
            return Direction.byName(String.valueOf(raw).trim().toLowerCase(Locale.ROOT));
        }

        @Override
        public Object toResourceLocation(Object raw) {
            if (raw == null) {
                return null;
            }
            return ResourceLocation.tryParse(String.valueOf(raw).trim());
        }

        @Override
        public Object toBlockPos(Object raw) {
            if (!(raw instanceof Map<?, ?> map)) {
                return null;
            }
            Object xObj = map.get("x");
            Object yObj = map.get("y");
            Object zObj = map.get("z");
            if (xObj instanceof Number x && yObj instanceof Number y && zObj instanceof Number z) {
                return new BlockPos(x.intValue(), y.intValue(), z.intValue());
            }
            return null;
        }
    };

    private final MinecraftServer server;
    private final ModApiApprovalStore approvalStore;
    private final SafetyGuard safetyGuard;
    private final EventQueue eventQueue;
    private final BooleanSupplier enabledSupplier;
    private final BooleanSupplier requireApprovalSupplier;
    private final BooleanSupplier allowReadOnlyGettersSupplier;
    private final BooleanSupplier blockSuspectedCheatMethodsSupplier;
    private final IntSupplier maxDiscoverMethodsSupplier;

    public ModApiBridge(
            MinecraftServer server,
            ModApiApprovalStore approvalStore,
            SafetyGuard safetyGuard,
            EventQueue eventQueue,
            BooleanSupplier enabledSupplier,
            BooleanSupplier requireApprovalSupplier,
            BooleanSupplier allowReadOnlyGettersSupplier,
            BooleanSupplier blockSuspectedCheatMethodsSupplier,
            IntSupplier maxDiscoverMethodsSupplier
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.approvalStore = Objects.requireNonNull(approvalStore, "approvalStore");
        this.safetyGuard = Objects.requireNonNull(safetyGuard, "safetyGuard");
        this.eventQueue = eventQueue;
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.requireApprovalSupplier = Objects.requireNonNull(requireApprovalSupplier, "requireApprovalSupplier");
        this.allowReadOnlyGettersSupplier = Objects.requireNonNull(allowReadOnlyGettersSupplier, "allowReadOnlyGettersSupplier");
        this.blockSuspectedCheatMethodsSupplier = Objects.requireNonNull(blockSuspectedCheatMethodsSupplier, "blockSuspectedCheatMethodsSupplier");
        this.maxDiscoverMethodsSupplier = Objects.requireNonNull(maxDiscoverMethodsSupplier, "maxDiscoverMethodsSupplier");
    }

    public ModApiApprovalStore approvalStore() {
        return approvalStore;
    }

    public Map<String, Object> listApprovals() {
        return approvalStore.snapshotPublicMap();
    }

    /**
     * Discovers eligible public mod methods on a loaded {@link BlockEntity} (hop 0 + 1-hop
     * {@code Optional}-unwrapping getters) and optionally on its {@link AbstractContainerMenu}.
     */
    public Map<String, Object> inspectBlockApi(
            SyntheticPlayer companion,
            BridgeState.BlockApiInspectRequest request
    ) {
        if (!enabledSupplier.getAsBoolean()) {
            return errorResponse("mod_api_disabled", "Dynamic Mod API Bridge is disabled by [mod_api].enabled = false");
        }
        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = normalizeDimension(request.dimension(), companionDim);
        ServerLevel level = resolveLevel(targetDim);
        if (level == null) {
            return errorResponse("unknown_dimension", "Dimension '" + targetDim + "' is not loaded");
        }
        if (!targetDim.equals(companionDim)) {
            return errorResponse("out_of_range", "Companion is in " + companionDim + " but target block is in " + targetDim);
        }

        BlockPos pos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(pos)) {
            return errorResponse("chunk_not_loaded", "Block at (" + pos.toShortString() + ") in " + targetDim + " is not loaded");
        }

        double distance = companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
        if (distance > MAX_INSPECT_DISTANCE) {
            Map<String, Object> err = errorResponse(
                    "out_of_range",
                    "Block is " + round2(distance) + " blocks away (max inspect radius is " + MAX_INSPECT_DISTANCE + ")"
            );
            err.put("distance", round2(distance));
            return err;
        }

        BlockState state = level.getBlockState(pos);
        ResourceLocation blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String blockId = blockKey.toString();
        String modId = blockKey.getNamespace();
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return errorResponse("no_block_entity", "Block " + blockId + " has no BlockEntity");
        }

        int maxMethods = Math.clamp(
                maxDiscoverMethodsSupplier.getAsInt(),
                ModApiPolicy.MIN_DISCOVER_METHODS,
                ModApiPolicy.MAX_DISCOVER_METHODS
        );

        List<ModApiPolicy.DiscoveredMethod> discovered = ModApiPolicy.discoverOnObject(modId, be, maxMethods);
        List<Map<String, Object>> methodMaps = new ArrayList<>(discovered.size());
        for (ModApiPolicy.DiscoveredMethod dm : discovered) {
            boolean approved = approvalStore.isPermanentlyApproved(dm.signature());
            Map<String, Object> entry = dm.toMap(approved);
            entry.put("target", "block_entity");
            methodMaps.add(entry);
        }

        boolean menuInspected = false;
        String menuSkippedReason = null;
        if (request.includeMenu()) {
            if (distance > MAX_MUTATE_DISTANCE) {
                menuSkippedReason = "out_of_reach";
            } else {
                MenuProvider provider = resolveMenuProvider(level, pos, state, be);
                if (provider == null) {
                    menuSkippedReason = "no_menu_provider";
                } else {
                    AbstractContainerMenu menu = null;
                    AbstractContainerMenu previousMenu = companion.containerMenu;
                    try {
                        menu = provider.createMenu(0, companion.getInventory(), companion);
                        if (menu != null) {
                            menuInspected = true;
                            int remaining = Math.max(0, maxMethods - methodMaps.size());
                            if (remaining > 0) {
                                List<ModApiPolicy.DiscoveredMethod> menuMethods = ModApiPolicy.discoverOnObject(modId, menu, remaining);
                                for (ModApiPolicy.DiscoveredMethod dm : menuMethods) {
                                    boolean approved = approvalStore.isPermanentlyApproved(dm.signature());
                                    Map<String, Object> entry = dm.toMap(approved);
                                    entry.put("target", "menu");
                                    methodMaps.add(entry);
                                }
                            }
                        } else {
                            menuSkippedReason = "menu_creation_returned_null";
                        }
                    } catch (Throwable t) {
                        menuSkippedReason = "menu_error:" + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                    } finally {
                        if (menu != null) {
                            try {
                                menu.removed(companion);
                            } catch (Throwable ignored) {
                            }
                        }
                        companion.containerMenu = previousMenu != null ? previousMenu : companion.inventoryMenu;
                    }
                }
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("dimension", targetDim);
        body.put("pos", posMap(pos));
        body.put("distance", round2(distance));
        body.put("block_id", blockId);
        body.put("mod_id", modId);
        body.put("block_entity_class", be.getClass().getName());
        body.put("method_count", methodMaps.size());
        body.put("methods", methodMaps);
        if (request.includeMenu()) {
            body.put("menu_inspected", menuInspected);
            if (menuSkippedReason != null) {
                body.put("menu_skipped_reason", menuSkippedReason);
            }
        }
        return body;
    }

    /**
     * Invokes a policy-checked, approved method on a loaded modded {@link BlockEntity}
     * (or its {@link AbstractContainerMenu} when {@code target == "menu"}).
     */
    public Map<String, Object> invokeBlockApi(
            SyntheticPlayer companion,
            BridgeState.BlockApiInvokeRequest request
    ) {
        if (!enabledSupplier.getAsBoolean()) {
            return errorResponse("mod_api_disabled", "Dynamic Mod API Bridge is disabled by [mod_api].enabled = false");
        }
        if (!companion.isAlive()) {
            return errorResponse("companion_dead", "Companion is dead and cannot invoke mod APIs");
        }
        String companionDim = companion.serverLevel().dimension().location().toString();
        String targetDim = normalizeDimension(request.dimension(), companionDim);
        ServerLevel level = resolveLevel(targetDim);
        if (level == null) {
            return errorResponse("unknown_dimension", "Dimension '" + targetDim + "' is not loaded");
        }
        if (!targetDim.equals(companionDim)) {
            return errorResponse("out_of_range", "Companion is in " + companionDim + " but target block is in " + targetDim);
        }

        BlockPos pos = new BlockPos(request.pos().x(), request.pos().y(), request.pos().z());
        if (!level.isLoaded(pos)) {
            return errorResponse("chunk_not_loaded", "Block at (" + pos.toShortString() + ") in " + targetDim + " is not loaded");
        }

        double distance = companion.getEyePosition().distanceTo(Vec3.atCenterOf(pos));
        BlockState state = level.getBlockState(pos);
        ResourceLocation blockKey = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String blockId = blockKey.toString();
        String modId = blockKey.getNamespace();
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return errorResponse("no_block_entity", "Block " + blockId + " has no BlockEntity");
        }

        String hopPath = request.hopPath() == null ? "" : request.hopPath().trim();
        String methodName = request.method() == null ? "" : request.method().trim();
        if (methodName.isEmpty()) {
            return errorResponse("invalid_method", "method must not be blank");
        }
        if (hopPath.isEmpty() && methodName.contains(".")) {
            int dot = methodName.indexOf('.');
            hopPath = methodName.substring(0, dot).trim();
            methodName = methodName.substring(dot + 1).trim();
        }
        if (methodName.isEmpty()) {
            return errorResponse("invalid_method", "method must not be blank");
        }

        String targetMode = request.target() == null || request.target().isBlank()
                ? "block_entity"
                : request.target().trim().toLowerCase(Locale.ROOT);
        if (!"block_entity".equals(targetMode) && !"menu".equals(targetMode)) {
            return errorResponse("invalid_target", "target must be 'block_entity' or 'menu'");
        }

        List<Object> rawArgs = request.args() == null ? List.of() : request.args();
        List<String> paramTypes = request.paramTypes() == null ? List.of() : request.paramTypes();

        if ("menu".equals(targetMode)) {
            if (distance > MAX_MUTATE_DISTANCE) {
                return errorResponse("out_of_range", "Menu target is " + round2(distance) + " blocks away (max reach " + MAX_MUTATE_DISTANCE + ")");
            }
            MenuProvider provider = resolveMenuProvider(level, pos, state, be);
            if (provider == null) {
                return errorResponse("no_menu_provider", "Block " + blockId + " does not expose a MenuProvider");
            }
            AbstractContainerMenu menu = null;
            AbstractContainerMenu previousMenu = companion.containerMenu;
            try {
                menu = provider.createMenu(0, companion.getInventory(), companion);
                if (menu == null) {
                    return errorResponse("menu_creation_failed", "MenuProvider returned null");
                }
                return executeOnTarget(
                        targetDim, pos, distance, state, level, be, blockId, modId,
                        menu, hopPath, methodName, paramTypes, rawArgs, targetMode, request
                );
            } catch (Throwable t) {
                return errorResponse("menu_error", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            } finally {
                if (menu != null) {
                    try {
                        menu.removed(companion);
                    } catch (Throwable ignored) {
                    }
                }
                companion.containerMenu = previousMenu != null ? previousMenu : companion.inventoryMenu;
            }
        }

        return executeOnTarget(
                targetDim, pos, distance, state, level, be, blockId, modId,
                be, hopPath, methodName, paramTypes, rawArgs, targetMode, request
        );
    }

    private Map<String, Object> executeOnTarget(
            String targetDim,
            BlockPos pos,
            double distance,
            BlockState state,
            ServerLevel level,
            BlockEntity blockEntity,
            String blockId,
            String modId,
            Object rootTarget,
            String hopPath,
            String methodName,
            List<String> paramTypes,
            List<Object> rawArgs,
            String targetMode,
            BridgeState.BlockApiInvokeRequest request
    ) {
        ModApiPolicy.ResolveResult resolved = ModApiPolicy.resolveMethod(
                modId, rootTarget, hopPath, methodName, paramTypes, rawArgs
        );
        if (!resolved.ok()) {
            return errorResponse(resolved.errorCode(), resolved.message());
        }
        ModApiPolicy.ResolvedInvocation inv = resolved.invocation();
        boolean readOnly = inv.readOnly();
        boolean cheatWarning = inv.cheatWarning();
        String sig = inv.signature();

        double maxReach = readOnly ? MAX_INSPECT_DISTANCE : MAX_MUTATE_DISTANCE;
        if (distance > maxReach) {
            Map<String, Object> err = errorResponse(
                    "out_of_range",
                    "Block is " + round2(distance) + " blocks away (max reach for "
                            + (readOnly ? "read-only getter" : "mutator") + " is " + maxReach + ")"
            );
            err.put("distance", round2(distance));
            return err;
        }

        if (!readOnly) {
            SafetyGuard.SafetyDecision guard = safetyGuard.evaluateBlock(
                    SafetyGuard.BlockOperation.INTERACT,
                    targetDim,
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    blockId,
                    true,
                    request.confirmationId()
            );
            if (!guard.allowed()) {
                return errorResponse(guard.code(), guard.reason());
            }
        }

        // Approval gate: /aurelia trust intentionally does NOT bypass unapproved mutators.
        boolean allowReadOnly = readOnly && allowReadOnlyGettersSupplier.getAsBoolean();
        if (!allowReadOnly) {
            if (!readOnly && cheatWarning && blockSuspectedCheatMethodsSupplier.getAsBoolean()) {
                Map<String, Object> blocked = errorResponse(
                        "cheat_method_blocked",
                        "Method '" + inv.displayName() + "' is blocked by [mod_api].blockSuspectedCheatMethods = true"
                );
                blocked.put("signature", sig);
                blocked.put("cheat_warning", true);
                return blocked;
            }
            boolean needsApproval = requireApprovalSupplier.getAsBoolean() || cheatWarning;
            if (needsApproval) {
                boolean approved = approvalStore.isPermanentlyApproved(sig)
                        || approvalStore.consumeOneShotGrant(request.approvalId(), sig);
                if (!approved) {
                    ModApiApprovalStore.PendingApprovalRecord pending = approvalStore.createPendingRequest(
                            sig, modId, blockId, inv.displayName(), rawArgs, cheatWarning
                    );
                    broadcastApprovalPrompt(pending);
                    publishApprovalRequested(pending);

                    Map<String, Object> resp = new LinkedHashMap<>();
                    resp.put("ok", false);
                    resp.put("error", "approval_required");
                    resp.put("requires_approval", true);
                    resp.put("approval_id", pending.id());
                    resp.put("signature", sig);
                    resp.put("method", inv.displayName());
                    resp.put("cheat_warning", cheatWarning);
                    resp.put("expires_at", pending.expiresAt().toString());
                    resp.put("message", "Waiting for player approval in chat (/aurelia modapi approve " + pending.id() + ")");
                    ErrorHintPolicy.attachHint(resp, "approval_required");
                    return resp;
                }
            }
        }

        ModApiPolicy.InvokeResult result = ModApiPolicy.invokeResolved(inv, rawArgs, MINECRAFT_VALUE_CONVERTER);
        if (!result.ok()) {
            Map<String, Object> err = errorResponse(result.errorCode(), result.message());
            err.put("signature", sig);
            return err;
        }

        boolean synced = false;
        if (!readOnly && "block_entity".equals(targetMode)) {
            blockEntity.setChanged();
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL);
            level.blockUpdated(pos, state.getBlock());
            synced = true;
        }

        publishInvoked(sig, modId, blockId, pos, readOnly, cheatWarning, synced);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("signature", sig);
        body.put("method", inv.displayName());
        body.put("read_only", readOnly);
        body.put("cheat_warning", cheatWarning);
        body.put("return_value", result.returnValue());
        body.put("synced", synced);
        return body;
    }

    private void broadcastApprovalPrompt(ModApiApprovalStore.PendingApprovalRecord pending) {
        MutableComponent msg = Component.literal("[Aurelia] ").withStyle(ChatFormatting.GOLD);
        if (pending.cheatWarning()) {
            msg.append(Component.literal("[CHEAT WARNING] ").withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        }
        msg.append(Component.literal("Mod API request ").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(pending.id()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD))
                .append(Component.literal(": ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(pending.method()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal("(" + String.join(", ", pending.argsPreview()) + ")").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(" on ").withStyle(ChatFormatting.GRAY))
                .append(Component.literal(pending.blockId()).withStyle(ChatFormatting.GREEN))
                .append(Component.literal("\n  "));

        msg.append(clickableButton(
                "[Approve Once]",
                "/aurelia modapi approve " + pending.id(),
                ChatFormatting.GREEN,
                "Allow this exact signature once (valid 5 min)"
        ));
        msg.append(Component.literal(" "));
        msg.append(clickableButton(
                "[Approve Always]",
                "/aurelia modapi approve-always " + pending.id(),
                ChatFormatting.AQUA,
                "Persist permanent approval in approved_mod_methods.json"
        ));
        msg.append(Component.literal(" "));
        msg.append(clickableButton(
                "[Deny]",
                "/aurelia modapi deny " + pending.id(),
                ChatFormatting.RED,
                "Deny this mod API request"
        ));

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!(player instanceof SyntheticPlayer)) {
                player.sendSystemMessage(msg);
            }
        }
    }

    private static MutableComponent clickableButton(String label, String command, ChatFormatting color, String hoverText) {
        return Component.literal(label).withStyle(style -> style
                .withColor(color)
                .withBold(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hoverText)))
        );
    }

    private void publishApprovalRequested(ModApiApprovalStore.PendingApprovalRecord pending) {
        if (eventQueue == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", pending.id());
        payload.put("signature", pending.signature());
        payload.put("mod_id", pending.modId());
        payload.put("block_id", pending.blockId());
        payload.put("method", pending.method());
        payload.put("args_preview", pending.argsPreview());
        payload.put("cheat_warning", pending.cheatWarning());
        payload.put("expires_at", pending.expiresAt().toString());
        eventQueue.publish("mod_api_approval_requested", payload);
    }

    public void publishApprovalResolved(
            String approvalId,
            String signature,
            String status,
            boolean approved,
            boolean permanent,
            String resolvedBy
    ) {
        if (eventQueue == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approval_id", approvalId);
        payload.put("signature", signature);
        payload.put("status", status);
        payload.put("approved", approved);
        payload.put("permanent", permanent);
        payload.put("resolved_by", resolvedBy == null ? "player" : resolvedBy);
        eventQueue.publish("mod_api_approval_resolved", payload);
    }

    private void publishInvoked(
            String signature,
            String modId,
            String blockId,
            BlockPos pos,
            boolean readOnly,
            boolean cheatWarning,
            boolean synced
    ) {
        if (eventQueue == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("signature", signature);
        payload.put("mod_id", modId);
        payload.put("block_id", blockId);
        payload.put("pos", posMap(pos));
        payload.put("read_only", readOnly);
        payload.put("cheat_warning", cheatWarning);
        payload.put("synced", synced);
        eventQueue.publish("mod_api_invoked", payload);
    }

    @Nullable
    private static MenuProvider resolveMenuProvider(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        if (be instanceof MenuProvider mp) {
            return mp;
        }
        try {
            return state.getMenuProvider(level, pos);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @Nullable
    private ServerLevel resolveLevel(String dimensionId) {
        ResourceLocation rl = ResourceLocation.tryParse(dimensionId);
        if (rl == null) {
            return null;
        }
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, rl);
        return server.getLevel(key);
    }

    private static String normalizeDimension(@Nullable String requested, String fallback) {
        if (requested == null || requested.isBlank()) {
            return fallback;
        }
        return requested.trim().toLowerCase(Locale.ROOT);
    }

    private static Map<String, Object> posMap(BlockPos pos) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("x", pos.getX());
        m.put("y", pos.getY());
        m.put("z", pos.getZ());
        return m;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static Map<String, Object> errorResponse(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ok", false);
        map.put("error", code);
        map.put("message", message == null ? code : message);
        ErrorHintPolicy.attachHint(map, code);
        return map;
    }
}

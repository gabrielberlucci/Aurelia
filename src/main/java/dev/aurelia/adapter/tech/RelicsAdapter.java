package dev.aurelia.adapter.tech;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.SkillTreeProvider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Optional Relics adapter loaded strictly when {@code ModList.get().isLoaded("relics")}.
 * Implements {@link SkillTreeProvider} (priority {@code 80}) to inspect equipped Relics,
 * summarize unspent XP/ability upgrades for {@code OpportunitySnapshotBuilder}, upgrade abilities,
 * and trigger active abilities server-side using isolated reflection.
 */
public final class RelicsAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, SkillTreeProvider {

    public static final String ADAPTER_ID = "relics";
    public static final String TARGET_MOD_ID = "relics";
    public static final int PRIORITY = 80;

    private static final String IRELIC_ITEM_CLASS = "it.hurts.sskirillss.relics.items.relics.base.IRelicItem";

    @Nullable
    private AdapterRegistry adapterRegistry;

    @Override
    public String id() {
        return ADAPTER_ID;
    }

    @Override
    public String modId() {
        return TARGET_MOD_ID;
    }

    @Override
    public List<String> capabilities() {
        return List.of("skill_tree_provider", "relic_abilities", "relic_upgrades", "relic_actives");
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        context.skillTreeRegistry().register(this);
    }

    @Override
    public List<SkillNode> listNodes(SyntheticPlayer player) {
        if (player == null) {
            return List.of();
        }
        List<SkillNode> nodes = new ArrayList<>();
        for (EquippedRelic relic : findEquippedRelics(player)) {
            collectAbilitiesReflectively(relic, nodes);
        }
        return List.copyOf(nodes);
    }

    @Override
    public UnspentPerkSummary summarizeUnspent(SyntheticPlayer player) {
        if (player == null) {
            return new UnspentPerkSummary(ADAPTER_ID, 0, 0, List.of());
        }
        int totalPoints = 0;
        List<SkillNode> allNodes = new ArrayList<>();
        for (EquippedRelic relic : findEquippedRelics(player)) {
            totalPoints += readAbilityPointsReflectively(relic.stack());
            collectAbilitiesReflectively(relic, allNodes);
        }
        List<SkillNode> ranked = TechAdapterSupport.rankUpgradeableAbilities(allNodes, totalPoints);
        List<Map<String, Object>> highlights = new ArrayList<>();
        int cap = Math.min(3, ranked.size());
        for (int i = 0; i < cap; i++) {
            highlights.add(ranked.get(i).toResponseMap());
        }
        return new UnspentPerkSummary(ADAPTER_ID, totalPoints, ranked.size(), highlights);
    }

    @Override
    public SkillActionResult upgradeNode(SyntheticPlayer player, String treeId, String nodeId, int levels) {
        if (player == null || nodeId == null || nodeId.isBlank()) {
            return SkillActionResult.failure("invalid_param", "node_id is required.", ADAPTER_ID, treeId, nodeId);
        }
        int requestedLevels = Math.max(1, levels);
        EquippedRelic match = findMatchingRelic(player, treeId);
        if (match == null) {
            return SkillActionResult.failure("relic_not_found",
                    "Equipped relic '" + treeId + "' was not found.", ADAPTER_ID, treeId, nodeId);
        }
        if (tryUpgradeAbilityReflectively(player, match.stack(), nodeId, requestedLevels)) {
            return SkillActionResult.success(ADAPTER_ID, match.itemId(), nodeId,
                    "Upgraded relic ability '" + nodeId + "' by " + requestedLevels + " level(s).",
                    Map.of("levels_added", requestedLevels));
        }
        return SkillActionResult.failure("upgrade_unavailable",
                "Could not upgrade ability '" + nodeId + "' on relic '" + match.itemId() + "' (insufficient points or API mismatch).",
                ADAPTER_ID, match.itemId(), nodeId);
    }

    @Override
    public SkillActionResult triggerActive(
            SyntheticPlayer player,
            String treeId,
            String nodeId,
            Map<String, Object> params
    ) {
        if (player == null || nodeId == null || nodeId.isBlank()) {
            return SkillActionResult.failure("invalid_param", "node_id is required.", ADAPTER_ID, treeId, nodeId);
        }
        EquippedRelic match = findMatchingRelic(player, treeId);
        if (match == null) {
            return SkillActionResult.failure("relic_not_found",
                    "Equipped relic '" + treeId + "' was not found.", ADAPTER_ID, treeId, nodeId);
        }
        if (tryTriggerActiveReflectively(player, match.stack(), nodeId)) {
            return SkillActionResult.success(ADAPTER_ID, match.itemId(), nodeId,
                    "Triggered active relic ability '" + nodeId + "'.",
                    Map.of("relic_id", match.itemId()));
        }
        return SkillActionResult.failure("ability_unavailable",
                "Active ability '" + nodeId + "' on relic '" + match.itemId() + "' is unavailable or on cooldown.",
                ADAPTER_ID, match.itemId(), nodeId);
    }

    @Override
    public AdapterRegistry.CallResult call(
            String action,
            Map<String, Object> params,
            @Nullable SyntheticPlayer companion,
            MinecraftServer server
    ) {
        if (companion == null) {
            return AdapterRegistry.CallResult.failure("companion_offline", "Companion must be online.", ADAPTER_ID, action);
        }
        String norm = action.trim().toLowerCase(Locale.ROOT);
        return switch (norm) {
            case "status" -> {
                UnspentPerkSummary summary = summarizeUnspent(companion);
                List<EquippedRelic> relics = findEquippedRelics(companion);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("equipped_relics", relics.size());
                data.put("available_points", summary.availablePoints());
                data.put("upgradeable_count", summary.upgradeableCount());
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read Relics status.", data);
            }
            case "list_relics" -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (EquippedRelic relic : findEquippedRelics(companion)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("item_id", relic.itemId());
                    row.put("slot", relic.slotLabel());
                    row.put("ability_points", readAbilityPointsReflectively(relic.stack()));
                    rows.add(row);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Found " + rows.size() + " equipped relic(s).",
                        Map.of("relics", rows));
            }
            case "list_abilities" -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (SkillNode node : listNodes(companion)) {
                    rows.add(node.toResponseMap());
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Listed " + rows.size() + " relic ability node(s).",
                        Map.of("abilities", rows));
            }
            case "upgrade_ability" -> {
                String treeId = TechAdapterSupport.stringParam(params, "tree_id");
                if (treeId == null) {
                    treeId = TechAdapterSupport.stringParam(params, "relic_id");
                }
                String abilityId = TechAdapterSupport.stringParam(params, "ability_id");
                int levels = TechAdapterSupport.intParam(params, "levels", 1);
                if (treeId == null || abilityId == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param",
                            "tree_id/relic_id and ability_id are required.", ADAPTER_ID, norm);
                }
                SkillActionResult res = upgradeNode(companion, treeId, abilityId, levels);
                yield new AdapterRegistry.CallResult(res.ok(), res.code(), ADAPTER_ID, norm, res.message(), res.details());
            }
            case "trigger_active" -> {
                String treeId = TechAdapterSupport.stringParam(params, "tree_id");
                if (treeId == null) {
                    treeId = TechAdapterSupport.stringParam(params, "relic_id");
                }
                String abilityId = TechAdapterSupport.stringParam(params, "ability_id");
                if (treeId == null || abilityId == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param",
                            "tree_id/relic_id and ability_id are required.", ADAPTER_ID, norm);
                }
                SkillActionResult res = triggerActive(companion, treeId, abilityId, params);
                yield new AdapterRegistry.CallResult(res.ok(), res.code(), ADAPTER_ID, norm, res.message(), res.details());
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    private List<EquippedRelic> findEquippedRelics(SyntheticPlayer player) {
        List<EquippedRelic> result = new ArrayList<>();
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (curio.stack() != null && isRelicStack(curio.stack())) {
                    String itemId = BuiltInRegistries.ITEM.getKey(curio.stack().getItem()).toString();
                    result.add(new EquippedRelic(itemId, "curios:" + curio.slotType() + ":" + curio.slotIndex(), curio.stack()));
                }
            }
        }
        ItemStack main = player.getMainHandItem();
        if (isRelicStack(main)) {
            result.add(new EquippedRelic(BuiltInRegistries.ITEM.getKey(main.getItem()).toString(), "mainhand", main));
        }
        ItemStack off = player.getOffhandItem();
        if (isRelicStack(off)) {
            result.add(new EquippedRelic(BuiltInRegistries.ITEM.getKey(off.getItem()).toString(), "offhand", off));
        }
        return result;
    }

    @Nullable
    private EquippedRelic findMatchingRelic(SyntheticPlayer player, @Nullable String treeId) {
        if (treeId == null || treeId.isBlank()) {
            return null;
        }
        String norm = treeId.trim().toLowerCase(Locale.ROOT);
        for (EquippedRelic relic : findEquippedRelics(player)) {
            if (relic.itemId().equalsIgnoreCase(norm) || relic.itemId().endsWith(":" + norm)) {
                return relic;
            }
        }
        return null;
    }

    private static boolean isRelicStack(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (id.startsWith("relics:")) {
            return true;
        }
        for (Class<?> c = stack.getItem().getClass(); c != null; c = c.getSuperclass()) {
            for (Class<?> iface : c.getInterfaces()) {
                if (iface.getName().equals(IRELIC_ITEM_CLASS)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int readAbilityPointsReflectively(ItemStack stack) {
        try {
            Method m = stack.getItem().getClass().getMethod("getRelicLevelingPoints", ItemStack.class);
            Object val = m.invoke(stack.getItem(), stack);
            return val instanceof Number n ? Math.max(0, n.intValue()) : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void collectAbilitiesReflectively(EquippedRelic relic, List<SkillNode> out) {
        try {
            Method getData = relic.stack().getItem().getClass().getMethod("getRelicData");
            Object data = getData.invoke(relic.stack().getItem());
            if (data == null) {
                return;
            }
            Method getAbilities = data.getClass().getMethod("getAbilities");
            Object abilities = getAbilities.invoke(data);
            if (abilities == null) {
                return;
            }
            Method getEntries = abilities.getClass().getMethod("getAbilities");
            Object mapObj = getEntries.invoke(abilities);
            if (mapObj instanceof Map<?, ?> map) {
                int points = readAbilityPointsReflectively(relic.stack());
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    String abilityId = String.valueOf(entry.getKey());
                    out.add(new SkillNode(
                            ADAPTER_ID,
                            relic.itemId(),
                            abilityId,
                            abilityId,
                            0,
                            5,
                            1,
                            points > 0,
                            false,
                            0.0,
                            Map.of("slot", relic.slotLabel())
                    ));
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean tryUpgradeAbilityReflectively(
            SyntheticPlayer player,
            ItemStack stack,
            String abilityId,
            int levels
    ) {
        try {
            Method m = stack.getItem().getClass().getMethod("addAbilityPoints", ItemStack.class, String.class, int.class);
            m.invoke(stack.getItem(), stack, abilityId, levels);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean tryTriggerActiveReflectively(
            SyntheticPlayer player,
            ItemStack stack,
            String abilityId
    ) {
        try {
            Method m = stack.getItem().getClass().getMethod("castActiveAbility", ItemStack.class,
                    net.minecraft.world.entity.player.Player.class, String.class);
            m.invoke(stack.getItem(), stack, player, abilityId);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private record EquippedRelic(String itemId, String slotLabel, ItemStack stack) {
    }
}

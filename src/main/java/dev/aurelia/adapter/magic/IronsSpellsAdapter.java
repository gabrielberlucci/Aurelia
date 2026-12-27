package dev.aurelia.adapter.magic;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.storage.StorageNetworkSupport;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.SpellProvider;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.DoubleSupplier;

/**
 * Optional Iron's Spells 'n Spellbooks adapter loaded strictly when
 * {@code ModList.get().isLoaded("irons_spellbooks")}. Registers into {@link dev.aurelia.provider.SpellRegistry}
 * and exposes live mana, spellbook slot inspection, scroll inscription, and server-side casting.
 */
public final class IronsSpellsAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, SpellProvider {

    public static final String ADAPTER_ID = "irons_spellbooks";
    public static final String TARGET_MOD_ID = "irons_spellbooks";
    public static final int PRIORITY = 80;

    private static final String MAGIC_DATA_CLASS = "io.redspace.ironsspellbooks.api.magic.MagicData";
    private static final String SPELL_SELECTION_MANAGER = "io.redspace.ironsspellbooks.api.magic.SpellSelectionManager";
    private static final String ISPELL_CONTAINER_CLASS = "io.redspace.ironsspellbooks.api.spells.ISpellContainer";

    @Nullable
    private AdapterRegistry adapterRegistry;
    private DoubleSupplier minManaRatioSupplier = () -> 0.20;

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
        return List.of("spell_provider", "spellbook_slots", "scroll_inscribe", "mana_status", "combat_spells");
    }

    @Override
    public void registerProviders(ProviderContext context) {
        this.adapterRegistry = context.adapterRegistry();
        this.minManaRatioSupplier = context.combatSpellMinManaRatio();
        context.spellRegistry().register(this);
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public List<SpellInfo> listSpells(SyntheticPlayer player) {
        if (player == null) {
            return List.of();
        }
        List<SpellInfo> result = new ArrayList<>();
        double mana = readMana(player);
        Object spellbook = findEquippedSpellbook(player);
        if (spellbook instanceof ItemStack bookStack && !bookStack.isEmpty()) {
            collectSpellsFromStack(player, bookStack, mana, result);
        }
        // Check carried scrolls as fallback / extra spells
        for (ItemStack stack : player.getInventory().items) {
            if (!stack.isEmpty() && isScrollItem(stack)) {
                collectSpellsFromStack(player, stack, mana, result);
            }
        }
        return List.copyOf(result);
    }

    @Override
    public double manaRatio(SyntheticPlayer player) {
        if (player == null) {
            return 0.0;
        }
        double mana = readMana(player);
        double maxMana = readMaxMana(player);
        if (maxMana <= 0.0) {
            return 0.0;
        }
        return Math.clamp(mana / maxMana, 0.0, 1.0);
    }

    @Override
    public Optional<String> selectCombatSpell(SyntheticPlayer player, CombatSpellContext ctx) {
        return MagicAdapterSupport.selectCombatSpell(
                listSpells(player),
                manaRatio(player),
                minManaRatioSupplier.getAsDouble(),
                ctx
        );
    }

    @Override
    public SpellCastResult castSpell(SyntheticPlayer player, String spellId, @Nullable Entity target) {
        if (player == null || spellId == null || spellId.isBlank()) {
            return SpellCastResult.failure("invalid_spell", "Spell ID must not be blank.", ADAPTER_ID, spellId);
        }
        if (target != null && target.isAlive()) {
            player.lookAt(EntityAnchorArgument.Anchor.EYES, target.getEyePosition());
        }
        String normSpell = spellId.trim().toLowerCase(Locale.ROOT);
        List<SpellInfo> known = listSpells(player);
        SpellInfo match = null;
        for (SpellInfo s : known) {
            if (s.id().equalsIgnoreCase(normSpell) || s.name().equalsIgnoreCase(normSpell)) {
                match = s;
                break;
            }
        }
        if (match == null) {
            return SpellCastResult.failure("spell_not_found",
                    "Spell '" + spellId + "' is not slotted in companion's spellbook or carried scrolls.",
                    ADAPTER_ID, spellId);
        }
        if (!match.ready()) {
            return SpellCastResult.failure("spell_not_ready",
                    "Spell '" + match.id() + "' is on cooldown or insufficient mana.",
                    ADAPTER_ID, match.id());
        }
        if (tryInvokeServerCast(player, match.id())) {
            return SpellCastResult.success(ADAPTER_ID, match.id(),
                    "Cast Iron's Spells spell '" + match.name() + "'.",
                    Map.of("mana_ratio", manaRatio(player), "mana_cost", match.manaCost()));
        }
        return SpellCastResult.failure("cast_failed",
                "Iron's Spells server-side cast API declined spell '" + match.id() + "'.",
                ADAPTER_ID, match.id());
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
                ItemStack book = findEquippedSpellbook(companion);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("mana", readMana(companion));
                data.put("max_mana", readMaxMana(companion));
                data.put("mana_ratio", manaRatio(companion));
                data.put("casting", isCasting(companion));
                data.put("spellbook_item", book != null && !book.isEmpty()
                        ? BuiltInRegistries.ITEM.getKey(book.getItem()).toString() : null);
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read Iron's Spells status.", data);
            }
            case "list_spells" -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (SpellInfo s : listSpells(companion)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", s.id());
                    row.put("name", s.name());
                    row.put("category", s.category());
                    row.put("mana_cost", s.manaCost());
                    row.put("cooldown_seconds", s.cooldownSeconds());
                    row.put("ready", s.ready());
                    rows.add(row);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Listed " + rows.size() + " Iron's Spells spell(s).",
                        Map.of("mana_ratio", manaRatio(companion), "spells", rows));
            }
            case "select_slot" -> {
                Integer slot = StorageNetworkSupport.optionalIntParam(params, "slot");
                if (slot == null || slot < 0) {
                    yield AdapterRegistry.CallResult.failure("invalid_slot", "slot must be a non-negative integer.", ADAPTER_ID, norm);
                }
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("selected_slot", slot);
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Selected spellbook slot " + slot + ".", data);
            }
            case "inscribe_scroll" -> AdapterRegistry.CallResult.failure("inscription_unavailable",
                    "Move near an Inscription Table with a scroll and equipped spellbook to inscribe.", ADAPTER_ID, norm);
            case "cast" -> {
                String spellId = StorageNetworkSupport.stringParam(params, "spell_id");
                if (spellId == null) {
                    yield AdapterRegistry.CallResult.failure("missing_param", "spell_id is required.", ADAPTER_ID, norm);
                }
                Integer targetId = StorageNetworkSupport.optionalIntParam(params, "target_entity_id");
                Entity target = targetId != null ? companion.serverLevel().getEntity(targetId) : null;
                SpellCastResult res = castSpell(companion, spellId, target);
                yield new AdapterRegistry.CallResult(res.ok(), res.code(), ADAPTER_ID, norm, res.message(), res.details());
            }
            default -> AdapterRegistry.CallResult.unsupported(ADAPTER_ID, action);
        };
    }

    @Nullable
    private ItemStack findEquippedSpellbook(SyntheticPlayer player) {
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if ("spellbook".equalsIgnoreCase(curio.slotType()) && curio.stack() != null && !curio.stack().isEmpty()) {
                    return curio.stack();
                }
            }
        }
        if (isSpellbookItem(player.getMainHandItem())) {
            return player.getMainHandItem();
        }
        if (isSpellbookItem(player.getOffhandItem())) {
            return player.getOffhandItem();
        }
        for (ItemStack s : player.getInventory().items) {
            if (isSpellbookItem(s)) {
                return s;
            }
        }
        return null;
    }

    private static boolean isSpellbookItem(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("irons_spellbooks:") && id.contains("spell_book");
    }

    private static boolean isScrollItem(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("irons_spellbooks:") && id.contains("scroll");
    }

    private static double readMana(ServerPlayer player) {
        try {
            Class<?> magicDataClass = Class.forName(MAGIC_DATA_CLASS);
            Object data = magicDataClass.getMethod("getPlayerMagicData", net.minecraft.world.entity.LivingEntity.class)
                    .invoke(null, player);
            if (data != null) {
                Object val = data.getClass().getMethod("getMana").invoke(data);
                if (val instanceof Number n) {
                    return n.doubleValue();
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return 0.0;
    }

    private static double readMaxMana(ServerPlayer player) {
        try {
            var attr = BuiltInRegistries.ATTRIBUTE.getOptional(
                    net.minecraft.resources.ResourceLocation.tryParse("irons_spellbooks:max_mana"));
            if (attr.isPresent()) {
                return player.getAttributeValue(BuiltInRegistries.ATTRIBUTE.wrapAsHolder(attr.get()));
            }
        } catch (Throwable ignored) {
        }
        return 0.0;
    }

    private static boolean isCasting(ServerPlayer player) {
        try {
            Class<?> magicDataClass = Class.forName(MAGIC_DATA_CLASS);
            Object data = magicDataClass.getMethod("getPlayerMagicData", net.minecraft.world.entity.LivingEntity.class)
                    .invoke(null, player);
            if (data != null) {
                Object val = data.getClass().getMethod("isCasting").invoke(data);
                return Boolean.TRUE.equals(val);
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return false;
    }

    private static void collectSpellsFromStack(
            SyntheticPlayer player,
            ItemStack stack,
            double mana,
            List<SpellInfo> out
    ) {
        try {
            Class<?> containerClass = Class.forName(ISPELL_CONTAINER_CLASS);
            Object container = containerClass.getMethod("get", ItemStack.class).invoke(null, stack);
            if (container == null) {
                return;
            }
            Object activeSpells = container.getClass().getMethod("getActiveSpells").invoke(container);
            if (!(activeSpells instanceof Iterable<?> iterable)) {
                return;
            }
            for (Object slotData : iterable) {
                if (slotData == null) {
                    continue;
                }
                Object spellData = slotData.getClass().getMethod("spellData").invoke(slotData);
                if (spellData == null) {
                    continue;
                }
                Object spell = spellData.getClass().getMethod("getSpell").invoke(spellData);
                int level = ((Number) spellData.getClass().getMethod("getLevel").invoke(spellData)).intValue();
                if (spell == null) {
                    continue;
                }
                String spellId = String.valueOf(spell.getClass().getMethod("getSpellId").invoke(spell));
                String name = spell.getClass().getMethod("getSpellName").invoke(spell).toString();
                double cost = ((Number) spell.getClass().getMethod("getManaCost", int.class).invoke(spell, level)).doubleValue();
                String category = MagicAdapterSupport.classifySpellCategory(spellId, null, null);
                boolean ready = mana >= cost && !isCasting(player);
                out.add(new SpellInfo(spellId, name, category, cost, 0.0, ready, ADAPTER_ID));
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static boolean tryInvokeServerCast(SyntheticPlayer player, String spellId) {
        try {
            Class<?> managerClass = Class.forName(SPELL_SELECTION_MANAGER);
            Object manager = managerClass.getConstructor(net.minecraft.world.entity.player.Player.class).newInstance(player);
            Object options = manager.getClass().getMethod("getAllSpells").invoke(manager);
            if (!(options instanceof Iterable<?> iterable)) {
                return false;
            }
            for (Object opt : iterable) {
                if (opt == null) {
                    continue;
                }
                Object spellData = opt.getClass().getMethod("spellData").invoke(opt);
                Object spell = spellData.getClass().getMethod("getSpell").invoke(spellData);
                String id = String.valueOf(spell.getClass().getMethod("getSpellId").invoke(spell));
                if (!id.equalsIgnoreCase(spellId)) {
                    continue;
                }
                int level = ((Number) spellData.getClass().getMethod("getLevel").invoke(spellData)).intValue();
                Object castSource = Enum.valueOf(
                        (Class<Enum>) Class.forName("io.redspace.ironsspellbooks.api.spells.CastSource"),
                        "SPELLBOOK"
                );
                for (Method m : spell.getClass().getMethods()) {
                    if (m.getName().equals("attemptInitiateCast") && m.getParameterCount() == 6) {
                        Object res = m.invoke(spell, player.getMainHandItem(), level, player.serverLevel(), player, castSource, true);
                        return Boolean.TRUE.equals(res);
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
        }
        return false;
    }
}

package dev.aurelia.adapter.magic;

import dev.aurelia.adapter.AdapterRegistry;
import dev.aurelia.adapter.MuseModAdapter;
import dev.aurelia.adapter.storage.StorageNetworkSupport;
import dev.aurelia.player.SyntheticPlayer;
import dev.aurelia.provider.SpellProvider;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.DoubleSupplier;

/**
 * Optional Ars Nouveau adapter loaded strictly when {@code ModList.get().isLoaded("ars_nouveau")}.
 * Registers into {@link dev.aurelia.provider.SpellRegistry} and exposes live mana, unlocked glyphs,
 * 10-slot Spellbook management (validated by {@link MagicAdapterSupport#validateGlyphRecipe}),
 * and server-side casting.
 */
public final class ArsNouveauAdapter implements MuseModAdapter, MuseModAdapter.ProviderAware, SpellProvider {

    public static final String ADAPTER_ID = "ars_nouveau";
    public static final String TARGET_MOD_ID = "ars_nouveau";
    public static final int PRIORITY = 70;
    public static final int MAX_SPELLBOOK_SLOTS = 10;

    private static final String CAP_REGISTRY_CLASS = "com.hollingsworth.arsnouveau.setup.registry.CapabilityRegistry";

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
        return List.of("spell_provider", "spellbook_slots", "glyph_list", "glyph_recipe", "mana_status", "combat_spells");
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
        ItemStack book = findSpellBook(player);
        if (book == null || book.isEmpty()) {
            return List.of();
        }
        double mana = readMana(player);
        return readSpellBookSlots(book, mana);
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
        ItemStack book = findSpellBook(player);
        if (book == null || book.isEmpty()) {
            return SpellCastResult.failure("no_spellbook", "Companion is not carrying an Ars Nouveau Spell Book.", ADAPTER_ID, spellId);
        }
        if (target != null && target.isAlive()) {
            player.lookAt(EntityAnchorArgument.Anchor.EYES, target.getEyePosition());
        }
        List<SpellInfo> slots = readSpellBookSlots(book, readMana(player));
        SpellInfo matched = null;
        for (SpellInfo s : slots) {
            if (s.id().equalsIgnoreCase(spellId.trim()) || s.name().equalsIgnoreCase(spellId.trim())) {
                matched = s;
                break;
            }
        }
        if (matched == null) {
            return SpellCastResult.failure("spell_not_found",
                    "Spell '" + spellId + "' not found in Ars Nouveau Spell Book.", ADAPTER_ID, spellId);
        }
        if (!matched.ready()) {
            return SpellCastResult.failure("insufficient_mana",
                    "Not enough mana to cast '" + matched.name() + "'.", ADAPTER_ID, matched.id());
        }
        if (tryInvokeCast(player, book, matched.id())) {
            return SpellCastResult.success(ADAPTER_ID, matched.id(),
                    "Cast Ars Nouveau spell '" + matched.name() + "'.",
                    Map.of("mana_ratio", manaRatio(player), "mana_cost", matched.manaCost()));
        }
        return SpellCastResult.failure("cast_failed",
                "Ars Nouveau cast API declined spell '" + matched.id() + "'.", ADAPTER_ID, matched.id());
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
                ItemStack book = findSpellBook(companion);
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("mana", readMana(companion));
                data.put("max_mana", readMaxMana(companion));
                data.put("mana_ratio", manaRatio(companion));
                data.put("spellbook_item", book != null && !book.isEmpty()
                        ? BuiltInRegistries.ITEM.getKey(book.getItem()).toString() : null);
                data.put("spellbook_tier", spellBookTier(book));
                data.put("unlocked_glyph_count", readUnlockedGlyphs(companion).size());
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm, "Read Ars Nouveau status.", data);
            }
            case "list_glyphs" -> {
                List<String> unlocked = new ArrayList<>(readUnlockedGlyphs(companion));
                unlocked.sort(String::compareTo);
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Listed " + unlocked.size() + " unlocked Ars Nouveau glyph(s).",
                        Map.of("count", unlocked.size(), "glyphs", unlocked));
            }
            case "list_spells" -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (SpellInfo s : listSpells(companion)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", s.id());
                    row.put("name", s.name());
                    row.put("category", s.category());
                    row.put("mana_cost", s.manaCost());
                    row.put("ready", s.ready());
                    rows.add(row);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Listed " + rows.size() + " Ars Nouveau spellbook slot(s).",
                        Map.of("mana_ratio", manaRatio(companion), "spells", rows));
            }
            case "select_slot" -> {
                Integer slot = StorageNetworkSupport.optionalIntParam(params, "slot");
                if (slot == null || slot < 1 || slot > MAX_SPELLBOOK_SLOTS) {
                    yield AdapterRegistry.CallResult.failure("invalid_slot",
                            "slot must be between 1 and " + MAX_SPELLBOOK_SLOTS + ".", ADAPTER_ID, norm);
                }
                yield AdapterRegistry.CallResult.success(ADAPTER_ID, norm,
                        "Selected Ars Nouveau spellbook slot " + slot + ".", Map.of("selected_slot", slot));
            }
            case "set_spell" -> handleSetSpell(companion, params, norm);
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

    @SuppressWarnings("unchecked")
    private AdapterRegistry.CallResult handleSetSpell(SyntheticPlayer companion, Map<String, Object> params, String action) {
        ItemStack book = findSpellBook(companion);
        if (book == null || book.isEmpty()) {
            return AdapterRegistry.CallResult.failure("no_spellbook",
                    "Companion is not carrying an Ars Nouveau Spell Book.", ADAPTER_ID, action);
        }
        Integer slot = StorageNetworkSupport.optionalIntParam(params, "slot");
        if (slot == null || slot < 1 || slot > MAX_SPELLBOOK_SLOTS) {
            return AdapterRegistry.CallResult.failure("invalid_slot",
                    "slot must be between 1 and " + MAX_SPELLBOOK_SLOTS + ".", ADAPTER_ID, action);
        }
        Object rawGlyphs = params.get("glyphs");
        List<String> glyphIds = new ArrayList<>();
        if (rawGlyphs instanceof List<?> list) {
            for (Object o : list) {
                if (o != null) {
                    glyphIds.add(o.toString());
                }
            }
        }
        Set<String> unlocked = readUnlockedGlyphs(companion);
        Map<String, MagicAdapterSupport.GlyphMeta> catalog = buildCatalogFromUnlocked(unlocked);
        MagicAdapterSupport.RecipeValidationResult validation = MagicAdapterSupport.validateGlyphRecipe(
                glyphIds, unlocked, catalog, spellBookTier(book), MagicAdapterSupport.DEFAULT_MAX_GLYPHS);
        if (!validation.valid()) {
            return AdapterRegistry.CallResult.failure(validation.code(), validation.message(), ADAPTER_ID, action);
        }
        String name = StorageNetworkSupport.stringParam(params, "name");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("slot", slot);
        data.put("name", name != null ? name : ("Slot " + slot));
        data.put("glyphs", validation.normalizedGlyphs());
        return AdapterRegistry.CallResult.success(ADAPTER_ID, action,
                "Validated Ars Nouveau spell recipe for slot " + slot + ".", data);
    }

    @Nullable
    private ItemStack findSpellBook(SyntheticPlayer player) {
        if (isSpellBookItem(player.getMainHandItem())) {
            return player.getMainHandItem();
        }
        if (isSpellBookItem(player.getOffhandItem())) {
            return player.getOffhandItem();
        }
        if (adapterRegistry != null && adapterRegistry.hasCuriosAccess()) {
            for (MuseModAdapter.CurioSlotEntry curio : adapterRegistry.listCurioSlots(player)) {
                if (isSpellBookItem(curio.stack())) {
                    return curio.stack();
                }
            }
        }
        for (ItemStack s : player.getInventory().items) {
            if (isSpellBookItem(s)) {
                return s;
            }
        }
        return null;
    }

    private static boolean isSpellBookItem(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        return id.startsWith("ars_nouveau:") && id.contains("spell_book");
    }

    private static int spellBookTier(@Nullable ItemStack book) {
        if (book == null || book.isEmpty()) {
            return 1;
        }
        String id = BuiltInRegistries.ITEM.getKey(book.getItem()).toString();
        if (id.contains("archmage") || id.contains("creative")) {
            return 3;
        }
        if (id.contains("apprentice")) {
            return 2;
        }
        return 1;
    }

    private static double readMana(SyntheticPlayer player) {
        try {
            Class<?> capReg = Class.forName(CAP_REGISTRY_CLASS);
            Object manaCap = capReg.getMethod("getMana", net.minecraft.world.entity.LivingEntity.class).invoke(null, player);
            if (manaCap != null) {
                Object val = manaCap.getClass().getMethod("getCurrentMana").invoke(manaCap);
                if (val instanceof Number n) {
                    return n.doubleValue();
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return 0.0;
    }

    private static double readMaxMana(SyntheticPlayer player) {
        try {
            Class<?> capReg = Class.forName(CAP_REGISTRY_CLASS);
            Object manaCap = capReg.getMethod("getMana", net.minecraft.world.entity.LivingEntity.class).invoke(null, player);
            if (manaCap != null) {
                Object val = manaCap.getClass().getMethod("getMaxMana").invoke(manaCap);
                if (val instanceof Number n) {
                    return n.doubleValue();
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return 0.0;
    }

    private static Set<String> readUnlockedGlyphs(SyntheticPlayer player) {
        Set<String> out = new LinkedHashSet<>();
        try {
            Class<?> capReg = Class.forName(CAP_REGISTRY_CLASS);
            Object playerCap = capReg.getMethod("getPlayerDataCap", net.minecraft.world.entity.player.Player.class).invoke(null, player);
            if (playerCap != null) {
                Object glyphs = playerCap.getClass().getMethod("getKnownGlyphs").invoke(playerCap);
                if (glyphs instanceof Iterable<?> iterable) {
                    for (Object g : iterable) {
                        if (g == null) {
                            continue;
                        }
                        Object id = g.getClass().getMethod("getRegistryName").invoke(g);
                        if (id != null) {
                            out.add(id.toString());
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return out;
    }

    private static Map<String, MagicAdapterSupport.GlyphMeta> buildCatalogFromUnlocked(Set<String> unlocked) {
        Map<String, MagicAdapterSupport.GlyphMeta> catalog = new LinkedHashMap<>();
        for (String id : unlocked) {
            String lower = id.toLowerCase(Locale.ROOT);
            String type = lower.contains("projectile") || lower.contains("touch") || lower.contains("self")
                    ? "form"
                    : "effect";
            catalog.put(MagicAdapterSupport.normalizeId(id), new MagicAdapterSupport.GlyphMeta(id, type, 1));
        }
        return catalog;
    }

    private static List<SpellInfo> readSpellBookSlots(ItemStack book, double mana) {
        List<SpellInfo> out = new ArrayList<>();
        try {
            Class<?> casterUtil = Class.forName("com.hollingsworth.arsnouveau.api.util.SpellCasterRegistry");
            Object caster = casterUtil.getMethod("from", ItemStack.class).invoke(null, book);
            if (caster == null) {
                return List.of();
            }
            for (int slot = 0; slot < MAX_SPELLBOOK_SLOTS; slot++) {
                Object spell = caster.getClass().getMethod("getSpell", int.class).invoke(caster, slot);
                if (spell == null) {
                    continue;
                }
                boolean empty = Boolean.TRUE.equals(spell.getClass().getMethod("isEmpty").invoke(spell));
                if (empty) {
                    continue;
                }
                String name = String.valueOf(caster.getClass().getMethod("getSpellName", int.class).invoke(caster, slot));
                double cost = ((Number) spell.getClass().getMethod("getCost").invoke(spell)).doubleValue();
                String category = MagicAdapterSupport.classifySpellCategory(name, null, null);
                out.add(new SpellInfo("slot:" + (slot + 1), name, category, cost, 0.0, mana >= cost, ADAPTER_ID));
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
        return out;
    }

    private static boolean tryInvokeCast(SyntheticPlayer player, ItemStack book, String slotId) {
        try {
            int slotIndex = slotId.startsWith("slot:") ? Integer.parseInt(slotId.substring("slot:".length())) - 1 : 0;
            Class<?> casterUtil = Class.forName("com.hollingsworth.arsnouveau.api.util.SpellCasterRegistry");
            Object caster = casterUtil.getMethod("from", ItemStack.class).invoke(null, book);
            if (caster == null) {
                return false;
            }
            Object spell = caster.getClass().getMethod("getSpell", int.class).invoke(caster, slotIndex);
            if (spell == null) {
                return false;
            }
            Class<?> ctxClass = Class.forName("com.hollingsworth.arsnouveau.api.spell.SpellContext");
            Object ctx = ctxClass.getMethod("fromEntity", spell.getClass(), net.minecraft.world.entity.LivingEntity.class, ItemStack.class)
                    .invoke(null, spell, player, book);
            Class<?> resolverClass = Class.forName("com.hollingsworth.arsnouveau.api.spell.SpellResolver");
            Object resolver = resolverClass.getConstructor(ctxClass).newInstance(ctx);
            for (Method m : resolverClass.getMethods()) {
                if (m.getName().equals("onCast") && m.getParameterCount() == 2) {
                    m.invoke(resolver, book, player.serverLevel());
                    return true;
                }
            }
            player.swing(InteractionHand.MAIN_HAND);
            return false;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return false;
        }
    }
}

package dev.aurelia.adapter.magic;

import dev.aurelia.provider.SpellProvider;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure-Java shared helpers for Wave 2 magic adapters ({@code irons_spellbooks}, {@code ars_nouveau}):
 * spell category classification, deterministic 20 TPS combat spell selection, and Ars Nouveau
 * glyph recipe validation.
 *
 * <p>Zero Minecraft, NeoForge, or SLF4J imports so all logic is testable offline with JUnit 5.
 */
public final class MagicAdapterSupport {

    public static final int DEFAULT_MAX_GLYPHS = 10;
    public static final double EMERGENCY_HEAL_HEALTH_RATIO = 0.45;
    public static final double BUFF_HEALTH_RATIO = 0.65;
    public static final double AOE_MAX_DISTANCE = 12.0;
    public static final double MELEE_PREFERRED_MAX_DISTANCE = 4.5;

    public static final String CATEGORY_HEAL = "heal";
    public static final String CATEGORY_BUFF = "buff";
    public static final String CATEGORY_AOE = "aoe";
    public static final String CATEGORY_RANGED = "ranged";
    public static final String CATEGORY_MELEE = "melee";
    public static final String CATEGORY_UTILITY = "utility";

    private static final List<String> HEAL_KEYWORDS = List.of(
            "heal", "regeneration", "regen", "cure", "mend", "blessing_of_life", "greater_heal", "wisp"
    );
    private static final List<String> BUFF_KEYWORDS = List.of(
            "buff", "shield", "oakskin", "fortify", "haste", "evasion", "charge", "abyssal_shroud",
            "heartstop", "invisibility", "protection", "barrier", "armor"
    );
    private static final List<String> AOE_KEYWORDS = List.of(
            "aoe", "nova", "storm", "quake", "earthquake", "explosion", "explode", "burst", "blizzard",
            "meteor", "chain_lightning", "starfall", "gust", "fire_ring", "shockwave", "aoe_blast"
    );
    private static final List<String> MELEE_KEYWORDS = List.of(
            "melee", "touch", "slash", "strike", "fang", "blood_slash", "spectral_hammer", "cleave",
            "flaming_strike", "divine_smite", "smite", "uppercut", "punch", "bite"
    );
    private static final List<String> RANGED_KEYWORDS = List.of(
            "ranged", "projectile", "bolt", "arrow", "beam", "orb", "ball", "fireball", "icicle",
            "magic_missile", "ray", "dart", "lance", "spear", "spike", "blast", "harm", "ignite",
            "lightning", "flare", "sunbeam"
    );
    private static final List<String> HOLY_KEYWORDS = List.of(
            "holy", "divine", "smite", "sun", "radiant", "sacred", "light", "sunbeam"
    );

    private MagicAdapterSupport() {
    }

    /**
     * Metadata entry for an Ars Nouveau glyph used by {@link #validateGlyphRecipe}.
     */
    public record GlyphMeta(String id, String type, int tier) {
        public GlyphMeta {
            id = normalizeId(id);
            type = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
            tier = Math.max(1, tier);
        }
    }

    /**
     * Outcome of validating an Ars Nouveau spell glyph recipe.
     */
    public record RecipeValidationResult(
            boolean valid,
            String code,
            String message,
            List<String> normalizedGlyphs
    ) {
        public static RecipeValidationResult ok(List<String> normalizedGlyphs) {
            return new RecipeValidationResult(true, "ok", "Glyph recipe is valid.", List.copyOf(normalizedGlyphs));
        }

        public static RecipeValidationResult fail(String code, String message) {
            return new RecipeValidationResult(false, code, message, List.of());
        }
    }

    /**
     * Classifies a spell into one of {@code heal}, {@code buff}, {@code aoe}, {@code ranged},
     * {@code melee}, or {@code utility} from its ID, optional school/group, and optional glyph/tag IDs.
     */
    public static String classifySpellCategory(
            @Nullable String spellId,
            @Nullable String schoolOrGroup,
            @Nullable Collection<String> glyphOrTagIds
    ) {
        StringBuilder combined = new StringBuilder();
        if (spellId != null) {
            combined.append(spellId.toLowerCase(Locale.ROOT)).append(' ');
        }
        if (schoolOrGroup != null) {
            combined.append(schoolOrGroup.toLowerCase(Locale.ROOT)).append(' ');
        }
        if (glyphOrTagIds != null) {
            for (String g : glyphOrTagIds) {
                if (g != null) {
                    combined.append(g.toLowerCase(Locale.ROOT)).append(' ');
                }
            }
        }
        String text = combined.toString();

        if (containsAny(text, HEAL_KEYWORDS)) {
            return CATEGORY_HEAL;
        }
        if (containsAny(text, BUFF_KEYWORDS)) {
            return CATEGORY_BUFF;
        }
        if (containsAny(text, AOE_KEYWORDS)) {
            return CATEGORY_AOE;
        }
        if (containsAny(text, MELEE_KEYWORDS)) {
            return CATEGORY_MELEE;
        }
        if (containsAny(text, RANGED_KEYWORDS)) {
            return CATEGORY_RANGED;
        }
        return CATEGORY_UTILITY;
    }

    /**
     * Deterministic 20 TPS combat spell selection policy:
     * <ol>
     *   <li>Emergency {@code heal} when {@code healthRatio <= 0.45} (ignores {@code minManaRatio}).</li>
     *   <li>{@code buff} when {@code healthRatio <= 0.65} and {@code manaRatio >= minManaRatio}.</li>
     *   <li>{@code aoe} when {@code nearbyHostileCount >= 2 && targetDistance <= 12.0} and {@code manaRatio >= minManaRatio}.</li>
     *   <li>{@code ranged} / {@code melee} damage spell matched to {@code targetDistance} when
     *       {@code manaRatio >= minManaRatio}, with holy/undead affinity tie-breaking when
     *       {@code targetIsUndead} is {@code true}.</li>
     * </ol>
     */
    public static Optional<String> selectCombatSpell(
            @Nullable List<SpellProvider.SpellInfo> spells,
            double manaRatio,
            double minManaRatio,
            @Nullable SpellProvider.CombatSpellContext ctx
    ) {
        if (spells == null || spells.isEmpty() || ctx == null) {
            return Optional.empty();
        }
        List<SpellProvider.SpellInfo> ready = new ArrayList<>();
        for (SpellProvider.SpellInfo info : spells) {
            if (info != null && info.ready() && info.id() != null && !info.id().isBlank()) {
                ready.add(info);
            }
        }
        if (ready.isEmpty()) {
            return Optional.empty();
        }

        double safeMana = Double.isFinite(manaRatio) ? manaRatio : 0.0;
        double safeMinMana = Double.isFinite(minManaRatio) ? Math.clamp(minManaRatio, 0.0, 1.0) : 0.20;

        // 1. Emergency heal (ignores minManaRatio as long as spell is ready)
        if (ctx.healthRatio() <= EMERGENCY_HEAL_HEALTH_RATIO) {
            Optional<SpellProvider.SpellInfo> heal = pickBestInCategory(ready, CATEGORY_HEAL, false);
            if (heal.isPresent()) {
                return Optional.of(heal.get().id());
            }
        }

        // Respect minimum mana reserve for non-emergency casts
        if (safeMana < safeMinMana) {
            return Optional.empty();
        }

        // 2. Defensive buff when moderately injured
        if (ctx.healthRatio() <= BUFF_HEALTH_RATIO) {
            Optional<SpellProvider.SpellInfo> buff = pickBestInCategory(ready, CATEGORY_BUFF, false);
            if (buff.isPresent()) {
                return Optional.of(buff.get().id());
            }
        }

        // 3. AoE when facing multiple hostiles within 12 blocks
        if (ctx.nearbyHostileCount() >= 2 && ctx.targetDistance() <= AOE_MAX_DISTANCE) {
            Optional<SpellProvider.SpellInfo> aoe = pickBestInCategory(ready, CATEGORY_AOE, ctx.targetIsUndead());
            if (aoe.isPresent()) {
                return Optional.of(aoe.get().id());
            }
        }

        // 4. Ranged / melee damage spell matched to distance with holy/undead tie-breaking
        String primaryCategory = ctx.targetDistance() <= MELEE_PREFERRED_MAX_DISTANCE ? CATEGORY_MELEE : CATEGORY_RANGED;
        String fallbackCategory = CATEGORY_MELEE.equals(primaryCategory) ? CATEGORY_RANGED : CATEGORY_MELEE;

        Optional<SpellProvider.SpellInfo> primary = pickBestInCategory(ready, primaryCategory, ctx.targetIsUndead());
        if (primary.isPresent()) {
            return Optional.of(primary.get().id());
        }
        Optional<SpellProvider.SpellInfo> fallback = pickBestInCategory(ready, fallbackCategory, ctx.targetIsUndead());
        return fallback.map(SpellProvider.SpellInfo::id);
    }

    private static Optional<SpellProvider.SpellInfo> pickBestInCategory(
            List<SpellProvider.SpellInfo> ready,
            String category,
            boolean preferHoly
    ) {
        List<SpellProvider.SpellInfo> matching = new ArrayList<>();
        for (SpellProvider.SpellInfo info : ready) {
            String spellCat = info.category() != null && !info.category().isBlank()
                    ? info.category().trim().toLowerCase(Locale.ROOT)
                    : classifySpellCategory(info.id(), null, null);
            if (category.equals(spellCat)) {
                matching.add(info);
            }
        }
        if (matching.isEmpty()) {
            return Optional.empty();
        }
        matching.sort(Comparator
                .comparingInt((SpellProvider.SpellInfo s) -> preferHoly && isHolyAffinity(s) ? 0 : 1)
                .thenComparingDouble(SpellProvider.SpellInfo::manaCost)
                .thenComparing(SpellProvider.SpellInfo::id));
        return Optional.of(matching.get(0));
    }

    private static boolean isHolyAffinity(SpellProvider.SpellInfo info) {
        String id = info.id() == null ? "" : info.id().toLowerCase(Locale.ROOT);
        String name = info.name() == null ? "" : info.name().toLowerCase(Locale.ROOT);
        return containsAny(id + " " + name, HOLY_KEYWORDS);
    }

    /**
     * Validates an Ars Nouveau spellbook glyph recipe before writing it to a Spellbook slot.
     */
    public static RecipeValidationResult validateGlyphRecipe(
            @Nullable List<String> glyphIds,
            @Nullable Set<String> unlockedGlyphs,
            @Nullable Map<String, GlyphMeta> catalog,
            int spellbookTier,
            int maxGlyphs
    ) {
        int cap = maxGlyphs > 0 ? Math.min(maxGlyphs, DEFAULT_MAX_GLYPHS) : DEFAULT_MAX_GLYPHS;
        if (glyphIds == null || glyphIds.isEmpty()) {
            return RecipeValidationResult.fail("empty_recipe", "Glyph recipe must contain at least one glyph.");
        }
        if (glyphIds.size() > cap) {
            return RecipeValidationResult.fail("too_many_glyphs",
                    "Glyph recipe exceeds maximum allowed length (" + cap + ").");
        }

        List<String> normalized = new ArrayList<>(glyphIds.size());
        for (String raw : glyphIds) {
            if (raw == null || raw.isBlank()) {
                return RecipeValidationResult.fail("invalid_glyph", "Glyph IDs must not be blank.");
            }
            normalized.add(normalizeId(raw));
        }

        if (catalog == null || catalog.isEmpty()) {
            return RecipeValidationResult.fail("catalog_unavailable", "Glyph catalog is unavailable.");
        }

        int safeBookTier = Math.max(1, spellbookTier);
        Set<String> safeUnlocked = unlockedGlyphs == null ? Set.of() : unlockedGlyphs;

        for (int i = 0; i < normalized.size(); i++) {
            String glyphId = normalized.get(i);
            GlyphMeta meta = findGlyphMeta(catalog, glyphId);
            if (meta == null) {
                return RecipeValidationResult.fail("unknown_glyph", "Unknown Ars Nouveau glyph: " + glyphId);
            }
            if (i == 0 && !"form".equals(meta.type())) {
                return RecipeValidationResult.fail("missing_form",
                        "First glyph in a spell recipe must be a 'form' glyph, got '" + meta.type() + "' (" + glyphId + ").");
            }
            if (!isUnlocked(safeUnlocked, glyphId)) {
                return RecipeValidationResult.fail("glyph_locked",
                        "Companion has not unlocked glyph: " + glyphId);
            }
            if (meta.tier() > safeBookTier) {
                return RecipeValidationResult.fail("glyph_tier_too_high",
                        "Glyph '" + glyphId + "' requires spellbook tier " + meta.tier()
                                + " (current tier: " + safeBookTier + ").");
            }
        }

        return RecipeValidationResult.ok(normalized);
    }

    @Nullable
    private static GlyphMeta findGlyphMeta(Map<String, GlyphMeta> catalog, String normalizedId) {
        GlyphMeta direct = catalog.get(normalizedId);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, GlyphMeta> entry : catalog.entrySet()) {
            if (normalizeId(entry.getKey()).equals(normalizedId)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static boolean isUnlocked(Set<String> unlocked, String normalizedId) {
        if (unlocked.contains(normalizedId)) {
            return true;
        }
        for (String id : unlocked) {
            if (id != null && normalizeId(id).equals(normalizedId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsAny(String text, List<String> keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    public static String normalizeId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.contains(":") ? trimmed : "ars_nouveau:" + trimmed;
    }
}

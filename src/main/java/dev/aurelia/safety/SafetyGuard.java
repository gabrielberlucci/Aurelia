package dev.aurelia.safety;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Pure-Java safety evaluation engine enforcing:
 * <ol>
 *   <li>Hard denial inside foreign FTB Chunks claims (never bypassed by {@code /aurelia trust})</li>
 *   <li>Protection of player-placed blocks and built-in functional/base blocks (gated behind {@code /aurelia trust} or an approved confirmation)</li>
 *   <li>Protection of configured rare items and {@code RARE}/{@code EPIC} items (gated behind {@code /aurelia trust} or an approved confirmation)</li>
 * </ol>
 * Free of Minecraft class references so all rules are unit-tested offline.
 */
public final class SafetyGuard {

    private static final Set<String> FUNCTIONAL_EXACT_IDS = Set.of(
            "minecraft:chest",
            "minecraft:trapped_chest",
            "minecraft:ender_chest",
            "minecraft:barrel",
            "minecraft:furnace",
            "minecraft:blast_furnace",
            "minecraft:smoker",
            "minecraft:crafting_table",
            "minecraft:enchanting_table",
            "minecraft:anvil",
            "minecraft:chipped_anvil",
            "minecraft:damaged_anvil",
            "minecraft:smithing_table",
            "minecraft:brewing_stand",
            "minecraft:grindstone",
            "minecraft:loom",
            "minecraft:cartography_table",
            "minecraft:stonecutter",
            "minecraft:lectern",
            "minecraft:jukebox",
            "minecraft:hopper",
            "minecraft:dispenser",
            "minecraft:dropper",
            "minecraft:crafter",
            "minecraft:beacon",
            "minecraft:conduit",
            "minecraft:respawn_anchor",
            "minecraft:lodestone",
            "minecraft:spawner",
            "minecraft:trial_spawner",
            "minecraft:vault",
            "minecraft:bell",
            "minecraft:composter",
            "minecraft:chiseled_bookshelf",
            "minecraft:decorated_pot",
            "minecraft:shulker_box"
    );

    private static final Set<String> RARE_RARITY_NAMES = Set.of("rare", "epic");

    private final BooleanSupplier trustedModeSupplier;
    private final Supplier<Set<String>> rareItemsSupplier;
    private final ConfirmationManager confirmationManager;
    private final ClaimChecker claimChecker;
    private final PlayerBlockLookup playerBlockLookup;

    public SafetyGuard(
            BooleanSupplier trustedModeSupplier,
            Supplier<Set<String>> rareItemsSupplier,
            ConfirmationManager confirmationManager,
            ClaimChecker claimChecker,
            PlayerBlockLookup playerBlockLookup
    ) {
        this.trustedModeSupplier = Objects.requireNonNull(trustedModeSupplier, "trustedModeSupplier");
        this.rareItemsSupplier = Objects.requireNonNull(rareItemsSupplier, "rareItemsSupplier");
        this.confirmationManager = Objects.requireNonNull(confirmationManager, "confirmationManager");
        this.claimChecker = Objects.requireNonNull(claimChecker, "claimChecker");
        this.playerBlockLookup = Objects.requireNonNull(playerBlockLookup, "playerBlockLookup");
    }

    /**
     * Evaluates whether a block operation at {@code (dimension, x, y, z)} is permitted.
     *
     * @param operation      the kind of world operation ({@link BlockOperation#BREAK}, {@link BlockOperation#PLACE}, or {@link BlockOperation#INTERACT})
     * @param dimension      dimension resource ID (e.g., {@code minecraft:overworld})
     * @param x              block X coordinate
     * @param y              block Y coordinate
     * @param z              block Z coordinate
     * @param blockId        registry ID of the target block (e.g., {@code minecraft:chest})
     * @param hasBlockEntity whether the block currently has a live {@code BlockEntity}
     * @param confirmationId optional approved confirmation ID supplied by the caller
     */
    public SafetyDecision evaluateBlock(
            BlockOperation operation,
            String dimension,
            int x,
            int y,
            int z,
            String blockId,
            boolean hasBlockEntity,
            String confirmationId
    ) {
        boolean interactOnly = operation == BlockOperation.INTERACT;
        ClaimDecision claim = claimChecker.checkClaim(dimension, x, y, z, interactOnly);
        if (claim != null && !claim.allowed()) {
            String owner = (claim.ownerName() == null || claim.ownerName().isBlank()) ? "another team" : claim.ownerName();
            return SafetyDecision.hardDeny(
                    "foreign_claim",
                    "Blocked by FTB Chunks claim owned by " + owner + " at (" + x + ", " + y + ", " + z + ")"
            );
        }

        // Standard non-destructive right-click interaction on unclaimed/allied blocks is allowed.
        if (operation == BlockOperation.INTERACT) {
            return SafetyDecision.allow("allowed", "Interaction permitted");
        }

        boolean playerPlaced = playerBlockLookup.isPlayerPlaced(dimension, x, y, z);
        boolean functional = (operation == BlockOperation.BREAK) && (hasBlockEntity || isFunctionalBlockId(blockId));

        if (!playerPlaced && !functional) {
            return SafetyDecision.allow("allowed", "Natural/unprotected block");
        }

        if (trustedModeSupplier.getAsBoolean()) {
            return SafetyDecision.allow("trusted", "Allowed because /aurelia trust is enabled");
        }

        String scopeKey = blockScopeKey(dimension, x, y, z);
        if (confirmationManager.isApproved(confirmationId, scopeKey)) {
            return SafetyDecision.allow("confirmed", "Allowed by player confirmation");
        }

        if (playerPlaced) {
            return SafetyDecision.requireConfirmation(
                    "player_placed_block",
                    "Block at (" + x + ", " + y + ", " + z + ") was placed by a player. Enable /aurelia trust on or request confirmation."
            );
        }

        return SafetyDecision.requireConfirmation(
                "functional_block",
                "Block " + blockId + " at (" + x + ", " + y + ", " + z + ") is a protected functional/base block. Enable /aurelia trust on or request confirmation."
        );
    }

    /**
     * Evaluates whether attacking a target entity at {@code (dimension, x, y, z)} is permitted.
     *
     * <ol>
     *   <li>Real players and the companion itself are always hard-denied ({@code protected_player}).</li>
     *   <li>Entities inside foreign FTB Chunks claims are always hard-denied ({@code foreign_claim}).</li>
     *   <li>Tamed/owned pets, villagers/wandering traders, player-created iron golems, and custom-named
     *       mobs require {@code /aurelia trust} or an approved confirmation
     *       ({@code protected_entity_requires_confirmation}).</li>
     * </ol>
     */
    public SafetyDecision evaluateEntityAttack(
            String dimension,
            int x,
            int y,
            int z,
            int entityId,
            String entityTypeId,
            boolean isPlayerOrSelf,
            boolean isTamedOrOwned,
            boolean isVillagerOrTrader,
            boolean isPlayerCreatedGolem,
            boolean hasCustomName,
            String confirmationId
    ) {
        if (isPlayerOrSelf) {
            return SafetyDecision.hardDeny(
                    "protected_player",
                    "Attacking real players or the companion itself is prohibited"
            );
        }

        ClaimDecision claim = claimChecker.checkClaim(dimension, x, y, z, false);
        if (claim != null && !claim.allowed()) {
            String owner = (claim.ownerName() == null || claim.ownerName().isBlank()) ? "another team" : claim.ownerName();
            return SafetyDecision.hardDeny(
                    "foreign_claim",
                    "Blocked by FTB Chunks claim owned by " + owner + " at (" + x + ", " + y + ", " + z + ")"
            );
        }

        String protectedKind = null;
        if (isTamedOrOwned) {
            protectedKind = "tamed or owned pet";
        } else if (isVillagerOrTrader) {
            protectedKind = "villager or wandering trader";
        } else if (isPlayerCreatedGolem) {
            protectedKind = "player-created iron golem";
        } else if (hasCustomName) {
            protectedKind = "nametagged mob";
        }

        if (protectedKind == null) {
            return SafetyDecision.allow("allowed", "Entity attack permitted");
        }

        if (trustedModeSupplier.getAsBoolean()) {
            return SafetyDecision.allow("trusted", "Allowed because /aurelia trust is enabled");
        }

        String scopeKey = entityScopeKey(dimension, entityId);
        if (confirmationManager.isApproved(confirmationId, scopeKey)) {
            return SafetyDecision.allow("confirmed", "Allowed by player confirmation");
        }

        String typeLabel = (entityTypeId == null || entityTypeId.isBlank()) ? "entity" : entityTypeId;
        return SafetyDecision.requireConfirmation(
                "protected_entity_requires_confirmation",
                "Entity #" + entityId + " (" + typeLabel + ") is a protected " + protectedKind
                        + ". Enable /aurelia trust on or request confirmation."
        );
    }

    /**
     * Evaluates whether spending, consuming, or dropping an item is permitted under the rare-item lock.
     */
    public SafetyDecision evaluateRareItem(String itemId, String rarityName, String confirmationId) {
        if (!isRareItem(itemId, rarityName)) {
            return SafetyDecision.allow("allowed", "Item is not rare-locked");
        }
        if (trustedModeSupplier.getAsBoolean()) {
            return SafetyDecision.allow("trusted", "Rare item allowed because /aurelia trust is enabled");
        }
        String scopeKey = itemScopeKey(itemId);
        if (confirmationManager.isApproved(confirmationId, scopeKey)) {
            return SafetyDecision.allow("confirmed", "Rare item allowed by player confirmation");
        }
        return SafetyDecision.requireConfirmation(
                "rare_item_protected",
                "Item " + itemId + " is protected by the rare-item lock. Enable /aurelia trust on or request confirmation."
        );
    }

    /**
     * Returns {@code true} if the given item matches {@code safety.rareItems} or has {@code RARE}/{@code EPIC} rarity.
     */
    public boolean isRareItem(String itemId, String rarityName) {
        if (rarityName != null && RARE_RARITY_NAMES.contains(rarityName.trim().toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        String normalized = itemId.trim().toLowerCase(Locale.ROOT);
        Set<String> configured = rareItemsSupplier.get();
        if (configured == null) {
            return false;
        }
        for (String entry : configured) {
            if (entry != null && normalized.equals(entry.trim().toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} when a block registry ID corresponds to a functional/base block that should
     * not be broken automatically without trust or player confirmation.
     */
    public static boolean isFunctionalBlockId(String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        String lower = blockId.trim().toLowerCase(Locale.ROOT);
        if (FUNCTIONAL_EXACT_IDS.contains(lower)) {
            return true;
        }
        int colon = lower.indexOf(':');
        String path = colon >= 0 ? lower.substring(colon + 1) : lower;
        return path.endsWith("_bed")
                || path.endsWith("_shulker_box")
                || path.endsWith("_chest")
                || path.endsWith("_barrel")
                || path.endsWith("_furnace")
                || path.endsWith("_sign")
                || path.endsWith("_hanging_sign")
                || path.endsWith("_banner")
                || path.contains("drawer")
                || path.contains("backpack")
                || path.contains("waystone");
    }

    public static String blockScopeKey(String dimension, int x, int y, int z) {
        return "block:" + (dimension == null ? "" : dimension) + ":" + x + "," + y + "," + z;
    }

    public static String itemScopeKey(String itemId) {
        return "item:" + (itemId == null ? "" : itemId.trim().toLowerCase(Locale.ROOT));
    }

    public static String entityScopeKey(String dimension, int entityId) {
        return "entity:" + (dimension == null ? "" : dimension) + ":" + entityId;
    }

    public ConfirmationManager confirmationManager() {
        return confirmationManager;
    }

    public enum BlockOperation {
        BREAK,
        PLACE,
        INTERACT
    }

    public record ClaimDecision(boolean allowed, boolean claimed, String ownerName, String reason) {
        public static ClaimDecision unclaimed() {
            return new ClaimDecision(true, false, null, "unclaimed");
        }

        public static ClaimDecision allowedClaim(String ownerName, String reason) {
            return new ClaimDecision(true, true, ownerName, reason);
        }

        public static ClaimDecision deniedClaim(String ownerName, String reason) {
            return new ClaimDecision(false, true, ownerName, reason);
        }
    }

    public record SafetyDecision(
            boolean allowed,
            boolean hardDenied,
            boolean requiresConfirmation,
            String code,
            String reason
    ) {
        public static SafetyDecision allow(String code, String reason) {
            return new SafetyDecision(true, false, false, code, reason);
        }

        public static SafetyDecision hardDeny(String code, String reason) {
            return new SafetyDecision(false, true, false, code, reason);
        }

        public static SafetyDecision requireConfirmation(String code, String reason) {
            return new SafetyDecision(false, false, true, code, reason);
        }
    }

    @FunctionalInterface
    public interface ClaimChecker {
        ClaimDecision checkClaim(String dimension, int x, int y, int z, boolean interactOnly);
    }

    @FunctionalInterface
    public interface PlayerBlockLookup {
        boolean isPlayerPlaced(String dimension, int x, int y, int z);
    }
}

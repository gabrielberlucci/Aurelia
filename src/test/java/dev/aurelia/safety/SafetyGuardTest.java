package dev.aurelia.safety;

import dev.aurelia.bridge.EventQueue;
import dev.aurelia.safety.SafetyGuard.BlockOperation;
import dev.aurelia.safety.SafetyGuard.ClaimDecision;
import dev.aurelia.safety.SafetyGuard.SafetyDecision;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SafetyGuardTest {

    @Test
    void foreignFtbChunksClaimIsAlwaysHardDeniedEvenWithTrustAndConfirmation() {
        EventQueue events = new EventQueue();
        ConfirmationManager confirmations = new ConfirmationManager(events, () -> 60);
        AtomicBoolean trusted = new AtomicBoolean(true);

        SafetyGuard guard = new SafetyGuard(
                trusted::get,
                () -> Set.of("minecraft:beacon"),
                confirmations,
                (dim, x, y, z, interactOnly) -> ClaimDecision.deniedClaim("RivalTeam", "ftbchunks_foreign_claim"),
                (dim, x, y, z) -> false
        );

        var req = confirmations.createRequest("mine", "Break stone", "block:minecraft:overworld:10,64,10", null, 60);
        confirmations.resolve(req.id(), true, "Owner", "command");

        SafetyDecision breakDecision = guard.evaluateBlock(
                BlockOperation.BREAK, "minecraft:overworld", 10, 64, 10, "minecraft:stone", false, req.id()
        );
        assertFalse(breakDecision.allowed());
        assertTrue(breakDecision.hardDenied());
        assertFalse(breakDecision.requiresConfirmation());
        assertEquals("foreign_claim", breakDecision.code());
        assertTrue(breakDecision.reason().contains("RivalTeam"));

        SafetyDecision interactDecision = guard.evaluateBlock(
                BlockOperation.INTERACT, "minecraft:overworld", 10, 64, 10, "minecraft:lever", false, req.id()
        );
        assertFalse(interactDecision.allowed());
        assertTrue(interactDecision.hardDenied());
    }

    @Test
    void playerPlacedAndFunctionalBlocksRequireTrustOrConfirmation() {
        EventQueue events = new EventQueue();
        ConfirmationManager confirmations = new ConfirmationManager(events, () -> 60);
        AtomicBoolean trusted = new AtomicBoolean(false);

        SafetyGuard guard = new SafetyGuard(
                trusted::get,
                Set::of,
                confirmations,
                (dim, x, y, z, interactOnly) -> ClaimDecision.allowedClaim("AllyTeam", "team_member"),
                (dim, x, y, z) -> x == 5 && y == 64 && z == 5
        );

        // Natural stone in own claim is allowed immediately
        assertTrue(guard.evaluateBlock(
                BlockOperation.BREAK, "minecraft:overworld", 1, 64, 1, "minecraft:stone", false, null
        ).allowed());

        // Player-placed block is blocked until trust or confirmation
        SafetyDecision blockedPlayer = guard.evaluateBlock(
                BlockOperation.BREAK, "minecraft:overworld", 5, 64, 5, "minecraft:oak_planks", false, null
        );
        assertFalse(blockedPlayer.allowed());
        assertTrue(blockedPlayer.requiresConfirmation());
        assertEquals("player_placed_block", blockedPlayer.code());

        // Built-in functional block (chest) is also protected even if not in tracker
        SafetyDecision blockedChest = guard.evaluateBlock(
                BlockOperation.BREAK, "minecraft:overworld", 2, 64, 2, "minecraft:chest", true, null
        );
        assertFalse(blockedChest.allowed());
        assertTrue(blockedChest.requiresConfirmation());
        assertEquals("functional_block", blockedChest.code());

        // Approving a confirmation for (5,64,5) unlocks that block without enabling global trust
        String scope = SafetyGuard.blockScopeKey("minecraft:overworld", 5, 64, 5);
        var req = confirmations.createRequest("mine_block", "Break oak planks at (5, 64, 5)", scope, null, 60);
        var resolved = confirmations.resolve(req.id(), true, "Alice", "command");
        assertTrue(resolved.ok());

        SafetyDecision confirmed = guard.evaluateBlock(
                BlockOperation.BREAK, "minecraft:overworld", 5, 64, 5, "minecraft:oak_planks", false, req.id()
        );
        assertTrue(confirmed.allowed());
        assertEquals("confirmed", confirmed.code());

        // Global /aurelia trust on unlocks functional blocks too
        trusted.set(true);
        SafetyDecision trustedChest = guard.evaluateBlock(
                BlockOperation.BREAK, "minecraft:overworld", 2, 64, 2, "minecraft:chest", true, null
        );
        assertTrue(trustedChest.allowed());
        assertEquals("trusted", trustedChest.code());
    }

    @Test
    void rareItemGuardProtectsConfiguredAndHighRarityItems() {
        EventQueue events = new EventQueue();
        ConfirmationManager confirmations = new ConfirmationManager(events, () -> 60);
        AtomicBoolean trusted = new AtomicBoolean(false);

        SafetyGuard guard = new SafetyGuard(
                trusted::get,
                () -> Set.of("minecraft:nether_star", "minecraft:netherite_ingot"),
                confirmations,
                (dim, x, y, z, interactOnly) -> ClaimDecision.unclaimed(),
                (dim, x, y, z) -> false
        );

        assertTrue(guard.evaluateRareItem("minecraft:cobblestone", "COMMON", null).allowed());

        SafetyDecision configuredRare = guard.evaluateRareItem("minecraft:netherite_ingot", "COMMON", null);
        assertFalse(configuredRare.allowed());
        assertTrue(configuredRare.requiresConfirmation());
        assertEquals("rare_item_protected", configuredRare.code());

        SafetyDecision epicRarity = guard.evaluateRareItem("modded:cosmic_relic", "EPIC", null);
        assertFalse(epicRarity.allowed());
        assertTrue(epicRarity.requiresConfirmation());

        trusted.set(true);
        assertTrue(guard.evaluateRareItem("minecraft:netherite_ingot", "COMMON", null).allowed());
    }

    @Test
    void evaluateEntityAttackEnforcesPlayerClaimAndProtectedMobRules() {
        EventQueue events = new EventQueue();
        ConfirmationManager confirmations = new ConfirmationManager(events, () -> 60);
        AtomicBoolean trusted = new AtomicBoolean(false);
        AtomicBoolean foreignClaim = new AtomicBoolean(false);

        SafetyGuard guard = new SafetyGuard(
                trusted::get,
                Set::of,
                confirmations,
                (dim, x, y, z, interactOnly) -> foreignClaim.get()
                        ? ClaimDecision.deniedClaim("OtherTeam", "ftbchunks_foreign_claim")
                        : ClaimDecision.unclaimed(),
                (dim, x, y, z) -> false
        );

        // Regular passive mob outside claims is allowed
        assertTrue(guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 10, "minecraft:cow",
                false, false, false, false, false, null
        ).allowed());

        // Real players and self are hard-denied even when trusted
        trusted.set(true);
        SafetyDecision playerDeny = guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 1, "minecraft:player",
                true, false, false, false, false, null
        );
        assertFalse(playerDeny.allowed());
        assertTrue(playerDeny.hardDenied());
        assertEquals("protected_player", playerDeny.code());

        // Foreign claim is hard-denied even when trusted
        foreignClaim.set(true);
        SafetyDecision claimDeny = guard.evaluateEntityAttack(
                "minecraft:overworld", 5, 64, 5, 11, "minecraft:cow",
                false, false, false, false, false, null
        );
        assertFalse(claimDeny.allowed());
        assertTrue(claimDeny.hardDenied());
        assertEquals("foreign_claim", claimDeny.code());
        foreignClaim.set(false);
        trusted.set(false);

        // Tamed pets, villagers, player-created iron golems, and nametagged mobs require confirmation
        SafetyDecision petBlocked = guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 20, "minecraft:wolf",
                false, true, false, false, false, null
        );
        assertFalse(petBlocked.allowed());
        assertTrue(petBlocked.requiresConfirmation());
        assertEquals("protected_entity_requires_confirmation", petBlocked.code());

        assertEquals("protected_entity_requires_confirmation", guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 21, "minecraft:villager",
                false, false, true, false, false, null
        ).code());

        assertEquals("protected_entity_requires_confirmation", guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 22, "minecraft:iron_golem",
                false, false, false, true, false, null
        ).code());

        assertEquals("protected_entity_requires_confirmation", guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 23, "minecraft:zombie",
                false, false, false, false, true, null
        ).code());

        // Scoped confirmation unlocks only the approved entity when checked by scope
        String scope = SafetyGuard.entityScopeKey("minecraft:overworld", 20);
        var req = confirmations.createRequest("attack", "Attack wolf #20", scope, null, 60);
        confirmations.resolve(req.id(), true, "Alice", "command");
        assertTrue(guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 20, "minecraft:wolf",
                false, true, false, false, false, null
        ).allowed());
        assertFalse(guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 21, "minecraft:villager",
                false, false, true, false, false, null
        ).allowed());

        // Global trust unlocks protected mobs (still never players or foreign claims)
        trusted.set(true);
        assertTrue(guard.evaluateEntityAttack(
                "minecraft:overworld", 0, 64, 0, 21, "minecraft:villager",
                false, false, true, false, false, null
        ).allowed());
    }

    @Test
    void confirmationManagerSupportsSinglePromptChatReplyAndExpiry() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-26T12:00:00Z"));
        EventQueue events = new EventQueue();
        ConfirmationManager manager = new ConfirmationManager(events, () -> 30, clock);

        var c1 = manager.createRequest("use_rare", "Use Nether Star?", "item:minecraft:nether_star", null, 30);
        assertEquals("c1", c1.id());
        assertEquals(1, manager.pendingCount());

        // Chat reply "yes" resolves the single active prompt
        var reply = manager.tryHandleChatReply("Alice", "yes");
        assertTrue(reply.isPresent());
        assertTrue(reply.get().ok());
        assertEquals(ConfirmationManager.Status.APPROVED, reply.get().request().status());
        assertEquals(0, manager.pendingCount());
        assertTrue(manager.isApproved(c1.id(), "item:minecraft:nether_star"));

        // Second request expires when clock advances past TTL
        var c2 = manager.createRequest("mine", "Break beacon?", "block:minecraft:overworld:0,64,0", null, 15);
        clock.advanceSeconds(16);
        var expired = manager.tickExpiry();
        assertEquals(1, expired.size());
        assertEquals(c2.id(), expired.get(0));
        assertEquals(0, manager.pendingCount());

        // Verify safety_confirmation_resolved event was published for both approval and expiry
        var allEvents = events.waitForEvents(0, Duration.ofMillis(1)).events();
        long resolvedCount = allEvents.stream().filter(e -> "safety_confirmation_resolved".equals(e.type())).count();
        assertEquals(2, resolvedCount);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;

        MutableClock(Instant initial) {
            this.instant = initial;
        }

        void advanceSeconds(long seconds) {
            this.instant = this.instant.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}

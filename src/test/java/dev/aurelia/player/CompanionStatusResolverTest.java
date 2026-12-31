package dev.aurelia.player;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CompanionStatusResolverTest {

    @Test
    void strictLayerPrecedenceWinsFromHighestToLowest() {
        assertEquals("escaping lava", CompanionStatusResolver.resolve(
                "escaping lava", "fighting", "mining", "building", "thinking...", "chatting", true
        ));
        assertEquals("fighting", CompanionStatusResolver.resolve(
                "", "fighting", "mining", "building", "thinking...", "chatting", true
        ));
        assertEquals("mining", CompanionStatusResolver.resolve(
                "", "", "mining", "building", "thinking...", "chatting", true
        ));
        assertEquals("building", CompanionStatusResolver.resolve(
                "", "", "", "building", "thinking...", "chatting", true
        ));
        assertEquals("thinking...", CompanionStatusResolver.resolve(
                "", "", "", "", "thinking...", "chatting", true
        ));
        assertEquals("chatting", CompanionStatusResolver.resolve(
                "", "", "", "", "", "chatting", true
        ));
        assertEquals("idle", CompanionStatusResolver.resolve(
                "", "", "", "", "", "", true
        ));
    }

    @Test
    void clearingActionStatusFallsThroughToInferredThinkingWithoutIdleFlicker() {
        String resolved = CompanionStatusResolver.resolve(
                "", "", "", "", "thinking...", "", true
        );
        assertEquals("thinking...", resolved);
    }

    @Test
    void baselineDistinguishesActiveLinkFromPausedBrain() {
        assertEquals("idle", CompanionStatusResolver.resolve(
                null, null, null, null, null, null, true
        ));
        assertEquals("brain paused", CompanionStatusResolver.resolve(
                null, null, null, null, null, null, false
        ));
    }

    @Test
    void blankAndNullInputsAreTreatedAsAbsent() {
        assertEquals("thinking...", CompanionStatusResolver.resolve(
                "   ", null, "", "  ", "thinking...", " ", true
        ));
        assertEquals("idle", CompanionStatusResolver.resolve(
                " ", "", null, "  ", "", "   ", true
        ));
    }
}

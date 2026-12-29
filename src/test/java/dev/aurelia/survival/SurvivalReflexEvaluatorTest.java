package dev.aurelia.survival;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurvivalReflexEvaluatorTest {

    private static SurvivalReflexEvaluator.SurvivalSnapshot baseSnapshot() {
        return new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, false,
                300, 300,
                20.0f, 20.0f,
                20, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                false,
                false, false,
                false, false
        );
    }

    @Test
    void lavaBeatsSuffocationDrowningTotemAndEating() {
        var snapshot = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                true, true, true,
                20, 300,
                4.0f, 20.0f,
                6, 14, 0.30f,
                false, false,
                true, true, false,
                true, false,
                true,
                true, true,
                true, false
        );

        var decision = SurvivalReflexEvaluator.evaluate(snapshot);
        assertEquals(SurvivalReflexEvaluator.ReflexType.ESCAPE_LAVA, decision.type());
        assertTrue(decision.preemptsActions());
        assertTrue(decision.drinkFireResistance());
        assertTrue(decision.equipTotem());
        assertTrue(decision.drinkHealPotion());
        assertTrue(decision.retreating());
    }

    @Test
    void suffocationBeatsDrowningAndDrowningTriggersAtThirtyPercentAir() {
        var suffocating = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, true,
                10, 300,
                18.0f, 20.0f,
                10, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                true,
                false, false,
                false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.ESCAPE_SUFFOCATION,
                SurvivalReflexEvaluator.evaluate(suffocating).type());

        var drowning = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, false, true,
                90, 300,
                18.0f, 20.0f,
                10, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                true,
                false, false,
                false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.ESCAPE_DROWNING,
                SurvivalReflexEvaluator.evaluate(drowning).type());

        var safeAir = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, false, true,
                91, 300,
                20.0f, 20.0f,
                20, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                true,
                false, false,
                false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.NONE,
                SurvivalReflexEvaluator.evaluate(safeAir).type());
    }

    @Test
    void lowAirOnDryLandDoesNotTriggerDrowningEscape() {
        var dryLowAir = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, false, false,
                20, 300,
                20.0f, 20.0f,
                20, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                true,
                false, false,
                false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.NONE,
                SurvivalReflexEvaluator.evaluate(dryLowAir).type());

        var dryZeroAir = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, false, false,
                0, 300,
                20.0f, 20.0f,
                20, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                true,
                false, false,
                false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.NONE,
                SurvivalReflexEvaluator.evaluate(dryZeroAir).type());
    }

    @Test
    void prioritizesTotemThenHealPotionThenRetreatThenEat() {
        var needTotem = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true, false, false, false, 300, 300,
                5.0f, 20.0f, 8, 14, 0.30f,
                false, false, false, true, false,
                true, false, true, true, false, false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.EQUIP_TOTEM,
                SurvivalReflexEvaluator.evaluate(needTotem).type());

        var needPotion = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true, false, false, false, 300, 300,
                5.0f, 20.0f, 8, 14, 0.30f,
                false, false, false, true, false,
                true, true, true, true, false, false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.DRINK_HEAL_POTION,
                SurvivalReflexEvaluator.evaluate(needPotion).type());

        var needRetreat = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true, false, false, false, 300, 300,
                5.0f, 20.0f, 8, 14, 0.30f,
                false, false, false, false, false,
                false, true, true, true, false, true, false
        );
        var retreatDecision = SurvivalReflexEvaluator.evaluate(needRetreat);
        assertEquals(SurvivalReflexEvaluator.ReflexType.RETREAT, retreatDecision.type());
        assertTrue(retreatDecision.preemptsActions());

        var needEat = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true, false, false, false, 300, 300,
                20.0f, 20.0f, 12, 14, 0.30f,
                false, false, false, false, false,
                false, false, true, false, false, false, false
        );
        var eatDecision = SurvivalReflexEvaluator.evaluate(needEat);
        assertEquals(SurvivalReflexEvaluator.ReflexType.EAT_FOOD, eatDecision.type());
        assertEquals("eating", eatDecision.hudStatus());
    }

    @Test
    void lowHealthAloneKeepsMovementAndAnImminentCreeperPreemptsAtFullHealth() {
        var lowHealth = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true, false, false, false, false, 300, 300,
                4.0f, 20.0f, 20, 14, 0.30f,
                false, false, false, false, false,
                false, false, false, false, false, false, false
        );
        assertFalse(SurvivalReflexEvaluator.evaluate(lowHealth).preemptsActions());
        var imminentCreeper = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true, false, false, false, false, 300, 300,
                20.0f, 20.0f, 20, 14, 0.30f,
                false, false, false, false, false,
                false, false, false, true, true, false, false
        );
        var decision = SurvivalReflexEvaluator.evaluate(imminentCreeper);
        assertEquals(SurvivalReflexEvaluator.ReflexType.RETREAT, decision.type());
        assertTrue(decision.preemptsActions());
    }

    @Test
    void disabledReflexesReturnNone() {
        var base = baseSnapshot();
        var disabled = new SurvivalReflexEvaluator.SurvivalSnapshot(
                false, true, true, true, 0, 300,
                2.0f, 20.0f, 1, 14, 0.30f,
                false, false, true, true, true,
                true, false, true, true, true, true, false
        );
        assertFalse(SurvivalReflexEvaluator.evaluate(disabled).active());
        assertFalse(SurvivalReflexEvaluator.evaluate(base).active());
    }

    @Test
    void suffocationIgnoresWallGrazingAndTriggersOnDamageOrSustainedInteriorEyeOverlap() {
        // Wall / cable / pane / stair grazing (no damage, eye center not inside full block): NEVER triggers
        assertFalse(SurvivalReflexEvaluator.shouldTriggerSuffocation(false, false, 0));
        assertFalse(SurvivalReflexEvaluator.shouldTriggerSuffocation(false, false, 1));
        assertFalse(SurvivalReflexEvaluator.shouldTriggerSuffocation(false, false, 20));

        // Brief 1..3 tick eye overlap debounce
        assertFalse(SurvivalReflexEvaluator.shouldTriggerSuffocation(false, true, 1));
        assertFalse(SurvivalReflexEvaluator.shouldTriggerSuffocation(
                false, true, SurvivalReflexEvaluator.SUFFOCATION_CONFIRM_TICKS - 1));
        // Sustained interior eye-center overlap triggers cleanly
        assertTrue(SurvivalReflexEvaluator.shouldTriggerSuffocation(
                false, true, SurvivalReflexEvaluator.SUFFOCATION_CONFIRM_TICKS));

        // Real in-wall suffocation damage triggers immediately
        assertTrue(SurvivalReflexEvaluator.shouldTriggerSuffocation(true, false, 0));
    }

    @Test
    void suffocationBreaksBlockWhenNoOpenSpotOrStuck() {
        assertFalse(SurvivalReflexEvaluator.shouldBreakSuffocatingBlock(true, 0));
        assertFalse(SurvivalReflexEvaluator.shouldBreakSuffocatingBlock(
                true, SurvivalReflexEvaluator.SUFFOCATION_STUCK_TICKS - 1));
        assertTrue(SurvivalReflexEvaluator.shouldBreakSuffocatingBlock(
                true, SurvivalReflexEvaluator.SUFFOCATION_STUCK_TICKS));
        assertTrue(SurvivalReflexEvaluator.shouldBreakSuffocatingBlock(false, 0));
    }

    @Test
    void horizontalStuckDetectionIgnoresMicroJitterAndDetectsRealProgress() {
        assertTrue(SurvivalReflexEvaluator.isHorizontallyStuck(-100.97, 40.5, -100.97, 40.5));
        assertTrue(SurvivalReflexEvaluator.isHorizontallyStuck(-100.97, 40.5, -100.80, 40.5));
        assertFalse(SurvivalReflexEvaluator.isHorizontallyStuck(-100.97, 40.5, -100.50, 40.5));
    }

    @Test
    void powderSnowTriggersEscapeBelowFireAndAboveTotem() {
        var inPowderSnow = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, false, false, true, false,
                300, 300,
                5.0f, 20.0f,
                20, 14, 0.30f,
                false, false,
                false, true, false,
                true, false,
                true,
                true, false,
                false, false
        );
        var decision = SurvivalReflexEvaluator.evaluate(inPowderSnow);
        assertEquals(SurvivalReflexEvaluator.ReflexType.ESCAPE_POWDER_SNOW, decision.type());
        assertTrue(decision.preemptsActions());
        assertTrue(decision.critical());
        assertTrue(decision.equipTotem());
        assertTrue(decision.drinkHealPotion());
        assertEquals("escaping", decision.hudStatus());
        assertEquals("in_powder_snow", decision.reason());

        var onFireAndInPowderSnow = new SurvivalReflexEvaluator.SurvivalSnapshot(
                true,
                false, true, false, true, false,
                300, 300,
                20.0f, 20.0f,
                20, 14, 0.30f,
                false, false,
                false, false, false,
                false, false,
                false,
                false, false,
                false, false
        );
        assertEquals(SurvivalReflexEvaluator.ReflexType.EXTINGUISH_FIRE,
                SurvivalReflexEvaluator.evaluate(onFireAndInPowderSnow).type());
    }
}

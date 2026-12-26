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
                false, false, false,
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
                false, false, false,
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
}

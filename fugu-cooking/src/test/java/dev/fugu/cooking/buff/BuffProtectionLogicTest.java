package dev.fugu.cooking.buff;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.buff.BuffProtectionLogic.ActiveEffect;
import dev.fugu.cooking.buff.BuffProtectionLogic.PersistedBuffState;
import dev.fugu.cooking.buff.BuffProtectionLogic.RemovalPlan;
import dev.fugu.cooking.buff.BuffProtectionLogic.SatietyTickResult;
import dev.fugu.cooking.buff.BuffProtectionLogic.TrackedEffect;
import dev.fugu.cooking.catalog.BuffSpec;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BuffProtectionLogicTest {
    @Test
    void protectsHigherNonCookingPotionsAndBeacons() {
        assertTrue(BuffProtectionLogic.shouldApplyEffect(-1, 0, 0, 3600, false));
        // Higher existing non-cooking amplifier -> protect
        assertFalse(BuffProtectionLogic.shouldApplyEffect(1, 1200, 0, 7200, false));
        // Equal amplifier, strictly longer existing duration -> protect
        assertFalse(BuffProtectionLogic.shouldApplyEffect(0, 8000, 0, 6000, false));
        // Equal amplifier, shorter existing duration -> allow upgrade
        assertTrue(BuffProtectionLogic.shouldApplyEffect(0, 1200, 0, 6000, false));
        // Strictly higher new amplifier -> allow upgrade
        assertTrue(BuffProtectionLogic.shouldApplyEffect(0, 9000, 1, 3600, false));
        // Previously applied by cooking -> always replaceable
        assertTrue(BuffProtectionLogic.shouldApplyEffect(1, 9000, 0, 3600, true));
    }

    @Test
    void oneSlotReplacementRemovesOldCookingOnlyAndPreservesStrongerPotions() {
        Map<String, ActiveEffect> prevCooking = Map.of(
                "SPEED", new ActiveEffect("SPEED", 0, 4800),
                "LUCK", new ActiveEffect("LUCK", 1, 4800));
        Map<String, ActiveEffect> current = Map.of(
                // Player still has the cooking LUCK II -> should be removed
                "LUCK", new ActiveEffect("LUCK", 1, 4200),
                // Player drank Speed II potion -> upgraded above cooking Speed I -> MUST NOT be removed
                "SPEED", new ActiveEffect("SPEED", 1, 1800),
                // Player also has Beacon Haste II -> MUST be protected against dish Haste I
                "HASTE", new ActiveEffect("HASTE", 1, 200));

        List<BuffSpec> nextDish = List.of(
                BuffSpec.potion("STRENGTH", 0, 360),
                BuffSpec.potion("HASTE", 0, 360));

        RemovalPlan plan = BuffProtectionLogic.planReplacement(current, prevCooking, nextDish);
        assertEquals(List.of("LUCK"), plan.effectsToRemove());
        assertEquals(1, plan.effectsToApply().size());
        assertEquals("STRENGTH", plan.effectsToApply().get(0).effectType());
        assertEquals(List.of("HASTE"), plan.protectedEffects());
    }

    @Test
    void satietyCancelsExactFiftyPercentOfHungerDrainEvents() {
        int counter = 0;
        int cancelled = 0;
        for (int i = 0; i < 100; i++) {
            SatietyTickResult res = BuffProtectionLogic.stepSatietyDrain(counter);
            counter = res.nextCounter();
            if (res.cancelDrain()) {
                cancelled++;
            }
        }
        assertEquals(100, counter);
        assertEquals(50, cancelled);
    }

    @Test
    void extensionCapsAt600SecondsAndHealthClampsSafely() {
        assertEquals(12_000, BuffProtectionLogic.clampExtendedTicks(11_000, 120));
        assertEquals(8_400, BuffProtectionLogic.clampExtendedTicks(6_000, 120));

        assertEquals(20.0, BuffProtectionLogic.clampHealthAfterBoostRemoval(24.0, 20.0));
        assertEquals(15.5, BuffProtectionLogic.clampHealthAfterBoostRemoval(15.5, 20.0));
        assertEquals(1.0, BuffProtectionLogic.clampHealthAfterBoostRemoval(0.0, 20.0));
        assertEquals(1.0, BuffProtectionLogic.clampHealthAfterBoostRemoval(Double.NaN, 0.0));
    }

    @Test
    void tickBasedPersistenceFreezesOfflineAndTracksOnlineDecay() {
        Map<String, TrackedEffect> initial = Map.of(
                "STRENGTH", new TrackedEffect("STRENGTH", 0, 6000),
                "FIRE_RESISTANCE", new TrackedEffect("FIRE_RESISTANCE", 0, 6000));
        PersistedBuffState state = new PersistedBuffState(
                "lava_steak", "溶岩ステーキ", 2, 6000, true, false, initial);
        PersistedBuffState afterOnline = BuffProtectionLogic.advancePersistedState(state, 1200);
        assertEquals(4800, afterOnline.remainingTicks());
        assertEquals(4800, afterOnline.trackedEffects().get("STRENGTH").remainingTicks());

        String encoded = BuffProtectionLogic.encodeTrackedEffects(afterOnline.trackedEffects());
        // Restored after any offline duration without subtracting wall-clock time
        PersistedBuffState restored = BuffProtectionLogic.restorePersistedState(
                afterOnline.dishId(), afterOnline.displayName(), afterOnline.stars(),
                afterOnline.remainingTicks(), (byte) 1, (byte) 0, encoded).orElseThrow();
        assertEquals(4800, restored.remainingTicks());
        assertEquals(4800, restored.trackedEffects().get("FIRE_RESISTANCE").remainingTicks());

        // Cooking buff at 4800 ticks vs frozen Bukkit 4800 ticks -> NOT protected (replaced by 1-slot rule)
        assertFalse(BuffProtectionLogic.isProtectedNonCookingEffect(
                new ActiveEffect("STRENGTH", 0, 4800),
                restored.trackedEffects().get("STRENGTH").toActiveEffect()));
    }
}

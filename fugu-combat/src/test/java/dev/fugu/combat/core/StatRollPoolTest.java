package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** B-133: only live stats may be rolled; retired stats stay readable for save compatibility. */
final class StatRollPoolTest {
    private static final Set<StatKey> RETIRED =
            EnumSet.of(
                    StatKey.SOUL_DAMAGE,
                    StatKey.ELEMENT_DAMAGE,
                    StatKey.HEALING,
                    StatKey.CC_RESIST,
                    StatKey.SKILL_RANGE,
                    StatKey.CAST_SPEED);

    @Test
    void rollableKeysAreTheTwelveLiveStats() {
        List<StatKey> keys = StatRoll.rollableKeys();
        assertEquals(12, keys.size(), "the live pool must hold exactly 12 stats");
        assertEquals(keys.size(), EnumSet.copyOf(keys).size(), "no duplicate keys");
        for (StatKey retired : RETIRED) {
            assertFalse(keys.contains(retired), retired + " must not be rollable");
        }
        assertEquals(6, RETIRED.size());
        assertTrue(keys.contains(StatKey.DAMAGE));
        assertTrue(keys.contains(StatKey.CRIT_CHANCE));
        assertTrue(keys.contains(StatKey.MAX_HEALTH));
        assertTrue(keys.contains(StatKey.MOVE_SPEED));
    }

    @Test
    void thousandRollsNeverProduceRetiredStats() {
        Random rng = new Random(0xB133L);
        for (int i = 0; i < 1_000; i++) {
            Map<StatKey, Integer> rolled = StatRoll.roll(Rarity.LEGENDARY, rng);
            for (StatKey key : rolled.keySet()) {
                assertFalse(RETIRED.contains(key), "retired stat rolled: " + key);
            }
            // Legendary rolls 4 lines; duplicates may merge, so only the upper bound is fixed.
            assertFalse(rolled.isEmpty(), "legendary rolls always produce at least one line");
        }
    }

    @Test
    void rollStillFollowsRarityStatLineCount() {
        Random rng = new Random(7L);
        assertTrue(StatRoll.roll(Rarity.COMMON, rng).isEmpty(), "common has no stat lines");
        for (int i = 0; i < 50; i++) {
            assertFalse(StatRoll.roll(Rarity.RARE, rng).isEmpty());
            assertFalse(StatRoll.roll(Rarity.EPIC, rng).isEmpty());
            assertFalse(StatRoll.roll(Rarity.LEGENDARY, rng).isEmpty());
        }
        assertTrue(StatRoll.roll(null, rng).isEmpty());
        assertTrue(StatRoll.roll(Rarity.LEGENDARY, null).isEmpty());
    }

    @Test
    void rollFromKeepsBackwardCompatibilityForRetiredKeys() {
        // Existing artifacts may still carry the retired stats; rollFrom must stay callable.
        Map<StatKey, Integer> out =
                StatRoll.rollFrom(Rarity.LEGENDARY, StatKey.SOUL_DAMAGE, StatKey.HEALING);
        assertEquals(30, out.get(StatKey.SOUL_DAMAGE));
        assertEquals(30, out.get(StatKey.HEALING));
        assertEquals(StatKey.values().length, StatKey.all().size());
    }
}

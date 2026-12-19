package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class LifeMasteryPassivesTest {
    @Test
    void tierForRankBoundaries() {
        assertEquals(LifeMasteryPassives.Tier.NONE, LifeMasteryPassives.tierForRank(0));
        assertEquals(LifeMasteryPassives.Tier.NONE, LifeMasteryPassives.tierForRank(1));
        assertEquals(LifeMasteryPassives.Tier.I, LifeMasteryPassives.tierForRank(2));
        assertEquals(LifeMasteryPassives.Tier.I, LifeMasteryPassives.tierForRank(4));
        assertEquals(LifeMasteryPassives.Tier.II, LifeMasteryPassives.tierForRank(5));
        assertEquals(LifeMasteryPassives.Tier.II, LifeMasteryPassives.tierForRank(10));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryPassives.tierForRank(-1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryPassives.tierForRank(11));
    }

    @Test
    void passiveTable() {
        assertPassive(0, "鉱脈ソナー持続", "ms", 1_000L, 2_000L);
        assertPassive(1, "料理★率", "bp", 50L, 100L);
        assertPassive(2, "撒き餌・ナブラ持続", "ms", 5_000L, 10_000L);
        assertPassive(3, "砥石持続", "ms", 150_000L, 300_000L);
        assertPassive(4, "ボス霊薬持続", "ms", 15_000L, 30_000L);
        assertPassive(5, "空中足場持続", "ms", 1_000L, 2_000L);
        assertPassive(6, "秘宝コンパス範囲", "m", 2L, 4L);
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryPassives.passiveForJob(-1));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryPassives.passiveForJob(7));
    }

    private static void assertPassive(int jobId, String name, String unit, long tierOne, long tierTwo) {
        LifeMasteryPassives.Passive passive = LifeMasteryPassives.passiveForJob(jobId);
        assertEquals(jobId, passive.jobId());
        assertEquals(name, passive.name());
        assertEquals(unit, passive.unit());
        assertEquals(tierOne, passive.tierOneValue());
        assertEquals(tierTwo, passive.tierTwoValue());
    }

    @Test
    void activePassiveValue() {
        // NONE (M0/M1) is 0 for every job.
        for (int job = 0; job <= 6; job++) {
            assertEquals(0L, LifeMasteryPassives.activePassiveValue(job, 0));
            assertEquals(0L, LifeMasteryPassives.activePassiveValue(job, 1));
        }
        // Tier I (M2..M4) and tier II (M5+) values from the spec table.
        assertEquals(1_000L, LifeMasteryPassives.activePassiveValue(0, 2));
        assertEquals(2_000L, LifeMasteryPassives.activePassiveValue(0, 5));
        assertEquals(50L, LifeMasteryPassives.activePassiveValue(1, 4));
        assertEquals(100L, LifeMasteryPassives.activePassiveValue(1, 10));
        assertEquals(5_000L, LifeMasteryPassives.activePassiveValue(2, 2));
        assertEquals(10_000L, LifeMasteryPassives.activePassiveValue(2, 5));
        assertEquals(150_000L, LifeMasteryPassives.activePassiveValue(3, 2));
        assertEquals(300_000L, LifeMasteryPassives.activePassiveValue(3, 5));
        assertEquals(15_000L, LifeMasteryPassives.activePassiveValue(4, 2));
        assertEquals(30_000L, LifeMasteryPassives.activePassiveValue(4, 5));
        assertEquals(1_000L, LifeMasteryPassives.activePassiveValue(5, 2));
        assertEquals(2_000L, LifeMasteryPassives.activePassiveValue(5, 10));
        assertEquals(2L, LifeMasteryPassives.activePassiveValue(6, 2));
        assertEquals(4L, LifeMasteryPassives.activePassiveValue(6, 5));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryPassives.activePassiveValue(7, 2));
        assertThrows(IllegalArgumentException.class, () -> LifeMasteryPassives.activePassiveValue(0, 11));
    }
}

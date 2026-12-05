package dev.fugu.combat.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class RaidSkillRollMathTest {
    private static Random fixed(int value) {
        return new Random(0) {
            @Override
            public int nextInt(int bound) {
                return Math.floorMod(value, bound);
            }
        };
    }

    @Test
    void allTierAndSourceWeightTablesSumTo1000AndMatchSpec() {
        int[][][] expectedBoss = {
            {{400, 400, 170, 30}, {10}, {1, 3}},
            {{250, 430, 250, 70}, {15}, {2, 3}},
            {{120, 380, 350, 150}, {25}, {2, 4}}
        };
        int[][][] expectedNonBoss = {
            {{650, 280, 60, 10}, {5}, {1, 2}},
            {{450, 380, 140, 30}, {8}, {1, 3}},
            {{300, 420, 220, 60}, {12}, {2, 3}}
        };

        for (int tier = 1; tier <= 3; tier++) {
            int[] bossWeights = RaidSkillRollMath.rarityWeights(tier, true);
            assertEquals(4, bossWeights.length);
            assertEquals(1000, Arrays.stream(bossWeights).sum());
            assertArrayEquals(expectedBoss[tier - 1][0], bossWeights);
            assertEquals(expectedBoss[tier - 1][1][0], RaidSkillRollMath.ultimateChancePercent(tier, true));
            assertEquals(expectedBoss[tier - 1][2][0], RaidSkillRollMath.minLevel(tier, true));
            assertEquals(expectedBoss[tier - 1][2][1], RaidSkillRollMath.maxLevel(tier, true));

            int[] nonBossWeights = RaidSkillRollMath.rarityWeights(tier, false);
            assertEquals(4, nonBossWeights.length);
            assertEquals(1000, Arrays.stream(nonBossWeights).sum());
            assertArrayEquals(expectedNonBoss[tier - 1][0], nonBossWeights);
            assertEquals(expectedNonBoss[tier - 1][1][0], RaidSkillRollMath.ultimateChancePercent(tier, false));
            assertEquals(expectedNonBoss[tier - 1][2][0], RaidSkillRollMath.minLevel(tier, false));
            assertEquals(expectedNonBoss[tier - 1][2][1], RaidSkillRollMath.maxLevel(tier, false));
        }
    }

    @Test
    void rarityRollBoundariesMatchCumulativeWeightsAcrossAllTables() {
        for (boolean fromBoss : new boolean[] {true, false}) {
            for (int tier = 1; tier <= 3; tier++) {
                int[] w = RaidSkillRollMath.rarityWeights(tier, fromBoss);
                int b1 = w[0];
                int b2 = b1 + w[1];
                int b3 = b2 + w[2];

                assertEquals(Rarity.COMMON, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(0)));
                assertEquals(Rarity.COMMON, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(b1 - 1)));
                assertEquals(Rarity.RARE, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(b1)));
                assertEquals(Rarity.RARE, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(b2 - 1)));
                assertEquals(Rarity.EPIC, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(b2)));
                assertEquals(Rarity.EPIC, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(b3 - 1)));
                assertEquals(Rarity.LEGENDARY, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(b3)));
                assertEquals(Rarity.LEGENDARY, RaidSkillRollMath.rollRarity(tier, fromBoss, fixed(999)));
            }
        }
    }

    @Test
    void ultimateAndSkillLevelBoundariesAndClamping() {
        assertEquals(1, RaidSkillRollMath.clampTier(-10));
        assertEquals(1, RaidSkillRollMath.clampTier(0));
        assertEquals(1, RaidSkillRollMath.clampTier(1));
        assertEquals(2, RaidSkillRollMath.clampTier(2));
        assertEquals(3, RaidSkillRollMath.clampTier(3));
        assertEquals(3, RaidSkillRollMath.clampTier(4));
        assertEquals(3, RaidSkillRollMath.clampTier(99));

        // Clamped tier 0 behaves like tier 1, tier 9 behaves like tier 3
        assertArrayEquals(RaidSkillRollMath.rarityWeights(1, true), RaidSkillRollMath.rarityWeights(0, true));
        assertArrayEquals(RaidSkillRollMath.rarityWeights(3, false), RaidSkillRollMath.rarityWeights(9, false));

        for (boolean fromBoss : new boolean[] {true, false}) {
            for (int tier = 1; tier <= 3; tier++) {
                int ultPct = RaidSkillRollMath.ultimateChancePercent(tier, fromBoss);
                assertTrue(RaidSkillRollMath.rollUltimate(tier, fromBoss, fixed(ultPct - 1)));
                assertFalse(RaidSkillRollMath.rollUltimate(tier, fromBoss, fixed(ultPct)));

                int minLv = RaidSkillRollMath.minLevel(tier, fromBoss);
                int maxLv = RaidSkillRollMath.maxLevel(tier, fromBoss);
                Set<Integer> observed = new HashSet<>();
                Random seq = new Random(42L);
                for (int i = 0; i < 200; i++) {
                    int lv = RaidSkillRollMath.rollSkillLevel(tier, fromBoss, seq);
                    assertTrue(lv >= minLv && lv <= maxLv, "out of range level " + lv);
                    observed.add(lv);
                }
                for (int expected = minLv; expected <= maxLv; expected++) {
                    assertTrue(observed.contains(expected), "missing level " + expected);
                }
            }
        }
    }

    @Test
    void resolvesNullJobToHunterAndRollsValidJobSkills() {
        assertEquals(CombatJob.HUNTER, RaidSkillRollMath.resolveJob(null));
        Random rng = new Random(1234L);
        RaidSkillRollMath.RolledSkill fallbackRoll = RaidSkillRollMath.rollSkill(null, 2, true, rng);
        assertNotNull(fallbackRoll.definition());
        assertEquals(CombatJob.HUNTER.id(), fallbackRoll.definition().jobId());
        assertTrue(fallbackRoll.item().level() >= 2 && fallbackRoll.item().level() <= 3);

        for (CombatJob job : CombatJob.values()) {
            assertEquals(job, RaidSkillRollMath.resolveJob(job));
            SkillDefinition regular = RaidSkillRollMath.pickSkill(job, false, rng);
            assertFalse(regular.ultimate());
            assertEquals(job.id(), regular.jobId());

            SkillDefinition ult = RaidSkillRollMath.pickSkill(job, true, rng);
            assertTrue(ult.ultimate());
            assertEquals(job.id(), ult.jobId());
        }
    }
}

package dev.fugu.combat.core;

import java.util.List;
import java.util.random.RandomGenerator;

/** Pure roll math for Raid Sealed Skill Tomes across tiers 1..3 and boss vs non-boss sources. */
public final class RaidSkillRollMath {
    public static final int MIN_TIER = 1;
    public static final int MAX_TIER = 3;

    private static final int[][] BOSS_WEIGHTS = {
        {400, 400, 170, 30},
        {250, 430, 250, 70},
        {120, 380, 350, 150}
    };
    private static final int[][] NON_BOSS_WEIGHTS = {
        {650, 280, 60, 10},
        {450, 380, 140, 30},
        {300, 420, 220, 60}
    };

    private static final int[] BOSS_ULT_PCT = {10, 15, 25};
    private static final int[] NON_BOSS_ULT_PCT = {5, 8, 12};

    private static final int[] BOSS_MIN_LEVEL = {1, 2, 2};
    private static final int[] BOSS_MAX_LEVEL = {3, 3, 4};
    private static final int[] NON_BOSS_MIN_LEVEL = {1, 1, 2};
    private static final int[] NON_BOSS_MAX_LEVEL = {2, 3, 3};

    public record RolledSkill(SkillDefinition definition, SkillItem item) {}

    private RaidSkillRollMath() {}

    public static int clampTier(int raidTier) {
        return Math.max(MIN_TIER, Math.min(MAX_TIER, raidTier));
    }

    public static int[] rarityWeights(int raidTier, boolean fromBoss) {
        int idx = clampTier(raidTier) - 1;
        int[] row = fromBoss ? BOSS_WEIGHTS[idx] : NON_BOSS_WEIGHTS[idx];
        return row.clone();
    }

    public static int ultimateChancePercent(int raidTier, boolean fromBoss) {
        int idx = clampTier(raidTier) - 1;
        return fromBoss ? BOSS_ULT_PCT[idx] : NON_BOSS_ULT_PCT[idx];
    }

    public static int minLevel(int raidTier, boolean fromBoss) {
        int idx = clampTier(raidTier) - 1;
        return fromBoss ? BOSS_MIN_LEVEL[idx] : NON_BOSS_MIN_LEVEL[idx];
    }

    public static int maxLevel(int raidTier, boolean fromBoss) {
        int idx = clampTier(raidTier) - 1;
        return fromBoss ? BOSS_MAX_LEVEL[idx] : NON_BOSS_MAX_LEVEL[idx];
    }

    public static Rarity rollRarity(int raidTier, boolean fromBoss, RandomGenerator rng) {
        int idx = clampTier(raidTier) - 1;
        int[] weights = fromBoss ? BOSS_WEIGHTS[idx] : NON_BOSS_WEIGHTS[idx];
        int roll = rng.nextInt(1000);
        int acc = 0;
        Rarity[] values = Rarity.values();
        for (int i = 0; i < weights.length; i++) {
            acc += weights[i];
            if (roll < acc) {
                return values[i];
            }
        }
        return Rarity.COMMON;
    }

    public static int rollSkillLevel(int raidTier, boolean fromBoss, RandomGenerator rng) {
        int min = minLevel(raidTier, fromBoss);
        int max = maxLevel(raidTier, fromBoss);
        return min + rng.nextInt(max - min + 1);
    }

    public static boolean rollUltimate(int raidTier, boolean fromBoss, RandomGenerator rng) {
        return rng.nextInt(100) < ultimateChancePercent(raidTier, fromBoss);
    }

    public static CombatJob resolveJob(CombatJob job) {
        return (job == null || !job.implemented()) ? CombatJob.HUNTER : job;
    }

    public static SkillDefinition pickSkill(CombatJob job, boolean ultimate, RandomGenerator rng) {
        CombatJob resolved = resolveJob(job);
        if (ultimate) {
            var ult = CombatSkills.ultForJob(resolved);
            if (ult.isPresent()) {
                return ult.get();
            }
        }
        List<SkillDefinition> regular = CombatSkills.regularForJob(resolved);
        return regular.get(rng.nextInt(regular.size()));
    }

    public static RolledSkill rollSkill(
            CombatJob job, int raidTier, boolean fromBoss, RandomGenerator rng) {
        int clampedTier = clampTier(raidTier);
        Rarity rarity = rollRarity(clampedTier, fromBoss, rng);
        int level = rollSkillLevel(clampedTier, fromBoss, rng);
        boolean ult = rollUltimate(clampedTier, fromBoss, rng);
        SkillDefinition definition = pickSkill(job, ult, rng);
        SkillItem item =
                new SkillItem(
                        definition.id(),
                        level,
                        rarity,
                        rarity.uniqueTier(),
                        StatRoll.roll(rarity, rng));
        return new RolledSkill(definition, item);
    }
}

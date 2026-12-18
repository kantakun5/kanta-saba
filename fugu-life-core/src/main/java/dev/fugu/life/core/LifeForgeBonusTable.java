package dev.fugu.life.core;

/**
 * Smithing bonuses by integer interpolation (spec 3.3):
 * {@code valueBps(lv) = (maxBps * (clampedLv - 1)) / 99} with truncating
 * integer division. Pure reads only; no SmithingSkillService registration.
 */
public final class LifeForgeBonusTable {
    public static final int MAX_SUCCESS_BONUS_BPS = 3_000;
    public static final int MAX_GREAT_SUCCESS_BONUS_BPS = 1_500;
    public static final int MAX_CRIT_FAIL_REDUCTION_BPS = 800;
    public static final int MAX_CURSE_RESIST_BPS = 5_000;
    public static final int NON_MAIN_SUCCESS_MAX_BPS = 1_800;
    public static final int MAIN_SUCCESS_MAX_BPS = 2_500;
    public static final int NON_MAIN_GREAT_MAX_BPS = 1_000;
    public static final int MAIN_GREAT_MAX_BPS = 1_500;
    public static final int NON_MAIN_CRIT_MAX_BPS = 500;
    public static final int MAIN_CRIT_MAX_BPS = 800;
    public static final int NON_MAIN_CURSE_MAX_BPS = 3_000;
    public static final int MAIN_CURSE_MAX_BPS = 5_000;
    /** Soul Tempering (+5.00%pt) success bonus while active. */
    public static final int SOUL_TEMPERING_SUCCESS_BONUS_BPS = 500;

    private LifeForgeBonusTable() {
    }

    public static int clampedLevel(int level) {
        return Math.max(1, Math.min(100, level));
    }

    public static int interpolateBps(int maxBps, int level) {
        if (maxBps < 0) {
            throw new IllegalArgumentException("maxBps");
        }
        int clamped = clampedLevel(level);
        return (int) (((long) maxBps * (long) (clamped - 1)) / 99L);
    }

    public static int successBonusBps(int level, boolean isMain, boolean soulTemperingActive) {
        int value = interpolateBps(isMain ? MAIN_SUCCESS_MAX_BPS : NON_MAIN_SUCCESS_MAX_BPS, level);
        if (soulTemperingActive) {
            value += SOUL_TEMPERING_SUCCESS_BONUS_BPS;
        }
        return Math.min(MAX_SUCCESS_BONUS_BPS, value);
    }

    public static int greatSuccessBonusBps(int level, boolean isMain) {
        return Math.min(MAX_GREAT_SUCCESS_BONUS_BPS,
                interpolateBps(isMain ? MAIN_GREAT_MAX_BPS : NON_MAIN_GREAT_MAX_BPS, level));
    }

    public static int critFailReductionBps(int level, boolean isMain) {
        return Math.min(MAX_CRIT_FAIL_REDUCTION_BPS,
                interpolateBps(isMain ? MAIN_CRIT_MAX_BPS : NON_MAIN_CRIT_MAX_BPS, level));
    }

    public static int curseResistBps(int level, boolean isMain) {
        return Math.min(MAX_CURSE_RESIST_BPS,
                interpolateBps(isMain ? MAIN_CURSE_MAX_BPS : NON_MAIN_CURSE_MAX_BPS, level));
    }

    public record ForgeBonusBps(int successBps, int greatSuccessBps, int critFailReductionBps, int curseResistBps) {
    }

    public static ForgeBonusBps bonusBps(int level, boolean isMain, boolean soulTemperingActive) {
        return new ForgeBonusBps(
                successBonusBps(level, isMain, soulTemperingActive),
                greatSuccessBonusBps(level, isMain),
                critFailReductionBps(level, isMain),
                curseResistBps(level, isMain));
    }

    // Display conversion: percent-point indicators are bps / 100.0, curse factor is bps / 10000.0.

    public static double getSuccessBonusPct(int level, boolean isMain, boolean soulTemperingActive) {
        return successBonusBps(level, isMain, soulTemperingActive) / 100.0;
    }

    public static double getGreatSuccessBonusPct(int level, boolean isMain) {
        return greatSuccessBonusBps(level, isMain) / 100.0;
    }

    public static double getCritFailReductionPct(int level, boolean isMain) {
        return critFailReductionBps(level, isMain) / 100.0;
    }

    public static double getCurseResistFactor(int level, boolean isMain) {
        return curseResistBps(level, isMain) / 10_000.0;
    }

    public static int getSmithingLevel(int level) {
        return Math.max(1, clampedLevel(level));
    }
}

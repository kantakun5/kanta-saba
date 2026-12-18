package dev.fugu.life.core;

/** Integer XP curve, rank tiers and multi-level crossing (spec 3.1 / 6.1). */
public final class LifeXpCurve {
    public static final int MIN_LEVEL = 1;
    public static final int MAX_LEVEL = 100;
    /** Lv1 -&gt; Lv100 cumulative XP. */
    public static final long TOTAL_XP_LV1_TO_LV100 = 340_915L;

    private LifeXpCurve() {
    }

    public static void requireLevel(int level) {
        if (level < MIN_LEVEL || level > MAX_LEVEL) {
            throw new IllegalArgumentException("level out of range: " + level);
        }
    }

    /** {@code 120 + (lv-1)*35 + (lv-1)^2 / 2}, truncating; 0 at Lv100. */
    public static long xpToNextLevel(int level) {
        requireLevel(level);
        if (level >= MAX_LEVEL) {
            return 0L;
        }
        long n = (long) level - 1L;
        return 120L + n * 35L + (n * n) / 2L;
    }

    public static long xpToNext(int level) {
        return xpToNextLevel(level);
    }

    /** Cumulative XP needed to reach {@code level} from Lv1 with 0 progress. */
    public static long cumulativeXpToLevel(int level) {
        requireLevel(level);
        long total = 0L;
        for (int lv = MIN_LEVEL; lv < level; lv++) {
            total = Math.addExact(total, xpToNextLevel(lv));
        }
        return total;
    }

    public static long totalXpLv1ToLv10() {
        return cumulativeXpToLevel(10);
    }

    /** 1:1-9, 2:10-19, 3:20-29, 4:30-39, 5:40-49, 6:50-59, 7:60-69, 8:70-79, 9:80-99, 10:100. */
    public static int rankTier(int level) {
        requireLevel(level);
        if (level < 10) {
            return 1;
        }
        if (level < 80) {
            return (level / 10) + 1;
        }
        if (level < 100) {
            return 9;
        }
        return 10;
    }

    public static int rank(int level) {
        return rankTier(level);
    }

    public static String rankTitle(int level) {
        return switch (rankTier(level)) {
            case 1 -> "見習い";
            case 2 -> "徒弟";
            case 3 -> "一人前";
            case 4 -> "熟練";
            case 5 -> "匠";
            case 6 -> "達人";
            case 7 -> "巨匠";
            case 8 -> "師範";
            case 9 -> "伝説";
            default -> "究極";
        };
    }

    public record LevelUpResult(int level, long xpInLevel, long totalXp, long xpCarryRem) {
    }

    /**
     * Applies gained XP with exact multi-level crossing. At Lv100 the in-level
     * progress and the BPS carry remainder are both fixed to 0; only totalXp grows.
     */
    public static LevelUpResult applyGainedXp(int level, long xpInLevel, long totalXp,
                                               long gainedXp, long xpCarryRem) {
        requireLevel(level);
        if (xpInLevel < 0L || totalXp < 0L || gainedXp < 0L || xpCarryRem < 0L || xpCarryRem > 9_999L) {
            throw new IllegalArgumentException("negative xp state");
        }
        long newTotal = Math.addExact(totalXp, gainedXp);
        if (level >= MAX_LEVEL) {
            return new LevelUpResult(MAX_LEVEL, 0L, newTotal, 0L);
        }
        int lv = level;
        long inLevel = Math.addExact(xpInLevel, gainedXp);
        while (lv < MAX_LEVEL && inLevel >= xpToNextLevel(lv)) {
            inLevel -= xpToNextLevel(lv);
            lv++;
        }
        if (lv >= MAX_LEVEL) {
            return new LevelUpResult(MAX_LEVEL, 0L, newTotal, 0L);
        }
        return new LevelUpResult(lv, inLevel, newTotal, xpCarryRem);
    }

    public static LevelUpResult applyGainedXp(int level, long xpInLevel, long totalXp, long gainedXp) {
        return applyGainedXp(level, xpInLevel, totalXp, gainedXp, 0L);
    }
}

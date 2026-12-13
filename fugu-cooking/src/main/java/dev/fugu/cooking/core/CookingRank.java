package dev.fugu.cooking.core;

import java.util.Arrays;
import java.util.List;

/**
 * Chef progression levels 1..10 with XP thresholds, quality percentage bonuses, and feast bonus.
 */
public enum CookingRank {
    LV1(1, 0L, "見習いコック", 0, 0),
    LV2(2, 100L, "下ごしらえ職人", 0, 0),
    LV3(3, 300L, "焚き火番", 0, 0),
    LV4(4, 600L, "街角の料理人", 10, 0),
    LV5(5, 1_000L, "一人前シェフ", 10, 0),
    LV6(6, 1_600L, "熟練コック", 10, 0),
    LV7(7, 2_400L, "名物料理長", 20, 0),
    LV8(8, 3_500L, "宮廷シェフ", 20, 0),
    LV9(9, 5_000L, "伝説の料理人", 20, 0),
    LV10(10, 7_000L, "三ツ星シェフ", 35, 1);

    private static final List<CookingRank> ORDERED = Arrays.asList(values());

    private final int level;
    private final long requiredXp;
    private final String title;
    private final int qualityBonusPercent;
    private final int extraFeastServings;

    CookingRank(int level, long requiredXp, String title, int qualityBonusPercent, int extraFeastServings) {
        this.level = level;
        this.requiredXp = requiredXp;
        this.title = title;
        this.qualityBonusPercent = qualityBonusPercent;
        this.extraFeastServings = extraFeastServings;
    }

    public int level() {
        return level;
    }

    public long requiredXp() {
        return requiredXp;
    }

    public String title() {
        return title;
    }

    /** Quality score percentage bonus (0 / 10 / 20 / 35), rounded up on positive base score. */
    public int qualityBonusPercent() {
        return qualityBonusPercent;
    }

    /** Convenience alias for UI/star-3 probability display. */
    public int star3BonusPercent() {
        return qualityBonusPercent;
    }

    public int extraFeastServings() {
        return extraFeastServings;
    }

    public static CookingRank forXp(long xp) {
        long safeXp = Math.max(0L, xp);
        CookingRank best = LV1;
        for (CookingRank rank : ORDERED) {
            if (safeXp >= rank.requiredXp) {
                best = rank;
            }
        }
        return best;
    }

    public static CookingRank forLevel(int level) {
        int clamped = Math.max(1, Math.min(10, level));
        return ORDERED.get(clamped - 1);
    }

    public CookingRank next() {
        return level >= 10 ? null : ORDERED.get(level);
    }

    public long xpToNext(long currentXp) {
        CookingRank next = next();
        if (next == null) {
            return 0L;
        }
        return Math.max(0L, next.requiredXp - Math.max(0L, currentXp));
    }

    public double progressRatio(long currentXp) {
        CookingRank next = next();
        if (next == null) {
            return 1.0;
        }
        long span = Math.max(1L, next.requiredXp - requiredXp);
        long gained = Math.max(0L, currentXp - requiredXp);
        return Math.max(0.0, Math.min(1.0, (double) gained / span));
    }
}

package dev.fugu.potions.alchemy;

/**
 * Alchemy rank levels (Lv1..Lv10), XP thresholds, Japanese titles, and concentration probability.
 */
public final class AlchemyRank {
    public static final int MAX_LEVEL = 10;
    public static final int PERFECT_STIR_BONUS_PCT = 15;
    public static final int MAX_CONCENTRATE_PCT = 40;
    public static final String MASTER_TITLE_JA = "禁断の大錬金術師";
    public static final long COMPLETION_REWARD_COINS = 5_000L;

    public record RankTier(int level, String titleJa, int requiredXp, int baseConcentratePct) {}

    private static final RankTier[] TIERS = {
        new RankTier(1, "見習い錬金術師", 0, 5),
        new RankTier(2, "初級錬金術師", 100, 7),
        new RankTier(3, "中級錬金術師", 300, 10),
        new RankTier(4, "熟練錬金術師", 600, 12),
        new RankTier(5, "上級錬金術師", 1000, 15),
        new RankTier(6, "錬金マイスター", 1600, 17),
        new RankTier(7, "賢者の弟子", 2400, 20),
        new RankTier(8, "秘術錬金師", 3500, 22),
        new RankTier(9, "蒼穹の錬金術師", 5000, 24),
        new RankTier(10, "大錬金術師", 7000, 25)
    };

    private AlchemyRank() {}

    public static RankTier tierForXp(int xp) {
        int safeXp = Math.max(0, xp);
        RankTier current = TIERS[0];
        for (RankTier tier : TIERS) {
            if (safeXp >= tier.requiredXp()) {
                current = tier;
            } else {
                break;
            }
        }
        return current;
    }

    public static RankTier tierForLevel(int level) {
        int clamped = Math.max(1, Math.min(MAX_LEVEL, level));
        return TIERS[clamped - 1];
    }

    public static int levelForXp(int xp) {
        return tierForXp(xp).level();
    }

    public static String titleForLevel(int level) {
        return tierForLevel(level).titleJa();
    }

    public static int baseConcentratePct(int level) {
        return tierForLevel(level).baseConcentratePct();
    }

    public static int concentrateChancePct(int level, boolean perfectStir) {
        int base = baseConcentratePct(level);
        int bonus = perfectStir ? PERFECT_STIR_BONUS_PCT : 0;
        return Math.min(MAX_CONCENTRATE_PCT, base + bonus);
    }

    public static int nextRankXp(int level) {
        int clamped = Math.max(1, Math.min(MAX_LEVEL, level));
        if (clamped >= MAX_LEVEL) {
            return TIERS[MAX_LEVEL - 1].requiredXp();
        }
        return TIERS[clamped].requiredXp();
    }

    public static RankTier[] allTiers() {
        return TIERS.clone();
    }
}

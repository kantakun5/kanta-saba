package dev.fugu.lounge.chinchiro;

/**
 * Hand ranks in 3D Chinchirorin, ordered from weakest to strongest.
 */
public enum ChinchiroRank {
    HIFUMI(1, 2, "ヒフミ", "1-2-3 (2倍払い)"),
    SHONBEN(2, 1, "ションベン", "鉢外飛び出し"),
    MENASHI(3, 1, "目なし", "役なし"),
    NORMAL(4, 1, "出目", "通常 1倍"),
    SHIGORO(5, 2, "シゴロ", "4-5-6 (2倍)"),
    ARASHI(6, 3, "アラシ", "ゾロ目 (3倍)"),
    PINZORO(7, 5, "ピンゾロ", "1-1-1 (5倍！)");

    private final int tier;
    private final int multiplier;
    private final String jaName;
    private final String subtitle;

    ChinchiroRank(int tier, int multiplier, String jaName, String subtitle) {
        this.tier = tier;
        this.multiplier = multiplier;
        this.jaName = jaName;
        this.subtitle = subtitle;
    }

    public int tier() {
        return tier;
    }

    /** Payout multiplier when winning (or penalty multiplier for HIFUMI). */
    public int multiplier() {
        return multiplier;
    }

    public int winMultiplier() {
        return this == HIFUMI ? 1 : multiplier;
    }

    public int losePenaltyMultiplier() {
        return this == HIFUMI ? 2 : 1;
    }

    public String jaName() {
        return jaName;
    }

    public String subtitle() {
        return subtitle;
    }
}

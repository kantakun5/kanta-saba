package dev.fugu.lounge.roulette;

/**
 * European roulette bet categories with exact covered pocket counts and payout multipliers.
 */
public enum RouletteBetType {
    STRAIGHT("ストレート", 1, 36),
    SPLIT("スプリット", 2, 18),
    STREET("ストリート", 3, 12),
    CORNER("コーナー", 4, 9),
    SIX_LINE("シックスライン", 6, 6),
    DOZEN("ダズン", 12, 3),
    COLUMN("コラム", 12, 3),
    EVEN_MONEY("イーブン", 18, 2);

    private final String labelJp;
    private final int coveredCount;
    private final int totalMultiplier;

    RouletteBetType(String labelJp, int coveredCount, int totalMultiplier) {
        this.labelJp = labelJp;
        this.coveredCount = coveredCount;
        this.totalMultiplier = totalMultiplier;
    }

    public String labelJp() {
        return labelJp;
    }

    public int coveredCount() {
        return coveredCount;
    }

    public int totalMultiplier() {
        return totalMultiplier;
    }

    public int netProfitMultiplier() {
        return totalMultiplier - 1;
    }
}

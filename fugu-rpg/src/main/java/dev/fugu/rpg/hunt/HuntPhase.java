package dev.fugu.rpg.hunt;

/** HP 割合で第1 / 第2 / 激怒。境界は「以下」で次へ。 */
public enum HuntPhase {
    ONE("第1形態"),
    TWO("第2形態"),
    THREE("激怒");

    private final String displayJa;

    HuntPhase(String displayJa) {
        this.displayJa = displayJa;
    }

    public String displayJa() {
        return displayJa;
    }

    public int summonCdSeconds() {
        return switch (this) {
            case ONE -> 14;
            case TWO -> 12;
            case THREE -> 10;
        };
    }

    public int waveSize() {
        return switch (this) {
            case ONE -> 4;
            case TWO -> 5;
            case THREE -> 6;
        };
    }

    public int recoverMs() {
        return switch (this) {
            case ONE -> 3_500;
            case TWO -> 2_800;
            case THREE -> 2_000;
        };
    }

    public int stanceSeconds() {
        return switch (this) {
            case ONE -> 8;
            case TWO -> 7;
            case THREE -> 6;
        };
    }

    public static HuntPhase of(double hpFraction) {
        if (hpFraction <= 0.40d) {
            return THREE;
        }
        if (hpFraction <= 0.70d) {
            return TWO;
        }
        return ONE;
    }
}

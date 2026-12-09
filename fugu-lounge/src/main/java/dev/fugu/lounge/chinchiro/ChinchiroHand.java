package dev.fugu.lounge.chinchiro;

import java.util.Arrays;
import java.util.Objects;

/**
 * Evaluated 3-dice Chinchirorin roll with exact comparison and multiplier settlement.
 */
public record ChinchiroHand(
        int d1,
        int d2,
        int d3,
        boolean shonben,
        ChinchiroRank rank,
        int eyeValue) implements Comparable<ChinchiroHand> {

    public ChinchiroHand {
        if (d1 < 1 || d1 > 6 || d2 < 1 || d2 > 6 || d3 < 1 || d3 > 6) {
            throw new IllegalArgumentException("Dice values must be in 1..6: " + d1 + "," + d2 + "," + d3);
        }
        Objects.requireNonNull(rank, "rank");
    }

    public static ChinchiroHand evaluate(int d1, int d2, int d3, boolean shonben) {
        if (d1 < 1 || d1 > 6 || d2 < 1 || d2 > 6 || d3 < 1 || d3 > 6) {
            throw new IllegalArgumentException("Dice values must be in 1..6");
        }
        if (shonben) {
            return new ChinchiroHand(d1, d2, d3, true, ChinchiroRank.SHONBEN, 0);
        }
        int[] s = new int[] {d1, d2, d3};
        Arrays.sort(s);
        int a = s[0];
        int b = s[1];
        int c = s[2];
        if (a == 1 && b == 1 && c == 1) {
            return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.PINZORO, 1);
        }
        if (a == b && b == c) {
            return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.ARASHI, a);
        }
        if (a == 4 && b == 5 && c == 6) {
            return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.SHIGORO, 6);
        }
        if (a == 1 && b == 2 && c == 3) {
            return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.HIFUMI, 0);
        }
        if (a == b) {
            return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.NORMAL, c);
        }
        if (b == c) {
            return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.NORMAL, a);
        }
        return new ChinchiroHand(d1, d2, d3, false, ChinchiroRank.MENASHI, 0);
    }

    @Override
    public int compareTo(ChinchiroHand other) {
        Objects.requireNonNull(other, "other");
        int tierCmp = Integer.compare(this.rank.tier(), other.rank.tier());
        if (tierCmp != 0) {
            return tierCmp;
        }
        return Integer.compare(this.eyeValue, other.eyeValue);
    }

    /**
     * Computes settlement multiplier between {@code this} and {@code other}.
     * Returns {@code 0} on a tie; otherwise {@code max(winner.winMultiplier, loser.losePenaltyMultiplier)}.
     */
    public int settlementMultiplierAgainst(ChinchiroHand other) {
        int cmp = this.compareTo(other);
        if (cmp == 0) {
            return 0;
        }
        ChinchiroHand winner = cmp > 0 ? this : other;
        ChinchiroHand loser = cmp > 0 ? other : this;
        return Math.max(winner.rank.winMultiplier(), loser.rank.losePenaltyMultiplier());
    }

    public String diceText() {
        return shonben ? ("[" + d1 + "-" + d2 + "-外]") : ("[" + d1 + "-" + d2 + "-" + d3 + "]");
    }

    public String displayLabel() {
        return switch (rank) {
            case PINZORO -> "ピンゾロ (5倍！)";
            case ARASHI -> eyeValue + "のアラシ (3倍！)";
            case SHIGORO -> "シゴロ (2倍！)";
            case NORMAL -> "出目「" + eyeValue + "」";
            case MENASHI -> "目なし";
            case SHONBEN -> "ションベン！";
            case HIFUMI -> "ヒフミ (2倍払い)";
        };
    }

    public boolean isHighRank() {
        return rank == ChinchiroRank.PINZORO
                || rank == ChinchiroRank.ARASHI
                || rank == ChinchiroRank.SHIGORO;
    }

    public boolean isBustRank() {
        return rank == ChinchiroRank.HIFUMI || rank == ChinchiroRank.SHONBEN;
    }
}

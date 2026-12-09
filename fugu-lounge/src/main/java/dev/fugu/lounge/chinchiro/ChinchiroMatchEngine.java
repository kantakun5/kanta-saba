package dev.fugu.lounge.chinchiro;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.UUID;

/**
 * Pure, testable 1v1 Chinchirorin match engine (up to 3 rolls per player on MENASHI, 2% shonben).
 */
public final class ChinchiroMatchEngine {
    public static final int MAX_ROLLS_PER_TURN = 3;
    public static final int MAX_MULTIPLIER = 5;
    public static final double SHONBEN_CHANCE = 0.02;

    private static final SecureRandom DEFAULT_RNG = new SecureRandom();

    public record TurnResult(List<ChinchiroHand> rolls, ChinchiroHand finalHand) {
        public TurnResult {
            rolls = List.copyOf(Objects.requireNonNull(rolls, "rolls"));
            Objects.requireNonNull(finalHand, "finalHand");
            if (rolls.isEmpty()) {
                throw new IllegalArgumentException("rolls must not be empty");
            }
        }
    }

    public record DuelOutcome(
            UUID winner,
            UUID loser,
            boolean tie,
            int multiplier,
            long payoutMinor,
            ChinchiroHand challengerHand,
            ChinchiroHand opponentHand) {}

    private ChinchiroMatchEngine() {}

    public static ChinchiroHand rollOnce() {
        return rollOnce(DEFAULT_RNG);
    }

    public static ChinchiroHand rollOnce(Random rng) {
        Objects.requireNonNull(rng, "rng");
        int d1 = 1 + rng.nextInt(6);
        int d2 = 1 + rng.nextInt(6);
        int d3 = 1 + rng.nextInt(6);
        boolean shonben = rng.nextDouble() < SHONBEN_CHANCE;
        return ChinchiroHand.evaluate(d1, d2, d3, shonben);
    }

    public static TurnResult rollTurn() {
        return rollTurn(DEFAULT_RNG);
    }

    public static TurnResult rollTurn(Random rng) {
        Objects.requireNonNull(rng, "rng");
        List<ChinchiroHand> rolls = new ArrayList<>(MAX_ROLLS_PER_TURN);
        ChinchiroHand last = null;
        for (int i = 0; i < MAX_ROLLS_PER_TURN; i++) {
            last = rollOnce(rng);
            rolls.add(last);
            if (last.rank() != ChinchiroRank.MENASHI) {
                break;
            }
        }
        return new TurnResult(rolls, last);
    }

    public static DuelOutcome resolveDuel(
            UUID challenger,
            ChinchiroHand challengerHand,
            UUID opponent,
            ChinchiroHand opponentHand,
            long baseStakeMinor) {
        Objects.requireNonNull(challenger, "challenger");
        Objects.requireNonNull(opponent, "opponent");
        Objects.requireNonNull(challengerHand, "challengerHand");
        Objects.requireNonNull(opponentHand, "opponentHand");
        if (baseStakeMinor < 0L) {
            throw new IllegalArgumentException("baseStakeMinor must be >= 0");
        }
        int cmp = challengerHand.compareTo(opponentHand);
        if (cmp == 0) {
            return new DuelOutcome(null, null, true, 0, 0L, challengerHand, opponentHand);
        }
        UUID winner = cmp > 0 ? challenger : opponent;
        UUID loser = cmp > 0 ? opponent : challenger;
        int mult = challengerHand.settlementMultiplierAgainst(opponentHand);
        long payout = Math.multiplyExact(baseStakeMinor, (long) mult);
        return new DuelOutcome(winner, loser, false, mult, payout, challengerHand, opponentHand);
    }
}

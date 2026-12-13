package dev.fugu.lounge.cointoss;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Pure, deterministic-testable state machine for a 1v1 Coin Toss duel (BO1 or BO3).
 * Uses {@link SecureRandom#nextBoolean()} by default for strict 50/50 fairness.
 */
public final class CoinTossMatchEngine {
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    public record RoundOutcome(
            int roundNumber,
            CoinSide landedSide,
            UUID roundWinner,
            int challengerWins,
            int opponentWins,
            boolean matchFinished,
            UUID matchWinner) {}

    private final UUID matchId;
    private final UUID challenger;
    private final UUID opponent;
    private final CoinSide challengerSide;
    private final CoinTossFormat format;
    private final long stakeMinor;
    private final BooleanSupplier headsSupplier;

    private final List<CoinSide> history = new ArrayList<>();
    private int challengerWins;
    private int opponentWins;
    private UUID winner;

    public CoinTossMatchEngine(
            UUID matchId,
            UUID challenger,
            UUID opponent,
            CoinSide challengerSide,
            CoinTossFormat format,
            long stakeMinor) {
        this(matchId, challenger, opponent, challengerSide, format, stakeMinor, SECURE_RANDOM::nextBoolean);
    }

    public CoinTossMatchEngine(
            UUID matchId,
            UUID challenger,
            UUID opponent,
            CoinSide challengerSide,
            CoinTossFormat format,
            long stakeMinor,
            BooleanSupplier headsSupplier) {
        this.matchId = Objects.requireNonNull(matchId, "matchId");
        this.challenger = Objects.requireNonNull(challenger, "challenger");
        this.opponent = Objects.requireNonNull(opponent, "opponent");
        if (challenger.equals(opponent)) {
            throw new IllegalArgumentException("challenger and opponent must be distinct");
        }
        this.challengerSide = Objects.requireNonNull(challengerSide, "challengerSide");
        this.format = Objects.requireNonNull(format, "format");
        if (stakeMinor < 0L) {
            throw new IllegalArgumentException("stakeMinor must be >= 0");
        }
        this.stakeMinor = stakeMinor;
        this.headsSupplier = Objects.requireNonNull(headsSupplier, "headsSupplier");
    }

    public UUID matchId() {
        return matchId;
    }

    public UUID challenger() {
        return challenger;
    }

    public UUID opponent() {
        return opponent;
    }

    public CoinSide challengerSide() {
        return challengerSide;
    }

    public CoinSide opponentSide() {
        return challengerSide.opposite();
    }

    public CoinTossFormat format() {
        return format;
    }

    public long stakeMinor() {
        return stakeMinor;
    }

    public int challengerWins() {
        return challengerWins;
    }

    public int opponentWins() {
        return opponentWins;
    }

    public int completedRounds() {
        return history.size();
    }

    public List<CoinSide> history() {
        return Collections.unmodifiableList(history);
    }

    public boolean isFinished() {
        return winner != null;
    }

    public UUID winner() {
        return winner;
    }

    public UUID loser() {
        if (winner == null) {
            return null;
        }
        return winner.equals(challenger) ? opponent : challenger;
    }

    /**
     * Flips one round and advances match score. Throws if already finished.
     */
    public RoundOutcome flipNextRound() {
        if (winner != null) {
            throw new IllegalStateException("match already finished");
        }
        CoinSide landed = headsSupplier.getAsBoolean() ? CoinSide.HEADS : CoinSide.TAILS;
        history.add(landed);
        UUID roundWinner;
        if (landed == challengerSide) {
            challengerWins++;
            roundWinner = challenger;
        } else {
            opponentWins++;
            roundWinner = opponent;
        }
        if (challengerWins >= format.winsRequired()) {
            winner = challenger;
        } else if (opponentWins >= format.winsRequired()) {
            winner = opponent;
        }
        return new RoundOutcome(
                history.size(),
                landed,
                roundWinner,
                challengerWins,
                opponentWins,
                winner != null,
                winner);
    }

    /**
     * Pure 50/50 single flip helper for solo practice tosses.
     */
    public static CoinSide flipSingle() {
        return SECURE_RANDOM.nextBoolean() ? CoinSide.HEADS : CoinSide.TAILS;
    }
}

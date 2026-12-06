package dev.fugu.lounge.core;

import dev.fugu.lounge.core.DartboardScoring.HitResult;
import dev.fugu.lounge.core.DartboardScoring.Ring;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure-Java darts state machine supporting 501 (with double-out toggle), 301, Count-Up (8R), and Cricket.
 */
public final class DartRules {
    public static final int[] CRICKET_TARGETS = {20, 19, 18, 17, 16, 15, 25};
    public static final int COUNT_UP_ROUNDS = 8;
    public static final int DARTS_PER_TURN = 3;

    public enum Mode {
        X01_501("501", 501),
        X01_301("301", 301),
        COUNT_UP("カウントアップ", 0),
        CRICKET("クリケット", 0);

        private final String displayName;
        private final int startingScore;

        Mode(String displayName, int startingScore) {
            this.displayName = displayName;
            this.startingScore = startingScore;
        }

        public String displayName() {
            return displayName;
        }

        public int startingScore() {
            return startingScore;
        }
    }

    public record ThrowOutcome(
            UUID player,
            HitResult hit,
            boolean busted,
            boolean won,
            boolean draw,
            boolean turnEnded,
            String callout,
            int newScore,
            int roundNumber,
            int dartInTurn) {}

    private final Mode mode;
    private final List<UUID> players;
    private final boolean doubleOut;
    private final int[] scores;
    private final int[] bestRoundScores;
    private final int[][] cricketMarks;
    private final int[] totalDartsThrown;
    private final int[] oneEighties;
    private final int[] bullsHit;

    private int activePlayerIndex;
    private int currentRound = 1;
    private int dartInTurn = 0;
    private int roundStartScore;
    private int turnPoints;
    private final List<HitResult> turnHits = new ArrayList<>(DARTS_PER_TURN);
    private String lastCallout = "";
    private boolean finished;
    private boolean draw;
    private UUID winner;

    public DartRules(Mode mode, List<UUID> players, boolean doubleOut) {
        this.mode = Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(players, "players");
        if (players.isEmpty() || players.size() > 4) {
            throw new IllegalArgumentException("players must be 1..4");
        }
        for (UUID p : players) {
            Objects.requireNonNull(p, "player");
        }
        this.players = List.copyOf(players);
        this.doubleOut = doubleOut;
        int count = players.size();
        this.scores = new int[count];
        Arrays.fill(this.scores, mode.startingScore());
        this.bestRoundScores = new int[count];
        this.cricketMarks = new int[count][CRICKET_TARGETS.length];
        this.totalDartsThrown = new int[count];
        this.oneEighties = new int[count];
        this.bullsHit = new int[count];
        this.roundStartScore = this.scores[0];
    }

    public Mode mode() {
        return mode;
    }

    public List<UUID> players() {
        return players;
    }

    public boolean isDoubleOut() {
        return doubleOut;
    }

    public int activePlayerIndex() {
        return activePlayerIndex;
    }

    public UUID activePlayer() {
        return players.get(activePlayerIndex);
    }

    public int currentRound() {
        return currentRound;
    }

    public int dartInTurn() {
        return dartInTurn;
    }

    public int dartsRemainingInTurn() {
        return DARTS_PER_TURN - dartInTurn;
    }

    public int score(int playerIndex) {
        return scores[playerIndex];
    }

    public int bestRoundScore(int playerIndex) {
        return bestRoundScores[playerIndex];
    }

    public int cricketMarks(int playerIndex, int targetIndex) {
        return cricketMarks[playerIndex][targetIndex];
    }

    public int totalDartsThrown(int playerIndex) {
        return totalDartsThrown[playerIndex];
    }

    public int oneEighties(int playerIndex) {
        return oneEighties[playerIndex];
    }

    public int bullsHit(int playerIndex) {
        return bullsHit[playerIndex];
    }

    public List<HitResult> currentTurnHits() {
        return Collections.unmodifiableList(turnHits);
    }

    public String lastCallout() {
        return lastCallout;
    }

    public boolean isFinished() {
        return finished;
    }

    public boolean isDraw() {
        return draw;
    }

    public UUID winner() {
        return winner;
    }

    /** Records a single dart hit and advances turn/round/win state. */
    public ThrowOutcome recordThrow(HitResult hit) {
        Objects.requireNonNull(hit, "hit");
        if (finished) {
            return new ThrowOutcome(
                    activePlayer(), hit, false, winner != null, draw, true, lastCallout, scores[activePlayerIndex], currentRound, dartInTurn);
        }

        int pIdx = activePlayerIndex;
        UUID shooter = players.get(pIdx);
        int roundAtThrow = currentRound;
        if (dartInTurn == 0) {
            roundStartScore = scores[pIdx];
            turnPoints = 0;
            turnHits.clear();
        }

        dartInTurn++;
        totalDartsThrown[pIdx]++;
        turnHits.add(hit);
        if (hit.isBull()) {
            bullsHit[pIdx]++;
        }

        return switch (mode) {
            case X01_501, X01_301 -> handleX01Throw(pIdx, shooter, hit, roundAtThrow);
            case COUNT_UP -> handleCountUpThrow(pIdx, shooter, hit, roundAtThrow);
            case CRICKET -> handleCricketThrow(pIdx, shooter, hit, roundAtThrow);
        };
    }

    private ThrowOutcome handleX01Throw(int pIdx, UUID shooter, HitResult hit, int roundAtThrow) {
        int nextScore = scores[pIdx] - hit.points();
        boolean bust = nextScore < 0
                || (doubleOut && nextScore == 1)
                || (doubleOut && nextScore == 0 && !hit.isDoubleFinish());

        if (bust) {
            scores[pIdx] = roundStartScore;
            lastCallout = "BUST!";
            int dartNum = dartInTurn;
            advanceTurn();
            return new ThrowOutcome(
                    shooter, hit, true, false, false, true, "BUST!", scores[pIdx], roundAtThrow, dartNum);
        }

        scores[pIdx] = nextScore;
        turnPoints += hit.points();

        if (nextScore == 0) {
            finished = true;
            winner = shooter;
            lastCallout = "CHECKOUT!";
            if (turnPoints == 180) {
                oneEighties[pIdx]++;
            }
            return new ThrowOutcome(
                    shooter, hit, false, true, false, true, "CHECKOUT!", 0, roundAtThrow, dartInTurn);
        }

        boolean turnEnded = dartInTurn >= DARTS_PER_TURN;
        String callout = "";
        if (turnEnded) {
            callout = detectTurnCallout(pIdx);
            bestRoundScores[pIdx] = Math.max(bestRoundScores[pIdx], turnPoints);
            advanceTurn();
        }
        lastCallout = callout;
        return new ThrowOutcome(
                shooter, hit, false, false, false, turnEnded, callout, scores[pIdx], roundAtThrow, turnEnded ? DARTS_PER_TURN : dartInTurn);
    }

    private ThrowOutcome handleCountUpThrow(int pIdx, UUID shooter, HitResult hit, int roundAtThrow) {
        scores[pIdx] += hit.points();
        turnPoints += hit.points();
        boolean turnEnded = dartInTurn >= DARTS_PER_TURN;
        String callout = "";
        if (turnEnded) {
            callout = detectTurnCallout(pIdx);
            bestRoundScores[pIdx] = Math.max(bestRoundScores[pIdx], turnPoints);
            boolean isLastPlayer = (pIdx == players.size() - 1);
            if (currentRound >= COUNT_UP_ROUNDS && isLastPlayer) {
                resolveCountUpWinner();
                if (callout.isEmpty()) {
                    callout = draw ? "DRAW!" : "FINISH!";
                }
                lastCallout = callout;
                return new ThrowOutcome(
                        shooter, hit, false, !draw, draw, true, callout, scores[pIdx], roundAtThrow, DARTS_PER_TURN);
            }
            advanceTurn();
        }
        lastCallout = callout;
        return new ThrowOutcome(
                shooter, hit, false, false, false, turnEnded, callout, scores[pIdx], roundAtThrow, turnEnded ? DARTS_PER_TURN : dartInTurn);
    }

    private void resolveCountUpWinner() {
        finished = true;
        int bestIdx = 0;
        boolean tie = false;
        for (int i = 1; i < players.size(); i++) {
            int cmp = Integer.compare(scores[i], scores[bestIdx]);
            if (cmp == 0) {
                cmp = Integer.compare(bestRoundScores[i], bestRoundScores[bestIdx]);
            }
            if (cmp > 0) {
                bestIdx = i;
                tie = false;
            } else if (cmp == 0) {
                tie = true;
            }
        }
        if (tie && players.size() > 1) {
            draw = true;
            winner = null;
        } else {
            draw = false;
            winner = players.get(bestIdx);
        }
    }

    private ThrowOutcome handleCricketThrow(int pIdx, UUID shooter, HitResult hit, int roundAtThrow) {
        int targetIdx = cricketTargetIndex(hit.sector());
        if (targetIdx >= 0 && hit.ring() != Ring.MISS) {
            int marksToAdd = hit.sector() == 25
                    ? (hit.ring() == Ring.INNER_BULL ? 2 : 1)
                    : hit.multiplier();
            int currentMarks = cricketMarks[pIdx][targetIdx];
            int total = currentMarks + marksToAdd;
            int overflow = Math.max(0, total - 3);
            cricketMarks[pIdx][targetIdx] = Math.min(3, total);
            if (overflow > 0 && anyOpponentOpen(pIdx, targetIdx)) {
                int added = overflow * hit.sector();
                scores[pIdx] += added;
                turnPoints += added;
            }
        }

        if (hasClosedAllCricket(pIdx) && hasHighestOrTiedScore(pIdx)) {
            finished = true;
            winner = shooter;
            lastCallout = "CHECKOUT!";
            return new ThrowOutcome(
                    shooter, hit, false, true, false, true, "CHECKOUT!", scores[pIdx], roundAtThrow, dartInTurn);
        }

        boolean turnEnded = dartInTurn >= DARTS_PER_TURN;
        String callout = "";
        if (turnEnded) {
            callout = detectTurnCallout(pIdx);
            bestRoundScores[pIdx] = Math.max(bestRoundScores[pIdx], turnPoints);
            advanceTurn();
        }
        lastCallout = callout;
        return new ThrowOutcome(
                shooter, hit, false, false, false, turnEnded, callout, scores[pIdx], roundAtThrow, turnEnded ? DARTS_PER_TURN : dartInTurn);
    }

    private String detectTurnCallout(int pIdx) {
        if (turnHits.size() == DARTS_PER_TURN) {
            boolean allBulls = true;
            for (HitResult h : turnHits) {
                if (!h.isBull()) {
                    allBulls = false;
                    break;
                }
            }
            if (allBulls) {
                return "HAT TRICK!";
            }
        }
        if (turnPoints == 180) {
            oneEighties[pIdx]++;
            return "TON 80!";
        }
        if (turnPoints >= 150) {
            return "HIGH TON!";
        }
        if (turnPoints >= 100) {
            return "LOW TON!";
        }
        return "";
    }

    private boolean anyOpponentOpen(int pIdx, int targetIdx) {
        if (players.size() <= 1) {
            return false;
        }
        for (int i = 0; i < players.size(); i++) {
            if (i != pIdx && cricketMarks[i][targetIdx] < 3) {
                return true;
            }
        }
        return false;
    }

    private boolean hasClosedAllCricket(int pIdx) {
        for (int m : cricketMarks[pIdx]) {
            if (m < 3) {
                return false;
            }
        }
        return true;
    }

    private boolean hasHighestOrTiedScore(int pIdx) {
        for (int i = 0; i < players.size(); i++) {
            if (i != pIdx && scores[i] > scores[pIdx]) {
                return false;
            }
        }
        return true;
    }

    private static int cricketTargetIndex(int sector) {
        for (int i = 0; i < CRICKET_TARGETS.length; i++) {
            if (CRICKET_TARGETS[i] == sector) {
                return i;
            }
        }
        return -1;
    }

    private void advanceTurn() {
        dartInTurn = 0;
        activePlayerIndex++;
        if (activePlayerIndex >= players.size()) {
            activePlayerIndex = 0;
            currentRound++;
        }
        roundStartScore = scores[activePlayerIndex];
    }
}

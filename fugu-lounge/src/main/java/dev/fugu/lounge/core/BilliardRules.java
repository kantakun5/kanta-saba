package dev.fugu.lounge.core;

import dev.fugu.lounge.core.BilliardPhysics.BallState;
import dev.fugu.lounge.core.BilliardPhysics.ShotTelemetry;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java billiard rules state machine supporting 8-Ball, 9-Ball, and Practice.
 */
public final class BilliardRules {
    public enum Mode {
        EIGHT_BALL("8ボール"),
        NINE_BALL("9ボール"),
        PRACTICE("フリー練習");

        private final String displayName;

        Mode(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public enum Group {
        OPEN("オープン"),
        SOLIDS("ソリッド (1〜7)"),
        STRIPES("ストライプ (9〜15)");

        private final String displayName;

        Group(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public boolean containsBall(int id) {
            return switch (this) {
                case SOLIDS -> id >= 1 && id <= 7;
                case STRIPES -> id >= 9 && id <= 15;
                case OPEN -> id != 0 && id != 8;
            };
        }

        public Group opposite() {
            return switch (this) {
                case SOLIDS -> STRIPES;
                case STRIPES -> SOLIDS;
                case OPEN -> OPEN;
            };
        }
    }

    private final Mode mode;
    private final List<UUID> players;
    private int activeTurnIndex;
    private boolean breakShot;
    private final Group[] tableGroups;
    private boolean ballInHand;
    private boolean kitchenOnly;
    private final int[] consecutiveFouls;
    private boolean finished;
    private UUID winner;
    private String endReason = "";
    private String lastTurnSummary = "ブレイクショット";
    private final List<Integer> ballsToRespot = new ArrayList<>();

    public BilliardRules(Mode mode, List<UUID> players) {
        this.mode = Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(players, "players");
        if (players.isEmpty() || players.size() > 2) {
            throw new IllegalArgumentException("players must have 1 or 2 entries");
        }
        for (UUID p : players) {
            Objects.requireNonNull(p, "player");
        }
        this.players = List.copyOf(players);
        this.activeTurnIndex = 0;
        this.breakShot = true;
        this.tableGroups = new Group[] {Group.OPEN, Group.OPEN};
        this.ballInHand = false;
        this.kitchenOnly = false;
        this.consecutiveFouls = new int[2];
    }

    public Mode mode() {
        return mode;
    }

    public List<UUID> players() {
        return players;
    }

    public int activeTurnIndex() {
        return activeTurnIndex;
    }

    public UUID activePlayer() {
        return players.get(activeTurnIndex);
    }

    public UUID opponentPlayer() {
        return players.size() == 2 ? players.get(1 - activeTurnIndex) : null;
    }

    public boolean isBreakShot() {
        return breakShot;
    }

    public Group groupForPlayer(int playerIndex) {
        return tableGroups[playerIndex];
    }

    public Group activeGroup() {
        return tableGroups[activeTurnIndex];
    }

    public boolean isBallInHand() {
        return ballInHand;
    }

    public boolean isKitchenOnly() {
        return kitchenOnly;
    }

    public int consecutiveFouls(int playerIndex) {
        return consecutiveFouls[playerIndex];
    }

    public boolean isFinished() {
        return finished;
    }

    public UUID winner() {
        return winner;
    }

    public String endReason() {
        return endReason;
    }

    public String lastTurnSummary() {
        return lastTurnSummary;
    }

    public List<Integer> ballsToRespot() {
        return Collections.unmodifiableList(ballsToRespot);
    }

    public void clearBallInHand() {
        this.ballInHand = false;
        this.kitchenOnly = false;
    }

    public void clearBallsToRespot() {
        this.ballsToRespot.clear();
    }

    /** Evaluates the completed shot and updates turn, groups, fouls, respots, and win/loss. */
    public void evaluateShot(ShotTelemetry telemetry, List<BallState> remainingBalls) {
        Objects.requireNonNull(telemetry, "telemetry");
        Objects.requireNonNull(remainingBalls, "remainingBalls");
        if (finished) {
            return;
        }
        ballsToRespot.clear();
        ballInHand = false;
        kitchenOnly = false;

        switch (mode) {
            case EIGHT_BALL -> evaluateEightBall(telemetry, remainingBalls);
            case NINE_BALL -> evaluateNineBall(telemetry, remainingBalls);
            case PRACTICE -> evaluatePractice(telemetry);
        }
    }

    private void evaluateEightBall(ShotTelemetry telemetry, List<BallState> remainingBalls) {
        List<Integer> pocketed = telemetry.pocketedBallIds();
        boolean scratched = pocketed.contains(0);
        boolean eightPocketed = pocketed.contains(8);
        List<Integer> objectPocketed = new ArrayList<>();
        for (int id : pocketed) {
            if (id != 0 && id != 8) {
                objectPocketed.add(id);
            }
        }

        if (breakShot) {
            breakShot = false;
            if (eightPocketed) {
                if (scratched) {
                    finishLoss("ブレイクでスクラッチ＋8番イン");
                    return;
                }
                ballsToRespot.add(8);
                if (!objectPocketed.isEmpty()) {
                    lastTurnSummary = "ブレイク成功（8番リスポット・続行）";
                } else {
                    advanceTurn();
                    lastTurnSummary = "ブレイクで8番リスポット・交代";
                }
                return;
            }

            boolean breakFoul = scratched
                    || telemetry.firstHitBallId() == -1
                    || (objectPocketed.isEmpty() && !telemetry.hitCushionAfterContact());
            if (breakFoul) {
                ballInHand = true;
                kitchenOnly = true;
                advanceTurn();
                lastTurnSummary = scratched ? "ブレイクスクラッチ（キッチン内フリーボール）" : "ブレイクファウル（キッチン内フリーボール）";
                return;
            }
            if (!objectPocketed.isEmpty()) {
                lastTurnSummary = "ブレイク成功！テーブルはまだオープン";
            } else {
                advanceTurn();
                lastTurnSummary = "ブレイク完了・交代";
            }
            return;
        }

        Group currentGroup = tableGroups[activeTurnIndex];
        Set<Integer> remainingBefore = activeObjectIdsBeforeShot(remainingBalls, pocketed);
        boolean hadOwnGroupBefore = hasGroupBalls(remainingBefore, currentGroup);

        boolean wrongFirstHit = false;
        int firstHit = telemetry.firstHitBallId();
        if (firstHit <= 0) {
            wrongFirstHit = true;
        } else if (currentGroup == Group.OPEN) {
            wrongFirstHit = (firstHit == 8);
        } else if (hadOwnGroupBefore) {
            wrongFirstHit = !currentGroup.containsBall(firstHit);
        } else {
            wrongFirstHit = (firstHit != 8);
        }

        boolean noRailOrPocket = pocketed.isEmpty() && !telemetry.hitCushionAfterContact();
        boolean foul = scratched || wrongFirstHit || noRailOrPocket;

        if (eightPocketed) {
            if (currentGroup == Group.OPEN || hadOwnGroupBefore) {
                finishLoss("8番を早期に落としたため敗北");
                return;
            }
            if (foul) {
                finishLoss("8番ショットでのファウルにより敗北");
                return;
            }
            finishWin("8番を合法的にポケット！勝利");
            return;
        }

        if (foul) {
            ballInHand = true;
            kitchenOnly = false;
            advanceTurn();
            lastTurnSummary = scratched ? "スクラッチ（フリーボール）" : "ファウル（フリーボール）";
            return;
        }

        if (currentGroup == Group.OPEN) {
            if (!objectPocketed.isEmpty()) {
                int firstObj = objectPocketed.get(0);
                Group assigned = firstObj <= 7 ? Group.SOLIDS : Group.STRIPES;
                tableGroups[activeTurnIndex] = assigned;
                tableGroups[1 - activeTurnIndex] = assigned.opposite();
                lastTurnSummary = assigned.displayName() + " 確定・続行";
            } else {
                advanceTurn();
                lastTurnSummary = "ノーポット・交代（オープン）";
            }
            return;
        }

        boolean pocketedOwn = false;
        for (int id : objectPocketed) {
            if (currentGroup.containsBall(id)) {
                pocketedOwn = true;
                break;
            }
        }
        if (pocketedOwn) {
            lastTurnSummary = "ナイスショット！続行";
        } else {
            advanceTurn();
            lastTurnSummary = "交代";
        }
    }

    private void evaluateNineBall(ShotTelemetry telemetry, List<BallState> remainingBalls) {
        breakShot = false;
        List<Integer> pocketed = telemetry.pocketedBallIds();
        boolean scratched = pocketed.contains(0);
        boolean ninePocketed = pocketed.contains(9);

        Set<Integer> remainingBefore = activeObjectIdsBeforeShot(remainingBalls, pocketed);
        int lowestBall = Integer.MAX_VALUE;
        for (int id : remainingBefore) {
            if (id >= 1 && id <= 9 && id < lowestBall) {
                lowestBall = id;
            }
        }

        boolean wrongFirstHit = lowestBall != Integer.MAX_VALUE && telemetry.firstHitBallId() != lowestBall;
        boolean noObjectPocketed = true;
        for (int id : pocketed) {
            if (id >= 1 && id <= 9) {
                noObjectPocketed = false;
                break;
            }
        }
        boolean noRailOrPocket = noObjectPocketed && !telemetry.hitCushionAfterContact();
        boolean foul = scratched || wrongFirstHit || noRailOrPocket;

        if (foul) {
            consecutiveFouls[activeTurnIndex]++;
            if (ninePocketed) {
                ballsToRespot.add(9);
            }
            if (consecutiveFouls[activeTurnIndex] >= 3) {
                finishLoss("3連続ファウルにより敗北");
                return;
            }
            ballInHand = true;
            kitchenOnly = false;
            advanceTurn();
            lastTurnSummary = scratched ? "スクラッチ（フリーボール）" : "ファウル（フリーボール）";
            return;
        }

        consecutiveFouls[activeTurnIndex] = 0;
        if (ninePocketed) {
            finishWin("9番を合法的にポケット！勝利");
            return;
        }
        if (!noObjectPocketed) {
            lastTurnSummary = "ナイスショット！続行";
        } else {
            advanceTurn();
            lastTurnSummary = "交代";
        }
    }

    private void evaluatePractice(ShotTelemetry telemetry) {
        breakShot = false;
        if (telemetry.pocketedBallIds().contains(0)) {
            ballInHand = true;
            kitchenOnly = false;
            lastTurnSummary = "スクラッチ（手球再配置）";
        } else if (!telemetry.pocketedBallIds().isEmpty()) {
            lastTurnSummary = "ナイスショット！";
        } else {
            if (players.size() == 2) {
                advanceTurn();
            }
            lastTurnSummary = "ショット完了";
        }
    }

    private static Set<Integer> activeObjectIdsBeforeShot(List<BallState> remainingBalls, List<Integer> pocketed) {
        Set<Integer> ids = new HashSet<>();
        for (BallState b : remainingBalls) {
            if (!b.pocketed() && b.id() != 0) {
                ids.add(b.id());
            }
        }
        for (int id : pocketed) {
            if (id != 0) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static boolean hasGroupBalls(Set<Integer> ids, Group group) {
        if (group == Group.OPEN) {
            return !ids.isEmpty();
        }
        for (int id : ids) {
            if (group.containsBall(id)) {
                return true;
            }
        }
        return false;
    }

    private void advanceTurn() {
        if (players.size() == 2) {
            activeTurnIndex = 1 - activeTurnIndex;
        }
    }

    private void finishWin(String reason) {
        this.finished = true;
        this.winner = activePlayer();
        this.endReason = reason;
        this.lastTurnSummary = reason;
    }

    private void finishLoss(String reason) {
        this.finished = true;
        this.winner = players.size() == 2 ? opponentPlayer() : null;
        this.endReason = reason;
        this.lastTurnSummary = reason;
    }
}

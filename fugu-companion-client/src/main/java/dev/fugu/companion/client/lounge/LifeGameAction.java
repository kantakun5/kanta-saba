package dev.fugu.companion.client.lounge;

/**
 * Immutable client-to-server action encoded onto {@code fugu:lounge_life_c2s} ({@code FLB1} v1).
 */
public record LifeGameAction(
        int actionId,
        String installId,
        long matchGeneration,
        long expectedStateVersion,
        long expectedTurnSeq,
        int screenGeneration,
        int intArg,
        String strArg) {

    public static final int MAX_STR_CHARS = 512;

    public static final int ACT_JOIN_SEAT = 1;
    public static final int ACT_LEAVE_SEAT = 2;
    public static final int ACT_ADD_BOT = 3;
    public static final int ACT_REMOVE_BOT = 4;
    public static final int ACT_SET_COURSE = 5;
    public static final int ACT_SET_RATE_TIER = 6;
    public static final int ACT_READY_TOGGLE = 7;
    public static final int ACT_START_MATCH = 8;
    public static final int ACT_SPIN_WHEEL = 9;
    public static final int ACT_CHOOSE_BRANCH = 10;
    public static final int ACT_CHOOSE_OPTION = 11;
    public static final int ACT_GOAL_PREDICT_HIGH_LOW = 12;
    public static final int ACT_TOGGLE_FAST_BOT = 13;
    public static final int ACT_FORFEIT_MATCH = 14;
    public static final int ACT_CLOSE_UI = 15;

    public static final int MIN_ACTION_ID = ACT_JOIN_SEAT;
    public static final int MAX_ACTION_ID = ACT_CLOSE_UI;

    public LifeGameAction {
        installId = installId == null ? "" : installId.trim();
        strArg = strArg == null ? "" : strArg.trim();
    }

    public boolean isValid() {
        if (actionId < MIN_ACTION_ID || actionId > MAX_ACTION_ID) {
            return false;
        }
        if (installId.length() > MAX_STR_CHARS || strArg.length() > MAX_STR_CHARS) {
            return false;
        }
        return switch (actionId) {
            case ACT_JOIN_SEAT -> intArg >= -1 && intArg <= 5;
            case ACT_ADD_BOT -> intArg >= 0 && intArg <= 2;
            case ACT_REMOVE_BOT -> intArg >= 0 && intArg <= 5;
            case ACT_SET_COURSE -> intArg == 0 || intArg == 1;
            case ACT_SET_RATE_TIER -> intArg >= 0 && intArg <= 4;
            case ACT_CHOOSE_BRANCH -> intArg >= 0 || !strArg.isEmpty();
            case ACT_CHOOSE_OPTION -> intArg >= 0;
            case ACT_GOAL_PREDICT_HIGH_LOW -> intArg == 0 || intArg == 1;
            default -> true;
        };
    }

    public static LifeGameAction joinSeat(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int preferredSeat) {
        return new LifeGameAction(
                ACT_JOIN_SEAT,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                preferredSeat,
                "");
    }

    public static LifeGameAction leaveSeat(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_LEAVE_SEAT,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }

    public static LifeGameAction addBot(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int personalityOrdinal) {
        return new LifeGameAction(
                ACT_ADD_BOT,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                personalityOrdinal,
                "");
    }

    public static LifeGameAction removeBot(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int seatIndex) {
        return new LifeGameAction(
                ACT_REMOVE_BOT,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                seatIndex,
                "");
    }

    public static LifeGameAction setCourse(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int courseIndex) {
        return new LifeGameAction(
                ACT_SET_COURSE,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                courseIndex,
                "");
    }

    public static LifeGameAction setRateTier(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int rateTier) {
        return new LifeGameAction(
                ACT_SET_RATE_TIER,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                rateTier,
                "");
    }

    public static LifeGameAction readyToggle(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_READY_TOGGLE,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }

    public static LifeGameAction startMatch(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_START_MATCH,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }

    public static LifeGameAction spinWheel(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_SPIN_WHEEL,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }

    public static LifeGameAction chooseBranch(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int optionIndex,
            String nextNodeId) {
        return new LifeGameAction(
                ACT_CHOOSE_BRANCH,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                optionIndex,
                nextNodeId);
    }

    public static LifeGameAction chooseOption(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            int optionIndex) {
        return new LifeGameAction(
                ACT_CHOOSE_OPTION,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                optionIndex,
                "");
    }

    public static LifeGameAction goalPredictHighLow(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration,
            boolean high) {
        return new LifeGameAction(
                ACT_GOAL_PREDICT_HIGH_LOW,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                high ? 1 : 0,
                "");
    }

    public static LifeGameAction toggleFastBot(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_TOGGLE_FAST_BOT,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }

    public static LifeGameAction forfeitMatch(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_FORFEIT_MATCH,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }

    public static LifeGameAction closeUi(
            String installId,
            long matchGeneration,
            long expectedStateVersion,
            long expectedTurnSeq,
            int screenGeneration) {
        return new LifeGameAction(
                ACT_CLOSE_UI,
                installId,
                matchGeneration,
                expectedStateVersion,
                expectedTurnSeq,
                screenGeneration,
                0,
                "");
    }
}

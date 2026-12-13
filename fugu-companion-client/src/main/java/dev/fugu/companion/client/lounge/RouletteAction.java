package dev.fugu.companion.client.lounge;

import java.util.Locale;
import java.util.Set;

/**
 * Immutable client-to-server action encoded onto {@code fugu:lounge_roulette_c2s} ({@code FLC1} v1).
 */
public record RouletteAction(
        String installId, String actionType, String strArg, int intArg, long longArg) {

    public static final int MAX_STR_CHARS = 128;

    public static final String ACT_PLACE_BET = "PLACE_BET";
    public static final String ACT_REMOVE_BET = "REMOVE_BET";
    public static final String ACT_UNDO_BET = "UNDO_BET";
    public static final String ACT_CLEAR_BETS = "CLEAR_BETS";
    public static final String ACT_REBET = "REBET";
    public static final String ACT_DOUBLE_BETS = "DOUBLE_BETS";
    public static final String ACT_SET_MODE = "SET_MODE";
    public static final String ACT_RESET_PRACTICE_CHIPS = "RESET_PRACTICE_CHIPS";
    public static final String ACT_SPIN = "SPIN";
    public static final String ACT_OPEN_LAUNCHER = "OPEN_LAUNCHER";
    public static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    public static final String ACT_LEAVE_TABLE = "LEAVE_TABLE";
    public static final String ACT_CLOSE = "CLOSE";

    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    ACT_PLACE_BET,
                    ACT_REMOVE_BET,
                    ACT_UNDO_BET,
                    ACT_CLEAR_BETS,
                    ACT_REBET,
                    ACT_DOUBLE_BETS,
                    ACT_SET_MODE,
                    ACT_RESET_PRACTICE_CHIPS,
                    ACT_SPIN,
                    ACT_OPEN_LAUNCHER,
                    ACT_OPEN_CLASSIC,
                    ACT_LEAVE_TABLE,
                    ACT_CLOSE);

    public RouletteAction {
        installId = installId == null ? "" : installId.trim();
        actionType = actionType == null ? "" : actionType.trim().toUpperCase(Locale.ROOT);
        strArg = strArg == null ? "" : strArg.trim();
    }

    public boolean isValid() {
        if (!VALID_ACTION_TYPES.contains(actionType)) {
            return false;
        }
        if (installId.length() > MAX_STR_CHARS || strArg.length() > MAX_STR_CHARS) {
            return false;
        }
        return switch (actionType) {
            case ACT_PLACE_BET -> !strArg.isBlank() && longArg > 0L;
            case ACT_REMOVE_BET -> !strArg.isBlank() && longArg >= 0L;
            case ACT_SET_MODE -> intArg == 0 || intArg == 1;
            default -> true;
        };
    }

    public static RouletteAction placeBet(String installId, String spotId, long amountUnits) {
        return new RouletteAction(installId, ACT_PLACE_BET, spotId, 0, amountUnits);
    }

    public static RouletteAction removeBet(String installId, String spotId) {
        return new RouletteAction(installId, ACT_REMOVE_BET, spotId, 0, 0L);
    }

    public static RouletteAction removeBet(String installId, String spotId, long amountUnits) {
        return new RouletteAction(installId, ACT_REMOVE_BET, spotId, 0, amountUnits);
    }

    public static RouletteAction undoBet(String installId) {
        return new RouletteAction(installId, ACT_UNDO_BET, "", 0, 0L);
    }

    public static RouletteAction clearBets(String installId) {
        return new RouletteAction(installId, ACT_CLEAR_BETS, "", 0, 0L);
    }

    public static RouletteAction rebet(String installId) {
        return new RouletteAction(installId, ACT_REBET, "", 0, 0L);
    }

    public static RouletteAction doubleBets(String installId) {
        return new RouletteAction(installId, ACT_DOUBLE_BETS, "", 0, 0L);
    }

    public static RouletteAction setMode(String installId, boolean practiceMode) {
        return new RouletteAction(installId, ACT_SET_MODE, "", practiceMode ? 1 : 0, 0L);
    }

    public static RouletteAction setMode(String installId, int mode) {
        return new RouletteAction(installId, ACT_SET_MODE, "", mode, 0L);
    }

    public static RouletteAction resetPracticeChips(String installId) {
        return new RouletteAction(installId, ACT_RESET_PRACTICE_CHIPS, "", 0, 0L);
    }

    public static RouletteAction spin(String installId) {
        return new RouletteAction(installId, ACT_SPIN, "", 0, 0L);
    }

    public static RouletteAction openLauncher(String installId) {
        return new RouletteAction(installId, ACT_OPEN_LAUNCHER, "", 0, 0L);
    }

    public static RouletteAction openClassic(String installId) {
        return new RouletteAction(installId, ACT_OPEN_CLASSIC, "", 0, 0L);
    }

    public static RouletteAction leaveTable(String installId) {
        return new RouletteAction(installId, ACT_LEAVE_TABLE, "", 0, 0L);
    }

    public static RouletteAction close(String installId) {
        return new RouletteAction(installId, ACT_CLOSE, "", 0, 0L);
    }

    /**
     * CLOSE carrying the screen generation (snapshot {@code statusBannerSeq}) in {@code longArg}
     * so the server can correlate the unsubscribe with the screen generation. Wire-compatible:
     * {@code longArg} already exists on {@code FLC1} and the server ignores it for CLOSE.
     */
    public static RouletteAction close(String installId, long generation) {
        return new RouletteAction(installId, ACT_CLOSE, "", 0, generation);
    }
}

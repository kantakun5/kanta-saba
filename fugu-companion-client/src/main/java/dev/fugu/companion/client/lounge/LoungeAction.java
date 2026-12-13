package dev.fugu.companion.client.lounge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Immutable client-to-server action encoded onto {@code fugu:lounge_c2s} ({@code FLA1} v1).
 */
public record LoungeAction(
        String installId,
        String actionType,
        String strArg,
        int intArg,
        int intArg2,
        long longArg,
        List<Integer> intListArg) {

    public static final int MAX_STR_CHARS = 128;
    public static final int MAX_INT_LIST = 16;

    public static final String ACT_OPEN_TAB = "OPEN_TAB";
    public static final String ACT_SELECT_GAME = "SELECT_GAME";
    public static final String ACT_SET_STAKE = "SET_STAKE";
    public static final String ACT_SET_MAX_PLAYERS = "SET_MAX_PLAYERS";
    public static final String ACT_TOGGLE_BOTS = "TOGGLE_BOTS";
    public static final String ACT_SET_BOT_DIFF = "SET_BOT_DIFF";
    public static final String ACT_TOGGLE_RULE = "TOGGLE_RULE";
    public static final String ACT_SET_POKER_BLINDS = "SET_POKER_BLINDS";
    public static final String ACT_START_OR_OPEN = "START_OR_OPEN";
    public static final String ACT_JOIN_LOBBY = "JOIN_LOBBY";
    public static final String ACT_START_LOBBY_NOW = "START_LOBBY_NOW";
    public static final String ACT_LEAVE_MATCH = "LEAVE_MATCH";
    public static final String ACT_FORFEIT = "FORFEIT";
    public static final String ACT_RERACK = "RERACK";
    public static final String ACT_SET_THEME = "SET_THEME";
    public static final String ACT_TOGGLE_LAMP = "TOGGLE_LAMP";
    public static final String ACT_PICKUP_FURNITURE = "PICKUP_FURNITURE";
    public static final String ACT_OPEN_CLASSIC = "OPEN_CLASSIC";
    public static final String ACT_CLOSE = "CLOSE";
    public static final String ACT_PLAY_CARDS = "PLAY_CARDS";
    public static final String ACT_DRAW_CARD = "DRAW_CARD";
    public static final String ACT_PASS_TURN = "PASS_TURN";
    public static final String ACT_CALL_UNO = "CALL_UNO";
    public static final String ACT_CATCH_UNO = "CATCH_UNO";
    public static final String ACT_PICK_UNO_COLOR = "PICK_UNO_COLOR";
    public static final String ACT_PICK_SWAP_SEAT = "PICK_SWAP_SEAT";
    public static final String ACT_PICK_OLD_MAID_CARD = "PICK_OLD_MAID_CARD";
    public static final String ACT_SHUFFLE_HAND = "SHUFFLE_HAND";
    public static final String ACT_SPEED_PLAY = "SPEED_PLAY";
    public static final String ACT_SPEED_FLIP = "SPEED_FLIP";
    public static final String ACT_POKER_FOLD = "POKER_FOLD";
    public static final String ACT_POKER_CHECK = "POKER_CHECK";
    public static final String ACT_POKER_CALL = "POKER_CALL";
    public static final String ACT_POKER_RAISE = "POKER_RAISE";
    public static final String ACT_POKER_ALL_IN = "POKER_ALL_IN";
    public static final String ACT_POKER_NEXT_HAND = "POKER_NEXT_HAND";
    public static final String ACT_POKER_LEAVE = "POKER_LEAVE";

    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    ACT_OPEN_TAB,
                    ACT_SELECT_GAME,
                    ACT_SET_STAKE,
                    ACT_SET_MAX_PLAYERS,
                    ACT_TOGGLE_BOTS,
                    ACT_SET_BOT_DIFF,
                    ACT_TOGGLE_RULE,
                    ACT_SET_POKER_BLINDS,
                    ACT_START_OR_OPEN,
                    ACT_JOIN_LOBBY,
                    ACT_START_LOBBY_NOW,
                    ACT_LEAVE_MATCH,
                    ACT_FORFEIT,
                    ACT_RERACK,
                    ACT_SET_THEME,
                    ACT_TOGGLE_LAMP,
                    ACT_PICKUP_FURNITURE,
                    ACT_OPEN_CLASSIC,
                    ACT_CLOSE,
                    ACT_PLAY_CARDS,
                    ACT_DRAW_CARD,
                    ACT_PASS_TURN,
                    ACT_CALL_UNO,
                    ACT_CATCH_UNO,
                    ACT_PICK_UNO_COLOR,
                    ACT_PICK_SWAP_SEAT,
                    ACT_PICK_OLD_MAID_CARD,
                    ACT_SHUFFLE_HAND,
                    ACT_SPEED_PLAY,
                    ACT_SPEED_FLIP,
                    ACT_POKER_FOLD,
                    ACT_POKER_CHECK,
                    ACT_POKER_CALL,
                    ACT_POKER_RAISE,
                    ACT_POKER_ALL_IN,
                    ACT_POKER_NEXT_HAND,
                    ACT_POKER_LEAVE);

    public LoungeAction {
        installId = installId == null ? "" : installId.trim();
        actionType = actionType == null ? "" : actionType.trim().toUpperCase(Locale.ROOT);
        strArg = strArg == null ? "" : strArg.trim();
        intListArg = copyIntList(intListArg);
    }

    public boolean isValid() {
        if (!VALID_ACTION_TYPES.contains(actionType)) {
            return false;
        }
        if (installId.length() > MAX_STR_CHARS || strArg.length() > MAX_STR_CHARS) {
            return false;
        }
        if (intListArg.size() > MAX_INT_LIST) {
            return false;
        }
        return switch (actionType) {
            case ACT_OPEN_TAB, ACT_SELECT_GAME, ACT_SET_BOT_DIFF, ACT_SET_THEME, ACT_PICK_UNO_COLOR ->
                    !strArg.isBlank();
            case ACT_SET_STAKE -> longArg >= 0L;
            case ACT_SET_MAX_PLAYERS -> intArg >= 2 && intArg <= 6;
            case ACT_TOGGLE_BOTS -> intArg2 >= 0 && intArg2 <= 5;
            case ACT_TOGGLE_RULE -> intArg >= 1 && intArg <= 3;
            case ACT_SET_POKER_BLINDS -> intArg >= 0 && longArg >= 0L;
            case ACT_PLAY_CARDS -> !intListArg.isEmpty() && allIndicesValid(intListArg);
            case ACT_CATCH_UNO, ACT_PICK_SWAP_SEAT, ACT_PICK_OLD_MAID_CARD -> intArg >= 0;
            case ACT_SPEED_PLAY -> intArg >= 0 && intArg2 >= 0 && intArg2 <= 1;
            case ACT_POKER_RAISE -> longArg > 0L;
            default -> true;
        };
    }

    public static LoungeAction openTab(String installId, String tab) {
        return new LoungeAction(installId, ACT_OPEN_TAB, tab, 0, 0, 0L, List.of());
    }

    public static LoungeAction selectGame(String installId, String game) {
        return new LoungeAction(installId, ACT_SELECT_GAME, game, 0, 0, 0L, List.of());
    }

    public static LoungeAction setStake(String installId, long stakeMinor) {
        return new LoungeAction(installId, ACT_SET_STAKE, "", 0, 0, stakeMinor, List.of());
    }

    public static LoungeAction setMaxPlayers(String installId, int maxPlayers) {
        return new LoungeAction(installId, ACT_SET_MAX_PLAYERS, "", maxPlayers, 0, 0L, List.of());
    }

    public static LoungeAction toggleBots(String installId) {
        return new LoungeAction(installId, ACT_TOGGLE_BOTS, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction toggleBots(String installId, boolean fillWithBots, int botCount) {
        return new LoungeAction(
                installId, ACT_TOGGLE_BOTS, "", fillWithBots ? 1 : 0, botCount, 0L, List.of());
    }

    public static LoungeAction setBotDiff(String installId, String difficulty) {
        return new LoungeAction(installId, ACT_SET_BOT_DIFF, difficulty, 0, 0, 0L, List.of());
    }

    public static LoungeAction toggleRule(String installId, int ruleIndex) {
        return new LoungeAction(installId, ACT_TOGGLE_RULE, "", ruleIndex, 0, 0L, List.of());
    }

    /** Encodes poker blinds: {@code intArg} = small blind, {@code longArg} = buy-in. */
    public static LoungeAction setPokerBlinds(String installId, long smallBlind, long buyIn) {
        int clampedSmallBlind = (int) Math.min(Integer.MAX_VALUE, smallBlind);
        return new LoungeAction(
                installId, ACT_SET_POKER_BLINDS, "", clampedSmallBlind, 0, buyIn, List.of());
    }

    public static LoungeAction startOrOpen(String installId) {
        return new LoungeAction(installId, ACT_START_OR_OPEN, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction joinLobby(String installId) {
        return new LoungeAction(installId, ACT_JOIN_LOBBY, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction startLobbyNow(String installId) {
        return new LoungeAction(installId, ACT_START_LOBBY_NOW, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction leaveMatch(String installId) {
        return new LoungeAction(installId, ACT_LEAVE_MATCH, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction forfeit(String installId) {
        return new LoungeAction(installId, ACT_FORFEIT, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction rerack(String installId) {
        return new LoungeAction(installId, ACT_RERACK, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction setTheme(String installId, String feltTheme) {
        return new LoungeAction(installId, ACT_SET_THEME, feltTheme, 0, 0, 0L, List.of());
    }

    public static LoungeAction toggleLamp(String installId) {
        return new LoungeAction(installId, ACT_TOGGLE_LAMP, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pickupFurniture(String installId) {
        return new LoungeAction(installId, ACT_PICKUP_FURNITURE, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction openClassic(String installId) {
        return new LoungeAction(installId, ACT_OPEN_CLASSIC, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction close(String installId) {
        return new LoungeAction(installId, ACT_CLOSE, "", 0, 0, 0L, List.of());
    }

    /**
     * CLOSE carrying the screen generation (snapshot {@code statusBannerSeq}) in {@code longArg}
     * so the server can correlate the unsubscribe with the screen generation. Wire-compatible:
     * {@code longArg} already exists on {@code FLA1} and the server ignores it for CLOSE.
     */
    public static LoungeAction close(String installId, long generation) {
        return new LoungeAction(installId, ACT_CLOSE, "", 0, 0, generation, List.of());
    }

    public static LoungeAction playCards(String installId, List<Integer> handIndices) {
        return new LoungeAction(installId, ACT_PLAY_CARDS, "", 0, 0, 0L, handIndices);
    }

    public static LoungeAction drawCard(String installId) {
        return new LoungeAction(installId, ACT_DRAW_CARD, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction passTurn(String installId) {
        return new LoungeAction(installId, ACT_PASS_TURN, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction callUno(String installId) {
        return new LoungeAction(installId, ACT_CALL_UNO, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction catchUno(String installId, int targetSeatIndex) {
        return new LoungeAction(
                installId, ACT_CATCH_UNO, "", targetSeatIndex, 0, 0L, List.of());
    }

    public static LoungeAction pickUnoColor(String installId, String color) {
        return new LoungeAction(installId, ACT_PICK_UNO_COLOR, color, 0, 0, 0L, List.of());
    }

    public static LoungeAction pickSwapSeat(String installId, int targetSeatIndex) {
        return new LoungeAction(
                installId, ACT_PICK_SWAP_SEAT, "", targetSeatIndex, 0, 0L, List.of());
    }

    public static LoungeAction pickOldMaidCard(String installId, int cardIndex) {
        return new LoungeAction(
                installId, ACT_PICK_OLD_MAID_CARD, "", cardIndex, 0, 0L, List.of());
    }

    public static LoungeAction shuffleHand(String installId) {
        return new LoungeAction(installId, ACT_SHUFFLE_HAND, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction speedPlay(String installId, int handIndex, int pileIndex) {
        return new LoungeAction(
                installId, ACT_SPEED_PLAY, "", handIndex, pileIndex, 0L, List.of());
    }

    public static LoungeAction speedFlip(String installId) {
        return new LoungeAction(installId, ACT_SPEED_FLIP, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pokerFold(String installId) {
        return new LoungeAction(installId, ACT_POKER_FOLD, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pokerCheck(String installId) {
        return new LoungeAction(installId, ACT_POKER_CHECK, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pokerCall(String installId) {
        return new LoungeAction(installId, ACT_POKER_CALL, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pokerRaise(String installId, long amountChips) {
        return new LoungeAction(installId, ACT_POKER_RAISE, "", 0, 0, amountChips, List.of());
    }

    public static LoungeAction pokerAllIn(String installId) {
        return new LoungeAction(installId, ACT_POKER_ALL_IN, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pokerNextHand(String installId) {
        return new LoungeAction(installId, ACT_POKER_NEXT_HAND, "", 0, 0, 0L, List.of());
    }

    public static LoungeAction pokerLeave(String installId) {
        return new LoungeAction(installId, ACT_POKER_LEAVE, "", 0, 0, 0L, List.of());
    }

    private static boolean allIndicesValid(List<Integer> indices) {
        for (int idx : indices) {
            if (idx < 0 || idx >= 64) {
                return false;
            }
        }
        return true;
    }

    private static List<Integer> copyIntList(List<Integer> src) {
        if (src == null || src.isEmpty()) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(src.size());
        for (Integer v : src) {
            out.add(v == null ? -1 : v);
        }
        return List.copyOf(out);
    }
}

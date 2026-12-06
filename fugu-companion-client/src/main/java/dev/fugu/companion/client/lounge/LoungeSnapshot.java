package dev.fugu.companion.client.lounge;

import java.util.List;

/**
 * Immutable client snapshot decoded from {@code fugu:lounge_s2c} ({@code FLG1} v1).
 * Covers both the Lounge launcher screen ({@link LauncherView}) and active card/poker table
 * ({@link TableView}).
 */
public record LoungeSnapshot(
        boolean open,
        String screenKind,
        String installId,
        String furnitureType,
        String title,
        String feltTheme,
        boolean lampEnabled,
        boolean owner,
        long playerBalanceMinor,
        long stakeMinor,
        String activeTab,
        String statusBanner,
        int statusBannerSeq,
        String lastEventKind,
        LauncherView launcher,
        TableView table) {

    public static final LoungeSnapshot EMPTY =
            new LoungeSnapshot(
                    false,
                    "",
                    "",
                    "",
                    "",
                    "GREEN",
                    true,
                    false,
                    0L,
                    0L,
                    "PLAY",
                    "",
                    0,
                    "",
                    null,
                    null);

    public LoungeSnapshot {
        screenKind = nonNull(screenKind);
        installId = nonNull(installId);
        furnitureType = nonNull(furnitureType);
        title = nonNull(title);
        feltTheme = nonNull(feltTheme);
        activeTab = nonNull(activeTab);
        statusBanner = nonNull(statusBanner);
        lastEventKind = nonNull(lastEventKind);
    }

    public boolean hasLauncher() {
        return launcher != null;
    }

    public boolean hasTable() {
        return table != null;
    }

    public record StatRow(String label, String value) {
        public StatRow {
            label = nonNull(label);
            value = nonNull(value);
        }
    }

    public record SeatView(
            int seatIndex,
            String name,
            boolean bot,
            boolean viewer,
            int cardCount,
            long chips,
            long currentBet,
            boolean folded,
            boolean allIn,
            boolean finished,
            int finishRank,
            String rankBadgeJp,
            int passesUsed,
            boolean saidUno,
            boolean disconnected,
            String lastActionText,
            List<String> revealedCards) {
        public SeatView {
            name = nonNull(name);
            rankBadgeJp = nonNull(rankBadgeJp);
            lastActionText = nonNull(lastActionText);
            revealedCards = copyStrings(revealedCards);
        }
    }

    public record LauncherView(
            String selectedGame,
            int maxPlayers,
            boolean fillWithBots,
            int botCount,
            String botDifficulty,
            boolean ruleToggle1,
            boolean ruleToggle2,
            boolean ruleToggle3,
            long pokerSmallBlind,
            long pokerBuyIn,
            String lobbyState,
            String lobbySummary,
            boolean viewerInMatch,
            boolean viewerIsHost,
            List<String> lobbyPlayers,
            List<StatRow> stats) {
        public LauncherView {
            selectedGame = nonNull(selectedGame);
            botDifficulty = nonNull(botDifficulty);
            lobbyState = nonNull(lobbyState);
            lobbySummary = nonNull(lobbySummary);
            lobbyPlayers = copyStrings(lobbyPlayers);
            stats = stats == null ? List.of() : List.copyOf(stats);
        }
    }

    public record TableView(
            String gameType,
            String phase,
            int roundNumber,
            int direction,
            int turnSeatIndex,
            int viewerSeatIndex,
            int turnSecondsRemaining,
            String activeUnoColor,
            int pendingDrawCount,
            boolean revolutionActive,
            boolean shibariActive,
            String shibariSuits,
            int drawPileCount,
            List<String> centerCards,
            List<String> sevensBoard,
            List<String> viewerHand,
            List<Integer> playableCardIndices,
            boolean canPass,
            boolean canDraw,
            boolean canCallUno,
            int catchUnoSeatIndex,
            boolean canFlipSpeed,
            int oldMaidPickTargetSeat,
            int oldMaidPickCardCount,
            long potChips,
            long currentBetChips,
            long minRaiseChips,
            long callAmountChips,
            int dealerSeatIndex,
            String viewerHandRankJp,
            boolean canCheck,
            boolean canCall,
            boolean canRaise,
            boolean canFold,
            boolean canAllIn,
            boolean canNextHand,
            List<SeatView> seats,
            List<String> recentLog,
            String winnerSummary) {
        public TableView {
            gameType = nonNull(gameType);
            phase = nonNull(phase);
            activeUnoColor = nonNull(activeUnoColor);
            shibariSuits = nonNull(shibariSuits);
            centerCards = copyStrings(centerCards);
            sevensBoard = copyStrings(sevensBoard);
            viewerHand = copyStrings(viewerHand);
            playableCardIndices =
                    playableCardIndices == null ? List.of() : List.copyOf(playableCardIndices);
            viewerHandRankJp = nonNull(viewerHandRankJp);
            seats = seats == null ? List.of() : List.copyOf(seats);
            recentLog = copyStrings(recentLog);
            winnerSummary = nonNull(winnerSummary);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static List<String> copyStrings(List<String> src) {
        if (src == null || src.isEmpty()) {
            return List.of();
        }
        return src.stream().map(LoungeSnapshot::nonNull).toList();
    }
}

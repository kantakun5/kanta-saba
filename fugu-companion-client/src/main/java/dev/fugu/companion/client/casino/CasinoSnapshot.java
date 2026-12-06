package dev.fugu.companion.client.casino;

import java.util.List;

/** Client-side immutable snapshot decoded from {@code fugu:casino_s2c} ({@code FCG1} v1). */
public record CasinoSnapshot(
        boolean open,
        String activeGame,
        long seq,
        long balanceMinor,
        long dailyRemainingMinor,
        long dailyLimitMinor,
        long selectedBetMinor,
        int scale,
        long jackpotPoolMinor,
        int currentStreak,
        int bestStreak,
        boolean feverActive,
        long totalWins,
        long totalGames,
        long netProfitMinor,
        long bestPayoutMinor,
        JuiceEvent lastEvent,
        CrashView crash,
        RouletteView roulette,
        BlackjackView blackjack,
        SlotView slot,
        CoinflipView coinflip,
        String notice) {

    public record JuiceEvent(
            long eventId,
            String tier,
            String title,
            String subtitle,
            long payoutMinor,
            long profitMinor,
            long jackpotBonusMinor,
            int multiplierBps) {
        public static final JuiceEvent NONE =
                new JuiceEvent(0L, "NONE", "", "", 0L, 0L, 0L, 0);
    }

    public record CrashView(
            String phase,
            int currentMultBps,
            int revealedCrashBps,
            int autoCashoutBps,
            long stakeMinor,
            long elapsedMs,
            List<Integer> historyBps) {
        public static final CrashView IDLE =
                new CrashView("IDLE", 100, 0, 200, 0L, 0L, List.of());
    }

    public record RouletteView(
            String phase,
            String betType,
            int betNumber,
            long stakeMinor,
            int winningNumber,
            long spinSeed,
            List<Integer> historyNumbers) {
        public static final RouletteView IDLE =
                new RouletteView("IDLE", "RED", 0, 0L, -1, 0L, List.of());
    }

    public record BlackjackView(
            String phase,
            long stakeMinor,
            boolean doubled,
            boolean canDouble,
            boolean canSurrender,
            List<Integer> playerCards,
            List<Integer> dealerCards,
            int playerTotal,
            boolean playerSoft,
            int dealerVisibleTotal,
            String outcomeLabel) {
        public static final BlackjackView IDLE =
                new BlackjackView("IDLE", 0L, false, false, false, List.of(), List.of(), 0, false, 0, "");
    }

    public record SlotView(
            String phase,
            long stakeMinor,
            int reel0,
            int reel1,
            int reel2,
            boolean peka,
            int profitMultiplier,
            String ticketBonusLabel) {
        public static final SlotView IDLE = new SlotView("IDLE", 0L, 0, 0, 0, false, 0, "");
    }

    public record CoinflipView(
            String phase,
            int chosenSide,
            int resultSide,
            long stakeMinor,
            String pvpIncomingName,
            long pvpIncomingMinor) {
        public static final CoinflipView IDLE = new CoinflipView("IDLE", 0, -1, 0L, "", 0L);
    }

    public static final CasinoSnapshot EMPTY =
            new CasinoSnapshot(
                    false,
                    "LOBBY",
                    0L,
                    0L,
                    0L,
                    0L,
                    10_000L,
                    2,
                    0L,
                    0,
                    0,
                    false,
                    0L,
                    0L,
                    0L,
                    0L,
                    JuiceEvent.NONE,
                    CrashView.IDLE,
                    RouletteView.IDLE,
                    BlackjackView.IDLE,
                    SlotView.IDLE,
                    CoinflipView.IDLE,
                    "");

    public static String formatCoins(long minor, int scale) {
        long div = 1L;
        int s = Math.max(0, Math.min(4, scale));
        for (int i = 0; i < s; i++) {
            div *= 10L;
        }
        boolean neg = minor < 0L;
        long abs = neg ? (minor == Long.MIN_VALUE ? Long.MAX_VALUE : -minor) : minor;
        long whole = abs / div;
        long frac = abs % div;
        String wholeFmt = String.format(java.util.Locale.ROOT, "%,d", whole);
        if (s == 0 || frac == 0L) {
            return (neg ? "-" : "") + wholeFmt;
        }
        String fracFmt = String.format(java.util.Locale.ROOT, "%0" + s + "d", frac);
        return (neg ? "-" : "") + wholeFmt + "." + fracFmt;
    }
}

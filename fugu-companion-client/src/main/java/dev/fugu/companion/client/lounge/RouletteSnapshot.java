package dev.fugu.companion.client.lounge;

import java.util.List;

/**
 * Immutable client snapshot decoded from {@code fugu:lounge_roulette_s2c} ({@code FLR1} v1).
 */
public record RouletteSnapshot(
        boolean open,
        String installId,
        String title,
        String feltTheme,
        boolean owner,
        boolean practiceMode,
        String phase,
        int roundNumber,
        int countdownSeconds,
        int spinElapsedTicks,
        int spinTotalTicks,
        long spinSeed,
        int winningNumber,
        long playerBalanceMinor,
        long practiceChips,
        long dailyRemainingMinor,
        long dailyLimitMinor,
        long maxSpinWagerMinor,
        long viewerTotalBetUnits,
        long viewerLastPayoutUnits,
        long viewerLastNetUnits,
        boolean viewerCanRebet,
        boolean viewerCanUndo,
        boolean viewerCanDouble,
        boolean viewerReady,
        String statusBanner,
        int statusBannerSeq,
        String lastEventKind,
        List<SpotBetView> bets,
        List<RouletteSeatView> seats,
        List<Integer> history,
        List<Integer> hotNumbers,
        List<Integer> coldNumbers) {

    public static final RouletteSnapshot EMPTY =
            new RouletteSnapshot(
                    false,
                    "",
                    "",
                    "GREEN",
                    false,
                    false,
                    "BETTING",
                    0,
                    0,
                    0,
                    0,
                    0L,
                    -1,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    0L,
                    false,
                    false,
                    false,
                    false,
                    "",
                    0,
                    "",
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of());

    public RouletteSnapshot {
        installId = nonNull(installId);
        title = nonNull(title);
        feltTheme = nonNull(feltTheme);
        phase = nonNull(phase);
        statusBanner = nonNull(statusBanner);
        lastEventKind = nonNull(lastEventKind);
        bets = bets == null ? List.of() : List.copyOf(bets);
        seats = seats == null ? List.of() : List.copyOf(seats);
        history = history == null ? List.of() : List.copyOf(history);
        hotNumbers = hotNumbers == null ? List.of() : List.copyOf(hotNumbers);
        coldNumbers = coldNumbers == null ? List.of() : List.copyOf(coldNumbers);
    }

    public record SpotBetView(
            String spotId, long amountUnits, long othersAmountUnits, boolean winningSpot) {
        public SpotBetView {
            spotId = nonNull(spotId);
        }
    }

    public record RouletteSeatView(
            String name,
            boolean viewer,
            boolean practiceMode,
            boolean ready,
            long totalBetUnits,
            long lastPayoutUnits,
            long lastNetUnits) {
        public RouletteSeatView {
            name = nonNull(name);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}

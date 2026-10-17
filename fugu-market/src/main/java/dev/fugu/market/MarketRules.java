package dev.fugu.market;

/** Caps and bands in minor or basis points. Built from config; tests use {@link #defaults()}. */
public record MarketRules(
        int feeBps,
        int treasurySharePercent,
        long baseUnitMinor,
        long capInstrumentMinor,
        long capPlayerMinor,
        long capOrderMinor,
        long capServerMinor,
        long capProfitMinor,
        long capIssueMinor,
        long surplusCeilingMinor,
        int noiseBps,
        int dailyMoveBps,
        long floorIndex,
        int signalCapBps,
        int mobBpsPerKill,
        int jobsBpsPer100,
        int blackoutSeconds,
        int cooldownSeconds,
        int fxMaxAgeDays,
        int fxMaxJumpBps,
        int historyLimit,
        int capProfitJobsRatioScaled,
        boolean salesSignalEnabled,
        long salesCoinsPerBp) {

    public static MarketRules defaults() {
        return new MarketRules(
                50,
                50,
                10_000L,
                1_000_000L,
                2_000_000L,
                500_000L,
                4_000_000L,
                100_000L,
                200_000L,
                2_000_000L,
                40,
                800,
                2_000L,
                40,
                2,
                1,
                60,
                15,
                5,
                800,
                24,
                5_000,
                true,
                100L);
    }
}

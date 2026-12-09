package dev.fugu.companion.client.treasury;

import java.util.List;

/** Immutable client-side snapshot decoded from {@code fugu:treasury_s2c} ({@code FTR1} v1). */
public record TreasurySnapshot(
        boolean open,
        boolean isAdmin,
        boolean taxEnabled,
        boolean hasTreasuryBalance,
        boolean boostActive,
        boolean autoEnabled,
        boolean noticeError,
        String activeTab,
        int currencyScale,
        long dailyGrossMinor,
        long dailyTaxMinor,
        int activeBracketIdx,
        int activeRateBps,
        long nextBracketRemainingMinor,
        int nextBracketRateBps,
        long resetRemainingSeconds,
        int treasuryShareBps,
        List<TaxBracket> brackets,
        long treasuryBalanceMinor,
        long treasuryGoalMinor,
        int boostBonusBps,
        long boostBudgetMinor,
        long boostSpentMinor,
        long boostRemainingMinutes,
        String boostStartedBy,
        String autoMode,
        long autoThresholdMinor,
        long defaultDividendMinor,
        long defaultBoostBudgetMinor,
        int defaultBoostBonusBps,
        int defaultBoostDurationMinutes,
        String serverTaxSummary,
        String notice,
        List<RedemptionRow> history,
        List<String> onlinePlayers) {

    public static final String TAB_OVERVIEW = "OVERVIEW";
    public static final String TAB_HISTORY = "HISTORY";
    public static final String TAB_ADMIN = "ADMIN";

    public TreasurySnapshot {
        activeTab = normalizeTab(activeTab, isAdmin);
        currencyScale = Math.max(0, Math.min(6, currencyScale));
        dailyGrossMinor = Math.max(0L, dailyGrossMinor);
        dailyTaxMinor = Math.max(0L, dailyTaxMinor);
        activeRateBps = Math.max(0, activeRateBps);
        nextBracketRateBps = Math.max(0, nextBracketRateBps);
        resetRemainingSeconds = Math.max(0L, resetRemainingSeconds);
        treasuryShareBps = Math.max(0, Math.min(10_000, treasuryShareBps));
        brackets = brackets == null ? List.of() : List.copyOf(brackets);
        treasuryBalanceMinor = Math.max(0L, treasuryBalanceMinor);
        treasuryGoalMinor = Math.max(0L, treasuryGoalMinor);
        boostBonusBps = Math.max(0, boostBonusBps);
        boostBudgetMinor = Math.max(0L, boostBudgetMinor);
        boostSpentMinor = Math.max(0L, Math.min(boostBudgetMinor, boostSpentMinor));
        boostRemainingMinutes = Math.max(0L, boostRemainingMinutes);
        boostStartedBy = boostStartedBy == null ? "" : boostStartedBy;
        autoMode = "dividend".equalsIgnoreCase(autoMode) ? "dividend" : "boost";
        autoThresholdMinor = Math.max(0L, autoThresholdMinor);
        defaultDividendMinor = Math.max(0L, defaultDividendMinor);
        defaultBoostBudgetMinor = Math.max(0L, defaultBoostBudgetMinor);
        defaultBoostBonusBps = Math.max(100, defaultBoostBonusBps);
        defaultBoostDurationMinutes = Math.max(1, defaultBoostDurationMinutes);
        serverTaxSummary = serverTaxSummary == null ? "" : serverTaxSummary;
        notice = notice == null ? "" : notice;
        history = history == null ? List.of() : List.copyOf(history);
        onlinePlayers = onlinePlayers == null ? List.of() : List.copyOf(onlinePlayers);
    }

    public static TreasurySnapshot empty() {
        return new TreasurySnapshot(
                false,
                false,
                true,
                false,
                false,
                false,
                false,
                TAB_OVERVIEW,
                2,
                0L,
                0L,
                0,
                0,
                1_500_000L,
                500,
                3600L,
                5000,
                List.of(),
                0L,
                10_000_000L,
                0,
                0L,
                0L,
                0L,
                "",
                "boost",
                10_000_000L,
                1_000_000L,
                2_000_000L,
                2500,
                60,
                "税率: /pay 0% | /trade 0% | 看板店・フリマ 2% | 株・FX 0.5%",
                "",
                List.of(),
                List.of());
    }

    public long boostRemainingMinor() {
        return Math.max(0L, boostBudgetMinor - boostSpentMinor);
    }

    public float treasuryGoalRatio() {
        if (!hasTreasuryBalance || treasuryGoalMinor <= 0L) {
            return 0.0f;
        }
        return (float) Math.max(0.0, Math.min(1.0, (double) treasuryBalanceMinor / (double) treasuryGoalMinor));
    }

    public int treasuryGoalPercent() {
        if (!hasTreasuryBalance || treasuryGoalMinor <= 0L) {
            return 0;
        }
        return (int) Math.min(999L, (treasuryBalanceMinor * 100L) / treasuryGoalMinor);
    }

    public static String normalizeTab(String raw, boolean isAdmin) {
        if (TAB_HISTORY.equalsIgnoreCase(raw)) {
            return TAB_HISTORY;
        }
        if (isAdmin && TAB_ADMIN.equalsIgnoreCase(raw)) {
            return TAB_ADMIN;
        }
        return TAB_OVERVIEW;
    }

    public record TaxBracket(long upToMinorInclusive, int rateBps) {
        public TaxBracket {
            rateBps = Math.max(0, Math.min(10_000, rateBps));
        }

        public boolean isTopUnlimited() {
            return upToMinorInclusive == Long.MAX_VALUE || upToMinorInclusive < 0L;
        }
    }

    public record RedemptionRow(
            long atMs, String mode, long amountMinor, String detail, String actor) {
        public RedemptionRow {
            atMs = Math.max(0L, atMs);
            mode = mode == null ? "EVENT" : mode;
            amountMinor = Math.max(0L, amountMinor);
            detail = detail == null ? "" : detail;
            actor = actor == null ? "" : actor;
        }
    }
}

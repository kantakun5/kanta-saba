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
        long salesCoinsPerBp,
        long mobBaselinePerPeriod,
        long jobsBaselineCoinsPerPeriod,
        int meanReversionDeadbandBps,
        int meanReversionStrengthBps,
        int meanReversionCapBps,
        int fxHaltCooldownMinutes,
        FxSchedule.SettlementMode fxSettlementMode,
        String fxBojCutoffJst,
        String fxEcbCutoffJst,
        int sectorCorrelationBps,
        boolean regimeEnabled,
        boolean dividendEnabled,
        int dividendYieldBps,
        int dividendMinHoldHours,
        long dividendDailyCapMinor,
        boolean limitOrdersEnabled,
        int limitMaxPerPlayer,
        int limitOrderTtlHours,
        int newsMoveThresholdBps,
        boolean perksEnabled,
        long perkTier1Minor,
        long perkTier2Minor,
        int perkMinHoldHours,
        boolean earningsEnabled,
        int earningsIntervalTicks,
        int earningsPreviewLeadTicks,
        long earningsBonusCapMinor) {

    public static final int DEFAULT_SIGNAL_CAP_BPS = 15;
    public static final long DEFAULT_MOB_BASELINE = 10L;
    public static final long DEFAULT_JOBS_BASELINE_COINS = 500L;
    public static final int DEFAULT_MEAN_REVERSION_DEADBAND_BPS = 200;
    public static final int DEFAULT_MEAN_REVERSION_STRENGTH_BPS = 200;
    public static final int DEFAULT_MEAN_REVERSION_CAP_BPS = 25;
    public static final int DEFAULT_FX_HALT_COOLDOWN_MINUTES = 120;
    public static final int DEFAULT_FX_MAX_AGE_DAYS = 10;
    public static final FxSchedule.SettlementMode DEFAULT_FX_SETTLEMENT_MODE = FxSchedule.SettlementMode.CUTOFF;
    public static final int DEFAULT_SECTOR_CORRELATION_BPS = 3_500;
    public static final boolean DEFAULT_REGIME_ENABLED = true;
    public static final boolean DEFAULT_DIVIDEND_ENABLED = true;
    public static final int DEFAULT_DIVIDEND_YIELD_BPS = 25;
    public static final int DEFAULT_DIVIDEND_MIN_HOLD_HOURS = 12;
    public static final long DEFAULT_DIVIDEND_DAILY_CAP_MINOR = 50_000L;
    public static final boolean DEFAULT_LIMIT_ORDERS_ENABLED = true;
    public static final int DEFAULT_LIMIT_MAX_PER_PLAYER = 10;
    public static final int DEFAULT_LIMIT_ORDER_TTL_HOURS = 168;
    public static final int DEFAULT_NEWS_MOVE_THRESHOLD_BPS = 250;
    public static final boolean DEFAULT_PERKS_ENABLED = true;
    public static final long DEFAULT_PERK_TIER1_MINOR = 300_000L;
    public static final long DEFAULT_PERK_TIER2_MINOR = 1_500_000L;
    public static final int DEFAULT_PERK_MIN_HOLD_HOURS = 12;
    public static final boolean DEFAULT_EARNINGS_ENABLED = true;
    public static final int DEFAULT_EARNINGS_INTERVAL_TICKS = 36;
    public static final int DEFAULT_EARNINGS_PREVIEW_LEAD_TICKS = 3;
    public static final long DEFAULT_EARNINGS_BONUS_CAP_MINOR = 30_000L;

    public MarketRules {
        if (fxSettlementMode == null) {
            fxSettlementMode = DEFAULT_FX_SETTLEMENT_MODE;
        }
        fxBojCutoffJst = FxSchedule.normalizeCutoff(fxBojCutoffJst, FxSchedule.DEFAULT_BOJ_CUTOFF);
        fxEcbCutoffJst = FxSchedule.normalizeCutoff(fxEcbCutoffJst, FxSchedule.DEFAULT_ECB_CUTOFF);
        if (sectorCorrelationBps < 0) {
            sectorCorrelationBps = 0;
        } else if (sectorCorrelationBps > 8_000) {
            sectorCorrelationBps = 8_000;
        }
        if (dividendYieldBps < 0) {
            dividendYieldBps = 0;
        }
        if (dividendMinHoldHours < 0) {
            dividendMinHoldHours = 0;
        }
        if (dividendDailyCapMinor < 0) {
            dividendDailyCapMinor = 0;
        }
        if (limitMaxPerPlayer < 1) {
            limitMaxPerPlayer = DEFAULT_LIMIT_MAX_PER_PLAYER;
        }
        if (limitOrderTtlHours < 1) {
            limitOrderTtlHours = DEFAULT_LIMIT_ORDER_TTL_HOURS;
        }
        if (newsMoveThresholdBps < 0) {
            newsMoveThresholdBps = DEFAULT_NEWS_MOVE_THRESHOLD_BPS;
        }
        if (perkTier1Minor < 1L) {
            perkTier1Minor = DEFAULT_PERK_TIER1_MINOR;
        }
        if (perkTier2Minor < perkTier1Minor) {
            perkTier2Minor = Math.max(perkTier1Minor, DEFAULT_PERK_TIER2_MINOR);
        }
        if (perkMinHoldHours < 0) {
            perkMinHoldHours = 0;
        }
        if (earningsIntervalTicks < 4) {
            earningsIntervalTicks = DEFAULT_EARNINGS_INTERVAL_TICKS;
        }
        if (earningsPreviewLeadTicks < 1 || earningsPreviewLeadTicks >= earningsIntervalTicks) {
            earningsPreviewLeadTicks = Math.max(1, Math.min(DEFAULT_EARNINGS_PREVIEW_LEAD_TICKS, earningsIntervalTicks - 1));
        }
        if (earningsBonusCapMinor < 0L) {
            earningsBonusCapMinor = 0L;
        }
    }

    public MarketRules(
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
            long salesCoinsPerBp,
            long mobBaselinePerPeriod,
            long jobsBaselineCoinsPerPeriod,
            int meanReversionDeadbandBps,
            int meanReversionStrengthBps,
            int meanReversionCapBps,
            int fxHaltCooldownMinutes,
            FxSchedule.SettlementMode fxSettlementMode,
            String fxBojCutoffJst,
            String fxEcbCutoffJst,
            int sectorCorrelationBps,
            boolean regimeEnabled,
            boolean dividendEnabled,
            int dividendYieldBps,
            int dividendMinHoldHours,
            long dividendDailyCapMinor,
            boolean limitOrdersEnabled,
            int limitMaxPerPlayer,
            int limitOrderTtlHours,
            int newsMoveThresholdBps) {
        this(
                feeBps,
                treasurySharePercent,
                baseUnitMinor,
                capInstrumentMinor,
                capPlayerMinor,
                capOrderMinor,
                capServerMinor,
                capProfitMinor,
                capIssueMinor,
                surplusCeilingMinor,
                noiseBps,
                dailyMoveBps,
                floorIndex,
                signalCapBps,
                mobBpsPerKill,
                jobsBpsPer100,
                blackoutSeconds,
                cooldownSeconds,
                fxMaxAgeDays,
                fxMaxJumpBps,
                historyLimit,
                capProfitJobsRatioScaled,
                salesSignalEnabled,
                salesCoinsPerBp,
                mobBaselinePerPeriod,
                jobsBaselineCoinsPerPeriod,
                meanReversionDeadbandBps,
                meanReversionStrengthBps,
                meanReversionCapBps,
                fxHaltCooldownMinutes,
                fxSettlementMode,
                fxBojCutoffJst,
                fxEcbCutoffJst,
                sectorCorrelationBps,
                regimeEnabled,
                dividendEnabled,
                dividendYieldBps,
                dividendMinHoldHours,
                dividendDailyCapMinor,
                limitOrdersEnabled,
                limitMaxPerPlayer,
                limitOrderTtlHours,
                newsMoveThresholdBps,
                DEFAULT_PERKS_ENABLED,
                DEFAULT_PERK_TIER1_MINOR,
                DEFAULT_PERK_TIER2_MINOR,
                DEFAULT_PERK_MIN_HOLD_HOURS,
                DEFAULT_EARNINGS_ENABLED,
                DEFAULT_EARNINGS_INTERVAL_TICKS,
                DEFAULT_EARNINGS_PREVIEW_LEAD_TICKS,
                DEFAULT_EARNINGS_BONUS_CAP_MINOR);
    }

    public MarketRules(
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
            long salesCoinsPerBp,
            long mobBaselinePerPeriod,
            long jobsBaselineCoinsPerPeriod,
            int meanReversionDeadbandBps,
            int meanReversionStrengthBps,
            int meanReversionCapBps,
            int fxHaltCooldownMinutes,
            FxSchedule.SettlementMode fxSettlementMode,
            String fxBojCutoffJst,
            String fxEcbCutoffJst) {
        this(
                feeBps,
                treasurySharePercent,
                baseUnitMinor,
                capInstrumentMinor,
                capPlayerMinor,
                capOrderMinor,
                capServerMinor,
                capProfitMinor,
                capIssueMinor,
                surplusCeilingMinor,
                noiseBps,
                dailyMoveBps,
                floorIndex,
                signalCapBps,
                mobBpsPerKill,
                jobsBpsPer100,
                blackoutSeconds,
                cooldownSeconds,
                fxMaxAgeDays,
                fxMaxJumpBps,
                historyLimit,
                capProfitJobsRatioScaled,
                salesSignalEnabled,
                salesCoinsPerBp,
                mobBaselinePerPeriod,
                jobsBaselineCoinsPerPeriod,
                meanReversionDeadbandBps,
                meanReversionStrengthBps,
                meanReversionCapBps,
                fxHaltCooldownMinutes,
                fxSettlementMode,
                fxBojCutoffJst,
                fxEcbCutoffJst,
                DEFAULT_SECTOR_CORRELATION_BPS,
                DEFAULT_REGIME_ENABLED,
                DEFAULT_DIVIDEND_ENABLED,
                DEFAULT_DIVIDEND_YIELD_BPS,
                DEFAULT_DIVIDEND_MIN_HOLD_HOURS,
                DEFAULT_DIVIDEND_DAILY_CAP_MINOR,
                DEFAULT_LIMIT_ORDERS_ENABLED,
                DEFAULT_LIMIT_MAX_PER_PLAYER,
                DEFAULT_LIMIT_ORDER_TTL_HOURS,
                DEFAULT_NEWS_MOVE_THRESHOLD_BPS);
    }

    public MarketRules(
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
        this(
                feeBps,
                treasurySharePercent,
                baseUnitMinor,
                capInstrumentMinor,
                capPlayerMinor,
                capOrderMinor,
                capServerMinor,
                capProfitMinor,
                capIssueMinor,
                surplusCeilingMinor,
                noiseBps,
                dailyMoveBps,
                floorIndex,
                signalCapBps,
                mobBpsPerKill,
                jobsBpsPer100,
                blackoutSeconds,
                cooldownSeconds,
                fxMaxAgeDays,
                fxMaxJumpBps,
                historyLimit,
                capProfitJobsRatioScaled,
                salesSignalEnabled,
                salesCoinsPerBp,
                DEFAULT_MOB_BASELINE,
                DEFAULT_JOBS_BASELINE_COINS,
                DEFAULT_MEAN_REVERSION_DEADBAND_BPS,
                DEFAULT_MEAN_REVERSION_STRENGTH_BPS,
                DEFAULT_MEAN_REVERSION_CAP_BPS,
                DEFAULT_FX_HALT_COOLDOWN_MINUTES,
                DEFAULT_FX_SETTLEMENT_MODE,
                FxSchedule.DEFAULT_BOJ_CUTOFF,
                FxSchedule.DEFAULT_ECB_CUTOFF);
    }

    public MarketRules(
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
            long salesCoinsPerBp,
            long mobBaselinePerPeriod,
            long jobsBaselineCoinsPerPeriod,
            int meanReversionDeadbandBps,
            int meanReversionStrengthBps,
            int meanReversionCapBps,
            int fxHaltCooldownMinutes) {
        this(
                feeBps,
                treasurySharePercent,
                baseUnitMinor,
                capInstrumentMinor,
                capPlayerMinor,
                capOrderMinor,
                capServerMinor,
                capProfitMinor,
                capIssueMinor,
                surplusCeilingMinor,
                noiseBps,
                dailyMoveBps,
                floorIndex,
                signalCapBps,
                mobBpsPerKill,
                jobsBpsPer100,
                blackoutSeconds,
                cooldownSeconds,
                fxMaxAgeDays,
                fxMaxJumpBps,
                historyLimit,
                capProfitJobsRatioScaled,
                salesSignalEnabled,
                salesCoinsPerBp,
                mobBaselinePerPeriod,
                jobsBaselineCoinsPerPeriod,
                meanReversionDeadbandBps,
                meanReversionStrengthBps,
                meanReversionCapBps,
                fxHaltCooldownMinutes,
                DEFAULT_FX_SETTLEMENT_MODE,
                FxSchedule.DEFAULT_BOJ_CUTOFF,
                FxSchedule.DEFAULT_ECB_CUTOFF);
    }

    public static MarketRules defaults() {
        return new MarketRules(
                50,
                50,
                10_000L,
                5_000_000L,
                15_000_000L,
                2_500_000L,
                50_000_000L,
                500_000L,
                1_000_000L,
                10_000_000L,
                40,
                800,
                2_000L,
                DEFAULT_SIGNAL_CAP_BPS,
                2,
                1,
                60,
                15,
                DEFAULT_FX_MAX_AGE_DAYS,
                800,
                24,
                5_000,
                true,
                100L,
                DEFAULT_MOB_BASELINE,
                DEFAULT_JOBS_BASELINE_COINS,
                DEFAULT_MEAN_REVERSION_DEADBAND_BPS,
                DEFAULT_MEAN_REVERSION_STRENGTH_BPS,
                DEFAULT_MEAN_REVERSION_CAP_BPS,
                DEFAULT_FX_HALT_COOLDOWN_MINUTES,
                DEFAULT_FX_SETTLEMENT_MODE,
                FxSchedule.DEFAULT_BOJ_CUTOFF,
                FxSchedule.DEFAULT_ECB_CUTOFF,
                DEFAULT_SECTOR_CORRELATION_BPS,
                DEFAULT_REGIME_ENABLED,
                DEFAULT_DIVIDEND_ENABLED,
                DEFAULT_DIVIDEND_YIELD_BPS,
                DEFAULT_DIVIDEND_MIN_HOLD_HOURS,
                DEFAULT_DIVIDEND_DAILY_CAP_MINOR,
                DEFAULT_LIMIT_ORDERS_ENABLED,
                DEFAULT_LIMIT_MAX_PER_PLAYER,
                DEFAULT_LIMIT_ORDER_TTL_HOURS,
                DEFAULT_NEWS_MOVE_THRESHOLD_BPS);
    }
}

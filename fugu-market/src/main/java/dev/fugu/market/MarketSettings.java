package dev.fugu.market;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public final class MarketSettings {
    public static final String DEFAULT_ESCROW = "00000000-0000-0000-0000-000000000002";

    private final JavaPlugin plugin;
    private final FileConfiguration config;
    private final AtomicBoolean warnedSignalCap = new AtomicBoolean(false);

    public MarketSettings(JavaPlugin plugin) {
        this.plugin = plugin;
        this.config = plugin.getConfig();
    }

    public MarketRules rules() {
        MarketRules defaults = MarketRules.defaults();
        return new MarketRules(
                clamp(config.getInt("fee-bps", defaults.feeBps()), 0, 1_000, defaults.feeBps()),
                FeeSplit.clampPercent(config.getInt("treasury-share-percent", defaults.treasurySharePercent())),
                coins("base-unit-coins", defaults.baseUnitMinor() / 100L),
                coins("cap-instrument-coins", defaults.capInstrumentMinor() / 100L),
                coins("cap-player-coins", defaults.capPlayerMinor() / 100L),
                coins("cap-order-coins", defaults.capOrderMinor() / 100L),
                coins("cap-server-coins", defaults.capServerMinor() / 100L),
                coins("cap-profit-coins", defaults.capProfitMinor() / 100L),
                coins("cap-issue-coins", defaults.capIssueMinor() / 100L),
                coins("escrow-surplus-coins", defaults.surplusCeilingMinor() / 100L),
                noiseBps(defaults.noiseBps()),
                clamp(config.getInt("daily-move-bps", defaults.dailyMoveBps()), 0, 10_000, defaults.dailyMoveBps()),
                Math.max(1L, config.getLong("floor-index", defaults.floorIndex())),
                signalCapBps(defaults.signalCapBps(), noiseBps(defaults.noiseBps())),
                clamp(config.getInt("mob-bps-per-kill", defaults.mobBpsPerKill()), 0, 100, defaults.mobBpsPerKill()),
                clamp(config.getInt("jobs-bps-per-100-coins", defaults.jobsBpsPer100()), 0, 100, defaults.jobsBpsPer100()),
                clamp(config.getInt("blackout-after-tick-seconds", defaults.blackoutSeconds()), 0, 3_600, defaults.blackoutSeconds()),
                clamp(config.getInt("trade-cooldown-seconds", defaults.cooldownSeconds()), 0, 3_600, defaults.cooldownSeconds()),
                clamp(config.getInt("fx-max-age-days", defaults.fxMaxAgeDays()), 1, 30, defaults.fxMaxAgeDays()),
                clamp(config.getInt("fx-max-jump-bps", defaults.fxMaxJumpBps()), 0, 10_000, defaults.fxMaxJumpBps()),
                clamp(config.getInt("history-points", defaults.historyLimit()), 2, 48, defaults.historyLimit()),
                jobsRatioScaled(defaults.capProfitJobsRatioScaled()),
                config.getBoolean("sales-signal-enabled", defaults.salesSignalEnabled()),
                salesCoinsPerBp(defaults.salesCoinsPerBp()),
                clampLong(config.getLong("mob-baseline-per-period", defaults.mobBaselinePerPeriod()), 0L, 10_000L, defaults.mobBaselinePerPeriod()),
                clampLong(config.getLong("jobs-baseline-coins-per-period", defaults.jobsBaselineCoinsPerPeriod()), 0L, 1_000_000L, defaults.jobsBaselineCoinsPerPeriod()),
                clamp(config.getInt("mean-reversion-deadband-bps", defaults.meanReversionDeadbandBps()), 0, 5_000, defaults.meanReversionDeadbandBps()),
                clamp(config.getInt("mean-reversion-strength-bps", defaults.meanReversionStrengthBps()), 0, 5_000, defaults.meanReversionStrengthBps()),
                clamp(config.getInt("mean-reversion-cap-bps", defaults.meanReversionCapBps()), 0, 500, defaults.meanReversionCapBps()),
                clamp(config.getInt("fx-halt-cooldown-minutes", defaults.fxHaltCooldownMinutes()), 0, 10_080, defaults.fxHaltCooldownMinutes()),
                fxSettlementMode(),
                fxBojCutoffJst(),
                fxEcbCutoffJst(),
                clamp(config.getInt("sector-correlation-bps", defaults.sectorCorrelationBps()), 0, 8_000, defaults.sectorCorrelationBps()),
                config.getBoolean("regime-enabled", defaults.regimeEnabled()),
                config.getBoolean("dividend-enabled", defaults.dividendEnabled()),
                clamp(config.getInt("dividend-yield-bps", defaults.dividendYieldBps()), 0, 500, defaults.dividendYieldBps()),
                clamp(config.getInt("dividend-min-hold-hours", defaults.dividendMinHoldHours()), 0, 168, defaults.dividendMinHoldHours()),
                coinsOrZero("dividend-daily-cap-coins", defaults.dividendDailyCapMinor() / 100L),
                config.getBoolean("limit-orders-enabled", defaults.limitOrdersEnabled()),
                clamp(config.getInt("limit-max-per-player", defaults.limitMaxPerPlayer()), 1, 50, defaults.limitMaxPerPlayer()),
                clamp(config.getInt("limit-order-ttl-hours", defaults.limitOrderTtlHours()), 1, 720, defaults.limitOrderTtlHours()),
                clamp(config.getInt("news-move-threshold-bps", defaults.newsMoveThresholdBps()), 50, 5_000, defaults.newsMoveThresholdBps()),
                config.getBoolean("perks-enabled", defaults.perksEnabled()),
                coins("perk-tier1-coins", defaults.perkTier1Minor() / 100L),
                coins("perk-tier2-coins", defaults.perkTier2Minor() / 100L),
                clamp(config.getInt("perk-min-hold-hours", defaults.perkMinHoldHours()), 0, 168, defaults.perkMinHoldHours()),
                config.getBoolean("earnings-enabled", defaults.earningsEnabled()),
                clamp(config.getInt("earnings-interval-ticks", defaults.earningsIntervalTicks()), 4, 720, defaults.earningsIntervalTicks()),
                clamp(config.getInt("earnings-preview-lead-ticks", defaults.earningsPreviewLeadTicks()), 1, 72, defaults.earningsPreviewLeadTicks()),
                coinsOrZero("earnings-bonus-cap-coins", defaults.earningsBonusCapMinor() / 100L));
    }

    /** Whole coins for 1 bp of sales signal. Out of range falls back to the default. */
    private long salesCoinsPerBp(long fallback) {
        long value = config.getLong("sales-coins-per-bp", fallback);
        if (value < 1L || value > 1_000_000L) {
            return fallback;
        }
        return value;
    }

    /** Parts per 10_000. 5_000 is half of today's Jobs gross. Out of range falls back to the default. */
    private int jobsRatioScaled(int fallback) {
        double raw = config.getDouble("cap-profit-jobs-ratio", fallback / 10_000d);
        if (Double.isNaN(raw) || raw < 0d || raw > 10d) {
            return fallback;
        }
        return (int) Math.round(raw * 10_000d);
    }

    public boolean allowAdminPrice() {
        return config.getBoolean("allow-admin-price", false);
    }

    public boolean boardEnabled() {
        return config.getBoolean("board-enabled", true);
    }

    public int boardMaxPerPlayer() {
        return clamp(config.getInt("board-max-per-player", 6), 1, 50, 6);
    }

    public int boardCycleSeconds() {
        return clamp(config.getInt("board-cycle-seconds", 20), 5, 600, 20);
    }

    public int boardViewDistance() {
        return clamp(config.getInt("board-view-distance", 48), 8, 128, 48);
    }

    public long boardPriceMinor(MarketBoardSize size) {
        if (size == null) {
            return 0L;
        }
        try {
            return switch (size) {
                case SIZE_1X1 -> boardCoins("board-price-1x1-coins", size.defaultPriceMinor() / MarketMath.MINOR_PER_COIN);
                case SIZE_2X2 -> boardCoins("board-price-2x2-coins", size.defaultPriceMinor() / MarketMath.MINOR_PER_COIN);
                case SIZE_4X4 -> boardCoins("board-price-4x4-coins", size.defaultPriceMinor() / MarketMath.MINOR_PER_COIN);
                case SIZE_6X2 -> boardCoins("board-price-6x2-coins", size.defaultPriceMinor() / MarketMath.MINOR_PER_COIN);
                case SIZE_2X6 -> boardCoins("board-price-2x6-coins", size.defaultPriceMinor() / MarketMath.MINOR_PER_COIN);
            };
        } catch (ArithmeticException ex) {
            // An out-of-range configured price must never crash the catalog; the equipment
            // provider treats values above the common ceiling as ineligible instead.
            return Long.MAX_VALUE;
        }
    }

    /**
     * Board price in minor units WITHOUT the {@code <= 0} default substitution {@link #coins}
     * applies elsewhere: a configured non-positive board price stays non-positive so the
     * equipment provider omits/rejects the SKU instead of silently selling at the default.
     * Only a missing key falls back to {@code defaultCoins}.
     */
    private long boardCoins(String path, long defaultCoins) {
        long value = config.getLong(path, defaultCoins);
        return Math.multiplyExact(value, MarketMath.MINOR_PER_COIN);
    }

    public int tickMinutes() {
        return Math.max(0, config.getInt("tick-minutes", 10));
    }

    public int fxCheckMinutes() {
        return Math.max(0, config.getInt("fx-check-minutes", 60));
    }

    public int fxTimeoutSeconds() {
        return clamp(config.getInt("fx-timeout-seconds", 10), 2, 30, 10);
    }

    public String bojUrl() {
        return config.getString(
                "boj-url",
                "https://www.stat-search.boj.or.jp/api/v1/getDataCode?format=json&lang=en&db=FM08&code=FXERD04&startDate=%s&endDate=%s");
    }

    public String ecbHistoryUrl() {
        return config.getString(
                "ecb-history-url", "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-hist-90d.xml");
    }

    public String ecbUrl() {
        return config.getString("ecb-url", "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml");
    }

    public String ecbFallbackUrl() {
        return config.getString(
                "ecb-fallback-url", "https://api.frankfurter.dev/v1/latest?from=EUR&to=JPY,USD&providers=ecb");
    }

    public int fxHistoryMonths() {
        return clamp(config.getInt("fx-history-months", 12), 1, 24, 12);
    }

    public FxSchedule.SettlementMode fxSettlementMode() {
        return FxSchedule.SettlementMode.parse(config.getString("fx-settlement-mode", "cutoff"));
    }

    public String fxBojCutoffJst() {
        return FxSchedule.normalizeCutoff(
                config.getString("fx-boj-cutoff-jst", FxSchedule.DEFAULT_BOJ_CUTOFF),
                FxSchedule.DEFAULT_BOJ_CUTOFF);
    }

    public String fxEcbCutoffJst() {
        return FxSchedule.normalizeCutoff(
                config.getString("fx-ecb-cutoff-jst", FxSchedule.DEFAULT_ECB_CUTOFF),
                FxSchedule.DEFAULT_ECB_CUTOFF);
    }

    public String currency() {
        String name = config.getString("currency", "fugu_coin");
        return name == null || name.isBlank() ? "fugu_coin" : name.trim();
    }

    public UUID treasuryId() {
        return uuid("treasury-player-uuid", FeeSplit.DEFAULT_TREASURY_UUID);
    }

    public UUID escrowId() {
        return uuid("escrow-player-uuid", DEFAULT_ESCROW);
    }

    private UUID uuid(String path, String fallback) {
        String raw = config.getString(path, fallback);
        try {
            return UUID.fromString(raw == null ? fallback : raw.trim());
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("bad " + path + "; using default");
            return UUID.fromString(fallback);
        }
    }

    private long coins(String path, long defaultCoins) {
        long value = config.getLong(path, defaultCoins);
        if (value <= 0) {
            value = defaultCoins;
        }
        return Math.multiplyExact(value, MarketMath.MINOR_PER_COIN);
    }

    private long coinsOrZero(String path, long defaultCoins) {
        long value = config.getLong(path, defaultCoins);
        if (value < 0) {
            value = defaultCoins;
        }
        return Math.multiplyExact(value, MarketMath.MINOR_PER_COIN);
    }

    private int noiseBps(int fallback) {
        return clamp(config.getInt("noise-bps", fallback), 0, 2_000, fallback);
    }

    private int signalCapBps(int fallback, int noiseBps) {
        int configured = config.getInt("signal-cap-bps", fallback);
        int effective = safeSignalCapBps(configured, noiseBps, fallback);
        if (effective != configured && warnedSignalCap.compareAndSet(false, true)) {
            plugin.getLogger()
                    .warning(
                            "market signal-cap-bps="
                                    + configured
                                    + " clamped to "
                                    + effective
                                    + " (noise-bps="
                                    + noiseBps
                                    + ")");
        }
        return effective;
    }

    /**
     * Enforces ECO-C09 invariant: when random noise is enabled ({@code noiseBps > 0}), signal cap
     * must stay strictly below noise and at most {@code fallback} (15 bps by default) even on old
     * server configs that still carry {@code signal-cap-bps: 40}.
     */
    static int safeSignalCapBps(int configured, int noiseBps, int fallback) {
        int bounded = clamp(configured, 0, 2_000, fallback);
        if (noiseBps > 0 && bounded >= noiseBps) {
            int ceiling = Math.min(fallback, Math.max(0, noiseBps - 1));
            return Math.min(bounded, ceiling);
        }
        return bounded;
    }

    private static int clamp(int value, int min, int max, int fallback) {
        if (value < min || value > max) {
            return fallback;
        }
        return value;
    }

    private static long clampLong(long value, long min, long max, long fallback) {
        if (value < min || value > max) {
            return fallback;
        }
        return value;
    }
}

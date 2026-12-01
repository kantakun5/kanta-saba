package dev.fugu.market;

import java.util.UUID;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public final class MarketSettings {
    public static final String DEFAULT_ESCROW = "00000000-0000-0000-0000-000000000002";

    private final JavaPlugin plugin;
    private final FileConfiguration config;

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
                clamp(config.getInt("noise-bps", defaults.noiseBps()), 0, 2_000, defaults.noiseBps()),
                clamp(config.getInt("daily-move-bps", defaults.dailyMoveBps()), 0, 10_000, defaults.dailyMoveBps()),
                Math.max(1L, config.getLong("floor-index", defaults.floorIndex())),
                clamp(config.getInt("signal-cap-bps", defaults.signalCapBps()), 0, 2_000, defaults.signalCapBps()),
                clamp(config.getInt("mob-bps-per-kill", defaults.mobBpsPerKill()), 0, 100, defaults.mobBpsPerKill()),
                clamp(config.getInt("jobs-bps-per-100-coins", defaults.jobsBpsPer100()), 0, 100, defaults.jobsBpsPer100()),
                clamp(config.getInt("blackout-after-tick-seconds", defaults.blackoutSeconds()), 0, 3_600, defaults.blackoutSeconds()),
                clamp(config.getInt("trade-cooldown-seconds", defaults.cooldownSeconds()), 0, 3_600, defaults.cooldownSeconds()),
                clamp(config.getInt("fx-max-age-days", defaults.fxMaxAgeDays()), 1, 30, defaults.fxMaxAgeDays()),
                clamp(config.getInt("fx-max-jump-bps", defaults.fxMaxJumpBps()), 0, 10_000, defaults.fxMaxJumpBps()),
                clamp(config.getInt("history-points", defaults.historyLimit()), 2, 48, defaults.historyLimit()),
                jobsRatioScaled(defaults.capProfitJobsRatioScaled()),
                config.getBoolean("sales-signal-enabled", defaults.salesSignalEnabled()),
                salesCoinsPerBp(defaults.salesCoinsPerBp()));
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

    public String ecbUrl() {
        return config.getString("ecb-url", "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml");
    }

    public String ecbFallbackUrl() {
        return config.getString(
                "ecb-fallback-url", "https://api.frankfurter.dev/v1/latest?from=EUR&to=JPY&providers=ecb");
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
        return safeCoinsToMinor(value, defaultCoins);
    }

    static long safeCoinsToMinor(long value, long defaultCoins) {
        long maxCoins = Long.MAX_VALUE / MarketMath.MINOR_PER_COIN;
        long fallback = defaultCoins <= 0 || defaultCoins > maxCoins ? 1L : defaultCoins;
        long chosen = value <= 0 || value > maxCoins ? fallback : value;
        return chosen * MarketMath.MINOR_PER_COIN;
    }

    private static int clamp(int value, int min, int max, int fallback) {
        if (value < min || value > max) {
            return fallback;
        }
        return value;
    }
}

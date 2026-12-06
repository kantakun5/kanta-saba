package dev.fugu.crafting;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import org.bukkit.configuration.file.FileConfiguration;

/** Immutable configuration for affix reroll pricing, currency, and safety confirmations. */
public final class RerollConfig {
    static final boolean DEFAULT_ENABLED = true;
    static final String DEFAULT_CURRENCY_ID = "fugu_coin";
    static final int DEFAULT_CURRENCY_SCALE = 2;
    static final long DEFAULT_FULL_BASE_COINS = 500L;
    static final long DEFAULT_FULL_MAX_COINS = 5000L;
    static final double DEFAULT_STEP_MULTIPLIER = 1.5;
    static final double DEFAULT_KEEP_RARITY_MAX_MULTIPLIER = 5.0;
    static final int DEFAULT_CONFIRM_HIGH_RARITY_SECONDS = 10;

    private final boolean enabled;
    private final String currencyId;
    private final int currencyScale;
    private final long fullBaseCoins;
    private final long fullMaxCoins;
    private final double stepMultiplier;
    private final double keepRarityMaxMultiplier;
    private final Map<Rarity, Long> keepRarityBaseCoins;
    private final int confirmHighRaritySeconds;

    private RerollConfig(
            boolean enabled,
            String currencyId,
            int currencyScale,
            long fullBaseCoins,
            long fullMaxCoins,
            double stepMultiplier,
            double keepRarityMaxMultiplier,
            Map<Rarity, Long> keepRarityBaseCoins,
            int confirmHighRaritySeconds) {
        this.enabled = enabled;
        this.currencyId = sanitizeCurrencyId(currencyId);
        this.currencyScale = clamp(currencyScale, 0, 4);
        this.fullBaseCoins = fullBaseCoins > 0L ? fullBaseCoins : DEFAULT_FULL_BASE_COINS;
        this.fullMaxCoins = fullMaxCoins > 0L ? Math.max(this.fullBaseCoins, fullMaxCoins) : Math.max(this.fullBaseCoins, DEFAULT_FULL_MAX_COINS);
        this.stepMultiplier = validMultiplier(stepMultiplier, DEFAULT_STEP_MULTIPLIER);
        this.keepRarityMaxMultiplier = validMultiplier(keepRarityMaxMultiplier, DEFAULT_KEEP_RARITY_MAX_MULTIPLIER);
        this.keepRarityBaseCoins = normalizeKeepRarityBaseCoins(keepRarityBaseCoins);
        this.confirmHighRaritySeconds = clamp(confirmHighRaritySeconds, 1, 60);
    }

    /** Returns the default B-160 reroll configuration. */
    public static RerollConfig defaults() {
        return new RerollConfig(
                DEFAULT_ENABLED,
                DEFAULT_CURRENCY_ID,
                DEFAULT_CURRENCY_SCALE,
                DEFAULT_FULL_BASE_COINS,
                DEFAULT_FULL_MAX_COINS,
                DEFAULT_STEP_MULTIPLIER,
                DEFAULT_KEEP_RARITY_MAX_MULTIPLIER,
                defaultKeepRarityMap(),
                DEFAULT_CONFIRM_HIGH_RARITY_SECONDS);
    }

    /** Creates a validated configuration from raw values (Bukkit-free for unit tests). */
    public static RerollConfig of(
            boolean enabled,
            String currencyId,
            int currencyScale,
            long fullBaseCoins,
            long fullMaxCoins,
            double stepMultiplier,
            double keepRarityMaxMultiplier,
            Map<Rarity, Long> keepRarityBaseCoins,
            int confirmHighRaritySeconds) {
        return new RerollConfig(
                enabled,
                currencyId,
                currencyScale,
                fullBaseCoins,
                fullMaxCoins,
                stepMultiplier,
                keepRarityMaxMultiplier,
                keepRarityBaseCoins,
                confirmHighRaritySeconds);
    }

    /** Loads reroll settings from {@code config.yml}, falling back per-field on invalid values. */
    public static RerollConfig load(FileConfiguration config) {
        if (config == null) {
            return defaults();
        }
        EnumMap<Rarity, Long> keepBases = new EnumMap<>(Rarity.class);
        for (Rarity rarity : Rarity.values()) {
            long fallback = defaultKeepRarityBase(rarity);
            keepBases.put(rarity, config.getLong("reroll.keep-rarity-base-coins." + rarity.id(), fallback));
        }
        return new RerollConfig(
                config.getBoolean("reroll.enabled", DEFAULT_ENABLED),
                config.getString("currency-id", DEFAULT_CURRENCY_ID),
                config.getInt("currency-scale", DEFAULT_CURRENCY_SCALE),
                config.getLong("reroll.full-base-coins", DEFAULT_FULL_BASE_COINS),
                config.getLong("reroll.full-max-coins", DEFAULT_FULL_MAX_COINS),
                config.getDouble("reroll.step-multiplier", DEFAULT_STEP_MULTIPLIER),
                config.getDouble("reroll.keep-rarity-max-multiplier", DEFAULT_KEEP_RARITY_MAX_MULTIPLIER),
                keepBases,
                config.getInt("reroll.confirm-high-rarity-seconds", DEFAULT_CONFIRM_HIGH_RARITY_SECONDS));
    }

    public boolean enabled() {
        return enabled;
    }

    public String currencyId() {
        return currencyId;
    }

    public int currencyScale() {
        return currencyScale;
    }

    public long fullBaseCoins() {
        return fullBaseCoins;
    }

    public long fullMaxCoins() {
        return fullMaxCoins;
    }

    public double stepMultiplier() {
        return stepMultiplier;
    }

    public double keepRarityMaxMultiplier() {
        return keepRarityMaxMultiplier;
    }

    public long keepRarityBaseCoins(Rarity rarity) {
        Rarity effective = rarity == null ? Rarity.COMMON : rarity;
        Long configured = keepRarityBaseCoins.get(effective);
        return configured != null ? configured : defaultKeepRarityBase(effective);
    }

    public int confirmHighRaritySeconds() {
        return confirmHighRaritySeconds;
    }

    private static String sanitizeCurrencyId(String raw) {
        return (raw == null || raw.isBlank()) ? DEFAULT_CURRENCY_ID : raw.trim();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double validMultiplier(double value, double fallback) {
        return (Double.isFinite(value) && value >= 1.0) ? value : fallback;
    }

    private static Map<Rarity, Long> normalizeKeepRarityBaseCoins(Map<Rarity, Long> input) {
        EnumMap<Rarity, Long> out = new EnumMap<>(Rarity.class);
        for (Rarity rarity : Rarity.values()) {
            Long raw = input == null ? null : input.get(rarity);
            long value = (raw != null && raw > 0L) ? raw : defaultKeepRarityBase(rarity);
            out.put(rarity, value);
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<Rarity, Long> defaultKeepRarityMap() {
        EnumMap<Rarity, Long> map = new EnumMap<>(Rarity.class);
        for (Rarity rarity : Rarity.values()) {
            map.put(rarity, defaultKeepRarityBase(rarity));
        }
        return map;
    }

    private static long defaultKeepRarityBase(Rarity rarity) {
        return switch (rarity) {
            case COMMON -> 500L;
            case UNCOMMON -> 800L;
            case RARE -> 1500L;
            case EPIC -> 3000L;
            case LEGENDARY -> 6000L;
        };
    }
}

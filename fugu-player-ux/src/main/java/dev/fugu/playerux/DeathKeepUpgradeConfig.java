package dev.fugu.playerux;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/** Configurable curves and caps for {@link DeathKeepUpgradeType}. */
public final class DeathKeepUpgradeConfig {
    public record Track(int maxLevel, double step, long baseCostMinor, double costMultiplier) {
        public Track {
            maxLevel = Math.max(0, maxLevel);
            step = Double.isFinite(step) ? Math.max(0.0d, step) : 0.0d;
            baseCostMinor = Math.max(1L, baseCostMinor);
            costMultiplier = Double.isFinite(costMultiplier) && costMultiplier >= 1.0d ? costMultiplier : 1.0d;
        }
    }

    private final Map<DeathKeepUpgradeType, Track> tracks;
    private final int minDiscountRatePercent;

    public DeathKeepUpgradeConfig(Map<DeathKeepUpgradeType, Track> tracks, int minDiscountRatePercent) {
        EnumMap<DeathKeepUpgradeType, Track> copy = new EnumMap<>(DeathKeepUpgradeType.class);
        for (DeathKeepUpgradeType type : DeathKeepUpgradeType.values()) {
            Track t = tracks == null ? null : tracks.get(type);
            copy.put(type, t != null ? t : defaultTrack(type));
        }
        this.tracks = Map.copyOf(copy);
        this.minDiscountRatePercent = Math.max(1, Math.min(100, minDiscountRatePercent));
    }

    public static DeathKeepUpgradeConfig defaults() {
        return new DeathKeepUpgradeConfig(Map.of(), 10);
    }

    public static DeathKeepUpgradeConfig from(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        EnumMap<DeathKeepUpgradeType, Track> tracks = new EnumMap<>(DeathKeepUpgradeType.class);
        tracks.put(
                DeathKeepUpgradeType.DISCOUNT,
                readTrack(section, "discount", null, "step-percent", defaultTrack(DeathKeepUpgradeType.DISCOUNT)));
        tracks.put(
                DeathKeepUpgradeType.TTL,
                readTrack(section, "ttl", null, "step-hours", defaultTrack(DeathKeepUpgradeType.TTL)));
        tracks.put(
                DeathKeepUpgradeType.FREE_SLOTS,
                readTrack(section, "free-slots", "free_slots", "step-slots", defaultTrack(DeathKeepUpgradeType.FREE_SLOTS)));
        int minRate = 10;
        ConfigurationSection discSec = section.getConfigurationSection("discount");
        if (discSec != null) {
            minRate = discSec.getInt("min-rate-percent", 10);
        }
        return new DeathKeepUpgradeConfig(tracks, minRate);
    }

    private static Track readTrack(
            ConfigurationSection root,
            String key,
            String altKey,
            String stepKey,
            Track fallback) {
        ConfigurationSection sec = root.getConfigurationSection(key);
        if (sec == null && altKey != null) {
            sec = root.getConfigurationSection(altKey);
        }
        if (sec == null) {
            return fallback;
        }
        int maxLv = sec.getInt("max-level", fallback.maxLevel());
        double step = sec.contains(stepKey) ? sec.getDouble(stepKey, fallback.step()) : sec.getDouble("step", fallback.step());
        long baseCost = sec.getLong("base-cost-minor", fallback.baseCostMinor());
        double mult = sec.getDouble("cost-multiplier", fallback.costMultiplier());
        return new Track(maxLv, step, baseCost, mult);
    }

    private static Track defaultTrack(DeathKeepUpgradeType type) {
        return switch (type) {
            case DISCOUNT -> new Track(10, 5.0d, 50_000L, 1.5d);
            case TTL -> new Track(10, 24.0d, 40_000L, 1.45d);
            case FREE_SLOTS -> new Track(10, 1.0d, 150_000L, 1.65d);
        };
    }

    public Track track(DeathKeepUpgradeType type) {
        return tracks.get(type);
    }

    public int maxLevel(DeathKeepUpgradeType type) {
        return tracks.get(type).maxLevel();
    }

    public int clampLevel(DeathKeepUpgradeType type, int level) {
        return Math.max(0, Math.min(maxLevel(type), level));
    }

    public int minDiscountRatePercent() {
        return minDiscountRatePercent;
    }

    public long costForNextLevel(DeathKeepUpgradeType type, int currentLevel) {
        Track track = tracks.get(type);
        int lv = Math.max(0, currentLevel);
        if (lv >= track.maxLevel()) {
            return 0L;
        }
        double raw = track.baseCostMinor() * Math.pow(track.costMultiplier(), lv);
        if (!Double.isFinite(raw) || raw >= Long.MAX_VALUE) {
            return Long.MAX_VALUE;
        }
        return Math.max(1L, Math.round(raw));
    }

    public double effectiveKeepRate(double baseKeepRate, int discountLevel) {
        Track track = tracks.get(DeathKeepUpgradeType.DISCOUNT);
        int lv = clampLevel(DeathKeepUpgradeType.DISCOUNT, discountLevel);
        double clampedBase = Double.isFinite(baseKeepRate) ? Math.max(0.0d, Math.min(1.0d, baseKeepRate)) : 0.8d;
        double discountFrac = (lv * track.step()) / 100.0d;
        double minFrac = minDiscountRatePercent / 100.0d;
        double raw = Math.max(minFrac, Math.min(1.0d, clampedBase - discountFrac));
        return BigDecimal.valueOf(raw).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }

    public long extraTtlHours(int ttlLevel) {
        Track track = tracks.get(DeathKeepUpgradeType.TTL);
        int lv = clampLevel(DeathKeepUpgradeType.TTL, ttlLevel);
        return Math.round(lv * track.step());
    }

    public long effectiveTtlMs(long baseTtlMs, int ttlLevel) {
        long extraMs = extraTtlHours(ttlLevel) * 3_600_000L;
        try {
            return Math.max(60_000L, Math.addExact(Math.max(60_000L, baseTtlMs), extraMs));
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    public int freeSlotCount(int freeSlotsLevel) {
        Track track = tracks.get(DeathKeepUpgradeType.FREE_SLOTS);
        int lv = clampLevel(DeathKeepUpgradeType.FREE_SLOTS, freeSlotsLevel);
        return (int) Math.max(0L, Math.round(lv * track.step()));
    }
}

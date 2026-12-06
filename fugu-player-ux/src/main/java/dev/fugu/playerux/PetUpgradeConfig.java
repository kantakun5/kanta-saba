package dev.fugu.playerux;

import java.util.EnumMap;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/** Configurable upgrade curves and effects for {@link PetUpgradeType}. */
public final class PetUpgradeConfig {
    public record Track(
            int maxLevel,
            double step,
            double baseValue,
            long baseCostMinor,
            double costMultiplier) {
        public Track {
            maxLevel = Math.max(0, maxLevel);
            step = Double.isFinite(step) ? Math.max(0.0d, step) : 0.0d;
            baseValue = Double.isFinite(baseValue) ? Math.max(0.0d, baseValue) : 0.0d;
            baseCostMinor = Math.max(1L, baseCostMinor);
            costMultiplier = Double.isFinite(costMultiplier) && costMultiplier >= 1.0d ? costMultiplier : 1.0d;
        }
    }

    private final Map<PetUpgradeType, Track> tracks;

    public PetUpgradeConfig(Map<PetUpgradeType, Track> tracks) {
        EnumMap<PetUpgradeType, Track> copy = new EnumMap<>(PetUpgradeType.class);
        for (PetUpgradeType type : PetUpgradeType.values()) {
            Track t = tracks == null ? null : tracks.get(type);
            copy.put(type, t != null ? t : defaultTrack(type));
        }
        this.tracks = Map.copyOf(copy);
    }

    public static PetUpgradeConfig defaults() {
        return new PetUpgradeConfig(Map.of());
    }

    public static PetUpgradeConfig from(ConfigurationSection section) {
        if (section == null) {
            return defaults();
        }
        EnumMap<PetUpgradeType, Track> tracks = new EnumMap<>(PetUpgradeType.class);
        for (PetUpgradeType type : PetUpgradeType.values()) {
            Track fallback = defaultTrack(type);
            ConfigurationSection sec = section.getConfigurationSection(type.id());
            if (sec == null) {
                tracks.put(type, fallback);
                continue;
            }
            int maxLv = sec.getInt("max-level", fallback.maxLevel());
            double step = sec.getDouble("step", fallback.step());
            double baseValue = sec.getDouble("base-radius", fallback.baseValue());
            long baseCost = sec.getLong("base-cost-minor", fallback.baseCostMinor());
            double mult = sec.getDouble("cost-multiplier", fallback.costMultiplier());
            tracks.put(type, new Track(maxLv, step, baseValue, baseCost, mult));
        }
        return new PetUpgradeConfig(tracks);
    }

    private static Track defaultTrack(PetUpgradeType type) {
        return switch (type) {
            case ATTACK -> new Track(15, 1.5d, 0.0d, 30_000L, 1.35d);
            case HEALTH -> new Track(15, 6.0d, 0.0d, 30_000L, 1.35d);
            case DEFENSE -> new Track(10, 4.0d, 0.0d, 40_000L, 1.4d);
            case SPEED -> new Track(10, 0.05d, 0.0d, 35_000L, 1.35d);
            case REGEN -> new Track(10, 0.5d, 0.0d, 45_000L, 1.4d);
            case PICKUP -> new Track(10, 1.5d, 3.0d, 80_000L, 1.45d);
        };
    }

    public Track track(PetUpgradeType type) {
        return tracks.get(type);
    }

    public int maxLevel(PetUpgradeType type) {
        return tracks.get(type).maxLevel();
    }

    public int clampLevel(PetUpgradeType type, int level) {
        return Math.max(0, Math.min(maxLevel(type), level));
    }

    public long costForNextLevel(PetUpgradeType type, int currentLevel) {
        Track track = tracks.get(type);
        int lv = Math.max(0, currentLevel);
        if (lv >= track.maxLevel()) {
            return 0L;
        }
        return PetUpgradeMath.upgradeCostMinor(track.baseCostMinor(), track.costMultiplier(), lv);
    }

    public double attackBonus(int level) {
        Track t = tracks.get(PetUpgradeType.ATTACK);
        return PetUpgradeMath.attackBonus(clampLevel(PetUpgradeType.ATTACK, level), t.step());
    }

    public double healthBonus(int level) {
        Track t = tracks.get(PetUpgradeType.HEALTH);
        return PetUpgradeMath.healthBonus(clampLevel(PetUpgradeType.HEALTH, level), t.step());
    }

    public double defenseReductionPercent(int level) {
        Track t = tracks.get(PetUpgradeType.DEFENSE);
        return PetUpgradeMath.defenseReductionPercent(clampLevel(PetUpgradeType.DEFENSE, level), t.step());
    }

    public double applyDefenseReduction(double damageAfterArmor, int level) {
        Track t = tracks.get(PetUpgradeType.DEFENSE);
        return PetUpgradeMath.applyDefenseReduction(
                damageAfterArmor, clampLevel(PetUpgradeType.DEFENSE, level), t.step());
    }

    public double speedScalar(int level) {
        Track t = tracks.get(PetUpgradeType.SPEED);
        return PetUpgradeMath.speedScalar(clampLevel(PetUpgradeType.SPEED, level), t.step());
    }

    public double regenPerCycle(int level) {
        Track t = tracks.get(PetUpgradeType.REGEN);
        return PetUpgradeMath.regenPerCycle(clampLevel(PetUpgradeType.REGEN, level), t.step());
    }

    public double pickupRadius(int level) {
        Track t = tracks.get(PetUpgradeType.PICKUP);
        return PetUpgradeMath.pickupRadius(
                clampLevel(PetUpgradeType.PICKUP, level), t.baseValue(), t.step());
    }
}

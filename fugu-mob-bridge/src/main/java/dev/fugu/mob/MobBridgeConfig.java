package dev.fugu.mob;

import java.util.List;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

public final class MobBridgeConfig {
    private final boolean enabled;
    private final boolean rainbowEnabled;
    private final double rainbowChance;
    private final double rainbowAnnounceRadius;
    private final double rainbowGearChance;
    private final double chance;
    private final int enchantLevelMin;
    private final int enchantLevelMax;
    private final boolean dropEquipment;
    private final boolean glow;
    private final boolean nameVisible;
    private final boolean healthNametag;
    private final double healthNametagRange;
    private final double healthNametagFovDegrees;
    private final List<String> skipScoreboardTags;
    private final PackSpawnConfig packSpawn;
    private final CrazyDropsConfig crazyDrops;
    private final KomaBattleConfig komaBattle;

    public MobBridgeConfig(FileConfiguration config) {
        this.enabled = config.getBoolean("enabled", true);
        this.rainbowEnabled = config.getBoolean("rainbow-enabled", true);
        this.rainbowChance =
                Math.min(1.0, Math.max(0.0, config.getDouble("rainbow-chance", 0.000001)));
        this.rainbowAnnounceRadius =
                Math.max(16.0, config.getDouble("rainbow-announce-radius", 100.0));
        this.rainbowGearChance =
                Math.min(1.0, Math.max(0.0, config.getDouble("rainbow-gear-chance", 0.25)));
        this.chance = Math.min(1.0, Math.max(0.0, config.getDouble("chance", 0.08)));
        int min = Math.max(1, config.getInt("enchant-level-min", 5));
        int max = Math.max(min, config.getInt("enchant-level-max", 25));
        this.enchantLevelMin = min;
        this.enchantLevelMax = max;
        this.dropEquipment = config.getBoolean("drop-equipment", false);
        this.glow = config.getBoolean("glow", true);
        this.nameVisible = config.getBoolean("name-visible", true);
        this.healthNametag = config.getBoolean("health-nametag", true);
        this.healthNametagRange = Math.max(8.0, config.getDouble("health-nametag-range", 32.0));
        this.healthNametagFovDegrees =
                Math.max(20.0, config.getDouble("health-nametag-fov-degrees", 70.0));
        this.skipScoreboardTags = List.copyOf(config.getStringList("skip-scoreboard-tags"));
        this.packSpawn = PackSpawnConfig.from(config.getConfigurationSection("pack-spawn"));
        this.crazyDrops = CrazyDropsConfig.from(config.getConfigurationSection("crazy-drops"));
        this.komaBattle = KomaBattleConfig.from(config.getConfigurationSection("koma-battle"));
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean rainbowEnabled() {
        return rainbowEnabled;
    }

    /** Fraction 0–1; default 0.000001 = 0.0001%. */
    public double rainbowChance() {
        return rainbowChance;
    }

    public double rainbowAnnounceRadius() {
        return rainbowAnnounceRadius;
    }

    public double rainbowGearChance() {
        return rainbowGearChance;
    }

    public double chance() {
        return chance;
    }

    public int enchantLevelMin() {
        return enchantLevelMin;
    }

    public int enchantLevelMax() {
        return enchantLevelMax;
    }

    public boolean dropEquipment() {
        return dropEquipment;
    }

    public boolean glow() {
        return glow;
    }

    public boolean nameVisible() {
        return nameVisible;
    }

    public boolean healthNametag() {
        return healthNametag;
    }

    public double healthNametagRange() {
        return healthNametagRange;
    }

    public double healthNametagFovDegrees() {
        return healthNametagFovDegrees;
    }

    public List<String> skipScoreboardTags() {
        return skipScoreboardTags;
    }

    public PackSpawnConfig packSpawn() {
        return packSpawn;
    }

    public CrazyDropsConfig crazyDrops() {
        return crazyDrops;
    }

    public KomaBattleConfig komaBattle() {
        return komaBattle;
    }

    /** Player-cluster crazy pack waves. */
    public record PackSpawnConfig(
            boolean enabled,
            int minPlayers,
            double clusterRadius,
            int checkIntervalSeconds,
            int cooldownSeconds,
            int packSizeMin,
            int packSizeMax,
            double spawnRadiusMin,
            double spawnRadiusMax,
            boolean announce) {
        static PackSpawnConfig from(ConfigurationSection section) {
            if (section == null) {
                return defaults();
            }
            int sizeMin = Math.max(1, section.getInt("pack-size-min", 4));
            int sizeMax = Math.max(sizeMin, section.getInt("pack-size-max", 7));
            double rMin = Math.max(8.0, section.getDouble("spawn-radius-min", 18.0));
            double rMax = Math.max(rMin, section.getDouble("spawn-radius-max", 32.0));
            return new PackSpawnConfig(
                    section.getBoolean("enabled", true),
                    Math.max(1, section.getInt("min-players", 2)),
                    Math.max(8.0, section.getDouble("cluster-radius", 48.0)),
                    Math.max(15, section.getInt("check-interval-seconds", 60)),
                    Math.max(30, section.getInt("cooldown-seconds", 600)),
                    sizeMin,
                    sizeMax,
                    rMin,
                    rMax,
                    section.getBoolean("announce", true));
        }

        static PackSpawnConfig defaults() {
            return new PackSpawnConfig(true, 2, 48.0, 60, 600, 4, 7, 18.0, 32.0, true);
        }
    }

    /** Single crazy-mob drop rates (never scaled by Looting). */
    public record CrazyDropsConfig(double ticketChance, double gearChance) {
        static CrazyDropsConfig from(ConfigurationSection section) {
            if (section == null) {
                return defaults();
            }
            double ticket =
                    Math.min(1.0, Math.max(0.0, section.getDouble("ticket-chance", 0.15)));
            double gear =
                    Math.min(1.0, Math.max(0.0, section.getDouble("gear-chance", 0.02)));
            return new CrazyDropsConfig(ticket, gear);
        }

        static CrazyDropsConfig defaults() {
            return new CrazyDropsConfig(0.15, 0.02);
        }
    }

    /** Koma Battle timings and consolation rewards. */
    public record KomaBattleConfig(
            int selectSeconds,
            int reselectSeconds,
            int consolationCoins,
            int consolationProofs,
            int huntAutoOpenDelayTicks) {
        static KomaBattleConfig from(ConfigurationSection section) {
            if (section == null) {
                return defaults();
            }
            return new KomaBattleConfig(
                    Math.max(3, section.getInt("select-seconds", 20)),
                    Math.max(3, section.getInt("reselect-seconds", 10)),
                    Math.max(0, section.getInt("consolation-coins", 50)),
                    Math.max(0, section.getInt("consolation-proofs", 1)),
                    Math.max(0, section.getInt("hunt-auto-open-delay-ticks", 60)));
        }

        static KomaBattleConfig defaults() {
            return new KomaBattleConfig(20, 10, 50, 1, 60);
        }
    }
}

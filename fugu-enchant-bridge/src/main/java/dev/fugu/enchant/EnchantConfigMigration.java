package dev.fugu.enchant;

import java.util.Map;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Migrates legacy {@code config.yml} files (v1 -> v2 -> v3 -> v4) on existing servers so safety
 * caps and new keys take effect automatically without overwriting admin customizations.
 *
 * <p>B-243a: {@link #migrateIfNeeded(FileConfiguration)} keeps its legacy contract; {@link
 * #migrateDetailed(FileConfiguration, Map)} adds the strict outcome classification used by the
 * plugin's two-stage parse (invalid/future versions are never rewritten). The v3 -> v4 step only
 * fills the six new BetterMending/AnvilUnlocker keys when missing, preserving intentional v3
 * {@code 0}/OFF values.
 */
final class EnchantConfigMigration {
    static final int CURRENT_VERSION = 4;

    /** Migration outcome classification (B-243a section 2.3). */
    enum MigrationStatus {
        UP_TO_DATE,
        MIGRATED,
        INVALID_VERSION,
        FUTURE_VERSION
    }

    /** Detailed migration outcome with the version found before migration (0 when unreadable). */
    record Outcome(MigrationStatus status, int oldVersion) {}

    private EnchantConfigMigration() {}

    static boolean migrateIfNeeded(FileConfiguration config) {
        return migrateDetailed(config, null).status() == MigrationStatus.MIGRATED;
    }

    /**
     * Migrates {@code config} to {@link #CURRENT_VERSION} when needed.
     *
     * @param rawMap raw top-level map from the strict SnakeYAML pre-parse, or {@code null} when no
     *     pre-parse result is available (version is then read from the config itself)
     */
    static Outcome migrateDetailed(FileConfiguration config, Map<?, ?> rawMap) {
        if (config == null) {
            return new Outcome(MigrationStatus.INVALID_VERSION, 0);
        }
        int version;
        if (rawMap != null) {
            if (!rawMap.containsKey("config-version")) {
                if (config.contains("config-version", true)) {
                    version = readVersion(config);
                    if (version <= 0) {
                        return new Outcome(MigrationStatus.INVALID_VERSION, version);
                    }
                } else {
                    version = 1;
                }
            } else {
                Object rawVersion = rawMap.get("config-version");
                if (rawVersion == null || !config.isInt("config-version")) {
                    return new Outcome(MigrationStatus.INVALID_VERSION, readVersionOrZero(rawVersion));
                }
                version = config.getInt("config-version");
                if (version <= 0) {
                    return new Outcome(MigrationStatus.INVALID_VERSION, version);
                }
            }
        } else {
            if (!config.contains("config-version", true)) {
                version = 1;
            } else {
                version = readVersion(config);
                if (!config.isInt("config-version") || version <= 0) {
                    return new Outcome(MigrationStatus.INVALID_VERSION, version);
                }
            }
        }
        if (version > CURRENT_VERSION) {
            return new Outcome(MigrationStatus.FUTURE_VERSION, version);
        }
        if (version >= CURRENT_VERSION) {
            return new Outcome(MigrationStatus.UP_TO_DATE, version);
        }
        applyMigration(config, version);
        return new Outcome(MigrationStatus.MIGRATED, version);
    }

    private static int readVersion(FileConfiguration config) {
        return config.isInt("config-version") ? config.getInt("config-version") : 0;
    }

    private static int readVersionOrZero(Object rawVersion) {
        return rawVersion instanceof Number number ? number.intValue() : 0;
    }

    private static void applyMigration(FileConfiguration config, int version) {
        if (version < 2) {
            upgradeDoubleIfNonPositive(config, "knockback-cap", 15.0);
            upgradeIntIfNonPositive(config, "frost-walker-radius-cap", 24);
            upgradeDoubleIfNonPositive(config, "soul-speed-scalar-cap", 5.0);
            upgradeIntIfNonPositive(config, "looting-rolls-cap", 128);
            upgradeIntIfNonPositive(config, "fortune-rolls-cap", 128);

            setDefaultIfMissing(config, "aqua-tunnel-max-breaks", 48);
            setDefaultIfMissing(config, "silk-chest-proc-chance-cap", 0.005);
            setDefaultIfMissing(config, "riptide-strength-cap", 8.0);
            setDefaultIfMissing(config, "wind-burst-up-cap", 8.0);
            setDefaultIfMissing(config, "wind-burst-forward-cap", 4.0);
        }
        if (version < 3) {
            upgradeDoubleIfNonPositive(config, "swift-sneak-speed-cap", 5.0);
            if (!config.contains("quick-charge-trident-base-ticks", true)
                    || config.getInt("quick-charge-trident-base-ticks", 20) == 20) {
                config.set("quick-charge-trident-base-ticks", 10);
            }
            setDefaultIfMissing(config, "depth-strider-water-speed-cap", 5.0);
            setDefaultIfMissing(config, "lunge-impulse-per-level", 0.458);
            setDefaultIfMissing(config, "lunge-impulse-cap", 5.0);
            setDefaultIfMissing(config, "lunge-exhaustion-per-level", 4.0);
            setDefaultIfMissing(config, "lunge-exhaustion-cap", 12.0);
            setDefaultIfMissing(config, "soft-caps.enchants.lunge", 2048);
        }
        if (version < 4) {
            // v3 -> v4: fill only the six new keys when missing; intentional v3 0/OFF stays.
            setDefaultIfMissing(config, "better-mending.enabled", true);
            setDefaultIfMissing(config, "better-mending.xp-per-click", 20);
            setDefaultIfMissing(config, "better-mending.repair-per-xp", 2);
            setDefaultIfMissing(config, "better-mending.cooldown-millis", 0);
            setDefaultIfMissing(config, "anvil-unlocker.enabled", true);
            setDefaultIfMissing(config, "anvil-unlocker.max-repair-cost", 32767);
        }

        config.set("config-version", CURRENT_VERSION);
    }

    private static void upgradeIntIfNonPositive(
            FileConfiguration config, String path, int defaultValue) {
        if (!config.contains(path, true) || config.getInt(path, 0) <= 0) {
            config.set(path, defaultValue);
        }
    }

    private static void upgradeDoubleIfNonPositive(
            FileConfiguration config, String path, double defaultValue) {
        if (!config.contains(path, true) || config.getDouble(path, 0.0) <= 0.0) {
            config.set(path, defaultValue);
        }
    }

    private static void setDefaultIfMissing(
            FileConfiguration config, String path, Object defaultValue) {
        if (!config.contains(path, true)) {
            config.set(path, defaultValue);
        }
    }
}

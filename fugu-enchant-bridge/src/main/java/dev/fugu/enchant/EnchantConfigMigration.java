package dev.fugu.enchant;

import org.bukkit.configuration.file.FileConfiguration;

/**
 * Migrates legacy v1 {@code config.yml} files on existing servers so B-150 safety caps and new
 * keys take effect automatically without overwriting positive admin customizations.
 */
final class EnchantConfigMigration {
    static final int CURRENT_VERSION = 2;

    private EnchantConfigMigration() {}

    static boolean migrateIfNeeded(FileConfiguration config) {
        if (config == null || config.getInt("config-version", 1) >= CURRENT_VERSION) {
            return false;
        }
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

        config.set("config-version", CURRENT_VERSION);
        return true;
    }

    private static void upgradeIntIfNonPositive(
            FileConfiguration config, String path, int defaultValue) {
        if (!config.isSet(path) || config.getInt(path, 0) <= 0) {
            config.set(path, defaultValue);
        }
    }

    private static void upgradeDoubleIfNonPositive(
            FileConfiguration config, String path, double defaultValue) {
        if (!config.isSet(path) || config.getDouble(path, 0.0) <= 0.0) {
            config.set(path, defaultValue);
        }
    }

    private static void setDefaultIfMissing(
            FileConfiguration config, String path, Object defaultValue) {
        if (!config.isSet(path)) {
            config.set(path, defaultValue);
        }
    }
}

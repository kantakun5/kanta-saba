package dev.fugu.enchant;

import org.bukkit.configuration.file.FileConfiguration;

/**
 * Migrates legacy v1/v2 {@code config.yml} files on existing servers so B-150/B-153 safety caps
 * and new keys take effect automatically without overwriting positive admin customizations.
 */
final class EnchantConfigMigration {
    static final int CURRENT_VERSION = 3;

    private EnchantConfigMigration() {}

    static boolean migrateIfNeeded(FileConfiguration config) {
        if (config == null) {
            return false;
        }
        int version = config.contains("config-version", true) ? config.getInt("config-version", 1) : 1;
        if (version >= CURRENT_VERSION) {
            return false;
        }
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

        config.set("config-version", CURRENT_VERSION);
        return true;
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

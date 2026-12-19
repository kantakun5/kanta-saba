package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EnchantConfigMigrationV4Test {
    @Test
    void v1MigratesThroughV4WithNewKeyDefaults() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("knockback-cap", 0);
        Map<String, Object> raw = Map.of("knockback-cap", 0);

        EnchantConfigMigration.Outcome outcome = EnchantConfigMigration.migrateDetailed(config, raw);

        assertEquals(EnchantConfigMigration.MigrationStatus.MIGRATED, outcome.status());
        assertEquals(1, outcome.oldVersion());
        assertEquals(4, config.getInt("config-version"));
        assertEquals(4, EnchantConfigMigration.CURRENT_VERSION);
        assertEquals(15.0, config.getDouble("knockback-cap"), 1e-9);
        assertTrue(config.getBoolean("better-mending.enabled"));
        assertEquals(20, config.getInt("better-mending.xp-per-click"));
        assertEquals(2, config.getInt("better-mending.repair-per-xp"));
        assertEquals(0, config.getInt("better-mending.cooldown-millis"));
        assertTrue(config.getBoolean("anvil-unlocker.enabled"));
        assertEquals(32767, config.getInt("anvil-unlocker.max-repair-cost"));
    }

    @Test
    void v3IntentionalZerosAndOffArePreserved() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("config-version", 3);
        config.set("swift-sneak-speed-cap", 0);
        config.set("better-mending.enabled", false);
        config.set("better-mending.xp-per-click", 0);
        config.set("better-mending.repair-per-xp", 0);
        config.set("anvil-unlocker.max-repair-cost", 0);
        Map<String, Object> raw = Map.of("config-version", 3);

        EnchantConfigMigration.Outcome outcome = EnchantConfigMigration.migrateDetailed(config, raw);

        assertEquals(EnchantConfigMigration.MigrationStatus.MIGRATED, outcome.status());
        assertEquals(3, outcome.oldVersion());
        assertEquals(4, config.getInt("config-version"));
        // v3 -> v4 fills only missing keys; explicit 0/OFF values survive untouched.
        assertFalse(config.getBoolean("better-mending.enabled"));
        assertEquals(0, config.getInt("better-mending.xp-per-click"));
        assertEquals(0, config.getInt("better-mending.repair-per-xp"));
        assertEquals(0, config.getInt("anvil-unlocker.max-repair-cost"));
        assertEquals(0, config.getInt("better-mending.cooldown-millis"));
        assertTrue(config.getBoolean("anvil-unlocker.enabled"));
        assertEquals(0.0, config.getDouble("swift-sneak-speed-cap"), 1e-9);
    }

    @Test
    void upToDateV4IsUnchanged() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("config-version", 4);
        config.set("better-mending.xp-per-click", 99);

        EnchantConfigMigration.Outcome outcome =
                EnchantConfigMigration.migrateDetailed(config, Map.of("config-version", 4));

        assertEquals(EnchantConfigMigration.MigrationStatus.UP_TO_DATE, outcome.status());
        assertEquals(4, outcome.oldVersion());
        assertEquals(99, config.getInt("better-mending.xp-per-click"));
        assertFalse(EnchantConfigMigration.migrateIfNeeded(config));
    }

    @Test
    void futureVersionIsNeverRewritten() {
        YamlConfiguration config = new YamlConfiguration();
        config.set("config-version", 5);
        config.set("sentinel", "keep");

        EnchantConfigMigration.Outcome outcome =
                EnchantConfigMigration.migrateDetailed(config, Map.of("config-version", 5));

        assertEquals(EnchantConfigMigration.MigrationStatus.FUTURE_VERSION, outcome.status());
        assertEquals(5, outcome.oldVersion());
        assertEquals(5, config.getInt("config-version"));
        assertEquals("keep", config.getString("sentinel"));
        assertFalse(config.contains("better-mending.enabled", true));
    }

    @Test
    void nullAndNonPositiveVersionsAreInvalid() {
        YamlConfiguration nullConfig = new YamlConfiguration();
        Map<String, Object> nullRaw = new HashMap<>();
        nullRaw.put("config-version", null);
        EnchantConfigMigration.Outcome nullOutcome =
                EnchantConfigMigration.migrateDetailed(nullConfig, nullRaw);
        assertEquals(EnchantConfigMigration.MigrationStatus.INVALID_VERSION, nullOutcome.status());
        assertEquals(0, nullOutcome.oldVersion());
        assertFalse(nullConfig.contains("config-version", true));

        YamlConfiguration zeroConfig = new YamlConfiguration();
        zeroConfig.set("config-version", 0);
        EnchantConfigMigration.Outcome zeroOutcome =
                EnchantConfigMigration.migrateDetailed(zeroConfig, Map.of("config-version", 0));
        assertEquals(EnchantConfigMigration.MigrationStatus.INVALID_VERSION, zeroOutcome.status());
        assertEquals(0, zeroConfig.getInt("config-version"));
    }

    @Test
    void migrateIfNeededCompatibilityAndConfigPropagation() {
        YamlConfiguration legacy = new YamlConfiguration();
        assertTrue(EnchantConfigMigration.migrateIfNeeded(legacy));
        assertEquals(4, legacy.getInt("config-version"));
        assertFalse(EnchantConfigMigration.migrateIfNeeded(legacy));

        EnchantBridgeConfig allowed = new EnchantBridgeConfig(legacy);
        assertTrue(allowed.additionalFeaturesAllowed());
        assertTrue(allowed.betterMendingEnabled());
        assertEquals(20L, allowed.betterMendingXpPerClick());
        assertEquals(2L, allowed.betterMendingRepairPerXp());
        assertEquals(0L, allowed.betterMendingCooldownMillis());
        assertTrue(allowed.anvilUnlockerEnabled());
        assertEquals(32767, allowed.anvilUnlockerMaxRepairCost());

        EnchantBridgeConfig blocked = new EnchantBridgeConfig(legacy, false);
        assertFalse(blocked.additionalFeaturesAllowed());
    }
}

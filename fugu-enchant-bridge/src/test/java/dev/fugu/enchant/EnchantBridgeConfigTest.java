package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EnchantBridgeConfigTest {
    @Test
    void clampsBonusDamage() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("bonus-damage-cap", 50.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(50.0, cfg.clampBonusDamage(999.0), 1e-9);
        assertEquals(0.0, cfg.clampBonusDamage(-1.0), 1e-9);
    }

    @Test
    void zeroBonusDamageFallsBackToLockedCeiling() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("bonus-damage-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(9_999.0, cfg.clampBonusDamage(9_999.0), 1e-9);
        assertEquals(10_240.0, cfg.clampBonusDamage(99_999.0), 1e-9);
    }

    @Test
    void softProtectionAndFlatCap() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("protection-level-soft-cap", 20);
        yaml.set("protection-flat-cap", 10.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(20, cfg.softProtectionLevel(2048));
        assertEquals(10.0, cfg.clampFlatProtection(99.0), 1e-9);
        assertEquals(5.0, cfg.clampFlatProtection(5.0), 1e-9);
    }
}

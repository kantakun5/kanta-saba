package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
    void unlimitedBonusDamageWhenCapZero() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("bonus-damage-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(9999.0, cfg.clampBonusDamage(9999.0), 1e-9);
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

    @Test
    void protectionInvincibleLevelDefaultsTo2048() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(2048, cfg.protectionInvincibleLevel());
    }

    @Test
    void protectionReductionRatioIsLinearUntilInvincible() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(0.0, cfg.protectionReductionRatio(0, 2048), 1e-12);
        assertEquals(0.0, cfg.protectionReductionRatio(-5, 2048), 1e-12);
        assertEquals(40.0 / 2048.0, cfg.protectionReductionRatio(40, 2048), 1e-12);
        assertEquals(0.5, cfg.protectionReductionRatio(1024, 2048), 1e-12);
        assertEquals(1.0, cfg.protectionReductionRatio(2048, 2048), 1e-12);
        assertEquals(1.0, cfg.protectionReductionRatio(99999, 2048), 1e-12);
        assertEquals(0.0, cfg.protectionReductionRatio(100, 0), 1e-12);
    }

    @Test
    void protectionReductionRatioUsesConfiguredInvincibleLevel() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("protection-invincible-level", 1000);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(1000, cfg.protectionInvincibleLevel());
        assertEquals(0.5, cfg.protectionReductionRatio(500), 1e-12);
        assertEquals(1.0, cfg.protectionReductionRatio(1000), 1e-12);
    }

    @Test
    void thornsDefaultsAndInstantKillGate() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(80.0, cfg.thornsReflectPercentBelowMax(), 1e-9);
        assertEquals(500.0, cfg.thornsReflectPercentAtMax(), 1e-9);
        assertTrue(cfg.thornsInstantKillAtCap());
        assertTrue(cfg.thornsIsInstantKill(2048, 2048));
        assertFalse(cfg.thornsIsInstantKill(1000, 2048));
        assertEquals(80.0 * 1000.0 / 2048.0, cfg.thornsReflectPercent(1000, 2048), 1e-9);
    }

    @Test
    void bindingDeathsUseQuarterLevel() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(1, cfg.bindingDeathsRequired(1));
        assertEquals(2, cfg.bindingDeathsRequired(8));
        assertEquals(10, cfg.bindingDeathsRequired(40));
        assertEquals(512, cfg.bindingDeathsRequired(2048));
    }
}

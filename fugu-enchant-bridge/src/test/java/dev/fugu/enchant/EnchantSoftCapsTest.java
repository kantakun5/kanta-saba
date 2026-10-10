package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EnchantSoftCapsTest {
    @Test
    void absoluteDefaultsWithoutEnchantRegistry() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.mode", "absolute");
        yaml.set("soft-caps.default", 10);
        yaml.set("soft-caps.combat", 32);
        yaml.set("soft-caps.protection", 20);
        EnchantSoftCaps caps = new EnchantSoftCaps(yaml);
        assertEquals(10, caps.resolve(null));
        assertEquals(10, caps.soft(null, 99));
    }

    @Test
    void legacyProtectionSoftCap() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("protection-level-soft-cap", 15);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(15, cfg.protectionLevelSoftCap());
        assertEquals(15, cfg.softProtectionLevel(2048));
    }

    @Test
    void nestedProtectionOverridesLegacy() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("protection-level-soft-cap", 15);
        yaml.set("soft-caps.protection", 25);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(25, cfg.protectionLevelSoftCap());
    }

    @Test
    void protectionEnchantOverrideReaches2048() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.protection", 20);
        yaml.set("soft-caps.enchants.protection", 2048);
        yaml.set("protection-per-level", 0.5);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("protection"));
        assertEquals(20, cfg.softCapKey("fire_protection"));
        assertEquals(1024.0, cfg.protectionPerLevel() * 2048, 1e-9);
    }

    @Test
    void fireProtectionMatchesProtectionScale() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.fire_protection", 2048);
        yaml.set("fire-protection-per-level", 0.5);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("fire_protection"));
        assertEquals(1024.0, cfg.fireProtectionPerLevel() * 2048, 1e-9);
        assertEquals(1024, cfg.fireBurnReduceTicks(2048));
    }

    @Test
    void blastProtectionMatchesProtectionScale() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.blast_protection", 2048);
        yaml.set("blast-protection-per-level", 0.5);
        yaml.set("blast-knockback-reduce-per-level", 0.5);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("blast_protection"));
        assertEquals(1024.0, cfg.blastProtectionPerLevel() * 2048, 1e-9);
        assertEquals(1024.0, cfg.blastKnockbackReduce(2048), 1e-9);
    }

    @Test
    void projectileProtectionMatchesProtectionScale() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.projectile_protection", 2048);
        yaml.set("projectile-protection-per-level", 0.5);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("projectile_protection"));
        assertEquals(1024.0, cfg.projectileProtectionPerLevel() * 2048, 1e-9);
    }

    @Test
    void featherFallingMatchesProtectionScale() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.feather_falling", 2048);
        yaml.set("feather-falling-per-level", 0.5);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("feather_falling"));
        assertEquals(1024.0, cfg.featherFallingPerLevel() * 2048, 1e-9);
    }

    @Test
    void thornsMatchesProtectionScaleAlwaysReflects() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("thorns-reflect-percent-at-max", 500.0);
        yaml.set("thorns-chance-per-piece", 0.20);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("thorns"));
        assertEquals(500.0, cfg.thornsReflectPercent(2048, 2048), 1e-9);
        assertEquals(250.0, cfg.thornsReflectPercent(1024, 2048), 1e-9);
        assertEquals(50.0, cfg.thornsReflectDamage(2048, 2048, 10.0), 1e-9);
        assertEquals(0.20, cfg.thornsProcChance(1), 1e-9);
        assertEquals(1.0, cfg.thornsProcChance(5), 1e-9);
        assertEquals(1.0, cfg.thornsProcChance(6), 1e-9);
    }
}
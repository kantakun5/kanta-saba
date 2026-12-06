package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("protection"));
        assertEquals(20, cfg.softCapKey("fire_protection"));
        assertEquals(1.0, cfg.protectionReductionRatio(2048), 1e-9);
        assertEquals(40.0 / 2048.0, cfg.protectionReductionRatio(40), 1e-12);
    }

    @Test
    void fireProtectionUsesProtectionRatioAndKeepsBurnCut() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.fire_protection", 2048);
        yaml.set("protection-invincible-level", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("fire_protection"));
        assertEquals(1.0, cfg.protectionReductionRatio(2048), 1e-9);
        assertEquals(1024, cfg.fireBurnReduceTicks(2048));
    }

    @Test
    void blastProtectionUsesProtectionRatioAndKeepsKnockbackCut() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.blast_protection", 2048);
        yaml.set("protection-invincible-level", 2048);
        yaml.set("blast-knockback-reduce-per-level", 0.5);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("blast_protection"));
        assertEquals(1.0, cfg.protectionReductionRatio(2048), 1e-9);
        assertEquals(1024.0, cfg.blastKnockbackReduce(2048), 1e-9);
    }

    @Test
    void projectileProtectionUsesProtectionRatio() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.projectile_protection", 2048);
        yaml.set("protection-invincible-level", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("projectile_protection"));
        assertEquals(1.0, cfg.protectionReductionRatio(2048), 1e-9);
    }

    @Test
    void featherFallingUsesProtectionRatio() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.feather_falling", 2048);
        yaml.set("protection-invincible-level", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("feather_falling"));
        assertEquals(1.0, cfg.protectionReductionRatio(2048), 1e-9);
    }

    @Test
    void thornsRampsBelowCapAndInstaKillsAtCap() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("thorns-reflect-percent-below-max", 80.0);
        yaml.set("thorns-reflect-percent-at-max", 500.0);
        yaml.set("thorns-instant-kill-at-cap", true);
        yaml.set("thorns-chance-per-piece", 0.20);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("thorns"));
        assertEquals(500.0, cfg.thornsReflectPercent(2048, 2048), 1e-9);
        assertEquals(40.0, cfg.thornsReflectPercent(1024, 2048), 1e-9);
        assertEquals(79.9609375, cfg.thornsReflectPercent(2047, 2048), 1e-9);
        assertEquals(50.0, cfg.thornsReflectDamage(2048, 2048, 10.0), 1e-9);
        assertTrue(cfg.thornsIsInstantKill(2048, 2048));
        assertFalse(cfg.thornsIsInstantKill(2047, 2048));
        assertFalse(cfg.thornsIsInstantKill(1000, 2048));
        assertEquals(0.20, cfg.thornsProcChance(1), 1e-9);
        assertEquals(1.0, cfg.thornsProcChance(5), 1e-9);
        assertEquals(1.0, cfg.thornsProcChance(6), 1e-9);
    }
}
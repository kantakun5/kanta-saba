package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.junit.jupiter.api.Test;

/** B-131 PC-05: Thorns keeps 500% but never reflects a THORNS hit or a nested reflection. */
final class ThornsRecursionTest {
    @Test
    void thornsTaggedDamageNeverReflectsAgain() {
        assertFalse(ArmorEnchantListener.canReflect(DamageCause.THORNS, false, 0));
        assertFalse(ArmorEnchantListener.canReflect(DamageCause.THORNS, false, 1));
        assertTrue(ArmorEnchantListener.canReflect(DamageCause.ENTITY_ATTACK, false, 0));
        assertTrue(ArmorEnchantListener.canReflect(DamageCause.PROJECTILE, false, 0));
    }

    @Test
    void nestedReflectionStopsAtDepthOne() {
        assertEquals(1, ArmorEnchantListener.MAX_REFLECT_DEPTH);
        assertFalse(ArmorEnchantListener.canReflect(DamageCause.ENTITY_ATTACK, false, 1));
        assertFalse(ArmorEnchantListener.canReflect(DamageCause.ENTITY_ATTACK, false, 2));
    }

    @Test
    void attackerEqualsVictimNeverReflects() {
        assertFalse(ArmorEnchantListener.canReflect(DamageCause.ENTITY_ATTACK, true, 0));
        assertFalse(ArmorEnchantListener.canReflect(DamageCause.THORNS, true, 0));
    }

    @Test
    void reflectedDamageDoesNotGetWeaponEnchantBonuses() {
        assertTrue(CombatEnchantListener.appliesToDamageCause(DamageCause.ENTITY_ATTACK));
        assertTrue(CombatEnchantListener.appliesToDamageCause(DamageCause.PROJECTILE));
        assertFalse(CombatEnchantListener.appliesToDamageCause(DamageCause.THORNS));
    }

    @Test
    void procChanceReachesOneAtFivePieces() {
        EnchantBridgeConfig cfg = config();
        assertEquals(0.20, cfg.thornsProcChance(1), 1e-9);
        assertEquals(0.80, cfg.thornsProcChance(4), 1e-9);
        assertEquals(1.00, cfg.thornsProcChance(5), 1e-9);
        assertEquals(1.00, cfg.thornsProcChance(9), 1e-9);
    }

    @Test
    void fiveHundredPercentIsKeptAtSoftCap() {
        EnchantBridgeConfig cfg = config();
        assertEquals(500.0, cfg.thornsReflectPercent(2048, 2048), 1e-9);
        // 500% of 10 = 50 reflected damage.
        assertEquals(50.0, cfg.thornsReflectDamage(2048, 2048, 10.0), 1e-9);
        // One side only at 100%: exactly the incoming damage, no amplification.
        YamlConfiguration hundred = new YamlConfiguration();
        hundred.set("thorns-reflect-percent-at-max", 100.0);
        EnchantBridgeConfig hundredCfg = new EnchantBridgeConfig(hundred);
        assertEquals(10.0, hundredCfg.thornsReflectDamage(2048, 2048, 10.0), 1e-9);
    }

    @Test
    void invalidIncomingDamageDoesNotReflect() {
        EnchantBridgeConfig cfg = config();
        assertEquals(0.0, cfg.thornsReflectDamage(2048, 2048, Double.NaN), 1e-9);
        assertEquals(0.0, cfg.thornsReflectDamage(2048, 2048, Double.POSITIVE_INFINITY), 1e-9);
        assertEquals(0.0, cfg.thornsReflectDamage(2048, 2048, -1.0), 1e-9);
    }

    private static EnchantBridgeConfig config() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.enchants.thorns", 2048);
        yaml.set("thorns-reflect-percent-at-max", 500.0);
        yaml.set("thorns-chance-per-piece", 0.20);
        return new EnchantBridgeConfig(yaml);
    }
}

package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

final class B153Lane2AEffectsAndLungeTest {
    private static YamlConfiguration loadBundledConfig() throws Exception {
        try (InputStream in = B153Lane2AEffectsAndLungeTest.class.getResourceAsStream("/config.yml")) {
            assertNotNull(in, "bundled config.yml must exist on test classpath");
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
    }

    @Test
    void bundledConfigHasV3DefaultsAndLungeSoftCap() throws Exception {
        YamlConfiguration bundled = loadBundledConfig();
        assertEquals(4, bundled.getInt("config-version"));
        assertEquals(4, EnchantConfigMigration.CURRENT_VERSION);
        assertFalse(EnchantConfigMigration.migrateIfNeeded(bundled));

        EnchantBridgeConfig cfg = new EnchantBridgeConfig(bundled);
        assertEquals(5.0, cfg.depthStriderWaterSpeedCap(), 1e-9);
        assertEquals(5.0, cfg.swiftSneakSpeedCap(), 1e-9);
        assertEquals(0.458, cfg.lungeImpulsePerLevel(), 1e-9);
        assertEquals(5.0, cfg.lungeImpulseCap(), 1e-9);
        assertEquals(4.0, cfg.lungeExhaustionPerLevel(), 1e-9);
        assertEquals(12.0, cfg.lungeExhaustionCap(), 1e-9);
        assertEquals(2048, cfg.softCapKey("lunge"));
        assertEquals(10, cfg.quickChargeTicks(0, 2048, Material.TRIDENT));
        assertEquals(6, cfg.quickChargeTicks(1024, 2048, Material.TRIDENT));
        assertEquals(1, cfg.quickChargeTicks(2048, 2048, Material.TRIDENT));
    }

    @Test
    void lungeFallsBackToCombatCategoryWhenOverrideMissing() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("soft-caps.mode", "absolute");
        yaml.set("soft-caps.combat", 42);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(42, cfg.softCapKey("lunge"));
    }

    @Test
    void migrationV1ToV3WithCopyDefaultsTrueUpgradesAllKeys() throws Exception {
        YamlConfiguration bundled = loadBundledConfig();
        YamlConfiguration v1 = new YamlConfiguration();
        v1.set("knockback-cap", 0);
        v1.set("frost-walker-radius-cap", 0);
        v1.set("soul-speed-scalar-cap", 0);
        v1.set("looting-rolls-cap", 0);
        v1.set("fortune-rolls-cap", 0);
        v1.set("swift-sneak-speed-cap", 0);
        v1.setDefaults(bundled);
        v1.options().copyDefaults(true);

        assertTrue(EnchantConfigMigration.migrateIfNeeded(v1));
        assertEquals(4, v1.getInt("config-version"));
        assertEquals(15.0, v1.getDouble("knockback-cap"), 1e-9);
        assertEquals(24, v1.getInt("frost-walker-radius-cap"));
        assertEquals(5.0, v1.getDouble("soul-speed-scalar-cap"), 1e-9);
        assertEquals(128, v1.getInt("looting-rolls-cap"));
        assertEquals(128, v1.getInt("fortune-rolls-cap"));
        assertEquals(5.0, v1.getDouble("swift-sneak-speed-cap"), 1e-9);
        assertEquals(5.0, v1.getDouble("depth-strider-water-speed-cap"), 1e-9);
        assertEquals(0.458, v1.getDouble("lunge-impulse-per-level"), 1e-9);
        assertEquals(5.0, v1.getDouble("lunge-impulse-cap"), 1e-9);
        assertEquals(4.0, v1.getDouble("lunge-exhaustion-per-level"), 1e-9);
        assertEquals(12.0, v1.getDouble("lunge-exhaustion-cap"), 1e-9);
        assertEquals(2048, v1.getInt("soft-caps.enchants.lunge"));
        assertEquals(10, v1.getInt("quick-charge-trident-base-ticks"));
        assertTrue(v1.contains("depth-strider-water-speed-cap", true));
        assertTrue(v1.contains("soft-caps.enchants.lunge", true));
        assertFalse(EnchantConfigMigration.migrateIfNeeded(v1));
    }

    @Test
    void migrationV2ToV3WithCopyDefaultsTrueUpgradesSwiftSneakAndSetsV3Keys() throws Exception {
        YamlConfiguration bundled = loadBundledConfig();
        YamlConfiguration v2 = new YamlConfiguration();
        v2.set("config-version", 2);
        v2.set("knockback-cap", 0);
        v2.set("swift-sneak-speed-cap", 0);
        v2.set("quick-charge-trident-base-ticks", 20);
        v2.setDefaults(bundled);
        v2.options().copyDefaults(true);

        assertTrue(EnchantConfigMigration.migrateIfNeeded(v2));
        assertEquals(4, v2.getInt("config-version"));
        // v1->v2 step must not re-run on v2 configs
        assertEquals(0.0, v2.getDouble("knockback-cap"), 1e-9);
        // v2->v3 upgrades swift-sneak-speed-cap <= 0 -> 5.0 and sets missing v3 keys
        assertEquals(5.0, v2.getDouble("swift-sneak-speed-cap"), 1e-9);
        assertEquals(5.0, v2.getDouble("depth-strider-water-speed-cap"), 1e-9);
        assertEquals(0.458, v2.getDouble("lunge-impulse-per-level"), 1e-9);
        assertEquals(5.0, v2.getDouble("lunge-impulse-cap"), 1e-9);
        assertEquals(4.0, v2.getDouble("lunge-exhaustion-per-level"), 1e-9);
        assertEquals(12.0, v2.getDouble("lunge-exhaustion-cap"), 1e-9);
        assertEquals(2048, v2.getInt("soft-caps.enchants.lunge"));
        assertEquals(10, v2.getInt("quick-charge-trident-base-ticks"));
        assertTrue(v2.contains("depth-strider-water-speed-cap", true));
        assertTrue(v2.contains("lunge-impulse-per-level", true));
        assertTrue(v2.contains("soft-caps.enchants.lunge", true));
        assertFalse(EnchantConfigMigration.migrateIfNeeded(v2));
    }

    @Test
    void migrationPreservesPositiveCustomValuesAndExplicitV3Zeros() throws Exception {
        YamlConfiguration bundled = loadBundledConfig();

        YamlConfiguration v2Custom = new YamlConfiguration();
        v2Custom.set("config-version", 2);
        v2Custom.set("swift-sneak-speed-cap", 2.5);
        v2Custom.set("depth-strider-water-speed-cap", 7.5);
        v2Custom.set("lunge-impulse-cap", 9.0);
        v2Custom.set("lunge-exhaustion-cap", 16.0);
        v2Custom.set("soft-caps.enchants.lunge", 512);
        v2Custom.set("quick-charge-trident-base-ticks", 15);
        v2Custom.setDefaults(bundled);
        v2Custom.options().copyDefaults(true);

        assertTrue(EnchantConfigMigration.migrateIfNeeded(v2Custom));
        assertEquals(4, v2Custom.getInt("config-version"));
        assertEquals(2.5, v2Custom.getDouble("swift-sneak-speed-cap"), 1e-9);
        assertEquals(7.5, v2Custom.getDouble("depth-strider-water-speed-cap"), 1e-9);
        assertEquals(9.0, v2Custom.getDouble("lunge-impulse-cap"), 1e-9);
        assertEquals(16.0, v2Custom.getDouble("lunge-exhaustion-cap"), 1e-9);
        assertEquals(512, v2Custom.getInt("soft-caps.enchants.lunge"));
        assertEquals(15, v2Custom.getInt("quick-charge-trident-base-ticks"));

        YamlConfiguration v3Zeros = new YamlConfiguration();
        v3Zeros.set("config-version", 4);
        v3Zeros.set("swift-sneak-speed-cap", 0);
        v3Zeros.set("depth-strider-water-speed-cap", 0);
        v3Zeros.set("lunge-impulse-cap", 0);
        v3Zeros.set("lunge-exhaustion-cap", 0);
        v3Zeros.set("soft-caps.enchants.lunge", 0);
        v3Zeros.setDefaults(bundled);
        v3Zeros.options().copyDefaults(true);

        assertFalse(EnchantConfigMigration.migrateIfNeeded(v3Zeros));
        assertEquals(0.0, v3Zeros.getDouble("swift-sneak-speed-cap"), 1e-9);
        assertEquals(0.0, v3Zeros.getDouble("depth-strider-water-speed-cap"), 1e-9);
        assertEquals(0.0, v3Zeros.getDouble("lunge-impulse-cap"), 1e-9);
        assertEquals(0.0, v3Zeros.getDouble("lunge-exhaustion-cap"), 1e-9);
        assertEquals(0, v3Zeros.getInt("soft-caps.enchants.lunge"));
    }

    @Test
    void quickChargeRemainingNeverZeroAndScalesProportionally() {
        assertEquals(20, RangedEnchantListener.vanillaReadyTicks(Material.BOW));
        assertEquals(25, RangedEnchantListener.vanillaReadyTicks(Material.CROSSBOW));
        assertEquals(10, RangedEnchantListener.vanillaReadyTicks(Material.TRIDENT));

        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        int[] levels = {1, 128, 512, 1024, 2048};
        int maxDuration = 72000;
        for (Material weapon : new Material[] {Material.BOW, Material.CROSSBOW, Material.TRIDENT}) {
            int ready = RangedEnchantListener.vanillaReadyTicks(weapon);
            for (int lv : levels) {
                int target = cfg.quickChargeTicks(lv, 2048, weapon);
                int next =
                        RangedEnchantListener.computeQuickChargeRemaining(
                                maxDuration, 1, ready, target);
                assertTrue(next >= 1, "next remaining must never be 0 for " + weapon + " lv=" + lv);
                assertTrue(next <= maxDuration, "next remaining must not exceed maxDuration");
            }
        }

        // Lv2048 at tick 1 -> immediately reaches ready used ticks
        assertEquals(71980, RangedEnchantListener.computeQuickChargeRemaining(72000, 1, 20, 1));
        assertEquals(71975, RangedEnchantListener.computeQuickChargeRemaining(72000, 1, 25, 1));
        assertEquals(71990, RangedEnchantListener.computeQuickChargeRemaining(72000, 1, 10, 1));

        // Even with a hypothetical small maxDuration, result never hits 0
        assertEquals(1, RangedEnchantListener.computeQuickChargeRemaining(25, 1, 25, 1));

        // Intermediate proportional speed: target=10 on Bow (20t) -> 2x speed
        assertEquals(71998, RangedEnchantListener.computeQuickChargeRemaining(72000, 1, 20, 10));
        assertEquals(71990, RangedEnchantListener.computeQuickChargeRemaining(72000, 5, 20, 10));
        assertEquals(71980, RangedEnchantListener.computeQuickChargeRemaining(72000, 10, 20, 10));

        // No-op when targetChargeTicks >= vanillaReadyTicks or realElapsedTicks <= 0
        assertEquals(72000, RangedEnchantListener.computeQuickChargeRemaining(72000, 1, 10, 15));
        assertEquals(72000, RangedEnchantListener.computeQuickChargeRemaining(72000, 0, 20, 1));
    }

    @Test
    void quickChargeMultiTickSimulationPreventsExponentialCompounding() {
        assertEquals(10, simulateChargeTicksToReady(Material.BOW, 20, 10));
        assertEquals(19, simulateChargeTicksToReady(Material.BOW, 20, 19));
        assertEquals(5, simulateChargeTicksToReady(Material.TRIDENT, 10, 5));
        assertEquals(1, simulateChargeTicksToReady(Material.CROSSBOW, 25, 1));

        // New draw, hand swap, or material change resets realElapsedTicks to 1
        RangedEnchantListener.ActiveChargeState s =
                RangedEnchantListener.advanceChargeState(
                        null, EquipmentSlot.HAND, Material.BOW, 72000, 71999);
        assertEquals(1, s.realElapsedTicks);
        s.lastSetRemaining = 71980;
        s = RangedEnchantListener.advanceChargeState(
                s, EquipmentSlot.HAND, Material.BOW, 72000, 71979);
        assertEquals(2, s.realElapsedTicks);

        // New draw detected when remaining > lastSetRemaining
        RangedEnchantListener.ActiveChargeState newDraw =
                RangedEnchantListener.advanceChargeState(
                        s, EquipmentSlot.HAND, Material.BOW, 72000, 71999);
        assertEquals(1, newDraw.realElapsedTicks);

        // Hand swap resets elapsed
        RangedEnchantListener.ActiveChargeState offHand =
                RangedEnchantListener.advanceChargeState(
                        s, EquipmentSlot.OFF_HAND, Material.BOW, 72000, 71978);
        assertEquals(1, offHand.realElapsedTicks);

        // Weapon swap resets elapsed
        RangedEnchantListener.ActiveChargeState trident =
                RangedEnchantListener.advanceChargeState(
                        s, EquipmentSlot.HAND, Material.TRIDENT, 72000, 71978);
        assertEquals(1, trident.realElapsedTicks);
    }

    private static int simulateChargeTicksToReady(
            Material weapon, int vanillaReadyTicks, int targetChargeTicks) {
        int maxDuration = 72000;
        int remaining = maxDuration;
        RangedEnchantListener.ActiveChargeState state = null;
        for (int tick = 1; tick <= vanillaReadyTicks + 5; tick++) {
            remaining -= 1; // vanilla decrements remaining by 1 each tick
            state =
                    RangedEnchantListener.advanceChargeState(
                            state, EquipmentSlot.HAND, weapon, maxDuration, remaining);
            int next =
                    RangedEnchantListener.computeQuickChargeRemaining(
                            maxDuration, state.realElapsedTicks, vanillaReadyTicks, targetChargeTicks);
            if (next < remaining && next >= 1 && next <= maxDuration) {
                remaining = next;
                state.lastSetRemaining = next;
            } else {
                state.lastSetRemaining = remaining;
            }
            int used = maxDuration - remaining;
            if (used >= vanillaReadyTicks) {
                return tick;
            }
        }
        return -1;
    }

    @Test
    void depthStriderSwiftSneakAndRespirationHighLevelMath() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());

        // Depth Strider Lv1-3 uses WATER_MOVEMENT_EFFICIENCY only; Lv4+ adds MOVEMENT_SPEED bonus
        assertEquals(0.0, cfg.depthStriderWaterSpeedBonus(0), 1e-9);
        assertEquals(0.0, cfg.depthStriderWaterSpeedBonus(3), 1e-9);
        assertEquals(0.05, cfg.depthStriderWaterSpeedBonus(4), 1e-9);
        assertEquals(5.0, cfg.depthStriderWaterSpeedBonus(103), 1e-9);
        assertEquals(5.0, cfg.depthStriderWaterSpeedBonus(2048), 1e-9);

        // Swift Sneak Lv1-5 uses SNEAKING_SPEED only; Lv6+ adds MOVEMENT_SPEED bonus
        assertEquals(0.0, cfg.swiftSneakBonusScalar(0), 1e-9);
        assertEquals(0.0, cfg.swiftSneakBonusScalar(5), 1e-9);
        assertEquals(0.05, cfg.swiftSneakBonusScalar(6), 1e-9);
        assertEquals(5.0, cfg.swiftSneakBonusScalar(105), 1e-9);
        assertEquals(5.0, cfg.swiftSneakBonusScalar(2048), 1e-9);

        // Respiration extra skip chance above OXYGEN_BONUS=1024 cap
        assertEquals(0.0, MovementEnchantListener.respirationExtraSkipChance(0), 1e-12);
        assertEquals(0.0, MovementEnchantListener.respirationExtraSkipChance(1024), 1e-12);
        double c1025 = MovementEnchantListener.respirationExtraSkipChance(1025);
        double c2048 = MovementEnchantListener.respirationExtraSkipChance(2048);
        assertEquals(1.0 - 1025.0 / 1026.0, c1025, 1e-12);
        assertEquals(1.0 - 1025.0 / 2049.0, c2048, 1e-12);
        assertTrue(c2048 > c1025);
        // Combined with OXYGEN_BONUS=1024 loss rate (1/1025), effective air loss rate equals 1/(totalResp+1)
        assertEquals(1.0 / 2049.0, (1.0 / 1025.0) * (1.0 - c2048), 1e-12);
    }

    @Test
    void lungeMathRequirementsVelocityAndCleanup() throws Exception {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(0.0, cfg.lungeImpulse(0), 1e-9);
        assertEquals(0.0, cfg.lungeExhaustion(0), 1e-9);
        assertEquals(0.458, cfg.lungeImpulse(1), 1e-9);
        assertEquals(4.0, cfg.lungeExhaustion(1), 1e-9);
        assertEquals(1.374, cfg.lungeImpulse(3), 1e-9);
        assertEquals(12.0, cfg.lungeExhaustion(3), 1e-9);
        assertEquals(5.0, cfg.lungeImpulse(2048), 1e-9);
        assertEquals(12.0, cfg.lungeExhaustion(2048), 1e-9);

        YamlConfiguration uncappedYaml = new YamlConfiguration();
        uncappedYaml.set("lunge-impulse-cap", 0);
        uncappedYaml.set("lunge-exhaustion-cap", 0);
        EnchantBridgeConfig uncapped = new EnchantBridgeConfig(uncappedYaml);
        assertEquals(0.458 * 2048, uncapped.lungeImpulse(2048), 1e-9);
        assertEquals(4.0 * 2048, uncapped.lungeExhaustion(2048), 1e-9);

        // Vanilla requirements
        assertTrue(LungeEnchantListener.meetsLungeRequirements(false, false, false, GameMode.SURVIVAL, 7));
        assertFalse(LungeEnchantListener.meetsLungeRequirements(false, false, false, GameMode.SURVIVAL, 6));
        assertTrue(LungeEnchantListener.meetsLungeRequirements(false, false, false, GameMode.CREATIVE, 0));
        assertFalse(LungeEnchantListener.meetsLungeRequirements(false, false, false, GameMode.SPECTATOR, 20));
        assertFalse(LungeEnchantListener.meetsLungeRequirements(true, false, false, GameMode.SURVIVAL, 20));
        assertFalse(LungeEnchantListener.meetsLungeRequirements(false, true, false, GameMode.SURVIVAL, 20));
        assertFalse(LungeEnchantListener.meetsLungeRequirements(false, false, true, GameMode.SURVIVAL, 20));

        // Horizontal vector math ignores vertical pitch, preserves existing Y, and respects cap
        Vector lv1 = LungeEnchantListener.computeLungeVelocity(
                new Vector(0.0, 0.25, 0.0), new Vector(3.0, 10.0, 4.0), cfg.lungeImpulse(1), cfg.lungeImpulseCap());
        assertNotNull(lv1);
        assertEquals(0.458 * 0.6, lv1.getX(), 1e-9);
        assertEquals(0.25, lv1.getY(), 1e-9);
        assertEquals(0.458 * 0.8, lv1.getZ(), 1e-9);

        Vector capped = LungeEnchantListener.computeLungeVelocity(
                new Vector(1.0, -0.1, 0.0), new Vector(1.0, 0.0, 0.0), cfg.lungeImpulse(2048), cfg.lungeImpulseCap());
        assertNotNull(capped);
        assertEquals(5.0, Math.hypot(capped.getX(), capped.getZ()), 1e-9);
        assertEquals(-0.1, capped.getY(), 1e-9);

        assertNull(LungeEnchantListener.computeLungeVelocity(
                new Vector(), new Vector(0.0, -1.0, 0.0), 1.0, 5.0));

        assertEquals(1, LungeEnchantListener.lungeSoundTier(1));
        assertEquals(2, LungeEnchantListener.lungeSoundTier(2));
        assertEquals(3, LungeEnchantListener.lungeSoundTier(3));
        assertEquals(3, LungeEnchantListener.lungeSoundTier(2048));

        assertNotNull(
                LungeEnchantListener.class
                        .getDeclaredMethod("onQuit", PlayerQuitEvent.class)
                        .getAnnotation(EventHandler.class));
        assertNotNull(MovementEnchantListener.class.getDeclaredMethod("stop"));
    }
}

package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * B-131 PC-03 / PC-04 user-locked ceilings. The two-hand product stays un-clamped
 * (2048×2048 = 4,194,304); each effect exit applies its own cap.
 */
final class CapsConfigTest {
    private static final int PRODUCT_2048 = 4_194_304;

    @Test
    void emptyConfigUsesLockedDefaults() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(10_240.0, cfg.clampBonusDamage(1.0e9), 1e-9);
        assertEquals(128, cfg.fortuneRolls(PRODUCT_2048));
        assertEquals(128, cfg.lootingRolls(PRODUCT_2048));
        assertEquals(400, cfg.clampFireTicks(Integer.MAX_VALUE));
        assertEquals(4.0, cfg.clampKnockback(1.0e9), 1e-9);
        assertEquals(8, cfg.frostWalkerRadius(PRODUCT_2048));
        assertEquals(1.5, cfg.soulSpeedScalar(PRODUCT_2048), 1e-9);
        assertEquals(0.6, cfg.swiftSneakSpeed(PRODUCT_2048), 1e-9);
        assertEquals(16, cfg.windBurstLevelCap());
    }

    @Test
    void zeroAndNegativeNoLongerMeanUnlimited() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(
                        yaml(
                                "bonus-damage-cap", 0,
                                "fortune-rolls-cap", 0,
                                "looting-rolls-cap", 0,
                                "fire-ticks-cap", 0,
                                "knockback-cap", 0,
                                "frost-walker-radius-cap", 0,
                                "soul-speed-scalar-cap", 0,
                                "swift-sneak-speed-cap", 0,
                                "wind-burst-level-cap", 0));
        assertEquals(10_240.0, cfg.clampBonusDamage(1.0e9), 1e-9);
        assertEquals(128, cfg.fortuneRolls(PRODUCT_2048));
        assertEquals(128, cfg.lootingRolls(PRODUCT_2048));
        assertEquals(400, cfg.clampFireTicks(Integer.MAX_VALUE));
        assertEquals(4.0, cfg.clampKnockback(1.0e9), 1e-9);
        assertEquals(8, cfg.frostWalkerRadius(PRODUCT_2048));
        assertEquals(1.5, cfg.soulSpeedScalar(PRODUCT_2048), 1e-9);
        assertEquals(0.6, cfg.swiftSneakSpeed(PRODUCT_2048), 1e-9);
        assertEquals(16, cfg.windBurstLevelCap());

        EnchantBridgeConfig negative =
                new EnchantBridgeConfig(
                        yaml(
                                "bonus-damage-cap", -5.0,
                                "fortune-rolls-cap", -5,
                                "looting-rolls-cap", -5,
                                "fire-ticks-cap", -5,
                                "knockback-cap", -5.0,
                                "frost-walker-radius-cap", -5,
                                "soul-speed-scalar-cap", -5.0,
                                "swift-sneak-speed-cap", -5.0,
                                "wind-burst-level-cap", -5));
        assertEquals(10_240.0, negative.clampBonusDamage(1.0e9), 1e-9);
        assertEquals(128, negative.fortuneRolls(PRODUCT_2048));
        assertEquals(128, negative.lootingRolls(PRODUCT_2048));
        assertEquals(400, negative.clampFireTicks(Integer.MAX_VALUE));
        assertEquals(4.0, negative.clampKnockback(1.0e9), 1e-9);
        assertEquals(8, negative.frostWalkerRadius(PRODUCT_2048));
        assertEquals(1.5, negative.soulSpeedScalar(PRODUCT_2048), 1e-9);
        assertEquals(0.6, negative.swiftSneakSpeed(PRODUCT_2048), 1e-9);
        assertEquals(16, negative.windBurstLevelCap());
    }

    @Test
    void positiveLowerValuesAreHonoured() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(
                        yaml(
                                "bonus-damage-cap", 50.0,
                                "fortune-rolls-cap", 24,
                                "looting-rolls-cap", 20,
                                "fire-ticks-cap", 100,
                                "knockback-cap", 1.0,
                                "frost-walker-radius-cap", 4,
                                "soul-speed-scalar-cap", 0.5,
                                "swift-sneak-speed-cap", 0.2,
                                "wind-burst-level-cap", 4));
        assertEquals(50.0, cfg.clampBonusDamage(1.0e9), 1e-9);
        assertEquals(24, cfg.fortuneRolls(PRODUCT_2048));
        assertEquals(20, cfg.lootingRolls(PRODUCT_2048));
        assertEquals(100, cfg.clampFireTicks(Integer.MAX_VALUE));
        assertEquals(1.0, cfg.clampKnockback(1.0e9), 1e-9);
        assertEquals(4, cfg.frostWalkerRadius(PRODUCT_2048));
        assertEquals(0.5, cfg.soulSpeedScalar(PRODUCT_2048), 1e-9);
        assertEquals(0.2, cfg.swiftSneakSpeed(PRODUCT_2048), 1e-9);
        assertEquals(4, cfg.windBurstLevelCap());
    }

    @Test
    void valuesAboveLockedCeilingAreClamped() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(
                        yaml(
                                "bonus-damage-cap", 999_999.0,
                                "fortune-rolls-cap", 999_999,
                                "looting-rolls-cap", 999_999,
                                "fire-ticks-cap", 999_999,
                                "knockback-cap", 999_999.0,
                                "frost-walker-radius-cap", 999_999,
                                "soul-speed-scalar-cap", 999_999.0,
                                "swift-sneak-speed-cap", 999_999.0,
                                "wind-burst-level-cap", 999_999));
        assertEquals(10_240.0, cfg.clampBonusDamage(1.0e9), 1e-9);
        assertEquals(128, cfg.fortuneRolls(PRODUCT_2048));
        assertEquals(128, cfg.lootingRolls(PRODUCT_2048));
        assertEquals(400, cfg.clampFireTicks(Integer.MAX_VALUE));
        assertEquals(4.0, cfg.clampKnockback(1.0e9), 1e-9);
        assertEquals(8, cfg.frostWalkerRadius(PRODUCT_2048));
        assertEquals(1.5, cfg.soulSpeedScalar(PRODUCT_2048), 1e-9);
        assertEquals(0.6, cfg.swiftSneakSpeed(PRODUCT_2048), 1e-9);
        assertEquals(16, cfg.windBurstLevelCap());
    }

    @Test
    void invalidAndNonFiniteCapsFallBackSafely() {
        assertEquals(10_240.0, EnchantBridgeConfig.lockedDouble(Double.NaN, 10_240.0), 1e-9);
        assertEquals(
                10_240.0,
                EnchantBridgeConfig.lockedDouble(Double.POSITIVE_INFINITY, 10_240.0),
                1e-9);
        assertEquals(10240, EnchantBridgeConfig.lockedInt(0, 10240));
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(0.0, cfg.clampBonusDamage(Double.NaN), 1e-9);
        assertEquals(0.0, cfg.clampKnockback(Double.POSITIVE_INFINITY), 1e-9);
        assertEquals(0, cfg.clampFireTicks(-1));
    }

    @Test
    void twoHandProductIsNotClampedToSoftCap() {
        // The user explicitly rejected a mainOffProduct softCap clamp.
        assertEquals(PRODUCT_2048, EnchantHands.productOf(2048, 2048, 2048));
        assertEquals(PRODUCT_2048, EnchantHands.productOf(50_000, 50_000, 2048));
        assertEquals(2048, EnchantHands.productOf(2048, 1, 2048));
        assertEquals(2048, EnchantHands.productOf(2048, 0, 2048));
        assertEquals(0, EnchantHands.productOf(0, 0, 2048));
        // Only the long→int cast is guarded.
        assertEquals(Integer.MAX_VALUE, EnchantHands.productOf(50_000, 50_000, Integer.MAX_VALUE));
    }

    @Test
    void allElevenEffectExitsStayInsideLockedCaps() {
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(new YamlConfiguration());

        // 1 Fortune / 2 Looting
        assertEquals(128, cfg.fortuneRolls(PRODUCT_2048));
        assertEquals(128, cfg.lootingRolls(PRODUCT_2048));

        // 3 Sharpness / 4 Smite / 5 Bane / 6 Impaling — bonus cap applies to the total.
        assertEquals(10_240.0, cfg.clampBonusDamage(0.5 * PRODUCT_2048 + 0.5), 1e-9);
        assertEquals(10_240.0, cfg.clampBonusDamage(2.5 * PRODUCT_2048 * 2.0), 1e-9);
        assertEquals(10_240.0, cfg.clampBonusDamage(2.5 * PRODUCT_2048 * 2.0), 1e-9);
        assertEquals(10_240.0, cfg.clampBonusDamage(2.5 * PRODUCT_2048 * 2.0), 1e-9);

        // 7 Sweeping Edge — radius/angle clamp to 8 / 360 even with the huge product.
        assertEquals(8.0, cfg.sweepingRadius(PRODUCT_2048, 2048), 1e-9);
        assertEquals(360.0, cfg.sweepingAngleDegrees(PRODUCT_2048, 2048), 1e-9);

        // 8 Fire Aspect (+ Bane slowness / Flame share the same cap).
        assertEquals(400, cfg.clampFireTicks(80L * PRODUCT_2048));
        assertEquals(400, cfg.clampFireTicks(20L + 10L * PRODUCT_2048));

        // 9 Knockback (+ Punch shares the same cap).
        assertEquals(4.0, cfg.clampKnockback(0.4 * PRODUCT_2048), 1e-9);

        // 10 Wind Burst — input level 16 → up 6.45 / forward 2.4.
        int wind = CombatEnchantListener.windBurstPower(PRODUCT_2048, cfg.windBurstLevelCap());
        assertEquals(16, wind);
        assertEquals(6.45, CombatEnchantListener.windBurstUpSpeed(wind), 1e-9);
        assertEquals(2.4, CombatEnchantListener.windBurstForwardSpeed(wind), 1e-9);
        assertEquals(0, CombatEnchantListener.windBurstPower(-1, 16));

        // 11 Density — 0.5 × product × fall distance, then the bonus cap.
        assertEquals(10_240.0, cfg.clampBonusDamage(0.5 * PRODUCT_2048 * 100.0), 1e-9);
    }

    @Test
    void piercingAndEfficiencyAreBoundedToExistingValues() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(
                        yaml(
                                "soft-caps.enchants.piercing", 2048,
                                "piercing-meters-at-max", 16.0,
                                "efficiency-aoe-enabled", true,
                                "efficiency-aoe-start-level", 128,
                                "efficiency-aoe-level-step", 64,
                                "efficiency-aoe-range-scale", 0.25));
        // Product 4,194,304 must not exceed the existing 16m ceiling.
        assertEquals(16.0, cfg.piercingMeters(PRODUCT_2048), 1e-9);
        assertEquals(16.0, cfg.piercingMeters(PRODUCT_2048 + 2048), 1e-9);
        assertEquals(8.0, cfg.piercingMeters(1024), 1e-9);

        // Efficiency AoE input is clamped to the existing soft-cap 2048.
        assertEquals(7, cfg.efficiencyAoeHalfExtent(PRODUCT_2048));
        assertEquals(10, cfg.efficiencyAoeTunnelDepth(PRODUCT_2048, true));
        // 15×15 plane × 11 planes = 2,475 candidate blocks, air included.
        assertEquals(2_475L, EfficiencyMining.scanVolume(7, 10));
        assertEquals(1L, EfficiencyMining.scanVolume(0, 0));
        assertTrue(EfficiencyMining.scanVolume(7, 10) < 3_000L);
    }

    @Test
    void sweepingAndWindCannotExceedLockedMaximums() {
        EnchantBridgeConfig huge =
                new EnchantBridgeConfig(
                        yaml(
                                "sweeping-edge-radius-at-max", 99.0,
                                "sweeping-edge-angle-at-max", 999.0,
                                "wind-burst-level-cap", 99));
        assertEquals(8.0, huge.sweepingRadius(PRODUCT_2048, 2048), 1e-9);
        assertEquals(360.0, huge.sweepingAngleDegrees(PRODUCT_2048, 2048), 1e-9);
        assertEquals(16, huge.windBurstLevelCap());

        EnchantBridgeConfig lower =
                new EnchantBridgeConfig(
                        yaml(
                                "sweeping-edge-radius-at-max", 4.0,
                                "sweeping-edge-angle-at-max", 180.0));
        assertEquals(4.0, lower.sweepingRadius(PRODUCT_2048, 2048), 1e-9);
        assertEquals(180.0, lower.sweepingAngleDegrees(PRODUCT_2048, 2048), 1e-9);
        assertEquals(16, CombatEnchantListener.windBurstPower(100, 0));
    }

    @Test
    void smiteBaneImpalingDefaultTo2048AndDepthStriderIsUnchanged() {
        EnchantBridgeConfig empty = new EnchantBridgeConfig(new YamlConfiguration());
        assertEquals(2048, empty.softCapKey("smite"));
        assertEquals(2048, empty.softCapKey("bane_of_arthropods"));
        assertEquals(2048, empty.softCapKey("impaling"));

        EnchantBridgeConfig zero =
                new EnchantBridgeConfig(
                        yaml(
                                "soft-caps.enchants.smite", 0,
                                "soft-caps.enchants.bane_of_arthropods", 0,
                                "soft-caps.enchants.impaling", 0,
                                "soft-caps.enchants.depth_strider", 0));
        assertEquals(2048, zero.softCapKey("smite"));
        assertEquals(2048, zero.softCapKey("bane_of_arthropods"));
        assertEquals(2048, zero.softCapKey("impaling"));
        assertEquals(Integer.MAX_VALUE, zero.softCapKey("depth_strider"));
    }

    @Test
    void positiveSoftCapOverrideIsStillHonoured() {
        EnchantBridgeConfig cfg =
                new EnchantBridgeConfig(yaml("soft-caps.enchants.smite", 64));
        // Explicit positive values are honoured instead of being reset to the 2048 default.
        assertEquals(64, cfg.softCapKey("smite"));
    }

    private static YamlConfiguration yaml(Object... pairs) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            yaml.set((String) pairs[i], pairs[i + 1]);
        }
        return yaml;
    }
}


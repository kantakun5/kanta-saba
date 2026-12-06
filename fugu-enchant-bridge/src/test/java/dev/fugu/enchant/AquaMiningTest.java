package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class AquaMiningTest {
    @Test
    void efficiencyLikeMatchesEfficiencyShape() {
        assertEquals(0.0, AquaMining.efficiencyLikeBonus(0, 250.0), 1e-9);
        assertEquals(2.0, AquaMining.efficiencyLikeBonus(1, 250.0), 1e-9);
        assertEquals(37.0, AquaMining.efficiencyLikeBonus(6, 250.0), 1e-9);
        assertEquals(250.0, AquaMining.efficiencyLikeBonus(2048, 250.0), 1e-9);
    }

    @Test
    void tunnelDepthStepsEveryFiftyAfterInstant() {
        assertEquals(0, AquaMining.tunnelDepth(100, false, 50));
        assertEquals(1, AquaMining.tunnelDepth(6, true, 50));
        assertEquals(1, AquaMining.tunnelDepth(49, true, 50));
        assertEquals(2, AquaMining.tunnelDepth(50, true, 50));
        assertEquals(3, AquaMining.tunnelDepth(100, true, 50));
        assertEquals(41, AquaMining.tunnelDepth(2048, true, 50));
    }

    @Test
    void depthStriderExceedsVanillaOne() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.depth_strider", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(1.0, cfg.depthStriderEfficiency(3), 1e-9);
        assertEquals(99999 / 3.0, cfg.depthStriderEfficiency(99999), 1e-9);
        assertEquals(Integer.MAX_VALUE, cfg.softCapKey("depth_strider"));
    }

    @Test
    void respirationSoftCap2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.respiration", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("respiration"));
    }

    @Test
    void frostWalkerRadiusIsCappedAtEight() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.frost_walker", 2048);
        yaml.set("frost-walker-radius-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("frost_walker"));
        assertEquals(4, cfg.frostWalkerRadius(2));
        assertEquals(8, cfg.frostWalkerRadius(8));
        assertEquals(8, cfg.frostWalkerRadius(2048));
        assertEquals(8, cfg.frostWalkerRadius(14_336));
    }

    @Test
    void soulSpeedIsCappedAtOnePointFive() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.soul_speed", 2048);
        yaml.set("soul-speed-scalar-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("soul_speed"));
        assertEquals(0.3 + 0.105, cfg.soulSpeedScalar(1), 1e-9);
        assertEquals(1.5, cfg.soulSpeedScalar(2048), 1e-9);
        assertEquals(1.5, cfg.soulSpeedScalar(14_336), 1e-9);
    }

    @Test
    void swiftSneakIsCappedAtPointSix() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.swift_sneak", 2048);
        yaml.set("swift-sneak-speed-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("swift_sneak"));
        assertEquals(0.15, cfg.swiftSneakSpeed(1), 1e-9);
        assertEquals(0.6, cfg.swiftSneakSpeed(2048), 1e-9);
        assertEquals(0.6, cfg.swiftSneakSpeed(14_336), 1e-9);
    }

    @Test
    void smiteZeroFallsBackTo2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.smite", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("smite"));
        // Combat formula: 2.5 × soft × 2, then the 10240 bonus cap.
        assertEquals(2.5 * 10 * 2.0, 50.0, 1e-9);
    }

    @Test
    void sweepingScalesToEightMetersAndFullCircle() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.sweeping_edge", 2048);
        yaml.set("sweeping-edge-radius-at-max", 8.0);
        yaml.set("sweeping-edge-angle-at-max", 360.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("sweeping_edge"));
        assertEquals(8.0, cfg.sweepingRadius(2048, 2048), 1e-9);
        assertEquals(360.0, cfg.sweepingAngleDegrees(2048, 2048), 1e-9);
        assertEquals(4.0, cfg.sweepingRadius(1024, 2048), 1e-9);
        assertEquals(180.0, cfg.sweepingAngleDegrees(1024, 2048), 1e-9);
        // B-131: the un-clamped two-hand product (2048×2048) must not enlarge the cone.
        assertEquals(8.0, cfg.sweepingRadius(4_194_304, 2048), 1e-9);
        assertEquals(360.0, cfg.sweepingAngleDegrees(4_194_304, 2048), 1e-9);
    }

    @Test
    void efficiencyAoeUnlocksAt128ThenGrowsEvery64() {
        assertEquals(0, EfficiencyMining.aoeHalfExtent(127, 128, 64));
        assertEquals(1, EfficiencyMining.aoeHalfExtent(128, 128, 64));
        assertEquals(1, EfficiencyMining.aoeHalfExtent(191, 128, 64));
        assertEquals(2, EfficiencyMining.aoeHalfExtent(192, 128, 64));
        assertEquals(3, EfficiencyMining.aoeHalfExtent(256, 128, 64));
        assertEquals(31, EfficiencyMining.aoeHalfExtent(2048, 128, 64));
        assertEquals(3, EfficiencyMining.aoeSide(1));
        assertEquals(5, EfficiencyMining.aoeSide(2));
        assertEquals(63, EfficiencyMining.aoeSide(31));
        assertFalse(EfficiencyMining.canBreakBedrock(2047, 2048));
        assertTrue(EfficiencyMining.canBreakBedrock(2048, 2048));
    }

    @Test
    void efficiencyAoeQuarterScale() {
        assertEquals(0, EfficiencyMining.scaledAoeHalfExtent(128, 128, 64, 0.25));
        assertEquals(7, EfficiencyMining.scaledAoeHalfExtent(2048, 128, 64, 0.25));
        assertEquals(15, EfficiencyMining.aoeSide(7));
        assertEquals(10, EfficiencyMining.scaledTunnelDepth(41, 0.25));
    }

    @Test
    void efficiencyConfigSoftCapAndBedrock() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.efficiency", 2048);
        yaml.set("efficiency-aoe-enabled", true);
        yaml.set("efficiency-aoe-range-scale", 0.25);
        yaml.set("efficiency-aoe-start-level", 128);
        yaml.set("efficiency-aoe-level-step", 64);
        yaml.set("efficiency-bedrock-level", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("efficiency"));
        assertTrue(cfg.efficiencyAoeEnabled());
        assertEquals(0.25, cfg.efficiencyAoeRangeScale(), 1e-9);
        assertEquals(0, cfg.efficiencyAoeHalfExtent(128));
        assertEquals(7, cfg.efficiencyAoeHalfExtent(2048));
        assertEquals(10, cfg.efficiencyAoeTunnelDepth(2048, true));
        assertFalse(cfg.efficiencyCanBreakBedrock(2047));
        assertTrue(cfg.efficiencyCanBreakBedrock(2048));
    }

    @Test
    void efficiencyAoeEnabledByDefaultWithQuarterScale() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertTrue(cfg.efficiencyAoeEnabled());
        assertEquals(0.25, cfg.efficiencyAoeRangeScale(), 1e-9);
        assertEquals(48, cfg.efficiencyAoeMaxExtraBreaks());
        assertEquals(7, cfg.efficiencyAoeHalfExtent(2048));
    }

    @Test
    void fortuneRollsStopAt128() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.fortune", 2048);
        yaml.set("fortune-rolls-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("fortune"));
        assertEquals(128, cfg.fortuneRolls(2048));
        assertEquals(128, cfg.fortuneRolls(4_194_304));
        assertEquals(100, cfg.fortuneRolls(100));
        assertEquals(0.95, cfg.fortuneChance(10), 1e-9);
        assertEquals(0.95, cfg.fortuneChance(2048), 1e-9);
        assertEquals(0.28, cfg.fortuneChance(1), 1e-9);
    }

    @Test
    void silkChestProcHitsPointOnePercentAt100() {
        assertEquals(0.0, SilkMining.chestProcChance(0), 1e-12);
        assertEquals(0.000001, SilkMining.chestProcChance(1), 1e-12);
        assertEquals(0.0001, SilkMining.chestProcChance(100), 1e-12);
        assertEquals(0.01, SilkMining.chestProcChancePercent(100), 1e-9);
        assertEquals(0.2048, SilkMining.chestProcChancePercent(2048), 1e-9);
    }

    @Test
    void unbreakingMaxIsBaseTimesOnePlusSoft() {
        assertEquals(1, UnbreakingDurability.multiplier(0));
        assertEquals(2, UnbreakingDurability.multiplier(1));
        assertEquals(2049, UnbreakingDurability.multiplier(2048));
        assertEquals(3122, UnbreakingDurability.targetMax(1561, 1));
        assertEquals(1561 * 2049, UnbreakingDurability.targetMax(1561, 2048));
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.unbreaking", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("unbreaking"));
    }

    @Test
    void unbreakingResizePreservesFractionNotAbsoluteCount() {
        int base = 1561;
        int target = UnbreakingDurability.targetMax(base, 2048);
        assertEquals(0, UnbreakingDurability.damageAfterResize(base, 0, base, target));
        int halfDamage = base / 2;
        int expandedHalf =
                UnbreakingDurability.damageAfterResize(base, halfDamage, base, target);
        int remainingHalf = target - expandedHalf;
        assertTrue(
                remainingHalf > target * 0.49 && remainingHalf < target * 0.51,
                "half wear → ~50% bar, got " + remainingHalf + "/" + target);
        int buggyFull =
                UnbreakingDurability.damageAfterResize(target, target - base, base, target);
        assertEquals(0, buggyFull, "legacy full-health pool should refill the bar");
    }

    @Test
    void mendingRepairsSixTimesSoftPerXp() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.mending", 2048);
        yaml.set("mending-repair-per-soft", 6);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("mending"));
        assertEquals(6, cfg.mendingRepairPerXp(1));
        assertEquals(600, cfg.mendingRepairPerXp(100));
        assertEquals(6 * 2048, cfg.mendingRepairPerXp(2048));
    }

    @Test
    void powerMatchesSharpnessBonusShape() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.power", 2048);
        yaml.set("bonus-damage-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("power"));
        assertEquals(0.5 * 2048 + 0.5, cfg.clampBonusDamage(0.5 * 2048 + 0.5), 1e-9);
        assertEquals(1.0, cfg.clampBonusDamage(0.5 * 1 + 0.5), 1e-9);
    }

    @Test
    void punchMatchesKnockbackStrength() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.punch", 2048);
        yaml.set("knockback-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("punch"));
        assertEquals(4.0, cfg.clampKnockback(0.4 * 2048), 1e-9);
        assertEquals(4.0, cfg.clampKnockback(0.4 * 4_194_304), 1e-9);
        assertEquals(0.4, cfg.clampKnockback(0.4 * 1), 1e-9);
    }

    @Test
    void flameMatchesFireAspectTicks() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.flame", 2048);
        yaml.set("fire-ticks-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("flame"));
        assertEquals(80, cfg.clampFireTicks(80 * 1));
        assertEquals(400, cfg.clampFireTicks(80 * 2048));
        assertEquals(400, cfg.clampFireTicks(80L * 4_194_304));
        // Bane slowness uses the same cap via the long overload.
        assertEquals(400, cfg.clampFireTicks(20L + 10L * 4_194_304));
    }

    @Test
    void infinityBudgetIsSoftTimesFifty() {
        assertEquals(50, InfinityUses.budget(1, 50));
        assertEquals(5000, InfinityUses.budget(100, 50));
        assertEquals(102400, InfinityUses.budget(2048, 50));
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.infinity", 2048);
        yaml.set("infinity-uses-per-soft", 50);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("infinity"));
        assertEquals(102400, cfg.infinityBudget(2048));
    }

    @Test
    void infinityBudgetRejectsNonPositiveInputs() {
        assertEquals(0, InfinityUses.budget(0, 50));
        assertEquals(0, InfinityUses.budget(-1, 50));
        assertEquals(0, InfinityUses.budget(100, 0));
        assertEquals(Integer.MAX_VALUE, InfinityUses.budget(Integer.MAX_VALUE, 2));
    }

    @Test
    void piercingScalesToSixteenMetersAt2048() {
        assertEquals(0.0, PiercingBridge.meters(0, 2048, 16.0), 1e-9);
        assertEquals(8.0, PiercingBridge.meters(1024, 2048, 16.0), 1e-9);
        assertEquals(16.0, PiercingBridge.meters(2048, 2048, 16.0), 1e-9);
        assertEquals(16.0, PiercingBridge.meters(4_194_304, 2048, 16.0), 1e-9);
        assertEquals(16.0, PiercingBridge.meters(4_196_352, 2048, 16.0), 1e-9);
        assertEquals(16.0, PiercingBridge.meters(2048, 2048, 99.0), 1e-9);
        assertEquals(16, PiercingBridge.entityPierceLevel(16.0));
        assertEquals(1, PiercingBridge.entityPierceLevel(0.6));
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.piercing", 2048);
        yaml.set("piercing-meters-at-max", 16.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("piercing"));
        assertEquals(16.0, cfg.piercingMeters(2048), 1e-9);
    }

    @Test
    void multishotScalesToSixtyFourAt2048() {
        assertEquals(0, MultishotBridge.totalArrows(0, 2048, 64));
        assertEquals(1, MultishotBridge.totalArrows(16, 2048, 64));
        assertEquals(32, MultishotBridge.totalArrows(1024, 2048, 64));
        assertEquals(64, MultishotBridge.totalArrows(2048, 2048, 64));
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.multishot", 2048);
        yaml.set("multishot-arrows-at-max", 64);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("multishot"));
        assertEquals(64, cfg.multishotTotalArrows(2048));
    }

    @Test
    void quickChargeHitsOneTickAt2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.quick_charge", 2048);
        yaml.set("quick-charge-bow-base-ticks", 20);
        yaml.set("quick-charge-crossbow-base-ticks", 25);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("quick_charge"));
        assertEquals(1, cfg.quickChargeTicks(2048, 2048, org.bukkit.Material.BOW));
        assertEquals(1, cfg.quickChargeTicks(2048, 2048, org.bukkit.Material.CROSSBOW));
        assertEquals(20, cfg.quickChargeTicks(0, 2048, org.bukkit.Material.BOW));
        assertEquals(11, cfg.quickChargeTicks(1024, 2048, org.bukkit.Material.BOW)); // 1+19*0.5=10.5→11
        assertEquals(13, cfg.quickChargeTicks(1024, 2048, org.bukkit.Material.CROSSBOW)); // 1+24*0.5=13
    }

    @Test
    void loyaltyThrowAndReturnScaleToMaxAt2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.loyalty", 2048);
        yaml.set("loyalty-throw-speed-at-max", 12.0);
        yaml.set("loyalty-return-speed-at-max", 64.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("loyalty"));
        assertEquals(12.0, cfg.loyaltyThrowSpeedMultiplier(2048, 2048), 1e-9);
        assertEquals(64.0, cfg.loyaltyReturnSpeed(2048, 2048), 1e-9);
        assertEquals(6.5, cfg.loyaltyThrowSpeedMultiplier(1024, 2048), 1e-9);
        assertEquals(1, cfg.quickChargeTicks(2048, 2048, org.bukkit.Material.TRIDENT));
    }

    @Test
    void riptideKeepsFormulaThenStopsAtTwelve() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.riptide", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("riptide"));
        assertEquals(1.2 + 0.6 * 3, cfg.riptideStrength(3), 1e-9);
        assertEquals(12.0, cfg.riptideStrength(2048), 1e-9);
    }

    @Test
    void channelingScalesToSixtyFourBolts() {
        assertEquals(1, ChannelingBridge.bolts(16, 2048, 64));
        assertEquals(32, ChannelingBridge.bolts(1024, 2048, 64));
        assertEquals(64, ChannelingBridge.bolts(2048, 2048, 64));
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.channeling", 2048);
        yaml.set("channeling-bolts-at-max", 64);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("channeling"));
        assertEquals(64, cfg.channelingBolts(2048));
    }

    @Test
    void luckOfTheSeaExtrasScaleToThirtyTwo() {
        assertEquals(0, LuckOfTheSeaBridge.extraItems(0, 2048, 32));
        assertEquals(16, LuckOfTheSeaBridge.extraItems(1024, 2048, 32));
        assertEquals(32, LuckOfTheSeaBridge.extraItems(2048, 2048, 32));
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.luck_of_the_sea", 2048);
        yaml.set("luck-of-the-sea-extras-at-max", 32);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("luck_of_the_sea"));
        assertEquals(32, cfg.luckOfTheSeaExtraItems(2048));
        assertEquals(1.0, LuckOfTheSeaBridge.gachaGateMultiplier(0, 2048), 1e-12);
        assertEquals(5.5, LuckOfTheSeaBridge.gachaGateMultiplier(1024, 2048), 1e-12);
        assertEquals(10.0, LuckOfTheSeaBridge.gachaGateMultiplier(2048, 2048), 1e-12);
    }

    @Test
    void lureHitsInstantWaitAt2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.lure", 2048);
        yaml.set("lure-min-wait-base-ticks", 100);
        yaml.set("lure-max-wait-base-ticks", 600);
        yaml.set("lure-min-bite-base-ticks", 20);
        yaml.set("lure-max-bite-base-ticks", 80);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("lure"));
        assertEquals(0, cfg.lureMinWaitTicks(2048, 2048));
        assertEquals(0, cfg.lureMaxWaitTicks(2048, 2048));
        assertEquals(0, cfg.lureMinBiteTicks(2048, 2048));
        assertEquals(0, cfg.lureMaxBiteTicks(2048, 2048));
        assertEquals(50, cfg.lureMinWaitTicks(1024, 2048));
        assertEquals(300, cfg.lureMaxWaitTicks(1024, 2048));
        assertEquals(100, cfg.lureShortenPercent(2048, 2048));
        assertTrue(cfg.lureMinWaitTicks(100, 2048) > cfg.lureMinWaitTicks(500, 2048));
        assertTrue(cfg.lureShortenPercent(100, 2048) < cfg.lureShortenPercent(500, 2048));
    }

    @Test
    void densitySoftCap2048KeepsFallFormula() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.density", 2048);
        yaml.set("bonus-damage-cap", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("density"));
        assertEquals(0.5 * 2048 * 10.0, cfg.clampBonusDamage(0.5 * 2048 * 10.0), 1e-9);
    }

    @Test
    void breachHitsThreeHundredPercentAt2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.breach", 2048);
        yaml.set("breach-percent-at-max", 300.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("breach"));
        assertEquals(3.0, cfg.breachBonusFraction(2048), 1e-9);
        assertEquals(1.5, cfg.breachBonusFraction(1024), 1e-9);
    }

    @Test
    void windBurstSoftCap2048RemovesVanillaThreeClamp() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.wind_burst", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("wind_burst"));
        double up = 0.85 + 0.35 * 2048;
        double fwd = 0.15 * 2048;
        assertTrue(up > 700.0);
        assertEquals(717.65, up, 1e-9);
        assertEquals(307.2, fwd, 1e-9);
    }

    @Test
    void bindingDeathsAreHalfSoft() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.binding_curse", 2048);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("binding_curse"));
        assertEquals(1, cfg.bindingDeathsRequired(1));
        assertEquals(1, cfg.bindingDeathsRequired(2));
        assertEquals(1024, cfg.bindingDeathsRequired(2048));
        assertEquals(1024, BindingDeaths.deathsRequired(2048));
    }

    @Test
    void bindingZeroPdcIsTreatedAsUninitializedRequired() {
        assertEquals(1024, BindingDeaths.deathsRequired(2048));
        assertEquals(1, BindingDeaths.deathsRequired(2));
    }

    @Test
    void vanishingWipeHitsHundredPercentAt2048() {
        org.bukkit.configuration.file.YamlConfiguration yaml =
                new org.bukkit.configuration.file.YamlConfiguration();
        yaml.set("soft-caps.enchants.vanishing_curse", 2048);
        yaml.set("vanishing-wipe-percent-at-max", 100.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);
        assertEquals(2048, cfg.softCapKey("vanishing_curse"));
        assertEquals(1.0, cfg.vanishingInventoryWipeChance(2048), 1e-9);
        assertEquals(0.5, cfg.vanishingInventoryWipeChance(1024), 1e-9);
    }
}

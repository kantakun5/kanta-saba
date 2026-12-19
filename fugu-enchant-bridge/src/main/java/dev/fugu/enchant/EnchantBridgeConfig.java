package dev.fugu.enchant;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;

/** Runtime knobs for soft caps and flat protection. */
public final class EnchantBridgeConfig {
    private final boolean enabled;
    private final double bonusDamageCap;
    private final int fireTicksCap;
    private final double knockbackCap;
    private final double protectionFlatCap;
    private final double protectionPerLevel;
    private final double featherFallingPerLevel;
    private final double fireProtectionPerLevel;
    private final double fireBurnReducePerLevel;
    private final double blastProtectionPerLevel;
    private final double blastKnockbackReducePerLevel;
    private final double projectileProtectionPerLevel;
    private final double thornsReflectPercentAtMax;
    private final double thornsChancePerPiece;
    private final double aquaMiningEfficiencyCap;
    private final int aquaTunnelLevelStep;
    private final int aquaTunnelMaxBreaks;
    private final int frostWalkerRadiusCap;
    private final double soulSpeedScalarCap;
    private final double depthStriderWaterSpeedCap;
    private final double swiftSneakSpeedCap;
    private final int lootingRollsCap;
    private final java.util.Set<String> lootingAllowedWorlds;
    private final int fortuneRollsCap;
    private final double silkChestProcChanceCap;
    private final double sweepingEdgeRadiusAtMax;
    private final double sweepingEdgeAngleAtMax;
    private final double efficiencyAttributeCap;
    private final boolean efficiencyAoeEnabled;
    private final double efficiencyAoeRangeScale;
    private final int efficiencyAoeMaxExtraBreaks;
    private final int efficiencyAoeStartLevel;
    private final int efficiencyAoeLevelStep;
    private final int efficiencyBedrockLevel;
    private final int mendingRepairPerSoft;
    private final int infinityUsesPerSoft;
    private final double piercingMetersAtMax;
    private final int multishotArrowsAtMax;
    private final int quickChargeBowBaseTicks;
    private final int quickChargeCrossbowBaseTicks;
    private final int quickChargeTridentBaseTicks;
    private final double loyaltyThrowSpeedAtMax;
    private final double loyaltyReturnSpeedAtMax;
    private final double riptideStrengthCap;
    private final int channelingBoltsAtMax;
    private final int luckOfTheSeaExtrasAtMax;
    private final int lureMinWaitBaseTicks;
    private final int lureMaxWaitBaseTicks;
    private final int lureMinBiteBaseTicks;
    private final int lureMaxBiteBaseTicks;
    private final double breachPercentAtMax;
    private final double windBurstUpCap;
    private final double windBurstForwardCap;
    private final double vanishingWipePercentAtMax;
    private final double lungeImpulsePerLevel;
    private final double lungeImpulseCap;
    private final double lungeExhaustionPerLevel;
    private final double lungeExhaustionCap;
    private final boolean statLore;
    private final boolean durabilityLore;
    private final EnchantSoftCaps softCaps;
    private final boolean additionalFeaturesAllowed;
    private final boolean betterMendingEnabled;
    private final long betterMendingXpPerClick;
    private final long betterMendingRepairPerXp;
    private final long betterMendingCooldownMillis;
    private final boolean anvilUnlockerEnabled;
    private final int anvilUnlockerMaxRepairCost;

    public EnchantBridgeConfig(FileConfiguration config) {
        this(config, true);
    }

    /**
     * @param additionalFeaturesAllowed B-243a gate: {@code true} only when config.yml passed the
     *     strict two-stage parse and version migration (default {@code true} for test/raw configs)
     */
    public EnchantBridgeConfig(FileConfiguration config, boolean additionalFeaturesAllowed) {
        this.additionalFeaturesAllowed = additionalFeaturesAllowed;
        this.betterMendingEnabled = config.getBoolean("better-mending.enabled", true);
        this.betterMendingXpPerClick = Math.max(0L, config.getLong("better-mending.xp-per-click", 20L));
        this.betterMendingRepairPerXp = Math.max(0L, config.getLong("better-mending.repair-per-xp", 2L));
        this.betterMendingCooldownMillis =
                Math.max(0L, config.getLong("better-mending.cooldown-millis", 0L));
        this.anvilUnlockerEnabled = config.getBoolean("anvil-unlocker.enabled", true);
        this.anvilUnlockerMaxRepairCost =
                config.getInt("anvil-unlocker.max-repair-cost", 32767);
        this.enabled = config.getBoolean("enabled", true);
        this.bonusDamageCap = Math.max(0.0, config.getDouble("bonus-damage-cap", 0.0));
        this.fireTicksCap = Math.max(0, config.getInt("fire-ticks-cap", 0));
        this.knockbackCap = Math.max(0.0, config.getDouble("knockback-cap", 15.0));
        this.protectionFlatCap = Math.max(0.5, config.getDouble("protection-flat-cap", 1_048_576.0));
        this.protectionPerLevel = Math.max(0.0, config.getDouble("protection-per-level", 0.5));
        this.featherFallingPerLevel =
                Math.max(0.0, config.getDouble("feather-falling-per-level", 0.5));
        this.fireProtectionPerLevel =
                Math.max(0.0, config.getDouble("fire-protection-per-level", 0.5));
        this.fireBurnReducePerLevel =
                Math.max(0.0, config.getDouble("fire-burn-reduce-per-level", 0.5));
        this.blastProtectionPerLevel =
                Math.max(0.0, config.getDouble("blast-protection-per-level", 0.5));
        this.blastKnockbackReducePerLevel =
                Math.max(0.0, config.getDouble("blast-knockback-reduce-per-level", 0.5));
        this.projectileProtectionPerLevel =
                Math.max(0.0, config.getDouble("projectile-protection-per-level", 0.5));
        this.thornsReflectPercentAtMax =
                Math.max(0.0, config.getDouble("thorns-reflect-percent-at-max", 500.0));
        this.thornsChancePerPiece =
                Math.max(0.0, Math.min(1.0, config.getDouble("thorns-chance-per-piece", 0.20)));
        this.aquaMiningEfficiencyCap =
                Math.max(1.0, config.getDouble("aqua-mining-efficiency-cap", 250.0));
        this.aquaTunnelLevelStep = Math.max(1, config.getInt("aqua-tunnel-level-step", 50));
        this.aquaTunnelMaxBreaks = Math.max(0, config.getInt("aqua-tunnel-max-breaks", 48));
        this.frostWalkerRadiusCap = Math.max(0, config.getInt("frost-walker-radius-cap", 24));
        this.soulSpeedScalarCap = Math.max(0.0, config.getDouble("soul-speed-scalar-cap", 5.0));
        this.depthStriderWaterSpeedCap =
                Math.max(0.0, config.getDouble("depth-strider-water-speed-cap", 5.0));
        this.swiftSneakSpeedCap = Math.max(0.0, config.getDouble("swift-sneak-speed-cap", 5.0));
        this.lootingRollsCap = Math.max(0, config.getInt("looting-rolls-cap", 128));
        this.lootingAllowedWorlds =
                config.contains("looting.allowed-worlds")
                        ? java.util.Set.copyOf(config.getStringList("looting.allowed-worlds"))
                        : java.util.Set.of("world", "world_nether", "world_the_end");
        this.fortuneRollsCap = Math.max(0, config.getInt("fortune-rolls-cap", 128));
        this.silkChestProcChanceCap =
                Math.max(0.0, config.getDouble("silk-chest-proc-chance-cap", 0.005));
        this.sweepingEdgeRadiusAtMax =
                Math.max(0.5, config.getDouble("sweeping-edge-radius-at-max", 8.0));
        this.sweepingEdgeAngleAtMax =
                Math.max(1.0, Math.min(360.0, config.getDouble("sweeping-edge-angle-at-max", 360.0)));
        this.efficiencyAttributeCap =
                Math.max(1.0, config.getDouble("efficiency-attribute-cap", 250.0));
        this.efficiencyAoeEnabled = config.getBoolean("efficiency-aoe-enabled", true);
        this.efficiencyAoeRangeScale =
                Math.max(0.0, Math.min(1.0, config.getDouble("efficiency-aoe-range-scale", 0.25)));
        this.efficiencyAoeMaxExtraBreaks =
                Math.max(0, config.getInt("efficiency-aoe-max-extra-breaks", 48));
        this.efficiencyAoeStartLevel = Math.max(1, config.getInt("efficiency-aoe-start-level", 128));
        this.efficiencyAoeLevelStep = Math.max(1, config.getInt("efficiency-aoe-level-step", 64));
        this.efficiencyBedrockLevel = Math.max(1, config.getInt("efficiency-bedrock-level", 2048));
        this.mendingRepairPerSoft = Math.max(1, config.getInt("mending-repair-per-soft", 6));
        this.infinityUsesPerSoft = Math.max(1, config.getInt("infinity-uses-per-soft", 50));
        this.piercingMetersAtMax =
                Math.max(0.5, config.getDouble("piercing-meters-at-max", 16.0));
        this.multishotArrowsAtMax = Math.max(1, config.getInt("multishot-arrows-at-max", 64));
        this.quickChargeBowBaseTicks =
                Math.max(1, config.getInt("quick-charge-bow-base-ticks", 20));
        this.quickChargeCrossbowBaseTicks =
                Math.max(1, config.getInt("quick-charge-crossbow-base-ticks", 25));
        this.quickChargeTridentBaseTicks =
                Math.max(1, config.getInt("quick-charge-trident-base-ticks", 10));
        this.loyaltyThrowSpeedAtMax =
                Math.max(1.0, config.getDouble("loyalty-throw-speed-at-max", 12.0));
        this.loyaltyReturnSpeedAtMax =
                Math.max(1.0, config.getDouble("loyalty-return-speed-at-max", 64.0));
        this.riptideStrengthCap =
                Math.max(0.0, config.getDouble("riptide-strength-cap", 8.0));
        this.channelingBoltsAtMax = Math.max(1, config.getInt("channeling-bolts-at-max", 64));
        this.luckOfTheSeaExtrasAtMax =
                Math.max(0, config.getInt("luck-of-the-sea-extras-at-max", 32));
        this.lureMinWaitBaseTicks = Math.max(0, config.getInt("lure-min-wait-base-ticks", 100));
        this.lureMaxWaitBaseTicks = Math.max(0, config.getInt("lure-max-wait-base-ticks", 600));
        this.lureMinBiteBaseTicks = Math.max(0, config.getInt("lure-min-bite-base-ticks", 20));
        this.lureMaxBiteBaseTicks = Math.max(0, config.getInt("lure-max-bite-base-ticks", 80));
        this.breachPercentAtMax =
                Math.max(0.0, config.getDouble("breach-percent-at-max", 300.0));
        this.windBurstUpCap = Math.max(0.0, config.getDouble("wind-burst-up-cap", 8.0));
        this.windBurstForwardCap =
                Math.max(0.0, config.getDouble("wind-burst-forward-cap", 4.0));
        this.vanishingWipePercentAtMax =
                Math.max(0.0, config.getDouble("vanishing-wipe-percent-at-max", 100.0));
        this.lungeImpulsePerLevel =
                Math.max(0.0, config.getDouble("lunge-impulse-per-level", 0.458));
        this.lungeImpulseCap = Math.max(0.0, config.getDouble("lunge-impulse-cap", 5.0));
        this.lungeExhaustionPerLevel =
                Math.max(0.0, config.getDouble("lunge-exhaustion-per-level", 4.0));
        this.lungeExhaustionCap = Math.max(0.0, config.getDouble("lunge-exhaustion-cap", 12.0));
        this.statLore = config.getBoolean("stat-lore", true);
        this.durabilityLore = config.getBoolean("durability-lore", true);
        this.softCaps = new EnchantSoftCaps(config);
    }

    public boolean enabled() {
        return enabled;
    }

    /** B-243a additional features (E-01/E-02) are allowed only when the strict config gate passed. */
    public boolean additionalFeaturesAllowed() {
        return additionalFeaturesAllowed;
    }

    public boolean betterMendingEnabled() {
        return betterMendingEnabled;
    }

    public long betterMendingXpPerClick() {
        return betterMendingXpPerClick;
    }

    public long betterMendingRepairPerXp() {
        return betterMendingRepairPerXp;
    }

    public long betterMendingCooldownMillis() {
        return betterMendingCooldownMillis;
    }

    public boolean anvilUnlockerEnabled() {
        return anvilUnlockerEnabled;
    }

    public int anvilUnlockerMaxRepairCost() {
        return anvilUnlockerMaxRepairCost;
    }

    public EnchantSoftCaps softCaps() {
        return softCaps;
    }

    /** Soft-cap used for effect math for this enchant (high-level headroom). */
    public int softCap(Enchantment enchantment) {
        return softCaps.resolve(enchantment);
    }

    /** Soft-cap by enchant key (offline-safe for lore / unit tests). */
    public int softCapKey(String enchantKey) {
        return softCaps.resolveKey(enchantKey);
    }

    public double bonusDamageCap() {
        return bonusDamageCap;
    }

    public int fireTicksCap() {
        return fireTicksCap;
    }

    /** 0 = unlimited. */
    public int clampFireTicks(int raw) {
        int v = Math.max(0, raw);
        if (fireTicksCap <= 0) {
            return v;
        }
        return Math.min(fireTicksCap, v);
    }

    public double knockbackCap() {
        return knockbackCap;
    }

    /** 0 = unlimited. */
    public double clampKnockback(double raw) {
        double v = Math.max(0.0, raw);
        if (knockbackCap <= 0.0) {
            return v;
        }
        return Math.min(knockbackCap, v);
    }

    public int protectionLevelSoftCap() {
        return softCaps.protectionCap();
    }

    public double protectionFlatCap() {
        return protectionFlatCap;
    }

    public double protectionPerLevel() {
        return protectionPerLevel;
    }

    public double featherFallingPerLevel() {
        return featherFallingPerLevel;
    }

    public double fireProtectionPerLevel() {
        return fireProtectionPerLevel;
    }

    /** Flat fire-ticks removed per soft level (not percent). */
    public double fireBurnReducePerLevel() {
        return fireBurnReducePerLevel;
    }

    public int fireBurnReduceTicks(int softLevel) {
        if (softLevel <= 0) {
            return 0;
        }
        return (int) Math.floor(fireBurnReducePerLevel * softLevel);
    }

    public double blastProtectionPerLevel() {
        return blastProtectionPerLevel;
    }

    /** Flat cut from explosion knockback velocity length (not percent). */
    public double blastKnockbackReducePerLevel() {
        return blastKnockbackReducePerLevel;
    }

    public double blastKnockbackReduce(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        return blastKnockbackReducePerLevel * softLevel;
    }

    public double projectileProtectionPerLevel() {
        return projectileProtectionPerLevel;
    }

    /** Reflect % of incoming damage at this enchant's soft-cap (e.g. 500 at Lv2048). */
    public double thornsReflectPercentAtMax() {
        return thornsReflectPercentAtMax;
    }

    public double thornsChancePerPiece() {
        return thornsChancePerPiece;
    }

    public double aquaMiningEfficiencyCap() {
        return aquaMiningEfficiencyCap;
    }

    public int aquaTunnelLevelStep() {
        return aquaTunnelLevelStep;
    }

    public int aquaTunnelMaxBreaks() {
        return aquaTunnelMaxBreaks;
    }

    /** 0 = no extra radius ceiling (radius grows with soft level). */
    public int frostWalkerRadiusCap() {
        return frostWalkerRadiusCap;
    }

    public int frostWalkerRadius(int softLevel) {
        if (softLevel <= 0) {
            return 0;
        }
        long radius = 2L + (long) softLevel;
        if (frostWalkerRadiusCap > 0) {
            radius = Math.min(radius, (long) frostWalkerRadiusCap);
        }
        return (int) Math.min(Integer.MAX_VALUE, radius);
    }

    /** 0 = no scalar ceiling. Formula: soft×0.105+0.3 */
    public double soulSpeedScalarCap() {
        return soulSpeedScalarCap;
    }

    public double soulSpeedScalar(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double amount = softLevel * 0.105 + 0.3;
        if (soulSpeedScalarCap > 0.0) {
            return Math.min(soulSpeedScalarCap, amount);
        }
        return amount;
    }

    public double depthStriderWaterSpeedCap() {
        return depthStriderWaterSpeedCap;
    }

    /** In-water MOVEMENT_SPEED ADD_SCALAR bonus for Depth Strider Lv4+. */
    public double depthStriderWaterSpeedBonus(int totalSoft) {
        return totalSoft <= 3
                ? 0.0
                : clamp((totalSoft - 3) * 0.05, depthStriderWaterSpeedCap);
    }

    public double swiftSneakSpeedCap() {
        return swiftSneakSpeedCap;
    }

    /** Sneaking MOVEMENT_SPEED ADD_SCALAR bonus for Swift Sneak Lv6+. */
    public double swiftSneakBonusScalar(int totalSoft) {
        return totalSoft <= 5
                ? 0.0
                : clamp((totalSoft - 5) * 0.05, swiftSneakSpeedCap);
    }

    /** 0 = no sneaking-speed ceiling. Formula: 0.15×soft */
    public double swiftSneakSpeed(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double amount = 0.15 * softLevel;
        if (swiftSneakSpeedCap > 0.0) {
            return Math.min(swiftSneakSpeedCap, amount);
        }
        return amount;
    }

    /** 0 = unlimited looting rolls. */
    public int lootingRollsCap() {
        return lootingRollsCap;
    }

    /**
     * Worlds where native Looting (B-248 condition 2) may grant extras. Empty = deny-all.
     * {@code fugu_raid*}/{@code fugu_hunt*} are always refused by the policy itself.
     */
    public java.util.Set<String> lootingAllowedWorlds() {
        return lootingAllowedWorlds;
    }

    /** 0 = unlimited looting rolls. */
    public int lootingRolls(int bridgePower) {
        int power = Math.max(0, bridgePower);
        if (lootingRollsCap <= 0) {
            return power;
        }
        return Math.min(lootingRollsCap, power);
    }

    /** 0 = unlimited fortune extra rolls. */
    public int fortuneRollsCap() {
        return fortuneRollsCap;
    }

    /** 0 = unlimited fortune extra rolls (was hard 24). */
    public int fortuneRolls(int softLevel) {
        int soft = Math.max(0, softLevel);
        if (fortuneRollsCap <= 0) {
            return soft;
        }
        return Math.min(fortuneRollsCap, soft);
    }

    /** Fortune drop chance per extra roll. Soft saturates at ~0.95 quickly. */
    public double fortuneChance(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        return Math.min(0.95, 0.20 + 0.08 * softLevel);
    }

    /** 0 = unlimited Silk Touch chest proc chance. */
    public double silkChestProcChanceCap() {
        return silkChestProcChanceCap;
    }

    public double silkChestProcChance(int softLevel) {
        double raw = SilkMining.chestProcChance(softLevel);
        if (raw <= 0.0) {
            return 0.0;
        }
        if (silkChestProcChanceCap > 0.0) {
            return Math.min(silkChestProcChanceCap, raw);
        }
        return raw;
    }

    /**
     * Sweep radius at this soft level. Scales to {@link #sweepingEdgeRadiusAtMax} at softCap (e.g.
     * 8 at 2048).
     */
    public double sweepingRadius(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return sweepingEdgeRadiusAtMax * (soft / (double) cap);
    }

    /** Full cone angle in degrees (max 360). Scales with soft/softCap. */
    public double sweepingAngleDegrees(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return sweepingEdgeAngleAtMax * (soft / (double) cap);
    }

    public double efficiencyAttributeCap() {
        return efficiencyAttributeCap;
    }

    /**
     * Face AoE via {@code player.breakBlock}. Each extra break hits Jobs/CMILib chunk PDC — keep
     * {@link #efficiencyAoeRangeScale} modest and {@link #efficiencyAoeMaxExtraBreaks} capped.
     */
    public boolean efficiencyAoeEnabled() {
        return efficiencyAoeEnabled;
    }

    public double efficiencyAoeRangeScale() {
        return efficiencyAoeRangeScale;
    }

    public int efficiencyAoeMaxExtraBreaks() {
        return efficiencyAoeMaxExtraBreaks;
    }

    public int efficiencyAoeStartLevel() {
        return efficiencyAoeStartLevel;
    }

    public int efficiencyAoeLevelStep() {
        return efficiencyAoeLevelStep;
    }

    public int efficiencyBedrockLevel() {
        return efficiencyBedrockLevel;
    }

    public int efficiencyAoeHalfExtent(int softLevel) {
        if (!efficiencyAoeEnabled) {
            return 0;
        }
        return EfficiencyMining.scaledAoeHalfExtent(
                softLevel,
                efficiencyAoeStartLevel,
                efficiencyAoeLevelStep,
                efficiencyAoeRangeScale);
    }

    /** Tunnel depth behind the face when instant-break, scaled by {@link #efficiencyAoeRangeScale}. */
    public int efficiencyAoeTunnelDepth(int softLevel, boolean instant) {
        if (!efficiencyAoeEnabled || !instant) {
            return 0;
        }
        int raw = AquaMining.tunnelDepth(softLevel, true, aquaTunnelLevelStep);
        return EfficiencyMining.scaledTunnelDepth(raw, efficiencyAoeRangeScale);
    }

    public boolean efficiencyCanBreakBedrock(int softLevel) {
        return EfficiencyMining.canBreakBedrock(softLevel, efficiencyBedrockLevel);
    }

    /** Durability repaired per XP orb point: {@code mending-repair-per-soft × soft}. */
    public int mendingRepairPerXp(int softLevel) {
        if (softLevel <= 0) {
            return 0;
        }
        long v = (long) mendingRepairPerSoft * (long) softLevel;
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, v));
    }

    /** Free place/consume uses from Infinity on a stack: soft × this. */
    public int infinityUsesPerSoft() {
        return infinityUsesPerSoft;
    }

    public int infinityBudget(int softLevel) {
        return InfinityUses.budget(softLevel, infinityUsesPerSoft);
    }

    public double piercingMetersAtMax() {
        return piercingMetersAtMax;
    }

    public double piercingMeters(int softLevel) {
        return PiercingBridge.meters(
                softLevel, softCapKey("piercing"), piercingMetersAtMax);
    }

    public int multishotArrowsAtMax() {
        return multishotArrowsAtMax;
    }

    public int multishotTotalArrows(int softLevel) {
        return MultishotBridge.totalArrows(
                softLevel, softCapKey("multishot"), multishotArrowsAtMax);
    }

    /**
     * Draw/charge duration in ticks. Soft 0 unused by caller; at soft-cap → 1 tick. Linear from
     * weapon base ticks down to 1.
     */
    public int quickChargeTicks(int softLevel, int softCap, org.bukkit.Material weapon) {
        int base =
                switch (weapon) {
                    case BOW -> quickChargeBowBaseTicks;
                    case TRIDENT -> quickChargeTridentBaseTicks;
                    default -> quickChargeCrossbowBaseTicks;
                };
        return quickChargeTicksFromBase(softLevel, softCap, base);
    }

    private int quickChargeTicksFromBase(int softLevel, int softCap, int base) {
        if (softLevel <= 0) {
            return base;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return Math.max(
                1,
                (int)
                        Math.round(
                                1.0
                                        + (base - 1)
                                                * (1.0 - soft / (double) cap)));
    }

    /** Throw velocity multiplier: 1 at soft0→n/a, {@link #loyaltyThrowSpeedAtMax} at soft-cap. */
    public double loyaltyThrowSpeedMultiplier(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 1.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return 1.0 + (loyaltyThrowSpeedAtMax - 1.0) * (soft / (double) cap);
    }

    /** Blocks-per-tick yank toward owner while returning. */
    public double loyaltyReturnSpeed(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return loyaltyReturnSpeedAtMax * (soft / (double) cap);
    }

    /** 0 = no Riptide launch strength ceiling. */
    public double riptideStrengthCap() {
        return riptideStrengthCap;
    }

    /** Riptide launch strength: 1.2 + 0.6×soft, clamped by {@link #riptideStrengthCap}. */
    public double riptideStrength(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double raw = 1.2 + 0.6 * softLevel;
        if (riptideStrengthCap > 0.0) {
            return Math.min(riptideStrengthCap, raw);
        }
        return raw;
    }

    public int channelingBoltsAtMax() {
        return channelingBoltsAtMax;
    }

    public int channelingBolts(int softLevel) {
        return ChannelingBridge.bolts(
                softLevel, softCapKey("channeling"), channelingBoltsAtMax);
    }

    public int luckOfTheSeaExtrasAtMax() {
        return luckOfTheSeaExtrasAtMax;
    }

    public int luckOfTheSeaExtraItems(int softLevel) {
        return LuckOfTheSeaBridge.extraItems(
                softLevel, softCapKey("luck_of_the_sea"), luckOfTheSeaExtrasAtMax);
    }

    /**
     * Lure wait ticks: lerp base → 0 at soft-cap (instant bite). Soft 0 unused by caller.
     */
    public int lureMinWaitTicks(int softLevel, int softCap) {
        return lureWaitTicks(softLevel, softCap, lureMinWaitBaseTicks);
    }

    public int lureMaxWaitTicks(int softLevel, int softCap) {
        return lureWaitTicks(softLevel, softCap, lureMaxWaitBaseTicks);
    }

    public int lureMinBiteTicks(int softLevel, int softCap) {
        return lureWaitTicks(softLevel, softCap, lureMinBiteBaseTicks);
    }

    public int lureMaxBiteTicks(int softLevel, int softCap) {
        return lureWaitTicks(softLevel, softCap, lureMaxBiteBaseTicks);
    }

    /** 0–100: how much of the vanilla wait window is removed at this soft level. */
    public int lureShortenPercent(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return (int) Math.round(100.0 * soft / cap);
    }

    private int lureWaitTicks(int softLevel, int softCap, int base) {
        if (softLevel <= 0 || base <= 0) {
            return Math.max(0, base);
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(softLevel, cap);
        return Math.max(0, (int) Math.round(base * (1.0 - soft / (double) cap)));
    }

    /**
     * Breach bonus as a fraction of current hit damage. Soft-cap → {@link #breachPercentAtMax}%
     * (e.g. 300 → +3.0× damage).
     */
    public double breachBonusFraction(int softLevel) {
        if (softLevel <= 0 || breachPercentAtMax <= 0.0) {
            return 0.0;
        }
        int cap = softCapKey("breach");
        if (cap <= 0 || cap == Integer.MAX_VALUE) {
            cap = 2048;
        }
        int soft = Math.min(softLevel, cap);
        return (breachPercentAtMax / 100.0) * (soft / (double) cap);
    }

    public double breachPercentAtMax() {
        return breachPercentAtMax;
    }

    /** 0 = no Wind Burst upward velocity ceiling. */
    public double windBurstUpCap() {
        return windBurstUpCap;
    }

    /** 0 = no Wind Burst forward velocity ceiling. */
    public double windBurstForwardCap() {
        return windBurstForwardCap;
    }

    public double windBurstUp(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double raw = 0.85 + 0.35 * softLevel;
        if (windBurstUpCap > 0.0) {
            return Math.min(windBurstUpCap, raw);
        }
        return raw;
    }

    public double windBurstForward(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double raw = 0.15 * softLevel;
        if (windBurstForwardCap > 0.0) {
            return Math.min(windBurstForwardCap, raw);
        }
        return raw;
    }

    /** Binding deaths before release: {@code max(1, soft/2)} (= 0.5×soft). */
    public int bindingDeathsRequired(int softLevel) {
        return BindingDeaths.deathsRequired(softLevel);
    }

    /**
     * Chance to wipe the whole inventory on death when any Vanishing item is present. Soft-cap →
     * {@link #vanishingWipePercentAtMax}% (2048 → 100%).
     */
    public double vanishingInventoryWipeChance(int softLevel) {
        if (softLevel <= 0 || vanishingWipePercentAtMax <= 0.0) {
            return 0.0;
        }
        int cap = softCapKey("vanishing_curse");
        if (cap <= 0 || cap == Integer.MAX_VALUE) {
            cap = 2048;
        }
        int soft = Math.min(softLevel, cap);
        return Math.min(1.0, (vanishingWipePercentAtMax / 100.0) * (soft / (double) cap));
    }

    public double vanishingWipePercentAtMax() {
        return vanishingWipePercentAtMax;
    }

    public double lungeImpulsePerLevel() {
        return lungeImpulsePerLevel;
    }

    public double lungeImpulseCap() {
        return lungeImpulseCap;
    }

    public double lungeImpulse(int soft) {
        if (soft <= 0) {
            return 0.0;
        }
        return clamp(lungeImpulsePerLevel * soft, lungeImpulseCap);
    }

    public double lungeExhaustionPerLevel() {
        return lungeExhaustionPerLevel;
    }

    public double lungeExhaustionCap() {
        return lungeExhaustionCap;
    }

    public double lungeExhaustion(int soft) {
        if (soft <= 0) {
            return 0.0;
        }
        return clamp(lungeExhaustionPerLevel * soft, lungeExhaustionCap);
    }

    private static double clamp(double val, double cap) {
        if (val <= 0.0) {
            return 0.0;
        }
        return cap > 0.0 ? Math.min(cap, val) : val;
    }

    public boolean statLore() {
        return statLore;
    }

    /** Show {@code remaining/max} durability in item stat lore (damageable items). */
    public boolean durabilityLore() {
        return durabilityLore;
    }

    /** soft/3 with no ceiling — Depth Strider has no soft-cap. */
    public double depthStriderEfficiency(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        return softLevel / 3.0;
    }

    /** Proc chance from piece count (armor+offhand). Capped at 100%. */
    public double thornsProcChance(int pieceCount) {
        if (pieceCount <= 0) {
            return 0.0;
        }
        return Math.min(1.0, thornsChancePerPiece * pieceCount);
    }

    public double thornsReflectPercent(int softLevel, int softCap) {
        if (softLevel <= 0 || softCap <= 0) {
            return 0.0;
        }
        int soft = Math.min(softLevel, softCap);
        return thornsReflectPercentAtMax * (soft / (double) softCap);
    }

    public double thornsReflectDamage(int softLevel, int softCap, double incomingDamage) {
        if (incomingDamage <= 0) {
            return 0.0;
        }
        return incomingDamage * (thornsReflectPercent(softLevel, softCap) / 100.0);
    }

    public double clampBonusDamage(double raw) {
        double v = Math.max(0.0, raw);
        if (bonusDamageCap <= 0.0) {
            return v;
        }
        return Math.min(bonusDamageCap, v);
    }

    public int softProtectionLevel(int raw) {
        return Math.max(0, Math.min(protectionLevelSoftCap(), raw));
    }

    public double clampFlatProtection(double raw) {
        return Math.min(protectionFlatCap, Math.max(0.0, raw));
    }
}

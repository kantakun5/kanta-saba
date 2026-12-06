package dev.fugu.enchant;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;

/** Runtime knobs for soft caps and percentage protection. */
public final class EnchantBridgeConfig {
    private final boolean enabled;
    private final double bonusDamageCap;
    private final int fireTicksCap;
    private final double knockbackCap;
    private final double protectionFlatCap;
    private final double protectionPerLevel;
    private final int protectionInvincibleLevel;
    private final double featherFallingPerLevel;
    private final double fireProtectionPerLevel;
    private final double fireBurnReducePerLevel;
    private final double blastProtectionPerLevel;
    private final double blastKnockbackReducePerLevel;
    private final double projectileProtectionPerLevel;
    private final double thornsReflectPercentAtMax;
    private final double thornsReflectPercentBelowMax;
    private final boolean thornsInstantKillAtCap;
    private final double thornsChancePerPiece;
    private final double aquaMiningEfficiencyCap;
    private final int aquaTunnelLevelStep;
    private final int frostWalkerRadiusCap;
    private final double soulSpeedScalarCap;
    private final double swiftSneakSpeedCap;
    private final int lootingRollsCap;
    private final int fortuneRollsCap;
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
    private final int channelingBoltsAtMax;
    private final int luckOfTheSeaExtrasAtMax;
    private final int lureMinWaitBaseTicks;
    private final int lureMaxWaitBaseTicks;
    private final int lureMinBiteBaseTicks;
    private final int lureMaxBiteBaseTicks;
    private final double breachPercentAtMax;
    private final double vanishingWipePercentAtMax;
    private final boolean statLore;
    private final boolean durabilityLore;
    private final EnchantSoftCaps softCaps;

    public EnchantBridgeConfig(FileConfiguration config) {
        this.enabled = config.getBoolean("enabled", true);
        this.bonusDamageCap = Math.max(0.0, config.getDouble("bonus-damage-cap", 0.0));
        this.fireTicksCap = Math.max(0, config.getInt("fire-ticks-cap", 0));
        this.knockbackCap = Math.max(0.0, config.getDouble("knockback-cap", 0.0));
        this.protectionFlatCap = Math.max(0.5, config.getDouble("protection-flat-cap", 1_048_576.0));
        this.protectionPerLevel = Math.max(0.0, config.getDouble("protection-per-level", 0.5));
        this.protectionInvincibleLevel =
                Math.max(1, config.getInt("protection-invincible-level", 2048));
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
        this.thornsReflectPercentBelowMax =
                Math.max(0.0, config.getDouble("thorns-reflect-percent-below-max", 80.0));
        this.thornsInstantKillAtCap =
                config.getBoolean("thorns-instant-kill-at-cap", true);
        this.thornsChancePerPiece =
                Math.max(0.0, Math.min(1.0, config.getDouble("thorns-chance-per-piece", 0.20)));
        this.aquaMiningEfficiencyCap =
                Math.max(1.0, config.getDouble("aqua-mining-efficiency-cap", 250.0));
        this.aquaTunnelLevelStep = Math.max(1, config.getInt("aqua-tunnel-level-step", 50));
        this.frostWalkerRadiusCap = Math.max(0, config.getInt("frost-walker-radius-cap", 0));
        this.soulSpeedScalarCap = Math.max(0.0, config.getDouble("soul-speed-scalar-cap", 0.0));
        this.swiftSneakSpeedCap = Math.max(0.0, config.getDouble("swift-sneak-speed-cap", 0.0));
        this.lootingRollsCap = Math.max(0, config.getInt("looting-rolls-cap", 0));
        this.fortuneRollsCap = Math.max(0, config.getInt("fortune-rolls-cap", 0));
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
                Math.max(1, config.getInt("quick-charge-trident-base-ticks", 20));
        this.loyaltyThrowSpeedAtMax =
                Math.max(1.0, config.getDouble("loyalty-throw-speed-at-max", 12.0));
        this.loyaltyReturnSpeedAtMax =
                Math.max(1.0, config.getDouble("loyalty-return-speed-at-max", 64.0));
        this.channelingBoltsAtMax = Math.max(1, config.getInt("channeling-bolts-at-max", 64));
        this.luckOfTheSeaExtrasAtMax =
                Math.max(0, config.getInt("luck-of-the-sea-extras-at-max", 32));
        this.lureMinWaitBaseTicks = Math.max(0, config.getInt("lure-min-wait-base-ticks", 100));
        this.lureMaxWaitBaseTicks = Math.max(0, config.getInt("lure-max-wait-base-ticks", 600));
        this.lureMinBiteBaseTicks = Math.max(0, config.getInt("lure-min-bite-base-ticks", 20));
        this.lureMaxBiteBaseTicks = Math.max(0, config.getInt("lure-max-bite-base-ticks", 80));
        this.breachPercentAtMax =
                Math.max(0.0, config.getDouble("breach-percent-at-max", 300.0));
        this.vanishingWipePercentAtMax =
                Math.max(0.0, config.getDouble("vanishing-wipe-percent-at-max", 100.0));
        this.statLore = config.getBoolean("stat-lore", true);
        this.durabilityLore = config.getBoolean("durability-lore", true);
        this.softCaps = new EnchantSoftCaps(config);
    }

    public boolean enabled() {
        return enabled;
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

    /**
     * Total true Protection-family level that reaches 100% reduction (invincible). Default 2048,
     * matching the protection soft-cap.
     */
    public int protectionInvincibleLevel() {
        return protectionInvincibleLevel;
    }

    /**
     * Fraction of incoming damage removed by Protection-family levels: {@code 0.0} when there is
     * no level, exactly {@code 1.0} at/above {@code invincibleLevel} (damage 0 = invincible), and
     * {@code level / invincibleLevel} in between (Lv40 → ≈1.95%, Lv2048 → 100%).
     */
    public double protectionReductionRatio(int totalEffectiveLevel, int invincibleLevel) {
        if (totalEffectiveLevel <= 0 || invincibleLevel <= 0) {
            return 0.0;
        }
        if (totalEffectiveLevel >= invincibleLevel) {
            return 1.0;
        }
        return totalEffectiveLevel / (double) invincibleLevel;
    }

    /** {@link #protectionReductionRatio(int, int)} using the configured invincible level. */
    public double protectionReductionRatio(int totalEffectiveLevel) {
        return protectionReductionRatio(totalEffectiveLevel, protectionInvincibleLevel);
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

    /** Max reflect % strictly below the soft-cap (default 80 → never one-shots below Lv2048). */
    public double thornsReflectPercentBelowMax() {
        return thornsReflectPercentBelowMax;
    }

    /** Whether reaching the Thorns soft-cap turns the reflect into a guaranteed kill. */
    public boolean thornsInstantKillAtCap() {
        return thornsInstantKillAtCap;
    }

    /** Instant-kill reflect only when the configured flag is on and soft level reached the cap. */
    public boolean thornsIsInstantKill(int softLevel, int softCap) {
        return thornsInstantKillAtCap && softCap > 0 && softLevel >= softCap;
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

    /** 0 = no extra radius ceiling (radius grows with soft level). */
    public int frostWalkerRadiusCap() {
        return frostWalkerRadiusCap;
    }

    public int frostWalkerRadius(int softLevel) {
        if (softLevel <= 0) {
            return 0;
        }
        int radius = 2 + softLevel;
        if (frostWalkerRadiusCap > 0) {
            return Math.min(radius, frostWalkerRadiusCap);
        }
        return radius;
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

    /** Hard safety ceiling preventing multi-million synchronous roll loops when cap=0. */
    public static final int HARD_MAX_LOOTING_ROLLS = 4096;
    public static final int HARD_MAX_FORTUNE_ROLLS = 4096;
    public static final double HARD_MAX_SWEEP_RADIUS = 32.0;

    /** 0 = bounded by HARD_MAX_LOOTING_ROLLS safety ceiling. */
    public int lootingRolls(int bridgePower) {
        int power = Math.max(0, bridgePower);
        int limit = lootingRollsCap <= 0 ? HARD_MAX_LOOTING_ROLLS : Math.min(lootingRollsCap, HARD_MAX_LOOTING_ROLLS);
        return Math.min(limit, power);
    }

    /** 0 = bounded by HARD_MAX_FORTUNE_ROLLS safety ceiling. */
    public int fortuneRolls(int softLevel) {
        int soft = Math.max(0, softLevel);
        int limit = fortuneRollsCap <= 0 ? HARD_MAX_FORTUNE_ROLLS : Math.min(fortuneRollsCap, HARD_MAX_FORTUNE_ROLLS);
        return Math.min(limit, soft);
    }

    /** Fortune drop chance per extra roll. Soft saturates at ~0.95 quickly. */
    public double fortuneChance(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        return Math.min(0.95, 0.20 + 0.08 * softLevel);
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
        int clamped = Math.min(softLevel, cap);
        double radius = sweepingEdgeRadiusAtMax * (clamped / (double) cap);
        return Math.min(HARD_MAX_SWEEP_RADIUS, radius);
    }

    /** Full cone angle in degrees (max 360). Scales with soft/softCap. */
    public double sweepingAngleDegrees(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int clamped = Math.min(softLevel, cap);
        return Math.min(360.0, sweepingEdgeAngleAtMax * (clamped / (double) cap));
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

    /** Riptide launch strength: 1.2 + 0.6×soft (no Lv3 ceiling). */
    public double riptideStrength(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        return 1.2 + 0.6 * softLevel;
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

    /** Binding deaths before release: {@code max(1, soft/4)} (= 0.25×soft, Lv2048 → 512). */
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

    /**
     * Reflect % of incoming damage. Below the soft-cap it ramps
     * {@code belowMax × soft/softCap} (Lv1024 of 2048 → 40%); at/above the cap it uses
     * {@link #thornsReflectPercentAtMax} (500%).
     */
    public double thornsReflectPercent(int softLevel, int softCap) {
        if (softLevel <= 0 || softCap <= 0) {
            return 0.0;
        }
        if (softCap == Integer.MAX_VALUE) {
            // "Unlimited" soft-cap: keep full effect rather than scaling against a huge number.
            return thornsReflectPercentAtMax;
        }
        if (softLevel >= softCap) {
            return thornsReflectPercentAtMax;
        }
        return thornsReflectPercentBelowMax * (softLevel / (double) softCap);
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

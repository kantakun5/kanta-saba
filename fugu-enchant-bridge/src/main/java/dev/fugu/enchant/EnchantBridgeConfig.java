package dev.fugu.enchant;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;

/** Runtime knobs for soft caps and flat protection. */
public final class EnchantBridgeConfig {
    /** B-131 user-locked safety ceilings. Config may lower them, never raise them. */
    static final double MAX_BONUS_DAMAGE_CAP = 10_240.0;
    static final int MAX_FORTUNE_ROLLS_CAP = 128;
    static final int MAX_LOOTING_ROLLS_CAP = 128;
    static final int MAX_FIRE_TICKS_CAP = 400;
    static final double MAX_KNOCKBACK_CAP = 4.0;
    static final int MAX_FROST_WALKER_RADIUS_CAP = 8;
    static final double MAX_SOUL_SPEED_SCALAR_CAP = 1.5;
    static final double MAX_SWIFT_SNEAK_SPEED_CAP = 0.6;
    static final int MAX_WIND_BURST_LEVEL_CAP = 16;
    static final double MAX_SWEEPING_RADIUS = 8.0;
    static final double MAX_SWEEPING_ANGLE = 360.0;
    /** B-131: Efficiency AoE input is clamped to the existing soft-cap (2048). */
    static final int MAX_EFFICIENCY_AOE_SOFT = 2048;
    /** B-131 Riptide: user chose the loose 12.0 b/t / 5 tick option. */
    static final double MAX_RIPTIDE_STRENGTH = 12.0;
    static final int MIN_RIPTIDE_COOLDOWN_TICKS = 5;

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
    private final int frostWalkerRadiusCap;
    private final double soulSpeedScalarCap;
    private final double swiftSneakSpeedCap;
    private final int lootingRollsCap;
    private final int fortuneRollsCap;
    private final double sweepingEdgeRadiusAtMax;
    private final double sweepingEdgeAngleAtMax;
    private final int windBurstLevelCap;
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
    private final double riptideStrengthCap;
    private final int riptideCooldownTicks;
    private final boolean statLore;
    private final boolean durabilityLore;
    private final EnchantSoftCaps softCaps;

    public EnchantBridgeConfig(FileConfiguration config) {
        this.enabled = config.getBoolean("enabled", true);
        // B-131: 0 / negative / invalid no longer means "unlimited". Missing or invalid values
        // fall back to the user-locked ceiling; explicit lower values are honoured.
        this.bonusDamageCap =
                lockedDouble(
                        config.getDouble("bonus-damage-cap", MAX_BONUS_DAMAGE_CAP),
                        MAX_BONUS_DAMAGE_CAP);
        this.fireTicksCap =
                lockedInt(config.getInt("fire-ticks-cap", MAX_FIRE_TICKS_CAP), MAX_FIRE_TICKS_CAP);
        this.knockbackCap =
                lockedDouble(
                        config.getDouble("knockback-cap", MAX_KNOCKBACK_CAP), MAX_KNOCKBACK_CAP);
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
        this.frostWalkerRadiusCap =
                lockedInt(
                        config.getInt("frost-walker-radius-cap", MAX_FROST_WALKER_RADIUS_CAP),
                        MAX_FROST_WALKER_RADIUS_CAP);
        this.soulSpeedScalarCap =
                lockedDouble(
                        config.getDouble("soul-speed-scalar-cap", MAX_SOUL_SPEED_SCALAR_CAP),
                        MAX_SOUL_SPEED_SCALAR_CAP);
        this.swiftSneakSpeedCap =
                lockedDouble(
                        config.getDouble("swift-sneak-speed-cap", MAX_SWIFT_SNEAK_SPEED_CAP),
                        MAX_SWIFT_SNEAK_SPEED_CAP);
        this.lootingRollsCap =
                lockedInt(
                        config.getInt("looting-rolls-cap", MAX_LOOTING_ROLLS_CAP),
                        MAX_LOOTING_ROLLS_CAP);
        this.fortuneRollsCap =
                lockedInt(
                        config.getInt("fortune-rolls-cap", MAX_FORTUNE_ROLLS_CAP),
                        MAX_FORTUNE_ROLLS_CAP);
        this.sweepingEdgeRadiusAtMax =
                lockedDouble(
                        config.getDouble("sweeping-edge-radius-at-max", MAX_SWEEPING_RADIUS),
                        MAX_SWEEPING_RADIUS);
        this.sweepingEdgeAngleAtMax =
                lockedDouble(
                        config.getDouble("sweeping-edge-angle-at-max", MAX_SWEEPING_ANGLE),
                        MAX_SWEEPING_ANGLE);
        this.windBurstLevelCap =
                lockedInt(
                        config.getInt("wind-burst-level-cap", MAX_WIND_BURST_LEVEL_CAP),
                        MAX_WIND_BURST_LEVEL_CAP);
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
        this.riptideStrengthCap =
                lockedDouble(
                        config.getDouble("riptide-strength-cap", MAX_RIPTIDE_STRENGTH),
                        MAX_RIPTIDE_STRENGTH);
        int riptideCooldown = config.getInt("riptide-cooldown-ticks", MIN_RIPTIDE_COOLDOWN_TICKS);
        // A larger explicit cooldown is safer and honoured; shorter values cannot bypass the
        // user-selected 5-tick floor.
        this.riptideCooldownTicks =
                riptideCooldown <= 0
                        ? MIN_RIPTIDE_COOLDOWN_TICKS
                        : Math.max(MIN_RIPTIDE_COOLDOWN_TICKS, riptideCooldown);
        this.statLore = config.getBoolean("stat-lore", true);
        this.durabilityLore = config.getBoolean("durability-lore", true);
        this.softCaps = new EnchantSoftCaps(config);
    }

    /** Positive finite values may lower a locked ceiling; 0/negative/NaN → the ceiling. */
    static double lockedDouble(double raw, double max) {
        if (!Double.isFinite(raw) || raw <= 0.0) {
            return max;
        }
        return Math.min(max, raw);
    }

    /** Positive values may lower a locked ceiling; 0/negative → the ceiling. */
    static int lockedInt(int raw, int max) {
        return raw <= 0 ? max : Math.min(max, raw);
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

    /** B-131: always capped (default 400). 0 is no longer unlimited. */
    public int clampFireTicks(int raw) {
        return clampFireTicks((long) raw);
    }

    /** Long input avoids {@code 80 * power} overflowing before the cap. */
    public int clampFireTicks(long raw) {
        long v = Math.max(0L, raw);
        int cap = fireTicksCap <= 0 ? MAX_FIRE_TICKS_CAP : fireTicksCap;
        return (int) Math.min(cap, v);
    }

    public double knockbackCap() {
        return knockbackCap;
    }

    /** B-131: always capped (default 4.0). 0 is no longer unlimited. */
    public double clampKnockback(double raw) {
        if (!Double.isFinite(raw)) {
            return 0.0;
        }
        double v = Math.max(0.0, raw);
        double cap = knockbackCap <= 0.0 ? MAX_KNOCKBACK_CAP : knockbackCap;
        return Math.min(cap, v);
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

    /** B-131: always capped (default 8). */
    public int frostWalkerRadiusCap() {
        return frostWalkerRadiusCap;
    }

    public int frostWalkerRadius(int softLevel) {
        if (softLevel <= 0) {
            return 0;
        }
        int cap = frostWalkerRadiusCap <= 0 ? MAX_FROST_WALKER_RADIUS_CAP : frostWalkerRadiusCap;
        long radius = 2L + softLevel;
        return (int) Math.min(cap, radius);
    }

    /** B-131: always capped (default 1.5). Formula: soft×0.105+0.3 */
    public double soulSpeedScalarCap() {
        return soulSpeedScalarCap;
    }

    public double soulSpeedScalar(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double cap = soulSpeedScalarCap <= 0.0 ? MAX_SOUL_SPEED_SCALAR_CAP : soulSpeedScalarCap;
        double amount = softLevel * 0.105 + 0.3;
        return Double.isFinite(amount) ? Math.min(cap, amount) : cap;
    }

    /** B-131: always capped (default 0.6). Formula: 0.15×soft */
    public double swiftSneakSpeed(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double cap = swiftSneakSpeedCap <= 0.0 ? MAX_SWIFT_SNEAK_SPEED_CAP : swiftSneakSpeedCap;
        double amount = 0.15 * softLevel;
        return Double.isFinite(amount) ? Math.min(cap, amount) : cap;
    }

    /** B-131: always capped (default 128). */
    public int lootingRolls(int bridgePower) {
        int power = Math.max(0, bridgePower);
        int cap = lootingRollsCap <= 0 ? MAX_LOOTING_ROLLS_CAP : lootingRollsCap;
        return Math.min(cap, power);
    }

    /** B-131: always capped (default 128). */
    public int fortuneRolls(int softLevel) {
        int soft = Math.max(0, softLevel);
        int cap = fortuneRollsCap <= 0 ? MAX_FORTUNE_ROLLS_CAP : fortuneRollsCap;
        return Math.min(cap, soft);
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
        // B-131: the two-hand product may exceed softCap; clamp only this effect's input so the
        // radius never passes the locked 8m ceiling.
        int soft = Math.min(Math.max(0, softLevel), cap);
        double max = Math.min(MAX_SWEEPING_RADIUS, sweepingEdgeRadiusAtMax);
        return max * (soft / (double) cap);
    }

    /** Full cone angle in degrees (max 360). Scales with soft/softCap. */
    public double sweepingAngleDegrees(int softLevel, int softCap) {
        if (softLevel <= 0) {
            return 0.0;
        }
        int cap = softCap <= 0 || softCap == Integer.MAX_VALUE ? 2048 : softCap;
        int soft = Math.min(Math.max(0, softLevel), cap);
        double max = Math.min(MAX_SWEEPING_ANGLE, sweepingEdgeAngleAtMax);
        return max * (soft / (double) cap);
    }

    /** B-131: Wind Burst input level ceiling (default 16). */
    public int windBurstLevelCap() {
        return windBurstLevelCap <= 0 ? MAX_WIND_BURST_LEVEL_CAP : windBurstLevelCap;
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
        int soft = Math.min(Math.max(0, softLevel), MAX_EFFICIENCY_AOE_SOFT);
        return EfficiencyMining.scaledAoeHalfExtent(
                soft,
                efficiencyAoeStartLevel,
                efficiencyAoeLevelStep,
                efficiencyAoeRangeScale);
    }

    /** Tunnel depth behind the face when instant-break, scaled by {@link #efficiencyAoeRangeScale}. */
    public int efficiencyAoeTunnelDepth(int softLevel, boolean instant) {
        if (!efficiencyAoeEnabled || !instant) {
            return 0;
        }
        int soft = Math.min(Math.max(0, softLevel), MAX_EFFICIENCY_AOE_SOFT);
        int raw = AquaMining.tunnelDepth(soft, true, aquaTunnelLevelStep);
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

    /**
     * Riptide launch strength in blocks/tick: 1.2 + 0.6×soft, capped at the user-selected 12.0.
     * The caller passes the <b>main-hand</b> soft level (vanilla Riptide does not use the offhand).
     */
    public double riptideStrength(int softLevel) {
        if (softLevel <= 0) {
            return 0.0;
        }
        double raw = 1.2 + 0.6 * softLevel;
        double cap = riptideStrengthCap <= 0.0 ? MAX_RIPTIDE_STRENGTH : riptideStrengthCap;
        return Math.min(cap, raw);
    }

    /** B-131: Riptide strength ceiling (default 12.0 b/t). */
    public double riptideStrengthCap() {
        return riptideStrengthCap <= 0.0 ? MAX_RIPTIDE_STRENGTH : riptideStrengthCap;
    }

    /** B-131: cooldown after a successful launch (default/floor 5 ticks). */
    public int riptideCooldownTicks() {
        return riptideCooldownTicks <= 0 ? MIN_RIPTIDE_COOLDOWN_TICKS : riptideCooldownTicks;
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
        if (incomingDamage <= 0 || !Double.isFinite(incomingDamage)) {
            return 0.0;
        }
        double reflect = incomingDamage * (thornsReflectPercent(softLevel, softCap) / 100.0);
        return Double.isFinite(reflect) ? reflect : 0.0;
    }

    /** B-131: always capped (default 10240). 0 is no longer unlimited. */
    public double clampBonusDamage(double raw) {
        if (!Double.isFinite(raw)) {
            return 0.0;
        }
        double v = Math.max(0.0, raw);
        double cap = bonusDamageCap <= 0.0 ? MAX_BONUS_DAMAGE_CAP : bonusDamageCap;
        return Math.min(cap, v);
    }

    public int softProtectionLevel(int raw) {
        return Math.max(0, Math.min(protectionLevelSoftCap(), raw));
    }

    public double clampFlatProtection(double raw) {
        return Math.min(protectionFlatCap, Math.max(0.0, raw));
    }
}

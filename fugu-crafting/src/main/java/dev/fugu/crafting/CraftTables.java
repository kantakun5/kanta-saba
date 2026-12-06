package dev.fugu.crafting;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Plan numbers. Invalid config sections fall back to these defaults one section at a time. */
final class CraftTables {
    private static final int DEFAULT_DEFENSE_MAX_PERCENT = 20;
    private static final int MAX_DEFENSE_CAP = 80;
    private static final double DEFAULT_CRIT_DAMAGE_MULTIPLIER = 1.35;
    private static final boolean DEFAULT_FEEDBACK_ENABLED = true;

    private final int[] thresholds;
    private final double[] weightLevel1;
    private final double[] weightLevel5;
    private final int[] slots;
    private final double rareSecondSlotChance;
    private final int[][] percents;
    private final int defenseMaxPercent;
    private final double critDamageMultiplier;
    private final boolean feedbackEnabled;

    private CraftTables(
            int[] thresholds,
            double[] weightLevel1,
            double[] weightLevel5,
            int[] slots,
            double rareSecondSlotChance,
            int[][] percents,
            int defenseMaxPercent,
            double critDamageMultiplier,
            boolean feedbackEnabled) {
        this.thresholds = thresholds.clone();
        this.weightLevel1 = weightLevel1.clone();
        this.weightLevel5 = weightLevel5.clone();
        this.slots = slots.clone();
        this.rareSecondSlotChance = rareSecondSlotChance;
        this.percents = new int[percents.length][];
        for (int i = 0; i < percents.length; i++) {
            this.percents[i] = percents[i].clone();
        }
        this.defenseMaxPercent = defenseMaxPercent;
        this.critDamageMultiplier = critDamageMultiplier;
        this.feedbackEnabled = feedbackEnabled;
    }

    static CraftTables defaults() {
        int[] slots = new int[Rarity.values().length];
        slots[Rarity.COMMON.ordinal()] = 1;
        slots[Rarity.UNCOMMON.ordinal()] = 1;
        slots[Rarity.RARE.ordinal()] = 1;
        slots[Rarity.EPIC.ordinal()] = 2;
        slots[Rarity.LEGENDARY.ordinal()] = 2;
        int[][] percents = new int[AffixKind.values().length][];
        percents[AffixKind.ATTACK.ordinal()] = new int[] {2, 3, 4, 6, 8};
        percents[AffixKind.MINING.ordinal()] = new int[] {5, 8, 12, 16, 20};
        percents[AffixKind.DURABILITY.ordinal()] = new int[] {5, 10, 15, 20, 25};
        percents[AffixKind.MOVE.ordinal()] = new int[] {2, 4, 6, 8, 10};
        percents[AffixKind.FALL.ordinal()] = new int[] {5, 10, 15, 20, 25};
        percents[AffixKind.LUCK.ordinal()] = new int[] {2, 3, 5, 7, 10};
        percents[AffixKind.HEALTH.ordinal()] = new int[] {2, 4, 6, 8, 12};
        percents[AffixKind.DEFENSE.ordinal()] = new int[] {1, 2, 3, 4, 6};
        percents[AffixKind.KNOCKBACK.ordinal()] = new int[] {5, 8, 12, 16, 20};
        percents[AffixKind.HASTE.ordinal()] = new int[] {3, 5, 8, 11, 15};
        percents[AffixKind.CRIT.ordinal()] = new int[] {3, 5, 8, 11, 15};
        percents[AffixKind.REACH.ordinal()] = new int[] {4, 6, 10, 14, 20};
        return new CraftTables(
                new int[] {0, 20, 60, 150, 300},
                new double[] {60, 25, 10, 4, 1},
                new double[] {40, 30, 18, 9, 6},
                slots,
                0.5,
                percents,
                DEFAULT_DEFENSE_MAX_PERCENT,
                DEFAULT_CRIT_DAMAGE_MULTIPLIER,
                DEFAULT_FEEDBACK_ENABLED);
    }

    static CraftTables parse(
            List<Integer> thresholds,
            List<Double> level1,
            List<Double> level5,
            int commonSlots,
            int uncommonSlots,
            int rareSlots,
            int epicSlots,
            int legendarySlots,
            double rareSecondChance,
            Map<AffixKind, List<Integer>> percents) {
        return parse(
                thresholds,
                level1,
                level5,
                commonSlots,
                uncommonSlots,
                rareSlots,
                epicSlots,
                legendarySlots,
                rareSecondChance,
                percents,
                DEFAULT_DEFENSE_MAX_PERCENT,
                DEFAULT_CRIT_DAMAGE_MULTIPLIER,
                DEFAULT_FEEDBACK_ENABLED);
    }

    static CraftTables parse(
            List<Integer> thresholds,
            List<Double> level1,
            List<Double> level5,
            int commonSlots,
            int uncommonSlots,
            int rareSlots,
            int epicSlots,
            int legendarySlots,
            double rareSecondChance,
            Map<AffixKind, List<Integer>> percents,
            int defenseMaxPercent,
            double critDamageMultiplier,
            boolean feedbackEnabled) {
        CraftTables base = defaults();
        int[] thresholdArray = validThresholds(thresholds) ? toIntArray(thresholds) : base.thresholds.clone();
        double[] weights1 = validWeights(level1) ? toDoubleArray(level1) : base.weightLevel1.clone();
        double[] weights5 = validWeights(level5) ? toDoubleArray(level5) : base.weightLevel5.clone();
        int[] slots = base.slots.clone();
        slots[Rarity.COMMON.ordinal()] = slotOrDefault(commonSlots, slots[Rarity.COMMON.ordinal()]);
        slots[Rarity.UNCOMMON.ordinal()] = slotOrDefault(uncommonSlots, slots[Rarity.UNCOMMON.ordinal()]);
        slots[Rarity.RARE.ordinal()] = slotOrDefault(rareSlots, slots[Rarity.RARE.ordinal()]);
        slots[Rarity.EPIC.ordinal()] = slotOrDefault(epicSlots, slots[Rarity.EPIC.ordinal()]);
        slots[Rarity.LEGENDARY.ordinal()] = slotOrDefault(legendarySlots, slots[Rarity.LEGENDARY.ordinal()]);
        double chance = rareSecondChance >= 0.0 && rareSecondChance <= 1.0 ? rareSecondChance : base.rareSecondSlotChance;
        int[][] percentTable = new int[AffixKind.values().length][];
        for (AffixKind kind : AffixKind.values()) {
            List<Integer> row = percents == null ? null : percents.get(kind);
            percentTable[kind.ordinal()] =
                    validPercents(row) ? toIntArray(row) : base.percents[kind.ordinal()].clone();
        }
        int clampedDefenseMax = Math.max(0, Math.min(MAX_DEFENSE_CAP, defenseMaxPercent));
        double validCritMultiplier =
                Double.isFinite(critDamageMultiplier) && critDamageMultiplier >= 1.0
                        ? critDamageMultiplier
                        : base.critDamageMultiplier;
        return new CraftTables(
                thresholdArray,
                weights1,
                weights5,
                slots,
                chance,
                percentTable,
                clampedDefenseMax,
                validCritMultiplier,
                feedbackEnabled);
    }

    int[] thresholds() {
        return thresholds.clone();
    }

    int slots(Rarity rarity) {
        return slots[rarity.ordinal()];
    }

    double rareSecondSlotChance() {
        return rareSecondSlotChance;
    }

    int percent(AffixKind kind, Rarity rarity) {
        return percents[kind.ordinal()][rarity.ordinal()];
    }

    int defenseMaxPercent() {
        return defenseMaxPercent;
    }

    double critDamageMultiplier() {
        return critDamageMultiplier;
    }

    boolean feedbackEnabled() {
        return feedbackEnabled;
    }

    /** Level 1 and level 5 are the endpoints. Levels in between are linear in the level number. */
    double[] weightsFor(int level) {
        int clamped = Math.max(1, Math.min(5, level));
        double t = (clamped - 1) / 4.0;
        double[] weights = new double[weightLevel1.length];
        for (int i = 0; i < weights.length; i++) {
            weights[i] = weightLevel1[i] + (weightLevel5[i] - weightLevel1[i]) * t;
        }
        return weights;
    }

    private static boolean validThresholds(List<Integer> values) {
        if (values == null || values.size() != 5) {
            return false;
        }
        int previous = Integer.MIN_VALUE;
        for (Integer value : values) {
            if (value == null || value < 0 || value < previous) {
                return false;
            }
            previous = value;
        }
        return true;
    }

    private static boolean validWeights(List<Double> values) {
        if (values == null || values.size() != 5) {
            return false;
        }
        double sum = 0.0;
        for (Double value : values) {
            if (value == null || value < 0.0 || value.isNaN()) {
                return false;
            }
            sum += value;
        }
        return sum > 0.0;
    }

    private static boolean validPercents(List<Integer> values) {
        if (values == null || values.size() != 5) {
            return false;
        }
        for (Integer value : values) {
            if (value == null || value < 0) {
                return false;
            }
        }
        return true;
    }

    private static int slotOrDefault(int value, int fallback) {
        return value >= 1 ? value : fallback;
    }

    private static int[] toIntArray(List<Integer> values) {
        int[] out = new int[values.size()];
        for (int i = 0; i < values.size(); i++) {
            out[i] = values.get(i);
        }
        return out;
    }

    private static double[] toDoubleArray(List<Double> values) {
        double[] out = new double[values.size()];
        for (int i = 0; i < values.size(); i++) {
            out[i] = values.get(i);
        }
        return out;
    }

    @Override
    public String toString() {
        return "CraftTables{thresholds=" + Arrays.toString(thresholds) + "}";
    }
}

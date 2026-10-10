package dev.fugu.enchant;

/** Silk Touch Bridge helpers: chest-loot proc chance scales with soft level. */
public final class SilkMining {
    private SilkMining() {}

    /**
     * Chance to run overworld chest ticket lottery. Linear: Lv100 → 0.01% ({@code 0.0001}), Lv2048
     * → 0.2048%.
     */
    public static double chestProcChance(int soft) {
        if (soft <= 0) {
            return 0.0;
        }
        return soft * 0.000001;
    }

    /** Same as {@link #chestProcChance(int)} in percent units (Lv100 → 0.01, Lv2048 → 0.2048). */
    public static double chestProcChancePercent(int soft) {
        return chestProcChance(soft) * 100.0;
    }
}

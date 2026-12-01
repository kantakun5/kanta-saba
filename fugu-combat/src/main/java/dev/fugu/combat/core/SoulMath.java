package dev.fugu.combat.core;

/** Pure soul cap/gain/spend math. */
public final class SoulMath {
    private SoulMath() {}

    public static int cap(int baseCap, int soulCapPercent) {
        int base = Math.max(1, baseCap);
        int bonus = Math.max(0, soulCapPercent);
        long cap = (long) Math.round(base * (1.0 + bonus / 100.0));
        return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, cap));
    }

    public static int gain(int current, int amount, int cap) {
        int clampedCap = Math.max(0, cap);
        if (amount <= 0) {
            return Math.max(0, Math.min(current, clampedCap));
        }
        long sum = Math.max(0L, (long) current) + (long) amount;
        return (int) Math.min((long) clampedCap, sum);
    }

    /** @return remaining souls, or -1 when there are not enough souls. */
    public static int spend(int current, int cost) {
        if (cost <= 0) {
            return Math.max(0, current);
        }
        if (current < cost) {
            return -1;
        }
        return current - cost;
    }

    public static int effectiveCost(int baseCost, int soulCostPercent) {
        int base = Math.max(0, baseCost);
        int reduction = Math.max(0, Math.min(80, soulCostPercent));
        long cost = (long) Math.ceil(base * (1.0 - reduction / 100.0));
        return (int) Math.max(0, cost);
    }
}

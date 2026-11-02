package dev.fugu.combat.core;

/** Pure cooldown math. Global CDR is capped in the caller/config. */
public final class CooldownMath {
    private CooldownMath() {}

    public static long effectiveMillis(long baseMillis, int cooldownPercent, int capPercent) {
        long base = Math.max(0L, baseMillis);
        int reduction = Math.max(0, Math.min(capPercent, cooldownPercent));
        long next = (long) Math.ceil(base * (1.0 - reduction / 100.0));
        return Math.max(0L, next);
    }

    public static long remainingMillis(long expiryMillis, long nowMillis) {
        return Math.max(0L, expiryMillis - nowMillis);
    }

    public static boolean ready(long expiryMillis, long nowMillis) {
        return expiryMillis <= nowMillis;
    }
}

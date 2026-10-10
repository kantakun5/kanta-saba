package dev.fugu.enchant;

import org.bukkit.entity.FishHook;

/** Applies Bridge lure timings to a hook; vanilla lure enchant reduction is disabled. */
public final class LureFishHook {
    private LureFishHook() {}

    public static void apply(FishHook hook, EnchantBridgeConfig config, int soft, int softCap) {
        if (hook == null || config == null || soft <= 0) {
            return;
        }
        LureScaling.Timings t = LureScaling.timings(config, soft);
        hook.setApplyLure(false);

        if (t.instant()) {
            hook.setMinWaitTime(0);
            hook.setMaxWaitTime(0);
            hook.setWaitTime(0);
            hook.setMinLureTime(1);
            hook.setMaxLureTime(1);
            hook.setLureTime(1, 1);
            if (hook.getWaitTime() <= 0) {
                hook.setTimeUntilBite(1);
            }
            return;
        }

        int minWait = Math.max(1, t.minWait());
        int maxWait = Math.max(minWait, Math.max(1, t.maxWait()));
        hook.setMinWaitTime(minWait);
        hook.setMaxWaitTime(maxWait);
        hook.setWaitTime(minWait, maxWait);

        int biteMin = t.minBite() <= 0 ? 1 : Math.max(1, t.minBite());
        int biteMax = t.maxBite() <= 0 ? 1 : Math.max(biteMin, Math.max(1, t.maxBite()));
        hook.setMinLureTime(biteMin);
        hook.setMaxLureTime(biteMax);
        hook.setLureTime(biteMin, biteMax);
    }
}

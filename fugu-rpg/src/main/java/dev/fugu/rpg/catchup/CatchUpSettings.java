package dev.fugu.rpg.catchup;

import org.bukkit.configuration.Configuration;

/** Config for the catch-up bonus. Missing keys use the locked defaults. */
public final class CatchUpSettings {
    public static final long DEFAULT_XP_PER_DAY = 500L;
    public static final int DEFAULT_GRACE_DAYS = 3;
    public static final long DEFAULT_AFK_SECONDS = 60L;
    public static final double DEFAULT_MOVE_BLOCKS = 0.25d;

    private final boolean enabled;
    private final int maxBonusPercent;
    private final long xpPerServerDay;
    private final int graceDays;
    private final long afkSeconds;
    private final double moveBlocks;
    private final boolean mobDamageReduction;

    public CatchUpSettings(
            boolean enabled,
            int maxBonusPercent,
            long xpPerServerDay,
            int graceDays,
            long afkSeconds,
            double moveBlocks,
            boolean mobDamageReduction) {
        this.enabled = enabled;
        this.maxBonusPercent = clampPercent(maxBonusPercent);
        this.xpPerServerDay = Math.max(0L, xpPerServerDay);
        this.graceDays = Math.max(0, graceDays);
        this.afkSeconds = afkSeconds < 0 ? DEFAULT_AFK_SECONDS : afkSeconds;
        this.moveBlocks =
                Double.isNaN(moveBlocks) || moveBlocks < 0d ? DEFAULT_MOVE_BLOCKS : moveBlocks;
        this.mobDamageReduction = mobDamageReduction;
    }

    public static CatchUpSettings defaults() {
        return new CatchUpSettings(
                true,
                CatchUpMath.HARD_CAP_PERCENT,
                DEFAULT_XP_PER_DAY,
                DEFAULT_GRACE_DAYS,
                DEFAULT_AFK_SECONDS,
                DEFAULT_MOVE_BLOCKS,
                true);
    }

    public static CatchUpSettings from(Configuration config) {
        return new CatchUpSettings(
                config.getBoolean("catch-up.enabled", true),
                config.getInt("catch-up.max-bonus-percent", CatchUpMath.HARD_CAP_PERCENT),
                config.getLong("catch-up.xp-per-server-day", DEFAULT_XP_PER_DAY),
                config.getInt("catch-up.grace-days", DEFAULT_GRACE_DAYS),
                config.getLong("catch-up.afk-seconds", DEFAULT_AFK_SECONDS),
                config.getDouble("catch-up.move-blocks", DEFAULT_MOVE_BLOCKS),
                config.getBoolean("catch-up.mob-damage-reduction", true));
    }

    public static int clampPercent(int percent) {
        return Math.max(0, Math.min(CatchUpMath.HARD_CAP_PERCENT, percent));
    }

    public boolean enabled() {
        return enabled;
    }

    public int maxBonusPercent() {
        return maxBonusPercent;
    }

    public long xpPerServerDay() {
        return xpPerServerDay;
    }

    public int graceDays() {
        return graceDays;
    }

    /** {@code 0} turns the idle gate off. */
    public long afkSeconds() {
        return afkSeconds;
    }

    public double moveBlocks() {
        return moveBlocks;
    }

    /** While a catch-up bonus is active, mob hits lose half of that XP bonus (max 12.5%). */
    public boolean mobDamageReduction() {
        return mobDamageReduction;
    }
}

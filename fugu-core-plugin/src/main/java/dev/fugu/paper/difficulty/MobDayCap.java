package dev.fugu.paper.difficulty;

import java.util.Locale;
import org.bukkit.configuration.ConfigurationSection;

/**
 * HP/attack and drop/XP multipliers shown by {@code /difficulty status} (B-089).
 *
 * <p>Same curve as LevelledMobs: day 1 is 1.0x, then {@code +hp%/day} and {@code +drop%/day},
 * both stopped on {@code capDay}. Catch-up XP still uses the uncapped operating day.
 */
public record MobDayCap(int capDay, int hpPercentPerDay, int dropPercentPerDay) {
    public static final int DEFAULT_CAP_DAY = 26;
    public static final int DEFAULT_HP_PERCENT_PER_DAY = 8;
    public static final int DEFAULT_DROP_PERCENT_PER_DAY = 4;

    public MobDayCap {
        if (capDay < 1) {
            throw new IllegalArgumentException("capDay");
        }
        if (hpPercentPerDay < 0 || dropPercentPerDay < 0) {
            throw new IllegalArgumentException("percent");
        }
    }

    public static MobDayCap defaults() {
        return new MobDayCap(
                DEFAULT_CAP_DAY, DEFAULT_HP_PERCENT_PER_DAY, DEFAULT_DROP_PERCENT_PER_DAY);
    }

    public static MobDayCap of(int capDay, int hpPercentPerDay, int dropPercentPerDay) {
        return new MobDayCap(
                Math.max(1, capDay), Math.max(0, hpPercentPerDay), Math.max(0, dropPercentPerDay));
    }

    public static MobDayCap fromConfig(ConfigurationSection config) {
        if (config == null) {
            return defaults();
        }
        return of(
                config.getInt("server-day-cap", DEFAULT_CAP_DAY),
                config.getInt("server-day-hp-percent-per-day", DEFAULT_HP_PERCENT_PER_DAY),
                config.getInt("server-day-drop-percent-per-day", DEFAULT_DROP_PERCENT_PER_DAY));
    }

    public int effectiveDay(int day) {
        return Math.min(Math.max(1, day), capDay);
    }

    public boolean atCap(int day) {
        return Math.max(1, day) >= capDay;
    }

    public double hpMultiplier(int day) {
        return multiplier(effectiveDay(day), hpPercentPerDay);
    }

    public double dropMultiplier(int day) {
        return multiplier(effectiveDay(day), dropPercentPerDay);
    }

    /** Phrase used at the cap, e.g. {@code 上限 3.0倍}. */
    public String capLabel() {
        return "上限 " + formatMult(hpMultiplier(capDay)) + "倍";
    }

    public String statusLine(int day) {
        int shown = Math.max(1, day);
        String hp;
        String drop = "x" + formatMult(dropMultiplier(shown));
        if (atCap(shown)) {
            hp = capLabel();
        } else {
            hp = "x" + formatMult(hpMultiplier(shown)) + "（+" + hpPercentPerDay + "%/日）";
            drop = drop + "（+" + dropPercentPerDay + "%/日）";
        }
        return "稼働日 Day " + shown + " ｜ 体力・攻撃 " + hp + " ｜ ドロップ・経験値 " + drop;
    }

    private static double multiplier(int effectiveDay, int percentPerDay) {
        return (100.0 + (double) (effectiveDay - 1) * percentPerDay) / 100.0;
    }

    static String formatMult(double value) {
        String two = String.format(Locale.ROOT, "%.2f", value);
        if (two.endsWith("0")) {
            return two.substring(0, two.length() - 1);
        }
        return two;
    }
}

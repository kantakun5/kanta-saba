package dev.fugu.rpg.catchup;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Player-facing catch-up lines. Wording is {@code docs/design/CATCH-UP-COPY.md}. */
public final class CatchUpTexts {
    public static final String OFF = "追いつき補正はオフ";
    public static final String EARLY = "追いつき補正なし (サーバー序盤)";
    public static final String AFK = "放置しているあいだは増えない";

    private CatchUpTexts() {}

    public static String formatPercent(double fraction) {
        if (fraction <= 0d) {
            return "0";
        }
        double pct = fraction * 100.0d;
        double rounded = Math.round(pct * 10.0d) / 10.0d;
        if (rounded <= 0d) {
            return "0";
        }
        if (Math.abs(rounded - Math.rint(rounded)) < 1e-6d) {
            return Long.toString(Math.round(rounded));
        }
        return String.format(Locale.ROOT, "%.1f", rounded);
    }

    public static String status(boolean enabled, long progress, long expected, double fraction) {
        if (!enabled) {
            return OFF;
        }
        if (expected <= 0L) {
            return EARLY;
        }
        String pct = formatPercent(fraction);
        if (fraction <= 0d || "0".equals(pct)) {
            return "追いつき補正なし (進捗 " + progress + " / 目安 " + expected + ")";
        }
        return "追いつき +" + pct + "% (進捗 " + progress + " / 目安 " + expected + ")";
    }

    public static String join(double fraction) {
        return "後から来た分、経験値とドロップが少し増える (今 +" + formatPercent(fraction) + "%)";
    }

    public static String mobDamage(double xpFraction) {
        return "モブから受けるダメージ -" + formatPercent(CatchUpMath.mobDamageReduction(xpFraction)) + "%";
    }

    public static boolean showMobDamage(boolean enabled, double fraction, boolean mobDamageReduction) {
        if (!enabled || !mobDamageReduction || !(fraction > 0d)) {
            return false;
        }
        return !"0".equals(formatPercent(CatchUpMath.mobDamageReduction(fraction)));
    }

    public static List<String> lines(
            boolean enabled,
            long progress,
            long expected,
            double fraction,
            boolean active,
            boolean mobDamageReduction) {
        List<String> out = new ArrayList<>(3);
        out.add(status(enabled, progress, expected, fraction));
        if (showMobDamage(enabled, fraction, mobDamageReduction)) {
            out.add(mobDamage(fraction));
        }
        if (showAfk(enabled, expected, fraction, active)) {
            out.add(AFK);
        }
        return out;
    }

    public static boolean showJoin(double fraction) {
        return fraction > 0d && !"0".equals(formatPercent(fraction));
    }

    private static boolean showAfk(boolean enabled, long expected, double fraction, boolean active) {
        return enabled
                && expected > 0L
                && fraction > 0d
                && !active
                && !"0".equals(formatPercent(fraction));
    }
}

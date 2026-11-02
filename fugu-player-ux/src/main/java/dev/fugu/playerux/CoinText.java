package dev.fugu.playerux;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;
import org.bukkit.plugin.java.JavaPlugin;

/** Coin amounts for player-facing messages. */
final class CoinText {
    private CoinText() {}

    static String format(JavaPlugin plugin, long minor) {
        return format(minor, plugin.getConfig().getInt("currency-scale", 2));
    }

    static String format(long minor, int scale) {
        int safeScale = Math.max(0, scale);
        NumberFormat format = NumberFormat.getNumberInstance(Locale.ROOT);
        format.setGroupingUsed(true);
        format.setMinimumFractionDigits(0);
        format.setMaximumFractionDigits(safeScale);
        return format.format(BigDecimal.valueOf(minor, safeScale));
    }
}

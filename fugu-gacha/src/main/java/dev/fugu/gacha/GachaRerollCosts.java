package dev.fugu.gacha;

import java.util.Locale;
import org.bukkit.configuration.file.FileConfiguration;

/**
 * Reroll prices: Dirt baselines × rarity multiplier. FULL = item + enchant + level.
 *
 * <p>Dirt baselines are coin amounts converted to minor (scale 2): item 1500 / enchant 1000 /
 * level 1000 coin → 150000 / 100000 / 100000 minor.
 */
public final class GachaRerollCosts {
    public static final long DEFAULT_DIRT_ITEM = 150_000L;
    public static final long DEFAULT_DIRT_ENCHANT = 100_000L;
    public static final long DEFAULT_DIRT_LEVEL = 100_000L;

    private final long dirtItem;
    private final long dirtEnchant;
    private final long dirtLevel;
    private final int currencyScale;

    public GachaRerollCosts(long dirtItem, long dirtEnchant, long dirtLevel) {
        this(dirtItem, dirtEnchant, dirtLevel, 2);
    }

    public GachaRerollCosts(long dirtItem, long dirtEnchant, long dirtLevel, int currencyScale) {
        this.dirtItem = Math.max(0L, dirtItem);
        this.dirtEnchant = Math.max(0L, dirtEnchant);
        this.dirtLevel = Math.max(0L, dirtLevel);
        this.currencyScale = Math.max(0, Math.min(6, currencyScale));
    }

    public static GachaRerollCosts fromConfig(FileConfiguration config) {
        return new GachaRerollCosts(
                config.getLong("reroll-cost-dirt-item-minor", DEFAULT_DIRT_ITEM),
                config.getLong("reroll-cost-dirt-enchant-minor", DEFAULT_DIRT_ENCHANT),
                config.getLong("reroll-cost-dirt-level-minor", DEFAULT_DIRT_LEVEL),
                config.getInt("currency-scale", 2));
    }

    public long cost(GachaTicketItems.Rarity rarity, GachaRerollMode mode) {
        double mult = multiplier(rarity);
        return switch (mode) {
            case ITEM -> scale(dirtItem, mult);
            case ENCHANT -> scale(dirtEnchant, mult);
            case LEVEL -> scale(dirtLevel, mult);
            case FULL -> scale(dirtItem, mult) + scale(dirtEnchant, mult) + scale(dirtLevel, mult);
        };
    }

    /** Dirt=1 → Morimori climbs with rarity (ticket value curve). */
    public static double multiplier(GachaTicketItems.Rarity rarity) {
        if (rarity == null) {
            return 1.0;
        }
        return switch (rarity) {
            case DIRT -> 1.0;
            case POTETO -> 1.5;
            case COMMON -> 2.0;
            case UNCOMMON -> 3.0;
            case RARE -> 5.0;
            case EPIC -> 8.0;
            case ULTIMATE -> 12.0;
            case LEGENDARY -> 18.0;
            case GODLIKE -> 25.0;
            case MORIMORI -> 40.0;
            case GOKUJO -> 0.0; // real-prize ticket — no enchant reroll
        };
    }

    public String formatCoin(long minor) {
        double divisor = Math.pow(10.0, currencyScale);
        return String.format(Locale.ROOT, "%." + currencyScale + "f coin", minor / divisor);
    }

    private static long scale(long base, double mult) {
        return Math.max(0L, Math.round(base * mult));
    }
}

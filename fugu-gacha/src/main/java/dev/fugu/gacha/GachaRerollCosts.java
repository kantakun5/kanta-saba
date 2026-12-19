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
        // B-279 D-3 (EC398): reject negatives / int-overflowing baselines instead of clamping.
        // Callers cast cost() to int, so even the worst rarity FULL sum must fit an int.
        if (dirtItem < 0L || dirtEnchant < 0L || dirtLevel < 0L) {
            throw new IllegalArgumentException(
                    "reroll dirt baselines must be >= 0: item=" + dirtItem
                            + " enchant=" + dirtEnchant + " level=" + dirtLevel);
        }
        if (dirtItem > Integer.MAX_VALUE || dirtEnchant > Integer.MAX_VALUE
                || dirtLevel > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "reroll dirt baselines must fit int range: item=" + dirtItem
                            + " enchant=" + dirtEnchant + " level=" + dirtLevel);
        }
        double maxMultiplier =
                java.util.Arrays.stream(GachaTicketItems.Rarity.values())
                        .mapToDouble(GachaRerollCosts::multiplier)
                        .max()
                        .orElse(1.0);
        long worstFull =
                Math.multiplyExact(
                        Math.addExact(Math.addExact(dirtItem, dirtEnchant), dirtLevel),
                        (long) maxMultiplier);
        if (worstFull > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    "reroll FULL cost at max multiplier exceeds int range: " + worstFull);
        }
        this.dirtItem = dirtItem;
        this.dirtEnchant = dirtEnchant;
        this.dirtLevel = dirtLevel;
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
        long result =
                switch (mode) {
                    case ITEM -> scale(dirtItem, mult);
                    case ENCHANT -> scale(dirtEnchant, mult);
                    case LEVEL -> scale(dirtLevel, mult);
                    case FULL ->
                            Math.addExact(
                                    Math.addExact(scale(dirtItem, mult), scale(dirtEnchant, mult)),
                                    scale(dirtLevel, mult));
                };
        // B-279 D-3 (EC398): downstream (int) casts must never wrap silently.
        if (result < 0L || result > Integer.MAX_VALUE) {
            throw new ArithmeticException("reroll cost exceeds int range: " + result);
        }
        return result;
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

package dev.fugu.enchant;

import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;

/**
 * Lure (入れ食い): one place for effective level + wait/bite timings. Uses {@link
 * EnchantHands#mainOffMax} (not product) so soft stays within soft-cap and matches per-item lore.
 */
public final class LureScaling {
    private LureScaling() {}

    /** Max of main/off lure, each soft-capped — not main×off. */
    public static int effectiveSoft(Player player, int softCap) {
        return EnchantHands.mainOffMax(player, Enchantment.LURE, softCap);
    }

    public record Timings(int minWait, int maxWait, int minBite, int maxBite, int shortenPercent) {
        public boolean instant() {
            return minWait <= 0 && maxWait <= 0;
        }

        public double minWaitSeconds() {
            return minWait / 20.0;
        }

        public double maxWaitSeconds() {
            return maxWait / 20.0;
        }
    }

    public static Timings timings(EnchantBridgeConfig config, int soft) {
        if (config == null || soft <= 0) {
            return new Timings(100, 600, 20, 80, 0);
        }
        int cap = config.softCapKey("lure");
        return new Timings(
                config.lureMinWaitTicks(soft, cap),
                config.lureMaxWaitTicks(soft, cap),
                config.lureMinBiteTicks(soft, cap),
                config.lureMaxBiteTicks(soft, cap),
                config.lureShortenPercent(soft, cap));
    }

    public static Timings timings(Player player, EnchantBridgeConfig config) {
        if (player == null || config == null) {
            return new Timings(100, 600, 20, 80, 0);
        }
        int cap = config.softCap(Enchantment.LURE);
        return timings(config, effectiveSoft(player, cap));
    }
}

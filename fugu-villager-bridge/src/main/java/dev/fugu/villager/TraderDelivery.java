package dev.fugu.villager;

import java.util.List;

/** A daily delivery order for one fixed trader. */
public record TraderDelivery(
        String key,
        List<TraderRequirement> require,
        long coinsMinor,
        int rep,
        List<TraderDeliveryBonus> bonuses) {

    public TraderDelivery {
        require = List.copyOf(require);
        bonuses = List.copyOf(bonuses);
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("delivery key is required");
        }
        if (require.isEmpty()) {
            throw new IllegalArgumentException("delivery requires at least one item");
        }
        if (coinsMinor < 0 || rep < 0) {
            throw new IllegalArgumentException("delivery rewards must be >= 0");
        }
    }

    /** Highest bonus whose min-tier is at or below {@code tier}; null when none apply. */
    public TraderDeliveryBonus bonusFor(int tier) {
        TraderDeliveryBonus best = null;
        for (TraderDeliveryBonus bonus : bonuses) {
            if (bonus.minTier() <= tier
                    && (best == null || bonus.minTier() > best.minTier())) {
                best = bonus;
            }
        }
        return best;
    }
}

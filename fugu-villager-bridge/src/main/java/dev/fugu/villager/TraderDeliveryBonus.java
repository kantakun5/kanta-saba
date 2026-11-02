package dev.fugu.villager;

/** Tier-scaled delivery reward. The highest eligible bonus applies, not all of them. */
public record TraderDeliveryBonus(
        int minTier, int coinsMultiplierBps, int repBonus, TraderItem item) {
    public TraderDeliveryBonus {
        minTier = Math.max(0, minTier);
        coinsMultiplierBps = coinsMultiplierBps <= 0 ? 10_000 : coinsMultiplierBps;
        repBonus = Math.max(0, repBonus);
    }
}

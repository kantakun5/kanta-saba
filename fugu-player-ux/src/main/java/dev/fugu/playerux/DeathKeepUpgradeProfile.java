package dev.fugu.playerux;

/** Per-player DeathKeep upgrade levels. */
public record DeathKeepUpgradeProfile(int discountLevel, int ttlLevel, int freeSlotsLevel) {
    public static final DeathKeepUpgradeProfile EMPTY = new DeathKeepUpgradeProfile(0, 0, 0);

    public DeathKeepUpgradeProfile {
        discountLevel = Math.max(0, discountLevel);
        ttlLevel = Math.max(0, ttlLevel);
        freeSlotsLevel = Math.max(0, freeSlotsLevel);
    }

    public int level(DeathKeepUpgradeType type) {
        if (type == null) {
            return 0;
        }
        return switch (type) {
            case DISCOUNT -> discountLevel;
            case TTL -> ttlLevel;
            case FREE_SLOTS -> freeSlotsLevel;
        };
    }

    public DeathKeepUpgradeProfile withLevel(DeathKeepUpgradeType type, int level) {
        int clamped = Math.max(0, level);
        return switch (type) {
            case DISCOUNT -> new DeathKeepUpgradeProfile(clamped, ttlLevel, freeSlotsLevel);
            case TTL -> new DeathKeepUpgradeProfile(discountLevel, clamped, freeSlotsLevel);
            case FREE_SLOTS -> new DeathKeepUpgradeProfile(discountLevel, ttlLevel, clamped);
        };
    }

    public boolean isEmpty() {
        return discountLevel <= 0 && ttlLevel <= 0 && freeSlotsLevel <= 0;
    }
}

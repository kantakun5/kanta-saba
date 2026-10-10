package dev.fugu.rpg;

import java.util.UUID;

/** D-060 SP grant curve from lifetime XP thresholds. */
public final class SkillPointService {
    private static final long[] THRESHOLDS = {
        500, 2_000, 5_000, 12_000, 25_000, 50_000, 100_000
    };
    private static final int[] GRANTS = {1, 1, 1, 2, 2, 3, 3};

    private final LifetimeXpStore xpStore;

    public SkillPointService(LifetimeXpStore xpStore) {
        this.xpStore = xpStore;
    }

    public int totalSpEarned(UUID playerId) {
        long xp = xpStore.get(playerId);
        int sp = 0;
        for (int i = 0; i < THRESHOLDS.length; i++) {
            if (xp >= THRESHOLDS[i]) {
                sp += GRANTS[i];
            }
        }
        if (xp > 100_000) {
            sp += (int) ((xp - 100_000) / 50_000) * 2;
        }
        return sp;
    }

    public int availableSp(UUID playerId, int spent) {
        return Math.max(0, totalSpEarned(playerId) - spent);
    }
}

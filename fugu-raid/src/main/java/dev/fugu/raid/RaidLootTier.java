package dev.fugu.raid;

/** Loot tier assigned to a P5 raid room and its treasure chests. */
public enum RaidLootTier {
    NONE(0, 0),
    TIER_1_FACILITY(5, 7),
    TIER_2_ARCHIVE(5, 7),
    TIER_3_VAULT(4, 6),
    TIER_4_ELITE_VAULT(4, 6);

    private final int minRolls;
    private final int maxRolls;

    RaidLootTier(int minRolls, int maxRolls) {
        this.minRolls = minRolls;
        this.maxRolls = maxRolls;
    }

    public int minRolls() {
        return minRolls;
    }

    public int maxRolls() {
        return maxRolls;
    }

    public boolean hasLoot() {
        return this != NONE;
    }
}

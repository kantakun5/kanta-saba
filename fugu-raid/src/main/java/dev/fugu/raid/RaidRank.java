package dev.fugu.raid;

/** Persistent progression rank computed from lifetime raid extractions, boss kills, and coins. */
public enum RaidRank {
    APPRENTICE("見習い探索者", 0, 0, 0L),
    VETERAN("熟練レイダー", 5, 1, 50_000L),
    ABYSS_STRIDER("深層踏破者", 15, 3, 250_000L),
    FORGE_CONQUEROR("炉心の覇者", 30, 10, 1_000_000L);

    private final String displayName;
    private final int minExtractions;
    private final int minBossKills;
    private final long minTotalCoins;

    RaidRank(String displayName, int minExtractions, int minBossKills, long minTotalCoins) {
        this.displayName = displayName;
        this.minExtractions = minExtractions;
        this.minBossKills = minBossKills;
        this.minTotalCoins = minTotalCoins;
    }

    public String displayName() {
        return displayName;
    }

    public static RaidRank evaluate(int extractions, int bossKills, long totalLootCoins) {
        if (extractions >= FORGE_CONQUEROR.minExtractions
                && (bossKills >= FORGE_CONQUEROR.minBossKills
                        || totalLootCoins >= FORGE_CONQUEROR.minTotalCoins)) {
            return FORGE_CONQUEROR;
        }
        if (extractions >= ABYSS_STRIDER.minExtractions
                || bossKills >= ABYSS_STRIDER.minBossKills
                || totalLootCoins >= ABYSS_STRIDER.minTotalCoins) {
            return ABYSS_STRIDER;
        }
        if (extractions >= VETERAN.minExtractions || totalLootCoins >= VETERAN.minTotalCoins) {
            return VETERAN;
        }
        return APPRENTICE;
    }
}

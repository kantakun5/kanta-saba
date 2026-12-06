package dev.fugu.raid;

import org.bukkit.loot.LootTables;

/**
 * B-133 L-3: loot chests keep the vanilla dungeon table. This class exists so
 * the table choice and the per-chest seed can be unit tested; it does not
 * change the loot specification.
 */
public final class RaidLoot {
    public static final LootTables DUNGEON_TABLE = LootTables.SIMPLE_DUNGEON;

    private RaidLoot() {}

    public static long seedFor(long layoutSeed, int cellX, int cellZ, int index) {
        return layoutSeed
                ^ (cellX * 341_873_128_712L)
                ^ (cellZ * 132_897_987_541L)
                ^ (index * 2_654_435_761L);
    }
}

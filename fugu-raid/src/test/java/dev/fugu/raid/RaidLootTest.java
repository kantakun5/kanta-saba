package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/** B-133 C-4 / L-3: chests keep vanilla dungeon loot. */
final class RaidLootTest {
    @Test
    void lootTableIsStillSimpleDungeon() {
        assertEquals("minecraft:chests/simple_dungeon", RaidLoot.DUNGEON_TABLE.getKey().toString());
    }

    @Test
    void seedIsDeterministic() {
        assertEquals(
                RaidLoot.seedFor(12345L, 2, 3, 1),
                RaidLoot.seedFor(12345L, 2, 3, 1));
    }

    @Test
    void seedChangesPerChestAndLayout() {
        long first = RaidLoot.seedFor(12345L, 0, 0, 0);
        long second = RaidLoot.seedFor(12345L, 0, 0, 1);
        long otherCell = RaidLoot.seedFor(12345L, 2, 3, 0);
        long otherLayout = RaidLoot.seedFor(54321L, 0, 0, 0);
        assertNotEquals(first, second);
        assertNotEquals(first, otherCell);
        assertNotEquals(first, otherLayout);
    }
}

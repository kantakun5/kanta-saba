package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class GachaPrizePoolTest {
    @Test
    void excludesCreativeOnlyBlocks() {
        assertFalse(GachaPrizePool.includeItem(Material.BARRIER));
        assertFalse(GachaPrizePool.includeItem(Material.COMMAND_BLOCK));
        assertFalse(GachaPrizePool.includeItem(Material.AIR));
    }

    @Test
    void includesSurvivalItems() {
        assertTrue(GachaPrizePool.includeItem(Material.COAL));
        assertTrue(GachaPrizePool.includeItem(Material.DIAMOND_SWORD));
        assertTrue(GachaPrizePool.includeItem(Material.BREAD));
        assertTrue(GachaPrizePool.includeItem(Material.OAK_LOG));
    }

    @Test
    void excludesSpawnEggs() {
        Material egg = Material.matchMaterial("ZOMBIE_SPAWN_EGG");
        if (egg != null) {
            assertFalse(GachaPrizePool.includeItem(egg));
        }
    }
}

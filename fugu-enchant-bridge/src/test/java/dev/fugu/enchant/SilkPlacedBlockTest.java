package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/** B-131 PC-06: vanilla silk targets only, no ticket roll for player-placed blocks. */
final class SilkPlacedBlockTest {
    @Test
    void vanillaSilkTargetsAreAccepted() {
        assertTrue(SilkMining.isVanillaSilkTarget(Material.STONE, List.of(Material.STONE)));
        assertTrue(
                SilkMining.isVanillaSilkTarget(
                        Material.DIAMOND_ORE,
                        List.of(Material.DIAMOND_ORE, Material.DIAMOND)));
        assertTrue(SilkMining.isVanillaSilkTarget(Material.SPAWNER, List.of(Material.SPAWNER)));
    }

    @Test
    void nonVanillaSilkBlocksAreRefused() {
        // Budding amethyst never drops even with Silk Touch: the old generic path duplicated it.
        assertFalse(SilkMining.isVanillaSilkTarget(Material.BUDDING_AMETHYST, List.of()));
        // Normal (non-silk) drops do not contain the block itself.
        assertFalse(SilkMining.isVanillaSilkTarget(Material.STONE, List.of(Material.COBBLESTONE)));
        assertFalse(SilkMining.isVanillaSilkTarget(Material.AIR, List.of(Material.AIR)));
        assertFalse(SilkMining.isVanillaSilkTarget(null, List.of(Material.STONE)));
        assertFalse(SilkMining.isVanillaSilkTarget(Material.STONE, List.of()));
        assertFalse(SilkMining.isVanillaSilkTarget(Material.STONE, null));
    }

    @Test
    void chestProcChanceIsCappedAtCertainty() {
        assertEquals(0.0, SilkMining.chestProcChance(0), 1e-12);
        assertEquals(0.0001, SilkMining.chestProcChance(100), 1e-12);
        assertEquals(0.2048, SilkMining.chestProcChancePercent(2048), 1e-9);
        assertEquals(1.0, SilkMining.chestProcChance(Integer.MAX_VALUE), 1e-9);
        assertTrue(SilkMining.chestProcChancePercent(Integer.MAX_VALUE) <= 100.0);
    }

    @Test
    void placedBlockKeyIsStable() {
        assertEquals("world:1:-2:3", ToolEnchantListener.blockKey("world", 1, -2, 3));
        assertEquals("world:0:0:0", ToolEnchantListener.blockKey(null, 0, 0, 0));
        assertEquals(
                ToolEnchantListener.blockKey("w", 1, 2, 3),
                ToolEnchantListener.blockKey("w", 1, 2, 3));
        assertTrue(ToolEnchantListener.MAX_TRACKED_PLACED_BLOCKS > 0);
    }
}

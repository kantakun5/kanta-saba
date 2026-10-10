package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class EnchantGiveItemsTest {
    @Test
    void resolvesMaterialNames() {
        assertEquals(Material.DIAMOND_SWORD, EnchantGiveItems.resolveMaterial("diamond_sword"));
        assertEquals(Material.DIAMOND_SWORD, EnchantGiveItems.resolveMaterial("DIAMOND_SWORD"));
        assertNull(EnchantGiveItems.resolveMaterial("barrier"));
        assertNull(EnchantGiveItems.resolveMaterial("air"));
    }

    @Test
    void excludesCreativeOnlyItems() {
        assertFalse(EnchantGiveItems.allowedMaterial(Material.BARRIER));
        assertFalse(EnchantGiveItems.allowedMaterial(Material.COMMAND_BLOCK));
        assertTrue(EnchantGiveItems.allowedMaterial(Material.DIAMOND_SWORD));
    }
}

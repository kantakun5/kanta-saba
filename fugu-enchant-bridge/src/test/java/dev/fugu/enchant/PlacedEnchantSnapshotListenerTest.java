package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

final class PlacedEnchantSnapshotListenerTest {
    @Test
    void fallingMaterialsCoverSandGravelAndPowder() {
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.SAND));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.RED_SAND));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.GRAVEL));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.WHITE_CONCRETE_POWDER));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.SUSPICIOUS_SAND));
        assertFalse(PlacedEnchantSnapshotListener.isFallingMaterial(Material.DIRT));
        assertFalse(PlacedEnchantSnapshotListener.isFallingMaterial(null));
    }

    @Test
    void coralIncludesDeadVariants() {
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.TUBE_CORAL));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.TUBE_CORAL_BLOCK));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.TUBE_CORAL_FAN));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.DEAD_TUBE_CORAL));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.DEAD_TUBE_CORAL_BLOCK));
        assertFalse(PlacedEnchantSnapshotListener.isCoral(Material.SAND));
        assertFalse(PlacedEnchantSnapshotListener.isCoral(null));
    }
}

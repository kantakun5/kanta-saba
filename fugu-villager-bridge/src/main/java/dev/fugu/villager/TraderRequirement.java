package dev.fugu.villager;

import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** One item stack required by a daily delivery. */
public record TraderRequirement(Material material, int amount) {
    public TraderRequirement {
        if (material == null || material == Material.AIR) {
            throw new IllegalArgumentException("material is required");
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be > 0");
        }
    }

    public ItemStack stack() {
        return ItemStack.of(material, amount);
    }
}

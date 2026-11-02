package dev.fugu.villager;

import org.bukkit.Material;

/** One plain item a fixed trader buys back. {@code priceMinor} is an optional base unit price. */
public record TraderBuyback(Material material, Long priceMinor) {
    public TraderBuyback {
        if (material == null || material == Material.AIR) {
            throw new IllegalArgumentException("material is required");
        }
    }

    public TraderBuyback(Material material) {
        this(material, null);
    }
}

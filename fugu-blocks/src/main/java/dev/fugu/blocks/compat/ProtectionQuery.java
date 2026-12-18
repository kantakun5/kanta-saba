package dev.fugu.blocks.compat;

/**
 * Pure (Bukkit-free) protection question handed to optional protection adapters
 * (SignShop/WG-style plugins, dedicated world rules). Coordinates are block coordinates.
 */
public record ProtectionQuery(String worldName, int x, int y, int z) {
    public ProtectionQuery {
        if (worldName == null || worldName.isBlank()) {
            throw new IllegalArgumentException("worldName must be non-blank");
        }
    }
}

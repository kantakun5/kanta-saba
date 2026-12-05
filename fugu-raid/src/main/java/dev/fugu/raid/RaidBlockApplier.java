package dev.fugu.raid;

import java.util.List;
import org.bukkit.Material;

/** Target abstraction for applying synthesized blocks and chests. */
public interface RaidBlockApplier {
    /**
     * Validates and caches every unique BlockData specification before any block is written to the
     * world (P0-04 / P1-02 fail-closed preflight).
     */
    default void preflightBlockData(List<RaidBlockEdit> edits) {}

    boolean applyBlock(int x, int y, int z, Material material);

    default boolean applyBlock(int x, int y, int z, Material material, String blockDataSpec) {
        return applyBlock(x, y, z, material);
    }

    boolean applyChest(RaidChestSpec chest);

    default boolean applyChest(
            RaidChestSpec spec, boolean customTreasure, double rollsMultiplier) {
        return applyChest(spec);
    }
}

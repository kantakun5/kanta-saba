package dev.fugu.raid;

import java.util.Objects;

/** Pure-data loot chest placement specification. */
public record RaidChestSpec(
        int x, int y, int z, long lootSeed, RaidCell cell, int index, RaidLootTier lootTier) {
    public RaidChestSpec {
        Objects.requireNonNull(cell, "cell");
        Objects.requireNonNull(lootTier, "lootTier");
    }

    /** Legacy 6-argument constructor defaulting {@code lootTier} to {@link RaidLootTier#NONE}. */
    public RaidChestSpec(int x, int y, int z, long lootSeed, RaidCell cell, int index) {
        this(x, y, z, lootSeed, cell, index, RaidLootTier.NONE);
    }
}

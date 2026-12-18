package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.CustomBlockContract;
import java.util.Objects;

/**
 * One world cell coordinate (B-233b design 2.4). Chunk/section derivations always use
 * {@code Math.floorDiv}/{@code Math.floorMod} so negative coordinates (including negative Y
 * sections) are exact, never truncation toward zero.
 */
public record WorldCell(String worldUuid, int x, int y, int z) {

    public WorldCell {
        if (!CustomBlockContract.isValidCanonicalUuid(worldUuid)) {
            throw new IllegalArgumentException("worldUuid must be canonical lowercase UUID: " + worldUuid);
        }
        if (y < -64 || y > 319) {
            throw new IllegalArgumentException("y must be in -64..319: " + y);
        }
    }

    public static WorldCell of(String worldUuid, int x, int y, int z) {
        return new WorldCell(worldUuid, x, y, z);
    }

    public int chunkX() {
        return Math.floorDiv(x, 16);
    }

    public int chunkZ() {
        return Math.floorDiv(z, 16);
    }

    public int sectionY() {
        return Math.floorDiv(y, 16);
    }

    public int localX() {
        return Math.floorMod(x, 16);
    }

    public int localY() {
        return Math.floorMod(y, 16);
    }

    public int localZ() {
        return Math.floorMod(z, 16);
    }

    /** Stable dictionary-order resource key for fences/cell reservations. */
    public String resourceKey() {
        return "cell:" + worldUuid + ":" + x + ":" + y + ":" + z;
    }

    public String coordKey() {
        return worldUuid + ":" + x + ":" + y + ":" + z;
    }

    @Override
    public String toString() {
        return coordKey();
    }

    public static void requireNonNull(WorldCell cell, String field) {
        Objects.requireNonNull(cell, field);
    }
}

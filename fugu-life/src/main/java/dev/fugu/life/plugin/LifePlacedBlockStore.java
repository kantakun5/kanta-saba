package dev.fugu.life.plugin;

import java.util.Arrays;
import java.util.Objects;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Player-placed block markers for chunk PDC (B-245b Slice 1 anti-farm):
 * a survival-placed rewardable block is recorded in its chunk so a later
 * survival break of that same block consumes the marker and earns nothing.
 * Coordinates are packed chunk-locally (see {@link #pack}); markers persist
 * with the chunk. At most {@link #MAX_PER_CHUNK} markers are kept per chunk
 * — once the cap is reached, further placements are simply not recorded
 * (their later breaks may then be rewarded; the cap bounds PDC growth).
 */
public final class LifePlacedBlockStore {

    /** Marker key suffix stored on the chunk PDC. */
    static final String KEY_NAME = "placed_mining_blocks";

    /** Per-chunk marker cap; placements beyond it are not recorded. */
    static final int MAX_PER_CHUNK = 8192;

    /** Y offset so typical world heights (y >= -2048) pack into unsigned bits. */
    private static final int Y_OFFSET = 2048;

    private final NamespacedKey key;

    public LifePlacedBlockStore(JavaPlugin plugin) {
        this.key = new NamespacedKey(Objects.requireNonNull(plugin, "plugin"), KEY_NAME);
    }

    /** Records {@code block} as player-placed (no-op when already marked or cap reached). */
    public void mark(Block block) {
        if (block == null) {
            return;
        }
        Chunk chunk = block.getChunk();
        if (chunk == null) {
            return;
        }
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long packed = pack(block.getX(), block.getY(), block.getZ());
        long[] existing = pdc.get(key, PersistentDataType.LONG_ARRAY);
        long[] next = withAdded(existing, packed);
        if (next != existing) {
            pdc.set(key, PersistentDataType.LONG_ARRAY, next);
        }
    }

    /**
     * Removes the placed marker for {@code block} when present.
     *
     * @return {@code true} when a marker existed (the break must not be rewarded)
     */
    public boolean consumeIfPlaced(Block block) {
        if (block == null) {
            return false;
        }
        Chunk chunk = block.getChunk();
        if (chunk == null) {
            return false;
        }
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        long[] existing = pdc.get(key, PersistentDataType.LONG_ARRAY);
        if (existing == null || existing.length == 0) {
            return false;
        }
        long packed = pack(block.getX(), block.getY(), block.getZ());
        if (!containsPacked(existing, packed)) {
            return false;
        }
        long[] next = withRemoved(existing, packed);
        if (next.length == 0) {
            pdc.remove(key);
        } else {
            pdc.set(key, PersistentDataType.LONG_ARRAY, next);
        }
        return true;
    }

    /**
     * Packs chunk-local coordinates into one long: 4 bits local x, 4 bits
     * local z, remaining high bits the y value offset by {@link #Y_OFFSET}.
     * Distinct (localX, y, localZ) triples within the supported y range
     * never collide. Absolute x/z are first reduced to their low 4 bits
     * (chunk-local position), which is exactly the uniqueness scope here.
     */
    static long pack(int blockX, int blockY, int blockZ) {
        long localX = blockX & 0xFL;
        long localZ = blockZ & 0xFL;
        long shiftedY = (long) blockY + Y_OFFSET;
        return (shiftedY << 8) | (localZ << 4) | localX;
    }

    /** Inverse of {@link #pack}: returns {localX (0..15), y, localZ (0..15)}. */
    static int[] unpack(long packed) {
        int localX = (int) (packed & 0xFL);
        int localZ = (int) ((packed >> 4) & 0xFL);
        int y = (int) (packed >> 8) - Y_OFFSET;
        return new int[] {localX, y, localZ};
    }

    static boolean containsPacked(long[] packedCoords, long packed) {
        if (packedCoords == null) {
            return false;
        }
        for (long candidate : packedCoords) {
            if (candidate == packed) {
                return true;
            }
        }
        return false;
    }

    /** Returns {@code existing} unchanged when already present or at the per-chunk cap. */
    static long[] withAdded(long[] existing, long packed) {
        long[] base = existing == null ? new long[0] : existing;
        if (containsPacked(base, packed) || base.length >= MAX_PER_CHUNK) {
            return existing;
        }
        long[] next = Arrays.copyOf(base, base.length + 1);
        next[base.length] = packed;
        return next;
    }

    /** Returns {@code existing} unchanged when absent; otherwise one occurrence removed. */
    static long[] withRemoved(long[] existing, long packed) {
        if (existing == null || !containsPacked(existing, packed)) {
            return existing;
        }
        long[] next = new long[existing.length - 1];
        int write = 0;
        boolean removed = false;
        for (long candidate : existing) {
            if (!removed && candidate == packed) {
                removed = true;
                continue;
            }
            next[write++] = candidate;
        }
        return next;
    }
}

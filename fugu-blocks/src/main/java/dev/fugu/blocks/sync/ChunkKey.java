package dev.fugu.blocks.sync;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Wire chunk identity ({@code worldKey, chunkX, chunkZ}) used by {@code FBC1}/{@code FBD1} and
 * the per-subscriber sync state (B-233b design 5.4). The shared chunk state
 * {@code (chunkGen, contentVersion, immutableBlocks)} lives under this key while each
 * subscriber keeps its own seq/ack state beside it.
 */
public record ChunkKey(String worldKey, int chunkX, int chunkZ) {

    private static final Pattern NAMESPACED_KEY = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public ChunkKey {
        if (worldKey == null || !NAMESPACED_KEY.matcher(worldKey).matches()) {
            throw new IllegalArgumentException(
                    "worldKey must match [a-z0-9_.-]+:[a-z0-9_./-]+ : " + worldKey);
        }
    }

    public static ChunkKey of(String worldKey, int chunkX, int chunkZ) {
        return new ChunkKey(worldKey, chunkX, chunkZ);
    }

    public static ChunkKey fromBlockCoords(String worldKey, int blockX, int blockZ) {
        return new ChunkKey(worldKey, Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16));
    }

    public boolean containsBlock(int blockX, int blockZ) {
        return Math.floorDiv(blockX, 16) == chunkX && Math.floorDiv(blockZ, 16) == chunkZ;
    }

    public String coordKey() {
        return worldKey + ":" + chunkX + ":" + chunkZ;
    }

    @Override
    public String toString() {
        return coordKey();
    }

    public static void requireNonNull(ChunkKey key, String field) {
        Objects.requireNonNull(key, field);
    }
}

package dev.fugu.companion.client.map;

import dev.fugu.map.core.protocol.MapTileCodec;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Thread-safe LRU cache of server map tiles ({@code FMT1}), capped at {@link #MAX_CAPACITY}
 * chunks. When a frame arrives with a different {@code worldGen}, all stale tiles from the
 * previous generation are dropped before the new tiles are stored. Frames carrying an older
 * {@code worldGen} than the cached one are ignored as stale.
 */
public final class MapTileCache {
    public static final int MAX_CAPACITY = 512;
    public static final int DEFAULT_CAPACITY = MAX_CAPACITY;

    private final int maxCapacity;
    private final LinkedHashMap<Long, MapTileCodec.ChunkTile> tiles;

    private long worldGen = -1L;
    private boolean hasWorldGen;
    private long revision;

    public MapTileCache() {
        this(MAX_CAPACITY);
    }

    public MapTileCache(int maxCapacity) {
        this.maxCapacity = Math.max(1, Math.min(MAX_CAPACITY, maxCapacity));
        this.tiles =
                new LinkedHashMap<>(256, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, MapTileCodec.ChunkTile> eldest) {
                        return size() > MapTileCache.this.maxCapacity;
                    }
                };
    }

    /** Packs a chunk coordinate pair into a single map key (exact for all int pairs). */
    public static long chunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) ^ (chunkZ & 0xFFFF_FFFFL);
    }

    public int capacity() {
        return maxCapacity;
    }

    public int maxCapacity() {
        return maxCapacity;
    }

    /**
     * Applies one tile frame.
     *
     * @return {@code true} if the frame was applied (tiles stored, possibly clearing the
     *     previous generation first); {@code false} if it was ignored as stale (older
     *     {@code worldGen} than the current cache generation)
     */
    public synchronized boolean applyFrame(MapTileCodec.Frame frame) {
        Objects.requireNonNull(frame, "frame");
        if (hasWorldGen && frame.worldGen() < worldGen) {
            return false;
        }
        boolean generationChanged = !hasWorldGen || frame.worldGen() != worldGen;
        if (generationChanged) {
            tiles.clear();
            worldGen = frame.worldGen();
            hasWorldGen = true;
        }
        for (MapTileCodec.ChunkTile tile : frame.chunks()) {
            if (tile == null) {
                continue;
            }
            tiles.put(chunkKey(tile.chunkX(), tile.chunkZ()), tile);
        }
        if (generationChanged || !frame.chunks().isEmpty()) {
            revision++;
        }
        return true;
    }

    /** @return the cached tile, or {@code null} on a cache miss. Access refreshes LRU order. */
    public synchronized MapTileCodec.ChunkTile get(int chunkX, int chunkZ) {
        return tiles.get(chunkKey(chunkX, chunkZ));
    }

    /** Optional-returning alias of {@link #get(int, int)}. */
    public synchronized Optional<MapTileCodec.ChunkTile> find(int chunkX, int chunkZ) {
        return Optional.ofNullable(get(chunkX, chunkZ));
    }

    /** Alias of {@link #find(int, int)}. */
    public synchronized Optional<MapTileCodec.ChunkTile> getOptional(int chunkX, int chunkZ) {
        return find(chunkX, chunkZ);
    }

    public synchronized boolean contains(int chunkX, int chunkZ) {
        return tiles.containsKey(chunkKey(chunkX, chunkZ));
    }

    public synchronized int size() {
        return tiles.size();
    }

    /** Current world generation, or {@code -1} when no frame has been applied yet. */
    public synchronized long worldGen() {
        return worldGen;
    }

    public synchronized boolean hasWorldGen() {
        return hasWorldGen;
    }

    /** Monotonic change counter: bumps when tiles are stored, the generation flips, or on {@link #clear()}. */
    public synchronized long revision() {
        return revision;
    }

    /** Drops every cached tile and forgets the world generation. Bumps {@link #revision()}. */
    public synchronized void clear() {
        tiles.clear();
        worldGen = -1L;
        hasWorldGen = false;
        revision++;
    }
}

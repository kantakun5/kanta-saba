package dev.fugu.life.plugin;

import dev.fugu.life.placed.LifeBlockBucketRules;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Player-placed block markers in chunk PDC (plugin namespace {@code fugulife},
 * B-245b Slice 2A). Coordinates are packed chunk-locally (see {@link #pack}).
 *
 * <p>Two buckets are kept apart — high-value and general — each capped at
 * {@link #MAX_PER_CHUNK} entries per chunk. When a bucket is full (or its chunk
 * scope is already unknown) nothing is evicted: a persistent unknown marker is
 * stored for that chunk+bucket and {@link #originOf(Block)} fails closed as
 * {@link Origin#ORIGIN_UNKNOWN} until trust can be rebuilt elsewhere. Unknown
 * markers are never cleared by this store.
 *
 * <p>A one-tick in-memory memory of consumed placed breaks
 * ({@code recentBrokenPlaced}) makes the placed/natural verdict independent of
 * listener ordering within the break tick.
 */
public final class LifePlacedBlockStore {

    /** Result of {@link #mark(Block)}. */
    public enum TrackResult {
        TRACKED,
        ALREADY_TRACKED,
        ORIGIN_UNKNOWN_OVERFLOW
    }

    /** Provenance verdict for a block break (spec 3.10). */
    public enum Origin {
        NATURAL,
        PLAYER_PLACED,
        ORIGIN_UNKNOWN
    }

    /** Per-chunk, per-bucket marker cap; a full bucket turns the chunk+bucket unknown. */
    public static final int MAX_PER_CHUNK = 2048;

    /** Y offset so typical world heights (y >= -2048) pack into unsigned bits. */
    private static final int Y_OFFSET = 2048;

    private record BlockPos(UUID worldId, int x, int y, int z) {
        static BlockPos of(Block block) {
            World world = null;
            try {
                world = block.getWorld();
            } catch (RuntimeException ignored) {
                world = null;
            }
            return new BlockPos(
                    world == null ? null : world.getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    private final JavaPlugin plugin;
    private final NamespacedKey highValueBlocksKey;
    private final NamespacedKey generalBlocksKey;
    private final NamespacedKey highValueUnknownKey;
    private final NamespacedKey generalUnknownKey;
    private final Set<BlockPos> recentBrokenPlaced = ConcurrentHashMap.newKeySet();

    public LifePlacedBlockStore(JavaPlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.highValueBlocksKey = new NamespacedKey(plugin, "placed_high_value_blocks");
        this.generalBlocksKey = new NamespacedKey(plugin, "placed_general_blocks");
        this.highValueUnknownKey = new NamespacedKey(plugin, "placed_high_value_unknown");
        this.generalUnknownKey = new NamespacedKey(plugin, "placed_general_unknown");
    }

    /**
     * Records {@code block} as player-placed in the bucket matching its material.
     * Equivalent to {@link #mark(Block, LifeBlockBucketRules.Bucket)} with the
     * bucket derived from the block's current material.
     */
    public TrackResult mark(Block block) {
        if (block == null) {
            return TrackResult.ALREADY_TRACKED;
        }
        return mark(block, bucketOf(block));
    }

    /**
     * Records {@code block} as player-placed in the explicitly given {@code bucket}
     * (callers that know the block's true material — piston/falling moves — pass it
     * so the destination is never bucketed by whatever type temporarily occupies it).
     *
     * <p>Returns {@link TrackResult#ALREADY_TRACKED} when the packed position is
     * in either bucket array (or when {@code block} is {@code null}, which is a
     * no-op). When the chunk+given-bucket is already origin-unknown, or that
     * bucket's array is at {@link #MAX_PER_CHUNK}, the persistent unknown marker
     * for that chunk+bucket is (re)stored and
     * {@link TrackResult#ORIGIN_UNKNOWN_OVERFLOW} is returned without adding a
     * placed marker and without removing any existing marker. On success the
     * position is also dropped from the one-tick broken memory. A {@code null}
     * bucket falls back to the bucket derived from the block's material.
     */
    public TrackResult mark(Block block, LifeBlockBucketRules.Bucket bucket) {
        if (block == null) {
            return TrackResult.ALREADY_TRACKED;
        }
        LifeBlockBucketRules.Bucket effectiveBucket =
                bucket == null ? bucketOf(block) : bucket;
        try {
            Chunk chunk = block.getChunk();
            if (chunk == null) {
                return TrackResult.ALREADY_TRACKED;
            }
            PersistentDataContainer pdc = chunk.getPersistentDataContainer();
            if (pdc == null) {
                return TrackResult.ALREADY_TRACKED;
            }
            long packed = pack(block.getX(), block.getY(), block.getZ());
            for (LifeBlockBucketRules.Bucket any : LifeBlockBucketRules.Bucket.values()) {
                long[] existing = pdc.get(blocksKeyFor(any), PersistentDataType.LONG_ARRAY);
                if (containsPacked(existing, packed)) {
                    return TrackResult.ALREADY_TRACKED;
                }
            }
            long[] existing = pdc.get(blocksKeyFor(effectiveBucket), PersistentDataType.LONG_ARRAY);
            int length = existing == null ? 0 : existing.length;
            if (isChunkOriginUnknown(block, effectiveBucket) || length >= MAX_PER_CHUNK) {
                pdc.set(unknownKeyFor(effectiveBucket), PersistentDataType.BYTE, (byte) 1);
                return TrackResult.ORIGIN_UNKNOWN_OVERFLOW;
            }
            long[] next = withAdded(existing, packed);
            if (next != null && next != existing) {
                pdc.set(blocksKeyFor(effectiveBucket), PersistentDataType.LONG_ARRAY, next);
            }
            try {
                recentBrokenPlaced.remove(BlockPos.of(block));
            } catch (RuntimeException ignored) {
                // The one-tick memory is best-effort beside the persistent marker.
            }
            return TrackResult.TRACKED;
        } catch (RuntimeException ignored) {
            // PDC unavailable: safely ignore; listeners additionally guard the tick.
            return TrackResult.ALREADY_TRACKED;
        }
    }

    /**
     * Removes the placed marker for {@code block} from both bucket arrays when present.
     * Unknown markers are never cleared.
     *
     * @return {@code true} when a marker existed in either bucket
     */
    public boolean consume(Block block) {
        if (block == null) {
            return false;
        }
        try {
            Chunk chunk = block.getChunk();
            if (chunk == null) {
                return false;
            }
            PersistentDataContainer pdc = chunk.getPersistentDataContainer();
            if (pdc == null) {
                return false;
            }
            long packed = pack(block.getX(), block.getY(), block.getZ());
            boolean removed = false;
            for (LifeBlockBucketRules.Bucket bucket : LifeBlockBucketRules.Bucket.values()) {
                NamespacedKey key = blocksKeyFor(bucket);
                long[] existing = pdc.get(key, PersistentDataType.LONG_ARRAY);
                if (existing == null || existing.length == 0 || !containsPacked(existing, packed)) {
                    continue;
                }
                long[] next = withRemoved(existing, packed);
                if (next.length == 0) {
                    pdc.remove(key);
                } else {
                    pdc.set(key, PersistentDataType.LONG_ARRAY, next);
                }
                removed = true;
            }
            return removed;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Provenance verdict for {@code block}. Unknown (fail-closed) always wins:
     * the block and its paired half are checked against their own
     * chunk+bucket unknown markers first. Otherwise a one-tick remembered
     * placed break, or a placed marker in either bucket array for the block or
     * its paired half, yields {@link Origin#PLAYER_PLACED}. {@code null} blocks
     * are {@link Origin#NATURAL}.
     */
    public Origin originOf(Block block) {
        if (block == null) {
            return Origin.NATURAL;
        }
        try {
            Block other = pairedHalf(block);
            Block[] candidates = other == null ? new Block[] {block} : new Block[] {block, other};
            for (Block candidate : candidates) {
                if (candidate != null
                        && isChunkOriginUnknown(candidate, bucketOf(candidate))) {
                    return Origin.ORIGIN_UNKNOWN;
                }
            }
            for (Block candidate : candidates) {
                if (candidate == null) {
                    continue;
                }
                if (recentBrokenPlaced.contains(BlockPos.of(candidate))
                        || hasPlacedMark(candidate)) {
                    return Origin.PLAYER_PLACED;
                }
            }
            return Origin.NATURAL;
        } catch (RuntimeException ignored) {
            // Unverifiable state fails closed (spec 3.10): never reward on doubt.
            return Origin.ORIGIN_UNKNOWN;
        }
    }

    /** Permanently marks the chunk+bucket of {@code block} origin-unknown. */
    public void markChunkUnknown(Block block) {
        if (block == null) {
            return;
        }
        markChunkUnknown(block, bucketOf(block));
    }

    /** Permanently marks {@code block}'s chunk for {@code bucket} origin-unknown. */
    public void markChunkUnknown(Block block, LifeBlockBucketRules.Bucket bucket) {
        if (block == null) {
            return;
        }
        try {
            Chunk chunk = block.getChunk();
            if (chunk == null) {
                return;
            }
            PersistentDataContainer pdc = chunk.getPersistentDataContainer();
            if (pdc != null) {
                pdc.set(unknownKeyFor(bucket), PersistentDataType.BYTE, (byte) 1);
            }
        } catch (RuntimeException ignored) {
            // Safely ignore PDC failures; callers guard the tick.
        }
    }

    /** Whether {@code block}'s chunk is persistently marked origin-unknown for {@code bucket}. */
    public boolean isChunkOriginUnknown(Block block, LifeBlockBucketRules.Bucket bucket) {
        if (block == null || bucket == null) {
            return false;
        }
        try {
            Chunk chunk = block.getChunk();
            if (chunk == null) {
                return false;
            }
            PersistentDataContainer pdc = chunk.getPersistentDataContainer();
            if (pdc == null) {
                return false;
            }
            return pdc.has(unknownKeyFor(bucket), PersistentDataType.BYTE);
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /**
     * Remembers a just-consumed placed break for one tick so break listeners
     * that run after the consuming listener still see it as placed. Fail-closed:
     * when the plugin cannot schedule the next-tick cleanup (disabled, or the
     * scheduler rejects the task) the entry is retained — it stays placed until
     * a successful {@link #mark(Block)} of that position or {@link #stop()}.
     */
    public void rememberBrokenForTick(Block block) {
        if (block == null) {
            return;
        }
        BlockPos pos;
        try {
            pos = BlockPos.of(block);
        } catch (RuntimeException ignored) {
            return;
        }
        recentBrokenPlaced.add(pos);
        try {
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> recentBrokenPlaced.remove(pos));
            }
        } catch (RuntimeException ignored) {
            // Keep the entry (fail-closed) until stop() or a successful mark().
        }
    }

    /** Clears the one-tick broken-placed memory (plugin shutdown). */
    public void stop() {
        recentBrokenPlaced.clear();
    }

    /** Bucket for {@code block} by material name; {@code null} blocks are general. */
    public LifeBlockBucketRules.Bucket bucketOf(Block block) {
        if (block == null) {
            return LifeBlockBucketRules.Bucket.GENERAL;
        }
        try {
            return LifeBlockBucketRules.bucketFor(materialName(block));
        } catch (RuntimeException ignored) {
            return LifeBlockBucketRules.Bucket.GENERAL;
        }
    }

    private boolean hasPlacedMark(Block block) {
        Chunk chunk = block.getChunk();
        if (chunk == null) {
            return false;
        }
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        long packed = pack(block.getX(), block.getY(), block.getZ());
        for (LifeBlockBucketRules.Bucket bucket : LifeBlockBucketRules.Bucket.values()) {
            if (containsPacked(
                    pdc.get(blocksKeyFor(bucket), PersistentDataType.LONG_ARRAY), packed)) {
                return true;
            }
        }
        return false;
    }

    private NamespacedKey blocksKeyFor(LifeBlockBucketRules.Bucket bucket) {
        return bucket == LifeBlockBucketRules.Bucket.HIGH_VALUE
                ? highValueBlocksKey
                : generalBlocksKey;
    }

    private NamespacedKey unknownKeyFor(LifeBlockBucketRules.Bucket bucket) {
        return bucket == LifeBlockBucketRules.Bucket.HIGH_VALUE
                ? highValueUnknownKey
                : generalUnknownKey;
    }

    private static String materialName(Block block) {
        if (block.getType() == null) {
            return null;
        }
        return block.getType().name();
    }

    static Block pairedHalf(Block block) {
        if (block == null) {
            return null;
        }
        try {
            BlockData data = block.getBlockData();
            BlockFace offset = pairedHalfOffset(data);
            if (offset == null) {
                return null;
            }
            Block other = block.getRelative(offset);
            if (other == null) {
                return null;
            }
            return isMatchedPairedHalf(
                            block.getType(), data, other.getType(), other.getBlockData())
                    ? other
                    : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    static BlockFace pairedHalfOffset(BlockData data) {
        if (data == null || data instanceof Stairs || data instanceof TrapDoor) {
            return null;
        }
        if (data instanceof Bisected bisected) {
            return bisected.getHalf() == Bisected.Half.TOP ? BlockFace.DOWN : BlockFace.UP;
        }
        if (data instanceof Bed bed) {
            return bed.getPart() == Bed.Part.HEAD
                    ? bed.getFacing().getOppositeFace()
                    : bed.getFacing();
        }
        return null;
    }

    static boolean isMatchedPairedHalf(
            Material selfType, BlockData selfData, Material otherType, BlockData otherData) {
        if (selfType == null || otherType == null || selfType != otherType) {
            return false;
        }
        if (selfData instanceof Stairs || selfData instanceof TrapDoor) {
            return false;
        }
        if (selfData instanceof Bisected selfBi && otherData instanceof Bisected otherBi) {
            return selfBi.getHalf() != otherBi.getHalf();
        }
        if (selfData instanceof Bed selfBed && otherData instanceof Bed otherBed) {
            return selfBed.getPart() != otherBed.getPart();
        }
        return false;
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

    /**
     * Returns {@code existing} unchanged (same reference, no FIFO push-out) when
     * already present or at the per-chunk cap; otherwise appends {@code packed}.
     */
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

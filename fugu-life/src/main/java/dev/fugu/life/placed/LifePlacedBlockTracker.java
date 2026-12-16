package dev.fugu.life.placed;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pure-Java self-placed-block tracker model (spec 3.10, sandbox scope only).
 *
 * <p>High-value and general buckets each hold at most {@value #BUCKET_CAPACITY} tracked
 * placements. When a bucket is full the oldest entry is <em>never</em> evicted (no FIFO
 * push-out that could resurrect a placed block as natural); instead the affected
 * chunk+bucket becomes permanently {@code ORIGIN_UNKNOWN} in this model, and every origin
 * query for that chunk+bucket answers unknown until trust can be rebuilt outside the
 * sandbox. Missing/corrupt/unexplained state is likewise unknown, never natural.
 * Furnace and brewing lots track input material, owner and produced counts so only
 * hand-claimed actual moved counts can ever be rewarded (sandbox model only).
 */
public final class LifePlacedBlockTracker {

    public static final int BUCKET_CAPACITY = 2048;

    public enum Bucket {
        HIGH_VALUE,
        GENERAL
    }

    public enum Origin {
        NATURAL,
        PLAYER_PLACED,
        ORIGIN_UNKNOWN
    }

    public enum TrackResult {
        TRACKED,
        ALREADY_TRACKED,
        ORIGIN_UNKNOWN_OVERFLOW
    }

    public record BlockKey(String worldId, int x, int y, int z) {
        public BlockKey {
            Objects.requireNonNull(worldId, "worldId");
            if (worldId.isEmpty()) {
                throw new IllegalArgumentException("worldId must be non-empty");
            }
        }

        public ChunkKey chunkKey() {
            return new ChunkKey(worldId, Math.floorDiv(x, 16), Math.floorDiv(z, 16));
        }
    }

    public record ChunkKey(String worldId, int chunkX, int chunkZ) {
        public ChunkKey {
            Objects.requireNonNull(worldId, "worldId");
            if (worldId.isEmpty()) {
                throw new IllegalArgumentException("worldId must be non-empty");
            }
        }
    }

    private record PlacedEntry(Bucket bucket, UUID owner) {
    }

    /** One furnace lot: eligible raw input smelted by its owner, claimed by hand. */
    public static final class FurnaceLot {
        private final UUID lotId;
        private final UUID owner;
        private final String furnaceId;
        private final String inputKey;
        private final Origin inputOrigin;
        private int inputCount;
        private int producedCount;
        private int claimedCount;

        private FurnaceLot(UUID owner, String furnaceId, String inputKey, int inputCount, Origin inputOrigin) {
            this.lotId = UUID.randomUUID();
            this.owner = owner;
            this.furnaceId = furnaceId;
            this.inputKey = inputKey;
            this.inputCount = inputCount;
            this.inputOrigin = inputOrigin;
        }

        public UUID lotId() {
            return lotId;
        }

        public UUID owner() {
            return owner;
        }

        public String furnaceId() {
            return furnaceId;
        }

        public String inputKey() {
            return inputKey;
        }

        public Origin inputOrigin() {
            return inputOrigin;
        }

        public int inputCount() {
            return inputCount;
        }

        public int producedCount() {
            return producedCount;
        }

        public int claimedCount() {
            return claimedCount;
        }

        public int remainingUnclaimed() {
            return producedCount - claimedCount;
        }
    }

    /** One brewing lot: only stamped bottles actually moved by hand can be claimed. */
    public static final class BrewLot {
        private final UUID lotId;
        private final UUID owner;
        private final String standId;
        private final String ingredientKey;
        private final int bottleCount;
        private int stampedProducedCount;
        private int claimedCount;

        private BrewLot(UUID owner, String standId, String ingredientKey, int bottleCount) {
            this.lotId = UUID.randomUUID();
            this.owner = owner;
            this.standId = standId;
            this.ingredientKey = ingredientKey;
            this.bottleCount = bottleCount;
        }

        public UUID lotId() {
            return lotId;
        }

        public UUID owner() {
            return owner;
        }

        public String standId() {
            return standId;
        }

        public String ingredientKey() {
            return ingredientKey;
        }

        public int bottleCount() {
            return bottleCount;
        }

        public int stampedProducedCount() {
            return stampedProducedCount;
        }

        public int claimedCount() {
            return claimedCount;
        }

        public int remainingUnclaimedStamped() {
            return stampedProducedCount - claimedCount;
        }
    }

    private final Map<Bucket, LinkedHashMap<BlockKey, PlacedEntry>> buckets = new EnumMap<>(Bucket.class);
    private final Map<ChunkKey, Set<Bucket>> originUnknownChunks = new ConcurrentHashMap<>();
    private final Map<UUID, FurnaceLot> furnaceLots = new ConcurrentHashMap<>();
    private final Map<UUID, BrewLot> brewLots = new ConcurrentHashMap<>();
    private final Set<String> eligibleFurnaceInputs;

    public LifePlacedBlockTracker(Set<String> eligibleFurnaceInputs) {
        this.eligibleFurnaceInputs = Set.copyOf(Objects.requireNonNull(eligibleFurnaceInputs, "eligibleFurnaceInputs"));
        for (Bucket bucket : Bucket.values()) {
            buckets.put(bucket, new LinkedHashMap<>());
        }
    }

    /** Tracker pre-seeded with the spec furnace-eligible raw-material keys (sandbox strings). */
    public static LifePlacedBlockTracker withDefaultFurnaceInputs() {
        return new LifePlacedBlockTracker(Set.of(
                "raw_iron", "raw_copper", "raw_gold", "ancient_debris", "raw_ore"));
    }

    /**
     * Tracks a player placement. On bucket overflow nothing is evicted: the chunk+bucket is
     * permanently marked {@code ORIGIN_UNKNOWN} and {@link TrackResult#ORIGIN_UNKNOWN_OVERFLOW}
     * is returned so callers grant zero reward/XP/progress for that scope.
     */
    public synchronized TrackResult trackPlacement(BlockKey block, Bucket bucket, UUID owner) {
        Objects.requireNonNull(block, "block");
        Objects.requireNonNull(bucket, "bucket");
        Objects.requireNonNull(owner, "owner");
        for (Bucket any : Bucket.values()) {
            if (buckets.get(any).containsKey(block)) {
                return TrackResult.ALREADY_TRACKED;
            }
        }
        ChunkKey chunk = block.chunkKey();
        if (isChunkOriginUnknown(chunk, bucket)) {
            return TrackResult.ORIGIN_UNKNOWN_OVERFLOW;
        }
        LinkedHashMap<BlockKey, PlacedEntry> map = buckets.get(bucket);
        if (map.size() >= BUCKET_CAPACITY) {
            originUnknownChunks
                    .computeIfAbsent(chunk, ignored -> EnumSet.noneOf(Bucket.class))
                    .add(bucket);
            return TrackResult.ORIGIN_UNKNOWN_OVERFLOW;
        }
        map.put(block, new PlacedEntry(bucket, owner));
        return TrackResult.TRACKED;
    }

    /** Removes a tracked placement (break/removal hook model); unknown-chunk marks stay permanent. */
    public synchronized boolean removePlacement(BlockKey block) {
        Objects.requireNonNull(block, "block");
        boolean removed = false;
        for (Bucket any : Bucket.values()) {
            removed |= buckets.get(any).remove(block) != null;
        }
        return removed;
    }

    public synchronized Origin originOf(BlockKey block, Bucket bucket) {
        Objects.requireNonNull(block, "block");
        Objects.requireNonNull(bucket, "bucket");
        if (isChunkOriginUnknown(block.chunkKey(), bucket)) {
            return Origin.ORIGIN_UNKNOWN;
        }
        for (Bucket any : Bucket.values()) {
            if (buckets.get(any).containsKey(block)) {
                return Origin.PLAYER_PLACED;
            }
        }
        return Origin.NATURAL;
    }

    /** Permanently marks a chunk+bucket scope origin-unknown (missing/corrupt/untrusted state). */
    public synchronized void markChunkOriginUnknown(ChunkKey chunk, Bucket bucket) {
        Objects.requireNonNull(chunk, "chunk");
        Objects.requireNonNull(bucket, "bucket");
        originUnknownChunks
                .computeIfAbsent(chunk, ignored -> EnumSet.noneOf(Bucket.class))
                .add(bucket);
    }

    public synchronized boolean isChunkOriginUnknown(ChunkKey chunk, Bucket bucket) {
        Set<Bucket> set = originUnknownChunks.get(chunk);
        return set != null && set.contains(bucket);
    }

    public synchronized int trackedCount(Bucket bucket) {
        return buckets.get(Objects.requireNonNull(bucket, "bucket")).size();
    }

    public synchronized int originUnknownChunkCount() {
        return originUnknownChunks.size();
    }

    // ---- furnace lots (spec 3.10: only hand-claimed actual counts, capped at input, max 64) ----

    public FurnaceLot registerFurnaceInput(UUID owner, String furnaceId, String inputKey,
                                           int count, Origin inputOrigin) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(furnaceId, "furnaceId");
        Objects.requireNonNull(inputKey, "inputKey");
        Objects.requireNonNull(inputOrigin, "inputOrigin");
        if (count < 1 || count > 64) {
            throw new IllegalArgumentException("furnace input count must be 1..64: " + count);
        }
        if (!eligibleFurnaceInputs.contains(inputKey)) {
            throw new IllegalArgumentException("ineligible furnace input: " + inputKey);
        }
        FurnaceLot lot = new FurnaceLot(owner, furnaceId, inputKey, count, inputOrigin);
        furnaceLots.put(lot.lotId(), lot);
        return lot;
    }

    public synchronized boolean recordSmeltOutput(UUID lotId, int producedCount) {
        FurnaceLot lot = furnaceLots.get(Objects.requireNonNull(lotId, "lotId"));
        if (lot == null || producedCount < 0 || producedCount > lot.inputCount()) {
            return false;
        }
        lot.producedCount = Math.max(lot.producedCount, producedCount);
        return true;
    }

    /**
     * Claims smelted output: only the lot owner, only actually produced unclaimed items,
     * never more than requested or remaining, and zero when the input origin is unknown
     * or player-placed (self-placed input never yields a furnace lot claim).
     */
    public synchronized int claimSmelted(UUID lotId, UUID claimant, int requestedCount) {
        FurnaceLot lot = furnaceLots.get(Objects.requireNonNull(lotId, "lotId"));
        Objects.requireNonNull(claimant, "claimant");
        if (lot == null || requestedCount <= 0 || !lot.owner().equals(claimant)
                || lot.inputOrigin() == Origin.ORIGIN_UNKNOWN
                || lot.inputOrigin() == Origin.PLAYER_PLACED) {
            return 0;
        }
        int claimed = Math.min(requestedCount, lot.remainingUnclaimed());
        lot.claimedCount += claimed;
        return claimed;
    }

    // ---- brewing lots (spec 3.10: only stamped bottles actually moved by hand) ----

    public BrewLot registerBrewLot(UUID owner, String standId, String ingredientKey, int bottleCount) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(standId, "standId");
        Objects.requireNonNull(ingredientKey, "ingredientKey");
        if (bottleCount < 1 || bottleCount > 3) {
            throw new IllegalArgumentException("brew bottle count must be 1..3: " + bottleCount);
        }
        BrewLot lot = new BrewLot(owner, standId, ingredientKey, bottleCount);
        brewLots.put(lot.lotId(), lot);
        return lot;
    }

    /** Marks produced bottles; unstamped production never becomes claimable. */
    public synchronized boolean recordBrewOutput(UUID lotId, int stampedProducedCount) {
        BrewLot lot = brewLots.get(Objects.requireNonNull(lotId, "lotId"));
        if (lot == null || stampedProducedCount < 0 || stampedProducedCount > lot.bottleCount()) {
            return false;
        }
        lot.stampedProducedCount = Math.max(lot.stampedProducedCount, stampedProducedCount);
        return true;
    }

    public synchronized int claimBrewed(UUID lotId, UUID claimant, int requestedCount) {
        BrewLot lot = brewLots.get(Objects.requireNonNull(lotId, "lotId"));
        Objects.requireNonNull(claimant, "claimant");
        if (lot == null || requestedCount <= 0 || !lot.owner().equals(claimant)) {
            return 0;
        }
        int claimed = Math.min(requestedCount, lot.remainingUnclaimedStamped());
        lot.claimedCount += claimed;
        return claimed;
    }
}

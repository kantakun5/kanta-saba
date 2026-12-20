package dev.fugu.qol.feature.creeper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * In-memory single-{@code boot_gen} chunk seal + cell generation tracker (§4.2).
 *
 * <p>Per chunk: {@code chunk_session_seq} (incremented on every load), a first-shot snapshot held for
 * at most {@value #HOLD_TICKS} ticks, all nine 3x3 chunks must have passed a new-chunk load in this
 * boot before the identical second shot seals it, and per-cell memory ({@code cell_gen}/{@code tainted})
 * for captured cells. Memory cell-state machine: seal {@code 0/tainted=0} → self-remove
 * {@code 1} (tainted unchanged) → self-restore {@code 2} → verified reinitialise {@code 0/tainted=0};
 * any out-of-scope external change does {@code cell_gen++} and stamps {@code tainted=1} irreversibly.
 * At most {@value #MAX_CHUNKS_PER_WORLD} chunks per world are retained (LRU eviction = fail-closed
 * de-targeting). Unload discards the chunk's memory state immediately.
 */
public final class ChunkSealTracker {

    public static final long HOLD_TICKS = 200L;
    public static final int MAX_CHUNKS_PER_WORLD = 4096;
    public static final int MAX_CELLS_PER_CHUNK = 4096;
    public static final int MAX_COMPRESSED_BLOB_BYTES = 131072;
    private static final int MAX_GENERATED_THIS_BOOT = 65536;

    public record CellKey(UUID worldUuid, int x, int y, int z) {
        public CellKey {
            Objects.requireNonNull(worldUuid, "worldUuid");
        }

        public int chunkX() {
            return Math.floorDiv(x, 16);
        }

        public int chunkZ() {
            return Math.floorDiv(z, 16);
        }
    }

    public record ChunkKey(UUID worldUuid, int chunkX, int chunkZ) {}

    /** Mutable memory cell state (single boot only). */
    public static final class CellState {
        private int cellGen;
        private boolean tainted;

        public CellState(int cellGen, boolean tainted) {
            this.cellGen = cellGen;
            this.tainted = tainted;
        }

        public int cellGen() {
            return cellGen;
        }

        public boolean tainted() {
            return tainted;
        }

        void set(int gen, boolean taint) {
            this.cellGen = gen;
            this.tainted = taint;
        }
    }

    private static final class ChunkState {
        long sessionSeq;
        boolean passedNewChunkThisBoot;
        long passedNewChunkTick = -1L;
        Map<CellKey, String> firstShot; // coord -> BlockData string (candidates + 6-face neighbors)
        long firstShotTick;
        boolean pendingSeal;
        Map<CellKey, String> pendingSealMap;
        long pendingSealTick;
        boolean sealed;
        Map<CellKey, String> sealedMap;
        boolean invalidatedByNonNewNeighbor;
        final Map<CellKey, CellState> cells = new LinkedHashMap<>();
    }

    /** Snapshot of a chunk whose second shot matched but whose durable seal write is still pending. */
    public record PendingSeal(UUID worldUuid, int chunkX, int chunkZ, Map<CellKey, String> map, long tick) {}

    private final long bootGen;
    private final Map<ChunkKey, ChunkState> chunks = new LinkedHashMap<>(16, 0.75f, true);

    // Chunks generated (isNewChunk) at least once this boot -> first generation tick.
    // Survives unload so a disk reload of a just-generated chunk is not misread as a
    // pre-existing neighbor. Bounded access-order LRU; eviction fails closed (old rules).
    private final Map<ChunkKey, Long> generatedThisBootTick = new LinkedHashMap<>(16, 0.75f, true);

    public ChunkSealTracker(long bootGen) {
        this.bootGen = bootGen;
    }

    public long bootGen() {
        return bootGen;
    }

    public synchronized long onChunkLoad(UUID worldUuid, int cx, int cz, boolean isNewChunk) {
        return onChunkLoad(worldUuid, cx, cz, isNewChunk, -1L);
    }

    /**
     * Tick-aware load record: the first new-chunk load anchors {@code passedNewChunkTick}
     * (the deferred first-shot window is measured from generation, never refreshed by later
     * loads). A negative {@code tick} leaves the anchor unknown ({@code -1}).
     *
     * <p>Paper can briefly unload a just-generated chunk and reload it from disk as
     * {@code isNewChunk=false} within the same boot. Such a reload is recognised via
     * {@code generatedThisBootTick} (which survives unload): it restores the generation
     * facts on the recreated state instead of being misread as a pre-existing neighbor.
     */
    public synchronized long onChunkLoad(UUID worldUuid, int cx, int cz, boolean isNewChunk, long tick) {
        ChunkKey key = new ChunkKey(worldUuid, cx, cz);
        ChunkState state = chunks.computeIfAbsent(key, k -> new ChunkState());
        state.sessionSeq++;
        if (isNewChunk) {
            state.passedNewChunkThisBoot = true;
            if (state.passedNewChunkTick < 0L && tick >= 0L) {
                state.passedNewChunkTick = tick;
            }
            generatedThisBootTick.putIfAbsent(key, state.passedNewChunkTick);
            while (generatedThisBootTick.size() > MAX_GENERATED_THIS_BOOT) {
                var eldestIt = generatedThisBootTick.keySet().iterator();
                eldestIt.next();
                eldestIt.remove();
            }
        }
        if (!isNewChunk) {
            Long generatedTick = generatedThisBootTick.get(key);
            if (generatedTick != null) {
                // Reload of a chunk generated earlier this boot: keep/restore its generation
                // facts and never invalidate the surrounding 3x3 first shots.
                state.passedNewChunkThisBoot = true;
                if (state.passedNewChunkTick < 0L) {
                    state.passedNewChunkTick = generatedTick;
                }
            } else {
                // A neighbor arriving already-generated kills any pending first shot in the 3x3 area:
                // the frontier premise (all 9 chunks newly generated this boot) is broken.
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        ChunkState n = chunks.get(new ChunkKey(worldUuid, cx + dx, cz + dz));
                        if (n != null) {
                            n.invalidatedByNonNewNeighbor = true;
                            n.firstShot = null;
                        }
                    }
                }
            }
        }
        evictOverflow(worldUuid);
        return state.sessionSeq;
    }

    public synchronized void onChunkUnload(UUID worldUuid, int cx, int cz) {
        // Drop the live state only; the generatedThisBootTick record survives unload so a
        // same-boot disk reload of a generated chunk restores instead of invalidating.
        chunks.remove(new ChunkKey(worldUuid, cx, cz));
    }

    public synchronized long sessionSeq(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s == null ? -1L : s.sessionSeq;
    }

    /** True only when this chunk passed a genuinely new-chunk load ({@code isNewChunk}) in this boot. */
    public synchronized boolean hasPassedNewChunk(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s != null && s.passedNewChunkThisBoot;
    }

    /**
     * Tick of this chunk's first new-chunk load this boot, or {@code -1} when it never passed
     * one (or the tick was not supplied). Anchors the deferred first-shot 200t window.
     */
    public synchronized long passedNewChunkTick(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s != null && s.passedNewChunkThisBoot ? s.passedNewChunkTick : -1L;
    }

    /** True while an unconsumed first shot is held for this chunk (deferred-capture dedupe). */
    public synchronized boolean hasFirstShot(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s != null && s.firstShot != null;
    }

    /** Records the first shot (candidates + neighbors). Returns false when the chunk is over cap. */
    public synchronized boolean recordFirstShot(UUID worldUuid, int cx, int cz, Map<CellKey, String> snapshot, long tick) {
        if (snapshot == null || snapshot.size() > MAX_CELLS_PER_CHUNK) {
            return false;
        }
        ChunkState s = chunks.computeIfAbsent(new ChunkKey(worldUuid, cx, cz), k -> new ChunkState());
        if (s.invalidatedByNonNewNeighbor || s.sealed || s.pendingSeal) {
            return false;
        }
        s.firstShot = new LinkedHashMap<>(snapshot);
        s.firstShotTick = tick;
        return true;
    }

    /**
     * Attempts the seal: all 9 chunks passed a new-chunk load this boot, the first shot is within its
     * 200t hold, and the second shot is byte-identical (map equality). On success the chunk enters
     * {@code pendingSeal} only: {@link #isSealed} stays false (capture forbidden) until the caller
     * persists the seal and calls {@link #confirmSealDurable}. Memory cells are initialised
     * {@code cell_gen=0, tainted=0} at that point.
     *
     * @return true when the chunk is now pending (DB write required), false otherwise
     */
    public synchronized boolean trySeal(UUID worldUuid, int cx, int cz, Map<CellKey, String> secondShot, long tick) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        if (s == null || s.firstShot == null || s.invalidatedByNonNewNeighbor || s.sealed || s.pendingSeal) {
            return false;
        }
        if (tick - s.firstShotTick > HOLD_TICKS) {
            s.firstShot = null;
            return false;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ChunkState n = chunks.get(new ChunkKey(worldUuid, cx + dx, cz + dz));
                if (n == null || !n.passedNewChunkThisBoot) {
                    return false;
                }
            }
        }
        if (secondShot == null || !s.firstShot.equals(secondShot) || secondShot.size() > MAX_CELLS_PER_CHUNK) {
            s.firstShot = null;
            return false;
        }
        s.pendingSeal = true;
        s.pendingSealMap = new LinkedHashMap<>(secondShot);
        s.pendingSealTick = tick;
        s.firstShot = null;
        return true;
    }

    public synchronized boolean isPendingSeal(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s != null && s.pendingSeal;
    }

    public synchronized Map<CellKey, String> pendingSealMap(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s == null || s.pendingSealMap == null ? Map.of() : Map.copyOf(s.pendingSealMap);
    }

    /** All pending seals (for DB-write retry on neighbor load / the 20t periodic pass). */
    public synchronized List<PendingSeal> pendingSeals() {
        List<PendingSeal> out = new ArrayList<>();
        for (Map.Entry<ChunkKey, ChunkState> e : chunks.entrySet()) {
            ChunkState s = e.getValue();
            if (s.pendingSeal && s.pendingSealMap != null) {
                out.add(new PendingSeal(e.getKey().worldUuid(), e.getKey().chunkX(), e.getKey().chunkZ(),
                        Map.copyOf(s.pendingSealMap), s.pendingSealTick));
            }
        }
        return List.copyOf(out);
    }

    /**
     * DB seal write succeeded: promote pending to sealed and initialise memory cells
     * {@code cell_gen=0, tainted=0}. Returns false when no pending seal exists.
     */
    public synchronized boolean confirmSealDurable(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        if (s == null || !s.pendingSeal || s.pendingSealMap == null) {
            return false;
        }
        s.sealed = true;
        s.sealedMap = new LinkedHashMap<>(s.pendingSealMap);
        s.pendingSeal = false;
        s.pendingSealMap = null;
        for (CellKey coord : s.sealedMap.keySet()) {
            s.cells.putIfAbsent(coord, new CellState(0, false));
        }
        return true;
    }

    /** DB seal write failed (or expired): discard the pending seal so capture stays forbidden. */
    public synchronized boolean discardPendingSeal(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        if (s == null || !s.pendingSeal) {
            return false;
        }
        s.pendingSeal = false;
        s.pendingSealMap = null;
        return true;
    }

    /** Drops expired first shots (20t periodic recheck). Returns the number discarded. */
    public synchronized int pruneExpiredFirstShots(long tick) {
        int n = 0;
        for (ChunkState s : chunks.values()) {
            if (s.firstShot != null && tick - s.firstShotTick > HOLD_TICKS) {
                s.firstShot = null;
                n++;
            }
            if (s.pendingSeal && tick - s.pendingSealTick > HOLD_TICKS) {
                s.pendingSeal = false;
                s.pendingSealMap = null;
                n++;
            }
        }
        return n;
    }

    public synchronized boolean isSealed(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s != null && s.sealed;
    }

    public synchronized Map<CellKey, String> sealedMap(UUID worldUuid, int cx, int cz) {
        ChunkState s = chunks.get(new ChunkKey(worldUuid, cx, cz));
        return s == null || s.sealedMap == null ? Map.of() : Map.copyOf(s.sealedMap);
    }

    public synchronized CellState cellState(CellKey coord) {
        ChunkState s = chunks.get(new ChunkKey(coord.worldUuid(), coord.chunkX(), coord.chunkZ()));
        return s == null ? null : s.cells.get(coord);
    }

    /** Seal-time initialisation for a captured cell: {@code cell_gen=0, tainted=0}. */
    public synchronized void initCell(CellKey coord) {
        ChunkState s = chunks.computeIfAbsent(new ChunkKey(coord.worldUuid(), coord.chunkX(), coord.chunkZ()), k -> new ChunkState());
        s.cells.put(coord, new CellState(0, false));
    }

    public synchronized boolean isCleanForCapture(CellKey coord) {
        CellState c = cellState(coord);
        return c != null && !c.tainted() && c.cellGen() == 0;
    }

    /** Point-4 self transition: {@code cell_gen 0 -> 1}, tainted unchanged. */
    public synchronized boolean selfRemoveTransition(CellKey coord) {
        CellState c = cellState(coord);
        if (c == null || c.cellGen() != 0) {
            return false;
        }
        c.set(1, c.tainted());
        return true;
    }

    public synchronized boolean isCleanForRestore(CellKey coord, int removedCellGen) {
        CellState c = cellState(coord);
        return c != null && !c.tainted() && c.cellGen() == removedCellGen;
    }

    /** Point-6 self transition: {@code cell_gen 1 -> 2}, tainted unchanged. */
    public synchronized boolean selfRestoreTransition(CellKey coord) {
        CellState c = cellState(coord);
        if (c == null || c.cellGen() != 1) {
            return false;
        }
        c.set(2, c.tainted());
        return true;
    }

    /** After RESTORED is persisted and the live block re-verified: {@code cell_gen=0, tainted=0}. */
    public synchronized boolean reinitializeAfterRestore(CellKey coord) {
        CellState c = cellState(coord);
        if (c == null || c.cellGen() != 2) {
            return false;
        }
        c.set(0, false);
        return true;
    }

    /** Out-of-scope external change: {@code cell_gen++} and irreversible {@code tainted=1}. */
    public synchronized boolean externalMutation(CellKey coord) {
        CellState c = cellState(coord);
        if (c == null) {
            return false;
        }
        c.set(c.cellGen() + 1, true);
        return true;
    }

    /**
     * Forgets one cell's memory state after its DB row reached a terminal state
     * (SKIPPED_CONFLICT / REVIEW_REQUIRED): releases the per-world active-cell budget (1024 cap)
     * so terminal transitions decrement the in-memory active count.
     */
    public synchronized boolean forgetCell(CellKey coord) {
        if (coord == null) {
            return false;
        }
        ChunkState s = chunks.get(new ChunkKey(coord.worldUuid(), coord.chunkX(), coord.chunkZ()));
        return s != null && s.cells.remove(coord) != null;
    }

    /** Command invalidation: every tracked cell in the world becomes tainted (epoch bump companion). */
    public synchronized int taintAllWorld(UUID worldUuid) {
        int n = 0;
        for (Map.Entry<ChunkKey, ChunkState> e : chunks.entrySet()) {
            if (!e.getKey().worldUuid().equals(worldUuid)) {
                continue;
            }
            e.getValue().sealed = false;
            e.getValue().pendingSeal = false;
            e.getValue().pendingSealMap = null;
            e.getValue().firstShot = null;
            for (CellState c : e.getValue().cells.values()) {
                c.set(c.cellGen() + 1, true);
                n++;
            }
        }
        return n;
    }

    /** Memory-active cells (gen 1/2 or tainted) in a world; used for the 1024/world cap without SQL. */
    public synchronized int activeCellCount(UUID worldUuid) {
        int n = 0;
        for (Map.Entry<ChunkKey, ChunkState> e : chunks.entrySet()) {
            if (!e.getKey().worldUuid().equals(worldUuid)) {
                continue;
            }
            for (CellState c : e.getValue().cells.values()) {
                if (c.cellGen() != 0 || c.tainted()) {
                    n++;
                }
            }
        }
        return n;
    }

    public synchronized int trackedChunkCount(UUID worldUuid) {
        int n = 0;
        for (ChunkKey k : chunks.keySet()) {
            if (k.worldUuid().equals(worldUuid)) {
                n++;
            }
        }
        return n;
    }

    private void evictOverflow(UUID worldUuid) {
        // counts only this world's chunks; evict eldest (access-order LRU iteration) fail-closed
        int count = 0;
        for (ChunkKey k : chunks.keySet()) {
            if (k.worldUuid().equals(worldUuid)) {
                count++;
            }
        }
        while (count > MAX_CHUNKS_PER_WORLD) {
            ChunkKey eldest = null;
            for (ChunkKey k : chunks.keySet()) {
                if (k.worldUuid().equals(worldUuid)) {
                    eldest = k;
                    break;
                }
            }
            if (eldest == null) {
                return;
            }
            chunks.remove(eldest);
            count--;
        }
    }
}

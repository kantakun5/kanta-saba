package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChunkSealTrackerTest {

    private static ChunkSealTracker.CellKey cell(UUID w, int x, int y, int z) {
        return new ChunkSealTracker.CellKey(w, x, y, z);
    }

    private static void loadNine(ChunkSealTracker t, UUID w, int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                t.onChunkLoad(w, cx + dx, cz + dz, true);
            }
        }
    }

    @Test
    void sealRequiresNineNewChunksAndIdenticalReshoot() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        Map<ChunkSealTracker.CellKey, String> shot = Map.of(cell(w, 0, 64, 0), "minecraft:stone");
        // center only: no 3x3 yet
        t.onChunkLoad(w, 0, 0, true);
        assertTrue(t.recordFirstShot(w, 0, 0, shot, 100));
        assertFalse(t.trySeal(w, 0, 0, shot, 101));
        loadNine(t, w, 0, 0);
        assertTrue(t.trySeal(w, 0, 0, shot, 102));
        // pending until the durable seal write confirms: capture must stay forbidden
        assertFalse(t.isSealed(w, 0, 0));
        assertTrue(t.isPendingSeal(w, 0, 0));
        assertEquals(1, t.pendingSeals().size());
        assertTrue(t.confirmSealDurable(w, 0, 0));
        assertTrue(t.isSealed(w, 0, 0));
        assertFalse(t.isPendingSeal(w, 0, 0));
        // sealed cell starts cell_gen=0 / tainted=false
        assertTrue(t.isCleanForCapture(cell(w, 0, 64, 0)));
    }

    @Test
    void differingReshootDiscards() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        loadNine(t, w, 0, 0);
        var a = cell(w, 1, 64, 1);
        assertTrue(t.recordFirstShot(w, 0, 0, Map.of(a, "minecraft:stone"), 0));
        assertFalse(t.trySeal(w, 0, 0, Map.of(a, "minecraft:dirt"), 1));
        assertFalse(t.isSealed(w, 0, 0));
    }

    @Test
    void firstShotExpiresAfter200Ticks() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        loadNine(t, w, 0, 0);
        var a = cell(w, 1, 64, 1);
        assertTrue(t.recordFirstShot(w, 0, 0, Map.of(a, "minecraft:stone"), 1000));
        assertEquals(1, t.pruneExpiredFirstShots(1201));
        assertFalse(t.trySeal(w, 0, 0, Map.of(a, "minecraft:stone"), 1201));
    }

    @Test
    void nonNewNeighborInvalidatesPendingSeal() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        var a = cell(w, 1, 64, 1);
        // Generate the 3x3 as new chunks EXCEPT (1,0): it arrives later as a chunk that was
        // never generated this boot (pre-existing), so the frontier invalidation must fire.
        // (A same-boot generated chunk reloading as non-new is NOT invalidated; see
        // generatedChunkReloadAsNonNewRestoresPassedWithoutInvalidatingNeighbor.)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!(dx == 1 && dz == 0)) {
                    t.onChunkLoad(w, dx, dz, true);
                }
            }
        }
        assertTrue(t.recordFirstShot(w, 0, 0, Map.of(a, "minecraft:stone"), 0));
        t.onChunkLoad(w, 1, 0, false);
        assertFalse(t.hasPassedNewChunk(w, 1, 0));
        assertFalse(t.hasFirstShot(w, 0, 0));
        assertFalse(t.trySeal(w, 0, 0, Map.of(a, "minecraft:stone"), 1));
    }

    @Test
    void cellGenSelfTransitionsAndTaintIsolation() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        t.initCell(cell(w, 0, 64, 0));
        var c = cell(w, 0, 64, 0);
        assertTrue(t.isCleanForCapture(c));
        // 0 -> 1 (tainted unchanged == false)
        assertTrue(t.selfRemoveTransition(c));
        assertEquals(1, t.cellState(c).cellGen());
        assertFalse(t.cellState(c).tainted());
        assertTrue(t.isCleanForRestore(c, 1));
        assertFalse(t.isCleanForCapture(c));
        // 1 -> 2
        assertTrue(t.selfRestoreTransition(c));
        assertEquals(2, t.cellState(c).cellGen());
        // verified reinitialize -> 0 / tainted=0 (capture-eligible again)
        assertTrue(t.reinitializeAfterRestore(c));
        assertEquals(0, t.cellState(c).cellGen());
        assertFalse(t.cellState(c).tainted());
        assertTrue(t.isCleanForCapture(c));

        // external mutation: gen++ + irreversible taint; self transitions no longer clean
        var d = cell(w, 5, 64, 5);
        t.initCell(d);
        assertTrue(t.externalMutation(d));
        assertEquals(1, t.cellState(d).cellGen());
        assertTrue(t.cellState(d).tainted());
        assertFalse(t.isCleanForCapture(d));
        assertFalse(t.isCleanForRestore(d, 1));
        // a second external bump stays tainted (irreversible)
        t.externalMutation(d);
        assertTrue(t.cellState(d).tainted());
        assertEquals(2, t.cellState(d).cellGen());
    }

    @Test
    void sealRequiresGenuinelyNewChunksNotAnyLoad() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        var a = cell(w, 0, 64, 0);
        // all 9 chunks loaded, but NOT as new chunks -> hasPassedNewChunk stays false
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                t.onChunkLoad(w, dx, dz, false);
            }
        }
        assertFalse(t.hasPassedNewChunk(w, 0, 0));
        // non-new neighbor loads also invalidate the frontier first shot (existing 3x3 rule)
        assertFalse(t.recordFirstShot(w, 0, 0, Map.of(a, "minecraft:stone"), 0));
        assertFalse(t.trySeal(w, 0, 0, Map.of(a, "minecraft:stone"), 1));
        assertFalse(t.isPendingSeal(w, 0, 0));
        // discard-pending path: a matching reshoot after a real new-chunk load can pend, then discard
        var t2 = new ChunkSealTracker(1);
        loadNine(t2, w, 0, 0);
        assertTrue(t2.hasPassedNewChunk(w, 0, 0));
        assertTrue(t2.recordFirstShot(w, 0, 0, Map.of(a, "minecraft:stone"), 0));
        assertTrue(t2.trySeal(w, 0, 0, Map.of(a, "minecraft:stone"), 1));
        assertTrue(t2.discardPendingSeal(w, 0, 0));
        assertFalse(t2.isSealed(w, 0, 0));
        assertFalse(t2.isPendingSeal(w, 0, 0));
        assertFalse(t2.confirmSealDurable(w, 0, 0));
    }

    @Test
    void forgetCellReleasesActiveBudget() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        var a = cell(w, 0, 64, 0);
        t.initCell(a);
        t.selfRemoveTransition(a);
        assertEquals(1, t.activeCellCount(w));
        assertTrue(t.forgetCell(a));
        assertEquals(0, t.activeCellCount(w));
    }

    @Test
    void unloadDiscardsAndSessionSeqIncrements() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        assertEquals(1, t.onChunkLoad(w, 3, 4, true));
        assertEquals(2, t.onChunkLoad(w, 3, 4, true));
        t.initCell(cell(w, 48, 64, 64));
        t.onChunkUnload(w, 3, 4);
        assertEquals(-1, t.sessionSeq(w, 3, 4));
        assertFalse(t.isSealed(w, 3, 4));
    }

    @Test
    void activeCountTracksRemovedCells() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        var a = cell(w, 0, 64, 0);
        var b = cell(w, 1, 64, 0);
        t.initCell(a);
        t.initCell(b);
        assertEquals(0, t.activeCellCount(w));
        t.selfRemoveTransition(a);
        assertEquals(1, t.activeCellCount(w));
        t.externalMutation(b);
        assertEquals(2, t.activeCellCount(w));
    }

    @Test
    void passedTickAnchorsFirstNewLoadOnly() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        assertEquals(-1L, t.passedNewChunkTick(w, 0, 0));
        t.onChunkLoad(w, 0, 0, true, 1000L);
        assertEquals(1000L, t.passedNewChunkTick(w, 0, 0));
        // Later loads (new or not) never refresh the generation anchor.
        t.onChunkLoad(w, 0, 0, true, 1500L);
        assertEquals(1000L, t.passedNewChunkTick(w, 0, 0));
        t.onChunkLoad(w, 0, 0, false, 1600L);
        assertEquals(1000L, t.passedNewChunkTick(w, 0, 0));
        // A non-new load neither passes nor anchors.
        t.onChunkLoad(w, 5, 5, false, 2000L);
        assertFalse(t.hasPassedNewChunk(w, 5, 5));
        assertEquals(-1L, t.passedNewChunkTick(w, 5, 5));
        // The tick-less overload passes but leaves the anchor unknown.
        t.onChunkLoad(w, 9, 9, true);
        assertTrue(t.hasPassedNewChunk(w, 9, 9));
        assertEquals(-1L, t.passedNewChunkTick(w, 9, 9));
        // Unload forgets the anchor.
        t.onChunkUnload(w, 0, 0);
        assertEquals(-1L, t.passedNewChunkTick(w, 0, 0));
    }

    @Test
    void deferredFirstShotAfterStaggeredNeighborLoadsSeals() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        var a = cell(w, 1, 64, 1);
        Map<ChunkSealTracker.CellKey, String> shot = Map.of(a, "minecraft:stone");
        // Radial generation (Gate 3 bug): the center passes its new-chunk load first; its
        // 3x3 neighbors only trickle in over the following ticks. The first shot is taken
        // late — once the 3x3 is complete — not at the center's own load event.
        t.onChunkLoad(w, 0, 0, true, 100L);
        assertFalse(t.hasFirstShot(w, 0, 0));
        assertFalse(t.trySeal(w, 0, 0, shot, 101L));
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                t.onChunkLoad(w, dx, dz, true, 250L);
            }
        }
        assertEquals(100L, t.passedNewChunkTick(w, 0, 0));
        assertTrue(t.recordFirstShot(w, 0, 0, shot, 260L));
        assertTrue(t.hasFirstShot(w, 0, 0));
        assertTrue(t.trySeal(w, 0, 0, shot, 261L));
        assertTrue(t.isPendingSeal(w, 0, 0));
        assertFalse(t.hasFirstShot(w, 0, 0));
        assertTrue(t.confirmSealDurable(w, 0, 0));
        assertTrue(t.isSealed(w, 0, 0));

        // A mismatched second shot discards the held first shot.
        var t2 = new ChunkSealTracker(1);
        loadNine(t2, w, 0, 0);
        assertTrue(t2.recordFirstShot(w, 0, 0, shot, 0L));
        assertTrue(t2.hasFirstShot(w, 0, 0));
        assertFalse(t2.trySeal(w, 0, 0, Map.of(a, "minecraft:dirt"), 1L));
        assertFalse(t2.hasFirstShot(w, 0, 0));
        assertFalse(t2.isSealed(w, 0, 0));
    }

    @Test
    void generatedChunkReloadAsNonNewRestoresPassedWithoutInvalidatingNeighbor() {
        UUID w = UUID.randomUUID();
        var t = new ChunkSealTracker(1);
        var a = cell(w, 1, 64, 1);
        Map<ChunkSealTracker.CellKey, String> shot = Map.of(a, "minecraft:stone");
        // Generate a 4x3 area (all isNew) so center (0,0) and neighbor (1,0) each have their
        // full 3x3 generated this boot.
        for (int cx = -1; cx <= 2; cx++) {
            for (int cz = -1; cz <= 1; cz++) {
                t.onChunkLoad(w, cx, cz, true, 100L);
            }
        }
        assertTrue(t.recordFirstShot(w, 1, 0, shot, 110L));
        // Paper reload pattern (Gate 3): the generated center briefly unloads, then reloads
        // from disk with isNew=false. It must not be misread as a pre-existing neighbor.
        t.onChunkUnload(w, 0, 0);
        assertFalse(t.hasPassedNewChunk(w, 0, 0));
        t.onChunkLoad(w, 0, 0, false, 120L);
        // Generation facts restored from the same-boot record; neighbor first shot untouched.
        assertTrue(t.hasPassedNewChunk(w, 0, 0));
        assertEquals(100L, t.passedNewChunkTick(w, 0, 0));
        assertTrue(t.hasFirstShot(w, 1, 0));
        assertTrue(t.trySeal(w, 1, 0, shot, 121L));
        assertTrue(t.isPendingSeal(w, 1, 0));
    }
}

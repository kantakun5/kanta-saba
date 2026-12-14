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
        loadNine(t, w, 0, 0);
        var a = cell(w, 1, 64, 1);
        assertTrue(t.recordFirstShot(w, 0, 0, Map.of(a, "minecraft:stone"), 0));
        t.onChunkLoad(w, 1, 0, false);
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
}

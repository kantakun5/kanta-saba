package dev.fugu.qol.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerBedStoreTest {

    @TempDir Path tempDir;

    private QolDatabase db;
    private PlayerBedStore store;
    private final UUID player = UUID.randomUUID();
    private final String world = UUID.randomUUID().toString();

    @BeforeEach
    void openDb() throws Exception {
        db = new QolDatabase(tempDir.resolve("beds.db"));
        db.open();
        store = new PlayerBedStore(db);
    }

    @AfterEach
    void closeDb() {
        if (db != null) {
            db.onDisable(false);
        }
    }

    private long record(int x, long nowMs) throws Exception {
        return store.recordBed(player, world, x, 64, 0, nowMs).get(5, TimeUnit.SECONDS);
    }

    @Test
    void emptyHistoryAndGate() throws Exception {
        assertEquals(0L, store.latestBedGen(player).get(5, TimeUnit.SECONDS));
        assertTrue(store.listBeds(player).get(5, TimeUnit.SECONDS).isEmpty());
        assertEquals(0L, store.pendingBedWrites());
        assertTrue(store.isWriteGateOpen());
    }

    @Test
    void generationsAreMonotonicAndNewestFirst() throws Exception {
        assertEquals(1L, record(0, 100L));
        assertEquals(2L, record(10, 200L));
        assertEquals(3L, record(20, 300L));
        List<PlayerBedStore.BedRow> beds = store.listBeds(player).get(5, TimeUnit.SECONDS);
        assertEquals(List.of(20, 10, 0), beds.stream().map(PlayerBedStore.BedRow::x).toList());
        assertEquals(List.of(3L, 2L, 1L), beds.stream().map(PlayerBedStore.BedRow::bedGen).toList());
        assertEquals(0L, store.pendingBedWrites());
    }

    @Test
    void duplicateCoordinatePromotesInsteadOfDuplicating() throws Exception {
        record(0, 100L);
        record(10, 200L);
        assertEquals(3L, record(0, 300L));
        List<PlayerBedStore.BedRow> beds = store.listBeds(player).get(5, TimeUnit.SECONDS);
        assertEquals(2, beds.size());
        assertEquals(0, beds.get(0).x());
        assertEquals(3L, beds.get(0).bedGen());
    }

    @Test
    void sixthBedEvictsSingleOldestAtomically() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertEquals(i + 1L, record(i * 10, 100L * (i + 1)));
        }
        assertEquals(6L, record(99, 600L));
        List<PlayerBedStore.BedRow> beds = store.listBeds(player).get(5, TimeUnit.SECONDS);
        assertEquals(PlayerBedStore.MAX_BEDS, beds.size());
        assertEquals(99, beds.get(0).x());
        assertFalse(beds.stream().anyMatch(b -> b.bedGen() == 1L), "oldest gen 1 must be evicted");
        assertEquals(6L, store.latestBedGen(player).get(5, TimeUnit.SECONDS));
    }

    @Test
    void strictCasRejectsStaleGeneration() throws Exception {
        assertEquals(
                1L,
                store.recordBedCas(player, world, 0, 64, 0, 0L, 100L).get(5, TimeUnit.SECONDS));
        // Same expectation again: generation already moved -> -1 and no new row.
        assertEquals(
                -1L,
                store.recordBedCas(player, world, 10, 64, 0, 0L, 200L).get(5, TimeUnit.SECONDS));
        assertEquals(1, store.listBeds(player).get(5, TimeUnit.SECONDS).size());
        assertEquals(
                2L,
                store.recordBedCas(player, world, 10, 64, 0, 1L, 300L).get(5, TimeUnit.SECONDS));
        assertEquals(2L, store.latestBedGen(player).get(5, TimeUnit.SECONDS));
    }

    @Test
    void deleteByGenerationKeepsMetaMonotonic() throws Exception {
        record(0, 100L);
        record(10, 200L);
        assertFalse(store.deleteBed(player, 99L).get(5, TimeUnit.SECONDS));
        assertTrue(store.deleteBed(player, 2L).get(5, TimeUnit.SECONDS));
        assertEquals(1, store.listBeds(player).get(5, TimeUnit.SECONDS).size());
        assertEquals(2L, store.latestBedGen(player).get(5, TimeUnit.SECONDS));
        assertEquals(3L, record(20, 300L));
    }

    @Test
    void pendingWritesReturnToZeroAfterDeleteAndRejectedSubmit() throws Exception {
        record(0, 100L);
        assertTrue(store.deleteBed(player, 1L).get(5, TimeUnit.SECONDS));
        assertEquals(0L, store.pendingBedWrites(), "deleteBed is a counted bed write");

        // A DB that was never opened rejects submissions: pending count must not leak.
        var closedDb = new QolDatabase(tempDir.resolve("closed.db"));
        var closedStore = new PlayerBedStore(closedDb);
        var recordFuture = closedStore.recordBed(player, world, 0, 64, 0, 100L);
        org.junit.jupiter.api.Assertions.assertThrows(
                ExecutionException.class, () -> recordFuture.get(5, TimeUnit.SECONDS));
        assertEquals(0L, closedStore.pendingBedWrites());
        var deleteFuture = closedStore.deleteBed(player, 1L);
        org.junit.jupiter.api.Assertions.assertThrows(
                ExecutionException.class, () -> deleteFuture.get(5, TimeUnit.SECONDS));
        assertEquals(0L, closedStore.pendingBedWrites());
    }

    @Test
    void gatePredicateIsFailClosed() {
        assertTrue(PlayerBedStore.gateOpen(0L, QolDatabase.DbHealth.HEALTHY));
        assertFalse(PlayerBedStore.gateOpen(1L, QolDatabase.DbHealth.HEALTHY));
        assertFalse(PlayerBedStore.gateOpen(0L, QolDatabase.DbHealth.DEGRADED));
        assertFalse(PlayerBedStore.gateOpen(0L, QolDatabase.DbHealth.CLOSED));
        assertFalse(PlayerBedStore.gateOpen(0L, null));
    }
}

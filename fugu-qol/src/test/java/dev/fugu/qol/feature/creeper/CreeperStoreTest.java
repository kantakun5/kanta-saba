package dev.fugu.qol.feature.creeper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CreeperStoreTest {

    @TempDir Path tempDir;

    private static ChunkSealTracker.CellKey cell(UUID w, int x, int y, int z) {
        return new ChunkSealTracker.CellKey(w, x, y, z);
    }

    private CreeperStore openStore(String name) throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve(name));
        db.open();
        return new CreeperStore(db);
    }

    @Test
    void sealPersistsAndCapsEnforced() throws Exception {
        var store = openStore("seal.db");
        try {
            UUID w = UUID.randomUUID();
            Map<ChunkSealTracker.CellKey, String> map = new HashMap<>();
            map.put(cell(w, 0, 64, 0), "minecraft:stone");
            map.put(cell(w, 1, 65, 0), "minecraft:dirt");
            store.sealChunkTx(w, 0, 0, 1, 7, map, 1000).get(5, TimeUnit.SECONDS);
            String row =
                    store.database()
                            .querySync(
                                    conn -> {
                                        try (var ps =
                                                        conn.prepareStatement(
                                                                "SELECT origin_boot_gen || ':' || origin_world_epoch || ':' || cell_count FROM creeper_chunk_provenance WHERE world_uuid=? AND chunk_x=0 AND chunk_z=0")) {
                                            ps.setString(1, w.toString());
                                            try (var rs = ps.executeQuery()) {
                                                return rs.next() ? rs.getString(1) : null;
                                            }
                                        }
                                    });
            assertEquals("1:7:2", row);

            // 2049 cells exceed the old 2048 cap but are within the current 4096 cap: accepted.
            Map<ChunkSealTracker.CellKey, String> aboveOldCap = new HashMap<>();
            for (int i = 0; i < 2049; i++) {
                aboveOldCap.put(cell(w, i, 64, 0), "minecraft:stone");
            }
            store.sealChunkTx(w, 1, 0, 1, 7, aboveOldCap, 2000).get(5, TimeUnit.SECONDS);

            // 4097 cells exceed the current 4096 cap: rejected with the updated cap message.
            Map<ChunkSealTracker.CellKey, String> tooMany = new HashMap<>();
            for (int i = 0; i < 4097; i++) {
                tooMany.put(cell(w, i, 64, 0), "minecraft:stone");
            }
            ExecutionException ex =
                    assertThrows(
                            ExecutionException.class,
                            () ->
                                    store.sealChunkTx(w, 2, 0, 1, 7, tooMany, 3000)
                                            .get(5, TimeUnit.SECONDS));
            assertTrue(
                    ex.getCause() != null
                            && ex.getCause().getMessage() != null
                            && ex.getCause().getMessage().contains("cap 4096"),
                    String.valueOf(ex.getCause()));
        } finally {
            store.database().onDisable(false);
        }
    }

    @Test
    void captureLifecycleCellGenTransitions() throws Exception {
        var store = openStore("life.db");
        try {
            UUID w = UUID.randomUUID();
            store.incrementWorldEpochsTx(List.of(w), 100).get(5, TimeUnit.SECONDS);
            assertEquals(1L, store.worldEpoch(w).get(5, TimeUnit.SECONDS));
            store.incrementWorldEpochsTx(List.of(w), 200).get(5, TimeUnit.SECONDS);
            assertEquals(2L, store.worldEpoch(w).get(5, TimeUnit.SECONDS));

            var c1 = new CreeperRestorePlanner.Candidate(cell(w, 0, 64, 0), "minecraft:stone", true, true);
            var c2 = new CreeperRestorePlanner.Candidate(cell(w, 1, 64, 0), "minecraft:dirt", true, true);
            store.insertCaptureTx("op-cap", "creeper:op-cap", "world", 1, 2, w, List.of(c1, c2), List.of(cell(w, 0, 64, 1)), 3, 5000, 1000)
                    .get(5, TimeUnit.SECONDS);

            var cells = store.loadCellsOfOp("op-cap").get(5, TimeUnit.SECONDS);
            assertEquals(2, cells.size());
            assertEquals("RESERVED", cells.get(0).status());
            assertEquals(0, cells.get(0).captureCellGen());
            assertEquals(null, cells.get(0).removedCellGen());
            assertEquals(null, cells.get(0).restoredCellGen());
            assertEquals(2, store.activeCellCount(w).get(5, TimeUnit.SECONDS));

            // point 4: SELF_REMOVED + removed_cell_gen=1 + LIVE_APPLIED
            int selfRemoved =
                    store.markSelfRemovedTx("op-cap", List.of(c1.coord(), c2.coord()), 2000).get(5, TimeUnit.SECONDS);
            assertEquals(2, selfRemoved);
            cells = store.loadCellsOfOp("op-cap").get(5, TimeUnit.SECONDS);
            assertEquals("SELF_REMOVED", cells.get(0).status());
            assertEquals(1, cells.get(0).removedCellGen());

            // point 5: RESTORING CAS; point 6: RESTORED + restored_cell_gen=2
            String cellOpId = cells.get(0).cellOpId();
            assertEquals(1, store.markRestoringTx(cellOpId, 3000).get(5, TimeUnit.SECONDS));
            assertEquals(1, store.markRestoredTx(cellOpId, 4000).get(5, TimeUnit.SECONDS));
            cells = store.loadCellsOfOp("op-cap").get(5, TimeUnit.SECONDS);
            assertEquals("RESTORED", cells.get(0).status());
            assertEquals(2, cells.get(0).restoredCellGen());

            // second cell skipped, then batch commits (all terminal)
            String cell2 = cells.get(1).cellOpId();
            assertEquals(1, store.skipCellTx(cell2, "SKIPPED_CONFLICT", 4500).get(5, TimeUnit.SECONDS));
            assertEquals(1, store.commitBatchIfCompleteTx("op-cap", 5000).get(5, TimeUnit.SECONDS));
            String status =
                    store.database()
                            .querySync(
                                    conn -> {
                                        try (var ps = conn.prepareStatement("SELECT status || ':' || world_entity_state FROM qol_ops WHERE op_id='op-cap'");
                                                var rs = ps.executeQuery()) {
                                            return rs.next() ? rs.getString(1) : null;
                                        }
                                    });
            assertEquals("COMMITTED:VERIFIED", status);
            assertEquals(
                    "[{\"x\":0,\"y\":64,\"z\":1}]",
                    store.loadBatch("op-cap").get(5, TimeUnit.SECONDS).orElseThrow().coExplodedJson());
        } finally {
            store.database().onDisable(false);
        }
    }

    @Test
    void partialUniqueRejectsDoubleCaptureInSameBatchState() throws Exception {
        var store = openStore("dup.db");
        try {
            UUID w = UUID.randomUUID();
            var c1 = new CreeperRestorePlanner.Candidate(cell(w, 0, 64, 0), "minecraft:stone", true, true);
            store.insertCaptureTx("op-a", "creeper:op-a", "world", 1, 0, w, List.of(c1), List.of(), 1, 5000, 1000)
                    .get(5, TimeUnit.SECONDS);
            // same active coord in another batch must violate idx_creeper_active_cell
            assertThrows(
                    ExecutionException.class,
                    () ->
                            store.insertCaptureTx("op-b", "creeper:op-b", "world", 1, 0, w, List.of(c1), List.of(), 1, 5000, 1100)
                                    .get(5, TimeUnit.SECONDS));
        } finally {
            store.database().onDisable(false);
        }
    }

    @Test
    void pass1AbortIsTerminal() throws Exception {
        var store = openStore("fail.db");
        try {
            UUID w = UUID.randomUUID();
            var c1 = new CreeperRestorePlanner.Candidate(cell(w, 0, 64, 0), "minecraft:stone", true, true);
            store.insertCaptureTx("op-f", "creeper:op-f", "world", 1, 0, w, List.of(c1), List.of(), 1, 5000, 1000)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, store.failBatchTx("op-f", 2000).get(5, TimeUnit.SECONDS));
            var cells = store.loadCellsOfOp("op-f").get(5, TimeUnit.SECONDS);
            assertEquals("SKIPPED_CONFLICT", cells.get(0).status());
            String state =
                    store.database()
                            .querySync(
                                    conn -> {
                                        try (var ps =
                                                        conn.prepareStatement(
                                                                "SELECT status || ':' || player_dat_state || ':' || world_entity_state FROM qol_ops WHERE op_id='op-f'");
                                                var rs = ps.executeQuery()) {
                                            return rs.next() ? rs.getString(1) : null;
                                        }
                                    });
            assertEquals("FAILED_ROLLED_BACK:NOT_APPLICABLE:NOT_APPLICABLE", state);
            assertTrue(store.loadCellsOfOp("op-f").get(5, TimeUnit.SECONDS).size() == 1);
            assertNotNull(store.loadBatch("op-f").get(5, TimeUnit.SECONDS));
        } finally {
            store.database().onDisable(false);
        }
    }
}

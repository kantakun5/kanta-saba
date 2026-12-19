package dev.fugu.qol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QolDatabaseTest {

    @TempDir Path tempDir;

    private QolDatabase open(Path file) throws Exception {
        QolDatabase db = new QolDatabase(file);
        db.open();
        return db;
    }

    private static void insertOp(QolDatabase db, String opId, String status) throws Exception {
        db.submit(
                        conn -> {
                            try (var ps =
                                    conn.prepareStatement(
                                            "INSERT INTO qol_ops(op_id, op_type, actor_uuid, target_key, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state, status, created_ms, updated_ms) VALUES (?, 'ANVIL_REPAIR', 'u', 'k', 1, 1, 1, 'PENDING', 'PENDING', ?, 1, 1)")) {
                                ps.setString(1, opId);
                                ps.setString(2, status);
                                ps.executeUpdate();
                            }
                        })
                .get(5, TimeUnit.SECONDS);
    }

    /** Inserts an op with explicit status / .dat state (for isolating single Step-3 blockers). */
    private static void insertOpWithDatState(QolDatabase db, String opId, String status, String playerDatState)
            throws Exception {
        db.submit(
                        conn -> {
                            try (var ps =
                                    conn.prepareStatement(
                                            "INSERT INTO qol_ops(op_id, op_type, actor_uuid, target_key, coord_op_gen, op_gen, boot_gen, player_dat_state, world_entity_state, status, created_ms, updated_ms) VALUES (?, 'ANVIL_REPAIR', 'u', 'k', 1, 1, 1, ?, 'NOT_APPLICABLE', ?, 1, 1)")) {
                                ps.setString(1, opId);
                                ps.setString(2, playerDatState);
                                ps.setString(3, status);
                                ps.executeUpdate();
                            }
                        })
                .get(5, TimeUnit.SECONDS);
    }

    /** A fully settled op that by itself never blocks the Step-3 clean conditions. */
    private static void insertSettledOp(QolDatabase db, String opId) throws Exception {
        insertOpWithDatState(db, opId, "COMMITTED", "NOT_APPLICABLE");
    }

    private static void insertConcreteMixOp(QolDatabase db, String opId, String dropState) throws Exception {
        db.submit(
                        conn -> {
                            try (var ps =
                                    conn.prepareStatement(
                                            "INSERT INTO concrete_mix_ops(op_id, mode, cauldron_world_uuid, cauldron_x, cauldron_y, cauldron_z, before_water_level, after_water_level, source_owner_uuid, source_material, source_before_count, consumed_count, inv_added_count, dropped_count, remaining_world_count, result_material, drop_state) VALUES (?, 'RIGHT_CLICK', 'w', 1, 64, 2, 3, 2, 'u', 'COAL', 1, 1, 0, 1, 0, 'WHITE_CONCRETE_POWDER', ?)")) {
                                ps.setString(1, opId);
                                ps.setString(2, dropState);
                                ps.executeUpdate();
                            }
                        })
                .get(5, TimeUnit.SECONDS);
    }

    @Test
    void pragmasAndSchema() throws Exception {
        Path file = tempDir.resolve("qol.db");
        QolDatabase db = open(file);
        try {
            assertEquals("wal", db.journalMode().toLowerCase(java.util.Locale.ROOT));
            assertEquals(2, db.synchronousMode(), "synchronous=FULL (2)");
            assertEquals(5000, db.busyTimeoutMs());
            assertTrue(db.foreignKeysEnabled());
            assertEquals(1, db.userVersion());
            Set<String> tables = db.tableNames();
            Set<String> expected =
                    Set.of(
                            "runtime_meta",
                            "qol_ops",
                            "concrete_mix_ops",
                            "concrete_mix_drop_events",
                            "qol_ops_audit",
                            "creeper_chunk_provenance",
                            "creeper_explosion_batches",
                            "creeper_restore_cells",
                            "qol_world_epochs",
                            "chunk_loaders",
                            "pending_loader_returns",
                            "dragon_encounters",
                            "dragon_damage_hits",
                            "dragon_crystal_breaks",
                            "dragon_payouts",
                            "player_prefs",
                            "player_beds",
                            "player_bed_meta");
            assertEquals(18, expected.size());
            assertEquals(expected, tables, "canonical schema must match exactly (no mirror/shorthand tables)");
            assertEquals(1L, db.bootGen());
            assertTrue(db.bootId() != null && !db.bootId().isBlank());
            assertFalse(db.previousCleanShutdown());
            assertTrue(db.sqliteCodeSource().contains("sqlite"), db.sqliteCodeSource());
            assertTrue(db.sqliteCodeSource().contains("#sha256="), db.sqliteCodeSource());
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void checkConstraintsRejectInvalidRows() throws Exception {
        Path file = tempDir.resolve("checks.db");
        QolDatabase db = open(file);
        try {
            insertOp(db, "op-ok", "APPLYING");
            // Invalid status must be rejected by the CHECK constraint.
            assertThrows(ExecutionException.class, () -> insertOp(db, "op-bad", "NOT_A_STATUS"));

            // chunk_loaders: ACTIVE with remaining_ms=0 violates the state/fuel CHECK.
            var badLoader =
                    db.submit(
                            conn -> {
                                try (Statement st = conn.createStatement()) {
                                    st.execute(
                                            "INSERT INTO chunk_loaders(loader_id, owner_uuid, world_uuid, world_folder_relpath, chunk_x, chunk_z, block_x, block_y, block_z, status, remaining_ms, runtime_gen, checkpoint_seq, created_ms, updated_ms) VALUES ('l1','o','w','world',0,0,0,64,0,'ACTIVE',0,1,0,1,1)");
                                }
                            });
            assertThrows(ExecutionException.class, () -> badLoader.get(5, TimeUnit.SECONDS));

            // player_beds UNIQUE(player, world, coords)
            db.submit(
                            conn -> {
                                try (Statement st = conn.createStatement()) {
                                    st.execute(
                                            "INSERT INTO player_beds(player_uuid, world_uuid, x, y, z, updated_ms, bed_gen) VALUES ('p','w',1,2,3,1,1)");
                                }
                            })
                    .get(5, TimeUnit.SECONDS);
            var dupBed =
                    db.submit(
                            conn -> {
                                try (Statement st = conn.createStatement()) {
                                    st.execute(
                                            "INSERT INTO player_beds(player_uuid, world_uuid, x, y, z, updated_ms, bed_gen) VALUES ('p','w',1,2,3,2,2)");
                                }
                            });
            assertThrows(ExecutionException.class, () -> dupBed.get(5, TimeUnit.SECONDS));
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void bootIdentityPersistsAndCleanShutdownIsRecorded() throws Exception {
        Path file = tempDir.resolve("boot.db");
        String firstBootId;
        QolDatabase first = open(file);
        try {
            firstBootId = first.bootId();
            assertEquals(1L, first.bootGen());
        } finally {
            // Clean marker ONLY via the onDisable(true) path (no public bypass API exists):
            // Step-3 conditions pass on this fresh DB, so boot 1 must be recorded clean.
            first.onDisable(true);
        }

        QolDatabase second = open(file);
        try {
            assertEquals(2L, second.bootGen());
            assertEquals(1L, second.previousBootGen());
            assertTrue(second.previousCleanShutdown());
            assertNotEquals(firstBootId, second.bootId());
        } finally {
            second.onDisable(false);
        }

        // Third boot without a clean marker on the second: previousCleanShutdown must be false.
        QolDatabase third = open(file);
        try {
            assertEquals(3L, third.bootGen());
            assertFalse(third.previousCleanShutdown());
        } finally {
            third.onDisable(true); // exercises the internal clean-mark + bounded stop path
        }
        QolDatabase fourth = open(file);
        try {
            assertTrue(fourth.previousCleanShutdown());
            assertEquals(4L, fourth.bootGen());
        } finally {
            fourth.onDisable(false);
        }
    }

    @Test
    void boundedQueueRejectsBeyondCapacityAndMetricsAdvance() throws Exception {
        Path file = tempDir.resolve("queue.db");
        QolDatabase db = open(file);
        CountDownLatch writerBusy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            var blocking =
                    db.submit(
                            conn -> {
                                writerBusy.countDown();
                                // Hold the single writer thread so the queue actually fills.
                                if (!release.await(10, TimeUnit.SECONDS)) {
                                    throw new IllegalStateException("test latch timeout");
                                }
                            });
            assertTrue(writerBusy.await(5, TimeUnit.SECONDS));
            List<Future<?>> queued = new ArrayList<>();
            for (int i = 0; i < QolDatabase.QUEUE_CAPACITY; i++) {
                queued.add(db.submit(conn -> {}));
            }
            var overflow = db.submit(conn -> {});
            assertTrue(overflow.isCompletedExceptionally(), "512-deep queue must reject fail-closed");
            assertEquals(QolDatabase.DbHealth.DEGRADED, db.dbHealth());
            release.countDown();
            blocking.get(10, TimeUnit.SECONDS);
            for (Future<?> f : queued) {
                f.get(10, TimeUnit.SECONDS);
            }
            assertTrue(db.txCount() > 0);
            assertTrue(db.metrics().txCount() > 0);
            assertTrue(db.metrics().writeMaxMs() >= 0);
            assertEquals(db.metrics().writeP95Ms(), db.metrics().txP95Ms(), 0.0001);
        } finally {
            release.countDown();
            db.onDisable(false);
        }
    }

    private static void createRawDb(Path file, int userVersion, String ddl) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                Statement st = conn.createStatement()) {
            if (ddl != null) {
                st.execute(ddl);
            }
            st.execute("PRAGMA user_version=" + userVersion);
        }
    }

    private static int readRawUserVersion(Path file) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                Statement st = conn.createStatement();
                var rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    @Test
    void existingUserVersion99IsRejectedAndFailedOpenDoesNotStick() throws Exception {
        Path file = tempDir.resolve("uv99.db");
        createRawDb(file, 99, null);
        QolDatabase db = new QolDatabase(file);
        try {
            assertThrows(Exception.class, db::open);
            // opened must have been reset: a second open honestly fails again instead of returning.
            assertThrows(Exception.class, db::open);
            assertTrue(db.submit(conn -> {}).isCompletedExceptionally(), "submit after failed open must reject");
            assertEquals(99, readRawUserVersion(file), "existing user_version must never be overwritten");
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void mismatchedExistingSchemasAreRejectedFailClosed() throws Exception {
        Path v1Wrong = tempDir.resolve("v1-wrong.db");
        createRawDb(v1Wrong, 1, "CREATE TABLE bogus(x INTEGER)");
        QolDatabase db1 = new QolDatabase(v1Wrong);
        try {
            assertThrows(Exception.class, db1::open);
        } finally {
            db1.onDisable(false);
        }

        Path v0WithTables = tempDir.resolve("v0-tables.db");
        createRawDb(v0WithTables, 0, "CREATE TABLE bogus(x INTEGER)");
        QolDatabase db2 = new QolDatabase(v0WithTables);
        try {
            assertThrows(Exception.class, db2::open);
        } finally {
            db2.onDisable(false);
        }
    }

    @Test
    void submitBeforeOpenAndAfterCloseIsRejectedWithoutReopening() throws Exception {
        Path neverOpenedFile = tempDir.resolve("never-opened.db");
        QolDatabase neverOpened = new QolDatabase(neverOpenedFile);
        assertTrue(neverOpened.submit(conn -> {}).isCompletedExceptionally());
        assertTrue(neverOpened.call(conn -> null).isCompletedExceptionally());
        assertFalse(Files.exists(neverOpenedFile), "rejected submit must not create/reopen the DB file");
        neverOpened.onDisable(false);

        Path file = tempDir.resolve("after-close.db");
        QolDatabase db = open(file);
        db.onDisable(false);
        assertEquals(QolDatabase.DbHealth.CLOSED, db.dbHealth());
        assertTrue(db.submit(conn -> {}).isCompletedExceptionally(), "submit after close must reject");
        assertTrue(db.call(conn -> null).isCompletedExceptionally(), "call after close must reject");
    }

    @Test
    void applyingOpBlocksCleanShutdownMarker() throws Exception {
        Path file = tempDir.resolve("applying.db");
        QolDatabase first = open(file);
        insertOp(first, "op-applying", "APPLYING");
        first.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertFalse(second.previousCleanShutdown(), "Step-3 APPLYING!=0 must block clean_shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void dispatchingPayoutBlocksCleanShutdownMarker() throws Exception {
        Path file = tempDir.resolve("dispatching.db");
        QolDatabase first = open(file);
        insertSettledOp(first, "op-pay");
        first.submit(
                        conn -> {
                            try (Statement st = conn.createStatement()) {
                                st.execute(
                                        "INSERT INTO dragon_encounters(encounter_id, dragon_uuid, world_uuid, boot_gen, origin_verified, initial_hp, final_hp, status, started_ms, updated_ms) VALUES ('enc-1', 'drag-1', 'world-1', 1, 1, 200.0, 200.0, 'TRACKING', 1, 1)");
                                st.execute(
                                        "INSERT INTO dragon_payouts(payout_id, qol_op_id, encounter_id, rank, player_uuid, currency_id, sink_account_id, amount_minor, idempotency_key, reason, payload_hash, status, created_ms, updated_ms) VALUES ('pay-1', 'op-pay', 'enc-1', 1, 'p1', 'fugu_coin', 'sink', 300000, 'idem-1', 'test', 'hash', 'DISPATCHING', 1, 1)");
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        first.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertFalse(second.previousCleanShutdown(), "Step-3 DISPATCHING!=0 must block clean_shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void holdingUnpersistedConcreteBlocksCleanShutdownMarker() throws Exception {
        Path file = tempDir.resolve("holding.db");
        QolDatabase first = open(file);
        insertSettledOp(first, "op-mix");
        insertConcreteMixOp(first, "op-mix", "HOLDING_UNPERSISTED");
        first.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertFalse(
                    second.previousCleanShutdown(), "Step-3 HOLDING_UNPERSISTED!=0 must block clean_shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void pendingPlayerDatBlocksCleanShutdownMarker() throws Exception {
        Path file = tempDir.resolve("pending-dat.db");
        QolDatabase first = open(file);
        // LIVE_APPLIED (not APPLYING) isolates the .dat PENDING condition as the sole blocker.
        insertOpWithDatState(first, "op-dat", "LIVE_APPLIED", "PENDING");
        first.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertFalse(second.previousCleanShutdown(), "Step-3 .dat PENDING!=0 must block clean_shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void pendingDropEventBlocksCleanShutdownMarker() throws Exception {
        Path file = tempDir.resolve("pending-drop.db");
        QolDatabase first = open(file);
        insertSettledOp(first, "op-mix2");
        insertConcreteMixOp(first, "op-mix2", "NONE");
        first.submit(
                        conn -> {
                            try (Statement st = conn.createStatement()) {
                                st.execute(
                                        "INSERT INTO concrete_mix_drop_events(event_id, op_id, seq, delta_count, remaining_count, recipient_uuid, channel, recipient_save_state, created_ms) VALUES ('ev-1', 'op-mix2', 1, 1, 0, 'p1', 'VANILLA_INVENTORY', 'PENDING', 1)");
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        first.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertFalse(
                    second.previousCleanShutdown(), "Step-3 drop_event PENDING!=0 must block clean_shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void existingV1DbMissingIndexIsRejectedFailClosed() throws Exception {
        Path file = tempDir.resolve("v1-missing-index.db");
        QolDatabase first = open(file);
        first.onDisable(false);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute("DROP INDEX idx_creeper_active_cell");
        }
        QolDatabase reopened = new QolDatabase(file);
        try {
            assertThrows(Exception.class, reopened::open, "v1 DB without idx_creeper_active_cell must fail closed");
        } finally {
            reopened.onDisable(false);
        }
    }

    @Test
    void existingV1DbMissingColumnIsRejectedFailClosed() throws Exception {
        Path file = tempDir.resolve("v1-missing-column.db");
        QolDatabase first = open(file);
        first.onDisable(false);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute("ALTER TABLE dragon_payouts DROP COLUMN payload_hash");
        }
        QolDatabase reopened = new QolDatabase(file);
        try {
            assertThrows(Exception.class, reopened::open, "v1 DB without dragon_payouts.payload_hash must fail closed");
        } finally {
            reopened.onDisable(false);
        }
    }

    @Test
    void existingV1DbWithLegacy2048CheckIsMigratedTo4096AndKeepsRows() throws Exception {
        Path file = tempDir.resolve("legacy2048.db");
        QolDatabase first = open(file);
        first.submit(
                        conn -> {
                            try (var ps =
                                    conn.prepareStatement(
                                            "INSERT INTO creeper_chunk_provenance(world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms) VALUES ('world-legacy',3,4,1,7,100,?,12345)")) {
                                ps.setBytes(1, new byte[] {1, 2, 3});
                                ps.executeUpdate();
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        first.onDisable(false);

        // Recreate creeper_chunk_provenance with the legacy cell_count <= 2048 CHECK to
        // simulate a pre-fix user_version=1 database.
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute("ALTER TABLE creeper_chunk_provenance RENAME TO creeper_chunk_provenance_old");
            st.execute(
                    "CREATE TABLE creeper_chunk_provenance(world_uuid TEXT NOT NULL, chunk_x INTEGER NOT NULL, chunk_z INTEGER NOT NULL, origin_boot_gen INTEGER NOT NULL, origin_world_epoch INTEGER NOT NULL, cell_count INTEGER NOT NULL CHECK(cell_count >= 0 AND cell_count <= 2048), compressed_block_map_blob BLOB NOT NULL CHECK(length(compressed_block_map_blob) <= 131072), sealed_ms INTEGER NOT NULL, PRIMARY KEY(world_uuid, chunk_x, chunk_z))");
            st.execute(
                    "INSERT INTO creeper_chunk_provenance(world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms) SELECT world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms FROM creeper_chunk_provenance_old");
            st.execute("DROP TABLE creeper_chunk_provenance_old");
        }

        QolDatabase second = open(file);
        try {
            assertTrue(second.foreignKeysEnabled(), "foreign_keys must be restored after migration");
            String migratedDdl =
                    second.call(
                                    conn -> {
                                        try (var rs =
                                                conn.createStatement()
                                                        .executeQuery(
                                                                "SELECT sql FROM sqlite_master WHERE type='table' AND name='creeper_chunk_provenance'")) {
                                            return rs.next() ? rs.getString(1) : null;
                                        }
                                    })
                            .get(5, TimeUnit.SECONDS);
            assertTrue(migratedDdl != null && migratedDdl.contains("cell_count <= 4096"), migratedDdl);
            assertFalse(migratedDdl.contains("cell_count <= 2048"), migratedDdl);

            Integer preserved =
                    second.call(
                                    conn -> {
                                        try (var ps =
                                                conn.prepareStatement(
                                                        "SELECT cell_count FROM creeper_chunk_provenance WHERE world_uuid='world-legacy' AND chunk_x=3 AND chunk_z=4")) {
                                            try (var rs = ps.executeQuery()) {
                                                return rs.next() ? rs.getInt(1) : -1;
                                            }
                                        }
                                    })
                            .get(5, TimeUnit.SECONDS);
            assertEquals(100, preserved, "existing provenance row must survive the migration");

            second.submit(
                            conn -> {
                                try (var ps =
                                        conn.prepareStatement(
                                                "INSERT INTO creeper_chunk_provenance(world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms) VALUES ('world-legacy',5,6,1,7,3000,?,12346)")) {
                                    ps.setBytes(1, new byte[] {9});
                                    ps.executeUpdate();
                                }
                            })
                    .get(5, TimeUnit.SECONDS);

            // The relaxed bound is still enforced above 4096.
            assertThrows(
                    ExecutionException.class,
                    () ->
                            second.submit(
                                            conn -> {
                                                try (var ps =
                                                        conn.prepareStatement(
                                                                "INSERT INTO creeper_chunk_provenance(world_uuid,chunk_x,chunk_z,origin_boot_gen,origin_world_epoch,cell_count,compressed_block_map_blob,sealed_ms) VALUES ('world-legacy',7,8,1,7,4097,?,12347)")) {
                                                    ps.setBytes(1, new byte[] {9});
                                                    ps.executeUpdate();
                                                }
                                            })
                                    .get(5, TimeUnit.SECONDS));
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void failedOpenRetryUsesFreshWriterAfterExternalFix() throws Exception {
        Path file = tempDir.resolve("uv-retry.db");
        createRawDb(file, 99, null);
        QolDatabase db = new QolDatabase(file);
        try {
            assertThrows(Exception.class, db::open);
            // External repair: back to a brand-new (user_version=0, no tables) state.
            try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
                    Statement st = conn.createStatement()) {
                st.execute("PRAGMA user_version=0");
            }
            // Same instance retry: a fresh writer generation must run (poison re-armed at start).
            db.open();
            assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());
            assertEquals(0L, db.errorCount(), "successful retry must clear the failed attempt's error tally");
            assertEquals(1L, db.bootGen());
            assertEquals(1, db.userVersion());
            assertEquals(QolDatabase.CANONICAL_TABLES, db.tableNames());
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void blockedWriterShutdownDoesNotReportClosed() throws Exception {
        Path file = tempDir.resolve("blocked.db");
        QolDatabase db = open(file);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            db.submit(
                    conn -> {
                        started.countDown();
                        if (!release.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("test latch timeout");
                        }
                    });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            Thread shutdownThread = new Thread(() -> db.onDisable(true), "test-shutdown");
            shutdownThread.start();
            shutdownThread.join(7_500L);
            assertFalse(shutdownThread.isAlive(), "onDisable must return inside its single 5s deadline");
            assertNotEquals(QolDatabase.DbHealth.CLOSED, db.dbHealth(), "unclosed writer must not be reported CLOSED");
            assertTrue(db.submit(conn -> {}).isCompletedExceptionally(), "submit during/after shutdown must reject");
        } finally {
            release.countDown();
        }
    }

    @Test
    void businessLevelFailuresKeepDbHealthyAndDoNotBlockCleanShutdown() throws Exception {
        Path file = tempDir.resolve("business-health.db");
        QolDatabase db = open(file);
        // CHECK constraint violation.
        assertThrows(ExecutionException.class, () -> insertOp(db, "op-bad-check", "NOT_A_STATUS"));
        assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());

        // UNIQUE constraint violation (duplicate player bed).
        db.submit(
                        conn -> {
                            try (Statement st = conn.createStatement()) {
                                st.execute(
                                        "INSERT INTO player_beds(player_uuid, world_uuid, x, y, z, updated_ms, bed_gen) VALUES ('p','w',1,2,3,1,1)");
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        assertThrows(
                ExecutionException.class,
                () ->
                        db.submit(
                                        conn -> {
                                            try (Statement st = conn.createStatement()) {
                                                st.execute(
                                                        "INSERT INTO player_beds(player_uuid, world_uuid, x, y, z, updated_ms, bed_gen) VALUES ('p','w',1,2,3,2,2)");
                                            }
                                        })
                                .get(5, TimeUnit.SECONDS));
        assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());

        // FK constraint violation: concrete_mix_ops.op_id references a missing qol_ops row.
        assertThrows(ExecutionException.class, () -> insertConcreteMixOp(db, "op-missing-parent", "NONE"));
        assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());

        // CAS-style IllegalStateException and argument validation stay HEALTHY (metrics only).
        assertThrows(
                ExecutionException.class,
                () ->
                        db.submit(
                                        conn -> {
                                            throw new IllegalStateException("chunk_loaders CAS failed for l1");
                                        })
                                .get(5, TimeUnit.SECONDS));
        assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());
        assertThrows(
                ExecutionException.class,
                () ->
                        db.submit(
                                        conn -> {
                                            throw new IllegalArgumentException("unknown feature key: bogus");
                                        })
                                .get(5, TimeUnit.SECONDS));
        assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());
        assertTrue(db.errorCount() > 0, "business failures are still counted for metrics");
        assertEquals(0L, db.infrastructureErrorCount());

        // Classifier: real SQLite constraint codes are business, I/O-style codes are infra.
        assertTrue(QolDatabase.isBusinessLevelFailure(
                new java.sql.SQLException("UNIQUE constraint failed", "23000", 2067)));
        assertTrue(QolDatabase.isBusinessLevelFailure(new IllegalStateException("CAS failed")));
        assertFalse(QolDatabase.isBusinessLevelFailure(
                new java.sql.SQLException("disk I/O error", null, 10)));
        assertFalse(QolDatabase.isBusinessLevelFailure(new IOException("disk full")));
        assertFalse(QolDatabase.isBusinessLevelFailure(new RuntimeException("boom")));

        // The DB is still fully usable and the rolled-back business failures do not block
        // the clean-shutdown marker (Step-3 state counts are all settled here).
        insertSettledOp(db, "op-after-business");
        assertEquals(QolDatabase.DbHealth.HEALTHY, db.dbHealth());
        db.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertTrue(second.previousCleanShutdown(), "business failures must not block clean_shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void infrastructureFailureDegradesDbHealth() throws Exception {
        Path file = tempDir.resolve("infra-health.db");
        QolDatabase db = open(file);
        try {
            assertThrows(
                    ExecutionException.class,
                    () ->
                            db.submit(
                                            conn -> {
                                                throw new IOException("disk full");
                                            })
                                    .get(5, TimeUnit.SECONDS));
            assertEquals(QolDatabase.DbHealth.DEGRADED, db.dbHealth());
            assertEquals(1L, db.infrastructureErrorCount());
        } finally {
            db.onDisable(false);
        }
    }

    @Test
    void claimingLoaderReturnBlocksCleanShutdownMarker() throws Exception {
        Path file = tempDir.resolve("claiming.db");
        QolDatabase first = open(file);
        first.submit(
                        conn -> {
                            try (Statement st = conn.createStatement()) {
                                st.execute(
                                        "INSERT INTO chunk_loaders(loader_id, owner_uuid, world_uuid, world_folder_relpath, chunk_x, chunk_z, block_x, block_y, block_z, status, remaining_ms, runtime_gen, checkpoint_seq, created_ms, updated_ms) VALUES ('loader-claim', 'owner-1', 'world-1', 'world', 0, 0, 0, 64, 0, 'OUT_OF_FUEL', 0, 1, 0, 1, 1)");
                                st.execute(
                                        "INSERT INTO pending_loader_returns(claim_id, loader_id, owner_uuid, status, claim_gen, claim_op_id, created_ms, updated_ms) VALUES ('claim-1', 'loader-claim', 'owner-1', 'CLAIMING', 1, NULL, 1, 1)");
                            }
                        })
                .get(5, TimeUnit.SECONDS);
        first.onDisable(true);
        QolDatabase second = open(file);
        try {
            assertFalse(
                    second.previousCleanShutdown(),
                    "Step-3 CLAIMING!=0 must block clean_shutdown (Re-Patrol 4 P2-8)");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void onDisableWithExpiredDeadlineReturnsQuicklyAndDoesNotWriteClean() throws Exception {
        Path file = tempDir.resolve("expired-deadline.db");
        QolDatabase db = open(file);
        insertSettledOp(db, "op-expired");
        long startNanos = System.nanoTime();
        // Already-expired shared deadline: must NOT mint a fresh 5,000ms budget.
        db.onDisable(true, System.nanoTime() - 1_000_000L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        assertTrue(elapsedMs < 2_000L, "expired deadline must return promptly, elapsedMs=" + elapsedMs);
        Thread.sleep(300L);
        QolDatabase second = open(file);
        try {
            assertFalse(
                    second.previousCleanShutdown(), "an expired deadline can never confirm a clean shutdown");
        } finally {
            second.onDisable(false);
        }
    }

    @Test
    void onDisableWithTightDeadlineReturnsQuicklyEvenWithBlockedWriter() throws Exception {
        Path file = tempDir.resolve("tight-deadline.db");
        QolDatabase db = open(file);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            db.submit(
                    conn -> {
                        started.countDown();
                        if (!release.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("test latch timeout");
                        }
                    });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            long startNanos = System.nanoTime();
            Thread shutdownThread =
                    new Thread(
                            () -> db.onDisable(
                                    true, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200L)),
                            "test-tight-shutdown");
            shutdownThread.start();
            shutdownThread.join(3_000L);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertFalse(shutdownThread.isAlive(), "tight deadline must not wait a fresh 5,000ms");
            assertTrue(elapsedMs < 3_000L, "tight deadline returned too slowly: elapsedMs=" + elapsedMs);
            assertNotEquals(
                    QolDatabase.DbHealth.CLOSED, db.dbHealth(), "blocked writer must not be reported CLOSED");
        } finally {
            release.countDown();
        }
    }

    @Test
    void percentileHelper() {
        List<Double> values = new ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            values.add((double) i);
        }
        assertEquals(95.0, QolDatabase.percentile(values, 0.95), 0.0001);
        assertEquals(0.0, QolDatabase.percentile(List.of(), 0.95), 0.0001);
    }
}

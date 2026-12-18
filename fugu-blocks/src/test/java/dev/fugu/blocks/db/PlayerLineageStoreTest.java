package dev.fugu.blocks.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.model.PlayerAssetLineage;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;

/** PlayerLineageStore: atomic first TX, G0/G1/G2, fingerprint formula, live_state_ver (design 3.3). */
class PlayerLineageStoreTest {
    @TempDir
    Path tempDir;

    private static final String ACTOR = BlocksDbTestSupport.UUID1;

    /** Inserts the PREPARED DEBIT asset_attempt matching a reservation (order o1 must exist). */
    private static void insertPreparedAttempt(
            Connection c, PlayerLineageStore.ReservationRow reservation, String attemptId, String orderId)
            throws SQLException {
        BlocksDbTestSupport.exec(c, "INSERT INTO asset_attempts(attempt_id, boundary_id, order_id,"
                + " actor_uuid, session_gen, action, expected_asset_gen, lineage_fingerprint, live_state_ver,"
                + " before_json, after_json, receipt_key, save_nonce, evidence_json, phase,"
                + " created_epoch_sec, updated_epoch_sec)"
                + " VALUES (?, ?, ?, ?, 'sess1', 'DEBIT', ?, ?, ?, '{}', '{}', ?, ?, NULL, 'PREPARED', 100, 100)",
                attemptId, "bnd-" + attemptId, orderId, ACTOR, reservation.reservedGen(),
                reservation.lineageFingerprint(), BlocksDbTestSupport.SHA_C,
                "rcpt-" + attemptId, reservation.saveNonce());
    }

    @Test
    void g0WhenNoHistoryAndProbeClean() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            assertEquals(PlayerLineageStore.Phase1Classification.G0,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, null));
            // Non-genesis probe states can never classify as G0/G1/G2.
            for (PlayerDatProbeState state : PlayerDatProbeState.values()) {
                if (!state.isGenesisCandidate()) {
                    assertEquals(PlayerLineageStore.Phase1Classification.REJECT_PROBE_NOT_CLEAN,
                            PlayerLineageStore.classifyPhase1(c, ACTOR, state, null), state.name());
                }
            }
            assertTrue(PlayerLineageStore.checkBijection(c, ACTOR).holds());
            assertTrue(PlayerLineageStore.findGeneration(c, ACTOR).isEmpty());
        }
    }

    @Test
    void firstAllocationIsAtomicAndComputesFingerprint() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");

            PlayerLineageStore.ReservationRow reservation = db.inImmediateTransaction(conn -> {
                PlayerLineageStore.ReservationRow row = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L);
                insertPreparedAttempt(conn, row, "attempt-1", "o1");
                return row;
            });
            assertEquals(1L, reservation.reservedGen());
            assertEquals(0L, reservation.prevCommittedGen());
            assertEquals(PlayerAssetLineage.genesisFingerprint(ACTOR), reservation.prevLineageFingerprint());
            assertEquals("RESERVED", reservation.reservationState());

            // Independent recomputation of the frozen fingerprint formula.
            Map<String, Object> canonical = new LinkedHashMap<>();
            canonical.put("actorUuid", ACTOR);
            canonical.put("opKind", "DEBIT");
            canonical.put("attemptRefId", "attempt-1");
            canonical.put("reservedGen", 1L);
            canonical.put("prevCommittedGen", 0L);
            canonical.put("saveNonce", "nonce-1");
            canonical.put("prevLineageFingerprint", PlayerAssetLineage.genesisFingerprint(ACTOR));
            String expected = Sha256.hexOfUtf8(CanonicalJson.encode(canonical));
            assertEquals(expected, reservation.lineageFingerprint());

            PlayerLineageStore.GenerationRow generation =
                    PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow();
            assertEquals(2L, generation.nextAllocGen());
            assertEquals(0L, generation.minCommittedGen());

            // G2: current attempt unexercised, probe clean, bijection holds.
            assertEquals(PlayerLineageStore.Phase1Classification.G2,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, "attempt-1"));
            // Without pinning the current attempt, a live RESERVED pair is not G1.
            assertEquals(PlayerLineageStore.Phase1Classification.REJECT_LINEAGE_STATE,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, null));
            // A different current attempt is rejected.
            assertEquals(PlayerLineageStore.Phase1Classification.REJECT_LINEAGE_STATE,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, "attempt-other"));
        }
    }

    @Test
    void allocationRollsBackAtomically() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            assertThrows(IllegalStateException.class, () -> db.inImmediateTransaction(conn -> {
                PlayerLineageStore.allocateReservation(conn, ACTOR, "GRANT", "attempt-x", "nonce-x", 1000L);
                throw new IllegalStateException("simulated failure after allocation");
            }));
            assertTrue(PlayerLineageStore.findGeneration(db.connection(), ACTOR).isEmpty());
            assertEquals(0, PlayerLineageStore.listReservations(db.connection(), ACTOR).size());
        }
    }

    @Test
    void allocationOutsideTransactionIsRefused() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            assertThrows(IllegalStateException.class, () -> PlayerLineageStore.allocateReservation(
                    db.connection(), ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L));
        }
    }

    @Test
    void noEffectBurnThenG1ThenSecondAllocationAndCommit() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");

            // Attempt 1: allocate + PREPARED, then proven-unexercised NO_EFFECT close (both rows).
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.ReservationRow row = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L);
                insertPreparedAttempt(conn, row, "attempt-1", "o1");
                PlayerLineageStore.markNoEffect(conn, ACTOR, row.reservedGen(), 1100L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'NO_EFFECT' WHERE attempt_id = 'attempt-1'");
            });
            assertEquals(PlayerLineageStore.Phase1Classification.G1,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, null));
            PlayerLineageStore.GenerationRow afterBurn =
                    PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow();
            assertEquals(2L, afterBurn.nextAllocGen(), "burned gen must not be reused");
            assertEquals(0L, afterBurn.minCommittedGen());

            // Attempt 2: new gen/nonce, prev still genesis root.
            PlayerLineageStore.ReservationRow second = db.inImmediateTransaction(conn -> {
                PlayerLineageStore.ReservationRow row = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-2", "nonce-2", 2000L);
                insertPreparedAttempt(conn, row, "attempt-2", "o1");
                return row;
            });
            assertEquals(2L, second.reservedGen());
            assertEquals(0L, second.prevCommittedGen());
            assertEquals(PlayerAssetLineage.genesisFingerprint(ACTOR), second.prevLineageFingerprint());
            assertEquals(PlayerLineageStore.Phase1Classification.G2,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, "attempt-2"));

            // SUBMITTED (both rows atomically) then commit promotion.
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.markSubmitted(conn, ACTOR, 2L, 2100L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'SUBMITTED' WHERE attempt_id = 'attempt-2'");
            });
            assertTrue(PlayerLineageStore.checkBijection(c, ACTOR).holds());
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.commitGeneration(conn, ACTOR, 2L, "attempt-2", "DEBIT",
                        BlocksDbTestSupport.SHA_D, 2200L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'PROVED' WHERE attempt_id = 'attempt-2'");
            });
            PlayerLineageStore.GenerationRow committed =
                    PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow();
            assertEquals(2L, committed.minCommittedGen());
            assertEquals(second.lineageFingerprint(), committed.lastCommittedFingerprint());
            assertEquals("DEBIT", committed.lastOpKind());
            assertTrue(PlayerLineageStore.checkBijection(c, ACTOR).holds());

            // With min_committed >= 1 a clean probe is a generation contradiction, never G0/G1.
            assertEquals(PlayerLineageStore.Phase1Classification.REJECT_GENERATION_MISMATCH,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, "attempt-2"));

            // Next allocation after a commit chains from the committed fingerprint.
            PlayerLineageStore.ReservationRow third = db.inImmediateTransaction(conn ->
                    PlayerLineageStore.allocateReservation(conn, ACTOR, "GRANT", "attempt-3", "nonce-3", 3000L));
            assertEquals(3L, third.reservedGen());
            assertEquals(2L, third.prevCommittedGen());
            assertEquals(second.lineageFingerprint(), third.prevLineageFingerprint());
        }
    }

    @Test
    void bijectionDetectsOrphanAndStateDrift() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.ReservationRow row = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L);
                insertPreparedAttempt(conn, row, "attempt-1", "o1");
            });
            assertTrue(PlayerLineageStore.checkBijection(c, ACTOR).holds());
            // Drift the attempt phase without the reservation: pair no longer allowed.
            BlocksDbTestSupport.exec(c,
                    "UPDATE asset_attempts SET phase = 'PROVED' WHERE attempt_id = 'attempt-1'");
            PlayerLineageStore.BijectionResult drifted = PlayerLineageStore.checkBijection(c, ACTOR);
            assertFalse(drifted.holds());
            assertFalse(drifted.violations().isEmpty());
            assertEquals(PlayerLineageStore.Phase1Classification.REJECT_BIJECTION,
                    PlayerLineageStore.classifyPhase1(c, ACTOR,
                            PlayerDatProbeState.READABLE_CLEAN_NO_CUSTOM_MARKERS, "attempt-1"));
        }
    }

    @Test
    void commitGenerationRejectsGen2WhileGen1Unresolved() throws Exception {
        // P1-5: gen2 must not commit before gen1 is terminally resolved, and a
        // reservation chained to an older committed root (prev != min) can never
        // be promoted afterwards either.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            // Second attempt needs its own order (uq_active_attempt per order+action).
            BlocksDbTestSupport.insertBlockDef(c, "def2");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q2", "o2", "def2");
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.ReservationRow first = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L);
                insertPreparedAttempt(conn, first, "attempt-1", "o1");
                PlayerLineageStore.markSubmitted(conn, ACTOR, 1L, 1100L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'SUBMITTED' WHERE attempt_id = 'attempt-1'");
                PlayerLineageStore.ReservationRow second = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-2", "nonce-2", 1200L);
                insertPreparedAttempt(conn, second, "attempt-2", "o2");
                PlayerLineageStore.markSubmitted(conn, ACTOR, 2L, 1300L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'SUBMITTED' WHERE attempt_id = 'attempt-2'");
            });
            // Gen1 is SUBMITTED (unresolved): committing gen2 first is refused.
            assertThrows(IllegalStateException.class, () -> db.inImmediateTransactionVoid(conn ->
                    PlayerLineageStore.commitGeneration(conn, ACTOR, 2L, "attempt-2", "DEBIT",
                            BlocksDbTestSupport.SHA_D, 1400L)));
            assertEquals(0L, PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow().minCommittedGen());
            assertEquals("SUBMITTED",
                    PlayerLineageStore.findReservation(c, ACTOR, 2L).orElseThrow().reservationState());

            // Gen1 commits in order; gen2 (chained to prev=0 root) is now stale
            // because prev_committed_gen (0) != min_committed_gen (1).
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.commitGeneration(conn, ACTOR, 1L, "attempt-1", "DEBIT",
                        BlocksDbTestSupport.SHA_D, 1500L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'PROVED' WHERE attempt_id = 'attempt-1'");
            });
            assertEquals(1L, PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow().minCommittedGen());
            assertThrows(IllegalStateException.class, () -> db.inImmediateTransactionVoid(conn ->
                    PlayerLineageStore.commitGeneration(conn, ACTOR, 2L, "attempt-2", "DEBIT",
                            BlocksDbTestSupport.SHA_D, 1600L)));
            assertEquals(1L, PlayerLineageStore.findGeneration(c, ACTOR).orElseThrow().minCommittedGen());
            assertEquals("SUBMITTED",
                    PlayerLineageStore.findReservation(c, ACTOR, 2L).orElseThrow().reservationState());
        }
    }

    @Test
    void bijectionDetectsCommittedGenSkippingUnresolvedLowerGen() throws Exception {
        // P1-5: even if rows were forced into a skipped-commit shape, the
        // bijection check must report the generation skip.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            // Second attempt needs its own order (uq_active_attempt per order+action).
            BlocksDbTestSupport.insertBlockDef(c, "def2");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q2", "o2", "def2");
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.ReservationRow first = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L);
                insertPreparedAttempt(conn, first, "attempt-1", "o1");
                PlayerLineageStore.markSubmitted(conn, ACTOR, 1L, 1100L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'SUBMITTED' WHERE attempt_id = 'attempt-1'");
                PlayerLineageStore.ReservationRow second = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-2", "nonce-2", 1200L);
                insertPreparedAttempt(conn, second, "attempt-2", "o2");
                PlayerLineageStore.markSubmitted(conn, ACTOR, 2L, 1300L);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'SUBMITTED' WHERE attempt_id = 'attempt-2'");
            });
            // Force the skipped shape directly (bypassing the guarded API).
            db.inImmediateTransactionVoid(conn -> {
                BlocksDbTestSupport.exec(conn,
                        "UPDATE player_asset_gen_reservations SET reservation_state = 'COMMITTED'"
                                + " WHERE actor_uuid = ? AND reserved_gen = 2", ACTOR);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE player_asset_generations SET min_committed_gen = 2,"
                                + " last_committed_ref_id = 'attempt-2',"
                                + " last_committed_fingerprint = (SELECT lineage_fingerprint"
                                + "   FROM player_asset_gen_reservations WHERE actor_uuid = ? AND reserved_gen = 2),"
                                + " last_op_kind = 'DEBIT', last_tracked_state_digest = ?"
                                + " WHERE actor_uuid = ?", ACTOR, BlocksDbTestSupport.SHA_D, ACTOR);
                BlocksDbTestSupport.exec(conn,
                        "UPDATE asset_attempts SET phase = 'PROVED' WHERE attempt_id = 'attempt-2'");
            });
            PlayerLineageStore.BijectionResult result = PlayerLineageStore.checkBijection(c, ACTOR);
            assertFalse(result.holds(), result.violations().toString());
            assertTrue(result.violations().stream().anyMatch(v -> v.contains("skips unresolved")),
                    result.violations().toString());
        }
    }

    @Test
    void liveStateVerComputeVerifyAndUpdate() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            db.inImmediateTransactionVoid(conn -> {
                PlayerLineageStore.ReservationRow row = PlayerLineageStore.allocateReservation(
                        conn, ACTOR, "DEBIT", "attempt-1", "nonce-1", 1000L);
                insertPreparedAttempt(conn, row, "attempt-1", "o1");
            });
            byte[] liveBytes = "live-save-image".getBytes(StandardCharsets.UTF_8);
            String ver = PlayerLineageStore.computeLiveStateVer(liveBytes);
            assertEquals(64, ver.length());
            assertTrue(PlayerLineageStore.verifyLiveStateVer(ver, liveBytes));
            assertFalse(PlayerLineageStore.verifyLiveStateVer(ver, "other".getBytes(StandardCharsets.UTF_8)));
            assertFalse(PlayerLineageStore.verifyLiveStateVer(null, liveBytes));

            db.inImmediateTransactionVoid(conn ->
                    PlayerLineageStore.updateAssetAttemptLiveStateVer(conn, "attempt-1", ver));
            assertEquals(1L, BlocksDbTestSupport.count(c,
                    "SELECT COUNT(*) FROM asset_attempts WHERE attempt_id = 'attempt-1' AND live_state_ver = ?",
                    ver));
            assertThrows(IllegalArgumentException.class, () -> db.inImmediateTransactionVoid(conn ->
                    PlayerLineageStore.updateAssetAttemptLiveStateVer(conn, "attempt-1", "short")));
        }
    }

    @Test
    void fingerprintPinMismatchAbortsAllocation() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            assertThrows(IllegalArgumentException.class, () -> db.inImmediateTransactionVoid(conn ->
                    PlayerLineageStore.allocateReservation(conn, ACTOR, "DEBIT", "attempt-1", "nonce-1",
                            BlocksDbTestSupport.SHA_D, 1000L)));
            // Rolled back: generation row creation must not survive the aborted TX.
            assertTrue(PlayerLineageStore.findGeneration(db.connection(), ACTOR).isEmpty());
        }
    }
}

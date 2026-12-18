package dev.fugu.life.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.OutcomeUnknownException;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxFault;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxHandle;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxOutcome;

class LifeSingleWriterSqliteEngineTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";

    private void insertProfile(Connection conn) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO life_profiles(player_uuid, updated_at_ms) VALUES(?,1)")) {
            ps.setString(1, PLAYER);
            ps.executeUpdate();
        }
    }

    private boolean profileExists(LifeSingleWriterSqliteEngine engine) throws Exception {
        return engine.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM life_profiles WHERE player_uuid=?")) {
                ps.setString(1, PLAYER);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() && rs.getLong(1) > 0;
                }
            }
        }).get();
    }

    @Test
    void committedAndRolledBackAreExclusiveAndNormalCommitIsNotAnError() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            TxHandle<Void> committed = engine.submit(conn -> {
                insertProfile(conn);
                return null;
            });
            assertEquals(TxOutcome.COMMITTED, committed.outcome().get(5, TimeUnit.SECONDS));
            assertTrue(profileExists(engine));
            assertTrue(engine.recoverySteps().isEmpty());
            assertFalse(engine.isPoisoned());

            TxHandle<Void> rolled = engine.submit(conn -> {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("UPDATE life_profiles SET state_version=9 WHERE player_uuid='" + PLAYER + "'");
                }
                throw new IllegalStateException("business reject");
            });
            assertEquals(TxOutcome.ROLLED_BACK, rolled.outcome().get(5, TimeUnit.SECONDS));
            assertThrows(Exception.class, () -> rolled.result().get());
            // rollback restored prior value (default 0)
            long version = engine.read(conn -> {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT state_version FROM life_profiles")) {
                    return rs.next() ? rs.getLong(1) : -1L;
                }
            }).get();
            assertEquals(0L, version);
            assertTrue(engine.recoverySteps().isEmpty());
        }
    }

    @Test
    void synchronousReentryFromWriterThreadFailsFast() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            AtomicBoolean reentryRejected = new AtomicBoolean(false);
            String result = engine.execute(conn -> {
                try {
                    engine.submit(inner -> null);
                } catch (IllegalStateException expected) {
                    reentryRejected.set(true);
                }
                insertProfile(conn);
                return "ok";
            });
            assertEquals("ok", result);
            assertTrue(reentryRejected.get());
            assertTrue(profileExists(engine));
        }
    }

    @Test
    void bootEpochIsPersistedAndMonotonicAcrossEngines() throws Exception {
        Path file = tempDir.resolve("life.db");
        int first;
        try (LifeSingleWriterSqliteEngine engine = LifeSingleWriterSqliteEngine.open(file)) {
            first = engine.currentBootEpoch();
            assertEquals(1, first);
        }
        try (LifeSingleWriterSqliteEngine engine = LifeSingleWriterSqliteEngine.open(file)) {
            assertEquals(first + 1, engine.currentBootEpoch());
        }
        assertThrows(IllegalStateException.class, () -> {
            try (LifeSingleWriterSqliteEngine closed =
                         LifeSingleWriterSqliteEngine.open(tempDir.resolve("closed.db"))) {
                // closed by try-with-resources below via explicit close check
                closed.close();
                closed.submit(conn -> null);
            }
        });
    }

    @Test
    void callerTimeoutIsProvisionalOnlyAndDoesNotPoisonOnNormalFinalCommit() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            CountDownLatch release = new CountDownLatch(1);
            TxHandle<Void> handle = engine.submit(conn -> {
                insertProfile(conn);
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("latch timeout");
                }
                return null;
            });
            TxOutcome provisional = engine.awaitOutcome(handle, Duration.ofMillis(150));
            assertEquals(TxOutcome.OUTCOME_UNKNOWN, provisional);
            release.countDown();
            assertEquals(TxOutcome.COMMITTED, handle.outcome().get(5, TimeUnit.SECONDS));
            assertFalse(engine.isPoisoned());
            assertTrue(engine.recoverySteps().isEmpty());
            assertTrue(profileExists(engine));
        }
    }

    @Test
    void finalOutcomeUnknownPoisonsAndRecoversInStrictThreeStepOrder() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            engine.execute(conn -> {
                try (Statement st = conn.createStatement()) {
                    st.executeUpdate("INSERT INTO life_payout_outbox(business_id, payout_kind, "
                            + "player_uuid, source_event_id, idempotency_key, day_key, accepted_at_ms, "
                            + "tax_policy_version, deployment_id, control_epoch, origin_state_version, "
                            + "gross_minor, net_minor, tax_delta_minor, treasury_minor, burn_minor, "
                            + "amount_set_hash, fingerprint_sha256, status, attempt_no, attempt_count, "
                            + "fence_epoch, in_flight_recorded_at_ms) VALUES('pay-1','LIFE_PAY','" + PLAYER
                            + "','src','idem-1','2026-12-13',1,'v1','dep',1,0,100,100,0,0,0,"
                            + "'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',"
                            + "'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb',"
                            + "'IN_FLIGHT',1,1,1,5)");
                }
                return null;
            });
            engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
            assertThrows(OutcomeUnknownException.class, () -> engine.execute(conn -> {
                insertProfile(conn);
                return null;
            }));
            // strict order: reopen+pragmas+integrity, B1B5 reconcile, normalize, B5 recheck
            assertEquals(List.of(
                    LifeSingleWriterSqliteEngine.RECOVERY_STEP_REOPEN,
                    LifeSingleWriterSqliteEngine.RECOVERY_STEP_RECONCILE,
                    LifeSingleWriterSqliteEngine.RECOVERY_STEP_NORMALIZE,
                    LifeSingleWriterSqliteEngine.RECOVERY_STEP_B5_RECHECK), engine.recoverySteps());
            assertFalse(engine.isPoisoned());
            // simulated commit failure rolled back on the contaminated connection close
            assertFalse(profileExists(engine));
            // step-3 normalization ran: IN_FLIGHT -> UNKNOWN_PENDING
            String status = engine.read(conn -> {
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT status FROM life_payout_outbox WHERE business_id='pay-1'")) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }).get();
            assertEquals("UNKNOWN_PENDING", status);
            // engine usable again on the clean connection
            engine.execute(conn -> {
                insertProfile(conn);
                return null;
            });
            assertTrue(profileExists(engine));
        }
    }

    @Test
    void rollbackFailureIsOutcomeUnknownAndAlsoRecovers() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            engine.setNextFault(TxFault.FAIL_ROLLBACK);
            assertThrows(OutcomeUnknownException.class, () -> engine.execute(conn -> {
                insertProfile(conn);
                throw new IllegalStateException("business reject");
            }));
            assertEquals(4, engine.recoverySteps().size());
            assertFalse(profileExists(engine));
            engine.execute(conn -> {
                insertProfile(conn);
                return null;
            });
            assertTrue(profileExists(engine));
        }
    }

    // F2-P2: the outcome future signals OUTCOME_UNKNOWN immediately, but the result future
    // completes only after the POISONED recovery sequence, so close() never races recovery.
    @Test
    void resultFutureCompletesOnlyAfterPoisonedRecovery() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            CountDownLatch recoveryStarted = new CountDownLatch(1);
            CountDownLatch releaseRecovery = new CountDownLatch(1);
            engine.setRecoveryReconciler(new LifeSingleWriterSqliteEngine.RecoveryReconciler() {
                @Override
                public void reconcileB1B5(Connection conn) throws Exception {
                    recoveryStarted.countDown();
                    if (!releaseRecovery.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("recovery latch timeout");
                    }
                }
            });
            engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
            TxHandle<Void> handle = engine.submit(conn -> {
                insertProfile(conn);
                return null;
            });
            assertEquals(TxOutcome.OUTCOME_UNKNOWN, handle.outcome().get(5, TimeUnit.SECONDS));
            assertTrue(recoveryStarted.await(5, TimeUnit.SECONDS));
            assertFalse(handle.result().isDone());
            releaseRecovery.countDown();
            assertThrows(ExecutionException.class, () -> handle.result().get(5, TimeUnit.SECONDS));
            assertFalse(engine.isPoisoned());
            assertEquals(4, engine.recoverySteps().size());
            assertFalse(profileExists(engine));
        }
    }

    @Test
    void reconcilerRunsBetweenReopenAndNormalization() throws Exception {
        try (LifeSingleWriterSqliteEngine engine =
                     LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"))) {
            AtomicReference<String> seenAtReconcile = new AtomicReference<>("none");
            engine.setRecoveryReconciler(new LifeSingleWriterSqliteEngine.RecoveryReconciler() {
                @Override
                public void reconcileB1B5(Connection conn) throws Exception {
                    LifeDatabase.requireIntegrityOk(conn);
                    seenAtReconcile.set("reconciled");
                }

                @Override
                public void recheckB5(Connection conn) {
                    seenAtReconcile.compareAndSet("reconciled", "rechecked");
                }
            });
            engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
            assertThrows(OutcomeUnknownException.class, () -> engine.execute(conn -> {
                insertProfile(conn);
                return null;
            }));
            assertEquals("rechecked", seenAtReconcile.get());
        }
    }
}

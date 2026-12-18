package dev.fugu.life.ledger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.db.LifeDatabase;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.OutcomeUnknownException;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxFault;
import dev.fugu.life.ledger.MockLifeLedgerPort.BoundaryClassification;
import dev.fugu.life.ledger.MockLifeLedgerPort.CancelResult;
import dev.fugu.life.ledger.MockLifeLedgerPort.FoundApplyResult;
import dev.fugu.life.ledger.MockLifeLedgerPort.PayoutSeed;
import dev.fugu.life.ledger.MockLifeLedgerPort.PendingSwitchSeed;
import dev.fugu.life.ledger.MockLifeLedgerPort.ProcedureAResult;
import dev.fugu.life.ledger.MockLifeLedgerPort.ProcedureBResult;
import dev.fugu.life.ledger.MockLifeLedgerPort.ProcedureCMode;
import dev.fugu.life.ledger.MockLifeLedgerPort.ProcedureCResult;

class MockLifeLedgerPortTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");
    private static final Instant T1 = Instant.parse("2026-12-13T10:05:00+09:00");
    private static final Instant NEXT_DAY = Instant.parse("2026-12-14T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private MockLifeLedgerPort port;
    private long nextSwitchSeq = 1L;

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(T0);
        port = new MockLifeLedgerPort(engine, clock);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private String hash(String seed) {
        return LedgerSqlSupport.sha256Hex(seed);
    }

    private void seedProfile(long stateVersion, long mainJobsVersion) throws Exception {
        engine.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_profiles(player_uuid, state_version, main_jobs_version, "
                            + "updated_at_ms) VALUES(?,?,?,1)")) {
                ps.setString(1, PLAYER);
                ps.setLong(2, stateVersion);
                ps.setLong(3, mainJobsVersion);
                ps.executeUpdate();
            }
            return null;
        });
    }

    private void seedPayout(String businessId, long gross, long net, long taxDelta,
                            long treasury, long burn) throws Exception {
        port.seedPayout(new PayoutSeed(businessId, "LIFE_PAY", PLAYER, "src-" + businessId,
                "idem-" + businessId, DAY, T0.toEpochMilli(), "v1", "dep", 1L, 5L,
                gross, net, taxDelta, treasury, burn, hash(businessId + ":amount"),
                hash(businessId + ":fp")));
    }

    private void seedSwitch(String businessId, int quoteBootEpoch, long expiresAtMs) throws Exception {
        seedSwitchWithSeq(businessId, nextSwitchSeq++, quoteBootEpoch, expiresAtMs);
    }

    private void seedSwitchWithSeq(String businessId, long switchSeq, int quoteBootEpoch,
                                   long expiresAtMs) throws Exception {
        nextSwitchSeq = Math.max(nextSwitchSeq, switchSeq + 1L);
        port.seedPendingSwitch(new PendingSwitchSeed(businessId, PLAYER, switchSeq, "idem-" + businessId,
                "0,3", DAY, quoteBootEpoch, T0.toEpochMilli(), expiresAtMs, 100_000L, "dep", 1L,
                5L, 2L, hash(businessId + ":amount"), hash(businessId + ":fp")));
    }

    private String queryString(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getString(1) : null;
            }
        }).get();
    }

    private long queryLong(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private void execSql(String sql) throws Exception {
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate(sql);
            }
            return null;
        });
    }

    // S2 case 1: stop before dispatch CAS -> cancel-never + sentinel blocks procedure A forever.
    @Test
    void case1CancelNeverDispatchedSentinelBlocksLaterDispatch() throws Exception {
        seedProfile(5L, 2L);
        seedSwitch("sw-1", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(CancelResult.CANCELLED_NEVER_DISPATCHED, port.cancelNeverDispatched("sw-1", T0));
        assertEquals("CANCELLED_NEVER_DISPATCHED",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='sw-1'"));
        assertEquals(0, queryLong("SELECT active_fence_epoch FROM mock_fence_registry WHERE business_id='sw-1'"));
        assertEquals("CANCELLED_NEVER_DISPATCHED",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-1'"));
        assertEquals(ProcedureAResult.NOT_PENDING_SEND, port.acquireDispatchRight("sw-1", T0));
        // second switch: expiry observed before cancel still cancels via sentinel
        seedSwitch("sw-1b", engine.currentBootEpoch(), T0.toEpochMilli() + 60_000L);
        assertEquals(ProcedureAResult.EXPIRED_PERSISTED,
                port.acquireDispatchRight("sw-1b", Instant.parse("2026-12-13T12:00:00+09:00")));
        assertEquals(CancelResult.CANCELLED_NEVER_DISPATCHED,
                port.cancelNeverDispatched("sw-1b", Instant.parse("2026-12-13T12:01:00+09:00")));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='sw-1b'"));
    }

    // S2 case 2: CAS recorded, dispatched_at still NULL -> normalize, never-cancel, procedure C only.
    @Test
    void case2InFlightWithNullDispatchedCannotCancelNeverDispatched() throws Exception {
        seedPayout("pay-2", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-2", T0));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox WHERE business_id='pay-2' "
                + "AND status='IN_FLIGHT' AND dispatched_at_ms IS NULL AND in_flight_recorded_at_ms IS NOT NULL"));
        port.normalizeInFlight();
        assertEquals("UNKNOWN_PENDING",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-2'"));
        assertEquals(CancelResult.CONDITIONS_NOT_MET, port.cancelNeverDispatched("pay-2", T1));
        assertEquals(ProcedureCResult.RETRY_RESERVED,
                port.procedureC("pay-2", ProcedureCMode.RETRY, T1));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox WHERE business_id='pay-2' "
                + "AND status='IN_FLIGHT' AND attempt_no=2 AND fence_epoch=2 AND dispatched_at_ms IS NULL"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='pay-2' "
                + "AND proof_state='CONSUMED' AND consumed=1"));
    }

    // S2 case 3: mock committed before local apply -> FOUND_COMMITTED six-item path.
    @Test
    void case3MockCommittedThenLocalApply() throws Exception {
        seedPayout("pay-3", 50_000L, 50_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-3", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-3", 1, 1, T0));
        MockQueryResult query = port.queryByBusinessId("pay-3");
        assertTrue(query instanceof MockQueryResult.FoundCommitted found
                && found.entry().businessConfirmId().equals("life_confirm:pay-3"));
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted) query).entry();
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("pay-3", entry, null, T1));
        assertEquals("CONFIRMED", queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-3'"));
        assertEquals(FoundApplyResult.ALREADY_APPLIED, port.applyFoundCommitted("pay-3", entry, null, T1));
    }

    // S2 case 4: PAID normal commit; unrelated state_version advance must not mis-quarantine.
    @Test
    void case4PaidFoundApplyIgnoresUnrelatedStateVersionAdvance() throws Exception {
        seedProfile(5L, 2L);
        seedSwitch("sw-4", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-4", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("sw-4", 1, 1, T0));
        MockQueryResult query = port.queryByBusinessId("sw-4");
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted) query).entry();
        // unrelated quest progress advances state_version only
        execSql("UPDATE life_profiles SET state_version=state_version+7 WHERE player_uuid='" + PLAYER + "'");
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("sw-4", entry, 2, T1));
        assertEquals("0", queryString("SELECT main_job_0 FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
        assertEquals("3", queryString("SELECT main_job_1 FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(3, queryLong("SELECT main_jobs_version FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(2, queryLong("SELECT committed_prev_main_jobs_version FROM life_pending_switches "
                + "WHERE business_id='sw-4'"));
        assertEquals(3, queryLong("SELECT committed_post_main_jobs_version FROM life_pending_switches "
                + "WHERE business_id='sw-4'"));
        // B5 already-applied immutable evidence: later main version advance does not re-apply/quarantine
        execSql("UPDATE life_profiles SET main_jobs_version=9 WHERE player_uuid='" + PLAYER + "'");
        assertEquals(FoundApplyResult.ALREADY_APPLIED, port.applyFoundCommitted("sw-4", entry, 99, T1));
    }

    // S2 case 5: day rollover — old PAYOUT still fulfilled; paid quote expires irreversibly.
    @Test
    void case5DayRolloverOldPayoutVsPaidExpiry() throws Exception {
        seedProfile(5L, 2L);
        seedPayout("pay-5", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-5", NEXT_DAY));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-5", 1, 1, NEXT_DAY));
        seedSwitch("sw-5", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.EXPIRED_PERSISTED, port.acquireDispatchRight("sw-5", NEXT_DAY));
        assertEquals("EXPIRED_PENDING_CANCEL",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-5'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log WHERE category='S2_EXPIRED_OBSERVED'"));
        assertEquals(ProcedureAResult.NOT_PENDING_SEND, port.acquireDispatchRight("sw-5", T0));
    }

    // S2 case 6: late old attempt fenced out; late commit discovered by procedure C step 1.
    @Test
    void case6LateAttemptFencedRejectedAndLateCommitRace() throws Exception {
        seedPayout("pay-6", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-6", T0));
        assertEquals(ProcedureBResult.FENCED_REJECTED, port.commitAttempt("pay-6", 9, 7, T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-6", 1, 1, T0));
        port.normalizeInFlight();
        assertEquals(ProcedureCResult.LATE_COMMIT_FOUND,
                port.procedureC("pay-6", ProcedureCMode.RETRY, T1));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='pay-6'"));
        assertEquals("COMMITTED", queryString("SELECT state FROM mock_fence_registry WHERE business_id='pay-6'"));
    }

    // S2 case 7: zero-net complete vs one-item mismatch branch 2 (evidence untouched).
    @Test
    void case7ZeroNetAndBranch2Mismatch() throws Exception {
        seedPayout("pay-7z", 1L, 0L, 1L, 1L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-7z", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-7z", 1, 1, T0));
        LedgerEntryRecord zero = ((MockQueryResult.FoundCommitted) port.queryByBusinessId("pay-7z")).entry();
        assertEquals(0, zero.netMinor());
        assertTrue(zero.zeroNetConfirm());
        assertNull(zero.playerOperationId());
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("pay-7z", zero, null, T1));

        seedPayout("pay-7b", 50_000L, 50_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-7b", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-7b", 1, 1, T0));
        String tampered = "c".repeat(64);
        execSql("UPDATE mock_ledger_entries SET fingerprint_sha256='" + tampered
                + "' WHERE business_id='pay-7b'");
        LedgerEntryRecord mismatched = ((MockQueryResult.FoundCommitted) port.queryByBusinessId("pay-7b")).entry();
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                port.applyFoundCommitted("pay-7b", mismatched, null, T1));
        assertEquals(tampered,
                queryString("SELECT fingerprint_sha256 FROM mock_ledger_entries WHERE business_id='pay-7b'"));
        assertEquals("COMMITTED", queryString("SELECT state FROM mock_fence_registry WHERE business_id='pay-7b'"));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-7b'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT'"));
    }

    // S2 case 8: transient query failure keeps UNKNOWN_PENDING, audits separately, then recovers.
    @Test
    void case8TransientQueryFailureKeepsUnknownPending() throws Exception {
        seedPayout("pay-8", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-8", T0));
        port.normalizeInFlight();
        port.failNextQueryTransient();
        MockQueryResult failed = port.queryByBusinessId("pay-8");
        assertTrue(failed instanceof MockQueryResult.TransientError);
        assertEquals("UNKNOWN_PENDING",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-8'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log WHERE category='S2_QUERY_UNAVAILABLE'"));
        assertTrue(port.queryByBusinessId("pay-8") instanceof MockQueryResult.NotFound);
        assertEquals(ProcedureCResult.RETRY_RESERVED,
                port.procedureC("pay-8", ProcedureCMode.RETRY, T1));
    }

    // S2 case 9a: branch 1a — CAS zero rows with a running fence: fence only, no proof.
    @Test
    void case9aBranch1aQuarantinesRunningFenceWithoutProof() throws Exception {
        seedPayout("pay-9a", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-9a", T0));
        port.normalizeInFlight();
        execSql("UPDATE mock_fence_registry SET state='COMMITTED' WHERE business_id='pay-9a'");
        assertEquals(ProcedureCResult.QUARANTINED_BRANCH_1A,
                port.procedureC("pay-9a", ProcedureCMode.RETRY, T1));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='pay-9a'"));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-9a'"));
    }

    // S2 case 9b: branch 1b — fence row missing: audit only, no dummy fence/proof.
    @Test
    void case9bBranch1bFenceMissingAuditOnly() throws Exception {
        seedPayout("pay-9b", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-9b", T0));
        port.normalizeInFlight();
        execSql("DELETE FROM mock_fence_registry WHERE business_id='pay-9b'");
        assertEquals(ProcedureCResult.QUARANTINED_BRANCH_1B,
                port.procedureC("pay-9b", ProcedureCMode.RETRY, T1));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_fence_registry WHERE business_id='pay-9b'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='pay-9b'"));
        assertEquals("FENCE_ROW_MISSING", queryString("SELECT reason_code FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_1B_FENCE_MISSING'"));
    }

    // S2 case 9d: branch 3 — proof issued, six-item mismatch: rejected proof + fenced quarantine.
    @Test
    void case9dBranch3RejectedProofAndFenceQuarantine() throws Exception {
        seedPayout("pay-9d", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-9d", T0));
        port.normalizeInFlight();
        execSql("UPDATE mock_fence_registry SET amount_set_hash='" + "d".repeat(64)
                + "' WHERE business_id='pay-9d'");
        assertEquals(ProcedureCResult.QUARANTINED_BRANCH_3,
                port.procedureC("pay-9d", ProcedureCMode.RETRY, T1));
        assertEquals("REJECTED_QUARANTINED", queryString(
                "SELECT proof_state FROM mock_absent_proofs WHERE business_id='pay-9d'"));
        assertEquals(0, queryLong("SELECT consumed FROM mock_absent_proofs WHERE business_id='pay-9d'"));
        assertEquals("QUARANTINED_FENCED",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='pay-9d'"));
        assertEquals(2, queryLong("SELECT active_fence_epoch FROM mock_fence_registry WHERE business_id='pay-9d'"));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-9d'"));
    }

    // S2 case 10: MAINTENANCE allows only the four local operations.
    @Test
    void case10MaintenanceAllowsOnlyFourLocalOperations() throws Exception {
        seedPayout("pay-10a", 10_000L, 10_000L, 0L, 0L, 0L);
        seedPayout("pay-10b", 10_000L, 10_000L, 0L, 0L, 0L);
        seedPayout("pay-10c", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-10a", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-10a", 1, 1, T0));
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-10b", T0));
        port.setCoreLocalState(CoreLocalState.MAINTENANCE);
        // 1) read-only query allowed
        MockQueryResult query = port.queryByBusinessId("pay-10a");
        assertTrue(query instanceof MockQueryResult.FoundCommitted);
        // 2) local normalization allowed
        port.normalizeInFlight();
        assertEquals("UNKNOWN_PENDING",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-10b'"));
        // 3) already-committed local apply allowed
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted) query).entry();
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("pay-10a", entry, null, T1));
        // 4) confirmed-conflict local quarantine allowed (branch 2) — use committed pay-10c below
        port.setCoreLocalState(CoreLocalState.ACTIVE);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-10c", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-10c", 1, 1, T0));
        execSql("UPDATE mock_ledger_entries SET amount_set_hash='" + "e".repeat(64)
                + "' WHERE business_id='pay-10c'");
        LedgerEntryRecord bad = ((MockQueryResult.FoundCommitted) port.queryByBusinessId("pay-10c")).entry();
        port.setCoreLocalState(CoreLocalState.MAINTENANCE);
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2, port.applyFoundCommitted("pay-10c", bad, null, T1));
        // procedures A/B/C and cancels blocked
        assertEquals(ProcedureAResult.BLOCKED_MAINTENANCE, port.acquireDispatchRight("pay-10b", T1));
        assertEquals(ProcedureBResult.BLOCKED_MAINTENANCE, port.commitAttempt("pay-10b", 1, 1, T1));
        assertEquals(ProcedureCResult.BLOCKED_MAINTENANCE,
                port.procedureC("pay-10b", ProcedureCMode.RETRY, T1));
        assertEquals(CancelResult.BLOCKED_MAINTENANCE, port.cancelNeverDispatched("pay-10b", T1));
    }

    // S2 case 11: procedure C interrupted by engine OUTCOME_UNKNOWN -> clean pre-state, classify, retry.
    @Test
    void case11ProcedureCOutcomeUnknownRecoversPreState() throws Exception {
        seedPayout("pay-11", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-11", T0));
        port.normalizeInFlight();
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        assertThrows(OutcomeUnknownException.class,
                () -> port.procedureC("pay-11", ProcedureCMode.RETRY, T1));
        assertEquals(BoundaryClassification.UNAPPLIED_COMPLETE, port.classifyBusiness("pay-11"));
        assertEquals("UNKNOWN_PENDING",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-11'"));
        assertEquals(1, queryLong("SELECT active_fence_epoch FROM mock_fence_registry WHERE business_id='pay-11'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='pay-11'"));
        assertEquals(ProcedureCResult.RETRY_RESERVED,
                port.procedureC("pay-11", ProcedureCMode.RETRY, T1));
    }

    // S2 case 12: expired observations never resurrect; boot/unpersisted blocks; clock stops A/B/C.
    @Test
    void case12ExpiryBlocksResurrectionAndClockRegressionStopsProcedures() throws Exception {
        seedProfile(5L, 2L);
        seedSwitch("sw-12", engine.currentBootEpoch(), T0.toEpochMilli() + 60_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-12", T0));
        Instant afterExpiry = Instant.parse("2026-12-13T12:00:00+09:00");
        assertEquals(ProcedureBResult.FENCED_REJECTED_EXPIRED, port.commitAttempt("sw-12", 1, 1, afterExpiry));
        assertEquals("EXPIRED_NO_NEW_CHARGE",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='sw-12'"));
        // clock back before expiry: still fenced out, zero charges (unpersisted-expiry block)
        assertEquals(ProcedureBResult.FENCED_REJECTED_EXPIRED, port.commitAttempt("sw-12", 1, 1, T0));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='sw-12'"));

        // boot mismatch (quote from another boot) blocks procedure A even before expiry
        seedSwitch("sw-12b", 999, T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.BLOCKED_BOOT_MISMATCH, port.acquireDispatchRight("sw-12b", T0));
        assertEquals("BOOT_EPOCH_MISMATCH", queryString(
                "SELECT block_reason FROM life_unsent_switch_blocks WHERE business_id='sw-12b'"));
        // unpersisted expiry observation blocks even with a matching boot epoch
        seedSwitch("sw-12c", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        engine.registerUnpersistedExpiry("sw-12c");
        assertEquals(ProcedureAResult.BLOCKED_UNPERSISTED_EXPIRY, port.acquireDispatchRight("sw-12c", T0));

        // clock regression: A/B/C/cancel all stop; query/normalize/FOUND apply still allowed
        seedPayout("pay-12", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-12", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-12", 1, 1, T0));
        engine.execute(conn -> {
            LifeDatabase.upsertClock(conn, NEXT_DAY.toEpochMilli(), "2026-12-14");
            return null;
        });
        assertEquals(ProcedureAResult.BLOCKED_CLOCK_REGRESSION, port.acquireDispatchRight("pay-12", T0));
        assertEquals(ProcedureBResult.BLOCKED_CLOCK_REGRESSION, port.commitAttempt("pay-12", 1, 1, T0));
        assertEquals(ProcedureCResult.BLOCKED_CLOCK_REGRESSION,
                port.procedureC("pay-12", ProcedureCMode.RETRY, T0));
        // read + normalize + already-committed apply remain available
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted) port.queryByBusinessId("pay-12")).entry();
        port.normalizeInFlight();
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("pay-12", entry, null, T0));
        assertEquals("CONFIRMED", queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-12'"));
    }

    // F2-P1: procedure B entry blocks on unpersisted expiry / unsent-block rows (no re-charge).
    @Test
    void procedureBBlocksUnpersistedExpiryAndUnsentBlockRows() throws Exception {
        seedProfile(5L, 2L);
        seedSwitch("sw-bb", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-bb", T0));
        engine.registerUnpersistedExpiry("sw-bb");
        assertEquals(ProcedureBResult.FENCED_REJECTED_EXPIRED, port.commitAttempt("sw-bb", 1, 1, T0));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='sw-bb'"));
        assertEquals("EXPIRED_NO_NEW_CHARGE",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='sw-bb'"));
        // durable unsent-block row blocks even before any in-memory signal
        seedSwitch("sw-bb2", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-bb2", T0));
        execSql("INSERT INTO life_unsent_switch_blocks(business_id, quote_boot_epoch, block_reason, "
                + "recorded_at_diag_ms) VALUES('sw-bb2'," + engine.currentBootEpoch()
                + ",'EXPIRY_OBSERVATION_UNPERSISTED',1)");
        assertEquals(ProcedureBResult.FENCED_REJECTED_EXPIRED, port.commitAttempt("sw-bb2", 1, 1, T0));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='sw-bb2'"));
    }

    // F2-P1: procedure B requires IN_FLIGHT; a normalized row can never be re-committed via B.
    @Test
    void procedureBRejectsNormalizedRow() throws Exception {
        seedPayout("pay-bn", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-bn", T0));
        port.normalizeInFlight();
        assertEquals(ProcedureBResult.FENCED_REJECTED, port.commitAttempt("pay-bn", 1, 1, T0));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='pay-bn'"));
        assertEquals("UNKNOWN_PENDING",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-bn'"));
    }

    // F2-P1: RETRY is never permitted for a paid switch; only proven-uncharged cancel closes it.
    @Test
    void procedureCRetryRejectedForPaidSwitch() throws Exception {
        seedProfile(5L, 2L);
        seedSwitch("sw-cr", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-cr", T0));
        port.normalizeInFlight();
        assertEquals(ProcedureCResult.INVALID_MODE_FOR_KIND,
                port.procedureC("sw-cr", ProcedureCMode.RETRY, T1));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='sw-cr'"));
        assertEquals("UNKNOWN_PENDING",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-cr'"));
        assertEquals(ProcedureCResult.CANCELLED_PROVEN_UNCHARGED,
                port.procedureC("sw-cr", ProcedureCMode.CANCEL_PROVEN, T1));
    }

    // F2-P1: fence present but (epoch, attempt) moved on -> branch 1a, never FENCE_ROW_MISSING.
    @Test
    void procedureCFenceGenerationMismatchIsBranch1aNot1b() throws Exception {
        seedPayout("pay-fm", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-fm", T0));
        port.normalizeInFlight();
        execSql("UPDATE mock_fence_registry SET active_fence_epoch=99 WHERE business_id='pay-fm'");
        assertEquals(ProcedureCResult.QUARANTINED_BRANCH_1A,
                port.procedureC("pay-fm", ProcedureCMode.RETRY, T1));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_1B_FENCE_MISSING'"));
        assertEquals("FENCE_GENERATION_MISMATCH", queryString("SELECT reason_code FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_1A'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_absent_proofs WHERE business_id='pay-fm'"));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-fm'"));
    }

    // F2-P1: paid-switch CAS reads main_jobs_version in-tx; a moved version quarantines branch 2.
    @Test
    void paidSwitchApplyCasMismatchQuarantinesBranch2() throws Exception {
        seedProfile(5L, 2L);
        seedSwitch("sw-cas", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-cas", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("sw-cas", 1, 1, T0));
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted)
                port.queryByBusinessId("sw-cas")).entry();
        execSql("UPDATE life_profiles SET main_jobs_version=3 WHERE player_uuid='" + PLAYER + "'");
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                port.applyFoundCommitted("sw-cas", entry, 2, T1));
        assertEquals(3, queryLong("SELECT main_jobs_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
        assertNull(queryString("SELECT main_job_0 FROM life_profiles WHERE player_uuid='" + PLAYER + "'"));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-cas'"));
        assertEquals("COMMITTED",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='sw-cas'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT'"));
    }

    // F2-P1: an already-CONFIRMED row whose evidence no longer matches is truly quarantined.
    @Test
    void alreadyConfirmedMismatchTransitionsToQuarantined() throws Exception {
        seedPayout("pay-cm", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-cm", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-cm", 1, 1, T0));
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted)
                port.queryByBusinessId("pay-cm")).entry();
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("pay-cm", entry, null, T1));
        String tampered = "c".repeat(64);
        execSql("UPDATE mock_ledger_entries SET fingerprint_sha256='" + tampered
                + "' WHERE business_id='pay-cm'");
        LedgerEntryRecord bad = ((MockQueryResult.FoundCommitted)
                port.queryByBusinessId("pay-cm")).entry();
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                port.applyFoundCommitted("pay-cm", bad, null, T1));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-cm'"));
        assertEquals(tampered,
                queryString("SELECT fingerprint_sha256 FROM mock_ledger_entries WHERE business_id='pay-cm'"));
        // repeat call on the quarantined row: idempotent branch 2, no CHECK/UNIQUE crash, one audit
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                port.applyFoundCommitted("pay-cm", bad, null, T1));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_tx_phase_evidence "
                + "WHERE business_id='pay-cm' AND phase='B4_QUARANTINE'"));

        // switch variant: CONFIRMED -> UNPROVABLE clears committed versions (DB CHECK shape)
        seedProfile(5L, 2L);
        seedSwitch("sw-cm", engine.currentBootEpoch(), T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("sw-cm", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("sw-cm", 1, 1, T0));
        LedgerEntryRecord swEntry = ((MockQueryResult.FoundCommitted)
                port.queryByBusinessId("sw-cm")).entry();
        assertEquals(FoundApplyResult.APPLIED, port.applyFoundCommitted("sw-cm", swEntry, 2, T1));
        execSql("UPDATE mock_ledger_entries SET amount_set_hash='" + "e".repeat(64)
                + "' WHERE business_id='sw-cm'");
        LedgerEntryRecord swBad = ((MockQueryResult.FoundCommitted)
                port.queryByBusinessId("sw-cm")).entry();
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                port.applyFoundCommitted("sw-cm", swBad, 2, T1));
        assertEquals("UNPROVABLE_QUARANTINED",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-cm'"));
        assertNull(queryString(
                "SELECT committed_prev_main_jobs_version FROM life_pending_switches WHERE business_id='sw-cm'"));
        assertEquals(3, queryLong("SELECT main_jobs_version FROM life_profiles WHERE player_uuid='"
                + PLAYER + "'"));
    }

    // F2-P1: attempt-0/PENDING_SEND rows cannot enter UNPROVABLE (DB CHECK): audit-only branch 2.
    @Test
    void pendingSendBranch2KeepsStatusAndAudit() throws Exception {
        seedPayout("pay-pend", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, port.acquireDispatchRight("pay-pend", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-pend", 1, 1, T0));
        execSql("UPDATE life_payout_outbox SET status='PENDING_SEND', attempt_no=0, attempt_count=0, "
                + "fence_epoch=0, in_flight_recorded_at_ms=NULL, dispatched_at_ms=NULL "
                + "WHERE business_id='pay-pend'");
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted)
                port.queryByBusinessId("pay-pend")).entry();
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                port.applyFoundCommitted("pay-pend", entry, null, T1));
        assertEquals("PENDING_SEND",
                queryString("SELECT status FROM life_payout_outbox WHERE business_id='pay-pend'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S2_QUARANTINE_BRANCH_2_COMMITTED_CONFLICT'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_tx_phase_evidence "
                + "WHERE business_id='pay-pend' AND phase='B4_QUARANTINE'"));
    }

    // P2-2: once procedure A/B expiry (or the boot-mismatch block) is durably committed,
    // the in-memory unpersisted-expiry block is cleared; the durable rows keep blocking.
    @Test
    void persistedExpiryClearsInMemoryBlockAfterCommit() throws Exception {
        seedProfile(5L, 2L);
        Instant afterExpiry = Instant.parse("2026-12-13T12:00:00+09:00");
        // procedure A unsent expiry -> EXPIRED_PENDING_CANCEL
        seedSwitchWithSeq("sw-px", 1L, engine.currentBootEpoch(), T0.toEpochMilli() + 60_000L);
        assertEquals(ProcedureAResult.EXPIRED_PERSISTED,
                port.acquireDispatchRight("sw-px", afterExpiry));
        assertFalse(engine.isUnpersistedExpiryObserved("sw-px"));
        assertEquals("EXPIRED_PENDING_CANCEL",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-px'"));
        // procedure B post-dispatch expiry -> EXPIRED_NO_NEW_CHARGE fence
        seedSwitchWithSeq("sw-pxb", 2L, engine.currentBootEpoch(), T0.toEpochMilli() + 60_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED,
                port.acquireDispatchRight("sw-pxb", T0));
        assertEquals(ProcedureBResult.FENCED_REJECTED_EXPIRED,
                port.commitAttempt("sw-pxb", 1, 1, afterExpiry));
        assertFalse(engine.isUnpersistedExpiryObserved("sw-pxb"));
        assertEquals("EXPIRED_NO_NEW_CHARGE",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='sw-pxb'"));
        // clock rewound: the durable fence state still blocks with zero charges
        assertEquals(ProcedureBResult.FENCED_REJECTED_EXPIRED,
                port.commitAttempt("sw-pxb", 1, 1, T0));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='sw-pxb'"));
        // boot mismatch -> durable life_unsent_switch_blocks row, in-memory cleared
        seedSwitchWithSeq("sw-pb", 3L, 999, T0.toEpochMilli() + 3_600_000L);
        assertEquals(ProcedureAResult.BLOCKED_BOOT_MISMATCH,
                port.acquireDispatchRight("sw-pb", T0));
        assertFalse(engine.isUnpersistedExpiryObserved("sw-pb"));
        assertEquals("BOOT_EPOCH_MISMATCH", queryString(
                "SELECT block_reason FROM life_unsent_switch_blocks WHERE business_id='sw-pb'"));
    }

    // P2-2: when the expiry transaction cannot commit, the in-memory block remains.
    @Test
    void failedExpiryPersistenceKeepsInMemoryBlock() throws Exception {
        seedProfile(5L, 2L);
        Instant afterExpiry = Instant.parse("2026-12-13T12:00:00+09:00");
        seedSwitchWithSeq("sw-pf", 1L, engine.currentBootEpoch(), T0.toEpochMilli() + 60_000L);
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        assertThrows(OutcomeUnknownException.class,
                () -> port.acquireDispatchRight("sw-pf", afterExpiry));
        assertTrue(engine.isUnpersistedExpiryObserved("sw-pf"));
        assertEquals("PENDING_SEND",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-pf'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE business_or_entity_id='sw-pf' AND category='S2_EXPIRED_OBSERVED'"));
        // clean retry after recovery persists the expiry and only then clears the block
        assertEquals(ProcedureAResult.EXPIRED_PERSISTED,
                port.acquireDispatchRight("sw-pf", afterExpiry));
        assertFalse(engine.isUnpersistedExpiryObserved("sw-pf"));
        assertEquals("EXPIRED_PENDING_CANCEL",
                queryString("SELECT status FROM life_pending_switches WHERE business_id='sw-pf'"));
        // procedure B path: failed commit keeps the block and the fence stays OPEN
        seedSwitchWithSeq("sw-pfb", 2L, engine.currentBootEpoch(), T0.toEpochMilli() + 60_000L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED,
                port.acquireDispatchRight("sw-pfb", T0));
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        assertThrows(OutcomeUnknownException.class,
                () -> port.commitAttempt("sw-pfb", 1, 1, afterExpiry));
        assertTrue(engine.isUnpersistedExpiryObserved("sw-pfb"));
        assertEquals("OPEN",
                queryString("SELECT state FROM mock_fence_registry WHERE business_id='sw-pfb'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM mock_ledger_entries WHERE business_id='sw-pfb'"));
    }

    // P2-3: a UNPROVABLE_QUARANTINED local row classifies UNKNOWN_BLOCKED even when the
    // mock entry still matches the row field-for-field.
    @Test
    void quarantinedRowClassifiesUnknownBlockedEvenWhenEntryMatches() throws Exception {
        seedPayout("pay-qx", 10_000L, 10_000L, 0L, 0L, 0L);
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED,
                port.acquireDispatchRight("pay-qx", T0));
        assertEquals(ProcedureBResult.COMMITTED, port.commitAttempt("pay-qx", 1, 1, T0));
        assertEquals(BoundaryClassification.APPLIED_COMPLETE, port.classifyBusiness("pay-qx"));
        execSql("UPDATE life_payout_outbox SET status='UNPROVABLE_QUARANTINED' "
                + "WHERE business_id='pay-qx'");
        assertTrue(port.queryByBusinessId("pay-qx") instanceof MockQueryResult.FoundCommitted);
        assertEquals(BoundaryClassification.UNKNOWN_BLOCKED, port.classifyBusiness("pay-qx"));
    }
}

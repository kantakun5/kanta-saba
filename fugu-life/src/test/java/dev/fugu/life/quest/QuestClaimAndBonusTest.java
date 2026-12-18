package dev.fugu.life.quest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.core.LifeJobId;
import dev.fugu.life.core.LifeQuestDrawer;
import dev.fugu.life.core.LifeXpCurve;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.OutcomeUnknownException;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine.TxFault;
import dev.fugu.life.ledger.LedgerEntryRecord;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.ledger.MockLifeLedgerPort;
import dev.fugu.life.ledger.MockLifeLedgerPort.FoundApplyResult;
import dev.fugu.life.ledger.MockLifeLedgerPort.ProcedureAResult;
import dev.fugu.life.ledger.MockLifeLedgerPort.ProcedureBResult;
import dev.fugu.life.ledger.MockQueryResult;
import dev.fugu.life.ledger.RequestJournalService;
import dev.fugu.life.quest.QuestBonusReconciler.ReconcileResult;
import dev.fugu.life.quest.QuestClaimService.ClaimResult;
import dev.fugu.life.quest.QuestClaimService.Outcome;

/**
 * N1 acceptance/reservation suite: immutable claim acceptances created in the claim
 * transaction, third-slot reservation creation, common re-evaluation at all trigger
 * points, one-time enqueue with frozen old-day tax/target, VOIDED on any quarantined
 * slot, and healthy-gate deferral with same-process recovery re-evaluation (R1).
 */
class QuestClaimAndBonusTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private QuestClaimService claims;
    private QuestBonusReconciler reconciler;

    private static LifeQuestDrawer.QuestCandidate candidate(int tier, int job, String template,
                                                            int goal, long rewardMinor, long rewardXp) {
        return new LifeQuestDrawer.QuestCandidate(
                LifeQuestDrawer.QuestTier.fromOrdinal(tier), LifeJobId.fromOrdinal(job), template,
                goal, rewardMinor, rewardXp);
    }

    private static List<LifeQuestDrawer.QuestCandidate> catalog() {
        return List.of(
                candidate(0, 0, "b_miner_coal", 10, 100_000L, 250L),
                candidate(0, 0, "b_miner_stone", 10, 100_000L, 250L),
                candidate(0, 1, "b_chef_wheat", 10, 100_000L, 250L),
                candidate(1, 3, "i_smith_anvil", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_iron", 5, 250_000L, 600L),
                candidate(1, 3, "i_smith_repair", 5, 250_000L, 600L),
                candidate(2, 0, "e_miner_diamond", 3, 400_000L, 1_200L),
                candidate(2, 4, "e_alch_brew", 3, 400_000L, 1_200L),
                candidate(2, 5, "e_arch_build", 3, 400_000L, 1_200L));
    }

    private static String fingerprint() {
        return LifeQuestDrawer.catalogFingerprintSha256(1, catalog());
    }

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(T0);
        claims = new QuestClaimService(engine, clock,
                version -> version == 1 ? Optional.of(catalog()) : Optional.empty(), () -> false);
        reconciler = new QuestBonusReconciler(engine);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private void seedSet(String catalogFingerprint) throws Exception {
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + PLAYER + "',1,0,"
                        + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_daily_quest_sets(player_uuid, day_key, "
                        + "quest_def_version, catalog_fingerprint_sha256, tax_policy_version, "
                        + "initial_main_job_0, initial_main_job_1, bonus_target_job) VALUES('"
                        + PLAYER + "','" + DAY + "',1,'" + catalogFingerprint
                        + "','v1',0,3,0)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',0,0,0,'b_miner_coal','b_miner_coal',10,10,100000,250,1)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',1,1,3,'i_smith_repair','i_smith_repair',5,5,250000,600,1)");
                st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, tier, "
                        + "job_id, initial_template_id, template_id, goal, progress, reward_minor, "
                        + "reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                        + "',2,2,4,'e_alch_brew','e_alch_brew',3,3,400000,1200,1)");
            }
            String payload = "{\"dayKey\":\"" + DAY + "\",\"questDefVersion\":1,"
                    + "\"catalogFingerprintSha256\":\"" + catalogFingerprint + "\","
                    + "\"taxPolicyVersion\":\"v1\","
                    + "\"initialTemplateIds\":[\"b_miner_coal\",\"i_smith_repair\",\"e_alch_brew\"],"
                    + "\"bonusTargetJob\":0}";
            RequestJournalService.insertInTx(conn, new RequestJournalService.JournalRow(
                    PLAYER, "qgen:" + DAY, "quest_generate", UUID.randomUUID().toString(),
                    LedgerSqlSupport.sha256Hex("qgen-seed"), 0L, 1L, T0.toEpochMilli(), DAY,
                    "ACCEPTED", payload));
            return null;
        });
    }

    private long queryLong(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }).get();
    }

    private String queryString(String sql) throws Exception {
        return engine.read(conn -> {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getString(1) : null;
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

    private void confirmPayout(String businessId, long confirmedAtMs) throws Exception {
        execSql("UPDATE life_payout_outbox SET status='CONFIRMED', attempt_no=1, attempt_count=1, "
                + "fence_epoch=1, in_flight_recorded_at_ms=" + confirmedAtMs + ", dispatched_at_ms="
                + confirmedAtMs + " WHERE business_id='" + businessId + "'");
    }

    private FoundApplyResult confirmViaMock(MockLifeLedgerPort mock, String businessId) throws Exception {
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, mock.acquireDispatchRight(businessId, T0));
        assertEquals(ProcedureBResult.COMMITTED, mock.commitAttempt(businessId, 1, 1, T0));
        MockQueryResult query = mock.queryByBusinessId(businessId);
        assertTrue(query instanceof MockQueryResult.FoundCommitted);
        LedgerEntryRecord entry = ((MockQueryResult.FoundCommitted) query).entry();
        return mock.applyFoundCommitted(businessId, entry, null, T0);
    }

    private long totalXp(int jobId) throws Exception {
        return queryLong("SELECT COALESCE((SELECT total_xp FROM life_job_progress "
                + "WHERE player_uuid='" + PLAYER + "' AND job_id=" + jobId + "),0)");
    }

    @Test
    void threeClaimsCreateAcceptancesAndWaitingReservation() throws Exception {
        seedSet(fingerprint());
        ClaimResult first = claims.claimSlot(PLAYER, DAY, 0, "req-0");
        assertEquals(Outcome.ACCEPTED, first.outcome());
        assertEquals("life_quest:" + DAY + ":" + PLAYER + ":0", first.payoutBusinessId());
        assertNull(first.bonusReservationId());
        assertEquals(QuestSlotStatus.CLAIMING.code(),
                queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='" + PLAYER
                        + "' AND day_key='" + DAY + "' AND slot=0"));
        ClaimResult second = claims.claimSlot(PLAYER, DAY, 1, "req-1");
        assertEquals(Outcome.ACCEPTED, second.outcome());
        ClaimResult third = claims.claimSlot(PLAYER, DAY, 2, "req-2");
        assertEquals(Outcome.ACCEPTED, third.outcome());
        assertEquals(QuestBonusReconciler.bonusBusinessId(PLAYER, DAY), third.bonusReservationId());
        assertEquals(3, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals("WAITING_SLOT_SETTLEMENT", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        // duplicate replay: same request id returns original with zero new writes
        ClaimResult replay = claims.claimSlot(PLAYER, DAY, 0, "req-0");
        assertEquals(Outcome.DUPLICATE_REPLAY, replay.outcome());
        assertEquals(first.payoutBusinessId(), replay.payoutBusinessId());
        assertEquals(3, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances WHERE player_uuid='"
                + PLAYER + "'"));
        // same request id, different slot content -> REQUEST_ID_CONFLICT
        assertEquals(Outcome.REQUEST_ID_CONFLICT, claims.claimSlot(PLAYER, DAY, 1, "req-0").outcome());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S3_REQUEST_ID_CONFLICT'"));
    }

    @Test
    void bonusEnqueuesOnceAfterAllSlotsConfirm() throws Exception {
        seedSet(fingerprint());
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        claims.claimSlot(PLAYER, DAY, 2, "req-2");
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":0", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":1", T0.toEpochMilli());
        long confirmMs = T0.toEpochMilli() + 60_000L;
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":2", confirmMs);
        ReconcileResult enqueued = reconciler.reconcile(PLAYER, DAY, true, confirmMs);
        assertEquals(QuestBonusReconciler.Outcome.ENQUEUED, enqueued.outcome());
        String bonusId = QuestBonusReconciler.bonusBusinessId(PLAYER, DAY);
        assertEquals(bonusId, enqueued.bonusBusinessId());
        assertEquals(250_000L, queryLong("SELECT gross_minor FROM life_payout_outbox "
                + "WHERE business_id='" + bonusId + "'"));
        assertEquals("OUTBOX_ENQUEUED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        ReconcileResult again = reconciler.reconcile(PLAYER, DAY, true, confirmMs);
        assertEquals(QuestBonusReconciler.Outcome.ALREADY_ENQUEUED, again.outcome());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
    }

    @Test
    void bonusVoidsImmediatelyWhenASlotIsQuarantinedAtCreation() throws Exception {
        seedSet(fingerprint());
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        execSql("UPDATE life_payout_outbox SET status='UNPROVABLE_QUARANTINED', attempt_no=1, "
                + "attempt_count=1, fence_epoch=1, in_flight_recorded_at_ms=1 WHERE business_id='life_quest:"
                + DAY + ":" + PLAYER + ":1'");
        ClaimResult third = claims.claimSlot(PLAYER, DAY, 2, "req-2");
        assertEquals(Outcome.ACCEPTED, third.outcome());
        assertEquals("VOIDED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        assertEquals(QuestBonusReconciler.Outcome.ALREADY_VOIDED,
                reconciler.reconcile(PLAYER, DAY, true, T0.toEpochMilli()).outcome());
        // acceptances are immutable evidence: still all three rows present
        assertEquals(3, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances WHERE player_uuid='"
                + PLAYER + "'"));
    }

    @Test
    void unhealthyReconcileWaitsThenHealthyRecoveryEnqueues() throws Exception {
        seedSet(fingerprint());
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        claims.claimSlot(PLAYER, DAY, 2, "req-2");
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":0", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":1", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":2", T0.toEpochMilli());
        long diag = T0.toEpochMilli() + 5_000L;
        assertEquals(QuestBonusReconciler.Outcome.WAITING,
                reconciler.reconcile(PLAYER, DAY, false, diag).outcome());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        // R1: same-process recovery re-evaluates durable WAITING before new acceptance resumes
        assertEquals(QuestBonusReconciler.Outcome.ENQUEUED,
                reconciler.reconcile(PLAYER, DAY, true, diag).outcome());
    }

    @Test
    void expiredDayAndCatalogUnavailableClaimsWriteNothing() throws Exception {
        seedSet(fingerprint());
        clock.set(Instant.parse("2026-12-14T10:00:00+09:00"));
        assertEquals(Outcome.EXPIRED_DAY_ROLLOVER, claims.claimSlot(PLAYER, DAY, 0, "req-late").outcome());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
    }

    @Test
    void catalogUnavailableClaimHoldsWithoutQuarantine() throws Exception {
        seedSet(fingerprint());
        QuestClaimService noCatalog = new QuestClaimService(engine, clock,
                version -> Optional.empty(), () -> false);
        assertEquals(Outcome.CATALOG_UNAVAILABLE, noCatalog.claimSlot(PLAYER, DAY, 0, "req-cat").outcome());
        assertEquals(0, queryLong("SELECT quarantined FROM life_daily_quest_sets WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
    }

    @Test
    void corruptSetClaimQuarantinesViaSeparateCommand() throws Exception {
        seedSet("0".repeat(64));
        assertEquals(Outcome.QUEST_SET_QUARANTINED, claims.claimSlot(PLAYER, DAY, 0, "req-bad").outcome());
        assertEquals(1, queryLong("SELECT quarantined FROM life_daily_quest_sets WHERE player_uuid='"
                + PLAYER + "'"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_audit_log "
                + "WHERE category='S6_CORRUPT_QUEST_SET_QUARANTINED'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
        // second claim hits the pre-gate
        assertEquals(Outcome.QUEST_SET_QUARANTINED, claims.claimSlot(PLAYER, DAY, 0, "req-bad-2").outcome());
    }

    @Test
    void quarantineCasBindsSnapshotStateVersion() throws Exception {
        seedSet(fingerprint());
        QuestSetRepository.Snapshot snapshot = QuestSetRepository.loadSnapshot(engine, PLAYER, DAY);
        assertEquals(1L, snapshot.set().stateVersion());
        boolean wrong = QuestSetRepository.quarantineQuestSet(engine, PLAYER, DAY,
                1, fingerprint(), 999L, "stale", T0.toEpochMilli());
        assertTrue(!wrong);
        assertEquals(0, queryLong("SELECT quarantined FROM life_daily_quest_sets WHERE player_uuid='"
                + PLAYER + "'"));
    }

    // F2-N1: B5 CONFIRMED in one tx claims the slot + grants slot XP once, enqueues the bonus
    // on the third confirmation, and grants the frozen-target 500 XP when the bonus confirms.
    @Test
    void b5ConfirmClaimsSlotGrantsXpOnceAndEnqueuesBonusInSameTx() throws Exception {
        seedSet(fingerprint());
        MockLifeLedgerPort mock = new MockLifeLedgerPort(engine, clock);
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        String slot0 = "life_quest:" + DAY + ":" + PLAYER + ":0";
        assertEquals(FoundApplyResult.APPLIED, confirmViaMock(mock, slot0));
        assertEquals(QuestSlotStatus.CLAIMED.code(),
                queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='" + PLAYER
                        + "' AND day_key='" + DAY + "' AND slot=0"));
        assertEquals(2, queryLong("SELECT quest_slot_version FROM life_daily_quests "
                + "WHERE player_uuid='" + PLAYER + "' AND slot=0"));
        assertEquals(250L, totalXp(0));
        // already-applied re-check grants nothing twice
        LedgerEntryRecord again = ((MockQueryResult.FoundCommitted)
                mock.queryByBusinessId(slot0)).entry();
        assertEquals(FoundApplyResult.ALREADY_APPLIED, mock.applyFoundCommitted(slot0, again, null, T0));
        assertEquals(250L, totalXp(0));

        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        claims.claimSlot(PLAYER, DAY, 2, "req-2");
        assertEquals(FoundApplyResult.APPLIED,
                confirmViaMock(mock, "life_quest:" + DAY + ":" + PLAYER + ":1"));
        assertEquals(600L, totalXp(3));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        assertEquals(FoundApplyResult.APPLIED,
                confirmViaMock(mock, "life_quest:" + DAY + ":" + PLAYER + ":2"));
        assertEquals(1_200L, totalXp(4));
        String bonusId = QuestBonusReconciler.bonusBusinessId(PLAYER, DAY);
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS' AND status='PENDING_SEND'"));
        assertEquals("OUTBOX_ENQUEUED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        // bonus B5 grants exactly 500 XP to the frozen bonus target job (miner, id 0), once
        assertEquals(FoundApplyResult.APPLIED, confirmViaMock(mock, bonusId));
        assertEquals(750L, totalXp(0));
        LedgerEntryRecord bonusAgain = ((MockQueryResult.FoundCommitted)
                mock.queryByBusinessId(bonusId)).entry();
        assertEquals(FoundApplyResult.ALREADY_APPLIED,
                mock.applyFoundCommitted(bonusId, bonusAgain, null, T0));
        assertEquals(750L, totalXp(0));
    }

    // F2-N1: a quarantined slot voids the bonus reservation in the branch-2 transaction.
    @Test
    void quarantinedSlotVoidsBonusInBranch2Tx() throws Exception {
        seedSet(fingerprint());
        MockLifeLedgerPort mock = new MockLifeLedgerPort(engine, clock);
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        claims.claimSlot(PLAYER, DAY, 2, "req-2");
        assertEquals(FoundApplyResult.APPLIED,
                confirmViaMock(mock, "life_quest:" + DAY + ":" + PLAYER + ":0"));
        String slot1 = "life_quest:" + DAY + ":" + PLAYER + ":1";
        assertEquals(ProcedureAResult.DISPATCH_RIGHT_ACQUIRED, mock.acquireDispatchRight(slot1, T0));
        assertEquals(ProcedureBResult.COMMITTED, mock.commitAttempt(slot1, 1, 1, T0));
        execSql("UPDATE mock_ledger_entries SET fingerprint_sha256='" + "c".repeat(64)
                + "' WHERE business_id='" + slot1 + "'");
        LedgerEntryRecord bad = ((MockQueryResult.FoundCommitted)
                mock.queryByBusinessId(slot1)).entry();
        assertEquals(FoundApplyResult.QUARANTINED_BRANCH_2,
                mock.applyFoundCommitted(slot1, bad, null, T0));
        assertEquals("VOIDED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        assertEquals(QuestSlotStatus.CLAIMING.code(),
                queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='" + PLAYER
                        + "' AND slot=1"));
        assertEquals(0L, totalXp(3));
    }

    // F2-N1 wiring: normalization (startup/maintenance-return path) re-evaluates WAITING
    // reservations; under MAINTENANCE the enqueue defers, after return it lands exactly once.
    @Test
    void normalizeSweepReevaluatesWaitingBonusAndDefersUnderMaintenance() throws Exception {
        seedSet(fingerprint());
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        claims.claimSlot(PLAYER, DAY, 2, "req-2");
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":0", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":1", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":2", T0.toEpochMilli());
        MockLifeLedgerPort mock = new MockLifeLedgerPort(engine, clock);
        mock.setCoreLocalState(dev.fugu.life.ledger.CoreLocalState.MAINTENANCE);
        mock.normalizeInFlight();
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        assertEquals("WAITING_SLOT_SETTLEMENT", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        mock.setCoreLocalState(dev.fugu.life.ledger.CoreLocalState.ACTIVE);
        mock.normalizeInFlight();
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        assertEquals("OUTBOX_ENQUEUED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
    }

    // F2-N1 wiring: POISONED recovery runs the bonus sweep between reopen and normalization.
    @Test
    void poisonedRecoverySweepEnqueuesWaitingBonus() throws Exception {
        seedSet(fingerprint());
        MockLifeLedgerPort mock = new MockLifeLedgerPort(engine, clock);
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        claims.claimSlot(PLAYER, DAY, 1, "req-1");
        claims.claimSlot(PLAYER, DAY, 2, "req-2");
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":0", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":1", T0.toEpochMilli());
        confirmPayout("life_quest:" + DAY + ":" + PLAYER + ":2", T0.toEpochMilli());
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        assertThrows(OutcomeUnknownException.class, () -> engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("UPDATE life_profiles SET state_version=state_version+1 "
                        + "WHERE player_uuid='" + PLAYER + "'");
            }
            return null;
        }));
        assertFalse(engine.isPoisoned());
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
        assertEquals("OUTBOX_ENQUEUED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='" + PLAYER + "'"));
        // mock reference kept explicit: its constructor registered the recovery sweep
        assertTrue(mock.coreLocalState() != null);
    }

    // F2-P2: claim CAS is quest_slot_version-bound; an unknown commit outcome is PENDING_UNKNOWN.
    @Test
    void claimOutcomeUnknownIsPendingUnknownAndRetrySucceedsOnce() throws Exception {
        seedSet(fingerprint());
        engine.setNextFault(TxFault.FAIL_COMMIT_AFTER_WORK);
        ClaimResult unknown = claims.claimSlot(PLAYER, DAY, 0, "req-fault");
        assertEquals(Outcome.PENDING_UNKNOWN, unknown.outcome());
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
        assertEquals(0, queryLong("SELECT COUNT(*) FROM life_payout_outbox"));
        assertEquals(QuestSlotStatus.COMPLETED.code(),
                queryLong("SELECT status FROM life_daily_quests WHERE player_uuid='" + PLAYER
                        + "' AND slot=0"));
        assertEquals(0, queryLong("SELECT quest_slot_version FROM life_daily_quests "
                + "WHERE player_uuid='" + PLAYER + "' AND slot=0"));
        ClaimResult retry = claims.claimSlot(PLAYER, DAY, 0, "req-fault");
        assertEquals(Outcome.ACCEPTED, retry.outcome());
        assertEquals(1, queryLong("SELECT quest_slot_version FROM life_daily_quests "
                + "WHERE player_uuid='" + PLAYER + "' AND slot=0"));
        assertEquals(1, queryLong("SELECT COUNT(*) FROM life_quest_claim_acceptances"));
    }

    // P1-4 (quest XP path in MockLifeLedgerPort.grantQuestXpInTx): the slot reward crossing
    // Lv25 assigns slot2 (0,1) in the same UPDATE and bumps skill_assign_version.
    @Test
    void questXpLv25CrossingAssignsSecondSlotAndBumpsVersion() throws Exception {
        seedSet(fingerprint());
        long xpInLevel = LifeXpCurve.xpToNextLevel(24) - 100L;
        long totalXp = LifeXpCurve.cumulativeXpToLevel(24) + xpInLevel;
        execSql("INSERT INTO life_job_progress(player_uuid, job_id, level, xp_in_level, total_xp, "
                + "xp_carry_rem, slot1_skill_ord, slot2_skill_ord, skill_assign_version) VALUES('"
                + PLAYER + "',0,24," + xpInLevel + "," + totalXp + ",0,0,0,0)");
        MockLifeLedgerPort mock = new MockLifeLedgerPort(engine, clock);
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        assertEquals(FoundApplyResult.APPLIED,
                confirmViaMock(mock, "life_quest:" + DAY + ":" + PLAYER + ":0"));
        String where = " WHERE player_uuid='" + PLAYER + "' AND job_id=0";
        assertEquals(25, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(150, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(totalXp + 250L, queryLong("SELECT total_xp FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }

    // P1-3 (quest XP path): reaching Lv100 stores xp_in_level=0 and xp_carry_rem=0.
    @Test
    void questXpLv100StoresZeroInLevelAndCarry() throws Exception {
        seedSet(fingerprint());
        long xpInLevel = LifeXpCurve.xpToNextLevel(99) - 10L;
        long totalXp = LifeXpCurve.cumulativeXpToLevel(99) + xpInLevel;
        execSql("INSERT INTO life_job_progress(player_uuid, job_id, level, xp_in_level, total_xp, "
                + "xp_carry_rem, slot1_skill_ord, slot2_skill_ord, skill_assign_version) VALUES('"
                + PLAYER + "',0,99," + xpInLevel + "," + totalXp + ",0,0,1,5)");
        MockLifeLedgerPort mock = new MockLifeLedgerPort(engine, clock);
        claims.claimSlot(PLAYER, DAY, 0, "req-0");
        assertEquals(FoundApplyResult.APPLIED,
                confirmViaMock(mock, "life_quest:" + DAY + ":" + PLAYER + ":0"));
        String where = " WHERE player_uuid='" + PLAYER + "' AND job_id=0";
        assertEquals(100, queryLong("SELECT level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_in_level FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT xp_carry_rem FROM life_job_progress" + where));
        assertEquals(totalXp + 250L, queryLong("SELECT total_xp FROM life_job_progress" + where));
        assertEquals(0, queryLong("SELECT slot1_skill_ord FROM life_job_progress" + where));
        assertEquals(1, queryLong("SELECT slot2_skill_ord FROM life_job_progress" + where));
        assertEquals(5, queryLong("SELECT skill_assign_version FROM life_job_progress" + where));
    }
}

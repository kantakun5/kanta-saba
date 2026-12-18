package dev.fugu.life.payout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dev.fugu.life.db.LifeSingleWriterSqliteEngine;
import dev.fugu.life.ledger.LedgerSqlSupport;
import dev.fugu.life.ledger.LifeClock;
import dev.fugu.life.payout.LifePayoutDispatcher.GatewayOutcome;
import dev.fugu.life.payout.LifePayoutDispatcher.GatewayReply;
import dev.fugu.life.payout.LifePayoutDispatcher.PayoutGateway;
import dev.fugu.life.quest.QuestBonusReconciler;

/**
 * Outbox relay state machine with a fake gateway (Slice 1), extended in
 * Slice 2A with the treasury amount pass-through, gateway timeout,
 * startup IN_FLIGHT recovery and same-transaction completion-bonus
 * re-evaluation.
 */
class LifePayoutDispatcherTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final String DAY = "2026-12-13";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");
    private static final String[] SLOT_TEMPLATES =
            {"b_miner_coal", "i_smith_repair", "e_alch_brew"};

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private List<String> logs;
    private FakeGateway gateway;
    private LifePayoutDispatcher dispatcher;

    private record Call(String idempotencyKey, UUID playerId, long netMinor,
                        long treasuryMinor, String payoutKind, String businessId) {
    }

    private static final class FakeGateway implements PayoutGateway {
        volatile boolean ready = true;
        final List<Call> calls = new ArrayList<>();
        final Queue<Object> script = new ConcurrentLinkedQueue<>();

        @Override
        public boolean isReady() {
            return ready;
        }

        @Override
        public CompletableFuture<GatewayReply> sendReward(String idempotencyKey, UUID playerId,
                                                          long netMinor, long treasuryMinor,
                                                          String payoutKind, String businessId) {
            calls.add(new Call(idempotencyKey, playerId, netMinor, treasuryMinor,
                    payoutKind, businessId));
            Object next = script.poll();
            if (next instanceof RuntimeException failure) {
                throw failure;
            }
            if (next instanceof GatewayReply reply) {
                return CompletableFuture.completedFuture(reply);
            }
            if (next instanceof CompletableFuture<?> future) {
                @SuppressWarnings("unchecked")
                CompletableFuture<GatewayReply> typed = (CompletableFuture<GatewayReply>) future;
                return typed;
            }
            return CompletableFuture.completedFuture(
                    new GatewayReply(GatewayOutcome.COMMITTED, "op-ok"));
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        engine = LifeSingleWriterSqliteEngine.open(tempDir.resolve("life.db"));
        clock = new LifeClock(T0);
        logs = new ArrayList<>();
        gateway = new FakeGateway();
        dispatcher = new LifePayoutDispatcher(engine, clock, gateway, logs::add);
    }

    @AfterEach
    void tearDown() {
        if (engine != null) {
            engine.close();
        }
    }

    private void seedOutbox(String businessId, long netMinor, long acceptedAtMs) throws Exception {
        seedOutbox(businessId, netMinor, 40L, 60L, acceptedAtMs);
    }

    private void seedOutbox(String businessId, long netMinor, long treasuryMinor,
                            long burnMinor, long acceptedAtMs) throws Exception {
        long gross = netMinor + treasuryMinor + burnMinor;
        long taxDelta = treasuryMinor + burnMinor;
        engine.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_payout_outbox(business_id, payout_kind, player_uuid, "
                            + "source_event_id, idempotency_key, day_key, accepted_at_ms, "
                            + "tax_policy_version, deployment_id, control_epoch, "
                            + "origin_state_version, gross_minor, net_minor, tax_delta_minor, "
                            + "treasury_minor, burn_minor, amount_set_hash, fingerprint_sha256, "
                            + "status) VALUES(?, 'LIFE_QUEST', ?, ?, ?, '2026-12-13', ?, 'v1', "
                            + "?, 1, 0, ?, ?, ?, ?, ?, ?, ?, 'PENDING_SEND')")) {
                ps.setString(1, businessId);
                ps.setString(2, PLAYER);
                ps.setString(3, businessId);
                ps.setString(4, businessId);
                ps.setLong(5, acceptedAtMs);
                ps.setString(6, LedgerSqlSupport.SANDBOX_DEPLOYMENT_ID);
                ps.setLong(7, gross);
                ps.setLong(8, netMinor);
                ps.setLong(9, taxDelta);
                ps.setLong(10, treasuryMinor);
                ps.setLong(11, burnMinor);
                ps.setString(12, LedgerSqlSupport.sha256Hex(businessId + ":amount"));
                ps.setString(13, LedgerSqlSupport.sha256Hex(businessId + ":fingerprint"));
                ps.executeUpdate();
            }
            return null;
        });
    }

    /**
     * Seeds the frozen quest set, its three slots, the three immutable claim
     * acceptances, a WAITING completion-bonus reservation and the three slot
     * outbox rows. Slots 0/1 are already CONFIRMED; slot 2 stays PENDING_SEND
     * so the next dispatch settles the last slot.
     */
    private void seedBonusScenario() throws Exception {
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + PLAYER + "',1,0,"
                        + T0.toEpochMilli() + ")");
                st.executeUpdate("INSERT INTO life_daily_quest_sets(player_uuid, day_key, "
                        + "quest_def_version, catalog_fingerprint_sha256, tax_policy_version, "
                        + "initial_main_job_0, initial_main_job_1, bonus_target_job) VALUES('"
                        + PLAYER + "','" + DAY + "',1,'" + LedgerSqlSupport.sha256Hex("catalog")
                        + "','v1',0,3,0)");
                int[] jobs = {0, 3, 4};
                int[] goals = {10, 5, 3};
                long[] rewards = {100_000L, 250_000L, 400_000L};
                long[] xps = {250L, 600L, 1_200L};
                for (int slot = 0; slot < 3; slot++) {
                    st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, "
                            + "tier, job_id, initial_template_id, template_id, goal, progress, "
                            + "reward_minor, reward_xp, status) VALUES('" + PLAYER + "','" + DAY
                            + "'," + slot + "," + slot + "," + jobs[slot] + ",'"
                            + SLOT_TEMPLATES[slot] + "','" + SLOT_TEMPLATES[slot] + "',"
                            + goals[slot] + "," + goals[slot] + "," + rewards[slot] + ","
                            + xps[slot] + ",1)");
                }
                for (int slot = 0; slot < 3; slot++) {
                    st.executeUpdate("INSERT INTO life_quest_claim_acceptances(player_uuid, "
                            + "day_key, slot, quest_def_version, template_id, quest_slot_version, "
                            + "claim_request_id, payout_business_id, accepted_at_ms, "
                            + "tax_policy_version, bonus_target_job) VALUES('" + PLAYER + "','"
                            + DAY + "'," + slot + ",1,'" + SLOT_TEMPLATES[slot] + "',0,'req-"
                            + slot + "','life_quest:" + DAY + ":" + PLAYER + ":" + slot + "',"
                            + (T0.toEpochMilli() + slot * 1_000L) + ",'v1',0)");
                }
                st.executeUpdate("INSERT INTO life_quest_bonus_reservations(player_uuid, "
                        + "day_key, quest_def_version, bonus_target_job, bonus_business_id, "
                        + "tax_policy_version, reserved_at_ms, trigger_slot, status) VALUES('"
                        + PLAYER + "','" + DAY + "',1,0,'"
                        + QuestBonusReconciler.bonusBusinessId(PLAYER, DAY) + "','v1',"
                        + (T0.toEpochMilli() + 2_000L) + ",2,'WAITING_SLOT_SETTLEMENT')");
            }
            return null;
        });
        for (int slot = 0; slot < 3; slot++) {
            seedOutbox("life_quest:" + DAY + ":" + PLAYER + ":" + slot, 900L,
                    T0.toEpochMilli() + slot * 1_000L);
        }
        execSql("UPDATE life_payout_outbox SET status='CONFIRMED', attempt_no=1, "
                + "attempt_count=1, fence_epoch=1, in_flight_recorded_at_ms="
                + T0.toEpochMilli() + ", dispatched_at_ms=" + T0.toEpochMilli()
                + " WHERE business_id IN ('life_quest:" + DAY + ":" + PLAYER + ":0',"
                + "'life_quest:" + DAY + ":" + PLAYER + ":1')");
    }

    /**
     * Seeds slot 0 in CLAIMING (status=2, quest_slot_version=2) with its claim
     * acceptance and PENDING_SEND LIFE_QUEST outbox, profile state_version=5,
     * plus COMPLETED slots 1/2 and a WAITING bonus reservation so bonus
     * re-evaluation sees a full three-acceptance set.
     */
    private void seedClaimingSlot() throws Exception {
        engine.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                st.executeUpdate("INSERT INTO life_profiles(player_uuid, state_version, "
                        + "main_jobs_version, updated_at_ms) VALUES('" + PLAYER + "',5,0,0)");
                st.executeUpdate("INSERT INTO life_daily_quest_sets(player_uuid, day_key, "
                        + "quest_def_version, catalog_fingerprint_sha256, tax_policy_version, "
                        + "initial_main_job_0, initial_main_job_1, bonus_target_job) VALUES('"
                        + PLAYER + "','" + DAY + "',1,'" + LedgerSqlSupport.sha256Hex("catalog")
                        + "','v1',0,3,0)");
                int[] jobs = {0, 3, 4};
                int[] goals = {10, 5, 3};
                long[] rewards = {100_000L, 250_000L, 400_000L};
                long[] xps = {250L, 600L, 1_200L};
                int[] statuses = {2, 1, 1};
                long[] versions = {2L, 0L, 0L};
                for (int slot = 0; slot < 3; slot++) {
                    st.executeUpdate("INSERT INTO life_daily_quests(player_uuid, day_key, slot, "
                            + "tier, job_id, initial_template_id, template_id, goal, progress, "
                            + "reward_minor, reward_xp, status, quest_slot_version) VALUES('"
                            + PLAYER + "','" + DAY + "'," + slot + "," + slot + "," + jobs[slot]
                            + ",'" + SLOT_TEMPLATES[slot] + "','" + SLOT_TEMPLATES[slot] + "',"
                            + goals[slot] + "," + goals[slot] + "," + rewards[slot] + ","
                            + xps[slot] + "," + statuses[slot] + "," + versions[slot] + ")");
                }
                for (int slot = 0; slot < 3; slot++) {
                    st.executeUpdate("INSERT INTO life_quest_claim_acceptances(player_uuid, "
                            + "day_key, slot, quest_def_version, template_id, quest_slot_version, "
                            + "claim_request_id, payout_business_id, accepted_at_ms, "
                            + "tax_policy_version, bonus_target_job) VALUES('" + PLAYER + "','"
                            + DAY + "'," + slot + ",1,'" + SLOT_TEMPLATES[slot] + "',0,'req-"
                            + slot + "','life_quest:" + DAY + ":" + PLAYER + ":" + slot + "',"
                            + (T0.toEpochMilli() + slot * 1_000L) + ",'v1',0)");
                }
                st.executeUpdate("INSERT INTO life_quest_bonus_reservations(player_uuid, "
                        + "day_key, quest_def_version, bonus_target_job, bonus_business_id, "
                        + "tax_policy_version, reserved_at_ms, trigger_slot, status) VALUES('"
                        + PLAYER + "','" + DAY + "',1,0,'"
                        + QuestBonusReconciler.bonusBusinessId(PLAYER, DAY) + "','v1',"
                        + (T0.toEpochMilli() + 2_000L) + ",2,'WAITING_SLOT_SETTLEMENT')");
            }
            return null;
        });
        seedOutbox("life_quest:" + DAY + ":" + PLAYER + ":0", 900L, T0.toEpochMilli());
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

    private String statusOf(String businessId) throws Exception {
        return queryString("SELECT status FROM life_payout_outbox WHERE business_id='"
                + businessId + "'");
    }

    private void awaitStatus(String businessId, String expected, long timeoutMillis)
            throws Exception {
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (expected.equals(statusOf(businessId))) {
                return;
            }
            Thread.sleep(10L);
        }
    }

    @Test
    void committedConfirmsWithAttemptAndFenceOne() throws Exception {
        seedOutbox("life_quest:2026-12-13:" + PLAYER + ":0", 90_000L, T0.toEpochMilli());
        dispatcher.dispatchPending();
        String businessId = "life_quest:2026-12-13:" + PLAYER + ":0";
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(1L, queryLong("SELECT fence_epoch FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(1L, queryLong("SELECT COUNT(*) FROM life_payout_outbox WHERE business_id='"
                + businessId + "' AND in_flight_recorded_at_ms IS NOT NULL"));
        assertEquals(1, gateway.calls.size());
        LifePayoutDispatcherTest.Call call = gateway.calls.get(0);
        assertEquals(businessId, call.idempotencyKey());
        assertEquals(UUID.fromString(PLAYER), call.playerId());
        assertEquals(90_000L, call.netMinor());
        assertEquals(40L, call.treasuryMinor());
        assertEquals("LIFE_QUEST", call.payoutKind());
        assertEquals(businessId, call.businessId());
    }

    @Test
    void retryableUnknownReturnsToUnknownPendingThenResendSameKeyConfirms() throws Exception {
        String businessId = "life_pay:2026-12-13:" + PLAYER + ":7";
        seedOutbox(businessId, 250L, T0.toEpochMilli());
        gateway.script.add(new GatewayReply(GatewayOutcome.RETRYABLE_UNKNOWN, null));
        gateway.script.add(new GatewayReply(GatewayOutcome.COMMITTED, "op-2"));
        dispatcher.dispatchPending();
        assertEquals("UNKNOWN_PENDING", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(2L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(2L, queryLong("SELECT fence_epoch FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(2, gateway.calls.size());
        assertEquals(gateway.calls.get(0).idempotencyKey(), gateway.calls.get(1).idempotencyKey());
    }

    @Test
    void notReadyLeavesRowsUntouched() throws Exception {
        String businessId = "life_quest:2026-12-13:" + PLAYER + ":1";
        seedOutbox(businessId, 10_000L, T0.toEpochMilli());
        gateway.ready = false;
        dispatcher.dispatchPending();
        assertEquals("PENDING_SEND", statusOf(businessId));
        assertEquals(0L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertTrue(gateway.calls.isEmpty());
    }

    @Test
    void permanentRejectedQuarantinesAndLogs() throws Exception {
        String businessId = "life_quest:2026-12-13:" + PLAYER + ":2";
        seedOutbox(businessId, 10_000L, T0.toEpochMilli());
        gateway.script.add(new GatewayReply(GatewayOutcome.PERMANENT_REJECTED, "op-bad"));
        dispatcher.dispatchPending();
        assertEquals("UNPROVABLE_QUARANTINED", statusOf(businessId));
        assertTrue(logs.stream().anyMatch(line -> line.contains(businessId)), logs.toString());
        assertEquals(1, gateway.calls.size());
    }

    @Test
    void bothNonPositiveAmountsConfirmWithoutGatewayCall() throws Exception {
        String businessId = "life_quest:2026-12-13:" + PLAYER + ":0";
        seedOutbox(businessId, 0L, 0L, 100L, T0.toEpochMilli());
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertTrue(gateway.calls.isEmpty());
    }

    @Test
    void zeroNetWithPositiveTreasuryStillCallsGateway() throws Exception {
        String businessId = "life_pay:2026-12-13:" + PLAYER + ":3";
        seedOutbox(businessId, 0L, 777L, 60L, T0.toEpochMilli());
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(1, gateway.calls.size());
        assertEquals(0L, gateway.calls.get(0).netMinor());
        assertEquals(777L, gateway.calls.get(0).treasuryMinor());
        assertEquals(businessId, gateway.calls.get(0).idempotencyKey());
    }

    @Test
    void failedFutureReturnsToUnknownPending() throws Exception {
        String businessId = "life_pay:2026-12-13:" + PLAYER + ":9";
        seedOutbox(businessId, 500L, T0.toEpochMilli());
        CompletableFuture<GatewayReply> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("gateway down"));
        gateway.script.add(failed);
        dispatcher.dispatchPending();
        assertEquals("UNKNOWN_PENDING", statusOf(businessId));
        assertEquals(1, gateway.calls.size());
    }

    @Test
    void processingOrderIsAcceptedAtThenBusinessId() throws Exception {
        String later = "life_quest:2026-12-13:" + PLAYER + ":2";
        String earlier = "life_quest:2026-12-13:" + PLAYER + ":0";
        seedOutbox(later, 100L, T0.toEpochMilli() + 1_000L);
        seedOutbox(earlier, 100L, T0.toEpochMilli());
        dispatcher.dispatchPending();
        assertEquals(2, gateway.calls.size());
        assertEquals(earlier, gateway.calls.get(0).businessId());
        assertEquals(later, gateway.calls.get(1).businessId());
    }

    @Test
    void gatewayTimeoutReturnsToUnknownPendingAndLateCompletionIsIgnored() throws Exception {
        String businessId = "life_pay:2026-12-13:" + PLAYER + ":11";
        seedOutbox(businessId, 500L, T0.toEpochMilli());
        LifePayoutDispatcher impatient =
                new LifePayoutDispatcher(engine, clock, gateway, logs::add, 50L);
        CompletableFuture<GatewayReply> neverCompletes = new CompletableFuture<>();
        gateway.script.add(neverCompletes);
        impatient.dispatchPending();
        awaitStatus(businessId, "UNKNOWN_PENDING", 3_000L);
        assertEquals("UNKNOWN_PENDING", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        // A late completion must not move the row: the attempt binding is
        // already settled and the timed-out future ignores its source.
        neverCompletes.complete(new GatewayReply(GatewayOutcome.COMMITTED, "op-late"));
        Thread.sleep(200L);
        assertEquals("UNKNOWN_PENDING", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(1, gateway.calls.size());
    }

    @Test
    void recoverInFlightReturnsStrandedRowsKeepingCountersThenRedispatchesSameKey()
            throws Exception {
        String businessId = "life_pay:2026-12-13:" + PLAYER + ":12";
        seedOutbox(businessId, 250L, T0.toEpochMilli());
        execSql("UPDATE life_payout_outbox SET status='IN_FLIGHT', attempt_no=1, "
                + "attempt_count=1, fence_epoch=1, in_flight_recorded_at_ms="
                + T0.toEpochMilli() + " WHERE business_id='" + businessId + "'");
        int recovered = dispatcher.recoverInFlight();
        assertEquals(1, recovered);
        assertEquals("UNKNOWN_PENDING", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(1L, queryLong("SELECT attempt_count FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(1L, queryLong("SELECT fence_epoch FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(T0.toEpochMilli(), queryLong(
                "SELECT in_flight_recorded_at_ms FROM life_payout_outbox WHERE business_id='"
                        + businessId + "'"));
        assertTrue(logs.stream().anyMatch(
                line -> line.contains("life payout recovered IN_FLIGHT rows=1")), logs.toString());
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(2L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(2L, queryLong("SELECT fence_epoch FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertEquals(1, gateway.calls.size());
        assertEquals(businessId, gateway.calls.get(0).idempotencyKey());
    }

    @Test
    void lastSlotConfirmationEnqueuesBonusInSameTxAndNextDispatchSendsIt() throws Exception {
        seedBonusScenario();
        String bonusId = QuestBonusReconciler.bonusBusinessId(PLAYER, DAY);
        String slot2 = "life_quest:" + DAY + ":" + PLAYER + ":2";
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(slot2));
        assertEquals("PENDING_SEND", queryString(
                "SELECT status FROM life_payout_outbox WHERE business_id='" + bonusId + "'"));
        assertEquals("OUTBOX_ENQUEUED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='"
                        + PLAYER + "'"));
        assertEquals(1, gateway.calls.size());
        assertEquals(slot2, gateway.calls.get(0).businessId());
        assertEquals("LIFE_QUEST", gateway.calls.get(0).payoutKind());
        // The bonus outbox created inside the settle transaction is picked up
        // by the next dispatch and delivered like any other row.
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", queryString(
                "SELECT status FROM life_payout_outbox WHERE business_id='" + bonusId + "'"));
        assertEquals(2, gateway.calls.size());
        assertEquals("LIFE_QUEST_BONUS", gateway.calls.get(1).payoutKind());
        assertEquals(bonusId, gateway.calls.get(1).businessId());
        assertEquals(bonusId, gateway.calls.get(1).idempotencyKey());
    }

    @Test
    void quarantinedLastSlotVoidsWaitingBonusViaDispatcher() throws Exception {
        seedBonusScenario();
        gateway.script.add(new GatewayReply(GatewayOutcome.PERMANENT_REJECTED, "op-bad"));
        dispatcher.dispatchPending();
        String slot2 = "life_quest:" + DAY + ":" + PLAYER + ":2";
        assertEquals("UNPROVABLE_QUARANTINED", statusOf(slot2));
        assertEquals("VOIDED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='"
                        + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
    }

    // §3.2.4: a CONFIRMED LIFE_QUEST settle moves CLAIMING(2) -> CLAIMED(3) in the
    // same transaction (quest_slot_version +1, profile state_version/updated_at_ms
    // refreshed once); a second dispatch changes nothing.
    @Test
    void confirmedLifeQuestTransitionsClaimingSlotToClaimed() throws Exception {
        seedClaimingSlot();
        String businessId = "life_quest:" + DAY + ":" + PLAYER + ":0";
        String questWhere = " WHERE player_uuid='" + PLAYER + "' AND day_key='" + DAY
                + "' AND slot=0";
        String profileWhere = " WHERE player_uuid='" + PLAYER + "'";
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(3L, queryLong("SELECT status FROM life_daily_quests" + questWhere));
        assertEquals(3L, queryLong(
                "SELECT quest_slot_version FROM life_daily_quests" + questWhere));
        assertEquals(6L, queryLong("SELECT state_version FROM life_profiles" + profileWhere));
        assertEquals(T0.toEpochMilli(), queryLong(
                "SELECT updated_at_ms FROM life_profiles" + profileWhere));
        dispatcher.dispatchPending();
        assertEquals(1, gateway.calls.size());
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(3L, queryLong("SELECT status FROM life_daily_quests" + questWhere));
        assertEquals(3L, queryLong(
                "SELECT quest_slot_version FROM life_daily_quests" + questWhere));
        assertEquals(6L, queryLong("SELECT state_version FROM life_profiles" + profileWhere));
    }

    // §3.2.4: a quarantined LIFE_QUEST settle moves CLAIMING(2) -> QUARANTINED(5)
    // the same way, and the WAITING bonus reservation voids in the same pass.
    @Test
    void quarantinedLifeQuestMarksSlotQuarantined() throws Exception {
        seedClaimingSlot();
        gateway.script.add(new GatewayReply(GatewayOutcome.PERMANENT_REJECTED, "op-bad"));
        String businessId = "life_quest:" + DAY + ":" + PLAYER + ":0";
        String questWhere = " WHERE player_uuid='" + PLAYER + "' AND day_key='" + DAY
                + "' AND slot=0";
        String profileWhere = " WHERE player_uuid='" + PLAYER + "'";
        dispatcher.dispatchPending();
        assertEquals("UNPROVABLE_QUARANTINED", statusOf(businessId));
        assertEquals(5L, queryLong("SELECT status FROM life_daily_quests" + questWhere));
        assertEquals(3L, queryLong(
                "SELECT quest_slot_version FROM life_daily_quests" + questWhere));
        assertEquals(6L, queryLong("SELECT state_version FROM life_profiles" + profileWhere));
        assertEquals(T0.toEpochMilli(), queryLong(
                "SELECT updated_at_ms FROM life_profiles" + profileWhere));
        assertEquals("VOIDED", queryString(
                "SELECT status FROM life_quest_bonus_reservations WHERE player_uuid='"
                        + PLAYER + "'"));
        assertEquals(0L, queryLong("SELECT COUNT(*) FROM life_payout_outbox "
                + "WHERE payout_kind='LIFE_QUEST_BONUS'"));
    }

    // Slice 2B: a CONFIRMED LIFE_QUEST settle notifies the quest-settled
    // listener exactly once, after the slot moved CLAIMING -> CLAIMED; a
    // re-dispatch never re-notifies.
    @Test
    void confirmedLifeQuestNotifiesQuestSettledOnce() throws Exception {
        seedClaimingSlot();
        List<UUID> notified = new ArrayList<>();
        LifePayoutDispatcher notifying = new LifePayoutDispatcher(engine, clock, gateway,
                logs::add, playerId -> {
                    notified.add(playerId);
                });
        String businessId = "life_quest:" + DAY + ":" + PLAYER + ":0";
        notifying.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(List.of(UUID.fromString(PLAYER)), notified);
        notifying.dispatchPending();
        assertEquals(List.of(UUID.fromString(PLAYER)), notified);
        assertEquals(1, gateway.calls.size());
    }

    // Slice 2B: a notifier failure is logged and swallowed; the committed
    // CONFIRMED settle (outbox + slot + profile bumps) stands.
    @Test
    void questSettledNotifierFailureIsLoggedAndDoesNotBlockConfirmation() throws Exception {
        seedClaimingSlot();
        LifePayoutDispatcher failingNotifier = new LifePayoutDispatcher(engine, clock, gateway,
                logs::add, playerId -> {
                    throw new IllegalStateException("notify boom");
                });
        String businessId = "life_quest:" + DAY + ":" + PLAYER + ":0";
        String questWhere = " WHERE player_uuid='" + PLAYER + "' AND day_key='" + DAY
                + "' AND slot=0";
        failingNotifier.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(3L, queryLong("SELECT status FROM life_daily_quests" + questWhere));
        assertTrue(logs.stream().anyMatch(
                line -> line.contains("life payout quest settled notify failed")),
                logs.toString());
    }

    // Slice 2B: a quarantined LIFE_QUEST settle (CLAIMING -> QUARANTINED)
    // notifies exactly like a confirmation.
    @Test
    void quarantinedLifeQuestNotifiesQuestSettled() throws Exception {
        seedClaimingSlot();
        List<UUID> notified = new ArrayList<>();
        LifePayoutDispatcher notifying = new LifePayoutDispatcher(engine, clock, gateway,
                logs::add, playerId -> {
                    notified.add(playerId);
                });
        gateway.script.add(new GatewayReply(GatewayOutcome.PERMANENT_REJECTED, "op-bad"));
        String businessId = "life_quest:" + DAY + ":" + PLAYER + ":0";
        notifying.dispatchPending();
        assertEquals("UNPROVABLE_QUARANTINED", statusOf(businessId));
        assertEquals(List.of(UUID.fromString(PLAYER)), notified);
    }

    // Slice 2B: RETRYABLE_UNKNOWN (UNKNOWN_PENDING) never notifies; only the
    // later successful confirmation of the same slot does, exactly once.
    @Test
    void retryableUnknownDoesNotNotifyUntilFinalConfirmation() throws Exception {
        seedClaimingSlot();
        List<UUID> notified = new ArrayList<>();
        LifePayoutDispatcher notifying = new LifePayoutDispatcher(engine, clock, gateway,
                logs::add, playerId -> {
                    notified.add(playerId);
                });
        gateway.script.add(new GatewayReply(GatewayOutcome.RETRYABLE_UNKNOWN, null));
        gateway.script.add(new GatewayReply(GatewayOutcome.COMMITTED, "op-ok"));
        String businessId = "life_quest:" + DAY + ":" + PLAYER + ":0";
        String questWhere = " WHERE player_uuid='" + PLAYER + "' AND day_key='" + DAY
                + "' AND slot=0";
        notifying.dispatchPending();
        assertEquals("UNKNOWN_PENDING", statusOf(businessId));
        assertEquals(2L, queryLong("SELECT status FROM life_daily_quests" + questWhere));
        assertTrue(notified.isEmpty(), notified.toString());
        notifying.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(3L, queryLong("SELECT status FROM life_daily_quests" + questWhere));
        assertEquals(List.of(UUID.fromString(PLAYER)), notified);
    }

    // Slice 2B: a settled outbox row without a claim acceptance (no slot to
    // transition) never notifies.
    @Test
    void settledRowWithoutAcceptanceDoesNotNotify() throws Exception {
        List<UUID> notified = new ArrayList<>();
        LifePayoutDispatcher notifying = new LifePayoutDispatcher(engine, clock, gateway,
                logs::add, playerId -> {
                    notified.add(playerId);
                });
        String businessId = "life_pay:" + DAY + ":" + PLAYER + ":7";
        seedOutbox(businessId, 250L, T0.toEpochMilli());
        notifying.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertTrue(notified.isEmpty(), notified.toString());
    }
}

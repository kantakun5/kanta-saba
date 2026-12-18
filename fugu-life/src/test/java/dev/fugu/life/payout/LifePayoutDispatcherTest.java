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

/** B-245b Slice 1: outbox relay state machine with a fake gateway. */
class LifePayoutDispatcherTest {

    @TempDir
    Path tempDir;

    private static final String PLAYER = "00000000-0000-4000-8000-000000000001";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00+09:00");

    private LifeSingleWriterSqliteEngine engine;
    private LifeClock clock;
    private List<String> logs;
    private FakeGateway gateway;
    private LifePayoutDispatcher dispatcher;

    private record Call(String idempotencyKey, UUID playerId, long netMinor,
                        String payoutKind, String businessId) {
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
                                                          long netMinor, String payoutKind,
                                                          String businessId) {
            calls.add(new Call(idempotencyKey, playerId, netMinor, payoutKind, businessId));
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
        long gross = netMinor + 100L;
        engine.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO life_payout_outbox(business_id, payout_kind, player_uuid, "
                            + "source_event_id, idempotency_key, day_key, accepted_at_ms, "
                            + "tax_policy_version, deployment_id, control_epoch, "
                            + "origin_state_version, gross_minor, net_minor, tax_delta_minor, "
                            + "treasury_minor, burn_minor, amount_set_hash, fingerprint_sha256, "
                            + "status) VALUES(?, 'LIFE_QUEST', ?, ?, ?, '2026-12-13', ?, 'v1', "
                            + "?, 1, 0, ?, ?, 100, 40, 60, ?, ?, 'PENDING_SEND')")) {
                ps.setString(1, businessId);
                ps.setString(2, PLAYER);
                ps.setString(3, businessId);
                ps.setString(4, businessId);
                ps.setLong(5, acceptedAtMs);
                ps.setString(6, LedgerSqlSupport.SANDBOX_DEPLOYMENT_ID);
                ps.setLong(7, gross);
                ps.setLong(8, netMinor);
                ps.setString(9, LedgerSqlSupport.sha256Hex(businessId + ":amount"));
                ps.setString(10, LedgerSqlSupport.sha256Hex(businessId + ":fingerprint"));
                ps.executeUpdate();
            }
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

    private String statusOf(String businessId) throws Exception {
        return queryString("SELECT status FROM life_payout_outbox WHERE business_id='"
                + businessId + "'");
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
    void nonPositiveNetConfirmsWithoutGatewayCall() throws Exception {
        String businessId = "life_quest:2026-12-13:" + PLAYER + ":0";
        seedOutbox(businessId, 0L, T0.toEpochMilli());
        dispatcher.dispatchPending();
        assertEquals("CONFIRMED", statusOf(businessId));
        assertEquals(1L, queryLong("SELECT attempt_no FROM life_payout_outbox WHERE business_id='"
                + businessId + "'"));
        assertTrue(gateway.calls.isEmpty());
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
}

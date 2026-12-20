package dev.fugu.chatai.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.chatai.ChatAiConfig;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RequestLedgerTest {

    @TempDir Path tempDir;

    private Path dbPath;
    private ChatAiDatabase database;
    private RequestLedger requests;
    private BudgetLedger budgets;
    private UUID player;
    private String consentId = "consent-1";

    @BeforeEach
    void setUp() throws Exception {
        dbPath = tempDir.resolve("chat-ai.db");
        database = new ChatAiDatabase(dbPath);
        database.initialize();
        requests = new RequestLedger(database);
        budgets = new BudgetLedger(database, localBudgetConfig());
        player = UUID.randomUUID();
        long now = System.currentTimeMillis();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                player, consentId, "hash-1", "local", "local_verified", "", "dest",
                                "model", "v1", "text", now - 1000, now + 86_400_000L, null))
                .get();
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static ChatAiConfig localBudgetConfig() {
        ChatAiConfig d = ChatAiConfig.defaults();
        return new ChatAiConfig(
                true,
                ChatAiConfig.Provider.LOCAL,
                new ChatAiConfig.Local("http://127.0.0.1:1/v1", "model-x", "", true),
                d.sarashina(),
                d.request(),
                d.limits(),
                d.answer(),
                d.history(),
                d.persona(),
                d.knowledge(),
                d.consent(),
                new ChatAiConfig.Budget(true, 500, 5_000_000L, 500_000L, 0L, 0L, 0L));
    }

    private RequestLedger.AcceptedRequest accepted(String requestId, UUID playerId) {
        return new RequestLedger.AcceptedRequest(
                requestId, playerId, "2026-12-19", 7L, 0L, "cfg-1", "local", consentId, "hash-1",
                RequestLedger.Status.ACCEPTED, 0L, 0L);
    }

    private void reserveAndSend(String requestId) throws Exception {
        requests.reserveAsync(accepted(requestId, player)).get();
        budgets
                .reserveAsync(accepted(requestId, player), new BudgetLedger.Estimate(100, 200, 0))
                .get();
        assertTrue(requests.markSentAsync(requestId, player).get());
    }

    @Test
    void commitSuccessIsAtomicAndIdempotent() throws Exception {
        reserveAndSend("req-1");
        RequestLedger.CommitSuccess commit =
                new RequestLedger.CommitSuccess(accepted("req-1", player), "質問です", "回答です", true);
        assertTrue(requests.commitSuccessAsync(commit).get());
        assertEquals(
                RequestLedger.Status.COMMITTED, requests.findAsync("req-1", player).get().orElseThrow().status());
        assertEquals(2, count("SELECT COUNT(*) FROM chat_messages WHERE request_id='req-1'"));
        assertEquals(
                1,
                count(
                        "SELECT count FROM chat_usage WHERE player_uuid='"
                                + player
                                + "' AND day_key='2026-12-19'"));

        // Read-back only: no second pair, no second count.
        assertTrue(requests.commitSuccessAsync(commit).get());
        assertEquals(2, count("SELECT COUNT(*) FROM chat_messages WHERE request_id='req-1'"));
        assertEquals(
                1,
                count(
                        "SELECT count FROM chat_usage WHERE player_uuid='"
                                + player
                                + "' AND day_key='2026-12-19'"));
        // Budget stays held until verifiable actuals are confirmed by the caller.
        assertEquals("RESERVED", budgetStatus("req-1"));
    }

    @Test
    void commitRequiresSent() throws Exception {
        requests.reserveAsync(accepted("req-1", player)).get();
        RequestLedger.CommitSuccess commit =
                new RequestLedger.CommitSuccess(accepted("req-1", player), "q", "a", true);
        assertFalse(requests.commitSuccessAsync(commit).get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
        assertEquals(0, count("SELECT COUNT(*) FROM chat_usage"));
    }

    @Test
    void commitRejectsIdentityMismatch() throws Exception {
        reserveAndSend("req-1");
        var wrongDay =
                new RequestLedger.AcceptedRequest(
                        "req-1", player, "2026-12-20", 7L, 0L, "cfg-1", "local", consentId, "hash-1",
                        RequestLedger.Status.SENT, 0L, 0L);
        assertFalse(
                requests
                        .commitSuccessAsync(new RequestLedger.CommitSuccess(wrongDay, "q", "a", true))
                        .get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
        assertEquals(
                RequestLedger.Status.SENT, requests.findAsync("req-1", player).get().orElseThrow().status());
    }

    @Test
    void commitRejectsRevokedConsentAndStaleHistoryGeneration() throws Exception {
        reserveAndSend("req-1");
        database.revokeConsentsAsync(player, System.currentTimeMillis()).get();
        assertFalse(
                requests
                        .commitSuccessAsync(
                                new RequestLedger.CommitSuccess(accepted("req-1", player), "q", "a", true))
                        .get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));

        // Fresh consent + cleared history (generation bumped): the old acceptance is stale.
        long now = System.currentTimeMillis();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                player, consentId, "hash-1", "local", "local_verified", "", "dest",
                                "model", "v1", "text", now - 1000, now + 86_400_000L, null))
                .get();
        new HistoryStore(database, ChatAiConfig.defaults().history()).clearAsync(player).get();
        assertFalse(
                requests
                        .commitSuccessAsync(
                                new RequestLedger.CommitSuccess(accepted("req-1", player), "q", "a", true))
                        .get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
        assertEquals(0, count("SELECT COUNT(*) FROM chat_usage"));
    }

    @Test
    void commitWithoutHistoryStillCountsUsage() throws Exception {
        reserveAndSend("req-1");
        assertTrue(
                requests
                        .commitSuccessAsync(
                                new RequestLedger.CommitSuccess(accepted("req-1", player), "q", "a", false))
                        .get());
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
        assertEquals(
                1,
                count(
                        "SELECT count FROM chat_usage WHERE player_uuid='"
                                + player
                                + "' AND day_key='2026-12-19'"));
    }

    @Test
    void failProvenNoneReleasesBudgetAndWritesNothing() throws Exception {
        reserveAndSend("req-1");
        assertTrue(requests.failAsync("req-1", player, true).get());
        assertEquals(
                RequestLedger.Status.FAILED, requests.findAsync("req-1", player).get().orElseThrow().status());
        assertEquals("RELEASED", budgetStatus("req-1"));
        assertEquals(0, count("SELECT COUNT(*) FROM chat_messages"));
        assertEquals(0, count("SELECT COUNT(*) FROM chat_usage"));
        // Terminal: a later commit must not resurrect it.
        assertFalse(
                requests
                        .commitSuccessAsync(
                                new RequestLedger.CommitSuccess(accepted("req-1", player), "q", "a", true))
                        .get());
    }

    @Test
    void failUnknownHoldsBudgetPending() throws Exception {
        reserveAndSend("req-1");
        assertTrue(requests.failAsync("req-1", player, false).get());
        assertEquals(
                RequestLedger.Status.UNKNOWN,
                requests.findAsync("req-1", player).get().orElseThrow().status());
        assertEquals("UNKNOWN_PENDING", budgetStatus("req-1"));
    }

    @Test
    void cancelNotSentOnlyFromAccepted() throws Exception {
        requests.reserveAsync(accepted("req-1", player)).get();
        budgets
                .reserveAsync(accepted("req-1", player), new BudgetLedger.Estimate(100, 200, 0))
                .get();
        assertTrue(requests.cancelNotSentAsync("req-1", player).get());
        assertEquals(
                RequestLedger.Status.CANCELLED,
                requests.findAsync("req-1", player).get().orElseThrow().status());
        assertEquals("RELEASED", budgetStatus("req-1"));

        reserveAndSend("req-2");
        assertFalse(requests.cancelNotSentAsync("req-2", player).get());
        assertEquals(
                RequestLedger.Status.SENT, requests.findAsync("req-2", player).get().orElseThrow().status());
    }

    @Test
    void reconcileOnStartupSettlesOnlyUnprovenStates() throws Exception {
        requests.reserveAsync(accepted("req-accepted", player)).get();
        budgets
                .reserveAsync(
                        accepted("req-accepted", player), new BudgetLedger.Estimate(100, 200, 0))
                .get();
        reserveAndSend("req-sent");
        reserveAndSend("req-committed");
        assertTrue(
                requests
                        .commitSuccessAsync(
                                new RequestLedger.CommitSuccess(
                                        accepted("req-committed", player), "q", "a", true))
                        .get());

        // Simulate restart: a fresh ledger over the same database reconciles.
        new RequestLedger(database).reconcileOnStartupAsync().get();

        assertEquals(
                RequestLedger.Status.CANCELLED,
                requests.findAsync("req-accepted", player).get().orElseThrow().status());
        assertEquals("RELEASED", budgetStatus("req-accepted"));
        assertEquals(
                RequestLedger.Status.UNKNOWN,
                requests.findAsync("req-sent", player).get().orElseThrow().status());
        assertEquals("UNKNOWN_PENDING", budgetStatus("req-sent"));
        assertEquals(
                RequestLedger.Status.COMMITTED,
                requests.findAsync("req-committed", player).get().orElseThrow().status());
    }

    @Test
    void reserveConflictFailsClosed() throws Exception {
        requests.reserveAsync(accepted("req-1", player)).get();
        var conflicting =
                new RequestLedger.AcceptedRequest(
                        "req-1", player, "2026-12-20", 7L, 0L, "cfg-1", "local", consentId, "hash-1",
                        RequestLedger.Status.ACCEPTED, 0L, 0L);
        assertThrows(ExecutionException.class, () -> requests.reserveAsync(conflicting).get());
    }

    private static void assertDailyLimitExceeded(java.util.concurrent.CompletableFuture<?> future) {
        ExecutionException failure =
                assertThrows(ExecutionException.class, future::get);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof RequestLedger.DailyLimitExceededException) {
                return;
            }
        }
        throw new AssertionError("DailyLimitExceededException not found in cause chain", failure);
    }

    private void seedUsage(UUID playerId, String dayKey, long count) throws Exception {
        try (Connection conn = raw();
                PreparedStatement ps =
                        conn.prepareStatement(
                                "INSERT INTO chat_usage(player_uuid, day_key, count) VALUES(?,?,?)"
                                        + " ON CONFLICT(player_uuid, day_key)"
                                        + " DO UPDATE SET count=excluded.count")) {
            ps.setString(1, playerId.toString());
            ps.setString(2, dayKey);
            ps.setLong(3, count);
            ps.executeUpdate();
        }
    }

    private RequestLedger.AcceptedRequest acceptedFor(String requestId, UUID playerId, String dayKey) {
        return new RequestLedger.AcceptedRequest(
                requestId, playerId, dayKey, 7L, 0L, "cfg-1", "local", consentId, "hash-1",
                RequestLedger.Status.ACCEPTED, 0L, 0L);
    }

    @Test
    void dailyLimitRejectsAfterFiftyCommittedSuccessesAcrossRestart() throws Exception {
        seedUsage(player, "2026-12-19", 50L);
        // A fresh ledger instance over the same database stands in for a restart: the
        // in-memory limiter is gone, but the durable count must still refuse the 51st.
        RequestLedger restarted = new RequestLedger(database);
        assertDailyLimitExceeded(restarted.reserveAsync(accepted("req-51", player), 50));
        assertEquals(
                0,
                count(
                        "SELECT COUNT(*) FROM chat_requests WHERE player_uuid='"
                                + player
                                + "' AND day_key='2026-12-19'"));
        // A higher limit still admits the same request id.
        assertEquals(
                "req-51",
                restarted.reserveAsync(accepted("req-51", player), 51).get().requestId());
    }

    @Test
    void unresolvedAcceptedSentAndUnknownCountTowardDailyLimit() throws Exception {
        UUID other = UUID.randomUUID();
        requests.reserveAsync(acceptedFor("req-p1", other, "2026-12-19")).get();
        requests.reserveAsync(acceptedFor("req-p2", other, "2026-12-19")).get();
        assertDailyLimitExceeded(requests.reserveAsync(acceptedFor("req-p3", other, "2026-12-19"), 2));

        assertTrue(requests.markSentAsync("req-p1", other).get());
        assertDailyLimitExceeded(requests.reserveAsync(acceptedFor("req-p3", other, "2026-12-19"), 2));

        // Proven-none failure frees its slot.
        assertTrue(requests.failAsync("req-p1", other, true).get());
        assertEquals(
                "req-p3",
                requests.reserveAsync(acceptedFor("req-p3", other, "2026-12-19"), 2).get().requestId());

        // UNKNOWN (billing unknown) still holds its slot: req-p2 + req-p3 = 2.
        assertTrue(requests.failAsync("req-p2", other, false).get());
        assertDailyLimitExceeded(requests.reserveAsync(acceptedFor("req-p4", other, "2026-12-19"), 2));
    }

    @Test
    void committedSuccessIsCountedOnceThroughUsage() throws Exception {
        UUID other = UUID.randomUUID();
        long now = System.currentTimeMillis();
        database
                .saveConsentAsync(
                        new ChatAiDatabase.ConsentRow(
                                other, consentId, "hash-1", "local", "local_verified", "", "dest",
                                "model", "v1", "text", now - 1000, now + 86_400_000L, null))
                .get();
        requests.reserveAsync(acceptedFor("req-c1", other, "2026-12-19")).get();
        assertTrue(requests.markSentAsync("req-c1", other).get());
        assertTrue(
                requests
                        .commitSuccessAsync(
                                new RequestLedger.CommitSuccess(
                                        acceptedFor("req-c1", other, "2026-12-19"), "q", "a", true))
                        .get());
        // Usage is 1 and the COMMITTED row holds no pending slot: limit 2 admits one more,
        // limit 1 (or a second admission at limit 2) refuses.
        assertDailyLimitExceeded(requests.reserveAsync(acceptedFor("req-c2", other, "2026-12-19"), 1));
        assertEquals(
                "req-c2",
                requests.reserveAsync(acceptedFor("req-c2", other, "2026-12-19"), 2).get().requestId());
        assertDailyLimitExceeded(requests.reserveAsync(acceptedFor("req-c3", other, "2026-12-19"), 2));
    }

    @Test
    void dailyLimitIsScopedToPlayerAndDay() throws Exception {
        seedUsage(player, "2026-12-19", 50L);
        // Different day: unaffected.
        assertEquals(
                "req-next-day",
                requests
                        .reserveAsync(acceptedFor("req-next-day", player, "2026-12-20"), 50)
                        .get()
                        .requestId());
        // Different player on the exhausted day: unaffected.
        UUID other = UUID.randomUUID();
        assertEquals(
                "req-other",
                requests
                        .reserveAsync(acceptedFor("req-other", other, "2026-12-19"), 50)
                        .get()
                        .requestId());
    }

    @Test
    void dailyLimitZeroCountsAsOneAndExistingIdBypassesRecheck() throws Exception {
        UUID other = UUID.randomUUID();
        assertEquals(
                "req-z1",
                requests.reserveAsync(acceptedFor("req-z1", other, "2026-12-19"), 0).get().requestId());
        assertDailyLimitExceeded(requests.reserveAsync(acceptedFor("req-z2", other, "2026-12-19"), 0));
        // Re-reserving the known id returns the existing row without a fresh limit check,
        // even after the durable usage count has reached the limit.
        seedUsage(other, "2026-12-19", 50L);
        assertEquals(
                "req-z1",
                requests.reserveAsync(acceptedFor("req-z1", other, "2026-12-19"), 50).get().requestId());
    }

    @Test
    void closedDatabaseFailsClosed() {
        database.close();
        assertThrows(ExecutionException.class, () -> requests.reserveAsync(accepted("req-1", player)).get());
        assertThrows(ExecutionException.class, () -> requests.findAsync("req-1", player).get());
    }

    private String budgetStatus(String requestId) throws Exception {
        try (Connection conn = raw();
                PreparedStatement ps =
                        conn.prepareStatement(
                                "SELECT status FROM chat_budget_reservations WHERE request_id=?")) {
            ps.setString(1, requestId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private int count(String sql) throws Exception {
        try (Connection conn = raw();
                java.sql.Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private Connection raw() throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
    }
}

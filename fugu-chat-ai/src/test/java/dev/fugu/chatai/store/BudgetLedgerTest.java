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
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BudgetLedgerTest {

    @TempDir Path tempDir;

    private Path dbPath;
    private ChatAiDatabase database;

    @BeforeEach
    void setUp() {
        dbPath = tempDir.resolve("chat-ai.db");
        database = new ChatAiDatabase(dbPath);
        database.initialize();
    }

    @AfterEach
    void tearDown() {
        database.close();
    }

    private static ChatAiConfig externalConfig(long maxRequests, long maxInput, long rateIn, long rateOut) {
        ChatAiConfig d = ChatAiConfig.defaults();
        return new ChatAiConfig(
                true,
                ChatAiConfig.Provider.SARASHINA,
                d.local(),
                new ChatAiConfig.Sarashina("https://example.invalid/v1", "model-x", "", true, false),
                d.request(),
                d.limits(),
                d.answer(),
                d.history(),
                d.persona(),
                d.knowledge(),
                d.consent(),
                new ChatAiConfig.Budget(true, maxRequests, maxInput, 500_000L, 10_000_000L, rateIn, rateOut));
    }

    private static ChatAiConfig localConfig(long maxRequests) {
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
                new ChatAiConfig.Budget(true, maxRequests, 5_000_000L, 500_000L, 0L, 0L, 0L));
    }

    private static RequestLedger.AcceptedRequest accepted(String requestId, String provider) {
        return new RequestLedger.AcceptedRequest(
                requestId, UUID.randomUUID(), "2026-12-19", 1L, 0L, "cfg1", provider,
                "consent-1", "hash-1", RequestLedger.Status.ACCEPTED, 0L, 0L);
    }

    @Test
    void readinessMatrix() {
        assertFalse(BudgetLedger.externalBudgetReady(ChatAiConfig.defaults()));
        assertFalse(BudgetLedger.localBudgetReady(ChatAiConfig.defaults()));
        assertFalse(BudgetLedger.externalBudgetReady(null));
        assertFalse(BudgetLedger.localBudgetReady(null));

        assertTrue(BudgetLedger.externalBudgetReady(externalConfig(500, 5_000_000L, 1000, 2000)));
        assertFalse(BudgetLedger.externalBudgetReady(externalConfig(500, 5_000_000L, 0, 2000)));
        assertFalse(BudgetLedger.externalBudgetReady(externalConfig(500, 5_000_000L, 1000, 0)));
        assertFalse(BudgetLedger.externalBudgetReady(externalConfig(0, 5_000_000L, 1000, 2000)));

        assertTrue(BudgetLedger.localBudgetReady(localConfig(500)));
        ChatAiConfig d = ChatAiConfig.defaults();
        ChatAiConfig localNotAllowed =
                new ChatAiConfig(
                        true, ChatAiConfig.Provider.LOCAL, d.local(), d.sarashina(), d.request(),
                        d.limits(), d.answer(), d.history(), d.persona(), d.knowledge(), d.consent(),
                        new ChatAiConfig.Budget(true, 500, 5_000_000L, 500_000L, 0L, 0L, 0L));
        assertFalse(BudgetLedger.localBudgetReady(localNotAllowed));
    }

    @Test
    void estimateUsesAllMessagesBytesFramingAndMaxCompletion() {
        BudgetLedger ledger = new BudgetLedger(database, externalConfig(500, 5_000_000L, 1000, 2000));
        ChatAiConfig config = externalConfig(500, 5_000_000L, 1000, 2000);
        // "あ" x100 = 300 UTF-8 bytes; framing = 300 + 16 + 8*1 = 324.
        BudgetLedger.Estimate estimate = ledger.estimate(config, "sarashina", List.of("あ".repeat(100)));
        assertEquals(324L, estimate.inputTokensUpperBound());
        assertEquals(2048L, estimate.outputTokensUpperBound());
        // ceil(324*1000/1e6)=1, ceil(2048*2000/1e6)=5 -> 6
        assertEquals(6L, estimate.costMicrosUpperBound());

        BudgetLedger.Estimate local =
                ledger.estimate(localConfig(500), "local", List.of("hello", "world"));
        assertEquals(0L, local.costMicrosUpperBound());

        assertThrows(IllegalArgumentException.class, () -> ledger.estimate(config, "unknown", List.of("x")));
        assertThrows(IllegalArgumentException.class, () -> ledger.estimate(config, "local", List.of()));
        // Overflow must be uncomputable, not silently wrapped: with the maximum rate the
        // cost of ~1.2M input tokens exceeds Long.MAX micros after the per-Mtok scaling.
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        ledger.estimate(
                                externalConfig(500, 5_000_000L, Long.MAX_VALUE, 2000),
                                "sarashina",
                                List.of("あ".repeat(400_000))));
    }

    @Test
    void reserveEnforcesRequestCapIdempotently() throws Exception {
        BudgetLedger ledger = new BudgetLedger(database, externalConfig(2, 5_000_000L, 1000, 2000));
        BudgetLedger.Estimate estimate = new BudgetLedger.Estimate(324, 2048, 6);
        var a1 = ledger.reserveAsync(accepted("req-a", "sarashina"), estimate).get();
        var a2 = ledger.reserveAsync(accepted("req-a", "sarashina"), estimate).get();
        assertTrue(a1.isPresent());
        assertTrue(a2.isPresent());
        assertEquals("req-a", a2.get().requestId());
        assertTrue(ledger.reserveAsync(accepted("req-b", "sarashina"), estimate).get().isPresent());
        assertTrue(ledger.reserveAsync(accepted("req-c", "sarashina"), estimate).get().isEmpty());
        assertEquals(2, ledgerCount("chat_budget_reservations"));
    }

    @Test
    void reserveEnforcesTokenCapAndDisabledBudget() throws Exception {
        BudgetLedger ledger = new BudgetLedger(database, externalConfig(500, 400L, 1000, 2000));
        BudgetLedger.Estimate estimate = new BudgetLedger.Estimate(324, 2048, 6);
        assertTrue(ledger.reserveAsync(accepted("req-a", "sarashina"), estimate).get().isPresent());
        assertTrue(ledger.reserveAsync(accepted("req-b", "sarashina"), estimate).get().isEmpty());

        BudgetLedger disabled = new BudgetLedger(database);
        assertTrue(disabled.reserveAsync(accepted("req-x", "local"), estimate).get().isEmpty());
        assertTrue(disabled.reserveAsync(accepted("req-y", "sarashina"), estimate).get().isEmpty());
    }

    @Test
    void confirmWithVerifiableActualsAndStoredRates() throws Exception {
        ChatAiConfig c1 = externalConfig(500, 5_000_000L, 1000, 2000);
        BudgetLedger ledger = new BudgetLedger(database, c1);
        ledger
                .reserveAsync(accepted("req-a", "sarashina"), new BudgetLedger.Estimate(324, 2048, 6))
                .get();
        // Rates change after acceptance; confirm must use the stored (accepted) rates.
        ledger.updateConfig(externalConfig(500, 5_000_000L, 9999, 9999));
        // cost from stored rates: ceil(300*1000/1e6)=1 + ceil(100*2000/1e6)=1 -> 2
        assertTrue(ledger.confirmAsync("req-a", 300, 100, 2).get());
        assertEquals("CONFIRMED", reservationStatus("req-a"));
        // A second confirm with different actuals must not overwrite.
        assertFalse(ledger.confirmAsync("req-a", 1, 1, 1).get());
        assertEquals("CONFIRMED", reservationStatus("req-a"));
    }

    @Test
    void confirmMismatchHoldsUnknownPendingWithoutRounding() throws Exception {
        BudgetLedger ledger =
                new BudgetLedger(database, externalConfig(500, 5_000_000L, 1000, 2000));
        ledger
                .reserveAsync(accepted("req-a", "sarashina"), new BudgetLedger.Estimate(324, 2048, 6))
                .get();
        // Wrong cost (actuals would cost 2): held, not rounded to the reservation (6).
        assertFalse(ledger.confirmAsync("req-a", 300, 100, 6).get());
        assertEquals("UNKNOWN_PENDING", reservationStatus("req-a"));
        // Reconciliation with verified actuals resolves it.
        assertTrue(ledger.confirmAsync("req-a", 300, 100, 2).get());
        assertEquals("CONFIRMED", reservationStatus("req-a"));
    }

    @Test
    void confirmOverReservationGoesUnknownPending() throws Exception {
        BudgetLedger ledger =
                new BudgetLedger(database, externalConfig(500, 5_000_000L, 1000, 2000));
        ledger
                .reserveAsync(accepted("req-a", "sarashina"), new BudgetLedger.Estimate(324, 2048, 6))
                .get();
        assertFalse(ledger.confirmAsync("req-a", 325, 100, 2).get());
        assertEquals("UNKNOWN_PENDING", reservationStatus("req-a"));
    }

    @Test
    void releaseAndUnknownPendingTransitions() throws Exception {
        BudgetLedger ledger = new BudgetLedger(database, localConfig(500));
        BudgetLedger.Estimate estimate = new BudgetLedger.Estimate(100, 200, 0);
        ledger.reserveAsync(accepted("req-a", "local"), estimate).get();
        assertTrue(ledger.releaseAsync("req-a").get());
        assertTrue(ledger.releaseAsync("req-a").get());
        assertFalse(ledger.confirmAsync("req-a", 0, 0, 0).get());

        ledger.reserveAsync(accepted("req-b", "local"), estimate).get();
        assertTrue(ledger.markUnknownPendingAsync("req-b").get());
        assertFalse(ledger.releaseAsync("req-b").get());
        assertEquals("UNKNOWN_PENDING", reservationStatus("req-b"));
        assertTrue(ledger.confirmAsync("req-b", 10, 5, 0).get());

        assertFalse(ledger.releaseAsync("missing").get());
        assertFalse(ledger.markUnknownPendingAsync("missing").get());
    }

    @Test
    void localConfirmRequiresZeroCost() throws Exception {
        BudgetLedger ledger = new BudgetLedger(database, localConfig(500));
        ledger.reserveAsync(accepted("req-a", "local"), new BudgetLedger.Estimate(100, 200, 0)).get();
        assertFalse(ledger.confirmAsync("req-a", 10, 5, 5).get());
        assertEquals("UNKNOWN_PENDING", reservationStatus("req-a"));
    }

    private String reservationStatus(String requestId) throws Exception {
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

    private int ledgerCount(String table) throws Exception {
        try (Connection conn = raw();
                java.sql.Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private Connection raw() throws Exception {
        return DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
    }
}

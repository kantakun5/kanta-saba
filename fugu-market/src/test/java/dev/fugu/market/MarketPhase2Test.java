package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class MarketPhase2Test {
    private static final UUID ESCROW = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID P1 = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID P2 = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final long BASE_NOW = MarketDay.atTokyo(2026, 12, 6, 10);
    private static final String DAY = MarketDay.dayKey(BASE_NOW);

    private static MarketRules testRules() {
        MarketRules d = MarketRules.defaults();
        return new MarketRules(
                d.feeBps(),
                d.treasurySharePercent(),
                d.baseUnitMinor(),
                d.capInstrumentMinor(),
                d.capPlayerMinor(),
                d.capOrderMinor(),
                d.capServerMinor(),
                d.capProfitMinor(),
                d.capIssueMinor(),
                d.surplusCeilingMinor(),
                0,
                d.dailyMoveBps(),
                d.floorIndex(),
                15,
                2,
                1,
                0,
                0,
                d.fxMaxAgeDays(),
                d.fxMaxJumpBps(),
                d.historyLimit(),
                d.capProfitJobsRatioScaled(),
                true,
                100L,
                10L,
                500L,
                200,
                0,
                25,
                120,
                FxSchedule.SettlementMode.CUTOFF,
                FxSchedule.DEFAULT_BOJ_CUTOFF,
                FxSchedule.DEFAULT_ECB_CUTOFF,
                3_500,
                true,
                true,
                25,
                12,
                50_000L,
                true,
                10,
                168,
                250);
    }

    private static MarketStore newStore() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-p2-");
        return new MarketStore(dir.resolve("market.db"), dir.resolve("market.book"));
    }

    private static final class TestLedger implements MarketEconomy.Ledger {
        final Map<String, MarketEconomy.HoldLookup> holds = new LinkedHashMap<>();
        final List<String> calls = new ArrayList<>();
        FuguErrorCode nextHoldError;
        FuguErrorCode nextTransferError;
        FuguErrorCode nextSourceError;
        int holdSeq;

        @Override
        public UUID escrowId() {
            return ESCROW;
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> hold(UUID orderId, String step, UUID buyer, UUID seller, long minor) {
            calls.add("hold:" + step + ":" + minor);
            if (nextHoldError != null) {
                FuguErrorCode code = nextHoldError;
                nextHoldError = null;
                return CompletableFuture.completedFuture(MarketEconomy.Pay.bad(code));
            }
            String opId = "op-" + (++holdSeq);
            holds.put(opId, MarketEconomy.HoldLookup.HELD);
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good(opId));
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> capture(UUID orderId, String step, String holdOperationId) {
            calls.add("capture:" + step + ":" + holdOperationId);
            holds.put(holdOperationId, MarketEconomy.HoldLookup.COMMITTED);
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> release(UUID orderId, String step, String holdOperationId) {
            calls.add("release:" + step + ":" + holdOperationId);
            holds.put(holdOperationId, MarketEconomy.HoldLookup.RELEASED);
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(
                    holds.getOrDefault(holdOperationId, MarketEconomy.HoldLookup.NOT_FOUND));
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> transfer(UUID orderId, String step, UUID from, UUID to, long minor) {
            calls.add("transfer:" + step + ":" + to + ":" + minor);
            if (nextTransferError != null) {
                FuguErrorCode code = nextTransferError;
                nextTransferError = null;
                return CompletableFuture.completedFuture(MarketEconomy.Pay.bad(code));
            }
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> source(UUID orderId, String step, UUID to, long minor) {
            calls.add("source:" + step + ":" + to + ":" + minor);
            if (nextSourceError != null) {
                FuguErrorCode code = nextSourceError;
                nextSourceError = null;
                return CompletableFuture.completedFuture(MarketEconomy.Pay.bad(code));
            }
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String step, UUID from, long minor) {
            calls.add("fee:" + step + ":" + minor);
            long half = minor / 2;
            return CompletableFuture.completedFuture(new FeeSplit.RouteResult(true, half, minor - half, false, false));
        }
    }

    @Test
    void v1SqliteDbMigratesLosslesslyToV2() throws Exception {
        Path dir = Files.createTempDirectory("fugu-market-v1-mig-");
        Path dbFile = dir.resolve("market.db");
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)");
            st.execute("INSERT INTO meta(key, value) VALUES ('escrow_minor', '50000'), ('seed', '12345')");
            st.execute("""
                    CREATE TABLE instruments(
                      id TEXT PRIMARY KEY, idx INTEGER NOT NULL, day_open INTEGER NOT NULL, day_key TEXT NOT NULL,
                      generation INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL, quoted_at_ms INTEGER NOT NULL,
                      rate_scaled INTEGER NOT NULL, anchor_rate_scaled INTEGER NOT NULL, admin_baseline INTEGER NOT NULL,
                      admin INTEGER NOT NULL, halted INTEGER NOT NULL, fx_halted_at_ms INTEGER NOT NULL,
                      band_halt_until_ms INTEGER NOT NULL, official_text TEXT NOT NULL, last_real_token TEXT NOT NULL,
                      last_real_scaled INTEGER NOT NULL, last_real_quoted_at INTEGER NOT NULL,
                      last_real_obs_date TEXT NOT NULL DEFAULT '')
                    """);
            st.execute("INSERT INTO instruments VALUES ('FUGU',11200,11000,'2026-12-05',4,1000,0,0,0,0,0,0,0,0,'','',0,0,'')");
            st.execute("CREATE TABLE positions(player TEXT NOT NULL, instrument TEXT NOT NULL, units_scaled INTEGER NOT NULL, cost_minor INTEGER NOT NULL, first_bought_at_ms INTEGER NOT NULL, PRIMARY KEY(player, instrument))");
            st.execute("INSERT INTO positions VALUES ('" + P1 + "','FUGU',44642,50000,1000)");
            st.execute("CREATE TABLE orders(id TEXT PRIMARY KEY, player TEXT NOT NULL, instrument TEXT NOT NULL, side TEXT NOT NULL, amount_minor INTEGER NOT NULL, generation INTEGER NOT NULL, idx INTEGER NOT NULL, status TEXT NOT NULL, proceeds_minor INTEGER NOT NULL, fee_minor INTEGER NOT NULL, from_escrow_minor INTEGER NOT NULL, issue_minor INTEGER NOT NULL, profit_minor INTEGER NOT NULL, units_scaled INTEGER NOT NULL, sweep_minor INTEGER NOT NULL, day_key TEXT NOT NULL, hold_operation_id TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, created_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE profit(player TEXT NOT NULL, day_key TEXT NOT NULL, profit_minor INTEGER NOT NULL, PRIMARY KEY(player, day_key))");
            st.execute("CREATE TABLE cooldowns(player TEXT NOT NULL, instrument TEXT NOT NULL, until_ms INTEGER NOT NULL, PRIMARY KEY(player, instrument))");
            st.execute("CREATE TABLE players(uuid TEXT PRIMARY KEY)");
            st.execute("CREATE TABLE candles(instrument TEXT NOT NULL, bucket TEXT NOT NULL, bucket_start_ms INTEGER NOT NULL, open INTEGER NOT NULL, high INTEGER NOT NULL, low INTEGER NOT NULL, close INTEGER NOT NULL, volume INTEGER NOT NULL, PRIMARY KEY(instrument, bucket, bucket_start_ms))");
            st.execute("CREATE TABLE trades(id INTEGER PRIMARY KEY AUTOINCREMENT, order_id TEXT NOT NULL UNIQUE, player TEXT NOT NULL, instrument TEXT NOT NULL, side TEXT NOT NULL, units_scaled INTEGER NOT NULL, amount_minor INTEGER NOT NULL, idx INTEGER NOT NULL, fee_minor INTEGER NOT NULL, profit_minor INTEGER NOT NULL, created_at_ms INTEGER NOT NULL)");
            st.execute("CREATE TABLE fx_observations(instrument TEXT NOT NULL, observation_date TEXT NOT NULL, token TEXT NOT NULL, rate_scaled INTEGER NOT NULL, quoted_at_ms INTEGER NOT NULL, fetched_at_ms INTEGER NOT NULL, PRIMARY KEY(instrument, observation_date))");
            st.execute("CREATE TABLE fx_pending(id TEXT PRIMARY KEY, player TEXT NOT NULL, instrument TEXT NOT NULL, side TEXT NOT NULL, units_scaled INTEGER NOT NULL, amount_minor INTEGER NOT NULL, fee_minor INTEGER NOT NULL, status TEXT NOT NULL, created_at_ms INTEGER NOT NULL, cutoff_at_ms INTEGER NOT NULL, hold_operation_id TEXT NOT NULL, created_observation_date TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0)");
            st.execute("PRAGMA user_version = 1");
        }

        try (MarketStore store = new MarketStore(dbFile, dir.resolve("market.book"))) {
            MarketBook loaded = store.load(DAY);
            assertTrue(store.integrityCheck());
            assertEquals(50_000L, loaded.escrowMinor());
            assertEquals(11_200L, loaded.instrument("FUGU").index);
            assertEquals(50_000L, loaded.positionCost(P1, "FUGU"));
            assertFalse(store.isNewsNotifyEnabled(P1));
            store.setNewsNotifyEnabled(P1, true, BASE_NOW);
            assertTrue(store.isNewsNotifyEnabled(P1));
            MarketNews.Entry entry = store.insertNews(
                    MarketNews.Category.BULLETIN, "FUGU", MarketNews.Severity.INFO, "テスト速報", "詳細", 0, BASE_NOW);
            assertTrue(entry.id() > 0);
            assertEquals(1, store.listRecentNews(5).size());
        }

        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            assertTrue(rs.next());
            assertEquals(MarketDb.SCHEMA_VERSION, rs.getInt(1));
        }
    }

    @Test
    void allEightCompaniesSignalsAndRegimeWorkCleanly() throws Exception {
        MarketRules rules = testRules();
        MarketBook book = new MarketBook();
        book.ensure(DAY);

        // Transit -> SAKURA, total commerce -> KAZE, arcane -> HOSHI
        book.tickFiction(BASE_NOW, DAY, 10L, 500L, Map.of("KAZE", 400L), 5L, 600L, 4L, rules);
        assertEquals(10_010L, book.instrument("SAKURA").index);
        assertEquals(10_007L, book.instrument("KAZE").index); // 600/200=3 commerce + 400/100=4 sales = +7 bp
        assertEquals(10_008L, book.instrument("HOSHI").index);
        assertEquals(10_000L, book.instrument("FUGU").index);
        assertEquals(10_000L, book.instrument("YAMA").index);

        // With noise > 0, regime transitions occur over ticks and persist in SQLite
        MarketRules noisy = MarketRules.defaults();
        book.regimeTicksLeft = 1;
        boolean sawChange = false;
        for (int i = 0; i < 40; i++) {
            MarketBook.TickSummary summary = book.tickFiction(BASE_NOW + i * 600_000L, DAY, 10L, 500L, Map.of(), 0L, 0L, 0L, noisy);
            if (summary.regimeChanged()) {
                sawChange = true;
                break;
            }
        }
        assertTrue(sawChange, "regime should eventually transition when noise & regime are enabled");
        MarketRegime persistedRegime = book.regime();
        try (MarketStore store = newStore()) {
            store.save(book);
            MarketBook reloaded = store.load(DAY);
            assertEquals(persistedRegime, reloaded.regime());
        }
    }

    @Test
    void dailyDividendEnforcesHoldDurationWeightedAverageAndIdempotency() throws Exception {
        MarketRules rules = testRules();
        AtomicLong now = new AtomicLong(BASE_NOW);
        TestLedger ledger = new TestLedger();
        List<String> msgs = new ArrayList<>();
        try (MarketStore store = newStore()) {
            MarketBook book = store.load(DAY);
            MarketBroker broker = new MarketBroker(
                    book, store, ledger, () -> rules, () -> true, Runnable::run, (u, m) -> msgs.add(u + ":" + m), Logger.getAnonymousLogger(), now::get);

            // P1 buys 10,000 coins of FUGU at T0
            broker.trade(P1, "FUGU", MarketBook.Side.BUY, 10_000L, null, now.get());
            assertEquals(1_000_000L, book.positionCost(P1, "FUGU"));

            // 1 hour later: hold guard (< 12h) blocks dividend
            now.addAndGet(3_600_000L);
            MarketBook.DividendEstimate early = book.estimateDailyDividend(P1, now.get(), rules);
            assertEquals(0L, early.totalMinor());
            assertEquals(1, early.pendingHoldCount());

            // Advance 13 hours (total 14h held): P1 is now eligible (1,000,000 * 25 / 10000 = 2,500 minor = 25.00 coins)
            now.addAndGet(13L * 3_600_000L);
            MarketBook.DividendEstimate ready = book.estimateDailyDividend(P1, now.get(), rules);
            assertEquals(2_500L, ready.totalMinor());
            assertEquals(1, ready.eligibleCount());

            // Exploit check: P2 buys 100 coins at T0, waits 14h, then dumps 20,000 coins right before dividend
            broker.trade(P2, "MOCHI", MarketBook.Side.BUY, 100L, null, BASE_NOW);
            broker.trade(P2, "MOCHI", MarketBook.Side.BUY, 20_000L, null, now.get());
            MarketBook.DividendEstimate p2Est = book.estimateDailyDividend(P2, now.get(), rules);
            assertEquals(0L, p2Est.totalMinor(), "weighted-average acquisition time must block last-minute buy-in");
            assertEquals(1, p2Est.pendingHoldCount());

            // Distribute day 1 with COMMIT_UNKNOWN on first source attempt -> retries once via resumeIfIdle
            ledger.nextSourceError = FuguErrorCode.COMMIT_UNKNOWN;
            MarketBroker.DividendBatchResult res1 = broker.distributeDailyDividends("2026-12-07");
            assertEquals(1, res1.players());
            assertEquals(2_500L, res1.totalMinor());
            assertEquals(1, book.pendingDividends().size());

            // Second call for same day MUST be idempotent (0 new payouts)
            MarketBroker.DividendBatchResult dup = broker.distributeDailyDividends("2026-12-07");
            assertEquals(0, dup.players());
            assertEquals(0L, dup.totalMinor());

            // Retry succeeds and marks PAID without double payout
            broker.resumeIfIdle();
            assertTrue(book.pendingDividends().isEmpty());
            assertEquals(1, store.listRecentDividendsForPlayer(P1, 5).size());
            assertEquals(MarketBook.DividendStatus.PAID, store.listRecentDividendsForPlayer(P1, 5).get(0).status);
            assertTrue(msgs.stream().anyMatch(m -> m.contains("日次配当を受け取りました +25.00")));
            // Dividend news was also archived
            assertTrue(store.listRecentNews(5).stream().anyMatch(n -> n.category() == MarketNews.Category.DIVIDEND));
        }
    }

    @Test
    void limitBuyLimitSellAndStopSellFullLifecycleAndGuards() throws Exception {
        MarketRules rules = testRules();
        AtomicLong now = new AtomicLong(BASE_NOW);
        TestLedger ledger = new TestLedger();
        List<String> msgs = new ArrayList<>();
        try (MarketStore store = newStore()) {
            MarketBook book = store.load(DAY);
            MarketBroker broker = new MarketBroker(
                    book, store, ledger, () -> rules, () -> true, Runnable::run, (u, m) -> msgs.add(u + ":" + m), Logger.getAnonymousLogger(), now::get);

            // FX rejected for limit orders
            broker.placeLimitOrder(P1, "USDJPY", MarketBook.LimitType.LIMIT_BUY, 500L, 9_500L, now.get());
            assertTrue(book.openLimitOrdersForPlayer(P1).isEmpty());

            // Already-met target rejected (FUGU is at 10_000; LIMIT_BUY at 10_500 is already met)
            broker.placeLimitOrder(P1, "FUGU", MarketBook.LimitType.LIMIT_BUY, 500L, 10_500L, now.get());
            assertTrue(book.openLimitOrdersForPlayer(P1).isEmpty());

            // Valid LIMIT_BUY at 9_500 with COMMIT_UNKNOWN first -> kept HOLDING, succeeds on resumeIfIdle
            ledger.nextHoldError = FuguErrorCode.COMMIT_UNKNOWN;
            broker.placeLimitOrder(P1, "FUGU", MarketBook.LimitType.LIMIT_BUY, 1_000L, 9_500L, now.get());
            assertEquals(1, book.activeLimitOrders().size());
            assertEquals(MarketBook.LimitStatus.HOLDING, book.activeLimitOrders().get(0).status);
            broker.resumeIfIdle();
            assertEquals(1, book.openLimitOrdersForPlayer(P1).size());

            // Drop price to 9_400 -> triggers LIMIT_BUY automatically and grants FUGU position
            book.adminSetFictionPrice("FUGU", 9_400L, now.get() + 1_000L, DAY, rules);
            assertEquals(1, broker.processLimitOrders());
            assertTrue(book.openLimitOrdersForPlayer(P1).isEmpty());
            assertEquals(100_000L, book.positionCost(P1, "FUGU"));

            // Place LIMIT_SELL (500 coins at 11_000) and STOP_SELL (500 coins at 8_500) -> position reserved immediately
            broker.placeLimitOrder(P1, "FUGU", MarketBook.LimitType.LIMIT_SELL, 500L, 11_000L, now.get() + 2_000L);
            broker.placeLimitOrder(P1, "FUGU", MarketBook.LimitType.STOP_SELL, 500L, 8_500L, now.get() + 3_000L);
            assertEquals(0L, book.positionCost(P1, "FUGU"));
            assertEquals(100_000L, book.openCost(), "openCost must protect reserved limit/stop sell shares");
            assertEquals(2, book.openLimitOrdersForPlayer(P1).size());

            // Cancel the LIMIT_SELL -> restores 500 coins back to position
            UUID limitSellId = book.openLimitOrdersForPlayer(P1).stream()
                    .filter(lo -> lo.type == MarketBook.LimitType.LIMIT_SELL)
                    .findFirst().orElseThrow().id;
            broker.cancelLimitOrder(P1, limitSellId);
            assertEquals(50_000L, book.positionCost(P1, "FUGU"));
            assertEquals(1, book.openLimitOrdersForPlayer(P1).size());

            // Price crashes to 8_400 -> STOP_SELL triggers and pays out automatically
            book.adminSetFictionPrice("FUGU", 8_400L, now.get() + 4_000L, DAY, rules);
            assertEquals(1, broker.processLimitOrders());
            assertTrue(book.openLimitOrdersForPlayer(P1).isEmpty());
            assertEquals(50_000L, book.positionCost(P1, "FUGU"));
            assertTrue(store.listTradesForPlayer(P1, 10).stream().anyMatch(t -> t.side() == MarketBook.Side.SELL));

            // Expiry test: place LIMIT_BUY, jump past TTL (168h), processLimitOrders releases hold
            broker.placeLimitOrder(P1, "MOCHI", MarketBook.LimitType.LIMIT_BUY, 200L, 9_000L, now.get() + 5_000L);
            assertEquals(1, book.openLimitOrdersForPlayer(P1).size());
            now.addAndGet(170L * 3_600_000L);
            broker.processLimitOrders();
            assertTrue(book.openLimitOrdersForPlayer(P1).isEmpty());
            assertTrue(ledger.calls.stream().anyMatch(c -> c.startsWith("release:lim-buy-expire:")));
        }
    }

    @Test
    void newsBoardArchivesAllAndNotifyDefaultsOffUntilOptIn() throws Exception {
        MarketRules rules = testRules();
        TestLedger ledger = new TestLedger();
        List<String> msgs = new ArrayList<>();
        AtomicInteger listenerHits = new AtomicInteger();
        try (MarketStore store = newStore()) {
            MarketBook book = store.load(DAY);
            book.rememberPlayer(P1);
            book.rememberPlayer(P2);
            MarketBroker broker = new MarketBroker(
                    book, store, ledger, () -> rules, () -> true, Runnable::run, (u, m) -> msgs.add(u + ":" + m), Logger.getAnonymousLogger(), () -> BASE_NOW);
            broker.addNewsListener(entry -> listenerHits.incrementAndGet());

            // Default OFF for both players
            assertFalse(broker.isNewsNotifyEnabled(P1));
            assertFalse(broker.isNewsNotifyEnabled(P2));
            broker.publishNews(MarketNews.Category.BULLETIN, "FUGU", MarketNews.Severity.INFO, "速報1", "本文1", 0);
            assertEquals(1, listenerHits.get());
            assertTrue(msgs.isEmpty(), "players with default OFF must receive no push message");
            assertEquals(1, store.listRecentNews(10).size());

            // Opt-in P1 only
            assertTrue(broker.toggleNewsNotify(P1));
            assertTrue(broker.isNewsNotifyEnabled(P1));
            assertFalse(broker.isNewsNotifyEnabled(P2));
            broker.publishNews(MarketNews.Category.MOVE, "YAMA", MarketNews.Severity.HIGH, "やま鉱山が急騰", "現在値 105.00", 500);
            assertEquals(2, listenerHits.get());
            assertEquals(1, msgs.size());
            assertTrue(msgs.get(0).startsWith(P1 + ":[市場NEWS] やま鉱山が急騰"));
            assertEquals(2, store.listRecentNews(10).size());
        }
    }

    @Test
    void targetPriceParserAndTabCompletionHandlePhase2Commands() {
        assertEquals(9_500L, MarketCommand.parseTargetIndex("95", 10_000L));
        assertEquals(9_550L, MarketCommand.parseTargetIndex("95.5", 10_000L));
        assertEquals(12_345L, MarketCommand.parseTargetIndex("123.45", 10_000L));
        assertNull(MarketCommand.parseTargetIndex("0", 10_000L));
        assertNull(MarketCommand.parseTargetIndex("-10", 10_000L));
        assertNull(MarketCommand.parseTargetIndex("abc", 10_000L));

        List<String> root = MarketCommand.complete(false, new String[] {""});
        assertTrue(root.contains("limit"));
        assertTrue(root.contains("stop"));
        assertTrue(root.contains("news"));
        assertTrue(root.contains("notify"));
        assertTrue(root.contains("dividend"));

        List<String> adminSubs = MarketCommand.complete(true, new String[] {"admin", ""});
        assertTrue(adminSubs.contains("price"));
        assertTrue(adminSubs.contains("dividend"));
        assertTrue(adminSubs.contains("news"));
    }
}

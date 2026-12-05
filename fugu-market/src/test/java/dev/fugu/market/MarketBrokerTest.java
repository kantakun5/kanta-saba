package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.error.FuguErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MarketBrokerTest {
    private final UUID player = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private final UUID escrow = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private Path dir;
    private Path storeFile;
    private MarketBook book;
    private MarketStore store;
    private MarketRules rules;
    private long now;
    private String day;

    @BeforeEach
    void setUp() throws Exception {
        now = MarketDay.atTokyo(2026, 10, 12, 15);
        day = MarketDay.dayKey(now);
        book = new MarketBook();
        book.ensure(day);
        rules = quietRules(2_000_000L);
        book.adminFx("USDJPY", "150", now, rules);
        dir = Files.createTempDirectory("fugu-market-broker");
        storeFile = dir.resolve("market.db");
        store = new MarketStore(storeFile, null);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void buyBundlesPrincipalAndFeeInHoldAndTakesFeeFromEscrow() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        List<String> chats = new ArrayList<>();
        MarketBroker broker = broker(ledger, chats);

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);

        assertFalse(broker.inFlightActive());
        assertNull(book.inFlight());
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));
        assertEquals(10_000L, book.escrowMinor());
        assertEquals(
                List.of(
                        "hold:buy-hold:" + player + "->" + escrow + ":10050",
                        "cap:buy-cap:hold-op-1",
                        "fee:buy-fee:" + escrow + ":50"),
                ledger.calls);
        assertTrue(chats.contains("買った ドル円 100.00（手数料 0.50）"));
    }

    @Test
    void failedBuyCaptureReleasesHoldWithoutOneSidedFeeBurn() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.capturePay = MarketEconomy.Pay.bad(false);
        List<String> chats = new ArrayList<>();
        MarketBroker broker = broker(ledger, chats);

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);

        assertFalse(broker.inFlightActive());
        assertNull(book.inFlight());
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertEquals(0L, book.escrowMinor());
        assertEquals(
                List.of(
                        "hold:buy-hold:" + player + "->" + escrow + ":10050",
                        "cap:buy-cap:hold-op-1",
                        "status:hold-op-1",
                        "rel:buy-cap-rel:hold-op-1"),
                ledger.calls);
        assertEquals(List.of(MarketTexts.economy()), chats);
    }

    @Test
    void sellPaysNetProceedsWithoutGrossAdvanceAndRoutesFeeFromEscrow() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        List<String> chats = new ArrayList<>();
        MarketBroker broker = broker(ledger, chats);

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);
        ledger.calls.clear();
        chats.clear();

        book.adminFx("USDJPY", "156", now + 80_000L, rules);
        broker.trade(player, "USDJPY", MarketBook.Side.SELL, 100L, null, now + 150_000L);

        assertFalse(broker.inFlightActive());
        assertNull(book.inFlight());
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertEquals(0L, book.escrowMinor());
        // proceeds=10400, fee=52, fromEscrow=10000 -> escrowToPlayer=9948, issueToPlayer=400, fee from escrow
        assertEquals(
                List.of(
                        "transfer:sell-escrow:" + escrow + "->" + player + ":9948",
                        "source:sell-issue:" + player + ":400",
                        "fee:sell-fee:" + escrow + ":52"),
                ledger.calls);
        assertTrue(chats.contains("売った ドル円 100.00 受け取り 103.48（手数料 0.52、利益 3.48）"));
    }

    @Test
    void sellUsesIssuePoolWhenEscrowCannotCoverFeeAndPartialSweepKeepsSettledAmount() {
        rules = quietRules(500L);
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.sweepResult = new FeeSplit.RouteResult(false, 0L, 750L, true, false);
        List<String> chats = new ArrayList<>();
        MarketBroker broker = broker(ledger, chats);

        // Seed extra surplus on escrow and an open 100-coin position funded by prior buy
        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);
        // Artificially empty open escrow reserve via extra escrow balance to test partial sweep
        // Escrow covers 10_400 proceeds + 2_000 remaining = 12_400; surplusCeiling=500 -> sweep=1_500
        book.escrowMinor = 12_400L;
        ledger.calls.clear();
        chats.clear();

        book.adminFx("USDJPY", "156", now + 80_000L, rules);
        broker.trade(player, "USDJPY", MarketBook.Side.SELL, 100L, null, now + 150_000L);

        // proceeds=10_400 from escrow (leaving 2_000), sweep=1_500, partial settled=750 -> left in escrow=1_250
        assertFalse(broker.inFlightActive());
        assertNull(book.inFlight());
        assertEquals(1_250L, book.escrowMinor());
        assertTrue(ledger.calls.stream().anyMatch(c -> c.equals("fee:sweep:" + escrow + ":1500")));
    }

    @Test
    void sellShortfallOnEscrowPullsRemainingFeeShareThroughIssueSource() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        MarketBroker broker = broker(ledger, new ArrayList<>());
        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);
        // Simulate depleted escrow (e.g. only 20 minor left < 52 minor fee)
        book.escrowMinor = 20L;
        ledger.calls.clear();

        book.adminFx("USDJPY", "156", now + 80_000L, rules);
        broker.trade(player, "USDJPY", MarketBook.Side.SELL, 100L, null, now + 150_000L);

        // fromEscrow=20, issue=10380; sellFeeFromEscrow=20, sellEscrowToPlayer=0, sellFeeFromIssue=32, sellIssueToPlayer=10348
        assertEquals(
                List.of(
                        "transfer:sell-escrow:" + escrow + "->" + player + ":0",
                        "source:sell-issue:" + player + ":10348",
                        "source:sell-fee-issue:" + escrow + ":32",
                        "fee:sell-fee:" + escrow + ":52"),
                ledger.calls);
    }

    @Test
    void exceptionInLedgerResetsInFlightChain() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.throwOnHold = true;
        MarketBroker broker = broker(ledger, new ArrayList<>());

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);

        assertFalse(broker.inFlightActive());
    }

    @Test
    void saveFailureAfterBuyHoldTransitionsToReversingAndResumesWithRelease() throws Exception {
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.releasePays.add(MarketEconomy.Pay.bad(false));
        ledger.beforeHoldReturn =
                () -> {
                    try {
                        store.close();
                        Files.deleteIfExists(storeFile);
                        Files.createDirectories(storeFile);
                        Files.writeString(storeFile.resolve("blocker"), "lock");
                    } catch (IOException ex) {
                        throw new RuntimeException(ex);
                    }
                };
        MarketBroker broker = broker(ledger, new ArrayList<>());

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);

        assertFalse(broker.inFlightActive());
        MarketBook.Order order = book.inFlight();
        assertEquals(MarketBook.Status.REVERSING, order.status);
        assertFalse(ledger.calls.stream().anyMatch(c -> c.startsWith("cap:")));
        assertTrue(ledger.calls.contains("rel:buy-save-rel:hold-op-1"));

        try (var stream = Files.walk(storeFile)) {
            stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        }
        ledger.calls.clear();
        broker.resumeIfIdle();

        assertFalse(broker.inFlightActive());
        assertNull(book.inFlight());
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertEquals(List.of("rel:buy-cap-rel:hold-op-1"), ledger.calls);
    }

    @Test
    void unknownCaptureKeepsBuyHeldThenAppliesForwardWhenStatusShowsCommitted() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.capturePay = MarketEconomy.Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        ledger.holdLookups.add(MarketEconomy.HoldLookup.HELD);
        List<String> chats = new ArrayList<>();
        MarketBroker broker = broker(ledger, chats);

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);

        assertFalse(broker.inFlightActive());
        MarketBook.Order order = book.inFlight();
        assertEquals(MarketBook.Status.BUY_HELD, order.status);
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertEquals(
                List.of(
                        "hold:buy-hold:" + player + "->" + escrow + ":10050",
                        "cap:buy-cap:hold-op-1",
                        "status:hold-op-1"),
                ledger.calls);

        ledger.calls.clear();
        chats.clear();
        ledger.capturePay = MarketEconomy.Pay.bad(FuguErrorCode.VALIDATION_FAILED);
        ledger.holdLookups.add(MarketEconomy.HoldLookup.COMMITTED);
        broker.resumeIfIdle();

        assertFalse(broker.inFlightActive());
        assertNull(book.inFlight());
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));
        assertEquals(10_000L, book.escrowMinor());
        assertEquals(
                List.of(
                        "cap:buy-cap:hold-op-1",
                        "status:hold-op-1",
                        "fee:buy-fee:" + escrow + ":50"),
                ledger.calls);
    }

    @Test
    void captureFailureResolvesAlreadyReleasedHoldAsFailedOrder() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.capturePay = MarketEconomy.Pay.bad(FuguErrorCode.VALIDATION_FAILED);
        ledger.holdLookups.add(MarketEconomy.HoldLookup.RELEASED);
        MarketBroker broker = broker(ledger, new ArrayList<>());

        broker.trade(player, "USDJPY", MarketBook.Side.BUY, 100L, null, now + 70_000L);

        assertNull(book.inFlight());
        assertEquals(0L, book.positionCost(player, "USDJPY"));
        assertFalse(ledger.calls.stream().anyMatch(c -> c.startsWith("rel:")));
    }

    @Test
    void reverseFailureRecoversCommittedOrReleasedHoldViaLookup() {
        RecordingLedger ledger = new RecordingLedger(escrow);
        ledger.releasePays.add(MarketEconomy.Pay.bad(false));
        ledger.holdLookups.add(MarketEconomy.HoldLookup.COMMITTED);
        MarketBook.Attempt attempt =
                book.tryAccept(player, "USDJPY", MarketBook.Side.BUY, 100L, now + 70_000L, day, rules, null);
        assertTrue(book.markBuyHeld(attempt.order().id, "hold-op-comm"));
        assertTrue(book.markReversing(attempt.order().id));
        MarketBroker broker = broker(ledger, new ArrayList<>());

        broker.resumeIfIdle();
        assertNull(book.inFlight());
        assertEquals(10_000L, book.positionCost(player, "USDJPY"));

        RecordingLedger notFoundLedger = new RecordingLedger(escrow);
        notFoundLedger.releasePays.add(MarketEconomy.Pay.bad(false));
        notFoundLedger.holdLookups.add(MarketEconomy.HoldLookup.NOT_FOUND);
        MarketBook.Attempt attempt2 =
                book.tryAccept(player, "USDJPY", MarketBook.Side.BUY, 100L, now + 150_000L, day, rules, null);
        assertTrue(book.markBuyHeld(attempt2.order().id, "hold-op-nf"));
        assertTrue(book.markReversing(attempt2.order().id));
        MarketBroker broker2 = broker(notFoundLedger, new ArrayList<>());

        broker2.resumeIfIdle();
        assertNull(book.inFlight());
        assertEquals(MarketBook.Status.FAILED, book.order(attempt2.order().id).status);
    }

    @Test
    void refreshExpiredFxHaltsPersistsClearedHaltToStore() throws Exception {
        long past = System.currentTimeMillis() - (rules.fxHaltCooldownMinutes() + 5L) * 60_000L;
        book.adminFx("USDJPY", "150", past, rules);
        MarketBook.Inst usd = book.instrument("USDJPY");
        usd.admin = false;
        usd.halted = true;
        usd.fxHaltedAtMs = past;
        usd.lastRealToken = "151";
        usd.lastRealScaled = MarketMath.scaleFxRate("151");
        usd.lastRealQuotedAt = past;
        MarketBroker broker = broker(new RecordingLedger(escrow), new ArrayList<>());
        assertTrue(broker.save());

        assertTrue(broker.refreshExpiredFxHalts());
        assertFalse(book.instrument("USDJPY").halted);
        MarketBook reloaded = store.load(day);
        assertFalse(reloaded.instrument("USDJPY").halted);
        assertEquals(0L, reloaded.instrument("USDJPY").fxHaltedAtMs);
    }

    private MarketBroker broker(RecordingLedger ledger, List<String> chats) {
        return new MarketBroker(
                book,
                store,
                ledger,
                () -> rules,
                () -> true,
                Runnable::run,
                (who, msg) -> chats.add(msg),
                Logger.getLogger("MarketBrokerTest"));
    }

    private static MarketRules quietRules(long surplusCeilingMinor) {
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
                surplusCeilingMinor,
                0,
                d.dailyMoveBps(),
                d.floorIndex(),
                d.signalCapBps(),
                d.mobBpsPerKill(),
                d.jobsBpsPer100(),
                60,
                15,
                d.fxMaxAgeDays(),
                d.fxMaxJumpBps(),
                d.historyLimit(),
                d.capProfitJobsRatioScaled(),
                d.salesSignalEnabled(),
                d.salesCoinsPerBp());
    }

    private static final class RecordingLedger implements MarketEconomy.Ledger {
        private final UUID escrowId;
        final List<String> calls = new ArrayList<>();
        MarketEconomy.Pay capturePay = MarketEconomy.Pay.good();
        final Queue<MarketEconomy.Pay> releasePays = new ArrayDeque<>();
        final Queue<MarketEconomy.HoldLookup> holdLookups = new ArrayDeque<>();
        Runnable beforeHoldReturn;
        FeeSplit.RouteResult sweepResult;
        boolean throwOnHold;
        int holdSeq;

        RecordingLedger(UUID escrowId) {
            this.escrowId = escrowId;
        }

        @Override
        public UUID escrowId() {
            return escrowId;
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> hold(
                UUID orderId, String step, UUID buyer, UUID seller, long minor) {
            if (throwOnHold) {
                throw new IllegalStateException("boom");
            }
            calls.add("hold:" + step + ":" + buyer + "->" + seller + ":" + minor);
            if (beforeHoldReturn != null) {
                beforeHoldReturn.run();
            }
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good("hold-op-" + (++holdSeq)));
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> capture(UUID orderId, String step, String holdOperationId) {
            calls.add("cap:" + step + ":" + holdOperationId);
            return CompletableFuture.completedFuture(capturePay);
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> release(UUID orderId, String step, String holdOperationId) {
            calls.add("rel:" + step + ":" + holdOperationId);
            MarketEconomy.Pay next = releasePays.isEmpty() ? MarketEconomy.Pay.good() : releasePays.poll();
            return CompletableFuture.completedFuture(next);
        }

        @Override
        public CompletableFuture<MarketEconomy.HoldLookup> holdStatus(String holdOperationId) {
            calls.add("status:" + holdOperationId);
            MarketEconomy.HoldLookup next =
                    holdLookups.isEmpty() ? MarketEconomy.HoldLookup.UNKNOWN : holdLookups.poll();
            return CompletableFuture.completedFuture(next);
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> transfer(
                UUID orderId, String step, UUID from, UUID to, long minor) {
            calls.add("transfer:" + step + ":" + from + "->" + to + ":" + minor);
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> source(UUID orderId, String step, UUID player, long minor) {
            calls.add("source:" + step + ":" + player + ":" + minor);
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<FeeSplit.RouteResult> fee(UUID orderId, String prefix, UUID payer, long minor) {
            calls.add("fee:" + prefix + ":" + payer + ":" + minor);
            if ("sweep".equals(prefix) && sweepResult != null) {
                return CompletableFuture.completedFuture(sweepResult);
            }
            long treasury = minor / 2L;
            return CompletableFuture.completedFuture(FeeSplit.RouteResult.done(treasury, minor - treasury, false, false));
        }
    }
}

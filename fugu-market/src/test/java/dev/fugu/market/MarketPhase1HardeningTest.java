package dev.fugu.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import java.nio.file.Files;
import java.util.Optional;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MarketPhase1HardeningTest {
    private final UUID playerA = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private final UUID playerB = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private final UUID escrow = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private Path dir;
    private Path dbFile;
    private MarketStore store;
    private MarketBook book;
    private MarketRules rules;
    private AtomicLong clock;

    private static long jst(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, MarketDay.ZONE).toInstant().toEpochMilli();
    }

    @BeforeEach
    void setUp() throws Exception {
        dir = Files.createTempDirectory("fugu-market-p1");
        dbFile = dir.resolve("market.db");
        store = new MarketStore(dbFile, null);
        clock = new AtomicLong(jst(2026, 12, 7, 14, 0));
        book = new MarketBook();
        book.ensure(MarketDay.dayKey(clock.get()));
        rules = quietCutoffRules();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void perPlayerConcurrencyLetsPlayerBTradeWhilePlayerAOrderIsStuck() {
        StubLedger ledger = new StubLedger(escrow);
        ledger.failCaptureForPlayer = playerA;
        List<String> chatsA = new ArrayList<>();
        List<String> chatsB = new ArrayList<>();
        MarketBroker broker = broker(ledger, chatsA, chatsB);

        broker.trade(playerA, "FUGU", MarketBook.Side.BUY, 100L, null, clock.get());
        MarketBook.Order stuckA = book.inFlightForPlayer(playerA);
        assertNotNull(stuckA);
        assertEquals(MarketBook.Status.BUY_HELD, stuckA.status);

        // Player A is blocked on a second order, while Player B trades freely without BUSY
        broker.trade(playerA, "FUGU", MarketBook.Side.BUY, 100L, null, clock.get() + 20_000L);
        assertTrue(chatsA.contains(MarketTexts.refuse(MarketBook.Refuse.BUSY)));

        broker.trade(playerB, "FUGU", MarketBook.Side.BUY, 200L, null, clock.get() + 1_000L);
        assertNull(book.inFlightForPlayer(playerB));
        assertEquals(20_000L, book.positionCost(playerB, "FUGU"));
        assertTrue(chatsB.contains("買った ふぐ水産 200.00（手数料 1.00）"));
    }

    @Test
    void retryBackoffEscalatesAndPersistsAttemptsAcrossReload() throws Exception {
        StubLedger ledger = new StubLedger(escrow);
        ledger.failCaptureForPlayer = playerA;
        MarketBroker broker = broker(ledger, new ArrayList<>(), new ArrayList<>());

        broker.trade(playerA, "FUGU", MarketBook.Side.BUY, 100L, null, clock.get());
        MarketBook.Order order = book.inFlightForPlayer(playerA);
        assertEquals(0, order.attempts);
        ledger.captureCalls = 0;

        // First resumeIfIdle runs immediately (attempt 0 -> 1, backoff 10s)
        broker.resumeIfIdle();
        assertEquals(1, ledger.captureCalls);
        assertEquals(1, order.attempts);

        // 5s later: still within 10s backoff -> skipped
        clock.addAndGet(5_000L);
        broker.resumeIfIdle();
        assertEquals(1, ledger.captureCalls);

        // +5s (total 10s): retry #2 runs (attempt 1 -> 2, backoff 20s)
        clock.addAndGet(5_000L);
        broker.resumeIfIdle();
        assertEquals(2, ledger.captureCalls);
        assertEquals(2, order.attempts);

        // Reload from SQLite confirms attempts & createdAtMs survived
        MarketBook reloaded = store.load(MarketDay.dayKey(clock.get()));
        MarketBook.Order loadedOrder = reloaded.order(order.id);
        assertNotNull(loadedOrder);
        assertEquals(2, loadedOrder.attempts);
        assertTrue(loadedOrder.createdAtMs > 0L);
    }

    @Test
    void realFxCutoffEnforcesAntiLookaheadCancelWindowAndSettlement() throws Exception {
        // Bootstrap official USDJPY on Fri 2026-12-04 at 150.00
        FxPrint fri = new FxPrint("150.00", MarketMath.scaleFxRate("150.00"), BojFx.tokyo1700(20261204), "2026-12-04");
        assertTrue(book.noteOfficialSeries("USDJPY", List.of(fri), rules, clock.get()).changed());
        assertFalse(book.instrument("USDJPY").admin);
        assertEquals("2026-12-04", book.instrument("USDJPY").lastRealObservationDate);

        StubLedger ledger = new StubLedger(escrow);
        List<String> chatsA = new ArrayList<>();
        List<String> chatsB = new ArrayList<>();
        MarketBroker broker = broker(ledger, chatsA, chatsB);

        // Mon 14:00 JST (before 15:00 cutoff): Player A queues BUY 1000
        broker.trade(playerA, "USDJPY", MarketBook.Side.BUY, 1_000L, null, clock.get());
        assertEquals(0L, book.positionCost(playerA, "USDJPY"));
        assertEquals(1, book.openFxPendingForPlayer(playerA).size());
        MarketBook.FxPending pendA1 = book.openFxPendingForPlayer(playerA).get(0);
        assertEquals(jst(2026, 12, 7, 15, 0), pendA1.cutoffAtMs);
        assertTrue(chatsA.stream().anyMatch(m -> m.contains("予約した ドル円 買い 1000.00")));

        // Persistence check across SQLite reload
        MarketBook reloaded = store.load(MarketDay.dayKey(clock.get()));
        assertEquals(1, reloaded.openFxPendingForPlayer(playerA).size());
        assertEquals(pendA1.id, reloaded.openFxPendingForPlayer(playerA).get(0).id);

        // Pre-cutoff cancel succeeds and releases Core hold
        clock.set(jst(2026, 12, 7, 14, 30));
        broker.cancelFxPending(playerA, pendA1.id, clock.get());
        assertEquals(0, book.openFxPendingForPlayer(playerA).size());
        assertTrue(chatsA.stream().anyMatch(m -> m.contains("予約を取り消した ドル円 1000.00")));

        // Re-submit at 14:40 JST (before Mon 15:00 cutoff)
        clock.set(jst(2026, 12, 7, 14, 40));
        broker.trade(playerA, "USDJPY", MarketBook.Side.BUY, 1_000L, null, clock.get());
        MarketBook.FxPending pendA2 = book.openFxPendingForPlayer(playerA).get(0);

        // At 15:00 JST (cutoff reached), cancel MUST be refused
        clock.set(jst(2026, 12, 7, 15, 0));
        broker.cancelFxPending(playerA, pendA2.id, clock.get());
        assertEquals(1, book.openFxPendingForPlayer(playerA).size());
        assertTrue(chatsA.contains(MarketTexts.fxCancelCutoffPassed()));

        // At 15:30 JST Mon (AFTER Mon 15:00 cutoff): Player B submits BUY 1000 -> targets Tue 15:00 cutoff!
        clock.set(jst(2026, 12, 7, 15, 30));
        broker.trade(playerB, "USDJPY", MarketBook.Side.BUY, 1_000L, null, clock.get());
        MarketBook.FxPending pendB = book.openFxPendingForPlayer(playerB).get(0);
        assertEquals(jst(2026, 12, 8, 15, 0), pendB.cutoffAtMs);

        // Mon 17:00 JST BOJ publishes 153.00 (+2%): ONLY Player A settles; Player B MUST WAIT for Tuesday!
        clock.set(jst(2026, 12, 7, 17, 5));
        FxPrint mon = new FxPrint("153.00", MarketMath.scaleFxRate("153.00"), BojFx.tokyo1700(20261207), "2026-12-07");
        MarketBook.FxIngestResult monRes = book.noteOfficialSeries("USDJPY", List.of(fri, mon), rules, clock.get());
        assertTrue(monRes.newOfficialPublished());
        broker.save();
        int settledMon = broker.settleEligibleFxPending("USDJPY", mon.observationDate(), mon.quotedAtMs(), false);
        assertEquals(1, settledMon);
        assertEquals(0, book.openFxPendingForPlayer(playerA).size());
        assertEquals(100_000L, book.positionCost(playerA, "USDJPY"));
        assertEquals(1, book.openFxPendingForPlayer(playerB).size());
        assertEquals(0L, book.positionCost(playerB, "USDJPY"));

        // Trade history & candles recorded for Player A's settled BUY
        List<MarketStore.TradeRecord> tradesA = store.listTradesForPlayer(playerA, 10);
        assertEquals(1, tradesA.size());
        assertEquals(10_200L, tradesA.get(0).index());
        assertFalse(store.listCandles("USDJPY", "10m", 0L, 10).isEmpty());

        // Tue 17:00 JST BOJ publishes 156.00: Player B now settles at 156.00 (index 10_400)!
        clock.set(jst(2026, 12, 8, 17, 5));
        FxPrint tue = new FxPrint("156.00", MarketMath.scaleFxRate("156.00"), BojFx.tokyo1700(20261208), "2026-12-08");
        book.noteOfficialSeries("USDJPY", List.of(fri, mon, tue), rules, clock.get());
        broker.save();
        int settledTue = broker.settleEligibleFxPending("USDJPY", tue.observationDate(), tue.quotedAtMs(), false);
        assertEquals(1, settledTue);
        assertEquals(0, book.openFxPendingForPlayer(playerB).size());
        assertEquals(100_000L, book.positionCost(playerB, "USDJPY"));
        assertEquals(10_400L, store.listTradesForPlayer(playerB, 10).get(0).index());
    }

    @Test
    void realFxCutoffSellReservesUnitsProtectsEscrowAndSettlesOrRefundsSafely() throws Exception {
        FxPrint day1 = new FxPrint("1.1000", MarketMath.scaleFxRate("1.1000", MarketMath.EURUSD_MIN_FX_SCALED, MarketMath.EURUSD_MAX_FX_SCALED),
                EcbFx.berlin1600(LocalDate.parse("2026-12-04")), "2026-12-04");
        book.noteOfficialSeries("EURUSD", List.of(day1), rules, clock.get());

        // Seed Player A position directly (1000 coins = 100_000 minor at index 10_000)
        MarketBook.Pos pos = new MarketBook.Pos(playerA, "EURUSD");
        pos.costMinor = 100_000L;
        pos.unitsScaled = 100_000L;
        pos.firstBoughtAtMs = clock.get();
        book.positions.put(MarketBook.key(playerA, "EURUSD"), pos);
        book.escrowMinor = 100_000L;

        StubLedger ledger = new StubLedger(escrow);
        List<String> chatsA = new ArrayList<>();
        MarketBroker broker = broker(ledger, chatsA, new ArrayList<>());

        // Mon 20:00 JST (before ECB 21:00 cutoff): queue SELL 1000
        clock.set(jst(2026, 12, 7, 20, 0));
        broker.trade(playerA, "EURUSD", MarketBook.Side.SELL, 1_000L, null, clock.get());
        assertEquals(0L, book.positionCost(playerA, "EURUSD"));
        // openCost MUST still include reserved SELL so escrow cannot be swept prematurely!
        assertEquals(100_000L, book.openCost());
        assertEquals(1, book.openFxPendingForPlayer(playerA).size());

        // Double-sell immediately refused
        broker.trade(playerA, "EURUSD", MarketBook.Side.SELL, 1_000L, null, clock.get() + 20_000L);
        assertTrue(chatsA.contains(MarketTexts.refuse(MarketBook.Refuse.POSITION)));

        // Cancel before cutoff restores position atomically
        MarketBook.FxPending sellPend = book.openFxPendingForPlayer(playerA).get(0);
        broker.cancelFxPending(playerA, sellPend.id, clock.get() + 30_000L);
        assertEquals(100_000L, book.positionCost(playerA, "EURUSD"));
        assertEquals(0, book.openFxPendingForPlayer(playerA).size());

        // Re-submit SELL and settle on Mon ECB fixing (1.1550, +5%)
        broker.trade(playerA, "EURUSD", MarketBook.Side.SELL, 1_000L, null, clock.get() + 40_000L);
        clock.set(jst(2026, 12, 8, 0, 10));
        FxPrint day2 = new FxPrint("1.1550", MarketMath.scaleFxRate("1.1550", MarketMath.EURUSD_MIN_FX_SCALED, MarketMath.EURUSD_MAX_FX_SCALED),
                EcbFx.berlin1600(LocalDate.parse("2026-12-07")), "2026-12-07");
        book.noteOfficialSeries("EURUSD", List.of(day1, day2), rules, clock.get());
        broker.save();
        assertEquals(1, broker.settleEligibleFxPending("EURUSD", day2.observationDate(), day2.quotedAtMs(), false));
        assertEquals(0L, book.positionCost(playerA, "EURUSD"));
        assertEquals(0L, book.openCost());
        assertEquals(1, store.listTradesForPlayerAndInstrument(playerA, "EURUSD", 10).size());
        assertTrue(store.listTradesForPlayerAndInstrument(playerA, "EURUSD", 10).get(0).profitMinor() > 0L);
    }

    @Test
    void fxSeriesAnchorPreservedForExistingPositionsAndCandlesPruned() throws Exception {
        FxPrint d1 = new FxPrint("150.00", MarketMath.scaleFxRate("150.00"), BojFx.tokyo1700(20261201), "2026-12-01");
        FxPrint d2 = new FxPrint("153.00", MarketMath.scaleFxRate("153.00"), BojFx.tokyo1700(20261202), "2026-12-02");
        FxPrint d3 = new FxPrint("156.00", MarketMath.scaleFxRate("156.00"), BojFx.tokyo1700(20261203), "2026-12-03");
        // First bootstrap anchors to latest (153.00) and populates history from [150, 153]
        book.noteOfficialSeries("USDJPY", List.of(d1, d2), rules, clock.get());
        long anchor = book.instrument("USDJPY").anchorRateScaled;
        assertEquals(MarketMath.scaleFxRate("153.00"), anchor);
        assertEquals(10_000L, book.instrument("USDJPY").index);
        assertEquals(2, book.instrument("USDJPY").history.size());

        // Subsequent update MUST preserve anchor so existing positions keep exact P&L
        book.noteOfficialSeries("USDJPY", List.of(d1, d2, d3), rules, clock.get() + 10_000L);
        assertEquals(anchor, book.instrument("USDJPY").anchorRateScaled);
        assertEquals(MarketMath.fxIndex(anchor, d3.rateScaled()), book.instrument("USDJPY").index);

        // Batch observations & candles & idempotent trade insert
        assertEquals(3, store.insertFxObservationsBatch("USDJPY", List.of(d1, d2, d3), clock.get()));
        assertEquals(0, store.insertFxObservationsBatch("USDJPY", List.of(d1, d2, d3), clock.get()));
        assertEquals(3, store.countFxObservations("USDJPY"));
        assertEquals("2026-12-02", store.listRecentFxObservations("USDJPY", 2).get(0).observationDate());
        assertEquals("2026-12-03", store.listRecentFxObservations("USDJPY", 2).get(1).observationDate());

        store.recordFxCandles("USDJPY", List.of(d1, d2, d3), anchor);
        assertEquals(3, store.listCandles("USDJPY", "1d", 0L, 10).size());

        UUID oid = UUID.randomUUID();
        assertTrue(store.insertTrade(oid, playerA, "FUGU", MarketBook.Side.BUY, 10_000L, 10_000L, 10_000L, 50L, 0L, clock.get()));
        assertFalse(store.insertTrade(oid, playerA, "FUGU", MarketBook.Side.BUY, 10_000L, 10_000L, 10_000L, 50L, 0L, clock.get()));

        // Candle retention pruning: old 10m deleted, recent 10m kept
        store.upsertCandle("FUGU", "10m", clock.get() - MarketStore.RETENTION_10M_MS - 10_000L, 10_000L, 10_000L, 10_000L, 10_000L, 0L);
        store.upsertCandle("FUGU", "10m", clock.get() - 60_000L, 10_000L, 10_000L, 10_000L, 10_000L, 0L);
        assertEquals(1, store.pruneOldCandles(clock.get()));
        assertEquals(1, store.listCandles("FUGU", "10m", 0L, 10).size());
    }

    @Test
    void sellSettlementOverProfitCapRefundsPositionWithoutLoss() {
        // Low profit cap = 100 minor (1 coin)
        MarketRules tightCap = withCaps(5_000_000L, 100L, 1_000_000L);
        rules = tightCap;
        FxPrint day1 = new FxPrint("150.00", MarketMath.scaleFxRate("150.00"), BojFx.tokyo1700(20261204), "2026-12-04");
        book.noteOfficialSeries("USDJPY", List.of(day1), rules, clock.get());
        MarketBook.Pos pos = new MarketBook.Pos(playerA, "USDJPY");
        pos.costMinor = 100_000L;
        pos.unitsScaled = 100_000L;
        book.positions.put(MarketBook.key(playerA, "USDJPY"), pos);
        book.escrowMinor = 100_000L;

        List<String> chatsA = new ArrayList<>();
        MarketBroker broker = broker(new StubLedger(escrow), chatsA, new ArrayList<>());
        broker.trade(playerA, "USDJPY", MarketBook.Side.SELL, 1_000L, null, clock.get());
        assertEquals(0L, book.positionCost(playerA, "USDJPY"));

        // Next day rate +6% (profit ~5500 minor > 100 cap) -> must safely refund position
        clock.set(jst(2026, 12, 7, 17, 5));
        FxPrint day2 = new FxPrint("159.00", MarketMath.scaleFxRate("159.00"), BojFx.tokyo1700(20261207), "2026-12-07");
        book.noteOfficialSeries("USDJPY", List.of(day1, day2), rules, clock.get());
        broker.save();
        assertEquals(0, broker.settleEligibleFxPending("USDJPY", day2.observationDate(), day2.quotedAtMs(), false));
        assertEquals(100_000L, book.positionCost(playerA, "USDJPY"));
        assertEquals(100_000L, book.positionOf(playerA, "USDJPY").unitsScaled);
        assertTrue(chatsA.stream().anyMatch(m -> m.contains("持ち分へ戻しました")));
    }

    @Test
    void reservedFxSellCountsTowardInstrumentCapSoCancelCannotBypassCap() {
        rules = withCaps(100_000L, 500_000L, 1_000_000L);
        FxPrint day1 = new FxPrint("150.00", MarketMath.scaleFxRate("150.00"), BojFx.tokyo1700(20261204), "2026-12-04");
        book.noteOfficialSeries("USDJPY", List.of(day1), rules, clock.get());
        MarketBook.Pos pos = new MarketBook.Pos(playerA, "USDJPY");
        pos.costMinor = 100_000L;
        pos.unitsScaled = 100_000L;
        book.positions.put(MarketBook.key(playerA, "USDJPY"), pos);
        book.escrowMinor = 100_000L;

        List<String> chatsA = new ArrayList<>();
        MarketBroker broker = broker(new StubLedger(escrow), chatsA, new ArrayList<>());
        // Reserve full 1000-coin position for SELL pending
        broker.trade(playerA, "USDJPY", MarketBook.Side.SELL, 1_000L, null, clock.get());
        // Attempting BUY 100 while at cap must be refused so cancelling SELL can never exceed capInstrument
        broker.trade(playerA, "USDJPY", MarketBook.Side.BUY, 100L, null, clock.get() + 1_000L);
        assertTrue(chatsA.contains(MarketTexts.refuse(MarketBook.Refuse.CAP_INSTRUMENT)));
    }

    @Test
    void concurrentSweepGuardPreventsDoubleSweep() {
        rules = withCaps(5_000_000L, 500_000L, 1_000_000L);
        MarketRules lowCeiling = new MarketRules(
                rules.feeBps(), rules.treasurySharePercent(), rules.baseUnitMinor(),
                rules.capInstrumentMinor(), rules.capPlayerMinor(), rules.capOrderMinor(), rules.capServerMinor(),
                rules.capProfitMinor(), rules.capIssueMinor(), 1_000L,
                0, rules.dailyMoveBps(), rules.floorIndex(), rules.signalCapBps(),
                rules.mobBpsPerKill(), rules.jobsBpsPer100(), 0, 0,
                rules.fxMaxAgeDays(), rules.fxMaxJumpBps(), rules.historyLimit(), rules.capProfitJobsRatioScaled(),
                rules.salesSignalEnabled(), rules.salesCoinsPerBp());
        String day = MarketDay.dayKey(clock.get());
        // Seed two players with FUGU positions and large escrow surplus
        for (UUID p : List.of(playerA, playerB)) {
            MarketBook.Pos pos = new MarketBook.Pos(p, "FUGU");
            pos.costMinor = 10_000L;
            pos.unitsScaled = 10_000L;
            book.positions.put(MarketBook.key(p, "FUGU"), pos);
        }
        book.escrowMinor = 50_000L;
        MarketBook.Order sellA = book.tryAccept(playerA, "FUGU", MarketBook.Side.SELL, 100L, clock.get(), day, lowCeiling, null).order();
        MarketBook.Order sellB = book.tryAccept(playerB, "FUGU", MarketBook.Side.SELL, 100L, clock.get(), day, lowCeiling, null).order();
        book.markSellEscrowPaid(sellA.id);
        book.markSellNetPaid(sellA.id);
        book.markSellEscrowPaid(sellB.id);
        book.markSellNetPaid(sellB.id);

        long sweepA = book.beginSweep(sellA.id, lowCeiling);
        assertTrue(sweepA > 0L);
        assertEquals(MarketBook.Status.SWEEP, sellA.status);
        // While sellA is sweeping, sellB must NOT start a second concurrent sweep
        assertEquals(0L, book.beginSweep(sellB.id, lowCeiling));
        assertEquals(MarketBook.Status.APPLIED, sellB.status);
    }

    @Test
    void marketEconomyPayHoldPreservesRetryableErrorCodesAndExceptions() {
        MarketEconomy.Pay unknown =
                MarketEconomy.payHold(
                        new CurrencyService.PostingResult(FuguErrorCode.COMMIT_UNKNOWN, Optional.empty(), Optional.empty(), false),
                        null);
        assertFalse(unknown.ok());
        assertTrue(unknown.isRetryableUnknown());
        assertEquals(FuguErrorCode.COMMIT_UNKNOWN, unknown.errorCode());

        MarketEconomy.Pay queueFull =
                MarketEconomy.payHold(
                        new CurrencyService.PostingResult(FuguErrorCode.QUEUE_FULL, Optional.empty(), Optional.empty(), false),
                        null);
        assertTrue(queueFull.isRetryableUnknown());

        MarketEconomy.Pay threw = MarketEconomy.payHold(null, new RuntimeException("timeout"));
        assertTrue(threw.isRetryableUnknown());
        assertEquals(FuguErrorCode.COMMIT_UNKNOWN, threw.errorCode());

        MarketEconomy.Pay nsf =
                MarketEconomy.payHold(
                        new CurrencyService.PostingResult(FuguErrorCode.VALIDATION_FAILED, Optional.empty(), Optional.empty(), false),
                        null);
        assertFalse(nsf.isRetryableUnknown());
        assertTrue(nsf.nsf());

        MarketEconomy.Pay ok =
                MarketEconomy.payHold(
                        new CurrencyService.PostingResult(FuguErrorCode.OK, Optional.of(new OperationId("op-42")), Optional.empty(), false),
                        null);
        assertTrue(ok.ok());
        assertEquals("op-42", ok.operationId());
    }

    @Test
    void unknownHoldOnFxPendingAndRegularBuyKeepsStateForIdempotentRetry() {
        FxPrint fri = new FxPrint("150.00", MarketMath.scaleFxRate("150.00"), BojFx.tokyo1700(20261204), "2026-12-04");
        book.noteOfficialSeries("USDJPY", List.of(fri), rules, clock.get());

        StubLedger ledger = new StubLedger(escrow);
        ledger.nextHoldResult = MarketEconomy.Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        List<String> chatsA = new ArrayList<>();
        MarketBroker broker = broker(ledger, chatsA, new ArrayList<>());

        // FX BUY pending hold returns COMMIT_UNKNOWN -> MUST stay HOLDING (not FAILED!)
        broker.trade(playerA, "USDJPY", MarketBook.Side.BUY, 500L, null, clock.get());
        assertEquals(1, book.activeFxPending().size());
        assertEquals(MarketBook.FxPendingStatus.HOLDING, book.activeFxPending().get(0).status);

        // Next resumeIfIdle retries with same idempotent key and transitions HOLDING -> OPEN
        ledger.nextHoldResult = null;
        broker.resumeIfIdle();
        assertEquals(1, book.openFxPendingForPlayer(playerA).size());
        assertEquals(MarketBook.FxPendingStatus.OPEN, book.openFxPendingForPlayer(playerA).get(0).status);

        // Regular fiction BUY hold returns COMMIT_UNKNOWN -> MUST stay BUY_OPEN and succeed on resume
        ledger.nextHoldResult = MarketEconomy.Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        broker.trade(playerB, "FUGU", MarketBook.Side.BUY, 200L, null, clock.get());
        assertNotNull(book.inFlightForPlayer(playerB));
        assertEquals(MarketBook.Status.BUY_OPEN, book.inFlightForPlayer(playerB).status);

        ledger.nextHoldResult = null;
        broker.resumeIfIdle();
        assertNull(book.inFlightForPlayer(playerB));
        assertEquals(20_000L, book.positionCost(playerB, "FUGU"));
    }

    @Test
    void unknownTransferOnSellEscrowKeepsSellReservedWithoutDoublePayout() {
        StubLedger ledger = new StubLedger(escrow);
        MarketBroker broker = broker(ledger, new ArrayList<>(), new ArrayList<>());
        broker.trade(playerA, "FUGU", MarketBook.Side.BUY, 100L, null, clock.get());
        assertEquals(10_000L, book.positionCost(playerA, "FUGU"));

        // Transfer outcome unknown (COMMIT_UNKNOWN) MUST keep SELL_RESERVED and NOT restore position
        ledger.nextTransferResult = MarketEconomy.Pay.bad(FuguErrorCode.COMMIT_UNKNOWN);
        broker.trade(playerA, "FUGU", MarketBook.Side.SELL, 100L, null, clock.get() + 1_000L);
        MarketBook.Order inFlight = book.inFlightForPlayer(playerA);
        assertNotNull(inFlight);
        assertEquals(MarketBook.Status.SELL_RESERVED, inFlight.status);
        assertEquals(0L, book.positionCost(playerA, "FUGU"));

        // Idempotent retry on resumeIfIdle completes cleanly without restoring/double-paying
        ledger.nextTransferResult = null;
        broker.resumeIfIdle();
        assertNull(book.inFlightForPlayer(playerA));
        assertEquals(0L, book.positionCost(playerA, "FUGU"));
        assertEquals(0L, book.escrowMinor());

        // Definitive failure (INTERNAL / VALIDATION_FAILED) DOES safely restore position
        broker.trade(playerB, "FUGU", MarketBook.Side.BUY, 100L, null, clock.get() + 2_000L);
        ledger.nextTransferResult = MarketEconomy.Pay.bad(FuguErrorCode.VALIDATION_FAILED);
        broker.trade(playerB, "FUGU", MarketBook.Side.SELL, 100L, null, clock.get() + 3_000L);
        assertNull(book.inFlightForPlayer(playerB));
        assertEquals(10_000L, book.positionCost(playerB, "FUGU"));
    }

    private static MarketRules withCaps(long capInstMinor, long capProfitMinor, long capIssueMinor) {
        MarketRules d = quietCutoffRules();
        return new MarketRules(
                d.feeBps(), d.treasurySharePercent(), d.baseUnitMinor(),
                capInstMinor, d.capPlayerMinor(), d.capOrderMinor(), d.capServerMinor(),
                capProfitMinor, capIssueMinor, d.surplusCeilingMinor(),
                0, d.dailyMoveBps(), d.floorIndex(), d.signalCapBps(),
                d.mobBpsPerKill(), d.jobsBpsPer100(), 0, 0,
                d.fxMaxAgeDays(), d.fxMaxJumpBps(), d.historyLimit(), d.capProfitJobsRatioScaled(),
                d.salesSignalEnabled(), d.salesCoinsPerBp(),
                d.mobBaselinePerPeriod(), d.jobsBaselineCoinsPerPeriod(),
                d.meanReversionDeadbandBps(), d.meanReversionStrengthBps(), d.meanReversionCapBps(),
                d.fxHaltCooldownMinutes(), FxSchedule.SettlementMode.CUTOFF, "15:00", "21:00");
    }

    private MarketBroker broker(StubLedger ledger, List<String> chatsA, List<String> chatsB) {
        return new MarketBroker(
                book,
                store,
                ledger,
                () -> rules,
                () -> true,
                Runnable::run,
                (who, msg) -> {
                    if (playerA.equals(who)) {
                        chatsA.add(msg);
                    } else if (playerB.equals(who)) {
                        chatsB.add(msg);
                    }
                },
                Logger.getLogger("MarketPhase1HardeningTest"),
                clock::get);
    }

    private static MarketRules quietCutoffRules() {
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
                d.signalCapBps(),
                d.mobBpsPerKill(),
                d.jobsBpsPer100(),
                0,
                0,
                d.fxMaxAgeDays(),
                d.fxMaxJumpBps(),
                d.historyLimit(),
                d.capProfitJobsRatioScaled(),
                d.salesSignalEnabled(),
                d.salesCoinsPerBp(),
                d.mobBaselinePerPeriod(),
                d.jobsBaselineCoinsPerPeriod(),
                d.meanReversionDeadbandBps(),
                d.meanReversionStrengthBps(),
                d.meanReversionCapBps(),
                d.fxHaltCooldownMinutes(),
                FxSchedule.SettlementMode.CUTOFF,
                "15:00",
                "21:00");
    }

    private static final class StubLedger implements MarketEconomy.Ledger {
        private final UUID escrowId;
        UUID failCaptureForPlayer;
        MarketEconomy.Pay nextHoldResult;
        MarketEconomy.Pay nextTransferResult;
        int holdSeq;
        int captureCalls;
        final java.util.Map<String, UUID> holdOwner = new java.util.HashMap<>();

        StubLedger(UUID escrowId) {
            this.escrowId = escrowId;
        }

        @Override
        public UUID escrowId() {
            return escrowId;
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> hold(
                UUID orderId, String step, UUID buyer, UUID seller, long minor) {
            if (nextHoldResult != null) {
                return CompletableFuture.completedFuture(nextHoldResult);
            }
            String opId = "hold-" + (++holdSeq);
            holdOwner.put(opId, buyer);
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good(opId));
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> capture(
                UUID orderId, String step, String holdOperationId) {
            captureCalls++;
            UUID owner = holdOwner.get(holdOperationId);
            if (failCaptureForPlayer != null && failCaptureForPlayer.equals(owner)) {
                return CompletableFuture.completedFuture(MarketEconomy.Pay.bad(FuguErrorCode.COMMIT_UNKNOWN));
            }
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> release(
                UUID orderId, String step, String holdOperationId) {
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> transfer(
                UUID orderId, String step, UUID from, UUID to, long minor) {
            if (nextTransferResult != null) {
                return CompletableFuture.completedFuture(nextTransferResult);
            }
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<MarketEconomy.Pay> source(
                UUID orderId, String step, UUID player, long minor) {
            return CompletableFuture.completedFuture(MarketEconomy.Pay.good());
        }

        @Override
        public CompletableFuture<FeeSplit.RouteResult> fee(
                UUID orderId, String prefix, UUID payer, long minor) {
            long treasury = minor / 2L;
            return CompletableFuture.completedFuture(
                    FeeSplit.RouteResult.done(treasury, minor - treasury, false, false));
        }

        @Override
        public CompletableFuture<MarketEconomy.HoldLookup> holdStatus(String holdOperationId) {
            return CompletableFuture.completedFuture(MarketEconomy.HoldLookup.HELD);
        }
    }
}

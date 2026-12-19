package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuctionRecoveryAndBidTest {
    @TempDir Path temp;

    private static final CurrencyId CURRENCY = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("test-dep"), 1L);

    @Test
    void okHoldRejectsReleasedReplayAndMissingStatus() {
        OperationId op = new OperationId("op-1");
        assertTrue(AuctionEconomy.okHold(CurrencyService.PostingResult.held(op, false)));
        assertTrue(AuctionEconomy.okHold(CurrencyService.PostingResult.held(op, true)));
        assertFalse(AuctionEconomy.okHold(CurrencyService.PostingResult.released(op, true)));
        assertFalse(AuctionEconomy.okHold(CurrencyService.PostingResult.committed(op, false)));
        assertFalse(AuctionEconomy.okHold(CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED)));
        assertFalse(
                AuctionEconomy.okHold(
                        new CurrencyService.PostingResult(
                                FuguErrorCode.OK, Optional.of(op), Optional.empty(), false)));
        assertFalse(AuctionEconomy.okHold(null));
    }

    @Test
    void listOpenReturnsEmptyOptionalOnFailureInsteadOfEmptyList() {
        UUID buyer = UUID.randomUUID();
        CurrencyService throwingCurrency =
                new FakeCurrencyService() {
                    @Override
                    public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
                        throw new IllegalStateException("sqlite busy");
                    }
                };
        AuctionEconomy failingEconomy =
                new AuctionEconomy(
                        Logger.getLogger("AuctionTest"),
                        "fugu_coin",
                        50,
                        UUID.randomUUID(),
                        () -> Optional.of(throwingCurrency),
                        () -> Optional.of(CTX));
        assertTrue(failingEconomy.listOpen(buyer, CTX).isEmpty());

        CurrencyService emptyCurrency = new FakeCurrencyService();
        AuctionEconomy okEconomy =
                new AuctionEconomy(
                        Logger.getLogger("AuctionTest"),
                        "fugu_coin",
                        50,
                        UUID.randomUUID(),
                        () -> Optional.of(emptyCurrency),
                        () -> Optional.of(CTX));
        Optional<List<CurrencyService.OpenHold>> emptyResult = okEconomy.listOpen(buyer, CTX);
        assertTrue(emptyResult.isPresent());
        assertTrue(emptyResult.get().isEmpty());
    }

    @Test
    void bootCancelStopsBeforeSweepWhenReleaseKnownFails() {
        FakeCurrencyService currency = new FakeCurrencyService();
        currency.failNextRelease = true;
        AuctionService service = createService(currency, Runnable::run, Runnable::run);

        UUID bidder = UUID.randomUUID();
        AuctionLot lot = newLot(UUID.randomUUID(), bidder);
        lot.standing = hold(1, bidder, "Bidder", 500L, "net-1", "tax-1", false);
        service.setLotForTest(lot);

        service.bootCancelForTest(CTX);

        assertEquals(0, currency.listOpenCalls.size(), "sweep must not run when releaseKnown fails");
        assertFalse(service.busyForTest());
        assertNotNull(service.lotForTest(), "lot must remain for retry");
    }

    @Test
    void sweepRunsListOpenOffWriterThreadDeduplicatesBuyersAndFailsIfAnyBuyerFails() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService();
        ExecutorService writerExec =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "fugu-sqlite-writer"));
        ExecutorService asyncExec =
                Executors.newSingleThreadExecutor(r -> new Thread(r, "auction-async-worker"));
        try {
            currency.releaseExecutor = writerExec;
            UUID buyer1 = UUID.randomUUID();
            UUID buyer2 = UUID.randomUUID();
            UUID keepOpBuyer = buyer1;
            currency.openHolds.put(
                    buyer1,
                    List.of(
                            new CurrencyService.OpenHold(
                                    new OperationId("op-keep"),
                                    new PlayerId(keepOpBuyer.toString()),
                                    new PlayerId(UUID.randomUUID().toString()),
                                    Money.ofMinor(CURRENCY, 100L),
                                    AuctionEconomy.REASON),
                            new CurrencyService.OpenHold(
                                    new OperationId("op-stale-1"),
                                    new PlayerId(keepOpBuyer.toString()),
                                    new PlayerId(UUID.randomUUID().toString()),
                                    Money.ofMinor(CURRENCY, 200L),
                                    AuctionEconomy.REASON)));
            currency.openHolds.put(
                    buyer2,
                    List.of(
                            new CurrencyService.OpenHold(
                                    new OperationId("op-stale-2"),
                                    new PlayerId(buyer2.toString()),
                                    new PlayerId(UUID.randomUUID().toString()),
                                    Money.ofMinor(CURRENCY, 300L),
                                    AuctionEconomy.REASON)));

            AuctionService service = createService(currency, Runnable::run, asyncExec);
            AuctionLot lot = newLot(UUID.randomUUID(), buyer1);
            lot.participants.add(buyer1);
            lot.participants.add(buyer2);
            lot.standing = hold(2, buyer1, "B1", 100L, "op-keep", null, false);
            lot.stale.add(hold(1, buyer1, "B1", 200L, "op-stale-1", null, false));
            lot.stale.add(hold(3, buyer2, "B2", 300L, "op-stale-2", null, false));
            service.setLotForTest(lot);

            // Invoke sweep from the writer thread without blocking writerExec; await from test thread
            Boolean ok =
                    CompletableFuture.supplyAsync(
                                    () -> service.sweepForTest(CTX, lot.id, "op-keep"),
                                    writerExec)
                            .thenCompose(f -> f)
                            .get(5, TimeUnit.SECONDS);
            assertTrue(ok);
            assertEquals(2, currency.listOpenCalls.size(), "duplicate buyers must be deduplicated");
            for (String threadName : currency.listOpenThreadNames) {
                assertNotEquals("fugu-sqlite-writer", threadName, "listOpen must not run on writer thread");
                assertEquals("auction-async-worker", threadName);
            }
            assertEquals(List.of("op-stale-1", "op-stale-2"), currency.releasedOperationIds);

            // If any buyer's listOpen fails, sweep must return false
            currency.failingBuyer = buyer2;
            Boolean failed =
                    CompletableFuture.supplyAsync(
                                    () -> service.sweepForTest(CTX, lot.id, "op-keep"),
                                    writerExec)
                            .thenCompose(f -> f)
                            .get(5, TimeUnit.SECONDS);
            assertFalse(failed);
        } finally {
            writerExec.shutdownNow();
            asyncExec.shutdownNow();
        }
    }

    @Test
    void sameBidderOverBalanceRejectsBeforeReleasingExistingHold() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService();
        UUID bidder = UUID.randomUUID();
        currency.balances.put(bidder, 5_000L);
        AuctionService service = createService(currency, Runnable::run, Runnable::run);

        AuctionLot lot = newLot(UUID.randomUUID(), bidder);
        AuctionLot.Hold existing = hold(1, bidder, "Bidder", 10_000L, "net-1", "tax-1", false);
        lot.standing = existing;
        lot.nextSeq = 2;
        service.setLotForTest(lot);

        boolean ok = service.placeForTest(bidder, "Bidder", 20_000L, 1_000L).get(5, TimeUnit.SECONDS);
        assertFalse(ok);
        assertEquals("broke", service.placeCodeForTest());
        assertTrue(currency.releasedOperationIds.isEmpty(), "existing hold must not be released");
        assertEquals(existing, service.lotForTest().standing);
    }

    @Test
    void sameBidderRepeatedReholdIncrementsSeqAndNeverCollidesOrAcceptsReleasedReplay() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService();
        UUID bidder = UUID.randomUUID();
        // Pre-check passes with 100_000, but actual holdFundsAsync for 20_000 fails (simulating concurrent spend)
        currency.balances.put(bidder, 100_000L);
        currency.failHoldOverAmount = 15_000L;
        AuctionService service = createService(currency, Runnable::run, Runnable::run);

        AuctionLot lot = newLot(UUID.randomUUID(), bidder);
        lot.standing = hold(1, bidder, "Bidder", 10_000L, "net-1", "tax-1", false);
        lot.nextSeq = 2;
        service.setLotForTest(lot);

        // 1st failed raise: releases seq=1, tries hold-net-2 (fails), reholds with seq=3 (NOT old.seq=1)
        assertFalse(service.placeForTest(bidder, "Bidder", 20_000L, 1_000L).get(5, TimeUnit.SECONDS));
        assertNotNull(service.lotForTest().standing);
        assertEquals(3, service.lotForTest().standing.seq);
        assertTrue(service.lotForTest().standing.rehold);
        assertEquals(4, service.lotForTest().nextSeq);

        // 2nd failed raise: releases seq=3, tries hold-net-4 (fails), reholds with seq=5
        assertFalse(service.placeForTest(bidder, "Bidder", 25_000L, 2_000L).get(5, TimeUnit.SECONDS));
        assertNotNull(service.lotForTest().standing);
        assertEquals(5, service.lotForTest().standing.seq);
        assertTrue(service.lotForTest().standing.rehold);
        assertEquals(6, service.lotForTest().nextSeq);
        assertTrue(
                currency.holdKeys.stream().anyMatch(k -> k.endsWith("-rehold-net-3")),
                "first rehold must use seq 3");
        assertTrue(
                currency.holdKeys.stream().anyMatch(k -> k.endsWith("-rehold-net-5")),
                "second rehold must use seq 5");
        assertEquals(currency.holdKeys.size(), currency.holdKeys.stream().distinct().count(), "no key reuse");

        // If a buggy replay ever returns RELEASED for rehold, okHold must reject it so dead hold is never stored
        currency.returnReleasedOnRehold = true;
        assertFalse(service.placeForTest(bidder, "Bidder", 30_000L, 3_000L).get(5, TimeUnit.SECONDS));
        assertNull(service.lotForTest().standing, "RELEASED replay must not restore standing hold");
    }

    @Test
    void b257SettleGateSkipsAbortAfterCaptureAndNeverStallsInCancelled() {
        // P1: captureDone lot whose item re-judges banned/undecidable (rule flip or
        // restart with FuguBags disabled). The captured net hold cannot be released,
        // so the gate must be skipped and the settle resumed instead of bootCancel
        // looping forever in CANCELLED.
        FakeCurrencyService currency = new FakeCurrencyService();
        AuctionService service = createService(currency, Runnable::run, Runnable::run);
        service.setRecoveredForTest(true);
        UUID bidder = UUID.randomUUID();
        AuctionLot lot = newLot(UUID.randomUUID(), bidder);
        lot.bidEndsAtMs = 1L;
        lot.itemBytes = "FAKE:DIAMOND:1".getBytes(StandardCharsets.UTF_8);
        lot.standing = hold(1, bidder, "Bidder", 500L, "net-1", "tax-1", false);
        lot.captureDone = true;
        lot.sinkDone = true;
        lot.taxReleased = true;
        service.setLotForTest(lot);

        service.tick();
        assertNotNull(service.lotForTest());
        assertEquals(AuctionLot.Phase.SETTLING, service.lotForTest().phase,
                "captured lot must resume settle, never enter the CANCELLED abort loop");
        assertTrue(currency.releasedOperationIds.isEmpty(),
                "captured hold must not be released: " + currency.releasedOperationIds);
        assertFalse(service.busyForTest());

        // Winner delivery cannot decode in this harness, so the lot stays in the
        // ordinary settle-retry posture; a second tick must behave identically.
        service.tick();
        assertEquals(AuctionLot.Phase.SETTLING, service.lotForTest().phase);
        assertTrue(currency.releasedOperationIds.isEmpty());
        assertFalse(service.busyForTest());
    }

    @Test
    void b257SettleGateSkipsAbortAfterItemDeliveredAndCompletes() {
        // P1: itemDelivered lot (crash between delivery save and lot clear) with a
        // flipped ban judgement must simply finish settling and clear the lot.
        FakeCurrencyService currency = new FakeCurrencyService();
        AuctionService service = createService(currency, Runnable::run, Runnable::run);
        service.setRecoveredForTest(true);
        UUID bidder = UUID.randomUUID();
        AuctionLot lot = newLot(UUID.randomUUID(), bidder);
        lot.bidEndsAtMs = 1L;
        lot.itemBytes = "FAKE:DIAMOND:1".getBytes(StandardCharsets.UTF_8);
        lot.standing = hold(1, bidder, "Bidder", 500L, "net-1", "tax-1", false);
        lot.captureDone = true;
        lot.sinkDone = true;
        lot.taxReleased = true;
        lot.itemDelivered = true;
        service.setLotForTest(lot);

        service.tick();
        assertNull(service.lotForTest(), "delivered lot must complete and clear");
        assertTrue(currency.releasedOperationIds.isEmpty(),
                "completed settle must not release holds: " + currency.releasedOperationIds);
        assertFalse(service.busyForTest());
    }

    @Test
    void b257SettleGateAbortsUncapturedBannedLotAndPreservesItem() {
        // Uncaptured lot judged banned: both holds are released back to the bidder
        // and the escrowed item stays preserved in the lot for the (harness-
        // undecodable) return, exactly as the restart-cancel path behaves.
        FakeCurrencyService currency = new FakeCurrencyService();
        AuctionService service = createService(currency, Runnable::run, Runnable::run);
        service.setRecoveredForTest(true);
        UUID bidder = UUID.randomUUID();
        AuctionLot lot = newLot(UUID.randomUUID(), bidder);
        lot.bidEndsAtMs = 1L;
        byte[] itemBytes = "FAKE:DIAMOND:1".getBytes(StandardCharsets.UTF_8);
        lot.itemBytes = itemBytes;
        lot.standing = hold(1, bidder, "Bidder", 500L, "net-1", "tax-1", false);
        service.setLotForTest(lot);

        service.tick();
        assertNotNull(service.lotForTest(), "return is deferred in this harness, lot preserved");
        assertEquals(AuctionLot.Phase.CANCELLED, service.lotForTest().phase);
        assertTrue(currency.releasedOperationIds.contains("net-1"),
                "net hold must be refunded: " + currency.releasedOperationIds);
        assertTrue(currency.releasedOperationIds.contains("tax-1"),
                "tax hold must be refunded: " + currency.releasedOperationIds);
        assertArrayEquals(itemBytes, service.lotForTest().itemBytes, "item must not be lost");
        assertFalse(service.busyForTest());
    }

    private AuctionService createService(
            FakeCurrencyService currency,
            java.util.concurrent.Executor mainExec,
            java.util.concurrent.Executor asyncExec) {
        Logger logger = Logger.getLogger("AuctionRecoveryAndBidTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger,
                        "fugu_coin",
                        50,
                        UUID.randomUUID(),
                        () -> Optional.of(currency),
                        () -> Optional.of(CTX));
        AuctionStore store = new AuctionStore(temp.toFile(), logger);
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        return new AuctionService(
                null,
                economy,
                store,
                pending,
                2,
                2,
                120_000L,
                120_000L,
                10_000L,
                15_000L,
                500L,
                1_000_000_000L,
                logger,
                () -> true,
                mainExec,
                asyncExec);
    }

    private static AuctionLot newLot(UUID lotId, UUID participant) {
        AuctionLot lot = new AuctionLot();
        lot.id = lotId;
        lot.sellerId = UUID.randomUUID();
        lot.sellerName = "Seller";
        lot.minMinor = 500L;
        lot.phase = AuctionLot.Phase.BIDDING;
        lot.bidEndsAtMs = System.currentTimeMillis() + 60_000L;
        lot.controlEpoch = CTX.controlEpoch();
        if (participant != null) {
            lot.participants.add(participant);
        }
        return lot;
    }

    private static AuctionLot.Hold hold(
            int seq,
            UUID playerId,
            String name,
            long amount,
            String netId,
            String taxId,
            boolean rehold) {
        AuctionLot.Hold h = new AuctionLot.Hold();
        h.seq = seq;
        h.playerId = playerId;
        h.playerName = name;
        h.amountMinor = amount;
        h.taxMinor = amount / 50L;
        h.netMinor = amount - h.taxMinor;
        h.netHoldId = netId;
        h.taxHoldId = taxId;
        h.atMs = 1_000L;
        h.rehold = rehold;
        return h;
    }

    private static class FakeCurrencyService implements CurrencyService {
        final Map<UUID, Long> balances = new HashMap<>();
        final Map<UUID, List<OpenHold>> openHolds = new HashMap<>();
        final List<UUID> listOpenCalls = new ArrayList<>();
        final List<String> listOpenThreadNames = new ArrayList<>();
        final List<String> releasedOperationIds = new ArrayList<>();
        final List<String> holdKeys = new ArrayList<>();
        final AtomicInteger opSeq = new AtomicInteger(1);
        boolean failNextRelease;
        long failHoldOverAmount = Long.MAX_VALUE;
        boolean returnReleasedOnRehold;
        UUID failingBuyer;
        java.util.concurrent.Executor releaseExecutor;

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            long bal = balances.getOrDefault(id, 0L);
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), bal));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            return PostingResult.committed(new OperationId("src-" + opSeq.getAndIncrement()), false);
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            String key = request.idempotencyKey().value();
            holdKeys.add(key);
            if (returnReleasedOnRehold && key.contains("-rehold-")) {
                return CompletableFuture.completedFuture(
                        PostingResult.released(new OperationId("dead-" + opSeq.getAndIncrement()), true));
            }
            if (request.amount().amountMinor() > failHoldOverAmount) {
                return CompletableFuture.completedFuture(
                        PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            return CompletableFuture.completedFuture(
                    PostingResult.held(new OperationId("hold-" + opSeq.getAndIncrement()), false));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            if (failNextRelease) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.INTERNAL));
            }
            releasedOperationIds.add(request.holdOperationId().value());
            PostingResult res = PostingResult.released(request.holdOperationId(), false);
            if (releaseExecutor != null) {
                return CompletableFuture.supplyAsync(() -> res, releaseExecutor);
            }
            return CompletableFuture.completedFuture(res);
        }

        @Override
        public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
            UUID buyer = UUID.fromString(buyerId.value());
            listOpenCalls.add(buyer);
            listOpenThreadNames.add(Thread.currentThread().getName());
            if (buyer.equals(failingBuyer)) {
                throw new IllegalStateException("simulated listOpen failure");
            }
            return openHolds.getOrDefault(buyer, List.of());
        }
    }
}

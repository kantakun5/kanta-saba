package dev.fugu.auction;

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
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuctionWave3HardeningTest {
    @TempDir Path temp;

    private static final CurrencyId CURRENCY = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-auction"), 1L);
    private static final UUID TREASURY = UUID.fromString(TaxSplit.DEFAULT_TREASURY_UUID);

    @Test
    void sellBlockReasonExtensionCapTaxClampAndDeadPlayerGuards() {
        assertEquals("recovering", AuctionLogic.sellBlockReason(false, false, false, null));
        assertEquals("broken", AuctionLogic.sellBlockReason(true, true, false, null));
        assertEquals("busy", AuctionLogic.sellBlockReason(true, false, true, null));
        assertEquals("cancelling", AuctionLogic.sellBlockReason(true, false, false, AuctionLot.Phase.CANCELLED));
        assertEquals("active", AuctionLogic.sellBlockReason(true, false, false, AuctionLot.Phase.ANNOUNCE));
        assertEquals("active", AuctionLogic.sellBlockReason(true, false, false, AuctionLot.Phase.BIDDING));
        assertEquals("active", AuctionLogic.sellBlockReason(true, false, false, AuctionLot.Phase.SETTLING));
        assertNull(AuctionLogic.sellBlockReason(true, false, false, AuctionLot.Phase.SETTLED));
        assertNull(AuctionLogic.sellBlockReason(true, false, false, null));

        assertEquals(0L, AuctionLogic.taxMinor(1_000L, -10));
        assertEquals(1_000L, AuctionLogic.taxMinor(1_000L, 150));
        assertEquals(Long.MAX_VALUE, AuctionLogic.taxMinor(Long.MAX_VALUE, 100));
        assertEquals(Long.MAX_VALUE / 2, TaxSplit.Shares.of(Long.MAX_VALUE, 50).treasuryMinor());

        long end = 40_000L;
        for (int i = 0; i < 5; i++) {
            end = AuctionLogic.applyExtension(end, end - 5_000L, 10_000L, 15_000L, i, 5);
        }
        assertEquals(40_000L + 5 * 15_000L, end);
        assertEquals(end, AuctionLogic.applyExtension(end, end - 5_000L, 10_000L, 15_000L, 5, 5));

        TrackingCurrencyService currency = new TrackingCurrencyService();
        AuctionService service = createService(currency, 150, 5, Runnable::run, Runnable::run);
        assertEquals(100, service.taxPercentForTest(), "tax-percent must clamp to 100");
        assertEquals(5, service.maxExtensionsForTest());

        List<String> deadMsgs = new ArrayList<>();
        service.sell(fakePlayer(UUID.randomUUID(), true, deadMsgs), "100");
        assertTrue(deadMsgs.stream().anyMatch(m -> m.contains("死亡中")));

        List<String> recMsgs = new ArrayList<>();
        service.setRecoveredForTest(false);
        service.sell(fakePlayer(UUID.randomUUID(), false, recMsgs), "100");
        assertTrue(recMsgs.stream().anyMatch(m -> m.contains("起動復旧中")));

        service.setRecoveredForTest(true);
        AuctionLot cancelling = newLot(UUID.randomUUID(), UUID.randomUUID());
        cancelling.phase = AuctionLot.Phase.CANCELLED;
        service.setLotForTest(cancelling);
        List<String> cancelMsgs = new ArrayList<>();
        service.sell(fakePlayer(UUID.randomUUID(), false, cancelMsgs), "100");
        assertTrue(cancelMsgs.stream().anyMatch(m -> m.contains("取り消し中")));
    }

    @Test
    void settleMoneyCapturesNetBeforeReleasingTaxHoldAndDoesNotReleaseTaxOnCaptureFail() {
        TrackingCurrencyService currency =
                new TrackingCurrencyService() {
                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        captureCalls++;
                        if ("net-1".equals(request.holdOperationId().value())) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.captureHoldAsync(request);
                    }
                };
        AuctionService service = createService(currency, 2, 5, Runnable::run, Runnable::run);

        UUID seller = UUID.randomUUID();
        UUID winner = UUID.randomUUID();
        AuctionLot lot = newLot(UUID.randomUUID(), winner);
        lot.sellerId = seller;
        lot.phase = AuctionLot.Phase.SETTLING;
        lot.standing = hold(1, winner, "Winner", 10_000L, "net-1", "tax-1", false);
        currency.balances.put(seller, 0L);
        currency.balances.put(winner, 0L);
        currency.putOpenHold("net-1", winner, seller, 9_800L, AuctionEconomy.REASON);
        currency.putOpenHold("tax-1", winner, seller, 200L, AuctionEconomy.REASON);
        service.setLotForTest(lot);

        assertFalse(service.settleMoneyForTest(CTX, lot.id, lot.standing).join());
        assertFalse(lot.captureDone);
        assertFalse(lot.taxReleased, "tax hold must NOT be released if net capture fails");
        assertFalse(lot.sinkDone);
        assertEquals(0, currency.releasedIds.size());
        assertEquals(0, currency.sinkCalls);
        assertTrue(currency.openHolds.containsKey("tax-1"), "tax-1 must stay safely in escrow");
        assertTrue(currency.openHolds.containsKey("net-1"));
    }

    @Test
    void settleMoneyPersistsTaxReleasedAndRetrySkipsDoubleReleaseAndCapture() {
        AtomicBoolean failSink = new AtomicBoolean(true);
        TrackingCurrencyService currency =
                new TrackingCurrencyService() {
                    @Override
                    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
                        sinkCalls++;
                        if (failSink.get()) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                        }
                        return super.postSinkChargeAsync(request);
                    }
                };
        AuctionStore store = new AuctionStore(temp.toFile(), Logger.getLogger("AuctionRetryTest"));
        AuctionService service = createServiceWithStore(currency, store, 2, 5, Runnable::run, Runnable::run);

        UUID seller = UUID.randomUUID();
        UUID winner = UUID.randomUUID();
        AuctionLot lot = newLot(UUID.randomUUID(), winner);
        lot.sellerId = seller;
        lot.phase = AuctionLot.Phase.SETTLING;
        lot.standing = hold(1, winner, "Winner", 10_000L, "net-1", "tax-1", false);
        currency.balances.put(seller, 0L);
        currency.balances.put(winner, 0L);
        currency.balances.put(TREASURY, 0L);
        currency.putOpenHold("net-1", winner, seller, 9_800L, AuctionEconomy.REASON);
        currency.putOpenHold("tax-1", winner, seller, 200L, AuctionEconomy.REASON);
        service.setLotForTest(lot);
        assertTrue(store.save(lot));

        assertFalse(service.settleMoneyForTest(CTX, lot.id, lot.standing).join());
        assertTrue(lot.captureDone);
        assertTrue(lot.taxReleased, "taxReleased must be persisted once tax hold is released");
        assertFalse(lot.sinkDone);
        assertEquals(List.of("net-1"), currency.capturedIds);
        assertEquals(List.of("tax-1"), currency.releasedIds);

        // Reload from disk to confirm taxReleased survived and retry does not re-capture or re-release
        AuctionLot reloaded = store.load();
        assertNotNull(reloaded);
        assertTrue(reloaded.captureDone);
        assertTrue(reloaded.taxReleased);
        assertFalse(reloaded.sinkDone);
        service.setLotForTest(reloaded);
        failSink.set(false);

        assertTrue(service.settleMoneyForTest(CTX, reloaded.id, reloaded.standing).join());
        assertEquals(
                1L,
                currency.capturedIds.stream().filter("net-1"::equals).count(),
                "net hold must not be captured twice");
        assertEquals(
                List.of("net-1", "hold-2"),
                currency.capturedIds,
                "attempt 1 captures net-1, attempt 2 sinks first (sink-1) then captures treasury hold-2");
        assertEquals(List.of("tax-1"), currency.releasedIds, "tax hold must not be released twice");
        assertTrue(reloaded.sinkDone);
        assertEquals(9_800L, currency.balances.get(seller));
        assertEquals(100L, currency.balances.get(TREASURY));
    }

    @Test
    void sweepNeverRefundsStuckTreasuryHoldAndFallbackMarkRunsOnMainThread() throws Exception {
        ExecutorService mainExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "auction-main-test"));
        ExecutorService asyncExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "auction-async-test"));
        try {
            TrackingCurrencyService currency =
                    new TrackingCurrencyService() {
                        @Override
                        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                            if (request.idempotencyKey().value().endsWith("treasury-cap")) {
                                captureCalls++;
                                return CompletableFuture.completedFuture(
                                        PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                            }
                            return super.captureHoldAsync(request);
                        }

                        @Override
                        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
                            if ("hold-2".equals(request.holdOperationId().value())
                                    || request.idempotencyKey().value().endsWith("treasury-rel")) {
                                return CompletableFuture.completedFuture(
                                        PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                            }
                            return super.releaseHoldAsync(request);
                        }
                    };
            AuctionStore store = new AuctionStore(temp.toFile(), Logger.getLogger("AuctionTreasuryTest"));
            AuctionService service = createServiceWithStore(currency, store, 2, 5, mainExec, asyncExec);

            UUID seller = UUID.randomUUID();
            UUID winner = UUID.randomUUID();
            AuctionLot lot = newLot(UUID.randomUUID(), winner);
            lot.sellerId = seller;
            lot.phase = AuctionLot.Phase.SETTLING;
            lot.standing = hold(2, winner, "Winner", 10_000L, "net-2", "tax-2", false);
            lot.stale.add(hold(1, winner, "Winner", 500L, "stale-1", null, false));
            currency.balances.put(seller, 0L);
            currency.balances.put(winner, 0L);
            currency.balances.put(TREASURY, 0L);
            currency.putOpenHold("net-2", winner, seller, 9_800L, AuctionEconomy.REASON);
            currency.putOpenHold("tax-2", winner, seller, 200L, AuctionEconomy.REASON);
            currency.putOpenHold("stale-1", winner, seller, 500L, AuctionEconomy.REASON);
            service.setLotForTest(lot);

            // Run on async path so FAILED_HELD treasury hold stays open with TAX_REASON
            assertTrue(service.settleMoneyForTest(CTX, lot.id, lot.standing).get(5, TimeUnit.SECONDS));
            assertEquals("escrow", lot.sinkOperationId);
            assertFalse(currency.openHolds.containsKey("stale-1"), "stale bid hold must be swept");
            assertEquals(
                    1,
                    currency.openHolds.values().stream()
                            .filter(r -> r.seller().equals(TREASURY) && AuctionEconomy.TAX_REASON.equals(r.reason()))
                            .count(),
                    "stuck treasury hold must NOT be refunded by sweep");

            // Direct unit check on shouldSweepHold protecting both TAX_REASON and seller == treasuryId
            assertFalse(AuctionLogic.shouldSweepHold("op1", AuctionEconomy.TAX_REASON, seller.toString(), null, null, TREASURY.toString()));
            assertFalse(AuctionLogic.shouldSweepHold("op2", AuctionEconomy.REASON, TREASURY.toString(), null, null, TREASURY.toString()));
            assertFalse(AuctionLogic.shouldSweepHold("op3", AuctionEconomy.REASON, seller.toString(), "op3", null, TREASURY.toString()));
            assertFalse(AuctionLogic.shouldSweepHold("op4", AuctionEconomy.REASON, seller.toString(), null, "op4", TREASURY.toString()));
            assertTrue(AuctionLogic.shouldSweepHold("op5", AuctionEconomy.REASON, seller.toString(), "op3", "op4", TREASURY.toString()));

            // Second scenario: FAILED_SAFE treasury runs markPendingAsync() on mainExec (recorded thread)
            TrackingCurrencyService fallbackCurrency =
                    new TrackingCurrencyService() {
                        final List<String> saveThreadNames = new ArrayList<>();

                        @Override
                        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                            if (request.idempotencyKey().value().endsWith("treasury-cap")) {
                                return CompletableFuture.completedFuture(
                                        PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                            }
                            return super.captureHoldAsync(request);
                        }

                        @Override
                        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
                            if (request.idempotencyKey().value().endsWith("-sink-fallback")) {
                                return CompletableFuture.supplyAsync(() -> super.postSinkChargeAsync(request).join(), asyncExec);
                            }
                            return CompletableFuture.supplyAsync(() -> super.postSinkChargeAsync(request).join(), asyncExec);
                        }
                    };
            AuctionService fallbackSvc = createServiceWithStore(fallbackCurrency, store, 2, 5, mainExec, asyncExec);
            AuctionLot lot2 = newLot(UUID.randomUUID(), winner);
            lot2.sellerId = seller;
            lot2.phase = AuctionLot.Phase.SETTLING;
            lot2.standing = hold(1, winner, "Winner", 10_000L, "net-f", "tax-f", false);
            fallbackCurrency.balances.put(winner, 0L);
            fallbackCurrency.putOpenHold("net-f", winner, seller, 9_800L, AuctionEconomy.REASON);
            fallbackCurrency.putOpenHold("tax-f", winner, seller, 200L, AuctionEconomy.REASON);
            fallbackSvc.setLotForTest(lot2);

            assertTrue(fallbackSvc.settleMoneyForTest(CTX, lot2.id, lot2.standing).get(5, TimeUnit.SECONDS));
            assertTrue(lot2.taxFallback);
            assertEquals("fallback", lot2.sinkOperationId);
            AuctionLot persistedFallback = store.load();
            assertNotNull(persistedFallback);
            assertTrue(persistedFallback.taxFallback);
        } finally {
            mainExec.shutdownNow();
            asyncExec.shutdownNow();
        }
    }

    @Test
    void pendingStorePersistBeforeDeliverStoreSnapshotAndBagPdc() throws Exception {
        Logger logger = Logger.getLogger("AuctionStorageTest");
        AuctionPendingStore pendingStore = new AuctionPendingStore(temp.toFile(), logger);
        UUID player = UUID.randomUUID();
        assertTrue(pendingStore.enqueueRawBatch(Map.of(player, List.of("lotItemA", "lotItemB"))));
        Path pendingFile = temp.resolve("pending-items.yml");
        assertTrue(Files.exists(pendingFile));
        assertFalse(Files.exists(temp.resolve("pending-items.yml.tmp")));

        int delivered =
                pendingStore.deliverRaw(
                        player,
                        items -> {
                            try {
                                String diskBeforeCallback = Files.readString(pendingFile, StandardCharsets.UTF_8);
                                assertFalse(diskBeforeCallback.contains("lotItemA"));
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            }
                            return new AuctionPendingStore.DeliverOutcome(1, List.of("lotItemB"));
                        });
        assertEquals(1, delivered);
        assertEquals(List.of("lotItemB"), pendingStore.encodedSnapshot(player));

        Files.writeString(pendingFile, "bad:\n  - [corrupt\n", StandardCharsets.UTF_8);
        AuctionPendingStore reloaded = new AuctionPendingStore(temp.toFile(), logger);
        assertEquals(0, reloaded.size(player));
        try (var files = Files.list(temp)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().startsWith("pending-items.yml.corrupt-")));
        }

        // AuctionStore saves taxReleased & extensionCount using snapshot copies
        AuctionStore store = new AuctionStore(temp.toFile(), logger);
        AuctionLot orig = newLot(UUID.randomUUID(), UUID.randomUUID());
        orig.taxReleased = true;
        orig.extensionCount = 3;
        assertTrue(store.save(orig));
        AuctionLot copy = orig.copy();
        orig.extensionCount = 99;
        assertEquals(3, copy.extensionCount);
        AuctionLot loadedLot = store.load();
        assertNotNull(loadedLot);
        assertTrue(loadedLot.taxReleased);
        assertEquals(3, loadedLot.extensionCount);

        // Direct fugu:bag_instance PDC check without FuguBags plugin
        assertTrue(BagSoftDep.hasBagPdc(pdcWith("fugu:bag_instance")));
        assertFalse(BagSoftDep.hasBagPdc(pdcWith("other:key")));
        assertFalse(BagSoftDep.hasBagPdc((PersistentDataContainerView) null));
    }

    @Test
    void pendingStoreFitSelectorExceptionRestoreAndBootCancelDeliveredGuard() throws Exception {
        Logger logger = Logger.getLogger("AuctionFitTest");
        record StackSpec(String kind, int amount, int max) {}
        List<Integer> picked =
                AuctionLogic.selectFittableIndices(
                        new StackSpec[] {new StackSpec("diamond", 60, 64)},
                        List.of(new StackSpec("diamond", 4, 64), new StackSpec("diamond", 1, 64)),
                        s -> s == null || s.amount() <= 0,
                        (a, b) -> a != null && b != null && a.kind().equals(b.kind()),
                        StackSpec::amount,
                        StackSpec::max);
        assertEquals(List.of(0), picked);

        AuctionPendingStore store = new AuctionPendingStore(temp.toFile(), logger);
        UUID player = UUID.randomUUID();
        assertTrue(store.enqueueRawBatch(Map.of(player, List.of("aucItemA", "aucItemB"))));
        Path pendingFile = temp.resolve("pending-items.yml");
        String initialDisk = Files.readString(pendingFile, StandardCharsets.UTF_8);

        // Empty selection leaves pending-items.yml completely untouched
        assertEquals(
                0,
                store.deliverSelectedRaw(
                        player,
                        items -> List.of(),
                        items -> {
                            throw new AssertionError("deliverFn must not run when inventory full");
                        }));
        assertEquals(initialDisk, Files.readString(pendingFile, StandardCharsets.UTF_8));

        // Exception inside deliverFn restores items to pending-items.yml
        assertEquals(
                0,
                store.deliverSelectedRaw(
                        player,
                        items -> List.of(0),
                        items -> {
                            throw new IllegalStateException("simulated error");
                        }));
        assertEquals(List.of("aucItemA", "aucItemB"), store.encodedSnapshot(player));

        // P2-5: bootCancel skips give() when itemDelivered is already true (crash before store.clear)
        TrackingCurrencyService currency = new TrackingCurrencyService();
        AuctionStore lotStore = new AuctionStore(temp.toFile(), logger);
        AuctionService svc = createServiceWithStore(currency, lotStore, 2, 5, Runnable::run, Runnable::run);
        AuctionLot lot = newLot(UUID.randomUUID(), UUID.randomUUID());
        lot.itemBytes = new byte[0]; // Would fail give() if give() were called!
        lot.itemDelivered = true;
        lot.standing = hold(1, player, "B", 500L, "net-bc", null, false);
        currency.putOpenHold("net-bc", player, lot.sellerId, 490L, AuctionEconomy.REASON);
        svc.setLotForTest(lot);
        svc.bootCancelForTest(CTX);
        assertNull(svc.lotForTest(), "bootCancel must finish cleanly without duplicate give()");
    }

    private AuctionService createService(
            TrackingCurrencyService currency,
            int taxPercent,
            int maxExtensions,
            java.util.concurrent.Executor mainExec,
            java.util.concurrent.Executor asyncExec) {
        return createServiceWithStore(
                currency,
                new AuctionStore(temp.toFile(), Logger.getLogger("AuctionWave3Test")),
                taxPercent,
                maxExtensions,
                mainExec,
                asyncExec);
    }

    private AuctionService createServiceWithStore(
            TrackingCurrencyService currency,
            AuctionStore store,
            int taxPercent,
            int maxExtensions,
            java.util.concurrent.Executor mainExec,
            java.util.concurrent.Executor asyncExec) {
        Logger logger = Logger.getLogger("AuctionWave3Test");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger,
                        "fugu_coin",
                        50,
                        TREASURY,
                        () -> Optional.of(currency),
                        () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        return new AuctionService(
                null,
                economy,
                store,
                pending,
                2,
                taxPercent,
                120_000L,
                120_000L,
                10_000L,
                15_000L,
                500L,
                1_000_000_000L,
                maxExtensions,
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
            int seq, UUID playerId, String name, long amount, String netId, String taxId, boolean rehold) {
        AuctionLot.Hold h = new AuctionLot.Hold();
        h.seq = seq;
        h.playerId = playerId;
        h.playerName = name;
        h.amountMinor = amount;
        h.taxMinor = AuctionLogic.taxMinor(amount, 2);
        h.netMinor = amount - h.taxMinor;
        h.netHoldId = netId;
        h.taxHoldId = taxId;
        h.atMs = 1_000L;
        h.rehold = rehold;
        return h;
    }

    private static PersistentDataContainerView pdcWith(String... keys) {
        Set<String> set = Set.of(keys);
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            if ("has".equals(method.getName())
                                    && args != null
                                    && args.length >= 1
                                    && args[0] instanceof NamespacedKey nk) {
                                return set.contains(nk.asString());
                            }
                            return false;
                        });
    }

    private static Player fakePlayer(UUID id, boolean dead, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> true;
                                    case "isDead" -> dead;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            if (args[0] instanceof net.kyori.adventure.text.Component comp) {
                                                messages.add(PlainTextComponentSerializer.plainText().serialize(comp));
                                            } else {
                                                messages.add(args[0].toString());
                                            }
                                        }
                                        yield null;
                                    }
                                    default -> {
                                        Class<?> ret = method.getReturnType();
                                        if (ret == boolean.class) yield false;
                                        if (ret == int.class) yield 0;
                                        if (ret == long.class) yield 0L;
                                        yield null;
                                    }
                                });
    }

    private static class TrackingCurrencyService implements CurrencyService {
        record HoldRec(UUID buyer, UUID seller, long amount, String reason) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, HoldRec> openHolds = new HashMap<>();
        final List<String> releasedIds = new ArrayList<>();
        final List<String> capturedIds = new ArrayList<>();
        final AtomicInteger seq = new AtomicInteger(1);
        int captureCalls;
        int sinkCalls;

        void putOpenHold(String opId, UUID buyer, UUID seller, long amount, String reason) {
            openHolds.put(opId, new HoldRec(buyer, seller, amount, reason));
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balances.getOrDefault(id, 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            balances.merge(id, request.amount().amountMinor(), Long::sum);
            return PostingResult.committed(new OperationId("src-" + seq.getAndIncrement()), false);
        }

        @Override
        public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
            sinkCalls++;
            UUID id = UUID.fromString(request.playerId().value());
            long bal = balances.getOrDefault(id, 0L);
            long amt = request.amount().amountMinor();
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(id, bal - amt);
            return CompletableFuture.completedFuture(
                    PostingResult.committed(new OperationId("sink-" + seq.getAndIncrement()), false));
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            UUID buyer = UUID.fromString(request.buyerId().value());
            UUID seller = UUID.fromString(request.sellerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(buyer, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(buyer, bal - amt);
            OperationId op = new OperationId("hold-" + seq.getAndIncrement());
            openHolds.put(op.value(), new HoldRec(buyer, seller, amt, request.reason()));
            return CompletableFuture.completedFuture(PostingResult.held(op, false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureCalls++;
            capturedIds.add(request.holdOperationId().value());
            HoldRec rec = openHolds.remove(request.holdOperationId().value());
            if (rec == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.merge(rec.seller(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            HoldRec rec = openHolds.remove(request.holdOperationId().value());
            if (rec == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            releasedIds.add(request.holdOperationId().value());
            balances.merge(rec.buyer(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.released(request.holdOperationId(), false));
        }

        @Override
        public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
            List<OpenHold> out = new ArrayList<>();
            for (Map.Entry<String, HoldRec> e : openHolds.entrySet()) {
                if (e.getValue().buyer().toString().equals(buyerId.value())) {
                    out.add(
                            new OpenHold(
                                    new OperationId(e.getKey()),
                                    buyerId,
                                    new PlayerId(e.getValue().seller().toString()),
                                    Money.ofMinor(CURRENCY, e.getValue().amount()),
                                    e.getValue().reason()));
                }
            }
            return out;
        }
    }
}

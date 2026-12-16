package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.trade.SettlementGuard;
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
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopWave3HardeningTest {
    @TempDir Path temp;

    private static final CurrencyId CURRENCY = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-wave3"), 1L);
    private static final UUID TREASURY = UUID.fromString(ShopTax.DEFAULT_TREASURY_UUID);

    @Test
    void deadPlayerAndReadOnlyStoreRejectBeforeHoldAndReleaseLocks() throws Exception {
        Logger logger = Logger.getLogger("ShopWave3DeadTest");
        ShopStore normalStore = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null, normalStore, CURRENCY, 0L, pricing, 2, 50, TREASURY, logger, Runnable::run);

        UUID buyerId = UUID.randomUUID();
        List<String> deadMsgs = new ArrayList<>();
        Player deadPlayer = fakePlayer(buyerId, true, deadMsgs);
        ShopRecord shop = shop(UUID.randomUUID(), UUID.randomUUID(), 1_000L, ShopMode.SELL, PricingMode.MANUAL);

        TrackingCurrencyService currency = new TrackingCurrencyService(Map.of(buyerId, 50_000L));
        assertFalse(svc.tryTradeWithServices(deadPlayer, shop, currency, CTX, 1_000L));
        assertEquals(0, currency.holdCalls);
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(shop.shopId()));
        assertTrue(deadMsgs.stream().anyMatch(m -> m.contains("死亡中")));

        Path corruptFile = temp.resolve("corrupt-shops.yml");
        Files.writeString(corruptFile, "shops:\n  - [bad\n", StandardCharsets.UTF_8);
        ShopStore readOnlyStore = new ShopStore(corruptFile.toFile(), logger);
        readOnlyStore.load();
        assertTrue(readOnlyStore.readOnly());

        ShopPurchaseService readOnlySvc =
                new ShopPurchaseService(
                        null, readOnlyStore, CURRENCY, 0L, pricing, 2, 50, TREASURY, logger, Runnable::run);
        List<String> roMsgs = new ArrayList<>();
        Player livePlayer = fakePlayer(buyerId, false, roMsgs);
        assertFalse(readOnlySvc.tryTradeWithServices(livePlayer, shop, currency, CTX, 1_000L));
        assertEquals(0, currency.holdCalls);
        assertFalse(readOnlySvc.isPlayerInFlight(buyerId));
        assertTrue(roMsgs.stream().anyMatch(m -> m.contains("読み取り専用")));
    }

    @Test
    void oracleDisabledQuoteZeroRejectedBeforeHold() {
        Logger logger = Logger.getLogger("ShopWave3OracleTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing oracleOffPricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null, store, CURRENCY, 0L, oracleOffPricing, 2, 50, TREASURY, logger, Runnable::run);

        ShopRecord oracleShop =
                shop(UUID.randomUUID(), UUID.randomUUID(), 500L, ShopMode.SELL, PricingMode.ORACLE);
        assertEquals(0L, oracleOffPricing.quoteFor(oracleShop).amountMinor());
        assertEquals("oracle-disabled", oracleOffPricing.quoteFor(oracleShop).source());

        UUID buyerId = UUID.randomUUID();
        List<String> msgs = new ArrayList<>();
        Player buyer = fakePlayer(buyerId, false, msgs);
        TrackingCurrencyService currency = new TrackingCurrencyService(Map.of(buyerId, 50_000L));

        assertFalse(svc.beginPricedTradeForTest(buyer, oracleShop, currency, CTX, 1_000L, true));
        assertEquals(0, currency.holdCalls);
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(oracleShop.shopId()));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("価格が不正")));
    }

    @Test
    void taxHoldFailureRollsBackNetHoldWithoutCaptureOrTaxCollection() {
        Logger logger = Logger.getLogger("ShopWave3TaxHoldTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null, store, CURRENCY, 0L, pricing, 2, 50, TREASURY, logger, Runnable::run);

        UUID buyerId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        ShopRecord shop = shop(UUID.randomUUID(), ownerId, 10_000L, ShopMode.SELL, PricingMode.MANUAL);
        List<String> msgs = new ArrayList<>();
        Player buyer = fakePlayer(buyerId, false, msgs);

        // Pre-balance check passes (10_000), net hold (9_800) succeeds, then -tax hold (200) fails.
        TrackingCurrencyService currency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        if (request.idempotencyKey().value().endsWith("-tax")) {
                            holdCalls++;
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                        }
                        return super.holdFundsAsync(request);
                    }
                };

        assertTrue(svc.beginPricedTradeForTest(buyer, shop, currency, CTX, 1_000L, true));
        assertEquals(2, currency.holdCalls, "both net and tax holds must be attempted");
        assertEquals(0, currency.captureCalls, "capture must never run if tax hold fails");
        assertEquals(0, currency.sinkCalls, "sink must never run if tax hold fails");
        assertTrue(currency.openHolds.isEmpty(), "net hold must be released cleanly");
        assertEquals(10_000L, currency.balances.get(buyerId));
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(shop.shopId()));
    }

    @Test
    void shopChangedMidHoldAbortsAndReleasesBothHolds() {
        Logger logger = Logger.getLogger("ShopWave3ChangeTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        UUID shopId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        ShopRecord initial = shop(shopId, ownerId, 10_000L, ShopMode.SELL, PricingMode.MANUAL);
        store.indexForTest(initial);

        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null, store, CURRENCY, 0L, pricing, 2, 50, TREASURY, logger, Runnable::run);

        UUID buyerId = UUID.randomUUID();
        List<String> msgs = new ArrayList<>();
        Player buyer = fakePlayer(buyerId, false, msgs);
        CompletableFuture<CurrencyService.PostingResult> pendingNetHold = new CompletableFuture<>();
        TrackingCurrencyService currency =
                new TrackingCurrencyService(Map.of(buyerId, 50_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        holdCalls++;
                        if (request.idempotencyKey().value().endsWith("-net")) {
                            balances.merge(buyerId, -request.amount().amountMinor(), Long::sum);
                            OperationId op = new OperationId("hold-net-delayed");
                            openHolds.put(op.value(), new HoldRec(buyerId, ownerId, request.amount().amountMinor()));
                            return pendingNetHold;
                        }
                        UUID buyer = UUID.fromString(request.buyerId().value());
                        UUID seller = UUID.fromString(request.sellerId().value());
                        balances.merge(buyer, -request.amount().amountMinor(), Long::sum);
                        OperationId op = new OperationId("hold-tax-1");
                        openHolds.put(op.value(), new HoldRec(buyer, seller, request.amount().amountMinor()));
                        return CompletableFuture.completedFuture(PostingResult.held(op, false));
                    }
                };

        assertTrue(svc.beginPricedTradeForTest(buyer, initial, currency, CTX, 1_000L, true));
        // Simulate owner mutating the shop price while the async hold was in flight.
        store.indexForTest(shop(shopId, ownerId, 99_900L, ShopMode.SELL, PricingMode.MANUAL));
        pendingNetHold.complete(CurrencyService.PostingResult.held(new OperationId("hold-net-delayed"), false));

        assertEquals(0, currency.captureCalls);
        assertEquals(0, currency.sinkCalls);
        assertTrue(currency.openHolds.isEmpty(), "both net and tax holds must be released");
        assertEquals(50_000L, currency.balances.get(buyerId));
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(shopId));
        assertTrue(msgs.stream().anyMatch(m -> m.contains("店の設定が変更")));
    }

    @Test
    void collectTaxFailureAndCaptureFailureRefundTaxAndReleaseLocks() {
        Logger logger = Logger.getLogger("ShopWave3SettleTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null, store, CURRENCY, 0L, pricing, 2, 50, TREASURY, logger, Runnable::run);

        UUID buyerId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        ShopRecord shop = shop(UUID.randomUUID(), ownerId, 10_000L, ShopMode.SELL, PricingMode.MANUAL);

        // Case 1: Tax burn fails after releasing tax hold -> net must NOT be captured
        TrackingCurrencyService sinkFailCurrency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
                        sinkCalls++;
                        return CompletableFuture.completedFuture(
                                PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                    }
                };
        OperationId net1 = sinkFailCurrency.holdFundsAsync(holdReq("k-net", buyerId, ownerId, 9_800L)).join().operationId().get();
        OperationId tax1 = sinkFailCurrency.holdFundsAsync(holdReq("k-tax", buyerId, TREASURY, 200L)).join().operationId().get();
        SettlementGuard guard1 = new SettlementGuard();
        guard1.reserved();
        List<String> msgs1 = new ArrayList<>();

        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, false, msgs1), shop, sinkFailCurrency, CTX, buyerId, 10_000L, 200L, true, net1, tax1, "k", guard1);
        assertEquals(SettlementGuard.Stage.COMPENSATED, guard1.stage());
        assertEquals(0, sinkFailCurrency.captureCalls, "net hold must not capture on tax failure");
        assertTrue(sinkFailCurrency.openHolds.isEmpty());
        assertEquals(10_000L, sinkFailCurrency.balances.get(buyerId));
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(shop.shopId()));

        // Case 2: Tax succeeds (100 treasury + 100 burn), then capture(netHoldId) fails -> full tax refund
        TrackingCurrencyService capFailCurrency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L, TREASURY, 0L)) {
                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        if ("hold-1".equals(request.holdOperationId().value())) {
                            captureCalls++;
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.captureHoldAsync(request);
                    }
                };
        OperationId net2 = capFailCurrency.holdFundsAsync(holdReq("m-net", buyerId, ownerId, 9_800L)).join().operationId().get();
        OperationId tax2 = capFailCurrency.holdFundsAsync(holdReq("m-tax", buyerId, TREASURY, 200L)).join().operationId().get();
        SettlementGuard guard2 = new SettlementGuard();
        guard2.reserved();
        List<String> msgs2 = new ArrayList<>();

        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, false, msgs2), shop, capFailCurrency, CTX, buyerId, 10_000L, 200L, true, net2, tax2, "m", guard2);
        assertEquals(SettlementGuard.Stage.COMPENSATED, guard2.stage());
        assertTrue(capFailCurrency.transferCalls >= 1, "treasury share must be refunded");
        assertTrue(capFailCurrency.sourceCalls >= 1, "burn share must be refunded");
        assertEquals(10_000L, capFailCurrency.balances.get(buyerId), "full balance restored after refunds");
        assertEquals(0L, capFailCurrency.balances.get(TREASURY));
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(shop.shopId()));

        // Case 3: Both tax and capture succeed -> DELIVERED and locks released
        TrackingCurrencyService okCurrency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L, ownerId, 0L, TREASURY, 0L));
        OperationId net3 = okCurrency.holdFundsAsync(holdReq("p-net", buyerId, ownerId, 9_800L)).join().operationId().get();
        OperationId tax3 = okCurrency.holdFundsAsync(holdReq("p-tax", buyerId, TREASURY, 200L)).join().operationId().get();
        SettlementGuard guard3 = new SettlementGuard();
        guard3.reserved();

        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, false, new ArrayList<>()), shop, okCurrency, CTX, buyerId, 10_000L, 200L, false, net3, tax3, "p", guard3);
        assertEquals(SettlementGuard.Stage.DELIVERED, guard3.stage());
        assertEquals(0L, okCurrency.balances.get(buyerId));
        assertEquals(9_800L, okCurrency.balances.get(ownerId));
        assertEquals(100L, okCurrency.balances.get(TREASURY));
        assertFalse(svc.isPlayerInFlight(buyerId));
        assertFalse(svc.isShopInFlight(shop.shopId()));
    }

    @Test
    void pureRulesWashTradeFilterChestHelpersChunkCoordsAndMailPayload() {
        assertEquals(0, ShopTax.clampPercent(-5));
        assertEquals(100, ShopTax.clampPercent(500));
        assertEquals(Long.MAX_VALUE, ShopTax.taxMinor(Long.MAX_VALUE, 100));
        assertEquals(0L, ShopPricing.majorToMinor(Double.NaN, 2));
        assertEquals(124L, ShopPricing.majorToMinor(1.235d, 2));
        assertEquals(ShopPriceParser.MAX_PRICE_MINOR, ShopPricing.majorToMinor(1e15d, 2));

        String json = ShopPurchaseService.buildMailPayloadJson("fugu:sign_shop_return", 1, "YWJj");
        assertTrue(json.contains("\"item_b64\":\"YWJj\""));
        assertTrue(json.contains("\"count\":1"));

        assertTrue(ShopItemRules.hasBagPdc(pdcWith("fugu:bag_instance")));
        assertFalse(ShopItemRules.hasBagPdc(pdcWith("other:tag")));
        assertFalse(ShopItemRules.hasBagPdc(null));
        assertTrue(ShopItemRules.isProhibited(true, false));
        assertTrue(ShopItemRules.isProhibited(false, true));
        assertFalse(ShopItemRules.isProhibited(false, false));
        assertNotNull(ShopItemRules.rejectReason(true, false));
        assertNotNull(ShopItemRules.rejectReason(false, true));
        assertNull(ShopItemRules.rejectReason(false, false));

        assertTrue(SignTradeLogDecision.afterCapture(true, "buy", "minecraft:diamond", 1, 99L, PricingMode.MANUAL, OptionalLong.empty()).isEmpty());
        assertTrue(SignTradeLogDecision.afterCapture(true, "buy", "minecraft:diamond", 1, 100L, PricingMode.MANUAL, OptionalLong.of(501L)).isEmpty());
        assertTrue(SignTradeLogDecision.afterCapture(true, "buy", "minecraft:diamond", 1, 100L, PricingMode.MANUAL, OptionalLong.of(500L)).isPresent());
        assertTrue(SignTradeLogDecision.afterCapture(true, "buy", "minecraft:diamond", 1, 501L, PricingMode.MANUAL, OptionalLong.of(100L)).isEmpty());
        assertTrue(SignTradeLogDecision.afterCapture(true, "buy", "minecraft:diamond", 1, 500L, PricingMode.MANUAL, OptionalLong.of(100L)).isPresent());
        assertTrue(SignTradeLogDecision.afterCapture(true, "buy", "minecraft:diamond", 1, 50L, PricingMode.ORACLE, OptionalLong.of(50L)).isPresent());
        assertTrue(SignTradeLogDecision.withinWashBand(20L, 100L));
        assertFalse(SignTradeLogDecision.withinWashBand(19L, 100L));

        assertTrue(ChestStock.isAllowedStorageMaterialName("CHEST"));
        assertTrue(ChestStock.isAllowedStorageMaterialName("TRAPPED_CHEST"));
        assertTrue(ChestStock.isAllowedStorageMaterialName("BARREL"));
        assertFalse(ChestStock.isAllowedStorageMaterialName("SHULKER_BOX"));
        assertFalse(ChestStock.isAllowedStorageMaterialName("HOPPER"));
        assertFalse(ChestStock.isAllowedStorageMaterialName(null));
        assertEquals(
                68,
                ChestStock.freeSpaceUnits(
                        64, new int[] {64, 60, 0}, new boolean[] {false, false, true}, new boolean[] {true, true, false}));
        assertEquals(
                0,
                ChestStock.freeSpaceUnits(
                        64, new int[] {64, 10}, new boolean[] {false, false}, new boolean[] {true, false}));

        assertEquals(0, ShopVisuals.chunkCoord(0));
        assertEquals(-1, ShopVisuals.chunkCoord(-1));
        assertEquals(-1, ShopVisuals.chunkCoord(-16));
        assertEquals(-2, ShopVisuals.chunkCoord(-17));
        assertEquals(12, ShopBrowser.resolveStock(false, 99, 12));
        assertEquals(0, ShopBrowser.resolveStock(false, 99, null));
        assertEquals(99, ShopBrowser.resolveStock(true, 99, 12));
    }

    @Test
    void syncRouteThrowReleasesLocksAndTreasuryHeldReleasedOnCaptureFailure() {
        Logger logger = Logger.getLogger("ShopWave3LockAndTreasuryTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null, store, CURRENCY, 0L, pricing, 2, 50, TREASURY, logger, Runnable::run);

        UUID buyerId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        ShopRecord shop = shop(UUID.randomUUID(), ownerId, 10_000L, ShopMode.SELL, PricingMode.MANUAL);

        // P1-4: Synchronous RuntimeException from sink inside ShopTax.route must release locks & netHoldId
        TrackingCurrencyService syncThrowCurrency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> postSinkChargeAsync(PostingRequest request) {
                        throw new IllegalStateException("sync route boom");
                    }
                };
        OperationId net1 =
                syncThrowCurrency.holdFundsAsync(holdReq("r-net", buyerId, ownerId, 9_800L)).join().operationId().get();
        OperationId tax1 =
                syncThrowCurrency.holdFundsAsync(holdReq("r-tax", buyerId, TREASURY, 200L)).join().operationId().get();
        SettlementGuard guard1 = new SettlementGuard();
        guard1.reserved();

        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, false, new ArrayList<>()),
                shop,
                syncThrowCurrency,
                CTX,
                buyerId,
                10_000L,
                200L,
                true,
                net1,
                tax1,
                "r",
                guard1);
        assertFalse(svc.isPlayerInFlight(buyerId), "player lock must not leak on sync route throw");
        assertFalse(svc.isShopInFlight(shop.shopId()), "shop lock must not leak on sync route throw");
        assertEquals(SettlementGuard.Stage.COMPENSATED, guard1.stage());
        assertTrue(syncThrowCurrency.openHolds.isEmpty(), "holds must be released");

        // P2-3: Stuck treasury hold (FAILED_HELD) is released when capture subsequently fails
        TrackingCurrencyService stuckTreasuryCurrency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L, TREASURY, 0L)) {
                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        if (request.idempotencyKey().value().endsWith("-treasury-cap")
                                || "hold-1".equals(request.holdOperationId().value())) {
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.captureHoldAsync(request);
                    }

                    private boolean failFirstTreasuryRel = true;

                    @Override
                    public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
                        if (failFirstTreasuryRel
                                && request.idempotencyKey().value().endsWith("-treasury-rel")) {
                            failFirstTreasuryRel = false;
                            return CompletableFuture.completedFuture(
                                    PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                        }
                        return super.releaseHoldAsync(request);
                    }
                };
        OperationId net2 =
                stuckTreasuryCurrency.holdFundsAsync(holdReq("t-net", buyerId, ownerId, 9_800L)).join().operationId().get();
        OperationId tax2 =
                stuckTreasuryCurrency.holdFundsAsync(holdReq("t-tax", buyerId, TREASURY, 200L)).join().operationId().get();
        SettlementGuard guard2 = new SettlementGuard();
        guard2.reserved();

        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, false, new ArrayList<>()),
                shop,
                stuckTreasuryCurrency,
                CTX,
                buyerId,
                10_000L,
                200L,
                true,
                net2,
                tax2,
                "t",
                guard2);
        assertEquals(SettlementGuard.Stage.COMPENSATED, guard2.stage());
        assertTrue(
                stuckTreasuryCurrency.openHolds.isEmpty(),
                "stuck treasury FAILED_HELD hold must also be released when capture fails");
        assertEquals(10_000L, stuckTreasuryCurrency.balances.get(buyerId));

        // P2-4: Release failure retry uses uniform s6f-rel-tax- idempotency key
        List<String> relKeys = new ArrayList<>();
        TrackingCurrencyService uniformKeyCurrency =
                new TrackingCurrencyService(Map.of(buyerId, 10_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
                        relKeys.add(request.idempotencyKey().value());
                        return CompletableFuture.completedFuture(
                                PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
                    }
                };
        OperationId net3 = new OperationId("hold-u-net");
        OperationId tax3 = new OperationId("hold-u-tax");
        SettlementGuard guard3 = new SettlementGuard();
        guard3.reserved();
        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, false, new ArrayList<>()),
                shop,
                uniformKeyCurrency,
                CTX,
                buyerId,
                10_000L,
                200L,
                true,
                net3,
                tax3,
                "u",
                guard3);
        assertEquals(
                List.of("s6f-rel-tax-hold-u-tax", "s6f-rel-hold-u-net", "s6f-rel-tax-hold-u-tax"),
                relKeys);
    }

    @Test
    void shopPendingStoreFitSelectorAndExceptionRestore() throws Exception {
        Logger logger = Logger.getLogger("ShopPendingStoreTest");
        record StackSpec(String kind, int amount, int max) {}
        List<Integer> picked =
                ShopPendingStore.selectFittableIndices(
                        new StackSpec[] {new StackSpec("apple", 60, 64), null},
                        List.of(
                                new StackSpec("apple", 10, 64),
                                new StackSpec("sword", 1, 1)),
                        s -> s == null || s.amount() <= 0,
                        (a, b) -> a != null && b != null && a.kind().equals(b.kind()),
                        StackSpec::amount,
                        StackSpec::max);
        assertEquals(List.of(0), picked);

        ShopPendingStore pendingStore = new ShopPendingStore(temp.toFile(), logger);
        UUID player = UUID.randomUUID();
        assertTrue(pendingStore.enqueueRawBatch(Map.of(player, List.of("shopA", "shopB"))));
        Path pendingFile = temp.resolve("pending-items.yml");
        String initialDisk = Files.readString(pendingFile, StandardCharsets.UTF_8);

        assertEquals(
                0,
                pendingStore.deliverSelectedRaw(
                        player,
                        items -> List.of(),
                        items -> {
                            throw new AssertionError("must not invoke deliverFn when nothing fits");
                        }));
        assertEquals(initialDisk, Files.readString(pendingFile, StandardCharsets.UTF_8));

        assertEquals(
                0,
                pendingStore.deliverSelectedRaw(
                        player,
                        items -> List.of(0),
                        items -> {
                            throw new IllegalStateException("boom");
                        }));
        assertEquals(List.of("shopA", "shopB"), pendingStore.encodedSnapshot(player));
    }

    @Test
    void asyncMailRunsOffMainThreadAndFallsBackToPendingStoreOnFailure() throws Exception {
        Logger logger = Logger.getLogger("ShopAsyncMailTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPendingStore pendingStore = new ShopPendingStore(temp.toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ExecutorService mainExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "signshop-main-test"));
        ExecutorService asyncExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "signshop-async-test"));
        try {
            List<String> execThreads = new ArrayList<>();
            OperationService ops =
                    new OperationService() {
                        @Override
                        public OperationResult executeReward(RewardOperationRequest request) {
                            execThreads.add(Thread.currentThread().getName());
                            return OperationResult.error(FuguErrorCode.STALE_CONTROL_EPOCH);
                        }

                        @Override
                        public OperationResult getStatus(OperationId operationId) {
                            return OperationResult.error(FuguErrorCode.NOT_FOUND);
                        }
                    };
            ShopPurchaseService svc =
                    new ShopPurchaseService(
                            null,
                            store,
                            CURRENCY,
                            0L,
                            pricing,
                            2,
                            50,
                            TREASURY,
                            logger,
                            mainExec,
                            pendingStore,
                            asyncExec,
                            () -> Optional.of(ops));

            UUID recipient = UUID.randomUUID();
            svc.dispatchMailPayloadAsyncForTest(
                            ops,
                            recipient,
                            CTX,
                            new byte[] {1, 2, 3},
                            "dGVzdA==",
                            ShopPurchaseService.buildMailPayloadJson("fugu:sign_shop_return", 1, "dGVzdA=="),
                            "mail-async-1",
                            false)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(List.of("signshop-async-test"), execThreads);
            assertEquals(List.of("dGVzdA=="), pendingStore.encodedSnapshot(recipient));

            Executor rejectingMain = task -> {
                throw new IllegalStateException("plugin shutting down");
            };
            ShopPurchaseService unavailableMainSvc =
                    new ShopPurchaseService(
                            null,
                            store,
                            CURRENCY,
                            0L,
                            pricing,
                            2,
                            50,
                            TREASURY,
                            logger,
                            rejectingMain,
                            pendingStore,
                            asyncExec,
                            () -> Optional.of(ops));
            UUID offlineRecipient = UUID.randomUUID();
            unavailableMainSvc
                    .dispatchMailPayloadAsyncForTest(
                            ops,
                            offlineRecipient,
                            CTX,
                            new byte[] {4, 5, 6},
                            "dGVzdDI=",
                            ShopPurchaseService.buildMailPayloadJson(
                                    "fugu:sign_shop_return", 1, "dGVzdDI="),
                            "mail-async-2",
                            true)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(List.of("dGVzdDI="), pendingStore.encodedSnapshot(offlineRecipient));
        } finally {
            mainExec.shutdownNow();
            asyncExec.shutdownNow();
        }
    }

    private static CurrencyService.HoldRequest holdReq(
            String key, UUID buyer, UUID seller, long minor) {
        return new CurrencyService.HoldRequest(
                new dev.fugu.contracts.ids.IdempotencyKey(key),
                new dev.fugu.contracts.ids.PlayerId(buyer.toString()),
                new dev.fugu.contracts.ids.PlayerId(seller.toString()),
                Money.ofMinor(CURRENCY, minor),
                CTX,
                "test",
                java.util.Optional.empty());
    }

    private static ShopRecord shop(
            UUID shopId, UUID ownerId, long unitPriceMinor, ShopMode mode, PricingMode pricingMode) {
        return new ShopRecord(
                shopId,
                ownerId,
                "Owner",
                "world",
                10,
                64,
                10,
                10,
                64,
                9,
                null,
                unitPriceMinor,
                mode,
                pricingMode,
                null,
                null,
                false);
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
                            if ("getKeys".equals(method.getName())) {
                                java.util.Set<NamespacedKey> parsedKeys = new java.util.HashSet<>();
                                for (String raw : set) {
                                    NamespacedKey parsed = NamespacedKey.fromString(raw);
                                    if (parsed != null) {
                                        parsedKeys.add(parsed);
                                    }
                                }
                                return parsedKeys;
                            }
                            if ("isEmpty".equals(method.getName())) {
                                return set.isEmpty();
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
                                            messages.add(args[0].toString());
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
        record HoldRec(UUID buyer, UUID seller, long amount) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, HoldRec> openHolds = new HashMap<>();
        final AtomicInteger seq = new AtomicInteger(1);
        int holdCalls;
        int captureCalls;
        int sinkCalls;
        int transferCalls;
        int sourceCalls;

        TrackingCurrencyService(Map<UUID, Long> initial) {
            balances.putAll(initial);
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balances.getOrDefault(id, 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            sourceCalls++;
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
        public CompletableFuture<PostingResult> transferAsync(TransferRequest request) {
            transferCalls++;
            UUID from = UUID.fromString(request.fromPlayerId().value());
            UUID to = UUID.fromString(request.toPlayerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(from, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(from, bal - amt);
            balances.merge(to, amt, Long::sum);
            return CompletableFuture.completedFuture(
                    PostingResult.committed(new OperationId("xfer-" + seq.getAndIncrement()), false));
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            holdCalls++;
            UUID buyer = UUID.fromString(request.buyerId().value());
            UUID seller = UUID.fromString(request.sellerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(buyer, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(buyer, bal - amt);
            OperationId op = new OperationId("hold-" + seq.getAndIncrement());
            openHolds.put(op.value(), new HoldRec(buyer, seller, amt));
            return CompletableFuture.completedFuture(PostingResult.held(op, false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureCalls++;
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
            balances.merge(rec.buyer(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.released(request.holdOperationId(), false));
        }
    }
}

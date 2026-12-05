package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.money.Money;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopPurchaseSafetyTest {
    @TempDir Path temp;

    private static final CurrencyId CURRENCY = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("test-dep"), 1L);

    @Test
    void concurrentSecondBuyerBlockedByShopLockAndReleasedOnHoldException() {
        Logger logger = Logger.getLogger("ShopPurchaseSafetyTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService service =
                new ShopPurchaseService(
                        null,
                        store,
                        CURRENCY,
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.randomUUID(),
                        logger,
                        Runnable::run);

        UUID ownerId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        ShopRecord shop = manualShop(shopId, ownerId, 500L, ShopMode.SELL);

        UUID buyer1Id = UUID.randomUUID();
        UUID buyer2Id = UUID.randomUUID();
        List<String> msg1 = new ArrayList<>();
        List<String> msg2 = new ArrayList<>();
        Player buyer1 = fakePlayer(buyer1Id, msg1);
        Player buyer2 = fakePlayer(buyer2Id, msg2);

        CompletableFuture<CurrencyService.PostingResult> pendingHold = new CompletableFuture<>();
        AtomicInteger holdCalls = new AtomicInteger();
        CurrencyService currency =
                new FakeCurrencyService(Map.of(buyer1Id, 10_000L, buyer2Id, 10_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        holdCalls.incrementAndGet();
                        return pendingHold;
                    }
                };

        assertTrue(service.beginPricedTradeForTest(buyer1, shop, currency, CTX, 1_000L, true));
        assertTrue(service.isPlayerInFlight(buyer1Id));
        assertTrue(service.isShopInFlight(shopId));

        // Second buyer on the same shop is blocked while first transaction is in flight
        assertFalse(service.tryTradeWithServices(buyer2, shop, currency, CTX, 2_000L));
        assertFalse(service.isPlayerInFlight(buyer2Id));
        assertTrue(msg2.stream().anyMatch(m -> m.contains("現在取引処理中")));
        assertEquals(1, holdCalls.get());

        // Exception on async completion must release both player and shop locks via finally
        pendingHold.completeExceptionally(new RuntimeException("simulated hold failure"));
        assertFalse(service.isPlayerInFlight(buyer1Id));
        assertFalse(service.isShopInFlight(shopId));
        assertTrue(msg1.stream().anyMatch(m -> m.contains("決済エラー")));
    }

    @Test
    void releasedHoldReplayRejectedAndLocksReleased() {
        Logger logger = Logger.getLogger("ShopPurchaseSafetyTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService service =
                new ShopPurchaseService(
                        null,
                        store,
                        CURRENCY,
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.randomUUID(),
                        logger,
                        Runnable::run);

        UUID ownerId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        ShopRecord shop = manualShop(shopId, ownerId, 500L, ShopMode.SELL);
        List<String> messages = new ArrayList<>();
        Player buyer = fakePlayer(buyerId, messages);

        AtomicInteger captureCalls = new AtomicInteger();
        CurrencyService currency =
                new FakeCurrencyService(Map.of(buyerId, 10_000L)) {
                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        return CompletableFuture.completedFuture(
                                PostingResult.released(new OperationId("op-released-replay"), true));
                    }

                    @Override
                    public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
                        captureCalls.incrementAndGet();
                        return super.captureHoldAsync(request);
                    }
                };

        service.beginPricedTradeForTest(buyer, shop, currency, CTX, 1_000L, true);
        assertEquals(0, captureCalls.get());
        assertFalse(service.isPlayerInFlight(buyerId));
        assertFalse(service.isShopInFlight(shopId));
    }

    @Test
    void excessivePriceRejectedBeforeHoldAndLocksReleased() {
        Logger logger = Logger.getLogger("ShopPurchaseSafetyTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService service =
                new ShopPurchaseService(
                        null,
                        store,
                        CURRENCY,
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.randomUUID(),
                        logger,
                        Runnable::run);

        UUID ownerId = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        ShopRecord shop = manualShop(shopId, ownerId, ShopPriceParser.MAX_PRICE_MINOR + 1L, ShopMode.SELL);
        List<String> messages = new ArrayList<>();
        Player buyer = fakePlayer(buyerId, messages);

        AtomicInteger holdCalls = new AtomicInteger();
        CurrencyService currency =
                new FakeCurrencyService(Map.of(buyerId, Long.MAX_VALUE)) {
                    @Override
                    public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
                        holdCalls.incrementAndGet();
                        return super.holdFundsAsync(request);
                    }
                };

        assertFalse(service.beginPricedTradeForTest(buyer, shop, currency, CTX, 1_000L, true));
        assertEquals(0, holdCalls.get());
        assertFalse(service.isPlayerInFlight(buyerId));
        assertFalse(service.isShopInFlight(shopId));
        assertTrue(messages.stream().anyMatch(m -> m.contains("価格が不正")));
    }

    @Test
    void buyChestFullAfterCaptureWithholdsItemWithoutGroundDrop() {
        Logger logger = Logger.getLogger("ShopPurchaseSafetyTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService service =
                new ShopPurchaseService(
                        null,
                        store,
                        CURRENCY,
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.randomUUID(),
                        logger,
                        Runnable::run);

        UUID ownerId = UUID.randomUUID();
        UUID sellerId = UUID.randomUUID();
        ShopRecord shop = manualShop(UUID.randomUUID(), ownerId, 500L, ShopMode.BUY);
        Player seller = fakePlayer(sellerId, new ArrayList<>());

        boolean delivered =
                service.deliverReserved(seller, shop, new ShopPurchaseService.Reserved(null, false));
        assertFalse(delivered);
    }

    private static ShopRecord manualShop(UUID shopId, UUID ownerId, long priceMinor, ShopMode mode) {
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
                priceMinor,
                mode,
                PricingMode.MANUAL,
                null,
                null,
                false);
    }

    private static Player fakePlayer(UUID id, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> true;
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

    private static class FakeCurrencyService implements CurrencyService {
        private final Map<UUID, Long> balances;

        FakeCurrencyService(Map<UUID, Long> balances) {
            this.balances = new HashMap<>(balances);
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            UUID id = UUID.fromString(request.playerId().value());
            return BalanceResult.ok(Money.ofMinor(request.currencyId(), balances.getOrDefault(id, 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            return PostingResult.committed(new OperationId("src-1"), false);
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            return CompletableFuture.completedFuture(PostingResult.held(new OperationId("hold-1"), false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
        }
    }
}

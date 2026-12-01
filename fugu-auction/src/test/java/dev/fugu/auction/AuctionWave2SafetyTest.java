package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W2-C / P-004 / P-005 fugu-auction fixes (BUG-014, BUG-017). */
final class AuctionWave2SafetyTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final UUID TREASURY_ID = UUID.fromString(TaxSplit.DEFAULT_TREASURY_UUID);

    private static final Function<ItemStack, String> STUB_ENCODER =
            s -> ((StubStack) s).label() + ":" + s.getAmount();
    private static final Function<String, ItemStack> STUB_DECODER =
            raw -> {
                String[] p = raw.split(":");
                return new StubStack(p[0], Integer.parseInt(p[1]));
            };

    private static final class StubStack extends ItemStack {
        private final String label;
        private int amount;

        StubStack(String label, int amount) {
            this.label = label;
            this.amount = amount;
        }

        String label() {
            return label;
        }

        @Override
        public Material getType() {
            return null;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean hasItemMeta() {
            return true;
        }

        @Override
        public ItemMeta getItemMeta() {
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            new Class<?>[] {ItemMeta.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "hasDisplayName" -> true;
                                        case "displayName" -> Component.text(label);
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        @Override
        public ItemStack clone() {
            return new StubStack(label, amount);
        }
    }

    private static final class FakePlayerHarness {
        final UUID id;
        final Map<NamespacedKey, Object> diskPdc = new LinkedHashMap<>();
        final Map<String, Integer> diskInventory = new LinkedHashMap<>();
        Map<NamespacedKey, Object> livePdc = new LinkedHashMap<>();
        Map<String, Integer> liveInventory = new LinkedHashMap<>();
        final AtomicInteger addItemCalls = new AtomicInteger();
        int capacityPerMaterial = Integer.MAX_VALUE;
        boolean throwOnSaveData;

        FakePlayerHarness(UUID id) {
            this.id = id;
        }

        void simulateCrashRestart() {
            this.livePdc = new LinkedHashMap<>(diskPdc);
            this.liveInventory = new LinkedHashMap<>(diskInventory);
        }

        int totalInDiskInventory(String label) {
            return diskInventory.getOrDefault(label, 0);
        }

        Player player() {
            PersistentDataContainer pdc =
                    (PersistentDataContainer)
                            Proxy.newProxyInstance(
                                    PersistentDataContainer.class.getClassLoader(),
                                    new Class<?>[] {PersistentDataContainer.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "get" -> livePdc.get((NamespacedKey) args[0]);
                                                case "set" -> {
                                                    livePdc.put((NamespacedKey) args[0], args[2]);
                                                    yield null;
                                                }
                                                case "has" -> livePdc.containsKey((NamespacedKey) args[0]);
                                                case "remove" -> {
                                                    livePdc.remove((NamespacedKey) args[0]);
                                                    yield null;
                                                }
                                                case "getKeys" -> livePdc.keySet();
                                                case "isEmpty" -> livePdc.isEmpty();
                                                default -> defaultValue(method.getReturnType());
                                            });
            PlayerInventory inv =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    PlayerInventory.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (proxy, method, args) -> {
                                        if (!"addItem".equals(method.getName())) {
                                            return defaultValue(method.getReturnType());
                                        }
                                        addItemCalls.incrementAndGet();
                                        HashMap<Integer, ItemStack> leftover = new HashMap<>();
                                        ItemStack[] stacks = (ItemStack[]) args[0];
                                        for (int i = 0; i < stacks.length; i++) {
                                            StubStack st = (StubStack) stacks[i];
                                            int current = liveInventory.getOrDefault(st.label(), 0);
                                            int room = Math.max(0, capacityPerMaterial - current);
                                            int add = Math.min(room, st.getAmount());
                                            if (add > 0) {
                                                liveInventory.put(st.label(), current + add);
                                            }
                                            int rem = st.getAmount() - add;
                                            if (rem > 0) {
                                                leftover.put(i, new StubStack(st.label(), rem));
                                            }
                                        }
                                        return leftover;
                                    });
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(),
                            new Class<?>[] {Player.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> id;
                                        case "isOnline" -> true;
                                        case "getInventory" -> inv;
                                        case "getPersistentDataContainer" -> pdc;
                                        case "saveData" -> {
                                            if (throwOnSaveData) {
                                                throw new IllegalStateException("simulated saveData crash");
                                            }
                                            diskPdc.clear();
                                            diskPdc.putAll(livePdc);
                                            diskInventory.clear();
                                            diskInventory.putAll(liveInventory);
                                            yield null;
                                        }
                                        default -> defaultValue(method.getReturnType());
                                    });
        }
    }

    private static final class InMemoryCurrency implements CurrencyService {
        private record HoldEntry(
                String opId,
                PlayerId buyer,
                PlayerId seller,
                long amount,
                String reason,
                String status,
                String settleKey) {}

        final Map<String, Long> balances = new HashMap<>();
        final Map<String, HoldEntry> holds = new LinkedHashMap<>();
        final Map<String, PostingResult> idemCache = new HashMap<>();
        long sinkTotal;
        boolean failNextHold;
        int seq;

        void setBalance(UUID id, long minor) {
            balances.put(id.toString(), minor);
        }

        long balance(UUID id) {
            return balances.getOrDefault(id.toString(), 0L);
        }

        int openHoldCount() {
            int n = 0;
            for (HoldEntry h : holds.values()) {
                if ("HELD".equals(h.status())) {
                    n++;
                }
            }
            return n;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(Money.ofMinor(COIN, balances.getOrDefault(request.playerId().value(), 0L)));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            String key = "sink:" + request.idempotencyKey().value();
            if (idemCache.containsKey(key)) {
                return idemCache.get(key);
            }
            String pid = request.playerId().value();
            long bal = balances.getOrDefault(pid, 0L);
            long amt = request.amount().amountMinor();
            if (bal < amt) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balances.put(pid, bal - amt);
            sinkTotal += amt;
            PostingResult ok = PostingResult.committed(new OperationId("op-sink-" + (++seq)), false);
            idemCache.put(key, ok);
            return ok;
        }

        @Override
        public PostingResult holdFunds(HoldRequest request) {
            String key = "hold:" + request.idempotencyKey().value();
            if (idemCache.containsKey(key)) {
                return idemCache.get(key);
            }
            if (failNextHold) {
                failNextHold = false;
                return PostingResult.error(FuguErrorCode.INTERNAL);
            }
            String buyer = request.buyerId().value();
            long bal = balances.getOrDefault(buyer, 0L);
            long amt = request.amount().amountMinor();
            if (bal < amt) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balances.put(buyer, bal - amt);
            String opId = "op-hold-" + (++seq);
            holds.put(
                    opId,
                    new HoldEntry(opId, request.buyerId(), request.sellerId(), amt, request.reason(), "HELD", null));
            PostingResult ok = PostingResult.held(new OperationId(opId), false);
            idemCache.put(key, ok);
            return ok;
        }

        @Override
        public PostingResult captureHold(CaptureRequest request) {
            String opId = request.holdOperationId().value();
            HoldEntry h = holds.get(opId);
            if (h == null) {
                return PostingResult.error(FuguErrorCode.NOT_FOUND);
            }
            if ("CAPTURED".equals(h.status())) {
                return request.idempotencyKey().value().equals(h.settleKey())
                        ? PostingResult.committed(request.holdOperationId(), true)
                        : PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
            }
            if (!"HELD".equals(h.status())) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            String seller = h.seller().value();
            balances.put(seller, balances.getOrDefault(seller, 0L) + h.amount());
            holds.put(
                    opId,
                    new HoldEntry(opId, h.buyer(), h.seller(), h.amount(), h.reason(), "CAPTURED", request.idempotencyKey().value()));
            return PostingResult.committed(request.holdOperationId(), false);
        }

        @Override
        public PostingResult releaseHold(ReleaseRequest request) {
            String opId = request.holdOperationId().value();
            HoldEntry h = holds.get(opId);
            if (h == null) {
                return PostingResult.error(FuguErrorCode.NOT_FOUND);
            }
            if ("RELEASED".equals(h.status())) {
                return request.idempotencyKey().value().equals(h.settleKey())
                        ? PostingResult.released(request.holdOperationId(), true)
                        : PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT);
            }
            if (!"HELD".equals(h.status())) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            String buyer = h.buyer().value();
            balances.put(buyer, balances.getOrDefault(buyer, 0L) + h.amount());
            holds.put(
                    opId,
                    new HoldEntry(opId, h.buyer(), h.seller(), h.amount(), h.reason(), "RELEASED", request.idempotencyKey().value()));
            return PostingResult.released(request.holdOperationId(), false);
        }

        @Override
        public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
            List<OpenHold> out = new ArrayList<>();
            for (HoldEntry h : holds.values()) {
                if ("HELD".equals(h.status()) && h.buyer().equals(buyerId)) {
                    out.add(
                            new OpenHold(
                                    new OperationId(h.opId()),
                                    h.buyer(),
                                    h.seller(),
                                    Money.ofMinor(COIN, h.amount()),
                                    h.reason()));
                }
            }
            return out;
        }
    }

    @Test
    void bug014AuctionPendingStoreEnqueueOncePreventsCrashReplayDuplication(@TempDir Path dir) {
        Logger logger = Logger.getLogger("auction-test");
        AuctionPendingStore store =
                new AuctionPendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        UUID winner = UUID.randomUUID();
        String token = "win-" + UUID.randomUUID();
        ItemStack prize = new StubStack("NETHERITE_SWORD", 1);

        assertTrue(store.enqueueOnce(token, winner, prize));
        assertEquals(1, store.size(winner));

        AuctionPendingStore reloaded =
                new AuctionPendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        assertTrue(reloaded.enqueueOnce(token, winner, prize));
        assertEquals(1, reloaded.size(winner), "Repeated delivery token must not duplicate prize");

        FakePlayerHarness harness = new FakePlayerHarness(winner);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(0, reloaded.size(winner));
        assertEquals(1, harness.totalInDiskInventory("NETHERITE_SWORD"));
    }

    @Test
    void bug014CrashBeforeSaveDataAndAfterSaveDataBeforeYamlSave(@TempDir Path dir) {
        Logger logger = Logger.getLogger("auction-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        AuctionPendingStore store =
                new AuctionPendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID winner = UUID.randomUUID();
        assertTrue(store.enqueueOnce("win-1", winner, new StubStack("DIAMOND_BLOCK", 4)));

        FakePlayerHarness harness = new FakePlayerHarness(winner);
        // (a) Crash before saveData -> YAML intact and re-deliverable
        harness.throwOnSaveData = true;
        assertEquals(0, store.deliver(harness.player()));
        assertEquals(1, store.size(winner));
        assertEquals(0, harness.totalInDiskInventory("DIAMOND_BLOCK"));

        harness.simulateCrashRestart();
        harness.throwOnSaveData = false;

        // (b) Crash after saveData and before YAML save -> PDC prevents duplicate on restart
        allowYamlSave.set(false);
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(4, harness.totalInDiskInventory("DIAMOND_BLOCK"));
        assertEquals(1, store.size(winner));

        harness.simulateCrashRestart();
        allowYamlSave.set(true);
        AuctionPendingStore reloaded =
                new AuctionPendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        int callsBefore = harness.addItemCalls.get();
        assertEquals(0, reloaded.deliver(harness.player()));
        assertEquals(callsBefore, harness.addItemCalls.get(), "Must skip addItem via PDC token");
        assertEquals(4, harness.totalInDiskInventory("DIAMOND_BLOCK"));
        assertEquals(0, reloaded.size(winner));
    }

    @Test
    void bug014PartialFitAndEnqueueFailure(@TempDir Path dir) {
        Logger logger = Logger.getLogger("auction-test");
        AtomicBoolean allowYamlSave = new AtomicBoolean(true);
        AuctionPendingStore store =
                new AuctionPendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        UUID winner = UUID.randomUUID();
        assertTrue(store.enqueueOnce("win-p", winner, new StubStack("EMERALD", 10)));

        FakePlayerHarness harness = new FakePlayerHarness(winner);
        harness.capacityPerMaterial = 6;
        assertEquals(1, store.deliver(harness.player()));
        assertEquals(6, harness.totalInDiskInventory("EMERALD"));
        assertEquals(1, store.size(winner));

        harness.capacityPerMaterial = 20;
        AuctionPendingStore reloaded =
                new AuctionPendingStore(
                        dir.toFile(), logger, STUB_ENCODER, STUB_DECODER, allowYamlSave::get);
        assertEquals(1, reloaded.deliver(harness.player()));
        assertEquals(10, harness.totalInDiskInventory("EMERALD"));
        assertEquals(0, reloaded.size(winner));

        // Enqueue save failure and encode failure must return false
        allowYamlSave.set(false);
        assertFalse(reloaded.enqueueOnce("win-fail", winner, new StubStack("STONE", 1)));
        assertFalse(reloaded.enqueue(winner, new StubStack("STONE", 1)));
        assertEquals(0, reloaded.size(winner));

        AuctionPendingStore badEnc =
                new AuctionPendingStore(
                        dir.toFile(),
                        logger,
                        s -> {
                            throw new IllegalStateException("encode boom");
                        },
                        STUB_DECODER,
                        () -> true);
        assertFalse(badEnc.enqueueOnce("win-enc", winner, new StubStack("STONE", 1)));
        assertFalse(badEnc.enqueue(winner, new StubStack("STONE", 1)));
    }

    @Test
    void bug017SameHighestBidderRaiseFailurePreservesStandingHoldAndNeverNullsLot(@TempDir Path dir) {
        Logger logger = Logger.getLogger("auction-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID seller = UUID.randomUUID();
        UUID bidder = UUID.randomUUID();
        currency.setBalance(bidder, 1_200L);

        AuctionEconomy economy =
                new AuctionEconomy(
                        logger,
                        COIN,
                        50,
                        TREASURY_ID,
                        () -> Optional.of(currency),
                        () -> Optional.of(ctx));
        AuctionStore store = new AuctionStore(dir.toFile(), logger);
        AuctionPendingStore pending =
                new AuctionPendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        AuctionService service =
                new AuctionService(
                        null,
                        logger,
                        Runnable::run,
                        c -> {},
                        id -> null,
                        raw -> STUB_DECODER.apply(new String(raw, StandardCharsets.UTF_8)),
                        economy,
                        store,
                        pending,
                        2,
                        2,
                        60_000L,
                        60_000L,
                        10_000L,
                        15_000L,
                        500L,
                        1_000_000L);

        AuctionLot lot = new AuctionLot();
        lot.id = UUID.randomUUID();
        lot.sellerId = seller;
        lot.sellerName = "Seller";
        lot.itemBytes = "DIAMOND:1".getBytes(StandardCharsets.UTF_8);
        lot.minMinor = 500L;
        lot.phase = AuctionLot.Phase.BIDDING;
        lot.bidEndsAtMs = System.currentTimeMillis() + 60_000L;
        lot.controlEpoch = 1L;
        lot.participants.add(bidder);
        store.save(lot);
        service.setLotForTest(lot);

        // Initial bid 1000 succeeds: bidder balance 1200 -> 200.
        assertTrue(service.placeAttemptForTest(bidder, "Bidder", 1_000L, System.currentTimeMillis()).join());
        assertNotNull(service.lotForTest().standing);
        assertEquals(1_000L, service.lotForTest().standing.amountMinor);
        assertEquals(200L, currency.balance(bidder));

        // Same bidder tries to raise to 1500 (only 200 remaining, needs +500): delta hold fails.
        assertFalse(service.placeAttemptForTest(bidder, "Bidder", 1_500L, System.currentTimeMillis()).join());
        assertNotNull(service.lotForTest().standing, "Standing hold must NOT become null on raise failure");
        assertEquals(1_000L, service.lotForTest().standing.amountMinor);
        assertEquals(200L, currency.balance(bidder));

        // Same bidder tries to raise to 1100 while Core fails: standing hold STILL intact!
        currency.failNextHold = true;
        assertFalse(service.placeAttemptForTest(bidder, "Bidder", 1_100L, System.currentTimeMillis()).join());
        assertNotNull(service.lotForTest().standing);
        assertEquals(1_000L, service.lotForTest().standing.amountMinor);
        assertEquals(200L, currency.balance(bidder));

        // Verify persisted lot.yml still has valid standing hold.
        AuctionLot diskLot = new AuctionStore(dir.toFile(), logger).load();
        assertNotNull(diskLot);
        assertNotNull(diskLot.standing);
        assertEquals(1_000L, diskLot.standing.amountMinor);
    }

    @Test
    void bug017SameHighestBidderDeltaHoldCommitFailureAndSettleMultiHold(@TempDir Path dir) {
        Logger logger = Logger.getLogger("auction-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID seller = UUID.randomUUID();
        UUID bidder = UUID.randomUUID();
        currency.setBalance(bidder, 3_000L);

        FakePlayerHarness winnerHarness = new FakePlayerHarness(bidder);
        Player winnerPlayer = winnerHarness.player();

        AuctionEconomy economy =
                new AuctionEconomy(
                        logger,
                        COIN,
                        50,
                        TREASURY_ID,
                        () -> Optional.of(currency),
                        () -> Optional.of(ctx));
        AuctionStore store = new AuctionStore(dir.toFile(), logger);
        AuctionPendingStore pending =
                new AuctionPendingStore(dir.toFile(), logger, STUB_ENCODER, STUB_DECODER);
        AuctionService service =
                new AuctionService(
                        null,
                        logger,
                        Runnable::run,
                        c -> {},
                        id -> bidder.equals(id) ? winnerPlayer : null,
                        raw -> STUB_DECODER.apply(new String(raw, StandardCharsets.UTF_8)),
                        economy,
                        store,
                        pending,
                        2,
                        2,
                        60_000L,
                        60_000L,
                        10_000L,
                        15_000L,
                        500L,
                        1_000_000L);

        AuctionLot lot = new AuctionLot();
        lot.id = UUID.randomUUID();
        lot.sellerId = seller;
        lot.sellerName = "Seller";
        lot.itemBytes = "NETHERITE_INGOT:1".getBytes(StandardCharsets.UTF_8);
        lot.minMinor = 500L;
        lot.phase = AuctionLot.Phase.BIDDING;
        long endsAt = System.currentTimeMillis() + 60_000L;
        lot.bidEndsAtMs = endsAt;
        lot.controlEpoch = 1L;
        lot.participants.add(bidder);
        store.save(lot);
        service.setLotForTest(lot);

        // Initial bid 1000, then same-bidder raise to 1500, then raise to 2000.
        assertTrue(service.placeAttemptForTest(bidder, "Bidder", 1_000L, endsAt - 30_000L).join());
        assertTrue(service.placeAttemptForTest(bidder, "Bidder", 1_500L, endsAt - 20_000L).join());
        assertTrue(service.placeAttemptForTest(bidder, "Bidder", 2_000L, endsAt - 15_000L).join());
        assertEquals(2_000L, service.lotForTest().standing.amountMinor);
        assertEquals(1_000L, currency.balance(bidder));

        // Late raise attempt with nowMs >= bidEndsAtMs fails commit: delta is released, 2000 remains intact!
        assertFalse(service.placeAttemptForTest(bidder, "Bidder", 2_500L, endsAt + 1L).join());
        assertEquals(2_000L, service.lotForTest().standing.amountMinor);
        assertEquals(1_000L, currency.balance(bidder));

        // Persist and reload lot from disk to verify multi-hold serialization round-trip.
        AuctionLot reloaded = new AuctionStore(dir.toFile(), logger).load();
        assertNotNull(reloaded);
        assertEquals(3, reloaded.standing.allNetHoldIds().size());
        assertEquals(3, reloaded.standing.allTaxHoldIds().size());
        service.setLotForTest(reloaded);

        // Settle lot: captures all net holds, releases all tax holds, routes 2% tax (20 treasury + 20 burn).
        service.beginSettleForTest();
        assertNull(service.lotForTest());
        assertEquals(1_000L, currency.balance(bidder));
        assertEquals(1_960L, currency.balance(seller));
        assertEquals(20L, currency.balance(TREASURY_ID));
        assertEquals(20L, currency.sinkTotal);
        assertEquals(0, currency.openHoldCount());
        assertEquals(1, winnerHarness.totalInDiskInventory("NETHERITE_INGOT"));
        assertEquals(0, pending.size(bidder));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}

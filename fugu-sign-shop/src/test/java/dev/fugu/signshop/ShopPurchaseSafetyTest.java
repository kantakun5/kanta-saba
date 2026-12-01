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
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import java.lang.reflect.Proxy;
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
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P-006 / P-027 (BUG-018) sign-shop full-price hold, tax recovery, and crash-atomic delivery. */
final class ShopPurchaseSafetyTest {
    private static final CurrencyId COIN = new CurrencyId("fugu_coin");
    private static final UUID TREASURY_ID = UUID.fromString(ShopTax.DEFAULT_TREASURY_UUID);

    private static final class StubStack extends ItemStack {
        private final Material material;
        private int amount;

        StubStack(Material material, int amount) {
            this.material = material;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return material;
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
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return stack instanceof StubStack other && other.material == this.material;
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
                                        case "displayName" -> Component.text(material.name());
                                        default -> defaultValue(method.getReturnType());
                                    });
        }

        @Override
        public ItemStack clone() {
            return new StubStack(material, amount);
        }
    }

    private static final class FakePlayerHarness {
        final UUID id;
        final Map<NamespacedKey, Object> diskPdc = new LinkedHashMap<>();
        final ItemStack[] diskSlots = new ItemStack[9];
        Map<NamespacedKey, Object> livePdc = new LinkedHashMap<>();
        ItemStack[] liveSlots = new ItemStack[9];
        final List<String> messages = new ArrayList<>();
        final AtomicInteger addItemCalls = new AtomicInteger();
        final AtomicInteger saveDataCalls = new AtomicInteger();
        final AtomicInteger worldDropCalls = new AtomicInteger();
        boolean online = true;
        boolean inventoryFull;
        boolean throwOnSaveData;
        Runnable onSaveDataSuccess;

        FakePlayerHarness(UUID id) {
            this.id = id;
        }

        void simulateCrashRestart() {
            this.livePdc = new LinkedHashMap<>(diskPdc);
            this.liveSlots = cloneArray(diskSlots);
        }

        int countInDisk(Material material) {
            return countIn(diskSlots, material);
        }

        int countInLive(Material material) {
            return countIn(liveSlots, material);
        }

        boolean hasLivePdcTokens() {
            return livePdc.containsKey(ShopPurchaseService.DELIVERED_TOKENS_KEY);
        }

        private static int countIn(ItemStack[] slots, Material material) {
            int total = 0;
            for (ItemStack s : slots) {
                if (s != null && s.getType() == material) {
                    total += s.getAmount();
                }
            }
            return total;
        }

        private static ItemStack[] cloneArray(ItemStack[] src) {
            ItemStack[] copy = new ItemStack[src.length];
            for (int i = 0; i < src.length; i++) {
                copy[i] = src[i] == null ? null : src[i].clone();
            }
            return copy;
        }

        Player player() {
            World world =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(),
                                    new Class<?>[] {World.class},
                                    (proxy, method, args) -> {
                                        if ("dropItemNaturally".equals(method.getName())) {
                                            worldDropCalls.incrementAndGet();
                                        }
                                        return defaultValue(method.getReturnType());
                                    });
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
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getStorageContents" -> cloneArray(liveSlots);
                                                case "setStorageContents" -> {
                                                    liveSlots = cloneArray((ItemStack[]) args[0]);
                                                    yield null;
                                                }
                                                case "addItem" -> {
                                                    addItemCalls.incrementAndGet();
                                                    HashMap<Integer, ItemStack> leftover = new HashMap<>();
                                                    ItemStack[] stacks = (ItemStack[]) args[0];
                                                    for (int i = 0; i < stacks.length; i++) {
                                                        ItemStack incoming = stacks[i];
                                                        if (inventoryFull) {
                                                            leftover.put(i, incoming.clone());
                                                            continue;
                                                        }
                                                        int rem = incoming.getAmount();
                                                        for (int s = 0; s < liveSlots.length && rem > 0; s++) {
                                                            if (liveSlots[s] == null) {
                                                                int put = Math.min(rem, incoming.getMaxStackSize());
                                                                ItemStack placed = incoming.clone();
                                                                placed.setAmount(put);
                                                                liveSlots[s] = placed;
                                                                rem -= put;
                                                            } else if (liveSlots[s].isSimilar(incoming)) {
                                                                int room = liveSlots[s].getMaxStackSize() - liveSlots[s].getAmount();
                                                                if (room > 0) {
                                                                    int put = Math.min(rem, room);
                                                                    liveSlots[s].setAmount(liveSlots[s].getAmount() + put);
                                                                    rem -= put;
                                                                }
                                                            }
                                                        }
                                                        if (rem > 0) {
                                                            ItemStack left = incoming.clone();
                                                            left.setAmount(rem);
                                                            leftover.put(i, left);
                                                        }
                                                    }
                                                    yield leftover;
                                                }
                                                default -> defaultValue(method.getReturnType());
                                            });
            return (Player)
                    Proxy.newProxyInstance(
                            Player.class.getClassLoader(),
                            new Class<?>[] {Player.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getUniqueId" -> id;
                                        case "isOnline" -> online;
                                        case "getInventory" -> inv;
                                        case "getPersistentDataContainer" -> pdc;
                                        case "getWorld" -> world;
                                        case "sendMessage" -> {
                                            if (args != null && args.length > 0 && args[0] != null) {
                                                messages.add(String.valueOf(args[0]));
                                            }
                                            yield null;
                                        }
                                        case "saveData" -> {
                                            saveDataCalls.incrementAndGet();
                                            if (throwOnSaveData) {
                                                throw new IllegalStateException("simulated saveData failure");
                                            }
                                            diskPdc.clear();
                                            diskPdc.putAll(livePdc);
                                            System.arraycopy(cloneArray(liveSlots), 0, diskSlots, 0, diskSlots.length);
                                            if (onSaveDataSuccess != null) {
                                                onSaveDataSuccess.run();
                                            }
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
                String status,
                String settleKey) {}

        final Map<String, Long> balances = new HashMap<>();
        final Map<String, HoldEntry> holds = new LinkedHashMap<>();
        final Map<String, PostingResult> idemCache = new HashMap<>();
        final List<Long> observedHoldAmounts = new ArrayList<>();
        final List<String> recordedSinkKeys = new ArrayList<>();
        final List<String> recordedTreasuryKeys = new ArrayList<>();
        long sinkTotal;
        boolean failNextSink;
        boolean failNextTreasuryHold;
        boolean failNextTreasuryCapture;
        boolean drainBuyerBeforeNextHold;
        long drainDelta;
        int seq;

        void setBalance(UUID id, long minor) {
            balances.put(id.toString(), minor);
        }

        long balance(UUID id) {
            return balances.getOrDefault(id.toString(), 0L);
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
            String key = request.idempotencyKey().value();
            recordedSinkKeys.add(key);
            if (idemCache.containsKey("sink:" + key)) {
                return idemCache.get("sink:" + key);
            }
            if (failNextSink) {
                failNextSink = false;
                return PostingResult.error(FuguErrorCode.INTERNAL);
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
            idemCache.put("sink:" + key, ok);
            return ok;
        }

        @Override
        public PostingResult holdFunds(HoldRequest request) {
            String key = request.idempotencyKey().value();
            if (TREASURY_ID.toString().equals(request.sellerId().value())) {
                recordedTreasuryKeys.add(key);
            }
            if (idemCache.containsKey("hold:" + key)) {
                return idemCache.get("hold:" + key);
            }
            observedHoldAmounts.add(request.amount().amountMinor());
            if (drainBuyerBeforeNextHold) {
                drainBuyerBeforeNextHold = false;
                String b = request.buyerId().value();
                balances.put(b, Math.max(0L, balances.getOrDefault(b, 0L) - drainDelta));
            }
            if (TREASURY_ID.toString().equals(request.sellerId().value()) && failNextTreasuryHold) {
                failNextTreasuryHold = false;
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
                    new HoldEntry(opId, request.buyerId(), request.sellerId(), amt, "HELD", null));
            PostingResult ok = PostingResult.held(new OperationId(opId), false);
            idemCache.put("hold:" + key, ok);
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
            if (TREASURY_ID.toString().equals(h.seller().value())) {
                recordedTreasuryKeys.add(request.idempotencyKey().value());
                if (failNextTreasuryCapture) {
                    failNextTreasuryCapture = false;
                    return PostingResult.error(FuguErrorCode.INTERNAL);
                }
            }
            if (!"HELD".equals(h.status())) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            String seller = h.seller().value();
            balances.put(seller, balances.getOrDefault(seller, 0L) + h.amount());
            holds.put(
                    opId,
                    new HoldEntry(
                            opId, h.buyer(), h.seller(), h.amount(), "CAPTURED", request.idempotencyKey().value()));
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
            String buyer = h.buyer().value();
            balances.put(buyer, balances.getOrDefault(buyer, 0L) + h.amount());
            holds.put(
                    opId,
                    new HoldEntry(
                            opId, h.buyer(), h.seller(), h.amount(), "RELEASED", request.idempotencyKey().value()));
            return PostingResult.released(request.holdOperationId(), false);
        }
    }

    private static final class FakeExchange implements ShopPurchaseService.ItemExchange {
        int chestStock = 5;
        boolean chestFull;
        boolean chestUnloaded;
        final Map<String, Integer> chestDeliveredTokens = new LinkedHashMap<>();
        final AtomicInteger chestAddCalls = new AtomicInteger();
        final AtomicInteger returnedCount = new AtomicInteger();

        @Override
        public boolean canStart(Player actor, ShopRecord shop, boolean shopSellsItem) {
            return !shopSellsItem || chestStock > 0;
        }

        @Override
        public ShopPurchaseService.Reserved reserve(Player actor, ShopRecord shop, boolean shopSellsItem) {
            if (shopSellsItem && chestStock < 1) {
                return null;
            }
            if (shopSellsItem) {
                chestStock--;
            }
            return new ShopPurchaseService.Reserved(shop.template().clone(), shopSellsItem);
        }

        @Override
        public ShopPurchaseService.ChestDeliveryStatus deliverToChest(
                ShopRecord shop, String deliveryToken, ItemStack item) {
            if (chestUnloaded) {
                return ShopPurchaseService.ChestDeliveryStatus.CHEST_UNLOADED;
            }
            if (chestDeliveredTokens.getOrDefault(deliveryToken, 0) >= 1) {
                return ShopPurchaseService.ChestDeliveryStatus.ALREADY_DELIVERED;
            }
            if (chestFull) {
                return ShopPurchaseService.ChestDeliveryStatus.CHEST_FULL;
            }
            chestAddCalls.incrementAndGet();
            chestStock++;
            chestDeliveredTokens.put(deliveryToken, 1);
            return ShopPurchaseService.ChestDeliveryStatus.DELIVERED;
        }

        @Override
        public void returnReserved(Player actorOrNull, ShopRecord shop, ShopPurchaseService.Reserved reserved) {
            if (reserved.fromChest()) {
                chestStock++;
            }
            returnedCount.incrementAndGet();
        }
    }

    private static final class DiskBackedChestHarness implements ShopPurchaseService.ItemExchange {
        final String worldName;
        int diskChestStock;
        final Map<String, Integer> diskChestPdc = new LinkedHashMap<>();
        int liveChestStock;
        Map<String, Integer> liveChestPdc = new LinkedHashMap<>();
        final AtomicInteger chestAddCalls = new AtomicInteger();
        final AtomicInteger tileUpdateCalls = new AtomicInteger();
        boolean chestFull;
        boolean chestUnloaded;
        boolean tileUpdateFails;

        DiskBackedChestHarness(String worldName, int initialDiskStock) {
            this.worldName = worldName;
            this.diskChestStock = initialDiskStock;
            this.liveChestStock = initialDiskStock;
        }

        void commitWorldSave(ShopPurchaseService... services) {
            this.diskChestStock = this.liveChestStock;
            this.diskChestPdc.clear();
            this.diskChestPdc.putAll(this.liveChestPdc);
            for (ShopPurchaseService svc : services) {
                if (svc != null) {
                    svc.onWorldSaved(worldName);
                }
            }
        }

        void simulateCrashRestart() {
            this.liveChestStock = this.diskChestStock;
            this.liveChestPdc = new LinkedHashMap<>(this.diskChestPdc);
        }

        @Override
        public boolean canStart(Player actor, ShopRecord shop, boolean shopSellsItem) {
            return !shopSellsItem || liveChestStock > 0;
        }

        @Override
        public ShopPurchaseService.Reserved reserve(Player actor, ShopRecord shop, boolean shopSellsItem) {
            if (shopSellsItem && liveChestStock < 1) {
                return null;
            }
            if (shopSellsItem) {
                liveChestStock--;
            }
            return new ShopPurchaseService.Reserved(shop.template().clone(), shopSellsItem);
        }

        @Override
        public ShopPurchaseService.ChestDeliveryStatus deliverToChest(
                ShopRecord shop, String deliveryToken, ItemStack item) {
            if (chestUnloaded) {
                return ShopPurchaseService.ChestDeliveryStatus.CHEST_UNLOADED;
            }
            if (liveChestPdc.getOrDefault(deliveryToken, 0) >= 1) {
                return ShopPurchaseService.ChestDeliveryStatus.ALREADY_DELIVERED;
            }
            if (chestFull) {
                return ShopPurchaseService.ChestDeliveryStatus.CHEST_FULL;
            }
            chestAddCalls.incrementAndGet();
            liveChestStock++;
            Integer prevTokenVal = liveChestPdc.put(deliveryToken, 1);
            tileUpdateCalls.incrementAndGet();
            if (tileUpdateFails) {
                liveChestStock--;
                if (prevTokenVal == null) {
                    liveChestPdc.remove(deliveryToken);
                } else {
                    liveChestPdc.put(deliveryToken, prevTokenVal);
                }
                return ShopPurchaseService.ChestDeliveryStatus.FAILED;
            }
            return ShopPurchaseService.ChestDeliveryStatus.DELIVERED;
        }

        @Override
        public void returnReserved(Player actorOrNull, ShopRecord shop, ShopPurchaseService.Reserved reserved) {
            if (reserved.fromChest()) {
                liveChestStock++;
            }
        }
    }

    private static ShopRecord sampleShop(UUID owner, ShopMode mode) {
        return new ShopRecord(
                UUID.randomUUID(),
                owner,
                "Owner",
                "world",
                1,
                64,
                1,
                2,
                64,
                1,
                new StubStack(Material.DIAMOND, 1),
                10_000L,
                mode,
                PricingMode.MANUAL,
                null,
                null,
                false);
    }

    private static ShopPurchaseService createService(
            Path dir,
            InMemoryCurrency currency,
            ControlContext ctx,
            ShopStore shopStore,
            ShopPurchaseService.ItemExchange exchange,
            Map<UUID, Player> online,
            BooleanSupplier saveHook,
            boolean failDecode) {
        Logger logger = Logger.getLogger("sign-shop-test");
        ShopPendingSettlementStore pending =
                new ShopPendingSettlementStore(
                        dir.toFile(),
                        logger,
                        s -> s.getType().name() + ":" + s.getAmount(),
                        raw -> {
                            if (failDecode) {
                                throw new IllegalStateException("corrupt item payload");
                            }
                            String[] p = raw.split(":");
                            return new StubStack(Material.valueOf(p[0]), Integer.parseInt(p[1]));
                        },
                        saveHook);
        return new ShopPurchaseService(
                null,
                logger,
                shopStore,
                pending,
                COIN,
                0L,
                new ShopPricing(2, 100L, false),
                2,
                50,
                TREASURY_ID,
                Runnable::run,
                () -> Optional.of(currency),
                () -> Optional.of(ctx),
                online::get,
                exchange);
    }

    @Test
    void bug018SingleFullPriceHoldBlocksTaxEvasionByInsufficientBalance(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.setBalance(buyer, 9_800L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord shop = sampleShop(owner, ShopMode.SELL);
        shopStore.indexForTest(shop);
        FakeExchange exchange = new FakeExchange();
        FakePlayerHarness buyerHarness = new FakePlayerHarness(buyer);
        Player buyerPlayer = buyerHarness.player();
        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);

        service.tryTrade(buyerPlayer, shop);
        assertEquals(0, buyerHarness.countInDisk(Material.DIAMOND));
        assertEquals(9_800L, currency.balance(buyer));
        assertEquals(0L, currency.balance(owner));
        assertEquals(5, exchange.chestStock);

        // Even if balance drops from 10_000 to 9_800 right before holdFundsAsync, full-price hold rejects!
        currency.setBalance(buyer, 10_000L);
        currency.drainBuyerBeforeNextHold = true;
        currency.drainDelta = 200L;
        service.tryTrade(buyerPlayer, shop);
        assertEquals(List.of(10_000L), currency.observedHoldAmounts, "Initial hold must request full price");
        assertEquals(0, buyerHarness.countInDisk(Material.DIAMOND));
        assertEquals(0L, currency.balance(owner));
        assertEquals(5, exchange.chestStock);
    }

    @Test
    void bug018TaxLegFailureDefersDeliveryAndRecoversWithSameIdemKeys(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.setBalance(buyer, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord shop = sampleShop(owner, ShopMode.SELL);
        shopStore.indexForTest(shop);
        FakeExchange exchange = new FakeExchange();
        FakePlayerHarness buyerHarness = new FakePlayerHarness(buyer);
        Player buyerPlayer = buyerHarness.player();
        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);

        currency.failNextSink = true;
        service.tryTrade(buyerPlayer, shop);

        assertEquals(0, buyerHarness.countInDisk(Material.DIAMOND), "Must NOT deliver item before tax legs succeed");
        assertFalse(buyerHarness.messages.stream().anyMatch(m -> m.contains("購入:")), "Must NOT send finish message on tax failure");
        assertEquals(1, service.pendingSettlements().size());
        String firstBurnKey = currency.recordedSinkKeys.get(0);

        currency.failNextTreasuryCapture = true;
        ShopPurchaseService restarted1 =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);
        assertEquals(1, restarted1.pendingSettlements().size());
        restarted1.processPendingSettlements();

        assertEquals(firstBurnKey, currency.recordedSinkKeys.get(1), "Burn retry must reuse exact idem key");
        assertEquals(100L, currency.sinkTotal);
        assertEquals(0, buyerHarness.countInDisk(Material.DIAMOND), "Must NOT deliver while treasury capture is pending");
        assertEquals(1, restarted1.pendingSettlements().size());
        String capKeyFirstAttempt = currency.recordedTreasuryKeys.get(1);

        ShopPurchaseService restarted2 =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);
        restarted2.processPendingSettlements();

        assertEquals(capKeyFirstAttempt, currency.recordedTreasuryKeys.get(2), "Treasury capture retry must reuse exact capKey");
        assertEquals(1, buyerHarness.countInDisk(Material.DIAMOND), "Item delivered only after all tax legs finish");
        assertTrue(buyerHarness.messages.stream().anyMatch(m -> m.contains("購入:")));
        assertEquals(0, restarted2.pendingSettlements().size());
        assertEquals(0L, currency.balance(buyer));
        assertEquals(9_800L, currency.balance(owner));
        assertEquals(100L, currency.balance(TREASURY_ID));
        assertEquals(100L, currency.sinkTotal);
    }

    @Test
    void p027CrashAfterSaveDataBeforeItemDeliveredPersistSkipsAddItemAndCleansUp(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.setBalance(buyer, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord shop = sampleShop(owner, ShopMode.SELL);
        shopStore.indexForTest(shop);
        FakeExchange exchange = new FakeExchange();
        FakePlayerHarness buyerHarness = new FakePlayerHarness(buyer);
        AtomicBoolean allowPendingSave = new AtomicBoolean(true);
        // Simulate crash/save failure right after player.saveData() persists delivered item + PDC token.
        buyerHarness.onSaveDataSuccess = () -> allowPendingSave.set(false);
        Player buyerPlayer = buyerHarness.player();
        ShopPurchaseService service =
                createService(
                        dir,
                        currency,
                        ctx,
                        shopStore,
                        exchange,
                        Map.of(buyer, buyerPlayer),
                        allowPendingSave::get,
                        false);

        service.tryTrade(buyerPlayer, shop);

        assertEquals(1, buyerHarness.countInDisk(Material.DIAMOND));
        assertEquals(1, buyerHarness.addItemCalls.get());
        assertFalse(buyerHarness.messages.stream().anyMatch(m -> m.contains("購入:")));
        assertEquals(1, service.pendingSettlements().size());
        assertFalse(service.pendingSettlements().all().get(0).itemDelivered());

        // Restart after crash: playerdata has item + PDC token; YAML still has itemDelivered=false.
        buyerHarness.onSaveDataSuccess = null;
        buyerHarness.simulateCrashRestart();
        allowPendingSave.set(true);
        ShopPurchaseService restarted =
                createService(
                        dir,
                        currency,
                        ctx,
                        shopStore,
                        exchange,
                        Map.of(buyer, buyerPlayer),
                        allowPendingSave::get,
                        false);
        restarted.processPendingSettlements();

        assertEquals(1, buyerHarness.addItemCalls.get(), "Must NOT call addItem again when PDC token exists");
        assertEquals(1, buyerHarness.countInDisk(Material.DIAMOND), "Total items must stay 1 (no duplication)");
        assertEquals(0, restarted.pendingSettlements().size(), "Pending settlement must be cleaned up");
        assertTrue(buyerHarness.messages.stream().anyMatch(m -> m.contains("購入:")));
    }

    @Test
    void p027OfflineBuyerDoesNotDropAndDeliversOnceOnJoin(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.setBalance(buyer, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord shop = sampleShop(owner, ShopMode.SELL);
        shopStore.indexForTest(shop);
        FakeExchange exchange = new FakeExchange();
        FakePlayerHarness buyerHarness = new FakePlayerHarness(buyer);
        Player buyerPlayer = buyerHarness.player();
        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);

        // Defer during tax failure while buyer later goes offline.
        currency.failNextSink = true;
        service.tryTrade(buyerPlayer, shop);
        assertEquals(1, service.pendingSettlements().size());

        buyerHarness.online = false;
        ShopPurchaseService restartedWhileOffline =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(), null, false);
        restartedWhileOffline.processPendingSettlements();

        assertEquals(0, buyerHarness.worldDropCalls.get(), "Must NOT drop on ground while buyer is offline");
        assertEquals(0, buyerHarness.countInDisk(Material.DIAMOND));
        assertEquals(1, restartedWhileOffline.pendingSettlements().size());
        assertFalse(restartedWhileOffline.pendingSettlements().all().get(0).itemDelivered());

        // Buyer joins online -> delivered exactly once via PlayerJoinEvent path.
        buyerHarness.online = true;
        restartedWhileOffline.processPendingSettlementsFor(buyerPlayer);

        assertEquals(1, buyerHarness.countInDisk(Material.DIAMOND));
        assertEquals(0, restartedWhileOffline.pendingSettlements().size());
        assertTrue(buyerHarness.messages.stream().anyMatch(m -> m.contains("購入:")));
    }

    @Test
    void p027CorruptDecodePreservesPendingAndNeverMarksItemDelivered(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.setBalance(buyer, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord shop = sampleShop(owner, ShopMode.SELL);
        shopStore.indexForTest(shop);
        FakeExchange exchange = new FakeExchange();
        FakePlayerHarness buyerHarness = new FakePlayerHarness(buyer);
        Player buyerPlayer = buyerHarness.player();

        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);
        currency.failNextSink = true;
        service.tryTrade(buyerPlayer, shop);
        assertEquals(1, service.pendingSettlements().size());

        // Simulate restart where reserved itemB64 fails to decode.
        ShopPurchaseService brokenDecodeService =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, true);
        brokenDecodeService.processPendingSettlements();

        assertEquals(1, brokenDecodeService.pendingSettlements().size(), "Corrupt decode must stay in pending");
        assertFalse(brokenDecodeService.pendingSettlements().all().get(0).itemDelivered(), "Must NOT mark itemDelivered=true on decode failure");
        assertEquals(0, buyerHarness.addItemCalls.get());
        assertFalse(buyerHarness.messages.stream().anyMatch(m -> m.contains("購入:")));
    }

    @Test
    void p027SaveDataFailureRollsBackInventoryAndPdcAndChestPdcDeduplicates(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.setBalance(buyer, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord shop = sampleShop(owner, ShopMode.SELL);
        shopStore.indexForTest(shop);
        FakeExchange exchange = new FakeExchange();
        FakePlayerHarness buyerHarness = new FakePlayerHarness(buyer);
        buyerHarness.throwOnSaveData = true;
        Player buyerPlayer = buyerHarness.player();

        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, exchange, Map.of(buyer, buyerPlayer), null, false);
        service.tryTrade(buyerPlayer, shop);

        assertEquals(0, buyerHarness.countInLive(Material.DIAMOND), "saveData failure must rollback live inventory");
        assertEquals(0, buyerHarness.countInDisk(Material.DIAMOND));
        assertFalse(buyerHarness.hasLivePdcTokens(), "saveData failure must rollback PDC");
        assertEquals(1, service.pendingSettlements().size());

        buyerHarness.throwOnSaveData = false;
        service.processPendingSettlements();
        assertEquals(1, buyerHarness.countInDisk(Material.DIAMOND));
        assertEquals(0, service.pendingSettlements().size());

        // Verify SELL mode (ShopMode.BUY): chest PDC hit skips duplicate chest add, and full chest falls back safely.
        ShopRecord buyShop = sampleShop(owner, ShopMode.BUY);
        shopStore.indexForTest(buyShop);
        currency.setBalance(owner, 10_000L);
        FakePlayerHarness sellerHarness = new FakePlayerHarness(buyer);
        FakePlayerHarness ownerHarness = new FakePlayerHarness(owner);
        AtomicBoolean allowSave = new AtomicBoolean(true);
        FakeExchange sellExchange = new FakeExchange();
        ShopPurchaseService sellService =
                createService(
                        dir,
                        currency,
                        ctx,
                        shopStore,
                        sellExchange,
                        Map.of(buyer, sellerHarness.player(), owner, ownerHarness.player()),
                        allowSave::get,
                        false);
        currency.failNextSink = true;
        sellService.tryTrade(sellerHarness.player(), buyShop);
        assertEquals(1, sellService.pendingSettlements().size());
        int stockBeforeDeliver = sellExchange.chestStock;

        // Deliver to chest succeeds and stages on current world epoch, then WorldSaveEvent hits save(itemDelivered=true) failure.
        sellService.processPendingSettlements();
        assertEquals(stockBeforeDeliver + 1, sellExchange.chestStock);
        assertEquals(1, sellExchange.chestAddCalls.get());
        assertEquals(1, sellService.pendingSettlements().size());

        allowSave.set(false);
        sellService.onWorldSaved("world");
        assertEquals(1, sellService.pendingSettlements().size());
        assertEquals(1, sellExchange.chestAddCalls.get());

        allowSave.set(true);
        sellService.processPendingSettlements();
        assertEquals(1, sellExchange.chestAddCalls.get(), "Chest PDC token must prevent double chest add");
        assertEquals(stockBeforeDeliver + 1, sellExchange.chestStock);
        assertEquals(0, sellService.pendingSettlements().size());
    }

    @Test
    void p027BuyChestCrashBeforeWorldSaveReplaysOnceAndCompletesAfterSave(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        currency.setBalance(owner, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord buyShop = sampleShop(owner, ShopMode.BUY);
        shopStore.indexForTest(buyShop);
        DiskBackedChestHarness chestHarness = new DiskBackedChestHarness("world", 0);
        FakePlayerHarness sellerHarness = new FakePlayerHarness(seller);
        Player sellerPlayer = sellerHarness.player();

        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, chestHarness, Map.of(seller, sellerPlayer), null, false);
        service.tryTrade(sellerPlayer, buyShop);

        // Live chest has 1 + PDC token, but disk chest is still empty before WorldSaveEvent; pending stays!
        assertEquals(1, chestHarness.liveChestStock);
        assertEquals(1, chestHarness.liveChestPdc.size());
        assertEquals(0, chestHarness.diskChestStock);
        assertTrue(chestHarness.diskChestPdc.isEmpty());
        assertEquals(1, chestHarness.chestAddCalls.get());
        assertEquals(1, chestHarness.tileUpdateCalls.get());
        assertEquals(1, service.pendingSettlements().size());
        ShopPendingSettlementStore.PendingSettlement staged = service.pendingSettlements().all().get(0);
        assertFalse(staged.itemDelivered());
        assertEquals("world", staged.chestWorldName());
        assertEquals(0L, staged.chestStagedEpoch());

        // Simulate hard crash BEFORE WorldSaveEvent -> live chunk disappears; disk chunk has 0 items and no PDC!
        chestHarness.simulateCrashRestart();
        assertEquals(0, chestHarness.liveChestStock);
        assertTrue(chestHarness.liveChestPdc.isEmpty());

        ShopPurchaseService restarted =
                createService(dir, currency, ctx, shopStore, chestHarness, Map.of(seller, sellerPlayer), null, false);
        assertEquals(1, restarted.pendingSettlements().size());
        restarted.processPendingSettlements();

        // Replayed once into live chest, still kept pending until WorldSaveEvent commits chunk to disk.
        assertEquals(2, chestHarness.chestAddCalls.get());
        assertEquals(1, chestHarness.liveChestStock);
        assertEquals(0, chestHarness.diskChestStock);
        assertEquals(1, restarted.pendingSettlements().size());

        // WorldSaveEvent flushes live chunk -> disk chunk and finalizes pending settlement.
        chestHarness.commitWorldSave(restarted);
        assertEquals(0, restarted.pendingSettlements().size());
        assertEquals(1, chestHarness.diskChestStock);
        assertEquals(1, chestHarness.liveChestStock);
        assertEquals(2, chestHarness.chestAddCalls.get());
        assertEquals(0, sellerHarness.worldDropCalls.get());
        assertTrue(sellerHarness.messages.stream().anyMatch(m -> m.contains("売却: ")));
    }

    @Test
    void p027BuyChestCrashAfterWorldSaveWithPendingSaveOrRemoveFailureSkipsAddAndCleansUp(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        currency.setBalance(owner, 10_000L);

        // Subcase 1: WorldSaveEvent flushes chest to disk, then save(itemDelivered=true) fails -> crash -> restart skips addOne.
        Path dirSaveFail = dir.resolve("save-fail");
        dirSaveFail.toFile().mkdirs();
        ShopStore shopStore1 = new ShopStore(dirSaveFail.resolve("shops.yml").toFile(), logger);
        ShopRecord buyShop1 = sampleShop(owner, ShopMode.BUY);
        shopStore1.indexForTest(buyShop1);
        DiskBackedChestHarness chest1 = new DiskBackedChestHarness("world", 0);
        FakePlayerHarness seller1 = new FakePlayerHarness(seller);
        AtomicBoolean allowSave1 = new AtomicBoolean(true);

        ShopPurchaseService svc1 =
                createService(
                        dirSaveFail,
                        currency,
                        ctx,
                        shopStore1,
                        chest1,
                        Map.of(seller, seller1.player()),
                        allowSave1::get,
                        false);
        svc1.tryTrade(seller1.player(), buyShop1);
        assertEquals(1, chest1.chestAddCalls.get());
        assertEquals(1, svc1.pendingSettlements().size());

        allowSave1.set(false);
        chest1.commitWorldSave(svc1);
        assertEquals(1, chest1.diskChestStock);
        assertEquals(1, chest1.diskChestPdc.size());
        assertEquals(1, svc1.pendingSettlements().size());
        assertFalse(svc1.pendingSettlements().all().get(0).itemDelivered());

        chest1.simulateCrashRestart();
        allowSave1.set(true);
        ShopPurchaseService restarted1 =
                createService(
                        dirSaveFail,
                        currency,
                        ctx,
                        shopStore1,
                        chest1,
                        Map.of(seller, seller1.player()),
                        allowSave1::get,
                        false);
        restarted1.processPendingSettlements();
        assertEquals(1, chest1.chestAddCalls.get(), "Disk chest PDC token must skip addOne after crash");
        assertEquals(1, chest1.diskChestStock);
        assertEquals(1, chest1.liveChestStock);
        assertEquals(0, restarted1.pendingSettlements().size());

        // Subcase 2: WorldSaveEvent flushes chest, save(itemDelivered=true) succeeds, remove() fails -> crash -> restart cleans up.
        Path dirRemoveFail = dir.resolve("remove-fail");
        dirRemoveFail.toFile().mkdirs();
        currency.setBalance(owner, 10_000L);
        ShopStore shopStore2 = new ShopStore(dirRemoveFail.resolve("shops.yml").toFile(), logger);
        ShopRecord buyShop2 = sampleShop(owner, ShopMode.BUY);
        shopStore2.indexForTest(buyShop2);
        DiskBackedChestHarness chest2 = new DiskBackedChestHarness("world", 0);
        FakePlayerHarness seller2 = new FakePlayerHarness(seller);
        AtomicBoolean failSecondCommitSave = new AtomicBoolean(false);
        AtomicInteger commitSaveCalls = new AtomicInteger(0);
        BooleanSupplier hook2 =
                () -> !failSecondCommitSave.get() || commitSaveCalls.incrementAndGet() == 1;

        ShopPurchaseService svc2 =
                createService(
                        dirRemoveFail,
                        currency,
                        ctx,
                        shopStore2,
                        chest2,
                        Map.of(seller, seller2.player()),
                        hook2,
                        false);
        svc2.tryTrade(seller2.player(), buyShop2);
        assertEquals(1, chest2.chestAddCalls.get());
        assertEquals(1, svc2.pendingSettlements().size());

        failSecondCommitSave.set(true);
        chest2.commitWorldSave(svc2);
        assertEquals(1, chest2.diskChestStock);
        assertEquals(1, svc2.pendingSettlements().size());
        assertTrue(svc2.pendingSettlements().all().get(0).itemDelivered());

        chest2.simulateCrashRestart();
        failSecondCommitSave.set(false);
        ShopPurchaseService restarted2 =
                createService(
                        dirRemoveFail,
                        currency,
                        ctx,
                        shopStore2,
                        chest2,
                        Map.of(seller, seller2.player()),
                        hook2,
                        false);
        assertEquals(1, restarted2.pendingSettlements().size());
        restarted2.processPendingSettlements();
        assertEquals(1, chest2.chestAddCalls.get(), "Recovered itemDelivered=true must never re-add");
        assertEquals(1, chest2.diskChestStock);
        assertEquals(0, restarted2.pendingSettlements().size());
    }

    @Test
    void p027BuyChestRepeatedPendingRetriesBeforeWorldSaveDoNotDoubleDeliverOrDropPending(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        currency.setBalance(owner, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord buyShop = sampleShop(owner, ShopMode.BUY);
        shopStore.indexForTest(buyShop);
        DiskBackedChestHarness chestHarness = new DiskBackedChestHarness("world", 0);
        FakePlayerHarness sellerHarness = new FakePlayerHarness(seller);
        Player sellerPlayer = sellerHarness.player();

        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, chestHarness, Map.of(seller, sellerPlayer), null, false);
        service.tryTrade(sellerPlayer, buyShop);
        assertEquals(1, chestHarness.chestAddCalls.get());
        assertEquals(1, service.pendingSettlements().size());

        // Repeated retries and saves of unrelated worlds before "world" saves must never double-deliver or drop pending.
        for (int i = 0; i < 5; i++) {
            service.processPendingSettlements();
        }
        service.onWorldSaved("world_nether");

        assertEquals(1, chestHarness.chestAddCalls.get());
        assertEquals(1, chestHarness.liveChestStock);
        assertEquals(0, chestHarness.diskChestStock);
        assertEquals(1, service.pendingSettlements().size());
        assertFalse(sellerHarness.messages.stream().anyMatch(m -> m.contains("売却: ")));

        chestHarness.commitWorldSave(service);
        assertEquals(0, service.pendingSettlements().size());
        assertEquals(1, chestHarness.chestAddCalls.get());
        assertEquals(1, chestHarness.diskChestStock);
        assertEquals(1, chestHarness.liveChestStock);
        assertTrue(sellerHarness.messages.stream().anyMatch(m -> m.contains("売却: ")));
    }

    @Test
    void p030ShutdownFlushWithNullOrFailingWorldDoesNotAdvanceEpochAndPreservesPendingAcrossRestart(@TempDir Path dir) {
        Logger logger = Logger.getLogger("sign-shop-test");
        InMemoryCurrency currency = new InMemoryCurrency();
        ControlContext ctx = new ControlContext(new DeploymentId("dep-1"), 1L);
        UUID owner = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        currency.setBalance(owner, 10_000L);

        ShopStore shopStore = new ShopStore(dir.resolve("shops.yml").toFile(), logger);
        ShopRecord buyShop = sampleShop(owner, ShopMode.BUY);
        shopStore.indexForTest(buyShop);
        DiskBackedChestHarness chestHarness = new DiskBackedChestHarness("world", 0);
        FakePlayerHarness sellerHarness = new FakePlayerHarness(seller);
        Player sellerPlayer = sellerHarness.player();

        ShopPurchaseService service =
                createService(dir, currency, ctx, shopStore, chestHarness, Map.of(seller, sellerPlayer), null, false);
        service.tryTrade(sellerPlayer, buyShop);
        assertEquals(1, service.pendingSettlements().size());
        assertEquals(0L, service.currentWorldSaveEpoch("world"));
        assertEquals(0, chestHarness.diskChestStock);

        // Bukkit.getServer() == null path via onDisable helper must NOT advance epoch or complete settlement.
        service.flushStagedChestWorld("world");
        service.flushPendingChestWorldsOnShutdown();
        assertEquals(0L, service.currentWorldSaveEpoch("world"));
        assertEquals(1, service.pendingSettlements().size());
        assertFalse(service.pendingSettlements().all().get(0).itemDelivered());
        assertFalse(sellerHarness.messages.stream().anyMatch(m -> m.contains("売却: ")));

        // Explicit world == null must NOT advance epoch.
        service.flushStagedChestWorld("world", w -> null);
        assertEquals(0L, service.currentWorldSaveEpoch("world"));
        assertEquals(1, service.pendingSettlements().size());
        assertFalse(service.pendingSettlements().all().get(0).itemDelivered());

        // world.save() throwing exception must NOT advance epoch.
        World failingSaveWorld =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> {
                                    if ("save".equals(method.getName())) {
                                        throw new IllegalStateException("simulated world.save failure");
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        service.flushStagedChestWorld("world", w -> failingSaveWorld);
        assertEquals(0L, service.currentWorldSaveEpoch("world"));
        assertEquals(1, service.pendingSettlements().size());
        assertFalse(service.pendingSettlements().all().get(0).itemDelivered());
        assertFalse(sellerHarness.messages.stream().anyMatch(m -> m.contains("売却: ")));

        // Simulate shutdown/crash without disk flush, then restart and recover cleanly once world.save() succeeds.
        chestHarness.simulateCrashRestart();
        assertEquals(0, chestHarness.liveChestStock);
        assertEquals(0, chestHarness.diskChestStock);

        ShopPurchaseService restarted =
                createService(dir, currency, ctx, shopStore, chestHarness, Map.of(seller, sellerPlayer), null, false);
        assertEquals(1, restarted.pendingSettlements().size());
        assertFalse(restarted.pendingSettlements().all().get(0).itemDelivered());
        restarted.processPendingSettlements();
        assertEquals(2, chestHarness.chestAddCalls.get());
        assertEquals(1, chestHarness.liveChestStock);
        assertEquals(0, chestHarness.diskChestStock);

        World healthySaveWorld =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> {
                                    if ("save".equals(method.getName())) {
                                        chestHarness.diskChestStock = chestHarness.liveChestStock;
                                        chestHarness.diskChestPdc.clear();
                                        chestHarness.diskChestPdc.putAll(chestHarness.liveChestPdc);
                                        return null;
                                    }
                                    return defaultValue(method.getReturnType());
                                });
        restarted.flushStagedChestWorld("world", w -> healthySaveWorld);
        assertEquals(1L, restarted.currentWorldSaveEpoch("world"));
        assertEquals(0, restarted.pendingSettlements().size());
        assertEquals(1, chestHarness.diskChestStock);
        assertTrue(sellerHarness.messages.stream().anyMatch(m -> m.contains("売却: ")));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }
}

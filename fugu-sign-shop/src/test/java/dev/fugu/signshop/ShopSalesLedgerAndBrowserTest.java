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
import dev.fugu.contracts.trade.SettlementGuard;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopSalesLedgerAndBrowserTest {
    @TempDir Path temp;

    @Test
    void salesLedgerPersistenceRoundtripTotalsAndRecentOrdering() {
        Logger logger = Logger.getLogger("SalesLedgerRoundtripTest");
        Path file = temp.resolve("sales-ledger.yml");
        ShopSalesLedger ledger = new ShopSalesLedger(file.toFile(), logger);

        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        UUID buyer1 = UUID.randomUUID();
        UUID buyer2 = UUID.randomUUID();
        UUID shop1 = UUID.randomUUID();
        UUID shop2 = UUID.randomUUID();

        ShopSalesLedger.SaleRecord r1 =
                new ShopSalesLedger.SaleRecord(
                        "sale-1",
                        shop1,
                        ownerA,
                        "Alice",
                        buyer1,
                        "Bob",
                        ShopMode.SELL,
                        "DIAMOND",
                        "ダイヤモンド",
                        1,
                        1_000L,
                        20L,
                        980L,
                        1_700_000_001_000L,
                        true);
        ShopSalesLedger.SaleRecord r2 =
                new ShopSalesLedger.SaleRecord(
                        "sale-2",
                        shop2,
                        ownerB,
                        "Carol",
                        buyer2,
                        "Dave",
                        ShopMode.SELL,
                        "WHEAT",
                        "小麦",
                        1,
                        500L,
                        10L,
                        490L,
                        1_700_000_002_000L,
                        false);
        ShopSalesLedger.SaleRecord r3 =
                new ShopSalesLedger.SaleRecord(
                        "sale-3",
                        shop1,
                        ownerA,
                        "Alice",
                        buyer2,
                        "Dave",
                        ShopMode.BUY,
                        "IRON_INGOT",
                        "鉄インゴット",
                        1,
                        400L,
                        8L,
                        392L,
                        1_700_000_003_000L,
                        true);

        ledger.record(r1);
        ledger.record(r2);
        ledger.record(r3);

        assertTrue(Files.isRegularFile(file));
        assertFalse(Files.exists(temp.resolve("sales-ledger.yml.tmp")));

        ShopSalesLedger reloaded = new ShopSalesLedger(file.toFile(), logger);
        assertEquals(3, reloaded.size());

        List<ShopSalesLedger.SaleRecord> recentA = reloaded.recentForOwner(ownerA, 10);
        assertEquals(2, recentA.size());
        assertEquals(r3, recentA.get(0), "newest record must come first");
        assertEquals(r1, recentA.get(1));

        List<ShopSalesLedger.SaleRecord> limitedA = reloaded.recentForOwner(ownerA, 1);
        assertEquals(List.of(r3), limitedA);

        ShopSalesLedger.OwnerTotals totalsA = reloaded.totalsForOwner(ownerA);
        assertEquals(1, totalsA.sellCount());
        assertEquals(980L, totalsA.sellNetMinor());
        assertEquals(1, totalsA.buyCount());
        assertEquals(400L, totalsA.buyGrossMinor());
        assertEquals(2, totalsA.totalTrades());

        ShopSalesLedger.OwnerTotals totalsB = reloaded.totalsForOwner(ownerB);
        assertEquals(1, totalsB.sellCount());
        assertEquals(490L, totalsB.sellNetMinor());
        assertEquals(0, totalsB.buyCount());
        assertEquals(0L, totalsB.buyGrossMinor());
    }

    @Test
    void salesLedgerCapsStoredEntriesAt500KeepingNewest() {
        Logger logger = Logger.getLogger("SalesLedgerCapTest");
        Path file = temp.resolve("sales-ledger.yml");
        ShopSalesLedger ledger = new ShopSalesLedger(file.toFile(), logger);

        UUID owner = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        for (int i = 1; i <= 515; i++) {
            ledger.record(
                    new ShopSalesLedger.SaleRecord(
                            "rec-" + i,
                            shopId,
                            owner,
                            "Owner",
                            actor,
                            "Buyer",
                            ShopMode.SELL,
                            "DIAMOND",
                            "ダイヤモンド",
                            1,
                            100L,
                            2L,
                            98L,
                            1_700_000_000_000L + i,
                            false));
        }

        assertEquals(ShopSalesLedger.MAX_ENTRIES, ledger.size());
        List<ShopSalesLedger.SaleRecord> all = ledger.all();
        assertEquals("rec-16", all.get(0).id());
        assertEquals("rec-515", all.get(all.size() - 1).id());

        ShopSalesLedger reloaded = new ShopSalesLedger(file.toFile(), logger);
        assertEquals(500, reloaded.size());
        List<ShopSalesLedger.SaleRecord> recent = reloaded.recentForOwner(owner, 3);
        assertEquals(List.of("rec-515", "rec-514", "rec-513"), recent.stream().map(ShopSalesLedger.SaleRecord::id).toList());
    }

    @Test
    void offlineSummaryAggregatesConsumesOnceAndNotifiesOnJoin() {
        Logger logger = Logger.getLogger("SalesLedgerOfflineTest");
        Path file = temp.resolve("sales-ledger.yml");
        ShopSalesLedger ledger = new ShopSalesLedger(file.toFile(), logger);

        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        // Unread offline SELL x2 of Diamond + x1 of Wheat
        ledger.record(sale("a1", shopId, ownerA, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 1_000L, 20L, 980L, 1_000L, true));
        ledger.record(sale("a2", shopId, ownerA, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 2_000L, 40L, 1_960L, 2_000L, true));
        ledger.record(sale("a3", shopId, ownerA, actor, ShopMode.SELL, "WHEAT", "小麦", 500L, 10L, 490L, 3_000L, true));
        // Online SELL (must NOT be counted as offline)
        ledger.record(sale("a4", shopId, ownerA, actor, ShopMode.SELL, "EMERALD", "エメラルド", 3_000L, 60L, 2_940L, 4_000L, false));
        // Unread offline BUY x2 of Iron
        ledger.record(sale("a5", shopId, ownerA, actor, ShopMode.BUY, "IRON_INGOT", "鉄インゴット", 500L, 10L, 490L, 5_000L, true));
        ledger.record(sale("a6", shopId, ownerA, actor, ShopMode.BUY, "IRON_INGOT", "鉄インゴット", 700L, 14L, 686L, 6_000L, true));
        // Another owner's unread offline trade (must stay untouched)
        ledger.record(sale("b1", shopId, ownerB, actor, ShopMode.SELL, "GOLD_INGOT", "金インゴット", 3_000L, 60L, 2_940L, 7_000L, true));

        ShopSalesLedger.OfflineSummary first = ledger.consumeOfflineSummary(ownerA);
        assertEquals(3, first.sellCount());
        assertEquals(3_430L, first.sellNetMinor());
        assertEquals(2, first.buyCount());
        assertEquals(1_200L, first.buyGrossMinor());
        assertEquals(3, first.distinctItems());
        assertEquals(5, first.totalTrades());

        // Second consume is idempotent (0 trades)
        assertEquals(0, ledger.consumeOfflineSummary(ownerA).totalTrades());

        // Persisted across reload
        ShopSalesLedger reloaded = new ShopSalesLedger(file.toFile(), logger);
        assertEquals(0, reloaded.consumeOfflineSummary(ownerA).totalTrades());

        // ownerB still receives summary on login via ShopNotifier
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopNotifier notifier = new ShopNotifier(null, store, reloaded, pricing);
        List<String> joinMsgs = new ArrayList<>();
        Player playerB = fakePlayer(ownerB, "OwnerB", joinMsgs);
        notifier.onJoin(new PlayerJoinEvent(playerB, Component.empty()));
        assertEquals(1, joinMsgs.size());
        assertTrue(joinMsgs.get(0).contains("不在中の看板店取引:"));
        assertTrue(joinMsgs.get(0).contains("販売 1件（+29.40 コイン）"));
        assertTrue(joinMsgs.get(0).contains("/fugushop sales"));

        // Rejoining again sends nothing
        joinMsgs.clear();
        notifier.onJoin(new PlayerJoinEvent(playerB, Component.empty()));
        assertTrue(joinMsgs.isEmpty());

        String mixedMsg = ShopNotifier.formatOfflineSummary(first, pricing);
        assertTrue(mixedMsg.contains("販売 3件（+34.30 コイン）"));
        assertTrue(mixedMsg.contains("買取 2件（-12.00 コイン）"));
        assertTrue(mixedMsg.contains("/fugushop sales"));
    }

    @Test
    void corruptYamlCreatesBackupAndRecoversFromBakOrStartsClean() throws Exception {
        Logger logger = Logger.getLogger("SalesLedgerCorruptTest");
        Path dir1 = temp.resolve("case-with-bak");
        Files.createDirectories(dir1);
        Path main1 = dir1.resolve("sales-ledger.yml");
        ShopSalesLedger ledger1 = new ShopSalesLedger(main1.toFile(), logger);
        UUID owner = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        // Two saves ensure sales-ledger.yml.bak exists with record 1
        ledger1.record(sale("r1", shopId, owner, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 100L, 2L, 98L, 100L, true));
        ledger1.record(sale("r2", shopId, owner, actor, ShopMode.SELL, "WHEAT", "小麦", 200L, 4L, 196L, 200L, true));
        assertTrue(Files.isRegularFile(dir1.resolve("sales-ledger.yml.bak")));

        // Corrupt the main YAML file
        Files.writeString(main1, "entries:\n  - [unclosed\n", StandardCharsets.UTF_8);
        ShopSalesLedger recovered = new ShopSalesLedger(main1.toFile(), logger);
        assertEquals(1, recovered.size(), "should recover record from .bak");
        assertEquals("r1", recovered.all().get(0).id());
        try (var files = Files.list(dir1)) {
            assertTrue(
                    files.anyMatch(p -> p.getFileName().toString().startsWith("sales-ledger.yml.corrupt-")),
                    "corrupt file must be preserved with .corrupt-<ts> suffix");
        }

        // Case 2: Corrupt main with no backup starts empty cleanly and allows new writes
        Path dir2 = temp.resolve("case-no-bak");
        Files.createDirectories(dir2);
        Path main2 = dir2.resolve("sales-ledger.yml");
        Files.writeString(main2, "entries: not-a-list\n", StandardCharsets.UTF_8);
        ShopSalesLedger fresh = new ShopSalesLedger(main2.toFile(), logger);
        assertEquals(0, fresh.size());
        try (var files = Files.list(dir2)) {
            assertTrue(
                    files.anyMatch(p -> p.getFileName().toString().startsWith("sales-ledger.yml.corrupt-")),
                    "structurally invalid ledger must be preserved as .corrupt-<ts>");
        }
        fresh.record(sale("r3", shopId, owner, actor, ShopMode.BUY, "COAL", "石炭", 50L, 1L, 49L, 300L, false));
        assertEquals(1, new ShopSalesLedger(main2.toFile(), logger).size());

        // Case 3: 0-byte truncated file is quarantined
        Path dir3 = temp.resolve("case-empty");
        Files.createDirectories(dir3);
        Path main3 = dir3.resolve("sales-ledger.yml");
        Files.write(main3, new byte[0]);
        ShopSalesLedger afterEmpty = new ShopSalesLedger(main3.toFile(), logger);
        assertEquals(0, afterEmpty.size());
        try (var files = Files.list(dir3)) {
            assertTrue(
                    files.anyMatch(p -> p.getFileName().toString().startsWith("sales-ledger.yml.corrupt-")),
                    "zero-byte ledger must be preserved as .corrupt-<ts>");
        }
    }

    @Test
    void nonMapEntriesInSalesLedgerTriggerCorruptQuarantineAndRecoverFromBak() throws Exception {
        Logger logger = Logger.getLogger("SalesLedgerNonMapTest");
        Path dir = temp.resolve("case-non-map-entries");
        Files.createDirectories(dir);
        Path mainFile = dir.resolve("sales-ledger.yml");
        ShopSalesLedger ledger = new ShopSalesLedger(mainFile.toFile(), logger);
        UUID owner = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        // Two writes populate sales-ledger.yml.bak with r1
        ledger.record(sale("r1", shopId, owner, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 100L, 2L, 98L, 100L, true));
        ledger.record(sale("r2", shopId, owner, actor, ShopMode.SELL, "WHEAT", "小麦", 200L, 4L, 196L, 200L, true));
        assertTrue(Files.isRegularFile(dir.resolve("sales-ledger.yml.bak")));

        // Overwrite main ledger with non-Map list items: entries: ["corrupt", 123]
        Files.writeString(mainFile, "version: 1\nentries: [\"corrupt\", 123]\n", StandardCharsets.UTF_8);
        ShopSalesLedger recovered = new ShopSalesLedger(mainFile.toFile(), logger);
        assertEquals(1, recovered.size(), "non-map entries must quarantine and recover from .bak");
        assertEquals("r1", recovered.all().get(0).id());
        try (var files = Files.list(dir)) {
            assertTrue(
                    files.anyMatch(p -> p.getFileName().toString().startsWith("sales-ledger.yml.corrupt-")),
                    "non-map entries file must be preserved as .corrupt-<ts>");
        }
    }

    @Test
    void shopBrowserFilterAndSortAllCombinationsAndQueries() {
        JaLang.load(
                ShopSalesLedgerAndBrowserTest.class.getResourceAsStream("/lang/ja_jp.json"),
                Logger.getLogger("BrowserFilterSortTest"));

        ShopBrowser.Entry e1 = entry("s1", Material.DIAMOND, ShopMode.SELL, 1_000L, 5, "Alice");
        ShopBrowser.Entry e2 = entry("s2", Material.WHEAT, ShopMode.SELL, 200L, 0, "Bob");
        ShopBrowser.Entry e3 = entry("s3", Material.IRON_INGOT, ShopMode.BUY, 500L, 12, "Alice");
        ShopBrowser.Entry e4 = entry("s4", Material.GOLD_INGOT, ShopMode.BUY, 2_500L, 0, "Carol");
        ShopBrowser.Entry e5 = entry("s5", Material.EMERALD, ShopMode.SELL, 1_000L, 3, "Dave");
        List<ShopBrowser.Entry> all = List.of(e1, e2, e3, e4, e5);

        // Filter modes
        assertEquals(
                List.of(e1, e2, e3, e4, e5),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "", ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e1, e2, e5),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.SELL, ShopBrowser.SortMode.DEFAULT, null, ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e3, e4),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.BUY, ShopBrowser.SortMode.DEFAULT, "   ", ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e1, e3, e5),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.IN_STOCK, ShopBrowser.SortMode.DEFAULT, "", ShopRecord::unitPriceMinor));

        // Sort modes (verifying stability on equal 1_000L prices: e1 stays before e5)
        assertEquals(
                List.of(e2, e3, e1, e5, e4),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.PRICE_ASC, "", ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e4, e1, e5, e3, e2),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.PRICE_DESC, "", ShopRecord::unitPriceMinor));

        // Custom dynamic priceFn (e.g. ORACLE overriding unitPriceMinor)
        Map<UUID, Long> oraclePrices = Map.of(
                e1.shop().shopId(), 9_000L,
                e2.shop().shopId(), 8_000L,
                e3.shop().shopId(), 100L,
                e4.shop().shopId(), 50L,
                e5.shop().shopId(), 5_000L);
        assertEquals(
                List.of(e4, e3, e5, e2, e1),
                ShopBrowser.filterAndSort(
                        all,
                        ShopBrowser.FilterMode.ALL,
                        ShopBrowser.SortMode.PRICE_ASC,
                        "",
                        s -> oraclePrices.getOrDefault(s.shopId(), s.unitPriceMinor())));

        // Query matching: Japanese item name, material name, owner name, mode label
        assertEquals(
                List.of(e1),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "ダイヤ", ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e3),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "iron_ingot", ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e3, e1),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.IN_STOCK, ShopBrowser.SortMode.PRICE_ASC, "alice", ShopRecord::unitPriceMinor));
        assertEquals(
                List.of(e4, e3),
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.PRICE_DESC, "買取", ShopRecord::unitPriceMinor));
        assertTrue(
                ShopBrowser.filterAndSort(all, ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "存在しない商品", ShopRecord::unitPriceMinor)
                        .isEmpty());

        // Null / empty safety
        assertTrue(ShopBrowser.filterAndSort(null, null, null, null, null).isEmpty());
        assertTrue(ShopBrowser.filterAndSort(List.of(), ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.PRICE_ASC, "a", null).isEmpty());
        assertEquals(5, ShopBrowser.filterAndSort(all, null, null, null, null).size());
        assertEquals(ShopBrowser.SortMode.PRICE_ASC, ShopBrowser.SortMode.DEFAULT.next());
        assertEquals(ShopBrowser.SortMode.PRICE_DESC, ShopBrowser.SortMode.PRICE_ASC.next());
        assertEquals(ShopBrowser.SortMode.DEFAULT, ShopBrowser.SortMode.PRICE_DESC.next());
    }

    @Test
    void purchaseServiceFinishRecordsTradeToLedgerAndHelpersWork() {
        Logger logger = Logger.getLogger("PurchaseLedgerHookTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopSalesLedger ledger = new ShopSalesLedger(temp.resolve("sales-ledger.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        CurrencyId currencyId = new CurrencyId("fugu_coin");
        UUID treasury = UUID.fromString(ShopTax.DEFAULT_TREASURY_UUID);
        ShopPurchaseService svc =
                new ShopPurchaseService(
                        null,
                        store,
                        currencyId,
                        0L,
                        pricing,
                        2,
                        50,
                        treasury,
                        logger,
                        Runnable::run,
                        null,
                        ForkJoinPool.commonPool(),
                        java.util.Optional::empty,
                        ledger);

        UUID ownerId = UUID.randomUUID();
        UUID buyerId = UUID.randomUUID();
        ShopRecord shop =
                new ShopRecord(
                        UUID.randomUUID(),
                        ownerId,
                        "ShopOwner",
                        "world",
                        10,
                        64,
                        10,
                        10,
                        64,
                        9,
                        new SimpleItemStack(Material.DIAMOND),
                        10_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false);
        ControlContext ctx = new ControlContext(new DeploymentId("dep-b4b"), 1L);
        SimpleCurrency currency = new SimpleCurrency(Map.of(buyerId, 10_000L, ownerId, 0L, treasury, 0L));
        OperationId netOp =
                currency.holdFundsAsync(
                                new CurrencyService.HoldRequest(
                                        new dev.fugu.contracts.ids.IdempotencyKey("h-net"),
                                        new dev.fugu.contracts.ids.PlayerId(buyerId.toString()),
                                        new dev.fugu.contracts.ids.PlayerId(ownerId.toString()),
                                        Money.ofMinor(currencyId, 9_800L),
                                        ctx,
                                        "test",
                                        java.util.Optional.empty()))
                        .join()
                        .operationId()
                        .get();
        OperationId taxOp =
                currency.holdFundsAsync(
                                new CurrencyService.HoldRequest(
                                        new dev.fugu.contracts.ids.IdempotencyKey("h-tax"),
                                        new dev.fugu.contracts.ids.PlayerId(buyerId.toString()),
                                        new dev.fugu.contracts.ids.PlayerId(treasury.toString()),
                                        Money.ofMinor(currencyId, 200L),
                                        ctx,
                                        "test",
                                        java.util.Optional.empty()))
                        .join()
                        .operationId()
                        .get();
        SettlementGuard guard = new SettlementGuard();
        guard.reserved();

        svc.collectTaxThenCaptureForTest(
                fakePlayer(buyerId, "BuyerOne", new ArrayList<>()),
                shop,
                currency,
                ctx,
                buyerId,
                10_000L,
                200L,
                false,
                netOp,
                taxOp,
                "b4b",
                guard);
        assertEquals(SettlementGuard.Stage.DELIVERED, guard.stage());
        assertEquals(1, ledger.size());
        ShopSalesLedger.SaleRecord rec = ledger.all().get(0);
        assertEquals(ownerId, rec.ownerId());
        assertEquals(buyerId, rec.actorId());
        assertEquals("BuyerOne", rec.actorName());
        assertEquals(ShopMode.BUY, rec.mode());
        assertEquals("DIAMOND", rec.material());
        assertEquals(10_000L, rec.grossMinor());
        assertEquals(200L, rec.taxMinor());
        assertEquals(9_800L, rec.netMinor());
        assertTrue(rec.unreadOffline(), "owner is offline when Bukkit server is absent");

        // Verify pagination, distance, sales formatter, and tab completion helpers
        assertEquals(1, ShopBrowserGui.totalPages(0));
        assertEquals(1, ShopBrowserGui.totalPages(36));
        assertEquals(2, ShopBrowserGui.totalPages(37));
        assertEquals(0, ShopBrowserGui.clampPage(-1, 3));
        assertEquals(2, ShopBrowserGui.clampPage(99, 3));
        assertEquals(5L, ShopBrowserGui.distanceMeters(0, 0, 0, 3, 4, 0));

        List<String> salesLines =
                SignShopPlugin.buildSalesLines(
                        ledger.totalsForOwner(ownerId), ledger.recentForOwner(ownerId, 10), 2);
        assertEquals(2, salesLines.size());
        assertTrue(salesLines.get(0).contains("買取 1件 -100.00 コイン"));
        assertTrue(salesLines.get(1).contains("[買取]"));
        assertTrue(salesLines.get(1).contains("BuyerOne"));

        List<String> rootTabs = SignShopPlugin.tabCompleteArgs(new String[] {""});
        assertTrue(rootTabs.contains("sales"));
        assertTrue(rootTabs.contains("gui"));
        assertTrue(rootTabs.contains("browse"));
        assertEquals(List.of("search", "sales"), SignShopPlugin.tabCompleteArgs(new String[] {"s"}));
        assertEquals(List.of("gui"), SignShopPlugin.tabCompleteArgs(new String[] {"g"}));
    }

    @Test
    void browserGuiListenerCancelsAllClicksAndDragsAndIgnoresOtherInventories() {
        Logger logger = Logger.getLogger("BrowserGuiListenerTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopSalesLedger ledger = new ShopSalesLedger(temp.resolve("sales-ledger.yml").toFile(), logger);
        ShopBrowserGui gui = new ShopBrowserGui(store, pricing, ledger);
        ShopBrowserGuiListener listener = new ShopBrowserGuiListener(null, gui);

        ShopBrowserGui.Holder holder =
                new ShopBrowserGui.Holder(
                        ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "", 0, 1);
        Inventory topGuiInv = fakeInventory(holder, 54);
        Inventory bottomPlayerInv = fakeInventory(null, 36);
        List<String> msgs = new ArrayList<>();
        Player player = fakePlayer(UUID.randomUUID(), "Viewer", msgs);
        InventoryView guiView = fakeInventoryView(player, topGuiInv, bottomPlayerInv);

        // Click inside top GUI (empty shop slot) must be cancelled
        InventoryClickEvent topClick =
                new InventoryClickEvent(
                        guiView,
                        InventoryType.SlotType.CONTAINER,
                        10,
                        ClickType.LEFT,
                        InventoryAction.PICKUP_ALL);
        listener.onClick(topClick);
        assertTrue(topClick.isCancelled(), "top GUI click must be cancelled");

        // Shift-click from player's bottom inventory must ALSO be cancelled
        InventoryClickEvent bottomShiftClick =
                new InventoryClickEvent(
                        guiView,
                        InventoryType.SlotType.CONTAINER,
                        60,
                        ClickType.SHIFT_LEFT,
                        InventoryAction.MOVE_TO_OTHER_INVENTORY);
        listener.onClick(bottomShiftClick);
        assertTrue(bottomShiftClick.isCancelled(), "bottom shift-click must be cancelled");

        // Drag inside GUI must be cancelled
        InventoryDragEvent drag =
                new InventoryDragEvent(
                        guiView,
                        null,
                        new SimpleItemStack(Material.DIAMOND),
                        false,
                        Map.of(10, new SimpleItemStack(Material.DIAMOND)));
        listener.onDrag(drag);
        assertTrue(drag.isCancelled(), "GUI drag must be cancelled");

        // Unrelated inventory must NOT be cancelled
        Inventory otherInv = fakeInventory(null, 27);
        InventoryView otherView = fakeInventoryView(player, otherInv, bottomPlayerInv);
        InventoryClickEvent otherClick =
                new InventoryClickEvent(
                        otherView,
                        InventoryType.SlotType.CONTAINER,
                        0,
                        ClickType.LEFT,
                        InventoryAction.PICKUP_ALL);
        listener.onClick(otherClick);
        assertFalse(otherClick.isCancelled(), "non-browser inventory click must not be touched");
    }

    @Test
    void browserGuiListenerCancelsNonLeftRightClicksWithoutInvokingOpenOrClose() {
        Logger logger = Logger.getLogger("BrowserGuiClickFilterTest");
        ShopStore store = new ShopStore(temp.resolve("shops-filter.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopSalesLedger ledger = new ShopSalesLedger(temp.resolve("sales-filter.yml").toFile(), logger);
        ShopBrowserGui gui = new ShopBrowserGui(store, pricing, ledger);
        ShopBrowserGuiListener listener = new ShopBrowserGuiListener(null, gui);

        ShopBrowserGui.Holder holder =
                new ShopBrowserGui.Holder(
                        ShopBrowser.FilterMode.ALL, ShopBrowser.SortMode.DEFAULT, "ダイヤ", 1, 3);
        holder.slotShops.put(10, entry("s1", Material.DIAMOND, ShopMode.SELL, 1_000L, 5, "Alice"));
        Inventory topGuiInv = fakeInventory(holder, 54);
        Inventory bottomPlayerInv = fakeInventory(null, 36);

        List<String> msgs = new ArrayList<>();
        AtomicInteger closeCount = new AtomicInteger();
        AtomicInteger openCount = new AtomicInteger();
        AtomicInteger soundCount = new AtomicInteger();
        Player player =
                fakePlayer(
                        UUID.randomUUID(),
                        "ClickTester",
                        msgs,
                        closeCount,
                        openCount,
                        soundCount);
        InventoryView guiView = fakeInventoryView(player, topGuiInv, bottomPlayerInv);

        int[] targetSlots = {
            ShopBrowserGui.SLOT_FILTER_ALL,
            ShopBrowserGui.SLOT_SORT,
            ShopBrowserGui.SLOT_MY_SALES,
            ShopBrowserGui.SLOT_CLOSE,
            ShopBrowserGui.SLOT_PREV,
            ShopBrowserGui.SLOT_NEXT,
            ShopBrowserGui.SLOT_SEARCH_BADGE,
            10
        };
        List<ClickType> blockedClicks =
                List.of(
                        ClickType.NUMBER_KEY,
                        ClickType.SWAP_OFFHAND,
                        ClickType.DROP,
                        ClickType.DOUBLE_CLICK);

        for (ClickType clickType : blockedClicks) {
            for (int slot : targetSlots) {
                InventoryClickEvent ev =
                        new InventoryClickEvent(
                                guiView,
                                InventoryType.SlotType.CONTAINER,
                                slot,
                                clickType,
                                InventoryAction.NOTHING);
                listener.onClick(ev);
                assertTrue(
                        ev.isCancelled(),
                        () -> clickType + " on slot " + slot + " must be cancelled");
            }
        }
        assertEquals(0, closeCount.get(), "blocked click types must not invoke closeInventory");
        assertEquals(0, openCount.get(), "blocked click types must not invoke openInventory");
        assertEquals(0, soundCount.get(), "blocked click types must not play click sound");
        assertTrue(msgs.isEmpty(), "blocked click types must not send shop click messages");

        // Allowed LEFT and RIGHT clicks on SLOT_CLOSE still cancel and close directly when plugin == null
        InventoryClickEvent leftClose =
                new InventoryClickEvent(
                        guiView,
                        InventoryType.SlotType.CONTAINER,
                        ShopBrowserGui.SLOT_CLOSE,
                        ClickType.LEFT,
                        InventoryAction.PICKUP_ALL);
        listener.onClick(leftClose);
        assertTrue(leftClose.isCancelled());
        assertEquals(1, closeCount.get());

        InventoryClickEvent rightClose =
                new InventoryClickEvent(
                        guiView,
                        InventoryType.SlotType.CONTAINER,
                        ShopBrowserGui.SLOT_CLOSE,
                        ClickType.RIGHT,
                        InventoryAction.PICKUP_HALF);
        listener.onClick(rightClose);
        assertTrue(rightClose.isCancelled());
        assertEquals(2, closeCount.get());
    }

    @Test
    void hasUnreadOfflinePeeksWithoutConsuming() {
        Logger logger = Logger.getLogger("SalesLedgerPeekTest");
        Path file = temp.resolve("sales-ledger-peek.yml");
        ShopSalesLedger ledger = new ShopSalesLedger(file.toFile(), logger);
        UUID ownerA = UUID.randomUUID();
        UUID ownerB = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();

        assertFalse(ledger.hasUnreadOffline(ownerA));
        assertFalse(ledger.hasUnreadOffline(null));

        ledger.record(sale("p1", shopId, ownerA, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 100L, 2L, 98L, 1_000L, true));
        ledger.record(sale("p2", shopId, ownerA, actor, ShopMode.SELL, "WHEAT", "小麦", 200L, 4L, 196L, 2_000L, false));
        ledger.record(sale("p3", shopId, ownerB, actor, ShopMode.SELL, "GOLD_INGOT", "金インゴット", 300L, 6L, 294L, 3_000L, true));

        assertTrue(ledger.hasUnreadOffline(ownerA));
        assertTrue(ledger.hasUnreadOffline(ownerA), "peek must be repeatable");
        assertTrue(ledger.hasUnreadOffline(ownerB));
        assertFalse(ledger.hasUnreadOffline(UUID.randomUUID()));
        assertFalse(ledger.hasUnreadOffline(null));

        // Peek left the persisted unread flag untouched.
        ShopSalesLedger reloaded = new ShopSalesLedger(file.toFile(), logger);
        assertTrue(reloaded.hasUnreadOffline(ownerA));

        // Existing consume behaviour is unchanged: only the unread record counts, exactly once.
        assertEquals(1, reloaded.consumeOfflineSummary(ownerA).totalTrades());
        assertFalse(reloaded.hasUnreadOffline(ownerA));
        assertTrue(reloaded.hasUnreadOffline(ownerB), "other owners stay untouched");
        assertEquals(0, reloaded.consumeOfflineSummary(ownerA).totalTrades());
    }

    @Test
    void salesProbePeeksThenConsumesOnceForDigest() {
        Logger logger = Logger.getLogger("SalesProbeTest");
        ShopSalesLedger ledger =
                new ShopSalesLedger(temp.resolve("sales-probe.yml").toFile(), logger);
        UUID owner = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        ledger.record(sale("d1", shopId, owner, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 100L, 2L, 98L, 1_000L, true));
        ledger.record(sale("d2", shopId, owner, actor, ShopMode.BUY, "IRON_INGOT", "鉄インゴット", 200L, 4L, 196L, 2_000L, true));
        ledger.record(sale("d3", shopId, owner, actor, ShopMode.SELL, "WHEAT", "小麦", 300L, 6L, 294L, 3_000L, false));

        var probe = SignShopPlugin.salesProbe(ledger);
        assertTrue(probe.hasUnreadOfflineSales(owner));
        assertTrue(probe.hasUnreadOfflineSales(owner), "peek must not consume");
        assertFalse(probe.hasUnreadOfflineSales(UUID.randomUUID()));
        assertFalse(probe.hasUnreadOfflineSales(null));
        assertEquals(0, probe.consumeUnreadForDigest(null));

        assertEquals(2, probe.consumeUnreadForDigest(owner));
        assertFalse(probe.hasUnreadOfflineSales(owner));
        assertEquals(0, probe.consumeUnreadForDigest(owner), "second consume is a no-op");

        var emptyProbe = SignShopPlugin.salesProbe(null);
        assertFalse(emptyProbe.hasUnreadOfflineSales(owner));
        assertEquals(0, emptyProbe.consumeUnreadForDigest(owner));
    }

    @Test
    void joinDigestGateSkipsOfflineSendAndConsumeButKeepsSoldOut() {
        Logger logger = Logger.getLogger("ShopNotifierDigestGateTest");
        ShopSalesLedger ledger =
                new ShopSalesLedger(temp.resolve("sales-notifier-gate.yml").toFile(), logger);
        UUID owner = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID shopId = UUID.randomUUID();
        ledger.record(sale("n1", shopId, owner, actor, ShopMode.SELL, "DIAMOND", "ダイヤモンド", 1_000L, 20L, 980L, 1_000L, true));

        ShopStore store = new ShopStore(temp.resolve("shops-notifier-gate.yml").toFile(), logger);
        ShopRecord soldOut =
                new ShopRecord(
                        shopId,
                        owner,
                        "Owner",
                        "world",
                        10,
                        64,
                        10,
                        10,
                        64,
                        9,
                        null,
                        1_000L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        true);
        store.indexForTest(soldOut);

        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopNotifier notifier = new ShopNotifier(null, store, ledger, pricing);
        List<String> msgs = new ArrayList<>();
        Player player = fakePlayer(owner, "Owner", msgs);

        // Suppressed (6h+ digest owns the join): sold-out still notified, offline summary
        // neither sent nor consumed.
        notifier.setJoinDigestGateForTest(id -> owner.equals(id));
        notifier.onJoin(new PlayerJoinEvent(player, Component.empty()));
        assertEquals(1, msgs.size(), "only the sold-out notice expected: " + msgs);
        assertTrue(msgs.get(0).contains("売り切れ"), msgs.get(0));
        assertTrue(ledger.hasUnreadOffline(owner), "suppressed join must not consume unread sales");

        // Gate clears (or is absent): the legacy offline summary flows and consumes once.
        msgs.clear();
        notifier.setJoinDigestGateForTest(null);
        notifier.onJoin(new PlayerJoinEvent(player, Component.empty()));
        assertEquals(1, msgs.size(), "only the offline summary expected: " + msgs);
        assertTrue(msgs.get(0).contains("不在中の看板店取引:"), msgs.get(0));
        assertFalse(ledger.hasUnreadOffline(owner));
    }

    private static ShopSalesLedger.SaleRecord sale(
            String id,
            UUID shopId,
            UUID ownerId,
            UUID actorId,
            ShopMode mode,
            String material,
            String itemNameJa,
            long gross,
            long tax,
            long net,
            long ts,
            boolean unread) {
        return new ShopSalesLedger.SaleRecord(
                id,
                shopId,
                ownerId,
                "Owner",
                actorId,
                "Actor",
                mode,
                material,
                itemNameJa,
                1,
                gross,
                tax,
                net,
                ts,
                unread);
    }

    private static ShopBrowser.Entry entry(
            String label,
            Material material,
            ShopMode mode,
            long priceMinor,
            int stock,
            String ownerName) {
        ShopRecord rec =
                new ShopRecord(
                        UUID.nameUUIDFromBytes(label.getBytes(StandardCharsets.UTF_8)),
                        UUID.randomUUID(),
                        ownerName,
                        "world",
                        10,
                        64,
                        10,
                        10,
                        64,
                        9,
                        new SimpleItemStack(material),
                        priceMinor,
                        mode,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false);
        return new ShopBrowser.Entry(rec, stock);
    }

    private static Player fakePlayer(UUID id, String name, List<String> messages) {
        return fakePlayer(id, name, messages, null, null, null);
    }

    private static Player fakePlayer(
            UUID id,
            String name,
            List<String> messages,
            AtomicInteger closeCount,
            AtomicInteger openCount,
            AtomicInteger soundCount) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getName" -> name;
                                    case "isOnline" -> true;
                                    case "isDead" -> false;
                                    case "closeInventory" -> {
                                        if (closeCount != null) {
                                            closeCount.incrementAndGet();
                                        }
                                        yield null;
                                    }
                                    case "openInventory" -> {
                                        if (openCount != null) {
                                            openCount.incrementAndGet();
                                        }
                                        yield null;
                                    }
                                    case "playSound" -> {
                                        if (soundCount != null) {
                                            soundCount.incrementAndGet();
                                        }
                                        yield null;
                                    }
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

    private static Inventory fakeInventory(InventoryHolder holder, int size) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getHolder" -> holder;
                                    case "getSize" -> size;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> System.identityHashCode(proxy);
                                    default -> {
                                        Class<?> ret = method.getReturnType();
                                        if (ret == boolean.class) yield false;
                                        if (ret == int.class) yield 0;
                                        if (ret == long.class) yield 0L;
                                        yield null;
                                    }
                                });
    }

    private static InventoryView fakeInventoryView(
            Player player, Inventory top, Inventory bottom) {
        return (InventoryView)
                Proxy.newProxyInstance(
                        InventoryView.class.getClassLoader(),
                        new Class<?>[] {InventoryView.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getTopInventory" -> top;
                                    case "getBottomInventory" -> bottom;
                                    case "getPlayer" -> player;
                                    case "getInventory" -> {
                                        int raw = ((Number) args[0]).intValue();
                                        yield raw < top.getSize() ? top : bottom;
                                    }
                                    case "convertSlot" -> {
                                        int raw = ((Number) args[0]).intValue();
                                        yield raw < top.getSize() ? raw : raw - top.getSize();
                                    }
                                    case "countSlots" -> top.getSize() + bottom.getSize();
                                    default -> {
                                        Class<?> ret = method.getReturnType();
                                        if (ret == boolean.class) yield false;
                                        if (ret == int.class) yield 0;
                                        if (ret == long.class) yield 0L;
                                        yield null;
                                    }
                                });
    }

    private static final class SimpleItemStack extends ItemStack {
        private final Material type;
        private int amount = 1;

        SimpleItemStack(Material type) {
            this.type = type;
        }

        @Override
        public Material getType() {
            return type;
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
            return false;
        }

        @Override
        public ItemMeta getItemMeta() {
            return null;
        }

        @Override
        public ItemStack clone() {
            return new SimpleItemStack(type);
        }
    }

    private static final class SimpleCurrency implements CurrencyService {
        record HoldRec(UUID buyer, UUID seller, long amount) {}

        private final Map<UUID, Long> balances = new HashMap<>();
        private final Map<String, HoldRec> holds = new HashMap<>();
        private final AtomicInteger seq = new AtomicInteger(1);

        SimpleCurrency(Map<UUID, Long> initial) {
            balances.putAll(initial);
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
            holds.put(op.value(), new HoldRec(buyer, seller, amt));
            return CompletableFuture.completedFuture(PostingResult.held(op, false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            HoldRec rec = holds.remove(request.holdOperationId().value());
            if (rec == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.merge(rec.seller(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.committed(request.holdOperationId(), false));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            HoldRec rec = holds.remove(request.holdOperationId().value());
            if (rec == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.merge(rec.buyer(), rec.amount(), Long::sum);
            return CompletableFuture.completedFuture(PostingResult.released(request.holdOperationId(), false));
        }
    }
}

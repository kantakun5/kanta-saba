package dev.fugu.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuctionHouseTest {
    @TempDir Path temp;

    private static final CurrencyId CURRENCY = new CurrencyId("fugu_coin");
    private static final ControlContext CTX = new ControlContext(new DeploymentId("dep-ah"), 1L);
    private static final UUID TREASURY = UUID.fromString(TaxSplit.DEFAULT_TREASURY_UUID);

    @Test
    void sqliteWalCrudReopenIntegrityAndCloseGuard() throws Exception {
        Path dbPath = temp.resolve("auction-house.db");
        UUID seller = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        String id1 = "aaaa1111-1111-4111-8111-111111111111";
        String id2 = "aaaa2222-2222-4222-8222-222222222222";
        String id3 = "bbbb3333-3333-4333-8333-333333333333";

        try (AuctionHouseStore store = new AuctionHouseStore(dbPath)) {
            assertTrue(store.integrityCheck());
            assertFalse(store.isClosed());
            store.insertListing(sampleListing(id1, seller, "Alice", "DIAMOND_SWORD", "最強の剣", "WEAPON", 1_000L, 5_000L, 10_000L, 50_000L));
            store.insertListing(sampleListing(id2, seller, "Alice", "ENCHANTED_BOOK", "修繕の本", "BOOK", 2_000L, 0L, 20_000L, 40_000L));
            store.insertListing(sampleListing(id3, buyer, "Bob", "DIAMOND", "Diamond", "MATERIAL", 500L, 1_500L, 30_000L, 60_000L));

            assertEquals(3, store.countActiveTotal());
            assertEquals(2, store.countActiveBySeller(seller));
            assertEquals(1, store.countActiveBySeller(buyer));

            // Exact, unique prefix, and ambiguous prefix lookups
            assertNotNull(store.findByIdOrPrefix(id1).listing());
            assertEquals(id3, store.findByIdOrPrefix("bbbb").listing().id());
            assertTrue(store.findByIdOrPrefix("aaaa").ambiguous());
            assertNull(store.findByIdOrPrefix("aaa").listing());

            // CAS bid update
            assertTrue(store.updateBid(id1, 0, 1_500L, buyer, "Bob", "net-1", "tax-1", 0, 50_000L));
            assertFalse(store.updateBid(id1, 0, 2_000L, buyer, "Bob", "net-2", "tax-2", 0, 50_000L));
            AuctionHouseStore.Listing bidUpdated = store.findById(id1);
            assertEquals(1, bidUpdated.bidCount());
            assertEquals(1_500L, bidUpdated.currentBidMinor());
            assertEquals("net-1", bidUpdated.netHoldOp());

            // Cannot cancel or expire once bid exists
            assertFalse(store.markCancelled(id1, 35_000L));
            assertFalse(store.markExpired(id1, 55_000L));

            // Can cancel unbid listing
            assertTrue(store.markCancelled(id3, 35_000L));
            assertEquals(AuctionHouseStore.STATUS_CANCELLED, store.findById(id3).status());
            assertEquals(2, store.countActiveTotal());

            // Expired query
            List<AuctionHouseStore.Listing> expiredAt45 = store.findExpiredActive(45_000L);
            assertEquals(1, expiredAt45.size());
            assertEquals(id2, expiredAt45.get(0).id());
            assertTrue(store.markExpired(id2, 45_000L));
            assertEquals(AuctionHouseStore.STATUS_EXPIRED, store.findById(id2).status());

            // Atomic markSoldWithHistory
            assertTrue(store.markSoldWithHistory(bidUpdated, buyer, "Bob", 5_000L, 250L, 4_750L, true, 46_000L));
            assertFalse(store.markSoldWithHistory(bidUpdated, buyer, "Bob", 5_000L, 250L, 4_750L, true, 46_000L));
            AuctionHouseStore.Listing sold = store.findById(id1);
            assertEquals(AuctionHouseStore.STATUS_SOLD, sold.status());
            assertNull(sold.netHoldOp());
            assertNull(sold.taxHoldOp());

            List<AuctionHouseStore.HistoryEntry> hist = store.listRecentHistory(50);
            assertEquals(1, hist.size());
            assertEquals(5_000L, hist.get(0).priceMinor());
            assertTrue(hist.get(0).buyout());
        }

        // Reopen and verify persistence + close guard
        AuctionHouseStore reopened = new AuctionHouseStore(dbPath);
        assertTrue(reopened.integrityCheck());
        assertEquals(AuctionHouseStore.STATUS_SOLD, reopened.findById(id1).status());
        assertEquals(AuctionHouseStore.STATUS_EXPIRED, reopened.findById(id2).status());
        assertEquals(AuctionHouseStore.STATUS_CANCELLED, reopened.findById(id3).status());
        assertEquals(1, reopened.listRecentHistory(50).size());

        reopened.close();
        assertTrue(reopened.isClosed());
        assertFalse(reopened.integrityCheck());
        assertThrows(IOException.class, reopened::listActive);

        // Corrupt DB file rejected on open
        Path corrupt = temp.resolve("corrupt.db");
        Files.writeString(corrupt, "not a valid sqlite file at all!");
        assertThrows(IOException.class, () -> new AuctionHouseStore(corrupt));
    }

    @Test
    void historyLimitCapsAtFiftyAndOrdersNewestFirst() throws Exception {
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("hist.db"))) {
            UUID s = UUID.randomUUID();
            UUID b = UUID.randomUUID();
            for (int i = 1; i <= 60; i++) {
                store.insertHistory(
                        new AuctionHouseStore.HistoryEntry(
                                0L,
                                "list-" + i,
                                s,
                                "Seller",
                                b,
                                "Buyer",
                                "DIAMOND",
                                "Item-" + i,
                                1,
                                i * 100L,
                                5L,
                                i * 100L - 5L,
                                i % 2 == 0,
                                1_000L + i));
            }
            List<AuctionHouseStore.HistoryEntry> recent = store.listRecentHistory(999);
            assertEquals(50, recent.size());
            assertEquals("Item-60", recent.get(0).displayName());
            assertEquals("Item-11", recent.get(49).displayName());
        }
    }

    @Test
    void minNextBidAndAntiSnipeMath() {
        // First bid is always startMinor
        assertEquals(1_000L, AuctionHouseService.minNextBidMinor(1_000L, 0L, 0, 500, 2));
        // Small bid: 5% of 100 = 5 < pow10(2)=100 -> +100
        assertEquals(200L, AuctionHouseService.minNextBidMinor(100L, 100L, 1, 500, 2));
        // Large bid: 5% of 100_000 = 5_000 -> 105_000
        assertEquals(105_000L, AuctionHouseService.minNextBidMinor(1_000L, 100_000L, 2, 500, 2));
        // Ceil rounding: 10_001 * 500 / 10_000 = 500.05 -> ceil 501 -> 10_502
        assertEquals(10_502L, AuctionHouseService.minNextBidMinor(1_000L, 10_001L, 1, 500, 2));
        // Default 4-arg overload (scale 2)
        assertEquals(105_000L, AuctionHouseService.minNextBidMinor(1_000L, 100_000L, 1, 500));
        // Overflow guard
        assertEquals(Long.MAX_VALUE, AuctionHouseService.minNextBidMinor(100L, Long.MAX_VALUE - 50L, 1, 500, 2));

        // Anti-snipe
        long end = 100_000L;
        // Outside 60s window
        assertEquals(100_000L, AuctionHouseService.antiSnipeEndMs(end, 39_999L, 60_000L, 60_000L, 0, 5));
        // Inside 60s window
        assertEquals(160_000L, AuctionHouseService.antiSnipeEndMs(end, 40_000L, 60_000L, 60_000L, 0, 5));
        // At maxExtensions cap -> no extension
        assertEquals(100_000L, AuctionHouseService.antiSnipeEndMs(end, 90_000L, 60_000L, 60_000L, 5, 5));
        // Already expired -> no extension
        assertEquals(100_000L, AuctionHouseService.antiSnipeEndMs(end, 100_000L, 60_000L, 60_000L, 0, 5));
    }

    @Test
    void itemBanRulesEnchantsAffixesAndCategories() {
        // Categories
        assertEquals(AuctionHouseItemInspector.Category.WEAPON, AuctionHouseItemInspector.classifyMaterial("NETHERITE_SWORD"));
        assertEquals(AuctionHouseItemInspector.Category.WEAPON, AuctionHouseItemInspector.classifyMaterial("MACE"));
        assertEquals(AuctionHouseItemInspector.Category.ARMOR, AuctionHouseItemInspector.classifyMaterial("DIAMOND_CHESTPLATE"));
        assertEquals(AuctionHouseItemInspector.Category.ARMOR, AuctionHouseItemInspector.classifyMaterial("ELYTRA"));
        assertEquals(AuctionHouseItemInspector.Category.TOOL, AuctionHouseItemInspector.classifyMaterial("NETHERITE_PICKAXE"));
        assertEquals(AuctionHouseItemInspector.Category.BOOK, AuctionHouseItemInspector.classifyMaterial("ENCHANTED_BOOK"));
        assertEquals(AuctionHouseItemInspector.Category.MATERIAL, AuctionHouseItemInspector.classifyMaterial("DIAMOND"));
        assertEquals(AuctionHouseItemInspector.Category.MATERIAL, AuctionHouseItemInspector.classifyMaterial("GOLD_INGOT"));
        assertEquals(AuctionHouseItemInspector.Category.OTHER, AuctionHouseItemInspector.classifyMaterial("COOKED_BEEF"));

        // AIR / empty rejected
        assertNotNull(AuctionHouseItemInspector.rejectListingParts("AIR", 1, false, false, false, Map.of(), null));
        assertNotNull(AuctionHouseItemInspector.rejectListingParts("DIAMOND", 0, false, false, false, Map.of(), null));

        // Bags & shulkers/bundles
        assertNotNull(AuctionHouseItemInspector.rejectListingParts("BUNDLE", 1, true, true, false, Map.of(), null));
        assertNull(AuctionHouseItemInspector.rejectListingParts("BUNDLE", 1, true, false, false, Map.of(), null));
        assertNotNull(AuctionHouseItemInspector.rejectListingParts("BLUE_SHULKER_BOX", 1, false, false, true, Map.of(), null));
        assertNull(AuctionHouseItemInspector.rejectListingParts("BLUE_SHULKER_BOX", 1, false, false, false, Map.of(), null));
        assertNotNull(AuctionHouseItemInspector.rejectListingParts("BUNDLE", 1, false, false, true, Map.of(), null));

        // Binding curse (vanilla, per-enchant true PDC, legacy PDC)
        assertNotNull(AuctionHouseItemInspector.rejectListingParts("DIAMOND_HELMET", 1, false, false, false, Map.of("binding_curse", 1), null));
        assertNotNull(
                AuctionHouseItemInspector.rejectListingParts(
                        "DIAMOND_HELMET",
                        1,
                        false,
                        false,
                        false,
                        Map.of(),
                        fakePdc(Map.of(NamespacedKey.fromString("fugu:enchant_true_binding_curse"), 1))));
        Map<NamespacedKey, Object> legacyBinding = new LinkedHashMap<>();
        legacyBinding.put(NamespacedKey.fromString("fugu:enchant_true_key"), "minecraft:binding_curse");
        legacyBinding.put(NamespacedKey.fromString("fugu:enchant_true_level"), 1);
        assertNotNull(
                AuctionHouseItemInspector.rejectListingParts(
                        "DIAMOND_HELMET", 1, false, false, false, Map.of(), fakePdc(legacyBinding)));

        // Vanishing curse is allowed to list, flagged as cursed, and triggers 2-click buyout confirm
        assertNull(AuctionHouseItemInspector.rejectListingParts("DIAMOND_SWORD", 1, false, false, false, Map.of("vanishing_curse", 1), null));
        assertTrue(AuctionHouseItemInspector.hasAnyCurse(Map.of("vanishing_curse", 1), null));
        assertTrue(AuctionHouseGuiListener.needsBuyoutConfirm(1_000L, true, 500_000L));
        assertFalse(AuctionHouseGuiListener.needsBuyoutConfirm(499_999L, false, 500_000L));
        assertTrue(AuctionHouseGuiListener.needsBuyoutConfirm(500_000L, false, 500_000L));
        assertFalse(AuctionHouseGuiListener.needsBuyoutConfirm(0L, true, 500_000L));

        // Blocked PDC keys
        for (String blocked :
                List.of(
                        "fugu_raid:raid_loot",
                        "fugu_raid:raid_run_id",
                        "fugu_raid:raid_key_tier",
                        "fugu_raid:sealed_skill_tier",
                        "fugu:gacha_ticket_rarity",
                        "fugucombat:training_dummy_item")) {
            assertNotNull(
                    AuctionHouseItemInspector.rejectListingParts(
                            "PAPER",
                            1,
                            false,
                            false,
                            false,
                            Map.of(),
                            fakePdc(Map.of(NamespacedKey.fromString(blocked), (byte) 1))),
                    "expected reject for " + blocked);
        }

        // Enchant summary + Craft affix summary
        Map<NamespacedKey, Object> richPdc = new LinkedHashMap<>();
        richPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        richPdc.put(NamespacedKey.fromString("fugucrafting:affix_rarity"), "epic");
        richPdc.put(NamespacedKey.fromString("fugucrafting:affix_body"), "attack=15,crit=8");
        AuctionHouseItemInspector.InspectedItem inspected =
                AuctionHouseItemInspector.inspectParts(
                        "NETHERITE_SWORD",
                        "神剣ムラマサ",
                        1,
                        Map.of("minecraft:sharpness", 255, "minecraft:unbreaking", 3),
                        fakePdc(richPdc));
        assertEquals(AuctionHouseItemInspector.Category.WEAPON, inspected.category());
        assertTrue(inspected.enchantSummary().contains("ダメージ増加 Lv2048"));
        assertTrue(inspected.enchantSummary().contains("耐久力 Lv3"));
        assertEquals("[エピック] 攻撃+15% / 会心+8%", inspected.affixSummary());
        assertFalse(inspected.cursed());
    }

    @Test
    void bossLifePdcNamespaceIsBlockedFromListing() {
        assertEquals("fugu_bosslife", BossResidueCatalog.PDC_NAMESPACE);
        String ns = BossResidueCatalog.PDC_NAMESPACE + ":";
        assertNull(AuctionHouseItemInspector.blockedPdcReason(null));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(fakePdc(Map.of())));

        Map<String, Object> bossCases = new LinkedHashMap<>();
        bossCases.put(ns + BossResidueCatalog.PDC_RESIDUE_ID, "nikillum_blade_residue");
        bossCases.put(ns + BossResidueCatalog.PDC_REFINED_ID, "nikillum_refined");
        bossCases.put(ns + BossResidueCatalog.PDC_BOSS_ONLY, (byte) 1);
        bossCases.put(ns + BossResidueCatalog.PDC_BOSS_ID, "nikillum");
        bossCases.put(ns + BossResidueCatalog.PDC_TIER, 2);
        // Namespace-unit rule: future processed items in the same namespace are covered.
        bossCases.put("fugu_bosslife:future_processed_id", "boss_dish");
        // Value type changes must NOT bypass protection.
        bossCases.put("fugu_bosslife:residue_id", 42);
        for (Map.Entry<String, Object> e : bossCases.entrySet()) {
            PersistentDataContainerView pdc =
                    fakePdc(Map.of(NamespacedKey.fromString(e.getKey()), e.getValue()));
            assertEquals(
                    "ボス残滓は出品できません",
                    AuctionHouseItemInspector.blockedPdcReason(pdc),
                    "expected boss-life block for " + e.getKey());
            assertEquals(
                    "ボス残滓は出品できません",
                    AuctionHouseItemInspector.rejectListingParts(
                            "PAPER", 1, false, false, false, Map.of(), pdc),
                    "expected boss-life listing reject for " + e.getKey());
        }
    }

    @Test
    void bossLifeProtectionLeavesPlainAndOtherNamespaceItemsListable() {
        assertNull(AuctionHouseItemInspector.blockedPdcReason(fakePdc(Map.of())));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1))));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(NamespacedKey.fromString("fugu_bosslife_other:residue_id"), "x"))));
        assertNull(AuctionHouseItemInspector.blockedPdcReason(
                fakePdc(Map.of(NamespacedKey.fromString("fugu:residue_id"), "x"))));
        assertNull(AuctionHouseItemInspector.rejectListingParts(
                "PAPER",
                1,
                false,
                false,
                false,
                Map.of(),
                fakePdc(Map.of(NamespacedKey.fromString("fugu_bosslife_other:residue_id"), "x"))));
        assertNull(AuctionHouseItemInspector.rejectListingParts(
                "PAPER",
                1,
                false,
                false,
                false,
                Map.of(),
                fakePdc(Map.of(NamespacedKey.fromString("fugu:residue_id"), "x"))));

        PersistentDataContainerView nullKeysPdc =
                (PersistentDataContainerView)
                        Proxy.newProxyInstance(
                                PersistentDataContainerView.class.getClassLoader(),
                                new Class<?>[] {PersistentDataContainerView.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "has" -> false;
                                            case "get" -> null;
                                            case "getKeys" -> null;
                                            case "isEmpty" -> true;
                                            default -> false;
                                        });
        assertNull(AuctionHouseItemInspector.blockedPdcReason(nullKeysPdc));

        // Existing blocked reasons are unchanged.
        assertEquals(
                "レイド未脱出アイテムは出品できません",
                AuctionHouseItemInspector.blockedPdcReason(
                        fakePdc(Map.of(NamespacedKey.fromString("fugu_raid:raid_loot"), (byte) 1))));
        assertEquals(
                "スキル封印書は出品できません",
                AuctionHouseItemInspector.blockedPdcReason(
                        fakePdc(Map.of(
                                NamespacedKey.fromString("fugu_raid:sealed_skill_tier"), 1))));
        assertEquals(
                "ガチャチケットは出品できません",
                AuctionHouseItemInspector.blockedPdcReason(
                        fakePdc(Map.of(
                                NamespacedKey.fromString("fugu:gacha_ticket_rarity"), (byte) 1))));
        assertEquals(
                "トレーニングダミーは出品できません",
                AuctionHouseItemInspector.blockedPdcReason(
                        fakePdc(Map.of(
                                NamespacedKey.fromString("fugucombat:training_dummy_item"), (byte) 1))));
    }

    @Test
    void liveSellRejectsBossResidueAndBlockedPdcButAcceptsPlainItem() {
        Logger logger = Logger.getLogger("AuctionLiveSellGuardTest");
        FakeCurrency currency = new FakeCurrency();
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        AuctionService live =
                new AuctionService(
                        null,
                        economy,
                        new AuctionStore(temp.toFile(), logger),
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
                        Runnable::run,
                        Runnable::run);
        live.setRecoveredForTest(true);
        UUID seller = UUID.randomUUID();

        // Boss residue must be rejected on the live sell() path and stay in hand.
        List<String> bossMsgs = new ArrayList<>();
        AtomicReference<ItemStack> bossHand =
                new AtomicReference<>(
                        fakeStackWithPdc(
                                Material.PAPER,
                                1,
                                Map.of(
                                        NamespacedKey.fromString("fugu_bosslife:residue_id"),
                                        "nikillum_blade_residue")));
        live.sell(fakePlayerWithHand(seller, "Seller", bossHand, bossMsgs), "100");
        assertTrue(
                bossMsgs.stream().anyMatch(m -> m.contains("ボス残滓は出品できません")), bossMsgs.toString());
        assertNull(live.lotForTest());
        assertNotNull(bossHand.get(), "rejected boss residue must stay in hand");

        // Existing blocked PDC items are rejected by the same common guard on sell().
        List<String> raidMsgs = new ArrayList<>();
        AtomicReference<ItemStack> raidHand =
                new AtomicReference<>(
                        fakeStackWithPdc(
                                Material.PAPER,
                                1,
                                Map.of(NamespacedKey.fromString("fugu_raid:raid_loot"), (byte) 1)));
        live.sell(fakePlayerWithHand(seller, "Seller", raidHand, raidMsgs), "100");
        assertTrue(
                raidMsgs.stream().anyMatch(m -> m.contains("レイド未脱出アイテムは出品できません")),
                raidMsgs.toString());
        assertNull(live.lotForTest());
        assertNotNull(raidHand.get(), "rejected raid loot must stay in hand");

        List<String> sealedMsgs = new ArrayList<>();
        AtomicReference<ItemStack> sealedHand =
                new AtomicReference<>(
                        fakeStackWithPdc(
                                Material.PAPER,
                                1,
                                Map.of(NamespacedKey.fromString("fugu_raid:sealed_skill_tier"), 2)));
        live.sell(fakePlayerWithHand(seller, "Seller", sealedHand, sealedMsgs), "100");
        assertTrue(
                sealedMsgs.stream().anyMatch(m -> m.contains("スキル封印書は出品できません")),
                sealedMsgs.toString());
        assertNull(live.lotForTest());
        assertNotNull(sealedHand.get(), "rejected sealed skill scroll must stay in hand");

        // Plain item without PDC is listed exactly as before.
        List<String> plainMsgs = new ArrayList<>();
        AtomicReference<ItemStack> plainHand =
                new AtomicReference<>(fakeSerializableStack(Material.DIAMOND, 1));
        live.sell(fakePlayerWithHand(seller, "Seller", plainHand, plainMsgs), "100");
        assertNotNull(live.lotForTest(), "plain item must be listed on the live path: " + plainMsgs);
        assertEquals(AuctionLot.Phase.ANNOUNCE, live.lotForTest().phase);
        assertEquals(seller, live.lotForTest().sellerId);
        assertEquals(10_000L, live.lotForTest().minMinor);
        assertNull(plainHand.get(), "listed plain item must leave the hand");
    }

    @Test
    void b257RejectListingFailClosedAndStateChangeRejudgement() {
        // Decidable states behave exactly as before.
        assertNull(AuctionHouseItemInspector.rejectListingFailClosed(
                fakeSerializableStack(Material.DIAMOND, 1)));
        assertEquals(
                "レイド未脱出アイテムは出品できません",
                AuctionHouseItemInspector.rejectListingFailClosed(fakeStackWithPdc(
                        Material.PAPER, 1,
                        Map.of(NamespacedKey.fromString("fugu_raid:raid_loot"), (byte) 1))));
        // Same item re-judged after a state change: allowed before, banned after.
        assertNull(AuctionHouseItemInspector.rejectListingParts(
                "PAPER", 1, false, false, false, Map.of(), fakePdc(Map.of())));
        assertNotNull(AuctionHouseItemInspector.rejectListingParts(
                "PAPER", 1, false, false, false, Map.of(),
                fakePdc(Map.of(NamespacedKey.fromString("fugu_raid:raid_loot"), (byte) 1))));

        // Undecidable state fails closed instead of throwing or passing.
        ItemStack throwing = new ItemStack() {
            @Override
            public Material getType() {
                return Material.PAPER;
            }

            @Override
            public int getAmount() {
                return 1;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                throw new IllegalStateException("meta unavailable");
            }
        };
        assertEquals(
                AuctionHouseItemInspector.UNDECIDABLE_REASON,
                AuctionHouseItemInspector.rejectListingFailClosed(throwing));
    }

    /** Plain on first judgement, banned on clone() — simulates a state change before final confirmation. */
    private static ItemStack stateChangingStack() {
        return new ItemStack() {
            @Override
            public Material getType() {
                return Material.DIAMOND;
            }

            @Override
            public int getAmount() {
                return 1;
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
                return fakeStackWithPdc(
                        Material.PAPER, 1,
                        Map.of(NamespacedKey.fromString("fugu_raid:raid_loot"), (byte) 1));
            }
        };
    }

    private AuctionService newLiveService(Logger logger) {
        FakeCurrency currency = new FakeCurrency();
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        return new AuctionService(
                null,
                economy,
                new AuctionStore(temp.toFile(), logger),
                new AuctionPendingStore(temp.toFile(), logger),
                2, 2, 120_000L, 120_000L, 10_000L, 15_000L, 500L, 1_000_000_000L,
                logger, () -> true, Runnable::run, Runnable::run);
    }

    @Test
    void b257LiveSellFinalGateRejectsStateChangedItemAndKeepsHand() {
        Logger logger = Logger.getLogger("AuctionB257LiveTest");
        AuctionService live = newLiveService(logger);
        live.setRecoveredForTest(true);
        UUID seller = UUID.randomUUID();

        List<String> msgs = new ArrayList<>();
        AtomicReference<ItemStack> hand = new AtomicReference<>(stateChangingStack());
        ItemStack original = hand.get();
        live.sell(fakePlayerWithHand(seller, "Seller", hand, msgs), "100");

        assertTrue(
                msgs.stream().anyMatch(m -> m.contains("レイド未脱出アイテムは出品できません")),
                msgs.toString());
        assertNull(live.lotForTest(), "state-changed banned item must not be listed");
        assertSame(original, hand.get(), "rejected item must stay in hand (no escrow, no return)");
    }

    @Test
    void b257HousePostListingFinalGateRejectsStateChangedItemAndKeepsHand() throws Exception {
        Logger logger = Logger.getLogger("AuctionB257HouseTest");
        FakeCurrency currency = new FakeCurrency();
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        UUID seller = UUID.randomUUID();
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("b257-house.db"))) {
            AuctionHouseService house =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(),
                            logger, () -> true, Runnable::run);

            List<String> msgs = new ArrayList<>();
            AtomicReference<ItemStack> hand = new AtomicReference<>(stateChangingStack());
            ItemStack original = hand.get();
            Player player = fakePlayerWithHand(seller, "Seller", hand, msgs);
            assertFalse(house.postListing(player, 10_000L, 0L, 24));
            assertTrue(
                    msgs.stream().anyMatch(m -> m.contains("レイド未脱出アイテムは出品できません")),
                    msgs.toString());
            assertEquals(0, store.countActiveTotal(), "banned snapshot must not be inserted");
            assertSame(original, hand.get(), "rejected item must stay in hand");

            // Normal item still lists through the same final gate.
            List<String> okMsgs = new ArrayList<>();
            AtomicReference<ItemStack> okHand =
                    new AtomicReference<>(fakeSerializableStack(Material.DIAMOND, 1));
            Player okPlayer = fakePlayerWithHand(seller, "Seller", okHand, okMsgs);
            assertTrue(house.postListing(okPlayer, 10_000L, 0L, 24), okMsgs.toString());
            assertEquals(1, store.countActiveTotal());
            assertNull(okHand.get(), "listed item leaves the hand exactly once");
        }
    }

    @Test
    void b257StartBiddingFailsClosedOnUndecodableEscrowedItem() {
        Logger logger = Logger.getLogger("AuctionB257StartBiddingTest");
        AuctionService live = newLiveService(logger);
        live.setRecoveredForTest(true);
        UUID seller = UUID.randomUUID();
        AuctionLot lot = new AuctionLot();
        lot.id = UUID.randomUUID();
        lot.sellerId = seller;
        lot.sellerName = "Seller";
        // Undecodable in the unit harness: the final re-judgement must fail closed,
        // bidding must never open, and the lot must be preserved for retry.
        lot.itemBytes = "FAKE:DIAMOND:1".getBytes(StandardCharsets.UTF_8);
        lot.minMinor = 10_000L;
        lot.phase = AuctionLot.Phase.ANNOUNCE;
        lot.announceEndsAtMs = 1L;
        live.setLotForTest(lot);

        live.tick();
        assertNotNull(live.lotForTest(), "undecidable escrow must be preserved, not dropped");
        assertEquals(AuctionLot.Phase.ANNOUNCE, live.lotForTest().phase, "bidding must not open");
        assertFalse(live.busyForTest());

        // A second tick retries the same fail-closed path: still no bidding, still one lot.
        live.tick();
        assertEquals(AuctionLot.Phase.ANNOUNCE, live.lotForTest().phase);
        assertFalse(live.lotForTest().itemDelivered, "no return may be recorded twice");
    }

    @Test
    void searchCategoryAndSortFiltering() throws Exception {
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("filter.db"))) {
            UUID s1 = UUID.randomUUID();
            UUID s2 = UUID.randomUUID();
            store.insertListing(
                    new AuctionHouseStore.Listing(
                            "id-a", s1, "Taro", "", "DIAMOND_SWORD", "神剣", "WEAPON", 1,
                            "ダメージ増加 Lv20", "[レア] 攻撃+10%", false,
                            5_000L, 0L, 10_000L, null, null, 0, null, null, 0, 1_000L, 90_000L,
                            AuctionHouseStore.STATUS_ACTIVE, 0L));
            store.insertListing(
                    new AuctionHouseStore.Listing(
                            "id-b", s2, "Hanako", "", "NETHERITE_PICKAXE", "採掘ツルハシ", "TOOL", 1,
                            "効率強化 Lv5", "[エピック] 採掘+12%", false,
                            1_000L, 8_000L, 0L, s1, "Taro", 2, "n1", "t1", 0, 2_000L, 40_000L,
                            AuctionHouseStore.STATUS_ACTIVE, 0L));
            store.insertListing(
                    new AuctionHouseStore.Listing(
                            "id-c", s2, "Hanako", "", "DIAMOND", "Diamond", "MATERIAL", 32,
                            "", "", false,
                            2_000L, 0L, 3_000L, null, null, 0, null, null, 0, 3_000L, 70_000L,
                            AuctionHouseStore.STATUS_ACTIVE, 0L));

            // Category filter
            assertEquals(1, store.queryActive(AuctionHouseItemInspector.Category.WEAPON, "", AuctionHouseStore.SortOrder.NEWEST).size());
            // Sort orders
            List<AuctionHouseStore.Listing> newest = store.queryActive(AuctionHouseItemInspector.Category.ALL, "", AuctionHouseStore.SortOrder.NEWEST);
            assertEquals(List.of("id-c", "id-b", "id-a"), newest.stream().map(AuctionHouseStore.Listing::id).toList());
            List<AuctionHouseStore.Listing> ending = store.queryActive(AuctionHouseItemInspector.Category.ALL, "", AuctionHouseStore.SortOrder.ENDING_SOON);
            assertEquals(List.of("id-b", "id-c", "id-a"), ending.stream().map(AuctionHouseStore.Listing::id).toList());
            List<AuctionHouseStore.Listing> cheap = store.queryActive(AuctionHouseItemInspector.Category.ALL, "", AuctionHouseStore.SortOrder.PRICE_ASC);
            assertEquals(List.of("id-c", "id-a", "id-b"), cheap.stream().map(AuctionHouseStore.Listing::id).toList());
            List<AuctionHouseStore.Listing> pricey = store.queryActive(AuctionHouseItemInspector.Category.ALL, "", AuctionHouseStore.SortOrder.PRICE_DESC);
            assertEquals(List.of("id-b", "id-a", "id-c"), pricey.stream().map(AuctionHouseStore.Listing::id).toList());

            // Japanese & English case-insensitive search on displayName, material, seller, enchant, affix
            assertEquals(1, store.queryActive(AuctionHouseItemInspector.Category.ALL, "効率強化", AuctionHouseStore.SortOrder.NEWEST).size());
            assertEquals(1, store.queryActive(AuctionHouseItemInspector.Category.ALL, "エピック 採掘", AuctionHouseStore.SortOrder.NEWEST).size());
            assertEquals(1, store.queryActive(AuctionHouseItemInspector.Category.ALL, "diamond_sword", AuctionHouseStore.SortOrder.NEWEST).size());
            assertEquals(2, store.queryActive(AuctionHouseItemInspector.Category.ALL, "hanako", AuctionHouseStore.SortOrder.NEWEST).size());
        }
    }

    @Test
    void wireCodecRoundtripAndMalformedOversizeRejection() {
        AuctionWireCodec.ListingView lv =
                new AuctionWireCodec.ListingView(
                        "11111111-2222-3333-4444-555555555555",
                        "11111111",
                        "Alice",
                        true,
                        "NETHERITE_SWORD",
                        "神剣 \"ムラマサ\"",
                        "WEAPON",
                        1,
                        "ダメージ増加 Lv2048",
                        "[エピック] 攻撃+15%",
                        true,
                        10_000L,
                        15_000L,
                        15_750L,
                        50_000L,
                        "Bob",
                        3,
                        3600L);
        AuctionWireCodec.HistoryView hv =
                new AuctionWireCodec.HistoryView(
                        "Diamond", "DIAMOND", 64, "Alice", "Bob", 20_000L, true, 1_700_000_000_000L);
        AuctionWireCodec.AuctionSnapshot snap =
                new AuctionWireCodec.AuctionSnapshot(
                        true,
                        "BROWSE",
                        "WEAPON",
                        "PRICE_ASC",
                        "神剣",
                        0,
                        2,
                        987_654L,
                        2,
                        3,
                        2,
                        5,
                        5,
                        true,
                        "入札中: diamond x1",
                        "入札しました",
                        List.of(lv),
                        List.of(hv));

        byte[] encodedS2C = AuctionWireCodec.encodeSnapshotS2C(snap);
        assertEquals(AuctionWireCodec.MAGIC_S2C, ByteBuffer.wrap(encodedS2C).getInt(0));
        assertEquals(AuctionWireCodec.PROTOCOL_VERSION, Byte.toUnsignedInt(encodedS2C[4]));
        AuctionWireCodec.AuctionSnapshot decodedS2C = AuctionWireCodec.decodeSnapshotS2C(encodedS2C);
        assertEquals(snap, decodedS2C);

        // C2S roundtrip across action variants
        for (AuctionWireCodec.AuctionAction act :
                List.of(
                        new AuctionWireCodec.AuctionAction("OPEN", "", "", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("TAB", "", "MINE", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("FILTER", "", "WEAPON", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("SORT", "", "PRICE_ASC", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("SEARCH", "", "ダイヤ", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("PAGE", "", "1", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("BID", "11111111", "", 15_000L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("BUY_NOW", "11111111", "", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("CANCEL", "11111111", "", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("CLAIM", "", "", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("POST", "", "", 10_000L, 50_000L, 24),
                        new AuctionWireCodec.AuctionAction("CLASSIC", "", "", 0L, 0L, 0),
                        new AuctionWireCodec.AuctionAction("CLOSE", "", "", 0L, 0L, 0))) {
            byte[] raw = AuctionWireCodec.encodeActionC2S(act);
            assertEquals(AuctionWireCodec.MAGIC_C2S, ByteBuffer.wrap(raw).getInt(0));
            assertEquals(act, AuctionWireCodec.decodeActionC2S(raw));
        }

        // Rejections: null, short, wrong magic, wrong version, bad UTF-8, oversize, bad JSON, invalid action
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(null));
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(new byte[5]));
        byte[] wrongMagic = AuctionWireCodec.encodeActionC2S(new AuctionWireCodec.AuctionAction("OPEN", "", "", 0L, 0L, 0));
        wrongMagic[0] = 0x00;
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(wrongMagic));

        byte[] wrongVersion = AuctionWireCodec.encodeActionC2S(new AuctionWireCodec.AuctionAction("OPEN", "", "", 0L, 0L, 0));
        wrongVersion[4] = 2;
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(wrongVersion));

        byte[] badUtf8 = new byte[] {0x46, 0x41, 0x41, 0x31, 1, (byte) 0xFF, (byte) 0xFE};
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(badUtf8));

        byte[] oversize = new byte[AuctionWireCodec.MAX_C2S_BYTES + 1];
        ByteBuffer.wrap(oversize).putInt(AuctionWireCodec.MAGIC_C2S).put((byte) 1);
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(oversize));

        byte[] invalidAction = frameRaw(AuctionWireCodec.MAGIC_C2S, "{\"type\":\"HACK\"}");
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(invalidAction));

        byte[] badPost = frameRaw(AuctionWireCodec.MAGIC_C2S, "{\"type\":\"POST\",\"amountMinor\":500,\"buyoutMinor\":400}");
        assertThrows(IllegalArgumentException.class, () -> AuctionWireCodec.decodeActionC2S(badPost));

        // Rate limit & sweep isolation
        assertTrue(AuctionCompanionBridge.allowAction(0L, 1_000L, "BID"));
        assertFalse(AuctionCompanionBridge.allowAction(1_000L, 1_100L, "BID"));
        assertTrue(AuctionCompanionBridge.allowAction(1_000L, 1_150L, "BID"));
        assertTrue(AuctionCompanionBridge.allowAction(1_000L, 1_010L, "CLOSE"));
        assertFalse(
                AuctionLogic.shouldSweepHold(
                        "op-ah", AuctionEconomy.HOUSE_REASON, UUID.randomUUID().toString(), null, null, TREASURY.toString()));
        assertFalse(
                AuctionLogic.shouldSweepHold(
                        "op-ah-tax", AuctionEconomy.HOUSE_TAX_REASON, UUID.randomUUID().toString(), null, null, TREASURY.toString()));
    }

    @Test
    void houseServiceBidOutbidBuyoutAndExpiredSettlementFlows() throws Exception {
        FakeCurrency currency = new FakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID bidder1 = UUID.randomUUID();
        UUID bidder2 = UUID.randomUUID();
        currency.balances.put(seller, 0L);
        currency.balances.put(bidder1, 50_000L);
        currency.balances.put(bidder2, 50_000L);
        currency.balances.put(TREASURY, 0L);

        Logger logger = Logger.getLogger("AuctionHouseFlowTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        AuctionHouseStore store = new AuctionHouseStore(temp.resolve("flow.db"));
        AuctionHouseService service =
                new AuctionHouseService(
                        economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);

        try {
            long now = System.currentTimeMillis();
            // Listing 1: bid -> outbid -> buyout
            String id1 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id1, seller, "Seller", "DIAMOND_SWORD", "剣", "WEAPON", 1_000L, 10_000L, now, now + 30_000L));

            List<String> b1Msgs = new ArrayList<>();
            List<String> b2Msgs = new ArrayList<>();
            Player p1 = fakePlayer(bidder1, "Bidder1", false, b1Msgs);
            Player p2 = fakePlayer(bidder2, "Bidder2", false, b2Msgs);

            service.placeBid(p1, id1.substring(0, 8), 2_000L);
            AuctionHouseStore.Listing afterB1 = store.findById(id1);
            assertEquals(1, afterB1.bidCount());
            assertEquals(2_000L, afterB1.currentBidMinor());
            assertEquals(bidder1, afterB1.bidderUuid());
            assertEquals(48_000L, currency.balances.get(bidder1));
            // Anti-snipe extended +60s because remaining was 30s <= 60s
            assertTrue(afterB1.endsAtMs() >= now + 89_000L);
            assertEquals(1, afterB1.extensions());
            assertTrue(
                    currency.holdKeys.stream()
                            .anyMatch(k -> k.startsWith("ah-" + id1 + "-b1-") && k.endsWith("-net")));
            assertTrue(
                    currency.holdKeys.stream()
                            .anyMatch(k -> k.startsWith("ah-" + id1 + "-b1-") && k.endsWith("-tax")));

            // Bidder2 outbids Bidder1 -> Bidder1 refunded completely
            service.placeBid(p2, id1, 3_000L);
            assertEquals(50_000L, currency.balances.get(bidder1), "outbid bidder1 must be refunded");
            assertEquals(47_000L, currency.balances.get(bidder2));
            AuctionHouseStore.Listing afterB2 = store.findById(id1);
            assertEquals(2, afterB2.bidCount());
            assertEquals(bidder2, afterB2.bidderUuid());

            // Bidder1 buys out at 10_000 -> Bidder2 refunded, Seller receives net (9_500 at 5% tax), Treasury receives 250, 250 burned
            service.buyNow(p1, id1);
            assertEquals(AuctionHouseStore.STATUS_SOLD, store.findById(id1).status());
            assertEquals(40_000L, currency.balances.get(bidder1));
            assertEquals(50_000L, currency.balances.get(bidder2), "previous high bidder must be refunded on buyout");
            assertEquals(9_500L, currency.balances.get(seller));
            assertEquals(250L, currency.balances.get(TREASURY));
            assertEquals(1, store.listRecentHistory(10).size());

            // Listing 2: expired with winning bid settles via tickNow
            String id2 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id2, seller, "Seller", "DIAMOND", "ダイヤ", "MATERIAL", 1_000L, 0L, now - 10_000L, now + 120_000L));
            service.placeBid(p2, id2, 4_000L);
            assertEquals(46_000L, currency.balances.get(bidder2));
            // Trigger expiry tick beyond endsAt
            service.tickNow(now + 200_000L);
            assertEquals(AuctionHouseStore.STATUS_SOLD, store.findById(id2).status());
            assertEquals(9_500L + 3_800L, currency.balances.get(seller));
            assertEquals(250L + 100L, currency.balances.get(TREASURY));
            assertEquals(2, store.listRecentHistory(10).size());

            // Listing 3: expired with no bid marks EXPIRED
            String id3 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id3, seller, "Seller", "IRON_INGOT", "鉄", "MATERIAL", 500L, 0L, now - 20_000L, now - 1_000L));
            service.tickNow(now + 1_000L);
            assertEquals(AuctionHouseStore.STATUS_EXPIRED, store.findById(id3).status());

            // Listing 4: cancel succeeds when unbid, rejects when bid exists
            String id4 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id4, seller, "Seller", "GOLD_INGOT", "金", "MATERIAL", 500L, 0L, now, now + 60_000L));
            Player sellerPlayer = fakePlayer(seller, "Seller", false, new ArrayList<>());
            assertTrue(service.cancelListing(sellerPlayer, id4));
            assertEquals(AuctionHouseStore.STATUS_CANCELLED, store.findById(id4).status());

            // Listing 5: partial hold failure (net succeeds, tax fails) aborts cleanly and allows retry
            String id5 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id5, seller, "Seller", "EMERALD", "エメラルド", "MATERIAL", 1_000L, 0L, now, now + 120_000L));
            UUID poorBidder = UUID.randomUUID();
            // 960 minor: enough for net (950) of a 1000 bid, NOT enough for tax (50)!
            currency.balances.put(poorBidder, 960L);
            Player poorPlayer = fakePlayer(poorBidder, "Poor", false, new ArrayList<>());
            service.placeBid(poorPlayer, id5, 1_000L);
            assertEquals(960L, currency.balances.get(poorBidder), "aborted net hold must be refunded");
            assertEquals(0, store.findById(id5).bidCount());
            // Subsequent bidder succeeds with fresh UUID attempt key
            service.placeBid(p1, id5, 1_000L);
            assertEquals(1, store.findById(id5).bidCount());
            long id5NetAttempts =
                    currency.holdKeys.stream()
                            .filter(k -> k.startsWith("ah-" + id5 + "-b1-") && k.endsWith("-net"))
                            .distinct()
                            .count();
            assertEquals(2L, id5NetAttempts, "each bid attempt must use a distinct UUID key");
            // Cannot cancel once bid exists
            assertFalse(service.cancelListing(sellerPlayer, id5));
        } finally {
            service.shutdown();
        }
    }

    @Test
    void commandRoutingPreservesLiveSellTwoArgsAndRoutesHouseSubcommands() throws Exception {
        Logger logger = Logger.getLogger("AuctionCmdRouteTest");
        FakeCurrency currency = new FakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID bidder = UUID.randomUUID();
        currency.balances.put(bidder, 20_000L);
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        AuctionService live =
                new AuctionService(
                        null,
                        economy,
                        new AuctionStore(temp.toFile(), logger),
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
                        Runnable::run,
                        Runnable::run);
        live.setRecoveredForTest(true);
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("cmd.db"))) {
            AuctionHouseService house =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            String id = "cccc1111-1111-4111-8111-111111111111";
            long now = System.currentTimeMillis();
            store.insertListing(
                    sampleListing(id, seller, "Seller", "DIAMOND", "ダイヤ", "MATERIAL", 1_000L, 5_000L, now, now + 60_000L));
            AuctionCommand cmd = new AuctionCommand(live, house, null, null);

            // 2-arg /auction sell <min> routes to live AuctionService (not AH)
            List<String> sellMsgs = new ArrayList<>();
            Player pDead = fakePlayer(seller, "Seller", true, sellMsgs);
            cmd.onCommand(pDead, null, "auction", new String[] {"sell", "10"});
            assertTrue(sellMsgs.stream().anyMatch(m -> m.contains("死亡中")));

            // /auction info <id> shows AH listing detail; /auction info (1 arg) routes to live
            List<String> infoMsgs = new ArrayList<>();
            Player pBuyer = fakePlayer(bidder, "Buyer", false, infoMsgs);
            cmd.onCommand(pBuyer, null, "auction", new String[] {"info"});
            assertTrue(infoMsgs.stream().anyMatch(m -> m.contains("進行中の出品はありません")));
            infoMsgs.clear();
            cmd.onCommand(pBuyer, null, "auction", new String[] {"info", "cccc1111"});
            assertTrue(infoMsgs.stream().anyMatch(m -> m.contains("[AH詳細]")));

            // /auction bid <id> <major> places bid in AH (15 major = 1500 minor)
            cmd.onCommand(pBuyer, null, "auction", new String[] {"bid", "cccc1111", "15"});
            assertEquals(1, store.findById(id).bidCount());
            assertEquals(1_500L, store.findById(id).currentBidMinor());

            // /auction cancel (no arg) without live auction prints AH cancel hint
            List<String> cancelMsgs = new ArrayList<>();
            Player pSeller = fakePlayer(seller, "Seller", false, cancelMsgs);
            cmd.onCommand(pSeller, null, "auction", new String[] {"cancel"});
            assertTrue(cancelMsgs.stream().anyMatch(m -> m.contains("/auction cancel <ID>")));

            // Duration parser accepts bare integers as well as '24h'/'24H'/'24時間'
            assertEquals(24L, AuctionCommand.parseDurationHours("24"));
            assertEquals(24L, AuctionCommand.parseDurationHours("24h"));
            assertEquals(48L, AuctionCommand.parseDurationHours("48H"));
            assertEquals(12L, AuctionCommand.parseDurationHours("12時間"));
            assertNull(AuctionCommand.parseDurationHours("h"));
            assertNull(AuctionCommand.parseDurationHours("0h"));
            assertNull(AuctionCommand.parseDurationHours("-6h"));

            // Tab completion includes AH subcommands and short IDs
            assertEquals(List.of("info"), cmd.onTabComplete(pBuyer, null, "auction", new String[] {"in"}));
            assertEquals(List.of("cccc1111"), cmd.onTabComplete(pBuyer, null, "auction", new String[] {"bid", "cc"}));
        }
    }

    @Test
    void settlingCrashRestartRecoveryForBuyoutExpiredTaxFallbackAndUndelivered() throws Exception {
        Path dbPath = temp.resolve("recovery.db");
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID buyer1 = UUID.randomUUID();
        UUID buyer2 = UUID.randomUUID();
        currency.balances.put(seller, 0L);
        currency.balances.put(buyer1, 50_000L);
        currency.balances.put(buyer2, 50_000L);
        currency.balances.put(TREASURY, 0L);
        Logger logger = Logger.getLogger("AuctionHouseRecoveryTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);

        long now = System.currentTimeMillis();
        String buyoutId = UUID.randomUUID().toString();
        String expiredId = UUID.randomUUID().toString();
        String fallbackId = UUID.randomUUID().toString();
        String undeliveredId = UUID.randomUUID().toString();
        String noBidId = UUID.randomUUID().toString();
        String cancelId = UUID.randomUUID().toString();

        // Phase 1: Buyout fails capture -> stays SETTLING (not SOLD); expired fails sink after capture+reltax -> stays SETTLING
        try (AuctionHouseStore store = new AuctionHouseStore(dbPath)) {
            AuctionHouseService svc =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            store.insertListing(
                    sampleListingWithItem(
                            buyoutId, seller, "Seller", "YnV5b3V0LWl0ZW0=", "DIAMOND_SWORD", "即決剣", "WEAPON", 1_000L, 10_000L, now, now + 300_000L));
            store.insertListing(
                    sampleListingWithItem(
                            expiredId, seller, "Seller", "ZXhwaXJlZC1pdGVt", "DIAMOND", "期限ダイヤ", "MATERIAL", 1_000L, 0L, now - 10_000L, now + 60_000L));
            store.insertListing(
                    sampleListingWithItem(
                            fallbackId, seller, "Seller", "ZmFsbGJhY2staXRlbQ==", "EMERALD", "代替焼却", "MATERIAL", 1_000L, 4_000L, now, now + 300_000L));
            store.insertListing(
                    sampleListingWithItem(
                            noBidId, seller, "Seller", "bm9iaWQtaXRlbQ==", "IRON_INGOT", "入札なし", "MATERIAL", 500L, 0L, now - 10_000L, now - 1_000L));
            store.insertListing(
                    sampleListingWithItem(
                            cancelId, seller, "Seller", "Y2FuY2VsLWl0ZW0=", "GOLD_INGOT", "取消品", "MATERIAL", 500L, 0L, now, now + 300_000L));

            Player p1 = fakePlayer(buyer1, "Buyer1", false, new ArrayList<>());
            Player p2 = fakePlayer(buyer2, "Buyer2", false, new ArrayList<>());
            Player pSeller = fakePlayer(seller, "Seller", false, new ArrayList<>());

            // 1. Expired with bid: bid succeeds, then sink fails during tickNow -> capture_done=1, tax_released=1, tax_done=0, stays SETTLING!
            svc.placeBid(p2, expiredId, 4_000L);
            currency.failSink = true;
            svc.tickNow(now + 120_000L);
            currency.failSink = false;
            AuctionHouseStore.Listing expMid = store.findById(expiredId);
            assertEquals(AuctionHouseStore.STATUS_SETTLING, expMid.status());
            assertTrue(expMid.captureDone());
            assertTrue(expMid.taxReleased());
            assertFalse(expMid.taxDone());
            assertEquals(0, store.countClaims(buyer2));

            // 2. Buyout: capture fails -> must persist SETTLING with capture_done=0 and NOT mark SOLD
            currency.failCapture = true;
            svc.buyNow(p1, buyoutId);
            currency.failCapture = false;
            AuctionHouseStore.Listing boMid = store.findById(buyoutId);
            assertEquals(AuctionHouseStore.STATUS_SETTLING, boMid.status());
            assertFalse(boMid.captureDone());
            assertFalse(boMid.taxDone());
            assertFalse(boMid.itemDelivered());
            assertEquals(0, store.listRecentHistory(10).size());
            assertEquals(0, store.countClaims(buyer1));

            // 3. Fallback persistence: treasury hold fails (FAILED_SAFE) & sink fallback fails -> tax_fallback=1 persisted
            currency.failTreasuryHold = true;
            currency.failFallbackSink = true;
            svc.buyNow(p1, fallbackId);
            currency.failTreasuryHold = false;
            currency.failFallbackSink = false;
            AuctionHouseStore.Listing fbMid = store.findById(fallbackId);
            assertEquals(AuctionHouseStore.STATUS_SETTLING, fbMid.status());
            assertTrue(fbMid.captureDone());
            assertTrue(fbMid.taxReleased());
            assertTrue(fbMid.taxFallback(), "tax_fallback must be durably persisted in SQLite");
            assertFalse(fbMid.taxDone());

            // Unbid expired & cancel atomically persist ah_claims + item_delivered=1
            AuctionHouseStore.Listing noBidAfter = store.findById(noBidId);
            assertEquals(AuctionHouseStore.STATUS_EXPIRED, noBidAfter.status());
            assertTrue(noBidAfter.itemDelivered());
            assertTrue(svc.cancelListing(pSeller, cancelId));
            AuctionHouseStore.Listing cancelAfter = store.findById(cancelId);
            assertEquals(AuctionHouseStore.STATUS_CANCELLED, cancelAfter.status());
            assertTrue(cancelAfter.itemDelivered());
            assertEquals(2, store.countClaims(seller), "expired + cancelled must atomically create seller ah_claims");

            // Simulate crash between Step 3 (SOLD) and Step 4 (item_delivered=0)
            store.insertListing(
                    new AuctionHouseStore.Listing(
                            undeliveredId, seller, "Seller", "dW5kZWxpdmVyZWQ=", "NETHERITE_INGOT", "未配達", "MATERIAL", 1,
                            "", "", false, 1_000L, 1_000L, 0L, buyer2, "Buyer2", 1, null, null, 0, now, now + 10_000L,
                            AuctionHouseStore.STATUS_SOLD, now, buyer2, "Buyer2", 1_000L, 950L, 50L, null, null, "EXPIRED",
                            true, true, true, false, false, now));
        }

        // Phase 2: Simulated server restart (fresh store + service), all transient failures cleared
        int capturesBeforeRestart = currency.captureAttemptCount;
        int treasuryHoldsBeforeRestart = currency.treasuryHoldAttemptCount;
        try (AuctionHouseStore reopened = new AuctionHouseStore(dbPath)) {
            AuctionHouseService restarted =
                    new AuctionHouseService(
                            economy, reopened, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            restarted.tickNow(now + 200_000L);

            // Buyout completed cleanly
            AuctionHouseStore.Listing boDone = reopened.findById(buyoutId);
            assertEquals(AuctionHouseStore.STATUS_SOLD, boDone.status());
            assertTrue(boDone.captureDone());
            assertTrue(boDone.taxDone());
            assertTrue(boDone.itemDelivered());

            // Expired resumed without re-capturing net hold or re-releasing tax hold
            AuctionHouseStore.Listing expDone = reopened.findById(expiredId);
            assertEquals(AuctionHouseStore.STATUS_SOLD, expDone.status());
            assertTrue(expDone.taxDone());
            assertTrue(expDone.itemDelivered());

            // Fallback resumed skipping treasury hold and completing fallback burn
            AuctionHouseStore.Listing fbDone = reopened.findById(fallbackId);
            assertEquals(AuctionHouseStore.STATUS_SOLD, fbDone.status());
            assertTrue(fbDone.taxDone());
            assertTrue(fbDone.taxFallback());
            assertTrue(fbDone.itemDelivered());
            // Only buyout (1) and expired (1) should attempt treasury holds on restart; fallbackId must NOT retry treasury!
            assertEquals(treasuryHoldsBeforeRestart + 2, currency.treasuryHoldAttemptCount);
            // Only buyoutId needed net capture on restart (expiredId & fallbackId already had capture_done=1), plus 2 treasury captures
            assertEquals(capturesBeforeRestart + 3, currency.captureAttemptCount);

            // Undelivered SOLD listing delivered into ah_claims and marked item_delivered=1 (idempotent on 2nd tick)
            assertTrue(reopened.findById(undeliveredId).itemDelivered());
            assertEquals(2, reopened.countClaims(buyer1), "buyoutId + fallbackId claims");
            assertEquals(2, reopened.countClaims(buyer2), "expiredId + undeliveredId claims");
            restarted.tickNow(now + 210_000L);
            assertEquals(2, reopened.countClaims(buyer1), "second tick must not duplicate claims");
            assertEquals(2, reopened.countClaims(buyer2), "second tick must not duplicate claims");

            // Balances exact: seller got 9500 + 3800 + 3800 = 17100; treasury got 250 + 100 + 0 (fallback burned) = 350
            assertEquals(17_100L, currency.balances.get(seller));
            assertEquals(350L, currency.balances.get(TREASURY));
            assertEquals(36_000L, currency.balances.get(buyer1));
            assertEquals(46_000L, currency.balances.get(buyer2));
            assertEquals(3, reopened.listRecentHistory(10).size());
        }
    }

    @Test
    void sqliteV1ToV2MigrationPreservesRowsAndAddsSettlementColumnsAndTables() throws Exception {
        Path dbPath = temp.resolve("v1-upgrade.db");
        UUID seller = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement st = conn.createStatement()) {
            st.execute(
                    """
                    CREATE TABLE ah_listings (
                      id TEXT PRIMARY KEY, seller_uuid TEXT NOT NULL, seller_name TEXT NOT NULL,
                      item_b64 TEXT NOT NULL, material TEXT NOT NULL, display_name TEXT NOT NULL,
                      category TEXT NOT NULL, amount INTEGER NOT NULL, enchant_summary TEXT NOT NULL,
                      affix_summary TEXT NOT NULL, cursed INTEGER NOT NULL, start_minor INTEGER NOT NULL,
                      current_bid_minor INTEGER NOT NULL, buyout_minor INTEGER NOT NULL,
                      bidder_uuid TEXT, bidder_name TEXT, bid_count INTEGER NOT NULL,
                      net_hold_op TEXT, tax_hold_op TEXT, extensions INTEGER NOT NULL,
                      created_at_ms INTEGER NOT NULL, ends_at_ms INTEGER NOT NULL,
                      status TEXT NOT NULL, settled_at_ms INTEGER NOT NULL
                    )
                    """);
            st.execute(
                    """
                    CREATE TABLE ah_history (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, listing_id TEXT NOT NULL,
                      seller_uuid TEXT NOT NULL, seller_name TEXT NOT NULL,
                      buyer_uuid TEXT NOT NULL, buyer_name TEXT NOT NULL,
                      material TEXT NOT NULL, display_name TEXT NOT NULL, amount INTEGER NOT NULL,
                      price_minor INTEGER NOT NULL, tax_minor INTEGER NOT NULL,
                      net_minor INTEGER NOT NULL, buyout INTEGER NOT NULL, settled_at_ms INTEGER NOT NULL
                    )
                    """);
            st.execute(
                    "INSERT INTO ah_listings VALUES('v1-active','"
                            + seller
                            + "','Alice','abc','DIAMOND','Dia','MATERIAL',1,'','',0,1000,0,5000,NULL,NULL,0,NULL,NULL,0,1000,9999999999999,'ACTIVE',0)");
            st.execute(
                    "INSERT INTO ah_listings VALUES('v1-sold','"
                            + seller
                            + "','Alice','abc','DIAMOND','Dia','MATERIAL',1,'','',0,1000,5000,5000,'"
                            + buyer
                            + "','Bob',1,NULL,NULL,0,1000,2000,'SOLD',2000)");
            st.execute("PRAGMA user_version = 1");
        }

        try (AuctionHouseStore migrated = new AuctionHouseStore(dbPath)) {
            assertTrue(migrated.integrityCheck());
            AuctionHouseStore.Listing active = migrated.findById("v1-active");
            assertNotNull(active);
            assertEquals(AuctionHouseStore.STATUS_ACTIVE, active.status());
            assertFalse(active.itemDelivered());
            AuctionHouseStore.Listing sold = migrated.findById("v1-sold");
            assertNotNull(sold);
            assertTrue(sold.itemDelivered(), "pre-existing v1 SOLD rows must be marked delivered during migration");
            migrated.enqueueStaleHold("op-migrated", "ah-rel-op-migrated", 1_000L);
            assertEquals(1, migrated.listStaleHolds().size());
            migrated.insertClaim(buyer, "abc", "v1-active", "TEST", 1_000L);
            assertEquals(1, migrated.countClaims(buyer));
        }
    }

    @Test
    void committedReplayInPayTreasuryCaptureAndReleasedReplayInRelease() throws Exception {
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID payer = UUID.randomUUID();
        UUID seller = UUID.randomUUID();
        currency.balances.put(payer, 10_000L);
        currency.balances.put(seller, 0L);
        currency.balances.put(TREASURY, 0L);

        Logger logger = Logger.getLogger("AuctionReplayTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));

        // 1. First payTreasuryWithPrefix holds & captures -> treasury gets 500, payer down 500
        TaxSplit.TreasuryAttempt first =
                economy.payTreasuryWithPrefix(currency, "ah-l1-settle-tax-treasury", payer, 500L, CTX).join();
        assertEquals(TaxSplit.TreasuryAttempt.PAID, first);
        assertEquals(500L, currency.balances.get(TREASURY));
        assertEquals(9_500L, currency.balances.get(payer));

        // 2. Replay payTreasuryWithPrefix: holdFundsAsync replays COMMITTED -> MUST return PAID without fallback or double charge!
        int capturesBefore = currency.captureAttemptCount;
        int sinksBefore = currency.sinkAttemptCount;
        TaxSplit.RouteResult replayRoute =
                economy.collectTaxWithPrefix("ah-l1-settle-tax", payer, 1_000L, CTX, TaxSplit.FallbackMark.memory()).join();
        assertTrue(replayRoute.ok());
        assertFalse(replayRoute.treasuryFellBack(), "COMMITTED hold replay must not trigger fallback burn");
        assertEquals(500L, currency.balances.get(TREASURY), "treasury must not be double-credited");
        assertEquals(9_000L, currency.balances.get(payer), "only burn share (500) debited, no double treasury charge");
        assertEquals(capturesBefore, currency.captureAttemptCount, "COMMITTED replay must not re-invoke captureHoldAsync");
        assertEquals(sinksBefore + 1, currency.sinkAttemptCount, "only burn sink should run, never fallback sink");

        // 3. Legacy collectTax / payTreasury also treats COMMITTED replay as PAID
        UUID lotId = UUID.randomUUID();
        TaxSplit.RouteResult legacyFirst =
                economy.collectTax(lotId, payer, 200L, CTX, TaxSplit.FallbackMark.memory()).join();
        assertTrue(legacyFirst.ok());
        assertFalse(legacyFirst.treasuryFellBack());
        assertEquals(600L, currency.balances.get(TREASURY));
        TaxSplit.RouteResult legacyReplay =
                economy.collectTax(lotId, payer, 200L, CTX, TaxSplit.FallbackMark.memory()).join();
        assertTrue(legacyReplay.ok());
        assertFalse(legacyReplay.treasuryFellBack());
        assertEquals(600L, currency.balances.get(TREASURY), "legacy COMMITTED replay must not double-pay");
        assertEquals(8_800L, currency.balances.get(payer), "legacy COMMITTED replay must not double-charge");

        // 4. captureWithKey replay on already-COMMITTED hold succeeds cleanly with no double credit
        CurrencyService.PostingResult heldNet =
                economy.holdWithKey("cap-test-net", payer, seller, 1_000L, AuctionEconomy.HOUSE_REASON, CTX).join();
        String netOp = heldNet.operationId().orElseThrow().value();
        assertTrue(AuctionEconomy.okCapture(economy.captureWithKey("cap-key-1", netOp, CTX).join()));
        CurrencyService.PostingResult capReplay = economy.captureWithKey("cap-key-1", netOp, CTX).join();
        assertTrue(AuctionEconomy.okCapture(capReplay));
        assertTrue(capReplay.replay());
        assertEquals(1_000L, currency.balances.get(seller), "capture replay must not double-credit seller");

        // 5. releaseWithKey replay on already-RELEASED hold succeeds cleanly so ah_stale_holds drains
        CurrencyService.PostingResult heldRel =
                economy.holdWithKey("rel-test-net", payer, seller, 500L, AuctionEconomy.HOUSE_REASON, CTX).join();
        String relOp = heldRel.operationId().orElseThrow().value();
        assertTrue(AuctionEconomy.okRelease(economy.releaseWithKey("ah-rel-" + relOp, relOp, CTX).join()));
        CurrencyService.PostingResult relReplay = economy.releaseWithKey("ah-rel-" + relOp, relOp, CTX).join();
        assertTrue(AuctionEconomy.okRelease(relReplay));
        assertTrue(relReplay.replay());
    }

    @Test
    void staleHoldsPersistOnOutbidBuyoutRollbackTaxFailAndDrainInTickNow() throws Exception {
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID b1 = UUID.randomUUID();
        UUID b2 = UUID.randomUUID();
        UUID b3 = UUID.randomUUID();
        currency.balances.put(seller, 0L);
        currency.balances.put(b1, 50_000L);
        currency.balances.put(b2, 50_000L);
        currency.balances.put(b3, 50_000L);
        currency.balances.put(TREASURY, 0L);

        Logger logger = Logger.getLogger("AuctionStaleHoldTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("stale.db"))) {
            AuctionHouseService svc =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            List<String> b1Msgs = new ArrayList<>();
            List<String> b2Msgs = new ArrayList<>();
            List<String> b3Msgs = new ArrayList<>();
            Player p1 = fakePlayer(b1, "B1", false, b1Msgs);
            Player p2 = fakePlayer(b2, "B2", false, b2Msgs);
            Player p3 = fakePlayer(b3, "B3", false, b3Msgs);
            long now = System.currentTimeMillis();

            // 1. Outbid while release fails -> prior holds persisted in ah_stale_holds, drained in tickNow()
            String id1 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id1, seller, "Seller", "DIAMOND", "ダイヤ", "MATERIAL", 1_000L, 10_000L, now, now + 60_000L));
            svc.placeBid(p1, id1, 2_000L);
            assertEquals(48_000L, currency.balances.get(b1));
            currency.failRelease = true;
            svc.placeBid(p2, id1, 3_000L);
            assertEquals(2, store.listStaleHolds().size(), "outbid prior net+tax holds must persist in ah_stale_holds");
            assertEquals(48_000L, currency.balances.get(b1), "not yet refunded while release fails");
            assertFalse(b1Msgs.stream().anyMatch(m -> m.contains("を返却")), "must not claim refunded when release failed");

            // 2. Buyout while release fails -> b2's prior holds AND b3's settlement taxOp fail release -> enqueued in ah_stale_holds, listing stays SETTLING!
            svc.buyNow(p3, id1);
            assertEquals(AuctionHouseStore.STATUS_SETTLING, store.findById(id1).status(), "must stay SETTLING when taxOp release fails");
            // 2 from b1 outbid + 2 from b2 buyout + 1 b3 settling taxOp = 5 stale holds!
            assertEquals(5, store.listStaleHolds().size());

            // 3. holdNetAndTax 2nd hold throws async exception -> netOp still enqueued to ah_stale_holds while release fails!
            String id2 = UUID.randomUUID().toString();
            store.insertListing(
                    sampleListing(id2, seller, "Seller", "EMERALD", "エメ", "MATERIAL", 1_000L, 0L, now, now + 60_000L));
            currency.throwOnTaxHoldAsync = true;
            svc.placeBid(p1, id2, 2_000L);
            currency.throwOnTaxHoldAsync = false;
            assertEquals(0, store.findById(id2).bidCount());
            assertEquals(6, store.listStaleHolds().size(), "failed-future tax hold must enqueue netOp to ah_stale_holds");

            // 4. Release recovers -> tickNow drains ALL stale holds and resumes SETTLING cleanly (with RELEASED replay on taxOp)!
            currency.failRelease = false;
            svc.tickNow(now + 5_000L);
            assertEquals(0, store.listStaleHolds().size(), "all stale holds must drain in tickNow");
            assertEquals(AuctionHouseStore.STATUS_SOLD, store.findById(id1).status());
            assertEquals(50_000L, currency.balances.get(b1), "b1 fully refunded from outbid + aborted netOp");
            assertEquals(50_000L, currency.balances.get(b2), "b2 fully refunded from buyout");
            assertEquals(40_000L, currency.balances.get(b3), "b3 paid 10_000");
            assertEquals(9_500L, currency.balances.get(seller));
            assertEquals(250L, currency.balances.get(TREASURY));
            assertEquals(0, svc.activeLockCountForTest());
        }
    }

    @Test
    void locksAlwaysReleasedOnSyncThrowAsyncFailureAndRunMainThrow() throws Exception {
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.balances.put(buyer, 50_000L);
        Logger logger = Logger.getLogger("AuctionLockTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        long now = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();

        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("locks.db"))) {
            store.insertListing(
                    sampleListing(id, seller, "Seller", "DIAMOND", "ダイヤ", "MATERIAL", 1_000L, 5_000L, now, now + 60_000L));
            Player pBuyer = fakePlayer(buyer, "Buyer", false, new ArrayList<>());

            // 1. Sync throw from holdFundsAsync
            AuctionHouseService svc =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            currency.throwSyncOnHold = true;
            svc.placeBid(pBuyer, id, 1_000L);
            assertEquals(0, svc.activeLockCountForTest(), "sync throw in placeBid must unlock");
            svc.buyNow(pBuyer, id);
            assertEquals(0, svc.activeLockCountForTest(), "sync throw in buyNow must unlock");
            currency.throwSyncOnHold = false;

            // 2. Async failed future from holdFundsAsync
            currency.throwAsyncOnHold = true;
            svc.placeBid(pBuyer, id, 1_000L);
            assertEquals(0, svc.activeLockCountForTest(), "async failure in placeBid must unlock");
            svc.buyNow(pBuyer, id);
            assertEquals(0, svc.activeLockCountForTest(), "async failure in buyNow must unlock");
            currency.throwAsyncOnHold = false;

            // 3. mainExecutor throws RuntimeException
            AuctionHouseService throwingMainSvc =
                    new AuctionHouseService(
                            economy,
                            store,
                            pending,
                            AuctionHouseService.Config.defaults(),
                            logger,
                            () -> true,
                            r -> {
                                throw new IllegalStateException("scheduler down");
                            });
            throwingMainSvc.placeBid(pBuyer, id, 1_000L);
            assertEquals(0, throwingMainSvc.activeLockCountForTest(), "throwing mainExecutor must unlock placeBid");
            assertEquals(50_000L, currency.balances.get(buyer), "holds rolled back when runMain fails");
            throwingMainSvc.buyNow(pBuyer, id);
            assertEquals(0, throwingMainSvc.activeLockCountForTest(), "throwing mainExecutor must unlock buyNow");
            assertEquals(50_000L, currency.balances.get(buyer));

            // 4. enabledCheck returns false (runMain skipped)
            AuctionHouseService disabledMainSvc =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> false, Runnable::run);
            disabledMainSvc.placeBid(pBuyer, id, 1_000L);
            assertEquals(0, disabledMainSvc.activeLockCountForTest(), "skipped runMain must unlock");
            assertEquals(50_000L, currency.balances.get(buyer));

            // 5. Exception thrown inside post-commit notification (noticeListener) must NOT roll back committed holds or leak locks
            java.util.concurrent.atomic.AtomicInteger noticeCalls = new java.util.concurrent.atomic.AtomicInteger();
            svc.setNoticeListener(
                    (u, msg) -> {
                        noticeCalls.incrementAndGet();
                        throw new IllegalStateException("notice boom");
                    });
            long balanceBeforeBid = currency.balances.get(buyer);
            svc.placeBid(pBuyer, id, 1_000L);
            assertEquals(0, svc.activeLockCountForTest(), "exception inside noticeListener must unlock");
            assertTrue(noticeCalls.get() >= 1, "noticeListener must actually be invoked");
            assertEquals(balanceBeforeBid - 1_000L, currency.balances.get(buyer), "committed bid holds must NOT be released when notify throws");
            AuctionHouseStore.Listing afterBid = store.findById(id);
            assertNotNull(afterBid);
            assertEquals(1, afterBid.bidCount());
            assertEquals(1_000L, afterBid.currentBidMinor());
            assertEquals(OperationStatus.HELD, currency.holdsByOp.get(afterBid.netHoldOp()).status);
            svc.setNoticeListener(null);
        }
    }

    @Test
    void uuidAttemptKeysPreventIdempotencyConflictAfterRestart() throws Exception {
        Path dbPath = temp.resolve("uuid-keys.db");
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID poor = UUID.randomUUID();
        UUID rich = UUID.randomUUID();
        currency.balances.put(seller, 0L);
        currency.balances.put(poor, 960L); // enough for net 950, not tax 50 -> partial failure
        currency.balances.put(rich, 50_000L);
        currency.balances.put(TREASURY, 0L);

        Logger logger = Logger.getLogger("AuctionUuidKeyTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        String id = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();

        // Service #1: poor bidder attempts bid #1 and fails tax hold
        try (AuctionHouseStore store1 = new AuctionHouseStore(dbPath)) {
            store1.insertListing(
                    sampleListing(id, seller, "Seller", "DIAMOND", "ダイヤ", "MATERIAL", 1_000L, 5_000L, now, now + 60_000L));
            AuctionHouseService svc1 =
                    new AuctionHouseService(
                            economy, store1, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            svc1.placeBid(fakePlayer(poor, "Poor", false, new ArrayList<>()), id, 1_000L);
            assertEquals(0, store1.findById(id).bidCount());
            assertEquals(960L, currency.balances.get(poor));
        }

        // Service #2 (simulated restart, fresh in-memory state): rich bidder bids #1 then buys out
        try (AuctionHouseStore store2 = new AuctionHouseStore(dbPath)) {
            AuctionHouseService svc2 =
                    new AuctionHouseService(
                            economy, store2, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            Player pRich = fakePlayer(rich, "Rich", false, new ArrayList<>());
            svc2.placeBid(pRich, id, 1_000L);
            assertEquals(0, currency.idempotencyConflicts, "restart must never hit IDEMPOTENCY_CONFLICT");
            assertEquals(1, store2.findById(id).bidCount());

            svc2.buyNow(pRich, id);
            assertEquals(0, currency.idempotencyConflicts);
            assertEquals(AuctionHouseStore.STATUS_SOLD, store2.findById(id).status());
            assertEquals(
                    currency.holdKeys.size(),
                    currency.holdKeys.stream().distinct().count(),
                    "all attempt hold keys must be unique");
        }
    }

    @Test
    void postListingRuntimeExceptionRestoresItemAndRejectsZeroNetPrice() throws Exception {
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        Logger logger = Logger.getLogger("AuctionPostTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        UUID seller = UUID.randomUUID();

        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("post.db"))) {
            // 1. taxPercent=100 -> startMinor - tax == 0 rejected before touching inventory
            AuctionHouseService.Config fullTaxCfg =
                    new AuctionHouseService.Config(
                            true, 5, 200, 24, 1, 72, 60_000L, 60_000L, 5, 100, 500, 500_000L, 10_000_000_000L, 2);
            AuctionHouseService fullTaxSvc =
                    new AuctionHouseService(economy, store, pending, fullTaxCfg, logger, () -> true, Runnable::run);
            AtomicReference<ItemStack> hand1 = new AtomicReference<>(fakeSerializableStack(Material.DIAMOND, 1));
            List<String> taxMsgs = new ArrayList<>();
            Player pFullTax = fakePlayerWithHand(seller, "Seller", hand1, taxMsgs);
            assertFalse(fullTaxSvc.postListing(pFullTax, 1_000L, 0L, 24));
            assertNotNull(hand1.get(), "rejected zero-net start listing must not take item");
            assertTrue(taxMsgs.stream().anyMatch(m -> m.contains("受取額が0以下")));

            // 2. RuntimeException during store.insertListing restores item to player main hand
            AuctionHouseService svc =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            AtomicReference<ItemStack> hand2 = new AtomicReference<>(fakeSerializableStack(Material.DIAMOND_SWORD, 1));
            List<String> errMsgs = new ArrayList<>();
            Player pSeller = fakePlayerWithHand(seller, "Seller", hand2, errMsgs);
            store.beforeInsertForTest =
                    () -> {
                        assertNull(hand2.get(), "hand must be cleared before insertListing");
                        throw new IllegalStateException("simulated runtime boom");
                    };
            assertFalse(svc.postListing(pSeller, 1_000L, 5_000L, 24));
            store.beforeInsertForTest = null;
            assertNotNull(hand2.get(), "RuntimeException during insertListing must restore item to main hand");
            assertEquals(Material.DIAMOND_SWORD, hand2.get().getType());
            assertEquals(0, store.countActiveTotal());
            assertTrue(errMsgs.stream().anyMatch(m -> m.contains("返却しました")));
        }
    }

    @Test
    void guiListenerClickTypeFilteringLeftClickBuyoutConfirmAndSelfSkip() throws Exception {
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID buyer = UUID.randomUUID();
        currency.balances.put(seller, 0L);
        currency.balances.put(buyer, 2_000_000L);
        currency.balances.put(TREASURY, 0L);

        Logger logger = Logger.getLogger("AuctionGuiListenerTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("gui.db"))) {
            AuctionHouseService house =
                    new AuctionHouseService(
                            economy, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, Runnable::run);
            AuctionHouseGui gui = new AuctionHouseGui(house, null);
            AuctionHouseGuiListener listener = new AuctionHouseGuiListener(null, house, gui, null);

            long now = System.currentTimeMillis();
            // Listing with buyout=600_000 (>= threshold 500_000) and currentBid=590_000 -> minNext=619_500 >= buyout!
            String id = UUID.randomUUID().toString();
            store.insertListing(
                    new AuctionHouseStore.Listing(
                            id, seller, "Seller", "", "DIAMOND_SWORD", "高額剣", "WEAPON", 1,
                            "", "", false, 500_000L, 590_000L, 600_000L, null, null, 1, null, null, 0,
                            now, now + 60_000L, AuctionHouseStore.STATUS_ACTIVE, 0L));

            AuctionHouseGui.Holder holder =
                    new AuctionHouseGui.Holder(
                            buyer,
                            AuctionHouseGui.TAB_BROWSE,
                            AuctionHouseItemInspector.Category.ALL,
                            AuctionHouseStore.SortOrder.NEWEST,
                            "",
                            0,
                            1);
            holder.slotListingIds.put(AuctionHouseGui.CONTENT_START, id);
            Inventory topInv = fakeInventory(holder, AuctionHouseGui.SIZE);
            Inventory botInv = fakeInventory(null, 36);
            holder.inventory = topInv;

            List<String> buyerMsgs = new ArrayList<>();
            Player pBuyer = fakePlayer(buyer, "Buyer", false, buyerMsgs);
            InventoryView buyerView = fakeInventoryView(pBuyer, topInv, botInv);

            // 1. Disallowed click types (NUMBER_KEY, DOUBLE_CLICK, DROP, SHIFT_LEFT) are cancelled and ignored
            for (ClickType ignoredClick :
                    List.of(ClickType.NUMBER_KEY, ClickType.DOUBLE_CLICK, ClickType.DROP, ClickType.SHIFT_LEFT)) {
                InventoryClickEvent ev =
                        new InventoryClickEvent(
                                buyerView,
                                InventoryType.SlotType.CONTAINER,
                                AuctionHouseGui.CONTENT_START,
                                ignoredClick,
                                InventoryAction.NOTHING);
                listener.onClick(ev);
                assertTrue(ev.isCancelled(), ignoredClick + " must be cancelled");
            }
            assertTrue(buyerMsgs.isEmpty(), "ignored click types must not trigger bid/buyout/messages");
            assertEquals(AuctionHouseStore.STATUS_ACTIVE, store.findById(id).status());

            // 2. Left-click when minNext >= buyout MUST require 2-click confirmation
            InventoryClickEvent left1 =
                    new InventoryClickEvent(
                            buyerView,
                            InventoryType.SlotType.CONTAINER,
                            AuctionHouseGui.CONTENT_START,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            listener.onClick(left1);
            assertTrue(left1.isCancelled());
            assertEquals(AuctionHouseStore.STATUS_ACTIVE, store.findById(id).status(), "1st left-click must only prompt");
            assertTrue(buyerMsgs.stream().anyMatch(m -> m.contains("即決確認")));

            // 3. Seller clicking own listing skips buyout confirm and shows own-listing message directly
            List<String> sellerMsgs = new ArrayList<>();
            Player pSeller = fakePlayer(seller, "Seller", false, sellerMsgs);
            InventoryView sellerView = fakeInventoryView(pSeller, topInv, botInv);
            InventoryClickEvent selfRight =
                    new InventoryClickEvent(
                            sellerView,
                            InventoryType.SlotType.CONTAINER,
                            AuctionHouseGui.CONTENT_START,
                            ClickType.RIGHT,
                            InventoryAction.PICKUP_HALF);
            listener.onClick(selfRight);
            assertFalse(sellerMsgs.stream().anyMatch(m -> m.contains("即決確認")), "seller must skip buyout confirm");
            assertTrue(sellerMsgs.stream().anyMatch(m -> m.contains("自分の出品")));

            // 4. 2nd left-click by buyer confirms and completes buyout
            InventoryClickEvent left2 =
                    new InventoryClickEvent(
                            buyerView,
                            InventoryType.SlotType.CONTAINER,
                            AuctionHouseGui.CONTENT_START,
                            ClickType.LEFT,
                            InventoryAction.PICKUP_ALL);
            listener.onClick(left2);
            assertEquals(AuctionHouseStore.STATUS_SOLD, store.findById(id).status(), "2nd left-click must complete buyout");
            assertEquals(1_400_000L, currency.balances.get(buyer));
        }
    }

    @Test
    void lightweightPrefixIdsCompanionSummariesAsyncOffloadAndStopClearsClassic() throws Exception {
        IdempotentFakeCurrency currency = new IdempotentFakeCurrency();
        UUID seller = UUID.randomUUID();
        UUID viewer = UUID.randomUUID();
        currency.balances.put(viewer, 12_345L);
        Logger logger = Logger.getLogger("AuctionLightQueryTest");
        AuctionEconomy economy =
                new AuctionEconomy(
                        logger, "fugu_coin", 50, TREASURY, () -> Optional.of(currency), () -> Optional.of(CTX));
        AuctionPendingStore pending = new AuctionPendingStore(temp.toFile(), logger);

        ExecutorService mainExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "ah-test-main"));
        ExecutorService asyncExec = Executors.newSingleThreadExecutor(r -> new Thread(r, "ah-test-async"));
        try (AuctionHouseStore store = new AuctionHouseStore(temp.resolve("light.db"))) {
            long now = System.currentTimeMillis();
            store.insertListing(
                    sampleListingWithItem("aa11-0001", seller, "Alice", "HUGE_BLOB_1", "DIAMOND_SWORD", "剣A", "WEAPON", 1_000L, 5_000L, now, now + 60_000L));
            store.insertListing(
                    sampleListingWithItem("aa11-0002", seller, "Alice", "HUGE_BLOB_2", "DIAMOND", "ダイヤB", "MATERIAL", 2_000L, 0L, now + 1, now + 90_000L));
            store.insertListing(
                    sampleListingWithItem("bb22-0003", viewer, "Bob", "HUGE_BLOB_3", "IRON_INGOT", "鉄C", "MATERIAL", 500L, 0L, now + 2, now + 50_000L));
            store.updateBid("aa11-0002", 0, 2_500L, viewer, "Bob", "n1", "t1", 0, now + 90_000L);

            // Lightweight prefix ID queries
            assertEquals(List.of("aa11-0001", "aa11-0002"), store.listActiveIdsByPrefix("aa", 10));
            assertEquals(List.of("aa11-0001"), store.listActiveIdsByPrefix("aa", 1));
            assertEquals(List.of("aa11-0001"), store.listCancellableIdsByPrefix(seller, "aa", 10));
            assertEquals(List.of("aa11-0001", "bb22-0003"), store.listCancellableIdsByPrefix(null, "", 10));

            // Lightweight Companion summaries (omits item_b64)
            List<AuctionHouseStore.ListingSummary> allSum =
                    store.queryActiveSummaries(AuctionHouseItemInspector.Category.ALL, "", AuctionHouseStore.SortOrder.PRICE_ASC);
            assertEquals(List.of("bb22-0003", "aa11-0001", "aa11-0002"), allSum.stream().map(AuctionHouseStore.ListingSummary::id).toList());
            assertEquals(1, store.listActiveSummariesBySeller(viewer).size());

            // Companion bridge offloads balance/SQLite to asyncExec and dispatches sendPluginMessage on mainExec
            List<String> balanceThreads = new CopyOnWriteArrayList<>();
            CurrencyService threadTrackingCurrency =
                    new CurrencyService() {
                        @Override
                        public BalanceResult getBalance(BalanceRequest request) {
                            balanceThreads.add(Thread.currentThread().getName());
                            return currency.getBalance(request);
                        }

                        @Override
                        public PostingResult postSourceReward(PostingRequest request) {
                            return currency.postSourceReward(request);
                        }
                    };
            AuctionEconomy trackedEcon =
                    new AuctionEconomy(
                            logger, "fugu_coin", 50, TREASURY, () -> Optional.of(threadTrackingCurrency), () -> Optional.of(CTX));
            AuctionHouseService house =
                    new AuctionHouseService(
                            trackedEcon, store, pending, AuctionHouseService.Config.defaults(), logger, () -> true, mainExec);
            AuctionCompanionBridge bridge =
                    new AuctionCompanionBridge(null, house, null, null, logger, mainExec, asyncExec);

            CountDownLatch sentLatch = new CountDownLatch(1);
            List<String> sendThreads = new CopyOnWriteArrayList<>();
            AtomicReference<byte[]> sentPayload = new AtomicReference<>();
            Player pViewer = fakePlayerWithChannels(viewer, "Bob", Set.of(AuctionWireCodec.S2C_CHANNEL), sendThreads, sentPayload, sentLatch);

            bridge.open(pViewer, AuctionHouseGui.TAB_BROWSE, "");
            assertTrue(sentLatch.await(5, TimeUnit.SECONDS), "snapshot must be delivered");
            assertEquals(List.of("ah-test-async"), balanceThreads, "balance read must run on async thread");
            assertEquals(List.of("ah-test-main"), sendThreads, "sendPluginMessage must run on main thread");
            AuctionWireCodec.AuctionSnapshot decoded = AuctionWireCodec.decodeSnapshotS2C(sentPayload.get());
            assertEquals(12_345L, decoded.balanceMinor());
            assertEquals(3, decoded.listings().size());

            // stop() clears classicOptOut
            assertTrue(bridge.toggleClassic(pViewer));
            assertTrue(bridge.isClassic(viewer));
            bridge.stop();
            assertFalse(bridge.isClassic(viewer), "stop() must clear classicOptOut");
        } finally {
            mainExec.shutdownNow();
            asyncExec.shutdownNow();
        }
    }

    private static byte[] frameRaw(int magic, String json) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(5 + utf8.length);
        buf.putInt(magic);
        buf.put((byte) 1);
        buf.put(utf8);
        return buf.array();
    }

    private static AuctionHouseStore.Listing sampleListing(
            String id,
            UUID seller,
            String sellerName,
            String material,
            String displayName,
            String category,
            long start,
            long buyout,
            long created,
            long ends) {
        return sampleListingWithItem(
                id, seller, sellerName, "", material, displayName, category, start, buyout, created, ends);
    }

    private static AuctionHouseStore.Listing sampleListingWithItem(
            String id,
            UUID seller,
            String sellerName,
            String itemB64,
            String material,
            String displayName,
            String category,
            long start,
            long buyout,
            long created,
            long ends) {
        return new AuctionHouseStore.Listing(
                id,
                seller,
                sellerName,
                itemB64,
                material,
                displayName,
                category,
                1,
                "",
                "",
                false,
                start,
                0L,
                buyout,
                null,
                null,
                0,
                null,
                null,
                0,
                created,
                ends,
                AuctionHouseStore.STATUS_ACTIVE,
                0L);
    }

    private static PersistentDataContainerView fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) return false;
                                if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) return null;
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return false;
                        });
    }

    private static Player fakePlayer(UUID id, String name, boolean dead, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getName" -> name;
                                    case "isOnline" -> true;
                                    case "isDead" -> dead;
                                    case "hasPermission" -> true;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            if (args[0] instanceof Component comp) {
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

    private static final class FakeCurrency implements CurrencyService {
        record HoldRec(UUID buyer, UUID seller, long amount, String reason) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, HoldRec> openHolds = new HashMap<>();
        final List<String> holdKeys = new ArrayList<>();
        final AtomicInteger seq = new AtomicInteger(1);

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
            holdKeys.add(request.idempotencyKey().value());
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

    private static ItemStack fakeSerializableStack(Material type, int amount) {
        return new ItemStack() {
            private int qty = amount;

            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return qty;
            }

            @Override
            public void setAmount(int next) {
                this.qty = next;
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
            public byte[] serializeAsBytes() {
                return ("FAKE:" + type.name() + ":" + qty).getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public ItemStack clone() {
                return fakeSerializableStack(type, qty);
            }
        };
    }

    private static ItemStack fakeStackWithPdc(
            Material type, int amount, Map<NamespacedKey, Object> pdcStore) {
        PersistentDataContainer pdc = fakePdcContainer(pdcStore);
        ItemMeta meta =
                (ItemMeta)
                        Proxy.newProxyInstance(
                                ItemMeta.class.getClassLoader(),
                                new Class<?>[] {ItemMeta.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getPersistentDataContainer" -> pdc;
                                            case "getEnchants" -> Map.of();
                                            case "hasDisplayName" -> false;
                                            case "displayName" -> null;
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
        return new ItemStack() {
            @Override
            public Material getType() {
                return type;
            }

            @Override
            public int getAmount() {
                return amount;
            }

            @Override
            public boolean hasItemMeta() {
                return true;
            }

            @Override
            public ItemMeta getItemMeta() {
                return meta;
            }

            @Override
            public byte[] serializeAsBytes() {
                return ("FAKEPDC:" + type.name() + ":" + amount).getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public ItemStack clone() {
                return fakeStackWithPdc(type, amount, pdcStore);
            }
        };
    }

    private static PersistentDataContainer fakePdcContainer(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) return false;
                                if (args.length >= 2 && args[1] instanceof PersistentDataType<?, ?> t) {
                                    return t.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) return null;
                                if (args[1] instanceof PersistentDataType<?, ?> t
                                        && !t.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return false;
                        });
    }

    private static Player fakePlayerWithHand(
            UUID id, String name, AtomicReference<ItemStack> mainHand, List<String> messages) {
        PlayerInventory inv =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getItemInMainHand" -> mainHand.get();
                                            case "setItemInMainHand" -> {
                                                mainHand.set(args != null && args.length > 0 ? (ItemStack) args[0] : null);
                                                yield null;
                                            }
                                            case "addItem" -> new HashMap<Integer, ItemStack>();
                                            default -> {
                                                Class<?> ret = method.getReturnType();
                                                if (ret == boolean.class) yield false;
                                                if (ret == int.class) yield 0;
                                                yield null;
                                            }
                                        });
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
                                    case "hasPermission" -> true;
                                    case "getInventory" -> inv;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            if (args[0] instanceof Component comp) {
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

    private static Player fakePlayerWithChannels(
            UUID id,
            String name,
            Set<String> channels,
            List<String> sendThreads,
            AtomicReference<byte[]> sentPayload,
            CountDownLatch sentLatch) {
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
                                    case "hasPermission" -> true;
                                    case "getListeningPluginChannels" -> channels;
                                    case "sendPluginMessage" -> {
                                        sendThreads.add(Thread.currentThread().getName());
                                        if (args != null && args.length >= 3 && args[2] instanceof byte[] bytes) {
                                            sentPayload.set(bytes);
                                        }
                                        sentLatch.countDown();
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

    private static Inventory fakeInventory(org.bukkit.inventory.InventoryHolder holder, int size) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getHolder" -> holder;
                                    case "getSize" -> size;
                                    default -> {
                                        Class<?> ret = method.getReturnType();
                                        if (ret == boolean.class) yield false;
                                        if (ret == int.class) yield 0;
                                        yield null;
                                    }
                                });
    }

    private static InventoryView fakeInventoryView(Player player, Inventory top, Inventory bottom) {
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

    /** CurrencyService test double mirroring CurrencyCore idempotency, replay status, and fault injection. */
    private static final class IdempotentFakeCurrency implements CurrencyService {
        static final class HoldEntry {
            final OperationId opId;
            final UUID buyer;
            final UUID seller;
            final long amount;
            final String reason;
            final String payloadHash;
            OperationStatus status = OperationStatus.HELD;
            String settlementKey;

            HoldEntry(OperationId opId, UUID buyer, UUID seller, long amount, String reason, String payloadHash) {
                this.opId = opId;
                this.buyer = buyer;
                this.seller = seller;
                this.amount = amount;
                this.reason = reason;
                this.payloadHash = payloadHash;
            }
        }

        record SinkEntry(OperationId opId, String payloadHash) {}

        final Map<UUID, Long> balances = new HashMap<>();
        final Map<String, HoldEntry> holdsByOp = new HashMap<>();
        final Map<String, HoldEntry> holdsByKey = new HashMap<>();
        final Map<String, SinkEntry> sinksByKey = new HashMap<>();
        final List<String> holdKeys = new ArrayList<>();
        final AtomicInteger seq = new AtomicInteger(1);

        boolean failCapture;
        boolean failRelease;
        boolean failSink;
        boolean failFallbackSink;
        boolean failTreasuryHold;
        boolean throwSyncOnHold;
        boolean throwAsyncOnHold;
        boolean throwOnTaxHoldAsync;
        int captureAttemptCount;
        int sinkAttemptCount;
        int treasuryHoldAttemptCount;
        int idempotencyConflicts;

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
            sinkAttemptCount++;
            String key = request.idempotencyKey().value();
            if (failSink || (failFallbackSink && key.endsWith("-sink-fallback"))) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            String hash = request.playerId().value() + "|" + request.amount().amountMinor();
            SinkEntry existing = sinksByKey.get(key);
            if (existing != null) {
                if (!existing.payloadHash().equals(hash)) {
                    idempotencyConflicts++;
                    return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
                }
                return CompletableFuture.completedFuture(PostingResult.committed(existing.opId(), true));
            }
            UUID id = UUID.fromString(request.playerId().value());
            long bal = balances.getOrDefault(id, 0L);
            long amt = request.amount().amountMinor();
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(id, bal - amt);
            OperationId op = new OperationId("sink-" + seq.getAndIncrement());
            sinksByKey.put(key, new SinkEntry(op, hash));
            return CompletableFuture.completedFuture(PostingResult.committed(op, false));
        }

        @Override
        public CompletableFuture<PostingResult> holdFundsAsync(HoldRequest request) {
            String key = request.idempotencyKey().value();
            holdKeys.add(key);
            if (throwSyncOnHold) {
                throw new IllegalStateException("sync hold failure");
            }
            if (throwAsyncOnHold || (throwOnTaxHoldAsync && key.endsWith("-tax"))) {
                return CompletableFuture.failedFuture(new IllegalStateException("async hold failure"));
            }
            if (TREASURY.toString().equals(request.sellerId().value())) {
                treasuryHoldAttemptCount++;
                if (failTreasuryHold) {
                    return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
                }
            }
            String hash =
                    request.buyerId().value()
                            + "|"
                            + request.sellerId().value()
                            + "|"
                            + request.amount().amountMinor()
                            + "|"
                            + request.reason();
            HoldEntry existing = holdsByKey.get(key);
            if (existing != null) {
                if (!existing.payloadHash.equals(hash)) {
                    idempotencyConflicts++;
                    return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
                }
                return CompletableFuture.completedFuture(PostingResult.ok(existing.opId, existing.status, true));
            }
            UUID buyer = UUID.fromString(request.buyerId().value());
            UUID seller = UUID.fromString(request.sellerId().value());
            long amt = request.amount().amountMinor();
            long bal = balances.getOrDefault(buyer, 0L);
            if (bal < amt) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            balances.put(buyer, bal - amt);
            OperationId op = new OperationId("hold-" + seq.getAndIncrement());
            HoldEntry entry = new HoldEntry(op, buyer, seller, amt, request.reason(), hash);
            holdsByOp.put(op.value(), entry);
            holdsByKey.put(key, entry);
            return CompletableFuture.completedFuture(PostingResult.held(op, false));
        }

        @Override
        public CompletableFuture<PostingResult> captureHoldAsync(CaptureRequest request) {
            captureAttemptCount++;
            if (failCapture) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            HoldEntry entry = holdsByOp.get(request.holdOperationId().value());
            if (entry == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.NOT_FOUND));
            }
            if (entry.status == OperationStatus.COMMITTED) {
                if (request.idempotencyKey().value().equals(entry.settlementKey)) {
                    return CompletableFuture.completedFuture(PostingResult.committed(entry.opId, true));
                }
                idempotencyConflicts++;
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
            }
            if (entry.status != OperationStatus.HELD) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            entry.status = OperationStatus.COMMITTED;
            entry.settlementKey = request.idempotencyKey().value();
            balances.merge(entry.seller, entry.amount, Long::sum);
            return CompletableFuture.completedFuture(PostingResult.committed(entry.opId, false));
        }

        @Override
        public CompletableFuture<PostingResult> releaseHoldAsync(ReleaseRequest request) {
            if (failRelease) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.STALE_CONTROL_EPOCH));
            }
            HoldEntry entry = holdsByOp.get(request.holdOperationId().value());
            if (entry == null) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.NOT_FOUND));
            }
            if (entry.status == OperationStatus.RELEASED) {
                if (request.idempotencyKey().value().equals(entry.settlementKey)) {
                    return CompletableFuture.completedFuture(PostingResult.released(entry.opId, true));
                }
                idempotencyConflicts++;
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.IDEMPOTENCY_CONFLICT));
            }
            if (entry.status != OperationStatus.HELD) {
                return CompletableFuture.completedFuture(PostingResult.error(FuguErrorCode.VALIDATION_FAILED));
            }
            entry.status = OperationStatus.RELEASED;
            entry.settlementKey = request.idempotencyKey().value();
            balances.merge(entry.buyer, entry.amount, Long::sum);
            return CompletableFuture.completedFuture(PostingResult.released(entry.opId, false));
        }

        @Override
        public List<OpenHold> listOpenHolds(PlayerId buyerId, ControlContext controlContext) {
            List<OpenHold> out = new ArrayList<>();
            for (HoldEntry e : holdsByOp.values()) {
                if (e.status == OperationStatus.HELD && e.buyer.toString().equals(buyerId.value())) {
                    out.add(
                            new OpenHold(
                                    e.opId,
                                    buyerId,
                                    new PlayerId(e.seller.toString()),
                                    Money.ofMinor(CURRENCY, e.amount),
                                    e.reason));
                }
            }
            return out;
        }
    }
}

package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.villager.ShopCompanionBridge.SessionState;
import dev.fugu.villager.ShopCompanionBridge.SlotExpectation;
import dev.fugu.villager.ShopWireCodec.DeliveryCard;
import dev.fugu.villager.ShopWireCodec.SellEntry;
import dev.fugu.villager.ShopWireCodec.ShopSnapshot;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

class B158Lane3B1VillagerArbitrageAndSellTest {
    @Test
    void traderEnchantmentsDetectsTraderBoughtCursesAndOrdersSummaryCursesFirst() {
        assertFalse(TraderEnchantments.isTraderBought((ItemStack) null));
        assertFalse(TraderEnchantments.isTraderBought((PersistentDataContainerView) null));
        assertFalse(TraderEnchantments.isTraderBought(pdcFromMap(Map.of())));

        NamespacedKey traderBoughtKey =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE,
                        EnchantBridgeContract.TRADER_BOUGHT_KEY);
        NamespacedKey gachaKey =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE,
                        EnchantBridgeContract.GACHA_PRIZE_KEY);
        NamespacedKey sharpTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_sharpness");
        NamespacedKey unbreakTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_unbreaking");
        NamespacedKey bindTrue =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_binding_curse");
        NamespacedKey vanishTrue =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_vanishing_curse");

        assertTrue(TraderEnchantments.isTraderBought(pdcFromMap(Map.of(traderBoughtKey, (byte) 1))));

        ItemStack boughtSword =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Map.of(traderBoughtKey, (byte) 1, sharpTrue, 2048)));
        assertTrue(TraderEnchantments.isTraderBought(boughtSword));
        assertEquals(0, TraderEnchantments.nonCurseLevels(boughtSword).length);

        ItemStack gachaSword =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Map.of(gachaKey, (byte) 1, sharpTrue, 2048)));
        assertEquals(0, TraderEnchantments.nonCurseLevels(gachaSword).length);

        ItemStack bindingOnly =
                new FakeItemStack(
                        Material.DIAMOND_CHESTPLATE,
                        1,
                        new FakeItemMeta(Map.of(bindTrue, 1)));
        assertTrue(TraderEnchantments.hasBindingCurse(bindingOnly));
        assertFalse(TraderEnchantments.hasVanishingCurse(bindingOnly));
        assertTrue(TraderEnchantments.hasAnyCurse(bindingOnly));
        assertEquals(0, TraderEnchantments.nonCurseLevels(bindingOnly).length);

        ItemStack vanishingOnly =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Map.of(vanishTrue, 1)));
        assertFalse(TraderEnchantments.hasBindingCurse(vanishingOnly));
        assertTrue(TraderEnchantments.hasVanishingCurse(vanishingOnly));
        assertTrue(TraderEnchantments.hasAnyCurse(vanishingOnly));
        assertEquals(0, TraderEnchantments.nonCurseLevels(vanishingOnly).length);

        Map<NamespacedKey, Object> mixedPdc = new LinkedHashMap<>();
        mixedPdc.put(sharpTrue, 2048);
        mixedPdc.put(unbreakTrue, 500);
        mixedPdc.put(bindTrue, 1);
        mixedPdc.put(vanishTrue, 1);
        ItemStack mixedSword = new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(mixedPdc));

        int[] nonCurse = TraderEnchantments.nonCurseLevels(mixedSword);
        Arrays.sort(nonCurse);
        assertArrayEquals(new int[] {500, 2048}, nonCurse);
        assertTrue(TraderEnchantments.hasBindingCurse(mixedSword));
        assertTrue(TraderEnchantments.hasVanishingCurse(mixedSword));

        List<String> summary = TraderEnchantments.summaryLines(mixedSword, 6);
        assertEquals(4, summary.size());
        int lastCurseIdx = -1;
        int firstNonCurseIdx = Integer.MAX_VALUE;
        for (int i = 0; i < summary.size(); i++) {
            String line = summary.get(i);
            if (line.contains("束縛の呪い") || line.contains("消滅の呪い")) {
                lastCurseIdx = Math.max(lastCurseIdx, i);
            } else {
                firstNonCurseIdx = Math.min(firstNonCurseIdx, i);
            }
        }
        assertEquals(1, lastCurseIdx);
        assertTrue(firstNonCurseIdx > lastCurseIdx);

        List<String> capped = TraderEnchantments.summaryLines(mixedSword, 2);
        assertEquals(2, capped.size());
        assertTrue(capped.stream().allMatch(l -> l.contains("呪い")));
    }

    @Test
    void mailPayloadsPreserveExactCountsAndSaleLogBlocksEnchantBonus() {
        String returnPayload = TraderSellService.buildMailReturnPayload(32, "QUJD");
        assertTrue(returnPayload.contains("\"id\":\"fugu:trader_sell_return\""));
        assertTrue(returnPayload.contains("\"count\":32,"));
        assertFalse(returnPayload.contains("\"count\":1,"));
        assertTrue(returnPayload.contains("\"item_b64\":\"QUJD\""));
        assertTrue(TraderSellService.buildMailReturnPayload(0, "QUJD").contains("\"count\":1,"));

        String deliveryPayload = TraderDeliveryService.buildDeliveryMailPayload(16, "WFla");
        assertTrue(deliveryPayload.contains("\"id\":\"fugu:trader_delivery\""));
        assertTrue(deliveryPayload.contains("\"count\":16,"));
        assertFalse(deliveryPayload.contains("\"count\":1,"));
        assertTrue(deliveryPayload.contains("\"item_b64\":\"WFla\""));
        assertTrue(TraderDeliveryService.buildDeliveryMailPayload(-2, "WFla").contains("\"count\":1,"));

        PersistentDataContainerView plainPdc = pdcFromMap(Map.of());
        assertTrue(TraderSellService.shouldRecordVanillaSaleLog(false, plainPdc, 0L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, plainPdc, 4_500L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(true, plainPdc, 0L));

        ItemStack plainSword =
                new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of()));
        assertTrue(TraderSellService.shouldRecordVanillaSaleLog(false, plainSword, 0L));
        assertFalse(TraderSellService.shouldRecordVanillaSaleLog(false, plainSword, 1L));
    }

    @Test
    void traderSellServiceRejectsBindingCurseAndZeroesEmptyBagEnchantBonus() {
        NamespacedKey bindTrue =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_binding_curse");
        ItemStack boundSword =
                new FakeItemStack(
                        Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of(bindTrue, 1)));

        TraderSellService.SlotAppraisal rejected =
                TraderSellService.checkSellPreconditions(boundSword);
        assertNotNull(rejected);
        assertFalse(rejected.sellable());
        assertEquals(0L, rejected.unitSellMinor());
        assertEquals("束縛の呪い付きアイテムは売却できません", rejected.rejectReason());

        NamespacedKey bagInstance =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE,
                        EnchantBridgeContract.BAG_INSTANCE_KEY);
        PersistentDataContainerView cleanBag = pdcFromMap(Map.of(bagInstance, "bag-shell-1"));
        TraderSellService.SlotAppraisal bagAppraisal =
                TraderSellService.appraiseBagSlot(
                        cleanBag, true, true, 2_500_000L, 8_000, true, new int[] {2048}, 45, 2000, 2);
        assertTrue(bagAppraisal.sellable());
        assertEquals(2_000_000L, bagAppraisal.unitSellMinor());
        assertEquals(0L, bagAppraisal.enchantBonusMinor());
        assertEquals(0, bagAppraisal.enchantLevels());
    }

    @Test
    void shopWireCodecEncodesLegacyAndEnchantedCurseSellEntries() {
        SellEntry legacy =
                new SellEntry(0, "革", "LEATHER", 4, 800L, 800L, 0L, false, true, "");
        assertTrue(legacy.enchantSummary().isEmpty());
        assertFalse(legacy.cursed());

        SellEntry enchantedCursed =
                new SellEntry(
                        3,
                        "呪いの剣",
                        "DIAMOND_SWORD",
                        1,
                        12_500L,
                        8_000L,
                        4_500L,
                        false,
                        false,
                        "束縛の呪い付きアイテムは売却できません",
                        List.of("束縛の呪い", "ダメージ増加 Lv2048"),
                        true);

        ShopSnapshot snap =
                new ShopSnapshot(
                        true,
                        "SELL",
                        "blackmarket",
                        "ザン",
                        "闇市",
                        "blackmarket",
                        0,
                        "顔見知り",
                        0,
                        20,
                        0,
                        0,
                        50,
                        0,
                        4,
                        false,
                        false,
                        "NEUTRAL",
                        "何を持ってきた？",
                        0L,
                        2,
                        "",
                        0,
                        1,
                        "",
                        List.of(),
                        List.of(),
                        List.of(legacy, enchantedCursed),
                        DeliveryCard.EMPTY,
                        List.of());
        byte[] packet = ShopWireCodec.encodeSnapshotS2C(snap);
        String json =
                new String(
                        packet,
                        ShopWireCodec.HEADER_BYTES,
                        packet.length - ShopWireCodec.HEADER_BYTES,
                        StandardCharsets.UTF_8);
        assertTrue(json.contains("\"enchantSummary\":[]"));
        assertTrue(json.contains("\"cursed\":false"));
        assertTrue(
                json.contains("\"enchantSummary\":[\"束縛の呪い\",\"ダメージ増加 Lv2048\"]"));
        assertTrue(json.contains("\"cursed\":true"));
    }

    @Test
    void shopCompanionBridgeSessionGuardFingerprintAndSlotExpectation() {
        assertTrue(
                ShopCompanionBridge.isSellSessionMatch(
                        true, "SELL", "blackmarket", "blackmarket"));
        assertFalse(
                ShopCompanionBridge.isSellSessionMatch(
                        false, "SELL", "blackmarket", "blackmarket"));
        assertFalse(
                ShopCompanionBridge.isSellSessionMatch(
                        true, "BUY", "blackmarket", "blackmarket"));
        assertFalse(
                ShopCompanionBridge.isSellSessionMatch(true, "HUB", "", ""));
        assertFalse(
                ShopCompanionBridge.isSellSessionMatch(
                        true, "SELL", "blackmarket", "general"));
        assertFalse(ShopCompanionBridge.isValidSellSession(null, "blackmarket"));

        SessionState session = new SessionState();
        session.open = true;
        session.view = "SELL";
        session.traderId = "blackmarket";
        assertTrue(ShopCompanionBridge.isValidSellSession(session, "blackmarket"));
        assertFalse(ShopCompanionBridge.isValidSellSession(session, "general"));

        String fp1 =
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD",
                        Map.of("sharpness", 2048, "unbreaking", 500),
                        false,
                        false,
                        false,
                        0L);
        String fp2 =
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD",
                        Map.of("unbreaking", 500, "sharpness", 2048),
                        false,
                        false,
                        false,
                        0L);
        assertEquals(fp1, fp2);

        String fpBought =
                ShopCompanionBridge.computeSlotFingerprint(
                        "DIAMOND_SWORD",
                        Map.of("sharpness", 2048, "unbreaking", 500),
                        false,
                        true,
                        false,
                        0L);
        assertNotEquals(fp1, fpBought);

        SlotExpectation exp = new SlotExpectation("DIAMOND_SWORD", 2, 12_500L, fp1);
        assertTrue(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 2, 1, true, 12_500L, fp1));
        assertFalse(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 1, 2, true, 12_500L, fp1));
        assertFalse(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "IRON_SWORD", 2, 1, true, 12_500L, fp1));
        assertFalse(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 2, 1, true, 12_500L, fpBought));
        assertFalse(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 2, 1, true, 10_000L, fp1));
        assertFalse(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 2, 1, false, 12_500L, fp1));

        NamespacedKey sharpTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_sharpness");
        NamespacedKey boughtKey =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE,
                        EnchantBridgeContract.TRADER_BOUGHT_KEY);
        ItemStack fpItemA =
                new FakeItemStack(
                        Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of(sharpTrue, 2048)));
        ItemStack fpItemB =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Map.of(sharpTrue, 2048, boughtKey, (byte) 1)));
        String liveFpA = ShopCompanionBridge.slotFingerprint(fpItemA);
        String liveFpB = ShopCompanionBridge.slotFingerprint(fpItemB);
        assertFalse(liveFpA.isEmpty());
        assertNotEquals(liveFpA, liveFpB);
        assertEquals("", ShopCompanionBridge.slotFingerprint(null));
    }

    @Test
    void inventoryFitSimilarIgnoringBridgeStatLoreMergesRefreshedStack() {
        NamespacedKey statSig =
                new NamespacedKey(
                        EnchantBridgeContract.BRIDGE_NAMESPACE,
                        EnchantBridgeContract.STAT_LORE_SIG_KEY);
        NamespacedKey customTag = new NamespacedKey("fugu", "custom_tag");
        Component foreignLore = Component.text("カスタム銘文");
        Component oldBridgeLine =
                Component.text("ダメージ増加 Lv10")
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        Component newBridgeLine =
                Component.text("✦ 実効 ×1")
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);

        FakeItemMeta metaA =
                new FakeItemMeta(
                        List.of(foreignLore, oldBridgeLine),
                        EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                        Map.of(statSig, "sig-1", customTag, "ok"));
        FakeItemMeta metaB =
                new FakeItemMeta(
                        List.of(foreignLore, newBridgeLine),
                        EnumSet.of(ItemFlag.HIDE_STORED_ENCHANTS),
                        Map.of(statSig, "sig-2", customTag, "ok"));
        FakeItemMeta metaDifferent =
                new FakeItemMeta(
                        List.of(Component.text("別銘文"), newBridgeLine),
                        EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                        Map.of(statSig, "sig-2", customTag, "ok"));

        ItemStack slotStack = new FakeItemStack(Material.IRON_INGOT, 10, metaA);
        ItemStack rollbackStack = new FakeItemStack(Material.IRON_INGOT, 5, metaB);
        ItemStack differentStack = new FakeItemStack(Material.IRON_INGOT, 5, metaDifferent);

        assertFalse(slotStack.isSimilar(rollbackStack));
        assertTrue(InventoryFit.similarIgnoringBridgeStatLore(slotStack, rollbackStack));
        assertFalse(InventoryFit.similarIgnoringBridgeStatLore(slotStack, differentStack));

        ItemStack[] slots = new ItemStack[36];
        slots[0] = slotStack;
        PlayerInventory inv =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) -> {
                                    if ("getItem".equals(method.getName()) && args != null) {
                                        return slots[(int) args[0]];
                                    }
                                    if ("setItem".equals(method.getName()) && args != null) {
                                        slots[(int) args[0]] = (ItemStack) args[1];
                                        return null;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });

        List<ItemStack> leftover = InventoryFit.restoreToSlot(inv, 0, rollbackStack);
        assertTrue(leftover.isEmpty());
        assertEquals(15, slots[0].getAmount());
    }

    @Test
    void deliveryIdempotencyKeyIncludesPerCompletionNonce() {
        UUID playerId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        String nonceA = TraderDeliveryService.newDeliveryNonce();
        String nonceB = TraderDeliveryService.newDeliveryNonce();
        assertEquals(8, nonceA.length());
        assertEquals(8, nonceB.length());
        assertNotEquals(nonceA, nonceB);

        String idemA =
                TraderDeliveryService.buildDeliveryIdempotencyKey(
                        "2026-12-06", playerId, "weapons", nonceA);
        String idemB =
                TraderDeliveryService.buildDeliveryIdempotencyKey(
                        "2026-12-06", playerId, "weapons", nonceB);
        assertEquals("trader-delivery-2026-12-06-" + playerId + "-weapons-" + nonceA, idemA);
        assertNotEquals(idemA, idemB);
        assertNotEquals(idemA + "-item", idemB + "-item");

        // Patrol R2 P0: fail closed when state service is unavailable and never mint a nonce before completeDelivery succeeds.
        List<String> events = new ArrayList<>();
        assertNull(
                TraderDeliveryService.claimDeliveryIdempotencyKey(
                        false,
                        () -> {
                            events.add("complete");
                            return true;
                        },
                        () -> {
                            events.add("key");
                            return idemA;
                        }));
        assertTrue(events.isEmpty());

        assertNull(
                TraderDeliveryService.claimDeliveryIdempotencyKey(
                        true,
                        () -> {
                            events.add("complete_false");
                            return false;
                        },
                        () -> {
                            events.add("key_should_not_run");
                            return idemA;
                        }));
        assertEquals(List.of("complete_false"), events);

        events.clear();
        String claimed =
                TraderDeliveryService.claimDeliveryIdempotencyKey(
                        true,
                        () -> {
                            events.add("complete_true");
                            return true;
                        },
                        () -> {
                            events.add("key");
                            return idemB;
                        });
        assertEquals(idemB, claimed);
        assertEquals(List.of("complete_true", "key"), events);
    }

    @Test
    void enchantBonusStaysOutsideOracleBuyFloorDiscountAndQuoteIncludesEnchantBonus() {
        long oracleTotal = 10_000L;
        long enchantBonusBatch = 10_100L; // Sharpness 5 at base=45, scale=2
        long oracleFloorBase = oracleTotal + enchantBonusBatch;

        // Both fixed-price and oracle-multiplied items keep 100% of enchantBonusBatch outside minOracleBuyBps.
        long expectedFloor = (long) Math.ceil(oracleTotal * 0.92) + enchantBonusBatch; // 19,300
        assertEquals(19_300L, expectedFloor);

        long fixedBuy =
                TraderCatalog.applyFixedPriceWithOracleEnchantFloor(
                        15_000L, oracleTotal, enchantBonusBatch, 15_000L, 800, 1000, 9200, 8500);
        assertEquals(expectedFloor, fixedBuy);

        long oracleMultBuy =
                TraderCatalog.applyFixedPriceWithOracleEnchantFloor(
                        oracleFloorBase, oracleTotal, enchantBonusBatch, 0L, 800, 1000, 9200, 8500);
        assertEquals(expectedFloor, oracleMultBuy);

        TraderCatalog.TraderQuote quoteWithEnchant =
                new TraderCatalog.TraderQuote(
                        25_125L, oracleFloorBase, 1L, "trader:oracle+t0", 1.25, 0, 0, 0, false);
        assertEquals(25_125L, ShopCompanionBridge.preDiscountMinor(quoteWithEnchant));

        TraderDefinition fixedEnchanted =
                new TraderDefinition(
                        "weapons",
                        "ガルド",
                        "武器屋",
                        "WEAPONSMITH",
                        "PLAINS",
                        "weapons",
                        1.0,
                        false,
                        false,
                        List.of(
                                new TraderItem(
                                        Material.IRON_SWORD,
                                        1,
                                        1,
                                        15_000L,
                                        null,
                                        "sharpness",
                                        5,
                                        0)),
                        List.of(),
                        List.of());
        assertTrue(
                TraderCatalog.validateNoArbitrage(
                                List.of(fixedEnchanted),
                                TraderProgression.defaults(),
                                m -> m == Material.IRON_SWORD ? 10_000L : null,
                                45,
                                2000,
                                2,
                                null)
                        .isEmpty());

        NamespacedKey sharpTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_sharpness");
        ItemStack enchantedFixed =
                new FakeItemStack(
                        Material.IRON_SWORD, 1, new FakeItemMeta(Map.of(sharpTrue, 5)));
        ItemStack stamped = TraderEnchantments.stampTraderBought(enchantedFixed);
        assertTrue(TraderEnchantments.isTraderBought(stamped));
        assertEquals(0, TraderEnchantments.nonCurseLevels(stamped).length);
    }

    @Test
    void buyTradeLogSkipsEnchantedAndBagItems() {
        TraderItem plainItem = new TraderItem(Material.IRON_SWORD, 1, 8, 50_000L, null, null, 1, 0);
        TraderItem enchantedItem =
                new TraderItem(Material.IRON_SWORD, 1, 2, 500_000L, null, "sharpness", 3, 3);
        TraderItem bagItem =
                new TraderItem(
                        Material.BUNDLE, 1, 2, 2_500_000L, null, null, 1, 0, false, "bag", "COMMON");
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(null));
        assertTrue(VillagerPurchaseService.shouldRecordBuyTradeLog(plainItem));
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(enchantedItem));
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(bagItem));

        VillagerPricing pricing = new VillagerPricing(2, 100L, 45, 2000);
        NamespacedKey sharpTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_sharpness");
        NamespacedKey bindTrue =
                new NamespacedKey(EnchantBridgeContract.PDC_NAMESPACE, "enchant_true_binding_curse");
        ItemStack plainStack = new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of()));
        ItemStack enchantedStack =
                new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of(sharpTrue, 5)));
        ItemStack curseOnlyStack =
                new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of(bindTrue, 1)));
        ItemStack airStack = new FakeItemStack(Material.AIR, 1, null);

        assertTrue(VillagerPurchaseService.shouldRecordBuyTradeLog(pricing, plainStack));
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(pricing, enchantedStack));
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(pricing, curseOnlyStack));
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(pricing, airStack));
        assertFalse(VillagerPurchaseService.shouldRecordBuyTradeLog(pricing, null));
    }

    @Test
    void villagerPricingAirChecksWorkOfflineWithoutRegistryAccess() {
        VillagerPricing pricing = new VillagerPricing(2, 100L, 45, 2000);
        assertEquals("empty", pricing.valueOf(null).source());
        assertEquals("empty", pricing.valueOf(new FakeItemStack(Material.AIR, 1, null)).source());
        assertEquals("empty", pricing.valueOf(new FakeItemStack(Material.CAVE_AIR, 1, null)).source());
        assertFalse(VillagerPricing.isEmeraldBuy(null));
    }

    @Test
    void shopCompanionBridgeDetectsRenamedStackBagInstanceSwapAndCountMismatch() {
        NamespacedKey bagInstance =
                new NamespacedKey(
                        EnchantBridgeContract.PDC_NAMESPACE,
                        EnchantBridgeContract.BAG_INSTANCE_KEY);
        ItemStack plainSword = new FakeItemStack(Material.DIAMOND_SWORD, 1, new FakeItemMeta(Map.of()));
        ItemStack renamedSword =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Component.text("偽物の剣"), List.of(), EnumSet.noneOf(ItemFlag.class), Map.of()));
        assertNotEquals(
                ShopCompanionBridge.slotFingerprint(plainSword),
                ShopCompanionBridge.slotFingerprint(renamedSword));

        ItemStack bagA =
                new FakeItemStack(
                        Material.BUNDLE, 1, new FakeItemMeta(Map.of(bagInstance, "bag-uuid-1")));
        ItemStack bagB =
                new FakeItemStack(
                        Material.BUNDLE, 1, new FakeItemMeta(Map.of(bagInstance, "bag-uuid-2")));
        assertNotEquals(
                ShopCompanionBridge.slotFingerprint(bagA),
                ShopCompanionBridge.slotFingerprint(bagB));

        String fp = ShopCompanionBridge.slotFingerprint(plainSword);
        SlotExpectation exp = new SlotExpectation("DIAMOND_SWORD", 2, 10_000L, fp);
        assertTrue(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 2, 1, true, 10_000L, fp));
        assertFalse(
                ShopCompanionBridge.matchesSlotExpectation(
                        exp, "DIAMOND_SWORD", 3, 1, true, 10_000L, fp));
    }

    @Test
    void haggleConfigBoundsAreParsedAndHonoredByArbitrageValidation() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("haggle.max-discount-bps", 500);
        cfg.set("haggle.min-oracle-buy-bps", 9600);
        cfg.set("haggle.min-fixed-buy-bps", 9000);
        TraderHaggleRules.HaggleConfig parsed = TraderHaggleRules.HaggleConfig.fromConfig(cfg);
        assertEquals(500, parsed.maxDiscountBps());
        assertEquals(9600, parsed.minOracleBuyBps());
        assertEquals(9000, parsed.minFixedBuyBps());

        TraderProgression highSellProgression =
                new TraderProgression(
                        TraderProgression.DEFAULT_TIERS,
                        TraderProgression.DEFAULT_DISCOUNTS,
                        1,
                        1,
                        TraderProgression.DEFAULT_BASIC_LIMIT_BASE,
                        TraderProgression.DEFAULT_BASIC_LIMIT_PER_TIER,
                        TraderProgression.DEFAULT_DELIVERY_SECRET,
                        9_500,
                        TraderProgression.DEFAULT_SELL_REP_PER_SALE,
                        TraderProgression.DEFAULT_SELL_REP_DAILY_CAP);
        TraderDefinition def =
                new TraderDefinition(
                        "ores",
                        "ores",
                        "ores",
                        "TOOLSMITH",
                        "PLAINS",
                        "",
                        1.0,
                        false,
                        false,
                        List.of(new TraderItem(Material.DIAMOND, 1, 1, 10_000L, null, null, 1, 0)),
                        List.of(),
                        List.of());
        assertEquals(
                1,
                TraderCatalog.validateNoArbitrage(
                                List.of(def),
                                highSellProgression,
                                m -> 10_000L,
                                45,
                                2000,
                                2,
                                1000,
                                9200,
                                8500,
                                null)
                        .size());
        assertEquals(
                0,
                TraderCatalog.validateNoArbitrage(
                                List.of(def),
                                highSellProgression,
                                m -> 10_000L,
                                45,
                                2000,
                                2,
                                parsed.maxDiscountBps(),
                                parsed.minOracleBuyBps(),
                                parsed.minFixedBuyBps(),
                                null)
                        .size());
    }

    @Test
    void villagerTradeGuiListenerOnClickUsesHighPriorityAndIgnoreCancelled() throws Exception {
        Method onClick =
                VillagerTradeGuiListener.class.getDeclaredMethod(
                        "onClick", InventoryClickEvent.class);
        EventHandler handler = onClick.getAnnotation(EventHandler.class);
        assertNotNull(handler);
        assertEquals(EventPriority.HIGH, handler.priority());
        assertTrue(handler.ignoreCancelled());
    }

    private static PersistentDataContainerView pdcFromMap(Map<NamespacedKey, Object> store) {
        return pdcProxy(new LinkedHashMap<>(store));
    }

    private static PersistentDataContainer pdcProxy(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("Type mismatch");
                                }
                                return val;
                            }
                            if ("set".equals(name) && args != null && args.length >= 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length >= 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            throw new UnsupportedOperationException(name);
                        });
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;
        private FakeItemMeta meta;

        FakeItemStack(Material type, int amount, FakeItemMeta meta) {
            this.type = type;
            this.amount = amount;
            this.meta = meta == null ? null : meta.copy();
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
        public boolean isEmpty() {
            return amount <= 0;
        }

        @Override
        public int getMaxStackSize() {
            return type == Material.IRON_INGOT ? 64 : 1;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta == null ? null : meta.asProxy();
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            if (itemMeta == null) {
                this.meta = null;
            }
            return true;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            if (this == stack) {
                return true;
            }
            if (!(stack instanceof FakeItemStack other) || this.type != other.type) {
                return false;
            }
            if (this.meta == null && other.meta == null) {
                return true;
            }
            if (this.meta == null || other.meta == null) {
                return false;
            }
            return Objects.equals(this.meta.lore, other.meta.lore)
                    && Objects.equals(this.meta.flags, other.meta.flags)
                    && Objects.equals(this.meta.pdc, other.meta.pdc);
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, meta);
        }
    }

    private static final class FakeItemMeta {
        Component displayName;
        List<Component> lore;
        final Set<ItemFlag> flags;
        final Map<NamespacedKey, Object> pdc;

        FakeItemMeta(Map<NamespacedKey, Object> pdc) {
            this(null, List.of(), EnumSet.noneOf(ItemFlag.class), pdc);
        }

        FakeItemMeta(List<Component> lore, Set<ItemFlag> flags, Map<NamespacedKey, Object> pdc) {
            this(null, lore, flags, pdc);
        }

        FakeItemMeta(
                Component displayName,
                List<Component> lore,
                Set<ItemFlag> flags,
                Map<NamespacedKey, Object> pdc) {
            this.displayName = displayName;
            this.lore = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            this.flags = flags == null ? EnumSet.noneOf(ItemFlag.class) : EnumSet.copyOf(flags);
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
        }

        FakeItemMeta copy() {
            return new FakeItemMeta(displayName, lore, flags, pdc);
        }

        @SuppressWarnings("unchecked")
        ItemMeta asProxy() {
            PersistentDataContainer pdcProxy = pdcProxy(pdc);
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            new Class<?>[] {ItemMeta.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "hasDisplayName", "hasCustomName" -> displayName != null;
                                        case "displayName", "customName" -> displayName;
                                        case "hasLore" -> lore != null && !lore.isEmpty();
                                        case "lore" -> {
                                            if (args != null && args.length == 1) {
                                                List<Component> next = (List<Component>) args[0];
                                                lore = next == null ? new ArrayList<>() : new ArrayList<>(next);
                                                yield null;
                                            }
                                            yield List.copyOf(lore);
                                        }
                                        case "getEnchants" -> Map.of();
                                        case "getItemFlags" -> Set.copyOf(flags);
                                        case "removeItemFlags" -> {
                                            if (args != null && args.length == 1 && args[0] instanceof ItemFlag[] arr) {
                                                for (ItemFlag f : arr) {
                                                    flags.remove(f);
                                                }
                                            }
                                            yield null;
                                        }
                                        case "getPersistentDataContainer" -> pdcProxy;
                                        default -> throw new UnsupportedOperationException(method.getName());
                                    });
        }
    }
}

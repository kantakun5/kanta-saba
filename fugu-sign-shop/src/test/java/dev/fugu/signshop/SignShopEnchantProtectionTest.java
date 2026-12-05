package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.ids.CurrencyId;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SignShopEnchantProtectionTest {
    @TempDir Path temp;

    @Test
    void chestStockMatchesToleratesStatLoreSigAndRejectsRealDifferences() {
        Map<NamespacedKey, Object> tmplPdc = new LinkedHashMap<>();
        tmplPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        tmplPdc.put(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1);
        tmplPdc.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "v10|old");
        tmplPdc.put(NamespacedKey.fromString("fuguenchantbridge:unbreaking_base_max"), 1561);

        List<Component> oldStatLore =
                List.of(
                        Component.text("✦ 実効 ×1"),
                        Component.text("— 攻撃 —"),
                        Component.text("ダメージ増加 Lv2048  +1024.5ダメ"));
        FakeItemMeta tmplMeta =
                new FakeItemMeta(
                        Component.text("妖刀"),
                        oldStatLore,
                        EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                        10,
                        1561,
                        tmplPdc);
        ItemStack template = new FakeItemStack(Material.DIAMOND_SWORD, 1, tmplMeta);

        // Candidate refreshed by FuguEnchantBridge (new stat_lore_sig + updated stat lore + HIDE_ENCHANTS toggled)
        Map<NamespacedKey, Object> refreshedPdc = new LinkedHashMap<>(tmplPdc);
        refreshedPdc.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "v11-bind|new");
        List<Component> newStatLore =
                List.of(
                        Component.text("✦ 実効 ×1"),
                        Component.text("耐久 1551/1561"),
                        Component.text("— 攻撃 —"),
                        Component.text("ダメージ増加 Lv2048  +1024.5ダメ"),
                        Component.text("※ 攻撃はメイン×オフ乗算 / 防御は合算のみ"));
        FakeItemMeta refreshedMeta =
                new FakeItemMeta(
                        Component.text("妖刀"),
                        newStatLore,
                        EnumSet.noneOf(ItemFlag.class),
                        10,
                        1561,
                        refreshedPdc);
        ItemStack refreshed = new FakeItemStack(Material.DIAMOND_SWORD, 1, refreshedMeta);
        assertFalse(refreshed.isSimilar(template), "isSimilar must differ due to stat_lore_sig/lore");
        assertTrue(ChestStock.matches(refreshed, template), "stat_lore_sig refresh must match");

        // Pure enchant key map check (without Enchantment.<clinit>)
        assertTrue(
                ChestStock.matchesMetaParts(
                        refreshedMeta.asProxy(),
                        tmplMeta.asProxy(),
                        Map.of("minecraft:sharpness", 255),
                        Map.of("minecraft:sharpness", 255),
                        Map.of(),
                        Map.of()));
        assertFalse(
                ChestStock.matchesMetaParts(
                        refreshedMeta.asProxy(),
                        tmplMeta.asProxy(),
                        Map.of("minecraft:sharpness", 200),
                        Map.of("minecraft:sharpness", 255),
                        Map.of(),
                        Map.of()),
                "different vanilla enchant level must be rejected");
        assertFalse(
                ChestStock.matchesMetaParts(
                        refreshedMeta.asProxy(),
                        tmplMeta.asProxy(),
                        Map.of(),
                        Map.of(),
                        Map.of("minecraft:sharpness", 200),
                        Map.of("minecraft:sharpness", 255)),
                "different stored enchant level must be rejected");

        // Reject: different true enchant level in PDC
        Map<NamespacedKey, Object> lowerTruePdc = new LinkedHashMap<>(refreshedPdc);
        lowerTruePdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 500);
        ItemStack lowerTrue =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("妖刀"),
                                newStatLore,
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                10,
                                1561,
                                lowerTruePdc));
        assertFalse(ChestStock.matches(lowerTrue, template));

        // Reject: missing gacha_prize
        Map<NamespacedKey, Object> noGachaPdc = new LinkedHashMap<>(refreshedPdc);
        noGachaPdc.remove(NamespacedKey.fromString("fugu:gacha_prize"));
        ItemStack noGacha =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("妖刀"),
                                newStatLore,
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                10,
                                1561,
                                noGachaPdc));
        assertFalse(ChestStock.matches(noGacha, template));

        // Reject: different durability damage
        ItemStack moreDamaged =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("妖刀"),
                                newStatLore,
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                25,
                                1561,
                                refreshedPdc));
        assertFalse(ChestStock.matches(moreDamaged, template));

        // Reject: different display name
        ItemStack renamed =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("偽物"),
                                newStatLore,
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                10,
                                1561,
                                refreshedPdc));
        assertFalse(ChestStock.matches(renamed, template));

        // Reject: different non-stat PDC key
        Map<NamespacedKey, Object> otherBaseMax = new LinkedHashMap<>(refreshedPdc);
        otherBaseMax.put(NamespacedKey.fromString("fuguenchantbridge:unbreaking_base_max"), 2031);
        ItemStack diffPdc =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("妖刀"),
                                newStatLore,
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                10,
                                1561,
                                otherBaseMax));
        assertFalse(ChestStock.matches(diffPdc, template));

        // Reject: non-stat-lore difference when neither has stat_lore_sig/stat-lore
        ItemStack plainA =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Component.text("A"), List.of(), EnumSet.noneOf(ItemFlag.class), 0, 1561, Map.of()));
        ItemStack plainB =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(Component.text("B"), List.of(), EnumSet.noneOf(ItemFlag.class), 0, 1561, Map.of()));
        assertFalse(ChestStock.matches(plainA, plainB));
    }

    @Test
    void reserveFromInventoriesReturnsAndDeliversActualPulledItemInsteadOfTemplateClone() {
        Logger logger = Logger.getLogger("SignShopRealDeliveryTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService service =
                new ShopPurchaseService(
                        null,
                        store,
                        new CurrencyId("fugu_coin"),
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.randomUUID(),
                        logger,
                        Runnable::run);

        Map<NamespacedKey, Object> tmplPdc = new LinkedHashMap<>();
        tmplPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        tmplPdc.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "old-sig");
        ItemStack template =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("真剣"),
                                List.of(Component.text("✦ 実効 ×1")),
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                0,
                                1561,
                                tmplPdc));

        Map<NamespacedKey, Object> chestPdc = new LinkedHashMap<>(tmplPdc);
        chestPdc.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "refreshed-sig");
        ItemStack actualInChest =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        2,
                        new FakeItemMeta(
                                Component.text("真剣"),
                                List.of(Component.text("✦ 実効 ×1"), Component.text("耐久 1561/1561")),
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS),
                                0,
                                1561,
                                chestPdc));

        ItemStack[] chestSlots = new ItemStack[27];
        chestSlots[0] = actualInChest;
        Inventory chestInv = fakeInventory(chestSlots);

        ItemStack[] buyerSlots = new ItemStack[36];
        PlayerInventory buyerInv = fakePlayerInventory(buyerSlots);
        List<String> msgs = new ArrayList<>();
        Player buyer = fakePlayer(UUID.randomUUID(), buyerInv, msgs);

        ShopPurchaseService.Reserved reserved =
                service.reserveFromInventories(buyer, chestInv, template, true);
        assertNotNull(reserved);
        assertTrue(reserved.fromChest());
        assertNotSame(template, reserved.item());
        assertEquals(1, reserved.item().getAmount());
        assertEquals(
                "refreshed-sig",
                reserved.item()
                        .getItemMeta()
                        .getPersistentDataContainer()
                        .get(
                                NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"),
                                PersistentDataType.STRING),
                "reserved item must preserve actual chest item metadata, not template.clone()");
        assertEquals(1, chestSlots[0].getAmount());

        ShopRecord shop =
                new ShopRecord(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Owner",
                        "world",
                        0,
                        64,
                        0,
                        0,
                        64,
                        1,
                        template,
                        500L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false);
        assertTrue(service.deliverReserved(buyer, shop, reserved));
        assertNotNull(buyerSlots[0]);
        assertEquals(
                "refreshed-sig",
                buyerSlots[0]
                        .getItemMeta()
                        .getPersistentDataContainer()
                        .get(
                                NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"),
                                PersistentDataType.STRING),
                "delivered item must be the real item pulled from chest");
    }

    @Test
    void richItemPreviewTwoClickConfirmationAndCleanupWorkProperly() {
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ConfirmTest"));
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        AtomicLong nowMs = new AtomicLong(10_000L);
        ShopListener listener = new ShopListener(null, store, null, pricing, nowMs::get);

        // Plain unenchanted, unrenamed, non-gacha item -> 1-click immediate purchase
        ItemStack plainStick = new FakeItemStack(Material.STICK, 1, null);
        assertFalse(ItemNames.isHighRisk(plainStick));
        ShopRecord plainShop = shopRecord(plainStick, ShopMode.SELL, 100L);
        List<Component> plainMsgs = new ArrayList<>();
        Player buyer = fakePlayerWithComponents(UUID.randomUUID(), plainMsgs);
        assertTrue(
                listener.handleCustomerLeftClick(
                        buyer, plainShop, pricing.quoteFor(plainShop), nowMs.get()));
        assertEquals(0, listener.pendingConfirmationCountForTest());

        // High-risk item: renamed + >255 enchant + gacha_prize -> 2-click confirmation within 5s
        Map<NamespacedKey, Object> riskPdc = new LinkedHashMap<>();
        riskPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        riskPdc.put(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1);
        PersistentDataContainer riskPdcProxy = fakePdc(riskPdc);

        assertTrue(
                ItemNames.isHighRiskParts(
                        false, Map.of("minecraft:sharpness", 255), Map.of(), riskPdcProxy));
        assertTrue(
                ItemNames.isHighRiskParts(
                        false, Map.of(), Map.of("minecraft:sharpness", 255), fakePdc(Map.of())));

        Component purePreview =
                ItemNames.itemPreviewFromParts(
                        Material.WOODEN_SWORD,
                        "木の剣",
                        Component.text("伝説の剣"),
                        Map.of("minecraft:sharpness", 255),
                        riskPdcProxy,
                        "2044/2049");
        String pureText = plain(purePreview);
        assertTrue(pureText.contains("伝説の剣"));
        assertTrue(pureText.contains("WOODEN_SWORD"));
        assertTrue(pureText.contains("[ガチャ景品]"));
        HoverEvent<?> pureHover = purePreview.hoverEvent();
        assertNotNull(pureHover);
        String pureHoverText = plain((Component) pureHover.value());
        assertTrue(pureHoverText.contains("実素材: WOODEN_SWORD"));
        assertTrue(pureHoverText.contains("sharpness Lv2048"));
        assertTrue(pureHoverText.contains("耐久: 2044/2049"));
        assertTrue(pureHoverText.contains("[ガチャ景品・査定ボーナス対象外]"));

        ItemStack highRisk =
                new FakeItemStack(
                        Material.WOODEN_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("伝説の剣"),
                                List.of(),
                                EnumSet.noneOf(ItemFlag.class),
                                5,
                                2049,
                                riskPdc));
        assertTrue(ItemNames.isHighRisk(highRisk));

        ShopRecord riskShop = shopRecord(highRisk, ShopMode.SELL, 500L);
        List<Component> riskMsgs = new ArrayList<>();
        Player riskBuyer = fakePlayerWithComponents(UUID.randomUUID(), riskMsgs);

        // 1st click -> prompts and records pending confirmation
        assertFalse(
                listener.handleCustomerLeftClick(
                        riskBuyer, riskShop, pricing.quoteFor(riskShop), nowMs.get()));
        assertTrue(listener.hasPendingConfirmationForTest(riskBuyer.getUniqueId(), riskShop.shopId()));
        assertTrue(
                riskMsgs.stream()
                        .map(SignShopEnchantProtectionTest::plain)
                        .anyMatch(s -> s.contains("5秒以内にもう一度左クリックで購入確定")));

        // 2nd click after >5s expires and re-prompts instead of purchasing
        nowMs.addAndGet(5_001L);
        riskMsgs.clear();
        assertFalse(
                listener.handleCustomerLeftClick(
                        riskBuyer, riskShop, pricing.quoteFor(riskShop), nowMs.get()));
        assertTrue(listener.hasPendingConfirmationForTest(riskBuyer.getUniqueId(), riskShop.shopId()));

        // 2nd click within 5s completes purchase and cleans up entry
        nowMs.addAndGet(2_500L);
        assertTrue(
                listener.handleCustomerLeftClick(
                        riskBuyer, riskShop, pricing.quoteFor(riskShop), nowMs.get()));
        assertFalse(listener.hasPendingConfirmationForTest(riskBuyer.getUniqueId(), riskShop.shopId()));
        assertEquals(0, listener.pendingConfirmationCountForTest());

        // Quit cleans up pending confirmation for that player only
        Player otherBuyer = fakePlayerWithComponents(UUID.randomUUID(), new ArrayList<>());
        assertFalse(
                listener.handleCustomerLeftClick(
                        riskBuyer, riskShop, pricing.quoteFor(riskShop), nowMs.get()));
        assertFalse(
                listener.handleCustomerLeftClick(
                        otherBuyer, riskShop, pricing.quoteFor(riskShop), nowMs.get()));
        assertEquals(2, listener.pendingConfirmationCountForTest());
        listener.onQuit(
                new PlayerQuitEvent(
                        riskBuyer, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        assertFalse(listener.hasPendingConfirmationForTest(riskBuyer.getUniqueId(), riskShop.shopId()));
        assertTrue(listener.hasPendingConfirmationForTest(otherBuyer.getUniqueId(), riskShop.shopId()));

        // Right-click inspection & /fugushop info include hover preview & true details
        List<Component> inspectMsgs = new ArrayList<>();
        listener.sendInspectionMessage(
                fakePlayerWithComponents(UUID.randomUUID(), inspectMsgs),
                riskShop,
                pricing.quoteFor(riskShop));
        assertTrue(inspectMsgs.stream().anyMatch(SignShopEnchantProtectionTest::hasHover));
        String inspectHover =
                inspectMsgs.stream()
                        .map(SignShopEnchantProtectionTest::findHoverText)
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse("");
        assertTrue(inspectHover.contains("実素材: WOODEN_SWORD"));
        assertTrue(inspectHover.contains("耐久: 2044/2049"));
        assertTrue(inspectHover.contains("[ガチャ景品・査定ボーナス対象外]"));
        assertTrue(
                inspectMsgs.stream()
                        .map(SignShopEnchantProtectionTest::plain)
                        .anyMatch(s -> s.contains("耐久: 2044/2049")));

        List<Component> infoMsgs = SignShopPlugin.buildShopInfoMessages(riskShop, pricing, 3);
        assertTrue(infoMsgs.stream().anyMatch(SignShopEnchantProtectionTest::hasHover));
        assertTrue(infoMsgs.stream().anyMatch(c -> plain(c).contains("実素材: WOODEN_SWORD")));
        assertTrue(infoMsgs.stream().anyMatch(c -> plain(c).contains("耐久: 2044/2049")));
        assertTrue(
                infoMsgs.stream()
                        .anyMatch(c -> plain(c).contains("[ガチャ景品・査定ボーナス対象外]")));
    }

    @Test
    void baitAndSwitchChangesInvalidateConfirmAndBuyHighRiskRequiresTwoClicks() {
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("BaitSwitchTest"));
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        AtomicLong nowMs = new AtomicLong(20_000L);
        ShopListener listener = new ShopListener(null, store, null, pricing, nowMs::get);

        Map<NamespacedKey, Object> riskPdc = new LinkedHashMap<>();
        riskPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        ItemStack swordA =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("神剣A"),
                                List.of(),
                                EnumSet.noneOf(ItemFlag.class),
                                0,
                                1561,
                                riskPdc));
        UUID shopId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        ShopRecord shopV1 =
                new ShopRecord(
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
                        swordA,
                        500L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false);
        List<Component> msgs = new ArrayList<>();
        Player buyer = fakePlayerWithComponents(UUID.randomUUID(), msgs);

        // 1st click records v1 terms
        assertFalse(listener.handleCustomerLeftClick(buyer, shopV1, pricing.quoteFor(shopV1), nowMs.get()));

        // Owner raises price within 5s -> 2nd click MUST reject & re-prompt!
        nowMs.addAndGet(1_000L);
        msgs.clear();
        ShopRecord shopPriceChanged =
                new ShopRecord(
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
                        swordA,
                        9_999_00L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false);
        assertFalse(
                listener.handleCustomerLeftClick(
                        buyer, shopPriceChanged, pricing.quoteFor(shopPriceChanged), nowMs.get()));
        assertTrue(
                msgs.stream()
                        .map(SignShopEnchantProtectionTest::plain)
                        .anyMatch(s -> s.contains("店の内容または価格が変更")));
        assertTrue(listener.hasPendingConfirmationForTest(buyer.getUniqueId(), shopId));

        // Owner swaps item template within 5s -> MUST also reject & re-prompt!
        nowMs.addAndGet(1_000L);
        msgs.clear();
        ItemStack swordB =
                new FakeItemStack(
                        Material.WOODEN_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("神剣A"),
                                List.of(),
                                EnumSet.noneOf(ItemFlag.class),
                                0,
                                59,
                                Map.of()));
        ShopRecord shopItemChanged = shopPriceChanged.withOffer(swordB, 9_999_00L, PricingMode.MANUAL);
        assertFalse(
                listener.handleCustomerLeftClick(
                        buyer, shopItemChanged, pricing.quoteFor(shopItemChanged), nowMs.get()));
        assertTrue(
                msgs.stream()
                        .map(SignShopEnchantProtectionTest::plain)
                        .anyMatch(s -> s.contains("店の内容または価格が変更")));

        // Confirming unchanged new terms within 5s succeeds
        nowMs.addAndGet(1_000L);
        assertTrue(
                listener.handleCustomerLeftClick(
                        buyer, shopItemChanged, pricing.quoteFor(shopItemChanged), nowMs.get()));

        // P1-R2-1: swapping high-risk -> plain DIRT during 5s confirm window rejects the stale 2nd click
        assertFalse(
                listener.handleCustomerLeftClick(
                        buyer, shopV1, pricing.quoteFor(shopV1), nowMs.get()));
        assertTrue(listener.hasPendingConfirmationForTest(buyer.getUniqueId(), shopId));
        nowMs.addAndGet(500L);
        msgs.clear();
        ItemStack plainDirt = new FakeItemStack(Material.DIRT, 1, null);
        ShopRecord swappedPlainShop = shopV1.withOffer(plainDirt, 100_000_00L, PricingMode.MANUAL);
        assertFalse(
                listener.handleCustomerLeftClick(
                        buyer, swappedPlainShop, pricing.quoteFor(swappedPlainShop), nowMs.get()));
        assertTrue(
                msgs.stream()
                        .map(SignShopEnchantProtectionTest::plain)
                        .anyMatch(s -> s.contains("店の内容または価格が変更")));
        assertFalse(listener.hasPendingConfirmationForTest(buyer.getUniqueId(), shopId));
        // Subsequent intentional click proceeds as normal 1-click plain trade
        assertTrue(
                listener.handleCustomerLeftClick(
                        buyer, swappedPlainShop, pricing.quoteFor(swappedPlainShop), nowMs.get()));

        // BUY mode: plain item is 1-click, high-risk item requires 2-click confirm
        ItemStack plainStick = new FakeItemStack(Material.STICK, 1, null);
        ShopRecord plainBuyShop = shopRecord(plainStick, ShopMode.BUY, 100L);
        assertTrue(
                listener.handleCustomerLeftClick(
                        buyer, plainBuyShop, pricing.quoteFor(plainBuyShop), nowMs.get()));

        ShopRecord highRiskBuyShop = shopRecord(swordA, ShopMode.BUY, 100L);
        msgs.clear();
        assertFalse(
                listener.handleCustomerLeftClick(
                        buyer, highRiskBuyShop, pricing.quoteFor(highRiskBuyShop), nowMs.get()));
        assertTrue(
                msgs.stream()
                        .map(SignShopEnchantProtectionTest::plain)
                        .anyMatch(s -> s.contains("5秒以内にもう一度左クリックで売却確定")));
        nowMs.addAndGet(1_000L);
        assertTrue(
                listener.handleCustomerLeftClick(
                        buyer, highRiskBuyShop, pricing.quoteFor(highRiskBuyShop), nowMs.get()));
    }

    @Test
    void normalizeForStatMatchAndListPdcAndBuyModeSafetyGuardsWork() {
        // P1-3: normalizeForStatMatch strips stat_lore_sig, stat lore, HIDE_ENCHANTS while keeping custom lore & LIST PDC
        Map<NamespacedKey, Object> pdcA = new LinkedHashMap<>();
        pdcA.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "sig-old");
        pdcA.put(NamespacedKey.fromString("fugu:custom_tags"), List.of("alpha", "beta"));
        ItemStack itemA =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("銘刀"),
                                List.of(
                                        Component.text("非統計フレーバー"),
                                        Component.text("✦ 実効 ×1"),
                                        Component.text("耐久 1561/1561")),
                                EnumSet.of(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES),
                                0,
                                1561,
                                pdcA));

        Map<NamespacedKey, Object> pdcB = new LinkedHashMap<>();
        pdcB.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "sig-new");
        pdcB.put(NamespacedKey.fromString("fugu:custom_tags"), List.of("alpha", "beta"));
        ItemStack itemB =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                Component.text("銘刀"),
                                List.of(
                                        Component.text("非統計フレーバー"),
                                        Component.text("✦ 実効 ×1"),
                                        Component.text("— 攻撃 —")),
                                EnumSet.of(ItemFlag.HIDE_ATTRIBUTES),
                                0,
                                1561,
                                pdcB));

        assertFalse(itemA.isSimilar(itemB));
        ItemStack normA = ChestStock.normalizeForStatMatch(itemA);
        ItemStack normB = ChestStock.normalizeForStatMatch(itemB);
        assertTrue(normA.isSimilar(normB), "normalized items with matching custom lore & LIST PDC must be isSimilar");
        assertEquals(
                List.of(Component.text("非統計フレーバー")),
                normA.getItemMeta().lore(),
                "non-stat lore must be preserved");

        // LIST PDC difference must be rejected by offline matchesMetaParts too
        Map<NamespacedKey, Object> pdcC = new LinkedHashMap<>(pdcB);
        pdcC.put(NamespacedKey.fromString("fugu:custom_tags"), List.of("alpha", "gamma"));
        FakeItemMeta metaC =
                new FakeItemMeta(
                        Component.text("銘刀"),
                        List.of(Component.text("非統計フレーバー"), Component.text("✦ 実効 ×1")),
                        EnumSet.of(ItemFlag.HIDE_ATTRIBUTES),
                        0,
                        1561,
                        pdcC);
        assertFalse(
                ChestStock.matchesMetaParts(
                        metaC.asProxy(), itemA.getItemMeta(), Map.of(), Map.of(), Map.of(), Map.of()));

        // P1-5: PlayerInventory armor (36..39) and offhand (40) are NEVER scanned or pulled
        ItemStack[] allPlayerSlots = new ItemStack[41];
        ItemStack stickTemplate = new FakeItemStack(Material.STICK, 1, null);
        allPlayerSlots[38] = new FakeItemStack(Material.STICK, 1, null); // armor slot
        allPlayerSlots[40] = new FakeItemStack(Material.STICK, 1, null); // offhand slot
        PlayerInventory playerInvOnlyArmorOffhand = fakeFullPlayerInventory(allPlayerSlots);
        assertEquals(0, ChestStock.countSimilar(playerInvOnlyArmorOffhand, stickTemplate));
        assertEquals(null, ChestStock.removeOneMatching(playerInvOnlyArmorOffhand, stickTemplate));
        assertEquals(0, ChestStock.removeSimilar(playerInvOnlyArmorOffhand, stickTemplate, 1));
        assertNotNull(allPlayerSlots[38], "armor slot must remain untouched");
        assertNotNull(allPlayerSlots[40], "offhand slot must remain untouched");

        // P1-5: BINDING_CURSE rejected in BUY mode
        Map<NamespacedKey, Object> bindPdc = new LinkedHashMap<>();
        bindPdc.put(NamespacedKey.fromString("fugu:enchant_true_binding_curse"), 5);
        ItemStack boundSword =
                new FakeItemStack(
                        Material.DIAMOND_SWORD,
                        1,
                        new FakeItemMeta(
                                null, List.of(), EnumSet.noneOf(ItemFlag.class), 0, 1561, bindPdc));
        assertTrue(ShopPurchaseService.hasBindingCurse(boundSword));
        assertNotNull(ShopPurchaseService.rejectForMode(boundSword, false));
        assertEquals(null, ShopPurchaseService.rejectForMode(boundSword, true));
        assertTrue(
                ShopPurchaseService.hasBindingCurseParts(
                        Map.of("minecraft:binding_curse", 1), Map.of(), null));

        // P1-4: BUY mode chest capacity check on actual pulled item aborts & refunds safely
        Logger logger = Logger.getLogger("BuyChestCapacityTest");
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), logger);
        ShopPricing pricing = new ShopPricing(2, 100L, false);
        ShopPurchaseService service =
                new ShopPurchaseService(
                        null,
                        store,
                        new CurrencyId("fugu_coin"),
                        0L,
                        pricing,
                        2,
                        50,
                        UUID.randomUUID(),
                        logger,
                        Runnable::run);

        Map<NamespacedKey, Object> tmplSigPdc = new LinkedHashMap<>();
        tmplSigPdc.put(NamespacedKey.fromString("fugu:enchant_true_efficiency"), 2048);
        tmplSigPdc.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "old-sig");
        ItemStack stackableTemplate =
                new FakeItemStack(
                        Material.ENCHANTED_BOOK,
                        1,
                        new FakeItemMeta(
                                null,
                                List.of(Component.text("✦ 実効 ×1")),
                                EnumSet.noneOf(ItemFlag.class),
                                0,
                                null,
                                tmplSigPdc));
        // Full 27-slot chest: 26 full stacks of 64 + 1 partial stack of 1 template (canAddOne(template)=true, canAddOne(pulled)=false)
        ItemStack[] chestSlots = new ItemStack[27];
        for (int i = 0; i < 26; i++) {
            ItemStack full = stackableTemplate.clone();
            full.setAmount(64);
            chestSlots[i] = full;
        }
        chestSlots[26] = stackableTemplate.clone(); // amount 1
        Inventory chestInv = fakeInventory(chestSlots);
        assertTrue(ChestStock.canAddOne(chestInv, stackableTemplate));

        Map<NamespacedKey, Object> sellerSigPdc = new LinkedHashMap<>(tmplSigPdc);
        sellerSigPdc.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "refreshed-sig");
        ItemStack sellerBook =
                new FakeItemStack(
                        Material.ENCHANTED_BOOK,
                        1,
                        new FakeItemMeta(
                                null,
                                List.of(Component.text("✦ 実効 ×1"), Component.text("採掘+4194305")),
                                EnumSet.noneOf(ItemFlag.class),
                                0,
                                null,
                                sellerSigPdc));
        ItemStack[] sellerStorage = new ItemStack[41];
        sellerStorage[0] = sellerBook;
        PlayerInventory sellerInv = fakeFullPlayerInventory(sellerStorage);
        List<String> buyMsgs = new ArrayList<>();
        Player seller = fakePlayer(UUID.randomUUID(), sellerInv, buyMsgs);

        assertEquals(null, service.reserveFromInventories(seller, chestInv, stackableTemplate, false));
        assertTrue(buyMsgs.stream().anyMatch(m -> m.contains("店のチェストに入りませんでした")));
        assertNotNull(sellerStorage[0], "pulled item must be refunded back to seller");
        assertEquals(1, chestSlots[26].getAmount(), "chest partial slot must stay untouched");
    }

    private static ShopRecord shopRecord(ItemStack template, ShopMode mode, long priceMinor) {
        return new ShopRecord(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Owner",
                "world",
                10,
                64,
                10,
                10,
                64,
                9,
                template,
                priceMinor,
                mode,
                PricingMode.MANUAL,
                null,
                null,
                false);
    }

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    private static boolean hasHover(Component c) {
        return findHoverText(c) != null;
    }

    private static String findHoverText(Component c) {
        if (c == null) {
            return null;
        }
        if (c.hoverEvent() != null && c.hoverEvent().value() instanceof Component hoverComp) {
            return plain(hoverComp);
        }
        for (Component child : c.children()) {
            String found = findHoverText(child);
            if (found != null) {
                return found;
            }
        }
        return null;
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
        public int getMaxStackSize() {
            return (type == Material.DIAMOND_SWORD || type == Material.WOODEN_SWORD) ? 1 : 64;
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
        public boolean setItemMeta(ItemMeta next) {
            if (next == null) {
                this.meta = null;
                return true;
            }
            if (this.meta != null) {
                // Proxy mutates backing FakeItemMeta fields directly
                return true;
            }
            return false;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            return obj instanceof FakeItemStack other
                    && this.amount == other.amount
                    && this.isSimilar(other);
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            if (this == stack) {
                return true;
            }
            if (!(stack instanceof FakeItemStack other)) {
                return false;
            }
            if (this.type != other.type) {
                return false;
            }
            if (this.meta == null && other.meta == null) {
                return true;
            }
            if (this.meta == null || other.meta == null) {
                return false;
            }
            return Objects.equals(this.meta.displayName, other.meta.displayName)
                    && Objects.equals(this.meta.lore, other.meta.lore)
                    && Objects.equals(this.meta.flags, other.meta.flags)
                    && this.meta.damage == other.meta.damage
                    && Objects.equals(this.meta.maxDamage, other.meta.maxDamage)
                    && Objects.equals(this.meta.pdc, other.meta.pdc);
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, meta);
        }
    }

    private static final class FakeItemMeta {
        final Component displayName;
        List<Component> lore;
        final Set<ItemFlag> flags;
        final int damage;
        final Integer maxDamage;
        final Map<NamespacedKey, Object> pdc;

        FakeItemMeta(
                Component displayName,
                List<Component> lore,
                Set<ItemFlag> flags,
                int damage,
                Integer maxDamage,
                Map<NamespacedKey, Object> pdc) {
            this.displayName = displayName;
            this.lore = lore == null ? new ArrayList<>() : new ArrayList<>(lore);
            this.flags = flags == null ? EnumSet.noneOf(ItemFlag.class) : EnumSet.copyOf(flags);
            this.damage = damage;
            this.maxDamage = maxDamage;
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
        }

        FakeItemMeta copy() {
            return new FakeItemMeta(displayName, lore, flags, damage, maxDamage, pdc);
        }

        ItemMeta asProxy() {
            PersistentDataContainer pdcProxy = fakePdc(pdc);
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            new Class<?>[] {Damageable.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "hasDisplayName", "hasCustomName" ->
                                                displayName != null;
                                        case "displayName", "customName" -> displayName;
                                        case "hasLore" -> !lore.isEmpty();
                                        case "lore" -> {
                                            if (args != null && args.length == 1) {
                                                @SuppressWarnings("unchecked")
                                                List<? extends Component> next =
                                                        (List<? extends Component>) args[0];
                                                lore =
                                                        next == null
                                                                ? new ArrayList<>()
                                                                : new ArrayList<>(next);
                                                yield null;
                                            }
                                            yield List.copyOf(lore);
                                        }
                                        case "getEnchants" -> Map.of();
                                        case "hasEnchants" -> false;
                                        case "getItemFlags" -> flags;
                                        case "removeItemFlags" -> {
                                            if (args != null
                                                    && args.length == 1
                                                    && args[0] instanceof ItemFlag[] rem) {
                                                for (ItemFlag f : rem) {
                                                    flags.remove(f);
                                                }
                                            }
                                            yield null;
                                        }
                                        case "hasDamage" -> damage > 0;
                                        case "getDamage" -> damage;
                                        case "hasMaxDamage" -> maxDamage != null;
                                        case "getMaxDamage" -> maxDamage != null ? maxDamage : 0;
                                        case "getPersistentDataContainer" -> pdcProxy;
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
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
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static Inventory fakeInventory(ItemStack[] slots) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) -> handleInventoryMethod(slots, method.getName(), args, method.getReturnType()));
    }

    private static PlayerInventory fakePlayerInventory(ItemStack[] slots) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) -> handleInventoryMethod(slots, method.getName(), args, method.getReturnType()));
    }

    private static PlayerInventory fakeFullPlayerInventory(ItemStack[] allSlots41) {
        return (PlayerInventory)
                Proxy.newProxyInstance(
                        PlayerInventory.class.getClassLoader(),
                        new Class<?>[] {PlayerInventory.class},
                        (proxy, method, args) -> {
                            if ("getStorageContents".equals(method.getName())) {
                                return Arrays.copyOf(allSlots41, 36);
                            }
                            if ("addItem".equals(method.getName())) {
                                ItemStack[] storage = Arrays.copyOf(allSlots41, 36);
                                Object res =
                                        handleInventoryMethod(
                                                storage, "addItem", args, method.getReturnType());
                                System.arraycopy(storage, 0, allSlots41, 0, 36);
                                return res;
                            }
                            return handleInventoryMethod(
                                    allSlots41, method.getName(), args, method.getReturnType());
                        });
    }

    private static Object handleInventoryMethod(
            ItemStack[] slots, String name, Object[] args, Class<?> returnType) {
        return switch (name) {
            case "getContents", "getStorageContents" -> slots;
            case "setItem" -> {
                slots[((Number) args[0]).intValue()] = (ItemStack) args[1];
                yield null;
            }
            case "addItem" -> {
                Map<Integer, ItemStack> leftover = new HashMap<>();
                ItemStack[] toAdd = (ItemStack[]) args[0];
                for (int idx = 0; idx < toAdd.length; idx++) {
                    ItemStack item = toAdd[idx];
                    if (item == null || item.getAmount() <= 0) {
                        continue;
                    }
                    boolean placed = false;
                    for (int s = 0; s < slots.length; s++) {
                        if (slots[s] == null || ItemNames.isAir(slots[s].getType())) {
                            slots[s] = item.clone();
                            placed = true;
                            break;
                        }
                    }
                    if (!placed) {
                        leftover.put(idx, item);
                    }
                }
                yield leftover;
            }
            default -> defaultReturn(returnType);
        };
    }

    private static Player fakePlayer(UUID id, PlayerInventory inv, List<String> messages) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "isOnline" -> true;
                                    case "getInventory" -> inv;
                                    case "sendMessage" -> {
                                        if (args != null && args.length > 0 && args[0] != null) {
                                            if (args[0] instanceof Component comp) {
                                                messages.add(plain(comp));
                                            } else {
                                                messages.add(args[0].toString());
                                            }
                                        }
                                        yield null;
                                    }
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Player fakePlayerWithComponents(UUID id, List<Component> messages) {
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
                                            if (args[0] instanceof Component comp) {
                                                messages.add(comp);
                                            } else {
                                                messages.add(Component.text(args[0].toString()));
                                            }
                                        }
                                        yield null;
                                    }
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }
}

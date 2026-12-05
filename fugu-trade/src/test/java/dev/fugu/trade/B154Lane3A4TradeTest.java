package dev.fugu.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.junit.jupiter.api.Test;

class B154Lane3A4TradeTest {
    @Test
    void tradeListenersOnClickUsesHighPriorityAndIgnoreCancelled() throws Exception {
        EventHandler annotation =
                TradeListeners.class
                        .getDeclaredMethod("onClick", InventoryClickEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(annotation);
        assertEquals(EventPriority.HIGH, annotation.priority());
        assertTrue(annotation.ignoreCancelled());
    }

    @Test
    void tradeEnchantInspectorResolvesOver255BooksAndCurses() {
        Map<NamespacedKey, Object> pdcMap = new LinkedHashMap<>();
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 512);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_level"), 1);
        pdcMap.put(NamespacedKey.fromString("fugu:enchant_true_key"), "minecraft:binding_curse");

        TradeEnchantInspector.Inspection ins =
                TradeEnchantInspector.inspect(
                        true, Map.of("sharpness", 255, "mending", 1), pdcView(pdcMap));
        assertTrue(ins.enchantedBook());
        assertTrue(ins.hasOver255());
        assertEquals(2048, ins.effectiveEnchants().get("sharpness"));
        assertEquals(1, ins.effectiveEnchants().get("mending"));
        assertTrue(ins.hasVanishingCurse());
        assertEquals(512, ins.vanishingLevel());
        assertTrue(ins.hasBindingCurse());
        assertEquals(1, ins.bindingLevel());
        assertTrue(ins.hasAnyCurse());

        TradeEnchantInspector.Inspection vanillaBook =
                TradeEnchantInspector.inspect(true, Map.of("unbreaking", 3), pdcView(Map.of()));
        assertTrue(vanillaBook.enchantedBook());
        assertFalse(vanillaBook.hasOver255());
        assertFalse(vanillaBook.hasAnyCurse());
        assertEquals(3, vanillaBook.effectiveEnchants().get("unbreaking"));
    }

    @Test
    void tradeServiceRejectsBindingCurseAndFiltersVanishingOnKeepInventoryDeath() {
        Map<NamespacedKey, Object> bindingPdc =
                Map.of(NamespacedKey.fromString("fugu:enchant_true_binding_curse"), 1);
        assertTrue(TradeEnchantInspector.hasBindingCurse(Map.of(), pdcView(bindingPdc)));
        String reject = TradeService.rejectPlaceReason(true, null);
        assertNotNull(reject);
        assertTrue(reject.contains("束縛の呪い"));
        assertNull(TradeService.rejectPlaceReason(false, null));

        // keepInventory == true must still strip VANISHING_CURSE items before pending-items.yml
        record PendingEntry(String name, boolean vanishing) {}
        List<PendingEntry> kept =
                TradeService.filterNonVanishing(
                        List.of(
                                new PendingEntry("safe_diamond", false),
                                new PendingEntry("cursed_sword", true),
                                new PendingEntry("safe_emerald", false)),
                        PendingEntry::vanishing);
        assertEquals(2, kept.size());
        assertFalse(kept.stream().anyMatch(PendingEntry::vanishing));
    }

    @Test
    void tradeGuiPartnerViewAndConfirmButtonWarnOnOver255AndCurses() {
        List<Component> existing =
                List.of(Component.text("元のアイテム説明", NamedTextColor.GRAY));
        TradeEnchantInspector.Inspection over255AndCurse =
                TradeEnchantInspector.inspect(
                        false,
                        Map.of("sharpness", 255),
                        pdcView(
                                Map.of(
                                        NamespacedKey.fromString("fugu:enchant_true_sharpness"),
                                        2048,
                                        NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"),
                                        300)));

        List<Component> lore = TradeGui.buildPartnerViewLore(existing, over255AndCurse);
        List<String> plainLines = lore.stream().map(B154Lane3A4TradeTest::plain).toList();
        assertEquals("元のアイテム説明", plainLines.get(0));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("ダメージ増加 Lv2048")));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("消滅の呪い Lv300") && s.contains("全ロスト危険")));
        assertTrue(plainLines.stream().anyMatch(s -> s.contains("相手の提示（閲覧のみ）")));
        assertTrue(
                lore.stream()
                        .anyMatch(
                                c ->
                                        plain(c).contains("消滅の呪い Lv300")
                                                && NamedTextColor.RED.equals(c.color())));
        // All appended TradeGui lines (index 1..end) must carry LORE_INSERTION_TRADE
        for (int i = 1; i < lore.size(); i++) {
            assertEquals(EnchantBridgeContract.LORE_INSERTION_TRADE, lore.get(i).insertion());
        }

        // Bridge-marked item skips duplicate enchant lines, still shows RED curse warning
        List<Component> bridgeExisting =
                List.of(
                        Component.text("✦ 実効 ダメージ増加 Lv2048", NamedTextColor.AQUA)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE));
        List<Component> bridgeLore = TradeGui.buildPartnerViewLore(bridgeExisting, over255AndCurse);
        List<String> bridgePlain = bridgeLore.stream().map(B154Lane3A4TradeTest::plain).toList();
        assertFalse(bridgePlain.stream().anyMatch(s -> s.contains("✦ ダメージ増加 Lv2048")));
        assertTrue(bridgePlain.stream().anyMatch(s -> s.contains("消滅の呪い Lv300")));

        // ENCHANTED_BOOK (<= 255) also shows true stored enchants
        TradeEnchantInspector.Inspection book =
                TradeEnchantInspector.inspect(true, Map.of("mending", 1), pdcView(Map.of()));
        List<Component> bookLore = TradeGui.buildPartnerViewLore(List.of(), book);
        assertTrue(bookLore.stream().anyMatch(c -> plain(c).contains("修繕 Lv1")));

        // CONFIRM button summarizes partner curses & >255 items
        List<Component> confirmWarnings =
                TradeGui.buildConfirmWarningLines(List.of(over255AndCurse, book));
        assertEquals(2, confirmWarnings.size());
        assertEquals(NamedTextColor.RED, confirmWarnings.get(0).color());
        assertTrue(plain(confirmWarnings.get(0)).contains("呪い付きアイテム 1 件"));
        assertTrue(plain(confirmWarnings.get(1)).contains("高Lv(>255)エンチャント 1 件"));
    }

    private static String plain(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component);
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}

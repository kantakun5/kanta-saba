package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

class B154ChestStockLoreMarkerTest {
    @Test
    void stripStatLoreWithBridgeInsertionPreservesForeignLoreBeforeAndAfter() {
        Component before = Component.text("カスタム説明");
        Component bridgeHeader =
                Component.text("✦ 実効 ×1").insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        Component bridgeBody =
                Component.text("ダメージ増加 Lv2048")
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        Component affixTail =
                Component.text("攻撃+ 10%").insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX);
        Component bagTail =
                Component.text("容量 54").insertion(EnchantBridgeContract.LORE_INSERTION_BAG);

        List<Component> stripped =
                ChestStock.stripStatLore(
                        List.of(before, bridgeHeader, bridgeBody, affixTail, bagTail));
        assertEquals(List.of(before, affixTail, bagTail), stripped);

        // hasStatLoreOrSig recognizes Bridge insertion even without stat_lore_sig PDC or legacy header text.
        Component unlabeledBridge =
                Component.text("耐久 1561/1561")
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE);
        assertTrue(ChestStock.hasStatLoreOrSig(fakeMetaWithLore(List.of(unlabeledBridge))));
    }

    @Test
    void legacyStrippingIsBoundedByFooterAndStopsBeforeAffixOrBagLore() {
        Component before = Component.text("銘文");
        Component header = Component.text(EnchantBridgeContract.LEGACY_BRIDGE_HEADER_FULL + " ×1");
        Component statBody = Component.text("ダメージ増加 Lv100");
        Component footer = Component.text(EnchantBridgeContract.LEGACY_BRIDGE_FOOTER);
        Component afterFooter = Component.text("イベント配布品");

        assertEquals(
                List.of(before, afterFooter),
                ChestStock.stripStatLore(List.of(before, header, statBody, footer, afterFooter)));

        // Legacy block without footer must still stop before affix / bag insertion tags.
        Component affix =
                Component.text("レアリティ: レア").insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX);
        Component bag =
                Component.text("バックパック").insertion(EnchantBridgeContract.LORE_INSERTION_BAG);
        assertEquals(
                List.of(before, affix),
                ChestStock.stripStatLore(List.of(before, header, statBody, affix)));
        assertEquals(
                List.of(before, bag),
                ChestStock.stripStatLore(List.of(before, header, statBody, bag)));
    }

    @Test
    void nonStatFlagsEqualIgnoresHideStoredEnchantsAndHideEnchants() {
        assertTrue(
                ChestStock.nonStatFlagsEqual(
                        EnumSet.of(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_STORED_ENCHANTS),
                        EnumSet.noneOf(ItemFlag.class)));
        assertTrue(
                ChestStock.nonStatFlagsEqual(
                        EnumSet.of(ItemFlag.HIDE_STORED_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES),
                        EnumSet.of(ItemFlag.HIDE_ATTRIBUTES)));
        assertFalse(
                ChestStock.nonStatFlagsEqual(
                        EnumSet.of(ItemFlag.HIDE_STORED_ENCHANTS, ItemFlag.HIDE_ATTRIBUTES),
                        EnumSet.of(ItemFlag.HIDE_STORED_ENCHANTS)));
    }

    private static ItemMeta fakeMetaWithLore(List<Component> lore) {
        PersistentDataContainer pdc =
                (PersistentDataContainer) Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            if ("getKeys".equals(method.getName())) {
                                return Set.<NamespacedKey>of();
                            }
                            if ("has".equals(method.getName())) {
                                return false;
                            }
                            return null;
                        });
        return (ItemMeta) Proxy.newProxyInstance(
                ItemMeta.class.getClassLoader(),
                new Class<?>[] {ItemMeta.class},
                (proxy, method, args) ->
                        switch (method.getName()) {
                            case "hasLore" -> lore != null && !lore.isEmpty();
                            case "lore" -> lore;
                            case "getEnchants" -> Map.of();
                            case "getPersistentDataContainer" -> pdc;
                            default -> method.getReturnType() == boolean.class ? false : null;
                        });
    }
}

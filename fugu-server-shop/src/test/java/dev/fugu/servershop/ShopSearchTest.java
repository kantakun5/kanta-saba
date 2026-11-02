package dev.fugu.servershop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class ShopSearchTest {
    private static final List<ShopCatalog.Category> CATEGORIES =
            List.of(
                    new ShopCatalog.Category(
                            "ores",
                            "鉱石",
                            Material.DIAMOND,
                            List.of(Material.COAL, Material.IRON_INGOT, Material.DIAMOND)),
                    new ShopCatalog.Category(
                            "crops",
                            "作物",
                            Material.BREAD,
                            List.of(Material.WHEAT, Material.CARROT)));

    @Test
    void searchesByJapaneseAlias() {
        assertEquals(List.of(Material.DIAMOND), ShopSearch.search(CATEGORIES, "ダイヤ"));
        assertEquals(List.of(Material.WHEAT), ShopSearch.search(CATEGORIES, "小麦"));
    }

    @Test
    void searchesByMaterialName() {
        assertEquals(List.of(Material.DIAMOND), ShopSearch.search(CATEGORIES, "diamond"));
        assertTrue(ShopSearch.search(CATEGORIES, "iron").contains(Material.IRON_INGOT));
    }

    @Test
    void searchesByCategoryName() {
        assertEquals(
                List.of(Material.COAL, Material.IRON_INGOT, Material.DIAMOND),
                ShopSearch.search(CATEGORIES, "鉱石"));
        assertEquals(List.of(Material.WHEAT, Material.CARROT), ShopSearch.search(CATEGORIES, "作物"));
    }

    @Test
    void unknownQueryIsEmpty() {
        assertTrue(ShopSearch.search(CATEGORIES, "存在しない").isEmpty());
    }

    @Test
    void resolvesJapaneseAndMaterialTokens() {
        assertEquals(Material.DIAMOND, ShopSearch.resolveMaterial("ダイヤ"));
        assertEquals(Material.DIAMOND, ShopSearch.resolveMaterial("diamond"));
        assertNull(ShopSearch.resolveMaterial("鉱石"));
        assertNull(ShopSearch.resolveMaterial("存在しない"));
    }
}

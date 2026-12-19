package dev.fugu.cooking.companion;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.DishDefinition;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** B-268: Companion図鑑のレベル絞り込み。 */
class BossDishLevelCompanionTest {

    @Test
    void classicDexDishesFollowGateAndLevel() {
        List<String> bossIds = List.of(
                "boss_ignis_grill", "boss_glacies_soup", "boss_ashvald_course", "boss_void_feast");

        // ゲートOFFはレベルによらず40種
        assertEquals(40, CookingCompanionBridge.classicDexDishes(false, 100).size());
        assertEquals(40, CookingCompanionBridge.classicDexDishes(false, 1).size());
        // ゲートON Lv<10 は40種でボス料理を出さない
        List<DishDefinition> lv9 = CookingCompanionBridge.classicDexDishes(true, 9);
        assertEquals(40, lv9.size());
        for (String id : bossIds) {
            assertTrue(lv9.stream().noneMatch(d -> d.id().equals(id)), id);
        }
        // Lv10 は基本2種のみ42種
        List<DishDefinition> lv10 = CookingCompanionBridge.classicDexDishes(true, 10);
        assertEquals(42, lv10.size());
        assertTrue(lv10.stream().anyMatch(d -> d.id().equals("boss_ignis_grill")));
        assertTrue(lv10.stream().anyMatch(d -> d.id().equals("boss_glacies_soup")));
        assertTrue(lv10.stream().noneMatch(d -> d.id().equals("boss_ashvald_course")));
        assertTrue(lv10.stream().noneMatch(d -> d.id().equals("boss_void_feast")));
        // Lv30 は44種すべて
        assertEquals(44, CookingCompanionBridge.classicDexDishes(true, 30).size());
        // 従来のゲートのみ版は後方互換（40/44）
        assertEquals(40, CookingCompanionBridge.classicDexDishes(false).size());
        assertEquals(44, CookingCompanionBridge.classicDexDishes(true).size());
    }

    @Test
    void classicDexDishesForPlayerFailsClosedWithoutService() {
        // サービス未登録（単体テスト環境）ではLv1として40種へ落とす
        assertEquals(40, CookingCompanionBridge.classicDexDishesForPlayer(true, UUID.randomUUID()).size());
        assertEquals(40, CookingCompanionBridge.classicDexDishesForPlayer(true, null).size());
    }
}

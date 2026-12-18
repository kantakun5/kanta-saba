package dev.fugu.cooking;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.ai.CookingAiClient;
import dev.fugu.cooking.catalog.DishCatalog;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * P2-1: ゲートOFF時にボス料理が補完・AI提案・表示へ出ないことの検証。
 * GUI実描画（Player/Bukkit必須）はheadlessで検証しない（P2-3としてライブテスト確認）。
 */
class BossDishGateDisplayTest {

    @Test
    void giveCompletionDishIdsFollowGate() {
        List<String> off = CookingCommand.dishIdsForGiveCompletion(false);
        assertEquals(40, off.size());
        assertTrue(off.stream().noneMatch(id -> id.startsWith("boss_")), off.toString());

        List<String> on = CookingCommand.dishIdsForGiveCompletion(true);
        assertEquals(44, on.size());
        assertTrue(on.containsAll(List.of(
                "boss_ignis_grill", "boss_glacies_soup", "boss_ashvald_course", "boss_void_feast")));
    }

    @Test
    void chefSuggestionTargetIsDroppedWhenGateOff() {
        String bossPayload = "{\"title\":\"紅蓮おすすめ\",\"advice\":\"唐辛子と精錬残滓で作りましょう\","
                + "\"target_dish_id\":\"boss_ignis_grill\"}";

        var off = CookingAiClient.parseChefSuggestion(bossPayload, false).orElseThrow();
        assertEquals("", off.targetDishId(), "ゲートOFF時はボス料理targetを受理しない");
        assertFalse(off.title().isBlank());
        assertFalse(off.advice().isBlank());

        var on = CookingAiClient.parseChefSuggestion(bossPayload, true).orElseThrow();
        assertEquals("boss_ignis_grill", on.targetDishId());

        // 旧1引数版はゲートOFF互換
        var legacy = CookingAiClient.parseChefSuggestion(bossPayload).orElseThrow();
        assertEquals("", legacy.targetDishId());
    }

    @Test
    void chefSuggestionStandardTargetIsKeptRegardlessOfGate() {
        String payload = "{\"title\":\"定番おすすめ\",\"advice\":\"いつもの味噌汁で温まりましょう\","
                + "\"target_dish_id\":\"miso_soup\"}";
        assertEquals("miso_soup",
                CookingAiClient.parseChefSuggestion(payload, false).orElseThrow().targetDishId());
        assertEquals("miso_soup",
                CookingAiClient.parseChefSuggestion(payload, true).orElseThrow().targetDishId());
    }

    @Test
    void visibleOnGateHelperMatchesGateSemantics() {
        var boss = DishCatalog.byId("boss_void_feast").orElseThrow();
        var standard = DishCatalog.byId("miso_soup").orElseThrow();
        assertFalse(DishCatalog.isVisibleOnGate(boss, false));
        assertTrue(DishCatalog.isVisibleOnGate(boss, true));
        assertTrue(DishCatalog.isVisibleOnGate(standard, false));
        assertTrue(DishCatalog.isVisibleOnGate(standard, true));
        assertFalse(DishCatalog.isVisibleOnGate(null, true));
    }
}

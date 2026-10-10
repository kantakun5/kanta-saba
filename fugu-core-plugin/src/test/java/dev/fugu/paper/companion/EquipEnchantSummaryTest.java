package dev.fugu.paper.companion;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class EquipEnchantSummaryTest {
    @Test
    void renderCatalogStyle() {
        String text =
                EquipEnchantSummary.render(
                        new EquipEnchantSummary.LastHit(12.4, true, false),
                        List.of(
                                "— 防御 —",
                                "防護  合計Lv120  −10.00カット",
                                "— 釣り —",
                                "宝釣り  Lv1024  +16個  ガチャ11%"));
        assertTrue(text.contains("直前 12.4 ✦ダメ"), text);
        assertTrue(text.contains("防護  合計Lv120  −10.00カット"), text);
        assertTrue(text.contains("宝釣り  Lv1024  +16個  ガチャ11%"), text);
        assertFalse(text.contains("[メイン]"), text);
    }

    @Test
    void emptyLoadoutStillHasHeader() {
        String text = EquipEnchantSummary.render(null, List.of());
        assertTrue(text.contains("エンチャ付き装備なし"), text);
        assertFalse(text.contains("直前"), text);
    }

    @Test
    void utf8TruncateKeepsLimit() {
        String longLine = "あ".repeat(2000);
        String cut = EquipEnchantSummary.utf8Truncate(longLine, 20);
        assertTrue(cut.getBytes(StandardCharsets.UTF_8).length <= 20);
        assertTrue(cut.endsWith("…"));
    }
}

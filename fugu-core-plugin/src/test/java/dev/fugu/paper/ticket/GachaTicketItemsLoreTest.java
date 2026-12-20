package dev.fugu.paper.ticket;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-279 A-8 (EC83) / D-2 (EC85): core-side ticket lore must match the real craft processing and
 * must not embed a fixed gokujo win percentage (config-driven on the gacha side).
 */
final class GachaTicketItemsLoreTest {
    @Test
    void nonGokujoLoreStatesOneDownTimesNine() {
        List<String> lore = GachaTicketItems.loreLines(GachaTicketRarity.COMMON);
        assertTrue(lore.stream().anyMatch(line -> line.contains("同レア9枚→1ランク上")), lore.toString());
        assertTrue(lore.stream().anyMatch(line -> line.contains("1枚→1ランク下×9枚")), lore.toString());
        assertTrue(lore.stream().noneMatch(line -> line.contains("1枚→9ランク下")), lore.toString());
    }

    @Test
    void gokujoLoreHasNoFixedProbability() {
        List<String> lore = GachaTicketItems.loreLines(GachaTicketRarity.GOKUJO);
        assertTrue(lore.stream().noneMatch(line -> line.contains("0.0001")), lore.toString());
        assertTrue(lore.stream().anyMatch(line -> line.contains("サーバー設定に準拠")), lore.toString());
        assertTrue(
                lore.stream().anyMatch(line -> line.contains("極上1枚→かんたもりもり9枚")),
                lore.toString());
    }
}

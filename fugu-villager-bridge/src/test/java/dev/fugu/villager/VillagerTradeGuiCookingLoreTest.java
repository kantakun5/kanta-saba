package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

/**
 * B-240 A2 P2-7 regression: the maron-shelf cooking display must not duplicate the utensil
 * lore that {@code CookingSoftDep.createUtensil(...)} already attaches to the stack.
 */
class VillagerTradeGuiCookingLoreTest {
    private static final PlainTextComponentSerializer PLAIN =
            PlainTextComponentSerializer.plainText();

    private static final List<String> FALLBACK_LINES =
            List.of(
                    "焚き火の上に右クリックで設置",
                    "視点を上に振って豪快フランベ調理！",
                    "対応器具: 鉄板コンロ",
                    "価格: 400 コイン");

    private static List<String> plain(List<Component> lore) {
        return lore.stream().map(PLAIN::serialize).toList();
    }

    @Test
    void existingLoreFromCreatedUtensilIsNotDuplicatedByFallback() {
        // Mirrors CookingItems.createUtensil(): the same first 3 lines, without a price line.
        List<Component> existing =
                List.of(
                        Component.text("焚き火の上に右クリックで設置"),
                        Component.text("視点を上に振って豪快フランベ調理！"),
                        Component.text("対応器具: 鉄板コンロ"));

        List<Component> merged = VillagerTradeGui.mergeCookingLore(existing, FALLBACK_LINES);

        assertEquals(existing, merged);
        assertEquals(3, merged.size());
        assertTrue(
                plain(merged).stream().noneMatch(line -> line.startsWith("価格:")),
                "fallback price line must not be appended on top of existing lore");
    }

    @Test
    void nullOrEmptyExistingLoreFallsBackWithoutTrailingPriceLine() {
        List<String> expected =
                List.of(
                        "焚き火の上に右クリックで設置",
                        "視点を上に振って豪快フランベ調理！",
                        "対応器具: 鉄板コンロ");

        assertEquals(expected, plain(VillagerTradeGui.mergeCookingLore(null, FALLBACK_LINES)));
        assertEquals(expected, plain(VillagerTradeGui.mergeCookingLore(List.of(), FALLBACK_LINES)));
    }

    @Test
    void fallbackWithoutTrailingPriceLineIsKeptAsIs() {
        List<String> fallback = List.of("設置ヒント", "フレーバー", "対応器具: 石窯");

        assertEquals(fallback, plain(VillagerTradeGui.mergeCookingLore(null, fallback)));
    }

    @Test
    void noExistingAndNoFallbackStaysEmpty() {
        assertTrue(VillagerTradeGui.mergeCookingLore(null, null).isEmpty());
        assertTrue(VillagerTradeGui.mergeCookingLore(List.of(), List.of()).isEmpty());
    }
}

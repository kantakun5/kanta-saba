package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AffixLoreTest {
    private static final String MARKER = CraftKeys.MARKER;

    private final AffixRecord record =
            new AffixRecord(
                    Rarity.RARE,
                    List.of(new RolledAffix(AffixKind.ATTACK, 4), new RolledAffix(AffixKind.DURABILITY, 15)));

    @Test
    void linesFollowTheDesignCopy() {
        assertEquals(List.of("レアリティ: レア", "攻撃+ 4%", "耐久+ 15%"), AffixLore.lines(record));
        List<List<CraftTexts.ColoredSpan>> spans = CraftTexts.loreSpans(record);
        assertEquals("GRAY", spans.get(0).get(0).color());
        assertEquals("レアリティ: ", spans.get(0).get(0).text());
        assertEquals("AQUA", spans.get(0).get(1).color());
        assertEquals("レア", spans.get(0).get(1).text());
        assertEquals("GRAY", spans.get(1).get(0).color());
        assertEquals("WHITE", spans.get(1).get(1).color());
        assertEquals("4%", spans.get(1).get(1).text());
        assertEquals("15%", spans.get(2).get(1).text());
    }

    @Test
    void rerenderDropsMarkedLinesInsteadOfDuplicatingThem() {
        List<String> enchant = List.of("ダメージ増加 Lv3");
        List<String> shown = new ArrayList<>(enchant);
        shown.addAll(AffixLore.lines(record));
        List<String> insertions = new ArrayList<>();
        insertions.add(null);
        for (int i = 0; i < AffixLore.lines(record).size(); i++) {
            insertions.add(MARKER);
        }
        assertEquals(
                List.of(0),
                AffixLore.keptIndices(shown, insertions, MARKER, shown.size() - 1, AffixLore.stampOf(AffixLore.lines(record))));
    }

    @Test
    void replacedEnchantLoreIsKeptAndAffixLinesAppendAfterIt() {
        List<String> wiped = List.of("ダメージ増加 Lv3");
        List<String> affix = AffixLore.lines(record);
        assertEquals(
                List.of(0),
                AffixLore.keptIndices(wiped, java.util.Arrays.asList((String) null), MARKER, affix.size(), AffixLore.stampOf(affix)));
    }

    @Test
    void stampFallbackStripsTheTailWhenTheMarkerWasDropped() {
        List<String> affix = AffixLore.lines(record);
        ArrayList<String> shown = new ArrayList<>();
        shown.add("ダメージ増加 Lv3");
        shown.addAll(affix);
        ArrayList<String> insertions = new ArrayList<>();
        for (int i = 0; i < shown.size(); i++) {
            insertions.add(null);
        }
        assertEquals(
                List.of(0),
                AffixLore.keptIndices(shown, insertions, MARKER, affix.size(), AffixLore.stampOf(affix)));
    }
}

package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.Optional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

class CraftGuiTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void guiSlotsAreUniqueAndWithinBounds() {
        Set<Integer> mainSlots = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            assertTrue(mainSlots.add(CraftGui.LEVEL_SLOT_START + i));
        }
        assertTrue(mainSlots.add(CraftGui.BALANCE_SLOT));
        assertTrue(mainSlots.add(CraftGui.PREVIEW_SLOT));
        assertTrue(mainSlots.add(CraftGui.FULL_REROLL_SLOT));
        assertTrue(mainSlots.add(CraftGui.KEEP_REROLL_SLOT));
        assertTrue(mainSlots.add(CraftGui.SELECT_MAINHAND_SLOT));
        assertTrue(mainSlots.add(CraftGui.CATALOG_BUTTON_SLOT));
        assertTrue(mainSlots.add(CraftGui.ODDS_BUTTON_SLOT));
        assertTrue(mainSlots.add(CraftGui.HELP_BUTTON_SLOT));
        assertTrue(mainSlots.add(CraftGui.CLOSE_BUTTON_SLOT));
        for (int slot : mainSlots) {
            assertTrue(slot >= 0 && slot < CraftGui.GUI_SIZE);
        }

        int[] catalogSlots = CraftGui.catalogSlots();
        assertEquals(AffixKind.values().length, catalogSlots.length);
        Set<Integer> catalogSet = new HashSet<>();
        catalogSet.add(CraftGui.HEADER_SLOT);
        catalogSet.add(CraftGui.BACK_SLOT);
        catalogSet.add(CraftGui.SUBVIEW_CLOSE_SLOT);
        for (int slot : catalogSlots) {
            assertTrue(slot >= 0 && slot < CraftGui.GUI_SIZE);
            assertTrue(catalogSet.add(slot));
        }

        Set<Integer> oddsSet = new HashSet<>();
        assertTrue(oddsSet.add(CraftGui.HEADER_SLOT));
        assertTrue(oddsSet.add(CraftGui.BACK_SLOT));
        assertTrue(oddsSet.add(CraftGui.SUBVIEW_CLOSE_SLOT));
        for (int i = 0; i < 5; i++) {
            assertTrue(oddsSet.add(CraftGui.ODDS_LEVEL_SLOT_START + i));
            assertTrue(oddsSet.add(CraftGui.ODDS_RARITY_SLOT_START + i));
        }
    }

    @Test
    void titlesUseGoldAndBoldConsistentWithMenuStyle() {
        for (CraftGuiHolder.View view : CraftGuiHolder.View.values()) {
            Component title = CraftGui.titleFor(view);
            assertEquals(NamedTextColor.GOLD, title.color());
            assertEquals(TextDecoration.State.TRUE, title.decoration(TextDecoration.BOLD));
            assertTrue(!PLAIN.serialize(title).isBlank());
        }
    }

    @Test
    void oddsAndAffixFormattersProduceAccurateTooltips() {
        CraftTables tables = CraftTables.defaults();

        assertEquals("60.0%", CraftGui.formatWeightPercent(60.0, 100.0));
        assertEquals("5.8%", CraftGui.formatWeightPercent(6.0, 103.0));
        assertEquals("0.0%", CraftGui.formatWeightPercent(1.0, 0.0));
        assertEquals("0.0%", CraftGui.formatWeightPercent(Double.NaN, 100.0));

        List<String> lv1 = CraftGui.levelOddsLines(tables, 1);
        assertEquals(5, lv1.size());
        assertEquals("  コモン: 60.0%", lv1.get(0));
        assertEquals("  レジェンダリー: 1.0%", lv1.get(4));

        List<String> lv5 = CraftGui.levelOddsLines(tables, 5);
        assertEquals(5, lv5.size());
        assertEquals("  レジェンダリー: 5.8%", lv5.get(4));

        assertEquals("2% / 3% / 4% / 6% / 8%", CraftGui.formatAffixValues(AffixKind.ATTACK, tables));
        assertEquals("2% / 4% / 6% / 8% / 12%", CraftGui.formatAffixValues(AffixKind.HEALTH, tables));

        String helmetPool = CraftGui.candidateNames(GearKind.HELMET);
        assertTrue(helmetPool.contains("耐久+"));
        assertTrue(helmetPool.contains("最大体力+"));
        assertTrue(helmetPool.contains("防御+"));
        assertTrue(helmetPool.contains("ノックバック耐性"));
        assertEquals("なし", CraftGui.candidateNames(GearKind.OTHER));

        assertEquals("メインハンド (ホットバー 3)", CraftGui.slotLabel(2, 2));
        assertEquals("メインハンド (スロット 10)", CraftGui.slotLabel(9, 9));
        assertEquals("ホットバー 1", CraftGui.slotLabel(0, 2));
        assertEquals("インベントリ 1", CraftGui.slotLabel(9, 2));
        assertEquals("インベントリ 27", CraftGui.slotLabel(35, 2));
        assertEquals("スロット 37", CraftGui.slotLabel(36, 2));
    }

    @Test
    void oddsTitleUsesRarityWording() {
        assertEquals("レアリティ排出確率表（Lv1〜Lv5）", PLAIN.serialize(CraftGui.titleFor(CraftGuiHolder.View.ODDS)));
        for (CraftGuiHolder.View view : CraftGuiHolder.View.values()) {
            assertFalse(PLAIN.serialize(CraftGui.titleFor(view)).contains("レア排出"));
        }
    }

    @Test
    void levelOddsComponentsColorRarityNamesAndDisableItalic() {
        CraftTables tables = CraftTables.defaults();
        List<Component> lv1 = CraftGui.levelOddsComponents(tables, 1);
        List<String> plainLv1 = CraftGui.levelOddsLines(tables, 1);
        assertEquals(5, lv1.size());
        for (Rarity rarity : Rarity.values()) {
            Component line = lv1.get(rarity.ordinal());
            assertEquals(plainLv1.get(rarity.ordinal()), PLAIN.serialize(line));
            assertNoItalic(line);
            List<Component> parts = line.children();
            assertEquals(4, parts.size());
            assertEquals(NamedTextColor.GRAY, parts.get(0).color());
            assertEquals(CraftTexts.rarityName(rarity), PLAIN.serialize(parts.get(1)));
            assertEquals(expectedColor(rarity), parts.get(1).color());
            assertEquals(NamedTextColor.GRAY, parts.get(2).color());
            assertEquals(NamedTextColor.WHITE, parts.get(3).color());
        }
        assertEquals("  コモン: 60.0%", PLAIN.serialize(lv1.get(0)));
        assertEquals("  レジェンダリー: 5.8%", PLAIN.serialize(CraftGui.levelOddsComponents(tables, 5).get(4)));

        List<Component> lv1Delta = CraftGui.levelOddsComponentsWithNextDelta(tables, 1);
        assertEquals(5, lv1Delta.size());
        assertEquals("  コモン: 60.0% (次Lv -5.4%)", PLAIN.serialize(lv1Delta.get(0)));
        assertEquals(NamedTextColor.GRAY, lv1Delta.get(0).children().get(4).color());
        assertEquals("  レジェンダリー: 1.0% (次Lv +1.2%)", PLAIN.serialize(lv1Delta.get(4)));
        assertEquals(NamedTextColor.GREEN, lv1Delta.get(4).children().get(4).color());
        assertNoItalic(lv1Delta.get(0));
        assertNoItalic(lv1Delta.get(4));
        List<Component> lv5Delta = CraftGui.levelOddsComponentsWithNextDelta(tables, 5);
        assertEquals("  レジェンダリー: 5.8%", PLAIN.serialize(lv5Delta.get(4)));
    }

    @Test
    void affixValueLinesUseColoredJapaneseRarityNames() {
        CraftTables tables = CraftTables.defaults();
        List<Component> lines = CraftGui.formatAffixValueLines(AffixKind.ATTACK, tables);
        assertEquals(2, lines.size());
        assertEquals("コモン 2% / アンコモン 3% / レア 4%", PLAIN.serialize(lines.get(0)));
        assertEquals("エピック 6% / レジェンダリー 8%", PLAIN.serialize(lines.get(1)));
        for (Component line : lines) {
            assertFalse(PLAIN.serialize(line).contains("C/U/R/E/L"));
            assertNoItalic(line);
            for (Component part : line.children()) {
                String text = PLAIN.serialize(part);
                if (text.equals(" / ")) {
                    assertEquals(NamedTextColor.DARK_GRAY, part.color());
                } else if (text.endsWith("%")) {
                    assertEquals(NamedTextColor.WHITE, part.color());
                } else {
                    Rarity rarity = rarityByName(text);
                    assertEquals(expectedColor(rarity), part.color(), text);
                }
            }
        }
        assertEquals(
                "エピック 8% / レジェンダリー 12%",
                PLAIN.serialize(CraftGui.formatAffixValueLines(AffixKind.HEALTH, tables).get(1)));
    }

    @Test
    void rerollRarityLinesAvoidDuplicatedRareWording() {
        Component current = CraftGui.fullRerollCurrentRarityLine(Rarity.RARE);
        assertEquals("現在レアリティ: レア", PLAIN.serialize(current));
        assertNoItalic(current);
        assertEquals(NamedTextColor.GRAY, current.children().get(0).color());
        assertEquals(NamedTextColor.AQUA, current.children().get(1).color());
        assertFalse(PLAIN.serialize(current).contains("現在レア:"));

        Component keep = CraftGui.keepRerollMaintainLine(Rarity.RARE, 2);
        assertEquals("レアリティ（レア）と枠数（2 枠）を維持", PLAIN.serialize(keep));
        assertNoItalic(keep);
        assertEquals(NamedTextColor.GRAY, keep.children().get(0).color());
        assertEquals(NamedTextColor.AQUA, keep.children().get(1).color());
        assertEquals(NamedTextColor.GRAY, keep.children().get(2).color());
        assertFalse(PLAIN.serialize(keep).contains("レア（レア）"));

        assertEquals(
                NamedTextColor.GOLD,
                CraftGui.fullRerollCurrentRarityLine(Rarity.LEGENDARY).children().get(1).color());
        assertEquals(
                NamedTextColor.LIGHT_PURPLE,
                CraftGui.keepRerollMaintainLine(Rarity.EPIC, 2).children().get(1).color());
    }

    private static void assertNoItalic(Component line) {
        assertEquals(TextDecoration.State.FALSE, line.decoration(TextDecoration.ITALIC));
        for (Component part : line.children()) {
            assertEquals(TextDecoration.State.FALSE, part.decoration(TextDecoration.ITALIC));
        }
    }

    private static NamedTextColor expectedColor(Rarity rarity) {
        return NamedTextColor.NAMES.value(CraftTexts.rarityNameColor(rarity).toLowerCase(java.util.Locale.ROOT));
    }

    private static Rarity rarityByName(String name) {
        for (Rarity rarity : Rarity.values()) {
            if (CraftTexts.rarityName(rarity).equals(name)) {
                return rarity;
            }
        }
        throw new AssertionError("unknown rarity name: " + name);
    }

    @Test
    void actionClicksAndStorageSlotBoundsAreRestricted() {
        assertTrue(CraftGuiListener.isActionClick("LEFT"));
        assertTrue(CraftGuiListener.isActionClick("RIGHT"));
        assertFalse(CraftGuiListener.isActionClick("DOUBLE_CLICK"));
        assertFalse(CraftGuiListener.isActionClick("DROP"));
        assertFalse(CraftGuiListener.isActionClick("CONTROL_DROP"));
        assertFalse(CraftGuiListener.isActionClick("NUMBER_KEY"));
        assertFalse(CraftGuiListener.isActionClick("SWAP_OFFHAND"));
        assertFalse(CraftGuiListener.isActionClick("SHIFT_LEFT"));
        assertFalse(CraftGuiListener.isActionClick(null));

        assertTrue(CraftGui.isStorageSlot(0));
        assertTrue(CraftGui.isStorageSlot(35));
        assertFalse(CraftGui.isStorageSlot(-1));
        assertFalse(CraftGui.isStorageSlot(36));
        assertFalse(CraftGui.isStorageSlot(40));
        assertTrue(CraftGui.isStorageSlot(35, 41));
        assertFalse(CraftGui.isStorageSlot(36, 41));
        assertFalse(CraftGui.isStorageSlot(10, 9));
    }

    @Test
    void holderCopiesCachedBalanceAcrossViewSwitches() {
        CraftGuiHolder main = new CraftGuiHolder(CraftGuiHolder.View.MAIN, 2);
        assertFalse(main.balanceLoaded());
        main.setBalanceCache(true, Optional.of(123_456L));
        assertTrue(main.balanceLoaded());
        assertTrue(main.economyAvailable());
        assertEquals(Optional.of(123_456L), main.cachedBalanceMinor());

        CraftGuiHolder catalog = new CraftGuiHolder(CraftGuiHolder.View.CATALOG, main.selectedPlayerSlot());
        catalog.copyBalanceFrom(main);
        assertTrue(catalog.balanceLoaded());
        assertTrue(catalog.economyAvailable());
        assertEquals(Optional.of(123_456L), catalog.cachedBalanceMinor());
    }
}

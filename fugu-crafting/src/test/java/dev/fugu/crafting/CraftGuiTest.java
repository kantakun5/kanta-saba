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

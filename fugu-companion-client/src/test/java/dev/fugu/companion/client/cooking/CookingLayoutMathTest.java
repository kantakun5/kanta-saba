package dev.fugu.companion.client.cooking;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.cooking.CookingLayoutMath.Layout;
import dev.fugu.companion.client.cooking.CookingLayoutMath.Rect;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import org.junit.jupiter.api.Test;

class CookingLayoutMathTest {

    private static void assertInsideScreen(Layout layout, int screenW, int screenH) {
        assertTrue(layout.panel().x() >= 0 && layout.panel().y() >= 0, "panel origin inside screen");
        assertTrue(layout.panel().right() <= screenW, "panel right inside screen: " + layout.panel());
        assertTrue(layout.panel().bottom() <= screenH, "panel bottom inside screen: " + layout.panel());
        assertTrue(layout.tabBar().y() >= 0, "tab strip inside screen");
        assertTrue(layout.panel().containsRect(layout.leftPane()), "left dock inside panel");
        assertTrue(layout.panel().containsRect(layout.rightPane()), "right tray inside panel");
        assertTrue(layout.leftPane().containsRect(layout.leftHeader()), "left header inside dock");
        assertTrue(layout.leftPane().containsRect(layout.menuBackBtn()), "back button inside dock");
        assertTrue(layout.leftPane().containsRect(layout.stageRect()), "stage inside dock");
        assertTrue(layout.leftPane().containsRect(layout.inspectorRect()), "inspector inside dock");
        assertTrue(layout.rightPane().containsRect(layout.rightHeader()), "right header inside tray");
        assertTrue(layout.rightPane().containsRect(layout.rightContentWell()), "well inside tray");
        assertTrue(layout.rightPane().containsRect(layout.rightFooter()), "footer inside tray");
        assertTrue(layout.rightPane().containsRect(layout.noticeBar()), "notice inside tray");
        for (Rect tab : layout.tabRects()) {
            assertTrue(layout.tabBar().containsRect(tab), "tab inside tab bar");
        }
        for (Rect pill : layout.categoryPills()) {
            assertTrue(layout.rightContentWell().containsRect(pill), "category pill inside well");
        }
        for (Rect slot : layout.slotGrid()) {
            assertTrue(layout.rightContentWell().containsRect(slot), "slot inside well: " + slot);
            assertFalse(slot.isEmpty(), "slot must not be empty");
        }
    }

    private static void assertKeyElementsDisjoint(Layout layout) {
        assertFalse(layout.menuBackBtn().intersects(layout.leftHeader()), "back button must not overlap header");
        assertFalse(layout.menuBackBtn().intersects(layout.stageRect()), "back button must not overlap stage");
        assertFalse(layout.menuBackBtn().intersects(layout.inspectorRect()), "back button must not overlap inspector");
        assertFalse(layout.leftHeader().intersects(layout.stageRect()), "header must not overlap stage");
        assertFalse(layout.stageRect().intersects(layout.inspectorRect()), "stage must not overlap inspector");
        assertFalse(layout.leftPane().intersects(layout.rightPane()), "docks must not overlap");
        assertFalse(layout.tabBar().intersects(layout.leftPane()), "tab strip must not overlap left dock");
        assertFalse(layout.tabBar().intersects(layout.rightPane()), "tab strip must not overlap right tray body");
        assertFalse(layout.rightHeader().intersects(layout.rightContentWell()), "right header must not overlap well");
        assertFalse(layout.rightContentWell().intersects(layout.rightFooter()), "well must not overlap footer");
        assertFalse(layout.rightFooter().intersects(layout.noticeBar()), "footer must not overlap notice");
        assertFalse(layout.prevBtn().intersects(layout.nextBtn()), "pager buttons overlap");
        assertFalse(layout.prevBtn().intersects(layout.primaryActionBtn()), "pager/primary overlap");
        List<Rect> tabs = layout.tabRects();
        for (int i = 0; i < tabs.size(); i++) {
            for (int j = i + 1; j < tabs.size(); j++) {
                assertFalse(tabs.get(i).intersects(tabs.get(j)), "tabs overlap");
            }
        }
        List<Rect> pills = layout.categoryPills();
        List<Rect> slots = layout.slotGrid();
        for (Rect pill : pills) {
            for (Rect slot : slots) {
                assertFalse(pill.intersects(slot), "category pill overlaps slot grid");
            }
        }
        for (int i = 0; i < slots.size(); i++) {
            for (int j = i + 1; j < slots.size(); j++) {
                assertFalse(slots.get(i).intersects(slots.get(j)), "slots overlap each other");
            }
        }
    }

    @Test
    void standard442x256LayoutMatchesPlanC() {
        Layout layout = CookingLayoutMath.compute(1280, 720);
        assertEquals(442, layout.panel().width());
        assertEquals(256, layout.panel().height());
        assertEquals(148, layout.leftPane().width());
        assertEquals(290, layout.rightPane().width());
        assertEquals(4, layout.rightPane().x() - layout.leftPane().right());
        assertEquals(6, layout.tabRects().size());
        assertEquals(20, layout.slotGrid().size());
        assertEquals(5 * 4, CookingLayoutMath.SLOTS_PER_PAGE);
        assertInsideScreen(layout, 1280, 720);
        assertKeyElementsDisjoint(layout);

        assertEquals("定番図鑑", CookingLayoutMath.tabLabel(0));
        assertEquals("AI創作", CookingLayoutMath.tabLabel(1));
        assertEquals("シェフ相談", CookingLayoutMath.tabLabel(2));
        assertEquals("見た目", CookingLayoutMath.tabLabel(3));
        assertEquals("ショップ", CookingLayoutMath.tabLabel(4));
        assertEquals("食卓・設定", CookingLayoutMath.tabLabel(5));
        assertEquals("classic", CookingLayoutMath.tabId(0));
        assertEquals("settings", CookingLayoutMath.tabId(5));
    }

    @Test
    void narrow360x220ViewportKeepsEverythingInsideAndDisjoint() {
        Layout layout = CookingLayoutMath.compute(360, 220);
        assertInsideScreen(layout, 360, 220);
        assertKeyElementsDisjoint(layout);
        assertEquals(6, layout.tabRects().size());
        assertEquals(20, layout.slotGrid().size());
        assertTrue(layout.panel().width() <= 360);
        assertTrue(layout.panel().height() <= 220);
        // Left dock still offers a usable 360-degree stage and inspector.
        assertTrue(layout.stageRect().width() >= 60);
        assertTrue(layout.stageRect().height() >= 30);
        assertTrue(layout.inspectorRect().height() >= 20);
        assertTrue(layout.menuBackBtn().width() >= 32);
        for (Rect slot : layout.slotGrid()) {
            assertTrue(slot.width() >= 18, "narrow slots stay tappable: " + slot);
            assertTrue(slot.height() >= 12, "narrow slots stay tappable: " + slot);
        }
    }

    @Test
    void tinyViewportStillClampsWithoutOverlap() {
        Layout layout = CookingLayoutMath.compute(240, 180);
        assertInsideScreen(layout, 240, 180);
        assertKeyElementsDisjoint(layout);
        assertEquals(20, layout.slotGrid().size());
        assertEquals(6, layout.tabRects().size());
    }

    @Test
    void tabWidthsAreWeightedByLabelSoNoTabTruncatesAt426x240() {
        // Minimum untruncated widths: estimated text (JP 9px/char, ASCII 6px) + 10px padding.
        int[] minima = {46, 40, 55, 37, 46, 55};
        String[] labels = {"定番図鑑", "AI創作", "シェフ相談", "見た目", "ショップ", "食卓・設定"};

        Layout at426 = CookingLayoutMath.compute(426, 240);
        assertEquals(418, at426.panel().width());
        assertEquals(410, at426.tabBar().width(), "tab strip spans the panel at 426x240");
        assertInsideScreen(at426, 426, 240);
        assertKeyElementsDisjoint(at426);
        for (int i = 0; i < minima.length; i++) {
            Rect tab = at426.tabRect(i);
            assertEquals(labels[i], CookingLayoutMath.tabLabel(i));
            assertTrue(
                    tab.width() >= minima[i],
                    "tab " + labels[i] + " must fit its label at 426x240, width=" + tab.width());
        }
        // Weighted (not equal): 5-char tabs wider than 4-char tabs, shorter tabs narrower but still fit.
        assertTrue(at426.tabRect(2).width() > at426.tabRect(0).width(), "シェフ相談 wider than 定番図鑑");
        assertTrue(at426.tabRect(5).width() > at426.tabRect(4).width(), "食卓・設定 wider than ショップ");
        assertTrue(at426.tabRect(3).width() >= minima[3], "見た目 still fits");

        // Also untruncated at 360x220; the tiny 240x180 strip keeps containment/disjointness.
        Layout at360 = CookingLayoutMath.compute(360, 220);
        assertInsideScreen(at360, 360, 220);
        assertKeyElementsDisjoint(at360);
        for (int i = 0; i < minima.length; i++) {
            assertTrue(
                    at360.tabRect(i).width() >= minima[i],
                    "tab " + i + " must fit at 360x220, width=" + at360.tabRect(i).width());
        }
        Layout at240 = CookingLayoutMath.compute(240, 180);
        assertInsideScreen(at240, 240, 180);
        assertKeyElementsDisjoint(at240);
        for (Rect tab : at240.tabRects()) {
            assertFalse(tab.isEmpty(), "tiny tabs stay non-empty");
        }
    }

    @Test
    void noticeTonesMeetWcagAaOnLightSurfaces() {
        for (String tone : List.of("info", "ok", "warn", "danger", "unknown", "")) {
            int onStone = CookingLayoutMath.noticeColorOnLight(tone);
            assertTrue(
                    McUiPalette.contrastRatio(onStone, McUiPalette.PANEL_BG) >= 4.5,
                    "tone " + tone + " on PANEL_BG must meet WCAG AA");
            int onParchment = CookingLayoutMath.noticeColorOnParchment(tone);
            assertTrue(
                    McUiPalette.contrastRatio(onParchment, McUiPalette.PARCHMENT_BG) >= 4.5,
                    "tone " + tone + " on PARCHMENT_BG must meet WCAG AA");
        }
        assertEquals(McUiPalette.INK_GREEN, CookingLayoutMath.noticeColorOnLight("ok"));
        assertEquals(McUiPalette.INK_AMBER, CookingLayoutMath.noticeColorOnLight("warn"));
        assertEquals(McUiPalette.INK_RED, CookingLayoutMath.noticeColorOnLight("danger"));
        assertTrue(McUiPalette.contrastRatio(CookingLayoutMath.synergyColorOnLight(5), McUiPalette.PANEL_BG) >= 4.5);
    }

    @Test
    void allResolutionsKeepLayoutInsideAndDisjoint() {
        int[][] sizes = {{240, 180}, {360, 220}, {442, 256}, {854, 480}, {1920, 1080}};
        for (int[] size : sizes) {
            Layout layout = CookingLayoutMath.compute(size[0], size[1]);
            assertInsideScreen(layout, size[0], size[1]);
            assertKeyElementsDisjoint(layout);
            assertEquals(6, layout.tabRects().size(), "tabs at " + size[0] + "x" + size[1]);
            assertEquals(CookingLayoutMath.SLOTS_PER_PAGE, layout.slotGrid().size());
            assertEquals(6, layout.categoryPills().size());
            for (Rect tab : layout.tabRects()) {
                assertFalse(tab.isEmpty(), "tab must not be empty at " + size[0] + "x" + size[1]);
            }
        }
    }

    @Test
    void synergyAndNoticeColorsMeetWcagAaOnLightSurfaces() {
        for (int stars = 0; stars <= 5; stars++) {
            int ink = CookingLayoutMath.synergyColorOnLight(stars);
            assertTrue(
                    McUiPalette.contrastRatio(ink, McUiPalette.SLOT_TILE_BG) >= 4.5,
                    "synergy " + stars + " on SLOT_TILE_BG must meet WCAG AA");
            assertTrue(
                    McUiPalette.contrastRatio(ink, McUiPalette.PANEL_BG) >= 4.5,
                    "synergy " + stars + " on PANEL_BG must meet WCAG AA");
        }
        assertEquals(0xFF5A2B00, CookingLayoutMath.synergyColorOnLight(4));
        assertEquals(McUiPalette.INK_DARK_AMBER, CookingLayoutMath.synergyColorOnLight(4));
        assertEquals(McUiPalette.INK_DEEP_AMBER, CookingLayoutMath.synergyColorOnLight(5));
        assertEquals(McUiPalette.INK_PRIMARY, CookingLayoutMath.synergyColorOnLight(3));

        for (String tone : List.of("info", "ok", "warn", "danger")) {
            int ink = CookingLayoutMath.noticeColorOnLight(tone);
            assertTrue(McUiPalette.contrastRatio(ink, McUiPalette.PANEL_BG) >= 4.5, tone + " on PANEL_BG");
            assertTrue(McUiPalette.contrastRatio(ink, McUiPalette.PARCHMENT_BG) >= 4.5, tone + " on PARCHMENT_BG");
        }
        // Dark stage chips keep AA with the dark-surface primary text, even on hover.
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_TEXT_PRIMARY, McUiPalette.STAGE_CHIP_BG) >= 4.5);
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.DARK_TEXT_PRIMARY, McUiPalette.STAGE_CHIP_HOVER_BG) >= 4.5);
    }

    @Test
    void categoryLabelHelpersMapServerAndLegacyIds() {
        assertArrayEquals(
                new String[] {"すべて", "和食", "肉・麺", "探索飯", "甘味", "大皿"},
                CookingLayoutMath.PILL_LABELS);

        assertEquals("すべて", CookingLayoutMath.categoryFullLabel(""));
        assertEquals("すべて", CookingLayoutMath.categoryFullLabel("ALL"));
        assertEquals("すべて", CookingLayoutMath.categoryShortLabel("ALL"));
        assertEquals("和食・海鮮", CookingLayoutMath.categoryFullLabel("JAPANESE_SEAFOOD"));
        assertEquals("和食", CookingLayoutMath.categoryShortLabel("JAPANESE_SEAFOOD"));
        assertEquals("麺・ガッツリ肉", CookingLayoutMath.categoryFullLabel("NOODLES_MEAT"));
        assertEquals("肉・麺", CookingLayoutMath.categoryShortLabel("NOODLES_MEAT"));
        assertEquals("探索・作業飯", CookingLayoutMath.categoryFullLabel("EXPLORE_WORK"));
        assertEquals("探索飯", CookingLayoutMath.categoryShortLabel("EXPLORE_WORK"));
        assertEquals("喫茶・スイーツ", CookingLayoutMath.categoryFullLabel("CAFE_SWEETS"));
        assertEquals("甘味", CookingLayoutMath.categoryShortLabel("CAFE_SWEETS"));
        assertEquals("大皿・特別", CookingLayoutMath.categoryFullLabel("FEAST_SPECIAL"));
        assertEquals("大皿", CookingLayoutMath.categoryShortLabel("FEAST_SPECIAL"));
        assertEquals("その他", CookingLayoutMath.categoryFullLabel("UNKNOWN_CATEGORY"));
        assertEquals("その他", CookingLayoutMath.categoryShortLabel("UNKNOWN_CATEGORY"));
        // Legacy layout ids and case-insensitive input resolve to the same labels.
        assertEquals("和食・海鮮", CookingLayoutMath.categoryFullLabel("japanese_seafood"));
        assertEquals("麺・ガッツリ肉", CookingLayoutMath.categoryFullLabel("HEARTY_MEAT"));
        assertEquals("探索・作業飯", CookingLayoutMath.categoryFullLabel("exploration_work"));
        assertEquals("喫茶・スイーツ", CookingLayoutMath.categoryFullLabel("SWEETS_DRINKS"));
        assertEquals("大皿・特別", CookingLayoutMath.categoryFullLabel("FEAST_PLATTER"));
    }

    @Test
    void rectHelpersBehave() {
        Rect a = new Rect(0, 0, 10, 10);
        assertTrue(a.contains(5, 5));
        assertFalse(a.contains(10, 5));
        assertTrue(a.intersects(new Rect(9, 9, 10, 10)));
        assertFalse(a.intersects(new Rect(10, 0, 10, 10)));
        assertTrue(a.containsRect(new Rect(2, 2, 3, 3)));
        assertEquals(10, a.right());
        assertEquals(10, a.bottom());
    }
}

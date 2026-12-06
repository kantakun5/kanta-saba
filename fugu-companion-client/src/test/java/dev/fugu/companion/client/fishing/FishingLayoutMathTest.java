package dev.fugu.companion.client.fishing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.fishing.FishingLayoutMath.Layout;
import dev.fugu.companion.client.fishing.FishingLayoutMath.LeftFooterButtons;
import dev.fugu.companion.client.fishing.FishingLayoutMath.Rect;
import dev.fugu.companion.client.fishing.FishingLayoutMath.RightFooterPager;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import org.junit.jupiter.api.Test;

class FishingLayoutMathTest {

    @Test
    void nominalDimensionsMatch442By256PlanCAtGuiScale2And3() {
        for (int[] vp : new int[][] {{640, 360}, {1280, 720}}) {
            Layout l = FishingLayoutMath.compute(vp[0], vp[1]);
            assertEquals(442, l.panel().width());
            assertEquals(256, l.panel().height());
            assertEquals(138, l.leftPane().width());
            assertEquals(300, l.rightPane().width());
            assertEquals(4, l.rightPane().x() - l.leftPane().right());
            assertEquals(l.rightPane().y(), l.tabBar().bottom());
        }
    }

    @Test
    void zeroOverlapAndWithinBoundsAcrossAllViewports() {
        int[][] viewports = {
            {640, 360}, // 1280x720 GUI scale 2, 1920x1080 GUI scale 3
            {1280, 720},
            {480, 270}, // compact
            {427, 240},
            {340, 210} // minimum responsive viewport
        };
        for (int[] vp : viewports) {
            int sw = vp[0];
            int sh = vp[1];
            Layout l = FishingLayoutMath.compute(sw, sh);
            Rect screen = new Rect(0, 0, sw, sh);

            assertTrue(screen.containsRect(l.panel()), "panel out of bounds at " + sw + "x" + sh);
            assertTrue(screen.containsRect(l.tabBar()), "tabBar out of bounds at " + sw + "x" + sh);
            assertFalse(l.tabBar().intersects(l.panel()), "tabBar overlaps panel at " + sw + "x" + sh);
            assertEquals(l.rightPane().y(), l.tabBar().bottom(), "tabs must attach to rightPane");
            assertTrue(l.panel().containsRect(l.leftPane()));
            assertTrue(l.panel().containsRect(l.rightPane()));
            assertFalse(l.leftPane().intersects(l.rightPane()));

            // Tabs (6)
            List<Rect> tabs = l.tabRects();
            assertEquals(FishingLayoutMath.TAB_COUNT, tabs.size());
            for (int i = 0; i < tabs.size(); i++) {
                assertFalse(tabs.get(i).isEmpty());
                assertTrue(l.tabBar().containsRect(tabs.get(i)));
                for (int j = i + 1; j < tabs.size(); j++) {
                    assertFalse(tabs.get(i).intersects(tabs.get(j)));
                }
            }

            // Left dock children
            LeftFooterButtons lfb = l.leftFooterButtons();
            List<Rect> leftItems =
                    List.of(
                            l.leftHeader(),
                            l.balancePill(),
                            l.statusArea(),
                            l.selectedPreviewCard(),
                            lfb.minigameToggleBtn(),
                            lfb.classicUiBtn());
            assertNoOverlapInside(l.leftPane(), leftItems, "leftDock " + sw + "x" + sh);
            assertTrue(l.leftFooter().containsRect(lfb.minigameToggleBtn()));
            assertTrue(l.leftFooter().containsRect(lfb.classicUiBtn()));

            // Right stone panel children
            RightFooterPager pager = l.rightFooterPager();
            List<Rect> rightItems =
                    List.of(
                            l.rightHeader(),
                            l.noticeBar(),
                            l.rightContentWell(),
                            pager.prevBtn(),
                            pager.pageLabelArea(),
                            pager.nextBtn(),
                            pager.primaryActionBtn());
            assertNoOverlapInside(l.rightPane(), rightItems, "rightPane " + sw + "x" + sh);
            assertTrue(l.rightFooter().containsRect(pager.prevBtn()));
            assertTrue(l.rightFooter().containsRect(pager.nextBtn()));
            assertTrue(l.rightFooter().containsRect(pager.primaryActionBtn()));

            // DEX tab: 6 filter pills + 5x4 (20) slot grid + milestone strip
            List<Rect> pills = l.dexFilterPills();
            assertEquals(6, pills.size());
            List<Rect> dexSlots = l.dexSlotGrid();
            assertEquals(20, dexSlots.size());
            Rect milestone = l.dexMilestoneStrip();
            List<Rect> dexAll = new java.util.ArrayList<>(pills);
            dexAll.addAll(dexSlots);
            dexAll.add(milestone);
            assertNoOverlapInside(l.rightContentWell(), dexAll, "dexTab " + sw + "x" + sh);
            for (Rect slot : dexSlots) {
                assertTrue(slot.width() >= 18 && slot.height() >= 18);
                Rect icon = FishingLayoutMath.slotIconRect(slot);
                assertTrue(slot.containsRect(icon));
            }

            // MARKET tab: 5x4 (20) slot grid
            List<Rect> marketSlots = l.marketSlotGrid();
            assertEquals(20, marketSlots.size());
            assertNoOverlapInside(l.rightContentWell(), marketSlots, "marketTab " + sw + "x" + sh);

            // SHOP tab: 2x3 (6) cards
            List<Rect> shopCards = l.shopCards();
            assertEquals(6, shopCards.size());
            assertNoOverlapInside(l.rightContentWell(), shopCards, "shopTab " + sw + "x" + sh);

            // RECORDS / TANKS list rows
            List<Rect> rows = l.listRows();
            assertEquals(FishingLayoutMath.DEFAULT_LIST_ROWS, rows.size());
            assertNoOverlapInside(l.rightContentWell(), rows, "listRows " + sw + "x" + sh);

            // TOURNEY tab: header + Top 5 rows
            Rect tourneyHeader = l.tourneyHeader();
            List<Rect> topRows = l.tourneyTopRows();
            assertEquals(5, topRows.size());
            List<Rect> tourneyAll = new java.util.ArrayList<>();
            tourneyAll.add(tourneyHeader);
            tourneyAll.addAll(topRows);
            assertNoOverlapInside(l.rightContentWell(), tourneyAll, "tourneyTab " + sw + "x" + sh);
        }
    }

    @Test
    void labelsAndPaletteColorsMeetWcagAa() {
        assertEquals("DEX", FishingLayoutMath.tabId(0));
        assertEquals("図鑑", FishingLayoutMath.tabLabel(0));
        assertEquals("TANKS", FishingLayoutMath.tabId(5));
        assertEquals("水槽", FishingLayoutMath.tabLabel(5));
        assertEquals("ALL", FishingLayoutMath.filterId(0));
        assertEquals("L", FishingLayoutMath.filterLabel(5));

        String[] rarities = {
            FishingSnapshot.FILTER_COMMON,
            FishingSnapshot.FILTER_UNCOMMON,
            FishingSnapshot.FILTER_RARE,
            FishingSnapshot.FILTER_EPIC,
            FishingSnapshot.FILTER_LEGENDARY
        };
        for (String rarity : rarities) {
            assertTrue(
                    McUiPalette.contrastRatio(
                                    FishingLayoutMath.rarityColorOnDark(rarity),
                                    McUiPalette.MICRO_TAG_BG)
                            >= 4.5,
                    "Dark contrast failed for " + rarity);
            assertTrue(
                    McUiPalette.contrastRatio(
                                    FishingLayoutMath.rarityColorOnLight(rarity),
                                    McUiPalette.PANEL_BG)
                            >= 4.5,
                    "Light stone contrast on PANEL_BG failed for " + rarity);
            assertTrue(
                    McUiPalette.contrastRatio(
                                    FishingLayoutMath.rarityColorOnLight(rarity),
                                    McUiPalette.SLOT_TILE_BG)
                            >= 4.5,
                    "Slot tile contrast on SLOT_TILE_BG failed for " + rarity);
        }

        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.INK_PRIMARY, McUiPalette.SLOT_TILE_LOCKED)
                        >= 4.5,
                "Locked slot rarity ink contrast failed");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_ON_DISABLED, McUiPalette.CARD_BG_DISABLED)
                        >= 4.5,
                "Disabled card text contrast failed");
        assertTrue(
                McUiPalette.contrastRatio(McUiPalette.TEXT_DANGER, McUiPalette.CARD_BG_DISABLED)
                        >= 4.5,
                "Disabled card danger ink contrast failed");

        for (String tone : FishingSnapshot.VALID_TONES) {
            assertTrue(
                    McUiPalette.contrastRatio(
                                    FishingLayoutMath.noticeColorOnLight(tone), McUiPalette.PANEL_BG)
                            >= 4.5,
                    "Notice contrast on PANEL_BG failed for " + tone);
        }
    }

    private static void assertNoOverlapInside(Rect container, List<Rect> items, String label) {
        for (int i = 0; i < items.size(); i++) {
            Rect a = items.get(i);
            assertFalse(a.isEmpty(), label + " empty rect at index " + i);
            assertTrue(
                    container.containsRect(a),
                    label + " item " + i + " (" + a + ") escapes " + container);
            for (int j = i + 1; j < items.size(); j++) {
                assertFalse(
                        a.intersects(items.get(j)),
                        label + " items " + i + " and " + j + " overlap");
            }
        }
    }
}

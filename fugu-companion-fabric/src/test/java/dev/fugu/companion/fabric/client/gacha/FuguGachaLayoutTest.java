package dev.fugu.companion.fabric.client.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.gacha.GachaLayoutMath;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Layout;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Rect;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-248 contract 6 geometry: exact catalog rects at {@code 360x226} (compact) and
 * {@code 448x256} (max), scissor vs {@code S_safe} containment for all five stage modes under
 * max shake {@code (±8,±8)}, sibling non-overlap (layer A), confirm/pull primary-mode
 * exclusivity (the screen instantiates exactly one mode), and the demo narrow-size check
 * (window 720x452 at GUI scale 2 == logical 360x226).
 */
class FuguGachaLayoutTest {

    private static void assertRect(String label, Rect r, int x, int y, int w, int h) {
        assertEquals(x, r.x(), label + " x");
        assertEquals(y, r.y(), label + " y");
        assertEquals(w, r.w(), label + " w");
        assertEquals(h, r.h(), label + " h");
    }

    private static void assertNoOverlaps(String label, List<Rect> rects) {
        for (int i = 0; i < rects.size(); i++) {
            for (int j = i + 1; j < rects.size(); j++) {
                assertEquals(
                        0,
                        rects.get(i).overlapArea(rects.get(j)),
                        label + " rects " + i + " vs " + j + " overlap: "
                                + rects.get(i) + " / " + rects.get(j));
            }
        }
    }

    private static void assertAllInside(String label, Rect parent, List<Rect> rects) {
        for (Rect r : rects) {
            assertTrue(parent.contains(r), label + " " + r + " must be inside " + parent);
        }
    }

    @Test
    void compact360x226TabbedCatalogMatchesDesign() {
        Layout l = GachaLayoutMath.compute(360, 226, true);
        int py = l.panelY();
        assertEquals(226, l.panelH());
        assertEquals(212, l.stageW());
        assertTrue(l.compact());
        assertEquals(py + 23, l.tabY());
        assertEquals(py + 39, l.stageY());
        assertEquals(124, l.stageH());
        assertEquals(py + 167, l.primaryY());
        assertEquals(py + 188, l.rerollY());
        assertEquals(py + 205, l.noticeY());

        Rect gachaTab = l.gachaTabRect();
        Rect dropTab = l.dropPityTabRect();
        assertRect("gachaTab", gachaTab, l.rx(), py + 23, 104, 14);
        assertRect("dropTab", dropTab, l.rx() + 108, py + 23, 104, 14);

        List<Rect> primary = l.primaryRects(false);
        assertRect("coin", primary.get(0), l.rx(), py + 167, 68, 18);
        assertRect("ticket", primary.get(1), l.rx() + 72, py + 167, 68, 18);
        assertRect("multi", primary.get(2), l.rx() + 144, py + 167, 68, 18);

        assertRect("confirm", l.confirmSessionRect(), l.rx(), py + 167, 212, 18);
        assertEquals(List.of(l.confirmSessionRect()), l.primaryRects(true));

        List<Rect> reroll4 = l.rerollRects(true);
        assertEquals(4, reroll4.size());
        assertRect("rerollItem", reroll4.get(0), l.rx(), py + 188, 50, 14);
        assertRect("rerollEnchant", reroll4.get(1), l.rx() + 53, py + 188, 50, 14);
        assertRect("rerollLevel", reroll4.get(2), l.rx() + 106, py + 188, 50, 14);
        assertRect("rerollFull", reroll4.get(3), l.rx() + 159, py + 188, 53, 14);

        List<Rect> reroll3 = l.rerollRects(false);
        assertRect("legacyReroll2", reroll3.get(2), l.rx() + 144, py + 188, 68, 14);

        assertRect("notice", l.noticeRect(), l.rx(), py + 205, 212, 15);

        // Existing scissor 210x122; B-248 S_safe 204x118 (subset).
        assertEquals(210, l.scissorRect().w());
        assertEquals(122, l.scissorRect().h());
        assertEquals(204, l.safeRect().w());
        assertEquals(118, l.safeRect().h());
        assertTrue(l.scissorRect().contains(l.safeRect()));
    }

    @Test
    void max448x256TabbedCatalogMatchesDesign() {
        // Design "448x256" is the panel size (totalW=448, panelH=256), reached at logical
        // screen 896x512 under the existing (width-16)/(height-16) clamps.
        Layout l = GachaLayoutMath.compute(896, 512, true);
        int py = l.panelY();
        assertEquals(256, l.panelH());
        assertEquals(280, l.stageW());
        assertTrue(!l.compact());
        assertEquals(py + 24, l.tabY());
        assertEquals(py + 40, l.stageY());
        assertEquals(149, l.stageH());
        assertEquals(py + 193, l.primaryY());
        assertEquals(py + 216, l.rerollY());
        assertEquals(py + 235, l.noticeY());

        assertRect("gachaTab", l.gachaTabRect(), l.rx(), py + 24, 138, 14);
        assertRect("dropTab", l.dropPityTabRect(), l.rx() + 142, py + 24, 138, 14);

        List<Rect> primary = l.primaryRects(false);
        assertRect("coin", primary.get(0), l.rx(), py + 193, 90, 20);
        assertRect("ticket", primary.get(1), l.rx() + 94, py + 193, 90, 20);
        assertRect("multi", primary.get(2), l.rx() + 188, py + 193, 92, 20);
        assertRect("confirm", l.confirmSessionRect(), l.rx(), py + 193, 280, 20);

        List<Rect> reroll4 = l.rerollRects(true);
        assertRect("rerollItem", reroll4.get(0), l.rx(), py + 216, 67, 16);
        assertRect("rerollEnchant", reroll4.get(1), l.rx() + 70, py + 216, 67, 16);
        assertRect("rerollLevel", reroll4.get(2), l.rx() + 140, py + 216, 67, 16);
        assertRect("rerollFull", reroll4.get(3), l.rx() + 210, py + 216, 70, 16);

        assertEquals(278, l.scissorRect().w());
        assertEquals(147, l.scissorRect().h());
        assertEquals(272, l.safeRect().w());
        assertEquals(143, l.safeRect().h());
        assertTrue(l.scissorRect().contains(l.safeRect()));
    }

    @Test
    void primaryWidgetsAreExclusivelyInstantiatedPerMode() {
        // P2: FuguGachaScreen.init() instantiates exactly lay.primaryRects(confirmMode) — the
        // confirm button alone in confirm mode, the three pull buttons otherwise — and rebuilds
        // widgets when the mode flips. The confirm rect geometrically spans the whole primary
        // band, so instantiating both groups at once (the old code) overlapped every pull rect;
        // the two modes must therefore be disjoint sets with no internal overlap.
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            for (boolean tabbed : new boolean[] {true, false}) {
                Layout l = GachaLayoutMath.compute(size[0], size[1], tabbed);
                List<Rect> confirmMode = l.primaryRects(true);
                List<Rect> pullMode = l.primaryRects(false);

                assertEquals(1, confirmMode.size(), "confirm mode instantiates one button");
                assertEquals(l.confirmSessionRect(), confirmMode.get(0));
                assertEquals(3, pullMode.size(), "pull mode instantiates three buttons");

                // Mutually exclusive: no rect belongs to both instantiated sets.
                for (Rect confirm : confirmMode) {
                    assertTrue(
                            !pullMode.contains(confirm),
                            "confirm rect must not co-exist with pull rects: " + confirm);
                }
                // Why exclusivity matters: confirm overlaps each pull rect (same band).
                for (Rect pull : pullMode) {
                    assertTrue(
                            confirmMode.get(0).overlapArea(pull) > 0,
                            "confirm/pull same-band overlap expected: "
                                    + confirmMode.get(0)
                                    + " / "
                                    + pull);
                }
                // Within either instantiated mode, siblings never overlap.
                assertNoOverlaps("confirmMode", confirmMode);
                assertNoOverlaps("pullMode", pullMode);
            }
        }
    }

    @Test
    void legacyNoTabStageGeometryPreserved() {
        Layout c = GachaLayoutMath.compute(360, 226, false);
        assertEquals(c.panelY() + 24, c.stageY());
        assertEquals(139, c.stageH());
        Layout m = GachaLayoutMath.compute(896, 512, false);
        assertEquals(m.panelY() + 25, m.stageY());
        assertEquals(164, m.stageH());
    }

    @Test
    void demoNarrowLogicalSizeMatchesWindowed720x452AtScale2() {
        // Bot mode 10: window.setWindowed(720,452) + screen.resize(360,226) at GUI scale 2.
        Layout l = GachaLayoutMath.compute(360, 226, true);
        assertEquals(360, l.totalW());
        assertEquals(226, l.panelH());
        assertEquals(212, l.stageW());
        assertEquals(124, l.stageH());
        // Large windows clamp to the same max frame (448x256) as before.
        Layout big = GachaLayoutMath.compute(896, 512, true);
        assertEquals(448, big.totalW());
        assertEquals(256, big.panelH());
        assertEquals(149, big.stageH());
    }

    @Test
    void buttonCatalogNeverOverlapsInAnyCombination() {
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            for (boolean tabbed : new boolean[] {true, false}) {
                Layout l = GachaLayoutMath.compute(size[0], size[1], tabbed);
                for (boolean four : new boolean[] {true, false}) {
                    for (boolean activeSession : new boolean[] {true, false}) {
                        List<Rect> all = new ArrayList<>();
                        if (tabbed) {
                            all.add(l.gachaTabRect());
                            all.add(l.dropPityTabRect());
                        }
                        all.addAll(l.primaryRects(activeSession));
                        all.addAll(l.rerollRects(four));
                        all.add(l.noticeRect());
                        assertNoOverlaps(
                                "size=" + size[0] + " tabbed=" + tabbed + " four=" + four, all);
                        // Tab row sits 2px above the stage with no shared area.
                        if (tabbed) {
                            assertEquals(0, l.gachaTabRect().overlapArea(l.stageRect()));
                            assertEquals(2, l.stageY() - l.gachaTabRect().bottom());
                        }
                        // Every button stays inside the right panel horizontally.
                        for (Rect r : all) {
                            assertTrue(
                                    r.x() >= l.rightX() && r.right() <= l.rightX() + l.rightW(),
                                    "button outside right panel: " + r);
                            assertTrue(r.bottom() <= l.panelY() + l.panelH(),
                                    "button below panel: " + r);
                        }
                    }
                }
            }
        }
    }

    @Test
    void stageModesStayInsideSafeAreaAtMaxShake() {
        int[] shakes = {-8, 0, 8};
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            for (boolean tabbed : new boolean[] {true, false}) {
                Layout l = GachaLayoutMath.compute(size[0], size[1], tabbed);
                Rect safe = l.safeRect();
                for (int sx : shakes) {
                    for (int sy : shakes) {
                        String where = size[0] + " tabbed=" + tabbed + " sx=" + sx + " sy=" + sy;
                        // IDLE
                        assertAllInside(
                                where + " idle",
                                safe,
                                List.of(
                                        GachaLayoutMath.idleItemRect(l, sx, sy),
                                        GachaLayoutMath.idleInfoBoxRect(l, sx, sy)));
                        // REEL (frame parent includes pointers + upgrade outline)
                        assertAllInside(
                                where + " reel",
                                safe,
                                List.of(GachaLayoutMath.reelFrameRect(l, sx, sy)));
                        assertTrue(
                                GachaLayoutMath.reelFrameRect(l, sx, sy).y()
                                        >= GachaLayoutMath.reelTopY(l, sy) + 11,
                                where + " reel header vs frame");
                        assertTrue(
                                GachaLayoutMath.reelCaptionY(l, sx, sy) + 9 <= safe.bottom(),
                                where + " reel caption");
                        // SINGLE_REVEAL
                        Rect pill = GachaLayoutMath.singlePillRect(l, l.stageW() - 20);
                        Rect spot = GachaLayoutMath.singleSpotRect(l);
                        Rect plaque = GachaLayoutMath.singlePlaqueRect(l);
                        assertAllInside(where + " single", safe, List.of(pill, spot, plaque));
                        assertEquals(0, pill.overlapArea(spot), where + " pill vs spot");
                        assertEquals(spot.bottom() + 3, plaque.y(), where + " plaque gap");
                        assertEquals(0, spot.overlapArea(plaque), where + " spot vs plaque");
                        // MULTI_REVEAL
                        Rect header = GachaLayoutMath.multiHeaderRect(l);
                        Rect well = GachaLayoutMath.multiWellRect(l, sx, sy);
                        Rect foot = GachaLayoutMath.multiFootRect(l, sx, sy);
                        assertAllInside(where + " multi", safe, List.of(header, well, foot));
                        assertEquals(header.bottom() + 2, well.y(), where + " header-well gap");
                        assertEquals(well.bottom() + 4, foot.y(), where + " well-foot gap");
                        assertTrue(well.h() >= 76, where + " well height " + well.h());
                        // DROP_PITY rows + note
                        List<Rect> rows = GachaLayoutMath.dropPityRowRects(l);
                        assertAllInside(where + " dropRows", safe, rows);
                        assertNoOverlaps(where + " dropRows", rows);
                        Rect note = GachaLayoutMath.dropPityNoteRect(l);
                        assertTrue(safe.contains(note), where + " drop note " + note);
                        assertEquals(0, rows.get(4).overlapArea(note), where + " row vs note");
                    }
                }
            }
        }
    }

    @Test
    void stageModeHeightsMatchDesignRanges() {
        Layout c = GachaLayoutMath.compute(360, 226, true);
        Layout m = GachaLayoutMath.compute(896, 512, true);
        // IDLE info box: 59..65 compact, 84..90 max across shake extremes.
        assertEquals(65, GachaLayoutMath.idleInfoBoxRect(c, -8, -8).h());
        assertEquals(59, GachaLayoutMath.idleInfoBoxRect(c, 8, 8).h());
        assertEquals(90, GachaLayoutMath.idleInfoBoxRect(m, -8, -8).h());
        assertEquals(84, GachaLayoutMath.idleInfoBoxRect(m, 8, 8).h());
        // SINGLE plaque: 62 compact / 80 max.
        assertEquals(62, GachaLayoutMath.singlePlaqueRect(c).h());
        assertEquals(80, GachaLayoutMath.singlePlaqueRect(m).h());
        // MULTI well: footY=clamp(base+sy,...) grows with sy: 78..86 compact / 100..108 max;
        // footer bottoms reach at most stageY+121 / +146 (at sy=+8).
        assertEquals(78, GachaLayoutMath.multiWellRect(c, 0, -8).h());
        assertEquals(86, GachaLayoutMath.multiWellRect(c, 0, 8).h());
        assertEquals(100, GachaLayoutMath.multiWellRect(m, 0, -8).h());
        assertEquals(108, GachaLayoutMath.multiWellRect(m, 0, 8).h());
        assertEquals(
                c.stageY() + 121,
                GachaLayoutMath.multiFootRect(c, 0, 8).bottom());
        assertEquals(
                m.stageY() + 146,
                GachaLayoutMath.multiFootRect(m, 0, 8).bottom());
        // Cell sizes derived exactly as the screen computes them (pad/gap 3).
        assertEquals(36, cellW(c));
        assertEquals(49, cellW(m));
        assertEquals(34, cellH(c, GachaLayoutMath.multiWellRect(c, 0, -8).h()));
        assertEquals(38, cellH(c, GachaLayoutMath.multiWellRect(c, 0, 8).h()));
        assertEquals(45, cellH(m, GachaLayoutMath.multiWellRect(m, 0, -8).h()));
        assertEquals(49, cellH(m, GachaLayoutMath.multiWellRect(m, 0, 8).h()));
        // DROP_PITY total: first row top (stageY+6) to note bottom (stageY+114) = 108 <= 118.
        Rect note = GachaLayoutMath.dropPityNoteRect(c);
        Rect firstRow = GachaLayoutMath.dropPityRowRect(c, 0);
        assertEquals(108, note.bottom() - firstRow.y());
        assertTrue(note.bottom() - firstRow.y() <= c.safeRect().h());
        assertEquals(c.stageY() + 114, note.bottom());
    }

    private static int cellW(Layout l) {
        int wellW = GachaLayoutMath.multiWellRect(l, 0, 0).w();
        int innerW = wellW - 6;
        return (innerW - 12) / 5;
    }

    private static int cellH(Layout l, int wellH) {
        int innerH = wellH - 6;
        return (innerH - 3) / 2;
    }

    @Test
    void centeredTextClampKeepsTextInsideSafeArea() {
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            Layout l = GachaLayoutMath.compute(size[0], size[1], true);
            int textW = l.stageW() - 8;
            int cx = GachaLayoutMath.clampCenterX(l, l.stageX() - 999, textW);
            assertEquals(l.stageX() + 4 + textW / 2, cx);
            int cx2 = GachaLayoutMath.clampCenterX(l, l.stageX() + 9999, textW);
            assertEquals(l.stageX() + l.stageW() - 4 - textW / 2, cx2);
            assertTrue(cx - textW / 2 >= l.safeRect().x());
            assertTrue(cx2 + textW / 2 <= l.safeRect().right());
        }
    }

    // ---- B-279: third (history/codex) tab + history/codex pager geometry ----

    @Test
    void threeTabRowMatchesDesignAtBothSizes() {
        // Compact 360x226: rw=212 -> baseW=(212-8)/3=68 for all three tabs.
        Layout c = GachaLayoutMath.compute(360, 226, true);
        List<Rect> tabs3c = c.tabRects(3);
        assertEquals(3, tabs3c.size());
        assertRect("cTab0", tabs3c.get(0), c.rx(), c.panelY() + 23, 68, 14);
        assertRect("cTab1", tabs3c.get(1), c.rx() + 72, c.panelY() + 23, 68, 14);
        assertRect("cTab2", tabs3c.get(2), c.rx() + 144, c.panelY() + 23, 68, 14);
        assertEquals(tabs3c.get(2), c.historyTabRect());
        assertEquals(2, c.stageY() - tabs3c.get(2).bottom());

        // Max 448x256 (logical 896x512): rw=280 -> baseW=90, last tab takes the remainder (92).
        Layout m = GachaLayoutMath.compute(896, 512, true);
        List<Rect> tabs3m = m.tabRects(3);
        assertRect("mTab0", tabs3m.get(0), m.rx(), m.panelY() + 24, 90, 14);
        assertRect("mTab1", tabs3m.get(1), m.rx() + 94, m.panelY() + 24, 90, 14);
        assertRect("mTab2", tabs3m.get(2), m.rx() + 188, m.panelY() + 24, 92, 14);
        assertEquals(tabs3m.get(2), m.historyTabRect());
        assertEquals(2, m.stageY() - tabs3m.get(2).bottom());

        assertNoOverlaps("tabs3compact", tabs3c);
        assertNoOverlaps("tabs3max", tabs3m);
    }

    @Test
    void twoTabRowIsUnchangedFromLegacy() {
        // Wave 0 contract: tabRect(i, 2) is byte-identical to the legacy 2-tab rects, so the
        // pre-B-279 layout (old servers, historyPresent=false) keeps its exact geometry.
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            Layout l = GachaLayoutMath.compute(size[0], size[1], true);
            assertEquals(List.of(l.gachaTabRect(), l.dropPityTabRect()), l.tabRects(2));
            assertEquals(l.gachaTabRect(), l.tabRect(0, 2));
            assertEquals(l.dropPityTabRect(), l.tabRect(1, 2));
        }
    }

    @Test
    void threeTabCatalogNeverOverlaps() {
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            Layout l = GachaLayoutMath.compute(size[0], size[1], true);
            for (boolean four : new boolean[] {true, false}) {
                for (boolean activeSession : new boolean[] {true, false}) {
                    List<Rect> all = new ArrayList<>(l.tabRects(3));
                    all.addAll(l.primaryRects(activeSession));
                    all.addAll(l.rerollRects(four));
                    all.add(l.noticeRect());
                    assertNoOverlaps("3tab size=" + size[0] + " four=" + four, all);
                    for (Rect t : l.tabRects(3)) {
                        assertEquals(0, t.overlapArea(l.stageRect()), "tab vs stage " + t);
                    }
                }
            }
        }
    }

    @Test
    void historyCodexPagerGeometryFitsStage() {
        // C-08: stride / rows-top / footer-Y come from the same GachaLayoutMath helpers the
        // screen calls (no test-local re-derivation), so a screen-side formula change cannot
        // silently diverge from this geometry check. Header toggle boxes stay at stageY+4
        // (36x12); footer pager boxes are 42 wide x HISTORY_CODEX_FOOTER_H.
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            Layout l = GachaLayoutMath.compute(size[0], size[1], true);
            Rect safe = l.safeRect();
            int footerY = GachaLayoutMath.historyCodexFooterY(l.stageY(), l.stageH());
            Rect prev =
                    new Rect(
                            l.stageX() + 6,
                            footerY,
                            42,
                            GachaLayoutMath.HISTORY_CODEX_FOOTER_H);
            Rect next =
                    new Rect(
                            l.stageX() + l.stageW() - 6 - 42,
                            footerY,
                            42,
                            GachaLayoutMath.HISTORY_CODEX_FOOTER_H);
            Rect historyToggle =
                    new Rect(l.stageX() + l.stageW() - 6 - 74, l.stageY() + 4, 36, 12);
            Rect codexToggle = new Rect(l.stageX() + l.stageW() - 6 - 36, l.stageY() + 4, 36, 12);
            assertAllInside("pager", safe, List.of(prev, next, historyToggle, codexToggle));
            assertNoOverlaps("pagerButtons", List.of(prev, next, historyToggle, codexToggle));

            int stride = GachaLayoutMath.historyCodexStride(l.stageH());
            int rowsTop = GachaLayoutMath.historyCodexRowsY(l.stageY());
            int rowsBottom = rowsTop + GachaLayoutMath.HISTORY_CODEX_PAGE_SIZE * stride;
            assertTrue(
                    rowsBottom <= footerY,
                    "10 rows overflow the footer pager: bottom=" + rowsBottom + " footer=" + footerY);
            assertTrue(
                    rowsTop >= historyToggle.bottom() + 2,
                    "rows must start below the header toggles");
            if (size[0] == 360) {
                // Compact stage (124px): 10 rows at stride 9 fill exactly to the pager.
                assertEquals(9, stride);
                assertEquals(footerY, rowsBottom);
            }
        }
    }

    // ---- B-279 Visual QA Fix-4: history/codex row columns + footer shadow band ----

    /** Pessimistic MC-like measurer shared by the Fix-4 budget assertions (see PureLogicTest). */
    private static int mcWidth(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ') {
                w += 4;
            } else if (c == '★' || c == '✦' || c == '…') {
                w += 9;
            } else if (c > 127) {
                w += 8;
            } else if (c == 'i' || c == 'I' || c == 'l' || c == '.' || c == '!' || c == ':' || c == '|') {
                w += 3;
            } else if (c == 'M' || c == 'W') {
                w += 9;
            } else if (c == '-' || c == '/' || c == '[' || c == ']' || c == '(' || c == ')') {
                w += 4;
            } else {
                w += 6;
            }
        }
        return w;
    }

    @Test
    void historyRowColumnsReserveBadgeAndDateAtBothSizes() {
        // Fix-4 P1-1: badge (left, after the 3px tier ribbon) and date (right edge) are fixed
        // columns; the center budget is what remains between them, so neither can be truncated.
        for (int[] size : new int[][] {{360, 226}, {896, 512}, {448, 256}}) {
            Layout l = GachaLayoutMath.compute(size[0], size[1], true);
            int innerX = l.stageX() + 6;
            int innerW = l.stageW() - 12;
            int badgeW = mcWidth("[チケ]");
            int dateW = mcWidth("12/19 12:00");
            int centerMax = GachaLayoutMath.historyCenterMaxWidth(innerW, badgeW, dateW);

            assertEquals(5, GachaLayoutMath.historyRowBadgeXOffset(), "ribbon 3 + gap 2");
            assertEquals(
                    innerW
                            - 5
                            - badgeW
                            - GachaLayoutMath.HISTORY_ROW_CENTER_GAP
                            - GachaLayoutMath.HISTORY_ROW_DATE_GAP
                            - dateW,
                    centerMax,
                    "center budget at " + size[0]);
            // Column geometry: ribbon | badge | center | date never overlap and stay in innerW.
            int badgeX = innerX + GachaLayoutMath.historyRowBadgeXOffset();
            int centerX = badgeX + badgeW + GachaLayoutMath.HISTORY_ROW_CENTER_GAP;
            int centerRight = centerX + centerMax;
            int dateX = innerX + innerW - dateW;
            assertTrue(badgeX >= innerX + GachaLayoutMath.HISTORY_ROW_RIBBON_W, "badge after ribbon");
            assertTrue(centerRight + GachaLayoutMath.HISTORY_ROW_DATE_GAP <= dateX, "center/date gap");
            assertEquals(innerX + innerW, dateX + dateW, "date flush with right inner edge");
            assertTrue(centerMax > 0, "center budget must stay positive");
        }
        // Exact budgets with the pessimistic measurer: 360px -> 105, max stage -> 173.
        Layout c = GachaLayoutMath.compute(360, 226, true);
        assertEquals(
                105,
                GachaLayoutMath.historyCenterMaxWidth(
                        c.stageW() - 12, mcWidth("[チケ]"), mcWidth("12/19 12:00")));
        Layout m = GachaLayoutMath.compute(896, 512, true);
        assertEquals(
                173,
                GachaLayoutMath.historyCenterMaxWidth(
                        m.stageW() - 12, mcWidth("[チケ]"), mcWidth("12/19 12:00")));
    }

    @Test
    void codexLeftBudgetReservesRibbonAndRightColumn() {
        // Fix-4 P1-2: left label budget = inner width minus ribbon offset (5) minus the
        // compressed right column reserve (text width + 6px gap).
        assertEquals(5, GachaLayoutMath.CODEX_ROW_TEXT_OFFSET);
        assertEquals(175, GachaLayoutMath.codexLeftMaxWidth(200, mcWidth("0回")));
        assertEquals(169, GachaLayoutMath.codexLeftMaxWidth(200, mcWidth("12回")));
        assertEquals(243, GachaLayoutMath.codexLeftMaxWidth(268, mcWidth("0回")));
        assertEquals(195, GachaLayoutMath.codexLeftMaxWidth(200, 0));
        assertTrue(
                GachaLayoutMath.codexLeftMaxWidth(200, mcWidth("300回"))
                        < GachaLayoutMath.codexLeftMaxWidth(200, mcWidth("0回")),
                "wider right column shrinks the left budget");
    }

    @Test
    void stageFloorShadowRectCrossesFooterTop() {
        // Fix-4 P2-4: McGuiChrome's pedestal floor shadow sits 2px above/below the history/codex
        // footer Y (stageY+stageH-16), which is the stray dark band in the QA shots. The screen
        // repaints exactly this rect on the history/codex tab; pin its geometry here.
        for (int[] size : new int[][] {{360, 226}, {896, 512}}) {
            Layout l = GachaLayoutMath.compute(size[0], size[1], true);
            Rect shadow =
                    GachaLayoutMath.stageFloorShadowRect(
                            l.stageX(), l.stageY(), l.stageW(), l.stageH());
            int footerY = GachaLayoutMath.historyCodexFooterY(l.stageY(), l.stageH());
            int rx = Math.max(10, l.stageW() / 4);
            assertEquals(l.stageX() + l.stageW() / 2 - rx, shadow.x(), "shadow centered");
            assertEquals(rx * 2, shadow.w(), "shadow width");
            assertEquals(footerY - 2, shadow.y(), "shadow top 2px above footer");
            assertEquals(footerY + 2, shadow.bottom(), "shadow bottom 2px into footer band");
            assertTrue(l.stageRect().contains(shadow), "shadow inside stage");
            Rect footer =
                    new Rect(
                            l.stageX() + 6,
                            footerY,
                            42,
                            GachaLayoutMath.HISTORY_CODEX_FOOTER_H);
            assertTrue(shadow.overlapArea(footer) >= 0, "shadow/footer relation is well-defined");
            assertTrue(
                    shadow.y() < footerY && shadow.bottom() > footerY,
                    "shadow band straddles the footer top (the QA dark band)");
        }
    }
}

package dev.fugu.companion.client.koma;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.companion.client.koma.KomaLayoutMath.Layout;
import dev.fugu.companion.client.koma.KomaLayoutMath.Rect;
import dev.fugu.companion.client.koma.KomaLayoutMath.SelectionCardLayout;
import java.util.List;
import org.junit.jupiter.api.Test;

class KomaLayoutMathTest {

    @Test
    void nonOverlappingLayoutAt640x360And427x240ForAllCardCounts() {
        int[][] sizes = {{640, 360}, {427, 240}};
        for (int[] sz : sizes) {
            int sw = sz[0];
            int sh = sz[1];
            Layout layout = KomaLayoutMath.compute(sw, sh);

            Rect screen = new Rect(0, 0, sw, sh);
            assertTrue(screen.containsRect(layout.panel()), "panel fits screen " + sw + "x" + sh);
            assertTrue(layout.panel().width() >= 380 && layout.panel().width() <= 464);
            assertTrue(layout.panel().height() >= 236 && layout.panel().height() <= 268);

            // Header, body, footer contained in panel and disjoint
            assertTrue(layout.panel().containsRect(layout.header()));
            assertTrue(layout.panel().containsRect(layout.body()));
            assertTrue(layout.panel().containsRect(layout.footer()));
            assertNoOverlap(List.of(layout.header(), layout.body(), layout.footer()));

            // Footer sub-regions contained in footer and disjoint
            List<Rect> footerParts = List.of(
                    layout.footerStatusRect(),
                    layout.prevPageButton(),
                    layout.nextPageButton(),
                    layout.cancelButton(),
                    layout.classicButton(),
                    layout.closeButton());
            for (Rect r : footerParts) {
                assertFalse(r.isEmpty());
                assertTrue(layout.footer().containsRect(r));
            }
            assertNoOverlap(footerParts);

            // Selection grid cards 1..9
            assertEquals(layout.header().bottom() + 8, layout.selectionGrid().y());
            for (int count = 1; count <= 9; count++) {
                List<SelectionCardLayout> cards = layout.selectionCards(count);
                assertEquals(count, cards.size());
                assertEquals(layout.header().bottom() + 8, cards.get(0).outerRect().y());
                List<Rect> outers = cards.stream().map(SelectionCardLayout::outerRect).toList();
                assertNoOverlap(outers);
                for (SelectionCardLayout c : cards) {
                    assertTrue(layout.selectionGrid().containsRect(c.outerRect()));
                    assertTrue(c.outerRect().containsRect(c.cardRect()));
                    assertTrue(c.outerRect().containsRect(c.avatarZoneRect()));
                    assertFalse(c.cardRect().isEmpty());
                    assertFalse(c.avatarZoneRect().isEmpty());
                    assertFalse(c.cardRect().intersects(c.avatarZoneRect()));
                }
            }

            // Battle stadium & sidebar
            assertTrue(layout.body().containsRect(layout.battleStadiumArea()));
            assertTrue(layout.body().containsRect(layout.battleSidebar()));
            assertFalse(layout.battleStadiumArea().intersects(layout.battleSidebar()));
            assertTrue(layout.battleStadiumArea().containsRect(layout.battleStadiumSquare()));
            assertEquals(layout.battleStadiumSquare().width(), layout.battleStadiumSquare().height());
            assertTrue(layout.stadiumRadiusPx() >= 24.0f);
            float woodRimTop = layout.stadiumCenterY() - (layout.stadiumRadiusPx() + 5.0f);
            assertTrue(woodRimTop >= layout.battleStadiumArea().y() + 26.0f,
                    "wood rim must clear 20px top callout band by >=6px");
            assertFalse(layout.calloutBannerRect().intersects(layout.battleStadiumSquare()));
            assertTrue(layout.battleSidebar().containsRect(layout.battleEntryShowcase()));
            assertTrue(layout.battleSidebar().containsRect(layout.battleRosterArea()));
            assertFalse(layout.battleEntryShowcase().intersects(layout.battleRosterArea()));

            // Result summary & rows
            assertTrue(layout.body().containsRect(layout.resultSummaryBanner()));
            assertTrue(layout.body().containsRect(layout.resultListArea()));
            assertFalse(layout.resultSummaryBanner().intersects(layout.resultListArea()));
            List<Rect> rows = layout.resultRows(5);
            assertFalse(rows.isEmpty());
            for (Rect row : rows) {
                assertTrue(layout.resultListArea().containsRect(row));
            }
            assertNoOverlap(rows);
        }
    }

    private static void assertNoOverlap(List<Rect> rects) {
        for (int i = 0; i < rects.size(); i++) {
            for (int j = i + 1; j < rects.size(); j++) {
                assertFalse(
                        rects.get(i).intersects(rects.get(j)),
                        "Expected no overlap between " + rects.get(i) + " and " + rects.get(j));
            }
        }
    }
}

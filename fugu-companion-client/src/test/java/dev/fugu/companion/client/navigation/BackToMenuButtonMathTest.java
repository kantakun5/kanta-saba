package dev.fugu.companion.client.navigation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath.Rect;
import org.junit.jupiter.api.Test;

final class BackToMenuButtonMathTest {
    @Test
    void aboveContainerPlacesButtonInBandAboveContainerAtNormalResolution() {
        Rect rect = BackToMenuButtonMath.aboveContainer(854, 480, 100, 60, 176, 18);
        assertEquals(new Rect(104, 43, 74, 16), rect);
        assertEquals(59, rect.bottom());
        assertTrue(rect.bottom() <= 60, "button must stay above the container top");
        assertTrue(rect.contains(104.0, 43.0));
        assertTrue(rect.contains(177.9, 58.9));
        assertFalse(rect.contains(178.0, 43.0));
        assertFalse(rect.contains(104.0, 59.0));
        assertEquals("← メニュー", BackToMenuButtonMath.LABEL_FULL);
        assertEquals("←メニュー", BackToMenuButtonMath.LABEL_COMPACT);
        assertEquals(18, BackToMenuButtonMath.DEFAULT_TAB_STRIP_HEIGHT);
    }

    @Test
    void aboveContainerWorksAtNarrow320x240AndUsesDefaultTabStripHeight() {
        Rect rect = BackToMenuButtonMath.aboveContainer(320, 240, 60, 40, 80, 0);
        assertEquals(new Rect(64, 23, 72, 16), rect);
        assertTrue(rect.right() <= 320 - 2);
        assertTrue(rect.bottom() <= 40);
    }

    @Test
    void aboveContainerClampsToScreenEdgeAndRejectsCrampedContainers() {
        // Container hugging the right edge: x clamps so the button stays on screen.
        Rect edge = BackToMenuButtonMath.aboveContainer(320, 240, 300, 60, 80, 18);
        assertEquals(new Rect(246, 43, 72, 16), edge);
        assertEquals(318, edge.right());

        assertEquals(Rect.EMPTY, BackToMenuButtonMath.aboveContainer(854, 480, 100, 14, 176, 18));
        assertEquals(Rect.EMPTY, BackToMenuButtonMath.aboveContainer(854, 480, 100, 60, 43, 18));
        assertEquals(Rect.EMPTY, BackToMenuButtonMath.aboveContainer(0, 480, 100, 60, 176, 18));
        assertEquals(Rect.EMPTY, BackToMenuButtonMath.aboveContainer(854, 0, 100, 60, 176, 18));
    }

    @Test
    void aboveContainerShrinksHeightWhenBandIsExactlyTight() {
        // containerY=15 with a 16px tab strip: y+h would overrun, so height shrinks to fit.
        Rect rect = BackToMenuButtonMath.aboveContainer(854, 480, 100, 15, 176, 18);
        assertFalse(rect.isEmpty());
        assertEquals(0, rect.y());
        assertEquals(15, rect.height());
        assertEquals(15, rect.bottom());
    }

    @Test
    void floatingOrHeaderPrefersAboveContainerWhenRoomExists() {
        Rect rect =
                BackToMenuButtonMath.floatingOrHeader(
                        854, 480, 100, 60, 176, 18, 100, 40, 300, 18, 60);
        assertEquals(BackToMenuButtonMath.aboveContainer(854, 480, 100, 60, 176, 18), rect);
    }

    @Test
    void floatingOrHeaderFallsBackInsideHeaderOnShortScreens() {
        // 320x240: anchor top at y=10 leaves <15px headroom, so the header fallback applies.
        Rect rect =
                BackToMenuButtonMath.floatingOrHeader(
                        320, 240, 72, 10, 176, 18, 72, 8, 176, 18, 40);
        assertEquals(new Rect(139, 9, 66, 16), rect);
        assertEquals(205, rect.right());
        assertTrue(rect.x() >= 72 + 24, "title minimum width of 24px must be kept");
        assertTrue(rect.right() <= 72 + 176 - 40 - 3, "must not enter the right-reserved zone");
    }

    @Test
    void floatingOrHeaderReturnsEmptyWhenHeaderSpaceIsTooNarrowOrTooShort() {
        Rect narrow =
                BackToMenuButtonMath.floatingOrHeader(
                        320, 240, 72, 10, 176, 18, 72, 8, 100, 18, 80);
        assertEquals(Rect.EMPTY, narrow);

        Rect shortHeader =
                BackToMenuButtonMath.floatingOrHeader(
                        320, 240, 72, 10, 176, 18, 72, 8, 176, 11, 0);
        assertEquals(Rect.EMPTY, shortHeader);
    }

    @Test
    void topBarBetweenFitsGapWithoutOverlappingUsedRegions() {
        Rect rect = BackToMenuButtonMath.topBarBetween(854, 200, 400, 4, 18);
        assertEquals(new Rect(204, 4, 74, 18), rect);
        assertTrue(rect.x() >= 200 + 4);
        assertTrue(rect.right() <= 400 - 4);

        // Partial width: the 82px gap clamps the button to its 74px maximum width.
        Rect partial = BackToMenuButtonMath.topBarBetween(854, 200, 290, 2, 16);
        assertEquals(new Rect(204, 2, 74, 16), partial);
        assertTrue(partial.right() <= 290 - 4);
    }

    @Test
    void topBarBetweenRejectsNarrowGapsAndBadInputs() {
        assertEquals(Rect.EMPTY, BackToMenuButtonMath.topBarBetween(854, 200, 240, 4, 18));
        assertEquals(Rect.EMPTY, BackToMenuButtonMath.topBarBetween(854, 200, 400, 4, 11));
        assertEquals(Rect.EMPTY, BackToMenuButtonMath.topBarBetween(0, 200, 400, 4, 18));
    }

    @Test
    void rectEmptyContainsAndIntersectsSemantics() {
        assertTrue(Rect.EMPTY.isEmpty());
        assertFalse(Rect.EMPTY.contains(0.0, 0.0));
        Rect a = new Rect(10, 20, 30, 40);
        assertEquals(40, a.right());
        assertEquals(60, a.bottom());
        assertTrue(a.intersects(new Rect(39, 59, 10, 10)));
        assertFalse(a.intersects(new Rect(40, 20, 10, 40)));
        assertFalse(a.intersects(new Rect(10, 60, 30, 10)));
        assertFalse(a.intersects(Rect.EMPTY));
        assertFalse(a.intersects(null));
    }
}

package dev.fugu.companion.client.emoji;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChatOverlayAnchorTest {
    @Test
    void anchorBottomClampsToHudBandForOneToThreeLines() {
        // Logical 542x360 / 640x360: 1 line inputTopY = sh-12, each extra line -9.
        assertEquals(320, ChatOverlayAnchor.anchorBottom(348, 360));
        assertEquals(320, ChatOverlayAnchor.anchorBottom(339, 360));
        assertEquals(320, ChatOverlayAnchor.anchorBottom(330, 360));
    }

    @Test
    void anchorBottomFollowsInputTopFromFourLinesUp() {
        assertEquals(319, ChatOverlayAnchor.anchorBottom(321, 360));
        assertEquals(310, ChatOverlayAnchor.anchorBottom(312, 360));
        assertEquals(301, ChatOverlayAnchor.anchorBottom(303, 360));
    }

    @Test
    void anchorBottomAt427x240() {
        assertEquals(200, ChatOverlayAnchor.anchorBottom(228, 240));
        assertEquals(200, ChatOverlayAnchor.anchorBottom(219, 240));
        assertEquals(200, ChatOverlayAnchor.anchorBottom(210, 240));
        assertEquals(199, ChatOverlayAnchor.anchorBottom(201, 240));
        assertEquals(190, ChatOverlayAnchor.anchorBottom(192, 240));
    }

    @Test
    void oneLineAnchorIsScreenHeightMinusForty() {
        assertEquals(320, ChatOverlayAnchor.anchorBottom(360 - 12, 360));
        assertEquals(200, ChatOverlayAnchor.anchorBottom(240 - 12, 240));
        assertEquals(960, ChatOverlayAnchor.anchorBottom(1000 - 12, 1000));
    }

    @Test
    void panelTopSitsDirectlyAboveAnchorBottom() {
        assertEquals(130, ChatOverlayAnchor.panelTop(190, 348, 360));
        assertEquals(130, ChatOverlayAnchor.panelTop(190, 330, 360));
        assertEquals(129, ChatOverlayAnchor.panelTop(190, 321, 360));
        assertEquals(120, ChatOverlayAnchor.panelTop(190, 312, 360));
        assertEquals(10, ChatOverlayAnchor.panelTop(190, 228, 240));
        assertEquals(286, ChatOverlayAnchor.panelTop(34, 348, 360));
        assertEquals(276, ChatOverlayAnchor.panelTop(34, 312, 360));
    }

    @Test
    void panelTopClampsAtTopMargin() {
        assertEquals(4, ChatOverlayAnchor.panelTop(1000, 348, 360));
        assertEquals(4, ChatOverlayAnchor.panelTop(316, 348, 360));
        assertEquals(5, ChatOverlayAnchor.panelTop(315, 348, 360));
    }

    @Test
    void panelTopTreatsNonPositiveHeightAsZero() {
        assertEquals(320, ChatOverlayAnchor.panelTop(0, 348, 360));
        assertEquals(320, ChatOverlayAnchor.panelTop(-5, 348, 360));
    }

    @Test
    void availableHeightIsAnchorBottomMinusTopMarginClampedAtZero() {
        assertEquals(316, ChatOverlayAnchor.availableHeight(348, 360));
        assertEquals(306, ChatOverlayAnchor.availableHeight(312, 360));
        assertEquals(196, ChatOverlayAnchor.availableHeight(228, 240));
        assertEquals(120, ChatOverlayAnchor.availableHeight(126, 360));
        assertEquals(119, ChatOverlayAnchor.availableHeight(125, 360));
    }

    @Test
    void fitsComparesAgainstAvailableHeight() {
        assertTrue(ChatOverlayAnchor.fits(316, 348, 360));
        assertFalse(ChatOverlayAnchor.fits(317, 348, 360));
        assertTrue(ChatOverlayAnchor.fits(0, 348, 360));
        assertTrue(ChatOverlayAnchor.fits(-1, 348, 360));
        assertTrue(ChatOverlayAnchor.fits(120, 126, 360));
        assertFalse(ChatOverlayAnchor.fits(120, 125, 360));
    }

    @Test
    void zeroAndNegativeDimensionsAreSafe() {
        assertEquals(-2, ChatOverlayAnchor.anchorBottom(0, 0));
        assertEquals(0, ChatOverlayAnchor.availableHeight(0, 0));
        assertEquals(4, ChatOverlayAnchor.panelTop(10, 0, 0));
        assertEquals(0, ChatOverlayAnchor.anchorBottom(348, 0));
        assertEquals(0, ChatOverlayAnchor.anchorBottom(348, -50));
        assertEquals(0, ChatOverlayAnchor.availableHeight(348, 0));
        assertEquals(-102, ChatOverlayAnchor.anchorBottom(-100, 360));
        assertEquals(0, ChatOverlayAnchor.availableHeight(-100, 360));
        assertFalse(ChatOverlayAnchor.fits(1, -100, 360));
        assertTrue(ChatOverlayAnchor.fits(0, 0, 0));
        assertFalse(ChatOverlayAnchor.fits(1, 0, 0));
    }

    @Test
    void extremeInputTopYDoesNotOverflow() {
        assertEquals(320, ChatOverlayAnchor.anchorBottom(Integer.MAX_VALUE, 360));
        assertTrue(ChatOverlayAnchor.anchorBottom(Integer.MIN_VALUE, 360) < 0);
        assertEquals(0, ChatOverlayAnchor.availableHeight(Integer.MIN_VALUE, 360));
        assertEquals(4, ChatOverlayAnchor.panelTop(10, Integer.MIN_VALUE, 360));
    }

    @Test
    void fittedPanelNeverInvertsTopAndBottom() {
        int[][] cases = {
            {348, 360},
            {312, 360},
            {228, 240},
            {126, 360},
            {999, 1040},
        };
        for (int[] c : cases) {
            int available = ChatOverlayAnchor.availableHeight(c[0], c[1]);
            assertTrue(available > 0);
            int top = ChatOverlayAnchor.panelTop(available, c[0], c[1]);
            int bottom = ChatOverlayAnchor.anchorBottom(c[0], c[1]);
            assertTrue(top >= ChatOverlayAnchor.TOP_MARGIN);
            assertTrue(top < bottom);
            assertEquals(bottom, top + available);
        }
    }

    @Test
    void anchorBottomIsNonIncreasingAsInputRises() {
        int[] tops = {348, 339, 330, 321, 312, 303};
        int previous = Integer.MAX_VALUE;
        for (int top : tops) {
            int anchor = ChatOverlayAnchor.anchorBottom(top, 360);
            assertTrue(anchor <= previous);
            previous = anchor;
        }
    }
}

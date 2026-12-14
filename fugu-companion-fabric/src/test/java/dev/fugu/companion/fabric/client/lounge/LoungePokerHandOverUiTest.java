package dev.fugu.companion.fabric.client.lounge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.lounge.LoungeCardLayoutMath;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.TableLayout;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * [G8-M43-06] poker HAND_OVER personal cash-out affordance on {@link FuguCardTableScreen}:
 * a seated player must be able to clearly press 「精算して離席」 (ACT_POKER_LEAVE).
 */
class LoungePokerHandOverUiTest {

    @Test
    void detectsHandOverPhaseCaseInsensitively() {
        assertTrue(FuguCardTableScreen.isPokerHandOverPhase("HAND_OVER"));
        assertTrue(FuguCardTableScreen.isPokerHandOverPhase("hand_over"));
        assertTrue(FuguCardTableScreen.isPokerHandOverPhase(" HAND_OVER "));

        assertFalse(FuguCardTableScreen.isPokerHandOverPhase("BETTING"));
        assertFalse(FuguCardTableScreen.isPokerHandOverPhase("SHOWDOWN"));
        assertFalse(FuguCardTableScreen.isPokerHandOverPhase(""));
        assertFalse(FuguCardTableScreen.isPokerHandOverPhase(null));

        assertEquals("ハンド終了（精算可）", FuguCardTableScreen.pokerPhaseJp("HAND_OVER"));
    }

    @Test
    void handOverLeaveButtonReadsCashOutAndOtherPhasesReadLeaveTable() {
        assertEquals("精算して離席", FuguCardTableScreen.pokerLeaveButtonLabel("HAND_OVER"));
        assertEquals("テーブルを離れる", FuguCardTableScreen.pokerLeaveButtonLabel("SHOWDOWN"));
        assertEquals("テーブルを離れる", FuguCardTableScreen.pokerLeaveButtonLabel("FINISHED"));
        assertEquals("テーブルを離れる", FuguCardTableScreen.pokerLeaveButtonLabel(null));
    }

    @Test
    void onlySeatedViewersWithInstallationCanCashOutAtHandOver() {
        assertTrue(FuguCardTableScreen.canCashOutAtHandOver("HAND_OVER", 0, true));
        assertTrue(FuguCardTableScreen.canCashOutAtHandOver("HAND_OVER", 3, true));

        // Spectator (no seat) or unbound installation cannot cash out.
        assertFalse(FuguCardTableScreen.canCashOutAtHandOver("HAND_OVER", -1, true));
        assertFalse(FuguCardTableScreen.canCashOutAtHandOver("HAND_OVER", 0, false));

        // Cash-out is HAND_OVER-only; betting phases use fold/check/raise instead.
        assertFalse(FuguCardTableScreen.canCashOutAtHandOver("BETTING", 0, true));
        assertFalse(FuguCardTableScreen.canCashOutAtHandOver(null, 0, true));
    }

    @Test
    void juiceBannerNeverOverlapsOpponentSeatsAndClearsPokerCenterWhenRoomPermits() {
        int bannerH = 16;
        int[][] resolutions = {{640, 360}, {480, 270}, {360, 220}};
        for (int[] res : resolutions) {
            int sw = res[0];
            int sh = res[1];
            boolean standardSize = sw >= 480 && sh >= 270;
            for (int oppCount = 1; oppCount <= 5; oppCount++) {
                TableLayout layout =
                        LoungeCardLayoutMath.computeTableLayout(sw, sh, oppCount, 5, -1, Set.of());
                for (boolean isPoker : new boolean[] {true, false}) {
                    int by = FuguCardTableScreen.computeJuiceBannerY(layout, isPoker, bannerH);
                    Rect banner =
                            new Rect(
                                    layout.tableFrame().x() + 6,
                                    by,
                                    Math.max(40, layout.tableFrame().w() - 12),
                                    bannerH);
                    assertTrue(
                            layout.panel().containsRect(banner),
                            "Banner must fit inside panel at "
                                    + sw + "x" + sh + " opp=" + oppCount + " poker=" + isPoker);
                    for (Rect seat : layout.opponentSeats()) {
                        assertFalse(
                                banner.intersects(seat),
                                "Banner overlapped opponent seat at "
                                        + sw + "x" + sh + " opp=" + oppCount + " poker=" + isPoker);
                    }
                    if (isPoker && standardSize) {
                        assertFalse(
                                banner.intersects(layout.potArea()),
                                "Poker banner overlapped potArea at " + sw + "x" + sh + " opp=" + oppCount);
                        Rect commR = layout.communityCardsArea();
                        int ch = Math.min(46, commR.h());
                        int cy = commR.y() + Math.max(0, (commR.h() - ch) / 2);
                        Rect drawnComm = new Rect(commR.x(), cy, commR.w(), ch);
                        assertFalse(
                                banner.intersects(drawnComm),
                                "Poker banner overlapped community cards at "
                                        + sw + "x" + sh + " opp=" + oppCount);
                    }
                }
            }
            TableLayout emptyOppLayout =
                    LoungeCardLayoutMath.computeTableLayout(sw, sh, 0, 5, -1, Set.of());
            assertEquals(
                    emptyOppLayout.feltArea().y() + 2,
                    FuguCardTableScreen.computeJuiceBannerY(emptyOppLayout, false, bannerH));
            assertEquals(
                    emptyOppLayout.feltArea().y() + 2,
                    FuguCardTableScreen.computeJuiceBannerY(emptyOppLayout, true, bannerH));
        }
    }
}

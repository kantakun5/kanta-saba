package dev.fugu.companion.fabric.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeHudClientState;
import dev.fugu.companion.client.life.LifeHudClientState.FloatKind;
import dev.fugu.companion.client.life.LifeHudClientState.FloatView;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeHudFloatLayoutMathTest {

    private static FloatView floatAt(int kindWire, long receivedMonoMs) {
        return FloatView.at(kindWire, 0, 100L, receivedMonoMs);
    }

    @Test
    void localFloatAreaSitsAboveBoxInsteadOfCollapsingToHeightOne() {
        // Regression shape of C-P1-5: the overlay pose is translated to the box origin,
        // so the local box is (0,0,224,46). Screen-coordinate subdivision of that box
        // produced a height-1 float area and every fy < 0.
        Rect localBox = new Rect(0, 0, 224, 46);
        Rect area = LifeHudFloatLayoutMath.floatAreaForLocalBox(localBox);
        assertEquals(new Rect(0, -18, 224, 18), area);
        assertEquals(localBox.y(), area.bottom());
        assertTrue(area.height() >= LifeHudFloatLayoutMath.FLOAT_TEXT_HEIGHT);
    }

    @Test
    void placementsStackNewestFirstAboveBoxUpToEight() {
        Rect area = LifeHudFloatLayoutMath.floatAreaForLocalBox(new Rect(0, 0, 224, 46));
        List<FloatView> floats = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            floats.add(floatAt(FloatKind.JOB_XP.wire(), 1_000L + i));
        }
        List<LifeHudFloatLayoutMath.Placement> placements =
                LifeHudFloatLayoutMath.placements(area, floats, 2_000L, true);

        assertEquals(LifeHudFloatLayoutMath.MAX_VISIBLE_FLOATS, placements.size());
        assertEquals(8, LifeHudClientState.MAX_FLOATS);
        assertEquals(9, placements.get(0).index(), "newest float first");
        assertEquals(2, placements.get(7).index(), "oldest two floats are dropped");
        int firstY = area.bottom() - LifeHudFloatLayoutMath.FLOAT_TEXT_HEIGHT;
        assertEquals(firstY, placements.get(0).y());
        assertEquals(3, placements.get(0).x());
        for (int i = 1; i < placements.size(); i++) {
            assertEquals(
                    placements.get(i - 1).y() - LifeHudFloatLayoutMath.FLOAT_ROW_HEIGHT,
                    placements.get(i).y(),
                    "rows stack upward by one row height");
        }
        assertTrue(placements.get(0).y() < 0, "first float must sit above the local box top");
    }

    @Test
    void unknownFloatsAreSkippedWithoutConsumingARow() {
        Rect area = LifeHudFloatLayoutMath.floatAreaForLocalBox(new Rect(0, 0, 224, 46));
        List<FloatView> floats =
                List.of(
                        floatAt(FloatKind.JOB_XP.wire(), 1_000L),
                        floatAt(FloatKind.UNKNOWN.wire(), 1_100L),
                        floatAt(FloatKind.COIN_MINOR.wire(), 1_200L));
        List<LifeHudFloatLayoutMath.Placement> placements =
                LifeHudFloatLayoutMath.placements(area, floats, 2_000L, true);
        assertEquals(2, placements.size());
        assertEquals(2, placements.get(0).index());
        assertEquals(0, placements.get(1).index());
    }

    @Test
    void riseIsCappedAndDisabledByReduceMotion() {
        long now = 10_000L;
        assertEquals(0, LifeHudFloatLayoutMath.risePx(now - 30_000L, now, true));
        assertEquals(3, LifeHudFloatLayoutMath.risePx(now - 1_800L, now, false));
        assertEquals(
                LifeHudFloatLayoutMath.MAX_RISE_PX,
                LifeHudFloatLayoutMath.risePx(40_000L, 100_000L, false));
        assertEquals(0, LifeHudFloatLayoutMath.risePx(-1L, now, false));

        Rect area = LifeHudFloatLayoutMath.floatAreaForLocalBox(new Rect(0, 0, 224, 46));
        List<FloatView> floats = List.of(floatAt(FloatKind.LEVEL_UP.wire(), now - 1_800L));
        int animatedY = LifeHudFloatLayoutMath.placements(area, floats, now, false).get(0).y();
        int staticY = LifeHudFloatLayoutMath.placements(area, floats, now, true).get(0).y();
        assertEquals(staticY - 3, animatedY);
    }

    @Test
    void emptyInputsYieldNoPlacementsAndZeroArea() {
        Rect zero = new Rect(0, 0, 0, 0);
        assertEquals(zero, LifeHudFloatLayoutMath.floatAreaForLocalBox(null));
        assertEquals(zero, LifeHudFloatLayoutMath.floatAreaForLocalBox(zero));
        assertTrue(LifeHudFloatLayoutMath.placements(null, List.of(), 0L, false).isEmpty());
        assertTrue(LifeHudFloatLayoutMath.placements(zero, List.of(floatAt(2, 0L)), 0L, false).isEmpty());
        assertTrue(
                LifeHudFloatLayoutMath.placements(
                                new Rect(0, -18, 224, 18), null, 0L, false)
                        .isEmpty());
        assertTrue(
                LifeHudFloatLayoutMath.placements(
                                new Rect(0, -18, 224, 18), List.of(), 0L, false)
                        .isEmpty());
    }
}

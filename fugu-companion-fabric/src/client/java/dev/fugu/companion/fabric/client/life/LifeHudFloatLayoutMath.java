package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.client.life.LifeHudClientState;
import dev.fugu.companion.client.life.LifeHudClientState.FloatView;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure local-coordinate maths for the life-HUD floating-gain texts (no Minecraft types).
 *
 * <p>{@code LifeHudLayoutMath.subdivide} derives its float area from a <em>screen</em>
 * box ({@code y - 18 .. y}); {@link LifeHudOverlay} however renders inside a pose
 * translated to the box origin, so it must work in local coordinates where the area
 * above the box legitimately has a negative {@code y}. Passing the local {@code (0,0)}
 * box to {@code subdivide} collapsed the float area to height 1 and every float computed
 * {@code fy < 0} in local space and was skipped. This helper computes the float area
 * directly in local coordinates and stacks newest-first placements upward from the top
 * edge of the box.
 */
public final class LifeHudFloatLayoutMath {
    /** Floats held by {@link LifeHudClientState} (FIFO cap); the overlay shows at most this many. */
    public static final int MAX_VISIBLE_FLOATS = LifeHudClientState.MAX_FLOATS;

    public static final int FLOAT_AREA_HEIGHT = 18;
    public static final int FLOAT_ROW_HEIGHT = 10;
    public static final int FLOAT_TEXT_HEIGHT = 9;
    /** Upward drift in px, {@code +1} per {@link #RISE_STEP_MS} of age, capped. */
    public static final int MAX_RISE_PX = 6;
    public static final long RISE_STEP_MS = 600L;

    private LifeHudFloatLayoutMath() {}

    /** One float to draw: index into the source list plus local {@code (x, y)}. */
    public record Placement(int index, int x, int y) {}

    /**
     * Float area in the same (local) coordinate space as {@code localBox}: the strip
     * directly above the box, so its bottom edge is the box top edge. Negative {@code y}
     * is expected and correct under the overlay's translated pose.
     */
    public static Rect floatAreaForLocalBox(Rect localBox) {
        if (localBox == null || localBox.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        return new Rect(
                localBox.x(),
                localBox.y() - FLOAT_AREA_HEIGHT,
                localBox.width(),
                FLOAT_AREA_HEIGHT);
    }

    /** Upward drift for one float; static (0) under reduce-motion or without a receive stamp. */
    public static int risePx(long receivedMonoMs, long nowMonoMs, boolean reduceMotion) {
        if (reduceMotion || receivedMonoMs < 0L) {
            return 0;
        }
        long age = Math.max(0L, nowMonoMs - receivedMonoMs);
        long rise = age / RISE_STEP_MS;
        return (int) Math.min((long) MAX_RISE_PX, rise);
    }

    /**
     * Newest-first placements (at most {@link #MAX_VISIBLE_FLOATS}) inside {@code area},
     * stacked upward from the area bottom. {@code UNKNOWN} floats render no text and are
     * skipped without consuming a row.
     */
    public static List<Placement> placements(
            Rect area, List<FloatView> floats, long nowMonoMs, boolean reduceMotion) {
        if (area == null || area.isEmpty() || floats == null || floats.isEmpty()) {
            return List.of();
        }
        List<Placement> out = new ArrayList<>(Math.min(MAX_VISIBLE_FLOATS, floats.size()));
        int shown = 0;
        for (int i = floats.size() - 1; i >= 0 && shown < MAX_VISIBLE_FLOATS; i--) {
            FloatView view = floats.get(i);
            if (view == null || view.floatKind() == LifeHudClientState.FloatKind.UNKNOWN) {
                continue;
            }
            int rise = risePx(view.receivedMonoMs(), nowMonoMs, reduceMotion);
            int y = area.y() + area.height() - FLOAT_TEXT_HEIGHT - shown * FLOAT_ROW_HEIGHT - rise;
            out.add(new Placement(i, area.x() + 3, y));
            shown++;
        }
        return List.copyOf(out);
    }
}

package dev.fugu.companion.client.onboarding;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.market.MarketLayoutMath;
import java.util.List;

/**
 * Pure layout geometry for the B-239 onboarding mini-HUD, first-action toast and welcome panel
 * (design §3-5/§3-7). All coordinates are Minecraft GUI-scaled pixels, like every other
 * {@code *LayoutMath} in this module.
 *
 * <p>Placement contract: the mini-HUD and the onboarding toast form one right-aligned vertical
 * stack (<em>below</em> the stack) whose top is reserved below the default rectangles of the
 * co-visible HUD parts — the minimap ({@code MINIMAP_HUD}, fabric base 112x114 at its default
 * config), the dummy-DPS panel ({@code DUMMY_PANEL}, fabric base 96x36 at its default config)
 * and the first market-news toast ({@code MarketLayoutMath}, 178x38 at margin 6). Default
 * positions are computed through {@link CombatHudLayout#computeRect} so the reservation tracks
 * the real defaults instead of hard-coded guesses. The guarantee is scoped to simultaneous display
 * in the normal (non-raid) context: the raid HUD occupies the same top-right corner by design and
 * the mini-HUD/toast are suppressed while it is active (design §3-7), and user-moved HUD parts
 * keep their user-chosen positions. At extreme sizes (320x180) the existing defaults already
 * overlap each other (minimap bottom &gt; skill-bar top), so no placement can avoid every default
 * there; the stack compresses proportionally instead of overflowing.
 *
 * <p>Simultaneous-display invariant: {@link #computeMiniHud} and {@link #computeToast} are two
 * views of a single stack computation, so whenever both rects are non-empty the toast sits
 * exactly {@link #STACK_GAP} below the mini-HUD and the two never intersect — safe to render in
 * the same frame. When the stack does not fit, both rects are empty together. Fabric-side
 * suppression/shifting for market toasts operates on the returned rect copy and needs no
 * additional API here.
 */
public final class OnboardingLayoutMath {
    public static final int MARGIN = 4;
    public static final int STACK_GAP = 4;

    public static final int MINI_HUD_WIDTH = 156;
    public static final int MINI_HUD_HEIGHT = 54;
    public static final int TOAST_WIDTH = 200;
    public static final int TOAST_HEIGHT = 38;

    /** Fabric {@code MinimapHudOverlay} base size (112x114), used only for the default reserve. */
    public static final int MINIMAP_BASE_WIDTH = 112;
    public static final int MINIMAP_BASE_HEIGHT = 114;

    /** Lower bound of the fabric dummy-panel measure: width &gt;= 96, height = 3 lines*10+6 = 36. */
    public static final int DUMMY_BASE_WIDTH = 96;
    public static final int DUMMY_BASE_HEIGHT = 36;

    public static final int WELCOME_PANEL_WIDTH = 360;
    public static final int WELCOME_PANEL_HEIGHT = 210;

    /** Below this many pixels of vertical room the whole stack is reported empty (hidden). */
    private static final int MIN_STACK_HEIGHT = 40;
    private static final int MIN_MINI_HUD_HEIGHT = 24;
    private static final int MIN_TOAST_HEIGHT = 12;

    private OnboardingLayoutMath() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public boolean contains(double mx, double my) {
            return !isEmpty() && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean contains(int mx, int my) {
            return contains((double) mx, (double) my);
        }

        public boolean intersects(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right() && right() > other.x() && y < other.bottom() && bottom() > other.y();
        }

        public boolean containsRect(Rect inner) {
            if (inner == null || inner.isEmpty()) {
                return true;
            }
            if (isEmpty()) {
                return false;
            }
            return inner.x() >= x
                    && inner.y() >= y
                    && inner.right() <= right()
                    && inner.bottom() <= bottom();
        }
    }

    /**
     * Mini-HUD rect: right-aligned, directly below the reserved default-HUD zone. Title plus
     * three step lines at {@link #MINI_HUD_HEIGHT} on normal screens; compresses on tiny heights.
     */
    public static Rect computeMiniHud(int screenW, int screenH) {
        return stack(screenW, screenH)[0];
    }

    /** First-action toast rect: same right-aligned stack, directly below the mini-HUD. */
    public static Rect computeToast(int screenW, int screenH) {
        return stack(screenW, screenH)[1];
    }

    /**
     * Mini-HUD with a dynamic minimum reserved top (e.g. solver right-column bottom + gap).
     * The effective top is {@code max(defaultReservedTop, minReservedTop)}; values {@code <= 0}
     * (including the solver's {@code -1} sentinel) match the 2-arg legacy behaviour exactly.
     */
    public static Rect computeMiniHud(int screenW, int screenH, int minReservedTop) {
        return stack(screenW, screenH, minReservedTop)[0];
    }

    /** Toast paired with {@link #computeMiniHud(int, int, int)}; both share one stack computation. */
    public static Rect computeToast(int screenW, int screenH, int minReservedTop) {
        return stack(screenW, screenH, minReservedTop)[1];
    }

    /** Centered welcome panel: the {@code ~360x210} reference size shrunk to always fit. */
    public static Rect computeWelcomePanel(int screenW, int screenH) {
        if (screenW <= 0 || screenH <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int w = Math.min(WELCOME_PANEL_WIDTH, Math.max(0, screenW - MARGIN * 2));
        int h = Math.min(WELCOME_PANEL_HEIGHT, Math.max(0, screenH - MARGIN * 2));
        return new Rect((screenW - w) / 2, (screenH - h) / 2, w, h);
    }

    /**
     * Row pitch token for mini-HUD text lines: the 9px MC font at GUI scale 1, growing by one
     * pixel per extra GUI scale (capped), so compact heights can scale their internal rows.
     */
    public static int miniHudLineHeight(int guiScale) {
        int clamped = Math.max(1, Math.min(4, guiScale));
        return Math.max(9, Math.min(12, 8 + clamped));
    }

    private static Rect[] stack(int screenW, int screenH) {
        return stack(screenW, screenH, 0);
    }

    private static Rect[] stack(int screenW, int screenH, int minReservedTop) {
        Rect empty = new Rect(0, 0, 0, 0);
        if (screenW <= 0 || screenH <= 0) {
            return new Rect[] {empty, empty};
        }
        int reservedTop = Math.max(reservedTop(screenW, screenH), minReservedTop);
        int bottomLimit = screenH - MARGIN;
        int available = bottomLimit - reservedTop;
        if (available < MIN_STACK_HEIGHT) {
            return new Rect[] {empty, empty};
        }

        int miniH;
        int toastH;
        int desired = MINI_HUD_HEIGHT + STACK_GAP + TOAST_HEIGHT;
        if (available >= desired) {
            miniH = MINI_HUD_HEIGHT;
            toastH = TOAST_HEIGHT;
        } else {
            // Proportional compression so both rects stay on-screen and disjoint at tiny sizes
            // (e.g. 320x180, where the minimap alone reserves most of the height).
            miniH = Math.max(MIN_MINI_HUD_HEIGHT, available * MINI_HUD_HEIGHT / desired);
            toastH = available - STACK_GAP - miniH;
            if (toastH < MIN_TOAST_HEIGHT) {
                toastH = MIN_TOAST_HEIGHT;
                miniH = available - STACK_GAP - toastH;
            }
        }

        int maxWidth = Math.max(0, screenW - MARGIN * 2);
        int miniW = Math.min(MINI_HUD_WIDTH, maxWidth);
        int toastW = Math.min(TOAST_WIDTH, maxWidth);
        if (miniW <= 0 || toastW <= 0 || miniH <= 0 || toastH <= 0) {
            return new Rect[] {empty, empty};
        }
        Rect mini = new Rect(screenW - MARGIN - miniW, reservedTop, miniW, miniH);
        Rect toast = new Rect(screenW - MARGIN - toastW, reservedTop + miniH + STACK_GAP, toastW, toastH);
        return new Rect[] {mini, toast};
    }

    /**
     * First free y below the default minimap, dummy-DPS panel and first market toast at this
     * resolution. The market stack beyond the first toast is transient and the mini-HUD is
     * suppressed while market toasts are shown (design §3-7), so only the first toast is reserved
     * here; the onboarding toast itself sits far below it via the minimap reservation.
     */
    private static int reservedTop(int screenW, int screenH) {
        CombatHudLayout.ScreenRect minimap = CombatHudLayout.computeRect(
                screenW, screenH, MINIMAP_BASE_WIDTH, MINIMAP_BASE_HEIGHT,
                HudPart.MINIMAP_HUD.defaultConfig());
        CombatHudLayout.ScreenRect dummy = CombatHudLayout.computeRect(
                screenW, screenH, DUMMY_BASE_WIDTH, DUMMY_BASE_HEIGHT,
                HudPart.DUMMY_PANEL.defaultConfig());
        int marketBottom = 0;
        List<MarketLayoutMath.Rect> marketToasts =
                MarketLayoutMath.computeToastRects(screenW, screenH, 1, false, false);
        if (!marketToasts.isEmpty()) {
            marketBottom = marketToasts.get(0).bottom();
        }
        int reserved = Math.max(minimap.y() + minimap.height(),
                Math.max(dummy.y() + dummy.height(), marketBottom));
        return reserved + STACK_GAP;
    }
}

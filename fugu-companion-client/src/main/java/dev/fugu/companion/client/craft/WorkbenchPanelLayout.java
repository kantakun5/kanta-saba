package dev.fugu.companion.client.craft;

/**
 * Pure-Java responsive layout solver for the Crafting Table right-hand Companion side panel.
 *
 * <p>Always anchors on the right side of the vanilla Crafting Table ({@code wbLeft + wbWidth + 6})
 * so the vanilla Recipe Book (which opens to the left) never collides. Adapts seamlessly to recipe
 * book open/close shifts, GUI scale changes, and manual/automatic collapse without leaving the
 * viewport or overlapping the crafting table.
 */
public final class WorkbenchPanelLayout {
    public static final int PANEL_GAP = 6;
    public static final int SCREEN_MARGIN = 4;
    public static final int PREFERRED_WIDTH = 148;
    public static final int COMPACT_LABEL_THRESHOLD = 132;
    public static final int MIN_EXPANDED_WIDTH = 108;
    public static final int PANEL_HEIGHT = 166;
    public static final int COLLAPSE_BTN_SIZE = 14;
    public static final int CTA_BTN_HEIGHT = 20;
    public static final int CHIP_HEIGHT = 20;
    public static final int CHIP_WIDE_WIDTH = 56;
    public static final int CHIP_NARROW_WIDTH = 22;
    public static final Rect EMPTY = new Rect(0, 0, 0, 0);

    public enum Mode {
        HIDDEN,
        EXPANDED,
        COLLAPSED_MANUAL,
        COLLAPSED_AUTO
    }

    public record Rect(int x, int y, int w, int h) {
        public int right() {
            return x + w;
        }

        public int bottom() {
            return y + h;
        }

        public boolean isEmpty() {
            return w <= 0 || h <= 0;
        }

        public boolean contains(double px, double py) {
            return !isEmpty() && px >= x && px < right() && py >= y && py < bottom();
        }
    }

    public record Plan(
            Mode mode,
            boolean compactLabels,
            Rect panelRect,
            Rect toggleRect,
            Rect ctaRect,
            boolean compactCtaLabel,
            boolean chipCompactLabel) {
        public static Plan hidden() {
            return new Plan(Mode.HIDDEN, false, EMPTY, EMPTY, EMPTY, false, false);
        }
    }

    private WorkbenchPanelLayout() {}

    public static Plan solve(
            int screenWidth,
            int screenHeight,
            int wbLeft,
            int wbTop,
            int wbWidth,
            int wbHeight,
            boolean userCollapsed,
            boolean hasSnapshot) {
        if (!hasSnapshot
                || screenWidth <= 0
                || screenHeight <= 0
                || wbWidth <= 0
                || wbHeight <= 0) {
            return Plan.hidden();
        }

        int wbRight = wbLeft + wbWidth;
        int panelX = wbRight + PANEL_GAP;
        int availRight = screenWidth - panelX - SCREEN_MARGIN;
        boolean fitsVertically = screenHeight >= PANEL_HEIGHT + SCREEN_MARGIN * 2;
        boolean canExpand = availRight >= MIN_EXPANDED_WIDTH && fitsVertically;

        if (!userCollapsed && canExpand) {
            int panelW = Math.min(PREFERRED_WIDTH, availRight);
            int panelH = PANEL_HEIGHT;
            int panelY =
                    Math.max(
                            SCREEN_MARGIN,
                            Math.min(wbTop, screenHeight - panelH - SCREEN_MARGIN));
            boolean compactLabels = panelW < COMPACT_LABEL_THRESHOLD;
            Rect panelRect = new Rect(panelX, panelY, panelW, panelH);
            Rect toggleRect =
                    new Rect(
                            panelX + panelW - 6 - COLLAPSE_BTN_SIZE,
                            panelY + 6,
                            COLLAPSE_BTN_SIZE,
                            COLLAPSE_BTN_SIZE);
            Rect ctaRect =
                    new Rect(
                            panelX + 7,
                            panelY + panelH - 7 - CTA_BTN_HEIGHT,
                            panelW - 14,
                            CTA_BTN_HEIGHT);
            boolean compactCtaLabel = ctaRect.w() < 104;
            return new Plan(
                    Mode.EXPANDED,
                    compactLabels,
                    panelRect,
                    toggleRect,
                    ctaRect,
                    compactCtaLabel,
                    false);
        }

        Mode collapsedMode = canExpand ? Mode.COLLAPSED_MANUAL : Mode.COLLAPSED_AUTO;
        if (screenHeight >= CHIP_HEIGHT + SCREEN_MARGIN * 2) {
            int chipY =
                    Math.max(
                            SCREEN_MARGIN,
                            Math.min(wbTop, screenHeight - CHIP_HEIGHT - SCREEN_MARGIN));
            if (availRight >= CHIP_WIDE_WIDTH) {
                return new Plan(
                        collapsedMode,
                        false,
                        EMPTY,
                        new Rect(panelX, chipY, CHIP_WIDE_WIDTH, CHIP_HEIGHT),
                        EMPTY,
                        false,
                        false);
            }
            if (availRight >= CHIP_NARROW_WIDTH) {
                return new Plan(
                        collapsedMode,
                        false,
                        EMPTY,
                        new Rect(panelX, chipY, CHIP_NARROW_WIDTH, CHIP_HEIGHT),
                        EMPTY,
                        false,
                        true);
            }
            int aboveY = wbTop - CHIP_HEIGHT - 2;
            if (aboveY >= SCREEN_MARGIN) {
                int chipW = Math.min(CHIP_WIDE_WIDTH, Math.min(wbWidth, screenWidth - SCREEN_MARGIN * 2));
                if (chipW >= CHIP_NARROW_WIDTH) {
                    int chipX =
                            Math.max(
                                    SCREEN_MARGIN,
                                    Math.min(wbRight - chipW, screenWidth - chipW - SCREEN_MARGIN));
                    return new Plan(
                            collapsedMode,
                            false,
                            EMPTY,
                            new Rect(chipX, aboveY, chipW, CHIP_HEIGHT),
                            EMPTY,
                            false,
                            chipW < CHIP_WIDE_WIDTH);
                }
            }
        }

        return Plan.hidden();
    }
}

package dev.fugu.companion.client.navigation;

/**
 * Pure-Java responsive layout solver for the vanilla station side chips (anvil, brewing stand,
 * furnace/smoker).
 *
 * <p>Anchors on the right side of the vanilla container ({@code containerLeft + containerWidth +
 * 6}) so the vanilla Recipe Book (which opens to the left) never collides. Adapts to recipe-book
 * shifts, GUI scale changes and manual/automatic collapse without leaving the viewport or
 * overlapping the container, mirroring {@code WorkbenchPanelLayout.solve}.
 */
public final class VanillaStationChipLayout {
    public static final int PANEL_GAP = 6;
    public static final int SCREEN_MARGIN = 4;
    public static final int PREFERRED_WIDTH = 148;
    public static final int COMPACT_LABEL_THRESHOLD = 132;
    public static final int MIN_EXPANDED_WIDTH = 108;
    public static final int PANEL_HEIGHT = 112;
    public static final int COLLAPSE_BTN_SIZE = 14;
    public static final int CTA_BTN_HEIGHT = 20;
    public static final int CHIP_HEIGHT = 20;
    public static final int CHIP_WIDE_WIDTH = 58;
    public static final int CHIP_NARROW_WIDTH = 22;

    public static final Rect EMPTY = Rect.EMPTY;

    public enum StationKind {
        ANVIL,
        BREWING_STAND,
        FURNACE_OR_SMOKER
    }

    public enum CookingAvailability {
        UNAVAILABLE,
        CLASSIC_ONLY,
        COMPANION_UI
    }

    public enum Mode {
        HIDDEN,
        EXPANDED,
        COLLAPSED_MANUAL,
        COLLAPSED_AUTO
    }

    public record Rect(int x, int y, int w, int h) {
        public static final Rect EMPTY = new Rect(0, 0, 0, 0);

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

        public boolean intersects(Rect other) {
            return other != null
                    && !isEmpty()
                    && !other.isEmpty()
                    && x < other.right()
                    && other.x() < right()
                    && y < other.bottom()
                    && other.y() < bottom();
        }
    }

    public record ChipCopy(
            String heading,
            String summary,
            String ctaFull,
            String ctaCompact,
            String chipLabel,
            String ctaTooltip) {}

    public record Plan(
            Mode mode,
            StationKind kind,
            boolean compactLabels,
            Rect panelRect,
            Rect toggleRect,
            Rect ctaRect,
            boolean compactCtaLabel,
            boolean chipCompactLabel) {
        public static Plan hidden(StationKind kind) {
            return new Plan(Mode.HIDDEN, kind, false, EMPTY, EMPTY, EMPTY, false, false);
        }
    }

    private VanillaStationChipLayout() {}

    /**
     * Returns the chip copy for a station. The furnace/smoker summary shows the synced classic
     * dish count only in the Companion UI state with a non-empty synced catalog; otherwise it
     * stays generic so no fixed number is promised while unsynced.
     */
    public static ChipCopy copyFor(
            StationKind kind, CookingAvailability cookingAvail, int syncedClassicDishCount) {
        if (kind == StationKind.ANVIL) {
            return new ChipCopy(
                    "エンチャント鍛造",
                    "Lv2048移植・合成（金床Shift+右）",
                    "鍛造を開く",
                    "鍛造",
                    "鍛造 ▶",
                    "現在開いている金床でエンチャント鍛造を開く");
        }
        if (kind == StationKind.BREWING_STAND) {
            return new ChipCopy(
                    "禁断の錬金炉",
                    "全23種ロマン霊薬・ランク図鑑",
                    "錬金図鑑を開く",
                    "錬金図鑑",
                    "錬金 ▶",
                    "禁断の錬金炉の霊薬図鑑と薬屋リラの入手案内を開く");
        }
        String summary =
                cookingAvail == CookingAvailability.COMPANION_UI && syncedClassicDishCount > 0
                        ? "6種の3D調理器具・定番" + syncedClassicDishCount + "種＆AI料理"
                        : "レシピ図鑑・調理器具・AI料理";
        return new ChipCopy(
                "グルメ料理",
                summary,
                "レシピ手帳を開く",
                "レシピ手帳",
                "料理 ▶",
                "グルメ料理のレシピ図鑑を開く");
    }

    public static boolean isStationAvailable(
            StationKind kind,
            boolean forgeAvailable,
            boolean alchemyAvailable,
            CookingAvailability cookingAvail) {
        if (kind == StationKind.ANVIL) {
            return forgeAvailable;
        }
        if (kind == StationKind.BREWING_STAND) {
            return alchemyAvailable;
        }
        if (kind == StationKind.FURNACE_OR_SMOKER) {
            return cookingAvail != null && cookingAvail != CookingAvailability.UNAVAILABLE;
        }
        return false;
    }

    /**
     * Solves panel/chip placement. A narrow fullscreen recipe book hides the chip entirely;
     * otherwise the panel follows the container's right edge, auto-collapses under narrow
     * widths, and retreats above the container when neither right side nor top fits.
     */
    public static Plan solve(
            StationKind kind,
            int screenWidth,
            int screenHeight,
            int containerLeft,
            int containerTop,
            int containerWidth,
            int containerHeight,
            boolean userCollapsed,
            boolean featureAvailable,
            boolean narrowFullscreenRecipeBook) {
        if (!featureAvailable
                || narrowFullscreenRecipeBook
                || screenWidth <= 0
                || screenHeight <= 0
                || containerWidth <= 0
                || containerHeight <= 0) {
            return Plan.hidden(kind);
        }

        int containerRight = containerLeft + containerWidth;
        int panelX = containerRight + PANEL_GAP;
        int availRight = screenWidth - panelX - SCREEN_MARGIN;
        boolean fitsVertically = screenHeight >= PANEL_HEIGHT + SCREEN_MARGIN * 2;
        boolean canExpand = availRight >= MIN_EXPANDED_WIDTH && fitsVertically;

        if (!userCollapsed && canExpand) {
            int panelW = Math.min(PREFERRED_WIDTH, availRight);
            int panelH = PANEL_HEIGHT;
            int panelY =
                    Math.max(
                            SCREEN_MARGIN,
                            Math.min(containerTop, screenHeight - panelH - SCREEN_MARGIN));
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
                    kind,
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
                            Math.min(containerTop, screenHeight - CHIP_HEIGHT - SCREEN_MARGIN));
            if (availRight >= CHIP_WIDE_WIDTH) {
                return new Plan(
                        collapsedMode,
                        kind,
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
                        kind,
                        false,
                        EMPTY,
                        new Rect(panelX, chipY, CHIP_NARROW_WIDTH, CHIP_HEIGHT),
                        EMPTY,
                        false,
                        true);
            }
            int aboveY = containerTop - CHIP_HEIGHT - 2;
            if (aboveY >= SCREEN_MARGIN) {
                int chipW =
                        Math.min(
                                CHIP_WIDE_WIDTH,
                                Math.min(containerWidth, screenWidth - SCREEN_MARGIN * 2));
                if (chipW >= CHIP_NARROW_WIDTH) {
                    int chipX =
                            Math.max(
                                    SCREEN_MARGIN,
                                    Math.min(
                                            containerRight - chipW,
                                            screenWidth - chipW - SCREEN_MARGIN));
                    return new Plan(
                            collapsedMode,
                            kind,
                            false,
                            EMPTY,
                            new Rect(chipX, aboveY, chipW, CHIP_HEIGHT),
                            EMPTY,
                            false,
                            chipW < CHIP_WIDE_WIDTH);
                }
            }
        }

        return Plan.hidden(kind);
    }
}

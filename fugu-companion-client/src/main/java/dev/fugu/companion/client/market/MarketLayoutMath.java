package dev.fugu.companion.client.market;

import dev.fugu.companion.client.market.MarketSnapshot.CandleBar;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java layout geometry, OHLC chart math, toast positioning, and WCAG-verified color tokens
 * for the Minecraft-native 2-container {@code MarketTerminalScreen} ({@code 442x256}) and
 * top-right {@code MarketNewsToastOverlay}.
 */
public final class MarketLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int PANEL_GAP = 4;
    public static final int INNER_PAD = 6;
    public static final int LEFT_WIDTH_DEFAULT = 136;

    // Non-neon chart palette (WCAG AA >= 4.5:1 verified against CHART_BG #1A1A1C)
    public static final int CHART_BG = McUiPalette.COUNTER_BG; // 0xFF1A1A1C
    public static final int CHART_GRID = 0xFF2D2D31;
    public static final int CHART_BULL = 0xFF4CC348; // emerald green, 7.77:1 on #1A1A1C
    public static final int CHART_BEAR = 0xFFE55B5B; // warm red, 5.36:1 on #1A1A1C
    public static final int CHART_FLAT = 0xFFB8B4AA; // warm stone, 8.46:1 on #1A1A1C
    public static final int CHART_LINE = 0xFFE8B44C; // warm oak gold, 9.57:1 on #1A1A1C
    public static final int CHART_LINE_FILL = 0x2EE8B44C;
    public static final int CHART_VOL_BULL = 0x554CC348;
    public static final int CHART_VOL_BEAR = 0x55E55B5B;
    public static final int CHART_AXIS_TEXT = 0xFFD2CEC4; // 11.08:1 on #1A1A1C
    public static final int CHART_CROSSHAIR = 0x80FFFFFF;

    // Toast dimensions
    public static final int TOAST_WIDTH = 178;
    public static final int TOAST_HEIGHT = 38;
    public static final int TOAST_GAP = 4;
    public static final int TOAST_MARGIN = 6;
    private static final int RAID_PANEL_SAFE_OFFSET = 148;

    private MarketLayoutMath() {}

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
            return inner.x() >= x
                    && inner.y() >= y
                    && inner.right() <= right()
                    && inner.bottom() <= bottom();
        }
    }

    public record Layout(
            Rect panel,
            Rect leftPane,
            Rect leftHeader,
            Rect instrumentRail,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect balancePill,
            Rect chartToolbar,
            Rect fxInfoStrip,
            Rect chartWell,
            Rect orderDeck,
            Rect orderModeRow,
            Rect orderInputRow,
            Rect orderActionRow,
            Rect statusBar,
            Rect summaryStrip,
            Rect listWell,
            Rect listFooter) {

        /** B-238: five top tabs (CHART / PORTFOLIO / ORDERS / NEWS / BOARD). */
        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(4, index));
            int gap = 2;
            int tabW = (tabBar.width() - gap * 4) / 5;
            int tx = tabBar.x() + safeIdx * (tabW + gap);
            int w = safeIdx == 4 ? (tabBar.right() - tx) : tabW;
            return new Rect(tx, tabBar.y(), Math.max(24, w), tabBar.height());
        }

        public Rect instrumentRow(int index, int totalCount) {
            int count = Math.max(1, totalCount);
            int gap = count <= 11 ? 1 : 0;
            int innerH = Math.max(20, instrumentRail.height() - 4);
            int rowH = Math.max(14, (innerH - gap * Math.max(0, count - 1)) / count);
            int y = instrumentRail.y() + 2 + index * (rowH + gap);
            return new Rect(instrumentRail.x() + 2, y, Math.max(20, instrumentRail.width() - 4), rowH);
        }
    }

    public record PriceBounds(long minMinor, long maxMinor, long maxVolume) {
        public long span() {
            return Math.max(1L, maxMinor - minMinor);
        }
    }

    public static Layout compute(int screenW, int screenH, boolean selectedIsFx) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(180, screenH);
        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : 15;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(220, sw - outerPadX * 2));
        int availPanelH = Math.max(150, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        Rect panel = new Rect(panelX, panelY, panelW, panelH);
        int leftW = Math.min(LEFT_WIDTH_DEFAULT, Math.max(108, panelW * 31 / 100));
        int rightW = Math.max(100, panelW - leftW - PANEL_GAP);

        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar = new Rect(panelX + 4, rightPane.y() - tabH, Math.max(96, panelW - 8), tabH);

        // Left pane internal layout
        int lx = leftPane.x() + INNER_PAD;
        int lw = Math.max(40, leftPane.width() - INNER_PAD * 2);
        Rect leftHeader = new Rect(lx, leftPane.y() + INNER_PAD, lw, 18);
        int railY = leftHeader.bottom() + 3;
        int railH = Math.max(40, leftPane.bottom() - INNER_PAD - railY);
        Rect instrumentRail = new Rect(lx, railY, lw, railH);

        // Right pane shared header
        int rx = rightPane.x() + INNER_PAD;
        int rw = Math.max(60, rightPane.width() - INNER_PAD * 2);
        Rect rightHeader = new Rect(rx, rightPane.y() + INNER_PAD, rw, 20);
        int pillW = Math.min(92, Math.max(58, rw / 3));
        Rect balancePill = new Rect(rightHeader.right() - pillW - 3, rightHeader.y() + 3, pillW, 14);

        // CHART tab internal layout
        int curY = rightHeader.bottom() + 3;
        Rect chartToolbar = new Rect(rx, curY, rw, 16);
        curY = chartToolbar.bottom() + 3;

        int fxH = selectedIsFx ? 30 : 0;
        Rect fxInfoStrip = new Rect(rx, curY, rw, fxH);
        if (fxH > 0) {
            curY = fxInfoStrip.bottom() + 3;
        }

        int statusH = 13;
        int deckH = 58;
        int bottomEdge = rightPane.bottom() - INNER_PAD;
        Rect statusBar = new Rect(rx, bottomEdge - statusH, rw, statusH);
        Rect orderDeck = new Rect(rx, statusBar.y() - 2 - deckH, rw, deckH);
        int chartBottom = orderDeck.y() - 3;
        int chartH = Math.max(40, chartBottom - curY);
        Rect chartWell = new Rect(rx, curY, rw, chartH);

        int dx = orderDeck.x() + 3;
        int dw = Math.max(40, orderDeck.width() - 6);
        Rect orderModeRow = new Rect(dx, orderDeck.y() + 3, dw, 14);
        Rect orderInputRow = new Rect(dx, orderModeRow.bottom() + 3, dw, 16);
        Rect orderActionRow = new Rect(dx, orderInputRow.bottom() + 3, dw, 16);

        // PORTFOLIO / ORDERS / NEWS tab layout
        int listTop = rightHeader.bottom() + 3;
        Rect summaryStrip = new Rect(rx, listTop, rw, 30);
        Rect listFooter = new Rect(rx, bottomEdge - 13, rw, 13);
        int listWellY = summaryStrip.bottom() + 3;
        int listWellH = Math.max(40, listFooter.y() - 3 - listWellY);
        Rect listWell = new Rect(rx, listWellY, rw, listWellH);

        return new Layout(
                panel,
                leftPane,
                leftHeader,
                instrumentRail,
                rightPane,
                tabBar,
                rightHeader,
                balancePill,
                chartToolbar,
                fxInfoStrip,
                chartWell,
                orderDeck,
                orderModeRow,
                orderInputRow,
                orderActionRow,
                statusBar,
                summaryStrip,
                listWell,
                listFooter);
    }

    public static PriceBounds computePriceBounds(List<CandleBar> candles) {
        if (candles == null || candles.isEmpty()) {
            return new PriceBounds(9_500L, 10_500L, 1L);
        }
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        long maxVol = 0L;
        for (CandleBar c : candles) {
            long lo = Math.min(c.lowUnitMinor(), Math.min(c.openUnitMinor(), c.closeUnitMinor()));
            long hi = Math.max(c.highUnitMinor(), Math.max(c.openUnitMinor(), c.closeUnitMinor()));
            if (lo > 0L) {
                min = Math.min(min, lo);
            }
            if (hi > 0L) {
                max = Math.max(max, hi);
            }
            maxVol = Math.max(maxVol, c.volumeMinor());
        }
        if (min == Long.MAX_VALUE || max == Long.MIN_VALUE) {
            return new PriceBounds(9_500L, 10_500L, Math.max(1L, maxVol));
        }
        long span = max - min;
        long pad = span <= 0L ? Math.max(100L, max / 25L) : Math.max(20L, span / 8L);
        long paddedMin = Math.max(1L, min - pad);
        long paddedMax = max + pad;
        if (paddedMax <= paddedMin) {
            paddedMax = paddedMin + 100L;
        }
        return new PriceBounds(paddedMin, paddedMax, Math.max(1L, maxVol));
    }

    public static int priceToY(long priceMinor, PriceBounds bounds, int plotTop, int plotHeight) {
        if (plotHeight <= 1 || bounds == null) {
            return plotTop;
        }
        double ratio = (double) (priceMinor - bounds.minMinor()) / (double) bounds.span();
        double clamped = Math.max(0.0, Math.min(1.0, ratio));
        return plotTop + plotHeight - 1 - (int) Math.round(clamped * (plotHeight - 1));
    }

    public static List<Rect> computeToastRects(
            int screenW, int screenH, int count, boolean raidHudActive, boolean perfLineActive) {
        int safeCount = Math.max(0, Math.min(MarketClientState.MAX_VISIBLE_TOASTS, count));
        if (safeCount == 0) {
            return List.of();
        }
        int w = Math.min(TOAST_WIDTH, Math.max(120, screenW - TOAST_MARGIN * 2));
        int x = screenW - TOAST_MARGIN - w;
        if (raidHudActive) {
            if (screenW < w + RAID_PANEL_SAFE_OFFSET + TOAST_MARGIN * 2) {
                return List.of();
            }
            x = screenW - TOAST_MARGIN - RAID_PANEL_SAFE_OFFSET - w;
        }
        x = Math.max(TOAST_MARGIN, x);
        int startY = perfLineActive ? (TOAST_MARGIN + 12) : TOAST_MARGIN;
        List<Rect> rects = new ArrayList<>(safeCount);
        for (int i = 0; i < safeCount; i++) {
            int y = startY + i * (TOAST_HEIGHT + TOAST_GAP);
            if (y + TOAST_HEIGHT > screenH - 40) {
                break;
            }
            rects.add(new Rect(x, y, w, TOAST_HEIGHT));
        }
        return List.copyOf(rects);
    }

    public static int categoryAccentColor(String category, int deltaBps) {
        if (category == null) {
            return McUiPalette.WOOD_BEVEL_LIGHT;
        }
        return switch (category.trim().toUpperCase(Locale.ROOT)) {
            case "BAND_HALT", "FX_HALT" -> 0xFFB02A2A;
            case "DIVIDEND" -> 0xFFD4961C;
            case "MOVE" -> deltaBps >= 0 ? 0xFF2D8A3E : 0xFFB83232;
            case "FX" -> 0xFF28649C;
            case "REGIME" -> 0xFF6E4494;
            default -> 0xFF7B5434;
        };
    }

    public static int regimeBadgeColor(String regime) {
        if (regime == null) {
            return McUiPalette.DARK_TEXT_MUTED;
        }
        return switch (regime.trim().toUpperCase(Locale.ROOT)) {
            case "BULL" -> McUiPalette.DARK_GREEN;
            case "BEAR" -> McUiPalette.DARK_CORAL_RED;
            default -> McUiPalette.DARK_GOLD;
        };
    }

    public static String formatCoins(long minor) {
        boolean neg = minor < 0L;
        long abs = minor == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(minor);
        long whole = abs / 100L;
        long frac = abs % 100L;
        String prefix = neg ? "-¥" : "¥";
        if (frac == 0L) {
            return String.format(Locale.ROOT, "%s%,d", prefix, whole);
        }
        return String.format(Locale.ROOT, "%s%,d.%02d", prefix, whole, frac);
    }

    public static String formatSignedCoins(long minor) {
        if (minor > 0L) {
            return "+" + formatCoins(minor);
        }
        if (minor < 0L) {
            return formatCoins(minor);
        }
        return "±¥0";
    }

    public static String formatCompactPrice(long minor) {
        long abs = minor == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(minor);
        long whole = abs / 100L;
        long frac = abs % 100L;
        if (frac == 0L || whole >= 1000L) {
            return String.format(Locale.ROOT, "%,d", whole);
        }
        return String.format(Locale.ROOT, "%,d.%02d", whole, frac);
    }

    public static String formatDeltaBps(int bps) {
        if (bps == 0) {
            return "0.0%";
        }
        return String.format(Locale.ROOT, "%+.1f%%", bps / 100.0);
    }
}

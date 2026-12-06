package dev.fugu.companion.client.forge;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * Pure-Java layout calculator for the Plan C v2 Enchant Forge screen ({@code 442x256} floating
 * two-container Minecraft stone & wood window).
 */
public final class ForgeLayoutMath {
    public static final int BASE_WIDTH = 442;
    public static final int BASE_HEIGHT = 256;
    public static final int LEFT_WIDTH = 158;
    public static final int CONTAINER_GAP = 4;
    public static final int RIGHT_WIDTH = BASE_WIDTH - LEFT_WIDTH - CONTAINER_GAP; // 280
    public static final int INV_COLS = 4;
    public static final int INV_ROWS = 4;
    public static final int INV_PER_PAGE = INV_COLS * INV_ROWS; // 16
    public static final int ENCHANT_VISIBLE_ROWS = 4;

    private static final ThreadLocal<DecimalFormat> COMMA_INT =
            ThreadLocal.withInitial(
                    () -> new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.US)));

    private ForgeLayoutMath() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(double mx, double my) {
            return mx >= x && mx < right() && my >= y && my < bottom();
        }
    }

    public record Layout(
            Rect outer,
            Rect leftPanel,
            Rect rightPanel,
            Rect leftHeader,
            Rect modeBaseBtn,
            Rect modeMatBtn,
            Rect invWell,
            Rect prevPageBtn,
            Rect pageLabelRect,
            Rect nextPageBtn,
            Rect leftFooter,
            Rect rightHeader,
            Rect classicBtn,
            // PREP phase
            Rect baseSlotCard,
            Rect baseClearBtn,
            Rect arrowBox,
            Rect matSlotCard,
            Rect matClearBtn,
            Rect enchantWell,
            Rect previewCard,
            Rect selectAllBtn,
            Rect clearSelBtn,
            Rect forgeCtaBtn,
            // FORGING / RESULT phase
            Rect stageBox,
            Rect tugBarBox,
            Rect tugTrackRect,
            Rect resultCard,
            Rect continueBtn,
            Rect closeBtn) {
        public Rect invCellRect(int indexOnPage) {
            int col = indexOnPage % INV_COLS;
            int row = indexOnPage / INV_COLS;
            int pad = 3;
            int gap = 2;
            int cellW = (invWell.width() - pad * 2 - gap * (INV_COLS - 1)) / INV_COLS;
            int cellH = (invWell.height() - pad * 2 - gap * (INV_ROWS - 1)) / INV_ROWS;
            int cx = invWell.x() + pad + col * (cellW + gap);
            int cy = invWell.y() + pad + row * (cellH + gap);
            return new Rect(cx, cy, cellW, cellH);
        }

        public Rect enchantRowRect(int visibleIndex) {
            int pad = 2;
            int scrollReserve = 8;
            int rowH = (enchantWell.height() - pad * 2) / ENCHANT_VISIBLE_ROWS;
            int rx = enchantWell.x() + pad;
            int ry = enchantWell.y() + pad + visibleIndex * rowH;
            int rw = Math.max(40, enchantWell.width() - pad * 2 - scrollReserve);
            return new Rect(rx, ry, rw, rowH - 1);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int safeW = Math.max(320, screenW);
        int safeH = Math.max(228, screenH);
        int totalW = Math.min(BASE_WIDTH, safeW - 8);
        int totalH = Math.min(BASE_HEIGHT, safeH - 8);
        int ox = Math.max(4, (safeW - totalW) / 2);
        int oy = Math.max(4, (safeH - totalH) / 2);

        int leftW = Math.max(128, Math.min(LEFT_WIDTH, (totalW * 36) / 100));
        int rightW = totalW - leftW - CONTAINER_GAP;

        Rect outer = new Rect(ox, oy, totalW, totalH);
        Rect leftPanel = new Rect(ox, oy, leftW, totalH);
        Rect rightPanel = new Rect(ox + leftW + CONTAINER_GAP, oy, rightW, totalH);

        int pad = 6;
        int lInX = leftPanel.x() + pad;
        int lInW = leftPanel.width() - pad * 2;
        int lY = leftPanel.y() + pad;

        Rect leftHeader = new Rect(lInX, lY, lInW, 22);
        int modeY = leftHeader.bottom() + 4;
        int halfBtnW = (lInW - 4) / 2;
        Rect modeBaseBtn = new Rect(lInX, modeY, halfBtnW, 18);
        Rect modeMatBtn = new Rect(modeBaseBtn.right() + 4, modeY, lInW - halfBtnW - 4, 18);

        int leftFooterH = 28;
        int leftPageH = 16;
        int invTop = modeBaseBtn.bottom() + 4;
        int leftFooterY = leftPanel.bottom() - pad - leftFooterH;
        int leftPageY = leftFooterY - 4 - leftPageH;
        int invH = Math.max(64, leftPageY - 4 - invTop);
        Rect invWell = new Rect(lInX, invTop, lInW, invH);

        int navW = 36;
        Rect prevPageBtn = new Rect(lInX, leftPageY, navW, leftPageH);
        Rect nextPageBtn = new Rect(lInX + lInW - navW, leftPageY, navW, leftPageH);
        Rect pageLabelRect =
                new Rect(
                        prevPageBtn.right() + 2,
                        leftPageY,
                        Math.max(20, nextPageBtn.x() - 2 - (prevPageBtn.right() + 2)),
                        leftPageH);
        Rect leftFooter = new Rect(lInX, leftFooterY, lInW, leftFooterH);

        // Right container
        int rInX = rightPanel.x() + pad;
        int rInW = rightPanel.width() - pad * 2;
        int rY = rightPanel.y() + pad;

        Rect rightHeader = new Rect(rInX, rY, rInW, 22);
        int classicW = 42;
        Rect classicBtn = new Rect(rightHeader.right() - classicW - 3, rightHeader.y() + 3, classicW, 16);

        // PREP layout
        int slotsTop = rightHeader.bottom() + 4;
        int slotsH = 44;
        int arrowW = 24;
        int slotCardW = (rInW - arrowW - 8) / 2;
        Rect baseSlotCard = new Rect(rInX, slotsTop, slotCardW, slotsH);
        Rect baseClearBtn = new Rect(baseSlotCard.right() - 16, baseSlotCard.y() + 3, 13, 13);
        Rect arrowBox = new Rect(baseSlotCard.right() + 4, slotsTop, arrowW, slotsH);
        Rect matSlotCard =
                new Rect(arrowBox.right() + 4, slotsTop, rInW - slotCardW - arrowW - 8, slotsH);
        Rect matClearBtn = new Rect(matSlotCard.right() - 16, matSlotCard.y() + 3, 13, 13);

        int footerH = 22;
        int footerY = rightPanel.bottom() - pad - footerH;
        int previewH = 52;
        int previewY = footerY - 4 - previewH;
        int enchantTop = baseSlotCard.bottom() + 4;
        int enchantH = Math.max(48, previewY - 4 - enchantTop);
        Rect enchantWell = new Rect(rInX, enchantTop, rInW, enchantH);
        Rect previewCard = new Rect(rInX, previewY, rInW, previewH);

        int smallW = 48;
        Rect selectAllBtn = new Rect(rInX, footerY, smallW, footerH);
        Rect clearSelBtn = new Rect(selectAllBtn.right() + 4, footerY, smallW, footerH);
        int ctaX = clearSelBtn.right() + 6;
        Rect forgeCtaBtn = new Rect(ctaX, footerY, Math.max(96, rInX + rInW - ctaX), footerH);

        // FORGING / RESULT layout
        int stageTop = rightHeader.bottom() + 4;
        int resFooterH = 22;
        int resFooterY = rightPanel.bottom() - pad - resFooterH;
        int resCardH = 44;
        int resCardY = resFooterY - 4 - resCardH;
        int tugBoxH = 40;
        int tugBoxY = resCardY - 4 - tugBoxH;
        int stageH = Math.max(60, tugBoxY - 4 - stageTop);

        Rect stageBox = new Rect(rInX, stageTop, rInW, stageH);
        Rect tugBarBox = new Rect(rInX, tugBoxY, rInW, tugBoxH);
        Rect tugTrackRect = new Rect(tugBarBox.x() + 8, tugBarBox.y() + 14, tugBarBox.width() - 16, 18);
        Rect resultCard = new Rect(rInX, resCardY, rInW, resCardH);
        int halfResBtnW = (rInW - 6) / 2;
        Rect continueBtn = new Rect(rInX, resFooterY, halfResBtnW, resFooterH);
        Rect closeBtn = new Rect(continueBtn.right() + 6, resFooterY, rInW - halfResBtnW - 6, resFooterH);

        return new Layout(
                outer,
                leftPanel,
                rightPanel,
                leftHeader,
                modeBaseBtn,
                modeMatBtn,
                invWell,
                prevPageBtn,
                pageLabelRect,
                nextPageBtn,
                leftFooter,
                rightHeader,
                classicBtn,
                baseSlotCard,
                baseClearBtn,
                arrowBox,
                matSlotCard,
                matClearBtn,
                enchantWell,
                previewCard,
                selectAllBtn,
                clearSelBtn,
                forgeCtaBtn,
                stageBox,
                tugBarBox,
                tugTrackRect,
                resultCard,
                continueBtn,
                closeBtn);
    }

    public static String formatCoins(long minor, int scale) {
        long safe = Math.max(0L, minor);
        int s = Math.max(0, Math.min(4, scale));
        if (s == 0) {
            return COMMA_INT.get().format(safe) + "C";
        }
        long divisor = 1L;
        for (int i = 0; i < s; i++) {
            divisor *= 10L;
        }
        long whole = safe / divisor;
        long frac = safe % divisor;
        if (frac == 0L) {
            return COMMA_INT.get().format(whole) + "C";
        }
        return COMMA_INT.get().format(whole) + "." + String.format(Locale.US, "%0" + s + "d", frac).replaceAll("0+$", "") + "C";
    }

    public static String formatCompactCoins(long minor, int scale) {
        double major = minorToMajor(minor, scale);
        if (major >= 1_000_000.0) {
            return String.format(Locale.US, "%.1fM", major / 1_000_000.0);
        }
        if (major >= 10_000.0) {
            return String.format(Locale.US, "%.1fk", major / 1_000.0);
        }
        return COMMA_INT.get().format(Math.round(major));
    }

    public static double minorToMajor(long minor, int scale) {
        double divisor = Math.pow(10.0, Math.max(0, Math.min(4, scale)));
        return Math.max(0L, minor) / divisor;
    }
}

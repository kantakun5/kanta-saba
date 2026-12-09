package dev.fugu.companion.client.treasury;

import dev.fugu.companion.client.signshop.SignShopLayoutMath;
import java.util.Locale;

/**
 * Pure-Java Plan C {@code 442x256} 2-container layout geometry for {@code TreasuryTaxScreen}:
 * left stone pane for personal daily Jobs progressive tax + bracket meter, right stone pane with
 * top-attached Creative tabs for Server Treasury Overview, Redemption History, and OP-only
 * Zero-Inflation Redemption Controls.
 */
public final class TreasuryLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int PANEL_GAP = 4;
    public static final int INNER_PAD = 6;
    public static final int LEFT_WIDTH_DEFAULT = 152;

    private TreasuryLayoutMath() {}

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
            Rect personalIncomeCard,
            Rect bracketTableWell,
            Rect leftFooter,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect treasuryHeroCard,
            Rect boostBannerCard,
            Rect taxSummaryWell,
            Rect historyWell,
            Rect adminActionCard,
            Rect adminInputRow1,
            Rect adminInputRow2,
            Rect adminAutoBar,
            Rect rightFooter,
            Rect refreshBtn,
            Rect classicBtn) {

        public Rect tabRect(int index, boolean includeAdmin) {
            int count = includeAdmin ? 3 : 2;
            int safeIdx = Math.max(0, Math.min(count - 1, index));
            int gap = 2;
            int tabW = (tabBar.width() - gap * (count - 1)) / count;
            int tx = tabBar.x() + safeIdx * (tabW + gap);
            int w = safeIdx == count - 1 ? (tabBar.right() - tx) : tabW;
            return new Rect(tx, tabBar.y(), Math.max(48, w), tabBar.height());
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(280, screenW);
        int sh = Math.max(200, screenH);
        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : 15;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(260, sw - outerPadX * 2));
        int availPanelH = Math.max(180, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int leftW = Math.min(LEFT_WIDTH_DEFAULT, Math.max(120, (panelW - PANEL_GAP) * 35 / 100));
        int rightW = panelW - PANEL_GAP - leftW;

        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(leftPane.right() + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar = new Rect(rightPane.x() + 4, rightPane.y() - tabH, rightPane.width() - 8, tabH);

        // Left pane: Personal Jobs progressive tax
        int lx = leftPane.x() + INNER_PAD;
        int lw = leftPane.width() - INNER_PAD * 2;
        Rect leftHeader = new Rect(lx, leftPane.y() + INNER_PAD, lw, 18);
        int lFooterH = 16;
        Rect leftFooter = new Rect(lx, leftPane.bottom() - INNER_PAD - lFooterH, lw, lFooterH);

        int incomeTop = leftHeader.bottom() + 4;
        int incomeH = Math.min(92, Math.max(66, (leftFooter.y() - 4 - incomeTop) * 48 / 100));
        Rect personalIncomeCard = new Rect(lx, incomeTop, lw, incomeH);

        int tableTop = personalIncomeCard.bottom() + 4;
        int tableH = Math.max(46, leftFooter.y() - 4 - tableTop);
        Rect bracketTableWell = new Rect(lx, tableTop, lw, tableH);

        // Right pane: Treasury overview / history / OP admin
        int rx = rightPane.x() + INNER_PAD;
        int rw = rightPane.width() - INNER_PAD * 2;
        Rect rightHeader = new Rect(rx, rightPane.y() + INNER_PAD, rw, 18);

        int rFooterH = 16;
        Rect rightFooter = new Rect(rx, rightPane.bottom() - INNER_PAD - rFooterH, rw, rFooterH);
        int refreshW = 46;
        int classicW = 66;
        Rect refreshBtn = new Rect(rx, rightFooter.y(), refreshW, rFooterH);
        Rect classicBtn = new Rect(rightFooter.right() - classicW, rightFooter.y(), classicW, rFooterH);

        int contentTop = rightHeader.bottom() + 4;
        int contentH = Math.max(120, rightFooter.y() - 4 - contentTop);

        // Overview tab geometry
        int heroH = Math.min(68, Math.max(54, contentH * 36 / 100));
        Rect treasuryHeroCard = new Rect(rx, contentTop, rw, heroH);
        int boostH = Math.min(54, Math.max(42, contentH * 28 / 100));
        Rect boostBannerCard = new Rect(rx, treasuryHeroCard.bottom() + 4, rw, boostH);
        int taxSumTop = boostBannerCard.bottom() + 4;
        int taxSumH = Math.max(36, (contentTop + contentH) - taxSumTop);
        Rect taxSummaryWell = new Rect(rx, taxSumTop, rw, taxSumH);

        // History tab geometry
        Rect historyWell = new Rect(rx, contentTop, rw, contentH);

        // OP Admin tab geometry (zero-inflation 1-C redemption controls)
        int adminGap = contentH >= 160 ? 4 : 2;
        int modeCardH = Math.min(44, Math.max(34, contentH * 23 / 100));
        int inputRowH = Math.min(38, Math.max(28, contentH * 20 / 100));
        Rect adminActionCard = new Rect(rx, contentTop, rw, modeCardH);
        Rect adminInputRow1 = new Rect(rx, adminActionCard.bottom() + adminGap, rw, inputRowH);
        Rect adminInputRow2 = new Rect(rx, adminInputRow1.bottom() + adminGap, rw, inputRowH);
        int autoTop = adminInputRow2.bottom() + adminGap;
        int autoH = Math.max(24, (contentTop + contentH) - autoTop);
        Rect adminAutoBar = new Rect(rx, autoTop, rw, autoH);

        return new Layout(
                panel,
                leftPane,
                leftHeader,
                personalIncomeCard,
                bracketTableWell,
                leftFooter,
                rightPane,
                tabBar,
                rightHeader,
                treasuryHeroCard,
                boostBannerCard,
                taxSummaryWell,
                historyWell,
                adminActionCard,
                adminInputRow1,
                adminInputRow2,
                adminAutoBar,
                rightFooter,
                refreshBtn,
                classicBtn);
    }

    public static String formatCoins(long minor, int scale) {
        return SignShopLayoutMath.formatCoins(minor, scale);
    }

    public static String formatPercentBps(int bps) {
        int safe = Math.max(0, bps);
        if (safe % 100 == 0) {
            return (safe / 100) + "%";
        }
        return String.format(Locale.ROOT, "%.1f%%", safe / 100.0);
    }

    public static String formatResetCountdown(long seconds) {
        long s = Math.max(0L, seconds);
        long hours = s / 3600L;
        long mins = (s % 3600L) / 60L;
        return hours + "時間" + mins + "分";
    }

    public static float personalBracketProgress(TreasurySnapshot snap) {
        if (snap == null || snap.brackets().isEmpty()) {
            return 0.0f;
        }
        long gross = snap.dailyGrossMinor();
        int idx = snap.activeBracketIdx();
        if (idx < 0 || idx >= snap.brackets().size()) {
            return 0.0f;
        }
        TreasurySnapshot.TaxBracket cur = snap.brackets().get(idx);
        if (cur.isTopUnlimited()) {
            return 1.0f;
        }
        long low = idx == 0 ? 0L : snap.brackets().get(idx - 1).upToMinorInclusive();
        long span = Math.max(1L, cur.upToMinorInclusive() - low);
        return (float) Math.max(0.0, Math.min(1.0, (double) Math.max(0L, gross - low) / (double) span));
    }
}

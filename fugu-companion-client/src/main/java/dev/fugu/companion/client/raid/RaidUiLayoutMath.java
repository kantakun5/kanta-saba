package dev.fugu.companion.client.raid;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure Java deterministic layout geometry for the Minecraft-native 2-container
 * {@code FuguRaidScreen} ({@code 442x256} floating Plan C layout: slim {@code 134x256}
 * left dock + {@code 4px} gap + {@code 304x256} right stone tray with 4 or 5 top-attached Creative tabs).
 */
public final class RaidUiLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int LEFT_DOCK_WIDTH_DEFAULT = 134;
    public static final int RIGHT_TRAY_WIDTH_DEFAULT = 304;
    public static final int PANEL_GAP = 4;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 3;
    public static final int CODEX_COLS = 9;
    public static final int CODEX_ROWS = 4;
    public static final int CODEX_SLOT_SIZE = 18;

    private RaidUiLayoutMath() {}

    /** Axis-aligned integer rectangle with containment and intersection invariants. */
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

    /** Left dock regions plus top-left back-to-menu button. */
    public record LeftDockLayout(
            Rect container,
            Rect backToMenuBtn,
            Rect headerBar,
            Rect balancePill,
            Rect rankCard,
            Rect runStatusCard,
            Rect runQuickActionBtn,
            Rect exchangeCard,
            Rect exchangeBtn,
            Rect classicBtn,
            Rect refreshBtn) {}

    /** Tab 0 (出撃) deterministic regions. */
    public record SortieTabLayout(List<Rect> tierCards, Rect detailWell, Rect startBtn) {}

    /** Tab 1 (パーティ) deterministic regions. */
    public record PartyTabLayout(
            Rect partyHeaderBar,
            Rect createLeaveBtn,
            Rect readyBtn,
            Rect memberListWell,
            Rect invitesWell,
            Rect candidatesWell,
            Rect candPrevBtn,
            Rect candNextBtn) {
        public List<Rect> memberRows() {
            return memberRows(4);
        }

        public List<Rect> memberRows(int visibleRows) {
            return verticalRows(memberListWell, visibleRows, 3, 2);
        }

        public List<Rect> inviteRows(int visibleRows) {
            return verticalRows(invitesWell, visibleRows, 3, 2);
        }

        public List<Rect> candidateRows(int visibleRows) {
            return verticalRows(candidatesWell, visibleRows, 3, 2);
        }
    }

    /** Tab 2 (戦績・Top5) deterministic regions. */
    public record StatsTabLayout(
            Rect personalWell, List<Rect> rankingTabBtns, Rect rankingListWell) {
        public List<Rect> rankingRows() {
            return rankingRows(5);
        }

        public List<Rect> rankingRows(int visibleRows) {
            return verticalRows(rankingListWell, visibleRows, 3, 2);
        }
    }

    /** Tab 3 (図鑑) deterministic regions for B-198 31-item grid. */
    public record CodexTabLayout(List<Rect> filterBtns, Rect slotGridWell, Rect detailWell) {
        public List<Rect> slotRects(int count) {
            int safeCount = clamp(count, 0, CODEX_COLS * CODEX_ROWS);
            if (safeCount == 0 || slotGridWell.isEmpty()) {
                return List.of();
            }
            int padX = slotGridWell.width() >= 220 ? 4 : 2;
            int padY = slotGridWell.height() >= 84 ? 3 : 2;
            int innerW = Math.max(CODEX_COLS * 4, slotGridWell.width() - padX * 2);
            int innerH = Math.max(CODEX_ROWS * 4, slotGridWell.height() - padY * 2);
            int maxCellW = (innerW - (CODEX_COLS - 1)) / CODEX_COLS;
            int maxCellH = (innerH - (CODEX_ROWS - 1)) / CODEX_ROWS;
            int cellSize = clamp(Math.min(CODEX_SLOT_SIZE, Math.min(maxCellW, maxCellH)), 4, CODEX_SLOT_SIZE);
            int gapX = clamp((innerW - cellSize * CODEX_COLS) / (CODEX_COLS - 1), 1, 8);
            int gapY = clamp((innerH - cellSize * CODEX_ROWS) / (CODEX_ROWS - 1), 1, 4);
            int gridW = cellSize * CODEX_COLS + gapX * (CODEX_COLS - 1);
            int gridH = cellSize * CODEX_ROWS + gapY * (CODEX_ROWS - 1);
            int startX = slotGridWell.x() + Math.max(padX, (slotGridWell.width() - gridW) / 2);
            int startY = slotGridWell.y() + Math.max(padY, (slotGridWell.height() - gridH) / 2);

            List<Rect> rects = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                int col = i % CODEX_COLS;
                int row = i / CODEX_COLS;
                int rx = startX + col * (cellSize + gapX);
                int ry = startY + row * (cellSize + gapY);
                rects.add(new Rect(rx, ry, cellSize, cellSize));
            }
            return List.copyOf(rects);
        }
    }

    /** Tab 4 (OP管理) deterministic regions. */
    public record AdminTabLayout(
            Rect statusWell,
            Rect argInputBox,
            Rect endRunBtn,
            Rect rebuildBtn,
            Rect resetCdBtn,
            Rect giveSamplesBtn,
            Rect refreshAdminBtn) {}

    /** Full screen layout containing left dock, right tray, top tabs, notice strip, and all 5 tab layouts. */
    public record Layout(
            Rect screen,
            Rect panel,
            Rect leftDock,
            int gap,
            LeftDockLayout left,
            Rect rightContainer,
            Rect tabBar,
            List<Rect> tabs,
            Rect rightBody,
            Rect noticeBar,
            SortieTabLayout sortie,
            PartyTabLayout party,
            StatsTabLayout stats,
            CodexTabLayout codex,
            AdminTabLayout admin) {

        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(tabs.size() - 1, index));
            return tabs.get(safeIdx);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        return compute(screenW, screenH, 4);
    }

    public static Layout compute(int screenW, int screenH, boolean isAdmin) {
        return compute(screenW, screenH, isAdmin ? 5 : 4);
    }

    /** Computes the full deterministic layout for the given GUI-scaled screen dimensions and tab count. */
    public static Layout compute(int screenW, int screenH, int tabCount) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(180, screenH);
        int safeTabs = clamp(tabCount, 4, 5);
        Rect screen = new Rect(0, 0, sw, sh);

        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : 15;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(220, sw - outerPadX * 2));
        int availPanelH = Math.max(140, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = Math.max(outerPadX, (sw - panelW) / 2);
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int leftW =
                panelW == MAX_PANEL_WIDTH
                        ? LEFT_DOCK_WIDTH_DEFAULT
                        : clamp(panelW * LEFT_DOCK_WIDTH_DEFAULT / MAX_PANEL_WIDTH, 92, LEFT_DOCK_WIDTH_DEFAULT);
        int rightW = Math.max(120, panelW - leftW - PANEL_GAP);
        if (leftW + PANEL_GAP + rightW > panelW) {
            leftW = Math.max(72, panelW - PANEL_GAP - rightW);
        }

        Rect leftDock = new Rect(panelX, panelY, leftW, panelH);
        Rect rightContainer = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);

        int tabBarPad = 4;
        Rect tabBar =
                new Rect(
                        rightContainer.x() + tabBarPad,
                        rightContainer.y() - tabH,
                        Math.max(96, rightContainer.width() - tabBarPad * 2),
                        tabH);
        List<Rect> tabs = splitHorizontal(tabBar, safeTabs, 2);

        int pad = panelH >= 230 ? INNER_PAD : 4;
        int rightInnerX = rightContainer.x() + pad;
        int rightInnerY = rightContainer.y() + pad;
        int rightInnerW = Math.max(40, rightContainer.width() - pad * 2);
        int rightInnerH = Math.max(40, rightContainer.height() - pad * 2);
        int trayGap = rightInnerH >= 220 ? SECTION_GAP : 2;
        int noticeH = rightInnerH >= 220 ? 16 : 14;
        Rect noticeBar =
                new Rect(
                        rightInnerX,
                        rightContainer.bottom() - pad - noticeH,
                        rightInnerW,
                        noticeH);
        Rect rightBody =
                new Rect(
                        rightInnerX,
                        rightInnerY,
                        rightInnerW,
                        Math.max(40, noticeBar.y() - trayGap - rightInnerY));

        LeftDockLayout left = computeLeftDock(leftDock, pad, outerPadY, tabH);
        SortieTabLayout sortie = computeSortieTab(rightBody);
        PartyTabLayout party = computePartyTab(rightBody);
        StatsTabLayout stats = computeStatsTab(rightBody);
        CodexTabLayout codex = computeCodexTab(rightBody);
        AdminTabLayout admin = computeAdminTab(rightBody);

        return new Layout(
                screen,
                panel,
                leftDock,
                PANEL_GAP,
                left,
                rightContainer,
                tabBar,
                tabs,
                rightBody,
                noticeBar,
                sortie,
                party,
                stats,
                codex,
                admin);
    }

    private static LeftDockLayout computeLeftDock(
            Rect dock, int pad, int outerPadY, int tabH) {
        int backW = clamp(dock.width() - 8, 56, 74);
        int backH = Math.max(13, tabH - 2);
        int backY = Math.max(outerPadY, dock.y() - backH - 1);
        if (backY + backH > dock.y()) {
            backY = Math.max(0, dock.y() - backH - 1);
            backH = Math.max(1, Math.min(backH, dock.y() - backY));
        }
        Rect backToMenuBtn = new Rect(dock.x() + 4, backY, backW, backH);

        int lx = dock.x() + pad;
        int lyTop = dock.y() + pad;
        int lw = Math.max(32, dock.width() - pad * 2);
        int innerH = Math.max(80, dock.height() - pad * 2);
        int gap = innerH >= 220 ? 3 : 2;
        int totalGaps = gap * 5;
        int usableH = Math.max(60, innerH - totalGaps);

        int headerH = innerH >= 220 ? 16 : (innerH >= 160 ? 14 : 12);
        int pillH = innerH >= 220 ? 15 : (innerH >= 160 ? 13 : 12);
        int rankH = innerH >= 220 ? 34 : (innerH >= 160 ? 28 : 22);
        int footerH = innerH >= 220 ? 18 : (innerH >= 160 ? 15 : 14);
        int remH = Math.max(40, usableH - headerH - pillH - rankH - footerH);
        int runCardH = (remH + 1) / 2;
        int exchCardH = Math.max(20, remH - runCardH);

        int cy = lyTop;
        Rect headerBar = new Rect(lx, cy, lw, headerH);
        cy += headerH + gap;

        Rect balancePill = new Rect(lx, cy, lw, pillH);
        cy += pillH + gap;

        Rect rankCard = new Rect(lx, cy, lw, rankH);
        cy += rankH + gap;

        Rect runStatusCard = new Rect(lx, cy, lw, runCardH);
        cy += runCardH + gap;

        Rect exchangeCard = new Rect(lx, cy, lw, exchCardH);
        cy += exchCardH + gap;

        int actualFooterH = Math.max(12, dock.bottom() - pad - cy);
        Rect footerRow = new Rect(lx, cy, lw, actualFooterH);
        int classicW = Math.max(20, (lw - 2) * 58 / 100);
        Rect classicBtn = new Rect(footerRow.x(), footerRow.y(), classicW, actualFooterH);
        int refX = classicBtn.right() + 2;
        Rect refreshBtn = new Rect(refX, footerRow.y(), Math.max(12, footerRow.right() - refX), actualFooterH);

        int cardPad = 3;
        int innerBtnH = clamp(runCardH >= 60 ? 16 : (runCardH >= 44 ? 14 : 12), 10, Math.max(10, runCardH - cardPad * 2));
        Rect runQuickActionBtn =
                new Rect(
                        runStatusCard.x() + cardPad,
                        runStatusCard.bottom() - cardPad - innerBtnH,
                        Math.max(16, runStatusCard.width() - cardPad * 2),
                        innerBtnH);

        int exchBtnH = clamp(exchCardH >= 60 ? 16 : (exchCardH >= 44 ? 14 : 12), 10, Math.max(10, exchCardH - cardPad * 2));
        Rect exchangeBtn =
                new Rect(
                        exchangeCard.x() + cardPad,
                        exchangeCard.bottom() - cardPad - exchBtnH,
                        Math.max(16, exchangeCard.width() - cardPad * 2),
                        exchBtnH);

        return new LeftDockLayout(
                dock,
                backToMenuBtn,
                headerBar,
                balancePill,
                rankCard,
                runStatusCard,
                runQuickActionBtn,
                exchangeCard,
                exchangeBtn,
                classicBtn,
                refreshBtn);
    }

    private static SortieTabLayout computeSortieTab(Rect body) {
        int x = body.x();
        int w = body.width();
        int h = body.height();
        int gap = h >= 200 ? 4 : 2;
        int startH = h >= 200 ? 20 : 16;
        int detailH = h >= 200 ? 52 : (h >= 150 ? 42 : 30);
        int gridH = Math.max(40, h - startH - detailH - gap * 2);

        int rowH = Math.max(16, (gridH - gap) / 2);
        int row2Y = body.y() + rowH + gap;
        int row2H = Math.max(16, gridH - rowH - gap);
        List<Rect> tierCards = new ArrayList<>(4);
        tierCards.addAll(splitHorizontal(new Rect(x, body.y(), w, rowH), 2, gap));
        tierCards.addAll(splitHorizontal(new Rect(x, row2Y, w, row2H), 2, gap));

        int detailY = body.y() + gridH + gap;
        Rect detailWell = new Rect(x, detailY, w, detailH);
        int startY = detailWell.bottom() + gap;
        Rect startBtn = new Rect(x, startY, w, Math.max(12, body.bottom() - startY));

        return new SortieTabLayout(List.copyOf(tierCards), detailWell, startBtn);
    }

    private static PartyTabLayout computePartyTab(Rect body) {
        int x = body.x();
        int w = body.width();
        int h = body.height();
        int gap = h >= 200 ? SECTION_GAP : 2;
        int ctrlH = h >= 200 ? 18 : 15;

        int cy = body.y();
        int readyW = clamp(w * 24 / 100, 48, 76);
        int createW = clamp(w * 26 / 100, 52, 82);
        int hdrW = Math.max(40, w - readyW - createW - gap * 2);
        Rect partyHeaderBar = new Rect(x, cy, hdrW, ctrlH);
        Rect createLeaveBtn = new Rect(partyHeaderBar.right() + gap, cy, createW, ctrlH);
        int readyX = createLeaveBtn.right() + gap;
        Rect readyBtn = new Rect(readyX, cy, Math.max(24, body.right() - readyX), ctrlH);
        cy += ctrlH + gap;

        int remH = Math.max(60, body.bottom() - cy - gap);
        int memberH = clamp(remH * 38 / 100, 32, 80);
        Rect memberListWell = new Rect(x, cy, w, memberH);
        cy += memberH + gap;

        int bottomH = Math.max(28, body.bottom() - cy);
        int leftColW = Math.max(40, (w - gap) / 2);
        int rightColX = x + leftColW + gap;
        int rightColW = Math.max(40, body.right() - rightColX);

        Rect invitesWell = new Rect(x, cy, leftColW, bottomH);
        int pageBtnH = h >= 200 ? 16 : 14;
        int candH = Math.max(16, bottomH - pageBtnH - gap);
        Rect candidatesWell = new Rect(rightColX, cy, rightColW, candH);
        int pageY = candidatesWell.bottom() + gap;
        List<Rect> pageBtns =
                splitHorizontal(
                        new Rect(rightColX, pageY, rightColW, Math.max(10, body.bottom() - pageY)),
                        2,
                        2);

        return new PartyTabLayout(
                partyHeaderBar,
                createLeaveBtn,
                readyBtn,
                memberListWell,
                invitesWell,
                candidatesWell,
                pageBtns.get(0),
                pageBtns.get(1));
    }

    private static StatsTabLayout computeStatsTab(Rect body) {
        int x = body.x();
        int w = body.width();
        int h = body.height();
        int gap = h >= 200 ? SECTION_GAP : 2;
        int tabH = h >= 200 ? 16 : 14;
        int personalH = clamp(h * 38 / 100, 44, 86);

        int cy = body.y();
        Rect personalWell = new Rect(x, cy, w, personalH);
        cy += personalH + gap;

        Rect tabRow = new Rect(x, cy, w, tabH);
        List<Rect> rankingTabBtns = splitHorizontal(tabRow, 3, 2);
        cy += tabH + gap;

        Rect rankingListWell = new Rect(x, cy, w, Math.max(24, body.bottom() - cy));
        return new StatsTabLayout(personalWell, rankingTabBtns, rankingListWell);
    }

    private static CodexTabLayout computeCodexTab(Rect body) {
        int x = body.x();
        int w = body.width();
        int h = body.height();
        int gap = h >= 200 ? 4 : 2;
        int filterH = h >= 200 ? 16 : 14;

        int cy = body.y();
        List<Rect> filterBtns = splitHorizontal(new Rect(x, cy, w, filterH), 3, 2);
        cy += filterH + gap;

        int remH = Math.max(40, body.bottom() - cy - gap);
        int gridH = h >= 200 ? Math.min(102, Math.max(86, remH * 50 / 100)) : Math.max(48, Math.min(86, remH * 52 / 100));
        if (remH - gridH < 36) {
            gridH = Math.max(32, remH - 36);
        }
        Rect slotGridWell = new Rect(x, cy, w, gridH);
        cy += gridH + gap;

        Rect detailWell = new Rect(x, cy, w, Math.max(20, body.bottom() - cy));
        return new CodexTabLayout(filterBtns, slotGridWell, detailWell);
    }

    private static AdminTabLayout computeAdminTab(Rect body) {
        int x = body.x();
        int w = body.width();
        int h = body.height();
        int gap = h >= 200 ? SECTION_GAP : 2;
        int inputH = h >= 200 ? 18 : 15;
        int btnH = h >= 200 ? 18 : 15;

        int controlsH = inputH + btnH * 2 + gap * 2;
        int statusH = Math.max(32, h - controlsH - gap);
        Rect statusWell = new Rect(x, body.y(), w, statusH);

        int cy = statusWell.bottom() + gap;
        Rect argInputBox = new Rect(x, cy, w, inputH);
        cy += inputH + gap;

        List<Rect> row1 = splitHorizontal(new Rect(x, cy, w, btnH), 3, 2);
        cy += btnH + gap;

        int row2H = Math.max(12, body.bottom() - cy);
        List<Rect> row2 = splitHorizontal(new Rect(x, cy, w, row2H), 2, 2);

        return new AdminTabLayout(
                statusWell,
                argInputBox,
                row1.get(0),
                row1.get(1),
                row1.get(2),
                row2.get(0),
                row2.get(1));
    }

    private static List<Rect> splitHorizontal(Rect area, int count, int gap) {
        int safeCount = Math.max(1, count);
        int totalGap = gap * Math.max(0, safeCount - 1);
        int cellW = Math.max(1, (area.width() - totalGap) / safeCount);
        int remainder = Math.max(0, area.width() - (cellW * safeCount + totalGap));
        List<Rect> out = new ArrayList<>(safeCount);
        int cx = area.x();
        for (int i = 0; i < safeCount; i++) {
            int extra = i < remainder ? 1 : 0;
            int w = (i == safeCount - 1) ? Math.max(1, area.right() - cx) : cellW + extra;
            out.add(new Rect(cx, area.y(), w, area.height()));
            cx += w + gap;
        }
        return List.copyOf(out);
    }

    private static List<Rect> verticalRows(Rect well, int visibleRows, int pad, int gap) {
        int count = Math.max(0, visibleRows);
        if (count == 0 || well.isEmpty()) {
            return List.of();
        }
        int ix = well.x() + pad;
        int iy = well.y() + pad;
        int iw = Math.max(8, well.width() - pad * 2);
        int ih = Math.max(8, well.height() - pad * 2);
        int totalGap = gap * Math.max(0, count - 1);
        int rowH = Math.max(6, (ih - totalGap) / count);
        List<Rect> rows = new ArrayList<>(count);
        int cy = iy;
        for (int i = 0; i < count; i++) {
            if (cy + rowH > well.bottom() - pad) {
                break;
            }
            rows.add(new Rect(ix, cy, iw, rowH));
            cy += rowH + gap;
        }
        return List.copyOf(rows);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}

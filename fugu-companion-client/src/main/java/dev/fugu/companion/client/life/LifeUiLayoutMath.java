package dev.fugu.companion.client.life;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure Java deterministic layout geometry for the {@code FuguLifeScreen} hub
 * ({@code 442x256} stone 2-pane layout: {@code 134x256} left dock + {@code 4px} gap +
 * {@code 304x256} right tray with 5 top-attached tabs and a top-left back-to-menu button).
 * Mirrors the record style of {@code FishingLayoutMath} / {@code JukeboxLayoutMath} /
 * {@code RaidUiLayoutMath}.
 */
public final class LifeUiLayoutMath {
    public static final int BASE_WIDTH = 442;
    public static final int BASE_HEIGHT = 256;
    public static final int MAX_PANEL_WIDTH = BASE_WIDTH;
    public static final int MAX_PANEL_HEIGHT = BASE_HEIGHT;
    public static final int LEFT_DOCK_WIDTH = 134;
    public static final int LEFT_DOCK_WIDTH_DEFAULT = LEFT_DOCK_WIDTH;
    public static final int RIGHT_TRAY_WIDTH = 304;
    public static final int RIGHT_TRAY_WIDTH_DEFAULT = RIGHT_TRAY_WIDTH;
    public static final int PANEL_GAP = 4;
    /** Right-tray x offset relative to the panel origin at base size ({@code 134 + 4}). */
    public static final int TRAY_X = LEFT_DOCK_WIDTH + PANEL_GAP;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 3;

    public static final int TAB_COUNT = 5;
    public static final int JOB_COUNT = 7;
    public static final int QUEST_COUNT = 3;
    public static final int PASSIVE_COUNT = 3;
    public static final int SKILL_SLOT_COUNT = 2;
    public static final int ECONOMY_SUMMARY_ROWS = 3;
    public static final int MILESTONE_DEFAULT_ROWS = 6;
    public static final int WEEKLY_ROW_COUNT = 2;
    public static final int CODEX_SLOT_COUNT = 5;
    public static final int CODEX_CELL_COUNT = JOB_COUNT * CODEX_SLOT_COUNT;

    private LifeUiLayoutMath() {}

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

    /** Left dock regions (header, main-job summary, free-switch status, footer). */
    public record LeftDockLayout(
            Rect container,
            Rect backToMenuBtn,
            Rect headerRect,
            Rect mainSummaryWell,
            Rect switchWell,
            Rect footerRect) {

        /** The two main-job slot rows inside {@link #mainSummaryWell}. */
        public List<Rect> mainSlotRects() {
            return verticalRows(mainSummaryWell, SKILL_SLOT_COUNT, 3, 2);
        }

        public Rect mainSlotRect(int index) {
            List<Rect> rows = mainSlotRects();
            int safe = Math.max(0, Math.min(rows.size() - 1, index));
            return rows.get(safe);
        }
    }

    /** Tab 0 (生活職一覧): the 7 job cards. */
    public record RosterTabLayout(Rect listWell) {
        public List<Rect> jobRows() {
            return verticalRows(listWell, JOB_COUNT, 3, 2);
        }

        public List<Rect> jobRows(int count) {
            return verticalRows(listWell, Math.max(0, count), 3, 2);
        }

        public Rect jobRow(int index) {
            List<Rect> rows = jobRows();
            int safe = Math.max(0, Math.min(rows.size() - 1, index));
            return rows.get(safe);
        }

        /** Slim XP bar strip along the bottom inside a job row. */
        public Rect xpBarRect(Rect row) {
            if (row == null || row.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int barH = Math.max(1, Math.min(5, row.height() / 3));
            int w = Math.max(1, row.width() - 4);
            return new Rect(row.x() + 2, row.bottom() - 2 - barH, w, barH);
        }

        /** Crown/main badge square at the top-left inside a job row. */
        public Rect mainBadgeRect(Rect row) {
            if (row == null || row.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int size = Math.max(1, Math.min(10, Math.min(row.width() - 4, row.height() - 4)));
            return new Rect(row.x() + 2, row.y() + 2, size, size);
        }

        /** Right-side direct-command button inside a job row. */
        public Rect directButtonRect(Rect row) {
            if (row == null || row.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int btnW = Math.min(clamp(row.width() * 16 / 100, 36, 52), Math.max(1, row.width() - 4));
            int btnH = Math.max(1, row.height() - 4);
            return new Rect(row.right() - 2 - btnW, row.y() + 2, btnW, btnH);
        }
    }

    /** One weekly-trial row: job/progress area plus boss/XP/claim buttons on the right. */
    public record WeeklyRowLayout(Rect row, Rect bossBtn, Rect xpBtn, Rect claimBtn) {}

    /**
     * Tab 1 (スキル＆熟練): selected-job header, mastery well, weekly-trial well,
     * passive rows, and 2 active skill slots (B-283 §2.7).
     */
    public record SkillTabLayout(
            Rect headerWell, Rect masteryWell, Rect weeklyWell, Rect passiveWell, Rect activeWell) {
        public List<Rect> passiveRows() {
            // Even split (not verticalRows) so all 3 rows survive on small screens.
            return splitVerticalEven(insetRect(passiveWell, 2, 2), PASSIVE_COUNT, 2);
        }

        public List<Rect> skillSlotRects() {
            if (activeWell == null || activeWell.isEmpty()) {
                return List.of();
            }
            Rect inner =
                    new Rect(
                            activeWell.x() + 2,
                            activeWell.y() + 2,
                            Math.max(8, activeWell.width() - 4),
                            Math.max(8, activeWell.height() - 4));
            return splitHorizontal(inner, SKILL_SLOT_COUNT, 2);
        }

        public Rect skillSlotRect(int index) {
            List<Rect> slots = skillSlotRects();
            if (slots.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int safe = Math.max(0, Math.min(slots.size() - 1, index));
            return slots.get(safe);
        }

        /** Slim XP progress bar along the bottom inside {@link #masteryWell}. */
        public Rect masteryProgressBar() {
            if (masteryWell == null || masteryWell.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int barH = Math.min(clamp(masteryWell.height() / 6, 1, 6), masteryWell.height());
            int insetX = Math.min(6, Math.max(0, (masteryWell.width() - 1) / 2));
            int bottomInset =
                    Math.min(2, Math.max(0, (masteryWell.height() - barH) / 2));
            int barY = masteryWell.bottom() - bottomInset - barH;
            if (barY < masteryWell.y()) {
                barY = masteryWell.y();
            }
            if (barY + barH > masteryWell.bottom()) {
                barY = masteryWell.bottom() - barH;
            }
            return new Rect(
                    masteryWell.x() + insetX,
                    barY,
                    Math.max(1, masteryWell.width() - insetX * 2),
                    barH);
        }

        /**
         * Heading strip across the top of {@link #weeklyWell} (週次見出し用, about
         * 10px tall with 2px side insets; empty rect for an empty well).
         */
        public Rect weeklyHeadingRect() {
            if (weeklyWell == null || weeklyWell.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int insetX = Math.min(2, Math.max(0, (weeklyWell.width() - 1) / 2));
            int insetTop = Math.min(2, Math.max(0, (weeklyWell.height() - 1) / 2));
            int headingH = clamp(weeklyWell.height() / 5, 8, 11);
            headingH = Math.min(headingH, Math.max(1, weeklyWell.height() - insetTop - 2));
            if (insetTop + headingH > weeklyWell.height()) {
                headingH = Math.max(1, weeklyWell.height() - insetTop);
            }
            return new Rect(
                    weeklyWell.x() + insetX,
                    weeklyWell.y() + insetTop,
                    Math.max(1, weeklyWell.width() - insetX * 2),
                    headingH);
        }

        /**
         * Fixed 2 weekly-trial rows below {@link #weeklyHeadingRect()} inside
         * {@link #weeklyWell} (empty when the well is empty).
         */
        public List<WeeklyRowLayout> weeklyRowLayouts() {
            if (weeklyWell == null || weeklyWell.isEmpty()) {
                return List.of();
            }
            Rect heading = weeklyHeadingRect();
            int rowsTop = heading.bottom() + 1;
            int rowsBottom = weeklyWell.bottom() - 2;
            if (rowsBottom <= rowsTop) {
                return List.of();
            }
            int insetX = Math.min(2, Math.max(0, (weeklyWell.width() - 1) / 2));
            Rect rowsArea =
                    new Rect(
                            weeklyWell.x() + insetX,
                            rowsTop,
                            Math.max(1, weeklyWell.width() - insetX * 2),
                            rowsBottom - rowsTop);
            List<Rect> rows = splitVerticalEven(rowsArea, WEEKLY_ROW_COUNT, 2);
            List<WeeklyRowLayout> out = new ArrayList<>(rows.size());
            for (Rect row : rows) {
                int btnTotalW = Math.max(3, Math.min(row.width(), row.width() * 52 / 100));
                int padY = Math.min(2, Math.max(0, (row.height() - 1) / 2));
                Rect btnArea =
                        new Rect(
                                row.right() - btnTotalW,
                                row.y() + padY,
                                btnTotalW,
                                Math.max(1, row.height() - padY * 2));
                List<Rect> btns = splitHorizontalEven(btnArea, 3, 2);
                Rect bossBtn = btns.size() > 0 ? btns.get(0) : new Rect(0, 0, 0, 0);
                Rect xpBtn = btns.size() > 1 ? btns.get(1) : new Rect(0, 0, 0, 0);
                Rect claimBtn = btns.size() > 2 ? btns.get(2) : new Rect(0, 0, 0, 0);
                out.add(new WeeklyRowLayout(row, bossBtn, xpBtn, claimBtn));
            }
            return List.copyOf(out);
        }
    }

    /** Tab 2 (ギルド依頼): 3 quest rows plus reroll/reset footer. */
    public record QuestTabLayout(Rect listWell, Rect footerBar, Rect rerollBtn, Rect resetInfoRect) {
        public List<Rect> questRows() {
            return verticalRows(listWell, QUEST_COUNT, 3, 2);
        }

        public Rect questRow(int index) {
            List<Rect> rows = questRows();
            int safe = Math.max(0, Math.min(rows.size() - 1, index));
            return rows.get(safe);
        }
    }

    /** Tab 3 (収支・税・国庫): daily summary rows, tax gauge well, treasury button. */
    public record EconomyTabLayout(Rect summaryWell, Rect gaugeWell, Rect treasuryBtn) {
        public List<Rect> summaryRows() {
            return verticalRows(summaryWell, ECONOMY_SUMMARY_ROWS, 2, 2);
        }
    }

    /**
     * Tab 4 (実績＆マルチ特典): 達人図鑑 well on top, milestone list in the middle,
     * and a footer guide strip at the bottom (B-283 §2.7).
     */
    public record MilestoneTabLayout(Rect codexWell, Rect listWell, Rect footerBar) {
        /** Default visible milestone rows derived from {@link #listWell} height (4..6). */
        public int milestoneRowCount() {
            if (listWell == null || listWell.isEmpty()) {
                return 0;
            }
            int innerH = Math.max(0, listWell.height() - 6);
            return clamp((innerH + 2) / 20, 4, 6);
        }

        public List<Rect> milestoneRows() {
            return milestoneRows(milestoneRowCount());
        }

        public List<Rect> milestoneRows(int count) {
            return verticalRows(listWell, Math.max(0, count), 3, 2);
        }

        /**
         * The 35 codex cells (7 jobs × 5 slots, row-major) inside {@link #codexWell}.
         * The grid is inset for the header/column labels and the per-job short names.
         */
        public List<Rect> codexCells() {
            if (codexWell == null || codexWell.isEmpty()) {
                return List.of();
            }
            int leftInset = clamp(codexWell.width() * 14 / 100, 30, 44);
            leftInset = Math.min(leftInset, Math.max(0, codexWell.width() - 8));
            int topInset = clamp(codexWell.height() * 20 / 100, 18, 22);
            topInset = Math.min(topInset, Math.max(0, codexWell.height() - 12));
            int gridX = codexWell.x() + leftInset;
            int gridY = codexWell.y() + topInset;
            int gridW =
                    Math.min(
                            Math.max(1, codexWell.width() - leftInset - 2),
                            Math.max(1, codexWell.right() - gridX));
            int gridH =
                    Math.min(
                            Math.max(1, codexWell.height() - topInset - 2),
                            Math.max(1, codexWell.bottom() - gridY));
            Rect grid = new Rect(gridX, gridY, gridW, gridH);
            List<Rect> rows = splitVerticalEven(grid, JOB_COUNT, 1);
            List<Rect> cells = new ArrayList<>(CODEX_CELL_COUNT);
            for (Rect row : rows) {
                cells.addAll(splitHorizontalEven(row, CODEX_SLOT_COUNT, 2));
            }
            return List.copyOf(cells);
        }

        /** Codex cell rect for an index (clamped to {@code 0..34}); empty rect for an empty well. */
        public Rect codexCellRect(int cellIndex) {
            List<Rect> cells = codexCells();
            if (cells.isEmpty()) {
                return new Rect(0, 0, 0, 0);
            }
            int safe = Math.max(0, Math.min(cells.size() - 1, cellIndex));
            return cells.get(safe);
        }
    }

    /** Full screen layout containing left dock, right tray, 5 top tabs, and all 5 tab layouts. */
    public record Layout(
            Rect screen,
            Rect panel,
            Rect leftDock,
            int gap,
            Rect rightTray,
            Rect tabBar,
            List<Rect> tabs,
            Rect contentRect,
            Rect backToMenuButton,
            LeftDockLayout left,
            RosterTabLayout roster,
            SkillTabLayout skills,
            QuestTabLayout quests,
            EconomyTabLayout economy,
            MilestoneTabLayout milestones) {

        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(tabs.size() - 1, index));
            return tabs.get(safeIdx);
        }

        /** Tab index at the point, or {@code -1} when outside every tab. */
        public int tabAt(double mx, double my) {
            return LifeUiLayoutMath.tabAt(this, mx, my);
        }

        public boolean isBackButtonHit(double mx, double my) {
            return backToMenuButton != null && backToMenuButton.contains(mx, my);
        }

        /** Roster row index at the point, or {@code -1}. */
        public int rosterRowAt(double mx, double my) {
            return LifeUiLayoutMath.rosterRowAt(this, mx, my);
        }

        /** Quest row index (0 base) at the point, or {@code -1}. */
        public int questRowAt(double mx, double my) {
            return LifeUiLayoutMath.questRowAt(this, mx, my);
        }

        /** Milestone row index at the point (default row count), or {@code -1}. */
        public int milestoneRowAt(double mx, double my) {
            return LifeUiLayoutMath.milestoneRowAt(this, mx, my);
        }

        /** Codex cell index (0..34, row-major job × slot) at the point, or {@code -1}. */
        public int codexCellAt(double mx, double my) {
            return LifeUiLayoutMath.codexCellAt(this, mx, my);
        }
    }

    /** Computes the full deterministic layout for the given GUI-scaled screen dimensions. */
    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(180, screenH);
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
        Rect rightTray = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);

        int tabBarPad = 4;
        Rect tabBar =
                new Rect(
                        rightTray.x() + tabBarPad,
                        rightTray.y() - tabH,
                        Math.max(96, rightTray.width() - tabBarPad * 2),
                        tabH);
        List<Rect> tabs = splitHorizontal(tabBar, TAB_COUNT, 2);

        int pad = panelH >= 230 ? INNER_PAD : 4;
        Rect contentRect =
                new Rect(
                        rightTray.x() + pad,
                        rightTray.y() + pad,
                        Math.max(40, rightTray.width() - pad * 2),
                        Math.max(40, rightTray.height() - pad * 2));

        int backW = clamp(leftDock.width() - 8, 56, 74);
        int backH = Math.max(13, tabH - 2);
        int backY = Math.max(outerPadY, leftDock.y() - backH - 1);
        if (backY + backH > leftDock.y()) {
            backY = Math.max(0, leftDock.y() - backH - 1);
            backH = Math.max(1, Math.min(backH, leftDock.y() - backY));
        }
        Rect backToMenuButton = new Rect(leftDock.x() + 4, backY, backW, backH);

        LeftDockLayout left = computeLeftDock(leftDock, pad, backToMenuButton);
        RosterTabLayout roster = computeRosterTab(contentRect);
        SkillTabLayout skills = computeSkillTab(contentRect);
        QuestTabLayout quests = computeQuestTab(contentRect);
        EconomyTabLayout economy = computeEconomyTab(contentRect);
        MilestoneTabLayout milestones = computeMilestoneTab(contentRect);

        return new Layout(
                screen,
                panel,
                leftDock,
                PANEL_GAP,
                rightTray,
                tabBar,
                tabs,
                contentRect,
                backToMenuButton,
                left,
                roster,
                skills,
                quests,
                economy,
                milestones);
    }

    /** Tab index at the point, or {@code -1} when outside every tab. */
    public static int tabAt(Layout layout, double mx, double my) {
        if (layout == null) {
            return -1;
        }
        List<Rect> tabs = layout.tabs();
        for (int i = 0; i < tabs.size(); i++) {
            if (tabs.get(i).contains(mx, my)) {
                return i;
            }
        }
        return -1;
    }

    public static boolean isBackButtonHit(Layout layout, double mx, double my) {
        return layout != null && layout.isBackButtonHit(mx, my);
    }

    /** Roster (job card) row index at the point, or {@code -1}. */
    public static int rosterRowAt(Layout layout, double mx, double my) {
        if (layout == null || layout.roster() == null) {
            return -1;
        }
        return indexAt(layout.roster().jobRows(), mx, my);
    }

    /** Quest row index (0 base) at the point, or {@code -1}. */
    public static int questRowAt(Layout layout, double mx, double my) {
        if (layout == null || layout.quests() == null) {
            return -1;
        }
        return indexAt(layout.quests().questRows(), mx, my);
    }

    /** Milestone row index at the point (default row count), or {@code -1}. */
    public static int milestoneRowAt(Layout layout, double mx, double my) {
        if (layout == null || layout.milestones() == null) {
            return -1;
        }
        return indexAt(layout.milestones().milestoneRows(), mx, my);
    }

    /** Milestone row index at the point for an explicit row count, or {@code -1}. */
    public static int milestoneRowAt(Layout layout, double mx, double my, int count) {
        if (layout == null || layout.milestones() == null) {
            return -1;
        }
        return indexAt(layout.milestones().milestoneRows(count), mx, my);
    }

    /** Codex cell index (0..34, row-major job × slot) at the point, or {@code -1}. */
    public static int codexCellAt(Layout layout, double mx, double my) {
        if (layout == null || layout.milestones() == null) {
            return -1;
        }
        return indexAt(layout.milestones().codexCells(), mx, my);
    }

    /** Slot index ({@code cellIndex % 5}) for a codex cell index, or {@code -1} when negative. */
    public static int codexSlotIndex(int cellIndex) {
        return cellIndex < 0 ? -1 : cellIndex % CODEX_SLOT_COUNT;
    }

    /** Job index ({@code cellIndex / 5}) for a codex cell index, or {@code -1} when negative. */
    public static int codexJobIndex(int cellIndex) {
        return cellIndex < 0 ? -1 : cellIndex / CODEX_SLOT_COUNT;
    }

    /** Skill slot index (0/1) at the point, or {@code -1}. */
    public static int skillSlotAt(Layout layout, double mx, double my) {
        if (layout == null || layout.skills() == null) {
            return -1;
        }
        return indexAt(layout.skills().skillSlotRects(), mx, my);
    }

    private static int indexAt(List<Rect> rows, double mx, double my) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).contains(mx, my)) {
                return i;
            }
        }
        return -1;
    }

    private static LeftDockLayout computeLeftDock(Rect dock, int pad, Rect backToMenuBtn) {
        int lx = dock.x() + pad;
        int lyTop = dock.y() + pad;
        int lw = Math.max(32, dock.width() - pad * 2);
        int innerH = Math.max(80, dock.height() - pad * 2);
        int gap = innerH >= 220 ? SECTION_GAP : 2;

        int headerH = innerH >= 220 ? 16 : 13;
        int switchH = innerH >= 220 ? 15 : 13;
        int footerH = innerH >= 220 ? 16 : 14;
        int summaryH = Math.max(40, innerH - headerH - switchH - footerH - gap * 3);

        int cy = lyTop;
        Rect headerRect = new Rect(lx, cy, lw, headerH);
        cy += headerH + gap;
        Rect mainSummaryWell = new Rect(lx, cy, lw, summaryH);
        cy += summaryH + gap;
        Rect switchWell = new Rect(lx, cy, lw, switchH);
        cy += switchH + gap;
        int footerY = Math.max(cy, dock.bottom() - pad - footerH);
        Rect footerRect = new Rect(lx, footerY, lw, Math.max(12, dock.bottom() - pad - footerY));

        return new LeftDockLayout(dock, backToMenuBtn, headerRect, mainSummaryWell, switchWell, footerRect);
    }

    private static RosterTabLayout computeRosterTab(Rect content) {
        return new RosterTabLayout(content);
    }

    private static SkillTabLayout computeSkillTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 200 ? SECTION_GAP : 2;

        // Fixed wells scale with height and clamp to the B-283 §2.7 budget;
        // activeWell takes the remainder so every well stays inside content.
        int avail = Math.max(10, h - gap * 4);
        int headerH = clamp(h * 11 / 100, 18, 34);
        int masteryH = clamp(h * 20 / 100, 30, 55);
        int weeklyH = clamp(h * 25 / 100, 34, 66);
        int passiveH = clamp(h * 16 / 100, 24, 44);
        int activeMin = Math.min(36, Math.max(8, avail / 5));
        int budget = Math.max(20, avail - activeMin);
        int fixed = headerH + masteryH + weeklyH + passiveH;
        while (fixed > budget) {
            if (passiveH >= weeklyH && passiveH >= masteryH && passiveH >= headerH && passiveH > 8) {
                passiveH--;
            } else if (weeklyH >= masteryH && weeklyH >= headerH && weeklyH > 8) {
                weeklyH--;
            } else if (masteryH >= headerH && masteryH > 8) {
                masteryH--;
            } else if (headerH > 8) {
                headerH--;
            } else {
                break;
            }
            fixed--;
        }

        int cy = content.y();
        Rect headerWell = new Rect(x, cy, w, headerH);
        cy += headerH + gap;
        Rect masteryWell = new Rect(x, cy, w, masteryH);
        cy += masteryH + gap;
        Rect weeklyWell = new Rect(x, cy, w, weeklyH);
        cy += weeklyH + gap;
        Rect passiveWell = new Rect(x, cy, w, passiveH);
        cy += passiveH + gap;
        Rect activeWell = new Rect(x, cy, w, Math.max(8, content.bottom() - cy));

        return new SkillTabLayout(headerWell, masteryWell, weeklyWell, passiveWell, activeWell);
    }

    private static QuestTabLayout computeQuestTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 200 ? SECTION_GAP : 2;
        int footerH = h >= 200 ? 18 : 15;

        int footerY = content.bottom() - footerH;
        Rect footerBar = new Rect(x, footerY, w, footerH);
        Rect listWell = new Rect(x, content.y(), w, Math.max(24, footerY - gap - content.y()));

        int rerollW = clamp(w * 38 / 100, 64, 120);
        Rect rerollBtn = new Rect(footerBar.right() - rerollW, footerY, rerollW, footerH);
        Rect resetInfoRect =
                new Rect(x, footerY, Math.max(16, rerollBtn.x() - gap - x), footerH);

        return new QuestTabLayout(listWell, footerBar, rerollBtn, resetInfoRect);
    }

    private static EconomyTabLayout computeEconomyTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 200 ? SECTION_GAP : 2;
        int btnH = h >= 200 ? 18 : 15;
        int gaugeH = clamp(h * 22 / 100, 36, 56);
        int summaryH = Math.max(40, h - btnH - gaugeH - gap * 2);

        int cy = content.y();
        Rect summaryWell = new Rect(x, cy, w, summaryH);
        cy += summaryH + gap;
        Rect gaugeWell = new Rect(x, cy, w, gaugeH);
        cy += gaugeH + gap;
        Rect treasuryBtn = new Rect(x, cy, w, Math.max(12, content.bottom() - cy));

        return new EconomyTabLayout(summaryWell, gaugeWell, treasuryBtn);
    }

    private static MilestoneTabLayout computeMilestoneTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 200 ? SECTION_GAP : 2;
        int footerH = h >= 200 ? 16 : 14;

        int footerY = content.bottom() - footerH;
        Rect footerBar = new Rect(x, footerY, w, footerH);

        int avail = Math.max(24, h - footerH - gap * 2);
        int codexH = clamp(h * 42 / 100, 62, 112);
        if (codexH > avail - 24) {
            codexH = Math.max(28, avail - 24);
        }
        Rect codexWell = new Rect(x, content.y(), w, codexH);
        int listY = codexWell.bottom() + gap;
        Rect listWell = new Rect(x, listY, w, Math.max(12, footerY - gap - listY));

        return new MilestoneTabLayout(codexWell, listWell, footerBar);
    }

    /** Insets an area by the given pads, clamped so the result always stays inside. */
    private static Rect insetRect(Rect area, int padX, int padY) {
        if (area == null || area.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        int px = Math.min(padX, Math.max(0, (area.width() - 1) / 2));
        int py = Math.min(padY, Math.max(0, (area.height() - 1) / 2));
        return new Rect(
                area.x() + px,
                area.y() + py,
                Math.max(1, area.width() - px * 2),
                Math.max(1, area.height() - py * 2));
    }

    /**
     * Vertical split that always yields {@code count} disjoint rows inside the area
     * (the gap shrinks on very small areas instead of dropping rows).
     */
    private static List<Rect> splitVerticalEven(Rect area, int count, int gap) {
        if (area == null || area.isEmpty() || count <= 0) {
            return List.of();
        }
        int totalGap = Math.min(gap * Math.max(0, count - 1), Math.max(0, area.height() - count));
        int gapEff = count > 1 ? totalGap / (count - 1) : 0;
        int leftoverGap = totalGap - gapEff * Math.max(0, count - 1);
        int avail = Math.max(0, area.height() - totalGap);
        int base = count == 0 ? 0 : avail / count;
        int rem = count == 0 ? 0 : avail % count;
        List<Rect> out = new ArrayList<>(count);
        int cy = area.y();
        for (int i = 0; i < count; i++) {
            int rowH = base + (i < rem ? 1 : 0) + (i == count - 1 ? leftoverGap : 0);
            out.add(new Rect(area.x(), cy, area.width(), rowH));
            cy += rowH + gapEff;
        }
        return List.copyOf(out);
    }

    /** Horizontal counterpart of {@link #splitVerticalEven(Rect, int, int)}. */
    private static List<Rect> splitHorizontalEven(Rect area, int count, int gap) {
        if (area == null || area.isEmpty() || count <= 0) {
            return List.of();
        }
        int totalGap = Math.min(gap * Math.max(0, count - 1), Math.max(0, area.width() - count));
        int gapEff = count > 1 ? totalGap / (count - 1) : 0;
        int leftoverGap = totalGap - gapEff * Math.max(0, count - 1);
        int avail = Math.max(0, area.width() - totalGap);
        int base = count == 0 ? 0 : avail / count;
        int rem = count == 0 ? 0 : avail % count;
        List<Rect> out = new ArrayList<>(count);
        int cx = area.x();
        for (int i = 0; i < count; i++) {
            int cellW = base + (i < rem ? 1 : 0) + (i == count - 1 ? leftoverGap : 0);
            out.add(new Rect(cx, area.y(), cellW, area.height()));
            cx += cellW + gapEff;
        }
        return List.copyOf(out);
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
        if (count == 0 || well == null || well.isEmpty()) {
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

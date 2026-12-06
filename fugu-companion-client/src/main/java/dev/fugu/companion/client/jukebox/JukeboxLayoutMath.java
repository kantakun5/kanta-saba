package dev.fugu.companion.client.jukebox;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure Java deterministic layout geometry for the Minecraft-native 2-container
 * {@code JukeboxSettingsScreen} ({@code 442x256} floating Plan C layout: slim {@code 134x256}
 * left dock + {@code 4px} gap + {@code 304x256} right stone tray with 5 top-attached Creative tabs).
 */
public final class JukeboxLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int LEFT_DOCK_WIDTH_DEFAULT = 134;
    public static final int RIGHT_TRAY_WIDTH_DEFAULT = 304;
    public static final int PANEL_GAP = 4;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int INNER_PAD = 6;
    public static final int SECTION_GAP = 3;
    public static final int COVER_STAGE_MAX_SIZE = 72;
    public static final int VIZ_BAR_COUNT = 16;
    public static final int EQ_PRESET_COUNT = 8;
    public static final int EQ_PRESET_COLS = 4;
    public static final int EQ_PRESET_ROWS = 2;
    public static final int EQ_BAND_COUNT = 10;

    private JukeboxLayoutMath() {}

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

    /** Left dock regions (header, square cover stage, parchment card, 16-bar viz well, transport). */
    public record LeftDockLayout(
            Rect container,
            Rect headerRect,
            Rect coverStageRect,
            Rect infoCardRect,
            Rect vizWellRect,
            Rect transportRect,
            List<Rect> transportButtons,
            Rect syncStopButton) {

        /** Computes {@code count} non-overlapping vertical visualizer bar rectangles inside {@link #vizWellRect}. */
        public List<Rect> vizBarRects(int count) {
            int safeCount = Math.max(1, count);
            int pad = 2;
            int innerX = vizWellRect.x() + pad;
            int innerY = vizWellRect.y() + pad;
            int innerW = Math.max(safeCount, vizWellRect.width() - pad * 2);
            int innerH = Math.max(4, vizWellRect.height() - pad * 2);
            int gap = innerW >= safeCount * 3 ? 1 : 0;
            int barW = Math.max(1, (innerW - gap * (safeCount - 1)) / safeCount);
            int totalW = barW * safeCount + gap * (safeCount - 1);
            int startX = innerX + Math.max(0, (innerW - totalW) / 2);
            List<Rect> bars = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                int bx = startX + i * (barW + gap);
                bars.add(new Rect(bx, innerY, barW, innerH));
            }
            return List.copyOf(bars);
        }
    }

    /** Tab 0 (ライブラリ) deterministic regions. */
    public record LibraryTabLayout(
            Rect urlBox,
            Rect addSingleBtn,
            Rect addPlaylistBtn,
            Rect statusStrip,
            Rect trackListWell,
            Rect pageFooter,
            Rect prevPageBtn,
            Rect pageLabelRect,
            Rect nextPageBtn) {

        public List<Rect> trackRows(int visibleRows) {
            return verticalRows(trackListWell, visibleRows, 3, 2);
        }
    }

    /** Tab 1 (アルバム) deterministic regions. */
    public record AlbumTabLayout(
            Rect albumNameBox,
            Rect createBtn,
            Rect renameBtn,
            Rect addTrackToggleBtn,
            Rect albumListWell,
            Rect albumTracksWell) {

        public List<Rect> albumRows(int visibleRows) {
            return verticalRows(albumListWell, visibleRows, 3, 2);
        }

        public List<Rect> albumTrackRows(int visibleRows) {
            return verticalRows(albumTracksWell, visibleRows, 3, 2);
        }
    }

    /** Tab 2 (イコライザー) deterministic regions with separated PRE (-6..+6dB) and 10 bands (-12..+12dB). */
    public record EqualizerTabLayout(
            Rect presetGrid,
            List<Rect> presetButtons,
            Rect modeToggleRow,
            List<Rect> modeButtons,
            Rect profileRenameRow,
            Rect profileNameBox,
            Rect profileRenameBtn,
            Rect profileResetBtn,
            Rect eqWell,
            Rect preampAreaRect,
            Rect preampSliderTrack,
            Rect bandsAreaRect,
            List<Rect> bandColumns,
            Rect bandDetailBar,
            Rect bandInfoRect,
            Rect qMinusBtn,
            Rect qPlusBtn,
            Rect filterTypeBtn) {}

    /** Tab 3 (同期・設定) deterministic regions. */
    public record SyncSettingsTabLayout(
            Rect volumeOwnSlider,
            Rect volumeOthersSlider,
            Rect togglesRow,
            Rect headbangToggleBtn,
            Rect syncAllowToggleBtn,
            Rect backpackStatusRect,
            Rect hudEditBtn,
            Rect syncListWell) {
        public SyncSettingsTabLayout(
                Rect volumeOwnSlider,
                Rect volumeOthersSlider,
                Rect togglesRow,
                Rect headbangToggleBtn,
                Rect syncAllowToggleBtn,
                Rect backpackStatusRect,
                Rect syncListWell) {
            this(
                    volumeOwnSlider,
                    volumeOthersSlider,
                    togglesRow,
                    headbangToggleBtn,
                    syncAllowToggleBtn,
                    backpackStatusRect,
                    new Rect(0, 0, 0, 0),
                    syncListWell);
        }

        public List<Rect> syncRows(int visibleRows) {
            return verticalRows(syncListWell, visibleRows, 3, 2);
        }

        public Rect syncActionButton(Rect row) {
            int btnW = clamp(row.width() * 20 / 100, 36, 48);
            int rightAreaW = btnW * 3 + 4;
            int x = Math.max(row.x() + 2, row.right() - 2 - rightAreaW);
            return new Rect(x, row.y() + 1, btnW, Math.max(8, row.height() - 2));
        }

        public Rect grabButton(Rect row) {
            Rect syncBtn = syncActionButton(row);
            int btnW = syncBtn.width();
            return new Rect(syncBtn.right() + 2, syncBtn.y(), btnW, syncBtn.height());
        }

        public Rect grabPlayButton(Rect row) {
            Rect grabBtn = grabButton(row);
            int x = grabBtn.right() + 2;
            int w = Math.max(16, row.right() - 2 - x);
            return new Rect(x, grabBtn.y(), w, grabBtn.height());
        }
    }

    /** Tab 4 (探す・連携) deterministic regions for in-game catalog search & per-user subscriptions. */
    public record DiscoverTabLayout(
            Rect modeRow,
            Rect modeSearchBtn,
            Rect modeSubsBtn,
            Rect sourceRow,
            List<Rect> sourceButtons,
            Rect searchBox,
            Rect searchBtn,
            Rect searchStatusStrip,
            Rect resultsWell,
            Rect providerRow,
            List<Rect> providerButtons,
            Rect authBar,
            Rect authStatusRect,
            Rect authPrimaryBtn,
            Rect authSecondaryBtn,
            Rect subActionRow,
            Rect subInputBox,
            Rect subActionBtn,
            Rect backToPlaylistsBtn,
            Rect playlistTitleRect,
            Rect importAllBtn,
            Rect subsListWell) {

        public List<Rect> searchRows(int visibleRows) {
            return verticalRows(resultsWell, visibleRows, 3, 2);
        }

        public Rect subsBodyRect(int headerHeight) {
            int hh = Math.max(0, Math.min(headerHeight, Math.max(0, subsListWell.height() - 12)));
            return new Rect(
                    subsListWell.x() + 1,
                    subsListWell.y() + 1 + hh,
                    Math.max(10, subsListWell.width() - 2),
                    Math.max(10, subsListWell.height() - 2 - hh));
        }

        public List<Rect> subsRows(int visibleRows) {
            return subsRows(visibleRows, 13);
        }

        public List<Rect> subsRows(int visibleRows, int headerHeight) {
            return verticalRows(subsBodyRect(headerHeight), visibleRows, 2, 2);
        }

        public Rect rowPlayButton(Rect row) {
            int btnW = clamp(row.width() * 14 / 100, 32, 42);
            int btnH = Math.min(16, Math.max(10, row.height() - 4));
            int y = row.y() + Math.max(2, (row.height() - btnH) / 2);
            return new Rect(Math.max(row.x() + 2, row.right() - 3 - btnW), y, btnW, btnH);
        }

        public Rect rowAddButton(Rect row) {
            Rect play = rowPlayButton(row);
            int btnW = play.width();
            return new Rect(Math.max(row.x() + 2, play.x() - 2 - btnW), play.y(), btnW, play.height());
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
            LibraryTabLayout library,
            AlbumTabLayout album,
            EqualizerTabLayout equalizer,
            SyncSettingsTabLayout syncSettings,
            DiscoverTabLayout discover) {

        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(tabs.size() - 1, index));
            return tabs.get(safeIdx);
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

        int leftW = panelW == MAX_PANEL_WIDTH
                ? LEFT_DOCK_WIDTH_DEFAULT
                : clamp(panelW * LEFT_DOCK_WIDTH_DEFAULT / MAX_PANEL_WIDTH, 92, LEFT_DOCK_WIDTH_DEFAULT);
        int rightW = Math.max(120, panelW - leftW - PANEL_GAP);
        if (leftW + PANEL_GAP + rightW > panelW) {
            leftW = Math.max(72, panelW - PANEL_GAP - rightW);
        }

        Rect leftDock = new Rect(panelX, panelY, leftW, panelH);
        Rect rightTray = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);

        int tabBarPad = 4;
        Rect tabBar = new Rect(
                rightTray.x() + tabBarPad,
                rightTray.y() - tabH,
                Math.max(96, rightTray.width() - tabBarPad * 2),
                tabH);
        List<Rect> tabs = splitHorizontal(tabBar, 5, 2);

        int pad = panelH >= 230 ? INNER_PAD : 4;
        Rect contentRect = new Rect(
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

        LeftDockLayout left = computeLeftDock(leftDock, pad);
        LibraryTabLayout library = computeLibraryTab(contentRect);
        AlbumTabLayout album = computeAlbumTab(contentRect);
        EqualizerTabLayout equalizer = computeEqualizerTab(contentRect);
        SyncSettingsTabLayout syncSettings = computeSyncSettingsTab(contentRect);
        DiscoverTabLayout discover = computeDiscoverTab(contentRect);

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
                library,
                album,
                equalizer,
                syncSettings,
                discover);
    }

    private static LeftDockLayout computeLeftDock(Rect dock, int pad) {
        int lx = dock.x() + pad;
        int lyTop = dock.y() + pad;
        int lw = Math.max(32, dock.width() - pad * 2);
        int innerH = Math.max(80, dock.height() - pad * 2);
        int gap = innerH >= 220 ? 4 : 2;
        int totalGaps = gap * 4;
        int usableH = Math.max(60, innerH - totalGaps);

        int headerH = innerH >= 220 ? 16 : 13;
        int transportH = innerH >= 220 ? 48 : (innerH >= 170 ? 36 : 28);
        int vizH = innerH >= 220 ? 44 : (innerH >= 170 ? 28 : 20);
        int infoH = innerH >= 220 ? 48 : (innerH >= 170 ? 38 : 28);
        int availCoverH = Math.max(16, usableH - headerH - transportH - vizH - infoH);
        int coverSize = Math.min(COVER_STAGE_MAX_SIZE, Math.min(lw, availCoverH));
        int leftover = Math.max(0, availCoverH - coverSize);
        // Give any vertical remainder smoothly to infoCard / vizWell on ultra-tall or cramped layouts
        infoH += leftover / 2;
        vizH += leftover - (leftover / 2);

        int cy = lyTop;
        Rect headerRect = new Rect(lx, cy, lw, headerH);
        cy += headerH + gap;

        int coverX = lx + Math.max(0, (lw - coverSize) / 2);
        Rect coverStageRect = new Rect(coverX, cy, coverSize, coverSize);
        cy += coverSize + gap;

        Rect infoCardRect = new Rect(lx, cy, lw, infoH);
        cy += infoH + gap;

        Rect vizWellRect = new Rect(lx, cy, lw, vizH);
        cy += vizH + gap;

        int tH = Math.max(18, dock.bottom() - pad - cy);
        Rect transportRect = new Rect(lx, cy, lw, tH);

        int tPad = 2;
        int tx = transportRect.x() + tPad;
        int tw = Math.max(16, transportRect.width() - tPad * 2);
        int tInnerH = Math.max(12, transportRect.height() - tPad * 2);
        int rowGap = tInnerH >= 28 ? 2 : 1;
        int row1H = Math.max(8, (tInnerH - rowGap) / 2);
        int row2H = Math.max(6, tInnerH - rowGap - row1H);
        Rect row1 = new Rect(tx, transportRect.y() + tPad, tw, row1H);
        List<Rect> transportButtons = splitHorizontal(row1, 4, 2);
        Rect syncStopButton = new Rect(tx, row1.bottom() + rowGap, tw, row2H);

        return new LeftDockLayout(
                dock,
                headerRect,
                coverStageRect,
                infoCardRect,
                vizWellRect,
                transportRect,
                transportButtons,
                syncStopButton);
    }

    private static LibraryTabLayout computeLibraryTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 210 ? SECTION_GAP : 2;

        int topRowH = h >= 210 ? 18 : 15;
        int statusH = h >= 210 ? 16 : 13;
        int footerH = h >= 210 ? 18 : 15;

        int cy = content.y();
        int singleW = clamp(w * 20 / 100, 42, 56);
        int playlistW = clamp(w * 23 / 100, 48, 66);
        int urlW = Math.max(40, w - singleW - playlistW - gap * 2);
        Rect urlBox = new Rect(x, cy, urlW, topRowH);
        Rect addSingleBtn = new Rect(urlBox.right() + gap, cy, singleW, topRowH);
        Rect addPlaylistBtn = new Rect(addSingleBtn.right() + gap, cy, Math.max(24, x + w - (addSingleBtn.right() + gap)), topRowH);
        cy += topRowH + gap;

        Rect statusStrip = new Rect(x, cy, w, statusH);
        cy += statusH + gap;

        int footerY = Math.max(cy + 20, content.bottom() - footerH);
        Rect pageFooter = new Rect(x, footerY, w, Math.max(10, content.bottom() - footerY));
        int listH = Math.max(16, pageFooter.y() - gap - cy);
        Rect trackListWell = new Rect(x, cy, w, listH);

        int navW = clamp(w * 18 / 100, 34, 48);
        Rect prevPageBtn = new Rect(pageFooter.x(), pageFooter.y(), navW, pageFooter.height());
        Rect nextPageBtn = new Rect(pageFooter.right() - navW, pageFooter.y(), navW, pageFooter.height());
        Rect pageLabelRect = new Rect(
                prevPageBtn.right() + gap,
                pageFooter.y(),
                Math.max(16, nextPageBtn.x() - gap - (prevPageBtn.right() + gap)),
                pageFooter.height());

        return new LibraryTabLayout(
                urlBox,
                addSingleBtn,
                addPlaylistBtn,
                statusStrip,
                trackListWell,
                pageFooter,
                prevPageBtn,
                pageLabelRect,
                nextPageBtn);
    }

    private static AlbumTabLayout computeAlbumTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 210 ? SECTION_GAP : 2;
        int topH = h >= 210 ? 18 : 15;

        int createW = clamp(w * 15 / 100, 32, 46);
        int renameW = clamp(w * 20 / 100, 42, 58);
        int addTrackW = clamp(w * 22 / 100, 46, 66);
        int nameW = w - createW - renameW - addTrackW - gap * 3;

        Rect albumNameBox;
        Rect createBtn;
        Rect renameBtn;
        Rect addTrackToggleBtn;
        int wellsTop;
        if (nameW >= 48) {
            int cy = content.y();
            albumNameBox = new Rect(x, cy, nameW, topH);
            createBtn = new Rect(albumNameBox.right() + gap, cy, createW, topH);
            renameBtn = new Rect(createBtn.right() + gap, cy, renameW, topH);
            int atX = renameBtn.right() + gap;
            addTrackToggleBtn = new Rect(atX, cy, Math.max(24, x + w - atX), topH);
            wellsTop = cy + topH + gap;
        } else {
            int cy1 = content.y();
            int cy2 = cy1 + topH + gap;
            albumNameBox = new Rect(x, cy1, Math.max(40, w - createW - gap), topH);
            createBtn = new Rect(albumNameBox.right() + gap, cy1, Math.max(24, x + w - (albumNameBox.right() + gap)), topH);
            int halfW = (w - gap) / 2;
            renameBtn = new Rect(x, cy2, halfW, topH);
            addTrackToggleBtn = new Rect(renameBtn.right() + gap, cy2, Math.max(24, x + w - (renameBtn.right() + gap)), topH);
            wellsTop = cy2 + topH + gap;
        }

        int wellsH = Math.max(30, content.bottom() - wellsTop);
        int colGap = gap + 1;
        int leftW = clamp(w * 38 / 100, 64, 120);
        if (leftW > w - colGap - 64) {
            leftW = Math.max(32, (w - colGap) / 2);
        }
        Rect albumListWell = new Rect(x, wellsTop, leftW, wellsH);
        int rightX = albumListWell.right() + colGap;
        Rect albumTracksWell = new Rect(rightX, wellsTop, Math.max(32, x + w - rightX), wellsH);

        return new AlbumTabLayout(
                albumNameBox,
                createBtn,
                renameBtn,
                addTrackToggleBtn,
                albumListWell,
                albumTracksWell);
    }

    private static EqualizerTabLayout computeEqualizerTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 210 ? SECTION_GAP : 2;
        int rowGap = 2;

        int presetCellH = h >= 210 ? 16 : 14;
        int presetGridH = presetCellH * EQ_PRESET_ROWS + rowGap * (EQ_PRESET_ROWS - 1);
        int modeH = h >= 210 ? 16 : 14;
        int renameH = h >= 210 ? 16 : 14;
        int detailH = h >= 210 ? 20 : 16;

        int cy = content.y();
        Rect presetGrid = new Rect(x, cy, w, presetGridH);
        List<Rect> presetButtons = new ArrayList<>(EQ_PRESET_COUNT);
        for (int r = 0; r < EQ_PRESET_ROWS; r++) {
            Rect rowRect = new Rect(x, cy + r * (presetCellH + rowGap), w, presetCellH);
            presetButtons.addAll(splitHorizontal(rowRect, EQ_PRESET_COLS, 2));
        }
        cy += presetGridH + gap;

        Rect modeToggleRow = new Rect(x, cy, w, modeH);
        List<Rect> modeButtons = splitHorizontal(modeToggleRow, 3, 2);
        cy += modeH + gap;

        Rect profileRenameRow = new Rect(x, cy, w, renameH);
        int resetW = clamp(w * 20 / 100, 38, 56);
        int renBtnW = clamp(w * 20 / 100, 38, 56);
        int boxW = Math.max(40, w - resetW - renBtnW - gap * 2);
        Rect profileNameBox = new Rect(x, cy, boxW, renameH);
        Rect profileRenameBtn = new Rect(profileNameBox.right() + gap, cy, renBtnW, renameH);
        int resetX = profileRenameBtn.right() + gap;
        Rect profileResetBtn = new Rect(resetX, cy, Math.max(24, x + w - resetX), renameH);
        cy += renameH + gap;

        int detailY = Math.max(cy + 40, content.bottom() - detailH);
        Rect bandDetailBar = new Rect(x, detailY, w, Math.max(12, content.bottom() - detailY));
        int eqH = Math.max(36, bandDetailBar.y() - gap - cy);
        Rect eqWell = new Rect(x, cy, w, eqH);

        // Separated PRE (-6..+6dB) area on left and 10-band (-12..+12dB) area on right
        int eqPad = eqWell.width() >= 260 ? 4 : 3;
        int eqInnerX = eqWell.x() + eqPad;
        int eqInnerY = eqWell.y() + eqPad;
        int eqInnerW = Math.max(60, eqWell.width() - eqPad * 2);
        int eqInnerH = Math.max(24, eqWell.height() - eqPad * 2);
        int sepGap = eqInnerW >= 250 ? 8 : 6;
        int preW = clamp(eqInnerW * 13 / 100, 24, 38);
        Rect preampAreaRect = new Rect(eqInnerX, eqInnerY, preW, eqInnerH);
        int trackW = Math.min(8, Math.max(4, preW / 4));
        int trackPadY = eqInnerH >= 80 ? 12 : 8;
        Rect preampSliderTrack = new Rect(
                preampAreaRect.x() + (preW - trackW) / 2,
                preampAreaRect.y() + trackPadY,
                trackW,
                Math.max(8, eqInnerH - trackPadY * 2));

        int bandsX = preampAreaRect.right() + sepGap;
        int bandsW = Math.max(40, eqInnerX + eqInnerW - bandsX);
        Rect bandsAreaRect = new Rect(bandsX, eqInnerY, bandsW, eqInnerH);
        List<Rect> bandColumns = splitHorizontal(bandsAreaRect, EQ_BAND_COUNT, 2);

        int qBtnW = clamp(bandDetailBar.width() * 9 / 100, 20, 28);
        int filterBtnW = clamp(bandDetailBar.width() * 30 / 100, 62, 92);
        int infoW = Math.max(36, bandDetailBar.width() - qBtnW * 2 - filterBtnW - gap * 3);
        Rect bandInfoRect = new Rect(bandDetailBar.x(), bandDetailBar.y(), infoW, bandDetailBar.height());
        Rect qMinusBtn = new Rect(bandInfoRect.right() + gap, bandDetailBar.y(), qBtnW, bandDetailBar.height());
        Rect qPlusBtn = new Rect(qMinusBtn.right() + gap, bandDetailBar.y(), qBtnW, bandDetailBar.height());
        int fX = qPlusBtn.right() + gap;
        Rect filterTypeBtn = new Rect(
                fX, bandDetailBar.y(), Math.max(24, bandDetailBar.right() - fX), bandDetailBar.height());

        return new EqualizerTabLayout(
                presetGrid,
                List.copyOf(presetButtons),
                modeToggleRow,
                modeButtons,
                profileRenameRow,
                profileNameBox,
                profileRenameBtn,
                profileResetBtn,
                eqWell,
                preampAreaRect,
                preampSliderTrack,
                bandsAreaRect,
                bandColumns,
                bandDetailBar,
                bandInfoRect,
                qMinusBtn,
                qPlusBtn,
                filterTypeBtn);
    }

    private static SyncSettingsTabLayout computeSyncSettingsTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 210 ? SECTION_GAP : 2;
        int sliderH = h >= 210 ? 20 : 17;
        int togglesH = h >= 210 ? 20 : 17;

        int cy = content.y();
        Rect volumeOwnSlider = new Rect(x, cy, w, sliderH);
        cy += sliderH + gap;

        Rect volumeOthersSlider = new Rect(x, cy, w, sliderH);
        cy += sliderH + gap;

        Rect togglesRow = new Rect(x, cy, w, togglesH);
        List<Rect> toggleCols = splitHorizontal(togglesRow, 4, 2);
        cy += togglesH + gap + 1;

        int listH = Math.max(24, content.bottom() - cy);
        Rect syncListWell = new Rect(x, cy, w, listH);

        return new SyncSettingsTabLayout(
                volumeOwnSlider,
                volumeOthersSlider,
                togglesRow,
                toggleCols.get(0),
                toggleCols.get(1),
                toggleCols.get(2),
                toggleCols.get(3),
                syncListWell);
    }

    private static DiscoverTabLayout computeDiscoverTab(Rect content) {
        int x = content.x();
        int w = content.width();
        int h = content.height();
        int gap = h >= 210 ? SECTION_GAP : 2;
        int modeH = h >= 210 ? 16 : 14;
        int subRowH = h >= 210 ? 15 : 13;
        int inputH = h >= 210 ? 18 : 15;
        int statusH = h >= 210 ? 14 : 12;
        int authH = h >= 210 ? 16 : 14;

        int cy = content.y();
        Rect modeRow = new Rect(x, cy, w, modeH);
        List<Rect> modeCols = splitHorizontal(modeRow, 2, 2);
        Rect modeSearchBtn = modeCols.get(0);
        Rect modeSubsBtn = modeCols.get(1);
        int afterModeY = cy + modeH + gap;

        // SEARCH sub-mode
        int sy = afterModeY;
        Rect sourceRow = new Rect(x, sy, w, subRowH);
        List<Rect> sourceButtons = splitHorizontal(sourceRow, 3, 2);
        sy += subRowH + gap;

        int searchBtnW = clamp(w * 19 / 100, 36, 52);
        int searchBoxW = Math.max(40, w - searchBtnW - gap);
        Rect searchBox = new Rect(x, sy, searchBoxW, inputH);
        Rect searchBtn = new Rect(searchBox.right() + gap, sy, Math.max(24, x + w - (searchBox.right() + gap)), inputH);
        sy += inputH + gap;

        Rect searchStatusStrip = new Rect(x, sy, w, statusH);
        sy += statusH + gap;

        int resultsH = Math.max(24, content.bottom() - sy);
        Rect resultsWell = new Rect(x, sy, w, resultsH);

        // SUBSCRIPTIONS sub-mode
        int py = afterModeY;
        Rect providerRow = new Rect(x, py, w, subRowH);
        List<Rect> providerButtons = splitHorizontal(providerRow, 3, 2);
        py += subRowH + gap;

        Rect authBar = new Rect(x, py, w, authH);
        int secBtnW = clamp(w * 16 / 100, 30, 44);
        int priBtnW = clamp(w * 24 / 100, 44, 68);
        int authStatusW = Math.max(36, w - priBtnW - secBtnW - gap * 2);
        Rect authStatusRect = new Rect(x, py, authStatusW, authH);
        Rect authPrimaryBtn = new Rect(authStatusRect.right() + gap, py, priBtnW, authH);
        int secX = authPrimaryBtn.right() + gap;
        Rect authSecondaryBtn = new Rect(secX, py, Math.max(20, x + w - secX), authH);
        py += authH + gap;

        Rect subActionRow = new Rect(x, py, w, inputH);
        int subActBtnW = clamp(w * 19 / 100, 36, 52);
        int subBoxW = Math.max(40, w - subActBtnW - gap);
        Rect subInputBox = new Rect(x, py, subBoxW, inputH);
        Rect subActionBtn = new Rect(subInputBox.right() + gap, py, Math.max(24, x + w - (subInputBox.right() + gap)), inputH);

        int backBtnW = clamp(w * 20 / 100, 38, 56);
        int impAllW = clamp(w * 22 / 100, 42, 60);
        int plTitleW = Math.max(30, w - backBtnW - impAllW - gap * 2);
        Rect backToPlaylistsBtn = new Rect(x, py, backBtnW, inputH);
        Rect playlistTitleRect = new Rect(backToPlaylistsBtn.right() + gap, py, plTitleW, inputH);
        int impX = playlistTitleRect.right() + gap;
        Rect importAllBtn = new Rect(impX, py, Math.max(24, x + w - impX), inputH);
        py += inputH + gap;

        int subsH = Math.max(24, content.bottom() - py);
        Rect subsListWell = new Rect(x, py, w, subsH);

        return new DiscoverTabLayout(
                modeRow,
                modeSearchBtn,
                modeSubsBtn,
                sourceRow,
                sourceButtons,
                searchBox,
                searchBtn,
                searchStatusStrip,
                resultsWell,
                providerRow,
                providerButtons,
                authBar,
                authStatusRect,
                authPrimaryBtn,
                authSecondaryBtn,
                subActionRow,
                subInputBox,
                subActionBtn,
                backToPlaylistsBtn,
                playlistTitleRect,
                importAllBtn,
                subsListWell);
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
        int rowH = Math.max(10, (ih - totalGap) / count);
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

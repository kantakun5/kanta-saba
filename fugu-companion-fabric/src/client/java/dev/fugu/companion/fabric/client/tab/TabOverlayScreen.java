package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.tab.TabDetail;
import dev.fugu.companion.client.tab.TabDetailFlow;
import dev.fugu.companion.client.tab.TabFieldText;
import dev.fugu.companion.client.tab.TabOverlayLayout;
import dev.fugu.companion.client.tab.TabOverlayState;
import dev.fugu.companion.client.tab.TabPayEntry;
import dev.fugu.companion.client.tab.TabRowLayout;
import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.client.tab.TabStatusStyle;
import dev.fugu.companion.client.tab.TabTextField;
import dev.fugu.companion.client.tab.TabTradeAction;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Alt-hold player list. Redraws the server-side TAB (same rows, same seed text) and adds an MC UI
 * v2 stone container panel ({@code #C6C6C6} + spruce wood header + parchment detail card + WCAG AA
 * dark ink + 1.0x Japanese) fed only by the server's masked FGT1 detail over {@code fugu:tab_s2c}.
 *
 * <p>Render rules: no network/DB/file work; the Screen framework extracts the background (including
 * the configured blur) once per frame, so this screen never calls {@code extractBackground};
 * exceptions are caught and the screen closes on the next tick instead of taking the game down.
 */
public final class TabOverlayScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final String TRADE_LABEL = "取引を開始（相手の画面も開きます）";

    private final TabOverlayState state;
    private final List<TabRowRect> rows = new ArrayList<>();
    private TabOverlayLayout.Layout layout;
    private TabOverlayLayout.DetailFlow detailFlow;
    private boolean failed;
    private boolean failureLogged;
    private boolean fallbackLogged;
    private boolean rowFailureLogged;
    private boolean rowShapeLogged;
    private boolean rowsLogged;
    private boolean pending;
    private boolean searchMode;
    private boolean payMode;
    private boolean closeRequested;
    private boolean smallScreen;
    private boolean detailMode;
    private String payAmount = "";
    private final StringBuilder search = new StringBuilder();
    private int searchCursor;

    public TabOverlayScreen() {
        super(Component.literal("プレイヤー一覧"));
        this.state = TabOverlayController.state();
    }

    @Override
    protected void init() {
        super.init();
        smallScreen = smallWindow();
        if (!smallScreen) {
            detailMode = false;
        }
    }

    /**
     * Small windows use a separate detail view instead of cramming the panel beside/below the list:
     * the list is then drawn alone, and clicking a row opens the detail view (with a back button).
     */
    private boolean smallWindow() {
        if (minecraft == null || minecraft.getWindow() == null) {
            return false;
        }
        return minecraft.getWindow().getWidth() < 800 || minecraft.getWindow().getHeight() < 450;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    /**
     * While the amount or search field is active, releasing Alt must not close the screen: Alt+digit
     * does not produce normal character events on every OS. Esc cancels the field; then the next Alt
     * release (or Esc) closes the screen. Focus loss still closes through the controller.
     */
    public boolean keepsOpenOnAltRelease() {
        return payMode || searchMode || state.isLookupActive() || state.hasStickyNotice();
    }

    /** Snapshot of currently rendered TAB row bands (used by clientBot UI verification). */
    public List<TabRowRect> capturedRowsForBot() {
        return List.copyOf(rows);
    }

    /** Opens the pay amount input field with an initial value (used by clientBot UI verification). */
    public void enterPayModeForBot(String initialAmount) {
        payMode = true;
        searchMode = false;
        search.setLength(0);
        searchCursor = 0;
        payAmount = "";
        if (initialAmount != null) {
            for (int i = 0; i < initialAmount.length(); i++) {
                payAmount = TabPayEntry.append(payAmount, initialAmount.charAt(i));
            }
        }
        state.note("", System.currentTimeMillis());
    }

    @Override
    public void tick() {
        try {
            if (failed) {
                if (minecraft != null) {
                    minecraft.gui.setScreen(null);
                }
                return;
            }
            if (minecraft == null || minecraft.getConnection() == null) {
                return;
            }
            if (closeRequested) {
                closeRequested = false;
                // setScreen from tick, never from extractRenderState.
                minecraft.gui.setScreen(null);
                return;
            }
            // A screen does not feed KeyMappings; make sure TAB/movement cannot stay down.
            if (minecraft.options != null && minecraft.options.keyPlayerList.isDown()) {
                KeyMapping.releaseAll();
            }
            boolean small = smallWindow();
            if (small != smallScreen) {
                smallScreen = small;
                if (!small) {
                    detailMode = false;
                }
            }
            long now = System.currentTimeMillis();
            pending = state.isPending(now);
            if (smallScreen && !detailMode) {
                return;
            }
            state.tick(now).ifPresent(request -> TabOverlayController.send(minecraft, request));
        } catch (Throwable t) {
            fail("tick", t);
        }
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        try {
            paint(graphics, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            fail("render", t);
            try {
                graphics.centeredText(
                        font,
                        Component.literal("一覧の描画に失敗しました。Esc で閉じます"),
                        width / 2,
                        height / 2,
                        McUiPalette.DARK_CORAL_RED);
            } catch (Throwable ignored) {
                // leaving the frame is what freezes the window
            }
        }
    }

    private void paint(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        long now = System.currentTimeMillis();
        // The Screen framework extracts the background (including blur) once before
        // extractRenderState. Never call extractBackground here.
        graphics.nextStratum();

        if (smallScreen && detailMode) {
            rows.clear();
            drawDetailOnly(graphics, now, mouseX, mouseY);
            super.extractRenderState(graphics, mouseX, mouseY, partialTick);
            return;
        }

        rows.clear();
        List<TabRowRect> captured = drawServerTab(graphics);
        if (captured.isEmpty()) {
            if (!fallbackLogged) {
                fallbackLogged = true;
                LOG.warn("TAB row capture unavailable; using draw-only fallback");
            }
            state.clearHover(now);
            drawFallbackList(graphics);
        } else {
            boolean vanillaFace =
                    minecraft != null
                            && minecraft.getConnection() != null
                            && minecraft.getConnection().onlineMode();
            List<TabRowRect> cells = new ArrayList<>(captured.size());
            for (TabRowRect row : captured) {
                cells.add(TabRowLayout.cellRect(row, vanillaFace));
            }
            rows.addAll(TabRowLayout.normalizeBands(cells));
            logRowsOnce(rows);
            drawCustomRows(graphics);
            boolean overPanel =
                    !smallScreen && layout != null && layout.panel().contains(mouseX, mouseY);
            TabRowRect hit = TabOverlayLayout.hit(rows, mouseX, mouseY);
            if (payMode || searchMode || state.isLookupActive()) {
                // Freeze the target while typing or while an offline lookup is pending/displayed.
            } else if (overPanel) {
                // Keep the current hover so the trade/pay buttons stay usable while cursor is on panel.
            } else if (hit != null) {
                state.hoverRow(hit.id(), hit.plainName(), now);
            } else {
                state.clearHover(now);
            }
            if (hit != null && !overPanel && !hit.id().equals(state.pinnedId())) {
                graphics.outline(
                        hit.x(), hit.y(), hit.width(), hit.height(), McUiPalette.SLOT_HOVER_OVERLAY);
            }
            TabRowRect pinned = findRow(state.pinnedId());
            if (pinned != null) {
                graphics.outline(
                        pinned.x(),
                        pinned.y(),
                        pinned.width(),
                        pinned.height(),
                        McUiPalette.CREATIVE_TAB_GOLD);
            }
        }

        if (smallScreen) {
            drawListHint(graphics);
        } else {
            drawPanel(graphics, now, mouseX, mouseY);
        }
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    /** One-line hint in list-only mode; placed below the list/footer, never over a row. */
    private void drawListHint(GuiGraphicsExtractor graphics) {
        String hint = "行をクリックで詳細 / 検索は / / Altを離すと閉じる";
        int y = 8;
        if (!rows.isEmpty()) {
            TabOverlayLayout.Rect list = TabOverlayLayout.unionOf(rows);
            y = Math.min(height - 12, list.bottom() + TabOverlayLayout.FOOTER_RESERVE + 4);
        }
        String text = trim(hint, width - 16);
        int tw = font.width(text);
        int pillW = Math.min(width - 8, tw + 10);
        int pillX = (width - pillW) / 2;
        McGuiChrome.drawDarkCounter(graphics, pillX, y - 2, pillW, 12);
        graphics.text(font, text, pillX + (pillW - tw) / 2, y, McUiPalette.DARK_TEXT_PRIMARY, true);
    }

    /** Draws the vanilla player list and returns the row rectangles captured by the mixin. */
    private List<TabRowRect> drawServerTab(GuiGraphicsExtractor graphics) {
        if (minecraft == null
                || minecraft.gui == null
                || minecraft.level == null
                || minecraft.getConnection() == null) {
            return List.of();
        }
        try {
            PlayerTabOverlay overlay = minecraft.gui.hud.getTabList();
            if (!(overlay instanceof TabRowSnapshotSource source)) {
                return List.of();
            }
            Scoreboard scoreboard = minecraft.level.getScoreboard();
            Objective objective = scoreboard.getDisplayObjective(DisplaySlot.LIST);
            overlay.extractRenderState(graphics, width, scoreboard, objective);
            return source.rows();
        } catch (Throwable t) {
            if (!failureLogged) {
                failureLogged = true;
                LOG.warn("TAB list redraw failed: {}", t.getClass().getSimpleName());
            }
            return List.of();
        }
    }

    /**
     * Replaces each vanilla row with the fixed layout: face, fixed-width status bracket, then the
     * server row's remainder (name/class/Jobs/coords) at the same left edge.
     */
    private void drawCustomRows(GuiGraphicsExtractor graphics) {
        if (minecraft == null
                || minecraft.gui == null
                || minecraft.getConnection() == null
                || rows.isEmpty()) {
            return;
        }
        PlayerTabOverlay overlay;
        try {
            overlay = minecraft.gui.hud.getTabList();
        } catch (Throwable t) {
            return;
        }
        int left = font.width("[");
        int right = font.width("]");
        int inner = TabStatusStyle.innerWidth(s -> font.width(s));
        int bracketWidth = TabStatusStyle.bracketWidth(left, inner, right);
        java.util.Map<Integer, int[]> wants = new java.util.LinkedHashMap<>();
        List<PreparedRow> prepared = new ArrayList<>(rows.size());
        for (TabRowRect row : rows) {
            try {
                PlayerInfo info = minecraft.getConnection().getPlayerInfo(row.id());
                if (info == null) {
                    continue;
                }
                Component display;
                try {
                    display = overlay.getNameForDisplay(info);
                } catch (Throwable t) {
                    display = Component.literal(row.plainName());
                }
                TabRowText.Parsed parsed = TabRowText.parse(display);
                logRowShapeOnce(display);

                int cellX = row.x();
                int textX = TabRowLayout.textX(cellX, bracketWidth);
                TabRowColumns.Columns columns = null;
                if (parsed.ok()) {
                    StringBuilder restText = new StringBuilder();
                    for (TabRowText.Segment segment : parsed.remainder()) {
                        restText.append(segment.text());
                    }
                    columns = TabRowColumns.parse(restText.toString());
                    if (columns.complete()) {
                        int[] want = wants.computeIfAbsent(textX, key -> new int[4]);
                        want[0] = Math.max(want[0], font.width(columns.name()) + 6);
                        want[1] =
                                Math.max(
                                        want[1],
                                        columns.combatClass().hasText()
                                                ? font.width(bracket(columns.combatClass().text()))
                                                        + 4
                                                : 0);
                        want[2] =
                                Math.max(
                                        want[2],
                                        columns.jobs().hasText()
                                                ? font.width(bracket(columns.jobs().text())) + 4
                                                : 0);
                        want[3] =
                                Math.max(
                                        want[3],
                                        columns.coordinates().hasText()
                                                ? font.width(bracket(columns.coordinates().text()))
                                                        + 4
                                                : 0);
                    }
                }
                prepared.add(new PreparedRow(row, info, display, parsed, columns, cellX));
            } catch (Throwable t) {
                if (!rowFailureLogged) {
                    rowFailureLogged = true;
                    LOG.warn("TAB row render failed: {}", t.getClass().getSimpleName());
                }
            }
        }
        java.util.Map<Integer, TabRowLayout.Columns> layouts = new java.util.HashMap<>();
        for (var entry : wants.entrySet()) {
            int textX = entry.getKey();
            int[] want = entry.getValue();
            layouts.put(
                    textX,
                    TabRowLayout.columns(
                            textX,
                            cellMaxX(textX, bracketWidth, rows),
                            want[0],
                            want[1],
                            want[2],
                            want[3]));
        }
        for (PreparedRow preparedRow : prepared) {
            try {
                drawPreparedRow(graphics, preparedRow, bracketWidth, left, inner, layouts);
            } catch (Throwable t) {
                if (!rowFailureLogged) {
                    rowFailureLogged = true;
                    LOG.warn("TAB row render failed: {}", t.getClass().getSimpleName());
                }
            }
        }
    }

    private record PreparedRow(
            TabRowRect row,
            PlayerInfo info,
            Component display,
            TabRowText.Parsed parsed,
            TabRowColumns.Columns columns,
            int cellX) {}

    private int cellMaxX(int cellX, int bracketWidth, List<TabRowRect> rows) {
        for (TabRowRect row : rows) {
            if (TabRowLayout.textX(row.x(), bracketWidth) == cellX) {
                return Math.min(row.right(), width) - 2;
            }
        }
        return Math.min(cellX + 400, width) - 2;
    }

    private void drawPreparedRow(
            GuiGraphicsExtractor graphics,
            PreparedRow preparedRow,
            int bracketWidth,
            int left,
            int inner,
            java.util.Map<Integer, TabRowLayout.Columns> layouts) {
        TabRowRect row = preparedRow.row();
        int cellX = preparedRow.cellX();
        int cellRight = row.right();
        int rowHeight = Math.max(TabRowLayout.DEFAULT_ROW_PITCH, row.height());
        // Cover the vanilla row cleanly with dark stone counter tint so no ghost text remains.
        graphics.fill(cellX, row.y(), cellRight, row.y() + rowHeight, McUiPalette.COUNTER_BG);
        drawFace(graphics, preparedRow.info(), TabRowLayout.faceX(cellX), row.y());

        int bracketX = TabRowLayout.bracketX(cellX);
        int textX = TabRowLayout.textX(cellX, bracketWidth);
        int maxX = Math.min(cellRight, width) - 2;
        TabRowText.Parsed parsed = preparedRow.parsed();
        if (parsed.ok()) {
            TabStatusStyle.Style status = TabStatusStyle.fromLabel(parsed.statusLabel());
            int labelWidth = font.width(status.label());
            graphics.text(
                    font,
                    "[",
                    bracketX,
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    status.bracketColor(),
                    true);
            graphics.text(
                    font,
                    status.label(),
                    TabStatusStyle.labelX(bracketX, left, inner, labelWidth),
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    status.color(),
                    true);
            graphics.text(
                    font,
                    "]",
                    TabStatusStyle.bracketRightX(bracketX, left, inner),
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    status.bracketColor(),
                    true);
            TabRowColumns.Columns columns = preparedRow.columns();
            TabRowLayout.Columns cols =
                    columns != null && columns.complete() ? layouts.get(textX) : null;
            if (cols != null) {
                drawColumnText(
                        graphics,
                        columns.name(),
                        cols.nameX(),
                        cols.nameWidth(),
                        row.y() + TabRowLayout.TEXT_OFFSET_Y,
                        false,
                        McUiPalette.DARK_TEXT_PRIMARY);
                String coords = columns.coordinates().text();
                if (font.width(bracket(coords)) > cols.coordsWidth()) {
                    coords =
                            TabRowLayout.compactCoordinates(
                                    coords,
                                    Math.max(0, cols.coordsWidth() - 12),
                                    s -> font.width(s));
                }
                drawColumnText(
                        graphics,
                        columns.combatClass().text(),
                        cols.classX(),
                        cols.classWidth(),
                        row.y() + TabRowLayout.TEXT_OFFSET_Y,
                        columns.combatClass().bracketed(),
                        McUiPalette.DARK_TEXT_MUTED);
                drawColumnText(
                        graphics,
                        columns.jobs().text(),
                        cols.jobsX(),
                        cols.jobsWidth(),
                        row.y() + TabRowLayout.TEXT_OFFSET_Y,
                        columns.jobs().bracketed(),
                        McUiPalette.DARK_TEXT_MUTED);
                drawColumnText(
                        graphics,
                        coords,
                        cols.coordsX(),
                        cols.coordsWidth(),
                        row.y() + TabRowLayout.TEXT_OFFSET_Y,
                        columns.coordinates().bracketed(),
                        McUiPalette.DARK_TEXT_MUTED);
            } else {
                drawRemainder(
                        graphics,
                        parsed.remainder(),
                        textX,
                        maxX,
                        row.y() + TabRowLayout.TEXT_OFFSET_Y);
            }
        } else {
            String text = preparedRow.display() == null ? "" : preparedRow.display().getString();
            String cut = font.plainSubstrByWidth(text, Math.max(0, maxX - textX - 4));
            graphics.text(
                    font,
                    cut + (cut.length() < text.length() ? "…" : ""),
                    textX,
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
        }
    }

    private static String bracket(String value) {
        return "[" + value + "]";
    }

    private void drawRemainder(
            GuiGraphicsExtractor graphics,
            List<TabRowText.Segment> segments,
            int startX,
            int maxX,
            int y) {
        int x = startX;
        for (TabRowText.Segment segment : segments) {
            if (x >= maxX) {
                return;
            }
            String text = segment.text();
            int space = maxX - x;
            int w = font.width(text);
            if (w <= space) {
                graphics.text(font, segment.component(), x, y, McUiPalette.DARK_TEXT_PRIMARY);
                x += w;
            } else {
                String cut = font.plainSubstrByWidth(text, Math.max(0, space - 4));
                graphics.text(font, cut + "…", x, y, McUiPalette.DARK_TEXT_PRIMARY, true);
                return;
            }
        }
    }

    private void logRowShapeOnce(Component display) {
        if (rowShapeLogged) {
            return;
        }
        rowShapeLogged = true;
        try {
            String plain = display == null ? "" : display.getString();
            if (plain.length() > 240) {
                plain = plain.substring(0, 240) + "…";
            }
            LOG.info("TAB row shape: {}", plain);
        } catch (Throwable ignored) {
            // A log must never affect rendering.
        }
    }

    private void drawColumnText(
            GuiGraphicsExtractor graphics,
            String value,
            int x,
            int maxWidth,
            int y,
            boolean bracketed,
            int color) {
        if (value == null || value.isEmpty() || maxWidth <= 0) {
            return;
        }
        String text;
        if (bracketed) {
            int inner = maxWidth - font.width("[") - font.width("]");
            if (inner <= 0) {
                return;
            }
            text = "[" + trim(value, inner) + "]";
        } else {
            text = trim(value, maxWidth);
        }
        graphics.text(font, text, x, y, color, true);
    }

    private void drawFace(GuiGraphicsExtractor graphics, PlayerInfo info, int x, int y) {
        try {
            var skin = info.getSkin();
            if (skin == null || skin.body() == null || skin.body().texturePath() == null) {
                return;
            }
            PlayerFaceExtractor.extractRenderState(
                    graphics,
                    skin.body().texturePath(),
                    x,
                    y,
                    8,
                    info.showHat(),
                    false,
                    -1);
        } catch (Throwable ignored) {
            // The text remains; no row is lost.
        }
    }

    /** Draw-only fallback styled in MC UI v2 stone + wood header + parchment. */
    private void drawFallbackList(GuiGraphicsExtractor graphics) {
        List<String> names = new ArrayList<>();
        try {
            if (minecraft != null && minecraft.getConnection() != null) {
                for (PlayerInfo info : minecraft.getConnection().getListedOnlinePlayers()) {
                    if (info.getProfile() != null && info.getProfile().name() != null) {
                        names.add(info.getProfile().name());
                    }
                }
            }
        } catch (Throwable ignored) {
            // draw what we have
        }
        int count = Math.max(1, names.size());
        TabOverlayLayout.Rect box = TabOverlayLayout.fallbackList(width, height, count);
        McGuiChrome.drawTexturedContainerPanel(graphics, box.x(), box.y(), box.width(), box.height());
        McGuiChrome.drawWoodHeaderBar(
                graphics,
                box.x() + 3,
                box.y() + 3,
                Math.max(4, box.width() - 6),
                13,
                McUiPalette.DEFAULT_TRADER_ACCENT);
        String header = "プレイヤー一覧（簡易表示）";
        graphics.text(
                font,
                trim(header, Math.max(8, box.width() - 16)),
                box.x() + 10,
                box.y() + 6,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        int cardY = box.y() + 18;
        int cardH = Math.max(12, box.height() - 32);
        McGuiChrome.drawParchmentSpeechBox(
                graphics, box.x() + 5, cardY, Math.max(8, box.width() - 10), cardH, 0, false, false);
        int y = cardY + 3;
        for (String name : names) {
            if (y + 9 > cardY + cardH - 2) {
                break;
            }
            graphics.text(
                    font,
                    trim(name, Math.max(8, box.width() - 18)),
                    box.x() + 9,
                    y,
                    McUiPalette.PARCHMENT_TEXT,
                    false);
            y += 10;
        }
        String note = trim("サーバーTABを再描画できません。詳細は取得しません", Math.max(8, box.width() - 12));
        graphics.text(
                font,
                note,
                box.x() + Math.max(5, (box.width() - font.width(note)) / 2),
                box.bottom() - 11,
                McUiPalette.TEXT_SECONDARY,
                false);
    }

    private void drawPanel(GuiGraphicsExtractor graphics, long now, int mouseX, int mouseY) {
        detailFlow = null;
        TabDetail detail = state.detail();
        List<TabFieldText.Line> lines = state.lines(now);
        TabOverlayLayout.Rect listBounds =
                rows.isEmpty()
                        ? new TabOverlayLayout.Rect(0, 0, 0, 0)
                        : TabOverlayLayout.unionOf(rows);
        layout = TabOverlayLayout.compute(width, height, listBounds, lines.size());
        drawPanelBody(graphics, now, mouseX, mouseY, detail, lines);
    }

    /** Separate full-width detail view for small windows; the list is not drawn in this mode. */
    private void drawDetailOnly(GuiGraphicsExtractor graphics, long now, int mouseX, int mouseY) {
        TabDetail detail = state.detail();
        List<TabFieldText.Line> lines = state.lines(now);
        int panelW = TabOverlayLayout.detailWidth(this.width);
        int innerWidth = Math.max(0, panelW - TabOverlayLayout.PAD * 2);
        boolean stacked = innerWidth < STACKED_DETAIL_WIDTH;
        int labelWidth = stacked ? 0 : labelColumnWidth(lines, innerWidth);
        int valueWidth = Math.max(20, innerWidth - (stacked ? 6 : labelWidth + 4));
        List<TabDetailFlow.Entry> entries = wrapLines(lines, valueWidth, stacked);
        int needed = TabDetailFlow.layout(entries, 0, Integer.MAX_VALUE, stacked).height();
        TabOverlayLayout.DetailFlow flow =
                TabOverlayLayout.computeDetailFlow(this.width, height, needed, true);
        detailFlow = flow;
        TabDetailFlow.Result body =
                TabDetailFlow.layout(entries, flow.content().y(), flow.content().height(), stacked);
        drawDetailFlowBody(graphics, now, mouseX, mouseY, detail, body, stacked, labelWidth, flow);
    }

    /** Below this inner width the label goes on its own line above the value. */
    private static final int STACKED_DETAIL_WIDTH = 300;

    private int labelColumnWidth(List<TabFieldText.Line> lines, int innerWidth) {
        int widest = 0;
        for (TabFieldText.Line line : lines) {
            widest = Math.max(widest, font.width(line.label()));
        }
        return Math.min(Math.max(24, widest + 6), Math.max(24, innerWidth / 2));
    }

    private List<TabDetailFlow.Entry> wrapLines(
            List<TabFieldText.Line> lines, int valueWidth, boolean stacked) {
        List<TabDetailFlow.Entry> entries = new ArrayList<>(lines.size());
        int maxW = Math.max(8, valueWidth);
        for (TabFieldText.Line line : lines) {
            List<String> wrapped = wrapText(line.value(), maxW, 8);
            entries.add(new TabDetailFlow.Entry(line.label(), wrapped));
        }
        return entries;
    }

    private List<String> wrapText(String raw, int maxWidth, int maxLines) {
        List<String> wrapped = new ArrayList<>();
        String remaining = raw == null ? "" : raw;
        int w = Math.max(8, maxWidth);
        try {
            while (!remaining.isEmpty() && wrapped.size() < maxLines) {
                String chunk = font.plainSubstrByWidth(remaining, w);
                if (chunk.isEmpty()) {
                    break;
                }
                wrapped.add(chunk);
                remaining = remaining.substring(chunk.length());
            }
            if (!remaining.isEmpty() && !wrapped.isEmpty()) {
                int last = wrapped.size() - 1;
                wrapped.set(last, trim(wrapped.get(last) + "…", w));
            }
        } catch (Throwable ignored) {
            wrapped.clear();
            wrapped.add(raw == null ? "" : raw);
        }
        if (wrapped.isEmpty()) {
            wrapped.add("");
        }
        return wrapped;
    }

    private void drawPanelChrome(
            GuiGraphicsExtractor graphics,
            TabOverlayLayout.Rect panel,
            TabDetail detail,
            int mouseX,
            int mouseY) {
        // MC UI v2 stone container (#C6C6C6 + stone.png grain + generic_54 cut-corner bevel)
        McGuiChrome.drawTexturedContainerPanel(
                graphics, panel.x(), panel.y(), panel.width(), panel.height());
        // Spruce planks wood header bar with muted green dye ribbon
        int headerX = panel.x() + 3;
        int headerY = panel.y() + 2;
        int headerW = Math.max(4, panel.width() - 6);
        int headerH = TabOverlayLayout.TITLE_HEIGHT + 1;
        McGuiChrome.drawWoodHeaderBar(
                graphics, headerX, headerY, headerW, headerH, McUiPalette.DEFAULT_TRADER_ACCENT);

        TabOverlayLayout.Rect back = backRect();
        int titleX = headerX + 6;
        if (back.height() > 0) {
            drawBack(graphics, mouseX, mouseY);
            titleX = back.right() + 5;
        }
        String title =
                detail != null
                        ? detail.name()
                        : state.pinnedId() != null
                                ? "照会中…"
                                : state.isLookupActive() ? "照会中…" : "プレイヤー詳細";
        int titleRightLimit = panel.right() - TabOverlayLayout.PAD - TabOverlayLayout.CLOSE_SIZE - 4;
        if (detail != null) {
            String status = detail.online() ? "オンライン" : "オフライン";
            int statusColor =
                    detail.online() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_TEXT_MUTED;
            int statusWidth = font.width(status);
            int statusX = titleRightLimit - statusWidth;
            if (statusX > titleX + 24) {
                graphics.text(font, status, statusX, headerY + 3, statusColor, true);
                titleRightLimit = statusX - 4;
            }
        }
        int titleWidth = Math.max(0, titleRightLimit - titleX);
        graphics.text(
                font,
                trim(title, titleWidth),
                titleX,
                headerY + 3,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        drawClose(graphics, mouseX, mouseY);
    }

    private void drawDetailFlowBody(
            GuiGraphicsExtractor graphics,
            long now,
            int mouseX,
            int mouseY,
            TabDetail detail,
            TabDetailFlow.Result body,
            boolean stacked,
            int labelWidth,
            TabOverlayLayout.DetailFlow flow) {
        TabOverlayLayout.Rect panel = flow.panel();
        if (panel.width() <= 0 || panel.height() <= 0) {
            return;
        }
        drawPanelChrome(graphics, panel, detail, mouseX, mouseY);

        // Parchment detail card (WCAG AA dark ink, shadow=false, 1.0x Japanese)
        if (flow.content().width() > 6 && flow.content().height() > 6) {
            McGuiChrome.drawParchmentSpeechBox(
                    graphics,
                    flow.content().x() - 2,
                    flow.content().y() - 1,
                    flow.content().width() + 4,
                    flow.content().height() + 2,
                    0,
                    false,
                    false);
        }

        int labelMax = stacked ? flow.content().width() - 4 : Math.max(0, labelWidth - 2);
        for (TabDetailFlow.Row row : body.rows()) {
            TabDetailFlow.Entry entry = row.entry();
            graphics.text(
                    font,
                    trim(entry.label(), labelMax),
                    flow.content().x() + 1,
                    row.labelY() + 1,
                    McUiPalette.INK_SECONDARY,
                    false);
            int valueX = flow.content().x() + (stacked ? 6 : labelWidth + 4);
            for (int i = 0; i < entry.valueLines().size(); i++) {
                String value =
                        trim(
                                entry.valueLines().get(i),
                                Math.max(0, flow.content().right() - valueX - 1));
                if (!value.isEmpty()) {
                    graphics.text(
                            font,
                            value,
                            valueX,
                            row.valueY() + 1 + i * TabDetailFlow.LINE,
                            McUiPalette.PARCHMENT_TEXT,
                            false);
                }
            }
        }

        drawNotice(
                graphics,
                now,
                panel,
                List.of(),
                0,
                searchRect().height() <= 0 && (payMode || searchMode),
                body.hidden());
        drawSearchLine(graphics, panel);
        drawButtons(graphics, now, mouseX, mouseY, detail);
    }

    private void drawPanelBody(
            GuiGraphicsExtractor graphics,
            long now,
            int mouseX,
            int mouseY,
            TabDetail detail,
            List<TabFieldText.Line> lines) {
        TabOverlayLayout.Rect panel = layout.panel();
        if (panel.width() <= 0 || panel.height() <= 0) {
            return;
        }
        drawPanelChrome(graphics, panel, detail, mouseX, mouseY);

        int visible = Math.min(layout.visibleLines(), lines.size());
        List<TabOverlayLayout.Rect> lineRects = layout.lines();
        if (visible > 0 && !lineRects.isEmpty()) {
            TabOverlayLayout.Rect first = lineRects.get(0);
            TabOverlayLayout.Rect last = lineRects.get(Math.min(visible, lineRects.size()) - 1);
            McGuiChrome.drawParchmentSpeechBox(
                    graphics,
                    first.x() - 2,
                    first.y() - 1,
                    first.width() + 4,
                    (last.bottom() - first.y()) + 3,
                    0,
                    false,
                    false);
        }

        for (int i = 0; i < visible && i < lineRects.size(); i++) {
            TabFieldText.Line line = lines.get(i);
            TabOverlayLayout.Rect lineRect = lineRects.get(i);
            int valueX = lineRect.x() + font.width(line.label()) + 5;
            int valueWidth = lineRect.right() - valueX - 1;
            graphics.text(
                    font,
                    trim(line.label(), lineRect.width() - 2),
                    lineRect.x() + 1,
                    lineRect.y() + 1,
                    McUiPalette.INK_SECONDARY,
                    false);
            if (valueWidth > 2) {
                graphics.text(
                        font,
                        trim(line.value(), valueWidth),
                        valueX,
                        lineRect.y() + 1,
                        McUiPalette.PARCHMENT_TEXT,
                        false);
            }
        }

        boolean fieldUsesNotice = searchRect().height() <= 0 && (payMode || searchMode);
        drawNotice(graphics, now, panel, lines, visible, fieldUsesNotice, 0);
        drawSearchLine(graphics, panel);
        drawButtons(graphics, now, mouseX, mouseY, detail);
    }

    private TabOverlayLayout.Rect closeRect() {
        return detailFlow != null ? detailFlow.close() : layout.close();
    }

    private TabOverlayLayout.Rect backRect() {
        return detailFlow != null ? detailFlow.back() : layout.back();
    }

    private TabOverlayLayout.Rect searchRect() {
        return detailFlow != null ? detailFlow.search() : layout.search();
    }

    private TabOverlayLayout.Rect tradeRect() {
        return detailFlow != null ? detailFlow.trade() : layout.trade();
    }

    private TabOverlayLayout.Rect payRect() {
        return detailFlow != null ? detailFlow.pay() : layout.pay();
    }

    private TabOverlayLayout.Rect noticeRect() {
        return detailFlow != null ? detailFlow.notice() : layout.notice();
    }

    private void drawBack(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        TabOverlayLayout.Rect back = backRect();
        if (back.width() <= 0 || back.height() <= 0) {
            return;
        }
        boolean hovered = back.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(
                graphics,
                back.x(),
                back.y(),
                back.width(),
                back.height(),
                hovered,
                false,
                McUiPalette.ACCENT_NONE);
        String label = "← 一覧";
        int lx = back.x() + Math.max(1, (back.width() - font.width(label)) / 2);
        graphics.text(font, label, lx, back.y() + 2, McUiPalette.TEXT_PRIMARY, false);
    }

    private void drawNotice(
            GuiGraphicsExtractor graphics,
            long now,
            TabOverlayLayout.Rect panel,
            List<TabFieldText.Line> lines,
            int visible,
            boolean suppressed,
            int hiddenFields) {
        if (suppressed) {
            return;
        }
        TabOverlayLayout.Rect noticeRect = noticeRect();
        if (noticeRect.height() <= 0) {
            return;
        }
        String notice = state.notice(now);
        boolean isAlert = state.hasStickyNotice();
        if (payMode) {
            if (notice.isEmpty()) {
                notice = TabPayEntry.HINT;
                if (state.detail() != null && !state.detail().online()) {
                    notice = TabPayEntry.OFFLINE_NOTE + " / " + notice;
                }
            }
        } else if (searchMode) {
            if (notice.isEmpty()) {
                notice = "名前を入力してEnter（Altを離して入力 / Escで取消）";
            }
        } else if (notice.isEmpty() && state.detail() == null) {
            boolean hasTarget =
                    state.selectionId() != null
                            || state.hoverId() != null
                            || state.lookupId() != null
                            || pending;
            if (hasTarget) {
                long age = state.requestAge(now);
                notice =
                        (!pending && age >= 0L) || age > 6_000L
                                ? "取得できません（応答なし）。もう一度選ぶと再試行します"
                                : "照会中…";
            } else {
                notice = "行をホバーで詳細 / 検索は /";
            }
        } else if (notice.isEmpty() && hiddenFields > 0) {
            notice = "他 " + hiddenFields + " 項目（画面を広げると表示）";
        } else if (notice.isEmpty() && lines.size() > visible) {
            notice = "他 " + (lines.size() - visible) + " 項目（画面を広げると表示）";
        }
        if (notice.isEmpty()) {
            return;
        }
        int color;
        if (isAlert) {
            boolean isError =
                    notice.contains("できません")
                            || notice.contains("失敗")
                            || notice.contains("不正")
                            || notice.contains("REJECTED")
                            || notice.contains("ERROR")
                            || notice.contains("NOT_FOUND");
            color = isError ? McUiPalette.INK_RED : McUiPalette.INK_AMBER;
        } else {
            color = McUiPalette.TEXT_SECONDARY;
        }
        int fits = Math.max(1, Math.min(2, noticeRect.height() / TabOverlayLayout.LINE_HEIGHT));
        List<String> wrapped = wrapText(notice, noticeRect.width(), fits);
        for (int i = 0; i < wrapped.size(); i++) {
            graphics.text(
                    font,
                    wrapped.get(i),
                    noticeRect.x(),
                    noticeRect.y() + 1 + i * TabOverlayLayout.LINE_HEIGHT,
                    color,
                    false);
        }
    }

    private void drawSearchLine(GuiGraphicsExtractor graphics, TabOverlayLayout.Rect panel) {
        TabOverlayLayout.Rect searchRect = searchRect();
        boolean compactField = searchRect.height() <= 0 && (payMode || searchMode);
        if (compactField) {
            searchRect = noticeRect();
        }
        if (searchRect.height() <= 0) {
            return;
        }
        boolean active = payMode || searchMode;
        String text =
                payMode
                        ? TabPayEntry.PROMPT + payAmount + "_"
                        : searchMode
                                ? TabTextField.view(
                                                search.toString(),
                                                searchCursor,
                                                Math.max(0, searchRect.width() - 4),
                                                s -> font.width(s))
                                        .display()
                                : "オフライン検索（クリック / スラッシュ）";
        if (active) {
            McGuiChrome.drawDarkCounter(
                    graphics,
                    searchRect.x(),
                    searchRect.y(),
                    searchRect.width(),
                    searchRect.height());
            graphics.outline(
                    searchRect.x(),
                    searchRect.y(),
                    searchRect.width(),
                    searchRect.height(),
                    McUiPalette.CREATIVE_TAB_GOLD);
            graphics.text(
                    font,
                    trim(text, Math.max(0, searchRect.width() - 4)),
                    searchRect.x() + 2,
                    searchRect.y() + 1,
                    McUiPalette.DARK_GOLD,
                    true);
        } else {
            McGuiChrome.drawInsetWell(
                    graphics,
                    searchRect.x(),
                    searchRect.y(),
                    searchRect.width(),
                    searchRect.height(),
                    McUiPalette.CREAM_PARCHMENT_BG);
            graphics.text(
                    font,
                    trim(text, Math.max(0, searchRect.width() - 4)),
                    searchRect.x() + 2,
                    searchRect.y() + 1,
                    McUiPalette.INK_SECONDARY,
                    false);
        }
    }

    private void drawButtons(
            GuiGraphicsExtractor graphics,
            long now,
            int mouseX,
            int mouseY,
            TabDetail detail) {
        boolean tradeEnabled = tradeEnabled(detail, now);
        boolean hoveringTrade = tradeRect().contains(mouseX, mouseY);
        drawButton(
                graphics,
                tradeRect(),
                trim(TRADE_LABEL, tradeRect().width() - 6),
                tradeEnabled,
                hoveringTrade);

        TabTradeAction.PayEntry pay = state.payEntry();
        boolean payEnabled = pay.available() && !state.payInFlight(now);
        boolean hoveringPay = payRect().contains(mouseX, mouseY);
        drawButton(
                graphics,
                payRect(),
                trim(payMode ? TabPayEntry.CONFIRM_LABEL : pay.label(), payRect().width() - 6),
                payEnabled,
                hoveringPay);
    }

    private void drawButton(
            GuiGraphicsExtractor graphics,
            TabOverlayLayout.Rect rect,
            String label,
            boolean enabled,
            boolean hovered) {
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        McGuiChrome.drawStoneCard(
                graphics,
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                hovered,
                !enabled,
                McUiPalette.ACCENT_NONE);
        int textColor = enabled ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED;
        int tx = rect.x() + Math.max(1, (rect.width() - font.width(label)) / 2);
        int ty = rect.y() + Math.max(1, (rect.height() - 8) / 2);
        graphics.text(font, label, tx, ty, textColor, false);
    }

    private void drawClose(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        TabOverlayLayout.Rect close = closeRect();
        if (close.width() <= 0) {
            return;
        }
        boolean hovered = close.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(
                graphics,
                close.x(),
                close.y(),
                close.width(),
                close.height(),
                hovered,
                false,
                McUiPalette.ACCENT_NONE);
        int tx = close.x() + Math.max(1, (close.width() - font.width("x")) / 2);
        graphics.text(font, "x", tx, close.y() + 1, McUiPalette.TEXT_PRIMARY, false);
    }

    private boolean tradeEnabled(TabDetail detail, long now) {
        if (detail == null) {
            return false;
        }
        if (state.tradeInFlight(now)) {
            return false;
        }
        UUID selection = state.selectionId();
        if (selection == null || !selection.equals(detail.playerId())) {
            return false;
        }
        return TabTradeAction.validate(
                        detail,
                        state.viewerId(),
                        true,
                        true,
                        state.detailAge(now),
                        TabTradeAction.MAX_DETAIL_AGE_MS)
                .allowed();
    }

    private TabRowRect rowUnderCursor(double x, double y) {
        TabRowRect hit = TabOverlayLayout.hit(rows, x, y);
        if (hit != null) {
            return hit;
        }
        UUID hovered = state.hoverId();
        if (hovered == null) {
            return null;
        }
        TabRowRect row = findRow(hovered);
        if (row == null) {
            return null;
        }
        double distance = y < row.y() ? row.y() - y : y - (row.bottom() - 1);
        return distance <= row.height() ? row : null;
    }

    private void logRowsOnce(List<TabRowRect> bands) {
        if (rowsLogged) {
            return;
        }
        rowsLogged = true;
        try {
            StringBuilder text = new StringBuilder();
            int shown = Math.min(4, bands.size());
            for (int i = 0; i < shown; i++) {
                TabRowRect band = bands.get(i);
                if (i > 0) {
                    text.append(',');
                }
                text.append(band.y()).append('/').append(band.height());
            }
            LOG.info(
                    "TAB rows: n={} y/h={} textTop=+{} gui={}x{}",
                    bands.size(),
                    text,
                    TabRowLayout.TEXT_OFFSET_Y,
                    width,
                    height);
        } catch (Throwable ignored) {
            // logging must never affect rendering
        }
    }

    private void logClick(double x, double y, TabRowRect hit) {
        try {
            String target =
                    hit == null
                            ? "none"
                            : hit.id().toString().substring(0, 8)
                                    + "@y"
                                    + hit.y()
                                    + "/h"
                                    + hit.height();
            LOG.info(
                    "TAB click: x={} y={} row={} textY={} gui={}x{}",
                    (int) x,
                    (int) y,
                    target,
                    hit == null ? "-" : String.valueOf(hit.y() + TabRowLayout.TEXT_OFFSET_Y),
                    width,
                    height);
        } catch (Throwable ignored) {
            // logging must never affect the click
        }
    }

    private TabRowRect findRow(UUID id) {
        if (id == null) {
            return null;
        }
        for (TabRowRect row : rows) {
            if (row.id().equals(id)) {
                return row;
            }
        }
        return null;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        try {
            long now = System.currentTimeMillis();
            if (smallScreen && !detailMode) {
                if (event.button() == 0) {
                    TabRowRect hit = rowUnderCursor(event.x(), event.y());
                    logClick(event.x(), event.y(), hit);
                    if (hit != null) {
                        state.togglePin(hit.id(), hit.plainName(), now);
                        state.note("", now);
                        detailMode = true;
                        return true;
                    }
                }
                return event.button() == 1;
            }
            if (layout == null && detailFlow == null) {
                return false;
            }
            if (event.button() == 1) {
                state.unpin(now);
                return true;
            }
            if (event.button() != 0) {
                return false;
            }
            if (closeRect().contains(event.x(), event.y())) {
                onClose();
                return true;
            }
            if (backRect().contains(event.x(), event.y())) {
                backToList(now);
                return true;
            }
            if (searchRect().contains(event.x(), event.y())) {
                searchMode = true;
                payMode = false;
                payAmount = "";
                search.setLength(0);
                searchCursor = 0;
                return true;
            }
            if (tradeRect().contains(event.x(), event.y())) {
                startTrade(now);
                return true;
            }
            if (payRect().contains(event.x(), event.y())) {
                startOrSubmitPay(now);
                return true;
            }
            if (payMode) {
                return true;
            }
            TabRowRect hit = rowUnderCursor(event.x(), event.y());
            if (hit != null) {
                state.togglePin(hit.id(), hit.plainName(), now);
                return true;
            }
            if (layout != null && layout.panel().contains(event.x(), event.y())) {
                return true;
            }
            if (detailFlow != null && detailFlow.panel().contains(event.x(), event.y())) {
                return true;
            }
            if (state.pinnedId() != null) {
                state.unpin(now);
                return true;
            }
            return false;
        } catch (Throwable t) {
            fail("click", t);
            return true;
        }
    }

    private void backToList(long now) {
        detailMode = false;
        detailFlow = null;
        state.unpin(now);
        searchMode = false;
        payMode = false;
        search.setLength(0);
        searchCursor = 0;
        payAmount = "";
        state.clearLookup(now);
        state.note("", now);
    }

    private void openDetail(long now) {
        if (state.pinnedId() == null) {
            if (state.hoverId() == null) {
                state.note("行を選んでください", now);
                return;
            }
            state.pinHover(now);
        }
        detailMode = true;
        state.note("", now);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        try {
            long now = System.currentTimeMillis();
            if (smallScreen && !detailMode) {
                if (event.isEscape()) {
                    closeRequested = true;
                    return true;
                }
                if (event.isConfirmation()) {
                    openDetail(now);
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_SLASH) {
                    detailMode = true;
                    searchMode = true;
                    search.setLength(0);
                    searchCursor = 0;
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_DOWN || event.isCycleFocus()) {
                    cycleSelection(1);
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_UP) {
                    cycleSelection(-1);
                    return true;
                }
                return super.keyPressed(event);
            }
            if (smallScreen
                    && detailMode
                    && !payMode
                    && !searchMode
                    && event.key() == GLFW.GLFW_KEY_BACKSPACE) {
                backToList(now);
                return true;
            }
            if (payMode) {
                if (event.isEscape()) {
                    payMode = false;
                    payAmount = "";
                    return true;
                }
                if (event.isConfirmation()) {
                    startOrSubmitPay(now);
                    return true;
                }
                if (event.isPaste()) {
                    pasteIntoField(true);
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_BACKSPACE) {
                    payAmount = TabPayEntry.backspace(payAmount);
                    return true;
                }
                if (event.isCycleFocus()) {
                    return true;
                }
                return true;
            }
            if (searchMode) {
                if (event.isEscape()) {
                    searchMode = false;
                    search.setLength(0);
                    searchCursor = 0;
                    return true;
                }
                if (event.isConfirmation()) {
                    submitSearch();
                    return true;
                }
                if (event.isPaste()) {
                    pasteIntoField(false);
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_BACKSPACE) {
                    if (searchCursor > 0) {
                        search.deleteCharAt(searchCursor - 1);
                        searchCursor--;
                    }
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_DELETE) {
                    if (searchCursor < search.length()) {
                        search.deleteCharAt(searchCursor);
                    }
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_LEFT) {
                    searchCursor = Math.max(0, searchCursor - 1);
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_RIGHT) {
                    searchCursor = Math.min(search.length(), searchCursor + 1);
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_HOME) {
                    searchCursor = 0;
                    return true;
                }
                if (event.key() == GLFW.GLFW_KEY_END) {
                    searchCursor = search.length();
                    return true;
                }
                if (event.isCycleFocus()) {
                    return true;
                }
                return true;
            }
            if (event.isCycleFocus()) {
                cycleSelection(1);
                return true;
            }
            if (event.isEscape()) {
                closeRequested = true;
                return true;
            }
            if (event.key() == GLFW.GLFW_KEY_DOWN) {
                cycleSelection(1);
                return true;
            }
            if (event.key() == GLFW.GLFW_KEY_UP) {
                cycleSelection(-1);
                return true;
            }
            if (event.isConfirmation()) {
                startTrade(now);
                return true;
            }
            if (event.key() == GLFW.GLFW_KEY_SLASH) {
                searchMode = true;
                payMode = false;
                payAmount = "";
                search.setLength(0);
                searchCursor = 0;
                return true;
            }
            return super.keyPressed(event);
        } catch (Throwable t) {
            fail("key", t);
            return true;
        }
    }

    @Override
    public boolean keyReleased(KeyEvent event) {
        try {
            if (event.isEscape() && !payMode && !searchMode && !closeRequested) {
                closeRequested = true;
                return true;
            }
            return super.keyReleased(event);
        } catch (Throwable t) {
            return true;
        }
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        if (payMode) {
            payAmount = TabPayEntry.append(payAmount, (char) event.codepoint());
            return true;
        }
        if (!searchMode) {
            return false;
        }
        int cp = event.codepoint();
        if (cp <= Character.MAX_VALUE && TabTextField.allowed((char) cp)) {
            searchCursor =
                    TabTextField.insert(
                            search,
                            searchCursor,
                            String.valueOf((char) cp),
                            TabOverlayState.MAX_SEARCH_CHARS);
        }
        return true;
    }

    private void pasteIntoField(boolean amount) {
        try {
            if (minecraft == null || minecraft.getWindow() == null) {
                return;
            }
            String raw = GLFW.glfwGetClipboardString(minecraft.getWindow().handle());
            if (raw == null) {
                return;
            }
            String cleaned = raw.strip();
            if (amount) {
                for (int i = 0; i < cleaned.length(); i++) {
                    payAmount = TabPayEntry.append(payAmount, cleaned.charAt(i));
                }
                return;
            }
            searchCursor =
                    TabTextField.insert(
                            search,
                            searchCursor,
                            cleaned,
                            TabOverlayState.MAX_SEARCH_CHARS);
        } catch (Throwable t) {
            // Clipboard may be unavailable; typing still works.
        }
    }

    @Override
    public void removed() {
        try {
            TabOverlayController.state().close(System.currentTimeMillis());
        } catch (Throwable ignored) {
            // screen teardown must not throw
        }
        super.removed();
    }

    private void submitSearch() {
        long now = System.currentTimeMillis();
        String query = search.toString().strip();
        searchMode = false;
        search.setLength(0);
        searchCursor = 0;
        if (query.isEmpty()) {
            return;
        }
        state.search(query, now)
                .ifPresent(request -> TabOverlayController.send(minecraft, request));
    }

    private void startTrade(long now) {
        if (state.tradeInFlight(now)) {
            state.note("取引を開始しています（応答を待っています）", now);
            return;
        }
        TabOverlayState.TradeAttempt attempt = state.tradeAttempt(now);
        if (attempt.sent()) {
            state.note(attempt.message(), now);
            TabOverlayController.send(minecraft, attempt.request());
        } else if (attempt.message() != null) {
            state.note(attempt.message(), now);
        }
    }

    /**
     * "送金画面へ" opens the amount field and sends {@code FGT1|pay|<nonce>|<uuid>|<amount>} over
     * {@code fugu:tab_c2s}. The server's {@code PayService} creates the intent, waits 3 seconds,
     * and opens its final confirmation GUI.
     */
    private void startOrSubmitPay(long now) {
        if (!TabNetworking.canSend()) {
            state.setPayCommandAvailable(false);
            payMode = false;
            payAmount = "";
            state.note(TabPayEntry.UNAVAILABLE_NOTE, now);
            return;
        }
        TabTradeAction.PayEntry pay = state.payEntry();
        if (!pay.available()) {
            state.note(TabTradeAction.payReasonText(pay.reason()), now);
            return;
        }
        if (!payMode) {
            payMode = true;
            payAmount = "";
            searchMode = false;
            search.setLength(0);
            searchCursor = 0;
            state.note("", now);
            return;
        }
        TabOverlayState.PayAttempt attempt = state.payAttempt(payAmount, now);
        if (!attempt.sent()) {
            state.note(attempt.message(), now);
            return;
        }
        if (!TabOverlayController.sendPay(minecraft, attempt.request())) {
            state.setPayCommandAvailable(TabNetworking.canSend());
            state.failPaySend(TabPayEntry.UNAVAILABLE_NOTE, now);
            payMode = false;
            payAmount = "";
            return;
        }
        state.note(attempt.message(), now);
        payMode = false;
        payAmount = "";
    }

    private void cycleSelection(int delta) {
        if (rows.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        UUID current = state.selectionId();
        int index = 0;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).id().equals(current)) {
                index = i;
                break;
            }
        }
        int size = rows.size();
        TabRowRect next = rows.get(Math.floorMod(index + delta, size));
        if (next.id().equals(state.pinnedId())) {
            return;
        }
        state.togglePin(next.id(), next.plainName(), now);
    }

    private void fail(String stage, Throwable t) {
        if (!failureLogged) {
            failureLogged = true;
            LOG.warn("TAB overlay {} failed: {}", stage, t.getClass().getSimpleName());
        }
        failed = true;
    }

    private String trim(String value, int maxWidth) {
        if (value == null || maxWidth <= 0) {
            return "";
        }
        if (font.width(value) <= maxWidth) {
            return value;
        }
        int ellipsis = font.width("…");
        int cut = Math.max(0, maxWidth - ellipsis);
        String head = cut <= 0 ? "" : font.plainSubstrByWidth(value, cut);
        return head + "…";
    }
}

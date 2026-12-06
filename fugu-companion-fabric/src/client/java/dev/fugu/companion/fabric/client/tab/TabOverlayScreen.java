package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.tab.TabDetail;
import dev.fugu.companion.client.tab.TabDetailFlow;
import dev.fugu.companion.client.tab.TabFieldText;
import dev.fugu.companion.client.tab.TabOverlayLayout;
import dev.fugu.companion.client.tab.TabOverlayState;
import dev.fugu.companion.client.tab.TabPayEntry;
import dev.fugu.companion.client.tab.TabRowLayout;
import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.client.tab.TabTextField;
import dev.fugu.companion.client.tab.TabTradeAction;
import dev.fugu.companion.client.tab.TabStatusStyle;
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
 * Alt-hold player list. Redraws the server-side TAB (same rows, same seed text) and adds a stone-grey
 * detail panel fed only by the server's masked FGT1 detail.
 *
 * <p>Render rules: no network/DB/file work; the Screen framework extracts the background (including
 * the configured blur) once per frame, so this screen never calls {@code extractBackground};
 * exceptions are caught and the screen closes on the next tick instead of taking the game down. The
 * OS cursor is used; no avatar cursor and no second HUD are drawn.
 */
public final class TabOverlayScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final int PANEL_BG = 0xF01E1E1E;
    private static final int PANEL_BORDER = 0xFF9A9A9A;
    private static final int PANEL_TITLE_BG = 0xFF4A4A4A;
    private static final int TEXT = 0xFFE6E6E6;
    private static final int LABEL = 0xFFA8A8A8;
    private static final int MUTED = 0xFF808080;
    private static final int GOLD = 0xFFFFD24A;
    private static final int BUTTON_BG = 0xFF5A5A5A;
    private static final int BUTTON_BG_HOVER = 0xFF6E6E6E;
    private static final int BUTTON_BORDER = 0xFFB4B4B4;
    private static final int DISABLED_BG = 0xFF333333;
    private static final int DISABLED_BORDER = 0xFF5A5A5A;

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
     * This is based on the actual window pixels, so 960x540/1280x720 keep the inline panel.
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
                // List view: hover only selects. Do not spend a detail request until the player
                // explicitly opens the detail view.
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
                        0xFFFFAAAA);
            } catch (Throwable ignored) {
                // leaving the frame is what freezes the window
            }
        }
    }

    private void paint(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        long now = System.currentTimeMillis();
        // The Screen framework (extractRenderStateWithTooltipAndSubtitles) extracts the background,
        // including the configured blur, exactly once before extractRenderState. Calling
        // extractBackground here too would throw "Can only blur once per frame" at the default
        // menuBackgroundBlurriness. Do not add it back.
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
            // Online vanilla rows are captured at the text x; convert to the cell origin once so
            // drawing, hover and the outline all use the same rectangle (and the single face).
            boolean vanillaFace =
                    minecraft != null
                            && minecraft.getConnection() != null
                            && minecraft.getConnection().onlineMode();
            List<TabRowRect> cells = new ArrayList<>(captured.size());
            for (TabRowRect row : captured) {
                cells.add(TabRowLayout.cellRect(row, vanillaFace));
            }
            // One band per row, with the height taken from the real row pitch. Drawing and hit
            // testing both use these bands, so a painted row and its clickable band cannot differ.
            rows.addAll(TabRowLayout.normalizeBands(cells));
            logRowsOnce(rows);
            drawCustomRows(graphics);
            boolean overPanel =
                    !smallScreen && layout != null && layout.panel().contains(mouseX, mouseY);
            TabRowRect hit = TabOverlayLayout.hit(rows, mouseX, mouseY);
            if (payMode || searchMode || state.isLookupActive()) {
                // Freeze the target while typing or while an offline lookup is pending/displayed.
            } else if (overPanel) {
                // Keep the current hover so the trade button stays usable while the cursor is on
                // the panel.
            } else if (hit != null) {
                state.hoverRow(hit.id(), hit.plainName(), now);
            } else {
                state.clearHover(now);
            }
            if (hit != null && !overPanel && !hit.id().equals(state.pinnedId())) {
                graphics.outline(hit.x(), hit.y(), hit.width(), hit.height(), 0x80FFFFFF);
            }
            TabRowRect pinned = findRow(state.pinnedId());
            if (pinned != null) {
                graphics.outline(pinned.x(), pinned.y(), pinned.width(), pinned.height(), GOLD);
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
            y = Math.min(
                    height - 12,
                    list.bottom() + TabOverlayLayout.FOOTER_RESERVE + 4);
        }
        String text = trim(hint, width - 16);
        graphics.centeredText(font, Component.literal(text), width / 2, y, MUTED);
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
     * server row's remainder (name/class/Jobs/coords) at the same left edge. The vanilla row is
     * covered first so only one text/face is visible. Header/footer stay as drawn by the overlay.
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
        // The captured rect now starts at the row cell: face slot, then text.
        //
        // Column widths are computed once per column cell from the widest want of that column, so
        // every row keeps the same left edges even though the widths come from the real text.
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
                                                ? font.width(bracket(columns.combatClass().text())) + 4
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
                                                ? font.width(bracket(columns.coordinates().text())) + 4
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
                    TabRowLayout.columns(textX, cellMaxX(textX, bracketWidth, rows), want[0], want[1], want[2], want[3]));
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

    /** One parsed row waiting to be drawn; parsed once so all rows can share column widths. */
    private record PreparedRow(
            TabRowRect row,
            PlayerInfo info,
            Component display,
            TabRowText.Parsed parsed,
            TabRowColumns.Columns columns,
            int cellX) {}

    /** Right edge of the cell that starts at {@code cellX}, clamped to the screen. */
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
        // Two passes: alpha 0xF0 alone would leave a faint ghost of the vanilla text.
        graphics.fill(cellX, row.y(), cellRight, row.y() + rowHeight, 0xF0101010);
        graphics.fill(cellX, row.y(), cellRight, row.y() + rowHeight, 0xF0101010);
        drawFace(graphics, preparedRow.info(), TabRowLayout.faceX(cellX), row.y());

        int bracketX = TabRowLayout.bracketX(cellX);
        int textX = TabRowLayout.textX(cellX, bracketWidth);
        // Never draw past the screen: a vanilla cell can be wider than the visible panel.
        int maxX = Math.min(cellRight, width) - 2;
        TabRowText.Parsed parsed = preparedRow.parsed();
        if (parsed.ok()) {
            TabStatusStyle.Style status = TabStatusStyle.fromLabel(parsed.statusLabel());
            int labelWidth = font.width(status.label());
            graphics.text(
                    font,
                    Component.literal("["),
                    bracketX,
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    status.bracketColor());
            graphics.text(
                    font,
                    Component.literal(status.label()),
                    TabStatusStyle.labelX(bracketX, left, inner, labelWidth),
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    status.color());
            graphics.text(
                    font,
                    Component.literal("]"),
                    TabStatusStyle.bracketRightX(bracketX, left, inner),
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    status.bracketColor());
            TabRowColumns.Columns columns = preparedRow.columns();
            // Only the complete shape is drawn in fixed columns; otherwise every character of the
            // server text is kept and drawn in order (nothing is dropped).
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
                        TEXT);
                String coords = columns.coordinates().text();
                if (font.width(bracket(coords)) > cols.coordsWidth()) {
                    // Keep the numbers: drop only the world name before the ellipsis.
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
                        LABEL);
                drawColumnText(
                        graphics,
                        columns.jobs().text(),
                        cols.jobsX(),
                        cols.jobsWidth(),
                        row.y() + TabRowLayout.TEXT_OFFSET_Y,
                        columns.jobs().bracketed(),
                        LABEL);
                drawColumnText(
                        graphics,
                        coords,
                        cols.coordsX(),
                        cols.coordsWidth(),
                        row.y() + TabRowLayout.TEXT_OFFSET_Y,
                        columns.coordinates().bracketed(),
                        LABEL);
            } else {
                drawRemainder(graphics, parsed.remainder(), textX, maxX, row.y() + TabRowLayout.TEXT_OFFSET_Y);
            }
        } else {
            String text = preparedRow.display() == null ? "" : preparedRow.display().getString();
            String cut = font.plainSubstrByWidth(text, Math.max(0, maxX - textX - 4));
            graphics.text(
                    font,
                    Component.literal(cut + (cut.length() < text.length() ? "…" : "")),
                    textX,
                    row.y() + TabRowLayout.TEXT_OFFSET_Y,
                    0xFFFFFFFF);
        }
    }

    /** Column widths measured from the actual cell text, so the coordinates keep their space. */
    private static String bracket(String value) {
        return "[" + value + "]";
    }

    /** Draws every remaining segment in order, truncating only at the cell edge. */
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
            int width = font.width(text);
            if (width <= space) {
                graphics.text(font, segment.component(), x, y, TEXT);
                x += width;
            } else {
                String cut = font.plainSubstrByWidth(text, Math.max(0, space - 4));
                graphics.text(font, Component.literal(cut + "…"), x, y, TEXT);
                return;
            }
        }
    }

    /**
     * One line per opened screen: the exact text TAB sent for a row. R3 showed Jobs/coords missing
     * while the server row had them, so the next real-machine round must be able to see the shape
     * (colour codes, separators) without guessing. Only the row text is logged, never a message,
     * a key or a value that is not already on screen.
     */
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

    /** One field cell; the bracket chars are dim so class/Jobs/coords do not shout. */
    private void drawColumnText(
            GuiGraphicsExtractor graphics,
            String value,
            int x,
            int width,
            int y,
            boolean bracketed,
            int color) {
        if (value == null || value.isEmpty() || width <= 0) {
            return;
        }
        String text;
        if (bracketed) {
            int inner = width - font.width("[") - font.width("]");
            if (inner <= 0) {
                return;
            }
            text = "[" + trim(value, inner) + "]";
        } else {
            text = trim(value, width);
        }
        graphics.text(font, Component.literal(text), x, y, color);
    }

    /** A missing/loading skin must not hide the row or throw. */
    private void drawFace(
            GuiGraphicsExtractor graphics, PlayerInfo info, int x, int y) {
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

    /** Draw-only fallback: names only, no hover detail, no requests. */
    private void drawFallbackList(GuiGraphicsExtractor graphics) {
        int count = 0;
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
        count = Math.max(1, names.size());
        TabOverlayLayout.Rect box = TabOverlayLayout.fallbackList(width, height, count);
        graphics.fill(box.x(), box.y(), box.right(), box.bottom(), 0x80101010);
        graphics.outline(box.x(), box.y(), box.width(), box.height(), PANEL_BORDER);
        graphics.centeredText(
                font, Component.literal("プレイヤー一覧（簡易表示）"), (box.x() + box.right()) / 2, box.y() + 4, TEXT);
        int y = box.y() + 16;
        for (String name : names) {
            if (y + 9 > box.bottom() - 12) {
                break;
            }
            graphics.text(font, Component.literal(name), box.x() + 8, y, TEXT);
            y += 10;
        }
        graphics.centeredText(
                font,
                Component.literal("サーバーTABを再描画できません。詳細は取得しません"),
                (box.x() + box.right()) / 2,
                box.bottom() - 11,
                MUTED);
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
        int width = TabOverlayLayout.detailWidth(this.width);
        int innerWidth = Math.max(0, width - TabOverlayLayout.PAD * 2);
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

    /** Wraps each value with the real font width; long Japanese/UUID/coords/money get 2+ lines. */
    private List<TabDetailFlow.Entry> wrapLines(
            List<TabFieldText.Line> lines, int valueWidth, boolean stacked) {
        List<TabDetailFlow.Entry> entries = new ArrayList<>(lines.size());
        int width = Math.max(8, valueWidth);
        for (TabFieldText.Line line : lines) {
            List<String> wrapped = new ArrayList<>();
            String remaining = line.value() == null ? "" : line.value();
            try {
                while (!remaining.isEmpty() && wrapped.size() < 8) {
                    String chunk = font.plainSubstrByWidth(remaining, width);
                    if (chunk.isEmpty()) {
                        break;
                    }
                    wrapped.add(chunk);
                    remaining = remaining.substring(chunk.length());
                }
                if (!remaining.isEmpty() && !wrapped.isEmpty()) {
                    int last = wrapped.size() - 1;
                    wrapped.set(last, trim(wrapped.get(last) + "…", width));
                }
            } catch (Throwable ignored) {
                wrapped.clear();
                wrapped.add(line.value());
            }
            if (wrapped.isEmpty()) {
                wrapped.add("");
            }
            entries.add(new TabDetailFlow.Entry(line.label(), wrapped));
        }
        return entries;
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
        graphics.fill(panel.x(), panel.y(), panel.right(), panel.bottom(), PANEL_BG);
        graphics.outline(panel.x(), panel.y(), panel.width(), panel.height(), PANEL_BORDER);
        graphics.fill(
                panel.x() + 1,
                panel.y() + 1,
                panel.right() - 1,
                panel.y() + TabOverlayLayout.TITLE_HEIGHT,
                PANEL_TITLE_BG);

        drawBack(graphics, mouseX, mouseY);
        int titleX = flow.back().height() > 0
                ? flow.back().right() + 5
                : panel.x() + TabOverlayLayout.PAD;
        String title =
                detail != null
                        ? detail.name()
                        : state.pinnedId() != null
                                ? "照会中…"
                                : state.isLookupActive() ? "照会中…" : "プレイヤー詳細";
        int titleWidth =
                panel.right() - TabOverlayLayout.PAD - TabOverlayLayout.CLOSE_SIZE - 4 - titleX;
        graphics.text(
                font,
                Component.literal(trim(title, Math.max(0, titleWidth))),
                titleX,
                panel.y() + 3,
                TEXT);
        if (detail != null) {
            String status = detail.online() ? "オンライン" : "オフライン";
            int statusColor = detail.online() ? 0xFF7FE07F : 0xFFB0B0B0;
            int statusWidth = font.width(status);
            int statusX = panel.right() - TabOverlayLayout.PAD - statusWidth;
            if (statusX > titleX + font.width(title) + 4) {
                graphics.text(font, Component.literal(status), statusX, panel.y() + 3, statusColor);
            }
        }
        drawClose(graphics, mouseX, mouseY);

        int labelMax = stacked ? flow.content().width() : Math.max(0, labelWidth - 2);
        for (TabDetailFlow.Row row : body.rows()) {
            TabDetailFlow.Entry entry = row.entry();
            graphics.text(
                    font,
                    Component.literal(trim(entry.label(), labelMax)),
                    flow.content().x(),
                    row.labelY() + 1,
                    LABEL);
            int valueX = flow.content().x() + (stacked ? 6 : labelWidth + 4);
            for (int i = 0; i < entry.valueLines().size(); i++) {
                String value = trim(
                        entry.valueLines().get(i),
                        Math.max(0, flow.content().right() - valueX));
                if (!value.isEmpty()) {
                    graphics.text(
                            font,
                            Component.literal(value),
                            valueX,
                            row.valueY() + 1 + i * TabDetailFlow.LINE,
                            TEXT);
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
        graphics.fill(panel.x(), panel.y(), panel.right(), panel.bottom(), PANEL_BG);
        graphics.outline(panel.x(), panel.y(), panel.width(), panel.height(), PANEL_BORDER);
        graphics.fill(
                panel.x() + 1,
                panel.y() + 1,
                panel.right() - 1,
                panel.y() + TabOverlayLayout.TITLE_HEIGHT,
                PANEL_TITLE_BG);

        TabOverlayLayout.Rect back = backRect();
        int titleX = panel.x() + TabOverlayLayout.PAD;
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
        int titleWidth = panel.right() - TabOverlayLayout.PAD - TabOverlayLayout.CLOSE_SIZE - 4 - titleX;
        graphics.text(
                font,
                Component.literal(trim(title, Math.max(0, titleWidth))),
                titleX,
                panel.y() + 3,
                TEXT);
        if (detail != null) {
            String status = detail.online() ? "オンライン" : "オフライン";
            int statusColor = detail.online() ? 0xFF7FE07F : 0xFFB0B0B0;
            int statusWidth = font.width(status);
            int statusX = panel.right() - TabOverlayLayout.PAD - statusWidth;
            if (statusX > titleX + font.width(title) + 4) {
                graphics.text(font, Component.literal(status), statusX, panel.y() + 3, statusColor);
            }
        }
        drawClose(graphics, mouseX, mouseY);

        int visible = Math.min(layout.visibleLines(), lines.size());
        List<TabOverlayLayout.Rect> lineRects = layout.lines();
        for (int i = 0; i < visible && i < lineRects.size(); i++) {
            TabFieldText.Line line = lines.get(i);
            TabOverlayLayout.Rect lineRect = lineRects.get(i);
            int valueX = lineRect.x() + font.width(line.label()) + 5;
            int valueWidth = lineRect.right() - valueX;
            graphics.text(
                    font,
                    Component.literal(trim(line.label(), lineRect.width())),
                    lineRect.x(),
                    lineRect.y() + 1,
                    LABEL);
            if (valueWidth > 2) {
                graphics.text(
                        font,
                        Component.literal(trim(line.value(), valueWidth)),
                        valueX,
                        lineRect.y() + 1,
                        TEXT);
            }
        }

        boolean fieldUsesNotice =
                searchRect().height() <= 0 && (payMode || searchMode);
        drawNotice(graphics, now, panel, lines, visible, fieldUsesNotice, 0);
        drawSearchLine(graphics, panel);
        drawButtons(graphics, now, mouseX, mouseY, detail);
    }

    /** Rect accessors: the inline panel and the small-screen flow never mix. */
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
        graphics.fill(
                back.x(),
                back.y(),
                back.right(),
                back.bottom(),
                hovered ? BUTTON_BG_HOVER : BUTTON_BG);
        graphics.outline(back.x(), back.y(), back.width(), back.height(), BUTTON_BORDER);
        graphics.centeredText(
                font,
                Component.literal("← 一覧"),
                (back.x() + back.right()) / 2,
                back.y() + 2,
                TEXT);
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
        var wrapped = font.split(Component.literal(notice), noticeRect.width());
        int fits = Math.max(1, Math.min(2, noticeRect.height() / TabOverlayLayout.LINE_HEIGHT));
        int shownLines = Math.min(fits, wrapped.size());
        for (int i = 0; i < shownLines; i++) {
            graphics.text(
                    font,
                    wrapped.get(i),
                    noticeRect.x(),
                    noticeRect.y() + 1 + i * TabOverlayLayout.LINE_HEIGHT,
                    MUTED);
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
        String text =
                payMode
                        ? TabPayEntry.PROMPT + payAmount + "_"
                        : searchMode
                                ? TabTextField.view(
                                                search.toString(),
                                                searchCursor,
                                                Math.max(0, searchRect.width()),
                                                s -> font.width(s))
                                        .display()
                                : "オフライン検索（クリック / スラッシュ）";
        int color = payMode || searchMode ? GOLD : MUTED;
        graphics.text(
                font,
                Component.literal(trim(text, searchRect.width())),
                searchRect.x(),
                searchRect.y() + 1,
                color);
        if (searchMode || payMode) {
            graphics.outline(
                    searchRect.x(), searchRect.y(), searchRect.width(), searchRect.height(), GOLD);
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
        boolean hoveringPay = payRect().contains(mouseX, mouseY);
        drawButton(
                graphics,
                payRect(),
                trim(payMode ? TabPayEntry.CONFIRM_LABEL : pay.label(), payRect().width() - 6),
                pay.available(),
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
        graphics.fill(
                rect.x(),
                rect.y(),
                rect.right(),
                rect.bottom(),
                enabled ? (hovered ? BUTTON_BG_HOVER : BUTTON_BG) : DISABLED_BG);
        graphics.outline(
                rect.x(),
                rect.y(),
                rect.width(),
                rect.height(),
                enabled ? BUTTON_BORDER : DISABLED_BORDER);
        graphics.centeredText(
                font,
                Component.literal(label),
                (rect.x() + rect.right()) / 2,
                rect.y() + (rect.height() - 8) / 2,
                enabled ? TEXT : MUTED);
    }

    private void drawClose(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        TabOverlayLayout.Rect close = closeRect();
        if (close.width() <= 0) {
            return;
        }
        boolean hovered = close.contains(mouseX, mouseY);
        graphics.fill(
                close.x(),
                close.y(),
                close.right(),
                close.bottom(),
                hovered ? BUTTON_BG_HOVER : BUTTON_BG);
        graphics.outline(close.x(), close.y(), close.width(), close.height(), BUTTON_BORDER);
        graphics.centeredText(
                font,
                Component.literal("x"),
                (close.x() + close.right()) / 2,
                close.y() + 2,
                TEXT);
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

    /**
     * The row the click means.
     *
     * <p>First the band under the event coordinates (with a 1-2px edge tolerance). If that misses,
     * fall back to the row the player actually sees highlighted: that is the only row a click can
     * visually refer to, and it removes the "clicked row 2, opened row 1" failure where the event
     * and the painted cursor disagree by a pixel or by a stale frame. The id always comes from the
     * captured row, never from an index.
     */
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
        // Only when the pointer is on the same visual band (or one row-height around it).
        double distance = y < row.y() ? row.y() - y : y - (row.bottom() - 1);
        return distance <= row.height() ? row : null;
    }

    /** One line per opened screen: the band tops/heights the click will use. */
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

    /** One line per click so the next round can confirm the resolved row without guessing. */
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
                // The recipient must not change while an amount is being entered.
                return true;
            }
            TabRowRect hit = rowUnderCursor(event.x(), event.y());
            if (hit != null) {
                state.togglePin(hit.id(), hit.plainName(), now);
                return true;
            }
            if (layout != null && layout.panel().contains(event.x(), event.y())) {
                // Clicks on the panel background are not row clicks, even when it overlaps rows.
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
        // The list view must not keep the pin: a pinned row freezes hover, so the highlight would
        // stay on the previous target and the "click what is highlighted" fallback could resolve
        // the old row. Unpin so hover follows the cursor again.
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
                // Do not call super here: the close runs from tick so a synthetic Esc cannot fall
                // through to the game menu in the same event.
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

    /** Ctrl+V: the custom field has no EditBox, so read the clipboard on the main thread. */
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
     * "送金画面へ" only opens an amount field and then sends the same {@code /pay <uuid> <amount>}
     * a player would type. The server creates the intent, waits 3 seconds and opens its own final
     * confirmation GUI; this screen never sends {@code /pay confirm}, never pays instantly, and
     * never reads balances or the account index.
     */
    private void startOrSubmitPay(long now) {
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
        java.util.Optional<String> command = state.payCommand(payAmount);
        if (command.isEmpty()) {
            state.note("金額を入力してください（数字と . のみ）", now);
            return;
        }
        TabOverlayController.sendRaw(minecraft, command.get());
        payMode = false;
        payAmount = "";
        // Close so the server's chat reply is visible; the final confirmation GUI opens 3 s later.
        onClose();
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
        if (value == null) {
            return "";
        }
        if (maxWidth <= 0) {
            return "";
        }
        if (font.width(value) <= maxWidth) {
            return value;
        }
        // The ellipsis is part of the budget: R4's `width - 4` plus a 6px "…" pushed the closing
        // bracket past the cell edge.
        int ellipsis = font.width("…");
        int cut = Math.max(0, maxWidth - ellipsis);
        String head = cut <= 0 ? "" : font.plainSubstrByWidth(value, cut);
        return head + "…";
    }
}

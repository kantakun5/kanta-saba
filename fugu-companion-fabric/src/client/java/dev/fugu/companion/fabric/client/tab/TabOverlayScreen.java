package dev.fugu.companion.fabric.client.tab;

import dev.fugu.companion.client.tab.TabDetail;
import dev.fugu.companion.client.tab.TabFieldText;
import dev.fugu.companion.client.tab.TabOverlayLayout;
import dev.fugu.companion.client.tab.TabOverlayState;
import dev.fugu.companion.client.tab.TabPayEntry;
import dev.fugu.companion.client.tab.TabRowRect;
import dev.fugu.companion.client.tab.TabStatusStyle;
import dev.fugu.companion.client.tab.TabTextField;
import dev.fugu.companion.client.tab.TabTradeAction;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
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
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Alt-hold unified MC UI v2 floating stone window combining the online player list, offline
 * search, server-authoritative masked player detail ({@code fugu:tab_s2c}), and trade actions
 * ({@code fugu:tab_c2s}). Phase 1 (B-215R): {@code /pay} does not exist yet, so the pay button
 * and pay input mode stay hidden/disabled and {@code FGT1|pay} is never sent.
 *
 * <p>Render contract (MC 26.2):
 * <ul>
 *   <li>{@link #extractBackground} draws {@link McGuiChrome#drawScreenBackdrop} once per frame;
 *       {@link #extractRenderState} never calls {@code extractBackground} or {@code
 *       drawScreenBackdrop}.
 *   <li>No network, file, or thread work in render; exceptions are caught and close the screen on
 *       the next tick.
 * </ul>
 */
public final class TabOverlayScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final String TITLE_LIST = "プレイヤー一覧";
    private static final String TITLE_DETAIL = "プレイヤー詳細";
    private static final String SEARCH_PLACEHOLDER = "「/」で名前・UUID検索（オフライン可）";
    private static final String TRADE_LABEL = "取引を開始";
    private static final String TRADE_TOOLTIP = "相手の画面も開きます";
    private static final String PAY_LABEL = "送金 (/pay)";
    private static final String PAY_CONFIRM_LABEL = "送金する";
    private static final String PAY_CANCEL_LABEL = "キャンセル";
    private static final String BACK_LABEL = "← 一覧";
    private static final String HINT_WIDE = "左Alt離して閉じる・クリックで固定・/で検索";
    private static final String HINT_NARROW_LIST = "左Alt離して閉じる・クリックで詳細・/で検索";
    private static final String HINT_NARROW_DETAIL = "Backspaceで一覧へ・左Alt離して閉じる";

    private record PlayerEntry(
            UUID id,
            String plainName,
            PlayerInfo info,
            TabStatusStyle.Style status,
            String subInfo) {}

    private record DetailRow(String label, List<String> valueLines) {}

    private final TabOverlayState state;
    private final List<TabRowRect> rows = new ArrayList<>();
    private TabOverlayLayout.UnifiedLayout layout;

    private boolean failed;
    private boolean failureLogged;
    private boolean rowFailureLogged;
    private boolean pending;
    private boolean searchMode;
    private boolean payMode;
    private boolean closeRequested;
    private boolean consumeNextEscapeRelease;
    private boolean detailMode;

    private int listScrollPx;
    private int detailScrollPx;
    private int lastListContentH;
    private int lastDetailContentH;
    private UUID lastDetailTargetId;

    private String payAmount = "";
    private final StringBuilder search = new StringBuilder();
    private int searchCursor;

    public TabOverlayScreen() {
        super(Component.literal(TITLE_LIST));
        this.state = TabOverlayController.state();
    }

    @Override
    protected void init() {
        super.init();
        if (!forceSinglePane() && width >= TabOverlayLayout.WIDE_MIN_WIDTH) {
            detailMode = false;
        }
    }

    private boolean forceSinglePane() {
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
     * While typing in search or pay amount mode, or while an offline lookup/sticky notice is
     * active, releasing Left Alt must not close the screen. Focus loss still closes immediately via
     * {@link TabOverlayController}.
     */
    public boolean keepsOpenOnAltRelease() {
        return payMode || searchMode || state.isLookupActive() || state.hasStickyNotice();
    }

    /** Snapshot of currently rendered player card rows (used by clientBot UI verification). */
    public List<TabRowRect> capturedRowsForBot() {
        return List.copyOf(rows);
    }

    /** Current computed unified layout (used by clientBot UI verification). */
    public TabOverlayLayout.UnifiedLayout layoutForBot() {
        return layout;
    }

    /**
     * Used by clientBot verification. Phase 1 (B-215R): {@code /pay} is unavailable, so the pay
     * amount input mode never opens; this only clears any stale pay input state.
     */
    public void enterPayModeForBot(String initialAmount) {
        payMode = false;
        payAmount = "";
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
                minecraft.gui.setScreen(null);
                return;
            }
            if (minecraft.options != null && minecraft.options.keyPlayerList.isDown()) {
                KeyMapping.releaseAll();
            }
            boolean narrow = forceSinglePane() || width < TabOverlayLayout.WIDE_MIN_WIDTH;
            if (!narrow) {
                detailMode = false;
            }
            long now = System.currentTimeMillis();
            pending = state.isPending(now);
            if (narrow && !detailMode) {
                return;
            }
            state.tick(now).ifPresent(request -> TabOverlayController.send(minecraft, request));
        } catch (Throwable t) {
            fail("tick", t);
        }
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(graphics, width, height);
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
                // never throw out of render
            }
        }
    }

    private void paint(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        long now = System.currentTimeMillis();
        List<PlayerEntry> players = collectOnlinePlayers();
        String noticeText = resolveNotice(now);
        boolean hasNotice = !noticeText.isEmpty();

        layout =
                TabOverlayLayout.computeUnified(
                        width, height, forceSinglePane(), detailMode, payMode, hasNotice);

        TabOverlayLayout.Rect win = layout.window();
        McGuiChrome.drawTexturedContainerPanel(
                graphics, win.x(), win.y(), win.width(), win.height());

        drawHeader(graphics, players.size(), mouseX, mouseY);
        drawFooter(graphics);

        if (layout.wide() && !layout.divider().isEmpty()) {
            McGuiChrome.drawDividerVertical(
                    graphics,
                    layout.divider().x(),
                    layout.divider().y(),
                    layout.divider().height());
        }

        rows.clear();
        if (!layout.leftPane().isEmpty()) {
            drawLeftPane(graphics, players, now, mouseX, mouseY);
        }

        List<Component> hoveredTooltip = null;
        if (!layout.rightPane().isEmpty()) {
            hoveredTooltip = drawRightPane(graphics, players, now, noticeText, mouseX, mouseY);
        }

        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
            graphics.setComponentTooltipForNextFrame(font, hoveredTooltip, mouseX, mouseY);
        }
    }

    private void drawHeader(
            GuiGraphicsExtractor graphics, int onlineCount, int mouseX, int mouseY) {
        TabOverlayLayout.Rect h = layout.header();
        McGuiChrome.drawWoodHeaderBar(
                graphics,
                h.x(),
                h.y(),
                h.width(),
                h.height(),
                McUiPalette.DEFAULT_TRADER_ACCENT);

        int textY = h.y() + Math.max(2, (h.height() - 8) / 2);
        int cursorX = h.x() + 9;

        if (!layout.backButton().isEmpty()) {
            drawStoneActionButton(
                    graphics,
                    layout.backButton(),
                    BACK_LABEL,
                    true,
                    layout.backButton().contains(mouseX, mouseY));
            cursorX = layout.backButton().right() + 6;
        }

        String title = layout.narrowDetailView() ? TITLE_DETAIL : TITLE_LIST;
        int rightLimit =
                layout.closeButton().isEmpty() ? h.right() - 4 : layout.closeButton().x() - 6;

        String countLabel = "オンライン " + onlineCount + "人";
        int pillW = font.width(countLabel) + 10;
        int titleW = font.width(title);
        boolean showPill = !layout.narrowDetailView() && (cursorX + titleW + 8 + pillW <= rightLimit);

        int titleMaxW = Math.max(16, (showPill ? rightLimit - pillW - 8 : rightLimit) - cursorX);
        String shownTitle = trim(title, titleMaxW);
        graphics.text(font, shownTitle, cursorX, textY, McUiPalette.WOOD_HEADER_TEXT, true);

        if (showPill) {
            int pillX = cursorX + font.width(shownTitle) + 8;
            int pillH = Math.min(12, Math.max(10, h.height() - 4));
            int pillY = h.y() + Math.max(1, (h.height() - pillH) / 2);
            McGuiChrome.drawDarkCounter(graphics, pillX, pillY, pillW, pillH);
            graphics.text(
                    font,
                    countLabel,
                    pillX + 5,
                    pillY + Math.max(1, (pillH - 8) / 2),
                    McUiPalette.DARK_GREEN,
                    true);
        }

        if (!layout.closeButton().isEmpty()) {
            TabOverlayLayout.Rect close = layout.closeButton();
            drawStoneActionButton(
                    graphics, close, "×", true, close.contains(mouseX, mouseY));
        }
    }

    private void drawFooter(GuiGraphicsExtractor graphics) {
        TabOverlayLayout.Rect f = layout.footer();
        if (f.isEmpty()) {
            return;
        }
        String hint =
                layout.wide()
                        ? HINT_WIDE
                        : (layout.narrowDetailView() ? HINT_NARROW_DETAIL : HINT_NARROW_LIST);
        String shown = trim(hint, f.width());
        graphics.text(
                font,
                shown,
                f.x(),
                f.y() + Math.max(0, (f.height() - 8) / 2),
                McUiPalette.INK_SECONDARY,
                false);
    }

    private void drawLeftPane(
            GuiGraphicsExtractor graphics,
            List<PlayerEntry> players,
            long now,
            int mouseX,
            int mouseY) {
        drawSearchBar(graphics);

        TabOverlayLayout.Rect well = layout.listWell();
        TabOverlayLayout.Rect vp = layout.listViewport();
        if (well.isEmpty()) {
            return;
        }
        McGuiChrome.drawInsetWell(
                graphics, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        if (vp.isEmpty()) {
            return;
        }

        lastListContentH = TabOverlayLayout.listContentHeight(players.size());
        listScrollPx = TabOverlayLayout.clampScroll(listScrollPx, lastListContentH, vp.height());
        boolean hasScrollbar = lastListContentH > vp.height();

        int statusInnerW = TabStatusStyle.innerWidth(font::width);
        boolean overViewport = vp.contains(mouseX, mouseY);
        PlayerEntry hoveredEntry = null;

        graphics.enableScissor(vp.x(), vp.y(), vp.right(), vp.bottom());
        try {
            if (players.isEmpty()) {
                String empty = trim("オンラインのプレイヤーはいません", Math.max(16, vp.width() - 8));
                int tx = vp.x() + Math.max(4, (vp.width() - font.width(empty)) / 2);
                int ty = vp.y() + Math.max(4, (vp.height() - 8) / 2);
                graphics.text(font, empty, tx, ty, McUiPalette.DARK_TEXT_PRIMARY, true);
            } else {
                for (int i = 0; i < players.size(); i++) {
                    PlayerEntry entry = players.get(i);
                    TabOverlayLayout.Rect card =
                            TabOverlayLayout.listRowRect(vp, i, listScrollPx, hasScrollbar);
                    if (card.bottom() <= vp.y() || card.y() >= vp.bottom()) {
                        continue;
                    }
                    int clipTop = Math.max(vp.y(), card.y());
                    int clipBottom = Math.min(vp.bottom(), card.bottom());
                    if (clipBottom > clipTop) {
                        rows.add(
                                new TabRowRect(
                                        entry.id(),
                                        entry.plainName(),
                                        entry.plainName(),
                                        card.x(),
                                        clipTop,
                                        card.width(),
                                        clipBottom - clipTop));
                    }
                    boolean hovered = overViewport && card.contains(mouseX, mouseY);
                    if (hovered) {
                        hoveredEntry = entry;
                    }
                    boolean pinned = entry.id().equals(state.pinnedId());
                    drawPlayerCard(graphics, entry, card, hovered, pinned, statusInnerW);
                }
            }
        } finally {
            graphics.disableScissor();
        }

        if (hasScrollbar) {
            drawScrollbar(
                    graphics,
                    layout.listScrollbar(),
                    lastListContentH,
                    vp.height(),
                    listScrollPx);
        }

        // Update hover target when not frozen by typing/lookup/right-pane interaction
        boolean overRightPane = !layout.rightPane().isEmpty() && layout.rightPane().contains(mouseX, mouseY);
        if (payMode || searchMode || state.isLookupActive()) {
            // Freeze target while typing or viewing an offline lookup.
        } else if (overRightPane) {
            // Keep current hover while cursor moves to detail buttons.
        } else if (hoveredEntry != null) {
            state.hoverRow(hoveredEntry.id(), hoveredEntry.plainName(), now);
        } else if (layout.wide()) {
            state.clearHover(now);
        }
    }

    private void drawSearchBar(GuiGraphicsExtractor graphics) {
        TabOverlayLayout.Rect bar = layout.searchBar();
        if (bar.isEmpty()) {
            return;
        }
        int textY = bar.y() + Math.max(1, (bar.height() - 8) / 2);
        int maxW = Math.max(8, bar.width() - 8);
        if (searchMode) {
            McGuiChrome.drawDarkCounter(graphics, bar.x(), bar.y(), bar.width(), bar.height());
            graphics.outline(
                    bar.x(), bar.y(), bar.width(), bar.height(), McUiPalette.CREATIVE_TAB_GOLD);
            String view =
                    TabTextField.view(search.toString(), searchCursor, maxW, font::width).display();
            graphics.text(font, trim(view, maxW), bar.x() + 4, textY, McUiPalette.DARK_GOLD, true);
        } else {
            McGuiChrome.drawInsetWell(
                    graphics,
                    bar.x(),
                    bar.y(),
                    bar.width(),
                    bar.height(),
                    McUiPalette.CREAM_PARCHMENT_BG);
            graphics.text(
                    font,
                    trim(SEARCH_PLACEHOLDER, maxW),
                    bar.x() + 4,
                    textY,
                    McUiPalette.INK_SECONDARY,
                    false);
        }
    }

    private void drawPlayerCard(
            GuiGraphicsExtractor graphics,
            PlayerEntry entry,
            TabOverlayLayout.Rect card,
            boolean hovered,
            boolean pinned,
            int statusInnerW) {
        McGuiChrome.drawStoneCard(
                graphics,
                card.x(),
                card.y(),
                card.width(),
                card.height(),
                hovered,
                false,
                pinned ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
        if (pinned) {
            graphics.outline(
                    card.x(), card.y(), card.width(), card.height(), McUiPalette.CREATIVE_TAB_GOLD);
        }

        int faceSize = 12;
        int faceX = card.x() + (pinned ? 6 : 4);
        int faceY = card.y() + Math.max(1, (card.height() - faceSize) / 2);
        drawFace(graphics, entry.info(), faceX, faceY, faceSize);

        // Row 1: fixed-width non-neon status badge + player name
        int contentX = faceX + faceSize + 4;
        int badgeW = Math.min(statusInnerW, Math.max(24, card.width() / 3));
        // 11px counter: 1px frame + 1px gap + 8px text + 1px frame. The badge occupies
        // card.y()+1..+11, so it ends just above Row 2 text starting at card.y()+12.
        int badgeH = 11;
        int badgeY = card.y() + 1;
        McGuiChrome.drawDarkCounter(graphics, contentX, badgeY, badgeW, badgeH);
        String statusText = trim(entry.status().label(), Math.max(4, badgeW - 4));
        int statusX = contentX + Math.max(2, (badgeW - font.width(statusText)) / 2);
        graphics.text(font, statusText, statusX, badgeY + 2, entry.status().color(), true);

        int nameX = contentX + badgeW + 4;
        int nameMaxW = Math.max(8, card.right() - 4 - nameX);
        graphics.text(
                font,
                trim(entry.plainName(), nameMaxW),
                nameX,
                card.y() + 3,
                McUiPalette.TEXT_PRIMARY,
                false);

        // Row 2: compact sub-info (combat class / Jobs / public coordinates)
        if (!entry.subInfo().isEmpty()) {
            int subMaxW = Math.max(8, card.right() - 4 - contentX);
            graphics.text(
                    font,
                    trim(entry.subInfo(), subMaxW),
                    contentX,
                    card.y() + 12,
                    McUiPalette.INK_SECONDARY,
                    false);
        }
    }

    private List<Component> drawRightPane(
            GuiGraphicsExtractor graphics,
            List<PlayerEntry> players,
            long now,
            String noticeText,
            int mouseX,
            int mouseY) {
        TabDetail detail = state.detail();
        UUID targetId = detail != null ? detail.playerId() : state.selectionId();
        if (targetId != null && !targetId.equals(lastDetailTargetId)) {
            lastDetailTargetId = targetId;
            detailScrollPx = 0;
        } else if (targetId == null && lastDetailTargetId != null) {
            lastDetailTargetId = null;
            detailScrollPx = 0;
        }

        drawDetailHeaderCard(graphics, players, detail);
        drawDetailParchment(graphics, detail, now);
        if (!layout.noticeBanner().isEmpty() && !noticeText.isEmpty()) {
            drawNoticeBanner(graphics, noticeText);
        }
        return drawActionBand(graphics, detail, now, mouseX, mouseY);
    }

    private void drawDetailHeaderCard(
            GuiGraphicsExtractor graphics, List<PlayerEntry> players, TabDetail detail) {
        TabOverlayLayout.Rect dh = layout.detailHeader();
        if (dh.isEmpty()) {
            return;
        }
        boolean pinned = state.pinnedId() != null;
        McGuiChrome.drawStoneCard(
                graphics,
                dh.x(),
                dh.y(),
                dh.width(),
                dh.height(),
                false,
                false,
                pinned ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);

        int faceSize = 16;
        int faceX = dh.x() + (pinned ? 6 : 5);
        int faceY = dh.y() + Math.max(1, (dh.height() - faceSize) / 2);
        PlayerInfo faceInfo = findPlayerInfo(players, detail != null ? detail.playerId() : state.selectionId());
        if (faceInfo != null) {
            drawFace(graphics, faceInfo, faceX, faceY, faceSize);
        } else {
            McGuiChrome.drawInsetWell(graphics, faceX, faceY, faceSize, faceSize, McUiPalette.WELL_BG);
        }

        int rightLimit = dh.right() - 5;
        if (detail != null) {
            String pillText = detail.online() ? "オンライン" : "オフライン";
            int pillColor = detail.online() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_TEXT_MUTED;
            int pillW = font.width(pillText) + 8;
            int pillH = 11;
            int pillX = rightLimit - pillW;
            int pillY = dh.y() + 3;
            if (pillX > faceX + faceSize + 24) {
                McGuiChrome.drawDarkCounter(graphics, pillX, pillY, pillW, pillH);
                graphics.text(font, pillText, pillX + 4, pillY + 2, pillColor, true);
                rightLimit = pillX - 4;
            }
        }

        int textX = faceX + faceSize + 5;
        int nameMaxW = Math.max(12, rightLimit - textX);
        String nameText;
        int nameColor = McUiPalette.TEXT_PRIMARY;
        if (detail != null) {
            nameText = detail.name();
        } else if (state.pinnedId() != null || state.isLookupActive() || pending) {
            nameText = "照会中…";
            nameColor = McUiPalette.TEXT_TITLE;
        } else {
            nameText = "プレイヤーを選択";
            nameColor = McUiPalette.TEXT_TITLE;
        }
        graphics.text(font, trim(nameText, nameMaxW), textX, dh.y() + 4, nameColor, false);

        String subStatus =
                pinned
                        ? "固定中"
                        : (state.isLookupActive()
                                ? "オフライン検索"
                                : (detail != null ? "ホバー表示（クリックで固定）" : "左の一覧から選択"));
        int subColor = pinned ? McUiPalette.INK_AMBER : McUiPalette.INK_SECONDARY;
        int subMaxW = Math.max(12, dh.right() - 5 - textX);
        graphics.text(font, trim(subStatus, subMaxW), textX, dh.y() + 14, subColor, false);
    }

    private void drawDetailParchment(
            GuiGraphicsExtractor graphics, TabDetail detail, long now) {
        TabOverlayLayout.Rect dp = layout.detailParchment();
        TabOverlayLayout.Rect dv = layout.detailViewport();
        if (dp.isEmpty()) {
            return;
        }
        McGuiChrome.drawParchmentSpeechBox(
                graphics, dp.x(), dp.y(), dp.width(), dp.height(), 0, false, false);
        if (dv.isEmpty()) {
            return;
        }

        List<TabFieldText.Line> lines = state.lines(now);
        if (detail == null) {
            lastDetailContentH = 0;
            detailScrollPx = 0;
            boolean hasTarget =
                    state.selectionId() != null
                            || state.hoverId() != null
                            || state.lookupId() != null
                            || pending;
            String msg;
            int color;
            if (hasTarget) {
                long age = state.requestAge(now);
                msg =
                        (!pending && age >= 0L) || age > 6_000L
                                ? "取得できません（応答なし）。もう一度選ぶと再試行します"
                                : "サーバーから詳細を照会しています…";
                color = McUiPalette.PARCHMENT_THINKING;
            } else {
                msg = "プレイヤーを選ぶと状態・職業・現在地・所持金などの詳細が表示されます。";
                color = McUiPalette.INK_SECONDARY;
            }
            List<String> wrapped = wrapText(msg, dv.width(), 4);
            int y = dv.y() + 2;
            for (String s : wrapped) {
                if (y + 9 > dv.bottom()) {
                    break;
                }
                graphics.text(font, s, dv.x(), y, color, false);
                y += TabOverlayLayout.DETAIL_LINE_HEIGHT;
            }
            return;
        }

        // First measure with full width; if scrolling is needed, re-wrap reserving scrollbar width
        int labelColW = computeLabelWidth(lines, dv.width());
        int fullValueW = Math.max(24, dv.width() - labelColW - 6);
        List<DetailRow> measured = buildDetailRows(lines, fullValueW);
        int totalH = measureDetailHeight(measured);
        boolean hasScrollbar = totalH > dv.height();
        if (hasScrollbar) {
            int narrowWidth = Math.max(32, dv.width() - TabOverlayLayout.SCROLLBAR_WIDTH - 4);
            labelColW = computeLabelWidth(lines, narrowWidth);
            int valueW = Math.max(20, narrowWidth - labelColW - 6);
            measured = buildDetailRows(lines, valueW);
            totalH = measureDetailHeight(measured);
        }

        lastDetailContentH = totalH;
        detailScrollPx = TabOverlayLayout.clampScroll(detailScrollPx, lastDetailContentH, dv.height());

        graphics.enableScissor(dv.x(), dv.y(), dv.right(), dv.bottom());
        try {
            int y = dv.y() - detailScrollPx;
            int valX = dv.x() + labelColW + 6;
            for (DetailRow row : measured) {
                if (y + TabOverlayLayout.DETAIL_LINE_HEIGHT >= dv.y() && y < dv.bottom()) {
                    graphics.text(
                            font,
                            trim(row.label(), labelColW),
                            dv.x(),
                            y,
                            McUiPalette.INK_SECONDARY,
                            false);
                }
                for (int i = 0; i < row.valueLines().size(); i++) {
                    if (y + 9 >= dv.y() && y < dv.bottom()) {
                        graphics.text(
                                font,
                                row.valueLines().get(i),
                                valX,
                                y,
                                McUiPalette.PARCHMENT_TEXT,
                                false);
                    }
                    y += (i + 1 < row.valueLines().size()) ? 10 : TabOverlayLayout.DETAIL_LINE_HEIGHT;
                }
            }
        } finally {
            graphics.disableScissor();
        }

        if (hasScrollbar) {
            drawScrollbar(
                    graphics,
                    layout.detailScrollbar(),
                    lastDetailContentH,
                    dv.height(),
                    detailScrollPx);
        }
    }

    private void drawNoticeBanner(GuiGraphicsExtractor graphics, String noticeText) {
        TabOverlayLayout.Rect nb = layout.noticeBanner();
        if (nb.isEmpty()) {
            return;
        }
        McGuiChrome.drawInsetWell(
                graphics, nb.x(), nb.y(), nb.width(), nb.height(), McUiPalette.CREAM_PARCHMENT_BG);
        boolean isError =
                noticeText.contains("できません")
                        || noticeText.contains("失敗")
                        || noticeText.contains("不正")
                        || noticeText.contains("REJECTED")
                        || noticeText.contains("ERROR")
                        || noticeText.contains("NOT_FOUND");
        boolean isOk =
                noticeText.contains("送信しました")
                        || noticeText.contains("開始しました")
                        || noticeText.contains("完了");
        int color =
                isError
                        ? McUiPalette.INK_RED
                        : (isOk ? McUiPalette.INK_GREEN : McUiPalette.INK_AMBER);
        List<String> wrapped = wrapText(noticeText, Math.max(12, nb.width() - 8), 2);
        int startY = nb.y() + (wrapped.size() == 1 ? Math.max(2, (nb.height() - 8) / 2) : 2);
        for (int i = 0; i < wrapped.size(); i++) {
            graphics.text(font, wrapped.get(i), nb.x() + 4, startY + i * 9, color, false);
        }
    }

    private List<Component> drawActionBand(
            GuiGraphicsExtractor graphics,
            TabDetail detail,
            long now,
            int mouseX,
            int mouseY) {
        if (payMode && state.payCommandAvailable()) {
            TabOverlayLayout.Rect input = layout.payInput();
            if (!input.isEmpty()) {
                McGuiChrome.drawDarkCounter(
                        graphics, input.x(), input.y(), input.width(), input.height());
                graphics.outline(
                        input.x(),
                        input.y(),
                        input.width(),
                        input.height(),
                        McUiPalette.CREATIVE_TAB_GOLD);
                String unit = "コイン";
                int unitW = font.width(unit);
                int textY = input.y() + Math.max(1, (input.height() - 8) / 2);
                graphics.text(
                        font,
                        unit,
                        input.right() - 4 - unitW,
                        textY,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
                int maxValW = Math.max(8, input.width() - unitW - 12);
                String shown = payAmount.isEmpty() ? "金額を入力_" : payAmount + "_";
                int valColor = payAmount.isEmpty() ? McUiPalette.DARK_TEXT_MUTED : McUiPalette.DARK_GOLD;
                graphics.text(font, trim(shown, maxValW), input.x() + 4, textY, valColor, true);
            }

            TabTradeAction.PayEntry pay = state.payEntry();
            boolean confirmEnabled =
                    !payAmount.isEmpty() && pay.available() && !state.payInFlight(now);
            drawStoneActionButton(
                    graphics,
                    layout.payConfirmButton(),
                    PAY_CONFIRM_LABEL,
                    confirmEnabled,
                    layout.payConfirmButton().contains(mouseX, mouseY));
            drawStoneActionButton(
                    graphics,
                    layout.payCancelButton(),
                    PAY_CANCEL_LABEL,
                    true,
                    layout.payCancelButton().contains(mouseX, mouseY));
            return null;
        }

        boolean tradeEnabled = tradeEnabled(detail, now);
        boolean hoverTrade = layout.tradeButton().contains(mouseX, mouseY);
        drawStoneActionButton(graphics, layout.tradeButton(), TRADE_LABEL, tradeEnabled, hoverTrade);

        // Phase 1 (B-215R): /pay is unavailable (payCommandAvailable is fixed false), so the
        // pay button is not drawn at all. The trade button above stays as-is.
        if (state.payCommandAvailable()) {
            TabTradeAction.PayEntry pay = state.payEntry();
            boolean payEnabled = pay.available() && !state.payInFlight(now);
            boolean hoverPay = layout.payButton().contains(mouseX, mouseY);
            drawStoneActionButton(graphics, layout.payButton(), PAY_LABEL, payEnabled, hoverPay);
        }

        if (hoverTrade && !layout.tradeButton().isEmpty()) {
            return List.of(Component.literal(TRADE_TOOLTIP));
        }
        return null;
    }

    /**
     * Draws an MC UI v2 stone button: active buttons use raised stone card chrome; disabled buttons
     * use muted light-stone palette ({@link McUiPalette#DISABLED_BTN_BG}) with no black slabs.
     */
    private void drawStoneActionButton(
            GuiGraphicsExtractor graphics,
            TabOverlayLayout.Rect rect,
            String label,
            boolean enabled,
            boolean hovered) {
        if (rect == null || rect.isEmpty()) {
            return;
        }
        int x = rect.x();
        int y = rect.y();
        int w = rect.width();
        int h = rect.height();
        if (enabled) {
            McGuiChrome.drawStoneCard(graphics, x, y, w, h, hovered, false, McUiPalette.ACCENT_NONE);
        } else {
            graphics.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
            graphics.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
            if (w >= 4 && h >= 4) {
                graphics.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
                graphics.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.DISABLED_BTN_LIGHT);
                graphics.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
                graphics.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.DISABLED_BTN_DARK);
            }
        }
        String shown = trim(label, Math.max(4, w - 6));
        int tx = x + Math.max(2, (w - font.width(shown)) / 2);
        int ty = y + Math.max(1, (h - 8) / 2);
        int color = enabled ? McUiPalette.TEXT_PRIMARY : McUiPalette.DISABLED_BTN_TEXT;
        graphics.text(font, shown, tx, ty, color, false);
    }

    private void drawScrollbar(
            GuiGraphicsExtractor graphics,
            TabOverlayLayout.Rect track,
            int contentHeight,
            int viewportHeight,
            int scrollPx) {
        TabOverlayLayout.Rect thumb =
                TabOverlayLayout.scrollbarThumb(track, contentHeight, viewportHeight, scrollPx);
        if (thumb.isEmpty()) {
            return;
        }
        graphics.fill(track.x(), track.y(), track.right(), track.bottom(), McUiPalette.SLOT_SHADOW);
        McGuiChrome.drawStoneCard(
                graphics,
                thumb.x(),
                thumb.y(),
                thumb.width(),
                thumb.height(),
                false,
                false,
                McUiPalette.ACCENT_NONE);
    }

    private void drawFace(
            GuiGraphicsExtractor graphics, PlayerInfo info, int x, int y, int size) {
        if (info == null) {
            return;
        }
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
                    size,
                    info.showHat(),
                    false,
                    -1);
        } catch (Throwable t) {
            if (!rowFailureLogged) {
                rowFailureLogged = true;
                LOG.warn("TAB face render failed: {}", t.getClass().getSimpleName());
            }
        }
    }

    private List<PlayerEntry> collectOnlinePlayers() {
        List<PlayerEntry> out = new ArrayList<>();
        if (minecraft == null || minecraft.getConnection() == null) {
            return out;
        }
        PlayerTabOverlay overlay =
                minecraft.gui != null && minecraft.gui.hud != null
                        ? minecraft.gui.hud.getTabList()
                        : null;
        List<PlayerInfo> infos = new ArrayList<>(minecraft.getConnection().getListedOnlinePlayers());
        infos.sort(
                Comparator.comparing(
                                (PlayerInfo p) ->
                                        p.getProfile() == null || p.getProfile().name() == null
                                                ? ""
                                                : p.getProfile().name().toLowerCase(Locale.ROOT))
                        .thenComparing(
                                p ->
                                        p.getProfile() == null || p.getProfile().id() == null
                                                ? ""
                                                : p.getProfile().id().toString()));
        for (PlayerInfo info : infos) {
            try {
                if (info == null || info.getProfile() == null || info.getProfile().id() == null) {
                    continue;
                }
                UUID id = info.getProfile().id();
                String plainName =
                        info.getProfile().name() != null ? info.getProfile().name() : id.toString();
                Component display = null;
                if (overlay != null) {
                    try {
                        display = overlay.getNameForDisplay(info);
                    } catch (Throwable ignored) {
                        display = null;
                    }
                }
                TabRowText.Parsed parsed =
                        display != null ? TabRowText.parse(display) : new TabRowText.Parsed(null, List.of(), false);
                TabStatusStyle.Style status =
                        parsed.ok()
                                ? TabStatusStyle.fromLabel(parsed.statusLabel())
                                : TabStatusStyle.fromLabel(TabFieldText.STATUS_ONLINE);
                String subInfo = extractSubInfo(parsed, plainName);
                out.add(new PlayerEntry(id, plainName, info, status, subInfo));
            } catch (Throwable t) {
                if (!rowFailureLogged) {
                    rowFailureLogged = true;
                    LOG.warn("TAB player entry collect failed: {}", t.getClass().getSimpleName());
                }
            }
        }
        return out;
    }

    private static String extractSubInfo(TabRowText.Parsed parsed, String plainName) {
        if (parsed == null || !parsed.ok()) {
            return "";
        }
        StringBuilder rest = new StringBuilder();
        for (TabRowText.Segment seg : parsed.remainder()) {
            rest.append(seg.text());
        }
        TabRowColumns.Columns cols = TabRowColumns.parse(rest.toString());
        if (!cols.ok()) {
            return "";
        }
        List<String> parts = new ArrayList<>(3);
        if (cols.combatClass().hasText() && !TabFieldText.NONE.equals(cols.combatClass().text())) {
            parts.add(cols.combatClass().text());
        }
        if (cols.jobs().hasText() && !TabFieldText.NONE.equals(cols.jobs().text())) {
            parts.add(cols.jobs().text());
        }
        if (cols.coordinates().hasText() && !TabFieldText.NONE.equals(cols.coordinates().text())) {
            parts.add(cols.coordinates().text());
        }
        return String.join(" · ", parts);
    }

    private static PlayerInfo findPlayerInfo(List<PlayerEntry> players, UUID id) {
        if (id == null) {
            return null;
        }
        for (PlayerEntry p : players) {
            if (id.equals(p.id())) {
                return p.info();
            }
        }
        return null;
    }

    private String resolveNotice(long now) {
        String stateNotice = state.notice(now);
        if (stateNotice != null && !stateNotice.isEmpty()) {
            return stateNotice;
        }
        if (payMode) {
            if (state.detail() != null && !state.detail().online()) {
                return TabPayEntry.OFFLINE_NOTE;
            }
            return "数字と . のみ入力・Enter で3秒後の最終確認へ";
        }
        return "";
    }

    private int computeLabelWidth(List<TabFieldText.Line> lines, int availWidth) {
        int widest = 36;
        for (TabFieldText.Line line : lines) {
            widest = Math.max(widest, font.width(line.label()));
        }
        return Math.min(widest, Math.max(36, availWidth * 2 / 5));
    }

    private List<DetailRow> buildDetailRows(List<TabFieldText.Line> lines, int valueWidth) {
        List<DetailRow> out = new ArrayList<>(lines.size());
        for (TabFieldText.Line line : lines) {
            out.add(new DetailRow(line.label(), wrapText(line.value(), valueWidth, 4)));
        }
        return out;
    }

    private static int measureDetailHeight(List<DetailRow> detailRows) {
        int h = 0;
        for (DetailRow row : detailRows) {
            int n = Math.max(1, row.valueLines().size());
            h += (n - 1) * 10 + TabOverlayLayout.DETAIL_LINE_HEIGHT;
        }
        return h;
    }

    private boolean tradeEnabled(TabDetail detail, long now) {
        if (detail == null || state.tradeInFlight(now)) {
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
        if (layout == null || layout.listViewport().isEmpty() || !layout.listViewport().contains(x, y)) {
            return null;
        }
        return TabOverlayLayout.hit(rows, x, y);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null && scrollY != 0.0) {
            if (!layout.listWell().isEmpty() && layout.listWell().contains(mouseX, mouseY)) {
                int step = -(int) Math.round(scrollY * 18.0);
                listScrollPx =
                        TabOverlayLayout.clampScroll(
                                listScrollPx + step,
                                lastListContentH,
                                layout.listViewport().height());
                return true;
            }
            if (!layout.detailParchment().isEmpty()
                    && layout.detailParchment().contains(mouseX, mouseY)) {
                int step = -(int) Math.round(scrollY * 14.0);
                detailScrollPx =
                        TabOverlayLayout.clampScroll(
                                detailScrollPx + step,
                                lastDetailContentH,
                                layout.detailViewport().height());
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        try {
            long now = System.currentTimeMillis();
            if (layout == null) {
                return false;
            }
            double mx = event.x();
            double my = event.y();

            if (event.button() == 1) {
                state.unpin(now);
                return true;
            }
            if (event.button() != 0) {
                return false;
            }
            if (layout.closeButton().contains(mx, my)) {
                closeRequested = true;
                return true;
            }
            if (layout.backButton().contains(mx, my)) {
                backToList(now);
                return true;
            }
            if (layout.searchBar().contains(mx, my)) {
                searchMode = true;
                payMode = false;
                payAmount = "";
                search.setLength(0);
                searchCursor = 0;
                return true;
            }
            if (payMode) {
                if (layout.payConfirmButton().contains(mx, my)) {
                    startOrSubmitPay(now);
                    return true;
                }
                if (layout.payCancelButton().contains(mx, my)) {
                    payMode = false;
                    payAmount = "";
                    state.note("", now);
                    return true;
                }
                if (layout.payInput().contains(mx, my)) {
                    return true;
                }
            } else {
                if (layout.tradeButton().contains(mx, my)) {
                    startTrade(now);
                    return true;
                }
                if (state.payCommandAvailable() && layout.payButton().contains(mx, my)) {
                    startOrSubmitPay(now);
                    return true;
                }
            }

            TabRowRect hit = rowUnderCursor(mx, my);
            if (hit != null) {
                searchMode = false;
                payMode = false;
                payAmount = "";
                state.togglePin(hit.id(), hit.plainName(), now);
                if (!layout.wide()) {
                    detailMode = true;
                }
                return true;
            }

            if (layout.window().contains(mx, my)) {
                if (searchMode) {
                    searchMode = false;
                }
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
        state.unpin(now);
        searchMode = false;
        payMode = false;
        search.setLength(0);
        searchCursor = 0;
        payAmount = "";
        detailScrollPx = 0;
        state.clearLookup(now);
        state.note("", now);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        try {
            long now = System.currentTimeMillis();
            boolean narrowList = layout != null && !layout.wide() && !layout.narrowDetailView();

            if (payMode) {
                if (event.isEscape()) {
                    payMode = false;
                    payAmount = "";
                    consumeNextEscapeRelease = true;
                    state.note("", now);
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
                return true;
            }

            if (searchMode) {
                if (event.isEscape()) {
                    searchMode = false;
                    search.setLength(0);
                    searchCursor = 0;
                    consumeNextEscapeRelease = true;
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
                return true;
            }

            if (layout != null && layout.narrowDetailView() && event.key() == GLFW.GLFW_KEY_BACKSPACE) {
                backToList(now);
                return true;
            }
            if (event.isEscape()) {
                closeRequested = true;
                return true;
            }
            if (event.key() == GLFW.GLFW_KEY_SLASH) {
                if (layout != null && layout.narrowDetailView()) {
                    detailMode = false;
                }
                searchMode = true;
                payMode = false;
                payAmount = "";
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
            if (event.isConfirmation()) {
                if (narrowList) {
                    if (state.pinnedId() != null || state.hoverId() != null) {
                        if (state.pinnedId() == null) {
                            state.pinHover(now);
                        }
                        detailMode = true;
                    }
                } else {
                    startTrade(now);
                }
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
            if (event.isEscape()) {
                if (consumeNextEscapeRelease) {
                    consumeNextEscapeRelease = false;
                    return true;
                }
                if (!payMode && !searchMode && !closeRequested) {
                    closeRequested = true;
                    return true;
                }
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
            // Bound the clipboard text to the field maximum before any scan/strip/insert, so a
            // huge clipboard string cannot make the paste path walk the whole input.
            int maxChars =
                    amount ? TabPayEntry.MAX_AMOUNT_CHARS : TabOverlayState.MAX_SEARCH_CHARS;
            String head = raw.substring(0, Math.min(raw.length(), maxChars));
            String cleaned = head.strip();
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
        } catch (Throwable ignored) {
            // clipboard may be unavailable
        }
    }

    @Override
    public void removed() {
        try {
            TabOverlayController.state().close(System.currentTimeMillis());
        } catch (Throwable ignored) {
            // teardown must not throw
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
        if (layout != null && !layout.wide()) {
            detailMode = true;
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
            if (!TabOverlayController.send(minecraft, attempt.request())) {
                // Send failed: drop the outstanding nonce and clear the trade in-flight lock
                // (applyTradeResult) instead of showing "starting" for the full in-flight window.
                TabOverlayController.discardOutstandingRequest();
                state.applyTradeResult("SEND_FAILED", "送信に失敗しました", now);
                return;
            }
            state.note(attempt.message(), now);
        } else if (attempt.message() != null) {
            state.note(attempt.message(), now);
        }
    }

    private void startOrSubmitPay(long now) {
        // Phase 1 (B-215R): /pay does not exist yet; never enter pay input mode or send FGT1|pay.
        if (!state.payCommandAvailable()) {
            payMode = false;
            payAmount = "";
            state.note(TabPayEntry.UNAVAILABLE_NOTE, now);
            return;
        }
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
            state.setPayCommandAvailable(false);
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
        List<PlayerEntry> players = collectOnlinePlayers();
        if (players.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        UUID current = state.selectionId();
        int index = -1;
        for (int i = 0; i < players.size(); i++) {
            if (players.get(i).id().equals(current)) {
                index = i;
                break;
            }
        }
        int nextIdx = index < 0 ? 0 : Math.floorMod(index + delta, players.size());
        PlayerEntry next = players.get(nextIdx);
        if (!next.id().equals(state.pinnedId())) {
            state.togglePin(next.id(), next.plainName(), now);
        }
    }

    private void fail(String stage, Throwable t) {
        if (!failureLogged) {
            failureLogged = true;
            LOG.warn("TAB overlay {} failed: {}", stage, t.getClass().getSimpleName());
        }
        failed = true;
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

package dev.fugu.companion.fabric.client.hub;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.onboarding.OnboardingNetworking;
import dev.fugu.companion.fabric.hub.HubLayoutMath;
import dev.fugu.companion.fabric.hub.HubMenuModel;
import dev.fugu.companion.fabric.hub.HubMenuState;
import dev.fugu.companion.fabric.hub.HubProtocolClient;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * Minecraft advancement-style 2-pane {@code /menu} hub screen.
 * Renders inline {@code PANEL_VIEW} dashboards in the right inspector pane and falls back to
 * a single-pane toggle layout on narrow screens.
 */
public final class HubMenuScreen extends Screen {
    public static final Identifier MAILBOX_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/gui/hub/mailbox.png");
    public static final Identifier MAILBOX_PENDING_TEX =
            Identifier.fromNamespaceAndPath("fugu-companion", "textures/gui/hub/mailbox_pending.png");

    private static final int BACKDROP_DIM = 0x88000000;
    private static final int SCRIM_ARGB = 0xAA0E1218;
    private static final int BORDER_DARK = 0xFF0A0C10;
    private static final int BORDER_OUTER = 0xFF6B7382;
    private static final int BORDER_INNER = 0xFF2B303A;
    private static final int GOLD = 0xFFE8B84B;
    private static final int GOLD_BRIGHT = 0xFFFFD86B;
    private static final int TEXT_PRIMARY = 0xFFF4F6FA;
    private static final int TEXT_MUTED = 0xFFAAB4C4;
    private static final int TEXT_DIM = 0xFF778294;
    private static final int CARD_BG = 0xCC181C24;
    private static final int CARD_HOVER = 0xCC222938;
    private static final int CARD_SELECTED = 0xDD22364D;
    private static final int CARD_ALERT = 0xCC36221B;
    private static final int BADGE_RED = 0xFFD93838;
    private static final int EXEC_GREEN = 0xFF2D6E49;
    private static final int EXEC_GREEN_BORDER = 0xFF55C484;
    private static final int OP_TAB_BG_ACTIVE = 0xDD5A1B24;
    private static final int OP_TAB_BG_HOVER = 0xCC3E161D;
    private static final int OP_TAB_BG = 0xBB2B1117;
    private static final int OP_TAB_BORDER = 0xFFFF666B;
    private static final int OP_TAB_BORDER_DIM = 0xFFA63D43;
    private static final int OP_TAB_TEXT = 0xFFFFC2C5;
    private static final int OP_ACCENT_RED = 0xFFFF555B;
    private static final int OP_PILL_BG = 0xFF5A1B24;

    private static final long DOUBLE_CLICK_MS = 350L;
    private static final int CLEAR_BTN_W = 18;
    private static final HubLayoutMath.Rect EMPTY_RECT = new HubLayoutMath.Rect(0, 0, 0, 0);

    private record ToneStyle(int accent, int bg, int border, int text) {}

    private record ActionHitRect(HubLayoutMath.Rect rect, HubMenuModel.PanelAction action) {}

    private record RowActionHitRect(HubLayoutMath.Rect rect, String actionId) {}

    private final Map<String, ItemStack> itemCache = new HashMap<>();
    private final List<ActionHitRect> footerActionRects = new ArrayList<>();
    private final List<RowActionHitRect> rowActionRects = new ArrayList<>();
    private HubLayoutMath.Layout layout;
    private EditBox searchBox;
    private EditBox panelInputBox;
    private boolean syncingSearchBox;
    private boolean syncingPanelInput;
    private boolean panelInputDirtyByUser;
    private boolean pendingPanelInputSync;
    private String lastPanelInputEntryId;
    private String lastSyncedServerInputValue;
    private int gridScroll;
    private int inspectorScroll;
    private int inspectorContentHeight;
    private String lastClickEntryId;
    private long lastClickTimeMs;

    // Computed hit-test rectangles refreshed every render frame
    private HubLayoutMath.Rect closeRect = EMPTY_RECT;
    private HubLayoutMath.Rect vanillaRect = EMPTY_RECT;
    private HubLayoutMath.Rect refreshRect = EMPTY_RECT;
    private HubLayoutMath.Rect dayRect = EMPTY_RECT;
    private HubLayoutMath.Rect mailboxRect = EMPTY_RECT;
    private HubLayoutMath.Rect balanceRect = EMPTY_RECT;
    private HubLayoutMath.Rect clearSearchRect = EMPTY_RECT;
    private HubLayoutMath.Rect inspBackRect = EMPTY_RECT;
    private HubLayoutMath.Rect inspPinRect = EMPTY_RECT;
    private HubLayoutMath.Rect inspRefreshRect = EMPTY_RECT;
    private HubLayoutMath.Rect inspExecRect = EMPTY_RECT;
    private boolean openNarrowInspectorPending;
    /** B-239: HUB_SHOWN ack latch for this screen instance (set only on successful send). */
    private boolean hubShownAckSent;

    public HubMenuScreen() {
        this(false);
    }

    public HubMenuScreen(boolean openNarrowInspectorOnInit) {
        super(Component.literal("ふぐメニュー"));
        this.openNarrowInspectorPending = openNarrowInspectorOnInit;
    }

    @Override
    protected void init() {
        super.init();
        layout = HubLayoutMath.compute(width, height);
        clearWidgets();

        HubLayoutMath.Rect sb = layout.searchBar();
        int boxW = Math.max(40, sb.w() - CLEAR_BTN_W - 4);
        searchBox = new EditBox(font, sb.x(), sb.y(), boxW, sb.h(), Component.literal("検索"));
        searchBox.setMaxLength(80);
        searchBox.setHint(Component.literal("検索… ひらがな・英語・コマンドOK"));
        syncingSearchBox = true;
        try {
            searchBox.setValue(HubClientMod.state().searchQuery());
        } finally {
            syncingSearchBox = false;
        }
        searchBox.setResponder(
                query -> {
                    if (syncingSearchBox) {
                        return;
                    }
                    HubClientMod.state().setSearchQuery(query);
                    gridScroll = 0;
                    inspectorScroll = 0;
                    ensureValidSelection();
                    maybeAutoInspectSelected();
                });
        addRenderableWidget(searchBox);
        clearSearchRect = new HubLayoutMath.Rect(sb.x() + boxW + 4, sb.y(), CLEAR_BTN_W, sb.h());

        HubLayoutMath.Rect ir = layout.inspectorInputRect(true, 0);
        panelInputBox = new EditBox(font, ir.x(), ir.y(), Math.max(40, ir.w()), ir.h(), Component.literal("入力"));
        panelInputBox.setMaxLength(HubMenuModel.PanelInput.MAX_MAX_LENGTH);
        panelInputBox.visible = false;
        panelInputBox.active = false;
        panelInputBox.setEditable(false);
        panelInputBox.setResponder(
                value -> {
                    if (syncingPanelInput) {
                        return;
                    }
                    panelInputDirtyByUser = true;
                });
        addRenderableWidget(panelInputBox);

        ensureValidSelection();
        if (openNarrowInspectorPending) {
            openNarrowInspectorPending = false;
            focusCurrentSelectionOnNarrow();
        }
        maybeAutoInspectSelected();
        syncPanelInputBoxState(true);
        // B-239 onboarding step 1: init() is the actual display-success point for every
        // construction path (OpenMenu / back buttons / Map・Life fallbacks). Ack here;
        // a failed send stays unlatched and tick() retries while the screen is shown.
        trySendHubShownAck();
    }

    private void trySendHubShownAck() {
        if (!hubShownAckSent) {
            hubShownAckSent = OnboardingNetworking.sendHubShown();
        }
    }

    /** True once this instance's HUB_SHOWN ack was successfully sent. */
    public boolean hasSentHubShownAck() {
        return hubShownAckSent;
    }

    @Override
    public void tick() {
        super.tick();
        trySendHubShownAck();
    }

    @Override
    public void onClose() {
        hubShownAckSent = false;
        super.onClose();
    }

    @Override
    public void removed() {
        hubShownAckSent = false;
        super.removed();
    }

    public void focusCurrentSelectionOnNarrow() {
        HubMenuState state = HubClientMod.state();
        if (layout != null && !layout.twoPane() && state.selectedEntry().isPresent()) {
            state.setNarrowInspectorOpen(true);
            syncPanelInputBoxState(true);
        }
    }

    public void onSnapshotUpdated() {
        HubMenuState state = HubClientMod.state();
        if (searchBox != null && !searchBox.getValue().equals(state.searchQuery())) {
            syncingSearchBox = true;
            try {
                searchBox.setValue(state.searchQuery());
            } finally {
                syncingSearchBox = false;
            }
        }
        gridScroll = 0;
        inspectorScroll = 0;
        clampScroll();
        ensureValidSelection();
        maybeAutoInspectSelected();
        syncPanelInputBoxState(false);
    }

    public void onDashboardUpdated() {
        // Snapshot dashboard is read live from HubClientMod.state() every frame.
    }

    public void onPanelViewUpdated() {
        inspectorScroll = 0;
        syncPanelInputBoxState(true);
    }

    private void selectTab(String tabId) {
        HubMenuState state = HubClientMod.state();
        state.setActiveTab(tabId);
        if (searchBox != null && !searchBox.getValue().isEmpty()) {
            searchBox.setValue("");
        } else {
            state.setSearchQuery("");
        }
        gridScroll = 0;
        inspectorScroll = 0;
        panelInputDirtyByUser = false;
        pendingPanelInputSync = false;
        ensureValidSelection();
        maybeAutoInspectSelected();
        syncPanelInputBoxState(true);
    }

    public void selectTabForTest(String tabId) {
        selectTab(tabId);
    }

    public void selectEntryForTest(String entryId) {
        HubMenuState state = HubClientMod.state();
        state.setSelectedEntryId(entryId);
        inspectorScroll = 0;
        panelInputDirtyByUser = false;
        pendingPanelInputSync = false;
        maybeAutoInspectSelected();
        syncPanelInputBoxState(true);
    }

    public void setNarrowInspectorOpenForTest(boolean open) {
        HubClientMod.state().setNarrowInspectorOpen(open);
        syncPanelInputBoxVisibilityAndBounds();
    }

    public void setPanelInputForTest(String text) {
        syncPanelInputBoxVisibilityAndBounds();
        String normalized = text == null ? "" : text;
        if (panelInputBox != null) {
            panelInputBox.setValue(normalized);
        }
    }

    public String panelInputTextForTest() {
        return panelInputBox != null ? panelInputBox.getValue() : "";
    }

    public void setSearchQueryForTest(String query) {
        String normalized = query == null ? "" : query;
        if (searchBox != null) {
            searchBox.setValue(normalized);
        } else {
            HubClientMod.state().setSearchQuery(normalized);
            gridScroll = 0;
            inspectorScroll = 0;
            ensureValidSelection();
            maybeAutoInspectSelected();
        }
    }

    public String searchBoxTextForTest() {
        return searchBox != null ? searchBox.getValue() : "";
    }

    public void scrollInspectorForTest(int scrollY) {
        inspectorScroll = Math.max(0, scrollY);
    }

    public HubLayoutMath.Layout currentLayoutForTest() {
        return HubLayoutMath.compute(width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (layout == null) {
            layout = HubLayoutMath.compute(width, height);
        }
        syncPanelInputBoxVisibilityAndBounds();
        HubMenuState state = HubClientMod.state();
        HubMenuModel.MenuSnapshot snapshot = state.snapshot();

        g.fill(0, 0, width, height, BACKDROP_DIM);
        drawTiledFrame(g, state.activeBackgroundKey());

        if (snapshot == null) {
            g.centeredText(font, Component.literal("メニューを読み込み中..."), width / 2, height / 2 - 4, TEXT_PRIMARY);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }

        String pendingTooltip = null;

        pendingTooltip = firstNonNull(pendingTooltip, renderHeader(g, snapshot.dashboard(), mouseX, mouseY));
        pendingTooltip = firstNonNull(pendingTooltip, renderTabBar(g, state, snapshot, mouseX, mouseY));
        renderSearchClearButton(g, state, mouseX, mouseY);

        if (layout.twoPane() || !state.isNarrowInspectorOpen()) {
            pendingTooltip = firstNonNull(pendingTooltip, renderListPane(g, state, snapshot, mouseX, mouseY));
        }
        if (layout.twoPane() || state.isNarrowInspectorOpen()) {
            pendingTooltip = firstNonNull(pendingTooltip, renderInspectorPane(g, state, snapshot, mouseX, mouseY));
        } else {
            clearInspectorHitRects();
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);

        if (pendingTooltip != null && !pendingTooltip.isBlank()) {
            g.setTooltipForNextFrame(font, Component.literal(pendingTooltip), mouseX, mouseY);
        }
    }

    private void drawTiledFrame(GuiGraphicsExtractor g, String bgKey) {
        HubLayoutMath.Rect frame = layout.frame();
        Identifier bgTex = backgroundTexture(bgKey);
        g.enableScissor(frame.x(), frame.y(), frame.right(), frame.bottom());
        try {
            for (int ty = frame.y(); ty < frame.bottom(); ty += 16) {
                for (int tx = frame.x(); tx < frame.right(); tx += 16) {
                    g.blit(RenderPipelines.GUI_TEXTURED, bgTex, tx, ty, 0f, 0f, 16, 16, 16, 16, 16, 16);
                }
            }
            g.fill(frame.x(), frame.y(), frame.right(), frame.bottom(), SCRIM_ARGB);
        } finally {
            g.disableScissor();
        }

        // Advancement-window-inspired heavy beveled frame
        drawRectOutline(g, frame.x() - 2, frame.y() - 2, frame.w() + 4, frame.h() + 4, BORDER_DARK);
        drawRectOutline(g, frame.x() - 1, frame.y() - 1, frame.w() + 2, frame.h() + 2, BORDER_OUTER);
        drawRectOutline(g, frame.x(), frame.y(), frame.w(), frame.h(), BORDER_INNER);
    }

    private String renderHeader(
            GuiGraphicsExtractor g, HubMenuModel.Dashboard dash, int mouseX, int mouseY) {
        HubLayoutMath.Rect h = layout.header();
        g.fill(h.x(), h.y(), h.right(), h.bottom(), 0xCC12161E);
        drawRectOutline(g, h.x(), h.y(), h.w(), h.h(), 0xFF3E4656);
        g.fill(h.x(), h.bottom() - 1, h.right(), h.bottom(), GOLD);

        String tooltip = null;
        int btnH = Math.min(20, Math.max(16, h.h() - 6));
        int btnY = h.y() + (h.h() - btnH) / 2;
        int rightCursor = h.right() - 4;
        int btnGap = h.w() < 360 ? 2 : 3;

        // 1. Close button
        int closeW = h.w() < 360 ? 16 : 18;
        closeRect = new HubLayoutMath.Rect(rightCursor - closeW, btnY, closeW, btnH);
        boolean closeHover = closeRect.contains(mouseX, mouseY);
        drawPillButton(g, closeRect, "✕", closeHover ? 0xFF5A2525 : 0xFF282D38, closeHover ? 0xFFFF7070 : 0xFF555E70, TEXT_PRIMARY);
        if (closeHover) {
            tooltip = "閉じる (ESC)";
        }
        rightCursor = closeRect.x() - btnGap;

        // 2. Vanilla chest fallback button
        String vanillaLabel = h.w() < 440 ? "バニラ" : "バニラ表示";
        int vanillaW = Math.max(32, font.width(vanillaLabel) + 8);
        vanillaRect = new HubLayoutMath.Rect(rightCursor - vanillaW, btnY, vanillaW, btnH);
        boolean vanillaHover = vanillaRect.contains(mouseX, mouseY);
        drawPillButton(
                g,
                vanillaRect,
                vanillaLabel,
                vanillaHover ? 0xFF2D3545 : 0xFF1F2430,
                vanillaHover ? 0xFF8CA4C8 : 0xFF495264,
                TEXT_PRIMARY);
        if (vanillaHover) {
            tooltip = "従来のチェスト画面 (/menu chest) で開く";
        }
        rightCursor = vanillaRect.x() - btnGap;

        // 3. Refresh button
        int refreshW = h.w() < 380 ? 24 : 30;
        refreshRect = new HubLayoutMath.Rect(rightCursor - refreshW, btnY, refreshW, btnH);
        boolean refreshHover = refreshRect.contains(mouseX, mouseY);
        drawPillButton(g, refreshRect, "更新", refreshHover ? 0xFF2C3E57 : 0xFF1F2734, refreshHover ? GOLD : 0xFF4D586B, TEXT_PRIMARY);
        if (refreshHover) {
            tooltip = "最新情報に更新";
        }
        rightCursor = refreshRect.x() - btnGap;

        // 4. Server day & difficulty button
        String dayLabel = h.w() < 460
                ? ("D" + dash.serverDay() + " +" + dash.difficultyPercent() + "%")
                : ("Day " + dash.serverDay() + " (+" + dash.difficultyPercent() + "%)");
        int dayW = Math.min(98, Math.max(44, font.width(dayLabel) + 8));
        dayRect = new HubLayoutMath.Rect(rightCursor - dayW, btnY, dayW, btnH);
        boolean dayHover = dayRect.contains(mouseX, mouseY);
        drawPillButton(g, dayRect, dayLabel, dayHover ? 0xFF2A3647 : 0xFF1D2430, dayHover ? GOLD : 0xFF475163, 0xFF8CD3FF);
        if (dayHover) {
            tooltip = "稼働日 Day " + dash.serverDay() + " / モブ強化 +" + dash.difficultyPercent() + "%（クリックで確認）";
        }
        rightCursor = dayRect.x() - btnGap;

        // 5. Mailbox button with differential mailbox.png / mailbox_pending.png texture
        int pending = dash.mailboxPending();
        String mailText = pending > 0 ? (pending > 99 ? "99+件" : pending + "件") : "0";
        int mailW = 3 + 16 + 3 + font.width(mailText) + 4;
        mailboxRect = new HubLayoutMath.Rect(rightCursor - mailW, btnY, mailW, btnH);
        boolean mailHover = mailboxRect.contains(mouseX, mouseY);
        int mailBg = pending > 0 ? (mailHover ? 0xFF5A2A22 : 0xFF3E1F1A) : (mailHover ? 0xFF2A3647 : 0xFF1D2430);
        int mailBorder = pending > 0 ? 0xFFFF7A45 : (mailHover ? GOLD : 0xFF475163);
        drawPillFrame(g, mailboxRect, mailBg, mailBorder);
        int iconX = mailboxRect.x() + 3;
        int iconY = mailboxRect.y() + (mailboxRect.h() - 16) / 2;
        drawMailboxIcon(g, iconX, iconY, pending);
        g.text(
                font,
                mailText,
                iconX + 19,
                mailboxRect.y() + (mailboxRect.h() - font.lineHeight) / 2 + 1,
                pending > 0 ? 0xFFFFD1B3 : TEXT_MUTED,
                false);
        if (mailHover) {
            tooltip = pending > 0
                    ? "未受取郵便 " + pending + " 件（クリックで郵便を開く）"
                    : "郵便受け（未受取 0 件 / クリックで確認）";
        }
        rightCursor = mailboxRect.x() - btnGap;

        // 6. Coin balance button
        String balLabel = dash.balanceText();
        int maxBalW = Math.max(40, Math.min(110, rightCursor - (h.x() + 64)));
        String clippedBal = trimText(balLabel, maxBalW - 8);
        int balW = Math.max(36, Math.min(maxBalW, font.width(clippedBal) + 8));
        balanceRect = new HubLayoutMath.Rect(rightCursor - balW, btnY, balW, btnH);
        boolean balHover = balanceRect.contains(mouseX, mouseY);
        drawPillButton(g, balanceRect, clippedBal, balHover ? 0xFF3A321C : 0xFF231F16, balHover ? GOLD_BRIGHT : GOLD, GOLD_BRIGHT);
        if (balHover) {
            tooltip = "所持コイン: " + balLabel + "（クリックで残高詳細）";
        }
        rightCursor = balanceRect.x() - 6;

        // 7. Title + optional online/world readout
        int titleX = h.x() + 6;
        int titleAvail = Math.max(20, rightCursor - titleX);
        String titleStr = trimText("ふぐメニュー", titleAvail);
        int titleY = h.h() >= 32 ? h.y() + 6 : h.y() + (h.h() - font.lineHeight) / 2;
        g.text(font, titleStr, titleX, titleY, GOLD_BRIGHT, true);

        if (h.h() >= 32 && titleAvail > 80) {
            String meta = dash.onlineCount() + "人 · " + dash.worldName();
            g.text(font, trimText(meta, titleAvail), titleX, h.y() + 18, TEXT_MUTED, false);
        }
        return tooltip;
    }

    private String renderTabBar(
            GuiGraphicsExtractor g, HubMenuState state, HubMenuModel.MenuSnapshot snapshot, int mouseX, int mouseY) {
        List<HubMenuModel.Category> categories = snapshot.categories();
        int tabCount = 1 + categories.size();
        String activeTab = state.activeTab();
        boolean searching = state.isSearching();
        String tooltip = null;

        for (int i = 0; i < tabCount; i++) {
            HubLayoutMath.Rect tr = layout.tabRect(i, tabCount);
            if (tr.w() <= 0) {
                continue;
            }
            boolean isHome = (i == 0);
            HubMenuModel.Category cat = isHome ? null : categories.get(i - 1);
            String tabId = isHome ? HubMenuState.HOME_TAB : cat.id();
            boolean opOnly = cat != null && cat.opOnly();
            boolean active = !searching && tabId.equals(activeTab);
            boolean hover = tr.contains(mouseX, mouseY);

            int bg = opOnly
                    ? (active ? OP_TAB_BG_ACTIVE : (hover ? OP_TAB_BG_HOVER : OP_TAB_BG))
                    : (active ? 0xDD27384F : (hover ? 0xCC1E2634 : 0xBB141820));
            int border = opOnly
                    ? ((active || hover) ? OP_TAB_BORDER : OP_TAB_BORDER_DIM)
                    : (active ? GOLD_BRIGHT : (hover ? 0xFF7B8CA6 : 0xFF394150));
            drawPillFrame(g, tr, bg, border);
            if (active) {
                g.fill(tr.x() + 1, tr.bottom() - 2, tr.right() - 1, tr.bottom(), opOnly ? OP_TAB_BORDER : GOLD_BRIGHT);
            }

            ItemStack iconStack = isHome
                    ? new ItemStack(Items.NETHER_STAR)
                    : resolveItemStack(cat.icon());
            String shortLabel = isHome ? "ホーム" : cat.shortTitle();
            String fullTip = isHome
                    ? "ホーム — ピン留め・おすすめ項目"
                    : ((opOnly ? "【OP専用】" : "") + cat.title() + " — " + cat.description());
            int labelColor = opOnly ? OP_TAB_TEXT : (active ? GOLD_BRIGHT : TEXT_PRIMARY);

            int iconY = tr.y() + (tr.h() - 16) / 2;
            if (tr.w() >= 48) {
                int iconX = tr.x() + 3;
                g.item(iconStack, iconX, iconY);
                int labelX = iconX + 17;
                int labelW = Math.max(4, tr.right() - labelX - 2);
                int textY = tr.y() + (tr.h() - font.lineHeight) / 2 + 1;
                g.text(font, trimText(shortLabel, labelW), labelX, textY, labelColor, false);
            } else {
                int iconX = tr.x() + Math.max(0, (tr.w() - 16) / 2);
                g.item(iconStack, iconX, iconY);
            }

            if (hover) {
                tooltip = fullTip;
            }
        }
        return tooltip;
    }

    private void renderSearchClearButton(
            GuiGraphicsExtractor g, HubMenuState state, int mouseX, int mouseY) {
        boolean hasQuery = !state.searchQuery().isEmpty();
        boolean hover = hasQuery && clearSearchRect.contains(mouseX, mouseY);
        int bg = hasQuery ? (hover ? 0xFF4D2929 : 0xFF2C2328) : 0xFF1A1E28;
        int border = hasQuery ? (hover ? 0xFFFF8888 : 0xFF6B4848) : 0xFF333947;
        int fg = hasQuery ? TEXT_PRIMARY : TEXT_DIM;
        drawPillButton(g, clearSearchRect, "×", bg, border, fg);
    }

    private String renderListPane(
            GuiGraphicsExtractor g, HubMenuState state, HubMenuModel.MenuSnapshot snapshot, int mouseX, int mouseY) {
        HubLayoutMath.Rect listPane = layout.listPane();
        g.fill(listPane.x(), listPane.y(), listPane.right(), listPane.bottom(), 0x880C1016);
        drawRectOutline(g, listPane.x(), listPane.y(), listPane.w(), listPane.h(), 0xFF2B3240);

        List<HubMenuModel.Entry> visible = state.visibleEntries();
        int maxScroll = layout.maxScroll(visible.size());
        gridScroll = Math.max(0, Math.min(maxScroll, gridScroll));

        if (visible.isEmpty()) {
            String msg = !state.isSearching()
                    ? "表示できる項目がありません"
                    : "「" + state.searchQuery().replace('\u3000', ' ').trim() + "」に一致する項目がありません";
            g.centeredText(
                    font,
                    Component.literal(trimText(msg, Math.max(40, listPane.w() - 16))),
                    listPane.x() + listPane.w() / 2,
                    listPane.y() + listPane.h() / 2 - 4,
                    TEXT_MUTED);
            return null;
        }

        String selectedId = state.selectedEntry().map(HubMenuModel.Entry::id).orElse(null);
        int mailboxPending = snapshot.dashboard().mailboxPending();
        String tooltip = null;

        g.enableScissor(listPane.x() + 1, listPane.y() + 1, listPane.right() - 1, listPane.bottom() - 1);
        try {
            for (int i = 0; i < visible.size(); i++) {
                HubLayoutMath.Rect card = layout.cardRect(i, gridScroll);
                if (card.bottom() <= listPane.y() || card.y() >= listPane.bottom()) {
                    continue;
                }
                HubMenuModel.Entry entry = visible.get(i);
                boolean selected = entry.id().equals(selectedId);
                boolean promoted = state.isPromotedMailboxEntry(entry);
                boolean hover = listPane.contains(mouseX, mouseY) && card.contains(mouseX, mouseY);
                boolean pinned = state.isPinned(entry.id());

                boolean opOnly = entry.opOnly();
                int bg = selected
                        ? CARD_SELECTED
                        : (promoted
                                ? CARD_ALERT
                                : (opOnly
                                        ? (hover ? 0xCC33181E : 0xCC241419)
                                        : (hover ? CARD_HOVER : CARD_BG)));
                int border = selected
                        ? (opOnly ? OP_TAB_BORDER : GOLD_BRIGHT)
                        : (promoted
                                ? 0xFFE68A2E
                                : (opOnly
                                        ? (hover ? OP_TAB_BORDER : 0xFF8C353B)
                                        : (hover ? 0xFF7B8CA6 : 0xFF3A4150)));
                drawPillFrame(g, card, bg, border);
                if (opOnly) {
                    g.fill(card.x() + 1, card.y() + 1, card.x() + 3, card.bottom() - 1, OP_ACCENT_RED);
                } else if (selected) {
                    g.fill(card.x() + 1, card.y() + 1, card.x() + 3, card.bottom() - 1, GOLD_BRIGHT);
                } else if (promoted) {
                    g.fill(card.x() + 1, card.y() + 1, card.x() + 3, card.bottom() - 1, 0xFFFF7A45);
                }

                int iconX = card.x() + 6;
                int iconY = card.y() + Math.max(1, (card.h() - 16) / 2);
                drawEntryIcon(g, entry, iconX, iconY, mailboxPending);
                if (entry.isMailboxState() && mailboxPending > 0) {
                    drawRedBadge(g, iconX + 8, iconY - 1, mailboxPending);
                }

                HubLayoutMath.Rect starRect = starRectForCard(card);
                boolean starHover = hover && starRect.contains(mouseX, mouseY);
                g.text(
                        font,
                        pinned ? "★" : "☆",
                        starRect.x() + 2,
                        starRect.y() + 1,
                        pinned ? GOLD_BRIGHT : (starHover ? TEXT_PRIMARY : TEXT_DIM),
                        false);

                int textX = iconX + 20;
                int badgeRight = starRect.x() - 3;
                if (opOnly) {
                    String opLabel = "OP専用";
                    int opW = font.width(opLabel) + 6;
                    if (card.w() >= 120 && badgeRight - opW - textX >= 24) {
                        HubLayoutMath.Rect opRect = new HubLayoutMath.Rect(badgeRight - opW, card.y() + 3, opW, 11);
                        drawPillButton(g, opRect, opLabel, OP_PILL_BG, OP_ACCENT_RED, OP_TAB_TEXT);
                        badgeRight = opRect.x() - 3;
                    }
                }
                String modeLabel = entry.inlineView() ? "UI" : "GUI";
                int modeW = font.width(modeLabel) + 6;
                if (card.w() >= 140 && badgeRight - modeW - textX >= 36) {
                    HubLayoutMath.Rect badgeRect = new HubLayoutMath.Rect(badgeRight - modeW, card.y() + 3, modeW, 11);
                    if (entry.inlineView()) {
                        drawPillButton(g, badgeRect, modeLabel, 0xFF163840, 0xFF42B8C4, 0xFF9BF0FA);
                    } else {
                        drawPillButton(g, badgeRect, modeLabel, 0xFF382A14, 0xFFC48E3A, 0xFFFFD68A);
                    }
                    badgeRight = badgeRect.x() - 3;
                }

                int titleW = Math.max(12, badgeRight - textX);
                int subW = Math.max(12, starRect.x() - textX - 3);
                int titleY = card.y() + (card.h() >= 34 ? 5 : 3);
                g.text(font, trimText(entry.title(), titleW), textX, titleY, selected ? GOLD_BRIGHT : TEXT_PRIMARY, true);

                if (card.h() >= 30) {
                    int subY = titleY + font.lineHeight + 2;
                    g.text(font, trimText(entry.summary(), subW), textX, subY, promoted ? 0xFFFFC9A8 : TEXT_MUTED, false);
                }

                if (starHover) {
                    tooltip = pinned ? "ピン留めを外す" : "ホームにピン留めする";
                } else if (hover) {
                    String prefix = opOnly ? "【OP専用】" : "";
                    tooltip = entry.inlineView()
                            ? prefix + entry.title() + " — クリックで右ペインに表示"
                            : prefix + entry.title() + (entry.commandHint().isBlank() ? "" : " (" + entry.commandHint() + ")") + " — ダブルクリックで開く";
                }
            }
        } finally {
            g.disableScissor();
        }

        if (maxScroll > 0) {
            HubLayoutMath.Rect sb = layout.scrollbarRect();
            int contentH = Math.max(1, layout.contentHeight(visible.size()));
            int thumbH = Math.max(10, sb.h() * listPane.h() / contentH);
            int travel = Math.max(1, sb.h() - thumbH);
            int thumbY = sb.y() + travel * gridScroll / maxScroll;
            g.fill(sb.x(), sb.y(), sb.right(), sb.bottom(), 0x8020242E);
            g.fill(sb.x() + 1, thumbY, sb.right() - 1, thumbY + thumbH, GOLD);
        }
        return tooltip;
    }

    private String renderInspectorPane(
            GuiGraphicsExtractor g, HubMenuState state, HubMenuModel.MenuSnapshot snapshot, int mouseX, int mouseY) {
        clearInspectorHitRects();
        Optional<HubMenuModel.Entry> opt = state.selectedEntry();
        HubMenuModel.Entry entry = opt.orElse(null);
        HubMenuModel.PanelView view = null;
        if (entry != null && entry.inlineView()) {
            HubMenuModel.PanelView candidate = state.activePanelView();
            if (candidate != null && candidate.entryId().equals(entry.id())) {
                view = candidate;
            }
        }
        boolean loading = entry != null && entry.inlineView() && state.isLoadingPanel(entry.id());

        String tooltip = null;
        tooltip = firstNonNull(tooltip, renderInspectorHeader(g, state, snapshot, entry, view, loading, mouseX, mouseY));
        tooltip = firstNonNull(tooltip, renderInspectorContent(g, snapshot, entry, view, loading, mouseX, mouseY));
        tooltip = firstNonNull(tooltip, renderInspectorFooter(g, entry, view, mouseX, mouseY));
        return tooltip;
    }

    private String renderInspectorHeader(
            GuiGraphicsExtractor g,
            HubMenuState state,
            HubMenuModel.MenuSnapshot snapshot,
            HubMenuModel.Entry entry,
            HubMenuModel.PanelView view,
            boolean loading,
            int mouseX,
            int mouseY) {
        HubLayoutMath.Rect ih = layout.inspectorHeader();
        g.fill(ih.x(), ih.y(), ih.right(), ih.bottom(), 0xDD131822);
        drawRectOutline(g, ih.x(), ih.y(), ih.w(), ih.h(), 0xFF3E4656);
        g.fill(ih.x(), ih.bottom() - 1, ih.right(), ih.bottom(), (entry != null && entry.opOnly()) ? OP_ACCENT_RED : GOLD);

        String tooltip = null;
        int btnH = Math.min(20, Math.max(16, ih.h() - 6));
        int btnY = ih.y() + (ih.h() - btnH) / 2;
        int leftCursor = ih.x() + 5;
        int rightCursor = ih.right() - 5;

        if (!layout.twoPane()) {
            String backLabel = "← 一覧";
            int backW = Math.min(54, Math.max(40, font.width(backLabel) + 8));
            inspBackRect = new HubLayoutMath.Rect(leftCursor, btnY, backW, btnH);
            boolean backHover = inspBackRect.contains(mouseX, mouseY);
            drawPillButton(g, inspBackRect, backLabel, backHover ? 0xFF2B394D : 0xFF1D2430, backHover ? GOLD : 0xFF4B566B, TEXT_PRIMARY);
            if (backHover) {
                tooltip = "項目一覧に戻る";
            }
            leftCursor = inspBackRect.right() + 5;
        }

        if (entry == null) {
            g.text(font, "項目を選択してください", leftCursor + 2, ih.y() + (ih.h() - font.lineHeight) / 2, TEXT_MUTED, false);
            return tooltip;
        }

        // Right-aligned header controls: [★] [更新] [statusBadge]
        int pinW = 18;
        inspPinRect = new HubLayoutMath.Rect(rightCursor - pinW, btnY, pinW, btnH);
        boolean pinned = state.isPinned(entry.id());
        boolean pinHover = inspPinRect.contains(mouseX, mouseY);
        drawPillButton(
                g,
                inspPinRect,
                pinned ? "★" : "☆",
                pinHover ? 0xFF3E351D : 0xFF1E2430,
                pinned ? GOLD_BRIGHT : (pinHover ? GOLD : 0xFF4A5366),
                pinned ? GOLD_BRIGHT : TEXT_PRIMARY);
        if (pinHover) {
            tooltip = pinned ? "ホームのピン留めから外す" : "ホームにピン留めする";
        }
        rightCursor = inspPinRect.x() - 3;

        if (entry.inlineView()) {
            int refW = 28;
            inspRefreshRect = new HubLayoutMath.Rect(rightCursor - refW, btnY, refW, btnH);
            boolean refHover = inspRefreshRect.contains(mouseX, mouseY);
            drawPillButton(
                    g,
                    inspRefreshRect,
                    "更新",
                    refHover ? 0xFF2C3E57 : 0xFF1E2634,
                    refHover ? GOLD : 0xFF4D586B,
                    TEXT_PRIMARY);
            if (refHover) {
                tooltip = "この項目を再読み込み";
            }
            rightCursor = inspRefreshRect.x() - 3;
        }

        if (entry.opOnly()) {
            String opBadge = "OP専用";
            int opW = font.width(opBadge) + 8;
            if (rightCursor - leftCursor >= opW + 60) {
                HubLayoutMath.Rect opRect = new HubLayoutMath.Rect(rightCursor - opW, btnY + 1, opW, btnH - 2);
                drawPillButton(g, opRect, opBadge, OP_PILL_BG, OP_ACCENT_RED, OP_TAB_TEXT);
                rightCursor = opRect.x() - 4;
            }
        }

        if (entry.inlineView()) {
            String badgeText = view != null && !view.statusBadge().isBlank()
                    ? view.statusBadge()
                    : (loading ? "読込中" : "");
            if (!badgeText.isBlank()) {
                ToneStyle bs = toneStyle(view != null ? view.statusTone() : "info");
                int maxBadgeW = Math.max(0, Math.min(96, rightCursor - leftCursor - 80));
                if (maxBadgeW >= 32) {
                    String clippedBadge = trimText(badgeText, maxBadgeW - 8);
                    int badgeW = Math.min(maxBadgeW, font.width(clippedBadge) + 8);
                    HubLayoutMath.Rect badgeRect = new HubLayoutMath.Rect(rightCursor - badgeW, btnY + 1, badgeW, btnH - 2);
                    drawPillButton(g, badgeRect, clippedBadge, bs.bg(), bs.border(), bs.text());
                    rightCursor = badgeRect.x() - 4;
                }
            }
        }

        // Icon (mailbox_pending.png / mailbox.png or ItemStack)
        int iconX = leftCursor;
        int iconY = ih.y() + (ih.h() - 16) / 2;
        int mailboxPending = snapshot.dashboard().mailboxPending();
        drawEntryIcon(g, entry, iconX, iconY, mailboxPending);
        if (entry.isMailboxState() && mailboxPending > 0) {
            drawRedBadge(g, iconX + 8, iconY - 1, mailboxPending);
        }

        int textX = iconX + 20;
        int textW = rightCursor - textX - 4;
        if (textW > 6) {
            String title = (view != null && !view.title().isBlank()) ? view.title() : entry.title();
            String subtitle = (view != null && !view.subtitle().isBlank()) ? view.subtitle() : entry.summary();
            int titleY = ih.h() >= 32 ? ih.y() + 5 : ih.y() + (ih.h() - font.lineHeight) / 2;
            g.text(font, trimText(title, textW), textX, titleY, GOLD_BRIGHT, true);
            if (ih.h() >= 32 && !subtitle.isBlank()) {
                g.text(font, trimText(subtitle, textW), textX, ih.y() + 18, TEXT_MUTED, false);
            }
        }
        return tooltip;
    }

    private String renderInspectorContent(
            GuiGraphicsExtractor g,
            HubMenuModel.MenuSnapshot snapshot,
            HubMenuModel.Entry entry,
            HubMenuModel.PanelView view,
            boolean loading,
            int mouseX,
            int mouseY) {
        boolean hasInput = hasActivePanelInput(entry, view);
        int actionCount = inlineActionCount(entry, view);
        HubLayoutMath.Rect ic = layout.inspectorContentRect(hasInput, actionCount);
        g.fill(ic.x(), ic.y(), ic.right(), ic.bottom(), 0xC810141C);
        drawRectOutline(g, ic.x(), ic.y(), ic.w(), ic.h(), 0xFF2B3240);

        if (entry == null) {
            inspectorContentHeight = 0;
            inspectorScroll = 0;
            g.centeredText(
                    font,
                    Component.literal("左の一覧から項目を選択してください"),
                    ic.x() + ic.w() / 2,
                    ic.y() + ic.h() / 2 - 4,
                    TEXT_MUTED);
            return null;
        }

        BodyRenderResult measured = renderOrMeasureInspectorBody(null, snapshot, entry, view, loading, ic, 0, mouseX, mouseY);
        inspectorContentHeight = measured.totalHeight();
        int maxScroll = layout.inspectorMaxScroll(inspectorContentHeight, hasInput, actionCount);
        inspectorScroll = Math.max(0, Math.min(maxScroll, inspectorScroll));

        String tooltip = null;
        g.enableScissor(ic.x() + 1, ic.y() + 1, ic.right() - 1, ic.bottom() - 1);
        try {
            BodyRenderResult rendered =
                    renderOrMeasureInspectorBody(g, snapshot, entry, view, loading, ic, inspectorScroll, mouseX, mouseY);
            tooltip = rendered.tooltip();
        } finally {
            g.disableScissor();
        }

        if (maxScroll > 0) {
            HubLayoutMath.Rect sb = layout.inspectorScrollbarRect(hasInput, actionCount);
            int contentH = Math.max(1, inspectorContentHeight);
            int thumbH = Math.max(10, sb.h() * ic.h() / contentH);
            int travel = Math.max(1, sb.h() - thumbH);
            int thumbY = sb.y() + travel * inspectorScroll / maxScroll;
            g.fill(sb.x(), sb.y(), sb.right(), sb.bottom(), 0x8020242E);
            g.fill(sb.x() + 1, thumbY, sb.right() - 1, thumbY + thumbH, GOLD);
        }
        return tooltip;
    }

    private record BodyRenderResult(int totalHeight, String tooltip) {}

    /**
     * Single source of truth for inspector content layout: measures total height when {@code g == null}
     * and renders inside the scissored viewport when {@code g != null}.
     */
    private BodyRenderResult renderOrMeasureInspectorBody(
            GuiGraphicsExtractor g,
            HubMenuModel.MenuSnapshot snapshot,
            HubMenuModel.Entry entry,
            HubMenuModel.PanelView view,
            boolean loading,
            HubLayoutMath.Rect ic,
            int scrollY,
            int mouseX,
            int mouseY) {
        int padX = 7;
        int padY = 6;
        int innerW = Math.max(40, ic.w() - padX * 2 - layout.scrollbarWidth() - 4);
        int x = ic.x() + padX;
        int startY = ic.y() + padY;
        int y = startY - scrollY;
        String tooltip = null;

        if (!entry.inlineView()) {
            y = renderOrMeasureNonInlineOverview(g, snapshot, entry, x, y, innerW);
            return new BodyRenderResult(Math.max(0, (y + scrollY) - startY + padY), null);
        }

        if (view == null) {
            String msg = loading ? "サーバーから最新情報を取得中..." : "表示データを待機しています...";
            List<String> lines = wrapText(msg, Math.max(24, innerW - 16));
            int boxH = Math.max(26, lines.size() * (font.lineHeight + 2) + 10);
            if (g != null) {
                drawPillFrame(g, new HubLayoutMath.Rect(x, y, innerW, boxH), 0xCC16202C, 0xFF3A5270);
                g.fill(x + 1, y + 1, x + 4, y + boxH - 1, 0xFF58B8E8);
                int ty = y + 5;
                for (String line : lines) {
                    g.text(font, line, x + 9, ty, TEXT_PRIMARY, false);
                    ty += font.lineHeight + 2;
                }
            }
            y += boxH + 6;
            return new BodyRenderResult(Math.max(0, (y + scrollY) - startY + padY), null);
        }

        // 1. Optional notice banner
        if (!view.notice().isBlank()) {
            ToneStyle ts = toneStyle(view.noticeTone());
            List<String> lines = wrapText(view.notice(), Math.max(24, innerW - 14));
            int boxH = Math.max(20, lines.size() * (font.lineHeight + 2) + 8);
            if (g != null) {
                drawPillFrame(g, new HubLayoutMath.Rect(x, y, innerW, boxH), ts.bg(), ts.border());
                g.fill(x + 1, y + 1, x + 4, y + boxH - 1, ts.accent());
                int ty = y + 4;
                for (String line : lines) {
                    g.text(font, line, x + 8, ty, ts.text(), false);
                    ty += font.lineHeight + 2;
                }
            }
            y += boxH + 6;
        }

        // 2. KPI Metric cards (up to 4 cards in 2-column grid)
        int metricCount = Math.min(4, view.metrics().size());
        if (metricCount > 0) {
            int cols = innerW >= 180 ? 2 : 1;
            int gapX = 6;
            int gapY = 5;
            int cardW = cols == 2 ? (innerW - gapX) / 2 : innerW;
            int cardH = 29;
            for (int i = 0; i < metricCount; i++) {
                HubMenuModel.PanelMetric metric = view.metrics().get(i);
                int col = i % cols;
                int row = i / cols;
                int cx = x + col * (cardW + gapX);
                int cy = y + row * (cardH + gapY);
                if (g != null) {
                    ToneStyle ts = toneStyle(metric.tone());
                    drawPillFrame(g, new HubLayoutMath.Rect(cx, cy, cardW, cardH), 0xCC181E2A, 0xFF2F384A);
                    g.fill(cx + 1, cy + 1, cx + 4, cy + cardH - 1, ts.accent());
                    int availTextW = Math.max(12, cardW - 12);
                    g.text(font, trimText(metric.label(), availTextW), cx + 7, cy + 4, TEXT_MUTED, false);
                    int valColor = "info".equals(metric.tone()) ? TEXT_PRIMARY : ts.text();
                    g.text(font, trimText(metric.value(), availTextW), cx + 7, cy + 16, valColor, true);
                }
            }
            int metricRows = (metricCount + cols - 1) / cols;
            y += metricRows * cardH + Math.max(0, metricRows - 1) * gapY + 7;
        }

        // 3. Sections & zebra-striped rows
        for (HubMenuModel.PanelSection section : view.sections()) {
            if (g != null) {
                g.text(font, trimText(section.heading(), innerW), x, y, GOLD, true);
                g.fill(x, y + font.lineHeight + 2, x + innerW, y + font.lineHeight + 3, 0xFF394254);
            }
            y += font.lineHeight + 5;

            List<HubMenuModel.PanelRow> rows = section.rows();
            if (rows.isEmpty()) {
                if (g != null) {
                    g.text(font, "項目はありません", x + 6, y + 2, TEXT_DIM, false);
                }
                y += font.lineHeight + 6;
                continue;
            }

            int clipX = ic.x() + 1;
            int clipY = ic.y() + 1;
            int clipR = ic.right() - 1;
            int clipB = ic.bottom() - 1;
            for (int r = 0; r < rows.size(); r++) {
                HubMenuModel.PanelRow row = rows.get(r);
                boolean clickable = row.hasAction();
                int arrowReserve = clickable ? font.width("▶") + 8 : 0;
                List<String> subLines = row.subtext().isBlank()
                        ? List.of()
                        : wrapText(row.subtext(), Math.max(20, innerW - 18 - arrowReserve));
                int rowH = 4 + font.lineHeight + (subLines.isEmpty() ? 0 : 2 + subLines.size() * (font.lineHeight + 1)) + 4;
                if (g != null) {
                    int hitX = Math.max(clipX, x);
                    int hitY = Math.max(clipY, y);
                    int hitR = Math.min(clipR, x + innerW);
                    int hitB = Math.min(clipB, y + rowH);
                    HubLayoutMath.Rect hitRect = (hitR > hitX && hitB > hitY)
                            ? new HubLayoutMath.Rect(hitX, hitY, hitR - hitX, hitB - hitY)
                            : EMPTY_RECT;
                    boolean rowHover = clickable && hitRect.w() > 0 && hitRect.contains(mouseX, mouseY);
                    if (clickable && hitRect.w() > 0) {
                        rowActionRects.add(new RowActionHitRect(hitRect, row.actionId()));
                    }

                    ToneStyle rowTs = toneStyle(row.tone());
                    boolean highlighted = !"info".equals(row.tone());
                    int rowBg = rowHover
                            ? 0x8824364B
                            : (highlighted
                                    ? (r % 2 == 0 ? 0x661B2635 : 0x55182230)
                                    : (clickable
                                            ? (r % 2 == 0 ? 0x701A2331 : 0x55141B27)
                                            : (r % 2 == 0 ? 0x66171D28 : 0x3311161F)));
                    g.fill(x, y, x + innerW, y + rowH, rowBg);
                    if (clickable) {
                        drawRectOutline(g, x, y, innerW, rowH, rowHover ? GOLD_BRIGHT : 0xFF3E5068);
                    }
                    if (highlighted) {
                        g.fill(x, y, x + 2, y + rowH, rowTs.accent());
                    }
                    g.fill(x + 4, y + 6, x + 8, y + 10, rowTs.accent());

                    int maxValW = Math.min(font.width(row.value()), Math.max(32, (int) ((innerW - arrowReserve) * 0.48)));
                    String valStr = trimText(row.value(), maxValW);
                    int valW = font.width(valStr);
                    int labelW = Math.max(20, innerW - 18 - valW - arrowReserve);
                    String labelStr = trimText(row.label(), labelW);

                    g.text(font, labelStr, x + 12, y + 4, rowHover ? GOLD_BRIGHT : TEXT_PRIMARY, false);
                    int valColor = highlighted ? rowTs.text() : TEXT_PRIMARY;
                    g.text(font, valStr, x + innerW - 4 - arrowReserve - valW, y + 4, valColor, true);
                    if (clickable) {
                        g.text(
                                font,
                                "▶",
                                x + innerW - 4 - font.width("▶"),
                                y + 4,
                                rowHover ? GOLD_BRIGHT : TEXT_MUTED,
                                false);
                    }
                    if (rowHover && tooltip == null) {
                        tooltip = row.label() + " — クリックで選択";
                    }

                    int sy = y + 4 + font.lineHeight + 2;
                    for (String subLine : subLines) {
                        g.text(font, subLine, x + 12, sy, TEXT_MUTED, false);
                        sy += font.lineHeight + 1;
                    }
                }
                y += rowH + 1;
            }
            y += 6;
        }

        return new BodyRenderResult(Math.max(0, (y + scrollY) - startY + padY), tooltip);
    }

    private int renderOrMeasureNonInlineOverview(
            GuiGraphicsExtractor g,
            HubMenuModel.MenuSnapshot snapshot,
            HubMenuModel.Entry entry,
            int x,
            int y,
            int innerW) {
        String catTitle = entry.category();
        for (HubMenuModel.Category cat : snapshot.categories()) {
            if (cat.id().equals(entry.category())) {
                catTitle = cat.title();
                break;
            }
        }
        String hint = entry.commandHint();
        int pillRowH = 16;
        if (g != null) {
            int px = x;
            int avail = innerW;
            if (entry.opOnly() && avail >= 32) {
                String opText = "OP専用";
                int opW = Math.min(avail, font.width(opText) + 10);
                drawPillButton(g, new HubLayoutMath.Rect(px, y, opW, pillRowH), opText, OP_PILL_BG, OP_ACCENT_RED, OP_TAB_TEXT);
                px += opW + 5;
                avail = innerW - (px - x);
            }
            if (avail >= 24) {
                int catW = Math.min(avail, font.width(catTitle) + 10);
                drawPillButton(g, new HubLayoutMath.Rect(px, y, catW, pillRowH), catTitle, 0xFF1F2736, 0xFF47546B, GOLD);
                px += catW + 5;
                avail = innerW - (px - x);
            }
            if (!hint.isBlank() && avail >= 36) {
                int hintW = Math.min(avail, font.width(hint) + 10);
                drawPillButton(g, new HubLayoutMath.Rect(px, y, hintW, pillRowH), hint, 0xFF17222B, 0xFF3E6882, 0xFF8CD3FF);
            }
        }
        y += pillRowH + 7;

        String detailText = entry.detail().isBlank() ? entry.summary() : entry.detail();
        List<String> lines = wrapText(detailText, Math.max(24, innerW - 14));
        int cardH = Math.max(32, lines.size() * (font.lineHeight + 3) + 12);
        if (g != null) {
            drawPillFrame(g, new HubLayoutMath.Rect(x, y, innerW, cardH), 0xCC171D28, 0xFF354052);
            int ty = y + 6;
            for (String line : lines) {
                g.text(font, line, x + 7, ty, TEXT_PRIMARY, false);
                ty += font.lineHeight + 3;
            }
        }
        y += cardH + 7;

        String guide = entry.keepOpen()
                ? "下のボタンから実行します（この画面は閉じません）"
                : "下のボタンから専用画面を開きます";
        List<String> guideLines = wrapText(guide, Math.max(24, innerW - 14));
        int guideH = Math.max(22, guideLines.size() * (font.lineHeight + 2) + 8);
        if (g != null) {
            ToneStyle ts = toneStyle("info");
            drawPillFrame(g, new HubLayoutMath.Rect(x, y, innerW, guideH), ts.bg(), ts.border());
            g.fill(x + 1, y + 1, x + 4, y + guideH - 1, ts.accent());
            int gy = y + 4;
            for (String line : guideLines) {
                g.text(font, line, x + 8, gy, ts.text(), false);
                gy += font.lineHeight + 2;
            }
        }
        y += guideH + 4;
        return y;
    }

    private String renderInspectorFooter(
            GuiGraphicsExtractor g,
            HubMenuModel.Entry entry,
            HubMenuModel.PanelView view,
            int mouseX,
            int mouseY) {
        int actionCount = inlineActionCount(entry, view);
        HubLayoutMath.Rect ifoot = layout.inspectorFooterRect(actionCount);
        g.fill(ifoot.x(), ifoot.y(), ifoot.right(), ifoot.bottom(), 0xDD131822);
        drawRectOutline(g, ifoot.x(), ifoot.y(), ifoot.w(), ifoot.h(), 0xFF3E4656);

        if (entry == null) {
            return null;
        }

        if (!entry.inlineView()) {
            int btnH = Math.min(22, Math.max(16, ifoot.h() - 8));
            int btnY = ifoot.y() + (ifoot.h() - btnH) / 2;
            String label = entry.keepOpen() ? "実行" : "画面を開く";
            int btnW = Math.min(ifoot.w() - 12, Math.max(88, font.width(label) + 24));
            inspExecRect = new HubLayoutMath.Rect(ifoot.right() - 6 - btnW, btnY, btnW, btnH);
            boolean hover = inspExecRect.contains(mouseX, mouseY);
            drawPillButton(
                    g,
                    inspExecRect,
                    label,
                    hover ? 0xFF37895A : EXEC_GREEN,
                    hover ? 0xFF83F2B0 : EXEC_GREEN_BORDER,
                    0xFFFFFFFF);
            return hover ? (entry.keepOpen() ? "画面を閉じずに実行" : "専用画面を開いてメニューを閉じる") : null;
        }

        if (view == null || view.actions().isEmpty()) {
            g.text(
                    font,
                    "右上の [更新] で最新状態を取得できます",
                    ifoot.x() + 8,
                    ifoot.y() + (ifoot.h() - font.lineHeight) / 2 + 1,
                    TEXT_MUTED,
                    false);
            return null;
        }

        List<HubMenuModel.PanelAction> actions = view.actions();
        int count = Math.min(8, actions.size());
        if (count <= 4) {
            int btnH = Math.min(22, Math.max(16, ifoot.h() - 8));
            int btnY = ifoot.y() + (ifoot.h() - btnH) / 2;
            return renderFooterActionRow(g, ifoot, actions.subList(0, count), btnY, btnH, mouseX, mouseY);
        }

        int padY = ifoot.h() >= 48 ? 4 : 3;
        int rowGap = ifoot.h() >= 48 ? 4 : 2;
        int btnH = Math.max(14, (ifoot.h() - padY * 2 - rowGap) / 2);
        int topY = ifoot.y() + padY;
        int bottomY = topY + btnH + rowGap;
        String tip1 = renderFooterActionRow(g, ifoot, actions.subList(0, 4), topY, btnH, mouseX, mouseY);
        String tip2 = renderFooterActionRow(g, ifoot, actions.subList(4, count), bottomY, btnH, mouseX, mouseY);
        return firstNonNull(tip1, tip2);
    }

    private String renderFooterActionRow(
            GuiGraphicsExtractor g,
            HubLayoutMath.Rect ifoot,
            List<HubMenuModel.PanelAction> rowActions,
            int rowY,
            int btnH,
            int mouseX,
            int mouseY) {
        int count = rowActions.size();
        if (count == 0) {
            return null;
        }
        int gap = 4;
        int padX = 6;
        int availW = Math.max(0, ifoot.w() - padX * 2);
        int[] preferred = new int[count];
        for (int i = 0; i < count; i++) {
            int minW = count == 1 ? 104 : 28;
            preferred[i] = Math.max(minW, font.width(rowActions.get(i).label()) + 14);
        }
        int[] widths = HubLayoutMath.distributeFooterButtonWidths(preferred, availW, gap);

        String tooltip = null;
        int cursorX = ifoot.x() + padX;
        int limitRight = ifoot.right() - padX;
        for (int i = 0; i < count; i++) {
            int maxAvail = limitRight - cursorX;
            if (maxAvail <= 0) {
                break;
            }
            int w = Math.min(widths[i], maxAvail);
            if (w <= 0) {
                continue;
            }
            HubMenuModel.PanelAction action = rowActions.get(i);
            HubLayoutMath.Rect rect = new HubLayoutMath.Rect(cursorX, rowY, w, btnH);
            footerActionRects.add(new ActionHitRect(rect, action));
            boolean hover = action.enabled() && rect.contains(mouseX, mouseY);
            drawActionButton(g, rect, action, hover);
            if (hover) {
                tooltip = action.label();
            }
            cursorX = rect.right() + gap;
        }
        return tooltip;
    }

    private void drawActionButton(
            GuiGraphicsExtractor g, HubLayoutMath.Rect rect, HubMenuModel.PanelAction action, boolean hover) {
        if (!action.enabled()) {
            drawPillButton(g, rect, action.label(), 0xFF1A1E26, 0xFF323844, TEXT_DIM);
            return;
        }
        switch (action.style()) {
            case "primary" ->
                drawPillButton(
                        g,
                        rect,
                        action.label(),
                        hover ? 0xFF2F855D : 0xFF236647,
                        hover ? 0xFF7AF0B4 : 0xFF52CC8E,
                        0xFFFFFFFF);
            case "danger" ->
                drawPillButton(
                        g,
                        rect,
                        action.label(),
                        hover ? 0xFF8C3136 : 0xFF6B2428,
                        hover ? 0xFFFF888C : 0xFFE06066,
                        0xFFFFFFFF);
            default ->
                drawPillButton(
                        g,
                        rect,
                        action.label(),
                        hover ? 0xFF2E3A4D : 0xFF212936,
                        hover ? GOLD : 0xFF5A6880,
                        TEXT_PRIMARY);
        }
    }

    private void clearInspectorHitRects() {
        inspBackRect = EMPTY_RECT;
        inspPinRect = EMPTY_RECT;
        inspRefreshRect = EMPTY_RECT;
        inspExecRect = EMPTY_RECT;
        footerActionRects.clear();
        rowActionRects.clear();
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        double mx = event.x();
        double my = event.y();
        if (searchBox != null && !searchBox.isMouseOver(mx, my)) {
            searchBox.setFocused(false);
        }
        if (panelInputBox != null && !panelInputBox.isMouseOver(mx, my)) {
            panelInputBox.setFocused(false);
        }
        if (super.mouseClicked(event, doubled)) {
            if (panelInputBox != null && panelInputBox.visible && panelInputBox.isMouseOver(mx, my)) {
                if (searchBox != null) {
                    searchBox.setFocused(false);
                }
                setFocused(panelInputBox);
            } else if (searchBox != null && searchBox.isMouseOver(mx, my)) {
                if (panelInputBox != null) {
                    panelInputBox.setFocused(false);
                }
                setFocused(searchBox);
            }
            return true;
        }
        if (layout == null) {
            return false;
        }
        HubMenuState state = HubClientMod.state();
        HubMenuModel.MenuSnapshot snapshot = state.snapshot();
        if (snapshot == null) {
            return false;
        }
        int button = event.button();

        if (button == 0) {
            if (closeRect.contains(mx, my)) {
                onClose();
                return true;
            }
            if (vanillaRect.contains(mx, my)) {
                openVanillaChestFallback();
                return true;
            }
            if (refreshRect.contains(mx, my)) {
                HubNetworking.sendRefreshRequest();
                return true;
            }
            if (dayRect.contains(mx, my)) {
                openEntryInInspector("adventure", "difficulty");
                return true;
            }
            if (mailboxRect.contains(mx, my)) {
                String targetId = state.hasPendingMailbox() ? HubMenuState.MAILBOX_CLAIM_ID : "fugu_mailbox";
                if (state.findEntry(targetId).isEmpty()) {
                    targetId = HubMenuState.MAILBOX_CLAIM_ID;
                }
                openEntryInInspector("rewards", targetId);
                return true;
            }
            if (balanceRect.contains(mx, my)) {
                openEntryInInspector("economy", "fugu_balance");
                return true;
            }

            if (!state.searchQuery().isEmpty() && clearSearchRect.contains(mx, my)) {
                if (searchBox != null) {
                    searchBox.setValue("");
                } else {
                    state.setSearchQuery("");
                }
                gridScroll = 0;
                inspectorScroll = 0;
                ensureValidSelection();
                maybeAutoInspectSelected();
                return true;
            }

            // Tabs
            List<HubMenuModel.Category> categories = snapshot.categories();
            int tabCount = 1 + categories.size();
            if (layout.tabBar().contains(mx, my)) {
                for (int i = 0; i < tabCount; i++) {
                    HubLayoutMath.Rect tr = layout.tabRect(i, tabCount);
                    if (tr.contains(mx, my)) {
                        String tabId = (i == 0) ? HubMenuState.HOME_TAB : categories.get(i - 1).id();
                        selectTab(tabId);
                        return true;
                    }
                }
            }

            // Inspector controls (visible in 2-pane mode or when narrow inspector is open)
            if (layout.twoPane() || state.isNarrowInspectorOpen()) {
                if (!layout.twoPane() && inspBackRect.contains(mx, my)) {
                    state.setNarrowInspectorOpen(false);
                    syncPanelInputBoxVisibilityAndBounds();
                    return true;
                }
                Optional<HubMenuModel.Entry> selectedOpt = state.selectedEntry();
                if (selectedOpt.isPresent()) {
                    HubMenuModel.Entry selected = selectedOpt.get();
                    if (inspPinRect.contains(mx, my)) {
                        HubClientMod.togglePinAndSave(selected.id());
                        return true;
                    }
                    if (selected.inlineView() && inspRefreshRect.contains(mx, my)) {
                        requestInspect(selected);
                        return true;
                    }
                    if (!selected.inlineView() && inspExecRect.contains(mx, my)) {
                        executeEntry(selected);
                        return true;
                    }
                    if (selected.inlineView()) {
                        for (RowActionHitRect hit : rowActionRects) {
                            if (hit.rect().contains(mx, my)) {
                                pendingPanelInputSync = true;
                                state.markPanelLoading(selected.id());
                                HubNetworking.sendPanelAction(selected.id(), hit.actionId(), currentPanelInput());
                                return true;
                            }
                        }
                        for (ActionHitRect hit : footerActionRects) {
                            if (hit.rect().contains(mx, my) && hit.action().enabled()) {
                                if ("hud".equals(selected.id()) && "open_hud_editor".equals(hit.action().id())) {
                                    if (minecraft != null && minecraft.gui != null) {
                                        minecraft.gui.setScreen(
                                                new CombatHudLayoutScreen(this, CombatHudLayout.HudPart.JUKEBOX_HUD));
                                    }
                                    return true;
                                }
                                pendingPanelInputSync = true;
                                state.markPanelLoading(selected.id());
                                HubNetworking.sendPanelAction(selected.id(), hit.action().id(), currentPanelInput());
                                return true;
                            }
                        }
                    }
                }
            }
        }

        // Left list pane cards
        if (layout.twoPane() || !state.isNarrowInspectorOpen()) {
            HubLayoutMath.Rect listPane = layout.listPane();
            if (listPane.contains(mx, my)) {
                List<HubMenuModel.Entry> visible = state.visibleEntries();
                for (int i = 0; i < visible.size(); i++) {
                    HubLayoutMath.Rect card = layout.cardRect(i, gridScroll);
                    if (card.bottom() <= listPane.y() || card.y() >= listPane.bottom()) {
                        continue;
                    }
                    if (card.contains(mx, my)) {
                        HubMenuModel.Entry entry = visible.get(i);
                        if (button == 1) {
                            HubClientMod.togglePinAndSave(entry.id());
                            return true;
                        }
                        if (button == 0) {
                            HubLayoutMath.Rect starRect = starRectForCard(card);
                            if (starRect.contains(mx, my)) {
                                HubClientMod.togglePinAndSave(entry.id());
                                return true;
                            }
                            long now = System.currentTimeMillis();
                            boolean isDouble = (doubled || (entry.id().equals(lastClickEntryId) && now - lastClickTimeMs <= DOUBLE_CLICK_MS));
                            state.setSelectedEntryId(entry.id());
                            inspectorScroll = 0;
                            panelInputDirtyByUser = false;
                            pendingPanelInputSync = false;
                            if (!layout.twoPane()) {
                                state.setNarrowInspectorOpen(true);
                            }
                            lastClickEntryId = entry.id();
                            lastClickTimeMs = now;
                            if (entry.inlineView()) {
                                requestInspect(entry);
                            } else if (isDouble) {
                                executeEntry(entry);
                            }
                            syncPanelInputBoxState(true);
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (layout == null) {
            return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
        }
        HubMenuState state = HubClientMod.state();
        int step = vertical > 0 ? -18 : 18;
        if ((layout.twoPane() || !state.isNarrowInspectorOpen()) && layout.listPane().contains(mouseX, mouseY)) {
            int maxScroll = layout.maxScroll(state.visibleEntries().size());
            gridScroll = Math.max(0, Math.min(maxScroll, gridScroll + step));
            return true;
        }
        if ((layout.twoPane() || state.isNarrowInspectorOpen()) && layout.inspectorPane().contains(mouseX, mouseY)) {
            HubMenuModel.Entry entry = state.selectedEntry().orElse(null);
            HubMenuModel.PanelView view = matchingPanelView(state, entry);
            boolean hasInput = hasActivePanelInput(entry, view);
            int actionCount = inlineActionCount(entry, view);
            int maxScroll = layout.inspectorMaxScroll(inspectorContentHeight, hasInput, actionCount);
            inspectorScroll = Math.max(0, Math.min(maxScroll, inspectorScroll + step));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (panelInputBox != null && panelInputBox.visible && panelInputBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                return super.keyPressed(event);
            }
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                HubMenuState state = HubClientMod.state();
                HubMenuModel.Entry entry = state.selectedEntry().orElse(null);
                HubMenuModel.PanelView view = matchingPanelView(state, entry);
                HubMenuModel.PanelAction action = findPrimaryOrFirstEnabledAction(view);
                if (entry != null && action != null) {
                    pendingPanelInputSync = true;
                    state.markPanelLoading(entry.id());
                    HubNetworking.sendPanelAction(entry.id(), action.id(), currentPanelInput());
                }
                return true;
            }
            super.keyPressed(event);
            return true;
        }

        if (searchBox != null && searchBox.isFocused() && key != GLFW.GLFW_KEY_ESCAPE) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                Optional<HubMenuModel.Entry> selected = HubClientMod.state().selectedEntry();
                if (selected.isPresent()) {
                    HubMenuModel.Entry entry = selected.get();
                    if (entry.inlineView()) {
                        if (layout != null && !layout.twoPane()) {
                            HubClientMod.state().setNarrowInspectorOpen(true);
                        }
                        requestInspect(entry);
                    } else {
                        executeEntry(entry);
                    }
                }
                return true;
            }
            super.keyPressed(event);
            return true;
        }

        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            Optional<HubMenuModel.Entry> selected = HubClientMod.state().selectedEntry();
            if (selected.isPresent()) {
                HubMenuModel.Entry entry = selected.get();
                if (entry.inlineView()) {
                    if (layout != null && !layout.twoPane()) {
                        HubClientMod.state().setNarrowInspectorOpen(true);
                    }
                    requestInspect(entry);
                } else {
                    executeEntry(entry);
                }
                return true;
            }
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void openEntryInInspector(String tabId, String entryId) {
        HubMenuState state = HubClientMod.state();
        if (searchBox != null && !searchBox.getValue().isEmpty()) {
            syncingSearchBox = true;
            try {
                searchBox.setValue("");
            } finally {
                syncingSearchBox = false;
            }
        }
        state.setSearchQuery("");
        state.setActiveTab(tabId);
        if (state.findEntry(entryId).isPresent()) {
            state.setSelectedEntryId(entryId);
        } else {
            ensureValidSelection();
        }
        gridScroll = 0;
        inspectorScroll = 0;
        if (layout != null && !layout.twoPane()) {
            state.setNarrowInspectorOpen(true);
        }
        Optional<HubMenuModel.Entry> selected = state.selectedEntry();
        if (selected.isPresent() && selected.get().inlineView()) {
            requestInspect(selected.get());
        }
    }

    private void maybeAutoInspectSelected() {
        HubMenuState state = HubClientMod.state();
        Optional<HubMenuModel.Entry> opt = state.selectedEntry();
        if (opt.isEmpty()) {
            return;
        }
        HubMenuModel.Entry entry = opt.get();
        if (!entry.inlineView()) {
            return;
        }
        HubMenuModel.PanelView view = state.activePanelView();
        if (view != null && view.entryId().equals(entry.id())) {
            return;
        }
        if (state.isLoadingPanel(entry.id())) {
            return;
        }
        requestInspect(entry);
    }

    private void requestInspect(HubMenuModel.Entry entry) {
        if (entry == null || !entry.inlineView()) {
            return;
        }
        HubClientMod.state().markPanelLoading(entry.id());
        HubNetworking.sendInspect(entry.id());
    }

    private void executeEntry(HubMenuModel.Entry entry) {
        if (entry == null) {
            return;
        }
        if ("hud_layout".equals(entry.id())) {
            if (minecraft != null && minecraft.gui != null) {
                minecraft.gui.setScreen(
                        new CombatHudLayoutScreen(this, CombatHudLayout.HudPart.JUKEBOX_HUD));
            }
            return;
        }
        HubNetworking.sendExecute(entry.id());
        if (!entry.keepOpen()) {
            onClose();
        }
    }

    private void openVanillaChestFallback() {
        if (minecraft != null && minecraft.player != null && minecraft.player.connection != null) {
            minecraft.player.connection.sendCommand("menu chest");
        }
        onClose();
    }

    private void ensureValidSelection() {
        HubMenuState state = HubClientMod.state();
        List<HubMenuModel.Entry> visible = state.visibleEntries();
        if (visible.isEmpty()) {
            state.setSelectedEntryId(null);
            return;
        }
        String current = state.selectedEntryId();
        if (current != null) {
            for (HubMenuModel.Entry e : visible) {
                if (e.id().equals(current)) {
                    return;
                }
            }
        }
        state.setSelectedEntryId(visible.get(0).id());
    }

    private void clampScroll() {
        if (layout == null) {
            return;
        }
        int maxScroll = layout.maxScroll(HubClientMod.state().visibleEntries().size());
        gridScroll = Math.max(0, Math.min(maxScroll, gridScroll));
    }

    private void drawEntryIcon(
            GuiGraphicsExtractor g, HubMenuModel.Entry entry, int x, int y, int mailboxPending) {
        if (entry.isMailboxState()) {
            drawMailboxIcon(g, x, y, mailboxPending);
        } else {
            g.item(resolveItemStack(entry.icon()), x, y);
        }
    }

    private static void drawMailboxIcon(GuiGraphicsExtractor g, int x, int y, int mailboxPending) {
        Identifier tex = mailboxPending > 0 ? MAILBOX_PENDING_TEX : MAILBOX_TEX;
        g.blit(RenderPipelines.GUI_TEXTURED, tex, x, y, 0f, 0f, 16, 16, 16, 16, 16, 16);
    }

    private void drawRedBadge(GuiGraphicsExtractor g, int x, int y, int count) {
        if (count <= 0) {
            return;
        }
        String label = count > 99 ? "99+" : String.valueOf(count);
        int bw = Math.max(8, Math.round(font.width(label) * 0.7f) + 3);
        int bh = 8;
        g.fill(x, y, x + bw, y + bh, BADGE_RED);
        var pose = g.pose();
        pose.pushMatrix();
        pose.translate(x + 1.5f, y + 1f);
        pose.scale(0.7f, 0.7f);
        g.text(font, label, 0, 0, 0xFFFFFFFF, false);
        pose.popMatrix();
    }

    private ItemStack resolveItemStack(String iconId) {
        if (iconId == null || iconId.isBlank()) {
            return new ItemStack(Items.PAPER);
        }
        return itemCache.computeIfAbsent(
                iconId,
                key -> {
                    Identifier id = Identifier.tryParse(key);
                    if (id != null && BuiltInRegistries.ITEM.containsKey(id)) {
                        Item item = BuiltInRegistries.ITEM.getValue(id);
                        if (item != Items.AIR) {
                            return new ItemStack(item);
                        }
                    }
                    return new ItemStack(Items.PAPER);
                });
    }

    private static Identifier backgroundTexture(String bgKey) {
        String normalized = switch (bgKey == null ? "" : bgKey) {
            case "stone", "husbandry", "adventure", "nether", "end" -> bgKey;
            default -> "adventure";
        };
        return Identifier.fromNamespaceAndPath(
                "minecraft", "textures/gui/advancements/backgrounds/" + normalized + ".png");
    }

    private static ToneStyle toneStyle(String tone) {
        return switch (tone == null ? "" : tone) {
            case "ok" -> new ToneStyle(0xFF4CD98B, 0xCC132B1F, 0xFF39A86A, 0xFFB8F7D0);
            case "warn" -> new ToneStyle(0xFFF2A93B, 0xCC2E2212, 0xFFD18A28, 0xFFFFDF9E);
            case "danger" -> new ToneStyle(0xFFE85252, 0xCC331518, 0xFFC73A3A, 0xFFFFB8B8);
            default -> new ToneStyle(0xFF58B8E8, 0xCC152230, 0xFF3C7DA3, 0xFFB5E5FF);
        };
    }

    private static HubLayoutMath.Rect starRectForCard(HubLayoutMath.Rect card) {
        return new HubLayoutMath.Rect(card.right() - 14, card.y() + 2, 12, 12);
    }

    private void drawPillButton(
            GuiGraphicsExtractor g,
            HubLayoutMath.Rect rect,
            String label,
            int fillArgb,
            int borderArgb,
            int textArgb) {
        drawPillFrame(g, rect, fillArgb, borderArgb);
        String clipped = trimText(label, Math.max(0, rect.w() - 6));
        int tx = rect.x() + Math.max(2, (rect.w() - font.width(clipped)) / 2);
        int ty = rect.y() + Math.max(1, (rect.h() - font.lineHeight) / 2 + 1);
        g.text(font, clipped, tx, ty, textArgb, false);
    }

    private static void drawPillFrame(
            GuiGraphicsExtractor g, HubLayoutMath.Rect rect, int fillArgb, int borderArgb) {
        g.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), fillArgb);
        drawRectOutline(g, rect.x(), rect.y(), rect.w(), rect.h(), borderArgb);
    }

    private static void drawRectOutline(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int argb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + 1, argb);
        g.fill(x, y + h - 1, x + w, y + h, argb);
        g.fill(x, y, x + 1, y + h, argb);
        g.fill(x + w - 1, y, x + w, y + h, argb);
    }

    private String trimText(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    private List<String> wrapText(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        String[] paragraphs = text.split("\\r?\\n", -1);
        for (String paragraph : paragraphs) {
            if (paragraph.isEmpty()) {
                lines.add("");
                continue;
            }
            String remaining = paragraph;
            while (!remaining.isEmpty()) {
                if (font.width(remaining) <= maxWidth) {
                    lines.add(remaining);
                    break;
                }
                String slice = font.plainSubstrByWidth(remaining, maxWidth, false);
                if (slice.isEmpty()) {
                    slice = remaining.substring(0, 1);
                }
                lines.add(slice);
                remaining = remaining.substring(slice.length());
            }
        }
        return lines;
    }

    private void syncPanelInputBoxVisibilityAndBounds() {
        if (panelInputBox == null || layout == null) {
            return;
        }
        HubMenuState state = HubClientMod.state();
        boolean inspectorVisible = state.snapshot() != null && (layout.twoPane() || state.isNarrowInspectorOpen());
        HubMenuModel.Entry entry = state.selectedEntry().orElse(null);
        HubMenuModel.PanelView view = matchingPanelView(state, entry);
        boolean showInput = inspectorVisible && hasActivePanelInput(entry, view);
        panelInputBox.visible = showInput;
        panelInputBox.active = showInput;
        panelInputBox.setEditable(showInput);
        if (showInput) {
            HubLayoutMath.Rect ir = layout.inspectorInputRect(true, inlineActionCount(entry, view));
            panelInputBox.setX(ir.x());
            panelInputBox.setY(ir.y());
            panelInputBox.setWidth(Math.max(20, ir.w()));
            panelInputBox.setHeight(ir.h());
        } else {
            panelInputBox.setFocused(false);
            if (getFocused() == panelInputBox) {
                setFocused(null);
            }
        }
    }

    private void syncPanelInputBoxState(boolean syncValue) {
        syncPanelInputBoxVisibilityAndBounds();
        if (panelInputBox == null || !syncValue) {
            return;
        }
        HubMenuState state = HubClientMod.state();
        HubMenuModel.Entry entry = state.selectedEntry().orElse(null);
        HubMenuModel.PanelView view = matchingPanelView(state, entry);
        if (view == null || view.input() == null) {
            String entryId = entry == null ? null : entry.id();
            if (!Objects.equals(entryId, lastPanelInputEntryId)) {
                lastPanelInputEntryId = entryId;
                lastSyncedServerInputValue = null;
                panelInputDirtyByUser = false;
                pendingPanelInputSync = false;
            }
            return;
        }
        HubMenuModel.PanelInput input = view.input();
        boolean sameEntry = Objects.equals(view.entryId(), lastPanelInputEntryId);
        panelInputBox.setMaxLength(input.maxLength());
        panelInputBox.setHint(Component.literal(input.placeholder()));
        boolean serverChangedValue = !Objects.equals(input.value(), lastSyncedServerInputValue);
        boolean userEditing = panelInputBox.isFocused() || panelInputDirtyByUser;
        if (!sameEntry || !userEditing || serverChangedValue || pendingPanelInputSync) {
            syncingPanelInput = true;
            try {
                panelInputBox.setValue(clampByCodePoints(input.value(), input.maxLength()));
            } finally {
                syncingPanelInput = false;
            }
            panelInputDirtyByUser = false;
            pendingPanelInputSync = false;
        }
        lastPanelInputEntryId = view.entryId();
        lastSyncedServerInputValue = input.value();
    }

    private String currentPanelInput() {
        if (panelInputBox == null || !panelInputBox.visible) {
            return "";
        }
        return HubProtocolClient.sanitizePanelInput(panelInputBox.getValue());
    }

    private static HubMenuModel.PanelView matchingPanelView(HubMenuState state, HubMenuModel.Entry entry) {
        if (state == null || entry == null || !entry.inlineView()) {
            return null;
        }
        HubMenuModel.PanelView view = state.activePanelView();
        return (view != null && view.entryId().equals(entry.id())) ? view : null;
    }

    private static boolean hasActivePanelInput(HubMenuModel.Entry entry, HubMenuModel.PanelView view) {
        return entry != null && entry.inlineView() && view != null && view.input() != null;
    }

    private static int inlineActionCount(HubMenuModel.Entry entry, HubMenuModel.PanelView view) {
        return (entry != null && entry.inlineView() && view != null) ? view.actions().size() : 0;
    }

    private static HubMenuModel.PanelAction findPrimaryOrFirstEnabledAction(HubMenuModel.PanelView view) {
        if (view == null || view.actions().isEmpty()) {
            return null;
        }
        HubMenuModel.PanelAction firstEnabled = null;
        for (HubMenuModel.PanelAction action : view.actions()) {
            if (!action.enabled()) {
                continue;
            }
            if ("primary".equals(action.style())) {
                return action;
            }
            if (firstEnabled == null) {
                firstEnabled = action;
            }
        }
        return firstEnabled;
    }

    private static String clampByCodePoints(String raw, int maxCodePoints) {
        if (raw == null || raw.isEmpty() || maxCodePoints <= 0) {
            return "";
        }
        if (raw.codePointCount(0, raw.length()) <= maxCodePoints) {
            return raw;
        }
        int end = raw.offsetByCodePoints(0, maxCodePoints);
        return raw.substring(0, end);
    }

    private static String firstNonNull(String first, String second) {
        return first != null ? first : second;
    }
}

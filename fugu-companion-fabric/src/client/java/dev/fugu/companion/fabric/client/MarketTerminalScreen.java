package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.market.MarketAction;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.market.MarketLayoutMath.Layout;
import dev.fugu.companion.client.market.MarketLayoutMath.PriceBounds;
import dev.fugu.companion.client.market.MarketLayoutMath.Rect;
import dev.fugu.companion.client.market.MarketSnapshot;
import dev.fugu.companion.client.market.MarketSnapshot.CandleBar;
import dev.fugu.companion.client.market.MarketSnapshot.DividendSummary;
import dev.fugu.companion.client.market.MarketSnapshot.HoldingRow;
import dev.fugu.companion.client.market.MarketSnapshot.InstrumentRow;
import dev.fugu.companion.client.market.MarketSnapshot.BoardCatalogRow;
import dev.fugu.companion.client.market.MarketSnapshot.NewsRow;
import dev.fugu.companion.client.market.MarketSnapshot.PendingRow;
import dev.fugu.companion.client.market.MarketSnapshot.TradeRow;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C Minecraft-native 2-container stone terminal for {@code FuguMarket} ({@code 442x256}),
 * supporting OHLC candlestick & line charts, real FX daily history with separate official credit
 * and play-price disclaimer lines, quick market/limit/stop orders, portfolio & daily dividend
 * preview, pending order cancellation, and the Market NEWS board with opt-in notification toggle.
 */
public final class MarketTerminalScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final String MODE_MARKET = "MARKET";
    private static final String MODE_LIMIT_BUY = "LIMIT_BUY";
    private static final String MODE_LIMIT_SELL = "LIMIT_SELL";
    private static final String MODE_STOP_SELL = "STOP_SELL";

    private final Screen parent;
    private MarketSnapshot snapshot;
    private Layout layout;
    private boolean lastSelectedFx;
    private boolean lineChartMode;
    private String orderMode = MODE_MARKET;
    private int listScroll;
    private boolean renderWarned;
    private boolean closeNotified;
    private BackToMenuButtonMath.Rect backToMenuRect = BackToMenuButtonMath.Rect.EMPTY;
    private Integer testHoveredCandleIdx;
    private String localFeedback = "";
    private final List<CancelHitbox> cancelHitboxes = new ArrayList<>();
    private final List<HoldingHitbox> holdingHitboxes = new ArrayList<>();
    private final List<BoardHitbox> boardHitboxes = new ArrayList<>();

    /** B-238 board tab: selected instrument for BUY_BOARD ({@code ""} = auto-cycle). */
    private String boardInstrumentSelection = "";
    private Rect boardCycleRect;

    /**
     * Gate 3 (patrol P1-1) re-quote wait: after a {@code SELECT_BOARD_INSTRUMENT} switch, board
     * purchases stay disabled until a snapshot arrives whose rows carry the requested {@code
     * optionArg} with a {@code quoteId} different from the quote captured at send time.
     * {@code null} when no switch is in flight.
     */
    private String pendingBoardSelection;
    private final Map<String, String> pendingBoardQuoteIds = new HashMap<>();

    // Top-attached Creative tabs
    private McCreativeTabButton tabChartBtn;
    private McCreativeTabButton tabPortfolioBtn;
    private McCreativeTabButton tabOrdersBtn;
    private McCreativeTabButton tabNewsBtn;
    private McCreativeTabButton tabBoardBtn;

    // Chart toolbar buttons
    private Button modeCandleBtn;
    private Button modeLineBtn;
    private McLightDisabledButton tf10mBtn;
    private McLightDisabledButton tf1hBtn;
    private McLightDisabledButton tf1dBtn;

    // Order deck widgets
    private McLightDisabledButton ordMarketBtn;
    private McLightDisabledButton ordLimitBuyBtn;
    private McLightDisabledButton ordLimitSellBtn;
    private McLightDisabledButton ordStopSellBtn;
    private McLightDisabledButton preset100Btn;
    private McLightDisabledButton preset500Btn;
    private McLightDisabledButton preset1000Btn;
    private EditBox amountInput;
    private EditBox targetInput;
    private McLightDisabledButton buyBtn;
    private McLightDisabledButton sellBtn;
    private McLightDisabledButton submitLimitBtn;

    // NEWS tab notify toggle
    private McLightDisabledButton newsNotifyBtn;

    private record CancelHitbox(Rect rect, PendingRow row) {}

    private record HoldingHitbox(Rect rect, String instrumentId) {}

    private record BoardHitbox(Rect rect, BoardCatalogRow row) {}

    public MarketTerminalScreen(Screen parent) {
        super(Component.literal("株と為替"));
        this.parent = parent;
        this.snapshot = MarketClientState.get().snapshot();
    }

    public void onSnapshotUpdated(MarketSnapshot updated) {
        if (updated == null) {
            return;
        }
        String prevSelected = this.snapshot == null ? "" : this.snapshot.selectedId();
        String prevTab = this.snapshot == null ? "" : this.snapshot.tab();
        this.snapshot = updated;
        updateBoardRequotePending(updated);
        if (!updated.tab().equals(prevTab)) {
            this.listScroll = 0;
        }
        if (!updated.notice().isBlank()) {
            this.localFeedback = "";
        }
        InstrumentRow sel = updated.selectedInstrument();
        boolean nowFx = sel != null && sel.fx();
        if (nowFx && !MODE_MARKET.equals(orderMode)) {
            orderMode = MODE_MARKET;
        }
        if (!updated.selectedId().equals(prevSelected) && sel != null && targetInput != null && sel.unitMinor() > 0L) {
            targetInput.setValue(formatPlainCoins(sel.unitMinor()));
        }
        if (layout != null && nowFx != lastSelectedFx) {
            lastSelectedFx = nowFx;
            layout = MarketLayoutMath.compute(width, height, nowFx);
        }
        syncWidgets();
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || !MarketClientState.get().hasSnapshot()) {
            snapshot = MarketClientState.get().snapshot();
        }
        InstrumentRow sel = snapshot.selectedInstrument();
        lastSelectedFx = sel != null && sel.fx();
        layout = MarketLayoutMath.compute(width, height, lastSelectedFx);

        backToMenuRect =
                BackToMenuButtonMath.floatingOrHeader(
                        width,
                        height,
                        layout.leftPane().x(),
                        layout.tabBar().y(),
                        layout.leftPane().width(),
                        16,
                        layout.rightHeader().x(),
                        layout.rightHeader().y(),
                        layout.rightHeader().width(),
                        layout.rightHeader().height(),
                        layout.balancePill().width() + 6);
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(this, backToMenuRect, "kabu", this::notifyServerCloseOnce));
        }

        String prevAmount = amountInput != null && !amountInput.getValue().isBlank() ? amountInput.getValue() : "100";
        String prevTarget =
                targetInput != null && !targetInput.getValue().isBlank()
                        ? targetInput.getValue()
                        : (sel != null && sel.unitMinor() > 0L ? formatPlainCoins(sel.unitMinor()) : "100");

        // 5 Top-attached Creative Tabs (B-238 adds the fifth「ボード」tab; existing labels unchanged)
        Rect t0 = layout.tabRect(0);
        Rect t1 = layout.tabRect(1);
        Rect t2 = layout.tabRect(2);
        Rect t3 = layout.tabRect(3);
        Rect t4 = layout.tabRect(4);
        tabChartBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t0.x(),
                                t0.y(),
                                t0.width(),
                                t0.height(),
                                Component.literal("チャート・売買"),
                                b -> switchTab(MarketSnapshot.TAB_CHART),
                                () -> MarketSnapshot.TAB_CHART.equals(snapshot.tab())));
        tabPortfolioBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t1.x(),
                                t1.y(),
                                t1.width(),
                                t1.height(),
                                Component.literal("保有・配当"),
                                b -> switchTab(MarketSnapshot.TAB_PORTFOLIO),
                                () -> MarketSnapshot.TAB_PORTFOLIO.equals(snapshot.tab())));
        tabOrdersBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t2.x(),
                                t2.y(),
                                t2.width(),
                                t2.height(),
                                Component.literal("予約・指値"),
                                b -> switchTab(MarketSnapshot.TAB_ORDERS),
                                () -> MarketSnapshot.TAB_ORDERS.equals(snapshot.tab())));
        tabNewsBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t3.x(),
                                t3.y(),
                                t3.width(),
                                t3.height(),
                                Component.literal("NEWS板"),
                                b -> switchTab(MarketSnapshot.TAB_NEWS),
                                () -> MarketSnapshot.TAB_NEWS.equals(snapshot.tab())));
        tabBoardBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t4.x(),
                                t4.y(),
                                t4.width(),
                                t4.height(),
                                Component.literal("ボード"),
                                b -> switchTab(MarketSnapshot.TAB_BOARD),
                                () -> MarketSnapshot.TAB_BOARD.equals(snapshot.tab())));

        // Chart toolbar widgets
        Rect tb = layout.chartToolbar();
        modeCandleBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tb.x(),
                                tb.y(),
                                52,
                                tb.height(),
                                Component.literal("ローソク足"),
                                b -> lineChartMode = false));
        modeLineBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tb.x() + 54,
                                tb.y(),
                                40,
                                tb.height(),
                                Component.literal("折れ線"),
                                b -> lineChartMode = true));
        int tfW = 24;
        int tf10W = 28;
        int tfRight = tb.right();
        tf1dBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tfRight - tfW,
                                tb.y(),
                                tfW,
                                tb.height(),
                                Component.literal("1d"),
                                b -> MarketNetworking.switchTimeframe(MarketSnapshot.TF_1D)));
        tf1hBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tfRight - tfW * 2 - 2,
                                tb.y(),
                                tfW,
                                tb.height(),
                                Component.literal("1h"),
                                b -> MarketNetworking.switchTimeframe(MarketSnapshot.TF_1H)));
        tf10mBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tfRight - tfW * 2 - tf10W - 4,
                                tb.y(),
                                tf10W,
                                tb.height(),
                                Component.literal("10m"),
                                b -> MarketNetworking.switchTimeframe(MarketSnapshot.TF_10M)));

        // Order deck: mode row
        Rect mr = layout.orderModeRow();
        ordMarketBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                mr.x(),
                                mr.y(),
                                42,
                                mr.height(),
                                Component.literal("成行"),
                                b -> selectOrderMode(MODE_MARKET)));
        ordLimitBuyBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                mr.x() + 44,
                                mr.y(),
                                46,
                                mr.height(),
                                Component.literal("指値買"),
                                b -> selectOrderMode(MODE_LIMIT_BUY)));
        ordLimitSellBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                mr.x() + 92,
                                mr.y(),
                                46,
                                mr.height(),
                                Component.literal("指値売"),
                                b -> selectOrderMode(MODE_LIMIT_SELL)));
        ordStopSellBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                mr.x() + 140,
                                mr.y(),
                                46,
                                mr.height(),
                                Component.literal("逆指値"),
                                b -> selectOrderMode(MODE_STOP_SELL)));

        // Order deck: input row
        Rect ir = layout.orderInputRow();
        preset100Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ir.x(),
                                ir.y(),
                                28,
                                ir.height(),
                                Component.literal("100"),
                                b -> setAmount("100")));
        preset500Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ir.x() + 30,
                                ir.y(),
                                28,
                                ir.height(),
                                Component.literal("500"),
                                b -> setAmount("500")));
        preset1000Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ir.x() + 60,
                                ir.y(),
                                34,
                                ir.height(),
                                Component.literal("1000"),
                                b -> setAmount("1000")));
        int amtX = ir.x() + 110;
        amountInput =
                new EditBox(font, amtX, ir.y() + 1, 56, ir.height() - 2, Component.literal("金額"));
        amountInput.setMaxLength(10);
        amountInput.setHint(Component.literal("額").withStyle(ChatFormatting.GRAY));
        amountInput.setValue(prevAmount);
        addRenderableWidget(amountInput);

        int tgtX = amtX + 82;
        targetInput =
                new EditBox(font, tgtX, ir.y() + 1, 56, ir.height() - 2, Component.literal("目標値"));
        targetInput.setMaxLength(12);
        targetInput.setHint(Component.literal("目標株価").withStyle(ChatFormatting.GRAY));
        targetInput.setValue(prevTarget);
        addRenderableWidget(targetInput);

        // Order deck: action row
        Rect ar = layout.orderActionRow();
        buyBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ar.x(),
                                ar.y(),
                                68,
                                ar.height(),
                                Component.literal("買う"),
                                b -> submitMarketTrade(true)));
        sellBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ar.x() + 72,
                                ar.y(),
                                68,
                                ar.height(),
                                Component.literal("売る"),
                                b -> submitMarketTrade(false)));
        submitLimitBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ar.x(),
                                ar.y(),
                                118,
                                ar.height(),
                                Component.literal("指値買いを予約"),
                                b -> submitLimitOrder()));

        // NEWS tab notify toggle
        Rect ss = layout.summaryStrip();
        newsNotifyBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ss.right() - 102,
                                ss.y() + Math.max(4, (ss.height() - 18) / 2),
                                98,
                                18,
                                Component.literal("NEWS通知: OFF"),
                                b -> MarketNetworking.toggleNewsNotify()));

        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        boolean inChart = MarketSnapshot.TAB_CHART.equals(snapshot.tab());
        boolean inNews = MarketSnapshot.TAB_NEWS.equals(snapshot.tab());
        InstrumentRow sel = snapshot.selectedInstrument();
        boolean isFx = sel != null && sel.fx();
        boolean canTrade = sel != null && sel.unitMinor() > 0L && !sel.halted();
        boolean limitMode = !isFx && !MODE_MARKET.equals(orderMode);

        if (modeCandleBtn != null) {
            modeCandleBtn.visible = inChart;
            modeCandleBtn.active = inChart && lineChartMode;
        }
        if (modeLineBtn != null) {
            modeLineBtn.visible = inChart;
            modeLineBtn.active = inChart && !lineChartMode;
        }
        if (tf10mBtn != null) {
            tf10mBtn.visible = inChart;
            tf10mBtn.active = inChart && !isFx && !MarketSnapshot.TF_10M.equals(snapshot.timeframe());
        }
        if (tf1hBtn != null) {
            tf1hBtn.visible = inChart;
            tf1hBtn.active = inChart && !isFx && !MarketSnapshot.TF_1H.equals(snapshot.timeframe());
        }
        if (tf1dBtn != null) {
            tf1dBtn.visible = inChart;
            tf1dBtn.active = inChart && !isFx && !MarketSnapshot.TF_1D.equals(snapshot.timeframe());
        }

        if (ordMarketBtn != null) {
            ordMarketBtn.visible = inChart && !isFx;
            ordMarketBtn.active = inChart && !isFx && !MODE_MARKET.equals(orderMode);
        }
        if (ordLimitBuyBtn != null) {
            ordLimitBuyBtn.visible = inChart && !isFx;
            ordLimitBuyBtn.active = inChart && !isFx && !MODE_LIMIT_BUY.equals(orderMode);
        }
        if (ordLimitSellBtn != null) {
            ordLimitSellBtn.visible = inChart && !isFx;
            ordLimitSellBtn.active = inChart && !isFx && !MODE_LIMIT_SELL.equals(orderMode);
        }
        if (ordStopSellBtn != null) {
            ordStopSellBtn.visible = inChart && !isFx;
            ordStopSellBtn.active = inChart && !isFx && !MODE_STOP_SELL.equals(orderMode);
        }

        if (preset100Btn != null) {
            preset100Btn.visible = inChart;
            preset100Btn.active = inChart && canTrade;
        }
        if (preset500Btn != null) {
            preset500Btn.visible = inChart;
            preset500Btn.active = inChart && canTrade;
        }
        if (preset1000Btn != null) {
            preset1000Btn.visible = inChart;
            preset1000Btn.active = inChart && canTrade;
        }
        if (amountInput != null) {
            amountInput.visible = inChart;
            amountInput.setEditable(inChart && canTrade);
            amountInput.active = inChart && canTrade;
        }
        if (targetInput != null) {
            targetInput.visible = inChart && limitMode;
            targetInput.setEditable(inChart && limitMode && canTrade);
            targetInput.active = inChart && limitMode && canTrade;
        }
        if (buyBtn != null) {
            buyBtn.visible = inChart && !limitMode;
            buyBtn.active = inChart && !limitMode && canTrade;
            buyBtn.setMessage(Component.literal(isFx ? "買い予約" : "買う"));
        }
        if (sellBtn != null) {
            sellBtn.visible = inChart && !limitMode;
            sellBtn.active = inChart && !limitMode && canTrade;
            sellBtn.setMessage(Component.literal(isFx ? "売り予約" : "売る"));
        }
        if (submitLimitBtn != null) {
            submitLimitBtn.visible = inChart && limitMode;
            submitLimitBtn.active = inChart && limitMode && canTrade;
            String label =
                    switch (orderMode) {
                        case MODE_LIMIT_SELL -> "指値売りを予約";
                        case MODE_STOP_SELL -> "逆指値売りを予約";
                        default -> "指値買いを予約";
                    };
            submitLimitBtn.setMessage(Component.literal(label));
        }
        if (newsNotifyBtn != null) {
            newsNotifyBtn.visible = inNews;
            newsNotifyBtn.active = inNews;
            newsNotifyBtn.setMessage(
                    Component.literal(snapshot.newsNotifyEnabled() ? "NEWS通知: ON" : "NEWS通知: OFF"));
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(graphics, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = MarketClientState.get().snapshot();
            }
            InstrumentRow sel = snapshot.selectedInstrument();
            boolean nowFx = sel != null && sel.fx();
            if (layout == null || nowFx != lastSelectedFx) {
                lastSelectedFx = nowFx;
                layout = MarketLayoutMath.compute(width, height, nowFx);
            }
            syncWidgets();
            cancelHitboxes.clear();
            holdingHitboxes.clear();
            boardHitboxes.clear();
            boardCycleRect = null;

            // Two floating Minecraft stone containers
            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            // Left instrument rail
            renderLeftHeader(g);
            renderInstrumentRail(g, mouseX, mouseY);

            // Right terminal header + tab body
            renderRightHeader(g, sel);
            List<Component> hoveredTooltip = null;
            switch (snapshot.tab()) {
                case MarketSnapshot.TAB_PORTFOLIO -> renderPortfolioTab(g, mouseX, mouseY);
                case MarketSnapshot.TAB_ORDERS -> renderOrdersTab(g, mouseX, mouseY);
                case MarketSnapshot.TAB_NEWS -> renderNewsTab(g);
                case MarketSnapshot.TAB_BOARD -> renderBoardTab(g, mouseX, mouseY);
                default -> hoveredTooltip = renderChartTab(g, sel, mouseX, mouseY);
            }

            // Render widgets after panels so active McCreativeTabButton fuses with rightPane top bevel
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            // Subtle active indicator line above active mode/timeframe buttons in CHART tab
            if (MarketSnapshot.TAB_CHART.equals(snapshot.tab())) {
                drawChartActiveHighlights(g, sel);
            }

            if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
                int tipX = testHoveredCandleIdx != null ? layout.chartWell().x() + 18 : mouseX;
                int tipY = testHoveredCandleIdx != null ? layout.chartWell().y() + 18 : mouseY;
                g.setComponentTooltipForNextFrame(font, hoveredTooltip, tipX, tipY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("MarketTerminalScreen render failed", t);
            }
        }
    }

    private void renderLeftHeader(GuiGraphicsExtractor g) {
        Rect h = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), McUiPalette.TAB_ACTIVE_GOLD);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, "株と為替", h.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        String regText = "相場:" + snapshot.regimeLabel();
        int rw = Math.round(font.width(regText) * 0.78f);
        drawScaledText(
                g,
                regText,
                h.right() - 4 - rw,
                h.y() + Math.max(2, (h.height() - 7) / 2),
                0.78f,
                MarketLayoutMath.regimeBadgeColor(snapshot.regime()),
                true);
    }

    private void renderInstrumentRail(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect rail = layout.instrumentRail();
        McGuiChrome.drawInsetWell(g, rail.x(), rail.y(), rail.width(), rail.height(), McUiPalette.WELL_BG);
        List<InstrumentRow> rows = snapshot.instruments();
        if (rows.isEmpty()) {
            g.text(font, "読込中...", rail.x() + 8, rail.y() + 10, McUiPalette.TEXT_PRIMARY, false);
            return;
        }
        String selId = snapshot.selectedId();
        for (int i = 0; i < rows.size(); i++) {
            InstrumentRow row = rows.get(i);
            Rect rr = layout.instrumentRow(i, rows.size());
            if (rr.bottom() > rail.bottom() - 1) {
                break;
            }
            boolean selected = row.id().equalsIgnoreCase(selId);
            boolean hovered = rr.contains(mouseX, mouseY);
            int bg =
                    selected
                            ? McUiPalette.PARCHMENT_BG
                            : (hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG);
            int outline =
                    selected
                            ? McUiPalette.PARCHMENT_BORDER
                            : (hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE);
            g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), bg);
            g.outline(rr.x(), rr.y(), rr.width(), rr.height(), outline);
            if (selected) {
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 3, rr.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
            } else if (row.fx()) {
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 2, rr.bottom() - 1, McUiPalette.TEXT_ACCENT_BLUE);
            }

            // Mini 12x12 MC item icon
            drawScaledItem(g, resolveItemStack(row.iconMaterial()), rr.x() + 4, rr.y() + Math.max(1, (rr.height() - 12) / 2), 0.75f);

            // Right price + change stacked cleanly
            String priceStr = row.unitMinor() > 0L ? MarketLayoutMath.formatCoins(row.unitMinor()) : "更新待";
            String chgStr = row.halted() ? "停止" : (row.changeText().isBlank() ? "0.0%" : row.changeText());
            int priceW = font.width(priceStr);
            int chgW = font.width(chgStr);
            int rightColW = Math.max(priceW, chgW) + 4;
            int nameX = rr.x() + 18;
            int nameMaxW = Math.max(20, rr.width() - 18 - rightColW);

            g.text(font, trim(row.name(), nameMaxW), nameX, rr.y() + 2, McUiPalette.TEXT_PRIMARY, false);
            String subTag = row.fx() ? row.id() : row.sector();
            g.text(font, trim(subTag, nameMaxW), nameX, rr.y() + 10, McUiPalette.TEXT_SECONDARY, false);

            g.text(font, priceStr, rr.right() - 3 - priceW, rr.y() + 1, McUiPalette.TEXT_PRICE_GOLD, false);
            int chgCol =
                    row.halted()
                            ? McUiPalette.TEXT_DANGER
                            : (row.changeBps() > 0
                                    ? McUiPalette.TEXT_SELL_GREEN
                                    : (row.changeBps() < 0 ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_SECONDARY));
            g.text(font, chgStr, rr.right() - 3 - chgW, rr.y() + 10, chgCol, false);
        }
    }

    private void renderRightHeader(GuiGraphicsExtractor g, InstrumentRow sel) {
        Rect h = layout.rightHeader();
        int accent = sel != null && sel.fx() ? 0xFF28649C : McUiPalette.DEFAULT_TRADER_ACCENT;
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), accent);
        Rect pill = layout.balancePill();
        McGuiChrome.drawBalancePillWithEmerald(
                g, font, pill.x(), pill.y(), pill.width(), pill.height(), MarketLayoutMath.formatCoins(snapshot.balanceMinor()));

        int textLeft = h.x() + 9;
        if (sel != null) {
            drawScaledItem(g, resolveItemStack(sel.iconMaterial()), textLeft, h.y() + 4, 0.75f);
            textLeft += 15;
        }
        int maxTitleW = Math.max(24, pill.x() - 4 - textLeft);
        if (backToMenuRect != null
                && !backToMenuRect.isEmpty()
                && backToMenuRect.x() < h.x() + h.width()
                && backToMenuRect.right() > h.x()
                && backToMenuRect.y() < h.y() + h.height()
                && backToMenuRect.bottom() > h.y()) {
            maxTitleW = Math.min(maxTitleW, Math.max(0, backToMenuRect.x() - textLeft - 4));
        }
        String title;
        if (sel == null) {
            title = "株と為替ターミナル";
        } else {
            String pricePart = sel.unitMinor() > 0L ? MarketLayoutMath.formatCoins(sel.unitMinor()) : "更新待";
            String chgPart = sel.changeText().isBlank() ? "" : " " + sel.changeText();
            title = sel.name() + " (" + sel.id() + ")  " + pricePart + chgPart;
        }
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, trim(title, maxTitleW), textLeft, ty, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private List<Component> renderChartTab(
            GuiGraphicsExtractor g, InstrumentRow sel, int mouseX, int mouseY) {
        // Toolbar middle caption
        Rect tb = layout.chartToolbar();
        String midCap =
                sel == null
                        ? ""
                        : (sel.fx() ? "実為替 日足 (1d)" : "業種: " + sel.sector());
        int midX = tb.x() + 98;
        int midMaxW = Math.max(16, (tb.right() - 84) - midX);
        drawScaledText(
                g,
                trim(midCap, Math.round(midMaxW / 0.78f)),
                midX,
                tb.y() + 5,
                0.78f,
                McUiPalette.TEXT_TITLE,
                false);

        // Separate official FX rate + credit + disclaimer strip
        Rect fxStrip = layout.fxInfoStrip();
        if (sel != null && sel.fx() && fxStrip.height() > 0) {
            McGuiChrome.drawParchmentSpeechBox(
                    g, fxStrip.x(), fxStrip.y(), fxStrip.width(), fxStrip.height(), fxStrip.x() + 20, false, false);
            String obsPart =
                    sel.officialToken().isBlank()
                            ? "公表値: 取得待ち"
                            : "公表値: "
                                    + sel.officialToken()
                                    + (sel.officialDate().isBlank() ? "" : " (" + sel.officialDate() + ")");
            String playPart =
                    "遊び用価格: "
                            + (sel.unitMinor() > 0L ? MarketLayoutMath.formatCoins(sel.unitMinor()) : "—");
            int fxTextW = Math.max(24, fxStrip.width() - 10);
            drawScaledText(
                    g,
                    trim(obsPart, Math.round(fxTextW / 0.78f)),
                    fxStrip.x() + 5,
                    fxStrip.y() + 3,
                    0.78f,
                    McUiPalette.PARCHMENT_TEXT,
                    false);
            drawScaledText(
                    g,
                    trim(playPart, Math.round(fxTextW / 0.78f)),
                    fxStrip.x() + 5,
                    fxStrip.y() + 12,
                    0.78f,
                    McUiPalette.TEXT_PRICE_GOLD,
                    false);
            String legalLine = sel.creditLine() + "  |  現実の為替取引ではありません";
            drawScaledText(
                    g,
                    trim(legalLine, Math.round(fxTextW / 0.74f)),
                    fxStrip.x() + 5,
                    fxStrip.y() + 21,
                    0.74f,
                    McUiPalette.TEXT_SECONDARY,
                    false);
        }

        // OHLC Candlestick / Line Chart Well
        List<Component> tooltip = renderChartWell(g, sel, mouseX, mouseY);

        // Order Deck chrome & inline labels
        Rect deck = layout.orderDeck();
        McGuiChrome.drawStoneCard(g, deck.x(), deck.y(), deck.width(), deck.height(), false, false, McUiPalette.ACCENT_NONE);

        Rect mr = layout.orderModeRow();
        boolean isFx = sel != null && sel.fx();
        if (isFx) {
            String fxHint =
                    sel.statusNote().isBlank()
                            ? "為替は次回公表値で予約約定（締切前は取消可）"
                            : sel.statusNote();
            drawScaledText(
                    g,
                    trim(fxHint, Math.round(mr.width() / 0.74f)),
                    mr.x() + 2,
                    mr.y() + 4,
                    0.74f,
                    McUiPalette.TEXT_ACCENT_BLUE,
                    false);
        } else {
            String modeNote = MODE_MARKET.equals(orderMode) ? "現在値で即時約定" : "目標値到達で自動約定";
            int noteW = Math.round(font.width(modeNote) * 0.70f);
            drawScaledText(
                    g,
                    modeNote,
                    mr.right() - 2 - noteW,
                    mr.y() + 4,
                    0.70f,
                    McUiPalette.TEXT_SECONDARY,
                    false);
        }

        // Input row inline labels
        Rect ir = layout.orderInputRow();
        drawScaledText(g, "額", ir.x() + 97, ir.y() + 5, 0.76f, McUiPalette.TEXT_PRIMARY, false);
        boolean limitMode = !isFx && !MODE_MARKET.equals(orderMode);
        if (limitMode) {
            drawScaledText(g, "目標", ir.x() + 170, ir.y() + 5, 0.74f, McUiPalette.TEXT_PRIMARY, false);
            String cond = MODE_LIMIT_SELL.equals(orderMode) ? "以上" : "以下";
            drawScaledText(g, cond, ir.x() + 252, ir.y() + 4, 0.85f, McUiPalette.TEXT_PRICE_GOLD, false);
        }

        // Action row right-aligned holding info
        Rect ar = layout.orderActionRow();
        if (sel != null) {
            String heldText =
                    sel.heldCostMinor() > 0L
                            ? "保有 "
                                    + MarketLayoutMath.formatCoins(sel.heldValueMinor())
                                    + " ("
                                    + MarketLayoutMath.formatSignedCoins(sel.heldPnlMinor())
                                    + ")"
                            : "保有なし";
            int hw = Math.round(font.width(heldText) * 0.72f);
            int heldCol =
                    sel.heldCostMinor() <= 0L
                            ? McUiPalette.TEXT_SECONDARY
                            : (sel.heldPnlMinor() >= 0L ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER);
            drawScaledText(g, heldText, ar.right() - 2 - hw, ar.y() + 5, 0.72f, heldCol, false);
        }

        // Bottom status bar
        renderStatusBar(g, sel);
        return tooltip;
    }

    private List<Component> renderChartWell(
            GuiGraphicsExtractor g, InstrumentRow sel, int mouseX, int mouseY) {
        Rect cw = layout.chartWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), MarketLayoutMath.CHART_BG);
        List<CandleBar> candles = snapshot.candles();
        if (candles.isEmpty()) {
            g.text(
                    font,
                    "チャートデータを収集中...",
                    cw.x() + 12,
                    cw.y() + cw.height() / 2 - 4,
                    MarketLayoutMath.CHART_AXIS_TEXT,
                    true);
            return null;
        }

        int axisW = 38;
        int plotX = cw.x() + 5;
        int plotY = cw.y() + 6;
        int plotW = Math.max(30, cw.width() - axisW - 8);
        int plotH = Math.max(24, cw.height() - 18);
        PriceBounds bounds = MarketLayoutMath.computePriceBounds(candles);

        // Horizontal grid lines + right Y-axis labels
        long midMinor = bounds.minMinor() + bounds.span() / 2L;
        long[] gridPrices = {bounds.maxMinor(), midMinor, bounds.minMinor()};
        for (long gp : gridPrices) {
            int gy = MarketLayoutMath.priceToY(gp, bounds, plotY, plotH);
            g.fill(plotX, gy, plotX + plotW, gy + 1, MarketLayoutMath.CHART_GRID);
            String label = MarketLayoutMath.formatCompactPrice(gp);
            int lw = Math.round(font.width(label) * 0.66f);
            drawScaledText(
                    g,
                    label,
                    cw.right() - 3 - lw,
                    Math.max(cw.y() + 2, gy - 3),
                    0.66f,
                    MarketLayoutMath.CHART_AXIS_TEXT,
                    true);
        }

        int n = candles.size();
        double step = n == 1 ? plotW : (double) plotW / n;
        int volMaxH = Math.max(4, plotH / 5);

        // Determine hovered candle
        int hoveredIdx = -1;
        if (testHoveredCandleIdx != null && testHoveredCandleIdx >= 0 && testHoveredCandleIdx < n) {
            hoveredIdx = testHoveredCandleIdx;
        } else if (mouseX >= plotX && mouseX < plotX + plotW && mouseY >= plotY && mouseY < plotY + plotH) {
            int idx = (int) Math.floor((mouseX - plotX) / Math.max(1.0, step));
            hoveredIdx = Math.max(0, Math.min(n - 1, idx));
        }

        g.enableScissor(plotX, plotY, plotX + plotW, plotY + plotH);
        try {
            // Volume histogram at bottom of plot
            if (bounds.maxVolume() > 0L) {
                int barW = Math.max(1, Math.min(6, (int) Math.floor(step) - 1));
                for (int i = 0; i < n; i++) {
                    CandleBar c = candles.get(i);
                    if (c.volumeMinor() <= 0L) {
                        continue;
                    }
                    int cx = plotX + (int) Math.round((i + 0.5) * step);
                    int vh = Math.max(1, (int) Math.round((c.volumeMinor() / (double) bounds.maxVolume()) * volMaxH));
                    int vCol =
                            c.closeUnitMinor() >= c.openUnitMinor()
                                    ? MarketLayoutMath.CHART_VOL_BULL
                                    : MarketLayoutMath.CHART_VOL_BEAR;
                    g.fill(cx - barW / 2, plotY + plotH - vh, cx - barW / 2 + barW, plotY + plotH, vCol);
                }
            }

            if (lineChartMode) {
                int prevX = -1;
                int prevY = -1;
                for (int i = 0; i < n; i++) {
                    CandleBar c = candles.get(i);
                    int cx = n == 1 ? plotX + plotW / 2 : plotX + (int) Math.round((i + 0.5) * step);
                    int cy = MarketLayoutMath.priceToY(c.closeUnitMinor(), bounds, plotY, plotH);
                    if (prevX >= 0) {
                        drawLineSegment(g, prevX, prevY, cx, cy, plotY + plotH, MarketLayoutMath.CHART_LINE, MarketLayoutMath.CHART_LINE_FILL);
                    }
                    prevX = cx;
                    prevY = cy;
                }
                for (int i = 0; i < n; i++) {
                    CandleBar c = candles.get(i);
                    int cx = n == 1 ? plotX + plotW / 2 : plotX + (int) Math.round((i + 0.5) * step);
                    int cy = MarketLayoutMath.priceToY(c.closeUnitMinor(), bounds, plotY, plotH);
                    int r = i == hoveredIdx ? 2 : 1;
                    int dotCol = i == hoveredIdx ? McUiPalette.PANEL_BEVEL_LIGHT : MarketLayoutMath.CHART_LINE;
                    g.fill(cx - r, cy - r, cx + r + 1, cy + r + 1, dotCol);
                }
            } else {
                int bodyW = Math.max(2, Math.min(7, (int) Math.floor(step) - 2));
                for (int i = 0; i < n; i++) {
                    CandleBar c = candles.get(i);
                    int cx = n == 1 ? plotX + plotW / 2 : plotX + (int) Math.round((i + 0.5) * step);
                    int yOpen = MarketLayoutMath.priceToY(c.openUnitMinor(), bounds, plotY, plotH);
                    int yClose = MarketLayoutMath.priceToY(c.closeUnitMinor(), bounds, plotY, plotH);
                    int yHigh = MarketLayoutMath.priceToY(c.highUnitMinor(), bounds, plotY, plotH);
                    int yLow = MarketLayoutMath.priceToY(c.lowUnitMinor(), bounds, plotY, plotH);
                    int col =
                            c.closeUnitMinor() > c.openUnitMinor()
                                    ? MarketLayoutMath.CHART_BULL
                                    : (c.closeUnitMinor() < c.openUnitMinor()
                                            ? MarketLayoutMath.CHART_BEAR
                                            : MarketLayoutMath.CHART_FLAT);
                    // Wick
                    g.fill(cx, Math.min(yHigh, yLow), cx + 1, Math.max(yHigh, yLow) + 1, col);
                    // Body
                    int top = Math.min(yOpen, yClose);
                    int bot = Math.max(yOpen, yClose);
                    if (bot - top < 1) {
                        bot = top + 1;
                    }
                    int bx0 = cx - bodyW / 2;
                    int bx1 = bx0 + bodyW;
                    g.fill(bx0, top, bx1, bot, col);
                    if (i == hoveredIdx) {
                        g.outline(bx0 - 1, top - 1, bodyW + 2, (bot - top) + 2, McUiPalette.PANEL_BEVEL_LIGHT);
                    }
                }
            }

            // Hover crosshair
            if (hoveredIdx >= 0) {
                int hx = n == 1 ? plotX + plotW / 2 : plotX + (int) Math.round((hoveredIdx + 0.5) * step);
                g.fill(hx, plotY, hx + 1, plotY + plotH, MarketLayoutMath.CHART_CROSSHAIR);
            }
        } finally {
            g.disableScissor();
        }

        // Bottom X-axis labels (first, middle, last)
        int labelY = cw.bottom() - 9;
        drawScaledText(g, candles.get(0).label(), plotX, labelY, 0.64f, MarketLayoutMath.CHART_AXIS_TEXT, true);
        if (n >= 3) {
            String midLabel = candles.get(n / 2).label();
            int mw = Math.round(font.width(midLabel) * 0.64f);
            drawScaledText(g, midLabel, plotX + (plotW - mw) / 2, labelY, 0.64f, MarketLayoutMath.CHART_AXIS_TEXT, true);
        }
        if (n >= 2) {
            String lastLabel = candles.get(n - 1).label();
            int lw = Math.round(font.width(lastLabel) * 0.64f);
            drawScaledText(g, lastLabel, plotX + plotW - lw, labelY, 0.64f, MarketLayoutMath.CHART_AXIS_TEXT, true);
        }

        if (hoveredIdx < 0) {
            return null;
        }
        CandleBar bar = candles.get(hoveredIdx);
        List<Component> tip = new ArrayList<>();
        tip.add(
                Component.literal(
                                (sel == null ? "" : sel.name() + " ")
                                        + bar.label())
                        .withStyle(ChatFormatting.GOLD));
        if (!bar.officialToken().isBlank()) {
            tip.add(Component.literal("公表値: " + bar.officialToken()).withStyle(ChatFormatting.AQUA));
        }
        tip.add(
                Component.literal(
                                "始 " + MarketLayoutMath.formatCoins(bar.openUnitMinor())
                                        + " / 終 " + MarketLayoutMath.formatCoins(bar.closeUnitMinor()))
                        .withStyle(ChatFormatting.WHITE));
        tip.add(
                Component.literal(
                                "高 " + MarketLayoutMath.formatCoins(bar.highUnitMinor())
                                        + " / 安 " + MarketLayoutMath.formatCoins(bar.lowUnitMinor()))
                        .withStyle(ChatFormatting.GRAY));
        if (bar.volumeMinor() > 0L) {
            tip.add(
                    Component.literal("出来高: " + MarketLayoutMath.formatCoins(bar.volumeMinor()))
                            .withStyle(ChatFormatting.YELLOW));
        }
        return tip;
    }

    private static void drawLineSegment(
            GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int bottomY, int lineCol, int fillCol) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int steps = Math.max(1, Math.max(dx, dy));
        int lastFillX = Integer.MIN_VALUE;
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int px = (int) Math.round(x0 + (x1 - x0) * t);
            int py = (int) Math.round(y0 + (y1 - y0) * t);
            if (px != lastFillX && py + 1 < bottomY) {
                g.fill(px, py + 1, px + 1, bottomY, fillCol);
                lastFillX = px;
            }
            g.fill(px, py, px + 1, py + 2, lineCol);
        }
    }

    private void renderStatusBar(GuiGraphicsExtractor g, InstrumentRow sel) {
        Rect sb = layout.statusBar();
        String msg = !localFeedback.isBlank() ? localFeedback : snapshot.notice();
        if (!msg.isBlank()) {
            int col =
                    msg.contains("買った") || msg.contains("売った") || msg.contains("予約した") || msg.contains("ON")
                            ? McUiPalette.TEXT_SELL_GREEN
                            : McUiPalette.TEXT_PRICE_GOLD;
            drawScaledText(g, trim(msg, Math.round(sb.width() / 0.74f)), sb.x() + 2, sb.y() + 3, 0.74f, col, false);
            return;
        }
        String feePct = String.format(Locale.ROOT, "%.1f%%", snapshot.feeBps() / 100.0);
        String meta =
                "手数料 " + feePct + "  |  本日利益上限 " + MarketLayoutMath.formatCoins(snapshot.profitCapMinor());
        if (sel != null && sel.halted()) {
            meta = sel.statusNote();
        }
        drawScaledText(
                g,
                trim(meta, Math.round(sb.width() / 0.76f)),
                sb.x() + 2,
                sb.y() + 2,
                0.76f,
                McUiPalette.TEXT_SECONDARY,
                false);
    }

    /**
     * B-238 fifth tab「ボード」: wall board equipment catalog (5 sizes) with instrument selection
     * ({@code ""} = auto-cycle) and quote-bound {@code BUY_BOARD} purchases. Existing four tabs
     * and their labels are unchanged.
     */
    private void renderBoardTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect ss = layout.summaryStrip();
        McGuiChrome.drawParchmentSpeechBox(g, ss.x(), ss.y(), ss.width(), ss.height(), ss.x() + 20, false, false);
        int innerW = ss.width() - 10;
        String optionLabel =
                boardInstrumentSelection.isEmpty() ? "自動巡回" : boardInstrumentSelection;
        EquipmentRejectReason firstReject = null;
        for (BoardCatalogRow row : snapshot.boardCatalog()) {
            firstReject = row.resolveRejectReason(snapshot.equipmentContractVersion());
            if (firstReject != null) {
                break;
            }
        }
        String line1 =
                firstReject == null
                        ? "壁掛け株価ボード（建築士トビ解放で購入可）"
                        : firstReject.displayMessageJa();
        g.text(
                font,
                trim(line1, innerW),
                ss.x() + 5,
                ss.y() + 4,
                firstReject == null ? McUiPalette.PARCHMENT_TEXT : McUiPalette.TEXT_DANGER,
                false);
        String cycleLabel = "銘柄: " + optionLabel + " ▸";
        int cycleW = Math.max(70, Math.min(120, font.width(cycleLabel) + 10));
        boardCycleRect = new Rect(ss.right() - 5 - cycleW, ss.y() + 15, cycleW, 12);
        boolean cycleHov = boardCycleRect.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(
                g, boardCycleRect.x(), boardCycleRect.y(), boardCycleRect.width(), boardCycleRect.height(),
                cycleHov, false, McUiPalette.TAB_ACTIVE_GOLD);
        g.text(font, trim(cycleLabel, cycleW - 8), boardCycleRect.x() + 4, boardCycleRect.y() + 2,
                McUiPalette.TEXT_PRIMARY, false);
        String line2 = "表示銘柄: " + optionLabel + "（クリックで切替）";
        g.text(
                font,
                trim(line2, Math.max(20, innerW - cycleW - 6)),
                ss.x() + 5,
                ss.y() + 17,
                McUiPalette.PARCHMENT_TEXT,
                false);

        Rect lw = layout.listWell();
        McGuiChrome.drawInsetWell(g, lw.x(), lw.y(), lw.width(), lw.height(), McUiPalette.WELL_BG);
        List<BoardCatalogRow> rows = snapshot.boardCatalog();
        if (rows.isEmpty()) {
            g.text(font, "ボード商品データを受信中…", lw.x() + 10, lw.y() + 12,
                    McUiPalette.TEXT_PRIMARY, false);
            return;
        }
        int rowH = 24;
        int y = lw.y() + 3;
        for (BoardCatalogRow row : rows) {
            if (y + rowH > lw.bottom() - 2) {
                break;
            }
            Rect rr = new Rect(lw.x() + 3, y, lw.width() - 6, rowH);
            EquipmentRejectReason reject = row.resolveRejectReason(snapshot.equipmentContractVersion());
            // Gate 3 (P1-1): disabled while an instrument switch awaits its re-quoted snapshot,
            // and only enabled for the row whose optionArg matches the current selection.
            boolean requotePending =
                    isBoardRequotePending()
                            || !normalizeBoardSelection(row.optionArg())
                                    .equals(normalizeBoardSelection(boardInstrumentSelection));
            boolean purchasable =
                    !requotePending
                            && reject == null
                            && row.hasUsableEquipmentQuote(snapshot.equipmentContractVersion())
                            && snapshot.balanceMinor() >= row.expectedPriceMinor();
            boolean hov = rr.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g, rr.x(), rr.y(), rr.width(), rr.height(), hov, !purchasable,
                    purchasable ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER);
            boardHitboxes.add(new BoardHitbox(rr, row));
            drawScaledItem(g, resolveItemStack("GLOW_ITEM_FRAME"), rr.x() + 7, rr.y() + 4, 0.85f);
            int tx = rr.x() + 24;
            String price = MarketLayoutMath.formatCoins(row.priceMinor());
            int pw = Math.max(44, font.width(price) + 8);
            int availRowW = Math.max(20, rr.right() - pw - 8 - tx);
            String head = "壁掛け株価ボード " + row.size();
            g.text(font, trim(head, availRowW), tx, rr.y() + 2, McUiPalette.TEXT_PRIMARY, false);
            String status;
            int statusCol;
            if (requotePending) {
                status = "銘柄切替中…再見積待ち";
                statusCol = McUiPalette.TEXT_SECONDARY;
            } else if (reject != null) {
                status = reject.displayMessageJa();
                statusCol = McUiPalette.TEXT_DANGER;
            } else if (snapshot.balanceMinor() < row.expectedPriceMinor()) {
                status = "コイン不足";
                statusCol = McUiPalette.TEXT_DANGER;
            } else {
                status = "クリックで購入（/fugu claim 受取）";
                statusCol = McUiPalette.TEXT_SELL_GREEN;
            }
            g.text(font, trim(status, availRowW), tx, rr.y() + 13, statusCol, false);
            McGuiChrome.drawMicroPriceTag(
                    g, font, rr.right() - pw - 4, rr.y() + 6, pw, 11, price,
                    purchasable ? McUiPalette.DARK_GOLD : McUiPalette.DARK_CORAL_RED);
            y += rowH + 2;
        }
        if (!localFeedback.isEmpty()) {
            g.text(
                    font,
                    trim(localFeedback, innerW),
                    lw.x() + 5,
                    lw.bottom() - 10,
                    McUiPalette.TEXT_DANGER,
                    false);
        }
    }

    /** Canonical board-selection comparison value ("" = auto-cycle, otherwise upper case id). */
    private static String normalizeBoardSelection(String raw) {
        return MarketAction.normalizeOptionArg(raw).toUpperCase(Locale.ROOT);
    }

    /**
     * Clears the re-quote wait once the server snapshot proves the switch landed: every board
     * row carries the requested {@code optionArg} and at least one row carries a new usable
     * {@code quoteId} (different from the quote captured when the switch was sent). Rows that
     * are quoteless because of an explicit reject reason (e.g. trader locked) also release the
     * wait, since no quote will be issued for them in this state.
     */
    private void updateBoardRequotePending(MarketSnapshot updated) {
        if (pendingBoardSelection == null || updated == null || updated.boardCatalog().isEmpty()) {
            return;
        }
        boolean allMatch = true;
        boolean anyNewQuote = false;
        boolean allRejected = true;
        for (BoardCatalogRow row : updated.boardCatalog()) {
            if (!normalizeBoardSelection(row.optionArg()).equals(pendingBoardSelection)) {
                allMatch = false;
            }
            String previousQuote = pendingBoardQuoteIds.getOrDefault(row.size(), "");
            boolean usable = row.hasUsableEquipmentQuote(updated.equipmentContractVersion());
            if (usable && !row.quoteId().equals(previousQuote)) {
                anyNewQuote = true;
            }
            if (row.resolveRejectReason(updated.equipmentContractVersion()) == null && usable) {
                allRejected = false;
            }
        }
        if (allMatch && (anyNewQuote || allRejected)) {
            boardInstrumentSelection = pendingBoardSelection.isEmpty() ? "" : pendingBoardSelection;
            pendingBoardSelection = null;
            pendingBoardQuoteIds.clear();
        }
    }

    /** True while a board instrument switch is waiting for its re-issued quotes. */
    private boolean isBoardRequotePending() {
        return pendingBoardSelection != null;
    }

    /**
     * Cycles the board instrument selection ({@code ""} auto-cycle followed by instrument ids),
     * sends {@code SELECT_BOARD_INSTRUMENT} to the server, and disables board purchases until
     * the re-quoted snapshot arrives (Gate 3 patrol P1-1).
     */
    private void cycleBoardInstrument() {
        if (snapshot == null) {
            return;
        }
        List<String> options = new ArrayList<>();
        options.add("");
        for (InstrumentRow row : snapshot.instruments()) {
            if (!row.id().isEmpty() && !options.contains(row.id())) {
                options.add(row.id());
            }
        }
        String current = MarketAction.normalizeOptionArg(boardInstrumentSelection);
        int idx = options.indexOf(current);
        boardInstrumentSelection = options.get((idx + 1) % options.size());
        localFeedback = "";
        String selected = normalizeBoardSelection(boardInstrumentSelection);
        Map<String, String> capturedQuotes = new HashMap<>();
        for (BoardCatalogRow row : snapshot.boardCatalog()) {
            capturedQuotes.put(row.size(), row.quoteId() == null ? "" : row.quoteId());
        }
        if (MarketNetworking.selectBoardInstrument(selected)) {
            pendingBoardSelection = selected;
            pendingBoardQuoteIds.clear();
            pendingBoardQuoteIds.putAll(capturedQuotes);
        } else {
            pendingBoardSelection = null;
            pendingBoardQuoteIds.clear();
            localFeedback = "銘柄切替を送信できませんでした";
        }
    }

    private void renderPortfolioTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect ss = layout.summaryStrip();
        McGuiChrome.drawParchmentSpeechBox(g, ss.x(), ss.y(), ss.width(), ss.height(), ss.x() + 20, false, false);
        long totalCost = 0L;
        long totalVal = 0L;
        for (HoldingRow h : snapshot.holdings()) {
            totalCost += h.costMinor();
            totalVal += h.valueMinor();
        }
        long totalPnl = totalVal - totalCost;
        String line1 =
                "元本 "
                        + MarketLayoutMath.formatCoins(totalCost)
                        + "  |  評価 "
                        + MarketLayoutMath.formatCoins(totalVal)
                        + "  |  損益 "
                        + MarketLayoutMath.formatSignedCoins(totalPnl);
        int innerW = ss.width() - 10;
        drawScaledText(
                g,
                trim(line1, Math.round(innerW / 0.74f)),
                ss.x() + 5,
                ss.y() + 4,
                0.74f,
                totalPnl >= 0L ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER,
                false);
        DividendSummary div = snapshot.dividend();
        String divLine =
                "日次配当(02:00 JST): 見込 +"
                        + MarketLayoutMath.formatCoins(div.nextEstimatedMinor())
                        + "（対象 "
                        + div.eligibleCount()
                        + " / 保有待 "
                        + div.pendingHoldCount()
                        + "・最低"
                        + div.minHoldHours()
                        + "h）";
        drawScaledText(
                g,
                trim(divLine, Math.round(innerW / 0.70f)),
                ss.x() + 5,
                ss.y() + 16,
                0.70f,
                McUiPalette.PARCHMENT_TEXT,
                false);

        Rect lw = layout.listWell();
        McGuiChrome.drawInsetWell(g, lw.x(), lw.y(), lw.width(), lw.height(), McUiPalette.WELL_BG);
        List<HoldingRow> holdings = snapshot.holdings();
        List<TradeRow> trades = snapshot.trades();
        int totalItems = holdings.size() + (trades.isEmpty() ? 0 : 1 + Math.min(4, trades.size()));
        int rowH = 26;
        int visibleRows = Math.max(1, (lw.height() - 6) / (rowH + 2));
        int maxScroll = Math.max(0, totalItems - visibleRows);
        listScroll = Math.max(0, Math.min(listScroll, maxScroll));

        if (holdings.isEmpty() && trades.isEmpty()) {
            g.text(
                    font,
                    "いま保有している銘柄はありません",
                    lw.x() + 10,
                    lw.y() + 12,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        } else {
            int y = lw.y() + 3;
            int idx = 0;
            for (HoldingRow h : holdings) {
                if (idx++ < listScroll) {
                    continue;
                }
                if (y + rowH > lw.bottom() - 2) {
                    break;
                }
                Rect rr = new Rect(lw.x() + 3, y, lw.width() - 6, rowH);
                boolean hov = rr.contains(mouseX, mouseY);
                McGuiChrome.drawStoneCard(
                        g,
                        rr.x(),
                        rr.y(),
                        rr.width(),
                        rr.height(),
                        hov,
                        false,
                        h.pnlMinor() >= 0L ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER);
                holdingHitboxes.add(new HoldingHitbox(rr, h.instrumentId()));
                drawScaledItem(g, resolveItemStack(h.iconMaterial()), rr.x() + 7, rr.y() + 5, 0.85f);
                int tx = rr.x() + 24;
                String head = h.name() + " (" + h.instrumentId() + ")";
                drawScaledText(g, head, tx, rr.y() + 3, 0.78f, McUiPalette.TEXT_PRIMARY, false);
                String divTag;
                if (h.fx()) {
                    divTag = "為替（配当対象外）";
                } else if (h.dividendEligible()) {
                    divTag = "配当対象 +" + MarketLayoutMath.formatCoins(h.estimatedDailyDividendMinor()) + "/日";
                } else {
                    divTag = "配当待ち（残約" + h.remainingHoldHours() + "時間）";
                }
                drawScaledText(g, divTag, tx, rr.y() + 14, 0.68f, McUiPalette.TEXT_SECONDARY, false);

                String valStr = MarketLayoutMath.formatCoins(h.valueMinor());
                String pnlStr = MarketLayoutMath.formatSignedCoins(h.pnlMinor()) + " (" + MarketLayoutMath.formatDeltaBps(h.pnlBps()) + ")";
                int vw = Math.round(font.width(valStr) * 0.76f);
                int pw = Math.round(font.width(pnlStr) * 0.68f);
                drawScaledText(g, valStr, rr.right() - 5 - vw, rr.y() + 3, 0.76f, McUiPalette.TEXT_PRICE_GOLD, false);
                drawScaledText(
                        g,
                        pnlStr,
                        rr.right() - 5 - pw,
                        rr.y() + 14,
                        0.68f,
                        h.pnlMinor() >= 0L ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER,
                        false);
                y += rowH + 2;
            }
            if (!trades.isEmpty() && y + 14 < lw.bottom() - 2) {
                if (idx++ >= listScroll) {
                    drawScaledText(g, "最近の約定履歴", lw.x() + 6, y + 2, 0.72f, McUiPalette.TEXT_PRIMARY, false);
                    y += 12;
                }
                int limitTrades = Math.min(4, trades.size());
                for (int tIdx = 0; tIdx < limitTrades; tIdx++) {
                    if (idx++ < listScroll) {
                        continue;
                    }
                    if (y + 14 > lw.bottom() - 2) {
                        break;
                    }
                    TradeRow tr = trades.get(tIdx);
                    g.fill(lw.x() + 3, y, lw.right() - 3, y + 13, McUiPalette.PARCHMENT_BG);
                    g.outline(lw.x() + 3, y, lw.width() - 6, 13, McUiPalette.PARCHMENT_BORDER);
                    String line =
                            tr.timeText()
                                    + " ["
                                    + tr.sideLabel()
                                    + "] "
                                    + tr.name()
                                    + " "
                                    + MarketLayoutMath.formatCoins(tr.amountMinor());
                    if (tr.profitMinor() > 0L) {
                        line += " 利益+" + MarketLayoutMath.formatCoins(tr.profitMinor());
                    }
                    drawScaledText(
                            g,
                            trim(line, Math.round((lw.width() - 12) / 0.70f)),
                            lw.x() + 6,
                            y + 3,
                            0.70f,
                            McUiPalette.PARCHMENT_TEXT,
                            false);
                    y += 15;
                }
            }
        }

        Rect ft = layout.listFooter();
        drawScaledText(
                g,
                "保有銘柄クリックでチャートへ移動  |  ホイールでスクロール",
                ft.x() + 2,
                ft.y() + 3,
                0.70f,
                McUiPalette.TEXT_SECONDARY,
                false);
    }

    private void renderOrdersTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect ss = layout.summaryStrip();
        McGuiChrome.drawParchmentSpeechBox(g, ss.x(), ss.y(), ss.width(), ss.height(), ss.x() + 20, false, false);
        int fxCnt = 0;
        int limCnt = 0;
        for (PendingRow p : snapshot.pendings()) {
            if ("FX".equalsIgnoreCase(p.category())) {
                fxCnt++;
            } else {
                limCnt++;
            }
        }
        drawScaledText(
                g,
                "為替締切予約: " + fxCnt + "件   /   指値・逆指値: " + limCnt + "件",
                ss.x() + 6,
                ss.y() + 5,
                0.78f,
                McUiPalette.PARCHMENT_TEXT,
                false);
        drawScaledText(
                g,
                "右の「取消」ボタンで即時解除・拘束コイン返金（為替は締切前まで）",
                ss.x() + 6,
                ss.y() + 16,
                0.74f,
                McUiPalette.TEXT_SECONDARY,
                false);

        Rect lw = layout.listWell();
        McGuiChrome.drawInsetWell(g, lw.x(), lw.y(), lw.width(), lw.height(), McUiPalette.WELL_BG);
        List<PendingRow> rows = snapshot.pendings();
        int rowH = 28;
        int visibleRows = Math.max(1, (lw.height() - 6) / (rowH + 2));
        listScroll = Math.max(0, Math.min(listScroll, Math.max(0, rows.size() - visibleRows)));

        if (rows.isEmpty()) {
            g.text(
                    font,
                    "いま予約中の注文・指値はありません",
                    lw.x() + 10,
                    lw.y() + 12,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        } else {
            int y = lw.y() + 3;
            for (int i = listScroll; i < rows.size(); i++) {
                if (y + rowH > lw.bottom() - 2) {
                    break;
                }
                PendingRow p = rows.get(i);
                Rect rr = new Rect(lw.x() + 3, y, lw.width() - 6, rowH);
                boolean isFx = "FX".equalsIgnoreCase(p.category());
                McGuiChrome.drawStoneCard(
                        g,
                        rr.x(),
                        rr.y(),
                        rr.width(),
                        rr.height(),
                        false,
                        false,
                        isFx ? 0xFF28649C : McUiPalette.TAB_ACTIVE_GOLD);

                int btnW = 36;
                Rect cancelRect = new Rect(rr.right() - btnW - 4, rr.y() + 6, btnW, 16);
                int textMaxW = cancelRect.x() - (rr.x() + 8) - 4;
                String line1 =
                        "["
                                + p.sideLabel()
                                + "] "
                                + p.name()
                                + "  "
                                + MarketLayoutMath.formatCoins(p.amountMinor());
                g.text(
                        font,
                        trim(line1, textMaxW),
                        rr.x() + 7,
                        rr.y() + 4,
                        McUiPalette.TEXT_PRIMARY,
                        false);
                String line2 =
                        isFx
                                ? "次回公表値で約定  /  締切 " + p.deadlineText() + " JST"
                                : "目標 "
                                        + MarketLayoutMath.formatCoins(p.targetUnitMinor())
                                        + " "
                                        + p.conditionLabel()
                                        + "  /  期限 "
                                        + p.deadlineText()
                                        + " JST";
                g.text(
                        font,
                        trim(line2, textMaxW),
                        rr.x() + 7,
                        rr.y() + 16,
                        McUiPalette.TEXT_SECONDARY,
                        false);

                boolean btnHov = p.cancellable() && cancelRect.contains(mouseX, mouseY);
                McGuiChrome.drawStoneCard(
                        g,
                        cancelRect.x(),
                        cancelRect.y(),
                        cancelRect.width(),
                        cancelRect.height(),
                        btnHov,
                        !p.cancellable(),
                        McUiPalette.ACCENT_NONE);
                String lbl = p.cancellable() ? "取消" : "締切済";
                int lwBtn = Math.round(font.width(lbl) * 0.72f);
                drawScaledText(
                        g,
                        lbl,
                        cancelRect.x() + (cancelRect.width() - lwBtn) / 2,
                        cancelRect.y() + 5,
                        0.72f,
                        p.cancellable() ? McUiPalette.TEXT_DANGER : McUiPalette.DISABLED_BTN_TEXT,
                        false);
                if (p.cancellable()) {
                    cancelHitboxes.add(new CancelHitbox(cancelRect, p));
                }
                y += rowH + 2;
            }
        }

        Rect ft = layout.listFooter();
        String foot = !snapshot.notice().isBlank() ? snapshot.notice() : "チャート・売買タブから新規指値・逆指値を作成できます";
        drawScaledText(
                g,
                trim(foot, Math.round(ft.width() / 0.76f)),
                ft.x() + 2,
                ft.y() + 2,
                0.76f,
                McUiPalette.TEXT_SECONDARY,
                false);
    }

    private void renderNewsTab(GuiGraphicsExtractor g) {
        Rect ss = layout.summaryStrip();
        McGuiChrome.drawParchmentSpeechBox(g, ss.x(), ss.y(), ss.width(), ss.height(), ss.x() + 20, false, false);
        int leftMaxW = Math.max(40, ss.width() - 112);
        String topLine = "市場NEWS板  ·  相場局面: " + snapshot.regimeLabel();
        drawScaledText(
                g,
                trim(topLine, Math.round(leftMaxW / 0.80f)),
                ss.x() + 6,
                ss.y() + 4,
                0.80f,
                McUiPalette.PARCHMENT_TEXT,
                false);
        String subLine =
                snapshot.newsNotifyEnabled()
                        ? "速報トースト ON（急変・為替・配当を右上に通知）"
                        : "速報トースト OFF（既定 OFF・右のボタンで ON に切替）";
        drawScaledText(
                g,
                trim(subLine, Math.round(leftMaxW / 0.74f)),
                ss.x() + 6,
                ss.y() + 16,
                0.74f,
                snapshot.newsNotifyEnabled() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY,
                false);

        Rect lw = layout.listWell();
        McGuiChrome.drawInsetWell(g, lw.x(), lw.y(), lw.width(), lw.height(), McUiPalette.WELL_BG);
        List<NewsRow> rows = snapshot.news();
        int rowH = 30;
        int visibleRows = Math.max(1, (lw.height() - 6) / (rowH + 2));
        listScroll = Math.max(0, Math.min(listScroll, Math.max(0, rows.size() - visibleRows)));

        if (rows.isEmpty()) {
            g.text(
                    font,
                    "まだ市場NEWSはありません",
                    lw.x() + 10,
                    lw.y() + 12,
                    McUiPalette.TEXT_PRIMARY,
                    false);
        } else {
            int y = lw.y() + 3;
            for (int i = listScroll; i < rows.size(); i++) {
                if (y + rowH > lw.bottom() - 2) {
                    break;
                }
                NewsRow n = rows.get(i);
                Rect rr = new Rect(lw.x() + 3, y, lw.width() - 6, rowH);
                int accent = MarketLayoutMath.categoryAccentColor(n.category(), n.deltaBps());
                // Parchment-tinted news card for crystal-clear reading
                g.fill(rr.x() + 1, rr.y() + 1, rr.right() - 1, rr.bottom() - 1, McUiPalette.PARCHMENT_BG);
                g.outline(rr.x(), rr.y(), rr.width(), rr.height(), McUiPalette.PARCHMENT_BORDER);
                g.fill(rr.x() + 1, rr.y() + 1, rr.x() + 3, rr.bottom() - 1, accent);

                int tx = rr.x() + 7;
                int maxW = rr.width() - 12;
                String meta = "[" + n.categoryLabel() + "]  " + n.timeText();
                drawScaledText(g, meta, tx, rr.y() + 2, 0.72f, McUiPalette.TEXT_PRICE_GOLD, false);
                drawScaledText(
                        g,
                        trim(n.headline(), Math.round(maxW / 0.80f)),
                        tx,
                        rr.y() + 10,
                        0.80f,
                        McUiPalette.PARCHMENT_TEXT,
                        false);
                if (!n.detail().isBlank()) {
                    drawScaledText(
                            g,
                            trim(n.detail(), Math.round(maxW / 0.72f)),
                            tx,
                            rr.y() + 20,
                            0.72f,
                            McUiPalette.TEXT_SECONDARY,
                            false);
                }
                y += rowH + 2;
            }
        }

        Rect ft = layout.listFooter();
        String foot =
                !snapshot.notice().isBlank()
                        ? snapshot.notice()
                        : "最新 " + rows.size() + "件を表示  |  ホイールでスクロール";
        drawScaledText(
                g,
                trim(foot, Math.round(ft.width() / 0.76f)),
                ft.x() + 2,
                ft.y() + 2,
                0.76f,
                McUiPalette.TEXT_SECONDARY,
                false);
    }

    private void drawChartActiveHighlights(GuiGraphicsExtractor g, InstrumentRow sel) {
        Button activeStyle = lineChartMode ? modeLineBtn : modeCandleBtn;
        if (activeStyle != null && activeStyle.visible) {
            g.fill(activeStyle.getX() + 1, activeStyle.getY() + activeStyle.getHeight() - 2, activeStyle.getX() + activeStyle.getWidth() - 1, activeStyle.getY() + activeStyle.getHeight(), McUiPalette.TAB_ACTIVE_GOLD);
        }
        Button activeTf =
                switch (snapshot.timeframe()) {
                    case MarketSnapshot.TF_1H -> tf1hBtn;
                    case MarketSnapshot.TF_1D -> tf1dBtn;
                    default -> tf10mBtn;
                };
        if (activeTf != null && activeTf.visible) {
            g.fill(activeTf.getX() + 1, activeTf.getY() + activeTf.getHeight() - 2, activeTf.getX() + activeTf.getWidth() - 1, activeTf.getY() + activeTf.getHeight(), McUiPalette.TAB_ACTIVE_GOLD);
        }
        if (sel != null && !sel.fx()) {
            Button activeOrd =
                    switch (orderMode) {
                        case MODE_LIMIT_BUY -> ordLimitBuyBtn;
                        case MODE_LIMIT_SELL -> ordLimitSellBtn;
                        case MODE_STOP_SELL -> ordStopSellBtn;
                        default -> ordMarketBtn;
                    };
            if (activeOrd != null && activeOrd.visible) {
                g.fill(activeOrd.getX() + 1, activeOrd.getY() + activeOrd.getHeight() - 2, activeOrd.getX() + activeOrd.getWidth() - 1, activeOrd.getY() + activeOrd.getHeight(), McUiPalette.TAB_ACTIVE_GOLD);
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT || layout == null || snapshot == null) {
            return false;
        }
        double mx = event.x();
        double my = event.y();

        // Click left instrument list
        if (layout.instrumentRail().contains(mx, my)) {
            List<InstrumentRow> rows = snapshot.instruments();
            for (int i = 0; i < rows.size(); i++) {
                Rect rr = layout.instrumentRow(i, rows.size());
                if (rr.contains(mx, my)) {
                    MarketNetworking.select(rows.get(i).id());
                    return true;
                }
            }
        }

        // Click cancel buttons in ORDERS tab
        for (CancelHitbox hb : cancelHitboxes) {
            if (hb.rect().contains(mx, my)) {
                if ("FX".equalsIgnoreCase(hb.row().category())) {
                    MarketNetworking.cancelFx(hb.row().orderId());
                } else {
                    MarketNetworking.cancelLimit(hb.row().orderId());
                }
                return true;
            }
        }

        // B-238 BOARD tab: instrument cycle + quote-bound board purchase
        if (boardCycleRect != null && boardCycleRect.contains(mx, my)) {
            cycleBoardInstrument();
            return true;
        }
        for (BoardHitbox hb : boardHitboxes) {
            if (hb.rect().contains(mx, my)) {
                EquipmentRejectReason reject =
                        hb.row().resolveRejectReason(snapshot.equipmentContractVersion());
                if (isBoardRequotePending()
                        || !normalizeBoardSelection(hb.row().optionArg())
                                .equals(normalizeBoardSelection(boardInstrumentSelection))) {
                    localFeedback = "銘柄切替中です（再見積待ち）";
                } else if (reject != null) {
                    localFeedback = reject.displayMessageJa();
                } else if (snapshot.balanceMinor() < hb.row().expectedPriceMinor()) {
                    localFeedback = "コインが不足しています";
                } else {
                    localFeedback = "";
                    MarketNetworking.buyBoard(hb.row(), boardInstrumentSelection);
                }
                return true;
            }
        }

        // Click holding card in PORTFOLIO tab to inspect its chart
        for (HoldingHitbox hb : holdingHitboxes) {
            if (hb.rect().contains(mx, my)) {
                MarketNetworking.select(hb.instrumentId());
                MarketNetworking.switchTab(MarketSnapshot.TAB_CHART);
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null
                && !MarketSnapshot.TAB_CHART.equals(snapshot.tab())
                && layout.listWell().contains(mouseX, mouseY)) {
            if (scrollY < 0) {
                listScroll++;
            } else if (scrollY > 0 && listScroll > 0) {
                listScroll--;
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (amountInput != null && amountInput.isFocused()) {
            return amountInput.keyPressed(event) || super.keyPressed(event);
        }
        if (targetInput != null && targetInput.isFocused()) {
            return targetInput.keyPressed(event) || super.keyPressed(event);
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        notifyServerCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        notifyServerCloseOnce();
        super.removed();
    }

    private void notifyServerCloseOnce() {
        if (!closeNotified) {
            closeNotified = true;
            MarketNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void switchTab(String tab) {
        localFeedback = "";
        listScroll = 0;
        MarketNetworking.switchTab(tab);
    }

    private void selectOrderMode(String mode) {
        orderMode = mode;
        localFeedback = "";
        InstrumentRow sel = snapshot == null ? null : snapshot.selectedInstrument();
        if (sel != null && targetInput != null && targetInput.getValue().isBlank() && sel.unitMinor() > 0L) {
            targetInput.setValue(formatPlainCoins(sel.unitMinor()));
        }
        syncWidgets();
    }

    private void setAmount(String amount) {
        if (amountInput != null) {
            amountInput.setValue(amount);
        }
    }

    private void submitMarketTrade(boolean buy) {
        InstrumentRow sel = snapshot == null ? null : snapshot.selectedInstrument();
        if (sel == null) {
            return;
        }
        Long coins = parsePositiveCoins(amountInput == null ? "" : amountInput.getValue());
        if (coins == null) {
            localFeedback = "正の整数コイン額を入力してください（例: 100）";
            return;
        }
        localFeedback = "";
        if (buy) {
            MarketNetworking.buy(sel.id(), coins, sel.generation());
        } else {
            MarketNetworking.sell(sel.id(), coins, sel.generation());
        }
    }

    private void submitLimitOrder() {
        InstrumentRow sel = snapshot == null ? null : snapshot.selectedInstrument();
        if (sel == null || sel.fx()) {
            return;
        }
        Long coins = parsePositiveCoins(amountInput == null ? "" : amountInput.getValue());
        if (coins == null) {
            localFeedback = "正の整数コイン額を入力してください（例: 100）";
            return;
        }
        String target = targetInput == null ? "" : targetInput.getValue().trim();
        if (!target.matches("[0-9]+(\\.[0-9]{1,2})?")) {
            localFeedback = "目標株価は数値で入力してください（例: 95 または 95.50）";
            return;
        }
        localFeedback = "";
        switch (orderMode) {
            case MODE_LIMIT_SELL -> MarketNetworking.limitSell(sel.id(), coins, target);
            case MODE_STOP_SELL -> MarketNetworking.stopSell(sel.id(), coins, target);
            default -> MarketNetworking.limitBuy(sel.id(), coins, target);
        }
    }

    // ======================== clientBot Test Helpers ========================

    public void selectInstrumentForTest(String id) {
        MarketNetworking.select(id);
    }

    /** Gate 3: cycles the board instrument exactly like the on-screen cycle button. */
    public void cycleBoardInstrumentForTest() {
        cycleBoardInstrument();
    }

    /** Gate 3: current local board selection ("" = auto-cycle). */
    public String boardInstrumentSelectionForTest() {
        return boardInstrumentSelection;
    }

    /** Gate 3: true while a board switch waits for its re-quoted snapshot. */
    public boolean isBoardRequotePendingForTest() {
        return isBoardRequotePending();
    }

    public void switchTabForTest(String tab) {
        switchTab(tab);
    }

    public void setLineChartModeForTest(boolean lineMode) {
        this.lineChartMode = lineMode;
        syncWidgets();
    }

    public void setOrderModeForTest(String mode) {
        selectOrderMode(mode);
    }

    public void setHoveredCandleIndexForTest(Integer index) {
        this.testHoveredCandleIdx = index;
    }

    public void toggleNewsNotifyForTest() {
        MarketNetworking.toggleNewsNotify();
    }

    private static Long parsePositiveCoins(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.matches("[1-9][0-9]*")) {
            return null;
        }
        try {
            long val = Long.parseLong(trimmed);
            return val > 0L && val <= 10_000_000L ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String formatPlainCoins(long minor) {
        long whole = Math.max(1L, minor / 100L);
        long frac = Math.abs(minor % 100L);
        return frac == 0L ? Long.toString(whole) : String.format(Locale.ROOT, "%d.%02d", whole, frac);
    }

    private void drawScaledText(
            GuiGraphicsExtractor g, String text, int x, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, color, shadow);
        } finally {
            pose.popMatrix();
        }
    }

    private static void drawScaledItem(GuiGraphicsExtractor g, ItemStack stack, int x, int y, float scale) {
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.item(stack, 0, 0);
        } finally {
            pose.popMatrix();
        }
    }

    private String trim(String text, int maxPx) {
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return "";
        }
        if (font.width(text) <= maxPx) {
            return text;
        }
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) {
            return ell;
        }
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    private static ItemStack resolveItemStack(String material) {
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.PAPER);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.PAPER);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.PAPER);
        if (item == Items.AIR) {
            item = Items.PAPER;
        }
        return new ItemStack(item);
    }
}

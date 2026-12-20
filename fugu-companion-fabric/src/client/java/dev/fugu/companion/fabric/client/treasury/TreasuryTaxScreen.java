package dev.fugu.companion.fabric.client.treasury;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.signshop.SignShopLayoutMath;
import dev.fugu.companion.client.treasury.TreasuryClientState;
import dev.fugu.companion.client.treasury.TreasuryLayoutMath;
import dev.fugu.companion.client.treasury.TreasuryLayoutMath.Layout;
import dev.fugu.companion.client.treasury.TreasuryLayoutMath.Rect;
import dev.fugu.companion.client.treasury.TreasurySnapshot;
import dev.fugu.companion.client.treasury.TreasurySnapshot.RedemptionRow;
import dev.fugu.companion.client.treasury.TreasurySnapshot.TaxBracket;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C Minecraft-native stone & wood Companion screen ({@code 442x256}) for {@code /tax} and
 * {@code /treasury}: left stone pane for personal Jobs progressive tax + bracket meter, right
 * stone pane with top-attached tabs for Server Treasury Overview (goal gauge, active cashback
 * boost, tax rate summary), Redemption History, and OP-only Zero-Inflation 1-C Redemption Controls.
 */
public final class TreasuryTaxScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter HIST_TIME_FMT =
            DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(JST);
    private static final ItemStack EMERALD_ICON = new ItemStack(Items.EMERALD);
    private static final ItemStack GOLD_ICON = new ItemStack(Items.GOLD_INGOT);
    private static final long MAX_AMOUNT_MINOR = 1_000_000_000_000L;
    private static final long CONFIRM_ARM_MIN_MS = 300L;
    private static final long CONFIRM_ARM_MAX_MS = 5_000L;

    private static final String OP_DIVIDEND = "DIVIDEND";
    private static final String OP_BOOST = "BOOST";
    private static final String OP_GRANT = "GRANT";
    private static final String OP_BURN = "BURN";
    private static final int PARCHMENT_AMBER_INK = 0xFF662E00;
    private static final int PARCHMENT_GREEN_INK = 0xFF0F4A23;
    private static final int PARCHMENT_MUTED_INK = 0xFF3A332B;
    private static final int HINT_LIGHT_GRAY = 0xFFA8A8A8;

    private final Screen parent;
    private TreasurySnapshot snapshot;
    private Layout layout;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;

    private int historyScroll;
    private String opMode = OP_BOOST;
    private int grantTargetIdx;
    private boolean autoDraftEnabled;
    private String autoDraftMode = "boost";
    private boolean defaultsSeeded;
    private String localNotice = "";
    private boolean localNoticeError;
    private String armedOpAction = "";
    private long armedOpAtMs;

    // Top-attached Creative Tabs
    private McCreativeTabButton tabOverviewBtn;
    private McCreativeTabButton tabHistoryBtn;
    private McCreativeTabButton tabAdminBtn;

    // Footer buttons
    private McLightDisabledButton refreshBtn;
    private McLightDisabledButton classicBtn;

    // OP Admin mode tabs
    private OpModeButton modeDividendBtn;
    private OpModeButton modeBoostBtn;
    private OpModeButton modeGrantBtn;
    private OpModeButton modeBurnBtn;

    // OP Admin inputs & execute
    private EditBox primaryAmountBox;
    private EditBox boostPctBox;
    private EditBox boostMinBox;
    private EditBox noteBox;
    private McLightDisabledButton grantTargetBtn;
    private McLightDisabledButton opExecuteBtn;
    private McLightDisabledButton opStopBoostBtn;

    // OP Auto-trigger controls
    private McLightDisabledButton autoToggleBtn;
    private McLightDisabledButton autoModeBtn;
    private EditBox autoThresholdBox;
    private McLightDisabledButton autoSaveBtn;

    public TreasuryTaxScreen(Screen parent) {
        super(Component.literal("税とサーバー国庫"));
        this.parent = parent;
        this.snapshot = TreasuryClientState.get().snapshot();
        this.autoDraftEnabled = this.snapshot.autoEnabled();
        this.autoDraftMode = this.snapshot.autoMode();
    }

    public void markServerClosed() {
        this.serverClosed = true;
    }

    public TreasurySnapshot currentSnapshot() {
        return snapshot;
    }

    public void onSnapshotUpdated(TreasurySnapshot updated) {
        if (updated == null) {
            return;
        }
        boolean prevAdmin = snapshot != null && snapshot.isAdmin();
        String prevTab = snapshot == null ? "" : snapshot.activeTab();
        this.snapshot = updated;
        this.autoDraftEnabled = updated.autoEnabled();
        this.autoDraftMode = updated.autoMode();
        if (!updated.notice().isBlank()) {
            this.localNotice = "";
            this.localNoticeError = false;
        }
        if (autoThresholdBox != null && !autoThresholdBox.isFocused()) {
            autoThresholdBox.setValue(
                    SignShopLayoutMath.formatPlainInput(
                            updated.autoThresholdMinor(), updated.currencyScale()));
        }
        if (!defaultsSeeded && primaryAmountBox != null) {
            seedDefaultOpInputs();
        }
        if (prevAdmin != updated.isAdmin()) {
            if (layout != null) {
                rebuildWidgets();
                return;
            }
        } else if (!prevTab.equals(updated.activeTab())) {
            this.historyScroll = 0;
            if (!this.armedOpAction.isEmpty()) {
                this.armedOpAction = "";
                this.localNotice = "";
                this.localNoticeError = false;
            }
        }
        syncWidgets();
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || !TreasuryClientState.get().hasSnapshot()) {
            snapshot = TreasuryClientState.get().snapshot();
        }
        layout = TreasuryLayoutMath.compute(width, height);

        BackToMenuButtonMath.Rect backToMenuRect =
                BackToMenuButtonMath.aboveContainer(
                        width,
                        height,
                        layout.leftPane().x(),
                        layout.leftPane().y(),
                        layout.leftPane().width(),
                        layout.tabBar().height());
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(this, backToMenuRect, "tax", this::notifyCloseOnce));
        }
        boolean isAdmin = snapshot.isAdmin();

        // Top-attached Creative Tabs
        Rect t0 = layout.tabRect(0, isAdmin);
        Rect t1 = layout.tabRect(1, isAdmin);
        tabOverviewBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t0.x(),
                                t0.y(),
                                t0.width(),
                                t0.height(),
                                Component.literal("今日の税・国庫"),
                                b -> switchTab(TreasurySnapshot.TAB_OVERVIEW),
                                () -> TreasurySnapshot.TAB_OVERVIEW.equals(snapshot.activeTab())));
        tabHistoryBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t1.x(),
                                t1.y(),
                                t1.width(),
                                t1.height(),
                                Component.literal("還元履歴"),
                                b -> switchTab(TreasurySnapshot.TAB_HISTORY),
                                () -> TreasurySnapshot.TAB_HISTORY.equals(snapshot.activeTab())));
        if (isAdmin) {
            Rect t2 = layout.tabRect(2, true);
            tabAdminBtn =
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    t2.x(),
                                    t2.y(),
                                    t2.width(),
                                    t2.height(),
                                    Component.literal("国庫管理(OP)"),
                                    b -> switchTab(TreasurySnapshot.TAB_ADMIN),
                                    () -> TreasurySnapshot.TAB_ADMIN.equals(snapshot.activeTab())));
        } else {
            tabAdminBtn = null;
        }

        // Right footer buttons
        Rect rb = layout.refreshBtn();
        refreshBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.x(),
                                rb.y(),
                                rb.width(),
                                rb.height(),
                                Component.literal("更新"),
                                b -> TreasuryNetworking.refresh()));
        Rect cb = layout.classicBtn();
        classicBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cb.x(),
                                cb.y(),
                                cb.width(),
                                cb.height(),
                                Component.literal("チャット表示"),
                                b -> TreasuryNetworking.openClassic()));

        // OP Admin mode buttons (dedicated active highlight, never rendered as disabled gray)
        Rect ac = layout.adminActionCard();
        int mGap = 3;
        int mPad = 6;
        int mW = (ac.width() - mPad * 2 - mGap * 3) / 4;
        int mY = ac.bottom() - 21;
        modeBoostBtn =
                addRenderableWidget(
                        new OpModeButton(
                                ac.x() + mPad,
                                mY,
                                mW,
                                16,
                                Component.literal("ブースト"),
                                b -> setOpMode(OP_BOOST),
                                () -> OP_BOOST.equals(opMode)));
        modeDividendBtn =
                addRenderableWidget(
                        new OpModeButton(
                                ac.x() + mPad + (mW + mGap),
                                mY,
                                mW,
                                16,
                                Component.literal("均等配当"),
                                b -> setOpMode(OP_DIVIDEND),
                                () -> OP_DIVIDEND.equals(opMode)));
        modeGrantBtn =
                addRenderableWidget(
                        new OpModeButton(
                                ac.x() + mPad + (mW + mGap) * 2,
                                mY,
                                mW,
                                16,
                                Component.literal("イベント支給"),
                                b -> setOpMode(OP_GRANT),
                                () -> OP_GRANT.equals(opMode)));
        modeBurnBtn =
                addRenderableWidget(
                        new OpModeButton(
                                ac.x() + mPad + (mW + mGap) * 3,
                                mY,
                                ac.right() - mPad - (ac.x() + mPad + (mW + mGap) * 3),
                                16,
                                Component.literal("国庫焼却"),
                                b -> setOpMode(OP_BURN),
                                () -> OP_BURN.equals(opMode)));

        // Preserve existing EditBox contents across resize/rebuild
        String prevPrimary = primaryAmountBox != null ? primaryAmountBox.getValue() : null;
        String prevPct = boostPctBox != null ? boostPctBox.getValue() : null;
        String prevMin = boostMinBox != null ? boostMinBox.getValue() : null;
        String prevNote = noteBox != null ? noteBox.getValue() : null;
        String prevThr = autoThresholdBox != null ? autoThresholdBox.getValue() : null;

        // OP Admin inputs (left padded >= 8px to clear drawStoneCard 2px accent ribbon cleanly)
        Rect r1 = layout.adminInputRow1();
        Rect r2 = layout.adminInputRow2();
        int r1CtrlY = r1.bottom() - 20;
        int r2CtrlY = r2.bottom() - 20;
        int cardInL = 8;
        int cardInR = 6;
        int r1Gap = 6;
        int r1InnerW = Math.max(150, r1.width() - cardInL - cardInR);
        int boostPctW = Math.max(46, (r1InnerW - r1Gap * 2) * 26 / 100);
        int boostMinW = Math.max(48, (r1InnerW - r1Gap * 2) * 28 / 100);
        int amtW = Math.max(72, r1InnerW - boostPctW - boostMinW - r1Gap * 2);
        int amtX = r1.x() + cardInL;
        int pctX = amtX + amtW + r1Gap;
        int minX = pctX + boostPctW + r1Gap;
        primaryAmountBox =
                new EditBox(font, amtX, r1CtrlY, amtW, 16, Component.literal("金額"));
        primaryAmountBox.setMaxLength(14);
        addRenderableWidget(primaryAmountBox);

        boostPctBox = new EditBox(font, pctX, r1CtrlY, boostPctW, 16, Component.literal("倍率%"));
        boostPctBox.setMaxLength(4);
        addRenderableWidget(boostPctBox);

        boostMinBox =
                new EditBox(
                        font,
                        minX,
                        r1CtrlY,
                        Math.max(44, r1.right() - cardInR - minX),
                        16,
                        Component.literal("時間分"));
        boostMinBox.setMaxLength(4);
        addRenderableWidget(boostMinBox);

        grantTargetBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                pctX,
                                r1CtrlY,
                                Math.max(56, r1.right() - cardInR - pctX),
                                16,
                                Component.literal("対象: -"),
                                b -> cycleGrantTarget()));

        int execW = 92;
        noteBox =
                new EditBox(
                        font,
                        r2.x() + cardInL,
                        r2CtrlY,
                        Math.max(76, r2.width() - cardInL - cardInR - execW - 6),
                        16,
                        Component.literal("メモ"));
        noteBox.setMaxLength(40);
        noteBox.setHint(
                Component.literal("理由・メモ（任意）").withStyle(s -> s.withColor(HINT_LIGHT_GRAY)));
        addRenderableWidget(noteBox);

        opExecuteBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                r2.right() - cardInR - execW,
                                r2CtrlY,
                                execW,
                                16,
                                Component.literal("実行"),
                                b -> executeOpAction()));
        opStopBoostBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                r2.x() + cardInL,
                                r2CtrlY,
                                86,
                                16,
                                Component.literal("ブースト停止"),
                                b -> {
                                    if (snapshot.isAdmin()) {
                                        TreasuryNetworking.adminBoostStop();
                                    }
                                }));

        // OP Auto-trigger card (uniform height=18, 6px/8px inset padding, 4px gaps, header + threshold label)
        Rect ab = layout.adminAutoBar();
        int aCtrlH = ab.height() >= 44 ? 18 : 16;
        int ay = ab.height() >= 48 ? (ab.y() + 20) : (ab.y() + Math.max(2, (ab.height() - aCtrlH) / 2));
        int aGap = 4;
        int togX = ab.x() + cardInL;
        int togW = 54;
        int modeX = togX + togW + aGap;
        int modeW = 68;
        int saveW = 40;
        int saveX = ab.right() - cardInR - saveW;
        int thrX = modeX + modeW + aGap;
        int thrW = Math.max(40, saveX - aGap - thrX);
        autoToggleBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                togX,
                                ay,
                                togW,
                                aCtrlH,
                                Component.literal("自動:OFF"),
                                b -> {
                                    autoDraftEnabled = !autoDraftEnabled;
                                    syncWidgets();
                                }));
        autoModeBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                modeX,
                                ay,
                                modeW,
                                aCtrlH,
                                Component.literal("方式:ブースト"),
                                b -> {
                                    autoDraftMode = "dividend".equals(autoDraftMode) ? "boost" : "dividend";
                                    syncWidgets();
                                }));
        autoThresholdBox = new EditBox(font, thrX, ay, thrW, aCtrlH, Component.literal("閾値"));
        autoThresholdBox.setMaxLength(12);
        autoThresholdBox.setValue(
                prevThr != null
                        ? prevThr
                        : SignShopLayoutMath.formatPlainInput(
                                snapshot.autoThresholdMinor(), snapshot.currencyScale()));
        addRenderableWidget(autoThresholdBox);

        autoSaveBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                saveX,
                                ay,
                                saveW,
                                aCtrlH,
                                Component.literal("保存"),
                                b -> submitAutoSettings()));

        if (!defaultsSeeded || prevPrimary == null) {
            seedDefaultOpInputs();
        } else {
            primaryAmountBox.setValue(prevPrimary);
            if (prevPct != null) {
                boostPctBox.setValue(prevPct);
            }
            if (prevMin != null) {
                boostMinBox.setValue(prevMin);
            }
            if (prevNote != null) {
                noteBox.setValue(prevNote);
            }
        }
        syncWidgets();
    }

    private void seedDefaultOpInputs() {
        defaultsSeeded = true;
        int scale = snapshot.currencyScale();
        long amount =
                OP_BOOST.equals(opMode)
                        ? snapshot.defaultBoostBudgetMinor()
                        : snapshot.defaultDividendMinor();
        if (amount <= 0L) {
            amount = 1_000_000L;
        }
        primaryAmountBox.setValue(SignShopLayoutMath.formatPlainInput(amount, scale));
        boostPctBox.setValue(String.valueOf(Math.max(1, snapshot.defaultBoostBonusBps() / 100)));
        boostMinBox.setValue(String.valueOf(Math.max(1, snapshot.defaultBoostDurationMinutes())));
    }

    private void setOpMode(String next) {
        if (next == null) {
            return;
        }
        opMode = next;
        armedOpAction = "";
        localNotice = "";
        if (primaryAmountBox != null && snapshot != null) {
            int scale = snapshot.currencyScale();
            if (OP_BOOST.equals(next)) {
                primaryAmountBox.setValue(
                        SignShopLayoutMath.formatPlainInput(snapshot.defaultBoostBudgetMinor(), scale));
            } else if (OP_DIVIDEND.equals(next)) {
                primaryAmountBox.setValue(
                        SignShopLayoutMath.formatPlainInput(snapshot.defaultDividendMinor(), scale));
            } else if (OP_GRANT.equals(next)) {
                primaryAmountBox.setValue("5000");
            } else {
                primaryAmountBox.setValue("10000");
            }
        }
        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        boolean showAdmin =
                snapshot.isAdmin() && TreasurySnapshot.TAB_ADMIN.equals(snapshot.activeTab());

        modeBoostBtn.visible = showAdmin;
        modeDividendBtn.visible = showAdmin;
        modeGrantBtn.visible = showAdmin;
        modeBurnBtn.visible = showAdmin;
        modeBoostBtn.active = showAdmin;
        modeDividendBtn.active = showAdmin;
        modeGrantBtn.active = showAdmin;
        modeBurnBtn.active = showAdmin;

        setBoxVisible(primaryAmountBox, showAdmin);
        setBoxVisible(boostPctBox, showAdmin && OP_BOOST.equals(opMode));
        setBoxVisible(boostMinBox, showAdmin && OP_BOOST.equals(opMode));
        grantTargetBtn.visible = showAdmin && OP_GRANT.equals(opMode);
        setBoxVisible(noteBox, showAdmin && (OP_GRANT.equals(opMode) || OP_BURN.equals(opMode)));
        opExecuteBtn.visible = showAdmin;
        opStopBoostBtn.visible = showAdmin && OP_BOOST.equals(opMode);
        opStopBoostBtn.active = showAdmin && snapshot.boostActive();

        List<String> players = snapshot.onlinePlayers();
        if (players.isEmpty()) {
            grantTargetBtn.setMessage(Component.literal("オンラインなし"));
            grantTargetBtn.active = false;
        } else {
            grantTargetIdx = Math.floorMod(grantTargetIdx, players.size());
            grantTargetBtn.setMessage(Component.literal("対象: " + players.get(grantTargetIdx)));
            grantTargetBtn.active = showAdmin;
        }

        boolean armed = isOpArmedNow(opMode);
        String execLabel =
                switch (opMode) {
                    case OP_DIVIDEND -> armed ? "⚠確定:配当" : "全員へ配当";
                    case OP_BOOST -> "ブースト開始";
                    case OP_GRANT -> "国庫から支給";
                    case OP_BURN -> armed ? "⚠確定:焼却" : "国庫を焼却";
                    default -> "実行";
                };
        opExecuteBtn.setMessage(Component.literal(execLabel));
        opExecuteBtn.active = showAdmin && (!OP_GRANT.equals(opMode) || !players.isEmpty());

        autoToggleBtn.visible = showAdmin;
        autoToggleBtn.active = showAdmin;
        autoModeBtn.visible = showAdmin;
        autoModeBtn.active = showAdmin;
        setBoxVisible(autoThresholdBox, showAdmin);
        autoSaveBtn.visible = showAdmin;
        autoSaveBtn.active = showAdmin;
        autoToggleBtn.setMessage(Component.literal(autoDraftEnabled ? "自動:ON" : "自動:OFF"));
        autoModeBtn.setMessage(
                Component.literal("dividend".equals(autoDraftMode) ? "方式:配当" : "方式:ブースト"));
    }

    @Override
    public void tick() {
        super.tick();
        if (!armedOpAction.isEmpty() && !isOpArmedNow(armedOpAction)) {
            armedOpAction = "";
            localNotice = "";
            localNoticeError = false;
            syncWidgets();
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (layout == null) {
            super.extractRenderState(g, mouseX, mouseY, partialTick);
            return;
        }
        try {
            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            renderLeftPersonalTax(g);
            renderRightHeader(g);

            if (TreasurySnapshot.TAB_HISTORY.equals(snapshot.activeTab())) {
                renderHistoryTab(g);
            } else if (snapshot.isAdmin() && TreasurySnapshot.TAB_ADMIN.equals(snapshot.activeTab())) {
                renderAdminTab(g);
            } else {
                renderOverviewTab(g);
            }

            renderRightFooterNotice(g);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("TreasuryTaxScreen render failed", t);
            }
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);
    }

    private void renderLeftPersonalTax(GuiGraphicsExtractor g) {
        Rect lh = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(g, lh.x(), lh.y(), lh.width(), lh.height(), McUiPalette.DEFAULT_TRADER_ACCENT);
        g.text(font, trim("本日の職業収入と税", lh.width() - 12), lh.x() + 9, lh.y() + 5, McUiPalette.WOOD_HEADER_TEXT, true);

        // Personal income & progress card
        Rect pc = layout.personalIncomeCard();
        McGuiChrome.drawParchmentSpeechBox(g, pc.x(), pc.y(), pc.width(), pc.height(), pc.x() + 18, false, false);
        int x = pc.x() + 6;
        int w = pc.width() - 12;
        int y = pc.y() + 5;
        int scale = snapshot.currencyScale();

        g.text(font, "本日のJobs収入", x, y, McUiPalette.INK_SECONDARY, false);
        y += 10;
        String grossStr = TreasuryLayoutMath.formatCoins(snapshot.dailyGrossMinor(), scale) + " コイン";
        g.text(font, trim(grossStr, w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 12;

        String rateStr =
                snapshot.taxEnabled()
                        ? "適用税率 " + TreasuryLayoutMath.formatPercentBps(snapshot.activeRateBps())
                        : "税制無効 (0%)";
        int rateCol =
                !snapshot.taxEnabled() || snapshot.activeRateBps() == 0
                        ? McUiPalette.INK_GREEN
                        : (snapshot.activeRateBps() <= 500 ? McUiPalette.INK_AMBER : McUiPalette.INK_RED);
        g.text(font, trim(rateStr, w), x, y, rateCol, false);
        y += 11;

        String taxPaid = "納税額: " + TreasuryLayoutMath.formatCoins(snapshot.dailyTaxMinor(), scale);
        g.text(font, trim(taxPaid, w), x, y, McUiPalette.INK_SECONDARY, false);
        y += 11;

        // Bracket progress bar
        float prog = TreasuryLayoutMath.personalBracketProgress(snapshot);
        int barCol =
                snapshot.activeRateBps() == 0
                        ? McUiPalette.BAR_GOOD
                        : (snapshot.activeRateBps() <= 500 ? McUiPalette.BAR_MID : McUiPalette.BAR_LOW);
        McGuiChrome.drawProgressBar(g, x, y, w, 7, prog, barCol);
        y += 10;

        String nextLine =
                snapshot.nextBracketRemainingMinor() < 0L
                        ? "最高段階に到達中"
                        : "次("
                                + TreasuryLayoutMath.formatPercentBps(snapshot.nextBracketRateBps())
                                + ")まで "
                                + TreasuryLayoutMath.formatCoins(snapshot.nextBracketRemainingMinor(), scale);
        g.text(font, trim(nextLine, w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 11;

        if (y + 8 <= pc.bottom()) {
            String resetStr =
                    "リセット: " + TreasuryLayoutMath.formatResetCountdown(snapshot.resetRemainingSeconds());
            g.text(font, trim(resetStr, w), x, y, McUiPalette.INK_SECONDARY, false);
        }

        // Progressive bracket table
        Rect bt = layout.bracketTableWell();
        McGuiChrome.drawInsetWell(g, bt.x(), bt.y(), bt.width(), bt.height(), McUiPalette.COUNTER_BG);
        g.text(font, trim("累進税率 (02:00 JST)", bt.width() - 10), bt.x() + 5, bt.y() + 4, McUiPalette.DARK_GOLD, true);

        List<TaxBracket> brackets = snapshot.brackets();
        long prev = 0L;
        int rowY = bt.y() + 17;
        for (int i = 0; i < brackets.size() && rowY + 11 <= bt.bottom() - 2; i++) {
            TaxBracket b = brackets.get(i);
            boolean active = snapshot.taxEnabled() && i == snapshot.activeBracketIdx();
            if (active) {
                g.fill(bt.x() + 2, rowY - 1, bt.right() - 2, rowY + 11, 0x28E0A838);
            }
            String range;
            if (prev == 0L) {
                range =
                        b.isTopUnlimited()
                                ? "全収入"
                                : "0〜" + TreasuryLayoutMath.formatCoins(b.upToMinorInclusive(), scale);
            } else if (b.isTopUnlimited()) {
                range = TreasuryLayoutMath.formatCoins(prev, scale) + "超";
            } else {
                range =
                        TreasuryLayoutMath.formatCoins(prev, scale)
                                + "〜"
                                + TreasuryLayoutMath.formatCoins(b.upToMinorInclusive(), scale);
            }
            String pct = TreasuryLayoutMath.formatPercentBps(b.rateBps());
            int pctW = font.width(pct);
            int labelMaxW = Math.max(24, bt.width() - 16 - pctW);
            String prefix = active ? "▶ " : "  ";
            g.text(
                    font,
                    trim(prefix + range, labelMaxW),
                    bt.x() + 4,
                    rowY + 1,
                    active ? McUiPalette.DARK_YELLOW : McUiPalette.DARK_TEXT_PRIMARY,
                    true);
            int pctCol =
                    b.rateBps() == 0
                            ? McUiPalette.DARK_GREEN
                            : (b.rateBps() <= 500 ? McUiPalette.DARK_GOLD : McUiPalette.DARK_CORAL_RED);
            g.text(font, pct, bt.right() - 5 - pctW, rowY + 1, pctCol, true);
            prev = b.upToMinorInclusive();
            rowY += 14;
        }

        // Left footer: treasury/burn split
        Rect lf = layout.leftFooter();
        McGuiChrome.drawDarkCounter(g, lf.x(), lf.y(), lf.width(), lf.height());
        int tPct = snapshot.treasuryShareBps() / 100;
        int bPct = 100 - tPct;
        g.text(
                font,
                trim("税配分: 国庫" + tPct + "% / 焼却" + bPct + "%", lf.width() - 6),
                lf.x() + 4,
                lf.y() + 4,
                McUiPalette.DARK_TEXT_MUTED,
                true);
    }

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect rh = layout.rightHeader();
        McGuiChrome.drawWoodHeaderBar(g, rh.x(), rh.y(), rh.width(), rh.height(), McUiPalette.CREATIVE_TAB_GOLD);
        String title =
                switch (snapshot.activeTab()) {
                    case TreasurySnapshot.TAB_HISTORY -> "国庫還元履歴（最新20件）";
                    case TreasurySnapshot.TAB_ADMIN -> "国庫管理パネル (OP・ゼロインフレ)";
                    default -> "サーバー国庫（ゼロインフレ還元）";
                };
        g.text(font, trim(title, rh.width() - 12), rh.x() + 9, rh.y() + 5, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderOverviewTab(GuiGraphicsExtractor g) {
        int scale = snapshot.currencyScale();

        // 1. Treasury balance & goal gauge hero card
        Rect hero = layout.treasuryHeroCard();
        McGuiChrome.drawParchmentSpeechBox(
                g, hero.x(), hero.y(), hero.width(), hero.height(), hero.x() + 20, false, false);
        McGuiChrome.drawVanillaItemSlot(g, hero.x() + 6, hero.y() + 6, false, false);
        g.item(EMERALD_ICON, hero.x() + 7, hero.y() + 7);

        int hx = hero.x() + 28;
        int hw = hero.right() - 6 - hx;
        g.text(font, trim("サーバー国庫残高（税収プール）", hw), hx, hero.y() + 5, PARCHMENT_MUTED_INK, false);
        String balStr =
                snapshot.hasTreasuryBalance()
                        ? TreasuryLayoutMath.formatCoins(snapshot.treasuryBalanceMinor(), scale) + " ふぐコイン"
                        : "取得中（FuguCore 接続待機）";
        g.text(font, trim(balStr, hw), hx, hero.y() + 16, PARCHMENT_AMBER_INK, false);

        int barY = hero.y() + 30;
        McGuiChrome.drawProgressBar(
                g, hero.x() + 6, barY, hero.width() - 12, 9, snapshot.treasuryGoalRatio(), McUiPalette.BAR_GOOD);

        String goalLine =
                "目標 "
                        + TreasuryLayoutMath.formatCoins(snapshot.treasuryGoalMinor(), scale)
                        + " コイン ("
                        + snapshot.treasuryGoalPercent()
                        + "%)";
        g.text(font, trim(goalLine, hero.width() - 12), hero.x() + 6, barY + 12, McUiPalette.INK_PRIMARY, false);

        String autoLine =
                snapshot.autoEnabled()
                        ? "自動還元: ON（"
                                + TreasuryLayoutMath.formatCoins(snapshot.autoThresholdMinor(), scale)
                                + "到達で"
                                + ("dividend".equals(snapshot.autoMode()) ? "配当" : "ブースト")
                                + "）"
                        : "自動還元: 手動管理（新規コイン発行なし）";
        if (barY + 23 + 8 <= hero.bottom()) {
            g.text(font, trim(autoLine, hero.width() - 12), hero.x() + 6, barY + 23, McUiPalette.INK_SECONDARY, false);
        }

        // 2. Active Cashback Boost Banner
        Rect boost = layout.boostBannerCard();
        McGuiChrome.drawStoneCard(
                g,
                boost.x(),
                boost.y(),
                boost.width(),
                boost.height(),
                snapshot.boostActive(),
                false,
                snapshot.boostActive() ? McUiPalette.BAR_GOOD : McUiPalette.CARD_OUTLINE);
        McGuiChrome.drawVanillaItemSlot(g, boost.x() + 7, boost.y() + 7, false, false);
        g.item(GOLD_ICON, boost.x() + 8, boost.y() + 8);
        int bx = boost.x() + 29;
        int bw = boost.right() - 6 - bx;
        if (snapshot.boostActive()) {
            String title =
                    "★ 国庫ブースト発動中: Jobs +"
                            + TreasuryLayoutMath.formatPercentBps(snapshot.boostBonusBps());
            g.text(font, trim(title, bw), bx, boost.y() + 6, PARCHMENT_GREEN_INK, false);
            String sub =
                    "残り予算 "
                            + TreasuryLayoutMath.formatCoins(snapshot.boostRemainingMinor(), scale)
                            + " / "
                            + TreasuryLayoutMath.formatCoins(snapshot.boostBudgetMinor(), scale)
                            + "（残"
                            + snapshot.boostRemainingMinutes()
                            + "分）";
            g.text(font, trim(sub, bw), bx, boost.y() + 18, McUiPalette.INK_PRIMARY, false);
            float remRatio =
                    snapshot.boostBudgetMinor() <= 0L
                            ? 0.0f
                            : (float) snapshot.boostRemainingMinor() / (float) snapshot.boostBudgetMinor();
            int bBarY = Math.min(boost.bottom() - 13, boost.y() + 34);
            McGuiChrome.drawProgressBar(g, boost.x() + 7, bBarY, boost.width() - 14, 7, remRatio, McUiPalette.BAR_GOOD);
        } else {
            g.text(font, trim("国庫キャッシュバック・ブースト: 待機中", bw), bx, boost.y() + 7, McUiPalette.INK_PRIMARY, false);
            g.text(
                    font,
                    trim("国庫が貯まると配当やJobs報酬ブーストで還元！", bw),
                    bx,
                    boost.y() + 20,
                    McUiPalette.INK_SECONDARY,
                    false);
            g.text(
                    font,
                    trim("すべて国庫残高からの送金（ゼロインフレ設計）", bw),
                    bx,
                    boost.y() + 32,
                    McUiPalette.INK_BLUE,
                    false);
        }

        // 3. Server Tax Rate Summary Grid
        Rect taxWell = layout.taxSummaryWell();
        McGuiChrome.drawInsetWell(
                g, taxWell.x(), taxWell.y(), taxWell.width(), taxWell.height(), McUiPalette.COUNTER_BG);
        int halfW = Math.max(30, taxWell.width() / 2 - 8);
        g.text(font, trim("サーバー主要税率一覧", taxWell.width() - 12), taxWell.x() + 6, taxWell.y() + 4, McUiPalette.DARK_GOLD, true);
        int col2 = taxWell.x() + taxWell.width() / 2 + 2;
        int r1y = taxWell.y() + 17;
        int r2y = taxWell.y() + 30;
        g.text(font, trim("/pay 送金: 0%", halfW), taxWell.x() + 6, r1y, McUiPalette.DARK_GREEN, true);
        g.text(font, trim("/trade 交換: 0%", halfW), col2, r1y, McUiPalette.DARK_GREEN, true);
        if (r2y + 8 <= taxWell.bottom()) {
            g.text(font, trim("看板店・フリマ: 2%", halfW), taxWell.x() + 6, r2y, McUiPalette.DARK_TEXT_PRIMARY, true);
            g.text(font, trim("株・FX 売買: 0.5%", halfW), col2, r2y, McUiPalette.DARK_AQUA, true);
        }
    }

    private void renderHistoryTab(GuiGraphicsExtractor g) {
        Rect well = layout.historyWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.COUNTER_BG);
        List<RedemptionRow> rows = snapshot.history();
        if (rows.isEmpty()) {
            int maxW = Math.max(40, well.width() - 20);
            g.text(font, trim("国庫の還元履歴はまだありません", maxW), well.x() + 10, well.y() + 14, McUiPalette.DARK_TEXT_PRIMARY, true);
            g.text(
                    font,
                    trim("配当・ブースト・イベント支給・焼却が行われると", maxW),
                    well.x() + 10,
                    well.y() + 28,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            g.text(
                    font,
                    trim("この履歴一覧に自動で記録されます", maxW),
                    well.x() + 10,
                    well.y() + 40,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
            return;
        }
        int rowH = 22;
        int topPad = 5;
        int visible = Math.max(1, (well.height() - topPad - 4) / rowH);
        int maxScroll = Math.max(0, rows.size() - visible);
        historyScroll = Math.max(0, Math.min(historyScroll, maxScroll));
        int scale = snapshot.currencyScale();
        int barReserve = maxScroll > 0 ? 6 : 0;

        for (int i = 0; i < visible && (i + historyScroll) < rows.size(); i++) {
            RedemptionRow r = rows.get(i + historyScroll);
            int ry = well.y() + topPad + i * rowH;
            if (i % 2 == 1) {
                g.fill(well.x() + 2, ry, well.right() - 2 - barReserve, ry + rowH - 1, 0x16FFFFFF);
            }
            String when = r.atMs() > 0L ? HIST_TIME_FMT.format(Instant.ofEpochMilli(r.atMs())) : "--/-- --:--";
            String tag =
                    switch (r.mode()) {
                        case "DIVIDEND" -> "[配当]";
                        case "BOOST" -> "[ブースト]";
                        case "EVENT" -> "[支給]";
                        case "BURN" -> "[焼却]";
                        default -> "[" + r.mode() + "]";
                    };
            int tagCol =
                    switch (r.mode()) {
                        case "DIVIDEND" -> McUiPalette.DARK_GOLD;
                        case "BOOST" -> McUiPalette.DARK_GREEN;
                        case "EVENT" -> McUiPalette.DARK_AQUA;
                        case "BURN" -> McUiPalette.DARK_CORAL_RED;
                        default -> McUiPalette.DARK_TEXT_PRIMARY;
                    };
            String amt = TreasuryLayoutMath.formatCoins(r.amountMinor(), scale) + " コイン";
            String topLine = when + " " + tag + " " + amt;
            g.text(font, trim(topLine, well.width() - 10 - barReserve), well.x() + 5, ry + 2, tagCol, true);
            String sub = (r.detail().isBlank() ? "" : r.detail()) + (r.actor().isBlank() ? "" : " (実行:" + r.actor() + ")");
            g.text(font, trim(sub, well.width() - 10 - barReserve), well.x() + 5, ry + 12, McUiPalette.DARK_TEXT_MUTED, true);
        }
        if (maxScroll > 0) {
            int trackX = well.right() - 5;
            int trackTop = well.y() + 4;
            int trackH = Math.max(16, well.height() - 8);
            g.fill(trackX, trackTop, trackX + 3, trackTop + trackH, 0xFF2B2B30);
            int thumbH = Math.max(12, trackH * visible / rows.size());
            int thumbY = trackTop + (trackH - thumbH) * historyScroll / maxScroll;
            g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, McUiPalette.CREATIVE_TAB_GOLD);
        }
    }

    private void renderAdminTab(GuiGraphicsExtractor g) {
        int scale = snapshot.currencyScale();
        int cardInL = 8;
        int cardInR = 6;
        Rect ac = layout.adminActionCard();
        McGuiChrome.drawParchmentSpeechBox(g, ac.x(), ac.y(), ac.width(), ac.height(), ac.x() + 18, false, false);
        String balHeader =
                "国庫残高: "
                        + (snapshot.hasTreasuryBalance()
                                ? TreasuryLayoutMath.formatCoins(snapshot.treasuryBalanceMinor(), scale) + " コイン"
                                : "待機中")
                        + "  ※新規発行なし";
        g.text(font, trim(balHeader, ac.width() - 12), ac.x() + 6, ac.y() + 6, PARCHMENT_AMBER_INK, false);

        // Input Row 1 panel + labels
        Rect r1 = layout.adminInputRow1();
        McGuiChrome.drawStoneCard(g, r1.x(), r1.y(), r1.width(), r1.height(), false, false, McUiPalette.CREATIVE_TAB_GOLD);
        String amtLabel =
                switch (opMode) {
                    case OP_BOOST -> "予算(コイン)";
                    case OP_DIVIDEND -> "配当総額";
                    case OP_GRANT -> "支給額";
                    case OP_BURN -> "焼却額";
                    default -> "金額";
                };
        int amtLabelW = primaryAmountBox != null ? primaryAmountBox.getWidth() : 78;
        int rightColX = boostPctBox != null ? boostPctBox.getX() : (r1.x() + cardInL + 84);
        int rightColW = Math.max(40, r1.right() - cardInR - rightColX);
        g.text(font, trim(amtLabel, amtLabelW), r1.x() + cardInL, r1.y() + 5, McUiPalette.INK_PRIMARY, false);
        if (OP_BOOST.equals(opMode)) {
            int pctW = boostPctBox != null ? boostPctBox.getWidth() : 46;
            int minColX = boostMinBox != null ? boostMinBox.getX() : (rightColX + pctW + 6);
            int minW = Math.max(36, r1.right() - cardInR - minColX);
            g.text(font, trim("倍率%", pctW), rightColX, r1.y() + 5, McUiPalette.INK_PRIMARY, false);
            g.text(font, trim("時間(分)", minW), minColX, r1.y() + 5, McUiPalette.INK_PRIMARY, false);
        } else if (OP_GRANT.equals(opMode)) {
            g.text(
                    font,
                    trim("対象プレイヤー (クリックで切替)", rightColW),
                    rightColX,
                    r1.y() + 5,
                    McUiPalette.INK_PRIMARY,
                    false);
        } else if (OP_DIVIDEND.equals(opMode)) {
            g.text(
                    font,
                    trim("オンライン " + snapshot.onlinePlayers().size() + "名へ均等送金", rightColW),
                    rightColX,
                    r1.bottom() - 16,
                    PARCHMENT_GREEN_INK,
                    false);
        } else if (OP_BURN.equals(opMode)) {
            g.text(
                    font,
                    trim("デフレ調整（system:sinkへ焼却）", rightColW),
                    rightColX,
                    r1.bottom() - 16,
                    McUiPalette.INK_RED,
                    false);
        }

        // Input Row 2 panel + labels
        Rect r2 = layout.adminInputRow2();
        McGuiChrome.drawStoneCard(g, r2.x(), r2.y(), r2.width(), r2.height(), false, false, McUiPalette.DEFAULT_TRADER_ACCENT);
        int r2LabelW = r2.width() - cardInL - cardInR;
        if (OP_GRANT.equals(opMode) || OP_BURN.equals(opMode)) {
            g.text(font, trim("理由・メモ", r2LabelW), r2.x() + cardInL, r2.y() + 5, McUiPalette.INK_PRIMARY, false);
        } else if (OP_BOOST.equals(opMode)) {
            String boostSt =
                    snapshot.boostActive()
                            ? "現在発動中: +" + TreasuryLayoutMath.formatPercentBps(snapshot.boostBonusBps()) + " (残" + snapshot.boostRemainingMinutes() + "分)"
                            : "ブースト停止中";
            g.text(font, trim(boostSt, r2LabelW), r2.x() + cardInL, r2.y() + 5, PARCHMENT_MUTED_INK, false);
        } else {
            g.text(font, trim("※誤爆防止のため2クリック確認", r2LabelW), r2.x() + cardInL, r2.y() + 5, PARCHMENT_MUTED_INK, false);
        }

        // Auto-trigger card with clear section header, threshold label, and helper note
        Rect ab = layout.adminAutoBar();
        McGuiChrome.drawStoneCard(g, ab.x(), ab.y(), ab.width(), ab.height(), false, false, McUiPalette.INK_BLUE);
        if (ab.height() >= 48) {
            g.text(font, trim("自動還元設定", 120), ab.x() + cardInL, ab.y() + 6, McUiPalette.INK_PRIMARY, false);
            if (autoThresholdBox != null) {
                int thrLabelW = Math.max(40, ab.right() - cardInR - autoThresholdBox.getX());
                g.text(
                        font,
                        trim("発動閾値(コイン)", thrLabelW),
                        autoThresholdBox.getX(),
                        ab.y() + 6,
                        McUiPalette.INK_PRIMARY,
                        false);
            }
            if (ab.height() >= 56) {
                g.text(
                        font,
                        trim("※既定OFF / 閾値到達で自動還元（新規発行なし）", ab.width() - cardInL - cardInR),
                        ab.x() + cardInL,
                        ab.y() + 44,
                        PARCHMENT_MUTED_INK,
                        false);
            }
        }
    }

    private void renderRightFooterNotice(GuiGraphicsExtractor g) {
        String msg = !localNotice.isBlank() ? localNotice : snapshot.notice();
        boolean err = !localNotice.isBlank() ? localNoticeError : snapshot.noticeError();
        if (msg.isBlank()) {
            return;
        }
        int x = layout.refreshBtn().right() + 4;
        int w = Math.max(24, layout.classicBtn().x() - 4 - x);
        int y = layout.rightFooter().y();
        McGuiChrome.drawDarkCounter(g, x, y, w, layout.rightFooter().height());
        g.text(
                font,
                trim(msg, w - 6),
                x + 3,
                y + 4,
                err ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_GREEN,
                true);
    }

    private void cycleGrantTarget() {
        List<String> players = snapshot.onlinePlayers();
        if (!players.isEmpty()) {
            grantTargetIdx = (grantTargetIdx + 1) % players.size();
            syncWidgets();
        }
    }

    private void executeOpAction() {
        if (!snapshot.isAdmin()) {
            return;
        }
        int scale = snapshot.currencyScale();
        long amountMinor =
                SignShopLayoutMath.parseMajorToMinor(primaryAmountBox.getValue(), scale, MAX_AMOUNT_MINOR);
        if (amountMinor <= 0L) {
            localNotice = "正の数値を入力してください";
            localNoticeError = true;
            return;
        }
        if (OP_DIVIDEND.equals(opMode) || OP_BURN.equals(opMode)) {
            long now = System.currentTimeMillis();
            if (!isOpArmedNow(opMode)) {
                armedOpAction = opMode;
                armedOpAtMs = now;
                localNotice = "5秒以内にもう一度押すと実行されます";
                localNoticeError = true;
                syncWidgets();
                return;
            }
            if ((now - armedOpAtMs) < CONFIRM_ARM_MIN_MS) {
                return;
            }
            armedOpAction = "";
            localNotice = "";
            if (OP_DIVIDEND.equals(opMode)) {
                TreasuryNetworking.adminDividend(amountMinor);
            } else {
                TreasuryNetworking.adminBurn(amountMinor, noteBox.getValue());
            }
            syncWidgets();
            return;
        }
        if (OP_BOOST.equals(opMode)) {
            int pct;
            int mins;
            try {
                pct = Integer.parseInt(boostPctBox.getValue().trim().replace("%", ""));
                mins = Integer.parseInt(boostMinBox.getValue().trim());
            } catch (NumberFormatException ex) {
                localNotice = "倍率%と時間(分)は整数で入力";
                localNoticeError = true;
                return;
            }
            if (pct < 1 || mins < 1) {
                localNotice = "倍率%と時間(分)は1以上";
                localNoticeError = true;
                return;
            }
            localNotice = "";
            TreasuryNetworking.adminBoostStart(amountMinor, pct * 100, mins);
            return;
        }
        if (OP_GRANT.equals(opMode)) {
            List<String> players = snapshot.onlinePlayers();
            if (players.isEmpty()) {
                localNotice = "対象プレイヤーがいません";
                localNoticeError = true;
                return;
            }
            String target = players.get(Math.floorMod(grantTargetIdx, players.size()));
            localNotice = "";
            TreasuryNetworking.adminGrant(target, amountMinor, noteBox.getValue());
        }
    }

    private void submitAutoSettings() {
        if (!snapshot.isAdmin()) {
            return;
        }
        long thrMinor =
                SignShopLayoutMath.parseMajorToMinor(
                        autoThresholdBox.getValue(), snapshot.currencyScale(), MAX_AMOUNT_MINOR);
        if (thrMinor <= 0L) {
            localNotice = "自動還元の閾値が不正です";
            localNoticeError = true;
            return;
        }
        localNotice = "";
        TreasuryNetworking.adminAutoSet(autoDraftEnabled, autoDraftMode, thrMinor);
    }

    private boolean isOpArmedNow(String mode) {
        return mode != null
                && mode.equals(armedOpAction)
                && (System.currentTimeMillis() - armedOpAtMs) <= CONFIRM_ARM_MAX_MS;
    }

    private void switchTab(String tab) {
        armedOpAction = "";
        localNotice = "";
        TreasuryNetworking.openTab(tab);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0) {
            return false;
        }
        if (layout != null
                && TreasurySnapshot.TAB_HISTORY.equals(snapshot.activeTab())
                && layout.historyWell().contains(mouseX, mouseY)) {
            int delta = scrollY > 0 ? -1 : 1;
            historyScroll = Math.max(0, historyScroll + delta);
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
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        unfocusBoxesIfOutside(event.x(), event.y());
        return super.mouseClicked(event, doubled);
    }

    @Override
    public void onClose() {
        blurAllBoxes();
        notifyCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        blurAllBoxes();
        notifyCloseOnce();
        super.removed();
    }

    private void notifyCloseOnce() {
        if (!closeNotified && !serverClosed) {
            closeNotified = true;
            TreasuryNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void setBoxVisible(EditBox box, boolean vis) {
        if (box == null) {
            return;
        }
        box.visible = vis;
        box.active = vis;
        if (!vis) {
            blurBox(box);
        }
    }

    private void unfocusBoxesIfOutside(double mx, double my) {
        EditBox[] boxes = {primaryAmountBox, boostPctBox, boostMinBox, noteBox, autoThresholdBox};
        for (EditBox b : boxes) {
            if (b != null && b.isFocused() && !b.isMouseOver(mx, my)) {
                blurBox(b);
            }
        }
    }

    private void blurAllBoxes() {
        blurBox(primaryAmountBox);
        blurBox(boostPctBox);
        blurBox(boostMinBox);
        blurBox(noteBox);
        blurBox(autoThresholdBox);
    }

    private void blurBox(EditBox box) {
        if (box == null) {
            return;
        }
        if (box.isFocused()) {
            box.setFocused(false);
        }
        if (getFocused() == box) {
            setFocused(null);
        }
    }

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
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

    // Test hooks for clientBot verification
    public void switchTabForTest(String tab) {
        switchTab(tab);
    }

    public void setOpModeForTest(String mode) {
        setOpMode(mode);
    }

    /** High-contrast OP mode selector button: selected renders in dark spruce wood + oak gold top trim. */
    private static final class OpModeButton extends Button {
        private final BooleanSupplier selectedSupplier;

        OpModeButton(
                int x,
                int y,
                int width,
                int height,
                Component message,
                OnPress onPress,
                BooleanSupplier selectedSupplier) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.selectedSupplier = selectedSupplier != null ? selectedSupplier : () -> false;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            boolean selected = selectedSupplier.getAsBoolean();
            if (selected) {
                g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFF3E3024);
                g.outline(x, y, w, h, McUiPalette.WOOD_BORDER_DARK);
                g.fill(x + 1, y + 1, x + w - 1, y + 3, McUiPalette.CREATIVE_TAB_GOLD);
                g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, 0xFF221810);
                Font f = Minecraft.getInstance().font;
                String label = getMessage().getString();
                int tx = x + Math.max(2, (w - f.width(label)) / 2);
                int ty = y + Math.max(2, (h - 7) / 2);
                g.text(f, label, tx, ty, McUiPalette.WOOD_HEADER_TEXT, true);
                return;
            }
            this.extractDefaultSprite(g);
            Font f = Minecraft.getInstance().font;
            String label = getMessage().getString();
            int tx = x + Math.max(2, (w - f.width(label)) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(f, label, tx, ty, 0xFFFFFFFF, true);
        }
    }
}

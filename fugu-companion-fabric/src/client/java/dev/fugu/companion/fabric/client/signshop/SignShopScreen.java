package dev.fugu.companion.fabric.client.signshop;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.signshop.SignShopClientState;
import dev.fugu.companion.client.signshop.SignShopLayoutMath;
import dev.fugu.companion.client.signshop.SignShopLayoutMath.Layout;
import dev.fugu.companion.client.signshop.SignShopLayoutMath.Rect;
import dev.fugu.companion.client.signshop.SignShopSnapshot;
import dev.fugu.companion.client.signshop.SignShopSnapshot.DraftState;
import dev.fugu.companion.client.signshop.SignShopSnapshot.OwnerSalesSummary;
import dev.fugu.companion.client.signshop.SignShopSnapshot.SaleRow;
import dev.fugu.companion.client.signshop.SignShopSnapshot.ShopEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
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
 * Plan C Minecraft-native stone & wood Companion screen ({@code 442x256}) for {@code FuguSignShop}:
 * Browse 5x4 dense shelf with real-time search/filter/sort & remote trade, My Shops Management
 * with direct price input & sales history, and One-Touch Quick Create mode.
 */
public final class SignShopScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter SALE_TIME_FMT =
            DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(JST);
    private static final long MAX_PRICE_MINOR = 100_000_000_000L;
    private static final long SEARCH_DEBOUNCE_MS = 220L;
    private static final long DELETE_ARM_MIN_MS = 300L;
    private static final long DELETE_ARM_MAX_MS = 5_000L;
    private static final long[] DELTA_MAJORS = {-1000L, -100L, -10L, 10L, 100L, 1000L};
    private static final String[] DELTA_LABELS = {"-1k", "-100", "-10", "+10", "+100", "+1k"};
    private static final long[] PRESET_MAJORS = {10L, 50L, 100L, 500L, 1000L, 5000L};
    private static final String[] PRESET_LABELS = {"10", "50", "100", "500", "1k", "5k"};
    // High-contrast parchment inks (>= 7:1 on #ECE4D0 for crisp 1px Japanese strokes)
    private static final int PARCHMENT_GREEN_INK = 0xFF0F4A23;
    private static final int PARCHMENT_AMBER_INK = 0xFF662E00;
    private static final int PARCHMENT_MUTED_INK = 0xFF3A332B;
    private static final int BUY_ACCENT_BLUE = 0xFF285F9E;
    private static final int BUY_TAG_SKY = 0xFF7DD3FC;
    private static final int HINT_LIGHT_GRAY = 0xFFA8A8A8;

    private final Screen parent;
    private SignShopSnapshot snapshot;
    private Layout layout;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;
    private boolean suppressPriceResponder;

    // Local selection & editor state
    private String localSelectedShopId = "";
    private String draftShopMode = SignShopSnapshot.MODE_SELL;
    private String draftPricingMode = SignShopSnapshot.PRICING_MANUAL;
    private String draftLoadedKey = "";
    private int myShopsScroll;
    private int salesScroll;
    private String localNotice = "";
    private boolean localNoticeError;
    private String deleteArmedShopId = "";
    private long deleteArmedAtMs;
    private String armedTradeId = "";
    private long armedTradeAtMs;
    private String pendingSearchQuery;
    private long pendingSearchAtMs;
    private Integer testHoveredSlotIdx;

    // Top-attached Creative Tabs
    private McCreativeTabButton tabBrowseBtn;
    private McCreativeTabButton tabManageBtn;
    private McCreativeTabButton tabCreateBtn;

    // Browse widgets
    private EditBox searchBox;
    private McLightDisabledButton filterBtn;
    private McLightDisabledButton sortBtn;
    private McLightDisabledButton prevPageBtn;
    private McLightDisabledButton nextPageBtn;
    private McLightDisabledButton classicBtn;

    // Left action buttons (Browse)
    private McLightDisabledButton tradeOneBtn;
    private McLightDisabledButton tradeBulkBtn;
    private McLightDisabledButton locateBtn;

    // Editor widgets (Manage & Create)
    private EditBox priceInputBox;
    private McLightDisabledButton modeToggleBtn;
    private McLightDisabledButton oracleToggleBtn;
    private McLightDisabledButton swapHandBtn;
    private final McLightDisabledButton[] deltaBtns = new McLightDisabledButton[6];
    private final McLightDisabledButton[] presetBtns = new McLightDisabledButton[6];
    private TintedActionButton saveOrCreateBtn;
    private TintedActionButton deleteOrCancelBtn;

    public SignShopScreen(Screen parent) {
        super(Component.literal("看板店"));
        this.parent = parent;
        this.snapshot = SignShopClientState.get().snapshot();
        syncDraftFromSnapshot(this.snapshot, true);
    }

    public void markServerClosed() {
        this.serverClosed = true;
    }

    public SignShopSnapshot currentSnapshot() {
        return snapshot;
    }

    public void onSnapshotUpdated(SignShopSnapshot updated) {
        if (updated == null) {
            return;
        }
        String prevTab = snapshot == null ? "" : snapshot.activeTab();
        boolean prevHasCreate = hasCreateTab(snapshot);
        this.snapshot = updated;
        if (!updated.notice().isBlank()) {
            this.localNotice = "";
            this.localNoticeError = false;
        }
        if (!updated.selectedShopId().isBlank()) {
            this.localSelectedShopId = updated.selectedShopId();
        }
        if (!updated.armedTradeShopId().isBlank()) {
            if (!updated.armedTradeShopId().equals(this.armedTradeId)) {
                this.armedTradeId = updated.armedTradeShopId();
                this.armedTradeAtMs = System.currentTimeMillis();
            }
        } else {
            this.armedTradeId = "";
            this.armedTradeAtMs = 0L;
        }
        boolean tabChanged = !updated.activeTab().equals(prevTab);
        boolean createChanged = hasCreateTab(updated) != prevHasCreate;
        syncDraftFromSnapshot(updated, tabChanged);
        if (tabChanged || createChanged) {
            this.pendingSearchQuery = null;
            if (!this.deleteArmedShopId.isEmpty()) {
                this.deleteArmedShopId = "";
                this.localNotice = "";
                this.localNoticeError = false;
            }
            this.myShopsScroll = 0;
            this.salesScroll = 0;
            if (layout != null) {
                rebuildWidgets();
                return;
            }
        }
        syncWidgets();
    }

    private void syncDraftFromSnapshot(SignShopSnapshot snap, boolean forceReload) {
        if (snap == null || snap.draft() == null) {
            return;
        }
        DraftState d = snap.draft();
        String key =
                (d.isCreate() ? "CREATE:" + d.worldName() + ":" + d.chestX() + ":" + d.chestY() + ":" + d.chestZ() : "MANAGE:" + d.shopId())
                        + ":" + d.materialKey()
                        + ":" + d.shopMode()
                        + ":" + d.pricingMode()
                        + ":" + d.manualPriceMinor();
        if (forceReload || !key.equals(draftLoadedKey)) {
            if (!draftLoadedKey.isEmpty() && !key.equals(draftLoadedKey)) {
                this.deleteArmedShopId = "";
                this.localNotice = "";
                this.localNoticeError = false;
            }
            draftLoadedKey = key;
            draftShopMode = d.shopMode();
            draftPricingMode = d.pricingMode();
            if (priceInputBox != null) {
                long showMinor =
                        SignShopSnapshot.PRICING_ORACLE.equals(d.pricingMode()) && d.oracleMinor() > 0L
                                ? d.oracleMinor()
                                : d.manualPriceMinor();
                setPriceInputProgrammatically(
                        SignShopLayoutMath.formatPlainInput(showMinor, snap.currencyScale()));
            }
        }
    }

    private static boolean hasCreateTab(SignShopSnapshot snap) {
        return snap != null
                && snap.draft() != null
                && snap.draft().isCreate()
                && SignShopSnapshot.TAB_CREATE.equals(snap.activeTab());
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || !SignShopClientState.get().hasSnapshot()) {
            snapshot = SignShopClientState.get().snapshot();
        }
        layout = SignShopLayoutMath.compute(width, height);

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
                    HubBackButtons.create(this, backToMenuRect, "fugushop_browse", this::notifyCloseOnce));
        }
        boolean showCreate = hasCreateTab(snapshot);
        int tabCount = showCreate ? 3 : 2;

        // Top-attached Creative Tabs
        Rect t0 = layout.tabRect(0, tabCount);
        Rect t1 = layout.tabRect(1, tabCount);
        tabBrowseBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t0.x(),
                                t0.y(),
                                t0.width(),
                                t0.height(),
                                Component.literal("お店をさがす"),
                                b -> switchTab(SignShopSnapshot.TAB_BROWSE),
                                () -> SignShopSnapshot.TAB_BROWSE.equals(snapshot.activeTab())));
        tabManageBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t1.x(),
                                t1.y(),
                                t1.width(),
                                t1.height(),
                                Component.literal("マイ店舗管理"),
                                b -> switchTab(SignShopSnapshot.TAB_MANAGE),
                                () -> SignShopSnapshot.TAB_MANAGE.equals(snapshot.activeTab())));
        if (showCreate) {
            Rect t2 = layout.tabRect(2, tabCount);
            tabCreateBtn =
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    t2.x(),
                                    t2.y(),
                                    t2.width(),
                                    t2.height(),
                                    Component.literal("ワンタッチ出店"),
                                    b -> switchTab(SignShopSnapshot.TAB_CREATE),
                                    () -> SignShopSnapshot.TAB_CREATE.equals(snapshot.activeTab())));
        } else {
            tabCreateBtn = null;
        }

        // Browse toolbar
        Rect sb = layout.searchBox();
        String curQuery =
                (searchBox != null && pendingSearchQuery != null)
                        ? searchBox.getValue()
                        : snapshot.query();
        searchBox = new EditBox(font, sb.x(), sb.y(), sb.width(), sb.height(), Component.literal("検索"));
        searchBox.setMaxLength(48);
        searchBox.setHint(
                Component.literal("商品名・店主名で検索").withStyle(s -> s.withColor(HINT_LIGHT_GRAY)));
        searchBox.setValue(curQuery);
        searchBox.setResponder(
                val -> {
                    pendingSearchQuery = val;
                    pendingSearchAtMs = System.currentTimeMillis();
                });
        addRenderableWidget(searchBox);

        Rect fb = layout.filterBtn();
        filterBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                fb.x(),
                                fb.y(),
                                fb.width(),
                                fb.height(),
                                Component.literal(SignShopLayoutMath.filterLabel(snapshot.filterMode())),
                                b -> {
                                    pendingSearchQuery = null;
                                    SignShopNetworking.queryUpdate(
                                            SignShopLayoutMath.nextFilter(snapshot.filterMode()),
                                            snapshot.sortMode(),
                                            searchBox.getValue(),
                                            0);
                                }));
        Rect sob = layout.sortBtn();
        sortBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                sob.x(),
                                sob.y(),
                                sob.width(),
                                sob.height(),
                                Component.literal(SignShopLayoutMath.sortLabel(snapshot.sortMode())),
                                b -> {
                                    pendingSearchQuery = null;
                                    SignShopNetworking.queryUpdate(
                                            snapshot.filterMode(),
                                            SignShopLayoutMath.nextSort(snapshot.sortMode()),
                                            searchBox.getValue(),
                                            0);
                                }));

        // Right footer: pagination + classic button
        Rect pb = layout.prevPageBtn();
        prevPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                pb.x(),
                                pb.y(),
                                pb.width(),
                                pb.height(),
                                Component.literal("<"),
                                b -> {
                                    if (snapshot.page() > 0) {
                                        pendingSearchQuery = null;
                                        SignShopNetworking.queryUpdate(
                                                snapshot.filterMode(),
                                                snapshot.sortMode(),
                                                searchBox.getValue(),
                                                snapshot.page() - 1);
                                    }
                                }));
        Rect nb = layout.nextPageBtn();
        nextPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                nb.x(),
                                nb.y(),
                                nb.width(),
                                nb.height(),
                                Component.literal(">"),
                                b -> {
                                    if (snapshot.page() + 1 < snapshot.totalPages()) {
                                        pendingSearchQuery = null;
                                        SignShopNetworking.queryUpdate(
                                                snapshot.filterMode(),
                                                snapshot.sortMode(),
                                                searchBox.getValue(),
                                                snapshot.page() + 1);
                                    }
                                }));
        Rect cb = layout.classicBtn();
        classicBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cb.x(),
                                cb.y(),
                                cb.width(),
                                cb.height(),
                                Component.literal("旧GUI"),
                                b -> SignShopNetworking.openClassic()));

        // Left Browse action buttons
        Rect lp = layout.leftPrimaryBtn();
        tradeOneBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lp.x(),
                                lp.y(),
                                lp.width(),
                                lp.height(),
                                Component.literal("×1購入"),
                                b -> triggerSelectedTrade(1)));
        Rect ls = layout.leftSecondaryBtn();
        tradeBulkBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ls.x(),
                                ls.y(),
                                ls.width(),
                                ls.height(),
                                Component.literal("×16"),
                                b -> triggerSelectedTrade(16)));
        Rect ll = layout.leftLocateBtn();
        locateBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ll.x(),
                                ll.y(),
                                ll.width(),
                                ll.height(),
                                Component.literal("座標を表示"),
                                b -> {
                                    ShopEntry sel = selectedBrowseEntry();
                                    if (sel != null) {
                                        SignShopNetworking.locateShop(sel.shopId());
                                    }
                                }));

        // Editor widgets (shared across MANAGE and CREATE)
        Rect ep = layout.editorPreviewBox();
        swapHandBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ep.right() - 74,
                                ep.y() + 14,
                                70,
                                16,
                                Component.literal("手持ちに変更"),
                                b -> {
                                    DraftState d = snapshot.draft();
                                    if (d != null && !d.isCreate() && !d.shopId().isEmpty()) {
                                        SignShopNetworking.manageSwapHand(d.shopId());
                                    }
                                }));

        Rect pr = layout.editorPriceBox();
        int labelW = 28;
        int avail = Math.max(120, pr.width() - labelW - 6);
        int modeW = Math.min(64, Math.max(46, avail * 26 / 100));
        int oracleW = Math.min(70, Math.max(50, avail * 29 / 100));
        int inputX = pr.x() + labelW;
        int inputW = Math.max(40, pr.width() - labelW - modeW - oracleW - 6);
        String prevPrice = priceInputBox != null ? priceInputBox.getValue() : null;
        String initPrice = prevPrice != null ? prevPrice : "100";
        if (prevPrice == null && snapshot.draft() != null) {
            DraftState d = snapshot.draft();
            long showMinor =
                    SignShopSnapshot.PRICING_ORACLE.equals(d.pricingMode()) && d.oracleMinor() > 0L
                            ? d.oracleMinor()
                            : d.manualPriceMinor();
            initPrice = SignShopLayoutMath.formatPlainInput(showMinor, snapshot.currencyScale());
        }
        priceInputBox =
                new EditBox(font, inputX, pr.y() + 3, inputW, 16, Component.literal("価格"));
        priceInputBox.setMaxLength(16);
        setPriceInputProgrammatically(initPrice);
        priceInputBox.setResponder(
                val -> {
                    if (!suppressPriceResponder
                            && priceInputBox.isFocused()
                            && !SignShopSnapshot.PRICING_MANUAL.equals(draftPricingMode)) {
                        draftPricingMode = SignShopSnapshot.PRICING_MANUAL;
                        syncWidgets();
                    }
                });
        addRenderableWidget(priceInputBox);

        oracleToggleBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                inputX + inputW + 3,
                                pr.y() + 3,
                                oracleW,
                                16,
                                Component.literal("★相場"),
                                b -> toggleDraftOracle()));
        modeToggleBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                pr.right() - modeW,
                                pr.y() + 3,
                                modeW,
                                16,
                                Component.literal("販売"),
                                b -> toggleDraftMode()));

        // Delta row (-1k .. +1k)
        Rect dr = layout.editorDeltaRow();
        int dGap = 2;
        int dW = (dr.width() - dGap * 5) / 6;
        for (int i = 0; i < 6; i++) {
            final long delta = DELTA_MAJORS[i];
            int bx = dr.x() + i * (dW + dGap);
            int bw = i == 5 ? (dr.right() - bx) : dW;
            deltaBtns[i] =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    bx,
                                    dr.y(),
                                    bw,
                                    dr.height(),
                                    Component.literal(DELTA_LABELS[i]),
                                    b -> applyPriceDelta(delta)));
        }

        // Preset row (10 .. 5k)
        Rect psr = layout.editorPresetRow();
        int pW = (psr.width() - dGap * 5) / 6;
        for (int i = 0; i < 6; i++) {
            final long preset = PRESET_MAJORS[i];
            int bx = psr.x() + i * (pW + dGap);
            int bw = i == 5 ? (psr.right() - bx) : pW;
            presetBtns[i] =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    bx,
                                    psr.y(),
                                    bw,
                                    psr.height(),
                                    Component.literal(PRESET_LABELS[i]),
                                    b -> applyPricePreset(preset)));
        }

        // Action row (Save/Create + Delete/Cancel)
        Rect ar = layout.editorActionRow();
        int saveW = (ar.width() - 4) * 62 / 100;
        saveOrCreateBtn =
                addRenderableWidget(
                        new TintedActionButton(
                                ar.x(),
                                ar.y(),
                                saveW,
                                ar.height(),
                                Component.literal("変更を保存"),
                                b -> submitDraft(),
                                TintedActionButton.Tone.PRIMARY));
        deleteOrCancelBtn =
                addRenderableWidget(
                        new TintedActionButton(
                                ar.x() + saveW + 4,
                                ar.y(),
                                ar.width() - saveW - 4,
                                ar.height(),
                                Component.literal("店舗を削除"),
                                b -> handleDeleteOrCancel(),
                                TintedActionButton.Tone.DANGER));

        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        boolean isBrowse = SignShopSnapshot.TAB_BROWSE.equals(snapshot.activeTab());
        boolean isManage = SignShopSnapshot.TAB_MANAGE.equals(snapshot.activeTab());
        boolean isCreate = SignShopSnapshot.TAB_CREATE.equals(snapshot.activeTab());
        boolean hasDraft = snapshot.draft() != null;
        boolean showEditor = (isManage && hasDraft) || (isCreate && hasDraft);

        searchBox.visible = isBrowse;
        searchBox.active = isBrowse;
        if (!isBrowse) {
            blurBox(searchBox);
        }
        filterBtn.visible = isBrowse;
        sortBtn.visible = isBrowse;
        prevPageBtn.visible = isBrowse;
        nextPageBtn.visible = isBrowse;
        filterBtn.setMessage(Component.literal(SignShopLayoutMath.filterLabel(snapshot.filterMode())));
        sortBtn.setMessage(Component.literal(SignShopLayoutMath.sortLabel(snapshot.sortMode())));
        prevPageBtn.active = isBrowse && snapshot.page() > 0;
        nextPageBtn.active = isBrowse && snapshot.page() + 1 < snapshot.totalPages();

        ShopEntry sel = selectedBrowseEntry();
        tradeOneBtn.visible = isBrowse;
        tradeBulkBtn.visible = isBrowse;
        locateBtn.visible = isBrowse;
        if (isBrowse) {
            if (sel == null) {
                tradeOneBtn.active = false;
                tradeBulkBtn.active = false;
                locateBtn.active = false;
                tradeOneBtn.setMessage(Component.literal("×1"));
                tradeBulkBtn.setMessage(Component.literal("×16"));
            } else if (sel.ownedByViewer()) {
                tradeOneBtn.active = true;
                tradeBulkBtn.active = false;
                locateBtn.active = true;
                tradeOneBtn.setMessage(Component.literal("店を管理"));
                tradeBulkBtn.setMessage(Component.literal("自店舗"));
            } else {
                boolean armed = isTradeArmedFor(sel.shopId());
                boolean canTrade = !snapshot.storeReadOnly() && sel.stock() > 0;
                tradeOneBtn.active = canTrade;
                tradeBulkBtn.active = canTrade && !sel.highRisk() && !armed;
                locateBtn.active = true;
                if (armed) {
                    tradeOneBtn.setMessage(Component.literal("⚠確定"));
                } else {
                    tradeOneBtn.setMessage(Component.literal(sel.isSell() ? "×1購入" : "×1売却"));
                }
                tradeBulkBtn.setMessage(Component.literal(sel.isSell() ? "×16購入" : "×16売却"));
            }
        }

        swapHandBtn.visible = isManage && hasDraft;
        swapHandBtn.active = isManage && hasDraft && !snapshot.storeReadOnly();
        priceInputBox.visible = showEditor;
        priceInputBox.active = showEditor;
        priceInputBox.setEditable(showEditor && !snapshot.storeReadOnly());
        if (!showEditor) {
            blurBox(priceInputBox);
        }
        oracleToggleBtn.visible = showEditor;
        oracleToggleBtn.active = showEditor && !snapshot.storeReadOnly();
        boolean isOracle = SignShopSnapshot.PRICING_ORACLE.equals(draftPricingMode);
        oracleToggleBtn.setMessage(Component.literal(isOracle ? "★相場:ON" : "★相場:OFF"));
        modeToggleBtn.visible = showEditor;
        modeToggleBtn.active = showEditor && !snapshot.storeReadOnly();
        modeToggleBtn.setMessage(
                Component.literal(SignShopSnapshot.MODE_SELL.equals(draftShopMode) ? "モード:販売" : "モード:買取"));

        for (McLightDisabledButton b : deltaBtns) {
            b.visible = showEditor;
            b.active = showEditor && !snapshot.storeReadOnly();
        }
        for (McLightDisabledButton b : presetBtns) {
            b.visible = showEditor;
            b.active = showEditor && !snapshot.storeReadOnly();
        }
        saveOrCreateBtn.visible = showEditor;
        saveOrCreateBtn.active = showEditor && !snapshot.storeReadOnly();
        saveOrCreateBtn.setMessage(
                Component.literal(isCreate ? "この内容で出店！" : "変更を保存"));

        deleteOrCancelBtn.visible = showEditor;
        deleteOrCancelBtn.active = showEditor && (isCreate || !snapshot.storeReadOnly());
        if (isCreate) {
            deleteOrCancelBtn.setTone(TintedActionButton.Tone.NEUTRAL);
            deleteOrCancelBtn.setMessage(Component.literal("キャンセル"));
        } else {
            boolean armedNow = isDeleteArmedNow();
            deleteOrCancelBtn.setTone(
                    armedNow ? TintedActionButton.Tone.DANGER_ARMED : TintedActionButton.Tone.DANGER);
            deleteOrCancelBtn.setMessage(Component.literal(armedNow ? "⚠再押で削除" : "店舗を削除"));
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (pendingSearchQuery != null
                && SignShopSnapshot.TAB_BROWSE.equals(snapshot.activeTab())
                && System.currentTimeMillis() - pendingSearchAtMs >= SEARCH_DEBOUNCE_MS) {
            String q = pendingSearchQuery;
            pendingSearchQuery = null;
            if (!q.equals(snapshot.query())) {
                SignShopNetworking.queryUpdate(snapshot.filterMode(), snapshot.sortMode(), q, 0);
            }
        }
        if (!deleteArmedShopId.isEmpty() && !isDeleteArmedNow()) {
            deleteArmedShopId = "";
            localNotice = "";
            localNoticeError = false;
            syncWidgets();
        }
        if (!armedTradeId.isEmpty() && !isTradeArmedFor(armedTradeId)) {
            armedTradeId = "";
            armedTradeAtMs = 0L;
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
        List<Component> tooltip = null;
        try {
            // Stone panels
            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            // Headers
            renderLeftHeader(g);
            renderRightHeader(g);

            if (SignShopSnapshot.TAB_BROWSE.equals(snapshot.activeTab())) {
                renderBrowseLeftInspect(g);
                tooltip = renderBrowseShelf(g, mouseX, mouseY);
                renderBrowseFooter(g);
            } else if (SignShopSnapshot.TAB_MANAGE.equals(snapshot.activeTab())) {
                renderManageLeftList(g, mouseX, mouseY);
                renderEditorAndSales(g, false);
            } else {
                renderCreateLeftGuide(g);
                renderEditorAndSales(g, true);
            }

            renderLeftFooterNotice(g);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("SignShopScreen render failed", t);
            }
        }

        super.extractRenderState(g, mouseX, mouseY, partialTick);

        if (tooltip != null && !tooltip.isEmpty()) {
            boolean validTestIdx =
                    testHoveredSlotIdx != null
                            && testHoveredSlotIdx >= 0
                            && testHoveredSlotIdx < layout.shelfSlots().size();
            int tx = validTestIdx ? layout.shelfSlots().get(testHoveredSlotIdx).right() : mouseX;
            int ty = validTestIdx ? layout.shelfSlots().get(testHoveredSlotIdx).y() + 8 : mouseY;
            g.setComponentTooltipForNextFrame(font, tooltip, tx, ty);
        }
    }

    private void renderLeftHeader(GuiGraphicsExtractor g) {
        Rect h = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), McUiPalette.DEFAULT_TRADER_ACCENT);
        String title =
                switch (snapshot.activeTab()) {
                    case SignShopSnapshot.TAB_MANAGE -> "マイ店舗 (" + snapshot.myShops().size() + ")";
                    case SignShopSnapshot.TAB_CREATE -> "出店ガイド";
                    default -> "店舗詳細";
                };
        g.text(font, trim(title, h.width() - 12), h.x() + 9, h.y() + 5, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect h = layout.rightHeader();
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), McUiPalette.CREATIVE_TAB_GOLD);
        Rect pill = layout.balancePill();
        McGuiChrome.drawBalancePillWithEmerald(
                g,
                font,
                pill.x(),
                pill.y(),
                pill.width(),
                pill.height(),
                SignShopLayoutMath.formatCoins(snapshot.playerBalanceMinor(), snapshot.currencyScale()));
        String title =
                switch (snapshot.activeTab()) {
                    case SignShopSnapshot.TAB_MANAGE -> "店舗設定・売上履歴";
                    case SignShopSnapshot.TAB_CREATE -> "ワンタッチ出店";
                    default -> "看板店マーケット";
                };
        int maxW = Math.max(24, pill.x() - 4 - (h.x() + 9));
        g.text(font, trim(title, maxW), h.x() + 9, h.y() + 5, McUiPalette.WOOD_HEADER_TEXT, true);
    }

    private void renderBrowseLeftInspect(GuiGraphicsExtractor g) {
        Rect card = layout.inspectCard();
        McGuiChrome.drawParchmentSpeechBox(g, card.x(), card.y(), card.width(), card.height(), card.x() + 16, false, false);
        ShopEntry sel = selectedBrowseEntry();
        if (sel == null) {
            int emptyW = Math.max(24, card.width() - 16);
            g.text(font, trim("該当する看板店が", emptyW), card.x() + 8, card.y() + 18, McUiPalette.INK_SECONDARY, false);
            g.text(font, trim("見つかりません", emptyW), card.x() + 8, card.y() + 30, McUiPalette.INK_SECONDARY, false);
            g.text(font, trim("検索条件を変更するか", emptyW), card.x() + 8, card.y() + 48, McUiPalette.INK_SECONDARY, false);
            g.text(font, trim("Shift+左クリックで出店", emptyW), card.x() + 8, card.y() + 60, McUiPalette.INK_SECONDARY, false);
            return;
        }
        int ix = card.x() + 6;
        int iy = card.y() + 6;
        McGuiChrome.drawVanillaItemSlot(g, ix, iy, false, false);
        g.item(resolveItemStack(sel.materialKey()), ix + 1, iy + 1);

        int textX = ix + 22;
        int nameMaxW = Math.max(20, card.right() - 5 - textX);
        g.text(font, trim(sel.itemNameJa(), nameMaxW), textX, iy + 1, McUiPalette.INK_PRIMARY, false);
        String badge = (sel.isSell() ? "[販売]" : "[買取]") + (sel.isOracle() ? " ★相場" : " 手動");
        int badgeCol = sel.isSell() ? PARCHMENT_GREEN_INK : BUY_ACCENT_BLUE;
        g.text(font, trim(badge, nameMaxW), textX, iy + 11, badgeCol, false);

        int y = iy + 26;
        int lineW = card.width() - 12;
        String priceStr =
                SignShopLayoutMath.formatCoins(sel.unitPriceMinor(), snapshot.currencyScale()) + " コイン";
        g.text(font, trim("単価: " + priceStr, lineW), ix, y, PARCHMENT_AMBER_INK, false);
        y += 12;
        String stockStr =
                (sel.isSell() ? "在庫: " : "買取枠: ")
                        + (sel.stock() > 0 ? sel.stock() + " 個" : (sel.isSell() ? "売切" : "満杯"));
        int stockCol = sel.stock() > 0 ? PARCHMENT_GREEN_INK : McUiPalette.INK_RED;
        g.text(font, trim(stockStr, lineW), ix, y, stockCol, false);
        y += 12;
        g.text(font, trim("店主: " + sel.ownerName(), lineW), ix, y, McUiPalette.INK_PRIMARY, false);
        y += 12;
        String loc = sel.worldName() + " " + sel.x() + "," + sel.y() + "," + sel.z();
        g.text(font, trim("場所: " + loc, lineW), ix, y, PARCHMENT_MUTED_INK, false);
        y += 12;
        if (!sel.enchantSummary().isBlank() && y + 10 < card.bottom() - 22) {
            g.text(font, trim(sel.enchantSummary(), lineW), ix, y, McUiPalette.INK_BLUE, false);
            y += 11;
        }
        if (sel.highRisk() && y + 10 < card.bottom() - 12) {
            g.text(font, trim("※特殊品: 2クリック確認", lineW), ix, y, McUiPalette.INK_RED, false);
            y += 11;
        }
        int taxY = Math.max(y + 2, card.bottom() - 14);
        if (taxY + 8 <= card.bottom()) {
            g.text(
                    font,
                    trim("税: 現地/遠隔一律 " + snapshot.taxPercent() + "%", lineW),
                    ix,
                    taxY,
                    McUiPalette.INK_SECONDARY,
                    false);
        }
    }

    private List<Component> renderBrowseShelf(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect well = layout.shelfWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);
        List<ShopEntry> entries = snapshot.browseEntries();
        ShopEntry selected = selectedBrowseEntry();
        List<Component> tooltip = null;

        for (int i = 0; i < layout.shelfSlots().size(); i++) {
            Rect cell = layout.shelfSlots().get(i);
            if (i >= entries.size()) {
                McGuiChrome.drawDenseSlotTile(g, cell.x(), cell.y(), cell.width(), cell.height(), false, true);
                continue;
            }
            ShopEntry entry = entries.get(i);
            boolean hovered =
                    (testHoveredSlotIdx != null && testHoveredSlotIdx == i)
                            || cell.contains(mouseX, mouseY);
            boolean isSelected = selected != null && selected.shopId().equals(entry.shopId());
            boolean soldOut = entry.stock() <= 0;
            McGuiChrome.drawDenseSlotTile(
                    g, cell.x(), cell.y(), cell.width(), cell.height(), hovered || isSelected, soldOut);
            if (isSelected) {
                g.outline(cell.x(), cell.y(), cell.width(), cell.height(), McUiPalette.CREATIVE_TAB_GOLD);
            }

            // Mode dot + stock tag in top corners (green=SELL, lapis blue=BUY)
            int modeCol = entry.isSell() ? PARCHMENT_GREEN_INK : BUY_ACCENT_BLUE;
            g.fill(cell.x() + 2, cell.y() + 2, cell.x() + 5, cell.y() + 5, modeCol);
            String stockBadge = soldOut ? "0" : String.valueOf(Math.min(999, entry.stock()));
            int sw = font.width(stockBadge);
            g.text(
                    font,
                    stockBadge,
                    cell.right() - 2 - sw,
                    cell.y() + 1,
                    soldOut ? McUiPalette.TEXT_DANGER : McUiPalette.INK_PRIMARY,
                    false);

            // Centered 16x16 real Minecraft ItemStack
            int itemX = cell.x() + (cell.width() - 16) / 2;
            int itemY = cell.y() + Math.max(4, (cell.height() - 10 - 16) / 2 + 2);
            g.item(resolveItemStack(entry.materialKey()), itemX, itemY);

            // Bottom micro price tag
            String tag =
                    SignShopLayoutMath.formatCompactPrice(entry.unitPriceMinor(), snapshot.currencyScale())
                            + (entry.isOracle() ? "★" : "");
            McGuiChrome.drawMicroPriceTag(
                    g,
                    font,
                    cell.x() + 1,
                    cell.bottom() - 10,
                    cell.width() - 2,
                    9,
                    tag,
                    entry.isSell() ? McUiPalette.DARK_GOLD : BUY_TAG_SKY);

            if (hovered) {
                tooltip = buildShopTooltip(entry);
            }
        }
        return tooltip;
    }

    private void renderBrowseFooter(GuiGraphicsExtractor g) {
        Rect rf = layout.rightFooter();
        String pageText =
                (snapshot.page() + 1) + "/" + snapshot.totalPages() + " (" + snapshot.totalMatches() + "件)";
        int areaLeft = layout.prevPageBtn().right() + 2;
        int areaW = Math.max(20, layout.nextPageBtn().x() - 2 - areaLeft);
        String label = trim(pageText, areaW);
        int tx = areaLeft + Math.max(0, (areaW - font.width(label)) / 2);
        g.text(font, label, tx, rf.y() + 4, McUiPalette.INK_PRIMARY, false);
    }

    private void renderManageLeftList(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect area = layout.inspectCard();
        int listH = area.bottom() - area.y() + (layout.leftLocateBtn().bottom() - area.bottom());
        Rect fullList = new Rect(area.x(), area.y(), area.width(), listH);
        McGuiChrome.drawInsetWell(
                g, fullList.x(), fullList.y(), fullList.width(), fullList.height(), McUiPalette.WELL_BG);

        List<ShopEntry> mine = snapshot.myShops();
        if (mine.isEmpty()) {
            int emptyW = Math.max(24, fullList.width() - 16);
            McGuiChrome.drawInsetWell(
                    g, fullList.x(), fullList.y(), fullList.width(), fullList.height(), McUiPalette.COUNTER_BG);
            g.text(font, trim("マイ店舗なし", emptyW), fullList.x() + 8, fullList.y() + 12, McUiPalette.DARK_TEXT_PRIMARY, true);
            g.text(font, trim("チェストをShift+", emptyW), fullList.x() + 8, fullList.y() + 28, McUiPalette.DARK_TEXT_MUTED, true);
            g.text(font, trim("左クリックで出店", emptyW), fullList.x() + 8, fullList.y() + 40, McUiPalette.DARK_TEXT_MUTED, true);
            return;
        }
        int rowH = 26;
        int gap = 2;
        int visible = Math.max(1, (fullList.height() - 4) / (rowH + gap));
        int maxScroll = Math.max(0, mine.size() - visible);
        myShopsScroll = Math.max(0, Math.min(myShopsScroll, maxScroll));
        DraftState d = snapshot.draft();
        String curId = d != null ? d.shopId() : localSelectedShopId;

        for (int i = 0; i < visible && (i + myShopsScroll) < mine.size(); i++) {
            ShopEntry entry = mine.get(i + myShopsScroll);
            int ry = fullList.y() + 2 + i * (rowH + gap);
            Rect row = new Rect(fullList.x() + 2, ry, fullList.width() - 4, rowH);
            boolean sel = curId.equals(entry.shopId());
            boolean hov = row.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g,
                    row.x(),
                    row.y(),
                    row.width(),
                    row.height(),
                    sel || hov,
                    false,
                    entry.isSell() ? PARCHMENT_GREEN_INK : BUY_ACCENT_BLUE);
            if (sel) {
                g.outline(row.x(), row.y(), row.width(), row.height(), McUiPalette.CREATIVE_TAB_GOLD);
            }
            g.item(resolveItemStack(entry.materialKey()), row.x() + 6, row.y() + 5);
            int tx = row.x() + 24;
            int mw = Math.max(20, row.right() - 4 - tx);
            g.text(font, trim(entry.itemNameJa(), mw), tx, row.y() + 3, McUiPalette.INK_PRIMARY, false);
            String sub =
                    (entry.isSell() ? "販" : "買")
                            + " "
                            + SignShopLayoutMath.formatCompactPrice(entry.unitPriceMinor(), snapshot.currencyScale())
                            + " / 在"
                            + entry.stock();
            g.text(font, trim(sub, mw), tx, row.y() + 14, McUiPalette.INK_SECONDARY, false);
        }
    }

    private void renderCreateLeftGuide(GuiGraphicsExtractor g) {
        Rect area = layout.inspectCard();
        int fullH = layout.leftLocateBtn().bottom() - area.y();
        McGuiChrome.drawParchmentSpeechBox(
                g, area.x(), area.y(), area.width(), fullH, area.x() + 16, false, false);
        DraftState d = snapshot.draft();
        int x = area.x() + 6;
        int y = area.y() + 8;
        int w = area.width() - 12;
        g.text(font, trim("ワンタッチ看板店出店", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 14;
        if (d != null) {
            g.text(
                    font,
                    trim("チェスト: " + d.chestX() + "," + d.chestY() + "," + d.chestZ(), w),
                    x,
                    y,
                    PARCHMENT_MUTED_INK,
                    false);
            y += 12;
            String oracleText =
                    d.oracleMinor() > 0L
                            ? SignShopLayoutMath.formatCoins(d.oracleMinor(), snapshot.currencyScale()) + " コイン"
                            : "データなし(手動)";
            g.text(font, trim("参考相場: " + oracleText, w), x, y, PARCHMENT_AMBER_INK, false);
            y += 15;
        }
        g.text(font, trim("・看板と浮遊表示を自動設置", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 12;
        g.text(font, trim("・現地も遠隔も売買OK", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 12;
        g.text(
                font,
                trim("・税: 現地/遠隔一律 " + snapshot.taxPercent() + "%", w),
                x,
                y,
                PARCHMENT_GREEN_INK,
                false);
        y += 11;
        g.text(
                font,
                trim("  (国庫50% / 焼却50%)", w),
                x,
                y,
                PARCHMENT_GREEN_INK,
                false);
        y += 14;
        g.text(font, trim("・★相場ONで自動価格追従", w), x, y, McUiPalette.INK_BLUE, false);
        y += 14;
        g.text(font, trim("※在庫はチェストに入れてね", w), x, y, PARCHMENT_MUTED_INK, false);
    }

    private void renderEditorAndSales(GuiGraphicsExtractor g, boolean isCreate) {
        DraftState d = snapshot.draft();
        if (d == null) {
            Rect box = layout.editorPreviewBox();
            int totalH = layout.salesListWell().bottom() - box.y();
            McGuiChrome.drawParchmentSpeechBox(
                    g, box.x(), box.y(), box.width(), totalH, box.x() + 20, false, false);
            int emptyW = Math.max(40, box.width() - 20);
            g.text(font, trim("管理する店舗がありません", emptyW), box.x() + 10, box.y() + 18, McUiPalette.INK_PRIMARY, false);
            g.text(
                    font,
                    trim("アイテムを持ってチェストを Shift+左クリックすると", emptyW),
                    box.x() + 10,
                    box.y() + 34,
                    McUiPalette.INK_SECONDARY,
                    false);
            g.text(
                    font,
                    trim("ワンタッチ出店画面が自動で開きます。", emptyW),
                    box.x() + 10,
                    box.y() + 46,
                    McUiPalette.INK_SECONDARY,
                    false);
            return;
        }

        // Preview card
        Rect prev = layout.editorPreviewBox();
        McGuiChrome.drawParchmentSpeechBox(
                g, prev.x(), prev.y(), prev.width(), prev.height(), prev.x() + 20, false, false);
        McGuiChrome.drawVanillaItemSlot(g, prev.x() + 6, prev.y() + 13, false, false);
        g.item(resolveItemStack(d.materialKey()), prev.x() + 7, prev.y() + 14);
        int tx = prev.x() + 28;
        int maxNameW = Math.max(40, (isCreate ? prev.right() - 6 : swapHandBtn.getX() - 4) - tx);
        g.text(font, trim(d.itemNameJa(), maxNameW), tx, prev.y() + 6, McUiPalette.INK_PRIMARY, false);
        String oracleHint =
                d.oracleMinor() > 0L
                        ? "相場 " + SignShopLayoutMath.formatCoins(d.oracleMinor(), snapshot.currencyScale())
                        : "相場なし";
        String metaLine =
                (isCreate ? "新規出店 / " : "在庫 " + d.currentStock() + " / ") + oracleHint;
        g.text(font, trim(metaLine, maxNameW), tx, prev.y() + 18, PARCHMENT_AMBER_INK, false);
        if (!d.enchantSummary().isBlank()) {
            g.text(font, trim(d.enchantSummary(), maxNameW), tx, prev.y() + 30, McUiPalette.INK_BLUE, false);
        } else {
            String coord = d.worldName() + " (" + d.chestX() + "," + d.chestY() + "," + d.chestZ() + ")";
            g.text(font, trim(coord, maxNameW), tx, prev.y() + 30, PARCHMENT_MUTED_INK, false);
        }

        // Price label beside EditBox
        Rect pr = layout.editorPriceBox();
        g.text(font, "単価:", pr.x() + 2, pr.y() + 7, McUiPalette.INK_PRIMARY, false);

        // Sales history well (MANAGE) or creation preview summary (CREATE)
        Rect sw = layout.salesListWell();
        McGuiChrome.drawInsetWell(g, sw.x(), sw.y(), sw.width(), sw.height(), McUiPalette.COUNTER_BG);
        if (isCreate) {
            String effMode = SignShopSnapshot.MODE_SELL.equals(draftShopMode) ? "販売" : "買取";
            String effPrice =
                    SignShopSnapshot.PRICING_ORACLE.equals(draftPricingMode)
                            ? "★相場連動"
                            : (priceInputBox.getValue() + " コイン");
            g.text(
                    font,
                    trim("確認: " + d.itemNameJa() + " / " + effMode + " / " + effPrice, sw.width() - 10),
                    sw.x() + 5,
                    sw.y() + 5,
                    McUiPalette.DARK_GOLD,
                    true);
            g.text(
                    font,
                    trim("上の「この内容で出店！」を押すと看板を設置します", sw.width() - 10),
                    sw.x() + 5,
                    sw.y() + 17,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
        } else {
            OwnerSalesSummary sum = snapshot.salesSummary();
            String sumLine =
                    "累計: 販売"
                            + sum.sellCount()
                            + "件(+"
                            + SignShopLayoutMath.formatCoins(sum.sellNetMinor(), snapshot.currencyScale())
                            + ") / 買取"
                            + sum.buyCount()
                            + "件";
            g.text(font, trim(sumLine, sw.width() - 8), sw.x() + 4, sw.y() + 3, McUiPalette.DARK_GOLD, true);
            List<SaleRow> sales = snapshot.recentSales();
            if (sales.isEmpty()) {
                g.text(font, trim("まだ取引履歴はありません", sw.width() - 8), sw.x() + 4, sw.y() + 15, McUiPalette.DARK_TEXT_MUTED, true);
            } else {
                int lineH = 10;
                int visible = Math.max(1, (sw.height() - 16) / lineH);
                int maxScr = Math.max(0, sales.size() - visible);
                salesScroll = Math.max(0, Math.min(salesScroll, maxScr));
                for (int i = 0; i < visible && (i + salesScroll) < sales.size(); i++) {
                    SaleRow r = sales.get(i + salesScroll);
                    String when = SALE_TIME_FMT.format(Instant.ofEpochMilli(r.timestampMs()));
                    boolean isSell = SignShopSnapshot.MODE_SELL.equals(r.mode());
                    String amt =
                            (isSell ? "+" : "-")
                                    + SignShopLayoutMath.formatCompactPrice(
                                            isSell ? r.netMinor() : r.grossMinor(),
                                            snapshot.currencyScale());
                    String row =
                            when + " " + (isSell ? "[販]" : "[買]") + " " + r.itemNameJa() + "×" + r.quantity() + " " + amt;
                    g.text(
                            font,
                            trim(row, sw.width() - 8),
                            sw.x() + 4,
                            sw.y() + 15 + i * lineH,
                            isSell ? 0xFF76CF76 : McUiPalette.DARK_AQUA,
                            true);
                }
            }
        }
    }

    private void renderLeftFooterNotice(GuiGraphicsExtractor g) {
        Rect lf = layout.leftFooter();
        String msg = !localNotice.isBlank() ? localNotice : snapshot.notice();
        boolean err = !localNotice.isBlank() ? localNoticeError : snapshot.noticeError();
        if (msg.isBlank()) {
            msg = "一律税 " + snapshot.taxPercent() + "%";
            err = false;
        }
        McGuiChrome.drawDarkCounter(g, lf.x(), lf.y(), lf.width(), lf.height());
        int col = err ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_TEXT_PRIMARY;
        g.text(font, trim(msg, lf.width() - 6), lf.x() + 3, lf.y() + 3, col, true);
    }

    private List<Component> buildShopTooltip(ShopEntry entry) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.literal(entry.itemNameJa())
                        .withStyle(entry.highRisk() ? ChatFormatting.AQUA : ChatFormatting.WHITE));
        String priceStr =
                SignShopLayoutMath.formatCoins(entry.unitPriceMinor(), snapshot.currencyScale())
                        + " ふぐコイン"
                        + (entry.isOracle() ? " ★相場連動" : " (手動価格)");
        lines.add(
                Component.literal((entry.isSell() ? "[販売] " : "[買取] ") + priceStr)
                        .withStyle(entry.isSell() ? ChatFormatting.GOLD : ChatFormatting.GREEN));
        lines.add(
                Component.literal(
                                (entry.isSell() ? "在庫: " : "買取枠: ")
                                        + entry.stock()
                                        + " 個  /  店主: "
                                        + entry.ownerName())
                        .withStyle(ChatFormatting.GRAY));
        if (!entry.enchantSummary().isBlank()) {
            lines.add(Component.literal(entry.enchantSummary()).withStyle(ChatFormatting.AQUA));
        }
        if (entry.highRisk()) {
            lines.add(Component.literal("※特殊・エンチャント商品のため2クリック確認").withStyle(ChatFormatting.YELLOW));
        }
        lines.add(
                Component.literal(
                                "座標: "
                                        + entry.worldName()
                                        + " ("
                                        + entry.x()
                                        + ", "
                                        + entry.y()
                                        + ", "
                                        + entry.z()
                                        + ")")
                        .withStyle(ChatFormatting.GRAY));
        lines.add(
                Component.literal("クリックで選択 / 左パネルから遠隔取引（税" + snapshot.taxPercent() + "%）")
                        .withStyle(ChatFormatting.YELLOW));
        return lines;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        unfocusBoxesIfOutside(event.x(), event.y());
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (layout == null || event.button() != 0) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        if (SignShopSnapshot.TAB_BROWSE.equals(snapshot.activeTab())) {
            List<ShopEntry> entries = snapshot.browseEntries();
            for (int i = 0; i < layout.shelfSlots().size() && i < entries.size(); i++) {
                if (layout.shelfSlots().get(i).contains(mx, my)) {
                    localSelectedShopId = entries.get(i).shopId();
                    syncWidgets();
                    return true;
                }
            }
        } else if (SignShopSnapshot.TAB_MANAGE.equals(snapshot.activeTab())) {
            Rect area = layout.inspectCard();
            int listH = layout.leftLocateBtn().bottom() - area.y();
            Rect fullList = new Rect(area.x(), area.y(), area.width(), listH);
            if (fullList.contains(mx, my)) {
                int rowH = 26;
                int gap = 2;
                int stride = rowH + gap;
                int visible = Math.max(1, (fullList.height() - 4) / stride);
                int relY = (int) my - (fullList.y() + 2);
                int slot = relY / stride;
                int idx = slot + myShopsScroll;
                if (relY >= 0
                        && (relY % stride) < rowH
                        && slot < visible
                        && idx >= 0
                        && idx < snapshot.myShops().size()) {
                    ShopEntry picked = snapshot.myShops().get(idx);
                    localSelectedShopId = picked.shopId();
                    deleteArmedShopId = "";
                    localNotice = "";
                    localNoticeError = false;
                    syncWidgets();
                    SignShopNetworking.manageSelect(picked.shopId());
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0) {
            return false;
        }
        if (layout != null && SignShopSnapshot.TAB_MANAGE.equals(snapshot.activeTab())) {
            int delta = scrollY > 0 ? -1 : 1;
            if (layout.leftPane().contains(mouseX, mouseY)) {
                myShopsScroll = Math.max(0, myShopsScroll + delta);
                return true;
            }
            if (layout.salesListWell().contains(mouseX, mouseY)) {
                salesScroll = Math.max(0, salesScroll + delta);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if ((event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)
                && searchBox != null
                && searchBox.isFocused()) {
            pendingSearchQuery = null;
            SignShopNetworking.queryUpdate(
                    snapshot.filterMode(), snapshot.sortMode(), searchBox.getValue(), 0);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        blurBox(searchBox);
        blurBox(priceInputBox);
        notifyCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        blurBox(searchBox);
        blurBox(priceInputBox);
        notifyCloseOnce();
        super.removed();
    }

    private void notifyCloseOnce() {
        if (!closeNotified && !serverClosed) {
            closeNotified = true;
            SignShopNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void unfocusBoxesIfOutside(double mx, double my) {
        if (searchBox != null && searchBox.isFocused() && !searchBox.isMouseOver(mx, my)) {
            blurBox(searchBox);
        }
        if (priceInputBox != null && priceInputBox.isFocused() && !priceInputBox.isMouseOver(mx, my)) {
            blurBox(priceInputBox);
        }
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

    private void setPriceInputProgrammatically(String value) {
        if (priceInputBox == null) {
            return;
        }
        suppressPriceResponder = true;
        try {
            priceInputBox.setValue(value);
        } finally {
            suppressPriceResponder = false;
        }
    }

    private boolean isTradeArmedFor(String shopId) {
        return shopId != null
                && !shopId.isEmpty()
                && shopId.equals(armedTradeId)
                && (System.currentTimeMillis() - armedTradeAtMs) <= DELETE_ARM_MAX_MS;
    }

    private void switchTab(String tab) {
        pendingSearchQuery = null;
        deleteArmedShopId = "";
        localNotice = "";
        localNoticeError = false;
        SignShopNetworking.openTab(tab);
    }

    private void triggerSelectedTrade(int qty) {
        ShopEntry sel = selectedBrowseEntry();
        if (sel == null) {
            return;
        }
        if (sel.ownedByViewer()) {
            SignShopNetworking.manageSelect(sel.shopId());
            return;
        }
        boolean armed = isTradeArmedFor(sel.shopId());
        SignShopNetworking.tradeRemote(sel.shopId(), qty, sel.termsToken(), armed);
    }

    private void toggleDraftOracle() {
        DraftState d = snapshot.draft();
        if (SignShopSnapshot.PRICING_ORACLE.equals(draftPricingMode)) {
            draftPricingMode = SignShopSnapshot.PRICING_MANUAL;
            if (d != null && d.oracleMinor() > 0L && priceInputBox != null) {
                setPriceInputProgrammatically(
                        SignShopLayoutMath.formatPlainInput(d.oracleMinor(), snapshot.currencyScale()));
            }
        } else {
            draftPricingMode = SignShopSnapshot.PRICING_ORACLE;
        }
        clearDeleteArm();
        syncWidgets();
    }

    private void toggleDraftMode() {
        draftShopMode =
                SignShopSnapshot.MODE_SELL.equals(draftShopMode)
                        ? SignShopSnapshot.MODE_BUY
                        : SignShopSnapshot.MODE_SELL;
        clearDeleteArm();
        syncWidgets();
    }

    private void applyPriceDelta(long deltaMajor) {
        int scale = snapshot.currencyScale();
        long curMinor = SignShopLayoutMath.parseMajorToMinor(priceInputBox.getValue(), scale, MAX_PRICE_MINOR);
        if (curMinor <= 0L) {
            DraftState d = snapshot.draft();
            curMinor = d != null && d.manualPriceMinor() > 0L ? d.manualPriceMinor() : unitMinor(scale);
        }
        long next = Math.max(unitMinor(scale), Math.min(MAX_PRICE_MINOR, curMinor + deltaMajor * unitMinor(scale)));
        draftPricingMode = SignShopSnapshot.PRICING_MANUAL;
        setPriceInputProgrammatically(SignShopLayoutMath.formatPlainInput(next, scale));
        clearDeleteArm();
        syncWidgets();
    }

    private void applyPricePreset(long major) {
        int scale = snapshot.currencyScale();
        long next = Math.max(unitMinor(scale), Math.min(MAX_PRICE_MINOR, major * unitMinor(scale)));
        draftPricingMode = SignShopSnapshot.PRICING_MANUAL;
        setPriceInputProgrammatically(SignShopLayoutMath.formatPlainInput(next, scale));
        clearDeleteArm();
        syncWidgets();
    }

    private void clearDeleteArm() {
        if (!deleteArmedShopId.isEmpty()) {
            deleteArmedShopId = "";
            localNotice = "";
            localNoticeError = false;
        }
    }

    private void submitDraft() {
        DraftState d = snapshot.draft();
        if (d == null) {
            return;
        }
        long priceMinor = 0L;
        if (!SignShopSnapshot.PRICING_ORACLE.equals(draftPricingMode)) {
            priceMinor =
                    SignShopLayoutMath.parseMajorToMinor(
                            priceInputBox.getValue(), snapshot.currencyScale(), MAX_PRICE_MINOR);
            if (priceMinor <= 0L) {
                localNotice = "価格は正の数値で入力してください";
                localNoticeError = true;
                return;
            }
        }
        localNotice = "";
        localNoticeError = false;
        deleteArmedShopId = "";
        if (d.isCreate()) {
            SignShopNetworking.createConfirm(
                    d.worldName(),
                    d.chestX(),
                    d.chestY(),
                    d.chestZ(),
                    draftShopMode,
                    draftPricingMode,
                    priceMinor);
        } else {
            SignShopNetworking.manageSave(d.shopId(), draftShopMode, draftPricingMode, priceMinor);
        }
    }

    private void handleDeleteOrCancel() {
        DraftState d = snapshot.draft();
        if (d == null || d.isCreate()) {
            onClose();
            return;
        }
        String targetShopId = d.shopId();
        if (targetShopId == null || targetShopId.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!targetShopId.equals(deleteArmedShopId) || (now - deleteArmedAtMs) > DELETE_ARM_MAX_MS) {
            deleteArmedShopId = targetShopId;
            deleteArmedAtMs = now;
            localNotice = "5秒以内にもう一度押すと削除されます";
            localNoticeError = true;
            syncWidgets();
            return;
        }
        if ((now - deleteArmedAtMs) < DELETE_ARM_MIN_MS) {
            return;
        }
        deleteArmedShopId = "";
        localNotice = "";
        localNoticeError = false;
        syncWidgets();
        SignShopNetworking.manageDelete(targetShopId, true);
    }

    private boolean isDeleteArmedNow() {
        DraftState d = snapshot != null ? snapshot.draft() : null;
        return d != null
                && !d.isCreate()
                && !deleteArmedShopId.isEmpty()
                && deleteArmedShopId.equals(d.shopId())
                && (System.currentTimeMillis() - deleteArmedAtMs) <= DELETE_ARM_MAX_MS;
    }

    private ShopEntry selectedBrowseEntry() {
        List<ShopEntry> entries = snapshot.browseEntries();
        if (entries.isEmpty()) {
            return null;
        }
        if (!localSelectedShopId.isEmpty()) {
            for (ShopEntry e : entries) {
                if (localSelectedShopId.equals(e.shopId())) {
                    return e;
                }
            }
        }
        return snapshot.findSelectedBrowse();
    }

    private static long unitMinor(int scale) {
        long u = 1L;
        for (int i = 0; i < Math.max(0, Math.min(6, scale)); i++) {
            u *= 10L;
        }
        return u;
    }

    private static ItemStack resolveItemStack(String materialKey) {
        if (materialKey != null && !materialKey.isBlank()) {
            try {
                Identifier id = Identifier.parse(materialKey.trim().toLowerCase(Locale.ROOT));
                Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.CHEST);
                if (item != Items.AIR) {
                    return new ItemStack(item);
                }
            } catch (RuntimeException ignored) {
                // fallback below
            }
        }
        return new ItemStack(Items.CHEST);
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
    public void selectBrowseIndexForTest(int idx) {
        if (idx >= 0 && idx < snapshot.browseEntries().size()) {
            localSelectedShopId = snapshot.browseEntries().get(idx).shopId();
            syncWidgets();
        }
    }

    public void hoverBrowseIndexForTest(Integer idx) {
        this.testHoveredSlotIdx = idx;
    }

    public void switchTabForTest(String tab) {
        switchTab(tab);
    }

    public void setDraftPriceForTest(String value) {
        if (priceInputBox != null) {
            draftPricingMode = SignShopSnapshot.PRICING_MANUAL;
            setPriceInputProgrammatically(value);
            syncWidgets();
        }
    }

    /**
     * Minecraft-beveled CTA button with high-contrast pure-white label (>7:1) on rich emerald,
     * crimson, or stone faces (zero neon) so primary/destructive actions never look disabled.
     */
    private static final class TintedActionButton extends Button {
        enum Tone {
            PRIMARY,
            DANGER,
            DANGER_ARMED,
            NEUTRAL
        }

        private Tone tone;

        TintedActionButton(
                int x, int y, int width, int height, Component message, OnPress onPress, Tone tone) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.tone = tone != null ? tone : Tone.NEUTRAL;
        }

        void setTone(Tone next) {
            this.tone = next != null ? next : Tone.NEUTRAL;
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
            Font f = Minecraft.getInstance().font;
            String label = getMessage().getString();
            if (!this.active) {
                g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
                g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
                int tx = x + Math.max(2, (w - f.width(label)) / 2);
                int ty = y + Math.max(1, (h - 8) / 2);
                g.text(f, label, tx, ty, McUiPalette.DISABLED_BTN_TEXT, false);
                return;
            }
            boolean hovered = this.isHoveredOrFocused();
            int bg;
            int light;
            int dark;
            switch (tone) {
                case PRIMARY -> {
                    bg = hovered ? 0xFF36703D : 0xFF2B5E31;
                    light = 0xFF53945B;
                    dark = 0xFF193B1D;
                }
                case DANGER -> {
                    bg = hovered ? 0xFF8C3030 : 0xFF742525;
                    light = 0xFFA64A4A;
                    dark = 0xFF471414;
                }
                case DANGER_ARMED -> {
                    bg = hovered ? 0xFFA82424 : 0xFF941B1B;
                    light = 0xFFC44646;
                    dark = 0xFF540D0D;
                }
                default -> {
                    bg = hovered ? 0xFF6B6B6B : 0xFF5A5A5A;
                    light = 0xFF8C8C8C;
                    dark = 0xFF383838;
                }
            }
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
            g.fill(x + 1, y + 1, x + w - 2, y + 2, light);
            g.fill(x + 1, y + 2, x + 2, y + h - 2, light);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, dark);
            g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, dark);
            g.outline(x, y, w, h, hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.PANEL_OUTLINE);
            int tx = x + Math.max(2, (w - f.width(label)) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(f, label, tx, ty, 0xFFFFFFFF, true);
        }
    }
}

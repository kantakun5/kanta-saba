package dev.fugu.companion.fabric.client.auction;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.auction.AuctionClientState;
import dev.fugu.companion.client.auction.AuctionSnapshot;
import dev.fugu.companion.client.auction.AuctionSnapshot.HistoryView;
import dev.fugu.companion.client.auction.AuctionSnapshot.ListingView;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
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
 * Plan C Minecraft-native 2-container stone Auction House Companion UI ({@code 442x256}),
 * conforming strictly to {@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md}.
 */
public final class FuguAuctionScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final int MAX_PANEL_W = 442;
    private static final int MAX_PANEL_H = 256;
    private static final int PANEL_GAP = 4;
    private static final int INNER_PAD = 6;
    private static final int GRID_COLS = 4;
    private static final int GRID_ROWS = 3;
    private static final int TILES_PER_VIEW = GRID_COLS * GRID_ROWS;
    private static final int HISTORY_ROWS_PER_VIEW = 6;
    private static final int[] DURATION_PRESETS = {12, 24, 48, 72};

    private record Rect(int x, int y, int width, int height) {
        int right() {
            return x + width;
        }

        int bottom() {
            return y + height;
        }

        boolean contains(double mx, double my) {
            return width > 0 && height > 0 && mx >= x && mx < right() && my >= y && my < bottom();
        }
    }

    private record ListingHitbox(Rect rect, ListingView listing) {}

    private record Layout(
            Rect leftPane,
            Rect rightPane,
            Rect tabBar,
            Rect leftHeader,
            Rect balancePill,
            Rect toolbarRow,
            Rect mainWell,
            Rect footerBar,
            Rect rightHeader,
            Rect rightBody,
            Rect noticeStrip) {
        Rect tabRect(int idx) {
            int safe = Math.max(0, Math.min(2, idx));
            int gap = 2;
            int tabW = (tabBar.width() - gap * 2) / 3;
            int tx = tabBar.x() + safe * (tabW + gap);
            int w = safe == 2 ? (tabBar.right() - tx) : tabW;
            return new Rect(tx, tabBar.y(), Math.max(36, w), tabBar.height());
        }
    }

    private final Screen parent;
    private final List<ListingHitbox> listingHitboxes = new ArrayList<>();

    private AuctionSnapshot snapshot;
    private Layout layout;
    private boolean postMode;
    private int postDurationIndex = 1; // default 24h
    private int localOffset;
    private boolean jumpToLastSubPageOnLoad;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;
    private String localFeedback = "";
    private boolean localFeedbackError;
    private String lastSyncedBidListingId = "";
    private long lastSyncedMinBid = -1L;

    // Top-attached Mojang Creative tabs above Left Container
    private McCreativeTabButton tabBrowseBtn;
    private McCreativeTabButton tabMineBtn;
    private McCreativeTabButton tabHistoryBtn;

    // Left toolbar (BROWSE tab)
    private McLightDisabledButton categoryBtn;
    private McLightDisabledButton sortBtn;
    private EditBox searchInput;
    private McLightDisabledButton searchBtn;

    // Left bottom pagination & actions
    private McLightDisabledButton prevPageBtn;
    private McLightDisabledButton nextPageBtn;
    private McLightDisabledButton claimBtn;
    private McLightDisabledButton togglePostBtn;

    // Right Detail Inspector controls
    private EditBox bidInput;
    private McLightDisabledButton bidBtn;
    private McLightDisabledButton buyoutBtn;
    private McLightDisabledButton cancelBtn;

    // Right Quick Post controls
    private EditBox postStartInput;
    private EditBox postBuyoutInput;
    private McLightDisabledButton postDurationBtn;
    private McLightDisabledButton postSubmitBtn;
    private McLightDisabledButton postBackBtn;

    public FuguAuctionScreen(Screen parent) {
        super(Component.literal("オークションハウス"));
        this.parent = parent;
        this.snapshot = AuctionClientState.get().snapshot();
    }

    public void onSnapshotUpdated(AuctionSnapshot updated) {
        if (updated == null) {
            return;
        }
        String prevTab = this.snapshot == null ? "" : this.snapshot.tab();
        int prevPage = this.snapshot == null ? -1 : this.snapshot.page();
        String prevQuery = this.snapshot == null ? "" : this.snapshot.query();
        this.snapshot = updated;
        if (!updated.tab().equals(prevTab) || updated.page() != prevPage) {
            if (jumpToLastSubPageOnLoad
                    && updated.tab().equals(prevTab)
                    && updated.page() < prevPage) {
                boolean inHist = AuctionSnapshot.TAB_HISTORY.equals(updated.tab());
                int count = inHist ? updated.history().size() : updated.listings().size();
                int perView = inHist ? HISTORY_ROWS_PER_VIEW : TILES_PER_VIEW;
                this.localOffset = Math.max(0, ((Math.max(1, count) - 1) / perView) * perView);
            } else {
                this.localOffset = 0;
            }
            this.jumpToLastSubPageOnLoad = false;
        }
        if (!updated.notice().isBlank()) {
            this.localFeedback = "";
            this.localFeedbackError = false;
        }
        if (searchInput != null
                && !searchInput.isFocused()
                && !updated.query().equals(prevQuery)) {
            searchInput.setValue(updated.query());
        }
        syncWidgets();
    }

    public void markServerClosed() {
        this.serverClosed = true;
        this.closeNotified = true;
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = AuctionClientState.get().snapshot();
        }
        layout = computeLayout(width, height);

        BackToMenuButtonMath.Rect backToMenuRect =
                BackToMenuButtonMath.aboveContainer(
                        width,
                        height,
                        layout.rightPane().x(),
                        layout.rightPane().y(),
                        layout.rightPane().width(),
                        layout.tabBar().height());
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(this, backToMenuRect, "auction", this::notifyServerCloseOnce));
        }

        String prevSearch =
                searchInput != null ? searchInput.getValue() : snapshot.query();
        String prevBid = bidInput != null ? bidInput.getValue() : "";
        String prevPostStart = postStartInput != null ? postStartInput.getValue() : "";
        String prevPostBuyout = postBuyoutInput != null ? postBuyoutInput.getValue() : "";

        // Top-attached Creative tabs above Left Container
        Rect t0 = layout.tabRect(0);
        Rect t1 = layout.tabRect(1);
        Rect t2 = layout.tabRect(2);
        tabBrowseBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t0.x(),
                                t0.y(),
                                t0.width(),
                                t0.height(),
                                Component.literal("出品一覧"),
                                b -> switchTab(AuctionSnapshot.TAB_BROWSE),
                                () -> AuctionSnapshot.TAB_BROWSE.equals(snapshot.tab())));
        tabMineBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t1.x(),
                                t1.y(),
                                t1.width(),
                                t1.height(),
                                Component.literal("自分の出品"),
                                b -> switchTab(AuctionSnapshot.TAB_MINE),
                                () -> AuctionSnapshot.TAB_MINE.equals(snapshot.tab())));
        tabHistoryBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t2.x(),
                                t2.y(),
                                t2.width(),
                                t2.height(),
                                Component.literal("取引履歴"),
                                b -> switchTab(AuctionSnapshot.TAB_HISTORY),
                                () -> AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab())));

        // Left toolbar row (BROWSE tab)
        Rect tb = layout.toolbarRow();
        int catW = clamp(tb.width() * 24 / 100, 44, 62);
        int sortW = clamp(tb.width() * 19 / 100, 40, 50);
        int sBtnW = 30;
        int gap = 2;
        int searchX = tb.x() + catW + gap + sortW + gap;
        int searchW = Math.max(32, tb.right() - sBtnW - gap - searchX);

        categoryBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tb.x(),
                                tb.y(),
                                catW,
                                tb.height(),
                                Component.literal(AuctionSnapshot.categoryLabel(snapshot.category())),
                                b -> {
                                    String next = AuctionSnapshot.nextCategory(snapshot.category());
                                    jumpToLastSubPageOnLoad = false;
                                    localOffset = 0;
                                    AuctionNetworking.filter(next);
                                }));
        sortBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tb.x() + catW + gap,
                                tb.y(),
                                sortW,
                                tb.height(),
                                Component.literal(AuctionSnapshot.sortLabel(snapshot.sort())),
                                b -> {
                                    String next = AuctionSnapshot.nextSort(snapshot.sort());
                                    jumpToLastSubPageOnLoad = false;
                                    localOffset = 0;
                                    AuctionNetworking.sort(next);
                                }));
        searchInput =
                new EditBox(
                        font,
                        searchX,
                        tb.y() + 1,
                        searchW,
                        tb.height() - 2,
                        Component.literal("検索"));
        searchInput.setMaxLength(64);
        searchInput.setHint(Component.literal("検索...").withStyle(ChatFormatting.GRAY));
        searchInput.setValue(prevSearch);
        addRenderableWidget(searchInput);

        searchBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                tb.right() - sBtnW,
                                tb.y(),
                                sBtnW,
                                tb.height(),
                                Component.literal("検索"),
                                b -> submitSearch()));

        // Left bottom pagination & claim/post bar
        Rect ft = layout.footerBar();
        int navW = ft.width() >= 230 ? 30 : (ft.width() >= 190 ? 24 : 20);
        int pageInfoW = ft.width() >= 230 ? 54 : (ft.width() >= 190 ? 36 : 28);
        int postW = ft.width() >= 230 ? 44 : (ft.width() >= 190 ? 38 : 34);
        int claimW = ft.width() >= 230 ? 58 : (ft.width() >= 190 ? 48 : 40);
        int leftClusterW = navW * 2 + pageInfoW + 4;
        int maxRightCluster = Math.max(44, ft.width() - leftClusterW - 4);
        if (postW + claimW + 3 > maxRightCluster) {
            claimW = Math.max(24, maxRightCluster - postW - 3);
            if (postW + claimW + 3 > maxRightCluster) {
                postW = Math.max(20, maxRightCluster - claimW - 3);
            }
        }

        prevPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ft.x(),
                                ft.y(),
                                navW,
                                ft.height(),
                                Component.literal("< 前"),
                                b -> stepPage(-1)));
        nextPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ft.x() + navW + 2 + pageInfoW + 2,
                                ft.y(),
                                navW,
                                ft.height(),
                                Component.literal("次 >"),
                                b -> stepPage(1)));
        togglePostBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ft.right() - postW,
                                ft.y(),
                                postW,
                                ft.height(),
                                Component.literal("+ 出品"),
                                b -> {
                                    postMode = !postMode;
                                    localFeedback = "";
                                    localFeedbackError = false;
                                    syncWidgets();
                                }));
        claimBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                ft.right() - postW - 3 - claimW,
                                ft.y(),
                                claimW,
                                ft.height(),
                                Component.literal("未受取 0"),
                                b -> AuctionNetworking.claim()));

        // Right Detail Inspector controls
        Rect rb = layout.rightBody();
        int detailCtrlY = rb.bottom() - 42;
        int bidBtnW = 42;
        int bidInputW = Math.max(40, rb.width() - bidBtnW - 3);
        bidInput =
                new EditBox(
                        font,
                        rb.x(),
                        detailCtrlY + 1,
                        bidInputW,
                        16,
                        Component.literal("入札額"));
        bidInput.setMaxLength(16);
        bidInput.setHint(Component.literal("入札額").withStyle(ChatFormatting.GRAY));
        bidInput.setValue(prevBid);
        addRenderableWidget(bidInput);

        bidBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.right() - bidBtnW,
                                detailCtrlY,
                                bidBtnW,
                                18,
                                Component.literal("入札"),
                                b -> submitBid()));
        buyoutBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.x(),
                                detailCtrlY + 21,
                                rb.width(),
                                18,
                                Component.literal("即決購入"),
                                b -> submitBuyout()));
        cancelBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.x(),
                                detailCtrlY + 4,
                                rb.width(),
                                18,
                                Component.literal("出品キャンセル"),
                                b -> submitCancel()));

        // Right Quick Post controls (responsive to compact viewports)
        boolean compactPost = rb.height() < 194;
        int postInputH = compactPost ? 14 : 16;
        int postBtnH = compactPost ? 16 : 18;
        int postStartY = compactPost ? rb.y() + 52 : rb.y() + 67;
        int postBuyoutY = compactPost ? rb.y() + 78 : rb.y() + 97;
        int postDurY = compactPost ? rb.y() + 104 : rb.y() + 127;
        int postSubmitY =
                compactPost
                        ? Math.max(postDurY + postBtnH + 3, rb.bottom() - postBtnH * 2 - 4)
                        : Math.max(postDurY + postBtnH + 6, rb.bottom() - 40);
        int postBackY = postSubmitY + postBtnH + (compactPost ? 2 : 3);

        postStartInput =
                new EditBox(
                        font,
                        rb.x(),
                        postStartY,
                        rb.width(),
                        postInputH,
                        Component.literal("開始価格"));
        postStartInput.setMaxLength(16);
        postStartInput.setHint(Component.literal("例: 100").withStyle(ChatFormatting.GRAY));
        postStartInput.setValue(prevPostStart);
        addRenderableWidget(postStartInput);

        postBuyoutInput =
                new EditBox(
                        font,
                        rb.x(),
                        postBuyoutY,
                        rb.width(),
                        postInputH,
                        Component.literal("即決価格"));
        postBuyoutInput.setMaxLength(16);
        postBuyoutInput.setHint(Component.literal("任意(空欄でなし)").withStyle(ChatFormatting.GRAY));
        postBuyoutInput.setValue(prevPostBuyout);
        addRenderableWidget(postBuyoutInput);

        postDurationBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.x(),
                                postDurY,
                                rb.width(),
                                postBtnH,
                                Component.literal("期間: 24時間"),
                                b -> {
                                    postDurationIndex = (postDurationIndex + 1) % DURATION_PRESETS.length;
                                    syncWidgets();
                                }));
        postSubmitBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.x(),
                                postSubmitY,
                                rb.width(),
                                postBtnH,
                                Component.literal("手持ちを出品"),
                                b -> submitPost()));
        postBackBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rb.x(),
                                postBackY,
                                rb.width(),
                                postBtnH,
                                Component.literal("戻る"),
                                b -> {
                                    postMode = false;
                                    localFeedback = "";
                                    localFeedbackError = false;
                                    syncWidgets();
                                }));

        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        boolean inBrowse = AuctionSnapshot.TAB_BROWSE.equals(snapshot.tab());
        boolean inHistory = AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab());

        // Left toolbar (BROWSE only)
        if (categoryBtn != null) {
            categoryBtn.visible = inBrowse;
            categoryBtn.active = inBrowse;
            categoryBtn.setMessage(Component.literal(AuctionSnapshot.categoryLabel(snapshot.category())));
        }
        if (sortBtn != null) {
            sortBtn.visible = inBrowse;
            sortBtn.active = inBrowse;
            sortBtn.setMessage(Component.literal(AuctionSnapshot.sortLabel(snapshot.sort())));
        }
        if (searchInput != null) {
            searchInput.visible = inBrowse;
            searchInput.active = inBrowse;
            searchInput.setEditable(inBrowse);
            if (!inBrowse && searchInput.isFocused()) {
                searchInput.setFocused(false);
                if (getFocused() == searchInput) {
                    setFocused(null);
                }
            }
        }
        if (searchBtn != null) {
            searchBtn.visible = inBrowse;
            searchBtn.active = inBrowse;
        }

        // Left pagination & claim/post
        int itemCount = inHistory ? snapshot.history().size() : snapshot.listings().size();
        int perView = inHistory ? HISTORY_ROWS_PER_VIEW : TILES_PER_VIEW;
        int maxOffset = Math.max(0, ((Math.max(1, itemCount) - 1) / perView) * perView);
        if (localOffset > maxOffset) {
            localOffset = maxOffset;
        }
        boolean hasPrev = localOffset > 0 || snapshot.page() > 0;
        boolean hasNext =
                (localOffset + perView < itemCount) || (snapshot.page() + 1 < snapshot.totalPages());
        if (prevPageBtn != null) {
            prevPageBtn.active = hasPrev;
        }
        if (nextPageBtn != null) {
            nextPageBtn.active = hasNext;
        }
        if (claimBtn != null) {
            int pend = Math.max(0, snapshot.pendingCount());
            claimBtn.setMessage(Component.literal("未受取 " + pend));
            claimBtn.active = pend > 0;
        }
        if (togglePostBtn != null) {
            togglePostBtn.setMessage(Component.literal(postMode ? "詳細へ" : "+ 出品"));
            togglePostBtn.active = true;
        }

        // Right Detail vs Quick Post
        ListingView selected = postMode ? null : resolveSelectedListing();
        boolean showDetailOther = !postMode && selected != null && !selected.ownListing();
        boolean showDetailOwn = !postMode && selected != null && selected.ownListing();

        if (showDetailOther && bidInput != null) {
            boolean listingChanged = !selected.id().equals(lastSyncedBidListingId);
            boolean minBidChanged = selected.minNextBidMinor() != lastSyncedMinBid && !bidInput.isFocused();
            if (listingChanged || minBidChanged || (!bidInput.isFocused() && bidInput.getValue().isBlank())) {
                bidInput.setValue(AuctionSnapshot.formatCoins(selected.minNextBidMinor(), snapshot.scale()));
                lastSyncedBidListingId = selected.id();
                lastSyncedMinBid = selected.minNextBidMinor();
            }
        }

        if (bidInput != null) {
            bidInput.visible = showDetailOther;
            bidInput.active = showDetailOther;
            bidInput.setEditable(showDetailOther);
            if (!showDetailOther && bidInput.isFocused()) {
                bidInput.setFocused(false);
                if (getFocused() == bidInput) {
                    setFocused(null);
                }
            }
        }
        if (bidBtn != null) {
            bidBtn.visible = showDetailOther;
            bidBtn.active = showDetailOther;
        }
        if (buyoutBtn != null) {
            buyoutBtn.visible = showDetailOther;
            if (showDetailOther) {
                boolean hasBuyout = selected.hasBuyout();
                buyoutBtn.active = hasBuyout;
                if (!hasBuyout) {
                    buyoutBtn.setMessage(Component.literal("即決設定なし"));
                } else if (AuctionClientState.get()
                        .isBuyoutArmed(selected.id(), System.currentTimeMillis())) {
                    buyoutBtn.setMessage(Component.literal("もう一度押して確定"));
                } else {
                    buyoutBtn.setMessage(
                            Component.literal(
                                    "即決購入 ("
                                            + AuctionSnapshot.formatCompactPrice(
                                                    selected.buyoutMinor(), snapshot.scale())
                                            + ")"));
                }
            }
        }
        if (cancelBtn != null) {
            cancelBtn.visible = showDetailOwn;
            cancelBtn.active = showDetailOwn && selected.bidCount() == 0;
        }

        if (postStartInput != null) {
            postStartInput.visible = postMode;
            postStartInput.active = postMode;
            postStartInput.setEditable(postMode);
            if (!postMode && postStartInput.isFocused()) {
                postStartInput.setFocused(false);
                if (getFocused() == postStartInput) {
                    setFocused(null);
                }
            }
        }
        if (postBuyoutInput != null) {
            postBuyoutInput.visible = postMode;
            postBuyoutInput.active = postMode;
            postBuyoutInput.setEditable(postMode);
            if (!postMode && postBuyoutInput.isFocused()) {
                postBuyoutInput.setFocused(false);
                if (getFocused() == postBuyoutInput) {
                    setFocused(null);
                }
            }
        }
        if (postDurationBtn != null) {
            postDurationBtn.visible = postMode;
            postDurationBtn.active = postMode;
            postDurationBtn.setMessage(
                    Component.literal("期間: " + DURATION_PRESETS[postDurationIndex] + "時間"));
        }
        if (postSubmitBtn != null) {
            postSubmitBtn.visible = postMode;
            boolean slotsFull =
                    snapshot.maxPerPlayer() > 0 && snapshot.myActiveCount() >= snapshot.maxPerPlayer();
            postSubmitBtn.active = postMode && !slotsFull;
        }
        if (postBackBtn != null) {
            postBackBtn.visible = postMode;
            postBackBtn.active = postMode;
        }
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(graphics, width, height);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = AuctionClientState.get().snapshot();
            }
            if (layout == null) {
                layout = computeLayout(width, height);
            }
            syncWidgets();
            listingHitboxes.clear();

            // Two independent textured stone containers (4px gap)
            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            // Left Container
            renderLeftHeader(g);
            renderLeftSubbar(g);
            List<Component> hoveredTooltip =
                    AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab())
                            ? renderHistoryWell(g)
                            : renderListingGridWell(g, mouseX, mouseY);
            renderLeftFooterText(g);

            // Right Container
            renderRightHeader(g);
            if (postMode) {
                renderQuickPostBody(g);
            } else {
                renderDetailInspectorBody(g);
            }
            renderNoticeStrip(g);

            // Render widgets after panels so active McCreativeTabButton fuses with Left Container
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            // Subtle highlight accents on active claim / armed buyout buttons
            renderButtonHighlights(g);

            if (hoveredTooltip != null && !hoveredTooltip.isEmpty()) {
                g.setComponentTooltipForNextFrame(font, hoveredTooltip, mouseX, mouseY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguAuctionScreen render failed", t);
            }
        }
    }

    private void renderLeftHeader(GuiGraphicsExtractor g) {
        Rect h = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(
                g, h.x(), h.y(), h.width(), h.height(), McUiPalette.traderAccent("blackmarket"));
        Rect bp = layout.balancePill();
        int maxTitleW = Math.max(40, bp.x() - (h.x() + 9) - 4);
        String title = trim("オークションハウス", maxTitleW);
        int ty = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, title, h.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        McGuiChrome.drawBalancePillWithEmerald(
                g,
                font,
                bp.x(),
                bp.y(),
                bp.width(),
                bp.height(),
                AuctionSnapshot.formatYen(snapshot.balanceMinor(), snapshot.scale()));
    }

    private void renderLeftSubbar(GuiGraphicsExtractor g) {
        if (AuctionSnapshot.TAB_BROWSE.equals(snapshot.tab())) {
            return;
        }
        Rect tb = layout.toolbarRow();
        String info =
                AuctionSnapshot.TAB_MINE.equals(snapshot.tab())
                        ? "自分の出品 (" + snapshot.myActiveCount() + "/" + snapshot.maxPerPlayer() + "枠) · クリックで詳細/取消"
                        : "最近の取引履歴 (" + snapshot.history().size() + "件)";
        g.text(
                font,
                trim(info, tb.width() - 4),
                tb.x() + 2,
                tb.y() + 4,
                McUiPalette.TEXT_TITLE,
                false);
    }

    private List<Component> renderListingGridWell(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect well = layout.mainWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);

        List<ListingView> all = snapshot.listings();
        if (all.isEmpty()) {
            String emptyMsg;
            if (AuctionSnapshot.TAB_MINE.equals(snapshot.tab())) {
                emptyMsg = "自分の出品はありません";
            } else if (!snapshot.query().isBlank()) {
                emptyMsg = "一致する出品がありません";
            } else {
                emptyMsg = "現在出品はありません";
            }
            int cx = well.x() + well.width() / 2;
            int cy = well.y() + well.height() / 2 - 4;
            g.centeredText(font, emptyMsg, cx, cy, McUiPalette.DARK_TEXT_PRIMARY);
            return null;
        }

        int pad = 3;
        int gap = 3;
        int innerW = Math.max(40, well.width() - pad * 2);
        int innerH = Math.max(40, well.height() - pad * 2);
        int tileW = Math.max(32, (innerW - gap * (GRID_COLS - 1)) / GRID_COLS);
        int tileH = Math.max(34, (innerH - gap * (GRID_ROWS - 1)) / GRID_ROWS);
        int totalGridW = tileW * GRID_COLS + gap * (GRID_COLS - 1);
        int startX = well.x() + (well.width() - totalGridW) / 2;
        int startY = well.y() + pad;

        ListingView selected = resolveSelectedListing();
        String selectedId = selected == null ? "" : selected.id();
        List<Component> hoveredTip = null;

        int startIdx = Math.max(0, Math.min(localOffset, Math.max(0, all.size() - 1)));
        int count = Math.min(TILES_PER_VIEW, all.size() - startIdx);
        for (int i = 0; i < count; i++) {
            ListingView listing = all.get(startIdx + i);
            int col = i % GRID_COLS;
            int row = i / GRID_COLS;
            int tx = startX + col * (tileW + gap);
            int ty = startY + row * (tileH + gap);
            Rect cell = new Rect(tx, ty, tileW, tileH);
            listingHitboxes.add(new ListingHitbox(cell, listing));

            boolean isSelected = !postMode && listing.id().equals(selectedId);
            boolean hovered = cell.contains(mouseX, mouseY);

            McGuiChrome.drawDenseSlotTile(g, tx, ty, tileW, tileH, hovered || isSelected, false);
            if (isSelected) {
                g.outline(tx, ty, tileW, tileH, McUiPalette.CREATIVE_TAB_GOLD);
                g.fill(tx + 1, ty + 1, tx + tileW - 1, ty + 2, McUiPalette.TAB_ACTIVE_LIGHT);
            }

            // Centered 18x18 vanilla item slot
            int sx = tx + (tileW - 18) / 2;
            int sy = ty + 3;
            McGuiChrome.drawVanillaItemSlot(g, sx, sy, hovered, false);
            ItemStack stack = resolveItemStack(listing.material(), 1);
            g.item(stack, sx + 1, sy + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, sx, sy, hovered);

            // Count overlay (xN when >1)
            if (listing.amount() > 1) {
                String cnt = "x" + listing.amount();
                int cw = Math.round(font.width(cnt) * 0.66f);
                drawScaledText(
                        g,
                        cnt,
                        sx + 17 - cw,
                        sy + 11,
                        0.66f,
                        McUiPalette.DARK_TEXT_PRIMARY,
                        true);
            }

            // Top-left mini badges (★ aqua enchant, ✦ gold craft affix, ! red cursed)
            renderTileBadges(g, tx + 2, ty + 2, listing);

            // Top-right own listing marker
            if (listing.ownListing()) {
                int ox = tx + tileW - 10;
                g.fill(ox, ty + 2, tx + tileW - 2, ty + 10, McUiPalette.MICRO_TAG_BG);
                drawScaledText(g, "自", ox + 1, ty + 3, 0.62f, McUiPalette.DARK_GREEN, true);
            }

            // Compact price & optional name/buyout fitting cleanly inside tileH
            String mainPrice =
                    AuctionSnapshot.formatCompactPrice(
                            listing.effectivePriceMinor(), snapshot.scale());
            if (tileH >= 52) {
                String locName = localizedDisplayName(listing.material(), listing.displayName(), stack);
                String nameLine = trim(locName, Math.round((tileW - 6) / 0.68f));
                int nw = Math.round(font.width(nameLine) * 0.64f);
                drawScaledText(
                        g,
                        nameLine,
                        tx + Math.max(2, (tileW - nw) / 2),
                        sy + 20,
                        0.64f,
                        McUiPalette.TEXT_PRIMARY,
                        false);
                McGuiChrome.drawMicroPriceTag(
                        g, font, tx + 2, sy + 28, tileW - 4, 11, mainPrice, McUiPalette.DARK_GOLD);
                int botY = sy + 40;
                int botH = Math.max(9, ty + tileH - botY - 2);
                if (listing.hasBuyout()) {
                    String buyTag =
                            "即"
                                    + AuctionSnapshot.formatCompactPrice(
                                            listing.buyoutMinor(), snapshot.scale());
                    McGuiChrome.drawMicroPriceTag(
                            g, font, tx + 2, botY, tileW - 4, botH, buyTag, McUiPalette.DARK_GREEN);
                } else {
                    String rem = AuctionSnapshot.formatRemaining(listing.remainingSec());
                    int rw = Math.round(font.width(rem) * 0.62f);
                    int remCol =
                            listing.remainingSec() <= 300L
                                    ? McUiPalette.TEXT_DANGER
                                    : McUiPalette.TEXT_SECONDARY;
                    drawScaledText(
                            g,
                            rem,
                            tx + Math.max(2, (tileW - rw) / 2),
                            botY + 2,
                            0.62f,
                            remCol,
                            false);
                }
            } else {
                String tag =
                        listing.hasBuyout()
                                ? "即"
                                        + AuctionSnapshot.formatCompactPrice(
                                                listing.buyoutMinor(), snapshot.scale())
                                : mainPrice;
                int tagColor = listing.hasBuyout() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_GOLD;
                int tagH = Math.min(11, Math.max(9, ty + tileH - (sy + 20) - 2));
                McGuiChrome.drawMicroPriceTag(g, font, tx + 2, sy + 20, tileW - 4, tagH, tag, tagColor);
            }

            if (hovered) {
                hoveredTip = buildListingTooltip(listing);
            }
        }
        // Render subtle vanilla recessed empty slots for unused cells in the 4x3 shelf
        for (int i = count; i < TILES_PER_VIEW; i++) {
            int col = i % GRID_COLS;
            int row = i / GRID_COLS;
            int tx = startX + col * (tileW + gap);
            int ty = startY + row * (tileH + gap);
            McGuiChrome.drawInsetWell(g, tx, ty, tileW, tileH, 0xFF7B7B7B);
            int sx = tx + (tileW - 18) / 2;
            int sy = ty + Math.max(3, (tileH - 18) / 2);
            McGuiChrome.drawVanillaItemSlot(g, sx, sy, false, false);
        }
        return hoveredTip;
    }

    private void renderTileBadges(GuiGraphicsExtractor g, int x, int y, ListingView listing) {
        int badgeCount =
                (listing.hasEnchant() ? 1 : 0)
                        + (listing.hasAffix() ? 1 : 0)
                        + (listing.cursed() ? 1 : 0);
        if (badgeCount == 0) {
            return;
        }
        int step = 5;
        int bgW = badgeCount * step + 2;
        g.fill(x, y, x + bgW, y + 8, McUiPalette.MICRO_TAG_BG);
        int bx = x + 1;
        if (listing.hasEnchant()) {
            drawScaledText(g, "★", bx, y + 1, 0.60f, McUiPalette.DARK_AQUA, true);
            bx += step;
        }
        if (listing.hasAffix()) {
            drawScaledText(g, "✦", bx, y + 1, 0.60f, McUiPalette.DARK_GOLD, true);
            bx += step;
        }
        if (listing.cursed()) {
            drawScaledText(g, "!", bx + 1, y + 1, 0.66f, McUiPalette.DARK_CORAL_RED, true);
        }
    }

    private List<Component> renderHistoryWell(GuiGraphicsExtractor g) {
        Rect well = layout.mainWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);

        List<HistoryView> all = snapshot.history();
        if (all.isEmpty()) {
            int cx = well.x() + well.width() / 2;
            int cy = well.y() + well.height() / 2 - 4;
            g.centeredText(font, "取引履歴はまだありません", cx, cy, McUiPalette.DARK_TEXT_PRIMARY);
            return null;
        }

        int pad = 3;
        int gap = 2;
        int innerH = Math.max(36, well.height() - pad * 2);
        int rowH = Math.max(22, (innerH - gap * (HISTORY_ROWS_PER_VIEW - 1)) / HISTORY_ROWS_PER_VIEW);
        int startIdx = Math.max(0, Math.min(localOffset, Math.max(0, all.size() - 1)));
        int count = Math.min(HISTORY_ROWS_PER_VIEW, all.size() - startIdx);

        int y = well.y() + pad;
        for (int i = 0; i < count; i++) {
            if (y + rowH > well.bottom() - 2) {
                break;
            }
            HistoryView h = all.get(startIdx + i);
            int rx = well.x() + pad;
            int rw = well.width() - pad * 2;
            int accent = h.buyout() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TAB_ACTIVE_GOLD;
            McGuiChrome.drawStoneCard(g, rx, y, rw, rowH, false, false, accent);

            ItemStack icon = resolveItemStack(h.material(), 1);
            drawScaledItem(g, icon, rx + 6, y + Math.max(2, (rowH - 14) / 2), 0.85f);

            String priceStr = AuctionSnapshot.formatYen(h.priceMinor(), snapshot.scale());
            String tagStr = h.buyout() ? "[即決]" : "[落札]";
            int priceW = font.width(priceStr);
            int tagW = font.width(tagStr);
            int rightColW = Math.max(priceW, tagW) + 8;

            int textX = rx + 24;
            int maxLeftW = Math.max(30, rw - 24 - rightColW - 4);
            String itemTitle = localizedDisplayName(h.material(), h.displayName(), icon)
                    + (h.amount() > 1 ? " ×" + h.amount() : "");
            g.text(font, trim(itemTitle, maxLeftW), textX, y + 3, McUiPalette.TEXT_PRIMARY, false);
            String parties = h.sellerName() + " → " + h.buyerName();
            g.text(
                    font,
                    trim(parties, maxLeftW),
                    textX,
                    y + Math.min(rowH - 10, 14),
                    McUiPalette.TEXT_SECONDARY,
                    false);

            g.text(font, priceStr, rx + rw - 5 - priceW, y + 3, McUiPalette.TEXT_PRICE_GOLD, false);
            g.text(
                    font,
                    tagStr,
                    rx + rw - 5 - tagW,
                    y + Math.min(rowH - 10, 14),
                    h.buyout() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_ACCENT_BLUE,
                    false);
            y += rowH + gap;
        }
        return null;
    }

    private void renderLeftFooterText(GuiGraphicsExtractor g) {
        if (prevPageBtn == null || nextPageBtn == null) {
            return;
        }
        boolean inHistory = AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab());
        int itemCount = inHistory ? snapshot.history().size() : snapshot.listings().size();
        int perView = inHistory ? HISTORY_ROWS_PER_VIEW : TILES_PER_VIEW;
        int localSubPages = Math.max(1, (itemCount + perView - 1) / perView);
        int localSubIdx = Math.min(localSubPages - 1, localOffset / perView);

        String pageLabel;
        int availW = nextPageBtn.getX() - (prevPageBtn.getX() + prevPageBtn.getWidth()) - 2;
        if (snapshot.totalPages() == 1 && localSubPages > 1) {
            pageLabel =
                    availW >= 46
                            ? "ページ " + (localSubIdx + 1) + "/" + localSubPages
                            : (localSubIdx + 1) + "/" + localSubPages;
        } else if (snapshot.totalPages() > 1 && localSubPages > 1) {
            int curP = snapshot.page() + 1;
            int totP = snapshot.totalPages();
            pageLabel = curP + "-" + (localSubIdx + 1) + "/" + totP;
        } else {
            int curP = snapshot.page() + 1;
            int totP = snapshot.totalPages();
            pageLabel = availW >= 46 ? "ページ " + curP + "/" + totP : curP + "/" + totP;
        }
        float scale = font.width(pageLabel) <= availW ? 1.0f : 0.78f;
        int lw = Math.round(font.width(pageLabel) * scale);
        int cx = prevPageBtn.getX() + prevPageBtn.getWidth() + (availW + 2 - lw) / 2;
        int cy = layout.footerBar().y() + Math.max(2, (layout.footerBar().height() - 8) / 2);
        if (scale >= 0.99f) {
            g.text(font, pageLabel, cx, cy, McUiPalette.TEXT_TITLE, false);
        } else {
            drawScaledText(g, pageLabel, cx, cy + 1, scale, McUiPalette.TEXT_TITLE, false);
        }
    }

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect h = layout.rightHeader();
        int accent = postMode ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TAB_ACTIVE_GOLD;
        McGuiChrome.drawWoodHeaderBar(g, h.x(), h.y(), h.width(), h.height(), accent);
        String title = postMode ? "手持ちを出品" : "詳細・取引";
        String slotBadge = snapshot.myActiveCount() + "/" + snapshot.maxPerPlayer();
        int sw = font.width(slotBadge);
        int maxTitleW = Math.max(30, h.width() - sw - 14);
        int hy = h.y() + Math.max(2, (h.height() - 8) / 2);
        g.text(font, trim(title, maxTitleW), h.x() + 9, hy, McUiPalette.WOOD_HEADER_TEXT, true);
        g.text(font, slotBadge, h.right() - 5 - sw, hy, McUiPalette.DARK_GOLD, true);
    }

    private void renderDetailInspectorBody(GuiGraphicsExtractor g) {
        Rect rb = layout.rightBody();
        ListingView sel = resolveSelectedListing();
        if (sel == null) {
            McGuiChrome.drawParchmentSpeechBox(
                    g, rb.x(), rb.y(), rb.width(), rb.height(), 0, false, false);
            String[] lines =
                    AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab())
                            ? new String[] {
                                "取引履歴を表示中", "", "「出品一覧」タブで", "入札・即決できます"
                            }
                            : new String[] {
                                "左の一覧から商品を", "選ぶと詳細・入札が", "ここに表示されます", "", "下の「+ 出品」から", "手持ちを出品可能"
                            };
            int pw = Math.max(40, rb.width() - 10);
            int y = rb.y() + Math.max(12, (rb.height() - lines.length * 13) / 2);
            for (String line : lines) {
                if (!line.isEmpty()) {
                    String trimmed = trim(line, pw);
                    int lw = font.width(trimmed);
                    g.text(
                            font,
                            trimmed,
                            rb.x() + Math.max(5, (rb.width() - lw) / 2),
                            y,
                            McUiPalette.PARCHMENT_TEXT,
                            false);
                }
                y += 13;
            }
            return;
        }

        // 1) Recessed preview stage with 2x ItemStack icon & crisp 1.0x Japanese text
        int stageH = 44;
        McGuiChrome.drawStageWell(g, rb.x(), rb.y(), rb.width(), stageH);
        ItemStack previewStack = resolveItemStack(sel.material(), 1);
        drawScaledItem(g, previewStack, rb.x() + 6, rb.y() + 6, 2.0f);

        int tx = rb.x() + 42;
        int tw = Math.max(36, rb.width() - 46);
        String name = localizedDisplayName(sel.material(), sel.displayName(), previewStack)
                + (sel.amount() > 1 ? " ×" + sel.amount() : "");
        g.text(font, trim(name, tw), tx, rb.y() + 5, McUiPalette.DARK_TEXT_PRIMARY, true);
        String meta = "#" + sel.shortId() + " " + sel.sellerName();
        g.text(font, trim(meta, tw), tx, rb.y() + 17, McUiPalette.DARK_TEXT_MUTED, true);
        String rem = "残" + AuctionSnapshot.formatRemaining(sel.remainingSec())
                + " [" + AuctionSnapshot.categoryLabel(sel.category()) + "]";
        int remCol =
                sel.remainingSec() <= 300L ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_GOLD;
        g.text(font, trim(rem, tw), tx, rb.y() + 29, remCol, true);

        // 2) Parchment info card (all text crisp 1.0x, shadow=false)
        int cardY = rb.y() + stageH + 4;
        int ctrlTop = rb.bottom() - 45;
        int cardH = Math.max(46, ctrlTop - cardY);
        McGuiChrome.drawParchmentSpeechBox(g, rb.x(), cardY, rb.width(), cardH, 0, false, false);

        g.enableScissor(rb.x() + 3, cardY + 3, rb.right() - 3, cardY + cardH - 3);
        try {
            int px = rb.x() + 5;
            int pw = Math.max(30, rb.width() - 10);
            int py = cardY + 5;
            int lineStep = 12;
            boolean hadSpecial = false;
            if (sel.hasEnchant()) {
                g.text(font, trim("★ " + sel.enchantSummary(), pw), px, py, McUiPalette.TEXT_ACCENT_BLUE, false);
                py += lineStep;
                hadSpecial = true;
            }
            if (sel.hasAffix()) {
                g.text(font, trim("✦ " + sel.affixSummary(), pw), px, py, McUiPalette.TEXT_PRICE_GOLD, false);
                py += lineStep;
                hadSpecial = true;
            }
            if (sel.cursed()) {
                g.text(font, trim("! 呪い付与あり", pw), px, py, McUiPalette.TEXT_DANGER, false);
                py += lineStep;
                hadSpecial = true;
            }
            if (hadSpecial) {
                McGuiChrome.drawDividerHorizontal(g, px, py, pw);
                py += 4;
            }

            String curLabel =
                    (sel.bidCount() > 0 ? "現在 " : "開始 ")
                            + AuctionSnapshot.formatYen(
                                    sel.effectivePriceMinor(), snapshot.scale());
            g.text(font, trim(curLabel, pw), px, py, McUiPalette.TEXT_PRICE_GOLD, false);
            py += lineStep;

            String bidder =
                    sel.bidCount() > 0 && !sel.highestBidderName().isBlank()
                            ? sel.highestBidderName()
                            : "なし";
            g.text(
                    font,
                    trim("入札 " + bidder + " (" + sel.bidCount() + "回)", pw),
                    px,
                    py,
                    McUiPalette.PARCHMENT_TEXT,
                    false);
            py += lineStep;

            g.text(
                    font,
                    trim(
                            "最低 "
                                    + AuctionSnapshot.formatYen(
                                            sel.minNextBidMinor(), snapshot.scale()),
                            pw),
                    px,
                    py,
                    McUiPalette.TEXT_SECONDARY,
                    false);
            py += lineStep;

            String buyText =
                    sel.hasBuyout()
                            ? "即決 "
                                    + AuctionSnapshot.formatYen(sel.buyoutMinor(), snapshot.scale())
                            : "即決 なし";
            g.text(
                    font,
                    trim(buyText, pw),
                    px,
                    py,
                    sel.hasBuyout() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY,
                    false);
        } finally {
            g.disableScissor();
        }

        // Hint under disabled cancel button when own listing already has bids
        if (sel.ownListing() && sel.bidCount() > 0 && cancelBtn != null) {
            String note = trim("入札済のため取消不可", rb.width() - 4);
            int nw = font.width(note);
            g.text(
                    font,
                    note,
                    rb.x() + Math.max(2, (rb.width() - nw) / 2),
                    cancelBtn.getY() + cancelBtn.getHeight() + 4,
                    McUiPalette.TEXT_SECONDARY,
                    false);
        }
    }

    private void renderQuickPostBody(GuiGraphicsExtractor g) {
        Rect rb = layout.rightBody();
        boolean compactPost = rb.height() < 194;
        int boxH = compactPost ? 38 : 53;
        McGuiChrome.drawParchmentSpeechBox(g, rb.x(), rb.y(), rb.width(), boxH, 0, false, false);

        ItemStack held =
                (minecraft != null && minecraft.player != null)
                        ? minecraft.player.getMainHandItem()
                        : ItemStack.EMPTY;
        int px = rb.x() + 5;
        int pw = Math.max(30, rb.width() - 10);
        if (compactPost) {
            if (!held.isEmpty()) {
                g.item(held, px, rb.y() + 3);
                String heldLabel = held.getHoverName().getString()
                        + (held.getCount() > 1 ? " ×" + held.getCount() : "");
                g.text(font, trim(heldLabel, pw - 19), px + 19, rb.y() + 7, McUiPalette.TEXT_ACCENT_BLUE, false);
            } else {
                g.text(font, trim("手持ちアイテムなし", pw), px, rb.y() + 7, McUiPalette.TEXT_DANGER, false);
            }
            String summary = "税" + snapshot.taxPercent() + "% 枠" + snapshot.myActiveCount() + "/" + snapshot.maxPerPlayer();
            g.text(font, trim(summary, pw), px, rb.y() + 24, McUiPalette.TEXT_PRICE_GOLD, false);
        } else {
            g.text(font, trim("手持ちアイテムを出品", pw), px, rb.y() + 4, McUiPalette.PARCHMENT_TEXT, false);
            if (!held.isEmpty()) {
                g.item(held, px, rb.y() + 16);
                String heldLabel = held.getHoverName().getString()
                        + (held.getCount() > 1 ? " ×" + held.getCount() : "");
                g.text(font, trim(heldLabel, pw - 19), px + 19, rb.y() + 20, McUiPalette.TEXT_ACCENT_BLUE, false);
            } else {
                g.text(font, trim("アイテムを手に持つ", pw), px, rb.y() + 20, McUiPalette.TEXT_DANGER, false);
            }
            boolean slotsFull =
                    snapshot.maxPerPlayer() > 0 && snapshot.myActiveCount() >= snapshot.maxPerPlayer();
            String info =
                    "税" + snapshot.taxPercent() + "% / 枠 "
                            + snapshot.myActiveCount() + "/" + snapshot.maxPerPlayer()
                            + (slotsFull ? "(満)" : "");
            g.text(
                    font,
                    trim(info, pw),
                    px,
                    rb.y() + 38,
                    slotsFull ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRICE_GOLD,
                    false);
        }

        // Crisp 1.0x labels above quick post inputs
        int lblStartY = compactPost ? rb.y() + 41 : rb.y() + 56;
        int lblBuyoutY = compactPost ? rb.y() + 67 : rb.y() + 86;
        int lblDurY = compactPost ? rb.y() + 93 : rb.y() + 116;
        g.text(font, "開始価格 (コイン)", rb.x() + 1, lblStartY, McUiPalette.TEXT_PRIMARY, false);
        g.text(font, "即決価格 (任意)", rb.x() + 1, lblBuyoutY, McUiPalette.TEXT_PRIMARY, false);
        g.text(font, "出品期間", rb.x() + 1, lblDurY, McUiPalette.TEXT_PRIMARY, false);
    }

    private void renderNoticeStrip(GuiGraphicsExtractor g) {
        Rect ns = layout.noticeStrip();
        McGuiChrome.drawDarkCounter(g, ns.x(), ns.y(), ns.width(), ns.height());
        String msg;
        int col;
        if (!localFeedback.isBlank()) {
            msg = localFeedback;
            col = localFeedbackError ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_YELLOW;
        } else if (!snapshot.notice().isBlank()) {
            msg = snapshot.notice();
            col = McUiPalette.DARK_YELLOW;
        } else if (snapshot.liveAuctionActive() && !snapshot.liveAuctionSummary().isBlank()) {
            msg = "開催中: " + snapshot.liveAuctionSummary();
            col = McUiPalette.DARK_GOLD;
        } else {
            msg = "手数料 " + snapshot.taxPercent() + "%｜枠 " + snapshot.myActiveCount() + "/" + snapshot.maxPerPlayer();
            col = McUiPalette.DARK_TEXT_MUTED;
        }
        g.text(
                font,
                trim(msg, ns.width() - 8),
                ns.x() + 4,
                ns.y() + Math.max(1, (ns.height() - 8) / 2),
                col,
                true);
    }

    private void renderButtonHighlights(GuiGraphicsExtractor g) {
        if (claimBtn != null && claimBtn.visible && snapshot.pendingCount() > 0) {
            g.outline(
                    claimBtn.getX() - 1,
                    claimBtn.getY() - 1,
                    claimBtn.getWidth() + 2,
                    claimBtn.getHeight() + 2,
                    McUiPalette.CREATIVE_TAB_GOLD);
        }
        if (togglePostBtn != null && togglePostBtn.visible && postMode) {
            g.fill(
                    togglePostBtn.getX() + 1,
                    togglePostBtn.getY() + togglePostBtn.getHeight() - 2,
                    togglePostBtn.getX() + togglePostBtn.getWidth() - 1,
                    togglePostBtn.getY() + togglePostBtn.getHeight(),
                    McUiPalette.TAB_ACTIVE_GOLD);
        }
        ListingView sel = postMode ? null : resolveSelectedListing();
        if (buyoutBtn != null
                && buyoutBtn.visible
                && sel != null
                && AuctionClientState.get().isBuyoutArmed(sel.id(), System.currentTimeMillis())) {
            g.outline(
                    buyoutBtn.getX() - 1,
                    buyoutBtn.getY() - 1,
                    buyoutBtn.getWidth() + 2,
                    buyoutBtn.getHeight() + 2,
                    McUiPalette.DARK_CORAL_RED);
        }
    }

    private List<Component> buildListingTooltip(ListingView l) {
        List<Component> tip = new ArrayList<>();
        String title = l.displayName() + (l.amount() > 1 ? " x" + l.amount() : "");
        tip.add(Component.literal(title).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        tip.add(
                Component.literal(
                                "#" + l.shortId() + " [" + AuctionSnapshot.categoryLabel(l.category()) + "]")
                        .withStyle(ChatFormatting.DARK_GRAY));
        if (l.hasEnchant()) {
            tip.add(Component.literal("★ エンチャント: " + l.enchantSummary()).withStyle(ChatFormatting.AQUA));
        }
        if (l.hasAffix()) {
            tip.add(Component.literal("✦ クラフト特性: " + l.affixSummary()).withStyle(ChatFormatting.GOLD));
        }
        if (l.cursed()) {
            tip.add(Component.literal("! 呪い付与あり（即決時は再確認）").withStyle(ChatFormatting.RED));
        }
        tip.add(
                Component.literal("出品者: " + l.sellerName() + (l.ownListing() ? " (あなた)" : ""))
                        .withStyle(ChatFormatting.GRAY));
        tip.add(
                Component.literal(
                                "現在額: "
                                        + AuctionSnapshot.formatYen(
                                                l.effectivePriceMinor(), snapshot.scale())
                                        + " (入札 "
                                        + l.bidCount()
                                        + "回)")
                        .withStyle(ChatFormatting.YELLOW));
        if (l.bidCount() > 0 && !l.highestBidderName().isBlank()) {
            tip.add(Component.literal("最高入札者: " + l.highestBidderName()).withStyle(ChatFormatting.WHITE));
        }
        if (l.hasBuyout()) {
            tip.add(
                    Component.literal(
                                    "即決額: "
                                            + AuctionSnapshot.formatYen(
                                                    l.buyoutMinor(), snapshot.scale()))
                            .withStyle(ChatFormatting.GREEN));
        }
        tip.add(
                Component.literal("残り時間: " + AuctionSnapshot.formatRemaining(l.remainingSec()))
                        .withStyle(l.remainingSec() <= 300L ? ChatFormatting.RED : ChatFormatting.GRAY));
        return tip;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        for (ListingHitbox hb : listingHitboxes) {
            if (hb.rect().contains(mx, my)) {
                selectListing(hb.listing());
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null && layout.mainWell().contains(mouseX, mouseY)) {
            if (scrollY < 0) {
                stepPage(1);
                return true;
            }
            if (scrollY > 0) {
                stepPage(-1);
                return true;
            }
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_F8) {
            AuctionNetworking.classic();
            return true;
        }
        boolean isEnter = key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER;
        if (searchInput != null && searchInput.visible && searchInput.isFocused()) {
            if (isEnter) {
                submitSearch();
                return true;
            }
            return searchInput.keyPressed(event) || super.keyPressed(event);
        }
        if (bidInput != null && bidInput.visible && bidInput.isFocused()) {
            if (isEnter) {
                submitBid();
                return true;
            }
            return bidInput.keyPressed(event) || super.keyPressed(event);
        }
        if (postStartInput != null && postStartInput.visible && postStartInput.isFocused()) {
            return postStartInput.keyPressed(event) || super.keyPressed(event);
        }
        if (postBuyoutInput != null && postBuyoutInput.visible && postBuyoutInput.isFocused()) {
            return postBuyoutInput.keyPressed(event) || super.keyPressed(event);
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

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== Actions ========================

    private void switchTab(String tab) {
        jumpToLastSubPageOnLoad = false;
        localOffset = 0;
        localFeedback = "";
        localFeedbackError = false;
        AuctionClientState.get().clearBuyoutArm();
        AuctionNetworking.tab(tab);
    }

    private void selectListing(ListingView listing) {
        if (listing == null) {
            return;
        }
        postMode = false;
        localFeedback = "";
        localFeedbackError = false;
        AuctionClientState.get().selectListing(listing.id());
        setFocused(null);
        if (bidInput != null && !listing.ownListing()) {
            bidInput.setValue(AuctionSnapshot.formatCoins(listing.minNextBidMinor(), snapshot.scale()));
            lastSyncedBidListingId = listing.id();
            lastSyncedMinBid = listing.minNextBidMinor();
        }
        syncWidgets();
    }

    private void submitSearch() {
        String q = searchInput == null ? "" : searchInput.getValue().trim();
        jumpToLastSubPageOnLoad = false;
        localOffset = 0;
        localFeedback = "";
        localFeedbackError = false;
        AuctionNetworking.search(q);
    }

    private void stepPage(int delta) {
        if (snapshot == null) {
            return;
        }
        boolean inHistory = AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab());
        int itemCount = inHistory ? snapshot.history().size() : snapshot.listings().size();
        int perView = inHistory ? HISTORY_ROWS_PER_VIEW : TILES_PER_VIEW;
        if (delta > 0) {
            if (localOffset + perView < itemCount) {
                localOffset += perView;
                syncWidgets();
            } else if (snapshot.page() + 1 < snapshot.totalPages()) {
                jumpToLastSubPageOnLoad = false;
                localOffset = 0;
                AuctionNetworking.page(snapshot.page() + 1);
            }
        } else if (delta < 0) {
            if (localOffset > 0) {
                localOffset = Math.max(0, localOffset - perView);
                syncWidgets();
            } else if (snapshot.page() > 0) {
                jumpToLastSubPageOnLoad = true;
                localOffset = 0;
                AuctionNetworking.page(snapshot.page() - 1);
            }
        }
    }

    private void submitBid() {
        ListingView sel = resolveSelectedListing();
        if (sel == null || sel.ownListing()) {
            return;
        }
        long minor =
                AuctionSnapshot.parseCoinsToMinor(
                        bidInput == null ? "" : bidInput.getValue(), snapshot.scale());
        if (minor <= 0L) {
            setLocalFeedback("正の数値で入札額を入力してください", true);
            return;
        }
        if (minor < sel.minNextBidMinor()) {
            setLocalFeedback(
                    "最低入札額 "
                            + AuctionSnapshot.formatYen(sel.minNextBidMinor(), snapshot.scale())
                            + " 以上が必要です",
                    true);
            return;
        }
        localFeedback = "";
        localFeedbackError = false;
        AuctionClientState.get().clearBuyoutArm();
        AuctionNetworking.bid(sel.id(), minor);
    }

    private void submitBuyout() {
        ListingView sel = resolveSelectedListing();
        if (sel == null || sel.ownListing() || !sel.hasBuyout()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (AuctionClientState.needsBuyoutConfirm(sel)
                && !AuctionClientState.get().isBuyoutArmed(sel.id(), now)) {
            AuctionClientState.get().selectListing(sel.id());
            AuctionClientState.get().armBuyout(sel.id(), now);
            setLocalFeedback(
                    sel.cursed()
                            ? "呪い付与! 8秒以内に再クリックで即決"
                            : "高額即決! 8秒以内に再クリックで確定",
                    false);
            syncWidgets();
            return;
        }
        AuctionClientState.get().clearBuyoutArm();
        localFeedback = "";
        localFeedbackError = false;
        AuctionNetworking.buyNow(sel.id());
    }

    private void submitCancel() {
        ListingView sel = resolveSelectedListing();
        if (sel == null || !sel.ownListing() || sel.bidCount() > 0) {
            return;
        }
        localFeedback = "";
        localFeedbackError = false;
        AuctionNetworking.cancel(sel.id());
    }

    private void submitPost() {
        long startMinor =
                AuctionSnapshot.parseCoinsToMinor(
                        postStartInput == null ? "" : postStartInput.getValue(), snapshot.scale());
        if (startMinor <= 0L) {
            setLocalFeedback("開始価格は正の数値で入力してください", true);
            return;
        }
        String rawBuyout = postBuyoutInput == null ? "" : postBuyoutInput.getValue().trim();
        long buyoutMinor = 0L;
        if (!rawBuyout.isEmpty()) {
            buyoutMinor = AuctionSnapshot.parseCoinsToMinor(rawBuyout, snapshot.scale());
            if (buyoutMinor <= startMinor) {
                setLocalFeedback("即決は開始価格より高く設定してください", true);
                return;
            }
        }
        int hours = DURATION_PRESETS[postDurationIndex];
        if (AuctionNetworking.post(startMinor, buyoutMinor, hours)) {
            if (postStartInput != null) {
                postStartInput.setValue("");
            }
            if (postBuyoutInput != null) {
                postBuyoutInput.setValue("");
            }
            postMode = false;
            localFeedback = "";
            localFeedbackError = false;
            syncWidgets();
        } else {
            setLocalFeedback("出品送信に失敗しました", true);
        }
    }

    private void notifyServerCloseOnce() {
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            AuctionNetworking.close();
        }
    }

    private ListingView resolveSelectedListing() {
        if (snapshot == null
                || AuctionSnapshot.TAB_HISTORY.equals(snapshot.tab())
                || snapshot.listings().isEmpty()) {
            return null;
        }
        String selId = AuctionClientState.get().selectedListingId();
        if (selId == null || selId.isEmpty()) {
            return null;
        }
        return snapshot.findListing(selId);
    }

    private void setLocalFeedback(String msg, boolean error) {
        this.localFeedback = msg == null ? "" : msg;
        this.localFeedbackError = error;
    }

    // ======================== clientBot Test Hooks ========================

    public void selectTabForTest(String tab) {
        switchTab(tab);
    }

    public void selectFirstListingForTest() {
        if (snapshot != null && !snapshot.listings().isEmpty()) {
            selectListing(snapshot.listings().get(0));
        }
    }

    public void setPostModeForTest(boolean postMode) {
        this.postMode = postMode;
        this.localFeedback = "";
        this.localFeedbackError = false;
        syncWidgets();
    }

    // ======================== Layout & Rendering Helpers ========================

    private static Layout computeLayout(int screenW, int screenH) {
        int sw = Math.max(300, screenW);
        int sh = Math.max(200, screenH);
        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? 18 : 15;

        int panelW = Math.min(MAX_PANEL_W, Math.max(288, sw - outerPadX * 2));
        int availPanelH = Math.max(176, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_H, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        int leftW = clamp(panelW * 62 / 100, 176, 274);
        int rightW = Math.max(108, panelW - leftW - PANEL_GAP);
        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar =
                new Rect(
                        leftPane.x() + 4,
                        leftPane.y() - tabH,
                        Math.max(120, leftPane.width() - 8),
                        tabH);

        // Left internal stack
        int lx = leftPane.x() + INNER_PAD;
        int lw = Math.max(60, leftPane.width() - INNER_PAD * 2);
        int ly = leftPane.y() + INNER_PAD;
        Rect leftHeader = new Rect(lx, ly, lw, 18);
        int pillW = clamp(lw * 34 / 100, 62, 92);
        Rect balancePill = new Rect(leftHeader.right() - pillW - 3, leftHeader.y() + 2, pillW, 14);
        Rect toolbarRow = new Rect(lx, leftHeader.bottom() + 3, lw, 16);
        int footerH = 16;
        int footerY = leftPane.bottom() - INNER_PAD - footerH;
        Rect footerBar = new Rect(lx, footerY, lw, footerH);
        int wellY = toolbarRow.bottom() + 3;
        int wellH = Math.max(48, footerY - 4 - wellY);
        Rect mainWell = new Rect(lx, wellY, lw, wellH);

        // Right internal stack
        int rx = rightPane.x() + INNER_PAD;
        int rw = Math.max(60, rightPane.width() - INNER_PAD * 2);
        int ry = rightPane.y() + INNER_PAD;
        Rect rightHeader = new Rect(rx, ry, rw, 18);
        int noticeH = 16;
        int noticeY = rightPane.bottom() - INNER_PAD - noticeH;
        Rect noticeStrip = new Rect(rx, noticeY, rw, noticeH);
        int bodyY = rightHeader.bottom() + 3;
        int bodyH = Math.max(64, noticeY - 4 - bodyY);
        Rect rightBody = new Rect(rx, bodyY, rw, bodyH);

        return new Layout(
                leftPane,
                rightPane,
                tabBar,
                leftHeader,
                balancePill,
                toolbarRow,
                mainWell,
                footerBar,
                rightHeader,
                rightBody,
                noticeStrip);
    }

    private static String localizedDisplayName(String material, String displayName, ItemStack stack) {
        String fallback = stack != null && !stack.isEmpty() ? stack.getHoverName().getString() : "";
        if (displayName == null || displayName.isBlank()) {
            return fallback;
        }
        String clean = displayName.trim();
        if (material != null && !material.isBlank() && !fallback.isEmpty()) {
            String expectedEn = material.trim().replace('_', ' ').toLowerCase(Locale.ROOT);
            if (clean.toLowerCase(Locale.ROOT).equals(expectedEn)) {
                return fallback;
            }
        }
        return clean;
    }

    private void drawScaledText(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            float scale,
            int color,
            boolean shadow) {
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

    private static void drawScaledItem(
            GuiGraphicsExtractor g, ItemStack stack, int x, int y, float scale) {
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

    private static ItemStack resolveItemStack(String material, int amount) {
        int count = Math.max(1, Math.min(99, amount));
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.PAPER, count);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id =
                norm.contains(":")
                        ? Identifier.tryParse(norm)
                        : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.PAPER, count);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.PAPER);
        if (item == Items.AIR) {
            item = Items.PAPER;
        }
        return new ItemStack(item, count);
    }

    private static int clamp(int val, int min, int max) {
        return max < min ? min : Math.max(min, Math.min(max, val));
    }
}

package dev.fugu.companion.fabric.client.fishing;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.fishing.FishingClientState;
import dev.fugu.companion.client.fishing.FishingCustomModels;
import dev.fugu.companion.client.fishing.FishingLayoutMath;
import dev.fugu.companion.client.fishing.FishingLayoutMath.Layout;
import dev.fugu.companion.client.fishing.FishingLayoutMath.Rect;
import dev.fugu.companion.client.fishing.FishingSnapshot;
import dev.fugu.companion.client.fishing.FishingSnapshot.DexEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.DisplayEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.InventoryFishEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.MilestoneEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.ShopItemEntry;
import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyState;
import dev.fugu.companion.client.fishing.FishingSnapshot.TourneyTopEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C Minecraft-native 2-container stone terminal for {@code FuguFishing} ({@code 442x256}),
 * presenting the angler dock on the left and 6 top-attached tabs (図鑑 / 売却 / お店 / 記録 /
 * 大会 / 水槽) on the right.
 */
public final class FishingTerminalScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int HEADER_ACCENT_TEAL = 0xFF247870;
    private static final int HEADER_ACCENT_BLUE = 0xFF3E618C;
    private static final long ACTION_DEBOUNCE_MS = 200L;

    private final Screen parent;
    private FishingSnapshot snapshot;
    private Layout layout;
    private int dexPage;
    private int marketPage;
    private int shopPage;
    private int recordsPage;
    private String localFeedback = "";
    private String localFeedbackTone = FishingSnapshot.TONE_INFO;
    private boolean closeNotified;
    private boolean serverInitiatedClose;
    private boolean transitioningOut;
    private boolean renderWarned;
    private long lastActionClickMs;
    private Integer testHoveredDexIdx;

    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<TooltipBox> hoverTooltips = new ArrayList<>();

    private final McCreativeTabButton[] tabButtons =
            new McCreativeTabButton[FishingLayoutMath.TAB_COUNT];
    private FishingStoneButton minigameToggleBtn;
    private FishingStoneButton classicUiBtn;
    private McLightDisabledButton prevBtn;
    private McLightDisabledButton nextBtn;
    private FishingStoneButton primaryActionBtn;

    private record ClickBox(Rect rect, Runnable onClick) {}

    private record TooltipBox(Rect rect, List<Component> lines) {}

    public FishingTerminalScreen(Screen parent) {
        super(Component.literal("ふぐ釣り手帳"));
        this.parent = parent;
        this.snapshot = FishingClientState.get().snapshot();
    }

    public void onSnapshotUpdated(FishingSnapshot updated) {
        if (updated == null) {
            return;
        }
        String prevFilter = snapshot == null ? "" : snapshot.rarityFilter();
        this.snapshot = updated;
        if (updated.open()) {
            this.transitioningOut = false;
        }
        if (!updated.rarityFilter().equals(prevFilter)) {
            this.dexPage = 0;
        }
        if (!updated.notice().isBlank()) {
            this.localFeedback = "";
            this.localFeedbackTone = FishingSnapshot.TONE_INFO;
        }
        clampPages();
        syncWidgets();
    }

    public void markClosedByServer() {
        this.serverInitiatedClose = true;
        this.closeNotified = true;
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || !FishingClientState.get().hasSnapshot()) {
            snapshot = FishingClientState.get().snapshot();
        }
        layout = FishingLayoutMath.compute(width, height);
        transitioningOut = false;

        BackToMenuButtonMath.Rect backToMenuRect =
                BackToMenuButtonMath.aboveContainer(
                        width, height, layout.leftPane().x(), layout.leftPane().y(), layout.leftPane().width(), 18);
        if (!backToMenuRect.isEmpty()) {
            addRenderableWidget(
                    HubBackButtons.create(
                            this,
                            backToMenuRect,
                            "fishing",
                            () -> {
                                transitioningOut = true;
                                notifyServerCloseOnce();
                            }));
        }

        for (int i = 0; i < FishingLayoutMath.TAB_COUNT; i++) {
            Rect tr = layout.tabRect(i);
            final String tabId = FishingLayoutMath.tabId(i);
            tabButtons[i] =
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    tr.x(),
                                    tr.y(),
                                    tr.width(),
                                    tr.height(),
                                    Component.literal(FishingLayoutMath.tabLabel(i)),
                                    b -> switchTab(tabId),
                                    () -> tabId.equals(snapshot.tab())));
        }

        Rect mgRect = layout.minigameToggleBtn();
        minigameToggleBtn =
                addRenderableWidget(
                        new FishingStoneButton(
                                mgRect.x(),
                                mgRect.y(),
                                mgRect.width(),
                                mgRect.height(),
                                Component.literal("ミニ: ON"),
                                b -> onToggleMinigame(),
                                this::minigameTooltip));

        Rect clRect = layout.classicUiBtn();
        classicUiBtn =
                addRenderableWidget(
                        new FishingStoneButton(
                                clRect.x(),
                                clRect.y(),
                                clRect.width(),
                                clRect.height(),
                                Component.literal("旧GUI"),
                                b -> onOpenClassic(),
                                () -> List.of(
                                        Component.literal("バニラ54枠チェストGUI（/fish classic）へ切替")
                                                .withStyle(ChatFormatting.GOLD))));

        Rect pr = layout.prevBtn();
        prevBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                pr.x(), pr.y(), pr.width(), pr.height(), Component.literal("< 前"), b -> stepPage(-1)));

        Rect nr = layout.nextBtn();
        nextBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                nr.x(), nr.y(), nr.width(), nr.height(), Component.literal("次 >"), b -> stepPage(1)));

        Rect pa = layout.primaryActionBtn();
        primaryActionBtn =
                addRenderableWidget(
                        new FishingStoneButton(
                                pa.x(),
                                pa.y(),
                                pa.width(),
                                pa.height(),
                                Component.literal("更新"),
                                b -> onPrimaryAction(),
                                this::primaryActionTooltip));

        clampPages();
        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        clampPages();
        for (McCreativeTabButton btn : tabButtons) {
            if (btn != null) {
                btn.active = !transitioningOut;
            }
        }
        if (minigameToggleBtn != null) {
            minigameToggleBtn.setMessage(
                    Component.literal(snapshot.minigameEnabled() ? "ミニ: ON" : "ミニ: OFF"));
            minigameToggleBtn.active = !transitioningOut;
        }
        if (classicUiBtn != null) {
            classicUiBtn.active = !transitioningOut;
        }

        boolean showPager = showPagerControls();
        int curPage = currentPage();
        int totalPages = totalPages();
        if (prevBtn != null) {
            prevBtn.visible = showPager;
            prevBtn.active = showPager && !transitioningOut && curPage > 0;
        }
        if (nextBtn != null) {
            nextBtn.visible = showPager;
            nextBtn.active = showPager && !transitioningOut && curPage + 1 < totalPages;
        }

        if (primaryActionBtn != null) {
            String tab = snapshot.tab();
            switch (tab) {
                case FishingSnapshot.TAB_DEX -> {
                    MilestoneEntry claimable = firstClaimableMilestone();
                    if (claimable != null) {
                        primaryActionBtn.setMessage(
                                Component.literal("受取 +¥" + formatMilestoneCompact(claimable.rewardMinor())));
                    } else {
                        primaryActionBtn.setMessage(Component.literal("図鑑を更新"));
                    }
                    primaryActionBtn.active = !transitioningOut;
                }
                case FishingSnapshot.TAB_MARKET -> {
                    long remain = Math.max(0L, snapshot.dailyLimitMinor() - snapshot.dailySoldMinor());
                    primaryActionBtn.setMessage(Component.literal("全魚まとめて売却"));
                    primaryActionBtn.active =
                            !transitioningOut && !snapshot.inventoryFish().isEmpty() && remain > 0L;
                }
                case FishingSnapshot.TAB_TOURNEY -> {
                    boolean active = snapshot.tourney().active();
                    primaryActionBtn.setMessage(Component.literal(active ? "状況を更新" : "大会に投票"));
                    primaryActionBtn.active = !transitioningOut;
                }
                case FishingSnapshot.TAB_SHOP -> {
                    primaryActionBtn.setMessage(Component.literal("品揃えを更新"));
                    primaryActionBtn.active = !transitioningOut;
                }
                case FishingSnapshot.TAB_RECORDS -> {
                    primaryActionBtn.setMessage(Component.literal("記録を更新"));
                    primaryActionBtn.active = !transitioningOut;
                }
                default -> {
                    primaryActionBtn.setMessage(Component.literal("一覧を更新"));
                    primaryActionBtn.active = !transitioningOut;
                }
            }
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = FishingClientState.get().snapshot();
            }
            if (layout == null) {
                layout = FishingLayoutMath.compute(width, height);
                syncWidgets();
            }
            clickBoxes.clear();
            hoverTooltips.clear();

            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            renderLeftDock(g);
            renderRightHeader(g);
            renderNoticeBar(g);

            Rect cw = layout.rightContentWell();
            McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.WELL_BG);

            switch (snapshot.tab()) {
                case FishingSnapshot.TAB_MARKET -> renderMarketTab(g, mouseX, mouseY);
                case FishingSnapshot.TAB_SHOP -> renderShopTab(g, mouseX, mouseY);
                case FishingSnapshot.TAB_RECORDS -> renderRecordsTab(g, mouseX, mouseY);
                case FishingSnapshot.TAB_TOURNEY -> renderTourneyTab(g, mouseX, mouseY);
                case FishingSnapshot.TAB_TANKS -> renderTanksTab(g, mouseX, mouseY);
                default -> renderDexTab(g, mouseX, mouseY);
            }

            renderPageIndicator(g);

            super.extractRenderState(g, mouseX, mouseY, partialTick);

            List<Component> activeTooltip = findHoveredWidgetTooltip(mouseX, mouseY);
            if (activeTooltip == null) {
                activeTooltip = findCustomTooltip(mouseX, mouseY);
            }
            if (activeTooltip != null && !activeTooltip.isEmpty()) {
                int tipX = mouseX;
                int tipY = mouseY;
                if (testHoveredDexIdx != null && FishingSnapshot.TAB_DEX.equals(snapshot.tab())) {
                    List<Rect> grid = layout.dexSlotGrid();
                    int idx = Math.max(0, Math.min(grid.size() - 1, testHoveredDexIdx));
                    tipX = grid.get(idx).x() + 14;
                    tipY = grid.get(idx).y() + 14;
                }
                g.setComponentTooltipForNextFrame(font, activeTooltip, tipX, tipY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FishingTerminalScreen render failed", t);
            }
        }
    }

    // ======================== Left Dock ========================

    private void renderLeftDock(GuiGraphicsExtractor g) {
        Rect lh = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(g, lh.x(), lh.y(), lh.width(), lh.height(), HEADER_ACCENT_TEAL);
        int ty = lh.y() + Math.max(2, (lh.height() - 8) / 2);
        g.text(
                font,
                trim("ふぐ釣り手帳", Math.max(24, lh.width() - 14)),
                lh.x() + 9,
                ty,
                McUiPalette.WOOD_HEADER_TEXT,
                true);

        Rect bp = layout.balancePill();
        McGuiChrome.drawBalancePillWithEmerald(
                g, font, bp.x(), bp.y(), bp.width(), bp.height(), "¥" + formatComma(snapshot.balanceMinor()));

        renderStatusArea(g);
        renderSelectedPreviewCard(g);
    }

    private void renderStatusArea(GuiGraphicsExtractor g) {
        Rect sa = layout.statusArea();
        McGuiChrome.drawParchmentSpeechBox(
                g, sa.x(), sa.y(), sa.width(), sa.height(), sa.x() + 10, false, false);
        int sx = sa.x() + 5;
        int sw = Math.max(30, sa.width() - 10);
        int y = sa.y() + 4;

        int totalSpecies = Math.max(1, snapshot.totalSpecies());
        String dexLeft = "図鑑 " + snapshot.discoveredCount() + "/" + totalSpecies;
        String dexRight = "総 " + snapshot.totalCaught() + "匹";
        int dexRw = font.width(dexRight);
        g.text(font, trim(dexLeft, Math.max(20, sw - dexRw - 4)), sx, y, McUiPalette.INK_PRIMARY, false);
        g.text(font, dexRight, sx + sw - dexRw, y, McUiPalette.INK_SECONDARY, false);

        float dexRatio = Math.max(0.0f, Math.min(1.0f, snapshot.discoveredCount() / (float) totalSpecies));
        McGuiChrome.drawVillagerMoodBar(g, sx, y + 10, sw, 5, dexRatio, 100);

        long limit = Math.max(1L, snapshot.dailyLimitMinor());
        long sold = snapshot.dailySoldMinor();
        boolean limitHit = sold >= limit;
        String sellRight = formatCompact(sold) + "/" + formatCompact(limit);
        int sellRw = font.width(sellRight);
        g.text(font, trim("本日売却", Math.max(20, sw - sellRw - 4)), sx, y + 17, McUiPalette.INK_PRIMARY, false);
        g.text(
                font,
                sellRight,
                sx + sw - sellRw,
                y + 17,
                limitHit ? McUiPalette.INK_RED : McUiPalette.INK_GREEN,
                false);

        float sellRatio = Math.max(0.0f, Math.min(1.0f, sold / (float) limit));
        int sellBarCol = limitHit ? McUiPalette.BAR_LOW : (sellRatio >= 0.75f ? McUiPalette.BAR_MID : McUiPalette.BAR_GOOD);
        McGuiChrome.drawProgressBar(g, sx, y + 27, sw, 5, sellRatio, sellBarCol);

        if (y + 35 + 8 <= sa.bottom() - 2) {
            String baitStr =
                    snapshot.activeBaitName().isBlank()
                            ? "餌: なし"
                            : "餌: " + snapshot.activeBaitName() + "×" + snapshot.activeBaitCount();
            g.text(
                    font,
                    trim(baitStr, sw),
                    sx,
                    y + 35,
                    snapshot.activeBaitName().isBlank() ? McUiPalette.INK_SECONDARY : McUiPalette.INK_BLUE,
                    false);
        }

        if (y + 45 + 8 <= sa.bottom() - 2) {
            String line4;
            int col4;
            if (snapshot.inNabura()) {
                line4 = "★ナブラ中 (+10%)";
                col4 = McUiPalette.INK_GREEN;
            } else if (!snapshot.titleLabel().isBlank()) {
                line4 = "称号: " + snapshot.titleLabel();
                col4 = McUiPalette.INK_AMBER;
            } else {
                line4 = "ナブラ: なし";
                col4 = McUiPalette.INK_SECONDARY;
            }
            g.text(font, trim(line4, sw), sx, y + 45, col4, false);
        }

        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal("釣り師ステータス").withStyle(ChatFormatting.GOLD));
        tip.add(
                Component.literal(
                                "図鑑達成: "
                                        + snapshot.discoveredCount()
                                        + "/"
                                        + totalSpecies
                                        + "種（総釣獲 "
                                        + snapshot.totalCaught()
                                        + "匹）")
                        .withStyle(ChatFormatting.WHITE));
        tip.add(
                Component.literal(
                                "本日売却: ¥"
                                        + formatComma(sold)
                                        + " / ¥"
                                        + formatComma(limit)
                                        + "（残 ¥"
                                        + formatComma(Math.max(0L, limit - sold))
                                        + "）")
                        .withStyle(limitHit ? ChatFormatting.RED : ChatFormatting.GREEN));
        tip.add(
                Component.literal(
                                snapshot.activeBaitName().isBlank()
                                        ? "装着餌: なし（「お店」タブで購入可能）"
                                        : "装着餌: " + snapshot.activeBaitName() + " ×" + snapshot.activeBaitCount())
                        .withStyle(ChatFormatting.AQUA));
        if (snapshot.inNabura()) {
            tip.add(Component.literal("魚影ナブラ内: レア以上出現率 +10% & 待ち時間 -25%").withStyle(ChatFormatting.GREEN));
        }
        if (!snapshot.titleLabel().isBlank()) {
            tip.add(Component.literal("獲得称号: " + snapshot.titleLabel()).withStyle(ChatFormatting.YELLOW));
        }
        hoverTooltips.add(new TooltipBox(sa, tip));
    }

    private void renderSelectedPreviewCard(GuiGraphicsExtractor g) {
        Rect pc = layout.selectedPreviewCard();
        McGuiChrome.drawParchmentSpeechBox(
                g, pc.x(), pc.y(), pc.width(), pc.height(), pc.x() + 10, false, false);
        int px = pc.x() + 5;
        int pw = Math.max(30, pc.width() - 10);
        DexEntry sel = snapshot.selectedFish();
        if (sel == null) {
            drawWrappedLightText(
                    g,
                    "図鑑から魚を選択すると詳細が表示されます。",
                    px,
                    pc.y() + 8,
                    pw,
                    pc.height() - 16,
                    McUiPalette.INK_SECONDARY);
            return;
        }

        int wellSize = 24;
        McGuiChrome.drawInsetWell(g, px, pc.y() + 4, wellSize, wellSize, McUiPalette.WELL_BG);
        if (sel.discovered()) {
            drawScaledItem(g, resolveFishStack(sel.fishId(), sel.material()), px + 2, pc.y() + 6, 1.25f);
        } else {
            g.fill(px + 2, pc.y() + 6, px + wellSize - 2, pc.y() + 4 + wellSize - 2, 0xFF333338);
            int qw = font.width("?");
            g.text(
                    font,
                    "?",
                    px + (wellSize - qw) / 2,
                    pc.y() + 4 + (wellSize - 8) / 2,
                    McUiPalette.DARK_TEXT_MUTED,
                    true);
        }

        int nx = px + wellSize + 4;
        int nw = Math.max(20, px + pw - nx);
        String shownName = sel.discovered() ? nonEmpty(sel.nameJa(), sel.fishId()) : "？？？";
        g.text(font, trim(shownName, nw), nx, pc.y() + 5, McUiPalette.INK_PRIMARY, false);

        String rarityText = rarityLabelJa(sel.rarity());
        int pillW = Math.min(nw, Math.max(36, font.width(rarityText) + 8));
        drawMiniStatusPill(
                g,
                rarityText,
                nx,
                pc.y() + 16,
                pillW,
                11,
                FishingLayoutMath.rarityColorOnDark(sel.rarity()));

        int divY = pc.y() + 31;
        McGuiChrome.drawDividerHorizontal(g, px, divY, pw);

        int dy = divY + 4;
        int maxBottom = pc.bottom() - 4;
        int step = (maxBottom - dy) >= 77 ? 11 : 10;
        drawCardDetailLine(g, px, dy, pw, maxBottom, "生息: " + nonEmpty(sel.habitat(), "不明"), McUiPalette.INK_PRIMARY);
        drawCardDetailLine(g, px, dy + step, pw, maxBottom, "時間: " + nonEmpty(sel.timeHint(), "常時"), McUiPalette.INK_SECONDARY);
        drawCardDetailLine(
                g,
                px,
                dy + step * 2,
                pw,
                maxBottom,
                "自己最高: " + (sel.discovered() && sel.bestSizeCm() > 0 ? fmtCm(sel.bestSizeCm()) : "未釣獲"),
                sel.discovered() ? McUiPalette.INK_BLUE : McUiPalette.INK_SECONDARY);
        drawCardDetailLine(
                g,
                px,
                dy + step * 3,
                pw,
                maxBottom,
                "釣獲数: " + sel.caughtCount() + "匹",
                McUiPalette.INK_PRIMARY);
        drawCardDetailLine(
                g,
                px,
                dy + step * 4,
                pw,
                maxBottom,
                "基本売値: ¥" + formatComma(sel.basePriceMinor()),
                McUiPalette.INK_AMBER);
        drawCardDetailLine(
                g,
                px,
                dy + step * 5,
                pw,
                maxBottom,
                "世界記録: " + (sel.recordSizeCm() > 0 ? fmtCm(sel.recordSizeCm()) : "未記録"),
                McUiPalette.INK_GREEN);
        if (sel.recordSizeCm() > 0 && !sel.recordHolder().isBlank()) {
            drawCardDetailLine(
                    g, px, dy + step * 6, pw, maxBottom, "記録主: " + sel.recordHolder(), McUiPalette.INK_SECONDARY);
        }

        hoverTooltips.add(new TooltipBox(pc, buildDexTooltip(sel)));
    }

    private void drawCardDetailLine(
            GuiGraphicsExtractor g, int x, int y, int w, int maxBottom, String text, int color) {
        if (y + 8 > maxBottom) {
            return;
        }
        g.text(font, trim(text, w), x, y, color, false);
    }

    // ======================== Right Header / Notice / Footer ========================

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect rh = layout.rightHeader();
        McGuiChrome.drawWoodHeaderBar(g, rh.x(), rh.y(), rh.width(), rh.height(), HEADER_ACCENT_BLUE);
        int ty = rh.y() + Math.max(2, (rh.height() - 8) / 2);

        String title;
        String rightMeta;
        switch (snapshot.tab()) {
            case FishingSnapshot.TAB_MARKET -> {
                title = "魚市場・売却（所持 " + snapshot.inventoryFish().size() + "匹）";
                long rem = Math.max(0L, snapshot.dailyLimitMinor() - snapshot.dailySoldMinor());
                rightMeta = "本日残枠 ¥" + formatComma(rem);
            }
            case FishingSnapshot.TAB_SHOP -> {
                title = "釣り餌・水槽ショップ";
                rightMeta = "残高 ¥" + formatComma(snapshot.balanceMinor());
            }
            case FishingSnapshot.TAB_RECORDS -> {
                title = "サーバー世界記録ランキング";
                long recorded = snapshot.dexEntries().stream().filter(e -> e.recordSizeCm() > 0).count();
                rightMeta = "記録 " + recorded + "/" + Math.max(1, snapshot.totalSpecies());
            }
            case FishingSnapshot.TAB_TOURNEY -> {
                TourneyState t = snapshot.tourney();
                title = "10分間フィッシング大会";
                rightMeta = t.active() ? ("開催中 · 残 " + formatDuration(t.remainingSec())) : "待機中";
            }
            case FishingSnapshot.TAB_TANKS -> {
                title = "拠点水槽・魚拓ディスプレイ";
                rightMeta = snapshot.displayCount() + "/" + snapshot.displayLimit() + "台設置";
            }
            default -> {
                title = "魚図鑑コレクション（全" + Math.max(1, snapshot.totalSpecies()) + "種）";
                rightMeta = "発見 " + snapshot.discoveredCount() + "/" + Math.max(1, snapshot.totalSpecies());
            }
        }

        int metaW = font.width(rightMeta);
        int maxTitleW = Math.max(24, rh.width() - metaW - 18);
        g.text(font, trim(title, maxTitleW), rh.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        g.text(font, rightMeta, rh.right() - 5 - metaW, ty, McUiPalette.DARK_GOLD, true);
    }

    private void renderNoticeBar(GuiGraphicsExtractor g) {
        Rect nb = layout.noticeBar();
        String msg;
        int col;
        if (!localFeedback.isBlank()) {
            msg = localFeedback;
            col = FishingLayoutMath.noticeColorOnLight(localFeedbackTone);
        } else if (!snapshot.notice().isBlank()) {
            msg = snapshot.notice();
            col = FishingLayoutMath.noticeColorOnLight(snapshot.noticeTone());
        } else {
            msg = defaultHintForTab(snapshot.tab());
            col = McUiPalette.INK_SECONDARY;
        }
        g.text(
                font,
                trim(msg, Math.max(20, nb.width() - 4)),
                nb.x() + 2,
                nb.y() + Math.max(1, (nb.height() - 8) / 2),
                col,
                false);
    }

    private void renderPageIndicator(GuiGraphicsExtractor g) {
        if (!showPagerControls()) {
            return;
        }
        Rect pa = layout.pageLabelArea();
        String text = (currentPage() + 1) + "/" + totalPages();
        int tw = font.width(text);
        int tx = pa.x() + Math.max(0, (pa.width() - tw) / 2);
        int ty = pa.y() + Math.max(1, (pa.height() - 8) / 2);
        g.text(font, text, tx, ty, McUiPalette.TEXT_TITLE, false);
    }

    // ======================== Tab 1: DEX ========================

    private void renderDexTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<Rect> pills = layout.dexFilterPills();
        for (int i = 0; i < pills.size(); i++) {
            Rect r = pills.get(i);
            String filterId = FishingLayoutMath.filterId(i);
            String label = FishingLayoutMath.filterLabel(i);
            boolean active = filterId.equals(snapshot.rarityFilter());
            boolean hovered = r.contains(mouseX, mouseY);
            if (active) {
                g.fill(r.x(), r.y(), r.right(), r.bottom(), McUiPalette.PARCHMENT_BG);
                g.outline(r.x(), r.y(), r.width(), r.height(), McUiPalette.PARCHMENT_BORDER);
                g.fill(r.x() + 1, r.bottom() - 2, r.right() - 1, r.bottom(), McUiPalette.TAB_ACTIVE_GOLD);
            } else {
                McGuiChrome.drawStoneCard(
                        g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
            }
            int lw = font.width(label);
            int tx = r.x() + Math.max(1, (r.width() - lw) / 2);
            int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
            int col = active ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY;
            g.text(font, label, tx, ty, col, false);
            clickBoxes.add(new ClickBox(r, () -> onSelectFilter(filterId)));
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            List.of(
                                    Component.literal("絞り込み: " + filterTooltipLabel(filterId))
                                            .withStyle(ChatFormatting.GOLD))));
        }

        List<DexEntry> entries = snapshot.filteredDexEntries();
        List<Rect> cells = layout.dexSlotGrid();
        int start = dexPage * FishingLayoutMath.DEX_SLOTS_PER_PAGE;
        String selId = snapshot.selectedFishId();

        for (int i = 0; i < cells.size(); i++) {
            Rect c = cells.get(i);
            int idx = start + i;
            if (idx >= entries.size()) {
                McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), false, true);
                continue;
            }
            DexEntry entry = entries.get(idx);
            boolean discovered = entry.discovered();
            boolean selected = !selId.isBlank() && selId.equalsIgnoreCase(entry.fishId());
            boolean hovered =
                    (testHoveredDexIdx != null && testHoveredDexIdx == i) || c.contains(mouseX, mouseY);

            McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), hovered, !discovered);
            if (selected) {
                g.outline(c.x(), c.y(), c.width(), c.height(), McUiPalette.TAB_ACTIVE_GOLD);
                g.fill(c.x() + 1, c.y() + 1, c.right() - 1, c.y() + 2, McUiPalette.CREATIVE_TAB_GOLD);
            }

            Rect icon = FishingLayoutMath.slotIconRect(c);
            McGuiChrome.drawVanillaItemSlot(g, icon.x(), icon.y(), hovered && discovered, !discovered);
            if (discovered) {
                g.item(resolveFishStack(entry.fishId(), entry.material()), icon.x() + 1, icon.y() + 1);
            } else {
                g.fill(icon.x() + 2, icon.y() + 2, icon.x() + 16, icon.y() + 16, 0xFF333338);
                int qw = font.width("?");
                g.text(
                        font,
                        "?",
                        icon.x() + (18 - qw) / 2,
                        icon.y() + 5,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, icon.x(), icon.y(), hovered && discovered);

            // Compact rarity marker on top-left outside the 18x18 slot
            String rarMark = rarityShortCode(entry.rarity());
            g.text(
                    font,
                    rarMark,
                    c.x() + 3,
                    c.y() + 3,
                    discovered ? FishingLayoutMath.rarityColorOnLight(entry.rarity()) : McUiPalette.INK_PRIMARY,
                    false);

            // Bottom micro price/size pill (guard against overlapping 18x18 icon on ultra-compact cells)
            if (c.height() >= 30) {
                int tagH = Math.min(11, Math.max(9, c.height() - 22));
                int tagY = c.bottom() - tagH - 1;
                String tagText;
                int tagCol;
                if (discovered) {
                    tagText =
                            entry.bestSizeCm() > 0
                                    ? Math.round(entry.bestSizeCm()) + "cm"
                                    : ("¥" + formatCompact(entry.basePriceMinor()));
                    tagCol = FishingLayoutMath.rarityColorOnDark(entry.rarity());
                } else {
                    tagText = "???";
                    tagCol = McUiPalette.DARK_TEXT_MUTED;
                }
                McGuiChrome.drawMicroPriceTag(
                        g, font, c.x() + 2, tagY, c.width() - 4, tagH, tagText, tagCol);
            }

            clickBoxes.add(new ClickBox(c, () -> onSelectFish(entry.fishId())));
            hoverTooltips.add(new TooltipBox(c, buildDexTooltip(entry)));
        }

        renderMilestoneStrip(g, mouseX, mouseY);
    }

    private void renderMilestoneStrip(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect strip = layout.dexMilestoneStrip();
        List<MilestoneEntry> milestones = snapshot.milestones();
        if (milestones.isEmpty()) {
            McGuiChrome.drawParchmentSpeechBox(
                    g, strip.x(), strip.y(), strip.width(), strip.height(), strip.x() + 10, false, false);
            g.text(
                    font,
                    trim("図鑑達成マイルストーン: 10 / 20 / 30 / 35 / 45 / 56 / 67種で報酬解放", Math.max(16, strip.width() - 12)),
                    strip.x() + 6,
                    strip.y() + Math.max(1, (strip.height() - 8) / 2),
                    McUiPalette.INK_SECONDARY,
                    false);
            return;
        }
        int count = milestones.size();
        // B-255: 7 chips now share the strip (~38px each at nominal width); a 2px gap
        // (was 3px for 6 chips) keeps every chip wide enough for its compact label.
        int gap = 2;
        int totalGap = gap * (count - 1);
        int chipW = Math.max(24, (strip.width() - totalGap) / count);
        int x = strip.x();
        for (int i = 0; i < count; i++) {
            int w = i == count - 1 ? Math.max(24, strip.right() - x) : chipW;
            Rect r = new Rect(x, strip.y(), w, strip.height());
            MilestoneEntry m = milestones.get(i);
            boolean hovered = r.contains(mouseX, mouseY);
            boolean claimable = m.claimable() && !m.claimed();
            if (claimable) {
                g.fill(r.x(), r.y(), r.right(), r.bottom(), hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.PARCHMENT_BG);
                g.outline(r.x(), r.y(), r.width(), r.height(), McUiPalette.TAB_ACTIVE_GOLD);
                g.fill(r.x() + 1, r.y() + 1, r.x() + 3, r.bottom() - 1, McUiPalette.TAB_ACTIVE_GOLD);
            } else {
                McGuiChrome.drawStoneCard(
                        g,
                        r.x(),
                        r.y(),
                        r.width(),
                        r.height(),
                        hovered && !m.claimed(),
                        m.claimed(),
                        m.claimed() ? McUiPalette.INK_GREEN : McUiPalette.ACCENT_NONE);
            }
            // Seven chips share the strip (~38px each at nominal width), so full labels
            // ellipsized and hid the reward. Pick the longest candidate that actually fits
            // this chip (font.width <= maxLabelW): full "67種 ¥100k" when wide, otherwise
            // compact forms ("67 ¥100k" / "67 100k" / "67種" / "67", "56種 ¥60k" /
            // "56 ¥60k" / "56 60k", "20 受取!" / "20!", "10種✓" / "10✓") with 種/¥ dropped
            // and finally the count alone so a long reward (100k) never truncates
            // mid-number. The full detail stays available in the hover tooltip
            // (buildMilestoneTooltip).
            String reward = formatMilestoneCompact(m.rewardMinor());
            String[] candidates =
                    m.claimed()
                            ? new String[] {m.count() + "種 ✓", m.count() + "種✓", m.count() + "✓"}
                            : (claimable
                                    ? new String[] {
                                        m.count() + "種 受取!", m.count() + " 受取!", m.count() + "!"
                                    }
                                    : new String[] {
                                        m.count() + "種 ¥" + reward,
                                        m.count() + " ¥" + reward,
                                        m.count() + " " + reward,
                                        m.count() + "種",
                                        String.valueOf(m.count())
                                    });
            int maxLabelW = Math.max(12, w - 4);
            String label = candidates[candidates.length - 1];
            for (String candidate : candidates) {
                if (font.width(candidate) <= maxLabelW) {
                    label = candidate;
                    break;
                }
            }
            int col =
                    m.claimed()
                            ? McUiPalette.TEXT_ON_DISABLED
                            : (claimable
                                    ? McUiPalette.INK_DARK_AMBER
                                    : McUiPalette.INK_PRIMARY);
            String shown = trim(label, maxLabelW);
            int lw = font.width(shown);
            g.text(
                    font,
                    shown,
                    r.x() + Math.max(2, (w - lw) / 2),
                    r.y() + Math.max(1, (r.height() - 8) / 2),
                    col,
                    false);

            if (claimable) {
                clickBoxes.add(new ClickBox(r, () -> onClaimMilestone(m.count())));
            }
            hoverTooltips.add(new TooltipBox(r, buildMilestoneTooltip(m)));
            x += w + gap;
        }
    }

    // ======================== Tab 2: MARKET ========================

    private void renderMarketTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<InventoryFishEntry> fishList = snapshot.inventoryFish();
        if (fishList.isEmpty()) {
            Rect cw = layout.rightContentWell();
            int bx = cw.x() + 8;
            int by = cw.y() + 8;
            int bw = Math.max(40, cw.width() - 16);
            int bh = Math.max(40, cw.height() - 16);
            McGuiChrome.drawParchmentSpeechBox(g, bx, by, bw, bh, bx + 12, false, false);
            long remain = Math.max(0L, snapshot.dailyLimitMinor() - snapshot.dailySoldMinor());
            drawWrappedLightText(
                    g,
                    "売却できるカスタム魚がインベントリにありません。\n\n釣り竿で魚を釣るとここに並び、1クリックで即売却できます。右下の「全魚まとめて売却」で一括買取も可能です。\n\n本日の売却残枠: ¥"
                            + formatComma(remain)
                            + " / ¥"
                            + formatComma(snapshot.dailyLimitMinor()),
                    bx + 8,
                    by + 8,
                    bw - 16,
                    bh - 16,
                    McUiPalette.INK_PRIMARY);
            return;
        }

        List<Rect> cells = layout.marketSlotGrid();
        int start = marketPage * FishingLayoutMath.DEX_SLOTS_PER_PAGE;
        for (int i = 0; i < cells.size(); i++) {
            Rect c = cells.get(i);
            int idx = start + i;
            if (idx >= fishList.size()) {
                McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), false, true);
                continue;
            }
            InventoryFishEntry fish = fishList.get(idx);
            boolean hovered = c.contains(mouseX, mouseY);
            McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), hovered, false);

            Rect icon = FishingLayoutMath.slotIconRect(c);
            McGuiChrome.drawVanillaItemSlot(g, icon.x(), icon.y(), hovered, false);
            g.item(resolveFishStack(fish.fishId(), fish.material()), icon.x() + 1, icon.y() + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, icon.x(), icon.y(), hovered);

            g.text(
                    font,
                    rarityShortCode(fish.rarity()),
                    c.x() + 3,
                    c.y() + 3,
                    FishingLayoutMath.rarityColorOnLight(fish.rarity()),
                    false);

            if (c.height() >= 42) {
                String sizeStr = Math.round(fish.sizeCm()) + "cm";
                int sw = font.width(sizeStr);
                g.text(
                        font,
                        sizeStr,
                        c.x() + Math.max(2, (c.width() - sw) / 2),
                        icon.bottom() + 1,
                        McUiPalette.INK_PRIMARY,
                        false);
            }

            int tagH = 11;
            int tagY = c.bottom() - tagH - 1;
            McGuiChrome.drawMicroPriceTag(
                    g,
                    font,
                    c.x() + 2,
                    tagY,
                    c.width() - 4,
                    tagH,
                    "¥" + formatCompact(fish.sellPriceMinor()),
                    McUiPalette.DARK_GREEN);

            clickBoxes.add(new ClickBox(c, () -> onSellSlot(fish.slot())));
            hoverTooltips.add(new TooltipBox(c, buildMarketFishTooltip(fish)));
        }
    }

    // ======================== Tab 3: SHOP ========================

    private void renderShopTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<ShopItemEntry> items = snapshot.shopItems();
        if (items.isEmpty()) {
            Rect cw = layout.rightContentWell();
            McGuiChrome.drawParchmentSpeechBox(
                    g, cw.x() + 8, cw.y() + 8, cw.width() - 16, cw.height() - 16, cw.x() + 16, false, false);
            g.text(font, "現在ショップ商品データを受信中...", cw.x() + 16, cw.y() + 18, McUiPalette.INK_SECONDARY, false);
            return;
        }

        List<Rect> cards = layout.shopCards();
        int start = shopPage * FishingLayoutMath.SHOP_CARD_COUNT;
        for (int i = 0; i < cards.size(); i++) {
            int idx = start + i;
            if (idx >= items.size()) {
                break;
            }
            Rect c = cards.get(i);
            ShopItemEntry item = items.get(idx);
            // Gate 3 (patrol P1-4): bait and equipment priceMinor are both minor units now
            // (coins * 100 server-side); compare and display in that single minor unit.
            boolean canAfford = snapshot.balanceMinor() >= shopPriceMinor(item);
            // B-238: equipment kits are buyable only under the strict v2 quote guard.
            EquipmentRejectReason equipReject =
                    item.equipment()
                            ? item.resolveEquipmentRejectReason(snapshot.equipmentContractVersion())
                            : null;
            boolean equipBlocked = equipReject != null;
            boolean cardDisabled = !canAfford || equipBlocked;
            boolean hovered = c.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g,
                    c.x(),
                    c.y(),
                    c.width(),
                    c.height(),
                    hovered,
                    cardDisabled,
                    shopCategoryAccent(item.category()));

            int slotX = c.x() + 5;
            int slotY = c.y() + 5;
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered && !cardDisabled, cardDisabled);
            g.item(resolveShopStack(item.material()), slotX + 1, slotY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered && !cardDisabled);

            int tx = slotX + 21;
            int tw = Math.max(20, c.right() - 4 - tx);
            String title =
                    item.nameJa() + (item.bundleCount() > 1 ? " ×" + item.bundleCount() : "");
            g.text(font, trim(title, tw), tx, c.y() + 5, McUiPalette.INK_PRIMARY, false);

            int descH = c.bottom() - 16 - (c.y() + 16);
            if (descH >= 9) {
                drawWrappedLightText(
                        g,
                        item.description(),
                        tx,
                        c.y() + 16,
                        tw,
                        descH,
                        canAfford ? McUiPalette.INK_SECONDARY : McUiPalette.TEXT_ON_DISABLED);
            }

            int pillW = Math.min(56, Math.max(40, c.width() / 2 - 6));
            int pillX = c.right() - pillW - 4;
            int pillY = c.bottom() - 14;
            McGuiChrome.drawMicroPriceTag(
                    g,
                    font,
                    pillX,
                    pillY,
                    pillW,
                    11,
                    formatShopPriceCoins(item),
                    cardDisabled ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_GOLD);

            String hint =
                    equipBlocked
                            ? (equipReject == EquipmentRejectReason.TRADER_LOCKED ? "未解放" : "購入不可")
                            : canAfford ? "クリック購入" : "コイン不足";
            int hintMaxW = Math.max(12, pillX - (c.x() + 5) - 3);
            g.text(
                    font,
                    trim(hint, hintMaxW),
                    c.x() + 5,
                    c.bottom() - 12,
                    !cardDisabled ? McUiPalette.INK_GREEN : McUiPalette.TEXT_DANGER,
                    false);

            clickBoxes.add(new ClickBox(c, () -> onBuyShopItem(item)));
            hoverTooltips.add(new TooltipBox(c, buildShopItemTooltip(item, canAfford)));
        }
    }

    // ======================== Tab 4: RECORDS ========================

    private void renderRecordsTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<DexEntry> sorted = sortedRecords();
        List<Rect> rows = layout.listRows(FishingLayoutMath.DEFAULT_LIST_ROWS);
        int start = recordsPage * FishingLayoutMath.DEFAULT_LIST_ROWS;
        for (int i = 0; i < rows.size(); i++) {
            int idx = start + i;
            if (idx >= sorted.size()) {
                break;
            }
            Rect r = rows.get(i);
            DexEntry e = sorted.get(idx);
            boolean hovered = r.contains(mouseX, mouseY);
            boolean hasRecord = e.recordSizeCm() > 0.0;
            McGuiChrome.drawStoneCard(
                    g,
                    r.x(),
                    r.y(),
                    r.width(),
                    r.height(),
                    hovered,
                    false,
                    rarityAccent(e.rarity()));

            int slotX = r.x() + 5;
            int slotY = r.y() + Math.max(2, (r.height() - 18) / 2);
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered, !e.discovered());
            if (e.discovered() || hasRecord) {
                g.item(resolveFishStack(e.fishId(), e.material()), slotX + 1, slotY + 1);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered);

            int tx = slotX + 22;
            String myBestStr = "自己: " + (e.bestSizeCm() > 0 ? fmtCm(e.bestSizeCm()) : "---");
            int myBestW = font.width(myBestStr);
            int rightX = r.right() - 5;
            int mainMaxW = Math.max(24, rightX - myBestW - 6 - tx);

            String namePart = (e.discovered() || hasRecord) ? nonEmpty(e.nameJa(), e.fishId()) : "？？？";
            String rarStr = " [" + rarityLabelJa(e.rarity()) + "]";
            g.text(
                    font,
                    trim(namePart + rarStr, mainMaxW),
                    tx,
                    r.y() + 4,
                    e.discovered() || hasRecord ? McUiPalette.INK_PRIMARY : McUiPalette.INK_SECONDARY,
                    false);

            String recStr =
                    hasRecord
                            ? "世界記録: " + fmtCm(e.recordSizeCm()) + " (" + nonEmpty(e.recordHolder(), "不明") + ")"
                            : "世界記録: 未記録";
            if (r.height() >= 24) {
                g.text(
                        font,
                        trim(recStr, mainMaxW),
                        tx,
                        r.y() + 15,
                        hasRecord ? McUiPalette.INK_AMBER : McUiPalette.INK_SECONDARY,
                        false);
            }
            g.text(
                    font,
                    myBestStr,
                    rightX - myBestW,
                    r.y() + Math.max(2, (r.height() - 8) / 2),
                    e.bestSizeCm() > 0 ? McUiPalette.INK_BLUE : McUiPalette.INK_SECONDARY,
                    false);

            clickBoxes.add(new ClickBox(r, () -> onSelectFish(e.fishId())));
            hoverTooltips.add(new TooltipBox(r, buildDexTooltip(e)));
        }
    }

    // ======================== Tab 5: TOURNEY ========================

    private void renderTourneyTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        TourneyState t = snapshot.tourney();
        Rect th = layout.tourneyHeader();
        McGuiChrome.drawParchmentSpeechBox(
                g, th.x(), th.y(), th.width(), th.height(), th.x() + 16, false, false);

        int px = th.x() + 6;
        int pw = Math.max(40, th.width() - 12);
        String statusLeft =
                t.active()
                        ? ("開催中: " + nonEmpty(t.modeLabel(), t.mode()))
                        : ("待機中: 次回自動開催まで " + formatDuration(t.nextAutoSec()));
        String statusRight =
                t.active()
                        ? ("残 " + formatDuration(t.remainingSec()))
                        : ("投票 " + t.voteCount() + "/" + Math.max(1, t.voteNeeded()));
        int rw = font.width(statusRight);
        g.text(
                font,
                trim(statusLeft, Math.max(24, pw - rw - 6)),
                px,
                th.y() + 5,
                t.active() ? McUiPalette.INK_GREEN : McUiPalette.INK_AMBER,
                false);
        g.text(font, statusRight, px + pw - rw, th.y() + 5, McUiPalette.INK_BLUE, false);

        String line2;
        if (t.active() && !t.targetFishName().isBlank()) {
            line2 =
                    "対象: "
                            + t.targetFishName()
                            + " · 自分: "
                            + (t.myRank() > 0 ? t.myRank() + "位 (" + fmtScore(t.myScore()) + ")" : "未釣獲");
        } else {
            line2 =
                    "自分: "
                            + (t.myRank() > 0
                                    ? t.myRank() + "位 (" + fmtScore(t.myScore()) + ")"
                                    : (t.active() ? "未参加（1匹釣ると参加！）" : "毎時00分自動開催 / 投票で開始"));
        }
        g.text(font, trim(line2, pw), px, th.y() + 17, McUiPalette.INK_PRIMARY, false);

        if (th.height() >= 44) {
            McGuiChrome.drawDividerHorizontal(g, px, th.y() + 29, pw);
            g.text(
                    font,
                    trim("賞金: 1位 ¥5,000 / 2位 ¥2,500 / 3位 ¥1,200 / 参加 ¥500", pw),
                    px,
                    th.y() + 34,
                    McUiPalette.INK_AMBER,
                    false);
        }
        if (th.height() >= 56) {
            g.text(
                    font,
                    trim("種目ローテ: ①最大サイズ ②合計レアPt ③指定魚ハンティング", pw),
                    px,
                    th.y() + 45,
                    McUiPalette.INK_SECONDARY,
                    false);
        }

        List<Rect> rows = layout.tourneyTopRows(FishingLayoutMath.TOURNEY_TOP_COUNT);
        List<TourneyTopEntry> tops = t.topEntries();
        for (int i = 0; i < rows.size(); i++) {
            Rect r = rows.get(i);
            boolean hovered = r.contains(mouseX, mouseY);
            if (i < tops.size()) {
                TourneyTopEntry e = tops.get(i);
                int rank = e.rank() > 0 ? e.rank() : (i + 1);
                int accent =
                        rank == 1
                                ? McUiPalette.TAB_ACTIVE_GOLD
                                : (rank == 2 ? HEADER_ACCENT_BLUE : (rank == 3 ? HEADER_ACCENT_TEAL : McUiPalette.ACCENT_NONE));
                McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, accent);
                String rankStr = rank + "位";
                String scoreStr = e.scoreText();
                int sw = font.width(scoreStr);
                int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
                int rankCol =
                        rank == 1
                                ? McUiPalette.INK_AMBER
                                : (rank == 2 ? McUiPalette.INK_BLUE : (rank == 3 ? McUiPalette.INK_GREEN : McUiPalette.INK_PRIMARY));
                g.text(font, rankStr, r.x() + 7, ty, rankCol, false);
                g.text(
                        font,
                        trim(e.playerName(), Math.max(20, r.width() - sw - 42)),
                        r.x() + 32,
                        ty,
                        McUiPalette.INK_PRIMARY,
                        false);
                g.text(font, scoreStr, r.right() - 6 - sw, ty, McUiPalette.INK_GREEN, false);
            } else {
                McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), false, true, McUiPalette.ACCENT_NONE);
                int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
                g.text(font, (i + 1) + "位  ---", r.x() + 7, ty, McUiPalette.TEXT_ON_DISABLED, false);
            }
        }
    }

    // ======================== Tab 6: TANKS ========================

    private void renderTanksTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<DisplayEntry> displays = snapshot.displays();
        Rect cw = layout.rightContentWell();
        if (displays.isEmpty()) {
            int bx = cw.x() + 8;
            int by = cw.y() + 8;
            int bw = Math.max(40, cw.width() - 16);
            int bh = Math.max(40, cw.height() - 16);
            McGuiChrome.drawParchmentSpeechBox(g, bx, by, bw, bh, bx + 12, false, false);
            drawWrappedLightText(
                    g,
                    "設置中の水槽・魚拓はありません (0/"
                            + snapshot.displayLimit()
                            + "台)\n\n「お店」タブからガラス水槽キット (¥5,000) または魚拓フレーム (¥1,500) を購入して設置できます。\n\n・水槽: 床に設置後、カスタム魚を持って右クリックで最大5匹が優雅に泳ぎます\n・魚拓: 壁面に設置後、カスタム魚を持って右クリックでサイズ比例展示\n・回収: スニーク＋左クリックで本体と格納魚を安全回収",
                    bx + 8,
                    by + 8,
                    bw - 16,
                    bh - 16,
                    McUiPalette.INK_PRIMARY);
            return;
        }

        List<Rect> rows = layout.listRows(FishingLayoutMath.DEFAULT_LIST_ROWS);
        int shown = Math.min(rows.size(), displays.size());
        for (int i = 0; i < shown; i++) {
            Rect r = rows.get(i);
            DisplayEntry d = displays.get(i);
            boolean isAquarium = "AQUARIUM".equalsIgnoreCase(d.kind());
            boolean hovered = r.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g,
                    r.x(),
                    r.y(),
                    r.width(),
                    r.height(),
                    hovered,
                    false,
                    isAquarium ? HEADER_ACCENT_TEAL : 0xFFA66321);

            int slotX = r.x() + 5;
            int slotY = r.y() + Math.max(2, (r.height() - 18) / 2);
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered, false);
            g.item(
                    isAquarium
                            ? resolveItemStack("light_blue_stained_glass", Items.GLASS)
                            : new ItemStack(Items.ITEM_FRAME),
                    slotX + 1,
                    slotY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered);

            int tx = slotX + 22;
            String countBadge = d.fishCount() + "/" + Math.max(1, d.maxFish()) + "匹";
            int cbW = font.width(countBadge);
            int maxW = Math.max(24, r.right() - 6 - cbW - 6 - tx);

            String title =
                    (isAquarium ? "ガラス水槽" : "魚拓フレーム")
                            + "  "
                            + nonEmpty(d.world(), "world")
                            + " ("
                            + d.x()
                            + ", "
                            + d.y()
                            + ", "
                            + d.z()
                            + ")";
            g.text(font, trim(title, maxW), tx, r.y() + 4, McUiPalette.INK_PRIMARY, false);

            String sub =
                    d.summaryFishName().isBlank()
                            ? "空き（カスタム魚を持って右クリックで展示）"
                            : "最大: " + d.summaryFishName() + " (" + fmtCm(d.maxSizeCm()) + ")";
            if (r.height() >= 24) {
                g.text(
                        font,
                        trim(sub, maxW),
                        tx,
                        r.y() + 15,
                        d.summaryFishName().isBlank() ? McUiPalette.INK_SECONDARY : McUiPalette.INK_BLUE,
                        false);
            }
            g.text(
                    font,
                    countBadge,
                    r.right() - 6 - cbW,
                    r.y() + Math.max(2, (r.height() - 8) / 2),
                    d.fishCount() > 0 ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY,
                    false);

            hoverTooltips.add(new TooltipBox(r, buildDisplayTooltip(d, isAquarium)));
        }

        if (shown < rows.size()) {
            int guideY = rows.get(shown).y();
            int remainingHeight = cw.bottom() - 4 - guideY;
            int guideH = Math.min(34, remainingHeight);
            if (guideH >= 22) {
                McGuiChrome.drawParchmentSpeechBox(
                        g, cw.x() + 4, guideY, cw.width() - 8, guideH, cw.x() + 16, false, false);
                drawWrappedLightText(
                        g,
                        "操作: カスタム魚を手に持って右クリックで格納・展示 / スニーク＋左クリックで安全回収（上限 "
                                + snapshot.displayLimit()
                                + "台）",
                        cw.x() + 10,
                        guideY + 5,
                        cw.width() - 20,
                        guideH - 9,
                        McUiPalette.INK_SECONDARY);
            }
        }
    }

    // ======================== Input & Lifecycle ========================

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (transitioningOut) {
            return false;
        }
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT || layout == null || snapshot == null) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        for (int i = clickBoxes.size() - 1; i >= 0; i--) {
            ClickBox cb = clickBoxes.get(i);
            if (cb.rect().contains(mx, my)) {
                cb.onClick().run();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null && snapshot != null && layout.rightContentWell().contains(mouseX, mouseY)) {
            if (scrollY < 0 && currentPage() + 1 < totalPages()) {
                stepPage(1);
                return true;
            }
            if (scrollY > 0 && currentPage() > 0) {
                stepPage(-1);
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
        if (!closeNotified && !serverInitiatedClose) {
            closeNotified = true;
            FishingNetworking.notifyClose(generation());
        }
        closeNotified = true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== Actions ========================

    private void clearLocalFeedback() {
        localFeedback = "";
        localFeedbackTone = FishingSnapshot.TONE_INFO;
    }

    private boolean allowDebouncedAction() {
        long now = System.currentTimeMillis();
        if (now - lastActionClickMs < ACTION_DEBOUNCE_MS) {
            return false;
        }
        lastActionClickMs = now;
        return true;
    }

    private void switchTab(String tab) {
        if (transitioningOut) {
            return;
        }
        clearLocalFeedback();
        FishingNetworking.selectTab(tab, generation());
    }

    private void onSelectFish(String fishId) {
        if (transitioningOut || fishId == null || fishId.isBlank()) {
            return;
        }
        clearLocalFeedback();
        FishingNetworking.selectFish(fishId, generation());
    }

    private void onSelectFilter(String filterId) {
        if (transitioningOut || filterId == null || filterId.isBlank()) {
            return;
        }
        dexPage = 0;
        clearLocalFeedback();
        syncWidgets();
        FishingNetworking.setFilter(filterId, generation());
    }

    private void onClaimMilestone(int count) {
        if (transitioningOut || count <= 0 || !allowDebouncedAction()) {
            return;
        }
        clearLocalFeedback();
        FishingNetworking.claimMilestone(count, generation());
    }

    private void onSellSlot(int slot) {
        if (transitioningOut || slot < 0 || !allowDebouncedAction()) {
            return;
        }
        clearLocalFeedback();
        FishingNetworking.sellSlot(slot, generation());
    }

    private void onBuyItem(String itemId) {
        if (transitioningOut || itemId == null || itemId.isBlank() || !allowDebouncedAction()) {
            return;
        }
        clearLocalFeedback();
        FishingNetworking.buyItem(itemId, generation());
    }

    /** B-238: equipment kits use the strict v2 quote-bound purchase; bait keeps legacy BUY_ITEM. */
    private void onBuyShopItem(ShopItemEntry item) {
        if (item == null || transitioningOut) {
            return;
        }
        if (item.equipment()) {
            EquipmentRejectReason reject =
                    item.resolveEquipmentRejectReason(snapshot.equipmentContractVersion());
            if (reject != null) {
                localFeedback = reject.displayMessageJa();
                localFeedbackTone = FishingSnapshot.TONE_WARN;
                return;
            }
            if (!allowDebouncedAction()) {
                return;
            }
            clearLocalFeedback();
            FishingNetworking.buyEquipment(item, generation());
            return;
        }
        onBuyItem(item.itemId());
    }

    private void onToggleMinigame() {
        if (transitioningOut) {
            return;
        }
        boolean next = !snapshot.minigameEnabled();
        localFeedback = next ? "引き上げミニゲーム: ON" : "引き上げミニゲーム: OFF";
        localFeedbackTone = FishingSnapshot.TONE_INFO;
        FishingNetworking.toggleMinigame(next, generation());
    }

    private void onOpenClassic() {
        if (transitioningOut) {
            return;
        }
        transitioningOut = true;
        clearLocalFeedback();
        syncWidgets();
        FishingNetworking.openClassic(generation());
    }

    private void onPrimaryAction() {
        if (transitioningOut) {
            return;
        }
        clearLocalFeedback();
        switch (snapshot.tab()) {
            case FishingSnapshot.TAB_DEX -> {
                MilestoneEntry claimable = firstClaimableMilestone();
                if (claimable != null) {
                    if (allowDebouncedAction()) {
                        FishingNetworking.claimMilestone(claimable.count(), generation());
                    }
                } else {
                    FishingNetworking.refresh(generation());
                }
            }
            case FishingSnapshot.TAB_MARKET -> {
                if (allowDebouncedAction()) {
                    FishingNetworking.sellAll(generation());
                }
            }
            case FishingSnapshot.TAB_TOURNEY -> {
                if (snapshot.tourney().active()) {
                    FishingNetworking.refresh(generation());
                } else if (allowDebouncedAction()) {
                    FishingNetworking.voteTourney(generation());
                }
            }
            default -> FishingNetworking.refresh(generation());
        }
    }

    private void stepPage(int delta) {
        int total = totalPages();
        int next = Math.max(0, Math.min(total - 1, currentPage() + delta));
        setCurrentPage(next);
        syncWidgets();
    }

    // ======================== Tooltips ========================

    private List<Component> findHoveredWidgetTooltip(int mouseX, int mouseY) {
        for (var child : children()) {
            if (child instanceof FishingStoneButton btn && btn.visible && btn.isMouseOver(mouseX, mouseY)) {
                List<Component> lines = btn.tooltipLines();
                if (lines != null && !lines.isEmpty()) {
                    return lines;
                }
            }
        }
        return null;
    }

    private List<Component> findCustomTooltip(int mouseX, int mouseY) {
        if (testHoveredDexIdx != null && FishingSnapshot.TAB_DEX.equals(snapshot.tab())) {
            List<DexEntry> entries = snapshot.filteredDexEntries();
            int start = dexPage * FishingLayoutMath.DEX_SLOTS_PER_PAGE;
            int idx = start + Math.max(0, Math.min(FishingLayoutMath.DEX_SLOTS_PER_PAGE - 1, testHoveredDexIdx));
            if (idx < entries.size()) {
                return buildDexTooltip(entries.get(idx));
            }
        }
        for (int i = hoverTooltips.size() - 1; i >= 0; i--) {
            TooltipBox box = hoverTooltips.get(i);
            if (box.rect().contains(mouseX, mouseY)) {
                return box.lines();
            }
        }
        return null;
    }

    private List<Component> buildDexTooltip(DexEntry e) {
        List<Component> tip = new ArrayList<>();
        String title = e.discovered() ? nonEmpty(e.nameJa(), e.fishId()) : "？？？ (未発見)";
        tip.add(
                Component.literal(title + " [" + rarityLabelJa(e.rarity()) + "]")
                        .withStyle(rarityFormatting(e.rarity())));
        tip.add(
                Component.literal("生息エリア: " + nonEmpty(e.habitat(), "不明") + " / 時間: " + nonEmpty(e.timeHint(), "常時"))
                        .withStyle(ChatFormatting.GRAY));
        if (e.discovered()) {
            tip.add(
                    Component.literal("釣獲回数: " + e.caughtCount() + "匹 / 自己ベスト: " + fmtCm(e.bestSizeCm()))
                            .withStyle(ChatFormatting.AQUA));
        } else {
            tip.add(Component.literal("生息エリアと時間帯をヒントに釣り上げよう！").withStyle(ChatFormatting.DARK_GRAY));
        }
        tip.add(Component.literal("基本売値: ¥" + formatComma(e.basePriceMinor())).withStyle(ChatFormatting.GOLD));
        if (e.recordSizeCm() > 0.0) {
            tip.add(
                    Component.literal(
                                    "世界記録: "
                                            + fmtCm(e.recordSizeCm())
                                            + " ("
                                            + nonEmpty(e.recordHolder(), "不明")
                                            + ")")
                            .withStyle(ChatFormatting.GREEN));
        } else {
            tip.add(Component.literal("世界記録: まだ誰も釣っていません！").withStyle(ChatFormatting.YELLOW));
        }
        return tip;
    }

    private List<Component> buildMilestoneTooltip(MilestoneEntry m) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal("図鑑コンプ報酬: " + m.count() + "種達成").withStyle(ChatFormatting.GOLD));
        tip.add(Component.literal("報酬コイン: ¥" + formatComma(m.rewardMinor())).withStyle(ChatFormatting.GREEN));
        if (!m.titleReward().isBlank()) {
            tip.add(Component.literal("特典称号: 「" + m.titleReward() + "」").withStyle(ChatFormatting.AQUA));
        }
        if (m.claimed()) {
            tip.add(Component.literal("状態: 受取済み").withStyle(ChatFormatting.GRAY));
        } else if (m.claimable()) {
            tip.add(Component.literal("クリックして報酬を受け取る！").withStyle(ChatFormatting.YELLOW));
        } else {
            tip.add(
                    Component.literal("あと " + Math.max(0, m.count() - snapshot.discoveredCount()) + "種で達成")
                            .withStyle(ChatFormatting.RED));
        }
        return tip;
    }

    private List<Component> buildMarketFishTooltip(InventoryFishEntry fish) {
        return List.of(
                Component.literal(nonEmpty(fish.nameJa(), fish.fishId()) + " [" + rarityLabelJa(fish.rarity()) + "]")
                        .withStyle(rarityFormatting(fish.rarity())),
                Component.literal("サイズ: " + fmtCm(fish.sizeCm()) + " / 重量: " + fmtKg(fish.weightKg()))
                        .withStyle(ChatFormatting.AQUA),
                Component.literal("売却価格: ¥" + formatComma(fish.sellPriceMinor())).withStyle(ChatFormatting.GREEN),
                Component.literal("釣獲者: " + nonEmpty(fish.catcherName(), "不明")).withStyle(ChatFormatting.GRAY),
                Component.literal("クリックしてこの魚を売却").withStyle(ChatFormatting.YELLOW));
    }

    private List<Component> buildShopItemTooltip(ShopItemEntry item, boolean canAfford) {
        List<Component> tip = new ArrayList<>();
        tip.add(
                Component.literal(
                                item.nameJa() + (item.bundleCount() > 1 ? " ×" + item.bundleCount() : ""))
                        .withStyle(ChatFormatting.GOLD));
        if (!item.description().isBlank()) {
            tip.add(Component.literal(item.description()).withStyle(ChatFormatting.WHITE));
        }
        tip.add(
                Component.literal("価格: " + formatShopPriceCoins(item))
                        .withStyle(canAfford ? ChatFormatting.GREEN : ChatFormatting.RED));
        if (item.equipment()) {
            // B-238 equipment kit: shared reject reason, or the mail-claim guidance.
            EquipmentRejectReason reject =
                    item.resolveEquipmentRejectReason(snapshot.equipmentContractVersion());
            if (reject != null) {
                tip.add(
                        Component.literal(reject.displayMessageJa())
                                .withStyle(ChatFormatting.RED));
                if (!item.traderLocationHint().isBlank()) {
                    tip.add(Component.literal(item.traderLocationHint()).withStyle(ChatFormatting.YELLOW));
                }
            } else {
                tip.add(Component.literal("クリックで購入").withStyle(ChatFormatting.YELLOW));
                tip.add(
                        Component.literal("購入確定後は郵便で届きます: " + EquipmentRejectReason.CLAIM_HINT_JA)
                                .withStyle(ChatFormatting.AQUA));
            }
            return tip;
        }
        tip.add(
                Component.literal(canAfford ? "クリックで購入" : "所持コインが不足しています")
                        .withStyle(canAfford ? ChatFormatting.YELLOW : ChatFormatting.DARK_RED));
        return tip;
    }

    private List<Component> buildDisplayTooltip(DisplayEntry d, boolean isAquarium) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal(isAquarium ? "ガラス水槽ディスプレイ" : "魚拓フレームディスプレイ").withStyle(ChatFormatting.AQUA));
        tip.add(
                Component.literal("場所: " + nonEmpty(d.world(), "world") + " (" + d.x() + ", " + d.y() + ", " + d.z() + ")")
                        .withStyle(ChatFormatting.GRAY));
        tip.add(
                Component.literal("格納数: " + d.fishCount() + " / " + Math.max(1, d.maxFish()) + "匹")
                        .withStyle(ChatFormatting.WHITE));
        if (!d.summaryFishName().isBlank()) {
            tip.add(
                    Component.literal("最大魚: " + d.summaryFishName() + " (" + fmtCm(d.maxSizeCm()) + ")")
                            .withStyle(ChatFormatting.GOLD));
        }
        tip.add(Component.literal("スニーク＋左クリックで本体と格納魚を安全回収").withStyle(ChatFormatting.YELLOW));
        return tip;
    }

    private List<Component> minigameTooltip() {
        boolean enabled = snapshot != null && snapshot.minigameEnabled();
        return List.of(
                Component.literal("引き上げミニゲーム: " + (enabled ? "ON" : "OFF"))
                        .withStyle(enabled ? ChatFormatting.GOLD : ChatFormatting.GRAY),
                Component.literal("Rare以上の魚でActionBarミニゲーム発動")
                        .withStyle(ChatFormatting.WHITE),
                Component.literal("成功でサイズ・売値UP（クリックでON/OFF切替）")
                        .withStyle(ChatFormatting.AQUA));
    }

    private List<Component> primaryActionTooltip() {
        return switch (snapshot.tab()) {
            case FishingSnapshot.TAB_DEX -> {
                MilestoneEntry m = firstClaimableMilestone();
                yield m != null
                        ? List.of(Component.literal(m.count() + "種達成報酬 ¥" + formatComma(m.rewardMinor()) + " を受取").withStyle(ChatFormatting.GREEN))
                        : List.of(Component.literal("図鑑の最新状態を再取得").withStyle(ChatFormatting.GOLD));
            }
            case FishingSnapshot.TAB_MARKET ->
                    List.of(Component.literal("インベントリ内の全カスタム魚を一括売却（本日残枠まで）").withStyle(ChatFormatting.GOLD));
            case FishingSnapshot.TAB_TOURNEY ->
                    List.of(
                            Component.literal(snapshot.tourney().active() ? "大会順位と残り時間を更新" : "10分間フィッシング大会の即時開始に投票")
                                    .withStyle(ChatFormatting.GOLD));
            default -> List.of(Component.literal("最新データへ更新").withStyle(ChatFormatting.GOLD));
        };
    }

    // ======================== Pagination & Helpers ========================

    private int currentPage() {
        return switch (snapshot.tab()) {
            case FishingSnapshot.TAB_MARKET -> marketPage;
            case FishingSnapshot.TAB_SHOP -> shopPage;
            case FishingSnapshot.TAB_RECORDS -> recordsPage;
            case FishingSnapshot.TAB_DEX -> dexPage;
            default -> 0;
        };
    }

    private void setCurrentPage(int page) {
        switch (snapshot.tab()) {
            case FishingSnapshot.TAB_MARKET -> marketPage = page;
            case FishingSnapshot.TAB_SHOP -> shopPage = page;
            case FishingSnapshot.TAB_RECORDS -> recordsPage = page;
            case FishingSnapshot.TAB_DEX -> dexPage = page;
            default -> {}
        }
    }

    private boolean showPagerControls() {
        if (snapshot == null) {
            return true;
        }
        String tab = snapshot.tab();
        if (FishingSnapshot.TAB_DEX.equals(tab)
                || FishingSnapshot.TAB_MARKET.equals(tab)
                || FishingSnapshot.TAB_RECORDS.equals(tab)) {
            return true;
        }
        return totalPages() > 1;
    }

    private int totalPages() {
        if (snapshot == null) {
            return 1;
        }
        return switch (snapshot.tab()) {
            case FishingSnapshot.TAB_DEX ->
                    Math.max(1, (snapshot.filteredDexEntries().size() + FishingLayoutMath.DEX_SLOTS_PER_PAGE - 1)
                            / FishingLayoutMath.DEX_SLOTS_PER_PAGE);
            case FishingSnapshot.TAB_MARKET ->
                    Math.max(1, (snapshot.inventoryFish().size() + FishingLayoutMath.DEX_SLOTS_PER_PAGE - 1)
                            / FishingLayoutMath.DEX_SLOTS_PER_PAGE);
            case FishingSnapshot.TAB_SHOP ->
                    Math.max(1, (snapshot.shopItems().size() + FishingLayoutMath.SHOP_CARD_COUNT - 1)
                            / FishingLayoutMath.SHOP_CARD_COUNT);
            case FishingSnapshot.TAB_RECORDS ->
                    Math.max(1, (snapshot.dexEntries().size() + FishingLayoutMath.DEFAULT_LIST_ROWS - 1)
                            / FishingLayoutMath.DEFAULT_LIST_ROWS);
            default -> 1;
        };
    }

    private void clampPages() {
        int dexPages =
                Math.max(1, (snapshot.filteredDexEntries().size() + FishingLayoutMath.DEX_SLOTS_PER_PAGE - 1)
                        / FishingLayoutMath.DEX_SLOTS_PER_PAGE);
        int mktPages =
                Math.max(1, (snapshot.inventoryFish().size() + FishingLayoutMath.DEX_SLOTS_PER_PAGE - 1)
                        / FishingLayoutMath.DEX_SLOTS_PER_PAGE);
        int shpPages =
                Math.max(1, (snapshot.shopItems().size() + FishingLayoutMath.SHOP_CARD_COUNT - 1)
                        / FishingLayoutMath.SHOP_CARD_COUNT);
        int recPages =
                Math.max(1, (snapshot.dexEntries().size() + FishingLayoutMath.DEFAULT_LIST_ROWS - 1)
                        / FishingLayoutMath.DEFAULT_LIST_ROWS);
        dexPage = Math.max(0, Math.min(dexPages - 1, dexPage));
        marketPage = Math.max(0, Math.min(mktPages - 1, marketPage));
        shopPage = Math.max(0, Math.min(shpPages - 1, shopPage));
        recordsPage = Math.max(0, Math.min(recPages - 1, recordsPage));
    }

    private MilestoneEntry firstClaimableMilestone() {
        for (MilestoneEntry m : snapshot.milestones()) {
            if (m.claimable() && !m.claimed()) {
                return m;
            }
        }
        return null;
    }

    private List<DexEntry> sortedRecords() {
        List<DexEntry> copy = new ArrayList<>(snapshot.dexEntries());
        copy.sort(
                Comparator.comparing((DexEntry e) -> e.recordSizeCm() <= 0.0)
                        .thenComparing(Comparator.comparingDouble(DexEntry::recordSizeCm).reversed()));
        return copy;
    }

    private long generation() {
        return snapshot == null ? 0L : snapshot.generation();
    }

    private static String defaultHintForTab(String tab) {
        return switch (tab) {
            case FishingSnapshot.TAB_MARKET -> "魚アイコンをクリックで個別売却 · 右下で一括売却";
            case FishingSnapshot.TAB_SHOP -> "カードをクリックして釣り餌・水槽・魚拓を購入";
            case FishingSnapshot.TAB_RECORDS -> "行をクリックすると左に詳細表示 · サーバー歴代1位一覧";
            case FishingSnapshot.TAB_TOURNEY -> "毎時00分自動開催 · 待機中は投票で即時開始可能";
            case FishingSnapshot.TAB_TANKS -> "スニーク＋左クリックで設置済みの水槽・魚拓を回収";
            default -> "魚タイルで詳細選択 · 下のボタンでレア度絞り込み · ESCで閉じる";
        };
    }

    private static String filterTooltipLabel(String filterId) {
        return switch (filterId) {
            case FishingSnapshot.FILTER_COMMON -> "Common (20種)";
            case FishingSnapshot.FILTER_UNCOMMON -> "Uncommon (19種)";
            case FishingSnapshot.FILTER_RARE -> "Rare (14種)";
            case FishingSnapshot.FILTER_EPIC -> "Epic (11種)";
            case FishingSnapshot.FILTER_LEGENDARY -> "Legendary (3種)";
            default -> "全レア度 (67種)";
        };
    }

    private static String rarityShortCode(String rarity) {
        return switch (FishingSnapshot.normalizeRarity(rarity)) {
            case FishingSnapshot.FILTER_UNCOMMON -> "U";
            case FishingSnapshot.FILTER_RARE -> "R";
            case FishingSnapshot.FILTER_EPIC -> "E";
            case FishingSnapshot.FILTER_LEGENDARY -> "L";
            default -> "C";
        };
    }

    private static String rarityLabelJa(String rarity) {
        return switch (FishingSnapshot.normalizeRarity(rarity)) {
            case FishingSnapshot.FILTER_UNCOMMON -> "アンコモン";
            case FishingSnapshot.FILTER_RARE -> "レア";
            case FishingSnapshot.FILTER_EPIC -> "エピック";
            case FishingSnapshot.FILTER_LEGENDARY -> "伝説";
            default -> "コモン";
        };
    }

    private static ChatFormatting rarityFormatting(String rarity) {
        return switch (FishingSnapshot.normalizeRarity(rarity)) {
            case FishingSnapshot.FILTER_UNCOMMON -> ChatFormatting.GREEN;
            case FishingSnapshot.FILTER_RARE -> ChatFormatting.AQUA;
            case FishingSnapshot.FILTER_EPIC -> ChatFormatting.LIGHT_PURPLE;
            case FishingSnapshot.FILTER_LEGENDARY -> ChatFormatting.GOLD;
            default -> ChatFormatting.WHITE;
        };
    }

    private static int rarityAccent(String rarity) {
        return switch (FishingSnapshot.normalizeRarity(rarity)) {
            case FishingSnapshot.FILTER_UNCOMMON -> 0xFF3A7D44;
            case FishingSnapshot.FILTER_RARE -> 0xFF247870;
            case FishingSnapshot.FILTER_EPIC -> 0xFF6E4494;
            case FishingSnapshot.FILTER_LEGENDARY -> McUiPalette.TAB_ACTIVE_GOLD;
            default -> McUiPalette.ACCENT_NONE;
        };
    }

    private static int shopCategoryAccent(String category) {
        if (category == null) {
            return HEADER_ACCENT_TEAL;
        }
        return switch (category.trim().toUpperCase(Locale.ROOT)) {
            case "DISPLAY", "TANK", "GYOTAKU" -> 0xFFA66321;
            default -> HEADER_ACCENT_TEAL;
        };
    }

    private static String fmtCm(double cm) {
        return String.format(Locale.ROOT, "%.1f cm", Math.max(0.0, cm));
    }

    private static String fmtKg(double kg) {
        return String.format(Locale.ROOT, "%.2f kg", Math.max(0.0, kg));
    }

    private static String fmtScore(double score) {
        return String.format(Locale.ROOT, "%.1f", Math.max(0.0, score));
    }

    private static String formatComma(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(Math.max(0L, value));
    }

    /**
     * Gate 3 (patrol P1-4): unified shop price in minor units. Bait and equipment rows both
     * carry {@code priceMinor} (coins * 100); equipment rows bind the quote price via {@code
     * expectedPriceMinor} when present.
     */
    private static long shopPriceMinor(ShopItemEntry item) {
        if (item == null) {
            return 0L;
        }
        if (item.equipment() && item.expectedPriceMinor() > 0L) {
            return item.expectedPriceMinor();
        }
        return Math.max(0L, item.priceMinor());
    }

    /** Displays a minor-unit shop price back in coins: {@code priceMinor / 100} C. */
    private static String formatShopPriceCoins(ShopItemEntry item) {
        return formatComma(shopPriceMinor(item) / 100L) + "C";
    }

    private static String formatCompact(long value) {
        long v = Math.max(0L, value);
        if (v >= 100_000L) {
            return (v / 1_000L) + "k";
        }
        if (v >= 10_000L) {
            return String.format(Locale.ROOT, "%.1fk", v / 1000.0).replace(".0k", "k");
        }
        return formatComma(v);
    }

    private static String formatMilestoneCompact(long value) {
        long v = Math.max(0L, value);
        if (v >= 1_000L) {
            return String.format(Locale.ROOT, "%.1fk", v / 1000.0).replace(".0k", "k");
        }
        return formatComma(v);
    }

    private static String formatDuration(int sec) {
        int s = Math.max(0, sec);
        int min = s / 60;
        int rem = s % 60;
        return String.format(Locale.ROOT, "%d:%02d", min, rem);
    }

    private static String nonEmpty(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
    }

    private void drawMiniStatusPill(
            GuiGraphicsExtractor g, String text, int x, int y, int w, int h, int textArgb) {
        g.fill(x, y, x + w, y + h, McUiPalette.MICRO_TAG_BG);
        g.outline(x, y, w, h, McUiPalette.MICRO_TAG_SHADOW);
        String shown = trim(text, Math.max(4, w - 4));
        int tw = font.width(shown);
        int tx = x + Math.max(1, (w - tw) / 2);
        int ty = y + Math.max(1, (h - 7) / 2);
        g.text(font, shown, tx, ty, textArgb, true);
    }

    private void drawWrappedLightText(
            GuiGraphicsExtractor g, String text, int x, int y, int w, int h, int color) {
        if (text == null || text.isEmpty() || w <= 8 || h <= 6) {
            return;
        }
        int maxW = Math.max(12, w);
        List<FormattedCharSequence> lines = font.split(Component.literal(text), maxW);
        int lineH = 9;
        int maxLines = Math.max(1, h / lineH);
        g.enableScissor(x, y, x + w, y + h);
        try {
            int shown = Math.min(lines.size(), maxLines);
            for (int i = 0; i < shown; i++) {
                g.text(font, lines.get(i), x, y + i * lineH, color, false);
            }
        } finally {
            g.disableScissor();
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

    private static ItemStack resolveFishStack(String fishId, String material) {
        ItemStack stack = resolveItemStack(material, Items.COD);
        String modelPath = FishingCustomModels.modelPathForFishId(fishId);
        if (modelPath != null) {
            stack.set(
                    DataComponents.ITEM_MODEL,
                    Identifier.fromNamespaceAndPath(FishingCustomModels.MODEL_NAMESPACE, modelPath));
        }
        return stack;
    }

    private static ItemStack resolveShopStack(String material) {
        return resolveItemStack(material, Items.PAPER);
    }

    private static ItemStack resolveItemStack(String material, Item fallback) {
        if (material == null || material.isBlank()) {
            return new ItemStack(fallback);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(fallback);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(fallback);
        if (item == Items.AIR) {
            item = fallback;
        }
        return new ItemStack(item);
    }

    // ======================== clientBot Test Helpers ========================

    public void switchTabForTest(String tab) {
        switchTab(tab);
    }

    public void selectFishForTest(String fishId) {
        onSelectFish(fishId);
    }

    public void setFilterForTest(String filter) {
        onSelectFilter(filter);
    }

    public void setHoveredDexSlotForTest(Integer slotIndex) {
        this.testHoveredDexIdx = slotIndex;
    }

    /**
     * Light-stone disabled button matching {@link McLightDisabledButton} with clean label fitting.
     */
    private static final class FishingStoneButton extends Button {
        private final Supplier<List<Component>> tooltipSupplier;

        FishingStoneButton(
                int x,
                int y,
                int width,
                int height,
                Component message,
                OnPress onPress,
                Supplier<List<Component>> tooltipSupplier) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.tooltipSupplier = tooltipSupplier;
        }

        List<Component> tooltipLines() {
            return tooltipSupplier == null ? List.of() : tooltipSupplier.get();
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            Font font = Minecraft.getInstance().font;
            String label = getMessage().getString();
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            if (this.active) {
                this.extractDefaultSprite(g);
                int textCol = this.isHoveredOrFocused() ? 0xFFFFFFA0 : 0xFFFFFFFF;
                drawButtonLabel(g, font, label, x, y, w, h, textCol, true);
                return;
            }
            g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
            g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
            if (w >= 4 && h >= 4) {
                g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
                g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.DISABLED_BTN_DARK);
            }
            drawButtonLabel(g, font, label, x, y, w, h, McUiPalette.TEXT_ON_DISABLED, false);
        }

        private static void drawButtonLabel(
                GuiGraphicsExtractor g,
                Font font,
                String label,
                int x,
                int y,
                int w,
                int h,
                int color,
                boolean shadow) {
            int maxW = Math.max(8, w - 4);
            int rawW = font.width(label);
            if (rawW <= maxW) {
                int tx = x + Math.max(2, (w - rawW) / 2);
                int ty = y + Math.max(1, (h - 8) / 2);
                g.text(font, label, tx, ty, color, shadow);
                return;
            }
            float scale = Math.max(0.72f, maxW / (float) rawW);
            String shown = label;
            if (rawW * scale > maxW) {
                String ell = "…";
                int limit = Math.max(4, (int) Math.floor((maxW - font.width(ell) * scale) / scale));
                shown = font.plainSubstrByWidth(label, limit, false) + ell;
            }
            float scaledW = font.width(shown) * scale;
            float scaledH = 7.0f * scale;
            float tx = x + Math.max(2.0f, (w - scaledW) * 0.5f);
            float ty = y + Math.max(1.0f, (h - scaledH) * 0.5f);
            var pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(tx, ty);
                pose.scale(scale, scale);
                g.text(font, shown, 0, 0, color, shadow);
            } finally {
                pose.popMatrix();
            }
        }
    }
}

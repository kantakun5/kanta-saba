package dev.fugu.companion.fabric.client.cooking;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.cooking.CookingClientState;
import dev.fugu.companion.client.cooking.CookingLayoutMath;
import dev.fugu.companion.client.cooking.CookingLayoutMath.Layout;
import dev.fugu.companion.client.cooking.CookingLayoutMath.Rect;
import dev.fugu.companion.client.cooking.CookingSnapshot;
import dev.fugu.companion.client.cooking.CookingSnapshot.AiDexItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.ClassicItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.CustomArt;
import dev.fugu.companion.client.cooking.CookingSnapshot.DailyRequest;
import dev.fugu.companion.client.cooking.CookingSnapshot.GuideEntry;
import dev.fugu.companion.client.cooking.CookingSnapshot.JournalMilestone;
import dev.fugu.companion.client.cooking.CookingSnapshot.ShopItem;
import dev.fugu.companion.client.cooking.CookingSnapshot.Studio;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder;
import dev.fugu.companion.client.cooking.DishVoxelMeshBuilder.DishMesh;
import dev.fugu.companion.client.cooking.DishVoxelSpec;
import dev.fugu.companion.client.media.ClipboardImageReader;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.OsImageDialog;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.ArrayList;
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
import net.minecraft.client.renderer.RenderPipelines;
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
 * Plan C Minecraft-native 2-container cooking terminal (442x256): slim left dock with a
 * lantern wood-stall 360-degree preview stage plus parchment inspector, and a right stone
 * tray with 6 seamless Creative-style tabs (定番図鑑 / AI創作 / シェフ相談 / 見た目 /
 * ショップ / 食卓・設定).
 */
public final class FuguCookingScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int HEADER_ACCENT_FOOD = McUiPalette.traderAccent("food");
    private static final long ACTION_DEBOUNCE_MS = 200L;
    private static final float PREVIEW_DEFAULT_YAW = -32f;
    private static final float PREVIEW_DEFAULT_PITCH = 22f;
    private static final float AUTO_ROTATE_DEG_PER_MS = 0.02f;
    private static final int MAX_PNG_BYTES = 65_536;

    // B-262 shop sub-views (local state only; the 6 bottom tabs stay unchanged).
    static final String SHOP_SUBVIEW_SEASONING_UTENSILS = "seasoning_utensils";
    static final String SHOP_SUBVIEW_SEED_DAILY = "seed_daily";
    static final String SHOP_SUBVIEW_GUIDE = "guide";
    static final String[] SHOP_SUBVIEW_IDS = {
        SHOP_SUBVIEW_SEASONING_UTENSILS, SHOP_SUBVIEW_SEED_DAILY, SHOP_SUBVIEW_GUIDE
    };
    static final String[] SHOP_SUBVIEW_LABELS = {"調味料・器具", "種・デイリー", "食材ガイド"};
    static final int SHOP_SUBTAB_HEIGHT = 12;
    static final int SHOP_SUBTAB_GAP = 3;
    /** Default guide rows per page; narrower wells drop to 3 (or 2) via {@link #guidePageSize}. */
    static final int GUIDE_PAGE_SIZE = 4;
    static final int GUIDE_ROW_GAP = 3;
    static final int GUIDE_PAGER_HEIGHT = 14;
    /** Guide text starts at rowY+2 and uses 9px line spacing (the MC font line height). */
    static final int GUIDE_TEXT_TOP = 2;
    static final int GUIDE_LINE_HEIGHT = 9;

    private static final String[] VESSEL_IDS = {
        "board", "plate", "ramen", "skillet", "donabe", "cauldron", "parfait", "none"
    };
    private static final String[] VESSEL_LABELS = {"板", "皿", "丼", "鉄板", "土鍋", "大釜", "グラス", "なし"};

    private final Screen parent;
    private CookingSnapshot snapshot;
    private Layout layout;
    private String localTabOverride;
    private String localFeedback = "";
    private String localFeedbackTone = CookingSnapshot.TONE_INFO;
    private boolean closeNotified;
    private boolean serverInitiatedClose;
    private boolean transitioningOut;
    private long transitioningOutAtMs;
    private boolean renderWarned;
    private long lastActionClickMs;
    private int classicPage;
    private int aiPage;
    private int studioPage;
    private String shopSubView = SHOP_SUBVIEW_SEASONING_UTENSILS;
    private int guidePage;
    private int studioVisibleRows = 4;
    private String selectedClassicDishId = "";
    private float previewYaw = PREVIEW_DEFAULT_YAW;
    private float previewPitch = PREVIEW_DEFAULT_PITCH;
    private boolean autoRotate = true;
    private boolean draggingStage;
    private long lastTickMs;
    private long deleteConfirmUntilMs;
    private String deleteConfirmKey = "";
    private volatile boolean pngBusy;
    // Local fallback preview delegates its GPU texture to the shared preview stage in
    // CookingVisualGpuCache (released on clear/reload there), so this screen only caches
    // the built vessel mesh instance — no screen-owned GPU texture, hence no leak.
    private DishMesh fallbackMesh;
    private String fallbackCacheKey = "";

    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<TooltipBox> hoverTooltips = new ArrayList<>();

    private final McCreativeTabButton[] tabButtons = new McCreativeTabButton[CookingLayoutMath.TAB_COUNT];
    private CookingStoneButton backBtn;
    private McLightDisabledButton prevBtn;
    private McLightDisabledButton nextBtn;
    private CookingStoneButton primaryActionBtn;

    private record ClickBox(Rect rect, Runnable onClick) {}

    private record TooltipBox(Rect rect, List<Component> lines) {}

    private record InspectorInfo(
            String name, String sub, List<String> lines, ItemStack icon, String visualKey, String vessel) {}

    public FuguCookingScreen(Screen parent) {
        super(Component.literal("グルメ料理"));
        this.parent = parent;
        this.snapshot = CookingClientState.get().snapshot();
    }

    // ------------------------------------------------------------------ snapshot / hooks

    public void onSnapshotUpdated(CookingSnapshot updated) {
        if (updated == null) {
            return;
        }
        this.snapshot = updated;
        this.localTabOverride = null;
        if (updated.open()) {
            this.transitioningOut = false;
            this.transitioningOutAtMs = 0L;
        }
        this.classicPage = updated.classicDex().page();
        this.aiPage = updated.aiDex().page();
        if (!updated.notice().isBlank()) {
            this.localFeedback = "";
            this.localFeedbackTone = CookingSnapshot.TONE_INFO;
        }
        if (System.currentTimeMillis() > deleteConfirmUntilMs) {
            resetDeleteConfirm();
        } else if (!deleteConfirmKey.isBlank()
                && !deleteConfirmKey.equals(updated.studio().targetVisualKey())) {
            // Studio target changed under the armed confirmation: disarm immediately.
            resetDeleteConfirm();
        }
        clampPages();
        syncWidgets();
    }

    /** Called when the visual GPU cache changed (arrival / moderation deletion). */
    public void onVisualCacheUpdated() {
        // Preview/icon rendering pulls from the cache every frame (change-detected inside),
        // so a deleted visual disappears on the next frame without extra bookkeeping here.
        fallbackMesh = null;
        fallbackCacheKey = "";
    }

    /** Alias for {@link #onVisualCacheUpdated()} (Wave 2B contract name). */
    public void onVisualCacheChanged() {
        onVisualCacheUpdated();
    }

    public void markClosedByServer() {
        this.serverInitiatedClose = true;
        this.closeNotified = true;
    }

    public CookingSnapshot snapshot() {
        return snapshot;
    }

    public String currentTab() {
        return effectiveTab();
    }

    public void selectTabForTest(String tab) {
        switchTab(tab);
    }

    public void setPreviewRotationForTest(float yaw, float pitch) {
        this.previewYaw = yaw;
        this.previewPitch = pitch;
        this.autoRotate = false;
    }

    /** Alias for {@link #setPreviewRotationForTest(float, float)} (Wave 2B contract name). */
    public void setPreviewAnglesForTest(float yawDeg, float pitchDeg) {
        setPreviewRotationForTest(yawDeg, pitchDeg);
    }

    /** Alias for {@link #currentTab()} (Wave 2B contract name). */
    public String activeTab() {
        return effectiveTab();
    }

    public float previewYaw() {
        return previewYaw;
    }

    public float previewPitch() {
        return previewPitch;
    }

    private String effectiveTab() {
        if (localTabOverride != null && !localTabOverride.isBlank()) {
            return localTabOverride;
        }
        return snapshot == null ? CookingSnapshot.TAB_CLASSIC : snapshot.tab();
    }

    private long generation() {
        return snapshot == null ? 0L : snapshot.generation();
    }

    private void resetDeleteConfirm() {
        deleteConfirmUntilMs = 0L;
        deleteConfirmKey = "";
    }

    /** Arms the outgoing-transition lock with its 2.5s auto-release timestamp. */
    private void beginTransitionOut() {
        transitioningOut = true;
        transitioningOutAtMs = System.currentTimeMillis();
        syncWidgets();
    }

    // ------------------------------------------------------------------ init / widgets

    @Override
    protected void init() {
        super.init();
        if (snapshot == null || !CookingClientState.get().hasSnapshot()) {
            snapshot = CookingClientState.get().snapshot();
        }
        layout = CookingLayoutMath.compute(width, height);
        transitioningOut = false;
        transitioningOutAtMs = 0L;
        autoRotate = !FovClientSettings.reduceMotion();
        lastTickMs = System.currentTimeMillis();

        for (int i = 0; i < CookingLayoutMath.TAB_COUNT; i++) {
            Rect tr = layout.tabRect(i);
            final String tabId = CookingLayoutMath.tabId(i);
            tabButtons[i] =
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    tr.x(),
                                    tr.y(),
                                    tr.width(),
                                    tr.height(),
                                    Component.literal(CookingLayoutMath.tabLabel(i)),
                                    b -> switchTab(tabId),
                                    () -> tabId.equals(effectiveTab())));
        }

        Rect backRect = layout.menuBackBtn();
        backBtn =
                addRenderableWidget(
                        new CookingStoneButton(
                                backRect.x(),
                                backRect.y(),
                                backRect.width(),
                                backRect.height(),
                                Component.literal("← メニュー"),
                                b -> onBackToMenu(),
                                () -> {
                                    String lockReason = HubMenuReturnGuard.lockReason(this);
                                    if (lockReason != null && !lockReason.isBlank()) {
                                        return List.of(
                                                Component.literal(lockReason).withStyle(ChatFormatting.GOLD));
                                    }
                                    return List.of(
                                            Component.literal("料理UIを閉じてメニューへ戻る")
                                                    .withStyle(ChatFormatting.GOLD));
                                }));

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
                        new CookingStoneButton(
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
        if (backBtn != null) {
            boolean canBack = !transitioningOut && HubMenuReturnGuard.canLeaveForMenu(this);
            backBtn.active = canBack;
            backBtn.setTooltip(canBack ? null : HubBackButtons.buildTooltip(this, null));
        }
        boolean showPager = showPagerControls();
        int cur = currentPage();
        int total = totalPages();
        if (prevBtn != null) {
            prevBtn.visible = showPager;
            prevBtn.active = showPager && !transitioningOut && cur > 0;
        }
        if (nextBtn != null) {
            nextBtn.visible = showPager;
            nextBtn.active = showPager && !transitioningOut && cur + 1 < total;
        }
        if (primaryActionBtn != null) {
            String label;
            boolean active;
            switch (effectiveTab()) {
                case CookingSnapshot.TAB_CLASSIC -> {
                    JournalMilestone claimable = firstClaimableMilestone();
                    if (claimable != null) {
                        label = "手帳報酬を受取";
                        active = true;
                    } else {
                        label =
                                "手帳 "
                                        + snapshot.chefJournal().completedCount()
                                        + "/"
                                        + Math.max(1, snapshot.chefJournal().milestones().size());
                        active = false;
                    }
                }
                case CookingSnapshot.TAB_AI -> {
                    AiDexItem selectedAi = snapshot.selectedAiItem();
                    boolean canEditAi = selectedAi != null && selectedAi.canEditVisual();
                    active = canEditAi;
                    label = canEditAi ? "見た目編集" : (selectedAi != null ? "閲覧のみ" : "AI料理なし");
                }
                case CookingSnapshot.TAB_CONSULT -> {
                    if (snapshot.chefConsult().loading()) {
                        label = "相談中…";
                        active = false;
                    } else if (snapshot.chefConsult().aiCooldownSec() > 0) {
                        label = "あと" + snapshot.chefConsult().aiCooldownSec() + "秒";
                        active = false;
                    } else {
                        // The footer primary action is the single consult entry point;
                        // the consult tab itself draws no second consult button.
                        label = "シェフに相談（残" + snapshot.chefConsult().aiRemainingToday() + "）";
                        active = true;
                    }
                }
                case CookingSnapshot.TAB_STUDIO -> {
                    if (snapshot.studio().generationInFlight()) {
                        label = "生成中…";
                        active = false;
                    } else if (snapshot.studio().targetComboHash().isBlank()
                            && snapshot.studio().targetVisualKey().isBlank()) {
                        label = "AI料理を選択";
                        active = false;
                    } else {
                        label = studioGenerateAiLabel();
                        active = studioCanGenerateAi();
                    }
                }
                case CookingSnapshot.TAB_SHOP -> {
                    boolean traderOpen = snapshot.shop().foodTraderUnlocked() || snapshot.player().foodTraderUnlocked();
                    active = true;
                    label = traderOpen ? "マロン商店へ" : "マロンのお店を開く";
                }
                case CookingSnapshot.TAB_SETTINGS -> {
                    label = "旧チェストGUI";
                    active = true;
                }
                default -> {
                    label = "更新";
                    active = false;
                }
            }
            primaryActionBtn.setMessage(Component.literal(label));
            primaryActionBtn.active = active && !transitioningOut;
        }
    }

    // ------------------------------------------------------------------ rendering

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = CookingClientState.get().snapshot();
            }
            if (layout == null) {
                layout = CookingLayoutMath.compute(width, height);
                syncWidgets();
            }
            clickBoxes.clear();
            hoverTooltips.clear();

            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            renderLeftDock(g, mouseX, mouseY);
            renderRightHeader(g);
            renderNoticeBar(g);

            Rect cw = layout.rightContentWell();
            McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.WELL_BG);

            switch (effectiveTab()) {
                case CookingSnapshot.TAB_AI -> renderAiTab(g, mouseX, mouseY);
                case CookingSnapshot.TAB_CONSULT -> renderConsultTab(g, mouseX, mouseY);
                case CookingSnapshot.TAB_STUDIO -> renderStudioTab(g, mouseX, mouseY);
                case CookingSnapshot.TAB_SHOP -> renderShopTab(g, mouseX, mouseY);
                case CookingSnapshot.TAB_SETTINGS -> renderSettingsTab(g, mouseX, mouseY);
                default -> renderClassicTab(g, mouseX, mouseY);
            }

            renderPageIndicator(g);
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            List<Component> tooltip = findHoveredWidgetTooltip(mouseX, mouseY);
            if (tooltip == null) {
                tooltip = findCustomTooltip(mouseX, mouseY);
            }
            if (tooltip != null && !tooltip.isEmpty()) {
                g.setComponentTooltipForNextFrame(font, tooltip, mouseX, mouseY);
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguCookingScreen render failed", t);
            }
        }
    }

    // ======================== Left dock ========================

    private void renderLeftDock(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect lh = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(g, lh.x(), lh.y(), lh.width(), lh.height(), HEADER_ACCENT_FOOD);
        int ty = lh.y() + Math.max(2, (lh.height() - 8) / 2);
        String rank = "Lv." + Math.max(0, snapshot.player().rankLevel());
        int rankW = font.width(rank);
        g.text(
                font,
                trim("グルメ料理", Math.max(20, lh.width() - rankW - 16)),
                lh.x() + 9,
                ty,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        g.text(font, rank, lh.right() - 5 - rankW, ty, McUiPalette.DARK_GOLD, true);

        renderStage(g, mouseX, mouseY);
        renderInspector(g);
    }

    private void renderStage(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect st = layout.stageRect();
        McGuiChrome.drawLanternWoodStall(g, st.x(), st.y(), st.width(), st.height());
        InspectorInfo info = inspectorInfo();

        Identifier previewTex = null;
        if (info.visualKey() != null && !info.visualKey().isBlank()) {
            // resolve3dMesh fires a debounced REQUEST_VISUAL when the visual has not arrived
            // yet; renderPreviewTexture then rasterizes into the shared preview-stage texture.
            DishMesh mesh = CookingVisualGpuCache.get().resolve3dMesh(info.visualKey());
            if (mesh != null) {
                previewTex =
                        CookingVisualGpuCache.get()
                                .renderPreviewTexture(info.visualKey(), mesh, previewYaw, previewPitch);
            }
        }
        if (previewTex == null) {
            previewTex = fallbackPreviewTexture(info);
        }
        int size = Math.max(16, Math.min(st.width(), st.height() - 16) - 2);
        int px = st.x() + (st.width() - size) / 2;
        int py = st.y() + Math.max(6, (st.height() - size) / 2 - 4);
        if (previewTex != null) {
            g.blit(
                    RenderPipelines.GUI_TEXTURED,
                    previewTex,
                    px,
                    py,
                    0f,
                    0f,
                    size,
                    size,
                    CookingVisualGpuCache.PREVIEW_SIZE,
                    CookingVisualGpuCache.PREVIEW_SIZE,
                    CookingVisualGpuCache.PREVIEW_SIZE,
                    CookingVisualGpuCache.PREVIEW_SIZE);
        } else if (info.icon() != null && !info.icon().isEmpty()) {
            // Custom visual not arrived yet (or none): 2.0x item icon fallback.
            int iconPx = Math.min(size, 40);
            drawScaledItem(g, info.icon(), px + (size - iconPx) / 2, py + (size - iconPx) / 2, iconPx / 16f);
        } else {
            drawScaledItem(g, new ItemStack(Items.COOKED_BEEF), px + (size - 32) / 2, py + (size - 32) / 2, 2f);
        }

        // Stage controls: auto-rotate toggle (left) and rotation reset (right). The chips
        // split the stage width 58:42 with short labels so neither ON/OFF nor the reset
        // action ever ellipsizes to "回転..." / "リ..." at any GUI scale.
        if (st.height() >= 34 && st.width() >= 56) {
            int[] chipWidths = stageChipWidths(st.width());
            Rect autoRect = new Rect(st.x() + 3, st.bottom() - 13, chipWidths[0], 10);
            Rect resetRect = new Rect(autoRect.right() + 3, st.bottom() - 13, chipWidths[1], 10);
            drawStageChip(g, autoRect, stageAutoRotateLabel(autoRotate), autoRect.contains(mouseX, mouseY));
            drawStageChip(g, resetRect, stageResetLabel(), resetRect.contains(mouseX, mouseY));
            clickBoxes.add(
                    new ClickBox(
                            autoRect,
                            () -> {
                                if (!autoRotate && FovClientSettings.reduceMotion()) {
                                    // reduceMotion would silently freeze rotation; stay OFF and say why.
                                    autoRotate = false;
                                    setLocalFeedback(
                                            "動きを減らす設定が有効なため自動回転できません",
                                            CookingSnapshot.TONE_WARN);
                                    return;
                                }
                                autoRotate = !autoRotate;
                                setLocalFeedback(
                                        autoRotate ? "360°自動回転: ON" : "360°自動回転: OFF",
                                        CookingSnapshot.TONE_INFO);
                            }));
            clickBoxes.add(
                    new ClickBox(
                            resetRect,
                            () -> {
                                previewYaw = PREVIEW_DEFAULT_YAW;
                                previewPitch = PREVIEW_DEFAULT_PITCH;
                            }));
            hoverTooltips.add(
                    new TooltipBox(
                            st,
                            List.of(
                                    Component.literal("ドラッグで360°回転").withStyle(ChatFormatting.GOLD),
                                    Component.literal("マウスドラッグでぐるぐる回せます")
                                            .withStyle(ChatFormatting.WHITE))));
        }
    }

    /**
     * Vessel-based 3D fallback preview (128x128) for dishes whose custom visual has not arrived
     * yet: builds the preset vessel mesh locally (cached by vessel+name so the mesh instance is
     * stable) and delegates rasterization/GPU ownership to the shared preview stage in {@link
     * CookingVisualGpuCache#renderPreviewTexture(String, DishMesh, float, float)}. That stage
     * re-rasterizes only when tag/mesh/yaw/pitch change and its single texture is released by the
     * cache on clear/reload, so this screen owns no GPU texture and cannot leak one. Returns
     * {@code null} (vanilla icon fallback) on any failure.
     */
    private Identifier fallbackPreviewTexture(InspectorInfo info) {
        if (minecraft == null) {
            return null;
        }
        String vessel = info.vessel() == null || info.vessel().isBlank() ? "plate" : info.vessel();
        String cacheKey = vessel.trim().toLowerCase(Locale.ROOT) + "|" + (info.name() == null ? "" : info.name());
        try {
            if (fallbackMesh == null || !cacheKey.equals(fallbackCacheKey)) {
                fallbackMesh =
                        DishVoxelMeshBuilder.buildFromVoxel(DishVoxelSpec.ofVessel(vessel, info.name()));
                fallbackCacheKey = cacheKey;
            }
            return CookingVisualGpuCache.get()
                    .renderPreviewTexture("fallback:" + cacheKey, fallbackMesh, previewYaw, previewPitch);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String inferVesselFromStation(String station) {
        String s = station == null ? "" : station.trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "skillet", "iron_skillet" -> "skillet";
            case "cutting_board" -> "board";
            case "cauldron" -> "cauldron";
            case "smoker_hearth" -> "donabe";
            case "cafe_counter" -> "parfait";
            default -> "plate";
        };
    }

    /** Short auto-rotate chip label that always fits its chip (never "回転..."). */
    static String stageAutoRotateLabel(boolean on) {
        return on ? "自動:ON" : "自動:OFF";
    }

    /** Short rotation-reset chip label that always fits its chip (never "リ..."). */
    static String stageResetLabel() {
        return "戻す";
    }

    /**
     * Stage chip widths {@code {auto, reset}} for a stage of the given width: the two chips
     * plus their 3px outer padding and 3px gap exactly fill the stage, splitting the usable
     * width roughly 58:42 so the longer auto-rotate label keeps the larger share.
     */
    static int[] stageChipWidths(int stageWidth) {
        int avail = Math.max(20, stageWidth - 9);
        int autoW = Math.max(30, avail * 58 / 100);
        autoW = Math.min(autoW, Math.max(16, avail - 16));
        int resetW = Math.max(1, avail - autoW);
        return new int[] {autoW, resetW};
    }

    private void drawStageChip(GuiGraphicsExtractor g, Rect r, String label, boolean hovered) {
        // Hover stays a dark surface so the white DARK_TEXT_PRIMARY label keeps WCAG AA contrast.
        g.fill(r.x(), r.y(), r.right(), r.bottom(), hovered ? McUiPalette.STAGE_CHIP_HOVER_BG : McUiPalette.STAGE_CHIP_BG);
        g.outline(r.x(), r.y(), r.width(), r.height(), McUiPalette.MICRO_TAG_SHADOW);
        String shown = trim(label, Math.max(6, r.width() - 4));
        int tw = font.width(shown);
        g.text(
                font,
                shown,
                r.x() + Math.max(1, (r.width() - tw) / 2),
                r.y() + 1,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);
    }

    /**
     * Short {@code ★N} badge at the tile's top-right corner, scaled down so it never overlaps
     * the centered 18x18 {@code slotIconRect} icon area at standard tile sizes.
     */
    private void drawStarBadge(GuiGraphicsExtractor g, Rect c, int stars) {
        String shown = "★" + Math.max(0, stars);
        float scale = 0.65f;
        float scaledW = font.width(shown) * scale;
        float tx = c.right() - 2f - scaledW;
        float ty = c.y() + 2f;
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(tx, ty);
            pose.scale(scale, scale);
            g.text(font, shown, 0, 0, CookingLayoutMath.synergyColorOnLight(stars), false);
        } finally {
            pose.popMatrix();
        }
    }

    private void renderInspector(GuiGraphicsExtractor g) {
        Rect ir = layout.inspectorRect();
        McGuiChrome.drawParchmentSpeechBox(g, ir.x(), ir.y(), ir.width(), ir.height(), ir.x() + 10, false, false);
        InspectorInfo info = inspectorInfo();
        int x = ir.x() + 5;
        int w = Math.max(24, ir.width() - 10);
        int y = ir.y() + 4;
        int maxBottom = ir.bottom() - 3;
        g.text(font, trim(info.name(), w), x, y, McUiPalette.INK_AMBER, false);
        y += 10;
        if (y + 8 <= maxBottom && !info.sub().isBlank()) {
            g.text(font, trim(info.sub(), w), x, y, McUiPalette.INK_PRIMARY, false);
            y += 10;
        }
        // Wrap inspector lines (buffs / daily special / ingredients) instead of ellipsizing
        // them mid-word. Continuation lines yield to later entries so every entry still
        // gets its first line inside the parchment card at short heights.
        for (int li = 0; li < info.lines().size(); li++) {
            String line = info.lines().get(li);
            if (line.isBlank()) {
                continue;
            }
            int remainingAfter = info.lines().size() - li - 1;
            List<String> wrapped = wrapLines(line, w);
            int toShow = Math.min(2, wrapped.size());
            for (int j = 0; j < toShow; j++) {
                if (y + 8 > maxBottom) {
                    break;
                }
                if (j > 0 && y + 10 + remainingAfter * 10 > maxBottom) {
                    break;
                }
                g.text(font, wrapped.get(j), x, y, McUiPalette.INK_SECONDARY, false);
                y += 10;
            }
        }
    }

    private InspectorInfo inspectorInfo() {
        String tab = effectiveTab();
        if (CookingSnapshot.TAB_AI.equals(tab)) {
            AiDexItem sel = snapshot.selectedAiItem();
            if (sel != null) {
                return new InspectorInfo(
                        nonEmpty(sel.dishName(), "AI創作料理"),
                        starsText(sel.synergy()) + (sel.bizarre() ? " （奇抜）" : ""),
                        List.of(
                                "器: " + vesselLabel(sel.vessel()) + " / " + nonEmpty(sel.stationName(), sel.station()),
                                "食材: " + joinTrim(sel.ingredients()),
                                nonEmpty(shortenBuffSummary(sel.buffsSummary()), sel.comment()),
                                "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale())),
                        vesselFallbackStack(sel.vessel()),
                        sel.visualKey(),
                        sel.vessel());
            }
            // No AI dish yet: dedicated empty state. Never fall through to the classic
            // branch, which would resurrect the previous tab's dish (e.g. ふぐ刺し).
            return new InspectorInfo(
                    "AI創作料理はまだありません",
                    "自由な食材で創作料理",
                    List.of(
                            "調理するとここに記録されます",
                            "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale())),
                    new ItemStack(Items.PAPER),
                    "",
                    "plate");
        } else if (CookingSnapshot.TAB_CONSULT.equals(tab)) {
            var consult = snapshot.chefConsult();
            String name =
                    consult.suggestedDishName().isBlank() ? "シェフ相談" : consult.suggestedDishName();
            // Before any suggestion arrives, mirror the held ingredients the right panel
            // shows instead of contradicting it with "材料: なし".
            String materialLine =
                    !consult.suggestedIngredients().isEmpty()
                            ? "材料: " + joinTrim(consult.suggestedIngredients())
                            : !consult.inventoryIngredients().isEmpty()
                                    ? "手持ち: " + heldIngredientsSummary(consult.inventoryIngredients())
                                    : "材料: なし";
            return new InspectorInfo(
                    name,
                    "手持ち食材から提案",
                    List.of(
                            materialLine,
                            "残り " + consult.aiRemainingToday() + "回"
                                    + (consult.aiCooldownSec() > 0 ? " / あと" + consult.aiCooldownSec() + "秒" : ""),
                            "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale())),
                    new ItemStack(Items.COOKED_BEEF),
                    "",
                    "plate");
        } else if (CookingSnapshot.TAB_STUDIO.equals(tab)) {
            Studio studio = snapshot.studio();
            String key = studio.targetVisualKey();
            String name = nonEmpty(studio.targetDishName(), "");
            if (key.isBlank()
                    && studio.targetComboHash().isBlank()
                    && !studio.myCustomArts().isEmpty()) {
                CustomArt art = studio.myCustomArts().get(0);
                key = art.visualKey();
                if (name.isBlank()) {
                    name = art.name();
                }
            }
            if (name.isBlank()) {
                name = "見た目スタジオ";
            }
            return new InspectorInfo(
                    name,
                    "器: " + vesselLabel(studio.vessel()),
                    List.of(
                            "生成 残り" + studio.visualRemainingToday() + "/" + studio.visualDailyLimit() + "回",
                            studio.generationInFlight() ? "AI生成中…" : "ドラッグで360°確認",
                            "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale())),
                    vesselFallbackStack(studio.vessel()),
                    key,
                    studio.vessel());
        } else if (CookingSnapshot.TAB_SHOP.equals(tab)) {
            ShopItem first = snapshot.shop().items().isEmpty() ? null : snapshot.shop().items().get(0);
            return new InspectorInfo(
                    first == null ? "ショップ" : first.name(),
                    first == null ? "" : first.description(),
                    List.of(
                            "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale()),
                            snapshot.shop().foodTraderUnlocked()
                                    ? "マロン商店で器具も購入可"
                                    : "初期スポーンのマロンに話すと解放"),
                    first == null ? new ItemStack(Items.PAPER) : resolveItemStack(first.materialId(), Items.PAPER),
                    "",
                    "plate");
        } else if (CookingSnapshot.TAB_SETTINGS.equals(tab)) {
            var settings = snapshot.settings();
            if (!settings.feasts().isEmpty()) {
                var feast = settings.feasts().get(0);
                return new InspectorInfo(
                        feast.dishName(),
                        starsText(feast.stars()) + " の大皿（残" + feast.servingsLeft() + "/" + feast.maxServings() + "）",
                        List.of(
                                "場所: " + feast.world() + " (" + feast.x() + "," + feast.y() + "," + feast.z() + ")",
                                "大皿 " + settings.feasts().size() + "/" + settings.maxFeasts() + "台"),
                        new ItemStack(Items.BOWL),
                        feast.visualKey(),
                        "plate");
            }
            return new InspectorInfo(
                    "食卓・設定", "設置中の大皿はありません", List.of(), new ItemStack(Items.BOWL), "", "plate");
        }

        // Classic (default): locally selected, else daily special, else first item.
        ClassicItem item = null;
        if (!selectedClassicDishId.isBlank()) {
            item = snapshot.findClassicItem(selectedClassicDishId);
        }
        if (item == null && !snapshot.dailySpecial().dishId().isBlank()) {
            item = snapshot.findClassicItem(snapshot.dailySpecial().dishId());
        }
        if (item == null && !snapshot.classicDex().items().isEmpty()) {
            item = snapshot.classicDex().items().get(0);
        }
        String dailyLine = "";
        var daily = snapshot.dailySpecial();
        if (!daily.dishName().isBlank()) {
            // Concise inspector form so the dish name fits one parchment line instead of
            // ellipsizing ("ベリータル..."); the full wording stays in tooltips/hints.
            dailyLine =
                    "まかない: "
                            + daily.dishName()
                            + (daily.completedToday() ? "（達成済）" : "（★" + daily.starsHint() + "で2倍）");
        }
        if (item == null) {
            return new InspectorInfo(
                    "グルメ料理",
                    daily.dishName().isBlank() ? "" : dailyLine,
                    List.of(
                            "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale())),
                    new ItemStack(Items.COOKED_BEEF),
                    "",
                    "plate");
        }
        List<String> classicLines = new ArrayList<>();
        classicLines.add("器具: " + nonEmpty(item.stationName(), item.station()));
        classicLines.add("食材: " + joinTrim(item.ingredients()));
        classicLines.addAll(ingredientSourceLines(item));
        classicLines.add(nonEmpty(shortenBuffSummary(item.buffsSummary()), item.preferredFishHint()));
        classicLines.add(
                dailyLine.isBlank()
                        ? "所持 " + formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale())
                        : dailyLine);
        return new InspectorInfo(
                nonEmpty(item.name(), item.dishId()),
                starsText(item.bestStars()) + " / 調理" + item.cookCount() + "回",
                classicLines,
                resolveItemStack(item.materialId(), Items.COOKED_BEEF),
                "",
                inferVesselFromStation(item.station()));
    }

    // ======================== Right header / notice ========================

    private void renderRightHeader(GuiGraphicsExtractor g) {
        Rect rh = layout.rightHeader();
        McGuiChrome.drawWoodHeaderBar(g, rh.x(), rh.y(), rh.width(), rh.height(), HEADER_ACCENT_FOOD);
        int ty = rh.y() + Math.max(2, (rh.height() - 8) / 2);
        String title;
        String meta;
        switch (effectiveTab()) {
            case CookingSnapshot.TAB_AI -> {
                title = "AI創作料理（全" + Math.max(0, snapshot.aiDex().totalCount()) + "種）";
                meta = "発見 " + Math.max(0, snapshot.aiDex().totalCount()) + "件";
            }
            case CookingSnapshot.TAB_CONSULT -> {
                title = "シェフ相談";
                meta = "残り " + snapshot.chefConsult().aiRemainingToday() + "回";
            }
            case CookingSnapshot.TAB_STUDIO -> {
                title = "見た目スタジオ";
                meta =
                        "残り "
                                + snapshot.studio().visualRemainingToday()
                                + "/"
                                + snapshot.studio().visualDailyLimit();
            }
            case CookingSnapshot.TAB_SHOP -> {
                title = "器具・調味料ショップ";
                meta = formatMoney(snapshot.player().balanceMinor(), snapshot.player().currencyScale());
            }
            case CookingSnapshot.TAB_SETTINGS -> {
                title = "食卓・設定";
                meta =
                        "大皿 "
                                + snapshot.settings().feasts().size()
                                + "/"
                                + snapshot.settings().maxFeasts();
            }
            default -> {
                title = "定番料理図鑑（全" + Math.max(1, snapshot.classicDex().totalCount()) + "種）";
                meta =
                        "発見 "
                                + snapshot.classicDex().discoveredCount()
                                + "/"
                                + Math.max(1, snapshot.classicDex().totalCount());
            }
        }
        int metaW = font.width(meta);
        g.text(font, trim(title, Math.max(24, rh.width() - metaW - 18)), rh.x() + 9, ty, McUiPalette.WOOD_HEADER_TEXT, true);
        g.text(font, meta, rh.right() - 5 - metaW, ty, McUiPalette.DARK_GOLD, true);
    }

    private void renderNoticeBar(GuiGraphicsExtractor g) {
        Rect nb = layout.noticeBar();
        String msg;
        int col;
        if (!localFeedback.isBlank()) {
            msg = localFeedback;
            col = CookingLayoutMath.noticeColorOnLight(localFeedbackTone);
        } else if (!snapshot.notice().isBlank()) {
            msg = snapshot.notice();
            col = CookingLayoutMath.noticeColorOnLight(snapshot.noticeTone());
        } else {
            msg = defaultHintForTab(effectiveTab());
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
        g.text(
                font,
                text,
                pa.x() + Math.max(0, (pa.width() - tw) / 2),
                pa.y() + Math.max(1, (pa.height() - 8) / 2),
                McUiPalette.TEXT_TITLE,
                false);
    }

    // ======================== Tab 1: classic dex ========================

    private void renderClassicTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        List<Rect> pills = layout.categoryPills();
        String filter = snapshot.classicDex().categoryFilter();
        for (int i = 0; i < pills.size(); i++) {
            Rect r = pills.get(i);
            String categoryId = CookingLayoutMath.categoryId(i);
            // Short pill label fits narrow widths; the full name lives in the tooltip below.
            String label = CookingLayoutMath.PILL_LABELS[i];
            boolean active =
                    categoryId.equals(filter) || ("all".equals(categoryId) && filter.isBlank());
            boolean hovered = r.contains(mouseX, mouseY);
            drawPill(g, r, label, active, hovered);
            String sendCategory = "all".equals(categoryId) ? "" : categoryId;
            clickBoxes.add(
                    new ClickBox(
                            r,
                            () -> {
                                classicPage = 0;
                                clearLocalFeedback();
                                syncWidgets();
                                CookingNetworking.classicFilter(sendCategory, 0, generation());
                            }));
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            List.of(
                                    Component.literal(
                                                    "カテゴリ: "
                                                            + CookingLayoutMath.categoryFullLabel(
                                                                    categoryId))
                                            .withStyle(ChatFormatting.GOLD))));
        }

        Rect cw = layout.rightContentWell();
        Rect pillRow = layout.filterPillRow();
        Rect gridRegion =
                new Rect(
                        cw.x() + 4,
                        pillRow.bottom() + 3,
                        cw.width() - 8,
                        Math.max(24, cw.bottom() - 17 - (pillRow.bottom() + 3)));
        List<Rect> cells = grid5x4(gridRegion);
        List<ClassicItem> items = snapshot.classicDex().items();
        // Server already sends the current page slice; render it from index 0 (no re-slicing).
        for (int i = 0; i < cells.size(); i++) {
            Rect c = cells.get(i);
            int idx = i;
            if (idx >= items.size()) {
                McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), false, true);
                continue;
            }
            ClassicItem item = items.get(idx);
            boolean hovered = c.contains(mouseX, mouseY);
            boolean selected = item.dishId().equalsIgnoreCase(selectedClassicDishId);
            McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), hovered, !item.discovered());
            if (selected) {
                g.outline(c.x(), c.y(), c.width(), c.height(), McUiPalette.TAB_ACTIVE_GOLD);
                g.fill(c.x() + 1, c.y() + 1, c.right() - 1, c.y() + 2, McUiPalette.CREATIVE_TAB_GOLD);
            }
            Rect icon = CookingLayoutMath.slotIconRect(c);
            McGuiChrome.drawVanillaItemSlot(g, icon.x(), icon.y(), hovered && item.discovered(), !item.discovered());
            if (item.discovered()) {
                g.item(resolveItemStack(item.materialId(), Items.COOKED_BEEF), icon.x() + 1, icon.y() + 1);
            } else {
                g.fill(icon.x() + 2, icon.y() + 2, icon.x() + 16, icon.y() + 16, McUiPalette.SLOT_SHADOW);
                int qw = font.width("?");
                g.text(
                        font,
                        "?",
                        icon.x() + (18 - qw) / 2,
                        icon.y() + 5,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, icon.x(), icon.y(), hovered && item.discovered());
            if (item.bestStars() > 0) {
                drawStarBadge(g, c, item.bestStars());
            }
            if (c.height() >= 24) {
                String tag = item.discovered() ? (item.cookCount() > 0 ? item.cookCount() + "回" : "未調理") : "???";
                int tagCol =
                        item.discovered()
                                ? CookingLayoutMath.synergyColorOnDark(item.bestStars())
                                : McUiPalette.DARK_TEXT_MUTED;
                McGuiChrome.drawMicroPriceTag(
                        g, font, c.x() + 2, c.bottom() - 12, c.width() - 4, 11, tag, tagCol);
            }
            clickBoxes.add(
                    new ClickBox(
                            c,
                            () -> {
                                selectedClassicDishId = item.dishId();
                                clearLocalFeedback();
                            }));
            hoverTooltips.add(new TooltipBox(c, buildClassicTooltip(item)));
        }

        renderJournalStrip(g, mouseX, mouseY);
    }

    /**
     * Short identifiable claim label for the journal strip: {@code 受取:} plus the first
     * three code points of the milestone title (e.g. {@code 受取:10種}, {@code 受取:丁寧}).
     * The full title remains in the chip tooltip.
     */
    static String journalClaimLabel(String title) {
        String t = title == null ? "" : title.trim();
        if (t.isBlank()) {
            return "受取";
        }
        int head = Math.min(3, t.codePointCount(0, t.length()));
        return "受取:" + t.substring(0, t.offsetByCodePoints(0, head));
    }

    /** Journal chip label: claimable → short claim label, claimed → title, else progress. */
    static String journalChipLabel(JournalMilestone m) {
        if (m == null) {
            return "";
        }
        if (m.claimed()) {
            return m.title();
        }
        if (m.completed()) {
            return journalClaimLabel(m.title());
        }
        return m.progress() + "/" + m.target();
    }

    private void renderJournalStrip(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.rightContentWell();
        Rect strip = new Rect(cw.x() + 4, cw.bottom() - 15, cw.width() - 8, 13);
        List<JournalMilestone> milestones = snapshot.chefJournal().milestones();
        if (milestones.isEmpty()) {
            g.text(
                    font,
                    trim("シェフ手帳: 料理を進めるとマイルストーンが解放されます", Math.max(16, strip.width() - 4)),
                    strip.x(),
                    strip.y() + 3,
                    McUiPalette.INK_PRIMARY,
                    false);
            return;
        }
        int gap = 3;
        // A chip must stay wide enough for labels like "0/10" (>= 34px) instead of crushing
        // them to "0…" at the standard 442-wide panel. Claimable chips get priority: their
        // minimum width grows to fit the full short claim label, and the claimable-first
        // ordering below means hidden milestones fall behind the "+N" badge instead.
        int minChipW = 34;
        int badgeW = 30;
        List<JournalMilestone> ordered = new ArrayList<>(milestones);
        ordered.sort(
                java.util.Comparator.comparingInt(
                        (JournalMilestone m) ->
                                m.completed() && !m.claimed() ? 0 : (m.claimed() ? 2 : 1)));
        for (JournalMilestone m : ordered) {
            if (m.completed() && !m.claimed()) {
                minChipW = Math.max(minChipW, Math.max(42, font.width(journalClaimLabel(m.title())) + 8));
            }
        }
        int count = ordered.size();
        if (count * minChipW + gap * (count - 1) > strip.width()) {
            int availForChips = Math.max(minChipW, strip.width() - badgeW - gap);
            count = Math.max(1, Math.min(count, (availForChips + gap) / (minChipW + gap)));
        }
        List<JournalMilestone> hidden = new ArrayList<>(ordered.subList(count, ordered.size()));
        boolean showBadge = !hidden.isEmpty();
        int badgeWUsed =
                showBadge
                        ? Math.min(badgeW, Math.max(8, strip.width() - minChipW - gap))
                        : 0;
        int chipsEnd = showBadge ? strip.right() - badgeWUsed - gap : strip.right();
        int chipW =
                count > 0 ? Math.max(1, (chipsEnd - strip.x() - gap * (count - 1)) / count) : 1;
        int x = strip.x();
        for (int i = 0; i < count; i++) {
            int w = i == count - 1 ? Math.max(1, chipsEnd - x) : chipW;
            Rect r = new Rect(x, strip.y(), w, strip.height());
            JournalMilestone m = ordered.get(i);
            boolean hovered = r.contains(mouseX, mouseY);
            boolean claimable = m.completed() && !m.claimed();
            if (claimable) {
                g.fill(r.x(), r.y(), r.right(), r.bottom(), hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.PARCHMENT_BG);
                g.outline(r.x(), r.y(), r.width(), r.height(), McUiPalette.TAB_ACTIVE_GOLD);
            } else if (m.claimed() || m.equipped()) {
                McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.INK_GREEN);
            } else {
                McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
            }
            // Claimable chips show "受取:<title head>" so each reward stays identifiable
            // within the priority-funded chip width instead of every chip reading "受取 ...".
            String label = journalChipLabel(m);
            int col =
                    claimable
                            ? McUiPalette.INK_AMBER
                            : (m.claimed() ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.INK_PRIMARY);
            String shown = trim(label, Math.max(8, w - 6));
            int tw = font.width(shown);
            g.text(font, shown, r.x() + Math.max(2, (w - tw) / 2), r.y() + 3, col, false);
            if (m.completed()) {
                final String milestoneId = m.id();
                clickBoxes.add(
                        new ClickBox(
                                r,
                                () -> {
                                    if (allowDebouncedAction()) {
                                        clearLocalFeedback();
                                        CookingNetworking.claimJournal(milestoneId, generation());
                                    }
                                }));
            }
            hoverTooltips.add(new TooltipBox(r, buildMilestoneTooltip(m)));
            x += w + gap;
        }
        if (showBadge) {
            Rect badge =
                    new Rect(
                            chipsEnd + gap,
                            strip.y(),
                            Math.max(1, strip.right() - (chipsEnd + gap)),
                            strip.height());
            boolean badgeHovered = badge.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g, badge.x(), badge.y(), badge.width(), badge.height(), badgeHovered, false,
                    McUiPalette.ACCENT_NONE);
            String badgeLabel = "+" + hidden.size();
            String badgeShown = trim(badgeLabel, Math.max(8, badge.width() - 6));
            int badgeTw = font.width(badgeShown);
            g.text(
                    font,
                    badgeShown,
                    badge.x() + Math.max(1, (badge.width() - badgeTw) / 2),
                    badge.y() + 3,
                    McUiPalette.INK_PRIMARY,
                    false);
            List<Component> tipLines = new ArrayList<>();
            tipLines.add(
                    Component.literal("シェフ手帳 他" + hidden.size() + "件")
                            .withStyle(ChatFormatting.GOLD));
            for (JournalMilestone m : hidden) {
                tipLines.add(
                        Component.literal(m.title() + " " + m.progress() + "/" + m.target())
                                .withStyle(ChatFormatting.WHITE));
            }
            // The tooltip lives on the badge rect itself (added last, so it wins hit-testing).
            hoverTooltips.add(new TooltipBox(badge, tipLines));
        }
    }

    // ======================== Tab 2: AI dex ========================

    /**
     * Single centered empty-state card for the AI dex at zero items: wrapped guidance text
     * inside one quiet box, with no empty slot grid rects drawn behind it.
     */
    private void drawAiEmptyState(GuiGraphicsExtractor g, Rect cw) {
        int availH = Math.max(24, cw.height() - 26);
        int boxH = Math.max(20, Math.min(64, availH - 8));
        int boxY = cw.y() + 4 + Math.max(2, (availH - boxH) / 2);
        Rect box = new Rect(cw.x() + 8, boxY, Math.max(20, cw.width() - 16), boxH);
        McGuiChrome.drawStoneCard(
                g, box.x(), box.y(), box.width(), box.height(), false, false, McUiPalette.ACCENT_NONE);
        String text = "まだAI創作料理がありません。手持ちの食材で新しい組み合わせを試すと、ここに記録されます。";
        List<String> lines = wrapLines(text, Math.max(20, box.width() - 12));
        int startY = box.y() + Math.max(4, (box.height() - lines.size() * 10) / 2);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            g.text(
                    font,
                    line,
                    box.x() + Math.max(6, (box.width() - font.width(line)) / 2),
                    startY + i * 10,
                    McUiPalette.INK_PRIMARY,
                    false);
        }
    }

    private void renderAiTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.rightContentWell();
        Rect gridRegion = new Rect(cw.x() + 4, cw.y() + 4, cw.width() - 8, cw.height() - 26);
        List<Rect> cells = grid5x4(gridRegion);
        List<AiDexItem> items = snapshot.aiDex().items();
        // Server already sends the current page slice; render it from index 0 (no re-slicing).
        // Zero items: one calm empty-state box and NO 5x4 slot borders behind the text.
        boolean emptyAi = items.isEmpty();
        if (emptyAi) {
            drawAiEmptyState(g, cw);
        }
        String selectedHash = snapshot.aiDex().selectedComboHash();
        for (int i = 0; i < cells.size(); i++) {
            if (emptyAi) {
                continue;
            }
            Rect c = cells.get(i);
            int idx = i;
            if (idx >= items.size()) {
                McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), false, true);
                continue;
            }
            AiDexItem item = items.get(idx);
            boolean hovered = c.contains(mouseX, mouseY);
            boolean selected = !selectedHash.isBlank() && selectedHash.equalsIgnoreCase(item.comboHash());
            McGuiChrome.drawDenseSlotTile(g, c.x(), c.y(), c.width(), c.height(), hovered, false);
            if (selected) {
                g.outline(c.x(), c.y(), c.width(), c.height(), McUiPalette.TAB_ACTIVE_GOLD);
                g.fill(c.x() + 1, c.y() + 1, c.right() - 1, c.y() + 2, McUiPalette.CREATIVE_TAB_GOLD);
            }
            Rect icon = CookingLayoutMath.slotIconRect(c);
            McGuiChrome.drawVanillaItemSlot(g, icon.x(), icon.y(), hovered, false);
            Identifier iconTex =
                    item.visualKey().isBlank()
                            ? null
                            : CookingVisualGpuCache.get().resolve2dTexture(item.visualKey());
            if (iconTex != null) {
                int[] size = CookingVisualGpuCache.get().iconSize(item.visualKey());
                int srcW = size == null ? 32 : Math.max(1, size[0]);
                int srcH = size == null ? 32 : Math.max(1, size[1]);
                g.blit(
                        RenderPipelines.GUI_TEXTURED,
                        iconTex,
                        icon.x() + 1,
                        icon.y() + 1,
                        0f,
                        0f,
                        16,
                        16,
                        srcW,
                        srcH,
                        srcW,
                        srcH);
            } else {
                g.item(vesselFallbackStack(item.vessel()), icon.x() + 1, icon.y() + 1);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, icon.x(), icon.y(), hovered);
            if (item.synergy() > 0) {
                drawStarBadge(g, c, item.synergy());
            }
            if (c.height() >= 24) {
                String tag = item.timesCooked() > 0 ? item.timesCooked() + "回" : "新規";
                McGuiChrome.drawMicroPriceTag(
                        g,
                        font,
                        c.x() + 2,
                        c.bottom() - 12,
                        c.width() - 4,
                        11,
                        tag,
                        CookingLayoutMath.synergyColorOnDark(item.synergy()));
            }
            clickBoxes.add(
                    new ClickBox(
                            c,
                            () -> {
                                clearLocalFeedback();
                                CookingNetworking.aiDexPage(aiPage, item.comboHash(), generation());
                            }));
            hoverTooltips.add(new TooltipBox(c, buildAiTooltip(item)));
        }

        // (Empty state drawn above via drawAiEmptyState; no slot tiles are rendered.)

        // 見た目編集 chip (bottom-right of the well). Creator/OP only; others get a reason tooltip.
        Rect editRect = new Rect(cw.right() - 72, cw.bottom() - 17, 68, 14);
        AiDexItem selectedItem = snapshot.selectedAiItem();
        boolean canEdit = selectedItem != null && selectedItem.canEditVisual();
        boolean hovered = editRect.contains(mouseX, mouseY);
        drawPill(g, editRect, "見た目編集", canEdit, hovered && canEdit);
        if (canEdit) {
            clickBoxes.add(
                    new ClickBox(
                            editRect,
                            () -> {
                                AiDexItem selected = snapshot.selectedAiItem();
                                if (selected != null && selected.canEditVisual()) {
                                    clearLocalFeedback();
                                    resetDeleteConfirm();
                                    CookingNetworking.studioSelect(
                                            selected.comboHash(), "", generation());
                                    localTabOverride = CookingSnapshot.TAB_STUDIO;
                                    syncWidgets();
                                }
                            }));
        }
        hoverTooltips.add(
                new TooltipBox(
                        editRect,
                        canEdit
                                ? List.of(
                                        Component.literal("選択中のAI料理を見た目スタジオで編集")
                                                .withStyle(ChatFormatting.GOLD))
                                : selectedItem == null
                                        ? List.of(
                                                Component.literal("AI料理がありません")
                                                        .withStyle(ChatFormatting.RED),
                                                Component.literal(
                                                                "料理を作成するとここから見た目を編集できます")
                                                        .withStyle(ChatFormatting.GRAY))
                                        : List.of(
                                                Component.literal(
                                                                "見た目の編集は考案者本人（またはOP）のみ可能です")
                                                        .withStyle(ChatFormatting.RED),
                                                Component.literal("他のプレイヤーの料理は閲覧のみです")
                                                        .withStyle(ChatFormatting.GRAY))));
    }

    // ======================== Tab 3: chef consult ========================

    private void renderConsultTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.rightContentWell();
        int x = cw.x() + 5;
        int w = cw.width() - 10;
        int y = cw.y() + 5;

        var consult = snapshot.chefConsult();
        int adviceH = Math.min(64, Math.max(40, cw.height() / 2 - 22));
        // On short wells, shrink the advice box first so the first ingredient chip row
        // (cy + 12 <= chipsBottom) always stays inside the well. There is no consult
        // button at the well bottom anymore (the footer carries the single entry point),
        // so the chips may use the full well height down to its bottom padding.
        {
            int chipsBottomPreview = cw.bottom() - 5;
            int estChipsY =
                    y + adviceH + 5 + (consult.suggestedDishName().isBlank() ? 0 : 11) + 10;
            if (estChipsY + 12 > chipsBottomPreview) {
                adviceH = Math.max(20, adviceH - (estChipsY + 12 - chipsBottomPreview));
            }
        }
        Rect adviceRect = new Rect(x, y, w, adviceH);
        McGuiChrome.drawParchmentSpeechBox(
                g, adviceRect.x(), adviceRect.y(), adviceRect.width(), adviceRect.height(), adviceRect.x() + 12, false, false);
        String advice =
                consult.loading()
                        ? "シェフが食材を吟味中です…少々お待ちください。"
                        : consult.adviceText().isBlank()
                                ? "「シェフに相談」を押すと、手持ちの食材からおすすめの組み合わせと調理のコツを教えてくれます。材料は消費されません。"
                                : consult.adviceText();
        drawWrappedLightText(g, advice, adviceRect.x() + 6, adviceRect.y() + 6, adviceRect.width() - 12, adviceRect.height() - 11, McUiPalette.INK_PRIMARY);
        hoverTooltips.add(new TooltipBox(adviceRect, List.of(Component.literal("シェフの助言").withStyle(ChatFormatting.GOLD))));

        y = adviceRect.bottom() + 5;
        if (!consult.suggestedDishName().isBlank()) {
            String line =
                    "提案: "
                            + consult.suggestedDishName()
                            + (consult.suggestedIngredients().isEmpty()
                                    ? ""
                                    : "（" + joinTrim(consult.suggestedIngredients()) + "）");
            g.text(font, trim(line, w), x, y, McUiPalette.INK_PRIMARY, false);
            y += 11;
        }

        g.text(font, trim("手持ち食材", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 10;
        int chipsBottom = cw.bottom() - 5;
        int cx = x;
        int cy = y;
        if (consult.inventoryIngredients().isEmpty()) {
            if (cy + 12 <= chipsBottom) {
                g.text(
                        font,
                        trim("食材を持っていません。釣りや採集で集めてから相談しよう。", w),
                        cx,
                        cy,
                        McUiPalette.INK_PRIMARY,
                        false);
            }
        } else {
            for (var ing : consult.inventoryIngredients()) {
                if (cy + 12 > chipsBottom) {
                    break;
                }
                String label = ing.name() + "×" + ing.count() + (ing.isFish() ? " [魚]" : "");
                int chipW = Math.min(w, font.width(label) + 10);
                if (cx + chipW > x + w) {
                    cx = x;
                    cy += 14;
                    if (cy + 12 > chipsBottom) {
                        break;
                    }
                }
                Rect chip = new Rect(cx, cy, chipW, 12);
                boolean hovered = chip.contains(mouseX, mouseY);
                McGuiChrome.drawStoneCard(
                        g, chip.x(), chip.y(), chip.width(), chip.height(), hovered, false,
                        ing.isFish() ? McUiPalette.INK_BLUE : McUiPalette.ACCENT_NONE);
                String shown = trim(label, Math.max(8, chipW - 6));
                int tw = font.width(shown);
                g.text(font, shown, chip.x() + Math.max(2, (chipW - tw) / 2), chip.y() + 2, ing.isFish() ? McUiPalette.INK_BLUE : McUiPalette.INK_PRIMARY, false);
                hoverTooltips.add(
                        new TooltipBox(
                                chip,
                                List.of(
                                        Component.literal(ing.name() + " ×" + ing.count())
                                                .withStyle(ing.isFish() ? ChatFormatting.AQUA : ChatFormatting.WHITE),
                                        Component.literal(ing.isFish() ? "魚食材" : "食材").withStyle(ChatFormatting.GRAY))));
                cx += chipW + 3;
            }
        }

        // No in-well consult button: the footer primary action ("シェフに相談（残N）")
        // is the single consult entry point, so the well bottom stays free for chips.
    }

    // ======================== Tab 4: studio ========================

    private void renderStudioTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.rightContentWell();
        int x = cw.x() + 5;
        int w = cw.width() - 10;
        int y = cw.y() + 4;
        Studio studio = snapshot.studio();

        String targetLine =
                studio.targetDishName().isBlank()
                        ? "対象: 未選択（AI創作タブで料理を選ぶ）"
                        : "対象: " + studio.targetDishName() + (studio.canEditTarget() ? "" : "（編集不可）");
        g.text(font, trim(targetLine, w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 12;

        // Vessel pills (8) in a 4x2 grid so every label (incl. グラス) fits whole instead
        // of ellipsizing in an 8-across row.
        int vesselRowH = cw.height() >= 130 ? 14 : 12;
        List<Rect> pills =
                vesselPillRects(new Rect(x, y, w, vesselRowH * 2 + 2));
        for (int i = 0; i < pills.size(); i++) {
            Rect r = pills.get(i);
            boolean active = VESSEL_IDS[i].equals(studio.vessel());
            boolean hovered = r.contains(mouseX, mouseY);
            boolean vesselEnabled = studio.canEditTarget() && !studio.targetVisualKey().isBlank();
            drawPill(g, r, VESSEL_LABELS[i], active, hovered && vesselEnabled);
            final String vesselId = VESSEL_IDS[i];
            clickBoxes.add(
                    new ClickBox(
                            r,
                            () -> {
                                if (studio.targetVisualKey().isBlank()) {
                                    setLocalFeedback("見た目を選んでから器を変更してください", CookingSnapshot.TONE_WARN);
                                    return;
                                }
                                if (!studio.canEditTarget()) {
                                    setLocalFeedback(
                                            "編集権限がありません（考案者本人またはOPのみ）",
                                            CookingSnapshot.TONE_WARN);
                                    return;
                                }
                                clearLocalFeedback();
                                CookingNetworking.studioSetVessel(
                                        studio.targetVisualKey(), vesselId, generation());
                            }));
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            studioTooltip(
                                    "器: " + VESSEL_LABELS[i],
                                    vesselEnabled,
                                    studio.targetVisualKey().isBlank()
                                            ? "見た目を選んでから器を変更できます"
                                            : "編集権限がありません（考案者本人またはOPのみ）",
                                    "クリックで対象の器を変更")));
        }
        y += vesselRowH * 2 + 4;

        // Action row 1: AI generate / PNG file / clipboard / voxelize
        List<Rect> row1 = splitRow(new Rect(x, y, w, 15), 4, 3);
        boolean aiEnabled = studioCanGenerateAi();
        boolean pngEnabled =
                !pngBusy
                        && (studio.targetComboHash().isBlank() || studio.canEditTarget());
        boolean voxelizeEnabled = studioCanVoxelize();
        drawStudioButton(g, row1.get(0), studio.generationInFlight() ? "生成中…" : studioGenerateAiLabel(), mouseX, mouseY, aiEnabled);
        // Short button labels that fit the 4-across row whole; full names stay in tooltips.
        drawStudioButton(g, row1.get(1), "PNG読込", mouseX, mouseY, pngEnabled);
        drawStudioButton(g, row1.get(2), "PNG貼付", mouseX, mouseY, pngEnabled);
        drawStudioButton(g, row1.get(3), "3D化", mouseX, mouseY, voxelizeEnabled);
        clickBoxes.add(new ClickBox(row1.get(0), this::onStudioGenerateAi));
        clickBoxes.add(new ClickBox(row1.get(1), this::onStudioPickPngFile));
        clickBoxes.add(new ClickBox(row1.get(2), this::onStudioClipboard));
        clickBoxes.add(
                new ClickBox(
                        row1.get(3),
                        () -> {
                            String reason = studioVoxelizeBlockReason();
                            if (!reason.isEmpty()) {
                                setLocalFeedback(reason, CookingSnapshot.TONE_WARN);
                                return;
                            }
                            if (allowDebouncedAction()) {
                                clearLocalFeedback();
                                CookingNetworking.studioVoxelizePng(
                                        studio.targetVisualKey(), studio.vessel(), generation());
                            }
                        }));
        hoverTooltips.add(
                new TooltipBox(
                        row1.get(0),
                        studioTooltip(
                                studioGenerateAiLabel(),
                                aiEnabled,
                                studioGenerateAiBlockReason(),
                                "対象のAI料理の見た目を生成（回数・クールダウンあり）")));
        hoverTooltips.add(
                new TooltipBox(
                        row1.get(1),
                        studioTooltip(
                                "PNGファイル",
                                pngEnabled,
                                pngBusy
                                        ? "画像の読み込み中です"
                                        : "編集権限がありません（考案者本人またはOPのみ）",
                                "PNGファイルを選んでマイ自作アートを作成")));
        hoverTooltips.add(
                new TooltipBox(
                        row1.get(2),
                        studioTooltip(
                                "クリップボード",
                                pngEnabled,
                                pngBusy
                                        ? "画像の読み込み中です"
                                        : "編集権限がありません（考案者本人またはOPのみ）",
                                "クリップボードの画像でマイ自作アートを作成")));
        hoverTooltips.add(
                new TooltipBox(
                        row1.get(3),
                        studioTooltip(
                                "3D化",
                                voxelizeEnabled,
                                studioVoxelizeBlockReason(),
                                "対象のPNG見た目を3D化")));
        y += 18;

        // Action row 2: apply to held / delete (two-click confirm) + quota status
        List<Rect> row2 = splitRow(new Rect(x, y, Math.min(w, 180), 15), 2, 3);
        boolean targetEnabled = studio.canEditTarget() && !studio.targetVisualKey().isBlank();
        boolean deleteArmed =
                deleteConfirmUntilMs > System.currentTimeMillis()
                        && studio.targetVisualKey().equals(deleteConfirmKey);
        drawStudioButton(g, row2.get(0), "手持ちへ適用", mouseX, mouseY, targetEnabled);
        drawStudioButton(g, row2.get(1), deleteArmed ? "本当に削除?" : "削除", mouseX, mouseY, targetEnabled);
        if (deleteArmed) {
            g.outline(row2.get(1).x(), row2.get(1).y(), row2.get(1).width(), row2.get(1).height(), McUiPalette.INK_RED);
        }
        String quota = "生成 残り" + studio.visualRemainingToday() + "/" + studio.visualDailyLimit();
        if (studio.visualCooldownSec() > 0) {
            quota += " / あと" + studio.visualCooldownSec() + "秒";
        }
        int quotaW = font.width(quota);
        int quotaX = x + w - quotaW;
        if (quotaX > row2.get(1).right() + 4) {
            g.text(font, quota, quotaX, y + 4, McUiPalette.INK_PRIMARY, false);
        }
        clickBoxes.add(
                new ClickBox(
                        row2.get(0),
                        () -> {
                            if (studio.targetVisualKey().isBlank()) {
                                setLocalFeedback("適用する見た目を選んでください", CookingSnapshot.TONE_WARN);
                                return;
                            }
                            if (!studio.canEditTarget()) {
                                setLocalFeedback(
                                        "編集権限がありません（考案者本人またはOPのみ）",
                                        CookingSnapshot.TONE_WARN);
                                return;
                            }
                            if (allowDebouncedAction()) {
                                clearLocalFeedback();
                                CookingNetworking.studioApplyCustom(
                                        studio.targetVisualKey(),
                                        studio.targetComboHash(),
                                        true,
                                        generation());
                            }
                        }));
        clickBoxes.add(
                new ClickBox(
                        row2.get(1),
                        () -> {
                            if (studio.targetVisualKey().isBlank()) {
                                setLocalFeedback("削除する見た目を選んでください", CookingSnapshot.TONE_WARN);
                                return;
                            }
                            if (!studio.canEditTarget()) {
                                setLocalFeedback(
                                        "編集権限がありません（考案者本人またはOPのみ）",
                                        CookingSnapshot.TONE_WARN);
                                return;
                            }
                            long now = System.currentTimeMillis();
                            boolean armed =
                                    deleteConfirmUntilMs > now
                                            && studio.targetVisualKey().equals(deleteConfirmKey);
                            if (!armed) {
                                deleteConfirmUntilMs = now + 3000L;
                                deleteConfirmKey = studio.targetVisualKey();
                                setLocalFeedback("もう一度「削除」を押すと取り消せません", CookingSnapshot.TONE_WARN);
                                return;
                            }
                            resetDeleteConfirm();
                            if (allowDebouncedAction()) {
                                clearLocalFeedback();
                                CookingNetworking.studioDeleteArt(studio.targetVisualKey(), generation());
                            }
                        }));
        hoverTooltips.add(
                new TooltipBox(
                        row2.get(0),
                        studioTooltip(
                                "手持ちへ適用",
                                targetEnabled,
                                studio.targetVisualKey().isBlank()
                                        ? "適用する見た目を選んでください"
                                        : "編集権限がありません（考案者本人またはOPのみ）",
                                "この見た目を手持ちアイテムへ適用")));
        hoverTooltips.add(
                new TooltipBox(
                        row2.get(1),
                        studioTooltip(
                                "削除",
                                targetEnabled,
                                studio.targetVisualKey().isBlank()
                                        ? "削除する見た目を選んでください"
                                        : "編集権限がありません（考案者本人またはOPのみ）",
                                deleteArmed ? "もう一度押すと完全に削除します" : "自分の自作アートを削除（2回確認）")));
        y += 18;

        // My custom arts list
        g.text(
                font,
                trim("マイ自作アート (" + studio.myCustomArts().size() + "/" + Math.max(1, studio.maxCustomArts()) + ")", w),
                x,
                y,
                McUiPalette.INK_PRIMARY,
                false);
        y += 11;
        int availH = Math.max(0, cw.bottom() - 4 - y);
        // On very short wells the taller 4x2 vessel grid can leave no room for art rows:
        // draw none (paging math still uses >= 1) instead of painting past the well.
        int visible = availH >= 13 ? Math.max(1, availH / 15) : 0;
        studioVisibleRows = Math.max(1, visible);
        clampPages();
        int start = studioPage * visible;
        for (int i = 0; i < visible; i++) {
            int idx = start + i;
            if (idx >= studio.myCustomArts().size()) {
                break;
            }
            CustomArt art = studio.myCustomArts().get(idx);
            Rect r = new Rect(x, y + i * 15, w, 13);
            boolean hovered = r.contains(mouseX, mouseY);
            boolean selected = art.visualKey().equalsIgnoreCase(studio.targetVisualKey());
            McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, selected ? McUiPalette.TAB_ACTIVE_GOLD : McUiPalette.ACCENT_NONE);
            Identifier iconTex = CookingVisualGpuCache.get().resolve2dTexture(art.visualKey());
            if (iconTex != null) {
                int[] size = CookingVisualGpuCache.get().iconSize(art.visualKey());
                int srcW = size == null ? 32 : Math.max(1, size[0]);
                int srcH = size == null ? 32 : Math.max(1, size[1]);
                g.blit(RenderPipelines.GUI_TEXTURED, iconTex, r.x() + 1, r.y() + 1, 0f, 0f, 11, 11, srcW, srcH, srcW, srcH);
            } else {
                drawScaledItem(g, vesselFallbackStack(art.vessel()), r.x() + 1, r.y() + 1, 11f / 16f);
            }
            String label =
                    nonEmpty(art.name(), art.visualKey())
                            + " [" + vesselLabel(art.vessel()) + "] "
                            + art.width() + "x" + art.height()
                            + (art.hasVoxel() ? " 3D" : "");
            int tx = r.x() + 15;
            g.text(font, trim(label, Math.max(20, r.right() - 4 - tx)), tx, r.y() + 3, McUiPalette.INK_PRIMARY, false);
            final String artKey = art.visualKey();
            clickBoxes.add(
                    new ClickBox(
                            r,
                            () -> {
                                clearLocalFeedback();
                                resetDeleteConfirm();
                                CookingNetworking.studioSelect("", artKey, generation());
                            }));
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            List.of(
                                    Component.literal(nonEmpty(art.name(), artKey)).withStyle(ChatFormatting.GOLD),
                                    Component.literal("器: " + vesselLabel(art.vessel()) + " / " + art.width() + "x" + art.height() + (art.hasVoxel() ? " / 3D済" : "")).withStyle(ChatFormatting.WHITE),
                                    Component.literal("クリックで選択（左のステージで360°確認）").withStyle(ChatFormatting.GRAY))));
        }
    }

    private void drawStudioButton(
            GuiGraphicsExtractor g, Rect r, String label, int mouseX, int mouseY, boolean enabled) {
        boolean hovered = r.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered && enabled, !enabled, McUiPalette.ACCENT_NONE);
        String shown = trim(label, Math.max(8, r.width() - 6));
        int tw = font.width(shown);
        g.text(
                font,
                shown,
                r.x() + Math.max(2, (r.width() - tw) / 2),
                r.y() + 4,
                enabled ? McUiPalette.INK_PRIMARY : McUiPalette.TEXT_ON_DISABLED,
                false);
    }

    /**
     * Whether the first free reroll of an existing AI visual is still unused. Mirrors the server
     * rule: the free reroll is available only when a live target visual already exists and that
     * one-time reroll has not been consumed yet. A first generation (blank target visual key)
     * never counts as a free reroll.
     */
    static boolean studioUsesFreeReroll(Studio studio) {
        return !studio.targetVisualKey().isBlank() && studio.freeRerollAvailable();
    }

    /**
     * AI-generate gate: editable target + AI enabled + no cooldown + quota remaining (or an
     * unused first free reroll of an existing visual, which the server allows even when the
     * daily quota is exhausted).
     */
    static boolean studioCanGenerateAi(Studio studio) {
        return studio.canEditTarget()
                && studio.aiVisualEnabled()
                && studio.visualCooldownSec() <= 0
                && (studio.visualRemainingToday() > 0 || studioUsesFreeReroll(studio))
                && !studio.targetComboHash().isBlank()
                && !studio.generationInFlight();
    }

    /** AI-generate gate for the current snapshot; delegates to {@link #studioCanGenerateAi(Studio)}. */
    private boolean studioCanGenerateAi() {
        return studioCanGenerateAi(snapshot.studio());
    }

    /**
     * Button label for AI generation: a blank target visual key means no live visual exists yet
     * (first generation), a free reroll is still available, or a paid/OP reroll of an existing
     * live visual. Kept in sync with the {@code reroll} flag sent by {@link
     * #onStudioGenerateAi()} ({@code !targetVisualKey().isBlank()}).
     */
    static String studioGenerateAiLabel(Studio studio) {
        return studio.targetVisualKey().isBlank()
                ? "AI生成"
                : (studio.freeRerollAvailable() ? "無料リロール" : "AI再生成");
    }

    /** Button label for the current snapshot; delegates to {@link #studioGenerateAiLabel(Studio)}. */
    private String studioGenerateAiLabel() {
        return studioGenerateAiLabel(snapshot.studio());
    }

    /** Voxelize gate: mirrors the server checks (AI enabled, cooldown, daily quota, in-flight). */
    private boolean studioCanVoxelize() {
        Studio studio = snapshot.studio();
        return studio.canEditTarget()
                && !studio.targetVisualKey().isBlank()
                && studio.aiVisualEnabled()
                && studio.visualCooldownSec() <= 0
                && studio.visualRemainingToday() > 0
                && !studio.generationInFlight();
    }

    /** Player-facing reason the voxelize action is blocked, or "" when it is allowed. */
    private String studioVoxelizeBlockReason() {
        Studio studio = snapshot.studio();
        if (studio.targetVisualKey().isBlank()) {
            return "3D化する見た目を選んでください";
        }
        if (!studio.canEditTarget()) {
            return "編集権限がありません（考案者本人またはOPのみ）";
        }
        if (!studio.aiVisualEnabled()) {
            return "AI見た目生成は現在無効です";
        }
        if (studio.generationInFlight()) {
            return "AI見た目を生成中です";
        }
        if (studio.visualCooldownSec() > 0) {
            return "あと" + studio.visualCooldownSec() + "秒で生成できます";
        }
        if (studio.visualRemainingToday() <= 0) {
            return "本日の生成回数の上限に達しました";
        }
        return "";
    }

    /**
     * Player-facing reason the AI-generate action is blocked, or "" when it is allowed. Judgment
     * order is unchanged; the daily-quota check alone is skipped when the first free reroll of an
     * existing visual is still unused (mirrors {@link #studioCanGenerateAi(Studio)}).
     */
    static String studioGenerateAiBlockReason(Studio studio) {
        if (studio.generationInFlight()) {
            return "AI見た目を生成中です";
        }
        if (studio.targetComboHash().isBlank()) {
            return "AI創作料理を選んでください";
        }
        if (!studio.canEditTarget()) {
            return "編集権限がありません（考案者本人またはOPのみ）";
        }
        if (!studio.aiVisualEnabled()) {
            return "AI見た目生成は現在無効です";
        }
        if (studio.visualCooldownSec() > 0) {
            return "あと" + studio.visualCooldownSec() + "秒で生成できます";
        }
        if (studio.visualRemainingToday() <= 0 && !studioUsesFreeReroll(studio)) {
            return "本日の生成回数の上限に達しました";
        }
        return "";
    }

    /** Block reason for the current snapshot; delegates to {@link #studioGenerateAiBlockReason(Studio)}. */
    private String studioGenerateAiBlockReason() {
        return studioGenerateAiBlockReason(snapshot.studio());
    }

    private static List<Component> studioTooltip(
            String enabledTitle, boolean enabled, String blockedReason, String enabledDetail) {
        if (enabled) {
            return List.of(
                    Component.literal(enabledTitle).withStyle(ChatFormatting.GOLD),
                    Component.literal(enabledDetail).withStyle(ChatFormatting.WHITE));
        }
        return List.of(
                Component.literal(enabledTitle).withStyle(ChatFormatting.RED),
                Component.literal(blockedReason == null ? "" : blockedReason)
                        .withStyle(ChatFormatting.GRAY));
    }

    private void onStudioGenerateAi() {
        String reason = studioGenerateAiBlockReason();
        if (!reason.isEmpty()) {
            setLocalFeedback(reason, CookingSnapshot.TONE_WARN);
            return;
        }
        Studio studio = snapshot.studio();
        if (!allowDebouncedAction()) {
            return;
        }
        clearLocalFeedback();
        CookingNetworking.studioGenerateAi(
                studio.targetComboHash(),
                studio.vessel(),
                !studio.targetVisualKey().isBlank(),
                generation());
    }

    private void onStudioPickPngFile() {
        if (pngBusy) {
            setLocalFeedback("画像の読み込み中です", CookingSnapshot.TONE_WARN);
            return;
        }
        if (!snapshot.studio().targetComboHash().isBlank() && !snapshot.studio().canEditTarget()) {
            setLocalFeedback("編集権限がありません（考案者本人またはOPのみ）", CookingSnapshot.TONE_WARN);
            return;
        }
        pngBusy = true;
        setLocalFeedback("ファイルを選んでください…", CookingSnapshot.TONE_INFO);
        Minecraft client = minecraft;
        String vessel = snapshot.studio().vessel();
        String comboHash = snapshot.studio().targetComboHash();
        Thread thread =
                new Thread(
                        () -> {
                            OsImageDialog.Choice choice = OsImageDialog.choose(defaultPictureDir(client));
                            if (choice.status() != OsImageDialog.Status.OK || choice.path() == null) {
                                finishPngTask(
                                        client,
                                        switch (choice.status()) {
                                            case CANCELLED -> "ファイル選択をキャンセルしました";
                                            case BUSY -> "ファイル選択はすでに開かれています";
                                            case UNAVAILABLE -> "ファイル選択を利用できません（PNGはクリップボードからも選べます）";
                                            default -> "ファイルを選べませんでした";
                                        });
                                return;
                            }
                            try {
                                byte[] bytes = readCapped(choice.path(), MAX_PNG_BYTES + 1);
                                String name =
                                        choice.path().getFileName() == null
                                                ? "custom.png"
                                                : choice.path().getFileName().toString();
                                uploadPngFromBytes(client, name, bytes, vessel, comboHash);
                            } catch (Throwable t) {
                                finishPngTask(client, "ファイルを読めませんでした");
                            }
                        },
                        "fugu-cooking-png-file");
        thread.setDaemon(true);
        thread.start();
    }

    private void onStudioClipboard() {
        if (pngBusy) {
            setLocalFeedback("画像の読み込み中です", CookingSnapshot.TONE_WARN);
            return;
        }
        if (!snapshot.studio().targetComboHash().isBlank() && !snapshot.studio().canEditTarget()) {
            setLocalFeedback("編集権限がありません（考案者本人またはOPのみ）", CookingSnapshot.TONE_WARN);
            return;
        }
        pngBusy = true;
        setLocalFeedback("クリップボードを確認中…", CookingSnapshot.TONE_INFO);
        Minecraft client = minecraft;
        String vessel = snapshot.studio().vessel();
        String comboHash = snapshot.studio().targetComboHash();
        Thread thread =
                new Thread(
                        () -> {
                            boolean[] handedOff = {false};
                            try {
                                ClipboardImageReader.Result result = ClipboardImageReader.readPng();
                                if (!result.ok() || result.pngBytes() == null) {
                                    finishPngTask(
                                            client,
                                            "クリップボードに画像がありません（スクリーンショットをコピーして再試行）");
                                    handedOff[0] = true;
                                    return;
                                }
                                byte[] png = shrinkPngForUpload(result.pngBytes());
                                if (png == null) {
                                    finishPngTask(client, "クリップボード画像を読み込めませんでした");
                                    handedOff[0] = true;
                                    return;
                                }
                                uploadPngFromBytes(client, "clipboard.png", png, vessel, comboHash);
                                handedOff[0] = true;
                            } catch (Throwable t) {
                                try {
                                    finishPngTask(client, "クリップボード画像の読み込みに失敗しました");
                                    handedOff[0] = true;
                                } catch (Throwable ignored) {
                                    // finally below still clears pngBusy
                                }
                            } finally {
                                if (!handedOff[0]) {
                                    pngBusy = false;
                                }
                            }
                        },
                        "fugu-cooking-png-clip");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Shrinks an oversized clipboard PNG for upload: while the bytes exceed 64KiB or a side
     * exceeds 64px, re-encode at a reduced size (aspect ratio preserved, nearest-neighbour).
     * Pure {@code javax.imageio} — safe on headless worker threads, no AWT toolkit needed.
     * Returns the input unchanged when it already fits (or cannot be decoded here).
     */
    static byte[] shrinkPngForUpload(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length == 0) {
            return pngBytes;
        }
        java.awt.image.BufferedImage image;
        try {
            image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(pngBytes));
        } catch (Throwable t) {
            return pngBytes;
        }
        if (image == null) {
            return pngBytes;
        }
        int w = Math.max(1, image.getWidth());
        int h = Math.max(1, image.getHeight());
        if (pngBytes.length <= MAX_PNG_BYTES && w <= 64 && h <= 64) {
            return pngBytes;
        }
        double scale = Math.min(64.0 / w, 64.0 / h);
        if (scale >= 1.0) {
            scale = 0.5;
        }
        byte[] out = pngBytes;
        for (int attempt = 0; attempt < 6; attempt++) {
            int targetW = Math.max(1, (int) Math.round(w * scale));
            int targetH = Math.max(1, (int) Math.round(h * scale));
            try {
                java.awt.image.BufferedImage resized =
                        new java.awt.image.BufferedImage(
                                targetW, targetH, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g2 = resized.createGraphics();
                try {
                    g2.setRenderingHint(
                            java.awt.RenderingHints.KEY_INTERPOLATION,
                            java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                    g2.drawImage(image, 0, 0, targetW, targetH, null);
                } finally {
                    g2.dispose();
                }
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                if (!javax.imageio.ImageIO.write(resized, "png", bos)) {
                    return pngBytes;
                }
                out = bos.toByteArray();
            } catch (Throwable t) {
                return pngBytes;
            }
            if (out.length <= MAX_PNG_BYTES) {
                break;
            }
            scale *= 0.5;
        }
        return out;
    }

    private void uploadPngFromBytes(
            Minecraft client, String name, byte[] bytes, String vessel, String comboHash) {
        String problem = pngProblem(bytes);
        if (problem != null) {
            finishPngTask(client, problem);
            return;
        }
        if (client == null) {
            pngBusy = false;
            return;
        }
        client.execute(
                () -> {
                    try {
                        // The file dialog / clipboard wait may outlive this screen: never
                        // upload after the cooking screen was closed or replaced.
                        if (closeNotified || client.gui.screen() != this) {
                            return;
                        }
                        boolean ok = CookingNetworking.uploadPngBytes(name, bytes, vessel, false, comboHash);
                        setLocalFeedback(
                                ok ? "見た目をアップロードしました（反映まで少しお待ちください）" : "アップロードに失敗しました",
                                ok ? CookingSnapshot.TONE_OK : CookingSnapshot.TONE_DANGER);
                    } catch (Throwable t) {
                        setLocalFeedback("アップロードに失敗しました", CookingSnapshot.TONE_DANGER);
                    } finally {
                        pngBusy = false;
                    }
                });
    }

    private void finishPngTask(Minecraft client, String message) {
        if (client == null) {
            pngBusy = false;
            return;
        }
        client.execute(
                () -> {
                    pngBusy = false;
                    setLocalFeedback(message, CookingSnapshot.TONE_WARN);
                });
    }

    private static Path defaultPictureDir(Minecraft client) {
        Path pictures = Path.of(System.getProperty("user.home", "."), "Pictures");
        if (Files.isDirectory(pictures)) {
            return pictures;
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath();
        }
        return Path.of(".");
    }

    private static byte[] readCapped(Path path, int maxBytes) throws Exception {
        try (InputStream in = Files.newInputStream(path)) {
            return in.readNBytes(maxBytes);
        }
    }

    /**
     * Client-side PNG pre-check mirroring the server contract (length / signature / IHDR
     * dimensions) so hopeless uploads fail locally with a readable message.
     *
     * @return a player-facing problem message, or {@code null} when the bytes look uploadable
     */
    static String pngProblem(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "画像データが空です";
        }
        if (bytes.length > MAX_PNG_BYTES) {
            return "画像が大きすぎます（64KiBまで）";
        }
        if (bytes.length < 33) {
            return "PNG画像ではありません";
        }
        int[] signature = {0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        for (int i = 0; i < signature.length; i++) {
            if ((bytes[i] & 0xFF) != signature[i]) {
                return "PNG画像ではありません";
            }
        }
        if (bytes[12] != 'I' || bytes[13] != 'H' || bytes[14] != 'D' || bytes[15] != 'R') {
            return "PNG画像ではありません";
        }
        int width = beInt(bytes, 16);
        int height = beInt(bytes, 20);
        if (width < 1 || height < 1 || width > 2048 || height > 2048 || (long) width * height > 4_194_304L) {
            return "画像の寸法が不正です";
        }
        return null;
    }

    private static int beInt(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xFF) << 24)
                | ((bytes[offset + 1] & 0xFF) << 16)
                | ((bytes[offset + 2] & 0xFF) << 8)
                | (bytes[offset + 3] & 0xFF);
    }

    // ======================== Tab 5: shop ========================

    private void renderShopTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.rightContentWell();
        int x = cw.x() + 5;
        int w = cw.width() - 10;
        int y = cw.y() + 4;
        y = renderShopSubViewTabs(g, mouseX, mouseY, x, y, w);
        switch (shopSubView) {
            case SHOP_SUBVIEW_SEED_DAILY -> renderShopSeedDailyView(g, mouseX, mouseY, cw, x, w, y);
            case SHOP_SUBVIEW_GUIDE -> renderShopGuideView(g, mouseX, mouseY, cw, x, w, y);
            default -> renderShopSeasoningUtensilsView(g, mouseX, mouseY, cw, x, w, y);
        }
    }

    private int renderShopSubViewTabs(
            GuiGraphicsExtractor g, int mouseX, int mouseY, int x, int y, int w) {
        int tabH = SHOP_SUBTAB_HEIGHT;
        List<Rect> tabs = splitRow(new Rect(x, y, w, tabH), SHOP_SUBVIEW_IDS.length, 3);
        for (int i = 0; i < tabs.size(); i++) {
            Rect r = tabs.get(i);
            String id = SHOP_SUBVIEW_IDS[i];
            boolean active = id.equals(shopSubView);
            drawPill(g, r, SHOP_SUBVIEW_LABELS[i], active, r.contains(mouseX, mouseY));
            clickBoxes.add(
                    new ClickBox(
                            r,
                            () -> {
                                shopSubView = id;
                                guidePage =
                                        clampGuidePage(
                                                guidePage,
                                                snapshot.guide().entries().size(),
                                                currentGuidePageSize());
                                clearLocalFeedback();
                            }));
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            List.of(
                                    Component.literal(SHOP_SUBVIEW_LABELS[i])
                                            .withStyle(ChatFormatting.GOLD))));
        }
        return y + tabH + SHOP_SUBTAB_GAP;
    }

    private void renderShopSeasoningUtensilsView(
            GuiGraphicsExtractor g, int mouseX, int mouseY, Rect cw, int x, int w, int y) {
        boolean unlocked = snapshot.shop().foodTraderUnlocked() || snapshot.player().foodTraderUnlocked();
        String hint =
                snapshot.shop().foodTraderHint().isBlank()
                        ? "初期スポーンの街にいる『食料品 マロン』に話しかけると調理器具の購入が解放されます！"
                        : snapshot.shop().foodTraderHint();
        if (!unlocked) {
            List<String> hintLines = wrapLines(hint, w);
            // B-262: on short wells show one hint line so the utensil section keeps two
            // 30px rows (64px incl. gap) instead of losing the utensil names entirely.
            int maxHintLines = cw.height() < 160 ? 1 : 2;
            if (hintLines.size() > maxHintLines) {
                hintLines = new ArrayList<>(hintLines.subList(0, maxHintLines));
            }
            if (hintLines.isEmpty()) {
                hintLines = List.of(trim(hint, w));
            }
            for (String line : hintLines) {
                g.text(font, line, x, y, McUiPalette.INK_PRIMARY, false);
                y += 12;
            }
        }

        List<ShopItem> utensils = new ArrayList<>();
        List<ShopItem> seasonings = new ArrayList<>();
        for (ShopItem item : snapshot.shop().items()) {
            if ("utensil".equalsIgnoreCase(item.kind())) {
                utensils.add(item);
            } else if ("seed".equalsIgnoreCase(item.kind())) {
                // Seeds live only in the 種・デイリー sub-view; never pollute seasonings here.
            } else {
                seasonings.add(item);
            }
        }

        // Split the remaining well height between the utensil and seasoning sections;
        // their sum (plus the two headers/gap) never exceeds cw.bottom() - 4.
        int sectionBudget = Math.max(20, cw.bottom() - 4 - y - 27);
        int[] sectionHeights = shopSectionHeights(sectionBudget);
        int utensilH = sectionHeights[0];
        int seasoningH = sectionHeights[1];

        g.text(font, trim("調理器具（設置型5種）", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 11;
        if (utensils.isEmpty()) {
            g.text(font, trim("器具データを読み込み中…", w), x, y + 4, McUiPalette.INK_PRIMARY, false);
        } else {
            // 3 + 2 two-row layout: every utensil name gets a wide card instead of an
            // 1/5 slice of the well width that ellipsized all five names.
            List<Rect> cards = shopUtensilCardRects(new Rect(x, y, w, utensilH), utensils.size());
            for (int i = 0; i < utensils.size(); i++) {
                renderShopUtensilCard(g, cards.get(i), utensils.get(i), mouseX, mouseY, unlocked);
            }
        }
        y += utensilH + 5;

        g.text(font, trim("調味料", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 11;
        if (seasonings.isEmpty()) {
            g.text(font, trim("調味料データを読み込み中…", w), x, y + 4, McUiPalette.INK_PRIMARY, false);
        } else {
            List<Rect> cards = splitRow(new Rect(x, y, w, seasoningH), seasonings.size(), 3);
            for (int i = 0; i < seasonings.size(); i++) {
                renderShopSeasoningCard(g, cards.get(i), seasonings.get(i), mouseX, mouseY);
            }
        }
    }

    /**
     * Utensil/seasoning section heights for a total {@code sectionBudget} (headers excluded):
     * {@code {utensilH, seasoningH}}. Utensils take the larger share, but when the budget can
     * afford it they always get at least 64px (two 30px rows + 4px gap, the minimum for the
     * utensil-name branch) while seasonings keep at least 18px; on tiny wells the shares
     * shrink proportionally so both sections stay inside the well.
     */
    static int[] shopSectionHeights(int sectionBudget) {
        int budget = Math.max(20, sectionBudget);
        int utensilH = Math.min(76, Math.max(20, budget * 62 / 100));
        if (budget >= 64 + 18) {
            utensilH = Math.max(utensilH, 64);
        }
        if (budget - utensilH < 18) {
            utensilH = Math.max(16, budget - 18);
        }
        int seasoningH = Math.max(8, budget - utensilH);
        return new int[] {utensilH, seasoningH};
    }

    /**
     * Utensil cards in a 3 + 2 two-row layout filling {@code area}: the first row holds up
     * to three cards and the second row the remainder (wider cards), so full utensil names
     * fit instead of ellipsizing across five single-row slices.
     */
    static List<Rect> shopUtensilCardRects(Rect area, int count) {
        List<Rect> out = new ArrayList<>();
        if (count <= 0) {
            return out;
        }
        if (count <= 3) {
            out.addAll(splitRow(area, count, 3));
            return out;
        }
        int gapY = 4;
        int rowH = Math.max(8, (area.height() - gapY) / 2);
        Rect row1 = new Rect(area.x(), area.y(), area.width(), rowH);
        int row2Y = area.y() + rowH + gapY;
        Rect row2 =
                new Rect(
                        area.x(),
                        row2Y,
                        area.width(),
                        Math.max(8, area.bottom() - row2Y));
        out.addAll(splitRow(row1, 3, 3));
        out.addAll(splitRow(row2, count - 3, 3));
        return out;
    }

    private void renderShopUtensilCard(
            GuiGraphicsExtractor g, Rect c, ShopItem item, int mouseX, int mouseY, boolean unlocked) {
        // B-238: utensils are equipment; buyable only under the strict v2 quote guard.
        boolean locked =
                item.lockedByTrader()
                        || !unlocked
                        || (item.equipment()
                                && item.resolveEquipmentRejectReason(snapshot.equipmentContractVersion()) != null);
        boolean afford = snapshot.player().balanceMinor() >= item.priceMinor();
        boolean hovered = c.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(g, c.x(), c.y(), c.width(), c.height(), hovered, locked || !afford, McUiPalette.ACCENT_NONE);
        ItemStack stack = resolveItemStack(item.materialId(), Items.PAPER);
        // Price pill first: it always stays inside the card (bottom-anchored, clamped), and
        // every other row is only drawn when it fits fully above it. This keeps narrow/short
        // cards (240x180, 360x220) from bleeding text onto the section heading below or
        // drawing the pill over the item icon; omitted rows remain available via tooltip.
        int priceY = Math.max(c.y() + 1, c.bottom() - 13);
        int priceH = Math.max(1, Math.min(11, c.bottom() - 1 - priceY));
        int slotY = c.y() + 3;
        String priceText = "¥" + formatComma(item.priceCoins());
        String ownedFull = "設置 " + item.ownedPlacedCount() + "/" + Math.max(1, item.maxPlacedCount());
        String ownedCompact = item.ownedPlacedCount() + "/" + Math.max(1, item.maxPlacedCount());
        int pricePillW = Math.max(30, font.width(priceText) + 8);
        // The price pill is drawn exactly once after the layout branches below; its
        // default full-width geometry is only narrowed to a right-aligned pill when
        // the horizontal card's bottom bar can also carry the owned/placed count.
        int pricePillX = c.x() + 2;
        int pricePillWidth = Math.max(1, c.width() - 4);
        if (c.height() >= 30 && c.width() >= 44) {
            // Readable horizontal card (3+2 layout): icon left, full utensil name wrapped
            // beside it (up to two lines), and the owned count always visible in the
            // split bottom bar beside the price pill (below the name only on cards too
            // narrow for the split bar, and only when the name fits on one line).
            int iconX = c.x() + 2;
            int iconY = c.y() + 3;
            if (c.height() >= 34) {
                McGuiChrome.drawVanillaItemSlot(g, iconX, iconY, hovered && !locked, locked);
                g.item(stack, iconX + 1, iconY + 1);
                McGuiChrome.drawVanillaItemSlotOverlay(g, iconX, iconY, hovered && !locked);
            } else {
                int iconSize = Math.min(16, priceY - 2 - iconY);
                if (iconSize >= 8) {
                    McGuiChrome.drawInsetWell(g, iconX, iconY, iconSize, iconSize, McUiPalette.WELL_BG);
                    drawScaledItem(g, stack, iconX + 1, iconY + 1, (iconSize - 2) / 16f);
                }
            }
            int nameX = iconX + 19;
            int nameAvailW = c.right() - 2 - nameX;
            // Split bottom bar: the owned/placed count stays on the left at priceY + 2
            // beside the right-aligned price pill, so a two-line name (e.g. a long
            // utensil name wrapping beside the icon) never pushes "設置 N/M" off the
            // card. Narrower cards fall back to the compact count, then to the
            // full-width price pill with the count under a one-line name only.
            boolean ownedInBottomBar = false;
            if (c.width() - 6 >= font.width(ownedFull) + 2 + pricePillW) {
                g.text(
                        font,
                        ownedFull,
                        c.x() + 3,
                        priceY + 2,
                        locked || !afford ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.INK_SECONDARY,
                        false);
                ownedInBottomBar = true;
                pricePillX = c.right() - 2 - pricePillW;
                pricePillWidth = pricePillW;
            } else if (c.width() - 6 >= font.width(ownedCompact) + 2 + pricePillW) {
                g.text(
                        font,
                        ownedCompact,
                        c.x() + 3,
                        priceY + 2,
                        locked || !afford ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.INK_SECONDARY,
                        false);
                ownedInBottomBar = true;
                pricePillX = c.right() - 2 - pricePillW;
                pricePillWidth = pricePillW;
            }
            if (nameAvailW >= 12) {
                int nameTop = iconY;
                int maxNameLines = Math.max(1, Math.min(2, (priceY - nameTop + 2) / 10));
                List<String> nameLines = wrapLines(item.name(), nameAvailW);
                int shownLines = Math.min(maxNameLines, nameLines.size());
                for (int li = 0; li < shownLines; li++) {
                    g.text(
                            font,
                            nameLines.get(li),
                            nameX,
                            nameTop + li * 10,
                            McUiPalette.INK_PRIMARY,
                            false);
                }
                if (!ownedInBottomBar && shownLines == 1 && maxNameLines >= 2) {
                    g.text(
                            font,
                            trim(ownedFull, nameAvailW),
                            nameX,
                            nameTop + 10,
                            locked || !afford ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.INK_SECONDARY,
                            false);
                }
            }
        } else if (priceY >= slotY + 18 + 2) {
            int slotX = c.x() + Math.max(1, (c.width() - 18) / 2);
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered && !locked, locked);
            g.item(stack, slotX + 1, slotY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered && !locked);
            if (slotY + 19 + 8 <= priceY) {
                String nameShown = trim(item.name(), Math.max(8, c.width() - 4));
                int nw = font.width(nameShown);
                g.text(font, nameShown, c.x() + Math.max(1, (c.width() - nw) / 2), slotY + 19, McUiPalette.INK_PRIMARY, false);
                if (slotY + 29 + 8 <= priceY) {
                    String owned = "設置 " + item.ownedPlacedCount() + "/" + Math.max(1, item.maxPlacedCount());
                    String ownedShown = trim(owned, Math.max(8, c.width() - 4));
                    int ow = font.width(ownedShown);
                    g.text(
                            font,
                            ownedShown,
                            c.x() + Math.max(1, (c.width() - ow) / 2),
                            slotY + 29,
                            locked || !afford ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.INK_SECONDARY,
                            false);
                }
            }
        } else {
            // Compact card: shrink the icon so it ends at least 2px above the price pill
            // instead of letting the full 18x18 slot run under the pill.
            int iconTop = c.y() + 2;
            int iconSize = Math.min(16, priceY - 2 - iconTop);
            if (iconSize >= 8) {
                int iconX = c.x() + Math.max(1, (c.width() - iconSize) / 2);
                McGuiChrome.drawInsetWell(g, iconX, iconTop, iconSize, iconSize, McUiPalette.WELL_BG);
                drawScaledItem(g, stack, iconX + 1, iconTop + 1, (iconSize - 2) / 16f);
            }
        }
        McGuiChrome.drawMicroPriceTag(
                g,
                font,
                pricePillX,
                priceY,
                pricePillWidth,
                priceH,
                priceText,
                afford && !locked ? McUiPalette.DARK_GOLD : McUiPalette.DARK_CORAL_RED);
        clickBoxes.add(new ClickBox(c, () -> onBuyShopItem(item, locked, afford)));
        hoverTooltips.add(new TooltipBox(c, buildShopTooltip(item, locked, afford)));
    }

    private void renderShopSeasoningCard(
            GuiGraphicsExtractor g, Rect c, ShopItem item, int mouseX, int mouseY) {
        boolean afford = snapshot.player().balanceMinor() >= item.priceMinor();
        boolean hovered = c.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(g, c.x(), c.y(), c.width(), c.height(), hovered, !afford, McUiPalette.ACCENT_NONE);
        ItemStack stack = resolveItemStack(item.materialId(), Items.PAPER);
        String priceText = "¥" + formatComma(item.priceCoins());
        int priceCol = afford ? McUiPalette.DARK_GOLD : McUiPalette.DARK_CORAL_RED;
        int iconY = c.y() + 4;
        int priceY = c.bottom() - 13;
        if (priceY >= iconY + 18 + 2) {
            // Standard card: the 18x18 slot ends at least 2px above the price pill, so the
            // pill at the card bottom can never paint over the icon. Text widths are taken
            // verbatim from the card interior (no Math.max floor that could exceed it).
            int iconX = c.x() + 2;
            McGuiChrome.drawVanillaItemSlot(g, iconX, iconY, hovered && afford, !afford);
            g.item(stack, iconX + 1, iconY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, iconX, iconY, hovered && afford);
            int tx = iconX + 19;
            int nameAvailW = c.right() - 2 - tx;
            // Wrap the seasoning name over up to two lines (e.g. 金箔トッピング) instead of
            // ellipsizing it; the description below yields when the name takes both lines.
            int nameLinesShown = 0;
            if (nameAvailW >= 8) {
                List<String> nameLines = wrapLines(item.name(), nameAvailW);
                nameLinesShown = Math.min(2, nameLines.size());
                for (int li = 0; li < nameLinesShown; li++) {
                    g.text(font, nameLines.get(li), tx, c.y() + 5 + li * 10, McUiPalette.INK_PRIMARY, false);
                }
            }
            int descTop = c.y() + 5 + nameLinesShown * 10 + 1;
            int descH = priceY - 1 - descTop;
            if (descH >= 9 && nameAvailW >= 16 && !item.description().isBlank()) {
                drawWrappedLightText(
                        g, item.description(), tx, descTop, nameAvailW, descH,
                        afford ? McUiPalette.INK_SECONDARY : McUiPalette.TEXT_ON_DISABLED);
            }
            // Full-width price pill at the card bottom (same geometry as utensil cards):
            // no right-shifted pill with a dangling left margin.
            McGuiChrome.drawMicroPriceTag(
                    g, font, c.x() + 2, priceY, Math.max(1, c.width() - 4), 11, priceText, priceCol);
        } else {
            // Compact card (short and/or narrow): a shrunk icon ending at least 2px above
            // the same full-width bottom price pill as every other shop card (never a
            // pill beside/over the icon). Name/description detail stays in the tooltip.
            int belowPillY = Math.max(c.y() + 1, c.bottom() - 13);
            int belowPillH = Math.max(1, Math.min(11, c.bottom() - 1 - belowPillY));
            int iconTop = c.y() + 2;
            int iconSize = Math.min(16, belowPillY - 2 - iconTop);
            if (iconSize >= 8) {
                int shrunkX = c.x() + Math.max(1, (c.width() - iconSize) / 2);
                McGuiChrome.drawInsetWell(g, shrunkX, iconTop, iconSize, iconSize, McUiPalette.WELL_BG);
                drawScaledItem(g, stack, shrunkX + 1, iconTop + 1, (iconSize - 2) / 16f);
            }
            McGuiChrome.drawMicroPriceTag(
                    g, font, c.x() + 2, belowPillY, Math.max(1, c.width() - 4), belowPillH,
                    priceText, priceCol);
        }
        clickBoxes.add(new ClickBox(c, () -> onBuyShopItem(item, false, afford)));
        hoverTooltips.add(new TooltipBox(c, buildShopTooltip(item, false, afford)));
    }

    private void onBuyShopItem(ShopItem item, boolean locked, boolean afford) {
        if (item.equipment()) {
            // B-238 utensil: strict v2 quote-bound purchase; blocked rows send nothing.
            EquipmentRejectReason reject =
                    item.resolveEquipmentRejectReason(snapshot.equipmentContractVersion());
            if (reject != null) {
                String hint =
                        !item.traderLocationHint().isBlank()
                                ? item.traderLocationHint()
                                : !snapshot.shop().foodTraderHint().isBlank()
                                        ? snapshot.shop().foodTraderHint()
                                        : reject.displayMessageJa();
                setLocalFeedback(hint, CookingSnapshot.TONE_WARN);
                return;
            }
        } else if (locked) {
            String hint = snapshot.shop().foodTraderHint();
            if (!item.traderLocationHint().isBlank()) {
                hint = item.traderLocationHint();
            }
            setLocalFeedback(
                    hint.isBlank()
                            ? "『食料品 マロン』と話すと器具の購入が解放されます"
                            : hint,
                    CookingSnapshot.TONE_WARN);
            return;
        }
        if (!afford) {
            setLocalFeedback("コインが不足しています", CookingSnapshot.TONE_DANGER);
            return;
        }
        if (!allowDebouncedAction()) {
            return;
        }
        clearLocalFeedback();
        if (item.equipment()) {
            CookingNetworking.shopBuyEquipment(item, generation());
        } else {
            CookingNetworking.shopBuy(item.sku(), generation());
        }
    }

    // ======================== B-262 shop sub-views ========================

    private void renderShopSeedDailyView(
            GuiGraphicsExtractor g, int mouseX, int mouseY, Rect cw, int x, int w, int y) {
        int bottom = cw.bottom() - 4;
        int avail = Math.max(24, bottom - y);
        int dailyH = Math.max(26, Math.min(46, avail * 28 / 100));
        if (avail < 70) {
            dailyH = Math.max(22, avail / 3);
        }
        Rect dailyRect = new Rect(x, y, w, Math.min(dailyH, Math.max(10, bottom - y)));
        renderShopDailyRequestCard(g, dailyRect, mouseX, mouseY);

        int seedY = dailyRect.bottom() + 4;
        int seedAvail = Math.max(10, bottom - seedY);
        List<ShopItem> seeds = snapshot.shop().seedItems();
        if (seeds.isEmpty()) {
            if (seedY + 11 <= bottom) {
                g.text(font, trim("種データを読み込み中…", w), x, seedY + 3, McUiPalette.INK_PRIMARY, false);
            }
            return;
        }
        if (seedAvail > 84) {
            g.text(font, trim("種ショップ（クリックで1個購入）", w), x, seedY, McUiPalette.INK_PRIMARY, false);
            seedY += 11;
            seedAvail = Math.max(10, bottom - seedY);
        }
        List<Rect> cards = shopSeedCardRects(new Rect(x, seedY, w, seedAvail), seeds.size(), 3);
        for (int i = 0; i < seeds.size() && i < cards.size(); i++) {
            renderShopSeedCard(g, cards.get(i), seeds.get(i), mouseX, mouseY);
        }
    }

    private void renderShopDailyRequestCard(
            GuiGraphicsExtractor g, Rect c, int mouseX, int mouseY) {
        DailyRequest daily = snapshot.shop().dailyRequest();
        boolean present = daily.isPresent();
        boolean deliverable = daily.canDeliver();
        boolean hovered = c.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(
                g, c.x(), c.y(), c.width(), c.height(), hovered, !deliverable, McUiPalette.ACCENT_NONE);
        int textX = c.x() + 3;
        if (c.height() >= 20 && c.width() >= 60) {
            drawScaledItem(g, resolveItemStack("PAPER", Items.PAPER), c.x() + 3, c.y() + 3, 12f / 16f);
            textX = c.x() + 18;
        }
        int availW = Math.max(12, c.right() - 2 - textX);
        String title =
                present
                        ? "本日の依頼: " + nonEmpty(daily.ingredientName(), daily.ingredientId())
                        : "本日の依頼はまだありません";
        String suffix = "";
        if (present && daily.completed()) {
            suffix = "（完了済み）";
        } else if (deliverable) {
            suffix = "（納品可）";
        } else if (present && daily.requiredCount() > 0) {
            suffix = "（所持 " + daily.heldCount() + "/" + daily.requiredCount() + "）";
        }
        int lineY = c.y() + 3;
        if (lineY + 8 <= c.bottom()) {
            g.text(font, trim(title + suffix, availW), textX, lineY, McUiPalette.INK_PRIMARY, false);
        }
        String reward = dailyRewardText(daily);
        lineY += 10;
        if (!reward.isBlank() && lineY + 8 <= c.bottom()) {
            g.text(font, trim(reward, availW), textX, lineY, McUiPalette.INK_PRIMARY, false);
        }
        String sourceLine =
                daily.sourceText().isBlank()
                        ? ""
                        : "入手先: " + stripSourcePrefix(daily.sourceText());
        String detail =
                sourceLine.isBlank()
                        ? daily.statusText()
                        : daily.statusText().isBlank()
                                ? sourceLine
                                : sourceLine + " / " + daily.statusText();
        int detailY = c.y() + 23;
        int detailH = c.bottom() - 2 - detailY;
        if (!detail.isBlank() && detailH >= 9) {
            drawWrappedLightText(g, detail, textX, detailY, availW, detailH, McUiPalette.INK_SECONDARY);
        }
        clickBoxes.add(new ClickBox(c, this::onClickDailyRequest));
        hoverTooltips.add(new TooltipBox(c, buildDailyRequestTooltip(daily)));
    }

    private void renderShopSeedCard(
            GuiGraphicsExtractor g, Rect c, ShopItem item, int mouseX, int mouseY) {
        boolean locked = seedItemLocked(item);
        boolean afford = snapshot.player().balanceMinor() >= item.priceMinor();
        boolean hovered = c.contains(mouseX, mouseY);
        McGuiChrome.drawStoneCard(
                g, c.x(), c.y(), c.width(), c.height(), hovered, locked || !afford, McUiPalette.ACCENT_NONE);
        ItemStack stack = resolveItemStack(item.materialId(), Items.PAPER);
        String priceText = "¥" + formatComma(item.priceCoins());
        int textCol = locked ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.INK_PRIMARY;
        int priceX = c.x() + 2;
        int priceY = Math.max(c.y() + 1, c.bottom() - 13);
        int priceW = Math.max(1, c.width() - 4);
        int priceH = Math.max(1, Math.min(11, c.bottom() - 1 - priceY));
        if (c.height() >= 28 && c.width() >= 40 && priceY >= c.y() + 16) {
            drawScaledItem(g, stack, c.x() + 3, c.y() + 3, 12f / 16f);
            int nameX = c.x() + 17;
            int nameAvailW = Math.max(8, c.right() - 2 - nameX);
            int maxLines = Math.max(1, Math.min(2, (priceY - (c.y() + 3) + 2) / 10));
            List<String> nameLines = wrapLines(item.name(), nameAvailW);
            int shown = Math.min(maxLines, nameLines.size());
            for (int li = 0; li < shown; li++) {
                g.text(font, nameLines.get(li), nameX, c.y() + 3 + li * 10, textCol, false);
            }
        } else if (c.height() >= 22 && c.width() >= 44) {
            // Compact two-row card: icon+name on top, slim price pill at the bottom.
            priceY = Math.max(c.y() + 12, c.bottom() - 11);
            priceH = Math.max(1, Math.min(9, c.bottom() - 1 - priceY));
            drawScaledItem(g, stack, c.x() + 3, c.y() + 1, 10f / 16f);
            int nameAvailW = Math.max(8, c.right() - 2 - (c.x() + 16));
            g.text(font, trim(item.name(), nameAvailW), c.x() + 16, c.y() + 2, textCol, false);
        } else if (c.height() >= 14 && c.width() >= 56) {
            // Single-row card: icon+name left, price pill right (full name stays in tooltip).
            int pillW = Math.max(28, font.width(priceText) + 8);
            priceX = c.right() - 2 - pillW;
            priceY = c.y() + 2;
            priceW = pillW;
            priceH = Math.max(1, Math.min(11, c.height() - 4));
            int nameX = c.x() + 2;
            if (priceX - 2 - (c.x() + 15) >= 12) {
                drawScaledItem(g, stack, c.x() + 2, c.y() + Math.max(1, (c.height() - 10) / 2), 10f / 16f);
                nameX = c.x() + 15;
            }
            int nameAvailW = Math.max(8, priceX - 2 - nameX);
            g.text(
                    font,
                    trim(item.name(), nameAvailW),
                    nameX,
                    c.y() + Math.max(1, (c.height() - 8) / 2),
                    textCol,
                    false);
        } else {
            int iconTop = c.y() + 2;
            int iconSize = Math.min(16, priceY - 2 - iconTop);
            if (iconSize >= 8) {
                int iconX = c.x() + Math.max(1, (c.width() - iconSize) / 2);
                McGuiChrome.drawInsetWell(g, iconX, iconTop, iconSize, iconSize, McUiPalette.WELL_BG);
                drawScaledItem(g, stack, iconX + 1, iconTop + 1, (iconSize - 2) / 16f);
            }
        }
        McGuiChrome.drawMicroPriceTag(
                g,
                font,
                priceX,
                priceY,
                priceW,
                priceH,
                priceText,
                afford && !locked ? McUiPalette.DARK_GOLD : McUiPalette.DARK_CORAL_RED);
        clickBoxes.add(new ClickBox(c, () -> onBuyShopItem(item, locked, afford)));
        hoverTooltips.add(new TooltipBox(c, buildShopTooltip(item, locked, afford)));
    }

    /** Seed cards in a {@code cols} x rows grid filling {@code area}; all rects stay inside it. */
    static List<Rect> shopSeedCardRects(Rect area, int count, int cols) {
        List<Rect> out = new ArrayList<>();
        if (count <= 0 || area == null || area.isEmpty()) {
            return out;
        }
        int safeCols = Math.max(1, cols);
        int rows = (count + safeCols - 1) / safeCols;
        int gapX = 3;
        int gapY = 3;
        int cellW = Math.max(8, (area.width() - gapX * (safeCols - 1)) / safeCols);
        int cellH = Math.max(8, (area.height() - gapY * (rows - 1)) / rows);
        for (int i = 0; i < count; i++) {
            int r = i / safeCols;
            int col = i % safeCols;
            int cx = area.x() + col * (cellW + gapX);
            int cy = area.y() + r * (cellH + gapY);
            int cwcell = col == safeCols - 1 ? Math.max(8, area.right() - cx) : cellW;
            int chcell = r == rows - 1 ? Math.max(8, area.bottom() - cy) : cellH;
            out.add(new Rect(cx, cy, cwcell, chcell));
        }
        return out;
    }

    /** Seed lock state from the server fields ({@code lockedByTrader} / {@code unlocked}). */
    static boolean seedItemLocked(ShopItem item) {
        return item != null && (item.lockedByTrader() || !item.unlocked());
    }

    private void onClickDailyRequest() {
        DailyRequest daily = snapshot.shop().dailyRequest();
        String message = dailyRequestFeedback(daily);
        if (message != null) {
            String tone =
                    daily != null && daily.completed()
                            ? CookingSnapshot.TONE_OK
                            : daily == null || !daily.isPresent()
                                    ? CookingSnapshot.TONE_WARN
                                    : CookingSnapshot.TONE_DANGER;
            setLocalFeedback(message, tone);
            return;
        }
        if (!allowDebouncedAction()) {
            return;
        }
        clearLocalFeedback();
        CookingNetworking.shopBuy("daily_request", generation());
    }

    /** Local feedback for a daily delivery click, or {@code null} when it may be sent. */
    static String dailyRequestFeedback(DailyRequest daily) {
        if (daily == null || !daily.isPresent()) {
            return "本日の依頼はまだありません";
        }
        if (daily.completed()) {
            return daily.statusText().isBlank() ? "本日の依頼は完了済みです" : daily.statusText();
        }
        if (daily.requiredCount() <= 0) {
            return "本日の依頼はまだありません";
        }
        if (daily.heldCount() < daily.requiredCount()) {
            return "「"
                    + nonEmpty(daily.ingredientName(), daily.ingredientId())
                    + "」があと"
                    + (daily.requiredCount() - daily.heldCount())
                    + "個必要です（所持 "
                    + daily.heldCount()
                    + "/"
                    + daily.requiredCount()
                    + "）";
        }
        return null;
    }

    static String dailyRewardText(DailyRequest daily) {
        if (daily == null || (daily.rewardCoins() <= 0 && daily.rewardSeedCount() <= 0)) {
            return "";
        }
        StringBuilder sb = new StringBuilder("報酬");
        if (daily.rewardCoins() > 0) {
            sb.append(" ¥").append(formatComma(daily.rewardCoins()));
        }
        if (daily.rewardSeedCount() > 0) {
            sb.append("＋おまかせ種").append(daily.rewardSeedCount()).append("個");
        }
        return sb.toString();
    }

    private List<Component> buildDailyRequestTooltip(DailyRequest daily) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal("本日の依頼").withStyle(ChatFormatting.GOLD));
        if (daily == null || !daily.isPresent()) {
            tip.add(Component.literal("本日の依頼はまだありません").withStyle(ChatFormatting.GRAY));
            return tip;
        }
        tip.add(
                Component.literal(nonEmpty(daily.ingredientName(), daily.ingredientId()))
                        .withStyle(ChatFormatting.WHITE));
        tip.add(
                Component.literal("所持 " + daily.heldCount() + "/" + daily.requiredCount() + "個")
                        .withStyle(ChatFormatting.AQUA));
        String reward = dailyRewardText(daily);
        if (!reward.isBlank()) {
            tip.add(Component.literal(reward).withStyle(ChatFormatting.GREEN));
        }
        if (!daily.sourceText().isBlank()) {
            tip.add(
                    Component.literal("入手先: " + stripSourcePrefix(daily.sourceText()))
                            .withStyle(ChatFormatting.GRAY));
        }
        if (!daily.statusText().isBlank()) {
            tip.add(Component.literal(daily.statusText()).withStyle(ChatFormatting.GRAY));
        }
        if (daily.completed()) {
            tip.add(Component.literal("本日の依頼は完了済みです").withStyle(ChatFormatting.YELLOW));
        } else if (daily.canDeliver()) {
            tip.add(Component.literal("クリックで納品").withStyle(ChatFormatting.YELLOW));
        } else if (daily.requiredCount() > 0) {
            tip.add(
                    Component.literal(
                                    "あと"
                                            + Math.max(0, daily.requiredCount() - daily.heldCount())
                                            + "個必要です")
                            .withStyle(ChatFormatting.DARK_RED));
        }
        return tip;
    }

    private void renderShopGuideView(
            GuiGraphicsExtractor g, int mouseX, int mouseY, Rect cw, int x, int w, int y) {
        List<GuideEntry> entries =
                snapshot.guide() == null ? List.of() : snapshot.guide().entries();
        int rowsAreaH = guideRowsAreaHeight(cw, y);
        int rowsBottom = y + rowsAreaH;
        int pagerH = GUIDE_PAGER_HEIGHT;
        int pagerY = Math.max(y, Math.min(rowsBottom + GUIDE_ROW_GAP, cw.bottom() - 4 - pagerH));
        int textAvailW = Math.max(12, w - 19);
        int pageSize = guidePageSize(rowsAreaH, textAvailW);
        int totalPages = guideTotalPages(entries.size(), pageSize);
        guidePage = clampGuidePage(guidePage, entries.size(), pageSize);
        if (entries.isEmpty()) {
            if (y + 11 <= rowsBottom) {
                g.text(font, trim("食材ガイドを読み込み中…", w), x, y + 3, McUiPalette.INK_PRIMARY, false);
            }
        } else {
            List<GuideEntry> slice = guidePageEntries(entries, guidePage, pageSize);
            int gap = GUIDE_ROW_GAP;
            int areaH = Math.max(10, rowsAreaH);
            int rowH =
                    slice.isEmpty()
                            ? 0
                            : Math.min(38, Math.max(10, (areaH - gap * (slice.size() - 1)) / slice.size()));
            for (int i = 0; i < slice.size(); i++) {
                GuideEntry entry = slice.get(i);
                Rect r = new Rect(x, y + i * (rowH + gap), w, rowH);
                if (r.bottom() > rowsBottom) {
                    break;
                }
                boolean hovered = r.contains(mouseX, mouseY);
                McGuiChrome.drawStoneCard(
                        g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
                int textX = r.x() + 3;
                if (r.height() >= 13) {
                    drawScaledItem(
                            g,
                            resolveItemStack(entry.materialId(), Items.PAPER),
                            r.x() + 3,
                            r.y() + 2,
                            11f / 16f);
                    textX = r.x() + 17;
                }
                int availW = Math.max(12, r.right() - 2 - textX);
                String name = nonEmpty(entry.name(), entry.id());
                String combined = guideDisplayText(entry);
                List<String> wrapped = wrapLines(combined, availW);
                int shownLines = Math.min(guideTextMaxLines(r.height()), wrapped.size());
                for (int li = 0; li < shownLines; li++) {
                    g.text(
                            font,
                            wrapped.get(li),
                            textX,
                            r.y() + GUIDE_TEXT_TOP + li * GUIDE_LINE_HEIGHT,
                            McUiPalette.INK_PRIMARY,
                            false);
                }
                List<Component> tip = new ArrayList<>();
                tip.add(Component.literal(name).withStyle(ChatFormatting.GOLD));
                if (!entry.sourceText().isBlank()) {
                    tip.add(
                            Component.literal("入手先: " + stripSourcePrefix(entry.sourceText()))
                                    .withStyle(ChatFormatting.WHITE));
                }
                hoverTooltips.add(new TooltipBox(r, tip));
            }
        }
        // Guide pager inside the well (independent of the footer pager, which stays hidden here).
        Rect prevRect = new Rect(x, pagerY, Math.min(52, Math.max(30, w / 5)), pagerH);
        Rect nextRect =
                new Rect(
                        x + w - prevRect.width(),
                        pagerY,
                        prevRect.width(),
                        pagerH);
        drawPill(g, prevRect, "< 前", false, prevRect.contains(mouseX, mouseY));
        drawPill(g, nextRect, "次 >", false, nextRect.contains(mouseX, mouseY));
        clickBoxes.add(
                new ClickBox(
                        prevRect,
                        () -> {
                            guidePage = clampGuidePage(guidePage - 1, entries.size(), pageSize);
                            clearLocalFeedback();
                        }));
        clickBoxes.add(
                new ClickBox(
                        nextRect,
                        () -> {
                            guidePage = clampGuidePage(guidePage + 1, entries.size(), pageSize);
                            clearLocalFeedback();
                        }));
        String pageText = (guidePage + 1) + "/" + totalPages;
        int pageW = font.width(pageText);
        int midX = prevRect.right() + 2;
        int midW = Math.max(10, nextRect.x() - 2 - midX);
        g.text(
                font,
                pageText,
                midX + Math.max(0, (midW - pageW) / 2),
                pagerY + Math.max(1, (pagerH - 8) / 2),
                McUiPalette.INK_PRIMARY,
                false);
    }

    /** Rows area height inside the well above the guide pager (0 on degenerate wells). */
    static int guideRowsAreaHeight(Rect cw, int contentTopY) {
        if (cw == null) {
            return 0;
        }
        int rowsBottom = cw.bottom() - 4 - GUIDE_PAGER_HEIGHT - GUIDE_ROW_GAP;
        return Math.max(0, rowsBottom - contentTopY);
    }

    /**
     * Rows per guide page for the given well geometry. Width budget: the longest seed display
     * text ("さつまいもの種 — …100C（解放後）") measures ~414px at the JP 9px / ASCII 6px estimate,
     * so 4 rows need {@code >=215px} of text width to show it in two lines; narrower wells use
     * 3 taller rows (three wrapped lines). Height budget: the largest row count whose row
     * height still reaches 25px (at least two 9px text lines plus padding).
     */
    static int guidePageSize(int rowsAreaHeightPx, int textAvailWidthPx) {
        int byWidth = textAvailWidthPx >= 215 ? 4 : 3;
        int byHeight = 1;
        for (int n = GUIDE_PAGE_SIZE; n >= 1; n--) {
            int rowH = (rowsAreaHeightPx - GUIDE_ROW_GAP * (n - 1)) / n;
            if (rowH >= 25) {
                byHeight = n;
                break;
            }
        }
        return Math.max(1, Math.min(byWidth, byHeight));
    }

    /** Wrapped guide lines that fit a row: text at +2px, 9px steps, 9px glyphs, 1px spare. */
    static int guideTextMaxLines(int rowHeightPx) {
        return Math.max(1, (rowHeightPx - 3) / GUIDE_LINE_HEIGHT);
    }

    static int guideTotalPages(int entryCount, int pageSize) {
        int size = Math.max(1, pageSize);
        if (entryCount <= 0) {
            return 1;
        }
        return (entryCount + size - 1) / size;
    }

    static int guideTotalPages(int entryCount) {
        return guideTotalPages(entryCount, GUIDE_PAGE_SIZE);
    }

    static int clampGuidePage(int page, int entryCount, int pageSize) {
        return Math.max(0, Math.min(Math.max(0, guideTotalPages(entryCount, pageSize) - 1), page));
    }

    static int clampGuidePage(int page, int entryCount) {
        return clampGuidePage(page, entryCount, GUIDE_PAGE_SIZE);
    }

    static List<GuideEntry> guidePageEntries(List<GuideEntry> entries, int page, int pageSize) {
        if (entries == null || entries.isEmpty()) {
            return List.of();
        }
        int size = Math.max(1, pageSize);
        int p = clampGuidePage(page, entries.size(), size);
        int from = Math.min(entries.size(), p * size);
        int to = Math.min(entries.size(), from + size);
        return List.copyOf(entries.subList(from, to));
    }

    static List<GuideEntry> guidePageEntries(List<GuideEntry> entries, int page) {
        return guidePageEntries(entries, page, GUIDE_PAGE_SIZE);
    }

    /** Page size for the current layout, or the default before the first layout.compute. */
    private int currentGuidePageSize() {
        if (layout == null) {
            return GUIDE_PAGE_SIZE;
        }
        Rect cw = layout.rightContentWell();
        int contentTop = cw.y() + 4 + SHOP_SUBTAB_HEIGHT + SHOP_SUBTAB_GAP;
        int textAvailW = Math.max(12, (cw.width() - 10) - 19);
        return guidePageSize(guideRowsAreaHeight(cw, contentTop), textAvailW);
    }

    /** Strips one leading {@code 入手: } / {@code 入手先: } style prefix from a source text. */
    static String stripSourcePrefix(String source) {
        if (source == null) {
            return "";
        }
        String s = source.trim();
        for (String prefix : new String[] {"入手先: ", "入手先：", "入手: ", "入手："}) {
            if (s.startsWith(prefix)) {
                return s.substring(prefix.length()).trim();
            }
        }
        return s;
    }

    /** Guide row text without the redundant source prefix: {@code 名前 — 雑草 (8%) / …}. */
    static String guideDisplayText(GuideEntry entry) {
        if (entry == null) {
            return "";
        }
        String name = nonEmpty(entry.name(), entry.id());
        String source = stripSourcePrefix(entry.sourceText());
        return source.isBlank() ? name : name + " — " + source;
    }

    /** {@code 食材=入手方法} pairs with the source prefix stripped, in ingredient order. */
    static List<String> ingredientSourcePairs(ClassicItem item) {
        if (item == null || item.ingredientSources().isEmpty()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < item.ingredientSources().size(); i++) {
            String source = stripSourcePrefix(item.ingredientSourceAt(i));
            if (source.isBlank()) {
                continue;
            }
            String ingredient =
                    i < item.ingredients().size() && !item.ingredients().get(i).isBlank()
                            ? item.ingredients().get(i)
                            : "食材" + (i + 1);
            parts.add(ingredient + "=" + source);
        }
        return parts;
    }

    /**
     * Inspector source lines (at most two entries, each meant to fit one parchment line):
     * the first pair carries the {@code 入手先: } label, remaining pairs join on line two.
     */
    static List<String> ingredientSourceLines(ClassicItem item) {
        List<String> pairs = ingredientSourcePairs(item);
        if (pairs.isEmpty()) {
            return List.of();
        }
        if (pairs.size() == 1) {
            return List.of("入手先: " + pairs.get(0));
        }
        return List.of(
                "入手先: " + pairs.get(0),
                String.join("、", pairs.subList(1, pairs.size())));
    }

    /** Shortened one-line {@code 入手先: 食材=入手方法 他N件} summary for the classic inspector. */
    static String ingredientSourcesSummary(ClassicItem item) {
        List<String> pairs = ingredientSourcePairs(item);
        if (pairs.isEmpty()) {
            return "";
        }
        return pairs.size() == 1
                ? "入手先: " + pairs.get(0)
                : "入手先: " + pairs.get(0) + " 他" + (pairs.size() - 1) + "件";
    }

    // ======================== Tab 6: settings ========================

    private void renderSettingsTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect cw = layout.rightContentWell();
        int x = cw.x() + 5;
        int w = cw.width() - 10;
        int y = cw.y() + 4;

        // Single full-width minigame toggle here; the classic-chest entry lives only in the
        // footer primary action (one entry point, no duplicate button).
        List<Rect> row = splitRow(new Rect(x, y, w, 15), 1, 4);
        boolean minigame = snapshot.settings().minigameEnabled();
        drawStudioButton(g, row.get(0), minigame ? "ミニゲーム: ON" : "ミニゲーム: OFF", mouseX, mouseY, true);
        clickBoxes.add(
                new ClickBox(
                        row.get(0),
                        () -> {
                            setLocalFeedback(
                                    minigame ? "引き上げミニゲーム: OFF" : "引き上げミニゲーム: ON",
                                    CookingSnapshot.TONE_INFO);
                            CookingNetworking.toggleMinigame(generation());
                        }));
        y += 19;

        var settings = snapshot.settings();
        int contentBottom = cw.bottom() - 4;
        g.text(font, trim("設置中の大皿 (" + settings.feasts().size() + "/" + settings.maxFeasts() + ")", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 11;
        int shownFeasts = 0;
        for (int i = 0; i < settings.feasts().size(); i++) {
            if (y + 13 > contentBottom) {
                break;
            }
            shownFeasts++;
            var feast = settings.feasts().get(i);
            Rect r = new Rect(x, y, w, 13);
            boolean hovered = r.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
            String label =
                    feast.dishName()
                            + " " + starsText(feast.stars())
                            + " 残" + feast.servingsLeft() + "/" + feast.maxServings()
                            + " @" + feast.world() + " (" + feast.x() + "," + feast.y() + "," + feast.z() + ")";
            g.text(font, trim(label, Math.max(16, w - 8)), r.x() + 4, r.y() + 3, McUiPalette.INK_PRIMARY, false);
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            List.of(
                                    Component.literal(feast.dishName()).withStyle(ChatFormatting.GOLD),
                                    Component.literal("残り " + feast.servingsLeft() + "/" + feast.maxServings() + "人分").withStyle(ChatFormatting.WHITE),
                                    Component.literal(feast.world() + " (" + feast.x() + ", " + feast.y() + ", " + feast.z() + ")").withStyle(ChatFormatting.GRAY))));
            y += 15;
        }
        if (settings.feasts().isEmpty()) {
            if (y + 11 <= contentBottom) {
                // Wrap into the free space below (reserving room for the stations list)
                // instead of ellipsizing the whole sentence on one line.
                int feastEmptyH = Math.max(10, Math.min(30, contentBottom - y - 24));
                drawWrappedLightText(
                        g,
                        "大皿はまだ設置されていません（調理器具の前で料理すると設置できます）",
                        x,
                        y,
                        w,
                        feastEmptyH,
                        McUiPalette.INK_PRIMARY,
                        false);
                y += feastEmptyH + 2;
            }
        } else if (settings.feasts().size() > shownFeasts) {
            if (y + 11 <= contentBottom) {
                g.text(font, trim("他 " + (settings.feasts().size() - shownFeasts) + "台…", w), x, y, McUiPalette.INK_PRIMARY, false);
                y += 12;
            }
        }
        y += 3;

        if (y + 11 > contentBottom) {
            return;
        }
        g.text(font, trim("調理器具 (" + settings.stations().size() + "台)", w), x, y, McUiPalette.INK_PRIMARY, false);
        y += 11;
        int shownStations = 0;
        for (int i = 0; i < settings.stations().size(); i++) {
            if (y + 13 > contentBottom) {
                break;
            }
            shownStations++;
            var station = settings.stations().get(i);
            Rect r = new Rect(x, y, w, 13);
            boolean hovered = r.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, station.busy() ? McUiPalette.INK_AMBER : McUiPalette.ACCENT_NONE);
            int slotX = r.x() + 2;
            drawScaledItem(g, stationFallbackStack(station.type()), slotX + 1, r.y() + 1, 11f / 16f);
            String status = station.statusText().isBlank() ? (station.busy() ? "使用中" : "待機中") : station.statusText();
            String label = station.typeName() + " — " + status;
            String worldShown = trim(station.world(), 60);
            int locW = font.width(worldShown);
            g.text(font, trim(label, Math.max(16, r.width() - 26 - locW)), r.x() + 18, r.y() + 3, station.busy() ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY, false);
            g.text(font, worldShown, r.right() - 4 - locW, r.y() + 3, McUiPalette.INK_SECONDARY, false);
            hoverTooltips.add(
                    new TooltipBox(
                            r,
                            List.of(
                                    Component.literal(station.typeName()).withStyle(ChatFormatting.GOLD),
                                    Component.literal("状態: " + status).withStyle(ChatFormatting.WHITE),
                                    Component.literal(station.world() + " (" + station.x() + ", " + station.y() + ", " + station.z() + ")").withStyle(ChatFormatting.GRAY))));
            y += 15;
        }
        if (settings.stations().isEmpty()) {
            if (y + 11 <= contentBottom) {
                g.text(font, trim("設置中の調理器具はありません", w), x, y, McUiPalette.INK_PRIMARY, false);
            }
        } else if (settings.stations().size() > shownStations && y + 11 <= contentBottom) {
            g.text(font, trim("他 " + (settings.stations().size() - shownStations) + "台…", w), x, y, McUiPalette.INK_PRIMARY, false);
        }
    }

    // ======================== shared drawing helpers ========================

    private void drawPill(GuiGraphicsExtractor g, Rect r, String label, boolean active, boolean hovered) {
        if (active) {
            g.fill(r.x(), r.y(), r.right(), r.bottom(), McUiPalette.PARCHMENT_BG);
            g.outline(r.x(), r.y(), r.width(), r.height(), McUiPalette.PARCHMENT_BORDER);
            g.fill(r.x() + 1, r.bottom() - 2, r.right() - 1, r.bottom(), McUiPalette.TAB_ACTIVE_GOLD);
        } else {
            McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
        }
        String shown = trim(label, Math.max(6, r.width() - 6));
        int tw = font.width(shown);
        g.text(
                font,
                shown,
                r.x() + Math.max(1, (r.width() - tw) / 2),
                r.y() + Math.max(1, (r.height() - 8) / 2),
                active ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY,
                false);
    }

    private void drawWrappedLightText(
            GuiGraphicsExtractor g, String text, int x, int y, int w, int h, int color) {
        drawWrappedLightText(g, text, x, y, w, h, color, false);
    }

    /** Japanese line-start kinsoku: these code points must never begin a wrapped line. */
    static boolean isLineStartForbidden(int codePoint) {
        return codePoint == '。'
                || codePoint == '、'
                || codePoint == '）'
                || codePoint == '」'
                || codePoint == '』'
                || codePoint == '！'
                || codePoint == '？'
                || codePoint == '・'
                || codePoint == 'ー'
                || codePoint == 'ァ'
                || codePoint == 'ィ'
                || codePoint == 'ゥ'
                || codePoint == 'ェ'
                || codePoint == 'ォ'
                || codePoint == 'ッ'
                || codePoint == 'ャ'
                || codePoint == 'ュ'
                || codePoint == 'ョ'
                || codePoint == 'ぁ'
                || codePoint == 'ぃ'
                || codePoint == 'ぅ'
                || codePoint == 'ぇ'
                || codePoint == 'ぉ'
                || codePoint == 'っ'
                || codePoint == 'ゃ'
                || codePoint == 'ゅ'
                || codePoint == 'ょ';
    }

    /**
     * Applies line-start kinsoku to already-wrapped lines: when a line begins with a
     * forbidden code point, the last code point of the previous line moves down in front
     * of it (so the punctuation is no longer stranded at a line head). A one-code-point
     * previous line merges into the current line instead of becoming empty. A run of
     * {@code '★'} split across lines is reunited on the next line instead: when the
     * current line starts with {@code '★'} and the previous line ends with {@code '★'},
     * every trailing {@code '★'} of the previous line moves down in front of it (so a
     * star run such as {@code "★★★"} is never torn in two); a previous line consisting
     * only of {@code '★'} merges into the current line rather than becoming empty.
     * {@code wrapLines} re-runs this after every width re-split, so a re-split landing
     * inside a star run is reunited the same way instead of splitting it again.
     */
    static List<String> applyLineStartKinsoku(List<String> lines) {
        List<String> out = new ArrayList<>(lines == null ? List.of() : lines);
        int i = 1;
        while (i < out.size()) {
            String cur = out.get(i);
            if (cur == null || cur.isEmpty()) {
                i++;
                continue;
            }
            if (cur.codePointAt(0) == '★') {
                String prevStar = out.get(i - 1);
                if (prevStar == null
                        || prevStar.isEmpty()
                        || prevStar.codePointBefore(prevStar.length()) != '★') {
                    i++;
                    continue;
                }
                int starStart = prevStar.length();
                while (starStart > 0) {
                    int cp = prevStar.codePointBefore(starStart);
                    if (cp != '★') {
                        break;
                    }
                    starStart -= Character.charCount(cp);
                }
                if (starStart == 0) {
                    out.set(i - 1, prevStar + cur);
                    out.remove(i);
                    continue;
                }
                out.set(i - 1, prevStar.substring(0, starStart));
                out.set(i, prevStar.substring(starStart) + cur);
                i++;
                continue;
            }
            if (!isLineStartForbidden(cur.codePointAt(0))) {
                i++;
                continue;
            }
            String prev = out.get(i - 1);
            if (prev == null || prev.isEmpty()) {
                i++;
                continue;
            }
            int prevCount = prev.codePointCount(0, prev.length());
            if (prevCount <= 1) {
                out.set(i - 1, prev + cur);
                out.remove(i);
                continue;
            }
            int cut = prev.offsetByCodePoints(0, prevCount - 1);
            String moved = prev.substring(cut);
            if (isLineStartForbidden(moved.codePointAt(0))) {
                out.set(i - 1, prev + cur);
                out.remove(i);
                continue;
            }
            out.set(i - 1, prev.substring(0, cut));
            out.set(i, moved + cur);
            i++;
        }
        return out;
    }

    /**
     * Wraps {@code text} to {@code maxPx} using the screen font, honoring explicit newlines
     * and Japanese line-start kinsoku (a following line never starts with {@code 。} etc.;
     * the previous line's last character moves down instead, and any line left over-wide by
     * that move is re-split so scissored drawing never clips a character away).
     */
    private List<String> wrapLines(String text, int maxPx) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty() || maxPx <= 4) {
            return out;
        }
        for (String paragraph : text.split("\n", -1)) {
            List<String> lines = new ArrayList<>();
            String rest = paragraph;
            while (!rest.isEmpty() && font.width(rest) > maxPx) {
                String part = font.plainSubstrByWidth(rest, maxPx, false);
                if (part.isEmpty() || part.length() >= rest.length()) {
                    break;
                }
                lines.add(part);
                rest = rest.substring(part.length());
            }
            if (!rest.isEmpty() || lines.isEmpty()) {
                lines.add(rest);
            }
            lines = applyLineStartKinsoku(lines);
            for (int iter = 0; iter < lines.size() + 4; iter++) {
                int overIdx = -1;
                for (int i = 0; i < lines.size(); i++) {
                    if (font.width(lines.get(i)) > maxPx) {
                        overIdx = i;
                        break;
                    }
                }
                if (overIdx < 0) {
                    break;
                }
                String line = lines.get(overIdx);
                String head = font.plainSubstrByWidth(line, maxPx, false);
                if (head.isEmpty() || head.length() >= line.length()) {
                    break;
                }
                lines.set(overIdx, head);
                lines.add(overIdx + 1, line.substring(head.length()));
                lines = applyLineStartKinsoku(lines);
            }
            out.addAll(lines);
        }
        return out;
    }

    /**
     * Concise one-line form of a long buff summary for the narrow inspector card: when the
     * full {@code a / b / c} summary would ellipsize mid-list anyway, show the first buff
     * plus a marker that more follow (the full summary stays in the dish tooltip).
     */
    static String shortenBuffSummary(String summary) {
        if (summary == null) {
            return "";
        }
        String s = summary.trim();
        if (s.isEmpty() || s.length() <= 18) {
            return s;
        }
        String[] parts = s.split(" / ", -1);
        if (parts.length <= 1 || parts[0].isBlank()) {
            return s;
        }
        return parts[0].trim() + " 他";
    }

    /** Held-ingredient summary for the consult inspector card ({@code お米×4、トマト×2}). */
    static String heldIngredientsSummary(List<CookingSnapshot.ConsultIngredient> held) {
        if (held == null || held.isEmpty()) {
            return "なし";
        }
        List<String> parts = new ArrayList<>();
        for (CookingSnapshot.ConsultIngredient ing : held) {
            if (ing != null && !ing.name().isBlank()) {
                parts.add(ing.name() + "×" + ing.count());
            }
        }
        return parts.isEmpty() ? "なし" : String.join("、", parts);
    }

    private void drawWrappedLightText(
            GuiGraphicsExtractor g, String text, int x, int y, int w, int h, int color, boolean shadow) {
        if (text == null || text.isEmpty() || w <= 8 || h <= 6) {
            return;
        }
        List<String> lines = wrapLines(text, Math.max(12, w));
        int maxLines = Math.max(1, h / 10);
        g.enableScissor(x, y, x + w, y + h);
        try {
            int shown = Math.min(lines.size(), maxLines);
            for (int i = 0; i < shown; i++) {
                g.text(font, lines.get(i), x, y + i * 10, color, shadow);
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

    private static List<Rect> grid5x4(Rect region) {
        int cols = CookingLayoutMath.GRID_COLS;
        int rows = CookingLayoutMath.GRID_ROWS;
        int gapX = 3;
        int gapY = 2;
        int cellW = Math.max(1, (region.width() - gapX * (cols - 1)) / cols);
        int cellH = Math.max(1, (region.height() - gapY * (rows - 1)) / rows);
        List<Rect> out = new ArrayList<>(cols * rows);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                out.add(
                        new Rect(
                                region.x() + c * (cellW + gapX),
                                region.y() + r * (cellH + gapY),
                                cellW,
                                cellH));
            }
        }
        return out;
    }

    /**
     * Studio vessel pills as a 4-column x 2-row grid filling {@code area} (8 rects in
     * {@link #VESSEL_IDS} order), so each label gets a quarter of the well width instead
     * of an eighth and long labels such as グラス render whole.
     */
    static List<Rect> vesselPillRects(Rect area) {
        int cols = 4;
        int rows = 2;
        int gapX = 2;
        int gapY = 2;
        int cellW = Math.max(8, (area.width() - gapX * (cols - 1)) / cols);
        int cellH = Math.max(8, (area.height() - gapY * (rows - 1)) / rows);
        List<Rect> out = new ArrayList<>(VESSEL_IDS.length);
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                if (idx >= VESSEL_IDS.length) {
                    break;
                }
                int x = area.x() + c * (cellW + gapX);
                int y = area.y() + r * (cellH + gapY);
                int w = c == cols - 1 ? Math.max(8, area.right() - x) : cellW;
                int h = r == rows - 1 ? Math.max(8, area.bottom() - y) : cellH;
                out.add(new Rect(x, y, w, h));
            }
        }
        return out;
    }

    private static List<Rect> splitRow(Rect row, int count, int gap) {
        int safeCount = Math.max(1, count);
        int totalGap = gap * (safeCount - 1);
        int itemW = Math.max(8, (row.width() - totalGap) / safeCount);
        List<Rect> out = new ArrayList<>(safeCount);
        int x = row.x();
        for (int i = 0; i < safeCount; i++) {
            int w = i == safeCount - 1 ? Math.max(8, row.right() - x) : itemW;
            out.add(new Rect(x, row.y(), w, row.height()));
            x += w + gap;
        }
        return out;
    }

    // ======================== input & lifecycle ========================

    @Override
    public void tick() {
        super.tick();
        long now = System.currentTimeMillis();
        long dt = Math.max(0L, Math.min(250L, now - lastTickMs));
        lastTickMs = now;
        if (autoRotate && !draggingStage && !FovClientSettings.reduceMotion() && dt > 0) {
            previewYaw = (previewYaw + dt * AUTO_ROTATE_DEG_PER_MS) % 360f;
        }
        // Auto-release a stuck outgoing transition (e.g. the open request was dropped).
        if (transitioningOut
                && transitioningOutAtMs > 0L
                && now - transitioningOutAtMs >= 2_500L) {
            transitioningOut = false;
            transitioningOutAtMs = 0L;
            setLocalFeedback("画面切替がタイムアウトしました", CookingSnapshot.TONE_WARN);
        }
        // Keep the back-to-menu button's lock state (raid etc.) in sync every tick.
        syncWidgets();
    }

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
        if (layout.stageRect().contains(mx, my)) {
            draggingStage = true;
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingStage) {
            previewYaw = (previewYaw + (float) dragX * 0.45f) % 360f;
            if (previewYaw < 0f) {
                previewYaw += 360f;
            }
            previewPitch = Math.max(-80f, Math.min(85f, previewPitch + (float) dragY * 0.35f));
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingStage = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null
                && snapshot != null
                && layout.rightContentWell().contains(mouseX, mouseY)
                && showPagerControls()) {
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
        // No screen-owned GPU texture to release: the fallback preview lives in the shared
        // CookingVisualGpuCache preview stage, released by that cache on clear/reload.
        fallbackMesh = null;
        fallbackCacheKey = "";
        super.removed();
    }

    private void notifyServerCloseOnce() {
        if (!closeNotified && !serverInitiatedClose) {
            closeNotified = true;
            CookingNetworking.close(generation());
        }
        closeNotified = true;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== actions ========================

    private void clearLocalFeedback() {
        localFeedback = "";
        localFeedbackTone = CookingSnapshot.TONE_INFO;
    }

    private void setLocalFeedback(String message, String tone) {
        localFeedback = message == null ? "" : message;
        localFeedbackTone = CookingSnapshot.normalizeNoticeTone(tone);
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
        if (transitioningOut || tab == null || tab.isBlank()) {
            return;
        }
        clearLocalFeedback();
        resetDeleteConfirm();
        localTabOverride = CookingSnapshot.normalizeTab(tab);
        syncWidgets();
        CookingNetworking.selectTab(localTabOverride, generation());
    }

    private void onBackToMenu() {
        if (transitioningOut) {
            return;
        }
        HubClientMod.requestConfirmedMenuReturn(
                minecraft,
                this,
                "cooking",
                () -> true,
                () -> {
                    transitioningOut = true;
                    notifyServerCloseOnce();
                });
    }

    private void onPrimaryAction() {
        if (transitioningOut) {
            return;
        }
        clearLocalFeedback();
        switch (effectiveTab()) {
            case CookingSnapshot.TAB_CLASSIC -> {
                JournalMilestone claimable = firstClaimableMilestone();
                if (claimable != null && allowDebouncedAction()) {
                    CookingNetworking.claimJournal(claimable.id(), generation());
                }
            }
            case CookingSnapshot.TAB_AI -> {
                AiDexItem selected = snapshot.selectedAiItem();
                if (selected != null && selected.canEditVisual()) {
                    resetDeleteConfirm();
                    CookingNetworking.studioSelect(selected.comboHash(), "", generation());
                    localTabOverride = CookingSnapshot.TAB_STUDIO;
                    syncWidgets();
                } else if (selected != null) {
                    setLocalFeedback("この料理の見た目は考案者本人のみ編集できます", CookingSnapshot.TONE_WARN);
                } else {
                    setLocalFeedback("AI料理がありません", CookingSnapshot.TONE_WARN);
                }
            }
            case CookingSnapshot.TAB_CONSULT -> {
                if (!snapshot.chefConsult().loading()
                        && snapshot.chefConsult().aiCooldownSec() <= 0
                        && allowDebouncedAction()) {
                    CookingNetworking.chefConsult(generation());
                }
            }
            case CookingSnapshot.TAB_STUDIO -> onStudioGenerateAi();
            case CookingSnapshot.TAB_SHOP -> {
                beginTransitionOut();
                if (!CookingNetworking.openTraderShop("food", generation())) {
                    transitioningOut = false;
                    transitioningOutAtMs = 0L;
                    setLocalFeedback(
                            "商店画面を開けませんでした（接続を確認してください）",
                            CookingSnapshot.TONE_WARN);
                    syncWidgets();
                }
            }
            case CookingSnapshot.TAB_SETTINGS -> {
                beginTransitionOut();
                if (!CookingNetworking.openClassicChest(generation())) {
                    transitioningOut = false;
                    transitioningOutAtMs = 0L;
                    setLocalFeedback(
                            "チェスト画面を開けませんでした（接続を確認してください）",
                            CookingSnapshot.TONE_WARN);
                    syncWidgets();
                }
            }
            default -> {}
        }
    }

    private void stepPage(int delta) {
        int total = totalPages();
        int next = Math.max(0, Math.min(total - 1, currentPage() + delta));
        if (next == currentPage()) {
            syncWidgets();
            return;
        }
        switch (effectiveTab()) {
            case CookingSnapshot.TAB_CLASSIC -> {
                classicPage = next;
                syncWidgets();
                CookingNetworking.classicFilter(snapshot.classicDex().categoryFilter(), next, generation());
            }
            case CookingSnapshot.TAB_AI -> {
                aiPage = next;
                syncWidgets();
                CookingNetworking.aiDexPage(next, snapshot.aiDex().selectedComboHash(), generation());
            }
            case CookingSnapshot.TAB_STUDIO -> {
                studioPage = next;
                syncWidgets();
            }
            default -> syncWidgets();
        }
    }

    // ======================== tooltips ========================

    private List<Component> findHoveredWidgetTooltip(int mouseX, int mouseY) {
        for (var child : children()) {
            if (child instanceof CookingStoneButton btn && btn.visible && btn.isMouseOver(mouseX, mouseY)) {
                List<Component> lines = btn.tooltipLines();
                if (lines != null && !lines.isEmpty()) {
                    return lines;
                }
            }
        }
        return null;
    }

    private List<Component> findCustomTooltip(int mouseX, int mouseY) {
        for (int i = hoverTooltips.size() - 1; i >= 0; i--) {
            TooltipBox box = hoverTooltips.get(i);
            if (box.rect().contains(mouseX, mouseY)) {
                return box.lines();
            }
        }
        return null;
    }

    private List<Component> buildClassicTooltip(ClassicItem item) {
        List<Component> tip = new ArrayList<>();
        String title = item.discovered() ? nonEmpty(item.name(), item.dishId()) : "？？？（未発見）";
        tip.add(Component.literal(title).withStyle(item.discovered() ? ChatFormatting.GOLD : ChatFormatting.GRAY));
        String categoryLabel = CookingLayoutMath.categoryFullLabel(nonEmpty(item.category(), ""));
        tip.add(
                Component.literal(
                                (categoryLabel.isBlank() ? "" : categoryLabel + " / ")
                                        + nonEmpty(item.stationName(), item.station()))
                        .withStyle(ChatFormatting.WHITE));
        if (!item.ingredients().isEmpty()) {
            tip.add(Component.literal("食材: " + joinTrim(item.ingredients())).withStyle(ChatFormatting.AQUA));
        }
        for (int i = 0; i < item.ingredientSources().size(); i++) {
            String source = item.ingredientSourceAt(i);
            if (source == null || source.isBlank()) {
                continue;
            }
            String ingredient =
                    i < item.ingredients().size() && !item.ingredients().get(i).isBlank()
                            ? item.ingredients().get(i)
                            : "食材" + (i + 1);
            tip.add(
                    Component.literal(
                                    "入手先: " + ingredient + " - " + stripSourcePrefix(source))
                            .withStyle(ChatFormatting.GRAY));
        }
        if (!item.buffsSummary().isBlank()) {
            tip.add(Component.literal(item.buffsSummary()).withStyle(ChatFormatting.GREEN));
        }
        if (!item.preferredFishHint().isBlank()) {
            tip.add(Component.literal(item.preferredFishHint()).withStyle(ChatFormatting.GRAY));
        }
        tip.add(
                Component.literal(
                                "最高★" + item.bestStars() + " / 調理 " + item.cookCount() + "回")
                        .withStyle(ChatFormatting.YELLOW));
        return tip;
    }

    private List<Component> buildAiTooltip(AiDexItem item) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal(nonEmpty(item.dishName(), "AI創作料理")).withStyle(ChatFormatting.GOLD));
        tip.add(
                Component.literal(
                                "器: " + vesselLabel(item.vessel()) + " / " + nonEmpty(item.stationName(), item.station()))
                        .withStyle(ChatFormatting.WHITE));
        tip.add(
                Component.literal(
                                "シナジー " + starsText(item.synergy())
                                        + (item.bizarre() ? " / 奇抜な組み合わせ" : "")
                                        + " / " + item.timesCooked() + "回調理")
                        .withStyle(ChatFormatting.YELLOW));
        if (!item.ingredients().isEmpty()) {
            tip.add(Component.literal("食材: " + joinTrim(item.ingredients())).withStyle(ChatFormatting.AQUA));
        }
        if (!item.comment().isBlank()) {
            tip.add(Component.literal(item.comment()).withStyle(ChatFormatting.WHITE));
        }
        if (!item.buffsSummary().isBlank()) {
            tip.add(Component.literal(item.buffsSummary()).withStyle(ChatFormatting.GREEN));
        }
        if (!item.discovererName().isBlank()) {
            tip.add(Component.literal("発見者: " + item.discovererName()).withStyle(ChatFormatting.GRAY));
        }
        tip.add(Component.literal("クリックで選択 / 見た目編集で3D化").withStyle(ChatFormatting.GRAY));
        return tip;
    }

    private List<Component> buildMilestoneTooltip(JournalMilestone m) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal(m.title()).withStyle(ChatFormatting.GOLD));
        if (!m.description().isBlank()) {
            tip.add(Component.literal(m.description()).withStyle(ChatFormatting.WHITE));
        }
        tip.add(Component.literal("進捗: " + m.progress() + "/" + m.target()).withStyle(ChatFormatting.AQUA));
        if (!m.rewardLabel().isBlank()) {
            tip.add(Component.literal("報酬: " + m.rewardLabel()).withStyle(ChatFormatting.GREEN));
        }
        if (!m.titleReward().isBlank()) {
            tip.add(Component.literal("称号: " + m.titleReward()).withStyle(ChatFormatting.YELLOW));
        }
        if (m.equipped()) {
            tip.add(Component.literal("装備中").withStyle(ChatFormatting.GREEN));
        } else if (m.claimed()) {
            tip.add(Component.literal("受取済み（クリックで装備を切替）").withStyle(ChatFormatting.GRAY));
        } else if (m.completed()) {
            tip.add(Component.literal("クリックして報酬を受取！").withStyle(ChatFormatting.YELLOW));
        }
        return tip;
    }

    private List<Component> buildShopTooltip(ShopItem item, boolean locked, boolean afford) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal(item.name()).withStyle(ChatFormatting.GOLD));
        if (!item.description().isBlank()) {
            tip.add(Component.literal(item.description()).withStyle(ChatFormatting.WHITE));
        }
        tip.add(
                Component.literal("価格: ¥" + formatComma(item.priceCoins()))
                        .withStyle(afford && !locked ? ChatFormatting.GREEN : ChatFormatting.RED));
        if (item.equipment()) {
            // B-238 utensil: shared reject reason, or the mail-claim guidance.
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
        } else if (locked) {
            tip.add(Component.literal("『食料品 マロン』と話すと解放されます").withStyle(ChatFormatting.YELLOW));
        } else if (afford) {
            tip.add(Component.literal("クリックで購入").withStyle(ChatFormatting.YELLOW));
        } else {
            tip.add(Component.literal("コインが不足しています").withStyle(ChatFormatting.DARK_RED));
        }
        if ("utensil".equalsIgnoreCase(item.kind())) {
            tip.add(
                    Component.literal("設置 " + item.ownedPlacedCount() + "/" + Math.max(1, item.maxPlacedCount()) + "台")
                            .withStyle(ChatFormatting.GRAY));
        }
        return tip;
    }

    private List<Component> primaryActionTooltip() {
        return switch (effectiveTab()) {
            case CookingSnapshot.TAB_CLASSIC -> {
                JournalMilestone m = firstClaimableMilestone();
                yield m != null
                        ? List.of(Component.literal("手帳報酬: " + m.title()).withStyle(ChatFormatting.GREEN))
                        : List.of(Component.literal("シェフ手帳の達成状況").withStyle(ChatFormatting.GOLD));
            }
            case CookingSnapshot.TAB_AI -> {
                AiDexItem selected = snapshot.selectedAiItem();
                if (selected == null) {
                    yield List.of(
                            Component.literal("AI料理がありません").withStyle(ChatFormatting.RED),
                            Component.literal("料理を作成するとここから見た目を編集できます")
                                    .withStyle(ChatFormatting.GRAY));
                }
                if (!selected.canEditVisual()) {
                    yield List.of(
                            Component.literal("見た目の編集は考案者本人（またはOP）のみ可能です")
                                    .withStyle(ChatFormatting.RED),
                            Component.literal("他のプレイヤーの料理は閲覧のみです")
                                    .withStyle(ChatFormatting.GRAY));
                }
                yield List.of(
                        Component.literal("選択中の料理を見た目スタジオで編集").withStyle(ChatFormatting.GOLD));
            }
            case CookingSnapshot.TAB_CONSULT -> {
                if (snapshot.chefConsult().loading()) {
                    yield List.of(Component.literal("相談中…").withStyle(ChatFormatting.GRAY));
                }
                if (snapshot.chefConsult().aiCooldownSec() > 0) {
                    yield List.of(
                            Component.literal("あと" + snapshot.chefConsult().aiCooldownSec() + "秒で相談できます")
                                    .withStyle(ChatFormatting.RED));
                }
                yield List.of(
                        Component.literal("手持ち食材でシェフに相談（材料消費なし）")
                                .withStyle(ChatFormatting.GOLD),
                        Component.literal("本日の残り回数: " + snapshot.chefConsult().aiRemainingToday() + "回")
                                .withStyle(ChatFormatting.GRAY));
            }
            case CookingSnapshot.TAB_STUDIO -> {
                String reason = studioGenerateAiBlockReason();
                yield reason.isEmpty()
                        ? List.of(Component.literal("対象料理の見た目をAI生成").withStyle(ChatFormatting.GOLD))
                        : List.of(Component.literal(reason).withStyle(ChatFormatting.RED));
            }
            case CookingSnapshot.TAB_SHOP ->
                    List.of(Component.literal("食料品商マロンと取引").withStyle(ChatFormatting.GOLD));
            case CookingSnapshot.TAB_SETTINGS ->
                    List.of(Component.literal("旧来のチェストGUIで開く").withStyle(ChatFormatting.GOLD));
            default -> List.of(Component.literal("料理メニュー").withStyle(ChatFormatting.GOLD));
        };
    }

    // ======================== pagination & helpers ========================

    private int currentPage() {
        return switch (effectiveTab()) {
            case CookingSnapshot.TAB_CLASSIC -> classicPage;
            case CookingSnapshot.TAB_AI -> aiPage;
            case CookingSnapshot.TAB_STUDIO -> studioPage;
            default -> 0;
        };
    }

    private boolean showPagerControls() {
        String tab = effectiveTab();
        if (CookingSnapshot.TAB_CLASSIC.equals(tab) || CookingSnapshot.TAB_AI.equals(tab)) {
            return true;
        }
        return CookingSnapshot.TAB_STUDIO.equals(tab) && studioTotalPages() > 1;
    }

    private int totalPages() {
        return switch (effectiveTab()) {
            case CookingSnapshot.TAB_CLASSIC -> classicTotalPages();
            case CookingSnapshot.TAB_AI -> aiTotalPages();
            case CookingSnapshot.TAB_STUDIO -> studioTotalPages();
            default -> 1;
        };
    }

    private int classicTotalPages() {
        int reported = snapshot.classicDex().totalPages();
        if (reported > 0) {
            return Math.max(1, reported);
        }
        return Math.max(
                1,
                (snapshot.classicDex().items().size() + CookingLayoutMath.SLOTS_PER_PAGE - 1)
                        / CookingLayoutMath.SLOTS_PER_PAGE);
    }

    private int aiTotalPages() {
        int reported = snapshot.aiDex().totalPages();
        if (reported > 0) {
            return Math.max(1, reported);
        }
        return Math.max(
                1,
                (snapshot.aiDex().items().size() + CookingLayoutMath.SLOTS_PER_PAGE - 1)
                        / CookingLayoutMath.SLOTS_PER_PAGE);
    }

    private int studioTotalPages() {
        int visible = Math.max(1, studioVisibleRows);
        return Math.max(1, (snapshot.studio().myCustomArts().size() + visible - 1) / visible);
    }

    private void clampPages() {
        classicPage = Math.max(0, Math.min(classicTotalPages() - 1, classicPage));
        aiPage = Math.max(0, Math.min(aiTotalPages() - 1, aiPage));
        studioPage = Math.max(0, Math.min(studioTotalPages() - 1, studioPage));
        int guideCount = snapshot == null || snapshot.guide() == null ? 0 : snapshot.guide().entries().size();
        guidePage = clampGuidePage(guidePage, guideCount, currentGuidePageSize());
    }

    private JournalMilestone firstClaimableMilestone() {
        for (JournalMilestone m : snapshot.chefJournal().milestones()) {
            if (m.completed() && !m.claimed()) {
                return m;
            }
        }
        return null;
    }

    private static String defaultHintForTab(String tab) {
        return switch (tab) {
            case CookingSnapshot.TAB_AI -> "料理をクリックで選択 · 見た目編集でスタジオへ";
            case CookingSnapshot.TAB_CONSULT -> "食材を持って「シェフに相談」 · 材料消費なし";
            case CookingSnapshot.TAB_STUDIO -> "AI生成・PNG読込・左ドラッグで3D回転";
            case CookingSnapshot.TAB_SHOP -> "カードをクリックして購入 · 器具はマロンで解放";
            case CookingSnapshot.TAB_SETTINGS -> "ミニゲーム切替 · 大皿と調理器具の一覧";
            default -> "カテゴリと料理タイルで詳細表示 · 手帳報酬は下部バー";
        };
    }

    private static String vesselLabel(String vesselId) {
        if (vesselId == null) {
            return "皿";
        }
        for (int i = 0; i < VESSEL_IDS.length; i++) {
            if (VESSEL_IDS[i].equalsIgnoreCase(vesselId.trim())) {
                return VESSEL_LABELS[i];
            }
        }
        return "皿";
    }

    private static ItemStack vesselFallbackStack(String vessel) {
        Item item =
                switch (vessel == null ? "" : vessel.trim().toLowerCase(Locale.ROOT)) {
                    case "board" -> Items.OAK_SLAB;
                    case "ramen", "donabe", "cauldron" -> Items.BOWL;
                    case "skillet" -> Items.IRON_INGOT;
                    case "parfait" -> Items.GLASS_BOTTLE;
                    case "none" -> Items.COOKED_BEEF;
                    default -> Items.PUMPKIN_PIE;
                };
        return new ItemStack(item);
    }

    private static ItemStack stationFallbackStack(String type) {
        String t = type == null ? "" : type.trim().toLowerCase(Locale.ROOT);
        Item item =
                switch (t) {
                    case "skillet", "iron_skillet" -> Items.IRON_INGOT;
                    case "cutting_board" -> Items.OAK_SLAB;
                    case "stone_oven", "smoker_hearth" -> Items.BRICK;
                    case "cafe_counter" -> Items.CRAFTING_TABLE;
                    default -> Items.FURNACE;
                };
        return new ItemStack(item);
    }

    private static String starsText(int stars) {
        int n = Math.max(0, Math.min(9, stars));
        return "★".repeat(n);
    }

    private static String joinTrim(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "なし";
        }
        String joined = String.join("・", values);
        return joined.isBlank() ? "なし" : joined;
    }

    private static String formatComma(long value) {
        return NumberFormat.getIntegerInstance(Locale.US).format(Math.max(0L, value));
    }

    static String formatMoney(long minor, int scale) {
        long v = Math.max(0L, minor);
        int s = Math.max(0, scale);
        long pow = 1L;
        for (int i = 0; i < s; i++) {
            pow *= 10L;
        }
        long major = pow == 0 ? v : v / pow;
        long frac = pow == 0 ? 0L : v % pow;
        String head = "¥" + NumberFormat.getIntegerInstance(Locale.US).format(major);
        if (s == 0 || frac == 0L) {
            return head;
        }
        String digits = String.format(Locale.ROOT, "%0" + s + "d", frac);
        int end = digits.length();
        while (end > 0 && digits.charAt(end - 1) == '0') {
            end--;
        }
        return end == 0 ? head : head + "." + digits.substring(0, end);
    }

    private static String nonEmpty(String value, String fallback) {
        return value != null && !value.isBlank() ? value : fallback;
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

    /** Light-stone button matching {@link McLightDisabledButton} with clean label fitting. */
    private static final class CookingStoneButton extends Button {
        private final Supplier<List<Component>> tooltipSupplier;

        CookingStoneButton(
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
                int textCol =
                        this.isHoveredOrFocused()
                                ? McUiPalette.DARK_YELLOW
                                : McUiPalette.DARK_TEXT_PRIMARY;
                drawButtonLabel(g, font, label, x, y, w, h, textCol, true);
                return;
            }
            g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
            g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
            if (w >= 4 && h >= 4) {
                g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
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

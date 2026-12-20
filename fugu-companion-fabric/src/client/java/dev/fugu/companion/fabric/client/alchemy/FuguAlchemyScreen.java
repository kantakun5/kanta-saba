package dev.fugu.companion.fabric.client.alchemy;

import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.alchemy.AlchemyAction;
import dev.fugu.companion.client.alchemy.AlchemyCauldronAnimator;
import dev.fugu.companion.client.alchemy.AlchemyCauldronAnimator.Particle;
import dev.fugu.companion.client.alchemy.AlchemyCauldronAnimator.ParticleKind;
import dev.fugu.companion.client.alchemy.AlchemyClientState;
import dev.fugu.companion.client.alchemy.AlchemySnapshot;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.ActiveEffect;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.FuguEntry;
import dev.fugu.companion.client.alchemy.AlchemySnapshot.VanillaEntry;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated Minecraft-native 2-container Alchemy Workbench &amp; Potion Codex ({@code 442x256}),
 * strictly conforming to {@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md} v2:
 * textured stone {@code #C6C6C6}, spruce-wood headers, lantern-lit 2D boiling cauldron stage,
 * top-attached Creative 4 tabs, 1.0x crisp integer fonts, native Mojang purple hover tooltips,
 * zero neon, and {@code F9} {@code reduceMotion} compliance.
 */
public final class FuguAlchemyScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    public static final int MAX_PANEL_W = 442;
    public static final int MAX_PANEL_H = 256;
    public static final int PANEL_GAP = 4;
    public static final int INNER_PAD = 6;
    public static final int GRID_COLS = 5;
    public static final int GRID_ROWS = 5;
    public static final int GRID_CELLS_PER_PAGE = GRID_COLS * GRID_ROWS;
    public static final int ACTIVE_CARDS_PER_PAGE = 4;
    private static final long ACTION_DEBOUNCE_NANOS = 360_000_000L;
    private static final long PENDING_TAB_TIMEOUT_NANOS = 1_500_000_000L;

    private static final Map<String, String> VANILLA_SHORT_LABELS_FULL =
            Map.ofEntries(
                    Map.entry("swiftness", "俊敏"),
                    Map.entry("leaping", "跳躍"),
                    Map.entry("strength", "力"),
                    Map.entry("healing", "治癒"),
                    Map.entry("regeneration", "再生"),
                    Map.entry("fire_resistance", "耐火"),
                    Map.entry("water_breathing", "水中呼吸"),
                    Map.entry("night_vision", "暗視"),
                    Map.entry("invisibility", "透明化"),
                    Map.entry("poison", "毒"),
                    Map.entry("slow_falling", "低速落下"),
                    Map.entry("turtle_master", "タートル"),
                    Map.entry("weakness", "弱体化"),
                    Map.entry("slowness", "鈍化"),
                    Map.entry("harming", "負傷"),
                    Map.entry("oozing", "スライム"),
                    Map.entry("weaving", "巣張り"),
                    Map.entry("wind_charged", "風爆発"),
                    Map.entry("infested", "虫食い"));

    private static final Map<String, String> VANILLA_SHORT_LABELS_COMPACT =
            Map.ofEntries(
                    Map.entry("swiftness", "俊敏"),
                    Map.entry("leaping", "跳躍"),
                    Map.entry("strength", "力"),
                    Map.entry("healing", "治癒"),
                    Map.entry("regeneration", "再生"),
                    Map.entry("fire_resistance", "耐火"),
                    Map.entry("water_breathing", "水中"),
                    Map.entry("night_vision", "暗視"),
                    Map.entry("invisibility", "透明"),
                    Map.entry("poison", "毒"),
                    Map.entry("slow_falling", "低落"),
                    Map.entry("turtle_master", "亀甲"),
                    Map.entry("weakness", "弱体"),
                    Map.entry("slowness", "鈍化"),
                    Map.entry("harming", "負傷"),
                    Map.entry("oozing", "粘液"),
                    Map.entry("weaving", "巣張"),
                    Map.entry("wind_charged", "風爆"),
                    Map.entry("infested", "虫食"));

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(double mx, double my) {
            return width > 0 && height > 0 && mx >= x && mx < right() && my >= y && my < bottom();
        }

        public boolean containedWithin(Rect outer) {
            return outer != null
                    && width > 0
                    && height > 0
                    && x >= outer.x()
                    && y >= outer.y()
                    && right() <= outer.right()
                    && bottom() <= outer.bottom();
        }

        public boolean intersects(Rect other) {
            return other != null
                    && width > 0
                    && height > 0
                    && other.width() > 0
                    && other.height() > 0
                    && x < other.right()
                    && right() > other.x()
                    && y < other.bottom()
                    && bottom() > other.y();
        }
    }

    public record GridSpec(
            int cols,
            int rows,
            int pad,
            int gap,
            int tileW,
            int tileH,
            int startX,
            int startY,
            int cellsPerPage,
            boolean compactPagerActive) {
        public Rect cellRect(int index) {
            int col = index % cols;
            int row = index / cols;
            int tx = startX + col * (tileW + gap);
            int ty = startY + row * (tileH + gap);
            return new Rect(tx, ty, tileW, tileH);
        }
    }

    public record ActiveListSpec(int cardsPerPage, int pad, int gap, int rowH, int startY) {
        public Rect cardRect(Rect well, int index) {
            int rx = well.x() + pad;
            int rw = Math.max(24, well.width() - pad * 2);
            int cy = startY + index * (rowH + gap);
            return new Rect(rx, cy, rw, rowH);
        }
    }

    public record Layout(
            Rect leftPane,
            Rect rightPane,
            Rect tabBar,
            Rect leftHeader,
            Rect cauldronStage,
            Rect infoCardStandard,
            Rect infoCardVanilla,
            Rect modifierBtn,
            Rect brewBtn,
            Rect rankLabelRow,
            Rect rankBar,
            Rect rightHeader,
            Rect f9Badge,
            Rect closeBtn,
            Rect rightWell,
            Rect wellPrevBtn,
            Rect activeClearAllBtn,
            Rect wellNextBtn,
            Rect cauldronStatusRect,
            Rect cauldronActionRow,
            Rect cauldronGuideRect,
            Rect noticeStrip) {
        public Rect tabRect(int idx) {
            int safe = Math.max(0, Math.min(3, idx));
            int gap = 2;
            int tabW = (tabBar.width() - gap * 3) / 4;
            int tx = tabBar.x() + safe * (tabW + gap);
            int w = safe == 3 ? (tabBar.right() - tx) : tabW;
            return new Rect(tx, tabBar.y(), Math.max(24, w), tabBar.height());
        }
    }

    private record ClickBox(Rect rect, Runnable action) {
        boolean contains(double mx, double my) {
            return rect.contains(mx, my);
        }
    }

    private record HoverTip(Rect rect, List<Component> lines) {
        boolean contains(double mx, double my) {
            return rect.contains(mx, my);
        }
    }

    private final Screen parent;
    private final AlchemyCauldronAnimator animator = new AlchemyCauldronAnimator();
    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<HoverTip> hoverTips = new ArrayList<>();

    private AlchemySnapshot snapshot;
    private Layout layout;
    private long lastFrameNanos;
    private long lastActionNanos;
    private int listPage;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;
    private String displayTab = AlchemySnapshot.TAB_DEX;
    private long pendingTabAfterSeq = -1L;
    private long pendingTabUntilNanos;

    // Top-attached Creative tabs above Right Container
    private McCreativeTabButton tabDexBtn;
    private McCreativeTabButton tabVanillaBtn;
    private McCreativeTabButton tabActiveBtn;
    private McCreativeTabButton tabCauldronBtn;

    // Right header close button
    private McLightDisabledButton closeBtn;

    // Left dock action buttons
    private McLightDisabledButton modifierBtn;
    private McLightDisabledButton brewBtn;

    // Right well pagination & ACTIVE tab clearAll
    private McLightDisabledButton prevPageBtn;
    private McLightDisabledButton clearAllBtn;
    private McLightDisabledButton nextPageBtn;

    // Cauldron tab actions
    private McLightDisabledButton stirBtn;
    private McLightDisabledButton refundBtn;
    private McLightDisabledButton minigameBtn;

    public FuguAlchemyScreen(Screen parent) {
        super(Component.literal("禁断の錬金炉"));
        this.parent = parent;
        this.snapshot = AlchemyClientState.get().snapshot();
        this.displayTab = this.snapshot == null ? AlchemySnapshot.TAB_DEX : this.snapshot.tab();
    }

    public void markServerClosed() {
        this.serverClosed = true;
        this.closeNotified = true;
    }

    public void onSnapshotUpdated(AlchemySnapshot updated) {
        if (updated == null) {
            return;
        }
        this.snapshot = updated;
        if (pendingTabAfterSeq >= 0L) {
            if (updated.tab().equals(displayTab) || System.nanoTime() >= pendingTabUntilNanos) {
                pendingTabAfterSeq = -1L;
                if (!updated.tab().equals(displayTab)) {
                    listPage = 0;
                    displayTab = updated.tab();
                }
            }
        } else if (!updated.tab().equals(displayTab)) {
            listPage = 0;
            displayTab = updated.tab();
        }
        clampListPage();
        syncWidgets();
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = AlchemyClientState.get().snapshot();
        }
        lastFrameNanos = System.nanoTime();
        layout = computeLayout(width, height);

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
                    HubBackButtons.create(this, backToMenuRect, "alchemy", this::notifyServerCloseOnce));
        }

        Rect t0 = layout.tabRect(0);
        Rect t1 = layout.tabRect(1);
        Rect t2 = layout.tabRect(2);
        Rect t3 = layout.tabRect(3);
        tabDexBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t0.x(),
                                t0.y(),
                                t0.width(),
                                t0.height(),
                                Component.literal("Fugu図鑑"),
                                b -> switchTab(AlchemySnapshot.TAB_DEX),
                                () -> AlchemySnapshot.TAB_DEX.equals(activeTab())));
        tabVanillaBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t1.x(),
                                t1.y(),
                                t1.width(),
                                t1.height(),
                                Component.literal("通常醸造"),
                                b -> switchTab(AlchemySnapshot.TAB_VANILLA),
                                () -> AlchemySnapshot.TAB_VANILLA.equals(activeTab())));
        tabActiveBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t2.x(),
                                t2.y(),
                                t2.width(),
                                t2.height(),
                                Component.literal("発動中"),
                                b -> switchTab(AlchemySnapshot.TAB_ACTIVE),
                                () -> AlchemySnapshot.TAB_ACTIVE.equals(activeTab())));
        tabCauldronBtn =
                addRenderableWidget(
                        new McCreativeTabButton(
                                t3.x(),
                                t3.y(),
                                t3.width(),
                                t3.height(),
                                Component.literal("錬金炉"),
                                b -> switchTab(AlchemySnapshot.TAB_CAULDRON),
                                () -> AlchemySnapshot.TAB_CAULDRON.equals(activeTab())));

        Rect cb = layout.closeBtn();
        closeBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cb.x(), cb.y(), cb.width(), cb.height(), Component.literal("×"), b -> onClose()));

        Rect mb = layout.modifierBtn();
        modifierBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                mb.x(),
                                mb.y(),
                                mb.width(),
                                mb.height(),
                                Component.literal("強化: 通常"),
                                b -> {
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.30f);
                                    AlchemyClientState.get().cycleVanillaModifier();
                                    syncWidgets();
                                }));

        Rect bb = layout.brewBtn();
        brewBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                bb.x(),
                                bb.y(),
                                bb.width(),
                                bb.height(),
                                Component.literal("手持ち素材で調合"),
                                b -> submitBrew()));

        Rect pb = layout.wellPrevBtn();
        prevPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                pb.x(),
                                pb.y(),
                                pb.width(),
                                pb.height(),
                                Component.literal("< 前"),
                                b -> stepPage(-1)));
        Rect cab = layout.activeClearAllBtn();
        clearAllBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                cab.x(),
                                cab.y(),
                                cab.width(),
                                cab.height(),
                                Component.literal("すべて解除"),
                                b -> {
                                    if (!consumeActionDebounce()) {
                                        return;
                                    }
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.15f);
                                    AlchemyNetworking.clearAll();
                                }));
        Rect nb = layout.wellNextBtn();
        nextPageBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                nb.x(),
                                nb.y(),
                                nb.width(),
                                nb.height(),
                                Component.literal("次 >"),
                                b -> stepPage(1)));

        Rect car = layout.cauldronActionRow();
        int gap = 3;
        int btnW = (car.width() - gap * 2) / 3;
        int btnWLast = car.width() - btnW * 2 - gap * 2;
        stirBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                car.x(),
                                car.y(),
                                btnW,
                                car.height(),
                                Component.literal("かき混ぜ"),
                                b -> {
                                    if (!consumeActionDebounce()) {
                                        return;
                                    }
                                    playUiSound("minecraft:ui.button.click", 0.50f, 1.25f);
                                    animator.triggerBrewPulse();
                                    AlchemyNetworking.stirNearby();
                                }));
        refundBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                car.x() + btnW + gap,
                                car.y(),
                                btnW,
                                car.height(),
                                Component.literal("素材回収"),
                                b -> {
                                    if (!consumeActionDebounce()) {
                                        return;
                                    }
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.05f);
                                    AlchemyNetworking.refundNearby();
                                }));
        minigameBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                car.x() + (btnW + gap) * 2,
                                car.y(),
                                btnWLast,
                                car.height(),
                                Component.literal("攪拌: ON"),
                                b -> {
                                    if (!consumeActionDebounce()) {
                                        return;
                                    }
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                                    AlchemyNetworking.toggleMinigame();
                                }));

        syncWidgets();
    }

    private void syncWidgets() {
        if (layout == null || snapshot == null) {
            return;
        }
        clampListPage();
        String tab = activeTab();
        boolean isVanilla = AlchemySnapshot.TAB_VANILLA.equals(tab);
        boolean isActive = AlchemySnapshot.TAB_ACTIVE.equals(tab);
        boolean isCauldron = AlchemySnapshot.TAB_CAULDRON.equals(tab);

        if (modifierBtn != null) {
            modifierBtn.visible = isVanilla;
            modifierBtn.active = isVanilla;
            String mod = AlchemyClientState.get().vanillaModifier();
            modifierBtn.setMessage(Component.literal(formatModifierButtonLabel(mod)));
        }

        boolean missingBottle = needsGlassBottle();
        if (brewBtn != null) {
            if (isVanilla) {
                VanillaEntry v = resolveSelectedVanilla();
                String mod = AlchemyClientState.get().vanillaModifier();
                boolean supported = v != null && isVanillaModifierSupported(v, mod);
                boolean hasMats = v != null && supported && hasEffectiveVanillaIngredients(v, mod);
                brewBtn.visible = true;
                brewBtn.active = isBrewButtonActive(v != null, supported, hasMats, missingBottle);
                brewBtn.setMessage(
                        Component.literal(
                                resolveBrewButtonLabel(v != null, supported, hasMats, missingBottle)));
            } else {
                FuguEntry f = resolveSelectedFugu();
                boolean hasMats = f != null && f.hasAllIngredients();
                brewBtn.visible = true;
                brewBtn.active = isBrewButtonActive(f != null, true, hasMats, missingBottle);
                brewBtn.setMessage(
                        Component.literal(
                                resolveBrewButtonLabel(f != null, true, hasMats, missingBottle)));
            }
        }

        if (clearAllBtn != null) {
            clearAllBtn.visible = isActive;
            clearAllBtn.active = isActive && !snapshot.activeEffects().isEmpty();
        }

        int totalItems = totalItemsForActiveTab();
        int perPage = perPageForActiveTab();
        int maxPage = Math.max(0, (Math.max(1, totalItems) - 1) / Math.max(1, perPage));
        boolean showPager = !isCauldron && (maxPage > 0);
        if (prevPageBtn != null) {
            prevPageBtn.visible = showPager;
            prevPageBtn.active = showPager && listPage > 0;
        }
        if (nextPageBtn != null) {
            nextPageBtn.visible = showPager;
            nextPageBtn.active = showPager && listPage < maxPage;
        }

        if (stirBtn != null) {
            stirBtn.visible = isCauldron;
            stirBtn.active =
                    isCauldron
                            && snapshot.hasNearbyCauldron()
                            && !snapshot.cauldronIngredients().isEmpty()
                            && !snapshot.cauldronStirring();
        }
        if (refundBtn != null) {
            refundBtn.visible = isCauldron;
            refundBtn.active =
                    isCauldron
                            && snapshot.hasNearbyCauldron()
                            && !snapshot.cauldronIngredients().isEmpty();
        }
        if (minigameBtn != null) {
            minigameBtn.visible = isCauldron;
            minigameBtn.active = isCauldron;
            minigameBtn.setMessage(
                    Component.literal(snapshot.minigameEnabled() ? "攪拌: ON" : "攪拌: OFF"));
        }
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            long nowNanos = System.nanoTime();
            float dt =
                    lastFrameNanos == 0L
                            ? 0.016f
                            : Math.min(0.08f, Math.max(0f, (nowNanos - lastFrameNanos) / 1_000_000_000f));
            lastFrameNanos = nowNanos;

            if (snapshot == null) {
                snapshot = AlchemyClientState.get().snapshot();
            }
            if (layout == null) {
                layout = computeLayout(width, height);
            }
            boolean reduceMotion = FovClientSettings.reduceMotion();
            int stageRgb = resolveStageLiquidRgb();
            boolean stirring = AlchemySnapshot.TAB_CAULDRON.equals(activeTab()) && snapshot.cauldronStirring();
            animator.tick(dt, stageRgb, stirring, reduceMotion);

            syncWidgets();
            clickBoxes.clear();
            hoverTips.clear();

            Rect lp = layout.leftPane();
            Rect rp = layout.rightPane();
            McGuiChrome.drawTexturedContainerPanel(g, lp.x(), lp.y(), lp.width(), lp.height());
            McGuiChrome.drawTexturedContainerPanel(g, rp.x(), rp.y(), rp.width(), rp.height());

            renderLeftDock(g, mouseX, mouseY, stageRgb, stirring, reduceMotion);
            renderRightPanel(g, mouseX, mouseY, reduceMotion);

            super.extractRenderState(g, mouseX, mouseY, partialTick);
            registerLeftDockButtonTooltips();

            for (int i = hoverTips.size() - 1; i >= 0; i--) {
                HoverTip tip = hoverTips.get(i);
                if (tip.contains(mouseX, mouseY) && tip.lines() != null && !tip.lines().isEmpty()) {
                    g.setComponentTooltipForNextFrame(font, tip.lines(), mouseX, mouseY);
                    break;
                }
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguAlchemyScreen render failed", t);
            }
        }
    }

    // ======================== Left Dock ========================

    private void renderLeftDock(
            GuiGraphicsExtractor g,
            int mouseX,
            int mouseY,
            int stageRgb,
            boolean stirring,
            boolean reduceMotion) {
        Rect lh = layout.leftHeader();
        McGuiChrome.drawWoodHeaderBar(
                g, lh.x(), lh.y(), lh.width(), lh.height(), McUiPalette.traderAccent("potion"));
        String bottleStr = "瓶×" + snapshot.bottleCount();
        int bw = font.width(bottleStr);
        int hy = lh.y() + Math.max(2, (lh.height() - 8) / 2);
        g.text(
                font,
                trim("禁断の錬金炉", Math.max(36, lh.width() - bw - 14)),
                lh.x() + 9,
                hy,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        g.text(
                font,
                bottleStr,
                lh.right() - 4 - bw,
                hy,
                snapshot.bottleCount() > 0 ? McUiPalette.DARK_GOLD : McUiPalette.DARK_CORAL_RED,
                true);

        renderCauldronStage(g, layout.cauldronStage(), stageRgb, stirring, reduceMotion);
        renderLeftRecipeCard(g);
        renderLeftRankBar(g);
    }

    private void renderCauldronStage(
            GuiGraphicsExtractor g,
            Rect st,
            int liquidRgb,
            boolean stirring,
            boolean reduceMotion) {
        McGuiChrome.drawLanternWoodStall(g, st.x(), st.y(), st.width(), st.height());

        g.enableScissor(st.x() + 1, st.y() + 1, st.right() - 1, st.bottom() - 1);
        try {
            int cx = st.x() + st.width() / 2;
            int cauldronW = Math.min(54, Math.max(36, st.width() / 3));
            int cauldronH = Math.min(24, Math.max(16, st.height() / 3));
            int bodyX = cx - cauldronW / 2;
            int bodyY = st.bottom() - Math.max(10, st.height() / 6) - cauldronH;

            int baseY = bodyY + cauldronH;
            g.fill(bodyX - 4, baseY, bodyX + cauldronW + 4, baseY + 4, 0xFF3A353B);
            g.fill(bodyX - 3, baseY, bodyX + cauldronW + 3, baseY + 1, 0xFF6E4494);
            g.outline(bodyX - 4, baseY, cauldronW + 8, 4, McUiPalette.WOOD_BORDER_DARK);

            g.fill(bodyX + 3, baseY - 3, bodyX + 7, baseY, 0xFF222227);
            g.fill(bodyX + cauldronW - 7, baseY - 3, bodyX + cauldronW - 3, baseY, 0xFF222227);

            g.fill(bodyX, bodyY, bodyX + cauldronW, bodyY + cauldronH - 2, 0xFF2C2C32);
            g.fill(bodyX + 1, bodyY + 1, bodyX + 3, bodyY + cauldronH - 3, 0xFF4C4C55);
            g.fill(bodyX + cauldronW - 3, bodyY + 1, bodyX + cauldronW - 1, bodyY + cauldronH - 3, 0xFF1D1D22);
            g.outline(bodyX, bodyY, cauldronW, cauldronH - 2, 0xFF121215);

            g.fill(bodyX - 2, bodyY - 2, bodyX + cauldronW + 2, bodyY + 2, 0xFF3E3E46);
            g.fill(bodyX - 1, bodyY - 1, bodyX + cauldronW + 1, bodyY, 0xFF62626D);
            g.outline(bodyX - 2, bodyY - 2, cauldronW + 4, 4, 0xFF121215);

            int liqLeft = bodyX + 3;
            int liqRight = bodyX + cauldronW - 3;
            int liqW = Math.max(8, liqRight - liqLeft);
            int liqBaseY = bodyY + 2;
            int liqOpaque = 0xFF000000 | (liquidRgb & 0x00FFFFFF);
            int liqCrest = 0xFF000000 | AlchemyCauldronAnimator.lightenRgb(liquidRgb, 0.35f);
            for (int col = 0; col < liqW; col += 2) {
                int cw = Math.min(2, liqW - col);
                int dy = Math.round(animator.liquidWavePx(col / 2, stirring, reduceMotion));
                int wy = liqBaseY + dy;
                g.fill(liqLeft + col, wy, liqLeft + col + cw, bodyY + 6, liqOpaque);
                g.fill(liqLeft + col, wy, liqLeft + col + cw, wy + 1, liqCrest);
            }

            int bob = Math.round(animator.bobOffsetPx(reduceMotion));
            ItemStack stageStack = createColoredPotionStack(Items.POTION, liquidRgb);
            g.item(stageStack, cx - 8, bodyY - 20 + bob);

            int areaH = Math.max(18, bodyY - (st.y() + 10));
            for (Particle p : animator.particles()) {
                int px = cx + Math.round(p.normX * (cauldronW * 0.45f));
                int py = liqBaseY - Math.round(p.normY * areaH);
                int sz = Math.max(1, Math.round(p.radiusPx));
                int alpha = Math.round(p.alpha01() * 215f);
                if (alpha <= 8) {
                    continue;
                }
                int col = ((alpha & 0xFF) << 24) | (p.colorArgb & 0x00FFFFFF);
                if (p.kind == ParticleKind.RUNE_SPARK) {
                    g.fill(px - 1, py, px + 2, py + 1, col);
                    g.fill(px, py - 1, px + 1, py + 2, col);
                } else {
                    g.fill(px, py, px + sz, py + sz, col);
                }
            }

            String badge = "濃縮率 " + snapshot.concentrateChancePct() + "%";
            int badgeW = font.width(badge) + 8;
            int bx = st.right() - badgeW - 3;
            int by = st.y() + 3;
            g.fill(bx, by, bx + badgeW, by + 12, McUiPalette.STAGE_BADGE_BG);
            g.outline(bx, by, badgeW, 12, McUiPalette.WOOD_BORDER_DARK);
            g.text(font, badge, bx + 4, by + 2, McUiPalette.DARK_GOLD, true);
        } finally {
            g.disableScissor();
        }
    }

    private void renderLeftRecipeCard(GuiGraphicsExtractor g) {
        boolean isVanilla = AlchemySnapshot.TAB_VANILLA.equals(activeTab());
        Rect card = isVanilla ? layout.infoCardVanilla() : layout.infoCardStandard();
        McGuiChrome.drawParchmentSpeechBox(g, card.x(), card.y(), card.width(), card.height(), 0, false, false);

        g.enableScissor(card.x() + 2, card.y() + 2, card.right() - 2, card.bottom() - 2);
        try {
            int px = card.x() + 5;
            int pw = Math.max(24, card.width() - 10);
            int py = card.y() + 4;

            boolean missingBottle = needsGlassBottle();
            if (isVanilla) {
                VanillaEntry v = resolveSelectedVanilla();
                if (v == null) {
                    g.text(font, trim("レシピを選択してください", pw), px, py + 4, McUiPalette.PARCHMENT_TEXT, false);
                    return;
                }
                String mod = AlchemyClientState.get().vanillaModifier();
                boolean modOk = isVanillaModifierSupported(v, mod);
                g.text(font, trim(v.nameJa(), pw), px, py, McUiPalette.PARCHMENT_TEXT, false);
                py += 11;
                String sub =
                        modOk
                                ? v.summaryJa()
                                : "この薬は " + AlchemyAction.modifierLabelJa(mod) + " 非対応";
                int subBottomReserve = 16 + 11 + 3;
                int maxSubLines = Math.max(1, Math.min(2, (card.bottom() - py - subBottomReserve) / 10));
                py = drawWrappedLines(
                        g,
                        sub,
                        px,
                        py,
                        pw,
                        maxSubLines,
                        modOk ? McUiPalette.TEXT_SECONDARY : McUiPalette.TEXT_DANGER);
                if (py + 22 <= card.bottom() - 2) {
                    String modeLine = "形態: " + AlchemyAction.modifierLabelJa(mod) + " · " + vanillaModifierEffectHintJa(mod);
                    g.text(
                            font,
                            trim(modeLine, pw),
                            px,
                            py,
                            modOk ? McUiPalette.PARCHMENT_THINKING : McUiPalette.TEXT_DANGER,
                            false);
                    py += 11;
                }
                List<String> effIngs = effectiveVanillaIngredients(v, mod);
                List<String> effNames = effectiveVanillaIngredientNamesJa(v, mod);
                boolean hasAll = modOk && hasEffectiveVanillaIngredients(v, mod);
                renderIngredientIconsRow(g, px, py, pw, card.bottom() - 3, effIngs, effNames, hasAll, missingBottle);
            } else {
                FuguEntry f = resolveSelectedFugu();
                if (f == null) {
                    g.text(font, trim("右の図鑑からポーション選択", pw), px, py + 4, McUiPalette.PARCHMENT_TEXT, false);
                    return;
                }
                String title = f.discovered() ? f.nameJa() : "未発見の霊薬 (???)";
                g.text(font, trim(title, pw), px, py, McUiPalette.PARCHMENT_TEXT, false);
                py += 11;
                String desc = f.discovered() ? f.summaryJa() : "錬金炉で素材を調合して発見しよう";
                int bottomReserve = 16 + 11 + 3;
                int maxDescLines = Math.max(1, Math.min(3, (card.bottom() - py - bottomReserve) / 10));
                py = drawWrappedLines(g, desc, px, py, pw, maxDescLines, McUiPalette.TEXT_SECONDARY);
                if (py + 22 <= card.bottom() - 2) {
                    String durText =
                            "効果 " + f.durationSec() + "秒 (濃縮" + f.concentratedSec() + "秒)";
                    g.text(font, trim(durText, pw), px, py, McUiPalette.PARCHMENT_THINKING, false);
                    py += 11;
                }
                renderIngredientIconsRow(
                        g,
                        px,
                        py,
                        pw,
                        card.bottom() - 3,
                        f.ingredients(),
                        f.ingredientNamesJa(),
                        f.hasAllIngredients(),
                        missingBottle);
            }
        } finally {
            g.disableScissor();
        }
    }

    private int drawWrappedLines(
            GuiGraphicsExtractor g,
            String text,
            int x,
            int y,
            int maxWidth,
            int maxLines,
            int color) {
        if (text == null || text.isEmpty() || maxLines <= 0) {
            return y;
        }
        List<FormattedCharSequence> lines = font.split(Component.literal(text), Math.max(16, maxWidth));
        int drawn = Math.min(maxLines, lines.size());
        for (int i = 0; i < drawn; i++) {
            g.text(font, lines.get(i), x, y, color, false);
            y += 10;
        }
        return y;
    }

    private void renderIngredientIconsRow(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int maxBottom,
            List<String> ingredients,
            List<String> namesJa,
            boolean hasAll,
            boolean missingBottle) {
        if (y + 12 > maxBottom) {
            return;
        }
        if (ingredients.isEmpty()) {
            g.text(font, trim("素材不要 / 闇鍋調合", w), x, y + 2, McUiPalette.TEXT_SECONDARY, false);
            return;
        }
        String mark = !hasAll ? "×不足" : (missingBottle ? "×瓶不足" : "✓揃");
        boolean ready = hasAll && !missingBottle;
        int mw = font.width(mark);
        int iconRightLimit = x + w - mw - 4;
        int cursorX = x;
        int maxShow = Math.min(4, ingredients.size());
        for (int i = 0; i < maxShow; i++) {
            if (cursorX + 16 > iconRightLimit) {
                break;
            }
            ItemStack ingStack = resolveItemStack(ingredients.get(i), 1);
            g.item(ingStack, cursorX, y - 1);
            if (ingredients.size() == 1 && i < namesJa.size()) {
                int labelX = cursorX + 18;
                int avail = iconRightLimit - labelX;
                if (avail >= 14) {
                    g.text(font, trim(namesJa.get(i), avail), labelX, y + 3, McUiPalette.PARCHMENT_TEXT, false);
                }
            }
            cursorX += 17;
        }
        g.text(
                font,
                mark,
                x + w - mw,
                y + 3,
                ready ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER,
                false);

        List<Component> ingTip = new ArrayList<>();
        ingTip.add(Component.literal("必要素材").withStyle(ChatFormatting.GOLD));
        for (int i = 0; i < ingredients.size(); i++) {
            String label = i < namesJa.size() ? namesJa.get(i) : ingredients.get(i);
            ingTip.add(Component.literal("· " + label).withStyle(ChatFormatting.WHITE));
        }
        if (missingBottle) {
            ingTip.add(Component.literal("· ガラス瓶 ×1（サバイバル調合に必要）").withStyle(ChatFormatting.RED));
        }
        ingTip.add(
                Component.literal(
                                !hasAll
                                        ? "× 手持ちの素材が不足しています"
                                        : (missingBottle
                                                ? "× ガラス瓶×1 が必要です"
                                                : "✓ 手持ちに必要素材が揃っています"))
                        .withStyle(ready ? ChatFormatting.GREEN : ChatFormatting.RED));
        hoverTips.add(new HoverTip(new Rect(x, y - 1, w, 16), ingTip));
    }

    private void registerLeftDockButtonTooltips() {
        if (modifierBtn != null && modifierBtn.visible) {
            String mod = AlchemyClientState.get().vanillaModifier();
            hoverTips.add(
                    new HoverTip(
                            new Rect(modifierBtn.getX(), modifierBtn.getY(), modifierBtn.getWidth(), modifierBtn.getHeight()),
                            List.of(
                                    Component.literal("強化形態の切替: " + formatModifierButtonLabel(mod))
                                            .withStyle(ChatFormatting.GOLD),
                                    Component.literal("1:通常 / 2:延長 / 3:強化II / 4:投擲 / 5:残留")
                                            .withStyle(ChatFormatting.AQUA),
                                    Component.literal("クリックで次の形態へ循環切替").withStyle(ChatFormatting.GRAY))));
        }
        if (brewBtn != null && brewBtn.visible && !brewBtn.active && needsGlassBottle()) {
            hoverTips.add(
                    new HoverTip(
                            new Rect(brewBtn.getX(), brewBtn.getY(), brewBtn.getWidth(), brewBtn.getHeight()),
                            List.of(
                                    Component.literal("ガラス瓶×1 が必要").withStyle(ChatFormatting.RED),
                                    Component.literal("サバイバルでは空のガラス瓶を1本消費します")
                                            .withStyle(ChatFormatting.GRAY))));
        }
    }

    private void renderLeftRankBar(GuiGraphicsExtractor g) {
        Rect rl = layout.rankLabelRow();
        Rect rb = layout.rankBar();
        String leftTxt = "Lv." + snapshot.rankLevel() + " " + snapshot.rankTitleJa();
        String rightTxt = snapshot.xp() + "/" + snapshot.nextRankXp();
        int rw = font.width(rightTxt);
        g.text(
                font,
                trim(leftTxt, Math.max(24, rl.width() - rw - 4)),
                rl.x(),
                rl.y(),
                McUiPalette.TEXT_PRIMARY,
                false);
        g.text(font, rightTxt, rl.right() - rw, rl.y(), McUiPalette.TEXT_SECONDARY, false);

        McGuiChrome.drawVillagerMoodBar(
                g, rb.x(), rb.y(), rb.width(), rb.height(), snapshot.rankProgressRatio(), 80);

        hoverTips.add(
                new HoverTip(
                        new Rect(rl.x(), rl.y(), rl.width(), rb.bottom() - rl.y()),
                        List.of(
                                Component.literal("錬金術師ランク Lv." + snapshot.rankLevel() + " (" + snapshot.rankTitleJa() + ")")
                                        .withStyle(ChatFormatting.GOLD),
                                Component.literal("経験値: " + snapshot.xp() + " / " + snapshot.nextRankXp())
                                        .withStyle(ChatFormatting.YELLOW),
                                Component.literal("濃縮ボーナス確率: " + snapshot.concentrateChancePct() + "%")
                                        .withStyle(ChatFormatting.GREEN),
                                Component.literal(
                                                "図鑑発見: " + snapshot.discoveredCount() + " / " + snapshot.totalFuguCount()
                                                        + (snapshot.masterTitleUnlocked() ? " ★称号解放" : ""))
                                        .withStyle(ChatFormatting.AQUA))));
    }

    // ======================== Right Container ========================

    private void renderRightPanel(GuiGraphicsExtractor g, int mouseX, int mouseY, boolean reduceMotion) {
        Rect rh = layout.rightHeader();
        String tab = activeTab();
        McGuiChrome.drawWoodHeaderBar(
                g, rh.x(), rh.y(), rh.width(), rh.height(), McUiPalette.CREATIVE_TAB_GOLD);

        int totalItems = totalItemsForActiveTab();
        int perPage = Math.max(1, perPageForActiveTab());
        int maxPage = Math.max(0, (Math.max(1, totalItems) - 1) / perPage);
        String pageSuffix = maxPage > 0 ? " " + (listPage + 1) + "/" + (maxPage + 1) : "";

        String headerTitle =
                switch (tab) {
                    case AlchemySnapshot.TAB_VANILLA ->
                            "通常醸造 (" + snapshot.vanillaEntries().size() + "種" + pageSuffix + ")";
                    case AlchemySnapshot.TAB_ACTIVE ->
                            "発動中の霊薬 (" + snapshot.activeEffects().size() + "件" + pageSuffix + ")";
                    case AlchemySnapshot.TAB_CAULDRON -> "禁断の錬金炉モニター";
                    default ->
                            "Fugu図鑑 (" + snapshot.discoveredCount() + "/" + snapshot.totalFuguCount() + pageSuffix + ")";
                };
        Rect f9 = layout.f9Badge();
        int hy = rh.y() + Math.max(2, (rh.height() - 8) / 2);
        g.text(
                font,
                trim(headerTitle, Math.max(36, f9.x() - (rh.x() + 9) - 4)),
                rh.x() + 9,
                hy,
                McUiPalette.WOOD_HEADER_TEXT,
                true);

        boolean f9Hover = f9.contains(mouseX, mouseY);
        McGuiChrome.drawDarkCounter(g, f9.x(), f9.y(), f9.width(), f9.height());
        if (f9Hover || reduceMotion) {
            g.outline(
                    f9.x(),
                    f9.y(),
                    f9.width(),
                    f9.height(),
                    reduceMotion ? McUiPalette.DARK_AQUA : McUiPalette.CREATIVE_TAB_GOLD);
        }
        String f9Lbl = reduceMotion ? "F9:軽減" : "F9:通常";
        int f9W = font.width(f9Lbl);
        g.text(
                font,
                f9Lbl,
                f9.x() + Math.max(2, (f9.width() - f9W) / 2),
                f9.y() + Math.max(1, (f9.height() - 8) / 2),
                reduceMotion ? McUiPalette.DARK_AQUA : McUiPalette.DARK_TEXT_MUTED,
                true);
        clickBoxes.add(
                new ClickBox(
                        f9,
                        () -> {
                            FovClientSettings.toggleReduceMotion();
                            playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                        }));
        hoverTips.add(
                new HoverTip(
                        f9,
                        List.of(
                                Component.literal(
                                                "動き軽減 (F9): " + (reduceMotion ? "ON（簡易表示）" : "OFF（沸騰アニメ）"))
                                        .withStyle(reduceMotion ? ChatFormatting.AQUA : ChatFormatting.GOLD),
                                Component.literal("クリックまたは F9 キーで切替").withStyle(ChatFormatting.GRAY))));

        Rect well = layout.rightWell();
        McGuiChrome.drawInsetWell(g, well.x(), well.y(), well.width(), well.height(), McUiPalette.WELL_BG);

        g.enableScissor(well.x() + 1, well.y() + 1, well.right() - 1, well.bottom() - 1);
        try {
            switch (tab) {
                case AlchemySnapshot.TAB_VANILLA -> renderVanillaGrid(g, well, mouseX, mouseY);
                case AlchemySnapshot.TAB_ACTIVE -> renderActiveList(g, well, mouseX, mouseY);
                case AlchemySnapshot.TAB_CAULDRON -> renderCauldronTab(g, well);
                default -> renderFuguDexGrid(g, well, mouseX, mouseY);
            }
        } finally {
            g.disableScissor();
        }

        renderNoticeStrip(g);
    }

    private void renderFuguDexGrid(GuiGraphicsExtractor g, Rect well, int mouseX, int mouseY) {
        List<FuguEntry> entries = snapshot.fuguEntries();
        GridSpec spec = computeGridSpec(well, entries.size());
        listPage = clampPage(listPage, entries.size(), spec.cellsPerPage());

        FuguEntry selectedFugu = resolveSelectedFugu();
        String selId = selectedFugu == null ? "" : selectedFugu.id();
        int startIdx = listPage * spec.cellsPerPage();
        int count = Math.min(spec.cellsPerPage(), Math.max(0, entries.size() - startIdx));

        for (int i = 0; i < spec.cellsPerPage(); i++) {
            Rect cell = spec.cellRect(i);
            int tx = cell.x();
            int ty = cell.y();
            int tileW = cell.width();
            int tileH = cell.height();
            int sx = tx + (tileW - 18) / 2;
            int sy = ty + (tileH >= 36 ? 3 : 2);

            if (i < count) {
                FuguEntry e = entries.get(startIdx + i);
                boolean selected = e.id().equalsIgnoreCase(selId);
                boolean hovered = cell.contains(mouseX, mouseY);
                boolean locked = !e.discovered();

                McGuiChrome.drawDenseSlotTile(g, tx, ty, tileW, tileH, hovered || selected, locked);
                if (selected) {
                    g.outline(tx, ty, tileW, tileH, McUiPalette.CREATIVE_TAB_GOLD);
                    g.fill(tx + 1, ty + 1, tx + tileW - 1, ty + 2, McUiPalette.TAB_ACTIVE_LIGHT);
                }

                McGuiChrome.drawVanillaItemSlot(g, sx, sy, hovered && !locked, locked);
                ItemStack icon =
                        locked
                                ? new ItemStack(Items.GLASS_BOTTLE)
                                : createColoredPotionStack(Items.POTION, e.liquidRgb());
                if (!locked && e.isNew()) {
                    icon.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
                }
                g.item(icon, sx + 1, sy + 1);
                McGuiChrome.drawVanillaItemSlotOverlay(g, sx, sy, hovered && !locked);

                if (sx >= tx + 10) {
                    if (e.isNew() && !locked) {
                        g.fill(tx + 2, ty + 2, tx + 9, ty + 9, McUiPalette.MICRO_TAG_BG);
                        g.text(font, "★", tx + 2, ty + 2, McUiPalette.DARK_GOLD, true);
                    } else if (e.hasAllIngredients() && !locked) {
                        g.fill(tx + tileW - 9, ty + 2, tx + tileW - 2, ty + 9, McUiPalette.MICRO_TAG_BG);
                        g.text(font, "✓", tx + tileW - 8, ty + 2, McUiPalette.DARK_GREEN, true);
                    }
                }

                int tagY = sy + 19;
                int tagH = Math.min(11, Math.max(9, ty + tileH - tagY - 2));
                String tag = locked ? "???" : AlchemySnapshot.formatDuration(e.durationSec());
                int tagCol =
                        locked
                                ? McUiPalette.DARK_TEXT_MUTED
                                : (e.hasAllIngredients() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_GOLD);
                McGuiChrome.drawMicroPriceTag(g, font, tx + 2, tagY, tileW - 4, tagH, tag, tagCol);

                final String targetId = e.id();
                clickBoxes.add(
                        new ClickBox(
                                cell,
                                () -> {
                                    playUiSound("minecraft:ui.button.click", 0.40f, 1.30f);
                                    AlchemyClientState.get().setLocalSelectedFuguId(targetId);
                                    AlchemyNetworking.select(targetId);
                                }));
                hoverTips.add(new HoverTip(cell, buildFuguTooltip(e)));
            } else {
                McGuiChrome.drawInsetWell(g, tx, ty, tileW, tileH, 0xFF7B7B7B);
                McGuiChrome.drawVanillaItemSlot(g, sx, sy + (tileH >= 36 ? 3 : 2), false, true);
            }
        }
    }

    private void renderVanillaGrid(GuiGraphicsExtractor g, Rect well, int mouseX, int mouseY) {
        List<VanillaEntry> entries = snapshot.vanillaEntries();
        GridSpec spec = computeGridSpec(well, entries.size());
        listPage = clampPage(listPage, entries.size(), spec.cellsPerPage());

        VanillaEntry selectedVanilla = resolveSelectedVanilla();
        String selId = selectedVanilla == null ? "" : selectedVanilla.id();
        String mod = AlchemyClientState.get().vanillaModifier();
        Item bottleItem =
                switch (mod) {
                    case AlchemyAction.MOD_SPLASH -> Items.SPLASH_POTION;
                    case AlchemyAction.MOD_LINGERING -> Items.LINGERING_POTION;
                    default -> Items.POTION;
                };

        int startIdx = listPage * spec.cellsPerPage();
        int count = Math.min(spec.cellsPerPage(), Math.max(0, entries.size() - startIdx));

        for (int i = 0; i < spec.cellsPerPage(); i++) {
            Rect cell = spec.cellRect(i);
            int tx = cell.x();
            int ty = cell.y();
            int tileW = cell.width();
            int tileH = cell.height();
            int sx = tx + (tileW - 18) / 2;
            int sy = ty + (tileH >= 36 ? 3 : 2);

            if (i < count) {
                VanillaEntry v = entries.get(startIdx + i);
                boolean selected = v.id().equalsIgnoreCase(selId);
                boolean hovered = cell.contains(mouseX, mouseY);
                boolean modOk = isVanillaModifierSupported(v, mod);
                boolean hasAll = modOk && hasEffectiveVanillaIngredients(v, mod);

                McGuiChrome.drawDenseSlotTile(g, tx, ty, tileW, tileH, hovered || selected, !modOk);
                if (selected) {
                    g.outline(tx, ty, tileW, tileH, McUiPalette.CREATIVE_TAB_GOLD);
                    g.fill(tx + 1, ty + 1, tx + tileW - 1, ty + 2, McUiPalette.TAB_ACTIVE_LIGHT);
                }

                McGuiChrome.drawVanillaItemSlot(g, sx, sy, hovered, !modOk);
                ItemStack icon = createColoredPotionStack(bottleItem, v.liquidRgb());
                g.item(icon, sx + 1, sy + 1);
                McGuiChrome.drawVanillaItemSlotOverlay(g, sx, sy, hovered);

                if (sx >= tx + 10 && hasAll) {
                    g.fill(tx + tileW - 9, ty + 2, tx + tileW - 2, ty + 9, McUiPalette.MICRO_TAG_BG);
                    g.text(font, "✓", tx + tileW - 8, ty + 2, McUiPalette.DARK_GREEN, true);
                }

                int tagY = sy + 19;
                int tagH = Math.min(11, Math.max(9, ty + tileH - tagY - 2));
                boolean compactTag = tileW < 42;
                String shortTag = vanillaShortLabel(v.id(), v.nameJa(), compactTag);
                int tagCol =
                        !modOk
                                ? McUiPalette.DARK_CORAL_RED
                                : (hasAll ? McUiPalette.DARK_GREEN : McUiPalette.DARK_TEXT_PRIMARY);
                McGuiChrome.drawMicroPriceTag(g, font, tx + 2, tagY, tileW - 4, tagH, shortTag, tagCol);

                final String targetId = v.id();
                clickBoxes.add(
                        new ClickBox(
                                cell,
                                () -> {
                                    playUiSound("minecraft:ui.button.click", 0.40f, 1.30f);
                                    AlchemyClientState.get().setLocalSelectedVanillaId(targetId);
                                    AlchemyNetworking.select(targetId);
                                }));
                hoverTips.add(new HoverTip(cell, buildVanillaTooltip(v, mod, modOk, hasAll)));
            } else {
                McGuiChrome.drawInsetWell(g, tx, ty, tileW, tileH, 0xFF7B7B7B);
                McGuiChrome.drawVanillaItemSlot(g, sx, sy + (tileH >= 36 ? 3 : 2), false, true);
            }
        }
    }

    private void renderActiveList(GuiGraphicsExtractor g, Rect well, int mouseX, int mouseY) {
        List<ActiveEffect> effects = snapshot.activeEffects();
        ActiveListSpec spec = computeActiveSpec(well, layout.activeClearAllBtn());
        listPage = clampPage(listPage, effects.size(), spec.cardsPerPage());

        if (effects.isEmpty()) {
            int listBottom = layout.activeClearAllBtn().y() - 4;
            int boxH = Math.min(72, Math.max(40, listBottom - well.y() - 12));
            int boxY = well.y() + Math.max(4, (listBottom - well.y() - boxH) / 2);
            McGuiChrome.drawParchmentSpeechBox(
                    g, well.x() + 10, boxY, well.width() - 20, boxH, 0, false, false);
            String l1 = trim("現在発動中の Fugu ポーションはありません", well.width() - 30);
            String l2 = trim("Fugu図鑑や錬金炉から調合して飲もう", well.width() - 30);
            int w1 = font.width(l1);
            int w2 = font.width(l2);
            g.text(font, l1, well.x() + (well.width() - w1) / 2, boxY + 12, McUiPalette.PARCHMENT_TEXT, false);
            g.text(font, l2, well.x() + (well.width() - w2) / 2, boxY + 27, McUiPalette.TEXT_SECONDARY, false);
            return;
        }

        int startIdx = listPage * spec.cardsPerPage();
        int count = Math.min(spec.cardsPerPage(), Math.max(0, effects.size() - startIdx));

        for (int i = 0; i < count; i++) {
            ActiveEffect eff = effects.get(startIdx + i);
            Rect card = spec.cardRect(well, i);
            int rx = card.x();
            int y = card.y();
            int rw = card.width();
            int rowH = card.height();
            McGuiChrome.drawStoneCard(
                    g, rx, y, rw, rowH, false, false, muteRibbonArgb(eff.liquidRgb()));

            ItemStack icon = createColoredPotionStack(Items.POTION, eff.liquidRgb());
            g.item(icon, rx + 7, y + Math.max(2, (rowH - 16) / 2));

            int clearW = 34;
            int clearH = 14;
            int clearX = rx + rw - clearW - 5;
            int clearY = y + Math.max(2, (rowH - clearH) / 2);
            Rect clearRect = new Rect(clearX, clearY, clearW, clearH);
            boolean clearHover = clearRect.contains(mouseX, mouseY);
            drawMiniDarkStoneButton(g, clearX, clearY, clearW, clearH, clearHover, "解除");

            final String effectId = eff.id();
            clickBoxes.add(
                    new ClickBox(
                            clearRect,
                            () -> {
                                if (!consumeActionDebounce()) {
                                    return;
                                }
                                playUiSound("minecraft:ui.button.click", 0.45f, 1.15f);
                                AlchemyNetworking.clearEffect(effectId);
                            }));

            int tx = rx + 26;
            int tw = Math.max(36, clearX - tx - 6);
            String secStr = eff.remainingSec() + "s / " + eff.totalSec() + "s";
            int sw = font.width(secStr);
            g.text(font, trim(eff.nameJa(), Math.max(20, tw - sw - 4)), tx, y + 4, McUiPalette.TEXT_PRIMARY, false);
            if (tw > sw + 16) {
                g.text(font, secStr, clearX - 6 - sw, y + 4, McUiPalette.TEXT_PRICE_GOLD, false);
            }

            int barY = y + rowH - 9;
            int barCol =
                    eff.remainingRatio() > 0.45f
                            ? McUiPalette.BAR_GOOD
                            : (eff.remainingRatio() > 0.2f ? McUiPalette.BAR_MID : McUiPalette.BAR_LOW);
            McGuiChrome.drawProgressBar(g, tx, barY, tw, 5, eff.remainingRatio(), barCol);
        }
    }

    private void renderCauldronTab(GuiGraphicsExtractor g, Rect well) {
        Rect statusRect = layout.cauldronStatusRect();
        int x = statusRect.x();
        int y = statusRect.y();
        int w = statusRect.width();
        int statusH = statusRect.height();
        boolean compactStatus = statusH < 58;

        McGuiChrome.drawStoneCard(
                g,
                x,
                y,
                w,
                statusH,
                false,
                false,
                snapshot.hasNearbyCauldron() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_MUTED);
        List<String> ings = snapshot.cauldronIngredients();
        String statusTitle =
                snapshot.hasNearbyCauldron()
                        ? "近くの禁断の錬金炉を接続中 (7m内・" + ings.size() + "/6)"
                        : "7m以内に禁断の錬金炉がありません (" + ings.size() + "/6)";
        g.text(
                font,
                trim(statusTitle, w - 12),
                x + 7,
                y + 4,
                snapshot.hasNearbyCauldron() ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_DANGER,
                false);
        if (!compactStatus) {
            String summary = formatCauldronSummaryLine(snapshot.cauldronSummary(), snapshot.cauldronPreviewName());
            g.text(font, trim(summary, w - 12), x + 7, y + 17, McUiPalette.TEXT_PRIMARY, false);
        }

        int slotY = y + (compactStatus ? 19 : 33);
        int previewSlotX = x + w - 25;
        int lastSlotRight = x + 7;
        for (int i = 0; i < 6; i++) {
            int sx = x + 7 + i * 20;
            if (sx + 18 > previewSlotX - 18) {
                break;
            }
            McGuiChrome.drawVanillaItemSlot(g, sx, slotY, false, i >= ings.size());
            if (i < ings.size()) {
                g.item(resolveItemStack(ings.get(i), 1), sx + 1, slotY + 1);
            }
            lastSlotRight = sx + 18;
        }
        if (previewSlotX - lastSlotRight >= 12) {
            String arrow = "→";
            int aw = font.width(arrow);
            int arrowX = lastSlotRight + (previewSlotX - lastSlotRight - aw) / 2;
            g.text(font, arrow, arrowX, slotY + 5, McUiPalette.TEXT_TITLE, false);
        }
        boolean hasPreview = !snapshot.cauldronPreviewName().isEmpty();
        McGuiChrome.drawVanillaItemSlot(g, previewSlotX, slotY, false, !hasPreview);
        if (hasPreview) {
            g.item(createColoredPotionStack(Items.POTION, snapshot.cauldronPreviewRgb()), previewSlotX + 1, slotY + 1);
            hoverTips.add(
                    new HoverTip(
                            new Rect(previewSlotX, slotY, 18, 18),
                            List.of(
                                    Component.literal("完成予定: " + snapshot.cauldronPreviewName())
                                            .withStyle(ChatFormatting.GOLD))));
        }

        Rect guideRect = layout.cauldronGuideRect();
        McGuiChrome.drawParchmentSpeechBox(
                g, guideRect.x(), guideRect.y(), guideRect.width(), guideRect.height(), 0, false, false);
        int gx = guideRect.x() + 6;
        int gw = guideRect.width() - 12;
        int gy = guideRect.y() + 4;
        int guideBottom = guideRect.bottom() - 3;
        gy = drawGuideParagraph(
                g, "【設置方法（焚き火の料理鍋とは別系統）】", gx, gy, gw, guideBottom, McUiPalette.PARCHMENT_THINKING);
        gy += 1;
        gy = drawGuideParagraph(
                g,
                "1. 2×2専用「禁断の錬金炉」をクラフトまたは薬屋リラ(5,000C)で入手",
                gx,
                gy,
                gw,
                guideBottom,
                McUiPalette.PARCHMENT_TEXT);
        gy += 1;
        gy = drawGuideParagraph(
                g,
                "2. 地面へ右クリック設置(1人8基まで) ・ Shift+左で回収/撤去",
                gx,
                gy,
                gw,
                guideBottom,
                McUiPalette.PARCHMENT_TEXT);
        gy += 1;
        drawGuideParagraph(
                g,
                "【調合】Q投げ込み/右クリック投入 -> 棒で攪拌(最大3本)",
                gx,
                gy,
                gw,
                guideBottom,
                McUiPalette.TEXT_SELL_GREEN);
    }

    private int drawGuideParagraph(
            GuiGraphicsExtractor g, String text, int x, int y, int maxWidth, int guideBottom, int color) {
        int availLines = (guideBottom - y + 1) / 10;
        if (availLines <= 0) {
            return y;
        }
        return drawWrappedLines(g, text, x, y, maxWidth, availLines, color);
    }

    private void renderNoticeStrip(GuiGraphicsExtractor g) {
        Rect ns = layout.noticeStrip();
        McGuiChrome.drawDarkCounter(g, ns.x(), ns.y(), ns.width(), ns.height());
        String msg;
        int col;
        if (!snapshot.notice().isEmpty()) {
            msg = snapshot.notice();
            col = McUiPalette.DARK_YELLOW;
        } else {
            msg =
                    "図鑑 " + snapshot.discoveredCount() + "/" + snapshot.totalFuguCount()
                            + " · 濃縮率 " + snapshot.concentrateChancePct() + "% · [1-4]タブ [F9]動き軽減";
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

    // ======================== Tooltips & Interaction ========================

    private List<Component> buildFuguTooltip(FuguEntry e) {
        List<Component> tip = new ArrayList<>();
        if (!e.discovered()) {
            tip.add(Component.literal("未発見の Fugu ポーション").withStyle(ChatFormatting.GRAY, ChatFormatting.BOLD));
            tip.add(Component.literal("錬金炉または素材調合で発見できます").withStyle(ChatFormatting.YELLOW));
            if (!e.ingredientNamesJa().isEmpty()) {
                tip.add(Component.literal("ヒント: " + String.join(" + ", e.ingredientNamesJa())).withStyle(ChatFormatting.AQUA));
            }
            return tip;
        }
        tip.add(Component.literal(e.nameJa()).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        tip.add(Component.literal(e.summaryJa()).withStyle(ChatFormatting.WHITE));
        if (!e.detailJa().isEmpty()) {
            tip.add(Component.literal(e.detailJa()).withStyle(ChatFormatting.GRAY));
        }
        tip.add(
                Component.literal(
                                "効果時間: " + e.durationSec() + "秒 (濃縮: " + e.concentratedSec() + "秒)")
                        .withStyle(ChatFormatting.AQUA));
        if (!e.ingredientNamesJa().isEmpty()) {
            tip.add(
                    Component.literal("素材: " + String.join(" + ", e.ingredientNamesJa()))
                            .withStyle(e.hasAllIngredients() ? ChatFormatting.GREEN : ChatFormatting.RED));
        }
        tip.add(
                Component.literal("調合回数: " + e.brewCount() + "回 / 店売目安: " + e.shopPrice() + "C")
                        .withStyle(ChatFormatting.DARK_GRAY));
        return tip;
    }

    private List<Component> buildVanillaTooltip(VanillaEntry v, String mod, boolean modOk, boolean hasAll) {
        List<Component> tip = new ArrayList<>();
        tip.add(Component.literal(v.nameJa()).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        tip.add(Component.literal(v.summaryJa()).withStyle(ChatFormatting.WHITE));
        List<String> names = effectiveVanillaIngredientNamesJa(v, mod);
        if (!names.isEmpty()) {
            tip.add(
                    Component.literal("必要素材: " + String.join(" + ", names))
                            .withStyle(hasAll ? ChatFormatting.GREEN : ChatFormatting.RED));
        }
        if (!v.modifiersJa().isEmpty()) {
            tip.add(Component.literal(v.modifiersJa()).withStyle(ChatFormatting.GRAY));
        }
        tip.add(
                Component.literal(
                                "現在の追加強化: " + AlchemyAction.modifierLabelJa(mod)
                                        + (modOk ? "" : " (非対応)"))
                        .withStyle(modOk ? ChatFormatting.GOLD : ChatFormatting.RED));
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
        for (int i = clickBoxes.size() - 1; i >= 0; i--) {
            ClickBox box = clickBoxes.get(i);
            if (box.contains(mx, my)) {
                box.action().run();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (layout != null && layout.rightWell().contains(mouseX, mouseY)) {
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
        if (key == GLFW.GLFW_KEY_F9) {
            FovClientSettings.toggleReduceMotion();
            playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
            return true;
        }
        switch (key) {
            case GLFW.GLFW_KEY_1 -> {
                switchTab(AlchemySnapshot.TAB_DEX);
                return true;
            }
            case GLFW.GLFW_KEY_2 -> {
                switchTab(AlchemySnapshot.TAB_VANILLA);
                return true;
            }
            case GLFW.GLFW_KEY_3 -> {
                switchTab(AlchemySnapshot.TAB_ACTIVE);
                return true;
            }
            case GLFW.GLFW_KEY_4 -> {
                switchTab(AlchemySnapshot.TAB_CAULDRON);
                return true;
            }
            default -> {}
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

    // ======================== Actions & Test Hooks ========================

    private void switchTab(String tab) {
        listPage = 0;
        String normalized = AlchemySnapshot.normalizeTab(tab);
        displayTab = normalized;
        pendingTabAfterSeq = snapshot == null ? 0L : snapshot.seq();
        pendingTabUntilNanos = System.nanoTime() + PENDING_TAB_TIMEOUT_NANOS;
        playUiSound("minecraft:ui.button.click", 0.40f, 1.25f);
        AlchemyNetworking.switchTab(normalized);
        syncWidgets();
    }

    private void stepPage(int delta) {
        int total = totalItemsForActiveTab();
        int perPage = Math.max(1, perPageForActiveTab());
        int maxPage = Math.max(0, (Math.max(1, total) - 1) / perPage);
        int next = Math.max(0, Math.min(maxPage, listPage + delta));
        if (next != listPage) {
            listPage = next;
            playUiSound("minecraft:ui.button.click", 0.35f, 1.25f);
            syncWidgets();
        }
    }

    private void submitBrew() {
        if (!consumeActionDebounce() || needsGlassBottle()) {
            return;
        }
        if (AlchemySnapshot.TAB_VANILLA.equals(activeTab())) {
            VanillaEntry v = resolveSelectedVanilla();
            String mod = AlchemyClientState.get().vanillaModifier();
            if (v != null && isVanillaModifierSupported(v, mod) && hasEffectiveVanillaIngredients(v, mod)) {
                playUiSound("minecraft:ui.button.click", 0.45f, 1.25f);
                animator.triggerBrewPulse();
                AlchemyNetworking.brewVanilla(v.id(), mod);
            }
        } else {
            FuguEntry f = resolveSelectedFugu();
            if (f != null && f.hasAllIngredients()) {
                playUiSound("minecraft:ui.button.click", 0.45f, 1.25f);
                animator.triggerBrewPulse();
                AlchemyNetworking.brewFugu(f.id());
            }
        }
    }

    private boolean consumeActionDebounce() {
        long now = System.nanoTime();
        if (lastActionNanos != 0L && now - lastActionNanos < ACTION_DEBOUNCE_NANOS) {
            return false;
        }
        lastActionNanos = now;
        return true;
    }

    public void selectTabForTest(String tab) {
        switchTab(tab);
    }

    /** B-268 verification hook: jump to a valid page of the active tab (clamped). */
    public void selectPageForTest(int page) {
        int total = totalItemsForActiveTab();
        int perPage = Math.max(1, perPageForActiveTab());
        int maxPage = Math.max(0, (Math.max(1, total) - 1) / perPage);
        listPage = Math.max(0, Math.min(maxPage, page));
    }

    private void notifyServerCloseOnce() {
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            AlchemyClientState.get().markLocalClose(System.nanoTime());
            AlchemyNetworking.close();
        }
    }

    private String activeTab() {
        return displayTab == null ? AlchemySnapshot.TAB_DEX : displayTab;
    }

    private FuguEntry resolveSelectedFugu() {
        if (snapshot == null || snapshot.fuguEntries().isEmpty()) {
            return null;
        }
        String selId = AlchemyClientState.get().effectiveSelectedFuguId(snapshot.fuguEntries());
        FuguEntry byId = snapshot.findFugu(selId);
        return byId != null ? byId : snapshot.fuguEntries().get(0);
    }

    private VanillaEntry resolveSelectedVanilla() {
        if (snapshot == null || snapshot.vanillaEntries().isEmpty()) {
            return null;
        }
        String selId = AlchemyClientState.get().effectiveSelectedVanillaId(snapshot.vanillaEntries());
        VanillaEntry byId = snapshot.findVanilla(selId);
        return byId != null ? byId : snapshot.vanillaEntries().get(0);
    }

    private int resolveStageLiquidRgb() {
        String tab = activeTab();
        if (AlchemySnapshot.TAB_CAULDRON.equals(tab) && snapshot != null && snapshot.hasNearbyCauldron()) {
            return snapshot.cauldronPreviewRgb();
        }
        if (AlchemySnapshot.TAB_VANILLA.equals(tab)) {
            VanillaEntry v = resolveSelectedVanilla();
            if (v != null) {
                return v.liquidRgb();
            }
        }
        FuguEntry f = resolveSelectedFugu();
        if (f != null) {
            return f.liquidRgb();
        }
        return AlchemySnapshot.DEFAULT_LIQUID_RGB;
    }

    private void clampListPage() {
        listPage = clampPage(listPage, totalItemsForActiveTab(), perPageForActiveTab());
    }

    public static int clampPage(int page, int totalItems, int perPage) {
        int safePerPage = Math.max(1, perPage);
        int maxPage = Math.max(0, (Math.max(1, totalItems) - 1) / safePerPage);
        return Math.max(0, Math.min(maxPage, page));
    }

    private int totalItemsForActiveTab() {
        if (snapshot == null) {
            return 0;
        }
        return switch (activeTab()) {
            case AlchemySnapshot.TAB_VANILLA -> snapshot.vanillaEntries().size();
            case AlchemySnapshot.TAB_ACTIVE -> snapshot.activeEffects().size();
            case AlchemySnapshot.TAB_DEX -> snapshot.fuguEntries().size();
            default -> 0;
        };
    }

    private int perPageForActiveTab() {
        if (layout == null) {
            return AlchemySnapshot.TAB_ACTIVE.equals(activeTab())
                    ? ACTIVE_CARDS_PER_PAGE
                    : GRID_CELLS_PER_PAGE;
        }
        return switch (activeTab()) {
            case AlchemySnapshot.TAB_ACTIVE ->
                    computeActiveSpec(layout.rightWell(), layout.activeClearAllBtn()).cardsPerPage();
            case AlchemySnapshot.TAB_VANILLA ->
                    computeGridSpec(layout.rightWell(), snapshot == null ? 0 : snapshot.vanillaEntries().size())
                            .cellsPerPage();
            case AlchemySnapshot.TAB_DEX ->
                    computeGridSpec(layout.rightWell(), snapshot == null ? 0 : snapshot.fuguEntries().size())
                            .cellsPerPage();
            default -> GRID_CELLS_PER_PAGE;
        };
    }

    // ======================== Pure Layout & Helpers ========================

    public static GridSpec computeGridSpec(Rect well, int totalItems) {
        int pad = 3;
        int gap = 2;
        int fullInnerH = Math.max(36, well.height() - pad * 2);
        int minTileH = 32;
        int fullRows = GRID_ROWS;
        while (fullRows > 1 && (fullInnerH - gap * (fullRows - 1)) / fullRows < minTileH) {
            fullRows--;
        }
        boolean needsCompactPager = totalItems > fullRows * GRID_COLS;
        int reservedBottom = needsCompactPager ? 19 : 0;
        int innerW = Math.max(40, well.width() - pad * 2);
        int innerH = Math.max(32, well.height() - pad * 2 - reservedBottom);
        int rows = GRID_ROWS;
        while (rows > 1 && (innerH - gap * (rows - 1)) / rows < minTileH) {
            rows--;
        }
        int tileW = Math.max(24, (innerW - gap * (GRID_COLS - 1)) / GRID_COLS);
        int tileH = Math.max(24, Math.min(44, (innerH - gap * (rows - 1)) / rows));
        int totalW = tileW * GRID_COLS + gap * (GRID_COLS - 1);
        int startX = well.x() + (well.width() - totalW) / 2;
        int startY = well.y() + pad;
        return new GridSpec(GRID_COLS, rows, pad, gap, tileW, tileH, startX, startY, GRID_COLS * rows, needsCompactPager);
    }

    public static ActiveListSpec computeActiveSpec(Rect well, Rect clearAllBtn) {
        int pad = 4;
        int gap = 3;
        int listBottom = clearAllBtn.y() - 3;
        int availH = Math.max(22, listBottom - well.y() - pad);
        int minCardH = 26;
        int cards = ACTIVE_CARDS_PER_PAGE;
        while (cards > 1 && (availH - gap * (cards - 1)) / cards < minCardH) {
            cards--;
        }
        int rowH = Math.min(36, Math.max(22, (availH - gap * (cards - 1)) / cards));
        return new ActiveListSpec(cards, pad, gap, rowH, well.y() + pad);
    }

    public static Layout computeLayout(int screenW, int screenH) {
        int sw = Math.max(300, screenW);
        int sh = Math.max(200, screenH);
        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? 18 : 15;

        int panelW = Math.min(MAX_PANEL_W, Math.max(288, sw - outerPadX * 2));
        int availPanelH = Math.max(172, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_H, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        int leftW = panelW >= MAX_PANEL_W ? 154 : clamp(panelW * 35 / 100, 112, 154);
        int rightW = Math.max(150, panelW - leftW - PANEL_GAP);
        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar =
                new Rect(
                        rightPane.x() + 4,
                        rightPane.y() - tabH,
                        Math.max(120, rightPane.width() - 8),
                        tabH);

        boolean compact = panelH < 236;
        // Left internal stack
        int lx = leftPane.x() + INNER_PAD;
        int lw = Math.max(60, leftPane.width() - INNER_PAD * 2);
        int ly = leftPane.y() + INNER_PAD;
        int headerH = compact ? 15 : 16;
        Rect leftHeader = new Rect(lx, ly, lw, headerH);

        int rankBarH = 5;
        int rankBarY = leftPane.bottom() - INNER_PAD - rankBarH;
        Rect rankBar = new Rect(lx, rankBarY, lw, rankBarH);
        Rect rankLabelRow = new Rect(lx, rankBarY - 11, lw, 10);

        int brewH = compact ? 15 : 18;
        int brewY = rankLabelRow.y() - 3 - brewH;
        Rect brewBtn = new Rect(lx, brewY, lw, brewH);

        int modH = compact ? 14 : 15;
        int modY = brewY - 2 - modH;
        Rect modifierBtn = new Rect(lx, modY, lw, modH);

        int stageTop = leftHeader.bottom() + 3;
        int availLeftBody = Math.max(68, brewY - 3 - stageTop);
        int stageH = Math.min(compact ? 60 : 76, Math.max(38, availLeftBody * 46 / 100));
        Rect cauldronStage = new Rect(lx, stageTop, lw, stageH);

        int cardTop = cauldronStage.bottom() + 3;
        Rect infoCardStandard = new Rect(lx, cardTop, lw, Math.max(24, brewY - 3 - cardTop));
        Rect infoCardVanilla = new Rect(lx, cardTop, lw, Math.max(20, modY - 2 - cardTop));

        // Right internal stack
        int rx = rightPane.x() + INNER_PAD;
        int rw = Math.max(100, rightPane.width() - INNER_PAD * 2);
        int ry = rightPane.y() + INNER_PAD;
        Rect rightHeader = new Rect(rx, ry, rw, headerH);
        int ctrlH = headerH - 2;
        int closeW = 14;
        Rect closeBtn = new Rect(rightHeader.right() - closeW - 1, ry + 1, closeW, ctrlH);
        int f9W = 42;
        Rect f9Badge = new Rect(closeBtn.x() - f9W - 2, ry + 1, f9W, ctrlH);

        int noticeH = 15;
        int noticeY = rightPane.bottom() - INNER_PAD - noticeH;
        Rect noticeStrip = new Rect(rx, noticeY, rw, noticeH);

        int wellY = rightHeader.bottom() + 3;
        int wellH = Math.max(76, noticeY - 3 - wellY);
        Rect rightWell = new Rect(rx, wellY, rw, wellH);

        int btnRowH = 15;
        int btnRowY = rightWell.bottom() - btnRowH - 3;
        int clearW = clamp(rw * 36 / 100, 68, 92);
        int clearX = rightWell.x() + (rightWell.width() - clearW) / 2;
        Rect activeClearAllBtn = new Rect(clearX, btnRowY, clearW, btnRowH);
        int navW = Math.min(34, Math.max(26, (clearX - rightWell.x() - 8)));
        Rect wellPrevBtn = new Rect(clearX - 4 - navW, btnRowY, navW, btnRowH);
        Rect wellNextBtn = new Rect(clearX + clearW + 4, btnRowY, navW, btnRowH);

        int cauldronPad = 4;
        int cauldronStatusH = clamp(rightWell.height() * 34 / 100, 44, 68);
        Rect cauldronStatusRect =
                new Rect(
                        rightWell.x() + cauldronPad,
                        rightWell.y() + cauldronPad,
                        Math.max(60, rightWell.width() - cauldronPad * 2),
                        cauldronStatusH);
        int cauldronActH = rightWell.height() < 150 ? 15 : 18;
        Rect cauldronActionRow =
                new Rect(
                        rightWell.x() + cauldronPad,
                        cauldronStatusRect.bottom() + 3,
                        Math.max(60, rightWell.width() - cauldronPad * 2),
                        cauldronActH);
        int guideY = cauldronActionRow.bottom() + 3;
        Rect cauldronGuideRect =
                new Rect(
                        rightWell.x() + cauldronPad,
                        guideY,
                        Math.max(60, rightWell.width() - cauldronPad * 2),
                        Math.max(20, rightWell.bottom() - cauldronPad - guideY));

        return new Layout(
                leftPane,
                rightPane,
                tabBar,
                leftHeader,
                cauldronStage,
                infoCardStandard,
                infoCardVanilla,
                modifierBtn,
                brewBtn,
                rankLabelRow,
                rankBar,
                rightHeader,
                f9Badge,
                closeBtn,
                rightWell,
                wellPrevBtn,
                activeClearAllBtn,
                wellNextBtn,
                cauldronStatusRect,
                cauldronActionRow,
                cauldronGuideRect,
                noticeStrip);
    }

    private boolean needsGlassBottle() {
        if (snapshot == null || snapshot.bottleCount() > 0) {
            return false;
        }
        return minecraft == null || minecraft.player == null || !minecraft.player.isCreative();
    }

    public static String resolveBrewButtonLabel(
            boolean recipeSelected, boolean modSupported, boolean hasMats, boolean missingBottle) {
        if (!recipeSelected) {
            return "レシピを選択";
        }
        if (!modSupported) {
            return "強化非対応";
        }
        if (!hasMats) {
            return "素材不足";
        }
        if (missingBottle) {
            return "瓶不足";
        }
        return "手持ち素材で調合";
    }

    public static boolean isBrewButtonActive(
            boolean recipeSelected, boolean modSupported, boolean hasMats, boolean missingBottle) {
        return recipeSelected && modSupported && hasMats && !missingBottle;
    }

    public static String formatModifierButtonLabel(String mod) {
        int idx = switch (mod == null ? AlchemyAction.MOD_NONE : mod) {
            case AlchemyAction.MOD_EXTENDED -> 2;
            case AlchemyAction.MOD_UPGRADED -> 3;
            case AlchemyAction.MOD_SPLASH -> 4;
            case AlchemyAction.MOD_LINGERING -> 5;
            default -> 1;
        };
        return "強化: " + AlchemyAction.modifierLabelJa(mod) + " (" + idx + "/5)";
    }

    public static String vanillaModifierEffectHintJa(String mod) {
        return switch (mod == null ? AlchemyAction.MOD_NONE : mod) {
            case AlchemyAction.MOD_EXTENDED -> "時間延長";
            case AlchemyAction.MOD_UPGRADED -> "効果Lv強化";
            case AlchemyAction.MOD_SPLASH -> "投擲範囲化";
            case AlchemyAction.MOD_LINGERING -> "残留クラウド";
            default -> "標準効果";
        };
    }

    public static String formatCauldronSummaryLine(String rawSummary, String previewName) {
        if (previewName != null && !previewName.isEmpty()) {
            return "完成予定: " + previewName;
        }
        if (rawSummary == null || rawSummary.isEmpty()) {
            return "素材をQキーまたは右クリックで投入してください";
        }
        return rawSummary.replaceFirst("^素材\\s*\\d+/\\d+[・\\s]*", "").trim();
    }

    public static int muteRibbonArgb(int rgb) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;
        int nr = Math.round(r * 0.50f + 0x52 * 0.50f);
        int ng = Math.round(g * 0.50f + 0x50 * 0.50f);
        int nb = Math.round(b * 0.50f + 0x54 * 0.50f);
        return 0xFF000000 | (nr << 16) | (ng << 8) | nb;
    }

    private void drawMiniDarkStoneButton(
            GuiGraphicsExtractor g, int x, int y, int w, int h, boolean hovered, String label) {
        int fill = hovered ? 0xFF6E6E74 : 0xFF5A5A60;
        int light = hovered ? 0xFF909098 : 0xFF7B7B82;
        int dark = 0xFF343438;
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        g.fill(x + 1, y + 1, x + w - 2, y + 2, light);
        g.fill(x + 1, y + 2, x + 2, y + h - 2, light);
        g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, dark);
        g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, dark);
        g.outline(x, y, w, h, hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.PANEL_OUTLINE);
        int lw = font.width(label);
        g.text(
                font,
                label,
                x + Math.max(2, (w - lw) / 2),
                y + Math.max(1, (h - 8) / 2),
                McUiPalette.DARK_TEXT_PRIMARY,
                true);
    }

    public static boolean isVanillaModifierSupported(VanillaEntry v, String mod) {
        if (v == null) {
            return false;
        }
        if (mod == null || mod.isEmpty() || AlchemyAction.MOD_NONE.equals(mod)) {
            return true;
        }
        return switch (mod) {
            case AlchemyAction.MOD_EXTENDED -> v.modifiersJa().contains("延長");
            case AlchemyAction.MOD_UPGRADED -> v.modifiersJa().contains("II");
            case AlchemyAction.MOD_SPLASH, AlchemyAction.MOD_LINGERING -> true;
            default -> false;
        };
    }

    public static List<String> effectiveVanillaIngredients(VanillaEntry v, String mod) {
        if (v == null) {
            return List.of();
        }
        ArrayList<String> out = new ArrayList<>(v.ingredients());
        if (mod == null) {
            return List.copyOf(out);
        }
        switch (mod) {
            case AlchemyAction.MOD_EXTENDED -> out.add("redstone");
            case AlchemyAction.MOD_UPGRADED -> out.add("glowstone_dust");
            case AlchemyAction.MOD_SPLASH -> out.add("gunpowder");
            case AlchemyAction.MOD_LINGERING -> {
                out.add("gunpowder");
                out.add("dragon_breath");
            }
            default -> {}
        }
        return List.copyOf(out);
    }

    public static List<String> effectiveVanillaIngredientNamesJa(VanillaEntry v, String mod) {
        if (v == null) {
            return List.of();
        }
        ArrayList<String> out = new ArrayList<>(v.ingredientNamesJa());
        if (mod == null) {
            return List.copyOf(out);
        }
        switch (mod) {
            case AlchemyAction.MOD_EXTENDED -> out.add("レッドストーン");
            case AlchemyAction.MOD_UPGRADED -> out.add("グロウストーンダスト");
            case AlchemyAction.MOD_SPLASH -> out.add("火薬");
            case AlchemyAction.MOD_LINGERING -> {
                out.add("火薬");
                out.add("ドラゴンブレス");
            }
            default -> {}
        }
        return List.copyOf(out);
    }

    private boolean hasEffectiveVanillaIngredients(VanillaEntry v, String mod) {
        if (v == null || !v.hasAllIngredients()) {
            return false;
        }
        if (mod == null || mod.isEmpty() || AlchemyAction.MOD_NONE.equals(mod)) {
            return true;
        }
        if (minecraft == null || minecraft.player == null) {
            return true;
        }
        Inventory inv = minecraft.player.getInventory();
        Map<String, Integer> required = new LinkedHashMap<>();
        for (String mat : effectiveVanillaIngredients(v, mod)) {
            String key = mat.trim().toLowerCase(Locale.ROOT);
            required.merge(key, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : required.entrySet()) {
            Item item = resolveItemOrNull(entry.getKey());
            if (item == null) {
                return false;
            }
            int held = 0;
            for (int i = 0; i < 36; i++) {
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty() && st.is(item)) {
                    held += st.getCount();
                }
            }
            if (held < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    public static String vanillaShortLabel(String id, String nameJa, boolean compact) {
        String key = id == null ? "" : id.trim().toLowerCase(Locale.ROOT);
        Map<String, String> table = compact ? VANILLA_SHORT_LABELS_COMPACT : VANILLA_SHORT_LABELS_FULL;
        String mapped = table.get(key);
        if (mapped != null) {
            return mapped;
        }
        if (nameJa != null && !nameJa.isEmpty()) {
            String clean = nameJa.replace("のポーション", "").replace("ポーション", "").trim();
            int maxChars = compact ? 2 : 4;
            return clean.length() <= maxChars ? clean : clean.substring(0, maxChars);
        }
        if (key.isEmpty()) {
            return "薬";
        }
        return key.length() <= 3 ? key : key.substring(0, 3);
    }

    private static ItemStack createColoredPotionStack(Item bottleItem, int rgb) {
        ItemStack stack = new ItemStack(bottleItem);
        stack.set(
                DataComponents.POTION_CONTENTS,
                new PotionContents(
                        Optional.empty(),
                        Optional.of(0xFF000000 | (rgb & 0x00FFFFFF)),
                        List.of(),
                        Optional.empty()));
        return stack;
    }

    private static Item resolveItemOrNull(String material) {
        if (material == null || material.isBlank()) {
            return null;
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        if (norm.startsWith("refined:")) {
            // B-268: boss-refined residue pseudo keys use the same base material icon as
            // the raw residue item (text labels still come from the server's namesJa list).
            Item refinedIcon = refinedResidueIcon(norm.substring("refined:".length()));
            if (refinedIcon != null) {
                return refinedIcon;
            }
        }
        Identifier id =
                norm.contains(":")
                        ? Identifier.tryParse(norm)
                        : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.AIR);
        return item == Items.AIR ? null : item;
    }

    private static Item refinedResidueIcon(String refinedId) {
        return switch (refinedId) {
            case "nikillum_refined" -> Items.IRON_INGOT;
            case "chogath_refined" -> Items.AMETHYST_SHARD;
            case "ignis_rex_refined" -> Items.BLAZE_POWDER;
            case "glacies_mech_refined" -> Items.BLUE_ICE;
            case "ashvald_refined" -> Items.NETHERITE_SCRAP;
            case "iron_warden_refined" -> Items.NETHERITE_INGOT;
            case "arch_lich_refined" -> Items.BONE;
            case "forge_titan_refined" -> Items.MAGMA_CREAM;
            case "void_sovereign_refined" -> Items.ENDER_EYE;
            default -> null;
        };
    }

    private static ItemStack resolveItemStack(String material, int amount) {
        int count = Math.max(1, Math.min(99, amount));
        Item item = resolveItemOrNull(material);
        return new ItemStack(item == null ? Items.GLASS_BOTTLE : item, count);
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

    private void playUiSound(String idStr, float volume, float pitch) {
        if (minecraft == null) {
            return;
        }
        Identifier id = Identifier.tryParse(idStr);
        if (id == null) {
            return;
        }
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(id), pitch, volume));
    }

    private static int clamp(int val, int min, int max) {
        return max < min ? min : Math.max(min, Math.min(max, val));
    }
}

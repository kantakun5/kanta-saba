package dev.fugu.companion.fabric.client.gacha;

import dev.fugu.companion.client.gacha.GachaClientState;
import dev.fugu.companion.client.gacha.GachaJuiceEngine;
import dev.fugu.companion.client.gacha.GachaLayoutMath;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Layout;
import dev.fugu.companion.client.gacha.GachaLayoutMath.Rect;
import dev.fugu.companion.client.gacha.GachaJuiceEngine.Particle;
import dev.fugu.companion.client.gacha.GachaJuiceEngine.ParticleKind;
import dev.fugu.companion.client.gacha.GachaJuiceEngine.Phase;
import dev.fugu.companion.client.gacha.GachaSnapshot;
import dev.fugu.companion.client.gacha.GachaSnapshot.PullOutcome;
import dev.fugu.companion.client.gacha.GachaSnapshot.TicketStock;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gilded Minecraft Gacha Shrine ({@code B-177} / B-5b) implementing the Plan C {@code /menu}-faithful
 * two-container stone &amp; spruce-wood design system ({@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md}).
 * Zero cyberpunk neon, crisp tactile Minecraft luxury, 11-rarity ticket shelf + pity dock + recessed
 * animated showcase stage + 5x2 multi-pull gallery + full {@code F9} {@code reduceMotion} compliance.
 */
public final class FuguGachaScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    private static final int PANEL_GAP = 4;
    private static final int GILDED_TRIM = 0x90E0A838;
    private static final int GILDED_GOLD = 0xFFFFD54F;
    private static final int SELECTED_PILL_BG = 0xFFF2EBD9;
    private static final int PITY_GLOW_GOLD = 0xFFFFB830;

    private record ClickBox(int x, int y, int w, int h, Runnable action) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private record HoverTip(int x, int y, int w, int h, List<Component> lines) {
        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final Screen parent;
    private final GachaJuiceEngine juice = new GachaJuiceEngine();
    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<HoverTip> hoverTips = new ArrayList<>();

    private GachaSnapshot snapshot;
    private long lastFrameNanos;
    private float idlePulseSec;
    private boolean serverClosed;
    private String demoNoticeOverride = "";
    private boolean closeNotified;
    private boolean renderWarned;

    // Widgets — Left utility dock (2x2)
    private Button buy1Btn;
    private Button buy5Btn;
    private Button claimBtn;
    private Button resumeBtn;

    // Widgets — Right header
    private Button skipBtn;
    private Button closeBtn;

    // Widgets — Right tab row (B-248, only when the server presents drop pities)
    private Button gachaTabBtn;
    private Button dropPityTabBtn;
    private boolean dropPityTabSelected;
    private boolean screenOpenBootstrapDone;

    // Widgets — Right action deck & conditional reroll row
    private Button coinPullBtn;
    private Button ticketPullBtn;
    private Button multiPullBtn;
    private Button confirmSessionBtn;
    private Button rerollItemBtn;
    private Button rerollEnchantBtn;
    private Button rerollLevelBtn;
    private Button rerollFullBtn;

    // Computed responsive geometry
    private int leftX;
    private int rightX;
    private int panelY;
    private int leftW;
    private int rightW;
    private int panelH;
    private int stageX;
    private int stageY;
    private int stageW;
    private int stageH;
    private int f9BadgeX;
    private int f9BadgeY;
    private int f9BadgeW;
    private int f9BadgeH;
    private Layout layout;

    public FuguGachaScreen(Screen parent) {
        super(Component.literal("ふぐガチャ神殿"));
        this.parent = parent;
        this.snapshot = GachaClientState.get().snapshot();
        if (this.snapshot != null) {
            if (this.snapshot.eventId() > 0L && !this.snapshot.outcomes().isEmpty()
                    && ("REVEAL".equalsIgnoreCase(this.snapshot.animPhase())
                            || "MULTI_REVEAL".equalsIgnoreCase(this.snapshot.animPhase()))) {
                juice.triggerEvent(this.snapshot, FovClientSettings.reduceMotion());
            } else {
                juice.primeEventId(this.snapshot.eventId());
            }
        }
    }

    public void markServerClosed() {
        this.serverClosed = true;
        this.closeNotified = true;
    }

    public void onSnapshotUpdated(GachaSnapshot updated) {
        if (updated == null) {
            return;
        }
        // Tab-row presence, the 3-vs-4 reroll split, and the confirm-vs-pulls primary mode are
        // structural: rebuild widgets when the freshly accepted snapshot flips any of them (e.g.
        // first new-server snapshot after EMPTY, or a Companion session appearing/clearing). The
        // primary row is instantiated in exactly one mode at a time (see init()), so flipping the
        // mode must rebuild rather than merely toggling visibility of overlapping widgets.
        boolean prevTabPresent = layout != null && layout.tabPresent();
        boolean prevFourReroll = layout != null && rerollFourButtonsShown();
        boolean prevConfirmMode = hasActiveCompanionSession(this.snapshot);
        this.snapshot = updated;
        if (!updated.dropPitiesPresent()) {
            dropPityTabSelected = false;
        }
        this.demoNoticeOverride = "";
        boolean triggered = juice.triggerEvent(updated, FovClientSettings.reduceMotion());
        if (triggered) {
            playUiSound("minecraft:ui.button.click", 0.55f, 1.30f);
        }
        if (layout != null
                && (updated.dropPitiesPresent() != prevTabPresent
                        || rerollFourButtonsShown() != prevFourReroll
                        || hasActiveCompanionSession(updated) != prevConfirmMode)) {
            rebuildWidgets();
            return;
        }
        syncWidgets();
    }

    private boolean rerollFourButtonsShown() {
        return snapshot != null && snapshot.rerollFullCostMinor() >= 0L;
    }

    private boolean hasActiveCompanionSession(GachaSnapshot snap) {
        return snap != null && snap.hasActiveSession();
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = GachaClientState.get().snapshot();
        }
        lastFrameNanos = System.nanoTime();
        computeLayout();
        if (!screenOpenBootstrapDone) {
            // First init of this screen instance only (resize rebuilds must not re-adopt gens):
            // ESTABLISHED -> reopen with a fresh pending gen, ESTABLISHING -> ensure OPEN sent,
            // LEGACY_SERVER -> plain gen-0 OPEN. See GachaNetworking.onScreenOpened().
            screenOpenBootstrapDone = true;
            GachaNetworking.onScreenOpened();
        }

        // Left dock 2x2 utility buttons
        int lx = leftX + 6;
        int lw = leftW - 12;
        boolean compact = panelH < 244;
        int utilBtnH = compact ? 15 : 18;
        int utilGap = 3;
        int utilRow2Y = panelY + panelH - 6 - (compact ? 11 : 12) - utilBtnH;
        int utilRow1Y = utilRow2Y - utilGap - utilBtnH;
        int halfW = (lw - utilGap) / 2;
        int halfWRight = lw - halfW - utilGap;

        buy1Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx,
                                utilRow1Y,
                                halfW,
                                utilBtnH,
                                Component.literal("購入×1"),
                                b -> {
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.25f);
                                    GachaNetworking.buyTicket(1);
                                }));
        buy5Btn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx + halfW + utilGap,
                                utilRow1Y,
                                halfWRight,
                                utilBtnH,
                                Component.literal("購入×5"),
                                b -> {
                                    int batch = buy5BatchCount(snapshot);
                                    if (batch <= 0) {
                                        return;
                                    }
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                                    GachaNetworking.buyTicket(batch);
                                }));
        claimBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx,
                                utilRow2Y,
                                halfW,
                                utilBtnH,
                                Component.literal("未受取"),
                                b -> {
                                    playUiSound("minecraft:entity.experience_orb.pickup", 0.55f, 1.30f);
                                    GachaNetworking.claim();
                                }));
        resumeBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                lx + halfW + utilGap,
                                utilRow2Y,
                                halfWRight,
                                utilBtnH,
                                Component.literal("再開"),
                                b -> {
                                    playUiSound("minecraft:ui.button.click", 0.50f, 1.15f);
                                    GachaNetworking.resume();
                                }));

        // Right wood header controls (スキップ + F9 badge + × close)
        int rx = rightX + 6;
        int rw = rightW - 12;
        int headerY = panelY + 6;
        int headerH = compact ? 15 : 16;
        int ctrlH = headerH - 2;
        int ctrlY = headerY + 1;
        int closeW = 14;
        int closeX = rx + rw - closeW - 1;
        f9BadgeW = 42;
        f9BadgeH = ctrlH;
        f9BadgeX = closeX - f9BadgeW - 2;
        f9BadgeY = ctrlY;
        int skipW = 42;
        int skipX = f9BadgeX - skipW - 2;

        skipBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                skipX,
                                ctrlY,
                                skipW,
                                ctrlH,
                                Component.literal("スキップ"),
                                b -> {
                                    if (juice.isAnimating()) {
                                        juice.skipAnimation();
                                        playUiSound("minecraft:ui.button.click", 0.50f, 1.40f);
                                    }
                                }));
        closeBtn =
                addRenderableWidget(
                        Button.builder(Component.literal("×"), b -> onClose())
                                .bounds(closeX, ctrlY, closeW, ctrlH)
                                .build());

        // B-248 tab row (only for new servers presenting drop pities)
        gachaTabBtn = null;
        dropPityTabBtn = null;
        if (layout != null && layout.tabPresent()) {
            Rect gachaTab = layout.gachaTabRect();
            Rect dropTab = layout.dropPityTabRect();
            gachaTabBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    gachaTab.x(),
                                    gachaTab.y(),
                                    gachaTab.w(),
                                    gachaTab.h(),
                                    Component.literal("ガチャ"),
                                    b -> {
                                        dropPityTabSelected = false;
                                        playUiSound("minecraft:ui.button.click", 0.45f, 1.30f);
                                        syncWidgets();
                                    }));
            dropPityTabBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    dropTab.x(),
                                    dropTab.y(),
                                    dropTab.w(),
                                    dropTab.h(),
                                    Component.literal("入手天井"),
                                    b -> {
                                        dropPityTabSelected = true;
                                        demoNoticeOverride = "";
                                        juice.clearToIdle();
                                        playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                                        syncWidgets();
                                    }));
        }

        // Right action deck & conditional reroll row — rects come from the B-248 catalog in
        // GachaLayoutMath so widget geometry and assertions share one formula source.
        //
        // Primary row exclusivity (P2): the confirm button and the three pull buttons occupy the
        // same primary rect band (confirm spans the full row), so they must never be instantiated
        // together. Instantiate exactly one mode per snapshot — confirm-only while a Companion
        // session is unconfirmed, the three pulls otherwise — via the shared catalog
        // primaryRects(confirmMode). onSnapshotUpdated rebuilds widgets when the mode flips;
        // syncWidgets only toggles active state on whichever group exists.
        Layout lay = layout;
        boolean confirmMode = hasActiveCompanionSession(snapshot);
        List<Rect> primaryRects = lay.primaryRects(confirmMode);
        List<Rect> rerollRects = lay.rerollRects(rerollFourButtonsShown());

        if (confirmMode) {
            coinPullBtn = null;
            ticketPullBtn = null;
            multiPullBtn = null;
            Rect confirmRect = primaryRects.get(0);
            confirmSessionBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    confirmRect.x(),
                                    confirmRect.y(),
                                    confirmRect.w(),
                                    confirmRect.h(),
                                    Component.literal("この結果で確定"),
                                    b -> {
                                        playUiSound("minecraft:ui.button.click", 0.55f, 1.20f);
                                        GachaNetworking.confirmSession();
                                    }));
        } else {
            confirmSessionBtn = null;
            coinPullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    primaryRects.get(0).x(),
                                    primaryRects.get(0).y(),
                                    primaryRects.get(0).w(),
                                    primaryRects.get(0).h(),
                                    Component.literal("コイン1回"),
                                    b -> {
                                        playUiSound("minecraft:ui.button.click", 0.55f, 1.15f);
                                        GachaNetworking.pullCoin();
                                    }));
            ticketPullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    primaryRects.get(1).x(),
                                    primaryRects.get(1).y(),
                                    primaryRects.get(1).w(),
                                    primaryRects.get(1).h(),
                                    Component.literal("チケ1回"),
                                    b -> {
                                        playUiSound("minecraft:ui.button.click", 0.55f, 1.25f);
                                        GachaNetworking.openTicket(activeSelectedRarity());
                                    }));
            multiPullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    primaryRects.get(2).x(),
                                    primaryRects.get(2).y(),
                                    primaryRects.get(2).w(),
                                    primaryRects.get(2).h(),
                                    Component.literal("まとめて10連"),
                                    b -> {
                                        playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.35f);
                                        int count = Math.min(GachaSnapshot.MAX_BATCH_COUNT, Math.max(1, snapshot.selectedTicketCount()));
                                        GachaNetworking.openMulti(activeSelectedRarity(), count);
                                    }));
        }

        rerollItemBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rerollRects.get(0).x(),
                                rerollRects.get(0).y(),
                                rerollRects.get(0).w(),
                                rerollRects.get(0).h(),
                                Component.literal("品目再抽選"),
                                b -> {
                                    playUiSound("minecraft:ui.button.click", 0.50f, 1.20f);
                                    GachaNetworking.reroll("ITEM");
                                }));
        rerollEnchantBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rerollRects.get(1).x(),
                                rerollRects.get(1).y(),
                                rerollRects.get(1).w(),
                                rerollRects.get(1).h(),
                                Component.literal("エンチャ"),
                                b -> {
                                    playUiSound("minecraft:ui.button.click", 0.50f, 1.25f);
                                    GachaNetworking.reroll("ENCHANT");
                                }));
        rerollLevelBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                rerollRects.get(2).x(),
                                rerollRects.get(2).y(),
                                rerollRects.get(2).w(),
                                rerollRects.get(2).h(),
                                Component.literal("Lv再抽選"),
                                b -> {
                                    playUiSound("minecraft:ui.button.click", 0.50f, 1.30f);
                                    GachaNetworking.reroll("LEVEL");
                                }));
        if (rerollRects.size() > 3) {
            Rect fullRect = rerollRects.get(3);
            rerollFullBtn =
                    addRenderableWidget(
                            new McLightDisabledButton(
                                    fullRect.x(),
                                    fullRect.y(),
                                    fullRect.w(),
                                    fullRect.h(),
                                    Component.literal("全部再抽選"),
                                    b -> {
                                        playUiSound("minecraft:ui.button.click", 0.50f, 1.35f);
                                        GachaNetworking.reroll("FULL");
                                    }));
        } else {
            rerollFullBtn = null;
        }

        syncWidgets();
    }

    private void computeLayout() {
        boolean tabPresent = snapshot != null && snapshot.dropPitiesPresent();
        layout = GachaLayoutMath.compute(width, height, tabPresent);
        leftX = layout.leftX();
        panelY = layout.panelY();
        leftW = layout.leftW();
        rightX = layout.rightX();
        rightW = layout.rightW();
        panelH = layout.panelH();
        stageX = layout.stageX();
        stageY = layout.stageY();
        stageW = layout.stageW();
        stageH = layout.stageH();
    }

    private void syncWidgets() {
        GachaSnapshot snap = snapshot == null ? GachaSnapshot.EMPTY : snapshot;
        GachaClientState clientState = GachaClientState.get();
        // No elapsed-time in-flight release here (contract 4.4): the lock clears only on a
        // matching lastAck, screen (re)open, or disconnect — see GachaClientState.
        if (clientState.phase() == GachaClientState.BootstrapPhase.ESTABLISHING) {
            // Retry the bootstrap OPEN until it has gone out once for the pending generation.
            GachaNetworking.sendOpenPending(clientState.pendingScreenGen());
        }
        boolean localBusy = clientState.hasInFlightRequest();
        boolean busy = snap.inFlight() || localBusy;
        boolean actionable = clientState.isActionable();
        String selRarity = activeSelectedRarity();
        int held = snap.selectedTicketCount();
        boolean isGokujo = "GOKUJO".equalsIgnoreCase(selRarity);
        boolean dailyFull = snap.dailyCap() > 0 && snap.dailyBought() >= snap.dailyCap();

        if (gachaTabBtn != null) {
            gachaTabBtn.setMessage(
                    Component.literal(dropPityTabSelected ? "ガチャ" : "▶ガチャ"));
            gachaTabBtn.active = true;
        }
        if (dropPityTabBtn != null) {
            dropPityTabBtn.setMessage(
                    Component.literal(dropPityTabSelected ? "▶入手天井" : "入手天井"));
            dropPityTabBtn.active = true;
        }
        if (buy1Btn != null) {
            buy1Btn.active = actionable && !busy && !dailyFull;
        }
        if (buy5Btn != null) {
            int batch = buy5BatchCount(snap);
            buy5Btn.active = actionable && !busy && batch > 0;
            buy5Btn.setMessage(Component.literal(batch > 0 ? "購入×" + batch : "上限到達"));
        }
        if (claimBtn != null) {
            claimBtn.active = actionable && !busy && snap.pendingCount() > 0;
            claimBtn.setMessage(
                    Component.literal(
                            snap.pendingCount() > 0 ? "未受取(" + snap.pendingCount() + ")" : "未受取"));
        }
        if (resumeBtn != null) {
            resumeBtn.active = actionable && !busy && snap.hasResumeSession();
        }
        if (skipBtn != null) {
            skipBtn.active = juice.isAnimating();
        }

        boolean hasActiveSession = hasActiveCompanionSession(snap);
        boolean showPrimary = !hasActiveSession;
        if (coinPullBtn != null) {
            coinPullBtn.visible = showPrimary;
            coinPullBtn.active = showPrimary && actionable && !busy;
            String cost = GachaSnapshot.formatYen(snap.pullCostMinor(), snap.scale());
            // Compact (360x226, 68px button): "コイン1回 ¥100" overflows and clips at the left edge.
            boolean compactLayout = layout != null && layout.compact();
            coinPullBtn.setMessage(
                    Component.literal((compactLayout ? "コイン " : "コイン1回 ") + cost));
        }
        if (ticketPullBtn != null) {
            ticketPullBtn.visible = showPrimary;
            ticketPullBtn.active = showPrimary && actionable && !busy && held > 0;
            ticketPullBtn.setMessage(Component.literal(held > 0 ? "チケ1回" : "チケなし"));
        }
        if (multiPullBtn != null) {
            multiPullBtn.visible = showPrimary;
            multiPullBtn.active = showPrimary && actionable && !busy && !isGokujo && held >= 2;
            String multiLabel =
                    isGokujo
                            ? "10連不可"
                            : (held >= 2 && held < GachaSnapshot.MAX_BATCH_COUNT
                                    ? "まとめて" + held + "連"
                                    : "まとめて10連");
            multiPullBtn.setMessage(Component.literal(multiLabel));
        }
        if (confirmSessionBtn != null) {
            // Only for unconfirmed Companion sessions on new servers; never on legacy/classic.
            confirmSessionBtn.visible = hasActiveSession;
            confirmSessionBtn.active = hasActiveSession && actionable && !busy;
        }

        // Per-button reroll presentation: -1L hides that button, 0L shows explicit 無料,
        // >0L shows the price. canReroll=false (classic/legacy origins) hides the whole row.
        syncRerollButton(rerollItemBtn, snap.canReroll(), snap.rerollItemCostMinor(), "品目", snap);
        syncRerollButton(rerollEnchantBtn, snap.canReroll(), snap.rerollEnchantCostMinor(), "エンチャ", snap);
        syncRerollButton(rerollLevelBtn, snap.canReroll(), snap.rerollLevelCostMinor(), "Lv", snap);
        syncRerollButton(rerollFullBtn, snap.canReroll(), snap.rerollFullCostMinor(), "全部", snap);
    }

    private void syncRerollButton(
            Button btn, boolean canReroll, long costMinor, String shortLabel, GachaSnapshot snap) {
        if (btn == null) {
            return;
        }
        boolean actionable = GachaClientState.get().isActionable();
        boolean busy = snap.inFlight() || GachaClientState.get().hasInFlightRequest();
        boolean visible = canReroll && costMinor >= 0L;
        btn.visible = visible;
        btn.active = visible && actionable && !busy;
        if (visible) {
            String suffix =
                    costMinor == 0L
                            ? "無料"
                            : GachaSnapshot.formatYen(costMinor, snap.scale());
            btn.setMessage(Component.literal(shortLabel + " " + suffix));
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
            boolean reduceMotion = FovClientSettings.reduceMotion();
            if (!reduceMotion) {
                idlePulseSec += dt;
            }
            juice.tick(dt, reduceMotion);
            dispatchJuiceAudio();

            if (snapshot == null) {
                snapshot = GachaClientState.get().snapshot();
            }
            syncWidgets();
            clickBoxes.clear();
            hoverTips.clear();

            // Two independent textured Minecraft stone containers (4px gap)
            McGuiChrome.drawTexturedContainerPanel(g, leftX, panelY, leftW, panelH);
            McGuiChrome.drawTexturedContainerPanel(g, rightX, panelY, rightW, panelH);

            // Left container: Ticket Shelf & Pity Dock
            renderLeftDock(g, mouseX, mouseY);

            // Right container: Gilded Showcase Stage & Action Deck
            renderRightPanel(g, mouseX, mouseY, reduceMotion);

            // Render Mojang widgets cleanly over stone panels
            super.extractRenderState(g, mouseX, mouseY, partialTick);

            // Highlight gold border on Unclaimed button when pending rewards exist
            if (claimBtn != null && snapshot.pendingCount() > 0) {
                g.outline(
                        claimBtn.getX() - 1,
                        claimBtn.getY() - 1,
                        claimBtn.getWidth() + 2,
                        claimBtn.getHeight() + 2,
                        McUiPalette.CREATIVE_TAB_GOLD);
            }

            // Register hover tooltips for widgets (including disabled buttons!)
            registerButtonHoverTips();

            // Show top-most native Mojang purple hover tooltip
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
                LOG.warn("FuguGachaScreen render failed", t);
            }
        }
    }

    private void dispatchJuiceAudio() {
        if (juice.consumeReelTickSound()) {
            float progress = Math.min(1.0f, juice.reelScrollPos() / GachaJuiceEngine.TARGET_REEL_INDEX);
            playUiSound("minecraft:block.note_block.hat", 0.40f, 1.05f + progress * 0.55f);
        }
        if (juice.consumeFakeoutShatterSound()) {
            playUiSound("minecraft:block.amethyst_block.chime", 0.85f, 1.35f);
            playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.60f);
        }
        if (juice.consumeRevealSound()) {
            int rank = GachaSnapshot.tierRank(juice.showcaseTier());
            if (rank >= 5) {
                playUiSound("minecraft:ui.toast.challenge_complete", 0.80f, 1.05f);
            } else if (rank >= 3) {
                playUiSound("minecraft:entity.player.levelup", 0.70f, 1.25f);
            } else {
                playUiSound("minecraft:entity.experience_orb.pickup", 0.60f, 1.30f);
            }
        }
    }

    // ======================== Left Container: Ticket Shelf & Pity Dock ========================

    private void renderLeftDock(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        GachaSnapshot snap = snapshot;
        boolean compact = panelH < 244;
        int lx = leftX + 6;
        int lw = leftW - 12;
        int y = panelY + 6;

        // 1. Spruce wood header bar
        int headerH = compact ? 15 : 16;
        McGuiChrome.drawWoodHeaderBar(g, lx, y, lw, headerH, McUiPalette.traderAccent("magic"));
        g.text(font, "チケット棚", lx + 9, y + (headerH - 8) / 2, McUiPalette.WOOD_HEADER_TEXT, true);
        String totalStr = "計" + snap.totalTicketCount() + "枚";
        int totalW = font.width(totalStr);
        g.text(
                font,
                totalStr,
                lx + lw - 4 - totalW,
                y + (headerH - 8) / 2,
                McUiPalette.DARK_GOLD,
                true);
        y += headerH + 3;

        // 2. Emerald balance pill
        int balH = compact ? 14 : 15;
        McGuiChrome.drawBalancePillWithEmerald(
                g, font, lx, y, lw, balH, GachaSnapshot.formatYen(snap.balanceMinor(), snap.scale()));
        y += balH + 3;

        // 3. 11-Rarity 2x6 compact ticket selector grid inside recessed #8B8B8B well
        int rowH = compact ? 14 : 16;
        int rowGap = 1;
        int wellH = 4 + 6 * rowH + 5 * rowGap;
        McGuiChrome.drawInsetWell(g, lx, y, lw, wellH, McUiPalette.WELL_BG);

        List<TicketStock> tickets = effectiveTickets(snap);
        String selRarity = activeSelectedRarity();
        int colGap = 2;
        int innerW = lw - 4;
        int colW = (innerW - colGap) / 2;
        int colWRight = innerW - colW - colGap;

        for (int idx = 0; idx < 12; idx++) {
            int col = idx % 2;
            int row = idx / 2;
            int cx = lx + 2 + (col == 0 ? 0 : colW + colGap);
            int cw = col == 0 ? colW : colWRight;
            int cy = y + 2 + row * (rowH + rowGap);
            boolean hovered = mouseX >= cx && mouseX < cx + cw && mouseY >= cy && mouseY < cy + rowH;

            if (idx < tickets.size()) {
                TicketStock t = tickets.get(idx);
                boolean selected = t.rarity().equalsIgnoreCase(selRarity);
                boolean hasStock = t.count() > 0;
                drawTicketPill(g, cx, cy, cw, rowH, t, selected, hasStock, hovered);
                final String targetRarity = t.rarity();
                clickBoxes.add(
                        new ClickBox(
                                cx,
                                cy,
                                cw,
                                rowH,
                                () -> {
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.30f);
                                    if (juice.phase() == Phase.REVEAL) {
                                        juice.clearToIdle();
                                    }
                                    GachaNetworking.selectRarity(targetRarity);
                                }));
                hoverTips.add(new HoverTip(cx, cy, cw, rowH, buildTicketTooltip(t, selected)));
            } else {
                // 12th slot: quick-jump to highest held rarity
                String highest = snap.highestHeldRarity();
                boolean enabled = !highest.isEmpty();
                int bg =
                        enabled
                                ? (hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.PARCHMENT_BG)
                                : McUiPalette.DISABLED_BTN_BG;
                int outline = hovered && enabled ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
                g.fill(cx, cy, cx + cw, cy + rowH, bg);
                g.outline(cx, cy, cw, rowH, outline);
                g.fill(cx + 1, cy + 1, cx + 4, cy + rowH - 1, McUiPalette.CREATIVE_TAB_GOLD);
                String qLabel = enabled ? "★最高所持" : "所持なし";
                int tx = cx + 6;
                int ty = cy + Math.max(1, (rowH - 8) / 2);
                g.text(
                        font,
                        trim(qLabel, cw - 8),
                        tx,
                        ty,
                        enabled ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_ON_DISABLED,
                        false);
                if (enabled) {
                    clickBoxes.add(
                            new ClickBox(
                                    cx,
                                    cy,
                                    cw,
                                    rowH,
                                    () -> {
                                        playUiSound("minecraft:ui.button.click", 0.45f, 1.45f);
                                        if (juice.phase() == Phase.REVEAL) {
                                            juice.clearToIdle();
                                        }
                                        GachaNetworking.selectRarity(highest);
                                    }));
                }
                hoverTips.add(
                        new HoverTip(
                                cx,
                                cy,
                                cw,
                                rowH,
                                List.of(
                                        Component.literal("最高レア所持チケットを選択").withStyle(ChatFormatting.GOLD),
                                        Component.literal(
                                                        enabled
                                                                ? "クリックで [" + highest + "] に切替"
                                                                : "所持中のチケットがありません")
                                                .withStyle(enabled ? ChatFormatting.YELLOW : ChatFormatting.GRAY))));
            }
        }
        y += wellH + 3;

        // 4. Divider + Pity Meter
        McGuiChrome.drawDividerHorizontal(g, lx, y, lw);
        y += 4;

        boolean isGokujo = "GOKUJO".equalsIgnoreCase(selRarity);
        int pityThreshold = Math.max(1, snap.pityThreshold());
        int pityCount = Math.max(0, snap.pityCount());
        boolean nearPity = !isGokujo && pityCount >= Math.max(1, pityThreshold - 15);
        float pityRatio = isGokujo ? 0f : Math.min(1.0f, pityCount / (float) pityThreshold);

        String pityLeft = isGokujo ? "天井: 対象外" : "天井 " + pityCount + " / " + pityThreshold;
        int pityInk = nearPity ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_PRIMARY;
        g.text(font, trim(pityLeft, lw - 34), lx, y, pityInk, false);
        if (!isGokujo) {
            // Inclusive (B-248) servers: remaining clamps to >=1 and 1 means "next pull hits".
            // Legacy servers keep the previous 0-at-threshold display.
            int rem = snap.displayPityRemaining();
            boolean nextGuaranteed = snap.upsidePityInclusive() ? rem <= 1 : rem == 0;
            String remStr = nextGuaranteed ? "次確定!" : "残" + rem;
            int remW = font.width(remStr);
            g.text(
                    font,
                    remStr,
                    lx + lw - remW,
                    y,
                    nextGuaranteed ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_SECONDARY,
                    false);
        }
        y += 10;

        int barH = compact ? 7 : 8;
        int barFill =
                isGokujo
                        ? McUiPalette.DISABLED_BTN_BG
                        : (pityCount >= pityThreshold
                                ? McUiPalette.BAR_GOOD
                                : (nearPity ? PITY_GLOW_GOLD : McUiPalette.CREATIVE_TAB_GOLD));
        McGuiChrome.drawProgressBar(g, lx, y, lw, barH, pityRatio, barFill);
        hoverTips.add(
                new HoverTip(
                        lx,
                        y - 10,
                        lw,
                        barH + 10,
                        List.of(
                                Component.literal("天井カウンター（上振れ確定）").withStyle(ChatFormatting.GOLD),
                                Component.literal(
                                                isGokujo
                                                        ? "極上チケットは実物景品抽選のため天井対象外です"
                                                        : "現在 " + pityCount + " / " + pityThreshold + " 回 — 到達で上振れ帯確定！")
                                        .withStyle(ChatFormatting.GRAY))));
        y += barH + 3;

        // 5. Divider + Daily ticket shop summary aligned cleanly above 2x2 utility buttons
        int shopLblY = buy1Btn != null ? Math.max(y + 4, buy1Btn.getY() - 10) : y + 4;
        int div2Y = Math.max(y, Math.min(shopLblY - 4, y + (shopLblY - y - 4) / 2));
        McGuiChrome.drawDividerHorizontal(g, lx, div2Y, lw);
        String shopSummary =
                "チケ店 " + snap.dailyBought() + "/" + snap.dailyCap() + " ("
                        + GachaSnapshot.formatYen(snap.ticketCostMinor(), snap.scale()) + ")";
        g.text(font, trim(shopSummary, lw), lx, shopLblY, McUiPalette.TEXT_SECONDARY, false);

        // 6. Subtle bottom key hint below 2x2 utility buttons
        int hintY = panelY + panelH - 6 - (compact ? 9 : 10);
        String keyHint = "F9:動き軽減  SPACE:即表示";
        int hintW = font.width(keyHint);
        g.text(
                font,
                trim(keyHint, lw),
                lx + Math.max(0, (lw - hintW) / 2),
                hintY,
                McUiPalette.TEXT_TITLE,
                false);
    }

    private void drawTicketPill(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            TicketStock t,
            boolean selected,
            boolean hasStock,
            boolean hovered) {
        int bg;
        int outline;
        if (selected) {
            bg = SELECTED_PILL_BG;
            outline = McUiPalette.CREATIVE_TAB_GOLD;
        } else if (hasStock) {
            bg = hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.CARD_BG;
            outline = hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
        } else {
            bg = hovered ? McUiPalette.CREATIVE_TAB_HOVER : McUiPalette.DISABLED_BTN_BG;
            outline = hovered ? McUiPalette.CARD_OUTLINE : McUiPalette.DISABLED_BTN_OUTLINE;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        if (selected || hasStock) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.CARD_BEVEL_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.CARD_BEVEL_DARK);
        }
        g.outline(x, y, w, h, outline);

        // Left 3px rarity color ribbon
        int ribbonCol = hasStock || selected ? t.colorArgb() : blendArgb(t.colorArgb(), 0xFF666666, 0.50f);
        g.fill(x + 1, y + 1, x + 4, y + h - 1, ribbonCol);

        String countStr = t.count() > 99 ? "×99+" : "×" + t.count();
        int countW = font.width(countStr);
        int textY = y + Math.max(1, (h - 8) / 2);
        int countInk =
                selected
                        ? McUiPalette.TEXT_PRICE_GOLD
                        : (hasStock ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.TEXT_ON_DISABLED);
        g.text(font, countStr, x + w - 2 - countW, textY, countInk, false);

        int maxLblW = Math.max(10, w - 7 - countW - 2);
        String shortLbl = GachaSnapshot.rarityShortLabelJa(t.rarity(), t.labelJa());
        int lblInk = selected || hasStock ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED;
        g.text(font, trim(shortLbl, maxLblW), x + 5, textY, lblInk, false);
    }

    // ======================== Right Container: Shrine Stage & Controls ========================

    private void renderRightPanel(
            GuiGraphicsExtractor g, int mouseX, int mouseY, boolean reduceMotion) {
        GachaSnapshot snap = snapshot;
        boolean compact = panelH < 244;
        int rx = rightX + 6;
        int rw = rightW - 12;
        int headerY = panelY + 6;
        int headerH = compact ? 15 : 16;

        // 1. Spruce wood header bar with gold dye ribbon + selected rarity badge + F9 badge
        McGuiChrome.drawWoodHeaderBar(g, rx, headerY, rw, headerH, McUiPalette.CREATIVE_TAB_GOLD);
        int titleY = headerY + (headerH - 8) / 2;
        String title = "ふぐガチャ神殿";
        g.text(font, title, rx + 9, titleY, McUiPalette.WOOD_HEADER_TEXT, true);

        TicketStock sel = snap.selectedTicket();
        String selBadge =
                sel != null
                        ? sel.labelJa() + " ×" + sel.count()
                        : activeSelectedRarity() + " ×0";
        int badgeStartX = rx + 9 + font.width(title) + 6;
        int skipLeftX = skipBtn != null ? skipBtn.getX() - 4 : f9BadgeX - 4;
        int badgeMaxW = Math.max(16, skipLeftX - badgeStartX);
        int badgeCol = sel != null ? brightenForDark(sel.colorArgb()) : McUiPalette.DARK_GOLD;
        g.text(font, trim(selBadge, badgeMaxW), badgeStartX, titleY, badgeCol, true);

        // Clickable F9 reduceMotion badge on wood header
        boolean f9Hover =
                mouseX >= f9BadgeX
                        && mouseX < f9BadgeX + f9BadgeW
                        && mouseY >= f9BadgeY
                        && mouseY < f9BadgeY + f9BadgeH;
        McGuiChrome.drawDarkCounter(g, f9BadgeX, f9BadgeY, f9BadgeW, f9BadgeH);
        if (f9Hover || reduceMotion) {
            g.outline(
                    f9BadgeX,
                    f9BadgeY,
                    f9BadgeW,
                    f9BadgeH,
                    reduceMotion ? McUiPalette.DARK_AQUA : McUiPalette.CREATIVE_TAB_GOLD);
        }
        String f9Lbl = reduceMotion ? "F9:軽減" : "F9:通常";
        int f9TxtW = font.width(f9Lbl);
        g.text(
                font,
                f9Lbl,
                f9BadgeX + Math.max(2, (f9BadgeW - f9TxtW) / 2),
                f9BadgeY + Math.max(1, (f9BadgeH - 8) / 2),
                reduceMotion ? McUiPalette.DARK_AQUA : McUiPalette.DARK_TEXT_MUTED,
                true);
        clickBoxes.add(
                new ClickBox(
                        f9BadgeX,
                        f9BadgeY,
                        f9BadgeW,
                        f9BadgeH,
                        () -> {
                            FovClientSettings.toggleReduceMotion();
                            playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                        }));
        hoverTips.add(
                new HoverTip(
                        f9BadgeX,
                        f9BadgeY,
                        f9BadgeW,
                        f9BadgeH,
                        List.of(
                                Component.literal(
                                                "動き軽減 (F9): " + (reduceMotion ? "ON（簡易演出）" : "OFF（フル演出）"))
                                        .withStyle(reduceMotion ? ChatFormatting.AQUA : ChatFormatting.GOLD),
                                Component.literal("クリックまたは F9 キーで切替").withStyle(ChatFormatting.GRAY))));

        // 2. Centerpiece Recessed Showcase Stage
        renderShowcaseStage(g, mouseX, mouseY, reduceMotion);

        // 3. When canReroll is false, render a quiet single-line hint in the hidden reroll band
        int rBottom = panelY + panelH - 6;
        int noticeH = 15;
        int noticeY = rBottom - noticeH;
        int rerollH = compact ? 14 : 16;
        int rerollY = noticeY - 3 - rerollH;
        boolean anyRerollVisible =
                snap.canReroll()
                        && (snap.rerollItemCostMinor() >= 0L
                                || snap.rerollEnchantCostMinor() >= 0L
                                || snap.rerollLevelCostMinor() >= 0L
                                || snap.rerollFullCostMinor() >= 0L);
        if (!anyRerollVisible) {
            String hint =
                    snap.inFlight()
                            ? "サーバーで抽選結果を確定中…"
                            : "単発ガチャ確定後に再抽選ボタンが表示されます";
            int hw = font.width(hint);
            g.text(
                    font,
                    trim(hint, rw),
                    rx + Math.max(0, (rw - hw) / 2),
                    rerollY + Math.max(1, (rerollH - 8) / 2),
                    McUiPalette.TEXT_TITLE,
                    false);
        }

        // 4. Bottom dark notice strip
        McGuiChrome.drawDarkCounter(g, rx, noticeY, rw, noticeH);
        String noticeMsg;
        int noticeCol;
        if (!demoNoticeOverride.isEmpty()) {
            noticeMsg = demoNoticeOverride;
            noticeCol = McUiPalette.DARK_YELLOW;
        } else if (!snap.notice().isEmpty()) {
            noticeMsg =
                    font.width(snap.notice()) <= rw - 8
                            ? snap.notice()
                            : (!snap.outcomes().isEmpty()
                                    ? "★ " + snap.outcomes().size() + "連 開封完了！ホバーで詳細"
                                    : snap.notice());
            noticeCol = McUiPalette.DARK_YELLOW;
        } else {
            noticeMsg =
                    juice.isAnimating()
                            ? "演出中… [SPACE]で即表示"
                            : "チケットを選んで開封しよう！";
            noticeCol = McUiPalette.DARK_TEXT_MUTED;
        }
        g.text(
                font,
                trim(noticeMsg, rw - 8),
                rx + 4,
                noticeY + Math.max(1, (noticeH - 8) / 2),
                noticeCol,
                true);
    }

    // ======================== Centerpiece Recessed Showcase Stage ========================

    private void renderShowcaseStage(
            GuiGraphicsExtractor g, int mouseX, int mouseY, boolean reduceMotion) {
        McGuiChrome.drawStageWell(g, stageX, stageY, stageW, stageH);

        // Subtle gilded shrine trim lines & corner studs (warm oak gold, non-neon)
        g.fill(stageX + 4, stageY + 2, stageX + stageW - 4, stageY + 3, GILDED_TRIM);
        g.fill(stageX + 4, stageY + stageH - 3, stageX + stageW - 4, stageY + stageH - 2, GILDED_TRIM);
        g.fill(stageX + 3, stageY + 2, stageX + 5, stageY + 4, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(stageX + stageW - 5, stageY + 2, stageX + stageW - 3, stageY + 4, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(stageX + 3, stageY + stageH - 4, stageX + 5, stageY + stageH - 2, McUiPalette.CREATIVE_TAB_GOLD);
        g.fill(
                stageX + stageW - 5,
                stageY + stageH - 4,
                stageX + stageW - 3,
                stageY + stageH - 2,
                McUiPalette.CREATIVE_TAB_GOLD);

        int sx = Math.round(juice.shakeX(reduceMotion));
        int sy = Math.round(juice.shakeY(reduceMotion));

        g.enableScissor(stageX + 1, stageY + 1, stageX + stageW - 1, stageY + stageH - 1);
        try {
            if (dropPityTabSelected && snapshot != null && snapshot.dropPitiesPresent()) {
                renderStageDropPity(g);
                return;
            }

            // Render stage-local 2D particles & gentle tier flash BEHIND cards/text so labels are never occluded
            if (!reduceMotion) {
                float fa = juice.flashAlpha();
                if (fa > 0.01f) {
                    int alpha = Math.min(52, Math.round(fa * 110f));
                    g.fill(
                            stageX + 1,
                            stageY + 1,
                            stageX + stageW - 1,
                            stageY + stageH - 1,
                            withAlpha(juice.flashColorArgb(), alpha));
                }
                renderStageParticles(g, sx, sy);
            }

            Phase phase = juice.phase();
            switch (phase) {
                case IDLE -> renderStageIdle(g, sx, sy);
                case SPINNING, FAKEOUT_HOLD -> renderStageReel(g, sx, sy, reduceMotion);
                case REVEAL -> {
                    if (juice.isMultiReveal()) {
                        renderStageMultiReveal(g, sx, sy, mouseX, mouseY);
                    } else {
                        renderStageSingleReveal(g, sx, sy, mouseX, mouseY);
                    }
                }
            }
        } finally {
            g.disableScissor();
        }
    }

    private static final String[] DROP_PITY_SOURCE_IDS = {
        "CHEST", "SILK", "FISHING", "CRAZY_MOB", "SLOT"
    };
    private static final String[] DROP_PITY_SOURCE_LABELS = {
        "宝箱開封", "シルク採掘", "釣り・投網", "イカれ討伐", "スロットおまけ"
    };
    private static final int[] DROP_PITY_DEFAULT_THRESHOLDS = {10, 10, 50, 10, 35};

    private void renderStageDropPity(GuiGraphicsExtractor g) {
        if (layout == null) {
            computeLayout();
        }
        GachaSnapshot snap = snapshot;
        if (!snap.dropPityEnabled()) {
            drawCenteredText(
                    g,
                    trim("現在、入手天井機能は無効化されています", stageW - 16),
                    stageX + stageW / 2,
                    stageY + stageH / 2 - 4,
                    McUiPalette.DARK_YELLOW,
                    true);
            return;
        }
        for (int i = 0; i < DROP_PITY_SOURCE_IDS.length; i++) {
            Rect row = GachaLayoutMath.dropPityRowRect(layout, i);
            GachaSnapshot.DropPity pity = snap.dropPityFor(DROP_PITY_SOURCE_IDS[i]);
            int miss = pity != null ? pity.missStreak() : 0;
            boolean pityOff = pity != null && pity.threshold() <= 0;
            int threshold =
                    pity != null && pity.threshold() > 0
                            ? pity.threshold()
                            : DROP_PITY_DEFAULT_THRESHOLDS[i];
            String valueStr = pity != null ? pity.progressLabel() : miss + "/" + threshold;
            int valueW = font.width(valueStr);
            int remaining = threshold - miss;
            int valueCol =
                    pityOff
                            ? McUiPalette.DARK_TEXT_MUTED
                            : (remaining <= 1
                                    ? McUiPalette.DARK_GREEN
                                    : McUiPalette.DARK_TEXT_PRIMARY);
            g.text(
                    font,
                    trim(DROP_PITY_SOURCE_LABELS[i], Math.max(10, row.w() - valueW - 6)),
                    row.x(),
                    row.y(),
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
            g.text(font, valueStr, row.x() + row.w() - valueW, row.y(), valueCol, true);
            float ratio =
                    pityOff
                            ? 0.0f
                            : (threshold > 0 ? Math.min(1.0f, miss / (float) threshold) : 0.0f);
            int barCol =
                    pityOff
                            ? McUiPalette.DARK_TEXT_MUTED
                            : (remaining <= 1 ? McUiPalette.BAR_GOOD : McUiPalette.CREATIVE_TAB_GOLD);
            McGuiChrome.drawProgressBar(g, row.x(), row.y() + 10, row.w(), 6, ratio, barCol);
        }
        Rect note = GachaLayoutMath.dropPityNoteRect(layout);
        g.text(
                font,
                trim("※ 釣り天井は運により 12〜50 回で変動します", note.w()),
                note.x(),
                note.y() + 1,
                McUiPalette.DARK_TEXT_MUTED,
                true);
    }

    private void renderStageIdle(GuiGraphicsExtractor g, int sx, int sy) {
        GachaSnapshot snap = snapshot;
        String selRarity = activeSelectedRarity();
        TicketStock sel = snap.selectedTicket();
        String selName = sel != null ? sel.labelJa() : selRarity;
        int held = sel != null ? sel.count() : 0;
        int selAccent = sel != null ? brightenForDark(sel.colorArgb()) : McUiPalette.DARK_GOLD;

        if (layout == null) {
            computeLayout();
        }
        int cx = stageX + stageW / 2 + sx;
        Rect itemRect = GachaLayoutMath.idleItemRect(layout, sx, sy);
        int topY = GachaLayoutMath.idleTopY(layout, sy);

        // Selected rarity header pill on dark shrine backdrop
        String pillText = "✦ " + selName + "チケット  所持 ×" + held + " ✦";
        drawCenteredText(g, trim(pillText, stageW - 16), cx, topY, selAccent, true);

        // Subtle warm lantern glow behind pedestal (non-neon, layer B inside the scissor)
        int glowCx = itemRect.x() + itemRect.w() / 2;
        int glowCy = itemRect.y() + itemRect.h() / 2;
        g.fill(glowCx - 34, glowCy - 18, glowCx + 34, glowCy + 16, McUiPalette.STALL_LANTERN_GLOW_OUTER);
        g.fill(glowCx - 22, glowCy - 13, glowCx + 22, glowCy + 12, McUiPalette.STALL_LANTERN_GLOW_INNER);

        // Gilded shrine pedestal (bottom 6px of the 60x34 item rect)
        int plinthY = itemRect.bottom() - 6;
        g.fill(itemRect.x(), plinthY, itemRect.right(), plinthY + 6, 0xFF3E352B);
        g.fill(itemRect.x(), plinthY, itemRect.right(), plinthY + 1, McUiPalette.CREATIVE_TAB_GOLD);
        g.outline(itemRect.x(), plinthY, 60, 6, McUiPalette.WOOD_BORDER_DARK);

        // 2.0x scaled selected ticket / relic icon, kept inside the item rect while bobbing
        ItemStack pedestalIcon = ticketPedestalIcon(selRarity);
        int bob = FovClientSettings.reduceMotion() ? 0 : (int) Math.round(Math.sin(idlePulseSec * 2.6));
        drawScaledItem(g, pedestalIcon, itemRect.x() + 14, itemRect.y() + 1 + bob, 2.0f);

        // Lectern parchment info box (dark ink, shadow=false!), height reaches the safe bottom
        Rect boxRect = GachaLayoutMath.idleInfoBoxRect(layout, sx, sy);
        int boxX = boxRect.x();
        int boxW = boxRect.w();
        int boxY = boxRect.y();
        int boxH = boxRect.h();
        McGuiChrome.drawParchmentSpeechBox(g, boxX, boxY, boxW, boxH, 0, snap.inFlight(), false);

        int lineX = boxX + 8;
        int maxLineW = boxW - 16;
        int stepY = boxH >= 74 ? 14 : 12;
        int ly = boxY + (boxH >= 74 ? 8 : 6);

        String l1 = "選択中: " + selName + "（所持 " + held + "枚）";
        g.text(font, trim(l1, maxLineW), lineX, ly, McUiPalette.PARCHMENT_TEXT, false);
        ly += stepY;

        String l2 = "排出目安: " + GachaSnapshot.rarityBandHintJa(selRarity);
        g.text(font, trim(l2, maxLineW), lineX, ly, McUiPalette.TEXT_SECONDARY, false);
        ly += stepY;

        String coinPrice = GachaSnapshot.formatYen(snap.pullCostMinor(), snap.scale());
        String pityTxt =
                "GOKUJO".equalsIgnoreCase(selRarity)
                        ? "天井対象外"
                        : "天井 " + snap.pityCount() + "/" + Math.max(1, snap.pityThreshold());
        String l3 = "コイン1回: " + coinPrice + "  ·  " + pityTxt;
        g.text(font, trim(l3, maxLineW), lineX, ly, McUiPalette.PARCHMENT_THINKING, false);
        ly += stepY;

        if (ly + 8 <= boxY + boxH - 3) {
            String l4 =
                    snap.inFlight()
                            ? "抽選処理中… そのままお待ちください"
                            : ("GOKUJO".equalsIgnoreCase(selRarity)
                                    ? "極上チケットは1枚ずつ開封で実物景品を抽選！"
                                    : "10連でまとめて豪華開封！ [SPACE]で演出スキップ");
            int l4Col = snap.inFlight() ? McUiPalette.PARCHMENT_THINKING : McUiPalette.TEXT_SELL_GREEN;
            g.text(font, trim(l4, maxLineW), lineX, ly, l4Col, false);
        }
    }

    private void renderStageReel(GuiGraphicsExtractor g, int sx, int sy, boolean reduceMotion) {
        boolean fakeoutHold = juice.phase() == Phase.FAKEOUT_HOLD;
        boolean cracked = juice.isFakeoutCracked();
        String dispTier = fakeoutHold ? juice.fakeoutDisplayTier() : juice.showcaseTier();
        int borderAccent =
                fakeoutHold
                        ? (cracked ? GachaSnapshot.tierColorArgb(juice.showcaseTier()) : GachaSnapshot.tierColorArgb(dispTier))
                        : McUiPalette.CREATIVE_TAB_GOLD;

        if (layout == null) {
            computeLayout();
        }
        int cx = stageX + stageW / 2 + sx;
        int topY = GachaLayoutMath.reelTopY(layout, sy);

        if (fakeoutHold) {
            if (cracked) {
                drawCenteredScaledText(
                        g,
                        trim("✦ 昇格演出!! ✦", Math.round((stageW - 16) / 1.25f)),
                        cx,
                        topY,
                        1.25f,
                        GILDED_GOLD,
                        true);
            } else {
                drawCenteredText(
                        g,
                        trim("…何かが強く輝いている…！", stageW - 16),
                        cx,
                        topY,
                        McUiPalette.DARK_YELLOW,
                        true);
            }
        } else {
            drawCenteredText(g, "✦ 運命の抽選中… ✦", cx, topY, McUiPalette.DARK_GOLD, true);
        }

        // Scissor-clipped horizontal reel track (B-248 clamp formulas; pointers/outline stay
        // inside the reel frame parent rect [reelX-1, reelY-3, reelW+2, reelH+6])
        Rect reel = GachaLayoutMath.reelRect(layout, sx, sy);
        int reelX = reel.x();
        int reelW = reel.w();
        int reelH = reel.h();
        int reelY = reel.y();

        g.fill(reelX, reelY, reelX + reelW, reelY + reelH, 0xFF131211);
        g.outline(reelX, reelY, reelW, reelH, borderAccent);
        if (fakeoutHold && cracked) {
            g.outline(reelX - 1, reelY - 1, reelW + 2, reelH + 2, GILDED_GOLD);
        }

        List<String> strip = juice.reelStripMaterials();
        int stripSize = Math.max(1, strip.size());
        float scrollPos = juice.reelScrollPos();
        int pitch = 40;
        int cellW = 34;
        int cellH = 42;
        int reelCenterX = reelX + reelW / 2;
        int cellY = reelY + (reelH - cellH) / 2;

        g.enableScissor(
                Math.max(stageX + 1, reelX + 1),
                Math.max(stageY + 1, reelY + 1),
                Math.min(stageX + stageW - 1, reelX + reelW - 1),
                Math.min(stageY + stageH - 1, reelY + reelH - 1));
        try {
            for (int i = 0; i < stripSize; i++) {
                float rel = i - scrollPos;
                int itemCenterX = reelCenterX + Math.round(rel * pitch);
                int x0 = itemCenterX - cellW / 2;
                if (x0 + cellW < reelX || x0 > reelX + reelW) {
                    continue;
                }
                boolean isCenter = Math.abs(rel) < 0.48f;
                int cellBg = isCenter ? 0xFF2D2720 : 0xFF1E1C1A;
                int cellOutline = isCenter ? borderAccent : 0xFF45403B;
                g.fill(x0, cellY, x0 + cellW, cellY + cellH, cellBg);
                g.outline(x0, cellY, cellW, cellH, cellOutline);

                int slotX = itemCenterX - 9;
                int slotY = cellY + (cellH - 18) / 2;
                McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, isCenter, false);

                String mat = strip.get(i);
                ItemStack stack = resolveItemStack(mat, 1);
                if (isCenter || i == GachaJuiceEngine.TARGET_REEL_INDEX) {
                    stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
                }
                g.item(stack, slotX + 1, slotY + 1);

                // Dramatic shatter crack lines across the locked center slot during FAKEOUT_HOLD
                if (fakeoutHold && isCenter && !reduceMotion) {
                    int crackCol = cracked ? GILDED_GOLD : 0xAAFFFFFF;
                    g.fill(x0 + 4, cellY + 6, x0 + cellW - 5, cellY + 7, crackCol);
                    g.fill(itemCenterX - 1, cellY + 3, itemCenterX + 1, cellY + cellH - 3, crackCol);
                    if (cracked) {
                        g.fill(x0 + 2, cellY + 2, x0 + cellW - 2, cellY + cellH - 2, withAlpha(borderAccent, 64));
                    }
                }
            }
        } finally {
            // Pops the inner reel scissor back to the outer stage scissor on MC's ScissorStack
            g.disableScissor();
        }

        // Golden center pointer arrows (top ▼ & bottom ▲)
        drawCenterPointers(g, reelCenterX, reelY, reelH, cracked ? GILDED_GOLD : McUiPalette.CREATIVE_TAB_GOLD);

        // Bottom caption (design: y = reelY+54+5, bottom <= stageY+stageH-3)
        int botY = GachaLayoutMath.reelCaptionY(layout, sx, sy);
        if (botY + 9 <= stageY + stageH - 3) {
            if (fakeoutHold) {
                String msg =
                        cracked
                                ? "[" + GachaSnapshot.tierLabelJa(juice.showcaseTier()) + "] ランクへ昇格確定!!"
                                : "[" + GachaSnapshot.tierLabelJa(dispTier) + "] …と思いきや！？";
                int col = cracked ? GachaSnapshot.tierColorArgb(juice.showcaseTier()) : McUiPalette.DARK_TEXT_PRIMARY;
                drawCenteredText(g, trim(msg, stageW - 16), cx, botY, col, true);
            } else {
                drawCenteredText(
                        g,
                        "[SPACE] または「スキップ」で演出短縮",
                        cx,
                        botY,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
            }
        }
    }

    private void renderStageSingleReveal(
            GuiGraphicsExtractor g, int sx, int sy, int mouseX, int mouseY) {
        List<PullOutcome> outcomes = juice.outcomes();
        if (outcomes.isEmpty()) {
            renderStageIdle(g, sx, sy);
            return;
        }
        PullOutcome o = outcomes.get(0);
        String tier = o.tier().isEmpty() ? juice.showcaseTier() : o.tier();
        int tierCol = GachaSnapshot.tierColorArgb(tier);
        if (layout == null) {
            computeLayout();
        }
        boolean compactStage = layout.compact();
        int cx = stageX + stageW / 2;

        // 1. Opaque tier badge pill (design rect y=stageY+4, h=12 compact / 13 max)
        String tierBadge = "✦ " + tier + " · " + GachaSnapshot.tierLabelJa(tier) + " ✦";
        int pillW = Math.min(stageW - 20, font.width(tierBadge) + 14);
        Rect pillRect = GachaLayoutMath.singlePillRect(layout, pillW);
        g.fill(pillRect.x(), pillRect.y(), pillRect.right(), pillRect.bottom(), 0xFF1A1918);
        g.outline(pillRect.x(), pillRect.y(), pillRect.w(), pillRect.h(), tierCol);
        drawCenteredText(
                g,
                trim(tierBadge, pillW - 6),
                pillRect.x() + pillW / 2,
                pillRect.y() + Math.max(1, (pillRect.h() - 9) / 2),
                tierCol,
                true);

        // 2. Symmetrical radiant tier spotlight (design rect) + 2.5x scaled winning item
        Rect spot = GachaLayoutMath.singleSpotRect(layout);
        int itemCy = spot.y() + spot.h() / 2;
        float glow = juice.revealGlow01();
        int aOuter = Math.round(24f * glow);
        int aMid = Math.round(40f * glow);
        int aInner = Math.round(58f * glow);
        g.fill(cx - 44, itemCy - 23, cx + 44, itemCy + 23, withAlpha(tierCol, aOuter));
        g.fill(cx - 32, itemCy - 20, cx + 32, itemCy + 20, withAlpha(tierCol, aMid));
        g.fill(cx - 20, itemCy - 14, cx + 20, itemCy + 14, withAlpha(GILDED_GOLD, aInner));

        // Framed shrine pedestal ring = the spotlight rect itself
        g.outline(spot.x(), spot.y(), spot.w(), spot.h(), withAlpha(tierCol, 190));

        ItemStack winStack = resolveItemStack(o.material(), 1);
        if (o.enchantLevel() > 0 || o.gokujoWin()) {
            winStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        float scale = 2.5f * juice.revealScale();
        float iconPx = 16.0f * scale;
        int iconHalf = Math.round(iconPx * 0.5f);
        int itemCx = cx;
        int itemCyClamped = itemCy;
        if (iconPx <= spot.w()) {
            itemCx =
                    GachaLayoutMath.clamp(
                            Math.round(cx + sx * 0.35f), spot.x() + iconHalf, spot.right() - iconHalf);
        }
        if (iconPx <= spot.h()) {
            itemCyClamped =
                    GachaLayoutMath.clamp(
                            Math.round(itemCy + sy * 0.35f),
                            spot.y() + iconHalf,
                            spot.bottom() - iconHalf);
        }
        drawScaledItem(g, winStack, itemCx - iconHalf, itemCyClamped - iconHalf, scale);
        hoverTips.add(new HoverTip(spot.x(), spot.y(), spot.w(), spot.h(), buildOutcomeTooltip(o)));

        // 3. Opaque dark plaque (design rect: y=spotBottom+3, h reaches stageY+stageH-4)
        Rect plaque = GachaLayoutMath.singlePlaqueRect(layout);
        int nameY = plaque.y() + 4;
        g.fill(plaque.x(), plaque.y(), plaque.right(), plaque.bottom(), 0xFF191816);
        g.outline(plaque.x(), plaque.y(), plaque.w(), plaque.h(), withAlpha(tierCol, 150));
        String itemTitle =
                o.gokujoWin() && !o.gokujoPrizeName().isEmpty()
                        ? "極上当選: " + o.gokujoPrizeName()
                        : (!o.itemNameJa().isEmpty() ? o.itemNameJa() : winStack.getHoverName().getString());
        drawCenteredScaledText(
                g,
                trim(itemTitle, Math.round((stageW - 20) / 1.12f)),
                cx,
                nameY,
                1.12f,
                McUiPalette.DARK_TEXT_PRIMARY,
                true);

        int enchY = nameY + (compactStage ? 14 : 16);
        String enchLine;
        int enchCol;
        if (o.gokujoWin()) {
            enchLine = "★ 実物リターン景品当選！管理者が対応します ★";
            enchCol = GILDED_GOLD;
        } else if ("GOKUJO".equalsIgnoreCase(o.ticketRarity()) && o.enchantLevel() == 0) {
            enchLine = "極上抽選: ハズレ（次の挑戦に期待！）";
            enchCol = McUiPalette.DARK_TEXT_MUTED;
        } else {
            enchLine = o.enchantNameJa() + " Lv." + o.enchantLevel();
            enchCol = tierCol;
        }
        drawCenteredText(g, trim(enchLine, stageW - 18), cx, enchY, enchCol, true);

        // Badges row ([天井発動] / [無料スピン!] / [✦ 昇格演出])
        int badgeY = enchY + (compactStage ? 12 : 14);
        if (badgeY + 12 <= stageY + stageH - 3) {
            List<String> badges = new ArrayList<>();
            List<Integer> badgeCols = new ArrayList<>();
            if (o.pity() || juice.pityTriggered()) {
                badges.add("[天井発動]");
                badgeCols.add(McUiPalette.DARK_GOLD);
            }
            if (o.freeSpin() || juice.freeSpinTriggered()) {
                badges.add("[無料スピン!]");
                badgeCols.add(McUiPalette.DARK_GREEN);
            }
            if (juice.fakeoutUpgrade()) {
                badges.add("[✦ 昇格演出]");
                badgeCols.add(GILDED_GOLD);
            }
            if (badges.isEmpty()) {
                String sub = "チケット帯: " + GachaSnapshot.rarityShortLabelJa(o.ticketRarity(), o.ticketRarity());
                drawCenteredText(g, sub, cx, badgeY + 2, McUiPalette.DARK_TEXT_MUTED, true);
            } else {
                int totalW = 0;
                for (int i = 0; i < badges.size(); i++) {
                    if (i > 0) totalW += 4;
                    totalW += font.width(badges.get(i)) + 8;
                }
                int bx = cx - totalW / 2;
                for (int i = 0; i < badges.size(); i++) {
                    String bTxt = badges.get(i);
                    int bCol = badgeCols.get(i);
                    int bw = font.width(bTxt) + 8;
                    g.fill(bx, badgeY, bx + bw, badgeY + 12, 0xDD1A1918);
                    g.outline(bx, badgeY, bw, 12, bCol);
                    g.text(font, bTxt, bx + 4, badgeY + 2, bCol, true);
                    bx += bw + 4;
                }
            }
        }
    }

    private void renderStageMultiReveal(
            GuiGraphicsExtractor g, int sx, int sy, int mouseX, int mouseY) {
        List<PullOutcome> outcomes = juice.outcomes();
        if (outcomes.isEmpty()) {
            renderStageIdle(g, sx, sy);
            return;
        }
        if (layout == null) {
            computeLayout();
        }
        int cx = stageX + stageW / 2 + sx;
        int gridCount = Math.min(10, outcomes.size());
        boolean hasBonus11 = outcomes.size() > 10;
        int bestIdx = GachaSnapshot.bestOutcomeIndex(outcomes);
        String topTier = juice.showcaseTier();
        int topTierCol = GachaSnapshot.tierColorArgb(topTier);

        // 1. Opaque top summary header (design rect y=stageY+4 h=10; blocks particles)
        Rect headerRect = GachaLayoutMath.multiHeaderRect(layout);
        g.fill(headerRect.x(), headerRect.y(), headerRect.right(), headerRect.bottom(), 0xFF191816);
        String headerTxt =
                "✦ まとめ開封 ×" + gridCount + "連 — 最高 [" + topTier + "]"
                        + (juice.fakeoutUpgrade() ? " ✦昇格!" : "");
        drawCenteredText(
                g, trim(headerTxt, stageW - 18), stageX + stageW / 2, headerRect.y() + 1, topTierCol, true);

        // 2. 5 cols x 2 rows gallery (design: wellY=stageY+16, wellH=footY-4-wellY,
        //    footY clamped so the well stays >= 76px and the footer ends inside S_safe)
        Rect footRect = GachaLayoutMath.multiFootRect(layout, sx, sy);
        int footH = footRect.h();
        int footY = footRect.y();
        Rect wellRect = GachaLayoutMath.multiWellRect(layout, sx, sy);
        int wellX = wellRect.x();
        int wellW = wellRect.w();
        int wellY = wellRect.y();
        int wellH = wellRect.h();
        McGuiChrome.drawInsetWell(g, wellX, wellY, wellW, wellH, McUiPalette.WELL_BG);

        int pad = 3;
        int colGap = 3;
        int rowGap = 3;
        int innerW = wellW - pad * 2;
        int innerH = wellH - pad * 2;
        int cellW = (innerW - colGap * 4) / 5;
        int cellH = (innerH - rowGap) / 2;
        int usedGridW = cellW * 5 + colGap * 4;
        int startX = wellX + pad + Math.max(0, (innerW - usedGridW) / 2);
        int startY = wellY + pad;
        boolean showSubTier = cellH >= 48;

        for (int i = 0; i < gridCount; i++) {
            PullOutcome o = outcomes.get(i);
            int col = i % 5;
            int row = i / 5;
            int cellX = startX + col * (cellW + colGap);
            int cellY = startY + row * (cellH + rowGap);
            boolean hovered =
                    mouseX >= cellX && mouseX < cellX + cellW && mouseY >= cellY && mouseY < cellY + cellH;
            boolean isBest = i == bestIdx;
            int oTierCol = GachaSnapshot.tierColorArgb(o.tier());

            McGuiChrome.drawDenseSlotTile(g, cellX, cellY, cellW, cellH, hovered, false);
            // Top 2px rarity accent bar + subtle gold highlight for best pull
            g.fill(cellX + 1, cellY + 1, cellX + cellW - 1, cellY + 3, oTierCol);
            if (isBest && !hovered) {
                g.outline(cellX, cellY, cellW, cellH, GILDED_GOLD);
            }

            int slotX = cellX + (cellW - 18) / 2;
            int slotY = cellY + (showSubTier ? 5 : 4);
            McGuiChrome.drawVanillaItemSlot(g, slotX, slotY, hovered, false);

            ItemStack stack = resolveItemStack(o.material(), 1);
            if (o.enchantLevel() > 0 || o.gokujoWin()) {
                stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
            }
            g.item(stack, slotX + 1, slotY + 1);
            McGuiChrome.drawVanillaItemSlotOverlay(g, slotX, slotY, hovered);

            // Gold star badge on best pull (dark micro-pill + bright star shadow=true)
            if (isBest) {
                g.fill(cellX + 2, cellY + 4, cellX + 11, cellY + 13, 0xDD1E1D1B);
                g.text(font, "★", cellX + 3, cellY + 5, GILDED_GOLD, true);
            }
            // Pity or Free-spin right corner micro-badge
            if (o.pity() || o.freeSpin()) {
                g.fill(cellX + cellW - 11, cellY + 4, cellX + cellW - 2, cellY + 13, 0xDD1E1D1B);
                g.text(
                        font,
                        o.pity() ? "天" : "無",
                        cellX + cellW - 10,
                        cellY + 5,
                        o.pity() ? McUiPalette.DARK_GOLD : McUiPalette.DARK_GREEN,
                        true);
            }

            // Bottom dark micro-tag showing Lv.XXX (or tier for GOKUJO)
            String tagText =
                    o.gokujoWin()
                            ? "極上!"
                            : (o.enchantLevel() > 0 ? "Lv." + o.enchantLevel() : GachaSnapshot.tierShortLabelJa(o.tier()));
            int tagY = slotY + 19;
            int tagH = Math.min(11, Math.max(9, cellY + cellH - tagY - (showSubTier ? 10 : 2)));
            McGuiChrome.drawMicroPriceTag(g, font, cellX + 2, tagY, cellW - 4, tagH, tagText, oTierCol);

            if (showSubTier) {
                String shortTier = GachaSnapshot.tierShortLabelJa(o.tier());
                int tw = font.width(shortTier);
                g.text(
                        font,
                        trim(shortTier, cellW - 4),
                        cellX + Math.max(2, (cellW - tw) / 2),
                        tagY + tagH + 1,
                        McUiPalette.TEXT_PRIMARY,
                        false);
            }

            hoverTips.add(new HoverTip(cellX, cellY, cellW, cellH, buildOutcomeTooltip(o)));
        }

        // 3. Dedicated bottom strip: 11th bonus free-spin golden slot OR best-pull summary
        if (hasBonus11) {
            PullOutcome bonus = outcomes.get(10);
            int bX = wellX;
            int bW = wellW;
            boolean bHov = mouseX >= bX && mouseX < bX + bW && mouseY >= footY && mouseY < footY + footH;
            g.fill(bX, footY, bX + bW, footY + footH, bHov ? 0xFF3A2D16 : 0xFF282012);
            g.outline(bX, footY, bW, footH, GILDED_GOLD);

            ItemStack bonusStack = resolveItemStack(bonus.material(), 1);
            bonusStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
            drawScaledItem(g, bonusStack, bX + 3, footY + 3, 0.75f);

            String bonusTxt =
                    "★ 無料+1: " + bonus.itemNameJa() + " · " + bonus.enchantNameJa() + " Lv." + bonus.enchantLevel();
            g.text(
                    font,
                    trim(bonusTxt, bW - 22),
                    bX + 18,
                    footY + Math.max(1, (footH - 8) / 2),
                    GILDED_GOLD,
                    true);
            hoverTips.add(new HoverTip(bX, footY, bW, footH, buildOutcomeTooltip(bonus)));
        } else {
            PullOutcome best = bestIdx >= 0 ? outcomes.get(bestIdx) : outcomes.get(0);
            String bestSummary =
                    "★最高: " + best.itemNameJa() + " · " + best.enchantNameJa() + " Lv." + best.enchantLevel();
            drawCenteredText(g, trim(bestSummary, wellW), cx, footY + 5, McUiPalette.DARK_GOLD, true);
        }
    }

    private void renderStageParticles(GuiGraphicsExtractor g, int sx, int sy) {
        int cx = stageX + stageW / 2 + sx;
        int cy = stageY + stageH / 2 + sy;
        boolean inReveal = juice.phase() == Phase.REVEAL;
        boolean multiReveal = juice.isMultiReveal();
        for (Particle p : juice.particles()) {
            int alpha = Math.round(p.alpha01() * 255f);
            if (alpha <= 10) {
                continue;
            }
            int px = cx + Math.round(p.x);
            int py = cy + Math.round(p.y);
            int sz = Math.max(1, Math.round(p.size));
            // Keep particles completely clear of reveal text bands for zero text occlusion
            if (inReveal) {
                if (multiReveal) {
                    if (py - sz <= stageY + 20 || py + sz >= stageY + stageH - 24) {
                        continue;
                    }
                } else {
                    if (py - sz <= stageY + 24 || py + sz >= stageY + 76) {
                        continue;
                    }
                }
            }
            int col = withAlpha(p.colorArgb, alpha);
            if (p.kind == ParticleKind.SPARKLE) {
                g.fill(px - sz, py, px + sz + 1, py + 1, col);
                g.fill(px, py - sz, px + 1, py + sz + 1, col);
            } else if (p.kind == ParticleKind.GOLD_MOTE) {
                int cw = Math.max(1, Math.round(sz * Math.abs((float) Math.cos(p.spin))));
                g.fill(px - cw, py - sz / 2, px + cw + 1, py + sz / 2 + 1, col);
            } else {
                g.fill(px - sz / 2, py - sz / 2, px + sz / 2 + 1, py + sz / 2 + 1, col);
            }
        }
    }

    private static void drawCenterPointers(
            GuiGraphicsExtractor g, int centerX, int reelY, int reelH, int goldArgb) {
        // Top downward pointer ▼
        g.fill(centerX - 4, reelY - 3, centerX + 5, reelY - 1, goldArgb);
        g.fill(centerX - 3, reelY - 1, centerX + 4, reelY + 1, goldArgb);
        g.fill(centerX - 2, reelY + 1, centerX + 3, reelY + 3, goldArgb);
        g.fill(centerX - 1, reelY + 3, centerX + 2, reelY + 5, goldArgb);

        // Bottom upward pointer ▲
        int bot = reelY + reelH;
        g.fill(centerX - 1, bot - 5, centerX + 2, bot - 3, goldArgb);
        g.fill(centerX - 2, bot - 3, centerX + 3, bot - 1, goldArgb);
        g.fill(centerX - 3, bot - 1, centerX + 4, bot + 1, goldArgb);
        g.fill(centerX - 4, bot + 1, centerX + 5, bot + 3, goldArgb);
    }

    // ======================== Tooltips ========================

    private void registerButtonHoverTips() {
        GachaSnapshot snap = snapshot;
        String selRarity = activeSelectedRarity();
        int held = snap.selectedTicketCount();
        boolean isGokujo = "GOKUJO".equalsIgnoreCase(selRarity);
        String unitCost = GachaSnapshot.formatYen(snap.ticketCostMinor(), snap.scale());

        if (buy1Btn != null) {
            hoverTips.add(
                    new HoverTip(
                            buy1Btn.getX(),
                            buy1Btn.getY(),
                            buy1Btn.getWidth(),
                            buy1Btn.getHeight(),
                            List.of(
                                    Component.literal("コモンチケット ×1 購入").withStyle(ChatFormatting.GOLD),
                                    Component.literal("価格: " + unitCost).withStyle(ChatFormatting.YELLOW),
                                    Component.literal("本日購入: " + snap.dailyBought() + " / " + snap.dailyCap())
                                            .withStyle(ChatFormatting.GRAY))));
        }
        if (buy5Btn != null) {
            int batch = buy5BatchCount(snap);
            List<Component> buy5Lines =
                    batch <= 0
                            ? List.of(
                                    Component.literal("コモンチケットまとめ買い").withStyle(ChatFormatting.GOLD),
                                    Component.literal("本日の購入上限に達しました").withStyle(ChatFormatting.RED),
                                    Component.literal("今日 " + snap.dailyBought() + " / " + snap.dailyCap())
                                            .withStyle(ChatFormatting.RED))
                            : List.of(
                                    Component.literal("コモンチケット ×" + batch + " まとめ買い")
                                            .withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    "価格: "
                                                            + GachaSnapshot.formatYen(
                                                                    snap.ticketCostMinor() * batch,
                                                                    snap.scale())
                                                            + (batch < 5 ? "（本日の残り購入枠）" : ""))
                                            .withStyle(ChatFormatting.YELLOW),
                                    Component.literal("今日 " + snap.dailyBought() + " / " + snap.dailyCap())
                                            .withStyle(ChatFormatting.GREEN));
            hoverTips.add(
                    new HoverTip(
                            buy5Btn.getX(),
                            buy5Btn.getY(),
                            buy5Btn.getWidth(),
                            buy5Btn.getHeight(),
                            buy5Lines));
        }
        if (claimBtn != null) {
            hoverTips.add(
                    new HoverTip(
                            claimBtn.getX(),
                            claimBtn.getY(),
                            claimBtn.getWidth(),
                            claimBtn.getHeight(),
                            List.of(
                                    Component.literal("未受取景品の回収").withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    snap.pendingCount() > 0
                                                            ? "未受取が " + snap.pendingCount() + " 件あります（クリックで受取）"
                                                            : "未受取の景品はありません")
                                            .withStyle(
                                                    snap.pendingCount() > 0
                                                            ? ChatFormatting.GREEN
                                                            : ChatFormatting.GRAY))));
        }
        if (resumeBtn != null) {
            hoverTips.add(
                    new HoverTip(
                            resumeBtn.getX(),
                            resumeBtn.getY(),
                            resumeBtn.getWidth(),
                            resumeBtn.getHeight(),
                            List.of(
                                    Component.literal("未確定ガチャの再開").withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    snap.hasResumeSession()
                                                            ? "進行中のガチャセッションを再開します"
                                                            : "再開可能なセッションはありません")
                                            .withStyle(
                                                    snap.hasResumeSession()
                                                            ? ChatFormatting.YELLOW
                                                            : ChatFormatting.GRAY))));
        }
        if (multiPullBtn != null) {
            List<Component> lines = new ArrayList<>();
            lines.add(
                    Component.literal(
                                    held >= 2
                                            ? "まとめて"
                                                    + Math.min(GachaSnapshot.MAX_BATCH_COUNT, held)
                                                    + "連開封"
                                            : "まとめて開封")
                            .withStyle(ChatFormatting.GOLD));
            if (isGokujo) {
                lines.add(Component.literal("極上チケットは1枚ずつ開封専用のため10連不可です").withStyle(ChatFormatting.RED));
            } else if (held < 2) {
                lines.add(Component.literal(held == 1 ? "2枚以上でまとめて開封できます（1枚はチケ1回）" : "選択中のチケットを所持していません").withStyle(ChatFormatting.RED));
            } else {
                int actual = Math.min(GachaSnapshot.MAX_BATCH_COUNT, held);
                lines.add(Component.literal("選択中のチケットを最大 " + actual + " 枚まとめて豪華開封！").withStyle(ChatFormatting.GREEN));
                lines.add(Component.literal("無料スピン当選時は +1 枠ボーナス表示").withStyle(ChatFormatting.AQUA));
            }
            hoverTips.add(
                    new HoverTip(
                            multiPullBtn.getX(),
                            multiPullBtn.getY(),
                            multiPullBtn.getWidth(),
                            multiPullBtn.getHeight(),
                            lines));
        }
        if (gachaTabBtn != null && gachaTabBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            gachaTabBtn.getX(),
                            gachaTabBtn.getY(),
                            gachaTabBtn.getWidth(),
                            gachaTabBtn.getHeight(),
                            List.of(
                                    Component.literal("ガチャ本体ビュー").withStyle(ChatFormatting.GOLD),
                                    Component.literal("抽選ステージと確定・再抽選ボタン").withStyle(ChatFormatting.GRAY))));
        }
        if (dropPityTabBtn != null && dropPityTabBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            dropPityTabBtn.getX(),
                            dropPityTabBtn.getY(),
                            dropPityTabBtn.getWidth(),
                            dropPityTabBtn.getHeight(),
                            List.of(
                                    Component.literal("入手天井ビュー（5経路）").withStyle(ChatFormatting.GOLD),
                                    Component.literal(
                                                    snap.dropPityEnabled()
                                                            ? "宝箱10/シルク10/釣り12〜50/イカれ10/スロット35"
                                                            : "現在、入手天井機能は無効化されています")
                                            .withStyle(
                                                    snap.dropPityEnabled()
                                                            ? ChatFormatting.GRAY
                                                            : ChatFormatting.YELLOW))));
        }
        if (confirmSessionBtn != null && confirmSessionBtn.visible) {
            hoverTips.add(
                    new HoverTip(
                            confirmSessionBtn.getX(),
                            confirmSessionBtn.getY(),
                            confirmSessionBtn.getWidth(),
                            confirmSessionBtn.getHeight(),
                            List.of(
                                    Component.literal("この結果で確定して受取").withStyle(ChatFormatting.GOLD),
                                    Component.literal("未確定セッションを明示確定します（再抽選は確定前に）")
                                            .withStyle(ChatFormatting.GRAY))));
        }
        if (snap.canReroll()) {
            addRerollTip(rerollItemBtn, "品目のみ再抽選", snap.rerollItemCostMinor(), snap);
            addRerollTip(rerollEnchantBtn, "エンチャント種別のみ再抽選", snap.rerollEnchantCostMinor(), snap);
            addRerollTip(rerollLevelBtn, "エンチャントレベルのみ再抽選", snap.rerollLevelCostMinor(), snap);
            addRerollTip(rerollFullBtn, "品目・エンチャント・Lvを全部再抽選", snap.rerollFullCostMinor(), snap);
        }
    }

    private void addRerollTip(Button btn, String title, long costMinor, GachaSnapshot snap) {
        if (btn == null || !btn.visible || costMinor < 0L) {
            return;
        }
        String fee =
                costMinor == 0L ? "無料" : GachaSnapshot.formatYen(costMinor, snap.scale());
        hoverTips.add(
                new HoverTip(
                        btn.getX(),
                        btn.getY(),
                        btn.getWidth(),
                        btn.getHeight(),
                        List.of(
                                Component.literal(title).withStyle(ChatFormatting.GOLD),
                                Component.literal("費用: " + fee).withStyle(ChatFormatting.YELLOW))));
    }

    private List<Component> buildTicketTooltip(TicketStock t, boolean selected) {
        List<Component> lines = new ArrayList<>();
        lines.add(
                Component.literal(t.labelJa() + "チケット [" + t.rarity() + "]")
                        .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        lines.add(
                Component.literal("所持数: " + t.count() + " 枚")
                        .withStyle(t.count() > 0 ? ChatFormatting.GREEN : ChatFormatting.GRAY));
        lines.add(
                Component.literal(GachaSnapshot.rarityBandHintJa(t.rarity()))
                        .withStyle(ChatFormatting.AQUA));
        lines.add(
                Component.literal(selected ? "現在選択中" : "クリックしてこのレアを選択")
                        .withStyle(selected ? ChatFormatting.YELLOW : ChatFormatting.GRAY));
        return lines;
    }

    private List<Component> buildOutcomeTooltip(PullOutcome o) {
        List<Component> lines = new ArrayList<>();
        ItemStack icon = resolveItemStack(o.material(), 1);
        String name = !o.itemNameJa().isEmpty() ? o.itemNameJa() : icon.getHoverName().getString();
        lines.add(Component.literal(name).withStyle(tierChatColor(o.tier()), ChatFormatting.BOLD));
        lines.add(
                Component.literal(
                                "ランク: [" + o.tier() + "] " + GachaSnapshot.tierLabelJa(o.tier()))
                        .withStyle(tierChatColor(o.tier())));
        if (o.gokujoWin()) {
            lines.add(
                    Component.literal("★ 極上当選: " + o.gokujoPrizeName())
                            .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        } else if (o.enchantLevel() > 0) {
            lines.add(
                    Component.literal("エンチャント: " + o.enchantNameJa() + " Lv." + o.enchantLevel())
                            .withStyle(ChatFormatting.AQUA));
        }
        if (!o.ticketRarity().isEmpty()) {
            lines.add(Component.literal("開封チケット: " + o.ticketRarity()).withStyle(ChatFormatting.GRAY));
        }
        if (o.pity()) {
            lines.add(Component.literal("✦ 天井発動（上振れ確定）").withStyle(ChatFormatting.GOLD));
        }
        if (o.freeSpin()) {
            lines.add(Component.literal("✦ 無料スピン追加報酬！").withStyle(ChatFormatting.GREEN));
        }
        return lines;
    }

    // ======================== Input & Lifecycle ========================

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            for (int i = clickBoxes.size() - 1; i >= 0; i--) {
                ClickBox box = clickBoxes.get(i);
                if (box.contains(mx, my)) {
                    box.action().run();
                    return true;
                }
            }
        }
        return false;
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
        if (key == GLFW.GLFW_KEY_F8) {
            playUiSound("minecraft:ui.button.click", 0.45f, 1.10f);
            GachaNetworking.classic();
            return true;
        }
        if (key == GLFW.GLFW_KEY_SPACE
                || key == GLFW.GLFW_KEY_ENTER
                || key == GLFW.GLFW_KEY_KP_ENTER) {
            if (juice.isAnimating()) {
                juice.skipAnimation();
                playUiSound("minecraft:ui.button.click", 0.50f, 1.40f);
                return true;
            }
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
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            GachaNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== clientBot Visual QA Test Hooks ========================

    public void selectRarityForTest(String rarity) {
        if (rarity == null || rarity.isBlank()) {
            return;
        }
        String norm = rarity.trim().toUpperCase(Locale.ROOT);
        if (juice.phase() == Phase.REVEAL) {
            juice.clearToIdle();
        }
        GachaNetworking.selectRarity(norm);
        if (snapshot != null) {
            snapshot =
                    new GachaSnapshot(
                            snapshot.open(),
                            snapshot.seq(),
                            snapshot.eventId(),
                            snapshot.balanceMinor(),
                            snapshot.scale(),
                            snapshot.pullCostMinor(),
                            snapshot.ticketCostMinor(),
                            snapshot.pityCount(),
                            snapshot.pityThreshold(),
                            snapshot.dailyBought(),
                            snapshot.dailyCap(),
                            snapshot.pendingCount(),
                            snapshot.hasResumeSession(),
                            snapshot.inFlight(),
                            snapshot.tickets(),
                            norm,
                            snapshot.animPhase(),
                            snapshot.showcaseTier(),
                            snapshot.fakeoutUpgrade(),
                            snapshot.pityTriggered(),
                            snapshot.freeSpinTriggered(),
                            snapshot.reelStripMaterials(),
                            snapshot.outcomes(),
                            snapshot.canReroll(),
                            snapshot.rerollItemCostMinor(),
                            snapshot.rerollEnchantCostMinor(),
                            snapshot.rerollLevelCostMinor(),
                            snapshot.notice(),
                            snapshot.upsidePityInclusive(),
                            snapshot.dropPitiesPresent(),
                            snapshot.dropPityEnabled(),
                            snapshot.dropPities(),
                            snapshot.connectionEpoch(),
                            snapshot.screenGen(),
                            snapshot.lastAckRequestId(),
                            snapshot.lastAckStatus(),
                            snapshot.activeSessionId(),
                            snapshot.activeSessionVersion(),
                            snapshot.rerollFullCostMinor());
            syncWidgets();
        }
    }

    public void triggerDemoSingleRevealForTest(String tier, boolean fakeout) {
        String normTier = (tier == null || tier.isBlank()) ? "LEGENDARY" : tier.trim().toUpperCase(Locale.ROOT);
        boolean isGokujo = "GOKUJO".equals(normTier);
        PullOutcome demo =
                isGokujo
                        ? new PullOutcome(
                                "NETHER_STAR", "ネザースター", "", 0, "GOKUJO", "GOKUJO", false, false, true, "極上限定グッズ")
                        : new PullOutcome(
                                "MYTHIC".equals(normTier) ? "NETHERITE_SWORD" : "DIAMOND_SWORD",
                                "MYTHIC".equals(normTier) ? "ネザライトの剣" : "ダイヤモンドの剣",
                                "ダメージ増加",
                                "MYTHIC".equals(normTier) ? 1850 : ("LEGENDARY".equals(normTier) ? 1280 : 240),
                                normTier,
                                normTier,
                                "LEGENDARY".equals(normTier) || "MYTHIC".equals(normTier),
                                "MYTHIC".equals(normTier),
                                false,
                                "");
        demoNoticeOverride = "★ " + GachaSnapshot.tierLabelJa(normTier) + " 昇格確定！ ★";
        dropPityTabSelected = false;
        juice.triggerDemo(normTier, fakeout, List.of(), List.of(demo), true);
        syncWidgets();
    }

    public void triggerDemoMultiRevealForTest() {
        List<PullOutcome> demoList =
                List.of(
                        new PullOutcome("IRON_SWORD", "鉄の剣", "ダメージ増加", 42, "COMMON", "EPIC", false, false, false, ""),
                        new PullOutcome("BOW", "弓", "射撃ダメージ増加", 98, "UNCOMMON", "EPIC", false, false, false, ""),
                        new PullOutcome("DIAMOND_PICKAXE", "ダイヤのツルハシ", "効率強化", 145, "RARE", "EPIC", false, false, false, ""),
                        new PullOutcome("TRIDENT", "トライデント", "忠誠", 210, "EPIC", "EPIC", false, false, false, ""),
                        new PullOutcome("DIAMOND_CHESTPLATE", "ダイヤのチェストプレート", "ダメージ軽減", 78, "UNCOMMON", "EPIC", false, false, false, ""),
                        new PullOutcome("NETHERITE_AXE", "ネザライトの斧", "効率強化", 260, "EPIC", "EPIC", false, false, false, ""),
                        new PullOutcome("CROSSBOW", "クロスボウ", "高速装填", 120, "RARE", "EPIC", false, false, false, ""),
                        new PullOutcome("NETHERITE_SWORD", "ネザライトの剣", "ダメージ増加", 1580, "MYTHIC", "LEGENDARY", true, false, false, ""),
                        new PullOutcome("MACE", "メイス", "重撃", 720, "LEGENDARY", "LEGENDARY", false, false, false, ""),
                        new PullOutcome("ELYTRA", "エリトラ", "耐久力", 180, "RARE", "EPIC", false, false, false, ""),
                        new PullOutcome("TOTEM_OF_UNDYING", "不死のトーテム", "幸運", 880, "LEGENDARY", "LEGENDARY", false, true, false, ""));
        demoNoticeOverride = "★ 10連+無料1枠 開封完了！ホバーで詳細";
        dropPityTabSelected = false;
        juice.triggerDemo("MYTHIC", true, List.of(), demoList, true);
        syncWidgets();
    }

    /** Logical (GUI-scaled) screen width for bot dimension assertions. */
    public int logicalWidthForTest() {
        return width;
    }

    public int logicalHeightForTest() {
        return height;
    }

    /** Current B-248 layout record for bot/geometry assertions (null before first init). */
    public Layout layoutForTest() {
        return layout;
    }

    /** Switches to the B-248 drop-pity tab (demo/visual-QA hook; no server traffic). */
    public void showDropPityTabForTest() {
        dropPityTabSelected = true;
        demoNoticeOverride = "";
        juice.clearToIdle();
        syncWidgets();
    }

    /**
     * Demo-only drop-pity view hook (DEMO_VISUAL_ONLY): injects five present rows into the local
     * snapshot copy so the narrow-layout shot can render the tab. Never used for live values.
     */
    public void triggerDemoDropPityForTest() {
        if (snapshot == null) {
            snapshot = GachaSnapshot.EMPTY;
        }
        snapshot =
                snapshot.withDropPities(
                        true,
                        true,
                        List.of(
                                new GachaSnapshot.DropPity("CHEST", 7, 10),
                                new GachaSnapshot.DropPity("SILK", 3, 10),
                                new GachaSnapshot.DropPity("FISHING", 21, 24),
                                new GachaSnapshot.DropPity("CRAZY_MOB", 9, 10),
                                new GachaSnapshot.DropPity("SLOT", 34, 35)));
        dropPityTabSelected = true;
        demoNoticeOverride = "";
        juice.clearToIdle();
        demoNoticeOverride = "★ 入手天井デモ表示（DEMO_VISUAL_ONLY）";
        if (layout != null && !layout.tabPresent()) {
            rebuildWidgets();
            return;
        }
        syncWidgets();
    }

    // ======================== Utilities ========================

    private static int buy5BatchCount(GachaSnapshot snap) {
        if (snap == null) {
            return 5;
        }
        if (snap.dailyCap() <= 0) {
            return 5;
        }
        int remaining = Math.max(0, snap.dailyCap() - snap.dailyBought());
        return Math.min(5, remaining);
    }

    private String activeSelectedRarity() {
        if (snapshot != null && !snapshot.selectedRarity().isEmpty()) {
            return snapshot.selectedRarity();
        }
        return "COMMON";
    }

    private static List<TicketStock> effectiveTickets(GachaSnapshot snap) {
        if (snap != null && !snap.tickets().isEmpty()) {
            return snap.tickets();
        }
        return List.of(
                new TicketStock("DIRT", "ダート", 0, 0x8B7355),
                new TicketStock("POTETO", "ポテト", 0, 0xE8C84A),
                new TicketStock("COMMON", "コモン", 0, 0xB8C0CC),
                new TicketStock("UNCOMMON", "アンコモン", 0, 0x55FF55),
                new TicketStock("RARE", "レア", 0, 0x55FFFF),
                new TicketStock("EPIC", "エピック", 0, 0xE066FF),
                new TicketStock("ULTIMATE", "アルティメット", 0, 0xAA44FF),
                new TicketStock("LEGENDARY", "レジェンダリー", 0, 0xFFAA00),
                new TicketStock("GODLIKE", "ゴッド", 0, 0x00D4D4),
                new TicketStock("MORIMORI", "かんたもりもり", 0, 0x32CD32),
                new TicketStock("GOKUJO", "極上", 0, 0xFF4455));
    }

    private static ItemStack ticketPedestalIcon(String rarity) {
        String norm = rarity == null ? "COMMON" : rarity.trim().toUpperCase(Locale.ROOT);
        Item item =
                switch (norm) {
                    case "GOKUJO" -> Items.NETHER_STAR;
                    case "MORIMORI" -> Items.ENCHANTED_GOLDEN_APPLE;
                    case "GODLIKE" -> Items.HEART_OF_THE_SEA;
                    case "LEGENDARY" -> Items.TOTEM_OF_UNDYING;
                    case "ULTIMATE" -> Items.DRAGON_BREATH;
                    case "EPIC" -> Items.AMETHYST_SHARD;
                    case "RARE" -> Items.DIAMOND;
                    case "UNCOMMON" -> Items.EMERALD;
                    case "POTETO" -> Items.BAKED_POTATO;
                    case "DIRT" -> Items.DIRT;
                    default -> Items.PAPER;
                };
        ItemStack stack = new ItemStack(item);
        if ("GOKUJO".equals(norm) || "GODLIKE".equals(norm) || "EPIC".equals(norm) || "ULTIMATE".equals(norm)) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        return stack;
    }

    private static ItemStack resolveItemStack(String material, int amount) {
        int safeAmt = Math.max(1, Math.min(64, amount));
        if (material == null || material.isBlank()) {
            return new ItemStack(Items.PAPER, safeAmt);
        }
        String norm = material.trim().toLowerCase(Locale.ROOT);
        Identifier id = norm.contains(":") ? Identifier.tryParse(norm) : Identifier.tryBuild("minecraft", norm);
        if (id == null) {
            return new ItemStack(Items.PAPER, safeAmt);
        }
        Item item = BuiltInRegistries.ITEM.getOptional(id).orElse(Items.PAPER);
        if (item == Items.AIR) {
            item = Items.PAPER;
        }
        return new ItemStack(item, safeAmt);
    }

    private static ChatFormatting tierChatColor(String tier) {
        if (tier == null) {
            return ChatFormatting.GRAY;
        }
        return switch (tier.trim().toUpperCase(Locale.ROOT)) {
            case "GOKUJO" -> ChatFormatting.RED;
            case "MYTHIC" -> ChatFormatting.LIGHT_PURPLE;
            case "LEGENDARY" -> ChatFormatting.GOLD;
            case "EPIC" -> ChatFormatting.DARK_PURPLE;
            case "RARE" -> ChatFormatting.AQUA;
            case "UNCOMMON" -> ChatFormatting.GREEN;
            default -> ChatFormatting.GRAY;
        };
    }

    private void drawCenteredText(
            GuiGraphicsExtractor g, String text, int centerX, int y, int argb, boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int textW = font.width(text);
        int cx = clampedStageCenterX(centerX, textW);
        g.text(font, text, cx - textW / 2, y, argb, shadow);
    }

    /** Stage-local centered-text clamp (design: cx into S_safe by half text width). */
    private int clampedStageCenterX(int rawCx, int textW) {
        if (layout == null || stageW <= 0) {
            return rawCx;
        }
        return GachaLayoutMath.clampCenterX(layout, rawCx, textW);
    }

    private void drawCenteredScaledText(
            GuiGraphicsExtractor g,
            String text,
            int centerX,
            int y,
            float scale,
            int argb,
            boolean shadow) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int scaledW = Math.round(font.width(text) * scale);
        int cx = clampedStageCenterX(centerX, scaledW);
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(cx - scaledW * 0.5f, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, argb, shadow);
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

    private String trim(String text, int maxWidth) {
        if (text == null || maxWidth <= 4) {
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

    private void playUiSound(String soundId, float volume, float pitch) {
        if (minecraft == null || minecraft.getSoundManager() == null || soundId == null || soundId.isBlank()) {
            return;
        }
        Identifier id = Identifier.tryParse(soundId);
        if (id == null) {
            return;
        }
        SoundEvent ev = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(null);
        if (ev != null) {
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(ev, pitch, volume));
        }
    }

    private static int withAlpha(int argb, int alpha) {
        return ((Math.max(0, Math.min(255, alpha))) << 24) | (argb & 0x00FFFFFF);
    }

    private static int brightenForDark(int argb) {
        int r = Math.min(255, ((argb >>> 16) & 0xFF) + 45);
        int g = Math.min(255, ((argb >>> 8) & 0xFF) + 45);
        int b = Math.min(255, (argb & 0xFF) + 45);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int blendArgb(int a, int b, float t) {
        float u = Math.max(0f, Math.min(1f, t));
        int ar = (a >>> 16) & 0xFF;
        int ag = (a >>> 8) & 0xFF;
        int ab = a & 0xFF;
        int br = (b >>> 16) & 0xFF;
        int bg = (b >>> 8) & 0xFF;
        int bb = b & 0xFF;
        int rr = Math.round(ar + (br - ar) * u);
        int rg = Math.round(ag + (bg - ag) * u);
        int rb = Math.round(ab + (bb - ab) * u);
        return 0xFF000000 | (rr << 16) | (rg << 8) | rb;
    }
}

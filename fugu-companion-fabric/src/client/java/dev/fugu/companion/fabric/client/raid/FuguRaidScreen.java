package dev.fugu.companion.fabric.client.raid;

import dev.fugu.companion.client.raid.RaidCodexCatalog;
import dev.fugu.companion.client.raid.RaidCodexCatalog.Category;
import dev.fugu.companion.client.raid.RaidCodexCatalog.CodexEntry;
import dev.fugu.companion.client.raid.RaidUiClientState;
import dev.fugu.companion.client.raid.RaidUiLayoutMath;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.AdminTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.CodexTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.Layout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.LeftDockLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.PartyTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.Rect;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.SortieTabLayout;
import dev.fugu.companion.client.raid.RaidUiLayoutMath.StatsTabLayout;
import dev.fugu.companion.client.raid.RaidUiSnapshot;
import dev.fugu.companion.client.raid.RaidUiSnapshot.IncomingInviteInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.OnlineCandidateInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PartyMemberInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PersonalStats;
import dev.fugu.companion.client.raid.RaidUiSnapshot.RankingRow;
import dev.fugu.companion.client.raid.RaidTierDisplayLines;
import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.raid.RaidUiViewHelpers;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C {@code /menu}-faithful two-container stone &amp; spruce-wood Companion UI for Fugu Raid
 * ({@code 442x256} logical px: slim left dock + 4/5-tab right tray).
 */
public final class FuguRaidScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final int CANDIDATES_PER_PAGE = 4;
    private static final int VISIBLE_PARTY_ROWS = 4;
    private static final int VISIBLE_INVITE_ROWS = 4;
    private static final int VISIBLE_RANKING_ROWS = 5;
    private static final int ACCENT_RAID_WOOD = 0xFF3E618C;
    private static final int ACCENT_ADMIN_RED = 0xFF8C2D38;
    private static final int SORTIE_READY_GREEN = 0xFF0E4422;

    private static final ItemStack LODESTONE_ICON = new ItemStack(Items.LODESTONE);
    private static final ItemStack TIER1_ICON = new ItemStack(Items.IRON_SWORD);
    private static final ItemStack TIER2_ICON = new ItemStack(Items.ENCHANTED_BOOK);
    private static final ItemStack TIER3_ICON = new ItemStack(Items.NETHERITE_INGOT);
    private static final ItemStack TIER4_ICON = new ItemStack(Items.NETHER_STAR);

    private record ClickBox(Rect rect, Runnable action) {}

    private record HoverTip(Rect rect, List<Component> lines) {}

    private final Screen parent;
    private final Map<String, ItemStack> codexItemCache = new HashMap<>();
    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final List<HoverTip> hoverTips = new ArrayList<>();
    private final RaidUiViewHelpers.StickyNotice stickyNotice = new RaidUiViewHelpers.StickyNotice();

    private RaidUiSnapshot snapshot;
    private Layout layout;
    private int activeTab;
    private int rankingMode;
    private int codexFilter;
    private int codexSelectedIndex;
    private int candidatePage;
    private boolean lastKnownAdmin;
    private boolean serverClosed;
    private boolean closeNotified;
    private boolean renderWarned;

    // Top-left back & creative tabs
    private StoneActionButton backToMenuBtn;
    private final List<McCreativeTabButton> tabButtons = new ArrayList<>();

    // Left dock controls
    private McLightDisabledButton runQuickActionBtn;
    private McLightDisabledButton exchangeBtn;
    private McLightDisabledButton classicBtn;
    private McLightDisabledButton refreshBtn;

    // Tab 0 (Sortie)
    private StoneActionButton startBtn;

    // Tab 1 (Party)
    private McLightDisabledButton createLeaveBtn;
    private McLightDisabledButton readyBtn;
    private McLightDisabledButton candPrevBtn;
    private McLightDisabledButton candNextBtn;

    // Tab 2 (Stats & Top5)
    private final List<StoneToggleButton> rankingModeBtns = new ArrayList<>();

    // Tab 3 (Codex)
    private final List<StoneToggleButton> codexFilterBtns = new ArrayList<>();

    // Tab 4 (OP Admin)
    private EditBox argInputBox;
    private McLightDisabledButton opEndBtn;
    private McLightDisabledButton opRebuildBtn;
    private McLightDisabledButton opResetCdBtn;
    private McLightDisabledButton opGiveSamplesBtn;
    private McLightDisabledButton opRefreshBtn;

    public FuguRaidScreen(Screen parent) {
        super(Component.literal("ふぐレイド"));
        this.parent = parent;
        this.snapshot = RaidUiClientState.get().latest();
        this.stickyNotice.onSnapshot(
                this.snapshot.notice(), this.snapshot.noticeTone(), System.currentTimeMillis());
        this.lastKnownAdmin = this.snapshot.isAdmin();
        int initTab = this.snapshot.initialTab();
        if (initTab >= 0 && initTab < this.snapshot.visibleTabCount()) {
            this.activeTab = initTab;
        } else {
            this.activeTab = 0;
        }
    }

    public int activeTab() {
        return activeTab;
    }

    public void selectTab(int tab) {
        int maxTab = Math.max(0, currentSnapshot().visibleTabCount() - 1);
        activeTab = Math.max(0, Math.min(maxTab, tab));
        syncWidgets();
    }

    public RaidUiSnapshot snapshot() {
        return currentSnapshot();
    }

    public Layout layout() {
        return layout;
    }

    public void selectCodexIndex(int index) {
        List<CodexEntry> entries = RaidCodexCatalog.byFilter(codexFilter);
        if (entries.isEmpty()) {
            codexSelectedIndex = 0;
            return;
        }
        codexSelectedIndex = Math.max(0, Math.min(entries.size() - 1, index));
    }

    public void selectRankingMode(int mode) {
        rankingMode = Math.max(0, Math.min(2, mode));
    }

    /**
     * Pure lock policy in a static nested class so headless tests never initialize
     * {@code FuguRaidScreen} itself (whose static {@code ItemStack} fields need the
     * Minecraft registries; JLS 12.4.1). Only {@code inRaidWorld} (this player inside the
     * raid space) locks the return; a non-empty {@code activeRunId} merely means some
     * run is active elsewhere and lobby players may still open the menu (途中参加).
     */
    public static final class LockPolicy {
        private LockPolicy() {}

        public static boolean isBackToMenuAllowed(RaidUiSnapshot snap) {
            return snap == null || !snap.inRaidWorld();
        }
    }

    public static boolean isBackToMenuAllowed(RaidUiSnapshot snap) {
        return LockPolicy.isBackToMenuAllowed(snap);
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return isBackToMenuAllowed(currentSnapshot()) && !HubMenuReturnGuard.isRaidLocked();
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu() ? "" : HubMenuReturnGuard.RAID_LOCK_REASON;
    }

    public void triggerBackToMenu() {
        HubBackButtons.triggerReturn(
                this,
                "raid_ui",
                this::fuguCanReturnToMenu,
                () -> {
                    playClickSound(1.1f);
                    notifyServerCloseOnce();
                });
    }

    public void markServerClosed() {
        this.serverClosed = true;
        this.closeNotified = true;
    }

    public void onSnapshotUpdated(RaidUiSnapshot updated) {
        if (updated == null) {
            return;
        }
        boolean adminChanged = updated.isAdmin() != this.lastKnownAdmin;
        this.snapshot = updated;
        this.stickyNotice.onSnapshot(
                updated.notice(), updated.noticeTone(), System.currentTimeMillis());
        this.lastKnownAdmin = updated.isAdmin();
        int initTab = updated.initialTab();
        if (initTab >= 0 && initTab < updated.visibleTabCount()) {
            this.activeTab = initTab;
        } else {
            this.activeTab = Math.max(0, Math.min(updated.visibleTabCount() - 1, this.activeTab));
        }
        int totalPages =
                Math.max(
                        1,
                        (updated.onlineCandidates().size() + CANDIDATES_PER_PAGE - 1)
                                / CANDIDATES_PER_PAGE);
        this.candidatePage = Math.max(0, Math.min(totalPages - 1, this.candidatePage));
        if (adminChanged && this.minecraft != null) {
            rebuildWidgets();
        } else {
            syncWidgets();
        }
    }

    @Override
    protected void init() {
        super.init();
        RaidUiSnapshot snap = currentSnapshot();
        lastKnownAdmin = snap.isAdmin();
        activeTab = Math.max(0, Math.min(snap.visibleTabCount() - 1, activeTab));
        String prevAdminArg = argInputBox != null ? argInputBox.getValue() : "";

        layout = RaidUiLayoutMath.compute(width, height, snap.isAdmin());
        tabButtons.clear();
        rankingModeBtns.clear();
        codexFilterBtns.clear();
        argInputBox = null;
        opEndBtn = null;
        opRebuildBtn = null;
        opResetCdBtn = null;
        opGiveSamplesBtn = null;
        opRefreshBtn = null;

        LeftDockLayout left = layout.left();
        backToMenuBtn =
                addRenderableWidget(
                        new StoneActionButton(
                                left.backToMenuBtn(),
                                "← メニュー",
                                McUiPalette.TEXT_PRIMARY,
                                McUiPalette.ACCENT_NONE,
                                b -> triggerBackToMenu()));

        String[] tabLabels = snap.isAdmin()
                ? new String[] {"出撃", "パーティ", "戦績", "図鑑", "OP管理"}
                : new String[] {"出撃", "パーティ", "戦績", "図鑑"};
        for (int i = 0; i < tabLabels.length; i++) {
            int idx = i;
            Rect tr = layout.tabRect(i);
            tabButtons.add(
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    tr.x(),
                                    tr.y(),
                                    tr.width(),
                                    tr.height(),
                                    Component.literal(tabLabels[i]),
                                    b -> {
                                        playClickSound(1.2f);
                                        selectTab(idx);
                                    },
                                    () -> activeTab == idx)));
        }

        // Left dock buttons
        runQuickActionBtn =
                makeLightBtn(
                        left.runQuickActionBtn(),
                        "待機なし",
                        b -> {
                            RaidUiSnapshot cur = currentSnapshot();
                            playClickSound(1.2f);
                            if (cur.canJoinActiveRun()) {
                                RaidUiNetworking.joinRun();
                            } else if (cur.canCancelWait()) {
                                RaidUiNetworking.cancelWait();
                            }
                        });
        exchangeBtn =
                makeLightBtn(
                        left.exchangeBtn(),
                        "一括換金",
                        b -> {
                            playClickSound(1.3f);
                            RaidUiNetworking.sellArtifacts();
                        });
        classicBtn =
                makeLightBtn(
                        left.classicBtn(),
                        "旧GUI",
                        b -> {
                            playClickSound(1.1f);
                            RaidUiNetworking.openClassic();
                        });
        refreshBtn =
                makeLightBtn(
                        left.refreshBtn(),
                        "更新",
                        b -> {
                            playClickSound(1.25f);
                            RaidUiNetworking.refresh();
                        });

        // Tab 0 (Sortie)
        SortieTabLayout sortie = layout.sortie();
        startBtn =
                addRenderableWidget(
                        new StoneActionButton(
                                sortie.startBtn(),
                                "ソロ出撃",
                                McUiPalette.INK_GREEN,
                                McUiPalette.BAR_GOOD,
                                b -> {
                                    playClickSound(1.3f);
                                    RaidUiNetworking.startRun();
                                }));

        // Tab 1 (Party)
        PartyTabLayout party = layout.party();
        createLeaveBtn =
                makeLightBtn(
                        party.createLeaveBtn(),
                        "作成",
                        b -> {
                            playClickSound(1.2f);
                            if (currentSnapshot().inParty()) {
                                RaidUiNetworking.partyLeave();
                            } else {
                                RaidUiNetworking.partyCreate();
                            }
                        });
        readyBtn =
                makeLightBtn(
                        party.readyBtn(),
                        "準備完了",
                        b -> {
                            playClickSound(1.25f);
                            RaidUiNetworking.partyReady();
                        });
        candPrevBtn =
                makeLightBtn(
                        party.candPrevBtn(),
                        "< 前",
                        b -> {
                            playClickSound(1.15f);
                            candidatePage = Math.max(0, candidatePage - 1);
                            syncWidgets();
                        });
        candNextBtn =
                makeLightBtn(
                        party.candNextBtn(),
                        "次 >",
                        b -> {
                            playClickSound(1.15f);
                            candidatePage++;
                            syncWidgets();
                        });

        // Tab 2 (Stats & Top5)
        StatsTabLayout stats = layout.stats();
        String[] rankLabels = {"脱出数", "最高1周", "ボス討伐"};
        for (int i = 0; i < Math.min(rankLabels.length, stats.rankingTabBtns().size()); i++) {
            int idx = i;
            Rect r = stats.rankingTabBtns().get(i);
            rankingModeBtns.add(
                    addRenderableWidget(
                            new StoneToggleButton(
                                    r,
                                    rankLabels[i],
                                    () -> rankingMode == idx,
                                    b -> {
                                        playClickSound(1.2f);
                                        selectRankingMode(idx);
                                    })));
        }

        // Tab 3 (Codex)
        CodexTabLayout codex = layout.codex();
        String[] filterLabels = {"全31種", "お宝(25)", "戦術・鍵(6)"};
        for (int i = 0; i < Math.min(filterLabels.length, codex.filterBtns().size()); i++) {
            int idx = i;
            Rect r = codex.filterBtns().get(i);
            codexFilterBtns.add(
                    addRenderableWidget(
                            new StoneToggleButton(
                                    r,
                                    filterLabels[i],
                                    () -> codexFilter == idx,
                                    b -> {
                                        playClickSound(1.2f);
                                        codexFilter = idx;
                                        codexSelectedIndex = 0;
                                    })));
        }

        // Tab 4 (OP Admin - created ONLY when snapshot.isAdmin())
        if (snap.isAdmin()) {
            AdminTabLayout admin = layout.admin();
            Rect inputRect = admin.argInputBox();
            argInputBox =
                    new EditBox(
                            font,
                            inputRect.x(),
                            inputRect.y(),
                            inputRect.width(),
                            inputRect.height(),
                            Component.literal("シード値 or プレイヤー名"));
            argInputBox.setMaxLength(64);
            argInputBox.setHint(
                    Component.literal("シード値 or プレイヤー名").withStyle(ChatFormatting.GRAY));
            argInputBox.setValue(prevAdminArg);
            addRenderableWidget(argInputBox);

            opEndBtn =
                    makeLightBtn(
                            admin.endRunBtn(),
                            "強制終了",
                            b -> {
                                playClickSound(1.1f);
                                RaidUiNetworking.opEnd();
                            });
            opRebuildBtn =
                    makeLightBtn(
                            admin.rebuildBtn(),
                            "マップ再生成",
                            b -> {
                                playClickSound(1.2f);
                                RaidUiNetworking.opRebuild(readAdminArg());
                            });
            opResetCdBtn =
                    makeLightBtn(
                            admin.resetCdBtn(),
                            "CDリセット",
                            b -> {
                                playClickSound(1.2f);
                                RaidUiNetworking.opResetCooldown(readAdminArg());
                            });
            opGiveSamplesBtn =
                    makeLightBtn(
                            admin.giveSamplesBtn(),
                            "サンプル付与",
                            b -> {
                                playClickSound(1.3f);
                                RaidUiNetworking.opGiveSamples();
                            });
            opRefreshBtn =
                    makeLightBtn(
                            admin.refreshAdminBtn(),
                            "最新化",
                            b -> {
                                playClickSound(1.25f);
                                RaidUiNetworking.refresh();
                            });
        }

        syncWidgets();
    }

    private McLightDisabledButton makeLightBtn(Rect r, String label, Button.OnPress onPress) {
        return addRenderableWidget(
                new McLightDisabledButton(
                        r.x(), r.y(), r.width(), r.height(), Component.literal(label), onPress));
    }

    private void syncWidgets() {
        RaidUiSnapshot snap = currentSnapshot();
        activeTab = Math.max(0, Math.min(snap.visibleTabCount() - 1, activeTab));

        if (backToMenuBtn != null) {
            boolean locked = !fuguCanReturnToMenu();
            backToMenuBtn.active = !locked;
            backToMenuBtn.setTooltip(
                    locked ? HubBackButtons.buildTooltip(this, null) : null);
        }

        if (runQuickActionBtn != null) {
            if (snap.canJoinActiveRun()) {
                runQuickActionBtn.active = !snap.inRaidWorld();
                runQuickActionBtn.setMessage(Component.literal("途中参加"));
            } else if (snap.canCancelWait()) {
                runQuickActionBtn.active = true;
                runQuickActionBtn.setMessage(Component.literal("待機中止"));
            } else {
                runQuickActionBtn.active = false;
                runQuickActionBtn.setMessage(
                        Component.literal(snap.runBusy() ? "稼働中" : "待機なし"));
            }
        }
        if (exchangeBtn != null) {
            boolean canSell =
                    snap.carriedArtifactCount() > 0
                            && !snap.exchangeInFlight()
                            && !snap.inRaidWorld();
            exchangeBtn.active = canSell;
            exchangeBtn.setMessage(
                    Component.literal(snap.exchangeInFlight() ? "換金中…" : "一括換金"));
        }
        if (classicBtn != null) {
            classicBtn.active = !snap.inRaidWorld();
        }

        boolean inSortie = activeTab == 0;
        if (startBtn != null) {
            startBtn.visible = inSortie;
            TierInfo sel = snap.selectedTierInfo();
            boolean canStart = false;
            String startLabel;
            if (snap.inRaidWorld()) {
                startLabel = "レイド中は出撃不可";
            } else if (snap.runBusy()) {
                startLabel = "他レイド稼働中";
            } else if (sel == null) {
                startLabel = "Tier 情報なし";
            } else if (sel.cooldownRemainingSec() > 0L) {
                startLabel = "CD残り " + formatMmSs((int) sel.cooldownRemainingSec());
            } else if (snap.inParty() && !snap.isPartyLeader()) {
                startLabel = "リーダーのみ出撃可";
            } else if (snap.inParty() && !snap.partyAllReady()) {
                startLabel = "全員Readyで出撃可";
            } else {
                canStart = true;
                startLabel = (snap.inParty() ? "パーティ出撃: " : "ソロ出撃: ") + sel.displayName();
            }
            startBtn.active = inSortie && canStart;
            startBtn.setMessage(Component.literal(startLabel));
        }

        boolean inPartyTab = activeTab == 1;
        if (createLeaveBtn != null) {
            createLeaveBtn.visible = inPartyTab;
            createLeaveBtn.active = inPartyTab && !snap.inRaidWorld();
            createLeaveBtn.setMessage(Component.literal(snap.inParty() ? "離脱" : "作成"));
        }
        if (readyBtn != null) {
            readyBtn.visible = inPartyTab;
            readyBtn.active = inPartyTab && snap.inParty() && !snap.inRaidWorld();
            readyBtn.setMessage(Component.literal(isSelfReady(snap) ? "準備解除" : "準備完了"));
        }
        int candCount = snap.onlineCandidates().size();
        int totalPages = Math.max(1, (candCount + CANDIDATES_PER_PAGE - 1) / CANDIDATES_PER_PAGE);
        candidatePage = Math.max(0, Math.min(totalPages - 1, candidatePage));
        if (candPrevBtn != null) {
            candPrevBtn.visible = inPartyTab;
            candPrevBtn.active = inPartyTab && candidatePage > 0;
        }
        if (candNextBtn != null) {
            candNextBtn.visible = inPartyTab;
            candNextBtn.active = inPartyTab && candidatePage + 1 < totalPages;
        }

        boolean inStats = activeTab == 2;
        for (StoneToggleButton btn : rankingModeBtns) {
            btn.visible = inStats;
            btn.active = inStats;
        }

        boolean inCodex = activeTab == 3;
        for (StoneToggleButton btn : codexFilterBtns) {
            btn.visible = inCodex;
            btn.active = inCodex;
        }

        boolean inAdmin = activeTab == 4 && snap.isAdmin();
        if (argInputBox != null) {
            argInputBox.visible = inAdmin;
            argInputBox.active = inAdmin;
            argInputBox.setEditable(inAdmin);
            if (!inAdmin) {
                argInputBox.setFocused(false);
                if (getFocused() == argInputBox) {
                    setFocused(null);
                }
            }
        }
        if (opEndBtn != null) {
            opEndBtn.visible = inAdmin;
            opEndBtn.active = inAdmin && snap.runBusy();
        }
        if (opRebuildBtn != null) {
            opRebuildBtn.visible = inAdmin;
            opRebuildBtn.active = inAdmin && !snap.runBusy();
        }
        if (opResetCdBtn != null) {
            opResetCdBtn.visible = inAdmin;
            opResetCdBtn.active = inAdmin;
        }
        if (opGiveSamplesBtn != null) {
            opGiveSamplesBtn.visible = inAdmin;
            opGiveSamplesBtn.active = inAdmin;
        }
        if (opRefreshBtn != null) {
            opRefreshBtn.visible = inAdmin;
            opRefreshBtn.active = inAdmin;
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            RaidUiSnapshot snap = currentSnapshot();
            if (layout == null || snap.isAdmin() != lastKnownAdmin) {
                rebuildWidgets();
                snap = currentSnapshot();
            }
            syncWidgets();
            clickBoxes.clear();
            hoverTips.clear();

            Rect leftDock = layout.leftDock();
            Rect rightTray = layout.rightContainer();
            McGuiChrome.drawTexturedContainerPanel(
                    g, leftDock.x(), leftDock.y(), leftDock.width(), leftDock.height());
            McGuiChrome.drawTexturedContainerPanel(
                    g, rightTray.x(), rightTray.y(), rightTray.width(), rightTray.height());

            renderLeftDock(g, snap, mouseX, mouseY);
            switch (activeTab) {
                case 0 -> renderSortieTab(g, snap, mouseX, mouseY);
                case 1 -> renderPartyTab(g, snap, mouseX, mouseY);
                case 2 -> renderStatsTab(g, snap);
                case 3 -> renderCodexTab(g, mouseX, mouseY);
                case 4 -> {
                    if (snap.isAdmin()) {
                        renderAdminTab(g, snap);
                    }
                }
                default -> {}
            }
            renderNoticeBar(g, snap);

            super.extractRenderState(g, mouseX, mouseY, partialTick);

            for (int i = hoverTips.size() - 1; i >= 0; i--) {
                HoverTip tip = hoverTips.get(i);
                if (tip.rect().contains(mouseX, mouseY) && !tip.lines().isEmpty()) {
                    g.setComponentTooltipForNextFrame(font, tip.lines(), mouseX, mouseY);
                    break;
                }
            }
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguRaidScreen render failed", t);
            }
        }
    }

    private void renderLeftDock(GuiGraphicsExtractor g, RaidUiSnapshot snap, int mouseX, int mouseY) {
        LeftDockLayout left = layout.left();

        // Header bar
        Rect hdr = left.headerBar();
        McGuiChrome.drawWoodHeaderBar(
                g, hdr.x(), hdr.y(), hdr.width(), hdr.height(), ACCENT_RAID_WOOD);
        drawScaledItem(g, LODESTONE_ICON, hdr.x() + 7, hdr.y() + Math.max(1, (hdr.height() - 12) / 2), 0.75f);
        String title = trimText("ふぐレイド", Math.max(16, hdr.width() - 24));
        g.text(
                font,
                title,
                hdr.x() + 21,
                hdr.y() + Math.max(2, (hdr.height() - 8) / 2),
                McUiPalette.WOOD_HEADER_TEXT,
                true);

        // Balance pill
        Rect pill = left.balancePill();
        String balText =
                snap.balanceMinor() < 0L
                        ? "---"
                        : "¥" + formatCoins(snap.balanceMinor() / Math.max(1L, snap.minorPerCoin()));
        McGuiChrome.drawBalancePillWithEmerald(
                g, font, pill.x(), pill.y(), pill.width(), pill.height(), balText);

        // Rank card
        Rect rankCard = left.rankCard();
        McGuiChrome.drawInsetWell(
                g, rankCard.x(), rankCard.y(), rankCard.width(), rankCard.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, rankCard, () -> {
            int rx = rankCard.x() + 4;
            int rw = Math.max(8, rankCard.width() - 8);
            String rankLabel = snap.rankName().isBlank() ? "見習い探索者" : snap.rankName();
            g.text(font, trimText(rankLabel, rw), rx, rankCard.y() + 4, McUiPalette.DARK_GOLD, true);
            PersonalStats st = snap.stats();
            String statsLine = "脱出 " + st.extractions() + " / ボス " + st.bossKills();
            g.text(
                    font,
                    trimText(statsLine, rw),
                    rx,
                    rankCard.y() + 17,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
        });

        // Run status card
        Rect runCard = left.runStatusCard();
        boolean runInProgress = RaidUiViewHelpers.isRunInProgress(snap.runState());
        boolean showActiveRun = snap.runBusy() || runInProgress;
        int runAccent = RaidUiViewHelpers.runStatusAccentColor(
                snap.runState(), snap.inRaidWorld(), snap.runBusy());
        McGuiChrome.drawStoneCard(
                g, runCard.x(), runCard.y(), runCard.width(), runCard.height(), false, false, runAccent);
        clipDraw(g, runCard, () -> {
            int x = runCard.x() + 5;
            int w = Math.max(8, runCard.width() - 10);
            String stateJa = RaidUiViewHelpers.formatRunStateJa(snap.runState());
            int stateCol = RaidUiViewHelpers.runStatusTextColor(snap.runState(), snap.runBusy());
            g.text(font, trimText("稼働: " + stateJa, w), x, runCard.y() + 4, stateCol, false);
            if (showActiveRun) {
                String tierLine =
                        snap.activeRunTierName().isBlank()
                                ? snap.activeRunTier()
                                : snap.activeRunTierName();
                g.text(font, trimText(tierLine, w), x, runCard.y() + 16, McUiPalette.INK_PRIMARY, false);
                String meta =
                        "残り " + formatMmSs((int) snap.activeRunRemainingSec())
                                + " · " + snap.activeRunParticipants() + "人";
                g.text(font, trimText(meta, w), x, runCard.y() + 28, McUiPalette.INK_SECONDARY, false);
            } else {
                TierInfo sel = snap.selectedTierInfo();
                String selName = sel != null ? sel.displayName() : "未選択";
                g.text(font, trimText("選択: " + selName, w), x, runCard.y() + 16, McUiPalette.INK_PRIMARY, false);
                String sub = snap.inRaidWorld() ? "レイドワールド滞在中" : "ロビー待機中";
                g.text(font, trimText(sub, w), x, runCard.y() + 28, McUiPalette.INK_SECONDARY, false);
            }
        });

        // Exchange card
        Rect exCard = left.exchangeCard();
        int exAccent = snap.carriedArtifactCount() > 0 ? McUiPalette.BAR_GOOD : McUiPalette.ACCENT_NONE;
        McGuiChrome.drawStoneCard(
                g, exCard.x(), exCard.y(), exCard.width(), exCard.height(), false, false, exAccent);
        clipDraw(g, exCard, () -> {
            int x = exCard.x() + 5;
            int w = Math.max(8, exCard.width() - 10);
            g.text(font, trimText("所持お宝", w), x, exCard.y() + 4, McUiPalette.TEXT_TITLE, false);
            String countLine = "鑑定済み " + snap.carriedArtifactCount() + "点";
            g.text(font, trimText(countLine, w), x, exCard.y() + 16, McUiPalette.INK_PRIMARY, false);
            String valLine = "見込 ¥" + formatCoins(snap.carriedArtifactCoins());
            int valCol =
                    snap.carriedArtifactCount() > 0
                            ? McUiPalette.TEXT_PRICE_GOLD
                            : McUiPalette.INK_SECONDARY;
            g.text(font, trimText(valLine, w), x, exCard.y() + 28, valCol, false);
            if (snap.inRaidWorld()
                    && exCard.height() >= 60
                    && left.exchangeBtn().y() >= exCard.y() + 49) {
                g.text(font, trimText("脱出後に換金可", w), x, exCard.y() + 39, McUiPalette.INK_AMBER, false);
            }
        });
    }

    private void renderSortieTab(GuiGraphicsExtractor g, RaidUiSnapshot snap, int mouseX, int mouseY) {
        SortieTabLayout sortie = layout.sortie();
        List<TierInfo> tiers = snap.tiers();
        List<Rect> cards = sortie.tierCards();

        for (int i = 0; i < cards.size(); i++) {
            Rect card = cards.get(i);
            if (i >= tiers.size()) {
                McGuiChrome.drawStoneCard(
                        g, card.x(), card.y(), card.width(), card.height(), false, true, McUiPalette.ACCENT_NONE);
                continue;
            }
            int tierIdx = i;
            TierInfo tier = tiers.get(i);
            boolean selected = tier.id().equalsIgnoreCase(snap.selectedTier())
                    || (snap.selectedTier().isBlank() && i == 0);
            boolean hovered = card.contains(mouseX, mouseY);
            int accent = selected ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE;
            McGuiChrome.drawStoneCard(
                    g, card.x(), card.y(), card.width(), card.height(), hovered || selected, false, accent);
            if (selected) {
                g.outline(card.x(), card.y(), card.width(), card.height(), McUiPalette.CREATIVE_TAB_GOLD);
            }

            clipDraw(g, card, () -> {
                int x = card.x() + 5;
                int w = Math.max(12, card.width() - 10);
                drawScaledItem(g, tierEmblem(tierIdx), x, card.y() + 4, 0.75f);
                int nameX = x + 15;
                int nameW = Math.max(8, card.right() - 5 - nameX);
                String title = tier.displayName() + (tier.hasMutator() ? " [変異]" : "");
                g.text(font, trimText(title, nameW), nameX, card.y() + 6, McUiPalette.INK_PRIMARY, false);

                String specLine = tier.floors() + "層 / " + Math.max(1, tier.durationSec() / 60) + "分";
                g.text(font, trimText(specLine, w), x, card.y() + 20, McUiPalette.INK_SECONDARY, false);

                String costLine = tier.entryCostCoins() > 0L
                        ? "入場料 ¥" + formatCoins(tier.entryCostCoins())
                        : "入場料 無料";
                g.text(font, trimText(costLine, w), x, card.y() + 31, McUiPalette.TEXT_PRICE_GOLD, false);

                boolean onCd = tier.cooldownRemainingSec() > 0L;
                String cdText = onCd
                        ? "CD " + formatMmSs((int) tier.cooldownRemainingSec())
                        : "出撃可";
                int cdCol = onCd ? McUiPalette.INK_RED : SORTIE_READY_GREEN;
                if (card.height() >= 54) {
                    g.text(font, trimText(cdText, w), x, card.y() + 44, cdCol, false);
                }
                if (card.height() >= 66) {
                    // B-275 §2.6 / P1-2: 弱点元素が trimText で切れないよう幅計測込みで組み立てる。
                    String bossLine =
                            RaidTierDisplayLines.cardBossLine(
                                    tier, RaidUiViewHelpers.compactBossName(tier.bossName()), font::width, w);
                    g.text(font, trimText(bossLine, w), x, card.y() + 56, McUiPalette.INK_SECONDARY, false);
                }
            });

            clickBoxes.add(new ClickBox(card, () -> {
                playClickSound(1.25f);
                RaidUiNetworking.selectTier(tier.id());
            }));
            List<Component> tipLines = new ArrayList<>();
            tipLines.add(Component.literal(tier.displayName()).withStyle(ChatFormatting.GOLD));
            tipLines.add(Component.literal("ボス: " + tier.bossName()).withStyle(ChatFormatting.GRAY));
            String weaknessLabel = bossWeaknessLabel(tier);
            if (!weaknessLabel.isEmpty()) {
                // P3-2: ツールチップは全文表示（体勢蓄積の説明付き）。
                tipLines.add(
                        Component.literal("ボス弱点: " + weaknessLabel + "（弱点命中で体勢蓄積2倍）")
                                .withStyle(ChatFormatting.YELLOW));
            }
            tipLines.add(
                    Component.literal(
                                    "期待お宝: ¥"
                                            + formatCoins(tier.expectedMinCoins())
                                            + "〜¥"
                                            + formatCoins(tier.expectedMaxCoins()))
                            .withStyle(ChatFormatting.GREEN));
            tipLines.add(
                    Component.literal(
                                    tier.fastestClearSec() > 0
                                            ? "最速クリア: " + formatMmSs(tier.fastestClearSec())
                                            : "最速クリア: 未記録")
                            .withStyle(ChatFormatting.AQUA));
            hoverTips.add(new HoverTip(card, tipLines));
        }

        // Detail well
        Rect dw = sortie.detailWell();
        McGuiChrome.drawInsetWell(g, dw.x(), dw.y(), dw.width(), dw.height(), McUiPalette.COUNTER_BG);
        TierInfo sel = snap.selectedTierInfo();
        clipDraw(g, dw, () -> {
            int x = dw.x() + 5;
            int w = Math.max(12, dw.width() - 10);
            if (sel == null) {
                g.text(font, trimText("出撃 Tier 情報を取得中…", w), x, dw.y() + 6, McUiPalette.DARK_TEXT_MUTED, true);
                return;
            }
            // P1-2: 弱点元素が trimText で切れないよう、変異表記→圧縮ボス名の順に短縮する。
            String line1 =
                    RaidTierDisplayLines.detailLine1(
                            sel, sel.bossName(), RaidUiViewHelpers.compactBossName(sel.bossName()), font::width, w);
            g.text(font, trimText(line1, w), x, dw.y() + 5, McUiPalette.DARK_GOLD, true);

            String fast = sel.fastestClearSec() > 0 ? formatMmSs(sel.fastestClearSec()) : "未記録";
            String line2 = "期待お宝: ¥" + formatCoins(sel.expectedMinCoins())
                    + "〜¥" + formatCoins(sel.expectedMaxCoins()) + "  |  最速: " + fast;
            g.text(font, trimText(line2, w), x, dw.y() + 17, McUiPalette.DARK_GREEN, true);

            String costStr = sel.entryCostCoins() > 0L ? "¥" + formatCoins(sel.entryCostCoins()) : "無料";
            String partySummary = snap.inParty()
                    ? ("パーティ " + snap.partyMembers().size() + "/" + Math.max(1, snap.partyMaxMembers())
                            + " (" + (snap.partyAllReady() ? "全員Ready" : "準備待ち") + ")")
                    : "ソロ出撃";
            String line3 = "入場料: " + costStr + "  |  編成: " + partySummary;
            g.text(font, trimText(line3, w), x, dw.y() + 29, McUiPalette.DARK_TEXT_PRIMARY, true);

            String warnLine;
            int warnCol;
            if (snap.inRaidWorld()) {
                warnLine = "現在レイドワールド内のため新規出撃不可";
                warnCol = McUiPalette.DARK_CORAL_RED;
            } else if (sel.cooldownRemainingSec() > 0L) {
                warnLine = "クールダウン残り: " + formatMmSs((int) sel.cooldownRemainingSec());
                warnCol = McUiPalette.DARK_CORAL_RED;
            } else if (snap.inParty() && !snap.isPartyLeader()) {
                warnLine = "パーティリーダーが出撃ボタンを押すと開始できます";
                warnCol = McUiPalette.DARK_YELLOW;
            } else if (snap.inParty() && !snap.partyAllReady()) {
                warnLine = "「パーティ」タブで全員が準備完了になると出撃できます";
                warnCol = McUiPalette.DARK_YELLOW;
            } else {
                warnLine = "準備OK — 下のボタンから即座に出撃できます";
                warnCol = McUiPalette.DARK_AQUA;
            }
            if (dw.height() >= 48) {
                g.text(font, trimText(warnLine, w), x, dw.y() + 40, warnCol, true);
            }
        });
    }

    private void renderPartyTab(GuiGraphicsExtractor g, RaidUiSnapshot snap, int mouseX, int mouseY) {
        PartyTabLayout party = layout.party();

        // Header bar
        Rect ph = party.partyHeaderBar();
        McGuiChrome.drawWoodHeaderBar(g, ph.x(), ph.y(), ph.width(), ph.height(), ACCENT_RAID_WOOD);
        String headerText = snap.inParty()
                ? ("パーティ (" + snap.partyMembers().size() + "/" + Math.max(1, snap.partyMaxMembers()) + "人)")
                : "ソロ（パーティ未参加）";
        g.text(
                font,
                trimText(headerText, Math.max(16, ph.width() - 14)),
                ph.x() + 9,
                ph.y() + Math.max(2, (ph.height() - 8) / 2),
                McUiPalette.WOOD_HEADER_TEXT,
                true);

        // Member list well
        Rect mw = party.memberListWell();
        McGuiChrome.drawInsetWell(g, mw.x(), mw.y(), mw.width(), mw.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, mw, () -> {
            List<PartyMemberInfo> members = snap.partyMembers();
            if (members.isEmpty()) {
                g.text(
                        font,
                        trimText("パーティ未所属です。「作成」で編成または右下の招待を承諾できます", mw.width() - 10),
                        mw.x() + 5,
                        mw.y() + 6,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
                return;
            }
            List<Rect> rows = party.memberRows(VISIBLE_PARTY_ROWS);
            for (int i = 0; i < Math.min(rows.size(), members.size()); i++) {
                PartyMemberInfo m = members.get(i);
                Rect r = rows.get(i);
                g.fill(r.x(), r.y(), r.right(), r.bottom(), i % 2 == 0 ? 0xFF232328 : 0xFF1D1D22);
                int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
                int rightLimit = r.right() - 3;
                if (snap.isPartyLeader() && !m.leader() && r.width() >= 90) {
                    int kickW = 34;
                    Rect kickRect = new Rect(r.right() - 2 - kickW, r.y() + 1, kickW, Math.max(10, r.height() - 2));
                    drawCompactActionPill(
                            g, kickRect, "追放", kickRect.contains(mouseX, mouseY), McUiPalette.INK_RED);
                    clickBoxes.add(new ClickBox(kickRect, () -> {
                        playClickSound(1.1f);
                        RaidUiNetworking.partyKick(m.uuid());
                    }));
                    rightLimit = kickRect.x() - 4;
                }
                String badge = (m.leader() ? "[L] " : "")
                        + (m.ready() ? "Ready" : "待機")
                        + (m.online() ? "" : " (離席)");
                int badgeW = Math.min(82, font.width(badge));
                int nameW = Math.max(16, rightLimit - (r.x() + 4) - badgeW - 6);
                g.text(
                        font,
                        trimText(m.name(), nameW),
                        r.x() + 4,
                        ty,
                        m.leader() ? McUiPalette.DARK_GOLD : McUiPalette.DARK_TEXT_PRIMARY,
                        true);
                int badgeCol = m.ready() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_YELLOW;
                g.text(font, trimText(badge, badgeW), rightLimit - badgeW, ty, badgeCol, true);
            }
        });

        // Invites well (bottom-left)
        Rect iw = party.invitesWell();
        McGuiChrome.drawInsetWell(g, iw.x(), iw.y(), iw.width(), iw.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, iw, () -> {
            g.text(
                    font,
                    trimText("受信中の招待 (" + snap.incomingInvites().size() + ")", iw.width() - 8),
                    iw.x() + 4,
                    iw.y() + 3,
                    McUiPalette.DARK_GOLD,
                    true);
            Rect inner = new Rect(iw.x(), iw.y() + 12, iw.width(), Math.max(10, iw.height() - 12));
            List<IncomingInviteInfo> invites = snap.incomingInvites();
            if (invites.isEmpty()) {
                g.text(
                        font,
                        trimText("招待はありません", inner.width() - 8),
                        inner.x() + 4,
                        inner.y() + 4,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
                return;
            }
            List<Rect> rows = splitRows(inner, VISIBLE_INVITE_ROWS);
            for (int i = 0; i < Math.min(rows.size(), invites.size()); i++) {
                IncomingInviteInfo inv = invites.get(i);
                Rect r = rows.get(i);
                g.fill(r.x(), r.y(), r.right(), r.bottom(), i % 2 == 0 ? 0xFF232328 : 0xFF1D1D22);
                int accW = 34;
                Rect accRect = new Rect(r.right() - 2 - accW, r.y() + 1, accW, Math.max(10, r.height() - 2));
                boolean canAccept = !snap.inParty() && !snap.inRaidWorld();
                if (canAccept) {
                    drawCompactActionPill(
                            g, accRect, "承諾", accRect.contains(mouseX, mouseY), McUiPalette.INK_GREEN);
                    clickBoxes.add(new ClickBox(accRect, () -> {
                        playClickSound(1.3f);
                        RaidUiNetworking.partyAccept(inv.leaderUuid());
                    }));
                } else {
                    McGuiChrome.drawMicroPriceTag(
                            g,
                            font,
                            accRect.x(),
                            accRect.y(),
                            accRect.width(),
                            accRect.height(),
                            "不可",
                            McUiPalette.DARK_TEXT_MUTED);
                }
                int maxTextW = Math.max(12, accRect.x() - 4 - (r.x() + 3));
                String info = inv.leaderName() + " (" + inv.expiresInSec() + "s)";
                g.text(
                        font,
                        trimText(info, maxTextW),
                        r.x() + 3,
                        r.y() + Math.max(1, (r.height() - 8) / 2),
                        McUiPalette.DARK_TEXT_PRIMARY,
                        true);
            }
        });

        // Online candidates well (bottom-right)
        Rect cw = party.candidatesWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.width(), cw.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, cw, () -> {
            List<OnlineCandidateInfo> candidates = snap.onlineCandidates();
            int totalPages =
                    Math.max(1, (candidates.size() + CANDIDATES_PER_PAGE - 1) / CANDIDATES_PER_PAGE);
            String hdr =
                    "オンライン候補 (" + (candidatePage + 1) + "/" + totalPages + ")";
            g.text(font, trimText(hdr, cw.width() - 8), cw.x() + 4, cw.y() + 3, McUiPalette.DARK_AQUA, true);
            Rect inner = new Rect(cw.x(), cw.y() + 12, cw.width(), Math.max(10, cw.height() - 12));
            if (candidates.isEmpty()) {
                g.text(
                        font,
                        trimText("招待可能なプレイヤーなし", inner.width() - 8),
                        inner.x() + 4,
                        inner.y() + 4,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
                return;
            }
            List<Rect> rows = splitRows(inner, CANDIDATES_PER_PAGE);
            int start = candidatePage * CANDIDATES_PER_PAGE;
            for (int i = 0; i < rows.size(); i++) {
                int idx = start + i;
                if (idx >= candidates.size()) {
                    break;
                }
                OnlineCandidateInfo cand = candidates.get(idx);
                Rect r = rows.get(i);
                g.fill(r.x(), r.y(), r.right(), r.bottom(), i % 2 == 0 ? 0xFF232328 : 0xFF1D1D22);
                int btnW = 38;
                Rect invRect = new Rect(r.right() - 2 - btnW, r.y() + 1, btnW, Math.max(10, r.height() - 2));
                boolean canInvite =
                        !cand.alreadyInvited()
                                && !snap.inRaidWorld()
                                && (!snap.inParty() || snap.isPartyLeader());
                if (canInvite) {
                    drawCompactActionPill(
                            g, invRect, "招待", invRect.contains(mouseX, mouseY), McUiPalette.INK_BLUE);
                    clickBoxes.add(new ClickBox(invRect, () -> {
                        playClickSound(1.25f);
                        RaidUiNetworking.partyInvite(cand.name());
                    }));
                } else {
                    McGuiChrome.drawMicroPriceTag(
                            g,
                            font,
                            invRect.x(),
                            invRect.y(),
                            invRect.width(),
                            invRect.height(),
                            cand.alreadyInvited() ? "招待済" : "不可",
                            McUiPalette.DARK_TEXT_MUTED);
                }
                int maxNameW = Math.max(12, invRect.x() - 4 - (r.x() + 3));
                g.text(
                        font,
                        trimText(cand.name(), maxNameW),
                        r.x() + 3,
                        r.y() + Math.max(1, (r.height() - 8) / 2),
                        McUiPalette.DARK_TEXT_PRIMARY,
                        true);
            }
        });
    }

    private void renderStatsTab(GuiGraphicsExtractor g, RaidUiSnapshot snap) {
        StatsTabLayout stats = layout.stats();
        Rect pw = stats.personalWell();
        McGuiChrome.drawInsetWell(g, pw.x(), pw.y(), pw.width(), pw.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, pw, () -> {
            int x = pw.x() + 5;
            int w = Math.max(12, pw.width() - 10);
            PersonalStats st = snap.stats();
            String rankLabel = snap.rankName().isBlank() ? "見習い探索者" : snap.rankName();
            g.text(font, trimText("個人戦績 — " + rankLabel, w), x, pw.y() + 5, McUiPalette.DARK_GOLD, true);

            int rate = st.runsStarted() > 0
                    ? Math.round(st.extractions() * 100.0f / st.runsStarted())
                    : 0;
            String l1 = "出撃: " + st.runsStarted() + "回  |  脱出: " + st.extractions() + "回 (" + rate + "%)";
            g.text(font, trimText(l1, w), x, pw.y() + 18, McUiPalette.DARK_TEXT_PRIMARY, true);

            String l2 = "ボス討伐: " + st.bossKills() + "回  |  時間切れ: " + st.timeouts() + "  |  死亡: " + st.deaths();
            g.text(font, trimText(l2, w), x, pw.y() + 31, McUiPalette.DARK_TEXT_PRIMARY, true);

            String l3 = "累計お宝: ¥" + formatCoins(st.totalLootCoins()) + "  |  最高1周: ¥" + formatCoins(st.bestRunCoins());
            g.text(font, trimText(l3, w), x, pw.y() + 44, McUiPalette.DARK_GREEN, true);

            if (pw.height() >= 66) {
                StringBuilder fastest = new StringBuilder("最速記録:");
                List<TierInfo> tiers = snap.tiers();
                for (int i = 0; i < Math.min(4, tiers.size()); i++) {
                    TierInfo t = tiers.get(i);
                    fastest.append(" T").append(i + 1).append(":");
                    fastest.append(t.fastestClearSec() > 0 ? formatMmSs(t.fastestClearSec()) : "--");
                }
                g.text(font, trimText(fastest.toString(), w), x, pw.y() + 58, McUiPalette.DARK_AQUA, true);
            }
        });

        Rect rw = stats.rankingListWell();
        McGuiChrome.drawInsetWell(g, rw.x(), rw.y(), rw.width(), rw.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, rw, () -> {
            List<RankingRow> rowsData = switch (rankingMode) {
                case 1 -> snap.topBestRunCoins();
                case 2 -> snap.topBossKills();
                default -> snap.topExtractions();
            };
            if (rowsData.isEmpty()) {
                g.text(
                        font,
                        trimText("ランキング記録はまだありません", rw.width() - 10),
                        rw.x() + 5,
                        rw.y() + 8,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
                return;
            }
            List<Rect> rows = stats.rankingRows(VISIBLE_RANKING_ROWS);
            for (int i = 0; i < Math.min(rows.size(), rowsData.size()); i++) {
                RankingRow entry = rowsData.get(i);
                Rect r = rows.get(i);
                g.fill(r.x(), r.y(), r.right(), r.bottom(), i % 2 == 0 ? 0xFF232328 : 0xFF1D1D22);
                int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
                int medalCol = switch (i) {
                    case 0 -> McUiPalette.DARK_GOLD;
                    case 1 -> 0xFFD8DEE9;
                    case 2 -> 0xFFE09F5A;
                    default -> McUiPalette.DARK_TEXT_MUTED;
                };
                String medal = "#" + (i + 1);
                g.text(font, medal, r.x() + 4, ty, medalCol, true);

                String scoreStr = switch (rankingMode) {
                    case 1 -> "¥" + formatCoins(entry.score());
                    case 2 -> entry.score() + "体";
                    default -> entry.score() + "回";
                };
                int scoreW = font.width(scoreStr);
                int scoreX = r.right() - 4 - scoreW;
                g.text(font, scoreStr, scoreX, ty, McUiPalette.DARK_GREEN, true);

                int nameX = r.x() + 24;
                int maxNameW = Math.max(16, scoreX - 6 - nameX);
                String label = entry.name()
                        + (entry.rankName().isBlank() ? "" : " [" + entry.rankName() + "]");
                g.text(font, trimText(label, maxNameW), nameX, ty, McUiPalette.DARK_TEXT_PRIMARY, true);
            }
        });
    }

    private void renderCodexTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        CodexTabLayout codex = layout.codex();
        List<CodexEntry> entries = RaidCodexCatalog.byFilter(codexFilter);
        if (!entries.isEmpty()) {
            codexSelectedIndex = Math.max(0, Math.min(entries.size() - 1, codexSelectedIndex));
        } else {
            codexSelectedIndex = 0;
        }

        Rect gridWell = codex.slotGridWell();
        McGuiChrome.drawInsetWell(
                g, gridWell.x(), gridWell.y(), gridWell.width(), gridWell.height(), McUiPalette.WELL_BG);
        List<Rect> slots = codex.slotRects(entries.size());
        for (int i = 0; i < Math.min(slots.size(), entries.size()); i++) {
            int idx = i;
            CodexEntry entry = entries.get(i);
            Rect sr = slots.get(i);
            boolean hovered = sr.contains(mouseX, mouseY);
            boolean selected = (i == codexSelectedIndex);
            McGuiChrome.drawVanillaItemSlot(g, sr.x(), sr.y(), hovered || selected, false);
            if (selected) {
                g.outline(sr.x() - 1, sr.y() - 1, sr.width() + 2, sr.height() + 2, McUiPalette.CREATIVE_TAB_GOLD);
            }
            ItemStack stack = resolveCodexStack(entry);
            if (sr.width() >= 18 && sr.height() >= 18) {
                g.item(stack, sr.x() + 1, sr.y() + 1);
            } else {
                float sc = Math.max(0.25f, (sr.width() - 2) / 16.0f);
                drawScaledItem(g, stack, sr.x() + 1, sr.y() + 1, sc);
            }
            McGuiChrome.drawVanillaItemSlotOverlay(g, sr.x(), sr.y(), hovered);

            clickBoxes.add(new ClickBox(sr, () -> {
                playClickSound(1.25f);
                codexSelectedIndex = idx;
            }));
            hoverTips.add(
                    new HoverTip(
                            sr,
                            List.of(
                                    Component.literal(entry.displayName()).withStyle(ChatFormatting.GOLD),
                                    Component.literal(formatCodexBadge(entry)).withStyle(ChatFormatting.AQUA),
                                    Component.literal(entry.valueOrEffect()).withStyle(ChatFormatting.GREEN),
                                    Component.literal(entry.flavorText()).withStyle(ChatFormatting.GRAY))));
        }

        Rect dw = codex.detailWell();
        McGuiChrome.drawInsetWell(g, dw.x(), dw.y(), dw.width(), dw.height(), McUiPalette.COUNTER_BG);
        if (entries.isEmpty()) {
            return;
        }
        CodexEntry sel = entries.get(codexSelectedIndex);
        clipDraw(g, dw, () -> {
            int previewSize = dw.height() >= 48 ? 36 : 22;
            int px = dw.x() + 6;
            int py = dw.y() + Math.max(4, (dw.height() - previewSize) / 2);
            McGuiChrome.drawInsetWell(g, px, py, previewSize, previewSize, McUiPalette.WELL_BG);
            ItemStack selStack = resolveCodexStack(sel);
            float itemScale = (previewSize - 4) / 16.0f;
            drawScaledItem(g, selStack, px + 2, py + 2, itemScale);

            int tx = px + previewSize + 8;
            int tw = Math.max(20, dw.right() - 6 - tx);
            int ty = dw.y() + 6;
            String badge = formatCodexBadge(sel);
            int badgeW = Math.min(86, font.width(badge) + 8);
            g.text(
                    font,
                    trimText(sel.displayName(), Math.max(16, tw - badgeW - 6)),
                    tx,
                    ty,
                    McUiPalette.DARK_GOLD,
                    true);
            McGuiChrome.drawMicroPriceTag(
                    g, font, dw.right() - 6 - badgeW, ty - 1, badgeW, 11, badge, McUiPalette.DARK_AQUA);

            g.text(
                    font,
                    trimText(sel.valueOrEffect(), tw),
                    tx,
                    ty + 14,
                    sel.category() == Category.ARTIFACT ? McUiPalette.DARK_GREEN : McUiPalette.DARK_AQUA,
                    true);

            if (dw.height() >= 46) {
                g.text(
                        font,
                        trimText(sel.flavorText(), tw),
                        tx,
                        ty + 27,
                        McUiPalette.DARK_TEXT_PRIMARY,
                        true);
            }
            if (dw.height() >= 58) {
                g.text(
                        font,
                        trimText("モデル: fugu_raid:" + sel.modelKey(), tw),
                        tx,
                        dw.bottom() - 12,
                        McUiPalette.DARK_TEXT_MUTED,
                        true);
            }
        });
    }

    private void renderAdminTab(GuiGraphicsExtractor g, RaidUiSnapshot snap) {
        AdminTabLayout admin = layout.admin();
        Rect sw = admin.statusWell();
        McGuiChrome.drawInsetWell(g, sw.x(), sw.y(), sw.width(), sw.height(), McUiPalette.COUNTER_BG);
        clipDraw(g, sw, () -> {
            int x = sw.x() + 5;
            int w = Math.max(16, sw.width() - 10);
            int y = sw.y() + 5;
            g.text(font, trimText("OP ライブ監視コンソール", w), x, y, McUiPalette.DARK_GOLD, true);
            y += 13;
            String status = snap.adminStatusLine().isBlank() ? "status=unavailable" : snap.adminStatusLine();
            for (String line : wrapText("状態: " + status, w)) {
                if (y + 9 > sw.bottom() - 4) break;
                g.text(font, line, x, y, McUiPalette.DARK_TEXT_PRIMARY, true);
                y += 11;
            }
            y += 2;
            String metrics = snap.adminMetricsLine().isBlank() ? "metrics=none" : snap.adminMetricsLine();
            for (String line : wrapText("生成: " + metrics, w)) {
                if (y + 9 > sw.bottom() - 4) break;
                g.text(font, line, x, y, McUiPalette.DARK_AQUA, true);
                y += 11;
            }
            y += 2;
            List<String> participants = snap.adminParticipantNames();
            String pText = participants.isEmpty()
                    ? "参戦中: なし"
                    : "参戦中 (" + participants.size() + "人): " + String.join(", ", participants);
            for (String line : wrapText(pText, w)) {
                if (y + 9 > sw.bottom() - 4) break;
                g.text(font, line, x, y, McUiPalette.DARK_GREEN, true);
                y += 11;
            }
        });
    }

    private void renderNoticeBar(GuiGraphicsExtractor g, RaidUiSnapshot snap) {
        Rect nb = layout.noticeBar();
        McGuiChrome.drawDarkCounter(g, nb.x(), nb.y(), nb.width(), nb.height());
        long nowMs = System.currentTimeMillis();
        String msg = stickyNotice.activeText(nowMs, "Fugu Raid Companion UI");
        String tone = stickyNotice.activeTone(nowMs);
        int col = switch (tone.toLowerCase(Locale.ROOT)) {
            case "ok" -> McUiPalette.DARK_GREEN;
            case "warn" -> McUiPalette.DARK_YELLOW;
            case "danger" -> McUiPalette.DARK_CORAL_RED;
            default -> McUiPalette.DARK_TEXT_PRIMARY;
        };
        g.text(
                font,
                trimText(msg, Math.max(12, nb.width() - 8)),
                nb.x() + 4,
                nb.y() + Math.max(1, (nb.height() - 8) / 2),
                col,
                true);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (argInputBox != null && argInputBox.visible && !argInputBox.isMouseOver(event.x(), event.y())) {
            argInputBox.setFocused(false);
        }
        if (super.mouseClicked(event, doubled)) {
            if (argInputBox != null && argInputBox.visible && argInputBox.isMouseOver(event.x(), event.y())) {
                setFocused(argInputBox);
            }
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            for (int i = clickBoxes.size() - 1; i >= 0; i--) {
                ClickBox box = clickBoxes.get(i);
                if (box.rect().contains(mx, my)) {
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
        if (activeTab == 4
                && currentSnapshot().isAdmin()
                && argInputBox != null
                && argInputBox.visible
                && argInputBox.isFocused()) {
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                onClose();
                return true;
            }
            super.keyPressed(event);
            return true;
        }
        // ESC is intentionally NOT blocked here (unlike the lock-guarded screens):
        // a player who opened this UI from inside the raid world must be able to close
        // the overlay with ESC and return to the 3D battle. Only the ← メニュー return
        // is lock-guarded via fuguCanReturnToMenu().
        if (key == GLFW.GLFW_KEY_ESCAPE) {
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

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private void notifyServerCloseOnce() {
        if (!serverClosed && !closeNotified) {
            closeNotified = true;
            RaidUiNetworking.close();
        }
    }

    private RaidUiSnapshot currentSnapshot() {
        return snapshot != null ? snapshot : RaidUiClientState.get().latest();
    }

    private String readAdminArg() {
        return argInputBox != null ? argInputBox.getValue().trim() : "";
    }

    private ItemStack resolveCodexStack(CodexEntry entry) {
        return codexItemCache.computeIfAbsent(
                entry.id(),
                k -> {
                    Item item = Items.PAPER;
                    String mat = entry.vanillaMaterial();
                    if (mat != null && !mat.isBlank()) {
                        Identifier baseId = Identifier.tryBuild("minecraft", mat.trim().toLowerCase(Locale.ROOT));
                        if (baseId != null && BuiltInRegistries.ITEM.containsKey(baseId)) {
                            Item resolved = BuiltInRegistries.ITEM.getValue(baseId);
                            if (resolved != Items.AIR) {
                                item = resolved;
                            }
                        }
                    }
                    ItemStack stack = new ItemStack(item);
                    stack.set(
                            DataComponents.ITEM_MODEL,
                            Identifier.fromNamespaceAndPath("fugu_raid", entry.modelKey()));
                    return stack;
                });
    }

    private static ItemStack tierEmblem(int index) {
        return switch (index) {
            case 0 -> TIER1_ICON;
            case 1 -> TIER2_ICON;
            case 2 -> TIER3_ICON;
            default -> TIER4_ICON;
        };
    }

    private static boolean isSelfReady(RaidUiSnapshot snap) {
        Minecraft mc = Minecraft.getInstance();
        String selfUuid = (mc != null && mc.player != null) ? mc.player.getUUID().toString() : "";
        String selfName = (mc != null && mc.player != null) ? mc.player.getScoreboardName() : "";
        for (PartyMemberInfo m : snap.partyMembers()) {
            if ((!selfUuid.isBlank() && selfUuid.equalsIgnoreCase(m.uuid()))
                    || (!selfName.isBlank() && selfName.equalsIgnoreCase(m.name()))) {
                return m.ready();
            }
        }
        return false;
    }

    private void drawCompactActionPill(
            GuiGraphicsExtractor g, Rect r, String label, boolean hovered, int textArgb) {
        McGuiChrome.drawStoneCard(
                g, r.x(), r.y(), r.width(), r.height(), hovered, false, McUiPalette.ACCENT_NONE);
        String shown = trimText(label, Math.max(6, r.width() - 4));
        int tx = r.x() + Math.max(2, (r.width() - font.width(shown)) / 2);
        int ty = r.y() + Math.max(1, (r.height() - 8) / 2);
        g.text(font, shown, tx, ty, textArgb, false);
    }

    private static List<Rect> splitRows(Rect area, int count) {
        int safeCount = Math.max(1, count);
        int pad = 2;
        int gap = 2;
        int iw = Math.max(8, area.width() - pad * 2);
        int ih = Math.max(8, area.height() - pad * 2);
        int rowH = Math.max(10, (ih - gap * (safeCount - 1)) / safeCount);
        List<Rect> out = new ArrayList<>(safeCount);
        int cy = area.y() + pad;
        for (int i = 0; i < safeCount; i++) {
            if (cy + rowH > area.bottom() - pad) {
                break;
            }
            out.add(new Rect(area.x() + pad, cy, iw, rowH));
            cy += rowH + gap;
        }
        return out;
    }

    private static void clipDraw(GuiGraphicsExtractor g, Rect bounds, Runnable drawAction) {
        if (bounds.isEmpty()) {
            return;
        }
        g.enableScissor(bounds.x() + 1, bounds.y() + 1, bounds.right() - 1, bounds.bottom() - 1);
        try {
            drawAction.run();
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

    private List<String> wrapText(String text, int maxWidth) {
        return RaidUiViewHelpers.wrapText(text, maxWidth, font::width);
    }

    /**
     * ボス弱点ラベル（表示名優先、なければコード）。弱点なし（旧サーバー）は空文字（B-275 §2.6）。
     */
    static String bossWeaknessLabel(TierInfo tier) {
        if (tier == null) {
            return "";
        }
        String label = tier.bossWeaknessLabel();
        return label == null ? "" : label.trim();
    }

    private String trimText(String text, int maxPx) {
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

    private static String formatCodexBadge(CodexEntry entry) {
        return switch (entry.category()) {
            case ARTIFACT -> "お宝 Tier " + entry.tier();
            case TACTICAL -> "戦術アイテム";
            case KEY -> "レイド鍵";
        };
    }

    private static String formatMmSs(int totalSec) {
        int safe = Math.max(0, totalSec);
        return String.format(Locale.ROOT, "%02d:%02d", safe / 60, safe % 60);
    }

    private static String formatCoins(long coins) {
        return NumberFormat.getIntegerInstance(Locale.US).format(Math.max(0L, coins));
    }

    private void playClickSound(float pitch) {
        Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
        if (mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
        }
    }

    private final class StoneActionButton extends Button {
        private final int activeTextArgb;
        private final int accentRibbonArgb;

        private StoneActionButton(
                Rect r, String label, int activeTextArgb, int accentRibbonArgb, OnPress onPress) {
            super(r.x(), r.y(), r.width(), r.height(), Component.literal(label), onPress, DEFAULT_NARRATION);
            this.activeTextArgb = activeTextArgb;
            this.accentRibbonArgb = accentRibbonArgb;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int bx = getX();
            int by = getY();
            int bw = getWidth();
            int bh = getHeight();
            if (bw <= 0 || bh <= 0) {
                return;
            }
            boolean hovered = this.active && this.isHoveredOrFocused();
            McGuiChrome.drawStoneCard(
                    g,
                    bx,
                    by,
                    bw,
                    bh,
                    hovered,
                    !this.active,
                    this.active ? accentRibbonArgb : McUiPalette.ACCENT_NONE);
            String shown = trimText(getMessage().getString(), Math.max(8, bw - 6));
            int tx = bx + Math.max(2, (bw - font.width(shown)) / 2);
            int ty = by + Math.max(1, (bh - 8) / 2);
            int col = this.active ? activeTextArgb : McUiPalette.TEXT_ON_DISABLED;
            g.text(font, shown, tx, ty, col, false);
        }
    }

    private final class StoneToggleButton extends Button {
        private final BooleanSupplier selectedSupplier;

        private StoneToggleButton(
                Rect r, String label, BooleanSupplier selectedSupplier, OnPress onPress) {
            super(r.x(), r.y(), r.width(), r.height(), Component.literal(label), onPress, DEFAULT_NARRATION);
            this.selectedSupplier = selectedSupplier;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            int bx = getX();
            int by = getY();
            int bw = getWidth();
            int bh = getHeight();
            if (bw <= 0 || bh <= 0) {
                return;
            }
            boolean selected = selectedSupplier.getAsBoolean();
            boolean hovered = this.active && this.isHoveredOrFocused();
            McGuiChrome.drawStoneCard(
                    g,
                    bx,
                    by,
                    bw,
                    bh,
                    hovered || selected,
                    !this.active,
                    selected ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
            if (selected) {
                McGuiChrome.drawActiveTabMarker(g, bx, by, bw, bh);
            }
            String shown = trimText(getMessage().getString(), Math.max(8, bw - 6));
            int tx = bx + Math.max(2, (bw - font.width(shown)) / 2);
            int ty = by + Math.max(1, (bh - 8) / 2);
            int col = selected ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY;
            g.text(font, shown, tx, ty, col, false);
        }
    }
}

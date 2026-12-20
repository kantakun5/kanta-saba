package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.client.life.LifeJob;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeTab;
import dev.fugu.companion.client.life.LifeUiLayoutMath;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Layout;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.companion.client.life.LifeUiLayoutMath.WeeklyRowLayout;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.FuguCompanionClient;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.McGuiChrome.McLightDisabledButton;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.life.core.LifeConsentClientState;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plan C stone 2-pane life-job hub (442x256, design §6.1): slim left dock with
 * {@code ← メニュー}, main-job summary, free-switch status and the latest action
 * result, plus a right stone tray with the 5 creative tabs. All numbers are
 * pass-through from the FLF1 state page (no values are invented here).
 */
public final class FuguLifeScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final long ACTION_DEBOUNCE_MS = 200L;
    /** Input is restored if the hub never answers a back-to-menu transition. */
    private static final long TRANSITION_TIMEOUT_MS = 2_500L;

    private final Screen parent;
    private Layout layout;
    private int activeTab;
    private int selectedJobId;
    private String localFeedback = "";
    private boolean closeNotified;
    private boolean serverClosed;
    private boolean transitioningOut;
    private long transitioningOutSinceMs;
    private long lastActionClickMs;
    private int milestoneScrollOffset;
    private boolean renderWarned;

    private final List<ClickBox> clickBoxes = new ArrayList<>();
    private final McCreativeTabButton[] tabButtons = new McCreativeTabButton[LifeTab.values().length];
    private McLightDisabledButton backBtn;

    private record ClickBox(Rect rect, int priority, Runnable onClick) {
        ClickBox(Rect rect, Runnable onClick) {
            this(rect, LifeScreenHitTest.PRIORITY_ROW, onClick);
        }
    }

    public FuguLifeScreen(Screen parent) {
        super(Component.literal("生活職ハブ"));
        this.parent = parent;
    }

    // ------------------------------------------------------------------ hooks

    public void onStateUpdated(LifeScreenModel updated) {
        if (updated == null) {
            return;
        }
        transitioningOut = false;
        transitioningOutSinceMs = 0L;
        syncWidgets();
    }

    public void markClosedByServer() {
        this.serverClosed = true;
        this.closeNotified = true;
        LifeClientState.get().noteScreenRemoved();
    }

    public int activeTabIndex() {
        return activeTab;
    }

    public int selectedJobId() {
        return selectedJobId;
    }

    /** Return screen supplied at construction (hub instance / fresh hub / {@code null}). */
    public Screen parentScreen() {
        return parent;
    }

    // ------------------------------------------------------------------ init

    @Override
    protected void init() {
        super.init();
        layout = LifeUiLayoutMath.compute(width, height);
        activeTab = Math.max(0, Math.min(LifeTab.values().length - 1, activeTab));
        for (int i = 0; i < LifeTab.values().length; i++) {
            Rect tr = layout.tabRect(i);
            final int tabIndex = i;
            tabButtons[i] =
                    addRenderableWidget(
                            new McCreativeTabButton(
                                    tr.x(),
                                    tr.y(),
                                    tr.width(),
                                    tr.height(),
                                    Component.literal(LifeTab.labelOf(i)),
                                    b -> switchTab(tabIndex),
                                    () -> tabIndex == activeTab));
        }
        Rect backRect = layout.backToMenuButton();
        backBtn =
                addRenderableWidget(
                        new McLightDisabledButton(
                                backRect.x(),
                                backRect.y(),
                                backRect.width(),
                                backRect.height(),
                                Component.literal("← メニュー"),
                                b -> onBackToMenu()));
        syncWidgets();
        LifeClientState.get().noteScreenOpened();
        // Recovery sync only when no displayable page is held yet (e.g. a screen opened
        // by an actionable consent prompt before any STATE_PAGE). After a STATE_PAGE
        // adoption/valid resend the held model is already current, so requesting again
        // would be redundant — this keeps the recovery path reachable but not noisy.
        if (LifeClientState.get().screenModel().roster().isEmpty()) {
            LifeClientNetworking.requestSyncState(1);
        }
    }

    /** Restores input if a back-to-menu transition never replaces this screen. */
    private void clearStaleTransition() {
        if (transitioningOut
                && transitioningOutSinceMs > 0L
                && System.currentTimeMillis() - transitioningOutSinceMs > TRANSITION_TIMEOUT_MS) {
            transitioningOut = false;
            transitioningOutSinceMs = 0L;
            syncWidgets();
        }
    }

    private void syncWidgets() {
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
    }

    private void switchTab(int index) {
        if (transitioningOut) {
            return;
        }
        activeTab = Math.max(0, Math.min(LifeTab.values().length - 1, index));
        localFeedback = "";
        syncWidgets();
    }

    // ------------------------------------------------------------------ rendering

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            clearStaleTransition();
            syncWidgets();
            if (layout == null) {
                layout = LifeUiLayoutMath.compute(width, height);
            }
            clickBoxes.clear();
            LifeScreenModel model = LifeClientState.get().screenModel();
            Rect dock = layout.leftDock();
            Rect tray = layout.rightTray();
            McGuiChrome.drawTexturedContainerPanel(g, dock.x(), dock.y(), dock.width(), dock.height());
            McGuiChrome.drawTexturedContainerPanel(g, tray.x(), tray.y(), tray.width(), tray.height());
            renderLeftDock(g, mouseX, mouseY, model);
            Rect content = layout.contentRect();
            McGuiChrome.drawInsetWell(g, content.x(), content.y(), content.width(), content.height(), McUiPalette.WELL_BG);
            switch (LifeTab.fromIndex(activeTab)) {
                case SKILLS -> renderSkillsTab(g, mouseX, mouseY, model);
                case QUESTS -> renderQuestsTab(g, mouseX, mouseY, model);
                case ECONOMY -> renderEconomyTab(g, mouseX, mouseY, model);
                case MILESTONES -> renderMilestonesTab(g, mouseX, mouseY, model);
                default -> renderRosterTab(g, mouseX, mouseY, model);
            }
            renderConsentBar(g, mouseX, mouseY);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguLifeScreen render failed", t);
            }
        }
    }

    private void renderLeftDock(GuiGraphicsExtractor g, int mouseX, int mouseY, LifeScreenModel model) {
        Rect header = layout.left().headerRect();
        McGuiChrome.drawWoodHeaderBar(g, header.x(), header.y(), header.width(), header.height(), McUiPalette.DEFAULT_TRADER_ACCENT);
        int ty = header.y() + Math.max(2, (header.height() - 8) / 2);
        String day = model.dayKey().isBlank() ? "―" : model.dayKey();
        int refreshW = 30;
        g.text(
                font,
                trim("生活職", Math.max(20, header.width() - font.width(day) - refreshW - 18)),
                header.x() + 8,
                ty,
                McUiPalette.WOOD_HEADER_TEXT,
                true);
        Rect refresh = new Rect(header.right() - refreshW - 4, header.y() + 3, refreshW, 10);
        boolean refreshHover = refresh.contains(mouseX, mouseY);
        g.fill(refresh.x(), refresh.y(), refresh.right(), refresh.bottom(), refreshHover ? McUiPalette.STAGE_CHIP_HOVER_BG : McUiPalette.STAGE_CHIP_BG);
        g.outline(refresh.x(), refresh.y(), refresh.width(), refresh.height(), McUiPalette.MICRO_TAG_SHADOW);
        g.text(font, "更新", refresh.x() + 5, refresh.y() + 1, McUiPalette.DARK_TEXT_PRIMARY, true);
        clickBoxes.add(
                new ClickBox(
                        refresh,
                        () -> {
                            if (!LifeClientNetworking.requestSyncState(1)) {
                                setFeedback("同期できませんでした（接続を確認してください）");
                            } else {
                                setFeedback("状態同期を要求しました");
                            }
                        }));

        Rect well = layout.left().mainSummaryWell();
        McGuiChrome.drawParchmentSpeechBox(g, well.x(), well.y(), well.width(), well.height(), well.x() + 10, false, false);
        List<LifeScreenModel.LifeRosterView> mains = model.mainJobs();
        List<Rect> slotRects = layout.left().mainSlotRects();
        for (int i = 0; i < slotRects.size(); i++) {
            Rect r = slotRects.get(i);
            int x = r.x() + 4;
            int w = Math.max(24, r.width() - 8);
            int y = r.y() + 3;
            if (i < mains.size()) {
                LifeScreenModel.LifeRosterView view = mains.get(i);
                g.text(font, trim(view.jobName() + " " + view.levelLabel(), w), x, y, McUiPalette.INK_AMBER, false);
                y += 10;
                // B-284: show the main +20% bonus; fall back to a compact form that
                // still fits the dock width instead of letting trim() ellipsize it.
                String dockLine = view.rankTitle() + view.mainSlotTagLabel();
                if (font.width(dockLine) > w) {
                    dockLine =
                            view.rankTitle()
                                    + "メイン"
                                    + (view.mainSlot() + 1)
                                    + " +20%";
                }
                if (font.width(dockLine) > w) {
                    dockLine = "メイン" + (view.mainSlot() + 1) + " +20%";
                }
                g.text(font, trim(dockLine, w), x, y, McUiPalette.INK_PRIMARY, false);
                y += 10;
                String xp = view.isMaxLevel() ? "LvMAX" : view.xpInLevel() + "/" + view.xpToNext() + " XP";
                if (y + 8 <= r.bottom() - 8) {
                    g.text(font, trim(xp, w), x, y, McUiPalette.INK_SECONDARY, false);
                }
                McGuiChrome.drawVillagerMoodBar(
                        g, x, r.bottom() - 8, w, 5, (float) view.xpFraction(), view.xpPercent());
            } else {
                g.text(font, trim(i == 0 ? "メイン未設定" : "メイン未設定（2枠目）", w), x, y, McUiPalette.INK_SECONDARY, false);
            }
        }

        Rect sw = layout.left().switchWell();
        McGuiChrome.drawInsetWell(g, sw.x(), sw.y(), sw.width(), sw.height(), McUiPalette.WELL_BG);
        String switchText =
                model.economy().hasPendingSwitch()
                        ? "メイン切替：保留中"
                        : model.economy().freeSwitchUsedToday()
                                ? "無料切替：使用済み"
                                : "無料切替：本日可";
        g.text(
                font,
                trim(switchText, Math.max(20, sw.width() - 6)),
                sw.x() + 3,
                sw.y() + Math.max(2, (sw.height() - 8) / 2),
                McUiPalette.INK_PRIMARY,
                false);

        Rect footer = layout.left().footerRect();
        McGuiChrome.drawParchmentSpeechBox(g, footer.x(), footer.y(), footer.width(), footer.height(), footer.x() + 8, false, false);
        String footerText;
        int footerColor = McUiPalette.INK_PRIMARY;
        if (!localFeedback.isBlank()) {
            footerText = localFeedback;
            footerColor = McUiPalette.INK_RED;
        } else if (!LifeClientState.get().lastActionMessage().isBlank()) {
            footerText = LifeClientState.get().lastActionMessage();
        } else {
            footerText =
                    "生活技 "
                            + FuguCompanionClient.jobSkillKeyLabel(1)
                            + "／"
                            + FuguCompanionClient.jobSkillKeyLabel(2)
                            + " → /life1・/life2";
        }
        g.text(
                font,
                trim(footerText, Math.max(20, footer.width() - 8)),
                footer.x() + 4,
                footer.y() + Math.max(2, (footer.height() - 8) / 2),
                footerColor,
                false);
    }

    private int effectiveSelectedJob(LifeScreenModel model) {
        if (model.rosterForJob(selectedJobId).isPresent()) {
            return selectedJobId;
        }
        List<LifeScreenModel.LifeRosterView> mains = model.mainJobs();
        return mains.isEmpty() ? selectedJobId : mains.get(0).jobId();
    }

    private void renderRosterTab(GuiGraphicsExtractor g, int mouseX, int mouseY, LifeScreenModel model) {
        List<Rect> rows = layout.roster().jobRows();
        for (int i = 0; i < rows.size(); i++) {
            Rect row = rows.get(i);
            LifeScreenModel.LifeRosterView view = model.rosterForJob(i).orElse(null);
            boolean hovered = row.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(
                    g, row.x(), row.y(), row.width(), row.height(), hovered && view != null, view == null,
                    traderAccentForJob(i));
            if (i == effectiveSelectedJob(model) && view != null) {
                g.outline(row.x(), row.y(), row.width(), row.height(), McUiPalette.TAB_ACTIVE_GOLD);
            }
            Rect badge = layout.roster().mainBadgeRect(row);
            if (view != null && view.main()) {
                g.fill(badge.x(), badge.y(), badge.right(), badge.bottom(), McUiPalette.CREATIVE_TAB_GOLD);
                g.outline(badge.x(), badge.y(), badge.width(), badge.height(), McUiPalette.CARD_OUTLINE);
                g.text(font, "★", badge.x() + 1, badge.y() + 1, McUiPalette.TEXT_PRICE_GOLD, false);
            } else {
                g.fill(badge.x(), badge.y(), badge.right(), badge.bottom(), McUiPalette.CARD_BG_DISABLED);
                g.outline(badge.x(), badge.y(), badge.width(), badge.height(), McUiPalette.SLOT_TILE_OUTLINE);
            }
            final int jobId = i;
            final LifeScreenModel.LifeRosterView captured = view;
            // Registration order + priority: the row is registered first and the badge
            // (inside the row) afterwards with interactive priority, so a click on the
            // crown badge toggles the main job instead of merely selecting the row.
            clickBoxes.add(
                    new ClickBox(
                            row,
                            LifeScreenHitTest.PRIORITY_ROW,
                            () -> {
                                selectedJobId = jobId;
                            }));
            clickBoxes.add(
                    new ClickBox(
                            badge,
                            LifeScreenHitTest.PRIORITY_INTERACTIVE,
                            () -> onToggleMain(jobId, captured)));

            LifeJob job = LifeJob.fromOrdinal(i);
            List<String> directCommands = job == null ? List.of() : job.directCommands();
            Rect stdBtn = layout.roster().directButtonRect(row);
            List<Rect> directRects = new ArrayList<>();
            if (directCommands.size() >= 2) {
                // e.g. blacksmith /forge + /craftlevel: stacked buttons in a wider
                // right-side area so both command labels stay readable.
                int areaW = Math.min(88, Math.max(56, row.width() / 3));
                Rect area =
                        new Rect(
                                row.right() - 2 - areaW,
                                row.y() + 2,
                                areaW,
                                Math.max(10, row.height() - 4));
                int count = directCommands.size();
                int eachH = Math.max(1, (area.height() - 2 * (count - 1)) / count);
                for (int c = 0; c < count; c++) {
                    int y = area.y() + c * (eachH + 2);
                    int h = c == count - 1 ? Math.max(1, area.bottom() - y) : eachH;
                    directRects.add(new Rect(area.x(), y, area.width(), h));
                }
            } else if (directCommands.size() == 1) {
                directRects.add(stdBtn);
            }
            int btnX = directRects.isEmpty() ? stdBtn.x() : directRects.get(0).x();
            int tx = badge.right() + 4;
            int textMaxW = Math.max(24, btnX - tx - 4);
            String name = view == null ? LifeJob.japaneseNameOf(i) : view.jobName();
            String line1 = view == null ? name + " ―" : name + " " + view.levelLabel() + " " + view.rankTitle();
            g.text(font, trim(line1, textMaxW), tx, row.y() + 3, McUiPalette.TEXT_PRIMARY, false);
            if (row.height() >= 24) {
                String line2 =
                        view == null
                                ? "―"
                                : view.isMaxLevel()
                                        ? "LvMAX"
                                        : view.xpInLevel() + "/" + view.xpToNext() + " XP";
                g.text(font, trim(line2, textMaxW), tx, row.y() + 13, McUiPalette.TEXT_SECONDARY, false);
            }
            if (view != null) {
                Rect bar = layout.roster().xpBarRect(row);
                McGuiChrome.drawVillagerMoodBar(g, bar.x(), bar.y(), bar.width(), bar.height(), (float) view.xpFraction(), view.xpPercent());
            }
            if (directRects.isEmpty()) {
                g.text(font, "―", stdBtn.x() + 4, row.y() + 6, McUiPalette.TEXT_MUTED, false);
            } else {
                for (int c = 0; c < directCommands.size() && c < directRects.size(); c++) {
                    Rect btn = directRects.get(c);
                    final String cmd = directCommands.get(c);
                    boolean btnHover = btn.contains(mouseX, mouseY);
                    McGuiChrome.drawStoneCard(g, btn.x(), btn.y(), btn.width(), btn.height(), btnHover, false, McUiPalette.ACCENT_NONE);
                    String label = trim("/" + cmd, Math.max(12, btn.width() - 4));
                    int lw = font.width(label);
                    g.text(font, label, btn.x() + Math.max(1, (btn.width() - lw) / 2), btn.y() + Math.max(2, (btn.height() - 8) / 2), McUiPalette.TEXT_PRIMARY, false);
                    clickBoxes.add(
                            new ClickBox(
                                    btn,
                                    LifeScreenHitTest.PRIORITY_INTERACTIVE,
                                    () -> sendDirectCommand(cmd)));
                }
            }
        }
    }

    private void renderSkillsTab(GuiGraphicsExtractor g, int mouseX, int mouseY, LifeScreenModel model) {
        int jobId = effectiveSelectedJob(model);
        LifeScreenModel.LifeRosterView view = model.rosterForJob(jobId).orElse(null);
        Rect header = layout.skills().headerWell();
        McGuiChrome.drawInsetWell(g, header.x(), header.y(), header.width(), header.height(), McUiPalette.WELL_BG);
        boolean evolved = view != null && LifeSkillLabels.isEvolved(view.level(), view.main());
        String headerRight = evolved ? "進化形：解禁中" : "進化形は Lv40＋メイン";
        int hrw = font.width(headerRight);
        // B-284: （メイン +20%）/（サブ XP 50%）tags are longer than the old labels, so
        // size the left text against the space left of the evolved-form note and
        // drop the rank title (then the level) only when the full line cannot fit,
        // keeping the tag fully visible instead of ellipsizing or overlapping.
        int headerLeftMaxW = Math.max(24, header.width() - hrw - 12);
        String headerLeft;
        if (view == null) {
            headerLeft = LifeJob.japaneseNameOf(jobId) + " ―";
        } else {
            headerLeft =
                    view.jobName() + " " + view.levelLabel() + " " + view.rankTitle() + view.mainTagLabel();
            if (font.width(headerLeft) > headerLeftMaxW) {
                headerLeft = view.jobName() + " " + view.levelLabel() + view.mainTagLabel();
            }
            if (font.width(headerLeft) > headerLeftMaxW) {
                headerLeft = view.jobName() + view.mainTagLabel();
            }
        }
        g.text(font, trim(headerLeft, headerLeftMaxW), header.x() + 4, header.y() + 4, McUiPalette.INK_PRIMARY, false);
        g.text(
                font,
                headerRight,
                header.right() - 4 - hrw,
                header.y() + 4,
                McUiPalette.INK_PRIMARY,
                false);
        if (header.height() >= 23) {
            g.text(
                    font,
                    trim("生活技キー：" + FuguCompanionClient.jobSkillKeyLabel(1) + " / " + FuguCompanionClient.jobSkillKeyLabel(2), Math.max(40, header.width() - 8)),
                    header.x() + 4,
                    header.y() + 15,
                    McUiPalette.INK_PRIMARY,
                    false);
        }

        // B-283 mastery well: rank/XP/CD, milestone chips, 極意パッシブ and the progress bar.
        Rect masteryWell = layout.skills().masteryWell();
        McGuiChrome.drawInsetWell(g, masteryWell.x(), masteryWell.y(), masteryWell.width(), masteryWell.height(), McUiPalette.WELL_BG);
        LifeScreenModel.MasteryView mastery =
                model.masteryForJob(jobId).orElseGet(() -> LifeScreenModel.MasteryView.zero(jobId));
        Rect masteryBar = layout.skills().masteryProgressBar();
        int masteryContentBottom = masteryBar.isEmpty() ? masteryWell.bottom() - 2 : masteryBar.y() - 2;
        int masteryY = masteryWell.y() + 3;
        String masteryXpLabel =
                mastery.isMaxRank()
                        ? "MAX 250,000"
                        : String.format(Locale.ROOT, "%,d/25,000", mastery.xpIntoRank());
        String masteryTitle =
                "達人マスタリー "
                        + mastery.rankLabel()
                        + "/10 "
                        + masteryXpLabel
                        + " CD -"
                        + mastery.cooldownReductionPercent()
                        + "%";
        String ultimateLabel = "称号『究極』";
        int masteryTitleMaxW = Math.max(40, masteryWell.width() - 8);
        if (mastery.ultimateUnlocked()) {
            masteryTitleMaxW = Math.max(40, masteryTitleMaxW - font.width(ultimateLabel) - 6);
        }
        g.text(
                font,
                trim(masteryTitle, masteryTitleMaxW),
                masteryWell.x() + 4,
                masteryY,
                McUiPalette.INK_PRIMARY,
                false);
        if (mastery.ultimateUnlocked() && masteryY + 8 <= masteryContentBottom) {
            int ultW = font.width(ultimateLabel);
            int ultX = masteryWell.right() - 4 - ultW;
            // Gold identity comes from the soft glow fill behind the label; the label
            // itself stays INK_PRIMARY (static) for AA contrast on WELL_BG. The glow
            // breathes slowly unless reduceMotion freezes it (fixed palette glow).
            g.fill(
                    ultX - 2,
                    masteryY - 1,
                    ultX + ultW + 3,
                    masteryY + 9,
                    FovClientSettings.reduceMotion()
                            ? McUiPalette.STALL_LANTERN_GLOW_INNER
                            : ultimateGlowColor());
            g.text(font, ultimateLabel, ultX, masteryY, McUiPalette.INK_PRIMARY, false);
        }
        int chipY = masteryY + 10;
        if (chipY + 10 <= masteryContentBottom) {
            int[] milestoneMs = {1, 2, 5, 8, 10};
            String[] milestoneLabels = {"M1 バッジ", "M2 極意I", "M5 極意II", "M8 極意レシピ", "M10 究極"};
            int chipX = masteryWell.x() + 4;
            int chipRight = masteryWell.right() - 4;
            for (int i = 0; i < milestoneMs.length; i++) {
                int remaining = chipRight - chipX;
                if (remaining < 14) {
                    break;
                }
                int chipW = Math.min(remaining, font.width(milestoneLabels[i]) + 8);
                boolean unlocked = mastery.milestoneUnlocked(milestoneMs[i]);
                int textColor =
                        unlocked ? McUiPalette.INK_DEEP_AMBER : McUiPalette.TEXT_ON_DISABLED;
                Rect chip = new Rect(chipX, chipY, chipW, 10);
                drawChip(
                        g,
                        chip,
                        milestoneLabels[i],
                        false,
                        !unlocked,
                        textColor,
                        unlocked ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
                chipX += chipW + 3;
            }
        }
        int passiveMasteryY = chipY + 11;
        if (passiveMasteryY + 8 <= masteryContentBottom) {
            String passiveValue = mastery.passiveValueLabel();
            if (mastery.passiveTier() > 0
                    && !passiveValue.isBlank()
                    && !passiveValue.startsWith("+")
                    && !"―".equals(passiveValue)) {
                passiveValue = "+" + passiveValue;
            }
            String passiveLine =
                    mastery.passiveTier() == 0
                            ? "極意パッシブ：" + mastery.passiveTierLabel()
                            : mastery.passiveTierLabel()
                                    + "："
                                    + mastery.passiveName()
                                    + " "
                                    + passiveValue;
            String proofLabel = "巨匠の証 " + mastery.proofCount();
            int passiveMaxW = Math.max(40, masteryWell.width() - 8);
            boolean drawProof = mastery.proofCount() > 0;
            if (drawProof) {
                passiveMaxW = Math.max(40, passiveMaxW - font.width(proofLabel) - 8);
            }
            g.text(
                    font,
                    trim(passiveLine, passiveMaxW),
                    masteryWell.x() + 4,
                    passiveMasteryY,
                    mastery.passiveTier() > 0 ? McUiPalette.INK_PRIMARY : McUiPalette.INK_SECONDARY,
                    false);
            if (drawProof) {
                int pw = font.width(proofLabel);
                g.text(
                        font,
                        proofLabel,
                        masteryWell.right() - 4 - pw,
                        passiveMasteryY,
                        McUiPalette.INK_PRIMARY,
                        false);
            }
        }
        if (!masteryBar.isEmpty() && masteryBar.width() > 0 && masteryBar.height() > 0) {
            McGuiChrome.drawVillagerMoodBar(
                    g, masteryBar.x(), masteryBar.y(), masteryBar.width(), masteryBar.height(),
                    (float) mastery.xpFraction(), mastery.xpPercent());
        }

        // B-283 weekly-trial well: full-width heading strip on top of the well,
        // with the 2 trial rows laid out below it (weeklyRowLayouts).
        Rect weeklyWell = layout.skills().weeklyWell();
        McGuiChrome.drawInsetWell(g, weeklyWell.x(), weeklyWell.y(), weeklyWell.width(), weeklyWell.height(), McUiPalette.WELL_BG);
        List<WeeklyRowLayout> weeklyLayouts = layout.skills().weeklyRowLayouts();
        List<LifeScreenModel.WeeklyTrialRowView> weeklyRows = model.weeklyTrial().rows();
        String weekKey = model.weeklyTrial().weekKey().isBlank() ? "―" : model.weeklyTrial().weekKey();
        String weeklyHeading = "週次 巨匠の試練 " + weekKey + " 月02:00更新";
        Rect weeklyHeadingRect = layout.skills().weeklyHeadingRect();
        if (!weeklyHeadingRect.isEmpty()) {
            g.text(
                    font,
                    trim(weeklyHeading, Math.max(20, weeklyHeadingRect.width() - 4)),
                    weeklyHeadingRect.x() + 2,
                    weeklyHeadingRect.y() + Math.max(1, (weeklyHeadingRect.height() - 8) / 2),
                    McUiPalette.INK_PRIMARY,
                    false);
        }
        for (int i = 0; i < weeklyLayouts.size(); i++) {
            WeeklyRowLayout wLayout = weeklyLayouts.get(i);
            Rect rowRect = wLayout.row();
            Rect bossBtn = wLayout.bossBtn();
            Rect xpBtn = wLayout.xpBtn();
            Rect claimBtn = wLayout.claimBtn();
            LifeScreenModel.WeeklyTrialRowView wView = i < weeklyRows.size() ? weeklyRows.get(i) : null;
            // Stone-card backing so the INK_* row text/buttons sit on CARD_BG with
            // AA contrast instead of directly on the WELL_BG surface.
            McGuiChrome.drawStoneCard(g, rowRect.x(), rowRect.y(), rowRect.width(), rowRect.height(), false, wView == null, McUiPalette.ACCENT_NONE);
            int textX = rowRect.x() + 4;
            int textMaxW = Math.max(24, bossBtn.x() - textX - 4);
            int textY = rowRect.y() + Math.max(1, (rowRect.height() - 8) / 2);
            if (textY + 8 > rowRect.bottom()) {
                textY = Math.max(rowRect.y() + 1, rowRect.bottom() - 9);
            }
            if (wView == null) {
                g.text(
                        font,
                        trim("メイン職 Lv100 で解放", textMaxW),
                        textX,
                        textY,
                        McUiPalette.INK_SECONDARY,
                        false);
                drawChip(g, bossBtn, "―", false, true);
                drawChip(g, xpBtn, "―", false, true);
                drawChip(g, claimBtn, "―", false, true);
                continue;
            }
            // Two-line row text (job name / short status+progress) fitted to the
            // ~131px left text area; labels come from the pure LifeSkillLabels
            // helper so the /2,000 progress and claim state never need trimming.
            LifeSkillLabels.WeeklyRowText weeklyText =
                    LifeSkillLabels.weeklyRowText(
                            wView.jobName(), wView.choice(), wView.status(), wView.progressXp());
            int statusColor =
                    wView.claimable()
                            ? McUiPalette.INK_GREEN
                            : wView.claimed()
                                    ? McUiPalette.INK_SECONDARY
                                    : McUiPalette.INK_PRIMARY;
            if (rowRect.height() >= 16) {
                g.text(
                        font,
                        trim(weeklyText.jobLine(), textMaxW),
                        textX,
                        rowRect.y() + 2,
                        McUiPalette.INK_PRIMARY,
                        false);
                g.text(
                        font,
                        trim(weeklyText.statusLine(), textMaxW),
                        textX,
                        rowRect.y() + 11,
                        statusColor,
                        false);
            } else {
                // Small screens: single-line fallback (trimmed combined label).
                g.text(
                        font,
                        trim(weeklyText.jobLine() + " " + weeklyText.statusLine(), textMaxW),
                        textX,
                        textY,
                        statusColor,
                        false);
            }
            final int weeklyJobId = wView.jobId();
            if (wView.choice() == LifeScreenModel.WeeklyTrialRowView.CHOICE_NONE) {
                boolean canChoose = wView.canChoose();
                drawChip(g, bossBtn, "①納品", bossBtn.contains(mouseX, mouseY), !canChoose);
                drawChip(g, xpBtn, "②XP", xpBtn.contains(mouseX, mouseY), !canChoose);
                drawChip(g, claimBtn, "―", false, true);
                if (canChoose) {
                    clickBoxes.add(
                            new ClickBox(
                                    bossBtn,
                                    LifeScreenHitTest.PRIORITY_INTERACTIVE,
                                    () -> {
                                        if (!requireInputOpen() || !allowDebouncedAction()) {
                                            return;
                                        }
                                        if (!LifeClientNetworking.sendWeeklyTrialAction(weeklyJobId, 0)) {
                                            setFeedback("送信できませんでした");
                                        } else {
                                            setFeedback("ボス加工品の納品を送信しました");
                                        }
                                    }));
                    clickBoxes.add(
                            new ClickBox(
                                    xpBtn,
                                    LifeScreenHitTest.PRIORITY_INTERACTIVE,
                                    () -> {
                                        if (!requireInputOpen() || !allowDebouncedAction()) {
                                            return;
                                        }
                                        if (!LifeClientNetworking.sendWeeklyTrialAction(weeklyJobId, 1)) {
                                            setFeedback("送信できませんでした");
                                        } else {
                                            setFeedback("週次試練の選択を送信しました");
                                        }
                                    }));
                }
            } else {
                drawChip(g, bossBtn, wView.isBossItemChoice() ? "①済" : "―", false, true);
                drawChip(g, xpBtn, wView.isJobXpChoice() ? "②済" : "―", false, true);
                String claimLabel =
                        wView.claimable() ? "受取" : wView.claimed() ? "受取済" : "未完了";
                drawChip(g, claimBtn, claimLabel, claimBtn.contains(mouseX, mouseY), !wView.claimable());
                if (wView.claimable()) {
                    clickBoxes.add(
                            new ClickBox(
                                    claimBtn,
                                    LifeScreenHitTest.PRIORITY_INTERACTIVE,
                                    () -> {
                                        if (!requireInputOpen() || !allowDebouncedAction()) {
                                            return;
                                        }
                                        if (!LifeClientNetworking.sendWeeklyTrialAction(weeklyJobId, 2)) {
                                            setFeedback("送信できませんでした");
                                        } else {
                                            setFeedback("週次報酬の受取を送信しました");
                                        }
                                    }));
                }
            }
        }

        Rect passiveWell = layout.skills().passiveWell();
        McGuiChrome.drawInsetWell(g, passiveWell.x(), passiveWell.y(), passiveWell.width(), passiveWell.height(), McUiPalette.WELL_BG);
        List<String> passives = LifeSkillLabels.passiveNames(jobId);
        List<Rect> passiveRows = layout.skills().passiveRows();
        for (int i = 0; i < passiveRows.size() && i < passives.size(); i++) {
            Rect r = passiveRows.get(i);
            McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), r.contains(mouseX, mouseY), false, McUiPalette.ACCENT_NONE);
            int passiveTextY = r.y() + Math.max(1, (r.height() - 8) / 2);
            String values = "現在 ―　次段階 ―";
            int valuesW = font.width(values);
            String passiveNameShown =
                    trim(passives.get(i), Math.max(24, r.width() - 8 - valuesW - 8));
            g.text(font, passiveNameShown, r.x() + 4, passiveTextY, McUiPalette.TEXT_PRIMARY, false);
            int valuesMaxW =
                    Math.max(20, r.right() - 4 - (r.x() + 4 + font.width(passiveNameShown)) - 4);
            String valuesShown = trim(values, valuesMaxW);
            g.text(
                    font,
                    valuesShown,
                    r.right() - 4 - font.width(valuesShown),
                    passiveTextY,
                    McUiPalette.TEXT_MUTED,
                    false);
        }

        Rect activeWell = layout.skills().activeWell();
        McGuiChrome.drawInsetWell(g, activeWell.x(), activeWell.y(), activeWell.width(), activeWell.height(), McUiPalette.WELL_BG);
        List<Rect> slots = layout.skills().skillSlotRects();
        for (int i = 0; i < slots.size(); i++) {
            Rect r = slots.get(i);
            int slot = i + 1;
            LifeScreenModel.SkillSlotView slotView =
                    model.skillSlotsForJob(jobId).stream().filter(s -> s.slot() == slot).findFirst().orElse(null);
            boolean unlocked = slotView != null ? slotView.unlocked() : slot == 1;
            int ord = slotView == null ? 0 : slotView.skillOrdinal();
            // Assigned skill id is job*2+ord; slot display uses that assigned ordinal's name.
            String skillName = LifeSkillLabels.skillName(LifeSkillLabels.resolvedSkillId(jobId, ord));
            boolean hovered = r.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered && unlocked, !unlocked, traderAccentForJob(jobId));
            int slotTitleY = r.y() + Math.max(1, Math.min(3, (r.height() - 8) / 2));
            int slotNameY = Math.min(slotTitleY + 10, Math.max(slotTitleY + 1, r.bottom() - 9));
            int slotStatusY =
                    r.height() >= 34 ? r.bottom() - 11 : Math.min(slotNameY + 10, Math.max(slotNameY + 1, r.bottom() - 9));
            g.text(font, trim("スロット" + slot + " [" + FuguCompanionClient.jobSkillKeyLabel(slot) + "]", Math.max(24, r.width() - 8)), r.x() + 4, slotTitleY, McUiPalette.TEXT_SECONDARY, false);
            if (slotNameY + 8 <= r.bottom()) {
                g.text(font, trim(skillName, Math.max(24, r.width() - 8)), r.x() + 4, slotNameY, unlocked ? McUiPalette.TEXT_PRIMARY : McUiPalette.TEXT_ON_DISABLED, false);
            }
            String status =
                    !unlocked
                            ? "Lv25で解放"
                            : evolved
                                    ? "進化形"
                                    : "通常形";
            if (slotStatusY > slotNameY && slotStatusY + 8 <= r.bottom()) {
                g.text(font, trim(status, Math.max(24, r.width() - 8)), r.x() + 4, slotStatusY, McUiPalette.TEXT_MUTED, false);
            }
            if (unlocked && slotView != null) {
                final int targetJob = jobId;
                final int targetSlot = slot;
                final int nextOrd = 1 - ord;
                clickBoxes.add(
                        new ClickBox(
                                r,
                                () -> {
                                    if (!requireInputOpen() || !allowDebouncedAction()) {
                                        return;
                                    }
                                    if (!LifeClientNetworking.sendAssignSkill(targetJob, targetSlot, nextOrd)) {
                                        setFeedback("割当を送信できませんでした");
                                    } else {
                                        setFeedback("スロット割当を送信しました");
                                    }
                                }));
            }
        }
    }

    private void renderQuestsTab(GuiGraphicsExtractor g, int mouseX, int mouseY, LifeScreenModel model) {
        List<Rect> rows = layout.quests().questRows();
        for (int i = 0; i < rows.size(); i++) {
            Rect row = rows.get(i);
            LifeScreenModel.QuestRowView view = model.questBySlot(i).orElse(null);
            McGuiChrome.drawStoneCard(
                    g, row.x(), row.y(), row.width(), row.height(), row.contains(mouseX, mouseY) && view != null,
                    view == null, traderAccentForJob(view == null ? i : view.jobId()));
            int btnW = 58;
            int textMaxW = Math.max(30, row.width() - btnW - 14);
            if (view == null) {
                g.text(font, trim("依頼 ―", textMaxW), row.x() + 4, row.y() + 4, McUiPalette.TEXT_MUTED, false);
                continue;
            }
            g.text(
                    font,
                    trim(view.tierLabel() + "・" + view.jobName() + "　" + view.statusLabel(), textMaxW),
                    row.x() + 4,
                    row.y() + 4,
                    McUiPalette.TEXT_PRIMARY,
                    false);
            g.text(
                    font,
                    trim(view.progress() + "/" + view.goal() + "　報酬 " + formatMinor(view.rewardMinor()) + " + " + view.rewardXp() + " XP", textMaxW),
                    row.x() + 4,
                    row.y() + 15,
                    McUiPalette.TEXT_PRICE_GOLD,
                    false);
            int barY = row.bottom() - 9;
            int barW = Math.max(20, row.width() - 8);
            McGuiChrome.drawVillagerMoodBar(g, row.x() + 4, barY, barW, 5, (float) view.progressFraction(), (int) Math.round(view.progressFraction() * 100));

            Rect claimBtn = new Rect(row.right() - btnW - 4, row.y() + 4, btnW, 16);
            drawChip(g, claimBtn, "受取", claimBtn.contains(mouseX, mouseY), !view.claimable());
            if (view.claimable()) {
                final int slot = view.slot();
                clickBoxes.add(
                        new ClickBox(
                                claimBtn,
                                () -> {
                                    if (!requireInputOpen() || !allowDebouncedAction()) {
                                        return;
                                    }
                                    if (!LifeClientNetworking.sendQuestClaim(slot)) {
                                        setFeedback("受取を送信できませんでした");
                                    } else {
                                        setFeedback("依頼受取を送信しました");
                                    }
                                }));
            }
            Rect rerollBtn = new Rect(row.right() - btnW - 4, row.y() + 24, btnW, 16);
            drawChip(g, rerollBtn, "リロール", rerollBtn.contains(mouseX, mouseY), !view.rerollable());
            if (view.rerollable()) {
                final int slot = view.slot();
                clickBoxes.add(
                        new ClickBox(
                                rerollBtn,
                                () -> {
                                    if (!requireInputOpen() || !allowDebouncedAction()) {
                                        return;
                                    }
                                    if (!LifeClientNetworking.sendQuestReroll(slot)) {
                                        setFeedback("リロールを送信できませんでした");
                                    } else {
                                        setFeedback("依頼リロールを送信しました");
                                    }
                                }));
            }
        }
        Rect resetInfo = layout.quests().resetInfoRect();
        String resetText =
                "日次リセット 02:00（東京）"
                        + (model.dayKey().isBlank() ? "" : "　" + model.dayKey());
        g.text(font, trim(resetText, Math.max(30, resetInfo.width() - 4)), resetInfo.x() + 2, resetInfo.y() + 5, McUiPalette.TEXT_SECONDARY, false);
        Rect footerReroll = layout.quests().rerollBtn();
        drawChip(g, footerReroll, "1日1回リロール", false, true);
    }

    private void renderEconomyTab(GuiGraphicsExtractor g, int mouseX, int mouseY, LifeScreenModel model) {
        LifeScreenModel.EconomyView economy = model.economy();
        Rect summary = layout.economy().summaryWell();
        McGuiChrome.drawInsetWell(g, summary.x(), summary.y(), summary.width(), summary.height(), McUiPalette.WELL_BG);
        List<Rect> rows = layout.economy().summaryRows();
        String[] labels = {
            "本日の収入（税引前）", "税金（" + economy.taxTierLabel() + "）", "手取り"
        };
        String[] values = {
            formatMinor(economy.dailyGrossMinor()),
            formatMinor(economy.dailyTaxMinor()),
            formatMinor(economy.netMinor())
        };
        for (int i = 0; i < rows.size(); i++) {
            Rect r = rows.get(i);
            g.text(font, labels[i], r.x() + 4, r.y() + 4, McUiPalette.INK_PRIMARY, false);
            int vw = font.width(values[i]);
            g.text(font, values[i], r.right() - 4 - vw, r.y() + 4, i == 1 ? McUiPalette.TEXT_DANGER : McUiPalette.TEXT_PRICE_GOLD, false);
        }
        if (!rows.isEmpty()) {
            Rect last = rows.get(rows.size() - 1);
            Rect treasury = new Rect(last.right() - 98, last.bottom() - 19, 94, 16);
            drawChip(g, treasury, "国庫 /treasury", treasury.contains(mouseX, mouseY), false);
            clickBoxes.add(new ClickBox(treasury, () -> sendDirectCommand("treasury")));
        }

        Rect gauge = layout.economy().gaugeWell();
        McGuiChrome.drawInsetWell(g, gauge.x(), gauge.y(), gauge.width(), gauge.height(), McUiPalette.WELL_BG);
        int gx = gauge.x() + 6;
        int gw = Math.max(30, gauge.width() - 12);
        g.text(font, trim("非課税枠 0〜15,000 C（" + economy.taxTierLabel() + "）", gw), gx, gauge.y() + 3, McUiPalette.INK_PRIMARY, false);
        McGuiChrome.drawVillagerMoodBar(g, gx, gauge.y() + 13, gw, 6, (float) economy.tier1ProgressFraction(), (int) Math.round(economy.tier1ProgressFraction() * 100));
        g.text(font, trim("5%枠 15,000〜50,000 C（超過分 10%）", gw), gx, gauge.y() + 22, McUiPalette.INK_PRIMARY, false);
        McGuiChrome.drawVillagerMoodBar(g, gx, gauge.y() + 32, gw, 6, (float) economy.tier2ProgressFraction(), (int) Math.round(economy.tier2ProgressFraction() * 100));
        String boostNote = economy.hasPendingSwitch() ? "メイン切替保留中" : "国庫ブーストはサーバーで判定されます";
        g.text(font, trim(boostNote, gw), gx, gauge.y() + 41, McUiPalette.TEXT_SECONDARY, false);

        // Settings toggles (FLK1 TOGGLE_SETTING) in the bottom strip.
        Rect strip = layout.economy().treasuryBtn();
        int gap = 2;
        int chipW = Math.max(20, (strip.width() - gap * 3) / 4);
        LifeScreenModel.SettingsFlagsView settings = model.settings();
        String[] chipLabels = {
            "HUD表示 " + (settings.hudEnabled() ? "ON" : "OFF"),
            "ワンド " + settings.wandModeLabel(),
            "自動拒否 " + (settings.autoConsentDeny() ? "ON" : "OFF"),
            "ピン " + settings.pinnedSlotLabel()
        };
        int[] settingKeys = {1, 2, 3, 4};
        int[] desired = {
            settings.hudEnabled() ? 0 : 1,
            (settings.wandPreviewMode() + 1) % 3,
            settings.autoConsentDeny() ? 0 : 1,
            nextPinnedSlot(settings.pinnedQuestSlot())
        };
        for (int i = 0; i < 4; i++) {
            Rect chip = new Rect(strip.x() + i * (chipW + gap), strip.y(), chipW, strip.height());
            drawChip(g, chip, chipLabels[i], chip.contains(mouseX, mouseY), false);
            final int key = settingKeys[i];
            final int value = desired[i];
            clickBoxes.add(
                    new ClickBox(
                            chip,
                            () -> {
                                if (!requireInputOpen() || !allowDebouncedAction()) {
                                    return;
                                }
                                if (!LifeClientNetworking.sendToggleSetting(key, value)) {
                                    setFeedback("設定を送信できませんでした");
                                } else {
                                    setFeedback("設定変更を送信しました");
                                }
                            }));
        }
    }

    private static int nextPinnedSlot(int current) {
        return switch (current) {
            case -1 -> 0;
            case 0 -> 1;
            case 1 -> 2;
            default -> -1;
        };
    }

    private void renderMilestonesTab(GuiGraphicsExtractor g, int mouseX, int mouseY, LifeScreenModel model) {
        // B-283 達人図鑑 (35 cells) on top; the milestone list below stays scrollable.
        Rect codexWell = layout.milestones().codexWell();
        McGuiChrome.drawInsetWell(g, codexWell.x(), codexWell.y(), codexWell.width(), codexWell.height(), McUiPalette.WELL_BG);
        List<Rect> codexCells = layout.milestones().codexCells();
        String codexHeading =
                "達人図鑑 " + model.totalCodexUnlocked() + "/35　巨匠の証 " + model.totalProofCount();
        g.text(
                font,
                trim(codexHeading, Math.max(30, codexWell.width() - 8)),
                codexWell.x() + 4,
                codexWell.y() + 2,
                McUiPalette.INK_PRIMARY,
                false);
        if (!codexCells.isEmpty()) {
            Rect firstCell = codexCells.get(0);
            int colY = Math.max(codexWell.y() + 10, firstCell.y() - 9);
            if (colY + 8 <= firstCell.y()) {
                for (int slot = 0; slot < LifeScreenModel.CodexJobView.SLOT_COUNT; slot++) {
                    if (slot >= codexCells.size()) {
                        break;
                    }
                    Rect cell = codexCells.get(slot);
                    String label = LifeScreenModel.CodexJobView.slotShortLabel(slot);
                    int lw = font.width(label);
                    g.text(
                            font,
                            label,
                            cell.x() + Math.max(1, (cell.width() - lw) / 2),
                            colY,
                            McUiPalette.INK_PRIMARY,
                            false);
                }
            }
            int leftMarginW = firstCell.x() - codexWell.x();
            if (leftMarginW >= 14) {
                int maxLabelX = codexWell.x() + leftMarginW - 2;
                for (int job = 0; job < 7; job++) {
                    int firstIdx = job * LifeScreenModel.CodexJobView.SLOT_COUNT;
                    if (firstIdx >= codexCells.size()) {
                        break;
                    }
                    Rect cell = codexCells.get(firstIdx);
                    int labelY = cell.y() + Math.max(1, (cell.height() - 8) / 2);
                    int labelX = codexWell.x() + 2;
                    String shortName = trim(codexShortJobName(job), Math.max(10, maxLabelX - labelX));
                    g.text(font, shortName, labelX, labelY, McUiPalette.INK_PRIMARY, false);
                    labelX += font.width(shortName);
                    LifeScreenModel.CodexJobView codexView = model.codexForJob(job).orElse(null);
                    if (codexView != null) {
                        String[] decoLabels = {" 称", " バ", " 粒"};
                        boolean[] decoUnlocked = {
                            codexView.titleUnlocked(), codexView.badgeUnlocked(), codexView.particleUnlocked()
                        };
                        int[] decoColors = {
                            McUiPalette.INK_PRIMARY, McUiPalette.INK_PRIMARY, McUiPalette.INK_PRIMARY
                        };
                        for (int d = 0; d < decoLabels.length; d++) {
                            if (!decoUnlocked[d]) {
                                continue;
                            }
                            int dw = font.width(decoLabels[d]);
                            if (labelX + dw > maxLabelX) {
                                continue;
                            }
                            g.text(font, decoLabels[d], labelX, labelY, decoColors[d], false);
                            labelX += dw;
                        }
                    }
                }
            }
            for (int i = 0; i < codexCells.size() && i < 35; i++) {
                Rect cell = codexCells.get(i);
                int job = i / LifeScreenModel.CodexJobView.SLOT_COUNT;
                int slot = i % LifeScreenModel.CodexJobView.SLOT_COUNT;
                LifeScreenModel.CodexJobView codexView = model.codexForJob(job).orElse(null);
                boolean unlocked = codexView != null && codexView.slotUnlocked(slot);
                McGuiChrome.drawStoneCard(
                        g, cell.x(), cell.y(), cell.width(), cell.height(), false, !unlocked,
                        unlocked ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.ACCENT_NONE);
                // Small screens can squeeze cells below one text line: keep the
                // card/border but skip the symbol so it cannot bleed into neighbours.
                if (cell.height() < 9) {
                    // Symbol omitted on sub-text-line cells (see above).
                } else {
                    String symbol = trim(unlocked ? "●" : "○", Math.max(6, cell.width() - 4));
                    int sw = font.width(symbol);
                    g.text(
                            font,
                            symbol,
                            cell.x() + Math.max(1, (cell.width() - sw) / 2),
                            cell.y() + Math.max(1, (cell.height() - 8) / 2),
                            unlocked ? McUiPalette.INK_DEEP_AMBER : McUiPalette.TEXT_ON_DISABLED,
                            false);
                }
            }
        }

        Rect listWell = layout.milestones().listWell();
        McGuiChrome.drawInsetWell(g, listWell.x(), listWell.y(), listWell.width(), listWell.height(), McUiPalette.WELL_BG);
        List<LifeScreenModel.MilestoneRowView> ordered = new ArrayList<>(model.milestones());
        ordered.sort(
                Comparator.comparingInt((LifeScreenModel.MilestoneRowView m) -> m.claimable() ? 0 : 1)
                        .thenComparingInt(LifeScreenModel.MilestoneRowView::jobId)
                        .thenComparingInt(LifeScreenModel.MilestoneRowView::milestoneLevel));
        List<Rect> rows = layout.milestones().milestoneRows();
        LifeMilestoneScrollMath.Window window =
                LifeMilestoneScrollMath.window(
                        milestoneScrollOffset, ordered.size(), Math.max(1, rows.size()));
        milestoneScrollOffset = window.offset();
        if (ordered.isEmpty()) {
            g.text(font, "マイルストーンはまだありません ―", listWell.x() + 4, listWell.y() + 4, McUiPalette.TEXT_SECONDARY, false);
        }
        for (int v = 0; v < rows.size() && window.start() + v < window.endExclusive(); v++) {
            Rect row = rows.get(v);
            LifeScreenModel.MilestoneRowView view = ordered.get(window.start() + v);
            McGuiChrome.drawStoneCard(
                    g, row.x(), row.y(), row.width(), row.height(), row.contains(mouseX, mouseY) && view.claimable(),
                    false, traderAccentForJob(view.jobId()));
            int btnW = 54;
            int textMaxW = Math.max(30, row.width() - btnW - 12);
            g.text(
                    font,
                    trim(view.jobName() + " Lv" + view.milestoneLevel() + " 達成報酬", textMaxW),
                    row.x() + 4,
                    row.y() + 2,
                    McUiPalette.TEXT_PRIMARY,
                    false);
            // B-284: a reached Lv60+ milestone on a non-main job is shown as
            // メイン限定 (the server keeps it LOCKED); claimable stays false.
            LifeScreenModel.LifeRosterView roster =
                    model.rosterForJob(view.jobId()).orElse(null);
            String statusText = view.statusLabel(roster);
            g.text(
                    font,
                    trim(formatMinor(view.rewardMinor()) + "　" + statusText, textMaxW),
                    row.x() + 4,
                    Math.min(row.bottom() - 9, row.y() + Math.max(11, row.height() - 10)),
                    view.claimable() ? McUiPalette.TEXT_PRICE_GOLD : McUiPalette.TEXT_SECONDARY,
                    false);
            Rect claimBtn = new Rect(row.right() - btnW - 4, row.y() + Math.max(2, (row.height() - 16) / 2), btnW, 16);
            drawChip(g, claimBtn, "受取", claimBtn.contains(mouseX, mouseY), !view.claimable());
            if (view.claimable()) {
                final int jobId = view.jobId();
                final int level = view.milestoneLevel();
                clickBoxes.add(
                        new ClickBox(
                                claimBtn,
                                () -> {
                                    if (!requireInputOpen() || !allowDebouncedAction()) {
                                        return;
                                    }
                                    if (!LifeClientNetworking.sendMilestoneClaim(jobId, level)) {
                                        setFeedback("受取を送信できませんでした");
                                    } else {
                                        setFeedback("マイルストーン受取を送信しました");
                                    }
                                }));
            }
        }
        Rect footer = layout.milestones().footerBar();
        McGuiChrome.drawParchmentSpeechBox(g, footer.x(), footer.y(), footer.width(), footer.height(), footer.x() + 10, false, false);
        String footerText =
                LifeMilestoneScrollMath.positionLabel(window)
                        + " ホイール "
                        + LifeMilestoneScrollMath.MAIN_ONLY_FOOTER_NOTE
                        + " 工房Wave4予定";
        g.text(
                font,
                trim(footerText, Math.max(30, footer.width() - 8)),
                footer.x() + 4,
                footer.y() + Math.max(2, (footer.height() - 8) / 2),
                McUiPalette.INK_SECONDARY,
                false);
    }

    private void renderConsentBar(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        LifeConsentClientState consent = LifeClientState.get().consentState();
        // Hide entries this client already responded to and whose ACTION_RESULT
        // resolved them locally (no CONSENT_STATUS reaches the beneficiary).
        Map<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> active =
                new LinkedHashMap<>();
        for (Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> e :
                consent.activeByBindingKey().entrySet()) {
            if (!LifeClientState.get().isConsentLocallyResolved(e.getValue().consentId())) {
                active.put(e.getKey(), e.getValue());
            }
        }
        if (active.isEmpty() || layout == null) {
            return;
        }
        UUID localId = localPlayerUuid();
        var chosenOpt = LifeConsentBarLogic.chooseForDisplay(active, localId);
        if (chosenOpt.isEmpty()) {
            return;
        }
        Map.Entry<LifeConsentClientState.BindingKey, LifeConsentClientState.TrackedConsentEntry> chosen =
                chosenOpt.get();
        Rect content = layout.contentRect();
        int barH = 26;
        Rect bar = new Rect(content.x(), content.bottom() - barH, content.width(), barH);
        g.fill(bar.x(), bar.y(), bar.right(), bar.bottom(), McUiPalette.MICRO_TAG_BG);
        g.outline(bar.x(), bar.y(), bar.width(), bar.height(), McUiPalette.TAB_ACTIVE_GOLD);
        LifeConsentClientState.BindingKey key = chosen.getKey();
        LifeConsentClientState.TrackedConsentEntry entry = chosen.getValue();
        String skill = LifeSkillLabels.skillName(
                LifeSkillLabels.resolvedSkillId(key.jobId(), Math.max(0, key.slot() - 1)));
        String stateLabel =
                switch (entry.consentState()) {
                    case 1 -> "確認待ち";
                    case 2 -> "承認済み";
                    case 8 -> "継続中";
                    default -> "同意" + entry.consentState();
                };
        String line = "同意 " + stateLabel + "：" + LifeJob.japaneseNameOf(key.jobId()) + " " + skill + "（スロット" + key.slot() + "）";
        // Approve/deny/revoke are beneficiary-only: the caster's own pending entry
        // (and an unknown local player) gets the status text with no buttons at all.
        boolean canAct =
                LifeConsentBarLogic.canAct(localId, key.beneficiaryUuid(), entry.consentState());
        int btnW = 56;
        int buttons = !canAct ? 0 : entry.consentState() == 1 ? 2 : 1;
        int textMaxW = Math.max(30, bar.width() - buttons * (btnW + 3) - 10);
        g.text(font, trim(line, textMaxW), bar.x() + 4, bar.y() + 4, McUiPalette.DARK_TEXT_PRIMARY, true);
        long remainingMs = entry.expiresAtMs() - System.currentTimeMillis();
        boolean pendingExpired =
                entry.consentState() == 1 && entry.expiresAtMs() > 0L && remainingMs <= 0L;
        String expiryLine =
                entry.expiresAtMs() <= 0L
                        ? "期限： ―"
                        : remainingMs <= 0L
                                ? "期限切れ（サーバー時刻）"
                                : "期限まで残り"
                                        + (remainingMs / 60_000L)
                                        + "分"
                                        + ((remainingMs % 60_000L) / 1_000L)
                                        + "秒";
        g.text(font, trim(expiryLine, textMaxW), bar.x() + 4, bar.y() + 15, McUiPalette.DARK_TEXT_MUTED, true);
        if (!canAct) {
            return;
        }
        if (entry.consentState() == 1) {
            Rect approve = new Rect(bar.right() - (btnW + 3) * 2 - 4, bar.y() + 5, btnW, 16);
            Rect deny = new Rect(bar.right() - btnW - 4, bar.y() + 5, btnW, 16);
            drawChip(g, approve, "承認", approve.contains(mouseX, mouseY), pendingExpired);
            drawChip(g, deny, "拒否", deny.contains(mouseX, mouseY), pendingExpired);
            if (!pendingExpired) {
                clickBoxes.add(
                        new ClickBox(
                                approve,
                                LifeScreenHitTest.PRIORITY_INTERACTIVE,
                                () -> sendConsent(key, 1)));
                clickBoxes.add(
                        new ClickBox(
                                deny,
                                LifeScreenHitTest.PRIORITY_INTERACTIVE,
                                () -> sendConsent(key, 2)));
            }
        } else {
            Rect revoke = new Rect(bar.right() - btnW - 4, bar.y() + 5, btnW, 16);
            drawChip(g, revoke, "撤回", revoke.contains(mouseX, mouseY), false);
            clickBoxes.add(
                    new ClickBox(
                            revoke, LifeScreenHitTest.PRIORITY_INTERACTIVE, () -> sendConsent(key, 3)));
        }
    }

    private void drawChip(GuiGraphicsExtractor g, Rect r, String label, boolean hovered, boolean disabled) {
        drawChip(
                g,
                r,
                label,
                hovered,
                disabled,
                disabled ? McUiPalette.TEXT_ON_DISABLED : McUiPalette.TEXT_PRIMARY,
                McUiPalette.ACCENT_NONE);
    }

    private void drawChip(
            GuiGraphicsExtractor g,
            Rect r,
            String label,
            boolean hovered,
            boolean disabled,
            int textColor,
            int accentRibbonArgb) {
        McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.width(), r.height(), hovered && !disabled, disabled, accentRibbonArgb);
        String shown = trim(label, Math.max(10, r.width() - 4));
        int tw = font.width(shown);
        g.text(
                font,
                shown,
                r.x() + Math.max(1, (r.width() - tw) / 2),
                r.y() + Math.max(1, (r.height() - 8) / 2),
                textColor,
                false);
    }

    /**
     * Soft non-neon gold glow behind the M10 ultimate title (the title text itself is
     * static INK_PRIMARY on WELL_BG for AA contrast). With {@code reduceMotion}
     * (F9 low-motion) the glow is the fixed palette tint; otherwise its alpha
     * breathes slowly between muted shades (no flashing).
     */
    private static int ultimateGlowColor() {
        if (FovClientSettings.reduceMotion()) {
            return McUiPalette.STALL_LANTERN_GLOW_INNER;
        }
        double wave = Math.sin(System.currentTimeMillis() / 450.0);
        int alpha = (int) Math.round(0x38 + 0x14 * wave);
        alpha = Math.max(0x20, Math.min(0x4C, alpha));
        return (alpha << 24) | (McUiPalette.STALL_LANTERN_GLOW_INNER & 0x00FFFFFF);
    }

    /** Short job names fitted to the codex left margin (採掘/農林/漁師/鍛冶/錬金/建築/探検). */
    private static String codexShortJobName(int jobId) {
        return switch (jobId) {
            case 0 -> "採掘";
            case 1 -> "農林";
            case 2 -> "漁師";
            case 3 -> "鍛冶";
            case 4 -> "錬金";
            case 5 -> "建築";
            default -> "探検";
        };
    }

    // ------------------------------------------------------------------ input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        clearStaleTransition();
        if (transitioningOut) {
            return false;
        }
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() != GLFW.GLFW_MOUSE_BUTTON_LEFT || layout == null) {
            return false;
        }
        double mx = event.x();
        double my = event.y();
        List<LifeScreenHitTest.Entry> entries = new ArrayList<>(clickBoxes.size());
        for (ClickBox cb : clickBoxes) {
            entries.add(new LifeScreenHitTest.Entry(cb.rect(), cb.priority(), ""));
        }
        int hit = LifeScreenHitTest.pickIndex(entries, mx, my);
        if (hit < 0) {
            return false;
        }
        clickBoxes.get(hit).onClick().run();
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        clearStaleTransition();
        if (transitioningOut || layout == null || scrollY == 0.0) {
            return false;
        }
        if (LifeTab.fromIndex(activeTab) != LifeTab.MILESTONES) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        int pageSize = Math.max(1, layout.milestones().milestoneRows().size());
        milestoneScrollOffset =
                LifeMilestoneScrollMath.scrolledOffset(
                        milestoneScrollOffset, model.milestones().size(), pageSize, scrollY);
        return true;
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
        LifeClientNetworking.noteManualClose();
        LifeClientState.get().noteScreenClosed();
        closeNotified = true;
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        LifeClientState.get().noteScreenRemoved();
        closeNotified = true;
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ------------------------------------------------------------------ actions

    private void onBackToMenu() {
        clearStaleTransition();
        if (transitioningOut) {
            return;
        }
        Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
        // B-237 contract: the close bookkeeping runs only as the confirmed-exit hook after the
        // matching OPEN_MENU success arrives; never close this screen before that confirmation.
        HubClientMod.requestOpenMenuEntry(
                mc,
                this,
                "life",
                () -> true,
                () -> {
                    transitioningOut = true;
                    transitioningOutSinceMs = System.currentTimeMillis();
                    closeNotified = true;
                    LifeClientNetworking.noteManualClose();
                });
    }

    private boolean allowDebouncedAction() {
        long now = System.currentTimeMillis();
        if (now - lastActionClickMs < ACTION_DEBOUNCE_MS) {
            return false;
        }
        lastActionClickMs = now;
        return true;
    }

    private boolean requireInputOpen() {
        if (!LifeClientState.get().isInputOpen()) {
            setFeedback("状態が同期されていません（少し待ってください）");
            return false;
        }
        return true;
    }

    private void setFeedback(String message) {
        localFeedback = message == null ? "" : message;
    }

    private void onToggleMain(int jobId, LifeScreenModel.LifeRosterView view) {
        if (view == null) {
            setFeedback("生活職データがまだ届いていません");
            return;
        }
        if (!requireInputOpen() || !allowDebouncedAction()) {
            return;
        }
        List<Integer> mains = new ArrayList<>(LifeClientState.get().screenModel().mainJobIds());
        if (mains.contains(jobId)) {
            mains.remove(Integer.valueOf(jobId));
        } else if (mains.size() >= 2) {
            setFeedback("メイン専門職は最大2職までです");
            return;
        } else {
            mains.add(jobId);
        }
        if (!LifeClientNetworking.sendSwitchMainJobs(mains)) {
            setFeedback("メイン切替を送信できませんでした");
        } else {
            setFeedback("メイン切替を送信しました");
        }
    }

    /** Local player UUID, or {@code null} when unavailable (beneficiary checks then fail safe). */
    private static UUID localPlayerUuid() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null) {
            return null;
        }
        return mc.player.getUUID();
    }

    private void sendConsent(LifeConsentClientState.BindingKey key, int decision) {
        // Defence in depth behind the render-time gating: never send a consent
        // response unless the local player is this entry's beneficiary.
        LifeConsentClientState.TrackedConsentEntry entry =
                key == null ? null : LifeClientState.get().consentState().activeEntry(key);
        if (entry == null
                || !LifeConsentBarLogic.canAct(
                        localPlayerUuid(), key.beneficiaryUuid(), entry.consentState())) {
            setFeedback("同意応答を送信できませんでした");
            return;
        }
        if (!allowDebouncedAction()) {
            return;
        }
        if (!LifeClientNetworking.sendConsentResponse(key, decision)) {
            setFeedback("同意応答を送信できませんでした");
        } else {
            setFeedback("同意応答を送信しました");
        }
    }

    private void sendDirectCommand(String commandWithoutSlash) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getConnection() == null) {
            setFeedback("コマンドを送信できませんでした");
            return;
        }
        mc.getConnection().sendCommand(commandWithoutSlash);
        setFeedback("コマンド送信：/" + commandWithoutSlash);
        // HubMenuScreen pattern: send first, then close this screen (onClose records
        // the manual close) so the destination Companion screen opened in response to
        // the command is not blocked by the still-open life screen.
        onClose();
    }

    // ------------------------------------------------------------------ helpers

    private static int traderAccentForJob(int jobId) {
        String id =
                switch (jobId) {
                    case 0 -> "ores";
                    case 1 -> "food";
                    case 3 -> "weapons";
                    case 4 -> "potion";
                    case 5 -> "blocks";
                    default -> "general";
                };
        return McUiPalette.traderAccent(id);
    }

    static String formatMinor(long minor) {
        long safe = Math.max(0L, minor);
        long whole = safe / 100L;
        long frac = safe % 100L;
        String grouped = String.format(Locale.ROOT, "%,d", whole);
        return frac == 0L ? grouped + " C" : grouped + "." + String.format(Locale.ROOT, "%02d", frac) + " C";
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
            return font.plainSubstrByWidth(text, maxWidth, false);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}

package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.LauncherLayout;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeScreenCloseGuard;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.LoungeSnapshot.LauncherView;
import dev.fugu.companion.client.lounge.LoungeSnapshot.StatRow;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.FeltPalette;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dedicated Stone & Mahogany Companion Launcher UI for Billiards, Darts, Card Table, and
 * Luxury Poker Table ({@code MINECRAFT-UI-DESIGN-SYSTEM.md} v2, 1.0x Japanese text).
 */
public final class FuguLoungeScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final long[] STAKE_COINS = {0L, 100L, 500L, 1_000L, 5_000L};
    private static final long[] POKER_SMALL_BLINDS = {10L, 50L, 250L};
    private static final long[] POKER_BUY_INS = {1_000L, 5_000L, 10_000L};

    private record HitZone(Rect rect, Runnable action, boolean enabled) {}

    private record ModeOption(String key, String label, String sub) {}

    private final Screen parent;
    private final List<HitZone> hitZones = new ArrayList<>();
    private LoungeSnapshot snapshot;
    private LauncherLayout layout;
    private String localTab = "PLAY";
    private final LoungeScreenCloseGuard closeGuard = new LoungeScreenCloseGuard();
    private boolean renderWarned;
    private long pickupConfirmUntilMs;
    private long pickupConfirmArmedAtMs;

    public FuguLoungeScreen(Screen parent) {
        super(Component.literal("ラウンジ"));
        this.parent = parent;
        this.snapshot = LoungeClientState.get().current();
        if (this.snapshot != null) {
            this.closeGuard.setGeneration(this.snapshot.statusBannerSeq());
            if (!this.snapshot.activeTab().isBlank()) {
                this.localTab = normalizeTab(this.snapshot.activeTab());
            }
        }
    }

    public void markServerClosed() {
        this.closeGuard.markServerClosed();
    }

    public boolean isServerClosed() {
        return this.closeGuard.isServerClosed();
    }

    public LoungeScreenCloseGuard closeGuard() {
        return this.closeGuard;
    }

    public LoungeSnapshot currentSnapshot() {
        return snapshot == null ? LoungeSnapshot.EMPTY : snapshot;
    }

    public void onSnapshotUpdated(LoungeSnapshot updated) {
        if (updated == null) {
            return;
        }
        this.snapshot = updated;
        this.closeGuard.setGeneration(updated.statusBannerSeq());
        if (!updated.activeTab().isBlank()) {
            this.localTab = normalizeTab(updated.activeTab());
        }
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = LoungeClientState.get().current();
        }
        layout = LoungeCardLayoutMath.computeLauncherLayout(width, height);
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
            if (snapshot == null) {
                snapshot = LoungeClientState.get().current();
            }
            if (layout == null || layout.panel().w() <= 0) {
                layout = LoungeCardLayoutMath.computeLauncherLayout(width, height);
            }
            hitZones.clear();

            Rect panel = layout.panel();
            McGuiChrome.drawTexturedContainerPanel(
                    g, panel.x(), panel.y(), panel.w(), panel.h());

            renderHeader(g, mouseX, mouseY);
            renderTabs(g, mouseX, mouseY);

            switch (localTab) {
                case "CUSTOM" -> renderCustomTab(g, mouseX, mouseY);
                case "STATS" -> renderStatsTab(g, mouseX, mouseY);
                default -> renderPlayTab(g, mouseX, mouseY);
            }

            renderFooter(g);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguLoungeScreen render failed", t);
            }
        }
    }

    private void renderHeader(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect h = layout.header();
        McGuiChrome.drawWoodHeaderBar(
                g, h.x(), h.y(), h.w(), h.h(), LoungeCardRenderer.BRASS_TRIM);

        Rect closeR = layout.closeButton();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, closeR, "×", closeR.contains(mouseX, mouseY), true, false, 0xFF7B2626);
        hitZones.add(new HitZone(closeR, this::onClose, true));

        Rect classicR = layout.classicButton();
        boolean canClassic = !snapshot.installId().isEmpty();
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                classicR,
                "旧GUI",
                canClassic && classicR.contains(mouseX, mouseY),
                canClassic,
                false,
                0xFF5A4634);
        hitZones.add(
                new HitZone(
                        classicR,
                        () -> {
                            playClick();
                            LoungeNetworking.sendAction(LoungeAction.openClassic(snapshot.installId()));
                        },
                        canClassic));

        Rect baseBalR = layout.balanceBadge();
        String balStr = "所持: " + String.format(Locale.US, "%,dC", snapshot.playerBalanceMinor() / 100L);
        int balRight = classicR.x() - 3;
        int titleX = h.x() + 9;
        int minTitleReserve = Math.min(96, Math.max(48, (balRight - titleX) / 3));
        int maxBalW = Math.max(baseBalR.w(), balRight - (titleX + minTitleReserve));
        int balW = Math.max(baseBalR.w(), Math.min(maxBalW, font.width(balStr) + 12));
        Rect balR = new Rect(balRight - balW, baseBalR.y(), balW, baseBalR.h());
        McGuiChrome.drawDarkCounter(g, balR.x(), balR.y(), balR.w(), balR.h());
        g.text(
                font,
                LoungeCardRenderer.trim(font, balStr, Math.max(12, balR.w() - 10)),
                balR.x() + 5,
                balR.y() + Math.max(2, (balR.h() - 8) / 2),
                McUiPalette.DARK_GOLD,
                true);

        // B-237 back-to-menu: panel top band, or header left of the right element group.
        Rect panel = layout.panel();
        int rightReserved = h.right() - balR.x() + 4;
        BackToMenuButtonMath.Rect backRect =
                BackToMenuButtonMath.floatingOrHeader(
                        width,
                        height,
                        panel.x(),
                        panel.y(),
                        panel.w(),
                        18,
                        h.x(),
                        h.y(),
                        h.w(),
                        h.h(),
                        rightReserved);
        boolean backInHeader = false;
        if (!backRect.isEmpty()) {
            boolean raidLocked = HubMenuReturnGuard.isRaidLocked();
            boolean hovered = backRect.contains(mouseX, mouseY);
            HubBackButtons.drawStoneBackButton(
                    g,
                    font,
                    backRect.x(),
                    backRect.y(),
                    backRect.width(),
                    backRect.height(),
                    hovered,
                    !raidLocked);
            hitZones.add(
                    new HitZone(
                            new Rect(
                                    backRect.x(),
                                    backRect.y(),
                                    backRect.width(),
                                    backRect.height()),
                            () ->
                                    HubBackButtons.triggerReturn(
                                            this, "lounge", () -> true, this::notifyCloseOnce),
                            true));
            if (hovered && raidLocked) {
                g.setComponentTooltipForNextFrame(
                        font,
                        List.of(Component.literal(HubMenuReturnGuard.lockReason(this))),
                        mouseX,
                        mouseY);
            }
            backInHeader = backRect.y() >= h.y() && backRect.y() < h.bottom();
        }

        int titleMaxW = Math.max(24, balR.x() - 6 - titleX);
        if (backInHeader) {
            titleMaxW = Math.max(24, Math.min(titleMaxW, backRect.x() - 6 - titleX));
        }
        String title =
                snapshot.title().isBlank()
                        ? LoungeCardRenderer.furnitureTitleJp(snapshot.furnitureType())
                        : snapshot.title();
        int ty = h.y() + Math.max(2, (h.h() - 8) / 2);
        g.text(
                font,
                LoungeCardRenderer.trim(font, title, titleMaxW),
                titleX,
                ty,
                LoungeCardRenderer.IVORY_TEXT,
                true);
    }

    private void renderTabs(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        drawTab(g, layout.tabPlay(), "プレイ / 対戦", "PLAY", mouseX, mouseY);
        drawTab(g, layout.tabCustom(), "カスタム", "CUSTOM", mouseX, mouseY);
        drawTab(g, layout.tabStats(), "戦績", "STATS", mouseX, mouseY);
    }

    private void switchTab(String tabKey) {
        pickupConfirmUntilMs = 0L;
        pickupConfirmArmedAtMs = 0L;
        localTab = normalizeTab(tabKey);
        if (snapshot != null && !snapshot.installId().isEmpty()) {
            LoungeNetworking.sendAction(LoungeAction.openTab(snapshot.installId(), localTab));
        }
    }

    private void drawTab(GuiGraphicsExtractor g, Rect r, String label, String tabKey, int mx, int my) {
        boolean selected = tabKey.equals(localTab);
        boolean hovered = r.contains(mx, my);
        LoungeCardRenderer.drawStoneTabButton(g, font, r, label, selected, hovered);
        hitZones.add(
                new HitZone(
                        r,
                        () -> {
                            if (!tabKey.equals(localTab)) {
                                playClick();
                                switchTab(tabKey);
                            }
                        },
                        true));
    }

    private void renderPlayTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        LauncherView lv = snapshot.launcher();
        String ftype = normalizeFurniture(snapshot.furnitureType());
        String selectedGame = lv == null ? "" : lv.selectedGame();
        String normSelected = selectedGame.trim().toUpperCase(Locale.ROOT);

        boolean canInst = !snapshot.installId().isEmpty();

        // Left column: Mode selection + players + bots + rules
        Rect left = layout.leftDeck();
        LoungeCardRenderer.drawWarmInsetWell(g, left.x(), left.y(), left.w(), left.h());
        int lx = left.x() + 4;
        int lw = Math.max(40, left.w() - 8);
        int cy = left.y() + 4;

        g.text(font, "ゲーム / モード選択", lx, cy, LoungeCardRenderer.IVORY_TEXT, true);
        cy += 11;

        List<ModeOption> modes = modeOptionsFor(ftype);
        int cols = modes.size() <= 1 ? 1 : 2;
        int gap = 3;
        int cellW = Math.max(24, (lw - gap * (cols - 1)) / cols);
        int cellH = modes.size() <= 3 ? 20 : 18;
        for (int i = 0; i < modes.size(); i++) {
            ModeOption m = modes.get(i);
            int col = i % cols;
            int row = i / cols;
            int mx = lx + col * (cellW + gap);
            int my = cy + row * (cellH + 2);
            Rect mr = new Rect(mx, my, cols == 1 ? lw : cellW, cellH);
            boolean active = isModeSelected(m.key(), normSelected, lv != null && lv.ruleToggle1());
            boolean hovered = mr.contains(mouseX, mouseY);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, mr, m.label(), hovered, !snapshot.installId().isEmpty(), active, 0);
            hitZones.add(
                    new HitZone(
                            mr,
                            () -> {
                                playClick();
                                LoungeNetworking.sendAction(
                                        LoungeAction.selectGame(snapshot.installId(), m.key()));
                            },
                            !snapshot.installId().isEmpty()));
        }
        int modeRows = (modes.size() + cols - 1) / cols;
        cy += modeRows * (cellH + 2) + 3;

        // Poker Blinds & Buy-in presets if POKER_TABLE
        boolean isRoulette = "ROULETTE_TABLE".equals(ftype);
        if (isRoulette) {
            String modeDesc = ("ROULETTE_PRACTICE".equals(normSelected) || "PRACTICE".equals(normSelected))
                    ? "選択: 無料練習 (0C)"
                    : "選択: 本番コイン (上限5万C)";
            g.text(font, LoungeCardRenderer.trim(font, modeDesc, lw), lx, cy, McUiPalette.DARK_GOLD, true);
            cy += 12;

            if (cy + 16 <= left.bottom() - 3) {
                Rect specR = new Rect(lx, cy, lw, Math.max(16, left.bottom() - 4 - cy));
                g.fill(specR.x(), specR.y(), specR.right(), specR.bottom(), 0xAA171310);
                g.outline(specR.x(), specR.y(), specR.w(), specR.h(), LoungeCardRenderer.BRASS_DARK);
                String[] specs = {
                    "欧州 0〜36 (97.3% RTP)",
                    "全157賭け (ハーフ/角/列)",
                    "チップ 100〜1万 / 上限5万C",
                    "最大6人相乗り・練習切替"
                };
                int sy = specR.y() + 4;
                int lineStep = Math.max(10, Math.min(14, (specR.h() - 6) / specs.length));
                for (String line : specs) {
                    if (sy + 8 > specR.bottom() - 2) {
                        break;
                    }
                    g.text(
                            font,
                            LoungeCardRenderer.trim(font, line, Math.max(20, specR.w() - 8)),
                            specR.x() + 4,
                            sy,
                            LoungeCardRenderer.IVORY_MUTED,
                            true);
                    sy += lineStep;
                }
            }
        } else if ("POKER_TABLE".equals(ftype)) {
            long curSb = lv == null ? 10L : lv.pokerSmallBlind();
            long curBuy = lv == null ? 1_000L : lv.pokerBuyIn();
            g.text(font, "ブラインド (SB/BB)", lx, cy, LoungeCardRenderer.IVORY_MUTED, true);
            cy += 10;
            int bW = Math.max(20, (lw - gap * 2) / 3);
            for (int i = 0; i < POKER_SMALL_BLINDS.length; i++) {
                long sb = POKER_SMALL_BLINDS[i];
                Rect br = new Rect(lx + i * (bW + gap), cy, bW, 14);
                String lbl = sb + "/" + (sb * 2);
                boolean act = curSb == sb;
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, br, lbl, canInst && br.contains(mouseX, mouseY), canInst, act, 0);
                hitZones.add(
                        new HitZone(
                                br,
                                () -> {
                                    playClick();
                                    LoungeNetworking.sendAction(
                                            LoungeAction.setPokerBlinds(
                                                    snapshot.installId(), sb, curBuy));
                                },
                                canInst));
            }
            cy += 17;
            g.text(font, "バイイン額", lx, cy, LoungeCardRenderer.IVORY_MUTED, true);
            cy += 10;
            for (int i = 0; i < POKER_BUY_INS.length; i++) {
                long buy = POKER_BUY_INS[i];
                Rect br = new Rect(lx + i * (bW + gap), cy, bW, 14);
                String lbl = LoungeCardRenderer.formatChips(buy);
                boolean act = curBuy == buy;
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, br, lbl, canInst && br.contains(mouseX, mouseY), canInst, act, 0);
                hitZones.add(
                        new HitZone(
                                br,
                                () -> {
                                    playClick();
                                    LoungeNetworking.sendAction(
                                            LoungeAction.setPokerBlinds(
                                                    snapshot.installId(), curSb, buy));
                                },
                                canInst));
            }
            cy += 18;
        }

        // Player count + AI Bot toggle + difficulty
        if (!isRoulette && cy + 16 <= left.bottom() - 3) {
            int minCap = 2;
            int maxCap = ("SPEED".equals(normSelected) || "BILLIARDS".equals(ftype))
                    ? 2
                    : ("DARTS".equals(ftype) ? 4 : 6);
            int maxP = lv == null
                    ? Math.min(maxCap, 4)
                    : Math.max(minCap, Math.min(maxCap, lv.maxPlayers()));
            g.text(font, "人数:", lx, cy + 3, LoungeCardRenderer.IVORY_TEXT, true);
            int stepX = lx + 30;
            Rect minusR = new Rect(stepX, cy, 14, 14);
            Rect valR = new Rect(stepX + 16, cy, 24, 14);
            Rect plusR = new Rect(stepX + 42, cy, 14, 14);
            boolean canDec = maxP > minCap && !snapshot.installId().isEmpty();
            boolean canInc = maxP < maxCap && !snapshot.installId().isEmpty();
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, minusR, "-", canDec && minusR.contains(mouseX, mouseY), canDec, false, 0);
            hitZones.add(
                    new HitZone(
                            minusR,
                            () -> {
                                playClick();
                                LoungeNetworking.sendAction(
                                        LoungeAction.setMaxPlayers(snapshot.installId(), maxP - 1));
                            },
                            canDec));
            McGuiChrome.drawDarkCounter(g, valR.x(), valR.y(), valR.w(), valR.h());
            g.centeredText(font, maxP + "P", valR.x() + valR.w() / 2, valR.y() + 3, LoungeCardRenderer.IVORY_TEXT);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, plusR, "+", canInc && plusR.contains(mouseX, mouseY), canInc, false, 0);
            hitZones.add(
                    new HitZone(
                            plusR,
                            () -> {
                                playClick();
                                LoungeNetworking.sendAction(
                                        LoungeAction.setMaxPlayers(snapshot.installId(), maxP + 1));
                            },
                            canInc));

            // AI Bot toggle button on same row
            boolean botsOn = lv != null && lv.fillWithBots();
            int botX = plusR.right() + 6;
            int botW = Math.max(30, lx + lw - botX);
            Rect botR = new Rect(botX, cy, botW, 14);
            LoungeCardRenderer.drawMahoganyButton(
                    g,
                    font,
                    botR,
                    botsOn ? "AI Bot: ON" : "AI Bot: OFF",
                    botR.contains(mouseX, mouseY),
                    !snapshot.installId().isEmpty(),
                    botsOn,
                    botsOn ? 0xFF285E3D : 0);
            hitZones.add(
                    new HitZone(
                            botR,
                            () -> {
                                playClick();
                                int botCount = lv == null ? 1 : Math.max(0, Math.min(5, lv.botCount()));
                                LoungeNetworking.sendAction(
                                        LoungeAction.toggleBots(snapshot.installId(), !botsOn, botCount));
                            },
                            !snapshot.installId().isEmpty()));
            cy += 17;
        }

        // Bot Difficulty row & 0C notice
        if (!isRoulette && lv != null && lv.fillWithBots() && cy + 16 <= left.bottom() - 3) {
            String curDiff = lv.botDifficulty().isBlank() ? "NORMAL" : lv.botDifficulty().toUpperCase(Locale.ROOT);
            String[] diffs = {"EASY", "NORMAL", "HARD"};
            String[] diffLabels = {"初級", "中級", "上級"};
            int dw = Math.max(24, (lw - 46 - gap * 2) / 3);
            g.text(font, "AI強さ:", lx, cy + 3, LoungeCardRenderer.IVORY_MUTED, true);
            for (int i = 0; i < 3; i++) {
                String dk = diffs[i];
                Rect dr = new Rect(lx + 44 + i * (dw + gap), cy, dw, 14);
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, dr, diffLabels[i], canInst && dr.contains(mouseX, mouseY), canInst, dk.equals(curDiff), 0);
                hitZones.add(
                        new HitZone(
                                dr,
                                () -> {
                                    playClick();
                                    LoungeNetworking.sendAction(
                                            LoungeAction.setBotDiff(snapshot.installId(), dk));
                                },
                                canInst));
            }
            cy += 16;
            if (cy + 9 <= left.bottom() - 2) {
                g.text(font, "※AI参加時は無料対戦(0C)", lx, cy, McUiPalette.DARK_GOLD, true);
                cy += 11;
            }
        }

        // Rule toggles (UNO / DAIFUGO / DARTS)
        List<String> ruleLabels = isRoulette ? List.of() : ruleLabelsFor(ftype, normSelected);
        if (!ruleLabels.isEmpty() && cy + 25 <= left.bottom() - 2) {
            g.text(font, "ルール設定", lx, cy, LoungeCardRenderer.IVORY_MUTED, true);
            cy += 10;
            int rCount = ruleLabels.size();
            int totalGap = gap * Math.max(0, rCount - 1);
            int availW = Math.max(24 * rCount, lw - totalGap);
            int[] weights = new int[rCount];
            int weightSum = 0;
            for (int i = 0; i < rCount; i++) {
                weights[i] = Math.max(20, font.width("✓" + ruleLabels.get(i)) + 10);
                weightSum += weights[i];
            }
            int curRx = lx;
            for (int i = 0; i < rCount; i++) {
                int rw = (i == rCount - 1)
                        ? Math.max(20, lx + lw - curRx)
                        : Math.max(20, (availW * weights[i]) / Math.max(1, weightSum));
                int ruleIdx = i + 1;
                boolean on = lv != null && switch (ruleIdx) {
                    case 1 -> lv.ruleToggle1();
                    case 2 -> lv.ruleToggle2();
                    default -> lv.ruleToggle3();
                };
                Rect rr = new Rect(curRx, cy, rw, 15);
                String fullLbl = (on ? "✓ " : "") + ruleLabels.get(i);
                String compactLbl = (on ? "✓" : "") + ruleLabels.get(i);
                String lbl = font.width(fullLbl) <= Math.max(8, rw - 6) ? fullLbl : compactLbl;
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, rr, lbl, canInst && rr.contains(mouseX, mouseY), canInst, on, on ? 0xFF285E3D : 0);
                curRx += rw + gap;
                hitZones.add(
                        new HitZone(
                                rr,
                                () -> {
                                    playClick();
                                    LoungeNetworking.sendAction(
                                            LoungeAction.toggleRule(snapshot.installId(), ruleIdx));
                                },
                                canInst));
            }
        }

        // Right top: Stake selector + Pure P2P 0% fee badge + Felt badge
        Rect prev = layout.previewArea();
        McGuiChrome.drawStoneCard(
                g, prev.x(), prev.y(), prev.w(), prev.h(), false, false, LoungeCardRenderer.BRASS_TRIM);
        int px = prev.x() + 6;
        int pw = Math.max(40, prev.w() - 12);
        int py = prev.y() + 5;
        if (isRoulette) {
            String capTag = "最大6人相乗り";
            int capW = Math.min(Math.max(24, pw / 2), font.width(capTag) + 8);
            Rect capR = new Rect(prev.right() - 5 - capW, py - 1, capW, 11);
            int maxTitleW = Math.max(16, capR.x() - 4 - px);
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, "テーブル情報 (ヨーロピアン)", maxTitleW),
                    px,
                    py,
                    McUiPalette.TEXT_TITLE,
                    false);
            g.fill(capR.x(), capR.y(), capR.right(), capR.bottom(), 0xFF1E4D31);
            g.outline(capR.x(), capR.y(), capR.w(), capR.h(), LoungeCardRenderer.BRASS_TRIM);
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, capTag, Math.max(8, capR.w() - 4)),
                    capR.x() + capR.w() / 2,
                    capR.y() + 2,
                    LoungeCardRenderer.IVORY_TEXT);
            py += 14;
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, "チップはルーレット盤面で直接配置 (100〜10k)", pw),
                    px,
                    py,
                    McUiPalette.TEXT_SECONDARY,
                    false);
            py += 14;
        } else {
            g.text(font, "賭け額 (Stake)", px, py, McUiPalette.TEXT_TITLE, false);
            String p2pTag = "純P2P・手数料0%";
            int p2pW = font.width(p2pTag) + 8;
            Rect p2pR = new Rect(prev.right() - 5 - p2pW, py - 1, p2pW, 11);
            g.fill(p2pR.x(), p2pR.y(), p2pR.right(), p2pR.bottom(), 0xFF1E4D31);
            g.outline(p2pR.x(), p2pR.y(), p2pR.w(), p2pR.h(), LoungeCardRenderer.BRASS_TRIM);
            g.centeredText(font, p2pTag, p2pR.x() + p2pR.w() / 2, p2pR.y() + 2, LoungeCardRenderer.IVORY_TEXT);
            py += 13;

            boolean botsLockStake = lv != null && lv.fillWithBots();
            long currentStakeCoins = botsLockStake ? 0L : Math.max(0L, snapshot.stakeMinor() / 100L);
            int chipGap = 3;
            int chipW = Math.max(24, (pw - chipGap * (STAKE_COINS.length - 1)) / STAKE_COINS.length);
            for (int i = 0; i < STAKE_COINS.length; i++) {
                long coins = STAKE_COINS[i];
                Rect cr = new Rect(px + i * (chipW + chipGap), py, chipW, 18);
                String lbl = coins == 0L ? "無料" : (coins >= 1000 ? (coins / 1000) + "kC" : coins + "C");
                boolean enabled = !botsLockStake && !snapshot.installId().isEmpty();
                boolean active = currentStakeCoins == coins;
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, cr, lbl, enabled && cr.contains(mouseX, mouseY), enabled, active, 0);
                hitZones.add(
                        new HitZone(
                                cr,
                                () -> {
                                    playClick();
                                    LoungeNetworking.sendAction(
                                            LoungeAction.setStake(snapshot.installId(), coins * 100L));
                                },
                                enabled));
            }
            py += 22;
        }
        FeltPalette felt = LoungeCardRenderer.feltPalette(snapshot.feltTheme());
        if (py + 22 <= prev.bottom() - 3) {
            Rect miniFelt = new Rect(px, py, pw, Math.min(26, prev.bottom() - py - 4));
            g.fill(miniFelt.x(), miniFelt.y(), miniFelt.right(), miniFelt.bottom(), felt.main());
            g.outline(miniFelt.x(), miniFelt.y(), miniFelt.w(), miniFelt.h(), LoungeCardRenderer.MAHOGANY_DARK);
            String info = "ラシャ: " + felt.labelJp() + (snapshot.lampEnabled() ? " ・ ランプ: ON" : " ・ ランプ: OFF");
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, info, miniFelt.w() - 8),
                    miniFelt.x() + miniFelt.w() / 2,
                    miniFelt.y() + Math.max(2, (miniFelt.h() - 8) / 2),
                    LoungeCardRenderer.IVORY_TEXT);
        }

        // Right middle: Lobby status & participant roster
        Rect lob = layout.lobbyArea();
        LoungeCardRenderer.drawWarmInsetWell(g, lob.x(), lob.y(), lob.w(), lob.h());
        int ly = lob.y() + 4;
        String lobbyState = lv == null ? "IDLE" : lv.lobbyState().toUpperCase(Locale.ROOT);
        String stateJp = switch (lobbyState) {
            case "WAITING" -> "ロビー待機中";
            case "ACTIVE", "PLAYING" -> "対戦中";
            default -> "空卓（準備OK）";
        };
        int stateCol = switch (lobbyState) {
            case "WAITING" -> McUiPalette.DARK_GOLD;
            case "ACTIVE", "PLAYING" -> LoungeCardRenderer.SAGE_EMERALD;
            default -> LoungeCardRenderer.IVORY_TEXT;
        };
        g.text(font, "卓状況: " + stateJp, lob.x() + 5, ly, stateCol, true);
        ly += 11;
        String rawSummary = lv == null ? "" : lv.lobbySummary();
        String sum;
        if (isRoulette && (rawSummary.isBlank() || rawSummary.contains("ルーレットテーブル"))) {
            sum = "本番コイン / 無料練習 切替対応";
        } else if (rawSummary.isBlank()) {
            sum = LoungeCardRenderer.gameLabelJp(normSelected) + " を開始できます";
        } else {
            sum = rawSummary;
        }
        g.text(
                font,
                LoungeCardRenderer.trim(font, sum, lob.w() - 10),
                lob.x() + 5,
                ly,
                LoungeCardRenderer.IVORY_MUTED,
                true);
        ly += 12;
        List<String> players = lv == null ? List.of() : lv.lobbyPlayers();
        if (players.isEmpty()) {
            g.text(font, "参加者: まだいません", lob.x() + 5, ly, McUiPalette.DARK_TEXT_MUTED, true);
        } else {
            int cxp = lob.x() + 5;
            for (String p : players) {
                int pwChip = font.width(p) + 8;
                if (cxp + pwChip > lob.right() - 5) {
                    cxp = lob.x() + 5;
                    ly += 13;
                }
                if (ly + 11 > lob.bottom() - 2) {
                    break;
                }
                g.fill(cxp, ly, cxp + pwChip, ly + 11, McUiPalette.COUNTER_BG);
                g.outline(cxp, ly, pwChip, 11, LoungeCardRenderer.BRASS_TRIM);
                g.text(font, p, cxp + 4, ly + 2, LoungeCardRenderer.IVORY_TEXT, true);
                cxp += pwChip + 3;
            }
        }

        // Action buttons
        Rect pri = layout.primaryActionButton();
        Rect sec = layout.secondaryActionButton();
        boolean inMatch = lv != null && lv.viewerInMatch();
        boolean isHost = lv != null && lv.viewerIsHost();
        boolean isWaiting = "WAITING".equals(lobbyState);
        boolean isActive = "ACTIVE".equals(lobbyState) || "PLAYING".equals(lobbyState);

        String priLabel;
        LoungeAction priAction;
        boolean priBlockedByActiveMatch = !isRoulette && isActive && !inMatch;
        if (isRoulette) {
            priLabel = "着席してプレイ";
            priAction = LoungeAction.startOrOpen(snapshot.installId());
        } else if (inMatch && isActive) {
            priLabel = "テーブル画面へ戻る";
            priAction = LoungeAction.startOrOpen(snapshot.installId());
        } else if (priBlockedByActiveMatch) {
            priLabel = "対戦中（観戦不可）";
            priAction = null;
        } else if (isWaiting && !inMatch) {
            priLabel = "ロビーに参加";
            priAction = LoungeAction.joinLobby(snapshot.installId());
        } else if (isWaiting && isHost) {
            priLabel = "今すぐ開始";
            priAction = LoungeAction.startLobbyNow(snapshot.installId());
        } else if (lv != null && lv.fillWithBots()) {
            priLabel = "プレイ開始";
            priAction = LoungeAction.startOrOpen(snapshot.installId());
        } else {
            priLabel = "対戦ロビーを開く";
            priAction = LoungeAction.startOrOpen(snapshot.installId());
        }
        boolean priEnabled = isRoulette
                ? canInst
                : (canInst && !priBlockedByActiveMatch && (!isWaiting || !inMatch || isHost));
        LoungeCardRenderer.drawMahoganyButton(
                g, font, pri, priLabel, priEnabled && pri.contains(mouseX, mouseY), priEnabled, priEnabled, 0xFF235C3B);
        hitZones.add(
                new HitZone(
                        pri,
                        () -> {
                            if (priAction != null) {
                                playConfirm();
                                LoungeNetworking.sendAction(priAction);
                            }
                        },
                        priEnabled));

        boolean isPracticeBilliards =
                "BILLIARDS".equals(ftype) && "PRACTICE".equals(normSelected) && inMatch;
        String secLabel = isPracticeBilliards ? "リラック" : (inMatch ? "離脱" : "閉じる");
        LoungeAction secAction = isPracticeBilliards
                ? LoungeAction.rerack(snapshot.installId())
                : (inMatch ? LoungeAction.leaveMatch(snapshot.installId()) : null);
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                sec,
                secLabel,
                sec.contains(mouseX, mouseY),
                true,
                false,
                inMatch && !isPracticeBilliards ? 0xFF7B2626 : 0);
        hitZones.add(
                new HitZone(
                        sec,
                        () -> {
                            playClick();
                            if (secAction != null) {
                                LoungeNetworking.sendAction(secAction);
                            } else {
                                onClose();
                            }
                        },
                        true));
    }

    private void renderCustomTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        Rect left = layout.leftDeck();
        LoungeCardRenderer.drawWarmInsetWell(g, left.x(), left.y(), left.w(), left.h());
        boolean canInst = !snapshot.installId().isEmpty();
        int topOff = left.h() < 108 ? 16 : 20;
        int gap = left.h() < 108 ? 2 : 4;
        g.text(
                font,
                "ラシャ（フェルト）カラー選択",
                left.x() + 6,
                left.y() + (left.h() < 108 ? 4 : 6),
                LoungeCardRenderer.IVORY_TEXT,
                true);

        String[] themes = {"GREEN", "NAVY", "WINE"};
        String curTheme = snapshot.feltTheme().isBlank() ? "GREEN" : snapshot.feltTheme().toUpperCase(Locale.ROOT);
        int sy = left.y() + topOff;
        int availH = Math.max(36, left.h() - topOff - gap * 2 - 4);
        int sh = Math.max(12, Math.min(34, availH / 3));
        int swPad = sh >= 18 ? 3 : 2;
        for (String themeKey : themes) {
            FeltPalette pal = LoungeCardRenderer.feltPalette(themeKey);
            Rect sr = new Rect(left.x() + 6, sy, left.w() - 12, sh);
            boolean active = curTheme.contains(themeKey);
            boolean hov = canInst && sr.contains(mouseX, mouseY);
            g.fill(sr.x(), sr.y(), sr.right(), sr.bottom(), LoungeCardRenderer.MAHOGANY_DARK);
            int swH = Math.max(4, sr.h() - swPad * 2);
            g.fill(sr.x() + 3, sr.y() + swPad, sr.x() + 38, sr.y() + swPad + swH, pal.main());
            g.outline(sr.x() + 3, sr.y() + swPad, 35, swH, LoungeCardRenderer.BRASS_TRIM);
            g.outline(
                    sr.x(),
                    sr.y(),
                    sr.w(),
                    sr.h(),
                    active
                            ? LoungeCardRenderer.CARD_GLOW_GOLD
                            : (hov ? LoungeCardRenderer.BRASS_TRIM : LoungeCardRenderer.MAHOGANY_OUTLINE));
            String lbl = (active ? "✔ " : "") + pal.labelJp();
            g.text(
                    font,
                    lbl,
                    sr.x() + 44,
                    sr.y() + Math.max(2, (sr.h() - 8) / 2),
                    active ? 0xFFF5D061 : LoungeCardRenderer.IVORY_TEXT,
                    true);
            hitZones.add(
                    new HitZone(
                            sr,
                            () -> {
                                playClick();
                                LoungeNetworking.sendAction(
                                        LoungeAction.setTheme(snapshot.installId(), themeKey));
                            },
                            canInst));
            sy += sh + gap;
        }

        // Right: Overhead Lamp + Furniture Pickup
        Rect prev = layout.previewArea();
        McGuiChrome.drawStoneCard(
                g, prev.x(), prev.y(), prev.w(), prev.h(), false, false, LoungeCardRenderer.BRASS_TRIM);
        int lampY = prev.y() + Math.min(22, Math.max(14, prev.h() - 16));
        int lampH = Math.min(
                Math.max(8, prev.bottom() - lampY - 2),
                Math.max(12, Math.min(24, prev.bottom() - lampY - 3)));
        if (lampY >= prev.y() + 13) {
            int titleY = lampY < prev.y() + 20 ? prev.y() + 4 : prev.y() + 6;
            g.text(font, "卓上・頭上ランプ設定", prev.x() + 7, titleY, McUiPalette.TEXT_TITLE, false);
        }
        boolean lampOn = snapshot.lampEnabled();
        Rect lampBtn = new Rect(prev.x() + 7, lampY, prev.w() - 14, lampH);
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                lampBtn,
                lampOn ? "頭上ランプ: ON（点灯中）" : "頭上ランプ: OFF（消灯中）",
                lampBtn.contains(mouseX, mouseY),
                !snapshot.installId().isEmpty(),
                lampOn,
                lampOn ? 0xFF7B571A : 0);
        hitZones.add(
                new HitZone(
                        lampBtn,
                        () -> {
                            playClick();
                            LoungeNetworking.sendAction(LoungeAction.toggleLamp(snapshot.installId()));
                        },
                        !snapshot.installId().isEmpty()));

        Rect lob = layout.lobbyArea();
        McGuiChrome.drawStoneCard(
                g, lob.x(), lob.y(), lob.w(), lob.h(), false, false, McUiPalette.ACCENT_NONE);
        int pickY = lob.y() + Math.min(22, Math.max(14, lob.h() - 16));
        int pickH = Math.min(
                Math.max(8, lob.bottom() - pickY - 2),
                Math.max(12, Math.min(24, lob.bottom() - pickY - 3)));
        if (pickY >= lob.y() + 13) {
            int titleY = pickY < lob.y() + 20 ? lob.y() + 4 : lob.y() + 6;
            g.text(font, "家具管理（設置者専用）", lob.x() + 7, titleY, McUiPalette.TEXT_TITLE, false);
        }
        boolean owner = snapshot.owner() && !snapshot.installId().isEmpty();
        boolean confirming = owner && System.currentTimeMillis() < pickupConfirmUntilMs;
        Rect pickBtn = new Rect(lob.x() + 7, pickY, lob.w() - 14, pickH);
        String pickLbl = !owner
                ? "オーナーのみ回収可能"
                : (confirming ? "もう一度押して回収確定！" : "家具を回収する");
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                pickBtn,
                pickLbl,
                owner && pickBtn.contains(mouseX, mouseY),
                owner,
                confirming,
                confirming ? 0xFF962424 : 0xFF6B2D2D);
        hitZones.add(
                new HitZone(
                        pickBtn,
                        () -> {
                            long now = System.currentTimeMillis();
                            if (now >= pickupConfirmArmedAtMs && now < pickupConfirmUntilMs) {
                                pickupConfirmUntilMs = 0L;
                                pickupConfirmArmedAtMs = 0L;
                                playConfirm();
                                LoungeNetworking.sendAction(
                                        LoungeAction.pickupFurniture(snapshot.installId()));
                            } else if (now >= pickupConfirmUntilMs) {
                                pickupConfirmArmedAtMs = now + 300L;
                                pickupConfirmUntilMs = now + 4_000L;
                                playClick();
                            }
                        },
                        owner));

        Rect pri = layout.primaryActionButton();
        Rect sec = layout.secondaryActionButton();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, pri, "プレイタブへ戻る", pri.contains(mouseX, mouseY), true, false, 0);
        hitZones.add(new HitZone(pri, () -> { playClick(); switchTab("PLAY"); }, true));
        LoungeCardRenderer.drawMahoganyButton(
                g, font, sec, "閉じる", sec.contains(mouseX, mouseY), true, false, 0);
        hitZones.add(new HitZone(sec, this::onClose, true));
    }

    private void renderStatsTab(GuiGraphicsExtractor g, int mouseX, int mouseY) {
        LauncherView lv = snapshot.launcher();
        List<StatRow> stats = lv == null ? List.of() : lv.stats();
        Rect left = layout.leftDeck();
        Rect rightTop = layout.previewArea();
        Rect rightBot = layout.lobbyArea();
        Rect rightBox =
                new Rect(
                        rightTop.x(),
                        rightTop.y(),
                        rightTop.w(),
                        rightBot.bottom() - rightTop.y());

        LoungeCardRenderer.drawWarmInsetWell(g, left.x(), left.y(), left.w(), left.h());
        LoungeCardRenderer.drawWarmInsetWell(g, rightBox.x(), rightBox.y(), rightBox.w(), rightBox.h());

        if (stats.isEmpty()) {
            g.text(
                    font,
                    "戦績データなし — 対戦して記録を残そう",
                    left.x() + 8,
                    left.y() + 10,
                    LoungeCardRenderer.IVORY_TEXT,
                    true);
        } else {
            int half = (stats.size() + 1) / 2;
            drawStatColumn(g, left, stats.subList(0, half), "総合 / 卓別戦績");
            drawStatColumn(
                    g, rightBox, stats.subList(half, stats.size()), "カード＆ポーカー詳細");
        }

        Rect pri = layout.primaryActionButton();
        Rect sec = layout.secondaryActionButton();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, pri, "プレイタブへ戻る", pri.contains(mouseX, mouseY), true, false, 0);
        hitZones.add(new HitZone(pri, () -> { playClick(); switchTab("PLAY"); }, true));
        LoungeCardRenderer.drawMahoganyButton(
                g, font, sec, "閉じる", sec.contains(mouseX, mouseY), true, false, 0);
        hitZones.add(new HitZone(sec, this::onClose, true));
    }

    private void drawStatColumn(GuiGraphicsExtractor g, Rect area, List<StatRow> rows, String header) {
        g.text(font, header, area.x() + 6, area.y() + 5, McUiPalette.DARK_GOLD, true);
        int ry = area.y() + 18;
        int rowH = 16;
        for (StatRow row : rows) {
            if (ry + rowH > area.bottom() - 4) {
                break;
            }
            Rect r = new Rect(area.x() + 4, ry, area.w() - 8, rowH);
            g.fill(r.x(), r.y(), r.right(), r.bottom(), McUiPalette.PARCHMENT_BG);
            g.outline(r.x(), r.y(), r.w(), r.h(), McUiPalette.PARCHMENT_BORDER);
            int vw = font.width(row.value());
            g.text(
                    font,
                    row.value(),
                    r.right() - 4 - vw,
                    r.y() + 4,
                    McUiPalette.TEXT_PRICE_GOLD,
                    false);
            int maxLabelW = Math.max(20, r.w() - vw - 12);
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, row.label(), maxLabelW),
                    r.x() + 4,
                    r.y() + 4,
                    McUiPalette.INK_SECONDARY,
                    false);
            ry += rowH + 2;
        }
    }

    private void renderFooter(GuiGraphicsExtractor g) {
        Rect f = layout.footer();
        LauncherView lv = snapshot.launcher();
        String banner = snapshot.statusBanner();
        boolean playTabDuplicatesLobby =
                "PLAY".equals(localTab)
                        && lv != null
                        && !lv.lobbySummary().isBlank()
                        && banner.equals(lv.lobbySummary());
        boolean isRoulette = "ROULETTE_TABLE".equals(normalizeFurniture(snapshot.furnitureType()));
        String msg;
        if (playTabDuplicatesLobby) {
            msg = isRoulette
                    ? "ヨーロピアン 0〜36 (97.3% RTP) ・ 無料練習モード切替対応"
                    : "モードと賭け額を選んで開始してください";
        } else if (banner.isBlank()) {
            if (isRoulette) {
                msg = "ヨーロピアン 0〜36 (97.3% RTP) ・ 無料練習モード切替対応";
            } else {
                msg = "PLAY".equals(localTab)
                        ? "モードと賭け額を選んで開始してください"
                        : "ESCで閉じる ・ 純P2P対戦手数料0%";
            }
        } else {
            msg = banner;
        }
        g.text(
                font,
                LoungeCardRenderer.trim(font, msg, f.w() - 4),
                f.x() + 2,
                f.y() + Math.max(2, (f.h() - 8) / 2),
                McUiPalette.TEXT_PRIMARY,
                false);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == 0) {
            for (int i = hitZones.size() - 1; i >= 0; i--) {
                HitZone hz = hitZones.get(i);
                if (hz.enabled() && hz.rect().contains(event.x(), event.y())) {
                    hz.action().run();
                    return true;
                }
            }
        }
        return false;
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
        notifyCloseOnce();
        if (minecraft != null) {
            minecraft.gui.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        notifyCloseOnce();
        super.removed();
    }

    /**
     * Sends the UI-unsubscribe {@code CLOSE} at most once for this screen instance, whether the
     * close arrives via {@link #onClose()} (ESC / close button) or only via {@link #removed()}
     * (death screen, screen switch, forced close). Server-initiated closes send nothing.
     */
    private void notifyCloseOnce() {
        if (snapshot != null
                && snapshot.open()
                && !snapshot.installId().isEmpty()
                && closeGuard.tryClaimCloseNotification()) {
            LoungeNetworking.sendAction(
                    LoungeAction.close(snapshot.installId(), closeGuard.generation()));
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static String normalizeTab(String tab) {
        String t = tab == null ? "" : tab.trim().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "CUSTOM", "STATS" -> t;
            default -> "PLAY";
        };
    }

    private static String normalizeFurniture(String type) {
        String t = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "BILLIARDS", "DARTS", "POKER_TABLE", "CARD_TABLE" -> t;
            case "ROULETTE_TABLE", "ROULETTE" -> "ROULETTE_TABLE";
            default -> "CARD_TABLE";
        };
    }

    private static List<ModeOption> modeOptionsFor(String ftype) {
        return switch (ftype) {
            case "BILLIARDS" ->
                    List.of(
                            new ModeOption("EIGHT_BALL", "8ボール", ""),
                            new ModeOption("NINE_BALL", "9ボール", ""),
                            new ModeOption("PRACTICE", "フリー練習", ""));
            case "DARTS" ->
                    List.of(
                            new ModeOption("X01_501_DO", "501 DO", ""),
                            new ModeOption("X01_501", "501", ""),
                            new ModeOption("X01_301", "301", ""),
                            new ModeOption("COUNT_UP", "カウントアップ", ""),
                            new ModeOption("CRICKET", "クリケット", ""));
            case "POKER_TABLE" -> List.of(new ModeOption("TEXAS_HOLDEM", "テキサスホールデム", ""));
            case "ROULETTE_TABLE" ->
                    List.of(
                            new ModeOption("ROULETTE_REAL", "本番コイン", "97.3% RTP / 上限5万C"),
                            new ModeOption("ROULETTE_PRACTICE", "無料練習", "練習チップ / 0C"));
            default ->
                    List.of(
                            new ModeOption("UNO", "UNO", ""),
                            new ModeOption("DAIFUGO", "大富豪", ""),
                            new ModeOption("OLD_MAID", "ババ抜き", ""),
                            new ModeOption("SEVENS", "7並べ", ""),
                            new ModeOption("SPEED", "スピード", ""));
        };
    }

    private static boolean isModeSelected(String modeKey, String selected, boolean ruleToggle1) {
        if (selected.isEmpty()) {
            return false;
        }
        if ("ROULETTE_REAL".equals(modeKey)
                && ("REAL".equals(selected) || "ROULETTE".equals(selected) || "ROULETTE_REAL".equals(selected))) {
            return true;
        }
        if ("ROULETTE_PRACTICE".equals(modeKey)
                && ("PRACTICE".equals(selected) || "ROULETTE_PRACTICE".equals(selected))) {
            return true;
        }
        if ("TEXAS_HOLDEM".equals(modeKey) && ("POKER".equals(selected) || "TEXAS_HOLDEM".equals(selected))) {
            return true;
        }
        if ("X01_501_DO".equals(modeKey)) {
            return "X01_501_DO".equals(selected) || "501_DO".equals(selected) || ("X01_501".equals(selected) && ruleToggle1);
        }
        if ("X01_501".equals(modeKey)) {
            return ("X01_501".equals(selected) && !ruleToggle1) || "501".equals(selected);
        }
        if ("X01_301".equals(modeKey) && "301".equals(selected)) {
            return true;
        }
        return modeKey.equals(selected);
    }

    private static List<String> ruleLabelsFor(String ftype, String game) {
        if ("DARTS".equals(ftype)) {
            return List.of("ダブルアウト");
        }
        if ("UNO".equals(game)) {
            return List.of("ドロー重ね", "7-0交換", "ジャンプイン");
        }
        if ("DAIFUGO".equals(game)) {
            return List.of("革命", "8切り", "縛り＆階段");
        }
        return List.of();
    }

    private void playClick() {
        playUiSound("minecraft:ui.button.click", 0.55f, 1.15f);
    }

    private void playConfirm() {
        playUiSound("minecraft:entity.experience_orb.pickup", 0.60f, 1.25f);
    }

    private void playUiSound(String soundId, float volume, float pitch) {
        if (minecraft == null || minecraft.getSoundManager() == null) {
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
}

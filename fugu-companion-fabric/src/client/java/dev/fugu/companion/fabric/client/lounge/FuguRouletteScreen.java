package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.LoungeScreenCloseGuard;
import dev.fugu.companion.client.lounge.RouletteAction;
import dev.fugu.companion.client.lounge.RouletteClientState;
import dev.fugu.companion.client.lounge.RouletteLayoutMath;
import dev.fugu.companion.client.lounge.RouletteLayoutMath.Point;
import dev.fugu.companion.client.lounge.RouletteLayoutMath.RouletteLayout;
import dev.fugu.companion.client.lounge.RouletteSnapshot;
import dev.fugu.companion.client.lounge.RouletteSnapshot.RouletteSeatView;
import dev.fugu.companion.client.lounge.RouletteSnapshot.SpotBetView;
import dev.fugu.companion.client.lounge.RouletteSpotCatalog;
import dev.fugu.companion.client.lounge.RouletteSpotCatalog.SpotInfo;
import dev.fugu.companion.client.lounge.RouletteWheelAnimator;
import dev.fugu.companion.client.lounge.RouletteWheelAnimator.FrameState;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.FeltPalette;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 * Flagship 60fps European Roulette Table Screen ({@code MINECRAFT-UI-DESIGN-SYSTEM.md} v2).
 */
public final class FuguRouletteScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    public static final long[] CHIP_VALUES = {100L, 500L, 1_000L, 5_000L, 10_000L};
    public static final String[] CHIP_LABELS = {"100", "500", "1k", "5k", "10k"};
    private static final int[] WHEEL_SEQ = RouletteSpotCatalog.wheelSequence();
    private static final long ACTION_DEBOUNCE_MS = 90L;

    private static final int POCKET_GREEN = 0xFF1B7D44;
    private static final int POCKET_GREEN_INNER = 0xFF156336;
    private static final int POCKET_RED = 0xFFB92228;
    private static final int POCKET_RED_INNER = 0xFF941B20;
    private static final int POCKET_BLACK = 0xFF1A1D24;
    private static final int POCKET_BLACK_INNER = 0xFF12141A;
    private static final int CELL_RED = 0xFFA92228;
    private static final int CELL_BLACK = 0xFF1E2028;
    private static final int HOVER_GOLD_FILL = 0x66F2C94C;
    private static final int HOVER_GOLD_BORDER = 0xFFF2C94C;
    private static final int HOT_BADGE_TEXT = 0xFFFF9A4D;
    private static final int COLD_BADGE_TEXT = 0xFF7EC8F2;
    private static final int MODE_REAL_BG = 0xFF2B1D10;
    private static final int MODE_REAL_FG = 0xFFD8B254;
    private static final int MODE_PRAC_BG = 0xFF173824;

    private record HitZone(Rect rect, Runnable action, boolean enabled) {}

    private final Screen parent;
    private final List<HitZone> hitZones = new ArrayList<>();

    private RouletteSnapshot snapshot;
    private RouletteLayout layout;
    private long selectedChipCoins = 500L;
    private long lastSnapAtMs;
    private int lastSnapElapsedTicks;
    private String lastSnapPhase = "BETTING";
    private int lastSoundBannerSeq;
    private long lastActionSentMs;
    private final LoungeScreenCloseGuard closeGuard = new LoungeScreenCloseGuard();
    private boolean renderWarned;

    public FuguRouletteScreen(Screen parent) {
        super(Component.literal("ヨーロピアン・ルーレット"));
        this.parent = parent;
        this.snapshot = RouletteClientState.get().current();
        this.lastSnapAtMs = System.currentTimeMillis();
        if (this.snapshot != null) {
            this.closeGuard.setGeneration(this.snapshot.statusBannerSeq());
            this.lastSnapElapsedTicks = this.snapshot.spinElapsedTicks();
            this.lastSnapPhase = this.snapshot.phase();
            this.lastSoundBannerSeq = this.snapshot.statusBannerSeq();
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

    public RouletteSnapshot currentSnapshot() {
        return snapshot == null ? RouletteSnapshot.EMPTY : snapshot;
    }

    public static boolean isBackToMenuAllowed(RouletteSnapshot snap) {
        return snap == null
                || (!"SPINNING".equalsIgnoreCase(snap.phase()) && snap.viewerTotalBetUnits() <= 0L);
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return isBackToMenuAllowed(currentSnapshot());
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu() ? "" : "ベット確定・回転中はメニューへ戻れません";
    }

    public long selectedChipCoins() {
        return selectedChipCoins;
    }

    public void setSelectedChipCoins(long coins) {
        for (long v : CHIP_VALUES) {
            if (v == coins) {
                this.selectedChipCoins = coins;
                return;
            }
        }
    }

    public RouletteLayout computeLayout() {
        int sw = Math.max(240, width);
        int sh = Math.max(150, height);
        return RouletteLayoutMath.computeLayout(sw, sh);
    }

    public void onSnapshotUpdated(RouletteSnapshot updated) {
        if (updated == null) {
            return;
        }
        boolean phaseChanged = !updated.phase().equalsIgnoreCase(lastSnapPhase);
        boolean ticksChanged = updated.spinElapsedTicks() != lastSnapElapsedTicks;
        if (phaseChanged || ticksChanged || !"SPINNING".equalsIgnoreCase(updated.phase())) {
            this.lastSnapAtMs = System.currentTimeMillis();
            this.lastSnapElapsedTicks = updated.spinElapsedTicks();
            this.lastSnapPhase = updated.phase();
        }
        this.snapshot = updated;
        this.closeGuard.setGeneration(updated.statusBannerSeq());
        if (updated.statusBannerSeq() != lastSoundBannerSeq) {
            lastSoundBannerSeq = updated.statusBannerSeq();
            playEventSound(updated);
        }
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = RouletteClientState.get().current();
        }
        layout = computeLayout();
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
                snapshot = RouletteClientState.get().current();
            }
            layout = computeLayout();
            hitZones.clear();

            Rect panel = layout.panel();
            McGuiChrome.drawTexturedContainerPanel(
                    g, panel.x(), panel.y(), panel.w(), panel.h());

            long nowMs = System.currentTimeMillis();
            FrameState frame = computeSmoothWheelFrame(snapshot, partialTick, nowMs);
            String hoveredSpotId = RouletteLayoutMath.hitTestSpot(layout, mouseX, mouseY);

            renderHeader(g, snapshot, mouseX, mouseY);
            renderWheelArea(g, snapshot, frame);
            renderHistoryBar(g, snapshot);
            renderBettingBoard(g, snapshot, frame, hoveredSpotId);
            renderSeatStrip(g, snapshot);
            renderDeckBar(g, snapshot, mouseX, mouseY);

            if (hoveredSpotId != null) {
                renderHoverTooltip(g, snapshot, hoveredSpotId, mouseX, mouseY);
            }

            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguRouletteScreen render failed", t);
            }
        }
    }

    private FrameState computeSmoothWheelFrame(
            RouletteSnapshot snap, float partialTick, long nowMs) {
        boolean reduceMotion = FovClientSettings.reduceMotion();
        if ("SPINNING".equalsIgnoreCase(snap.phase()) && !reduceMotion) {
            double dtSec = Math.max(0.0, (nowMs - lastSnapAtMs) / 1000.0);
            double maxTicks = Math.max(1, snap.spinTotalTicks());
            double smoothTotal = Math.min(maxTicks, lastSnapElapsedTicks + dtSec * 20.0);
            int smoothTicks = (int) Math.floor(smoothTotal);
            float smoothPartial = (float) (smoothTotal - smoothTicks);
            return RouletteWheelAnimator.compute(
                    snap.phase(),
                    snap.winningNumber(),
                    snap.spinSeed(),
                    smoothTicks,
                    smoothPartial,
                    snap.spinTotalTicks(),
                    false,
                    nowMs);
        }
        return RouletteWheelAnimator.compute(
                snap.phase(),
                snap.winningNumber(),
                snap.spinSeed(),
                snap.spinElapsedTicks(),
                partialTick,
                snap.spinTotalTicks(),
                reduceMotion,
                nowMs);
    }

    private void renderHeader(
            GuiGraphicsExtractor g, RouletteSnapshot snap, int mouseX, int mouseY) {
        Rect h = layout.header();
        McGuiChrome.drawWoodHeaderBar(
                g, h.x(), h.y(), h.w(), h.h(), LoungeCardRenderer.BRASS_TRIM);

        boolean canInst = !snap.installId().isEmpty();
        Rect closeR = layout.closeButton();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, closeR, "×", closeR.contains(mouseX, mouseY), true, false, 0xFF7B2626);
        hitZones.add(new HitZone(closeR, this::onClose, true));

        Rect classicR = layout.classicButton();
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                classicR,
                "旧GUI",
                canInst && classicR.contains(mouseX, mouseY),
                canInst,
                false,
                0xFF5A4634);
        hitZones.add(
                new HitZone(
                        classicR,
                        () -> {
                            if (trySendAction(RouletteAction.openClassic(snap.installId()))) {
                                playClick();
                            }
                        },
                        canInst));

        Rect settingsR = layout.settingsButton();
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                settingsR,
                "設定",
                canInst && settingsR.contains(mouseX, mouseY),
                canInst,
                false,
                0xFF4A3D30);
        hitZones.add(
                new HitZone(
                        settingsR,
                        () -> {
                            if (trySendAction(RouletteAction.openLauncher(snap.installId()))) {
                                playClick();
                            }
                        },
                        canInst));

        boolean prac = snap.practiceMode();
        String balStr = prac
                ? "練習: " + LoungeCardRenderer.formatChips(snap.practiceChips())
                : "所持: " + LoungeCardRenderer.formatChips(snap.playerBalanceMinor() / 100L) + "C";
        int balRight = settingsR.x() - 3;
        int titleX = h.x() + 8;
        String modeLbl = prac ? "[練習]" : "[本番]";
        int modeW = font.width(modeLbl) + 6;
        int minTitleSpace = Math.min(72, Math.max(36, (balRight - titleX - modeW) / 3));
        int maxBalW = Math.max(44, balRight - (titleX + minTitleSpace + modeW + 6));
        int balW = Math.min(maxBalW, font.width(balStr) + 10);
        Rect balR = new Rect(balRight - balW, h.y() + 2, balW, Math.max(10, h.h() - 4));
        McGuiChrome.drawDarkCounter(g, balR.x(), balR.y(), balR.w(), balR.h());
        int balCol = prac ? LoungeCardRenderer.SAGE_EMERALD : McUiPalette.DARK_GOLD;
        g.text(
                font,
                LoungeCardRenderer.trim(font, balStr, Math.max(12, balR.w() - 6)),
                balR.x() + 3,
                balR.y() + Math.max(1, (balR.h() - 8) / 2),
                balCol,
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
            boolean locked = !fuguCanReturnToMenu() || HubMenuReturnGuard.isRaidLocked();
            boolean hovered = backRect.contains(mouseX, mouseY);
            HubBackButtons.drawStoneBackButton(
                    g,
                    font,
                    backRect.x(),
                    backRect.y(),
                    backRect.width(),
                    backRect.height(),
                    hovered,
                    !locked);
            hitZones.add(
                    new HitZone(
                            new Rect(
                                    backRect.x(),
                                    backRect.y(),
                                    backRect.width(),
                                    backRect.height()),
                            () ->
                                    HubBackButtons.triggerReturn(
                                            this,
                                            "lounge",
                                            () -> isBackToMenuAllowed(currentSnapshot()),
                                            this::notifyCloseOnce),
                            true));
            if (hovered && locked) {
                g.setComponentTooltipForNextFrame(
                        font,
                        List.of(Component.literal(HubMenuReturnGuard.lockReason(this))),
                        mouseX,
                        mouseY);
            }
            backInHeader = backRect.y() >= h.y() && backRect.y() < h.bottom();
        }

        int maxTitleW = Math.max(20, balR.x() - 4 - modeW - 4 - titleX);
        if (backInHeader) {
            maxTitleW = Math.max(20, Math.min(maxTitleW, backRect.x() - 4 - modeW - 4 - titleX));
        }
        String rawTitle = snap.title().isBlank() ? "ヨーロピアン・ルーレット" : snap.title();
        String shownTitle = LoungeCardRenderer.trim(font, rawTitle, maxTitleW);
        int ty = h.y() + Math.max(2, (h.h() - 8) / 2);
        g.text(font, shownTitle, titleX, ty, LoungeCardRenderer.IVORY_TEXT, true);

        int modeX = titleX + font.width(shownTitle) + 4;
        int modeRightLimit = backInHeader ? Math.min(balR.x() - 3, backRect.x() - 3) : balR.x() - 3;
        if (modeX + modeW <= modeRightLimit) {
            Rect mr = new Rect(modeX, h.y() + 2, modeW, Math.max(10, h.h() - 4));
            g.fill(mr.x(), mr.y(), mr.right(), mr.bottom(), prac ? MODE_PRAC_BG : MODE_REAL_BG);
            g.outline(
                    mr.x(),
                    mr.y(),
                    mr.w(),
                    mr.h(),
                    prac ? LoungeCardRenderer.SAGE_EMERALD : LoungeCardRenderer.BRASS_TRIM);
            g.centeredText(
                    font,
                    modeLbl,
                    mr.x() + mr.w() / 2,
                    mr.y() + Math.max(1, (mr.h() - 8) / 2),
                    prac ? LoungeCardRenderer.SAGE_EMERALD : MODE_REAL_FG);
        }
    }

    private void renderWheelArea(
            GuiGraphicsExtractor g, RouletteSnapshot snap, FrameState frame) {
        Rect wa = layout.wheelArea();
        LoungeCardRenderer.drawWarmInsetWell(g, wa.x(), wa.y(), wa.w(), wa.h());
        g.outline(wa.x(), wa.y(), wa.w(), wa.h(), LoungeCardRenderer.BRASS_DARK);

        boolean hasBanner = !snap.statusBanner().isBlank();
        int plaqueH = hasBanner ? 27 : 16;
        int topHeaderH = wa.h() >= 155 ? 11 : 0;
        int wheelAvailH = Math.max(36, wa.h() - plaqueH - topHeaderH - 6);
        int outerR = Math.max(18, Math.min(wa.w() - 10, wheelAvailH) / 2);
        int cx = wa.x() + wa.w() / 2;
        int cy = wa.y() + topHeaderH + 3 + wheelAvailH / 2;

        if (topHeaderH > 0) {
            String roundLbl = snap.roundNumber() > 0
                    ? "ROUND #" + snap.roundNumber()
                    : "EUROPEAN WHEEL";
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, roundLbl, wa.w() - 8),
                    cx,
                    wa.y() + 3,
                    LoungeCardRenderer.IVORY_MUTED);
        }

        drawProceduralWheel(g, cx, cy, outerR, snap, frame);
        drawWheelDeflectors(g, cx, cy, outerR);
        if (frame.ballVisible()) {
            drawIvoryBall(g, cx, cy, outerR, frame);
        }

        // Status & result plaque cleanly anchored at bottom of wheelArea
        int py = wa.bottom() - plaqueH - 2;
        Rect plaque = new Rect(wa.x() + 3, py, Math.max(20, wa.w() - 6), plaqueH);
        boolean isResult = "RESULT".equalsIgnoreCase(snap.phase()) && snap.winningNumber() >= 0;
        boolean isSpinning = "SPINNING".equalsIgnoreCase(snap.phase());
        int borderCol = isResult
                ? lerpGoldPulse(LoungeCardRenderer.BRASS_DARK, LoungeCardRenderer.CARD_GLOW_GOLD, frame.winGlowPulse())
                : LoungeCardRenderer.MAHOGANY_OUTLINE;
        g.fill(plaque.x(), plaque.y(), plaque.right(), plaque.bottom(), McUiPalette.COUNTER_BG);
        g.outline(plaque.x(), plaque.y(), plaque.w(), plaque.h(), borderCol);

        int line1Y = plaque.y() + 3;
        if (isResult) {
            int win = snap.winningNumber();
            String numTag = colorNameJp(win) + " " + win;
            int tagBg = pocketFillColor(win, false);
            int tagW = Math.min(plaque.w() / 2, font.width(numTag) + 8);
            Rect tagR = new Rect(plaque.x() + 2, plaque.y() + 2, tagW, 11);
            g.fill(tagR.x(), tagR.y(), tagR.right(), tagR.bottom(), tagBg);
            g.outline(tagR.x(), tagR.y(), tagR.w(), tagR.h(), LoungeCardRenderer.BRASS_TRIM);
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, numTag, tagR.w() - 4),
                    tagR.x() + tagR.w() / 2,
                    tagR.y() + 2,
                    LoungeCardRenderer.IVORY_TEXT);

            long net = snap.viewerLastNetUnits();
            long payout = snap.viewerLastPayoutUnits();
            String resTxt;
            int resCol;
            if (payout > 0L || net > 0L) {
                String unit = snap.practiceMode() ? "" : "C";
                resTxt = (net > 0L ? "+" : (net < 0L ? "-" : "")) + LoungeCardRenderer.formatChips(Math.abs(net)) + unit;
                resCol = net > 0L ? LoungeCardRenderer.SAGE_EMERALD : (net < 0L ? McUiPalette.DARK_CORAL_RED : McUiPalette.DARK_GOLD);
            } else if (net < 0L) {
                resTxt = "ハズレ";
                resCol = LoungeCardRenderer.IVORY_MUTED;
            } else {
                resTxt = "結果確定";
                resCol = McUiPalette.DARK_GOLD;
            }
            int rx = tagR.right() + 4;
            int maxRw = Math.max(12, plaque.right() - 2 - rx);
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, resTxt, maxRw),
                    rx,
                    line1Y,
                    resCol,
                    true);
        } else if (isSpinning) {
            g.centeredText(font, "回転中...", plaque.x() + plaque.w() / 2, line1Y, McUiPalette.DARK_GOLD);
        } else if (snap.countdownSeconds() > 0) {
            String cd = "自動スピン: " + snap.countdownSeconds() + "秒";
            int cdCol = snap.countdownSeconds() <= 5 ? McUiPalette.DARK_RED : McUiPalette.DARK_GOLD;
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, cd, plaque.w() - 6),
                    plaque.x() + plaque.w() / 2,
                    line1Y,
                    cdCol);
        } else {
            g.centeredText(
                    font,
                    "チップを配置",
                    plaque.x() + plaque.w() / 2,
                    line1Y,
                    LoungeCardRenderer.IVORY_MUTED);
        }

        if (hasBanner) {
            String compactBanner = formatCompactBanner(snap.statusBanner(), snap.practiceMode());
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, compactBanner, plaque.w() - 6),
                    plaque.x() + plaque.w() / 2,
                    plaque.y() + 15,
                    LoungeCardRenderer.IVORY_MUTED);
        }
    }

    private void drawProceduralWheel(
            GuiGraphicsExtractor g,
            int cx,
            int cy,
            int outerR,
            RouletteSnapshot snap,
            FrameState frame) {
        boolean highlightWin =
                ("RESULT".equalsIgnoreCase(snap.phase()) || frame.winGlowPulse() > 0.05)
                        && snap.winningNumber() >= 0;
        int winNum = snap.winningNumber();
        double wheelDeg = frame.wheelAngleDeg();
        double rSqMax = (outerR + 0.5) * (outerR + 0.5);

        for (int dy = -outerR; dy <= outerR; dy++) {
            int y = cy + dy;
            int runStart = Integer.MIN_VALUE;
            int runCol = 0;
            for (int dx = -outerR; dx <= outerR; dx++) {
                double distSq = dx * (double) dx + dy * (double) dy;
                if (distSq > rSqMax) {
                    if (runStart != Integer.MIN_VALUE) {
                        g.fill(cx + runStart, y, cx + dx, y + 1, runCol);
                        runStart = Integer.MIN_VALUE;
                    }
                    continue;
                }
                double rNorm = Math.sqrt(distSq) / outerR;
                int col = sampleWheelPixel(dx, dy, rNorm, wheelDeg, highlightWin, winNum, frame.winGlowPulse());
                if (runStart == Integer.MIN_VALUE) {
                    runStart = dx;
                    runCol = col;
                } else if (col != runCol) {
                    g.fill(cx + runStart, y, cx + dx, y + 1, runCol);
                    runStart = dx;
                    runCol = col;
                }
            }
            if (runStart != Integer.MIN_VALUE) {
                g.fill(cx + runStart, y, cx + outerR + 1, y + 1, runCol);
            }
        }
    }

    private static int sampleWheelPixel(
            int dx,
            int dy,
            double rNorm,
            double wheelDeg,
            boolean highlightWin,
            int winNum,
            double winPulse) {
        if (rNorm >= 0.96) {
            return 0xFF1A0D06;
        }
        if (rNorm >= 0.93) {
            return 0xFF3A2010;
        }
        if (rNorm >= 0.85) {
            return (rNorm >= 0.89 && rNorm <= 0.915) ? 0xFF5C361E : 0xFF472714;
        }
        if (rNorm >= 0.81) {
            return rNorm >= 0.83 ? LoungeCardRenderer.BRASS_TRIM : LoungeCardRenderer.BRASS_DARK;
        }

        double angleDeg = Math.toDegrees(Math.atan2(dx, -dy));
        double relDeg = RouletteWheelAnimator.normalizeDeg(angleDeg - wheelDeg);

        if (rNorm >= 0.45) {
            double shifted = RouletteWheelAnimator.normalizeDeg(relDeg + (180.0 / RouletteSpotCatalog.POCKET_COUNT));
            double pocketPos = shifted * RouletteSpotCatalog.POCKET_COUNT / 360.0;
            int idx = Math.min(RouletteSpotCatalog.POCKET_COUNT - 1, (int) Math.floor(pocketPos));
            double frac = pocketPos - idx;
            if (frac < 0.08 || frac > 0.92) {
                return LoungeCardRenderer.BRASS_TRIM;
            }
            int pocketNum = WHEEL_SEQ[idx];
            boolean innerBand = rNorm < 0.65;
            int base = pocketFillColor(pocketNum, innerBand);
            if (highlightWin && pocketNum == winNum) {
                return lerpGoldPulse(base, LoungeCardRenderer.CARD_GLOW_GOLD, 0.35 + 0.45 * winPulse);
            }
            return base;
        }
        if (rNorm >= 0.41) {
            return rNorm >= 0.43 ? LoungeCardRenderer.BRASS_TRIM : LoungeCardRenderer.BRASS_DARK;
        }
        // Rotating 4-spoke brass turret on walnut center cone
        if (rNorm < 0.11) {
            return rNorm < 0.06 ? 0xFFF2D074 : LoungeCardRenderer.BRASS_TRIM;
        }
        double spokeMod = relDeg % 90.0;
        if (rNorm <= 0.36 && (spokeMod < 6.5 || spokeMod > 83.5)) {
            return LoungeCardRenderer.BRASS_TRIM;
        }
        return rNorm < 0.24 ? 0xFF5A341D : 0xFF3E2212;
    }

    private static void drawWheelDeflectors(GuiGraphicsExtractor g, int cx, int cy, int outerR) {
        double defR = outerR * 0.885;
        for (int i = 0; i < 8; i++) {
            double rad = Math.toRadians(i * 45.0);
            int dx = cx + (int) Math.round(Math.sin(rad) * defR);
            int dy = cy - (int) Math.round(Math.cos(rad) * defR);
            g.fill(dx - 1, dy - 1, dx + 2, dy + 2, LoungeCardRenderer.BRASS_DARK);
            g.fill(dx, dy, dx + 1, dy + 1, LoungeCardRenderer.CARD_GLOW_GOLD);
        }
    }

    private static void drawIvoryBall(
            GuiGraphicsExtractor g, int cx, int cy, int outerR, FrameState frame) {
        double rad = Math.toRadians(frame.ballAngleDeg());
        double br = frame.ballRadiusNorm() * outerR;
        int bx = cx + (int) Math.round(Math.sin(rad) * br);
        int by = cy - (int) Math.round(Math.cos(rad) * br);
        g.fill(bx - 1, by - 1, bx + 3, by + 3, 0x88000000);
        g.fill(bx - 2, by - 1, bx + 2, by + 2, 0xFFE2DBCA);
        g.fill(bx - 1, by - 2, bx + 2, by + 2, 0xFFE2DBCA);
        g.fill(bx - 1, by - 1, bx + 1, by + 1, 0xFFFDFBF5);
        g.fill(bx - 1, by - 1, bx, by, 0xFFFFFFFF);
    }

    private void renderHistoryBar(GuiGraphicsExtractor g, RouletteSnapshot snap) {
        Rect hb = layout.historyBar();
        LoungeCardRenderer.drawWarmInsetWell(g, hb.x(), hb.y(), hb.w(), hb.h());
        g.outline(hb.x(), hb.y(), hb.w(), hb.h(), LoungeCardRenderer.MAHOGANY_OUTLINE);
        if (hb.w() < 10 || hb.h() < 10) {
            return;
        }
        g.enableScissor(hb.x() + 1, hb.y() + 1, hb.right() - 1, hb.bottom() - 1);
        try {
            List<Integer> hist = snap.history();
            int row1Y = hb.y() + 3;
            if (hist.isEmpty()) {
                g.text(
                        font,
                        LoungeCardRenderer.trim(font, "履歴: スピン待ち", hb.w() - 8),
                        hb.x() + 4,
                        row1Y + 1,
                        LoungeCardRenderer.IVORY_MUTED,
                        true);
            } else {
                int x = hb.x() + 3;
                for (int i = 0; i < hist.size(); i++) {
                    int num = hist.get(i);
                    String s = String.valueOf(num);
                    int pw = Math.max(12, font.width(s) + 5);
                    if (x + pw > hb.right() - 3) {
                        break;
                    }
                    g.fill(x, row1Y, x + pw, row1Y + 11, pocketFillColor(num, false));
                    g.outline(
                            x,
                            row1Y,
                            pw,
                            11,
                            i == 0 ? HOVER_GOLD_BORDER : LoungeCardRenderer.MAHOGANY_OUTLINE);
                    g.centeredText(font, s, x + pw / 2, row1Y + 2, LoungeCardRenderer.IVORY_TEXT);
                    x += pw + 2;
                }
            }

            if (hb.h() >= 27 && (!snap.hotNumbers().isEmpty() || !snap.coldNumbers().isEmpty())) {
                int row2Y = hb.y() + 17;
                int x = hb.x() + 3;
                if (!snap.hotNumbers().isEmpty()) {
                    g.text(font, "HOT", x, row2Y + 1, HOT_BADGE_TEXT, true);
                    x += font.width("HOT") + 3;
                    for (int i = 0; i < Math.min(3, snap.hotNumbers().size()); i++) {
                        int num = snap.hotNumbers().get(i);
                        String s = String.valueOf(num);
                        int pw = Math.max(11, font.width(s) + 4);
                        if (x + pw > hb.right() - 3) {
                            break;
                        }
                        g.fill(x, row2Y, x + pw, row2Y + 10, pocketFillColor(num, false));
                        g.outline(x, row2Y, pw, 10, HOT_BADGE_TEXT);
                        g.centeredText(font, s, x + pw / 2, row2Y + 1, LoungeCardRenderer.IVORY_TEXT);
                        x += pw + 2;
                    }
                    x += 3;
                }
                if (!snap.coldNumbers().isEmpty() && x + 28 < hb.right() - 3) {
                    g.text(font, "COLD", x, row2Y + 1, COLD_BADGE_TEXT, true);
                    x += font.width("COLD") + 3;
                    for (int i = 0; i < Math.min(3, snap.coldNumbers().size()); i++) {
                        int num = snap.coldNumbers().get(i);
                        String s = String.valueOf(num);
                        int pw = Math.max(11, font.width(s) + 4);
                        if (x + pw > hb.right() - 3) {
                            break;
                        }
                        g.fill(x, row2Y, x + pw, row2Y + 10, pocketFillColor(num, false));
                        g.outline(x, row2Y, pw, 10, COLD_BADGE_TEXT);
                        g.centeredText(font, s, x + pw / 2, row2Y + 1, LoungeCardRenderer.IVORY_TEXT);
                        x += pw + 2;
                    }
                }
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderBettingBoard(
            GuiGraphicsExtractor g,
            RouletteSnapshot snap,
            FrameState frame,
            String hoveredSpotId) {
        Rect ba = layout.boardArea();
        LoungeCardRenderer.drawTableSurface(g, ba, snap.feltTheme(), false);
        FeltPalette felt = LoungeCardRenderer.feltPalette(snap.feltTheme());
        int gridLine = felt.line();

        SpotInfo hoveredInfo = hoveredSpotId == null ? null : RouletteSpotCatalog.byId(hoveredSpotId);
        boolean isResult = "RESULT".equalsIgnoreCase(snap.phase()) && snap.winningNumber() >= 0;
        int winNum = isResult ? snap.winningNumber() : -1;

        java.util.Map<String, SpotBetView> activeBetMap = new java.util.HashMap<>();
        for (SpotBetView bet : snap.bets()) {
            if (bet.amountUnits() > 0L || bet.othersAmountUnits() > 0L) {
                activeBetMap.put(bet.spotId().toUpperCase(Locale.ROOT), bet);
            }
        }

        // 0 Cell
        Rect zero = layout.zeroCell();
        drawNumberCell(
                g,
                zero,
                0,
                POCKET_GREEN,
                gridLine,
                hoveredInfo != null && hoveredInfo.covers(0),
                winNum == 0,
                frame.winGlowPulse(),
                activeBetMap.containsKey("S_0"));

        // 1..36 Grid Cells
        Rect grid = layout.gridArea();
        int cw = layout.cellW();
        int ch = layout.cellH();
        for (int c = 0; c < 12; c++) {
            for (int r = 0; r < 3; r++) {
                int n = 3 * c + (3 - r);
                Rect cell = new Rect(grid.x() + c * cw, grid.y() + r * ch, cw, ch);
                int bg = RouletteSpotCatalog.isRed(n) ? CELL_RED : CELL_BLACK;
                drawNumberCell(
                        g,
                        cell,
                        n,
                        bg,
                        gridLine,
                        hoveredInfo != null && hoveredInfo.covers(n),
                        winNum == n,
                        frame.winGlowPulse(),
                        activeBetMap.containsKey("S_" + n));
            }
        }

        // Outside bets: Columns, Dozens, Even-Money
        drawOutsideCell(g, layout.col3Rect(), "2:1", felt.deep(), gridLine, "COL_3".equals(hoveredSpotId), 0, activeBetMap.get("COL_3"), false);
        drawOutsideCell(g, layout.col2Rect(), "2:1", felt.deep(), gridLine, "COL_2".equals(hoveredSpotId), 0, activeBetMap.get("COL_2"), false);
        drawOutsideCell(g, layout.col1Rect(), "2:1", felt.deep(), gridLine, "COL_1".equals(hoveredSpotId), 0, activeBetMap.get("COL_1"), false);

        drawOutsideCell(g, layout.doz1Rect(), "1st 12", felt.deep(), gridLine, "DOZ_1".equals(hoveredSpotId), 0, activeBetMap.get("DOZ_1"), true);
        drawOutsideCell(g, layout.doz2Rect(), "2nd 12", felt.deep(), gridLine, "DOZ_2".equals(hoveredSpotId), 0, activeBetMap.get("DOZ_2"), true);
        drawOutsideCell(g, layout.doz3Rect(), "3rd 12", felt.deep(), gridLine, "DOZ_3".equals(hoveredSpotId), 0, activeBetMap.get("DOZ_3"), true);

        drawOutsideCell(g, layout.lowRect(), "1-18", felt.deep(), gridLine, "LOW".equals(hoveredSpotId), 0, activeBetMap.get("LOW"), true);
        drawOutsideCell(g, layout.evenRect(), "偶数", felt.deep(), gridLine, "EVEN".equals(hoveredSpotId), 0, activeBetMap.get("EVEN"), true);
        drawOutsideCell(g, layout.redRect(), "赤", CELL_RED, gridLine, "RED".equals(hoveredSpotId), 1, activeBetMap.get("RED"), true);
        drawOutsideCell(g, layout.blackRect(), "黒", CELL_BLACK, gridLine, "BLACK".equals(hoveredSpotId), 2, activeBetMap.get("BLACK"), true);
        drawOutsideCell(g, layout.oddRect(), "奇数", felt.deep(), gridLine, "ODD".equals(hoveredSpotId), 0, activeBetMap.get("ODD"), true);
        drawOutsideCell(g, layout.highRect(), "19-36", felt.deep(), gridLine, "HIGH".equals(hoveredSpotId), 0, activeBetMap.get("HIGH"), true);

        // Hover target diamond on exact anchor (split/corner/street/six-line precision)
        if (hoveredSpotId != null) {
            Point anchor = RouletteLayoutMath.spotAnchor(layout, hoveredSpotId);
            if (anchor != null) {
                drawTargetDiamond(g, anchor.x(), anchor.y());
            }
        }

        // Placed chip stacks with clean collision avoidance (zero adjacent chip overlap & zero outside label collision)
        int chipR = cw >= 24 ? 5 : 4;
        List<SpotBetView> visibleBets = new ArrayList<>();
        for (SpotBetView bet : snap.bets()) {
            if (bet.amountUnits() > 0L || bet.othersAmountUnits() > 0L) {
                visibleBets.add(bet);
            }
        }
        int nBets = visibleBets.size();
        int[] cxArr = new int[nBets];
        int[] cyArr = new int[nBets];
        int[] halfWArr = new int[nBets];
        int[] halfHArr = new int[nBets];
        boolean[] outsideArr = new boolean[nBets];
        boolean[] straightArr = new boolean[nBets];
        boolean[] validArr = new boolean[nBets];
        for (int i = 0; i < nBets; i++) {
            SpotBetView bet = visibleBets.get(i);
            String sid = bet.spotId().toUpperCase(Locale.ROOT);
            Point anchor = RouletteLayoutMath.spotAnchor(layout, sid);
            if (anchor == null) {
                continue;
            }
            validArr[i] = true;
            long dispAmt = bet.amountUnits() > 0L ? bet.amountUnits() : bet.othersAmountUnits();
            String lbl = formatChipLabel(dispAmt);
            int lw = font.width(lbl);
            int hw = Math.max(chipR + 1, (cw >= 18 && lw <= chipR * 2 + 8) ? (lw / 2 + 2) : (chipR + 1));
            int hh = Math.max(chipR + 1, 5);
            halfWArr[i] = hw;
            halfHArr[i] = hh;
            Rect wideOut = wideOutsideBoxFor(layout, sid);
            if (wideOut != null && canPlaceOutsideSideBySide(wideOut, outsideLabelFor(sid), outsideSwatchFor(sid), hw * 2)) {
                outsideArr[i] = true;
                cxArr[i] = Math.max(wideOut.x() + hw + 2, wideOut.right() - hw - 3);
                cyArr[i] = wideOut.y() + wideOut.h() / 2;
            } else if (wideOut != null) {
                outsideArr[i] = true;
                cxArr[i] = wideOut.x() + wideOut.w() / 2;
                cyArr[i] = wideOut.y() + wideOut.h() / 2;
            } else {
                cxArr[i] = anchor.x();
                cyArr[i] = anchor.y();
                straightArr[i] = sid.startsWith("S_");
            }
        }
        Rect boardBounds = layout.boardArea();
        for (int pass = 0; pass < 6; pass++) {
            for (int i = 0; i < nBets; i++) {
                if (!validArr[i] || outsideArr[i]) {
                    continue;
                }
                for (int j = i + 1; j < nBets; j++) {
                    if (!validArr[j] || outsideArr[j]) {
                        continue;
                    }
                    int dx = cxArr[j] - cxArr[i];
                    int dy = cyArr[j] - cyArr[i];
                    int minDx = halfWArr[i] + halfWArr[j] + 2;
                    int minDy = halfHArr[i] + halfHArr[j] + 1;
                    if (Math.abs(dx) < minDx && Math.abs(dy) < minDy) {
                        int overlapX = minDx - Math.abs(dx);
                        int dir = dx >= 0 ? 1 : -1;
                        int pushI;
                        int pushJ;
                        if (straightArr[i] && !straightArr[j]) {
                            pushI = overlapX;
                            pushJ = 0;
                        } else if (!straightArr[i] && straightArr[j]) {
                            pushI = 0;
                            pushJ = overlapX;
                        } else {
                            pushI = overlapX / 2;
                            pushJ = overlapX - pushI;
                        }
                        cxArr[i] = Math.max(boardBounds.x() + halfWArr[i] + 2, Math.min(boardBounds.right() - halfWArr[i] - 2, cxArr[i] - dir * pushI));
                        cxArr[j] = Math.max(boardBounds.x() + halfWArr[j] + 2, Math.min(boardBounds.right() - halfWArr[j] - 2, cxArr[j] + dir * pushJ));
                    }
                }
            }
        }
        for (int i = 0; i < nBets; i++) {
            if (validArr[i]) {
                drawSpotChipStack(g, cxArr[i], cyArr[i], visibleBets.get(i), cw, chipR);
            }
        }
    }

    private void drawNumberCell(
            GuiGraphicsExtractor g,
            Rect cell,
            int number,
            int plaqueColor,
            int gridLine,
            boolean coveredHover,
            boolean isWinner,
            double winPulse,
            boolean hasStraightChip) {
        g.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), plaqueColor);
        g.outline(cell.x(), cell.y(), cell.w(), cell.h(), gridLine);
        if (coveredHover) {
            g.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), HOVER_GOLD_FILL);
            g.outline(cell.x(), cell.y(), cell.w(), cell.h(), HOVER_GOLD_BORDER);
        }
        if (isWinner) {
            int pulseCol = lerpGoldPulse(LoungeCardRenderer.BRASS_TRIM, 0xFFFFE57F, winPulse);
            g.fill(cell.x() + 1, cell.y() + 1, cell.right() - 1, cell.bottom() - 1, 0x44FFE57F);
            g.outline(cell.x(), cell.y(), cell.w(), cell.h(), pulseCol);
            if (cell.w() >= 10 && cell.h() >= 10) {
                g.outline(cell.x() + 1, cell.y() + 1, cell.w() - 2, cell.h() - 2, pulseCol);
            }
        }
        if (!hasStraightChip) {
            String numStr = String.valueOf(number);
            g.centeredText(
                    font,
                    numStr,
                    cell.x() + cell.w() / 2,
                    cell.y() + Math.max(1, (cell.h() - 8) / 2),
                    LoungeCardRenderer.IVORY_TEXT);
        }
        if (isWinner && cell.w() >= 12 && cell.h() >= 12) {
            // Miniature gold/ivory dolly marker icon in top-right corner
            int dx = cell.right() - 6;
            int dy = cell.y() + 2;
            g.fill(dx, dy, dx + 4, dy + 4, LoungeCardRenderer.BRASS_TRIM);
            g.fill(dx + 1, dy + 1, dx + 3, dy + 3, LoungeCardRenderer.IVORY_TEXT);
        }
    }

    private void drawOutsideCell(
            GuiGraphicsExtractor g,
            Rect r,
            String label,
            int bg,
            int gridLine,
            boolean hovered,
            int swatchKind,
            SpotBetView activeBet,
            boolean wideBox) {
        g.fill(r.x(), r.y(), r.right(), r.bottom(), bg);
        g.outline(r.x(), r.y(), r.w(), r.h(), hovered ? HOVER_GOLD_BORDER : gridLine);
        if (hovered) {
            g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.bottom() - 1, HOVER_GOLD_FILL);
        }
        boolean hasChip = activeBet != null;
        int chipPillW = 0;
        if (hasChip) {
            long dispAmt = activeBet.amountUnits() > 0L ? activeBet.amountUnits() : activeBet.othersAmountUnits();
            int chipR = layout.cellW() >= 24 ? 5 : 4;
            int lw = font.width(formatChipLabel(dispAmt));
            int hw = Math.max(chipR + 1, (layout.cellW() >= 18 && lw <= chipR * 2 + 8) ? (lw / 2 + 2) : (chipR + 1));
            chipPillW = hw * 2;
        }
        if (hasChip && (!wideBox || !canPlaceOutsideSideBySide(r, label, swatchKind, chipPillW))) {
            // Chip sits cleanly centered over this cell; omit underlying label so zero text/chip collision
            return;
        }
        if (swatchKind > 0 && r.w() >= 22 && r.h() >= 12) {
            int cx = r.x() + 7;
            int cy = r.y() + r.h() / 2;
            int col = swatchKind == 1 ? POCKET_RED : POCKET_BLACK;
            g.fill(cx - 3, cy - 1, cx + 4, cy + 2, LoungeCardRenderer.IVORY_TEXT);
            g.fill(cx - 1, cy - 3, cx + 2, cy + 4, LoungeCardRenderer.IVORY_TEXT);
            g.fill(cx - 2, cy - 2, cx + 3, cy + 3, col);
            int maxTxtW = hasChip ? Math.max(8, r.w() - chipPillW - 18) : Math.max(8, r.w() - 14);
            String txt = LoungeCardRenderer.trim(font, label, maxTxtW);
            g.text(
                    font,
                    txt,
                    cx + 5,
                    r.y() + Math.max(1, (r.h() - 8) / 2),
                    LoungeCardRenderer.IVORY_TEXT,
                    true);
            return;
        }
        if (hasChip) {
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, label, Math.max(10, r.w() - chipPillW - 10)),
                    r.x() + 4,
                    r.y() + Math.max(1, (r.h() - 8) / 2),
                    LoungeCardRenderer.IVORY_TEXT,
                    true);
            return;
        }
        g.centeredText(
                font,
                LoungeCardRenderer.trim(font, label, Math.max(8, r.w() - 4)),
                r.x() + r.w() / 2,
                r.y() + Math.max(1, (r.h() - 8) / 2),
                LoungeCardRenderer.IVORY_TEXT);
    }

    private boolean canPlaceOutsideSideBySide(Rect r, String label, int swatchKind, int chipPillW) {
        int labelW = font.width(label) + (swatchKind > 0 ? 12 : 4);
        return r.w() >= labelW + chipPillW + 9;
    }

    private static String outsideLabelFor(String spotId) {
        return switch (spotId) {
            case "DOZ_1" -> "1st 12";
            case "DOZ_2" -> "2nd 12";
            case "DOZ_3" -> "3rd 12";
            case "LOW" -> "1-18";
            case "EVEN" -> "偶数";
            case "RED" -> "赤";
            case "BLACK" -> "黒";
            case "ODD" -> "奇数";
            case "HIGH" -> "19-36";
            default -> "";
        };
    }

    private static int outsideSwatchFor(String spotId) {
        return "RED".equals(spotId) ? 1 : ("BLACK".equals(spotId) ? 2 : 0);
    }

    private static Rect wideOutsideBoxFor(RouletteLayout layout, String spotId) {
        return switch (spotId) {
            case "DOZ_1" -> layout.doz1Rect();
            case "DOZ_2" -> layout.doz2Rect();
            case "DOZ_3" -> layout.doz3Rect();
            case "LOW" -> layout.lowRect();
            case "EVEN" -> layout.evenRect();
            case "RED" -> layout.redRect();
            case "BLACK" -> layout.blackRect();
            case "ODD" -> layout.oddRect();
            case "HIGH" -> layout.highRect();
            default -> null;
        };
    }

    public static String formatCompactBanner(String raw, boolean practiceMode) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String s = raw.trim();
        int ni = s.indexOf(" に ");
        int bi = s.indexOf(" ベットしました");
        if (ni > 0 && bi > ni) {
            String spotPart = s.substring(0, ni).replaceAll("\\s*\\([^)]*\\)", "").trim();
            String amtPart = s.substring(ni + 3, bi).trim();
            if (amtPart.endsWith("C") || amtPart.endsWith("c")) {
                amtPart = amtPart.substring(0, amtPart.length() - 1).trim();
            }
            try {
                long amt = Long.parseLong(amtPart.replace(",", ""));
                return spotPart + " +" + formatChipLabel(amt) + (practiceMode ? "" : "C");
            } catch (NumberFormatException ignored) {
                return spotPart + " +" + amtPart + (practiceMode ? "" : "C");
            }
        }
        return s;
    }

    private static void drawTargetDiamond(GuiGraphicsExtractor g, int cx, int cy) {
        g.fill(cx - 2, cy, cx + 3, cy + 1, HOVER_GOLD_BORDER);
        g.fill(cx, cy - 2, cx + 1, cy + 3, HOVER_GOLD_BORDER);
        g.fill(cx - 1, cy - 1, cx + 2, cy + 2, LoungeCardRenderer.IVORY_TEXT);
        g.fill(cx, cy, cx + 1, cy + 1, 0xFF3A2408);
    }

    private void drawSpotChipStack(
            GuiGraphicsExtractor g, int cx, int cy, SpotBetView bet, int cellW, int r) {
        boolean hasMine = bet.amountUnits() > 0L;
        boolean hasOthers = bet.othersAmountUnits() > 0L;
        long displayAmt = hasMine ? bet.amountUnits() : bet.othersAmountUnits();
        int chipCol = chipColorForAmount(displayAmt);

        if (bet.winningSpot()) {
            g.outline(cx - r - 2, cy - r - 2, (r + 2) * 2 + 1, (r + 2) * 2 + 1, HOVER_GOLD_BORDER);
        }
        if (hasOthers && hasMine) {
            // Offset secondary chip underneath for co-seated players
            drawMiniChip(g, cx - 2, cy + 2, Math.max(4, r - 1), 0xFF545963, true);
        }
        drawMiniChip(g, cx, cy, r, hasMine ? chipCol : 0xFF5A606B, false);

        String lbl = formatChipLabel(displayAmt);
        int lw = font.width(lbl);
        if (cellW >= 18 && lw <= r * 2 + 8) {
            int by = cy - 4;
            int bx = cx - lw / 2;
            g.fill(bx - 2, by, bx + lw + 2, by + 8, 0xE6141210);
            g.text(font, lbl, bx, by, hasMine ? LoungeCardRenderer.IVORY_TEXT : LoungeCardRenderer.IVORY_MUTED, false);
        }
    }

    private static void drawMiniChip(
            GuiGraphicsExtractor g, int cx, int cy, int r, int fillCol, boolean shadowOnly) {
        // Drop shadow + octagonal casino chip disc
        g.fill(cx - r + 1, cy - r + 1, cx + r + 2, cy + r + 2, 0x66000000);
        g.fill(cx - r + 1, cy - r, cx + r, cy + r + 1, 0xFF141210);
        g.fill(cx - r, cy - r + 1, cx + r + 1, cy + r, 0xFF141210);
        g.fill(cx - r + 1, cy - r + 1, cx + r, cy + r, fillCol);
        if (!shadowOnly && r >= 4) {
            g.fill(cx - 1, cy - r + 1, cx + 2, cy - r + 2, LoungeCardRenderer.IVORY_TEXT);
            g.fill(cx - 1, cy + r - 1, cx + 2, cy + r, LoungeCardRenderer.IVORY_TEXT);
            g.fill(cx - r + 1, cy - 1, cx - r + 2, cy + 2, LoungeCardRenderer.IVORY_TEXT);
            g.fill(cx + r - 1, cy - 1, cx + r, cy + 2, LoungeCardRenderer.IVORY_TEXT);
            g.outline(cx - r + 2, cy - r + 2, (r - 2) * 2 + 1, (r - 2) * 2 + 1, LoungeCardRenderer.BRASS_TRIM);
        }
    }

    private void renderSeatStrip(GuiGraphicsExtractor g, RouletteSnapshot snap) {
        Rect ss = layout.seatStrip();
        LoungeCardRenderer.drawWarmInsetWell(g, ss.x(), ss.y(), ss.w(), ss.h());
        g.outline(ss.x(), ss.y(), ss.w(), ss.h(), LoungeCardRenderer.MAHOGANY_OUTLINE);
        List<RouletteSeatView> seats = snap.seats();
        if (seats.isEmpty()) {
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, "同卓プレイヤー待機中 (最大6人)", ss.w() - 10),
                    ss.x() + 5,
                    ss.y() + Math.max(2, (ss.h() - 8) / 2),
                    LoungeCardRenderer.IVORY_MUTED,
                    true);
            return;
        }
        int count = Math.min(6, seats.size());
        int gap = 3;
        int sw = Math.max(12, (ss.w() - 6 - gap * (count - 1)) / count);
        int sh = Math.max(12, ss.h() - 4);
        int sy = ss.y() + 2;
        boolean showResultDelta = "RESULT".equalsIgnoreCase(snap.phase());
        if (ss.w() < 8 || ss.h() < 8) {
            return;
        }
        g.enableScissor(ss.x() + 1, ss.y() + 1, ss.right() - 1, ss.bottom() - 1);
        try {
            for (int i = 0; i < count; i++) {
                RouletteSeatView seat = seats.get(i);
                int sx = ss.x() + 3 + i * (sw + gap);
                int curW = i == count - 1 ? Math.max(12, ss.right() - 3 - sx) : sw;
                if (sx >= ss.right() - 2 || curW <= 4) {
                    break;
                }
                Rect sr = new Rect(sx, sy, curW, sh);
                g.fill(sr.x(), sr.y(), sr.right(), sr.bottom(), McUiPalette.COUNTER_BG);
                g.outline(
                        sr.x(),
                        sr.y(),
                        sr.w(),
                        sr.h(),
                        seat.viewer() ? LoungeCardRenderer.BRASS_TRIM : LoungeCardRenderer.MAHOGANY_OUTLINE);

                String tag = seat.practiceMode() ? "[練]" : "[本]";
                String readyMark = seat.ready() ? " ✓" : "";
                String line1 = seat.name() + readyMark;
                String line2;
                int line2Col;
                if (showResultDelta && seat.lastNetUnits() != 0L) {
                    long net = seat.lastNetUnits();
                    line2 = (net > 0L ? "+" : "-") + formatChipLabel(Math.abs(net));
                    line2Col = net > 0L ? LoungeCardRenderer.SAGE_EMERALD : McUiPalette.DARK_CORAL_RED;
                } else {
                    line2 = tag + " " + formatChipLabel(seat.totalBetUnits());
                    line2Col = seat.practiceMode() ? LoungeCardRenderer.SAGE_EMERALD : McUiPalette.DARK_GOLD;
                }

                if (sh >= 19) {
                    g.text(
                            font,
                            LoungeCardRenderer.trim(font, line1, Math.max(4, curW - 6)),
                            sr.x() + 3,
                            sr.y() + 2,
                            seat.viewer() ? LoungeCardRenderer.IVORY_TEXT : LoungeCardRenderer.IVORY_MUTED,
                            true);
                    g.text(
                            font,
                            LoungeCardRenderer.trim(font, line2, Math.max(4, curW - 6)),
                            sr.x() + 3,
                            sr.y() + 11,
                            line2Col,
                            true);
                } else {
                    String one = seat.name() + " " + formatChipLabel(seat.totalBetUnits()) + readyMark;
                    g.text(
                            font,
                            LoungeCardRenderer.trim(font, one, Math.max(4, curW - 6)),
                            sr.x() + 3,
                            sr.y() + Math.max(1, (sh - 8) / 2),
                            seat.viewer() ? LoungeCardRenderer.IVORY_TEXT : LoungeCardRenderer.IVORY_MUTED,
                            true);
                }
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderDeckBar(
            GuiGraphicsExtractor g, RouletteSnapshot snap, int mouseX, int mouseY) {
        Rect db = layout.deckBar();
        LoungeCardRenderer.drawWarmInsetWell(g, db.x(), db.y(), db.w(), db.h());
        g.outline(db.x(), db.y(), db.w(), db.h(), LoungeCardRenderer.MAHOGANY_OUTLINE);

        boolean canInst = !snap.installId().isEmpty();
        boolean spinning = "SPINNING".equalsIgnoreCase(snap.phase());
        boolean prac = snap.practiceMode();

        // Mode toggle button
        Rect modeR = layout.modeToggleRect();
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                modeR,
                prac ? "練習" : "本番",
                canInst && !spinning && modeR.contains(mouseX, mouseY),
                canInst && !spinning,
                true,
                prac ? MODE_PRAC_BG : MODE_REAL_BG);
        g.outline(
                modeR.x(),
                modeR.y(),
                modeR.w(),
                modeR.h(),
                canInst && !spinning
                        ? (prac ? LoungeCardRenderer.SAGE_EMERALD : LoungeCardRenderer.BRASS_TRIM)
                        : McUiPalette.DISABLED_BTN_OUTLINE);
        hitZones.add(
                new HitZone(
                        modeR,
                        () -> {
                            if (trySendAction(RouletteAction.setMode(snap.installId(), !prac))) {
                                playClick();
                            }
                        },
                        canInst && !spinning));

        // Practice Reset button
        Rect resetR = layout.practiceResetRect();
        boolean canReset = canInst && prac && !spinning;
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                resetR,
                "補充",
                canReset && resetR.contains(mouseX, mouseY),
                canReset,
                false,
                0xFF285E3D);
        hitZones.add(
                new HitZone(
                        resetR,
                        () -> {
                            if (trySendAction(RouletteAction.resetPracticeChips(snap.installId()))) {
                                playConfirm();
                            }
                        },
                        canReset));

        // 5 Casino Chip Selector Buttons
        List<Rect> chipRects = layout.chipButtons();
        for (int i = 0; i < Math.min(CHIP_VALUES.length, chipRects.size()); i++) {
            Rect baseR = chipRects.get(i);
            long val = CHIP_VALUES[i];
            boolean selected = selectedChipCoins == val;
            Rect drawR = selected ? new Rect(baseR.x(), baseR.y() - 2, baseR.w(), baseR.h()) : baseR;
            boolean hovered = baseR.contains(mouseX, mouseY) || drawR.contains(mouseX, mouseY);
            int chipCol = chipColorForAmount(val);
            g.fill(drawR.x(), drawR.y(), drawR.right(), drawR.bottom(), chipCol);
            g.outline(
                    drawR.x(),
                    drawR.y(),
                    drawR.w(),
                    drawR.h(),
                    selected
                            ? HOVER_GOLD_BORDER
                            : (hovered ? LoungeCardRenderer.BRASS_TRIM : LoungeCardRenderer.MAHOGANY_OUTLINE));
            if (selected && drawR.w() >= 6 && drawR.h() >= 6) {
                g.outline(drawR.x() + 1, drawR.y() + 1, drawR.w() - 2, drawR.h() - 2, HOVER_GOLD_BORDER);
            }
            if (drawR.w() >= 10) {
                g.fill(drawR.x() + 2, drawR.y() + 1, drawR.x() + 4, drawR.y() + 2, LoungeCardRenderer.IVORY_TEXT);
                g.fill(drawR.right() - 4, drawR.y() + 1, drawR.right() - 2, drawR.y() + 2, LoungeCardRenderer.IVORY_TEXT);
                g.fill(drawR.x() + 2, drawR.bottom() - 2, drawR.x() + 4, drawR.bottom() - 1, LoungeCardRenderer.IVORY_TEXT);
                g.fill(drawR.right() - 4, drawR.bottom() - 2, drawR.right() - 2, drawR.bottom() - 1, LoungeCardRenderer.IVORY_TEXT);
            }
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, CHIP_LABELS[i], Math.max(8, drawR.w() - 4)),
                    drawR.x() + drawR.w() / 2,
                    drawR.y() + Math.max(1, (drawR.h() - 8) / 2),
                    LoungeCardRenderer.IVORY_TEXT);
            hitZones.add(
                    new HitZone(
                            drawR,
                            () -> {
                                selectedChipCoins = val;
                                playClick();
                            },
                            true));
        }

        // Undo, Clear, Rebet, Double
        boolean canUndo = canInst && !spinning && snap.viewerCanUndo();
        addDeckButton(
                g,
                layout.undoButton(),
                "戻す",
                canUndo,
                false,
                0,
                mouseX,
                mouseY,
                () -> {
                    if (trySendAction(RouletteAction.undoBet(snap.installId()))) {
                        playSoftPop();
                    }
                });

        boolean canClear = canInst && !spinning && snap.viewerTotalBetUnits() > 0L;
        addDeckButton(
                g,
                layout.clearButton(),
                "クリア",
                canClear,
                false,
                0xFF6B2D2D,
                mouseX,
                mouseY,
                () -> {
                    if (trySendAction(RouletteAction.clearBets(snap.installId()))) {
                        playSoftPop();
                    }
                });

        boolean canRebet = canInst && !spinning && snap.viewerCanRebet();
        addDeckButton(
                g,
                layout.rebetButton(),
                "前回",
                canRebet,
                false,
                0,
                mouseX,
                mouseY,
                () -> {
                    if (trySendAction(RouletteAction.rebet(snap.installId()))) {
                        playChipPlace();
                    }
                });

        boolean canDouble = canInst && !spinning && snap.viewerCanDouble();
        addDeckButton(
                g,
                layout.doubleButton(),
                "2倍",
                canDouble,
                false,
                0,
                mouseX,
                mouseY,
                () -> {
                    if (trySendAction(RouletteAction.doubleBets(snap.installId()))) {
                        playChipPlace();
                    }
                });

        // Spin CTA
        Rect spinR = layout.spinButton();
        boolean readyWait = !spinning && snap.viewerReady();
        boolean canSpin = canInst && !spinning && !readyWait && snap.viewerTotalBetUnits() > 0L;
        String spinLabel = spinning ? "回転中..." : (readyWait ? "待機中 ✓" : "スピン!");
        int spinAccent = readyWait ? 0xFF3E6B4B : (canSpin ? 0xFF1E6E42 : 0);
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                spinR,
                spinLabel,
                canSpin && spinR.contains(mouseX, mouseY),
                canSpin || readyWait,
                canSpin || readyWait,
                spinAccent);
        if (canSpin) {
            hitZones.add(
                    new HitZone(
                            spinR,
                            () -> {
                                if (trySendAction(RouletteAction.spin(snap.installId()))) {
                                    playUiSound("minecraft:block.note_block.harp", 0.65f, 1.15f);
                                }
                            },
                            true));
        }
    }

    private void addDeckButton(
            GuiGraphicsExtractor g,
            Rect r,
            String label,
            boolean enabled,
            boolean active,
            int accentBg,
            int mouseX,
            int mouseY,
            Runnable onPress) {
        LoungeCardRenderer.drawMahoganyButton(
                g, font, r, label, enabled && r.contains(mouseX, mouseY), enabled, active, accentBg);
        hitZones.add(new HitZone(r, onPress, enabled));
    }

    private void renderHoverTooltip(
            GuiGraphicsExtractor g,
            RouletteSnapshot snap,
            String spotId,
            int mouseX,
            int mouseY) {
        SpotInfo info = RouletteSpotCatalog.byId(spotId);
        if (info == null) {
            return;
        }
        long currentBet = 0L;
        for (SpotBetView bet : snap.bets()) {
            if (spotId.equalsIgnoreCase(bet.spotId())) {
                currentBet = bet.amountUnits();
                break;
            }
        }
        int maxTooltipTextW = Math.max(24, width - 14);
        String line1 = LoungeCardRenderer.trim(
                font, info.categoryJp() + " " + info.labelJp() + "  " + info.totalMultiplier() + "倍", maxTooltipTextW);
        String rawLine2;
        if (currentBet > 0L) {
            rawLine2 = "配置中: " + LoungeCardRenderer.formatChips(currentBet) + "  (左:+ / 右:-)";
        } else if (!snap.practiceMode() && snap.maxSpinWagerMinor() > 0L) {
            long spinLeft = Math.max(0L, (snap.maxSpinWagerMinor() / 100L) - snap.viewerTotalBetUnits());
            rawLine2 = "左:配置 / 右:取消  (残上限 " + formatChipLabel(spinLeft) + "C)";
        } else {
            rawLine2 = "左クリック: 配置 / 右クリック: 取消";
        }
        String line2 = LoungeCardRenderer.trim(font, rawLine2, maxTooltipTextW);

        Rect panelBounds = layout.panel();
        int minX = Math.max(3, panelBounds.x() + 4);
        int maxRight = Math.min(width - 3, panelBounds.right() - 4);
        int tw = Math.min(Math.max(24, maxRight - minX), Math.max(font.width(line1), font.width(line2)) + 10);
        int th = 24;
        int tx = mouseX + 8;
        int ty = mouseY - th - 6;
        if (tx + tw > maxRight) {
            tx = Math.max(minX, mouseX - tw - 8);
        }
        if (ty < 3) {
            ty = Math.min(Math.max(3, height - th - 3), mouseY + 12);
        }
        tx = Math.max(minX, Math.min(Math.max(minX, maxRight - tw), tx));
        ty = Math.max(3, Math.min(height - th - 3, ty));

        g.fill(tx, ty, tx + tw, ty + th, 0xEE181410);
        g.outline(tx, ty, tw, th, LoungeCardRenderer.BRASS_TRIM);
        g.text(font, line1, tx + 5, ty + 3, McUiPalette.DARK_GOLD, true);
        g.text(font, line2, tx + 5, ty + 13, LoungeCardRenderer.IVORY_TEXT, true);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        RouletteSnapshot snap = currentSnapshot();
        boolean spinning = "SPINNING".equalsIgnoreCase(snap.phase());
        boolean canInst = !snap.installId().isEmpty();

        if (event.button() == 0) {
            for (int i = hitZones.size() - 1; i >= 0; i--) {
                HitZone hz = hitZones.get(i);
                if (hz.enabled() && hz.rect().contains(event.x(), event.y())) {
                    hz.action().run();
                    return true;
                }
            }
        }

        if (canInst && !spinning && layout != null) {
            String spotId = RouletteLayoutMath.hitTestSpot(layout, (int) event.x(), (int) event.y());
            if (spotId != null) {
                if (event.button() == 0) {
                    if (trySendAction(RouletteAction.placeBet(snap.installId(), spotId, selectedChipCoins))) {
                        playChipPlace();
                    }
                    return true;
                }
                if (event.button() == 1) {
                    if (trySendAction(RouletteAction.removeBet(snap.installId(), spotId, selectedChipCoins))) {
                        playSoftPop();
                    }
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
            if (!fuguCanReturnToMenu()) {
                return true;
            }
            onClose();
            return true;
        }
        RouletteSnapshot snap = currentSnapshot();
        boolean canInst = !snap.installId().isEmpty();
        boolean spinning = "SPINNING".equalsIgnoreCase(snap.phase());

        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_5) {
            selectedChipCoins = CHIP_VALUES[key - GLFW.GLFW_KEY_1];
            playClick();
            return true;
        }
        if (key >= GLFW.GLFW_KEY_KP_1 && key <= GLFW.GLFW_KEY_KP_5) {
            selectedChipCoins = CHIP_VALUES[key - GLFW.GLFW_KEY_KP_1];
            playClick();
            return true;
        }
        if (key == GLFW.GLFW_KEY_SPACE && canInst && !spinning && !snap.viewerReady() && snap.viewerTotalBetUnits() > 0L) {
            if (trySendAction(RouletteAction.spin(snap.installId()))) {
                playUiSound("minecraft:block.note_block.harp", 0.65f, 1.15f);
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_Z && canInst && !spinning && snap.viewerCanUndo()) {
            if (trySendAction(RouletteAction.undoBet(snap.installId()))) {
                playSoftPop();
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_R && canInst && !spinning && snap.viewerCanRebet()) {
            if (trySendAction(RouletteAction.rebet(snap.installId()))) {
                playChipPlace();
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_C && canInst && !spinning && snap.viewerTotalBetUnits() > 0L) {
            if (trySendAction(RouletteAction.clearBets(snap.installId()))) {
                playSoftPop();
            }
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
            LoungeNetworking.sendRouletteAction(
                    RouletteAction.close(snapshot.installId(), closeGuard.generation()));
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private boolean trySendAction(RouletteAction action) {
        if (action == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastActionSentMs < ACTION_DEBOUNCE_MS) {
            return false;
        }
        boolean sent = LoungeNetworking.sendRouletteAction(action);
        if (sent) {
            lastActionSentMs = now;
        }
        return sent;
    }

    private void playEventSound(RouletteSnapshot snap) {
        String kind = snap.lastEventKind().trim().toUpperCase(Locale.ROOT);
        switch (kind) {
            case "WIN_JACKPOT" ->
                    playUiSound("minecraft:ui.toast.challenge_complete", 0.85f, 1.25f);
            case "WIN_BIG" ->
                    playUiSound("minecraft:ui.toast.challenge_complete", 0.72f, 1.10f);
            case "WIN_NORMAL", "WIN" ->
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.70f, 1.25f);
            case "SPIN_RESULT" -> {
                long net = snap.viewerLastNetUnits();
                long payout = snap.viewerLastPayoutUnits();
                if (net >= 10_000L || payout >= 20_000L) {
                    playUiSound("minecraft:ui.toast.challenge_complete", 0.85f, 1.25f);
                } else if (net >= 2_000L) {
                    playUiSound("minecraft:ui.toast.challenge_complete", 0.72f, 1.10f);
                } else if (net > 0L) {
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.70f, 1.25f);
                } else if (payout > 0L) {
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.55f, 1.00f);
                } else if (net < 0L) {
                    playSoftPop();
                }
            }
            case "SPIN_START", "SPIN" ->
                    playUiSound("minecraft:block.note_block.harp", 0.60f, 1.15f);
            case "ERROR",
                    "REJECT",
                    "SPIN_ERROR",
                    "SPIN_IN_PROGRESS",
                    "MAX_SPIN_EXCEEDED",
                    "INSUFFICIENT_BALANCE",
                    "TREASURY_LOW",
                    "DAILY_LIMIT_EXCEEDED" ->
                    playUiSound("minecraft:block.note_block.bass", 0.55f, 0.75f);
            default -> {
                if (kind.endsWith("_ERROR") || kind.endsWith("_EXCEEDED") || kind.endsWith("_LOW")) {
                    playUiSound("minecraft:block.note_block.bass", 0.55f, 0.75f);
                }
            }
        }
    }

    private void playClick() {
        playUiSound("minecraft:ui.button.click", 0.55f, 1.15f);
    }

    private void playChipPlace() {
        playUiSound("minecraft:block.note_block.hat", 0.55f, 1.30f);
    }

    private void playSoftPop() {
        playUiSound("minecraft:ui.button.click", 0.45f, 0.85f);
    }

    private void playConfirm() {
        playUiSound("minecraft:entity.experience_orb.pickup", 0.60f, 1.20f);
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

    public static String formatChipLabel(long units) {
        long v = Math.max(0L, units);
        if (v >= 1_000_000L) {
            if (v % 1_000_000L == 0L) {
                return (v / 1_000_000L) + "M";
            }
            return String.format(Locale.ROOT, "%.1fM", v / 1_000_000.0);
        }
        if (v >= 1_000L) {
            if (v % 1_000L == 0L) {
                return (v / 1_000L) + "k";
            }
            return String.format(Locale.ROOT, "%.1fk", v / 1_000.0);
        }
        return Long.toString(v);
    }

    public static int chipColorForAmount(long units) {
        if (units >= 10_000L) {
            return LoungeCardRenderer.CHIP_OBSIDIAN;
        }
        if (units >= 5_000L) {
            return LoungeCardRenderer.CHIP_GOLD;
        }
        if (units >= 1_000L) {
            return LoungeCardRenderer.CHIP_EMERALD;
        }
        if (units >= 500L) {
            return LoungeCardRenderer.CHIP_BLUE;
        }
        return LoungeCardRenderer.CHIP_CRIMSON;
    }

    private static int pocketFillColor(int number, boolean innerBand) {
        if (RouletteSpotCatalog.isGreen(number)) {
            return innerBand ? POCKET_GREEN_INNER : POCKET_GREEN;
        }
        if (RouletteSpotCatalog.isRed(number)) {
            return innerBand ? POCKET_RED_INNER : POCKET_RED;
        }
        return innerBand ? POCKET_BLACK_INNER : POCKET_BLACK;
    }

    private static String colorNameJp(int number) {
        if (RouletteSpotCatalog.isGreen(number)) {
            return "緑";
        }
        return RouletteSpotCatalog.isRed(number) ? "赤" : "黒";
    }

    private static int lerpGoldPulse(int argbA, int argbB, double t) {
        double c = Math.max(0.0, Math.min(1.0, t));
        int a = (int) Math.round(((argbA >>> 24) & 0xFF) * (1.0 - c) + ((argbB >>> 24) & 0xFF) * c);
        int r = (int) Math.round(((argbA >>> 16) & 0xFF) * (1.0 - c) + ((argbB >>> 16) & 0xFF) * c);
        int g = (int) Math.round(((argbA >>> 8) & 0xFF) * (1.0 - c) + ((argbB >>> 8) & 0xFF) * c);
        int b = (int) Math.round((argbA & 0xFF) * (1.0 - c) + (argbB & 0xFF) * c);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}

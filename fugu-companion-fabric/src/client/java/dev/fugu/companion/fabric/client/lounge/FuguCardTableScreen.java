package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LoungeAction;
import dev.fugu.companion.client.lounge.LoungeCardJuiceEngine;
import dev.fugu.companion.client.lounge.LoungeCardJuiceEngine.FlyingCard;
import dev.fugu.companion.client.lounge.LoungeCardJuiceEngine.FlyingChip;
import dev.fugu.companion.client.lounge.LoungeCardJuiceEngine.SparkParticle;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.CardSlot;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.TableLayout;
import dev.fugu.companion.client.lounge.LoungeClientState;
import dev.fugu.companion.client.lounge.LoungeScreenCloseGuard;
import dev.fugu.companion.client.lounge.LoungeSnapshot;
import dev.fugu.companion.client.lounge.LoungeSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeSnapshot.TableView;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import dev.fugu.companion.fabric.client.lounge.LoungeCardRenderer.ParsedCard;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * Dedicated 60fps interactive Table UI for UNO, Daifugo, Old Maid, Sevens, Speed, and
 * Luxury Texas Hold'em Poker ({@code MINECRAFT-UI-DESIGN-SYSTEM.md} v2).
 */
public final class FuguCardTableScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final long ACTION_DEBOUNCE_MS = 180L;
    private static final char[] SUIT_CODES = {'S', 'H', 'D', 'C'};
    private static final String[] SUIT_SYMBOLS = {"♠", "♥", "♦", "♣"};
    private static final String[] RANK_LABELS = {
        "A", "2", "3", "4", "5", "6", "7", "8", "9", "10", "J", "Q", "K"
    };

    private record HitZone(Rect rect, Runnable action, boolean enabled) {}

    private final Screen parent;
    private final List<HitZone> hitZones = new ArrayList<>();
    private final Set<Integer> selectedHandIndices = new HashSet<>();
    private final LoungeCardJuiceEngine juiceEngine = new LoungeCardJuiceEngine();

    private LoungeSnapshot snapshot;
    private TableLayout layout;
    private int hoveredHandIdx = -1;
    private int speedSelectedHandIdx = -1;
    private long pokerRaiseAmount = 20L;
    private long lastFrameNano = 0L;
    private long lastActionSentMs = 0L;
    private boolean lastClickDoubled;
    private final LoungeScreenCloseGuard closeGuard = new LoungeScreenCloseGuard();
    private boolean renderWarned;
    private BackToMenuButtonMath.Rect lastBackToMenuRect = BackToMenuButtonMath.Rect.EMPTY;

    public FuguCardTableScreen(Screen parent) {
        super(Component.literal("カードテーブル"));
        this.parent = parent;
        this.snapshot = LoungeClientState.get().current();
        if (this.snapshot != null) {
            this.closeGuard.setGeneration(this.snapshot.statusBannerSeq());
            this.juiceEngine.primeSeq(this.snapshot.statusBannerSeq());
            syncRaiseDefault(this.snapshot.table());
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

    public static boolean isBackToMenuAllowed(LoungeSnapshot snap) {
        if (snap == null || snap.table() == null) {
            return true;
        }
        TableView tv = snap.table();
        boolean seated = tv.viewerSeatIndex() >= 0 || findViewerSeat(tv) != null;
        if (!seated) {
            return true;
        }
        String phase = tv.phase() == null ? "" : tv.phase().trim().toUpperCase(Locale.ROOT);
        return switch (phase) {
            case "", "LOBBY", "WAITING", "WAIT", "READY", "IDLE", "FINISHED", "HAND_OVER",
                    "RESULT", "COMPLETED", "END", "SETTLEMENT" -> true;
            default -> false;
        };
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return isBackToMenuAllowed(currentSnapshot());
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return fuguCanReturnToMenu() ? "" : "対局進行中はメニューへ戻れません";
    }

    /** Latest rendered back-to-menu rect, exposed for clientBot coordinate checks. */
    public BackToMenuButtonMath.Rect backToMenuRect() {
        return lastBackToMenuRect;
    }

    public void onSnapshotUpdated(LoungeSnapshot updated) {
        if (updated == null) {
            return;
        }
        LoungeSnapshot prev = this.snapshot;
        this.snapshot = updated;
        this.closeGuard.setGeneration(updated.statusBannerSeq());
        TableView tv = updated.table();
        if (tv != null) {
            int handSize = tv.viewerHand().size();
            selectedHandIndices.removeIf(idx -> idx < 0 || idx >= handSize);
            if (speedSelectedHandIdx >= handSize) {
                speedSelectedHandIdx = -1;
            }
            if (tv.canRaise()) {
                long minR = Math.max(1L, tv.minRaiseChips());
                if (pokerRaiseAmount < minR) {
                    pokerRaiseAmount = minR;
                }
            } else {
                syncRaiseDefault(tv);
            }
        } else {
            selectedHandIndices.clear();
            speedSelectedHandIdx = -1;
        }

        boolean triggered = juiceEngine.onSnapshot(prev, updated, FovClientSettings.reduceMotion());
        if (triggered) {
            playEventSound(updated.lastEventKind());
        }
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = LoungeClientState.get().current();
        }
        recomputeLayout();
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
            TableView tv = snapshot.table();
            List<SeatView> opponents = collectOpponents(tv);
            int handCount = tv == null ? 0 : tv.viewerHand().size();
            TableLayout baseLayout =
                    LoungeCardLayoutMath.computeTableLayout(
                            width,
                            height,
                            opponents.size(),
                            handCount,
                            -1,
                            selectedHandIndices);
            hoveredHandIdx =
                    LoungeCardLayoutMath.hitTestHandCardInArea(
                            baseLayout.handCards(), baseLayout.handArea(), mouseX, mouseY);
            layout =
                    hoveredHandIdx >= 0
                            ? LoungeCardLayoutMath.computeTableLayout(
                                    width,
                                    height,
                                    opponents.size(),
                                    handCount,
                                    hoveredHandIdx,
                                    selectedHandIndices)
                            : baseLayout;

            // Tick 60fps juice engine
            long nowNano = System.nanoTime();
            float dt = lastFrameNano == 0L ? 0.016f : (nowNano - lastFrameNano) / 1_000_000_000.0f;
            lastFrameNano = nowNano;
            juiceEngine.setAnchors(
                    layout.centerFelt().centerX(),
                    layout.centerFelt().centerY(),
                    layout.handArea().centerY(),
                    layout.potArea().centerX(),
                    layout.potArea().centerY());
            juiceEngine.tick(dt, FovClientSettings.reduceMotion());

            hitZones.clear();

            Rect panel = layout.panel();
            McGuiChrome.drawTexturedContainerPanel(
                    g, panel.x(), panel.y(), panel.w(), panel.h());

            renderHeader(g, tv, mouseX, mouseY);

            boolean isPoker = isPokerGame(tv);
            Rect tf = layout.tableFrame();
            Rect surfaceRect = tf;
            if (isPoker && !opponents.isEmpty()) {
                int topShift = Math.max(12, Math.min(24, (layout.centerFelt().y() - tf.y()) / 2));
                if (tf.h() - topShift >= 48) {
                    surfaceRect = new Rect(tf.x(), tf.y() + topShift, tf.w(), tf.h() - topShift);
                }
            }
            LoungeCardRenderer.drawTableSurface(
                    g, surfaceRect, snapshot.feltTheme(), isPoker);

            if (tv != null) {
                renderOpponentSeats(g, tv, opponents, mouseX, mouseY);
                renderCenterPlayZone(g, tv, opponents, mouseX, mouseY);
                if (isPoker) {
                    renderPokerShowdownCards(g, tv, opponents);
                }
                renderRecentLog(g, tv);
                renderPlayerHand(g, tv, isPoker);
                renderActionBar(g, tv, mouseX, mouseY);
                renderUnoOverlayModals(g, tv, opponents, mouseX, mouseY);
            }

            renderJuiceOverlay(g, tv);
            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguCardTableScreen render failed", t);
            }
        }
    }

    private void renderHeader(GuiGraphicsExtractor g, TableView tv, int mouseX, int mouseY) {
        Rect h = layout.header();
        McGuiChrome.drawWoodHeaderBar(
                g, h.x(), h.y(), h.w(), h.h(), LoungeCardRenderer.BRASS_TRIM);

        Rect closeR = layout.closeButton();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, closeR, "×", closeR.contains(mouseX, mouseY), true, false, 0xFF7B2626);
        hitZones.add(new HitZone(closeR, this::onClose, true));

        Rect classicR = layout.classicButton();
        boolean canInst = !snapshot.installId().isEmpty();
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
                            if (trySendAction(LoungeAction.openClassic(snapshot.installId()), false)) {
                                playUiSound("minecraft:ui.button.click", 0.55f, 1.0f);
                            }
                        },
                        canInst));

        // B-237 back-to-menu: panel top band, or header left of the classic/close group.
        {
            Rect panel = layout.panel();
            int rightReserved = h.right() - classicR.x() + 4;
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
            lastBackToMenuRect = backRect;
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
            }
        }

        // Leave button carved cleanly on the right of statusStrip
        Rect st = layout.statusStrip();
        int leaveW = 36;
        Rect leaveR = new Rect(st.right() - leaveW - 2, st.y() + 1, leaveW, Math.max(12, st.h() - 2));
        boolean isPoker = isPokerGame(tv);
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                leaveR,
                "退出",
                canInst && leaveR.contains(mouseX, mouseY),
                canInst,
                false,
                0xFF6B2D2D);
        hitZones.add(
                new HitZone(
                        leaveR,
                        () -> {
                            LoungeAction act = isPoker
                                    ? LoungeAction.pokerLeave(snapshot.installId())
                                    : LoungeAction.leaveMatch(snapshot.installId());
                            if (trySendAction(act, false)) {
                                playUiSound("minecraft:ui.button.click", 0.55f, 0.9f);
                            }
                        },
                        canInst));

        int cursor = leaveR.x() - 4;
        if (tv != null && tv.turnSecondsRemaining() > 0) {
            String timer = "残り" + tv.turnSecondsRemaining() + "秒";
            int tw = font.width(timer) + 8;
            Rect tr = new Rect(cursor - tw, st.y() + 2, tw, Math.max(10, st.h() - 4));
            g.fill(tr.x(), tr.y(), tr.right(), tr.bottom(), McUiPalette.COUNTER_BG);
            g.outline(tr.x(), tr.y(), tr.w(), tr.h(), LoungeCardRenderer.BRASS_TRIM);
            int tCol = tv.turnSecondsRemaining() <= 5 ? McUiPalette.DARK_RED : McUiPalette.DARK_GOLD;
            g.centeredText(font, timer, tr.x() + tr.w() / 2, tr.y() + 2, tCol);
            cursor = tr.x() - 4;
        }

        // Non-Poker viewer turn badge in statusStrip (kept out of handArea so cards never overlap)
        if (tv != null && !isPoker) {
            SeatView viewerSeat = findViewerSeat(tv);
            if (viewerSeat != null) {
                boolean myTurn = viewerSeat.seatIndex() == tv.turnSeatIndex();
                StringBuilder turnBadge = new StringBuilder(myTurn ? "▶ あなたの番" : "あなた");
                if (!viewerSeat.rankBadgeJp().isBlank()) {
                    turnBadge.append(" [").append(viewerSeat.rankBadgeJp()).append("]");
                }
                String turnStr = turnBadge.toString();
                int vw = font.width(turnStr) + 8;
                if (myTurn && cursor - vw <= st.x() + 50) {
                    turnStr = "あなたの番";
                    vw = font.width(turnStr) + 8;
                }
                if (cursor - vw > st.x() + 45) {
                    Rect vr = new Rect(cursor - vw, st.y() + 2, vw, Math.max(10, st.h() - 4));
                    g.fill(vr.x(), vr.y(), vr.right(), vr.bottom(), McUiPalette.COUNTER_BG);
                    g.outline(
                            vr.x(),
                            vr.y(),
                            vr.w(),
                            vr.h(),
                            myTurn ? LoungeCardRenderer.CARD_GLOW_GOLD : LoungeCardRenderer.BRASS_DARK);
                    g.centeredText(
                            font,
                            turnStr,
                            vr.x() + vr.w() / 2,
                            vr.y() + 2,
                            myTurn ? McUiPalette.DARK_GOLD : LoungeCardRenderer.IVORY_MUTED);
                    cursor = vr.x() - 4;
                }
            }
        }

        // Game status badges (Revolution / Shibari / UNO +N / Poker Phase)
        if (tv != null) {
            String badge = buildHeaderBadge(tv);
            if (!badge.isEmpty()) {
                int bw = font.width(badge) + 8;
                if (cursor - bw > st.x() + 55) {
                    Rect br = new Rect(cursor - bw, st.y() + 2, bw, Math.max(10, st.h() - 4));
                    g.fill(br.x(), br.y(), br.right(), br.bottom(), 0xFF6B2222);
                    g.outline(br.x(), br.y(), br.w(), br.h(), LoungeCardRenderer.CARD_GLOW_GOLD);
                    g.centeredText(font, badge, br.x() + br.w() / 2, br.y() + 2, LoungeCardRenderer.IVORY_TEXT);
                    cursor = br.x() - 4;
                }
            }
        }

        String gameTitle = tv == null
                ? LoungeCardRenderer.furnitureTitleJp(snapshot.furnitureType())
                : LoungeCardRenderer.gameLabelJp(tv.gameType());
        if (tv != null && tv.roundNumber() > 0) {
            String dir = "UNO".equalsIgnoreCase(tv.gameType()) ? (tv.direction() < 0 ? " ↺" : " ↻") : "";
            gameTitle = gameTitle + " R" + tv.roundNumber() + dir;
        }
        int tx = st.x() + 8;
        int maxTitleW = Math.max(24, cursor - tx);
        g.text(
                font,
                LoungeCardRenderer.trim(font, gameTitle, maxTitleW),
                tx,
                st.y() + Math.max(2, (st.h() - 8) / 2),
                LoungeCardRenderer.IVORY_TEXT,
                true);
    }

    private void renderOpponentSeats(
            GuiGraphicsExtractor g, TableView tv, List<SeatView> opponents, int mouseX, int mouseY) {
        List<Rect> seatRects = layout.opponentSeats();
        boolean isUno = "UNO".equalsIgnoreCase(tv.gameType());
        boolean isPoker = isPokerGame(tv);
        boolean isOldMaid = "OLD_MAID".equalsIgnoreCase(tv.gameType());
        int count = Math.min(opponents.size(), seatRects.size());

        for (int i = 0; i < count; i++) {
            SeatView seat = opponents.get(i);
            Rect sr = seatRects.get(i);
            boolean isTurn = seat.seatIndex() == tv.turnSeatIndex();
            boolean isDealer = isPoker && seat.seatIndex() == tv.dealerSeatIndex();

            int bg = seat.folded() || seat.disconnected()
                    ? 0xBB1C1815
                    : (isTurn ? 0xEE4B2D19 : 0xDD2A1A10);
            int border = isTurn
                    ? LoungeCardRenderer.CARD_GLOW_GOLD
                    : (seat.saidUno() ? LoungeCardRenderer.UNO_RED : LoungeCardRenderer.BRASS_DARK);
            g.fill(sr.x(), sr.y(), sr.right(), sr.bottom(), bg);
            g.outline(sr.x(), sr.y(), sr.w(), sr.h(), border);
            if (isTurn) {
                g.outline(sr.x() + 1, sr.y() + 1, sr.w() - 2, sr.h() - 2, LoungeCardRenderer.CARD_GLOW_GOLD);
            }

            // Name line
            String prefix = seat.bot() ? "[AI]" : "";
            String nameLine = prefix + seat.name();
            int nameCol = seat.folded() || seat.disconnected()
                    ? McUiPalette.DARK_TEXT_MUTED
                    : (isTurn ? McUiPalette.DARK_GOLD : LoungeCardRenderer.IVORY_TEXT);
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, nameLine, sr.w() - (isDealer ? 18 : 6)),
                    sr.x() + 3,
                    sr.y() + 4,
                    nameCol,
                    true);

            if (isDealer) {
                int dx = sr.right() - 13;
                int dy = sr.y() + 4;
                g.fill(dx, dy, dx + 11, dy + 9, LoungeCardRenderer.CARD_IVORY);
                g.outline(dx, dy, 11, 9, LoungeCardRenderer.BRASS_TRIM);
                LoungeCardRenderer.centeredTextNoShadow(g, font, "D", dx + 6, dy + 1, LoungeCardRenderer.CARD_INK);
            }

            boolean hasRevealed = isPoker && !seat.revealedCards().isEmpty();
            boolean showPokerMiniBacks =
                    isPoker && !hasRevealed && !seat.folded() && !seat.disconnected() && sr.w() >= 48;
            int rowTextLimit = hasRevealed
                    ? Math.max(18, sr.w() - 36)
                    : (showPokerMiniBacks ? Math.max(18, sr.w() - 21) : Math.max(18, sr.w() - 6));

            // Second line: Poker chips/bet OR Card-back fan + count / finish rank
            int row2Y = sr.y() + 14;
            if (isPoker) {
                String chipStr = LoungeCardRenderer.formatChipsCompact(seat.chips());
                if (seat.currentBet() > 0) {
                    chipStr += " (" + LoungeCardRenderer.formatChipsCompact(seat.currentBet()) + ")";
                }
                g.text(
                        font,
                        LoungeCardRenderer.trim(font, chipStr, rowTextLimit),
                        sr.x() + 3,
                        row2Y,
                        McUiPalette.DARK_GOLD,
                        true);
                if (showPokerMiniBacks) {
                    int bx = sr.right() - 15;
                    for (int c = 0; c < 2; c++) {
                        int cx = bx + c * 5;
                        g.fill(cx, row2Y, cx + 6, row2Y + 8, LoungeCardRenderer.TRUMP_BACK_NAVY);
                        g.outline(cx, row2Y, 6, 8, LoungeCardRenderer.BRASS_TRIM);
                        g.fill(cx + 2, row2Y + 3, cx + 4, row2Y + 5, LoungeCardRenderer.CARD_GLOW_GOLD);
                    }
                }
            } else {
                // Mini card-back fan icon
                int fanCount = Math.min(3, Math.max(0, seat.cardCount()));
                for (int c = 0; c < fanCount; c++) {
                    int cx = sr.x() + 4 + c * 4;
                    if (isUno) {
                        g.fill(cx, row2Y, cx + 6, row2Y + 8, 0xFF9E1F1F);
                        g.outline(cx, row2Y, 6, 8, LoungeCardRenderer.UNO_WHITE_BORDER);
                        g.fill(cx + 2, row2Y + 4, cx + 3, row2Y + 5, LoungeCardRenderer.CARD_GLOW_GOLD);
                        g.fill(cx + 3, row2Y + 3, cx + 4, row2Y + 4, LoungeCardRenderer.IVORY_TEXT);
                    } else {
                        g.fill(cx, row2Y, cx + 6, row2Y + 8, LoungeCardRenderer.TRUMP_BACK_NAVY);
                        g.outline(cx, row2Y, 6, 8, LoungeCardRenderer.CARD_IVORY_INNER);
                        g.fill(cx + 2, row2Y + 3, cx + 4, row2Y + 5, LoungeCardRenderer.BRASS_TRIM);
                    }
                }
                String info = seat.finished()
                        ? (seat.finishRank() > 0 ? seat.finishRank() + "位" : "上がり")
                        : (seat.cardCount() + "枚");
                if (!seat.rankBadgeJp().isBlank()) {
                    info = seat.rankBadgeJp() + " " + info;
                }
                int tx = sr.x() + 4 + Math.max(1, fanCount) * 4 + 5;
                g.text(
                        font,
                        LoungeCardRenderer.trim(font, info, Math.max(14, sr.right() - tx - 2)),
                        tx,
                        row2Y,
                        seat.finished() ? LoungeCardRenderer.SAGE_EMERALD : LoungeCardRenderer.IVORY_MUTED,
                        true);
            }

            // Third line: UNO / FOLD / ALL-IN / lastActionText
            int row3Y = sr.y() + 23;
            if (row3Y + 9 <= sr.bottom()) {
                String badgeTxt = seat.lastActionText();
                int badgeCol = LoungeCardRenderer.IVORY_MUTED;
                if (seat.saidUno()) {
                    badgeTxt = "UNO!";
                    badgeCol = McUiPalette.DARK_GOLD;
                } else if (seat.folded()) {
                    badgeTxt = "FOLD";
                    badgeCol = McUiPalette.DARK_RED;
                } else if (seat.allIn()) {
                    badgeTxt = "ALL-IN";
                    badgeCol = McUiPalette.DARK_GOLD;
                }
                if (!badgeTxt.isBlank()) {
                    g.text(
                            font,
                            LoungeCardRenderer.trim(font, badgeTxt, rowTextLimit),
                            sr.x() + 3,
                            row3Y,
                            badgeCol,
                            true);
                }
            }

            // Old Maid interactive fanned cards below target opponent seat
            if (isOldMaid
                    && tv.oldMaidPickTargetSeat() == seat.seatIndex()
                    && tv.oldMaidPickCardCount() > 0) {
                Rect feltArea = layout.feltArea();
                int pickCount = Math.min(16, tv.oldMaidPickCardCount());
                int cw = 14;
                int ch = 20;
                int maxFanW = Math.max(cw, feltArea.w() - 4);
                int step = pickCount <= 1
                        ? 0
                        : Math.min(12, Math.max(4, (maxFanW - cw) / (pickCount - 1)));
                int totalW = cw + step * Math.max(0, pickCount - 1);
                int minStartX = feltArea.x() + 2;
                int maxStartX = Math.max(minStartX, feltArea.right() - totalW - 2);
                int startX = Math.max(minStartX, Math.min(maxStartX, sr.x() + (sr.w() - totalW) / 2));
                int baseY = sr.bottom() + 3;
                int hoveredPickIdx = -1;
                for (int c = pickCount - 1; c >= 0; c--) {
                    int cx = startX + c * step;
                    if (new Rect(cx, baseY, cw, ch).contains(mouseX, mouseY)) {
                        hoveredPickIdx = c;
                        break;
                    }
                }
                for (int c = 0; c < pickCount; c++) {
                    int cx = startX + c * step;
                    boolean hov = (c == hoveredPickIdx);
                    int cy = hov ? baseY - 4 : baseY;
                    LoungeCardRenderer.drawCard(
                            g, font, cx, cy, cw, ch, "BACK", hov, false, false, false);
                    final int pickIdx = c;
                    int hitH = (baseY + ch) - cy;
                    hitZones.add(
                            new HitZone(
                                    new Rect(cx, cy, cw, hitH),
                                    () -> {
                                        if (trySendAction(
                                                LoungeAction.pickOldMaidCard(snapshot.installId(), pickIdx),
                                                false)) {
                                            playUiSound("minecraft:item.book.page_turn", 0.6f, 1.2f);
                                        }
                                    },
                                    !snapshot.installId().isEmpty()));
                }
            }
        }
    }

    private void renderPokerShowdownCards(
            GuiGraphicsExtractor g, TableView tv, List<SeatView> opponents) {
        List<Rect> seatRects = layout.opponentSeats();
        int potTop = layout.potArea().y();
        int count = Math.min(opponents.size(), seatRects.size());
        for (int i = 0; i < count; i++) {
            SeatView seat = opponents.get(i);
            if (seat.revealedCards().isEmpty()) {
                continue;
            }
            Rect sr = seatRects.get(i);
            int rCards = Math.min(2, seat.revealedCards().size());
            int cw = sr.h() >= 30 ? 15 : 13;
            int ch = sr.h() >= 30 ? 18 : 16;
            int gap = 1;
            int totalW = rCards * cw + (rCards - 1) * gap;
            int rx = Math.max(sr.x() + 2, sr.right() - totalW - 2);
            int ry = Math.min(sr.bottom() - ch + 2, potTop - ch - 1);
            for (int c = 0; c < rCards; c++) {
                LoungeCardRenderer.drawCard(
                        g, font, rx + c * (cw + gap), ry, cw, ch, seat.revealedCards().get(c),
                        seat.finished(), false, false, false);
            }
        }
    }

    private void renderCenterPlayZone(
            GuiGraphicsExtractor g, TableView tv, List<SeatView> opponents, int mouseX, int mouseY) {
        String game = tv.gameType().trim().toUpperCase(Locale.ROOT);
        switch (game) {
            case "POKER", "TEXAS_HOLDEM" -> renderCenterPoker(g, tv);
            case "SEVENS" -> renderCenterSevens(g, tv, mouseX, mouseY);
            case "SPEED" -> renderCenterSpeed(g, tv, mouseX, mouseY);
            case "DAIFUGO" -> renderCenterDaifugo(g, tv);
            case "OLD_MAID" -> renderCenterOldMaid(g, tv);
            default -> renderCenterUno(g, tv, mouseX, mouseY);
        }
    }

    private void renderCenterUno(
            GuiGraphicsExtractor g, TableView tv, int mouseX, int mouseY) {
        Rect drawR = layout.drawPileRect();
        boolean canDraw = tv.canDraw() && !snapshot.installId().isEmpty();
        boolean drawHov = canDraw && drawR.contains(mouseX, mouseY);
        LoungeCardRenderer.drawCard(
                g, font, drawR.x(), drawR.y(), drawR.w(), drawR.h(), "BACK", drawHov || canDraw, false, false, true);
        String deckLbl = "山札 " + tv.drawPileCount();
        g.centeredText(font, deckLbl, drawR.x() + drawR.w() / 2, drawR.bottom() + 2, LoungeCardRenderer.IVORY_TEXT);
        if (canDraw) {
            hitZones.add(
                    new HitZone(
                            drawR,
                            () -> {
                                if (trySendAction(LoungeAction.drawCard(snapshot.installId()), false)) {
                                    playUiSound("minecraft:item.book.page_turn", 0.6f, 1.15f);
                                }
                            },
                            true));
        }

        Rect discR = layout.discardPileRect();
        String topCard = tv.centerCards().isEmpty()
                ? "BACK"
                : tv.centerCards().get(tv.centerCards().size() - 1);
        LoungeCardRenderer.drawCard(
                g, font, discR.x(), discR.y(), discR.w(), discR.h(), topCard, false, false, false, true);

        // Active UNO color swatch + pending draw badge
        if (!tv.activeUnoColor().isBlank()) {
            int col = LoungeCardRenderer.unoColorArgb(tv.activeUnoColor());
            String colName = "場色: " + LoungeCardRenderer.unoColorNameJp(tv.activeUnoColor());
            int bw = font.width(colName) + 16;
            int bx = discR.right() + 8;
            int by = discR.y() + 4;
            if (bx + bw <= layout.centerFelt().right()) {
                g.fill(bx, by, bx + bw, by + 14, McUiPalette.COUNTER_BG);
                g.outline(bx, by, bw, 14, LoungeCardRenderer.BRASS_TRIM);
                g.fill(bx + 3, by + 3, bx + 11, by + 11, col);
                g.text(font, colName, bx + 13, by + 3, LoungeCardRenderer.IVORY_TEXT, true);
            }
        }
        if (tv.pendingDrawCount() > 0) {
            String pen = "+" + tv.pendingDrawCount() + " 重ね中!";
            int pw = font.width(pen) + 8;
            int px = discR.x() + (discR.w() - pw) / 2;
            int py = discR.bottom() + 2;
            g.fill(px, py, px + pw, py + 12, 0xFF7B1B1B);
            g.outline(px, py, pw, 12, LoungeCardRenderer.CARD_GLOW_GOLD);
            g.centeredText(font, pen, px + pw / 2, py + 2, McUiPalette.DARK_GOLD);
        }
    }

    private void renderCenterDaifugo(GuiGraphicsExtractor g, TableView tv) {
        Rect cf = layout.centerFelt();
        List<String> center = tv.centerCards();
        if (center.isEmpty()) {
            String lbl = "場: 流し（自由に出せます）";
            int bw = font.width(lbl) + 14;
            int bx = cf.x() + (cf.w() - bw) / 2;
            int by = cf.y() + Math.max(4, (cf.h() - 16) / 2);
            g.fill(bx, by, bx + bw, by + 16, 0xAA161412);
            g.outline(bx, by, bw, 16, LoungeCardRenderer.BRASS_DARK);
            g.centeredText(font, lbl, bx + bw / 2, by + 4, LoungeCardRenderer.IVORY_MUTED);
            return;
        }
        int shown = Math.min(6, center.size());
        int cw = Math.min(34, layout.discardPileRect().w());
        int ch = Math.min(46, layout.discardPileRect().h());
        int step = shown <= 1 ? 0 : Math.min(20, (cf.w() - 40 - cw) / (shown - 1));
        int totalW = cw + step * (shown - 1);
        int startX = cf.x() + (cf.w() - totalW) / 2;
        int cy = cf.y() + Math.max(2, (cf.h() - ch) / 2);
        for (int i = 0; i < shown; i++) {
            LoungeCardRenderer.drawCard(
                    g, font, startX + i * step, cy, cw, ch, center.get(i), false, false, false, false);
        }
    }

    private void renderCenterOldMaid(GuiGraphicsExtractor g, TableView tv) {
        Rect cf = layout.centerFelt();
        String msg = tv.oldMaidPickTargetSeat() >= 0
                ? "▲ 光っている相手のカードをクリックして1枚引こう！"
                : "ペア自動捨て中 — 相手のターンをお待ちください";
        int bw = Math.min(cf.w() - 12, font.width(msg) + 14);
        int bx = cf.x() + (cf.w() - bw) / 2;
        int by = cf.bottom() - 20;
        g.fill(bx, by, bx + bw, by + 14, 0xCC161412);
        g.outline(bx, by, bw, 14, LoungeCardRenderer.BRASS_TRIM);
        g.centeredText(
                font,
                LoungeCardRenderer.trim(font, msg, bw - 8),
                bx + bw / 2,
                by + 3,
                tv.oldMaidPickTargetSeat() >= 0 ? McUiPalette.DARK_GOLD : LoungeCardRenderer.IVORY_TEXT);
    }

    private void renderCenterSevens(GuiGraphicsExtractor g, TableView tv, int mouseX, int mouseY) {
        Rect area = layout.sevensBoardArea();
        boolean[][] placed = new boolean[4][13];
        for (String code : tv.sevensBoard()) {
            if (code == null || code.length() < 2) {
                continue;
            }
            int sIdx = suitIndex(code.charAt(0));
            int rIdx = sevensRankIndex(code.substring(1));
            if (sIdx >= 0 && rIdx >= 0) {
                placed[sIdx][rIdx] = true;
            }
        }

        int gapX = 2;
        int gapY = 2;
        int labelW = 14;
        int cellW = Math.max(10, (area.w() - labelW - gapX * 12) / 13);
        int cellH = Math.max(10, (area.h() - gapY * 3) / 4);
        int boardW = labelW + cellW * 13 + gapX * 12;
        int startX = area.x() + Math.max(0, (area.w() - boardW) / 2);
        int startY = area.y() + Math.max(0, (area.h() - (cellH * 4 + gapY * 3)) / 2);

        for (int s = 0; s < 4; s++) {
            int ry = startY + s * (cellH + gapY);
            int badgeSize = 12;
            int sbx = startX;
            int sby = ry + Math.max(0, (cellH - badgeSize) / 2);
            g.fill(sbx, sby, sbx + badgeSize, sby + badgeSize, LoungeCardRenderer.CARD_IVORY);
            g.outline(sbx, sby, badgeSize, badgeSize, LoungeCardRenderer.CARD_BORDER);
            int suitCol = (s == 1 || s == 2) ? LoungeCardRenderer.CARD_RED : LoungeCardRenderer.CARD_INK;
            LoungeCardRenderer.centeredTextNoShadow(
                    g, font, SUIT_SYMBOLS[s], sbx + badgeSize / 2, sby + 2, suitCol);

            // Find boundary playable columns for this suit
            int lowNext = -1;
            int highNext = -1;
            if (!placed[s][6]) {
                lowNext = 6;
            } else {
                for (int c = 5; c >= 0; c--) {
                    if (!placed[s][c]) {
                        lowNext = c;
                        break;
                    }
                }
                for (int c = 7; c < 13; c++) {
                    if (!placed[s][c]) {
                        highNext = c;
                        break;
                    }
                }
            }

            for (int r = 0; r < 13; r++) {
                int cx = startX + labelW + r * (cellW + gapX);
                Rect cell = new Rect(cx, ry, cellW, cellH);
                boolean isPlaced = placed[s][r];
                boolean isBoundary = (r == lowNext || r == highNext);
                if (isPlaced) {
                    g.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), LoungeCardRenderer.CARD_IVORY);
                    g.outline(cell.x(), cell.y(), cell.w(), cell.h(), LoungeCardRenderer.CARD_BORDER);
                    int ink = (s == 1 || s == 2) ? LoungeCardRenderer.CARD_RED : LoungeCardRenderer.CARD_INK;
                    LoungeCardRenderer.centeredTextNoShadow(
                            g,
                            font,
                            RANK_LABELS[r],
                            cell.x() + cell.w() / 2,
                            cell.y() + Math.max(1, (cell.h() - 8) / 2),
                            ink);
                } else if (isBoundary) {
                    g.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), 0x664A3B12);
                    g.outline(cell.x(), cell.y(), cell.w(), cell.h(), LoungeCardRenderer.CARD_GLOW_GOLD);
                    g.centeredText(
                            font,
                            RANK_LABELS[r],
                            cell.x() + cell.w() / 2,
                            cell.y() + Math.max(1, (cell.h() - 8) / 2),
                            McUiPalette.DARK_GOLD);
                    int matchingHandIdx = findPlayableCardIndex(tv, SUIT_CODES[s], r);
                    if (matchingHandIdx >= 0 && !snapshot.installId().isEmpty()) {
                        hitZones.add(
                                new HitZone(
                                        cell,
                                        () -> {
                                            if (trySendAction(
                                                    LoungeAction.playCards(
                                                            snapshot.installId(), List.of(matchingHandIdx)),
                                                    false)) {
                                                playUiSound("minecraft:item.book.page_turn", 0.6f, 1.25f);
                                            }
                                        },
                                        true));
                    }
                } else {
                    g.fill(cell.x(), cell.y(), cell.right(), cell.bottom(), 0x33101010);
                    g.outline(cell.x(), cell.y(), cell.w(), cell.h(), 0x44303030);
                }
            }
        }
    }

    private void renderCenterSpeed(GuiGraphicsExtractor g, TableView tv, int mouseX, int mouseY) {
        Rect leftR = layout.speedPileLeft();
        Rect rightR = layout.speedPileRight();
        String leftCard = tv.centerCards().size() >= 1 ? tv.centerCards().get(0) : "BACK";
        String rightCard = tv.centerCards().size() >= 2 ? tv.centerCards().get(1) : "BACK";

        boolean canPlayLeft = speedSelectedHandIdx >= 0
                && speedSelectedHandIdx < tv.viewerHand().size()
                && isSpeedAdjacent(tv.viewerHand().get(speedSelectedHandIdx), leftCard);
        boolean canPlayRight = speedSelectedHandIdx >= 0
                && speedSelectedHandIdx < tv.viewerHand().size()
                && isSpeedAdjacent(tv.viewerHand().get(speedSelectedHandIdx), rightCard);

        LoungeCardRenderer.drawCard(
                g, font, leftR.x(), leftR.y(), leftR.w(), leftR.h(), leftCard,
                canPlayLeft, canPlayLeft && leftR.contains(mouseX, mouseY), false, false);
        LoungeCardRenderer.drawCard(
                g, font, rightR.x(), rightR.y(), rightR.w(), rightR.h(), rightCard,
                canPlayRight, canPlayRight && rightR.contains(mouseX, mouseY), false, false);

        g.centeredText(font, "左山", leftR.x() + leftR.w() / 2, leftR.bottom() + 2, LoungeCardRenderer.IVORY_MUTED);
        g.centeredText(font, "右山", rightR.x() + rightR.w() / 2, rightR.bottom() + 2, LoungeCardRenderer.IVORY_MUTED);
        g.centeredText(
                font,
                "残山: " + tv.drawPileCount(),
                layout.centerFelt().x() + layout.centerFelt().w() / 2,
                layout.centerFelt().y() + 2,
                LoungeCardRenderer.IVORY_TEXT);

        if (canPlayLeft) {
            final int idx = speedSelectedHandIdx;
            hitZones.add(
                    new HitZone(
                            leftR,
                            () -> {
                                speedSelectedHandIdx = -1;
                                playUiSound("minecraft:item.book.page_turn", 0.6f, 1.3f);
                                trySendAction(LoungeAction.speedPlay(snapshot.installId(), idx, 0), true);
                            },
                            true));
        }
        if (canPlayRight) {
            final int idx = speedSelectedHandIdx;
            hitZones.add(
                    new HitZone(
                            rightR,
                            () -> {
                                speedSelectedHandIdx = -1;
                                playUiSound("minecraft:item.book.page_turn", 0.6f, 1.3f);
                                trySendAction(LoungeAction.speedPlay(snapshot.installId(), idx, 1), true);
                            },
                            true));
        }
    }

    private void renderCenterPoker(GuiGraphicsExtractor g, TableView tv) {
        Rect potR = layout.potArea();
        g.fill(potR.x(), potR.y(), potR.right(), potR.bottom(), 0xCC181410);
        g.outline(potR.x(), potR.y(), potR.w(), potR.h(), LoungeCardRenderer.BRASS_TRIM);
        LoungeCardRenderer.drawChipStackCapped(
                g, null, potR.x() + 5, potR.bottom() - 4, Math.max(1L, tv.potChips()), potR.y() + 2, potR.right() - 4);
        String potTxt = "POT: " + LoungeCardRenderer.formatChips(tv.potChips());
        g.text(font, potTxt, potR.x() + 22, potR.y() + Math.max(2, (potR.h() - 8) / 2), McUiPalette.DARK_GOLD, true);

        // 5 framed Community Card slots (Flop 3 -> Turn 4 -> River 5)
        Rect commR = layout.communityCardsArea();
        int gap = 4;
        int cw = Math.min(34, (commR.w() - gap * 4) / 5);
        int ch = Math.min(46, commR.h());
        int totalW = cw * 5 + gap * 4;
        int startX = commR.x() + (commR.w() - totalW) / 2;
        int cy = commR.y() + Math.max(0, (commR.h() - ch) / 2);
        List<String> board = tv.centerCards();
        for (int i = 0; i < 5; i++) {
            int cx = startX + i * (cw + gap);
            if (i < board.size()) {
                LoungeCardRenderer.drawCard(
                        g, font, cx, cy, cw, ch, board.get(i), false, false, false, false);
            } else {
                g.fill(cx, cy, cx + cw, cy + ch, 0x33101812);
                g.outline(cx, cy, cw, ch, LoungeCardRenderer.withAlpha(LoungeCardRenderer.BRASS_TRIM, 120));
            }
        }
    }

    private static final Pattern RAW_UNO_CODE_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9])U:[RBGWY](?:SK|RV|D2|WD|W4|[0-9])(?![A-Za-z0-9])", Pattern.CASE_INSENSITIVE);

    static String sanitizeRecentLogText(String line) {
        if (line == null || line.isEmpty()) {
            return "";
        }
        Matcher m = RAW_UNO_CODE_PATTERN.matcher(line);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(LoungeCardRenderer.formatCardLabelJp(m.group())));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private void renderRecentLog(GuiGraphicsExtractor g, TableView tv) {
        if (tv.recentLog().isEmpty()) {
            return;
        }
        String game = tv.gameType().trim().toUpperCase(Locale.ROOT);
        if ("SEVENS".equals(game)) {
            return;
        }
        if ("OLD_MAID".equals(game) && tv.oldMaidPickTargetSeat() >= 0) {
            return;
        }
        Rect cf = layout.centerFelt();
        List<String> logs = tv.recentLog();
        int start = Math.max(0, logs.size() - 3);
        int lines = logs.size() - start;
        int boxH = lines * 10 + 4;
        int bx = cf.x() + 2;
        int by = cf.bottom() - boxH - 2;
        if (by < cf.y()) {
            return;
        }
        int centerBottomY = computeCenterBottomY(tv, game, cf);
        int maxClearWidth = (by >= centerBottomY + 2)
                ? (cf.w() - 4)
                : (computeLeftmostCenterX(tv, game, cf) - cf.x() - 6);
        int capW = Math.min((int) (cf.w() * 0.62), maxClearWidth);
        if (capW < 58) {
            return;
        }
        List<String> sanitized = new ArrayList<>(lines);
        int desiredW = 0;
        for (int i = start; i < logs.size(); i++) {
            String clean = sanitizeRecentLogText(logs.get(i));
            sanitized.add(clean);
            desiredW = Math.max(desiredW, font.width(clean) + 8);
        }
        int boxW = Math.min(capW, Math.max(84, desiredW));
        g.fill(bx, by, bx + boxW, by + boxH, 0x88141210);
        g.outline(bx, by, boxW, boxH, 0x66C9A44C);
        int ly = by + 3;
        for (String line : sanitized) {
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, line, boxW - 6),
                    bx + 3,
                    ly,
                    LoungeCardRenderer.IVORY_MUTED,
                    true);
            ly += 10;
        }
    }

    private int computeCenterBottomY(TableView tv, String game, Rect cf) {
        return switch (game) {
            case "POKER", "TEXAS_HOLDEM" -> {
                Rect commR = layout.communityCardsArea();
                int ch = Math.min(46, commR.h());
                int cy = commR.y() + Math.max(0, (commR.h() - ch) / 2);
                yield Math.max(layout.potArea().bottom(), cy + ch);
            }
            case "SPEED" -> Math.max(layout.speedPileLeft().bottom(), layout.speedPileRight().bottom()) + 12;
            case "DAIFUGO" -> {
                List<String> center = tv.centerCards();
                if (center.isEmpty()) {
                    yield cf.y() + Math.max(4, (cf.h() - 16) / 2) + 16;
                }
                int ch = Math.min(46, layout.discardPileRect().h());
                int cy = cf.y() + Math.max(2, (cf.h() - ch) / 2);
                yield cy + ch;
            }
            case "OLD_MAID" -> cf.bottom() - 6;
            default -> Math.max(
                    layout.drawPileRect().bottom() + 12,
                    layout.discardPileRect().bottom() + (tv.pendingDrawCount() > 0 ? 14 : 0));
        };
    }

    private int computeLeftmostCenterX(TableView tv, String game, Rect cf) {
        return switch (game) {
            case "POKER", "TEXAS_HOLDEM" -> {
                Rect commR = layout.communityCardsArea();
                int gap = 4;
                int cw = Math.min(34, (commR.w() - gap * 4) / 5);
                int totalW = cw * 5 + gap * 4;
                yield commR.x() + (commR.w() - totalW) / 2;
            }
            case "SPEED" -> layout.speedPileLeft().x();
            case "DAIFUGO" -> {
                List<String> center = tv.centerCards();
                if (center.isEmpty()) {
                    int bw = font.width("場: 流し（自由に出せます）") + 14;
                    yield cf.x() + (cf.w() - bw) / 2;
                }
                int shown = Math.min(6, center.size());
                int cw = Math.min(34, layout.discardPileRect().w());
                int step = shown <= 1 ? 0 : Math.min(20, (cf.w() - 40 - cw) / (shown - 1));
                int totalW = cw + step * (shown - 1);
                yield cf.x() + (cf.w() - totalW) / 2;
            }
            case "OLD_MAID" -> {
                int bw = Math.min(cf.w() - 12, font.width("ペア自動捨て中 — 相手のターンをお待ちください") + 14);
                yield cf.x() + (cf.w() - bw) / 2;
            }
            default -> layout.drawPileRect().x();
        };
    }

    private void renderPlayerHand(GuiGraphicsExtractor g, TableView tv, boolean isPoker) {
        Rect handArea = layout.handArea();
        g.fill(handArea.x(), handArea.y(), handArea.right(), handArea.bottom(), 0x5518120C);
        g.outline(handArea.x(), handArea.y(), handArea.w(), handArea.h(), LoungeCardRenderer.MAHOGANY_DARK);

        List<String> hand = tv.viewerHand();
        List<CardSlot> slots = layout.handCards();
        Set<Integer> playable = new HashSet<>(tv.playableCardIndices());
        boolean isUno = "UNO".equalsIgnoreCase(tv.gameType());
        String game = tv.gameType().trim().toUpperCase(Locale.ROOT);

        int handCount = Math.min(hand.size(), slots.size());
        for (int i = 0; i < handCount; i++) {
            CardSlot slot = slots.get(i);
            String code = hand.get(i);
            boolean isPlayable = playable.contains(slot.index());
            boolean isSelected = slot.selected() || slot.index() == speedSelectedHandIdx;
            boolean dimmed = !isPoker && !"OLD_MAID".equals(game) && !isPlayable;
            boolean drawBottomRight = (i == handCount - 1) || (slots.get(i + 1).x() >= slot.x() + slot.w());
            LoungeCardRenderer.drawCard(
                    g,
                    font,
                    slot.x(),
                    slot.y(),
                    slot.w(),
                    slot.h(),
                    code,
                    isPlayable,
                    isSelected,
                    dimmed,
                    isUno,
                    drawBottomRight);

            final int cardIdx = slot.index();
            boolean clickable = !snapshot.installId().isEmpty() && (isPlayable || "DAIFUGO".equals(game));
            if (clickable) {
                int hitH = Math.max(slot.h(), handArea.bottom() - slot.y());
                hitZones.add(
                        new HitZone(
                                new Rect(slot.x(), slot.y(), slot.w(), hitH),
                                () -> onHandCardClicked(tv, game, cardIdx, isPlayable),
                                true));
            }
        }

        // Poker viewer info: rank box strictly left of hole cards; chips/bet cleanly on right
        SeatView viewerSeat = findViewerSeat(tv);
        if (isPoker) {
            int firstHoleCardX = slots.isEmpty() ? handArea.x() + handArea.w() / 2 : slots.get(0).x();
            int lastHoleCardRight = slots.isEmpty()
                    ? handArea.x() + handArea.w() / 2
                    : (slots.get(slots.size() - 1).x() + slots.get(slots.size() - 1).w());
            int ix = handArea.x() + 5;
            int iy = handArea.y() + 5;
            int maxRankW = firstHoleCardX - ix - 6;
            if (!tv.viewerHandRankJp().isBlank() && maxRankW >= 24) {
                String fullRank = "現在の役: " + tv.viewerHandRankJp();
                String rankTxt = font.width(fullRank) + 8 <= maxRankW ? fullRank : tv.viewerHandRankJp();
                int rw = Math.min(maxRankW, font.width(rankTxt) + 8);
                g.fill(ix, iy, ix + rw, iy + 12, McUiPalette.COUNTER_BG);
                g.outline(ix, iy, rw, 12, LoungeCardRenderer.CARD_GLOW_GOLD);
                g.text(
                        font,
                        LoungeCardRenderer.trim(font, rankTxt, rw - 6),
                        ix + 4,
                        iy + 2,
                        McUiPalette.DARK_GOLD,
                        true);
            }
            if (viewerSeat != null) {
                int rightX = lastHoleCardRight + 8;
                int maxRight = handArea.right() - 4;
                int chipY = Math.max(handArea.y() + 16, handArea.bottom() - 20);
                LoungeCardRenderer.drawChipStackCapped(
                        g,
                        font,
                        rightX,
                        chipY,
                        Math.max(1L, viewerSeat.chips()),
                        handArea.y() + 14,
                        maxRight);
                if (viewerSeat.currentBet() > 0 && maxRight - rightX >= 20) {
                    String betStr = "BET: " + LoungeCardRenderer.formatChips(viewerSeat.currentBet());
                    g.text(
                            font,
                            LoungeCardRenderer.trim(font, betStr, maxRight - rightX),
                            rightX,
                            handArea.bottom() - 11,
                            LoungeCardRenderer.IVORY_TEXT,
                            true);
                }
                if (viewerSeat.seatIndex() == tv.dealerSeatIndex()) {
                    g.fill(handArea.right() - 16, handArea.y() + 4, handArea.right() - 4, handArea.y() + 14, LoungeCardRenderer.CARD_IVORY);
                    g.outline(handArea.right() - 16, handArea.y() + 4, 12, 10, LoungeCardRenderer.BRASS_TRIM);
                    LoungeCardRenderer.centeredTextNoShadow(g, font, "D", handArea.right() - 10, handArea.y() + 5, LoungeCardRenderer.CARD_INK);
                }
            }
        }
    }

    private void renderActionBar(GuiGraphicsExtractor g, TableView tv, int mouseX, int mouseY) {
        Rect ab = layout.actionBar();
        LoungeCardRenderer.drawWarmInsetWell(g, ab.x(), ab.y(), ab.w(), ab.h());
        String game = tv.gameType().trim().toUpperCase(Locale.ROOT);
        boolean canInst = !snapshot.installId().isEmpty();

        if (isPokerGame(tv)) {
            renderPokerActionBar(g, tv, ab, mouseX, mouseY, canInst);
            return;
        }
        if ("UNO".equals(game)) {
            List<Rect> rows = LoungeCardLayoutMath.computeActionBarRows(ab, 3);
            Rect drawBtn = rows.get(0);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, drawBtn, "山札を引く", tv.canDraw() && drawBtn.contains(mouseX, mouseY), canInst && tv.canDraw(), false, 0);
            hitZones.add(
                    new HitZone(
                            drawBtn,
                            () -> {
                                if (trySendAction(LoungeAction.drawCard(snapshot.installId()), false)) {
                                    playUiSound("minecraft:item.book.page_turn", 0.6f, 1.15f);
                                }
                            },
                            canInst && tv.canDraw()));

            Rect unoBtn = rows.get(1);
            LoungeCardRenderer.drawMahoganyButton(
                    g,
                    font,
                    unoBtn,
                    "UNO!",
                    tv.canCallUno() && unoBtn.contains(mouseX, mouseY),
                    canInst && tv.canCallUno(),
                    tv.canCallUno(),
                    tv.canCallUno() ? 0xFFB82828 : 0);
            hitZones.add(
                    new HitZone(
                            unoBtn,
                            () -> {
                                if (trySendAction(LoungeAction.callUno(snapshot.installId()), false)) {
                                    playUiSound("minecraft:block.note_block.chime", 0.8f, 1.4f);
                                }
                            },
                            canInst && tv.canCallUno()));

            boolean canCatch = canInst && tv.catchUnoSeatIndex() >= 0;
            Rect catchBtn = rows.get(2);
            LoungeCardRenderer.drawMahoganyButton(
                    g,
                    font,
                    catchBtn,
                    "忘れ指摘 (+2)",
                    canCatch && catchBtn.contains(mouseX, mouseY),
                    canCatch,
                    canCatch,
                    0xFF7B3D1A);
            hitZones.add(
                    new HitZone(
                            catchBtn,
                            () -> {
                                if (trySendAction(
                                        LoungeAction.catchUno(snapshot.installId(), tv.catchUnoSeatIndex()),
                                        false)) {
                                    playUiSound("minecraft:ui.button.click", 0.6f, 1.3f);
                                }
                            },
                            canCatch));
            return;
        }
        if ("SPEED".equals(game)) {
            Rect flipBtn = LoungeCardLayoutMath.computeActionBarRows(ab, 1).get(0);
            boolean canFlip = canInst && tv.canFlipSpeed();
            LoungeCardRenderer.drawMahoganyButton(
                    g,
                    font,
                    flipBtn,
                    "せーの！(Flip)",
                    canFlip && flipBtn.contains(mouseX, mouseY),
                    canFlip,
                    canFlip,
                    0xFF235C3B);
            hitZones.add(
                    new HitZone(
                            flipBtn,
                            () -> {
                                if (trySendAction(LoungeAction.speedFlip(snapshot.installId()), false)) {
                                    playUiSound("minecraft:item.book.page_turn", 0.65f, 1.3f);
                                }
                            },
                            canFlip));
            return;
        }
        if ("OLD_MAID".equals(game)) {
            Rect shufBtn = LoungeCardLayoutMath.computeActionBarRows(ab, 1).get(0);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, shufBtn, "手札シャッフル", canInst && shufBtn.contains(mouseX, mouseY), canInst, false, 0);
            hitZones.add(
                    new HitZone(
                            shufBtn,
                            () -> {
                                if (trySendAction(LoungeAction.shuffleHand(snapshot.installId()), false)) {
                                    playUiSound("minecraft:item.book.page_turn", 0.55f, 1.25f);
                                }
                            },
                            canInst));
            return;
        }

        // DAIFUGO / SEVENS
        List<Rect> rows = LoungeCardLayoutMath.computeActionBarRows(ab, 2);
        boolean hasSel = !selectedHandIndices.isEmpty();
        String playLbl = hasSel ? "出す (" + selectedHandIndices.size() + "枚)" : "出す";
        boolean canPlay = canInst && hasSel;
        Rect playBtn = rows.get(0);
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                playBtn,
                playLbl,
                canPlay && playBtn.contains(mouseX, mouseY),
                canPlay,
                canPlay,
                0xFF235C3B);
        hitZones.add(
                new HitZone(
                        playBtn,
                        () -> {
                            List<Integer> sorted = new ArrayList<>(selectedHandIndices);
                            Collections.sort(sorted);
                            if (trySendAction(LoungeAction.playCards(snapshot.installId(), sorted), false)) {
                                selectedHandIndices.clear();
                                playUiSound("minecraft:item.book.page_turn", 0.65f, 1.2f);
                            }
                        },
                        canPlay));

        SeatView viewer = findViewerSeat(tv);
        String passLbl = "SEVENS".equals(game) && viewer != null
                ? "パス (" + viewer.passesUsed() + "/3)"
                : "パス";
        boolean canPass = canInst && tv.canPass();
        Rect passBtn = rows.get(1);
        LoungeCardRenderer.drawMahoganyButton(
                g, font, passBtn, passLbl, canPass && passBtn.contains(mouseX, mouseY), canPass, false, 0);
        hitZones.add(
                new HitZone(
                        passBtn,
                        () -> {
                            if (trySendAction(LoungeAction.passTurn(snapshot.installId()), false)) {
                                selectedHandIndices.clear();
                                playUiSound("minecraft:ui.button.click", 0.55f, 0.95f);
                            }
                        },
                        canPass));
    }

    private void renderPokerActionBar(
            GuiGraphicsExtractor g, TableView tv, Rect ab, int mouseX, int mouseY, boolean canInst) {
        if (tv.canNextHand()
                || isPokerHandOverPhase(tv.phase())
                || "SHOWDOWN".equalsIgnoreCase(tv.phase())
                || "FINISHED".equalsIgnoreCase(tv.phase())) {
            List<Rect> rows = LoungeCardLayoutMath.computeActionBarRows(ab, 2);
            Rect nextBtn = rows.get(0);
            boolean canNext = canInst && tv.canNextHand();
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, nextBtn, "次のハンドへ", canNext && nextBtn.contains(mouseX, mouseY), canNext, true, 0xFF235C3B);
            hitZones.add(
                    new HitZone(
                            nextBtn,
                            () -> {
                                if (trySendAction(LoungeAction.pokerNextHand(snapshot.installId()), false)) {
                                    playUiSound("minecraft:entity.experience_orb.pickup", 0.6f, 1.25f);
                                }
                            },
                            canNext));
            // During HAND_OVER the same ACT_POKER_LEAVE is the personal cash-out
            // （精算して離席）: only a seated viewer may press it; spectators see it disabled.
            boolean canCashOut =
                    canCashOutAtHandOver(tv.phase(), tv.viewerSeatIndex(), canInst);
            boolean canLeaveBtn = canInst && (!isPokerHandOverPhase(tv.phase()) || canCashOut);
            Rect leaveBtn = rows.get(1);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, leaveBtn, pokerLeaveButtonLabel(tv.phase()), canLeaveBtn && leaveBtn.contains(mouseX, mouseY), canLeaveBtn, false, 0xFF6B2D2D);
            hitZones.add(
                    new HitZone(
                            leaveBtn,
                            () -> {
                                if (trySendAction(LoungeAction.pokerLeave(snapshot.installId()), false)) {
                                    playUiSound("minecraft:ui.button.click", 0.55f, 0.9f);
                                }
                            },
                            canLeaveBtn));
            return;
        }

        List<Rect> rows = LoungeCardLayoutMath.computeActionBarRows(ab, 3);
        Rect row0 = rows.get(0);
        Rect row1 = rows.get(1);
        Rect row2 = rows.get(2);
        int bx = row0.x();
        int bw = row0.w();

        int halfW = Math.max(20, (bw - 3) / 2);
        Rect foldR = new Rect(bx, row0.y(), halfW, row0.h());
        boolean canFold = canInst && tv.canFold();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, foldR, "フォールド", canFold && foldR.contains(mouseX, mouseY), canFold, false, 0xFF6B2D2D);
        hitZones.add(
                new HitZone(
                        foldR,
                        () -> {
                            if (trySendAction(LoungeAction.pokerFold(snapshot.installId()), false)) {
                                playUiSound("minecraft:ui.button.click", 0.55f, 0.85f);
                            }
                        },
                        canFold));

        Rect callR = new Rect(foldR.right() + 3, row0.y(), bw - halfW - 3, row0.h());
        boolean useCheck = tv.canCheck();
        boolean canCallOrCheck = canInst && (tv.canCheck() || tv.canCall());
        String callLbl = useCheck
                ? "チェック"
                : "コール " + LoungeCardRenderer.formatChipsCompact(tv.callAmountChips());
        LoungeCardRenderer.drawMahoganyButton(
                g, font, callR, callLbl, canCallOrCheck && callR.contains(mouseX, mouseY), canCallOrCheck, false, 0xFF1F4E78);
        hitZones.add(
                new HitZone(
                        callR,
                        () -> {
                            LoungeAction act = useCheck
                                    ? LoungeAction.pokerCheck(snapshot.installId())
                                    : LoungeAction.pokerCall(snapshot.installId());
                            if (trySendAction(act, false)) {
                                playUiSound("minecraft:block.note_block.hat", 0.55f, 1.25f);
                            }
                        },
                        canCallOrCheck));

        // Raise presets: 最小 / 1/2 / Pot / ALL-IN
        long minR = Math.max(1L, tv.minRaiseChips());
        long pot = Math.max(minR, tv.potChips());
        SeatView viewer = findViewerSeat(tv);
        long maxStack = viewer == null
                ? Math.max(minR, pot * 2)
                : Math.max(minR, viewer.chips() + viewer.currentBet());
        long[] presets = {minR, Math.max(minR, pot / 2), Math.max(minR, pot), maxStack};
        String[] pLabels = {"最小", "1/2", "Pot", "ALL"};
        int pw = Math.max(14, (bw - 6) / 4);
        for (int i = 0; i < 4; i++) {
            int px = bx + i * (pw + 2);
            int curW = i == 3 ? Math.max(14, row1.right() - px) : pw;
            Rect pr = new Rect(px, row1.y(), curW, row1.h());
            long targetAmt = Math.min(maxStack, presets[i]);
            boolean isAll = i == 3;
            boolean enabled = canInst && (isAll ? tv.canAllIn() : tv.canRaise());
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, pr, pLabels[i], enabled && pr.contains(mouseX, mouseY), enabled, !isAll && pokerRaiseAmount == targetAmt, 0);
            hitZones.add(
                    new HitZone(
                            pr,
                            () -> {
                                if (isAll) {
                                    if (trySendAction(LoungeAction.pokerAllIn(snapshot.installId()), false)) {
                                        playUiSound("minecraft:ui.button.click", 0.45f, 1.3f);
                                    }
                                } else {
                                    playUiSound("minecraft:ui.button.click", 0.45f, 1.3f);
                                    pokerRaiseAmount = targetAmt;
                                }
                            },
                            enabled));
        }

        // Stepper - / Raise / +
        int stepW = Math.min(14, Math.max(11, bw / 7));
        Rect minusR = new Rect(bx, row2.y(), stepW, row2.h());
        Rect plusR = new Rect(bx + bw - stepW, row2.y(), stepW, row2.h());
        Rect raiseR = new Rect(minusR.right() + 2, row2.y(), Math.max(24, bw - stepW * 2 - 4), row2.h());
        boolean canRaise = canInst && tv.canRaise();
        long step = Math.max(10L, minR / 2);
        LoungeCardRenderer.drawMahoganyButton(
                g, font, minusR, "-", canRaise && minusR.contains(mouseX, mouseY), canRaise, false, 0);
        hitZones.add(
                new HitZone(
                        minusR,
                        () -> {
                            playUiSound("minecraft:ui.button.click", 0.4f, 1.0f);
                            pokerRaiseAmount = Math.max(minR, pokerRaiseAmount - step);
                        },
                        canRaise));
        LoungeCardRenderer.drawMahoganyButton(
                g,
                font,
                raiseR,
                "レイズ " + LoungeCardRenderer.formatChipsCompact(pokerRaiseAmount),
                canRaise && raiseR.contains(mouseX, mouseY),
                canRaise,
                canRaise,
                0xFF235C3B);
        hitZones.add(
                new HitZone(
                        raiseR,
                        () -> {
                            if (trySendAction(
                                    LoungeAction.pokerRaise(snapshot.installId(), Math.max(1L, pokerRaiseAmount)),
                                    false)) {
                                playUiSound("minecraft:block.note_block.hat", 0.6f, 1.35f);
                            }
                        },
                        canRaise));
        LoungeCardRenderer.drawMahoganyButton(
                g, font, plusR, "+", canRaise && plusR.contains(mouseX, mouseY), canRaise, false, 0);
        hitZones.add(
                new HitZone(
                        plusR,
                        () -> {
                            playUiSound("minecraft:ui.button.click", 0.4f, 1.2f);
                            pokerRaiseAmount = Math.min(maxStack, pokerRaiseAmount + step);
                        },
                        canRaise));
    }

    private void renderUnoOverlayModals(
            GuiGraphicsExtractor g, TableView tv, List<SeatView> opponents, int mouseX, int mouseY) {
        String phase = tv.phase();
        if (snapshot.installId().isEmpty()) {
            return;
        }
        boolean isWildModal = isUnoWildColorPhase(phase);
        boolean isSwapModal = isUnoSwapPhase(phase) && !opponents.isEmpty();
        if (!isWildModal && !isSwapModal) {
            return;
        }
        Rect cf = layout.centerFelt();
        boolean isViewerTurn = tv.viewerSeatIndex() >= 0 && tv.turnSeatIndex() == tv.viewerSeatIndex();
        if (!isViewerTurn) {
            String waitMsg = isWildModal ? "相手がワイルド色を選択中…" : "相手が交換相手を選択中…";
            int ww = Math.min(cf.w() - 12, font.width(waitMsg) + 14);
            int wx = cf.x() + (cf.w() - ww) / 2;
            int wy = cf.y() + Math.max(2, (cf.h() - 16) / 2);
            g.fill(wx, wy, wx + ww, wy + 16, 0xCC181410);
            g.outline(wx, wy, ww, 16, LoungeCardRenderer.BRASS_TRIM);
            g.centeredText(
                    font,
                    LoungeCardRenderer.trim(font, waitMsg, ww - 8),
                    wx + ww / 2,
                    wy + 4,
                    LoungeCardRenderer.IVORY_MUTED);
            return;
        }

        // Modal click-blocker covering tableFrame, handArea, and actionBar
        Rect panel = layout.panel();
        Rect blocker = new Rect(
                panel.x(),
                layout.header().bottom(),
                panel.w(),
                Math.max(1, panel.bottom() - layout.header().bottom()));
        hitZones.add(new HitZone(blocker, () -> {}, true));

        if (isWildModal) {
            int mw = Math.min(cf.w() - 10, 148);
            int mh = 48;
            int mx = cf.x() + (cf.w() - mw) / 2;
            int my = cf.y() + (cf.h() - mh) / 2;
            g.fill(mx, my, mx + mw, my + mh, 0xEE1A1612);
            g.outline(mx, my, mw, mh, LoungeCardRenderer.CARD_GLOW_GOLD);
            g.centeredText(font, "ワイルド色を選択", mx + mw / 2, my + 4, LoungeCardRenderer.IVORY_TEXT);

            String[] keys = {"RED", "BLUE", "GREEN", "YELLOW"};
            String[] lbls = {"赤", "青", "緑", "黄"};
            int[] cols = {
                LoungeCardRenderer.UNO_RED,
                LoungeCardRenderer.UNO_BLUE,
                LoungeCardRenderer.UNO_GREEN,
                LoungeCardRenderer.UNO_YELLOW_BUTTON
            };
            int bw = Math.max(18, (mw - 19) / 4);
            int totalBtnW = bw * 4 + 9;
            int startBx = mx + (mw - totalBtnW) / 2;
            for (int i = 0; i < 4; i++) {
                Rect br = new Rect(startBx + i * (bw + 3), my + 17, bw, 24);
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, br, lbls[i], br.contains(mouseX, mouseY), true, true, cols[i]);
                final String colKey = keys[i];
                hitZones.add(
                        new HitZone(
                                br,
                                () -> {
                                    if (trySendAction(
                                            LoungeAction.pickUnoColor(snapshot.installId(), colKey), false)) {
                                        playUiSound("minecraft:block.note_block.chime", 0.7f, 1.3f);
                                    }
                                },
                                true));
            }
        } else {
            int mw = Math.min(cf.w() - 8, 224);
            int mh = 48;
            int mx = cf.x() + (cf.w() - mw) / 2;
            int my = cf.y() + (cf.h() - mh) / 2;
            g.fill(mx, my, mx + mw, my + mh, 0xEE1A1612);
            g.outline(mx, my, mw, mh, LoungeCardRenderer.CARD_GLOW_GOLD);
            g.centeredText(font, "7効果: 手札を交換する相手を選択", mx + mw / 2, my + 4, LoungeCardRenderer.IVORY_TEXT);

            int n = unoSwapButtonCount(opponents.size());
            int bw = Math.max(24, (mw - 10 - (n - 1) * 3) / n);
            int totalBtnW = n * bw + (n - 1) * 3;
            int startBx = mx + (mw - totalBtnW) / 2;
            for (int i = 0; i < n; i++) {
                SeatView target = opponents.get(i);
                Rect br = new Rect(startBx + i * (bw + 3), my + 18, bw, 22);
                String lbl = target.name() + "(" + target.cardCount() + ")";
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, br, lbl, br.contains(mouseX, mouseY), true, true, 0);
                final int targetIdx = target.seatIndex();
                hitZones.add(
                        new HitZone(
                                br,
                                () -> {
                                    if (trySendAction(
                                            LoungeAction.pickSwapSeat(snapshot.installId(), targetIdx),
                                            false)) {
                                        playUiSound("minecraft:item.book.page_turn", 0.65f, 1.15f);
                                    }
                                },
                                true));
            }
        }
    }

    private void renderJuiceOverlay(GuiGraphicsExtractor g, TableView tv) {
        for (FlyingChip chip : juiceEngine.flyingChips()) {
            int cx = Math.round(chip.x());
            int cy = Math.round(chip.y());
            int col = LoungeCardRenderer.withAlpha(chip.colorRgb(), Math.round(chip.alpha() * 255));
            g.fill(cx - 5, cy - 2, cx + 5, cy + 2, col);
            g.fill(cx - 2, cy - 2, cx + 2, cy + 2, LoungeCardRenderer.withAlpha(LoungeCardRenderer.IVORY_TEXT, Math.round(chip.alpha() * 200)));
        }
        for (FlyingCard card : juiceEngine.flyingCards()) {
            int cw = Math.max(16, Math.round(24 * card.scale()));
            int ch = Math.max(22, Math.round(34 * card.scale()));
            int cx = Math.round(card.x()) - cw / 2;
            int cy = Math.round(card.y()) - ch / 2;
            LoungeCardRenderer.drawCard(
                    g, font, cx, cy, cw, ch, card.cardCode(), false, false, false,
                    tv != null && "UNO".equalsIgnoreCase(tv.gameType()));
        }
        for (SparkParticle p : juiceEngine.sparks()) {
            int px = Math.round(p.x);
            int py = Math.round(p.y);
            int sz = Math.max(2, Math.round(p.size));
            int col = LoungeCardRenderer.withAlpha(p.colorArgb, Math.round(p.alpha01() * 255));
            g.fill(px - sz / 2, py - sz / 2, px + (sz + 1) / 2, py + (sz + 1) / 2, col);
        }
        if (juiceEngine.isBannerActive()) {
            float alpha = juiceEngine.bannerAlpha01();
            if (alpha > 0.05f) {
                Rect tf = layout.tableFrame();
                String txt = juiceEngine.bannerText();
                int bw = Math.min(tf.w() - 12, font.width(txt) + 18);
                int bx = tf.x() + (tf.w() - bw) / 2;
                boolean isPoker = isPokerGame(tv);
                int bannerH = 16;
                int by = computeJuiceBannerY(layout, isPoker, bannerH);
                int a255 = Math.round(alpha * 225);
                g.fill(bx, by, bx + bw, by + bannerH, LoungeCardRenderer.withAlpha(0xFF161310, a255));
                g.outline(bx, by, bw, bannerH, LoungeCardRenderer.withAlpha(juiceEngine.bannerAccentArgb(), a255));
                g.centeredText(
                        font,
                        LoungeCardRenderer.trim(font, txt, bw - 8),
                        bx + bw / 2,
                        by + 4,
                        LoungeCardRenderer.withAlpha(LoungeCardRenderer.IVORY_TEXT, Math.round(alpha * 255)));
            }
        }
    }

    private void onHandCardClicked(TableView tv, String game, int cardIdx, boolean isPlayable) {
        if ("DAIFUGO".equals(game)) {
            // Only double-clicking an already-selected single playable card auto-plays; single clicks toggle cleanly
            if (lastClickDoubled
                    && selectedHandIndices.size() == 1
                    && selectedHandIndices.contains(cardIdx)
                    && isPlayable) {
                if (trySendAction(
                        LoungeAction.playCards(snapshot.installId(), List.of(cardIdx)), false)) {
                    selectedHandIndices.clear();
                    playUiSound("minecraft:item.book.page_turn", 0.65f, 1.25f);
                }
                return;
            }
            playUiSound("minecraft:ui.button.click", 0.45f, 1.3f);
            if (selectedHandIndices.contains(cardIdx)) {
                selectedHandIndices.remove(cardIdx);
            } else if (selectedHandIndices.size() < LoungeAction.MAX_INT_LIST) {
                selectedHandIndices.add(cardIdx);
            }
            return;
        }
        if ("SPEED".equals(game)) {
            String card = cardIdx >= 0 && cardIdx < tv.viewerHand().size() ? tv.viewerHand().get(cardIdx) : "";
            String leftTop = tv.centerCards().size() >= 1 ? tv.centerCards().get(0) : "";
            String rightTop = tv.centerCards().size() >= 2 ? tv.centerCards().get(1) : "";
            boolean okL = isSpeedAdjacent(card, leftTop);
            boolean okR = isSpeedAdjacent(card, rightTop);
            if (okL && !okR) {
                speedSelectedHandIdx = -1;
                playUiSound("minecraft:item.book.page_turn", 0.65f, 1.3f);
                trySendAction(LoungeAction.speedPlay(snapshot.installId(), cardIdx, 0), true);
            } else if (okR && !okL) {
                speedSelectedHandIdx = -1;
                playUiSound("minecraft:item.book.page_turn", 0.65f, 1.3f);
                trySendAction(LoungeAction.speedPlay(snapshot.installId(), cardIdx, 1), true);
            } else if (okL && okR) {
                playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                speedSelectedHandIdx = (speedSelectedHandIdx == cardIdx) ? -1 : cardIdx;
            }
            return;
        }
        if (isPlayable) {
            if (trySendAction(LoungeAction.playCards(snapshot.installId(), List.of(cardIdx)), false)) {
                playUiSound("minecraft:item.book.page_turn", 0.65f, 1.2f);
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == 1) {
            if (!selectedHandIndices.isEmpty() || speedSelectedHandIdx >= 0) {
                selectedHandIndices.clear();
                speedSelectedHandIdx = -1;
                playUiSound("minecraft:ui.button.click", 0.4f, 0.9f);
                return true;
            }
            return false;
        }
        if (event.button() == 0) {
            for (int i = hitZones.size() - 1; i >= 0; i--) {
                HitZone hz = hitZones.get(i);
                if (hz.enabled() && hz.rect().contains(event.x(), event.y())) {
                    lastClickDoubled = doubled;
                    try {
                        hz.action().run();
                    } finally {
                        lastClickDoubled = false;
                    }
                    return true;
                }
            }
        }
        return false;
    }

    private boolean trySendAction(LoungeAction action, boolean bypassDebounce) {
        if (action == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (!bypassDebounce && now - lastActionSentMs < ACTION_DEBOUNCE_MS) {
            return false;
        }
        lastActionSentMs = now;
        LoungeNetworking.sendAction(action);
        return true;
    }

    static boolean isUnoWildColorPhase(String phase) {
        if (phase == null) {
            return false;
        }
        String p = phase.trim().toUpperCase(Locale.ROOT);
        return "PICK_WILD_COLOR".equals(p) || "PICK_COLOR".equals(p) || "UNO_PICK_COLOR".equals(p);
    }

    static boolean isUnoSwapPhase(String phase) {
        if (phase == null) {
            return false;
        }
        String p = phase.trim().toUpperCase(Locale.ROOT);
        return "PICK_SWAP_TARGET".equals(p) || "UNO_PICK_SWAP".equals(p);
    }

    static int unoSwapButtonCount(int opponentCount) {
        return Math.max(0, Math.min(LoungeCardLayoutMath.MAX_OPPONENTS, opponentCount));
    }

    static boolean isPokerHandOverPhase(String phase) {
        return phase != null && "HAND_OVER".equals(phase.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * Leave-button label for the poker action bar: during {@code HAND_OVER} {@code
     * ACT_POKER_LEAVE} performs the personal cash-out, so the button reads 「精算して離席」.
     */
    static String pokerLeaveButtonLabel(String phase) {
        return isPokerHandOverPhase(phase) ? "精算して離席" : "テーブルを離れる";
    }

    /** A seated viewer with a bound installation may cash out personally during HAND_OVER. */
    static boolean canCashOutAtHandOver(String phase, int viewerSeatIndex, boolean hasInstallId) {
        return hasInstallId && viewerSeatIndex >= 0 && isPokerHandOverPhase(phase);
    }

    /**
     * Computes a non-overlapping Y coordinate on the table felt for the juice event banner,
     * keeping all opponent seat boxes (and for poker, pot/community cards when room permits) clear.
     */
    static int computeJuiceBannerY(TableLayout layout, boolean isPoker, int bannerH) {
        int maxOpponentBottom = Integer.MIN_VALUE;
        for (Rect seat : layout.opponentSeats()) {
            if (seat != null && !seat.isEmpty()) {
                maxOpponentBottom = Math.max(maxOpponentBottom, seat.bottom());
            }
        }
        if (maxOpponentBottom == Integer.MIN_VALUE) {
            return layout.feltArea().y() + 2;
        }
        int minAllowedY = maxOpponentBottom + 2;
        if (isPoker) {
            Rect commR = layout.communityCardsArea();
            int ch = Math.min(46, commR.h());
            int cy = commR.y() + Math.max(0, (commR.h() - ch) / 2);
            int belowCommY = cy + ch + 2;
            if (belowCommY >= minAllowedY && belowCommY + bannerH <= layout.feltArea().bottom() - 1) {
                return belowCommY;
            }
            int belowPotY = layout.potArea().bottom() + 2;
            if (belowPotY >= minAllowedY && belowPotY + bannerH <= cy) {
                return belowPotY;
            }
            return Math.max(minAllowedY, layout.centerFelt().bottom() - bannerH - 2);
        }
        int y = Math.max(minAllowedY, layout.centerFelt().y() + 2);
        int maxY = layout.feltArea().bottom() - bannerH - 2;
        return Math.max(minAllowedY, Math.min(y, maxY));
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            if (!fuguCanReturnToMenu()) {
                return true;
            }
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
     * (death screen, screen switch, forced close). Closing the screen never leaves/forfeits a
     * confirmed match; server-initiated closes send nothing.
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

    private void recomputeLayout() {
        TableView tv = snapshot == null ? null : snapshot.table();
        List<SeatView> opps = collectOpponents(tv);
        int handCount = tv == null ? 0 : tv.viewerHand().size();
        layout =
                LoungeCardLayoutMath.computeTableLayout(
                        width, height, opps.size(), handCount, hoveredHandIdx, selectedHandIndices);
    }

    private void syncRaiseDefault(TableView tv) {
        if (tv != null && tv.minRaiseChips() > 0L) {
            pokerRaiseAmount = tv.minRaiseChips();
        } else {
            pokerRaiseAmount = 20L;
        }
    }

    private static List<SeatView> collectOpponents(TableView tv) {
        if (tv == null || tv.seats().isEmpty()) {
            return List.of();
        }
        List<SeatView> out = new ArrayList<>();
        for (SeatView s : tv.seats()) {
            if (!s.viewer() && s.seatIndex() != tv.viewerSeatIndex()) {
                out.add(s);
                if (out.size() >= LoungeCardLayoutMath.MAX_OPPONENTS) {
                    break;
                }
            }
        }
        return out;
    }

    private static SeatView findViewerSeat(TableView tv) {
        if (tv == null) {
            return null;
        }
        for (SeatView s : tv.seats()) {
            if (s.viewer() || s.seatIndex() == tv.viewerSeatIndex()) {
                return s;
            }
        }
        return null;
    }

    private static boolean isPokerGame(TableView tv) {
        if (tv == null) {
            return false;
        }
        String g = tv.gameType().trim().toUpperCase(Locale.ROOT);
        return "POKER".equals(g) || "TEXAS_HOLDEM".equals(g);
    }

    private static String buildHeaderBadge(TableView tv) {
        List<String> parts = new ArrayList<>();
        if (tv.revolutionActive()) {
            parts.add("革命中!");
        }
        if (tv.shibariActive()) {
            parts.add("縛り" + (tv.shibariSuits().isBlank() ? "" : ":" + formatSuitList(tv.shibariSuits())));
        }
        if (tv.pendingDrawCount() > 0) {
            parts.add("+" + tv.pendingDrawCount() + "重ね");
        }
        if (isPokerGame(tv) && !tv.phase().isBlank()) {
            parts.add(pokerPhaseJp(tv.phase()));
        }
        if (!tv.winnerSummary().isBlank()) {
            parts.add(tv.winnerSummary());
        }
        return String.join(" / ", parts);
    }

    private static String formatSuitList(String raw) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            String sym = LoungeCardRenderer.suitSymbol(raw.charAt(i));
            sb.append(sym.isEmpty() ? String.valueOf(raw.charAt(i)) : sym);
        }
        return sb.toString();
    }

    static String pokerPhaseJp(String phase) {
        if (phase == null) {
            return "";
        }
        return switch (phase.trim().toUpperCase(Locale.ROOT)) {
            case "PREFLOP", "PRE_FLOP" -> "プリフロップ";
            case "FLOP" -> "フロップ";
            case "TURN" -> "ターン";
            case "RIVER" -> "リバー";
            case "SHOWDOWN" -> "ショーダウン";
            case "HAND_OVER" -> "ハンド終了（精算可）";
            case "FINISHED" -> "決着";
            default -> phase;
        };
    }

    private static int suitIndex(char ch) {
        char u = Character.toUpperCase(ch);
        for (int i = 0; i < SUIT_CODES.length; i++) {
            if (SUIT_CODES[i] == u) {
                return i;
            }
        }
        return -1;
    }

    private static int sevensRankIndex(String raw) {
        if (raw == null) {
            return -1;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "A" -> 0;
            case "2" -> 1;
            case "3" -> 2;
            case "4" -> 3;
            case "5" -> 4;
            case "6" -> 5;
            case "7" -> 6;
            case "8" -> 7;
            case "9" -> 8;
            case "T", "10" -> 9;
            case "J" -> 10;
            case "Q" -> 11;
            case "K" -> 12;
            default -> -1;
        };
    }

    private static int findPlayableCardIndex(TableView tv, char suitCode, int rankIdx) {
        String targetRank = rankIdx == 9 ? "T" : RANK_LABELS[rankIdx];
        String target10 = rankIdx == 9 ? "10" : targetRank;
        String codeA = "" + suitCode + targetRank;
        String codeB = "" + suitCode + target10;
        for (int idx : tv.playableCardIndices()) {
            if (idx >= 0 && idx < tv.viewerHand().size()) {
                String card = tv.viewerHand().get(idx).trim().toUpperCase(Locale.ROOT);
                if (codeA.equals(card) || codeB.equals(card)) {
                    return idx;
                }
            }
        }
        return -1;
    }

    private static boolean isSpeedAdjacent(String cardCode, String pileCode) {
        ParsedCard c = LoungeCardRenderer.parseCard(cardCode);
        ParsedCard p = LoungeCardRenderer.parseCard(pileCode);
        if (c.isBack() || p.isBack() || c.isJoker() || p.isJoker()) {
            return false;
        }
        int cr = sevensRankIndex("10".equals(c.rankText()) ? "T" : c.rankText());
        int pr = sevensRankIndex("10".equals(p.rankText()) ? "T" : p.rankText());
        if (cr < 0 || pr < 0) {
            return false;
        }
        int diff = Math.abs(cr - pr);
        return diff == 1 || diff == 12;
    }

    private void playEventSound(String kind) {
        String k = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        switch (k) {
            case "WIN", "ROUND_WIN", "HAND_WIN" ->
                    playUiSound("minecraft:ui.toast.challenge_complete", 0.70f, 1.15f);
            case "UNO_CALL" ->
                    playUiSound("minecraft:block.note_block.chime", 0.75f, 1.45f);
            case "REVOLUTION", "EIGHT_CLEAR", "POKER_ALL_IN" ->
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.25f);
            case "PLAY_CARD", "CARD_PLAY", "SPEED_PLAY", "DRAW_CARD", "DEAL" ->
                    playUiSound("minecraft:item.book.page_turn", 0.55f, 1.20f);
            case "CHIP_BET", "POKER_RAISE", "POKER_CALL" ->
                    playUiSound("minecraft:block.note_block.hat", 0.50f, 1.30f);
            default -> {}
        }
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

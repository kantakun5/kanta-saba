package dev.fugu.companion.fabric.client.lounge;

import dev.fugu.companion.client.lounge.LifeGameAction;
import dev.fugu.companion.client.lounge.LifeGameClientState;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath.CompactLayout;
import dev.fugu.companion.client.lounge.LifeGameLayoutMath.FullLayout;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.NodeView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.OptionView;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import dev.fugu.companion.client.lounge.LoungeScreenCloseGuard;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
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
 * B-235 Flagship 3D Fugu Life Board Game Screen ({@code MINECRAFT-UI-DESIGN-SYSTEM.md} v2).
 *
 * <p>Supports instant toggle between Full Mode (slim left dock + 4-tab parchment map shelf) and
 * Compact Mode (bottom 320x68 stone bar keeping 75%+ center world view open) without emitting
 * {@code CLOSE_UI}.
 */
public final class FuguLifeGameScreen extends Screen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final long ACTION_DEBOUNCE_MS = 90L;
    private static final long FORFEIT_ARM_WINDOW_MS = 4_000L;
    private static final long PIN_VALUE_DOLLARS = 15_000L;
    private static final long NOTE_REPAYMENT_DOLLARS = 25_000L;
    private static final long FORFEIT_PENALTY_DOLLARS = 100_000L;

    private static final String[] TAB_LABELS = {"盤面マップ", "全員比較", "職業・資産", "ログ"};
    private static final String[] RATE_SHORT_LABELS = {"無料", "ライト", "標準", "ハイ", "富豪"};
    private static final String[] RATE_CAP_LABELS = {"0C", "±1kC", "±5kC", "±20kC", "±50kC"};
    private static final String[] BOT_PERSONALITY_SHORT = {"堅実", "賭博", "特攻"};

    private record HitZone(Rect rect, Runnable action, boolean enabled) {}

    private record HoverTip(Rect rect, List<Component> lines) {}

    private final Screen parent;
    private final List<HitZone> hitZones = new ArrayList<>();
    private final List<HoverTip> hoverTips = new ArrayList<>();
    private final LoungeScreenCloseGuard closeGuard = new LoungeScreenCloseGuard();

    private LifeGameSnapshot snapshot;
    private FullLayout fullLayout;
    private CompactLayout compactLayout;
    private boolean compactMode;
    private int activeTab;
    private boolean followTurnCamera;
    private int inspectedSeatIndex = -1;

    private long lastSnapAtMs;
    private int lastSnapElapsedTicks;
    private String lastSnapPhase = "LOBBY";
    private int lastSoundBannerSeq;
    private long lastActionSentMs;
    private long lastTurnSeqSeen = -1L;
    private int turnMaxSeconds = 30;
    private int lastPegSector = -1;
    private long forfeitArmedUntilMs;
    private boolean renderWarned;

    public FuguLifeGameScreen(Screen parent) {
        super(Component.literal("3D フグ人生ゲーム"));
        this.parent = parent;
        this.snapshot = LifeGameClientState.get().current();
        this.lastSnapAtMs = System.currentTimeMillis();
        if (this.snapshot != null) {
            this.closeGuard.setGeneration(this.snapshot.statusBannerSeq());
            this.lastSnapElapsedTicks = this.snapshot.spinElapsedTicks();
            this.lastSnapPhase = this.snapshot.phase();
            this.lastSoundBannerSeq = this.snapshot.statusBannerSeq();
            this.lastTurnSeqSeen = this.snapshot.turnSeq();
            this.turnMaxSeconds = Math.max(20, this.snapshot.turnSecondsRemaining());
            if (this.snapshot.viewerSeatIndex() >= 0) {
                this.inspectedSeatIndex = this.snapshot.viewerSeatIndex();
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

    public LifeGameSnapshot currentSnapshot() {
        return snapshot == null ? LifeGameSnapshot.EMPTY : snapshot;
    }

    public boolean isCompactMode() {
        return compactMode;
    }

    /** Switches full/compact mode instantaneously without emitting {@code CLOSE_UI}. */
    public void setCompactMode(boolean compact) {
        this.compactMode = compact;
    }

    /** Toggles full/compact mode instantaneously without emitting {@code CLOSE_UI}. */
    public void toggleCompactMode() {
        this.compactMode = !this.compactMode;
    }

    public int activeTab() {
        return activeTab;
    }

    public void selectTab(int tab) {
        this.activeTab = clampTab(tab);
    }

    public boolean isBackToMenuEnabled() {
        return isBackToMenuAllowed(currentSnapshot());
    }

    public boolean isFollowTurnCamera() {
        return followTurnCamera;
    }

    public void toggleFollowTurnCamera() {
        this.followTurnCamera = !this.followTurnCamera;
    }

    public void onSnapshotUpdated(LifeGameSnapshot updated) {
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
        if (updated.turnSeq() != lastTurnSeqSeen || phaseChanged) {
            this.lastTurnSeqSeen = updated.turnSeq();
            this.turnMaxSeconds = Math.max(15, updated.turnSecondsRemaining());
            this.forfeitArmedUntilMs = 0L;
        }
        if (!"SPINNING".equalsIgnoreCase(updated.phase())) {
            this.lastPegSector = -1;
        }
        this.snapshot = updated;
        this.closeGuard.setGeneration(updated.statusBannerSeq());
        if (this.inspectedSeatIndex < 0 && updated.viewerSeatIndex() >= 0) {
            this.inspectedSeatIndex = updated.viewerSeatIndex();
        }
        if (updated.statusBannerSeq() != lastSoundBannerSeq) {
            this.lastSoundBannerSeq = updated.statusBannerSeq();
            playEventSound(updated);
        }
    }

    public void triggerBackToMenu() {
        LifeGameSnapshot snap = currentSnapshot();
        if (!isBackToMenuAllowed(snap)) {
            return;
        }
        Minecraft mc = this.minecraft != null ? this.minecraft : Minecraft.getInstance();
        HubClientMod.requestOpenMenuEntry(
                mc,
                null,
                () -> {
                    playClick();
                    // Wait for server menu transition to fire removed(); fall back only if Hub is unsupported.
                    if (!HubClientMod.state().isServerSupported()) {
                        notifyCloseOnce();
                        if (mc != null && mc.gui != null) {
                            mc.gui.setScreen(parent);
                        }
                    }
                });
    }

    // ---- Headless-testable pure contract helpers ----

    static boolean isBackToMenuAllowed(LifeGameSnapshot snap) {
        return snap == null || !snap.viewerInConfirmedMatch();
    }

    static boolean shouldEmitCloseUi(boolean serverClosed, LoungeScreenCloseGuard guard) {
        if (serverClosed || guard == null) {
            return false;
        }
        return guard.tryClaimCloseNotification();
    }

    static boolean isFullscreenKeyAllowed(int keyCode, boolean hasActiveOptions) {
        return keyCode == GLFW.GLFW_KEY_V;
    }

    static int clampTab(int tab) {
        return Math.max(0, Math.min(LifeGameLayoutMath.TAB_COUNT - 1, tab));
    }

    /** Returns the 1..10 wheel sector directly beneath the top brass pointer ({@code angleDeg = 0}). */
    static int sectorAtNeedle(double wheelDeg) {
        double relDeg = LifeGameLayoutMath.normalizeDeg(wheelDeg + 18.0);
        int sectorIdx = Math.min(9, (int) Math.floor(relDeg * 10.0 / 360.0));
        return sectorIdx + 1;
    }

    static int[] settlementColumnOffsets(int cardW, int rowW) {
        int cw = Math.max(40, cardW);
        int rw = Math.max(40, rowW);
        int colRank = 0;
        int colName = Math.min(rw - 48, Math.max(18, cw * 8 / 100));
        int colCash = Math.min(rw - 40, Math.max(colName + 16, cw * 33 / 100));
        int colPins = Math.min(rw - 32, Math.max(colCash + 14, cw * 45 / 100));
        int colAsset = Math.min(rw - 24, Math.max(colPins + 12, cw * 54 / 100));
        int colWorth = Math.min(rw - 16, Math.max(colAsset + 14, cw * 68 / 100));
        int colCoin = Math.min(rw - 14, Math.max(colWorth + 14, cw * 82 / 100));
        return new int[] {colRank, colName, colCash, colPins, colAsset, colWorth, colCoin};
    }

    static int compactHiddenOptionCount(int totalOptions) {
        return Math.max(0, totalOptions - 3);
    }

    static boolean shouldShowReturnToMapForChoice(int activeTab, LifeGameSnapshot snap) {
        if (activeTab == 0 || snap == null || snap.options().isEmpty()) {
            return false;
        }
        return snap.options().size() > 3 || "CAREER_CHOICE".equalsIgnoreCase(snap.phase());
    }

    static String formatBoardDollars(long dollars) {
        String abs = NumberFormat.getIntegerInstance(Locale.US).format(Math.abs(dollars));
        return dollars < 0L ? "-$" + abs : "$" + abs;
    }

    static String formatSignedBoardDollars(long dollars) {
        if (dollars == 0L) {
            return "$0";
        }
        String abs = NumberFormat.getIntegerInstance(Locale.US).format(Math.abs(dollars));
        return (dollars > 0L ? "+$" : "-$") + abs;
    }

    static String formatCompactDollars(long dollars) {
        long abs = Math.abs(dollars);
        String sign = dollars < 0L ? "-" : "";
        if (abs >= 1_000_000L) {
            return sign + String.format(Locale.ROOT, "$%.1fM", abs / 1_000_000.0);
        }
        if (abs >= 10_000L) {
            return sign + String.format(Locale.ROOT, "$%.0fk", abs / 1_000.0);
        }
        return sign + "$" + NumberFormat.getIntegerInstance(Locale.US).format(abs);
    }

    static String formatCoinDelta(long minor, boolean effectiveFree) {
        if (effectiveFree || minor == 0L) {
            return "±0C";
        }
        long whole = minor / 100L;
        long abs = Math.abs(whole);
        String sign = minor > 0L ? "+" : "-";
        if (abs >= 10_000L) {
            return sign + String.format(Locale.ROOT, "%.1fkC", abs / 1_000.0);
        }
        return sign + NumberFormat.getIntegerInstance(Locale.US).format(abs) + "C";
    }

    static String rateTierLabel(int tier, boolean effectiveFree) {
        int idx = Math.max(0, Math.min(RATE_SHORT_LABELS.length - 1, tier));
        if (effectiveFree && idx > 0) {
            return RATE_SHORT_LABELS[idx] + "→練習無料";
        }
        return RATE_SHORT_LABELS[idx] + " " + RATE_CAP_LABELS[idx];
    }

    static int carColorArgb(String colorKey) {
        String key = colorKey == null ? "" : colorKey.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "red" -> 0xFFB83232;
            case "blue" -> 0xFF2B6CB0;
            case "yellow" -> 0xFFD49B24;
            case "green" -> 0xFF2D7D46;
            case "purple" -> 0xFF74489D;
            case "white" -> 0xFFE8E2D5;
            default -> 0xFF8B8B8B;
        };
    }

    static String carColorNameJp(String colorKey) {
        String key = colorKey == null ? "" : colorKey.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "red" -> "赤";
            case "blue" -> "青";
            case "yellow" -> "黄";
            case "green" -> "緑";
            case "purple" -> "紫";
            case "white" -> "白";
            default -> "車";
        };
    }

    static String shortJobLabel(String jobLabel, String jobId) {
        String id = jobId == null ? "" : jobId.trim().toUpperCase(Locale.ROOT);
        return switch (id) {
            case "SLAYER_HUNTER" -> "討伐";
            case "LEGENDARY_FISHER" -> "釣り";
            case "THREE_STAR_CHEF" -> "料理";
            case "ABYSS_RAID_EXPLORER" -> "深淵";
            case "MARKET_TRADER" -> "金融";
            case "ENCHANT_BLACKSMITH" -> "鍛冶";
            case "LOUNGE_DEALER" -> "遊戯";
            case "FREETER" -> "無職";
            default -> (jobLabel == null || jobLabel.isBlank()) ? "未就職" : jobLabel;
        };
    }

    static String jobAbilityDescription(String jobId) {
        String id = jobId == null ? "" : jobId.trim().toUpperCase(Locale.ROOT);
        return switch (id) {
            case "SLAYER_HUNTER" -> "ボス・レイド遭遇マスの討伐成功報酬 2.0倍、敗北時の治療費半減。";
            case "LEGENDARY_FISHER" -> "水辺・ナブラ大漁マスで追加+$20,000、全員参加釣りイベントで有利補正。";
            case "THREE_STAR_CHEF" -> "結婚・宴会・祝日系マスで他全員からケータリング代$5,000ずつ徴収。";
            case "ABYSS_RAID_EXPLORER" -> "深淵レイド近道ルートの生還判定+2補正、保有レイド遺物の最終査定額1.5倍。";
            case "MARKET_TRADER" -> "株・取引所相場マスのプラス配当 2.0倍（市場暴落マスの損失1.5倍）。";
            case "ENCHANT_BLACKSMITH" -> "装備破損・修理・火災などの事故系マイナスマスを無効化、給料日に鍛造+$2,048。";
            case "LOUNGE_DEALER" -> "全員参加チンチロ／カジノマスで親ボーナス、他者敗北時に+$8,000手数料。";
            default -> "どの職業系・ギルド系マスに止まっても無条件でスカウト就職可能。";
        };
    }

    static int nodeKindColorArgb(String kind) {
        String k = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        return switch (k) {
            case "START" -> 0xFF2E6F40;
            case "INCOME" -> 0xFF2B6CB0;
            case "EXPENSE" -> 0xFFA63434;
            case "PAYDAY" -> 0xFFB7791F;
            case "JOB_STOP", "CAREER_PROMOTE" -> 0xFF5B4B8A;
            case "MARRIAGE_STOP", "FAMILY_PET" -> 0xFFB84A62;
            case "BRANCH_STOP" -> 0xFF8C5A2B;
            case "PROPERTY_RELIC", "STOCK_MARKET" -> 0xFF2F7A78;
            case "RAID_EVENT" -> 0xFF7C2D12;
            case "PARTY_MINIGAME" -> 0xFF8F6A1B;
            case "GOAL" -> 0xFFD4961C;
            default -> 0xFF6B6B6B;
        };
    }

    static String nodeKindLabelJp(String kind) {
        String k = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        return switch (k) {
            case "START" -> "スタート";
            case "INCOME" -> "収入マス";
            case "EXPENSE" -> "出費マス";
            case "PAYDAY" -> "給料日";
            case "JOB_STOP" -> "就職STOP";
            case "MARRIAGE_STOP" -> "結婚STOP";
            case "BRANCH_STOP" -> "分岐STOP";
            case "FAMILY_PET" -> "家族・ペット";
            case "PROPERTY_RELIC" -> "物件・遺物";
            case "STOCK_MARKET" -> "株式市場";
            case "RAID_EVENT" -> "レイド遭遇";
            case "PARTY_MINIGAME" -> "全員参加イベント";
            case "CAREER_PROMOTE" -> "昇格試験";
            case "GOAL" -> "黄金城ゴール";
            default -> "イベントマス";
        };
    }

    static String phaseLabelJp(String phase) {
        String p = phase == null ? "" : phase.trim().toUpperCase(Locale.ROOT);
        return switch (p) {
            case "LOBBY" -> "ロビー";
            case "TURN_READY" -> "スピン待ち";
            case "SPINNING" -> "回転中";
            case "MOVING" -> "移動中";
            case "BRANCH_CHOICE" -> "分岐選択";
            case "CAREER_CHOICE" -> "就職選択";
            case "OPTION_CHOICE" -> "選択イベント";
            case "PARTY_MINIGAME" -> "全員ミニゲーム";
            case "SETTLEMENT" -> "最終決算";
            default -> p;
        };
    }

    // ---- Lifecycle & Rendering ----

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = LifeGameClientState.get().current();
        }
        recomputeLayouts();
    }

    private void recomputeLayouts() {
        int sw = Math.max(240, width);
        int sh = Math.max(150, height);
        fullLayout = LifeGameLayoutMath.computeFullLayout(sw, sh);
        compactLayout = LifeGameLayoutMath.computeCompactLayout(sw, sh);
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        if (!compactMode) {
            McGuiChrome.drawScreenBackdrop(g, width, height);
        }
    }

    @Override
    public void extractRenderState(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        try {
            if (snapshot == null) {
                snapshot = LifeGameClientState.get().current();
            }
            recomputeLayouts();
            hitZones.clear();
            hoverTips.clear();

            long nowMs = System.currentTimeMillis();
            float wheelProgress = computeWheelProgress(snapshot, nowMs);
            double wheelAngleDeg = LifeGameLayoutMath.computeWheelAngleDeg(
                    snapshot.revealedRoll(), snapshot.spinSeed(), wheelProgress);

            if ("SPINNING".equalsIgnoreCase(snapshot.phase()) && !FovClientSettings.reduceMotion()) {
                int sector = sectorAtNeedle(wheelAngleDeg);
                if (sector != lastPegSector) {
                    lastPegSector = sector;
                    playUiSound("minecraft:block.note_block.hat", 0.22f, 1.55f);
                }
            }

            if (compactMode) {
                renderCompactMode(g, snapshot, wheelAngleDeg, wheelProgress, mouseX, mouseY);
            } else {
                renderFullMode(g, snapshot, wheelAngleDeg, wheelProgress, nowMs, mouseX, mouseY);
            }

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
                LOG.warn("FuguLifeGameScreen render failed", t);
            }
        }
    }

    private float computeWheelProgress(LifeGameSnapshot snap, long nowMs) {
        if (!"SPINNING".equalsIgnoreCase(snap.phase())) {
            return 1.0f;
        }
        int total = Math.max(1, snap.spinTotalTicks());
        if (FovClientSettings.reduceMotion()) {
            return Math.max(0.0f, Math.min(1.0f, snap.spinElapsedTicks() / (float) total));
        }
        double dtSec = Math.max(0.0, (nowMs - lastSnapAtMs) / 1000.0);
        double smoothTicks = Math.min(total, lastSnapElapsedTicks + dtSec * 20.0);
        return (float) Math.max(0.0, Math.min(1.0, smoothTicks / total));
    }

    // ---- Full Mode ----

    private void renderFullMode(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            double wheelAngleDeg,
            float wheelProgress,
            long nowMs,
            int mouseX,
            int mouseY) {
        FullLayout fl = fullLayout;
        McGuiChrome.drawTexturedContainerPanel(
                g, fl.leftDock().x(), fl.leftDock().y(), fl.leftDock().w(), fl.leftDock().h());
        McGuiChrome.drawTexturedContainerPanel(
                g, fl.rightShelf().x(), fl.rightShelf().y(), fl.rightShelf().w(), fl.rightShelf().h());

        renderLeftDock(g, snap, wheelAngleDeg, wheelProgress, mouseX, mouseY);
        renderRightShelfHeader(g, snap, mouseX, mouseY);
        renderContentWell(g, snap, wheelAngleDeg, wheelProgress, nowMs, mouseX, mouseY);
        renderActionBar(g, snap, nowMs, mouseX, mouseY);
    }

    private void renderLeftDock(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            double wheelAngleDeg,
            float wheelProgress,
            int mouseX,
            int mouseY) {
        FullLayout fl = fullLayout;

        // 1. Back to Menu (B-237 guard: strictly disabled in confirmed match)
        Rect backR = fl.backToMenuBtn();
        boolean backAllowed = isBackToMenuAllowed(snap);
        drawStoneButton(g, backR, "← メニュー", backAllowed && backR.contains(mouseX, mouseY), backAllowed, McUiPalette.ACCENT_NONE);
        if (backAllowed) {
            hitZones.add(new HitZone(backR, this::triggerBackToMenu, true));
            hoverTips.add(new HoverTip(backR, List.of(
                    Component.literal("メニューへ戻る").withStyle(ChatFormatting.GOLD),
                    Component.literal("ロビー・観戦中は席を保持したまま /menu を開きます").withStyle(ChatFormatting.GRAY))));
        } else {
            hoverTips.add(new HoverTip(backR, List.of(
                    Component.literal("メニュー帰還ロック中").withStyle(ChatFormatting.RED),
                    Component.literal("確定対局中は離脱できません（棄権または終局後に有効）").withStyle(ChatFormatting.GRAY))));
        }

        // 2. Course + Turn + Rate & Cap Pill (#1A1A1C + shadow=true)
        Rect pillR = fl.courseRatePill();
        McGuiChrome.drawDarkCounter(g, pillR.x(), pillR.y(), pillR.w(), pillR.h());
        String courseShort = "LONG_68".equalsIgnoreCase(snap.course()) ? "ロング68" : "ショート36";
        String turnOrPhase = "LOBBY".equalsIgnoreCase(snap.phase())
                ? "ロビー"
                : ("SETTLEMENT".equalsIgnoreCase(snap.phase()) ? "決算" : "T" + snap.turnSeq());
        String line1 = courseShort + " · " + turnOrPhase;
        String line2 = rateTierLabel(snap.rateTier(), snap.effectiveFree());
        g.text(
                font,
                LoungeCardRenderer.trim(font, line1, Math.max(12, pillR.w() - 6)),
                pillR.x() + 3,
                pillR.y() + 2,
                McUiPalette.DARK_GOLD,
                true);
        if (pillR.h() >= 19) {
            int rateCol = snap.effectiveFree() ? McUiPalette.DARK_GREEN : McUiPalette.DARK_AQUA;
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, line2, Math.max(12, pillR.w() - 6)),
                    pillR.x() + 3,
                    pillR.y() + 11,
                    rateCol,
                    true);
        }
        hoverTips.add(new HoverTip(pillR, List.of(
                Component.literal("LONG_68".equalsIgnoreCase(snap.course()) ? "ロング・フグ大陸 (68マス)" : "ショート・フグ島 (36マス)")
                        .withStyle(ChatFormatting.GOLD),
                Component.literal("レート: " + line2 + " (1人+AI戦は無料固定)").withStyle(ChatFormatting.AQUA),
                Component.literal("所持コイン: " + LoungeCardRenderer.formatCoinsFromMinor(snap.playerBalanceMinor()))
                        .withStyle(ChatFormatting.GREEN))));

        // 3. Seat comparison list (2..6 seats)
        Rect seatsR = fl.seatListArea();
        McGuiChrome.drawInsetWell(g, seatsR.x(), seatsR.y(), seatsR.w(), seatsR.h(), McUiPalette.WELL_BG);
        List<SeatView> seats = snap.seats();
        if (seats.isEmpty()) {
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, "座席読込中...", Math.max(12, seatsR.w() - 6)),
                    seatsR.x() + 3,
                    seatsR.y() + 4,
                    McUiPalette.DARK_TEXT_PRIMARY,
                    true);
        } else {
            List<Rect> rows = fl.seatRows(seats.size());
            g.enableScissor(seatsR.x() + 1, seatsR.y() + 1, seatsR.right() - 1, seatsR.bottom() - 1);
            try {
                for (int i = 0; i < Math.min(rows.size(), seats.size()); i++) {
                    renderLeftDockSeatRow(g, snap, seats.get(i), rows.get(i), mouseX, mouseY);
                }
            } finally {
                g.disableScissor();
            }
        }

        // 4. 60fps 1..10 Brass Roulette Wheel
        Rect wheelR = fl.miniWheelArea();
        McGuiChrome.drawInsetWell(g, wheelR.x(), wheelR.y(), wheelR.w(), wheelR.h(), McUiPalette.COUNTER_BG);
        int cx = wheelR.x() + wheelR.w() / 2;
        int cy = wheelR.y() + wheelR.h() / 2;
        int outerR = Math.max(10, Math.min(wheelR.w(), wheelR.h()) / 2 - 2);
        drawTenSectorWheel(g, cx, cy, outerR, wheelAngleDeg, snap.revealedRoll(), "SPINNING".equalsIgnoreCase(snap.phase()));
        if (snap.canSpin() && !snap.installId().isEmpty()) {
            hitZones.add(new HitZone(wheelR, () -> sendSpinAction(snap), true));
        }

        // 5. Primary CTA Button
        Rect ctaR = fl.spinPrimaryBtn();
        renderPrimaryCtaButton(g, snap, ctaR, mouseX, mouseY);
    }

    private void renderLeftDockSeatRow(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            SeatView seat,
            Rect r,
            int mouseX,
            int mouseY) {
        boolean isLobby = "LOBBY".equalsIgnoreCase(snap.phase());
        boolean isTurn = seat.occupied() && seat.seatIndex() == snap.currentSeatIndex();
        boolean isViewer = seat.seatIndex() == snap.viewerSeatIndex();
        boolean hovered = r.contains(mouseX, mouseY);

        int bg;
        int border;
        if (!seat.occupied()) {
            bg = hovered && isLobby ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_LOCKED;
            border = hovered && isLobby ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_LOCKED_OUTLINE;
        } else if (seat.forfeited()) {
            bg = 0xFF7B7373;
            border = McUiPalette.CARD_OUTLINE;
        } else if (isTurn) {
            bg = 0xFFDFD2B5;
            border = McUiPalette.CREATIVE_TAB_GOLD;
        } else if (isViewer) {
            bg = McUiPalette.SLOT_TILE_HOVER;
            border = McUiPalette.TEXT_ACCENT_BLUE;
        } else {
            bg = hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.SLOT_TILE_BG;
            border = hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.SLOT_TILE_OUTLINE;
        }
        g.fill(r.x(), r.y(), r.right(), r.bottom(), bg);
        g.outline(r.x(), r.y(), r.w(), r.h(), border);

        if (!seat.occupied()) {
            String emptyLbl = isLobby ? "空席#" + (seat.seatIndex() + 1) + " [着席]" : "空席#" + (seat.seatIndex() + 1);
            g.text(
                    font,
                    LoungeCardRenderer.trim(font, emptyLbl, Math.max(10, r.w() - 6)),
                    r.x() + 3,
                    r.y() + Math.max(1, (r.h() - 8) / 2),
                    McUiPalette.TEXT_TITLE,
                    false);
            if (isLobby && !snap.installId().isEmpty()) {
                hitZones.add(new HitZone(r, () -> sendSimpleAction(snap, LifeGameAction.joinSeat(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), seat.seatIndex())), true));
            }
            return;
        }

        // Matte car color swatch
        int swY = r.y() + Math.max(2, (r.h() - 6) / 2);
        g.fill(r.x() + 2, swY, r.x() + 7, swY + 6, carColorArgb(seat.colorKey()));
        g.outline(r.x() + 2, swY, 5, 6, McUiPalette.PANEL_OUTLINE);

        boolean darkRow = seat.forfeited();
        int nameCol = darkRow ? 0xFFE8E4DC : McUiPalette.INK_PRIMARY;
        int worthCol = darkRow ? 0xFFFFDFAA : McUiPalette.INK_AMBER;
        int subCol = darkRow ? 0xFFE8E4DC : McUiPalette.INK_SECONDARY;

        int textX = r.x() + 9;
        int availW = Math.max(12, r.right() - 2 - textX);
        boolean settlementPhase = "SETTLEMENT".equalsIgnoreCase(snap.phase());
        int rank = displayRankForLeftDock(snap.seats(), seat, settlementPhase);
        String rankPrefix = rank > 0 ? rank + "位 " : "";
        String prefix = settlementPhase
                ? (isTurn ? "▶" : "") + rankPrefix
                : (isTurn ? "▶" : rankPrefix);
        String worthStr = formatCompactDollars(seat.netWorth());
        int worthW = font.width(worthStr);

        if (r.h() >= 17) {
            int nameMaxW = Math.max(12, availW - worthW - 2);
            String nameTxt = LoungeCardRenderer.trim(font, prefix + seat.name(), nameMaxW);
            g.text(font, nameTxt, textX, r.y() + 1, nameCol, darkRow);
            g.text(font, worthStr, r.right() - 2 - worthW, r.y() + 1, worthCol, darkRow);

            String jobShort = shortJobLabel(seat.jobLabel(), seat.jobId()) + " ★" + seat.pinCount();
            long coinDelta = "SETTLEMENT".equalsIgnoreCase(snap.phase())
                    ? seat.settledCoinDeltaMinor()
                    : seat.estimatedCoinDeltaMinor();
            String coinStr = snap.effectiveFree() ? "" : formatCoinDelta(coinDelta, false);
            int coinW = coinStr.isEmpty() ? 0 : font.width(coinStr);
            int subMaxW = Math.max(10, availW - (coinW > 0 ? coinW + 2 : 0));
            g.text(font, LoungeCardRenderer.trim(font, jobShort, subMaxW), textX, r.y() + 10, subCol, darkRow);
            if (!coinStr.isEmpty()) {
                int cCol = darkRow
                        ? (coinDelta > 0L ? McUiPalette.DARK_GREEN : (coinDelta < 0L ? 0xFFFFB4A8 : 0xFFE8E4DC))
                        : (coinDelta > 0L ? McUiPalette.INK_GREEN : (coinDelta < 0L ? McUiPalette.INK_RED : McUiPalette.INK_SECONDARY));
                g.text(font, coinStr, r.right() - 2 - coinW, r.y() + 10, cCol, darkRow);
            }
        } else {
            int nameMaxW = Math.max(10, availW - worthW - 2);
            g.text(font, LoungeCardRenderer.trim(font, prefix + seat.name(), nameMaxW),
                    textX, r.y() + Math.max(1, (r.h() - 8) / 2), nameCol, darkRow);
            g.text(font, worthStr, r.right() - 2 - worthW, r.y() + Math.max(1, (r.h() - 8) / 2), worthCol, darkRow);
        }

        hitZones.add(new HitZone(r, () -> {
            inspectedSeatIndex = seat.seatIndex();
            playClick();
        }, true));
        hoverTips.add(new HoverTip(r, buildSeatTooltip(snap, seat)));
    }

    private void renderPrimaryCtaButton(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect r, int mouseX, int mouseY) {
        String phase = snap.phase().trim().toUpperCase(Locale.ROOT);
        boolean hasInst = !snap.installId().isEmpty();
        String label;
        boolean enabled = false;
        int accent = 0;
        Runnable onPress = () -> {};

        if ("LOBBY".equals(phase)) {
            SeatView viewer = viewerSeat(snap);
            if (viewer == null) {
                label = "着席して参加";
                enabled = hasInst;
                accent = 0xFF235C3B;
                onPress = () -> sendSimpleAction(snap, LifeGameAction.joinSeat(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), -1));
            } else if (!viewer.ready()) {
                label = "準備完了にする";
                enabled = hasInst;
                accent = 0xFF235C3B;
                onPress = () -> sendSimpleAction(snap, LifeGameAction.readyToggle(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation()));
            } else if (snap.canStart()) {
                label = "対局開始!";
                enabled = hasInst;
                accent = 0xFF1F6A40;
                onPress = () -> sendSimpleAction(snap, LifeGameAction.startMatch(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation()));
            } else {
                label = "準備解除";
                enabled = hasInst;
                accent = 0xFF5A4634;
                onPress = () -> sendSimpleAction(snap, LifeGameAction.readyToggle(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation()));
            }
        } else if ("SETTLEMENT".equals(phase)) {
            label = "結果確認・閉じる";
            enabled = true;
            accent = 0xFF5A4634;
            onPress = this::onClose;
        } else if (snap.canSpin() && hasInst) {
            label = "回す (Space)";
            enabled = true;
            accent = 0xFF1E6E42;
            onPress = () -> sendSpinAction(snap);
        } else if ("SPINNING".equals(phase)) {
            label = "回転中...";
        } else if ("MOVING".equals(phase)) {
            label = "移動中...";
        } else if (!snap.options().isEmpty() && isViewerCurrentTurn(snap)) {
            label = "選択してください";
        } else {
            label = "他手番待機中";
        }

        LoungeCardRenderer.drawMahoganyButton(
                g, font, r, label, enabled && r.contains(mouseX, mouseY), enabled, enabled && snap.canSpin(), accent);
        if (enabled) {
            hitZones.add(new HitZone(r, onPress, true));
        }
    }

    private void renderRightShelfHeader(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, int mouseX, int mouseY) {
        FullLayout fl = fullLayout;
        List<Rect> tabRects = fl.tabButtons();
        for (int i = 0; i < Math.min(TAB_LABELS.length, tabRects.size()); i++) {
            int idx = i;
            Rect tr = tabRects.get(i);
            boolean selected = activeTab == idx;
            boolean hovered = tr.contains(mouseX, mouseY);
            drawCreativeTab(g, tr, TAB_LABELS[i], selected, hovered);
            hitZones.add(new HitZone(tr, () -> {
                selectTab(idx);
                playClick();
            }, true));
        }

        Rect compactR = fl.compactToggleBtn();
        LoungeCardRenderer.drawMahoganyButton(g, font, compactR, "卓上(V)", compactR.contains(mouseX, mouseY), true, false, 0xFF4A4238);
        hitZones.add(new HitZone(compactR, () -> {
            toggleCompactMode();
            playClick();
        }, true));
        hoverTips.add(new HoverTip(compactR, List.of(
                Component.literal("卓上小型ビューへ切替 [V]").withStyle(ChatFormatting.GOLD),
                Component.literal("画面中央を開放し、3D 卓の車とルーレットを見ながら操作できます").withStyle(ChatFormatting.GRAY))));

        Rect closeR = fl.closeBtn();
        LoungeCardRenderer.drawMahoganyButton(
                g, font, closeR, "×", closeR.contains(mouseX, mouseY), true, false, 0xFF7B2626);
        hitZones.add(new HitZone(closeR, this::onClose, true));
    }

    private void renderContentWell(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            double wheelAngleDeg,
            float wheelProgress,
            long nowMs,
            int mouseX,
            int mouseY) {
        Rect cw = fullLayout.contentWell();
        McGuiChrome.drawInsetWell(g, cw.x(), cw.y(), cw.w(), cw.h(), McUiPalette.WELL_BG);
        if (cw.w() < 12 || cw.h() < 12) {
            return;
        }
        g.enableScissor(cw.x() + 1, cw.y() + 1, cw.right() - 1, cw.bottom() - 1);
        try {
            String phase = snap.phase().trim().toUpperCase(Locale.ROOT);
            switch (activeTab) {
                case 1 -> renderComparisonTab(g, snap, cw, mouseX, mouseY);
                case 2 -> renderCareerAssetTab(g, snap, cw, mouseX, mouseY);
                case 3 -> renderLogTab(g, snap, cw);
                default -> {
                    if ("LOBBY".equals(phase)) {
                        renderLobbySetupPanel(g, snap, cw, mouseX, mouseY);
                    } else if ("SETTLEMENT".equals(phase)) {
                        renderSettlementPanel(g, snap, cw, mouseX, mouseY);
                    } else {
                        renderBoardMapTab(g, snap, cw, wheelAngleDeg, wheelProgress, nowMs, mouseX, mouseY);
                    }
                }
            }
        } finally {
            g.disableScissor();
        }
    }

    private void renderLobbySetupPanel(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect cw, int mouseX, int mouseY) {
        int x = cw.x() + 4;
        int y = cw.y() + 4;
        int w = Math.max(40, cw.w() - 8);
        boolean hasInst = !snap.installId().isEmpty();
        boolean isLong = "LONG_68".equalsIgnoreCase(snap.course());

        // Row 1: Course Selection
        int row1H = 18;
        int halfW = (w - 4) / 2;
        Rect shortR = new Rect(x, y, halfW, row1H);
        Rect longR = new Rect(x + halfW + 4, y, w - halfW - 4, row1H);
        LoungeCardRenderer.drawMahoganyButton(
                g, font, shortR, "ショート 36マス (約5分)", hasInst && shortR.contains(mouseX, mouseY), hasInst, !isLong, 0xFF2B5B3E);
        LoungeCardRenderer.drawMahoganyButton(
                g, font, longR, "ロング 68マス (約15分)", hasInst && longR.contains(mouseX, mouseY), hasInst, isLong, 0xFF2B4B6E);
        if (hasInst) {
            hitZones.add(new HitZone(shortR, () -> sendSimpleAction(snap, LifeGameAction.setCourse(
                    snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                    snap.turnSeq(), (int) closeGuard.generation(), 0)), true));
            hitZones.add(new HitZone(longR, () -> sendSimpleAction(snap, LifeGameAction.setCourse(
                    snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                    snap.turnSeq(), (int) closeGuard.generation(), 1)), true));
        }

        // Row 2: 5 Rate Tier Buttons
        int row2Y = y + row1H + 3;
        int row2H = 18;
        int rGap = 2;
        int rBaseW = (w - rGap * 4) / 5;
        int rx = x;
        for (int t = 0; t < 5; t++) {
            int tier = t;
            int rw = t == 4 ? (x + w - rx) : rBaseW;
            Rect rr = new Rect(rx, row2Y, rw, row2H);
            boolean sel = snap.rateTier() == t;
            String lbl = RATE_SHORT_LABELS[t] + " " + RATE_CAP_LABELS[t];
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, rr, lbl, hasInst && rr.contains(mouseX, mouseY), hasInst, sel, sel ? 0xFF6B4C1E : 0);
            if (hasInst) {
                hitZones.add(new HitZone(rr, () -> sendSimpleAction(snap, LifeGameAction.setRateTier(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), tier)), true));
            }
            rx += rw + rGap;
        }

        // Row 3: 6 Seats & AI Bot Management (2 cols x 3 rows)
        int seatsTop = row2Y + row2H + 4;
        int previewH = Math.min(36, Math.max(24, cw.bottom() - seatsTop - 78));
        int seatsAreaH = Math.max(48, cw.bottom() - 4 - previewH - 4 - seatsTop);
        int colW = (w - 4) / 2;
        int cardH = Math.max(14, (seatsAreaH - 4) / 3);
        List<SeatView> seats = snap.seats();
        for (int i = 0; i < 6; i++) {
            int col = i % 2;
            int row = i / 2;
            int cx = x + col * (colW + 4);
            int cy = seatsTop + row * (cardH + 2);
            Rect sr = new Rect(cx, cy, colW, cardH);
            SeatView seat = i < seats.size() ? seats.get(i) : null;
            renderLobbySeatCard(g, snap, i, seat, sr, hasInst, mouseX, mouseY);
        }

        // Row 4: Mini Parchment Course Preview + Start Action
        int prevY = seatsTop + cardH * 3 + 6;
        int actualPrevH = Math.max(18, cw.bottom() - 4 - prevY);
        Rect prevR = new Rect(x, prevY, w, actualPrevH);
        McGuiChrome.drawParchmentSpeechBox(g, prevR.x(), prevR.y(), prevR.w(), prevR.h(), 0, false, false);
        if (!snap.nodes().isEmpty() && prevR.w() > 60) {
            int mapW = Math.min(96, prevR.w() / 3);
            Rect miniMap = new Rect(prevR.x() + 3, prevR.y() + 3, mapW, prevR.h() - 6);
            drawMiniBoardNodes(g, snap.nodes(), miniMap);
            int infoX = miniMap.right() + 5;
            int infoW = Math.max(20, prevR.right() - 4 - infoX);
            String note = snap.effectiveFree() ? "※1人+AI戦は無料固定（対人2人以上でゼロサム精算）" : "対人レート有効 · 全員準備完了で開始可";
            g.text(font, LoungeCardRenderer.trim(font, note, infoW), infoX, prevR.y() + 4, McUiPalette.PARCHMENT_TEXT, false);
            if (actualPrevH >= 24 && !snap.statusBanner().isBlank()) {
                g.text(font, LoungeCardRenderer.trim(font, snap.statusBanner(), infoW),
                        infoX, prevR.y() + 14, McUiPalette.INK_AMBER, false);
            }
        } else {
            g.text(font, LoungeCardRenderer.trim(font, snap.statusBanner().isBlank() ? "着席してコースとレートを選択してください" : snap.statusBanner(), prevR.w() - 8),
                    prevR.x() + 4, prevR.y() + Math.max(2, (prevR.h() - 8) / 2), McUiPalette.PARCHMENT_TEXT, false);
        }
    }

    private void renderLobbySeatCard(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            int seatIdx,
            SeatView seat,
            Rect sr,
            boolean hasInst,
            int mouseX,
            int mouseY) {
        boolean occupied = seat != null && seat.occupied();
        boolean isViewer = occupied && seat.seatIndex() == snap.viewerSeatIndex();
        McGuiChrome.drawStoneCard(
                g,
                sr.x(),
                sr.y(),
                sr.w(),
                sr.h(),
                sr.contains(mouseX, mouseY),
                false,
                occupied ? carColorArgb(seat.colorKey()) : McUiPalette.ACCENT_NONE);

        if (!occupied) {
            int sitW = Math.min(34, sr.w() / 3);
            int botZoneW = Math.max(0, sr.w() - 8 - sitW);
            int botBtnW = botZoneW >= 54 ? (botZoneW - 4) / 3 : 0;
            Rect sitR = new Rect(sr.x() + 4, sr.y() + 2, sitW, sr.h() - 4);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, sitR, "着席", hasInst && sitR.contains(mouseX, mouseY), hasInst, false, 0xFF235C3B);
            if (hasInst) {
                hitZones.add(new HitZone(sitR, () -> sendSimpleAction(snap, LifeGameAction.joinSeat(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), seatIdx)), true));
            }
            if (botBtnW >= 16) {
                int bx = sitR.right() + 2;
                for (int p = 0; p < 3; p++) {
                    int pers = p;
                    int bw = p == 2 ? (sr.right() - 2 - bx) : botBtnW;
                    Rect br = new Rect(bx, sr.y() + 2, bw, sr.h() - 4);
                    LoungeCardRenderer.drawMahoganyButton(
                            g, font, br, "+" + BOT_PERSONALITY_SHORT[p], hasInst && br.contains(mouseX, mouseY), hasInst, false, 0xFF4A3D30);
                    if (hasInst) {
                        hitZones.add(new HitZone(br, () -> sendSimpleAction(snap, LifeGameAction.addBot(
                                snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                                snap.turnSeq(), (int) closeGuard.generation(), pers)), true));
                    }
                    bx += bw + 1;
                }
            }
            return;
        }

        int btnW = Math.min(38, sr.w() / 3);
        int textW = Math.max(12, sr.w() - btnW - 10);
        String tag = seat.bot() ? "[AI]" : (seat.ready() ? "[OK]" : "[待]");
        g.text(font, LoungeCardRenderer.trim(font, tag + seat.name(), textW),
                sr.x() + 6, sr.y() + Math.max(2, (sr.h() - 8) / 2), McUiPalette.INK_PRIMARY, false);

        Rect actR = new Rect(sr.right() - 2 - btnW, sr.y() + 2, btnW, sr.h() - 4);
        if (seat.bot()) {
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, actR, "削除", hasInst && actR.contains(mouseX, mouseY), hasInst, false, 0xFF7B2626);
            if (hasInst) {
                hitZones.add(new HitZone(actR, () -> sendSimpleAction(snap, LifeGameAction.removeBot(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), seat.seatIndex())), true));
            }
        } else if (isViewer) {
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, actR, "退席", hasInst && actR.contains(mouseX, mouseY), hasInst, false, 0xFF7B2626);
            if (hasInst) {
                hitZones.add(new HitZone(actR, () -> sendSimpleAction(snap, LifeGameAction.leaveSeat(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation())), true));
            }
        } else {
            String rTxt = seat.ready() ? "準備済" : "待機中";
            g.text(font, rTxt, actR.x() + 2, sr.y() + Math.max(2, (sr.h() - 8) / 2),
                    seat.ready() ? McUiPalette.INK_GREEN : McUiPalette.INK_SECONDARY, false);
        }
    }

    private void renderBoardMapTab(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            Rect cw,
            double wheelAngleDeg,
            float wheelProgress,
            long nowMs,
            int mouseX,
            int mouseY) {
        Rect mapR = new Rect(cw.x() + 2, cw.y() + 2, cw.w() - 4, cw.h() - 4);
        McGuiChrome.drawParchmentSpeechBox(g, mapR.x(), mapR.y(), mapR.w(), mapR.h(), 0, false, false);

        // Top info strip on parchment map
        int headerH = 16;
        Rect camBtn = new Rect(mapR.right() - 68, mapR.y() + 2, 65, 13);
        drawStoneButton(g, camBtn, followTurnCamera ? "追従(M)" : "全体(M)",
                camBtn.contains(mouseX, mouseY), true,
                followTurnCamera ? McUiPalette.TAB_ACTIVE_GOLD : McUiPalette.ACCENT_NONE);
        hitZones.add(new HitZone(camBtn, () -> {
            toggleFollowTurnCamera();
            playClick();
        }, true));
        hoverTips.add(new HoverTip(camBtn, List.of(
                Component.literal("カメラ切替 [M]").withStyle(ChatFormatting.GOLD),
                Component.literal("全体俯瞰 ↔ 手番プレイヤー周辺ズーム").withStyle(ChatFormatting.GRAY))));

        String summary = snap.lastEventSummary().isBlank() ? snap.statusBanner() : snap.lastEventSummary();
        if (summary.isBlank()) {
            summary = phaseLabelJp(snap.phase());
        }
        String phaseU = snap.phase() == null ? "" : snap.phase().trim().toUpperCase(Locale.ROOT);
        boolean choicePhase = !snap.options().isEmpty()
                && ("BRANCH_CHOICE".equals(phaseU) || "CAREER_CHOICE".equals(phaseU)
                        || "OPTION_CHOICE".equals(phaseU) || "PARTY_MINIGAME".equals(phaseU));
        if (choicePhase) {
            String nodeLabel = "";
            SeatView curSeatForSummary = currentTurnSeat(snap);
            if (curSeatForSummary != null && curSeatForSummary.nodeId() != null && snap.nodes() != null) {
                for (NodeView n : snap.nodes()) {
                    if (curSeatForSummary.nodeId().equals(n.id())) {
                        nodeLabel = n.label() == null ? "" : n.label();
                        break;
                    }
                }
            }
            summary = nodeLabel.isBlank()
                    ? phaseLabelJp(snap.phase())
                    : phaseLabelJp(snap.phase()) + ": " + nodeLabel;
        }
        String deltaTag = !choicePhase && snap.lastEventCashDelta() != 0L
                ? " (" + formatSignedBoardDollars(snap.lastEventCashDelta()) + ")"
                : "";
        int summaryMaxW = Math.max(20, camBtn.x() - mapR.x() - 8);
        g.text(
                font,
                LoungeCardRenderer.trim(font, summary + deltaTag, summaryMaxW),
                mapR.x() + 4,
                mapR.y() + 4,
                McUiPalette.PARCHMENT_TEXT,
                false);
        g.fill(mapR.x() + 3, mapR.y() + headerH, mapR.right() - 3, mapR.y() + headerH + 1, McUiPalette.PARCHMENT_SHADOW);

        Rect plot = new Rect(mapR.x() + 6, mapR.y() + headerH + 4, Math.max(20, mapR.w() - 12), Math.max(20, mapR.h() - headerH - 8));
        List<NodeView> nodes = snap.nodes();
        if (nodes.isEmpty()) {
            g.text(font, "盤面データ受信中...", plot.x() + 8, plot.y() + 8, McUiPalette.PARCHMENT_TEXT, false);
            return;
        }

        // Camera transform (overview vs follow-turn zoom)
        double zoom = 1.0;
        double focusU = 0.5;
        double focusV = 0.5;
        SeatView curSeat = currentTurnSeat(snap);
        Map<String, NodeView> byId = new HashMap<>(nodes.size() * 2);
        for (NodeView n : nodes) {
            byId.put(n.id(), n);
        }
        if (followTurnCamera && curSeat != null && byId.containsKey(curSeat.nodeId())) {
            NodeView curNode = byId.get(curSeat.nodeId());
            zoom = 1.85;
            focusU = curNode.u();
            focusV = curNode.v();
        }

        Map<String, int[]> screenPos = new HashMap<>(nodes.size() * 2);
        for (NodeView n : nodes) {
            double nu = 0.5 + (n.u() - focusU) * zoom;
            double nv = 0.5 + (n.v() - focusV) * zoom;
            int sx = plot.x() + (int) Math.round(nu * plot.w());
            int sy = plot.y() + (int) Math.round(nv * plot.h());
            screenPos.put(n.id(), new int[] {sx, sy});
        }

        Set<String> movedSet = new HashSet<>(snap.movedPathNodeIds());
        Set<String> reachable = (curSeat != null && !curSeat.finished() && !curSeat.forfeited())
                ? LifeGameLayoutMath.computeReachableNodeIds(nodes, curSeat.nodeId(), 1, 10)
                : Set.of();

        boolean spinOverlayActive = "SPINNING".equalsIgnoreCase(snap.phase());
        boolean multiOptionOverlayActive = !spinOverlayActive
                && !snap.options().isEmpty()
                && (snap.options().size() > 3 || "CAREER_CHOICE".equalsIgnoreCase(snap.phase()));
        boolean boardHoverAllowed = !spinOverlayActive && !multiOptionOverlayActive && plot.contains(mouseX, mouseY);

        NodeView hoveredNode = null;
        g.enableScissor(plot.x(), plot.y(), plot.right(), plot.bottom());
        try {
            // Subtle parchment map grid
            for (int gx = plot.x() + plot.w() / 4; gx < plot.right(); gx += Math.max(24, plot.w() / 4)) {
                g.fill(gx, plot.y(), gx + 1, plot.bottom(), 0x44B5A78A);
            }
            for (int gy = plot.y() + plot.h() / 3; gy < plot.bottom(); gy += Math.max(24, plot.h() / 3)) {
                g.fill(plot.x(), gy, plot.right(), gy + 1, 0x44B5A78A);
            }

            // Draw edges with direction chevrons
            for (NodeView n : nodes) {
                int[] p0 = screenPos.get(n.id());
                if (p0 == null) {
                    continue;
                }
                for (String nextId : n.nextIds()) {
                    int[] p1 = screenPos.get(nextId);
                    if (p1 == null) {
                        continue;
                    }
                    boolean isTrail = movedSet.contains(n.id()) && movedSet.contains(nextId);
                    int lineCol = isTrail ? 0xFFC98A1B : 0xFF7D6E59;
                    drawPixelLine(g, p0[0], p0[1], p1[0], p1[1], lineCol);
                    drawDirectionDot(g, p0[0], p0[1], p1[0], p1[1], isTrail ? 0xFFE0A838 : 0xFF4A3E30);
                }
            }

            // Draw node squares & hover tooltips
            double pulse = FovClientSettings.reduceMotion() ? 0.5 : (0.5 + 0.5 * Math.sin(nowMs / 240.0));
            for (NodeView n : nodes) {
                int[] p = screenPos.get(n.id());
                if (p == null) {
                    continue;
                }
                boolean isSpecial = "GOAL".equalsIgnoreCase(n.kind()) || "START".equalsIgnoreCase(n.kind())
                        || "BRANCH_STOP".equalsIgnoreCase(n.kind()) || "JOB_STOP".equalsIgnoreCase(n.kind())
                        || "MARRIAGE_STOP".equalsIgnoreCase(n.kind());
                int half = isSpecial ? 5 : 4;
                Rect nr = new Rect(p[0] - half, p[1] - half, half * 2 + 1, half * 2 + 1);
                if (!nr.intersects(plot)) {
                    continue;
                }
                boolean isReachable = reachable.contains(n.id());
                boolean isMoved = movedSet.contains(n.id());
                boolean isHov = boardHoverAllowed && nr.contains(mouseX, mouseY);
                if (isHov) {
                    hoveredNode = n;
                }
                if (isReachable) {
                    int ringCol = pulse > 0.5 ? McUiPalette.CREATIVE_TAB_GOLD : 0xFFC4871D;
                    g.outline(nr.x() - 1, nr.y() - 1, nr.w() + 2, nr.h() + 2, ringCol);
                } else if (isMoved) {
                    g.outline(nr.x() - 1, nr.y() - 1, nr.w() + 2, nr.h() + 2, 0xFF9C7228);
                }
                g.fill(nr.x(), nr.y(), nr.right(), nr.bottom(), nodeKindColorArgb(n.kind()));
                g.outline(nr.x(), nr.y(), nr.w(), nr.h(), isHov ? McUiPalette.PANEL_BEVEL_LIGHT : 0xFF3A3126);
            }

            // Draw 6-color car tokens on board
            Map<String, Integer> nodeOccupantCount = new HashMap<>();
            for (SeatView seat : snap.seats()) {
                if (!seat.occupied() || seat.forfeited()) {
                    continue;
                }
                int[] base = screenPos.get(seat.nodeId());
                if (base == null) {
                    continue;
                }
                int idxOnNode = nodeOccupantCount.merge(seat.nodeId(), 1, Integer::sum) - 1;
                int ox = ((idxOnNode % 3) - 1) * 5;
                int oy = (idxOnNode / 3) * 5 - (idxOnNode > 0 ? 2 : 0);
                int cx = base[0] + ox;
                int cy = base[1] + oy;
                boolean isTurn = seat.seatIndex() == snap.currentSeatIndex();
                drawCarToken(g, cx, cy, carColorArgb(seat.colorKey()), seat.pinCount(), isTurn);
            }
        } finally {
            g.disableScissor();
        }

        if (hoveredNode != null) {
            List<Component> tip = buildNodeTooltip(snap, hoveredNode, reachable.contains(hoveredNode.id()));
            hoverTips.add(new HoverTip(new Rect(mouseX - 2, mouseY - 2, 5, 5), tip));
        }

        // Spinning wheel pop overlay during SPINNING
        if (spinOverlayActive) {
            int wr = Math.max(22, Math.min(44, Math.min(plot.w(), plot.h()) / 2 - 12));
            int wcx = mapR.x() + mapR.w() / 2;
            int wcy = mapR.y() + mapR.h() / 2;
            int boxSize = wr * 2 + 18;
            Rect popR = new Rect(wcx - boxSize / 2, wcy - boxSize / 2, boxSize, boxSize + 14);
            g.fill(popR.x(), popR.y(), popR.right(), popR.bottom(), 0xDC1B1612);
            g.outline(popR.x(), popR.y(), popR.w(), popR.h(), LoungeCardRenderer.BRASS_TRIM);
            drawTenSectorWheel(g, wcx, wcy - 2, wr, wheelAngleDeg, snap.revealedRoll(), true);
            String spinMsg = snap.revealedRoll() > 0
                    ? "出目: " + snap.revealedRoll()
                    : "ルーレット回転中...";
            g.centeredText(font, spinMsg, wcx, popR.bottom() - 12, McUiPalette.DARK_GOLD);
        } else if (multiOptionOverlayActive) {
            renderMultiOptionOverlay(g, snap, mapR, mouseX, mouseY);
        }
    }

    private void renderMultiOptionOverlay(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect mapR, int mouseX, int mouseY) {
        int pad = 6;
        Rect modal = new Rect(mapR.x() + pad, mapR.y() + 18, Math.max(80, mapR.w() - pad * 2), Math.max(60, mapR.h() - 24));
        McGuiChrome.drawParchmentSpeechBox(g, modal.x(), modal.y(), modal.w(), modal.h(), 0, true, false);
        boolean canAct = isViewerCurrentTurn(snap) && !snap.installId().isEmpty();
        String hdr = "CAREER_CHOICE".equalsIgnoreCase(snap.phase())
                ? "就職・転職先を選択 [1-" + Math.min(9, snap.options().size()) + "]"
                : "選択肢を選んでください";
        g.text(font, hdr, modal.x() + 6, modal.y() + 4, McUiPalette.INK_AMBER, false);

        List<OptionView> opts = snap.options();
        int cols = 2;
        int rows = Math.max(1, (opts.size() + 1) / 2);
        int gridTop = modal.y() + 16;
        int gap = 3;
        int cellW = Math.max(30, (modal.w() - 12 - gap) / cols);
        int cellH = Math.max(14, (modal.bottom() - 4 - gridTop - gap * Math.max(0, rows - 1)) / rows);
        for (int i = 0; i < opts.size(); i++) {
            OptionView opt = opts.get(i);
            int col = i % cols;
            int row = i / cols;
            Rect cr = new Rect(modal.x() + 6 + col * (cellW + gap), gridTop + row * (cellH + gap), cellW, cellH);
            if (cr.bottom() > modal.bottom() - 2) {
                break;
            }
            boolean enabled = canAct && opt.enabled();
            boolean hov = enabled && cr.contains(mouseX, mouseY);
            McGuiChrome.drawStoneCard(g, cr.x(), cr.y(), cr.w(), cr.h(), hov, !enabled, McUiPalette.CREATIVE_TAB_GOLD);
            String title = (i + 1) + ". " + opt.title();
            g.text(font, LoungeCardRenderer.trim(font, title, cr.w() - 8),
                    cr.x() + 4, cr.y() + Math.max(2, (cr.h() - 8) / 2),
                    enabled ? McUiPalette.INK_PRIMARY : McUiPalette.DISABLED_BTN_TEXT, false);
            if (enabled) {
                hitZones.add(new HitZone(cr, () -> sendOptionChoice(snap, opt), true));
            }
            List<Component> tip = new ArrayList<>();
            tip.add(Component.literal(opt.title()).withStyle(ChatFormatting.GOLD));
            if (!opt.subtitle().isBlank()) {
                tip.add(Component.literal(opt.subtitle()).withStyle(ChatFormatting.GRAY));
            }
            if (opt.costOrReward() != 0L) {
                tip.add(Component.literal("収支: " + formatSignedBoardDollars(opt.costOrReward()))
                        .withStyle(opt.costOrReward() > 0L ? ChatFormatting.GREEN : ChatFormatting.RED));
            }
            hoverTips.add(new HoverTip(cr, tip));
        }
    }

    private void renderSettlementPanel(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect cw, int mouseX, int mouseY) {
        Rect card = new Rect(cw.x() + 3, cw.y() + 3, cw.w() - 6, cw.h() - 6);
        McGuiChrome.drawParchmentSpeechBox(g, card.x(), card.y(), card.w(), card.h(), 0, true, false);

        int x = card.x() + 6;
        int y = card.y() + 5;
        int w = Math.max(40, card.w() - 12);
        g.text(font, "最終決算結果 (" + ("LONG_68".equalsIgnoreCase(snap.course()) ? "ロング68" : "ショート36") + ")",
                x, y, McUiPalette.INK_AMBER, false);
        String rateNote = snap.effectiveFree() ? "無料卓（コイン移動なし）" : "ゼロサム精算完了: " + rateTierLabel(snap.rateTier(), false);
        int rateW = font.width(rateNote);
        if (rateW + 100 < w) {
            g.text(font, rateNote, x + w - rateW, y, McUiPalette.INK_SECONDARY, false);
        }
        y += 12;
        g.fill(x, y, x + w, y + 1, McUiPalette.PARCHMENT_BORDER);
        y += 3;

        // Column header (card.w()-ratio based so 320x200 has zero right-edge overflow)
        int[] cols = settlementColumnOffsets(card.w(), w);
        int colRank = x + cols[0];
        int colName = x + cols[1];
        int colCash = x + cols[2];
        int colPins = x + cols[3];
        int colAsset = x + cols[4];
        int colWorth = x + cols[5];
        int colCoin = x + cols[6];
        g.text(font, LoungeCardRenderer.trim(font, "順位", Math.max(8, colName - colRank - 2)), colRank, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, LoungeCardRenderer.trim(font, "プレイヤー", Math.max(8, colCash - colName - 2)), colName, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, LoungeCardRenderer.trim(font, "現金", Math.max(8, colPins - colCash - 2)), colCash, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, LoungeCardRenderer.trim(font, "ピン", Math.max(8, colAsset - colPins - 2)), colPins, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, LoungeCardRenderer.trim(font, "査定/手形", Math.max(8, colWorth - colAsset - 2)), colAsset, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, LoungeCardRenderer.trim(font, "総資産", Math.max(8, colCoin - colWorth - 2)), colWorth, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, LoungeCardRenderer.trim(font, "コイン", Math.max(8, x + w - colCoin)), colCoin, y, McUiPalette.INK_SECONDARY, false);
        y += 11;

        List<SeatView> ranked = sortedSeatsForRanking(snap.seats());
        int rowH = Math.max(14, (card.bottom() - 6 - y) / Math.max(1, ranked.size()));
        for (int i = 0; i < ranked.size(); i++) {
            SeatView seat = ranked.get(i);
            Rect rr = new Rect(x, y + i * rowH, w, rowH - 2);
            if (rr.bottom() > card.bottom() - 3) {
                break;
            }
            boolean isViewer = seat.seatIndex() == snap.viewerSeatIndex();
            g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), isViewer ? 0xFFE3D6B8 : 0xFFF4EFE1);
            g.outline(rr.x(), rr.y(), rr.w(), rr.h(), isViewer ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.PARCHMENT_BORDER);
            int ty = rr.y() + Math.max(1, (rr.h() - 8) / 2);
            String rankStr = seat.forfeited() ? "棄権" : (i + 1) + "位";
            g.text(font, LoungeCardRenderer.trim(font, rankStr, Math.max(8, colName - colRank - 3)),
                    colRank + 2, ty, i == 0 && !seat.forfeited() ? McUiPalette.INK_AMBER : McUiPalette.INK_PRIMARY, false);
            g.fill(colName, ty + 1, colName + 5, ty + 6, carColorArgb(seat.colorKey()));
            g.text(font, LoungeCardRenderer.trim(font, seat.name(), Math.max(8, colCash - colName - 8)),
                    colName + 7, ty, McUiPalette.INK_PRIMARY, false);
            g.text(font, LoungeCardRenderer.trim(font, formatCompactDollars(seat.cash()), Math.max(8, colPins - colCash - 3)),
                    colCash, ty, McUiPalette.INK_PRIMARY, false);
            g.text(font, LoungeCardRenderer.trim(font, seat.pinCount() + "本", Math.max(8, colAsset - colPins - 3)),
                    colPins, ty, McUiPalette.INK_BLUE, false);
            long assetNetNotes = seat.assetsValue() - (seat.promissoryNotes() * NOTE_REPAYMENT_DOLLARS);
            g.text(font, LoungeCardRenderer.trim(font, formatCompactDollars(assetNetNotes), Math.max(8, colWorth - colAsset - 3)),
                    colAsset, ty, assetNetNotes >= 0L ? McUiPalette.INK_GREEN : McUiPalette.INK_RED, false);
            g.text(font, LoungeCardRenderer.trim(font, formatCompactDollars(seat.netWorth()), Math.max(8, colCoin - colWorth - 3)),
                    colWorth, ty, McUiPalette.INK_AMBER, false);
            String cTxt = formatCoinDelta(seat.settledCoinDeltaMinor(), snap.effectiveFree());
            int cCol = seat.settledCoinDeltaMinor() > 0L ? McUiPalette.INK_GREEN
                    : (seat.settledCoinDeltaMinor() < 0L ? McUiPalette.INK_RED : McUiPalette.INK_SECONDARY);
            g.text(font, LoungeCardRenderer.trim(font, cTxt, Math.max(8, rr.right() - colCoin - 2)), colCoin, ty, cCol, false);

            hoverTips.add(new HoverTip(rr, buildSettlementTooltip(snap, seat, i + 1)));
        }
    }

    private void renderComparisonTab(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect cw, int mouseX, int mouseY) {
        Rect card = new Rect(cw.x() + 3, cw.y() + 3, cw.w() - 6, cw.h() - 6);
        McGuiChrome.drawParchmentSpeechBox(g, card.x(), card.y(), card.w(), card.h(), 0, false, false);
        int x = card.x() + 5;
        int y = card.y() + 5;
        int w = Math.max(40, card.w() - 10);

        int cName = x;
        int cJob = x + w * 26 / 100;
        int cCash = x + w * 43 / 100;
        int cNote = x + w * 56 / 100;
        int cPin = x + w * 66 / 100;
        int cAsset = x + w * 76 / 100;
        int cWorth = x + w * 88 / 100;

        g.text(font, "プレイヤー", cName, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, "職・階", cJob, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, "現金", cCash, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, "手形", cNote, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, "ピン", cPin, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, "資産", cAsset, y, McUiPalette.INK_SECONDARY, false);
        g.text(font, "総資産", cWorth, y, McUiPalette.INK_SECONDARY, false);
        y += 11;
        g.fill(x, y, x + w, y + 1, McUiPalette.PARCHMENT_BORDER);
        y += 3;

        List<SeatView> occupied = new ArrayList<>();
        for (SeatView s : snap.seats()) {
            if (s.occupied()) {
                occupied.add(s);
            }
        }
        if (occupied.isEmpty()) {
            g.text(font, "参加者がまだいません", x, y + 4, McUiPalette.INK_SECONDARY, false);
            return;
        }
        int rowH = Math.max(15, Math.min(26, (card.bottom() - 6 - y) / occupied.size()));
        for (int i = 0; i < occupied.size(); i++) {
            SeatView s = occupied.get(i);
            Rect rr = new Rect(x, y + i * rowH, w, rowH - 2);
            boolean isTurn = s.seatIndex() == snap.currentSeatIndex();
            g.fill(rr.x(), rr.y(), rr.right(), rr.bottom(), isTurn ? 0xFFE5D8BA : 0xFFF6F1E2);
            g.outline(rr.x(), rr.y(), rr.w(), rr.h(), isTurn ? McUiPalette.CREATIVE_TAB_GOLD : McUiPalette.PARCHMENT_BORDER);
            int ty = rr.y() + Math.max(1, (rr.h() - 8) / 2);
            g.fill(cName + 2, ty + 1, cName + 7, ty + 6, carColorArgb(s.colorKey()));
            g.text(font, LoungeCardRenderer.trim(font, s.name(), Math.max(10, cJob - cName - 11)),
                    cName + 9, ty, McUiPalette.INK_PRIMARY, false);
            String jobTxt = shortJobLabel(s.jobLabel(), s.jobId()) + (s.jobRank().isEmpty() ? "" : "·" + s.jobRank());
            g.text(font, LoungeCardRenderer.trim(font, jobTxt, Math.max(10, cCash - cJob - 3)),
                    cJob, ty, McUiPalette.INK_BLUE, false);
            g.text(font, LoungeCardRenderer.trim(font, formatCompactDollars(s.cash()), Math.max(10, cNote - cCash - 3)),
                    cCash, ty, McUiPalette.INK_PRIMARY, false);
            g.text(font, LoungeCardRenderer.trim(font, s.promissoryNotes() + "枚", Math.max(8, cPin - cNote - 2)), cNote, ty,
                    s.promissoryNotes() > 0 ? McUiPalette.INK_RED : McUiPalette.INK_SECONDARY, false);
            String pinInfo = s.pinCount() + "本";
            g.text(font, LoungeCardRenderer.trim(font, pinInfo, Math.max(10, cAsset - cPin - 2)),
                    cPin, ty, McUiPalette.INK_PRIMARY, false);
            g.text(font, LoungeCardRenderer.trim(font, formatCompactDollars(s.assetsValue()), Math.max(10, cWorth - cAsset - 3)),
                    cAsset, ty, McUiPalette.INK_GREEN, false);
            g.text(font, LoungeCardRenderer.trim(font, formatCompactDollars(s.netWorth()), Math.max(10, rr.right() - cWorth - 2)),
                    cWorth, ty, McUiPalette.INK_AMBER, false);

            hoverTips.add(new HoverTip(rr, buildSeatTooltip(snap, s)));
        }
    }

    private void renderCareerAssetTab(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect cw, int mouseX, int mouseY) {
        List<SeatView> occupied = new ArrayList<>();
        for (SeatView s : snap.seats()) {
            if (s.occupied()) {
                occupied.add(s);
            }
        }
        if (occupied.isEmpty()) {
            g.text(font, "表示できる座席データがありません", cw.x() + 8, cw.y() + 10, McUiPalette.DARK_TEXT_PRIMARY, true);
            return;
        }
        SeatView target = null;
        for (SeatView s : occupied) {
            if (s.seatIndex() == inspectedSeatIndex) {
                target = s;
                break;
            }
        }
        if (target == null) {
            target = viewerSeat(snap) != null ? viewerSeat(snap) : occupied.get(0);
        }

        int x = cw.x() + 4;
        int y = cw.y() + 4;
        int w = Math.max(40, cw.w() - 8);
        int chipGap = 2;
        int chipW = Math.max(24, (w - chipGap * Math.max(0, occupied.size() - 1)) / occupied.size());
        for (int i = 0; i < occupied.size(); i++) {
            SeatView s = occupied.get(i);
            Rect sr = new Rect(x + i * (chipW + chipGap), y, chipW, 15);
            boolean active = s.seatIndex() == target.seatIndex();
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, sr, carColorNameJp(s.colorKey()) + " " + s.name(), sr.contains(mouseX, mouseY), true, active, 0);
            hitZones.add(new HitZone(sr, () -> {
                inspectedSeatIndex = s.seatIndex();
                playClick();
            }, true));
        }

        Rect body = new Rect(x, y + 18, w, Math.max(40, cw.bottom() - 4 - (y + 18)));
        McGuiChrome.drawParchmentSpeechBox(g, body.x(), body.y(), body.w(), body.h(), 0, false, false);
        int bx = body.x() + 6;
        int by = body.y() + 5;
        int bw = Math.max(40, body.w() - 12);

        String jobTitle = (target.jobLabel().isBlank() ? "フリーター" : target.jobLabel())
                + (target.jobRank().isBlank() ? "" : " [" + target.jobRank() + "]");
        g.text(font, LoungeCardRenderer.trim(font, "職業: " + jobTitle, bw), bx, by, McUiPalette.INK_AMBER, false);
        by += 12;
        for (String line : wrapText(jobAbilityDescription(target.jobId()), bw)) {
            if (by + 9 > body.bottom() - 40) break;
            g.text(font, line, bx, by, McUiPalette.INK_PRIMARY, false);
            by += 10;
        }
        by += 4;
        g.fill(bx, by, bx + bw, by + 1, McUiPalette.PARCHMENT_BORDER);
        by += 4;

        g.text(font, LoungeCardRenderer.trim(font, "現金: " + formatBoardDollars(target.cash())
                + "   手形: " + target.promissoryNotes() + "枚 (-$"
                + NumberFormat.getIntegerInstance(Locale.US).format(target.promissoryNotes() * NOTE_REPAYMENT_DOLLARS) + ")", bw),
                bx, by, McUiPalette.INK_PRIMARY, false);
        by += 11;
        String petsStr = target.petNames().isEmpty() ? "なし" : String.join(", ", target.petNames());
        g.text(font, LoungeCardRenderer.trim(font, "ピン: " + target.pinCount() + "/6本 (パートナー:" + (target.hasPartner() ? "あり" : "なし")
                + " 子:" + target.childrenCount() + "人 ペット:" + petsStr + ")", bw),
                bx, by, McUiPalette.INK_BLUE, false);
        by += 11;
        g.text(font, LoungeCardRenderer.trim(font, "物件/遺物査定: " + formatBoardDollars(target.assetsValue())
                + "   現在総資産: " + formatBoardDollars(target.netWorth()), bw),
                bx, by, McUiPalette.INK_GREEN, false);
    }

    private void renderLogTab(GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect cw) {
        Rect box = new Rect(cw.x() + 3, cw.y() + 3, cw.w() - 6, cw.h() - 6);
        McGuiChrome.drawDarkCounter(g, box.x(), box.y(), box.w(), box.h());
        int x = box.x() + 5;
        int y = box.y() + 5;
        int w = Math.max(20, box.w() - 10);
        g.text(font, "進行ログ (最新12件)", x, y, McUiPalette.DARK_GOLD, true);
        y += 12;
        List<String> logs = snap.logs();
        if (logs.isEmpty()) {
            g.text(font, "まだログはありません", x, y + 4, McUiPalette.DARK_TEXT_MUTED, true);
            return;
        }
        for (int i = logs.size() - 1; i >= 0; i--) {
            String entry = logs.get(i);
            for (String line : wrapText(entry, w)) {
                if (y + 10 > box.bottom() - 3) {
                    return;
                }
                int col = i == logs.size() - 1 ? McUiPalette.DARK_YELLOW : McUiPalette.DARK_TEXT_PRIMARY;
                g.text(font, line, x, y, col, true);
                y += 11;
            }
        }
    }

    private void renderActionBar(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, long nowMs, int mouseX, int mouseY) {
        FullLayout fl = fullLayout;
        Rect ab = fl.actionBar();
        McGuiChrome.drawInsetWell(g, ab.x(), ab.y(), ab.w(), ab.h(), McUiPalette.WELL_BG);

        // 1. Timer Bar
        Rect tb = fl.timerBar();
        boolean lobbyPhase = "LOBBY".equalsIgnoreCase(snap.phase());
        boolean settlementPhase = "SETTLEMENT".equalsIgnoreCase(snap.phase());
        boolean activeMatch = !lobbyPhase && !settlementPhase;
        int totalHumans = 0;
        int readyHumans = 0;
        for (SeatView s : snap.seats()) {
            if (s != null && s.occupied() && !s.bot()) {
                totalHumans++;
                if (s.ready()) {
                    readyHumans++;
                }
            }
        }
        float ratio;
        int barCol;
        if (lobbyPhase) {
            ratio = totalHumans == 0 ? 0.0f : readyHumans / (float) totalHumans;
            barCol = (totalHumans > 0 && readyHumans == totalHumans && snap.canStart())
                    ? McUiPalette.BAR_GOOD : McUiPalette.BAR_MID;
        } else if (settlementPhase) {
            ratio = 1.0f;
            barCol = McUiPalette.BAR_GOOD;
        } else {
            ratio = Math.max(0.0f, Math.min(1.0f, snap.turnSecondsRemaining() / (float) Math.max(1, turnMaxSeconds)));
            barCol = snap.turnSecondsRemaining() <= 5 ? McUiPalette.BAR_LOW
                    : (snap.turnSecondsRemaining() <= 10 ? McUiPalette.BAR_MID : McUiPalette.BAR_GOOD);
        }
        McGuiChrome.drawProgressBar(g, tb.x(), tb.y(), tb.w(), tb.h(), ratio, barCol);

        // 2. Choice Area (options / High-Low / Forfeit)
        Rect ca = fl.choiceArea();
        boolean hasInst = !snap.installId().isEmpty();
        if (!snap.options().isEmpty() && snap.options().size() <= 3 && !"CAREER_CHOICE".equalsIgnoreCase(snap.phase())) {
            boolean canAct = isViewerCurrentTurn(snap) && hasInst;
            List<OptionView> opts = snap.options();
            List<Rect> btns = fl.choiceButtons(opts.size());
            for (int i = 0; i < Math.min(opts.size(), btns.size()); i++) {
                OptionView opt = opts.get(i);
                Rect br = btns.get(i);
                boolean enabled = canAct && opt.enabled();
                String lbl = "[" + (i + 1) + "] " + opt.title();
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, br, lbl, enabled && br.contains(mouseX, mouseY), enabled, enabled, 0xFF28553C);
                if (enabled) {
                    hitZones.add(new HitZone(br, () -> sendOptionChoice(snap, opt), true));
                }
                List<Component> tip = new ArrayList<>();
                tip.add(Component.literal(opt.title()).withStyle(ChatFormatting.GOLD));
                if (!opt.subtitle().isBlank()) {
                    tip.add(Component.literal(opt.subtitle()).withStyle(ChatFormatting.GRAY));
                }
                hoverTips.add(new HoverTip(br, tip));
            }
        } else if (snap.canPredictHighLow() && hasInst) {
            List<Rect> btns = fl.choiceButtons(2);
            Rect highR = btns.get(0);
            Rect lowR = btns.get(1);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, highR, "High (6-10) [H]", highR.contains(mouseX, mouseY), true, true, 0xFF7B3B1E);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, lowR, "Low (1-5) [L]", lowR.contains(mouseX, mouseY), true, true, 0xFF1F4D78);
            hitZones.add(new HitZone(highR, () -> sendGoalPredict(snap, true), true));
            hitZones.add(new HitZone(lowR, () -> sendGoalPredict(snap, false), true));
        } else if (shouldShowReturnToMapForChoice(activeTab, snap)) {
            boolean showForfeit = snap.viewerInConfirmedMatch() && activeMatch && hasInst;
            int btnW = showForfeit ? Math.max(50, ca.w() - 62) : ca.w();
            Rect goMapR = new Rect(ca.x(), ca.y() + 1, btnW, Math.max(10, ca.h() - 2));
            boolean myChoice = isViewerCurrentTurn(snap);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, goMapR, "マップタブへ戻って選択",
                    goMapR.contains(mouseX, mouseY), true, myChoice, 0xFF6B4C1E);
            hitZones.add(new HitZone(goMapR, () -> {
                selectTab(0);
                playClick();
            }, true));
            hoverTips.add(new HoverTip(goMapR, List.of(
                    Component.literal("マップタブへ戻って選択").withStyle(ChatFormatting.GOLD),
                    Component.literal("盤面マップタブに " + snap.options().size() + " 件の選択肢が表示されています").withStyle(ChatFormatting.GRAY))));
            if (showForfeit) {
                renderForfeitButton(g, snap, ca, nowMs, mouseX, mouseY);
            }
        } else if (snap.viewerInConfirmedMatch() && activeMatch && hasInst) {
            int statusW = Math.max(40, ca.w() - 62);
            String msg = !snap.options().isEmpty()
                    ? "上のパネルから選択 [1-" + Math.min(9, snap.options().size()) + "]"
                    : (activeMatch ? "残り " + snap.turnSecondsRemaining() + "秒 · " + phaseLabelJp(snap.phase()) : snap.statusBanner());
            Rect pill = new Rect(ca.x(), ca.y() + 1, statusW, Math.max(10, ca.h() - 2));
            g.fill(pill.x(), pill.y(), pill.right(), pill.bottom(), 0xFF23211E);
            g.outline(pill.x(), pill.y(), pill.w(), pill.h(), 0xFF141210);
            g.text(font, LoungeCardRenderer.trim(font, msg, Math.max(20, statusW - 6)),
                    ca.x() + 3, ca.y() + Math.max(1, (ca.h() - 8) / 2), McUiPalette.DARK_TEXT_PRIMARY, true);
            renderForfeitButton(g, snap, ca, nowMs, mouseX, mouseY);
        } else {
            String msg = snap.statusBanner().isBlank() ? phaseLabelJp(snap.phase()) : snap.statusBanner();
            Rect pill = new Rect(ca.x(), ca.y() + 1, ca.w(), Math.max(10, ca.h() - 2));
            g.fill(pill.x(), pill.y(), pill.right(), pill.bottom(), 0xFF23211E);
            g.outline(pill.x(), pill.y(), pill.w(), pill.h(), 0xFF141210);
            g.text(font, LoungeCardRenderer.trim(font, msg, Math.max(20, ca.w() - 6)),
                    ca.x() + 3, ca.y() + Math.max(1, (ca.h() - 8) / 2), McUiPalette.DARK_TEXT_PRIMARY, true);
        }

        // 3. Fast Bot Toggle
        Rect fbR = fl.fastBotToggleBtn();
        boolean canFast = hasInst && !"SETTLEMENT".equalsIgnoreCase(snap.phase());
        LoungeCardRenderer.drawMahoganyButton(
                g, font, fbR, snap.fastBotMode() ? "AI2倍速✓" : "AI通常",
                canFast && fbR.contains(mouseX, mouseY), canFast, snap.fastBotMode(),
                snap.fastBotMode() ? 0xFF5A3F14 : 0xFF3E3A36);
        if (canFast) {
            hitZones.add(new HitZone(fbR, () -> sendSimpleAction(snap, LifeGameAction.toggleFastBot(
                    snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                    snap.turnSeq(), (int) closeGuard.generation())), true));
        }
    }

    private void renderForfeitButton(
            GuiGraphicsExtractor g, LifeGameSnapshot snap, Rect ca, long nowMs, int mouseX, int mouseY) {
        boolean armed = nowMs <= forfeitArmedUntilMs;
        Rect fR = new Rect(ca.right() - 58, ca.y() + 1, 56, Math.max(10, ca.h() - 2));
        LoungeCardRenderer.drawMahoganyButton(
                g, font, fR, armed ? "本当に棄権?" : "棄権する",
                fR.contains(mouseX, mouseY), true, armed, armed ? 0xFF9E2222 : 0xFF5A2A2A);
        hitZones.add(new HitZone(fR, () -> {
            if (System.currentTimeMillis() <= forfeitArmedUntilMs) {
                forfeitArmedUntilMs = 0L;
                sendSimpleAction(snap, LifeGameAction.forfeitMatch(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation()));
            } else {
                forfeitArmedUntilMs = System.currentTimeMillis() + FORFEIT_ARM_WINDOW_MS;
                playSoftPop();
            }
        }, true));
    }

    // ---- Compact Mode (75%+ center world view kept completely open) ----

    private void renderCompactMode(
            GuiGraphicsExtractor g,
            LifeGameSnapshot snap,
            double wheelAngleDeg,
            float wheelProgress,
            int mouseX,
            int mouseY) {
        CompactLayout cl = compactLayout;
        Rect p = cl.panel();
        McGuiChrome.drawTexturedContainerPanel(g, p.x(), p.y(), p.w(), p.h());

        // Left Mini Roulette Wheel
        Rect mw = cl.miniWheel();
        McGuiChrome.drawInsetWell(g, mw.x(), mw.y(), mw.w(), mw.h(), McUiPalette.COUNTER_BG);
        int cx = mw.x() + mw.w() / 2;
        int cy = mw.y() + mw.h() / 2;
        int outerR = Math.max(10, Math.min(mw.w(), mw.h()) / 2 - 2);
        drawTenSectorWheel(g, cx, cy, outerR, wheelAngleDeg, snap.revealedRoll(), "SPINNING".equalsIgnoreCase(snap.phase()));
        if (snap.canSpin() && !snap.installId().isEmpty()) {
            hitZones.add(new HitZone(mw, () -> sendSpinAction(snap), true));
        }

        // Top seat/turn strip
        Rect ss = cl.seatStrip();
        McGuiChrome.drawDarkCounter(g, ss.x(), ss.y(), ss.w(), ss.h());
        StringBuilder sb = new StringBuilder();
        SeatView cur = currentTurnSeat(snap);
        if (cur != null) {
            sb.append("▶").append(cur.name()).append("(").append(snap.turnSecondsRemaining()).append("s) ");
        }
        for (SeatView s : snap.seats()) {
            if (s.occupied()) {
                sb.append(carColorNameJp(s.colorKey())).append(":").append(formatCompactDollars(s.netWorth())).append(" ");
            }
        }
        g.text(font, LoungeCardRenderer.trim(font, sb.toString().trim(), Math.max(12, ss.w() - 6)),
                ss.x() + 3, ss.y() + Math.max(1, (ss.h() - 8) / 2), McUiPalette.DARK_TEXT_PRIMARY, true);

        // Expand back to Full Mode (never sends CLOSE_UI)
        Rect exp = cl.expandButton();
        drawStoneButton(g, exp, "フル表示(V)", exp.contains(mouseX, mouseY), true, McUiPalette.TAB_ACTIVE_GOLD);
        hitZones.add(new HitZone(exp, () -> {
            setCompactMode(false);
            playClick();
        }, true));

        // Compact Action Buttons
        boolean hasInst = !snap.installId().isEmpty();
        if (!snap.options().isEmpty() && isViewerCurrentTurn(snap) && hasInst) {
            int totalOpts = snap.options().size();
            int hiddenCount = compactHiddenOptionCount(totalOpts);
            int cnt = Math.min(3, totalOpts);
            List<Rect> btns = cl.actionButtons(hiddenCount > 0 ? 4 : cnt);
            for (int i = 0; i < Math.min(cnt, btns.size()); i++) {
                OptionView opt = snap.options().get(i);
                Rect br = btns.get(i);
                boolean en = opt.enabled();
                LoungeCardRenderer.drawMahoganyButton(
                        g, font, br, "[" + (i + 1) + "]" + opt.title(), en && br.contains(mouseX, mouseY), en, en, 0xFF28553C);
                if (en) {
                    hitZones.add(new HitZone(br, () -> sendOptionChoice(snap, opt), true));
                }
            }
            if (hiddenCount > 0 && btns.size() >= 4) {
                Rect moreR = btns.get(3);
                String moreLbl = "+" + hiddenCount + "件 (Vで全表示)";
                drawStoneButton(g, moreR, moreLbl, moreR.contains(mouseX, mouseY), true, McUiPalette.TAB_ACTIVE_GOLD);
                hitZones.add(new HitZone(moreR, () -> {
                    setCompactMode(false);
                    selectTab(0);
                    playClick();
                }, true));
                List<Component> tip = new ArrayList<>();
                tip.add(Component.literal("他 " + hiddenCount + " 件の選択肢があります").withStyle(ChatFormatting.GOLD));
                for (int i = 3; i < totalOpts; i++) {
                    OptionView opt = snap.options().get(i);
                    tip.add(Component.literal("[" + (i + 1) + "] " + opt.title()).withStyle(ChatFormatting.WHITE));
                }
                tip.add(Component.literal("クリックまたは [V] でフル表示へ切替").withStyle(ChatFormatting.GRAY));
                hoverTips.add(new HoverTip(moreR, tip));
            }
        } else if (snap.canPredictHighLow() && hasInst) {
            List<Rect> btns = cl.actionButtons(2);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, btns.get(0), "High (6-10) [H]", btns.get(0).contains(mouseX, mouseY), true, true, 0xFF7B3B1E);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, btns.get(1), "Low (1-5) [L]", btns.get(1).contains(mouseX, mouseY), true, true, 0xFF1F4D78);
            hitZones.add(new HitZone(btns.get(0), () -> sendGoalPredict(snap, true), true));
            hitZones.add(new HitZone(btns.get(1), () -> sendGoalPredict(snap, false), true));
        } else {
            List<Rect> btns = cl.actionButtons(2);
            Rect mainR = btns.get(0);
            Rect closeR = btns.get(1);
            renderPrimaryCtaButton(g, snap, mainR, mouseX, mouseY);
            LoungeCardRenderer.drawMahoganyButton(
                    g, font, closeR, "閉じる (ESC)", closeR.contains(mouseX, mouseY), true, false, 0xFF7B2626);
            hitZones.add(new HitZone(closeR, this::onClose, true));
        }
    }

    // ---- Procedural Drawing Helpers (Non-Neon Minecraft Aesthetic) ----

    private void drawTenSectorWheel(
            GuiGraphicsExtractor g, int cx, int cy, int outerR, double wheelAngleDeg, int revealedRoll, boolean activeSpin) {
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
                int col = sampleTenSectorPixel(dx, dy, rNorm, wheelAngleDeg, revealedRoll, activeSpin);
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
        // Fixed top brass pointer
        g.fill(cx - 2, cy - outerR - 1, cx + 3, cy - outerR + 3, LoungeCardRenderer.BRASS_TRIM);
        g.fill(cx - 1, cy - outerR + 1, cx + 2, cy - outerR + 4, LoungeCardRenderer.CARD_GLOW_GOLD);

        // Center roll readout
        if (revealedRoll >= 1 && revealedRoll <= 10) {
            g.centeredText(font, String.valueOf(revealedRoll), cx, cy - 4, LoungeCardRenderer.IVORY_TEXT);
        } else {
            String hubTxt = activeSpin ? "*" : "1-10";
            int hw = Math.max(14, font.width(hubTxt) + 6);
            int hx = cx - hw / 2;
            g.fill(hx, cy - 6, hx + hw, cy + 5, 0xE6231A14);
            g.outline(hx, cy - 6, hw, 11, LoungeCardRenderer.BRASS_DARK);
            g.centeredText(font, hubTxt, cx, cy - 4, McUiPalette.DARK_GOLD);
        }
    }

    private static int sampleTenSectorPixel(
            int dx, int dy, double rNorm, double wheelDeg, int revealedRoll, boolean activeSpin) {
        if (rNorm >= 0.90) {
            return rNorm >= 0.95 ? 0xFF231309 : LoungeCardRenderer.BRASS_TRIM;
        }
        if (rNorm < 0.34) {
            return rNorm < 0.28 ? 0xFF231A14 : LoungeCardRenderer.BRASS_DARK;
        }
        double angleDeg = Math.toDegrees(Math.atan2(dx, -dy));
        double relDeg = LifeGameLayoutMath.normalizeDeg(angleDeg + wheelDeg + 18.0);
        double sectorPos = relDeg * 10.0 / 360.0;
        int sectorIdx = Math.min(9, (int) Math.floor(sectorPos));
        double frac = sectorPos - sectorIdx;
        if (frac < 0.06 || frac > 0.94) {
            return LoungeCardRenderer.BRASS_TRIM;
        }
        int rollNum = sectorIdx + 1;
        if (!activeSpin && revealedRoll == rollNum) {
            return 0xFF8C6A1D;
        }
        return (sectorIdx % 2 == 0) ? 0xFF9E2A2B : 0xFF252830;
    }

    private static void drawCarToken(
            GuiGraphicsExtractor g, int cx, int cy, int bodyArgb, int pinCount, boolean isTurn) {
        if (isTurn) {
            g.fill(cx - 3, cy - 8, cx + 4, cy - 7, McUiPalette.CREATIVE_TAB_GOLD);
            g.fill(cx - 2, cy - 7, cx + 3, cy - 6, McUiPalette.CREATIVE_TAB_GOLD);
            g.fill(cx - 1, cy - 6, cx + 2, cy - 5, McUiPalette.CREATIVE_TAB_GOLD);
        }
        g.fill(cx - 4, cy - 2, cx + 5, cy + 3, 0xFF1A1612);
        g.fill(cx - 3, cy - 1, cx + 4, cy + 2, bodyArgb);
        // Tiny pin indicator dots on car roof
        int dots = Math.max(1, Math.min(6, pinCount));
        for (int i = 0; i < Math.min(3, dots); i++) {
            g.fill(cx - 2 + i * 2, cy - 3, cx - 1 + i * 2, cy - 2, 0xFFFFF7E6);
        }
    }

    private static void drawMiniBoardNodes(GuiGraphicsExtractor g, List<NodeView> nodes, Rect area) {
        for (NodeView n : nodes) {
            int nx = area.x() + 2 + Math.round(n.u() * Math.max(4, area.w() - 5));
            int ny = area.y() + 2 + Math.round(n.v() * Math.max(4, area.h() - 5));
            g.fill(nx - 1, ny - 1, nx + 2, ny + 2, nodeKindColorArgb(n.kind()));
        }
    }

    private static void drawPixelLine(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int argb) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int sx = x0 < x1 ? 1 : -1;
        int sy = y0 < y1 ? 1 : -1;
        int err = dx - dy;
        int x = x0;
        int y = y0;
        int guard = 0;
        while (guard++ < 1024) {
            g.fill(x, y, x + 1, y + 1, argb);
            if (x == x1 && y == y1) {
                break;
            }
            int e2 = 2 * err;
            if (e2 > -dy) {
                err -= dy;
                x += sx;
            }
            if (e2 < dx) {
                err += dx;
                y += sy;
            }
        }
    }

    private static void drawDirectionDot(GuiGraphicsExtractor g, int x0, int y0, int x1, int y1, int argb) {
        int mx = x0 + ((x1 - x0) * 65) / 100;
        int my = y0 + ((y1 - y0) * 65) / 100;
        g.fill(mx - 1, my - 1, mx + 2, my + 2, argb);
    }

    private void drawCreativeTab(
            GuiGraphicsExtractor g, Rect r, String label, boolean selected, boolean hovered) {
        if (r == null || r.isEmpty()) {
            return;
        }
        if (selected) {
            g.fill(r.x() + 1, r.y(), r.right() - 1, r.bottom() + 2, McUiPalette.PANEL_BG);
            g.fill(r.x() + 1, r.y(), r.right() - 1, r.y() + 1, McUiPalette.PANEL_OUTLINE);
            g.fill(r.x(), r.y() + 1, r.x() + 1, r.bottom(), McUiPalette.PANEL_OUTLINE);
            g.fill(r.right() - 1, r.y() + 1, r.right(), r.bottom(), McUiPalette.PANEL_OUTLINE);
            g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.y() + 3, McUiPalette.CREATIVE_TAB_GOLD);
            String shown = LoungeCardRenderer.trim(font, label, Math.max(8, r.w() - 6));
            int tx = r.x() + Math.max(2, (r.w() - font.width(shown)) / 2);
            g.text(font, shown, tx, r.y() + Math.max(3, (r.h() - 7) / 2), McUiPalette.TEXT_PRIMARY, false);
        } else {
            int bg = hovered ? McUiPalette.CREATIVE_TAB_HOVER : McUiPalette.CREATIVE_TAB_INACTIVE;
            g.fill(r.x() + 1, r.y() + 2, r.right() - 1, r.bottom(), bg);
            g.outline(r.x(), r.y() + 1, r.w(), Math.max(4, r.h() - 1), McUiPalette.CARD_OUTLINE);
            String shown = LoungeCardRenderer.trim(font, label, Math.max(8, r.w() - 6));
            int tx = r.x() + Math.max(2, (r.w() - font.width(shown)) / 2);
            g.text(font, shown, tx, r.y() + Math.max(4, (r.h() - 6) / 2), McUiPalette.TEXT_TITLE, false);
        }
    }

    private void drawStoneButton(
            GuiGraphicsExtractor g, Rect r, String label, boolean hovered, boolean enabled, int accent) {
        if (r == null || r.isEmpty()) {
            return;
        }
        if (!enabled) {
            g.fill(r.x(), r.y(), r.right(), r.bottom(), McUiPalette.DISABLED_BTN_BG);
            g.outline(r.x(), r.y(), r.w(), r.h(), McUiPalette.DISABLED_BTN_OUTLINE);
            if (r.w() >= 4 && r.h() >= 4) {
                g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.y() + 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(r.x() + 1, r.bottom() - 2, r.right() - 1, r.bottom() - 1, McUiPalette.DISABLED_BTN_DARK);
            }
            String shown = LoungeCardRenderer.trim(font, label, Math.max(8, r.w() - 6));
            int tx = r.x() + Math.max(2, (r.w() - font.width(shown)) / 2);
            g.text(font, shown, tx, r.y() + Math.max(1, (r.h() - 8) / 2), McUiPalette.DISABLED_BTN_TEXT, false);
            return;
        }
        McGuiChrome.drawStoneCard(g, r.x(), r.y(), r.w(), r.h(), hovered, false, accent);
        String shown = LoungeCardRenderer.trim(font, label, Math.max(8, r.w() - 6));
        int tx = r.x() + Math.max(2, (r.w() - font.width(shown)) / 2);
        g.text(font, shown, tx, r.y() + Math.max(1, (r.h() - 8) / 2), McUiPalette.TEXT_PRIMARY, false);
    }

    // ---- Tooltips & Formatting ----

    private List<Component> buildNodeTooltip(LifeGameSnapshot snap, NodeView node, boolean reachable) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(node.label() + " [" + nodeKindLabelJp(node.kind()) + "]")
                .withStyle(ChatFormatting.GOLD));
        if (!node.tooltip().isBlank()) {
            for (String w : wrapText(node.tooltip(), 190)) {
                lines.add(Component.literal(w).withStyle(ChatFormatting.WHITE));
            }
        }
        if (reachable) {
            lines.add(Component.literal("次ターン到達圏内 (1〜10マス)").withStyle(ChatFormatting.GREEN));
        }
        List<String> parked = new ArrayList<>();
        for (SeatView s : snap.seats()) {
            if (s.occupied() && !s.forfeited() && node.id().equals(s.nodeId())) {
                parked.add(carColorNameJp(s.colorKey()) + "車: " + s.name());
            }
        }
        if (!parked.isEmpty()) {
            lines.add(Component.literal("現在地: " + String.join(" / ", parked)).withStyle(ChatFormatting.AQUA));
        }
        return lines;
    }

    private List<Component> buildSeatTooltip(LifeGameSnapshot snap, SeatView seat) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(seat.name() + " (" + carColorNameJp(seat.colorKey()) + "車)")
                .withStyle(ChatFormatting.GOLD));
        String jobStr = (seat.jobLabel().isBlank() ? "フリーター" : seat.jobLabel())
                + (seat.jobRank().isBlank() ? "" : " [" + seat.jobRank() + "]");
        lines.add(Component.literal("職業: " + jobStr).withStyle(ChatFormatting.AQUA));
        lines.add(Component.literal("現金: " + formatBoardDollars(seat.cash())
                + " / 総資産: " + formatBoardDollars(seat.netWorth())).withStyle(ChatFormatting.GREEN));
        lines.add(Component.literal("家族・ペットピン: " + seat.pinCount() + "本 (パートナー:"
                + (seat.hasPartner() ? "有" : "無") + " 子:" + seat.childrenCount()
                + " ペット:" + (seat.petNames().isEmpty() ? "なし" : String.join(", ", seat.petNames())) + ")")
                .withStyle(ChatFormatting.YELLOW));
        if (seat.promissoryNotes() > 0) {
            lines.add(Component.literal("約束手形: " + seat.promissoryNotes() + "枚 (返済 -"
                    + formatBoardDollars(seat.promissoryNotes() * NOTE_REPAYMENT_DOLLARS) + ")")
                    .withStyle(ChatFormatting.RED));
        }
        if (!snap.effectiveFree()) {
            long delta = "SETTLEMENT".equalsIgnoreCase(snap.phase())
                    ? seat.settledCoinDeltaMinor()
                    : seat.estimatedCoinDeltaMinor();
            lines.add(Component.literal("Fugu Coin 収支: " + formatCoinDelta(delta, false))
                    .withStyle(delta >= 0L ? ChatFormatting.GREEN : ChatFormatting.RED));
        }
        if (seat.hasPrediction()) {
            lines.add(Component.literal("ゴール後予想: " + (seat.predictionHigh() ? "HIGH (6-10)" : "LOW (1-5)"))
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        return lines;
    }

    private List<Component> buildSettlementTooltip(LifeGameSnapshot snap, SeatView seat, int rank) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(rank + "位: " + seat.name() + (seat.forfeited() ? " [棄権]" : ""))
                .withStyle(ChatFormatting.GOLD));
        lines.add(Component.literal("現金: " + formatBoardDollars(seat.cash())).withStyle(ChatFormatting.WHITE));
        lines.add(Component.literal("ピン幸福ボーナス (" + seat.pinCount() + "本): +"
                + formatBoardDollars(seat.pinCount() * PIN_VALUE_DOLLARS)).withStyle(ChatFormatting.AQUA));
        lines.add(Component.literal("物件・遺物査定: +" + formatBoardDollars(seat.assetsValue())).withStyle(ChatFormatting.GREEN));
        if (seat.promissoryNotes() > 0) {
            lines.add(Component.literal("約束手形返済 (" + seat.promissoryNotes() + "枚): -"
                    + formatBoardDollars(seat.promissoryNotes() * NOTE_REPAYMENT_DOLLARS)).withStyle(ChatFormatting.RED));
        }
        if (seat.forfeited()) {
            lines.add(Component.literal("棄権ペナルティ: -" + formatBoardDollars(FORFEIT_PENALTY_DOLLARS))
                    .withStyle(ChatFormatting.RED));
        }
        lines.add(Component.literal("最終総資産: " + formatBoardDollars(seat.netWorth())).withStyle(ChatFormatting.YELLOW));
        lines.add(Component.literal("確定 Fugu Coin: " + formatCoinDelta(seat.settledCoinDeltaMinor(), snap.effectiveFree()))
                .withStyle(seat.settledCoinDeltaMinor() >= 0L ? ChatFormatting.GREEN : ChatFormatting.RED));
        return lines;
    }

    private List<String> wrapText(String text, int maxW) {
        if (text == null || text.isBlank() || maxW <= 8) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        String rem = text.trim();
        while (!rem.isEmpty()) {
            String part = font.plainSubstrByWidth(rem, maxW, false);
            if (part.isEmpty()) {
                part = rem.substring(0, 1);
            }
            lines.add(part);
            rem = rem.substring(part.length()).trim();
            if (lines.size() >= 8) {
                break;
            }
        }
        return lines;
    }

    // ---- Input & Networking ----

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (super.mouseClicked(event, doubled)) {
            return true;
        }
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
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
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            onClose();
            return true;
        }
        if (key == GLFW.GLFW_KEY_V) {
            toggleCompactMode();
            playClick();
            return true;
        }
        if (key == GLFW.GLFW_KEY_M && !compactMode) {
            toggleFollowTurnCamera();
            playClick();
            return true;
        }

        LifeGameSnapshot snap = currentSnapshot();
        boolean hasInst = !snap.installId().isEmpty();
        if (key == GLFW.GLFW_KEY_SPACE && hasInst && snap.canSpin()) {
            sendSpinAction(snap);
            return true;
        }
        if (hasInst && snap.canPredictHighLow()) {
            if (key == GLFW.GLFW_KEY_H) {
                sendGoalPredict(snap, true);
                return true;
            }
            if (key == GLFW.GLFW_KEY_L) {
                sendGoalPredict(snap, false);
                return true;
            }
        }
        if (hasInst && !snap.options().isEmpty() && isViewerCurrentTurn(snap)) {
            int idx = digitKeyIndex(key);
            if (idx >= 0 && idx < snap.options().size()) {
                OptionView opt = snap.options().get(idx);
                if (opt.enabled()) {
                    sendOptionChoice(snap, opt);
                    return true;
                }
            }
        }
        return super.keyPressed(event);
    }

    private static int digitKeyIndex(int key) {
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) {
            return key - GLFW.GLFW_KEY_1;
        }
        if (key >= GLFW.GLFW_KEY_KP_1 && key <= GLFW.GLFW_KEY_KP_9) {
            return key - GLFW.GLFW_KEY_KP_1;
        }
        return -1;
    }

    private void sendSpinAction(LifeGameSnapshot snap) {
        if (trySendAction(LifeGameAction.spinWheel(
                snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                snap.turnSeq(), (int) closeGuard.generation()))) {
            playUiSound("minecraft:block.note_block.harp", 0.65f, 1.15f);
        }
    }

    private void sendOptionChoice(LifeGameSnapshot snap, OptionView opt) {
        LifeGameAction action = "BRANCH_CHOICE".equalsIgnoreCase(snap.phase())
                ? LifeGameAction.chooseBranch(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), opt.index(), opt.id())
                : LifeGameAction.chooseOption(
                        snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                        snap.turnSeq(), (int) closeGuard.generation(), opt.index());
        if (trySendAction(action)) {
            playConfirm();
        }
    }

    private void sendGoalPredict(LifeGameSnapshot snap, boolean high) {
        if (trySendAction(LifeGameAction.goalPredictHighLow(
                snap.installId(), snap.matchGeneration(), snap.stateVersion(),
                snap.nextPredictTurnSeq(), (int) closeGuard.generation(), high))) {
            playConfirm();
        }
    }

    private void sendSimpleAction(LifeGameSnapshot snap, LifeGameAction action) {
        if (trySendAction(action)) {
            playClick();
        }
    }

    private boolean trySendAction(LifeGameAction action) {
        if (action == null) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastActionSentMs < ACTION_DEBOUNCE_MS) {
            return false;
        }
        boolean sent = LoungeNetworking.sendLifeGameAction(action);
        if (sent) {
            lastActionSentMs = now;
        }
        return sent;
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

    private void notifyCloseOnce() {
        if (snapshot != null
                && snapshot.open()
                && !snapshot.installId().isEmpty()
                && shouldEmitCloseUi(closeGuard.isServerClosed(), closeGuard)) {
            LoungeNetworking.sendLifeGameAction(
                    LifeGameAction.closeUi(
                            snapshot.installId(),
                            snapshot.matchGeneration(),
                            snapshot.stateVersion(),
                            snapshot.turnSeq(),
                            (int) closeGuard.generation()));
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private static SeatView viewerSeat(LifeGameSnapshot snap) {
        int idx = snap.viewerSeatIndex();
        if (idx < 0) {
            return null;
        }
        for (SeatView s : snap.seats()) {
            if (s.seatIndex() == idx && s.occupied()) {
                return s;
            }
        }
        return null;
    }

    private static SeatView currentTurnSeat(LifeGameSnapshot snap) {
        int idx = snap.currentSeatIndex();
        if (idx < 0) {
            return null;
        }
        for (SeatView s : snap.seats()) {
            if (s.seatIndex() == idx && s.occupied()) {
                return s;
            }
        }
        return null;
    }

    private static boolean isViewerCurrentTurn(LifeGameSnapshot snap) {
        return snap.viewerSeatIndex() >= 0 && snap.viewerSeatIndex() == snap.currentSeatIndex();
    }

    static int displayRankForLeftDock(List<SeatView> seats, SeatView seat, boolean settlementPhase) {
        if (seat == null || seat.forfeited()) {
            return 0;
        }
        if (!settlementPhase) {
            return seat.finishRank();
        }
        List<SeatView> ranked = sortedSeatsForRanking(seats);
        for (int i = 0; i < ranked.size(); i++) {
            if (ranked.get(i).seatIndex() == seat.seatIndex()) {
                return i + 1;
            }
        }
        return 0;
    }

    static List<SeatView> sortedSeatsForRanking(List<SeatView> seats) {
        if (seats == null || seats.isEmpty()) {
            return List.of();
        }
        List<SeatView> occ = new ArrayList<>();
        for (SeatView s : seats) {
            if (s != null && s.occupied()) {
                occ.add(s);
            }
        }
        occ.sort(Comparator.comparing(SeatView::forfeited)
                .thenComparing(Comparator.comparingLong(SeatView::netWorth).reversed())
                .thenComparingInt(s -> s.finishRank() > 0 ? s.finishRank() : Integer.MAX_VALUE)
                .thenComparingInt(SeatView::seatIndex));
        return occ;
    }

    private void playEventSound(LifeGameSnapshot snap) {
        String kind = snap.lastEventKind().trim().toUpperCase(Locale.ROOT);
        switch (kind) {
            case "SETTLEMENT" -> playUiSound("minecraft:ui.toast.challenge_complete", 0.80f, 1.15f);
            case "SPINNING" -> playUiSound("minecraft:block.note_block.harp", 0.60f, 1.15f);
            case "LOCK_FAILED" -> playUiSound("minecraft:block.note_block.bass", 0.55f, 0.75f);
            default -> {
                if (snap.lastEventCashDelta() > 0L) {
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.60f, 1.20f);
                } else if (snap.lastEventCashDelta() < 0L) {
                    playSoftPop();
                }
            }
        }
    }

    private void playClick() {
        playUiSound("minecraft:ui.button.click", 0.50f, 1.15f);
    }

    private void playSoftPop() {
        playUiSound("minecraft:ui.button.click", 0.40f, 0.85f);
    }

    private void playConfirm() {
        playUiSound("minecraft:entity.experience_orb.pickup", 0.55f, 1.20f);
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

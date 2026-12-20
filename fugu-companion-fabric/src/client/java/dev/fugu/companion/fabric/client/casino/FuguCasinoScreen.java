package dev.fugu.companion.fabric.client.casino;

import dev.fugu.companion.client.casino.CasinoClientState;
import dev.fugu.companion.client.casino.CasinoJuiceEngine;
import dev.fugu.companion.client.casino.CasinoJuiceEngine.Particle;
import dev.fugu.companion.client.casino.CasinoSnapshot;
import dev.fugu.companion.client.casino.CasinoSnapshot.BlackjackView;
import dev.fugu.companion.client.casino.CasinoSnapshot.CoinflipView;
import dev.fugu.companion.client.casino.CasinoSnapshot.CrashView;
import dev.fugu.companion.client.casino.CasinoSnapshot.JuiceEvent;
import dev.fugu.companion.client.casino.CasinoSnapshot.RouletteView;
import dev.fugu.companion.client.casino.CasinoSnapshot.SlotView;
import dev.fugu.companion.client.casino.CasinoThemePalette;
import dev.fugu.companion.client.navigation.BackToMenuButtonMath;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.hub.HubBackButtons;
import dev.fugu.companion.fabric.client.hub.HubMenuReturnGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * High-dopamine VIP Las Vegas / Balatro Gold-Velvet Neon Companion UI for Fugu Casino Reborn
 * ({@code B-170}). Proportionally responsive from {@code 360x230} up to {@code 456x262}, and fully
 * honors {@link FovClientSettings#reduceMotion()} ({@code F9}).
 */
public final class FuguCasinoScreen extends Screen
        implements HubMenuReturnGuard.LockAwareScreen {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");

    /** Authentic 37-pocket European Roulette wheel order (matches server {@code RouletteMath}). */
    private static final int[] WHEEL_ORDER = {
        0, 32, 15, 19, 4, 21, 2, 25, 17, 34, 6, 27, 13, 36, 11, 30, 8, 23, 10,
        5, 24, 16, 33, 1, 20, 14, 31, 9, 22, 18, 29, 7, 28, 12, 35, 3, 26
    };

    private static final Set<Integer> RED_NUMBERS =
            Set.of(1, 3, 5, 7, 9, 12, 14, 16, 18, 19, 21, 23, 25, 27, 30, 32, 34, 36);

    private static final long[] CHIP_PRESETS_MINOR = {
        10_000L, 50_000L, 100_000L, 500_000L, 1_000_000L
    };
    private static final String[] CHIP_LABELS = {"100", "500", "1k", "5k", "10k"};
    private static final int[] CRASH_AUTO_PRESETS = {0, 150, 200, 300, 500, 1000};
    private static final String[] CRASH_AUTO_LABELS = {"OFF", "1.5x", "2.0x", "3.0x", "5.0x", "10x"};

    private static final ItemStack ICON_EMERALD = new ItemStack(Items.EMERALD);
    private static final ItemStack ICON_NETHER_STAR = new ItemStack(Items.NETHER_STAR);
    private static final ItemStack ICON_ROCKET = new ItemStack(Items.FIREWORK_ROCKET);
    private static final ItemStack ICON_COMPASS = new ItemStack(Items.COMPASS);
    private static final ItemStack ICON_PAPER = new ItemStack(Items.PAPER);
    private static final ItemStack ICON_TOTEM = new ItemStack(Items.TOTEM_OF_UNDYING);
    private static final ItemStack ICON_SUNFLOWER = new ItemStack(Items.SUNFLOWER);

    private static final ItemStack[] SLOT_ICONS = {
        new ItemStack(Items.APPLE),
        ICON_EMERALD,
        new ItemStack(Items.BELL),
        ICON_ROCKET,
        new ItemStack(Items.DIAMOND),
        new ItemStack(Items.GOLD_BLOCK),
        ICON_TOTEM
    };
    private static final String[] SLOT_NAMES = {
        "リンゴ", "エメラルド", "ベル", "花火", "ダイヤ", "金ブロック", "トーテム"
    };
    private static final String[] SLOT_MULTS = {"2x", "4x", "8x", "10x", "12x", "20x", "50x"};
    private static final int[] SLOT_ACCENTS = {
        CasinoThemePalette.NEON_CRIMSON,
        CasinoThemePalette.NEON_EMERALD,
        CasinoThemePalette.GOLD,
        CasinoThemePalette.NEON_MAGENTA,
        CasinoThemePalette.NEON_CYAN,
        CasinoThemePalette.GOLD_BRIGHT,
        CasinoThemePalette.GOLD_BRIGHT
    };

    private record HitZone(int x, int y, int w, int h, Runnable action, boolean enabled) {
        boolean contains(double mx, double my) {
            return enabled && mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private final Screen parent;
    private final CasinoJuiceEngine juice = new CasinoJuiceEngine();
    private final List<HitZone> hitZones = new ArrayList<>();

    private CasinoSnapshot snapshot;
    private long lastFrameNanos;
    private float animTimeSec;
    private boolean closeNotified;
    private boolean renderWarned;
    private BackToMenuButtonMath.Rect backToMenuRect = BackToMenuButtonMath.Rect.EMPTY;

    // Local UI selections
    private String selectedRouletteBet = "RED";
    private int selectedRouletteNumber = 7;
    private long rouletteSpinStartMs;
    private long lastRouletteSeed = -1L;
    private long slotSpinStartMs;
    private String lastSlotPhase = "IDLE";
    private long coinflipStartMs;
    private String lastCoinflipPhase = "IDLE";

    // Cached geometry
    private int cabX;
    private int cabY;
    private int cabW;
    private int cabH;
    private int stageX;
    private int stageY;
    private int stageW;
    private int stageH;
    private int shakeX;
    private int shakeY;

    public FuguCasinoScreen(Screen parent) {
        super(Component.literal("FUGU VIP CASINO"));
        this.parent = parent;
        this.snapshot = CasinoClientState.get().snapshot();
        if (this.snapshot != null && this.snapshot.lastEvent() != null) {
            juice.primeEventId(this.snapshot.lastEvent().eventId());
        }
        if (this.snapshot != null && this.snapshot.roulette() != null) {
            this.selectedRouletteBet = nonBlank(this.snapshot.roulette().betType(), "RED");
            this.selectedRouletteNumber = clampPocket(this.snapshot.roulette().betNumber());
        }
    }

    public void markServerClosed() {
        this.closeNotified = true;
    }

    /**
     * Pure lock policy kept in a static nested class so headless tests can call it without
     * initializing {@code FuguCasinoScreen} itself (whose static {@code ItemStack} fields
     * require the Minecraft registries; JLS 12.4.1).
     */
    public static final class LockPolicy {
        private LockPolicy() {}

        public static boolean isBackToMenuAllowed(CasinoSnapshot snap) {
            if (snap == null) {
                return true;
            }
            CrashView crash = snap.crash();
            if (crash != null
                    && ("FLYING".equalsIgnoreCase(crash.phase())
                            || ("WAITING".equalsIgnoreCase(crash.phase())
                                    && crash.stakeMinor() > 0L))) {
                return false;
            }
            RouletteView roulette = snap.roulette();
            if (roulette != null && "SPINNING".equalsIgnoreCase(roulette.phase())) {
                return false;
            }
            SlotView slot = snap.slot();
            if (slot != null && "SPINNING".equalsIgnoreCase(slot.phase())) {
                return false;
            }
            CoinflipView coinflip = snap.coinflip();
            if (coinflip != null && "FLIPPING".equalsIgnoreCase(coinflip.phase())) {
                return false;
            }
            BlackjackView blackjack = snap.blackjack();
            if (blackjack != null
                    && ("PLAYING".equalsIgnoreCase(blackjack.phase())
                            || "INSURANCE".equalsIgnoreCase(blackjack.phase())
                            || "PLAYER_TURN".equalsIgnoreCase(blackjack.phase())
                            || "DEALER_TURN".equalsIgnoreCase(blackjack.phase()))) {
                return false;
            }
            return true;
        }

        public static String lockReason(CasinoSnapshot snap) {
            return isBackToMenuAllowed(snap) ? "" : "ゲーム進行中はメニューへ戻れません";
        }
    }

    public static boolean isBackToMenuAllowed(CasinoSnapshot snap) {
        return LockPolicy.isBackToMenuAllowed(snap);
    }

    @Override
    public boolean fuguCanReturnToMenu() {
        return LockPolicy.isBackToMenuAllowed(snapshot);
    }

    @Override
    public String fuguReturnToMenuLockReason() {
        return LockPolicy.lockReason(snapshot);
    }

    public void onSnapshotUpdated(CasinoSnapshot updated) {
        if (updated == null) {
            return;
        }
        String prevGame = this.snapshot == null ? "" : nonBlank(this.snapshot.activeGame(), "LOBBY");
        String nextGame = nonBlank(updated.activeGame(), "LOBBY");
        if (!prevGame.isEmpty() && !prevGame.equalsIgnoreCase(nextGame)) {
            juice.clearBanner();
        }
        this.snapshot = updated;
        long nowMs = System.currentTimeMillis();
        if (updated.roulette() != null) {
            RouletteView rv = updated.roulette();
            if ("SPINNING".equals(rv.phase()) && rv.spinSeed() != lastRouletteSeed) {
                lastRouletteSeed = rv.spinSeed();
                rouletteSpinStartMs = nowMs;
                playUiSound("minecraft:block.note_block.hat", 0.6f, 1.3f);
            }
        }
        if (updated.slot() != null) {
            String sp = updated.slot().phase();
            if ("SPINNING".equals(sp) && !"SPINNING".equals(lastSlotPhase)) {
                slotSpinStartMs = nowMs;
                playUiSound(
                        updated.slot().peka()
                                ? "minecraft:block.note_block.chime"
                                : "minecraft:ui.button.click",
                        0.75f,
                        updated.slot().peka() ? 1.6f : 1.15f);
            }
            lastSlotPhase = sp;
        }
        if (updated.coinflip() != null) {
            String cp = updated.coinflip().phase();
            if ("FLIPPING".equals(cp) && !"FLIPPING".equals(lastCoinflipPhase)) {
                coinflipStartMs = nowMs;
                playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.4f);
            }
            lastCoinflipPhase = cp;
        }
        float cx = stageW > 0 ? stageX + stageW * 0.5f : (cabW > 0 ? cabX + cabW * 0.60f : width * 0.56f);
        float cy = stageH > 0 ? stageY + stageH * 0.5f : (cabH > 0 ? cabY + cabH * 0.50f : height * 0.50f);
        String tier = juice.onSnapshot(updated, cx, cy, FovClientSettings.reduceMotion());
        if (tier != null) {
            playTierSound(tier);
        }
    }

    @Override
    protected void init() {
        super.init();
        if (snapshot == null) {
            snapshot = CasinoClientState.get().snapshot();
        }
        lastFrameNanos = System.nanoTime();
    }

    @Override
    public void extractBackground(
            GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, CasinoThemePalette.BG_BACKDROP);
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
                animTimeSec += dt;
            }
            juice.step(dt, reduceMotion);

            if (snapshot == null) {
                snapshot = CasinoClientState.get().snapshot();
            }
            hitZones.clear();
            backToMenuRect = BackToMenuButtonMath.Rect.EMPTY;

            cabW = Math.min(456, Math.max(360, width - 16));
            cabH = Math.min(262, Math.max(230, height - 14));
            int baseX = (width - cabW) / 2;
            int baseY = (height - cabH) / 2;
            shakeX = Math.round(juice.shakeOffsetX(reduceMotion));
            shakeY = Math.round(juice.shakeOffsetY(reduceMotion));
            cabX = baseX + shakeX;
            cabY = baseY + shakeY;

            int headerH = 32;
            int footerH = 32;
            int bodyY = cabY + 6 + headerH + 4;
            int bodyH = cabH - 6 - headerH - 4 - 4 - footerH - 6;
            int dockW = cabW < 404 ? 82 : 96;

            renderCabinetFrame(g, reduceMotion);
            if (cabY - 3 >= 16) {
                drawCasinoBackToMenuButton(g, cabX + 4, cabY - 3 - 16, 68, 15, mouseX, mouseY);
            }
            renderTopHeader(g, cabX + 6, cabY + 6, cabW - 12, headerH, mouseX, mouseY, reduceMotion);
            renderLeftDock(g, cabX + 6, bodyY, dockW, bodyH, mouseX, mouseY);

            stageX = cabX + 6 + dockW + 4;
            stageY = bodyY;
            stageW = cabW - 12 - dockW - 4;
            stageH = bodyH;
            renderStagePanel(g, stageX, stageY, stageW, stageH, mouseX, mouseY, reduceMotion);

            int footerY = cabY + cabH - 6 - footerH;
            renderFooterBetDeck(g, cabX + 6, footerY, cabW - 12, footerH, mouseX, mouseY, reduceMotion);
            renderJuiceOverlay(g, reduceMotion);

            super.extractRenderState(g, mouseX, mouseY, partialTick);
        } catch (Throwable t) {
            if (!renderWarned) {
                renderWarned = true;
                LOG.warn("FuguCasinoScreen render failed", t);
            }
        }
    }

    // ======================== Cabinet Chrome & Marquee ========================

    private void renderCabinetFrame(GuiGraphicsExtractor g, boolean reduceMotion) {
        boolean fever = snapshot.feverActive();
        int outerGlow =
                fever && !reduceMotion
                        ? CasinoThemePalette.rainbowArgb(animTimeSec * 0.35f, 0.95f, 1.0f, 175)
                        : CasinoThemePalette.withAlpha(
                                fever ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD,
                                fever ? 140 : 95);
        g.fill(cabX - 3, cabY - 3, cabX + cabW + 3, cabY + cabH + 3, outerGlow);
        g.fill(cabX, cabY, cabX + cabW, cabY + cabH, CasinoThemePalette.CABINET_BG);
        int rimColor =
                fever && !reduceMotion
                        ? CasinoThemePalette.rainbowArgb(animTimeSec * 0.4f + 0.12f, 0.9f, 1.0f, 255)
                        : (fever ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD);
        g.outline(cabX, cabY, cabW, cabH, rimColor);
        g.outline(cabX + 2, cabY + 2, cabW - 4, cabH - 4, CasinoThemePalette.GOLD_BORDER_DIM);

        int step = 14;
        int phase = reduceMotion ? 0 : (int) (animTimeSec * 4.5f);
        int idx = 0;
        for (int bx = cabX + 8; bx < cabX + cabW - 8; bx += step) {
            boolean lit = reduceMotion || ((idx + phase) % 3 == 0);
            int bulbCol =
                    fever && !reduceMotion
                            ? CasinoThemePalette.rainbowArgb(
                                    (idx * 0.08f) + animTimeSec * 0.5f, 0.95f, 1f, lit ? 255 : 130)
                            : (lit
                                    ? (reduceMotion || idx % 2 == 0
                                            ? CasinoThemePalette.GOLD_BRIGHT
                                            : CasinoThemePalette.NEON_CYAN)
                                    : CasinoThemePalette.GOLD_BORDER_DIM);
            g.fill(bx, cabY + 1, bx + 2, cabY + 3, bulbCol);
            g.fill(bx, cabY + cabH - 3, bx + 2, cabY + cabH - 1, bulbCol);
            idx++;
        }
    }

    public BackToMenuButtonMath.Rect backToMenuRect() { return backToMenuRect; }

    private void drawCasinoBackToMenuButton(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int mouseX, int mouseY) {
        this.backToMenuRect = new BackToMenuButtonMath.Rect(x, y, w, h);
        boolean locked = !fuguCanReturnToMenu() || HubMenuReturnGuard.isRaidLocked();
        boolean hovered = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
        HubBackButtons.drawCasinoBackButton(g, font, x, y, w, h, hovered, !locked);
        hitZones.add(
                new HitZone(
                        x,
                        y,
                        w,
                        h,
                        () ->
                                HubBackButtons.triggerReturn(
                                        this,
                                        "casino",
                                        () -> isBackToMenuAllowed(snapshot),
                                        this::notifyServerCloseOnce),
                        true));
        if (hovered && locked) {
            g.setComponentTooltipForNextFrame(
                    font,
                    List.of(Component.literal(HubMenuReturnGuard.lockReason(this))),
                    mouseX,
                    mouseY);
        }
    }

    private void renderTopHeader(
            GuiGraphicsExtractor g,
            int hx,
            int hy,
            int hw,
            int hh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        g.fill(hx, hy, hx + hw, hy + hh, CasinoThemePalette.HEADER_BG);
        g.outline(hx, hy, hw, hh, CasinoThemePalette.GOLD_DEEP);

        int leftW = Math.min(134, Math.max(96, (hw * 29) / 100));
        int balW = Math.min(92, Math.max(66, (hw * 20) / 100));
        int clW = 28;
        int xBtnW = 14;
        int backW = cabY - 3 < 16 ? 64 : 0;
        int rightW = balW + clW + xBtnW + 7 + (backW > 0 ? backW + 3 : 0);
        int jpX = hx + leftW + 4;
        int jpW = Math.max(backW > 0 ? 56 : 76, hw - leftW - rightW - 8);

        // Left VIP Title + Streak/FEVER badge
        int titleCol =
                snapshot.feverActive() && !reduceMotion
                        ? CasinoThemePalette.rainbowArgb(animTimeSec * 0.6f, 0.85f, 1.0f, 255)
                        : CasinoThemePalette.GOLD_BRIGHT;
        float titleScale = leftW < 115 ? 0.82f : 0.92f;
        drawScaledText(
                g,
                trim("★ FUGU CASINO", Math.round((leftW - 8) / titleScale)),
                hx + 5,
                hy + 4,
                titleScale,
                titleCol,
                true);
        if (snapshot.feverActive()) {
            int fx0 = hx + 5;
            int fy0 = hy + 16;
            int fw = leftW - 6;
            int fbg = CasinoThemePalette.withAlpha(CasinoThemePalette.NEON_MAGENTA, 185);
            g.fill(fx0, fy0, fx0 + fw, fy0 + 12, fbg);
            g.outline(fx0, fy0, fw, 12, CasinoThemePalette.GOLD_BRIGHT);
            drawScaledText(
                    g,
                    trim("🔥 FEVER! 連勝 " + snapshot.currentStreak(), Math.round((fw - 6) / 0.68f)),
                    fx0 + 3,
                    fy0 + 3,
                    0.68f,
                    CasinoThemePalette.INK_WHITE,
                    true);
        } else {
            String streakTxt = "連勝:" + snapshot.currentStreak() + " (3連勝FEVER)";
            drawScaledText(
                    g,
                    trim(streakTxt, Math.round((leftW - 6) / 0.66f)),
                    hx + 5,
                    hy + 19,
                    0.66f,
                    CasinoThemePalette.INK_MUTED,
                    false);
        }

        // Center Progressive Jackpot Ticker
        int jpY = hy + 3;
        int jpH = hh - 6;
        g.fill(jpX, jpY, jpX + jpW, jpY + jpH, 0xFF211108);
        float pulse = reduceMotion ? 0.5f : (float) (0.5 + 0.5 * Math.sin(animTimeSec * 4.2));
        int jpBorder =
                CasinoThemePalette.lerpColor(
                        CasinoThemePalette.GOLD_DEEP, CasinoThemePalette.GOLD_BRIGHT, pulse);
        g.outline(jpX, jpY, jpW, jpH, jpBorder);
        if (!reduceMotion) {
            int sweepW = 22;
            int sweepX = jpX + 2 + (int) (((animTimeSec * 65f) % Math.max(1, jpW + sweepW)) - sweepW);
            int sx0 = Math.max(jpX + 1, sweepX);
            int sx1 = Math.min(jpX + jpW - 1, sweepX + sweepW);
            if (sx1 > sx0) {
                g.fill(sx0, jpY + 1, sx1, jpY + jpH - 1, 0x26FFE57F);
            }
        }
        drawCenteredScaledText(
                g,
                trim("★ JACKPOT POOL ★", Math.round((jpW - 8) / 0.64f)),
                jpX + jpW / 2,
                jpY + 3,
                0.64f,
                CasinoThemePalette.GOLD,
                true);
        String jpVal = CasinoSnapshot.formatCoins(snapshot.jackpotPoolMinor(), snapshot.scale()) + " C";
        float jpScale = jpW < 120 ? 0.88f : 1.0f;
        drawCenteredScaledText(
                g,
                trim(jpVal, Math.round((jpW - 8) / jpScale)),
                jpX + jpW / 2,
                jpY + 12,
                jpScale,
                CasinoThemePalette.GOLD_BRIGHT,
                true);

        // Right Balance Pill + Classic + Close
        int rx = hx + hw - rightW;
        int balY = hy + 6;
        int balH = 20;
        g.fill(rx, balY, rx + balW, balY + balH, CasinoThemePalette.PANEL_DARK);
        g.outline(rx, balY, balW, balH, CasinoThemePalette.NEON_EMERALD);
        drawScaledItem(g, ICON_EMERALD, rx + 2, balY + 4, 0.70f);
        String balStr = CasinoSnapshot.formatCoins(snapshot.balanceMinor(), snapshot.scale()) + " C";
        drawScaledText(
                g,
                trim(balStr, Math.round((balW - 17) / 0.72f)),
                rx + 15,
                balY + 6,
                0.72f,
                CasinoThemePalette.NEON_EMERALD,
                true);

        if (backW > 0) {
            drawCasinoBackToMenuButton(g, rx - backW - 3, balY + 2, backW, 16, mouseX, mouseY);
        }

        int clX = rx + balW + 3;
        drawNeonButton(
                g,
                clX,
                balY + 1,
                clW,
                18,
                "旧UI",
                CasinoThemePalette.PANEL_ELEVATED,
                CasinoThemePalette.GOLD_BORDER_DIM,
                CasinoThemePalette.INK_CREAM,
                0.68f,
                mouseX,
                mouseY,
                true,
                CasinoNetworking::classic);

        int xBtnX = clX + clW + 2;
        drawNeonButton(
                g,
                xBtnX,
                balY + 1,
                xBtnW,
                18,
                "✕",
                CasinoThemePalette.NEON_CRIMSON_DARK,
                CasinoThemePalette.NEON_CRIMSON,
                CasinoThemePalette.INK_WHITE,
                0.78f,
                mouseX,
                mouseY,
                true,
                this::onClose);
    }

    // ======================== Left 6-Game Dock ========================

    private void renderLeftDock(
            GuiGraphicsExtractor g, int dx, int dy, int dw, int dh, int mouseX, int mouseY) {
        g.fill(dx, dy, dx + dw, dy + dh, CasinoThemePalette.PANEL_DARK);
        g.outline(dx, dy, dw, dh, CasinoThemePalette.GOLD_BORDER_DIM);

        record TabDef(String id, String label, String tag, ItemStack icon, int accent) {}
        TabDef[] tabs = {
            new TabDef("LOBBY", "ロビー", "VIP", ICON_NETHER_STAR, CasinoThemePalette.GOLD),
            new TabDef("CRASH", "クラッシュ", "50x", ICON_ROCKET, CasinoThemePalette.NEON_CYAN),
            new TabDef("ROULETTE", "ルーレット", "36x", ICON_COMPASS, CasinoThemePalette.NEON_EMERALD),
            new TabDef("BLACKJACK", "BJ 21", "3:2", ICON_PAPER, CasinoThemePalette.NEON_MAGENTA),
            new TabDef("SLOT", "スロット", "JP!", ICON_TOTEM, CasinoThemePalette.GOLD_BRIGHT),
            new TabDef("COINFLIP", "コイン", "98%", ICON_SUNFLOWER, CasinoThemePalette.NEON_PURPLE)
        };

        int gaugeH = 19;
        int gy = dy + dh - gaugeH - 2;
        int tabsAvailH = (gy - 2) - (dy + 2);
        int tabGap = 2;
        int th = Math.max(16, (tabsAvailH - tabGap * 5) / 6);
        int ty = dy + 2;
        boolean showTag = dw >= 90;
        String active = nonBlank(snapshot.activeGame(), "LOBBY");

        for (TabDef tab : tabs) {
            boolean sel = active.equalsIgnoreCase(tab.id());
            boolean hov = mouseX >= dx + 3 && mouseX < dx + dw - 3 && mouseY >= ty && mouseY < ty + th;
            int bg =
                    sel
                            ? CasinoThemePalette.PANEL_HOVER
                            : (hov ? CasinoThemePalette.PANEL_ELEVATED : 0xFF120B24);
            int border = sel ? tab.accent() : (hov ? CasinoThemePalette.GOLD_BORDER_DIM : 0xFF281A47);
            g.fill(dx + 3, ty, dx + dw - 3, ty + th, bg);
            g.outline(dx + 3, ty, dw - 6, th, border);
            if (sel) {
                g.fill(dx + 3, ty + 1, dx + 6, ty + th - 1, tab.accent());
            }
            int iconSz = 11;
            drawScaledItem(g, tab.icon(), dx + 7, ty + Math.max(1, (th - iconSz) / 2), 0.68f);
            int textY = ty + Math.max(2, (th - 6) / 2);
            int maxLblW = showTag ? (dw - 44) : (dw - 26);
            drawScaledText(
                    g,
                    trim(tab.label(), Math.round(maxLblW / 0.72f)),
                    dx + 20,
                    textY,
                    0.72f,
                    sel ? CasinoThemePalette.INK_WHITE : CasinoThemePalette.INK_CREAM,
                    sel);
            if (showTag) {
                int tagW = Math.round(font.width(tab.tag()) * 0.60f);
                drawScaledText(g, tab.tag(), dx + dw - 6 - tagW, textY + 1, 0.60f, tab.accent(), false);
            }
            final String targetId = tab.id();
            addStableHitZone(
                    dx + 3,
                    ty,
                    dw - 6,
                    th,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.5f, 1.25f);
                        juice.clearBanner();
                        CasinoNetworking.openGame(targetId);
                    });
            ty += th + tabGap;
        }

        // Bottom Daily Budget Gauge
        int gx = dx + 3;
        int gw = dw - 6;
        g.fill(gx, gy, gx + gw, gy + gaugeH, 0xFF0E081C);
        g.outline(gx, gy, gw, gaugeH, 0xFF2D1E4E);
        long lim = Math.max(1L, snapshot.dailyLimitMinor());
        long rem = Math.max(0L, snapshot.dailyRemainingMinor());
        float ratio = Math.max(0f, Math.min(1f, rem / (float) lim));
        String remTxt = "日次残 " + CasinoSnapshot.formatCoins(rem, snapshot.scale());
        drawScaledText(
                g,
                trim(remTxt, Math.round((gw - 4) / 0.60f)),
                gx + 3,
                gy + 3,
                0.60f,
                CasinoThemePalette.INK_MUTED,
                false);
        int barX = gx + 3;
        int barY = gy + 12;
        int barW = gw - 6;
        g.fill(barX, barY, barX + barW, barY + 4, 0xFF22173B);
        int fillCol = ratio > 0.25f ? CasinoThemePalette.NEON_EMERALD : CasinoThemePalette.NEON_CRIMSON;
        g.fill(barX, barY, barX + Math.round(barW * ratio), barY + 4, fillCol);
    }

    // ======================== Main Stage Router ========================

    private void renderStagePanel(
            GuiGraphicsExtractor g,
            int sx,
            int sy,
            int sw,
            int sh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        g.fill(sx, sy, sx + sw, sy + sh, CasinoThemePalette.PANEL_DARK);
        g.outline(sx, sy, sw, sh, CasinoThemePalette.GOLD_BORDER_DIM);

        String game = nonBlank(snapshot.activeGame(), "LOBBY").toUpperCase(Locale.ROOT);
        switch (game) {
            case "CRASH" -> renderCrashStage(g, sx, sy, sw, sh, mouseX, mouseY, reduceMotion);
            case "ROULETTE" -> renderRouletteStage(g, sx, sy, sw, sh, mouseX, mouseY, reduceMotion);
            case "BLACKJACK" -> renderBlackjackStage(g, sx, sy, sw, sh, mouseX, mouseY);
            case "SLOT" -> renderSlotStage(g, sx, sy, sw, sh, mouseX, mouseY, reduceMotion);
            case "COINFLIP" -> renderCoinflipStage(g, sx, sy, sw, sh, mouseX, mouseY, reduceMotion);
            default -> renderLobbyStage(g, sx, sy, sw, sh, mouseX, mouseY);
        }
    }

    // ------------------------ 1) LOBBY STAGE ------------------------

    private void renderLobbyStage(
            GuiGraphicsExtractor g, int sx, int sy, int sw, int sh, int mouseX, int mouseY) {
        int pad = 4;
        int statY = sy + pad;
        int statH = Math.min(30, Math.max(24, (sh * 18) / 100));
        int statW = (sw - pad * 5) / 4;
        long games = snapshot.totalGames();
        String winRate =
                games <= 0L
                        ? "—"
                        : String.format(Locale.ROOT, "%.1f%%", (snapshot.totalWins() * 100.0) / games);
        drawStatCard(
                g, sx + pad, statY, statW, statH, "勝率/対戦", winRate + "(" + games + ")", CasinoThemePalette.NEON_CYAN);
        drawStatCard(
                g,
                sx + pad * 2 + statW,
                statY,
                statW,
                statH,
                "最高連勝",
                snapshot.bestStreak() + " 連勝",
                CasinoThemePalette.NEON_MAGENTA);
        drawStatCard(
                g,
                sx + pad * 3 + statW * 2,
                statY,
                statW,
                statH,
                "最大配当",
                CasinoSnapshot.formatCoins(snapshot.bestPayoutMinor(), snapshot.scale()) + " C",
                CasinoThemePalette.GOLD_BRIGHT);
        long net = snapshot.netProfitMinor();
        String netStr = (net >= 0L ? "+" : "") + CasinoSnapshot.formatCoins(net, snapshot.scale()) + " C";
        drawStatCard(
                g,
                sx + pad * 4 + statW * 3,
                statY,
                statW,
                statH,
                "通算収支",
                netStr,
                net >= 0L ? CasinoThemePalette.NEON_EMERALD : CasinoThemePalette.NEON_CRIMSON);

        int r1Y = statY + statH + 5;
        int cardsAvailH = Math.max(80, (sy + sh - pad) - r1Y);
        int r1H = (cardsAvailH - 5) / 2;
        int r2H = cardsAvailH - 5 - r1H;
        int c3W = (sw - pad * 4) / 3;
        drawLobbyGameCard(
                g,
                sx + pad,
                r1Y,
                c3W,
                r1H,
                "CRASH",
                "クラッシュ",
                "最大 50x + JP",
                "急上昇ロケット利確!",
                ICON_ROCKET,
                CasinoThemePalette.NEON_CYAN,
                mouseX,
                mouseY);
        drawLobbyGameCard(
                g,
                sx + pad * 2 + c3W,
                r1Y,
                c3W,
                r1H,
                "ROULETTE",
                "ネオンルーレット",
                "最大 36x + JP",
                "本場37ポケット実回転!",
                ICON_COMPASS,
                CasinoThemePalette.NEON_EMERALD,
                mouseX,
                mouseY);
        drawLobbyGameCard(
                g,
                sx + pad * 3 + c3W * 2,
                r1Y,
                c3W,
                r1H,
                "BLACKJACK",
                "VIPブラックジャック",
                "3:2 BJ + FEVER",
                "ダブル・降参・保険対応",
                ICON_PAPER,
                CasinoThemePalette.NEON_MAGENTA,
                mouseX,
                mouseY);

        int r2Y = r1Y + r1H + 5;
        int c2W = (sw - pad * 3) / 2;
        drawLobbyGameCard(
                g,
                sx + pad,
                r2Y,
                c2W,
                r2H,
                "SLOT",
                "ネオンスロット",
                "最大 50x + 100% JP!!",
                "GOGOペカ発光＆ガチャ券も狙える王道台",
                ICON_TOTEM,
                CasinoThemePalette.GOLD_BRIGHT,
                mouseX,
                mouseY);
        drawLobbyGameCard(
                g,
                sx + pad * 2 + c2W,
                r2Y,
                c2W,
                r2H,
                "COINFLIP",
                "コインフリップ",
                "98% RTP · 1.96x 即決!",
                "表裏一撃ソロ勝負＆プレイヤーPvP対戦",
                ICON_SUNFLOWER,
                CasinoThemePalette.NEON_PURPLE,
                mouseX,
                mouseY);
    }

    private void drawStatCard(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String label, String val, int accent) {
        g.fill(x, y, x + w, y + h, CasinoThemePalette.PANEL_ELEVATED);
        g.outline(x, y, w, h, CasinoThemePalette.withAlpha(accent, 140));
        g.fill(x + 1, y + 1, x + w - 1, y + 3, accent);
        drawScaledText(
                g, trim(label, Math.round((w - 6) / 0.62f)), x + 4, y + 5, 0.62f, CasinoThemePalette.INK_MUTED, false);
        drawScaledText(
                g, trim(val, Math.round((w - 6) / 0.76f)), x + 4, y + h - 11, 0.76f, accent, true);
    }

    private void drawLobbyGameCard(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            String gameId,
            String title,
            String badge,
            String desc,
            ItemStack icon,
            int accent,
            int mouseX,
            int mouseY) {
        boolean hov = mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
        g.fill(x, y, x + w, y + h, hov ? CasinoThemePalette.PANEL_HOVER : CasinoThemePalette.PANEL_ELEVATED);
        g.outline(x, y, w, h, hov ? CasinoThemePalette.GOLD_BRIGHT : accent);
        g.fill(x + 1, y + 1, x + 4, y + h - 1, accent);
        float iconSc = h < 56 ? 0.85f : 1.0f;
        int tx = x + (h < 56 ? 24 : 28);
        drawScaledItem(g, icon, x + 7, y + 6, iconSc);
        drawScaledText(
                g,
                trim(title, Math.round((w - (tx - x) - 4) / 0.78f)),
                tx,
                y + 6,
                0.78f,
                CasinoThemePalette.INK_WHITE,
                true);
        drawScaledText(
                g,
                trim(badge, Math.round((w - (tx - x) - 4) / 0.66f)),
                tx,
                y + 17,
                0.66f,
                accent,
                true);
        drawScaledText(
                g,
                trim(desc, Math.round((w - 12) / 0.64f)),
                x + 7,
                y + h - 12,
                0.64f,
                CasinoThemePalette.INK_MUTED,
                false);
        addStableHitZone(
                x,
                y,
                w,
                h,
                () -> {
                    playUiSound("minecraft:ui.button.click", 0.6f, 1.35f);
                    juice.clearBanner();
                    CasinoNetworking.openGame(gameId);
                });
    }

    // ------------------------ 2) CRASH STAGE ------------------------

    private void renderCrashStage(
            GuiGraphicsExtractor g,
            int sx,
            int sy,
            int sw,
            int sh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        CrashView cr = snapshot.crash() == null ? CrashView.IDLE : snapshot.crash();
        boolean flying = "FLYING".equals(cr.phase());
        boolean crashed = "CRASHED".equals(cr.phase());
        boolean cashedOut = "CASHED_OUT".equals(cr.phase());

        // Top history strip (index 0 = newest from server addFirst)
        int hx = sx + 5;
        int hy = sy + 3;
        drawScaledText(g, "履歴:", hx, hy + 3, 0.66f, CasinoThemePalette.INK_MUTED, false);
        int px = hx + 22;
        List<Integer> hist = cr.historyBps();
        int histLimit = Math.min(hist.size(), 8);
        for (int i = 0; i < histLimit; i++) {
            int bps = hist.get(i);
            String lbl = formatMultBps(bps);
            int pw = Math.max(28, Math.round(font.width(lbl) * 0.64f) + 6);
            if (px + pw > sx + sw - 5) {
                break;
            }
            int col =
                    bps >= 1000
                            ? CasinoThemePalette.GOLD_BRIGHT
                            : (bps >= 300
                                    ? CasinoThemePalette.NEON_EMERALD
                                    : (bps >= 150
                                            ? CasinoThemePalette.NEON_CYAN
                                            : CasinoThemePalette.NEON_CRIMSON));
            g.fill(px, hy + 1, px + pw, hy + 13, CasinoThemePalette.withAlpha(col, 48));
            g.outline(px, hy + 1, pw, 12, col);
            drawCenteredScaledText(g, lbl, px + pw / 2, hy + 4, 0.64f, col, true);
            px += pw + 3;
        }

        // Graph Canvas
        int gx = sx + 5;
        int gy = sy + 19;
        int ctrlW = Math.min(114, Math.max(92, (sw * 33) / 100));
        int gw = sw - ctrlW - 14;
        int gh = sh - 23;
        g.fill(gx, gy, gx + gw, gy + gh, 0xFF090517);
        int graphRim =
                crashed
                        ? CasinoThemePalette.NEON_CRIMSON
                        : (flying
                                ? CasinoThemePalette.NEON_CYAN
                                : (cashedOut
                                        ? CasinoThemePalette.NEON_EMERALD
                                        : CasinoThemePalette.GOLD_BORDER_DIM));
        g.outline(gx, gy, gw, gh, graphRim);

        for (int i = 1; i <= 3; i++) {
            int ly = gy + (gh * i) / 4;
            g.fill(gx + 2, ly, gx + gw - 2, ly + 1, 0x286C5CE7);
        }
        for (int i = 1; i <= 4; i++) {
            int lx = gx + (gw * i) / 5;
            g.fill(lx, gy + 2, lx + 1, gy + gh - 2, 0x226C5CE7);
        }

        int dispBps = Math.max(100, cr.currentMultBps());
        float mult = dispBps / 100.0f;
        float maxChartMult = Math.max(2.5f, mult * 1.25f);
        float progress =
                flying || crashed || cashedOut
                        ? Math.max(
                                0.06f,
                                Math.min(
                                        0.92f,
                                        (float)
                                                (Math.log(Math.max(1.01, mult))
                                                        / Math.log(Math.max(2.6, maxChartMult * 1.1)))))
                        : 0f;

        int curveCol =
                crashed
                        ? CasinoThemePalette.NEON_CRIMSON
                        : (dispBps >= 1000
                                ? CasinoThemePalette.GOLD_BRIGHT
                                : (dispBps >= 300
                                        ? CasinoThemePalette.NEON_EMERALD
                                        : CasinoThemePalette.NEON_CYAN));
        int fillCol = CasinoThemePalette.withAlpha(curveCol, 42);

        int plotLeft = gx + 8;
        int plotBottom = gy + gh - 10;
        int plotW = gw - 18;
        int plotH = gh - 20;
        if (progress > 0f) {
            int steps = 36;
            int prevX = plotLeft;
            int prevY = plotBottom;
            for (int s = 1; s <= steps; s++) {
                float t = s / (float) steps;
                float xFrac = t * progress;
                float yFrac = (float) Math.pow(t, 1.85) * Math.min(0.95f, (mult - 1.0f) / (maxChartMult - 1.0f));
                int cxPt = plotLeft + Math.round(xFrac * plotW);
                int cyPt = plotBottom - Math.round(yFrac * plotH);
                drawThickCurveSegment(g, prevX, prevY, cxPt, cyPt, plotBottom, curveCol, fillCol);
                prevX = cxPt;
                prevY = cyPt;
            }
            if (!crashed) {
                drawScaledItem(g, ICON_ROCKET, prevX - 6, prevY - 10, 0.85f);
            }
        }

        float bigScale = gw < 180 ? 1.80f : 2.20f;
        drawCenteredScaledText(g, formatMultBps(dispBps), gx + gw / 2, gy + gh / 2 - 20, bigScale, curveCol, true);
        String subPhase =
                flying
                        ? "⚡ 上昇中! [SPACE]で即利確!"
                        : (crashed
                                ? "💥 CRASHED @ " + formatMultBps(Math.max(100, cr.revealedCrashBps()))
                                : (cashedOut
                                        ? "💰 利確成功!! (爆発:"
                                                + formatMultBps(Math.max(100, cr.revealedCrashBps()))
                                                + ")"
                                        : "賭け金を選んで打ち上げよう!"));
        drawCenteredScaledText(
                g,
                trim(subPhase, Math.round((gw - 10) / 0.70f)),
                gx + gw / 2,
                gy + gh / 2 + 8,
                0.70f,
                crashed ? CasinoThemePalette.NEON_CRIMSON : CasinoThemePalette.INK_CREAM,
                true);

        // Right Control Panel (proportionally stacked, zero overlap down to gh=120)
        int rx = gx + gw + 4;
        g.fill(rx, gy, rx + ctrlW, gy + gh, CasinoThemePalette.PANEL_ELEVATED);
        g.outline(rx, gy, ctrlW, gh, CasinoThemePalette.GOLD_BORDER_DIM);
        drawScaledText(
                g, trim("自動利確 (AUTO)", Math.round((ctrlW - 8) / 0.68f)), rx + 4, gy + 4, 0.68f, CasinoThemePalette.GOLD, true);

        int bw = (ctrlW - 12) / 2;
        int bh = gh < 138 ? 13 : 16;
        int bgap = 2;
        int gridY = gy + 14;
        for (int i = 0; i < CRASH_AUTO_PRESETS.length; i++) {
            int colIdx = i % 2;
            int rowIdx = i / 2;
            int bx = rx + 4 + colIdx * (bw + 4);
            int by = gridY + rowIdx * (bh + bgap);
            int preset = CRASH_AUTO_PRESETS[i];
            boolean sel = cr.autoCashoutBps() == preset;
            drawNeonButton(
                    g,
                    bx,
                    by,
                    bw,
                    bh,
                    CRASH_AUTO_LABELS[i],
                    sel ? CasinoThemePalette.NEON_CYAN_DARK : CasinoThemePalette.PANEL_DARK,
                    sel ? CasinoThemePalette.NEON_CYAN : 0xFF3A2861,
                    sel ? CasinoThemePalette.INK_WHITE : CasinoThemePalette.INK_CREAM,
                    0.66f,
                    mouseX,
                    mouseY,
                    !flying,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.45f, 1.3f);
                        CasinoNetworking.crashAuto(preset);
                    });
        }

        int infoY = gridY + 3 * (bh + bgap) + 2;
        long activeStake = flying ? cr.stakeMinor() : snapshot.selectedBetMinor();
        long estPayout = Math.round(activeStake * (dispBps / 100.0));
        drawScaledText(g, "現在獲得額:", rx + 4, infoY, 0.62f, CasinoThemePalette.INK_MUTED, false);
        drawScaledText(
                g,
                trim(CasinoSnapshot.formatCoins(estPayout, snapshot.scale()) + " C", Math.round((ctrlW - 8) / 0.78f)),
                rx + 4,
                infoY + 8,
                0.78f,
                CasinoThemePalette.GOLD_BRIGHT,
                true);
        int ctaH = Math.min(28, Math.max(20, gh - (infoY - gy) - 29));
        int ctaY = gy + gh - ctaH - 4;
        if (infoY + 18 + 7 < ctaY) {
            drawScaledText(
                    g,
                    trim("★10x+ Mini-JP!", Math.round((ctrlW - 8) / 0.58f)),
                    rx + 4,
                    infoY + 18,
                    0.58f,
                    CasinoThemePalette.NEON_MAGENTA,
                    false);
        }

        if (flying) {
            float glow = reduceMotion ? 0.8f : (float) (0.55 + 0.45 * Math.sin(animTimeSec * 11.0));
            int bg =
                    CasinoThemePalette.lerpColor(
                            CasinoThemePalette.NEON_EMERALD_DARK, CasinoThemePalette.GOLD_DEEP, glow);
            drawNeonButton(
                    g,
                    rx + 4,
                    ctaY,
                    ctrlW - 8,
                    ctaH,
                    "⚡ 今すぐ利確!!",
                    bg,
                    CasinoThemePalette.GOLD_BRIGHT,
                    CasinoThemePalette.INK_WHITE,
                    0.80f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:entity.experience_orb.pickup", 0.8f, 1.5f);
                        CasinoNetworking.crashCashout();
                    });
        } else {
            drawNeonButton(
                    g,
                    rx + 4,
                    ctaY,
                    ctrlW - 8,
                    ctaH,
                    "🚀 打ち上げ!!",
                    CasinoThemePalette.NEON_CYAN_DARK,
                    CasinoThemePalette.NEON_CYAN,
                    CasinoThemePalette.INK_WHITE,
                    0.82f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:entity.firework_rocket.launch", 0.65f, 1.2f);
                        CasinoNetworking.crashStart(snapshot.selectedBetMinor(), cr.autoCashoutBps());
                    });
        }
    }

    // ------------------------ 3) NEON ROULETTE STAGE ------------------------

    private void renderRouletteStage(
            GuiGraphicsExtractor g,
            int sx,
            int sy,
            int sw,
            int sh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        RouletteView rv = snapshot.roulette() == null ? RouletteView.IDLE : snapshot.roulette();
        boolean spinning = "SPINNING".equals(rv.phase());

        // History Strip (index 0 = newest from server addFirst)
        int hx = sx + 5;
        int hy = sy + 3;
        drawScaledText(g, "出目:", hx, hy + 3, 0.64f, CasinoThemePalette.INK_MUTED, false);
        int px = hx + 22;
        List<Integer> hist = rv.historyNumbers();
        int histLimit = Math.min(hist.size(), 12);
        for (int i = 0; i < histLimit; i++) {
            int num = hist.get(i);
            if (px + 17 > sx + sw - 5) break;
            int bg = pocketColorArgb(num);
            g.fill(px, hy, px + 17, hy + 12, bg);
            g.outline(px, hy, 17, 12, CasinoThemePalette.GOLD_BORDER_DIM);
            drawCenteredScaledText(
                    g, Integer.toString(num), px + 8, hy + 3, 0.66f, CasinoThemePalette.INK_WHITE, true);
            px += 19;
        }

        // 37-Pocket Neon Wheel Tape
        int wx = sx + 5;
        int wy = sy + 17;
        int ww = sw - 10;
        int wh = sh < 160 ? 30 : 36;
        g.fill(wx, wy, wx + ww, wy + wh, 0xFF0A0618);
        g.outline(wx, wy, ww, wh, CasinoThemePalette.GOLD);

        int cellW = 26;
        float wheelPos = computeRouletteWheelPos(rv, reduceMotion);
        int centerX = wx + ww / 2;

        g.enableScissor(wx + 1, wy + 1, wx + ww - 1, wy + wh - 1);
        try {
            int baseIdx = (int) Math.floor(wheelPos);
            float frac = wheelPos - baseIdx;
            int visibleHalf = (ww / cellW) / 2 + 2;
            for (int off = -visibleHalf; off <= visibleHalf; off++) {
                int idx = Math.floorMod(baseIdx + off, WHEEL_ORDER.length);
                int num = WHEEL_ORDER[idx];
                int cx0 = centerX + Math.round((off - frac) * cellW) - cellW / 2;
                int bg = pocketColorArgb(num);
                g.fill(cx0 + 1, wy + 4, cx0 + cellW - 1, wy + wh - 4, bg);
                g.outline(cx0 + 1, wy + 4, cellW - 2, wh - 8, CasinoThemePalette.GOLD_BORDER_DIM);
                drawCenteredScaledText(
                        g,
                        Integer.toString(num),
                        cx0 + cellW / 2,
                        wy + (wh - 7) / 2,
                        0.88f,
                        CasinoThemePalette.INK_WHITE,
                        true);
            }
        } finally {
            g.disableScissor();
        }
        g.fill(centerX - 1, wy, centerX + 1, wy + wh, CasinoThemePalette.GOLD_BRIGHT);
        g.fill(centerX - 4, wy + 1, centerX + 4, wy + 4, CasinoThemePalette.GOLD_BRIGHT);
        g.fill(centerX - 4, wy + wh - 4, centerX + 4, wy + wh - 1, CasinoThemePalette.GOLD_BRIGHT);

        // Vegas Emerald Felt Betting Board (strictly fitted to fh)
        int fx = sx + 5;
        int fy = wy + wh + 4;
        int fw = sw - 10;
        int fh = Math.max(76, (sy + sh - 4) - fy);
        g.fill(fx, fy, fx + fw, fy + fh, CasinoThemePalette.FELT_EMERALD);
        g.outline(fx, fy, fw, fh, CasinoThemePalette.GOLD_DEEP);

        int gap = 3;
        int vgap = 3;
        int r1H = Math.min(23, Math.max(18, (fh - 8 - vgap * 2) / 3));
        int r2H = r1H;
        int r1Y = fy + 4;
        int r2Y = r1Y + r1H + vgap;
        int r3Y = r2Y + r2H + vgap;
        int r3H = Math.max(20, (fy + fh - 4) - r3Y);

        String[][] row1 = {
            {"RED", "赤 2x"},
            {"BLACK", "黒 2x"},
            {"EVEN", "偶数"},
            {"ODD", "奇数"},
            {"LOW", "1-18"},
            {"HIGH", "19-36"}
        };
        int r1W = (fw - 8 - gap * 5) / 6;
        for (int i = 0; i < row1.length; i++) {
            String code = row1[i][0];
            boolean sel = code.equalsIgnoreCase(selectedRouletteBet);
            int bx = fx + 4 + i * (r1W + gap);
            int baseBg =
                    "RED".equals(code)
                            ? 0xFF7A1522
                            : ("BLACK".equals(code) ? 0xFF191528 : CasinoThemePalette.FELT_EMERALD_INNER);
            drawNeonButton(
                    g,
                    bx,
                    r1Y,
                    r1W,
                    r1H,
                    row1[i][1],
                    sel ? CasinoThemePalette.GOLD_DEEP : baseBg,
                    sel ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD_BORDER_DIM,
                    CasinoThemePalette.INK_WHITE,
                    0.68f,
                    mouseX,
                    mouseY,
                    !spinning,
                    () -> {
                        selectedRouletteBet = code;
                        playUiSound("minecraft:ui.button.click", 0.45f, 1.25f);
                    });
        }

        String[][] row2 = {
            {"DOZEN_1", "1-12 (3x)"},
            {"DOZEN_2", "13-24 (3x)"},
            {"DOZEN_3", "25-36 (3x)"},
            {"GREEN_ZERO", "0 緑 (36x)"}
        };
        int r2W = (fw - 8 - gap * 3) / 4;
        for (int i = 0; i < row2.length; i++) {
            String code = row2[i][0];
            boolean sel = code.equalsIgnoreCase(selectedRouletteBet);
            int bx = fx + 4 + i * (r2W + gap);
            int baseBg = "GREEN_ZERO".equals(code) ? 0xFF0A5C35 : CasinoThemePalette.FELT_EMERALD_INNER;
            drawNeonButton(
                    g,
                    bx,
                    r2Y,
                    r2W,
                    r2H,
                    row2[i][1],
                    sel ? CasinoThemePalette.GOLD_DEEP : baseBg,
                    sel ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD_BORDER_DIM,
                    CasinoThemePalette.INK_WHITE,
                    0.66f,
                    mouseX,
                    mouseY,
                    !spinning,
                    () -> {
                        selectedRouletteBet = code;
                        playUiSound("minecraft:ui.button.click", 0.45f, 1.3f);
                    });
        }

        int leftW = (fw - 12) / 2;
        int pBg = pocketColorArgb(selectedRouletteNumber);
        g.fill(fx + 4, r3Y, fx + 4 + leftW, r3Y + r3H, CasinoThemePalette.PANEL_DARK);
        g.outline(
                fx + 4,
                r3Y,
                leftW,
                r3H,
                "STRAIGHT".equals(selectedRouletteBet)
                        ? CasinoThemePalette.GOLD_BRIGHT
                        : CasinoThemePalette.GOLD_BORDER_DIM);
        int arrW = leftW < 130 ? 15 : 18;
        int numW = leftW < 130 ? 20 : 24;
        int innerH = Math.max(14, r3H - 6);
        int innerY = r3Y + (r3H - innerH) / 2;
        drawNeonButton(
                g,
                fx + 6,
                innerY,
                arrW,
                innerH,
                "◀",
                CasinoThemePalette.PANEL_ELEVATED,
                CasinoThemePalette.GOLD_BORDER_DIM,
                CasinoThemePalette.INK_WHITE,
                0.76f,
                mouseX,
                mouseY,
                !spinning,
                () -> {
                    selectedRouletteNumber = Math.floorMod(selectedRouletteNumber - 1, 37);
                    selectedRouletteBet = "STRAIGHT";
                    playUiSound("minecraft:ui.button.click", 0.4f, 1.1f);
                });
        int numX = fx + 8 + arrW;
        g.fill(numX, innerY, numX + numW, innerY + innerH, pBg);
        g.outline(numX, innerY, numW, innerH, CasinoThemePalette.GOLD);
        drawCenteredScaledText(
                g,
                Integer.toString(selectedRouletteNumber),
                numX + numW / 2,
                innerY + Math.max(2, (innerH - 7) / 2),
                0.82f,
                CasinoThemePalette.INK_WHITE,
                true);
        int arr2X = numX + numW + 2;
        drawNeonButton(
                g,
                arr2X,
                innerY,
                arrW,
                innerH,
                "▶",
                CasinoThemePalette.PANEL_ELEVATED,
                CasinoThemePalette.GOLD_BORDER_DIM,
                CasinoThemePalette.INK_WHITE,
                0.76f,
                mouseX,
                mouseY,
                !spinning,
                () -> {
                    selectedRouletteNumber = (selectedRouletteNumber + 1) % 37;
                    selectedRouletteBet = "STRAIGHT";
                    playUiSound("minecraft:ui.button.click", 0.4f, 1.2f);
                });
        int strX = arr2X + arrW + 3;
        int strW = Math.max(30, (fx + 4 + leftW) - strX - 2);
        drawNeonButton(
                g,
                strX,
                innerY,
                strW,
                innerH,
                "一点 36x",
                "STRAIGHT".equals(selectedRouletteBet)
                        ? CasinoThemePalette.NEON_MAGENTA_DARK
                        : CasinoThemePalette.PANEL_ELEVATED,
                "STRAIGHT".equals(selectedRouletteBet)
                        ? CasinoThemePalette.NEON_MAGENTA
                        : CasinoThemePalette.GOLD_BORDER_DIM,
                CasinoThemePalette.INK_WHITE,
                0.66f,
                mouseX,
                mouseY,
                !spinning,
                () -> {
                    selectedRouletteBet = "STRAIGHT";
                    playUiSound("minecraft:ui.button.click", 0.45f, 1.35f);
                });

        int spinX = fx + 8 + leftW;
        int spinW = fw - 12 - leftW;
        String spinLbl = spinning ? "🎡 回転中…" : "🎡 スピン!! (" + rouletteBetShortLabel() + ")";
        drawNeonButton(
                g,
                spinX,
                r3Y,
                spinW,
                r3H,
                spinLbl,
                spinning ? CasinoThemePalette.PANEL_DARK : CasinoThemePalette.NEON_EMERALD_DARK,
                spinning ? CasinoThemePalette.GOLD_BORDER_DIM : CasinoThemePalette.NEON_EMERALD,
                CasinoThemePalette.INK_WHITE,
                0.78f,
                mouseX,
                mouseY,
                !spinning,
                () -> {
                    playUiSound("minecraft:block.note_block.pling", 0.65f, 1.25f);
                    CasinoNetworking.rouletteSpin(
                            selectedRouletteBet,
                            snapshot.selectedBetMinor(),
                            selectedRouletteNumber);
                });
    }

    private float computeRouletteWheelPos(RouletteView rv, boolean reduceMotion) {
        int winIdx = indexOfPocket(rv.winningNumber() >= 0 ? rv.winningNumber() : 0);
        if ("SPINNING".equals(rv.phase())) {
            if (reduceMotion) {
                return (float) Math.floorMod(rv.spinSeed(), WHEEL_ORDER.length);
            }
            long elapsed = Math.max(0L, System.currentTimeMillis() - rouletteSpinStartMs);
            float t = Math.min(1.0f, elapsed / 1700.0f);
            float eased = 1.0f - (float) Math.pow(1.0 - t, 3.0);
            float startIdx = (float) Math.floorMod(rv.spinSeed() * 7L, WHEEL_ORDER.length);
            float totalRevs =
                    WHEEL_ORDER.length * 2.0f + ((winIdx - startIdx + WHEEL_ORDER.length) % WHEEL_ORDER.length);
            return startIdx + totalRevs * eased;
        }
        return winIdx;
    }

    // ------------------------ 4) VIP BLACKJACK STAGE ------------------------

    private void renderBlackjackStage(
            GuiGraphicsExtractor g, int sx, int sy, int sw, int sh, int mouseX, int mouseY) {
        BlackjackView bj = snapshot.blackjack() == null ? BlackjackView.IDLE : snapshot.blackjack();
        int fx = sx + 4;
        int fy = sy + 4;
        int fw = sw - 8;
        int fh = sh - 8;
        g.fill(fx, fy, fx + fw, fy + fh, CasinoThemePalette.FELT_EMERALD);
        g.outline(fx, fy, fw, fh, CasinoThemePalette.GOLD);
        g.outline(fx + 2, fy + 2, fw - 4, fh - 4, CasinoThemePalette.GOLD_BORDER_DIM);

        int actH = fh < 152 ? 20 : 24;
        int actY = fy + fh - actH - 4;
        int midH = 12;
        int cardH = Math.min(44, Math.max(32, (actY - fy - midH - 18) / 2));
        int cardW = Math.max(24, Math.round(cardH * 0.72f));
        int dealerY = fy + 5;
        int midY = dealerY + cardH + 4;
        int playerY = midY + midH + 4;
        int cardsStartX = fx + 62;
        int cardsAvailW = Math.max(cardW, (fx + fw - 8) - cardsStartX);

        // Dealer Hand Row
        drawScaledText(g, "DEALER", fx + 8, dealerY + 2, 0.74f, CasinoThemePalette.GOLD, true);
        boolean hideHole = "PLAYING".equals(bj.phase()) || "INSURANCE".equals(bj.phase());
        String dealerScore =
                bj.dealerCards().isEmpty()
                        ? "—"
                        : (hideHole ? bj.dealerVisibleTotal() + "+?" : Integer.toString(bj.dealerVisibleTotal()));
        drawScorePill(g, fx + 8, dealerY + 14, 46, 15, dealerScore, CasinoThemePalette.PANEL_DARK, CasinoThemePalette.GOLD);
        drawCardRow(g, cardsStartX, dealerY, bj.dealerCards(), cardW, cardH, cardsAvailW);

        // Center Vegas Table Ribbon
        g.fill(fx + 8, midY, fx + fw - 8, midY + midH, 0x55000000);
        String ribbon =
                !bj.outcomeLabel().isBlank()
                        ? "★ " + bj.outcomeLabel() + " ★"
                        : "BLACKJACK 3:2 · FEVER中BJで +25% Mini-JP!";
        int ribbonCol = !bj.outcomeLabel().isBlank() ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD;
        drawCenteredScaledText(
                g, trim(ribbon, Math.round((fw - 20) / 0.68f)), fx + fw / 2, midY + 3, 0.68f, ribbonCol, true);

        // Player Hand Row
        drawScaledText(g, "PLAYER", fx + 8, playerY + 2, 0.74f, CasinoThemePalette.NEON_CYAN, true);
        String playerScore =
                bj.playerCards().isEmpty()
                        ? "—"
                        : (bj.playerTotal() + (bj.playerSoft() ? "(S)" : ""));
        int pCol =
                bj.playerTotal() > 21
                        ? CasinoThemePalette.NEON_CRIMSON
                        : (bj.playerTotal() == 21 ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.NEON_CYAN);
        drawScorePill(g, fx + 8, playerY + 14, 46, 15, playerScore, CasinoThemePalette.PANEL_DARK, pCol);
        if (bj.doubled() && playerY + 31 < actY - 2) {
            drawScaledText(g, "DOUBLE x2", fx + 8, playerY + 31, 0.56f, CasinoThemePalette.NEON_MAGENTA, true);
        }
        drawCardRow(g, cardsStartX, playerY, bj.playerCards(), cardW, cardH, cardsAvailW);

        // Bottom Action Bar (proportionally fitted inside fw)
        String phase = nonBlank(bj.phase(), "IDLE");
        if ("INSURANCE".equals(phase)) {
            int gap = 8;
            int bw = Math.min(114, (fw - 16 - gap) / 2);
            int bx0 = fx + (fw - (bw * 2 + gap)) / 2;
            drawNeonButton(
                    g,
                    bx0,
                    actY,
                    bw,
                    actH,
                    "🛡 保険に入る (2:1)",
                    CasinoThemePalette.GOLD_DEEP,
                    CasinoThemePalette.GOLD_BRIGHT,
                    CasinoThemePalette.INK_WHITE,
                    0.72f,
                    mouseX,
                    mouseY,
                    true,
                    () -> CasinoNetworking.bjAction("BJ_INSURANCE"));
            drawNeonButton(
                    g,
                    bx0 + bw + gap,
                    actY,
                    bw,
                    actH,
                    "✖ 保険なし",
                    CasinoThemePalette.PANEL_ELEVATED,
                    CasinoThemePalette.GOLD_BORDER_DIM,
                    CasinoThemePalette.INK_CREAM,
                    0.72f,
                    mouseX,
                    mouseY,
                    true,
                    () -> CasinoNetworking.bjAction("BJ_NO_INSURANCE"));
        } else if ("PLAYING".equals(phase)) {
            int gap = 4;
            int bw = Math.min(72, (fw - 12 - gap * 3) / 4);
            int totalW = bw * 4 + gap * 3;
            int bx = fx + (fw - totalW) / 2;
            drawNeonButton(
                    g,
                    bx,
                    actY,
                    bw,
                    actH,
                    "＋ ヒット",
                    CasinoThemePalette.NEON_CYAN_DARK,
                    CasinoThemePalette.NEON_CYAN,
                    CasinoThemePalette.INK_WHITE,
                    0.74f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.55f, 1.3f);
                        CasinoNetworking.bjAction("BJ_HIT");
                    });
            drawNeonButton(
                    g,
                    bx + (bw + gap),
                    actY,
                    bw,
                    actH,
                    "✋ スタンド",
                    CasinoThemePalette.GOLD_DEEP,
                    CasinoThemePalette.GOLD_BRIGHT,
                    CasinoThemePalette.INK_WHITE,
                    0.74f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.55f, 1.05f);
                        CasinoNetworking.bjAction("BJ_STAND");
                    });
            drawNeonButton(
                    g,
                    bx + (bw + gap) * 2,
                    actY,
                    bw,
                    actH,
                    "×2 ダブル",
                    bj.canDouble() ? CasinoThemePalette.NEON_MAGENTA_DARK : CasinoThemePalette.PANEL_DARK,
                    bj.canDouble() ? CasinoThemePalette.NEON_MAGENTA : 0xFF33264D,
                    bj.canDouble() ? CasinoThemePalette.INK_WHITE : CasinoThemePalette.INK_MUTED,
                    0.72f,
                    mouseX,
                    mouseY,
                    bj.canDouble(),
                    () -> CasinoNetworking.bjAction("BJ_DOUBLE"));
            drawNeonButton(
                    g,
                    bx + (bw + gap) * 3,
                    actY,
                    bw,
                    actH,
                    "🏳 降参",
                    bj.canSurrender() ? CasinoThemePalette.NEON_CRIMSON_DARK : CasinoThemePalette.PANEL_DARK,
                    bj.canSurrender() ? CasinoThemePalette.NEON_CRIMSON : 0xFF33264D,
                    bj.canSurrender() ? CasinoThemePalette.INK_WHITE : CasinoThemePalette.INK_MUTED,
                    0.72f,
                    mouseX,
                    mouseY,
                    bj.canSurrender(),
                    () -> CasinoNetworking.bjAction("BJ_SURRENDER"));
        } else {
            int bw = Math.min(176, fw - 24);
            int bx = fx + (fw - bw) / 2;
            drawNeonButton(
                    g,
                    bx,
                    actY,
                    bw,
                    actH,
                    "🃏 カードを配る (DEAL)",
                    CasinoThemePalette.GOLD_DEEP,
                    CasinoThemePalette.GOLD_BRIGHT,
                    CasinoThemePalette.INK_WHITE,
                    0.82f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.6f, 1.35f);
                        CasinoNetworking.bjDeal(snapshot.selectedBetMinor());
                    });
        }
    }

    private void drawCardRow(
            GuiGraphicsExtractor g, int startX, int y, List<Integer> cards, int cw, int ch, int availW) {
        if (cards == null || cards.isEmpty()) {
            g.outline(startX, y, cw, ch, 0x44FFD24A);
            if (startX + cw + 4 + cw <= startX + availW) {
                g.outline(startX + cw + 4, y, cw, ch, 0x44FFD24A);
            }
            return;
        }
        int step =
                cards.size() <= 1
                        ? cw + 4
                        : Math.min(cw + 4, Math.max(12, (availW - cw) / (cards.size() - 1)));
        int x = startX;
        for (int i = 0; i < cards.size(); i++) {
            drawPlayingCard(g, x, y, cw, ch, cards.get(i));
            x += step;
        }
    }

    private void drawPlayingCard(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int packed) {
        g.fill(x + 2, y + 2, x + w + 2, y + h + 2, CasinoThemePalette.CARD_SHADOW);
        if (packed <= 0) {
            g.fill(x, y, x + w, y + h, CasinoThemePalette.CARD_BACK_BLUE);
            g.outline(x, y, w, h, CasinoThemePalette.CARD_BACK_GOLD);
            g.outline(x + 3, y + 3, w - 6, h - 6, CasinoThemePalette.GOLD_BORDER_DIM);
            drawCenteredScaledText(g, "✦", x + w / 2, y + h / 2 - 5, 1.1f, CasinoThemePalette.GOLD_BRIGHT, true);
            return;
        }
        int suitOrd = (packed >>> 4) & 0x3;
        int rank = packed & 0xF;
        boolean red = suitOrd == 1 || suitOrd == 2;
        String rankStr =
                switch (rank) {
                    case 1 -> "A";
                    case 11 -> "J";
                    case 12 -> "Q";
                    case 13 -> "K";
                    default -> Integer.toString(rank);
                };
        String suitStr =
                switch (suitOrd) {
                    case 0 -> "♠";
                    case 1 -> "♥";
                    case 2 -> "♦";
                    default -> "♣";
                };
        int ink = red ? CasinoThemePalette.CARD_RED : CasinoThemePalette.CARD_BLACK;
        g.fill(x, y, x + w, y + h, CasinoThemePalette.CARD_IVORY);
        g.outline(x, y, w, h, CasinoThemePalette.GOLD_DEEP);
        drawScaledText(g, rankStr, x + 3, y + 2, 0.80f, ink, false);
        drawScaledText(g, suitStr, x + 3, y + 10, 0.72f, ink, false);
        drawCenteredScaledText(g, suitStr, x + w / 2, y + h / 2 - 4, 1.35f, ink, false);
        drawScaledText(g, rankStr, x + w - 8, y + h - 9, 0.68f, ink, false);
    }

    // ------------------------ 5) NEON SLOT STAGE ------------------------

    private void renderSlotStage(
            GuiGraphicsExtractor g,
            int sx,
            int sy,
            int sw,
            int sh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        SlotView sl = snapshot.slot() == null ? SlotView.IDLE : snapshot.slot();
        boolean spinning = "SPINNING".equals(sl.phase());
        long elapsedMs = spinning ? Math.max(0L, System.currentTimeMillis() - slotSpinStartMs) : 9999L;

        int tw = Math.min(104, Math.max(82, (sw * 30) / 100));
        int machW = sw - tw - 14;
        int mx = sx + 5;
        int my = sy + 5;
        int mh = sh - 10;
        g.fill(mx, my, mx + machW, my + mh, 0xFF0C061A);
        int machRim =
                sl.peka() && !reduceMotion
                        ? CasinoThemePalette.rainbowArgb(animTimeSec * 0.9f, 1.0f, 1.0f, 255)
                        : (sl.peka() ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD);
        g.outline(mx, my, machW, mh, machRim);

        drawCenteredScaledText(
                g,
                trim(sl.peka() ? "⚡⚡ GOGO CHANCE!! ⚡⚡" : "★ NEON 3-REEL JACKPOT ★", Math.round((machW - 10) / 0.80f)),
                mx + machW / 2,
                my + 5,
                0.80f,
                sl.peka() ? CasinoThemePalette.NEON_MAGENTA : CasinoThemePalette.GOLD_BRIGHT,
                true);

        int[] targetReels = {clampSym(sl.reel0()), clampSym(sl.reel1()), clampSym(sl.reel2())};
        long[] lockMs = {450L, 880L, sl.peka() ? 1850L : 1280L};
        int reelGap = 5;
        int rw = (machW - 12 - reelGap * 2) / 3;
        int ry = my + 19;
        int rh = Math.min(88, Math.max(66, mh - 40));
        int rx0 = mx + 6;
        g.fill(
                mx + 3,
                ry + rh / 2 - 1,
                mx + machW - 3,
                ry + rh / 2 + 1,
                CasinoThemePalette.withAlpha(CasinoThemePalette.GOLD, 170));

        float iconScale = Math.min(2.20f, Math.max(1.20f, (rw - 8) / 16.0f));
        int iconPx = Math.round(16 * iconScale);
        for (int i = 0; i < 3; i++) {
            int rx = rx0 + i * (rw + reelGap);
            boolean locked = !spinning || reduceMotion || elapsedMs >= lockMs[i];
            int sym =
                    locked
                            ? targetReels[i]
                            : Math.floorMod((int) (elapsedMs / 65L) + i * 3, SLOT_ICONS.length);
            int accent = SLOT_ACCENTS[sym];
            g.fill(rx, ry, rx + rw, ry + rh, CasinoThemePalette.PANEL_ELEVATED);
            g.outline(rx, ry, rw, rh, locked ? accent : CasinoThemePalette.GOLD_BORDER_DIM);
            int iyOffset = locked || reduceMotion ? 0 : (int) ((elapsedMs / 16L) % 6) - 3;
            int iconY = ry + Math.max(4, (rh - 22 - iconPx) / 2) + iyOffset;
            drawScaledItem(g, SLOT_ICONS[sym], rx + (rw - iconPx) / 2, iconY, iconScale);
            drawCenteredScaledText(
                    g,
                    trim(SLOT_NAMES[sym], Math.round((rw - 4) / 0.66f)),
                    rx + rw / 2,
                    ry + rh - 19,
                    0.66f,
                    CasinoThemePalette.INK_WHITE,
                    true);
            drawCenteredScaledText(
                    g, SLOT_MULTS[sym], rx + rw / 2, ry + rh - 10, 0.70f, accent, true);
        }

        int infoY = ry + rh + 5;
        String botLine;
        if (spinning) {
            botLine = sl.peka() ? "⚡ 第3リール激アツ回転中!!" : "🎰 リール回転中…";
        } else if (sl.profitMultiplier() > 0) {
            botLine = "💰 3揃い成立!! ×" + sl.profitMultiplier() + " 配当!";
        } else if (!sl.ticketBonusLabel().isBlank()) {
            botLine = "🎫 ボーナス: " + sl.ticketBonusLabel();
        } else {
            botLine = "トーテム×3で100% JP / 金×3で25% JP!";
        }
        drawCenteredScaledText(
                g,
                trim(botLine, Math.round((machW - 10) / 0.68f)),
                mx + machW / 2,
                infoY + 2,
                0.68f,
                sl.profitMultiplier() > 0 ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.INK_CREAM,
                true);

        // Right Control Tower (strictly non-overlapping down to mh=136)
        int tx = mx + machW + 4;
        g.fill(tx, my, tx + tw, my + mh, CasinoThemePalette.PANEL_ELEVATED);
        g.outline(tx, my, tw, mh, CasinoThemePalette.GOLD_BORDER_DIM);

        int lampY = my + 4;
        int lampH = mh < 150 ? 22 : 28;
        boolean lampLit = sl.peka();
        float lampPulse = reduceMotion ? 1.0f : (float) (0.65 + 0.35 * Math.sin(animTimeSec * 14.0));
        int lampBg =
                lampLit
                        ? CasinoThemePalette.lerpColor(
                                CasinoThemePalette.NEON_MAGENTA_DARK, CasinoThemePalette.NEON_MAGENTA, lampPulse)
                        : 0xFF1A0D29;
        g.fill(tx + 4, lampY, tx + tw - 4, lampY + lampH, lampBg);
        g.outline(tx + 4, lampY, tw - 8, lampH, lampLit ? CasinoThemePalette.GOLD_BRIGHT : 0xFF6B4F94);
        drawCenteredScaledText(
                g,
                trim(lampLit ? "⚡ GOGO!! ⚡" : "GOGO LAMP", Math.round((tw - 10) / 0.78f)),
                tx + tw / 2,
                lampY + Math.max(4, (lampH - 7) / 2),
                0.78f,
                lampLit ? CasinoThemePalette.GOLD_BRIGHT : 0xFFB8A6D9,
                true);

        int spinH = mh < 150 ? 24 : 30;
        int spinY = my + mh - spinH - 4;
        int ptY = lampY + lampH + 4;
        int ptAvail = Math.max(36, (spinY - 3) - ptY);
        String[] ptRows = {
            "トーテム 50x+JP",
            "金ブロック 20x+JP",
            "ダイヤ 12x",
            "花火 10x",
            "ベル 8x",
            "エメ4x/リンゴ2x"
        };
        int ptStep = Math.max(8, Math.min(11, ptAvail / ptRows.length));
        for (int i = 0; i < ptRows.length; i++) {
            int py = ptY + i * ptStep;
            if (py + 6 > spinY - 2) break;
            int col =
                    i == 0
                            ? CasinoThemePalette.GOLD_BRIGHT
                            : (i == 1 ? CasinoThemePalette.GOLD : CasinoThemePalette.INK_CREAM);
            drawScaledText(
                    g, trim(ptRows[i], Math.round((tw - 10) / 0.60f)), tx + 5, py, 0.60f, col, i < 2);
        }

        drawNeonButton(
                g,
                tx + 4,
                spinY,
                tw - 8,
                spinH,
                spinning ? "回転中…" : "🎰 SPIN!!",
                spinning ? CasinoThemePalette.PANEL_DARK : CasinoThemePalette.NEON_MAGENTA_DARK,
                spinning ? CasinoThemePalette.GOLD_BORDER_DIM : CasinoThemePalette.GOLD_BRIGHT,
                CasinoThemePalette.INK_WHITE,
                0.86f,
                mouseX,
                mouseY,
                !spinning,
                () -> {
                    playUiSound("minecraft:ui.button.click", 0.65f, 1.15f);
                    CasinoNetworking.slotSpin(snapshot.selectedBetMinor());
                });
    }

    // ------------------------ 6) COINFLIP STAGE ------------------------

    private void renderCoinflipStage(
            GuiGraphicsExtractor g,
            int sx,
            int sy,
            int sw,
            int sh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        CoinflipView cf = snapshot.coinflip() == null ? CoinflipView.IDLE : snapshot.coinflip();
        boolean flipping = "FLIPPING".equals(cf.phase());
        int centerX = sx + sw / 2;
        drawCenteredScaledText(
                g,
                trim("🪙 NEON COINFLIP — 98% RTP (勝利で 1.96x 即時配当!)", Math.round((sw - 12) / 0.74f)),
                centerX,
                sy + 5,
                0.74f,
                CasinoThemePalette.GOLD_BRIGHT,
                true);

        // Compute bottom-up bands so Coin, Result, Buttons, and PvP strip NEVER overlap
        int pvpH = 22;
        int pvpY = sy + sh - pvpH - 4;
        int btnH = sh < 160 ? 24 : 30;
        int btnY = pvpY - btnH - 4;
        int resY = btnY - 12;
        int coinTop = sy + 17;
        int coinBot = resY - 3;
        int rad = Math.min(27, Math.max(16, (coinBot - coinTop) / 2));
        int centerY = (coinTop + coinBot) / 2;

        float flipAngle = 0f;
        boolean showSun;
        if (flipping && !reduceMotion) {
            float elapsedSec = (System.currentTimeMillis() - coinflipStartMs) / 1000f;
            flipAngle = elapsedSec * 16.0f;
            showSun = Math.cos(flipAngle) >= 0.0;
        } else {
            int side = cf.resultSide() >= 0 ? cf.resultSide() : cf.chosenSide();
            showSun = side == 0;
        }
        float widthScale = flipping && !reduceMotion ? Math.max(0.14f, Math.abs((float) Math.cos(flipAngle))) : 1.0f;
        int halfW = Math.max(4, Math.round(rad * widthScale));
        int coinOuter = showSun ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.NEON_CYAN;
        int coinInner = showSun ? CasinoThemePalette.GOLD_DEEP : CasinoThemePalette.NEON_CYAN_DARK;
        g.fill(centerX - halfW - 2, centerY - rad + 4, centerX + halfW + 2, centerY + rad - 4, coinOuter);
        g.fill(centerX - halfW + 2, centerY - rad, centerX + halfW - 2, centerY + rad, coinOuter);
        g.fill(centerX - halfW + 2, centerY - rad + 4, centerX + halfW - 2, centerY + rad - 4, coinInner);
        if (widthScale > 0.35f) {
            float lblScale = rad < 22 ? 0.90f : 1.12f;
            drawCenteredScaledText(
                    g, showSun ? "☀ 表" : "🌙 裏", centerX, centerY - 5, lblScale, CasinoThemePalette.INK_WHITE, true);
        }

        String resText;
        if (flipping) {
            resText = "コイン回転中…";
        } else if ("RESULT".equals(cf.phase()) && cf.resultSide() >= 0) {
            boolean won = cf.resultSide() == cf.chosenSide();
            resText =
                    (cf.resultSide() == 0 ? "結果: ☀ 表" : "結果: 🌙 裏")
                            + (won ? "  ★ WIN! (1.96x) ★" : "  — 次で取り戻そう!");
        } else {
            resText = "表か裏を選んで即コイン勝負!";
        }
        drawCenteredScaledText(
                g,
                trim(resText, Math.round((sw - 12) / 0.74f)),
                centerX,
                resY,
                0.74f,
                CasinoThemePalette.INK_CREAM,
                true);

        int btnGap = 10;
        int btnW = (sw - 16 - btnGap) / 2;
        drawNeonButton(
                g,
                sx + 8,
                btnY,
                btnW,
                btnH,
                "☀ 表 (SUN) 1.96x",
                CasinoThemePalette.GOLD_DEEP,
                CasinoThemePalette.GOLD_BRIGHT,
                CasinoThemePalette.INK_WHITE,
                0.76f,
                mouseX,
                mouseY,
                !flipping,
                () -> {
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.3f);
                    CasinoNetworking.coinflipSolo(snapshot.selectedBetMinor(), 0);
                });
        drawNeonButton(
                g,
                sx + 8 + btnW + btnGap,
                btnY,
                btnW,
                btnH,
                "🌙 裏 (MOON) 1.96x",
                CasinoThemePalette.NEON_CYAN_DARK,
                CasinoThemePalette.NEON_CYAN,
                CasinoThemePalette.INK_WHITE,
                0.76f,
                mouseX,
                mouseY,
                !flipping,
                () -> {
                    playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.15f);
                    CasinoNetworking.coinflipSolo(snapshot.selectedBetMinor(), 1);
                });

        g.fill(sx + 8, pvpY, sx + sw - 8, pvpY + pvpH, CasinoThemePalette.PANEL_ELEVATED);
        g.outline(sx + 8, pvpY, sw - 16, pvpH, CasinoThemePalette.NEON_PURPLE);
        if (cf.pvpIncomingName() != null && !cf.pvpIncomingName().isBlank()) {
            String pvpMsg =
                    "⚔ " + cf.pvpIncomingName() + " から "
                            + CasinoSnapshot.formatCoins(cf.pvpIncomingMinor(), snapshot.scale())
                            + " C のPvP挑戦!";
            drawScaledText(
                    g,
                    trim(pvpMsg, Math.round((sw - 120) / 0.70f)),
                    sx + 13,
                    pvpY + 7,
                    0.70f,
                    CasinoThemePalette.GOLD_BRIGHT,
                    true);
            drawNeonButton(
                    g,
                    sx + sw - 102,
                    pvpY + 3,
                    44,
                    pvpH - 6,
                    "承諾",
                    CasinoThemePalette.NEON_EMERALD_DARK,
                    CasinoThemePalette.NEON_EMERALD,
                    CasinoThemePalette.INK_WHITE,
                    0.72f,
                    mouseX,
                    mouseY,
                    true,
                    () -> CasinoNetworking.coinflipPvp(true));
            drawNeonButton(
                    g,
                    sx + sw - 54,
                    pvpY + 3,
                    44,
                    pvpH - 6,
                    "辞退",
                    CasinoThemePalette.NEON_CRIMSON_DARK,
                    CasinoThemePalette.NEON_CRIMSON,
                    CasinoThemePalette.INK_WHITE,
                    0.72f,
                    mouseX,
                    mouseY,
                    true,
                    () -> CasinoNetworking.coinflipPvp(false));
        } else {
            drawCenteredScaledText(
                    g,
                    trim("PvP対戦: /coinflip <相手名> <金額> で友達と直接勝負!", Math.round((sw - 24) / 0.68f)),
                    centerX,
                    pvpY + 7,
                    0.68f,
                    CasinoThemePalette.INK_MUTED,
                    false);
        }
    }

    // ======================== Footer Universal Bet Deck ========================

    private void renderFooterBetDeck(
            GuiGraphicsExtractor g,
            int fx,
            int fy,
            int fw,
            int fh,
            int mouseX,
            int mouseY,
            boolean reduceMotion) {
        g.fill(fx, fy, fx + fw, fy + fh, CasinoThemePalette.FOOTER_BG);
        g.outline(fx, fy, fw, fh, CasinoThemePalette.GOLD_BORDER_DIM);

        int betLblW = Math.min(104, Math.max(74, (fw * 24) / 100));
        String betTxt =
                "賭け金: " + CasinoSnapshot.formatCoins(snapshot.selectedBetMinor(), snapshot.scale()) + " C";
        drawScaledText(
                g,
                trim(betTxt, Math.round((betLblW - 4) / 0.76f)),
                fx + 6,
                fy + 6,
                0.76f,
                CasinoThemePalette.GOLD_BRIGHT,
                true);

        int btnsStartX = fx + 6 + betLblW + 4;
        int btnsAvailW = (fx + fw - 5) - btnsStartX;
        int gap = 2;
        int groupGap = 4;
        int unitW = Math.min(34, Math.max(22, (btnsAvailW - gap * 6 - groupGap) / 8));
        int chipH = 15;
        int cx = btnsStartX;

        for (int i = 0; i < CHIP_PRESETS_MINOR.length; i++) {
            long val = CHIP_PRESETS_MINOR[i];
            boolean sel = snapshot.selectedBetMinor() == val;
            drawNeonButton(
                    g,
                    cx,
                    fy + 3,
                    unitW,
                    chipH,
                    CHIP_LABELS[i],
                    sel ? CasinoThemePalette.GOLD_DEEP : CasinoThemePalette.PANEL_ELEVATED,
                    sel ? CasinoThemePalette.GOLD_BRIGHT : CasinoThemePalette.GOLD_BORDER_DIM,
                    CasinoThemePalette.INK_WHITE,
                    0.68f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.45f, 1.4f);
                        CasinoNetworking.setBetAmount(val);
                    });
            cx += unitW + gap;
        }
        cx += groupGap - gap;
        String[][] mods = {{"HALF", "1/2"}, {"DOUBLE", "2x"}, {"MAX", "MAX"}};
        for (String[] m : mods) {
            final String mode = m[0];
            boolean isMax = "MAX".equals(mode);
            drawNeonButton(
                    g,
                    cx,
                    fy + 3,
                    unitW,
                    chipH,
                    m[1],
                    isMax ? CasinoThemePalette.NEON_MAGENTA_DARK : CasinoThemePalette.PANEL_DARK,
                    isMax ? CasinoThemePalette.NEON_MAGENTA : CasinoThemePalette.NEON_CYAN,
                    CasinoThemePalette.INK_WHITE,
                    0.68f,
                    mouseX,
                    mouseY,
                    true,
                    () -> {
                        playUiSound("minecraft:ui.button.click", 0.45f, 1.5f);
                        CasinoNetworking.adjustBet(mode);
                    });
            cx += unitW + gap;
        }

        String footerMsg =
                snapshot.notice() != null && !snapshot.notice().isBlank()
                        ? snapshot.notice()
                        : (reduceMotion
                                ? "[動き軽減 ON (F9)]  SPACE: 開始/利確  ·  ESC: 閉じる"
                                : "SPACE: 開始/利確  ·  F9: 動き軽減切替  ·  ESC: 閉じる");
        int noticeCol =
                snapshot.notice() != null && !snapshot.notice().isBlank()
                        ? CasinoThemePalette.NEON_CYAN
                        : CasinoThemePalette.INK_MUTED;
        drawScaledText(
                g,
                trim(footerMsg, Math.round((fw - 14) / 0.68f)),
                fx + 6,
                fy + 21,
                0.68f,
                noticeCol,
                false);
    }

    // ======================== Dopamine Overlay (Particles & Banner) ========================

    private void renderJuiceOverlay(GuiGraphicsExtractor g, boolean reduceMotion) {
        if (!reduceMotion && juice.flashAlpha() > 0.01f) {
            int a = Math.min(180, Math.round(juice.flashAlpha() * 255f));
            g.fill(cabX, cabY, cabX + cabW, cabY + cabH, CasinoThemePalette.withAlpha(juice.flashColor(), a));
        }
        if (!reduceMotion) {
            for (Particle p : juice.particles()) {
                int alpha = Math.round(p.alpha01() * 255f);
                if (alpha <= 8) continue;
                int col = CasinoThemePalette.withAlpha(p.color, alpha);
                int px = Math.round(p.x);
                int py = Math.round(p.y);
                int sz = Math.max(2, Math.round(p.size));
                if (p.kind == CasinoJuiceEngine.ParticleKind.COIN) {
                    int cw = Math.max(1, Math.round(sz * Math.abs((float) Math.cos(p.spin))));
                    g.fill(px - cw, py - sz / 2, px + cw + 1, py + sz / 2 + 1, col);
                } else if (p.kind == CasinoJuiceEngine.ParticleKind.SPARK) {
                    g.fill(px - sz, py, px + sz + 1, py + 1, col);
                    g.fill(px, py - sz, px + 1, py + sz + 1, col);
                } else {
                    g.fill(px - sz / 2, py - sz / 2, px + sz / 2 + 1, py + sz / 2 + 1, col);
                }
            }
        }
        if (juice.isBannerActive() && stageW > 40 && stageH > 40) {
            float alpha01 = juice.bannerAlpha01();
            boolean dramatic =
                    "JACKPOT".equals(juice.bannerTier()) || "MEGA_WIN".equals(juice.bannerTier());
            if (dramatic) {
                int scrimA = Math.round(alpha01 * 165f);
                g.fill(
                        stageX + 1,
                        stageY + 1,
                        stageX + stageW - 1,
                        stageY + stageH - 1,
                        CasinoThemePalette.withAlpha(0xFF05020E, scrimA));
            }
            int bgA = Math.min(250, Math.max(180, Math.round(alpha01 * 246f)));
            int bw = Math.min(256, stageW - 18);
            int bh = juice.bannerJackpotMinor() > 0L ? 62 : 48;
            int bx = stageX + (stageW - bw) / 2;
            int by = stageY + (stageH - bh) / 2;
            int accent = tierAccentColor(juice.bannerTier());
            g.fill(
                    bx - 2,
                    by - 2,
                    bx + bw + 2,
                    by + bh + 2,
                    CasinoThemePalette.withAlpha(accent, Math.round(alpha01 * 215f)));
            g.fill(bx, by, bx + bw, by + bh, CasinoThemePalette.withAlpha(0xFF0B051A, bgA));
            g.outline(bx, by, bw, bh, CasinoThemePalette.withAlpha(accent, Math.round(alpha01 * 255f)));

            drawCenteredScaledText(
                    g,
                    trim(juice.bannerTitle(), Math.round((bw - 14) / 1.20f)),
                    bx + bw / 2,
                    by + 7,
                    1.20f,
                    accent,
                    true);
            long dispWin = juice.displayedWinMinor(reduceMotion);
            String rawSub = juice.bannerSubtitle() == null ? "" : juice.bannerSubtitle().trim();
            String sub;
            if (dispWin > 0L) {
                String coinStr = "+" + CasinoSnapshot.formatCoins(dispWin, snapshot.scale()) + " C";
                boolean dupCoins = rawSub.startsWith("+") && rawSub.endsWith("コイン");
                sub = rawSub.isEmpty() || dupCoins ? coinStr : (coinStr + "  ·  " + rawSub);
            } else {
                sub = rawSub;
            }
            drawCenteredScaledText(
                    g,
                    trim(sub, Math.round((bw - 14) / 0.78f)),
                    bx + bw / 2,
                    by + 27,
                    0.78f,
                    CasinoThemePalette.INK_WHITE,
                    true);
            if (juice.bannerJackpotMinor() > 0L) {
                String jpLine =
                        "★ JACKPOT BONUS +"
                                + CasinoSnapshot.formatCoins(juice.bannerJackpotMinor(), snapshot.scale())
                                + " C ★";
                drawCenteredScaledText(
                        g,
                        trim(jpLine, Math.round((bw - 14) / 0.74f)),
                        bx + bw / 2,
                        by + 43,
                        0.74f,
                        CasinoThemePalette.GOLD_BRIGHT,
                        true);
            }
        }
    }

    // ======================== Input & Lifecycle ========================

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            double mx = event.x();
            double my = event.y();
            for (int i = hitZones.size() - 1; i >= 0; i--) {
                HitZone hz = hitZones.get(i);
                if (hz.contains(mx, my)) {
                    hz.action().run();
                    return true;
                }
            }
        }
        return super.mouseClicked(event, doubled);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ESCAPE) {
            if (!isBackToMenuAllowed(snapshot)) {
                return true;
            }
            onClose();
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_F9) {
            FovClientSettings.toggleReduceMotion();
            return true;
        }
        if (event.key() == GLFW.GLFW_KEY_SPACE && snapshot != null) {
            triggerSpacePrimaryAction();
            return true;
        }
        return super.keyPressed(event);
    }

    private void triggerSpacePrimaryAction() {
        String game = nonBlank(snapshot.activeGame(), "LOBBY").toUpperCase(Locale.ROOT);
        switch (game) {
            case "CRASH" -> {
                CrashView cr = snapshot.crash() == null ? CrashView.IDLE : snapshot.crash();
                if ("FLYING".equals(cr.phase())) {
                    CasinoNetworking.crashCashout();
                } else {
                    CasinoNetworking.crashStart(snapshot.selectedBetMinor(), cr.autoCashoutBps());
                }
            }
            case "ROULETTE" -> {
                RouletteView rv = snapshot.roulette() == null ? RouletteView.IDLE : snapshot.roulette();
                if (!"SPINNING".equals(rv.phase())) {
                    CasinoNetworking.rouletteSpin(
                            selectedRouletteBet, snapshot.selectedBetMinor(), selectedRouletteNumber);
                }
            }
            case "BLACKJACK" -> {
                BlackjackView bj = snapshot.blackjack() == null ? BlackjackView.IDLE : snapshot.blackjack();
                if (!"PLAYING".equals(bj.phase()) && !"INSURANCE".equals(bj.phase())) {
                    CasinoNetworking.bjDeal(snapshot.selectedBetMinor());
                }
            }
            case "SLOT" -> {
                SlotView sl = snapshot.slot() == null ? SlotView.IDLE : snapshot.slot();
                if (!"SPINNING".equals(sl.phase())) {
                    CasinoNetworking.slotSpin(snapshot.selectedBetMinor());
                }
            }
            case "COINFLIP" -> {
                CoinflipView cf = snapshot.coinflip() == null ? CoinflipView.IDLE : snapshot.coinflip();
                if (!"FLIPPING".equals(cf.phase())) {
                    CasinoNetworking.coinflipSolo(snapshot.selectedBetMinor(), 0);
                }
            }
            default -> {}
        }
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
        if (!closeNotified) {
            closeNotified = true;
            CasinoNetworking.close();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ======================== clientBot Test Helpers ========================

    public void openGameForTest(String game) {
        juice.clearBanner();
        CasinoNetworking.openGame(game);
    }

    public void setRouletteBetForTest(String betType, int number) {
        this.selectedRouletteBet = nonBlank(betType, "RED");
        this.selectedRouletteNumber = clampPocket(number);
    }

    public void triggerDemoJuiceForTest(
            String tier, String title, String subtitle, long payoutMinor, long jackpotMinor) {
        JuiceEvent ev =
                new JuiceEvent(
                        System.nanoTime(),
                        tier,
                        title,
                        subtitle,
                        payoutMinor,
                        payoutMinor,
                        jackpotMinor,
                        1000);
        float cx = stageW > 0 ? stageX + stageW * 0.5f : (cabW > 0 ? cabX + cabW * 0.60f : width * 0.56f);
        float cy = stageH > 0 ? stageY + stageH * 0.5f : (cabH > 0 ? cabY + cabH * 0.50f : height * 0.50f);
        juice.trigger(ev, cx, cy, FovClientSettings.reduceMotion());
    }

    // ======================== Drawing & Audio Utilities ========================

    private void addStableHitZone(int visualX, int visualY, int w, int h, Runnable action) {
        hitZones.add(new HitZone(visualX - shakeX, visualY - shakeY, w, h, action, true));
    }

    private void drawNeonButton(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            String label,
            int bg,
            int border,
            int textCol,
            float scale,
            int mouseX,
            int mouseY,
            boolean enabled,
            Runnable onClick) {
        boolean hov = enabled && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
        int fill = hov ? CasinoThemePalette.lerpColor(bg, CasinoThemePalette.INK_WHITE, 0.16f) : bg;
        int rim = hov ? CasinoThemePalette.GOLD_BRIGHT : border;
        g.fill(x, y, x + w, y + h, fill);
        g.outline(x, y, w, h, rim);
        int textH = Math.round(8 * scale);
        drawCenteredScaledText(
                g,
                trim(label, Math.round((w - 5) / Math.max(0.4f, scale))),
                x + w / 2,
                y + Math.max(2, (h - textH) / 2),
                scale,
                textCol,
                true);
        if (enabled && onClick != null) {
            addStableHitZone(x, y, w, h, onClick);
        }
    }

    private void drawScorePill(
            GuiGraphicsExtractor g, int x, int y, int w, int h, String text, int bg, int border) {
        g.fill(x, y, x + w, y + h, bg);
        g.outline(x, y, w, h, border);
        drawCenteredScaledText(
                g, trim(text, Math.round((w - 4) / 0.76f)), x + w / 2, y + 4, 0.76f, border, true);
    }

    private static void drawThickCurveSegment(
            GuiGraphicsExtractor g,
            int x0,
            int y0,
            int x1,
            int y1,
            int bottomY,
            int lineCol,
            int fillCol) {
        int dx = Math.abs(x1 - x0);
        int dy = Math.abs(y1 - y0);
        int steps = Math.max(1, Math.max(dx, dy));
        int lastFillX = Integer.MIN_VALUE;
        for (int s = 0; s <= steps; s++) {
            double t = (double) s / steps;
            int px = (int) Math.round(x0 + (x1 - x0) * t);
            int py = (int) Math.round(y0 + (y1 - y0) * t);
            if (px != lastFillX && py + 2 < bottomY) {
                g.fill(px, py + 2, px + 1, bottomY, fillCol);
                lastFillX = px;
            }
            g.fill(px - 1, py - 1, px + 2, py + 2, lineCol);
        }
    }

    private void drawScaledText(
            GuiGraphicsExtractor g, String text, int x, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) return;
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, color, shadow);
        } finally {
            pose.popMatrix();
        }
    }

    private void drawCenteredScaledText(
            GuiGraphicsExtractor g, String text, int centerX, int y, float scale, int color, boolean shadow) {
        if (text == null || text.isEmpty()) return;
        int w = Math.round(font.width(text) * scale);
        drawScaledText(g, text, centerX - w / 2, y, scale, color, shadow);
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
        if (text == null || text.isEmpty() || maxPx <= 4) return "";
        if (font.width(text) <= maxPx) return text;
        String ell = "…";
        int limit = maxPx - font.width(ell);
        if (limit <= 0) return ell;
        return font.plainSubstrByWidth(text, limit, false) + ell;
    }

    private void playTierSound(String tier) {
        switch (tier) {
            case "JACKPOT" -> playUiSound("minecraft:ui.toast.challenge_complete", 0.9f, 1.05f);
            case "MEGA_WIN" -> playUiSound("minecraft:entity.player.levelup", 0.85f, 1.25f);
            case "BIG_WIN" -> playUiSound("minecraft:entity.player.levelup", 0.7f, 1.45f);
            case "WIN" -> playUiSound("minecraft:entity.experience_orb.pickup", 0.65f, 1.35f);
            case "CRASH_BUST" -> playUiSound("minecraft:entity.generic.explode", 0.55f, 0.9f);
            default -> {}
        }
    }

    private void playUiSound(String soundId, float volume, float pitch) {
        if (minecraft == null || minecraft.player == null || soundId == null || soundId.isBlank()) {
            return;
        }
        Identifier id = Identifier.tryParse(soundId);
        if (id == null) {
            return;
        }
        SoundEvent ev = BuiltInRegistries.SOUND_EVENT.getOptional(id).orElse(null);
        if (ev != null) {
            minecraft.player.playSound(ev, volume, pitch);
        }
    }

    private String rouletteBetShortLabel() {
        return switch (nonBlank(selectedRouletteBet, "RED").toUpperCase(Locale.ROOT)) {
            case "RED" -> "赤";
            case "BLACK" -> "黒";
            case "EVEN" -> "偶数";
            case "ODD" -> "奇数";
            case "LOW" -> "1-18";
            case "HIGH" -> "19-36";
            case "DOZEN_1" -> "1-12";
            case "DOZEN_2" -> "13-24";
            case "DOZEN_3" -> "25-36";
            case "GREEN_ZERO" -> "緑0";
            case "STRAIGHT" -> "#" + selectedRouletteNumber;
            default -> selectedRouletteBet;
        };
    }

    private static int pocketColorArgb(int num) {
        if (num == 0) return CasinoThemePalette.ROULETTE_GREEN;
        return RED_NUMBERS.contains(num) ? CasinoThemePalette.ROULETTE_RED : CasinoThemePalette.ROULETTE_BLACK;
    }

    private static int indexOfPocket(int pocket) {
        for (int i = 0; i < WHEEL_ORDER.length; i++) {
            if (WHEEL_ORDER[i] == pocket) return i;
        }
        return 0;
    }

    private static int tierAccentColor(String tier) {
        return switch (nonBlank(tier, "NONE")) {
            case "JACKPOT" -> CasinoThemePalette.GOLD_BRIGHT;
            case "MEGA_WIN" -> CasinoThemePalette.NEON_MAGENTA;
            case "BIG_WIN" -> CasinoThemePalette.GOLD;
            case "WIN" -> CasinoThemePalette.NEON_EMERALD;
            case "CRASH_BUST" -> CasinoThemePalette.NEON_CRIMSON;
            default -> CasinoThemePalette.NEON_CYAN;
        };
    }

    private static String formatMultBps(int bps) {
        return String.format(Locale.ROOT, "%.2fx", Math.max(100, bps) / 100.0);
    }

    private static int clampSym(int ord) {
        return Math.max(0, Math.min(SLOT_ICONS.length - 1, ord));
    }

    private static int clampPocket(int n) {
        return Math.max(0, Math.min(36, n));
    }

    private static String nonBlank(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }
}

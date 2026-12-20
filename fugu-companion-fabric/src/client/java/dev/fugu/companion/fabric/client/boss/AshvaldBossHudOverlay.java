package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.AshvaldHudLayoutMath;
import dev.fugu.companion.client.boss.AshvaldHudLayoutMath.HudLayout;
import dev.fugu.companion.client.boss.AshvaldHudLayoutMath.Rect;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Soulslike top-center boss HP bar overlay for Ashvald ("灰燼の覇王・アシュヴァルド").
 *
 * <p>B-209 V3 additions:
 * <ul>
 *   <li>6px golden stance gauge directly beneath the HP bar ({@code maxStance > 0}).</li>
 *   <li>Platinum-to-gold pulse and emphasized stance-break subtitle while stance-broken;
 *       the gauge then counts down the remaining critical-hit window instead of freezing full.</li>
 *   <li>Restrained soulslike centre banners for stance-break (1.8s fade) and parry (0.9s fade).</li>
 *   <li>Restrained deep-crimson Phase-2 heat vignette along viewport edges ({@code alpha <= 0.14}).</li>
 *   <li>Crisp 220ms platinum edge flash on parry (suppressed when {@code reduceMotion} is enabled).</li>
 * </ul>
 */
public final class AshvaldBossHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID =
            Identifier.fromNamespaceAndPath("fugu", "ashvald_boss_hud");

    private static final String DEFAULT_TITLE = "灰燼の覇王・アシュヴァルド";
    private static final String DEFAULT_SUBTITLE_P1 = "第一形態・黒鉄の覇王";
    private static final String DEFAULT_SUBTITLE_P2 = "第二形態・溶鉄の覇王";
    private static final String STANCE_BROKEN_SUBTITLE = "✦ 体勢崩し — 致命の一撃 ✦";

    // MC UI v2 heavy dark-stone & forged black-iron palette
    private static final int IRON_OUTER = 0xF00B090C;
    private static final int STONE_BEVEL_LIGHT = 0xE83C343A;
    private static final int STONE_BEVEL_DARK = 0xE8161217;
    private static final int IRON_RIVET = 0xFF8C7A68;
    private static final int BAR_WELL_BG = 0xEE0D090B;
    private static final int BAR_WELL_TOP_SHADOW = 0xAA000000;

    private static final int TRAIL_FILL = 0xFFE39224;
    private static final int TRAIL_HIGHLIGHT = 0xFFFFC95C;

    private static final int HP_P1_MAIN = 0xFF9E171F;
    private static final int HP_P1_TOP = 0xFFC92A32;
    private static final int HP_P1_BOTTOM = 0xFF6B0C12;

    private static final int HP_P2_MAIN = 0xFFD63B15;
    private static final int HP_P2_TOP = 0xFFFF7A26;
    private static final int HP_P2_BOTTOM = 0xFF8F1B0B;

    // High-contrast 6px golden stance/posture gauge directly under the HP bar
    private static final int STANCE_BAR_HEIGHT_PX = 6;
    private static final int STANCE_FRAME_COLOR = 0xEE5E4B2E;
    private static final int STANCE_WELL_BG = 0xF00B090D;
    private static final int STANCE_GOLD_MAIN = 0xFFFFC436;
    private static final int STANCE_GOLD_TOP = 0xFFFFF3B0;
    private static final int STANCE_GOLD_BOTTOM = 0xFFA66E12;
    private static final int STANCE_BREAK_BAND_BG = 0xC433260C;
    private static final int STANCE_BREAK_BAND_LINE = 0xFFE8C360;

    // Soulslike centred banners (parry / stance-break): restrained dark-stone smoke
    // with antique-gold hairlines fading from the centre — never neon, never full-screen.
    private static final String BANNER_BREAK_TITLE = "✦ 体勢崩し ✦";
    private static final String BANNER_BREAK_SUBTITLE = "致命の一撃の好機";
    private static final String BANNER_PARRY_TITLE = "✦ パリィ成功 ✦";
    private static final int BANNER_TITLE_COLOR = 0xFFF6DF9E;
    private static final int BANNER_SUBTITLE_COLOR = 0xFFDCC8A0;
    private static final int BANNER_PARRY_COLOR = 0xFFFFF4D6;
    private static final int BANNER_BG_COLOR = 0xFF14110D;
    private static final int BANNER_GOLD_LINE_COLOR = 0xFFC9A86A;

    private static final int PHASE_NOTCH_COLOR = 0xFFD9C398;
    private static final int TITLE_COLOR_P1 = 0xFFF2E8DE;
    private static final int TITLE_COLOR_P2 = 0xFFFFD4A8;
    private static final int SUBTITLE_COLOR = 0xFFC4B6AC;
    private static final int DAMAGE_COLOR = 0xFFFFB84D;
    private static final int HP_TEXT_COLOR = 0xFFB5A9A2;

    // Translucent dark-smoke backdrop plate behind title / bar / subtitle
    private static final int PLATE_BG = 0xB809070B;
    private static final int PLATE_PAD_X = 6;
    private static final int PLATE_PAD_TOP = 4;
    private static final int PLATE_PAD_BOTTOM = 4;
    private static final int PLATE_IRON_LINE = 0xFF17131C;
    private static final int PLATE_GOLD_LINE = 0xFF9A7F52;
    private static final int PLATE_GOLD_BRIGHT = 0xFFC9A86A;
    private static final int PLATE_MOLTEN_LINE = 0xFFB83A1E;
    private static final int WARNING_BAND_BG = 0xC83A0E14;
    private static final int WARNING_BAND_LINE = 0xFFD9A441;
    private static final int WARNING_TEXT_COLOR = 0xFFFFDF8E;

    // Phase 2 deep-crimson heat vignette (strictly alpha <= 0.14) and 220ms parry edge flash
    private static final float MAX_VIGNETTE_ALPHA = 0.14f;
    private static final long PARRY_EDGE_FLASH_MS = 220L;
    private static final float PARRY_CUTOFF_RATIO =
            (float) (BossRenderClientState.PARRY_FLASH_DECAY_MS - PARRY_EDGE_FLASH_MS)
                    / (float) BossRenderClientState.PARRY_FLASH_DECAY_MS;

    private static boolean renderErrorLogged;

    private AshvaldBossHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, AshvaldBossHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor g, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            // Trail recovery uses absolute time (snap catch-up on return is accepted);
            // see the B-296 L3 notes. No tick-side state lives in this overlay.
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_ASHVALD_BOSS, client, CombatStudioOverlay.isCutinHidingOtherHud(), false)) {
                return;
            }
            long nowMs = System.currentTimeMillis();
            BossRenderClientState state = BossRenderClientState.get();
            Optional<RenderSample> optSample = state.sample(nowMs);
            if (optSample.isEmpty()) {
                return;
            }
            RenderSample sample = optSample.get();
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            // B-297: solver pushes the whole plate below the top-center stack.
            var solved = LiveHudLayoutCoordinator.resolveLive(client, nowMs);
            HudLayout layout =
                    AshvaldHudLayoutMath.compute(
                            sw,
                            sh,
                            sample.currentHp(),
                            sample.maxHp(),
                            sample.trailHp(),
                            sample.recentDamage(),
                            sample.phase(),
                            true,
                            solved.ashvaldTopOffsetY());
            if (!layout.visible()) {
                return;
            }

            Path gameDir = client.gameDirectory == null ? null : client.gameDirectory.toPath();
            FovClientSettings.ensureLoaded(gameDir);
            boolean reduceMotion = FovClientSettings.reduceMotion();

            boolean phase2 = layout.phase2Active() || sample.moltenIgnited();
            if (phase2) {
                renderPhase2HeatVignette(g, sw, sh, nowMs, reduceMotion);
            }
            if (!reduceMotion) {
                float rawParry = state.parryFlashAlpha(nowMs);
                if (rawParry > PARRY_CUTOFF_RATIO) {
                    float flash220 =
                            Math.clamp(
                                    (rawParry - PARRY_CUTOFF_RATIO) / (1.0f - PARRY_CUTOFF_RATIO),
                                    0.0f,
                                    1.0f);
                    renderParryEdgeFlash(g, sw, sh, flash220);
                }
            }

            float breakBanner = state.stanceBreakBannerAlpha(nowMs);
            float parryBanner = state.parryBannerAlpha(nowMs);

            int plateBottom =
                    renderBossBar(
                            g,
                            client.font,
                            sample,
                            layout,
                            state.maxStance(),
                            state.stanceRatio(),
                            state.stanceBreakRemainingRatio(nowMs),
                            state.isStanceBroken(),
                            nowMs,
                            reduceMotion);
            renderSoulBanner(g, client.font, sw, sh, plateBottom, breakBanner, parryBanner, reduceMotion);
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("AshvaldBossHudOverlay render failed", t);
            }
        }
    }

    /**
     * Subtle deep-crimson Phase-2 heat vignette along screen edges (strictly {@code alpha <= 0.14})
     * with zero central viewport obstruction.
     */
    private static void renderPhase2HeatVignette(
            GuiGraphicsExtractor g, int sw, int sh, long nowMs, boolean reduceMotion) {
        float breath =
                reduceMotion
                        ? 0.09f
                        : (0.085f + 0.040f * (0.5f + 0.5f * (float) Math.sin(nowMs * 0.0028)));
        float peakAlpha = Math.min(MAX_VIGNETTE_ALPHA, breath);
        int bands = 7;
        int edgeH = Math.max(14, Math.min(36, sh / 8));
        int edgeW = Math.max(14, Math.min(42, sw / 10));
        for (int i = 0; i < bands; i++) {
            float t = 1.0f - (float) i / (float) bands;
            int a = Math.clamp(Math.round(peakAlpha * t * t * 255.0f), 0, 36);
            if (a <= 0) {
                continue;
            }
            int color = (a << 24) | 0x7A1008;
            int top0 = (edgeH * i) / bands;
            int top1 = (edgeH * (i + 1)) / bands;
            int bot0 = sh - (edgeH * (i + 1)) / bands;
            int bot1 = sh - (edgeH * i) / bands;
            int left0 = (edgeW * i) / bands;
            int left1 = (edgeW * (i + 1)) / bands;
            int right0 = sw - (edgeW * (i + 1)) / bands;
            int right1 = sw - (edgeW * i) / bands;

            g.fill(0, top0, sw, top1, color);
            g.fill(0, bot0, sw, bot1, color);
            g.fill(left0, top1, left1, bot0, color);
            g.fill(right0, top1, right1, bot0, color);
        }
    }

    /** Crisp 220ms platinum-white + gold viewport edge flash on parry (disabled when reduceMotion). */
    private static void renderParryEdgeFlash(GuiGraphicsExtractor g, int sw, int sh, float flash) {
        float intensity = flash * flash;
        int bands = 5;
        int edge = Math.max(10, Math.min(28, Math.min(sw, sh) / 10));
        for (int i = 0; i < bands; i++) {
            float t = 1.0f - (float) i / (float) bands;
            int a = Math.clamp(Math.round(intensity * t * t * 112.0f), 0, 128);
            if (a <= 1) {
                continue;
            }
            // Outermost band is blazing platinum-white, transitioning inward to warm gold.
            int rgb = i <= 1 ? 0xFFF8EC : 0xFFE08C;
            int color = (a << 24) | rgb;
            int d0 = (edge * i) / bands;
            int d1 = (edge * (i + 1)) / bands;
            g.fill(0, d0, sw, d1, color);
            g.fill(0, sh - d1, sw, sh - d0, color);
            g.fill(d0, d1, d1, sh - d1, color);
            g.fill(sw - d1, d1, sw - d0, sh - d1, color);
        }
    }

    private static int renderBossBar(
            GuiGraphicsExtractor g,
            Font font,
            RenderSample sample,
            HudLayout layout,
            float maxStance,
            float stanceRatio,
            float stanceBreakRemainingRatio,
            boolean stanceBroken,
            long nowMs,
            boolean reduceMotion) {
        Rect frame = layout.frameRect();
        Rect bar = layout.barRect();
        Rect trail = layout.trailRect();
        Rect fill = layout.fillRect();
        boolean phase2 = layout.phase2Active() || sample.moltenIgnited();
        boolean showStance = maxStance > 0.0f || stanceBroken;
        int stanceExtraY = showStance ? (STANCE_BAR_HEIGHT_PX + 4) : 0;
        int subtitleY = layout.subtitleY() + stanceExtraY;
        String rawSubtitle = sample.snapshot().subtitle();
        boolean hasSeparateWarning = rawSubtitle != null && rawSubtitle.contains("⚠");
        int warningY = subtitleY + 13;

        float breakPulse =
                stanceBroken
                        ? (reduceMotion ? 0.65f : (0.5f + 0.5f * (float) Math.sin(nowMs * 0.016)))
                        : 0.0f;

        // 0. Translucent dark-smoke backdrop plate wrapping title, HP bar, stance bar, subtitle & warning row.
        int plateX = Math.max(0, bar.x() - PLATE_PAD_X);
        int plateY = Math.max(0, layout.titleY() - PLATE_PAD_TOP);
        int plateRight = bar.x() + bar.width() + PLATE_PAD_X;
        int plateBottom = (hasSeparateWarning ? (warningY + 11) : (subtitleY + 9)) + PLATE_PAD_BOTTOM;
        g.fill(plateX, plateY, plateRight, plateBottom, PLATE_BG);
        int topHairline = stanceBroken ? lerpArgb(PLATE_GOLD_BRIGHT, 0xFFFFF8DC, breakPulse) : PLATE_GOLD_LINE;
        int botHairline =
                stanceBroken
                        ? lerpArgb(PLATE_GOLD_BRIGHT, 0xFFFFF8DC, breakPulse)
                        : (phase2 ? PLATE_MOLTEN_LINE : PLATE_GOLD_LINE);
        g.fill(plateX, plateY, plateRight, plateY + 1, PLATE_IRON_LINE);
        g.fill(plateX + 2, plateY + 1, plateRight - 2, plateY + 2, topHairline);
        g.fill(
                plateX,
                plateBottom - 1,
                plateRight,
                plateBottom,
                phase2 && !stanceBroken ? PLATE_MOLTEN_LINE : PLATE_IRON_LINE);
        g.fill(plateX + 2, plateBottom - 2, plateRight - 2, plateBottom - 1, botHairline);
        drawPlateCorner(g, plateX + 1, plateY + 1, 1, 1);
        drawPlateCorner(g, plateRight - 2, plateY + 1, -1, 1);
        drawPlateCorner(g, plateX + 1, plateBottom - 2, 1, -1);
        drawPlateCorner(g, plateRight - 2, plateBottom - 2, -1, -1);

        // 1. Heavy dark-stone & forged black-iron outer HP frame
        int outerBorder = stanceBroken ? lerpArgb(0xF08C6A22, 0xFFFFF2B8, breakPulse) : IRON_OUTER;
        g.fill(frame.x() - 1, frame.y() - 1, frame.x() + frame.width() + 1, frame.y() + frame.height() + 1, outerBorder);
        g.fill(frame.x(), frame.y(), frame.x() + frame.width(), frame.y() + frame.height(), STONE_BEVEL_DARK);
        g.fill(frame.x(), frame.y(), frame.x() + frame.width(), frame.y() + 1, STONE_BEVEL_LIGHT);
        g.fill(frame.x(), frame.y(), frame.x() + 1, frame.y() + frame.height(), STONE_BEVEL_LIGHT);
        int fx0 = frame.x();
        int fy0 = frame.y();
        int fx1 = frame.x() + frame.width() - 1;
        int fy1 = frame.y() + frame.height() - 1;
        g.fill(fx0, fy0, fx0 + 1, fy0 + 1, IRON_RIVET);
        g.fill(fx1, fy0, fx1 + 1, fy0 + 1, IRON_RIVET);
        g.fill(fx0, fy1, fx0 + 1, fy1 + 1, IRON_RIVET);
        g.fill(fx1, fy1, fx1 + 1, fy1 + 1, IRON_RIVET);

        // 2. Recessed obsidian bar track
        g.fill(bar.x(), bar.y(), bar.x() + bar.width(), bar.y() + bar.height(), BAR_WELL_BG);
        g.fill(bar.x(), bar.y(), bar.x() + bar.width(), bar.y() + 1, BAR_WELL_TOP_SHADOW);

        // 3. Delayed amber/orange damage trail bar
        if (trail.width() > fill.width()) {
            int tx0 = bar.x() + fill.width();
            int tx1 = bar.x() + trail.width();
            g.fill(tx0, trail.y(), tx1, trail.y() + trail.height(), TRAIL_FILL);
            g.fill(tx0, trail.y(), tx1, trail.y() + 2, TRAIL_HIGHLIGHT);
        }

        // 4. Current HP crimson / molten fill with subtle vertical metallic sheen
        if (fill.width() > 0) {
            int mainColor = phase2 ? HP_P2_MAIN : HP_P1_MAIN;
            int topColor = phase2 ? HP_P2_TOP : HP_P1_TOP;
            int botColor = phase2 ? HP_P2_BOTTOM : HP_P1_BOTTOM;
            int x0 = fill.x();
            int y0 = fill.y();
            int x1 = fill.x() + fill.width();
            int y1 = fill.y() + fill.height();
            g.fill(x0, y0, x1, y1, mainColor);
            g.fill(x0, y0, x1, y0 + 2, topColor);
            g.fill(x0, y1 - 2, x1, y1, botColor);
        }

        // 5. 55% Phase-2 threshold divider notch
        int notchX = layout.phaseMarkerX();
        if (notchX > bar.x() && notchX < bar.x() + bar.width()) {
            g.fill(notchX, bar.y() - 1, notchX + 1, bar.y() + bar.height() + 1, PHASE_NOTCH_COLOR);
        }

        // 5b. High-contrast 6px golden posture/stance gauge directly under the HP bar (protocol v2)
        if (showStance) {
            int sx = bar.x();
            int sy = frame.y() + frame.height() + 3;
            int swBar = bar.width();
            int shBar = STANCE_BAR_HEIGHT_PX;
            // While stance-broken the gauge counts down the remaining critical-hit
            // window (1.0 -> 0.0) instead of freezing at a full white bar.
            float breakRemaining =
                    Float.isFinite(stanceBreakRemainingRatio)
                            ? Math.clamp(stanceBreakRemainingRatio, 0.0f, 1.0f)
                            : 0.0f;
            float ratio = stanceBroken ? breakRemaining : Math.clamp(stanceRatio, 0.0f, 1.0f);
            boolean nearBreak = !stanceBroken && ratio >= 0.72f;
            float nearPulse = nearBreak ? (reduceMotion ? 0.55f : (0.5f + 0.5f * (float) Math.sin(nowMs * 0.014))) : 0.0f;
            int sBorder =
                    stanceBroken
                            ? lerpArgb(STANCE_BREAK_BAND_LINE, 0xFFFFF8DC, breakPulse)
                            : (nearBreak ? lerpArgb(STANCE_FRAME_COLOR, 0xFFFFE58F, nearPulse) : STANCE_FRAME_COLOR);
            g.fill(sx - 1, sy - 1, sx + swBar + 1, sy + shBar + 1, sBorder);
            g.fill(sx, sy, sx + swBar, sy + shBar, STANCE_WELL_BG);
            // Subtle 25% / 50% / 75% posture tick notches on the dark track.
            for (int q = 1; q <= 3; q++) {
                int tx = sx + (swBar * q) / 4;
                g.fill(tx, sy, tx + 1, sy + shBar, 0x664A3E30);
            }
            int stanceFillW = Math.round(swBar * ratio);
            if (stanceFillW > 0) {
                int sMain =
                        stanceBroken
                                ? lerpArgb(0xFFFFD85E, 0xFFFFFFFF, breakPulse)
                                : (nearBreak ? lerpArgb(STANCE_GOLD_MAIN, 0xFFFFF0A0, nearPulse * 0.65f) : STANCE_GOLD_MAIN);
                int sTop = stanceBroken ? 0xFFFFFFFF : STANCE_GOLD_TOP;
                int sBot = stanceBroken ? lerpArgb(0xFFC48E24, 0xFFF7DF96, breakPulse) : STANCE_GOLD_BOTTOM;
                g.fill(sx, sy, sx + stanceFillW, sy + shBar, sMain);
                g.fill(sx, sy, sx + stanceFillW, sy + 1, sTop);
                g.fill(sx, sy + shBar - 1, sx + stanceFillW, sy + shBar, sBot);
                // Bright incandescent leading edge on active buildup.
                if (!stanceBroken && stanceFillW >= 3 && stanceFillW < swBar) {
                    g.fill(sx + stanceFillW - 2, sy, sx + stanceFillW, sy + shBar, 0xFFFFFBE0);
                }
                // Glowing platinum-to-champagne countdown notch at the shrinking
                // leading tip while stance-broken, so the remaining window is
                // visibly ticking down right-to-left in real time.
                if (stanceBroken && stanceFillW >= 2) {
                    g.fill(sx + stanceFillW - 2, sy, sx + stanceFillW, sy + shBar, 0xFFFFF3B0);
                }
            } else if (stanceBroken) {
                // Remaining window exhausted but still stance-broken: keep the clear
                // gold frame (drawn above) plus a thin blinking remnant — never a
                // frozen full-white bar.
                int remnantW = Math.min(swBar, 3);
                int remnantColor = lerpArgb(0xFF8A6A2F, 0xFFFFF8DC, breakPulse);
                g.fill(sx, sy, sx + remnantW, sy + shBar, remnantColor);
            }
        }

        // 6. Boss display name (left-aligned above bar)
        String title = sample.snapshot().displayName();
        if (title == null || title.isBlank()) {
            title = DEFAULT_TITLE;
        }
        String recentDmg = layout.formattedRecentDamage();
        String shownDmg = recentDmg == null || recentDmg.isEmpty() ? "" : "-" + recentDmg;
        int dmgW = shownDmg.isEmpty() ? 0 : font.width(shownDmg);
        int titleMaxW = Math.max(24, bar.width() - (dmgW > 0 ? dmgW + 8 : 0));
        g.text(
                font,
                trimToWidth(font, title, titleMaxW),
                layout.titleX(),
                layout.titleY(),
                phase2 ? TITLE_COLOR_P2 : TITLE_COLOR_P1,
                true);

        // 7. Cumulative recent combo damage (right-aligned above bar)
        if (dmgW > 0) {
            g.text(font, shownDmg, layout.damageTextX() - dmgW, layout.damageTextY(), DAMAGE_COLOR, true);
        }

        // 8. Phase / Stance-broken subtitle (left) & numeric HP readout (right).
        // V3.24: keep the Phase subtitle (e.g. 第二形態・溶鉄の覇王) always visible on
        // its row even when a telegraph warning (⚠ ...) is active, placing the warning
        // highlight on a dedicated sub-row directly beneath.
        String baseSubtitle =
                hasSeparateWarning || rawSubtitle == null || rawSubtitle.isBlank()
                        ? (phase2 ? DEFAULT_SUBTITLE_P2 : DEFAULT_SUBTITLE_P1)
                        : rawSubtitle;
        if (stanceBroken && !hasSeparateWarning) {
            baseSubtitle = STANCE_BROKEN_SUBTITLE;
        }
        String hpReadout =
                String.format(
                        Locale.ROOT,
                        "%,d / %,d",
                        Math.max(0L, Math.round(sample.currentHp())),
                        Math.max(1L, Math.round(sample.maxHp())));
        int hpW = font.width(hpReadout);
        int subtitleMaxW = Math.max(16, bar.width() - hpW - 10);
        String shownSubtitle = trimToWidth(font, baseSubtitle, subtitleMaxW);
        if (stanceBroken && !hasSeparateWarning) {
            int bandX = Math.max(plateX + 2, layout.subtitleX() - 3);
            int bandY = subtitleY - 2;
            int bandRight = layout.subtitleX() + font.width(shownSubtitle) + 6;
            int bandBottom = subtitleY + 11;
            int lineColor = lerpArgb(STANCE_BREAK_BAND_LINE, 0xFFFFF8DC, breakPulse);
            g.fill(bandX, bandY, bandRight, bandBottom, STANCE_BREAK_BAND_BG);
            g.fill(bandX, bandY, bandRight, bandY + 1, lineColor);
            g.fill(bandX, bandBottom - 1, bandRight, bandBottom, lineColor);
        }
        int subtitleColor =
                (stanceBroken && !hasSeparateWarning)
                        ? lerpArgb(0xFFFFD86B, 0xFFFFFBF0, breakPulse)
                        : SUBTITLE_COLOR;
        g.text(font, shownSubtitle, layout.subtitleX(), subtitleY, subtitleColor, true);
        g.text(font, hpReadout, bar.x() + bar.width() - hpW, subtitleY, HP_TEXT_COLOR, true);
        if (hasSeparateWarning) {
            String shownWarning = trimToWidth(font, rawSubtitle, Math.max(16, bar.width() - 4));
            int bandX = Math.max(plateX + 2, layout.subtitleX() - 3);
            int bandY = warningY - 2;
            int bandRight = Math.min(plateRight - 2, layout.subtitleX() + font.width(shownWarning) + 6);
            int bandBottom = warningY + 11;
            g.fill(bandX, bandY, bandRight, bandBottom, WARNING_BAND_BG);
            g.fill(bandX, bandY, bandRight, bandY + 1, WARNING_BAND_LINE);
            g.fill(bandX, bandBottom - 1, bandRight, bandBottom, WARNING_BAND_LINE);
            g.text(font, shownWarning, layout.subtitleX(), warningY, WARNING_TEXT_COLOR, true);
        }
        return plateBottom;
    }

    /**
     * Dignified soulslike banner centred in the upper-middle viewport: stance-break
     * (with subtitle) takes priority over the compact parry banner, both fading out
     * via the client-state alphas. Dark-stone smoke background with double
     * antique-gold hairlines that fade from the centre outward — no neon, no
     * viewport occlusion. The title is drawn at 1.5x scale via the pose matrix;
     * with {@code reduceMotion} the banner snaps to a near-full, steady display
     * instead of easing or pulsing in.
     */
    private static void renderSoulBanner(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            int bossPlateBottom,
            float breakBanner,
            float parryBanner,
            boolean reduceMotion) {
        float breakAlpha = Math.clamp(breakBanner, 0.0f, 1.0f);
        float parryAlpha = Math.clamp(parryBanner, 0.0f, 1.0f);
        boolean broken = breakAlpha > 0.02f;
        if (!broken && parryAlpha <= 0.02f) {
            return;
        }
        float alpha = broken ? breakAlpha : parryAlpha;
        // Reduce-motion: no gentle fade/pulse — snap to a steady clear display.
        float displayAlpha =
                reduceMotion
                        ? (alpha > 0.02f
                                ? Math.min(
                                        1.0f, alpha >= 0.15f ? 0.96f : alpha * 6.0f)
                                : 0.0f)
                        : alpha;
        if (displayAlpha <= 0.0f) {
            return;
        }
        String title = broken ? BANNER_BREAK_TITLE : BANNER_PARRY_TITLE;
        String subtitle = broken ? BANNER_BREAK_SUBTITLE : null;
        int titleColor = broken ? BANNER_TITLE_COLOR : BANNER_PARRY_COLOR;

        // Trim both lines to the band so narrow windows never overflow; the
        // title budget is unscaled because it is drawn at 1.5x below.
        int maxBandW = Math.max(40, sw - 16);
        int titleAvailUnscaled =
                Math.max(8, (int) Math.floor(Math.max(20, maxBandW - 16) / 1.5f));
        String shownTitle = trimToWidth(font, title, titleAvailUnscaled);
        String shownSubtitle =
                subtitle == null ? null : trimToWidth(font, subtitle, Math.max(20, maxBandW - 16));
        int titleScaledW = Math.round(font.width(shownTitle) * 1.5f);
        int contentW =
                shownSubtitle == null
                        ? titleScaledW
                        : Math.max(titleScaledW, font.width(shownSubtitle));
        int bandW = Math.min(maxBandW, Math.max(Math.min(228, maxBandW), contentW + 76));
        int bandH = broken ? 40 : 26;
        int cy = Math.max(bossPlateBottom + 6 + bandH / 2, Math.round(sh * 0.27f));
        int bandX = Math.max(0, (sw - bandW) / 2);
        int bandY = Math.clamp(cy - bandH / 2, 0, Math.max(0, sh - bandH));

        // Segmented smoke background + double hairlines, strongest at the centre:
        // an outer 1px antique-gold line on each edge, plus a fainter inner line
        // inset 2px (alpha * 0.45) for a carved stone-plaque ribbon feel.
        int segments = 16;
        for (int i = 0; i < segments; i++) {
            int segX0 = bandX + (bandW * i) / segments;
            int segX1 = bandX + (bandW * (i + 1)) / segments;
            if (segX1 <= segX0) {
                continue;
            }
            float edgeFactor = Math.abs((i + 0.5f) / (float) segments - 0.5f) * 2.0f;
            int bg = withAlpha(BANNER_BG_COLOR, displayAlpha * (0.78f - 0.45f * edgeFactor));
            g.fill(segX0, bandY, segX1, bandY + bandH, bg);
            int line =
                    withAlpha(
                            BANNER_GOLD_LINE_COLOR,
                            displayAlpha * (1.0f - 0.85f * edgeFactor));
            g.fill(segX0, bandY, segX1, bandY + 1, line);
            g.fill(segX0, bandY + bandH - 1, segX1, bandY + bandH, line);
            int innerLine =
                    withAlpha(
                            BANNER_GOLD_LINE_COLOR,
                            displayAlpha * 0.45f * (1.0f - 0.85f * edgeFactor));
            g.fill(segX0, bandY + 2, segX1, bandY + 3, innerLine);
            g.fill(segX0, bandY + bandH - 3, segX1, bandY + bandH - 2, innerLine);
        }

        // Title at 1.5x scale (same pose pattern as McGuiChrome), centred in the band.
        float titleW = font.width(shownTitle) * 1.5f;
        float tx = bandX + Math.max(0.0f, (bandW - titleW) * 0.5f);
        int titleY =
                shownSubtitle != null ? bandY + 6 : bandY + Math.max(2, (bandH - 14) / 2);
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(tx, titleY);
            pose.scale(1.5f, 1.5f);
            g.text(font, shownTitle, 0, 0, withAlpha(titleColor, displayAlpha), true);
        } finally {
            pose.popMatrix();
        }
        if (shownSubtitle != null) {
            int subX = bandX + Math.max(0, (bandW - font.width(shownSubtitle)) / 2);
            g.text(
                    font,
                    shownSubtitle,
                    subX,
                    titleY + 17,
                    withAlpha(BANNER_SUBTITLE_COLOR, displayAlpha),
                    true);
        }
    }

    private static int withAlpha(int argb, float alpha) {
        int a = Math.clamp(Math.round(Math.clamp(alpha, 0.0f, 1.0f) * 255.0f), 0, 255);
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    private static int lerpArgb(int c0, int c1, float t) {
        float k = Math.clamp(t, 0.0f, 1.0f);
        int a0 = (c0 >>> 24) & 0xFF;
        int r0 = (c0 >>> 16) & 0xFF;
        int g0 = (c0 >>> 8) & 0xFF;
        int b0 = c0 & 0xFF;
        int a1 = (c1 >>> 24) & 0xFF;
        int r1 = (c1 >>> 16) & 0xFF;
        int g1 = (c1 >>> 8) & 0xFF;
        int b1 = c1 & 0xFF;
        int a = Math.clamp(Math.round(a0 + (a1 - a0) * k), 0, 255);
        int r = Math.clamp(Math.round(r0 + (r1 - r0) * k), 0, 255);
        int g = Math.clamp(Math.round(g0 + (g1 - g0) * k), 0, 255);
        int b = Math.clamp(Math.round(b0 + (b1 - b0) * k), 0, 255);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void drawPlateCorner(GuiGraphicsExtractor g, int cx, int cy, int dx, int dy) {
        int arm = 6;
        int hx = dx > 0 ? cx : cx - arm + 1;
        g.fill(hx, cy, hx + arm, cy + 1, PLATE_GOLD_BRIGHT);
        int vy = dy > 0 ? cy : cy - arm + 1;
        g.fill(cx, vy, cx + 1, vy + arm, PLATE_GOLD_BRIGHT);
    }

    private static String trimToWidth(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return "";
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}

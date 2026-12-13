package dev.fugu.companion.fabric.client.boss;

import dev.fugu.companion.client.boss.AshvaldHudLayoutMath;
import dev.fugu.companion.client.boss.AshvaldHudLayoutMath.HudLayout;
import dev.fugu.companion.client.boss.AshvaldHudLayoutMath.Rect;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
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
 * <p>Rendered only while an Ashvald encounter is active via {@link BossRenderClientState}. Uses
 * MC UI v2 heavy dark-stone &amp; forged black-iron framing, crimson HP fill (igniting to molten
 * orange-crimson in Phase 2), delayed amber/gold damage trail bar, 55% phase divider notch,
 * boss name &amp; phase subtitle, and right-aligned cumulative combo damage readout.
 */
public final class AshvaldBossHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID =
            Identifier.fromNamespaceAndPath("fugu", "ashvald_boss_hud");

    private static final String DEFAULT_TITLE = "灰燼の覇王・アシュヴァルド";
    private static final String DEFAULT_SUBTITLE_P1 = "第一形態・黒鉄の覇王";
    private static final String DEFAULT_SUBTITLE_P2 = "第二形態・溶鉄の覇王";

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

    private static final int PHASE_NOTCH_COLOR = 0xFFD9C398;
    private static final int TITLE_COLOR_P1 = 0xFFF2E8DE;
    private static final int TITLE_COLOR_P2 = 0xFFFFD4A8;
    private static final int SUBTITLE_COLOR = 0xFFC4B6AC;
    private static final int DAMAGE_COLOR = 0xFFFFB84D;
    private static final int HP_TEXT_COLOR = 0xFFB5A9A2;

    // Translucent dark-smoke backdrop plate behind title / bar / subtitle (readable on any sky)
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

    private static boolean renderErrorLogged;

    private AshvaldBossHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, AshvaldBossHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor g, DeltaTracker tickCounter) {
        try {
            if (CombatStudioOverlay.isCutinHidingOtherHud()) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null
                    || client.gui == null
                    || client.gui.hud == null
                    || client.gui.hud.isHidden()) {
                return;
            }
            long nowMs = System.currentTimeMillis();
            Optional<RenderSample> optSample = BossRenderClientState.get().sample(nowMs);
            if (optSample.isEmpty()) {
                return;
            }
            RenderSample sample = optSample.get();
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            HudLayout layout =
                    AshvaldHudLayoutMath.compute(
                            sw,
                            sh,
                            sample.currentHp(),
                            sample.maxHp(),
                            sample.trailHp(),
                            sample.recentDamage(),
                            sample.phase(),
                            true);
            if (!layout.visible()) {
                return;
            }
            renderBossBar(g, client.font, sample, layout);
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("AshvaldBossHudOverlay render failed", t);
            }
        }
    }

    private static void renderBossBar(
            GuiGraphicsExtractor g, Font font, RenderSample sample, HudLayout layout) {
        Rect frame = layout.frameRect();
        Rect bar = layout.barRect();
        Rect trail = layout.trailRect();
        Rect fill = layout.fillRect();
        boolean phase2 = layout.phase2Active() || sample.moltenIgnited();

        // 0. Translucent dark-smoke backdrop plate wrapping title, bar and subtitle rows so the
        //    1.0f text stays readable against bright sky, clouds and lava flames.
        int plateX = Math.max(0, bar.x() - PLATE_PAD_X);
        int plateY = Math.max(0, layout.titleY() - PLATE_PAD_TOP);
        int plateRight = bar.x() + bar.width() + PLATE_PAD_X;
        int plateBottom = layout.subtitleY() + 9 + PLATE_PAD_BOTTOM;
        g.fill(plateX, plateY, plateRight, plateBottom, PLATE_BG);
        // Delicate forged-iron edges with an inset antique-gold hairline (top & bottom).
        g.fill(plateX, plateY, plateRight, plateY + 1, PLATE_IRON_LINE);
        g.fill(plateX + 2, plateY + 1, plateRight - 2, plateY + 2, PLATE_GOLD_LINE);
        g.fill(
                plateX,
                plateBottom - 1,
                plateRight,
                plateBottom,
                phase2 ? PLATE_MOLTEN_LINE : PLATE_IRON_LINE);
        g.fill(
                plateX + 2,
                plateBottom - 2,
                plateRight - 2,
                plateBottom - 1,
                phase2 ? PLATE_MOLTEN_LINE : PLATE_GOLD_LINE);
        // Gothic chamfer corner brackets in antique gold at the four plate corners.
        drawPlateCorner(g, plateX + 1, plateY + 1, 1, 1);
        drawPlateCorner(g, plateRight - 2, plateY + 1, -1, 1);
        drawPlateCorner(g, plateX + 1, plateBottom - 2, 1, -1);
        drawPlateCorner(g, plateRight - 2, plateBottom - 2, -1, -1);

        // 1. Heavy dark-stone & forged black-iron outer frame
        g.fill(frame.x() - 1, frame.y() - 1, frame.x() + frame.width() + 1, frame.y() + frame.height() + 1, IRON_OUTER);
        g.fill(frame.x(), frame.y(), frame.x() + frame.width(), frame.y() + frame.height(), STONE_BEVEL_DARK);
        // Top & left chiseled stone highlight bevel
        g.fill(frame.x(), frame.y(), frame.x() + frame.width(), frame.y() + 1, STONE_BEVEL_LIGHT);
        g.fill(frame.x(), frame.y(), frame.x() + 1, frame.y() + frame.height(), STONE_BEVEL_LIGHT);
        // 4 corner forged brass rivets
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

        // 6. Boss display name (left-aligned above bar, 1.0f — trimmed only to clear the damage readout)
        String title = sample.snapshot().displayName();
        if (title == null || title.isBlank()) {
            title = DEFAULT_TITLE;
        }
        String recentDmg = layout.formattedRecentDamage();
        String shownDmg =
                recentDmg == null || recentDmg.isEmpty() ? "" : "-" + recentDmg;
        int dmgW = shownDmg.isEmpty() ? 0 : font.width(shownDmg);
        int titleMaxW = Math.max(24, bar.width() - (dmgW > 0 ? dmgW + 8 : 0));
        g.text(
                font,
                trimToWidth(font, title, titleMaxW),
                layout.titleX(),
                layout.titleY(),
                phase2 ? TITLE_COLOR_P2 : TITLE_COLOR_P1,
                true);

        // 7. Cumulative recent combo damage (right-aligned above bar, 1.0f)
        if (dmgW > 0) {
            g.text(font, shownDmg, layout.damageTextX() - dmgW, layout.damageTextY(), DAMAGE_COLOR, true);
        }

        // 8. Phase subtitle (left, 1.0f) & numeric HP readout (right, 1.0f).
        //    The subtitle is trimmed to bar.width() - hpW - 10 so the two never overlap.
        String subtitle = sample.snapshot().subtitle();
        if (subtitle == null || subtitle.isBlank()) {
            subtitle = phase2 ? DEFAULT_SUBTITLE_P2 : DEFAULT_SUBTITLE_P1;
        }
        String hpReadout =
                String.format(
                        Locale.ROOT,
                        "%,d / %,d",
                        Math.max(0L, Math.round(sample.currentHp())),
                        Math.max(1L, Math.round(sample.maxHp())));
        int hpW = font.width(hpReadout);
        int subtitleMaxW = Math.max(16, bar.width() - hpW - 10);
        String shownSubtitle = trimToWidth(font, subtitle, subtitleMaxW);
        boolean warning = subtitle.contains("⚠");
        if (warning) {
            // Deep crimson warning band behind the telegraph subtitle, amber text on top.
            int bandX = Math.max(plateX + 2, layout.subtitleX() - 3);
            int bandY = layout.subtitleY() - 2;
            int bandRight = layout.subtitleX() + font.width(shownSubtitle) + 6;
            int bandBottom = layout.subtitleY() + 11;
            g.fill(bandX, bandY, bandRight, bandBottom, WARNING_BAND_BG);
            g.fill(bandX, bandY, bandRight, bandY + 1, WARNING_BAND_LINE);
            g.fill(bandX, bandBottom - 1, bandRight, bandBottom, WARNING_BAND_LINE);
        }
        g.text(
                font,
                shownSubtitle,
                layout.subtitleX(),
                layout.subtitleY(),
                warning ? WARNING_TEXT_COLOR : SUBTITLE_COLOR,
                true);
        g.text(
                font,
                hpReadout,
                bar.x() + bar.width() - hpW,
                layout.subtitleY(),
                HP_TEXT_COLOR,
                true);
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

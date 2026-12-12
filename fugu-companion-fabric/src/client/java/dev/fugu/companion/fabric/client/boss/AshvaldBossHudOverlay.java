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
    private static final int DAMAGE_COLOR = 0xFFFFE082;
    private static final int HP_TEXT_COLOR = 0xFFB5A9A2;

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

        // 6. Boss display name (left-aligned above bar)
        String title = sample.snapshot().displayName();
        if (title == null || title.isBlank()) {
            title = DEFAULT_TITLE;
        }
        g.text(font, title, layout.titleX(), layout.titleY(), phase2 ? TITLE_COLOR_P2 : TITLE_COLOR_P1, true);

        // 7. Cumulative recent combo damage (right-aligned above bar)
        String recentDmg = layout.formattedRecentDamage();
        if (recentDmg != null && !recentDmg.isEmpty()) {
            int dmgW = font.width(recentDmg);
            g.text(font, recentDmg, layout.damageTextX() - dmgW, layout.damageTextY(), DAMAGE_COLOR, true);
        }

        // 8. Phase subtitle (left-aligned below bar) & compact numeric HP readout (right-aligned below bar)
        String subtitle = sample.snapshot().subtitle();
        if (subtitle == null || subtitle.isBlank()) {
            subtitle = phase2 ? DEFAULT_SUBTITLE_P2 : DEFAULT_SUBTITLE_P1;
        }
        drawScaledText(g, font, subtitle, layout.subtitleX(), layout.subtitleY(), 0.78f, SUBTITLE_COLOR);

        String hpReadout =
                String.format(
                        Locale.ROOT,
                        "%,d / %,d",
                        Math.max(0L, Math.round(sample.currentHp())),
                        Math.max(1L, Math.round(sample.maxHp())));
        float hpScale = 0.76f;
        int hpW = Math.round(font.width(hpReadout) * hpScale);
        drawScaledText(
                g,
                font,
                hpReadout,
                bar.x() + bar.width() - hpW,
                layout.subtitleY(),
                hpScale,
                HP_TEXT_COLOR);
    }

    private static void drawScaledText(
            GuiGraphicsExtractor g, Font font, String text, int x, int y, float scale, int color) {
        if (text == null || text.isEmpty()) {
            return;
        }
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(x, y);
            pose.scale(scale, scale);
            g.text(font, text, 0, 0, color, true);
        } finally {
            pose.popMatrix();
        }
    }
}

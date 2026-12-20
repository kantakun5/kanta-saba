package dev.fugu.companion.client.boss;

import dev.fugu.companion.client.combat.CombatHudLayout;
import java.util.Locale;

/**
 * Pure-Java layout calculator for Ashvald's Soulslike top-center boss HP bar,
 * delayed damage trail bar, 55% phase-2 threshold marker, and cumulative hit readout.
 *
 * <p>Positioned at the top-center of the viewport ({@link #TOP_MARGIN_PX}) so it never overlaps
 * the bottom survival hearts/armor bar, hotbar, or ActionBar attack warnings.
 */
public final class AshvaldHudLayoutMath {
    public static final float PHASE2_THRESHOLD_RATIO = 0.55f;
    public static final int BAR_HEIGHT_PX = 10;
    public static final int FRAME_PADDING_PX = 2;
    public static final int MIN_BAR_WIDTH_PX = 180;
    public static final int MAX_BAR_WIDTH_PX = 360;
    public static final int TOP_MARGIN_PX = 22;
    public static final int TITLE_OFFSET_ABOVE_BAR_PX = 14;

    private AshvaldHudLayoutMath() {}

    public record Rect(int x, int y, int width, int height) {}

    public record HudLayout(
            boolean visible,
            Rect frameRect,
            Rect barRect,
            Rect fillRect,
            Rect trailRect,
            int phaseMarkerX,
            int titleX,
            int titleY,
            int subtitleX,
            int subtitleY,
            int damageTextX,
            int damageTextY,
            double hpRatio,
            double trailRatio,
            boolean phase2Active,
            String formattedRecentDamage) {

        public static final HudLayout HIDDEN =
                new HudLayout(
                        false,
                        new Rect(0, 0, 0, 0),
                        new Rect(0, 0, 0, 0),
                        new Rect(0, 0, 0, 0),
                        new Rect(0, 0, 0, 0),
                        0, 0, 0, 0, 0, 0, 0,
                        0.0, 0.0, false, "");
    }

    public static HudLayout compute(
            int screenWidth,
            int screenHeight,
            double currentHp,
            double maxHp,
            double trailHp,
            double recentDamage,
            int phase,
            boolean active) {
        return compute(screenWidth, screenHeight, currentHp, maxHp, trailHp, recentDamage, phase, active, 0);
    }

    public static HudLayout compute(
            int screenWidth,
            int screenHeight,
            double currentHp,
            double maxHp,
            double trailHp,
            double recentDamage,
            int phase,
            boolean active,
            int topOffsetY) {
        if (!active || screenWidth <= 0 || screenHeight <= 0 || maxHp <= 0.0 || !Double.isFinite(maxHp)) {
            return HudLayout.HIDDEN;
        }

        double safeCurrent = Double.isFinite(currentHp) ? currentHp : 0.0;
        double safeTrail = Double.isFinite(trailHp) ? trailHp : safeCurrent;
        double safeRecent = Double.isFinite(recentDamage) ? Math.max(0.0, recentDamage) : 0.0;

        double hpRatio = Math.clamp(safeCurrent / maxHp, 0.0, 1.0);
        double trailRatio = Math.max(hpRatio, Math.clamp(safeTrail / maxHp, 0.0, 1.0));

        int availableMax = Math.max(40, screenWidth - 24);
        int idealWidth = (int) Math.round(screenWidth * 0.44);
        int barWidth = Math.min(availableMax, Math.clamp(idealWidth, MIN_BAR_WIDTH_PX, MAX_BAR_WIDTH_PX));
        int barX = (screenWidth - barWidth) / 2;
        int safeOffset = Math.max(0, topOffsetY);
        int baseBarY = Math.min(Math.max(TOP_MARGIN_PX + TITLE_OFFSET_ABOVE_BAR_PX, 24), Math.max(24, screenHeight - 40));
        int hotbarLimitY = Math.max(baseBarY, screenHeight - 56 - BAR_HEIGHT_PX);
        int barY = Math.min(baseBarY + safeOffset, hotbarLimitY);

        int fillWidth = (int) Math.round(barWidth * hpRatio);
        int trailWidth = (int) Math.round(barWidth * trailRatio);
        int phaseMarkerX = barX + (int) Math.round(barWidth * PHASE2_THRESHOLD_RATIO);

        Rect frameRect =
                new Rect(
                        barX - FRAME_PADDING_PX,
                        barY - FRAME_PADDING_PX,
                        barWidth + FRAME_PADDING_PX * 2,
                        BAR_HEIGHT_PX + FRAME_PADDING_PX * 2);
        Rect barRect = new Rect(barX, barY, barWidth, BAR_HEIGHT_PX);
        Rect fillRect = new Rect(barX, barY, fillWidth, BAR_HEIGHT_PX);
        Rect trailRect = new Rect(barX, barY, trailWidth, BAR_HEIGHT_PX);

        int titleX = barX;
        int titleY = barY - TITLE_OFFSET_ABOVE_BAR_PX;
        int subtitleX = barX;
        int subtitleY = barY + BAR_HEIGHT_PX + 6;
        int damageTextX = barX + barWidth;
        int damageTextY = barY - TITLE_OFFSET_ABOVE_BAR_PX;

        String formattedDamage =
                safeRecent >= 1.0
                        ? String.format(Locale.ROOT, "%,d", Math.round(safeRecent))
                        : "";
        boolean phase2Active = phase >= 2 || hpRatio <= PHASE2_THRESHOLD_RATIO;

        return new HudLayout(
                true,
                frameRect,
                barRect,
                fillRect,
                trailRect,
                phaseMarkerX,
                titleX,
                titleY,
                subtitleX,
                subtitleY,
                damageTextX,
                damageTextY,
                hpRatio,
                trailRatio,
                phase2Active,
                formattedDamage);
    }

    /**
     * Plate rect mirroring {@code AshvaldBossHudOverlay.renderBossBar}: pad X 6, pad top 4,
     * content bottom {@code subtitleY+9} (or warning {@code subtitleY+13+11}), pad bottom 4.
     * Stance gauge adds {@code 6+4} to the subtitle row when shown.
     */
    public static CombatHudLayout.ScreenRect estimatePlateRect(int screenWidth, int screenHeight, HudLayout layout, boolean showStance, boolean hasSeparateWarning) {
        if (layout == null || !layout.visible() || layout.barRect() == null || layout.barRect().width() <= 0 || layout.barRect().height() <= 0) {
            return new CombatHudLayout.ScreenRect(0, 0, 0, 0);
        }
        Rect bar = layout.barRect();
        int stanceExtraY = showStance ? (6 + 4) : 0;
        int subtitleY = layout.subtitleY() + stanceExtraY;
        int plateX = Math.max(0, bar.x() - 6);
        int plateY = Math.max(0, layout.titleY() - 4);
        int plateRight = bar.x() + bar.width() + 6;
        if (screenWidth > 0) plateRight = Math.min(plateRight, screenWidth);
        int contentBottom = hasSeparateWarning ? (subtitleY + 13 + 11) : (subtitleY + 9);
        int plateBottom = contentBottom + 4;
        if (screenHeight > 0) plateBottom = Math.min(plateBottom, screenHeight);
        return new CombatHudLayout.ScreenRect(plateX, plateY, Math.max(0, plateRight - plateX), Math.max(0, plateBottom - plateY));
    }
}

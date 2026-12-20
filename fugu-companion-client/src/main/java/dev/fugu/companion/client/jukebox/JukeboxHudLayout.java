package dev.fugu.companion.client.jukebox;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.jukebox.JukeboxLayoutMath.Rect;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.raid.RaidHudLayoutMath;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure Java collision-avoidance HUD layout solver for the left-center Minecraft stone
 * Jukebox Now-Playing panel (baseline {@code 198x90}, auto-switching to {@code 164x32}
 * compact mini-bar on low resolutions or crowded HUDs) and non-overlapping toast placement.
 */
public final class JukeboxHudLayout {
    public static final int HUD_MARGIN = 6;
    public static final int FULL_HUD_WIDTH = 198;
    public static final int FULL_HUD_HEIGHT = 90;
    public static final int COMPACT_HUD_WIDTH = 164;
    public static final int COMPACT_HUD_HEIGHT = 32;
    public static final int TOAST_WIDTH = 178;
    public static final int TOAST_HEIGHT = 34;
    public static final int TOAST_GAP = 4;
    public static final int MIN_WIDTH_FOR_FULL = 460;
    public static final int MIN_HEIGHT_FOR_FULL = 260;

    private JukeboxHudLayout() {}

    /** Active HUD context used to compute collision-free placement. */
    public record HudContext(
            int screenW,
            int screenH,
            boolean slotOddsActive,
            Rect slotOddsRect,
            boolean combatHudActive,
            Rect combatSkillBarRect,
            Rect combatHintRect,
            boolean raidHudActive,
            boolean perfLineActive,
            int marketToastCount) {

        public static HudContext simple(int screenW, int screenH) {
            return new HudContext(screenW, screenH, false, null, false, null, null, false, false, 0);
        }
    }

    /** Computed HUD panel and toast geometry, plus internal Now-Playing sub-regions. */
    public record HudLayout(
            Rect screen,
            Rect hudPanel,
            boolean compact,
            Rect coverRect,
            Rect badgeRect,
            Rect titleRect,
            Rect artistRect,
            Rect progressRect,
            Rect vizRect,
            Rect toastRect) {

        /** Computes up to {@code count} non-overlapping visualizer bar rects inside {@link #vizRect}. */
        public List<Rect> vizBarRects(int count) {
            if (vizRect.isEmpty() || count <= 0) {
                return List.of();
            }
            int safeCount = Math.max(1, count);
            int pad = vizRect.width() >= 64 ? 2 : 1;
            int innerX = vizRect.x() + pad;
            int innerY = vizRect.y() + pad;
            int innerW = Math.max(safeCount, vizRect.width() - pad * 2);
            int innerH = Math.max(3, vizRect.height() - pad * 2);
            int gap = innerW >= safeCount * 3 ? 1 : 0;
            int barW = Math.max(1, (innerW - gap * (safeCount - 1)) / safeCount);
            int totalW = barW * safeCount + gap * (safeCount - 1);
            int startX = innerX + Math.max(0, (innerW - totalW) / 2);
            List<Rect> bars = new ArrayList<>(safeCount);
            for (int i = 0; i < safeCount; i++) {
                bars.add(new Rect(startX + i * (barW + gap), innerY, barW, innerH));
            }
            return List.copyOf(bars);
        }
    }

    public static HudLayout compute(int screenW, int screenH) {
        return compute(HudContext.simple(screenW, screenH));
    }

    public static HudLayout compute(
            int screenW,
            int screenH,
            boolean slotOddsActive,
            boolean combatHudActive,
            boolean raidHudActive,
            boolean perfLineActive,
            int marketToastCount) {
        return compute(new HudContext(
                screenW,
                screenH,
                slotOddsActive,
                null,
                combatHudActive,
                null,
                null,
                raidHudActive,
                perfLineActive,
                marketToastCount));
    }

    public static HudLayout compute(HudContext ctx) {
        HudContext safeCtx = ctx != null ? ctx : HudContext.simple(640, 360);
        int sw = Math.max(240, safeCtx.screenW());
        int sh = Math.max(180, safeCtx.screenH());
        Rect screen = new Rect(0, 0, sw, sh);

        List<Rect> hudObstacles = buildHudObstacles(sw, sh, safeCtx);
        boolean allowFull = sw >= MIN_WIDTH_FOR_FULL && sh >= MIN_HEIGHT_FOR_FULL;

        Rect hudPanel = null;
        boolean compact = false;
        if (allowFull) {
            hudPanel = pickCollisionFreeCandidate(
                    buildPanelCandidates(sw, sh, FULL_HUD_WIDTH, FULL_HUD_HEIGHT, safeCtx),
                    screen,
                    hudObstacles);
        }
        if (hudPanel == null) {
            compact = true;
            int compactW = Math.min(COMPACT_HUD_WIDTH, Math.max(110, sw - HUD_MARGIN * 2));
            hudPanel = pickCollisionFreeCandidate(
                    buildPanelCandidates(sw, sh, compactW, COMPACT_HUD_HEIGHT, safeCtx),
                    screen,
                    hudObstacles);
            if (hudPanel == null) {
                int fallbackY = Math.max(HUD_MARGIN, Math.min(sh - HUD_MARGIN - COMPACT_HUD_HEIGHT, (sh - COMPACT_HUD_HEIGHT) / 2));
                hudPanel = new Rect(HUD_MARGIN, fallbackY, compactW, COMPACT_HUD_HEIGHT);
            }
        }

        Rect toastRect = computeToastRect(sw, sh, safeCtx, hudPanel);
        return buildSubRegions(screen, hudPanel, compact, toastRect);
    }

    /** Returns the effective logical width for {@code style}. */
    public static int effectiveBaseWidth(JukeboxHudStyle style) {
        return (style != null ? style : JukeboxHudStyle.STONE_FULL).baseWidth();
    }

    /**
     * Returns the effective logical height for {@code style}, shrinking cleanly when
     * {@code showVisualizer} is {@code false} on tall card styles so no empty hole remains.
     */
    public static int effectiveBaseHeight(JukeboxHudStyle style, boolean showVisualizer) {
        JukeboxHudStyle safeStyle = style != null ? style : JukeboxHudStyle.STONE_FULL;
        if (!showVisualizer) {
            return switch (safeStyle) {
                case STONE_FULL, WOOD_JUKEBOX -> 62;
                case GLASS_MINIMAL -> 51;
                case COMPACT_BAR, SLIM_SEEK -> safeStyle.baseHeight();
            };
        }
        return safeStyle.baseHeight();
    }

    /**
     * Style- and customization-aware HUD layout solver supporting all 5 {@link JukeboxHudStyle}
     * presets, cover/visualizer toggles, and either collision-free auto placement or user-defined
     * custom positioning via {@link CombatHudLayout}.
     */
    public static HudLayout computeStyled(
            HudContext ctx,
            JukeboxHudStyle style,
            boolean showCover,
            boolean showVisualizer,
            boolean customPosition,
            CombatHudLayout.HudPartConfig partCfg) {
        return computeStyled(ctx, style, showCover, showVisualizer, customPosition, partCfg, List.of());
    }

    public static HudLayout computeStyled(
            HudContext ctx,
            JukeboxHudStyle style,
            boolean showCover,
            boolean showVisualizer,
            boolean customPosition,
            CombatHudLayout.HudPartConfig customCfg,
            java.util.List<JukeboxLayoutMath.Rect> extraObstacles) {
        HudContext safeCtx = ctx != null ? ctx : HudContext.simple(640, 360);
        JukeboxHudStyle safeStyle = style != null ? style : JukeboxHudStyle.STONE_FULL;
        CombatHudLayout.HudPartConfig safeCfg =
                customCfg != null ? customCfg : CombatHudLayout.HudPart.JUKEBOX_HUD.defaultConfig();
        List<Rect> safeExtraObstacles = new ArrayList<>();
        if (extraObstacles != null) {
            for (Rect extra : extraObstacles) {
                if (extra != null && !extra.isEmpty()) {
                    safeExtraObstacles.add(extra);
                }
            }
        }
        int sw = Math.max(240, safeCtx.screenW());
        int sh = Math.max(180, safeCtx.screenH());
        Rect screen = new Rect(0, 0, sw, sh);

        int baseW = effectiveBaseWidth(safeStyle);
        int baseH = effectiveBaseHeight(safeStyle, showVisualizer);

        Rect hudPanel;
        JukeboxHudStyle resolvedStyle = safeStyle;
        if (customPosition) {
            float maxFitScale = Math.min(
                    (sw - HUD_MARGIN * 2f) / Math.max(1, baseW),
                    (sh - HUD_MARGIN * 2f) / Math.max(1, baseH));
            float fitScale = Math.max(0.1f, Math.min(safeCfg.scale(), maxFitScale));
            int fitW = Math.min(sw - HUD_MARGIN * 2, Math.max(1, Math.round(baseW * fitScale)));
            int fitH = Math.min(sh - HUD_MARGIN * 2, Math.max(1, Math.round(baseH * fitScale)));
            CombatHudLayout.HudPartConfig fitCfg = new CombatHudLayout.HudPartConfig(
                    1.0f, safeCfg.opacity(), safeCfg.xRatio(), safeCfg.yRatio());
            CombatHudLayout.ScreenRect sr =
                    CombatHudLayout.computeRect(sw, sh, fitW, fitH, fitCfg);
            hudPanel = new Rect(sr.x(), sr.y(), sr.width(), sr.height());
        } else {
            List<Rect> hudObstacles = buildHudObstacles(sw, sh, safeCtx);
            hudObstacles.addAll(safeExtraObstacles);
            int scaledW = Math.max(1, Math.round(baseW * safeCfg.scale()));
            int scaledH = Math.max(1, Math.round(baseH * safeCfg.scale()));
            boolean allowRequested =
                    safeStyle.compactLayout()
                            || (sw >= MIN_WIDTH_FOR_FULL && sh >= MIN_HEIGHT_FOR_FULL);
            hudPanel = allowRequested
                    ? pickCollisionFreeCandidate(
                            buildPanelCandidates(sw, sh, scaledW, scaledH, safeCtx, safeExtraObstacles),
                            screen,
                            hudObstacles)
                    : null;
            if (hudPanel == null) {
                resolvedStyle = safeStyle == JukeboxHudStyle.SLIM_SEEK
                        ? JukeboxHudStyle.SLIM_SEEK
                        : JukeboxHudStyle.COMPACT_BAR;
                int cBaseW = effectiveBaseWidth(resolvedStyle);
                int cBaseH = effectiveBaseHeight(resolvedStyle, showVisualizer);
                int cScaledW = Math.min(
                        Math.max(1, Math.round(cBaseW * safeCfg.scale())),
                        Math.max(110, sw - HUD_MARGIN * 2));
                int cScaledH = Math.max(1, Math.round(cBaseH * safeCfg.scale()));
                hudPanel = pickCollisionFreeCandidate(
                        buildPanelCandidates(sw, sh, cScaledW, cScaledH, safeCtx, safeExtraObstacles),
                        screen,
                        hudObstacles);
                if (hudPanel == null) {
                    int fallbackY = Math.max(
                            HUD_MARGIN,
                            Math.min(sh - HUD_MARGIN - cScaledH, (sh - cScaledH) / 2));
                    hudPanel = new Rect(HUD_MARGIN, fallbackY, cScaledW, cScaledH);
                }
                baseW = cBaseW;
                baseH = cBaseH;
            }
        }

        HudLayout local = subRegionsForStyle(baseW, baseH, resolvedStyle, showCover, showVisualizer);
        Rect toastRect = computeToastRect(sw, sh, safeCtx, hudPanel);
        return scaleLocalLayout(screen, hudPanel, local, resolvedStyle.compactLayout(), toastRect);
    }

    /**
     * Computes local {@code (0, 0, baseW, baseH)} sub-regions for the requested style and toggles.
     */
    public static HudLayout subRegionsForStyle(
            int baseW,
            int baseH,
            JukeboxHudStyle style,
            boolean showCover,
            boolean showVisualizer) {
        JukeboxHudStyle safeStyle = style != null ? style : JukeboxHudStyle.STONE_FULL;
        int w = Math.max(80, baseW);
        int h = Math.max(20, baseH);
        Rect screen = new Rect(0, 0, w, h);
        Rect panel = new Rect(0, 0, w, h);
        Rect emptyToast = new Rect(0, 0, 0, 0);

        if (safeStyle == JukeboxHudStyle.SLIM_SEEK) {
            int pad = 4;
            int ix = pad;
            int iy = pad;
            int iw = Math.max(40, w - pad * 2);
            int timeW = Math.min(48, Math.max(28, iw * 28 / 100));
            Rect titleRect = new Rect(ix, iy, Math.max(24, iw - timeW - 4), 10);
            Rect artistRect = new Rect(titleRect.right() + 4, iy, Math.max(16, ix + iw - (titleRect.right() + 4)), 10);
            Rect progressRect = new Rect(ix, h - pad - 3, iw, 3);
            Rect empty = new Rect(ix, iy, 0, 0);
            return new HudLayout(
                    screen,
                    panel,
                    true,
                    empty,
                    new Rect(ix + iw, iy, 0, 0),
                    titleRect,
                    artistRect,
                    progressRect,
                    new Rect(ix + iw, iy, 0, 0),
                    emptyToast);
        }

        if (safeStyle == JukeboxHudStyle.COMPACT_BAR) {
            int pad = 4;
            int ix = pad;
            int iy = pad;
            int iw = Math.max(40, w - pad * 2);
            int ih = Math.max(20, h - pad * 2);
            int coverSize = showCover ? Math.min(20, ih - 4) : 0;
            Rect coverRect = new Rect(ix, iy, coverSize, coverSize);
            int vizW = showVisualizer ? Math.min(34, Math.max(0, iw - coverSize - 56)) : 0;
            Rect vizRect = vizW >= 16
                    ? new Rect(ix + iw - vizW, iy + 1, vizW, Math.max(8, Math.min(18, ih - 8)))
                    : new Rect(ix + iw, iy, 0, 0);
            int textX = showCover ? (coverRect.right() + 4) : ix;
            int textEnd = vizRect.isEmpty() ? (ix + iw) : (vizRect.x() - 4);
            int textW = Math.max(24, textEnd - textX);
            int badgeW = Math.min(54, Math.max(28, textW * 40 / 100));
            Rect titleRect = new Rect(textX, iy, Math.max(16, textW - badgeW - 2), 10);
            Rect badgeRect = new Rect(
                    titleRect.right() + 2,
                    iy,
                    Math.max(16, textEnd - (titleRect.right() + 2)),
                    10);
            Rect artistRect = new Rect(textX, iy + 11, textW, 9);
            Rect progressRect = new Rect(ix, h - pad - 4, iw, 4);
            return new HudLayout(
                    screen,
                    panel,
                    true,
                    coverRect,
                    badgeRect,
                    titleRect,
                    artistRect,
                    progressRect,
                    vizRect,
                    emptyToast);
        }

        if (safeStyle == JukeboxHudStyle.GLASS_MINIMAL) {
            int pad = 5;
            int ix = pad;
            int iy = pad;
            int iw = Math.max(40, w - pad * 2);
            int coverSize = showCover ? 28 : 0;
            Rect coverRect = new Rect(ix, iy, coverSize, coverSize);
            int rightX = showCover ? (coverRect.right() + 6) : ix;
            int rightW = Math.max(40, ix + iw - rightX);
            int badgeW = Math.min(56, Math.max(30, rightW * 36 / 100));
            Rect titleRect = new Rect(rightX, iy, Math.max(24, rightW - badgeW - 3), 10);
            Rect badgeRect = new Rect(titleRect.right() + 3, iy, Math.max(20, ix + iw - (titleRect.right() + 3)), 10);
            Rect artistRect = new Rect(rightX, titleRect.bottom() + 2, rightW, 10);
            int progY = Math.max(coverRect.bottom(), artistRect.bottom()) + 3;
            Rect progressRect = new Rect(ix, progY, iw, 10);
            int vizY = progressRect.bottom() + 3;
            int vizH = showVisualizer ? Math.max(10, h - pad - vizY) : 0;
            Rect vizRect = showVisualizer ? new Rect(ix, vizY, iw, vizH) : new Rect(ix, vizY, 0, 0);
            return new HudLayout(
                    screen,
                    panel,
                    false,
                    coverRect,
                    badgeRect,
                    titleRect,
                    artistRect,
                    progressRect,
                    vizRect,
                    emptyToast);
        }

        // STONE_FULL and WOOD_JUKEBOX
        int pad = 6;
        int ix = pad;
        int iy = pad;
        int iw = Math.max(40, w - pad * 2);
        int coverSize = showCover ? 36 : 0;
        Rect coverRect = new Rect(ix, iy, coverSize, coverSize);
        int rightX = showCover ? (coverRect.right() + 6) : ix;
        int rightW = Math.max(40, ix + iw - rightX);
        Rect badgeRect = new Rect(rightX, iy, rightW, 11);
        Rect titleRect = new Rect(rightX, badgeRect.bottom() + 2, rightW, 11);
        Rect artistRect = new Rect(rightX, titleRect.bottom() + 2, rightW, 10);
        int progY = Math.max(coverRect.bottom(), artistRect.bottom()) + 4;
        Rect progressRect = new Rect(ix, progY, iw, 10);
        int vizY = progressRect.bottom() + 4;
        int vizH = showVisualizer ? Math.max(12, h - pad - vizY) : 0;
        Rect vizRect = showVisualizer ? new Rect(ix, vizY, iw, vizH) : new Rect(ix, vizY, 0, 0);
        return new HudLayout(
                screen,
                panel,
                false,
                coverRect,
                badgeRect,
                titleRect,
                artistRect,
                progressRect,
                vizRect,
                emptyToast);
    }

    private static HudLayout scaleLocalLayout(
            Rect screen, Rect panel, HudLayout local, boolean compact, Rect toastRect) {
        int baseW = Math.max(1, local.hudPanel().width());
        int baseH = Math.max(1, local.hudPanel().height());
        double sx = panel.width() / (double) baseW;
        double sy = panel.height() / (double) baseH;
        return new HudLayout(
                screen,
                panel,
                compact,
                scaleRect(panel, local.coverRect(), sx, sy),
                scaleRect(panel, local.badgeRect(), sx, sy),
                scaleRect(panel, local.titleRect(), sx, sy),
                scaleRect(panel, local.artistRect(), sx, sy),
                scaleRect(panel, local.progressRect(), sx, sy),
                scaleRect(panel, local.vizRect(), sx, sy),
                toastRect);
    }

    private static Rect scaleRect(Rect panel, Rect r, double sx, double sy) {
        if (r == null || r.isEmpty()) {
            return new Rect(panel.x() + (int) Math.round(r == null ? 0 : r.x() * sx),
                    panel.y() + (int) Math.round(r == null ? 0 : r.y() * sy), 0, 0);
        }
        int x1 = panel.x() + (int) Math.round(r.x() * sx);
        int y1 = panel.y() + (int) Math.round(r.y() * sy);
        int x2 = Math.min(panel.right(), panel.x() + (int) Math.round(r.right() * sx));
        int y2 = Math.min(panel.bottom(), panel.y() + (int) Math.round(r.bottom() * sy));
        return new Rect(x1, y1, Math.max(1, x2 - x1), Math.max(1, y2 - y1));
    }

    private static List<Rect> buildHudObstacles(int sw, int sh, HudContext ctx) {
        List<Rect> obstacles = new ArrayList<>();

        // Vanilla hotbar + health/hunger/armor/XP bars
        int hotbarW = Math.min(sw, 200);
        int hotbarH = sh >= 260 ? 54 : 44;
        obstacles.add(new Rect((sw - hotbarW) / 2, sh - hotbarH, hotbarW, hotbarH));

        // Vanilla BossBar (top center)
        int bossW = Math.min(sw - 12, 184);
        obstacles.add(new Rect((sw - bossW) / 2, 10, bossW, 24));

        // Bottom-left life chip (always visible when combat HUD is not in combat mode)
        obstacles.add(new Rect(4, Math.max(0, sh - 24), Math.min(110, sw / 3), 24));

        // Bottom-right Money HUD
        int moneyTop = Math.max(0, sh - 78);
        obstacles.add(new Rect(Math.max(0, sw - 120), moneyTop, 120, sh - moneyTop));

        if (ctx.slotOddsActive()) {
            if (ctx.slotOddsRect() != null && !ctx.slotOddsRect().isEmpty()) {
                obstacles.add(ctx.slotOddsRect());
            } else {
                int slotW = Math.max(64, Math.min(sw / 3, 180));
                int slotH = Math.min(84, sh / 3);
                obstacles.add(new Rect(4, Math.max(HUD_MARGIN, (sh - slotH) / 2), slotW, slotH));
            }
        }

        if (ctx.combatHudActive()) {
            if (ctx.combatSkillBarRect() != null && !ctx.combatSkillBarRect().isEmpty()) {
                obstacles.add(ctx.combatSkillBarRect());
            } else {
                CombatHudLayout.ScreenRect sr = CombatHudLayout.computeRect(
                        sw, sh, 278, 54, CombatHudLayout.HudPart.SKILL_BAR.defaultConfig());
                obstacles.add(new Rect(sr.x(), sr.y(), sr.width(), sr.height()));
            }
            if (ctx.combatHintRect() != null && !ctx.combatHintRect().isEmpty()) {
                obstacles.add(ctx.combatHintRect());
            } else {
                int hintW = Math.min(130, sw / 3);
                int hintH = 56;
                obstacles.add(new Rect(4, Math.max(HUD_MARGIN, sh - 4 - hintH), hintW, hintH));
            }
        }

        if (ctx.raidHudActive()) {
            RaidHudLayoutMath.Layout raid = RaidHudLayoutMath.compute(sw, sh);
            obstacles.add(toLocalRect(raid.rightPanel()));
            if (!raid.topBanner().isEmpty()) {
                obstacles.add(toLocalRect(raid.topBanner()));
            }
        }

        if (ctx.marketToastCount() > 0) {
            for (MarketLayoutMath.Rect r : MarketLayoutMath.computeToastRects(
                    sw, sh, ctx.marketToastCount(), ctx.raidHudActive(), ctx.perfLineActive())) {
                obstacles.add(toLocalRect(r));
            }
        }
        return obstacles;
    }

    private static List<Rect> buildPanelCandidates(int sw, int sh, int w, int h, HudContext ctx) {
        return buildPanelCandidates(sw, sh, w, h, ctx, List.of());
    }

    private static List<Rect> buildPanelCandidates(int sw, int sh, int w, int h, HudContext ctx, List<Rect> extraObstacles) {
        List<Rect> candidates = new ArrayList<>(6);
        int centerY = Math.max(HUD_MARGIN, Math.min(sh - HUD_MARGIN - h, (sh - h) / 2));
        // 1. Primary left-center
        candidates.add(new Rect(HUD_MARGIN, centerY, w, h));

        // 2. Just above SlotOdds if active
        if (ctx.slotOddsActive()) {
            int slotY = (ctx.slotOddsRect() != null && !ctx.slotOddsRect().isEmpty())
                    ? ctx.slotOddsRect().y()
                    : Math.max(HUD_MARGIN, (sh - Math.min(84, sh / 3)) / 2);
            candidates.add(new Rect(HUD_MARGIN, Math.max(HUD_MARGIN, slotY - 4 - h), w, h));
        }

        // 3. Top-left (clear of BossBar at >= 420w)
        candidates.add(new Rect(HUD_MARGIN, HUD_MARGIN, w, h));

        // 4. Below top-center BossBar on left
        candidates.add(new Rect(HUD_MARGIN, 36, w, h));

        // 5. Lower-left above life chip / hint panel
        int lowerLeftY = Math.max(HUD_MARGIN, sh - (ctx.combatHudActive() ? 64 : 28) - h);
        candidates.add(new Rect(HUD_MARGIN, lowerLeftY, w, h));

        // 6. Mid-left above hotbar (even if narrower screen pushes left above bottom obstacles)
        candidates.add(new Rect(HUD_MARGIN, Math.max(HUD_MARGIN, sh - 60 - h), w, h));

        // 7. Directly below each left-aligned extra obstacle (e.g. PET_HUD at (6,8,136x96) -> (6,108))
        if (extraObstacles != null) {
            for (Rect obs : extraObstacles) {
                if (obs != null && !obs.isEmpty() && obs.x() < sw / 2) {
                    Rect below = new Rect(HUD_MARGIN, obs.bottom() + 4, w, h);
                    if (!candidates.contains(below)) {
                        candidates.add(below);
                    }
                }
            }
        }
        return candidates;
    }

    private static Rect pickCollisionFreeCandidate(List<Rect> candidates, Rect screen, List<Rect> obstacles) {
        for (Rect c : candidates) {
            if (!screen.containsRect(c)) {
                continue;
            }
            boolean collides = false;
            for (Rect obs : obstacles) {
                if (c.intersects(obs)) {
                    collides = true;
                    break;
                }
            }
            if (!collides) {
                return c;
            }
        }
        return null;
    }

    private static Rect computeToastRect(int sw, int sh, HudContext ctx, Rect hudPanel) {
        Rect screen = new Rect(0, 0, sw, sh);
        int toastW = Math.min(TOAST_WIDTH, Math.max(110, sw - HUD_MARGIN * 2));
        int toastH = TOAST_HEIGHT;

        List<Rect> toastObstacles = new ArrayList<>();
        toastObstacles.add(hudPanel);
        int hotbarW = Math.min(sw, 200);
        int hotbarH = sh >= 260 ? 54 : 44;
        toastObstacles.add(new Rect((sw - hotbarW) / 2, sh - hotbarH, hotbarW, hotbarH));
        toastObstacles.add(new Rect(Math.max(0, sw - 120), Math.max(0, sh - 78), 120, 78));
        if (ctx.combatHudActive()) {
            CombatHudLayout.ScreenRect sr = CombatHudLayout.computeRect(
                    sw, sh, 278, 54, CombatHudLayout.HudPart.SKILL_BAR.defaultConfig());
            toastObstacles.add(new Rect(sr.x(), sr.y(), sr.width(), sr.height()));
        }

        int rightEdge = sw - HUD_MARGIN;
        if (ctx.raidHudActive()) {
            RaidHudLayoutMath.Layout raid = RaidHudLayoutMath.compute(sw, sh);
            Rect rp = toLocalRect(raid.rightPanel());
            toastObstacles.add(rp);
            if (!raid.topBanner().isEmpty()) {
                toastObstacles.add(toLocalRect(raid.topBanner()));
            }
            rightEdge = Math.min(rightEdge, rp.x() - HUD_MARGIN);
        }

        int startY = ctx.perfLineActive() ? (HUD_MARGIN + 12) : HUD_MARGIN;
        if (ctx.marketToastCount() > 0) {
            List<MarketLayoutMath.Rect> mToasts = MarketLayoutMath.computeToastRects(
                    sw, sh, ctx.marketToastCount(), ctx.raidHudActive(), ctx.perfLineActive());
            for (MarketLayoutMath.Rect mr : mToasts) {
                Rect local = toLocalRect(mr);
                toastObstacles.add(local);
                startY = Math.max(startY, local.bottom() + TOAST_GAP);
            }
        }

        List<Rect> candidates = new ArrayList<>(4);
        // 1. Top-right (stacked below MarketNewsToast and left of RaidHud)
        int trX = Math.max(HUD_MARGIN, rightEdge - toastW);
        candidates.add(new Rect(trX, startY, toastW, toastH));
        // 2. Top-right shifted left of MarketNewsToast if stacking went too low
        if (ctx.marketToastCount() > 0 && rightEdge - toastW * 2 - TOAST_GAP >= HUD_MARGIN) {
            candidates.add(new Rect(rightEdge - toastW * 2 - TOAST_GAP, ctx.perfLineActive() ? HUD_MARGIN + 12 : HUD_MARGIN, toastW, toastH));
        }
        // 3. Top-center above hotbar / below BossBar
        candidates.add(new Rect(Math.max(HUD_MARGIN, (sw - toastW) / 2), 36, toastW, toastH));
        // 4. Top-left fallback
        candidates.add(new Rect(HUD_MARGIN, HUD_MARGIN, toastW, toastH));

        Rect chosen = pickCollisionFreeCandidate(candidates, screen, toastObstacles);
        if (chosen != null) {
            return chosen;
        }
        // Last-resort clamped box above hotbar
        int safeY = Math.max(HUD_MARGIN, Math.min(sh - hotbarH - toastH - 4, startY));
        return new Rect(trX, safeY, toastW, toastH);
    }

    private static HudLayout buildSubRegions(Rect screen, Rect panel, boolean compact, Rect toastRect) {
        int pad = compact ? 4 : 6;
        int ix = panel.x() + pad;
        int iy = panel.y() + pad;
        int iw = Math.max(40, panel.width() - pad * 2);
        int ih = Math.max(20, panel.height() - pad * 2);

        if (compact) {
            int coverSize = Math.min(20, ih - 4);
            Rect coverRect = new Rect(ix, iy, coverSize, coverSize);
            int vizW = Math.min(34, Math.max(0, iw - coverSize - 56));
            Rect vizRect = vizW >= 16
                    ? new Rect(ix + iw - vizW, iy + 2, vizW, Math.max(8, coverSize - 4))
                    : new Rect(ix + iw, iy, 0, 0);
            int textX = coverRect.right() + 4;
            int textEnd = vizRect.isEmpty() ? (ix + iw) : (vizRect.x() - 4);
            int textW = Math.max(24, textEnd - textX);
            int badgeW = Math.min(54, Math.max(28, textW * 42 / 100));
            Rect titleRect = new Rect(textX, iy, Math.max(16, textW - badgeW - 2), 10);
            Rect badgeRect = new Rect(titleRect.right() + 2, iy, Math.max(16, textEnd - (titleRect.right() + 2)), 10);
            Rect artistRect = new Rect(textX, iy + 11, textW, 9);
            Rect progressRect = new Rect(ix, panel.bottom() - pad - 3, iw, 3);
            return new HudLayout(
                    screen,
                    panel,
                    true,
                    coverRect,
                    badgeRect,
                    titleRect,
                    artistRect,
                    progressRect,
                    vizRect,
                    toastRect);
        }

        int coverSize = 36;
        Rect coverRect = new Rect(ix, iy, coverSize, coverSize);
        int rightX = coverRect.right() + 6;
        int rightW = Math.max(40, ix + iw - rightX);
        Rect badgeRect = new Rect(rightX, iy, rightW, 11);
        Rect titleRect = new Rect(rightX, badgeRect.bottom() + 2, rightW, 11);
        Rect artistRect = new Rect(rightX, titleRect.bottom() + 2, rightW, 10);
        int progY = Math.max(coverRect.bottom(), artistRect.bottom()) + 4;
        Rect progressRect = new Rect(ix, progY, iw, 10);
        int vizY = progressRect.bottom() + 4;
        int vizH = Math.max(12, panel.bottom() - pad - vizY);
        Rect vizRect = new Rect(ix, vizY, iw, vizH);

        return new HudLayout(
                screen,
                panel,
                false,
                coverRect,
                badgeRect,
                titleRect,
                artistRect,
                progressRect,
                vizRect,
                toastRect);
    }

    private static Rect toLocalRect(MarketLayoutMath.Rect r) {
        return new Rect(r.x(), r.y(), r.width(), r.height());
    }

    private static Rect toLocalRect(RaidHudLayoutMath.Rect r) {
        return new Rect(r.x(), r.y(), r.width(), r.height());
    }
}

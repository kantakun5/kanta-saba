package dev.fugu.companion.client.raid;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.Locale;

/**
 * Pure Java layout geometry, formatting, and non-neon Minecraft stone/dye palette helpers for the
 * dungeon raid HUD overlay across all GUI scales (1280x720 down to 360x220).
 */
public final class RaidHudLayoutMath {
    public static final int OUTER_MARGIN = 6;
    public static final int RIGHT_PANEL_DEFAULT_W = 136;
    public static final int BANNER_MAX_W = 216;
    public static final int BANNER_PANEL_GAP = 6;

    private RaidHudLayoutMath() {}

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public boolean intersects(Rect other) {
            if (other == null || isEmpty() || other.isEmpty()) {
                return false;
            }
            return x < other.right() && right() > other.x() && y < other.bottom() && bottom() > other.y();
        }

        public boolean containsRect(Rect inner) {
            if (inner == null || inner.isEmpty()) {
                return true;
            }
            return inner.x() >= x
                    && inner.y() >= y
                    && inner.right() <= right()
                    && inner.bottom() <= bottom();
        }
    }

    public record Layout(
            Rect rightPanel,
            Rect header,
            Rect floorRoom,
            Rect minimapWell,
            Rect lootPill,
            Rect threatBar,
            Rect partyBox,
            int partyRows,
            Rect topBanner,
            Rect bossBar,
            Rect extractBar,
            Rect downedBar) {}

    /** Computes worst-case layout (all 4 party rows and all 3 banner slots). */
    public static Layout compute(int screenW, int screenH) {
        return compute(screenW, screenH, RaidHudSnapshot.MAX_PARTY_MEMBERS, true, true, true, true);
    }

    public static Layout compute(int screenW, int screenH, RaidHudSnapshot snap) {
        if (snap == null || !snap.active()) {
            return compute(screenW, screenH, 0, false, false, false, false);
        }
        int partyRows = Math.min(RaidHudSnapshot.MAX_PARTY_MEMBERS, snap.partyMembers().size());
        boolean hasMutator = !snap.mutatorLabel().isBlank();
        boolean hasBoss = snap.bossActive();
        boolean hasExtract = snap.extractState() != RaidHudSnapshot.EXTRACT_NONE;
        boolean hasDowned = snap.downed();
        return compute(screenW, screenH, partyRows, hasMutator, hasBoss, hasExtract, hasDowned);
    }

    public static Layout compute(
            int screenW,
            int screenH,
            int partyRows,
            boolean hasMutator,
            boolean hasBoss,
            boolean hasExtract,
            boolean hasDowned) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(160, screenH);
        boolean compact = sh < 280 || sw < 460;
        int innerPad = compact ? 6 : 8;
        int gap = compact ? 2 : 4;

        int panelW =
                sw >= 560
                        ? RIGHT_PANEL_DEFAULT_W
                        : clamp((int) Math.floor(sw * 0.29), 96, RIGHT_PANEL_DEFAULT_W);
        int panelX = sw - OUTER_MARGIN - panelW;
        int panelY = OUTER_MARGIN;

        int headerH = compact ? 11 : 12;
        int floorH = hasMutator ? (compact ? 18 : 24) : (compact ? 12 : 16);
        int minimapH = compact ? 36 : 58;
        int lootH = compact ? 12 : 14;
        int threatH = compact ? 12 : 14;
        int safePartyRows = Math.max(0, Math.min(RaidHudSnapshot.MAX_PARTY_MEMBERS, partyRows));
        int rowH = compact ? 9 : 10;
        int partyH = safePartyRows == 0 ? 0 : safePartyRows * rowH;

        int contentSum =
                headerH
                        + gap
                        + floorH
                        + gap
                        + minimapH
                        + gap
                        + lootH
                        + gap
                        + threatH
                        + (partyH > 0 ? gap + partyH : 0);
        int desiredPanelH = innerPad * 2 + contentSum;
        int maxPanelH = Math.max(80, sh - OUTER_MARGIN * 2);
        if (desiredPanelH > maxPanelH) {
            int overflow = desiredPanelH - maxPanelH;
            int trimMap = Math.min(overflow, Math.max(0, minimapH - 22));
            minimapH -= trimMap;
            desiredPanelH -= trimMap;
        }
        int panelH = Math.min(maxPanelH, desiredPanelH);
        Rect rightPanel = new Rect(panelX, panelY, panelW, panelH);

        int cx = panelX + innerPad;
        int cw = Math.max(24, panelW - innerPad * 2);
        int cy = panelY + innerPad;

        Rect header = new Rect(cx, cy, cw, headerH);
        cy += headerH + gap;
        Rect floorRoom = new Rect(cx, cy, cw, floorH);
        cy += floorH + gap;
        Rect minimapWell = new Rect(cx, cy, cw, minimapH);
        cy += minimapH + gap;
        Rect lootPill = new Rect(cx, cy, cw, lootH);
        cy += lootH + gap;
        Rect threatBar = new Rect(cx, cy, cw, threatH);
        cy += threatH;
        Rect partyBox =
                partyH > 0
                        ? new Rect(cx, cy + gap, cw, Math.max(1, Math.min(partyH, rightPanel.bottom() - innerPad - (cy + gap))))
                        : new Rect(cx, cy, 0, 0);

        // Top-center status banner: clear of vanilla BossBar at y=12..31 and strictly left of rightPanel.
        int activeSlots = (hasBoss ? 1 : 0) + (hasExtract ? 1 : 0) + (hasDowned ? 1 : 0);
        Rect topBanner;
        Rect bossBar = new Rect(0, 0, 0, 0);
        Rect extractBar = new Rect(0, 0, 0, 0);
        Rect downedBar = new Rect(0, 0, 0, 0);
        if (activeSlots == 0) {
            topBanner = new Rect(sw / 2, OUTER_MARGIN, 0, 0);
        } else {
            int maxCenterHalfW = Math.max(36, (panelX - BANNER_PANEL_GAP) - (sw / 2));
            int bannerW = Math.min(BANNER_MAX_W, Math.max(72, maxCenterHalfW * 2));
            int bannerX = Math.max(OUTER_MARGIN, Math.min(panelX - BANNER_PANEL_GAP - bannerW, (sw - bannerW) / 2));
            int bannerY = sh >= 360 ? 34 : 24;
            int bPad = compact ? 5 : 6;
            int bGap = compact ? 2 : 3;
            int bossH = hasBoss ? (compact ? 17 : 21) : 0;
            int extH = hasExtract ? (compact ? 17 : 21) : 0;
            int dwnH = hasDowned ? (compact ? 15 : 19) : 0;
            int bContentH =
                    bossH
                            + (bossH > 0 && (extH > 0 || dwnH > 0) ? bGap : 0)
                            + extH
                            + (extH > 0 && dwnH > 0 ? bGap : 0)
                            + dwnH;
            int bannerH = Math.min(sh - bannerY - OUTER_MARGIN, bPad * 2 + bContentH);
            topBanner = new Rect(bannerX, bannerY, bannerW, bannerH);

            int bx = bannerX + bPad;
            int bw = Math.max(20, bannerW - bPad * 2);
            int by = bannerY + bPad;
            if (hasBoss) {
                bossBar = new Rect(bx, by, bw, bossH);
                by += bossH + bGap;
            }
            if (hasExtract) {
                extractBar = new Rect(bx, by, bw, extH);
                by += extH + bGap;
            }
            if (hasDowned) {
                downedBar = new Rect(bx, by, bw, dwnH);
            }
        }

        return new Layout(
                rightPanel,
                header,
                floorRoom,
                minimapWell,
                lootPill,
                threatBar,
                partyBox,
                safePartyRows,
                topBanner,
                bossBar,
                extractBar,
                downedBar);
    }

    /**
     * Computes the right tactical panel layout rebased to local {@code (0, 0)} origin for
     * scaled/positioned rendering through {@code CombatHudLayout.computeRect}.
     */
    public static Layout computeRightPanelLocal(int screenW, int screenH, RaidHudSnapshot snap) {
        return rebaseRightPanel(compute(screenW, screenH, snap), 0, 0);
    }

    /**
     * Computes the top status banner layout rebased to local {@code (0, 0)} origin for
     * scaled/positioned rendering through {@code CombatHudLayout.computeRect}.
     */
    public static Layout computeTopBannerLocal(int screenW, int screenH, RaidHudSnapshot snap) {
        return rebaseTopBanner(compute(screenW, screenH, snap), 0, 0);
    }

    /**
     * Shifts {@code rightPanel} and all of its child regions ({@code header}, {@code floorRoom},
     * {@code minimapWell}, {@code lootPill}, {@code threatBar}, {@code partyBox}) so that
     * {@code rightPanel} begins at {@code (targetX, targetY)}.
     */
    public static Layout rebaseRightPanel(Layout base, int targetX, int targetY) {
        if (base == null) {
            return emptyLayout();
        }
        if (base.rightPanel().isEmpty()) {
            return base;
        }
        int dx = targetX - base.rightPanel().x();
        int dy = targetY - base.rightPanel().y();
        return new Layout(
                shiftRect(base.rightPanel(), dx, dy),
                shiftRect(base.header(), dx, dy),
                shiftRect(base.floorRoom(), dx, dy),
                shiftRect(base.minimapWell(), dx, dy),
                shiftRect(base.lootPill(), dx, dy),
                shiftRect(base.threatBar(), dx, dy),
                shiftRect(base.partyBox(), dx, dy),
                base.partyRows(),
                base.topBanner(),
                base.bossBar(),
                base.extractBar(),
                base.downedBar());
    }

    /**
     * Shifts {@code topBanner} and all of its child regions ({@code bossBar}, {@code extractBar},
     * {@code downedBar}) so that {@code topBanner} begins at {@code (targetX, targetY)}.
     */
    public static Layout rebaseTopBanner(Layout base, int targetX, int targetY) {
        if (base == null) {
            return emptyLayout();
        }
        if (base.topBanner().isEmpty()) {
            return base;
        }
        int dx = targetX - base.topBanner().x();
        int dy = targetY - base.topBanner().y();
        return new Layout(
                base.rightPanel(),
                base.header(),
                base.floorRoom(),
                base.minimapWell(),
                base.lootPill(),
                base.threatBar(),
                base.partyBox(),
                base.partyRows(),
                shiftRect(base.topBanner(), dx, dy),
                shiftRect(base.bossBar(), dx, dy),
                shiftRect(base.extractBar(), dx, dy),
                shiftRect(base.downedBar(), dx, dy));
    }

    private static Rect shiftRect(Rect rect, int dx, int dy) {
        if (rect == null || rect.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        return new Rect(rect.x() + dx, rect.y() + dy, rect.width(), rect.height());
    }

    private static Layout emptyLayout() {
        Rect zero = new Rect(0, 0, 0, 0);
        return new Layout(zero, zero, zero, zero, zero, zero, zero, 0, zero, zero, zero, zero);
    }

    public static String formatClock(int remainingSec) {
        int safe = Math.max(0, remainingSec);
        int mins = safe / 60;
        int secs = safe % 60;
        return String.format(Locale.ROOT, "%02d:%02d", mins, secs);
    }

    public static String formatYen(long coins) {
        long abs = Math.abs(coins);
        String prefix = coins < 0L ? "-¥" : "¥";
        if (coins == Long.MIN_VALUE) {
            return "-¥9,223,372,036,854,775,808";
        }
        return prefix + String.format(Locale.ROOT, "%,d", abs);
    }

    /** Returns Minecraft-native muted stone/dye ARGB color for a raid map cell (non-neon). */
    public static int cellColor(int cellType, boolean visited) {
        if (cellType == RaidHudSnapshot.CELL_UNVISITED || !visited) {
            return 0xFF666666;
        }
        return switch (cellType) {
            case RaidHudSnapshot.CELL_ENTRANCE -> 0xFF4E7A38;
            case RaidHudSnapshot.CELL_CORRIDOR -> 0xFFB8B4AA;
            case RaidHudSnapshot.CELL_JUNCTION -> 0xFFD2C7AE;
            case RaidHudSnapshot.CELL_LOOT -> 0xFFB88A30;
            case RaidHudSnapshot.CELL_ELEVATOR -> 0xFF3E618C;
            case RaidHudSnapshot.CELL_SECONDARY_EXIT -> 0xFF247870;
            case RaidHudSnapshot.CELL_EXIT -> McUiPalette.BAR_GOOD;
            case RaidHudSnapshot.CELL_BOSS_ARENA -> 0xFF8C2D38;
            case RaidHudSnapshot.CELL_VAULT_LOCKED -> 0xFF9E4B1E;
            case RaidHudSnapshot.CELL_ALTAR -> 0xFF6E4494;
            default -> 0xFF8B8B8B;
        };
    }

    public static int threatBarColor(int threatPercent) {
        if (threatPercent >= 75) {
            return McUiPalette.BAR_LOW;
        }
        if (threatPercent >= 40) {
            return McUiPalette.BAR_MID;
        }
        return McUiPalette.BAR_GOOD;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}

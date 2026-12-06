package dev.fugu.companion.client.pet;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java layout geometry and WCAG-verified {@link McUiPalette} helpers for the Plan C
 * {@code 442x256} 2-container stone {@code PetTerminalScreen} and the top-left compact
 * {@code PetStatusHudOverlay}.
 */
public final class PetLayoutMath {
    public static final int MAX_PANEL_WIDTH = 442;
    public static final int MAX_PANEL_HEIGHT = 256;
    public static final int TAB_STRIP_HEIGHT = 18;
    public static final int PANEL_GAP = 4;
    public static final int INNER_PAD = 6;
    public static final int LEFT_WIDTH_DEFAULT = 134;
    public static final int RIGHT_WIDTH_DEFAULT = 304;

    public static final int TAB_COUNT = 4;
    public static final int GEAR_SLOT_COUNT = 4;
    public static final int BEHAVIOR_COUNT = 4;
    public static final int DEFAULT_LEFT_VISIBLE_SLOTS = 7;
    public static final int SCROLL_HINT_RESERVED_HEIGHT = 9;

    public static final int HUD_ORIGIN_X = 6;
    public static final int HUD_ORIGIN_Y = 8;
    public static final int HUD_WIDTH = 136;
    public static final int HUD_CARD_HEIGHT = 30;
    public static final int HUD_CARD_GAP = 3;
    public static final int HUD_CHAT_CLEARANCE = 64;

    private static final String[] TAB_IDS = {
        PetSnapshot.TAB_OVERVIEW,
        PetSnapshot.TAB_GEAR,
        PetSnapshot.TAB_SKILL,
        PetSnapshot.TAB_SOUL
    };
    private static final String[] TAB_LABELS = {"概要", "装備", "スキル", "魂"};

    private PetLayoutMath() {}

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

        public boolean contains(double mx, double my) {
            return !isEmpty() && mx >= x && mx < right() && my >= y && my < bottom();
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
            Rect panel,
            Rect leftPane,
            Rect leftHeader,
            Rect petListWell,
            Rect leftFooter,
            Rect shardPill,
            Rect hudToggleButton,
            Rect rightPane,
            Rect tabBar,
            Rect rightHeader,
            Rect contentWell,
            Rect actionBar,
            Rect noticeBar) {

        public Rect tabRect(int index) {
            int safeIdx = Math.max(0, Math.min(TAB_COUNT - 1, index));
            int gap = 2;
            int tabW = (tabBar.width() - gap * (TAB_COUNT - 1)) / TAB_COUNT;
            int tx = tabBar.x() + safeIdx * (tabW + gap);
            int w = safeIdx == TAB_COUNT - 1 ? (tabBar.right() - tx) : tabW;
            return new Rect(tx, tabBar.y(), Math.max(20, w), tabBar.height());
        }

        public Rect petRowRect(int index, int visibleCount) {
            return PetLayoutMath.petRowRect(this, index, visibleCount, false);
        }

        public Rect petRowRect(int index, int visibleCount, boolean hasScrollHint) {
            return PetLayoutMath.petRowRect(this, index, visibleCount, hasScrollHint);
        }

        public Rect petScrollHintRect() {
            return PetLayoutMath.petScrollHintRect(this);
        }

        public Rect actionButtonRect(int index, int count) {
            int safeCount = Math.max(1, count);
            int safeIdx = Math.max(0, Math.min(safeCount - 1, index));
            int gap = 3;
            int btnW = Math.max(16, (actionBar.width() - gap * (safeCount - 1)) / safeCount);
            int bx = actionBar.x() + safeIdx * (btnW + gap);
            int w = safeIdx == safeCount - 1 ? Math.max(16, actionBar.right() - bx) : btnW;
            return new Rect(bx, actionBar.y(), w, actionBar.height());
        }

        public List<Rect> actionButtonRects(int[] preferredWidths) {
            if (preferredWidths == null || preferredWidths.length == 0) {
                return List.of();
            }
            int count = preferredWidths.length;
            int gap = count >= 6 ? 2 : 3;
            int avail = Math.max(16 * count, actionBar.width() - gap * (count - 1));
            int sum = 0;
            int[] widths = new int[count];
            for (int i = 0; i < count; i++) {
                widths[i] = Math.max(16, preferredWidths[i]);
                sum += widths[i];
            }
            if (sum < avail) {
                int extra = avail - sum;
                int per = extra / count;
                int rem = extra % count;
                for (int i = 0; i < count; i++) {
                    widths[i] += per + (i < rem ? 1 : 0);
                }
            } else if (sum > avail) {
                for (int i = 0; i < count; i++) {
                    widths[i] = Math.max(16, avail * widths[i] / sum);
                }
            }
            List<Rect> rects = new ArrayList<>(count);
            int bx = actionBar.x();
            for (int i = 0; i < count; i++) {
                int w = i == count - 1 ? Math.max(16, actionBar.right() - bx) : widths[i];
                rects.add(new Rect(bx, actionBar.y(), w, actionBar.height()));
                bx += w + gap;
            }
            return List.copyOf(rects);
        }

        public Rect gearSlotRect(int index) {
            return PetLayoutMath.gearSlotRect(this, index);
        }

        public Rect gearSummaryRect() {
            return PetLayoutMath.gearSummaryRect(this);
        }

        public Rect behaviorButtonRect(int index) {
            int safeIdx = Math.max(0, Math.min(BEHAVIOR_COUNT - 1, index));
            int pad = 4;
            int gap = 3;
            int innerW = Math.max(48, contentWell.width() - pad * 2);
            int btnW = Math.max(16, (innerW - gap * (BEHAVIOR_COUNT - 1)) / BEHAVIOR_COUNT);
            int x = contentWell.x() + pad + safeIdx * (btnW + gap);
            int w =
                    safeIdx == BEHAVIOR_COUNT - 1
                            ? Math.max(16, contentWell.x() + pad + innerW - x)
                            : btnW;
            int h = 16;
            int y = Math.max(contentWell.y() + pad, contentWell.bottom() - pad - h);
            return new Rect(x, y, w, h);
        }
    }

    public static Layout compute(int screenW, int screenH) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(180, screenH);
        int outerPadX = sw >= 560 ? 16 : 6;
        int outerPadY = sh >= 320 ? 12 : 6;
        int tabH = sh >= 280 ? TAB_STRIP_HEIGHT : 15;

        int panelW = Math.min(MAX_PANEL_WIDTH, Math.max(220, sw - outerPadX * 2));
        int availPanelH = Math.max(150, sh - outerPadY * 2 - tabH);
        int panelH = Math.min(MAX_PANEL_HEIGHT, availPanelH);
        int panelX = (sw - panelW) / 2;
        int groupTop = Math.max(outerPadY, (sh - (panelH + tabH)) / 2);
        int panelY = Math.max(outerPadY + tabH, groupTop + tabH);
        if (panelY + panelH > sh - outerPadY) {
            panelY = Math.max(outerPadY + tabH, sh - outerPadY - panelH);
        }

        Rect panel = new Rect(panelX, panelY, panelW, panelH);
        int leftW =
                panelW >= MAX_PANEL_WIDTH
                        ? LEFT_WIDTH_DEFAULT
                        : Math.min(LEFT_WIDTH_DEFAULT, Math.max(96, panelW * LEFT_WIDTH_DEFAULT / MAX_PANEL_WIDTH));
        int rightW = Math.max(100, panelW - leftW - PANEL_GAP);

        Rect leftPane = new Rect(panelX, panelY, leftW, panelH);
        Rect rightPane = new Rect(panelX + leftW + PANEL_GAP, panelY, rightW, panelH);
        Rect tabBar =
                new Rect(
                        rightPane.x() + 4,
                        rightPane.y() - tabH,
                        Math.max(88, rightPane.width() - 8),
                        tabH);

        // Left pane internal layout: header + pet list well + shard/HUD footer
        int lx = leftPane.x() + INNER_PAD;
        int lw = Math.max(40, leftPane.width() - INNER_PAD * 2);
        Rect leftHeader = new Rect(lx, leftPane.y() + INNER_PAD, lw, 18);
        Rect leftFooter = new Rect(lx, leftPane.bottom() - INNER_PAD - 20, lw, 20);
        int shardW = Math.max(20, (lw - 2) / 2);
        Rect shardPill = new Rect(leftFooter.x(), leftFooter.y(), shardW, leftFooter.height());
        Rect hudToggleButton =
                new Rect(
                        shardPill.right() + 2,
                        leftFooter.y(),
                        Math.max(20, leftFooter.right() - (shardPill.right() + 2)),
                        leftFooter.height());
        int petListY = leftHeader.bottom() + 3;
        int petListH = Math.max(40, leftFooter.y() - 3 - petListY);
        Rect petListWell = new Rect(lx, petListY, lw, petListH);

        // Right pane internal layout: header + content well + action bar + notice bar
        int rx = rightPane.x() + INNER_PAD;
        int rw = Math.max(60, rightPane.width() - INNER_PAD * 2);
        Rect rightHeader = new Rect(rx, rightPane.y() + INNER_PAD, rw, 20);
        Rect noticeBar = new Rect(rx, rightPane.bottom() - INNER_PAD - 13, rw, 13);
        Rect actionBar = new Rect(rx, noticeBar.y() - 3 - 20, rw, 20);
        int contentY = rightHeader.bottom() + 3;
        int contentH = Math.max(40, actionBar.y() - 3 - contentY);
        Rect contentWell = new Rect(rx, contentY, rw, contentH);

        return new Layout(
                panel,
                leftPane,
                leftHeader,
                petListWell,
                leftFooter,
                shardPill,
                hudToggleButton,
                rightPane,
                tabBar,
                rightHeader,
                contentWell,
                actionBar,
                noticeBar);
    }

    public static Rect petRowRect(Layout layout, int visibleIdx) {
        return petRowRect(layout, visibleIdx, DEFAULT_LEFT_VISIBLE_SLOTS, false);
    }

    public static Rect petRowRect(Layout layout, int visibleIdx, boolean hasScrollHint) {
        return petRowRect(layout, visibleIdx, DEFAULT_LEFT_VISIBLE_SLOTS, hasScrollHint);
    }

    public static Rect petRowRect(
            Layout layout, int visibleIdx, int visibleCount, boolean hasScrollHint) {
        Rect well = layout.petListWell();
        int count = Math.max(1, visibleCount);
        int safeIdx = Math.max(0, visibleIdx);
        int gap = count <= 6 ? 2 : 1;
        int reservedBottom = hasScrollHint ? SCROLL_HINT_RESERVED_HEIGHT : 0;
        int innerH = Math.max(18, well.height() - 4 - reservedBottom);
        int rowH = Math.max(14, (innerH - gap * Math.max(0, count - 1)) / count);
        int y = well.y() + 2 + safeIdx * (rowH + gap);
        return new Rect(well.x() + 2, y, Math.max(20, well.width() - 4), rowH);
    }

    public static Rect petScrollHintRect(Layout layout) {
        Rect well = layout.petListWell();
        int h = Math.min(SCROLL_HINT_RESERVED_HEIGHT, Math.max(1, well.height() - 2));
        return new Rect(
                well.x() + 2,
                well.bottom() - h,
                Math.max(20, well.width() - 4),
                h);
    }

    public static Rect gearSlotRect(Layout layout, int slotIdx) {
        Rect cw = layout.contentWell();
        int safeIdx = Math.max(0, Math.min(GEAR_SLOT_COUNT - 1, slotIdx));
        int pad = 4;
        int gap = 4;
        int innerW = Math.max(48, cw.width() - pad * 2);
        int innerH = Math.max(40, cw.height() - pad * 2);
        int summaryH = Math.min(76, Math.max(46, (innerH - gap) / 2));
        int cellW = Math.max(24, (innerW - gap) / 2);
        int cellH = Math.max(18, Math.min(42, (innerH - summaryH - 2 * gap) / 2));
        int col = safeIdx % 2;
        int row = safeIdx / 2;
        int x = cw.x() + pad + col * (cellW + gap);
        int y = cw.y() + pad + row * (cellH + gap);
        return new Rect(x, y, cellW, cellH);
    }

    public static Rect gearSummaryRect(Layout layout) {
        Rect cw = layout.contentWell();
        int pad = 4;
        int gap = 4;
        int innerW = Math.max(48, cw.width() - pad * 2);
        int innerH = Math.max(40, cw.height() - pad * 2);
        int summaryH = Math.min(76, Math.max(46, (innerH - gap) / 2));
        Rect bottomLeftSlot = gearSlotRect(layout, 2);
        int y = bottomLeftSlot.bottom() + gap;
        int maxBottom = cw.bottom() - pad;
        int h = Math.max(20, Math.min(summaryH, maxBottom - y));
        return new Rect(cw.x() + pad, y, innerW, h);
    }

    public static List<Rect> computeHudRects(int sw, int sh, int count) {
        int safeCount = Math.max(0, Math.min(PetHudSnapshot.MAX_ENTRIES, count));
        if (safeCount == 0 || sw <= 0 || sh <= 0) {
            return List.of();
        }
        int maxHalfLeft = Math.max(60, sw / 2 - HUD_ORIGIN_X - 4);
        int cardW = Math.min(HUD_WIDTH, Math.min(maxHalfLeft, Math.max(60, sw - HUD_ORIGIN_X * 2)));
        int maxBottom = Math.max(HUD_ORIGIN_Y + HUD_CARD_HEIGHT, sh - HUD_CHAT_CLEARANCE);
        List<Rect> rects = new ArrayList<>(safeCount);
        for (int i = 0; i < safeCount; i++) {
            int y = HUD_ORIGIN_Y + i * (HUD_CARD_HEIGHT + HUD_CARD_GAP);
            if (y + HUD_CARD_HEIGHT > maxBottom) {
                break;
            }
            rects.add(new Rect(HUD_ORIGIN_X, y, cardW, HUD_CARD_HEIGHT));
        }
        return List.copyOf(rects);
    }

    /**
     * Computes unscaled {@code [width, height]} of the stacked companion pet mini HUD for
     * HUD layout editors (such as {@code /menu} HUD customization and {@code CombatHudLayoutScreen}).
     */
    public static int[] computeHudBaseSize(int sw, int sh, int count) {
        int safeCount = Math.max(0, Math.min(PetHudSnapshot.MAX_ENTRIES, count));
        if (safeCount == 0 || sw <= 0 || sh <= 0) {
            return new int[] {0, 0};
        }
        int maxHalfLeft = Math.max(60, sw / 2 - HUD_ORIGIN_X - 4);
        int cardW = Math.min(HUD_WIDTH, Math.min(maxHalfLeft, Math.max(60, sw - HUD_ORIGIN_X * 2)));
        int totalH = safeCount * HUD_CARD_HEIGHT + (safeCount - 1) * HUD_CARD_GAP;
        return new int[] {cardW, totalH};
    }

    public static String tabId(int index) {
        int safeIdx = Math.max(0, Math.min(TAB_COUNT - 1, index));
        return TAB_IDS[safeIdx];
    }

    public static String tabLabel(int index) {
        int safeIdx = Math.max(0, Math.min(TAB_COUNT - 1, index));
        return TAB_LABELS[safeIdx];
    }

    /** Color for status text rendered on dark pill surfaces ({@link McUiPalette#MICRO_TAG_BG}). */
    public static int statusBadgeColor(String status) {
        if (status == null || status.isBlank()) {
            return McUiPalette.DARK_TEXT_MUTED;
        }
        return switch (status.trim().toUpperCase(Locale.ROOT)) {
            case PetSnapshot.STATUS_FOLLOWING -> McUiPalette.DARK_GREEN;
            case PetSnapshot.STATUS_SITTING -> McUiPalette.DARK_YELLOW;
            case PetSnapshot.STATUS_CARRIED -> McUiPalette.DARK_AQUA;
            case PetSnapshot.STATUS_BACKPACK -> McUiPalette.DARK_GOLD;
            case PetSnapshot.STATUS_SOUL -> McUiPalette.DARK_CORAL_RED;
            default -> McUiPalette.DARK_TEXT_MUTED;
        };
    }

    /** Color for status text rendered on light stone/parchment surfaces. */
    public static int statusTextColorOnLight(String status) {
        if (status == null || status.isBlank()) {
            return McUiPalette.INK_PRIMARY;
        }
        return switch (status.trim().toUpperCase(Locale.ROOT)) {
            case PetSnapshot.STATUS_FOLLOWING -> McUiPalette.INK_GREEN;
            case PetSnapshot.STATUS_SITTING -> McUiPalette.INK_AMBER;
            case PetSnapshot.STATUS_CARRIED, PetSnapshot.STATUS_BACKPACK -> McUiPalette.INK_BLUE;
            case PetSnapshot.STATUS_SOUL -> McUiPalette.INK_RED;
            default -> McUiPalette.INK_PRIMARY;
        };
    }

    /** Color for behavior text rendered on dark pill surfaces ({@link McUiPalette#MICRO_TAG_BG}). */
    public static int behaviorBadgeColor(String behavior) {
        if (behavior == null || behavior.isBlank()) {
            return McUiPalette.DARK_TEXT_MUTED;
        }
        return switch (behavior.trim().toUpperCase(Locale.ROOT)) {
            case PetSnapshot.BEHAVIOR_AGGRESSIVE -> McUiPalette.DARK_CORAL_RED;
            case PetSnapshot.BEHAVIOR_DEFENSIVE -> McUiPalette.DARK_AQUA;
            case PetSnapshot.BEHAVIOR_PASSIVE -> McUiPalette.DARK_GREEN;
            case PetSnapshot.BEHAVIOR_STAY -> McUiPalette.DARK_GOLD;
            default -> McUiPalette.DARK_TEXT_MUTED;
        };
    }

    /** Color for behavior text rendered on light stone/parchment surfaces. */
    public static int behaviorTextColorOnLight(String behavior) {
        if (behavior == null || behavior.isBlank()) {
            return McUiPalette.INK_PRIMARY;
        }
        return switch (behavior.trim().toUpperCase(Locale.ROOT)) {
            case PetSnapshot.BEHAVIOR_AGGRESSIVE -> McUiPalette.INK_RED;
            case PetSnapshot.BEHAVIOR_DEFENSIVE -> McUiPalette.INK_BLUE;
            case PetSnapshot.BEHAVIOR_PASSIVE -> McUiPalette.INK_GREEN;
            case PetSnapshot.BEHAVIOR_STAY -> McUiPalette.INK_AMBER;
            default -> McUiPalette.INK_PRIMARY;
        };
    }

    public static int hpBarColor(double hp, double maxHp) {
        if (!Double.isFinite(hp) || !Double.isFinite(maxHp) || maxHp <= 0.0 || hp <= 0.0) {
            return McUiPalette.BAR_LOW;
        }
        double ratio = hp / maxHp;
        if (ratio >= 0.6) {
            return McUiPalette.BAR_GOOD;
        }
        if (ratio >= 0.3) {
            return McUiPalette.BAR_MID;
        }
        return McUiPalette.BAR_LOW;
    }

    public static String formatHp(double hp, double maxHp) {
        double safeHp = Double.isFinite(hp) && hp > 0.0 ? hp : 0.0;
        double safeMax = Double.isFinite(maxHp) && maxHp > 0.0 ? maxHp : 0.0;
        if (Math.abs(safeHp - Math.rint(safeHp)) < 0.05 && Math.abs(safeMax - Math.rint(safeMax)) < 0.05) {
            return String.format(Locale.ROOT, "%d/%d", Math.round(safeHp), Math.round(safeMax));
        }
        return String.format(Locale.ROOT, "%.1f/%.1f", safeHp, safeMax);
    }
}

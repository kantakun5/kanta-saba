package dev.fugu.companion.client.life;

import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;

/**
 * Pure subdivision of an anchored HUD box (from {@code CombatHudLayout.computeRect} for
 * {@code HudPart.LIFE_HUD}) into the life-HUD elements: main badge, XP bar, two skill slots,
 * pinned/sonar line, and the floating-gain area above the box.
 */
public final class LifeHudLayoutMath {
    private LifeHudLayoutMath() {}

    public record HudRects(
            Rect box,
            Rect mainBadge,
            Rect xpBar,
            Rect skillSlot1,
            Rect skillSlot2,
            Rect pinnedLine,
            Rect floatArea) {}

    /**
     * Subdivides {@code box}; every non-empty sub-rect stays inside {@code box} (the float area
     * sits above it). Sub-rects that do not fit a tiny box (e.g. the second slot or the pinned
     * line) are returned as the empty rect {@code (0,0,0,0)} instead of overflowing the box.
     */
    public static HudRects subdivide(Rect box) {
        if (box == null || box.isEmpty()) {
            Rect zero = new Rect(0, 0, 0, 0);
            return new HudRects(zero, zero, zero, zero, zero, zero, zero);
        }
        Rect safe = box;
        int x = safe.x();
        int y = safe.y();
        int w = safe.width();
        int h = safe.height();

        int badgeW = Math.max(1, Math.min(64, w * 34 / 100));
        int topH = Math.max(1, h / 2);
        Rect mainBadge = new Rect(x, y, badgeW, Math.max(1, topH - 2));
        Rect xpBar =
                new Rect(
                        x,
                        y + Math.max(0, topH - 4),
                        badgeW,
                        Math.max(1, Math.min(3, h)));

        int slotsX = x + badgeW + 2;
        int slotsW = Math.max(1, x + w - slotsX);
        int slotW = Math.max(1, (slotsW - 2) / 2);
        int slotH = Math.max(1, topH - 2);
        Rect skillSlot1 = new Rect(slotsX, y, slotW, slotH);
        Rect skillSlot2 = new Rect(slotsX + slotW + 2, y, Math.max(1, slotsX + slotsW - (slotsX + slotW + 2)), slotH);

        int lineY = y + topH + 1;
        Rect pinnedLine =
                new Rect(x, lineY, w, Math.max(1, y + h - lineY));
        Rect floatArea = new Rect(x, Math.max(0, y - 18), w, Math.max(1, Math.min(16, y)));

        return new HudRects(
                safe,
                insideOrEmpty(safe, mainBadge),
                insideOrEmpty(safe, xpBar),
                insideOrEmpty(safe, skillSlot1),
                insideOrEmpty(safe, skillSlot2),
                insideOrEmpty(safe, pinnedLine),
                floatArea);
    }

    /** Returns {@code rect} when fully inside {@code box}, otherwise the empty rect. */
    private static Rect insideOrEmpty(Rect box, Rect rect) {
        return box.containsRect(rect) ? rect : new Rect(0, 0, 0, 0);
    }

    public static Rect xpFillRect(Rect xpBar, double fraction) {
        if (xpBar == null || xpBar.isEmpty()) {
            return new Rect(0, 0, 0, 0);
        }
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        int fillW = (int) Math.round(xpBar.width() * clamped);
        return new Rect(xpBar.x(), xpBar.y(), Math.max(0, fillW), xpBar.height());
    }
}

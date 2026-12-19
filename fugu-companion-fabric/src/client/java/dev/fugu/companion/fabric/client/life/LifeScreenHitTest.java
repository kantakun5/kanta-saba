package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure hit-testing for {@link FuguLifeScreen} click boxes (no Minecraft types, so unit
 * tests can pin the priority rules).
 *
 * <p>A roster row contains both its crown/main badge and its direct-command button. The
 * badge and button are interactive children of the row: they must win over the row
 * handler even though the row also contains the point. {@link #PRIORITY_INTERACTIVE}
 * children therefore outrank {@link #PRIORITY_ROW} rows regardless of registration
 * order; equal priorities fall back to last-registered-wins (reverse scan), matching
 * the previous overlay behaviour for non-overlapping boxes.
 */
public final class LifeScreenHitTest {
    public static final int PRIORITY_ROW = 0;
    public static final int PRIORITY_INTERACTIVE = 10;

    private LifeScreenHitTest() {}

    /** One clickable rect with its priority and a stable id for tests/debugging. */
    public record Entry(Rect rect, int priority, String id) {}

    /** Index of the winning entry containing the point, or {@code -1}. */
    public static int pickIndex(List<Entry> entries, double mouseX, double mouseY) {
        if (entries == null || entries.isEmpty()) {
            return -1;
        }
        int best = -1;
        int bestPriority = Integer.MIN_VALUE;
        for (int i = 0; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry == null || entry.rect() == null || !entry.rect().contains(mouseX, mouseY)) {
                continue;
            }
            if (entry.priority() >= bestPriority) {
                bestPriority = entry.priority();
                best = i;
            }
        }
        return best;
    }

    /** Winning entry containing the point, or {@code null}. */
    public static Entry pick(List<Entry> entries, double mouseX, double mouseY) {
        int index = pickIndex(entries, mouseX, mouseY);
        return index < 0 ? null : entries.get(index);
    }

    /**
     * Roster click entries in registration order (row first, then badge and direct
     * button). Priorities guarantee badge/button win over the enclosing row.
     */
    public static List<Entry> rosterEntries(Rect row, Rect badge, Rect directButton) {
        List<Entry> out = new ArrayList<>(3);
        if (row != null && !row.isEmpty()) {
            out.add(new Entry(row, PRIORITY_ROW, "row"));
        }
        if (badge != null && !badge.isEmpty()) {
            out.add(new Entry(badge, PRIORITY_INTERACTIVE, "badge"));
        }
        if (directButton != null && !directButton.isEmpty()) {
            out.add(new Entry(directButton, PRIORITY_INTERACTIVE, "direct"));
        }
        return List.copyOf(out);
    }
}

package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import java.util.ArrayList;
import java.util.List;

/** Pure toolbar/helper placement for {@link CombatHudLayoutScreen} (no Minecraft types). */
public final class HudToolbarPlacement {
    private static final int HELPER_HEIGHT = 11;
    private static final int HELPER_GAP = 2;

    private record Candidate(int y, boolean bottom) {}

    /** Toolbar Y and helper-strip Y; {@code helperY < 0} means the helper is omitted. */
    public record Placement(int toolbarY, int helperY) {}

    private HudToolbarPlacement() {}

    /** Shared centering formula used by the editor's {@code init()}. */
    public static int toolbarX(int width, int toolbarW) {
        return Math.max(4, (width - toolbarW) / 2);
    }

    /**
     * Resolves the toolbar Y in candidate order: top (unless forced to the bottom), then bottom
     * margins 16/8/4. The first in-screen candidate that does not intersect the frame-expanded
     * preview wins; if every candidate intersects, the smallest intersection area wins (bottom
     * candidates win ties, earlier candidates win within the same group). The helper strip sits
     * below the toolbar when its centered rect ({@code helperWidth} wide) fits on screen and
     * clears the frame-expanded preview, else above it under the same conditions, else it is
     * omitted ({@code helperWidth <= 0} means unmeasured and always omits the helper).
     */
    public static Placement resolve(
            int width,
            int height,
            int toolbarW,
            int toolbarH,
            int topY,
            boolean forceBottom,
            ScreenRect previewRect,
            int framePad,
            int helperWidth) {
        int toolbarX = toolbarX(width, toolbarW);
        List<Candidate> candidates = new ArrayList<>();
        if (!forceBottom) {
            addCandidate(candidates, topY, false, height, toolbarH);
        }
        addCandidate(candidates, height - toolbarH - 16, true, height, toolbarH);
        addCandidate(candidates, height - toolbarH - 8, true, height, toolbarH);
        addCandidate(candidates, height - toolbarH - 4, true, height, toolbarH);

        int chosenY;
        if (candidates.isEmpty()) {
            int maxY = Math.max(0, height - toolbarH);
            chosenY = forceBottom ? maxY : Math.max(0, Math.min(topY, maxY));
        } else {
            chosenY = -1;
            for (Candidate candidate : candidates) {
                if (intersectionArea(toolbarX, candidate.y(), toolbarW, toolbarH, previewRect, framePad)
                        == 0) {
                    chosenY = candidate.y();
                    break;
                }
            }
            if (chosenY < 0) {
                long bestArea = Long.MAX_VALUE;
                boolean bestBottom = false;
                for (Candidate candidate : candidates) {
                    long area =
                            intersectionArea(
                                    toolbarX, candidate.y(), toolbarW, toolbarH, previewRect, framePad);
                    if (area < bestArea
                            || (area == bestArea && candidate.bottom() && !bestBottom)) {
                        bestArea = area;
                        bestBottom = candidate.bottom();
                        chosenY = candidate.y();
                    }
                }
            }
        }
        return new Placement(
                chosenY,
                resolveHelperY(width, height, toolbarH, chosenY, previewRect, framePad, helperWidth));
    }

    private static void addCandidate(
            List<Candidate> candidates, int y, boolean bottom, int height, int toolbarH) {
        if (y < 0 || y > height - toolbarH) {
            return;
        }
        for (Candidate existing : candidates) {
            if (existing.y() == y) {
                return;
            }
        }
        candidates.add(new Candidate(y, bottom));
    }

    private static long intersectionArea(
            int toolbarX, int y, int toolbarW, int toolbarH, ScreenRect previewRect, int framePad) {
        if (previewRect == null || previewRect.width() <= 0 || previewRect.height() <= 0) {
            return 0;
        }
        int overlapW =
                Math.min(toolbarX + toolbarW, previewRect.x() + previewRect.width() + framePad)
                        - Math.max(toolbarX, previewRect.x() - framePad);
        int overlapH =
                Math.min(y + toolbarH, previewRect.y() + previewRect.height() + framePad)
                        - Math.max(y, previewRect.y() - framePad);
        if (overlapW <= 0 || overlapH <= 0) {
            return 0;
        }
        return (long) overlapW * overlapH;
    }

    private static int resolveHelperY(
            int width,
            int height,
            int toolbarH,
            int toolbarY,
            ScreenRect previewRect,
            int framePad,
            int helperWidth) {
        if (helperWidth <= 0 || helperWidth > width) {
            return -1;
        }
        int belowY = toolbarY + toolbarH + HELPER_GAP;
        if (belowY + HELPER_HEIGHT <= height - HELPER_GAP
                && !helperOverlapsPreview(width, helperWidth, belowY, previewRect, framePad)) {
            return belowY;
        }
        int aboveY = toolbarY - HELPER_HEIGHT - HELPER_GAP;
        if (aboveY >= 2
                && !helperOverlapsPreview(width, helperWidth, aboveY, previewRect, framePad)) {
            return aboveY;
        }
        return -1;
    }

    /** Centered helper rect {@code ((width-helperWidth)/2, helperY, helperWidth, 11)}. */
    private static boolean helperOverlapsPreview(
            int width, int helperWidth, int helperY, ScreenRect previewRect, int framePad) {
        if (previewRect == null || previewRect.width() <= 0 || previewRect.height() <= 0) {
            return false;
        }
        int helperX = (width - helperWidth) / 2;
        int overlapW =
                Math.min(helperX + helperWidth, previewRect.x() + previewRect.width() + framePad)
                        - Math.max(helperX, previewRect.x() - framePad);
        int overlapH =
                Math.min(helperY + HELPER_HEIGHT, previewRect.y() + previewRect.height() + framePad)
                        - Math.max(helperY, previewRect.y() - framePad);
        return overlapW > 0 && overlapH > 0;
    }
}

package dev.fugu.companion.client.hud;

import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.onboarding.OnboardingLayoutMath;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java frame-level HUD overlap solver (B-297 Wave 2). Deterministically derives every
 * live HUD's effective rect from one {@link SolverInput} so registration order does not matter.
 * Saved configs and defaults are never mutated; suppression/shifting is per-frame only.
 */
public final class HudOverlapSolver {
    public static final int STACK_GAP_PX = 4;
    public static final CombatHudLayout.ScreenRect EMPTY_RECT = new CombatHudLayout.ScreenRect(0, 0, 0, 0);

    private HudOverlapSolver() {}

    public record SolverInput(int screenW, int screenH, int updateNoticeWidth, int vanillaBossBarCount, int perfLineWidth, boolean mapNavActive, CombatHudLayout.ScreenRect mapNavDesired, boolean ashvaldActive, CombatHudLayout.ScreenRect ashvaldBasePlateRect, boolean raidActive, CombatHudLayout.ScreenRect raidHudDesired, boolean raidBannerActive, CombatHudLayout.ScreenRect raidBannerDesired, boolean minimapConfiguredVisible, CombatHudLayout.ScreenRect minimapDesired, boolean targetActive, boolean targetBoss, String targetName, CombatHudLayout.ScreenRect targetDesired, boolean dummyActive, CombatHudLayout.ScreenRect dummyDesired, int marketToastCount, boolean petPettingActive) {}

    public record SolvedHudLayout(CombatHudLayout.ScreenRect updateNoticeRect, CombatHudLayout.ScreenRect vanillaBossRect, CombatHudLayout.ScreenRect perfLineRect, CombatHudLayout.ScreenRect mapNavRect, int ashvaldTopOffsetY, CombatHudLayout.ScreenRect ashvaldPlateRect, CombatHudLayout.ScreenRect raidBannerRect, boolean targetBarSuppressed, CombatHudLayout.ScreenRect targetBarRect, boolean minimapSuppressed, CombatHudLayout.ScreenRect minimapRect, CombatHudLayout.ScreenRect raidHudRect, CombatHudLayout.ScreenRect dummyRect, java.util.List<dev.fugu.companion.client.market.MarketLayoutMath.Rect> marketToastRects, int rightColumnBottomForOnboarding, CombatHudLayout.ScreenRect petPettingRect, int damagePopupY, int topCenterReservedBottom) {}

    public record EditorOverlapReport(java.util.Map<CombatHudLayout.HudPart, java.util.List<CombatHudLayout.HudPart>> overlapsByPart, int pairCount) {}

    public static SolvedHudLayout solve(SolverInput input) {
        if (input == null) {
            return new SolvedHudLayout(
                    EMPTY_RECT, EMPTY_RECT, EMPTY_RECT, EMPTY_RECT, 0, EMPTY_RECT, EMPTY_RECT,
                    false, EMPTY_RECT, false, EMPTY_RECT, EMPTY_RECT, EMPTY_RECT,
                    List.of(), -1, EMPTY_RECT, 16, -1);
        }
        int sw = Math.max(0, input.screenW());
        int sh = Math.max(0, input.screenH());
        int hotbarFloor = hotbarFloorY(sh);

        // 1. Top-fixed bands.
        ScreenRect updateNoticeRect = EMPTY_RECT;
        if (input.updateNoticeWidth() > 0 && sw > 0) {
            int w = Math.min(sw, input.updateNoticeWidth());
            updateNoticeRect = new ScreenRect(Math.max(0, (sw - input.updateNoticeWidth()) / 2), 4, w, 8);
        }
        ScreenRect vanillaBossRect = EMPTY_RECT;
        if (input.vanillaBossBarCount() > 0 && sw > 0) {
            int maxBars = Math.max(1, (Math.max(12, sh / 3) - 12) / 19 + 1);
            int shown = Math.min(input.vanillaBossBarCount(), maxBars);
            vanillaBossRect = new ScreenRect(Math.max(0, (sw - 184) / 2), 12, Math.min(sw, 184), shown * 19 - 3);
        }
        ScreenRect perfLineRect = EMPTY_RECT;
        if (input.perfLineWidth() > 0 && sw > 0) {
            perfLineRect = new ScreenRect(Math.max(0, sw - 6 - input.perfLineWidth()), 6, Math.min(sw, input.perfLineWidth()), 8);
        }

        // 2. Top-center vertical stack.
        ScreenRect mapNavRect = EMPTY_RECT;
        if (input.mapNavActive() && isUsable(input.mapNavDesired())) {
            ScreenRect d = input.mapNavDesired();
            mapNavRect = shiftDown(d, sh - d.height() - 2, updateNoticeRect, vanillaBossRect);
        }

        ScreenRect ashvaldPlateRect = EMPTY_RECT;
        int ashvaldTopOffsetY = 0;
        if (input.ashvaldActive() && isUsable(input.ashvaldBasePlateRect())) {
            ScreenRect base = input.ashvaldBasePlateRect();
            ashvaldPlateRect = shiftDown(base, hotbarFloor - base.height(), updateNoticeRect, vanillaBossRect, mapNavRect);
            ashvaldTopOffsetY = Math.max(0, ashvaldPlateRect.y() - base.y());
            if (ashvaldPlateRect.isEmpty()) {
                ashvaldTopOffsetY = 0;
            }
        }

        ScreenRect raidBannerRect = EMPTY_RECT;
        if (input.raidActive() && input.raidBannerActive() && isUsable(input.raidBannerDesired())) {
            ScreenRect d = input.raidBannerDesired();
            raidBannerRect = shiftDown(d, hotbarFloor - d.height(), updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect);
        }

        boolean targetBarSuppressed = false;
        ScreenRect targetBarRect = EMPTY_RECT;
        if (input.targetActive()) {
            if (isAshvaldDuplicateTarget(input.ashvaldActive(), input.targetBoss(), input.targetName())) {
                targetBarSuppressed = true;
            } else if (isUsable(input.targetDesired())) {
                ScreenRect d = input.targetDesired();
                targetBarRect = shiftDown(d, hotbarFloor - d.height(), updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect, raidBannerRect);
            }
        }

        // 3. Right-top band. Raid-active minimap suppression is the confirmed spec.
        boolean minimapSuppressed = input.raidActive() || !input.minimapConfiguredVisible();
        ScreenRect minimapRect = EMPTY_RECT;
        if (!minimapSuppressed && isUsable(input.minimapDesired())) {
            ScreenRect d = input.minimapDesired();
            minimapRect = shiftDown(d, sh - d.height() - 4, perfLineRect, updateNoticeRect, vanillaBossRect);
        }
        ScreenRect raidHudRect = EMPTY_RECT;
        if (input.raidActive() && isUsable(input.raidHudDesired())) {
            ScreenRect d = input.raidHudDesired();
            raidHudRect = shiftDown(d, sh - d.height() - 4, perfLineRect);
        }
        ScreenRect dummyRect = EMPTY_RECT;
        if (input.dummyActive() && isUsable(input.dummyDesired())) {
            ScreenRect d = input.dummyDesired();
            dummyRect = shiftDown(d, sh - d.height() - 4, perfLineRect, minimapRect, raidHudRect, mapNavRect, targetBarRect);
        }

        List<MarketLayoutMath.Rect> marketToastRects =
                resolveMarketToastRects(input, sw, sh, perfLineRect, updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect, raidBannerRect, targetBarRect, minimapRect, raidHudRect, dummyRect);

        int rightColumnBottomForOnboarding = -1;
        int onboardingLeft = sw - 4 - OnboardingLayoutMath.TOAST_WIDTH;
        int onboardingRight = sw - 4;
        List<ScreenRect> rightColumnCandidates = new ArrayList<>();
        rightColumnCandidates.add(perfLineRect);
        rightColumnCandidates.add(minimapRect);
        rightColumnCandidates.add(dummyRect);
        for (MarketLayoutMath.Rect toast : marketToastRects) {
            rightColumnCandidates.add(new ScreenRect(toast.x(), toast.y(), toast.width(), toast.height()));
        }
        for (ScreenRect candidate : rightColumnCandidates) {
            if (isUsable(candidate) && candidate.x() < onboardingRight && candidate.right() > onboardingLeft) {
                rightColumnBottomForOnboarding = Math.max(rightColumnBottomForOnboarding, candidate.bottom());
            }
        }

        // 4. Center-bottom pet-petting / damage popup.
        ScreenRect petPettingRect = EMPTY_RECT;
        if (input.petPettingActive() && sw > 0) {
            petPettingRect = new ScreenRect(Math.max(0, (sw - 96) / 2), sh / 2 + 16, 96, 22);
        }
        int damagePopupY = input.petPettingActive() ? (sh / 2 + 16 + 22 + 4) : (sh / 2 + 16);

        int topCenterReservedBottom = -1;
        for (ScreenRect candidate : List.of(updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect, raidBannerRect, targetBarRect)) {
            if (isUsable(candidate)) {
                topCenterReservedBottom = Math.max(topCenterReservedBottom, candidate.bottom());
            }
        }

        return new SolvedHudLayout(
                emptyIfUnusable(updateNoticeRect),
                emptyIfUnusable(vanillaBossRect),
                emptyIfUnusable(perfLineRect),
                emptyIfUnusable(mapNavRect),
                ashvaldTopOffsetY,
                emptyIfUnusable(ashvaldPlateRect),
                emptyIfUnusable(raidBannerRect),
                targetBarSuppressed,
                emptyIfUnusable(targetBarRect),
                minimapSuppressed,
                emptyIfUnusable(minimapRect),
                emptyIfUnusable(raidHudRect),
                emptyIfUnusable(dummyRect),
                marketToastRects,
                rightColumnBottomForOnboarding,
                emptyIfUnusable(petPettingRect),
                damagePopupY,
                topCenterReservedBottom);
    }

    public static boolean isAshvaldDuplicateTarget(boolean ashvaldActive, boolean targetBoss, String targetName) {
        if (!ashvaldActive) {
            return false;
        }
        if (targetBoss) {
            return true;
        }
        if (targetName == null) {
            return false;
        }
        String normalized = targetName.trim().toLowerCase(Locale.ROOT);
        return normalized.contains("アシュヴァルド") || normalized.contains("ashvald");
    }

    public static EditorOverlapReport detectEditorOverlaps(java.util.Map<CombatHudLayout.HudPart, CombatHudLayout.ScreenRect> visibleRects) {
        Map<HudPart, List<HudPart>> overlaps = new EnumMap<>(HudPart.class);
        if (visibleRects == null || visibleRects.isEmpty()) {
            return new EditorOverlapReport(overlaps, 0);
        }
        List<HudPart> parts = new ArrayList<>();
        for (HudPart part : HudPart.values()) {
            ScreenRect rect = visibleRects.get(part);
            if (isUsable(rect)) {
                parts.add(part);
            }
        }
        Map<HudPart, List<HudPart>> mutable = new EnumMap<>(HudPart.class);
        int pairCount = 0;
        for (int i = 0; i < parts.size(); i++) {
            for (int j = i + 1; j < parts.size(); j++) {
                HudPart a = parts.get(i);
                HudPart b = parts.get(j);
                if (visibleRects.get(a).intersects(visibleRects.get(b))) {
                    pairCount++;
                    mutable.computeIfAbsent(a, key -> new ArrayList<>()).add(b);
                    mutable.computeIfAbsent(b, key -> new ArrayList<>()).add(a);
                }
            }
        }
        for (Map.Entry<HudPart, List<HudPart>> entry : mutable.entrySet()) {
            overlaps.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new EditorOverlapReport(overlaps, pairCount);
    }

    private static List<MarketLayoutMath.Rect> resolveMarketToastRects(
            SolverInput input,
            int sw,
            int sh,
            ScreenRect perfLineRect,
            ScreenRect updateNoticeRect,
            ScreenRect vanillaBossRect,
            ScreenRect mapNavRect,
            ScreenRect ashvaldPlateRect,
            ScreenRect raidBannerRect,
            ScreenRect targetBarRect,
            ScreenRect minimapRect,
            ScreenRect raidHudRect,
            ScreenRect dummyRect) {
        int count = input.marketToastCount();
        if (count <= 0 || sw <= 0 || sh <= 0) {
            return List.of();
        }
        int toastW = Math.min(MarketLayoutMath.TOAST_WIDTH, Math.max(1, sw - MarketLayoutMath.TOAST_MARGIN * 2));
        int toastH = MarketLayoutMath.TOAST_HEIGHT;
        int xRight = Math.max(6, sw - 6 - toastW);
        ScreenRect rightPanel = input.raidActive() ? raidHudRect : (isTopRightPanel(minimapRect, sw) ? minimapRect : EMPTY_RECT);

        int toastX = xRight;
        int startY = MarketLayoutMath.TOAST_MARGIN;
        if (isUsable(rightPanel) && xRangesOverlap(toastX, toastW, rightPanel)) {
            int xLeft = rightPanel.x() - 6 - toastW;
            if (xLeft >= 6) {
                toastX = xLeft;
            } else {
                startY = Math.max(startY, rightPanel.bottom() + STACK_GAP_PX);
                if (isUsable(dummyRect) && xRangesOverlap(toastX, toastW, dummyRect)) {
                    startY = Math.max(startY, dummyRect.bottom() + STACK_GAP_PX);
                }
            }
        }
        for (ScreenRect obstacle : List.of(perfLineRect, updateNoticeRect, vanillaBossRect, mapNavRect, ashvaldPlateRect, raidBannerRect, targetBarRect, minimapRect, raidHudRect, dummyRect)) {
            if (isUsable(obstacle) && xRangesOverlap(toastX, toastW, obstacle)) {
                startY = Math.max(startY, obstacle.bottom() + STACK_GAP_PX);
            }
        }

        int maxCount = Math.min(3, count);
        List<MarketLayoutMath.Rect> rects = new ArrayList<>();
        for (int i = 0; i < maxCount; i++) {
            int y = startY + i * (toastH + MarketLayoutMath.TOAST_GAP);
            if (y + toastH > sh - 40) {
                break;
            }
            rects.add(new MarketLayoutMath.Rect(toastX, y, toastW, toastH));
        }
        return List.copyOf(rects);
    }

    private static boolean isTopRightPanel(ScreenRect rect, int sw) {
        return isUsable(rect) && rect.x() >= sw / 2;
    }

    private static boolean xRangesOverlap(int x, int width, ScreenRect other) {
        return x < other.right() && x + width > other.x();
    }

    private static int hotbarFloorY(int sh) {
        return Math.max(32, sh - 56);
    }

    private static ScreenRect shiftDown(ScreenRect desired, int maxY, ScreenRect... obstacles) {
        if (!isUsable(desired)) {
            return EMPTY_RECT;
        }
        int y = desired.y();
        for (int iter = 0; iter < 100; iter++) {
            ScreenRect candidate = new ScreenRect(desired.x(), y, desired.width(), desired.height());
            boolean hit = false;
            for (ScreenRect obstacle : obstacles) {
                if (isUsable(obstacle) && candidate.intersects(obstacle)) {
                    y = obstacle.bottom() + STACK_GAP_PX;
                    hit = true;
                    break;
                }
            }
            if (!hit) {
                break;
            }
        }
        int clampedY = Math.max(0, Math.min(y, Math.max(0, maxY)));
        return new ScreenRect(desired.x(), clampedY, desired.width(), desired.height());
    }

    private static boolean isUsable(ScreenRect rect) {
        return rect != null && !rect.isEmpty();
    }

    private static ScreenRect emptyIfUnusable(ScreenRect rect) {
        return isUsable(rect) ? rect : EMPTY_RECT;
    }
}

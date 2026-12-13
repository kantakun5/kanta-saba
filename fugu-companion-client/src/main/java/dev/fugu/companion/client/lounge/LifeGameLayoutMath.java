package dev.fugu.companion.client.lounge;

import dev.fugu.companion.client.lounge.LifeGameSnapshot.NodeView;
import dev.fugu.companion.client.lounge.LoungeCardLayoutMath.Rect;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java responsive layout geometry, compact-mode transparency guarantee, 60fps 1..10 roulette
 * wheel kinematics, and reachable-space BFS helper for {@code FuguLifeGameScreen}.
 */
public final class LifeGameLayoutMath {
    public static final int FULL_PANEL_W = 460;
    public static final int FULL_PANEL_H = 264;
    public static final int LEFT_DOCK_W = 122;
    public static final int COLUMN_GAP = 4;

    public static final int COMPACT_PANEL_W = 320;
    public static final int COMPACT_PANEL_H = 68;
    public static final double COMPACT_MAX_OPAQUE_RATIO = 0.25;

    public static final int TAB_COUNT = 4;
    public static final int WHEEL_SECTORS = 10;

    private LifeGameLayoutMath() {}

    public record FullLayout(
            Rect panel,
            Rect leftDock,
            Rect backToMenuBtn,
            Rect courseRatePill,
            Rect seatListArea,
            Rect miniWheelArea,
            Rect spinPrimaryBtn,
            Rect rightShelf,
            Rect tabBar,
            List<Rect> tabButtons,
            Rect compactToggleBtn,
            Rect closeBtn,
            Rect contentWell,
            Rect actionBar,
            Rect timerBar,
            Rect choiceArea,
            Rect fastBotToggleBtn) {
        public FullLayout {
            tabButtons = tabButtons == null ? List.of() : List.copyOf(tabButtons);
        }

        public List<Rect> seatRows(int seatCount) {
            int n = clamp(seatCount, 0, LifeGameProtocolCodec.MAX_SEATS);
            if (n == 0 || seatListArea.isEmpty()) {
                return List.of();
            }
            int gap = 2;
            int innerH = seatListArea.h();
            int rowH = Math.max(8, Math.min(22, (innerH - gap * Math.max(0, n - 1)) / n));
            List<Rect> rows = new ArrayList<>(n);
            int curY = seatListArea.y();
            for (int i = 0; i < n; i++) {
                int maxH = seatListArea.bottom() - curY;
                if (maxH <= 0) {
                    break;
                }
                int h = Math.min(rowH, maxH);
                rows.add(new Rect(seatListArea.x(), curY, seatListArea.w(), h));
                curY += h + gap;
            }
            return List.copyOf(rows);
        }

        public List<Rect> choiceButtons(int optionCount) {
            int n = clamp(optionCount, 0, LifeGameProtocolCodec.MAX_OPTIONS);
            if (n == 0 || choiceArea.isEmpty()) {
                return List.of();
            }
            int gap = n <= 3 ? 4 : 2;
            int availW = Math.max(n, choiceArea.w() - gap * (n - 1));
            int baseW = availW / n;
            int rem = availW % n;
            List<Rect> buttons = new ArrayList<>(n);
            int curX = choiceArea.x();
            for (int i = 0; i < n; i++) {
                int bw = baseW + (i < rem ? 1 : 0);
                int maxW = Math.max(1, choiceArea.right() - curX);
                bw = Math.min(bw, maxW);
                buttons.add(new Rect(curX, choiceArea.y(), bw, choiceArea.h()));
                curX += bw + gap;
            }
            return List.copyOf(buttons);
        }
    }

    public record CompactLayout(
            Rect panel,
            Rect miniWheel,
            Rect actionButtonsArea,
            Rect seatStrip,
            Rect expandButton) {
        public List<Rect> actionButtons(int buttonCount) {
            int n = clamp(buttonCount, 0, 6);
            if (n == 0 || actionButtonsArea.isEmpty()) {
                return List.of();
            }
            int gap = 3;
            int availW = Math.max(n, actionButtonsArea.w() - gap * (n - 1));
            int baseW = availW / n;
            int rem = availW % n;
            List<Rect> out = new ArrayList<>(n);
            int curX = actionButtonsArea.x();
            for (int i = 0; i < n; i++) {
                int bw = baseW + (i < rem ? 1 : 0);
                int maxW = Math.max(1, actionButtonsArea.right() - curX);
                bw = Math.min(bw, maxW);
                out.add(new Rect(curX, actionButtonsArea.y(), bw, actionButtonsArea.h()));
                curX += bw + gap;
            }
            return List.copyOf(out);
        }
    }

    public static FullLayout computeFullLayout(int screenW, int screenH) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(150, screenH);
        int marginX = sw >= 480 ? 10 : (sw >= 340 ? 4 : 2);
        int marginY = sh >= 280 ? 8 : (sh >= 210 ? 3 : 2);
        int panelW = Math.min(FULL_PANEL_W, sw - marginX * 2);
        int panelH = Math.min(FULL_PANEL_H, sh - marginY * 2);
        int panelX = (sw - panelW) / 2;
        int panelY = (sh - panelH) / 2;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int leftW =
                panelW >= FULL_PANEL_W
                        ? LEFT_DOCK_W
                        : clamp((int) Math.round(panelW * (LEFT_DOCK_W / (double) FULL_PANEL_W)), 82, LEFT_DOCK_W);
        int rightX = panelX + leftW + COLUMN_GAP;
        int rightW = Math.max(120, panel.right() - rightX);

        Rect leftDock = new Rect(panelX, panelY, leftW, panelH);
        Rect rightShelf = new Rect(rightX, panelY, rightW, panelH);

        // Left slim dock internals
        int dockPad = 4;
        int dockGap = panelH >= 220 ? 3 : 2;
        int dockInnerX = leftDock.x() + dockPad;
        int dockInnerW = Math.max(40, leftDock.w() - dockPad * 2);
        int dockInnerTop = leftDock.y() + dockPad;
        int dockInnerBottom = leftDock.bottom() - dockPad;
        int dockInnerH = Math.max(60, dockInnerBottom - dockInnerTop);

        int backH = panelH >= 220 ? 18 : 14;
        int pillH = panelH >= 220 ? 22 : 17;
        int spinH = panelH >= 220 ? 22 : 17;
        int wheelSize = clamp(dockInnerH / 4, 32, Math.min(56, dockInnerW));

        Rect backToMenuBtn = new Rect(dockInnerX, dockInnerTop, dockInnerW, backH);
        Rect courseRatePill =
                new Rect(dockInnerX, backToMenuBtn.bottom() + dockGap, dockInnerW, pillH);
        Rect spinPrimaryBtn =
                new Rect(dockInnerX, dockInnerBottom - spinH, dockInnerW, spinH);
        int wheelX = dockInnerX + Math.max(0, (dockInnerW - wheelSize) / 2);
        int wheelY = spinPrimaryBtn.y() - dockGap - wheelSize;
        Rect miniWheelArea = new Rect(wheelX, wheelY, wheelSize, wheelSize);

        int seatsTop = courseRatePill.bottom() + dockGap;
        int seatsH = Math.max(16, miniWheelArea.y() - dockGap - seatsTop);
        Rect seatListArea = new Rect(dockInnerX, seatsTop, dockInnerW, seatsH);

        // Right expanded map shelf internals
        int shelfPad = 4;
        int shelfGap = panelH >= 220 ? 4 : 3;
        int shelfInnerX = rightShelf.x() + shelfPad;
        int shelfInnerW = Math.max(80, rightShelf.w() - shelfPad * 2);
        int shelfInnerTop = rightShelf.y() + shelfPad;
        int shelfInnerBottom = rightShelf.bottom() - shelfPad;

        int tabBarH = panelH >= 220 ? 20 : 16;
        Rect tabBar = new Rect(shelfInnerX, shelfInnerTop, shelfInnerW, tabBarH);

        int tabItemGap = shelfInnerW < 250 ? 2 : 3;
        int closeW = shelfInnerW < 250 ? 18 : 22;
        int compactW = shelfInnerW < 250 ? 44 : 58;
        Rect closeBtn = new Rect(tabBar.right() - closeW, tabBar.y(), closeW, tabBarH);
        Rect compactToggleBtn =
                new Rect(closeBtn.x() - tabItemGap - compactW, tabBar.y(), compactW, tabBarH);

        int tabsAvailW = Math.max(40, compactToggleBtn.x() - tabItemGap - tabBar.x());
        int tabsUsableW = Math.max(TAB_COUNT, tabsAvailW - tabItemGap * (TAB_COUNT - 1));
        int baseTabW = tabsUsableW / TAB_COUNT;
        int tabRem = tabsUsableW % TAB_COUNT;
        List<Rect> tabButtons = new ArrayList<>(TAB_COUNT);
        int tabCurX = tabBar.x();
        for (int i = 0; i < TAB_COUNT; i++) {
            int tw = baseTabW + (i < tabRem ? 1 : 0);
            tabButtons.add(new Rect(tabCurX, tabBar.y(), tw, tabBarH));
            tabCurX += tw + tabItemGap;
        }

        int actionBarH = panelH >= 220 ? 42 : 32;
        Rect actionBar = new Rect(shelfInnerX, shelfInnerBottom - actionBarH, shelfInnerW, actionBarH);

        int wellTop = tabBar.bottom() + shelfGap;
        int wellH = Math.max(40, actionBar.y() - shelfGap - wellTop);
        Rect contentWell = new Rect(shelfInnerX, wellTop, shelfInnerW, wellH);

        // Action bar internals
        int abPad = 2;
        int abGap = 2;
        int abInnerX = actionBar.x() + abPad;
        int abInnerW = Math.max(60, actionBar.w() - abPad * 2);
        int abInnerY = actionBar.y() + abPad;
        int abInnerH = Math.max(16, actionBar.h() - abPad * 2);
        int timerH = panelH >= 220 ? 6 : 4;
        Rect timerBar = new Rect(abInnerX, abInnerY, abInnerW, timerH);

        int rowY = timerBar.bottom() + abGap;
        int rowH = Math.max(10, actionBar.y() + actionBar.h() - abPad - rowY);
        int fastW = clamp(abInnerW / 5, 36, 56);
        int choiceW = Math.max(20, abInnerW - fastW - abGap);
        Rect choiceArea = new Rect(abInnerX, rowY, choiceW, rowH);
        Rect fastBotToggleBtn =
                new Rect(choiceArea.right() + abGap, rowY, abInnerX + abInnerW - (choiceArea.right() + abGap), rowH);

        return new FullLayout(
                panel,
                leftDock,
                backToMenuBtn,
                courseRatePill,
                seatListArea,
                miniWheelArea,
                spinPrimaryBtn,
                rightShelf,
                tabBar,
                tabButtons,
                compactToggleBtn,
                closeBtn,
                contentWell,
                actionBar,
                timerBar,
                choiceArea,
                fastBotToggleBtn);
    }

    public static CompactLayout computeCompactLayout(int screenW, int screenH) {
        int sw = Math.max(240, screenW);
        int sh = Math.max(150, screenH);
        int marginX = sw >= 340 ? 8 : 4;
        int bottomMargin = sh >= 220 ? 6 : 3;
        int panelW = Math.min(COMPACT_PANEL_W, sw - marginX * 2);
        int maxCompactH = sh >= 240 ? COMPACT_PANEL_H : Math.max(46, sh / 3);
        int panelH = Math.min(COMPACT_PANEL_H, maxCompactH);
        int panelX = (sw - panelW) / 2;
        int panelY = sh - bottomMargin - panelH;
        Rect panel = new Rect(panelX, panelY, panelW, panelH);

        int pad = 4;
        int gap = 4;
        int innerX = panelX + pad;
        int innerY = panelY + pad;
        int innerW = Math.max(120, panelW - pad * 2);
        int innerH = Math.max(36, panelH - pad * 2);

        int wheelSize = innerH;
        Rect miniWheel = new Rect(innerX, innerY, wheelSize, wheelSize);

        int rightX = miniWheel.right() + gap;
        int rightW = Math.max(60, innerX + innerW - rightX);
        int topRowH = clamp(innerH * 38 / 100, 16, 24);
        int expandW = clamp(rightW / 4, 48, 70);
        int seatW = Math.max(24, rightW - expandW - gap);

        Rect seatStrip = new Rect(rightX, innerY, seatW, topRowH);
        Rect expandButton = new Rect(seatStrip.right() + gap, innerY, rightX + rightW - (seatStrip.right() + gap), topRowH);

        int actionY = seatStrip.bottom() + gap;
        int actionH = Math.max(14, innerY + innerH - actionY);
        Rect actionButtonsArea = new Rect(rightX, actionY, rightW, actionH);

        return new CompactLayout(panel, miniWheel, actionButtonsArea, seatStrip, expandButton);
    }

    /**
     * Returns the fraction of screen pixels covered by the compact bar; guaranteed {@code <= 0.25}
     * (75%+ center/world openness) on standard resolutions ({@code >= 427x240}).
     */
    public static double opaqueAreaRatio(int screenW, int screenH) {
        if (screenW <= 0 || screenH <= 0) {
            return 1.0;
        }
        CompactLayout layout = computeCompactLayout(screenW, screenH);
        double panelArea = (double) layout.panel().w() * (double) layout.panel().h();
        double screenArea = (double) screenW * (double) screenH;
        return Math.min(1.0, panelArea / screenArea);
    }

    /** Canonical center angle (degrees in {@code [0, 360)}) for wheel roll {@code 1..10}. */
    public static double sectorAngleDeg(int roll) {
        if (roll < 1 || roll > WHEEL_SECTORS) {
            return 0.0;
        }
        return ((roll - 1) * (360.0 / WHEEL_SECTORS));
    }

    /**
     * Computes smooth 60fps cubic-ease-out wheel rotation angle (degrees in {@code [0, 360)}) that
     * converges to {@link #sectorAngleDeg(int)} at {@code progress01 >= 1f} when {@code revealedRoll}
     * is in {@code 1..10}.
     */
    public static double computeWheelAngleDeg(int revealedRoll, long spinSeed, float progress01) {
        double t = Float.isFinite(progress01) ? Math.max(0.0, Math.min(1.0, progress01)) : 0.0;
        double startAngle = Math.floorMod(spinSeed, 3600L) / 10.0;
        int extraTurns = 4 + (int) Math.floorMod(spinSeed, 3L);
        double eased = 1.0 - Math.pow(1.0 - t, 3.0);

        if (revealedRoll >= 1 && revealedRoll <= WHEEL_SECTORS) {
            double targetAngle = sectorAngleDeg(revealedRoll);
            double delta = normalizeDeg(targetAngle - startAngle);
            double totalTravel = extraTurns * 360.0 + delta;
            return normalizeDeg(startAngle + eased * totalTravel);
        }
        return normalizeDeg(startAngle + eased * extraTurns * 360.0);
    }

    /**
     * Cycle-safe BFS collecting all board node IDs reachable from {@code startNodeId} in
     * {@code [minSteps, maxSteps]} steps.
     */
    public static Set<String> computeReachableNodeIds(
            List<NodeView> nodes, String startNodeId, int minSteps, int maxSteps) {
        if (nodes == null
                || nodes.isEmpty()
                || startNodeId == null
                || startNodeId.isBlank()
                || maxSteps < 0
                || maxSteps < minSteps) {
            return Set.of();
        }
        Map<String, NodeView> byId = new HashMap<>(nodes.size() * 2);
        for (NodeView node : nodes) {
            if (node != null && !node.id().isEmpty()) {
                byId.put(node.id(), node);
            }
        }
        if (!byId.containsKey(startNodeId)) {
            return Set.of();
        }

        int min = Math.max(0, minSteps);
        int max = Math.min(32, maxSteps);
        if (max < min) {
            return Set.of();
        }

        Set<String> frontier = new HashSet<>();
        frontier.add(startNodeId);
        Set<String> reachable = new HashSet<>();
        if (min == 0) {
            reachable.add(startNodeId);
        }

        for (int step = 1; step <= max && !frontier.isEmpty(); step++) {
            Set<String> nextFrontier = new HashSet<>();
            for (String currentId : frontier) {
                NodeView current = byId.get(currentId);
                if (current == null) {
                    continue;
                }
                for (String nextId : current.nextIds()) {
                    if (nextId != null && byId.containsKey(nextId)) {
                        nextFrontier.add(nextId);
                    }
                }
            }
            if (step >= min) {
                reachable.addAll(nextFrontier);
            }
            frontier = nextFrontier;
        }
        return Set.copyOf(reachable);
    }

    public static double normalizeDeg(double deg) {
        double mod = deg % 360.0;
        return mod < 0.0 ? mod + 360.0 : mod;
    }

    private static int clamp(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}

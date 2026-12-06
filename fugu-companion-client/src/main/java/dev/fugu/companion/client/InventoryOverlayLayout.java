package dev.fugu.companion.client;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/**
 * Pure collision-avoidance layout solver for inventory side overlays
 * (equipped enchant readout on the left and active rune buff summary).
 */
public final class InventoryOverlayLayout {
    public static final int TOP_MARGIN = 4;
    public static final int STACK_GAP = 4;
    public static final int MIN_PANEL_WIDTH = 56;
    public static final int LEFT_MIN_WIDTH = 96;
    public static final int POTION_BOX_STEP = 33;
    public static final int POTION_BOX_WIDTH = 124;
    public static final int ENCHANT_MIN_WIDTH = 48;
    public static final int LEFT_PANEL_X = 5;
    public static final int LEFT_PANEL_MARGIN_TOTAL = 10;
    public static final int ENCHANT_PAD_X = 6;
    public static final int ENCHANT_PAD_Y = 5;
    public static final int RUNE_PAD_X = 6;
    public static final int RUNE_PAD_Y = 5;
    public static final int ENCHANT_INNER_WIDTH_OVERHEAD =
            LEFT_PANEL_MARGIN_TOTAL + ENCHANT_PAD_X * 2;
    public static final int COMBAT_TAB_WIDTH = 74;
    public static final int STATS_TOGGLE_WIDTH = 68;
    public static final int TOP_BUTTON_HEIGHT = 20;
    public static final int TOP_BUTTON_GAP = 4;
    public static final int CREATIVE_TOP_TAB_HEIGHT = 28;

    public enum RunePlacement {
        NONE,
        RIGHT,
        LEFT_STACK,
        RIGHT_AFTER_POTIONS
    }

    public record Input(
            int sw,
            int sh,
            int invLeft,
            int invRight,
            int invTop,
            int invHeight,
            boolean recipeBookOpen,
            int activeEffects,
            boolean hasEnchant,
            int enchantHeightPx,
            boolean hasRune,
            int runeRightHeightPx,
            int runeLeftHeightPx,
            int padY,
            int scaledStep) {}

    public record Plan(
            int enchantY,
            int enchantMaxHeightPx,
            RunePlacement runePlacement,
            int runeY,
            int runeAvailHeightPx,
            int runeMaxWidthPx,
            boolean alignRuneLeftWithEnchant) {}

    public record TopBarButtons(
            int toggleX,
            int toggleY,
            int toggleW,
            int toggleH,
            int combatX,
            int combatY,
            int combatW,
            int combatH) {}

    private InventoryOverlayLayout() {}

    /** Solves non-overlapping button positions along the top edge of survival/creative inventory. */
    public static TopBarButtons solveTopBarButtons(
            int sw, int sh, int invLeft, int invTop, int invWidth, boolean creativeMode) {
        if (!creativeMode) {
            int y = Math.max(TOP_MARGIN, invTop - TOP_BUTTON_HEIGHT - 2);
            int minCombatX = TOP_MARGIN + STATS_TOGGLE_WIDTH + TOP_BUTTON_GAP;
            int maxCombatX = sw - COMBAT_TAB_WIDTH - TOP_MARGIN;
            if (maxCombatX >= minCombatX) {
                int combatX =
                        Math.max(
                                minCombatX,
                                Math.min(maxCombatX, invLeft + invWidth - COMBAT_TAB_WIDTH));
                int toggleX = combatX - TOP_BUTTON_GAP - STATS_TOGGLE_WIDTH;
                return new TopBarButtons(
                        toggleX,
                        y,
                        STATS_TOGGLE_WIDTH,
                        TOP_BUTTON_HEIGHT,
                        combatX,
                        y,
                        COMBAT_TAB_WIDTH,
                        TOP_BUTTON_HEIGHT);
            }
            int x = TOP_MARGIN;
            int combatY = y + TOP_BUTTON_HEIGHT + TOP_BUTTON_GAP;
            return new TopBarButtons(
                    x,
                    y,
                    STATS_TOGGLE_WIDTH,
                    TOP_BUTTON_HEIGHT,
                    x,
                    combatY,
                    COMBAT_TAB_WIDTH,
                    TOP_BUTTON_HEIGHT);
        }
        int creativeTabTop = invTop - CREATIVE_TOP_TAB_HEIGHT;
        if (creativeTabTop >= TOP_MARGIN + TOP_BUTTON_HEIGHT) {
            int y = Math.max(TOP_MARGIN, creativeTabTop - TOP_BUTTON_HEIGHT - 2);
            int toggleX =
                    Math.max(
                            TOP_MARGIN,
                            Math.min(
                                    sw - STATS_TOGGLE_WIDTH - TOP_MARGIN,
                                    invLeft + invWidth - STATS_TOGGLE_WIDTH));
            return new TopBarButtons(
                    toggleX, y, STATS_TOGGLE_WIDTH, TOP_BUTTON_HEIGHT, -1, -1, 0, 0);
        }
        int rightX = invLeft + invWidth + 6;
        if (rightX + STATS_TOGGLE_WIDTH <= sw - TOP_MARGIN) {
            return new TopBarButtons(
                    rightX, TOP_MARGIN, STATS_TOGGLE_WIDTH, TOP_BUTTON_HEIGHT, -1, -1, 0, 0);
        }
        int leftX = invLeft - 6 - STATS_TOGGLE_WIDTH;
        if (leftX >= TOP_MARGIN) {
            // Place at bottom-left below leftHardBottom so it never collides with InventoryEnchantOverlay at y = TOP_MARGIN.
            int leftY = Math.max(TOP_MARGIN, sh - TOP_MARGIN - TOP_BUTTON_HEIGHT);
            return new TopBarButtons(
                    leftX, leftY, STATS_TOGGLE_WIDTH, TOP_BUTTON_HEIGHT, -1, -1, 0, 0);
        }
        int fallbackX =
                Math.max(
                        TOP_MARGIN,
                        Math.min(
                                sw - STATS_TOGGLE_WIDTH - TOP_MARGIN,
                                invLeft + invWidth - STATS_TOGGLE_WIDTH));
        return new TopBarButtons(
                fallbackX, TOP_MARGIN, STATS_TOGGLE_WIDTH, TOP_BUTTON_HEIGHT, -1, -1, 0, 0);
    }

    /** Solves non-overlapping coordinates and bounds for enchant and rune inventory overlays. */
    public static Plan solve(Input input) {
        int sw = input.sw();
        int sh = input.sh();
        int invLeft = input.invLeft();
        int invRight = input.invRight();
        int invTop = input.invTop();
        int invHeight = input.invHeight();
        boolean recipeBookOpen = input.recipeBookOpen();
        int activeEffects = Math.max(0, input.activeEffects());
        int enchantH = Math.max(0, input.enchantHeightPx());
        boolean canShowEnchant =
                input.hasEnchant()
                        && !recipeBookOpen
                        && (invLeft - ENCHANT_INNER_WIDTH_OVERHEAD) >= ENCHANT_MIN_WIDTH
                        && enchantH > 0;
        boolean hasRune = input.hasRune();
        int runeRightH = Math.max(0, input.runeRightHeightPx());
        int runeLeftH = Math.max(0, input.runeLeftHeightPx());
        int padY = Math.max(0, input.padY());
        int scaledStep = Math.max(1, input.scaledStep());

        int rightMaxBottom = Math.max(40, sh - 38);
        int leftHardBottom = Math.max(40, sh - 36);
        int leftSoftBottom = Math.min(leftHardBottom, Math.min(invTop + invHeight, Math.max(40, sh - 80)));

        boolean hasPotions = activeEffects > 0;
        int potionBottom = computePotionBottom(invTop, invHeight, activeEffects);
        int rightStartY = hasPotions ? potionBottom + STACK_GAP : Math.max(TOP_MARGIN, invTop);
        int rightAvailH = rightMaxBottom - rightStartY;
        int rightMaxW = sw - invRight - 10;

        if (!hasRune) {
            return planWithoutLeftRune(
                    canShowEnchant,
                    invTop,
                    enchantH,
                    leftSoftBottom,
                    leftHardBottom,
                    RunePlacement.NONE,
                    -1,
                    0,
                    0);
        }

        // Step 1: Prefer placing rune summary to the right of the inventory when it fits above HUD bottom.
        if (rightMaxW >= MIN_PANEL_WIDTH && (!hasPotions || rightAvailH >= runeRightH)) {
            int startY = rightStartY;
            if (!hasPotions && startY + runeRightH > rightMaxBottom) {
                startY = Math.max(TOP_MARGIN, rightMaxBottom - runeRightH);
            }
            int availH = Math.max(0, rightMaxBottom - startY);
            if (maxLinesForHeight(availH, padY, scaledStep) > 0) {
                return planWithoutLeftRune(
                        canShowEnchant,
                        invTop,
                        enchantH,
                        leftSoftBottom,
                        leftHardBottom,
                        RunePlacement.RIGHT,
                        startY,
                        availH,
                        rightMaxW);
            }
        }

        // Step 1/2: Stack rune summary on the left below enchant overlay, shifting enchant up if needed.
        int leftMaxW = invLeft - LEFT_PANEL_MARGIN_TOTAL;
        if (!recipeBookOpen && leftMaxW >= LEFT_MIN_WIDTH) {
            if (canShowEnchant) {
                int baseY = Math.max(TOP_MARGIN, invTop);
                int combinedH = enchantH + STACK_GAP + runeLeftH;
                int enchantY =
                        baseY + combinedH > leftSoftBottom
                                ? Math.max(TOP_MARGIN, leftSoftBottom - combinedH)
                                : baseY;
                int enchantMaxH = Math.max(0, leftHardBottom - enchantY);
                int actualEnchantH = Math.min(enchantH, enchantMaxH);
                if (runeLeftH > 0) {
                    int minRuneLines =
                            Math.min(
                                    3,
                                    Math.max(1, maxLinesForHeight(runeLeftH, padY, scaledStep)));
                    int reservedRuneH = Math.min(runeLeftH, padY * 2 + minRuneLines * scaledStep);
                    int minEnchantLines =
                            Math.min(
                                    2,
                                    Math.max(1, maxLinesForHeight(enchantH, padY, scaledStep)));
                    int minEnchantH = Math.min(enchantH, padY * 2 + minEnchantLines * scaledStep);
                    if (actualEnchantH + STACK_GAP + reservedRuneH > enchantMaxH
                            && enchantMaxH - STACK_GAP - reservedRuneH >= minEnchantH) {
                        actualEnchantH = enchantMaxH - STACK_GAP - reservedRuneH;
                    }
                }
                int runeY = enchantY + actualEnchantH + STACK_GAP;
                int leftAvailH = Math.max(0, leftHardBottom - runeY);
                if (maxLinesForHeight(leftAvailH, padY, scaledStep) > 0) {
                    return new Plan(
                            enchantY,
                            actualEnchantH,
                            RunePlacement.LEFT_STACK,
                            runeY,
                            leftAvailH,
                            leftMaxW,
                            true);
                }
            } else {
                int idealY = Math.max(TOP_MARGIN, invTop);
                int runeY = Math.min(idealY, Math.max(TOP_MARGIN, leftSoftBottom - runeLeftH));
                int leftAvailH = Math.max(0, leftHardBottom - runeY);
                if (maxLinesForHeight(leftAvailH, padY, scaledStep) > 0) {
                    return new Plan(
                            -1,
                            0,
                            RunePlacement.LEFT_STACK,
                            runeY,
                            leftAvailH,
                            leftMaxW,
                            false);
                }
            }
        }

        // Step 3: Fallback to remaining right-side area or to the right of active potion boxes.
        int fallbackMaxW = Math.max(0, rightMaxW);
        int fallbackStartY = rightStartY;
        int fallbackAvailH = Math.max(0, rightAvailH);
        if (hasPotions && rightAvailH < 32) {
            int afterPotionsX = invRight + POTION_BOX_WIDTH + 4;
            int afterPotionsW = sw - afterPotionsX - 6;
            if (afterPotionsW >= MIN_PANEL_WIDTH) {
                fallbackMaxW = afterPotionsW;
                fallbackStartY = Math.max(TOP_MARGIN, invTop);
                fallbackAvailH = Math.max(0, rightMaxBottom - fallbackStartY);
            }
        }
        return planWithoutLeftRune(
                canShowEnchant,
                invTop,
                enchantH,
                leftSoftBottom,
                leftHardBottom,
                RunePlacement.RIGHT_AFTER_POTIONS,
                fallbackStartY,
                fallbackAvailH,
                fallbackMaxW);
    }

    /** Resolves the X coordinate for rendering the rune panel for a given solved plan and panel width. */
    public static int resolveRuneX(Input input, Plan plan, int panelW) {
        return switch (plan.runePlacement()) {
            case NONE -> -1;
            case LEFT_STACK -> plan.alignRuneLeftWithEnchant()
                    ? LEFT_PANEL_X
                    : Math.max(LEFT_PANEL_X, input.invLeft() - panelW - 5);
            case RIGHT -> input.invRight() + 6;
            case RIGHT_AFTER_POTIONS -> {
                int activeEffects = Math.max(0, input.activeEffects());
                boolean hasPotions = activeEffects > 0;
                if (hasPotions) {
                    int potionBottom =
                            computePotionBottom(input.invTop(), input.invHeight(), activeEffects);
                    int rightStartY = potionBottom + STACK_GAP;
                    int rightMaxBottom = Math.max(40, input.sh() - 38);
                    int rightAvailH = rightMaxBottom - rightStartY;
                    int afterPotionsX = input.invRight() + POTION_BOX_WIDTH + 4;
                    int afterPotionsW = input.sw() - afterPotionsX - 6;
                    if (rightAvailH < 32 && afterPotionsW >= MIN_PANEL_WIDTH) {
                        yield afterPotionsX;
                    }
                }
                yield input.invRight() + 6;
            }
        };
    }

    /** Computes the maximum number of lines that fit into {@code availH} pixels. */
    public static int maxLinesForHeight(int availH, int padY, int scaledStep) {
        int safePadY = Math.max(0, padY);
        int safeStep = Math.max(1, scaledStep);
        return Math.max(0, (availH - safePadY * 2) / safeStep);
    }

    /** Computes the rendered pixel height of the enchant panel for {@code lineCount} lines. */
    public static int enchantPanelHeightPx(
            int lineCount, int lineAdvance, float textScale, int padY) {
        if (lineCount <= 0) {
            return 0;
        }
        int safeAdvance = Math.max(1, lineAdvance);
        float safeScale = Math.max(0.01f, textScale);
        int safePadY = Math.max(0, padY);
        return (int) Math.ceil(lineCount * safeAdvance * safeScale) + safePadY * 2;
    }

    /** Returns true when {@code line} represents a curse header or curse entry. */
    public static boolean isCurseLine(String line) {
        return line != null
                && (line.contains("— 呪い —")
                        || line.contains("束縛の呪い")
                        || line.contains("消滅の呪い"));
    }

    private static boolean isCurseHeaderLine(String line) {
        return line != null && line.contains("— 呪い —");
    }

    /** Moves curse header/entries ahead of non-curse lines while preserving relative order. */
    public static List<String> prioritizeCurseLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        List<String> curse = new ArrayList<>();
        List<String> normal = new ArrayList<>();
        for (String line : lines) {
            if (isCurseLine(line)) {
                curse.add(line);
            } else {
                normal.add(line);
            }
        }
        if (curse.isEmpty()) {
            return List.copyOf(lines);
        }
        List<String> out = new ArrayList<>(lines.size());
        out.addAll(curse);
        out.addAll(normal);
        return out;
    }

    /**
     * Formats the overflow notice so it never exceeds {@code maxWidthPx} when measured by {@code
     * widthOf}.
     */
    public static String formatOverflowNotice(
            int hidden, int maxWidthPx, ToIntFunction<String> widthOf) {
        int safeHidden = Math.max(1, hidden);
        String full = "...他 " + safeHidden + " 行";
        if (widthOf == null) {
            return full;
        }
        if (maxWidthPx <= 0) {
            return "";
        }
        if (widthOf.applyAsInt(full) <= maxWidthPx) {
            return full;
        }
        String compact = "…+" + safeHidden;
        if (widthOf.applyAsInt(compact) <= maxWidthPx) {
            return compact;
        }
        String plus = "+" + safeHidden;
        if (widthOf.applyAsInt(plus) <= maxWidthPx) {
            return plus;
        }
        for (int end = compact.length() - 1; end >= 1; end--) {
            String candidate = compact.substring(0, end);
            if (widthOf.applyAsInt(candidate) <= maxWidthPx) {
                return candidate;
            }
        }
        return "";
    }

    /** Truncates wrapped enchant lines so the rendered panel fits within {@code maxHeightPx}. */
    public static List<String> fitEnchantLines(
            List<String> wrapped, int maxHeightPx, int lineAdvance, float textScale, int padY) {
        return fitEnchantLines(wrapped, maxHeightPx, lineAdvance, textScale, padY, 0, null);
    }

    /**
     * Truncates wrapped enchant lines within {@code maxHeightPx}, pinning curses before clipping
     * and keeping the overflow notice within {@code maxWidthPx}.
     */
    public static List<String> fitEnchantLines(
            List<String> wrapped,
            int maxHeightPx,
            int lineAdvance,
            float textScale,
            int padY,
            int maxWidthPx,
            ToIntFunction<String> widthOf) {
        return fitLines(
                wrapped,
                InventoryOverlayLayout::isCurseLine,
                InventoryOverlayLayout::isCurseHeaderLine,
                hidden -> formatOverflowNotice(hidden, maxWidthPx, widthOf),
                maxHeightPx,
                lineAdvance,
                textScale,
                padY);
    }

    /**
     * Generic height-fitting helper shared by pure-Java tests and styled Fabric overlays.
     * Keeps curse-marked lines pinned before clipping middle/tail non-curse lines.
     */
    public static <T> List<T> fitLines(
            List<T> wrapped,
            Predicate<T> isCurse,
            Predicate<T> isCurseHeader,
            Function<Integer, T> overflowFactory,
            int maxHeightPx,
            int lineAdvance,
            float textScale,
            int padY) {
        if (wrapped == null || wrapped.isEmpty()) {
            return List.of();
        }
        int safeAdvance = Math.max(1, lineAdvance);
        float safeScale = Math.max(0.01f, textScale);
        int safePadY = Math.max(0, padY);
        int totalHeight = enchantPanelHeightPx(wrapped.size(), safeAdvance, safeScale, safePadY);
        if (totalHeight <= maxHeightPx) {
            return wrapped;
        }
        int maxRows =
                Math.max(
                        0,
                        (int)
                                Math.floor(
                                        (maxHeightPx - safePadY * 2)
                                                / ((double) safeAdvance * safeScale)));
        while (maxRows > 0
                && enchantPanelHeightPx(maxRows, safeAdvance, safeScale, safePadY) > maxHeightPx) {
            maxRows--;
        }
        if (maxRows <= 0) {
            return List.of();
        }

        List<T> curseLines = new ArrayList<>();
        List<T> curseEntries = new ArrayList<>();
        List<T> nonCurseLines = new ArrayList<>();
        for (T item : wrapped) {
            if (isCurse != null && isCurse.test(item)) {
                curseLines.add(item);
                if (isCurseHeader == null || !isCurseHeader.test(item)) {
                    curseEntries.add(item);
                }
            } else {
                nonCurseLines.add(item);
            }
        }

        if (maxRows == 1) {
            if (!curseEntries.isEmpty()) {
                return List.of(curseEntries.get(0));
            }
            if (!curseLines.isEmpty()) {
                return List.of(curseLines.get(0));
            }
            return List.of(overflowFactory.apply(wrapped.size()));
        }

        int keep = maxRows - 1;
        List<T> out = new ArrayList<>(maxRows);
        if (curseLines.isEmpty()) {
            out.addAll(wrapped.subList(0, keep));
        } else if (curseLines.size() <= keep) {
            int nonCurseKeep = Math.min(nonCurseLines.size(), keep - curseLines.size());
            out.addAll(nonCurseLines.subList(0, nonCurseKeep));
            out.addAll(curseLines);
        } else if (curseEntries.size() <= keep) {
            out.addAll(curseLines.subList(0, keep));
        } else {
            out.addAll(curseEntries.subList(0, keep));
        }
        int hidden = Math.max(1, wrapped.size() - out.size());
        out.add(overflowFactory.apply(hidden));
        return out;
    }

    private static int computePotionBottom(int invTop, int invHeight, int activeEffects) {
        if (activeEffects <= 0) {
            return invTop;
        }
        return Math.min(
                invTop + Math.max(invHeight, 166),
                invTop + activeEffects * POTION_BOX_STEP);
    }

    private static Plan planWithoutLeftRune(
            boolean canShowEnchant,
            int invTop,
            int enchantH,
            int leftSoftBottom,
            int leftHardBottom,
            RunePlacement runePlacement,
            int runeY,
            int runeAvailHeightPx,
            int runeMaxWidthPx) {
        if (!canShowEnchant) {
            return new Plan(
                    -1, 0, runePlacement, runeY, runeAvailHeightPx, runeMaxWidthPx, false);
        }
        int baseY = Math.max(TOP_MARGIN, invTop);
        int enchantY =
                baseY + enchantH > leftSoftBottom
                        ? Math.max(TOP_MARGIN, leftSoftBottom - enchantH)
                        : baseY;
        int enchantMaxH = Math.max(0, leftHardBottom - enchantY);
        return new Plan(
                enchantY,
                enchantMaxH,
                runePlacement,
                runeY,
                runeAvailHeightPx,
                runeMaxWidthPx,
                false);
    }
}

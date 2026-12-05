package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.InventoryOverlayLayout.Input;
import dev.fugu.companion.client.InventoryOverlayLayout.Plan;
import dev.fugu.companion.client.InventoryOverlayLayout.RunePlacement;
import dev.fugu.companion.client.InventoryOverlayLayout.TopBarButtons;
import dev.fugu.companion.client.ui.McUiPalette;
import java.util.List;
import org.junit.jupiter.api.Test;

class InventoryOverlayLayoutTest {
    private static final int INV_W = 176;
    private static final int INV_H = 166;
    private static final int PAD_Y = InventoryOverlayLayout.RUNE_PAD_Y;
    private static final int STEP = 9;

    private static Input standard640x360(
            int activeEffects,
            boolean recipeBookOpen,
            boolean hasEnchant,
            int enchantHeightPx,
            boolean hasRune,
            int runeRightHeightPx,
            int runeLeftHeightPx) {
        int sw = 640;
        int sh = 360;
        int invLeft = recipeBookOpen ? (sw - INV_W) / 2 + 77 : (sw - INV_W) / 2;
        int invRight = invLeft + INV_W;
        int invTop = (sh - INV_H) / 2;
        return new Input(
                sw,
                sh,
                invLeft,
                invRight,
                invTop,
                INV_H,
                recipeBookOpen,
                activeEffects,
                hasEnchant,
                enchantHeightPx,
                hasRune,
                runeRightHeightPx,
                runeLeftHeightPx,
                PAD_Y,
                STEP);
    }

    @Test
    void noPotionsPlacesRuneOnRightAndKeepsEnchantAtInvTop() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(0, false, true, 46, true, 127, 127));
        assertEquals(RunePlacement.RIGHT, plan.runePlacement());
        assertEquals(97, plan.enchantY());
        assertEquals(97, plan.runeY());
        assertFalse(plan.alignRuneLeftWithEnchant());
    }

    @Test
    void fourPotionsWithSmallEnchantStacksLeftWithinSoftBottom() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, false, true, 46, true, 127, 127));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(86, plan.enchantY());
        assertEquals(46, plan.enchantMaxHeightPx());
        assertEquals(136, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertEquals(263, plan.runeY() + 127);
    }

    @Test
    void fourPotionsWith05bFullGearFitsAboveChatArea() {
        Input input = standard640x360(4, false, true, 145, true, 127, 127);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(4, plan.enchantY());
        assertEquals(145, plan.enchantMaxHeightPx());
        assertEquals(153, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(InventoryOverlayLayout.LEFT_PANEL_X, InventoryOverlayLayout.resolveRuneX(input, plan, 200));
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertEquals(280, plan.runeY() + 127);
        assertTrue(plan.runeY() + 127 <= 360 - 80);
    }

    @Test
    void fourPotionsWithLargeFullArmorEnchantShiftsEnchantUpToAvoidChatAndOverlap() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, false, true, 145, true, 127, 127));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(4, plan.enchantY());
        assertEquals(145, plan.enchantMaxHeightPx());
        assertEquals(153, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(280, plan.runeY() + 127);
        assertTrue(plan.runeY() + 127 <= 360 - 80);
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
    }

    @Test
    void fourPotionsWithHugeEnchantAndLargeRuneClampsAtTopMarginInsideHardBottom() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, false, true, 170, true, 154, 154));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(InventoryOverlayLayout.TOP_MARGIN, plan.enchantY());
        assertEquals(170, plan.enchantMaxHeightPx());
        assertEquals(178, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        int leftHardBottom = Math.max(40, 360 - 36);
        assertTrue(plan.runeY() + plan.runeAvailHeightPx() <= leftHardBottom);
        assertTrue(InventoryOverlayLayout.maxLinesForHeight(plan.runeAvailHeightPx(), PAD_Y, STEP) > 0);
    }

    @Test
    void noPotionsWithHugeSoloEnchantShiftsEnchantUpToSoftBottom() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(0, false, true, 220, true, 127, 127));
        assertEquals(RunePlacement.RIGHT, plan.runePlacement());
        assertEquals(43, plan.enchantY());
        assertEquals(263, plan.enchantY() + 220);
        assertFalse(plan.alignRuneLeftWithEnchant());
    }

    @Test
    void compact427x240ScreenShiftsBothWithoutOverlap() {
        int sw = 427;
        int sh = 240;
        int invLeft = (sw - INV_W) / 2;
        int invRight = invLeft + INV_W;
        int invTop = (sh - INV_H) / 2;
        assertEquals(37, invTop);
        Input input =
                new Input(
                        sw,
                        sh,
                        invLeft,
                        invRight,
                        invTop,
                        INV_H,
                        false,
                        4,
                        true,
                        90,
                        true,
                        100,
                        100,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(4, plan.enchantY());
        assertEquals(90, plan.enchantMaxHeightPx());
        assertEquals(98, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        int leftHardBottom = Math.max(40, sh - 36);
        assertEquals(leftHardBottom, plan.runeY() + plan.runeAvailHeightPx());
    }

    @Test
    void canShowEnchantRequiresInvLeftMinus22AtLeastMinWidth() {
        int minInvLeft =
                InventoryOverlayLayout.ENCHANT_MIN_WIDTH
                        + InventoryOverlayLayout.ENCHANT_INNER_WIDTH_OVERHEAD;
        assertEquals(22, InventoryOverlayLayout.ENCHANT_INNER_WIDTH_OVERHEAD);
        assertEquals(70, minInvLeft);
        Plan shown = InventoryOverlayLayout.solve(
                new Input(640, 360, minInvLeft, minInvLeft + INV_W, 97, INV_H, false, 0, true, 46, false, 0, 0, PAD_Y, STEP));
        assertEquals(97, shown.enchantY());
        assertTrue(shown.enchantMaxHeightPx() > 0);

        Plan hidden = InventoryOverlayLayout.solve(
                new Input(640, 360, minInvLeft - 1, minInvLeft - 1 + INV_W, 97, INV_H, false, 0, true, 46, false, 0, 0, PAD_Y, STEP));
        assertEquals(-1, hidden.enchantY());
        assertEquals(0, hidden.enchantMaxHeightPx());
    }

    @Test
    void recipeBookOpenSkipsEnchantAndLeftStackAndFallsBackRightAfterPotions() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, true, true, 145, true, 127, 127));
        assertEquals(-1, plan.enchantY());
        assertEquals(0, plan.enchantMaxHeightPx());
        assertEquals(RunePlacement.RIGHT_AFTER_POTIONS, plan.runePlacement());
        assertFalse(plan.alignRuneLeftWithEnchant());
    }

    @Test
    void noEnchantWithFourPotionsPlacesRuneAloneOnLeftUnalignedWithEnchant() {
        Input input = standard640x360(4, false, false, 0, true, 127, 127);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(-1, plan.enchantY());
        assertEquals(0, plan.enchantMaxHeightPx());
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertFalse(plan.alignRuneLeftWithEnchant());
        assertEquals(97, plan.runeY());
        int expectedX = Math.max(InventoryOverlayLayout.LEFT_PANEL_X, input.invLeft() - 120 - 5);
        assertEquals(expectedX, InventoryOverlayLayout.resolveRuneX(input, plan, 120));
    }

    @Test
    void maxLinesForHeightRespectsPadYAndScaledStepWithoutMagicThreshold() {
        assertEquals(0, InventoryOverlayLayout.maxLinesForHeight(18, 8, 10));
        assertEquals(0, InventoryOverlayLayout.maxLinesForHeight(17, 4, 10));
        assertEquals(1, InventoryOverlayLayout.maxLinesForHeight(18, 4, 10));
        assertEquals(0, InventoryOverlayLayout.maxLinesForHeight(20, 6, 12));
        assertEquals(1, InventoryOverlayLayout.maxLinesForHeight(24, 6, 12));
    }

    @Test
    void creativeScreenFivePotionsClampsPotionBottomAt166WithoutOverlap() {
        int sw = 640;
        int sh = 360;
        int invHeight = 136;
        int invTop = (sh - invHeight) / 2;
        int invLeft = (sw - INV_W) / 2 + 77;
        int invRight = invLeft + INV_W;
        Input input =
                new Input(
                        sw,
                        sh,
                        invLeft,
                        invRight,
                        invTop,
                        invHeight,
                        true,
                        5,
                        true,
                        145,
                        true,
                        127,
                        127,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.RIGHT_AFTER_POTIONS, plan.runePlacement());
        int fifthPotionBottom = invTop + 5 * InventoryOverlayLayout.POTION_BOX_STEP;
        assertTrue(plan.runeY() >= fifthPotionBottom + InventoryOverlayLayout.STACK_GAP);
    }

    @Test
    void highRes960x540SixPotionsStacksLeftInsideInvBottomAndAlignsX() {
        int sw = 960;
        int sh = 540;
        int invLeft = (sw - INV_W) / 2;
        int invRight = invLeft + INV_W;
        int invTop = (sh - INV_H) / 2;
        int runeLeftH = 154;
        Input input =
                new Input(
                        sw,
                        sh,
                        invLeft,
                        invRight,
                        invTop,
                        INV_H,
                        false,
                        6,
                        true,
                        145,
                        true,
                        154,
                        runeLeftH,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(InventoryOverlayLayout.LEFT_PANEL_X, InventoryOverlayLayout.resolveRuneX(input, plan, 200));
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertTrue(plan.runeY() + runeLeftH <= invTop + INV_H);
    }

    @Test
    void tinyScreen320x120WithNegativeInvTopClampsWithoutNegativeCoordsOrCrash() {
        int sw314 = 314;
        int sh = 120;
        int invLeft314 = (sw314 - INV_W) / 2;
        int invTop = (sh - INV_H) / 2;
        assertEquals(69, invLeft314);
        assertEquals(-23, invTop);
        Plan plan314 =
                InventoryOverlayLayout.solve(
                        new Input(
                                sw314,
                                sh,
                                invLeft314,
                                invLeft314 + INV_W,
                                invTop,
                                INV_H,
                                false,
                                4,
                                true,
                                145,
                                true,
                                127,
                                127,
                                PAD_Y,
                                STEP));
        assertEquals(-1, plan314.enchantY());
        assertEquals(0, plan314.enchantMaxHeightPx());
        assertTrue(plan314.runeY() >= 0);
        assertTrue(plan314.runeAvailHeightPx() >= 0);

        int sw320 = 320;
        int invLeft320 = (sw320 - INV_W) / 2;
        assertEquals(72, invLeft320);
        Plan plan320 =
                InventoryOverlayLayout.solve(
                        new Input(
                                sw320,
                                sh,
                                invLeft320,
                                invLeft320 + INV_W,
                                invTop,
                                INV_H,
                                false,
                                4,
                                true,
                                145,
                                true,
                                127,
                                127,
                                PAD_Y,
                                STEP));
        assertTrue(plan320.enchantY() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(plan320.enchantMaxHeightPx() >= 0);
        assertTrue(plan320.runeY() >= 0);
        assertTrue(plan320.runeAvailHeightPx() >= 0);
    }

    @Test
    void creative640x360FourPotionsUsesLeftStackWithoutOverlapAndAlignsX() {
        int sw = 640;
        int sh = 360;
        int invWidth = 195;
        int invHeight = 136;
        int invLeft = (sw - invWidth) / 2;
        int invRight = invLeft + invWidth;
        int invTop = (sh - invHeight) / 2;
        Input input =
                new Input(
                        sw,
                        sh,
                        invLeft,
                        invRight,
                        invTop,
                        invHeight,
                        false,
                        4,
                        true,
                        145,
                        true,
                        127,
                        127,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(InventoryOverlayLayout.LEFT_PANEL_X, InventoryOverlayLayout.resolveRuneX(input, plan, 200));
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertTrue(plan.runeY() + 127 <= Math.max(40, sh - 36));
    }

    @Test
    void enchantPanelHeightPxReturnsZeroForNonPositiveAndMatchesScaledCeilPlusPadY() {
        int padY = InventoryOverlayLayout.ENCHANT_PAD_Y;
        assertEquals(5, padY);
        assertEquals(0, InventoryOverlayLayout.enchantPanelHeightPx(0, 9, 1.0f, padY));
        assertEquals(0, InventoryOverlayLayout.enchantPanelHeightPx(-1, 9, 1.0f, padY));
        assertEquals(19, InventoryOverlayLayout.enchantPanelHeightPx(1, 9, 1.0f, padY));
        assertEquals(145, InventoryOverlayLayout.enchantPanelHeightPx(15, 9, 1.0f, padY));
    }

    @Test
    void fitEnchantLinesHandlesFullFitTooShortSingleLineAndMultiLineTruncation() {
        int padY = InventoryOverlayLayout.ENCHANT_PAD_Y;
        List<String> lines = List.of("line1", "line2", "line3", "line4", "line5");

        assertTrue(InventoryOverlayLayout.fitEnchantLines(List.of(), 100, 9, 1.0f, padY).isEmpty());
        assertTrue(InventoryOverlayLayout.fitEnchantLines(null, 100, 9, 1.0f, padY).isEmpty());

        int fullHeight = InventoryOverlayLayout.enchantPanelHeightPx(lines.size(), 9, 1.0f, padY);
        assertEquals(lines, InventoryOverlayLayout.fitEnchantLines(lines, fullHeight, 9, 1.0f, padY));

        assertTrue(InventoryOverlayLayout.fitEnchantLines(lines, 18, 9, 1.0f, padY).isEmpty());

        List<String> singleLine =
                InventoryOverlayLayout.fitEnchantLines(lines, 19, 9, 1.0f, padY);
        assertEquals(List.of("...他 5 行"), singleLine);
        assertTrue(
                InventoryOverlayLayout.enchantPanelHeightPx(singleLine.size(), 9, 1.0f, padY)
                        <= 19);

        int multiMaxHeight = 37;
        List<String> multiLine =
                InventoryOverlayLayout.fitEnchantLines(lines, multiMaxHeight, 9, 1.0f, padY);
        assertEquals(List.of("line1", "line2", "...他 3 行"), multiLine);
        assertTrue(
                InventoryOverlayLayout.enchantPanelHeightPx(multiLine.size(), 9, 1.0f, padY)
                        <= multiMaxHeight);
    }

    @Test
    void solveTopBarButtonsAvoidsOverlapAcrossSurvivalRecipeBookCompactAndCreative() {
        // Survival 640x360 normal
        TopBarButtons survival640 =
                InventoryOverlayLayout.solveTopBarButtons(640, 360, (640 - INV_W) / 2, (360 - INV_H) / 2, INV_W, false);
        assertSurvivalTopBar(survival640, 640, 360, (360 - INV_H) / 2);

        // Survival 640x360 recipe book open
        int recipeInvLeft = (640 - INV_W) / 2 + 77;
        TopBarButtons survivalRecipe =
                InventoryOverlayLayout.solveTopBarButtons(640, 360, recipeInvLeft, (360 - INV_H) / 2, INV_W, false);
        assertSurvivalTopBar(survivalRecipe, 640, 360, (360 - INV_H) / 2);
        assertTrue(survivalRecipe.combatX() > survival640.combatX());

        // Survival 427x240 compact
        TopBarButtons survival427 =
                InventoryOverlayLayout.solveTopBarButtons(427, 240, (427 - INV_W) / 2, (240 - INV_H) / 2, INV_W, false);
        assertSurvivalTopBar(survival427, 427, 240, (240 - INV_H) / 2);

        // Creative 640x360
        int creativeW = 195;
        int creativeH = 136;
        int creativeTop640 = (360 - creativeH) / 2;
        TopBarButtons creative640 =
                InventoryOverlayLayout.solveTopBarButtons(640, 360, (640 - creativeW) / 2, creativeTop640, creativeW, true);
        assertCreativeTopBar(creative640, 640, 360, creativeTop640);

        // Creative 427x240 compact
        int creativeTop427 = (240 - creativeH) / 2;
        TopBarButtons creative427 =
                InventoryOverlayLayout.solveTopBarButtons(427, 240, (427 - creativeW) / 2, creativeTop427, creativeW, true);
        assertCreativeTopBar(creative427, 427, 240, creativeTop427);

        // Survival ultra-narrow sw=140 falls back to two non-overlapping rows
        TopBarButtons ultraNarrow140 =
                InventoryOverlayLayout.solveTopBarButtons(140, 240, -18, (240 - INV_H) / 2, INV_W, false);
        assertEquals(InventoryOverlayLayout.TOP_MARGIN, ultraNarrow140.toggleX());
        assertEquals(InventoryOverlayLayout.TOP_MARGIN, ultraNarrow140.combatX());
        assertTrue(ultraNarrow140.toggleY() + ultraNarrow140.toggleH() <= ultraNarrow140.combatY());
        assertTrue(ultraNarrow140.toggleX() + ultraNarrow140.toggleW() <= 140 - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(ultraNarrow140.combatX() + ultraNarrow140.combatW() <= 140 - InventoryOverlayLayout.TOP_MARGIN);

        // Survival sw=320 with negative invLeft=-20 clamps cleanly with 4px gap
        TopBarButtons leftShifted320 =
                InventoryOverlayLayout.solveTopBarButtons(320, 240, -20, (240 - INV_H) / 2, INV_W, false);
        assertTrue(leftShifted320.toggleX() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(leftShifted320.combatX() + leftShifted320.combatW() <= 320 - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(leftShifted320.toggleX() + leftShifted320.toggleW() + InventoryOverlayLayout.TOP_BUTTON_GAP <= leftShifted320.combatX());
        assertEquals(leftShifted320.toggleY(), leftShifted320.combatY());

        // Creative low-height 360x220 moves toggle beside inventory to avoid 28px top tab bar
        int creativeLeft360 = (360 - creativeW) / 2;
        int creativeTop220 = (220 - creativeH) / 2;
        TopBarButtons creativeLow360 =
                InventoryOverlayLayout.solveTopBarButtons(360, 220, creativeLeft360, creativeTop220, creativeW, true);
        assertTrue(creativeLow360.toggleX() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(creativeLow360.toggleY() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(creativeLow360.toggleX() + creativeLow360.toggleW() <= 360 - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(creativeLow360.toggleY() + creativeLow360.toggleH() <= 220 - InventoryOverlayLayout.TOP_MARGIN);
        boolean disjointFromTopTabs =
                creativeLow360.toggleX() + creativeLow360.toggleW() <= creativeLeft360
                        || creativeLow360.toggleX() >= creativeLeft360 + creativeW
                        || creativeLow360.toggleY() + creativeLow360.toggleH() <= creativeTop220 - InventoryOverlayLayout.CREATIVE_TOP_TAB_HEIGHT
                        || creativeLow360.toggleY() >= creativeTop220;
        assertTrue(disjointFromTopTabs);
    }

    private static void assertSurvivalTopBar(TopBarButtons b, int sw, int sh, int invTop) {
        assertEquals(InventoryOverlayLayout.STATS_TOGGLE_WIDTH, b.toggleW());
        assertEquals(InventoryOverlayLayout.TOP_BUTTON_HEIGHT, b.toggleH());
        assertEquals(InventoryOverlayLayout.COMBAT_TAB_WIDTH, b.combatW());
        assertEquals(InventoryOverlayLayout.TOP_BUTTON_HEIGHT, b.combatH());
        assertTrue(b.toggleX() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.toggleY() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.combatX() + b.combatW() <= sw - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.combatY() + b.combatH() <= sh - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.toggleX() + b.toggleW() + InventoryOverlayLayout.TOP_BUTTON_GAP <= b.combatX());
        assertEquals(b.toggleY(), b.combatY());
        assertTrue(b.toggleY() + b.toggleH() <= invTop);
    }

    private static void assertCreativeTopBar(TopBarButtons b, int sw, int sh, int invTop) {
        assertEquals(InventoryOverlayLayout.STATS_TOGGLE_WIDTH, b.toggleW());
        assertEquals(InventoryOverlayLayout.TOP_BUTTON_HEIGHT, b.toggleH());
        assertEquals(-1, b.combatX());
        assertEquals(-1, b.combatY());
        assertEquals(0, b.combatW());
        assertEquals(0, b.combatH());
        assertTrue(b.toggleX() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.toggleY() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.toggleX() + b.toggleW() <= sw - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.toggleY() + b.toggleH() <= sh - InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(b.toggleY() + b.toggleH() <= invTop - InventoryOverlayLayout.CREATIVE_TOP_TAB_HEIGHT);
    }

    @Test
    void inventoryInkColorsOnStonePanelMeetWcagAaContrast() {
        int[] inks = {
            McUiPalette.TEXT_TITLE,
            McUiPalette.TEXT_PRIMARY,
            McUiPalette.TEXT_PRICE_GOLD,
            McUiPalette.TEXT_SELL_GREEN,
            McUiPalette.TEXT_ACCENT_BLUE,
            McUiPalette.TEXT_DANGER
        };
        for (int fg : inks) {
            double ratio = McUiPalette.contrastRatio(fg, McUiPalette.PANEL_BG);
            assertTrue(ratio >= 4.5, "Contrast ratio below 4.5 for color 0x" + Integer.toHexString(fg) + ": " + ratio);
        }
    }
}

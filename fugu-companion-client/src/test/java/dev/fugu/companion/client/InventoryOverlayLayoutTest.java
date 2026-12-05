package dev.fugu.companion.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.InventoryOverlayLayout.Input;
import dev.fugu.companion.client.InventoryOverlayLayout.Plan;
import dev.fugu.companion.client.InventoryOverlayLayout.RunePlacement;
import java.util.List;
import org.junit.jupiter.api.Test;

class InventoryOverlayLayoutTest {
    private static final int INV_W = 176;
    private static final int INV_H = 166;
    private static final int PAD_Y = 4;
    private static final int STEP = 10;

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
        Plan plan = InventoryOverlayLayout.solve(standard640x360(0, false, true, 41, true, 138, 138));
        assertEquals(RunePlacement.RIGHT, plan.runePlacement());
        assertEquals(97, plan.enchantY());
        assertEquals(97, plan.runeY());
        assertFalse(plan.alignRuneLeftWithEnchant());
    }

    @Test
    void fourPotionsWithSmallEnchantStacksLeftWithinSoftBottom() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, false, true, 41, true, 138, 138));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(78, plan.enchantY());
        assertEquals(41, plan.enchantMaxHeightPx());
        assertEquals(125, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertEquals(263, plan.runeY() + 138);
    }

    @Test
    void fourPotionsWith05bFullGearFitsAboveInvBottomAndChatArea() {
        int invTop = (360 - INV_H) / 2;
        Input input = standard640x360(4, false, true, 113, true, 138, 138);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(6, plan.enchantY());
        assertEquals(113, plan.enchantMaxHeightPx());
        assertEquals(125, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(6, InventoryOverlayLayout.resolveRuneX(input, plan, 200));
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertEquals(263, plan.runeY() + 138);
        assertTrue(plan.runeY() + 138 <= invTop + INV_H);
        assertTrue(plan.runeY() + 138 <= 360 - 80);
    }

    @Test
    void fourPotionsWithLargeFullArmorEnchantShiftsEnchantUpToAvoidChatAndOverlap() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, false, true, 115, true, 138, 138));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(4, plan.enchantY());
        assertEquals(115, plan.enchantMaxHeightPx());
        assertEquals(125, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(263, plan.runeY() + 138);
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
    }

    @Test
    void fourPotionsWithHugeEnchantAndLargeRuneClampsAtTopMarginInsideHardBottom() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, false, true, 170, true, 158, 158));
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertEquals(InventoryOverlayLayout.TOP_MARGIN, plan.enchantY());
        assertEquals(170, plan.enchantMaxHeightPx());
        assertEquals(180, plan.runeY());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        int leftHardBottom = Math.max(40, 360 - 36);
        assertTrue(plan.runeY() + plan.runeAvailHeightPx() <= leftHardBottom);
        assertTrue(InventoryOverlayLayout.maxLinesForHeight(plan.runeAvailHeightPx(), PAD_Y, STEP) > 0);
    }

    @Test
    void noPotionsWithHugeSoloEnchantShiftsEnchantUpToSoftBottom() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(0, false, true, 220, true, 138, 138));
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
        assertEquals(100, plan.runeY());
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
        assertEquals(70, minInvLeft);
        Plan shown = InventoryOverlayLayout.solve(
                new Input(640, 360, minInvLeft, minInvLeft + INV_W, 97, INV_H, false, 0, true, 41, false, 0, 0, PAD_Y, STEP));
        assertEquals(97, shown.enchantY());
        assertTrue(shown.enchantMaxHeightPx() > 0);

        Plan hidden = InventoryOverlayLayout.solve(
                new Input(640, 360, minInvLeft - 1, minInvLeft - 1 + INV_W, 97, INV_H, false, 0, true, 41, false, 0, 0, PAD_Y, STEP));
        assertEquals(-1, hidden.enchantY());
        assertEquals(0, hidden.enchantMaxHeightPx());
    }

    @Test
    void recipeBookOpenSkipsEnchantAndLeftStackAndFallsBackRightAfterPotions() {
        Plan plan = InventoryOverlayLayout.solve(standard640x360(4, true, true, 115, true, 138, 138));
        assertEquals(-1, plan.enchantY());
        assertEquals(0, plan.enchantMaxHeightPx());
        assertEquals(RunePlacement.RIGHT_AFTER_POTIONS, plan.runePlacement());
        assertFalse(plan.alignRuneLeftWithEnchant());
    }

    @Test
    void noEnchantWithFourPotionsPlacesRuneAloneOnLeftUnalignedWithEnchant() {
        Input input = standard640x360(4, false, false, 0, true, 138, 138);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(-1, plan.enchantY());
        assertEquals(0, plan.enchantMaxHeightPx());
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertFalse(plan.alignRuneLeftWithEnchant());
        assertEquals(97, plan.runeY());
        int expectedX = Math.max(6, input.invLeft() - 120 - 6);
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
                        115,
                        true,
                        138,
                        138,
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
        int runeLeftH = 158;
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
                        113,
                        true,
                        158,
                        runeLeftH,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(6, InventoryOverlayLayout.resolveRuneX(input, plan, 200));
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertTrue(plan.runeY() + runeLeftH <= invTop + INV_H);
    }

    @Test
    void tinyScreen320x120WithNegativeInvTopClampsWithoutNegativeCoordsOrCrash() {
        int sw = 320;
        int sh = 120;
        int invLeft = (sw - INV_W) / 2;
        int invRight = invLeft + INV_W;
        int invTop = (sh - INV_H) / 2;
        assertEquals(-23, invTop);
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
                        113,
                        true,
                        138,
                        138,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertTrue(plan.enchantY() >= InventoryOverlayLayout.TOP_MARGIN);
        assertTrue(plan.enchantMaxHeightPx() >= 0);
        assertTrue(plan.runeY() >= 0);
        assertTrue(plan.runeAvailHeightPx() >= 0);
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
                        113,
                        true,
                        138,
                        138,
                        PAD_Y,
                        STEP);
        Plan plan = InventoryOverlayLayout.solve(input);
        assertEquals(RunePlacement.LEFT_STACK, plan.runePlacement());
        assertTrue(plan.alignRuneLeftWithEnchant());
        assertEquals(6, InventoryOverlayLayout.resolveRuneX(input, plan, 200));
        assertTrue(plan.enchantY() + plan.enchantMaxHeightPx() + InventoryOverlayLayout.STACK_GAP <= plan.runeY());
        assertTrue(plan.runeY() + 138 <= Math.max(40, sh - 36));
    }

    @Test
    void enchantPanelHeightPxReturnsZeroForNonPositiveAndMatchesScaledCeilPlusPadY() {
        int padY = InventoryOverlayLayout.ENCHANT_PAD_Y;
        assertEquals(0, InventoryOverlayLayout.enchantPanelHeightPx(0, 10, 0.7f, padY));
        assertEquals(0, InventoryOverlayLayout.enchantPanelHeightPx(-1, 10, 0.7f, padY));
        assertEquals(15, InventoryOverlayLayout.enchantPanelHeightPx(1, 10, 0.7f, padY));
        assertEquals(113, InventoryOverlayLayout.enchantPanelHeightPx(15, 10, 0.7f, padY));
    }

    @Test
    void fitEnchantLinesHandlesFullFitTooShortSingleLineAndMultiLineTruncation() {
        int padY = InventoryOverlayLayout.ENCHANT_PAD_Y;
        List<String> lines = List.of("line1", "line2", "line3", "line4", "line5");

        assertTrue(InventoryOverlayLayout.fitEnchantLines(List.of(), 100, 10, 0.7f, padY).isEmpty());
        assertTrue(InventoryOverlayLayout.fitEnchantLines(null, 100, 10, 0.7f, padY).isEmpty());

        int fullHeight = InventoryOverlayLayout.enchantPanelHeightPx(lines.size(), 10, 0.7f, padY);
        assertEquals(lines, InventoryOverlayLayout.fitEnchantLines(lines, fullHeight, 10, 0.7f, padY));

        assertTrue(InventoryOverlayLayout.fitEnchantLines(lines, 14, 10, 0.7f, padY).isEmpty());

        List<String> singleLine =
                InventoryOverlayLayout.fitEnchantLines(lines, 15, 10, 0.7f, padY);
        assertEquals(List.of("...他 5 行"), singleLine);
        assertTrue(
                InventoryOverlayLayout.enchantPanelHeightPx(singleLine.size(), 10, 0.7f, padY)
                        <= 15);

        int multiMaxHeight = 30;
        List<String> multiLine =
                InventoryOverlayLayout.fitEnchantLines(lines, multiMaxHeight, 10, 0.7f, padY);
        assertEquals(List.of("line1", "line2", "...他 3 行"), multiLine);
        assertTrue(
                InventoryOverlayLayout.enchantPanelHeightPx(multiLine.size(), 10, 0.7f, padY)
                        <= multiMaxHeight);
    }
}

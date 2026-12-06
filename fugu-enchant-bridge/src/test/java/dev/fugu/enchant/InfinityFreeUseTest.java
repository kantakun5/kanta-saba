package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/** B-131 PC-01: consumables only, no block/bucket refund, no move/split duplication. */
final class InfinityFreeUseTest {
    private static final boolean CONSUMABLE = true;

    @Test
    void freeUseIsConsumablesOnly() {
        assertTrue(InfinityUses.isConsumable(Material.BREAD, false, true));
        assertTrue(InfinityUses.isConsumable(Material.GOLDEN_APPLE, false, true));
        assertTrue(InfinityUses.isConsumable(Material.POTION, false, false));
        assertTrue(InfinityUses.isConsumable(Material.HONEY_BOTTLE, false, false));
        assertTrue(InfinityUses.isConsumable(Material.CHORUS_FRUIT, false, true));

        assertFalse(InfinityUses.isConsumable(Material.MILK_BUCKET, false, true));
        assertFalse(InfinityUses.isConsumable(Material.WATER_BUCKET, false, false));
        assertFalse(InfinityUses.isConsumable(Material.LAVA_BUCKET, false, false));
        assertFalse(InfinityUses.isConsumable(Material.CHEST, true, false));
        assertFalse(InfinityUses.isConsumable(Material.SHULKER_BOX, true, false));
        assertFalse(InfinityUses.isConsumable(Material.STONE, true, false));
        assertFalse(InfinityUses.isConsumable(Material.DIAMOND_SWORD, false, false));
        assertFalse(InfinityUses.isConsumable(Material.ARROW, false, false));
        assertFalse(InfinityUses.isConsumable(Material.AIR, false, false));
        assertFalse(InfinityUses.isConsumable(null, false, true));
    }

    @Test
    void ordinaryStackConsumeAddsOneBack() {
        assertEquals(
                InfinityUses.Refund.ADD_ONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 16, Material.BREAD, 15, 16, 15, 1, 1));
        assertEquals(
                InfinityUses.Refund.ADD_ONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 2, Material.BREAD, 1, 2, 1, 1, 1));
    }

    @Test
    void movedOrSplitStackIsRefused() {
        // Stack moved to another slot: hand is empty but the item count did not drop.
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 16, Material.AIR, 0, 16, 16, 1, 1));
        // Half the stack was split off before the refund tick.
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 16, Material.BREAD, 7, 16, 7, 1, 1));
        // Stack was refilled / merged in the same tick.
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 16, Material.BREAD, 16, 16, 16, 1, 1));
        // Another item replaced the hand.
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 1, Material.STONE, 1, 1, 0, 1, 0));
    }

    @Test
    void lastItemOnlyCreatesOneWhenExactlyOneWasConsumed() {
        assertEquals(
                InfinityUses.Refund.CREATE_ONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 1, Material.AIR, 0, 1, 0, 1, 0));
        // One other stack of bread exists, but the totals still prove one item was eaten.
        assertEquals(
                InfinityUses.Refund.CREATE_ONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 1, Material.AIR, 0, 33, 32, 2, 1));
        // Two items disappeared: not a plain consume.
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.BREAD, CONSUMABLE, 1, Material.AIR, 0, 2, 0, 2, 0));
    }

    @Test
    void bottleRemainderNeedsExactlyOneGeneratedBottle() {
        assertTrue(InfinityUses.bottleRemainderRefundAllowed(0, 1));
        assertTrue(InfinityUses.bottleRemainderRefundAllowed(1, 2));
        assertTrue(InfinityUses.bottleRemainderRefundAllowed(5, 6));
        // No generated bottle (full/dropped) or an unexpected change: refuse.
        assertFalse(InfinityUses.bottleRemainderRefundAllowed(1, 1));
        assertFalse(InfinityUses.bottleRemainderRefundAllowed(1, 3));
        assertFalse(InfinityUses.bottleRemainderRefundAllowed(0, 0));
        assertEquals(1, InfinityUses.firstPositiveSlot(new int[] {0, 2, 0}));
        assertEquals(2, InfinityUses.firstPositiveSlot(new int[] {0, 0, 3}));
        assertEquals(-1, InfinityUses.firstPositiveSlot(new int[] {0, 0, 0}));
    }

    @Test
    void honeyStackUsesTheSameAddOnePathAndBottleGate() {
        assertEquals(
                InfinityUses.Refund.ADD_ONE,
                InfinityUses.decideRefund(
                        Material.HONEY_BOTTLE,
                        CONSUMABLE,
                        16,
                        Material.HONEY_BOTTLE,
                        15,
                        16,
                        15,
                        1,
                        1));
        assertTrue(InfinityUses.bottleRemainderRefundAllowed(0, 1));
        // A full inventory that could not accept the vanilla bottle must not refund honey.
        assertFalse(InfinityUses.bottleRemainderRefundAllowed(0, 0));
    }

    @Test
    void potionRemainderIsReplacedOnlyWhenItWasOnePotion() {
        assertEquals(
                InfinityUses.Refund.REPLACE_REMAINDER,
                InfinityUses.decideRefund(
                        Material.POTION,
                        CONSUMABLE,
                        1,
                        Material.GLASS_BOTTLE,
                        1,
                        1,
                        0,
                        1,
                        0));
        // A stack of 2 leaves a bottle plus a potion: refuse instead of guessing.
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.POTION,
                        CONSUMABLE,
                        2,
                        Material.GLASS_BOTTLE,
                        1,
                        2,
                        1,
                        1,
                        1));
    }

    @Test
    void blocksAndBucketsAreNeverRefunded() {
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.STONE, false, 1, Material.AIR, 0, 1, 0, 1, 0));
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.WATER_BUCKET, false, 1, Material.AIR, 0, 1, 0, 1, 0));
        assertEquals(
                InfinityUses.Refund.NONE,
                InfinityUses.decideRefund(
                        Material.MILK_BUCKET, false, 1, Material.AIR, 0, 1, 0, 1, 0));
    }

    @Test
    void budgetCalculationsClampToInt() {
        assertEquals(0, InfinityUses.budget(0, 50));
        assertEquals(50, InfinityUses.budget(1, 50));
        assertEquals(102400, InfinityUses.budget(2048, 50));
        assertEquals(Integer.MAX_VALUE, InfinityUses.budget(Integer.MAX_VALUE, 50));
    }
}

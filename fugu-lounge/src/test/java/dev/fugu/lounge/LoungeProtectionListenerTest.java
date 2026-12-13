package dev.fugu.lounge;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

/**
 * Protection-decision tests.
 *
 * <p>Paper 26.2 cannot construct {@code new ItemStack(Material.*)} in a plain JVM unit test
 * (static initialization requires a running server / registry), and this module has no mocking
 * dependency. The handlers therefore delegate every decision to the boolean/token helpers
 * verified here; {@link LoungeItems#isLoungeItem(ItemStack)} itself is exercised through its
 * null path and the pure {@link LoungeItems#isLoungeItemToken(String)} it is built on.
 * Array literals below only create reference arrays (no ItemStack initialization).
 */
class LoungeProtectionListenerTest {

    @Test
    void isLoungeItemIsNullSafeAndTokenDetectionCoversFurnitureTypes() {
        assertFalse(LoungeItems.isLoungeItem(null));

        assertTrue(LoungeItems.isLoungeItemToken("billiards"));
        assertTrue(LoungeItems.isLoungeItemToken("darts"));
        assertTrue(LoungeItems.isLoungeItemToken("card_table"));
        assertTrue(LoungeItems.isLoungeItemToken("poker_table"));
        assertTrue(LoungeItems.isLoungeItemToken("roulette_table"));
        assertTrue(LoungeItems.isLoungeItemToken("blackjack_table"));
        assertTrue(LoungeItems.isLoungeItemToken("CARD_TABLE"));
        assertTrue(LoungeItems.isLoungeItemToken(" cards "));

        assertFalse(LoungeItems.isLoungeItemToken(null));
        assertFalse(LoungeItems.isLoungeItemToken(""));
        assertFalse(LoungeItems.isLoungeItemToken("   "));
        assertFalse(LoungeItems.isLoungeItemToken("stone"));
        assertFalse(LoungeItems.isLoungeItemToken("lifegame_table"));
    }

    @Test
    void craftBlockingCoversMatrixAndResult() {
        assertTrue(LoungeProtectionListener.shouldBlockCraft(true, false));
        assertTrue(LoungeProtectionListener.shouldBlockCraft(false, true));
        assertTrue(LoungeProtectionListener.shouldBlockCraft(true, true));
        assertFalse(LoungeProtectionListener.shouldBlockCraft(false, false));

        // The handler feeds these booleans from containsLoungeItem(...) / isLoungeItem(...);
        // both are null-safe without any ItemStack instance.
        assertFalse(LoungeProtectionListener.containsLoungeItem(null));
        assertFalse(LoungeProtectionListener.containsLoungeItem(new ItemStack[0]));
        assertFalse(LoungeProtectionListener.containsLoungeItem(new ItemStack[] {null, null}));
        assertTrue(LoungeProtectionListener.shouldBlockCraft(
                LoungeProtectionListener.containsLoungeItem(new ItemStack[] {null}),
                LoungeItems.isLoungeItemToken("darts")));
    }

    @Test
    void furnaceBurnBlocking() {
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceBurn(true));
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceBurn(false));
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceBurn(
                LoungeItems.isLoungeItemToken("roulette_table")));
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceBurn(
                LoungeItems.isLoungeItemToken(null)));
    }

    @Test
    void furnaceClickBlockingCoversPlacementShiftAndHotbarSwapButAllowsRescuePickup() {
        // Cursor furniture into any furnace slot (fuel or smelting).
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(true, true, false, false, true, false, false));
        // Hotbar number-key swap of furniture into a furnace slot.
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(true, true, false, false, false, true, false));
        // Shift-click furniture from the player inventory into the furnace view.
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(true, false, true, true, false, false, false));
        // Plain pickup of furniture into the cursor (bottom inventory) is allowed.
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceClick(true, false, false, true, false, false, false));
        // Non-furnace inventories are never blocked by this rule.
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceClick(false, true, true, true, true, true, true));
        // Rescue: taking furniture back out of a furnace slot with an empty-handed cursor.
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceClick(true, true, false, true, false, false, false));
        // Token-driven composition, as the click handler computes it.
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(
                true, true, false, false, LoungeItems.isLoungeItemToken("blackjack_table"), false, false));
        // F-key offhand swap (SWAP_OFFHAND) into a furnace slot is blocked; into the
        // player inventory (bottom) it is not a furnace placement.
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(true, true, false, false, false, false, true));
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceClick(true, false, false, false, false, false, true));
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceClick(
                true, true, false, false, false, false, LoungeItems.isLoungeItemToken("roulette_table")));
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceClick(
                false, true, false, false, false, false, true));
    }

    @Test
    void furnaceDragHopperMoveAndOffHandBlocking() {
        assertTrue(LoungeProtectionListener.shouldBlockFurnaceDrag(true, true, true));
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceDrag(true, false, true));
        assertFalse(LoungeProtectionListener.shouldBlockFurnaceDrag(false, true, true));

        assertTrue(LoungeProtectionListener.shouldBlockInventoryMove(true));
        assertFalse(LoungeProtectionListener.shouldBlockInventoryMove(false));
        assertTrue(LoungeProtectionListener.shouldBlockInventoryMove(
                LoungeItems.isLoungeItemToken("poker_table")));

        assertTrue(LoungeProtectionListener.shouldBlockOffHandInteract(EquipmentSlot.OFF_HAND, true));
        assertFalse(LoungeProtectionListener.shouldBlockOffHandInteract(EquipmentSlot.HAND, true));
        assertFalse(LoungeProtectionListener.shouldBlockOffHandInteract(EquipmentSlot.OFF_HAND, false));
        assertFalse(LoungeProtectionListener.shouldBlockOffHandInteract(null, true));
        assertTrue(LoungeProtectionListener.shouldBlockOffHandInteract(
                EquipmentSlot.OFF_HAND, LoungeItems.isLoungeItemToken("billiards")));
    }
}

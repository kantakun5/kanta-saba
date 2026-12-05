package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.inventory.EquipmentSlot;
import org.junit.jupiter.api.Test;

class BagProtectRulesTest {
    @Test
    void externalContainerBlocksNumberKeyAndOffhandSwapRegardlessOfClickedInventory() {
        // NUMBER_KEY with filled bag in hotbar: blocked whether clicking top, bottom, or outside.
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, false, true, false, false, false, true, false));
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, false, false, true, false, false, true, false));
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, false, false, false, false, false, true, false));
        // NUMBER_KEY with non-filled hotbar item and non-filled current item is allowed.
        assertFalse(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, false, true, false, false, false, false, false));

        // SWAP_OFFHAND with filled bag in off-hand: blocked whether clicking top or bottom.
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.SWAP_OFFHAND, InventoryAction.HOTBAR_SWAP, false, true, false, false, false, false, true));
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.SWAP_OFFHAND, InventoryAction.HOTBAR_SWAP, false, false, true, false, false, false, true));
        assertFalse(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.SWAP_OFFHAND, InventoryAction.HOTBAR_SWAP, false, true, false, false, false, false, false));

        // Shift-click & cursor placement checks.
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY, true, false, true, true, false, false, false));
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.LEFT, InventoryAction.PLACE_ALL, false, true, false, false, true, false, false));
        assertTrue(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.DOUBLE_CLICK, InventoryAction.COLLECT_TO_CURSOR, false, true, false, false, true, false, false));
        assertFalse(BagProtectRules.shouldDenyExternalContainerClick(
                ClickType.LEFT, InventoryAction.PICKUP_ALL, false, true, false, false, true, false, false));
    }

    @Test
    void bundleClickProtectionBlocksOverlapButAllowsNormalMove() {
        // Normal place into empty slot & pick up with empty cursor remain allowed.
        assertFalse(BagProtectRules.shouldCancelBundleClick(
                ClickType.LEFT, InventoryAction.PLACE_ALL, true, false, true, true, false));
        assertFalse(BagProtectRules.shouldCancelBundleClick(
                ClickType.LEFT, InventoryAction.PICKUP_ALL, true, true, false, false, true));
        // Right-click in player inventory with empty cursor passes to BagInteractListener.
        assertFalse(BagProtectRules.shouldCancelBundleClick(
                ClickType.RIGHT, InventoryAction.PICKUP_HALF, true, true, false, false, true));
        // Right-click in external container with empty cursor is blocked.
        assertTrue(BagProtectRules.shouldCancelBundleClick(
                ClickType.RIGHT, InventoryAction.PICKUP_HALF, false, true, false, false, true));

        // Clicking a bag with a non-empty item on cursor (LEFT or RIGHT) is blocked.
        assertTrue(BagProtectRules.shouldCancelBundleClick(
                ClickType.LEFT, InventoryAction.SWAP_WITH_CURSOR, true, true, false, false, false));
        assertTrue(BagProtectRules.shouldCancelBundleClick(
                ClickType.RIGHT, InventoryAction.PICKUP_SOME_INTO_BUNDLE, true, true, false, false, false));

        // Clicking a non-empty slot with a bag on cursor (LEFT or RIGHT) is blocked.
        assertTrue(BagProtectRules.shouldCancelBundleClick(
                ClickType.LEFT, InventoryAction.PLACE_ALL_INTO_BUNDLE, true, false, true, false, false));
        assertTrue(BagProtectRules.shouldCancelBundleClick(
                ClickType.RIGHT, InventoryAction.PLACE_SOME_INTO_BUNDLE, true, false, true, false, false));

        // Bag onto bag is blocked.
        assertTrue(BagProtectRules.shouldCancelBundleClick(
                ClickType.LEFT, InventoryAction.PLACE_ALL_INTO_BUNDLE, true, true, true, false, false));

        // Explicit bundle InventoryActions are always blocked when a bag is involved.
        for (InventoryAction action : new InventoryAction[] {
            InventoryAction.PICKUP_FROM_BUNDLE,
            InventoryAction.PICKUP_ALL_INTO_BUNDLE,
            InventoryAction.PICKUP_SOME_INTO_BUNDLE,
            InventoryAction.PLACE_FROM_BUNDLE,
            InventoryAction.PLACE_ALL_INTO_BUNDLE,
            InventoryAction.PLACE_SOME_INTO_BUNDLE
        }) {
            assertTrue(BagProtectRules.shouldCancelBundleClick(
                    ClickType.RIGHT, action, true, true, false, false, true));
            assertFalse(BagProtectRules.shouldCancelBundleClick(
                    ClickType.RIGHT, action, true, false, false, false, false));
        }
    }

    @Test
    void interactUseOnlyCancelsOffhandAndSneakRightClickBlock() {
        assertFalse(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.HAND, Action.RIGHT_CLICK_AIR, false));
        assertFalse(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.HAND, Action.RIGHT_CLICK_AIR, true));
        assertFalse(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK, false));
        assertTrue(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.HAND, Action.RIGHT_CLICK_BLOCK, true));

        assertTrue(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.OFF_HAND, Action.RIGHT_CLICK_AIR, false));
        assertTrue(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.OFF_HAND, Action.RIGHT_CLICK_BLOCK, false));
        assertTrue(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.OFF_HAND, Action.RIGHT_CLICK_BLOCK, true));
        assertFalse(BagProtectRules.shouldCancelInteractUseOnly(
                EquipmentSlot.HAND, Action.LEFT_CLICK_BLOCK, true));
    }

    @Test
    void frameCheckMatchesUsedHandAndTopTypesClassifyExternalContainers() {
        assertTrue(BagProtectRules.isUsedHandFilledBag(EquipmentSlot.HAND, true, false));
        assertFalse(BagProtectRules.isUsedHandFilledBag(EquipmentSlot.HAND, false, true));
        assertTrue(BagProtectRules.isUsedHandFilledBag(EquipmentSlot.OFF_HAND, false, true));
        assertFalse(BagProtectRules.isUsedHandFilledBag(EquipmentSlot.OFF_HAND, true, false));

        assertTrue(BagProtectRules.isPlayerTopTypeName("CRAFTING"));
        assertTrue(BagProtectRules.isPlayerTopTypeName("PLAYER"));
        assertFalse(BagProtectRules.isPlayerTopTypeName("CHEST"));
        assertFalse(BagProtectRules.isPlayerTopTypeName("BARREL"));
        assertFalse(BagProtectRules.isPlayerTopTypeName("WORKBENCH"));
        assertFalse(BagProtectRules.isPlayerTopTypeName("SHULKER_BOX"));
        assertFalse(BagProtectRules.isPlayerTopTypeName("DECORATED_POT"));
        assertFalse(BagProtectRules.isPlayerTopTypeName(null));
        assertFalse(BagProtectRules.isPlayerTopTypeName(""));
    }
}

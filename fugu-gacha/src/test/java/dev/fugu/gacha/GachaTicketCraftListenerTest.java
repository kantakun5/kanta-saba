package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.NamespacedKey;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.junit.jupiter.api.Test;

class GachaTicketCraftListenerTest {
    @Test
    void matchesOnlyTicketUpgradeAndDowngradeRecipeKeys() {
        NamespacedKey upgrade = NamespacedKey.fromString("fugugacha:gacha_ticket_upgrade");
        NamespacedKey downgrade = NamespacedKey.fromString("fugugacha:gacha_ticket_downgrade");
        NamespacedKey other = NamespacedKey.fromString("minecraft:paper");

        assertTrue(GachaTicketCraftListener.matchesTicketRecipeKey(upgrade, upgrade, downgrade));
        assertTrue(GachaTicketCraftListener.matchesTicketRecipeKey(downgrade, upgrade, downgrade));
        assertFalse(GachaTicketCraftListener.matchesTicketRecipeKey(other, upgrade, downgrade));
        assertFalse(GachaTicketCraftListener.matchesTicketRecipeKey(null, upgrade, downgrade));

        GachaTicketCraftListener listener = new GachaTicketCraftListener(null, upgrade, downgrade);
        assertFalse(listener.shouldCancelCrafter(null));
    }

    @Test
    void singleCraftPlacementGuardsBlockedActionsAndOccupiedSlots() {
        assertTrue(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.LEFT, InventoryAction.PICKUP_ALL, true, false, false));
        assertTrue(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.RIGHT, InventoryAction.PICKUP_HALF, false, true, false));
        assertFalse(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.LEFT, InventoryAction.PICKUP_ALL, false, false, false));
        assertFalse(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.LEFT, InventoryAction.NOTHING, true, true, true));

        assertTrue(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, true, false, true));
        assertFalse(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, true, false, false));
        assertFalse(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.SWAP_OFFHAND, InventoryAction.HOTBAR_SWAP, true, false, false));

        assertTrue(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.DROP, InventoryAction.DROP_ONE_SLOT, true, false, false));
        assertFalse(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.DROP, InventoryAction.DROP_ONE_SLOT, false, true, true));
        assertFalse(
                GachaTicketCraftListener.canPlaceSingleOutput(
                        ClickType.MIDDLE, InventoryAction.CLONE_STACK, true, false, true));
    }
}

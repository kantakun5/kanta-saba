package dev.fugu.bags;

import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.EquipmentSlot;

/** Pure policy checks for backpack container, vanilla bundle, and crafting protection. */
public final class BagProtectRules {
    private BagProtectRules() {}

    public static boolean isPlayerTopType(InventoryType type) {
        return type != null && isPlayerTopTypeName(type.name());
    }

    public static boolean isPlayerTopTypeName(String typeName) {
        return "CRAFTING".equals(typeName) || "PLAYER".equals(typeName);
    }

    public static boolean isBundleAction(InventoryAction action) {
        if (action == null) {
            return false;
        }
        return action == InventoryAction.PICKUP_FROM_BUNDLE
                || action == InventoryAction.PICKUP_ALL_INTO_BUNDLE
                || action == InventoryAction.PICKUP_SOME_INTO_BUNDLE
                || action == InventoryAction.PLACE_FROM_BUNDLE
                || action == InventoryAction.PLACE_ALL_INTO_BUNDLE
                || action == InventoryAction.PLACE_SOME_INTO_BUNDLE;
    }

    public static boolean isPickupOnlyAction(InventoryAction action) {
        return action == InventoryAction.PICKUP_ALL
                || action == InventoryAction.PICKUP_HALF
                || action == InventoryAction.PICKUP_ONE
                || action == InventoryAction.PICKUP_SOME;
    }

    /**
     * Blocks vanilla Material.BUNDLE insertion/ejection when a FuguBag overlaps a non-empty stack
     * or triggers a bundle InventoryAction, while keeping normal empty-slot placement/pickup working.
     */
    public static boolean shouldCancelBundleClick(
            ClickType click,
            InventoryAction action,
            boolean playerTop,
            boolean currentIsBag,
            boolean cursorIsBag,
            boolean currentEmpty,
            boolean cursorEmpty) {
        if (!currentIsBag && !cursorIsBag) {
            return false;
        }
        if (isBundleAction(action)) {
            return true;
        }
        if ((currentIsBag && !cursorEmpty) || (cursorIsBag && !currentEmpty)) {
            return click == ClickType.LEFT || click == ClickType.RIGHT || click == ClickType.CREATIVE;
        }
        if (!playerTop && click == ClickType.RIGHT && currentIsBag && cursorEmpty) {
            return true;
        }
        return false;
    }

    /**
     * Blocks moving a filled FuguBag into an external container across click, shift, hotbar swap,
     * and off-hand swap paths.
     */
    public static boolean shouldDenyExternalContainerClick(
            ClickType click,
            InventoryAction action,
            boolean shiftClick,
            boolean clickedIsTop,
            boolean clickedIsPlayerInv,
            boolean currentIsFilledBag,
            boolean cursorIsFilledBag,
            boolean hotbarIsFilledBag,
            boolean offHandIsFilledBag) {
        if (click == ClickType.NUMBER_KEY && hotbarIsFilledBag) {
            return true;
        }
        if (click == ClickType.SWAP_OFFHAND && offHandIsFilledBag) {
            return true;
        }
        if ((shiftClick || action == InventoryAction.MOVE_TO_OTHER_INVENTORY)
                && clickedIsPlayerInv
                && currentIsFilledBag) {
            return true;
        }
        if (clickedIsTop && cursorIsFilledBag && !isPickupOnlyAction(action)) {
            return true;
        }
        if (click != null && click.isKeyboardClick() && currentIsFilledBag && clickedIsPlayerInv) {
            return true;
        }
        return false;
    }

    /**
     * Returns true when right-clicking with a FuguBag should be cancelled without opening the GUI
     * (e.g. off-hand use or sneak-right-clicking a block such as a decorated pot).
     */
    public static boolean shouldCancelInteractUseOnly(
            EquipmentSlot hand, Action action, boolean sneaking) {
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return false;
        }
        if (hand != EquipmentSlot.HAND) {
            return true;
        }
        return action == Action.RIGHT_CLICK_BLOCK && sneaking;
    }

    public static boolean isUsedHandFilledBag(
            EquipmentSlot hand, boolean mainHandFilled, boolean offHandFilled) {
        return hand == EquipmentSlot.OFF_HAND ? offHandFilled : mainHandFilled;
    }
}

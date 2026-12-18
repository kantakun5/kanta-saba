package dev.fugu.tv.furniture;

import java.util.EnumSet;
import java.util.Set;
import org.bukkit.event.inventory.InventoryAction;

/**
 * Pure barrier decisions for the Paper 26.2 furniture barrier table.
 * Companion guarantee scope is limited to the isolated 6-JAR configuration;
 * non-bundled plugins (VanishingCurse/RaidDeath/DeathKeep listeners) are out of scope.
 */
public final class TvBarrierPolicy {

    public static final Set<InventoryAction> BUNDLE_ACTIONS = EnumSet.of(
            InventoryAction.PICKUP_FROM_BUNDLE,
            InventoryAction.PICKUP_ALL_INTO_BUNDLE,
            InventoryAction.PICKUP_SOME_INTO_BUNDLE,
            InventoryAction.PLACE_FROM_BUNDLE,
            InventoryAction.PLACE_ALL_INTO_BUNDLE,
            InventoryAction.PLACE_SOME_INTO_BUNDLE);

    private TvBarrierPolicy() {}

    public static boolean isBundleAction(InventoryAction action) {
        return action != null && BUNDLE_ACTIONS.contains(action);
    }

    /**
     * @param fenceB live PLACE/PICKUP in flight for this player (full freeze)
     * @param externalTop top inventory is an external GUI (not CRAFTING/PLAYER)
     * @param anySourceTv any of current/cursor/hotbar/offhand (click) sources is a TV item
     * @param bundleTvCombo a bundle/TV combination is involved in any source
     * @param inTopCrafting clicked top 2x2 crafting area
     * @param dropAction DROP/CONTROL_DROP/window-border/drop inventory action
     */
    public static boolean clickShouldCancel(boolean fenceB, boolean externalTop, boolean anySourceTv,
            boolean bundleTvCombo, boolean inTopCrafting, boolean dropAction) {
        if (fenceB) {
            return true;
        }
        if (bundleTvCombo) {
            return true;
        }
        if (anySourceTv && (externalTop || inTopCrafting || dropAction)) {
            return true;
        }
        return false;
    }

    /** Drag sources: oldCursor, cursor, newItems values. */
    public static boolean dragShouldCancel(boolean fenceB, boolean externalTop, boolean anySourceTv,
            boolean bundleTvCombo, boolean touchesTopCrafting) {
        if (fenceB || bundleTvCombo) {
            return true;
        }
        return anySourceTv && (externalTop || touchesTopCrafting);
    }

    /** Recipe-book auto-placement: fence B or possession of any TV item (incl. bundle contents). */
    public static boolean recipeBookShouldCancel(boolean fenceB, boolean possessesTv) {
        return fenceB || possessesTv;
    }

    /** Entity handoff with either hand in use. */
    public static boolean entityHandoffShouldCancel(boolean fenceB, boolean handTv, boolean offHandTv, boolean otherHandTv) {
        return fenceB || handTv || offHandTv || otherHandTv;
    }

    /** Full-inventory pickup guard: cursor holds TV and no free normal slot. */
    public static boolean groundPickupShouldCancel(boolean cursorTv, boolean hasFreeNormalSlot) {
        return cursorTv && !hasFreeNormalSlot;
    }

    /** Wooden-shelf interaction: any TV tool in hotbar 0..8 or fence B forces DENY. */
    public static boolean shelfInteractionShouldDeny(boolean clickedWoodenShelf, boolean hotbarHasTv, boolean fenceB) {
        return clickedWoodenShelf && (hotbarHasTv || fenceB);
    }

    public static boolean inputBlockShouldDeny(String blockMaterialName) {
        if (blockMaterialName == null) {
            return false;
        }
        return switch (blockMaterialName) {
            case "CAMPFIRE", "SOUL_CAMPFIRE", "DECORATED_POT", "CHISELED_BOOKSHELF",
                    "JUKEBOX", "COMPOSTER", "RESPAWN_ANCHOR" -> true;
            default -> false;
        };
    }

    /**
     * Input-block DENY is scoped to TV-relevant interactions only: the player must
     * hold a TV item in main/off hand or be inside fence B, so unrelated players'
     * normal campfire/pot/bookshelf/jukebox use is never blocked.
     */
    public static boolean inputBlockShouldDeny(String blockMaterialName,
            boolean handOrOffHandTv, boolean fenceB) {
        return inputBlockShouldDeny(blockMaterialName) && (handOrOffHandTv || fenceB);
    }
}

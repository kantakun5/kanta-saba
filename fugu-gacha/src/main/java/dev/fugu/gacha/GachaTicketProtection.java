package dev.fugu.gacha;

import java.util.Set;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;

/**
 * B-248 ticket consumption protection (B222-D104 / G4-M19-05): a physical ticket stack (normal
 * STRING PDC or type-corrupted PDC candidate) must never be consumed by workbench/crafter
 * automation, anvil/cartography/grindstone/loom/smithing/stonecutter stations, furnace fuel,
 * hopper/dropper/dispenser transport, or merchant input slots 0/1. Plain paper (no ticket PDC
 * key) is unaffected. The legitimate 9-to-1 / 1-to-9 workbench exchange is validated separately
 * at {@code HIGHEST} before any message/FX/LifeNotes side effect.
 */
public final class GachaTicketProtection {
    /**
     * Top-inventory type names whose slots consume their inputs. Names (not enum constants) keep
     * this class initializable without a running server registry; callers pass
     * {@code inventoryType.name()}.
     */
    public static final Set<String> PROTECTED_TOP_TYPE_NAMES =
            Set.of(
                    "ANVIL",
                    "CARTOGRAPHY",
                    "GRINDSTONE",
                    "LOOM",
                    "SMITHING",
                    "STONECUTTER",
                    "MERCHANT",
                    "FURNACE",
                    "BLAST_FURNACE",
                    "SMOKER",
                    "CRAFTER");

    /** Automation transfer type names (source or destination side). */
    public static final Set<String> PROTECTED_TRANSFER_TYPE_NAMES =
            Set.of("HOPPER", "DROPPER", "DISPENSER");

    public static boolean isProtectedTopType(InventoryType topType) {
        return topType != null && PROTECTED_TOP_TYPE_NAMES.contains(topType.name());
    }

    public static boolean isProtectedTopTypeName(String topTypeName) {
        return topTypeName != null && PROTECTED_TOP_TYPE_NAMES.contains(topTypeName);
    }

    public static boolean isProtectedTransferTypeName(String typeName) {
        return typeName != null && PROTECTED_TRANSFER_TYPE_NAMES.contains(typeName);
    }

    private GachaTicketProtection() {}

    public static boolean isTicketCandidate(ItemStack stack) {
        return GachaTicketPdc.isTicketCandidate(stack);
    }

    public static boolean containsTicketCandidate(ItemStack... stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (isTicketCandidate(stack)) {
                return true;
            }
        }
        return false;
    }

    /** Click/drag into a protected top inventory while holding or touching a ticket stack. */
    public static boolean shouldBlockTopInventoryInteraction(
            InventoryType topType, ItemStack cursor, ItemStack currentItem) {
        return shouldBlockTopInventoryInteraction(
                topType == null ? null : topType.name(), cursor, currentItem);
    }

    public static boolean shouldBlockTopInventoryInteraction(
            String topTypeName, ItemStack cursor, ItemStack currentItem) {
        if (!isProtectedTopTypeName(topTypeName)) {
            return false;
        }
        return containsTicketCandidate(cursor, currentItem);
    }

    /** Automation (hopper/dropper/dispenser) transfer involving a ticket stack on either side. */
    public static boolean shouldBlockTransfer(
            InventoryType sourceType, InventoryType destinationType, ItemStack item) {
        return shouldBlockTransfer(
                sourceType == null ? null : sourceType.name(),
                destinationType == null ? null : destinationType.name(),
                item);
    }

    public static boolean shouldBlockTransfer(
            String sourceTypeName, String destinationTypeName, ItemStack item) {
        if (!isTicketCandidate(item)) {
            return false;
        }
        return (isProtectedTransferTypeName(sourceTypeName) || isProtectedTopTypeName(sourceTypeName))
                || (isProtectedTransferTypeName(destinationTypeName)
                        || isProtectedTopTypeName(destinationTypeName));
    }

    /** Merchant purchase where either ingredient slot (0/1) holds a ticket candidate. */
    public static boolean shouldBlockMerchantTrade(ItemStack ingredient0, ItemStack ingredient1) {
        return containsTicketCandidate(ingredient0, ingredient1);
    }

    /** Furnace fuel slot candidate. */
    public static boolean shouldBlockFurnaceFuel(ItemStack fuel) {
        return isTicketCandidate(fuel);
    }

    /**
     * Workbench matrix guard: a matrix containing any ticket candidate is only allowed when it is
     * a confirmed uniform-9 upgrade or single downgrade (both computed from STRING-PDC rarities,
     * so corrupted PDC candidates never qualify).
     */
    public static boolean shouldBlockWorkbenchMatrix(ItemStack[] matrix) {
        if (!containsTicketCandidate(matrix)) {
            return false;
        }
        return GachaTicketUpgrade.resultFromMatrix(matrix).isEmpty()
                && GachaTicketUpgrade.downgradeFromMatrix(matrix).isEmpty();
    }
}

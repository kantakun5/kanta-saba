package dev.fugu.signshop;

import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Rejects backpack bags ({@code fugu:bag_instance} PDC regardless of FuguBags plugin state) and
 * non-empty containers (Shulker boxes, bundles, block-state containers) in sign shops (H-18).
 */
final class ShopItemRules {
    static final NamespacedKey BAG_INSTANCE_KEY = NamespacedKey.fromString("fugu:bag_instance");

    private ShopItemRules() {}

    static boolean hasBagPdc(PersistentDataContainerView pdc) {
        return pdc != null && BAG_INSTANCE_KEY != null && pdc.has(BAG_INSTANCE_KEY);
    }

    static boolean isProhibited(boolean hasBagPdc, boolean hasNonEmptyContainer) {
        return hasBagPdc || hasNonEmptyContainer;
    }

    static String rejectReason(boolean hasBagPdc, boolean hasNonEmptyContainer) {
        if (hasBagPdc) {
            return "バッグは看板店で扱えません";
        }
        if (hasNonEmptyContainer) {
            return "中身のあるコンテナ（シュルカー/バンドル等）は看板店で扱えません";
        }
        return null;
    }

    static String rejectReason(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        boolean bag = hasBagPdc(meta.getPersistentDataContainer());
        boolean nonEmptyContainer = hasContainerContents(meta);
        return rejectReason(bag, nonEmptyContainer);
    }

    static boolean hasContainerContents(ItemMeta meta) {
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof Container container) {
                return hasNonEmpty(container.getInventory().getContents());
            }
            if (blockMeta.getBlockState() instanceof InventoryHolder holder) {
                return hasNonEmpty(holder.getInventory().getContents());
            }
        }
        return false;
    }

    private static boolean hasNonEmpty(ItemStack[] contents) {
        if (contents == null) {
            return false;
        }
        for (ItemStack inner : contents) {
            if (inner != null && !inner.getType().isAir() && inner.getAmount() > 0) {
                return true;
            }
        }
        return false;
    }
}

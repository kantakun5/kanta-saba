package dev.fugu.trade;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/** Softdepend on FuguBags. Class refs to bag types are only reached when that plugin is enabled. */
final class BagSoftDep {
    private BagSoftDep() {}

    static boolean available() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
        return plugin != null && plugin.isEnabled();
    }

    static boolean isBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isBag(stack);
    }

    static boolean isFilledBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isFilledBag(stack);
    }

    static boolean isEmptyBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isEmptyBag(stack);
    }

    static boolean containerHasContents(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta bundle) {
            return bundle.hasItems();
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof org.bukkit.block.Container container) {
                for (ItemStack inner : container.getInventory().getContents()) {
                    if (inner != null && !inner.getType().isAir() && inner.getAmount() > 0) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean isBackpackJukebox(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        for (org.bukkit.NamespacedKey key : meta.getPersistentDataContainer().getKeys()) {
            if (TradeItemRules.BACKPACK_JUKEBOX_PDC_KEY.equals(key.getKey())) {
                return true;
            }
        }
        return false;
    }

    static String rejectReason(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        boolean backpackJukebox = isBackpackJukebox(stack);
        boolean bag = isBag(stack);
        boolean filledBag = bag && isFilledBag(stack);
        boolean nestedName = TradeItemRules.isShulkerOrBundleName(stack.getType().name());
        boolean nestedContents = containerHasContents(stack);
        return TradeItemRules.rejectReason(
                bag, filledBag, nestedName, nestedContents, backpackJukebox);
    }

    private static dev.fugu.bags.BagQueryService service() {
        if (!available()) {
            return null;
        }
        return Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
    }
}

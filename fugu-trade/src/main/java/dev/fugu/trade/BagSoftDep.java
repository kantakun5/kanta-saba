package dev.fugu.trade;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

/** Softdepend on FuguBags. Class refs to bag types are only reached when that plugin is enabled. */
final class BagSoftDep {
    private static final NamespacedKey BAG_INSTANCE_KEY = NamespacedKey.fromString("fugu:bag_instance");

    private BagSoftDep() {}

    static boolean available() {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("FuguBags");
        return plugin != null && plugin.isEnabled();
    }

    static boolean hasBagPdc(PersistentDataContainerView pdc) {
        return pdc != null && BAG_INSTANCE_KEY != null && pdc.has(BAG_INSTANCE_KEY);
    }

    static boolean hasBagPdc(ItemStack stack) {
        if (stack == null || isAir(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null && hasBagPdc(meta.getPersistentDataContainer());
    }

    static boolean isBag(ItemStack stack) {
        var svc = service();
        if (svc != null) {
            return svc.isBag(stack);
        }
        return hasBagPdc(stack);
    }

    static boolean isFilledBag(ItemStack stack) {
        var svc = service();
        if (svc != null) {
            return svc.isFilledBag(stack);
        }
        return hasBagPdc(stack);
    }

    static boolean isEmptyBag(ItemStack stack) {
        var svc = service();
        return svc != null && svc.isEmptyBag(stack);
    }

    static boolean containerHasContents(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return false;
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                return true;
            }
            if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                if (blockMeta.getBlockState() instanceof org.bukkit.block.Container container) {
                    for (ItemStack inner : container.getInventory().getContents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                } else if (blockMeta.getBlockState() instanceof InventoryHolder holder) {
                    for (ItemStack inner : holder.getInventory().getContents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        }
        try {
            if (stack.hasData(DataComponentTypes.CONTAINER)) {
                ItemContainerContents contents = stack.getData(DataComponentTypes.CONTAINER);
                if (contents != null) {
                    for (ItemStack inner : contents.contents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        try {
            if (stack.hasData(DataComponentTypes.BUNDLE_CONTENTS)) {
                BundleContents bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
                if (bundle != null) {
                    for (ItemStack inner : bundle.contents()) {
                        if (inner != null && !isAir(inner.getType()) && inner.getAmount() > 0) {
                            return true;
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Ignore stacks or test doubles without Paper data components.
        }
        return false;
    }

    static String rejectReason(ItemStack stack) {
        if (stack == null || isAir(stack.getType())) {
            return null;
        }
        // Boss residue (B-251) fails closed before any bag-service lookup.
        if (hasBossResidue(stack)) {
            return TradeItemRules.rejectReason(false, false, false, false, true);
        }
        boolean bag = isBag(stack);
        boolean filledBag = bag && isFilledBag(stack);
        boolean nestedContents = containerHasContents(stack);
        boolean nestedName = TradeItemRules.isShulkerOrBundleName(stack.getType().name()) || nestedContents;
        return TradeItemRules.rejectReason(bag, filledBag, nestedName, nestedContents);
    }

    private static boolean isAir(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    static boolean hasBossResidue(ItemStack stack) {
        return TradeItemRules.hasBossResidue(stack);
    }

    private static dev.fugu.bags.BagQueryService service() {
        if (!available()) {
            return null;
        }
        return Bukkit.getServicesManager().load(dev.fugu.bags.BagQueryService.class);
    }
}

package dev.fugu.bags;

import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Container items that cannot go inside a backpack (D-036 nested ban). */
public final class NestedContainers {
    private NestedContainers() {}

    public static boolean isContainer(ItemStack stack) {
        if (stack == null || BagCurseRules.isAir(stack.getType())) {
            return false;
        }
        if (isContainerMaterial(stack.getType())) {
            return true;
        }
        if (!stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta) {
            return true;
        }
        if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
            if (blockMeta.getBlockState() instanceof Container) {
                return true;
            }
            return blockMeta.getBlockState() instanceof InventoryHolder;
        }
        return false;
    }

    public static boolean isContainerMaterial(Material material) {
        if (BagCurseRules.isAir(material)) {
            return false;
        }
        return isContainerMaterialName(material.name());
    }

    static boolean isContainerMaterialName(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        if (name.endsWith("SHULKER_BOX")) {
            return true;
        }
        if (name.equals("BUNDLE") || name.endsWith("_BUNDLE")) {
            return true;
        }
        return switch (name) {
            case "CHEST",
                    "TRAPPED_CHEST",
                    "BARREL",
                    "ENDER_CHEST",
                    "DISPENSER",
                    "DROPPER",
                    "HOPPER",
                    "FURNACE",
                    "BLAST_FURNACE",
                    "SMOKER",
                    "BREWING_STAND",
                    "CRAFTER",
                    "DECORATED_POT",
                    "CHEST_MINECART",
                    "HOPPER_MINECART" -> true;
            default -> false;
        };
    }
}

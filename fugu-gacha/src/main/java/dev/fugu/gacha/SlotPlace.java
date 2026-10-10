package dev.fugu.gacha;

import org.bukkit.Material;

/** Which blocks can sit under a cabinet, and which can be overwritten when placing. */
public final class SlotPlace {
    private SlotPlace() {}

    public static boolean isLiquid(Material material) {
        if (material == null) {
            return false;
        }
        return material == Material.WATER
                || material == Material.LAVA
                || material == Material.BUBBLE_COLUMN
                || material == Material.KELP
                || material == Material.KELP_PLANT
                || material == Material.SEAGRASS
                || material == Material.TALL_SEAGRASS;
    }

    /** Air, grass, flowers, snow layer — safe to replace with the cabinet. */
    public static boolean isReplaceable(Material material) {
        if (material == null || material.isAir()) {
            return true;
        }
        if (isLiquid(material)) {
            return false;
        }
        if (!material.isSolid()) {
            return true;
        }
        String name = material.name();
        return "SNOW".equals(name)
                || "MOSS_CARPET".equals(name)
                || name.endsWith("_CARPET")
                || "PINK_PETALS".equals(name)
                || "LEAF_LITTER".equals(name);
    }

    public static boolean isBase(Material material) {
        return material != null && material.isSolid() && !isLiquid(material);
    }
}

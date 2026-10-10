package dev.fugu.rpg.jobskill;

import org.bukkit.Material;

/** Block families for gatherer job skills. */
public final class JobSkillMaterials {
    private JobSkillMaterials() {}

    public static boolean isLog(Material material) {
        if (material == null) {
            return false;
        }
        String n = material.name();
        if (n.equals("MANGROVE_ROOTS") || n.equals("MUDDY_MANGROVE_ROOTS")) {
            return false;
        }
        return n.endsWith("_LOG") || n.endsWith("_STEM") || n.endsWith("_WOOD") || n.endsWith("_HYPHAE");
    }

    public static boolean isLeaf(Material material) {
        if (material == null) {
            return false;
        }
        String n = material.name();
        return n.endsWith("_LEAVES")
                || n.equals("NETHER_WART_BLOCK")
                || n.equals("WARPED_WART_BLOCK")
                || n.equals("SHROOMLIGHT")
                || n.equals("MANGROVE_ROOTS");
    }

    public static boolean isOre(Material material) {
        if (material == null) {
            return false;
        }
        String n = material.name();
        return n.endsWith("_ORE") || n.equals("ANCIENT_DEBRIS");
    }

    public static boolean isDiggable(Material material) {
        if (material == null) {
            return false;
        }
        return switch (material) {
            case DIRT,
                    GRASS_BLOCK,
                    DIRT_PATH,
                    COARSE_DIRT,
                    ROOTED_DIRT,
                    PODZOL,
                    MYCELIUM,
                    MOSS_BLOCK,
                    MUD,
                    SAND,
                    RED_SAND,
                    GRAVEL,
                    CLAY,
                    SOUL_SAND,
                    SOUL_SOIL -> true;
            default -> false;
        };
    }

    /** Same tree species (oak log ↔ stripped oak wood). */
    public static String woodFamily(Material material) {
        if (material == null) {
            return "";
        }
        return material
                .name()
                .replace("STRIPPED_", "")
                .replace("_LOG", "")
                .replace("_WOOD", "")
                .replace("_STEM", "")
                .replace("_HYPHAE", "");
    }

    public static boolean sameWoodFamily(Material a, Material b) {
        return isLog(a) && isLog(b) && woodFamily(a).equals(woodFamily(b));
    }
}

package dev.fugu.qol.feature.creeper;

import java.util.Locale;
import java.util.Set;

/** The fixed natural-24 material list (§4.2): exactly these 24, nothing else. */
public final class NaturalMaterials {

    public static final Set<String> NATURAL_24 =
            Set.of(
                    "GRASS_BLOCK",
                    "DIRT",
                    "COARSE_DIRT",
                    "PODZOL",
                    "ROOTED_DIRT",
                    "MYCELIUM",
                    "MUD",
                    "CLAY",
                    "STONE",
                    "DEEPSLATE",
                    "ANDESITE",
                    "DIORITE",
                    "GRANITE",
                    "TUFF",
                    "CALCITE",
                    "DRIPSTONE_BLOCK",
                    "SANDSTONE",
                    "RED_SANDSTONE",
                    "TERRACOTTA",
                    "MOSS_BLOCK",
                    "NETHERRACK",
                    "BLACKSTONE",
                    "BASALT",
                    "END_STONE");

    private NaturalMaterials() {}

    public static String bare(String materialOrBlockData) {
        if (materialOrBlockData == null) {
            return "";
        }
        String s = materialOrBlockData.trim().toUpperCase(Locale.ROOT);
        int colon = s.lastIndexOf(':');
        if (colon >= 0 && colon + 1 < s.length()) {
            s = s.substring(colon + 1);
        }
        int bracket = s.indexOf('[');
        if (bracket >= 0) {
            s = s.substring(0, bracket);
        }
        return s;
    }

    public static boolean isNatural24(String materialOrBlockData) {
        return NATURAL_24.contains(bare(materialOrBlockData));
    }

    public static boolean isAir(String materialOrBlockData) {
        String b = bare(materialOrBlockData);
        return b.equals("AIR") || b.equals("CAVE_AIR") || b.equals("VOID_AIR");
    }
}

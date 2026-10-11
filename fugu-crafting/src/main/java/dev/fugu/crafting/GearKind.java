package dev.fugu.crafting;

import java.util.Locale;

enum GearKind {
    SWORD,
    AXE,
    PICKAXE,
    SHOVEL,
    HOE,
    MACE,
    SPEAR,
    BOW,
    CROSSBOW,
    HELMET,
    CHESTPLATE,
    LEGGINGS,
    BOOTS,
    OTHER;

    boolean craftTarget() {
        return this != OTHER;
    }

    static GearKind fromMaterialName(String name) {
        String normalized = normalize(name);
        if (normalized.isEmpty() || normalized.startsWith("LEGACY_")) {
            return OTHER;
        }
        if (normalized.equals("MACE")) {
            return MACE;
        }
        if (normalized.equals("BOW")) {
            return BOW;
        }
        if (normalized.equals("CROSSBOW")) {
            return CROSSBOW;
        }
        if (normalized.endsWith("_PICKAXE")) {
            return PICKAXE;
        }
        if (normalized.endsWith("_SHOVEL")) {
            return SHOVEL;
        }
        if (normalized.endsWith("_HOE")) {
            return HOE;
        }
        if (normalized.endsWith("_SPEAR")) {
            return SPEAR;
        }
        if (normalized.endsWith("_AXE")) {
            return AXE;
        }
        if (normalized.endsWith("_SWORD")) {
            return SWORD;
        }
        if (normalized.endsWith("_HELMET")) {
            return HELMET;
        }
        if (normalized.endsWith("_CHESTPLATE")) {
            return CHESTPLATE;
        }
        if (normalized.endsWith("_LEGGINGS")) {
            return LEGGINGS;
        }
        if (normalized.endsWith("_BOOTS")) {
            return BOOTS;
        }
        return OTHER;
    }

    private static String normalize(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        int colon = name.lastIndexOf(':');
        String bare = colon >= 0 ? name.substring(colon + 1) : name;
        return bare.trim().toUpperCase(Locale.ROOT);
    }
}

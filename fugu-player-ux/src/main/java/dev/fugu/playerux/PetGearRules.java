package dev.fugu.playerux;

import org.bukkit.Material;

/** Which materials may sit in each pet gear slot. */
public final class PetGearRules {
    private PetGearRules() {}

    public static boolean accepts(PetGearSlot slot, Material material) {
        if (slot == null || material == null) {
            return false;
        }
        return acceptsName(slot, material.name());
    }

    public static boolean acceptsName(PetGearSlot slot, String materialName) {
        if (slot == null || materialName == null || materialName.endsWith("AIR")) {
            return false;
        }
        return switch (slot) {
            case HEAD -> materialName.endsWith("_HELMET");
            case CHEST -> materialName.endsWith("_CHESTPLATE");
            case LEGS -> materialName.endsWith("_LEGGINGS");
            case WEAPON -> "MACE".equals(materialName)
                    || materialName.endsWith("_SWORD")
                    || (materialName.endsWith("_AXE") && !materialName.endsWith("_PICKAXE"))
                    || materialName.endsWith("_SPEAR");
        };
    }

    public static PetGearSlot slotForName(String materialName) {
        for (PetGearSlot slot : PetGearSlot.values()) {
            if (acceptsName(slot, materialName)) {
                return slot;
            }
        }
        return null;
    }

    public static PetGearSlot slotFor(Material material) {
        if (material == null) {
            return null;
        }
        return slotForName(material.name());
    }
}

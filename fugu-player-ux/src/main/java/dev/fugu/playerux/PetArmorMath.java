package dev.fugu.playerux;

import org.bukkit.Material;

/**
 * Pet armor is additive percent reduction, then capped. It does not change how the pet looks.
 * Piece values come from config; missing materials contribute 0.
 */
public final class PetArmorMath {
    private PetArmorMath() {}

    public static String family(Material material) {
        if (material == null) {
            return null;
        }
        return familyName(material.name());
    }

    public static String familyName(String materialName) {
        if (materialName == null) {
            return null;
        }
        if (materialName.startsWith("LEATHER_")) {
            return "leather";
        }
        if (materialName.startsWith("GOLDEN_")) {
            return "gold";
        }
        if (materialName.startsWith("CHAINMAIL_")) {
            return "chainmail";
        }
        if (materialName.startsWith("IRON_")) {
            return "iron";
        }
        if (materialName.startsWith("DIAMOND_")) {
            return "diamond";
        }
        if (materialName.startsWith("NETHERITE_")) {
            return "netherite";
        }
        if (materialName.startsWith("COPPER_")) {
            return "copper";
        }
        if (materialName.startsWith("TURTLE_")) {
            return "turtle";
        }
        return null;
    }

    public static double piece(PetGearSettings settings, Material material, PetGearSlot slot) {
        if (material == null) {
            return 0;
        }
        return pieceNamed(settings, material.name(), slot);
    }

    public static double pieceNamed(PetGearSettings settings, String materialName, PetGearSlot slot) {
        if (settings == null
                || slot == null
                || slot == PetGearSlot.WEAPON
                || materialName == null
                || !PetGearRules.acceptsName(slot, materialName)) {
            return 0;
        }
        double value = settings.percent(familyName(materialName), slot.configKey());
        if (value < 0) {
            return 0;
        }
        return Math.min(100, value);
    }

    public static double total(double head, double chest, double legs, double maxPercent) {
        double sum = Math.max(0, head) + Math.max(0, chest) + Math.max(0, legs);
        double max = maxPercent;
        if (max < 0) {
            max = 0;
        }
        if (max > 100) {
            max = 100;
        }
        return Math.min(sum, max);
    }

    public static double reducedDamage(double damage, double percent) {
        if (!Double.isFinite(damage) || damage <= 0 || !Double.isFinite(percent) || percent <= 0) {
            return Math.max(0, damage);
        }
        double clamped = Math.min(100, percent);
        return damage * (1.0d - clamped / 100.0d);
    }
}

package dev.fugu.playerux;

import org.bukkit.Material;

/**
 * Vanilla armor points and toughness, then protection. Each EPF point removes 4% of the damage
 * that got through the armor, the total is capped at 20, and the cut stops at 80%. The random
 * roll is not used.
 * A pet wears head, chest, and legs only. Craft affixes do not change this number.
 */
public final class PetArmorMath {
    private PetArmorMath() {}

    public record Stats(double points, double toughness) {
        public static final Stats ZERO = new Stats(0, 0);

        public Stats {
            if (!Double.isFinite(points) || points < 0) {
                points = 0;
            }
            if (!Double.isFinite(toughness) || toughness < 0) {
                toughness = 0;
            }
        }
    }

    public static Stats vanilla(Material material) {
        if (material == null) {
            return Stats.ZERO;
        }
        return vanillaNamed(material.name());
    }

    public static Stats vanillaNamed(String materialName) {
        if (materialName == null || materialName.endsWith("AIR")) {
            return Stats.ZERO;
        }
        double points = pointsNamed(materialName);
        double toughness = toughnessNamed(materialName);
        if (points <= 0 && toughness <= 0) {
            return Stats.ZERO;
        }
        return new Stats(points, toughness);
    }

    /**
     * Damage left after armor points and toughness.
     * {@code 1 - min(20, max(armor/5, armor - damage/(2+toughness/4))) / 25}.
     */
    public static double afterArmor(double damage, double armor, double toughness) {
        if (!Double.isFinite(damage) || damage <= 0) {
            return Double.isFinite(damage) ? Math.max(0, damage) : 0;
        }
        if (!Double.isFinite(armor) || armor <= 0) {
            return damage;
        }
        double t = Double.isFinite(toughness) && toughness > 0 ? toughness : 0;
        double denom = 2.0d + t / 4.0d;
        double points = Math.min(20.0d, Math.max(armor / 5.0d, armor - damage / denom));
        return damage * (1.0d - points / 25.0d);
    }

    /** Protection after armor. {@code epf} is capped at 20. */
    public static double afterMagic(double damage, int epf) {
        if (!Double.isFinite(damage) || damage <= 0) {
            return Double.isFinite(damage) ? Math.max(0, damage) : 0;
        }
        if (epf <= 0) {
            return damage;
        }
        int capped = Math.min(epf, 20);
        return damage * (1.0d - capped / 25.0d);
    }

    private static double pointsNamed(String name) {
        if ("TURTLE_HELMET".equals(name)) {
            return 2;
        }
        int piece = pieceIndex(name);
        if (piece < 0) {
            return 0;
        }
        double[] row =
                switch (family(name)) {
                    case "leather" -> new double[] {1, 3, 2, 1};
                    case "copper" -> new double[] {2, 4, 3, 1};
                    case "gold", "chainmail" -> new double[] {2, 5, 3, 1};
                    case "iron" -> new double[] {2, 6, 5, 2};
                    case "diamond", "netherite" -> new double[] {3, 8, 6, 3};
                    default -> null;
                };
        return row == null ? 0 : row[piece];
    }

    private static double toughnessNamed(String name) {
        if (pieceIndex(name) < 0) {
            return 0;
        }
        return switch (family(name)) {
            case "diamond" -> 2;
            case "netherite" -> 3;
            default -> 0;
        };
    }

    /** Helmet, chestplate, leggings, boots. */
    private static int pieceIndex(String name) {
        if (name.endsWith("_HELMET")) {
            return 0;
        }
        if (name.endsWith("_CHESTPLATE")) {
            return 1;
        }
        if (name.endsWith("_LEGGINGS")) {
            return 2;
        }
        if (name.endsWith("_BOOTS")) {
            return 3;
        }
        return -1;
    }

    private static String family(String name) {
        if (name.startsWith("LEATHER_")) {
            return "leather";
        }
        if (name.startsWith("COPPER_")) {
            return "copper";
        }
        if (name.startsWith("GOLDEN_")) {
            return "gold";
        }
        if (name.startsWith("CHAINMAIL_")) {
            return "chainmail";
        }
        if (name.startsWith("IRON_")) {
            return "iron";
        }
        if (name.startsWith("DIAMOND_")) {
            return "diamond";
        }
        if (name.startsWith("NETHERITE_")) {
            return "netherite";
        }
        return "";
    }
}

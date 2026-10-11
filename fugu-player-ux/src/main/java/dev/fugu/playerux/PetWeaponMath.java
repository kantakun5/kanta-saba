package dev.fugu.playerux;

import org.bukkit.Material;

/**
 * Weapon bonus is a fraction of the sword or axe attack damage (the tooltip value, which is the
 * item's attack-damage attribute plus the player's base 1). Sharpness is not included. Durability
 * is not reduced.
 */
public final class PetWeaponMath {
    private PetWeaponMath() {}

    public static double bonus(double attackDamage, double fraction) {
        if (!Double.isFinite(attackDamage) || attackDamage <= 0 || !Double.isFinite(fraction) || fraction <= 0) {
            return 0;
        }
        return attackDamage * fraction;
    }

    public static double appliedBonus(double attackDamage, double fraction, boolean speciesApplies) {
        if (!speciesApplies) {
            return 0;
        }
        return bonus(attackDamage, fraction);
    }

    /**
     * Tooltip attack damage from attribute modifiers. {@code addNumber} is the sum of ADD_NUMBER,
     * {@code addScalar} is ADD_SCALAR (multiplied by the base 1), and {@code multiplyProduct} starts
     * at 1 and is multiplied by each (1 + MULTIPLY_SCALAR_1).
     */
    public static double tooltipFromModifiers(double addNumber, double addScalar, double multiplyProduct) {
        if (addNumber == 0 && addScalar == 0 && multiplyProduct == 1.0d) {
            return 0;
        }
        double product = Double.isFinite(multiplyProduct) ? multiplyProduct : 1;
        double base = 1.0d;
        double value = base + addNumber;
        value += base * addScalar;
        value *= product;
        if (!Double.isFinite(value) || value <= 0) {
            return 0;
        }
        return value;
    }

    /** Java Edition tooltip attack damage for vanilla swords and axes, including copper. */
    public static double vanillaTooltip(Material material) {
        if (material == null) {
            return 0;
        }
        return switch (material) {
            case WOODEN_SWORD, GOLDEN_SWORD -> 4;
            case STONE_SWORD, COPPER_SWORD -> 5;
            case IRON_SWORD -> 6;
            case DIAMOND_SWORD -> 7;
            case NETHERITE_SWORD -> 8;
            case WOODEN_AXE, GOLDEN_AXE -> 7;
            case STONE_AXE, COPPER_AXE, IRON_AXE, DIAMOND_AXE -> 9;
            case NETHERITE_AXE -> 10;
            default -> 0;
        };
    }
}

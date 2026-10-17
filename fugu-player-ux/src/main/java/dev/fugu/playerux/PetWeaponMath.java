package dev.fugu.playerux;

import org.bukkit.Material;

/**
 * Weapon bonus is the tooltip attack (the item's attack attribute plus the base 1), plus
 * Sharpness and target Smite or Bane of Arthropods, then the craft {@code attack} percent.
 * {@code weapon-damage-fraction} scales that total and defaults to 1. Fire Aspect is not added.
 * Durability is not reduced.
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

    /** Java 1.9 Sharpness is {@code level * 0.5 + 0.5}. Smite and Bane are {@code 2.5} per level. */
    public static double enchantBonus(int sharpness, int smite, int bane, boolean undead, boolean arthropod) {
        double extra = 0;
        if (sharpness > 0) {
            extra += sharpness * 0.5d + 0.5d;
        }
        if (undead && smite > 0) {
            extra += smite * 2.5d;
        }
        if (arthropod && bane > 0) {
            extra += bane * 2.5d;
        }
        return extra;
    }

    /**
     * {@code (attack + enchant) * (1 + attackPercent/100) * fraction}. The attack percent comes
     * from {@code affix_body} and is not already inside {@code attackDamage}.
     */
    public static double outgoing(
            double attackDamage,
            int sharpness,
            int smite,
            int bane,
            boolean undead,
            boolean arthropod,
            int attackPercent,
            double fraction) {
        if (!Double.isFinite(attackDamage) || attackDamage <= 0) {
            return 0;
        }
        double sum = attackDamage + enchantBonus(sharpness, smite, bane, undead, arthropod);
        if (attackPercent > 0) {
            sum *= 1.0d + attackPercent / 100.0d;
        }
        return bonus(sum, fraction);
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

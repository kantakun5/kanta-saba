package dev.fugu.playerux;

import org.bukkit.Material;

/**
 * Weapon bonus is the tooltip attack (the item's attack attribute plus the base 1), plus
 * Sharpness and target Smite or Bane of Arthropods, then the craft {@code attack} percent.
 * {@code weapon-damage-fraction} scales that total and defaults to 1. Fire Aspect is not added.
 * Durability is not reduced.
 */
public final class PetWeaponMath {
    public static final int MAX_ENCHANT_LEVEL = 2048;
    public static final double MAX_ENCHANT_BONUS_DAMAGE = 12_000.0d;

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
        int clampedSharpness = clampEnchantLevel(sharpness);
        int clampedSmite = clampEnchantLevel(smite);
        int clampedBane = clampEnchantLevel(bane);
        double extra = 0;
        if (clampedSharpness > 0) {
            extra += clampedSharpness * 0.5d + 0.5d;
        }
        if (undead && clampedSmite > 0) {
            extra += clampedSmite * 2.5d;
        }
        if (arthropod && clampedBane > 0) {
            extra += clampedBane * 2.5d;
        }
        return Math.min(MAX_ENCHANT_BONUS_DAMAGE, extra);
    }

    static int clampEnchantLevel(int level) {
        if (level <= 0) {
            return 0;
        }
        return Math.min(MAX_ENCHANT_LEVEL, level);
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

    /** Java Edition tooltip attack damage for vanilla swords, axes, mace, and spears, including copper. */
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
            case MACE -> 6;
            case WOODEN_SPEAR, GOLDEN_SPEAR -> 2;
            case STONE_SPEAR, COPPER_SPEAR -> 3;
            case IRON_SPEAR -> 4;
            case DIAMOND_SPEAR -> 5;
            case NETHERITE_SPEAR -> 6;
            default -> 0;
        };
    }
}

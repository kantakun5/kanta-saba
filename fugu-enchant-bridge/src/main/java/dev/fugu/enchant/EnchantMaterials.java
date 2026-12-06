package dev.fugu.enchant;

import org.bukkit.Material;

/**
 * Registry-free material checks.
 *
 * <p>{@link Material#isAir()} and friends need a running server registry. Bridge policy helpers
 * use identity checks so the same code can be exercised by plain JUnit tests.
 */
final class EnchantMaterials {
    private EnchantMaterials() {}

    static boolean isAir(Material type) {
        return type == null
                || type == Material.AIR
                || type == Material.CAVE_AIR
                || type == Material.VOID_AIR;
    }
}

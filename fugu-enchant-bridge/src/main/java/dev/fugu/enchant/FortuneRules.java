package dev.fugu.enchant;

import org.bukkit.Material;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.BlockData;

/**
 * Pure Fortune anti-duplication filters (H-34):
 *
 * <ul>
 *   <li>Unripe {@link Ageable} crops ({@code age < maxAge}) never receive Bridge Fortune drops.
 *   <li>{@code SEA_PICKLE}, {@code GLOWSTONE} (when player-placed or self-dropping), and all
 *       player-placed blocks never receive Bridge Fortune drops.
 *   <li>Non-crop blocks never multiply self-drops ({@code dropType == brokenBlockType}).
 * </ul>
 */
public final class FortuneRules {
    private FortuneRules() {}

    public static boolean canApplyBridgeFortune(
            Material type, BlockData data, boolean playerPlaced) {
        boolean ageable = data instanceof Ageable;
        int age = ageable ? ((Ageable) data).getAge() : 0;
        int maxAge = ageable ? ((Ageable) data).getMaximumAge() : 0;
        return canApplyBridgeFortune(type, ageable, age, maxAge, playerPlaced);
    }

    static boolean isAir(Material m) {
        return m == null
                || m == Material.AIR
                || m == Material.CAVE_AIR
                || m == Material.VOID_AIR
                || m == Material.LEGACY_AIR;
    }

    static boolean canApplyBridgeFortune(
            Material type, boolean isAgeable, int age, int maxAge, boolean playerPlaced) {
        if (isAir(type)) {
            return false;
        }
        if (playerPlaced) {
            return false;
        }
        if (type == Material.SEA_PICKLE) {
            return false;
        }
        if (!VanillaFortuneBlocks.affects(type)) {
            return false;
        }
        if (isAgeable && age < maxAge) {
            return false;
        }
        return true;
    }

    public static boolean canMultiplyDrop(
            Material brokenBlockType, boolean isAgeableCrop, Material dropType) {
        if (isAir(brokenBlockType) || isAir(dropType)) {
            return false;
        }
        if (brokenBlockType == Material.SEA_PICKLE || dropType == Material.SEA_PICKLE) {
            return false;
        }
        if (dropType == Material.GLOWSTONE) {
            return false;
        }
        if (!isAgeableCrop && dropType == brokenBlockType) {
            return false;
        }
        return true;
    }
}

package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Silk Touch Bridge helpers (B-131 PC-06).
 *
 * <p>Only blocks that vanilla itself would return with Silk Touch are handled by the Bridge. The
 * check asks the server's own loot tables with a probe tool carrying vanilla Silk Touch 1; the
 * Bridge never adds an arbitrary block allow-list.
 */
public final class SilkMining {
    private SilkMining() {}

    /**
     * Chance to run overworld chest ticket lottery. Linear: Lv100 → 0.01% ({@code 0.0001}), Lv2048
     * → 0.2048%. Clamped to 1.0 so a future formula change cannot exceed certainty.
     */
    public static double chestProcChance(int soft) {
        if (soft <= 0) {
            return 0.0;
        }
        return Math.min(1.0, soft * 0.000001);
    }

    /** Same as {@link #chestProcChance(int)} in percent units (Lv100 → 0.01, Lv2048 → 0.2048). */
    public static double chestProcChancePercent(int soft) {
        return chestProcChance(soft) * 100.0;
    }

    /**
     * True when the vanilla silk probe returns at least one item of the broken block's own type.
     * Budding amethyst (no drops even with silk) and other non-silk blocks return false.
     */
    static boolean isVanillaSilkTarget(Material brokenType, Collection<Material> dropTypes) {
        if (EnchantMaterials.isAir(brokenType)) {
            return false;
        }
        if (dropTypes == null || dropTypes.isEmpty()) {
            return false;
        }
        for (Material drop : dropTypes) {
            if (drop == brokenType) {
                return true;
            }
        }
        return false;
    }

    /**
     * Vanilla's own silk drop for this block, or {@code null} when vanilla would not return the
     * block itself (Bridge must then leave the break alone). Never drops a block that vanilla
     * cannot silk-collect.
     */
    static ItemStack vanillaSilkDrop(Block block, Player player) {
        if (block == null) {
            return null;
        }
        Material type = block.getType();
        if (EnchantMaterials.isAir(type)) {
            return null;
        }
        ItemStack tool =
                player == null
                        ? new ItemStack(Material.AIR)
                        : player.getInventory().getItemInMainHand();
        ItemStack probe = tool == null ? new ItemStack(Material.AIR) : tool.clone();
        if (!probe.getType().isAir()) {
            probe.addUnsafeEnchantment(Enchantment.SILK_TOUCH, 1);
        }
        Collection<ItemStack> drops;
        try {
            drops = block.getDrops(probe, player);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
        List<Material> types = new ArrayList<>(drops.size());
        for (ItemStack drop : drops) {
            if (drop != null && !drop.getType().isAir()) {
                types.add(drop.getType());
            }
        }
        if (!isVanillaSilkTarget(type, types)) {
            return null;
        }
        for (ItemStack drop : drops) {
            if (drop != null && drop.getType() == type) {
                ItemStack one = drop.clone();
                one.setAmount(1);
                return one;
            }
        }
        return null;
    }
}

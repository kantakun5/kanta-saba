package dev.fugu.enchant;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Armor + main + off hand stacks that may carry bridged enchants. */
public final class EnchantGearSlots {
    private EnchantGearSlots() {}

    public static List<ItemStack> allRelevant(Player player) {
        List<ItemStack> out = new ArrayList<>(6);
        for (ItemStack armor : player.getInventory().getArmorContents()) {
            if (EnchantLevels.hasAny(armor)) {
                out.add(armor);
            }
        }
        ItemStack main = player.getInventory().getItemInMainHand();
        ItemStack off = player.getInventory().getItemInOffHand();
        if (EnchantLevels.hasAny(main)) {
            out.add(main);
        }
        if (EnchantLevels.hasAny(off)) {
            out.add(off);
        }
        return out;
    }

    public static int sumBridge(Player player, org.bukkit.enchantments.Enchantment enchantment) {
        return EnchantHands.gearPower(player, enchantment, EnchantSoftCaps.DEFAULT_SOFT_CAP);
    }
}
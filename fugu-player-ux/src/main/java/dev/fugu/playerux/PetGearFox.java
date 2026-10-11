package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Fox;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Foxes show the stored weapon in the vanilla main hand. That copy is marked and must not enter
 * the world: the pet's PDC is the only real stack.
 */
public final class PetGearFox {
    private PetGearFox() {}

    public static void sync(Fox fox, ItemStack weapon, NamespacedKey visualKey, boolean dropForeign) {
        if (fox == null || visualKey == null) {
            return;
        }
        EntityEquipment equipment = fox.getEquipment();
        if (equipment == null) {
            return;
        }
        ItemStack hand = equipment.getItemInMainHand();
        if (weapon == null || weapon.isEmpty()) {
            if (isVisual(hand, visualKey)) {
                equipment.setItemInMainHand(null, true);
                equipment.setDropChance(EquipmentSlot.HAND, 0f);
            }
            fox.setCanPickupItems(true);
            return;
        }
        ItemStack visual = mark(weapon, visualKey);
        if (isVisual(hand, visualKey) && hand.isSimilar(visual)) {
            equipment.setDropChance(EquipmentSlot.HAND, 0f);
            fox.setCanPickupItems(false);
            return;
        }
        if (hand != null && !hand.isEmpty() && !isVisual(hand, visualKey) && !hand.isSimilar(weapon) && dropForeign) {
            fox.getWorld().dropItemNaturally(fox.getLocation(), hand.clone());
        }
        equipment.setItemInMainHand(visual, true);
        equipment.setDropChance(EquipmentSlot.HAND, 0f);
        fox.setCanPickupItems(false);
    }

    public static boolean isVisual(ItemStack stack, NamespacedKey visualKey) {
        if (stack == null || stack.isEmpty() || visualKey == null || !stack.hasItemMeta()) {
            return false;
        }
        Byte flag = stack.getItemMeta().getPersistentDataContainer().get(visualKey, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public static ItemStack mark(ItemStack source, NamespacedKey visualKey) {
        ItemStack copy = source.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        meta.getPersistentDataContainer().set(visualKey, PersistentDataType.BYTE, (byte) 1);
        copy.setItemMeta(meta);
        return copy;
    }

    public static void removeReleasedCopies(List<ItemStack> drops, List<ItemStack> gear, NamespacedKey visualKey) {
        if (drops == null) {
            return;
        }
        drops.removeIf(item -> isVisual(item, visualKey));
        if (gear == null) {
            return;
        }
        for (ItemStack piece : gear) {
            if (piece == null || piece.isEmpty()) {
                continue;
            }
            for (int i = 0; i < drops.size(); i++) {
                ItemStack drop = drops.get(i);
                if (drop != null && drop.isSimilar(piece)) {
                    drops.remove(i);
                    break;
                }
            }
        }
    }

    public static List<ItemStack> nonempty(ItemStack[] gear) {
        List<ItemStack> out = new ArrayList<>();
        if (gear == null) {
            return out;
        }
        for (ItemStack stack : gear) {
            if (stack != null && !stack.isEmpty()) {
                out.add(stack);
            }
        }
        return out;
    }
}

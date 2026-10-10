package dev.fugu.bags;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Reads bag slots on the main thread into the pure counter's slot list. */
final class BagHoldingsSlots {
    private BagHoldingsSlots() {}

    static List<BagHoldingsCount.Slot> read(BagInstance bag) {
        if (bag == null) {
            return List.of();
        }
        List<BagHoldingsCount.Slot> slots = new ArrayList<>();
        for (int i = 0; i < bag.slotCount(); i++) {
            BagSlot slot = bag.slot(i);
            if (slot == null || slot.isEmpty()) {
                continue;
            }
            BagHoldingsCount.Slot line = fromStack(slot.prototype(), slot.count());
            if (line != null) {
                slots.add(line);
            }
        }
        return slots;
    }

    static BagHoldingsCount.Slot fromStack(ItemStack stack, long count) {
        if (stack == null || stack.getType().isAir() || count <= 0L) {
            return null;
        }
        String itemId = stack.getType().getKey().toString();
        if (isShulker(stack.getType())) {
            return BagHoldingsCount.Slot.shulker(itemId, count, shulkerContents(stack));
        }
        return BagHoldingsCount.Slot.item(itemId, count);
    }

    private static List<BagHoldingsCount.Slot> shulkerContents(ItemStack stack) {
        if (!stack.hasItemMeta()) {
            return List.of();
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof BlockStateMeta blockMeta) || !blockMeta.hasBlockState()) {
            return List.of();
        }
        if (!(blockMeta.getBlockState() instanceof ShulkerBox box)) {
            return List.of();
        }
        ItemStack[] contents = box.getInventory().getContents();
        if (contents == null || contents.length == 0) {
            return List.of();
        }
        List<BagHoldingsCount.Slot> inner = new ArrayList<>();
        for (ItemStack item : contents) {
            if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
                continue;
            }
            String itemId = item.getType().getKey().toString();
            if (isShulker(item.getType())) {
                inner.add(BagHoldingsCount.Slot.shulker(itemId, item.getAmount(), List.of()));
            } else {
                inner.add(BagHoldingsCount.Slot.item(itemId, item.getAmount()));
            }
        }
        return inner;
    }

    private static boolean isShulker(Material type) {
        return type != null && type.name().endsWith("SHULKER_BOX");
    }
}

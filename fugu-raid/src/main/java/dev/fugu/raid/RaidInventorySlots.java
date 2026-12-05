package dev.fugu.raid;

import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Single canonical 42-slot player inventory view:
 * 0..35 storage, 36..39 armor (boots..helmet), 40 offhand, 41 cursor.
 */
public final class RaidInventorySlots {
    public static final int STORAGE_COUNT = 36;
    public static final int BOOTS_SLOT = 36;
    public static final int LEGGINGS_SLOT = 37;
    public static final int CHESTPLATE_SLOT = 38;
    public static final int HELMET_SLOT = 39;
    public static final int OFFHAND_SLOT = 40;
    public static final int CURSOR_SLOT = 41;
    public static final int TOTAL_SLOTS = 42;

    private RaidInventorySlots() {}

    public static ItemStack get(Player player, int slot) {
        if (player == null || slot < 0 || slot >= TOTAL_SLOTS) {
            return null;
        }
        if (slot == CURSOR_SLOT) {
            return player.getItemOnCursor();
        }
        PlayerInventory inv = player.getInventory();
        if (slot < STORAGE_COUNT) {
            return inv.getItem(slot);
        }
        return switch (slot) {
            case BOOTS_SLOT -> inv.getBoots();
            case LEGGINGS_SLOT -> inv.getLeggings();
            case CHESTPLATE_SLOT -> inv.getChestplate();
            case HELMET_SLOT -> inv.getHelmet();
            case OFFHAND_SLOT -> inv.getItemInOffHand();
            default -> null;
        };
    }

    public static void set(Player player, int slot, ItemStack stack) {
        if (player == null || slot < 0 || slot >= TOTAL_SLOTS) {
            return;
        }
        if (slot == CURSOR_SLOT) {
            player.setItemOnCursor(stack);
            return;
        }
        PlayerInventory inv = player.getInventory();
        if (slot < STORAGE_COUNT) {
            inv.setItem(slot, stack);
            return;
        }
        switch (slot) {
            case BOOTS_SLOT -> inv.setBoots(stack);
            case LEGGINGS_SLOT -> inv.setLeggings(stack);
            case CHESTPLATE_SLOT -> inv.setChestplate(stack);
            case HELMET_SLOT -> inv.setHelmet(stack);
            case OFFHAND_SLOT -> inv.setItemInOffHand(stack);
            default -> {}
        }
    }

    public static ItemStack[] snapshot42(Player player) {
        ItemStack[] out = new ItemStack[TOTAL_SLOTS];
        if (player == null) {
            return out;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack[] storage = inv.getStorageContents();
        int storageLimit = Math.min(STORAGE_COUNT, storage.length);
        for (int i = 0; i < storageLimit; i++) {
            out[i] = storage[i];
        }
        out[BOOTS_SLOT] = inv.getBoots();
        out[LEGGINGS_SLOT] = inv.getLeggings();
        out[CHESTPLATE_SLOT] = inv.getChestplate();
        out[HELMET_SLOT] = inv.getHelmet();
        out[OFFHAND_SLOT] = inv.getItemInOffHand();
        out[CURSOR_SLOT] = player.getItemOnCursor();
        return out;
    }
}

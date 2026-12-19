package dev.fugu.chatai.data;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Main-thread inventory aggregator: Material catalog names and counts only (main inventory,
 * armor, offhand and ender chest). Custom display names, Lore, book contents and NBT are
 * never read into the aggregate.
 *
 * <p>Only {@link ItemStack#getType()} (a {@link Material} catalog name) and
 * {@link ItemStack#getAmount()} are read from each stack; item meta is never touched.
 * Storage, armor and offhand are read through distinct accessors so no slot is counted
 * twice, then merged with the ender chest by material. Must be called on the main thread.
 *
 * <p><b>Null contract (patrol C-5):</b> a {@code null} player and any whole-read failure
 * return {@code null}, never an empty list — an empty list would be rendered as a definite
 * "holds nothing" instead of "（取得できませんでした）". {@code LivePlayerData} keeps a
 * {@code null} section as unavailable and {@code PlayerDataCollector} maps it to an
 * unavailable snapshot section. Only individual unreadable stacks are skipped. An empty
 * list is returned only when the read succeeded and no countable stack was found.
 *
 * <p>The merge/sort/validation rules live in {@link #aggregate} over {@link StackAmount}
 * records so they can be unit-tested without constructing {@link ItemStack}s.
 */
public final class InventoryReader {

    /** One observed stack for {@link #aggregate}: catalog material name plus amount. */
    record StackAmount(String materialName, long amount) {}

    public InventoryReader() {}

    /**
     * Aggregates the player's materials on the main thread, or {@code null} when the
     * player is {@code null} or the whole read fails (see class-level null contract).
     */
    public List<PlayerDataSnapshot.MaterialCount> readAggregates(Player player) {
        if (player == null) {
            return null;
        }
        try {
            List<StackAmount> stacks = new ArrayList<>();
            PlayerInventory inventory = player.getInventory();
            if (inventory != null) {
                collect(stacks, inventory.getStorageContents());
                collect(stacks, inventory.getArmorContents());
                collectOne(stacks, inventory.getItemInOffHand());
            }
            Inventory enderChest = player.getEnderChest();
            if (enderChest != null) {
                collect(stacks, enderChest.getContents());
            }
            return aggregate(stacks);
        } catch (Throwable ex) {
            // Whole-read failure: report unavailable (null), never a definite empty inventory.
            return null;
        }
    }

    private static void collect(List<StackAmount> stacks, ItemStack[] contents) {
        if (contents == null) {
            return;
        }
        for (ItemStack stack : contents) {
            collectOne(stacks, stack);
        }
    }

    private static void collectOne(List<StackAmount> stacks, ItemStack stack) {
        if (stack == null) {
            return;
        }
        try {
            Material type = stack.getType();
            if (type == null || type == Material.AIR) {
                return;
            }
            stacks.add(new StackAmount(type.name(), stack.getAmount()));
        } catch (Throwable ignored) {
            // Skip a single unreadable stack; the rest of the aggregate is still usable.
        }
    }

    /**
     * Sums amounts per material catalog name, skipping blank/free-form names and
     * non-positive amounts. Sorted by amount descending, then material name ascending,
     * so the model-facing order is deterministic.
     */
    static List<PlayerDataSnapshot.MaterialCount> aggregate(Iterable<StackAmount> stacks) {
        Map<String, Long> totals = new LinkedHashMap<>();
        if (stacks != null) {
            for (StackAmount stack : stacks) {
                if (stack == null || !isCatalogMaterialName(stack.materialName()) || stack.amount() <= 0L
                        || "AIR".equals(stack.materialName())) {
                    continue;
                }
                totals.merge(stack.materialName(), stack.amount(), InventoryReader::saturatingAdd);
            }
        }
        List<PlayerDataSnapshot.MaterialCount> result = new ArrayList<>(totals.size());
        for (Map.Entry<String, Long> entry : totals.entrySet()) {
            result.add(new PlayerDataSnapshot.MaterialCount(entry.getKey(), entry.getValue()));
        }
        result.sort(Comparator
                .comparingLong(PlayerDataSnapshot.MaterialCount::amount).reversed()
                .thenComparing(PlayerDataSnapshot.MaterialCount::materialCatalogName));
        return List.copyOf(result);
    }

    /** Material catalog names are uppercase enum-style identifiers; anything else is rejected. */
    static boolean isCatalogMaterialName(String name) {
        if (name == null || name.isEmpty() || name.length() > 64) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok || (i == 0 && c >= '0' && c <= '9')) {
                return false;
            }
        }
        return true;
    }

    private static long saturatingAdd(long left, long right) {
        long result = left + right;
        return result < 0L ? Long.MAX_VALUE : result;
    }
}

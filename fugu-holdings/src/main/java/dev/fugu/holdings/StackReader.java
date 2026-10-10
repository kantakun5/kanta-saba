package dev.fugu.holdings;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Chunk;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;

final class StackReader {
    private StackReader() {}

    static List<HoldingsLogic.Stack> fromPlayer(
            ItemStack[] storage, ItemStack[] armor, ItemStack offhand, ItemStack cursor, ItemStack[] ender) {
        return HoldingsLogic.playerPiles(
                readAll(storage, true),
                readAll(armor, true),
                readOne(offhand),
                read(cursor, true),
                readAll(ender, true));
    }

    static List<HoldingsLogic.Stack> fromChunk(Chunk chunk) {
        if (chunk == null || !chunk.isLoaded()) {
            return null;
        }
        BlockState[] tiles = chunk.getTileEntities(false);
        if (tiles == null || tiles.length == 0) {
            return List.of();
        }
        ArrayList<HoldingsLogic.Stack> piles = new ArrayList<>();
        for (BlockState state : tiles) {
            appendContainer(piles, state);
        }
        return piles;
    }

    static boolean hasContainer(Chunk chunk) {
        if (chunk == null || !chunk.isLoaded()) {
            return false;
        }
        for (BlockState state : chunk.getTileEntities(false)) {
            if (state instanceof Container) {
                return true;
            }
        }
        return false;
    }

    private static void appendContainer(List<HoldingsLogic.Stack> piles, BlockState state) {
        if (!(state instanceof Container container)) {
            return;
        }
        if (state instanceof Chest chest) {
            piles.addAll(
                    HoldingsLogic.chestBlockPiles(
                            new HoldingsLogic.ChestHalf(readInventory(chest.getBlockInventory()), List.of())));
            return;
        }
        piles.addAll(readInventory(container.getInventory()));
    }

    private static List<HoldingsLogic.Stack> readInventory(Inventory inventory) {
        if (inventory == null) {
            return List.of();
        }
        return readAll(inventory.getStorageContents(), true);
    }

    private static List<HoldingsLogic.Stack> readOne(ItemStack stack) {
        HoldingsLogic.Stack read = read(stack, true);
        return read == null ? List.of() : List.of(read);
    }

    private static List<HoldingsLogic.Stack> readAll(ItemStack[] items, boolean openShulker) {
        if (items == null || items.length == 0) {
            return List.of();
        }
        ArrayList<HoldingsLogic.Stack> out = new ArrayList<>(items.length);
        for (ItemStack item : items) {
            HoldingsLogic.Stack stack = read(item, openShulker);
            if (stack != null) {
                out.add(stack);
            }
        }
        return out.isEmpty() ? List.of() : out;
    }

    private static HoldingsLogic.Stack read(ItemStack stack, boolean openShulker) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return null;
        }
        String id = stack.getType().getKey().toString();
        long amount = stack.getAmount();
        ShulkerBox box = shulkerBox(stack);
        if (box == null) {
            return HoldingsLogic.Stack.item(id, amount);
        }
        if (!openShulker) {
            return HoldingsLogic.Stack.shulker(id, amount, List.of());
        }
        return HoldingsLogic.Stack.shulker(id, amount, readAll(box.getInventory().getStorageContents(), false));
    }

    private static ShulkerBox shulkerBox(ItemStack stack) {
        if (!stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof BlockStateMeta blockMeta) || !blockMeta.hasBlockState()) {
            return null;
        }
        return blockMeta.getBlockState() instanceof ShulkerBox box ? box : null;
    }
}

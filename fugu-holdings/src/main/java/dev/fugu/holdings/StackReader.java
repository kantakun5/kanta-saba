package dev.fugu.holdings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

final class StackReader {
    static final int MAX_DEPTH = HoldingsLogic.MAX_CONTAINER_DEPTH;

    private StackReader() {}

    static List<HoldingsLogic.Stack> fromPlayer(
            ItemStack[] storage, ItemStack[] armor, ItemStack offhand, ItemStack cursor, ItemStack[] ender) {
        Set<Object> visiting = newVisiting();
        return HoldingsLogic.playerPiles(
                readAll(storage, 0, visiting),
                readAll(armor, 0, visiting),
                readOne(offhand, visiting),
                read(cursor, 0, visiting),
                readAll(ender, 0, visiting));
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
        BlockState[] tiles = chunk.getTileEntities(false);
        if (tiles == null || tiles.length == 0) {
            return false;
        }
        for (BlockState state : tiles) {
            if (state instanceof Container || state instanceof DecoratedPot) {
                return true;
            }
        }
        return false;
    }

    static HoldingsLogic.Stack read(ItemStack stack) {
        return read(stack, 0, newVisiting());
    }

    private static void appendContainer(List<HoldingsLogic.Stack> piles, BlockState state) {
        if (state instanceof Chest chest) {
            piles.addAll(
                    HoldingsLogic.chestBlockPiles(
                            new HoldingsLogic.ChestHalf(readInventory(chest.getBlockInventory()), List.of())));
            return;
        }
        if (state instanceof Container container) {
            piles.addAll(readInventory(container.getInventory()));
            return;
        }
        if (state instanceof DecoratedPot pot) {
            Inventory inv = pot.getInventory();
            if (inv != null) {
                piles.addAll(readAll(inv.getContents(), 0, newVisiting()));
            }
        }
    }

    private static List<HoldingsLogic.Stack> readInventory(Inventory inventory) {
        if (inventory == null) {
            return List.of();
        }
        return readAll(inventory.getStorageContents(), 0, newVisiting());
    }

    private static List<HoldingsLogic.Stack> readOne(ItemStack stack, Set<Object> visiting) {
        HoldingsLogic.Stack read = read(stack, 0, visiting);
        return read == null ? List.of() : List.of(read);
    }

    private static List<HoldingsLogic.Stack> readAll(ItemStack[] items, int depth, Set<Object> visiting) {
        if (items == null || items.length == 0) {
            return List.of();
        }
        ArrayList<HoldingsLogic.Stack> out = new ArrayList<>(items.length);
        for (ItemStack item : items) {
            HoldingsLogic.Stack stack = read(item, depth, visiting);
            if (stack != null) {
                out.add(stack);
            }
        }
        return out.isEmpty() ? List.of() : out;
    }

    private static List<HoldingsLogic.Stack> readCollection(
            Collection<ItemStack> items, int depth, Set<Object> visiting) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        ArrayList<HoldingsLogic.Stack> out = new ArrayList<>(items.size());
        for (ItemStack item : items) {
            HoldingsLogic.Stack stack = read(item, depth, visiting);
            if (stack != null) {
                out.add(stack);
            }
        }
        return out.isEmpty() ? List.of() : out;
    }

    private static HoldingsLogic.Stack read(ItemStack stack, int depth, Set<Object> visiting) {
        if (stack == null || isAir(stack.getType()) || stack.getAmount() <= 0) {
            return null;
        }
        if (!visiting.add(stack)) {
            return null;
        }
        try {
            String id = stack.getType().getKey().toString();
            long amount = stack.getAmount();
            if (depth >= MAX_DEPTH || !stack.hasItemMeta()) {
                return HoldingsLogic.Stack.item(id, amount);
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return HoldingsLogic.Stack.item(id, amount);
            }
            if (!visiting.add(meta)) {
                return null;
            }
            try {
                if (meta instanceof BundleMeta bundle) {
                    List<HoldingsLogic.Stack> contents = bundle.hasItems()
                            ? readCollection(bundle.getItems(), depth + 1, visiting)
                            : List.of();
                    return HoldingsLogic.Stack.container(id, amount, contents);
                }
                if (meta instanceof BlockStateMeta blockMeta && blockMeta.hasBlockState()) {
                    BlockState state = blockMeta.getBlockState();
                    if (state != null) {
                        if (!visiting.add(state)) {
                            return null;
                        }
                        try {
                            List<HoldingsLogic.Stack> contents = readBlockStateContents(state, depth + 1, visiting);
                            if (contents != null) {
                                return HoldingsLogic.Stack.container(id, amount, contents);
                            }
                        } finally {
                            visiting.remove(state);
                        }
                    }
                }
                return HoldingsLogic.Stack.item(id, amount);
            } finally {
                visiting.remove(meta);
            }
        } finally {
            visiting.remove(stack);
        }
    }

    private static boolean isAir(Material type) {
        return type == null
                || type == Material.AIR
                || type == Material.CAVE_AIR
                || type == Material.VOID_AIR
                || "LEGACY_AIR".equals(type.name());
    }

    private static List<HoldingsLogic.Stack> readBlockStateContents(
            BlockState state, int depth, Set<Object> visiting) {
        if (state instanceof ShulkerBox box) {
            Inventory inv = box.getInventory();
            return inv == null ? List.of() : readAll(inv.getStorageContents(), depth, visiting);
        }
        if (state instanceof DecoratedPot pot) {
            Inventory inv = pot.getInventory();
            return inv == null ? List.of() : readAll(inv.getContents(), depth, visiting);
        }
        if (state instanceof Container container) {
            Inventory inv = container.getInventory();
            return inv == null ? List.of() : readAll(inv.getStorageContents(), depth, visiting);
        }
        if (state instanceof InventoryHolder holder) {
            Inventory inv = holder.getInventory();
            return inv == null ? List.of() : readAll(inv.getContents(), depth, visiting);
        }
        return null;
    }

    private static Set<Object> newVisiting() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }
}

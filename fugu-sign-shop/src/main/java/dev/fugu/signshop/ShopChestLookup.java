package dev.fugu.signshop;

import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Resolves sign shops across single chests, both halves of a double chest, and inventories. */
public final class ShopChestLookup {
    private ShopChestLookup() {}

    public static Optional<ShopRecord> findByBlock(ShopStore store, Block block) {
        if (store == null || block == null) {
            return Optional.empty();
        }
        Optional<ShopRecord> direct = findByChestBlock(store, block);
        if (direct.isPresent()) {
            return direct;
        }
        return store.bySign(
                block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    public static Optional<ShopRecord> findByChestBlock(ShopStore store, Block block) {
        if (store == null || block == null) {
            return Optional.empty();
        }
        Optional<ShopRecord> direct =
                store.byChest(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
        if (direct.isPresent()) {
            return direct;
        }
        BlockState state = block.getState();
        if (state instanceof Container container) {
            return findByHolder(store, container.getInventory().getHolder());
        }
        return Optional.empty();
    }

    public static Optional<ShopRecord> findByInventory(ShopStore store, Inventory inventory) {
        if (store == null || inventory == null) {
            return Optional.empty();
        }
        Optional<ShopRecord> byHolder = findByHolder(store, inventory.getHolder());
        if (byHolder.isPresent()) {
            return byHolder;
        }
        Location loc = inventory.getLocation();
        if (loc != null && loc.getWorld() != null) {
            return store.byChest(
                    loc.getWorld().getName(), loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        }
        return Optional.empty();
    }

    private static Optional<ShopRecord> findByHolder(ShopStore store, InventoryHolder holder) {
        if (holder instanceof DoubleChest dc) {
            Optional<ShopRecord> left = findSingleContainer(store, dc.getLeftSide());
            if (left.isPresent()) {
                return left;
            }
            return findSingleContainer(store, dc.getRightSide());
        }
        return findSingleContainer(store, holder);
    }

    private static Optional<ShopRecord> findSingleContainer(
            ShopStore store, InventoryHolder holder) {
        if (holder instanceof Container container) {
            Block block = container.getBlock();
            if (block != null && block.getWorld() != null) {
                return store.byChest(
                        block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
            }
        }
        return Optional.empty();
    }
}

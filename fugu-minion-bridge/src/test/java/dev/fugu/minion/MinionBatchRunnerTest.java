package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;

class MinionBatchRunnerTest {
    @Test
    void doubleChestKey_isIdenticalRegardlessOfSideOrder() {
        World world = worldProxy(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        Location leftLoc = new Location(world, 10, 64, 20);
        Location rightLoc = new Location(world, 11, 64, 20);

        Inventory leftSide = sideInventory(leftLoc);
        Inventory rightSide = sideInventory(rightLoc);

        DoubleChestInventory normalOrder = doubleChestInventory(leftSide, rightSide);
        DoubleChestInventory reversedOrder = doubleChestInventory(rightSide, leftSide);

        String keyFromLeft = MinionBatchRunner.chestKey(normalOrder, leftLoc);
        String keyFromRight = MinionBatchRunner.chestKey(reversedOrder, rightLoc);
        assertEquals(keyFromLeft, keyFromRight);

        String singleKey = MinionBatchRunner.chestKey(leftSide, leftLoc);
        assertNotEquals(singleKey, keyFromLeft);
    }

    @Test
    void doubleChestKey_handlesMissingOrNullSideWithoutThrowing() {
        World world = worldProxy(UUID.fromString("33333333-3333-3333-3333-333333333333"));
        Location leftLoc = new Location(world, 10, 64, 20);
        Location rightLoc = new Location(world, 11, 64, 20);
        Inventory leftSide = sideInventory(leftLoc);
        Inventory rightSide = sideInventory(rightLoc);
        Inventory nullSide = inventoryProxy(null, null);

        DoubleChestInventory missingRight = doubleChestInventory(leftSide, null);
        DoubleChestInventory missingLeft = doubleChestInventory(null, rightSide);
        DoubleChestInventory nullLocSide = doubleChestInventory(nullSide, rightSide);
        DoubleChestInventory bothMissing = doubleChestInventoryWithThrowingLocation(null, nullSide);

        assertEquals(MinionBatchRunner.chestKey(leftSide, leftLoc), MinionBatchRunner.chestKey(missingRight, rightLoc));
        assertEquals(MinionBatchRunner.chestKey(rightSide, rightLoc), MinionBatchRunner.chestKey(missingLeft, leftLoc));
        assertEquals(MinionBatchRunner.chestKey(rightSide, rightLoc), MinionBatchRunner.chestKey(nullLocSide, leftLoc));
        assertEquals(MinionBatchRunner.chestKey(null, leftLoc), MinionBatchRunner.chestKey(bothMissing, leftLoc));
    }

    private static World worldProxy(UUID uid) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            if ("getUID".equals(method.getName())) {
                                return uid;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static Inventory sideInventory(Location loc) {
        Chest holder =
                (Chest)
                        Proxy.newProxyInstance(
                                Chest.class.getClassLoader(),
                                new Class<?>[] {Chest.class},
                                (proxy, method, args) -> {
                                    if ("getLocation".equals(method.getName())) {
                                        return loc;
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        return inventoryProxy(holder, loc);
    }

    private static Inventory inventoryProxy(InventoryHolder holder, Location loc) {
        return (Inventory)
                Proxy.newProxyInstance(
                        Inventory.class.getClassLoader(),
                        new Class<?>[] {Inventory.class},
                        (proxy, method, args) -> {
                            if ("getHolder".equals(method.getName())) {
                                return holder;
                            }
                            if ("getLocation".equals(method.getName())) {
                                return loc;
                            }
                            throw new UnsupportedOperationException(method.getName());
                        });
    }

    private static DoubleChestInventory doubleChestInventory(Inventory left, Inventory right) {
        AtomicReference<DoubleChest> holderRef = new AtomicReference<>();
        DoubleChestInventory inv =
                (DoubleChestInventory)
                        Proxy.newProxyInstance(
                                DoubleChestInventory.class.getClassLoader(),
                                new Class<?>[] {DoubleChestInventory.class},
                                (proxy, method, args) -> {
                                    if ("getLeftSide".equals(method.getName())) {
                                        return left;
                                    }
                                    if ("getRightSide".equals(method.getName())) {
                                        return right;
                                    }
                                    if ("getHolder".equals(method.getName())) {
                                        return holderRef.get();
                                    }
                                    if ("getLocation".equals(method.getName())) {
                                        return left == null ? null : left.getLocation();
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        holderRef.set(new DoubleChest(inv));
        return inv;
    }

    private static DoubleChestInventory doubleChestInventoryWithThrowingLocation(
            Inventory left, Inventory right) {
        AtomicReference<DoubleChest> holderRef = new AtomicReference<>();
        DoubleChestInventory inv =
                (DoubleChestInventory)
                        Proxy.newProxyInstance(
                                DoubleChestInventory.class.getClassLoader(),
                                new Class<?>[] {DoubleChestInventory.class},
                                (proxy, method, args) -> {
                                    if ("getLeftSide".equals(method.getName())) {
                                        return left;
                                    }
                                    if ("getRightSide".equals(method.getName())) {
                                        return right;
                                    }
                                    if ("getHolder".equals(method.getName())) {
                                        return holderRef.get();
                                    }
                                    if ("getLocation".equals(method.getName())) {
                                        throw new NullPointerException("half unloaded");
                                    }
                                    throw new UnsupportedOperationException(method.getName());
                                });
        holderRef.set(new DoubleChest(inv));
        return inv;
    }
}

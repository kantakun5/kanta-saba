package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for BUG-015 (double chest both-half protection + hopper block). */
class ShopChestProtectionTest {
    @TempDir File tempDir;

    private static final class StubStack extends ItemStack {
        @Override
        public Material getType() {
            return Material.DIAMOND;
        }

        @Override
        public int getAmount() {
            return 1;
        }

        @Override
        public ItemStack clone() {
            return new StubStack();
        }
    }

    @Test
    void doubleChestUnregisteredHalfAndHoppersAreProtected() {
        ShopStore store = new ShopStore(new File(tempDir, "shops.yml"), Logger.getLogger("test"));
        UUID ownerId = UUID.randomUUID();
        UUID thiefId = UUID.randomUUID();
        ShopRecord record =
                new ShopRecord(
                        UUID.randomUUID(),
                        ownerId,
                        "Owner",
                        "world",
                        10,
                        64,
                        20,
                        10,
                        64,
                        19,
                        new StubStack(),
                        100L,
                        ShopMode.SELL,
                        PricingMode.MANUAL,
                        null,
                        null,
                        false);
        store.indexForTest(record);

        World world = proxyWorld("world");
        // DoubleChest spanning registered half (10,64,20) and unregistered half (11,64,20)
        final Block[] leftRef = new Block[1];
        final Block[] rightRef = new Block[1];
        final Inventory[] sharedInvRef = new Inventory[1];

        Container leftContainer = proxyContainer(() -> leftRef[0], () -> sharedInvRef[0]);
        Container rightContainer = proxyContainer(() -> rightRef[0], () -> sharedInvRef[0]);
        DoubleChest doubleChest = new DoubleChest(proxyDoubleChestInventory(leftContainer, rightContainer));
        sharedInvRef[0] = proxyInventory(doubleChest);

        leftRef[0] = proxyBlock(world, 10, 64, 20, Material.CHEST, leftContainer, null);
        rightRef[0] = proxyBlock(world, 11, 64, 20, Material.CHEST, rightContainer, null);

        // Both halves resolve to the same shop
        assertTrue(ShopChestLookup.findByBlock(store, leftRef[0]).isPresent());
        assertTrue(ShopChestLookup.findByBlock(store, rightRef[0]).isPresent());
        assertTrue(ShopChestLookup.findByInventory(store, sharedInvRef[0]).isPresent());

        ShopListener listener = new ShopListener(null, store, null);
        Player thief = proxyPlayer(thiefId, false);
        Player owner = proxyPlayer(ownerId, false);

        // Non-owner breaking unregistered half is cancelled
        BlockBreakEvent thiefBreak = new BlockBreakEvent(rightRef[0], thief);
        listener.onBreak(thiefBreak);
        assertTrue(thiefBreak.isCancelled(), "Non-owner must not break unregistered double-chest half");

        // Owner breaking unregistered half is allowed without destroying the shop on the registered half
        BlockBreakEvent ownerBreakRight = new BlockBreakEvent(rightRef[0], owner);
        listener.onBreak(ownerBreakRight);
        assertFalse(ownerBreakRight.isCancelled());

        // Hopper pulling OUT of double chest shop is cancelled
        Inventory hopperInv = proxyInventory(null);
        InventoryMoveItemEvent hopperPull =
                new InventoryMoveItemEvent(sharedInvRef[0], new StubStack(), hopperInv, true);
        listener.onInventoryMoveItem(hopperPull);
        assertTrue(hopperPull.isCancelled(), "Hopper pull from shop chest must be cancelled");

        // Hopper pushing INTO double chest shop is cancelled
        InventoryMoveItemEvent hopperPush =
                new InventoryMoveItemEvent(hopperInv, new StubStack(), sharedInvRef[0], true);
        listener.onInventoryMoveItem(hopperPush);
        assertTrue(hopperPush.isCancelled(), "Hopper push into shop chest must be cancelled");

        // Non-owner placing adjacent chest next to registered shop chest is cancelled
        Block placedChest = proxyBlock(world, 9, 64, 20, Material.CHEST, null, face ->
                face == BlockFace.EAST ? leftRef[0] : proxyBlock(world, 0, 0, 0, Material.AIR, null, null));
        BlockPlaceEvent thiefPlace =
                new BlockPlaceEvent(placedChest, null, leftRef[0], new StubStack(), thief, true, EquipmentSlot.HAND);
        listener.onChestPlace(thiefPlace);
        assertTrue(thiefPlace.isCancelled(), "Non-owner must not place chest adjacent to another player's shop chest");
    }

    private static World proxyWorld(String name) {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[] {World.class},
                (p, m, a) -> "getName".equals(m.getName()) ? name : defaultValue(m.getReturnType()));
    }

    private static Container proxyContainer(
            java.util.function.Supplier<Block> blockSup,
            java.util.function.Supplier<Inventory> invSup) {
        return (Container) Proxy.newProxyInstance(
                Container.class.getClassLoader(),
                new Class<?>[] {Container.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getBlock" -> blockSup.get();
                    case "getInventory" -> invSup.get();
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static org.bukkit.inventory.DoubleChestInventory proxyDoubleChestInventory(
            Container left, Container right) {
        return (org.bukkit.inventory.DoubleChestInventory) Proxy.newProxyInstance(
                org.bukkit.inventory.DoubleChestInventory.class.getClassLoader(),
                new Class<?>[] {org.bukkit.inventory.DoubleChestInventory.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getLeftSide" -> proxyInventory(left);
                    case "getRightSide" -> proxyInventory(right);
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Inventory proxyInventory(InventoryHolder holder) {
        return (Inventory) Proxy.newProxyInstance(
                Inventory.class.getClassLoader(),
                new Class<?>[] {Inventory.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getHolder" -> holder;
                    case "getLocation" -> null;
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Block proxyBlock(
            World world,
            int x,
            int y,
            int z,
            Material type,
            BlockState state,
            java.util.function.Function<BlockFace, Block> relativeFn) {
        return (Block) Proxy.newProxyInstance(
                Block.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getWorld" -> world;
                    case "getX" -> x;
                    case "getY" -> y;
                    case "getZ" -> z;
                    case "getType" -> type;
                    case "getState" -> state;
                    case "getRelative" -> relativeFn != null
                            ? relativeFn.apply((BlockFace) a[0])
                            : proxyBlock(world, 0, 0, 0, Material.AIR, null, null);
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Player proxyPlayer(UUID id, boolean admin) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (p, m, a) -> switch (m.getName()) {
                    case "getUniqueId" -> id;
                    case "hasPermission" -> admin;
                    default -> defaultValue(m.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0d;
        if (type == float.class) return 0.0f;
        return null;
    }
}

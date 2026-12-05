package dev.fugu.signshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.ExplosionResult;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ShopProtectionTest {
    @TempDir Path temp;

    @Test
    void doubleChestBothHalvesResolvedByStoreAndProtectedOnBreakAndInteract() {
        FakeWorld world = new FakeWorld("world");
        UUID ownerId = UUID.randomUUID();
        UUID thiefId = UUID.randomUUID();
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopProtectionTest"));
        ShopRecord shop = record(ownerId, "world", 10, 64, 10, 10, 64, 9);
        store.indexForTest(shop);

        Block left = world.putChest(10, 64, 10, Material.CHEST);
        Block right = world.putChest(11, 64, 10, Material.CHEST);
        world.linkDoubleChest(left, right);

        assertTrue(store.byChestBlock(left).isPresent());
        assertTrue(store.byChestBlock(right).isPresent());
        assertEquals(shop.shopId(), store.byChestBlock(right).get().shopId());
        assertTrue(store.byBlock(right).isPresent());

        ShopListener listener =
                new ShopListener(null, store, null, new ShopPricing(2, 100L, false));
        Player thief = fakePlayer(thiefId, false);
        BlockBreakEvent breakRight = new BlockBreakEvent(right, thief);
        listener.onBreak(breakRight);
        assertTrue(breakRight.isCancelled(), "non-owner cannot break second half of double chest");

        PlayerInteractEvent rightClickSecondHalf =
                new PlayerInteractEvent(
                        thief, Action.RIGHT_CLICK_BLOCK, null, right, BlockFace.NORTH, EquipmentSlot.HAND);
        listener.onInteract(rightClickSecondHalf);
        assertTrue(
                rightClickSecondHalf.isCancelled(),
                "non-owner cannot open second half of double chest");

        PlayerInteractEvent offHandSecondHalf =
                new PlayerInteractEvent(
                        thief, Action.RIGHT_CLICK_BLOCK, null, right, BlockFace.NORTH, EquipmentSlot.OFF_HAND);
        listener.onInteract(offHandSecondHalf);
        assertTrue(
                offHandSecondHalf.isCancelled(),
                "non-owner cannot open second half of double chest with off-hand");

        assertTrue(listener.isProtectedShopBlock(right));
        assertTrue(listener.isProtectedShopBlock(left));

        Inventory rightInv = ((Chest) right.getState()).getInventory();
        assertTrue(store.byInventory(rightInv).isPresent());
        assertTrue(store.byInventoryHolder(rightInv.getHolder()).isPresent());
    }

    @Test
    void hopperInventoryMoveCancelledForSingleAndDoubleChest() {
        FakeWorld world = new FakeWorld("world");
        UUID ownerId = UUID.randomUUID();
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopProtectionTest"));
        ShopRecord shopSingle = record(ownerId, "world", 20, 64, 20, 20, 64, 19);
        ShopRecord shopDouble = record(ownerId, "world", 10, 64, 10, 10, 64, 9);
        store.indexForTest(shopSingle);
        store.indexForTest(shopDouble);

        Block singleChest = world.putChest(20, 64, 20, Material.CHEST);
        Block left = world.putChest(10, 64, 10, Material.CHEST);
        Block right = world.putChest(11, 64, 10, Material.CHEST);
        world.linkDoubleChest(left, right);
        Block hopperBlock = world.putContainer(11, 63, 10, Material.HOPPER);
        Block plainChest = world.putChest(30, 64, 30, Material.CHEST);

        Inventory singleInv = ((Chest) singleChest.getState()).getInventory();
        Inventory doubleLeftInv = ((Chest) left.getState()).getInventory();
        Inventory doubleRightInv = ((Chest) right.getState()).getInventory();
        Inventory hopperInv = ((Container) hopperBlock.getState()).getInventory();
        Inventory plainInv = ((Chest) plainChest.getState()).getInventory();

        ShopListener listener = new ShopListener(null, store, null);

        assertTrue(listener.shouldCancelInventoryMove(singleInv, hopperInv));
        assertTrue(listener.shouldCancelInventoryMove(hopperInv, singleInv));
        assertTrue(listener.shouldCancelInventoryMove(doubleLeftInv, hopperInv));
        assertTrue(listener.shouldCancelInventoryMove(hopperInv, doubleLeftInv));
        assertTrue(listener.shouldCancelInventoryMove(doubleRightInv, hopperInv));
        assertTrue(listener.shouldCancelInventoryMove(hopperInv, doubleRightInv));
        assertFalse(listener.shouldCancelInventoryMove(plainInv, hopperInv));
        assertFalse(listener.shouldCancelInventoryMove(hopperInv, plainInv));
    }

    @Test
    void adjacentChestPlaceCancelledForNonOwnerAndAllowedForOwnerOrAdmin() {
        FakeWorld world = new FakeWorld("world");
        UUID ownerId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopProtectionTest"));
        store.indexForTest(record(ownerId, "world", 10, 64, 10, 10, 64, 9));
        world.putChest(10, 64, 10, Material.CHEST);

        Block adjacent = world.putBlock(11, 64, 10, Material.CHEST);
        Block adjacentTrapped = world.putBlock(9, 64, 10, Material.TRAPPED_CHEST);
        Block farAway = world.putBlock(15, 64, 10, Material.CHEST);

        ShopListener listener = new ShopListener(null, store, null);
        Player stranger = fakePlayer(strangerId, false);
        Player owner = fakePlayer(ownerId, false);
        Player admin = fakePlayer(adminId, true);

        BlockPlaceEvent strangerChest =
                new BlockPlaceEvent(adjacent, null, adjacent, null, stranger, true, EquipmentSlot.HAND);
        listener.onBlockPlace(strangerChest);
        assertTrue(strangerChest.isCancelled());

        BlockPlaceEvent strangerTrapped =
                new BlockPlaceEvent(
                        adjacentTrapped, null, adjacentTrapped, null, stranger, true, EquipmentSlot.HAND);
        listener.onBlockPlace(strangerTrapped);
        assertTrue(strangerTrapped.isCancelled());

        BlockPlaceEvent ownerChest =
                new BlockPlaceEvent(adjacent, null, adjacent, null, owner, true, EquipmentSlot.HAND);
        listener.onBlockPlace(ownerChest);
        assertFalse(ownerChest.isCancelled());

        BlockPlaceEvent adminChest =
                new BlockPlaceEvent(adjacent, null, adjacent, null, admin, true, EquipmentSlot.HAND);
        listener.onBlockPlace(adminChest);
        assertFalse(adminChest.isCancelled());

        BlockPlaceEvent farChest =
                new BlockPlaceEvent(farAway, null, farAway, null, stranger, true, EquipmentSlot.HAND);
        listener.onBlockPlace(farChest);
        assertFalse(farChest.isCancelled());
    }

    @Test
    void explosionsPistonsAndFireProtectChestHalvesSignAndSupportBlock() {
        FakeWorld world = new FakeWorld("world");
        UUID ownerId = UUID.randomUUID();
        UUID strangerId = UUID.randomUUID();
        ShopStore store = new ShopStore(temp.resolve("shops.yml").toFile(), Logger.getLogger("ShopProtectionTest"));
        // Sign at (10, 64, 8) attached on separate stone support block at (10, 64, 9)
        store.indexForTest(record(ownerId, "world", 10, 64, 10, 10, 64, 8));

        Block left = world.putChest(10, 64, 10, Material.CHEST);
        Block right = world.putChest(11, 64, 10, Material.CHEST);
        world.linkDoubleChest(left, right);
        Block support = world.putBlock(10, 64, 9, Material.STONE);
        Block sign = world.putWallSign(10, 64, 8, BlockFace.NORTH);
        Block dirt = world.putBlock(12, 64, 12, Material.DIRT);

        ShopListener listener = new ShopListener(null, store, null);

        // Entity explosion removes protected blocks and leaves dirt
        List<Block> entityBlocks = new ArrayList<>(List.of(left, right, sign, support, dirt));
        EntityExplodeEvent entityExplode =
                new EntityExplodeEvent(null, null, entityBlocks, 1.0f, ExplosionResult.DESTROY);
        listener.onEntityExplode(entityExplode);
        assertEquals(List.of(dirt), entityExplode.blockList());

        // Block explosion removes protected blocks and leaves dirt
        List<Block> blockBlocks = new ArrayList<>(List.of(left, right, sign, support, dirt));
        BlockExplodeEvent blockExplode =
                new BlockExplodeEvent(dirt, null, blockBlocks, 1.0f, ExplosionResult.DESTROY);
        listener.onBlockExplode(blockExplode);
        assertEquals(List.of(dirt), blockExplode.blockList());

        // Piston extend / retract cancelled when touching any protected block
        BlockPistonExtendEvent extend =
                new BlockPistonExtendEvent(dirt, List.of(right), BlockFace.WEST);
        listener.onPistonExtend(extend);
        assertTrue(extend.isCancelled());

        BlockPistonRetractEvent retract =
                new BlockPistonRetractEvent(dirt, List.of(support), BlockFace.EAST);
        listener.onPistonRetract(retract);
        assertTrue(retract.isCancelled());

        // Block burn cancelled on sign / support / chest
        BlockBurnEvent burnSign = new BlockBurnEvent(sign);
        listener.onBlockBurn(burnSign);
        assertTrue(burnSign.isCancelled());

        BlockBurnEvent burnDirt = new BlockBurnEvent(dirt);
        listener.onBlockBurn(burnDirt);
        assertFalse(burnDirt.isCancelled());

        // Non-owner breaking wall sign support block is also cancelled
        BlockBreakEvent breakSupport = new BlockBreakEvent(support, fakePlayer(strangerId, false));
        listener.onBreak(breakSupport);
        assertTrue(breakSupport.isCancelled());
    }

    @Test
    void readOnlyStoreCancelsOwnerAndAdminBreak() throws Exception {
        FakeWorld world = new FakeWorld("world");
        Path shopsFile = temp.resolve("readonly-shops.yml");
        java.nio.file.Files.writeString(shopsFile, "shops:\n  - [corrupt\n");
        ShopStore store = new ShopStore(shopsFile.toFile(), Logger.getLogger("ShopReadOnlyTest"));
        store.load();
        assertTrue(store.readOnly());

        UUID ownerId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        store.indexForTest(record(ownerId, "world", 10, 64, 10, 10, 64, 9));
        Block chest = world.putChest(10, 64, 10, Material.CHEST);
        Block support = world.putBlock(10, 64, 8, Material.STONE);
        world.putWallSign(10, 64, 9, BlockFace.SOUTH);

        ShopListener listener = new ShopListener(null, store, null);
        BlockBreakEvent ownerBreak = new BlockBreakEvent(chest, fakePlayer(ownerId, false));
        listener.onBreak(ownerBreak);
        assertTrue(ownerBreak.isCancelled());

        BlockBreakEvent adminBreak = new BlockBreakEvent(chest, fakePlayer(adminId, true));
        listener.onBreak(adminBreak);
        assertTrue(adminBreak.isCancelled());

        BlockBreakEvent supportBreak = new BlockBreakEvent(support, fakePlayer(ownerId, false));
        listener.onBreak(supportBreak);
        assertTrue(supportBreak.isCancelled());
    }

    private static ShopRecord record(
            UUID ownerId, String world, int cx, int cy, int cz, int sx, int sy, int sz) {
        return new ShopRecord(
                UUID.randomUUID(),
                ownerId,
                "Owner",
                world,
                cx,
                cy,
                cz,
                sx,
                sy,
                sz,
                null,
                100L,
                ShopMode.SELL,
                PricingMode.MANUAL,
                null,
                null,
                false);
    }

    private static Player fakePlayer(UUID id, boolean admin) {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "hasPermission" ->
                                            admin
                                                    && args != null
                                                    && "fugu.signshop.admin".equals(args[0]);
                                    case "sendMessage" -> null;
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        return null;
    }

    private static final class FakeWorld {
        private final String name;
        private final Map<String, Block> blocks = new HashMap<>();
        private final Map<String, Inventory[]> chestInvBoxes = new HashMap<>();
        private final World worldProxy;

        FakeWorld(String name) {
            this.name = name;
            this.worldProxy =
                    (World)
                            Proxy.newProxyInstance(
                                    World.class.getClassLoader(),
                                    new Class<?>[] {World.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getName" -> this.name;
                                                case "getBlockAt" -> {
                                                    if (args != null && args.length == 3) {
                                                        yield getOrAir(
                                                                ((Number) args[0]).intValue(),
                                                                ((Number) args[1]).intValue(),
                                                                ((Number) args[2]).intValue());
                                                    }
                                                    yield null;
                                                }
                                                default -> defaultReturn(method.getReturnType());
                                            });
        }

        Block getOrAir(int x, int y, int z) {
            return blocks.computeIfAbsent(k(x, y, z), ignored -> makeBlock(x, y, z, Material.AIR, null, null));
        }

        Block putBlock(int x, int y, int z, Material type) {
            Block b = makeBlock(x, y, z, type, null, null);
            blocks.put(k(x, y, z), b);
            return b;
        }

        Block putChest(int x, int y, int z, Material type) {
            Inventory[] invBox = new Inventory[1];
            Block[] blockBox = new Block[1];
            Chest chestState =
                    (Chest)
                            Proxy.newProxyInstance(
                                    Chest.class.getClassLoader(),
                                    new Class<?>[] {Chest.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getBlock" -> blockBox[0];
                                                case "getInventory", "getBlockInventory" -> invBox[0];
                                                default -> defaultReturn(method.getReturnType());
                                            });
            invBox[0] = simpleInventory(chestState);
            Block b = makeBlock(x, y, z, type, chestState, null);
            blockBox[0] = b;
            blocks.put(k(x, y, z), b);
            chestInvBoxes.put(k(x, y, z), invBox);
            return b;
        }

        Block putContainer(int x, int y, int z, Material type) {
            Inventory[] invBox = new Inventory[1];
            Block[] blockBox = new Block[1];
            Container state =
                    (Container)
                            Proxy.newProxyInstance(
                                    Container.class.getClassLoader(),
                                    new Class<?>[] {Container.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getBlock" -> blockBox[0];
                                                case "getInventory" -> invBox[0];
                                                default -> defaultReturn(method.getReturnType());
                                            });
            invBox[0] = simpleInventory(state);
            Block b = makeBlock(x, y, z, type, state, null);
            blockBox[0] = b;
            blocks.put(k(x, y, z), b);
            return b;
        }

        void linkDoubleChest(Block leftBlock, Block rightBlock) {
            Inventory[] leftBox = chestInvBoxes.get(k(leftBlock.getX(), leftBlock.getY(), leftBlock.getZ()));
            Inventory[] rightBox = chestInvBoxes.get(k(rightBlock.getX(), rightBlock.getY(), rightBlock.getZ()));
            Inventory leftInv = leftBox[0];
            Inventory rightInv = rightBox[0];
            DoubleChest[] dcBox = new DoubleChest[1];
            DoubleChestInventory doubleInv =
                    (DoubleChestInventory)
                            Proxy.newProxyInstance(
                                    DoubleChestInventory.class.getClassLoader(),
                                    new Class<?>[] {DoubleChestInventory.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getLeftSide" -> leftInv;
                                                case "getRightSide" -> rightInv;
                                                case "getHolder" -> dcBox[0];
                                                default -> defaultReturn(method.getReturnType());
                                            });
            dcBox[0] = new DoubleChest(doubleInv);
            leftBox[0] = doubleInv;
            rightBox[0] = doubleInv;
        }

        Block putWallSign(int x, int y, int z, BlockFace facing) {
            WallSign wallSign =
                    (WallSign)
                            Proxy.newProxyInstance(
                                    WallSign.class.getClassLoader(),
                                    new Class<?>[] {WallSign.class},
                                    (proxy, method, args) ->
                                            switch (method.getName()) {
                                                case "getFacing" -> facing;
                                                default -> defaultReturn(method.getReturnType());
                                            });
            Block b = makeBlock(x, y, z, Material.OAK_WALL_SIGN, null, wallSign);
            blocks.put(k(x, y, z), b);
            return b;
        }

        private Inventory simpleInventory(InventoryHolder holder) {
            return (Inventory)
                    Proxy.newProxyInstance(
                            Inventory.class.getClassLoader(),
                            new Class<?>[] {Inventory.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getHolder" -> holder;
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private Block makeBlock(int x, int y, int z, Material type, BlockState state, BlockData data) {
            return (Block)
                    Proxy.newProxyInstance(
                            Block.class.getClassLoader(),
                            new Class<?>[] {Block.class},
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "getWorld" -> worldProxy;
                                        case "getX" -> x;
                                        case "getY" -> y;
                                        case "getZ" -> z;
                                        case "getType" -> type;
                                        case "getState" -> state;
                                        case "getBlockData" -> data;
                                        case "getRelative" -> {
                                            if (args != null && args.length == 1 && args[0] instanceof BlockFace face) {
                                                yield getOrAir(
                                                        x + face.getModX(),
                                                        y + face.getModY(),
                                                        z + face.getModZ());
                                            }
                                            yield null;
                                        }
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }

        private static String k(int x, int y, int z) {
            return x + "|" + y + "|" + z;
        }
    }
}

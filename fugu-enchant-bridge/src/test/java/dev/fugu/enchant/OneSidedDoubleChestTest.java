package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

/**
 * B-131 user decision: a double chest with a Bridge-enchanted half protects the whole set. The
 * connected plain half is queued only when it is itself destroyed by the same explosion; a half
 * outside the blast stays in the world. Single chests and both-plain pairs keep vanilla behaviour.
 */
final class OneSidedDoubleChestTest {
    private static final BlockFace PARTNER_SIDE = BlockFace.NORTH;

    @Test
    void bothHalvesOwnSnapshotsAreHandledByTheSnapshotPath() {
        // The plain-half queue must never duplicate a half that has its own snapshot.
        assertFalse(
                PlacedEnchantSnapshotListener.shouldQueuePlainChestHalf(
                        true, true, true, true, false));
    }

    @Test
    void destroyedPlainHalfNextToSnapshotHalfIsQueued() {
        assertTrue(
                PlacedEnchantSnapshotListener.shouldQueuePlainChestHalf(
                        false, true, true, true, false));
    }

    @Test
    void survivingPlainHalfOutsideTheBlastIsNotQueued() {
        // Only blocks actually listed by the explosion may be delivered.
        assertFalse(
                PlacedEnchantSnapshotListener.shouldQueuePlainChestHalf(
                        false, true, true, false, false));
    }

    @Test
    void bothPlainHalvesKeepVanillaBehaviour() {
        assertFalse(
                PlacedEnchantSnapshotListener.shouldQueuePlainChestHalf(
                        false, true, false, true, false));
    }

    @Test
    void singleChestHasNoPlainPartner() {
        assertFalse(
                PlacedEnchantSnapshotListener.shouldQueuePlainChestHalf(
                        false, false, false, true, false));
    }

    @Test
    void alreadyQueuedPlainHalfIsNotQueuedTwice() {
        assertFalse(
                PlacedEnchantSnapshotListener.shouldQueuePlainChestHalf(
                        false, true, true, true, true));
    }

    @Test
    void connectedHalfIsFoundAcrossTheChestFacing() {
        Block partner =
                neighbourBlock(
                        chestData(
                                org.bukkit.block.data.type.Chest.Type.RIGHT, BlockFace.EAST));
        Block block =
                chestBlock(
                        chestData(org.bukkit.block.data.type.Chest.Type.LEFT, BlockFace.EAST),
                        true,
                        partner,
                        BlockFace.NORTH);

        assertSame(partner, PlacedEnchantSnapshotListener.pairedChestHalf(block));
    }

    @Test
    void singleChestHasNoConnectedHalf() {
        Block block =
                chestBlock(
                        chestData(org.bukkit.block.data.type.Chest.Type.SINGLE, BlockFace.EAST),
                        true,
                        stubBlock(),
                        PARTNER_SIDE);

        assertNull(PlacedEnchantSnapshotListener.pairedChestHalf(block));
    }

    @Test
    void differentFacingIsNotAConnectedHalf() {
        Block partner =
                neighbourBlock(
                        chestData(
                                org.bukkit.block.data.type.Chest.Type.RIGHT, BlockFace.WEST));
        Block block =
                chestBlock(
                        chestData(org.bukkit.block.data.type.Chest.Type.LEFT, BlockFace.EAST),
                        true,
                        partner,
                        PARTNER_SIDE);

        assertNull(PlacedEnchantSnapshotListener.pairedChestHalf(block));
    }

    @Test
    void nonDoubleInventoryIsRejected() {
        Block block =
                chestBlock(
                        chestData(org.bukkit.block.data.type.Chest.Type.LEFT, BlockFace.EAST),
                        false,
                        stubBlock(),
                        PARTNER_SIDE);

        assertNull(PlacedEnchantSnapshotListener.pairedChestHalf(block));
    }

    private static Block chestBlock(
            org.bukkit.block.data.type.Chest data,
            boolean doubleInventory,
            Block partner,
            BlockFace partnerFace) {
        Inventory inventory =
                doubleInventory
                        ? proxy(DoubleChestInventory.class, (p, m, a) -> defaultValue(m.getReturnType()))
                        : proxy(Inventory.class, (p, m, a) -> defaultValue(m.getReturnType()));
        Chest state =
                proxy(
                        Chest.class,
                        (p, m, a) ->
                                switch (m.getName()) {
                                    case "getInventory" -> inventory;
                                    default -> defaultValue(m.getReturnType());
                                });
        return proxy(
                Block.class,
                (p, m, a) ->
                        switch (m.getName()) {
                            case "getBlockData" -> data;
                            case "getState" -> state;
                            case "getRelative" -> a[0] == partnerFace ? partner : stubBlock();
                            default -> defaultValue(m.getReturnType());
                        });
    }

    private static Block neighbourBlock(org.bukkit.block.data.type.Chest data) {
        return proxy(
                Block.class,
                (p, m, a) ->
                        switch (m.getName()) {
                            case "getBlockData" -> data;
                            default -> defaultValue(m.getReturnType());
                        });
    }

    private static Block stubBlock() {
        BlockData data = proxy(BlockData.class, (p, m, a) -> defaultValue(m.getReturnType()));
        return proxy(
                Block.class,
                (p, m, a) ->
                        switch (m.getName()) {
                            case "getBlockData" -> data;
                            case "getType" -> Material.AIR;
                            default -> defaultValue(m.getReturnType());
                        });
    }

    private static org.bukkit.block.data.type.Chest chestData(
            org.bukkit.block.data.type.Chest.Type type, BlockFace facing) {
        return proxy(
                org.bukkit.block.data.type.Chest.class,
                (p, m, a) ->
                        switch (m.getName()) {
                            case "getType" -> type;
                            case "getFacing" -> facing;
                            default -> defaultValue(m.getReturnType());
                        });
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        return null;
    }
}

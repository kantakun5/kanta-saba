package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.junit.jupiter.api.Test;

final class PlacedEnchantSnapshotListenerTest {
    @Test
    void fallingMaterialsCoverSandGravelAndPowder() {
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.SAND));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.RED_SAND));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.GRAVEL));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.WHITE_CONCRETE_POWDER));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.SUSPICIOUS_SAND));
        assertFalse(PlacedEnchantSnapshotListener.isFallingMaterial(Material.DIRT));
        assertFalse(PlacedEnchantSnapshotListener.isFallingMaterial(null));
    }

    @Test
    void coralIncludesDeadVariants() {
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.TUBE_CORAL));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.TUBE_CORAL_BLOCK));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.TUBE_CORAL_FAN));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.DEAD_TUBE_CORAL));
        assertTrue(PlacedEnchantSnapshotListener.isCoral(Material.DEAD_TUBE_CORAL_BLOCK));
        assertFalse(PlacedEnchantSnapshotListener.isCoral(Material.SAND));
        assertFalse(PlacedEnchantSnapshotListener.isCoral(null));
    }

    @Test
    void pairedHalfExcludesStairsAndTrapDoorsWhileMatchingDoorsAndBeds() {
        Stairs stairTop = bisectedProxy(Stairs.class, Bisected.Half.TOP);
        Stairs stairBottom = bisectedProxy(Stairs.class, Bisected.Half.BOTTOM);
        TrapDoor trapTop = bisectedProxy(TrapDoor.class, Bisected.Half.TOP);
        TrapDoor trapBottom = bisectedProxy(TrapDoor.class, Bisected.Half.BOTTOM);
        Bisected doorBottom = bisectedProxy(Bisected.class, Bisected.Half.BOTTOM);
        Bisected doorTop = bisectedProxy(Bisected.class, Bisected.Half.TOP);
        Bed bedFoot = bedProxy(Bed.Part.FOOT, BlockFace.SOUTH);
        Bed bedHead = bedProxy(Bed.Part.HEAD, BlockFace.SOUTH);

        assertNull(PlacedEnchantSnapshotListener.pairedHalfOffset(stairTop));
        assertNull(PlacedEnchantSnapshotListener.pairedHalfOffset(trapBottom));
        assertEquals(BlockFace.UP, PlacedEnchantSnapshotListener.pairedHalfOffset(doorBottom));
        assertEquals(BlockFace.DOWN, PlacedEnchantSnapshotListener.pairedHalfOffset(doorTop));
        assertEquals(BlockFace.SOUTH, PlacedEnchantSnapshotListener.pairedHalfOffset(bedFoot));
        assertEquals(BlockFace.NORTH, PlacedEnchantSnapshotListener.pairedHalfOffset(bedHead));

        assertFalse(
                PlacedEnchantSnapshotListener.isMatchedPairedHalf(
                        Material.OAK_STAIRS, stairTop, Material.OAK_STAIRS, stairBottom));
        assertFalse(
                PlacedEnchantSnapshotListener.isMatchedPairedHalf(
                        Material.OAK_TRAPDOOR, trapTop, Material.OAK_TRAPDOOR, trapBottom));
        assertTrue(
                PlacedEnchantSnapshotListener.isMatchedPairedHalf(
                        Material.OAK_DOOR, doorBottom, Material.OAK_DOOR, doorTop));
        assertTrue(
                PlacedEnchantSnapshotListener.isMatchedPairedHalf(
                        Material.RED_BED, bedFoot, Material.RED_BED, bedHead));
        assertFalse(
                PlacedEnchantSnapshotListener.isMatchedPairedHalf(
                        Material.RED_BED, bedFoot, Material.BLUE_BED, bedHead));
    }

    @Test
    void pistonAndExplosionHandlersRunAtHighestAndIgnoreCancelled() throws Exception {
        EventHandler pistonExt =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onPistonExtend", BlockPistonExtendEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, pistonExt.priority());
        assertTrue(pistonExt.ignoreCancelled());

        EventHandler pistonRet =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onPistonRetract", BlockPistonRetractEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, pistonRet.priority());
        assertTrue(pistonRet.ignoreCancelled());

        EventHandler blockExplode =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onExplode", BlockExplodeEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, blockExplode.priority());
        assertTrue(blockExplode.ignoreCancelled());

        EventHandler entityExplode =
                PlacedEnchantSnapshotListener.class
                        .getDeclaredMethod("onExplode", EntityExplodeEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGHEST, entityExplode.priority());
        assertTrue(entityExplode.ignoreCancelled());
    }

    @SuppressWarnings("unchecked")
    private static <T extends BlockData> T bisectedProxy(Class<T> type, Bisected.Half half) {
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) ->
                                "getHalf".equals(method.getName()) ? half : null);
    }

    private static Bed bedProxy(Bed.Part part, BlockFace facing) {
        return (Bed)
                Proxy.newProxyInstance(
                        Bed.class.getClassLoader(),
                        new Class<?>[] {Bed.class},
                        (proxy, method, args) -> {
                            if ("getPart".equals(method.getName())) {
                                return part;
                            }
                            if ("getFacing".equals(method.getName())) {
                                return facing;
                            }
                            return null;
                        });
    }
}

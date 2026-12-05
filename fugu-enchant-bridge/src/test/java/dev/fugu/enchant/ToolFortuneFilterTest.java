package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
import org.bukkit.event.entity.PlayerDeathEvent;
import org.junit.jupiter.api.Test;

final class ToolFortuneFilterTest {
    @Test
    void rejectsUnripeAgeableCropsAndAllowsMatureCrops() {
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.CARROTS, true, 0, 7, false));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.CARROTS, true, 6, 7, false));
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.CARROTS, true, 7, 7, false));

        assertFalse(FortuneRules.canApplyBridgeFortune(Material.POTATOES, true, 0, 7, false));
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.POTATOES, true, 7, 7, false));

        assertFalse(FortuneRules.canApplyBridgeFortune(Material.WHEAT, true, 3, 7, false));
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.WHEAT, true, 7, 7, false));

        assertFalse(FortuneRules.canApplyBridgeFortune(Material.BEETROOTS, true, 2, 3, false));
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.BEETROOTS, true, 3, 3, false));

        assertFalse(FortuneRules.canApplyBridgeFortune(Material.COCOA, true, 1, 2, false));
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.COCOA, true, 2, 2, false));

        assertFalse(FortuneRules.canApplyBridgeFortune(Material.SWEET_BERRY_BUSH, true, 2, 3, false));
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.SWEET_BERRY_BUSH, true, 3, 3, false));
    }

    @Test
    void rejectsSeaPicklePlayerPlacedBlocksAndSelfDrops() {
        assertFalse(VanillaFortuneBlocks.affects(Material.SEA_PICKLE));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.SEA_PICKLE, false, 0, 0, false));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.SEA_PICKLE, false, 0, 0, true));

        // Natural glowstone / melon / ores work; player-placed ones are blocked
        assertTrue(FortuneRules.canApplyBridgeFortune(Material.GLOWSTONE, false, 0, 0, false));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.GLOWSTONE, false, 0, 0, true));

        assertTrue(FortuneRules.canApplyBridgeFortune(Material.MELON, false, 0, 0, false));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.MELON, false, 0, 0, true));

        assertTrue(FortuneRules.canApplyBridgeFortune(Material.DIAMOND_ORE, false, 0, 0, false));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.DIAMOND_ORE, false, 0, 0, true));

        // Self-drop guard: glowstone block or non-crop self-drop cannot multiply, mature wheat can
        assertFalse(FortuneRules.canMultiplyDrop(Material.GLOWSTONE, false, Material.GLOWSTONE));
        assertTrue(FortuneRules.canMultiplyDrop(Material.GLOWSTONE, false, Material.GLOWSTONE_DUST));
        assertFalse(FortuneRules.canMultiplyDrop(Material.SEA_PICKLE, false, Material.SEA_PICKLE));
        assertFalse(FortuneRules.canMultiplyDrop(Material.OAK_LEAVES, false, Material.OAK_LEAVES));
        assertTrue(FortuneRules.canMultiplyDrop(Material.WHEAT, true, Material.WHEAT));
    }

    @Test
    void silkChestProcBlocksCropsFrostedIceAndSelfPlacedBlocks() {
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.WHEAT, true));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.CARROTS, true));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.FROSTED_ICE, true));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.BEDROCK, false));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.SEA_PICKLE, false));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.SNOW, false));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.AIR, false));
        assertTrue(SilkMining.isEligibleChestProcBlock(Material.STONE, false));
        assertTrue(SilkMining.isEligibleChestProcBlock(Material.DIAMOND_ORE, false));
        assertTrue(SilkMining.isEligibleChestProcBlock(Material.OAK_LOG, false));
        assertFalse(SilkMining.isEligibleChestProcBlock(Material.STONE, null, true));
    }

    @Test
    void placedBlockTrackerPacksNegativeCoordinatesAndHandlesEvictionAndRemoval() {
        long neg = PlacedBlockTracker.packLocalPos(-17, -64, 31);
        assertEquals(15, PlacedBlockTracker.unpackLocalX(neg));
        assertEquals(15, PlacedBlockTracker.unpackLocalZ(neg));
        assertEquals(-64, PlacedBlockTracker.unpackY(neg));

        long high = PlacedBlockTracker.packLocalPos(5, 319, -2);
        assertEquals(5, PlacedBlockTracker.unpackLocalX(high));
        assertEquals(14, PlacedBlockTracker.unpackLocalZ(high));
        assertEquals(319, PlacedBlockTracker.unpackY(high));

        long[] arr = null;
        for (int i = 0; i < 10; i++) {
            arr = PlacedBlockTracker.appendPlacedKey(arr, PlacedBlockTracker.packLocalPos(i, 64, 0), 8);
        }
        assertEquals(8, arr.length);
        assertFalse(PlacedBlockTracker.containsPlacedKey(arr, PlacedBlockTracker.packLocalPos(0, 64, 0)));
        assertFalse(PlacedBlockTracker.containsPlacedKey(arr, PlacedBlockTracker.packLocalPos(1, 64, 0)));
        assertTrue(PlacedBlockTracker.containsPlacedKey(arr, PlacedBlockTracker.packLocalPos(9, 64, 0)));

        long target = PlacedBlockTracker.packLocalPos(5, 64, 0);
        arr = PlacedBlockTracker.removePlacedKey(arr, target);
        assertFalse(PlacedBlockTracker.containsPlacedKey(arr, target));
        assertEquals(7, arr.length);

        assertFalse(PlacedBlockTracker.shouldTrackPlacement(Material.CARROTS, true));
        assertFalse(PlacedBlockTracker.shouldTrackPlacement(Material.WHEAT, true));
        assertTrue(PlacedBlockTracker.shouldTrackPlacement(Material.GLOWSTONE, false));
        assertTrue(PlacedBlockTracker.shouldTrackPlacement(Material.DIAMOND_ORE, false));
        assertTrue(PlacedBlockTracker.shouldTrackPlacement(Material.OAK_LOG, false));
        assertTrue(PlacedBlockTracker.shouldTrackPlacement(Material.SEA_PICKLE, false));
    }

    @Test
    void deathPriorityOrderRunsBindingBeforeVanishingBeforeMonitor() throws Exception {
        EventHandler binding =
                BindingCurseListener.class
                        .getDeclaredMethod("onDeath", PlayerDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        EventHandler vanishing =
                VanishingCurseListener.class
                        .getDeclaredMethod("onDeath", PlayerDeathEvent.class)
                        .getAnnotation(EventHandler.class);
        assertEquals(EventPriority.NORMAL, binding.priority());
        assertEquals(EventPriority.HIGH, vanishing.priority());
        assertTrue(binding.priority().compareTo(vanishing.priority()) < 0);
    }

    @Test
    void pairedHalfExcludesStairsTrapDoorsAndMismatchedNeighbors() {
        Stairs stairTop = bisectedProxy(Stairs.class, Bisected.Half.TOP);
        Stairs stairBottom = bisectedProxy(Stairs.class, Bisected.Half.BOTTOM);
        TrapDoor trapTop = bisectedProxy(TrapDoor.class, Bisected.Half.TOP);
        TrapDoor trapBottom = bisectedProxy(TrapDoor.class, Bisected.Half.BOTTOM);
        Bisected doorBottom = bisectedProxy(Bisected.class, Bisected.Half.BOTTOM);
        Bisected doorTop = bisectedProxy(Bisected.class, Bisected.Half.TOP);
        Bed bedFoot = bedProxy(Bed.Part.FOOT, BlockFace.SOUTH);
        Bed bedHead = bedProxy(Bed.Part.HEAD, BlockFace.SOUTH);

        assertEquals(null, PlacedBlockTracker.pairedHalfOffset(stairTop));
        assertEquals(null, PlacedBlockTracker.pairedHalfOffset(trapBottom));
        assertEquals(BlockFace.UP, PlacedBlockTracker.pairedHalfOffset(doorBottom));
        assertEquals(BlockFace.DOWN, PlacedBlockTracker.pairedHalfOffset(doorTop));
        assertEquals(BlockFace.SOUTH, PlacedBlockTracker.pairedHalfOffset(bedFoot));
        assertEquals(BlockFace.NORTH, PlacedBlockTracker.pairedHalfOffset(bedHead));

        assertFalse(
                PlacedBlockTracker.isMatchedPairedHalf(
                        Material.OAK_STAIRS, stairTop, Material.OAK_STAIRS, stairBottom));
        assertFalse(
                PlacedBlockTracker.isMatchedPairedHalf(
                        Material.OAK_TRAPDOOR, trapTop, Material.OAK_TRAPDOOR, trapBottom));
        assertFalse(
                PlacedBlockTracker.isMatchedPairedHalf(
                        Material.OAK_DOOR, doorBottom, Material.DIAMOND_ORE, doorTop));
        assertTrue(
                PlacedBlockTracker.isMatchedPairedHalf(
                        Material.OAK_DOOR, doorBottom, Material.OAK_DOOR, doorTop));
        assertTrue(
                PlacedBlockTracker.isMatchedPairedHalf(
                        Material.RED_BED, bedFoot, Material.RED_BED, bedHead));
        assertFalse(
                PlacedBlockTracker.isMatchedPairedHalf(
                        Material.RED_BED, bedFoot, Material.BLUE_BED, bedHead));
    }

    @Test
    void formedGeneratorBlockTracksOnlyCobbleStoneObsidianBasaltAndDeepslate() {
        assertTrue(PlacedBlockTracker.isFormedGeneratorBlock(Material.COBBLESTONE));
        assertTrue(PlacedBlockTracker.isFormedGeneratorBlock(Material.STONE));
        assertTrue(PlacedBlockTracker.isFormedGeneratorBlock(Material.OBSIDIAN));
        assertTrue(PlacedBlockTracker.isFormedGeneratorBlock(Material.BASALT));
        assertTrue(PlacedBlockTracker.isFormedGeneratorBlock(Material.COBBLED_DEEPSLATE));
        assertTrue(PlacedBlockTracker.isFormedGeneratorBlock(Material.DEEPSLATE));

        assertFalse(PlacedBlockTracker.isFormedGeneratorBlock(Material.DIAMOND_ORE));
        assertFalse(PlacedBlockTracker.isFormedGeneratorBlock(Material.GLOWSTONE));
        assertFalse(PlacedBlockTracker.isFormedGeneratorBlock(Material.AIR));
        assertFalse(PlacedBlockTracker.isFormedGeneratorBlock(null));
    }

    @SuppressWarnings("unchecked")
    private static <T extends BlockData> T bisectedProxy(Class<T> type, Bisected.Half half) {
        return (T)
                Proxy.newProxyInstance(
                        type.getClassLoader(),
                        new Class<?>[] {type},
                        (proxy, method, args) -> {
                            if ("getHalf".equals(method.getName())) {
                                return half;
                            }
                            return null;
                        });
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

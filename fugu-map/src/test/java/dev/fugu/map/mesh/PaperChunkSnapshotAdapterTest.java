package dev.fugu.map.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.map.core.mesh.BlockRenderCategory;
import dev.fugu.map.core.mesh.PrimitiveShape;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Function;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PaperChunkSnapshotAdapterTest {

    @BeforeAll
    static void bootstrapPaper() {
        HeadlessPaperTestSupport.ensureInitialized();
    }

    private static ChunkSnapshot snapshot(Function<int[], Material> byCoords) {
        return (ChunkSnapshot) Proxy.newProxyInstance(PaperChunkSnapshotAdapterTest.class.getClassLoader(),
                new Class<?>[] {ChunkSnapshot.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getBlockType" -> byCoords.apply(new int[] {
                            (Integer) args[0], (Integer) args[1], (Integer) args[2]});
                    case "getBiome" -> null;
                    case "getBlockSkyLight" -> 15;
                    case "getBlockEmittedLight" -> 0;
                    case "getHighestBlockYAt" -> 63;
                    case "getX", "getZ" -> 0;
                    case "getWorldName" -> "world";
                    case "toString" -> "FakeChunkSnapshot";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> {
                        Class<?> r = method.getReturnType();
                        if (r == boolean.class) {
                            yield false;
                        }
                        if (r.isPrimitive()) {
                            yield 0;
                        }
                        yield null;
                    }
                });
    }

    private static ChunkSnapshot stoneBelow64() {
        return snapshot(c -> c[1] < 64 ? Material.STONE : Material.AIR);
    }

    @Test
    void sectionInputMapsStoneToFullOpaqueAndAirAbove() {
        var adapter = new PaperChunkSnapshotAdapter();
        // 絶対セクション座標: sectionY=0 は worldY 0..15（全て石）。
        var input = adapter.sectionInput(stoneBelow64(),
                PaperChunkSnapshotAdapter.NeighborSnapshots.none(), -64, 319, 0, List.of());
        assertEquals(BlockRenderCategory.FULL_OPAQUE, input.categoryAt(0, 0, 0));
        assertEquals(BlockRenderCategory.FULL_OPAQUE, input.categoryAt(15, 15, 15));
        assertEquals(input.textureLayerIdAt(0, 0, 0), input.textureLayerIdAt(3, 3, 3));
        // Overworld 負Y: sectionY=-4 は worldY -64..-49（地表下で石）。
        var negative = adapter.sectionInput(stoneBelow64(),
                PaperChunkSnapshotAdapter.NeighborSnapshots.none(), -64, 319, -4, List.of());
        assertEquals(BlockRenderCategory.FULL_OPAQUE, negative.categoryAt(0, 0, 0));
        assertEquals(BlockRenderCategory.FULL_OPAQUE, negative.categoryAt(15, 15, 15));
        // sectionY=4: worldY 64..79 は空気（地表sectionY=3の上が境界面）。
        var airSection = adapter.sectionInput(stoneBelow64(),
                PaperChunkSnapshotAdapter.NeighborSnapshots.none(), -64, 319, 4, List.of());
        assertEquals(BlockRenderCategory.AIR, airSection.categoryAt(0, 0, 0));
        // sectionY=3: worldY 48..63 は石（64ブロックシフトなしの絶対座標確認）。
        var surface = adapter.sectionInput(stoneBelow64(),
                PaperChunkSnapshotAdapter.NeighborSnapshots.none(), -64, 319, 3, List.of());
        assertEquals(BlockRenderCategory.FULL_OPAQUE, surface.categoryAt(0, 15, 0));
    }

    @Test
    void neighborOpaqueReadFromAdjacentSnapshotsAndBoundaryCells() {
        var adapter = new PaperChunkSnapshotAdapter();
        ChunkSnapshot westStone = snapshot(c -> Material.STONE);
        ChunkSnapshot westAir = snapshot(c -> Material.AIR);
        var withWest = adapter.sectionInput(stoneBelow64(),
                new PaperChunkSnapshotAdapter.NeighborSnapshots(westStone, null, null, null),
                -64, 319, 0, List.of());
        var idx = dev.fugu.map.core.mesh.ChunkSectionInput.neighborIndex(
                dev.fugu.map.core.mesh.MeshBlockFacing.WEST, 5, 5);
        assertTrue(withWest.isNeighborOpaque(dev.fugu.map.core.mesh.MeshBlockFacing.WEST, idx));
        var withoutWest = adapter.sectionInput(stoneBelow64(),
                new PaperChunkSnapshotAdapter.NeighborSnapshots(westAir, null, null, null),
                -64, 319, 0, List.of());
        assertEquals(false, withoutWest.isNeighborOpaque(dev.fugu.map.core.mesh.MeshBlockFacing.WEST, idx));
        // DOWN 隣接は同一スナップショットの下境界セル（worldY=-1 も石）。
        var downIdx = dev.fugu.map.core.mesh.ChunkSectionInput.neighborIndex(
                dev.fugu.map.core.mesh.MeshBlockFacing.DOWN, 3, 3);
        assertTrue(withWest.isNeighborOpaque(dev.fugu.map.core.mesh.MeshBlockFacing.DOWN, downIdx));
    }

    @Test
    void categoryAndShapeMapping() {
        assertEquals(BlockRenderCategory.PRIMITIVE_SHAPE,
                PaperChunkSnapshotAdapter.categoryFor(Material.OAK_SLAB));
        assertEquals(PrimitiveShape.SLAB_BOTTOM,
                PaperChunkSnapshotAdapter.shapeFor(Material.OAK_SLAB));
        assertEquals(PrimitiveShape.STAIR,
                PaperChunkSnapshotAdapter.shapeFor(Material.OAK_STAIRS));
        assertEquals(PrimitiveShape.FENCE,
                PaperChunkSnapshotAdapter.shapeFor(Material.OAK_FENCE));
        assertEquals(PrimitiveShape.GLASS_PANE,
                PaperChunkSnapshotAdapter.shapeFor(Material.GLASS_PANE));
        assertEquals(BlockRenderCategory.CROSS_QUAD,
                PaperChunkSnapshotAdapter.categoryFor(Material.POPPY));
        assertEquals(BlockRenderCategory.CROSS_QUAD,
                PaperChunkSnapshotAdapter.categoryFor(Material.SHORT_GRASS));
        assertEquals(BlockRenderCategory.TRANSLUCENT,
                PaperChunkSnapshotAdapter.categoryFor(Material.WATER));
        assertEquals(BlockRenderCategory.TRANSLUCENT,
                PaperChunkSnapshotAdapter.categoryFor(Material.GLASS));
        assertEquals(BlockRenderCategory.AIR,
                PaperChunkSnapshotAdapter.categoryFor(Material.AIR));
        assertEquals(BlockRenderCategory.FULL_OPAQUE,
                PaperChunkSnapshotAdapter.categoryFor(Material.DIRT));
    }

    @Test
    void probeSurfaceSelectsHighestOpaqueCell() {
        var adapter = new PaperChunkSnapshotAdapter();
        var probe = adapter.probe(stoneBelow64(), -64, 319);
        assertTrue(probe.probe(0, 63, 0).opaque());
        assertTrue(probe.probe(0, 64, 0).isAir());
        var tile = new dev.fugu.map.core.mesh.Tile2DBuilder().buildSurface(probe, -64, 319);
        assertEquals(63, tile.surfaceYAt(0, 0));
        assertEquals(63, tile.surfaceYAt(15, 15));
    }

    @Test
    void overlayConversionUsesLocalCoordinates() {
        String sha = "a".repeat(64);
        var visual = new CustomBlockMapQuerySpi.PlacedCustomBlockVisual(
                20, 70, -3, CustomBlockMapQuerySpi.BlockFacing.NORTH, (byte) 2, sha, 32,
                CustomBlockMapQuerySpi.CustomBlockRenderLayer.CUTOUT, 7);
        // chunk(1,-1) sectionY=4(worldY 64..79): local=(4,6,13)
        var overlay = PaperChunkSnapshotAdapter.overlayForSection(visual, 1, -1, 4);
        assertTrue(overlay.isPresent());
        assertEquals(4, overlay.get().x());
        assertEquals(6, overlay.get().y());
        assertEquals(13, overlay.get().z());
        assertEquals(dev.fugu.map.core.mesh.MeshBlockFacing.NORTH, overlay.get().facing());
        assertEquals(dev.fugu.map.core.mesh.CustomBlockRenderLayer.CUTOUT, overlay.get().renderLayer());
        assertEquals(sha, overlay.get().textureSha256());
        // 別セクションでは空。
        assertTrue(PaperChunkSnapshotAdapter.overlayForSection(visual, 1, -1, 3).isEmpty());
        assertTrue(PaperChunkSnapshotAdapter.overlayForSection(visual, 0, -1, 4).isEmpty());
        assertEquals(1, PaperChunkSnapshotAdapter.overlaysForSection(
                List.of(visual), 1, -1, 4).size());
    }
}

package dev.fugu.map.mesh;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.map.config.FuguMapConfig;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChunkMeshSchedulerTest {

    @BeforeAll
    static void bootstrapPaper() {
        HeadlessPaperTestSupport.ensureInitialized();
    }

    private ChunkMeshScheduler scheduler;
    private AtomicLong clock;

    @BeforeEach
    void setUp() {
        scheduler = new ChunkMeshScheduler(null, FuguMapConfig.defaults(), null, () -> null);
        scheduler.setDirectModeForTesting(true);
        clock = new AtomicLong(10_000L);
        scheduler.setClockForTesting(clock::get);
        scheduler.setTpsSupplierForTesting(() -> 20.0);
    }

    private static ChunkSnapshot fakeSnapshot() {
        return (ChunkSnapshot) Proxy.newProxyInstance(ChunkMeshSchedulerTest.class.getClassLoader(),
                new Class<?>[] {ChunkSnapshot.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getBlockType" -> {
                        int y = (Integer) args[1];
                        yield y < 64 ? Material.STONE : Material.AIR;
                    }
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

    @Test
    void unmappedWorldIsRejectedAndDuplicatesMerge() {
        scheduler.markDirty("fugu_raid", 0, 0, 0);
        assertEquals(0, scheduler.pendingDirtyCount());
        scheduler.markDirty("world", 1, 4, 2);
        scheduler.markDirty("world", 1, 4, 2);
        scheduler.markDirty("world", 1, 4, 2);
        assertEquals(1, scheduler.pendingDirtyCount());
        scheduler.markDirty("world_nether", 1, 4, 2);
        assertEquals(2, scheduler.pendingDirtyCount());
    }

    @Test
    void queueCapacityCapsAt256() {
        for (int i = 0; i < 300; i++) {
            scheduler.markDirty("world", i, 0, 0);
        }
        assertEquals(256, scheduler.pendingDirtyCount());
    }

    @Test
    void debounceDelaysProcessingUntilDeadline() {
        scheduler.setColumnSnapshotHookForTesting(col -> fakeSnapshot());
        List<ChunkMeshScheduler.MeshUpdate> meshes = new ArrayList<>();
        scheduler.addMeshUpdateListener(meshes::add);
        scheduler.markDirty("world", 0, 0, 0);

        // デバウンス 1000ms 未満は投入されない。
        assertEquals(0, scheduler.processDue(clock.get() + 999));
        assertEquals(1, scheduler.pendingDirtyCount());
        assertTrue(meshes.isEmpty());

        // 期限到達で投入され、同期実行で FM3D が届く。
        assertEquals(1, scheduler.processDue(clock.get() + 1000));
        assertEquals(0, scheduler.pendingDirtyCount());
        assertEquals(1, meshes.size());
        ChunkMeshScheduler.MeshUpdate update = meshes.get(0);
        assertEquals("world", update.world());
        assertEquals(0, update.sectionY());
        assertTrue(update.fm3dBytes().length > 21);
        assertEquals("FM3D", new String(update.fm3dBytes(), 0, 4, StandardCharsets.US_ASCII));

        // タイルもキャッシュされる（FMT1）。
        var tile = scheduler.cachedTilePayload("world", 0, 0);
        assertTrue(tile.isPresent());
        assertEquals("FMT1", new String(tile.get(), 0, 4, StandardCharsets.US_ASCII));
    }

    @Test
    void tpsThrottlingPausesProcessingAndInitialScan() {
        scheduler.setColumnSnapshotHookForTesting(col -> fakeSnapshot());
        scheduler.setTpsSupplierForTesting(() -> 10.0);
        scheduler.markDirty("world", 0, 4, 0);
        assertTrue(scheduler.isTpsThrottled());
        assertEquals(0, scheduler.processDue(clock.get() + 60_000));
        assertEquals(1, scheduler.pendingDirtyCount());
        assertEquals(0, scheduler.runInitialScanBatch());

        scheduler.setTpsSupplierForTesting(() -> 20.0);
        assertFalse(scheduler.isTpsThrottled());
        assertEquals(1, scheduler.processDue(clock.get() + 60_000));
        assertEquals(0, scheduler.pendingDirtyCount());
    }

    @Test
    void perTickColumnLimitIsRespected() {
        scheduler.setColumnSnapshotHookForTesting(col -> fakeSnapshot());
        // 既定 mesherMaxChunksPerTick=2: 3列汚損しても2列だけ投入される。
        scheduler.markDirty("world", 0, 4, 0);
        scheduler.markDirty("world", 1, 4, 0);
        scheduler.markDirty("world", 2, 4, 0);
        assertEquals(2, scheduler.processDue(clock.get() + 5_000));
        assertEquals(1, scheduler.pendingDirtyCount());
        assertEquals(1, scheduler.processDue(clock.get() + 5_000));
        assertEquals(0, scheduler.pendingDirtyCount());
    }

    @Test
    void customBlockVisualChangeMarksDirtyOnlyForMappedWorlds() {
        scheduler.onCustomBlockVisualChanged("fugu_hunt_arena", 17, 65, 17);
        assertEquals(0, scheduler.pendingDirtyCount());
        // セクション内部ブロックは単一セクションのみ汚損される。
        scheduler.onCustomBlockVisualChanged("world", 17, 65, 17);
        assertEquals(1, scheduler.pendingDirtyCount());
    }

    @Test
    void initialScanRejectsUnmappedWorld() {
        assertEquals(0, scheduler.beginInitialScan("fugu_raid", 0, 0, 2));
        assertEquals(0, scheduler.initialScanPendingCount());
        // ワールド不在（サーバなし）でも 0 件で安全に終了する。
        assertEquals(0, scheduler.beginInitialScan("world", 0, 0, 2));
    }

    @Test
    void tileListenerReceivesRevAndPayload() {
        scheduler.setColumnSnapshotHookForTesting(col -> fakeSnapshot());
        List<ChunkMeshScheduler.TileUpdate> tiles = new ArrayList<>();
        scheduler.addTileUpdateListener(tiles::add);
        scheduler.markDirty("world", 3, 4, -2);
        scheduler.processDue(clock.get() + 2_000);
        assertEquals(1, tiles.size());
        assertEquals(3, tiles.get(0).chunkX());
        assertEquals(-2, tiles.get(0).chunkZ());
        assertTrue(tiles.get(0).rev() >= 1);
        assertNotNull(tiles.get(0).tilePayloadBytes());
    }

    @Test
    void toChunkTileBuildsValidFmt1Frame() {
        var probe = new PaperChunkSnapshotAdapter().probe(fakeSnapshot(), -64, 319);
        var tile = new dev.fugu.map.core.mesh.Tile2DBuilder().buildSurface(probe, -64, 319);
        var chunkTile = ChunkMeshScheduler.toChunkTile(0, 0, 7, tile, null);
        var frame = new dev.fugu.map.core.protocol.MapTileCodec.Frame(7, List.of(chunkTile));
        var decoded = dev.fugu.map.core.protocol.MapTileCodec.decode(
                dev.fugu.map.core.protocol.MapTileCodec.encode(frame));
        assertEquals(7, decoded.worldGen());
        assertEquals(1, decoded.chunks().size());
        assertEquals(256, decoded.chunks().get(0).surfaceIndices().length);
    }

    // ---------------------------------------------------------------- patrol regression

    private ChunkMeshScheduler newScheduler() {
        ChunkMeshScheduler s = new ChunkMeshScheduler(null, FuguMapConfig.defaults(), null, () -> null);
        s.setDirectModeForTesting(true);
        s.setClockForTesting(clock::get);
        s.setTpsSupplierForTesting(() -> 20.0);
        return s;
    }

    @Test
    void netherCeilingCutOnlyAppliesToUpperSections() {
        // 床(y<32の石)＋天井スラブ(y>=120の石)、中間は空気のネザー風チャンク。
        ChunkSnapshot nether = snapshotOf(c -> c[1] < 32 || c[1] >= 120 ? Material.STONE : Material.AIR);
        scheduler.setColumnSnapshotHookForTesting(col -> nether);
        List<ChunkMeshScheduler.MeshUpdate> meshes = new ArrayList<>();
        scheduler.addMeshUpdateListener(meshes::add);
        scheduler.markDirty("world_nether", 0, 0, 0);
        scheduler.markDirty("world_nether", 0, 7, 0);
        scheduler.processDue(clock.get() + 5_000);

        var floor = meshes.stream().filter(u -> u.sectionY() == 0).findFirst().orElseThrow();
        var ceiling = meshes.stream().filter(u -> u.sectionY() == 7).findFirst().orElseThrow();
        // sectionY=0: 天井カットを適用しないため床が残る。
        var floorPayload = dev.fugu.map.core.mesh.MapMesh3DCodec.decode(floor.fm3dBytes());
        assertFalse(floorPayload.opaqueQuads().isEmpty()
                && floorPayload.translucentQuads().isEmpty()
                && floorPayload.primitiveQuads().isEmpty());
        // sectionY=7: 天井連続層はカットされクワッドが消える。
        var ceilingPayload = dev.fugu.map.core.mesh.MapMesh3DCodec.decode(ceiling.fm3dBytes());
        assertTrue(ceilingPayload.opaqueQuads().isEmpty()
                && ceilingPayload.translucentQuads().isEmpty()
                && ceilingPayload.primitiveQuads().isEmpty());
    }

    private static ChunkSnapshot snapshotOf(java.util.function.Function<int[], Material> byCoords) {
        return (ChunkSnapshot) Proxy.newProxyInstance(ChunkMeshSchedulerTest.class.getClassLoader(),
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

    @Test
    void neighborCacheLruBoundsAndInvalidatesOnMarkDirty() {
        java.util.Map<ChunkMeshScheduler.ColumnKey, ChunkSnapshot> latest = new java.util.HashMap<>();
        scheduler.setColumnSnapshotHookForTesting(col -> {
            ChunkSnapshot snap = (ChunkSnapshot) Proxy.newProxyInstance(
                    ChunkMeshSchedulerTest.class.getClassLoader(),
                    new Class<?>[] {ChunkSnapshot.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getBlockType" -> {
                            int y = (Integer) args[1];
                            yield y < 64 ? Material.STONE : Material.AIR;
                        }
                        case "getBiome" -> null;
                        case "getBlockSkyLight" -> 15;
                        case "getBlockEmittedLight" -> 0;
                        case "toString" -> "Snap";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> method.getReturnType().isPrimitive() ? 0 : null;
                    });
            latest.put(col, snap);
            return snap;
        });
        for (int i = 0; i < 260; i++) {
            scheduler.markDirty("world", i, 0, 0);
            scheduler.processDue(clock.get() + 5_000);
        }
        assertEquals(256, scheduler.neighborCacheSizeForTesting());
        var col0 = new ChunkMeshScheduler.ColumnKey("world", 0, 0);
        // markDirty で該当列キャッシュは必ず無効化される。
        scheduler.markDirty("world", 0, 0, 0);
        assertEquals(null, scheduler.cachedNeighborForTesting(col0));
        // 再処理で最新スナップショットが反映される。
        ChunkSnapshot stale = latest.get(col0);
        scheduler.processDue(clock.get() + 5_000);
        assertTrue(scheduler.cachedNeighborForTesting(col0) != null
                && scheduler.cachedNeighborForTesting(col0) != stale);
    }

    @Test
    void boundaryBlocksDirtyNeighborSections() {
        ChunkMeshScheduler s1 = newScheduler();
        s1.onCustomBlockVisualChanged("world", 16, 65, 17);
        assertEquals(2, s1.pendingDirtyCount());

        ChunkMeshScheduler s2 = newScheduler();
        s2.onCustomBlockVisualChanged("world", 17, 64, 17);
        assertEquals(2, s2.pendingDirtyCount());

        ChunkMeshScheduler s3 = newScheduler();
        s3.onCustomBlockVisualChanged("world", 17, 65, 15);
        assertEquals(2, s3.pendingDirtyCount());

        ChunkMeshScheduler s4 = newScheduler();
        s4.onCustomBlockVisualChanged("world", 17, 65, 17);
        assertEquals(1, s4.pendingDirtyCount());
    }

    @Test
    void overworldTileIncludesCaveLayer() {
        scheduler.setColumnSnapshotHookForTesting(col -> fakeSnapshot());
        scheduler.markDirty("world", 5, 0, 5);
        scheduler.processDue(clock.get() + 5_000);
        var payload = scheduler.cachedTilePayload("world", 5, 5).orElseThrow();
        var frame = dev.fugu.map.core.protocol.MapTileCodec.decode(payload);
        var chunk = frame.chunks().get(0);
        assertTrue(chunk.cavePaletteArgb().length > 0);
        assertEquals(256, chunk.caveIndices().length);
        assertEquals(256, chunk.caveElevations().length);
    }

    private static org.bukkit.World fakeWorld(String name) {
        return (org.bukkit.World) Proxy.newProxyInstance(ChunkMeshSchedulerTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.World.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getEnvironment" -> org.bukkit.World.Environment.NORMAL;
                    case "getMinHeight" -> -64;
                    case "getMaxHeight" -> 320;
                    case "isChunkGenerated" -> true;
                    case "getChunkAtAsync" -> {
                        int cx = (Integer) args[0];
                        if (cx == 99) {
                            yield java.util.concurrent.CompletableFuture.failedFuture(
                                    new IllegalStateException("load failed"));
                        }
                        yield java.util.concurrent.CompletableFuture.completedFuture(fakeChunk(cx, (Integer) args[1]));
                    }
                    case "toString" -> "FakeWorld(" + name + ")";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> method.getReturnType().isPrimitive() ? 0 : null;
                });
    }

    private static org.bukkit.Chunk fakeChunk(int cx, int cz) {
        return (org.bukkit.Chunk) Proxy.newProxyInstance(ChunkMeshSchedulerTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.Chunk.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getX" -> cx;
                    case "getZ" -> cz;
                    case "toString" -> "FakeChunk";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> method.getReturnType().isPrimitive() ? 0 : null;
                });
    }

    /** リスナー登録を記録する最小 SPI ダブル。 */
    private static final class FakeSpi implements CustomBlockMapQuerySpi {
        final List<CustomBlockVisualListener> listeners = new ArrayList<>();
        final List<PlacedCustomBlockVisual> visuals;

        FakeSpi(List<PlacedCustomBlockVisual> visuals) {
            this.visuals = visuals;
        }

        @Override
        public List<PlacedCustomBlockVisual> snapshotChunkVisuals(String worldName, int chunkX, int chunkZ) {
            return visuals;
        }

        @Override
        public void addVisualListener(CustomBlockVisualListener listener) {
            listeners.add(listener);
        }

        @Override
        public void removeVisualListener(CustomBlockVisualListener listener) {
            listeners.remove(listener);
        }
    }

    @Test
    void attachedSpiSurvivesProcessDueWithNullSupplierCtor() {
        // 本番と同じ3引数コンストラクタ（customBlockSpiSupplier == null）。
        ChunkMeshScheduler prod = new ChunkMeshScheduler(null, null, () -> FuguMapConfig.defaults());
        prod.setDirectModeForTesting(true);
        prod.setClockForTesting(clock::get);
        prod.setTpsSupplierForTesting(() -> 20.0);
        prod.setColumnSnapshotHookForTesting(col -> fakeSnapshot());
        String sha = "b".repeat(64);
        var visual = new CustomBlockMapQuerySpi.PlacedCustomBlockVisual(
                3, 5, 3, CustomBlockMapQuerySpi.BlockFacing.NORTH, (byte) 1, sha, 16,
                CustomBlockMapQuerySpi.CustomBlockRenderLayer.SOLID, 10);
        FakeSpi spi = new FakeSpi(List.of(visual));
        prod.attachCustomBlockSpi(spi);
        assertEquals(1, spi.listeners.size());

        List<ChunkMeshScheduler.MeshUpdate> meshes = new ArrayList<>();
        prod.addMeshUpdateListener(meshes::add);
        prod.markDirty("world", 0, 0, 0);
        assertEquals(1, prod.processDue(clock.get() + 5_000));

        // processDue 後も外部アタッチ済みリスナーが維持される（即解除バグの再発防止）。
        assertEquals(1, spi.listeners.size());
        assertTrue(spi.listeners.contains(prod));
        // カスタムブロックオーバーレイが FM3D へ出力される。
        assertEquals(1, meshes.size());
        var payload = dev.fugu.map.core.mesh.MapMesh3DCodec.decode(meshes.get(0).fm3dBytes());
        assertEquals(1, payload.customBlockOverlays().size());
        assertEquals(3, payload.customBlockOverlays().get(0).x());
        assertEquals(5, payload.customBlockOverlays().get(0).y());
        assertEquals(sha, payload.customBlockOverlays().get(0).textureSha256());
    }

    @Test
    void overworldCaveLayerDiffersFromSurfaceLayer() {
        // 地表: y>=80 草、64..79 石。地下空洞: y=50..55 空気、その下 y=49 グロウストーン床。
        ChunkSnapshot snapshot = snapshotOf(c -> {
            int y = c[1];
            if (y >= 80) {
                return Material.GRASS_BLOCK;
            }
            if (y >= 56 && y < 80) {
                return Material.STONE;
            }
            if (y >= 50 && y < 56) {
                return Material.AIR;
            }
            if (y == 49) {
                return Material.GLOWSTONE;
            }
            return Material.DEEPSLATE;
        });
        scheduler.setColumnSnapshotHookForTesting(col -> snapshot);
        scheduler.markDirty("world", 0, 0, 0);
        scheduler.processDue(clock.get() + 5_000);
        var payload = scheduler.cachedTilePayload("world", 0, 0).orElseThrow();
        var chunk = dev.fugu.map.core.protocol.MapTileCodec.decode(payload).chunks().get(0);
        assertTrue(chunk.cavePaletteArgb().length > 0);
        assertEquals(256, chunk.caveIndices().length);
        // 洞窟レイヤーは地表の複製ではなく、実際に異なるパレット/標高を持つ。
        assertFalse(java.util.Arrays.equals(chunk.paletteArgb(), chunk.cavePaletteArgb()));
        assertFalse(java.util.Arrays.equals(
                chunk.surfaceElevations(), chunk.caveElevations()));
        assertTrue((chunk.caveElevations()[0] & 0xFF) < (chunk.surfaceElevations()[0] & 0xFF));
    }

    @Test
    void initialScanKeepsMultipleWorldsAndRecoversInFlightOnFailure() {
        ChunkMeshScheduler s = newScheduler();
        s.setWorldResolverForTesting(name -> fakeWorld(name));
        assertEquals(9, s.beginInitialScan("world", 0, 0, 1));
        assertEquals(1, s.beginInitialScan("world_nether", 0, 0, 0));
        // 単一ワールド上書きなし: 両方の予約が残る。
        assertEquals(10, s.initialScanPendingCount());

        assertEquals(1, s.beginInitialScan("world", 99, 0, 0));
        s.runInitialScanBatch();
        // 失敗チャンク(99)を含め全件が完了/失敗処理され inFlight が 0 へ戻る。
        assertEquals(0, s.initialInFlightCountForTesting());
    }
}

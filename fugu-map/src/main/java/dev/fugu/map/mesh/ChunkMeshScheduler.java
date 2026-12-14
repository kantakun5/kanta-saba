package dev.fugu.map.mesh;

import dev.fugu.api.blocks.CustomBlockMapQuerySpi;
import dev.fugu.map.core.mesh.ChunkSectionInput;
import dev.fugu.map.core.mesh.CustomBlockOverlayInput;
import dev.fugu.map.core.mesh.GreedySectionMesher;
import dev.fugu.map.core.mesh.MapMesh3DCodec;
import dev.fugu.map.core.mesh.Tile2DBuilder;
import dev.fugu.map.core.protocol.MapTileCodec;
import dev.fugu.map.db.MapDatabase;
import dev.fugu.map.config.FuguMapConfig;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * チャンクメッシュの差分スケジューラ（B-242b §2.3）。
 *
 * <p>メインスレッドでは {@code ChunkSnapshot(includeBiome=true)} と隣接スナップショット、
 * カスタムブロック配置スナップショットの取得だけを行い（1 tick 最大
 * {@code mesherMaxChunksPerTick} チャンク）、メッシング・圧縮は 2 スレッド固定プールへ渡す。
 * ブロック変更は {@code mesherDebounceMs} のデバウンスキュー（上限 {@code mesherQueueCapacity}・
 * 重複座標マージ）で集約する。許可ワールド外は一切スキャンしない。</p>
 *
 * <p><strong>スレッド契約</strong>: {@link #addMeshUpdateListener} / {@link #addTileUpdateListener}
 * へ登録したリスナーは非同期メッシャーワーカースレッド上で呼ばれる。リスナー側（班4）は
 * Bukkit API 呼び出し前にメインスレッドへマーシャリングすること。</p>
 */
public final class ChunkMeshScheduler implements Listener,
        CustomBlockMapQuerySpi.CustomBlockVisualListener {

    public record MeshUpdate(String world, int chunkX, int sectionY, int chunkZ, long rev, byte[] fm3dBytes) {
        public MeshUpdate {
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(fm3dBytes, "fm3dBytes");
            fm3dBytes = fm3dBytes.clone();
        }

        @Override
        public byte[] fm3dBytes() {
            return fm3dBytes.clone();
        }
    }

    public record TileUpdate(String world, int chunkX, int chunkZ, long rev, byte[] tilePayloadBytes) {
        public TileUpdate {
            Objects.requireNonNull(world, "world");
            Objects.requireNonNull(tilePayloadBytes, "tilePayloadBytes");
            tilePayloadBytes = tilePayloadBytes.clone();
        }

        @Override
        public byte[] tilePayloadBytes() {
            return tilePayloadBytes.clone();
        }
    }

    private record DirtyKey(String world, int chunkX, int sectionY, int chunkZ) {
    }

    record ColumnKey(String world, int chunkX, int chunkZ) {
    }

    private record ColumnTask(ColumnKey column, List<Integer> sectionYs, ChunkSnapshot snapshot,
            PaperChunkSnapshotAdapter.NeighborSnapshots neighbors,
            List<CustomBlockMapQuerySpi.PlacedCustomBlockVisual> placed, int minY, int maxY,
            boolean nether) {
        ColumnTask {
            sectionYs = List.copyOf(sectionYs);
            placed = placed == null ? List.of() : List.copyOf(placed);
            neighbors = neighbors == null ? PaperChunkSnapshotAdapter.NeighborSnapshots.none() : neighbors;
        }
    }

    private static final int MAX_NEIGHBOR_CACHE = 256;
    private static final int MAX_TILE_CACHE = 512;
    private static final int MIN_SECTION_Y_WORLD = -64;
    private static final int MAX_SECTION_Y_WORLD_FALLBACK = 319;

    private final org.bukkit.plugin.Plugin plugin;
    private final Supplier<FuguMapConfig> configSupplier;
    private final MapDatabase database;
    private final Supplier<CustomBlockMapQuerySpi> customBlockSpiSupplier;
    private final PaperChunkSnapshotAdapter adapter = new PaperChunkSnapshotAdapter();
    private final GreedySectionMesher mesher = new GreedySectionMesher();
    private final Tile2DBuilder tileBuilder = new Tile2DBuilder();

    private final Object dirtyLock = new Object();
    private final LinkedHashMap<DirtyKey, Long> dirtySince = new LinkedHashMap<>();
    private final List<Consumer<MeshUpdate>> meshListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final List<Consumer<TileUpdate>> tileListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final Map<ColumnKey, byte[]> tileCache = boundedLru(MAX_TILE_CACHE);
    private final Map<ColumnKey, ChunkSnapshot> neighborCache = boundedLru(MAX_NEIGHBOR_CACHE);
    private final Map<ColumnKey, AtomicLong> localRevisions = new ConcurrentHashMap<>();
    private final Deque<ColumnKey> initialQueue = new ArrayDeque<>();
    private final Set<ColumnKey> initialQueued = new LinkedHashSet<>();
    private final AtomicInteger initialInFlight = new AtomicInteger();

    private final ThreadPoolExecutor executor;
    private volatile boolean directMode;
    private volatile LongSupplier clockMs = System::currentTimeMillis;
    private volatile DoubleSupplier tpsSupplier = ChunkMeshScheduler::currentTpsSafe;
    private volatile java.util.function.Function<ColumnKey, ChunkSnapshot> columnSnapshotHook;
    private volatile java.util.function.Function<String, World> worldResolverHook;

    private volatile boolean started;
    private BukkitTask tickTask;
    private BukkitTask initialScanTask;
    private CustomBlockMapQuerySpi registeredSpi;

    private static <K, V> Map<K, V> boundedLru(int maxSize) {
        return java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxSize;
            }
        });
    }

    public ChunkMeshScheduler(JavaPlugin plugin, FuguMapConfig config, MapDatabase database,
            Supplier<CustomBlockMapQuerySpi> customBlockSpiSupplier) {
        this(plugin, database, () -> config, customBlockSpiSupplier);
    }

    /** 設定を Supplier 経由で受け取るコンストラクタ（設定リロード追従用）。 */
    public ChunkMeshScheduler(org.bukkit.plugin.Plugin plugin, MapDatabase database,
            Supplier<FuguMapConfig> configSupplier) {
        this(plugin, database, configSupplier, null);
    }

    private ChunkMeshScheduler(org.bukkit.plugin.Plugin plugin, MapDatabase database,
            Supplier<FuguMapConfig> configSupplier,
            Supplier<CustomBlockMapQuerySpi> customBlockSpiSupplier) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
        this.database = database;
        this.customBlockSpiSupplier = customBlockSpiSupplier;
        this.executor = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacitySafe(config())),
                daemonThreadFactory("fugu-map-mesher"),
                new ThreadPoolExecutor.AbortPolicy());
    }

    private FuguMapConfig config() {
        try {
            FuguMapConfig resolved = configSupplier == null ? null : configSupplier.get();
            return resolved != null ? resolved : FuguMapConfig.defaults();
        } catch (RuntimeException | LinkageError ignored) {
            return FuguMapConfig.defaults();
        }
    }

    private static int queueCapacitySafe(FuguMapConfig config) {
        int cap = config == null ? 256 : config.mesherQueueCapacity();
        return Math.max(16, cap);
    }

    private static ThreadFactory daemonThreadFactory(String name) {
        AtomicInteger seq = new AtomicInteger();
        return task -> {
            Thread t = new Thread(task, name + "-" + seq.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }

    static double currentTpsSafe() {
        try {
            if (Bukkit.getServer() != null) {
                double[] tps = Bukkit.getTPS();
                if (tps != null && tps.length > 0 && Double.isFinite(tps[0])) {
                    return tps[0];
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境では無制限として扱う。
        }
        return Double.POSITIVE_INFINITY;
    }

    // ---------------------------------------------------------------- lifecycle

    public void start() {
        if (started) {
            return;
        }
        started = true;
        // イベント登録は所有者（FuguMapPlugin）が registerEvents で行う（Tracker とは別方式）。
        if (plugin != null) {
            try {
                tickTask = Bukkit.getScheduler().runTaskTimer(plugin,
                        () -> processDue(clockMs.getAsLong()), 5L, 5L);
                initialScanTask = Bukkit.getScheduler().runTaskTimer(plugin,
                        this::runInitialScanBatch, 20L, 20L);
            } catch (RuntimeException | LinkageError ignored) {
                // スケジューラ不使用環境では手動 processDue のみに縮退。
            }
        }
        tryRegisterCustomListener();
    }

    public void stop() {
        if (!started) {
            return;
        }
        started = false;
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        if (initialScanTask != null) {
            initialScanTask.cancel();
            initialScanTask = null;
        }
        try {
            HandlerList.unregisterAll(this);
        } catch (RuntimeException | LinkageError ignored) {
            // サーバなし環境では無視。
        }
        detachCustomBlockSpi();
        executor.shutdownNow();
    }

    /**
     * メッシュ更新リスナーを登録する。コールバックは非同期メッシャースレッドから呼ばれる
     * （メインスレッドへのマーシャリングは登録者側の責任）。
     */
    public void addMeshUpdateListener(Consumer<MeshUpdate> listener) {
        meshListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * タイル更新リスナーを登録する。コールバックは非同期メッシャースレッドから呼ばれる
     * （メインスレッドへのマーシャリングは登録者側の責任）。
     */
    public void addTileUpdateListener(Consumer<TileUpdate> listener) {
        tileListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /**
     * カスタムブロック SPI を単一管理でアタッチする。同一 SPI への重複登録は行わず、
     * 別 SPI へ切り替える場合は旧登録を必ず解除する。{@code null} は detach と同義。
     */
    public void attachCustomBlockSpi(CustomBlockMapQuerySpi spi) {
        if (spi == null) {
            detachCustomBlockSpi();
            return;
        }
        if (spi == registeredSpi) {
            return;
        }
        detachCustomBlockSpi();
        try {
            spi.addVisualListener(this);
            registeredSpi = spi;
        } catch (RuntimeException | LinkageError ignored) {
            // SPI 登録失敗時はオーバーレイなしで継続。
        }
    }

    /** カスタムブロック SPI のリスナー登録を解除する。 */
    public void detachCustomBlockSpi() {
        CustomBlockMapQuerySpi spi = registeredSpi;
        registeredSpi = null;
        if (spi != null) {
            try {
                spi.removeVisualListener(this);
            } catch (RuntimeException | LinkageError ignored) {
                // SPI 終了済み。
            }
        }
    }

    /** テスト用: 実行系を同期直実行へ切り替える。 */
    void setDirectModeForTesting(boolean direct) {
        this.directMode = direct;
    }

    /** テスト用: 時刻供給を差し替える。 */
    void setClockForTesting(LongSupplier clock) {
        this.clockMs = clock != null ? clock : System::currentTimeMillis;
    }

    /** テスト用: TPS 供給を差し替える。 */
    void setTpsSupplierForTesting(DoubleSupplier supplier) {
        this.tpsSupplier = supplier != null ? supplier : ChunkMeshScheduler::currentTpsSafe;
    }

    /** テスト用: チャンクスナップショット供給を差し替える（Bukkit 経由を迂回）。 */
    void setColumnSnapshotHookForTesting(java.util.function.Function<ColumnKey, ChunkSnapshot> hook) {
        this.columnSnapshotHook = hook;
    }

    boolean isTpsThrottled() {
        try {
            double tps = tpsSupplier.getAsDouble();
            return Double.isFinite(tps) && tps < config().mesherMinTps();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    // ---------------------------------------------------------------- dirty queue

    public void markDirty(String worldName, int chunkX, int sectionY, int chunkZ) {
        if (worldName == null || !config().isMappedWorld(worldName)) {
            return;
        }
        // 隣接列としてキャッシュされたスナップショットは陳腐化するため必ず無効化する。
        synchronized (neighborCache) {
            neighborCache.remove(new ColumnKey(worldName, chunkX, chunkZ));
        }
        DirtyKey key = new DirtyKey(worldName, chunkX, sectionY, chunkZ);
        long now = clockMs.getAsLong();
        synchronized (dirtyLock) {
            if (dirtySince.containsKey(key)) {
                dirtySince.put(key, now);
                return;
            }
            int capacity = Math.max(1, config().mesherQueueCapacity());
            if (dirtySince.size() >= capacity) {
                return;
            }
            dirtySince.put(key, now);
        }
    }

    public int pendingDirtyCount() {
        synchronized (dirtyLock) {
            return dirtySince.size();
        }
    }

    public Optional<byte[]> cachedTilePayload(String worldName, int chunkX, int chunkZ) {
        if (worldName == null) {
            return Optional.empty();
        }
        byte[] cached = tileCache.get(new ColumnKey(worldName, chunkX, chunkZ));
        return cached == null ? Optional.empty() : Optional.of(cached.clone());
    }

    @Override
    public void onCustomBlockVisualChanged(String worldName, int x, int y, int z) {
        markDirtyAt(worldName, x, y, z);
    }

    // ---------------------------------------------------------------- block events

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        markFromBlock(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        markFromBlock(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        markFromBlock(event.getBlock());
        if (event.blockList() != null) {
            for (Block b : event.blockList()) {
                markFromBlock(b);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (event.getLocation() != null) {
            markDirtyAt(event.getLocation().getWorld() == null ? null
                    : event.getLocation().getWorld().getName(),
                    event.getLocation().getBlockX(), event.getLocation().getBlockY(),
                    event.getLocation().getBlockZ());
        }
        if (event.blockList() != null) {
            for (Block b : event.blockList()) {
                markFromBlock(b);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        markFromBlock(event.getBlock());
        if (event.getBlocks() != null) {
            for (Block b : event.getBlocks()) {
                markFromBlock(b);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        markFromBlock(event.getBlock());
        if (event.getBlocks() != null) {
            for (Block b : event.getBlocks()) {
                markFromBlock(b);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        markFromBlock(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockGrow(BlockGrowEvent event) {
        markFromBlock(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        markFromBlock(event.getBlock());
    }

    private void markFromBlock(Block block) {
        if (block == null || block.getWorld() == null) {
            return;
        }
        markDirtyAt(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    private void markDirtyAt(String worldName, int x, int y, int z) {
        if (worldName == null) {
            return;
        }
        int chunkX = Math.floorDiv(x, 16);
        int sectionY = Math.floorDiv(y, 16);
        int chunkZ = Math.floorDiv(z, 16);
        markDirty(worldName, chunkX, sectionY, chunkZ);
        // セクション境界ブロックは隣接チャンク/セクションの境界1列にも影響するため隣接も汚損する。
        if ((x & 15) == 0) {
            markDirty(worldName, chunkX - 1, sectionY, chunkZ);
        } else if ((x & 15) == 15) {
            markDirty(worldName, chunkX + 1, sectionY, chunkZ);
        }
        if ((z & 15) == 0) {
            markDirty(worldName, chunkX, sectionY, chunkZ - 1);
        } else if ((z & 15) == 15) {
            markDirty(worldName, chunkX, sectionY, chunkZ + 1);
        }
        if ((y & 15) == 0) {
            markDirty(worldName, chunkX, sectionY - 1, chunkZ);
        } else if ((y & 15) == 15) {
            markDirty(worldName, chunkX, sectionY + 1, chunkZ);
        }
    }

    // ---------------------------------------------------------------- due processing

    /**
     * デバウンス期限切れ分をメインスレッド用スナップショット取得後にオフスレッド投入する。
     * TPS が {@code mesherMinTps} 未満の間は投入を一時停止する（初回スキャンも同様）。
     *
     * @return 今回投入したチャンク列数
     */
    int processDue(long nowMs) {
        if (isTpsThrottled()) {
            return 0;
        }
        tryRegisterCustomListener();
        long debounce = Math.max(0L, config().mesherDebounceMs());
        List<ColumnTask> tasks = new ArrayList<>();
        int maxColumns = Math.max(1, config().mesherMaxChunksPerTick());
        synchronized (dirtyLock) {
            if (dirtySince.isEmpty()) {
                return 0;
            }
            Map<ColumnKey, List<Integer>> dueByColumn = new LinkedHashMap<>();
            List<DirtyKey> dueKeys = new ArrayList<>();
            for (Map.Entry<DirtyKey, Long> e : dirtySince.entrySet()) {
                if (nowMs - e.getValue() >= debounce) {
                    dueKeys.add(e.getKey());
                    dueByColumn.computeIfAbsent(
                            new ColumnKey(e.getKey().world(), e.getKey().chunkX(), e.getKey().chunkZ()),
                            k -> new ArrayList<>()).add(e.getKey().sectionY());
                }
            }
            if (dueByColumn.isEmpty()) {
                return 0;
            }
            List<ColumnKey> processColumns = new ArrayList<>(dueByColumn.keySet());
            if (processColumns.size() > maxColumns) {
                processColumns = processColumns.subList(0, maxColumns);
            }
            Set<ColumnKey> processSet = new LinkedHashSet<>(processColumns);
            for (DirtyKey key : dueKeys) {
                ColumnKey col = new ColumnKey(key.world(), key.chunkX(), key.chunkZ());
                if (processSet.contains(col)) {
                    dirtySince.remove(key);
                }
            }
            for (ColumnKey column : processColumns) {
                List<Integer> sections = dueByColumn.get(column);
                sections.sort(Integer::compareTo);
                ColumnTask task = buildColumnTask(column, sections);
                if (task != null) {
                    tasks.add(task);
                }
            }
        }
        int submitted = 0;
        for (ColumnTask task : tasks) {
            submitColumnTask(task);
            submitted++;
        }
        return submitted;
    }

    private ColumnTask buildColumnTask(ColumnKey column, List<Integer> sections) {
        ChunkSnapshot snapshot = acquireSnapshot(column);
        if (snapshot == null) {
            return null;
        }
        PaperChunkSnapshotAdapter.NeighborSnapshots neighbors = acquireNeighbors(column);
        List<CustomBlockMapQuerySpi.PlacedCustomBlockVisual> placed = acquirePlaced(column);
        int minY = resolveMinY(column.world());
        int maxY = resolveMaxY(column.world());
        boolean nether = resolveNether(column.world());
        neighborCache.put(column, snapshot);
        return new ColumnTask(column, sections, snapshot, neighbors, placed, minY, maxY, nether);
    }

    private ChunkSnapshot acquireSnapshot(ColumnKey column) {
        java.util.function.Function<ColumnKey, ChunkSnapshot> hook = columnSnapshotHook;
        if (hook != null) {
            try {
                return hook.apply(column);
            } catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }
        World world = safeWorld(column.world());
        if (world == null) {
            return null;
        }
        try {
            if (!world.isChunkLoaded(column.chunkX(), column.chunkZ())) {
                return null;
            }
            Chunk chunk = world.getChunkAt(column.chunkX(), column.chunkZ());
            if (chunk == null) {
                return null;
            }
            return chunk.getChunkSnapshot(true, true, false);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private PaperChunkSnapshotAdapter.NeighborSnapshots acquireNeighbors(ColumnKey column) {
        if (columnSnapshotHook != null) {
            return PaperChunkSnapshotAdapter.NeighborSnapshots.none();
        }
        World world = safeWorld(column.world());
        if (world == null) {
            return PaperChunkSnapshotAdapter.NeighborSnapshots.none();
        }
        return new PaperChunkSnapshotAdapter.NeighborSnapshots(
                neighborSnapshot(world, column, column.chunkX() - 1, column.chunkZ()),
                neighborSnapshot(world, column, column.chunkX() + 1, column.chunkZ()),
                neighborSnapshot(world, column, column.chunkX(), column.chunkZ() - 1),
                neighborSnapshot(world, column, column.chunkX(), column.chunkZ() + 1));
    }

    private ChunkSnapshot neighborSnapshot(World world, ColumnKey center, int cx, int cz) {
        ColumnKey key = new ColumnKey(center.world(), cx, cz);
        ChunkSnapshot cached = neighborCache.get(key);
        if (cached != null) {
            return cached;
        }
        try {
            if (!world.isChunkLoaded(cx, cz)) {
                return null;
            }
            Chunk chunk = world.getChunkAt(cx, cz);
            return chunk == null ? null : chunk.getChunkSnapshot(true, true, false);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private List<CustomBlockMapQuerySpi.PlacedCustomBlockVisual> acquirePlaced(ColumnKey column) {
        CustomBlockMapQuerySpi spi = safeSpi();
        if (spi == null) {
            return List.of();
        }
        try {
            List<CustomBlockMapQuerySpi.PlacedCustomBlockVisual> placed =
                    spi.snapshotChunkVisuals(column.world(), column.chunkX(), column.chunkZ());
            return placed == null ? List.of() : List.copyOf(placed);
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
    }

    private CustomBlockMapQuerySpi safeSpi() {
        if (customBlockSpiSupplier == null) {
            return registeredSpi;
        }
        try {
            return customBlockSpiSupplier.get();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private void tryRegisterCustomListener() {
        if (customBlockSpiSupplier == null) {
            // 外部から attachCustomBlockSpi で接続されたインスタンスを勝手に解除しない。
            return;
        }
        CustomBlockMapQuerySpi spi = safeSpi();
        if (spi != null) {
            attachCustomBlockSpi(spi);
        }
    }

    /** テスト用: ワールド解決を差し替える（Bukkit.getWorld を迂回）。 */
    void setWorldResolverForTesting(java.util.function.Function<String, World> resolver) {
        this.worldResolverHook = resolver;
    }

    private World safeWorld(String name) {
        if (name == null) {
            return null;
        }
        java.util.function.Function<String, World> hook = worldResolverHook;
        if (hook != null) {
            try {
                return hook.apply(name);
            } catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }
        if (Bukkit.getServer() == null) {
            return null;
        }
        try {
            return Bukkit.getWorld(name);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    private int resolveMinY(String worldName) {
        if (columnSnapshotHook != null) {
            return MIN_SECTION_Y_WORLD;
        }
        World world = safeWorld(worldName);
        if (world == null) {
            return MIN_SECTION_Y_WORLD;
        }
        try {
            return world.getMinHeight();
        } catch (RuntimeException | LinkageError ignored) {
            return MIN_SECTION_Y_WORLD;
        }
    }

    private int resolveMaxY(String worldName) {
        if (columnSnapshotHook != null) {
            return MAX_SECTION_Y_WORLD_FALLBACK;
        }
        World world = safeWorld(worldName);
        if (world == null) {
            return MAX_SECTION_Y_WORLD_FALLBACK;
        }
        try {
            return world.getMaxHeight() - 1;
        } catch (RuntimeException | LinkageError ignored) {
            return MAX_SECTION_Y_WORLD_FALLBACK;
        }
    }

    private boolean resolveNether(String worldName) {
        String lower = worldName == null ? "" : worldName.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("nether")) {
            return true;
        }
        World world = safeWorld(worldName);
        if (world == null) {
            return false;
        }
        try {
            return world.getEnvironment() == World.Environment.NETHER;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    // ---------------------------------------------------------------- off-thread meshing

    private void submitColumnTask(ColumnTask task) {
        if (directMode) {
            runColumnTask(task);
            return;
        }
        try {
            executor.execute(() -> runColumnTask(task));
        } catch (RejectedExecutionException dropped) {
            // キュー満杯時は今回分を落とす（次回変更で再汚損される）。
        }
    }

    private void runColumnTask(ColumnTask task) {
        ColumnKey column = task.column();
        long rev = resolveRevision(column);
        int revInt = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, rev));
        for (int sectionY : task.sectionYs()) {
            // ネザー天井カットは天井層の上部セクション（y=112..127）のみ。床・要塞を削除しない。
            var options = task.nether() && sectionY >= 7
                    ? GreedySectionMesher.Options.netherCeiling()
                    : GreedySectionMesher.Options.DEFAULT;
            try {
                List<CustomBlockOverlayInput> overlays = PaperChunkSnapshotAdapter.overlaysForSection(
                        task.placed(), column.chunkX(), column.chunkZ(), sectionY);
                ChunkSectionInput input = adapter.sectionInput(task.snapshot(), task.neighbors(),
                        task.minY(), task.maxY(), sectionY, overlays);
                GreedySectionMesher.Result result = mesher.mesh(input, options);
                MapMesh3DCodec.Payload payload = MapMesh3DCodec.payloadOf(
                        column.chunkX(), sectionY, column.chunkZ(), revInt, result);
                byte[] fm3d = MapMesh3DCodec.encode(payload);
                MeshUpdate update = new MeshUpdate(column.world(), column.chunkX(), sectionY,
                        column.chunkZ(), rev, fm3d);
                for (Consumer<MeshUpdate> listener : meshListeners) {
                    try {
                        listener.accept(update);
                    } catch (RuntimeException | LinkageError ignored) {
                        // リスナー例外は他へ波及させない。
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 1 セクションの失敗は他セクション・タイルを止めない。
            }
        }
        try {
            var probe = adapter.probe(task.snapshot(), task.minY(), task.maxY());
            Tile2DBuilder.Mode surfaceMode = task.nether() ? Tile2DBuilder.Mode.CAVE_NETHER
                    : Tile2DBuilder.Mode.SURFACE;
            Tile2DBuilder.Tile2D surfaceTile = tileBuilder.build(probe,
                    task.minY(), task.maxY(), surfaceMode);
            // Overworld では洞窟レイヤーを実際に生成する（地表配列の複製ではない）。
            Tile2DBuilder.Tile2D caveTile = task.nether() ? null
                    : tileBuilder.build(probe, task.minY(), task.maxY(), Tile2DBuilder.Mode.CAVE_NETHER);
            MapTileCodec.ChunkTile chunkTile = toChunkTile(column.chunkX(), column.chunkZ(), rev,
                    surfaceTile, caveTile);
            MapTileCodec.Frame frame = new MapTileCodec.Frame(rev, List.of(chunkTile));
            byte[] payload = MapTileCodec.encode(frame);
            tileCache.put(column, payload.clone());
            TileUpdate update = new TileUpdate(column.world(), column.chunkX(), column.chunkZ(), rev, payload);
            for (Consumer<TileUpdate> listener : tileListeners) {
                try {
                    listener.accept(update);
                } catch (RuntimeException | LinkageError ignored) {
                    // リスナー例外は他へ波及させない。
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // タイル失敗時はメッシュのみ継続。
        }
    }

    private long resolveRevision(ColumnKey column) {
        if (database != null) {
            try {
                return database.incrementChunkRevision(column.world(), column.chunkX(),
                        column.chunkZ(), clockMs.getAsLong());
            } catch (RuntimeException | LinkageError ignored) {
                // DB 不可時はローカル版数へ縮退。
            }
        }
        return localRevisions.computeIfAbsent(column, k -> new AtomicLong()).incrementAndGet();
    }

    private record TileLayer(int[] paletteArgb, byte[] indices, byte[] elevations) {
    }

    private static TileLayer toLayer(Tile2DBuilder.Tile2D tile) {
        int[] colors = tile.colorsRgb();
        byte[] elevations = tile.elevations();
        Map<Integer, Integer> paletteIndex = new LinkedHashMap<>();
        List<Integer> palette = new ArrayList<>();
        byte[] indices = new byte[colors.length];
        for (int i = 0; i < colors.length; i++) {
            int argb = 0xFF000000 | (colors[i] & 0xFFFFFF);
            Integer idx = paletteIndex.get(argb);
            if (idx == null) {
                idx = palette.size();
                paletteIndex.put(argb, idx);
                palette.add(argb);
            }
            indices[i] = (byte) (idx & 0xFF);
        }
        int[] paletteArgb = palette.stream().mapToInt(Integer::intValue).toArray();
        return new TileLayer(paletteArgb, indices, elevations);
    }

    /** 地表 Tile2D＋洞窟 Tile2D（null 可）→ FMT1 チャンクタイル。レイヤーは独立に集約する。 */
    static MapTileCodec.ChunkTile toChunkTile(int chunkX, int chunkZ, long rev,
            Tile2DBuilder.Tile2D surfaceTile, Tile2DBuilder.Tile2D caveTile) {
        Objects.requireNonNull(surfaceTile, "surfaceTile");
        TileLayer surface = toLayer(surfaceTile);
        if (caveTile == null) {
            return new MapTileCodec.ChunkTile(chunkX, chunkZ, rev, surface.paletteArgb(),
                    surface.indices(), surface.elevations(), new int[0], new byte[0], new byte[0]);
        }
        TileLayer cave = toLayer(caveTile);
        return new MapTileCodec.ChunkTile(chunkX, chunkZ, rev, surface.paletteArgb(),
                surface.indices(), surface.elevations(),
                cave.paletteArgb(), cave.indices(), cave.elevations());
    }

    // ---------------------------------------------------------------- initial scan

    /**
     * 初回スキャンを予約する。生成済みチャンクのみを対象とし、同時 {@code mesherInitialScanMaxConcurrent}
     * 件・{@code mesherInitialScanChunksPerSec} 件/秒のペースで {@code getChunkAtAsync(..., false)}
     * （未生成チャンクを絶対に生成しない）へ渡す。TPS低下時は一時停止する。
     *
     * @return 予約件数（許可ワールド外・ワールド不在時は 0）
     */
    public int beginInitialScan(String worldName, int centerChunkX, int centerChunkZ, int radiusChunks) {
        if (worldName == null || !config().isMappedWorld(worldName)) {
            return 0;
        }
        World world = safeWorld(worldName);
        if (world == null) {
            return 0;
        }
        int radius = Math.max(0, Math.min(64, radiusChunks));
        List<ColumnKey> columns = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                columns.add(new ColumnKey(worldName, centerChunkX + dx, centerChunkZ + dz));
            }
        }
        columns.sort(Comparator
                .comparingInt((ColumnKey c) -> Math.abs(c.chunkX() - centerChunkX)
                        + Math.abs(c.chunkZ() - centerChunkZ))
                .thenComparingInt(ColumnKey::chunkX).thenComparingInt(ColumnKey::chunkZ));
        int queued = 0;
        synchronized (initialQueue) {
            for (ColumnKey column : columns) {
                boolean generated;
                try {
                    generated = world.isChunkGenerated(column.chunkX(), column.chunkZ());
                } catch (RuntimeException | LinkageError ignored) {
                    generated = false;
                }
                if (!generated || initialQueued.contains(column)) {
                    continue;
                }
                initialQueued.add(column);
                initialQueue.addLast(column);
                queued++;
            }
        }
        return queued;
    }

    int initialScanPendingCount() {
        synchronized (initialQueue) {
            return initialQueue.size();
        }
    }

    /** 初回スキャンの1バッチ（TPS スロットリング時は 0 件で即終了）。複数ワールド混在対応。 */
    int runInitialScanBatch() {
        if (isTpsThrottled()) {
            return 0;
        }
        int maxConcurrent = Math.max(1, config().mesherInitialScanMaxConcurrent());
        int perSec = Math.max(1, config().mesherInitialScanChunksPerSec());
        int dispatched = 0;
        while (dispatched < perSec) {
            if (initialInFlight.get() >= maxConcurrent) {
                break;
            }
            ColumnKey column;
            synchronized (initialQueue) {
                column = initialQueue.pollFirst();
                if (column == null) {
                    break;
                }
                initialQueued.remove(column);
            }
            World world = safeWorld(column.world());
            if (world == null || !config().isMappedWorld(column.world())) {
                continue;
            }
            initialInFlight.incrementAndGet();
            dispatched++;
            final ColumnKey target = column;
            try {
                // gen=false: 未生成チャンクは絶対に生成しない。異常終了時も必ずカウンタを戻す。
                world.getChunkAtAsync(target.chunkX(), target.chunkZ(), false)
                        .whenComplete((chunk, err) -> {
                            initialInFlight.decrementAndGet();
                            if (err != null || chunk == null) {
                                return;
                            }
                            markColumnAllSections(target);
                        });
            } catch (RuntimeException | LinkageError ignored) {
                initialInFlight.decrementAndGet();
            }
        }
        return dispatched;
    }

    int initialInFlightCountForTesting() {
        return initialInFlight.get();
    }

    int neighborCacheSizeForTesting() {
        synchronized (neighborCache) {
            return neighborCache.size();
        }
    }

    int tileCacheSizeForTesting() {
        synchronized (tileCache) {
            return tileCache.size();
        }
    }

    ChunkSnapshot cachedNeighborForTesting(ColumnKey column) {
        synchronized (neighborCache) {
            return neighborCache.get(column);
        }
    }

    private void markColumnAllSections(ColumnKey column) {
        Runnable marking = () -> {
            int minY = resolveMinY(column.world());
            int maxY = resolveMaxY(column.world());
            int from = Math.floorDiv(minY, 16);
            int to = Math.floorDiv(maxY, 16);
            for (int sec = from; sec <= to; sec++) {
                markDirty(column.world(), column.chunkX(), sec, column.chunkZ());
            }
        };
        if (plugin != null && Bukkit.getServer() != null && !Bukkit.isPrimaryThread()) {
            try {
                Bukkit.getScheduler().runTask(plugin, marking);
                return;
            } catch (RuntimeException | LinkageError ignored) {
                // スケジューラ不可時は直接実行へ縮退。
            }
        }
        marking.run();
    }
}

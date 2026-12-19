package dev.fugu.qol.feature.creeper;

import dev.fugu.qol.QolConfig;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.TileState;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkPopulateEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.util.BoundingBox;

/**
 * Bukkit wiring for Q-12 (§4.2): new-chunk sealing (primary trigger {@code ChunkLoadEvent(isNewChunk)},
 * populate is auxiliary + counted), the six-point creeper capture chain, contamination monitoring
 * ({@code MONITOR, ignoreCancelled=true}, self-scope exempt), all-world command invalidation
 * ({@code MONITOR, ignoreCancelled=false}) and the Y-ascending 1-cell/4t restore pump. No chunk is
 * ever force-loaded (no tickets, {@code isChunkLoaded} preconditions only).
 */
public final class CreeperRecoverListener implements Listener {

    private final org.bukkit.plugin.Plugin plugin;
    private final CreeperRecoverService service;
    private final CreeperStore store;
    private final QolConfig config;
    private final java.util.function.Supplier<QolConfig> configSupplier;
    private final CreeperPorts.Ports ports;
    private final java.util.function.BooleanSupplier intakeOpen;
    private final java.util.function.BooleanSupplier shuttingDown;
    private final java.util.function.BooleanSupplier dbHealthy;
    private final Map<String, CreeperRecoverService.CaptureReservation> pendingByOp = new ConcurrentHashMap<>();
    private final Map<UUID, CreeperRecoverService.CaptureReservation> pendingByCreeperUuid = new ConcurrentHashMap<>();
    private final Map<String, Integer> conflictRetries = new ConcurrentHashMap<>();
    // Pending-seal durable writes currently in flight. retryPendingSeals runs on every chunk
    // load and sealChunkTx is fire-and-forget, so without this dedupe one pending seal would
    // be re-submitted on every load until its DB write completes (O(N^2) duplicate writes).
    private final Set<ChunkSealTracker.ChunkKey> pendingSealWritesInFlight = ConcurrentHashMap.newKeySet();

    // Deferred first shots: radial view-distance generation loads a new chunk before its
    // 3x3 neighbors exist, so the first shot waits (bounded, 200t TTL from the chunk's own
    // new-chunk load) until a later neighbor load — or the 20t maintenance pass — completes
    // the 3x3. Guarded by synchronized(firstShotWaits); scans never run under the lock.
    private static final int MAX_FIRST_SHOT_WAITS = 1024;
    private static final long FIRST_SHOT_RETRY_COOLDOWN_TICKS = 20L;
    // Per-pass scan cap for the 20t maintenance pass only (load events try every candidate).
    // Recorded candidates leave the wait map immediately, so the pass always reaches the
    // remaining waiters instead of starving behind already-shot chunks.
    private static final int MAX_FIRST_SHOT_SCANS_PER_PRUNE = 64;

    private static final class FirstShotWait {
        final long firstSeenTick;
        volatile long lastAttemptTick = -1L;

        FirstShotWait(long firstSeenTick) {
            this.firstSeenTick = firstSeenTick;
        }
    }

    private final Map<ChunkSealTracker.ChunkKey, FirstShotWait> firstShotWaits = new LinkedHashMap<>();

    private FirstShotWait registerFirstShotWait(ChunkSealTracker.ChunkKey key, long tick) {
        synchronized (firstShotWaits) {
            FirstShotWait wait = firstShotWaits.get(key);
            if (wait != null) {
                return wait;
            }
            wait = new FirstShotWait(tick);
            firstShotWaits.put(key, wait);
            while (firstShotWaits.size() > MAX_FIRST_SHOT_WAITS) {
                var eldestIt = firstShotWaits.keySet().iterator();
                eldestIt.next();
                eldestIt.remove();
            }
            return wait;
        }
    }

    private void removeFirstShotWait(ChunkSealTracker.ChunkKey key) {
        synchronized (firstShotWaits) {
            firstShotWaits.remove(key);
        }
    }



    public CreeperRecoverListener(
            org.bukkit.plugin.Plugin plugin,
            CreeperRecoverService service,
            CreeperStore store,
            QolConfig config,
            CreeperPorts.Ports ports,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.BooleanSupplier shuttingDown,
            java.util.function.BooleanSupplier dbHealthy) {
        this(plugin, service, store, () -> config == null ? QolConfig.allDisabled() : config,
                ports, intakeOpen, shuttingDown, dbHealthy);
    }

    /** Live-config constructor (preferred). */
    public CreeperRecoverListener(
            org.bukkit.plugin.Plugin plugin,
            CreeperRecoverService service,
            CreeperStore store,
            java.util.function.Supplier<QolConfig> configSupplier,
            CreeperPorts.Ports ports,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.BooleanSupplier shuttingDown,
            java.util.function.BooleanSupplier dbHealthy) {
        this.plugin = plugin;
        this.service = Objects.requireNonNull(service, "service");
        this.store = Objects.requireNonNull(store, "store");
        this.configSupplier = configSupplier == null ? () -> QolConfig.allDisabled() : configSupplier;
        this.config = currentConfig();
        this.ports = ports == null ? CreeperPorts.Ports.failClosed() : ports;
        this.intakeOpen = intakeOpen == null ? () -> false : intakeOpen;
        this.shuttingDown = shuttingDown == null ? () -> false : shuttingDown;
        this.dbHealthy = dbHealthy == null ? () -> false : dbHealthy;
    }

    public QolConfig currentConfig() {
        try {
            QolConfig c = configSupplier == null ? null : configSupplier.get();
            return c == null ? (config == null ? QolConfig.allDisabled() : config) : c;
        } catch (Throwable ignored) {
            return config == null ? QolConfig.allDisabled() : config;
        }
    }

    // ---- sealing ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!Bukkit.isPrimaryThread()) {
            service.metrics().incNonMainThread();
            return;
        }
        boolean isNew = event.isNewChunk();
        if (isNew) {
            service.metrics().incNewChunkLoad();
        }
        var chunk = event.getChunk();
        UUID worldUuid = chunk.getWorld().getUID();
        long tick = currentTick();
        service.tracker().onChunkLoad(worldUuid, chunk.getX(), chunk.getZ(), isNew, tick);
        // A neighbor load may complete the 3x3 for a pending seal: retry its durable write.
        retryPendingSeals();
        if (!service.featureEnabled() || !worldEligible(chunk.getWorld())) {
            return;
        }
        // A same-boot disk reload of a generated chunk arrives as isNew=false but stays a
        // first-shot candidate (tracker restores its passedNew facts); ordinary pre-existing
        // chunks never enter the candidate loop.
        if (!isNew && !service.tracker().hasPassedNewChunk(worldUuid, chunk.getX(), chunk.getZ())) {
            return;
        }
        // Deferred first shots: this load may complete the 3x3 for itself or for a neighbor
        // that passed its new-chunk load earlier (radial generation loads neighbors after
        // the center). Attempt each candidate in the loaded chunk's 3x3; a scan runs only
        // for a candidate whose own 3x3 is fully loaded, all-new, and within the hold window.
        World world = chunk.getWorld();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                // No per-event budget: every candidate is tried (a scan runs only for a
                // candidate that actually needs its first shot, at most 9 per event).
                attemptFirstShot(world, worldUuid, cx + dx, cz + dz, tick);
            }
        }
    }

    /**
     * Captures the first shot for one candidate when its generation window and 3x3 allow it.
     * Returns true only when a scan actually ran (the 20t pass budgets scans per pass).
     */
    private boolean attemptFirstShot(World world, UUID worldUuid, int cx, int cz, long tick) {
        if (world == null || !service.featureEnabled() || !worldEligible(world)) {
            return false;
        }
        var tracker = service.tracker();
        var key = new ChunkSealTracker.ChunkKey(worldUuid, cx, cz);
        if (!tracker.hasPassedNewChunk(worldUuid, cx, cz)) {
            removeFirstShotWait(key);
            return false;
        }
        if (tracker.isSealed(worldUuid, cx, cz) || tracker.isPendingSeal(worldUuid, cx, cz)) {
            removeFirstShotWait(key);
            return false;
        }
        FirstShotWait wait = registerFirstShotWait(key, tick);
        long passedTick = tracker.passedNewChunkTick(worldUuid, cx, cz);
        long anchorTick = passedTick >= 0L ? passedTick : wait.firstSeenTick;
        if (tick - anchorTick > ChunkSealTracker.HOLD_TICKS) {
            // Too late: the pristine-generation premise is gone; fail closed for this chunk.
            removeFirstShotWait(key);
            return false;
        }
        if (tracker.hasFirstShot(worldUuid, cx, cz)) {
            return false;
        }
        if (wait.lastAttemptTick >= 0L && tick - wait.lastAttemptTick < FIRST_SHOT_RETRY_COOLDOWN_TICKS) {
            return false;
        }
        if (!allNineLoaded(world, cx, cz)) {
            return false;
        }
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!tracker.hasPassedNewChunk(worldUuid, cx + dx, cz + dz)) {
                    return false;
                }
            }
        }
        synchronized (firstShotWaits) {
            wait.lastAttemptTick = tick;
        }
        Map<ChunkSealTracker.CellKey, String> first = scanChunk(world, cx, cz);
        if (first == null) {
            return true;
        }
        boolean recorded = tracker.recordFirstShot(worldUuid, cx, cz, first, tick);
        // Shot (or terminally rejected): leave the wait map so it only ever holds candidates
        // still awaiting their first shot and cannot crowd out / starve later candidates.
        // Rescans stay blocked by tracker.hasFirstShot while the shot is held, and by the
        // sealed/pending and 200t-anchor gates above.
        removeFirstShotWait(key);
        if (!recorded) {
            return true;
        }
        runOnMain(
                () -> {
                    // Next tick: 3x3 must still be loaded; never force-load.
                    if (!allNineLoaded(world, cx, cz)) {
                        return;
                    }
                    Map<ChunkSealTracker.CellKey, String> second = scanChunk(world, cx, cz);
                    if (second == null) {
                        return;
                    }
                    if (tracker.trySeal(worldUuid, cx, cz, second, currentTick())) {
                        persistPendingSeal(worldUuid, cx, cz, second);
                    }
                });
        return true;
    }

    /** 20t pass over deferred first-shot candidates (bounded scans per pass). */
    private void processFirstShotWaits(long tick) {
        if (!Bukkit.isPrimaryThread()) {
            // Scans read live blocks; the deferred pass must never run off the main thread.
            return;
        }
        List<ChunkSealTracker.ChunkKey> keys;
        synchronized (firstShotWaits) {
            keys = new ArrayList<>(firstShotWaits.keySet());
        }
        int scans = 0;
        for (var key : keys) {
            World world = Bukkit.getWorld(key.worldUuid());
            if (world == null) {
                removeFirstShotWait(key);
                continue;
            }
            if (scans >= MAX_FIRST_SHOT_SCANS_PER_PRUNE) {
                // Large per-pass budget only as a safety valve against deadline-failing
                // rescans; recorded candidates leave the map, so later passes reach the rest.
                break;
            }
            if (attemptFirstShot(world, key.worldUuid(), key.chunkX(), key.chunkZ(), tick)) {
                scans++;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    @SuppressWarnings("deprecation")
    public void onChunkPopulate(ChunkPopulateEvent event) {
        if (!Bukkit.isPrimaryThread()) {
            service.metrics().incNonMainThread();
            return;
        }
        service.metrics().incPopulate();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkUnload(ChunkUnloadEvent event) {
        var chunk = event.getChunk();
        service.tracker().onChunkUnload(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ());
        removeFirstShotWait(
                new ChunkSealTracker.ChunkKey(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ()));
    }

    /** 20t periodic maintenance: expire first shots past the 200t hold + retry pending seals. */
    public void pruneExpiredSeals() {
        long tick = currentTick();
        service.tracker().pruneExpiredFirstShots(tick);
        retryPendingSeals();
        processFirstShotWaits(tick);
    }

    /**
     * Durable seal write for a pending seal: the chunk becomes capture-eligible
     * ({@code sealed=true}) only after this completes successfully; failure discards the pending
     * seal (capture stays forbidden).
     */
    /** Atomically claims the in-flight slot for one chunk's seal write; false if already running. */
    boolean tryAcquirePendingSealWrite(ChunkSealTracker.ChunkKey key) {
        return pendingSealWritesInFlight.add(key);
    }

    /** Releases the in-flight slot (always called on seal-write completion, success or failure). */
    void releasePendingSealWrite(ChunkSealTracker.ChunkKey key) {
        pendingSealWritesInFlight.remove(key);
    }

    private void persistPendingSeal(UUID worldUuid, int cx, int cz, Map<ChunkSealTracker.CellKey, String> map) {
        var key = new ChunkSealTracker.ChunkKey(worldUuid, cx, cz);
        if (!tryAcquirePendingSealWrite(key)) {
            return;
        }
        CompletableFuture<Void> write;
        try {
            write = store.sealChunkTx(worldUuid, cx, cz, service.tracker().bootGen(), currentEpochCached(worldUuid), map, System.currentTimeMillis());
        } catch (Throwable ex) {
            releasePendingSealWrite(key);
            service.tracker().discardPendingSeal(worldUuid, cx, cz);
            return;
        }
        write.whenComplete(
                        (v, ex) -> {
                            // Release first: a still-pending seal becomes resubmittable by the
                            // next retry, and a seal pruned mid-flight just makes
                            // confirmSealDurable return false (no exception, no double count).
                            releasePendingSealWrite(key);
                            if (ex == null) {
                                if (service.tracker().confirmSealDurable(worldUuid, cx, cz)) {
                                    service.metrics().incSealedChunk();
                                }
                            } else {
                                service.tracker().discardPendingSeal(worldUuid, cx, cz);
                            }
                        });
    }

    /** Retries pending-seal durable writes within the 200t hold (neighbor load + 20t periodic). */
    public void retryPendingSeals() {
        long tick = currentTick();
        for (var pending : service.tracker().pendingSeals()) {
            if (tick - pending.tick() > ChunkSealTracker.HOLD_TICKS) {
                service.tracker().discardPendingSeal(pending.worldUuid(), pending.chunkX(), pending.chunkZ());
                continue;
            }
            World world = Bukkit.getWorld(pending.worldUuid());
            if (world == null || !allNineLoaded(world, pending.chunkX(), pending.chunkZ())) {
                continue;
            }
            persistPendingSeal(pending.worldUuid(), pending.chunkX(), pending.chunkZ(), pending.map());
        }
    }

    private boolean worldEligible(World world) {
        if (world == null) {
            return false;
        }
        if (currentConfig().isWorldExcluded(world.getName())) {
            return false;
        }
        if (!currentConfig().creeperAllowedWorlds().isEmpty() && !currentConfig().creeperAllowedWorlds().contains(world.getName())) {
            return false;
        }
        return ports.vanillaWorld().isVanillaStandardWorld(world.getUID(), world.getName());
    }

    /** Scans one chunk; returns null on the 4ms incremental abort or cap overflow (fail-closed discard). */
    Map<ChunkSealTracker.CellKey, String> scanChunk(World world, int cx, int cz) {
        // Never touch blocks of unloaded chunks (no synchronous chunk load): the candidate chunk
        // plus all 6-face neighbor chunks (border cells) must already be loaded.
        if (world == null || !allNineLoaded(world, cx, cz)) {
            return null;
        }
        long startNanos = System.nanoTime();
        Map<ChunkSealTracker.CellKey, String> snapshot = new LinkedHashMap<>();
        List<CreeperRestorePlanner.Candidate> candidates = new ArrayList<>();
        int processed = 0;
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = cx * 16 + lx;
                int z = cz * 16 + lz;
                int surfaceY;
                try {
                    surfaceY = world.getHighestBlockAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES).getY();
                } catch (Throwable ex) {
                    return null;
                }
                for (int y = surfaceY - 6; y <= surfaceY; y++) {
                    Block block = world.getBlockAt(x, y, z);
                    processed++;
                    if (processed % 64 == 0 && CreeperRestorePlanner.scanDeadlineExceeded(startNanos, System.nanoTime())) {
                        return null;
                    }
                    String material = block.getType().name();
                    if (!NaturalMaterials.isNatural24(material)) {
                        continue;
                    }
                    try {
                        if (block.getState() instanceof TileState) {
                            continue;
                        }
                    } catch (Throwable ignored) {
                        // non-tile readback failure: natural-24 list is tile-free by construction
                    }
                    boolean exposed = false;
                    for (BlockFace face : faces()) {
                        Block n = block.getRelative(face);
                        String nm = n.getType().name();
                        if (nm.equals("AIR") || nm.equals("CAVE_AIR")) {
                            exposed = true;
                            break;
                        }
                    }
                    boolean inBand = y >= surfaceY - 6 && y <= surfaceY;
                    var coord = new ChunkSealTracker.CellKey(world.getUID(), x, y, z);
                    String data = block.getBlockData().getAsString();
                    candidates.add(new CreeperRestorePlanner.Candidate(coord, data, exposed, inBand));
                    if (candidates.size() > ChunkSealTracker.MAX_CELLS_PER_CHUNK) {
                        return null;
                    }
                }
            }
        }
        for (var c : candidates) {
            snapshot.put(c.coord(), c.originBlockData());
            for (BlockFace face : faces()) {
                processed++;
                if (processed % 64 == 0 && CreeperRestorePlanner.scanDeadlineExceeded(startNanos, System.nanoTime())) {
                    return null;
                }
                Block n = world.getBlockAt(c.coord().x() + face.getModX(), c.coord().y() + face.getModY(), c.coord().z() + face.getModZ());
                snapshot.putIfAbsent(
                        new ChunkSealTracker.CellKey(world.getUID(), n.getX(), n.getY(), n.getZ()),
                        n.getBlockData().getAsString());
                if (snapshot.size() > ChunkSealTracker.MAX_CELLS_PER_CHUNK) {
                    return null;
                }
            }
        }
        return snapshot;
    }

    private static List<BlockFace> faces() {
        return List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN);
    }

    private static boolean allNineLoaded(World world, int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (!world.isChunkLoaded(cx + dx, cz + dz)) {
                    return false;
                }
            }
        }
        return true;
    }

    private final Map<UUID, Long> epochCache = new ConcurrentHashMap<>();

    private long currentEpochCached(UUID worldUuid) {
        // The DB (qol_world_epochs) is the source of truth. The service cache is filled by
        // preloadWorldEpochs at startup / world load and resynced after DB-confirmed command
        // invalidation; this listener cache mirrors it. Before any preload the value is the
        // DB-default 0 — Fix-B must call preload before intake opens (see report).
        service.cachedWorldEpoch(worldUuid).ifPresent(epoch -> epochCache.put(worldUuid, epoch));
        return epochCache.getOrDefault(worldUuid, 0L);
    }

    void setEpochCache(UUID worldUuid, long epoch) {
        epochCache.put(worldUuid, epoch);
        service.putCachedWorldEpoch(worldUuid, epoch);
    }

    /**
     * Loads {@code world_provenance_epoch} for the named worlds from the DB (async) into both
     * the service and listener caches. Unknown names are skipped. Call at startup right after
     * Stage B so capture/restore gates never compare against an unloaded 0.
     */
    public CompletableFuture<Void> preloadWorldEpochs(Collection<String> worldNames) {
        List<UUID> uuids = new ArrayList<>();
        if (worldNames != null) {
            for (String name : worldNames) {
                if (name == null) {
                    continue;
                }
                World world = Bukkit.getWorld(name);
                if (world != null) {
                    uuids.add(world.getUID());
                }
            }
        }
        return preloadWorldEpochsByUuid(uuids);
    }

    /** UUID variant of {@link #preloadWorldEpochs(Collection)} (also used by invalidation resync). */
    public CompletableFuture<Void> preloadWorldEpochsByUuid(Collection<UUID> worldUuids) {
        if (worldUuids == null || worldUuids.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return service.preloadWorldEpochs(worldUuids)
                .thenAccept(loaded -> loaded.forEach(epochCache::put));
    }

    /** Every (re)loaded world refreshes its DB epoch before chunks can be sealed/captured. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldLoad(WorldLoadEvent event) {
        if (event.getWorld() != null) {
            preloadWorldEpochsByUuid(List.of(event.getWorld().getUID()));
        }
    }

    // ---- point 1 / point 2 ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplodePoint1(EntityExplodeEvent event) {
        if (!(event.getEntity() instanceof Creeper)) {
            return;
        }
        World world = event.getLocation().getWorld();
        if (world == null || !worldEligible(world)) {
            return;
        }
        List<Block> blockList = event.blockList();
        if (blockList.isEmpty()) {
            return;
        }
        // Precondition BEFORE touching any block: every candidate chunk plus all 6-face neighbor
        // chunks must already be loaded (never force-load / sync-load).
        Set<ChunkSealTracker.CellKey> rawCoords = new HashSet<>();
        for (Block block : blockList) {
            rawCoords.add(new ChunkSealTracker.CellKey(world.getUID(), block.getX(), block.getY(), block.getZ()));
        }
        if (!chunksLoadedForCells(world, rawCoords)) {
            return;
        }
        List<CreeperRestorePlanner.Candidate> candidates = new ArrayList<>();
        Map<ChunkSealTracker.CellKey, String> currentData = new HashMap<>();
        Map<ChunkSealTracker.CellKey, String> sealedMap = new HashMap<>();
        for (Block block : blockList) {
            if (!NaturalMaterials.isNatural24(block.getType().name())) {
                continue;
            }
            var coord = new ChunkSealTracker.CellKey(world.getUID(), block.getX(), block.getY(), block.getZ());
            String data = block.getBlockData().getAsString();
            candidates.add(new CreeperRestorePlanner.Candidate(coord, data, true, true));
            currentData.put(coord, data);
            sealedMap.putAll(service.tracker().sealedMap(world.getUID(), coord.chunkX(), coord.chunkZ()));
        }
        if (candidates.isEmpty()) {
            return;
        }
        // neighbor current data for the service adjacency gates
        for (var c : new ArrayList<>(candidates)) {
            for (var n : CreeperRecoverService.neighbors6(c.coord())) {
                Block nb = world.getBlockAt(n.x(), n.y(), n.z());
                currentData.putIfAbsent(n, nb.getBlockData().getAsString());
            }
        }
        String opId = UUID.randomUUID().toString();
        Map<ChunkSealTracker.CellKey, Long> epochByCell = new HashMap<>();
        Map<ChunkSealTracker.CellKey, Long> sessionByCell = new HashMap<>();
        for (var c : candidates) {
            epochByCell.put(c.coord(), currentEpochCached(world.getUID()));
            sessionByCell.put(c.coord(), service.tracker().sessionSeq(world.getUID(), c.coord().chunkX(), c.coord().chunkZ()));
        }
        var reservation =
                service.reservePoint1PerCell(
                        opId,
                        world.getUID(),
                        world.getName(),
                        candidates,
                        currentData,
                        sealedMap,
                        epochByCell,
                        sessionByCell,
                        true,
                        activeCellsInWorld(world.getUID()),
                        currentTick(),
                        intakeOpen.getAsBoolean(),
                        shuttingDown.getAsBoolean(),
                        dbHealthy.getAsBoolean());
        if (reservation.isEmpty()) {
            return;
        }
        pendingByOp.put(opId, reservation.get());
        pendingByCreeperUuid.put(event.getEntity().getUniqueId(), reservation.get());
        Set<ChunkSealTracker.CellKey> capturedCoords = new HashSet<>();
        for (var c : reservation.get().captured()) {
            capturedCoords.add(c.coord());
        }
        // Remove only the reserved captured cells from vanilla destruction.
        blockList.removeIf(
                b ->
                        capturedCoords.contains(
                                new ChunkSealTracker.CellKey(world.getUID(), b.getX(), b.getY(), b.getZ())));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onEntityExplodePoint2(EntityExplodeEvent event) {
        if (!(event.getEntity() instanceof Creeper)) {
            return;
        }
        // Strict creeper-UUID correspondence: only the reservation made for THIS creeper entity
        // at point 1 may persist (no same-world first-match guessing).
        UUID creeperUuid = event.getEntity().getUniqueId();
        CreeperRecoverService.CaptureReservation reservation = pendingByCreeperUuid.remove(creeperUuid);
        if (reservation == null) {
            return;
        }
        String opId = reservation.opId();
        pendingByOp.remove(opId);
        if (event.isCancelled()) {
            service.releaseReservation(opId);
            return;
        }
        final CreeperRecoverService.CaptureReservation reservationFinal = reservation;
        World world = event.getLocation().getWorld();
        List<ChunkSealTracker.CellKey> vanilla = new ArrayList<>();
        for (Block b : event.blockList()) {
            vanilla.add(new ChunkSealTracker.CellKey(world.getUID(), b.getX(), b.getY(), b.getZ()));
        }
        long restoreDueMs = System.currentTimeMillis() + currentConfig().creeperDelayTicks() * 50L;
        long sessionSeq = service.tracker().sessionSeq(world.getUID(), Math.floorDiv(event.getLocation().getBlockX(), 16), Math.floorDiv(event.getLocation().getBlockZ(), 16));
        service.persistPoint2(
                        reservation,
                        vanilla,
                        "creeper:" + opId,
                        worldFolderRelpath(world),
                        currentEpochCached(world.getUID()),
                        sessionSeq,
                        restoreDueMs,
                        System.currentTimeMillis())
                .whenComplete(
                        (ok, ex) -> {
                            if (ok == null || !ok) {
                                return;
                            }
                            runOnMain(() -> point3And4(reservationFinal, world));
                        });
    }

    private void point3And4(CreeperRecoverService.CaptureReservation reservation, World world) {
        String opId = reservation.opId();
        List<CreeperRestorePlanner.Candidate> captured = reservation.captured();
        Set<ChunkSealTracker.CellKey> vanillaSet = new HashSet<>(reservation.vanillaBlasted());
        Map<ChunkSealTracker.CellKey, String> currentData = new HashMap<>();
        Map<ChunkSealTracker.CellKey, String> sealedMap = new HashMap<>();
        Set<ChunkSealTracker.CellKey> capturedCoords = new HashSet<>();
        for (var c : captured) {
            capturedCoords.add(c.coord());
            sealedMap.putAll(service.tracker().sealedMap(world.getUID(), c.coord().chunkX(), c.coord().chunkZ()));
        }
        // Unloaded candidate/neighbor chunk: never sync-load for point 3 (terminal batch fail).
        if (!chunksLoadedForCells(world, capturedCoords)) {
            store.failBatchTx(opId, System.currentTimeMillis());
            return;
        }
        for (var c : captured) {
            currentData.put(c.coord(), world.getBlockAt(c.coord().x(), c.coord().y(), c.coord().z()).getBlockData().getAsString());
            for (var n : CreeperRecoverService.neighbors6(c.coord())) {
                currentData.putIfAbsent(n, world.getBlockAt(n.x(), n.y(), n.z()).getBlockData().getAsString());
            }
        }
        // Per-cell epoch/session: current values re-sampled now vs the reservation's captured values.
        Map<ChunkSealTracker.CellKey, Long> currentEpochByCell = new HashMap<>();
        Map<ChunkSealTracker.CellKey, Long> currentSessionByCell = new HashMap<>();
        for (var c : captured) {
            currentEpochByCell.put(c.coord(), currentEpochCached(world.getUID()));
            currentSessionByCell.put(c.coord(),
                    service.tracker().sessionSeq(world.getUID(), c.coord().chunkX(), c.coord().chunkZ()));
        }
        boolean pass1 =
                service.pass1AllCleanPerCell(
                        captured,
                        vanillaSet,
                        currentData,
                        sealedMap,
                        intakeOpen.getAsBoolean(),
                        shuttingDown.getAsBoolean(),
                        dbHealthy.getAsBoolean(),
                        currentEpochByCell,
                        reservation.epochByCell(),
                        currentSessionByCell,
                        reservation.sessionByCell());
        if (!pass1) {
            store.failBatchTx(opId, System.currentTimeMillis());
            return;
        }
        service.applySelfRemoval(
                        opId,
                        captured,
                        coord -> {
                            Block b = world.getBlockAt(coord.x(), coord.y(), coord.z());
                            b.setType(org.bukkit.Material.AIR, false);
                            return b.getBlockData().getAsString();
                        },
                        System.currentTimeMillis());
    }

    // ---- contamination (MONITOR, ignoreCancelled=true) ----

    private void handleContamination(Block block) {
        handleContamination(block, null);
    }

    /**
     * Self-mutation exemption requires the FULL exact match: same coord AND exact before BlockData
     * AND exact after BlockData ({@code SelfBlockMutationScope.isSelfMutation}). Events that carry
     * a genuine before-state pass it via {@code beforeData}; without one, only the coord+after
     * top-of-stack check applies (programmatic self mutations do not fire these events).
     */
    private void handleContamination(Block block, String beforeData) {
        if (block == null) {
            return;
        }
        var coord = new ChunkSealTracker.CellKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        String after = block.getBlockData().getAsString();
        var top = SelfBlockMutationScope.currentTop();
        if (beforeData != null) {
            if (SelfBlockMutationScope.isSelfMutation(coord, beforeData, after)) {
                return;
            }
        } else if (top != null && top.coord().equals(coord) && Objects.equals(top.expectedAfter(), after)) {
            return;
        }
        service.tracker().externalMutation(coord);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent e) {
        handleContamination(e.getBlock(), e.getBlockReplacedState().getBlockData().getAsString());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockMultiPlace(BlockMultiPlaceEvent e) {
        for (org.bukkit.block.BlockState state : e.getReplacedBlockStates()) {
            handleContamination(state.getBlock(), state.getBlockData().getAsString());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockGrow(BlockGrowEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockSpread(BlockSpreadEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityBlockForm(EntityBlockFormEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent e) {
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        handleContamination(e.getBlock());
        for (Block b : e.blockList()) {
            handleContamination(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        // Captured cells of the same batch are handled via scope; B_van cells are not tracked cells.
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) {
            handleContamination(b);
        }
        handleContamination(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) {
            handleContamination(b);
        }
        handleContamination(e.getBlock());
    }

    // ---- command invalidation (MONITOR, ignoreCancelled=false) ----

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onServerCommand(ServerCommandEvent event) {
        boolean commandBlockOrConsole =
                event.getSender() instanceof org.bukkit.command.ConsoleCommandSender
                        || event.getSender() instanceof BlockCommandSender;
        if (!commandBlockOrConsole) {
            // ServerCommandEvent only fires for console/command-block/minecart senders by design;
            // the explicit check documents the contract without weakening the invalidation.
            commandBlockOrConsole = true;
        }
        if (CommandInvalidation.isInvalidatingCommand(event.getCommand())) {
            invalidateAllWorlds();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onPlayerCommand(PlayerCommandPreprocessEvent event) {
        if (CommandInvalidation.isInvalidatingCommand(event.getMessage())) {
            invalidateAllWorlds();
        }
    }

    private void invalidateAllWorlds() {
        List<UUID> worlds = new ArrayList<>();
        for (World w : Bukkit.getWorlds()) {
            service.tracker().taintAllWorld(w.getUID());
            worlds.add(w.getUID());
        }
        // Deferred first-shot waits for tainted worlds are stale; drop them (fail-closed).
        synchronized (firstShotWaits) {
            firstShotWaits.keySet().removeIf(k -> worlds.contains(k.worldUuid()));
        }
        // DB first, cache second: the epoch caches are updated only from the DB-confirmed
        // read-back, so a failed increment can never leave memory ahead of the ledger.
        store.incrementWorldEpochsTx(worlds, System.currentTimeMillis())
                .whenComplete(
                        (v, ex) -> {
                            if (ex == null) {
                                preloadWorldEpochsByUuid(worlds);
                            }
                            // On failure the caches stay consistent with the (unchanged) DB;
                            // the next preload/world-load resyncs them.
                        });
    }

    // ---- restore pump (1 cell / 4 ticks, Y ascending; commander schedules every 4 ticks) ----

    public void restoreTick() {
        for (World world : Bukkit.getWorlds()) {
            if (!worldEligible(world)) {
                continue;
            }
            UUID worldUuid = world.getUID();
            store.loadDueCells(worldUuid, System.currentTimeMillis(), 1)
                    .whenComplete(
                            (cells, ex) -> {
                                if (cells == null || cells.isEmpty()) {
                                    return;
                                }
                                runOnMain(() -> attemptRestore(world, cells.getFirst()));
                            });
        }
    }

    private void attemptRestore(World world, CreeperStore.RestoreCell cell) {
        var coord = new ChunkSealTracker.CellKey(world.getUID(), cell.x(), cell.y(), cell.z());
        if (!chunksLoadedForCells(world, Set.of(coord))) {
            skipCellAndCommit(cell);
            return;
        }
        int retries = conflictRetries.getOrDefault(cell.cellOpId(), cell.retryCount());
        if (conflictPresentSafe(world.getUID(), cell.x(), cell.y(), cell.z())) {
            if (CreeperRestorePlanner.conflictRetryExhausted(retries)) {
                conflictRetries.remove(cell.cellOpId());
                skipCellAndCommit(cell);
                return;
            }
            conflictRetries.put(cell.cellOpId(), retries + 1);
            scheduleLater(() -> attemptRestore(world, cell), CreeperRestorePlanner.CONFLICT_RETRY_TICKS);
            return;
        }
        // Durable RESTORING write, then main-thread re-authorization.
        store.markRestoringTx(cell.cellOpId(), System.currentTimeMillis())
                .whenComplete(
                        (rows, ex) -> {
                            if (rows == null || rows != 1) {
                                return;
                            }
                            runOnMain(() -> restoreAfterPersisted(world, cell, retries));
                        });
    }

    private void restoreAfterPersisted(World world, CreeperStore.RestoreCell cell, int retries) {
        var coord = new ChunkSealTracker.CellKey(world.getUID(), cell.x(), cell.y(), cell.z());
        // Only DB facts (origins / vanilla set) are loaded async; ALL live block facts are
        // re-sampled inside the final main-thread callback below (point-5 re-authorization).
        Map<ChunkSealTracker.CellKey, String> origins = new HashMap<>();
        Set<ChunkSealTracker.CellKey> vanilla = new HashSet<>();
        store.loadCellsOfOp(cell.opId())
                .whenComplete(
                        (cells, ex1) -> {
                            if (cells != null) {
                                for (var c : cells) {
                                    origins.put(
                                            new ChunkSealTracker.CellKey(world.getUID(), c.x(), c.y(), c.z()),
                                            c.originBlockData());
                                }
                            }
                            store.loadBatch(cell.opId())
                                    .whenComplete(
                                            (batch, ex2) -> {
                                                if (batch.isPresent()) {
                                                    vanilla.addAll(parseCoordsJson(batch.get().coExplodedJson(), world.getUID()));
                                                }
                                                runOnMain(
                                                        () -> {
                                                            // Fresh re-sample INSIDE the final main callback:
                                                            // target, neighbors, seal, session, loaded chunks, conflict.
                                                            if (!chunksLoadedForCells(world, Set.of(coord))) {
                                                                skipCellAndCommit(cell);
                                                                return;
                                                            }
                                                            String liveFresh = world.getBlockAt(cell.x(), cell.y(), cell.z()).getBlockData().getAsString();
                                                            Map<ChunkSealTracker.CellKey, String> neighborFresh = new HashMap<>();
                                                            for (var n : CreeperRecoverService.neighbors6(coord)) {
                                                                neighborFresh.put(n, world.getBlockAt(n.x(), n.y(), n.z()).getBlockData().getAsString());
                                                            }
                                                            Map<ChunkSealTracker.CellKey, String> sealedFresh =
                                                                    new HashMap<>(service.tracker().sealedMap(world.getUID(), cell.chunkX(), cell.chunkZ()));
                                                            long sessionSeq = service.tracker().sessionSeq(world.getUID(), cell.chunkX(), cell.chunkZ());
                                                            boolean chunksOk =
                                                                    world.isChunkLoaded(cell.chunkX(), cell.chunkZ())
                                                                            && sessionSeq == cell.captureChunkSessionSeq();
                                                            var decision =
                                                                    service.preRestoreGate(
                                                                            cell,
                                                                            liveFresh,
                                                                            neighborFresh,
                                                                            sealedFresh,
                                                                            vanilla,
                                                                            origins,
                                                                            currentEpochCached(world.getUID()),
                                                                            chunksOk && service.tracker().isSealed(world.getUID(), cell.chunkX(), cell.chunkZ()),
                                                                            intakeOpen.getAsBoolean(),
                                                                            shuttingDown.getAsBoolean(),
                                                                            dbHealthy.getAsBoolean(),
                                                                            conflictPresentSafe(world.getUID(), cell.x(), cell.y(), cell.z()),
                                                                            retries);
                                                            if (decision == CreeperRecoverService.RestoreDecision.PROCEED) {
                                                                conflictRetries.remove(cell.cellOpId());
                                                                service.applyRestore(
                                                                        cell,
                                                                        cell.opId(),
                                                                        c -> {
                                                                            Block b = world.getBlockAt(c.x(), c.y(), c.z());
                                                                            try {
                                                                                b.setBlockData(Bukkit.createBlockData(cell.originBlockData()), false);
                                                                            } catch (IllegalArgumentException bad) {
                                                                                return "minecraft:air";
                                                                            }
                                                                            return b.getBlockData().getAsString();
                                                                        },
                                                                        sealedFresh.get(coord),
                                                                        System.currentTimeMillis());
                                                            } else if (decision == CreeperRecoverService.RestoreDecision.WAIT_CONFLICT) {
                                                                // Stay RESTORING (no terminal skip): retry within budget.
                                                                int next = retries + 1;
                                                                conflictRetries.put(cell.cellOpId(), next);
                                                                scheduleLater(
                                                                        () -> runOnMain(() -> restoreAfterPersisted(world, cell, next)),
                                                                        CreeperRestorePlanner.CONFLICT_RETRY_TICKS);
                                                            } else {
                                                                skipCellAndCommit(cell);
                                                            }
                                                        });
                                            });
                        });
    }

    static List<ChunkSealTracker.CellKey> parseCoordsJson(String json, UUID worldUuid) {
        List<ChunkSealTracker.CellKey> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        var matcher = java.util.regex.Pattern.compile("\\{\"x\":(-?\\d+),\"y\":(-?\\d+),\"z\":(-?\\d+)\\}").matcher(json);
        while (matcher.find()) {
            out.add(
                    new ChunkSealTracker.CellKey(
                            worldUuid,
                            Integer.parseInt(matcher.group(1)),
                            Integer.parseInt(matcher.group(2)),
                            Integer.parseInt(matcher.group(3))));
        }
        return out;
    }

    // ---- helpers ----

    /**
     * True only when every candidate chunk and every 6-face neighbor chunk is already loaded.
     * Checked BEFORE any {@code getBlockAt} so no synchronous chunk load can be triggered.
     */
    static boolean chunksLoadedForCells(World world, java.util.Collection<ChunkSealTracker.CellKey> cells) {
        if (world == null || cells == null) {
            return false;
        }
        java.util.Set<Long> checked = new HashSet<>();
        for (var c : cells) {
            if (c == null) {
                continue;
            }
            long own = ((long) c.chunkX() << 32) | (c.chunkZ() & 0xffffffffL);
            if (checked.add(own) && !world.isChunkLoaded(c.chunkX(), c.chunkZ())) {
                return false;
            }
            for (var n : CreeperRecoverService.neighbors6(c)) {
                long key = ((long) n.chunkX() << 32) | (n.chunkZ() & 0xffffffffL);
                if (checked.add(key) && !world.isChunkLoaded(n.chunkX(), n.chunkZ())) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Conflict probe: any probe failure is treated as a conflict (safe skip/wait, never proceed). */
    private boolean conflictPresentSafe(UUID worldUuid, int x, int y, int z) {
        try {
            return ports.conflict().cellIntersectsEntity(worldUuid, x, y, z);
        } catch (Throwable ex) {
            return true;
        }
    }

    /** Terminal cell skip + batch finalization + in-memory budget release. */
    private void skipCellAndCommit(CreeperStore.RestoreCell cell) {
        var coord = new ChunkSealTracker.CellKey(UUID.fromString(cell.worldUuid()), cell.x(), cell.y(), cell.z());
        service.tracker().forgetCell(coord);
        conflictRetries.remove(cell.cellOpId());
        store.skipCellTx(cell.cellOpId(), "SKIPPED_CONFLICT", System.currentTimeMillis())
                .whenComplete(
                        (rows, ex) -> store.commitBatchIfCompleteTx(cell.opId(), System.currentTimeMillis()));
    }

    private int activeCellsInWorld(UUID worldUuid) {
        int n = service.tracker().activeCellCount(worldUuid);
        for (var r : pendingByOp.values()) {
            if (r.worldUuid().equals(worldUuid)) {
                n += r.captured().size();
            }
        }
        return n;
    }

    boolean cellIntersectsAnyEntity(World world, int x, int y, int z) {
        BoundingBox cell = new BoundingBox(x, y, z, x + 1.0, y + 1.0, z + 1.0);
        for (Entity entity : world.getNearbyEntities(new org.bukkit.Location(world, x + 0.5, y + 0.5, z + 0.5), 1.5, 1.5, 1.5)) {
            try {
                if (entity.getBoundingBox().overlaps(cell)) {
                    return true;
                }
            } catch (Throwable ignored) {
                // entity without a live bounding box cannot conflict
            }
        }
        return false;
    }

    private long currentTick() {
        try {
            return Bukkit.getServer().getCurrentTick();
        } catch (Throwable ex) {
            return 0L;
        }
    }

    private void runOnMain(Runnable task) {
        if (plugin == null || Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private void scheduleLater(Runnable task, long delayTicks) {
        if (plugin == null || Bukkit.getServer() == null) {
            task.run();
            return;
        }
        Bukkit.getScheduler().runTaskLater(plugin, task, Math.max(1L, delayTicks));
    }

    private static String worldFolderRelpath(World world) {
        try {
            var container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
            var folder = world.getWorldFolder().toPath().toAbsolutePath().normalize();
            if (folder.startsWith(container)) {
                return container.relativize(folder).toString().replace('\\', '/');
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return world.getName();
    }

    static boolean isTile(Block block) {
        try {
            return block.getState() instanceof TileState;
        } catch (Throwable ex) {
            return false;
        }
    }

    public Optional<CreeperRecoverService.CaptureReservation> pendingReservation(String opId) {
        return Optional.ofNullable(pendingByOp.get(opId));
    }
}

package dev.fugu.qol.feature.loader;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Bukkit wiring for Q-22 (§4.3): protection at {@code HIGH} over the in-memory loader index,
 * place/refuel/break entries at {@code HIGHEST} (cancel-first, reservation-first), chunk PDC
 * {@code fuguqol:loader_id}/{@code fuguqol:loader_pos} stamping, and the two periodic pumps the
 * commander schedules — {@link #tickResumePump()} (4 chunks/tick via the service/guard) and
 * {@link #tickFuelAndCheckpoint()} (30s CAS-serialised checkpoints + RESERVED TTL sweep).
 *
 * <p>Every DB decision is re-checked inside the service transactions; the index is only the
 * synchronous event-time snapshot (primed on chunk load and refreshed after each service op).
 * No handler blocks on a DB future: entries cancel synchronously from the snapshot, reserve
 * asynchronously, then re-verify and apply on the main thread.
 */
public final class FuelChunkLoaderListener implements Listener {

    public static final NamespacedKey LOADER_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(FuelChunkLoaderService.LOADER_ID_KEY));
    public static final NamespacedKey LOADER_POS_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(FuelChunkLoaderService.LOADER_POS_KEY));
    public static final NamespacedKey LOADER_ITEM_KEY =
            Objects.requireNonNull(NamespacedKey.fromString(FuelChunkLoaderService.LOADER_ITEM_KEY));
    public static final NamespacedKey QOL_OP_ID_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fuguqol:last_qol_op_id"));
    public static final NamespacedKey QOL_OP_GEN_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fuguqol:last_qol_op_gen"));
    /** Loader ops written by {@link FuelChunkLoaderService} always carry {@code op_gen = 1}. */
    public static final long LOADER_OP_GEN = 1L;
    /** Refuel apply retries (DB_OP_IN_FLIGHT / CAS_MISMATCH re-read) before rollback + fuel return. */
    public static final int REFUEL_MAX_ATTEMPTS = 3;

    private record PendingRefuel(
            String loaderId, String opId, long fuelMs, UUID actorUuid, String expectedStatus,
            long expectedRuntimeGen, long expectedCheckpointSeq, String fuelMaterial, int attempt) {}

    /** Final-exit pause that lost the DB-op slot race; retried while nobody is online. */
    private record PendingPauseRetry(String loaderId, long remainingMs, long nextAttemptMs) {}

    /** Pause-retry backoff: one 20-tick pump interval, so retries never hammer the writer queue. */
    static final long PAUSE_RETRY_BACKOFF_MS = 1_000L;

    private final Plugin plugin;
    private final FuelChunkLoaderService service;
    private final LoaderWorldPort world;
    private final LoaderProtectionPort protection;
    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier intakeOpen;
    private final BooleanSupplier shuttingDown;
    private final PlayerDatVerifier datVerifier;
    /**
     * Main-thread executor: every Paper API / world-port / {@code .dat} call following an async DB
     * completion hops through it. Production injects the plugin scheduler executor; the legacy
     * constructors fall back to the plugin scheduler (or inline when no plugin/server exists).
     */
    private final Executor mainThreadExecutor;
    /** Online-player count source for the 0↔1 lifecycle gates (production: Bukkit online size). */
    private final Supplier<Integer> onlineCountSupplier;
    /** Shared whole-ledger apply-started registry (explicitly injected in production wiring). */
    private final ApplyStartedRegistry applyStartedRegistry;
    private final Logger logger;

    private final Map<String, FuelChunkLoaderService.LoaderRow> byBlock = new ConcurrentHashMap<>();
    private final Map<String, String> loaderIdByChunk = new ConcurrentHashMap<>();
    private final Map<String, Long> lastCheckpointMsByLoader = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<PendingRefuel> pendingRefuelRetries = new ConcurrentLinkedQueue<>();
    private final Map<String, PendingPauseRetry> pendingPauseRetryByLoader = new ConcurrentHashMap<>();

    /** Canonical constructor (config supplier + main-thread executor + online-count supplier). */
    public FuelChunkLoaderListener(
            Plugin plugin,
            FuelChunkLoaderService service,
            LoaderWorldPort world,
            LoaderProtectionPort protection,
            Supplier<QolConfig> configSupplier,
            BooleanSupplier intakeOpen,
            BooleanSupplier shuttingDown,
            PlayerDatVerifier datVerifier,
            Executor mainThreadExecutor,
            Supplier<Integer> onlineCountSupplier) {
        this(plugin, service, world, protection, configSupplier, intakeOpen, shuttingDown,
                datVerifier, mainThreadExecutor, onlineCountSupplier, null);
    }

    /**
     * Full wiring: additionally injects the shared whole-ledger {@link ApplyStartedRegistry}.
     * When {@code null}, the service's registry is reused so service/listener/command always
     * share one registry after the plugin-level wiring passes its instance to the service.
     */
    public FuelChunkLoaderListener(
            Plugin plugin,
            FuelChunkLoaderService service,
            LoaderWorldPort world,
            LoaderProtectionPort protection,
            Supplier<QolConfig> configSupplier,
            BooleanSupplier intakeOpen,
            BooleanSupplier shuttingDown,
            PlayerDatVerifier datVerifier,
            Executor mainThreadExecutor,
            Supplier<Integer> onlineCountSupplier,
            ApplyStartedRegistry applyStartedRegistry) {
        this.plugin = plugin;
        this.service = Objects.requireNonNull(service, "service");
        this.applyStartedRegistry = applyStartedRegistry != null
                ? applyStartedRegistry
                : service.applyStartedRegistry();
        this.world = world != null ? world : LoaderWorldPort.failClosed();
        this.protection = protection != null ? protection : LoaderProtectionPort.failClosed();
        this.configSupplier = configSupplier != null ? configSupplier : QolConfig::allDisabled;
        this.intakeOpen = intakeOpen == null ? () -> false : intakeOpen;
        this.shuttingDown = shuttingDown == null ? () -> false : shuttingDown;
        this.datVerifier = datVerifier;
        this.mainThreadExecutor = mainThreadExecutor != null ? mainThreadExecutor : defaultMainExecutor(plugin);
        this.onlineCountSupplier = onlineCountSupplier != null ? onlineCountSupplier
                : () -> {
                    try {
                        var online = Bukkit.getOnlinePlayers();
                        return online == null ? 0 : online.size();
                    } catch (Throwable ex) {
                        return 0;
                    }
                };
        this.logger = plugin != null ? plugin.getLogger() : Logger.getLogger(FuelChunkLoaderListener.class.getName());
    }

    public FuelChunkLoaderListener(
            Plugin plugin,
            FuelChunkLoaderService service,
            LoaderWorldPort world,
            LoaderProtectionPort protection,
            Supplier<QolConfig> configSupplier,
            BooleanSupplier intakeOpen,
            BooleanSupplier shuttingDown,
            PlayerDatVerifier datVerifier,
            Executor mainThreadExecutor) {
        this(plugin, service, world, protection, configSupplier, intakeOpen, shuttingDown, datVerifier,
                mainThreadExecutor, null);
    }

    /** Backwards-compatible snapshot-config constructor (executor falls back to the plugin scheduler). */
    public FuelChunkLoaderListener(
            Plugin plugin,
            FuelChunkLoaderService service,
            LoaderWorldPort world,
            LoaderProtectionPort protection,
            QolConfig config,
            BooleanSupplier intakeOpen,
            BooleanSupplier shuttingDown,
            PlayerDatVerifier datVerifier) {
        this(plugin, service, world, protection,
                config == null ? null : (Supplier<QolConfig>) () -> config,
                intakeOpen, shuttingDown, datVerifier, null, null);
    }

    public FuelChunkLoaderListener(
            Plugin plugin,
            FuelChunkLoaderService service,
            LoaderWorldPort world,
            LoaderProtectionPort protection,
            QolConfig config,
            BooleanSupplier intakeOpen) {
        this(plugin, service, world, protection, config, intakeOpen, () -> false, null);
    }

    /** Fail-closed convenience: intake stays closed until the commander supplies the real gate. */
    public FuelChunkLoaderListener(
            Plugin plugin, FuelChunkLoaderService service, LoaderWorldPort world, LoaderProtectionPort protection, QolConfig config) {
        this(plugin, service, world, protection, config, () -> false, () -> false, null);
    }

    private static Executor defaultMainExecutor(Plugin plugin) {
        if (plugin == null) {
            return Runnable::run;
        }
        return task -> {
            if (Bukkit.isPrimaryThread()) {
                task.run();
            } else {
                Bukkit.getScheduler().runTask(plugin, task);
            }
        };
    }

    private QolConfig cfg() {
        QolConfig current = null;
        try {
            current = configSupplier.get();
        } catch (Throwable ignored) {
            current = null;
        }
        return current == null ? QolConfig.allDisabled() : current;
    }

    public Executor mainThreadExecutor() {
        return mainThreadExecutor;
    }

    /** The shared apply-started registry used by this listener (never null). */
    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    /** Current online-player count (0 when the supplier is unavailable/fails closed in tests). */
    public int onlineCount() {
        Integer count = null;
        try {
            count = onlineCountSupplier.get();
        } catch (Throwable ignored) {
            count = null;
        }
        return count == null ? 0 : Math.max(0, count);
    }

    public boolean featureEnabled() {
        return cfg().featureEnabled(QolConfig.Feature.Q22_FUEL_CHUNK_LOADER);
    }

    // ---- loader index (synchronous event-time snapshot) ----

    private static String blockKey(UUID worldUuid, int x, int y, int z) {
        return worldUuid + "|" + x + "," + y + "," + z;
    }

    private static String chunkKey(UUID worldUuid, int cx, int cz) {
        return worldUuid + "|" + cx + "," + cz;
    }

    public void indexLoader(FuelChunkLoaderService.LoaderRow row) {
        if (row == null) {
            return;
        }
        removeLoader(row.loaderId());
        if ("REMOVED".equals(row.status())) {
            lastCheckpointMsByLoader.remove(row.loaderId());
            return;
        }
        byBlock.put(blockKey(row.worldUuid(), row.blockX(), row.blockY(), row.blockZ()), row);
        loaderIdByChunk.put(chunkKey(row.worldUuid(), row.chunkX(), row.chunkZ()), row.loaderId());
        if ("ACTIVE".equals(row.status())) {
            lastCheckpointMsByLoader.putIfAbsent(row.loaderId(), System.currentTimeMillis());
        }
    }

    public void removeLoader(String loaderId) {
        byBlock.values().removeIf(row -> loaderId.equals(row.loaderId()));
        loaderIdByChunk.values().removeIf(loaderId::equals);
    }

    public FuelChunkLoaderService.LoaderRow indexedLoaderAt(UUID worldUuid, int x, int y, int z) {
        return byBlock.get(blockKey(worldUuid, x, y, z));
    }

    private FuelChunkLoaderService.LoaderRow indexedLoaderInChunk(UUID worldUuid, int cx, int cz) {
        String loaderId = loaderIdByChunk.get(chunkKey(worldUuid, cx, cz));
        if (loaderId == null) {
            return null;
        }
        for (FuelChunkLoaderService.LoaderRow row : byBlock.values()) {
            if (loaderId.equals(row.loaderId())) {
                return row;
            }
        }
        return null;
    }

    public void refreshLoaderIndex(String loaderId) {
        if (loaderId == null) {
            return;
        }
        service.getLoader(loaderId).whenComplete((row, ex) -> {
            if (ex == null) {
                indexLoader(row);
            }
        });
    }

    private long indexedActiveCount(UUID ownerUuidOrNull) {
        long count = 0;
        for (FuelChunkLoaderService.LoaderRow row : byBlock.values()) {
            if (!"REMOVED".equals(row.status()) && (ownerUuidOrNull == null || ownerUuidOrNull.equals(row.ownerUuid()))) {
                count++;
            }
        }
        return count;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!featureEnabled() || event == null || event.getChunk() == null) {
            return;
        }
        Chunk chunk = event.getChunk();
        World worldRef = chunk.getWorld();
        if (worldRef == null || cfg().isWorldExcluded(worldRef.getName())) {
            return;
        }
        service.getLoaderAtChunk(worldRef.getUID(), chunk.getX(), chunk.getZ())
                .whenComplete((row, ex) -> {
                    if (ex == null) {
                        indexLoader(row);
                    }
                });
    }

    // ---- HIGH protection ----

    private boolean isProtectedIndexed(Block block) {
        if (block == null) {
            return false;
        }
        FuelChunkLoaderService.LoaderRow row = indexedLoaderAt(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        return row != null && FuelChunkLoaderService.isProtectedStatus(row.status());
    }

    /** Pure PDC fingerprint check: loader id present and {@code loader_pos} exactly at this block. */
    static boolean chunkPdcMatches(String loaderId, String loaderPos, int x, int y, int z) {
        return loaderId != null && !loaderId.isBlank()
                && FuelChunkLoaderService.formatPos(x, y, z).equals(loaderPos);
    }

    /**
     * Pure refuel identity recheck: the clicked cell must still be <em>this</em> reservation's
     * loader body, proven by the loader index (same id, protected status) or by the chunk PDC
     * (same id at exactly this block). Own-protection {@code OWNED} verdicts must never be
     * required here — the clicked cell is supposed to be protected by our own SPI. Any
     * mismatch, missing identity or null input fails closed.
     */
    static boolean isOwnLoaderIdentityForRecheck(
            String expectedLoaderId, String indexedLoaderId, String indexedStatus,
            String pdcLoaderId, String pdcLoaderPos, int blockX, int blockY, int blockZ) {
        if (expectedLoaderId == null || expectedLoaderId.isBlank()) {
            return false;
        }
        boolean indexed = expectedLoaderId.equals(indexedLoaderId)
                && FuelChunkLoaderService.isProtectedStatus(indexedStatus);
        if (indexed) {
            return true;
        }
        return expectedLoaderId.equals(pdcLoaderId)
                && chunkPdcMatches(pdcLoaderId, pdcLoaderPos, blockX, blockY, blockZ);
    }

    /**
     * Synchronous chunk-PDC direct read (main thread, loaded chunk only): protects a loader
     * coordinate even before the async DB-backed index has primed. Coordinate must match the
     * stored {@code fuguqol:loader_pos} exactly.
     */
    private boolean chunkPdcProtects(Block block) {
        if (block == null) {
            return false;
        }
        Chunk chunk = loadedChunk(block);
        if (chunk == null) {
            return false;
        }
        try {
            var pdc = chunk.getPersistentDataContainer();
            Object id = pdc.get(LOADER_ID_KEY, PersistentDataType.STRING);
            Object pos = pdc.get(LOADER_POS_KEY, PersistentDataType.STRING);
            return chunkPdcMatches(
                    id instanceof String s ? s : null,
                    pos instanceof String s ? s : null,
                    block.getX(), block.getY(), block.getZ());
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Reads one string value from the loaded chunk's PDC (null when absent/unloaded/error). */
    private String chunkPdcValue(Block block, NamespacedKey key) {
        if (block == null) {
            return null;
        }
        Chunk chunk = loadedChunk(block);
        if (chunk == null) {
            return null;
        }
        try {
            Object value = chunk.getPersistentDataContainer().get(key, PersistentDataType.STRING);
            return value instanceof String s ? s : null;
        } catch (Throwable ex) {
            return null;
        }
    }

    /**
     * Fail-closed proof that {@code clicked} is still the body of loader {@code loaderId}:
     * lodestone type plus index identity (same id, protected status) or chunk-PDC identity
     * (same id stamped at exactly this block). Any missing/mismatched/unloaded/error state
     * is {@code false} (no fuel consumed, reservation rolled back by the caller).
     */
    private boolean isOwnLoaderBody(Block clicked, String loaderId) {
        if (clicked == null || loaderId == null || clicked.getType() != Material.LODESTONE) {
            return false;
        }
        try {
            FuelChunkLoaderService.LoaderRow row = indexedLoaderAt(
                    clicked.getWorld().getUID(), clicked.getX(), clicked.getY(), clicked.getZ());
            return isOwnLoaderIdentityForRecheck(
                    loaderId,
                    row == null ? null : row.loaderId(),
                    row == null ? null : row.status(),
                    chunkPdcValue(clicked, LOADER_ID_KEY),
                    chunkPdcValue(clicked, LOADER_POS_KEY),
                    clicked.getX(),
                    clicked.getY(),
                    clicked.getZ());
        } catch (Throwable ex) {
            return false;
        }
    }

    /** Index or synchronous chunk-PDC protection (break / explode / piston / place). */
    private boolean isProtected(Block block) {
        return isProtectedIndexed(block) || chunkPdcProtects(block);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockBreakProtection(BlockBreakEvent event) {
        if (!featureEnabled() || event == null || event.getBlock() == null) {
            return;
        }
        Block block = event.getBlock();
        if (cfg().isWorldExcluded(block.getWorld().getName())) {
            return;
        }
        FuelChunkLoaderService.LoaderRow row = indexedLoaderAt(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        Player player = event.getPlayer();
        if (row == null || !FuelChunkLoaderService.isProtectedStatus(row.status())) {
            // Index not primed yet: synchronous chunk-PDC direct read still protects immediately
            // (owner unknown here, so fail closed for everyone this tick).
            if (chunkPdcProtects(block)) {
                event.setCancelled(true);
                if (player != null) {
                    player.sendMessage("§cこのチャンクローダーは保護されています。");
                }
            }
            return;
        }
        boolean ownerOrOp = player != null && (player.isOp() || player.getUniqueId().equals(row.ownerUuid()));
        if (!ownerOrOp) {
            event.setCancelled(true);
            if (player != null) {
                player.sendMessage("§cこのチャンクローダーは保護されています。");
            }
        }
        // Owner/OP proceed to the HIGHEST reservation-first break entry.
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockPlaceProtection(BlockPlaceEvent event) {
        if (!featureEnabled() || event == null || event.getBlockPlaced() == null) {
            return;
        }
        Block block = event.getBlockPlaced();
        if (cfg().isWorldExcluded(block.getWorld().getName())) {
            return;
        }
        if (isProtected(block)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplodeProtection(BlockExplodeEvent event) {
        if (!featureEnabled() || event == null || event.blockList() == null) {
            return;
        }
        event.blockList().removeIf(this::isProtected);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplodeProtection(EntityExplodeEvent event) {
        if (!featureEnabled() || event == null || event.blockList() == null) {
            return;
        }
        event.blockList().removeIf(this::isProtected);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtendProtection(BlockPistonExtendEvent event) {
        if (!featureEnabled() || event == null) {
            return;
        }
        if (pistonTouchesProtected(event.getBlock(), event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetractProtection(BlockPistonRetractEvent event) {
        if (!featureEnabled() || event == null) {
            return;
        }
        if (pistonTouchesProtected(event.getBlock(), event.getBlocks(), event.getDirection())) {
            event.setCancelled(true);
        }
    }

    private boolean pistonTouchesProtected(Block piston, List<Block> moved, BlockFace direction) {
        if (piston != null && isProtected(piston)) {
            return true;
        }
        if (moved == null) {
            return false;
        }
        for (Block block : moved) {
            if (isProtected(block)) {
                return true;
            }
            if (direction != null && isProtected(block.getRelative(direction))) {
                return true;
            }
        }
        return false;
    }

    // ---- HIGHEST place entry (OUT_OF_FUEL start, caps 2/1/24) ----

    static boolean isLoaderItem(ItemStack item) {
        if (item == null || item.isEmpty() || item.getType() != Material.LODESTONE || !item.hasItemMeta()) {
            return false;
        }
        try {
            var pdc = item.getItemMeta().getPersistentDataContainer();
            if (!pdc.has(LOADER_ITEM_KEY)) {
                return false;
            }
            Object value = pdc.get(LOADER_ITEM_KEY, PersistentDataType.BYTE);
            if (value instanceof Byte b) {
                return b.byteValue() == 1;
            }
            Object stringValue = pdc.get(LOADER_ITEM_KEY, PersistentDataType.STRING);
            if ("1".equals(stringValue)) {
                return true;
            }
            Object intValue = pdc.get(LOADER_ITEM_KEY, PersistentDataType.INTEGER);
            return intValue instanceof Integer i && i.intValue() == 1;
        } catch (Throwable ex) {
            return false;
        }
    }

    /**
     * Common loader-item factory: one {@code LODESTONE} carrying
     * {@code fuguqol:chunk_loader_item = (byte) 1}. Used by {@code /chunkloader give} and by
     * {@code /chunkloader claim} so a claimed loader can always be placed again.
     */
    public static ItemStack createLoaderItem(int amount) {
        try {
            ItemStack item = new ItemStack(Material.LODESTONE, Math.max(1, amount));
            var meta = item.getItemMeta();
            if (meta != null) {
                meta.getPersistentDataContainer().set(LOADER_ITEM_KEY, PersistentDataType.BYTE, (byte) 1);
                item.setItemMeta(meta);
            }
            return item;
        } catch (Throwable ignored) {
            // No registry/item factory available (unit tests without a server cannot construct
            // ItemStack at all): return null so callers fail closed instead of crashing.
            // Production always constructs and stamps the PDC byte above.
            return null;
        }
    }

    public static ItemStack createLoaderItem() {
        return createLoaderItem(1);
    }

    private boolean gatesOpen(Player player, World worldRef) {
        return featureEnabled()
                && intakeOpen.getAsBoolean()
                && !shuttingDown.getAsBoolean()
                && player != null
                && player.isOnline()
                && worldRef != null
                && !cfg().isWorldExcluded(worldRef.getName());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event == null || event.getBlockPlaced() == null || event.getPlayer() == null) {
            return;
        }
        Player player = event.getPlayer();
        Block block = event.getBlockPlaced();
        World worldRef = block.getWorld();
        if (!featureEnabled() || !isLoaderItem(event.getItemInHand())) {
            return; // not a QoL loader placement at all: vanilla behaviour untouched
        }
        // Recognised loader item: cancel vanilla in ALL cases from this point (gates closed,
        // protected, protection unknown, caps reached) so the tagged lodestone can never fall
        // through to a plain vanilla placement/drop. Failure cases return a reason message only.
        event.setCancelled(true);
        if (!gatesOpen(player, worldRef)) {
            player.sendMessage("§c現在チャンクローダーを設置できません。");
            return;
        }
        UUID worldUuid = worldRef.getUID();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        FuelChunkLoaderService.LoaderRow atBlock = indexedLoaderAt(worldUuid, x, y, z);
        FuelChunkLoaderService.LoaderRow atChunk =
                indexedLoaderInChunk(worldUuid, FuelChunkLoaderService.chunkCoord(x), FuelChunkLoaderService.chunkCoord(z));
        if ((atBlock != null && FuelChunkLoaderService.isProtectedStatus(atBlock.status()))
                || (atChunk != null && FuelChunkLoaderService.isProtectedStatus(atChunk.status()))
                || chunkPdcProtects(block)) {
            player.sendMessage("§cこの座標/チャンクには既にチャンクローダーがあります。");
            return;
        }
        if (!protection.isProvenUnowned(worldUuid, x, y, z)) {
            player.sendMessage("§c保護状態を確認できない場所には設置できません。");
            return;
        }
        // Synchronous snapshot caps (2/player, 1/chunk via index above, 24 total); the
        // reservation TX re-checks all quotas authoritatively in the DB.
        if (indexedActiveCount(null) >= cfg().loaderMaxTotal()) {
            player.sendMessage("§cチャンクローダーの全体上限に達しています。");
            return;
        }
        if (indexedActiveCount(player.getUniqueId()) >= cfg().loaderMaxPerPlayer()) {
            player.sendMessage("§cチャンクローダーは1人最大" + cfg().loaderMaxPerPlayer() + "基です。");
            return;
        }
        if (cfg().loaderMaxPerChunk() <= 0) {
            player.sendMessage("§cこのチャンクへの設置は無効化されています。");
            return;
        }
        // Vanilla already cancelled above: item unconsumed, block unplaced, until reservation commits.
        String loaderId = UUID.randomUUID().toString();
        long nowMs = System.currentTimeMillis();
        service.reservePlace(
                        loaderId,
                        player.getUniqueId(),
                        player.getUniqueId().toString(),
                        worldUuid,
                        worldFolderRelpath(worldRef),
                        safeMinY(worldRef),
                        safeMaxY(worldRef),
                        x,
                        y,
                        z,
                        nowMs)
                .whenComplete(
                        (reservation, ex) -> {
                            if (ex != null || reservation == null || !reservation.reserved()) {
                                runOnMain(() -> player.sendMessage("§cチャンクローダーの設置予約に失敗しました" + (reservation == null ? "" : ": " + reservation.reason())));
                                return;
                            }
                            runOnMain(() -> applyPlace(player, block, loaderId, reservation.opId(), nowMs));
                        });
    }

    private void applyPlace(Player player, Block block, String loaderId, String opId, long nowMs) {
        UUID worldUuid = block.getWorld().getUID();
        boolean recheck = !shuttingDown.getAsBoolean()
                && intakeOpen.getAsBoolean()
                && player.isOnline()
                && block.getType() == Material.AIR
                && protection.isProvenUnowned(worldUuid, block.getX(), block.getY(), block.getZ())
                && indexedLoaderAt(worldUuid, block.getX(), block.getY(), block.getZ()) == null
                && indexedLoaderInChunk(worldUuid, FuelChunkLoaderService.chunkCoord(block.getX()), FuelChunkLoaderService.chunkCoord(block.getZ())) == null
                && isLoaderItem(player.getInventory().getItemInMainHand());
        if (!recheck) {
            service.rollbackPlaceReservation(loaderId, opId, 1L, System.currentTimeMillis());
            if (player.isOnline()) {
                player.sendMessage("§c設置条件が変化したためチャンクローダーの設置を中止しました。");
            }
            return;
        }
        service.markApplyStarted(loaderId, opId);
        consumeMainHand(player, 1);
        block.setType(Material.LODESTONE, false);
        boolean stamped = stampChunkPdc(block, loaderId, FuelChunkLoaderService.formatPos(block.getX(), block.getY(), block.getZ()));
        stampPlayerOp(player, opId);
        if (!stamped || block.getType() != Material.LODESTONE) {
            logger.warning("チャンクローダー設置の現物刻印に失敗しました (Stage A で REVIEW_REQUIRED になります): " + loaderId);
            return;
        }
        service.confirmPlaceApplied(loaderId, opId, 1L, System.currentTimeMillis())
                .whenComplete(
                        (applied, ex) -> runOnMain(() -> {
                            if (ex != null || !Boolean.TRUE.equals(applied)) {
                                logger.warning("LOADER_PLACE LIVE_APPLIED への遷移に失敗しました: " + loaderId);
                                return;
                            }
                            // OUT_OF_FUEL start; .dat verification (saveData) must run on main thread.
                            if (datVerifier != null && player.isOnline() && verifyDatStamp(player, opId)) {
                                service.verifyPlaceDatAndCommit(loaderId, opId, System.currentTimeMillis());
                            }
                            refreshLoaderIndex(loaderId);
                            if (player.isOnline()) {
                                player.sendMessage("§aチャンクローダーを設置しました（燃料なしで開始します）。右クリックで給油できます。");
                            }
                        }));
    }

    // ---- HIGHEST refuel entry (any player, 72h cap) ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onRefuel(PlayerInteractEvent event) {
        if (event == null
                || event.getAction() != Action.RIGHT_CLICK_BLOCK
                || event.getHand() != EquipmentSlot.HAND
                || !event.hasBlock()
                || event.getClickedBlock() == null) {
            return;
        }
        Player player = event.getPlayer();
        Block clicked = event.getClickedBlock();
        World worldRef = clicked.getWorld();
        if (!gatesOpen(player, worldRef)) {
            return;
        }
        FuelChunkLoaderService.LoaderRow row = indexedLoaderAt(worldRef.getUID(), clicked.getX(), clicked.getY(), clicked.getZ());
        if (row == null || !FuelChunkLoaderService.isProtectedStatus(row.status())) {
            return;
        }
        ItemStack held = event.getItem() != null ? event.getItem() : player.getInventory().getItemInMainHand();
        Long fuelMs = held == null ? null : cfg().fuelMsFor(held.getType().name());
        if (fuelMs == null) {
            return;
        }
        if (player.isSneaking()) {
            return;
        }
        long cap = Math.min(cfg().loaderMaxFuelMs(), FuelChunkLoaderService.MAX_FUEL_MS);
        FuelChunkLoaderService.RefuelEntryDecision decision =
                FuelChunkLoaderService.evaluateRefuelEntry(row, fuelMs, cap, false);
        if (!decision.allowed()) {
            if ("FUEL_CAP_EXCEEDED".equals(decision.reason())) {
                player.sendMessage("§c燃料が上限（72時間）を超えるため給油できません（アイテムは消費されません）。");
            }
            return;
        }
        event.setCancelled(true);
        String fuelMaterial = held.getType().name();
        long nowMs = System.currentTimeMillis();
        service.reserveRefuel(
                row.loaderId(), player.getUniqueId(), fuelMs.longValue(), nowMs,
                safeMinY(worldRef), safeMaxY(worldRef))
                .whenComplete(
                        (reservation, ex) -> {
                            if (ex != null || reservation == null || !reservation.reserved()) {
                                runOnMain(() -> {
                                    if (player.isOnline()) {
                                        player.sendMessage("§c給油予約に失敗しました" + (reservation == null ? "" : ": " + reservation.reason()));
                                    }
                                });
                                return;
                            }
                            runOnMain(() -> applyRefuel(player, clicked, reservation, fuelMs.longValue(), fuelMaterial));
                        });
    }

    private void applyRefuel(
            Player player, Block clicked, FuelChunkLoaderService.RefuelReservation reservation,
            long fuelMs, String fuelMaterial) {
        String loaderId = reservation.loaderId();
        // Re-verification must confirm the SAME fuel material reserved at entry (and its fuel
        // value), not merely "some fuel": swapping the held item aborts before any consumption.
        ItemStack mainHand = player.getInventory().getItemInMainHand();
        String mainHandMaterial = mainHand == null ? null : mainHand.getType().name();
        Long mainHandFuelMs = mainHandMaterial == null ? null : cfg().fuelMsFor(mainHandMaterial);
        // NOTE: never require protection.isProvenUnowned for the clicked cell here — it is this
        // loader's own body, so our own protection SPI correctly reports it OWNED and the
        // recheck would always roll back. Identity is re-proven instead (index row or chunk
        // PDC for this exact loaderId at this exact block), fail-closed on any mismatch.
        boolean recheck = !shuttingDown.getAsBoolean()
                && intakeOpen.getAsBoolean()
                && player.isOnline()
                && clicked.getType() == Material.LODESTONE
                && isOwnLoaderBody(clicked, loaderId)
                && fuelMaterial != null && fuelMaterial.equals(mainHandMaterial)
                && mainHandFuelMs != null && mainHandFuelMs.longValue() == fuelMs;
        if (!recheck) {
            logger.warning("給油の再照合に失敗しました（予約をロールバックします）: " + loaderId);
            service.rollbackRefuelReservation(loaderId, reservation.opId(), System.currentTimeMillis());
            if (player.isOnline()) {
                player.sendMessage("§c給油条件が変化したため中止しました（燃料は消費されていません）。");
            }
            return;
        }
        service.markApplyStarted(loaderId, reservation.opId());
        consumeMainHand(player, 1);
        stampPlayerOp(player, reservation.opId());
        PendingRefuel pending = new PendingRefuel(
                loaderId, reservation.opId(), fuelMs, player.getUniqueId(), reservation.expectedStatus(),
                reservation.expectedRuntimeGen(), reservation.expectedCheckpointSeq(), fuelMaterial, 0);
        attemptRefuelApply(player, clicked, pending);
    }

    private void attemptRefuelApply(Player player, Block clicked, PendingRefuel pending) {
        service.applyRefuel(
                        pending.loaderId(),
                        pending.opId(),
                        pending.fuelMs(),
                        pending.expectedRuntimeGen(),
                        pending.expectedCheckpointSeq(),
                        pending.expectedStatus(),
                        shuttingDown.getAsBoolean(),
                        System.currentTimeMillis())
                .whenComplete(
                        (result, ex) -> {
                            if (ex == null && result != null && result.applied()) {
                                // .dat capture (saveData) and all player/world reads hop to main.
                                runOnMain(() -> {
                                    if (datVerifier != null && player != null && player.isOnline() && verifyDatStamp(player, pending.opId())) {
                                        service.verifyRefuelDatAndCommit(pending.loaderId(), pending.opId(), System.currentTimeMillis());
                                    }
                                    refreshLoaderIndex(pending.loaderId());
                                    // Fuelled from OUT_OF_FUEL: resume through the 4/tick queue when populated.
                                    if ("PAUSED_EMPTY".equals(result.newStatus()) || "PAUSED_SHUTDOWN".equals(result.newStatus())) {
                                        service.enqueueResume(pending.loaderId());
                                    }
                                    if (player != null && player.isOnline()) {
                                        player.sendMessage("§aチャンクローダーに給油しました。");
                                    }
                                });
                                return;
                            }
                            String reason = result == null ? "exception" : result.reason();
                            if (("DB_OP_IN_FLIGHT".equals(reason) || "CAS_MISMATCH".equals(reason))
                                    && pending.attempt() < REFUEL_MAX_ATTEMPTS) {
                                // Retry with the freshly re-read seq (drain): the reservation slot is
                                // still held by this op and fuel was consumed exactly once, so the
                                // retry applies the same reservation without re-consuming.
                                pendingRefuelRetries.add(new PendingRefuel(
                                        pending.loaderId(), pending.opId(), pending.fuelMs(), pending.actorUuid(),
                                        pending.expectedStatus(), pending.expectedRuntimeGen(),
                                        pending.expectedCheckpointSeq(), pending.fuelMaterial(), pending.attempt() + 1));
                                return;
                            }
                            // Terminal failure: roll the reservation back (never leave APPLYING) and
                            // return the consumed fuel item on the main thread.
                            logger.warning("LOADER_REFUEL 適用に失敗しました (" + reason + "): " + pending.loaderId());
                            service.rollbackRefuelReservation(pending.loaderId(), pending.opId(), System.currentTimeMillis())
                                    .whenComplete(
                                            (rolledBack, rollbackEx) -> runOnMain(() -> {
                                                if (player != null && player.isOnline()) {
                                                    giveFuelBack(player, pending.fuelMaterial());
                                                    player.sendMessage("§c給油に失敗しました（燃料を返却しました）。");
                                                }
                                                refreshLoaderIndex(pending.loaderId());
                                            }));
                        });
    }

    /** Returns one consumed fuel unit to the player (main thread only). */
    private void giveFuelBack(Player player, String fuelMaterial) {
        if (player == null || fuelMaterial == null) {
            return;
        }
        try {
            ItemStack fuel = new ItemStack(Material.valueOf(fuelMaterial), 1);
            java.util.Map<Integer, ItemStack> leftover = player.getInventory().addItem(fuel);
            if (leftover != null && !leftover.isEmpty()) {
                player.getWorld().dropItemNaturally(player.getLocation(), fuel);
            }
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "給油失敗時の燃料返却に失敗しました", ex);
        }
    }

    private void drainRefuelRetries() {
        PendingRefuel pending;
        while ((pending = pendingRefuelRetries.poll()) != null) {
            final PendingRefuel current = pending;
            service.getLoader(current.loaderId()).whenComplete((row, ex) -> runOnMain(() -> {
                if (ex != null || row == null) {
                    logger.warning("保留中の給油リトライでローダー取得に失敗しました: " + current.loaderId());
                    service.rollbackRefuelReservation(current.loaderId(), current.opId(), System.currentTimeMillis());
                    return;
                }
                PendingRefuel refreshed = new PendingRefuel(
                        current.loaderId(), current.opId(), current.fuelMs(), current.actorUuid(),
                        row.status(), row.runtimeGen(), row.checkpointSeq(), current.fuelMaterial(), current.attempt());
                Player player = Bukkit.getPlayer(current.actorUuid());
                Block blockRef = null;
                if (player != null && player.isOnline()) {
                    blockRef = player.getWorld().getBlockAt(row.blockX(), row.blockY(), row.blockZ());
                }
                attemptRefuelApply(player, blockRef, refreshed);
            }));
        }
    }

    // ---- HIGHEST break entry (cancel-first -> 1 TX reservation -> removal -> save point 1) ----

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (event == null || event.getBlock() == null || event.getPlayer() == null) {
            return;
        }
        Player player = event.getPlayer();
        Block block = event.getBlock();
        World worldRef = block.getWorld();
        if (!gatesOpen(player, worldRef)) {
            return;
        }
        FuelChunkLoaderService.LoaderRow row = indexedLoaderAt(worldRef.getUID(), block.getX(), block.getY(), block.getZ());
        if (row == null || !FuelChunkLoaderService.isProtectedStatus(row.status())) {
            return;
        }
        FuelChunkLoaderService.BreakEntryDecision decision =
                FuelChunkLoaderService.evaluateBreakEntry(row, player.getUniqueId(), player.isOp(), false);
        if (!decision.cancelEvent()) {
            return;
        }
        // Entry cancellation: no vanilla drop, no physical change yet.
        event.setCancelled(true);
        if (!decision.allowed()) {
            player.sendMessage("§c" + breakDeniedMessage(decision.reason()));
            return;
        }
        String claimId = UUID.randomUUID().toString();
        long nowMs = System.currentTimeMillis();
        service.reserveBreak(
                row.loaderId(), player.getUniqueId(), player.isOp(), claimId, nowMs,
                safeMinY(worldRef), safeMaxY(worldRef))
                .whenComplete(
                        (reservation, ex) -> {
                            if (ex != null || reservation == null || !reservation.reserved()) {
                                runOnMain(() -> {
                                    if (player.isOnline()) {
                                        player.sendMessage("§c撤去予約に失敗しました" + (reservation == null ? "" : ": " + reservation.reason()));
                                    }
                                });
                                return;
                            }
                            runOnMain(() -> applyBreak(player, block, reservation, claimId));
                        });
    }

    private static String breakDeniedMessage(String reason) {
        return switch (reason) {
            case "REVIEW_REQUIRED" -> "このチャンクローダーは隔離中のため撤去できません。";
            case "OP_IN_FLIGHT" -> "処理中の操作があるため撤去できません。";
            case "PROTECTION_NON_OWNER" -> "このチャンクローダーは保護されています。";
            default -> "このチャンクローダーは撤去できません。";
        };
    }

    private void applyBreak(Player player, Block block, FuelChunkLoaderService.BreakReservation reservation, String claimId) {
        String loaderId = reservation.loaderId();
        boolean recheck = !shuttingDown.getAsBoolean()
                && intakeOpen.getAsBoolean()
                && player.isOnline()
                && block.getType() == Material.LODESTONE
                && chunkPdcMatches(block, loaderId);
        if (!recheck) {
            service.rollbackBreakBeforeApply(loaderId, reservation.opId(), claimId, System.currentTimeMillis());
            refreshLoaderIndex(loaderId);
            if (player.isOnline()) {
                player.sendMessage("§c撤去条件が変化したため中止しました。");
            }
            return;
        }
        service.markApplyStarted(loaderId, reservation.opId());
        service.retireTicket(loaderId, world).whenComplete((dropped, ex) -> runOnMain(() -> {
            if (shuttingDown.getAsBoolean() || !intakeOpen.getAsBoolean() || !player.isOnline()
                    || block.getType() != Material.LODESTONE) {
                logger.warning("撤去の現物除去前に状態が変化しました（予約は Stage A で隔離されます）: " + loaderId);
                return;
            }
            block.setType(Material.AIR, false);
            boolean cleared = clearChunkPdc(block);
            if (!cleared || block.getType() != Material.AIR) {
                logger.severe("撤去後のチャンク PDC 除去を確認できませんでした（保存点1未書込・Stage A隔離）: " + loaderId);
                return;
            }
            long gameTime = safeGameTime(block.getWorld());
            service.applyBreakSavePoint1(
                            loaderId,
                            reservation.opId(),
                            claimId,
                            reservation.expectedStatus(),
                            reservation.expectedRuntimeGen(),
                            reservation.expectedCheckpointSeq(),
                            gameTime,
                            System.currentTimeMillis())
                    .whenComplete(
                            (applied, applyEx) -> {
                                if (applyEx == null && Boolean.TRUE.equals(applied)) {
                                    refreshLoaderIndex(loaderId);
                                    runOnMain(() -> {
                                        if (player.isOnline()) {
                                            player.sendMessage("§a撤去を記録しました（残燃料は消滅します）。次のサーバー再起動後に /chunkloader claim でチャンクローダー本体（無燃料）を受け取れます。");
                                        }
                                    });
                                } else {
                                    logger.warning("LOADER_BREAK 保存点1の書込に失敗しました: " + loaderId);
                                }
                            });
        }));
    }

    // ---- periodic pumps (commander schedules these) ----

    /** Drains at most 4 paused loaders per call (ticket-free async → main re-check → 0↔1 ticket). */
    public CompletableFuture<List<FuelChunkLoaderService.ActivationOutcome>> tickResumePump() {
        return tickResumePump(System.currentTimeMillis());
    }

    public CompletableFuture<List<FuelChunkLoaderService.ActivationOutcome>> tickResumePump(long nowMs) {
        if (!featureEnabled() || !intakeOpen.getAsBoolean() || shuttingDown.getAsBoolean()) {
            return CompletableFuture.completedFuture(List.of());
        }
        if (onlineCount() <= 0) {
            // Nobody online: resume stays closed, but final-exit pause retries keep draining
            // (next-tick/periodic retry until the pause lands or a player returns).
            return drainPendingPauseRetries(nowMs).thenApply(ignored -> List.<FuelChunkLoaderService.ActivationOutcome>of());
        }
        // A player is back: any queued final-exit pause is cancelled, loaders stay ACTIVE.
        cancelPendingPauseRetries();
        return service.processResumeQueueTick(world, nowMs)
                .whenComplete((outcomes, ex) -> {
                    if (outcomes != null) {
                        for (FuelChunkLoaderService.ActivationOutcome outcome : outcomes) {
                            if (outcome != null && outcome.loaderId() != null) {
                                refreshLoaderIndex(outcome.loaderId());
                            }
                        }
                    }
                });
    }

    /**
     * Enqueues every paused loader from the DB (owner login / Stage B opening trigger) — never
     * from the in-memory index, which is empty for {@code PAUSED_SHUTDOWN} rows after a restart.
     * Each DB row is also primed into the synchronous protection index.
     */
    /**
     * Stage B protection-index priming (separate from {@link #enqueueAllPausedLoaders()}):
     * indexes <b>every</b> non-{@code REMOVED} loader row from the DB — including
     * {@code OUT_OF_FUEL} and {@code REVIEW_REQUIRED} rows that resume logic never touches —
     * so the own QoL SPI must not become ready (or answer {@code PROVEN_UNOWNED}) while any
     * protected loader coordinate is still missing from the synchronous index. The returned
     * future completes only after every row has been indexed.
     */
    public CompletableFuture<Void> primeAllNonRemovedLoaders() {
        return service.listNonRemovedLoaders()
                .thenAccept(
                        rows -> {
                            for (FuelChunkLoaderService.LoaderRow row : rows) {
                                if (row != null && FuelChunkLoaderService.isProtectedStatus(row.status())) {
                                    indexLoader(row);
                                }
                            }
                        });
    }

    public CompletableFuture<Void> enqueueAllPausedLoaders() {
        return service.listPausedLoaders()
                .thenCompose(
                        rows -> {
                            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                            for (FuelChunkLoaderService.LoaderRow row : rows) {
                                indexLoader(row);
                                chain = chain.thenCompose(
                                        ignored -> service.enqueueResume(row.loaderId()).thenApply(v -> null));
                            }
                            return chain;
                        });
    }

    // ---- online-count lifecycle (0↔1 transitions) ----

    /** True when a join event is the 0→1 transition (joiner included in the online count). */
    static boolean isFirstPlayerJoin(int onlineCountIncludingJoiner) {
        return onlineCountIncludingJoiner <= 1;
    }

    /** True when a quit event leaves nobody online (quitter still counted at event time). */
    static boolean isLastPlayerQuit(int onlineCountIncludingQuitter) {
        return onlineCountIncludingQuitter <= 1;
    }

    /** Remaining fuel after deducting elapsed wall time since the last checkpoint (never below 0). */
    static long computeRemainingAfterElapsed(long remainingMs, Long lastCheckpointMs, long nowMs) {
        if (lastCheckpointMs == null) {
            return Math.max(0L, remainingMs);
        }
        long elapsed = Math.max(0L, nowMs - lastCheckpointMs.longValue());
        return Math.max(0L, remainingMs - elapsed);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (!featureEnabled() || event == null || event.getPlayer() == null) {
            return;
        }
        if (isFirstPlayerJoin(onlineCount())) {
            // Someone is back: loaders whose final-exit pause is still retrying stay ACTIVE
            // with their tickets, so the pending pause retries are cancelled (not applied).
            cancelPendingPauseRetries();
            enqueueAllPausedLoaders();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (!featureEnabled() || event == null || event.getPlayer() == null) {
            return;
        }
        if (isLastPlayerQuit(onlineCount())) {
            pauseAllRunningLoadersOnEmpty(System.currentTimeMillis());
        }
    }

    /**
     * Last-player-exit pause: every running loader (DB-wide) is paused with
     * {@code runtime_gen++} (invalidating in-flight activations), its plugin ticket is released
     * on the main thread, and it lands in {@code PAUSED_EMPTY} (or OUT_OF_FUEL at zero fuel).
     *
     * <p>The ticket is retired only when the pause is durable ({@code paused.applied()}) or the
     * DB row is confirmed non-running. A {@code DB_OP_IN_FLIGHT} / CAS loss keeps the ticket and
     * queues a {@link PendingPauseRetry} instead (Re-Patrol 3 P1-2 / Re-Patrol 4 P1-3).
     */
    public CompletableFuture<Void> pauseAllRunningLoadersOnEmpty(long nowMs) {
        return service.listRunningLoaders()
                .thenCompose(
                        rows -> {
                            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                            for (FuelChunkLoaderService.LoaderRow row : rows) {
                                long remaining = computeRemainingAfterElapsed(
                                        row.remainingMs(), lastCheckpointMsByLoader.get(row.loaderId()), nowMs);
                                chain = chain.thenCompose(
                                        ignored -> attemptPauseOnEmpty(row.loaderId(), remaining, nowMs));
                            }
                            return chain;
                        });
    }

    /** True when a DB status proves the loader no longer needs a live ticket (not ACTIVE/ACTIVATING). */
    static boolean isPauseRetireEligibleStatus(String status) {
        return status != null && !"ACTIVE".equals(status) && !"ACTIVATING".equals(status);
    }

    private CompletableFuture<Void> attemptPauseOnEmpty(String loaderId, long remainingMs, long nowMs) {
        return service.pauseLoader(
                        loaderId, FuelChunkLoaderService.PauseCause.EMPTY_EXIT, remainingMs, nowMs)
                .thenCompose(
                        paused -> {
                            if (paused != null && paused.applied()) {
                                return retireTicketAfterPause(loaderId);
                            }
                            if (paused != null && isPauseRetireEligibleStatus(paused.newStatus())) {
                                // NOT_RUNNING: the DB row is already PAUSED_*/OUT_OF_FUEL/REMOVED etc.
                                return retireTicketAfterPause(loaderId);
                            }
                            if (paused != null && "NOT_FOUND".equals(paused.reason())) {
                                return confirmGoneOrPausedThenRetire(loaderId, remainingMs, nowMs);
                            }
                            // DB_OP_IN_FLIGHT / CAS-style loss: keep the ticket, retry later.
                            queuePendingPauseRetry(loaderId, remainingMs, nowMs);
                            return CompletableFuture.completedFuture(null);
                        })
                .whenComplete(
                        (done, ex) -> {
                            if (ex != null) {
                                logger.warning("最終退室 pause に失敗したため再試行キューへ積みます: " + loaderId + " (" + ex.getMessage() + ")");
                                queuePendingPauseRetry(loaderId, remainingMs, nowMs);
                            }
                        })
                .handle((done, ex) -> null);
    }

    private CompletableFuture<Void> confirmGoneOrPausedThenRetire(String loaderId, long remainingMs, long nowMs) {
        return service.getLoader(loaderId)
                .thenCompose(
                        row -> {
                            if (row == null || isPauseRetireEligibleStatus(row.status())) {
                                return retireTicketAfterPause(loaderId);
                            }
                            queuePendingPauseRetry(loaderId, remainingMs, nowMs);
                            return CompletableFuture.completedFuture(null);
                        })
                .whenComplete(
                        (done, ex) -> {
                            if (ex != null) {
                                queuePendingPauseRetry(loaderId, remainingMs, nowMs);
                            }
                        })
                .handle((done, ex) -> null);
    }

    private CompletableFuture<Void> retireTicketAfterPause(String loaderId) {
        lastCheckpointMsByLoader.remove(loaderId);
        return service.retireTicket(loaderId, world)
                .thenApply(dropped -> (Void) null)
                .whenComplete(
                        (done, ex) -> {
                            if (ex == null) {
                                refreshLoaderIndex(loaderId);
                            }
                        });
    }

    private void queuePendingPauseRetry(String loaderId, long remainingMs, long nowMs) {
        pendingPauseRetryByLoader.put(
                loaderId, new PendingPauseRetry(loaderId, remainingMs, nowMs + PAUSE_RETRY_BACKOFF_MS));
    }

    /** Drops every pending final-exit pause retry (player returned: loaders stay ACTIVE). */
    public void cancelPendingPauseRetries() {
        pendingPauseRetryByLoader.clear();
    }

    public boolean hasPendingPauseRetry(String loaderId) {
        return loaderId != null && pendingPauseRetryByLoader.containsKey(loaderId);
    }

    public int pendingPauseRetryCount() {
        return pendingPauseRetryByLoader.size();
    }

    /**
     * Retries queued final-exit pauses while nobody is online. Called from the periodic pumps
     * ({@link #tickResumePump} every tick and {@link #tickFuelAndCheckpoint()} every 20 ticks);
     * each retry is throttled by {@link #PAUSE_RETRY_BACKOFF_MS}. When a player is online again
     * the queue is cancelled instead of applied.
     */
    public CompletableFuture<Void> drainPendingPauseRetries() {
        return drainPendingPauseRetries(System.currentTimeMillis());
    }

    public CompletableFuture<Void> drainPendingPauseRetries(long nowMs) {
        if (!featureEnabled()) {
            pendingPauseRetryByLoader.clear();
            return CompletableFuture.completedFuture(null);
        }
        if (onlineCount() > 0) {
            pendingPauseRetryByLoader.clear();
            return CompletableFuture.completedFuture(null);
        }
        List<PendingPauseRetry> due = new ArrayList<>();
        for (PendingPauseRetry pending : pendingPauseRetryByLoader.values()) {
            if (pending.nextAttemptMs() <= nowMs) {
                due.add(pending);
            }
        }
        if (due.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (PendingPauseRetry pending : due) {
            // Remove first: attemptPauseOnEmpty re-queues on failure with a fresh backoff.
            pendingPauseRetryByLoader.remove(pending.loaderId(), pending);
            chain = chain.thenCompose(
                    ignored -> attemptPauseOnEmpty(pending.loaderId(), pending.remainingMs(), nowMs));
        }
        return chain;
    }

    /** 30s checkpoint pump (CAS-serialised inside the service) + RESERVED TTL sweep + refuel retries. */
    public CompletableFuture<Void> tickFuelAndCheckpoint() {
        return tickFuelAndCheckpoint(System.currentTimeMillis());
    }

    public CompletableFuture<Void> tickFuelAndCheckpoint(long nowMs) {
        if (!featureEnabled() || !intakeOpen.getAsBoolean() || shuttingDown.getAsBoolean()) {
            return CompletableFuture.completedFuture(null);
        }
        drainRefuelRetries();
        return drainPendingPauseRetries(nowMs)
                .thenCompose(ignoredPause -> service.sweepExpiredReserved(nowMs, world)
                .whenComplete(
                        (sweep, sweepEx) -> {
                            if (sweep != null) {
                                for (String id : sweep.releasedLoaderIds()) {
                                    removeLoader(id);
                                }
                                for (String id : sweep.quarantinedLoaderIds()) {
                                    refreshLoaderIndex(id);
                                }
                            }
                        })
                .thenCompose(
                        ignored -> {
                            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                            boolean checkpointGateOpen = onlineCount() > 0;
                            for (FuelChunkLoaderService.LoaderRow row : new ArrayList<>(byBlock.values())) {
                                if (!"ACTIVE".equals(row.status())) {
                                    continue;
                                }
                                if (!checkpointGateOpen) {
                                    // Nobody online: fuel must not burn. Re-base the checkpoint clock
                                    // so the empty interval is never deducted later.
                                    lastCheckpointMsByLoader.put(row.loaderId(), nowMs);
                                    continue;
                                }
                                long last = lastCheckpointMsByLoader.getOrDefault(row.loaderId(), nowMs);
                                if (!FuelChunkLoaderService.isCheckpointDue(last, nowMs)) {
                                    continue;
                                }
                                long elapsed = Math.max(0L, nowMs - last);
                                chain = chain.thenCompose(
                                        v -> service.checkpoint(row.loaderId(), elapsed, row.runtimeGen(), row.checkpointSeq(), nowMs)
                                                .whenComplete((result, ex) -> {
                                                    if (result != null && result.applied()) {
                                                        lastCheckpointMsByLoader.put(row.loaderId(), nowMs);
                                                        if ("OUT_OF_FUEL".equals(result.newStatus())) {
                                                            service.retireTicket(row.loaderId(), world);
                                                        }
                                                    } else if (result != null && "CAS_MISMATCH".equals(result.reason())) {
                                                        lastCheckpointMsByLoader.put(row.loaderId(), nowMs);
                                                    }
                                                    refreshLoaderIndex(row.loaderId());
                                                })
                                                .thenApply(r -> null));
                            }
                            return chain;
                        }))
                .thenApply(ignored -> (Void) null);
    }

    // ---- physical helpers ----

    private boolean stampChunkPdc(Block block, String loaderId, String pos) {
        Chunk chunk = loadedChunk(block);
        if (chunk == null) {
            return false;
        }
        try {
            var pdc = chunk.getPersistentDataContainer();
            pdc.set(LOADER_ID_KEY, PersistentDataType.STRING, loaderId);
            pdc.set(LOADER_POS_KEY, PersistentDataType.STRING, pos);
            Object id = pdc.get(LOADER_ID_KEY, PersistentDataType.STRING);
            Object storedPos = pdc.get(LOADER_POS_KEY, PersistentDataType.STRING);
            return loaderId.equals(id) && pos.equals(storedPos);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "チャンク PDC の刻印に失敗しました", ex);
            return false;
        }
    }

    private boolean clearChunkPdc(Block block) {
        Chunk chunk = loadedChunk(block);
        if (chunk == null) {
            return false;
        }
        try {
            var pdc = chunk.getPersistentDataContainer();
            pdc.remove(LOADER_ID_KEY);
            pdc.remove(LOADER_POS_KEY);
            return !pdc.has(LOADER_ID_KEY) && !pdc.has(LOADER_POS_KEY);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "チャンク PDC の除去に失敗しました", ex);
            return false;
        }
    }

    private boolean chunkPdcMatches(Block block, String loaderId) {
        Chunk chunk = loadedChunk(block);
        if (chunk == null) {
            return false;
        }
        try {
            var pdc = chunk.getPersistentDataContainer();
            Object id = pdc.get(LOADER_ID_KEY, PersistentDataType.STRING);
            Object pos = pdc.get(LOADER_POS_KEY, PersistentDataType.STRING);
            String expectedPos = FuelChunkLoaderService.formatPos(block.getX(), block.getY(), block.getZ());
            return loaderId.equals(id) && expectedPos.equals(pos);
        } catch (Throwable ex) {
            return false;
        }
    }

    private Chunk loadedChunk(Block block) {
        try {
            World worldRef = block.getWorld();
            int cx = FuelChunkLoaderService.chunkCoord(block.getX());
            int cz = FuelChunkLoaderService.chunkCoord(block.getZ());
            if (!worldRef.isChunkLoaded(cx, cz)) {
                return null;
            }
            return worldRef.getChunkAt(cx, cz);
        } catch (Throwable ex) {
            return null;
        }
    }

    private void stampPlayerOp(Player player, String opId) {
        try {
            var pdc = player.getPersistentDataContainer();
            pdc.set(QOL_OP_ID_KEY, PersistentDataType.STRING, opId);
            pdc.set(QOL_OP_GEN_KEY, PersistentDataType.LONG, LOADER_OP_GEN);
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "プレイヤー操作印の刻印に失敗しました (.dat 検証は失敗扱いになります)", ex);
        }
    }

    private boolean verifyDatStamp(Player player, String opId) {
        if (datVerifier == null || player == null) {
            return false;
        }
        try {
            byte[] snapshot = datVerifier.saveAndReadSnapshot(player);
            PlayerDatVerifier.Verification verification = datVerifier.verify(snapshot);
            return verification.ok() && datVerifier.verifyQolOpStamp(verification, opId, LOADER_OP_GEN);
        } catch (Exception ex) {
            logger.log(Level.WARNING, "プレイヤー .dat の採取/検証に失敗しました", ex);
            return false;
        }
    }

    private static void consumeMainHand(Player player, int amount) {
        PlayerInventory inventory = player.getInventory();
        ItemStack held = inventory.getItemInMainHand();
        if (held == null || held.isEmpty()) {
            return;
        }
        if (held.getAmount() <= amount) {
            inventory.setItemInMainHand(null);
        } else {
            ItemStack shrunk = held.clone();
            shrunk.setAmount(held.getAmount() - amount);
            inventory.setItemInMainHand(shrunk);
        }
    }

    private long safeGameTime(World worldRef) {
        try {
            return world.gameTime(worldRef.getUID());
        } catch (Throwable ex) {
            return 0L;
        }
    }

    private void runOnMain(Runnable task) {
        mainThreadExecutor.execute(task);
    }

    private static Integer safeMinY(World worldRef) {
        try {
            return worldRef.getMinHeight();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static Integer safeMaxY(World worldRef) {
        try {
            return worldRef.getMaxHeight();
        } catch (Throwable ex) {
            return null;
        }
    }

    private static String worldFolderRelpath(World worldRef) {
        try {
            var container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
            var folder = worldRef.getWorldFolder().toPath().toAbsolutePath().normalize();
            if (folder.startsWith(container)) {
                return container.relativize(folder).toString().replace('\\', '/');
            }
        } catch (Throwable ignored) {
            // fall through to the world name
        }
        return worldRef.getName();
    }

    /** Snapshot of every indexed loader row (shutdown convergence / ticket release). Never null. */
    public List<FuelChunkLoaderService.LoaderRow> indexedLoaders() {
        return List.copyOf(byBlock.values());
    }

    /** Snapshot of last-checkpoint wall times per loader id (shutdown remaining-fuel deduction). Never null. */
    public Map<String, Long> lastCheckpointMsByLoaderSnapshot() {
        return Map.copyOf(lastCheckpointMsByLoader);
    }

    /** Visible for tests/diagnostics: indexed loader ids (never null). */
    public Set<String> indexedLoaderIds() {
        Set<String> ids = ConcurrentHashMap.newKeySet();
        for (FuelChunkLoaderService.LoaderRow row : byBlock.values()) {
            ids.add(row.loaderId());
        }
        return Set.copyOf(ids);
    }
}

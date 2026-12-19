package dev.fugu.blocks.plugin;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.blocks.anchor.AnchorInventorySource;
import dev.fugu.blocks.anchor.AnchorPublishGate;
import dev.fugu.blocks.anchor.DelegatingExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.GatewayDiskFileProbe;
import dev.fugu.blocks.anchor.InitialEmptyEligibility;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.db.SqliteReadOnlyOpener;
import dev.fugu.blocks.client.BlockTextureTokenService;
import dev.fugu.blocks.client.GatewayTextureClient;
import dev.fugu.blocks.client.JdkHttpTransportPort;
import dev.fugu.blocks.client.WorkerLoopbackClient;
import dev.fugu.blocks.command.FuguBlocksCommand;
import dev.fugu.blocks.compat.CoexistenceGate;
import dev.fugu.blocks.compat.CoreCurrencyConfigGate;
import dev.fugu.blocks.compat.OptionalPluginClassifier;
import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.compat.OptionalPluginProbeFacts;
import dev.fugu.blocks.compat.VaultEconomyGate;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.model.GatewayDiskProbeState;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.PlayerDatProbeState;
import dev.fugu.blocks.model.StartupClassificationReport;
import dev.fugu.blocks.net.BlocksTokenGrantDispatcher;
import dev.fugu.blocks.net.BlocksWireRouter;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.order.BlockLogicalDeleteService;
import dev.fugu.blocks.order.DraftLifecycleService;
import dev.fugu.blocks.order.OrderQuoteService;
import dev.fugu.blocks.order.OrderRejectedException;
import dev.fugu.blocks.sync.ChunkSyncManager;
import dev.fugu.blocks.verify.StartupGateChain;
import dev.fugu.blocks.verify.UpstreamDrainAttestationVerifier;
import dev.fugu.blocks.vm.BlockScriptPolicyValidator;
import dev.fugu.blocks.vm.BlockScriptVm;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator;
import dev.fugu.blocks.vm.VmWorldPort;
import dev.fugu.blocks.world.ConfirmedWorldInventory;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.blocks.world.WorldProtectionListenerSupport;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.blocks.BlockOrderKind;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.BlockWireChannel;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.CoreLocalState;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;
import java.util.Locale;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * FuguBlocks Paper entry point ({@code plugin.yml} {@code main}). {@link #onEnable()}
 * runs the strict config load and the rank 1..7 gate chain through
 * {@link FuguBlocksRuntime}; on the first failure the plugin disables itself
 * with zero durable writes and registers nothing. Only on {@code NORMAL_START}
 * does it open the writer DB, publish the immutable snapshot, and register
 * listeners, the five wire channels, commands, and {@code CustomBlockService}
 * (only -Ethe map query SPI stays unregistered in Wave 2). {@link #onDisable()}
 * drains through the single execution gate and closes the DB.
 */
public final class FuguBlocksPlugin extends JavaPlugin implements PluginMessageListener {

    private volatile FuguBlocksRuntime runtime;
    private volatile BlocksDatabase database;
    private volatile BlocksWireRouter router;
    private volatile DbStudioActionPort studioPort;
    private volatile PaperBlockEventAdapter eventAdapter;
    private volatile boolean serviceRegistered;
    private volatile ExecutorService writerExecutor;
    private volatile DbStudioActionPort.WalAnchorPublisher anchorPublisher;
    private volatile PhysicalBlockAuthority physicalAuthority;
    private volatile OnBreakScriptCoordinator breakCoordinator;
    private volatile BlockScriptVm blockScriptVm;
    private volatile ConfirmedWorldInventory confirmedInventory;
    /**
     * Chunk keys this plugin has registered into the shared
     * {@code ChunkSyncManager} (N-4). The manager exposes no key enumeration,
     * so the plugin tracks its registrations here to detect chunks whose
     * custom blocks were all deleted and issue the empty change for them.
     */
    private final Set<dev.fugu.blocks.sync.ChunkKey> sharedChunkKeys =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * World UUID -> folder cache (Round 3): populated on the main thread in
     * {@link #onEnable()} (and on cache miss only via the main-thread
     * resolver), so writer-thread callers such as the pulse bridge never
     * call Bukkit API off-thread.
     */
    private final ConcurrentHashMap<String, Path> worldFoldersByUuid = new ConcurrentHashMap<>();
    /** Primary (first loaded) world folder, cached on the main thread alongside {@link #worldFoldersByUuid}. */
    private volatile Path primaryWorldFolderCache;
    private final AtomicLong commandSequence = new AtomicLong(0L);
    /** Per-instance run tag (Round 7): command tags stay unique across restarts. */
    private final String runTag = UUID.randomUUID().toString().replace("-", "").substring(0, 24);

    /** Dispatches a reply/send back onto the Paper main thread (runs inline when already primary). */
    private void runOnMain(Runnable task) {
        boolean primary;
        try {
            primary = Bukkit.isPrimaryThread();
        } catch (Throwable ex) {
            primary = true;
        }
        if (primary) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(this, task);
        } catch (RuntimeException ex) {
            getLogger().warning("[FuguBlocks] main-thread marshal rejected: " + ex.getMessage());
        }
    }

    private final Consumer<Runnable> mainDispatcher = this::runOnMain;

    private final PaperClaimPort.MainThreadDispatcher claimMainDispatcher = this::runOnMain;

    /**
     * Runs a Bukkit-touching call on the main thread and awaits its result
     * (inline when already primary). Used by the N-3 pulse bridge whose
     * caller runs off-main: the caller waits, the main thread never does.
     */
    private <T> T callOnMain(Supplier<T> call) {
        boolean primary;
        try {
            primary = Bukkit.isPrimaryThread();
        } catch (Throwable ex) {
            primary = true;
        }
        if (primary) {
            return call.get();
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        mainDispatcher.accept(() -> {
            try {
                value.set(call.get());
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                done.countDown();
            }
        });
        boolean completed;
        try {
            completed = done.await(15L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("main-thread segment interrupted", ex);
        }
        if (!completed) {
            throw new IllegalStateException("main-thread segment timed out");
        }
        Throwable error = failure.get();
        if (error instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (error != null) {
            throw new IllegalStateException("main-thread segment failed", error);
        }
        return value.get();
    }

    /**
     * Registers every currently loaded world folder. Main thread only:
     * invoked from {@link #onEnable()} and from the main-thread resolver
     * behind {@link #cachedWorldFolder(String)}.
     */
    private void registerLoadedWorldFolders() {
        try {
            var worlds = getServer().getWorlds();
            boolean first = true;
            for (var world : worlds) {
                Path folder = world.getWorldFolder().toPath();
                worldFoldersByUuid.put(world.getUID().toString(), folder);
                if (first) {
                    primaryWorldFolderCache = folder;
                    first = false;
                }
            }
        } catch (RuntimeException ex) {
            // Server/worlds unavailable here: the cache stays as-is and the
            // main-thread resolver retries on the next cache miss.
        }
    }

    /**
     * Main-thread-only world-folder resolution behind the cache: the sole
     * place besides {@link #onEnable()} registration that touches Bukkit
     * world lookup, reached exclusively through {@code callOnMain}.
     */
    private Path resolveWorldFolderOnMain(String worldUuid) {
        try {
            var world = Bukkit.getWorld(UUID.fromString(worldUuid));
            if (world == null) {
                return null;
            }
            Path folder = world.getWorldFolder().toPath();
            worldFoldersByUuid.put(worldUuid, folder);
            return folder;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Writer-thread-safe world folder lookup (Round 3): cache hit returns
     * immediately with no Bukkit call; only a cache miss marshals to the
     * main thread via {@link #callOnMain} and caches the resolved folder.
     * Unknown/unloadable worlds keep the previous {@code null} contract.
     */
    private Path cachedWorldFolder(String worldUuid) {
        if (worldUuid == null) {
            return null;
        }
        Path cached = worldFoldersByUuid.get(worldUuid);
        if (cached != null) {
            return cached;
        }
        try {
            return callOnMain(() -> resolveWorldFolderOnMain(worldUuid));
        } catch (RuntimeException ex) {
            return worldFoldersByUuid.get(worldUuid);
        }
    }

    /**
     * Stamps the chunk-PDC split mirror for one pulse apply (N-3 peer
     * contract): {@code fugu_blocks:chunk_gen} = {@code mirrorGen} plus a
     * palette index naming {@code intentId}. Any existing palette payload
     * (and its content version) is preserved verbatim - a pulse changes the
     * live vanilla block, not the custom-cell palette - so a decodable
     * prior mirror only advances generation/intent. An absent or undecodable
     * prior mirror is replaced by the canonical empty form.
     */
    static void stampPulseChunkMirror(org.bukkit.Chunk chunk, String worldUuid, String worldKey,
            long mirrorGen, String intentId) {
        var pdc = chunk.getPersistentDataContainer();
        var genKey = org.bukkit.NamespacedKey.fromString(
                dev.fugu.blocks.codec.ChunkPdcCodec.KEY_CHUNK_GEN);
        var indexKey = org.bukkit.NamespacedKey.fromString(
                dev.fugu.blocks.codec.ChunkPdcCodec.KEY_PALETTE_V1);
        Objects.requireNonNull(genKey, "chunk_gen key");
        Objects.requireNonNull(indexKey, "chunk_palette_v1 key");
        byte[] payload = new byte[0];
        int cellCount = 0;
        long contentVersion = 0L;
        try {
            Long existingGen = pdc.get(genKey, org.bukkit.persistence.PersistentDataType.LONG);
            String existingIndex = pdc.get(indexKey, org.bukkit.persistence.PersistentDataType.STRING);
            if (existingGen != null && existingIndex != null) {
                List<byte[]> parts = new ArrayList<>();
                for (int i = 0; i < dev.fugu.blocks.codec.ChunkPdcCodec.MAX_PARTS; i++) {
                    var partKey = org.bukkit.NamespacedKey.fromString(
                            dev.fugu.blocks.codec.ChunkPdcCodec.partKey(i));
                    byte[] part = partKey == null ? null
                            : pdc.get(partKey, org.bukkit.persistence.PersistentDataType.BYTE_ARRAY);
                    if (part == null) {
                        break;
                    }
                    parts.add(part);
                }
                var decoded = dev.fugu.blocks.codec.ChunkPdcCodec.decode(
                        existingGen, existingIndex, parts);
                payload = decoded.payload();
                cellCount = decoded.index().cellCount();
                contentVersion = decoded.index().contentVersion();
            }
        } catch (RuntimeException ex) {
            // Undecodable prior mirror: fall through to the canonical empty form.
            payload = new byte[0];
            cellCount = 0;
            contentVersion = 0L;
        }
        var encoded = cellCount == 0
                ? dev.fugu.blocks.codec.ChunkPdcCodec.encodeEmpty(
                        worldUuid, worldKey, chunk.getX(), chunk.getZ(), mirrorGen, contentVersion, intentId)
                : dev.fugu.blocks.codec.ChunkPdcCodec.encode(
                        worldUuid, worldKey, chunk.getX(), chunk.getZ(), mirrorGen, contentVersion,
                        intentId, null, null, cellCount, payload);
        pdc.set(genKey, org.bukkit.persistence.PersistentDataType.LONG, mirrorGen);
        pdc.set(indexKey, org.bukkit.persistence.PersistentDataType.STRING, encoded.indexJson());
        for (int i = 0; i < dev.fugu.blocks.codec.ChunkPdcCodec.MAX_PARTS; i++) {
            var partKey = org.bukkit.NamespacedKey.fromString(
                    dev.fugu.blocks.codec.ChunkPdcCodec.partKey(i));
            if (partKey == null) {
                continue;
            }
            if (i < encoded.parts().size()) {
                pdc.set(partKey, org.bukkit.persistence.PersistentDataType.BYTE_ARRAY,
                        encoded.parts().get(i));
            } else if (pdc.has(partKey, org.bukkit.persistence.PersistentDataType.BYTE_ARRAY)) {
                pdc.remove(partKey);
            }
        }
    }

    private final BlocksWireRouter.OutboundSink paperSink = new BlocksWireRouter.OutboundSink() {
        @Override
        public void send(String playerUuid, BlockWireChannel channel, byte[] frame) {
            // Called from the writer lane: marshal the Bukkit send to main (non-blocking).
            runOnMain(() -> {
                Player player = Bukkit.getPlayer(UUID.fromString(playerUuid));
                if (player != null && player.isOnline()) {
                    player.sendPluginMessage(FuguBlocksPlugin.this, channel.channelId(), frame);
                }
            });
        }

        @Override
        public void chat(String playerUuid, String message) {
            runOnMain(() -> {
                Player player = Bukkit.getPlayer(UUID.fromString(playerUuid));
                if (player != null && player.isOnline()) {
                    player.sendMessage(message);
                }
            });
        }
    };

    /** Single writer lane (P1-3): SQLite, SINK waits and Gateway/Worker network calls never run on main. */
    static ExecutorService newWriterExecutor() {
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "fugu-blocks-sqlite-writer");
            thread.setDaemon(true);
            return thread;
        };
        return new java.util.concurrent.ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(4096), factory);
    }

    private ExecutorService writerExecutor() {
        ExecutorService executor = writerExecutor;
        if (executor == null) {
            synchronized (this) {
                executor = writerExecutor;
                if (executor == null) {
                    executor = newWriterExecutor();
                    writerExecutor = executor;
                }
            }
        }
        return executor;
    }

    /** Submits to the writer lane; returns false (fail-closed for the caller) when the queue is saturated/gone. */
    boolean submitWriter(Runnable task) {
        ExecutorService executor = writerExecutor;
        if (executor == null || executor.isShutdown()) {
            return false;
        }
        try {
            executor.execute(task);
            return true;
        } catch (RejectedExecutionException ex) {
            getLogger().warning("[FuguBlocks] writer queue saturated, task refused: " + ex.getMessage());
            return false;
        }
    }

    /**
     * Round 5 P3: pulse-expiry restore submission with bounded retry. A
     * {@code false} from {@link #submitWriter(Runnable)} (writer queue
     * saturated) must never silently drop the restore: warn, and while the
     * gate is OPEN retry after 5 ticks up to 10 retries; on exhaustion HALT
     * fail-closed ({@code pulse-expiry-writer-saturated}) instead of losing
     * the restore.
     */
    private void schedulePulseRestoreWithRetry(Runnable restoreTask, long delayTicks, int attempt) {
        Objects.requireNonNull(restoreTask, "restoreTask");
        getServer().getScheduler().runTaskLater(this, () -> {
            if (submitWriter(restoreTask)) {
                return;
            }
            getLogger().warning("[FuguBlocks] pulse expiry restore writer saturated attempt=" + attempt
                    + " (retrying fail-closed bound)");
            FuguBlocksRuntime current = runtime;
            if (current != null && current.gateState() == GateState.OPEN && attempt < 10) {
                schedulePulseRestoreWithRetry(restoreTask, 5L, attempt + 1);
                return;
            }
            getLogger().severe("[FuguBlocks] pulse expiry restore dropped after "
                    + "pulse-expiry-writer-saturated retries exhausted attempt=" + attempt
                    + " (fail-closed HALT)");
            if (current != null) {
                current.halt("pulse-expiry-writer-saturated");
            }
        }, Math.max(1L, delayTicks));
    }

    /**
     * Platform directory syncer for the external WAL (P1-4): strict OS dir
     * fsync everywhere, except Windows NTFS where {@code FileChannel.open(dir)}
     * is refused by the OS -Ethere the file fsyncs + atomic rename are the
     * strongest available primitive and directory sync is skipped (logged once
     * by the caller-supplied sink through the returned syncer state).
     */
    static ExternalWalStore.DirectorySyncer platformDirectorySyncer(Consumer<String> logOnce) {
        ExternalWalStore.DirectorySyncer os = ExternalWalStore.osDirectorySyncer();
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        java.util.concurrent.atomic.AtomicBoolean warned = new java.util.concurrent.atomic.AtomicBoolean();
        return directory -> {
            try {
                os.sync(directory);
            } catch (IOException ex) {
                if (!windows) {
                    throw ex;
                }
                if (warned.compareAndSet(false, true) && logOnce != null) {
                    logOnce.accept("Windows directory fsync unavailable (" + ex.getMessage()
                            + "); file fsync + atomic rename carry durability on this platform");
                }
            }
        };
    }

    /** Expected-identity classifier factory (P2-7 part 2): seq-1 identity mismatch halts. */
    static StartupClassifier startupClassifier(ExternalWalStore walStore, FuguBlocksConfig config) {
        return new StartupClassifier(walStore, config.deploymentId(), config.controlEpoch());
    }

    /** Loads the confirmed physical inventory from a proved snapshot (P1-2 startup state). */
    static ConfirmedWorldInventory loadConfirmedInventory(
            ImmutableCustomBlockService.Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        Set<ConfirmedWorldInventory.ConfirmedCell> cells = new HashSet<>();
        for (var entry : snapshot.placedByCell().values()) {
            var placed = entry.snapshot();
            cells.add(ConfirmedWorldInventory.ConfirmedCell.of(
                    new WorldCell(placed.worldUuid(), placed.x(), placed.y(), placed.z()),
                    entry.placementId(), entry.placementGen(), placed.blockDefId(), placed.revision()));
        }
        return new ConfirmedWorldInventory(Math.max(0L, snapshot.anchorSeq()), cells);
    }

    // ------------------------------------------------- production anchor inventory (B-233b seeded baselines)

    /**
     * Production {@link AnchorInventorySource} (B-233b B1-B3 §2.2): captures
     * the real current inventory over the checkpoint connection — Gateway
     * draft/world files verified on disk, confirmed world cells, committed
     * player generations, and the approved Core inspection-copy operations.
     * The confirmed-inventory supplier is read at capture time (the plugin
     * field is wired after the publisher), and the Core copy set is bound
     * fresh per capture through the approved copy-only route; any mismatch
     * or unreadable evidence fails closed instead of returning partial
     * records. No test bypass exists on this route.
     */
    static AnchorInventorySource productionAnchorInventorySource(
            FuguBlocksConfig config, Supplier<ConfirmedWorldInventory> confirmedInventorySupplier) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(confirmedInventorySupplier, "confirmedInventorySupplier");
        return connection -> {
            if (config.coreInspectionCopySet() == null) {
                throw new IllegalStateException(
                        "core inspection copy is not configured (fail-closed anchor inventory)");
            }
            var coreCopySet = config.boundCoreCopyOnlySet();
            return captureAnchorInventoryRecords(
                    connection, config.gatewayBlocksRoot(),
                    confirmedInventorySupplier.get(), coreCopySet);
        };
    }

    /**
     * Deterministic production inventory capture: Gateway draft/world
     * records only after real-disk {@code PRESENT_VERIFIED} agreement with
     * the Blocks DB rows, confirmed WORLD cells, committed PLAYERS rows and
     * CORE {@code fugu-blocks:*} operations/postings from the approved
     * inspection copy. Records are sorted by canonical line before return.
     */
    static List<ExternalWalStore.InventoryRecord> captureAnchorInventoryRecords(
            Connection connection, Path gatewayBlocksRoot, ConfirmedWorldInventory confirmedInventory,
            SqliteReadOnlyOpener.InspectionCopySet coreCopySet) throws SQLException, IOException {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(gatewayBlocksRoot, "gatewayBlocksRoot");
        if (coreCopySet == null) {
            throw new IllegalStateException(
                    "core inspection copy set is not configured (fail-closed anchor inventory)");
        }
        List<ExternalWalStore.InventoryRecord> records = new ArrayList<>();
        records.addAll(captureGatewayDraftRecords(connection, gatewayBlocksRoot));
        records.addAll(captureGatewayWorldRecords(connection, gatewayBlocksRoot));
        records.addAll(captureWorldRecords(confirmedInventory));
        records.addAll(capturePlayerRecords(connection));
        records.addAll(captureCoreRecords(coreCopySet));
        records.sort((a, b) -> a.canonicalLine().compareTo(b.canonicalLine()));
        return List.copyOf(records);
    }

    private static ExternalWalStore.InventoryRecord inventoryRecord(
            IndependentEvidenceArea area, String key, String value) {
        requireInventoryToken(key, "key");
        requireInventoryToken(value, "value");
        return new ExternalWalStore.InventoryRecord(area, key, value);
    }

    /** ExternalWalStore token discipline (no '|'/newlines, <= 512 chars): violations fail closed. */
    private static void requireInventoryToken(String token, String field) {
        if (token == null || token.isBlank() || token.length() > 512
                || token.contains("|") || token.contains("\n") || token.contains("\r")) {
            throw new IllegalStateException(
                    "anchor inventory " + field + " token invalid (fail-closed): value=" + token);
        }
    }

    private record GatewayDraftRow(String draftId, String sha256, long bytes) {}

    private record GatewayWorldRow(String sha256, long bytes) {}

    private static List<ExternalWalStore.InventoryRecord> captureGatewayDraftRecords(
            Connection connection, Path gatewayBlocksRoot) throws SQLException {
        List<GatewayDraftRow> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT draft_id, sha256, bytes FROM draft_assets"
                        + " WHERE status = 'STORED' AND put_phase = 'FINISHED'"
                        + " AND delete_phase IN ('OPEN', 'CLOSED', 'SUBMITTED', 'UNKNOWN')"
                        + " ORDER BY draft_id, sha256");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new GatewayDraftRow(rs.getString(1), rs.getString(2), rs.getLong(3)));
            }
        }
        List<ExternalWalStore.InventoryRecord> records = new ArrayList<>(rows.size());
        for (GatewayDraftRow row : rows) {
            var disk = GatewayDiskFileProbe.draftFile(
                    gatewayBlocksRoot, row.draftId(), row.sha256()).observe();
            if (disk.state() != GatewayDiskProbeState.PRESENT_VERIFIED
                    || !Objects.equals(disk.diskSha256(), row.sha256())
                    || disk.diskBytes() != row.bytes()
                    || disk.metaOwnerUuid() == null
                    || disk.metaCreatedEpochSec() == null
                    || disk.metaExpiresEpochSec() == null) {
                throw new IllegalStateException(
                        "gateway draft inventory mismatch (fail-closed): draft=" + row.draftId()
                                + " sha=" + row.sha256() + " dbBytes=" + row.bytes()
                                + " diskState=" + disk.state()
                                + " diskSha=" + disk.diskSha256()
                                + " diskBytes=" + disk.diskBytes());
            }
            String value = "v1"
                    + ";bytes=" + disk.diskBytes()
                    + ";sha256=" + disk.diskSha256()
                    + ";width=" + disk.pngWidth()
                    + ";height=" + disk.pngHeight()
                    + ";owner=" + disk.metaOwnerUuid()
                    + ";created=" + disk.metaCreatedEpochSec()
                    + ";expires=" + disk.metaExpiresEpochSec();
            records.add(inventoryRecord(IndependentEvidenceArea.GATEWAY,
                    "draft/" + row.draftId() + "/" + row.sha256(), value));
        }
        return records;
    }

    private static List<ExternalWalStore.InventoryRecord> captureGatewayWorldRecords(
            Connection connection, Path gatewayBlocksRoot) throws SQLException {
        List<GatewayWorldRow> rows = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT sha256, bytes FROM world_texture_assets"
                        + " WHERE asset_status IN ('UPLOADED_REFERENCED', 'ORPHAN_UNRECLAIMED')"
                        + " ORDER BY sha256");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new GatewayWorldRow(rs.getString(1), rs.getLong(2)));
            }
        }
        List<ExternalWalStore.InventoryRecord> records = new ArrayList<>(rows.size());
        for (GatewayWorldRow row : rows) {
            var disk = GatewayDiskFileProbe.world(gatewayBlocksRoot, row.sha256()).observe();
            if (disk.state() != GatewayDiskProbeState.PRESENT_VERIFIED
                    || !Objects.equals(disk.diskSha256(), row.sha256())
                    || disk.diskBytes() != row.bytes()) {
                throw new IllegalStateException(
                        "gateway world inventory mismatch (fail-closed): sha=" + row.sha256()
                                + " dbBytes=" + row.bytes()
                                + " diskState=" + disk.state()
                                + " diskSha=" + disk.diskSha256()
                                + " diskBytes=" + disk.diskBytes());
            }
            String value = "v1"
                    + ";bytes=" + disk.diskBytes()
                    + ";sha256=" + disk.diskSha256()
                    + ";width=" + disk.pngWidth()
                    + ";height=" + disk.pngHeight();
            records.add(inventoryRecord(IndependentEvidenceArea.GATEWAY,
                    "world/" + row.sha256() + ".png", value));
        }
        return records;
    }

    private static List<ExternalWalStore.InventoryRecord> captureWorldRecords(
            ConfirmedWorldInventory confirmedInventory) {
        if (confirmedInventory == null) {
            // Before wire initialization the confirmed inventory does not
            // exist yet: empty is the only honest capture (never stale).
            return List.of();
        }
        List<ConfirmedWorldInventory.ConfirmedCell> cells =
                new ArrayList<>(confirmedInventory.snapshot().cells());
        cells.sort(Comparator.comparing(ConfirmedWorldInventory.ConfirmedCell::sortKey));
        List<ExternalWalStore.InventoryRecord> records = new ArrayList<>(cells.size());
        for (ConfirmedWorldInventory.ConfirmedCell cell : cells) {
            String key = cell.worldUuid() + ":" + cell.x() + ":" + cell.y() + ":" + cell.z();
            String value = "v1"
                    + ";placementId=" + cell.placementId()
                    + ";placementGen=" + cell.placementGen()
                    + ";blockDefId=" + cell.blockDefId()
                    + ";defRevision=" + cell.defRevision();
            records.add(inventoryRecord(IndependentEvidenceArea.WORLD, key, value));
        }
        return records;
    }

    private static List<ExternalWalStore.InventoryRecord> capturePlayerRecords(
            Connection connection) throws SQLException {
        List<ExternalWalStore.InventoryRecord> records = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT actor_uuid, next_alloc_gen, min_committed_gen, last_op_kind,"
                        + " last_committed_ref_id, last_committed_fingerprint,"
                        + " last_tracked_state_digest"
                        + " FROM player_asset_generations"
                        + " WHERE min_committed_gen >= 1 ORDER BY actor_uuid");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String actorUuid = rs.getString(1);
                long nextAllocGen = rs.getLong(2);
                long minCommittedGen = rs.getLong(3);
                String lastOpKind = rs.getString(4);
                String lastRefId = rs.getString(5);
                String lastFingerprint = rs.getString(6);
                String lastDigest = rs.getString(7);
                if (lastOpKind == null || lastRefId == null
                        || lastFingerprint == null || lastDigest == null) {
                    throw new IllegalStateException(
                            "player inventory row has null committed fields (fail-closed): "
                                    + actorUuid);
                }
                String value = "v1"
                        + ";nextAllocGen=" + nextAllocGen
                        + ";minCommittedGen=" + minCommittedGen
                        + ";lastOpKind=" + lastOpKind
                        + ";lastRefId=" + lastRefId
                        + ";lastFingerprint=" + lastFingerprint
                        + ";lastTrackedStateDigest=" + lastDigest;
                records.add(inventoryRecord(IndependentEvidenceArea.PLAYERS, actorUuid, value));
            }
        }
        return records;
    }

    private static List<ExternalWalStore.InventoryRecord> captureCoreRecords(
            SqliteReadOnlyOpener.InspectionCopySet coreCopySet) throws IOException {
        List<ExternalWalStore.InventoryRecord> records = new ArrayList<>();
        Connection core;
        try {
            core = SqliteReadOnlyOpener.openInspectionCopy(coreCopySet);
        } catch (SQLException ex) {
            throw new IOException(
                    "core anchor inventory copy unreadable (fail-closed)", ex);
        }
        try (core) {
            try (PreparedStatement ps = core.prepareStatement(
                    "SELECT operation_id, idempotency_key, payload_hash, status,"
                            + " deployment_id, control_epoch FROM operations"
                            + " WHERE idempotency_key LIKE 'fugu-blocks:%'"
                            + " ORDER BY operation_id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String operationId = rs.getString(1);
                    String value = "v1;op"
                            + ";idempotencyKey=" + rs.getString(2)
                            + ";payloadHash=" + rs.getString(3)
                            + ";status=" + rs.getString(4)
                            + ";deployment=" + rs.getString(5)
                            + ";epoch=" + rs.getLong(6);
                    records.add(inventoryRecord(
                            IndependentEvidenceArea.CORE, operationId, value));
                }
            }
            try (PreparedStatement ps = core.prepareStatement(
                    "SELECT p.operation_id, p.posting_id, p.account_id, p.currency_id,"
                            + " p.amount_minor, p.leg_kind"
                            + " FROM postings p"
                            + " JOIN operations o ON o.operation_id = p.operation_id"
                            + " JOIN accounts a ON a.account_id = p.account_id"
                            + " WHERE o.idempotency_key LIKE 'fugu-blocks:%'"
                            + " ORDER BY p.operation_id, p.posting_id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String key = rs.getString(1) + ":" + rs.getLong(2);
                    String value = "v1;posting"
                            + ";account=" + rs.getString(3)
                            + ";currency=" + rs.getString(4)
                            + ";amountMinor=" + rs.getLong(5)
                            + ";legKind=" + rs.getString(6);
                    records.add(inventoryRecord(
                            IndependentEvidenceArea.CORE, key, value));
                }
            }
        } catch (SQLException ex) {
            throw new IOException("core anchor inventory copy unreadable (fail-closed)", ex);
        }
        return records;
    }

    @Override
    public void onEnable() {
        // Round 3 (main thread): pre-register loaded world folders so
        // writer-thread lookups never call Bukkit API off-thread.
        registerLoadedWorldFolders();
        FuguBlocksConfig config;
        try {
            config = FuguBlocksConfig.load(flattenConfig());
        } catch (RuntimeException ex) {
            getLogger().severe("[FuguBlocks] config rejected (fail-closed, HALTED): " + ex.getMessage());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        ExternalWalStore walStore = new ExternalWalStore(config.externalAnchorDir(),
                platformDirectorySyncer(line -> getLogger().warning("[FuguBlocks anchor] " + line)));
        StartupClassifier classifier = startupClassifier(walStore, config);
        RuntimeExecutionGate executionGate = new RuntimeExecutionGate();
        DbStudioActionPort.WalAnchorPublisher publisher = new DbStudioActionPort.WalAnchorPublisher(
                walStore, new AnchorPublishGate(walStore, executionGate), executionGate,
                this::databaseOrNull, realEvidenceReader(config),
                config.deploymentId(), config.controlEpoch(), System::currentTimeMillis,
                config.initMode() == FuguBlocksConfig.InitMode.INIT_EMPTY
                        ? config.sealedRestoreSetId().orElse(null) : null,
                productionAnchorInventorySource(config, () -> confirmedInventory));
        this.anchorPublisher = publisher;
        CoreCurrencyConfigAdapter currencyAdapter = new CoreCurrencyConfigAdapter();
        BooleanSupplier rank1 = rank1Probe(config);
        var scriptPolicyPort = FuguBlocksRuntime.scriptPolicyPort(new BlockScriptPolicyValidator());
        ImmutableCustomBlockService customBlockService = new ImmutableCustomBlockService();
        ChunkSyncManager chunkSyncManager = new ChunkSyncManager();
        DbTokenEligibilityPort tokenEligibilityPort = new DbTokenEligibilityPort(
                this::databaseOrNull, customBlockService, chunkSyncManager,
                () -> System.currentTimeMillis() / 1000L);
        FuguBlocksRuntime.Ports ports = new FuguBlocksRuntime.Ports(
                scriptPolicyPort,
                new PaperVmWorldPort(),
                new PaperVmPulsePort(this::databaseOrNull),
                new CoreSinkGatewayPort(() -> getServer().getServicesManager().load(CurrencyService.class)),
                new CoreDbEvidencePort(() -> {
                    try {
                        return config.boundCoreCopyOnlySet();
                    } catch (java.io.IOException ex) {
                        throw new IllegalStateException("core inspection copy binding failed", ex);
                    }
                }),
                new DbDefinitionRegistrationPort(
                        new DraftLifecycleService(scriptPolicyPort), System::currentTimeMillis),
                tokenEligibilityPort,
                WorldProtectionListenerSupport.withoutSignShopProbe(),
                customBlockService,
                chunkSyncManager,
                executionGate);

        // B-233b BASELINE-INIT-EMPTY: set only by a rank-5 INIT_EMPTY eligibility proof
        // in this onEnable; writer promotion re-proves eligibility before genesis.
        AtomicBoolean initEmptyPathProved = new AtomicBoolean(false);
        FuguBlocksRuntime.GateFacts facts = new FuguBlocksRuntime.GateFacts(
                rank1,
                () -> vaultObservation(rank1),
                () -> dependencyVerdict(currencyAdapter),
                this::copresencePresence,
                () -> {
                    if (config.initMode() != FuguBlocksConfig.InitMode.INIT_EMPTY) {
                        return classifyStartup(config, classifier, walStore);
                    }
                    InitialEmptyEligibility.Result eligibility = evaluateInitEmpty(config);
                    if (eligibility.fallbackToExistingHistory()) {
                        return classifyStartup(config, classifier, walStore);
                    }
                    if (eligibility.eligible()) {
                        initEmptyPathProved.set(true);
                        getLogger().info("[FuguBlocks] INIT_EMPTY eligibility proved "
                                + "(fresh-empty path; worldChunks="
                                + eligibility.facts().getOrDefault("worldChunkCount", "?")
                                + " worldMarkers="
                                + eligibility.facts().getOrDefault("worldMarkerCount", "?")
                                + " coreVerified="
                                + eligibility.facts().getOrDefault("coreCopyVerified", "?") + ")");
                        return StartupClassificationReport.normalStart();
                    }
                    initEmptyPathProved.set(false);
                    getLogger().severe("[FuguBlocks] INIT_EMPTY ineligible (fail-closed): "
                            + eligibility.problems());
                    List<String> observed = new ArrayList<>();
                    observed.add(HaltCode.DB_OR_PRAGMA_UNREADABLE.haltCode());
                    observed.add("INIT_EMPTY-INELIGIBLE");
                    for (String problem : eligibility.problems()) {
                        observed.add("INIT_EMPTY_INELIGIBLE:" + problem);
                    }
                    return StartupClassificationReport.halt(
                            HaltCode.DB_OR_PRAGMA_UNREADABLE, observed,
                            List.of("Step 1b", "Step 2a/2b/2c", "Step 3", "Step 4a", "Step 4b/4c"));
                },
                () -> preflightProved(config, walStore),
                () -> UpstreamDrainAttestationVerifier.verify(
                        config.upstreamDrainAttestationPath(),
                        new UpstreamDrainAttestationVerifier.Expected(
                                config.deploymentId(), config.controlEpoch(), config.configProfileId(),
                                config.runExecutionId(), config.upstreamControllerId(),
                                System.currentTimeMillis() / 1000L),
                        config.upstreamDrainHmacSecret()),
                () -> {
                    if (config.initMode() == FuguBlocksConfig.InitMode.INIT_EMPTY
                            && initEmptyPathProved.get()) {
                        InitialEmptyEligibility.Result recheck = evaluateInitEmpty(config);
                        return recheck.eligible() && !recheck.fallbackToExistingHistory();
                    }
                    return writerPromotionLiveSourceProved(config);
                });
        FuguBlocksRuntime rt = new FuguBlocksRuntime(facts, ports,
                line -> getLogger().info("[FuguBlocks gate] " + line));
        rt.setAnchorPublishPort(publisher);
        this.runtime = rt;
        StartupGateChain.ChainResult chain = rt.start();
        if (!chain.passed() || rt.state() != FuguBlocksRuntime.State.RUNNING) {
            getLogger().severe("[FuguBlocks] startup HALTED (fail-closed, writes=0): "
                    + chain.firstFailure().gateCode() + " " + chain.firstFailure().reasons());
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        // NORMAL_START only: writer promotion happens here, never inside the gate chain.
        try {
            database = BlocksDatabase.open(config.blocksDbPath());
            if (config.initMode() == FuguBlocksConfig.InitMode.INIT_EMPTY
                    && initEmptyPathProved.get()) {
                // BASELINE-INIT-EMPTY genesis: fresh schema + schema_meta, seq-1
                // INIT_EMPTY anchor with the sealed restore-set id, then verify the
                // strict WAL and the DB checkpoint row agree before any writer traffic.
                database.initializeFreshSchema(System.currentTimeMillis());
                publisher.ensureInitialized();
                verifyInitEmptyGenesis(config, walStore);
                if (!tokenEligibilityPort.refreshFromDatabase(1L)) {
                    throw new SQLException("initial token-eligibility projection refresh failed");
                }
                registerSharedChunks(ports);
            } else {
                database.verifySchema();
                long anchorSeq = Math.max(1L, walStore.lastSeq());
                if (!tokenEligibilityPort.refreshFromDatabase(anchorSeq)) {
                    throw new SQLException("initial token-eligibility projection refresh failed");
                }
                // P1-1: the anchor publisher must load (and tail-match) before any
                // writer traffic; failure here halts promotion below.
                publisher.ensureInitialized();
                registerSharedChunks(ports);
            }
        } catch (Exception ex) {
            rt.halt("writer-promotion-failed:" + ex.getMessage());
            getLogger().severe("[FuguBlocks] writer promotion failed (HALTED): " + ex.getMessage());
            closeDatabaseQuietly();
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        wireRouterAndStudio(config, ports, scriptPolicyPort);
        registerPaperSurfaces(config, ports);
        getLogger().info("[FuguBlocks] enabled: gates 1..7 passed=" + chain.passedRanks()
                + " mapSpiRegistered=false");
    }

    @Override
    public void onDisable() {
        if (runtime != null) {
            try {
                runtime.shutdown();
            } catch (RuntimeException ex) {
                getLogger().warning("[FuguBlocks] shutdown drain failed: " + ex.getMessage());
            }
        }
        // P1-3: stop the writer lane after the gate drain, before closing the DB.
        ExecutorService writer = writerExecutor;
        writerExecutor = null;
        if (writer != null) {
            writer.shutdown();
            try {
                if (!writer.awaitTermination(10L, TimeUnit.SECONDS)) {
                    writer.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                writer.shutdownNow();
            }
        }
        unregisterChannelsQuietly();
        if (serviceRegistered && runtime != null) {
            try {
                getServer().getServicesManager().unregister(
                        dev.fugu.api.blocks.CustomBlockService.class, runtime.customBlockService());
            } catch (RuntimeException ignored) {
                // already unregistered by Paper during disable
            }
            serviceRegistered = false;
        }
        closeDatabaseQuietly();
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (router == null || runtime == null || !runtime.isRunning()) {
            return;
        }
        String uuid = player.getUniqueId().toString();
        byte[] frame = message.clone();
        // P1-3: DB/SINK/network work behind the router runs on the writer
        // lane; replies are marshaled back to main through the sink.
        if (!submitWriter(() -> {
            var result = router.handleFrame(uuid, frame);
            if (result.kind() == BlocksWireRouter.Kind.SERVER_HELLO_SENT && eventAdapter != null) {
                runOnMain(() -> eventAdapter.onConnectionEstablished(uuid));
            }
        })) {
            getLogger().warning("[FuguBlocks] plugin message refused: writer lane unavailable uuid=" + uuid);
        }
    }

    // ------------------------------------------------------------------ wiring

    private void wireRouterAndStudio(
            FuguBlocksConfig config, FuguBlocksRuntime.Ports ports,
            dev.fugu.blocks.order.ScriptPolicyPort scriptPolicyPort) {
        var tokenService = new BlockTextureTokenService(
                config.textureTokenMasterSecret(), config.deploymentId(),
                ports.tokenEligibilityPort(), () -> System.currentTimeMillis() / 1000L);
        var tokenDispatcher = new BlocksTokenGrantDispatcher(
                tokenService, paperSink, ports.chunkSyncManager(), ports.customBlockService());
        var draftService = new DraftLifecycleService(scriptPolicyPort);
        var quoteService = new OrderQuoteService(scriptPolicyPort);
        var worker = new WorkerLoopbackClient(
                config.workerBaseUri(), config.workerSecret(),
                new JdkHttpTransportPort(
                        Duration.ofMillis(CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS)),
                Duration.ofMillis(CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS));
        var gateway = new GatewayTextureClient(
                config.gatewayBaseUri(), config.gatewayMediaSecret(),
                new JdkHttpTransportPort(Duration.ofSeconds(30)), Duration.ofSeconds(30),
                everPutSubmittedPort(this::databaseOrNull),
                worldAssetStatusPort(this::databaseOrNull),
                deletePreparedPort(this::databaseOrNull));
        var generationPort = new WorkerGenerationDispatchPort(
                worker, gateway, this::databaseOrNull, draftService,
                config.textureTokenMasterSecret(), System::currentTimeMillis,
                line -> getLogger().warning("[FuguBlocks generation] " + line),
                config.gatewayBlocksRoot(), writerExecutor());
        // Real SINK settlement + delivery claim wiring: confirmed paid orders
        // settle through SinkSettlementService and claims drive
        // DeliveryGrantService with the real .dat probe (PaperClaimPort).
        var sinkSettlementService = new dev.fugu.blocks.order.SinkSettlementService(
                ports.executionGate(), ports.sinkGatewayPort(), ports.coreEvidencePort(),
                ports.definitionRegistrationPort());
        var deliveryGrantService = new dev.fugu.blocks.order.DeliveryGrantService(ports.executionGate());
        Objects.requireNonNull(anchorPublisher, "anchorPublisher must be wired before studio port");
        var claimPort = new PaperClaimPort(
                this::databaseOrNull, deliveryGrantService, ports.executionGate(),
                config::gatewayBlocksRoot, this::primaryWorldFolderOrNull,
                System::currentTimeMillis,
                line -> getLogger().warning("[FuguBlocks claim] " + line),
                anchorPublisher, claimMainDispatcher);
        DbTokenEligibilityPort eligibilityPort =
                (DbTokenEligibilityPort) ports.tokenEligibilityPort();
        DbStudioActionPort port = new DbStudioActionPort(
                () -> Objects.requireNonNull(database, "blocks writer DB not promoted"),
                draftService, quoteService, new BlockLogicalDeleteService(),
                new BlockScriptPolicyValidator(), ports.customBlockService(), paperSink,
                generationPort, claimPort, sinkSettlementService, ports.executionGate(),
                config::gatewayBlocksRoot,
                () -> eligibilityPort.refreshFromDatabase(),
                config.deploymentId(), config.controlEpoch(), System::currentTimeMillis,
                anchorPublisher, gateway);
        // P1-2: physical authority + VM + break coordinator over the promoted
        // DB, with confirmed inventory loaded from the proved snapshot.
        this.confirmedInventory = loadConfirmedInventory(ports.customBlockService().currentSnapshot());
        this.physicalAuthority = new PhysicalBlockAuthority(database, ports.executionGate(), confirmedInventory);
        // N-3: bind the durable pulse orchestration lane (S2R2-1) to the
        // physical authority. The bridge applies the live block and saves
        // the chunk on the main thread; worldFolder resolves the target
        // world's folder for the off-thread .mca proof from the
        // main-thread-populated worldFoldersByUuid cache (Round 3).
        if (ports.vmPulsePort() instanceof PaperVmPulsePort pulsePort) {
            pulsePort.bindAuthority(physicalAuthority, new PaperVmPulsePort.PulseWorldBridge() {
                @Override
                public String applyBlockAndSave(String worldUuid, int x, int y, int z,
                        String targetBlockData, long mirrorGen, String intentId) {
                    return callOnMain(() -> {
                        org.bukkit.World world;
                        try {
                            world = Bukkit.getWorld(UUID.fromString(worldUuid));
                        } catch (RuntimeException ex) {
                            throw new IllegalStateException(
                                    "pulse bridge: unknown world uuid " + worldUuid, ex);
                        }
                        if (world == null) {
                            throw new IllegalStateException(
                                    "pulse bridge: world not loaded uuid=" + worldUuid);
                        }
                        var block = world.getBlockAt(x, y, z);
                        block.setBlockData(Bukkit.createBlockData(targetBlockData), false);
                        if (mirrorGen >= 1L) {
                            // Peer contract: stamp the chunk-PDC mirror
                            // (chunk_gen = mirrorGen, index intent = intentId)
                            // so the .mca three-point proof can observe it.
                            // An existing palette payload is preserved; only
                            // the generation/intent move.
                            stampPulseChunkMirror(block.getChunk(), worldUuid,
                                    world.getKey().toString(), mirrorGen, intentId);
                        }
                        // Paper has no per-chunk save API: a synchronous world
                        // save persists the applied chunk to its .mca region file.
                        world.save();
                        return block.getBlockData().getAsString();
                    });
                }

                @Override
                public Path worldFolder(String worldUuid) {
                    // Round 3: cache-first; a miss resolves on the main
                    // thread via callOnMain inside cachedWorldFolder.
                    // No Bukkit API is called on this (writer) thread.
                    return FuguBlocksPlugin.this.cachedWorldFolder(worldUuid);
                }
            });
            // Round 5 P1: the pulse lane proves awaiting fences through the
            // same anchor publisher + execution gate as every other lane.
            pulsePort.bindAnchorPort(anchorPublisher, ports.executionGate());
            // Round 4 P2-4 + Round 5 P3: pulse expiry restores are scheduled on
            // the Bukkit scheduler and marshaled back onto the writer lane when
            // due; a saturated writer queue retries (bounded) instead of
            // silently dropping the restore, then HALTs fail-closed.
            pulsePort.bindExpiryScheduler((delayTicks, restoreTask) ->
                    schedulePulseRestoreWithRetry(restoreTask, delayTicks, 0));
            // Round 4 P1-1: initial active-pulse cache load from the DB (the
            // main-thread break guard reads only this cache). Failure throws
            // out of startup (HALT) — never start with an unknown cache.
            try {
                pulsePort.reloadActivePulseCellsFromDb();
            } catch (SQLException ex) {
                throw new IllegalStateException("active pulse cache initial load failed", ex);
            }
        }
        this.blockScriptVm = new BlockScriptVm(
                new MainMarshalingVmWorldPort(ports.vmWorldPort(), mainDispatcher), ports.vmPulsePort());
        this.breakCoordinator = new OnBreakScriptCoordinator(database, blockScriptVm);
        writerExecutor();
        this.studioPort = port;
        this.router = new BlocksWireRouter(
                FuguBlocksRuntime.serverCapabilities(config.advertiseChunkSplit()),
                ports.chunkSyncManager(), paperSink, port, tokenDispatcher,
                System::currentTimeMillis);
    }

    private void registerPaperSurfaces(FuguBlocksConfig config, FuguBlocksRuntime.Ports ports) {
        var messenger = getServer().getMessenger();
        messenger.registerOutgoingPluginChannel(this, BlockWireChannel.STUDIO_S2C.channelId());
        messenger.registerOutgoingPluginChannel(this, BlockWireChannel.META_S2C.channelId());
        messenger.registerOutgoingPluginChannel(this, BlockWireChannel.CHUNK_S2C.channelId());
        messenger.registerOutgoingPluginChannel(this, BlockWireChannel.DELTA_S2C.channelId());
        messenger.registerIncomingPluginChannel(this, BlockWireChannel.STUDIO_C2S.channelId(), this);

        DbTokenEligibilityPort eligibilityPort =
                (DbTokenEligibilityPort) ports.tokenEligibilityPort();
        eventAdapter = new PaperBlockEventAdapter(
                this, runtime, router, this::copresencePresence, Set.copyOf(config.protectedWorlds()),
                physicalAuthority, breakCoordinator, writerExecutor(),
                anchorPublisher, this::databaseOrNull,
                () -> {
                    eligibilityPort.refreshFromDatabase();
                    try {
                        // N-4: never re-register already-registered chunks (the
                        // manager rejects any non-identical re-registration and
                        // the stale image would keep being served); sync by
                        // content/generation instead.
                        syncSharedChunksAfterCommit(ports);
                    } catch (SQLException ex) {
                        getLogger().warning("[FuguBlocks] shared-chunk sync after physical commit failed: "
                                + ex.getMessage());
                    }
                },
                System::currentTimeMillis);
        // Round 4 P1-1: the main-thread break guard judges pulse ownership from
        // the pulse port's in-memory cache only (no SQLite on the main thread).
        if (ports.vmPulsePort() instanceof PaperVmPulsePort pulsePort) {
            eventAdapter.setActivePulseCellPredicate(pulsePort::isCellPulseOwnedCached);
        }
        // Round 4 P2-4: production ON_INTERACT VM entry on the event adapter.
        eventAdapter.setBlockScriptVm(blockScriptVm);
        getServer().getPluginManager().registerEvents(eventAdapter, this);

        var commandPort = new PaperCommandPort();
        var executor = new FuguBlocksCommand(commandPort, writerExecutor(), mainDispatcher);
        for (String name : List.of("blockgen", "blockstudio", "blockadmin")) {
            var command = getCommand(name);
            if (command != null) {
                command.setExecutor(executor);
            } else {
                getLogger().warning("[FuguBlocks] plugin.yml command missing: " + name);
            }
        }
        // Only CustomBlockService is registered; CustomBlockMapQuerySpi stays unregistered (Wave 2).
        getServer().getServicesManager().register(
                dev.fugu.api.blocks.CustomBlockService.class,
                runtime.customBlockService(), this, ServicePriority.Normal);
        serviceRegistered = true;
    }

    private Path primaryWorldFolderOrNull() {
        // Round 3: serve the main-thread cache (populated in onEnable);
        // only an empty cache marshals to the main thread to (re)register.
        // Evidence probes run on the writer lane and must not call
        // Bukkit.getServer().getWorlds() off-thread.
        Path cached = primaryWorldFolderCache;
        if (cached != null) {
            return cached;
        }
        try {
            return callOnMain(() -> {
                registerLoadedWorldFolders();
                return primaryWorldFolderCache;
            });
        } catch (RuntimeException ex) {
            return primaryWorldFolderCache;
        }
    }

    // ------------------------------------------------- DB-backed Gateway guard ports

    /** Durable {@code ever_put_submitted=1} pre-recording (throws before any send when the row is missing). */
    public static GatewayTextureClient.EverPutSubmittedPort everPutSubmittedPort(
            Supplier<BlocksDatabase> databaseSupplier) {
        Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        return sha256 -> {
            BlocksDatabase db = databaseSupplier.get();
            if (db == null) {
                throw new IllegalStateException("ever_put recording refused: blocks DB unavailable");
            }
            try {
                db.inImmediateTransaction(conn -> {
                    int updated;
                    try (PreparedStatement ps = conn.prepareStatement(
                            "UPDATE world_texture_assets SET ever_put_submitted = 1,"
                                    + " asset_status = CASE"
                                    + " WHEN asset_status = 'RESERVED_UNSENT' THEN 'PUT_SUBMITTED'"
                                    + " ELSE asset_status END WHERE sha256 = ?")) {
                        ps.setString(1, sha256);
                        updated = ps.executeUpdate();
                    }
                    if (updated != 1) {
                        throw new IllegalStateException(
                                "ever_put recording refused: world asset row missing for sha " + sha256);
                    }
                    return null;
                });
            } catch (SQLException ex) {
                throw new IllegalStateException("ever_put recording failed for sha " + sha256, ex);
            }
        };
    }

    /** Live {@code world_texture_assets.asset_status}; unreadable DB answers PUT_UNKNOWN (fail-closed). */
    public static GatewayTextureClient.WorldAssetStatusPort worldAssetStatusPort(
            Supplier<BlocksDatabase> databaseSupplier) {
        Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        return sha256 -> {
            BlocksDatabase db = databaseSupplier.get();
            if (db == null) {
                return "PUT_UNKNOWN";
            }
            try {
                synchronized (db) {
                    try (PreparedStatement ps = db.connection().prepareStatement(
                            "SELECT asset_status FROM world_texture_assets WHERE sha256 = ?")) {
                        ps.setString(1, sha256);
                        try (ResultSet rs = ps.executeQuery()) {
                            return rs.next() ? rs.getString(1) : null;
                        }
                    }
                }
            } catch (SQLException ex) {
                return "PUT_UNKNOWN";
            }
        };
    }

    /** DELETE PRE evidence: at least one STORED/FINISHED row and every row SUBMITTED. */
    public static GatewayTextureClient.DeletePreparedPort deletePreparedPort(
            Supplier<BlocksDatabase> databaseSupplier) {
        Objects.requireNonNull(databaseSupplier, "databaseSupplier");
        return draftId -> {
            BlocksDatabase db = databaseSupplier.get();
            if (db == null) {
                return false;
            }
            try {
                synchronized (db) {
                    int total = 0;
                    int prepared = 0;
                    try (PreparedStatement ps = db.connection().prepareStatement(
                            "SELECT status, put_phase, delete_phase FROM draft_assets"
                                    + " WHERE draft_id = ?")) {
                        ps.setString(1, draftId);
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                total++;
                                if ("STORED".equals(rs.getString(1))
                                        && "FINISHED".equals(rs.getString(2))
                                        && "SUBMITTED".equals(rs.getString(3))) {
                                    prepared++;
                                }
                            }
                        }
                    }
                    return total > 0 && prepared == total;
                }
            } catch (SQLException ex) {
                return false;
            }
        };
    }

    /** One chunk's worth of the proved snapshot (sorted blocks + snapshot chunk generation). */
    private record SnapshotChunk(long chunkGen, List<dev.fugu.api.blocks.PlacedBlockSnapshot> blocks) {}

    private static Map<dev.fugu.blocks.sync.ChunkKey, SnapshotChunk> snapshotChunksByKey(
            ImmutableCustomBlockService.Snapshot snapshot) {
        Map<dev.fugu.blocks.sync.ChunkKey, List<dev.fugu.api.blocks.PlacedBlockSnapshot>> byChunk =
                new LinkedHashMap<>();
        Map<dev.fugu.blocks.sync.ChunkKey, Long> gens = new LinkedHashMap<>();
        for (var entry : snapshot.placedByCell().values()) {
            var placed = entry.snapshot();
            var key = new dev.fugu.blocks.sync.ChunkKey(
                    placed.worldKey(), placed.chunkX(), placed.chunkZ());
            byChunk.computeIfAbsent(key, ignored -> new ArrayList<>()).add(placed);
            gens.put(key, placed.chunkGen());
        }
        Map<dev.fugu.blocks.sync.ChunkKey, SnapshotChunk> out = new LinkedHashMap<>();
        for (var e : byChunk.entrySet()) {
            List<dev.fugu.api.blocks.PlacedBlockSnapshot> blocks = new ArrayList<>(e.getValue());
            blocks.sort(java.util.Comparator
                    .comparingInt(dev.fugu.api.blocks.PlacedBlockSnapshot::x)
                    .thenComparingInt(dev.fugu.api.blocks.PlacedBlockSnapshot::y)
                    .thenComparingInt(dev.fugu.api.blocks.PlacedBlockSnapshot::z)
                    .thenComparing(dev.fugu.api.blocks.PlacedBlockSnapshot::blockDefId)
                    .thenComparingLong(dev.fugu.api.blocks.PlacedBlockSnapshot::revision)
                    .thenComparingInt(dev.fugu.api.blocks.PlacedBlockSnapshot::stateIndex));
            out.put(e.getKey(), new SnapshotChunk(gens.getOrDefault(e.getKey(), 0L), List.copyOf(blocks)));
        }
        return out;
    }

    private void registerSharedChunks(FuguBlocksRuntime.Ports ports) throws SQLException {
        syncSharedChunksAfterCommit(ports);
    }

    /**
     * N-4 post-commit shared-chunk sync: the proved snapshot is the truth.
     * Unregistered chunks register normally; an already-registered chunk
     * whose content changed is updated through
     * {@code applyServerChunkChange} (never a re-registration, which the
     * manager rejects and which previously left the stale image served);
     * an anchor-proved generation advance goes through
     * {@code applySharedChunkGenAfterAnchorProved} (content version +1,
     * mirror generation preserved); a generation rollback never replaces
     * proved state (content still applies at the proved generation); and a
     * previously registered chunk that lost all its custom blocks receives
     * the empty change so subscribers observe the removal.
     */
    private void syncSharedChunksAfterCommit(FuguBlocksRuntime.Ports ports) throws SQLException {
        syncSharedChunksAfterCommit(
                ports.chunkSyncManager(), ports.customBlockService(), sharedChunkKeys,
                System.currentTimeMillis());
    }

    static void syncSharedChunksAfterCommit(
            ChunkSyncManager manager, ImmutableCustomBlockService customBlockService,
            Set<dev.fugu.blocks.sync.ChunkKey> knownChunkKeys, long nowEpochMs) {
        Objects.requireNonNull(manager, "manager");
        Objects.requireNonNull(customBlockService, "customBlockService");
        Objects.requireNonNull(knownChunkKeys, "knownChunkKeys");
        Map<dev.fugu.blocks.sync.ChunkKey, SnapshotChunk> current =
                snapshotChunksByKey(customBlockService.currentSnapshot());
        for (var e : current.entrySet()) {
            var key = e.getKey();
            SnapshotChunk next = e.getValue();
            var existing = manager.sharedChunk(key);
            if (existing.isEmpty()) {
                manager.registerSharedChunk(key, next.chunkGen(), 0L, 0L, next.blocks());
            } else {
                var shared = existing.get();
                if (next.chunkGen() > shared.chunkGen()) {
                    manager.applySharedChunkGenAfterAnchorProved(
                            key, next.chunkGen(), shared.contentVersion() + 1L,
                            shared.mirrorGen(), next.blocks(), nowEpochMs);
                } else if (!new HashSet<>(shared.blocks()).equals(new HashSet<>(next.blocks()))
                        || shared.blocks().size() != next.blocks().size()) {
                    manager.applyServerChunkChange(key, next.blocks());
                }
            }
            knownChunkKeys.add(key);
        }
        // Chunks that lost every custom block: issue the empty change once
        // (subscribers must observe the removal), then stop tracking them.
        for (dev.fugu.blocks.sync.ChunkKey known : new ArrayList<>(knownChunkKeys)) {
            if (current.containsKey(known)) {
                continue;
            }
            var existing = manager.sharedChunk(known);
            if (existing.isPresent() && !existing.get().blocks().isEmpty()) {
                manager.applyServerChunkChange(known, List.of());
            }
            knownChunkKeys.remove(known);
        }
    }

    // ------------------------------------------------------------------ gate probes

    private BooleanSupplier rank1Probe(FuguBlocksConfig config) {
        return () -> {
            Plugin core = getServer().getPluginManager().getPlugin("FuguCore");
            if (core == null || !core.isEnabled()) {
                return false;
            }
            var services = getServer().getServicesManager();
            ControlPlaneService control = services.load(ControlPlaneService.class);
            if (control == null
                    || services.load(CurrencyService.class) == null
                    || services.load(OperationService.class) == null) {
                return false;
            }
            var status = control.status();
            if (status == null || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return false;
            }
            var context = status.adoptedContext().get();
            return context.deploymentId() != null
                    && config.deploymentId().equals(context.deploymentId().value())
                    && context.controlEpoch() == config.controlEpoch();
        };
    }

    private VaultEconomyGate.Observation vaultObservation(BooleanSupplier rank1) {
        boolean apiResolvable;
        try {
            Class.forName("net.milkbowl.vault.economy.Economy");
            apiResolvable = true;
        } catch (Throwable ex) {
            apiResolvable = false;
        }
        boolean rank1Passed = false;
        boolean coreActive = false;
        try {
            rank1Passed = rank1.getAsBoolean();
            coreActive = rank1Passed;
        } catch (RuntimeException ignored) {
            rank1Passed = false;
        }
        boolean vaultEnabled = false;
        for (String name : List.of("Vault", "VaultUnlocked")) {
            Plugin vault = getServer().getPluginManager().getPlugin(name);
            if (vault != null && vault.isEnabled()) {
                vaultEnabled = true;
                break;
            }
        }
        boolean economyByCore = false;
        if (apiResolvable) {
            try {
                @SuppressWarnings("rawtypes")
                var registrations = getServer().getServicesManager().getRegistrations(
                        (Class) Class.forName("net.milkbowl.vault.economy.Economy"));
                for (Object provider : registrations) {
                    var method = provider.getClass().getMethod("getPlugin");
                    Object plugin = method.invoke(provider);
                    if (plugin instanceof Plugin p && "FuguCore".equals(p.getName())) {
                        economyByCore = true;
                        break;
                    }
                }
            } catch (Exception ignored) {
                economyByCore = false;
            }
        }
        return VaultEconomyGate.classify(new VaultEconomyGate.VaultProbeFacts(
                apiResolvable, rank1Passed, coreActive, vaultEnabled, economyByCore));
    }

    private FuguBlocksRuntime.DependencyVerdict dependencyVerdict(CoreCurrencyConfigAdapter currencyAdapter) {
        List<String> problems = new ArrayList<>();
        String[] requiredClasses = {
                "dev.fugu.api.blocks.CustomBlockService",
                "dev.fugu.contracts.blocks.BlockWireProtocol",
                "org.sqlite.JDBC",
                "dev.fugu.paper.FuguCorePlugin"};
        for (String className : requiredClasses) {
            try {
                Class.forName(className);
            } catch (Throwable ex) {
                problems.add("missing-class:" + className);
            }
        }
        if (currencyAdapter.decision() != CoreCurrencyConfigGate.Decision.ECONOMY_OPEN) {
            problems.add("currency-gate-closed:expected fugu_coin/scale=2 from the supplied FuguCorePlugin class");
        }
        for (var entry : copresencePresence().entrySet()) {
            if (entry.getValue() != null && entry.getValue().isFailClosedInvalid()) {
                problems.add("copresence-invalid:" + entry.getKey() + "=" + entry.getValue());
            }
        }
        return problems.isEmpty()
                ? FuguBlocksRuntime.DependencyVerdict.ok()
                : FuguBlocksRuntime.DependencyVerdict.fail(problems);
    }

    private Map<String, OptionalPluginPresence> copresencePresence() {
        Map<String, OptionalPluginPresence> presence = new LinkedHashMap<>();
        for (String name : CoexistenceGate.DENIED_COPRESENCE_PLUGINS) {
            presence.put(name, detectPresence(name));
        }
        return presence;
    }

    private OptionalPluginPresence detectPresence(String pluginName) {
        Plugin plugin = getServer().getPluginManager().getPlugin(pluginName);
        boolean jar = jarPresent(pluginName) || plugin != null;
        Boolean manager = plugin == null ? Boolean.FALSE : Boolean.TRUE;
        Boolean enabled = plugin == null ? Boolean.FALSE : plugin.isEnabled();
        Boolean compatible = plugin == null ? Boolean.FALSE : Boolean.TRUE;
        return OptionalPluginClassifier.classify(
                new OptionalPluginProbeFacts(pluginName, jar, manager, enabled, compatible));
    }

    private boolean jarPresent(String pluginName) {
        File pluginsDir = getDataFolder().getParentFile();
        if (pluginsDir == null) {
            return false;
        }
        File[] files = pluginsDir.listFiles();
        if (files == null) {
            return false;
        }
        for (File file : files) {
            if (file.isFile() && file.getName().toLowerCase(java.util.Locale.ROOT)
                    .startsWith(pluginName.toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * INIT_EMPTY eligibility inputs from this onEnable's config and the loaded
     * worlds: {@code worldFoldersByUuid} values were registered on the main thread
     * by {@link #registerLoadedWorldFolders()} before config load, and the primary
     * world folder drives the canonical playerdata directory resolution.
     */
    private InitialEmptyEligibility.Inputs initEmptyInputs(FuguBlocksConfig config) {
        List<Path> worldFolders = worldFoldersByUuid.values().stream()
                .sorted(Comparator.naturalOrder())
                .toList();
        Path primaryWorldFolder = primaryWorldFolderOrNull();
        if (primaryWorldFolder == null && !worldFolders.isEmpty()) {
            primaryWorldFolder = worldFolders.get(0);
        }
        if (worldFolders.isEmpty() && primaryWorldFolder != null) {
            worldFolders = List.of(primaryWorldFolder);
        }
        return new InitialEmptyEligibility.Inputs(
                config.runInitManifestPath().orElse(null),
                config.blocksDbPath(),
                config.externalAnchorDir(),
                config.gatewayBlocksRoot(),
                worldFolders,
                playerDataDir(primaryWorldFolder),
                config.coreInspectionCopySet().dbPath(),
                config.coreInspectionCopySet().inspectionCopySetId(),
                config.coreInspectionCopySet().sourceGenerationProof(),
                config.deploymentId(),
                config.controlEpoch(),
                config.configProfileId(),
                config.runExecutionId(),
                config.sealedRestoreSetId().orElse(null));
    }

    private InitialEmptyEligibility.Result evaluateInitEmpty(FuguBlocksConfig config) {
        return InitialEmptyEligibility.evaluate(initEmptyInputs(config));
    }

    /**
     * Post-genesis INIT_EMPTY proof: strict WAL holds exactly one seq-1
     * INIT_EMPTY entry carrying the configured sealed restore-set id, and the DB
     * {@code integrity_checkpoints} table holds the single matching seq-1 row.
     */
    private void verifyInitEmptyGenesis(FuguBlocksConfig config, ExternalWalStore walStore)
            throws IOException, SQLException {
        String sealedRestoreSetId = config.sealedRestoreSetId()
                .orElseThrow(() -> new IllegalStateException(
                        "INIT_EMPTY sealed restore-set id missing at genesis verification"));
        List<ExternalWalStore.WalEntry> entries = walStore.readWalEntriesStrict();
        if (entries.size() != 1) {
            throw new IllegalStateException(
                    "INIT_EMPTY genesis WAL must hold exactly 1 entry, found " + entries.size());
        }
        var entry = entries.get(0);
        var checkpoint = entry.checkpoint();
        if (checkpoint.anchorSeq() != 1L
                || !"INIT_EMPTY".equals(checkpoint.boundaryPhase())
                || !sealedRestoreSetId.equals(checkpoint.restoreSetId())) {
            throw new IllegalStateException("INIT_EMPTY genesis WAL entry mismatch: seq="
                    + checkpoint.anchorSeq() + " phase=" + checkpoint.boundaryPhase()
                    + " restoreSetId=" + checkpoint.restoreSetId());
        }
        BlocksDatabase db = database;
        if (db == null) {
            throw new IllegalStateException("INIT_EMPTY genesis verification requires the promoted DB");
        }
        synchronized (db) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT COUNT(*) FROM integrity_checkpoints");
                 ResultSet rs = ps.executeQuery()) {
                long count = rs.next() ? rs.getLong(1) : -1L;
                if (count != 1L) {
                    throw new IllegalStateException(
                            "INIT_EMPTY genesis DB must hold exactly 1 checkpoint row, found " + count);
                }
            }
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT boundary_phase, restore_set_id FROM integrity_checkpoints"
                            + " WHERE anchor_seq = 1");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()
                        || !"INIT_EMPTY".equals(rs.getString(1))
                        || !sealedRestoreSetId.equals(rs.getString(2))) {
                    throw new IllegalStateException(
                            "INIT_EMPTY genesis DB checkpoint row mismatch at seq 1");
                }
            }
        }
    }

    private StartupClassificationReport classifyStartup(
            FuguBlocksConfig config, StartupClassifier classifier, ExternalWalStore walStore) {
        try {
            // P2-6: real Step 4a/4b/4c evidence from the four primary sources
            // (Core inspection copy, Gateway draft/world files, region .mca
            // directory, playerdata directory + expired-draft candidates),
            // never hardcoded empty lists.
            return classifier.classify(config.blocksDbAccess(), computeStep4Inputs(config));
        } catch (RuntimeException ex) {
            return StartupClassificationReport.halt(
                    HaltCode.DB_OR_PRAGMA_UNREADABLE,
                    List.of(HaltCode.DB_OR_PRAGMA_UNREADABLE.haltCode(),
                            "classification-failed:" + ex.getMessage()),
                    List.of("Step 1b", "Step 2a/2b/2c", "Step 3", "Step 4b/4c"));
        }
    }

    /**
     * One area's Step-4 inspection outcome (availability + anomalies +
     * identity digest for anchor evidence) plus the N-9 real-observed
     * generation: the generation actually observed at the primary source
     * (Core DB real anchor seq when readable, otherwise deterministically
     * derived from the area's content digest), never a caller expectation.
     * Unobservable areas carry {@code 0} together with a non-READABLE
     * availability, so the publish gate stops on readability first.
     */
    record AreaInspection(
            StartupClassifier.AreaAvailability availability,
            List<String> anomalies,
            String digestSha256,
            long observedGen) {
        AreaInspection {
            anomalies = anomalies == null ? List.of() : List.copyOf(anomalies);
            if (observedGen < 0) {
                throw new IllegalArgumentException("observedGen must be >= 0");
            }
        }

        AreaInspection(StartupClassifier.AreaAvailability availability,
                List<String> anomalies, String digestSha256) {
            this(availability, anomalies, digestSha256, observedGenFromDigest(digestSha256));
        }

        boolean readable() {
            return availability == StartupClassifier.AreaAvailability.READABLE;
        }
    }

    /**
     * Deterministic real-observed generation derived from an evidence
     * digest: the first 15 hex digits (60 bits, always {@code >= 0}). Same
     * observed content yields the same generation; any content change
     * yields a different one, so the publish-gate generation CAS detects
     * drift instead of comparing an expectation against itself (N-9).
     */
    static long observedGenFromDigest(String digestSha256) {
        if (digestSha256 == null || digestSha256.length() < 15) {
            return 0L;
        }
        try {
            return Long.parseUnsignedLong(digestSha256.substring(0, 15), 16);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    /**
     * Legacy name kept for source compatibility (Round 3): the former
     * head+tail {@code bounded} hash now delegates to the full streaming
     * hash. The {@code size} argument is ignored — every byte is hashed —
     * and is retained only so existing callers/tests still compile.
     */
    @Deprecated
    static String boundedContentSha256(Path file, long size) throws IOException {
        return streamingContentSha256(file);
    }

    /**
     * Full-content streaming SHA-256 of one file (P2-6, Round 3): a fixed
     * 8 KiB buffer hashes every byte in file order (memory O(1)), so a
     * single-byte change anywhere — including the middle of a &gt;128 KiB
     * {@code .mca}/{@code .dat}/PNG that the old head+tail windows missed
     * — changes the digest. There is no size truncation: an unreadable
     * file surfaces as {@link IOException} and callers fail closed
     * (UNREADABLE_UNKNOWN / anomaly), never a silent partial hash.
     */
    static String streamingContentSha256(Path file) throws IOException {
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
        byte[] buffer = new byte[8192];
        try (InputStream in = Files.newInputStream(file, StandardOpenOption.READ)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                if (read > 0) {
                    md.update(buffer, 0, read);
                }
            }
        }
        return Sha256.hex(md.digest());
    }

    private StartupClassifier.Step4Inputs computeStep4Inputs(FuguBlocksConfig config) {
        long nowSec = System.currentTimeMillis() / 1000L;
        Map<IndependentEvidenceArea, StartupClassifier.AreaAvailability> availability =
                new EnumMap<>(IndependentEvidenceArea.class);
        List<String> anomalies = new ArrayList<>();
        AreaInspection core = inspectCoreCopy(config.coreInspectionCopySet().dbPath());
        availability.put(IndependentEvidenceArea.CORE, core.availability());
        anomalies.addAll(core.anomalies());
        AreaInspection gateway = inspectGatewayArea(config.gatewayBlocksRoot());
        availability.put(IndependentEvidenceArea.GATEWAY, gateway.availability());
        anomalies.addAll(gateway.anomalies());
        Path worldFolder = primaryWorldFolderOrNull();
        AreaInspection world = inspectWorldRegion(worldFolder);
        availability.put(IndependentEvidenceArea.WORLD, world.availability());
        anomalies.addAll(world.anomalies());
        AreaInspection players = inspectPlayerData(worldFolder, new PlayerDatFileProbe());
        availability.put(IndependentEvidenceArea.PLAYERS, players.availability());
        anomalies.addAll(players.anomalies());
        List<StartupClassifier.ExpiredDraftCandidate> candidates =
                expiredDraftCandidates(config, nowSec);
        return new StartupClassifier.Step4Inputs(availability, anomalies, candidates);
    }

    /** P1-7 promotion fact: bound live-vs-copy generation match for Blocks (and Core when configured). */
    private boolean writerPromotionLiveSourceProved(FuguBlocksConfig config) {
        try {
            var blocksBound = config.boundBlocksInspectionCopySet();
            if (!blocksBound.verifyLiveSourceMatchesCopy(config.blocksDbPath())) {
                return false;
            }
            if (config.coreDbPath().isPresent()) {
                var coreBound = config.boundCoreInspectionCopySet();
                if (!coreBound.verifyLiveSourceMatchesCopy(config.coreDbPath().get())) {
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * Real 4-area anchor evidence reader (P1-1): Core inspection copy, Gateway
     * blocks root, primary-world region directory and playerdata directory,
     * each captured lock-out with an identity digest; any unreadable area is
     * captured UNREADABLE_UNKNOWN (class-0 stop at the publish gate).
     */
    ExternalEvidenceReader realEvidenceReader(FuguBlocksConfig config) {
        Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaProbe> probes =
                new EnumMap<>(IndependentEvidenceArea.class);
        probes.put(IndependentEvidenceArea.CORE, request -> toAreaEvidence(
                IndependentEvidenceArea.CORE,
                inspectCoreCopy(config.coreInspectionCopySet().dbPath()), request));
        probes.put(IndependentEvidenceArea.GATEWAY, request -> toAreaEvidence(
                IndependentEvidenceArea.GATEWAY,
                inspectGatewayArea(config.gatewayBlocksRoot()), request));
        probes.put(IndependentEvidenceArea.WORLD, request -> toAreaEvidence(
                IndependentEvidenceArea.WORLD,
                inspectWorldRegionLite(primaryWorldFolderOrNull()), request));
        probes.put(IndependentEvidenceArea.PLAYERS, request -> toAreaEvidence(
                IndependentEvidenceArea.PLAYERS,
                inspectPlayerDataLite(primaryWorldFolderOrNull()), request));
        return new DelegatingExternalEvidenceReader(probes);
    }

    static ExternalEvidenceReader.AreaEvidence toAreaEvidence(
            IndependentEvidenceArea area, AreaInspection inspection,
            ExternalEvidenceReader.EvidenceRequest request) {
        boolean readable = inspection.readable() && inspection.anomalies().isEmpty();
        return new ExternalEvidenceReader.AreaEvidence(
                area, readable,
                readable ? "READABLE" : inspection.availability().name(),
                // N-9: the generation actually observed at the primary source,
                // never the caller's expected generation (self-fulfilling CAS).
                inspection.observedGen(),
                inspection.digestSha256(),
                readable ? Set.of()
                        : Set.of("UNREADABLE_UNKNOWN:" + area.name() + ":" + request.targetId()));
    }

    static AreaInspection inspectCoreCopy(Path copyPath) {
        if (copyPath == null || !Files.isRegularFile(copyPath, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("core-copy-absent:" + copyPath), null);
        }
        if (Files.isSymbolicLink(copyPath)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.OWNER_MISMATCH,
                    List.of("core-copy-symlink:" + copyPath), null);
        }
        try (Connection conn = SqliteReadOnlyOpener.openInspectionCopy(
                new SqliteReadOnlyOpener.InspectionCopySet("step4-core", "step4-core", copyPath));
             var st = conn.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA quick_check(1)")) {
            String result = rs.next() ? rs.getString(1) : null;
            if (!"ok".equals(result)) {
                return new AreaInspection(
                        StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE,
                        List.of("core-copy-quick-check:" + result), null);
            }
            // N-9: content-based digest (not the path string) and the real
            // observed generation (Core DB max anchor seq when the table is
            // present, otherwise digest-derived).
            long size = Files.size(copyPath);
            String digest = Sha256.hexOfUtf8(
                    "core-copy|" + streamingContentSha256(copyPath) + "|" + size);
            long realSeq = coreObservedSeq(conn);
            return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, List.of(), digest,
                    realSeq >= 0L ? realSeq : observedGenFromDigest(digest));
        } catch (Exception ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("core-copy-unreadable:" + ex.getMessage()), null);
        }
    }

    /** Real observed Core generation: max {@code integrity_checkpoints.anchor_seq}, or -1 when absent. */
    private static long coreObservedSeq(Connection conn) {
        try (var st = conn.createStatement();
             ResultSet rs = st.executeQuery(
                     "SELECT COALESCE(MAX(anchor_seq), 0) FROM integrity_checkpoints")) {
            return rs.next() ? Math.max(0L, rs.getLong(1)) : -1L;
        } catch (SQLException ex) {
            return -1L;
        }
    }

    static AreaInspection inspectGatewayArea(Path root) {
        if (root == null || !Files.exists(root, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("gateway-root-absent:" + root), null);
        }
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(root)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("gateway-root-not-directory:" + root), null);
        }
        List<String> anomalies = new ArrayList<>();
        StringBuilder digestInput = new StringBuilder("gateway|");
        int scanned = 0;
        try {
            Path worldDir = root.resolve("world");
            if (Files.exists(worldDir, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(worldDir, LinkOption.NOFOLLOW_LINKS)) {
                    anomalies.add("gateway-world-not-directory");
                } else {
                    scanned += scanGatewayPngs(worldDir, "world", anomalies, digestInput);
                }
            }
            Path draftDir = root.resolve("draft");
            if (Files.exists(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(draftDir, LinkOption.NOFOLLOW_LINKS)) {
                    anomalies.add("gateway-draft-not-directory");
                } else {
                    try (Stream<Path> drafts = Files.list(draftDir)) {
                        for (Path draft : drafts.sorted().toList()) {
                            if (!Files.isDirectory(draft, LinkOption.NOFOLLOW_LINKS)) {
                                continue;
                            }
                            String draftId = draft.getFileName().toString();
                            Path meta = draft.resolve("meta.properties");
                            if (!Files.isRegularFile(meta, LinkOption.NOFOLLOW_LINKS)) {
                                anomalies.add("gateway-draft-meta-missing:" + draftId);
                            }
                            scanned += scanGatewayPngs(draft, "draft/" + draftId, anomalies, digestInput);
                            if (scanned > 10_000) {
                                // P2-6: scan-overflow is an anomaly, never a
                                // silent partial scan: the non-empty anomaly
                                // list makes the area unreadable at the
                                // evidence gate (fail-closed).
                                anomalies.add("gateway-scan-overflow");
                                break;
                            }
                        }
                    }
                }
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("gateway-scan-failed:" + ex.getMessage()), null);
        }
        return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, anomalies,
                Sha256.hexOfUtf8(digestInput.toString()));
    }

    private static int scanGatewayPngs(
            Path dir, String label, List<String> anomalies, StringBuilder digestInput)
            throws IOException {
        int count = 0;
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".png") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                count++;
                long size = Files.size(file);
                String sha = name.substring(0, name.length() - ".png".length());
                String contentHash;
                if (sha.matches("[0-9a-f]{64}")) {
                    // P2-6: stream-hash in O(1) memory instead of readAllBytes.
                    String actual = streamingContentSha256(file);
                    contentHash = actual;
                    if (!actual.equals(sha)) {
                        anomalies.add("gateway-sha-mismatch:" + label + "/" + name);
                    }
                } else {
                    // N-9/P2-6: non-SHA-named PNGs contribute a full streaming content hash.
                    contentHash = streamingContentSha256(file);
                }
                digestInput.append(label).append('/').append(name).append('|').append(size)
                        .append('|').append(contentHash).append(';');
            }
        }
        return count;
    }

    static AreaInspection inspectWorldRegion(Path worldFolder) {
        if (worldFolder == null) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("world-folder-absent"), null);
        }
        Path region = worldFolder.resolve("region");
        if (!Files.isDirectory(region, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("world-region-absent:" + region), null);
        }
        List<String> anomalies = new ArrayList<>();
        StringBuilder digestInput = new StringBuilder("world-region|");
        try (Stream<Path> stream = Files.list(region)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".mca") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                long size = Files.size(file);
                // N-9/P2-6: content-based identity (full streaming hash), not name+size only.
                digestInput.append(name).append('|').append(size).append('|')
                        .append(streamingContentSha256(file)).append(';');
                if (size < 8192L || size % 4096L != 0L) {
                    anomalies.add("world-mca-corrupt:" + name + ":size=" + size);
                }
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("world-region-unreadable:" + ex.getMessage()), null);
        }
        return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, anomalies,
                Sha256.hexOfUtf8(digestInput.toString()));
    }

    /**
     * Lightweight region probe for anchor evidence (N-9): the identity
     * digest is computed from the sorted {@code .mca} file group itself
     * (name + size + full streaming content hash), never from the path string, and
     * the observed generation derives from that real content digest.
     */
    static AreaInspection inspectWorldRegionLite(Path worldFolder) {
        if (worldFolder == null || !Files.isDirectory(worldFolder, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("world-folder-absent"), null);
        }
        Path region = worldFolder.resolve("region");
        if (!Files.exists(region, LinkOption.NOFOLLOW_LINKS)) {
            // Fresh Paper world: the dimension folder exists but Paper has
            // not saved spawn chunks yet, so no region directory (and zero
            // .mca files) exists at onEnable time. That is a readable empty
            // world, identical to an existing empty region directory - not
            // an absent/unreadable area.
            String emptyDigest = Sha256.hexOfUtf8("world-region|");
            return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, List.of(),
                    emptyDigest, observedGenFromDigest(emptyDigest));
        }
        if (!Files.isDirectory(region, LinkOption.NOFOLLOW_LINKS)) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("world-region-not-directory"), null);
        }
        StringBuilder digestInput = new StringBuilder("world-region|");
        try (Stream<Path> stream = Files.list(region)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".mca") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                long size = Files.size(file);
                digestInput.append(name).append('|').append(size).append('|')
                        .append(streamingContentSha256(file)).append(';');
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("world-region-unreadable:" + ex.getMessage()), null);
        }
        return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, List.of(),
                Sha256.hexOfUtf8(digestInput.toString()));
    }

    static AreaInspection inspectPlayerData(Path worldFolder, PlayerDatFileProbe probe) {
        Path dir = playerDataDir(worldFolder);
        if (dir == null) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("playerdata-absent"), null);
        }
        List<String> anomalies = new ArrayList<>();
        StartupClassifier.AreaAvailability availability =
                StartupClassifier.AreaAvailability.READABLE;
        StringBuilder digestInput = new StringBuilder("players|");
        Map<String, Integer> uuidCounts = new TreeMap<>();
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".dat") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                String base = name.substring(0, name.length() - ".dat".length());
                long size = Files.size(file);
                // N-9/P2-6: content-based identity (full streaming hash), not name+size only.
                try {
                    digestInput.append(name).append('|').append(size).append('|')
                            .append(streamingContentSha256(file)).append(';');
                } catch (IOException ex) {
                    anomalies.add("playerdata-unreadable:" + name);
                    availability = StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN;
                }
                try {
                    String uuid = UUID.fromString(base).toString();
                    int seen = uuidCounts.merge(uuid, 1, Integer::sum);
                    if (seen > 1) {
                        anomalies.add("playerdata-multiple:" + uuid);
                        availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                    }
                    if (probe != null) {
                        var result = probe.probe(worldFolder, uuid);
                        if (result.state() == PlayerDatProbeState.OWNER_MISMATCH) {
                            anomalies.add("playerdata-owner-mismatch:" + uuid);
                            availability = StartupClassifier.AreaAvailability.OWNER_MISMATCH;
                        } else if (result.state() == PlayerDatProbeState.MULTIPLE_OR_CORRUPT_OR_UNREADABLE) {
                            anomalies.add("playerdata-corrupt:" + uuid);
                            availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                        }
                    }
                } catch (RuntimeException ex) {
                    anomalies.add("playerdata-name-invalid:" + name);
                    availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                }
                if (size == 0L) {
                    anomalies.add("playerdata-corrupt-empty:" + name);
                    availability = StartupClassifier.AreaAvailability.MULTIPLE_OR_CORRUPT_OR_UNREADABLE;
                }
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("playerdata-unreadable:" + ex.getMessage()), null);
        }
        return new AreaInspection(availability, anomalies, Sha256.hexOfUtf8(digestInput.toString()));
    }

    /**
     * Lightweight playerdata probe for anchor evidence (N-9): digest over
     * the sorted {@code .dat} file group (name + size + full streaming content
     * hash), never the directory path string.
     */
    static AreaInspection inspectPlayerDataLite(Path worldFolder) {
        Path dir = playerDataDir(worldFolder);
        if (dir == null) {
            return new AreaInspection(StartupClassifier.AreaAvailability.FILE_ABSENT,
                    List.of("playerdata-absent"), null);
        }
        StringBuilder digestInput = new StringBuilder("players|");
        try (Stream<Path> stream = Files.list(dir)) {
            for (Path file : stream.sorted().toList()) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".dat") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                long size = Files.size(file);
                digestInput.append(name).append('|').append(size).append('|')
                        .append(streamingContentSha256(file)).append(';');
            }
        } catch (IOException ex) {
            return new AreaInspection(StartupClassifier.AreaAvailability.UNREADABLE_UNKNOWN,
                    List.of("playerdata-unreadable:" + ex.getMessage()), null);
        }
        return new AreaInspection(StartupClassifier.AreaAvailability.READABLE, List.of(),
                Sha256.hexOfUtf8(digestInput.toString()));
    }

    private static Path playerDataDir(Path worldFolder) {
        if (worldFolder == null) {
            return null;
        }
        // Paper 26.2 world folders are dimension folders; player data lives
        // under the level root (see PlayerDatFileProbe.resolveLevelRoot).
        // The .mca world-folder resolution (worldFoldersByUuid) is unchanged.
        Path levelRoot = PlayerDatFileProbe.resolveLevelRoot(worldFolder);
        Path modern = levelRoot.resolve("players").resolve("data");
        if (Files.isDirectory(modern, LinkOption.NOFOLLOW_LINKS)) {
            return modern;
        }
        Path legacy = levelRoot.resolve("playerdata");
        return Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS) ? legacy : null;
    }

    /** Expired-draft candidates from the Blocks inspection copy (Step 4c input). */
    List<StartupClassifier.ExpiredDraftCandidate> expiredDraftCandidates(
            FuguBlocksConfig config, long nowSec) {
        try (Connection conn = SqliteReadOnlyOpener.openInspectionCopy(
                config.blocksInspectionCopySet())) {
            return expiredDraftCandidates(conn, config.gatewayBlocksRoot(), nowSec);
        } catch (Exception ex) {
            return List.of();
        }
    }

    static List<StartupClassifier.ExpiredDraftCandidate> expiredDraftCandidates(
            Connection conn, Path gatewayRoot, long nowSec) throws SQLException {
        List<String> draftIds = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT draft_id FROM block_drafts WHERE expires_epoch_sec <= ?"
                        + " AND status NOT IN ('cancelled', 'expired') ORDER BY draft_id LIMIT 100")) {
            ps.setLong(1, nowSec);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    draftIds.add(rs.getString(1));
                }
            }
        }
        List<StartupClassifier.ExpiredDraftCandidate> candidates = new ArrayList<>();
        for (String draftId : draftIds) {
            long owned = 0L;
            long storedFinished = 0L;
            Long gatewayExpires = null;
            long unfinishedAssets = 0L;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*),"
                            + " SUM(CASE WHEN status = 'STORED' AND put_phase = 'FINISHED'"
                            + " AND delete_phase = 'OPEN' THEN 1 ELSE 0 END),"
                            + " MIN(gateway_expires_epoch_sec),"
                            + " SUM(CASE WHEN put_phase IN ('SUBMITTED', 'UNKNOWN')"
                            + " OR delete_phase IN ('SUBMITTED', 'UNKNOWN')"
                            + " OR status = 'UNKNOWN' THEN 1 ELSE 0 END)"
                            + " FROM draft_assets WHERE draft_id = ?")) {
                ps.setString(1, draftId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        owned = rs.getLong(1);
                        storedFinished = rs.getLong(2);
                        long exp = rs.getLong(3);
                        gatewayExpires = rs.wasNull() ? null : exp;
                        unfinishedAssets = rs.getLong(4);
                    }
                }
            }
            long unfinishedOrders = 0L;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM block_orders WHERE draft_id = ?"
                            + " AND order_status NOT IN ('DELIVERED', 'FAILED_PRE_SETTLEMENT',"
                            + " 'CANCELLED_PRE_SETTLEMENT', 'CANCELLED_HOLD_RELEASED')")) {
                ps.setString(1, draftId);
                try (ResultSet rs = ps.executeQuery()) {
                    unfinishedOrders = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            long unfinishedGen = 0L;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM generation_requests WHERE draft_id = ? AND status = 'SUBMITTED'")) {
                ps.setString(1, draftId);
                try (ResultSet rs = ps.executeQuery()) {
                    unfinishedGen = rs.next() ? rs.getLong(1) : 0L;
                }
            }
            boolean directoryAbsent = gatewayRoot != null
                    && Files.isDirectory(gatewayRoot, LinkOption.NOFOLLOW_LINKS)
                    && !Files.exists(gatewayRoot.resolve("draft").resolve(draftId),
                            LinkOption.NOFOLLOW_LINKS);
            candidates.add(new StartupClassifier.ExpiredDraftCandidate(
                    draftId, owned, owned > 0 && storedFinished == owned, gatewayExpires, nowSec,
                    directoryAbsent, directoryAbsent,
                    unfinishedOrders + unfinishedGen + unfinishedAssets));
        }
        return List.copyOf(candidates);
    }

    private boolean preflightProved(FuguBlocksConfig config, ExternalWalStore walStore) {
        Path proofPath = config.preflightProofPath();
        if (!Files.isRegularFile(proofPath, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(proofPath)) {
            return false;
        }
        Map<String, Object> proof;
        try {
            Object parsed = BlockWireProtocol.parseStrictJson(
                    Files.readString(proofPath, java.nio.charset.StandardCharsets.UTF_8));
            if (!(parsed instanceof Map<?, ?> raw)) {
                return false;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) raw;
            proof = cast;
        } catch (Exception ex) {
            return false;
        }
        if (!config.configProfileId().equals(proof.get("configProfileId"))) {
            return false;
        }
        boolean passed = Boolean.TRUE.equals(proof.get("passed"))
                || Boolean.TRUE.equals(proof.get("allPassed"))
                || "PASS".equals(proof.get("result"));
        if (!passed) {
            return false;
        }
        try {
            long issuedRestoreGen = longField(proof, "issuedRestoreGen");
            if (issuedRestoreGen != walStore.currentRestoreGen()) {
                return false;
            }
            var seals = ExternalWalStore.restoreSealsOf(walStore.readWalEntriesStrict());
            if (!seals.isEmpty()) {
                var latest = seals.get(seals.size() - 1);
                long minValid = longField(proof, "minValidRestoreAnchorSeq");
                if (minValid < latest.sealSeq()) {
                    return false;
                }
                if (!Objects.equals(proof.get("issuedRestoreSetId"), latest.restoreSetId())) {
                    return false;
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static long longField(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Long n)) {
            throw new IllegalArgumentException("proof field must be an integer: " + key);
        }
        return n;
    }

    // ------------------------------------------------------------------ config flattening

    private Map<String, String> flattenConfig() {
        Map<String, String> flat = new LinkedHashMap<>();
        var section = getConfig();
        for (String path : section.getKeys(true)) {
            Object value = section.get(path);
            if (value == null || value instanceof ConfigurationSection) {
                continue;
            }
            if (value instanceof List<?> list) {
                List<String> parts = new ArrayList<>(list.size());
                for (Object item : list) {
                    parts.add(String.valueOf(item));
                }
                flat.put(path, String.join(",", parts));
            } else {
                flat.put(path, String.valueOf(value));
            }
        }
        return flat;
    }

    // ------------------------------------------------------------------ helpers

    private BlocksDatabase databaseOrNull() {
        return database;
    }

    private void closeDatabaseQuietly() {
        BlocksDatabase db = database;
        database = null;
        if (db != null) {
            try {
                db.close();
            } catch (Exception ignored) {
                // close failure during disable must not mask the halt state
            }
        }
    }

    private void unregisterChannelsQuietly() {
        try {
            var messenger = getServer().getMessenger();
            messenger.unregisterIncomingPluginChannel(this, BlockWireChannel.STUDIO_C2S.channelId(), this);
            messenger.unregisterOutgoingPluginChannel(this, BlockWireChannel.STUDIO_S2C.channelId());
            messenger.unregisterOutgoingPluginChannel(this, BlockWireChannel.META_S2C.channelId());
            messenger.unregisterOutgoingPluginChannel(this, BlockWireChannel.CHUNK_S2C.channelId());
            messenger.unregisterOutgoingPluginChannel(this, BlockWireChannel.DELTA_S2C.channelId());
        } catch (RuntimeException ignored) {
            // Paper unregisters plugin channels automatically on disable
        }
    }

    private String nextTag() {
        return "cmd-" + runTag + "-" + commandSequence.incrementAndGet();
    }

    /**
     * Marshals every Paper world query/effect onto the main thread (P1-3):
     * the VM runs on the writer lane (inside the break coordinator), so each
     * Bukkit call is scheduled to main and awaited there - the writer waits,
     * the main thread never waits.
     */
    static final class MainMarshalingVmWorldPort implements VmWorldPort {
        private final VmWorldPort delegate;
        private final Consumer<Runnable> mainDispatcher;

        MainMarshalingVmWorldPort(VmWorldPort delegate, Consumer<Runnable> mainDispatcher) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
            this.mainDispatcher = Objects.requireNonNull(mainDispatcher, "mainDispatcher");
        }

        private <T> T callMain(Supplier<T> call) {
            boolean primary;
            try {
                primary = Bukkit.isPrimaryThread();
            } catch (Throwable ex) {
                primary = true;
            }
            if (primary) {
                return call.get();
            }
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<T> value = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            mainDispatcher.accept(() -> {
                try {
                    value.set(call.get());
                } catch (Throwable ex) {
                    failure.set(ex);
                } finally {
                    done.countDown();
                }
            });
            boolean completed;
            try {
                completed = done.await(15L, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("VM main-thread segment interrupted", ex);
            }
            if (!completed) {
                throw new IllegalStateException("VM main-thread segment timed out");
            }
            Throwable error = failure.get();
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (error != null) {
                throw new IllegalStateException("VM main-thread segment failed", error);
            }
            return value.get();
        }

        private void runMain(Runnable task) {
            callMain(() -> {
                task.run();
                return null;
            });
        }

        @Override public boolean isChunkLoaded(String w, int x, int z) {
            return callMain(() -> delegate.isChunkLoaded(w, x, z));
        }

        @Override public boolean isWithinWorldBorder(String w, double x, double z) {
            return callMain(() -> delegate.isWithinWorldBorder(w, x, z));
        }

        @Override public boolean isActorAliveOnline(String a) {
            return callMain(() -> delegate.isActorAliveOnline(a));
        }

        @Override public boolean isDay(String w) {
            return callMain(() -> delegate.isDay(w));
        }

        @Override public boolean isRedstonePowered(String w, int x, int y, int z) {
            return callMain(() -> delegate.isRedstonePowered(w, x, y, z));
        }

        @Override public boolean hasPlayerWithinRadius(String w, double x, double y, double z, int r) {
            return callMain(() -> delegate.hasPlayerWithinRadius(w, x, y, z, r));
        }

        @Override public TeleportSafetyEvidence probeTeleport(
                String a, String aw, TeleportDestination d, double dist) {
            return callMain(() -> delegate.probeTeleport(a, aw, d, dist));
        }

        @Override public void sendMessage(String a, String m) {
            runMain(() -> delegate.sendMessage(a, m));
        }

        @Override public void playSound(String w, double x, double y, double z, String s) {
            runMain(() -> delegate.playSound(w, x, y, z, s));
        }

        @Override public void spawnParticle(String w, double x, double y, double z, String p) {
            runMain(() -> delegate.spawnParticle(w, x, y, z, p));
        }

        @Override public void applyEffect(String a, String e, int amp, int dur) {
            runMain(() -> delegate.applyEffect(a, e, amp, dur));
        }

        @Override public void launchActor(String a, double s) {
            runMain(() -> delegate.launchActor(a, s));
        }

        @Override public void teleportActor(String a, TeleportDestination d) {
            runMain(() -> delegate.teleportActor(a, d));
        }

        @Override public void glowCell(String w, int x, int y, int z, int t) {
            runMain(() -> delegate.glowCell(w, x, y, z, t));
        }

        @Override public boolean requestBreakSelf(String w, int x, int y, int z, String a) {
            return callMain(() -> delegate.requestBreakSelf(w, x, y, z, a));
        }
    }

    /** Chat command backend: read-only queries stay read-only; writes delegate to the same DB state machines. */
    private final class PaperCommandPort implements FuguBlocksCommand.Port {

        @Override
        public dev.fugu.blocks.model.GateState gateState() {
            return runtime == null ? dev.fugu.blocks.model.GateState.HALTED : runtime.gateState();
        }

        @Override
        public List<String> statusLines() {
            return runtime.statusLines();
        }

        @Override
        public String drain(String actorUuidOrNull) {
            var gate = runtime.drain();
            return "ドレイン開始 gate=" + gate;
        }

        @Override
        public String inspect(String worldName, int x, int y, int z) {
            var world = Bukkit.getWorld(worldName);
            if (world == null) {
                return "world not found: " + worldName;
            }
            BlocksDatabase db = database;
            if (db == null) {
                return "DB not promoted";
            }
            try {
                synchronized (db) {
                    Connection conn = db.connection();
                    try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT placement_id, placement_gen, block_def_id, cell_state"
                                    + " FROM placed_blocks WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?")) {
                        ps.setString(1, world.getUID().toString());
                        ps.setInt(2, x);
                        ps.setInt(3, y);
                        ps.setInt(4, z);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) {
                                return "カスタムブロックはありません (" + worldName + " " + x + "," + y + "," + z + ")";
                            }
                            return "placement=" + rs.getString(1) + " gen=" + rs.getLong(2)
                                    + " def=" + rs.getString(3) + " state=" + rs.getString(4);
                        }
                    }
                }
            } catch (SQLException ex) {
                return "inspect failed: " + ex.getMessage();
            }
        }

        @Override
        public String quarantineResult(String actorUuidOrNull) {
            return "quarantine は別承認の静止保全でのみ実行します（このコマンドでは書込しません）";
        }

        @Override
        public List<String> ordersLines(String actorUuidOrNull, boolean adminView) {
            BlocksDatabase db = database;
            if (db == null) {
                return List.of("DB not promoted");
            }
            List<String> lines = new ArrayList<>();
            try {
                synchronized (db) {
                    Connection conn = db.connection();
                    String sql = adminView
                            ? "SELECT order_id, order_kind, order_status, buyer_uuid FROM block_orders"
                                    + " ORDER BY created_epoch_sec DESC LIMIT 20"
                            : "SELECT order_id, order_kind, order_status, buyer_uuid FROM block_orders"
                                    + " WHERE buyer_uuid = ? ORDER BY created_epoch_sec DESC LIMIT 20";
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        if (!adminView) {
                            ps.setString(1, actorUuidOrNull);
                        }
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                lines.add(rs.getString(1) + " " + rs.getString(2) + " "
                                        + rs.getString(3) + " buyer=" + rs.getString(4));
                            }
                        }
                    }
                }
            } catch (SQLException ex) {
                return List.of("orders read failed: " + ex.getMessage());
            }
            return lines.isEmpty() ? List.of("注文はありません") : List.copyOf(lines);
        }

        @Override
        public FuguBlocksCommand.DeleteReceipt generalDelete(
                String actorUuid, String blockDefId, long baseRev) {
            try {
                studioPort.generalDeleteFromCommand(actorUuid, blockDefId, baseRev, nextTag());
                return FuguBlocksCommand.DeleteReceipt.ok("def=" + blockDefId);
            } catch (OrderRejectedException ex) {
                return FuguBlocksCommand.DeleteReceipt.refused(ex.errorCode().name());
            }
        }

        @Override
        public FuguBlocksCommand.DeleteReceipt adminTombstone(
                String actorUuidOrNull, String blockDefId, Long expectedRevision) {
            try {
                String detail = studioPort.adminTombstone(
                        actorUuidOrNull == null ? "console" : actorUuidOrNull,
                        blockDefId, expectedRevision, nextTag());
                return FuguBlocksCommand.DeleteReceipt.ok(detail);
            } catch (OrderRejectedException ex) {
                return FuguBlocksCommand.DeleteReceipt.refused(ex.errorCode().name());
            }
        }

        @Override
        public String claim(String actorUuid, String orderId) {
            studioPort.claimFromCommand(actorUuid, orderId, nextTag());
            return "claim 受付: " + orderId;
        }

        @Override
        public String useCommand(String commandName, String actorUuid, String[] args) {
            String sub = args.length == 0 ? "" : args[0].toLowerCase(java.util.Locale.ROOT);
            try {
                if ("blockgen".equals(commandName)) {
                    return blockgen(actorUuid, sub, args);
                }
                return blockstudio(actorUuid, sub, args);
            } catch (OrderRejectedException ex) {
                return "拒否: " + ex.errorCode()
                        + (ex.detail() == null ? "" : " (" + ex.detail() + ")");
            }
        }

        private String blockgen(String actorUuid, String sub, String[] args) {
            return switch (sub) {
                case "create" -> {
                    if (args.length < 3) {
                        yield "使い方: /blockgen create <16|32|64> <表示名>";
                    }
                    int edge = parseInt(args[1]);
                    String draftId = studioPort.createDraftFromCommand(
                            actorUuid, edge, joinTail(args, 2), nextTag());
                    yield "ドラフト作成: " + draftId;
                }
                case "discard", "undo", "redo" -> {
                    if (args.length < 4) {
                        yield "使い方: /blockgen " + sub + " <draftId> <baseRev> <processingGen>";
                    }
                    String draftId = args[1];
                    long baseRev = parseLong(args[2]);
                    long gen = parseLong(args[3]);
                    if ("discard".equals(sub)) {
                        studioPort.discardFromCommand(actorUuid, draftId, baseRev, gen, nextTag());
                    } else if ("undo".equals(sub)) {
                        studioPort.undoFromCommand(actorUuid, draftId, baseRev, gen, nextTag());
                    } else {
                        studioPort.redoFromCommand(actorUuid, draftId, baseRev, gen, nextTag());
                    }
                    yield sub + " 完了: " + draftId;
                }
                case "edit", "script" -> "編集・スクリプト保存は Companion のブロックスタジオから実行してください";
                default -> "未知のサブコマンドです: " + sub;
            };
        }

        private String blockstudio(String actorUuid, String sub, String[] args) {
            return switch (sub) {
                case "quote" -> {
                    if (args.length < 4) {
                        yield "使い方: /blockstudio quote <orderKind> <draftId|blockDefId> <baseRev>";
                    }
                    var kind = BlockOrderKind.fromWireName(args[1]);
                    long baseRev = parseLong(args[3]);
                    String quoted = studioPort.quoteFromCommand(
                            actorUuid, kind, args[2], baseRev, nextTag());
                    yield "見積作成: " + quoted;
                }
                case "publish" -> {
                    requireArgs(args, 4, "使い方: /blockstudio publish <blockDefId> <baseRev> <priceMinor>");
                    studioPort.publishFromCommand(actorUuid, args[1], parseLong(args[2]), parseLong(args[3]));
                    yield "公開しました: " + args[1];
                }
                case "unpublish" -> {
                    requireArgs(args, 3, "使い方: /blockstudio unpublish <blockDefId> <baseRev>");
                    studioPort.unpublishFromCommand(actorUuid, args[1], parseLong(args[2]));
                    yield "非公開化しました: " + args[1];
                }
                case "price" -> {
                    requireArgs(args, 5, "使い方: /blockstudio price <blockDefId> <baseRev> <priceMinor> <PUBLIC|PRIVATE>");
                    studioPort.setPriceFromCommand(
                            actorUuid, args[1], parseLong(args[2]), parseLong(args[3]), args[4], nextTag());
                    yield "価格を変更しました: " + args[1];
                }
                default -> "未知のサブコマンドです: " + sub;
            };
        }

        private static void requireArgs(String[] args, int count, String usage) {
            if (args.length < count) {
                throw new OrderRejectedException(
                        dev.fugu.contracts.blocks.CustomBlockErrorCode.INVALID_ARGUMENT, null);
            }
        }

        private static int parseInt(String text) {
            try {
                return Integer.parseInt(text);
            } catch (RuntimeException ex) {
                throw new OrderRejectedException(
                        dev.fugu.contracts.blocks.CustomBlockErrorCode.INVALID_ARGUMENT, null);
            }
        }

        private static long parseLong(String text) {
            try {
                return Long.parseLong(text);
            } catch (RuntimeException ex) {
                throw new OrderRejectedException(
                        dev.fugu.contracts.blocks.CustomBlockErrorCode.INVALID_ARGUMENT, null);
            }
        }

        private static String joinTail(String[] args, int from) {
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < args.length; i++) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append(args[i]);
            }
            return sb.toString();
        }
    }
}

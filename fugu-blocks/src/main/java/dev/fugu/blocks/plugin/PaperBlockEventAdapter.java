package dev.fugu.blocks.plugin;

import dev.fugu.blocks.codec.ChunkPdcCodec;
import dev.fugu.blocks.compat.OptionalPluginPresence;
import dev.fugu.blocks.compat.ProtectionQuery;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.GateState;
import dev.fugu.blocks.net.DbStudioActionPort;
import dev.fugu.blocks.sync.ChunkKey;
import dev.fugu.blocks.sync.ChunkSubscriberSession;
import dev.fugu.blocks.vm.BlockScriptVm;
import dev.fugu.blocks.vm.OnBreakScriptCoordinator;
import dev.fugu.blocks.world.EventFlowTimingTuple;
import dev.fugu.blocks.world.ImmutableCustomBlockService;
import dev.fugu.blocks.world.MonotonicOrder;
import dev.fugu.blocks.world.PhysicalBlockAuthority;
import dev.fugu.blocks.world.PhysicalEvidence;
import dev.fugu.blocks.world.PlayerPhysicalEvidence;
import dev.fugu.blocks.world.RegionMcaFileReader;
import dev.fugu.blocks.world.RegionMcaProof;
import dev.fugu.blocks.world.TombstoneStoneEvidence;
import dev.fugu.blocks.world.UnmannedPistonEvidence;
import dev.fugu.blocks.world.WorldCell;
import dev.fugu.blocks.world.WorldProtectionListenerSupport;
import dev.fugu.contracts.blocks.BlockCapability;
import dev.fugu.contracts.blocks.BlockLifecycleState;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockScriptAst;
import dev.fugu.contracts.codec.CanonicalJson;
import dev.fugu.contracts.codec.Sha256;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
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
import org.bukkit.event.player.PlayerChangedWorldEvent;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Thin Paper event bridge (B-233b design 1.2/2.4): {@code LOW} handlers ask
 * {@link WorldProtectionListenerSupport} before any reservation exists
 * (denied/unknown cancels pre-effect), {@code HIGHEST} handlers re-check the
 * runtime gate and absolute custom-cell ownership, chunk load/unload drives
 * per-connection {@code ChunkSyncManager} subscriptions, and
 * {@link PluginEnableEvent} re-runs the coexistence classification so a
 * late-enabled denied plugin halts everything at once.
 *
 * <p>Physical delegation (P1-2/P1-3): the HIGHEST handlers capture only
 * main-thread facts (PDC identity, coordinates, tick, liveness booleans) and
 * dispatch the durable work to the single writer executor — custom PLACE
 * goes through {@link PhysicalBlockAuthority} begin/observed/commit, custom
 * BREAK through boundary-1 + DROP + {@link OnBreakScriptCoordinator}, and
 * MOVABLE custom PISTON moves through begin/commit. The vanilla effect is
 * not cancelled for routed custom operations (the block really changes, the
 * authority records it); gate-closed / protected / IMMOVABLE piston cells
 * cancel fail-closed. No SQLite runs on the main thread from here. Every
 * physical finalize publishes its checkpoint + external WAL row through the
 * anchor port right after its authority transaction commits.
 */
public final class PaperBlockEventAdapter implements Listener {

    private static final NamespacedKey BLOCK_DEF_ID_KEY =
            NamespacedKey.fromString("fugu_blocks:block_def_id");
    private static final NamespacedKey BLOCK_REV_KEY =
            NamespacedKey.fromString("fugu_blocks:block_rev");

    private final JavaPlugin plugin;
    private final FuguBlocksRuntime runtime;
    private final dev.fugu.blocks.net.BlocksWireRouter router;
    private final Supplier<Map<String, OptionalPluginPresence>> presenceSupplier;
    private final Set<String> protectedWorlds;
    private final PhysicalBlockAuthority authority;
    private final OnBreakScriptCoordinator breakCoordinator;
    private final Executor writerExecutor;
    private final DbStudioActionPort.AnchorPublishPort anchorPort;
    private final Supplier<BlocksDatabase> databaseSupplier;
    private final Runnable afterCommit;
    private final LongSupplier nowEpochMs;
    private final PlayerDatFileProbe datProbe = new PlayerDatFileProbe();
    private final Map<String, AtomicLong> subscriptionSequences = new ConcurrentHashMap<>();
    private final Map<String, Set<ChunkKey>> pendingChunks = new ConcurrentHashMap<>();
    private final Map<String, Map<ChunkKey, ChunkSubscriberSession.SessionKey>> activeSessions =
            new ConcurrentHashMap<>();
    private final AtomicLong physicalSequence = new AtomicLong(0L);
    /**
     * Round 7 P1: per-instance run tag (24 hex chars) embedded in every
     * durable ID derived from {@link #physicalSequence}. Without it a
     * restart resets the sequence to 0 and the first post-restart
     * operation reissues an intent/boundary/fence/placement/attempt ID
     * that already exists in the DB, halting fail-closed at once.
     */
    private final String runTag = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
    /**
     * Round 4 P1-1: main-thread pulse-ownership cache predicate. The default
     * (unwired) is fail-closed {@code true} (every cell treated as pulse-owned);
     * production wires {@link PaperVmPulsePort#isCellPulseOwnedCached} from
     * {@code FuguBlocksPlugin.registerPaperSurfaces}. The HIGHEST break handler
     * evaluates only this predicate — no SQLite read on the main thread. The
     * writer lane re-checks the durable ledger via
     * {@link #breakBlockedByActivePulseAt} before any commit.
     */
    private volatile Predicate<WorldCell> activePulseCellPredicate = cell -> true;
    /** Round 4 P2-4: ON_INTERACT script VM (writer-lane execution port), wired at startup. */
    private volatile BlockScriptVm scriptVm;

    public PaperBlockEventAdapter(
            JavaPlugin plugin, FuguBlocksRuntime runtime,
            dev.fugu.blocks.net.BlocksWireRouter router,
            Supplier<Map<String, OptionalPluginPresence>> presenceSupplier,
            Set<String> protectedWorlds) {
        this(plugin, runtime, router, presenceSupplier, protectedWorlds,
                null, null, null, null, null, null, System::currentTimeMillis);
    }

    public PaperBlockEventAdapter(
            JavaPlugin plugin, FuguBlocksRuntime runtime,
            dev.fugu.blocks.net.BlocksWireRouter router,
            Supplier<Map<String, OptionalPluginPresence>> presenceSupplier,
            Set<String> protectedWorlds,
            PhysicalBlockAuthority authority,
            OnBreakScriptCoordinator breakCoordinator,
            Executor writerExecutor,
            DbStudioActionPort.AnchorPublishPort anchorPort,
            Supplier<BlocksDatabase> databaseSupplier,
            Runnable afterCommit,
            LongSupplier nowEpochMs) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.router = Objects.requireNonNull(router, "router");
        this.presenceSupplier = Objects.requireNonNull(presenceSupplier, "presenceSupplier");
        this.protectedWorlds = protectedWorlds == null ? Set.of() : Set.copyOf(protectedWorlds);
        this.authority = authority;
        this.breakCoordinator = breakCoordinator;
        this.writerExecutor = writerExecutor;
        this.anchorPort = anchorPort;
        this.databaseSupplier = databaseSupplier;
        this.afterCommit = afterCommit;
        this.nowEpochMs = nowEpochMs == null ? System::currentTimeMillis : nowEpochMs;
    }

    private boolean physicalWired() {
        return authority != null && writerExecutor != null && anchorPort != null && databaseSupplier != null;
    }

    /** Round 4 P1-1: wires the in-memory active-pulse cache (null restores fail-closed {@code true}). */
    public void setActivePulseCellPredicate(Predicate<WorldCell> predicate) {
        this.activePulseCellPredicate = predicate == null ? cell -> true : predicate;
    }

    /** Round 4 P2-4: wires the ON_INTERACT script VM executed on the writer lane. */
    public void setBlockScriptVm(BlockScriptVm vm) {
        this.scriptVm = vm;
    }

    /** Round 7 P1: this instance's per-run durable-ID tag (24 hex chars). */
    String runTag() {
        return runTag;
    }

    /** Round 7 P1: run-unique PLACE intent ID for one physical sequence value. */
    String placeIntentId(long seq) {
        return "intent-place-" + runTag + "-" + seq;
    }

    /** Round 7 P1: run-unique placed-row ID for one physical sequence value. */
    String placePlacementId(long seq) {
        return "pl-place-" + runTag + "-" + seq;
    }

    /** Round 7 P1: run-unique BREAK intent ID for one physical sequence value. */
    String breakIntentId(long seq) {
        return "intent-break-" + runTag + "-" + seq;
    }

    /** Round 7 P1: run-unique break-script attempt ID for one physical sequence value. */
    String brkAttemptId(long seq) {
        return "brk-attempt-" + runTag + "-" + seq;
    }

    /** Round 7 P1: run-unique PISTON intent ID for one physical sequence value. */
    String pistonIntentId(long seq) {
        return "intent-piston-" + runTag + "-" + seq;
    }

    /** Round 7 P1: run-unique tombstone-stone intent ID for one physical sequence value. */
    String tombstoneIntentId(long seq) {
        return "intent-tombstone-" + runTag + "-" + seq;
    }

    /**
     * Round 4 P1-1: main-thread pulse-ownership judgement. Evaluates only the
     * cached predicate — zero SQLite access — so {@code onBreakHighest} never
     * blocks the main thread on a synchronous DB read.
     */
    boolean isPulseOwnedOnMain(WorldCell cell) {
        return isPulseOwnedOnMain(activePulseCellPredicate, cell);
    }

    /**
     * Pure form of {@link #isPulseOwnedOnMain(WorldCell)} for tests: a null
     * (unwired) predicate is fail-closed {@code true}; otherwise the verdict is
     * exactly {@code predicate.test(cell)} — no DB is touched either way.
     */
    static boolean isPulseOwnedOnMain(Predicate<WorldCell> predicate, WorldCell cell) {
        return predicate == null || predicate.test(cell);
    }

    // ------------------------------------------------------------------ LOW protection

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onPlaceLow(BlockPlaceEvent event) {
        if (shouldCancelBeforeReservation(event.getBlockPlaced())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onBreakLow(BlockBreakEvent event) {
        if (shouldCancelBeforeReservation(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onPistonExtendLow(BlockPistonExtendEvent event) {
        if (gateClosed()
                || shouldCancelBeforeReservation(event.getBlock())
                || event.getBlocks().stream().anyMatch(this::shouldCancelBeforeReservation)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onPistonRetractLow(BlockPistonRetractEvent event) {
        if (gateClosed()
                || shouldCancelBeforeReservation(event.getBlock())
                || event.getBlocks().stream().anyMatch(this::shouldCancelBeforeReservation)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onEntityExplodeLow(EntityExplodeEvent event) {
        if (gateClosed()) {
            event.setCancelled(true);
            return;
        }
        event.blockList().removeIf(block -> isProtectedWorld(block.getWorld())
                || isCustomCell(block) || shouldCancelBeforeReservation(block));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onBlockExplodeLow(BlockExplodeEvent event) {
        if (gateClosed()) {
            event.setCancelled(true);
            return;
        }
        event.blockList().removeIf(block -> isProtectedWorld(block.getWorld())
                || isCustomCell(block) || shouldCancelBeforeReservation(block));
    }

    // ------------------------------------------------------------------ HIGHEST gate / ownership + delegation

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlaceHighest(BlockPlaceEvent event) {
        // Round 3 P1-3: another plugin already cancelled this event — never start
        // the physical flow for an effect that will not happen.
        if (shouldSkipAlreadyCancelled(event.isCancelled())) {
            return;
        }
        if (gateClosed() || isProtectedWorld(event.getBlockPlaced().getWorld())) {
            event.setCancelled(true);
            return;
        }
        if (!physicalWired()) {
            return;
        }
        CapturedPlace captured = capturePlace(event);
        if (captured == null) {
            return; // vanilla (non-custom) placement: nothing to delegate
        }
        if (!dispatchWriter(() -> placeFlow(captured))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBreakHighest(BlockBreakEvent event) {
        // Round 3 P1-3: another plugin already cancelled this event — never start
        // the physical flow for an effect that will not happen.
        if (shouldSkipAlreadyCancelled(event.isCancelled())) {
            return;
        }
        if (gateClosed() || isProtectedWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
            return;
        }
        var entry = customEntry(event.getBlock());
        if (entry == null) {
            return; // vanilla break: proceeds untouched
        }
        // Round 3 P2-2: a TOMBSTONE_PENDING cell is stone-owned by the
        // TOMBSTONE_STONE authority path. Cancel the raw break (no drop, no
        // commitBreakOnce) but dispatch the production stone replacement on the
        // writer lane so the cell actually becomes vanilla stone (no dead end,
        // no HALT). QUARANTINED cells stay plain fail-closed cancels.
        if (isTombstonePendingCell(entry.cellState())) {
            event.setCancelled(true);
            if (physicalWired()) {
                World tombstoneWorld = event.getBlock().getWorld();
                // Round 4 P2-3: capture every Bukkit world identity value on the
                // main thread; the writer lane must never call world getters.
                String worldUuid = tombstoneWorld.getUID().toString();
                String worldKey = tombstoneWorld.getKey().toString();
                Path worldFolder = tombstoneWorld.getWorldFolder().toPath();
                int bx = event.getBlock().getX();
                int by = event.getBlock().getY();
                int bz = event.getBlock().getZ();
                String actorUuid = event.getPlayer().getUniqueId().toString();
                if (!dispatchWriter(() -> executeTombstoneStone(
                        tombstoneWorld, worldUuid, worldKey, worldFolder, bx, by, bz, actorUuid))) {
                    plugin.getLogger().warning("[FuguBlocks] tombstone stone dispatch rejected cell="
                            + bx + "," + by + "," + bz);
                }
            }
            return;
        }
        // Round 2 N-3: a QUARANTINED cell must never enter commitBreakOnce
        // (which requires ACTIVE and would HALT the runtime from the writer catch).
        if (breakBlockedByCellState(entry.cellState())) {
            event.setCancelled(true);
            return;
        }
        if (!physicalWired()) {
            event.setCancelled(true);
            return;
        }
        // Round 4 P1-1: pulse-owned cells (active_redstone_pulses row in
        // RESERVING/PREPARED/POWERED/EXTENDING/RESTORING/UNKNOWN) must never enter
        // the break commit, which rejects pulse-owned cells and would HALT from the
        // writer catch. On this main thread the verdict comes ONLY from the
        // in-memory cache predicate (zero SQLite); the writer lane re-checks the
        // durable ledger in breakFlow before any commit.
        WorldCell breakCell = new WorldCell(
                event.getBlock().getWorld().getUID().toString(),
                event.getBlock().getX(), event.getBlock().getY(), event.getBlock().getZ());
        if (isPulseOwnedOnMain(breakCell)) {
            event.setCancelled(true);
            return;
        }
        // Routed custom break: suppress the vanilla host-material drop (the
        // DROP boundary owns drops) but let the block itself break, then the
        // writer lane records boundary 1 through PhysicalBlockAuthority.
        event.setDropItems(false);
        CapturedBreak captured = captureBreak(event, entry);
        if (!dispatchWriter(() -> breakFlow(captured))) {
            event.setCancelled(true);
        }
    }

    /**
     * Round 4 P2-4: production {@code ON_INTERACT} VM entry. Every skip
     * condition is decided from in-memory/main-thread facts with zero DB reads;
     * only a main-hand right-click on an ACTIVE custom cell with a wired VM
     * dispatches to the writer lane, where {@link #interactFlow} reads the def
     * script/physics and executes the VM (failures warn, never HALT).
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteractHighest(PlayerInteractEvent event) {
        Block clicked = event.getClickedBlock();
        var entry = clicked == null ? null : customEntry(clicked);
        if (shouldSkipInteract(
                event.useInteractedBlock() == Event.Result.DENY,
                event.getAction(),
                event.getHand(),
                clicked != null,
                gateClosed(),
                clicked != null && isProtectedWorld(clicked.getWorld()),
                entry != null,
                entry == null ? null : entry.cellState(),
                scriptVm != null)) {
            return;
        }
        // Main-thread capture of plain values only; DB + VM run on the writer lane.
        Player player = event.getPlayer();
        World world = clicked.getWorld();
        var snap = entry.snapshot();
        var def = runtime.customBlockService().currentSnapshot().definitionsById().get(snap.blockDefId());
        CapturedInteract captured = new CapturedInteract(
                player.getUniqueId().toString(), player.getName(),
                world.getUID().toString(), world.getName(),
                clicked.getX(), clicked.getY(), clicked.getZ(),
                snap.blockDefId(), entry.placementId(), entry.placementGen(), snap.revision(),
                def == null ? null : def.creatorUuid(),
                def == null ? null : def.visibility().name(),
                def == null ? null : def.lifecycleState(),
                def == null ? null : def.physics(),
                entry.cellState(),
                Bukkit.getCurrentTick(), physicalSequence.incrementAndGet(),
                player.isSneaking(), clicked.isBlockPowered(),
                player.isOnline() && !player.isDead(),
                world.isChunkLoaded(clicked.getX() >> 4, clicked.getZ() >> 4),
                world.getWorldBorder().isInside(
                        new Location(world, clicked.getX(), clicked.getY(), clicked.getZ())),
                player.getWorld().equals(world));
        if (!dispatchWriter(() -> interactFlow(captured))) {
            plugin.getLogger().warning("[FuguBlocks] interact dispatch rejected cell=" + captured.cell());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPistonExtendHighest(BlockPistonExtendEvent event) {
        onPistonHighest(event, UnmannedPistonEvidence.ActionKind.EXTEND);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPistonRetractHighest(BlockPistonRetractEvent event) {
        onPistonHighest(event, UnmannedPistonEvidence.ActionKind.RETRACT);
    }

    private void onPistonHighest(
            org.bukkit.event.block.BlockPistonEvent event, UnmannedPistonEvidence.ActionKind kind) {
        // Round 3 P1-3: another plugin already cancelled this event — never start
        // the physical flow for an effect that will not happen.
        if (shouldSkipAlreadyCancelled(event.isCancelled())) {
            return;
        }
        if (gateClosed() || isProtectedWorld(event.getBlock().getWorld())) {
            event.setCancelled(true);
            return;
        }
        List<Block> blocks = pistonBlocks(event);
        boolean anyCustom = blocks.stream().anyMatch(this::isCustomCell);
        if (!anyCustom) {
            return; // vanilla piston move: proceeds untouched
        }
        if (!physicalWired()) {
            event.setCancelled(true);
            return;
        }
        CapturedPiston captured = capturePiston(event, kind, blocks);
        if (captured == null) {
            event.setCancelled(true); // IMMOVABLE custom policy or incomplete facts: protect
            return;
        }
        if (!dispatchWriter(() -> pistonFlow(captured))) {
            event.setCancelled(true);
        }
    }

    private boolean dispatchWriter(Runnable task) {
        try {
            writerExecutor.execute(task);
            return true;
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("[FuguBlocks] writer queue rejected physical delegation: "
                    + ex.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------------ main-thread captures

    private record CapturedPlace(
            String actorUuid, int handSlot, String itemTypeKey, int itemAmount,
            String blockDefId, long blockRev, String blockData,
            String worldUuid, String worldName, String worldKey, Path worldFolder,
            WorldCell cell, int stateIndex, long tick, long seq) {}

    private record CapturedBreak(
            String actorUuid, int handSlot, boolean creative,
            String worldUuid, String worldName, String worldKey, Path worldFolder,
            WorldCell cell, String placementId, long placementGen, String blockDefId,
            long defRevision, String hostMaterialKey, String expectedBlockData, int stateIndex,
            BlockPhysicsSpec physics, String visibility, String lifecycleState,
            boolean actorAliveOnline, boolean chunkLoaded, boolean withinBorder, boolean sameWorld,
            long tick, long seq, String cellState) {}

    private record CapturedMove(
            WorldCell from, WorldCell to, String placementId, long placementGen,
            String blockDefId, long defRevision, String hostMaterialKey,
            String expectedBlockData, int stateIndex) {}

    private record CapturedPiston(
            WorldCell pistonCell, String direction, UnmannedPistonEvidence.ActionKind actionKind,
            long pistonExecGen, List<CapturedMove> moves, Path worldFolder, long tick, long seq) {}

    /** Round 4 P2-4: plain main-thread values for one ON_INTERACT dispatch (no Bukkit refs). */
    private record CapturedInteract(
            String actorUuid, String actorName, String worldUuid, String worldName,
            int x, int y, int z,
            String blockDefId, String placementId, long placementGen, long placedDefRevision,
            String creatorUuid, String visibility, BlockLifecycleState lifecycleState,
            BlockPhysicsSpec physics, String cellState,
            long tick, long seq, boolean sneaking, boolean redstonePowered,
            boolean actorAliveOnline, boolean chunkLoaded, boolean withinBorder, boolean sameWorld) {
        WorldCell cell() {
            return new WorldCell(worldUuid, x, y, z);
        }
    }

    private CapturedPlace capturePlace(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        if (item == null || item.getItemMeta() == null) {
            return null;
        }
        var pdc = item.getItemMeta().getPersistentDataContainer();
        String defId = BLOCK_DEF_ID_KEY == null ? null : pdc.get(BLOCK_DEF_ID_KEY, PersistentDataType.STRING);
        if (defId == null || defId.isBlank()) {
            return null;
        }
        Integer rev = BLOCK_REV_KEY == null ? null : pdc.get(BLOCK_REV_KEY, PersistentDataType.INTEGER);
        Block block = event.getBlockPlaced();
        World world = block.getWorld();
        Player player = event.getPlayer();
        var snapshot = runtime.customBlockService().currentSnapshot();
        var def = snapshot.definitionsById().get(defId);
        if (def == null) {
            return null; // unknown definition: not a routed custom placement
        }
        return new CapturedPlace(
                player.getUniqueId().toString(), player.getInventory().getHeldItemSlot(),
                item.getType().getKey().toString(), item.getAmount(),
                defId, rev == null ? 1L : rev.longValue(),
                block.getBlockData().getAsString(),
                world.getUID().toString(), world.getName(), world.getKey().toString(),
                world.getWorldFolder().toPath(),
                new WorldCell(world.getUID().toString(), block.getX(), block.getY(), block.getZ()),
                0, Bukkit.getCurrentTick(), physicalSequence.incrementAndGet());
    }

    private CapturedBreak captureBreak(BlockBreakEvent event, ImmutableCustomBlockService.PlacedEntry entry) {
        Block block = event.getBlock();
        World world = block.getWorld();
        Player player = event.getPlayer();
        var snap = entry.snapshot();
        var def = runtime.customBlockService().currentSnapshot().definitionsById().get(snap.blockDefId());
        boolean alive = player.isOnline() && !player.isDead();
        boolean chunkLoaded = world.isChunkLoaded(block.getX() >> 4, block.getZ() >> 4);
        boolean withinBorder = world.getWorldBorder().isInside(
                new Location(world, block.getX(), block.getY(), block.getZ()));
        boolean sameWorld = player.getWorld().equals(world);
        return new CapturedBreak(
                player.getUniqueId().toString(), player.getInventory().getHeldItemSlot(),
                player.getGameMode() == GameMode.CREATIVE,
                world.getUID().toString(), world.getName(), world.getKey().toString(),
                world.getWorldFolder().toPath(),
                new WorldCell(world.getUID().toString(), block.getX(), block.getY(), block.getZ()),
                entry.placementId(), entry.placementGen(), snap.blockDefId(),
                snap.revision(), snap.hostMaterialKey(), block.getBlockData().getAsString(),
                snap.stateIndex(),
                def == null ? null : def.physics(),
                def == null ? "PRIVATE" : def.visibility().name(),
                def == null ? "ACTIVE" : def.lifecycleState().name(),
                alive, chunkLoaded, withinBorder, sameWorld,
                Bukkit.getCurrentTick(), physicalSequence.incrementAndGet(), entry.cellState());
    }

    private static List<Block> pistonBlocks(org.bukkit.event.block.BlockPistonEvent event) {
        if (event instanceof BlockPistonExtendEvent extend) {
            return extend.getBlocks();
        }
        if (event instanceof BlockPistonRetractEvent retract) {
            return retract.getBlocks();
        }
        return List.of();
    }

    private CapturedPiston capturePiston(
            org.bukkit.event.block.BlockPistonEvent event, UnmannedPistonEvidence.ActionKind kind,
            List<Block> blocks) {
        Block piston = event.getBlock();
        World world = piston.getWorld();
        var face = event.getDirection();
        List<CapturedMove> moves = new ArrayList<>();
        for (Block block : blocks) {
            var entry = customEntry(block);
            if (entry == null) {
                continue; // vanilla filler block in the same move: not authority-owned
            }
            var snap = entry.snapshot();
            var def = runtime.customBlockService().currentSnapshot()
                    .definitionsById().get(snap.blockDefId());
            if (def == null || def.physics().pistonPolicy() != BlockPistonPolicy.MOVABLE) {
                return null; // IMMOVABLE custom block: caller cancels fail-closed
            }
            if (!"ACTIVE".equals(entry.cellState())) {
                return null; // stone-waiting/quarantined source: caller cancels fail-closed
            }
            WorldCell from = new WorldCell(world.getUID().toString(), block.getX(), block.getY(), block.getZ());
            WorldCell to = new WorldCell(world.getUID().toString(),
                    block.getX() + face.getModX(), block.getY() + face.getModY(), block.getZ() + face.getModZ());
            moves.add(new CapturedMove(from, to, entry.placementId(), entry.placementGen(),
                    snap.blockDefId(), snap.revision(), snap.hostMaterialKey(),
                    block.getBlockData().getAsString(), snap.stateIndex()));
        }
        if (moves.isEmpty()) {
            return null;
        }
        long seq = physicalSequence.incrementAndGet();
        return new CapturedPiston(
                new WorldCell(world.getUID().toString(), piston.getX(), piston.getY(), piston.getZ()),
                face.name(), kind, Math.max(1L, seq), List.copyOf(moves),
                world.getWorldFolder().toPath(),
                Bukkit.getCurrentTick(), seq);
    }

    // ------------------------------------------------------------------ writer-lane flows

    /**
     * Round 5 P1: releases a stale {@code COMMITTED_AWAITING_ANCHOR} short fence
     * blocking {@code cell} when its bound boundary is independently proved in
     * the external WAL. The fence read is a short transaction inside
     * {@link PhysicalBlockAuthority#findBlockingShortTermFence(WorldCell)}; the
     * {@link DbStudioActionPort.AnchorPublishPort#isExternallyCommitted(String)}
     * proof runs strictly outside that read transaction, and the fence is
     * released only on a proved {@code true}.
     */
    private void releaseProvenAwaitingFenceBeforeBegin(WorldCell cell) throws SQLException {
        if (anchorPort == null || authority == null) {
            return;
        }
        var fenceOpt = authority.findBlockingShortTermFence(cell);
        if (fenceOpt.isEmpty()) {
            return;
        }
        var fence = fenceOpt.get();
        if (!ShortFenceGate.STATE_AWAITING.equals(fence.fenceState())
                || fence.boundBoundaryId() == null) {
            return;
        }
        // TX outside: findBlockingShortTermFence has returned (its read TX closed).
        if (anchorPort.isExternallyCommitted(fence.boundBoundaryId())) {
            releaseFenceWithCheckpoint(fence.fenceId());
        }
    }

    private void placeFlow(CapturedPlace c) {
        String intentId = placeIntentId(c.seq());
        String boundaryId = "phys-place:" + intentId;
        boolean committed = false;
        try {
            releaseProvenAwaitingFenceBeforeBegin(c.cell());
            publishCheckpointOnly(boundaryId, 1L, "PRE_BOUNDARY", null, "WORLD_PHYSICAL", c.blockDefId());
            String nonce = "nonce-" + intentId;
            var probe = datProbe.probe(c.worldFolder(), c.actorUuid());
            String liveVer = probe.fileSha256() != null ? probe.fileSha256()
                    : Sha256.hexOfUtf8("absent:" + c.actorUuid() + ":" + intentId);
            var req = new PhysicalBlockAuthority.PlaceRequest(
                    intentId, boundaryId, c.actorUuid(), nonce, c.cell(), c.worldKey(), c.blockDefId(),
                    expectedJson(c.blockDefId(), c.blockData()), "{\"op\":\"PLACE\"}", liveVer,
                    "fence-" + intentId, nowSec(), nowMs());
            var reservation = authority.beginPlace(req);
            publishCheckpointOnly(boundaryId, 2L, "INTERMEDIATE_UPDATE", null,
                    "WORLD_PHYSICAL", c.blockDefId());
            authority.markPlaceWorldObservedSubmitted(intentId, c.actorUuid(), reservation.reservedGen(), nowMs());
            // Round 3 P1-1: the vanilla placement already happened in the world.
            // Stamp this intent's fresh mirror generation into the chunk PDC and
            // flush with world.save() BEFORE the real-.mca proof, so the proof's
            // three points (new intent, new mirror gen, expected block) can match
            // disk on the very first operation instead of halting on stale PDC.
            long newMirrorGen = freshMirrorGen(c.cell());
            stampChunkMirrorAndSaveOnMain(c.worldUuid(), c.cell(), newMirrorGen, intentId);
            var evidence = placeEvidence(c, intentId, probe.state().name() + "|" + probe.fileSha256(), newMirrorGen);
            var placed = new PhysicalBlockAuthority.PlacedBlockData(
                    placePlacementId(c.seq()), c.worldKey(), c.blockDefId(),
                    Math.max(1L, c.blockRev()), hostMaterial(c.blockDefId()), c.blockData(),
                    c.stateIndex(), c.actorUuid());
            authority.commitPlaceCommitted(intentId, placed, evidence, evidence.sha256(), nowMs());
            committed = true;
            publishCheckpointOnly(boundaryId, 3L, "COMMITTED_BOUNDARY", "COMMITTED",
                    "WORLD_PHYSICAL", c.blockDefId());
            // Round 6 P1-2: external WAL is proved now — release the awaiting fence
            // inside its own FENCE_GC LOCAL_COMMIT checkpoint transaction.
            releaseFenceWithCheckpoint("fence-" + intentId);
            runAfterCommit();
        } catch (Exception ex) {
            haltPhysical("physical-place-failed:" + intentId + ":" + ex.getMessage());
            // Round 4 P2-2 + Round 5 P2: after COMMITTED (or a post-commit halt
            // from commitPlaceCommitted) the durable row is the truth — never
            // roll the world block back to AIR.
            boolean postCommit = isPostCommitFailure(committed, ex);
            if (shouldRollbackPlacedBlockOnFailure(postCommit)) {
                scheduleRemovePlacedBlock(c);
            }
        }
    }

    private void breakFlow(CapturedBreak c) {
        String intentId = breakIntentId(c.seq());
        String boundaryId = "phys-break:" + intentId;
        try {
            // Round 3 P2-1 (writer-side re-check): a pulse-owned cell must never
            // reach commitBreakOnce (which rejects pulse closure and would HALT
            // from the catch below). Drop the break here without halting and
            // without opening a boundary; a DB read failure is fail-closed too.
            if (breakBlockedByActivePulseAt(c.cell(), c.placementId(), c.placementGen())) {
                plugin.getLogger().warning("[FuguBlocks] break suppressed for pulse-owned cell "
                        + c.cell() + " placement=" + c.placementId() + ":" + c.placementGen());
                return;
            }
            // Round 2 N-3 (writer-side re-check): a cell that became
            // TOMBSTONE_PENDING/QUARANTINED between capture and dispatch must not
            // reach commitBreakOnce (ACTIVE-only, throws -> HALT). The HIGHEST
            // handler normally cancels such breaks before dispatch; if a race let
            // one through, drop it here without halting (no boundary is opened).
            java.util.Optional<String> durableState = authority.cellStateAt(c.cell());
            if (breakBlockedByCellState(c.cellState())
                    || durableState.isPresent() && breakBlockedByCellState(durableState.get())) {
                plugin.getLogger().warning("[FuguBlocks] break suppressed for non-ACTIVE cell "
                        + c.cell() + " snapshotState=" + c.cellState()
                        + " durableState=" + durableState.orElse("<absent>"));
                return;
            }
            releaseProvenAwaitingFenceBeforeBegin(c.cell());
            publishCheckpointOnly(boundaryId, 1L, "PRE_BOUNDARY", null, "WORLD_PHYSICAL", c.placementId());
            PhysicalBlockAuthority.DropMode dropMode = c.creative()
                    ? PhysicalBlockAuthority.DropMode.CREATIVE_NO_DROP
                    : PhysicalBlockAuthority.DropMode.SURVIVAL_DROP;
            String tokenJson = CanonicalJson.encode(Map.of(
                    "actor", c.actorUuid(), "cell", c.cell().coordKey(), "tick", c.tick()));
            var req = new PhysicalBlockAuthority.BreakRequest(
                    intentId, boundaryId, c.cell(), c.placementId(), c.placementGen(),
                    "fence-" + intentId, "{\"op\":\"BREAK\"}", tokenJson, c.actorUuid(), dropMode,
                    nowSec(), nowMs());
            // Round 3 P1-1: the vanilla break already removed the block. Stamp
            // this intent's fresh mirror generation into the chunk PDC and flush
            // with world.save() BEFORE the real-.mca proof (after-image = air).
            long newMirrorGen = freshMirrorGen(c.cell());
            stampChunkMirrorAndSaveOnMain(c.worldUuid(), c.cell(), newMirrorGen, intentId);
            var evidence = breakEvidence(c, intentId, newMirrorGen);
            var result = authority.commitBreakOnce(req, evidence);
            publishCheckpointOnly(boundaryId, 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                    "WORLD_PHYSICAL", c.placementId());
            releaseFenceWithCheckpoint("fence-" + intentId);
            if (result.dropStatus() == dev.fugu.blocks.world.BreakBoundaryTransitions.DropStatus.PENDING) {
                String dropBoundary = "drop-boundary:" + intentId;
                publishCheckpointOnly(dropBoundary, 1L, "PRE_BOUNDARY", null, "DROP", c.placementId());
                authority.advanceDropToSubmitted(c.placementId(), c.placementGen(), dropBoundary,
                        "fence-drop-" + intentId);
                if (spawnDropOnMain(c)) {
                    authority.commitDropObserved(c.placementId(), c.placementGen(), dropBoundary);
                    publishCheckpointOnly(dropBoundary, 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                            "DROP", c.placementId());
                    releaseFenceWithCheckpoint("fence-drop-" + intentId);
                    runBreakCoordinator(c, dropBoundary);
                } else {
                    authority.commitDropUnknown(c.placementId(), c.placementGen(), dropBoundary);
                    publishCheckpointOnly(dropBoundary, 2L, "INTERMEDIATE_UPDATE", null,
                            "DROP", c.placementId());
                }
            }
            runAfterCommit();
        } catch (Exception ex) {
            haltPhysical("physical-break-failed:" + intentId + ":" + ex.getMessage());
        }
    }

    private void pistonFlow(CapturedPiston c) {
        String intentId = pistonIntentId(c.seq());
        String boundaryId = "phys-piston:" + intentId;
        try {
            for (CapturedMove m : c.moves()) {
                releaseProvenAwaitingFenceBeforeBegin(m.from());
                releaseProvenAwaitingFenceBeforeBegin(m.to());
            }
            publishCheckpointOnly(boundaryId, 1L, "PRE_BOUNDARY", null, "WORLD_PHYSICAL", intentId);
            List<PhysicalBlockAuthority.PistonCellMove> moves = new ArrayList<>();
            List<WorldCell> inputs = new ArrayList<>();
            List<WorldCell> outputs = new ArrayList<>();
            List<RegionMcaProof> proofs = new ArrayList<>();
            // Round 3 P1-1: the vanilla piston move already happened. Stamp this
            // intent's fresh mirror generation into each destination chunk's PDC
            // (one fresh generation per chunk) and flush with world.save() BEFORE
            // the real-.mca proofs, so the three points (new intent, new mirror
            // gen, expected block) can match disk on the first move.
            Map<String, Long> freshGenByChunk = new LinkedHashMap<>();
            for (CapturedMove m : c.moves()) {
                String chunkKey = m.to().worldUuid() + ":" + m.to().chunkX() + ":" + m.to().chunkZ();
                if (!freshGenByChunk.containsKey(chunkKey)) {
                    long gen = freshMirrorGen(m.to());
                    freshGenByChunk.put(chunkKey, gen);
                    stampChunkMirrorAndSaveOnMain(m.to().worldUuid(), m.to(), gen, intentId);
                }
            }
            for (CapturedMove m : c.moves()) {
                moves.add(new PhysicalBlockAuthority.PistonCellMove(
                        m.from(), m.to(), m.placementId(), m.placementGen(), m.blockDefId(),
                        m.defRevision(), m.hostMaterialKey(), m.expectedBlockData(), m.stateIndex(),
                        BlockPistonPolicy.MOVABLE));
                inputs.add(m.from());
                outputs.add(m.to());
                // Round 2 N-2: each destination cell is proved from the real .mca
                // image (block + chunk PDC mirror/intent). A mismatch throws before
                // beginPistonMove, so the move can never reach COMMITTED on hope.
                String chunkKey = m.to().worldUuid() + ":" + m.to().chunkX() + ":" + m.to().chunkZ();
                proofs.add(observedSuccessProof(
                        c.worldFolder(), m.to(), freshGenByChunk.get(chunkKey), intentId,
                        m.expectedBlockData()));
            }
            var req = new PhysicalBlockAuthority.PistonMoveRequest(
                    intentId, boundaryId, c.pistonCell(), c.direction(), c.actionKind(),
                    c.pistonExecGen(), "{}", moves, "fence-" + intentId, "{\"op\":\"PISTON_MOVE\"}",
                    nowSec(), nowMs());
            authority.beginPistonMove(req);
            var timing = eventTiming(c.tick(), c.pistonExecGen());
            var evidence = new UnmannedPistonEvidence(
                    c.pistonCell().worldUuid(), c.pistonCell().x(), c.pistonCell().y(), c.pistonCell().z(),
                    c.direction(), c.actionKind(), c.pistonExecGen(), boundaryId,
                    inputs, outputs, timing, proofs,
                    PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, timing.order());
            authority.commitPistonMove(intentId, moves, evidence, nowMs());
            publishCheckpointOnly(boundaryId, 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                    "WORLD_PHYSICAL", intentId);
            // Round 6 P1-2: external WAL is proved now — release the awaiting fence
            // inside its own FENCE_GC LOCAL_COMMIT checkpoint transaction.
            releaseFenceWithCheckpoint("fence-" + intentId);
            runAfterCommit();
        } catch (Exception ex) {
            haltPhysical("physical-piston-failed:" + intentId + ":" + ex.getMessage());
        }
    }

    /**
     * Round 4 P2-4 (writer lane): reads the def's {@code script_json} (from
     * {@code block_scripts}, joined) and {@code physics_json} (from
     * {@code block_defs}) and executes {@code ON_INTERACT} nodes through the VM.
     * Every failure is a warning only — an interact script must never HALT the
     * runtime. The VM re-reads live world facts (redstone-powered included)
     * through the main-marshaling world port per action.
     */
    private void interactFlow(CapturedInteract c) {
        BlockScriptVm vm = scriptVm;
        if (vm == null) {
            return; // unwired between capture and dispatch: nothing to run (no HALT)
        }
        try {
            InteractDefFacts facts = readInteractDefFacts(c.blockDefId());
            if (facts == null || facts.scriptJson() == null || facts.scriptJson().isBlank()) {
                return;
            }
            BlockScriptAst ast;
            try {
                ast = FuguBlocksRuntime.parseCanonicalScriptJson(facts.scriptJson());
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("[FuguBlocks] interact script unreadable def=" + c.blockDefId()
                        + " actor=" + c.actorName() + ": " + ex.getMessage());
                return;
            }
            BlockPhysicsSpec physics = facts.physics() != null ? facts.physics() : c.physics();
            var request = BlockScriptVm.VmExecutionRequest.builder(BlockScriptAst.Trigger.ON_INTERACT)
                    .subjectKind(BlockScriptVm.VmSubjectKind.HUMAN_ACTOR)
                    .actorUuid(c.actorUuid())
                    .worldUuid(c.worldUuid())
                    .worldName(c.worldName())
                    .coords(c.x(), c.y(), c.z())
                    .blockDefId(c.blockDefId())
                    .creatorUuid(facts.creatorUuid() != null ? facts.creatorUuid() : c.creatorUuid())
                    .lifecycleState(facts.lifecycleState() != null ? facts.lifecycleState()
                            : c.lifecycleState())
                    .cellState(c.cellState())
                    .revisions(c.placedDefRevision(),
                            facts.dbRevision() >= 1L ? facts.dbRevision() : c.placedDefRevision())
                    .visibility(facts.visibility() != null ? facts.visibility() : c.visibility())
                    .actorAliveOnline(c.actorAliveOnline())
                    .chunkLoaded(c.chunkLoaded())
                    .withinBorder(c.withinBorder())
                    .sameWorld(c.sameWorld())
                    .physics(physics)
                    .placement(c.placementId(), c.placementGen())
                    .serverTick(c.tick())
                    .causalToken(BlockScriptVm.newCausalToken(
                            "interact:" + runTag + ":" + c.placementId() + ":" + c.placementGen()
                                    + ":" + c.seq(),
                            c.placementId(), c.placementGen()))
                    .chanceRollPercent(1 + (int) Math.floorMod(nowMs(), 100L))
                    .build();
            vm.execute(ast, request);
        } catch (Exception ex) {
            plugin.getLogger().warning("[FuguBlocks] interact flow failed (not halted) def=" + c.blockDefId()
                    + " actor=" + c.actorName() + " cell=" + c.cell()
                    + " sneaking=" + c.sneaking() + " redstonePowered=" + c.redstonePowered()
                    + ": " + ex.getMessage());
        }
    }

    private record InteractDefFacts(
            String scriptJson, BlockPhysicsSpec physics, String creatorUuid, String visibility,
            BlockLifecycleState lifecycleState, long dbRevision) {}

    /** Writer-lane def read: {@code block_defs.physics_json} + joined {@code block_scripts.script_json}. */
    private InteractDefFacts readInteractDefFacts(String blockDefId) {
        BlocksDatabase db = databaseSupplier == null ? null : databaseSupplier.get();
        if (db == null) {
            return null;
        }
        synchronized (db) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT s.script_json, d.physics_json, d.creator_uuid, d.visibility,"
                            + " d.lifecycle_state, d.revision"
                            + " FROM block_defs d LEFT JOIN block_scripts s"
                            + " ON s.block_def_id = d.block_def_id"
                            + " WHERE d.block_def_id = ?")) {
                ps.setString(1, blockDefId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    String lifecycle = rs.getString(5);
                    BlockLifecycleState lifecycleState = null;
                    if (lifecycle != null) {
                        try {
                            lifecycleState = BlockLifecycleState.valueOf(lifecycle);
                        } catch (IllegalArgumentException ignored) {
                            lifecycleState = null;
                        }
                    }
                    return new InteractDefFacts(rs.getString(1),
                            DbStudioActionPort.parsePhysicsSpec(rs.getString(2)),
                            rs.getString(3), rs.getString(4), lifecycleState, rs.getLong(6));
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("interact def read failed for def " + blockDefId, ex);
            }
        }
    }

    /** Boundary-3 script firing after DROP OBSERVED is anchor-confirmed (entry 1 only). */
    private void runBreakCoordinator(CapturedBreak c, String dropBoundary) {
        if (breakCoordinator == null || c.physics() == null) {
            return;
        }
        String scriptJson = readScriptJson(c.blockDefId());
        if (scriptJson == null || scriptJson.isBlank()) {
            return;
        }
        dev.fugu.contracts.blocks.BlockScriptAst ast;
        try {
            ast = FuguBlocksRuntime.parseCanonicalScriptJson(scriptJson);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("[FuguBlocks] break script unreadable def=" + c.blockDefId()
                    + ": " + ex.getMessage());
            return;
        }
        boolean hasOnBreak = ast.nodes().stream()
                .anyMatch(n -> n.trigger() == dev.fugu.contracts.blocks.BlockScriptAst.Trigger.ON_BREAK);
        if (!hasOnBreak) {
            return;
        }
        String attemptId = brkAttemptId(c.seq());
        String scriptBoundary = OnBreakScriptCoordinator.vmBoundaryId(c.placementId(), c.placementGen(), attemptId);
        publishCheckpointOnly(scriptBoundary, 1L, "PRE_BOUNDARY", null, "BREAK_SCRIPT", c.placementId());
        boolean dropConfirmed = anchorPort.isExternallyCommitted(dropBoundary);
        var request = OnBreakScriptCoordinator.BreakExecutionRequest.builder(
                c.placementId(), c.placementGen(), attemptId)
                .ast(ast)
                .physics(c.physics())
                .dropBoundaryAnchorConfirmed(dropConfirmed)
                .definitionLifecycleActive("ACTIVE".equals(c.lifecycleState()))
                .contentRev(c.defRevision())
                .actorAliveOnline(c.actorAliveOnline())
                .breakTokenValid(true)
                .placedRowStillExists(false)
                .chunkLoadedOldCoords(c.chunkLoaded())
                .withinBorderOldCoords(c.withinBorder())
                .sameWorldOldCoords(c.sameWorld())
                .serverTick(c.tick())
                .causalToken(BlockScriptVm.newCausalToken(
                        "break:" + intentless(c), c.placementId(), c.placementGen()))
                .chanceRollPercent(1 + (int) Math.floorMod(nowMs(), 100L))
                .updatedEpochMs(nowMs())
                .visibility(c.visibility())
                .build();
        var outcome = breakCoordinator.executeOnBreakAfterDropObserved(request);
        if (outcome.fenceId() != null) {
            String outcomeName = outcome.finalStatus() == null ? "UNKNOWN" : outcome.finalStatus().name();
            if (ShortFenceGate.STATE_AWAITING.equals(outcome.fenceStateAfter())) {
                publishCheckpointOnly(scriptBoundary, 2L, "COMMITTED_BOUNDARY", outcomeName,
                        "BREAK_SCRIPT", c.placementId());
                releaseFenceWithCheckpoint(outcome.fenceId());
            } else {
                publishCheckpointOnly(scriptBoundary, 2L, "INTERMEDIATE_UPDATE", null,
                        "BREAK_SCRIPT", c.placementId());
            }
        }
    }

    private String intentless(CapturedBreak c) {
        return runTag + ":" + c.placementId() + ":" + c.placementGen() + ":" + c.seq();
    }

    private String readScriptJson(String blockDefId) {
        BlocksDatabase db = databaseSupplier == null ? null : databaseSupplier.get();
        if (db == null) {
            return null;
        }
        try {
            synchronized (db) {
                try (PreparedStatement ps = db.connection().prepareStatement(
                        "SELECT script_json FROM block_scripts WHERE block_def_id = ?")) {
                    ps.setString(1, blockDefId);
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                }
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("break script read failed for def " + blockDefId, ex);
        }
    }

    private String hostMaterial(String blockDefId) {
        var def = runtime.customBlockService().currentSnapshot().definitionsById().get(blockDefId);
        if (def == null) {
            throw new IllegalStateException("custom block definition missing from snapshot: " + blockDefId);
        }
        return def.hostMaterialKey();
    }

    /**
     * Round 6 P1-2: releases one {@code COMMITTED_AWAITING_ANCHOR} fence inside
     * the same TX as its {@code FENCE_GC}/{@code LOCAL_COMMIT} checkpoint row
     * ({@code operation_fences} is in the canonical 22 tables, so a bare
     * post-checkpoint release would break the Step 1b digest on restart).
     * The checkpoint is published outside the TX; on TX failure the unused
     * permit is withdrawn and the failure is rethrown.
     */
    void releaseFenceWithCheckpoint(String fenceId) {
        if (anchorPort == null || databaseSupplier == null) {
            throw new IllegalStateException("anchor port not wired for fence GC " + fenceId);
        }
        if (runtime.gateState() != GateState.OPEN) {
            throw new IllegalStateException("gate not OPEN for fence GC " + fenceId
                    + " (state=" + runtime.gateState() + ")");
        }
        BlocksDatabase db = databaseSupplier.get();
        if (db == null) {
            throw new IllegalStateException("blocks DB not promoted for fence GC " + fenceId);
        }
        String gcBoundaryId = "fence-gc:" + fenceId;
        anchorPort.ensureInitialized();
        var permit = anchorPort.grantPublishPermit(gcBoundaryId, "LOCAL_COMMIT", "FENCE_GC");
        if (permit == null) {
            throw new IllegalStateException("anchor publish permit refused for " + gcBoundaryId);
        }
        dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint cp;
        try {
            cp = db.inImmediateTransaction(conn -> {
                ShortFenceGate.releaseCommittedAwaitingAnchor(conn, fenceId, true);
                var next = anchorPort.nextCheckpoint(conn, gcBoundaryId, 1L, "LOCAL_COMMIT",
                        "RELEASED", "FENCE_GC", fenceId);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
        } catch (SQLException ex) {
            runtime.executionGate().withdrawUnused(permit);
            throw new IllegalStateException("fence GC checkpoint insert failed for " + fenceId, ex);
        } catch (RuntimeException ex) {
            runtime.executionGate().withdrawUnused(permit);
            throw ex;
        }
        anchorPort.publishCheckpoint(cp, permit);
    }

    private void publishCheckpointOnly(
            String boundaryId, long step, String phase, String outcome, String domain, String refId) {
        if (anchorPort == null || databaseSupplier == null) {
            throw new IllegalStateException("anchor port not wired for physical boundary " + boundaryId);
        }
        if (runtime.gateState() != GateState.OPEN) {
            throw new IllegalStateException("gate not OPEN for physical boundary " + boundaryId
                    + " (state=" + runtime.gateState() + ")");
        }
        BlocksDatabase db = databaseSupplier.get();
        if (db == null) {
            throw new IllegalStateException("blocks DB not promoted for physical boundary " + boundaryId);
        }
        anchorPort.ensureInitialized();
        var permit = anchorPort.grantPublishPermit(boundaryId, phase, domain);
        if (permit == null) {
            throw new IllegalStateException("anchor publish permit refused for " + boundaryId);
        }
        dev.fugu.blocks.codec.CanonicalStateDigest.AnchorCheckpoint cp;
        try {
            cp = db.inImmediateTransaction(conn -> {
                var next = anchorPort.nextCheckpoint(conn, boundaryId, step, phase, outcome, domain, refId);
                DbStudioActionPort.insertCheckpoint(conn, next);
                return next;
            });
        } catch (SQLException ex) {
            runtime.executionGate().withdrawUnused(permit);
            throw new IllegalStateException("physical checkpoint insert failed for " + boundaryId, ex);
        } catch (RuntimeException ex) {
            runtime.executionGate().withdrawUnused(permit);
            throw ex;
        }
        anchorPort.publishCheckpoint(cp, permit);
    }

    private void runAfterCommit() {
        if (afterCommit != null) {
            try {
                afterCommit.run();
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("[FuguBlocks] post-physical-commit refresh failed: "
                        + ex.getMessage());
            }
        }
    }

    private void haltPhysical(String reason) {
        plugin.getLogger().severe("[FuguBlocks] " + reason);
        runtime.halt(reason);
    }

    private void scheduleRemovePlacedBlock(CapturedPlace c) {
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                World world = Bukkit.getWorld(UUID.fromString(c.worldUuid()));
                if (world == null) {
                    return;
                }
                Block block = world.getBlockAt(c.cell().x(), c.cell().y(), c.cell().z());
                if (c.blockData().equals(block.getBlockData().getAsString())) {
                    block.setType(Material.AIR, false);
                }
            });
        } catch (RuntimeException ignored) {
            // rollback scheduling is best-effort; the halted gate is the fail-closed state
        }
    }

    /** Spawns the boundary-2 drop on the main thread and waits (writer lane) for completion. */
    private boolean spawnDropOnMain(CapturedBreak c) {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Boolean> spawned = new AtomicReference<>(Boolean.FALSE);
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    World world = Bukkit.getWorld(UUID.fromString(c.worldUuid()));
                    Material material = Material.matchMaterial(c.hostMaterialKey());
                    if (world == null || material == null) {
                        return;
                    }
                    Location loc = new Location(world,
                            c.cell().x() + 0.5, c.cell().y() + 0.5, c.cell().z() + 0.5);
                    world.dropItemNaturally(loc, new ItemStack(material, 1));
                    spawned.set(Boolean.TRUE);
                } catch (RuntimeException ignored) {
                    spawned.set(Boolean.FALSE);
                } finally {
                    done.countDown();
                }
            });
        } catch (RuntimeException ex) {
            return false;
        }
        try {
            if (!done.await(10L, TimeUnit.SECONDS)) {
                return false;
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
        return spawned.get();
    }

    /**
     * Round 2 N-2: builds a contract-I proof exclusively from a real {@code .mca}
     * read-back of the saved chunk (block_states decode + chunk-PDC mirror/intent
     * via {@link RegionMcaFileReader}). Mismatch/unreadable throws, so callers
     * fail closed and never reach {@code COMMITTED} on expected values alone.
     */
    private RegionMcaProof observedSuccessProof(
            Path worldFolder, WorldCell cell, long expectedMirrorGen, String intentId,
            String expectedBlockData) {
        var verification = RegionMcaFileReader.verifySuccessAfterImage(
                worldFolder, cell, expectedMirrorGen, intentId, expectedBlockData);
        if (!verification.proved()) {
            throw new IllegalStateException("contract-I .mca proof failed for " + cell
                    + ": " + verification.violations());
        }
        return RegionMcaProof.successAfterImageFromReader(
                verification.observation(), expectedMirrorGen, intentId, expectedBlockData);
    }

    private PlayerPhysicalEvidence placeEvidence(
            CapturedPlace c, String intentId, String datProof, long newMirrorGen) {
        var timing = eventTiming(c.tick(), c.seq());
        var proof = observedSuccessProof(
                c.worldFolder(), c.cell(), newMirrorGen, intentId, c.blockData());
        String before = Sha256.hexOfUtf8(c.itemTypeKey() + "|" + c.itemAmount() + "|" + c.handSlot());
        String untouched = Sha256.hexOfUtf8(c.actorUuid() + "|" + c.worldUuid() + "|" + c.cell().coordKey());
        return new PlayerPhysicalEvidence("PLACE", c.actorUuid(), 0L, c.handSlot(), before, untouched,
                List.of(c.cell()), timing, datProof, List.of(proof),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, timing.order());
    }

    private PlayerPhysicalEvidence breakEvidence(CapturedBreak c, String intentId, long newMirrorGen) {
        var timing = eventTiming(c.tick(), c.seq());
        var proof = observedSuccessProof(
                c.worldFolder(), c.cell(), newMirrorGen, intentId, "minecraft:air");
        return new PlayerPhysicalEvidence("BREAK", c.actorUuid(), 0L, c.handSlot(), null, null,
                List.of(c.cell()), timing, null, List.of(proof),
                PhysicalEvidence.ProofContract.SUCCESS_AFTER_IMAGE, timing.order());
    }

    /**
     * Round 2 N-3: break routing guard. {@code TOMBSTONE_PENDING} (stone replacement
     * owned by the {@code TOMBSTONE_STONE} authority path) and {@code QUARANTINED}
     * cells are cancelled fail-closed and never reach the ACTIVE-only break commit.
     */
    static boolean breakBlockedByCellState(String cellState) {
        return "TOMBSTONE_PENDING".equals(cellState) || "QUARANTINED".equals(cellState);
    }

    /**
     * Round 3 P1-3: an event another plugin already cancelled must never start a
     * physical flow. Checked at the very top of every HIGHEST handler, before the
     * gate/protected-world checks and before any writer dispatch.
     */
    static boolean shouldSkipAlreadyCancelled(boolean cancelled) {
        return cancelled;
    }

    /** Round 3 P2-2: stone-waiting cells route to {@link #executeTombstoneStone}. */
    static boolean isTombstonePendingCell(String cellState) {
        return "TOMBSTONE_PENDING".equals(cellState);
    }

    /**
     * Round 4 P2-2: a COMMITTED placement must never be rolled back from the
     * world (the durable row is already the truth); only a pre-commit failure
     * may remove the placed block.
     */
    static boolean shouldRollbackPlacedBlockOnFailure(boolean committed) {
        return !committed;
    }

    /**
     * Round 5 P2: post-commit failure judgement. True when the flow already
     * observed its COMMITTED point, or when the authority threw
     * {@link PhysicalBlockAuthority.PostCommitHaltException} (DB transaction
     * committed, later in-memory step failed) — in both cases the durable row
     * is the truth and the world effect must never be rolled back / UNKNOWN-marked.
     */
    static boolean isPostCommitFailure(boolean committed, Throwable ex) {
        return committed || ex instanceof PhysicalBlockAuthority.PostCommitHaltException;
    }

    /**
     * Round 4 P2-4: {@code onInteractHighest} filter verdict. Any condition
     * (block-use DENY, non-RIGHT_CLICK_BLOCK, off-hand, no clicked block, gate
     * closed, protected world, no custom entry, non-ACTIVE cell, unwired VM)
     * skips the dispatch before any DB read.
     */
    static boolean shouldSkipInteract(
            boolean useInteractedBlockDenied, Action action, EquipmentSlot hand,
            boolean hasClickedBlock, boolean gateClosed, boolean protectedWorld,
            boolean hasCustomEntry, String cellState, boolean scriptVmWired) {
        return useInteractedBlockDenied
                || action != Action.RIGHT_CLICK_BLOCK
                || hand != EquipmentSlot.HAND
                || !hasClickedBlock
                || gateClosed
                || protectedWorld
                || !hasCustomEntry
                || !"ACTIVE".equals(cellState)
                || !scriptVmWired;
    }

    /**
     * Round 3 P2-1: pulse states that own the live cell. The brief names
     * {@code RESERVING}/{@code POWERED}/{@code RESTORING}; the durable ledger
     * ({@code active_redstone_pulses.pulse_state}) additionally uses
     * {@code PREPARED} (reserved, pre-POWERED), {@code EXTENDING} and
     * {@code UNKNOWN} (quarantined, closure retained) — every row claims the
     * cell ({@code isCellClosedByPulse} counts any row), so every state blocks.
     */
    static boolean breakBlockedByActivePulseState(String pulseState) {
        if (pulseState == null || pulseState.isBlank()) {
            return false;
        }
        return switch (pulseState) {
            case "PREPARED", "RESERVING", "POWERED", "EXTENDING", "RESTORING", "UNKNOWN" -> true;
            default -> false;
        };
    }

    /**
     * Round 3 P2-1 fail-closed lookup verdict: a failed DB read (unknown pulse
     * ownership) blocks exactly like a proved pulse row; only a successful read
     * with no blocking pulse state lets the break proceed.
     */
    static boolean breakBlockedByPulseLookup(boolean dbReadFailed, String pulseState) {
        if (dbReadFailed) {
            return true;
        }
        return breakBlockedByActivePulseState(pulseState);
    }

    /**
     * Durable {@code pulse_state} at a cell/placement, or null when no pulse row
     * exists. Throws when the DB is unavailable/unreadable so callers apply the
     * fail-closed {@link #breakBlockedByPulseLookup} verdict instead of guessing.
     */
    static String pulseStateAt(BlocksDatabase db, WorldCell cell, String placementId, long placementGen)
            throws SQLException {
        if (db == null) {
            throw new IllegalStateException("blocks DB unavailable for active-pulse read");
        }
        synchronized (db) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT pulse_state FROM active_redstone_pulses"
                            + " WHERE world_uuid = ? AND x = ? AND y = ? AND z = ?"
                            + " AND placement_id = ? AND placement_gen = ?")) {
                ps.setString(1, cell.worldUuid());
                ps.setInt(2, cell.x());
                ps.setInt(3, cell.y());
                ps.setInt(4, cell.z());
                ps.setString(5, placementId);
                ps.setLong(6, placementGen);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getString(1) : null;
                }
            }
        }
    }

    /**
     * Round 3 P2-1 writer-lane guard ({@code breakFlow} / {@code executeTombstoneStone}
     * durable re-check). Round 4 P1-1 removed the main-thread caller: the HIGHEST
     * handler now judges only via {@link #isPulseOwnedOnMain(WorldCell)}.
     */
    private boolean breakBlockedByActivePulseAt(WorldCell cell, String placementId, long placementGen) {
        try {
            BlocksDatabase db = databaseSupplier == null ? null : databaseSupplier.get();
            return breakBlockedByPulseLookup(false, pulseStateAt(db, cell, placementId, placementGen));
        } catch (Exception ex) {
            return breakBlockedByPulseLookup(true, null);
        }
    }

    /** Round 3 P1-1: the fresh mirror generation stamped for one physical effect. */
    static long nextMirrorGen(long currentMirrorGen) {
        if (currentMirrorGen < 0) {
            throw new IllegalArgumentException("currentMirrorGen must be >= 0: " + currentMirrorGen);
        }
        return Math.addExact(currentMirrorGen, 1L);
    }

    private long freshMirrorGen(WorldCell cell) {
        return nextMirrorGen(mirrorGen(cell));
    }

    /**
     * Round 3 P1-1: the exact chunk-PDC stamp form {@link RegionMcaFileReader}
     * decodes — {@code fugu_blocks:chunk_gen} (LONG {@code mirrorGen}) plus the
     * {@code fugu_blocks:chunk_palette_v1} index JSON naming {@code intentId} at
     * {@code (chunkX, chunkZ)}. Production stamping goes through
     * {@link FuguBlocksPlugin#stampPulseChunkMirror} (which preserves any existing
     * palette payload) built on this same codec; this helper pins the empty-form
     * encoding for verification/tests.
     */
    static ChunkPdcCodec.EncodedChunkPdc encodeChunkMirrorStamp(
            String worldUuid, String worldKey, int chunkX, int chunkZ, long mirrorGen, String intentId) {
        return ChunkPdcCodec.encodeEmpty(worldUuid, worldKey, chunkX, chunkZ, mirrorGen, 0L, intentId);
    }

    /**
     * Round 3 P1-1: stamps {@code (newMirrorGen, intentId)} into the chunk PDC on
     * the Paper main thread and flushes with {@code world.save()}, so the
     * subsequent {@link RegionMcaFileReader#verifySuccessAfterImage} reads the
     * fresh three points from the real {@code .mca} instead of failing on the
     * first operation. Throws (fail-closed) when the world/stamp/save fails.
     */
    private void stampChunkMirrorAndSaveOnMain(
            String worldUuid, WorldCell cell, long newMirrorGen, String intentId) {
        runOnMainAndAwait(() -> {
            World world = Bukkit.getWorld(UUID.fromString(worldUuid));
            if (world == null) {
                throw new IllegalStateException("chunk stamp: world not loaded uuid=" + worldUuid);
            }
            org.bukkit.Chunk chunk = world.getChunkAt(cell.chunkX(), cell.chunkZ());
            FuguBlocksPlugin.stampPulseChunkMirror(
                    chunk, worldUuid, world.getKey().toString(), newMirrorGen, intentId);
            world.save();
        }, "chunk PDC stamp+save for " + cell);
    }

    /** Runs a Bukkit mutation on the main thread; writer-lane callers await completion. */
    private void runOnMainAndAwait(Runnable task, String label) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        try {
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                try {
                    task.run();
                } catch (RuntimeException ex) {
                    failure.set(ex);
                } finally {
                    done.countDown();
                }
            });
        } catch (RuntimeException ex) {
            throw new IllegalStateException("main-thread scheduling failed for " + label, ex);
        }
        boolean completed;
        try {
            completed = done.await(10L, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted awaiting main thread for " + label, ex);
        }
        if (!completed) {
            throw new IllegalStateException("main-thread task timed out for " + label);
        }
        if (failure.get() != null) {
            throw new IllegalStateException("main-thread task failed for " + label, failure.get());
        }
    }

    // ------------------------------------------------------------------ tombstone stone (Round 3 P2-2)

    private record DeletedDefFacts(
            long contentRev, String lifecycleState,
            TombstoneStoneEvidence.DeleteAuditActorKind actorKind, String boundaryId) {}

    private DeletedDefFacts readDeletedDefFacts(String blockDefId) throws SQLException {
        BlocksDatabase db = databaseSupplier == null ? null : databaseSupplier.get();
        if (db == null) {
            throw new IllegalStateException("blocks DB unavailable for tombstone def facts");
        }
        synchronized (db) {
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT content_rev, lifecycle_state, deleted_actor_kind, deleted_boundary_id"
                            + " FROM block_defs WHERE block_def_id = ?")) {
                ps.setString(1, blockDefId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new IllegalStateException("block_defs row missing: " + blockDefId);
                    }
                    String kind = rs.getString(3);
                    return new DeletedDefFacts(
                            rs.getLong(1), rs.getString(2),
                            kind == null ? null
                                    : TombstoneStoneEvidence.DeleteAuditActorKind.valueOf(kind),
                            rs.getString(4));
                }
            }
        }
    }

    /** Builds the exact {@code TOMBSTONE_STONE} evidence committed after the .mca proof. */
    static TombstoneStoneEvidence buildTombstoneStoneEvidence(
            String blockDefId, long deletedDefRevision, String deletedLifecycleState,
            TombstoneStoneEvidence.DeleteAuditActorKind deleteAuditActorKind, String deleteAuditBoundaryId,
            WorldCell cell, String placementId, long placementGen,
            String liveHostMaterial, String liveBlockData, long prevChunkMirrorGen, long newChunkMirrorGen,
            MonotonicOrder order) {
        return new TombstoneStoneEvidence(
                blockDefId, deletedDefRevision, deletedLifecycleState, deleteAuditActorKind,
                deleteAuditBoundaryId, cell, placementId, placementGen,
                new TombstoneStoneEvidence.PreExecutionProof(
                        liveHostMaterial, liveBlockData, prevChunkMirrorGen, "TOMBSTONE_PENDING", 0),
                new TombstoneStoneEvidence.PostExecutionProof(
                        "minecraft:stone", newChunkMirrorGen, true, true),
                order);
    }

    /**
     * Round 3 P2-2 production wiring for the {@code TOMBSTONE_STONE} authority
     * path (writer lane): begin → main-thread {@code Material.STONE} replacement +
     * chunk-PDC stamp + {@code world.save()} → real-{@code .mca} three-point
     * verification → {@code commitTombstoneStone} → {@code afterCommit}. Dispatched
     * from {@link #onBreakHighest} when a {@code TOMBSTONE_PENDING} cell is hit
     * (the raw break event is cancelled first). Round 4 P2-1/P2-3: the caller
     * captures world identity values on the main thread (this writer lane never
     * calls world getters), and failures branch on progress — pre-begin warns
     * only (retryable), begun-but-not-attempted aborts back to retryable,
     * attempted-but-uncommitted marks UNKNOWN + HALTs (physical state unknown,
     * never a hidden dead end), and post-commit failures HALT without rollback.
     */
    public void executeTombstoneStone(World world, String worldUuid, String worldKey, Path worldFolder,
            int x, int y, int z, String actorUuid) {
        Objects.requireNonNull(world, "world");
        // Round 4 P2-3: worldUuid/worldKey/worldFolder are main-thread captures;
        // this writer-lane method never calls Bukkit world identity getters.
        WorldCell cell = new WorldCell(worldUuid, x, y, z);
        long seq = physicalSequence.incrementAndGet();
        String intentId = tombstoneIntentId(seq);
        String boundaryId = "phys-tombstone:" + intentId;
        boolean began = false;
        boolean physicalAttempted = false;
        boolean committed = false;
        try {
            if (!physicalWired()) {
                plugin.getLogger().warning("[FuguBlocks] tombstone stone not wired; cell stays "
                        + "TOMBSTONE_PENDING intent=" + intentId + " cell=" + cell);
                return;
            }
            var placed = authority.findPlacedCell(cell)
                    .orElseThrow(() -> new IllegalStateException("tombstone: no placed row at " + cell));
            if (!isTombstonePendingCell(placed.cellState())) {
                plugin.getLogger().warning("[FuguBlocks] tombstone stone skipped for non-pending cell "
                        + cell + " state=" + placed.cellState());
                return;
            }
            if (breakBlockedByActivePulseAt(cell, placed.placementId(), placed.placementGen())) {
                plugin.getLogger().warning("[FuguBlocks] tombstone stone deferred: pulse-owned cell "
                        + cell + " placement=" + placed.placementId());
                return;
            }
            DeletedDefFacts facts = readDeletedDefFacts(placed.blockDefId());
            if (!"DELETED_TOMBSTONE".equals(facts.lifecycleState()) || facts.actorKind() == null
                    || facts.boundaryId() == null || facts.boundaryId().isBlank()) {
                throw new IllegalStateException("tombstone def facts incomplete for "
                        + placed.blockDefId() + " lifecycle=" + facts.lifecycleState());
            }
            var currentMirror = authority.currentMirrorGen(cell);
            if (currentMirror.isEmpty()) {
                plugin.getLogger().warning("[FuguBlocks] tombstone stone deferred: chunk_sync_meta "
                        + "row absent for " + cell + " (cannot stamp a fresh mirror generation)");
                return;
            }
            long prevMirrorGen = currentMirror.get().longValue();
            long newMirrorGen = nextMirrorGen(prevMirrorGen);
            releaseProvenAwaitingFenceBeforeBegin(cell);
            publishCheckpointOnly(boundaryId, 1L, "PRE_BOUNDARY", null, "WORLD_PHYSICAL",
                    placed.placementId());
            authority.beginTombstoneStone(new PhysicalBlockAuthority.TombstoneRequest(
                    intentId, boundaryId, cell, placed.placementId(), placed.placementGen(),
                    placed.blockDefId(), "fence-" + intentId, "{\"op\":\"TOMBSTONE_STONE\"}",
                    expectedJson(placed.blockDefId(), placed.expectedBlockData()), nowSec(), nowMs()));
            began = true;
            AtomicReference<String> liveBefore = new AtomicReference<>();
            physicalAttempted = true;
            runOnMainAndAwait(() -> {
                Block block = world.getBlockAt(x, y, z);
                liveBefore.set(block.getBlockData().getAsString());
                block.setType(Material.STONE, false);
                FuguBlocksPlugin.stampPulseChunkMirror(
                        block.getChunk(), cell.worldUuid(), worldKey,
                        newMirrorGen, intentId);
                world.save();
            }, "tombstone stone replacement for " + cell);
            RegionMcaFileReader.Verification verification = RegionMcaFileReader
                    .verifySuccessAfterImage(worldFolder, cell, newMirrorGen,
                            intentId, "minecraft:stone");
            if (!verification.proved()) {
                throw new IllegalStateException(
                        "tombstone stone .mca three-point proof failed: " + verification.violations());
            }
            TombstoneStoneEvidence evidence = buildTombstoneStoneEvidence(
                    placed.blockDefId(), facts.contentRev(), facts.lifecycleState(), facts.actorKind(),
                    facts.boundaryId(), cell, placed.placementId(), placed.placementGen(),
                    placed.hostMaterialKey(), liveBefore.get(), prevMirrorGen, newMirrorGen,
                    eventTiming(0L, seq).order());
            authority.commitTombstoneStone(intentId, evidence, nowMs());
            committed = true;
            publishCheckpointOnly(boundaryId, 2L, "COMMITTED_BOUNDARY", "COMMITTED",
                    "WORLD_PHYSICAL", placed.placementId());
            // Round 6 P1-2: external WAL is proved now — release the awaiting fence
            // inside its own FENCE_GC LOCAL_COMMIT checkpoint transaction.
            releaseFenceWithCheckpoint("fence-" + intentId);
            runAfterCommit();
        } catch (Exception ex) {
            // Round 5 P2: a post-commit halt (DB already committed, e.g.
            // PostCommitHaltException from commitTombstoneStone) must never be
            // marked UNKNOWN — HALT only, the durable terminal stands.
            boolean postCommit = isPostCommitFailure(committed, ex);
            if (postCommit) {
                haltPhysical("tombstone-stone-post-commit-failed:" + intentId + ":" + ex.getMessage());
            } else if (!began) {
                // Nothing durable was registered: warn only, keep
                // TOMBSTONE_PENDING, and leave the cell retryable (no HALT).
                plugin.getLogger().warning("[FuguBlocks] tombstone stone paused before begin "
                        + "(retryable, not halted) intent=" + intentId + " cell=" + cell
                        + " actor=" + actorUuid + ": " + ex.getMessage());
            } else if (!physicalAttempted) {
                // Begun but the world was never touched: abort releases the
                // reservation/fence back to a retryable state.
                try {
                    authority.abortTombstoneStoneBeforePhysicalEffect(intentId, ex.getMessage());
                    plugin.getLogger().warning("[FuguBlocks] tombstone stone aborted before physical "
                            + "effect (retryable) intent=" + intentId + " cell=" + cell
                            + " actor=" + actorUuid + ": " + ex.getMessage());
                } catch (Exception abortEx) {
                    haltPhysical("tombstone-stone-abort-failed:" + intentId + ":" + abortEx.getMessage());
                }
            } else if (!committed) {
                // The world may already hold stone while the DB does not know:
                // record UNKNOWN explicitly and HALT — never a hidden dead end.
                try {
                    authority.markTombstoneStoneUnknown(intentId, ex.getMessage());
                } catch (Exception markEx) {
                    plugin.getLogger().warning("[FuguBlocks] tombstone stone UNKNOWN mark failed intent="
                            + intentId + ": " + markEx.getMessage());
                }
                haltPhysical("tombstone-stone-unknown:" + intentId + ":" + ex.getMessage());
            } else {
                // Physical + DB are already final: a checkpoint/afterCommit
                // failure must not roll anything back — HALT only.
                haltPhysical("tombstone-stone-post-commit-failed:" + intentId + ":" + ex.getMessage());
            }
        }
    }

    static EventFlowTimingTuple eventTiming(long tick, long durableSeq) {
        long base = System.nanoTime();
        var order = new MonotonicOrder(tick + 2L, base + 2L, durableSeq);
        return new EventFlowTimingTuple(tick, tick, base, tick + 2L, 1L, base + 1L, base + 2L, order);
    }

    private long mirrorGen(WorldCell cell) {
        BlocksDatabase db = databaseSupplier == null ? null : databaseSupplier.get();
        if (db == null) {
            return 0L;
        }
        try {
            synchronized (db) {
                try (PreparedStatement ps = db.connection().prepareStatement(
                        "SELECT mirror_gen FROM chunk_sync_meta WHERE world_uuid = ? AND chunk_x = ? AND chunk_z = ?")) {
                    ps.setString(1, cell.worldUuid());
                    ps.setLong(2, cell.chunkX());
                    ps.setLong(3, cell.chunkZ());
                    try (ResultSet rs = ps.executeQuery()) {
                        return rs.next() ? rs.getLong(1) : 0L;
                    }
                }
            }
        } catch (SQLException ex) {
            return 0L;
        }
    }

    private static String expectedJson(String blockDefId, String blockData) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("blockDefId", blockDefId);
        map.put("blockData", blockData);
        return CanonicalJson.encode(map);
    }

    private long nowMs() {
        return nowEpochMs.getAsLong();
    }

    private long nowSec() {
        return nowMs() / 1000L;
    }

    // ------------------------------------------------------------------ coexistence secondary watch

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPluginEnabled(PluginEnableEvent event) {
        if (event.getPlugin() == plugin) {
            return;
        }
        WorldProtectionListenerSupport.CoexistenceStop stop =
                runtime.ports().protectionSupport().onPluginEnabled(
                        event.getPlugin().getName(), presenceSupplier.get());
        if (stop.stop()) {
            runtime.halt(stop.gateCode() + ":" + event.getPlugin().getName());
            plugin.getLogger().severe("[FuguBlocks] coexistence stop latched: " + stop.gateCode()
                    + " plugin=" + event.getPlugin().getName());
        }
    }

    // ------------------------------------------------------------------ chunk subscriptions

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerJoin(PlayerJoinEvent event) {
        tryActivate(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        ChunkKey key = chunkKeyOf(event.getPlayer().getWorld(),
                event.getChunk().getX(), event.getChunk().getZ());
        pendingChunks.computeIfAbsent(event.getPlayer().getUniqueId().toString(),
                ignored -> ConcurrentHashMap.newKeySet()).add(key);
        tryActivate(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        ChunkKey key = chunkKeyOf(event.getPlayer().getWorld(),
                event.getChunk().getX(), event.getChunk().getZ());
        unsubscribe(event.getPlayer().getUniqueId().toString(), key);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        String uuid = event.getPlayer().getUniqueId().toString();
        // P2-3: drop old-world pending chunks so they are never re-subscribed
        // under the new world when tryActivate runs again.
        removePendingChunks(pendingChunks, uuid);
        unsubscribeAll(uuid);
    }

    /** Removes every pending chunk entry for one player (world-change/quit cleanup). */
    static void removePendingChunks(Map<String, Set<ChunkKey>> pending, String playerUuid) {
        pending.remove(playerUuid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerQuit(PlayerQuitEvent event) {
        String uuid = event.getPlayer().getUniqueId().toString();
        unsubscribeAll(uuid);
        pendingChunks.remove(uuid);
        router.closeConnection(uuid);
    }

    /** Test/diagnostic view of pending chunks for one player (copy). */
    Set<ChunkKey> pendingChunksOf(String playerUuid) {
        Set<ChunkKey> pending = pendingChunks.get(playerUuid);
        return pending == null ? Set.of() : Set.copyOf(pending);
    }

    /**
     * Registers an empty complete shared chunk (0 custom blocks) when none is
     * registered yet, so empty chunks subscribe and receive an empty complete
     * snapshot instead of failing subscription. Existing registration (from
     * the DB snapshot at startup) is never overwritten — the manager's
     * monotonic registration rule rejects any conflicting re-registration.
     */
    static void ensureEmptySharedChunk(
            dev.fugu.blocks.sync.ChunkSyncManager manager, ChunkKey key) {
        if (manager.sharedChunk(key).isEmpty()) {
            manager.registerSharedChunk(key, 0L, 0L, 0L, List.of());
        }
    }

    /**
     * Drops adapter-side session records the manager no longer holds (e.g.
     * invalidated by a capability re-hello in the router) and re-queues
     * their chunks as pending so they re-subscribe under the new caps.
     */
    void dropStaleSessions(String playerUuid) {
        Map<ChunkKey, ChunkSubscriberSession.SessionKey> sessions = activeSessions.get(playerUuid);
        if (sessions == null) {
            return;
        }
        var manager = runtime.ports().chunkSyncManager();
        List<ChunkKey> stale = new ArrayList<>();
        for (var entry : sessions.entrySet()) {
            if (manager.session(entry.getValue()).isEmpty()) {
                stale.add(entry.getKey());
            }
        }
        if (stale.isEmpty()) {
            return;
        }
        Set<ChunkKey> pending = pendingChunks.computeIfAbsent(
                playerUuid, ignored -> ConcurrentHashMap.newKeySet());
        for (ChunkKey key : stale) {
            sessions.remove(key);
            pending.add(key);
        }
    }

    /** Called by the plugin-message entry after a successful {@code client_hello}. */
    public void onConnectionEstablished(String playerUuid) {
        dropStaleSessions(playerUuid);
        Player player = null;
        try {
            player = Bukkit.getPlayer(UUID.fromString(playerUuid));
        } catch (RuntimeException ignored) {
            // not a joined player; nothing to activate
        }
        if (player != null) {
            tryActivate(player);
        }
    }

    private void tryActivate(Player player) {
        String uuid = player.getUniqueId().toString();
        var epoch = router.connectionEpoch(uuid);
        // N-5: one atomic negotiation snapshot for the whole activation —
        // helloComplete and the caps handed to every subscribe below come
        // from the same immutable pair, never two torn getter reads.
        var snapshot = router.negotiationSnapshot(uuid);
        if (epoch.isEmpty() || !snapshot.helloComplete()) {
            return;
        }
        Set<ChunkKey> pending = pendingChunks.get(uuid);
        if (pending == null || pending.isEmpty()) {
            return;
        }
        for (ChunkKey key : new ArrayList<>(pending)) {
            subscribeOne(player, uuid, epoch.get(), snapshot.negotiatedCaps(), key);
        }
    }

    private void subscribeOne(
            Player player, String uuid, long connectionEpoch,
            Set<BlockCapability> negotiatedCaps, ChunkKey key) {
        Map<ChunkKey, ChunkSubscriberSession.SessionKey> sessions =
                activeSessions.computeIfAbsent(uuid, ignored -> new ConcurrentHashMap<>());
        if (sessions.containsKey(key)) {
            return;
        }
        long subscriptionEpoch = subscriptionSequences
                .computeIfAbsent(uuid, ignored -> new AtomicLong(0L)).incrementAndGet();
        try {
            ensureEmptySharedChunk(runtime.ports().chunkSyncManager(), key);
            ChunkSubscriberSession session = runtime.ports().chunkSyncManager().subscribe(
                    connectionEpoch, subscriptionEpoch, uuid, key, negotiatedCaps);
            sessions.put(key, session.key());
            pendingChunks.getOrDefault(uuid, Set.of()).remove(key);
            var frames = runtime.ports().chunkSyncManager().sendFullImage(
                    session.key(), System.currentTimeMillis());
            router.sendChunkFrames(uuid, frames);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("[FuguBlocks] chunk subscribe failed uuid=" + uuid
                    + " chunk=" + key + ": " + ex.getMessage());
        }
    }

    private void unsubscribe(String uuid, ChunkKey key) {
        Set<ChunkKey> pending = pendingChunks.get(uuid);
        if (pending != null) {
            pending.remove(key);
        }
        Map<ChunkKey, ChunkSubscriberSession.SessionKey> sessions = activeSessions.get(uuid);
        if (sessions == null) {
            return;
        }
        ChunkSubscriberSession.SessionKey removed = sessions.remove(key);
        if (removed != null) {
            runtime.ports().chunkSyncManager().unsubscribe(removed);
        }
    }

    private void unsubscribeAll(String uuid) {
        Map<ChunkKey, ChunkSubscriberSession.SessionKey> sessions = activeSessions.remove(uuid);
        if (sessions == null) {
            return;
        }
        for (ChunkSubscriberSession.SessionKey key : sessions.values()) {
            runtime.ports().chunkSyncManager().unsubscribe(key);
        }
    }

    // ------------------------------------------------------------------ predicates

    private boolean gateClosed() {
        return runtime.gateState() != GateState.OPEN;
    }

    private boolean isProtectedWorld(World world) {
        return world != null && protectedWorlds.contains(world.getName());
    }

    private boolean shouldCancelBeforeReservation(Block block) {
        if (block == null) {
            return true;
        }
        if (gateClosed() || isProtectedWorld(block.getWorld())) {
            return true;
        }
        return runtime.ports().protectionSupport().shouldCancelBeforeReservation(
                new ProtectionQuery(block.getWorld().getName(), block.getX(), block.getY(), block.getZ()));
    }

    private ImmutableCustomBlockService.PlacedEntry customEntry(Block block) {
        if (block == null || block.getWorld() == null) {
            return null;
        }
        try {
            var key = new ImmutableCustomBlockService.PlacedKey(
                    block.getWorld().getUID().toString(), block.getX(), block.getY(), block.getZ());
            return runtime.customBlockService().currentSnapshot().placedByCell().get(key);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private boolean isCustomCell(Block block) {
        return customEntry(block) != null;
    }

    private static ChunkKey chunkKeyOf(World world, int chunkX, int chunkZ) {
        return new ChunkKey(world.getKey().toString(), chunkX, chunkZ);
    }
}

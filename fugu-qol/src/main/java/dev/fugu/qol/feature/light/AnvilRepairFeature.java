package dev.fugu.qol.feature.light;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Q-03 AnvilRepair (B-243a §3.1): a non-sneaking player right-clicking a damaged anvil
 * ({@code DAMAGED_ANVIL} / {@code CHIPPED_ANVIL}) with an iron ingot in the main hand consumes
 * one ingot and repairs one stage ({@code DAMAGED -> CHIPPED -> ANVIL}), preserving facing.
 *
 * <p>Persistence follows the §4.1 unified 4-step procedure:
 * <ol>
 *   <li>reserve {@code qol_ops(ANVIL_REPAIR, APPLYING, player_dat_state=PENDING,
 *       world_entity_state=PENDING)} in one DB transaction (the click is cancelled first so
 *       the vanilla anvil GUI cannot open during the async gap);</li>
 *   <li>back on the main thread, re-read the anvil stage and require
 *       {@code nextStage(current).equals(next)} plus guard/protection/inventory/intake
 *       re-verification — any mismatch rolls the reservation back untouched
 *       ({@code FAILED_ROLLED_BACK} with both states {@code NOT_APPLICABLE});</li>
 *   <li>rewrite the block, consume exactly one ingot, stamp the player PDC
 *       {@code fuguqol:last_qol_op_id/gen}, then {@code APPLYING -> LIVE_APPLIED};</li>
 *   <li>only a successful same-tick {@code .dat} verification commits
 *       ({@code COMMITTED} + both states {@code VERIFIED}); any failure after the apply
 *       started quarantines the op as {@code REVIEW_REQUIRED} (never auto-retry/refund).</li>
 * </ol>
 *
 * <p>Fail-closed wiring: the legacy constructor supplies no DB/dat port, so the feature is a
 * pure no-op there. The supplying constructor additionally requires a non-null plugin (main
 * thread return), {@link QolDatabase} and {@link AnvilDatVerificationPort}.
 */
public final class AnvilRepairFeature implements Listener {

    /** Player PDC op stamp written on apply and checked by the .dat verifier. */
    public static final NamespacedKey OP_ID_KEY = NamespacedKey.fromString("fuguqol:last_qol_op_id");

    /** Player PDC op stamp generation (paired with {@link #OP_ID_KEY}). */
    public static final NamespacedKey OP_GEN_KEY = NamespacedKey.fromString("fuguqol:last_qol_op_gen");

    /** Single-step anvil repairs always stamp {@code op_gen = 1} (coord_op_gen distinguishes repeats). */
    public static final long OP_GEN = 1L;

    /** Same-tick .dat verification port (supplied by the plugin wiring; Fix-B). */
    @FunctionalInterface
    public interface AnvilDatVerificationPort {
        boolean verifyAnvilRepair(UUID playerId, String opId, long opGen);
    }

    /**
     * Default {@link AnvilDatVerificationPort} backed by {@link PlayerDatVerifier}: same-tick
     * {@code saveData()} + snapshot verify + strict QoL op-stamp check. Any failure (offline,
     * unreadable dat, mismatch, throwable) answers {@code false} (fail-closed).
     */
    public static AnvilDatVerificationPort datVerificationPort(PlayerDatVerifier verifier) {
        if (verifier == null) {
            return (playerId, opId, opGen) -> false;
        }
        return (playerId, opId, opGen) -> {
            try {
                if (playerId == null || opId == null) {
                    return false;
                }
                Player player = Bukkit.getPlayer(playerId);
                if (player == null || !player.isOnline()) {
                    return false;
                }
                PlayerDatVerifier.Verification verification =
                        verifier.verify(verifier.saveAndReadSnapshot(player));
                return verification != null
                        && verification.ok()
                        && verifier.verifyQolOpStamp(verification, opId, opGen);
            } catch (Throwable ex) {
                return false;
            }
        };
    }

    /** Next anvil material after one repair stage, or {@code null} when no repair is possible. */
    public static String nextStage(String materialName) {
        if (Material.DAMAGED_ANVIL.name().equals(materialName)) {
            return Material.CHIPPED_ANVIL.name();
        }
        if (Material.CHIPPED_ANVIL.name().equals(materialName)) {
            return Material.ANVIL.name();
        }
        return null;
    }

    public static boolean isDamagedAnvil(String materialName) {
        return nextStage(materialName) != null;
    }

    /** Canonical qol_ops target key for one anvil cell. */
    public static String targetKey(UUID worldId, int x, int y, int z) {
        return "anvil_repair:" + worldId + ":" + x + ":" + y + ":" + z;
    }

    /** Pure readiness predicate: plugin + DB + dat port must all be supplied to ever act. */
    public static boolean isReady(boolean hasPlugin, boolean hasDatabase, boolean hasDatPort) {
        return hasPlugin && hasDatabase && hasDatPort;
    }

    private record Reservation(String opId, long opGen, long coordOpGen) {}

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final LightQolPorts.Ports ports;
    private final QolDatabase database;
    private final AnvilDatVerificationPort datPort;
    private final BooleanSupplier intakeOpenSupplier;
    private volatile ApplyStartedRegistry applyStartedRegistry;

    /**
     * Legacy constructor (no DB/dat supply): kept for wiring compatibility; permanently
     * fail-closed no-op until the supplying constructor is used (Fix-B switches the wiring).
     */
    public AnvilRepairFeature(Supplier<QolConfig> configSupplier, LightQolPorts.Ports ports) {
        this(null, configSupplier, ports, null, null, () -> true, null);
    }

    /**
     * Supplying constructor: {@code plugin} (main-thread return), {@code database} (qol_ops
     * ledger) and {@code datPort} (.dat verification) are all required to act; {@code null} for
     * any of them keeps the feature inert. {@code intakeOpenSupplier} null fails closed.
     */
    public AnvilRepairFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            LightQolPorts.Ports ports,
            QolDatabase database,
            AnvilDatVerificationPort datPort,
            BooleanSupplier intakeOpenSupplier) {
        this(plugin, configSupplier, ports, database, datPort, intakeOpenSupplier, null);
    }

    /**
     * Full supplying constructor with the shared {@link ApplyStartedRegistry}: the irreversible
     * block rewrite is marked before it starts and cleared only once the durable
     * {@code LIVE_APPLIED} transition succeeds (failures leave the mark, blocking blind
     * rollback). A {@code null} registry keeps marking inert (legacy behaviour).
     */
    public AnvilRepairFeature(
            Plugin plugin,
            Supplier<QolConfig> configSupplier,
            LightQolPorts.Ports ports,
            QolDatabase database,
            AnvilDatVerificationPort datPort,
            BooleanSupplier intakeOpenSupplier,
            ApplyStartedRegistry applyStartedRegistry) {
        this.plugin = plugin;
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.ports = ports == null ? LightQolPorts.Ports.FAIL_CLOSED : ports;
        this.database = database;
        this.datPort = datPort;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
        this.applyStartedRegistry = applyStartedRegistry;
    }

    /** Late-wires the shared apply-started registry (Fix-B alternative to the constructor). */
    public void setApplyStartedRegistry(ApplyStartedRegistry applyStartedRegistry) {
        this.applyStartedRegistry = applyStartedRegistry;
    }

    public ApplyStartedRegistry applyStartedRegistry() {
        return applyStartedRegistry;
    }

    /** Marks the irreversible physical apply as started (Step 2c blind-rollback guard). */
    void beginApply(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.markApplyStarted(opId);
        }
    }

    /** Clears the apply-started mark; call ONLY after the durable transition succeeded. */
    void completeApplyDurable(String opId) {
        ApplyStartedRegistry registry = applyStartedRegistry;
        if (registry != null) {
            registry.clearApplyStarted(opId);
        }
    }

    private boolean ready() {
        return isReady(plugin != null, database != null, datPort != null);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        if (!event.hasBlock()) {
            return;
        }
        var player = event.getPlayer();
        if (player.isSneaking()) {
            return; // placement priority: sneaking players place blocks instead
        }
        if (!ready()) {
            return; // DB/dat port not supplied: fail-closed no-op (vanilla proceeds untouched)
        }
        Block block = event.getClickedBlock();
        String next = nextStage(block.getType().name());
        if (next == null) {
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier, null, QolConfig.Feature.Q03_ANVIL_REPAIR, null, block.getWorld().getName(), intakeOpenSupplier)) {
            return;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held == null || held.getType() != Material.IRON_INGOT || held.getAmount() < 1) {
            return;
        }
        if (!ports.guard().inspect(player.getUniqueId()).isAllowed()) {
            return;
        }
        if (!ports
                .protection()
                .queryBlock(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ())
                .isProvenUnowned()) {
            return;
        }
        // Block vanilla interaction for the async reservation window (forge listener at HIGH
        // has already run; re-verification happens on the main-thread return below).
        event.setCancelled(true);
        World world = block.getWorld();
        UUID playerId = player.getUniqueId();
        UUID worldId = world.getUID();
        int x = block.getX();
        int y = block.getY();
        int z = block.getZ();
        String opId = UUID.randomUUID().toString();
        String target = targetKey(worldId, x, y, z);
        String relpath = worldFolderRelpath(world);
        long nowMs = System.currentTimeMillis();
        long bootGen = database.bootGen();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        java.util.concurrent.CompletableFuture<Reservation> reserved;
        try {
            reserved =
                    database.call(
                            conn ->
                                    reserveInTx(
                                            conn, opId, playerId.toString(), target, relpath, minY, maxY,
                                            bootGen, block.getType().name(), next, nowMs));
        } catch (RuntimeException | LinkageError ex) {
            return; // submission failed before any reservation: click stays cancelled, no-op
        }
        reserved.whenComplete(
                (reservation, ex) -> {
                    if (ex != null || reservation == null) {
                        return; // reservation refused/failed: nothing was applied, nothing to undo
                    }
                    scheduleApply(playerId, worldId, x, y, z, next, reservation);
                });
    }

    /** Step 1 TX: unfinished-op guard + coord_op_gen allocation + APPLYING insert (1 TX). */
    static Reservation reserveInTx(
            Connection conn,
            String opId,
            String actorUuid,
            String targetKey,
            String worldFolderRelpath,
            int worldMinY,
            int worldMaxY,
            long bootGen,
            String beforeSnapshot,
            String expectedAfterSnapshot,
            long nowMs)
            throws Exception {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT COUNT(*) FROM qol_ops WHERE target_key = ? AND status IN ('APPLYING', 'LIVE_APPLIED')")) {
            ps.setString(1, targetKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next() && rs.getLong(1) > 0L) {
                    return null; // an unfinished op already owns this anvil cell: refuse
                }
            }
        }
        long coordOpGen;
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT COALESCE(MAX(coord_op_gen), 0) + 1 FROM qol_ops WHERE target_key = ?")) {
            ps.setString(1, targetKey);
            try (ResultSet rs = ps.executeQuery()) {
                coordOpGen = rs.next() ? rs.getLong(1) : 1L;
            }
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO qol_ops(op_id, op_type, actor_uuid, owner_uuid, session_id, target_key,"
                                + " world_folder_relpath, world_min_y, world_max_y, coord_op_gen, op_gen, boot_gen,"
                                + " before_snapshot, expected_after_snapshot, player_dat_state, world_entity_state,"
                                + " status, created_ms, updated_ms)"
                                + " VALUES (?, 'ANVIL_REPAIR', ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 'PENDING', 'APPLYING', ?, ?)")) {
            ps.setString(1, opId);
            ps.setString(2, actorUuid);
            ps.setString(3, actorUuid);
            ps.setString(4, targetKey);
            ps.setString(5, worldFolderRelpath);
            ps.setInt(6, worldMinY);
            ps.setInt(7, worldMaxY);
            ps.setLong(8, coordOpGen);
            ps.setLong(9, OP_GEN);
            ps.setLong(10, bootGen);
            ps.setString(11, beforeSnapshot);
            ps.setString(12, expectedAfterSnapshot);
            ps.setLong(13, nowMs);
            ps.setLong(14, nowMs);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("qol_ops ANVIL_REPAIR reservation insert did not affect 1 row");
            }
        }
        return new Reservation(opId, OP_GEN, coordOpGen);
    }

    private void scheduleApply(
            UUID playerId, UUID worldId, int x, int y, int z, String expectedNext, Reservation reservation) {
        try {
            plugin.getServer()
                    .getScheduler()
                    .runTask(plugin, () -> applyOnMain(playerId, worldId, x, y, z, expectedNext, reservation));
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(reservation.opId(), "main-thread return scheduling failed");
        }
    }

    /** Steps 2-4 on the main thread: re-verify, apply live, verify .dat, commit/quarantine. */
    private void applyOnMain(
            UUID playerId, UUID worldId, int x, int y, int z, String expectedNext, Reservation reservation) {
        String opId = reservation.opId();
        Player player;
        World world;
        try {
            player = Bukkit.getPlayer(playerId);
            world = Bukkit.getWorld(worldId);
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "main-thread return lookup failed");
            return;
        }
        if (player == null || !player.isOnline() || world == null) {
            rollbackUnstarted(opId, "player/world gone before apply");
            return;
        }
        if (!LightFeatureSupport.isIntakeOpen(intakeOpenSupplier)) {
            rollbackUnstarted(opId, "intake closed before apply");
            return;
        }
        boolean chunkLoaded;
        try {
            chunkLoaded = world.isChunkLoaded(x >> 4, z >> 4);
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "chunk state unreadable before apply");
            return;
        }
        if (!chunkLoaded) {
            rollbackUnstarted(opId, "chunk unloaded before apply");
            return;
        }
        Block block;
        String current;
        try {
            block = world.getBlockAt(x, y, z);
            current = block.getType().name();
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "anvil re-read failed");
            return;
        }
        if (!expectedNext.equals(nextStage(current))) {
            rollbackUnstarted(opId, "anvil stage moved: current=" + current);
            return;
        }
        String worldName;
        try {
            worldName = world.getName();
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "world name unreadable");
            return;
        }
        if (!LightFeatureSupport.isActive(
                configSupplier, null, QolConfig.Feature.Q03_ANVIL_REPAIR, null, worldName, intakeOpenSupplier)) {
            rollbackUnstarted(opId, "feature inactive on main-thread return");
            return;
        }
        try {
            if (!ports.guard().inspect(playerId).isAllowed()) {
                rollbackUnstarted(opId, "guard no longer allows");
                return;
            }
            if (!ports.protection().queryBlock(worldId, x, y, z).isProvenUnowned()) {
                rollbackUnstarted(opId, "protection no longer proven unowned");
                return;
            }
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "guard/protection re-check failed");
            return;
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack held;
        try {
            held = inventory.getItemInMainHand();
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "inventory unreadable");
            return;
        }
        if (held == null || held.getType() != Material.IRON_INGOT || held.getAmount() < 1) {
            rollbackUnstarted(opId, "iron ingot no longer held");
            return;
        }
        BlockFace facing = null;
        try {
            BlockData data = block.getBlockData();
            if (data instanceof Directional directional) {
                facing = directional.getFacing();
            }
        } catch (RuntimeException | LinkageError ex) {
            facing = null;
        }
        BlockData repaired;
        try {
            repaired = Bukkit.createBlockData(Material.valueOf(expectedNext));
            if (repaired instanceof Directional directional && facing != null) {
                directional.setFacing(facing);
            }
        } catch (RuntimeException | LinkageError ex) {
            rollbackUnstarted(opId, "repaired block data construction failed");
            return;
        }
        // Irreversible physical apply starts with the block rewrite: mark BEFORE it so a
        // shutdown/Step-2c pass can never blindly roll this op back. The mark is cleared only
        // when the durable LIVE_APPLIED transition succeeds (see markLiveApplied).
        beginApply(opId);
        try {
            block.setBlockData(repaired, false);
        } catch (RuntimeException | LinkageError ex) {
            String after = readMaterial(block);
            if (expectedNext.equals(after)) {
                // Landed despite the exception path: fall through to consume/stamp below.
            } else if (current.equals(after)) {
                rollbackUnstarted(opId, "block rewrite did not land");
                return;
            } else {
                quarantine(opId, "block rewrite threw and stage is unreadable/drifted");
                return;
            }
        }
        String landed = readMaterial(block);
        if (!expectedNext.equals(landed)) {
            if (current.equals(landed)) {
                rollbackUnstarted(opId, "block rewrite did not land");
            } else {
                quarantine(opId, "block stage drifted after rewrite: " + landed);
            }
            return;
        }
        // Apply has started (block is at the repaired stage): every failure from here is
        // quarantined as REVIEW_REQUIRED, never rolled back or retried automatically.
        try {
            ItemStack fresh = inventory.getItemInMainHand();
            if (fresh == null || fresh.getType() != Material.IRON_INGOT || fresh.getAmount() < 1) {
                throw new IllegalStateException("iron ingot vanished before consume");
            }
            if (fresh.getAmount() <= 1) {
                inventory.setItemInMainHand(null);
            } else {
                ItemStack shrunk = fresh.clone();
                shrunk.setAmount(fresh.getAmount() - 1);
                inventory.setItemInMainHand(shrunk);
            }
        } catch (RuntimeException | LinkageError ex) {
            quarantine(opId, "iron ingot consume failed after block rewrite");
            return;
        }
        try {
            var pdc = player.getPersistentDataContainer();
            pdc.set(OP_ID_KEY, PersistentDataType.STRING, opId);
            pdc.set(OP_GEN_KEY, PersistentDataType.LONG, reservation.opGen());
        } catch (RuntimeException | LinkageError ex) {
            quarantine(opId, "player op stamp failed after consume");
            return;
        }
        try {
            world.playSound(block.getLocation(), Sound.BLOCK_ANVIL_USE, 0.6f, 1.0f);
        } catch (RuntimeException | LinkageError ignored) {
            // cosmetic only
        }
        boolean datOk;
        try {
            datOk = datPort.verifyAnvilRepair(playerId, opId, reservation.opGen());
        } catch (RuntimeException | LinkageError ex) {
            datOk = false;
        }
        markLiveApplied(opId, reservation.coordOpGen(), expectedNext, datOk);
    }

    private static String readMaterial(Block block) {
        try {
            return block.getType().name();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Step 3->4: APPLYING -> LIVE_APPLIED, then COMMITTED (datOk) or REVIEW_REQUIRED. */
    private void markLiveApplied(String opId, long coordOpGen, String expectedNext, boolean datOk) {
        long nowMs = System.currentTimeMillis();
        try {
            database
                    .call(
                            conn -> {
                                try (PreparedStatement ps =
                                        conn.prepareStatement(
                                                "UPDATE qol_ops SET status = 'LIVE_APPLIED', live_after_snapshot = ?, updated_ms = ?"
                                                        + " WHERE op_id = ? AND status = 'APPLYING' AND coord_op_gen = ?")) {
                                    ps.setString(1, expectedNext);
                                    ps.setLong(2, nowMs);
                                    ps.setString(3, opId);
                                    ps.setLong(4, coordOpGen);
                                    return ps.executeUpdate();
                                }
                            })
                    .whenComplete(
                            (rows, ex) -> {
                                if (ex != null || rows == null || rows != 1) {
                                    quarantine(opId, "LIVE_APPLIED transition lost");
                                    return;
                                }
                                // Durable LIVE_APPLIED landed: the apply-started mark may clear.
                                completeApplyDurable(opId);
                                if (datOk) {
                                    commit(opId);
                                } else {
                                    quarantine(opId, "dat verification failed");
                                }
                            });
        } catch (RuntimeException | LinkageError ex) {
            quarantine(opId, "LIVE_APPLIED submission failed");
        }
    }

    private void commit(String opId) {
        long nowMs = System.currentTimeMillis();
        try {
            database
                    .call(
                            conn -> {
                                try (PreparedStatement ps =
                                        conn.prepareStatement(
                                                "UPDATE qol_ops SET status = 'COMMITTED', player_dat_state = 'VERIFIED',"
                                                        + " world_entity_state = 'VERIFIED', updated_ms = ?"
                                                        + " WHERE op_id = ? AND status = 'LIVE_APPLIED'")) {
                                    ps.setLong(1, nowMs);
                                    ps.setString(2, opId);
                                    return ps.executeUpdate();
                                }
                            })
                    .exceptionally(
                            ignored -> {
                                quarantine(opId, "COMMITTED transition failed");
                                return null;
                            });
        } catch (RuntimeException | LinkageError ex) {
            quarantine(opId, "COMMITTED submission failed");
        }
    }

    /** Pre-apply abort: APPLYING -> FAILED_ROLLED_BACK with both states NOT_APPLICABLE. */
    private void rollbackUnstarted(String opId, String note) {
        if (database == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        try {
            database
                    .call(
                            conn -> {
                                try (PreparedStatement ps =
                                        conn.prepareStatement(
                                                "UPDATE qol_ops SET status = 'FAILED_ROLLED_BACK', player_dat_state = 'NOT_APPLICABLE',"
                                                        + " world_entity_state = 'NOT_APPLICABLE', note = ?, updated_ms = ?"
                                                        + " WHERE op_id = ? AND status = 'APPLYING'")) {
                                    ps.setString(1, note);
                                    ps.setLong(2, nowMs);
                                    ps.setString(3, opId);
                                    return ps.executeUpdate();
                                }
                            })
                    .exceptionally(ignored -> null);
        } catch (RuntimeException | LinkageError ignored) {
            // Best effort: an unstarted APPLYING row is quarantined by Stage A recovery.
        }
    }

    /** Post-apply failure: quarantine to REVIEW_REQUIRED (player_dat_state FAILED where applicable). */
    private void quarantine(String opId, String note) {
        if (database == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        String trimmed = note == null ? "anvil repair quarantined" : note;
        try {
            database
                    .call(
                            conn -> {
                                try (PreparedStatement ps =
                                        conn.prepareStatement(
                                                "UPDATE qol_ops SET status = 'REVIEW_REQUIRED', player_dat_state = 'FAILED', note = ?, updated_ms = ?"
                                                        + " WHERE op_id = ? AND status IN ('APPLYING', 'LIVE_APPLIED')")) {
                                    ps.setString(1, trimmed);
                                    ps.setLong(2, nowMs);
                                    ps.setString(3, opId);
                                    return ps.executeUpdate();
                                }
                            })
                    .exceptionally(ignored -> null);
        } catch (RuntimeException | LinkageError ignored) {
            // Best effort: Stage A recovery quarantines unfinished ops on next boot.
        }
    }

    private static String worldFolderRelpath(World world) {
        try {
            var folder = world.getWorldFolder().toPath().toAbsolutePath().normalize();
            var container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
            if (folder.startsWith(container)) {
                return container.relativize(folder).toString().replace('\\', '/');
            }
            return folder.getFileName() == null ? null : folder.getFileName().toString();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }
}
